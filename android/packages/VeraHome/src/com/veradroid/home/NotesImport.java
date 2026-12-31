package com.veradroid.home;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 导进来的划线（Kindle My Clippings、KOReader）怎么对上本机的书、在书里找到位置、并进已有的笔记（批 F）。纯 Java，JVM 测试 NotesImportTest。
 */
final class NotesImport {
    private NotesImport() { }

    /** 一条要并进去的 / 已有的划线（和 BookNotes.Entry 一一对应，设备上由 NotesHub 转换）。 */
    static final class Hl {
        String id;
        int chapter = -1, start, end;
        String text = "", note = "";
        long time;
        Hl() { }
        Hl(String id, int chapter, int start, int end, String text, String note, long time) {
            this.id = id; this.chapter = chapter; this.start = start; this.end = end;
            this.text = text == null ? "" : text; this.note = note == null ? "" : note; this.time = time;
        }
    }

    /** 书库里的一本书（书名、书里写的书名、文件名、作者）。 */
    static final class Cand {
        final String path; final String[] titles; final String author;
        Cand(String path, String author, String... titles) { this.path = path; this.author = author == null ? "" : author; this.titles = titles; }
    }

    /** 书名比较用：去掉扩展名、方括号 / 括号里的附注（“(Z-Library)”“【精校版】”）、标点空白，小写。 */
    static String titleKey(String t) {
        if (t == null) return "";
        String s = t.trim().replaceAll("(?i)\\.(epub|mobi|azw3?|txt|pdf|kfx|prc|fb2|docx?)$", "");
        String stripped = s.replaceAll("[\\(（\\[【《<][^\\)）\\]】》>]*[\\)）\\]】》>]", " ").trim();
        if (ClippingsImport.norm(stripped).length() >= 2) s = stripped;   // 整个书名都在括号里的不剥
        int colon = -1;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == ':' || s.charAt(i) == '：') { colon = i; break; }
        if (colon > 0 && ClippingsImport.norm(s.substring(0, colon)).length() >= 4) s = s.substring(0, colon);   // “书名：副标题”只比主标题
        return ClippingsImport.norm(s);
    }

    /**
     * 找对应的书：主书名完全一样最好；其次一方包含另一方（至少 4 个字），作者对得上加分。找不到 / 有两本一样像的返回 null（不乱并）。
     */
    static String match(String title, String author, List<Cand> books) {
        String k = titleKey(title), full = ClippingsImport.norm(title);
        if (k.length() == 0) return null;
        String a = ClippingsImport.norm(author);
        String best = null; int bestScore = 0; boolean tie = false;
        for (Cand c : books) {
            int score = 0;
            for (String t : c.titles) {
                if (t == null || t.length() == 0) continue;
                String ck = titleKey(t), cf = ClippingsImport.norm(t);
                int s = 0;
                if (cf.length() > 0 && cf.equals(full)) s = 100;
                else if (ck.equals(k)) s = 90;
                else if (Math.min(ck.length(), k.length()) >= 4 && (ck.contains(k) || k.contains(ck))) s = 60;
                score = Math.max(score, s);
            }
            if (score == 0) continue;
            String ca = ClippingsImport.norm(c.author);
            if (a.length() > 0 && ca.length() > 0) {
                if (ca.equals(a) || ca.contains(a) || a.contains(ca)) score += 10;
                else score -= 30;
            }
            if (score <= 0) continue;
            if (score > bestScore) { best = c.path; bestScore = score; tie = false; }
            else if (score == bestScore && !c.path.equals(best)) tie = true;
        }
        return tie ? null : best;
    }

    // ------------------------------------------------------------------ 在书里找位置

    /**
     * quote 在哪一章哪个位置：{章, 开始, 结束}，找不到 null。先在 hint 那一章找，再全书找；先原样找，
     * 再忽略空白找（Kindle / KOReader 导出时换行、空格和我们排出来的不一样），最后只用开头 24 个字找、长度按原文。
     */
    static int[] locate(List<String> chapters, String quote, int hint) {
        if (chapters == null || chapters.isEmpty() || quote == null) return null;
        String q = quote.trim();
        if (q.length() == 0) return null;
        int n = chapters.size();
        List<Integer> order = new ArrayList<Integer>();
        if (hint >= 0 && hint < n) order.add(hint);
        for (int c = 0; c < n; c++) if (c != hint) order.add(c);
        for (int c : order) {
            String t = chapters.get(c);
            if (t == null) continue;
            int at = t.indexOf(q);
            if (at >= 0) return new int[] { c, at, at + q.length() };
        }
        String sq = squeeze(q);
        if (sq.length() == 0) return null;
        for (int c : order) {
            int[] r = squeezedFind(chapters.get(c), sq);
            if (r != null) return new int[] { c, r[0], r[1] };
        }
        if (sq.length() > 24) {
            String head = sq.substring(0, 24);
            for (int c : order) {
                String t = chapters.get(c);
                int[] r = squeezedFind(t, head);
                if (r != null) return new int[] { c, r[0], Math.min(t.length(), r[0] + q.length()) };
            }
        }
        return null;
    }

    private static boolean skip(char c) { return Character.isWhitespace(c) || c == '　' || c == ' ' || c == '​' || c == '﻿'; }

    static String squeeze(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); if (!skip(c)) b.append(c); }
        return b.toString();
    }

    /** 不看空白找 sq：返回原文里的 {开始, 结束}。 */
    private static int[] squeezedFind(String t, String sq) {
        if (t == null || t.length() < sq.length()) return null;
        StringBuilder b = new StringBuilder(t.length());
        int[] map = new int[t.length() + 1];
        int k = 0;
        for (int i = 0; i < t.length(); i++) { char c = t.charAt(i); if (!skip(c)) { map[k++] = i; b.append(c); } }
        int at = b.indexOf(sq);
        if (at < 0) return null;
        return new int[] { map[at], map[at + sq.length() - 1] + 1 };
    }

    // ------------------------------------------------------------------ 并进已有的笔记

    static final class Result { int added, noted, dup, unplaced; }

    /**
     * 把 incoming 并进 have（就地改）：原文一样（不看标点空白大小写）、或一条包含另一条且位置重叠的算同一条——
     * 不再加，已有的没写笔记而导进来的有笔记就补上。Kindle 和 KOReader 导两次、自己和自己导两次都不会重复。
     */
    static Result merge(List<Hl> have, List<Hl> incoming) {
        Result r = new Result();
        for (Hl in : incoming) {
            String ni = ClippingsImport.norm(in.text);
            Hl same = null;
            for (Hl h : have) {
                String nh = ClippingsImport.norm(h.text);
                if (ni.length() == 0 ? (nh.length() == 0 && ClippingsImport.norm(h.note).equals(ClippingsImport.norm(in.note))) : nh.equals(ni)) { same = h; break; }
                if (ni.length() >= 8 && nh.length() >= 8 && (nh.contains(ni) || ni.contains(nh))
                    && (in.chapter < 0 || h.chapter < 0 || (h.chapter == in.chapter && h.start < in.end && in.start < h.end))) { same = h; break; }
            }
            if (same != null) {
                String nn = in.note == null ? "" : in.note.trim();
                if (nn.length() > 0 && !ClippingsImport.norm(same.note).contains(ClippingsImport.norm(nn))) {
                    same.note = same.note.trim().length() == 0 ? nn : same.note.trim() + "\n" + nn;
                    r.noted++;
                } else r.dup++;
                continue;
            }
            have.add(in);
            r.added++;
            if (in.chapter < 0) r.unplaced++;
        }
        return r;
    }

    /** 导进来的条目的 id：来源 + 原文的哈希（同一条再导一次 id 一样）。 */
    static String id(String src, Hl h) {
        return src + ":" + Integer.toHexString((ClippingsImport.norm(h.text) + "|" + h.time).hashCode());
    }

    static String lower(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }
}
