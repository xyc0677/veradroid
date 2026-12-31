package com.veradroid.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;

/**
 * 阅读统计的存储和对外接口（批 B）。计算都在纯 Java 的 {@link ReadStats}，这里只管文件、Context、和 Journal / Stats 接起来。
 *
 * 文件（{@link Store#DIR}/readstats/，格式见 ReadStats 顶上）：
 *   reads.tsv   本机内置阅读器的按书按天记录 + 第一次运行时从老统计迁移来的（src = mig）
 *   ko.tsv      从 KOReader statistics.sqlite3 导入的（每次导入整份替换，可一键移除）
 * 目标和提示状态在 prefs "journal"：goal.day（每日分钟，0 = 不设）、goal.year（每年本数）、goal.day.hit（今天提示过了）、goal.year.hit。
 *
 * 给阅读页（C 批页眉页脚）的入口，都不需要改现有调用：
 *   {@link #estimate}   这本书已读时长、速度（页/小时、字/分钟）、本章 / 全书预计剩余、预计读完日期；
 *   {@link #tracker} + {@link #record}   新的计时（翻页 / 停留、发呆封顶、跨午夜切天、字数），替换 ReaderActivity.noteReadTurn 那一套时用。
 * 现在 ReaderActivity 走 Journal.addBook，Journal.addBook 里已经接到 {@link #add}，所以按书按天的记录不用等 C 批就开始攒。
 */
final class ReadStore {
    private ReadStore() { }

    private static final String SUB = "readstats";
    private static final int COMPACT_LINES = 4000;
    static final String EXPORT_DIR = "/data/media/0/VeraDroid/stats";

    private static ReadStats.Ledger cache;
    private static int cacheLines;

    static File dir() {
        File d = new File(Store.DIR, SUB);
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }
    private static File reads() { return new File(dir(), "reads.tsv"); }
    private static File ko() { return new File(dir(), "ko.tsv"); }

    static SharedPreferences prefs(Context c) { return Journal.p(c); }

    // ------------------------------------------------------------------ 读写

    private static List<String> readLines(File f) {
        List<String> out = new ArrayList<String>();
        if (!f.isFile()) return out;
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String s;
            while ((s = r.readLine()) != null) out.add(s);
        } catch (Exception ignored) {
        } finally { try { if (r != null) r.close(); } catch (Exception ignored) { } }
        return out;
    }

    private static boolean writeAll(File f, List<String> lines) {
        File tmp = new File(f.getPath() + ".tmp");
        try {
            Writer w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8");
            try { for (String s : lines) { w.write(s); w.write('\n'); } } finally { w.close(); }
            return tmp.renameTo(f);
        } catch (Exception e) { tmp.delete(); return false; }
    }

    private static void append(File f, List<String> lines) {
        if (lines.isEmpty()) return;
        try {
            boolean fresh = !f.isFile() || f.length() == 0;
            Writer w = new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8");
            try {
                if (fresh) { w.write(ReadStats.HEADER); w.write('\n'); }
                for (String s : lines) { w.write(s); w.write('\n'); }
            } finally { w.close(); }
        } catch (Exception ignored) { }
    }

    /** 账本（缓存）；第一次用时把老数据迁移过来。 */
    static synchronized ReadStats.Ledger ledger(Context c) {
        if (cache != null) return cache;
        migrateOnce(c);
        List<String> lines = readLines(reads());
        if (lines.size() > COMPACT_LINES) {
            List<String> comp = ReadStats.compact(lines);
            if (comp.size() * 2 < lines.size() && writeAll(reads(), comp)) lines = comp;
        }
        ReadStats.Ledger l = ReadStats.parse(lines, ReadStats.SRC_LOCAL, null);
        ReadStats.parse(readLines(ko()), ReadStats.SRC_KO, l);
        cacheLines = lines.size();
        // 书名、作者：本地书以阅读档案为准（改过书名的也跟着）
        try {
            SharedPreferences sp = prefs(c);
            for (ReadStats.Book b : l.books.values()) {
                String t = sp.getString("b." + b.key + ".t", "");
                if (t.length() > 0) b.title = t;
                String a = sp.getString("b." + b.key + ".a", "");
                if (a.length() > 0) b.author = a;
                if (b.title.length() == 0) b.title = "?";
            }
        } catch (Throwable ignored) { }
        cache = l;
        return l;
    }

    static synchronized void invalidate() { cache = null; }

    /**
     * 第一次：把阅读档案（每本书累计、每天读过哪几本到第几页）和使用统计（每天内置阅读器时长）拆成按书按天的记录。
     * 只读老数据不改；做过一次记在 prefs（rs.mig），reads.tsv 已经有了也不再做。
     */
    private static void migrateOnce(Context c) {
        SharedPreferences sp = prefs(c);
        if (sp.getBoolean("rs.mig", false)) return;
        File f = reads();
        if (!f.isFile() || f.length() == 0) {
            try {
                Map<String, ?> j = sp.getAll(), u = Store.prefs(c, "usage_stats").getAll();
                List<String> out = new ArrayList<String>();
                out.add(ReadStats.HEADER);
                for (ReadStats.Rec r : ReadStats.migrate(j, u)) out.add(r.line());
                if (!writeAll(f, out)) return;
            } catch (Throwable t) { return; }
        }
        sp.edit().putBoolean("rs.mig", true).putLong("rs.mig.at", System.currentTimeMillis()).apply();
    }

    /** 内置阅读器又读了一段（Journal.addBook 调，记在今天）。 */
    static void add(Context c, String key, String title, String author, long ms, int pages, long chars) {
        if (key == null || (ms <= 0 && pages <= 0)) return;
        List<long[]> one = new ArrayList<long[]>();
        one.add(new long[] { ReadStats.day(System.currentTimeMillis(), TimeZone.getDefault()), Math.max(0, ms), Math.max(0, pages), Math.max(0, chars) });
        addDays(c, key, title, author, one);
    }

    private static synchronized void addDays(Context c, String key, String title, String author, List<long[]> parts) {
        ReadStats.Ledger l = ledger(c);
        List<String> lines = new ArrayList<String>();
        ReadStats.Book b = l.books.get(key);
        if (b == null || b.title.length() == 0 || "?".equals(b.title)) {
            String t = title == null ? "" : title.trim();
            if (t.length() > 0) lines.add(ReadStats.infoLine(key, t, author, ""));
        }
        for (long[] p : parts) {
            if (p[1] <= 0 && p[2] <= 0) continue;
            ReadStats.Rec r = new ReadStats.Rec((int) p[0], key, p[1], (int) p[2], p[3], ReadStats.SRC_LOCAL);
            lines.add(r.line());
            l.add(r);
        }
        if (lines.isEmpty()) return;
        append(reads(), lines);
        ReadStats.Book nb = l.books.get(key);
        if (nb != null && (nb.title.length() == 0 || "?".equals(nb.title)) && title != null && title.trim().length() > 0) nb.title = title.trim();
        cacheLines += lines.size();
        if (cacheLines > COMPACT_LINES * 2) cache = null;   // 下次读时合并
    }

    /** 删掉这些书的按书记录（阅读档案“删除记录”一起调）。 */
    static synchronized void forget(Context c, Collection<String> keys) {
        if (keys == null || keys.isEmpty()) return;
        List<String> lines = new ArrayList<String>();
        for (String k : keys) if (k != null && k.length() > 0) lines.add(ReadStats.forgetLine(k));
        ledger(c);
        append(reads(), lines);
        if (ko().isFile()) append(ko(), lines);
        cache = null;
    }

    /** #587：清空按书按天的明细和 KOReader 导入的记录（Journal.clearAll 调）。 */
    static synchronized void clearAll() {
        try { reads().delete(); } catch (Throwable ignored) { }
        try { ko().delete(); } catch (Throwable ignored) { }
        cache = null;
    }

    // ------------------------------------------------------------------ 给阅读页（C 批）

    /** 这本书的汇总（没有记录返回 null）。 */
    static ReadStats.Book book(Context c, String path, String title) {
        return ledger(c).books.get(Journal.keyOf(c, title, "", path));
    }

    /** 全部书最近 90 天的平均速度（这本书读得太少时用）。 */
    static ReadStats.Speed overallSpeed(Context c) {
        int today = today();
        return ReadStats.overall(ledger(c), ReadStats.addDays(today, -90));
    }

    /**
     * 页眉页脚用：这本书已读时长、阅读速度、本章 / 全书预计剩余、预计读完日期。
     *  page：当前第几页（从 1 数）；total：全书页数；chapterPagesLeft：本章当前页之后还剩几页（不知道给 -1）；
     *  sessionMs / sessionPages / sessionChars：这次打开以来还没写进统计的（ReaderActivity 的 readPendingMs / readPendingPages，字数没有给 0）。
     * 只读内存里的账本（第一次调用会读一次文件，几毫秒）。
     */
    static ReadStats.Estimate estimate(Context c, String path, String title, int page, int total, int chapterPagesLeft,
                                       long sessionMs, int sessionPages, long sessionChars) {
        ReadStats.Book b = book(c, path, title);
        return ReadStats.estimate(b, overallSpeed(c), page, total, chapterPagesLeft, sessionMs, sessionPages, sessionChars, today());
    }

    /** 新计时器（C 批替换 noteReadTurn 时用）：已经按这本书的速度设好发呆封顶。 */
    static ReadStats.Tracker tracker(Context c, String path, String title) {
        ReadStats.Tracker t = new ReadStats.Tracker(TimeZone.getDefault());
        ReadStats.Speed s = ReadStats.speed(book(c, path, title));
        if (s.known()) t.typicalPageMs = s.msPerPage();
        return t;
    }

    /**
     * 把计时器攒着的写进统计：使用统计（今日 / 本周 / 按应用）、阅读档案（日历、每本书累计）、按书按天（带字数，跨午夜分到两天）。
     * 等于现在 ReaderActivity 里 Stats.addReading + Journal.addBook 两行。
     */
    static void record(Context c, String path, String title, ReadStats.Tracker t) {
        if (t == null || !t.hasPending()) return;
        List<long[]> parts = t.drain();
        long ms = 0; int pages = 0;
        for (long[] p : parts) { ms += p[1]; pages += (int) p[2]; }
        Stats.addReading(c, ms, pages, Stats.BUILTIN_PKG);
        String k = Journal.addBookTotals(c, path, title, "", ms, pages);
        if (k != null) addDays(c, k, title, "", parts);
    }

    // ------------------------------------------------------------------ 汇总

    static int today() { return ReadStats.day(System.currentTimeMillis(), TimeZone.getDefault()); }

    /** KOReader 导入的这天有几分钟（Journal.minutes 用）。 */
    static int koMinutes(Context c, String yyyymmdd) {
        try {
            TreeMap<Integer, Long> m = ledger(c).koDays;
            if (m.isEmpty()) return 0;
            Long v = m.get(Integer.parseInt(yyyymmdd));
            return v == null ? 0 : (int) (v / 60000L);
        } catch (Throwable t) { return 0; }
    }

    static long koTotalMs(Context c) {
        long s = 0;
        try { for (Long v : ledger(c).koDays.values()) s += v; } catch (Throwable ignored) { }
        return s;
    }

    /** 每天合计毫秒：全部来源（内置阅读器、微信读书等阅读应用、同账号别的设备、KOReader 导入）。 */
    static TreeMap<Integer, Long> allDays(Context c) {
        TreeMap<Integer, Long> out = new TreeMap<Integer, Long>();
        for (Map.Entry<String, Integer> e : Journal.allDays(c).entrySet()) {
            try { out.put(Integer.parseInt(e.getKey()), e.getValue() * 60000L); } catch (NumberFormatException ignored) { }
        }
        // 一天的合计不能比按书记录的还少（日历按分钟取整；老数据里两边各记各的）
        ReadStats.Ledger l = ledger(c);
        for (Map.Entry<Integer, Long> e : ReadStats.sum(l.localDays, l.koDays).entrySet()) {
            Long o = out.get(e.getKey());
            if (o == null || o < e.getValue()) out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    /** 这一年 0..23 点各读了多少毫秒（Journal.addTime 从这一版起按年记 hy.yyyy.h）；这一年没有、或升级时这一年已过了一段（记得不全）就返回 null。 */
    static long[] yearHours(Context c, int year) {
        SharedPreferences sp = prefs(c);
        String since = sp.getString("hy.since", null);
        if (since == null || since.length() != 8) return null;
        if (since.startsWith(String.valueOf(year)) && !since.endsWith("0101")) return null;
        long[] h = new long[24];
        long sum = 0;
        for (int i = 0; i < 24; i++) { h[i] = sp.getLong("hy." + year + "." + i, 0); sum += h[i]; }
        return sum > 0 ? h : null;
    }

    static long[] allHours(Context c) {
        SharedPreferences sp = prefs(c);
        long[] h = new long[24];
        for (int i = 0; i < 24; i++) h[i] = sp.getLong("h." + i, 0);
        return h;
    }

    /** 这一年读完的书名（读书票，本机 + 同账号别的设备）。 */
    static List<String> finishedTitles(Context c, int year) {
        List<String> out = new ArrayList<String>();
        for (Journal.Ticket t : Journal.tickets(c)) if (t.end != null && t.end.startsWith(String.valueOf(year))) out.add(t.title);
        return out;
    }

    static ReadStats.YearReport year(Context c, int year) {
        long[] h = yearHours(c, year);
        if (h == null && year == today() / 10000) h = allHours(c);   // 升级那年按年的时段记得不全：先用全部时间的
        return ReadStats.year(year, allDays(c), ledger(c), finishedTitles(c, year), h, Journal.MIN_DAY_MIN * 60000L);
    }

    // ------------------------------------------------------------------ 目标

    static int goalDay(Context c) { return prefs(c).getInt("goal.day", 0); }
    static int goalYear(Context c) { return prefs(c).getInt("goal.year", 0); }
    static void setGoalDay(Context c, int min) { prefs(c).edit().putInt("goal.day", Math.max(0, Math.min(600, min))).apply(); }
    static void setGoalYear(Context c, int n) { prefs(c).edit().putInt("goal.year", Math.max(0, Math.min(365, n))).apply(); }

    /** Journal.addTime 之后：今天的分钟（全部来源）刚够每日目标就提示一次。 */
    static void checkDayGoal(final Context c, long todayMs) {
        int g = goalDay(c);
        if (g <= 0 || todayMs < g * 60000L) return;
        SharedPreferences sp = prefs(c);
        String d = Journal.today();
        if (d.equals(sp.getString("goal.day.hit", ""))) return;
        sp.edit().putString("goal.day.hit", d).apply();
        toast(c, L.f("今天读满 {0} 分钟，每日阅读目标达成", g));
    }

    /** 读完一本（Journal.finish）之后：今年读完的本数刚到年度目标就提示一次。 */
    static void checkYearGoal(final Context c) {
        int g = goalYear(c);
        if (g <= 0) return;
        int y = today() / 10000;
        int n = finishedTitles(c, y).size();
        SharedPreferences sp = prefs(c);
        if (n < g || sp.getInt("goal.year.hit", 0) == y) return;
        sp.edit().putInt("goal.year.hit", y).apply();
        toast(c, L.f("今年已经读完 {0} 本，年度阅读目标达成", n));
    }

    private static void toast(final Context c, final String msg) {
        new Handler(Looper.getMainLooper()).post(new Runnable() { @Override public void run() {
            try { VeraToast.show(c.getApplicationContext(), msg); } catch (Throwable ignored) { }
        } });
    }

    // ------------------------------------------------------------------ 导出

    /** 导出到 /sdcard/VeraDroid/stats/（传书网页“文件”里能下载）。返回文件，失败 null。不在主线程调。 */
    static File export(Context c, boolean json) {
        try {
            ReadStats.Ledger l = ledger(c);
            String body = json ? ReadStats.exportJson(l, allDays(c), System.currentTimeMillis(), goalDay(c), goalYear(c))
                               : ReadStats.exportCsv(l, allDays(c));
            File d = new File(EXPORT_DIR);
            d.mkdirs();
            String name = "reading-" + today() + (json ? ".json" : ".csv");
            File f = new File(d, name), tmp = new File(d, "." + name + ".tmp");
            FileOutputStream o = new FileOutputStream(tmp);
            try { o.write(body.getBytes("UTF-8")); } finally { o.close(); }
            tmp.setReadable(true, false);
            if (!tmp.renameTo(f)) return null;
            return f;
        } catch (Throwable t) { return null; }
    }

    // ------------------------------------------------------------------ 导入 KOReader

    /** 常见位置：安卓版 KOReader、下载文件夹、Kindle 书库（documents）、VeraDroid 文件夹。 */
    static final String[] KO_DIRS = {
        "/data/media/0/koreader/settings", "/data/media/0/Download", "/data/media/0/KindleLibrary",
        "/data/media/0/VeraDroid", "/data/media/0/Books", "/data/media/0",
    };

    /** 找得到的 KOReader 统计库（文件名含 statistics、以 .sqlite3 / .sqlite / .db 结尾）。 */
    static List<File> findKoreaderDbs() {
        List<File> out = new ArrayList<File>();
        Set<String> seen = new HashSet<String>();
        for (String dn : KO_DIRS) {
            File[] fs = new File(dn).listFiles();
            if (fs == null) continue;
            for (File f : fs) {
                String n = f.getName().toLowerCase(java.util.Locale.US);
                if (!f.isFile() || !n.contains("statistics") || !(n.endsWith(".sqlite3") || n.endsWith(".sqlite") || n.endsWith(".db"))) continue;
                if (seen.add(f.getAbsolutePath())) out.add(f);
            }
        }
        return out;
    }

    /** 上次导入的说明（没导入过返回空）。 */
    static String lastImport(Context c) {
        SharedPreferences sp = prefs(c);
        long at = sp.getLong("ko.at", 0);
        if (at <= 0 || !ko().isFile()) return "";
        return L.f("{0} 从 {1} 导入：{2} 本书，{3}", new java.text.SimpleDateFormat("yyyy.MM.dd HH:mm", java.util.Locale.US).format(new java.util.Date(at)),
            sp.getString("ko.src", "?"), sp.getInt("ko.books", 0), L.t(Journal.fmtDur(koTotalMs(c))));
    }

    static synchronized void removeKoreader(Context c) {
        ko().delete();
        prefs(c).edit().remove("ko.at").remove("ko.src").remove("ko.books").apply();
        cache = null;
    }

    /**
     * 导入一份 KOReader statistics.sqlite3（整份替换上次导入的）。先拷到缓存目录再开（原文件可能是只读的、或带 -wal），只读查询。
     * 返回结果；打不开 / 不是 KOReader 的库抛异常（消息给用户看）。不在主线程调。
     */
    static KoStatsImport.Result importKoreader(Context c, File src) throws Exception {
        File tmpDir = new File(c.getCacheDir(), "koimport");
        deleteTree(tmpDir);
        tmpDir.mkdirs();
        File db = new File(tmpDir, "statistics.sqlite3");
        copy(src, db);
        for (String sfx : new String[] { "-wal", "-journal" }) {
            File s = new File(src.getPath() + sfx);
            if (s.isFile()) copy(s, new File(db.getPath() + sfx));
        }
        final List<KoStatsImport.Local> locals = localBooks(c);
        KoStatsImport imp = new KoStatsImport(TimeZone.getDefault(), locals, new KoStatsImport.Md5Source() {
            @Override public String md5(KoStatsImport.Local l) {
                File f = new File(l.path);
                return l.path.length() > 0 && f.isFile() ? KoStatsImport.partialMd5(f) : null;
            }
        });
        SQLiteDatabase d = SQLiteDatabase.openDatabase(db.getPath(), null, SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
        try {
            Cursor cb = d.rawQuery("SELECT * FROM book", null);
            try {
                int iId = cb.getColumnIndex("id"), iT = cb.getColumnIndex("title"), iA = cb.getColumnIndex("authors"), iM = cb.getColumnIndex("md5"),
                    iRt = cb.getColumnIndex("total_read_time"), iRp = cb.getColumnIndex("total_read_pages");
                if (iId < 0 || iT < 0) throw new IllegalArgumentException(L.t("这不是 KOReader 的阅读统计文件（没有 book 表）"));
                while (cb.moveToNext()) {
                    imp.book(cb.getLong(iId), cb.getString(iT), iA < 0 ? "" : cb.getString(iA), iM < 0 ? "" : cb.getString(iM),
                        iRt < 0 ? 0 : cb.getLong(iRt), iRp < 0 ? 0 : cb.getInt(iRp));
                }
            } finally { cb.close(); }
            Cursor cp;
            try { cp = d.rawQuery("SELECT id_book, page, start_time, duration FROM page_stat_data ORDER BY id_book, start_time", null); }
            catch (Exception e) { cp = null; }   // 很老的版本没有逐页表：只用 book 表合计
            if (cp != null) try {
                while (cp.moveToNext()) imp.page(cp.getLong(0), cp.getInt(1), cp.getLong(2), cp.getLong(3));
            } finally { cp.close(); }
        } finally { d.close(); deleteTree(tmpDir); }
        KoStatsImport.Result r = imp.finish();
        List<String> out = new ArrayList<String>();
        out.add(ReadStats.HEADER);
        out.add("# koreader " + src.getPath());
        out.addAll(r.infoLines);
        for (ReadStats.Rec x : r.recs) out.add(x.line());
        synchronized (ReadStore.class) {
            if (!writeAll(ko(), out)) throw new java.io.IOException(L.t("写不进统计文件"));
            cache = null;
        }
        prefs(c).edit().putLong("ko.at", System.currentTimeMillis()).putString("ko.src", src.getName()).putInt("ko.books", r.books).apply();
        return r;
    }

    /** 本地的书：阅读档案里有记录的 + 书库里的（书库这时候已经扫过就有）。 */
    static List<KoStatsImport.Local> localBooks(Context c) {
        List<KoStatsImport.Local> out = new ArrayList<KoStatsImport.Local>();
        Set<String> paths = new HashSet<String>();
        for (BookLog.Entry e : BookLog.entries(prefs(c).getAll())) {
            out.add(new KoStatsImport.Local(e.key, e.title, e.author, e.path));
            if (e.path.length() > 0) paths.add(e.path);
        }
        try {
            for (Lib.Book b : new ArrayList<Lib.Book>(Lib.all())) {
                if (b.path == null || paths.contains(b.path)) continue;
                paths.add(b.path);
                out.add(new KoStatsImport.Local(Journal.keyOf(c, b.title, b.author, b.path), b.title, b.author, b.path));
            }
        } catch (Throwable ignored) { }
        return out;
    }

    private static void copy(File a, File b) throws java.io.IOException {
        FileInputStream in = new FileInputStream(a);
        try {
            FileOutputStream o = new FileOutputStream(b);
            try { byte[] buf = new byte[65536]; int n; while ((n = in.read(buf)) > 0) o.write(buf, 0, n); } finally { o.close(); }
        } finally { in.close(); }
    }

    private static void deleteTree(File f) {
        File[] ks = f.listFiles();
        if (ks != null) for (File k : ks) deleteTree(k);
        f.delete();
    }

    /** 一年第几周的格子（年度热力格）用：这年 1 月 1 日所在那周的周一。 */
    static int yearGridStart(int year) { return ReadStats.monday(year * 10000 + 101); }

    /** 今天几点（本地）。 */
    static int hourNow() { return Calendar.getInstance().get(Calendar.HOUR_OF_DAY); }
}
