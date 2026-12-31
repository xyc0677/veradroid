package com.veradroid.home;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/**
 * KOReader statistics.sqlite3 导入的解析层（KoStatsImport.java，批 B）：用假的 book / page_stat_data 行（不需要 sqlite 驱动）。
 * 有 sqlite3 命令行时 tests/readstats-test.sh 另外自造一个小库，导出成行再喂进来（见 main 的参数）。
 */
public class KoStatsImportTest {
    static int fails;
    static void ok(boolean c, String what) { if (!c) { fails++; System.out.println("FAIL " + what); } else System.out.println("ok   " + what); }
    static void eq(Object a, Object b, String what) { ok(a == null ? b == null : a.equals(b), what + " (" + a + " vs " + b + ")"); }

    static final TimeZone SH = TimeZone.getTimeZone("Asia/Shanghai");

    static long sec(int y, int m, int d, int h, int mi) {
        java.util.Calendar c = java.util.Calendar.getInstance(SH);
        c.clear(); c.set(y, m - 1, d, h, mi, 0);
        return c.getTimeInMillis() / 1000;
    }

    public static void main(String[] args) throws Exception {
        md5();
        matching();
        if (args.length > 0) fromDump(args[0]);
        if (fails > 0) { System.out.println(fails + " FAILED"); System.exit(1); }
        System.out.println("all ok");
    }

    static void md5() throws Exception {
        File f = File.createTempFile("kostat", ".bin");
        f.deleteOnExit();
        byte[] b = new byte[5000];
        for (int i = 0; i < b.length; i++) b[i] = (byte) (i * 7);
        FileOutputStream o = new FileOutputStream(f); o.write(b); o.close();
        // 偏移 0、1024、4096 各取（最多）1024 字节，16384 已过文件尾
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
        md.update(b, 0, 1024); md.update(b, 1024, 1024); md.update(b, 4096, 5000 - 4096);
        StringBuilder sb = new StringBuilder(); for (byte x : md.digest()) sb.append(String.format("%02x", x & 0xff));
        eq(KoStatsImport.partialMd5(f), sb.toString(), "partial md5 = KOReader util.partialMD5");
        eq(KoStatsImport.partialMd5(new File("/nonexistent/x")), null, "missing file → null");
        eq(KoStatsImport.norm(" Ｔhe  Three-Body：Problem "), "thethreebodyproblem", "title normalisation");
        ok(KoStatsImport.sameAuthor("刘慈欣", "刘慈欣 著"), "author contains");
        ok(!KoStatsImport.sameAuthor("", "x"), "empty author never matches");
    }

    static void matching() {
        List<KoStatsImport.Local> locals = new ArrayList<KoStatsImport.Local>();
        locals.add(new KoStatsImport.Local("k1", "三体", "刘慈欣", "/b/santi.epub"));
        locals.add(new KoStatsImport.Local("k2", "红楼梦", "曹雪芹", "/b/hlm.epub"));
        locals.add(new KoStatsImport.Local("k3", "红楼梦", "", "/b/hlm2.txt"));
        locals.add(new KoStatsImport.Local("k4", "", "", "/b/Dune.epub"));
        final String md5k1 = "0123456789abcdef0123456789abcdef";
        KoStatsImport imp = new KoStatsImport(SH, locals, new KoStatsImport.Md5Source() {
            @Override public String md5(KoStatsImport.Local l) { return l.key.equals("k1") ? md5k1 : null; }
        });
        imp.book(1, "Santi (renamed)", "", md5k1.toUpperCase(), 0, 0);   // md5 对上
        imp.book(2, "红 楼 梦", "曹雪芹 著", "ffffffffffffffffffffffffffffffff", 0, 0);   // 书名对上，作者选 k2
        imp.book(3, "Dune", "Herbert", "", 0, 0);                          // 文件名对上
        imp.book(4, "没见过的书", "某人", "", 0, 0);                        // 对不上
        imp.book(5, "老版本", "", "", 7200, 40);                           // 只有合计
        imp.book(6, "红楼梦", "别人", "", 0, 0);                            // 同名两本、作者都不对 → 不合
        // 1：12-17 23:58 开始停 4 分钟（跨午夜），12-18 两页
        imp.page(1, 10, sec(2026, 12, 17, 23, 58), 240);
        imp.page(1, 11, sec(2026, 12, 18, 9, 0), 60);
        imp.page(1, 12, sec(2026, 12, 18, 9, 1), 3600);    // 发呆：封顶 5 分钟
        imp.page(2, 1, sec(2026, 12, 1, 20, 0), 30);
        imp.page(3, 1, sec(2026, 11, 30, 8, 0), 45);
        imp.page(4, 1, sec(2026, 11, 30, 8, 0), 45);
        imp.page(6, 1, sec(2026, 11, 29, 8, 0), 10);
        imp.page(99, 1, sec(2026, 11, 30, 8, 0), 45);      // 没有这本书
        imp.page(1, 13, sec(2026, 12, 18, 10, 0), 0);      // 0 秒
        KoStatsImport.Result r = imp.finish();
        eq(r.keyOf.get(1L), "k1", "matched by partial md5");
        eq(r.keyOf.get(2L), "k2", "matched by title, author picks among same titles");
        eq(r.keyOf.get(3L), "k4", "matched by file name");
        eq(r.keyOf.get(4L), ReadStats.titleKey("没见过的书"), "unmatched → title key");
        eq(r.keyOf.get(6L), ReadStats.titleKey("红楼梦"), "same title twice, wrong author → own key (same as journal's title key)");
        eq(r.byMd5, 1, "count md5"); eq(r.byTitle, 2, "count title"); eq(r.unmatched, 3, "count unmatched");
        eq(r.rows, 7, "rows used"); eq(r.skipped, 2, "rows skipped");
        ReadStats.Ledger l = new ReadStats.Ledger();
        for (ReadStats.Rec x : r.recs) { ok(ReadStats.SRC_KO.equals(x.src), "src ko " + x.key + "@" + x.day); l.add(x); }
        for (String s : r.infoLines) l.parse(s, ReadStats.SRC_KO);
        ReadStats.Book b1 = l.books.get("k1");
        eq(b1.dayMs(20261217), 120000L, "2 min before midnight");
        eq(b1.dayMs(20261218), 120000L + 60000L + ReadStats.MAX_PAGE_MS, "after midnight + capped idle page");
        eq(b1.pages, 3, "one page per row (split page counted once)");
        eq(l.koDays.get(20261130), 90000L, "day totals (local time)");
        eq(l.books.get(ReadStats.titleKey("老版本")).dayMs(0), 7200000L, "book-table totals only → day 0");
        eq(l.books.get(ReadStats.titleKey("没见过的书")).title, "没见过的书", "info line keeps the KOReader title");
        eq(r.ms, 120000L + 120000L + 60000L + ReadStats.MAX_PAGE_MS + 30000L + 45000L + 45000L + 10000L + 7200000L, "total ms");
        // 纽约时区：同一行落到前一天
        KoStatsImport ny = new KoStatsImport(TimeZone.getTimeZone("America/New_York"), locals, null);
        ny.book(1, "三体", "", "", 0, 0);
        ny.page(1, 1, sec(2026, 12, 18, 9, 0), 60);
        eq(ny.finish().recs.get(0).day, 20261217, "timezone decides the day");
    }

    /** sqlite3 -separator '|' 导出的两段（BOOK| / PAGE|），tests/readstats-test.sh 用自造的小库生成。 */
    static void fromDump(String path) throws Exception {
        List<String> lines = java.nio.file.Files.readAllLines(new File(path).toPath(), java.nio.charset.StandardCharsets.UTF_8);
        KoStatsImport imp = new KoStatsImport(SH, new ArrayList<KoStatsImport.Local>(), null);
        for (String s : lines) {
            String[] f = s.split("\\|", -1);
            if (f[0].equals("BOOK")) imp.book(Long.parseLong(f[1]), f[2], f[3], f[4], Long.parseLong(f[5]), Integer.parseInt(f[6]));
        }
        for (String s : lines) {
            String[] f = s.split("\\|", -1);
            if (f[0].equals("PAGE")) imp.page(Long.parseLong(f[1]), Integer.parseInt(f[2]), Long.parseLong(f[3]), Long.parseLong(f[4]));
        }
        KoStatsImport.Result r = imp.finish();
        eq(r.books, 2, "sqlite dump: books");
        eq(r.rows, 3, "sqlite dump: page rows");
        ReadStats.Ledger l = new ReadStats.Ledger();
        for (ReadStats.Rec x : r.recs) l.add(x);
        eq(l.books.get(ReadStats.titleKey("Dune")).ms, 150000L, "sqlite dump: Dune time");
        eq(l.koDays.get(20261218), 150000L + 20000L, "sqlite dump: day total");
    }
}
