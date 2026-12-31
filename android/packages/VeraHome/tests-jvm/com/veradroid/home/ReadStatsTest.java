package com.veradroid.home;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

/** 阅读统计（ReadStats.java，批 B）：记录格式、合并、速度、预计时间、跨午夜 / 时区 / 夏令时、发呆过滤、迁移、汇总、年报、导出。 */
public class ReadStatsTest {
    static int fails;
    static void ok(boolean c, String what) { if (!c) { fails++; System.out.println("FAIL " + what); } else System.out.println("ok   " + what); }
    static void eq(Object a, Object b, String what) { ok(a == null ? b == null : a.equals(b), what + " (" + a + " vs " + b + ")"); }

    static final TimeZone SH = TimeZone.getTimeZone("Asia/Shanghai");
    static final TimeZone NY = TimeZone.getTimeZone("America/New_York");

    /** 上海时间 y-m-d h:mi 的毫秒。 */
    static long at(TimeZone tz, int y, int m, int d, int h, int mi) {
        java.util.Calendar c = java.util.Calendar.getInstance(tz);
        c.clear(); c.set(y, m - 1, d, h, mi, 0);
        return c.getTimeInMillis();
    }

    public static void main(String[] args) {
        format();
        dates();
        split();
        tracker();
        speedAndEstimate();
        migrate();
        summaries();
        yearReport();
        export();
        if (fails > 0) { System.out.println(fails + " FAILED"); System.exit(1); }
        System.out.println("all ok");
    }

    static void format() {
        ReadStats.Rec r = new ReadStats.Rec(20261218, "abc", 61000, 3, 900, "");
        eq(r.line(), "R\t20261218\tabc\t61000\t3\t900", "record line");
        eq(new ReadStats.Rec(0, "k", 5, 1, 0, "mig").line(), "R\t0\tk\t5\t1\t0\tmig", "record with source");
        eq(ReadStats.infoLine("k", "书\t名", "作者\n", ""), "B\tk\t书 名\t作者 \t", "tabs / newlines in titles are cleaned");
        List<String> lines = new ArrayList<String>(Arrays.asList(ReadStats.HEADER,
            ReadStats.infoLine("aa", "红楼梦", "曹雪芹", ""),
            "R\t20261217\taa\t60000\t2\t1000", "R\t20261217\taa\t30000\t1\t500", "R\t20261218\taa\t120000\t4\t0",
            "R\t20261218\tbb\t10000\t1\t0", "garbage line", "R\tbad\tx\t1\t1\t1", "R\t20261218\tcc\t-5\t1\t0", "Z\tfuture\tkind",
            "R\t0\taa\t600000\t20\t0\tmig"));
        ReadStats.Ledger l = ReadStats.parse(lines, "", null);
        ReadStats.Book aa = l.books.get("aa");
        eq(aa.title, "红楼梦", "info line gives the title");
        eq(aa.ms, 810000L, "sum of all aa records incl. day 0");
        eq(aa.pages, 27, "pages summed");
        eq(aa.days.get(20261217)[0], 90000L, "same day lines are added up");
        eq(l.localDays.get(20261218), 130000L, "day totals (aa + bb), day 0 not in days");
        ok(!l.localDays.containsKey(0), "day 0 is not a calendar day");
        ok(!l.books.containsKey("cc") && !l.books.containsKey("x"), "bad lines skipped");
        eq(aa.firstDay(), 20261217, "first dated day");
        eq(aa.readDays(), 2, "read days (dated only)");
        // 删除：X 之后的记录还算
        List<String> more = new ArrayList<String>(lines);
        more.add(ReadStats.forgetLine("aa"));
        more.add("R\t20261219\taa\t1000\t0\t0");
        ReadStats.Ledger l2 = ReadStats.parse(more, "", null);
        eq(l2.books.get("aa").ms, 1000L, "forget drops earlier records only");
        ok(!l2.localDays.containsKey(20261217), "forget removes the day totals too");
        eq(l2.localDays.get(20261218), 10000L, "other books' day totals stay");
        // 合并
        List<String> comp = ReadStats.compact(lines);
        eq(comp.get(0), ReadStats.HEADER, "compact keeps header first");
        ReadStats.Ledger l3 = ReadStats.parse(comp, "", null);
        eq(l3.books.get("aa").ms, aa.ms, "compact keeps totals");
        eq(l3.books.get("aa").days.get(20261217)[2], 1500L, "compact keeps chars");
        ok(comp.contains("R\t0\taa\t600000\t20\t0\tmig"), "compact keeps sources apart");
        int r20261217 = 0; for (String s : comp) if (s.startsWith("R\t20261217\taa")) r20261217++;
        eq(r20261217, 1, "compact: one line per book per day");
        List<String> compF = ReadStats.compact(more);
        ok(!compF.contains("R\t0\taa\t600000\t20\t0\tmig") && compF.contains("R\t20261219\taa\t1000\t0\t0"), "compact applies forget");
        // KOReader 来源单独记
        ReadStats.Ledger lk = ReadStats.parse(Arrays.asList("R\t20261210\tkk\t60000\t3\t0"), ReadStats.SRC_KO, null);
        eq(lk.koDays.get(20261210), 60000L, "ko source goes to koDays");
        ok(lk.localDays.isEmpty(), "ko source is not local");
        eq(lk.books.get("kk").koMs, 60000L, "book knows its ko part");
        lk.parse("X\tkk", "");
        ok(lk.koDays.isEmpty(), "forget removes ko day totals");
        eq(ReadStats.titleKey("三体"), Integer.toHexString("t|三体".hashCode()), "title key = Journal's");
        eq(ReadStats.titleKey(" 三体 "), ReadStats.titleKey("三体"), "title key trims");
    }

    static void dates() {
        eq(ReadStats.addDays(20261231, 1), 20270101, "add day across year");
        eq(ReadStats.addDays(20240301, -1), 20240229, "leap day");
        eq(ReadStats.daysBetween(20261201, 20261218), 17, "days between");
        eq(ReadStats.weekday(20261218), 5, "2026-12-18 is Friday");
        eq(ReadStats.monday(20261218), 20261214, "monday of the week");
        eq(ReadStats.monday(20261220), 20261214, "sunday belongs to the week starting monday");
        eq(ReadStats.daysInMonth(2028, 2), 29, "feb in leap year");
        long t = at(SH, 2026, 12, 18, 0, 30);
        eq(ReadStats.day(t, SH), 20261218, "day in Shanghai");
        eq(ReadStats.day(t, NY), 20261217, "same instant is still the 17th in New York");
        eq(ReadStats.day(t, TimeZone.getTimeZone("UTC")), 20261217, "and in UTC");
    }

    static void split() {
        long s = at(SH, 2026, 12, 17, 23, 50), e = at(SH, 2026, 12, 18, 0, 10);
        List<long[]> p = ReadStats.splitByDay(s, e, 4, 2000, SH);
        eq(p.size(), 2, "crossing midnight → two days");
        eq(p.get(0)[0], 20261217L, "first part day");
        eq(p.get(0)[1], 600000L, "10 min before midnight");
        eq(p.get(1)[1], 600000L, "10 min after");
        eq(p.get(0)[2] + p.get(1)[2], 4L, "pages kept");
        eq(p.get(0)[3] + p.get(1)[3], 2000L, "chars kept");
        eq(ReadStats.splitByDay(s, s, 1, 0, SH).size(), 0, "empty interval");
        // 夏令时：纽约 2026-03-08 只有 23 小时
        long d0 = at(NY, 2026, 3, 8, 0, 0), d1 = at(NY, 2026, 3, 9, 0, 0);
        eq(d1 - d0, 23 * 3600000L, "DST day is 23 h");
        List<long[]> q = ReadStats.splitByDay(d0 - 60000, d1 + 60000, 0, 0, NY);
        eq(q.size(), 3, "DST day: three parts");
        eq(q.get(1)[1], 23 * 3600000L, "whole DST day counted as 23 h");
        eq(q.get(2)[0], 20260309L, "next day after DST");
    }

    static void tracker() {
        ReadStats.Tracker t = new ReadStats.Tracker(SH);
        long w = at(SH, 2026, 12, 18, 20, 0), u = 1000000;
        t.resume(u, w, false);
        eq(t.turn(u + 30000, w + 30000, 1, 500, false), 30000L, "30 s page");
        eq(t.turn(u + 31000, w + 31000, 1, 500, false), 1000L, "1 s page: time counts");
        eq(t.sessionPages(), 1, "…but a 1 s page is not a read page");
        eq(t.sessionChars(), 500L, "chars only for read pages");
        // 发呆：没有速度时封顶 5 分钟
        eq(t.turn(u + 31000 + 3600000, w + 31000 + 3600000, 1, 0, false), ReadStats.MAX_PAGE_MS, "idle page capped at 5 min");
        // 知道速度（一页 30 秒）：封顶 = max(90 秒, 4×30 秒) = 120 秒
        ReadStats.Tracker t2 = new ReadStats.Tracker(SH);
        t2.typicalPageMs = 30000;
        eq(t2.cap(), 120000L, "adaptive idle cap 4x");
        t2.typicalPageMs = 5000;
        eq(t2.cap(), ReadStats.IDLE_FLOOR, "adaptive cap floor 90 s");
        t2.typicalPageMs = 200000;
        eq(t2.cap(), ReadStats.MAX_PAGE_MS, "adaptive cap ceiling 5 min");
        // 息屏
        ReadStats.Tracker t3 = new ReadStats.Tracker(SH);
        t3.resume(u, w, false);
        eq(t3.turn(u + 20000, w + 20000, 1, 0, true), 0L, "sleeping: nothing counted");
        eq(t3.turn(u + 40000, w + 40000, 1, 0, false), 0L, "first page after wake: anchor was cleared");
        eq(t3.turn(u + 60000, w + 60000, 1, 0, false), 20000L, "then normal again");
        // 冻结（uptime 不走）/ 改时钟：两个时钟取小的
        ReadStats.Tracker t4 = new ReadStats.Tracker(SH);
        t4.resume(u, w, false);
        eq(t4.turn(u + 10000, w + 7200000, 1, 0, false), 10000L, "wall clock jump ignored (uptime smaller)");
        eq(t4.turn(u + 10000 + 3600000, w + 7200000 + 20000, 1, 0, false), 20000L, "uptime jump ignored (wall smaller)");
        // 离开时末段最多 2 分钟
        ReadStats.Tracker t5 = new ReadStats.Tracker(SH);
        t5.resume(u, w, false);
        eq(t5.pause(u + 250000, w + 250000, false), ReadStats.MAX_TAIL_MS, "tail capped at 2 min");
        eq(t5.pause(u + 300000, w + 300000, false), 0L, "pause twice: nothing more");
        // 跨午夜：攒着的按天分好
        ReadStats.Tracker t6 = new ReadStats.Tracker(SH);
        long w6 = at(SH, 2026, 12, 17, 23, 59);
        t6.resume(u, w6, false);
        t6.turn(u + 120000, w6 + 120000, 1, 600, false);
        List<long[]> parts = t6.drain();
        eq(parts.size(), 2, "page across midnight → two days");
        eq(parts.get(0)[0], 20261217L, "part 1 on the 17th");
        eq(parts.get(0)[1] + parts.get(1)[1], 120000L, "time kept");
        eq(parts.get(0)[2] + parts.get(1)[2], 1L, "page counted once");
        ok(!t6.hasPending(), "drain empties");
        t6.turn(u + 150000, w6 + 150000, 1, 0, false);
        t6.turn(u + 180000, w6 + 180000, 1, 0, false);
        eq(t6.drain().size(), 1, "same day chunks merge");
        eq(t6.sessionMs(), 180000L, "session total");
    }

    static ReadStats.Book book(String key, Object... dms) {
        ReadStats.Ledger l = new ReadStats.Ledger();
        for (int i = 0; i < dms.length; i += 4)
            l.add(new ReadStats.Rec((Integer) dms[i], key, ((Number) dms[i + 1]).longValue(), (Integer) dms[i + 2], ((Number) dms[i + 3]).longValue(), ""));
        return l.books.get(key);
    }

    static void speedAndEstimate() {
        // 30 页 / 小时（每页 2 分钟），有字数：每页 600 字 → 300 字/分
        ReadStats.Book b = book("k", 20261216, 3600000L, 30, 18000L, 20261218, 1800000L, 15, 9000L);
        ReadStats.Speed s = ReadStats.speed(b);
        eq(Math.round(s.pagesPerHour()), 30L, "pages per hour");
        eq(Math.round(s.charsPerMin()), 300L, "chars per minute");
        eq(s.msPerPage(), 120000L, "ms per page");
        ok(s.known(), "speed known");
        ok(!ReadStats.speed(book("k", 20261218, 60000L, 2, 0L)).known(), "2 pages / 1 min: not enough to trust");
        ok(!ReadStats.speed(null).known(), "no book: unknown");
        // 窗口：最近 200 页为止
        ReadStats.Book w = book("w", 20260101, 36000000L, 100, 0L, 20261201, 3600000L, 150, 0L, 20261218, 3600000L, 150, 0L);
        eq(Math.round(ReadStats.speed(w).pagesPerHour()), 150L, "speed uses the most recent ~200 pages");
        // 预计：第 100 / 400 页，本章还剩 5 页
        ReadStats.Estimate e = ReadStats.estimate(b, null, 100, 400, 5, 0, 0, 0, 20261218);
        eq(e.chapterLeftMs, 600000L, "chapter left = 5 pages × 2 min");
        eq(e.bookLeftMs, 300 * 120000L, "book left = 300 pages × 2 min");
        eq(e.bookMs, 5400000L, "book read time");
        // 最近 14 天这本书共 1.5 小时 → 每天约 6.4 分钟 → 10 小时要 94 天
        long pace = ReadStats.dailyPace(b, 20261218, 0);
        eq(pace, 5400000L / 14, "daily pace over 14 days");
        eq(e.finishDays, (int) ((300 * 120000L + pace - 1) / pace), "finish days");
        eq(e.finishDay, ReadStats.addDays(20261218, e.finishDays), "finish date");
        // 读完最后一页
        eq(ReadStats.estimate(b, null, 400, 400, 0, 0, 0, 0, 20261218).finishDays, 0, "last page: 0 days");
        // 这次读得快：这次 20 页 / 10 分钟 加进来
        ReadStats.Estimate e2 = ReadStats.estimate(b, null, 100, 400, -1, 600000, 20, 0, 20261218);
        ok(e2.pagesPerHour > 30, "session speed blends in (" + e2.pagesPerHour + ")");
        eq(e2.chapterLeftMs, -1L, "chapter unknown");
        eq(e2.sessionMs, 600000L, "session ms");
        eq(e2.bookMs, 6000000L, "book ms includes unsaved session");
        // 新书：用全部书的速度
        ReadStats.Speed all = ReadStats.speed(b);
        ReadStats.Estimate e3 = ReadStats.estimate(null, all, 1, 100, 3, 0, 0, 0, 20261218);
        ok(e3.fromAll && e3.chapterLeftMs == 360000L, "new book falls back to overall speed");
        ReadStats.Estimate e4 = ReadStats.estimate(null, null, 1, 100, 3, 0, 0, 0, 20261218);
        eq(e4.pagesPerHour, 0.0, "nothing known");
        eq(e4.bookLeftMs, -1L, "no estimate without speed");
        // 很久没读：按开始到最后一次的平均
        ReadStats.Book old = book("o", 20260101, 3600000L, 30, 0L, 20260110, 3600000L, 30, 0L);
        eq(ReadStats.dailyPace(old, 20261218, 0), 7200000L / 10, "pace falls back to first..last average");
        ReadStats.Ledger led = new ReadStats.Ledger();
        led.add(new ReadStats.Rec(20261218, "a", 3600000, 60, 0, ""));
        led.add(new ReadStats.Rec(20250101, "b", 3600000, 10, 0, ""));
        eq(Math.round(ReadStats.overall(led, 20261101).pagesPerHour()), 60L, "overall speed from a day on");
    }

    static void migrate() {
        Map<String, Object> j = new HashMap<String, Object>();
        // aa：总 2 小时 300 页，12-15 和 12-16 读过（dl/dp），那两天内置阅读器各 30 / 60 分钟
        j.put("b.aa.t", "红楼梦"); j.put("b.aa.ms", 7200000L); j.put("b.aa.pg", 300); j.put("b.aa.s", "20261101"); j.put("b.aa.l", "20261216");
        // bb：12-16 也读了（和 aa 同一天，前进页数 10 vs aa 30）
        j.put("b.bb.t", "三体"); j.put("b.bb.ms", 600000L); j.put("b.bb.pg", 20); j.put("b.bb.s", "20261210"); j.put("b.bb.l", "20261216");
        // cc：开始和最后是同一天，没有 dl
        j.put("b.cc.t", "边城"); j.put("b.cc.ms", 120000L); j.put("b.cc.pg", 5); j.put("b.cc.s", "20261001"); j.put("b.cc.l", "20261001");
        j.put("dl.20261215", "aa"); j.put("dp.20261215.aa", 100);
        j.put("dl.20261216", "aa,bb"); j.put("dp.20261216.aa", 130); j.put("dp.20261216.bb", 15);
        j.put("dl.20261214", "bb"); j.put("dp.20261214.bb", 5);
        j.put("pg.20261215", 40); j.put("pg.20261216", 40);
        Map<String, Object> u = new HashMap<String, Object>();
        u.put("read.app.com.veradroid.home.20261215.ms", 1800000L);
        u.put("read.app.com.veradroid.home.20261216.ms", 3600000L);
        List<ReadStats.Rec> rs = ReadStats.migrate(j, u);
        ReadStats.Ledger l = new ReadStats.Ledger();
        for (ReadStats.Rec r : rs) { ok(ReadStats.SRC_MIG.equals(r.src), "migrated src " + r.key + "@" + r.day); l.add(r); }
        eq(l.books.get("aa").ms, 7200000L, "aa total unchanged");
        eq(l.books.get("aa").pages, 300, "aa pages unchanged");
        eq(l.books.get("bb").ms, 600000L, "bb total unchanged");
        eq(l.books.get("cc").ms, 120000L, "cc total unchanged");
        eq(l.books.get("aa").dayMs(20261215), 1800000L, "single-book day gets the whole builtin time");
        // 12-16：aa 前进 30 页、bb 前进 10 页 → 3:1；bb 被它的总数 10 分钟封住
        eq(l.books.get("aa").dayMs(20261216), 2700000L, "aa share by page progress");
        eq(l.books.get("bb").dayMs(20261216), 600000L, "bb share capped by its total");
        eq(l.books.get("aa").dayMs(0), 7200000L - 1800000L - 2700000L, "rest of aa is undated");
        eq(l.books.get("cc").dayMs(20261001), 120000L, "same start/last day → that day");
        eq(l.books.get("aa").days.get(20261215)[1], 40L, "pages of the day");
        eq(ReadStats.migrate(new HashMap<String, Object>(), null).size(), 0, "empty journal: nothing");
        eq(ReadStats.migrate(null, null).size(), 0, "null: nothing");
        // 没有 usage_stats（超过 62 天）：只按 pg 分页数，时间全进 day 0
        List<ReadStats.Rec> r2 = ReadStats.migrate(j, null);
        long dated = 0; for (ReadStats.Rec r : r2) if (r.day > 0 && r.key.equals("aa")) dated += r.ms;
        eq(dated, 0L, "no per-day time without usage stats");
    }

    static void summaries() {
        Map<Integer, Long> m = new HashMap<Integer, Long>();
        m.put(20261214, 600000L); m.put(20261216, 1200000L); m.put(20261220, 60000L); m.put(20261101, 5L);
        long[] w = ReadStats.series(m, 20261214, 7);
        eq(Arrays.toString(w), "[600000, 0, 1200000, 0, 0, 0, 60000]", "week series");
        long[] mo = ReadStats.months(m, 2026);
        eq(mo[11], 1860000L, "december total");
        eq(mo[10], 5L, "november total");
        TreeMap<Integer, Long> s = ReadStats.sum(m, java.util.Collections.singletonMap(20261214, 1000L));
        eq(s.get(20261214), 601000L, "sum maps");
        Map<Integer, Long> st = new HashMap<Integer, Long>();
        for (int d : new int[] { 20261229, 20261230, 20261231, 20270101, 20270103 }) st.put(d, 600000L);
        st.put(20261228, 1000L);   // 不够 5 分钟
        eq(ReadStats.longestStreak(st, 20260101, 20271231, 300000L), 4, "streak across new year");
        eq(ReadStats.longestStreak(st, 20260101, 20261231, 300000L), 3, "streak within year");
        eq(ReadStats.finishedIn(2026, Arrays.asList("20261201", "20250101", "2026", null)), 2, "finished this year");
        eq(ReadStats.onTrack(24, 20260702), 12, "on track mid-year");
        eq(ReadStats.onTrack(12, 20260101), 0, "on track new year");
    }

    static void yearReport() {
        Map<Integer, Long> days = new HashMap<Integer, Long>();
        days.put(20260105, 3600000L); days.put(20260106, 600000L); days.put(20260107, 100000L); days.put(20261218, 7200000L); days.put(20251231, 9999999L);
        ReadStats.Ledger l = new ReadStats.Ledger();
        l.add(new ReadStats.Rec(20260105, "a", 3000000, 30, 0, "")); l.parse(ReadStats.infoLine("a", "红楼梦", "", ""), "");
        l.add(new ReadStats.Rec(20261218, "b", 6000000, 100, 0, "")); l.parse(ReadStats.infoLine("b", "三体", "", ""), "");
        l.add(new ReadStats.Rec(20251231, "c", 9000000, 10, 0, ""));
        l.add(new ReadStats.Rec(20261218, "d", 600000, 0, 0, ReadStats.SRC_KO));
        long[] h = new long[24]; h[21] = 5; h[7] = 3;
        ReadStats.YearReport r = ReadStats.year(2026, days, l, Arrays.asList("红楼梦"), h, 300000L);
        eq(r.totalMs, 3600000L + 600000L + 100000L + 7200000L, "year total excludes other years");
        eq(r.daysRead, 3, "days with ≥ 5 min");
        eq(r.longestStreak, 2, "longest streak in the year");
        eq(r.bestDay, 20261218, "best day");
        eq(r.bestMonth, 11, "best month december");
        eq(r.finished, 1, "finished books");
        eq(r.topTitle, "三体", "most read book");
        eq(r.books, 3, "books read this year (incl. imported)");
        eq(r.pages, 130, "pages this year");
        eq(Math.round(r.pagesPerHour), Math.round(130 * 3600000.0 / 9000000), "speed of the year");
        eq(r.topHour, 21, "favourite hour");
        eq(r.koMs, 600000L, "koreader part");
        eq(r.builtinMs, 9000000L, "builtin part");
    }

    static void export() {
        ReadStats.Ledger l = new ReadStats.Ledger();
        l.add(new ReadStats.Rec(20261218, "a", 125000, 3, 900, ""));
        l.add(new ReadStats.Rec(0, "a", 60000, 1, 0, "mig"));
        l.parse(ReadStats.infoLine("a", "书名,带逗号\"引号\"", "作者", ""), "");
        Map<Integer, Long> all = new HashMap<Integer, Long>(); all.put(20261218, 180000L);
        String csv = ReadStats.exportCsv(l, all);
        ok(csv.startsWith("﻿date,book,author,minutes"), "csv header with BOM");
        ok(csv.contains("2026-12-18,\"书名,带逗号\"\"引号\"\"\",作者,2,125,3,900,veradroid,a"), "csv row quoted");
        ok(csv.contains("\n,\"书名"), "undated row has empty date");
        ok(csv.contains("date,total_minutes_all_apps\n2026-12-18,3"), "daily totals section");
        String js = ReadStats.exportJson(l, all, 1L, 30, 12);
        ok(js.contains("\"title\":\"书名,带逗号\\\"引号\\\"\""), "json escapes quotes");
        ok(js.contains("\"days\":{\"2026-12-18\":3}"), "json day totals");
        ok(js.contains("[\"2026-12-18\",125000,3,900]") && js.contains("[\"\",60000,1,0]"), "json per-day rows");
        ok(js.contains("\"daily_minutes\":30,\"books_per_year\":12"), "json goals");
        int depth = 0; boolean inStr = false, esc = false;
        for (char c : js.toCharArray()) {
            if (esc) { esc = false; continue; }
            if (c == '\\') { esc = true; continue; }
            if (c == '"') inStr = !inStr;
            if (inStr) continue;
            if (c == '{' || c == '[') depth++;
            if (c == '}' || c == ']') depth--;
        }
        eq(depth, 0, "json brackets balanced");
    }
}
