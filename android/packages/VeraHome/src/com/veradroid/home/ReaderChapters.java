package com.veradroid.home;

import java.util.ArrayList;
import java.util.List;

/**
 * 阅读器里和“章”有关的纯计算（不碰 Android，tests-jvm/ReaderChaptersTest 直接测）。反馈 #405（KPW3）：
 * <ul>
 * <li>TXT 是一整个“文件”，各章连着排，新的一章常常从页面中间开始 → {@link #breaks}：在章节标题行的行首断页，
 *     ReaderActivity.pageEnd 排到下一个断点为止（{@link #limit}）。</li>
 * <li>底栏的跳转按页走，和翻页一样“鸡肋” → {@link #indexAt} / {@link #prevTarget} / {@link #nextTarget}：按目录一章一章跳。</li>
 * <li>大 TXT（几十 MB）每次打开都整本找一遍“第X章”要好几秒 → {@link #encode} / {@link #decode}：结果按文件缓存。</li>
 * </ul>
 */
final class ReaderChapters {
    private ReaderChapters() { }

    /** 一段里只有一行、字数不超过这个数（只有一个标题，比如“第一卷 xxx”紧跟着“第一章”）：不单独占一页，和下一章合在一页。 */
    static final int LONE_HEAD_MAX = 80;

    /**
     * 断页位置（升序，都 > 0）：每个标题所在行的行首。前面一段只有孤零零一行标题（分卷名后面紧跟第一章、书开头只有书名）的不断，
     * 免得出一页只有一行字的空页。heads = 标题在 text 里的位置（可以在行首空白之后），可以乱序、重复。
     */
    static int[] breaks(String text, int[] heads) {
        if (text == null || heads == null || heads.length == 0) return new int[0];
        int[] hs = heads.clone();
        java.util.Arrays.sort(hs);
        int[] out = new int[hs.length];
        int n = 0, prev = 0;
        for (int h : hs) {
            if (h <= 0 || h > text.length()) continue;
            int ls = h > 0 ? text.lastIndexOf('\n', h - 1) + 1 : 0;
            if (ls <= prev) continue;
            if (loneLine(text, prev, ls)) continue;     // 不动 prev：标题和下一章合成一段
            out[n++] = ls;
            prev = ls;
        }
        return java.util.Arrays.copyOf(out, n);
    }

    /** [from, to) 里最多一行有字、而且字数很少（或者全是空白）。看到第二行有字或字数超了就停，不扫整段。 */
    static boolean loneLine(String s, int from, int to) {
        int lines = 0, chars = 0;
        boolean inLine = false;
        for (int i = from; i < to; i++) {
            char c = s.charAt(i);
            if (c == '\n') { inLine = false; continue; }
            if (Character.isWhitespace(c) || c == '　' || c == ' ' || c == '﻿') continue;
            if (!inLine) { inLine = true; if (++lines > 1) return false; }
            if (++chars > LONE_HEAD_MAX) return false;
        }
        return true;
    }

    /** 从 i 排一页最多排到哪里：lim 和 i 后面第一个断点里小的那个。 */
    static int limit(int[] br, int i, int lim) {
        if (br == null || br.length == 0) return lim;
        int k = firstAbove(br, i);
        return k < br.length && br[k] < lim ? br[k] : lim;
    }

    /** before 所在这一段（章）的起点：小于 before 的最后一个断点；没有返回 0。往回翻页从这里排就和整本分页一致。 */
    static int floor(int[] br, int before) {
        if (br == null || br.length == 0) return 0;
        int k = firstAbove(br, before - 1) - 1;          // 最后一个 <= before-1 的
        return k >= 0 ? br[k] : 0;
    }

    /** 第一个 > x 的下标（都不大于返回 br.length）。 */
    private static int firstAbove(int[] br, int x) {
        int lo = 0, hi = br.length;
        while (lo < hi) { int m = (lo + hi) >>> 1; if (br[m] > x) hi = m; else lo = m + 1; }
        return lo;
    }

    // ------------------------------------------------------------------ 按章跳

    /** 这一页属于目录第几条（起始页不在它后面的最后一条）；tocAt 升序（同一页可以有几条）。在第一条之前 -1。 */
    static int indexAt(int[] tocAt, int page) {
        int best = -1;
        for (int k = 0; k < tocAt.length; k++) if (tocAt[k] <= page) best = k; else break;
        return best;
    }

    /**
     * “上一章”：现在这一章的前一章（起始页在本章起始页之前、离得最近的那一页上的第一条）。
     * 已经在第一章（或者在第一章之前）返回 -1。
     */
    static int prevTarget(int[] tocAt, int page) {
        int cur = indexAt(tocAt, page);
        if (cur < 0) return -1;
        int curPage = tocAt[cur];
        int k = cur;
        while (k >= 0 && tocAt[k] >= curPage) k--;
        if (k < 0) return -1;
        int p = tocAt[k];
        while (k > 0 && tocAt[k - 1] == p) k--;
        return k;
    }

    /** “下一章”：起始页在这一页后面的第一条；没有了返回 -1。 */
    static int nextTarget(int[] tocAt, int page) {
        for (int k = 0; k < tocAt.length; k++) if (tocAt[k] > page) return k;
        return -1;
    }

    /** 还没分完页时（只知道字符位置）：在 (chapter, offset) 处属于第几条。items[k] = {chapter, offset}，按书里的顺序。 */
    static int indexAtPos(int[][] items, int chapter, int offset) {
        int best = -1;
        for (int k = 0; k < items.length; k++) {
            int[] t = items[k];
            if (t[0] < chapter || t[0] == chapter && t[1] <= offset) best = k; else break;
        }
        return best;
    }

    /** 进度条拖到 frac（0~1）时对着目录第几条：n 条平分整条。 */
    static int indexForFraction(int n, float frac) {
        if (n <= 0) return -1;
        if (!(frac > 0)) return 0;
        if (frac >= 1) return n - 1;
        return Math.min(n - 1, (int) (frac * n));
    }

    /** 第 k 条在进度条上的位置（那一格的中间）。 */
    static float fractionForIndex(int n, int k) {
        if (n <= 1) return 0f;
        return Math.max(0f, Math.min(1f, (k + 0.5f) / n));
    }

    // ------------------------------------------------------------------ 标题缓存

    static final String CACHE_VER = "vdtxtch1";

    /** 标题表写成文本：版本、正文字数，一行一个“位置\t级别”。 */
    static String encode(int textLen, List<int[]> heads) {
        StringBuilder b = new StringBuilder(heads.size() * 12 + 32);
        b.append(CACHE_VER).append('\t').append(textLen).append('\t').append(heads.size()).append('\n');
        for (int[] h : heads) b.append(h[0]).append('\t').append(h[1]).append('\n');
        return b.toString();
    }

    /** 读回标题表；版本、字数对不上，或者有一行坏了，返回 null（重新扫）。 */
    static List<int[]> decode(String s, int textLen) {
        if (s == null) return null;
        try {
            String[] lines = s.split("\n");
            String[] h = lines[0].split("\t");
            if (h.length < 3 || !CACHE_VER.equals(h[0]) || Integer.parseInt(h[1]) != textLen) return null;
            int n = Integer.parseInt(h[2]);
            if (lines.length < 1 + n) return null;
            List<int[]> out = new ArrayList<int[]>(n);
            int last = -1;
            for (int i = 0; i < n; i++) {
                String[] f = lines[1 + i].split("\t");
                int pos = Integer.parseInt(f[0]), lv = Integer.parseInt(f[1]);
                if (pos < 0 || pos >= textLen || pos < last) return null;
                last = pos;
                out.add(new int[] { pos, lv });
            }
            return out;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
