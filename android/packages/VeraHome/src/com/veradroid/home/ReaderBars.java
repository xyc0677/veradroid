package com.veradroid.home;

import java.util.ArrayList;
import java.util.List;

/**
 * 自带阅读器的页眉页脚（批 C，docs/reader-roadmap.md）：方案（上下两条、每条左 / 中 / 右三格、每格放几项）、
 * 每一项的取值和格式、三格怎么分宽度、长文字怎么省略、页眉页脚要让正文让出多少高度、方案的存取。
 * 纯 Java（不碰 Android），tests-jvm/ReaderBarsTest 在 JVM 上测；画在 {@link ReaderBarsView}，设置面板在 {@link ReaderBarsSheet}。
 *
 * 墨水屏：这里只算字，不计时。时间、电量只在翻页（ReaderActivity 调 paintBars）时取一次，停在一页时页眉页脚不变、不刷屏。
 *
 * 默认方案“经典”= 升级前的页脚：左“本章还剩 N 页，约 M 分钟”，右“页 / 总页 · 百分比  ·  时间 · 电量”，字号 12，没有页眉。
 */
final class ReaderBars {
    private ReaderBars() { }

    /** 界面语言：ReaderActivity 传 L.t；测试里原样返回（中文就是源文字）。 */
    interface Tr { String t(String zh); }
    static final Tr ZH = new Tr() { public String t(String zh) { return zh; } };

    // ------------------------------------------------------------------ 项目

    static final String TITLE = "title", AUTHOR = "author", CHAPTER = "chapter",
        PAGE = "page", PAGE_PCT = "pagepct", PAGE_PCT_DEC = "pagepct1", CH_PAGE = "chpage", CH_LEFT = "chleft", CH_LEFT_EST = "chleftest", BOOK_LEFT = "bookleft",
        PCT = "pct", CH_PCT = "chpct", TIME = "time", BATT = "batt", BATT_ICON = "batticon", CLOCK_BATT = "clockbatt",
        SESSION = "session", BOOK_TIME = "booktime", EST_CH = "estch", EST_BOOK = "estbook";
    /** 自定义文字：项目代码是 "text:" + 文字。 */
    static final String TEXT = "text:";

    /** 设置面板里能选的项目（顺序即列表顺序）。 */
    static final String[] ITEMS = { TITLE, AUTHOR, CHAPTER, PAGE, PAGE_PCT, PAGE_PCT_DEC, CH_PAGE, CH_LEFT, CH_LEFT_EST, BOOK_LEFT, PCT, CH_PCT,
        TIME, BATT, BATT_ICON, CLOCK_BATT, SESSION, BOOK_TIME, EST_CH, EST_BOOK };
    static final String[] ITEM_L = { "书名", "作者", "章节名", "页码 / 总页", "页码 · 百分比", "页码 · 精确百分比", "本章页码 / 本章总页", "本章剩余页", "本章剩余页（约几分钟）", "全书剩余页", "全书百分比", "本章百分比",
        "时间", "电量（数字）", "电量（图标）", "时间 · 电量", "已读时长（本次）", "已读时长（本书）", "预计剩余（本章）", "预计剩余（全书）" };

    static boolean known(String code) {
        if (code == null) return false;
        if (code.startsWith(TEXT)) return true;
        for (String s : ITEMS) if (s.equals(code)) return true;
        return false;
    }

    static String label(String code, Tr tr) {
        if (code == null) return "";
        if (code.startsWith(TEXT)) return tr.t("文字") + "“" + code.substring(TEXT.length()) + "”";
        for (int i = 0; i < ITEMS.length; i++) if (ITEMS[i].equals(code)) return tr.t(ITEM_L[i]);
        return code;
    }

    /** 一格里各项之间的分隔（和升级前页脚右边“页码 · 百分比”与“时间 · 电量”之间的一样）。 */
    static final String JOIN = "  ·  ";

    /** 电量图标在文字里的记号：ICON_A + 电量数字（充电时后面加 +）+ ICON_B，ReaderBarsView 换成一个小电池。 */
    static final char ICON_A = '', ICON_B = '';

    // ------------------------------------------------------------------ 取值

    /** 这一页要显示的数（ReaderActivity 每次翻页时填一份）。-1 / null = 不知道。 */
    static final class State {
        String title = "", author = "", chapter = "";
        int page = -1, total = 0;          // page 从 0 数；total <= 0 = 还没分完页
        int chPage = -1, chTotal = 0;      // 本章第几页（从 0 数）/ 本章几页
        int chLeft = -1;                   // 本章当前页后面还有几页
        /** 还没分完页时“本章剩余页”位置先放的字（上次记下的那句、章名或“分页中…”），和升级前一样。 */
        String leftOverride;
        String clock = "";
        int batt = -1; boolean charging;
        long sessionMs = -1, bookMs = -1;  // 已读时长：这次 / 这本书
        double estChMs = -1, estBookMs = -1;   // 预计剩余（按阅读速度，ReadStore.estimate）
    }

    static String item(String code, State s, Tr tr) {
        if (code == null || s == null) return "";
        if (code.startsWith(TEXT)) return code.substring(TEXT.length());
        if (TITLE.equals(code)) return nz(s.title);
        if (AUTHOR.equals(code)) return nz(s.author);
        if (CHAPTER.equals(code)) return nz(s.chapter);
        if (PAGE.equals(code)) return s.total > 0 ? pageNo(s) + " / " + s.total : tr.t("分页中…");
        if (PAGE_PCT.equals(code)) return s.total > 0 ? pageNo(s) + " / " + s.total + " · " + pct(s) + "%" : tr.t("分页中…");
        if (PAGE_PCT_DEC.equals(code)) return s.total > 0 ? pageNo(s) + "/" + s.total + " · " + pct1(s) + "%" : tr.t("分页中…");
        if (CH_PAGE.equals(code)) return s.chTotal > 0 && s.chPage >= 0 ? (Math.min(s.chPage, s.chTotal - 1) + 1) + " / " + s.chTotal : "";
        if (CH_LEFT.equals(code)) return chLeft(s, tr);
        if (CH_LEFT_EST.equals(code)) {
            if (s.chLeft < 0) return nz(s.leftOverride);
            String left = chLeft(s, tr);
            long mins = estMins(s.chLeft, s.estChMs);
            if (mins > 0) left += tr.t("，约 {0} 分钟").replace("{0}", String.valueOf(mins));
            return left;
        }
        if (BOOK_LEFT.equals(code)) return s.total > 0 ? tr.t("全书还剩 {0} 页").replace("{0}", String.valueOf(Math.max(0, s.total - pageNo(s)))) : "";
        if (PCT.equals(code)) return s.total > 0 ? pct(s) + "%" : "";
        if (CH_PCT.equals(code)) return s.chTotal > 0 && s.chPage >= 0
            ? tr.t("本章 {0}%").replace("{0}", String.valueOf(Math.min(100, (Math.min(s.chPage, s.chTotal - 1) + 1) * 100 / s.chTotal))) : "";
        if (TIME.equals(code)) return nz(s.clock);
        if (BATT.equals(code)) return s.batt < 0 ? "" : s.batt + "%" + (s.charging ? "+" : "");
        if (BATT_ICON.equals(code)) return s.batt < 0 ? "" : ICON_A + String.valueOf(s.batt) + (s.charging ? "+" : "") + ICON_B;
        if (CLOCK_BATT.equals(code)) {
            // 和升级前的 footStatus 一模一样
            String clk = nz(s.clock);
            if (s.batt < 0) return clk;
            String bat = s.batt + "%" + (s.charging ? "+" : "");
            return clk.length() > 0 ? clk + " · " + bat : bat;
        }
        if (SESSION.equals(code)) return s.sessionMs < 0 ? "" : tr.t("本次 {0}").replace("{0}", dur(s.sessionMs, tr));
        if (BOOK_TIME.equals(code)) return s.bookMs < 0 ? "" : tr.t("本书 {0}").replace("{0}", dur(s.bookMs, tr));
        if (EST_CH.equals(code)) {
            if (s.chLeft == 0) return tr.t("本章最后一页");
            if (s.estChMs < 0) return chLeft(s, tr);     // 还不知道速度：先给页数
            return s.estChMs < 60_000 ? tr.t("本章不到 1 分钟") : tr.t("本章约 {0}").replace("{0}", dur((long) s.estChMs, tr));
        }
        if (EST_BOOK.equals(code)) {
            if (s.estBookMs < 0) return item(BOOK_LEFT, s, tr);
            return s.estBookMs < 60_000 ? tr.t("全书不到 1 分钟") : tr.t("全书约 {0}").replace("{0}", dur((long) s.estBookMs, tr));
        }
        return "";
    }

    private static String nz(String s) { return s == null ? "" : s.trim(); }
    private static int pageNo(State s) { return Math.max(0, Math.min(s.page, s.total - 1)) + 1; }
    private static int pct(State s) { return Math.min(100, pageNo(s) * 100 / s.total); }
    /** 精确到 0.1%（对标 KOReader 底栏 12/340 · 3.5%）；满 100% 不带小数位。 */
    private static String pct1(State s) {
        long tenths = Math.min(1000L, Math.round(pageNo(s) * 1000.0 / s.total));
        if (tenths >= 1000L) return "100";
        return (tenths / 10L) + "." + (tenths % 10L);
    }

    private static String chLeft(State s, Tr tr) {
        if (s.chLeft < 0) return "";
        return s.chLeft == 0 ? tr.t("本章最后一页") : tr.t("本章还剩 {0} 页").replace("{0}", String.valueOf(s.chLeft));
    }

    /** 经典页脚“，约 M 分钟”：本章还有页、知道速度时按预计剩余取整，1–599 分钟才显示，否则 0（格式和升级前一样）。 */
    static long estMins(int remain, double estChMs) {
        if (remain <= 0 || estChMs < 0) return 0;
        long mins = Math.round(estChMs / 60000.0);
        return mins >= 1 && mins < 600 ? mins : 0;
    }

    /** 时长：不到 1 小时“N 分钟”，否则“H 小时 M 分钟”（整点“H 小时”）。 */
    static String dur(long ms, Tr tr) {
        long mins = Math.max(0, Math.round(ms / 60000.0));
        if (mins < 60) return tr.t("{0} 分钟").replace("{0}", String.valueOf(mins));
        long h = mins / 60, m = mins % 60;
        if (m == 0) return tr.t("{0} 小时").replace("{0}", String.valueOf(h));
        return tr.t("{0} 小时 {1} 分钟").replace("{0}", String.valueOf(h)).replace("{1}", String.valueOf(m));
    }

    /** 一格：各项取值，空的跳过，用 JOIN 连起来。 */
    static String cell(List<String> codes, State s, Tr tr) {
        if (codes == null || codes.isEmpty()) return "";
        StringBuilder b = new StringBuilder();
        for (String c : codes) {
            String v = item(c, s, tr);
            if (v == null || v.length() == 0) continue;
            if (b.length() > 0) b.append(JOIN);
            b.append(v);
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ 预计剩余 / 已读时长（ReaderActivity.barsEstimate 从 ReadStore.estimate 填）

    static final class Est {
        double chMs = -1, bookMs = -1;   // 本章 / 全书预计剩余
        long readMs = -1;                 // 这本书一共读了多久（含这次还没写盘的）
    }

    // ------------------------------------------------------------------ 方案

    static final class Bar {
        boolean on;
        final List<List<String>> cells = new ArrayList<List<String>>();
        Bar() { for (int i = 0; i < 3; i++) cells.add(new ArrayList<String>()); }
        boolean empty() { for (List<String> c : cells) if (!c.isEmpty()) return false; return true; }
        /** 显示且至少一格有项目。 */
        boolean shows() { return on && !empty(); }
        Bar set(int i, String... codes) { cells.get(i).clear(); for (String c : codes) cells.get(i).add(c); return this; }
    }

    /** 打开原本全空的页眉 / 页脚时自动补默认内容，避免用户切到“显示”直接点完成后什么都看不见（FB #492）。 */
    static boolean ensureDefaultCells(Bar bar, boolean isHead) {
        if (bar == null || !bar.on || !bar.empty()) return false;
        if (isHead) bar.set(0, TITLE).set(2, CHAPTER);
        else bar.set(0, CH_LEFT_EST).set(2, PAGE_PCT, CLOCK_BATT);
        return true;
    }

    /** 开着“极简全屏”时用户在页眉页脚设置里配了可见方案并点完成：自动退出极简全屏，避免设置看起来不生效（FB #492）。 */
    static boolean shouldClearMinimal(boolean minimal, Scheme s) {
        return minimal && s != null && (s.headVisible() || s.footVisible());
    }

    static final int GRAY_BLACK = 0, GRAY_DARK = 1, GRAY_MID = 2;
    static final int PROG_NONE = 0, PROG_BOOK = 1, PROG_CHAPTER = 2;
    static final int AT_HEAD = 0, AT_FOOT = 1;
    static final int[] SIZES = { 10, 11, 12, 13, 14, 15, 16 };
    static final int[] GAPS = { 0, 4, 8, 12 };

    static final class Scheme {
        String name = "";
        final Bar head = new Bar(), foot = new Bar();
        int size = 12;          // sp，10–16
        boolean bold;
        int gap;                // 与正文的额外间距 dp
        boolean sep;            // 分隔线
        int gray;               // 0 黑 1 深灰 2 灰
        int prog;               // 进度条：0 无 1 全书 2 本章
        int progAt = AT_FOOT;   // 0 页眉下 1 页脚上
        boolean ticks;          // 全书进度条上的章节刻度

        Scheme copy() { return parse(serialize(this)); }
        boolean uses(String code) {
            for (Bar b : new Bar[] { head, foot }) {
                if (!b.on) continue;
                for (List<String> c : b.cells) if (c.contains(code)) return true;
            }
            return false;
        }
        boolean progAtHead() { return prog != PROG_NONE && progAt == AT_HEAD; }
        boolean progAtFoot() { return prog != PROG_NONE && progAt == AT_FOOT; }
        /** 页眉那条 View 要不要出来（页眉本身，或者放在页眉下的进度条）。 */
        boolean headVisible() { return head.shows() || progAtHead(); }
        boolean footVisible() { return foot.shows() || progAtFoot(); }
        boolean sameAs(Scheme o) { return o != null && serialize(this).equals(serialize(o)); }
    }

    static final String[] PRESETS = { "minimal", "classic", "full", "koreader", "kindle" };
    static final String[] PRESET_L = { "极简", "经典", "信息全", "仿 KOReader", "仿 Kindle" };
    static final String DEFAULT = "classic";

    static Scheme preset(String id) {
        Scheme s = new Scheme();
        s.foot.on = true;
        if ("minimal".equals(id)) {
            s.name = "极简";
            s.foot.set(1, PAGE);
        } else if ("full".equals(id)) {
            s.name = "信息全";
            s.head.on = true;
            s.head.set(0, TITLE).set(2, CHAPTER);
            s.foot.set(0, CH_PAGE, EST_CH).set(1, TIME).set(2, PAGE, PCT, BATT);
            s.sep = true;
            s.prog = PROG_BOOK; s.progAt = AT_FOOT; s.ticks = true;
        } else if ("koreader".equals(id)) {
            s.name = "仿 KOReader";
            s.head.on = true;
            s.head.set(1, TITLE, CHAPTER);
            s.foot.set(0, PAGE).set(2, TIME, BATT_ICON);
            s.gray = GRAY_DARK;
            s.prog = PROG_BOOK; s.progAt = AT_FOOT; s.ticks = true;
        } else if ("kindle".equals(id)) {
            s.name = "仿 Kindle";
            s.foot.set(0, EST_CH).set(2, PCT);
            s.gray = GRAY_DARK;
        } else {   // classic：升级前的页脚
            s.name = "经典";
            s.foot.set(0, CH_LEFT_EST).set(2, PAGE_PCT, CLOCK_BATT);
        }
        return s;
    }

    /** 这个方案和哪个预设一样（名字不算）；都不是返回 -1。 */
    static int presetIndex(Scheme s) {
        for (int i = 0; i < PRESETS.length; i++) {
            Scheme p = preset(PRESETS[i]);
            p.name = s.name;
            if (p.sameAs(s)) return i;
        }
        return -1;
    }

    // ------------------------------------------------------------------ KOReader 风格底栏快捷模式与单项开关

    static final int FOOT_MODE_CUSTOM = -1, FOOT_MODE_HIDDEN = 0, FOOT_MODE_COMPACT = 1, FOOT_MODE_CLASSIC = 2, FOOT_MODE_FULL = 3;
    static final String[] FOOT_MODE_L = { "隐藏", "精简", "经典", "完整" };

    /** 当前底栏属于哪种快捷模式（隐藏 / 精简 / 经典 / 完整；其余自定义组合返回 FOOT_MODE_CUSTOM）。 */
    static int footMode(Scheme s, boolean minimal) {
        if (minimal || s == null || !s.footVisible()) return FOOT_MODE_HIDDEN;
        if (s.foot.on && !s.sep && s.progAtFoot()
            && s.foot.cells.get(0).isEmpty()
            && listEq(s.foot.cells.get(1), PAGE_PCT_DEC)
            && s.foot.cells.get(2).isEmpty()) return FOOT_MODE_COMPACT;
        if (isClassicFoot(s)) return FOOT_MODE_CLASSIC;
        if (s.foot.on && !s.sep && s.progAtFoot()
            && listEq(s.foot.cells.get(0), CHAPTER)
            && s.foot.cells.get(1).isEmpty()
            && listEq(s.foot.cells.get(2), PAGE_PCT_DEC, TIME, BATT)) return FOOT_MODE_FULL;
        return FOOT_MODE_CUSTOM;
    }

    /** 切换底栏快捷模式（保留已有页眉配置；返回新副本）。 */
    static Scheme withFootMode(Scheme base, int mode) {
        Scheme s = base == null ? preset(DEFAULT) : base.copy();
        if (mode == FOOT_MODE_HIDDEN) {
            s.foot.on = false;
            if (s.progAt == AT_FOOT) s.prog = PROG_NONE;
        } else if (mode == FOOT_MODE_COMPACT) {
            s.foot.on = true;
            s.foot.set(0); s.foot.set(1, PAGE_PCT_DEC); s.foot.set(2);
            s.prog = s.prog == PROG_CHAPTER ? PROG_CHAPTER : PROG_BOOK;
            s.progAt = AT_FOOT; s.ticks = true;
            s.gray = GRAY_BLACK; s.sep = false;
        } else if (mode == FOOT_MODE_CLASSIC) {
            s.foot.on = true;
            s.foot.set(0, CH_LEFT_EST); s.foot.set(1); s.foot.set(2, PAGE_PCT, CLOCK_BATT);
            if (s.progAt == AT_FOOT) { s.prog = PROG_NONE; s.ticks = false; }
            s.size = 12; s.gap = 0; s.sep = false; s.gray = GRAY_BLACK;
        } else if (mode == FOOT_MODE_FULL) {
            s.foot.on = true;
            s.foot.set(0, CHAPTER); s.foot.set(1); s.foot.set(2, PAGE_PCT_DEC, TIME, BATT);
            s.prog = s.prog == PROG_CHAPTER ? PROG_CHAPTER : PROG_BOOK;
            s.progAt = AT_FOOT; s.ticks = true;
            s.gray = GRAY_BLACK; s.sep = false;
        }
        return s;
    }

    static boolean hasFootProg(Scheme s) { return s != null && s.progAtFoot(); }
    static boolean hasFootChapter(Scheme s) { return s != null && s.foot.on && barHasAny(s.foot, CHAPTER); }
    static boolean hasFootPagePct(Scheme s) { return s != null && s.foot.on && barHasAny(s.foot, PAGE_PCT_DEC, PAGE_PCT, PAGE, PCT); }
    static boolean hasFootTime(Scheme s) { return s != null && s.foot.on && barHasAny(s.foot, TIME, CLOCK_BATT); }
    static boolean hasFootBatt(Scheme s) { return s != null && s.foot.on && barHasAny(s.foot, BATT, BATT_ICON, CLOCK_BATT); }

    static Scheme setFootProg(Scheme base, boolean on) {
        Scheme s = base == null ? preset(DEFAULT) : base.copy();
        if (on) {
            s.prog = s.prog == PROG_CHAPTER ? PROG_CHAPTER : PROG_BOOK;
            s.progAt = AT_FOOT;
            s.ticks = true;
        } else if (s.progAt == AT_FOOT) {
            s.prog = PROG_NONE;
        }
        return s;
    }

    static Scheme setFootChapter(Scheme base, boolean on) {
        Scheme s = base == null ? preset(DEFAULT) : base.copy();
        if (on) {
            enableFootFresh(s);
            if (!barHasAny(s.foot, CHAPTER)) {
                List<String> left = s.foot.cells.get(0);
                if (left.size() < 6) left.add(0, CHAPTER);
            }
        } else {
            barRemove(s.foot, CHAPTER);
            if (s.foot.empty()) s.foot.on = false;
        }
        return s;
    }

    static Scheme setFootPagePct(Scheme base, boolean on) {
        Scheme s = base == null ? preset(DEFAULT) : base.copy();
        if (on) {
            enableFootFresh(s);
            if (!barHasAny(s.foot, PAGE_PCT_DEC, PAGE_PCT, PAGE, PCT)) {
                List<String> right = s.foot.cells.get(2);
                if (right.size() < 6) right.add(0, PAGE_PCT_DEC);
            }
        } else {
            barRemove(s.foot, PAGE_PCT_DEC, PAGE_PCT, PAGE, PCT);
            if (s.foot.empty()) s.foot.on = false;
        }
        return s;
    }

    static Scheme setFootTime(Scheme base, boolean on) {
        Scheme s = base == null ? preset(DEFAULT) : base.copy();
        if (on) {
            enableFootFresh(s);
            if (!barHasAny(s.foot, TIME, CLOCK_BATT)) {
                List<String> right = s.foot.cells.get(2);
                if (right.size() < 6) {
                    int bIdx = indexOfAny(right, BATT, BATT_ICON);
                    if (bIdx >= 0) right.add(bIdx, TIME);
                    else right.add(TIME);
                }
            }
        } else {
            barReplace(s.foot, CLOCK_BATT, BATT);
            barRemove(s.foot, TIME);
            if (s.foot.empty()) s.foot.on = false;
        }
        return s;
    }

    static Scheme setFootBatt(Scheme base, boolean on) {
        Scheme s = base == null ? preset(DEFAULT) : base.copy();
        if (on) {
            enableFootFresh(s);
            if (!barHasAny(s.foot, BATT, BATT_ICON, CLOCK_BATT)) {
                List<String> right = s.foot.cells.get(2);
                if (right.size() < 6) right.add(BATT);
            }
        } else {
            barReplace(s.foot, CLOCK_BATT, TIME);
            barRemove(s.foot, BATT, BATT_ICON);
            if (s.foot.empty()) s.foot.on = false;
        }
        return s;
    }

    /** 底栏原本隐藏时，打开某一项前清空旧的隐藏格，避免把之前藏起来的项一并复活。 */
    private static void enableFootFresh(Scheme s) {
        if (!s.foot.on) {
            for (List<String> c : s.foot.cells) c.clear();
            s.foot.on = true;
        }
    }

    private static boolean isClassicFoot(Scheme s) {
        return s != null && s.foot.on && s.size == 12 && !s.sep && s.gap == 0 && !s.progAtFoot()
            && listEq(s.foot.cells.get(0), CH_LEFT_EST)
            && s.foot.cells.get(1).isEmpty()
            && listEq(s.foot.cells.get(2), PAGE_PCT, CLOCK_BATT);
    }

    private static boolean listEq(List<String> l, String... want) {
        if (l.size() != want.length) return false;
        for (int i = 0; i < want.length; i++) if (!want[i].equals(l.get(i))) return false;
        return true;
    }

    private static boolean barHasAny(Bar b, String... codes) {
        for (List<String> c : b.cells) for (String x : codes) if (c.contains(x)) return true;
        return false;
    }

    private static void barRemove(Bar b, String... codes) {
        for (List<String> c : b.cells) for (String x : codes) c.remove(x);
    }

    private static void barReplace(Bar b, String from, String to) {
        for (List<String> c : b.cells) {
            for (int i = 0; i < c.size(); i++) if (from.equals(c.get(i))) c.set(i, to);
        }
    }

    private static int indexOfAny(List<String> l, String... codes) {
        for (int i = 0; i < l.size(); i++) for (String x : codes) if (x.equals(l.get(i))) return i;
        return -1;
    }

    // 存：一行文字 "v=1;n=名字;h=1:左|中|右;f=...;sz=12;b=0;g=0;sep=0;gr=0;pg=0;pa=1;tk=0"，格内各项用逗号隔开；
    // 名字和自定义文字里的 % ; | , : = 换行 用 %xx。没有存过 / 读不懂的一律当“经典”（老用户升级后看到的和以前一样）。

    static String serialize(Scheme s) {
        StringBuilder b = new StringBuilder("v=1");
        b.append(";n=").append(esc(s.name));
        b.append(";h=").append(bar(s.head));
        b.append(";f=").append(bar(s.foot));
        b.append(";sz=").append(s.size).append(";b=").append(s.bold ? 1 : 0).append(";g=").append(s.gap)
            .append(";sep=").append(s.sep ? 1 : 0).append(";gr=").append(s.gray).append(";pg=").append(s.prog)
            .append(";pa=").append(s.progAt).append(";tk=").append(s.ticks ? 1 : 0);
        return b.toString();
    }

    private static String bar(Bar bar) {
        StringBuilder b = new StringBuilder(bar.on ? "1:" : "0:");
        for (int i = 0; i < 3; i++) {
            if (i > 0) b.append('|');
            List<String> c = bar.cells.get(i);
            for (int k = 0; k < c.size(); k++) {
                if (k > 0) b.append(',');
                String code = c.get(k);
                b.append(code.startsWith(TEXT) ? TEXT + esc(code.substring(TEXT.length())) : code);
            }
        }
        return b.toString();
    }

    static Scheme parse(String str) {
        if (str == null || !str.startsWith("v=")) return preset(DEFAULT);
        Scheme s = new Scheme();
        try {
            for (String kv : str.split(";", -1)) {
                int eq = kv.indexOf('=');
                if (eq <= 0) continue;
                String k = kv.substring(0, eq), v = kv.substring(eq + 1);
                if ("n".equals(k)) s.name = unesc(v);
                else if ("h".equals(k)) readBar(s.head, v);
                else if ("f".equals(k)) readBar(s.foot, v);
                else if ("sz".equals(k)) s.size = clamp(Integer.parseInt(v), 10, 16);
                else if ("b".equals(k)) s.bold = "1".equals(v);
                else if ("g".equals(k)) s.gap = clamp(Integer.parseInt(v), 0, 24);
                else if ("sep".equals(k)) s.sep = "1".equals(v);
                else if ("gr".equals(k)) s.gray = clamp(Integer.parseInt(v), 0, 2);
                else if ("pg".equals(k)) s.prog = clamp(Integer.parseInt(v), 0, 2);
                else if ("pa".equals(k)) s.progAt = clamp(Integer.parseInt(v), 0, 1);
                else if ("tk".equals(k)) s.ticks = "1".equals(v);
            }
        } catch (RuntimeException e) {
            return preset(DEFAULT);
        }
        return s;
    }

    private static void readBar(Bar bar, String v) {
        bar.on = v.startsWith("1");
        int colon = v.indexOf(':');
        String rest = colon >= 0 ? v.substring(colon + 1) : "";
        String[] cells = rest.split("\\|", -1);
        for (int i = 0; i < 3; i++) {
            List<String> c = bar.cells.get(i);
            c.clear();
            if (i >= cells.length || cells[i].length() == 0) continue;
            for (String code : cells[i].split(",", -1)) {
                String one = code.startsWith(TEXT) ? TEXT + unesc(code.substring(TEXT.length())) : code;
                if (known(one) && c.size() < 6) c.add(one);   // 以后新版加的项目、打错的：跳过，不让整套作废
            }
        }
    }

    /** 自己存的方案：一行一个。 */
    static List<Scheme> parseList(String s) {
        List<Scheme> out = new ArrayList<Scheme>();
        if (s == null) return out;
        for (String line : s.split("\n")) if (line.startsWith("v=")) out.add(parse(line));
        return out;
    }

    static String serializeList(List<Scheme> l) {
        StringBuilder b = new StringBuilder();
        for (Scheme s : l) { if (b.length() > 0) b.append('\n'); b.append(serialize(s)); }
        return b.toString();
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' || c == ';' || c == '|' || c == ',' || c == ':' || c == '=' || c == '\n' || c == '\r')
                b.append('%').append(String.format("%02X", (int) c));
            else b.append(c);
        }
        return b.toString();
    }

    static String unesc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                try { b.append((char) Integer.parseInt(s.substring(i + 1, i + 3), 16)); i += 2; continue; }
                catch (NumberFormatException ignored) { }
            }
            b.append(c);
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ 布局

    /**
     * 三格分宽度（像素）。W：可用宽度；gap：格与格之间至少空多少；wl / wc / wr：三格文字本来的宽度。返回 {左, 中, 右} 给的宽度（不够时省略）。
     * 中间没东西：右边按本来的宽度（最多整条），左边拿剩下的减 gap——和升级前的页脚一样（左边 weight=1、右边 wrap_content）。
     * 中间有东西：中间居中；两边各拿 (W - 中) / 2 - gap。中间太长时最少留给两边各 1/3（两边是空的就整条给中间）。
     */
    static float[] alloc(float W, float gap, float wl, float wc, float wr) {
        float[] r = new float[3];
        if (W <= 0) return r;
        if (wc <= 0) {
            r[2] = Math.min(wr, W);
            r[0] = wl <= 0 ? 0 : Math.max(0, Math.min(wl, W - r[2] - (r[2] > 0 ? gap : 0)));
            return r;
        }
        float side = Math.max(wl, wr);
        float cw;
        if (side <= 0) cw = Math.min(wc, W);
        else if (wc + 2 * (side + gap) <= W) cw = wc;
        else cw = Math.min(wc, Math.max(W / 3f, W - 2 * (side + gap)));
        float sideAvail = Math.max(0, (W - cw) / 2f - gap);
        r[1] = cw;
        r[0] = Math.min(wl, sideAvail);
        r[2] = Math.min(wr, sideAvail);
        return r;
    }

    interface Measure { float w(String s); }

    /** 放不下就在末尾省略（“…”）。电量图标记号（ICON_A…ICON_B）整个算一个字，不会被切开。 */
    static String ellipsize(String s, float maxW, Measure m) {
        if (s == null || s.length() == 0) return "";
        if (m.w(s) <= maxW) return s;
        List<String> units = units(s);
        String ell = "…";
        for (int n = units.size() - 1; n > 0; n--) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < n; i++) b.append(units.get(i));
            String t = b.toString().replaceAll("[\\s·]+$", "") + ell;
            if (m.w(t) <= maxW) return t;
        }
        return m.w(ell) <= maxW ? ell : "";
    }

    static List<String> units(String s) {
        List<String> u = new ArrayList<String>();
        for (int i = 0; i < s.length(); ) {
            char c = s.charAt(i);
            if (c == ICON_A) {
                int e = s.indexOf(ICON_B, i);
                if (e < 0) e = s.length() - 1;
                u.add(s.substring(i, e + 1));
                i = e + 1;
            } else {
                int n = Character.charCount(s.codePointAt(i));
                u.add(s.substring(i, i + n));
                i += n;
            }
        }
        return u;
    }

    /**
     * 正文上下要留多少像素（页眉页脚算进分页高度）。
     *  baseTop / baseBot：升级前的上下留白（dp(上下边距 + 2) / dp(max(20, 上下边距 - 2))，页脚 12 号字本来就在这里面）；
     *  headTop：页眉第一行字离屏幕顶多远（开着状态栏时在状态栏下面）；footBot：页脚字离屏幕底多远（升级前 dp(6)）；
     *  textH：页眉页脚一行字多高；progH：进度条那一截多高；sepH：分隔线那一截多高；gapPx：与正文的额外间距；pad：最少再空一点。
     * 规则：页脚和升级前一样（12 号、无分隔线、无进度条、无额外间距）时照用老留白——经典方案分页和以前一字不差；
     *      否则取“老留白”和“页脚实际占的 + 空隙”里大的。页眉同理（没页眉时用老留白）。极简全屏：老留白。
     */
    static int[] pads(Scheme s, boolean minimal, int baseTop, int baseBot, int headTop, int footBot,
                      int textH, int progH, int sepH, int gapPx, int pad) {
        int top = baseTop, bot = baseBot;
        if (minimal || s == null) return new int[] { top, bot };
        if (s.headVisible()) {
            int need = headTop + (s.head.shows() ? textH : 0) + (s.progAtHead() ? progH : 0) + (s.sep ? sepH : 0) + gapPx + pad;
            top = Math.max(baseTop, need);
        }
        if (s.footVisible()) {
            boolean legacy = isClassicFoot(s);
            if (!legacy) {
                int need = footBot + (s.foot.shows() ? textH : 0) + (s.progAtFoot() ? progH : 0) + (s.sep ? sepH : 0) + gapPx + pad;
                bot = Math.max(baseBot, need);
            }
        }
        return new int[] { top, bot };
    }

    /** 进度条位置（0..1）：全书按页，本章按本章页。 */
    static float progress(Scheme s, State st) {
        if (s.prog == PROG_CHAPTER) {
            if (st.chTotal <= 0 || st.chPage < 0) return -1;
            return Math.min(1f, (Math.min(st.chPage, st.chTotal - 1) + 1) / (float) st.chTotal);
        }
        if (st.total <= 0) return -1;
        return Math.min(1f, pageNo(st) / (float) st.total);
    }

    /** 章节刻度（0..1）：每章开头那一页 / 总页；第一章（0）不画；太密（比 minFrac 还近）的跳过。 */
    static float[] ticks(int[] chapterStartPages, int total, float minFrac) {
        if (chapterStartPages == null || total <= 1) return new float[0];
        float[] out = new float[chapterStartPages.length];
        int n = 0;
        float last = 0;
        for (int p : chapterStartPages) {
            if (p <= 0 || p >= total) continue;
            float f = p / (float) total;
            if (f - last < minFrac) continue;
            out[n++] = f; last = f;
        }
        float[] r = new float[n];
        System.arraycopy(out, 0, r, 0, n);
        return r;
    }
}
