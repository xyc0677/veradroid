package com.veradroid.home;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 阅读档案“按书”（BookLog.java，R30 / #407）：列表、排序、进度、按路径找记录、删除只动这本书的键。 */
public class BookLogTest {
    static int fails;
    static void ok(boolean c, String what) { if (!c) { fails++; System.out.println("FAIL " + what); } else System.out.println("ok   " + what); }
    static void eq(Object a, Object b, String what) { ok(a == null ? b == null : a.equals(b), what + " (" + a + " vs " + b + ")"); }

    static Map<String, Object> sample() {
        Map<String, Object> m = new HashMap<String, Object>();
        m.put("books", "aa,bb,cc");
        // aa：老记录，只有日期，读完了
        m.put("b.aa.t", "红楼梦"); m.put("b.aa.p", "/data/media/0/Books/红楼梦.epub"); m.put("b.aa.ms", 7200000L); m.put("b.aa.pg", 300);
        m.put("b.aa.s", "20261101"); m.put("b.aa.l", "20261210"); m.put("b.aa.f", "20261210");
        // bb：有具体时刻，读到 50/200
        m.put("b.bb.t", "三体"); m.put("b.bb.a", "刘慈欣"); m.put("b.bb.p", "/data/media/0/Books/sf/三体.txt"); m.put("b.bb.ms", 600000L);
        m.put("b.bb.l", "20261215"); m.put("b.bb.lt", BookLog.dayStart("20261215") + 3600000L); m.put("b.bb.at", 50); m.put("b.bb.tot", 200);
        // cc：同一天、只有日期 → 排在 bb 后面
        m.put("b.cc.t", "边城"); m.put("b.cc.p", "/data/media/0/Download/边城.pdf"); m.put("b.cc.ms", 60000L); m.put("b.cc.l", "20261215");
        // dd：只有 notePage 记的页码、没进 books
        m.put("b.dd.t", "围城"); m.put("b.dd.p", "/data/media/0/Books/围城.epub"); m.put("b.dd.at", 3); m.put("b.dd.tot", 10); m.put("b.dd.l", "20261001");
        // ee：只剩笔记数的残片，不列
        m.put("b.ee.n", 2);
        // 每天的列表 / 页码 / 分钟
        m.put("dl.20261215", "bb,cc"); m.put("dl.20261210", "aa"); m.put("dp.20261215.bb", 50); m.put("dp.20261215.cc", 4); m.put("dp.20261210.aa", 300);
        m.put("m.20261215", 11); m.put("x.20261215", 660000L); m.put("pg.20261215", 12); m.put("total.ms", 7860000L);
        m.put("tk.n", 1); m.put("tk.1", "{\"title\":\"红楼梦\"}"); m.put("a.first", "20261210");
        return m;
    }

    static List<String> titles(List<BookLog.Entry> l) { List<String> o = new ArrayList<String>(); for (BookLog.Entry e : l) o.add(e.title); return o; }

    public static void main(String[] args) {
        Map<String, Object> m = sample();
        List<BookLog.Entry> l = BookLog.entries(m);
        eq(titles(l), Arrays.asList("三体", "边城", "红楼梦", "围城"), "4 books, most recent first; same day: timed one first; fragment skipped; notePage-only book included");
        BookLog.Entry bb = l.get(0), aa = l.get(2), dd = l.get(3), cc = l.get(1);
        eq(bb.percent, 25, "progress from at/tot");
        eq(bb.author, "刘慈欣", "author");
        eq(aa.percent, 100, "finished = 100%");
        eq(aa.ms, 7200000L, "time");
        eq(aa.lastAt, 0L, "old record has no exact time");
        eq(cc.percent, -1, "no progress known");
        eq(dd.percent, 30, "notePage progress");
        // 阅读器偏好补进度 / 时刻
        BookLog.applyReader(cc, 9, 20, false, BookLog.dayStart("20261216"));
        eq(cc.percent, 50, "reader progress (at+1)/total like Lib.refreshProgress");
        BookLog.sort(l);
        eq(l.get(0).title, "边城", "reader open time re-sorts to top");
        BookLog.applyReader(dd, 0, 0, true, 0);
        eq(dd.percent, 100, "reader done -> 100");
        // 找记录：文件、文件夹、书名 key
        Set<String> k1 = BookLog.keysForPaths(m, Arrays.asList("/data/media/0/Books/sf/三体.txt"), null);
        eq(new ArrayList<String>(k1), Arrays.asList("bb"), "by file path");
        Set<String> k2 = BookLog.keysForPaths(m, Arrays.asList("/data/media/0/Books"), null);
        ok(k2.contains("aa") && k2.contains("bb") && k2.contains("dd") && !k2.contains("cc"), "by folder (recursive), other folders untouched: " + k2);
        Set<String> k3 = BookLog.keysForPaths(m, Arrays.asList("/data/media/0/Book"), null);
        ok(k3.isEmpty(), "prefix of a folder name is not that folder");
        Set<String> k4 = BookLog.keysForPaths(m, Arrays.asList("/elsewhere/x.epub"), Arrays.asList("cc", "zz"));
        eq(new ArrayList<String>(k4), Arrays.asList("cc"), "title keys only if they have a record");
        // 删除
        BookLog.Edit ed = BookLog.forget(m, Arrays.asList("bb"));
        ok(ed.remove.containsAll(Arrays.asList("b.bb.t", "b.bb.a", "b.bb.p", "b.bb.ms", "b.bb.l", "b.bb.lt", "b.bb.at", "b.bb.tot", "dp.20261215.bb")), "removes all b.bb.* and dp.*.bb: " + ed.remove);
        for (String r : ed.remove) ok(r.startsWith("b.bb.") || r.equals("dp.20261215.bb"), "nothing else removed: " + r);
        eq(ed.put.get("books"), "aa,cc", "books list without bb");
        eq(ed.put.get("dl.20261215"), "cc", "day list without bb");
        ok(!ed.put.containsKey("dl.20261210"), "other day lists untouched");
        apply(m, ed);
        ok(m.containsKey("m.20261215") && m.containsKey("total.ms") && m.containsKey("tk.1") && m.containsKey("a.first") && m.containsKey("pg.20261215"),
           "daily minutes / total / tickets / badges stay");
        eq(titles(BookLog.entries(m)), Arrays.asList("边城", "红楼梦", "围城"), "bb gone from list");
        // 一天只读了被删的那本：dl 整条删掉
        BookLog.Edit ed2 = BookLog.forget(m, Arrays.asList("aa"));
        ok(ed2.remove.contains("dl.20261210") && !ed2.put.containsKey("dl.20261210"), "empty day list removed");
        apply(m, ed2);
        eq(m.get("books"), "cc", "books list keeps the rest");
        // 前缀不同的 key 不会误删（b.a 不是 b.aa）
        Map<String, Object> m2 = new HashMap<String, Object>();
        m2.put("b.a.t", "A"); m2.put("b.ab.t", "AB"); m2.put("books", "a,ab"); m2.put("dp.20261201.ab", 1); m2.put("dp.20261201.a", 2);
        BookLog.Edit ed3 = BookLog.forget(m2, Arrays.asList("a"));
        eq(ed3.remove, Arrays.asList("b.a.t", "dp.20261201.a"), "exact key match only");
        eq(ed3.put.get("books"), "ab", "list exact match");
        ok(BookLog.forget(m2, new ArrayList<String>()).empty(), "no keys -> no edit");
        ok(BookLog.entries(new HashMap<String, Object>()).isEmpty(), "empty prefs");
        ok(BookLog.dayStart("2026x215") == 0 && BookLog.dayStart(null) == 0 && BookLog.dayStart("20261332") == 0, "bad dates");
        System.out.println(fails == 0 ? "BookLogTest: all passed" : "BookLogTest: " + fails + " failed");
        if (fails > 0) System.exit(1);
    }

    static void apply(Map<String, Object> m, BookLog.Edit ed) {
        for (String k : ed.remove) m.remove(k);
        m.putAll(ed.put);
    }
}
