package com.veradroid.home;

import java.text.BreakIterator;
import java.util.Locale;

/**
 * 自带阅读器长按选词/选句/选段与墨水屏抗抖动判定（纯 Java，无 Android 依赖，tests-jvm 直接测）。
 *
 * 解决群内“导入书之后长按难以触发高亮、微抖被取消、中文无空格按到标点/空白选不到、从短词无法直接扩选整句”的痛点：
 *   1. 长按容忍半径 >= 18dp（且不小于系统 touchSlop * 2），触发时长 380ms，手微抖不取消；
 *   2. 落点在空白/换行/标点时，在 8 字半径内就近吸附到有效字符；
 *   3. 中英文句边界均支持（含英文句号，排除小数点/版本号如 3.14），自动附带末尾闭合引号；
 *   4. 支持渐进扩选判断：词 -> 整句 -> 整段。
 */
final class ReaderHighlight {
    private ReaderHighlight() { }

    /** 墨水屏长按触发时长（毫秒）：比系统默认 500ms 更跟手，同时安全避开点按翻页。 */
    static final long LONG_PRESS_MS = 380L;
    /** 墨水屏长按抗抖动最小容忍半径（dp）。 */
    static final int LONG_PRESS_SLOP_MIN_DP = 18;
    /** 点在空白或标点上时，向左右就近吸附有效文字的最大字符半径。 */
    static final int SNAP_RADIUS = 8;

    static float longPressSlopPx(float touchSlopPx, float minSlopPx) {
        return Math.max(Math.max(0f, touchSlopPx) * 2f, Math.max(0f, minSlopPx));
    }

    static boolean withinLongPressSlop(float dx, float dy, float slopPx) {
        if (slopPx <= 0f) return dx == 0f && dy == 0f;
        return dx * dx + dy * dy <= slopPx * slopPx;
    }

    static boolean isWordChar(char c) {
        return (c < 0x2E80) && (Character.isLetterOrDigit(c) || c == '\'' || c == '\u2019');
    }

    static boolean isCjk(char c) {
        Character.UnicodeBlock b = Character.UnicodeBlock.of(c);
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
            || b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
            || b == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
            || b == Character.UnicodeBlock.HIRAGANA
            || b == Character.UnicodeBlock.KATAKANA
            || b == Character.UnicodeBlock.HANGUL_SYLLABLES;
    }

    static boolean isBlank(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u3000' || c == '\u00A0';
    }

    static boolean isContentChar(char c) {
        return isWordChar(c) || isCjk(c);
    }

    static boolean isCloseQuote(char c) {
        return c == '”' || c == '’' || c == '」' || c == '』' || c == '》' || c == '）'
            || c == '"' || c == ')' || c == ']';
    }

    static boolean isSentenceEnd(char c) {
        return c == '。' || c == '！' || c == '？' || c == '；'
            || c == '!' || c == '?' || c == ';' || c == '\n' || c == '\r';
    }

    /** 句末判定：支持中英文句末标点；英文句号 '.' 排除 3.14 这类数字小数点，且要求其后是结尾/空白/闭合引号。 */
    static boolean isSentenceEndAt(String text, int idx) {
        if (text == null || idx < 0 || idx >= text.length()) return false;
        char c = text.charAt(idx);
        if (isSentenceEnd(c)) return true;
        if (c == '.') {
            boolean prevDigit = idx > 0 && Character.isDigit(text.charAt(idx - 1));
            boolean nextDigit = idx + 1 < text.length() && Character.isDigit(text.charAt(idx + 1));
            if (prevDigit && nextDigit) return false;
            if (idx + 1 >= text.length()) return true;
            char next = text.charAt(idx + 1);
            return isBlank(next) || isCloseQuote(next);
        }
        return false;
    }

    /**
     * 长按落点吸附：落在有效字/词上直接返回；落在空白、换行或标点上时，在 SNAP_RADIUS 内优先找同行/邻近有效字，
     * 避免用户按在行尾空白或句号上时“长按毫无反应”。
     */
    static int snapOffset(String text, int offset) {
        if (text == null || text.isEmpty()) return -1;
        int len = text.length();
        int pos = Math.max(0, Math.min(len - 1, offset));
        if (isContentChar(text.charAt(pos))) return pos;
        for (int d = 1; d <= SNAP_RADIUS; d++) {
            int l = pos - d;
            if (l >= 0 && isContentChar(text.charAt(l))) return l;
            int r = pos + d;
            if (r < len && isContentChar(text.charAt(r))) return r;
        }
        for (int d = 1; d <= SNAP_RADIUS; d++) {
            int l = pos - d;
            if (l >= 0 && !isBlank(text.charAt(l))) return l;
            int r = pos + d;
            if (r < len && !isBlank(text.charAt(r))) return r;
        }
        return pos;
    }

    static int[] wordBounds(String t, int off) {
        if (t == null || t.isEmpty()) return null;
        int n = t.length();
        int p = Math.max(0, Math.min(n - 1, off));
        int s = p, e = p + 1;
        while (s > 0 && isWordChar(t.charAt(s - 1))) s--;
        while (e < n && isWordChar(t.charAt(e))) e++;
        while (e > s + 1 && (t.charAt(e - 1) == '\'' || t.charAt(e - 1) == '\u2019')) e--;
        return new int[] { s, e };
    }

    /** 中日文按词典分词选自然词；若无法切出词则选当前单字。仅看附近 64 字，长页同样快速。 */
    static int[] cjkWordBounds(String t, int off) {
        if (t == null || t.isEmpty()) return null;
        int n = t.length();
        int p = Math.max(0, Math.min(n - 1, off));
        int a = Math.max(0, p - 32), b = Math.min(n, p + 32);
        try {
            BreakIterator bi = BreakIterator.getWordInstance(Locale.CHINESE);
            bi.setText(t.substring(a, b));
            int rel = p - a;
            int e = bi.following(rel);
            int s = bi.previous();
            if (s != BreakIterator.DONE && e != BreakIterator.DONE && s <= rel && e > rel && e - s <= 8) {
                boolean allCjk = true;
                for (int i = s; i < e; i++) {
                    if (!isCjk(t.charAt(a + i))) { allCjk = false; break; }
                }
                if (allCjk) return new int[] { a + s, a + e };
            }
        } catch (Throwable ignored) { }
        return new int[] { p, p + 1 };
    }

    /** 取 text 中包含 offset 的完整句子 [start, end)；自动吸附落点、附带末尾闭合引号并去首尾空白。 */
    static int[] sentenceBounds(String text, int offset) {
        if (text == null || text.isEmpty()) return null;
        int len = text.length();
        int pos = snapOffset(text, offset);
        if (pos < 0) return null;
        int s = pos;
        while (s > 0) {
            int prev = s - 1;
            if (isSentenceEndAt(text, prev)) break;
            if (isCloseQuote(text.charAt(prev)) && prev > 0 && isSentenceEndAt(text, prev - 1)) break;
            s--;
        }
        int e = pos + 1;
        while (e < len && !isSentenceEndAt(text, e - 1)) e++;
        while (e < len && isCloseQuote(text.charAt(e))) e++;
        while (s < e && isBlank(text.charAt(s))) s++;
        while (e > s && isBlank(text.charAt(e - 1))) e--;
        if (e <= s) return paragraphBounds(text, pos);
        return new int[] { s, e };
    }

    /** 取 text 中包含 offset 的完整段落 [start, end)；去掉首尾空白。 */
    static int[] paragraphBounds(String text, int offset) {
        if (text == null || text.isEmpty()) return null;
        int len = text.length();
        int pos = snapOffset(text, offset);
        if (pos < 0) return null;
        int s = pos;
        while (s > 0 && text.charAt(s - 1) != '\n' && text.charAt(s - 1) != '\r') s--;
        int e = pos + 1;
        while (e < len && text.charAt(e) != '\n' && text.charAt(e) != '\r') e++;
        while (s < e && isBlank(text.charAt(s))) s++;
        while (e > s && isBlank(text.charAt(e - 1))) e--;
        if (e <= s) return null;
        return new int[] { s, e };
    }

    /** 长按初始选区：先吸附落点，再按整段 / 英文词 / 中文自然词 / 整句返回 [start, end)。 */
    static int[] initialBounds(String text, int offset, boolean wholeParagraph) {
        int pos = snapOffset(text, offset);
        if (pos < 0) return null;
        if (wholeParagraph) return paragraphBounds(text, pos);
        char c = text.charAt(pos);
        if (isWordChar(c)) return wordBounds(text, pos);
        if (isCjk(c)) return cjkWordBounds(text, pos);
        return sentenceBounds(text, pos);
    }

    /** 当前选区 [selStart, selEnd) 是否还能扩选到更完整的单句。 */
    static boolean canExpandToSentence(String text, int selStart, int selEnd) {
        if (text == null || selStart < 0 || selEnd <= selStart || selEnd > text.length()) return false;
        int[] sb = sentenceBounds(text, (selStart + selEnd) / 2);
        return sb != null && (sb[0] < selStart || sb[1] > selEnd);
    }

    /** 当前选区 [selStart, selEnd) 是否还能扩选到更完整的自然段。 */
    static boolean canExpandToParagraph(String text, int selStart, int selEnd) {
        if (text == null || selStart < 0 || selEnd <= selStart || selEnd > text.length()) return false;
        int[] pb = paragraphBounds(text, (selStart + selEnd) / 2);
        return pb != null && (pb[0] < selStart || pb[1] > selEnd);
    }
}
