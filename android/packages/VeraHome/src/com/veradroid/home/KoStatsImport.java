package com.veradroid.home;

import java.io.File;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * 导入 KOReader 的阅读统计（koreader/settings/statistics.sqlite3）—— 解析层，纯 Java。
 * 打开 SQLite 的那层在 {@link ReadStore#importKoreader}（Android 自带 android.database.sqlite），这里只吃一行一行的数据，
 * 所以 tests-jvm/KoStatsImportTest 用假数据就能测，不需要 JVM 上的 sqlite 驱动。
 *
 * KOReader 的表（plugins/statistics.koplugin/main.lua，数据库版本 20221111）：
 *   book(id, title, authors, notes, last_open, highlights, pages, series, language, md5, total_read_time, total_read_pages)
 *   page_stat_data(id_book, page, start_time, duration, total_pages)   start_time 是 Unix 秒，duration 秒；一行 = 在某页停了一次
 * md5 是 KOReader 的“部分 MD5”（{@link #partialMd5}），和 kosync 的默认识别方式同一个。
 *
 * 对本地书：先按部分 MD5（同一个文件），再按书名（去空格标点、不分大小写；同名多本时看作者）；都对不上的按书名单独建档
 * （key 同阅读档案的规则，以后在本机读这本书时自动合到一起）。
 * 换成本地时区按天汇总；一页跨午夜的按时间分到两天。每页停留最多算 5 分钟（KOReader 自己也有上限，这里再保一道）。
 */
final class KoStatsImport {

    static final class KoBook {
        long id; String title = "", authors = "", md5 = ""; long totalReadSec; int totalReadPages;
    }

    /** 本地的一本书（阅读档案或书库里的）：md5 不知道时留空，由 md5For 回调现算。 */
    static final class Local {
        String key, title = "", author = "", path = "", md5 = "";
        Local(String key, String title, String author, String path) { this.key = key; this.title = title == null ? "" : title; this.author = author == null ? "" : author; this.path = path == null ? "" : path; }
    }

    interface Md5Source { String md5(Local l); }

    static final class Result {
        final List<ReadStats.Rec> recs = new ArrayList<ReadStats.Rec>();
        final List<String> infoLines = new ArrayList<String>();
        int books, byMd5, byTitle, unmatched, rows, skipped;
        long ms;
        /** KOReader 书 id → 对上的 key（测试看）。 */
        final Map<Long, String> keyOf = new HashMap<Long, String>();
    }

    private final TimeZone tz;
    private final List<Local> locals;
    private final Md5Source md5s;
    private final Map<Long, KoBook> books = new LinkedHashMap<Long, KoBook>();
    private final Map<Long, String> keys = new HashMap<Long, String>();
    private final Map<String, long[]> agg = new LinkedHashMap<String, long[]>();   // key \t day → {ms, pages}
    private final Map<Long, Boolean> hasRows = new HashMap<Long, Boolean>();
    private final Result res = new Result();
    private Map<String, Local> byMd5;

    KoStatsImport(TimeZone tz, List<Local> locals, Md5Source md5s) {
        this.tz = tz == null ? TimeZone.getDefault() : tz;
        this.locals = locals == null ? new ArrayList<Local>() : locals;
        this.md5s = md5s;
    }

    /** book 表的一行（先把书都给完，再给 page_stat_data）。 */
    void book(long id, String title, String authors, String md5, long totalReadSec, int totalReadPages) {
        KoBook b = new KoBook();
        b.id = id; b.title = title == null ? "" : title.trim(); b.authors = authors == null ? "" : authors.trim();
        b.md5 = md5 == null ? "" : md5.trim().toLowerCase(Locale.US);
        b.totalReadSec = Math.max(0, totalReadSec); b.totalReadPages = Math.max(0, totalReadPages);
        books.put(id, b);
        res.books++;
    }

    /** page_stat_data 的一行。 */
    void page(long idBook, int page, long startSec, long durationSec) {
        String key = keyFor(idBook);
        if (key == null || durationSec <= 0 || startSec <= 0) { res.skipped++; return; }
        res.rows++;
        hasRows.put(idBook, true);
        long ms = Math.min(ReadStats.MAX_PAGE_MS, durationSec * 1000L);
        long start = startSec * 1000L;
        for (long[] p : ReadStats.splitByDay(start, start + ms, 1, 0, tz)) {
            String id = key + "\t" + p[0];
            long[] v = agg.get(id);
            if (v == null) { v = new long[2]; agg.put(id, v); }
            v[0] += p[1]; v[1] += p[2];
        }
        res.ms += ms;
    }

    /** 全部给完：出记录。没有逐页记录、只有 book 表合计的（很老的 KOReader）放到 day 0。 */
    Result finish() {
        for (KoBook b : books.values()) {
            if (hasRows.containsKey(b.id) || b.totalReadSec <= 0) continue;
            String key = keyFor(b.id);
            if (key == null) continue;
            long[] v = new long[] { b.totalReadSec * 1000L, b.totalReadPages };
            agg.put(key + "\t0", v);
            res.ms += v[0];
        }
        for (Map.Entry<String, long[]> e : agg.entrySet()) {
            String[] id = e.getKey().split("\t");
            res.recs.add(new ReadStats.Rec(Integer.parseInt(id[1]), id[0], e.getValue()[0], (int) e.getValue()[1], 0, ReadStats.SRC_KO));
        }
        for (Map.Entry<Long, String> e : keys.entrySet()) {
            KoBook b = books.get(e.getKey());
            if (b != null) res.infoLines.add(ReadStats.infoLine(e.getValue(), b.title, b.authors, b.md5));
        }
        res.keyOf.putAll(keys);
        return res;
    }

    private String keyFor(long idBook) {
        if (keys.containsKey(idBook)) return keys.get(idBook);
        KoBook b = books.get(idBook);
        if (b == null) return null;
        String k = match(b);
        keys.put(idBook, k);
        return k;
    }

    private String match(KoBook b) {
        if (b.md5.length() == 32) {
            if (byMd5 == null) {
                byMd5 = new HashMap<String, Local>();
                for (Local l : locals) {
                    String m = l.md5.length() > 0 ? l.md5 : md5s == null ? null : md5s.md5(l);
                    if (m != null && m.length() > 0) { l.md5 = m.toLowerCase(Locale.US); byMd5.put(l.md5, l); }
                }
            }
            Local l = byMd5.get(b.md5);
            if (l != null) { res.byMd5++; return l.key; }
        }
        String nt = norm(b.title);
        Local hit = null; int n = 0;
        if (nt.length() > 0) for (Local l : locals) {
            if (!norm(l.title).equals(nt) && !norm(fileBase(l.path)).equals(nt)) continue;
            n++;
            if (hit == null || (sameAuthor(l.author, b.authors) && !sameAuthor(hit.author, b.authors))) hit = l;
        }
        if (hit != null && (n == 1 || sameAuthor(hit.author, b.authors) || b.authors.length() == 0)) { res.byTitle++; return hit.key; }
        res.unmatched++;
        String t = b.title.length() > 0 ? b.title : "KOReader #" + b.id;
        return ReadStats.titleKey(t);
    }

    private static String fileBase(String path) {
        if (path == null || path.length() == 0) return "";
        String n = new File(path).getName();
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    /** 比书名：全角半角统一、去掉空白和标点、不分大小写。 */
    static String norm(String s) {
        if (s == null) return "";
        String t = Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isLetterOrDigit(c)) b.append(c);
        }
        return b.toString();
    }

    static boolean sameAuthor(String a, String b) {
        String x = norm(a), y = norm(b);
        if (x.length() == 0 || y.length() == 0) return false;
        return x.contains(y) || y.contains(x);
    }

    /**
     * KOReader 的部分 MD5（util.partialMD5）：从偏移 1024 << (2*i)（i = -1..10）各取 1024 字节拼起来算 MD5。
     * LuaJIT 的 bit.lshift 只取移位数低 5 位：i = -1 时是 1024 << 30，32 位溢出成 0，所以第一段从 0 开始；某处读不到（过了文件尾）就停。
     */
    static String partialMd5(File f) {
        RandomAccessFile in = null;
        try {
            in = new RandomAccessFile(f, "r");
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] buf = new byte[1024];
            long len = in.length();
            for (int i = -1; i <= 10; i++) {
                long off = i < 0 ? 0 : (1024L << (2 * i));
                if (off >= len) break;
                in.seek(off);
                int n = in.read(buf, 0, 1024);
                if (n <= 0) break;
                md.update(buf, 0, n);
            }
            StringBuilder b = new StringBuilder();
            for (byte x : md.digest()) b.append(String.format("%02x", x & 0xff));
            return b.toString();
        } catch (Exception e) {
            return null;
        } finally {
            try { if (in != null) in.close(); } catch (Exception ignored) { }
        }
    }
}
