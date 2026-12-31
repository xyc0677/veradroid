package com.veradroid.home;

import java.util.HashMap;
import java.util.Map;

/** 截至今天的阅读小票（R61 / #459）：进度文案、零记录不出票、读完与没读完两种、天数、从阅读档案取数。 */
public class ProgressTicketTest {
    static int fails;
    static void eq(Object a, Object b, String what) {
        if (a == null ? b != null : !a.equals(b)) { fails++; System.out.println("FAIL " + what + ": [" + a + "] != [" + b + "]"); }
        else System.out.println("ok " + what);
    }

    static Map<String, Object> book(String k) {
        Map<String, Object> m = new HashMap<String, Object>();
        m.put("b." + k + ".t", "三体");
        m.put("b." + k + ".a", "刘慈欣");
        m.put("b." + k + ".p", "/data/media/0/Books/三体.epub");
        return m;
    }

    public static void main(String[] args) {
        String today = "20261219";

        // 零记录：档案里只有书名，没有时长 / 翻页 / 划线 / 页码 -> 不出票
        Map<String, Object> m0 = book("k0");
        ProgressTicket.Data z = ProgressTicket.fromPrefs(m0, "k0", -1);
        eq(ProgressTicket.hasRecord(z), false, "zero record -> no ticket");
        eq(ProgressTicket.hasRecord(ProgressTicket.fromPrefs(new HashMap<String, Object>(), "nope", 40)), false, "unknown book (only library %) -> no ticket");
        eq(ProgressTicket.hasRecord(null), false, "null -> no ticket");
        Map<String, Object> mn = book("kn"); mn.put("b.kn.n", 2);
        eq(ProgressTicket.hasRecord(ProgressTicket.fromPrefs(mn, "kn", -1)), true, "highlights only count as a record");

        // 没读完：读到第 37 / 100 页，读了 95 分钟，翻 120 页，划线 4 条，12-10 开始
        Map<String, Object> m1 = book("k1");
        m1.put("b.k1.ms", 95L * 60000L); m1.put("b.k1.pg", 120); m1.put("b.k1.n", 4);
        m1.put("b.k1.at", 37); m1.put("b.k1.tot", 100); m1.put("b.k1.s", "20261210");
        ProgressTicket.Data p = ProgressTicket.fromPrefs(m1, "k1", -1);
        eq(ProgressTicket.hasRecord(p), true, "partial has record");
        eq(ProgressTicket.finished(p), false, "partial not finished");
        eq(ProgressTicket.percent(p), 37, "partial percent from reader pages");
        eq(ProgressTicket.status(p), "读到 37%", "partial status text");
        eq(ProgressTicket.startDate(p, today), "20261210", "partial start");
        eq(ProgressTicket.endDate(p, today), today, "partial ends today");
        eq(ProgressTicket.days(ProgressTicket.startDate(p, today), ProgressTicket.endDate(p, today)), 10, "partial days 12-10..12-19 inclusive");
        eq(p.ms, 95L * 60000L, "partial ms");
        eq(p.pages, 120, "partial pages");
        eq(p.notes, 4, "partial notes");
        eq(p.title, "三体", "title from journal");
        eq(p.author, "刘慈欣", "author from journal");

        // 页码没记（KOReader 读的）：用书库百分比；都没有 = 0%
        Map<String, Object> m2 = book("k2"); m2.put("b.k2.ms", 60000L);
        eq(ProgressTicket.status(ProgressTicket.fromPrefs(m2, "k2", 52)), "读到 52%", "falls back to library percent");
        eq(ProgressTicket.status(ProgressTicket.fromPrefs(m2, "k2", -1)), "读到 0%", "no progress at all -> 0%");
        eq(ProgressTicket.startDate(ProgressTicket.fromPrefs(m2, "k2", -1), today), today, "missing start -> today");
        eq(ProgressTicket.days(today, today), 1, "same day = 1 day");
        Map<String, Object> m3 = book("k3"); m3.put("b.k3.at", 1); m3.put("b.k3.tot", 300);
        eq(ProgressTicket.status(ProgressTicket.fromPrefs(m3, "k3", -1)), "读到 0%", "first page of 300 -> 0% (rounded down)");
        Map<String, Object> m4 = book("k4"); m4.put("b.k4.at", 500); m4.put("b.k4.tot", 400);
        eq(ProgressTicket.percent(ProgressTicket.fromPrefs(m4, "k4", -1)), 100, "page beyond total clamps to 100");

        // 读完：仍写“读完”，截止日 = 读完那天
        Map<String, Object> mf = book("kf");
        mf.put("b.kf.ms", 600L * 60000L); mf.put("b.kf.pg", 400); mf.put("b.kf.at", 380); mf.put("b.kf.tot", 400);
        mf.put("b.kf.s", "20261201"); mf.put("b.kf.f", "20261215");
        ProgressTicket.Data f = ProgressTicket.fromPrefs(mf, "kf", -1);
        eq(ProgressTicket.finished(f), true, "finished");
        eq(ProgressTicket.status(f), "读完", "finished status stays 读完");
        eq(ProgressTicket.percent(f), 100, "finished percent 100");
        eq(ProgressTicket.endDate(f, today), "20261215", "finished ends on finish day");
        eq(ProgressTicket.days(ProgressTicket.startDate(f, today), ProgressTicket.endDate(f, today)), 15, "finished days");
        eq(ProgressTicket.days("bad", today), 1, "bad date -> 1 day");

        if (fails == 0) System.out.println("ProgressTicketTest: ok"); else System.exit(1);
    }
}
