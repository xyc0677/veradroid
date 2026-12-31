package com.veradroid.home;

import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.Map;

/**
 * 截至今天的阅读小票（R61 / #459）：没读完（读一半弃了）的书也能随时生成一张读书票，样子用读完票的模板，
 * 状态写“读到 N%”；读完的书照样写“读完”。只算数据、不碰 Android（JVM 测试 tests-jvm/ProgressTicketTest）。
 *
 * 数据来源和读完票一样是阅读档案 prefs "journal" 里这本书的 b.<key>.*：
 *   s 开始日  f 读完日  ms 时长  pg 翻页  n 划线 / 笔记数  at / tot 读到第几页 / 共几页（内置阅读器）
 * 内置阅读器没记页码的（KOReader 等读的）用书库里的百分比 libPct。
 * 不存票、不占读完票的编号：每次现生成。
 */
final class ProgressTicket {
    private ProgressTicket() { }

    static final class Data {
        String title = "", author = "", path = "", start = "", finishedOn = "";
        long ms; int pages, notes, at, tot, libPct = -1;
    }

    /** 从阅读档案（prefs 的 getAll()）里取一本书。key = Journal.keyOf 算出来的那个。 */
    static Data fromPrefs(Map<String, ?> all, String key, int libPct) {
        Data d = new Data();
        String b = "b." + key + ".";
        d.title = str(all, b + "t"); d.author = str(all, b + "a"); d.path = str(all, b + "p");
        d.start = str(all, b + "s"); d.finishedOn = str(all, b + "f");
        Object ms = all.get(b + "ms");
        d.ms = ms instanceof Number ? ((Number) ms).longValue() : 0;
        d.pages = num(all, b + "pg"); d.notes = num(all, b + "n");
        d.at = num(all, b + "at"); d.tot = num(all, b + "tot");
        d.libPct = libPct;
        return d;
    }
    private static String str(Map<String, ?> m, String k) { Object o = m.get(k); return o instanceof String ? (String) o : ""; }
    private static int num(Map<String, ?> m, String k) { Object o = m.get(k); return o instanceof Number ? ((Number) o).intValue() : 0; }

    /** 有没有任何阅读记录：读过时间、翻过页、划过线、或阅读器记过读到哪页。都没有就不出空票。 */
    static boolean hasRecord(Data d) {
        return d != null && (d.ms > 0 || d.pages > 0 || d.notes > 0 || d.at > 0);
    }

    static boolean finished(Data d) { return d.finishedOn != null && d.finishedOn.length() > 0; }

    /** 读到百分之几（0..100）：先用阅读器记的页码，没有再用书库的百分比，都没有 = 0。 */
    static int percent(Data d) {
        if (finished(d)) return 100;
        if (d.tot > 0 && d.at > 0) return Math.max(0, Math.min(100, (int) ((long) d.at * 100 / d.tot)));
        if (d.libPct > 0) return Math.min(100, d.libPct);
        return 0;
    }

    /** 票上“状态”大字：读完的写“读完”，没读完的写“读到 N%”。 */
    static String status(Data d) { return finished(d) ? "读完" : "读到 " + percent(d) + "%"; }

    /** 开始日：档案里没有（只有划线记录等）就算今天。 */
    static String startDate(Data d, String today) { return d.start != null && d.start.length() == 8 ? d.start : today; }

    /** 截止日：读完的书 = 读完那天；没读完 = 今天。 */
    static String endDate(Data d, String today) { return finished(d) ? d.finishedOn : today; }

    /** 开始到截止一共几天（含首尾，至少 1 天）。 */
    static int days(String start, String end) {
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
            long a = f.parse(start).getTime(), b = f.parse(end).getTime();
            return (int) Math.max(1, Math.round((b - a) / 86400000.0) + 1);
        } catch (Throwable e) { return 1; }
    }
}
