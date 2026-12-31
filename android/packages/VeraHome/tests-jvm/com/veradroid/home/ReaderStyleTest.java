package com.veradroid.home;

import java.util.ArrayList;
import java.util.List;

/**
 * R41 / R51：Epub.parseChapter 记下的粗体 / 斜体 / 标题范围（文字一个字不变）、Docs（FB2 / Markdown）不占位置的样式标签、
 * ReaderStyle.plan 算一页上的样式（分页和显示同一份）、签名、TXT 目录行、首字下沉的段落。
 */
public class ReaderStyleTest {
    static int fail;
    static void ok(String what, boolean c) { if (!c) { System.out.println("FAIL " + what); fail++; } }

    static String sub(Epub.Chapter c, int kind) {
        if (c.styles == null) return null;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i + 2 < c.styles.length; i += 3) if (c.styles[i + 2] == kind) { if (b.length() > 0) b.append('|'); b.append(c.text, c.styles[i], c.styles[i + 1]); }
        return b.toString();
    }

    public static void main(String[] a) throws Exception {
        Epub.inlineAcquire();   // 像阅读页开着一样：样式表记下来
        // 1. 文字和 stripHtml 一模一样（续读位置、书签按字符位置记）
        String[] samples = {
            "<html><body><h1>第一章 开始</h1><p>他说：<b>好</b>的。</p><p><i>斜体</i>和<span class=\"bold\">粗</span>字</p></body></html>",
            "<p>He said <strong>yes <em>really</em></strong> and   left.</p>\n<p>Next <b>para</b></p>",
            "<div><h2>Title</h2>\n  <p>a <b>b</b>\n c</p></div>",
            "<p>没关上的<b>粗体</p><p>这一段不该粗</p>",
            "<p><span style=\"font-weight: bold\">样式粗</span><span style=\"font-style:italic\">样式斜</span><span>普通</span></p>",
        };
        for (String h : samples) {
            Epub.Chapter c = Epub.parseChapter(h, "x.html");
            ok("text unchanged: " + h, c.text.equals(Epub.stripHtml(h)));
        }
        Epub.Chapter c = Epub.parseChapter(samples[0], "c1.html");
        ok("bold range", "好|粗".equals(sub(c, Epub.ST_BOLD)));
        ok("italic range", "斜体".equals(sub(c, Epub.ST_ITALIC)));
        ok("h1 range", "第一章 开始".equals(sub(c, Epub.ST_HEAD + 1)));
        ok("registered by text identity", Epub.stylesOf(c.text) == c.styles);
        ok("not registered for an equal but different string", Epub.stylesOf(new String(c.text)) == null);
        c = Epub.parseChapter(samples[1], "c2.html");
        ok("nested bold+italic", "yes really|para".equals(sub(c, Epub.ST_BOLD)) && "really".equals(sub(c, Epub.ST_ITALIC)));
        c = Epub.parseChapter(samples[3], "c3.html");
        ok("unclosed <b> stops at </p>: " + sub(c, Epub.ST_BOLD), "粗体".equals(sub(c, Epub.ST_BOLD)));
        c = Epub.parseChapter(samples[4], "c4.html");
        ok("span style bold / italic", "样式粗".equals(sub(c, Epub.ST_BOLD)) && "样式斜".equals(sub(c, Epub.ST_ITALIC)));
        c = Epub.parseChapter("<p class=\"chapter\">第三章 风起</p><p>正文第一段写在这里，足够长足够长足够长足够长足够长。</p>", "c5.html");
        ok("class title paragraph -> ST_CHAP", "第三章 风起".equals(sub(c, Epub.ST_CHAP)));
        c = Epub.parseChapter("<p>纯文字</p>", "c6.html");
        ok("no styles -> null", c.styles == null);

        // 2. Docs 的不占位置的标签：中文不多空格；标题里的也一样
        c = Epub.parseChapter("<p>你<vd-b>好</vd-b>吗<vd-i>呀</vd-i></p>", "z.html");
        ok("zero tags: text " + c.text, "你好吗呀".equals(c.text));
        ok("zero tags: ranges", "好".equals(sub(c, Epub.ST_BOLD)) && "呀".equals(sub(c, Epub.ST_ITALIC)));
        ok("stripHtml drops zero tags", "第一章".equals(Epub.stripHtml("<h2>第<vd-b>一</vd-b>章</h2>")));
        String fb2 = "<?xml version=\"1.0\" encoding=\"utf-8\"?><FictionBook><description><title-info><book-title>书</book-title></title-info></description>"
            + "<body><section><title><p>第一章</p></title><p>普通<strong>加粗</strong>和<emphasis>强调</emphasis>文字。</p></section></body></FictionBook>";
        Epub.Book fb = Docs.fb2Book(fb2, "书");
        boolean found = false;
        for (Epub.Chapter ch : fb.chapters) if (ch.text.contains("普通加粗和强调文字。")) {
            found = true;
            ok("fb2 bold", "加粗".equals(sub(ch, Epub.ST_BOLD)));
            ok("fb2 italic", "强调".equals(sub(ch, Epub.ST_ITALIC)));
        }
        ok("fb2 text has no extra spaces", found);
        Epub.Book md = Docs.htmlBook(Docs.mdHtml("# 标题\n\n这是**粗体**和*斜体*。\n"), "md");
        found = false;
        for (Epub.Chapter ch : md.chapters) if (ch.text.contains("这是粗体和斜体。")) { found = true; ok("md bold", "粗体".equals(sub(ch, Epub.ST_BOLD))); }
        ok("markdown text unchanged", found);

        // 3. clipStyles
        int[] st = { 0, 5, 1, 3, 10, 2, 12, 20, 1 };
        int[] k = Epub.clipStyles(st, 8);
        ok("clip", k != null && k.length == 6 && k[4] == 8);
        ok("clip all -> null", Epub.clipStyles(st, 0) == null);

        // 4. plan：开关、窗口、段落边界
        String t = "第一章 开始\n正文第一段，比较长的一段文字，至少二十四个字，用来做首字下沉的测试呀。\n第二段<b>";
        int[] sty = { 0, 6, Epub.ST_HEAD + 1, 7, 9, Epub.ST_BOLD };
        ok("all off -> null", ReaderStyle.plan(t, sty, 0, t.length(), false, false, false) == null);
        int[] p = ReaderStyle.plan(t, sty, 0, t.length(), true, false, false);
        ok("rich only: head scaled + bold", p != null && p.length == 10 && p[0] == ReaderStyle.OP_CHAR && p[4] == 1600 && p[5] == ReaderStyle.OP_CHAR && p[8] == ReaderStyle.BOLD);
        p = ReaderStyle.plan(t, sty, 0, t.length(), true, true, false);
        ok("chap: char + center + gap", has(p, ReaderStyle.OP_CENTER, 0, 7) && has(p, ReaderStyle.OP_GAP, 0, 7) && opWith(p, ReaderStyle.OP_CHAR, 1500));
        ok("chap: no drop when off", !hasOp(p, ReaderStyle.OP_DROP));
        p = ReaderStyle.plan(t, sty, 0, t.length(), false, true, true);
        ok("drop cap op", has(p, ReaderStyle.OP_DROP, 7, t.indexOf('\n', 7) + 1) && has(p, ReaderStyle.OP_HIDE, 7, 8));
        ok("chap without rich: plain bold not styled", count(p, ReaderStyle.OP_CHAR) == 1);
        p = ReaderStyle.plan(t, sty, 8, t.length(), true, true, true);   // 从正文中间开始的一页：没有标题的段落样式
        ok("window after head: only bold clipped", p != null && count(p, ReaderStyle.OP_CHAR) == 1 && p[1] == 0 && p[2] == 1 && !hasOp(p, ReaderStyle.OP_GAP));
        p = ReaderStyle.plan(t, sty, 3, t.length(), true, true, false);  // 从标题中间开始：居中从窗口开头，不留白
        ok("window inside head: center from 0, no gap", has(p, ReaderStyle.OP_CENTER, 0, 4) && !hasOp(p, ReaderStyle.OP_GAP));
        // 不在开头的 h2 不是章首：只放大
        String t2 = "正文\n小节\n后面";
        int[] s2 = { 3, 5, Epub.ST_HEAD + 2 };
        p = ReaderStyle.plan(t2, s2, 0, t2.length(), true, true, false);
        ok("h2 mid chapter: scaled only", p != null && p.length == 5 && p[4] == 1400);

        // 5. 二分 + 往回看，结果和逐条比一样
        StringBuilder big = new StringBuilder();
        List<Integer> rs = new ArrayList<Integer>();
        java.util.Random rnd = new java.util.Random(7);
        for (int i = 0; i < 3000; i++) {
            int s0 = big.length();
            big.append("这是一段文字，有些字是粗体。\n");
            int a0 = s0 + rnd.nextInt(5), b0 = a0 + 1 + rnd.nextInt(8);
            rs.add(a0); rs.add(b0); rs.add(rnd.nextBoolean() ? Epub.ST_BOLD : Epub.ST_ITALIC);
        }
        int[] bs = new int[rs.size()];
        for (int i = 0; i < bs.length; i++) bs[i] = rs.get(i);
        String bt = big.toString();
        boolean same = true;
        for (int w = 0; w < 200 && same; w++) {
            int from = rnd.nextInt(bt.length() - 500), to = from + 50 + rnd.nextInt(400);
            int[] got = ReaderStyle.plan(bt, bs, from, to, true, false, false);
            int brute = 0;
            for (int i = 0; i < bs.length; i += 3) if (bs[i + 1] > from && bs[i] < to) brute++;
            same = (got == null ? 0 : got.length / 5) == brute;
        }
        ok("binary search finds every overlapping range", same);

        // 6. 签名
        ok("sig off = empty (old signature unchanged)", "".equals(ReaderStyle.sig(false, false, true)));
        ok("sig differs", !ReaderStyle.sig(true, false, false).equals(ReaderStyle.sig(true, true, false))
            && !ReaderStyle.sig(true, true, false).equals(ReaderStyle.sig(true, true, true)) && ReaderStyle.sig(true, true, true).endsWith(String.valueOf(Epub.STYLE_VER)));

        // 7. TXT 目录行、首字下沉的段落
        String txt = "前言\n第一章 出发\n　　很久很久以前，有一个人走了很远很远的路，一直走到天黑。\n第二章 到达\n“引号开头的不下沉，这一段也写得足够长足够长足够长。”\n";
        int[] th = ReaderStyle.txtHeads(txt, new int[] { txt.indexOf("第一章"), txt.indexOf("第二章") });
        ok("txt heads", th != null && th.length == 6 && txt.substring(th[0], th[1]).equals("第一章 出发") && th[5] == Epub.ST_CHAP);
        int[] d = ReaderStyle.dropCap(txt, th[1], txt.length());
        ok("drop cap skips full-width indent", d != null && txt.charAt(d[1]) == '很' && d[1] - d[0] == 2);
        ok("no drop cap on a quote", ReaderStyle.dropCap(txt, th[4], txt.length()) == null);
        ok("no drop cap on a short paragraph", ReaderStyle.dropCap("标题\n短段落。\n", 2, 9) == null);
        p = ReaderStyle.plan(txt, th, txt.indexOf("第二章"), txt.length(), true, true, false);
        ok("txt: every toc line is a chapter head", has(p, ReaderStyle.OP_GAP, 0, 7));

        // 8. #504：多行章节标题收紧行距（抵消顶部留白在 StaticLayout 行距乘法里的膨胀 + 按标题紧凑行距收紧）
        {
            int rawAsc = -55, rawDesc = 15, h = rawDesc - rawAsc, topGap = 100;
            float ls = 1.6f;
            int d1 = ReaderStyle.headDescentDelta(rawAsc, rawDesc, topGap, ls, false, false);
            int below1 = (rawDesc - d1) + Math.round(((rawDesc - d1) - (rawAsc - topGap)) * (ls - 1f));
            int want1 = rawDesc + Math.round(h * (ReaderStyle.HEAD_LINE_SPACING - 1f));
            ok("multiline head line 1 tightens spacing and cancels topGap inflation: got=" + below1 + " want=" + want1, Math.abs(below1 - want1) <= 1);

            int d2 = ReaderStyle.headDescentDelta(rawAsc, rawDesc, 0, ls, false, false);
            int below2 = (rawDesc - d2) + Math.round(((rawDesc - d2) - rawAsc) * (ls - 1f));
            ok("multiline head mid line tightens spacing: got=" + below2 + " want=" + want1, Math.abs(below2 - want1) <= 1);

            int dLast = ReaderStyle.headDescentDelta(rawAsc, rawDesc, topGap, ls, true, false);
            int belowLast = (rawDesc - dLast) + Math.round(((rawDesc - dLast) - (rawAsc - topGap)) * (ls - 1f));
            int wantLast = rawDesc + Math.round(h * (ReaderStyle.HEAD_LAST_SPACING - 1f));
            ok("single-line head cancels topGap inflation to steady gap: got=" + belowLast + " want=" + wantLast, Math.abs(belowLast - wantLast) <= 1);

            ok("lastOfText does not shrink descent", ReaderStyle.headDescentDelta(rawAsc, rawDesc, topGap, ls, true, true) == 0);
            ok("ls=1.0 does not shrink descent", ReaderStyle.headDescentDelta(rawAsc, rawDesc, topGap, 1.0f, false, false) == 0);
            ok("small ls=1.1 without topGap does not shrink", ReaderStyle.headDescentDelta(rawAsc, rawDesc, 0, 1.1f, false, false) == 0);
        }

        // 9. #503/#489/#504：章节标题样式自定义（字号档位、居中/左对齐、多行标题紧凑行距、签名向后兼容）
        {
            String ht = "第一章 漫长的冬天\n正文内容在这里。\n";
            int nl = ht.indexOf('\n');
            int[] hs = { 0, nl, Epub.ST_HEAD + 1 };
            // 字号四档 & 越界钳制
            int[] wantScales = { 1250, 1500, 1750, 2000 };
            for (int sz = 0; sz < wantScales.length; sz++) {
                int[] ps = ReaderStyle.plan(ht, hs, 0, ht.length(), true, true, false, sz, ReaderStyle.CHAP_ALIGN_CENTER, ReaderStyle.CHAP_LINE_DEFAULT);
                ok("chapSize " + sz + " scale=" + wantScales[sz], opWith(ps, ReaderStyle.OP_CHAR, wantScales[sz]));
            }
            ok("chapSize clamp low", ReaderStyle.clampChapSize(-5) == 0 && ReaderStyle.chapScale(-5) == 1.25f);
            ok("chapSize clamp high", ReaderStyle.clampChapSize(99) == 3 && ReaderStyle.chapScale(99) == 2.0f);

            // 对齐方式：居中 vs 左对齐
            int[] pCenter = ReaderStyle.plan(ht, hs, 0, ht.length(), true, true, false, 1, ReaderStyle.CHAP_ALIGN_CENTER, 1);
            ok("chapAlign center -> OP_CENTER", has(pCenter, ReaderStyle.OP_CENTER, 0, nl + 1) && !hasOp(pCenter, ReaderStyle.OP_LEFT));
            int[] pLeft = ReaderStyle.plan(ht, hs, 0, ht.length(), true, true, false, 2, ReaderStyle.CHAP_ALIGN_LEFT, 0);
            ok("chapAlign left -> OP_LEFT", has(pLeft, ReaderStyle.OP_LEFT, 0, nl + 1) && !hasOp(pLeft, ReaderStyle.OP_CENTER));
            ok("OP_GAP carries chapLine in p2", opWith(pLeft, ReaderStyle.OP_GAP, 0) && opWith(pCenter, ReaderStyle.OP_GAP, 1));

            // 标题行距三档：紧凑 < 标准 < 宽松（对应回扣量：紧凑 > 标准 > 宽松）
            int rawAsc = -55, rawDesc = 15, h = rawDesc - rawAsc, topGap = 100;
            float ls = 1.6f;
            int dtTight = ReaderStyle.headDescentDelta(rawAsc, rawDesc, topGap, ls, false, false, 0);
            int dtStd = ReaderStyle.headDescentDelta(rawAsc, rawDesc, topGap, ls, false, false, 1);
            int dtLoose = ReaderStyle.headDescentDelta(rawAsc, rawDesc, topGap, ls, false, false, 2);
            ok("chapLine tight > std > loose delta: " + dtTight + "/" + dtStd + "/" + dtLoose, dtTight > dtStd && dtStd > dtLoose && dtLoose > 0);
            int belowTight = (rawDesc - dtTight) + Math.round(((rawDesc - dtTight) - (rawAsc - topGap)) * (ls - 1f));
            int wantTight = rawDesc + Math.round(h * (ReaderStyle.headLineSpacing(0) - 1f));
            ok("chapLine tight matches target spacing: got=" + belowTight + " want=" + wantTight, Math.abs(belowTight - wantTight) <= 1);
            int belowLoose = (rawDesc - dtLoose) + Math.round(((rawDesc - dtLoose) - (rawAsc - topGap)) * (ls - 1f));
            int wantLoose = rawDesc + Math.round(h * (ReaderStyle.headLineSpacing(2) - 1f));
            ok("chapLine loose matches target spacing: got=" + belowLoose + " want=" + wantLoose, Math.abs(belowLoose - wantLoose) <= 1);

            // 签名：默认参数与旧版完全一致（不破坏旧缓存）；chap=false 不受影响；非默认参数各自独立
            String sOld = ReaderStyle.sig(true, true, false);
            ok("default chap style keeps legacy sig", sOld.equals(ReaderStyle.sig(true, true, false, 1, 0, 1)));
            ok("chap=false ignores chap style in sig", ReaderStyle.sig(true, false, false).equals(ReaderStyle.sig(true, false, false, 3, 1, 0)));
            String sSize = ReaderStyle.sig(true, true, false, 2, 0, 1);
            String sAlign = ReaderStyle.sig(true, true, false, 1, 1, 1);
            String sLine = ReaderStyle.sig(true, true, false, 1, 0, 0);
            ok("non-default chap style changes sig", !sOld.equals(sSize) && !sOld.equals(sAlign) && !sOld.equals(sLine)
                && !sSize.equals(sAlign) && !sSize.equals(sLine) && !sAlign.equals(sLine));
        }

        Epub.inlineRelease();
        ok("release clears", Epub.stylesOf(c.text) == null);
        if (fail == 0) System.out.println("ReaderStyleTest: ok");
        else { System.out.println("ReaderStyleTest: " + fail + " failed"); System.exit(1); }
    }

    static boolean has(int[] p, int op, int a, int b) {
        if (p == null) return false;
        for (int i = 0; i + 4 < p.length; i += 5) if (p[i] == op && p[i + 1] == a && p[i + 2] == b) return true;
        return false;
    }
    static boolean hasOp(int[] p, int op) { return count(p, op) > 0; }
    static int count(int[] p, int op) { int n = 0; if (p != null) for (int i = 0; i + 4 < p.length; i += 5) if (p[i] == op) n++; return n; }
    static boolean opWith(int[] p, int op, int p2) { if (p != null) for (int i = 0; i + 4 < p.length; i += 5) if (p[i] == op && p[i + 4] == p2) return true; return false; }
}
