package com.veradroid.home;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

/**
 * 阅读统计（批 B）：按书按日的阅读记录、阅读速度、预计读完时间、周 / 月 / 年汇总、年度报告、导出。纯 Java（不碰 Android），
 * tests-jvm/ReadStatsTest 在 JVM 上测；读写文件、Context 在 {@link ReadStore}，界面在 {@link ReadStatsActivity}。
 *
 * <h3>存储格式（reads.tsv / ko.tsv，UTF-8 文本，一行一条，只追加）</h3>
 * <pre>
 *   #vdstats 1                                   文件头（版本号；以后改格式按版本迁移）
 *   R  day  key  ms  pages  chars  [src]          一段阅读：yyyyMMdd（0 = 老数据里分不出哪天的部分）、书的 key、毫秒、页数、字数、来源
 *   B  key  title  author  md5                   书的信息（后写的覆盖先写的；KOReader 导入的书没有本地档案时靠它显示书名）
 *   X  key                                       删掉这本书之前的全部记录（“删除阅读记录”）
 * </pre>
 * 同一天同一本书可以有很多行（每次翻页 / 离开阅读器写一行增量），读的时候加起来；行数多了 {@link #compact} 合并成一天一行。
 * 来源 src：空 = 本机内置阅读器，mig = 从老统计迁移，ko = 从 KOReader statistics.sqlite3 导入（单独放 ko.tsv，重新导入整份替换）。
 * 书的 key 和阅读档案（Journal）同一个：书名的哈希（{@link #titleKey}），所以导入、迁移、本机记录能对上同一本书。
 */
final class ReadStats {
    private ReadStats() { }

    static final String HEADER = "#vdstats 1";
    static final String SRC_LOCAL = "", SRC_MIG = "mig", SRC_KO = "ko";

    /** 单页最多计多久（没有这本书的速度时）；和阅读器原来的 MAX_PAGE_READ_MS 一样。 */
    static final long MAX_PAGE_MS = 300_000L;
    /** 离开阅读器时末段最多计多久。 */
    static final long MAX_TAIL_MS = 120_000L;
    /** 停留不到这么久的一页（快速往后翻、找地方）：时间照算，页数不算进速度。 */
    static final long MIN_PAGE_MS = 2_000L;
    /** 知道这本书平均一页多久以后：发呆封顶 = 平均的这么多倍（夹在 [IDLE_FLOOR, MAX_PAGE_MS] 里）。 */
    static final int IDLE_FACTOR = 4;
    static final long IDLE_FLOOR = 90_000L;

    // ------------------------------------------------------------------ key / 格式

    /** 阅读档案的书 key（Journal.key 也用它）：只按书名。 */
    static String titleKey(String title) {
        String t = title == null ? "" : title.trim();
        return Integer.toHexString(("t|" + t).hashCode());
    }

    static final class Rec {
        int day; String key; long ms; int pages; long chars; String src = SRC_LOCAL;
        Rec() { }
        Rec(int day, String key, long ms, int pages, long chars, String src) {
            this.day = day; this.key = key; this.ms = ms; this.pages = pages; this.chars = chars; this.src = src == null ? "" : src;
        }
        String line() {
            StringBuilder b = new StringBuilder("R\t").append(day).append('\t').append(clean(key)).append('\t').append(ms).append('\t').append(pages).append('\t').append(chars);
            if (src != null && src.length() > 0) b.append('\t').append(clean(src));
            return b.toString();
        }
    }

    static final class Info { String key, title = "", author = "", md5 = ""; }

    static String infoLine(String key, String title, String author, String md5) {
        return "B\t" + clean(key) + "\t" + clean(title) + "\t" + clean(author) + "\t" + clean(md5);
    }

    static String forgetLine(String key) { return "X\t" + clean(key); }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private static long num(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return -1; }
    }

    // ------------------------------------------------------------------ 账本

    /** 一本书的汇总：按天（day → {ms, pages, chars}）。day = 0 是老数据里分不出哪天的部分。 */
    static final class Book {
        final String key;
        String title = "", author = "", md5 = "";
        final TreeMap<Integer, long[]> days = new TreeMap<Integer, long[]>();
        long ms, chars; int pages;
        long koMs;          // 其中从 KOReader 导入的
        final TreeMap<Integer, Long> koByDay = new TreeMap<Integer, Long>();
        Book(String key) { this.key = key; }
        int firstDay() { for (Integer d : days.keySet()) if (d > 0) return d; return 0; }
        int lastDay() { Integer d = days.isEmpty() ? null : days.lastKey(); return d == null ? 0 : d; }
        int readDays() { int n = 0; for (Map.Entry<Integer, long[]> e : days.entrySet()) if (e.getKey() > 0 && e.getValue()[0] > 0) n++; return n; }
        long dayMs(int d) { long[] v = days.get(d); return v == null ? 0 : v[0]; }
    }

    /** 所有记录读进来以后的账本。 */
    static final class Ledger {
        final LinkedHashMap<String, Book> books = new LinkedHashMap<String, Book>();
        /** 每天（> 0）合计毫秒：本机内置阅读器 + 迁移的。 */
        final TreeMap<Integer, Long> localDays = new TreeMap<Integer, Long>();
        /** 每天合计毫秒：KOReader 导入的。 */
        final TreeMap<Integer, Long> koDays = new TreeMap<Integer, Long>();
        int lines;   // 读了多少条 R（决定要不要 compact）

        Book book(String key) {
            Book b = books.get(key);
            if (b == null) { b = new Book(key); books.put(key, b); }
            return b;
        }

        void add(Rec r) {
            if (r == null || r.key == null || r.key.length() == 0) return;
            if (r.ms <= 0 && r.pages <= 0 && r.chars <= 0) return;
            Book b = book(r.key);
            long[] v = b.days.get(r.day);
            if (v == null) { v = new long[3]; b.days.put(r.day, v); }
            long ms = Math.max(0, r.ms); int pg = Math.max(0, r.pages); long ch = Math.max(0, r.chars);
            v[0] += ms; v[1] += pg; v[2] += ch;
            b.ms += ms; b.pages += pg; b.chars += ch;
            boolean ko = SRC_KO.equals(r.src);
            if (ko) { b.koMs += ms; Long o = b.koByDay.get(r.day); b.koByDay.put(r.day, (o == null ? 0 : o) + ms); }
            if (r.day > 0 && ms > 0) {
                TreeMap<Integer, Long> m = ko ? koDays : localDays;
                Long o = m.get(r.day);
                m.put(r.day, (o == null ? 0 : o) + ms);
            }
            lines++;
        }

        void info(Info i) {
            Book b = book(i.key);
            if (i.title.length() > 0) b.title = i.title;
            if (i.author.length() > 0) b.author = i.author;
            if (i.md5.length() > 0) b.md5 = i.md5;
        }

        void forget(String key) {
            Book b = books.remove(key);
            if (b == null) return;
            for (Map.Entry<Integer, long[]> e : b.days.entrySet()) {
                if (e.getKey() <= 0) continue;
                Long k = b.koByDay.get(e.getKey());
                long ko = k == null ? 0 : k;
                minus(koDays, e.getKey(), ko);
                minus(localDays, e.getKey(), e.getValue()[0] - ko);
            }
        }

        private static void minus(TreeMap<Integer, Long> m, int d, long v) {
            Long o = m.get(d);
            if (o == null || v <= 0) return;
            if (o - v > 0) m.put(d, o - v); else m.remove(d);
        }

        /** 一行文本（来自 reads.tsv / ko.tsv）。不认识的行跳过（以后加的新行种类，老版本读到不出错）。 */
        void parse(String line, String defSrc) {
            if (line == null || line.length() < 3 || line.charAt(0) == '#') return;
            String[] f = line.split("\t", -1);
            if ("R".equals(f[0]) && f.length >= 6) {
                long day = num(f[1]), ms = num(f[3]), pg = num(f[4]), ch = num(f[5]);
                if (day < 0 || ms < 0 || pg < 0 || ch < 0 || f[2].length() == 0) return;
                if (day != 0 && (day < 19700101 || day > 29991231)) return;
                String src = f.length >= 7 && f[6].length() > 0 ? f[6] : defSrc;
                add(new Rec((int) day, f[2], ms, (int) Math.min(Integer.MAX_VALUE, pg), ch, src));
            } else if ("B".equals(f[0]) && f.length >= 3) {
                Info i = new Info();
                i.key = f[1]; i.title = f[2]; i.author = f.length > 3 ? f[3] : ""; i.md5 = f.length > 4 ? f[4] : "";
                if (i.key.length() > 0) info(i);
            } else if ("X".equals(f[0]) && f.length >= 2) {
                forget(f[1]);
            }
        }

        long totalMs() { long s = 0; for (Book b : books.values()) s += b.ms; return s; }
    }

    /** 一份文件的全部行。 */
    static Ledger parse(Collection<String> lines, String defSrc, Ledger into) {
        Ledger l = into == null ? new Ledger() : into;
        if (lines != null) for (String s : lines) l.parse(s, defSrc);
        return l;
    }

    /**
     * 合并成一天一书一行（文件行数是有效行数两倍以上时由 ReadStore 调用）。src 不同的不合并（迁移来的、导入的要能分开删 / 重导）。
     * 书的信息行放在最前面；删掉的书（X）直接不出现。
     */
    static List<String> compact(Collection<String> lines) {
        LinkedHashMap<String, long[]> sum = new LinkedHashMap<String, long[]>();
        LinkedHashMap<String, String> info = new LinkedHashMap<String, String>();
        if (lines != null) for (String s : lines) {
            if (s == null || s.length() < 3 || s.charAt(0) == '#') continue;
            String[] f = s.split("\t", -1);
            if ("X".equals(f[0]) && f.length >= 2) {
                String k = f[1];
                for (java.util.Iterator<String> it = sum.keySet().iterator(); it.hasNext(); ) if (it.next().split("\t", -1)[1].equals(k)) it.remove();
                info.remove(k);
            } else if ("B".equals(f[0]) && f.length >= 3) {
                info.put(f[1], s);
            } else if ("R".equals(f[0]) && f.length >= 6) {
                long day = num(f[1]), ms = num(f[3]), pg = num(f[4]), ch = num(f[5]);
                if (day < 0 || ms < 0 || pg < 0 || ch < 0 || f[2].length() == 0) continue;
                String id = day + "\t" + f[2] + "\t" + (f.length >= 7 ? f[6] : "");
                long[] v = sum.get(id);
                if (v == null) { v = new long[3]; sum.put(id, v); }
                v[0] += ms; v[1] += pg; v[2] += ch;
            }
        }
        List<String> out = new ArrayList<String>();
        out.add(HEADER);
        out.addAll(info.values());
        for (Map.Entry<String, long[]> e : sum.entrySet()) {
            String[] id = e.getKey().split("\t", -1);
            long[] v = e.getValue();
            if (v[0] <= 0 && v[1] <= 0 && v[2] <= 0) continue;
            out.add(new Rec(Integer.parseInt(id[0]), id[1], v[0], (int) Math.min(Integer.MAX_VALUE, v[1]), v[2], id[2]).line());
        }
        return out;
    }

    // ------------------------------------------------------------------ 日期（按时区）

    static int day(long wall, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(wall);
        return c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH);
    }

    /** 这一天 0 点（本地时区）。 */
    static long dayStart(int day, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.clear();
        c.set(day / 10000, day / 100 % 100 - 1, day % 100, 0, 0, 0);
        return c.getTimeInMillis();
    }

    /** 下一天 0 点（夏令时那天也对：按日历加一天，不是加 24 小时）。 */
    static long nextDayStart(long wall, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(wall);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.DAY_OF_MONTH, 1);
        return c.getTimeInMillis();
    }

    static int addDays(int day, int n) {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        Calendar c = Calendar.getInstance(utc);
        c.clear();
        c.set(day / 10000, day / 100 % 100 - 1, day % 100, 12, 0, 0);
        c.add(Calendar.DAY_OF_MONTH, n);
        return c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH);
    }

    /** 两天之间差几天（b - a）。 */
    static int daysBetween(int a, int b) {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        return (int) Math.round((dayStart(b, utc) - dayStart(a, utc)) / 86400000.0);
    }

    /** 星期几：1 = 周一 … 7 = 周日。 */
    static int weekday(int day) {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.clear();
        c.set(day / 10000, day / 100 % 100 - 1, day % 100, 12, 0, 0);
        int w = c.get(Calendar.DAY_OF_WEEK);   // 1 = 周日
        return w == Calendar.SUNDAY ? 7 : w - 1;
    }

    /** 这一天所在那周的周一。 */
    static int monday(int day) { return addDays(day, 1 - weekday(day)); }

    /**
     * 一段阅读 [start, end)（墙上时间）按本地日期切开：跨午夜的一段分到两天（按时间比例分页数、字数）。
     * 返回 {day, ms, pages, chars} 的列表。
     */
    static List<long[]> splitByDay(long start, long end, int pages, long chars, TimeZone tz) {
        List<long[]> out = new ArrayList<long[]>();
        if (end <= start) return out;
        long total = end - start, t = start;
        int pLeft = pages; long cLeft = chars;
        while (t < end) {
            long cut = Math.min(end, nextDayStart(t, tz));
            long ms = cut - t;
            boolean last = cut >= end;
            int pg = last ? pLeft : (int) Math.round((double) pages * ms / total);
            long ch = last ? cLeft : Math.round((double) chars * ms / total);
            pg = Math.min(pg, pLeft); ch = Math.min(ch, cLeft);
            pLeft -= pg; cLeft -= ch;
            out.add(new long[] { day(t, tz), ms, pg, ch });
            t = cut;
        }
        return out;
    }

    // ------------------------------------------------------------------ 计时（给阅读页用，C 批接）

    /**
     * 阅读页的计时器：每次翻页 / 离开 / 回来告诉它，它算出这一段读了多久、算不算一页，按天切好，攒着等 {@link #drain}。
     * 规则（对标 KOReader statistics 的“最短 / 最长停留”，再加按速度的发呆封顶）：
     *  - 息屏 / 屏保（sleeping = true）期间不算；两个时钟（开机时钟和墙上时间）取小的，冻结、改系统时间都不会多算；
     *  - 一页停留超过封顶只算封顶：不知道速度时 5 分钟，知道这本书平均一页 x 秒后是 4x（最少 90 秒，最多 5 分钟）——
     *    看着书发呆、亮屏放在桌上不会把时间拉长；
     *  - 停留不到 2 秒的一页（快速翻找）：时间照算，页数不算（不然速度会虚高）；
     *  - 离开阅读器时最后一段最多算 2 分钟。
     * 纯 Java，时刻由调用方传入（测试里假时钟）。
     */
    static final class Tracker {
        final TimeZone tz;
        long typicalPageMs;            // 这本书平均一页多少毫秒（0 = 不知道）
        private long anchorUp, anchorWall;   // 这一页开始的时刻（0 = 没在计时）
        private long sessionMs; private int sessionPages; private long sessionChars;
        private final List<long[]> pending = new ArrayList<long[]>();

        Tracker(TimeZone tz) { this.tz = tz == null ? TimeZone.getDefault() : tz; }

        long cap() {
            if (typicalPageMs <= 0) return MAX_PAGE_MS;
            return Math.max(IDLE_FLOOR, Math.min(MAX_PAGE_MS, typicalPageMs * IDLE_FACTOR));
        }

        /** 回到阅读页（onResume）。 */
        void resume(long up, long wall, boolean sleeping) {
            anchorUp = sleeping ? 0 : up;
            anchorWall = sleeping ? 0 : wall;
        }

        /**
         * 翻了一页（delta：往后 +1、往前 -1，跳转 0）。charsOnPage：刚读完的那一页有多少字（不知道给 0）。
         * 返回这一页算了多少毫秒。
         */
        long turn(long up, long wall, int delta, long charsOnPage, boolean sleeping) {
            long dt = elapsed(up, wall, sleeping, cap());
            boolean counts = delta > 0 && dt >= MIN_PAGE_MS;
            book(wall, dt, counts ? 1 : 0, counts ? Math.max(0, charsOnPage) : 0);
            anchorUp = sleeping ? 0 : up;
            anchorWall = sleeping ? 0 : wall;
            return dt;
        }

        /** 离开阅读页（onPause）：最后一段最多 2 分钟。 */
        long pause(long up, long wall, boolean sleeping) {
            long dt = elapsed(up, wall, sleeping, Math.min(cap(), MAX_TAIL_MS));
            book(wall, dt, 0, 0);
            anchorUp = 0; anchorWall = 0;
            return dt;
        }

        private long elapsed(long up, long wall, boolean sleeping, long cap) {
            if (sleeping || anchorUp <= 0) return 0;
            long dt = Math.min(up - anchorUp, wall - anchorWall);
            if (dt <= 0) return 0;
            return Math.min(dt, cap);
        }

        private void book(long endWall, long ms, int pages, long chars) {
            if (ms <= 0 && pages <= 0) return;
            sessionMs += ms; sessionPages += pages; sessionChars += chars;
            for (long[] p : splitByDay(endWall - Math.max(1, ms), endWall, pages, chars, tz)) {
                if (ms <= 0) p[1] = 0;
                long[] last = pending.isEmpty() ? null : pending.get(pending.size() - 1);
                if (last != null && last[0] == p[0]) { last[1] += p[1]; last[2] += p[2]; last[3] += p[3]; }
                else pending.add(p);
            }
        }

        long sessionMs() { return sessionMs; }
        int sessionPages() { return sessionPages; }
        long sessionChars() { return sessionChars; }
        boolean hasPending() { return !pending.isEmpty(); }
        /** 攒着的 {day, ms, pages, chars}，取走后清空（交给 ReadStore 写盘）。 */
        List<long[]> drain() { List<long[]> o = new ArrayList<long[]>(pending); pending.clear(); return o; }
        long pendingMs() { long s = 0; for (long[] p : pending) s += p[1]; return s; }
        int pendingPages() { int s = 0; for (long[] p : pending) s += (int) p[2]; return s; }
    }

    // ------------------------------------------------------------------ 速度、预计

    static final class Speed {
        long ms; int pages; long chars;   // 算速度用的样本
        double pagesPerHour() { return ms <= 0 ? 0 : pages * 3600000.0 / ms; }
        double charsPerMin() { return ms <= 0 || chars <= 0 ? 0 : chars * 60000.0 / ms; }
        long msPerPage() { return pages <= 0 ? 0 : ms / pages; }
        boolean known() { return pages >= MIN_SPEED_PAGES && ms >= MIN_SPEED_MS; }
    }

    static final int MIN_SPEED_PAGES = 5;
    static final long MIN_SPEED_MS = 3 * 60_000L;
    /** 速度只看最近读的这么多页（够了就停），读得越来越快 / 慢时跟得上。 */
    static final int SPEED_WINDOW_PAGES = 200;

    /** 这本书的阅读速度：从最近一天往前取，攒够 200 页为止；分不出哪天的老数据（day 0）最后才用。只算有页数的天。 */
    static Speed speed(Book b) {
        Speed s = new Speed();
        if (b == null) return s;
        List<Integer> ds = new ArrayList<Integer>(b.days.descendingKeySet());
        if (ds.remove(Integer.valueOf(0))) ds.add(0);
        for (Integer d : ds) {
            long[] v = b.days.get(d);
            if (v[1] <= 0 || v[0] <= 0) continue;
            s.ms += v[0]; s.pages += (int) v[1];
            if (v[2] > 0) s.chars += v[2];
            if (s.pages >= SPEED_WINDOW_PAGES) break;
        }
        return s;
    }

    /** 全部书合起来的速度（一本书刚开始读、自己的速度还不准时用它）。 */
    static Speed overall(Ledger l, int fromDay) {
        Speed s = new Speed();
        if (l == null) return s;
        for (Book b : l.books.values())
            for (Map.Entry<Integer, long[]> e : b.days.entrySet()) {
                if (e.getKey() < fromDay && !(fromDay <= 0)) continue;
                long[] v = e.getValue();
                if (v[1] <= 0 || v[0] <= 0) continue;
                s.ms += v[0]; s.pages += (int) v[1]; s.chars += v[2];
            }
        return s;
    }

    /** 给页眉页脚（C 批）的结果。-1 = 算不出来（速度还不够准、不知道总页数）。 */
    static final class Estimate {
        long bookMs;              // 这本书一共读了多久（含这次还没写盘的）
        long sessionMs;           // 这次打开读了多久
        double pagesPerHour;      // 0 = 不知道
        double charsPerMin;       // 0 = 不知道（没有字数记录）
        long msPerPage;           // 0 = 不知道
        long chapterLeftMs = -1;  // 本章还要多久
        long bookLeftMs = -1;     // 全书还要多久
        int finishDays = -1;      // 按最近的阅读节奏，还要几天读完
        int finishDay;            // 预计读完那天 yyyyMMdd（0 = 不知道）
        boolean fromAll;          // 速度用的是全部书的平均（这本读得太少）
    }

    /**
     * 算页眉页脚要的数。
     *  b：这本书的汇总（可为 null）；all：全部书的速度（这本书样本太少时用）；page：当前第几页（从 1 数）；total：全书页数；
     *  chapterPagesLeft：本章当前页之后还有几页（不知道给 -1）；sessionMs / sessionPages / sessionChars：这次打开读的（还没写盘的也算进来）；
     *  today：今天 yyyyMMdd。
     * 速度：这本书的历史速度和这次的速度按页数加权（这次至少 5 页、3 分钟才用）。
     * 读完日期：最近 14 天里这本书平均每天读多久（没读的天算 0）；14 天里都没读，用开始到最后一次的平均。
     */
    static Estimate estimate(Book b, Speed all, int page, int total, int chapterPagesLeft,
                             long sessionMs, int sessionPages, long sessionChars, int today) {
        Estimate e = new Estimate();
        e.bookMs = (b == null ? 0 : b.ms) + Math.max(0, sessionMs);
        e.sessionMs = Math.max(0, sessionMs);
        Speed s = speed(b);
        if (sessionPages >= MIN_SPEED_PAGES && sessionMs >= MIN_SPEED_MS) {
            s.ms += sessionMs; s.pages += sessionPages; s.chars += Math.max(0, sessionChars);
        }
        if (!s.known() && all != null && all.known()) { s = all; e.fromAll = true; }
        if (!s.known()) return e;
        e.pagesPerHour = s.pagesPerHour();
        e.charsPerMin = s.charsPerMin();
        e.msPerPage = s.msPerPage();
        if (chapterPagesLeft >= 0) e.chapterLeftMs = chapterPagesLeft * e.msPerPage;
        if (total > 0 && page > 0) {
            int left = Math.max(0, total - page);
            e.bookLeftMs = left * e.msPerPage;
            long daily = dailyPace(b, today, e.sessionMs);
            if (left == 0) { e.finishDays = 0; e.finishDay = today; }
            else if (daily > 0) {
                e.finishDays = (int) Math.min(36500, (e.bookLeftMs + daily - 1) / daily);
                e.finishDay = addDays(today, e.finishDays);
            }
        }
        return e;
    }

    static final int PACE_DAYS = 14;

    /** 这本书平均每天读多少毫秒：最近 14 天（含今天，今天这次还没写盘的也算）；都没读就用开始到最后一次之间的平均。 */
    static long dailyPace(Book b, int today, long unsavedMs) {
        long sum = Math.max(0, unsavedMs);
        int from = addDays(today, -(PACE_DAYS - 1));
        if (b != null) for (Map.Entry<Integer, long[]> en : b.days.tailMap(from, true).entrySet()) if (en.getKey() <= today) sum += en.getValue()[0];
        if (sum > 0) return sum / PACE_DAYS;
        if (b == null) return 0;
        int f = b.firstDay(), l = b.lastDay();
        if (f <= 0 || l <= 0) return 0;
        long dated = 0;
        for (Map.Entry<Integer, long[]> en : b.days.entrySet()) if (en.getKey() > 0) dated += en.getValue()[0];
        return dated / (daysBetween(f, l) + 1);
    }

    // ------------------------------------------------------------------ 汇总（图表用）

    /** 从 from 开始连续 n 天，每天的值（map 里没有的是 0）。 */
    static long[] series(Map<Integer, Long> m, int from, int n) {
        long[] out = new long[Math.max(0, n)];
        int d = from;
        for (int i = 0; i < n; i++) { Long v = m.get(d); out[i] = v == null ? 0 : v; d = addDays(d, 1); }
        return out;
    }

    /** 一年里 12 个月的合计。 */
    static long[] months(Map<Integer, Long> m, int year) {
        long[] out = new long[12];
        for (Map.Entry<Integer, Long> e : m.entrySet()) {
            int d = e.getKey();
            if (d / 10000 != year) continue;
            out[d / 100 % 100 - 1] += e.getValue();
        }
        return out;
    }

    static int daysInMonth(int year, int month) {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.clear(); c.set(year, month - 1, 1);
        return c.getActualMaximum(Calendar.DAY_OF_MONTH);
    }

    /** 几个 map 按天相加（本机全部来源 + KOReader 导入…）。 */
    @SafeVarargs
    static TreeMap<Integer, Long> sum(Map<Integer, Long>... ms) {
        TreeMap<Integer, Long> out = new TreeMap<Integer, Long>();
        for (Map<Integer, Long> m : ms) if (m != null) for (Map.Entry<Integer, Long> e : m.entrySet()) {
            Long o = out.get(e.getKey());
            out.put(e.getKey(), (o == null ? 0 : o) + e.getValue());
        }
        return out;
    }

    /** 最长连续天数（每天至少 minMs）：在 [from, to] 里。 */
    static int longestStreak(Map<Integer, Long> m, int from, int to, long minMs) {
        int best = 0, cur = 0, prev = 0;
        for (Map.Entry<Integer, Long> e : new TreeMap<Integer, Long>(m).subMap(from, true, to, true).entrySet()) {
            if (e.getValue() < minMs) continue;
            int d = e.getKey();
            cur = prev != 0 && addDays(prev, 1) == d ? cur + 1 : 1;
            prev = d;
            best = Math.max(best, cur);
        }
        return best;
    }

    // ------------------------------------------------------------------ 年度报告

    static final class YearReport {
        int year;
        long totalMs;            // 全年合计（全部来源）
        int daysRead;            // 读满 minDay 的天数
        int longestStreak;
        int bestDay; long bestDayMs;
        int bestMonth = -1; long bestMonthMs;   // 0..11
        long[] months = new long[12];
        int finished;            // 读完几本
        List<String> finishedTitles = new ArrayList<String>();
        String topTitle = ""; long topMs;        // 读得最久的一本（内置阅读器 + 导入）
        int books;               // 读过几本（有按书记录的）
        int pages;               // 翻了多少页（按书记录的）
        double pagesPerHour;     // 按书记录算的平均速度
        int topHour = -1;        // 最常在几点读（0..23；-1 = 不知道）
        long builtinMs, koMs;    // 其中内置阅读器 / KOReader 导入
    }

    /**
     * 年度报告。days：每天合计毫秒（全部来源）；ledger：按书记录；finishedTitles：这一年读完的书（读书票）；
     * hours：0..23 点各多少毫秒（这一年的，没有就给全部时间的；可为 null）。
     */
    static YearReport year(int year, Map<Integer, Long> days, Ledger ledger, List<String> finishedTitles, long[] hours, long minDayMs) {
        YearReport r = new YearReport();
        r.year = year;
        int from = year * 10000 + 101, to = year * 10000 + 1231;
        for (Map.Entry<Integer, Long> e : days.entrySet()) {
            int d = e.getKey(); long v = e.getValue();
            if (d < from || d > to) continue;
            r.totalMs += v;
            if (v >= minDayMs) r.daysRead++;
            if (v > r.bestDayMs) { r.bestDayMs = v; r.bestDay = d; }
            r.months[d / 100 % 100 - 1] += v;
        }
        for (int i = 0; i < 12; i++) if (r.months[i] > r.bestMonthMs) { r.bestMonthMs = r.months[i]; r.bestMonth = i; }
        r.longestStreak = longestStreak(days, from, to, minDayMs);
        if (finishedTitles != null) { r.finished = finishedTitles.size(); r.finishedTitles.addAll(finishedTitles); }
        long spMs = 0; int spPg = 0;
        if (ledger != null) for (Book b : ledger.books.values()) {
            long ms = 0; int pg = 0;
            for (Map.Entry<Integer, long[]> e : b.days.subMap(from, true, to, true).entrySet()) { ms += e.getValue()[0]; pg += (int) e.getValue()[1]; }
            if (ms <= 0 && pg <= 0) continue;
            r.books++; r.pages += pg;
            if (pg > 0) { spMs += ms; spPg += pg; }
            if (ms > r.topMs) { r.topMs = ms; r.topTitle = b.title; }
        }
        if (ledger != null) {
            for (Map.Entry<Integer, Long> e : ledger.koDays.subMap(from, true, to, true).entrySet()) r.koMs += e.getValue();
            for (Map.Entry<Integer, Long> e : ledger.localDays.subMap(from, true, to, true).entrySet()) r.builtinMs += e.getValue();
        }
        if (spMs >= MIN_SPEED_MS && spPg >= MIN_SPEED_PAGES) r.pagesPerHour = spPg * 3600000.0 / spMs;
        if (hours != null) { long best = 0; for (int h = 0; h < Math.min(24, hours.length); h++) if (hours[h] > best) { best = hours[h]; r.topHour = h; } }
        return r;
    }

    // ------------------------------------------------------------------ 目标

    /** 今年读完了几本（读书票的读完日 yyyyMMdd）。 */
    static int finishedIn(int year, Collection<String> endDays) {
        int n = 0;
        if (endDays != null) for (String d : endDays) if (d != null && d.startsWith(String.valueOf(year))) n++;
        return n;
    }

    /** 按今年过去的比例，年度目标现在该读完几本（跟上进度用）。 */
    static int onTrack(int goal, int today) {
        int y = today / 10000;
        int dayOfYear = daysBetween(y * 10000 + 101, today) + 1;
        int len = daysBetween(y * 10000 + 101, (y + 1) * 10000 + 101);
        return (int) Math.floor((double) goal * dayOfYear / len);
    }

    // ------------------------------------------------------------------ 迁移（老数据 → 按书按天）

    /**
     * 把已有的阅读档案（prefs "journal"）和使用统计（prefs "usage_stats"）换成按书按天的记录（src = mig）。不改老数据。
     *  - 每本书累计的 b.&lt;key&gt;.ms / pg 是总数，迁移后这本书的合计和它完全一样；
     *  - 最近 70 天里有 dl.yyyyMMdd（这天读过哪几本）的：这天内置阅读器的时长（usage_stats 的 read.app.com.veradroid.home.yyyyMMdd.ms，
     *    只留 62 天）和翻页数（journal 的 pg.yyyyMMdd）按这天每本书前进的页数分（dp 页码差；分不出就平分），不超过这本书的总数；
     *  - 开始日和最后一天是同一天的书：全部算在那天；
     *  - 剩下分不出哪天的放在 day 0（按书合计里有，按天的图表里没有）。
     */
    static List<Rec> migrate(Map<String, ?> journal, Map<String, ?> usage) {
        List<Rec> out = new ArrayList<Rec>();
        if (journal == null) return out;
        Map<String, long[]> totals = new LinkedHashMap<String, long[]>();   // key → {ms, pages}
        for (String k : journal.keySet()) {
            if (!k.startsWith("b.")) continue;
            int dot = k.lastIndexOf('.');
            if (dot <= 2) continue;
            String key = k.substring(2, dot), f = k.substring(dot + 1);
            if (!f.equals("ms") && !f.equals("pg")) continue;
            long[] t = totals.get(key);
            if (t == null) { t = new long[2]; totals.put(key, t); }
            if (f.equals("ms")) t[0] = Math.max(0, lnum(journal.get(k))); else t[1] = Math.max(0, lnum(journal.get(k)));
        }
        Map<String, long[]> left = new HashMap<String, long[]>();
        for (Map.Entry<String, long[]> e : totals.entrySet()) left.put(e.getKey(), e.getValue().clone());
        List<String> dlDays = new ArrayList<String>();
        for (String k : journal.keySet()) if (k.startsWith("dl.") && k.length() == 11) dlDays.add(k.substring(3));
        Collections.sort(dlDays);
        Map<String, Long> lastPage = new HashMap<String, Long>();
        for (String d : dlDays) {
            int day = (int) num(d);
            if (day <= 0) continue;
            List<String> ks = new ArrayList<String>();
            for (String k : String.valueOf(journal.get("dl." + d)).split(",")) if (k.length() > 0 && left.containsKey(k) && !ks.contains(k)) ks.add(k);
            long dayMs = usage == null ? -1 : (usage.containsKey("read.app." + BUILTIN_PKG + "." + d + ".ms") ? lnum(usage.get("read.app." + BUILTIN_PKG + "." + d + ".ms")) : -1);
            long dayPg = journal.containsKey("pg." + d) ? lnum(journal.get("pg." + d)) : -1;
            double[] w = new double[ks.size()];
            double wsum = 0;
            for (int i = 0; i < ks.size(); i++) {
                String k = ks.get(i);
                long at = journal.containsKey("dp." + d + "." + k) ? lnum(journal.get("dp." + d + "." + k)) : -1;
                Long prev = lastPage.get(k);
                if (at > 0) lastPage.put(k, at);
                w[i] = at > 0 && prev != null && at > prev ? at - prev : 0;
                wsum += w[i];
            }
            if (wsum <= 0) for (int i = 0; i < w.length; i++) { w[i] = 1; wsum += 1; }
            if (ks.isEmpty() || (dayMs <= 0 && dayPg <= 0)) continue;
            for (int i = 0; i < ks.size(); i++) {
                long[] l = left.get(ks.get(i));
                long ms = dayMs > 0 ? Math.min(l[0], Math.round(dayMs * w[i] / wsum)) : 0;
                long pg = dayPg > 0 ? Math.min(l[1], Math.round(dayPg * w[i] / wsum)) : 0;
                if (ms <= 0 && pg <= 0) continue;
                l[0] -= ms; l[1] -= pg;
                out.add(new Rec(day, ks.get(i), ms, (int) pg, 0, SRC_MIG));
            }
        }
        for (Map.Entry<String, long[]> e : left.entrySet()) {
            long[] l = e.getValue();
            if (l[0] <= 0 && l[1] <= 0) continue;
            String b = "b." + e.getKey() + ".";
            String s = String.valueOf(journal.get(b + "s")), last = String.valueOf(journal.get(b + "l"));
            int day = s.length() == 8 && s.equals(last) ? (int) Math.max(0, num(s)) : 0;
            out.add(new Rec(day, e.getKey(), l[0], (int) l[1], 0, SRC_MIG));
        }
        return out;
    }

    /** 和 Stats.BUILTIN_PKG 一样（这里不引用 Stats：它带 Android 依赖）。 */
    static final String BUILTIN_PKG = "com.veradroid.home";

    private static long lnum(Object o) {
        if (o instanceof Number) return ((Number) o).longValue();
        if (o == null) return 0;
        long v = num(String.valueOf(o));
        return v < 0 ? 0 : v;
    }

    // ------------------------------------------------------------------ 导出

    static String fmtDay(int d) {
        if (d <= 0) return "";
        return String.format(java.util.Locale.US, "%04d-%02d-%02d", d / 10000, d / 100 % 100, d % 100);
    }

    private static String csv(String s) {
        if (s == null) return "";
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0) return s;
        return '"' + s.replace("\"", "\"\"") + '"';
    }

    /** CSV：一行一本书一天（day 0 的日期列空着）。表头英文，Excel / Numbers / 表格软件都能直接开（带 UTF-8 BOM）。 */
    static String exportCsv(Ledger l, Map<Integer, Long> allDays) {
        StringBuilder b = new StringBuilder("﻿date,book,author,minutes,seconds,pages,chars,source,book_key\n");
        List<Book> books = new ArrayList<Book>(l.books.values());
        Collections.sort(books, new Comparator<Book>() { @Override public int compare(Book x, Book y) { return x.title.compareTo(y.title); } });
        List<String[]> rows = new ArrayList<String[]>();
        for (Book bk : books) for (Map.Entry<Integer, long[]> e : bk.days.entrySet()) {
            long[] v = e.getValue();
            rows.add(new String[] { fmtDay(e.getKey()), bk.title, bk.author, String.valueOf(Math.round(v[0] / 60000.0)), String.valueOf(v[0] / 1000), String.valueOf(v[1]), String.valueOf(v[2]),
                bk.koMs > 0 && bk.koMs == bk.ms ? "koreader" : "veradroid", bk.key });
        }
        Collections.sort(rows, new Comparator<String[]>() { @Override public int compare(String[] x, String[] y) { int r = x[0].compareTo(y[0]); return r != 0 ? r : x[1].compareTo(y[1]); } });
        for (String[] r : rows) {
            for (int i = 0; i < r.length; i++) { if (i > 0) b.append(','); b.append(csv(r[i])); }
            b.append('\n');
        }
        if (allDays != null && !allDays.isEmpty()) {   // 每天合计（含微信读书等第三方阅读应用）：另起一段
            b.append('\n').append("date,total_minutes_all_apps\n");
            for (Map.Entry<Integer, Long> e : new TreeMap<Integer, Long>(allDays).entrySet())
                b.append(fmtDay(e.getKey())).append(',').append(Math.round(e.getValue() / 60000.0)).append('\n');
        }
        return b.toString();
    }

    static String js(String s) {
        if (s == null) return "\"\"";
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default: if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    /** JSON：{format, exported, days:{date:minutes}, books:[{key,title,author,md5,ms,pages,chars,days:[[date,ms,pages,chars]...]}], goals}。 */
    static String exportJson(Ledger l, Map<Integer, Long> allDays, long exportedAt, int goalDayMin, int goalYearBooks) {
        StringBuilder b = new StringBuilder();
        b.append("{\"format\":\"veradroid-reading-stats\",\"version\":1,\"exported\":").append(exportedAt);
        b.append(",\"goals\":{\"daily_minutes\":").append(goalDayMin).append(",\"books_per_year\":").append(goalYearBooks).append('}');
        b.append(",\"days\":{");
        boolean first = true;
        if (allDays != null) for (Map.Entry<Integer, Long> e : new TreeMap<Integer, Long>(allDays).entrySet()) {
            if (!first) b.append(','); first = false;
            b.append(js(fmtDay(e.getKey()))).append(':').append(Math.round(e.getValue() / 60000.0));
        }
        b.append("},\"books\":[");
        first = true;
        for (Book bk : l.books.values()) {
            if (!first) b.append(','); first = false;
            b.append("{\"key\":").append(js(bk.key)).append(",\"title\":").append(js(bk.title)).append(",\"author\":").append(js(bk.author));
            if (bk.md5.length() > 0) b.append(",\"md5\":").append(js(bk.md5));
            b.append(",\"ms\":").append(bk.ms).append(",\"pages\":").append(bk.pages).append(",\"chars\":").append(bk.chars);
            if (bk.koMs > 0) b.append(",\"koreader_ms\":").append(bk.koMs);
            b.append(",\"days\":[");
            boolean f2 = true;
            for (Map.Entry<Integer, long[]> e : bk.days.entrySet()) {
                if (!f2) b.append(','); f2 = false;
                long[] v = e.getValue();
                b.append('[').append(js(fmtDay(e.getKey()))).append(',').append(v[0]).append(',').append(v[1]).append(',').append(v[2]).append(']');
            }
            b.append("]}");
        }
        return b.append("]}").toString();
    }
}
