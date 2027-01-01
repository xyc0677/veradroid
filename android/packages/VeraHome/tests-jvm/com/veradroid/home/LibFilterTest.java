package com.veradroid.home;

/**
 * #425 书库过滤：LibRules.systemFile（Kindle 系统文件 / 日志不进书库，不误伤真书）、LibRules.format（格式筛选的格式名）、
 * 以及书库索引 libidx 一行的新旧版本互读（R39 在尾部加了 4 个字段：2.0.152 读新索引、新版读 2.0.152 写回的索引）。
 * java -cp … com.veradroid.home.LibFilterTest
 */
public class LibFilterTest {
    static int fail = 0;
    static void ok(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fail++; }
    static void eq(Object want, Object got, String m) {
        boolean same = want == null ? got == null : want.equals(got);
        ok(same, m + (same ? "" : "  want=[" + want + "] got=[" + got + "]"));
    }

    /** 不是书：Kindle 自己的文件、侧车文件夹里的、日志。 */
    static final String[] SYS = {
        "/mnt/us/documents/My Clippings.txt",
        "/data/media/0/KindleLibrary/My Clippings.txt",
        "My Clippings (1).txt",
        "my clippings-2.txt",
        "My_Clippings.txt",
        "/mnt/us/documents/Kindle_Users_Guide.azw3",
        "Kindle_Users_Guide_EN.azw3",
        "Kindle User's Guide.pdf",
        "Kindle User’s Guide 4th Edition.azw",
        "Kindle_Quick_Start_Guide.pdf",
        "Kindle_用户指南.azw3",
        "Kindle用户指南.pdf",
        "Kindle 使用手册.azw3",
        "Kindle_用戶指南.azw3",
        "Kindleユーザーズガイド.azw3",
        "Kindle_Benutzerhandbuch.azw3",
        "Kindle_Guide_de_l'utilisateur.azw3",
        "Kindle_Guia_del_usuario.azw3",
        "/mnt/us/documents/三体.sdr/三体.txt",
        "/mnt/us/documents/abc.SDR/metadata.epub",
        "/data/media/0/Download/.thumbnails/x.pdf",
        ".hidden.epub",
        "/data/media/0/Download/logcat.txt",
        "/data/media/0/Download/logcat_20261218.txt",
        "bugreport-2026-12-18.txt",
        "dumpstate.txt",
        "tombstone_01.txt",
        "anr_2026.txt",
        "traces.txt",
        "crash_20261218.txt",
        "crashlog.txt",
        "app.log.txt",
        "debug_log.txt",
        "error_log.txt",
        "wechat_log.txt",
        "log.txt",
        "logs.txt",
        "log_20261218.txt",
        "log-3.txt",
        "log1.txt",
        "KPPMainApp_crash_1797.txt",
        "jailbroken.txt",
    };

    /** 真书（或者至少不该被规则自动藏掉的）：名字里碰巧有 log / guide / kindle / clippings / crash 的。 */
    static final String[] BOOKS = {
        "/mnt/us/documents/三体.azw3",
        "/data/media/0/Download/三体.txt",
        "Log Horizon.txt",
        "Log 1.txt",
        "logs of war.txt",
        "Logic.txt",
        "Logan.epub",
        "catalog.txt",
        "blog-2.txt",
        "dialog_1.txt",
        "Tombstone.txt",
        "Traces of Love.epub",
        "traces.epub",
        "Crash Course.txt",
        "crash.epub",
        "My Clippings.epub",
        "my clippings of history.pdf",
        "用户指南.txt",
        "Kindle入门.pdf",
        "The Kindle Guide to Writing.pdf",
        "Kindle Unlimited 书单.txt",
        "Guide to Kindle Users.epub",
        "log.epub",
        "/data/media/0/Books/作者/系列/第1卷.epub",
        "/data/media/0/Books/sdr/book.epub",
        "/data/media/0/Books/a.sdr.bak/book.epub",
        "BUGS.txt",
        "readme.txt",
    };

    public static void main(String[] a) {
        titles();
        for (String p : SYS) ok(LibRules.systemFile(p), "system file: " + p);
        for (String p : BOOKS) ok(!LibRules.systemFile(p), "real book: " + p);
        ok(!LibRules.systemFile(null), "null is not a system file");
        // #700：内部存储根目录里 books / BOOKS 也当书库文件夹；Books 本来就扫，不重复；别的名字不算
        eq("[/data/media/0/BOOKS, /data/media/0/books]", String.valueOf(LibRules.altBookDirs("/data/media/0", new String[] { "Books", "books", "Download", "BOOKS", "mybooks", "Books2", null })), "books folders by any case");
        eq("[]", String.valueOf(LibRules.altBookDirs("/data/media/0", new String[] { "Books", "Download" })), "only Books: nothing extra");
        eq("[]", String.valueOf(LibRules.altBookDirs("/data/media/0", null)), "unreadable root: nothing");

        // 格式名
        String[][] fmt = {
            { "a.epub", "EPUB" }, { "A.PDF", "PDF" }, { "a.txt", "TXT" }, { "a.mobi", "MOBI" }, { "a.azw3", "AZW3" }, { "a.azw", "AZW" },
            { "a.kfx", "KFX" }, { "a.cbz", "CBZ" }, { "a.cbr", "CBR" }, { "a.fb2", "FB2" }, { "a.fb2.zip", "FB2" }, { "a.txt.zip", "TXT" },
            { "a.epub.zip", "EPUB" }, { "a.umd.zip", "UMD" }, { "a.markdown", "MD" }, { "a.md", "MD" }, { "a.mhtml", "MHT" }, { "a.docx", "DOCX" },
            { "a.html", "HTML" }, { "a.htm", "HTML" }, { "A.HTM", "HTML" },
            { "/x/y.z/三体.Txt", "TXT" }, { "noext", "BOOK" }, { "a.zip", "ZIP" },
        };
        for (String[] f : fmt) eq(f[1], LibRules.format(f[0]), "format " + f[0]);

        // R66 / #472：documents / Books 下的 HTML 进书架，Download / Downloads 里的网页杂项排除
        String[] htmlKeep = {
            "/data/media/0/Books/三体.html",
            "/data/media/0/Books/小说/第一卷.htm",
            "/data/media/0/KindleLibrary/长文.html",
            "/data/media/0/KindleLibrary/子目录/ch1.HTM",
            "/mnt/us/documents/book.html",
            "/data/media/0/KindleBooks/note.htm",
            "/data/media/0/Books/MyDownload.html",
            "/data/media/0/Download/三体.epub",
            "/data/media/0/KindleLibrary/Downloads/三体.txt",
        };
        String[] htmlDrop = {
            "/data/media/0/Download/page.html",
            "/data/media/0/Download/sub/page.htm",
            "/data/media/0/Downloads/saved.html",
            "/data/media/0/KindleLibrary/Downloads/web.html",
            "/data/media/0/KindleLibrary/Downloads/sub/web.HTM",
            "/mnt/us/documents/Downloads/saved.htm",
            "/data/media/0/Books/Download/page.html",
            "/data/media/0/Books/Downloads/page.htm",
        };
        for (String p : htmlKeep) ok(!LibRules.excludedHtml(p), "html allowed: " + p);
        for (String p : htmlDrop) ok(LibRules.excludedHtml(p), "html excluded: " + p);
        ok(!LibRules.excludedHtml(null), "null html not excluded");

        indexCompat();

        // 速度：5000 个文件名（扫描上限）过一遍规则
        String[] names = new String[5000];
        for (int i = 0; i < names.length; i++) names[i] = "/data/media/0/Books/作者" + (i % 37) + "/第" + i + "卷 Kindle_Users_Guide" + (i % 3 == 0 ? ".sdr/x" : "") + ".epub";
        long t0 = System.nanoTime();
        int hits = 0;
        for (int r = 0; r < 4; r++) for (String n : names) if (LibRules.systemFile(n)) hits++;
        long ms = (System.nanoTime() - t0) / 1000000;
        System.out.println("time systemFile 20000 names " + ms + " ms (hits " + hits + ")");
        ok(ms < 2000, "systemFile is cheap");

        System.out.println(fail == 0 ? "LibFilterTest: all passed" : "LibFilterTest: " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ 索引新旧互读

    /** 2.0.152（R39 之前）的 Book 和读写索引的代码，原样抄自 git 0c7cd69d^:Lib.java 的 load / saveIndex。 */
    static final class OldBook {
        final String path; String title, author = ""; long mtime, size; boolean noCover;
        String metaTitle = "", metaAuthor = ""; boolean metaDone;
        OldBook(String p) { path = p; title = fileTitle(); }
        String fileTitle() { String n = path.substring(path.lastIndexOf('/') + 1); int d = n.lastIndexOf('.'); return d > 0 ? n.substring(0, d) : n; }
    }
    static final String OLD_META_VER = "m2";

    /** 旧版 load 的一本（返回 null = 旧版跳过这一行）。 */
    static OldBook oldLoad(String k, Object value, boolean retryCovers) {
        if (!k.startsWith("/") || !(value instanceof String)) return null;
        String[] f = ((String) value).split("\n", -1);
        if (f.length < 4) return null;
        OldBook b = new OldBook(k);
        try { b.mtime = Long.parseLong(f[0]); b.size = Long.parseLong(f[1]); } catch (Exception ex) { return null; }
        b.noCover = f.length > 4 && "1".equals(f[4]);
        if (b.noCover && retryCovers) { String lo = k.toLowerCase(java.util.Locale.US); if (lo.endsWith(".fb2") || lo.endsWith(".docx")) b.noCover = false; }
        if (f.length > 6 && OLD_META_VER.equals(f[6])) { b.metaTitle = f[5]; b.metaAuthor = f[3]; b.metaDone = true; }
        else {
            if (f[2].length() > 0 && !f[2].equals(b.fileTitle())) b.metaTitle = f[2];
            b.metaAuthor = f[3];
        }
        return b;
    }

    /** 旧版 saveIndex 的一本。 */
    static String oldSave(OldBook b) {
        return b.mtime + "\n" + b.size + "\n" + b.title.replace('\n', ' ') + "\n"
            + (b.metaAuthor == null ? "" : b.metaAuthor.replace('\n', ' ')) + "\n" + (b.noCover ? "1" : "0")
            + "\n" + (b.metaTitle == null ? "" : b.metaTitle.replace('\n', ' ')) + "\n" + (b.metaDone ? OLD_META_VER : "0");
    }

    static LibEntry full(String path) {
        LibEntry b = new LibEntry(path);
        b.mtime = 1797473231487L; b.size = 1234567;
        b.metaTitle = "三体2：黑暗森林"; b.metaAuthor = "刘慈欣"; b.metaDone = true; b.title = b.metaTitle;
        b.noCover = false;
        b.series = "地球往事"; b.seriesIdx = "2"; b.seriesDone = true;
        b.hitFor = b.title; b.hit = new Series.Hit("三体", 2);
        return b;
    }

    static void indexCompat() {
        String p = "/data/media/0/Books/三体2.epub";
        LibEntry nb = full(p);
        String row = LibRules.encode(nb);
        ok(row.split("\n", -1).length == 11, "new row has 11 fields (7 old + 4 R39 at the tail)");
        ok(row.startsWith(nb.mtime + "\n" + nb.size + "\n"), "first fields unchanged (mtime, size)");

        // 1. 旧版（2.0.152）读新版写的一行：不跳过、前 7 个字段意思不变
        OldBook ob = oldLoad(p, row, false);
        ok(ob != null, "2.0.152 reads a new row (not skipped)");
        if (ob != null) {
            eq(nb.mtime, ob.mtime, "old reads mtime"); eq(nb.size, ob.size, "old reads size");
            eq("三体2：黑暗森林", ob.metaTitle, "old reads the book title"); eq("刘慈欣", ob.metaAuthor, "old reads the author");
            ok(ob.metaDone, "old sees META_VER (no background re-read)"); ok(!ob.noCover, "old reads noCover");
        }
        // 没有封面、没有书名规则结果、规则认不出（hit = null）的行
        LibEntry nc = new LibEntry("/data/media/0/Books/x.fb2");
        nc.mtime = 5; nc.size = 6; nc.noCover = true; nc.metaDone = true; nc.seriesDone = true; nc.hitFor = "x"; nc.hit = null;
        OldBook oc = oldLoad(nc.path, LibRules.encode(nc), false);
        ok(oc != null && oc.noCover && oc.metaDone, "old reads a no-cover row");
        LibEntry nn = new LibEntry("/data/media/0/Books/y.txt");
        nn.mtime = 1; nn.size = 2;
        ok(oldLoad(nn.path, LibRules.encode(nn), false) != null, "old reads a row without meta / hit");

        // 2. 旧版再存一次（去掉尾部）→ 新版读：书名作者保留，系列按“没读过”重读，不出错
        String back = oldSave(ob);
        LibEntry rb = new LibEntry(p);
        ok(LibRules.decode(rb, back, false), "new reads a row written back by 2.0.152");
        eq("三体2：黑暗森林", rb.metaTitle, "title kept after the round trip through the old version");
        eq("刘慈欣", rb.metaAuthor, "author kept");
        ok(rb.metaDone, "meta not re-read");
        ok(!rb.seriesDone && rb.series.length() == 0 && rb.hitFor == null && rb.hit == null, "series fields empty -> re-read in the background");

        // 3. 新版读新版
        LibEntry r2 = new LibEntry(p);
        ok(LibRules.decode(r2, row, false), "new reads new");
        eq("地球往事", r2.series, "series"); eq("2", r2.seriesIdx, "series index"); ok(r2.seriesDone, "seriesDone");
        eq(nb.title, r2.hitFor, "hitFor"); ok(r2.hit != null && r2.hit.name.equals("三体") && r2.hit.index == 2, "title-rule hit");
        eq(row, LibRules.encode(withTitle(r2)), "encode(decode(row)) == row");
        LibEntry r3 = new LibEntry(nc.path);
        ok(LibRules.decode(r3, LibRules.encode(nc), false) && r3.hitFor.equals("x") && r3.hit == null && r3.noCover, "hit = null survives");

        // 4. 分隔符、换行出现在名字里：换成空格，字段数不变，旧版新版都还能读
        LibEntry bad = full("/data/media/0/Books/z.epub");
        bad.title = "a\nb"; bad.metaTitle = "a\nb"; bad.metaAuthor = "c\nd"; bad.series = "s\u0001t\nu"; bad.seriesIdx = "1\n2"; bad.hitFor = "h\u0001i"; bad.hit = new Series.Hit("n\u0001m", 3);
        String br = LibRules.encode(bad);
        ok(br.split("\n", -1).length == 11, "newlines / separators in names do not add fields");
        ok(oldLoad(bad.path, br, false) != null, "old reads a row with odd names");
        LibEntry bd = new LibEntry(bad.path);
        ok(LibRules.decode(bd, br, false) && "s t u".equals(bd.series) && bd.hit != null && "n m".equals(bd.hit.name), "odd names come back with spaces");

        // 5. 坏行：两边都跳过，不抛异常
        String[] broken = { "", "1\n2", "x\n2\nt\na", "1\ny\nt\na\n0\n\nm2\n\n\ns1\n" };
        for (String s : broken) {
            boolean n = LibRules.decode(new LibEntry(p), s, false);
            ok(!n && oldLoad(p, s, false) == null, "broken row skipped by both: " + s.replace("\n", "\\n"));
        }
        ok(!LibRules.decode(new LibEntry(p), null, false), "null row skipped");
        // 行数比 7 多、比 11 少（不会写出这种，但读到也不出错）
        LibEntry mid = new LibEntry(p);
        ok(LibRules.decode(mid, "1\n2\nt\na\n0\nT\nm2\nS\n3", false) && mid.series.length() == 0 && !mid.seriesDone, "8-10 field row: series ignored");
        // 老索引里 FB2 记成没有封面：升级时重新取
        LibEntry fb = new LibEntry("/data/media/0/Books/x.fb2");
        ok(LibRules.decode(fb, "1\n2\nx\n\n1\n\nm2", true) && !fb.noCover, "retryCovers clears noCover for FB2");
    }

    /** 书名排序：数字按数值比，其余照中文排序；次序必须自洽（两两比较能排成一条链）。 */
    static void titles() {
        String[] want = { "1 起点", "2 起点", "10 起点", "19 起点", "20 起点", "第1卷", "第02卷", "第3卷", "第10卷", "三体", "三体2", "三体10", "三体全集" };
        final java.text.Collator zh = java.text.Collator.getInstance(java.util.Locale.CHINA);
        String[][] pairs = { { "1", "2" }, { "2", "10" }, { "19", "20" }, { "第2卷", "第10卷" }, { "第02卷", "第3卷" }, { "三体", "三体2" }, { "三体2", "三体10" }, { "x9", "x10" }, { "12345678901234567890", "12345678901234567891" } };
        for (String[] x : pairs) ok(LibRules.byTitle(zh, x[0], x[1]) < 0 && LibRules.byTitle(zh, x[1], x[0]) > 0, x[0] + " < " + x[1]);
        ok(LibRules.byTitle(zh, "三体", "三体") == 0 && LibRules.byTitle(zh, "", "") == 0, "same title");
        for (String x : want) for (String y : want) for (String z : want)
            if (LibRules.byTitle(zh, x, y) < 0 && LibRules.byTitle(zh, y, z) < 0 && LibRules.byTitle(zh, x, z) >= 0) ok(false, "order not transitive: " + x + " / " + y + " / " + z);
        java.util.List<String> l = new java.util.ArrayList<String>(java.util.Arrays.asList("20", "3", "10", "1", "2", "19"));
        java.util.Collections.sort(l, new java.util.Comparator<String>() { @Override public int compare(String a, String b) { return LibRules.byTitle(zh, a, b); } });
        eq("[1, 2, 3, 10, 19, 20]", l.toString(), "1 2 3 10 19 20");
    }

    static LibEntry withTitle(LibEntry b) { b.title = b.metaTitle; return b; }
}
