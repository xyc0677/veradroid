package com.veradroid.home;

import java.util.ArrayList;
import java.util.List;

/** ReaderChapters（#405）：TXT 章节断页、按章跳的目录下标、标题缓存（tests/reader-chapters-test.sh）。 */
public class ReaderChaptersTest {
    static int fail;
    static void eq(String what, Object want, Object got) {
        if (want == null ? got != null : !want.equals(got)) { System.out.println("FAIL " + what + ": want " + want + ", got " + got); fail++; }
    }
    static void ok(String what, boolean v) { if (!v) { System.out.println("FAIL " + what); fail++; } }
    static String arr(int[] a) { return java.util.Arrays.toString(a); }

    /** 和 ReaderActivity.paginate 一样走一遍：每页最多 per 个字，排到断点为止；返回各页起点。 */
    static List<Integer> paginate(String s, int[] br, int per) {
        List<Integer> out = new ArrayList<Integer>();
        int i = 0;
        while (i < s.length()) {
            i = ReaderTurn.skipBreaks(s, i);
            if (i >= s.length()) break;
            int lim = ReaderChapters.limit(br, i, s.length());
            int end = Math.min(lim, i + per);
            if (end <= i) end = i + 1;
            out.add(i);
            i = end;
        }
        return out;
    }

    static int[] headsOf(String s) {
        List<int[]> hs = Epub.findHeads(s, java.util.Collections.<Object[]>emptyList());
        int[] o = new int[hs.size()];
        for (int k = 0; k < o.length; k++) o[k] = hs.get(k)[0];
        return o;
    }

    public static void main(String[] a) {
        // ---- 断点
        StringBuilder b = new StringBuilder();
        b.append("某某网文\n作者：某某\n\n");
        int[] want = new int[6];
        for (int c = 1; c <= 6; c++) {
            if (c == 4) b.append("第二卷 风起\n\n");                 // 分卷名后面紧跟第四章：分卷名和第四章同一页
            want[c - 1] = c == 4 ? b.length() - "第二卷 风起\n\n".length() : b.length();
            b.append("　　第").append(c).append("章 标题").append(c).append('\n');
            for (int p = 0; p < 7; p++) b.append("　　这是").append(c).append("章的第").append(p).append("段，正文正文正文。\n");
        }
        String s = b.toString();
        int[] heads = headsOf(s);
        eq("found 6 chapters + 1 volume", 7, heads.length);
        int[] br = ReaderChapters.breaks(s, heads);
        eq("breaks at each chapter's line start, volume merged with chapter 4", arr(want), arr(br));
        for (int k : br) ok("break " + k + " is a line start", k == 0 || s.charAt(k - 1) == '\n');

        // 前面只有一行书名：第一章不断（书名和第一章同一页）
        String one = "书名\n\n第一章 开始\n正文一。\n正文二。\n第二章 继续\n正文三。\n正文四。\n";
        int[] b1 = ReaderChapters.breaks(one, headsOf(one));
        eq("lone title line is not its own page", "[" + one.indexOf("第二章") + "]", arr(b1));
        // 正文开头就是第一章：没有 0 这个断点
        String first = "第一章 开始\n正文一。\n正文二。\n第二章 继续\n正文三。\n";
        eq("no break at 0", "[" + first.indexOf("第二章") + "]", arr(ReaderChapters.breaks(first, headsOf(first))));
        // 空、乱序、重复、越界
        eq("no heads", "[]", arr(ReaderChapters.breaks(s, new int[0])));
        eq("null heads", "[]", arr(ReaderChapters.breaks(s, null)));
        int[] messy = { heads[3], heads[0], heads[3], s.length() + 5, -1, heads[1] };
        int[] bm = ReaderChapters.breaks(s, messy);
        for (int k = 1; k < bm.length; k++) ok("sorted, no duplicates", bm[k] > bm[k - 1]);

        // ---- 分页：每一章的标题都在某一页的开头
        List<Integer> pages = paginate(s, br, 40);
        for (int k : br) ok("a page starts at the chapter break " + k + " (" + s.substring(k, Math.min(s.length(), k + 6)) + ")", pages.contains(ReaderTurn.skipBreaks(s, k)));
        // 没有断点（设置关掉）：标题夹在页中间（以前的样子）
        List<Integer> flat = paginate(s, null, 40);
        int midHeads = 0;
        for (int k : br) if (!flat.contains(k)) midHeads++;
        ok("without breaks chapters start mid-page (sanity)", midHeads > 0);
        // 往回翻：从本章起点排（ReaderTurn.prevStartNear 带 floor）和整本分页一致
        final int[] fbr = br;
        ReaderTurn.Cut cut = new ReaderTurn.Cut() { public int end(String x, int i) { return Math.max(i + 1, Math.min(ReaderChapters.limit(fbr, i, x.length()), i + 40)); } };
        for (int k = 1; k < pages.size(); k++) {
            int before = pages.get(k);
            eq("prev page of " + before + " (floor)", pages.get(k - 1), ReaderTurn.prevStartNear(s, before, cut, ReaderChapters.floor(br, before)));
            eq("prev page of " + before + " (whole chapter)", pages.get(k - 1), ReaderTurn.prevStart(s, before, cut));
        }
        eq("floor before the first break", 0, ReaderChapters.floor(br, br[0]));
        eq("floor inside chapter 2", br[0], ReaderChapters.floor(br, br[0] + 3));
        eq("floor at chapter 3's start = chapter 2's start", br[0], ReaderChapters.floor(br, br[1]));
        eq("limit with no breaks", 99, ReaderChapters.limit(null, 5, 99));
        eq("limit clamps to the next break", br[1], ReaderChapters.limit(br, br[0], s.length()));
        eq("limit after the last break", s.length(), ReaderChapters.limit(br, br[br.length - 1], s.length()));
        eq("limit keeps a nearer lim", br[0] + 2, ReaderChapters.limit(br, br[0], br[0] + 2));

        // 大 TXT：几百万字、几千章，断点和限位都要快
        StringBuilder big = new StringBuilder();
        for (int c = 1; big.length() < 6000000; c++) {
            big.append("第").append(c).append("章 第").append(c).append("回\n");
            for (int p = 0; p < 30; p++) big.append("　　春眠不觉晓，处处闻啼鸟。夜来风雨声，花落知多少。\n");
        }
        String bs = big.toString();
        long t0 = System.nanoTime();
        int[] bh = headsOf(bs);
        long scanMs = (System.nanoTime() - t0) / 1000000;
        t0 = System.nanoTime();
        int[] bb = ReaderChapters.breaks(bs, bh);
        long brMs = (System.nanoTime() - t0) / 1000000;
        System.out.println("big txt " + bs.length() + " chars: " + bh.length + " heads scanned in " + scanMs + " ms, breaks in " + brMs + " ms");
        eq("big: every chapter breaks except the first", bh.length - 1, bb.length);
        ok("big: breaks are cheap (" + brMs + " ms)", brMs < 2000);

        // ---- 按章跳
        int[] at = { 0, 3, 3, 10, 25 };        // 第 1、2 条在同一页（分卷 + 第一章）
        eq("indexAt page 0", 0, ReaderChapters.indexAt(at, 0));
        eq("indexAt page 3 -> last entry on that page", 2, ReaderChapters.indexAt(at, 3));
        eq("indexAt mid chapter", 2, ReaderChapters.indexAt(at, 7));
        eq("indexAt last", 4, ReaderChapters.indexAt(at, 99));
        eq("indexAt before first", -1, ReaderChapters.indexAt(new int[] { 2, 5 }, 0));
        eq("next from page 0", 1, ReaderChapters.nextTarget(at, 0));
        eq("next from page 3 skips the entry on the same page", 3, ReaderChapters.nextTarget(at, 3));
        eq("next from the last chapter", -1, ReaderChapters.nextTarget(at, 30));
        eq("prev from page 12 (chapter at 10) -> chapter at 3, first entry on that page", 1, ReaderChapters.prevTarget(at, 12));
        eq("prev from page 3 -> page 0", 0, ReaderChapters.prevTarget(at, 3));
        eq("prev from the first chapter", -1, ReaderChapters.prevTarget(at, 2));
        eq("prev before the first chapter", -1, ReaderChapters.prevTarget(new int[] { 2, 5 }, 0));
        eq("prev from the last page", 3, ReaderChapters.prevTarget(at, 40));
        int[][] pos = { { 0, 0 }, { 0, 500 }, { 1, 0 }, { 1, 30 } };
        eq("indexAtPos inside", 1, ReaderChapters.indexAtPos(pos, 0, 900));
        eq("indexAtPos exact", 3, ReaderChapters.indexAtPos(pos, 1, 30));
        eq("indexAtPos before", 2, ReaderChapters.indexAtPos(pos, 1, 29));
        eq("fraction 0", 0, ReaderChapters.indexForFraction(10, 0f));
        eq("fraction 1", 9, ReaderChapters.indexForFraction(10, 1f));
        eq("fraction 0.55", 5, ReaderChapters.indexForFraction(10, 0.55f));
        eq("fraction NaN", 0, ReaderChapters.indexForFraction(10, Float.NaN));
        eq("no toc", -1, ReaderChapters.indexForFraction(0, 0.5f));
        for (int n = 1; n < 2000; n += 37)
            for (int k = 0; k < n; k++) if (ReaderChapters.indexForFraction(n, ReaderChapters.fractionForIndex(n, k)) != (n == 1 ? 0 : k)) { eq("round trip n=" + n, k, ReaderChapters.indexForFraction(n, ReaderChapters.fractionForIndex(n, k))); break; }

        // ---- 缓存
        List<int[]> hs = Epub.findHeads(s, java.util.Collections.<Object[]>emptyList());
        String enc = ReaderChapters.encode(s.length(), hs);
        List<int[]> dec = ReaderChapters.decode(enc, s.length());
        ok("decode", dec != null && dec.size() == hs.size());
        if (dec != null) for (int k = 0; k < hs.size(); k++) { eq("pos " + k, hs.get(k)[0], dec.get(k)[0]); eq("level " + k, hs.get(k)[1], dec.get(k)[1]); }
        eq("text length changed", null, ReaderChapters.decode(enc, s.length() + 1));
        eq("old version", null, ReaderChapters.decode(enc.replace(ReaderChapters.CACHE_VER, "vdtxtch0"), s.length()));
        eq("truncated", null, ReaderChapters.decode(enc.substring(0, enc.length() / 2), s.length()));
        eq("garbage", null, ReaderChapters.decode("x\ty", 5));
        eq("null", null, ReaderChapters.decode(null, 5));
        eq("empty list", 0, ReaderChapters.decode(ReaderChapters.encode(10, new ArrayList<int[]>()), 10).size());
        // 缓存读回来的目录和现扫的一样
        Epub.Chapter c1 = new Epub.Chapter(); c1.text = s;
        Epub.Chapter c2 = new Epub.Chapter(); c2.text = s;
        eq("toc from cache == toc from scan", String.valueOf(Epub.txtToc(c1)), String.valueOf(Epub.txtToc(c2, dec)));

        if (fail > 0) { System.out.println(fail + " failed"); System.exit(1); }
        System.out.println("ReaderChaptersTest ok");
    }
}
