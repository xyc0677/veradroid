package com.veradroid.home;

import java.util.Arrays;
import java.util.List;

/** ReaderBars：页眉页脚每一项的取值和格式、三格分宽度、省略、正文让位、方案存取（tests/reader-bars-test.sh）。 */
public class ReaderBarsTest {
    static int fail;
    static void eq(String what, Object want, Object got) {
        if (want == null ? got != null : !want.equals(got)) { System.out.println("FAIL " + what + ": want [" + want + "], got [" + got + "]"); fail++; }
    }
    static void ok(String what, boolean v) { if (!v) { System.out.println("FAIL " + what); fail++; } }

    static final ReaderBars.Tr ZH = ReaderBars.ZH;

    /** 升级前 paintProgress 的左边（逐字照抄老代码）。 */
    static String oldLeft(int remain, long spent, int readPages) {
        String left = remain == 0 ? "本章最后一页" : "本章还剩 " + remain + " 页";
        if (remain > 0 && readPages >= 5 && spent > 0) {
            long mins = Math.round(remain * (spent / (double) readPages) / 60000.0);
            if (mins >= 1 && mins < 600) left += "，约 " + mins + " 分钟";
        }
        return left;
    }

    /** 升级前 footRightText(footStatus)。 */
    static String oldRight(String progress, String clk, int pct, boolean charging) {
        String st;
        if (pct < 0) st = clk;
        else { String bat = pct + "%" + (charging ? "+" : ""); st = clk.length() > 0 ? clk + " · " + bat : bat; }
        if (st.length() == 0) return progress;
        return progress.length() == 0 ? st : progress + "  ·  " + st;
    }

    static ReaderBars.State st(int page, int total) {
        ReaderBars.State s = new ReaderBars.State();
        s.title = "三体"; s.author = "刘慈欣"; s.chapter = "第一章 科学边界";
        s.page = page; s.total = total; s.clock = "21:05"; s.batt = 87;
        return s;
    }

    static String left(ReaderBars.Scheme sc, ReaderBars.State s) { return ReaderBars.cell(sc.foot.cells.get(0), s, ZH); }
    static String right(ReaderBars.Scheme sc, ReaderBars.State s) { return ReaderBars.cell(sc.foot.cells.get(2), s, ZH); }

    public static void main(String[] a) {
        // ---------------- 默认方案“经典”和升级前的页脚逐字一样
        ReaderBars.Scheme c = ReaderBars.parse(null);
        eq("no saved scheme = classic", "经典", c.name);
        ok("classic: no header", !c.head.on && !c.headVisible());
        ok("classic: footer", c.foot.shows());
        eq("classic size", 12, c.size);
        int[][] cases = { { 0, 300 }, { 4, 300 }, { 299, 300 }, { 0, 1 }, { 150, 151 }, { 9, 10 } };
        int[] remains = { 0, 1, 7, 33 };
        long[][] speeds = { { 0, 0 }, { 120_000, 4 }, { 300_000, 5 }, { 3_600_000, 10 }, { 60_000, 50 }, { 99_000_000, 5 } };
        String[] clocks = { "21:05", "", "下午 9:05" };
        int[] batts = { -1, 0, 87, 100 };
        for (int[] cs : cases) for (int rem : remains) for (long[] sp : speeds) for (String clk : clocks) for (int bt : batts) for (int chg = 0; chg < 2; chg++) {
            ReaderBars.State s = st(cs[0], cs[1]);
            s.chLeft = rem;
            // 速度来自 ReadStore.estimate：本章剩余毫秒 = 剩余页 × 每页毫秒（老页脚用这次的平均，同一个式子）
            s.estChMs = sp[1] >= 5 && sp[0] > 0 ? rem * (sp[0] / (double) sp[1]) : -1;
            s.clock = clk; s.batt = bt; s.charging = chg == 1;
            int pct = Math.min(100, (cs[0] + 1) * 100 / cs[1]);
            String oldR = oldRight((cs[0] + 1) + " / " + cs[1] + " · " + pct + "%", clk, bt, chg == 1);
            eq("classic left p" + cs[0] + " r" + rem + " " + sp[0] + "/" + sp[1], oldLeft(rem, sp[0], (int) sp[1]), left(c, s));
            eq("classic right p" + cs[0] + "/" + cs[1] + " '" + clk + "' " + bt + (chg == 1 ? "+" : ""), oldR, right(c, s));
        }
        // 没有章节的书（PDF、只有一章）：左边空
        ReaderBars.State one = st(3, 10);
        eq("no chapters: left empty", "", left(c, one));
        // 还没分完页：showFirst 用存下的那句，paintProvProgress 用章名或“分页中…”
        ReaderBars.State prov = st(41, 300); prov.leftOverride = "本章还剩 5 页";
        eq("provisional left = saved line", "本章还剩 5 页", left(c, prov));
        eq("provisional right with saved page", oldRight("42 / 300 · 14%", "21:05", 87, false), right(c, prov));
        ReaderBars.State unk = st(-1, 0); unk.leftOverride = "第三章";
        eq("unknown total right", oldRight("分页中…", "21:05", 87, false), right(c, unk));
        eq("unknown total left = chapter", "第三章", left(c, unk));

        // ---------------- 每一项
        ReaderBars.State s = st(41, 300);
        s.chPage = 2; s.chTotal = 20; s.chLeft = 17;
        s.sessionMs = 25 * 60_000L; s.bookMs = 185 * 60_000L;
        s.estChMs = 12 * 60_000; s.estBookMs = 200 * 60_000;
        eq("title", "三体", ReaderBars.item(ReaderBars.TITLE, s, ZH));
        eq("author", "刘慈欣", ReaderBars.item(ReaderBars.AUTHOR, s, ZH));
        eq("chapter", "第一章 科学边界", ReaderBars.item(ReaderBars.CHAPTER, s, ZH));
        eq("page", "42 / 300", ReaderBars.item(ReaderBars.PAGE, s, ZH));
        eq("page pct", "42 / 300 · 14%", ReaderBars.item(ReaderBars.PAGE_PCT, s, ZH));
        eq("chapter page", "3 / 20", ReaderBars.item(ReaderBars.CH_PAGE, s, ZH));
        eq("chapter left", "本章还剩 17 页", ReaderBars.item(ReaderBars.CH_LEFT, s, ZH));
        eq("book left", "全书还剩 258 页", ReaderBars.item(ReaderBars.BOOK_LEFT, s, ZH));
        eq("pct", "14%", ReaderBars.item(ReaderBars.PCT, s, ZH));
        eq("chapter pct", "本章 15%", ReaderBars.item(ReaderBars.CH_PCT, s, ZH));
        eq("time", "21:05", ReaderBars.item(ReaderBars.TIME, s, ZH));
        eq("battery", "87%", ReaderBars.item(ReaderBars.BATT, s, ZH));
        s.charging = true;
        eq("battery charging", "87%+", ReaderBars.item(ReaderBars.BATT, s, ZH));
        eq("battery icon token", "87+", ReaderBars.item(ReaderBars.BATT_ICON, s, ZH));
        s.charging = false;
        eq("clock battery", "21:05 · 87%", ReaderBars.item(ReaderBars.CLOCK_BATT, s, ZH));
        eq("session", "本次 25 分钟", ReaderBars.item(ReaderBars.SESSION, s, ZH));
        eq("book time", "本书 3 小时 5 分钟", ReaderBars.item(ReaderBars.BOOK_TIME, s, ZH));
        eq("est chapter", "本章约 12 分钟", ReaderBars.item(ReaderBars.EST_CH, s, ZH));
        eq("est book", "全书约 3 小时 20 分钟", ReaderBars.item(ReaderBars.EST_BOOK, s, ZH));
        eq("custom text", "好好读书", ReaderBars.item(ReaderBars.TEXT + "好好读书", s, ZH));
        s.estChMs = 30_000;
        eq("est chapter < 1 min", "本章不到 1 分钟", ReaderBars.item(ReaderBars.EST_CH, s, ZH));
        s.estChMs = -1; s.estBookMs = -1;
        eq("est chapter unknown -> pages", "本章还剩 17 页", ReaderBars.item(ReaderBars.EST_CH, s, ZH));
        eq("est book unknown -> pages", "全书还剩 258 页", ReaderBars.item(ReaderBars.EST_BOOK, s, ZH));
        s.chLeft = 0;
        eq("est chapter last page", "本章最后一页", ReaderBars.item(ReaderBars.EST_CH, s, ZH));
        eq("chapter left last page", "本章最后一页", ReaderBars.item(ReaderBars.CH_LEFT, s, ZH));
        // 不知道的都是空（不出“-1”“null”）
        ReaderBars.State e = new ReaderBars.State();
        for (String code : ReaderBars.ITEMS) {
            String v = ReaderBars.item(code, e, ZH);
            ok("unknown " + code + " has no -1/null: " + v, !v.contains("-1") && !v.contains("null"));
        }
        eq("unknown page = paginating", "分页中…", ReaderBars.item(ReaderBars.PAGE, e, ZH));
        eq("unknown pct empty", "", ReaderBars.item(ReaderBars.PCT, e, ZH));
        eq("unknown battery empty", "", ReaderBars.item(ReaderBars.BATT, e, ZH));
        eq("unknown session empty", "", ReaderBars.item(ReaderBars.SESSION, e, ZH));
        // 页码超出范围不越界
        eq("page clamp", "300 / 300 · 100%", ReaderBars.item(ReaderBars.PAGE_PCT, st(999, 300), ZH));
        // 时长格式
        eq("dur 0", "0 分钟", ReaderBars.dur(0, ZH));
        eq("dur 59.4 min", "59 分钟", ReaderBars.dur(59 * 60_000L + 24_000, ZH));
        eq("dur 60 min", "1 小时", ReaderBars.dur(60 * 60_000L, ZH));
        eq("dur 61 min", "1 小时 1 分钟", ReaderBars.dur(61 * 60_000L, ZH));
        // 翻译：按句子查表再填数
        ReaderBars.Tr en = new ReaderBars.Tr() { public String t(String z) {
            if ("本章还剩 {0} 页".equals(z)) return "{0} pages left in chapter";
            if ("，约 {0} 分钟".equals(z)) return ", about {0} min";
            return z;
        } };
        ReaderBars.State es = st(4, 300); es.chLeft = 7; es.estChMs = 7 * 60_000;
        eq("english classic left", "7 pages left in chapter, about 7 min", ReaderBars.cell(c.foot.cells.get(0), es, en));
        // 一格几项：空的跳过
        ReaderBars.State nb = st(4, 300); nb.batt = -1;
        eq("cell skips empty items", "5 / 300  ·  21:05", ReaderBars.cell(Arrays.asList(ReaderBars.PAGE, ReaderBars.BATT, ReaderBars.TIME), nb, ZH));
        eq("empty cell", "", ReaderBars.cell(java.util.Collections.<String>emptyList(), nb, ZH));

        // ---------------- 经典“约 M 分钟”
        eq("est mins unknown", 0L, ReaderBars.estMins(5, -1));
        eq("est mins last page", 0L, ReaderBars.estMins(0, 600_000));
        eq("est mins rounds", 3L, ReaderBars.estMins(5, 150_000));
        eq("est mins under 30 s hidden", 0L, ReaderBars.estMins(5, 20_000));
        eq("est mins 600+ hidden", 0L, ReaderBars.estMins(500, 600 * 60_000.0));

        // ---------------- 三格分宽度
        float[] r = ReaderBars.alloc(1000, 8, 300, 0, 200);
        eq("no center: right natural", 200f, r[2]);
        eq("no center: left natural when it fits", 300f, r[0]);
        r = ReaderBars.alloc(1000, 8, 2000, 0, 200);
        eq("no center: long left gets the rest (like old weight=1)", 792f, r[0]);
        r = ReaderBars.alloc(1000, 8, 100, 200, 100);
        eq("center natural", 200f, r[1]);
        r = ReaderBars.alloc(1000, 8, 450, 2000, 100);
        ok("long center keeps at least a third", r[1] >= 333f && r[1] < 1000f);
        ok("sides fit beside center", r[0] + r[1] + r[2] + 2 * 8 <= 1000.5f);
        r = ReaderBars.alloc(1000, 8, 0, 2000, 0);
        eq("only center: whole width", 1000f, r[1]);
        r = ReaderBars.alloc(1000, 8, 0, 0, 1500);
        eq("right longer than bar", 1000f, r[2]);
        eq("and left gets nothing", 0f, r[0]);

        // ---------------- 长书名省略（每个字宽 1；图标记号整个算 2）
        ReaderBars.Measure m = new ReaderBars.Measure() { public float w(String x) {
            float n = 0; for (String u : ReaderBars.units(x)) n += u.charAt(0) == ReaderBars.ICON_A ? 2 : 1; return n;
        } };
        eq("fits: unchanged", "三体", ReaderBars.ellipsize("三体", 5, m));
        eq("long title ellipsized", "地球往事三部曲之…", ReaderBars.ellipsize("地球往事三部曲之一三体", 9, m));
        eq("trailing separator dropped before …", "42 / 300…", ReaderBars.ellipsize("42 / 300  ·  21:05", 9, m));
        String withIcon = "21:05  ·  " + ReaderBars.item(ReaderBars.BATT_ICON, st(0, 1), ZH);
        String el = ReaderBars.ellipsize(withIcon, 9, m);
        ok("icon never cut in half: " + el, el.indexOf(ReaderBars.ICON_A) < 0 || el.indexOf(ReaderBars.ICON_B) > el.indexOf(ReaderBars.ICON_A));
        eq("no room at all", "", ReaderBars.ellipsize("三体", 0, m));
        eq("surrogate pair kept whole", 2, ReaderBars.units("𠀀a").size());

        // ---------------- 正文让位（分页高度）
        int baseTop = 68, baseBot = 60;   // dp(34) / dp(30) at density 2
        int[] p = ReaderBars.pads(c, false, baseTop, baseBot, 12, 12, 34, 14, 10, 0, 8);
        eq("classic keeps old top", baseTop, p[0]);
        eq("classic keeps old bottom (even if the 12sp line is tall)", baseBot, p[1]);
        p = ReaderBars.pads(c, false, baseTop, baseBot, 12, 12, 80, 14, 10, 0, 8);
        eq("classic keeps old bottom with a big UI scale", baseBot, p[1]);
        ReaderBars.Scheme k = ReaderBars.preset("koreader");
        p = ReaderBars.pads(k, false, baseTop, baseBot, 12, 12, 34, 14, 10, 0, 8);
        eq("koreader top: header fits in the old top margin", baseTop, p[0]);
        eq("koreader bottom: footer + progress", 12 + 34 + 14 + 8, p[1]);
        p = ReaderBars.pads(k, false, baseTop, baseBot, 44, 12, 34, 14, 10, 16, 8);
        eq("header under the status bar + gap pushes the text down", 44 + 34 + 16 + 8, p[0]);
        p = ReaderBars.pads(k, true, baseTop, baseBot, 44, 12, 34, 14, 10, 16, 8);
        eq("minimal mode: old margins", baseTop, p[0]);
        eq("minimal mode: old margins bottom", baseBot, p[1]);
        ReaderBars.Scheme big = ReaderBars.preset("classic"); big.size = 16;
        p = ReaderBars.pads(big, false, baseTop, baseBot, 12, 12, 45, 14, 10, 0, 8);
        eq("bigger footer font takes more room", 12 + 45 + 8, p[1]);
        ReaderBars.Scheme noFoot = ReaderBars.preset("classic"); noFoot.foot.on = false;
        p = ReaderBars.pads(noFoot, false, baseTop, baseBot, 12, 12, 34, 14, 10, 0, 8);
        eq("hidden footer: old bottom (no reflow surprise)", baseBot, p[1]);
        ReaderBars.Scheme full = ReaderBars.preset("full");
        p = ReaderBars.pads(full, false, baseTop, baseBot, 12, 12, 34, 14, 10, 0, 8);
        eq("full: footer + progress + separator", 12 + 34 + 14 + 10 + 8, p[1]);
        eq("full: header + separator fits old top", baseTop, p[0]);
        // 横屏 / 竖排：留白只跟方案和屏幕边距有关，和正文方向无关——同一方案两次算出一样的数
        int[] land = ReaderBars.pads(full, false, 40, 40, 12, 12, 34, 14, 10, 0, 8);
        eq("landscape small margins: top grows", 12 + 34 + 10 + 8, land[0]);
        eq("landscape small margins: bottom grows", 12 + 34 + 14 + 10 + 8, land[1]);

        // ---------------- 进度条与刻度
        ReaderBars.State ps = st(49, 100); ps.chPage = 4; ps.chTotal = 10;
        eq("book progress", 0.5f, ReaderBars.progress(full, ps));
        ReaderBars.Scheme chp = ReaderBars.preset("full"); chp.prog = ReaderBars.PROG_CHAPTER;
        eq("chapter progress", 0.5f, ReaderBars.progress(chp, ps));
        eq("progress unknown", -1f, ReaderBars.progress(full, st(-1, 0)));
        float[] t = ReaderBars.ticks(new int[] { 0, 10, 11, 50, 100, 120 }, 100, 0.05f);
        eq("ticks skip first, too close and out of range", "[0.1, 0.5]", Arrays.toString(t));

        // ---------------- 存取
        for (String id : ReaderBars.PRESETS) {
            ReaderBars.Scheme sc = ReaderBars.preset(id);
            ReaderBars.Scheme back = ReaderBars.parse(ReaderBars.serialize(sc));
            ok("round trip " + id, sc.sameAs(back));
            eq("preset index " + id, Arrays.asList(ReaderBars.PRESETS).indexOf(id), ReaderBars.presetIndex(back));
        }
        ReaderBars.Scheme cu = ReaderBars.preset("full");
        cu.name = "我的;方案|1,=:%";
        cu.head.set(1, ReaderBars.TEXT + "a;b|c,d=e:f%g\nh", ReaderBars.TITLE);
        cu.size = 15; cu.bold = true; cu.gap = 8; cu.gray = 2; cu.prog = 2; cu.progAt = 0; cu.ticks = false;
        ReaderBars.Scheme cb = ReaderBars.parse(ReaderBars.serialize(cu));
        eq("name with special chars", cu.name, cb.name);
        eq("custom text with special chars", cu.head.cells.get(1), cb.head.cells.get(1));
        ok("custom round trip", cu.sameAs(cb));
        eq("custom is not a preset", -1, ReaderBars.presetIndex(cb));
        // 兼容：老设置（没有 bars 键）、坏数据、未来版本多出来的项目
        ok("null = classic", ReaderBars.parse(null).sameAs(ReaderBars.preset("classic")));
        ok("garbage = classic", ReaderBars.parse("{\"x\":1}").sameAs(ReaderBars.preset("classic")));
        ok("bad number = classic", ReaderBars.parse("v=1;sz=abc").sameAs(ReaderBars.preset("classic")));
        ReaderBars.Scheme fut = ReaderBars.parse("v=2;n=x;h=1:wifi,title||;f=0:|page|;sz=99;zz=1");
        eq("unknown item dropped, known kept", Arrays.asList(ReaderBars.TITLE), fut.head.cells.get(0));
        eq("size clamped", 16, fut.size);
        ok("footer off kept", !fut.foot.on);
        List<ReaderBars.Scheme> l = ReaderBars.parseList(ReaderBars.serialize(cu) + "\n" + ReaderBars.serialize(ReaderBars.preset("kindle")) + "\njunk");
        eq("saved list", 2, l.size());
        ok("saved list round trip", ReaderBars.parseList(ReaderBars.serializeList(l)).get(0).sameAs(cu));
        ok("uses", full.uses(ReaderBars.EST_CH) && !c.uses(ReaderBars.EST_CH));
        ReaderBars.Scheme hiddenHead = ReaderBars.preset("full"); hiddenHead.head.on = false;
        ok("hidden header items not used", !hiddenHead.uses(ReaderBars.TITLE));

        // ---------------- FB #492：打开空页眉/页脚自动补默认项 + 极简全屏冲突解除
        ReaderBars.Scheme classicOpenHead = ReaderBars.preset("classic");
        ok("classic header initially empty", classicOpenHead.head.empty() && !classicOpenHead.headVisible());
        classicOpenHead.head.on = true;
        ok("ensureDefaultCells fills empty header", ReaderBars.ensureDefaultCells(classicOpenHead.head, true));
        ok("header now visible with title and chapter", classicOpenHead.headVisible()
            && classicOpenHead.head.cells.get(0).contains(ReaderBars.TITLE)
            && classicOpenHead.head.cells.get(2).contains(ReaderBars.CHAPTER));
        ok("ensureDefaultCells does not overwrite non-empty header", !ReaderBars.ensureDefaultCells(classicOpenHead.head, true));
        ReaderBars.Bar emptyFoot = new ReaderBars.Bar();
        emptyFoot.on = true;
        ok("ensureDefaultCells fills empty footer", ReaderBars.ensureDefaultCells(emptyFoot, false));
        ok("footer now shows default items", emptyFoot.shows() && emptyFoot.cells.get(2).contains(ReaderBars.PAGE_PCT));
        ok("shouldClearMinimal when minimal=true and bars visible", ReaderBars.shouldClearMinimal(true, classicOpenHead));
        ok("shouldClearMinimal false when minimal=false", !ReaderBars.shouldClearMinimal(false, classicOpenHead));
        ReaderBars.Scheme allHidden = ReaderBars.preset("classic");
        allHidden.head.on = false; allHidden.foot.on = false; allHidden.prog = ReaderBars.PROG_NONE;
        ok("shouldClearMinimal false when scheme hides both bars", !ReaderBars.shouldClearMinimal(true, allHidden));
        ReaderBars.Scheme copy = cu.copy(); copy.head.cells.get(1).clear();
        ok("copy is deep", !cu.head.cells.get(1).isEmpty());

        // ---------------- KOReader 风格底栏：精确百分比、快捷模式、独立项开关、安全留白
        ReaderBars.State koSt = st(11, 340);
        eq("page pct dec 12/340", "12/340 · 3.5%", ReaderBars.item(ReaderBars.PAGE_PCT_DEC, koSt, ZH));
        eq("page pct dec 340/340", "340/340 · 100%", ReaderBars.item(ReaderBars.PAGE_PCT_DEC, st(339, 340), ZH));
        eq("page pct dec 1/300", "1/300 · 0.3%", ReaderBars.item(ReaderBars.PAGE_PCT_DEC, st(0, 300), ZH));
        eq("page pct dec unknown", "分页中…", ReaderBars.item(ReaderBars.PAGE_PCT_DEC, st(-1, 0), ZH));

        // 快捷模式往返与页眉保留
        eq("classic footMode", ReaderBars.FOOT_MODE_CLASSIC, ReaderBars.footMode(c, false));
        eq("classic minimal footMode", ReaderBars.FOOT_MODE_HIDDEN, ReaderBars.footMode(c, true));
        ReaderBars.Scheme withHead = ReaderBars.preset("classic");
        withHead.head.on = true; withHead.head.set(0, ReaderBars.TITLE);
        ReaderBars.Scheme mHid = ReaderBars.withFootMode(withHead, ReaderBars.FOOT_MODE_HIDDEN);
        eq("hidden mode", ReaderBars.FOOT_MODE_HIDDEN, ReaderBars.footMode(mHid, false));
        ok("hidden mode hides foot but keeps head", !mHid.footVisible() && mHid.headVisible());
        ReaderBars.Scheme mCmp = ReaderBars.withFootMode(withHead, ReaderBars.FOOT_MODE_COMPACT);
        eq("compact mode", ReaderBars.FOOT_MODE_COMPACT, ReaderBars.footMode(mCmp, false));
        ok("compact has prog + pagePct + pure black", ReaderBars.hasFootProg(mCmp) && ReaderBars.hasFootPagePct(mCmp)
            && !ReaderBars.hasFootChapter(mCmp) && !ReaderBars.hasFootTime(mCmp) && !ReaderBars.hasFootBatt(mCmp)
            && mCmp.gray == ReaderBars.GRAY_BLACK && mCmp.headVisible());
        eq("compact center text", "12/340 · 3.5%", ReaderBars.cell(mCmp.foot.cells.get(1), koSt, ZH));
        ReaderBars.Scheme mFull = ReaderBars.withFootMode(c, ReaderBars.FOOT_MODE_FULL);
        eq("full mode", ReaderBars.FOOT_MODE_FULL, ReaderBars.footMode(mFull, false));
        ok("full has all 5 items + pure black", ReaderBars.hasFootProg(mFull) && ReaderBars.hasFootChapter(mFull)
            && ReaderBars.hasFootPagePct(mFull) && ReaderBars.hasFootTime(mFull) && ReaderBars.hasFootBatt(mFull)
            && mFull.gray == ReaderBars.GRAY_BLACK);
        eq("full left chapter", "第一章 科学边界", left(mFull, koSt));
        eq("full right status", "12/340 · 3.5%  ·  21:05  ·  87%", right(mFull, koSt));
        ReaderBars.Scheme mBack = ReaderBars.withFootMode(mFull, ReaderBars.FOOT_MODE_CLASSIC);
        eq("back to classic mode", ReaderBars.FOOT_MODE_CLASSIC, ReaderBars.footMode(mBack, false));
        ok("back to classic equals preset", mBack.sameAs(ReaderBars.preset("classic")));

        // 5 个独立开关（含经典方案 CLOCK_BATT 拆分）
        ReaderBars.Scheme noTime = ReaderBars.setFootTime(c, false);
        ok("classic split CLOCK_BATT -> keep batt", !ReaderBars.hasFootTime(noTime) && ReaderBars.hasFootBatt(noTime) && ReaderBars.hasFootPagePct(noTime));
        eq("classic noTime footMode custom", ReaderBars.FOOT_MODE_CUSTOM, ReaderBars.footMode(noTime, false));
        ReaderBars.Scheme noBatt = ReaderBars.setFootBatt(c, false);
        ok("classic split CLOCK_BATT -> keep time", ReaderBars.hasFootTime(noBatt) && !ReaderBars.hasFootBatt(noBatt) && ReaderBars.hasFootPagePct(noBatt));
        ReaderBars.Scheme progOnly = ReaderBars.setFootProg(mHid, true);
        ok("prog-only footer visible", progOnly.footVisible() && !progOnly.foot.shows() && ReaderBars.hasFootProg(progOnly));
        ReaderBars.Scheme built = ReaderBars.setFootBatt(ReaderBars.setFootTime(ReaderBars.setFootPagePct(ReaderBars.setFootChapter(progOnly, true), true), true), true);
        eq("built from hidden matches full", ReaderBars.FOOT_MODE_FULL, ReaderBars.footMode(built, false));
        ok("built round-trip serialize", built.sameAs(ReaderBars.parse(ReaderBars.serialize(built))));
        ReaderBars.Scheme cleared = ReaderBars.setFootProg(ReaderBars.setFootBatt(ReaderBars.setFootTime(ReaderBars.setFootPagePct(ReaderBars.setFootChapter(built, false), false), false), false), false);
        eq("turning off all 5 hides footer", ReaderBars.FOOT_MODE_HIDDEN, ReaderBars.footMode(cleared, false));
        ok("cleared footer not visible", !cleared.footVisible());

        // 安全留白：小上下边距 / 大字号 / 横屏 / 无进度条自定义底栏都不遮挡正文最后一行
        int[] pCmp = ReaderBars.pads(mCmp, false, 36, 40, 12, 12, 34, 14, 10, 0, 8);
        eq("compact small margin reserves safe bottom", 12 + 34 + 14 + 8, pCmp[1]);
        int[] pFull = ReaderBars.pads(mFull, false, 36, 40, 12, 12, 48, 14, 10, 0, 8);
        eq("full large text reserves safe bottom", 12 + 48 + 14 + 8, pFull[1]);
        ReaderBars.Scheme customNoProg = ReaderBars.setFootProg(mFull, false);
        int[] pCustom = ReaderBars.pads(customNoProg, false, 36, 40, 12, 12, 36, 14, 10, 0, 8);
        eq("custom 12sp no-prog still reserves safe bottom", 12 + 36 + 8, pCustom[1]);
        int[] pProgOnly = ReaderBars.pads(progOnly, false, 36, 20, 12, 12, 34, 14, 10, 0, 8);
        eq("prog-only reserves prog height", 12 + 14 + 8, pProgOnly[1]);

        if (fail == 0) System.out.println("ReaderBarsTest: ok");
        else { System.out.println("ReaderBarsTest: " + fail + " failed"); System.exit(1); }
    }
}
