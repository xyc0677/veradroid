package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * R24 书名智能识别：BookMeta（EPUB / MOBI / PDF 元数据）和 BookRename（按书名改名、键迁移）。样本都在这里现造，最小化。
 * java -cp … com.veradroid.home.BookMetaTest <临时目录>
 */
public class BookMetaTest {
    static int fail = 0;
    static void ok(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fail++; }
    static void eq(String want, String got, String m) { ok(want.equals(got), m + (want.equals(got) ? "" : "  want=[" + want + "] got=[" + got + "]")); }

    static File dir;
    static File put(String name, byte[] b) throws Exception {
        File f = new File(dir, name); FileOutputStream o = new FileOutputStream(f); o.write(b); o.close(); return f;
    }

    // ------------------------------------------------------------------ 造样本

    static byte[] epubBytes(String opfPath, byte[] opf, boolean withContainer) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        ZipOutputStream z = new ZipOutputStream(bo);
        z.putNextEntry(new ZipEntry("mimetype")); z.write("application/epub+zip".getBytes("US-ASCII")); z.closeEntry();
        if (withContainer) {
            z.putNextEntry(new ZipEntry("META-INF/container.xml"));
            z.write(("<?xml version=\"1.0\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">"
                + "<rootfiles><rootfile full-path=\"" + opfPath + "\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>").getBytes("UTF-8"));
            z.closeEntry();
        }
        z.putNextEntry(new ZipEntry(opfPath)); z.write(opf); z.closeEntry();
        z.close();
        return bo.toByteArray();
    }

    static String opf(String enc, String meta) {
        return "<?xml version=\"1.0\" encoding=\"" + enc + "\"?><package xmlns=\"http://www.idpf.org/2007/opf\" version=\"2.0\">"
            + "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:opf=\"http://www.idpf.org/2007/opf\">" + meta + "</metadata>"
            + "<manifest><item id=\"c1\" href=\"c1.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"c1\"/></spine>"
            + "<guide><reference type=\"text\" title=\"正文\" href=\"c1.xhtml\"/></guide></package>";
    }

    static void be16(ByteArrayOutputStream o, int v) { o.write(v >> 8); o.write(v); }
    static void be32(ByteArrayOutputStream o, long v) { o.write((int) (v >> 24)); o.write((int) (v >> 16)); o.write((int) (v >> 8)); o.write((int) v); }

    /** PalmDB（2 条记录）+ 第 0 条：PalmDOC 头 16 字节 + MOBI 头（232 字节）+ EXTH + full name。 */
    static byte[] mobiBytes(String pdbName, int enc, byte[] full, byte[][] exth, int[] exthType) throws Exception {
        ByteArrayOutputStream rec = new ByteArrayOutputStream();
        // PalmDOC header
        be16(rec, 1); be16(rec, 0); be32(rec, 100); be16(rec, 1); be16(rec, 4096); be32(rec, 0);
        int mhLen = 232;
        ByteArrayOutputStream ex = new ByteArrayOutputStream();
        if (exth != null) {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            for (int i = 0; i < exth.length; i++) { be32(body, exthType[i]); be32(body, 8 + exth[i].length); body.write(exth[i]); }
            ex.write("EXTH".getBytes("US-ASCII")); be32(ex, 12 + body.size()); be32(ex, exth.length); ex.write(body.toByteArray());
            while (ex.size() % 4 != 0) ex.write(0);
        }
        int fullOff = 16 + mhLen + ex.size();
        byte[] mh = new byte[mhLen];
        System.arraycopy("MOBI".getBytes("US-ASCII"), 0, mh, 0, 4);
        w32(mh, 4, mhLen); w32(mh, 8, 2); w32(mh, 12, enc);
        w32(mh, 84 - 16, fullOff); w32(mh, 88 - 16, full == null ? 0 : full.length);
        w32(mh, 128 - 16, exth != null ? 0x40 : 0);
        rec.write(mh);
        rec.write(ex.toByteArray());
        if (full != null) rec.write(full);
        rec.write(new byte[] { 0, 0 });
        byte[] r0 = rec.toByteArray();
        ByteArrayOutputStream f = new ByteArrayOutputStream();
        byte[] name = new byte[32];
        byte[] nb = pdbName.getBytes("ISO-8859-1");
        System.arraycopy(nb, 0, name, 0, Math.min(31, nb.length));
        f.write(name);
        f.write(new byte[28]);                       // attributes … uniqueIDseed 前面的字段
        f.write("BOOKMOBI".getBytes("US-ASCII"));    // type + creator（偏移 60）
        f.write(new byte[8]);                        // uniqueIDseed + nextRecordListID
        be16(f, 2);                                  // 偏移 76：记录数
        long off0 = 78 + 2 * 8 + 2;
        be32(f, off0); be32(f, 0);
        be32(f, off0 + r0.length); be32(f, 1);
        f.write(new byte[] { 0, 0 });
        f.write(r0);
        f.write("<html>text</html>".getBytes("US-ASCII"));
        return f.toByteArray();
    }
    static void w32(byte[] b, int o, long v) { b[o] = (byte) (v >> 24); b[o + 1] = (byte) (v >> 16); b[o + 2] = (byte) (v >> 8); b[o + 3] = (byte) v; }

    /** 最小 PDF：1 个页面对象 + Info 字典（infoBody 原样写进字节）。 */
    static byte[] pdfBytes(byte[] infoBody, boolean encrypt, int padMiddle) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write("%PDF-1.4\n%\u00e2\u00e3\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\n".getBytes("ISO-8859-1"));
        if (padMiddle > 0) { byte[] pad = new byte[padMiddle]; java.util.Arrays.fill(pad, (byte) ' '); o.write("3 0 obj\n<< /Info (".getBytes("US-ASCII")); o.write(pad); o.write(") >>\nendobj\n".getBytes("US-ASCII")); }
        if (infoBody != null) {
            o.write("7 0 obj\n<< ".getBytes("US-ASCII")); o.write(infoBody); o.write(" /Producer (x) >>\nendobj\n".getBytes("US-ASCII"));
        }
        o.write(("xref\n0 1\n0000000000 65535 f \ntrailer\n<< /Size 8 /Root 1 0 R" + (infoBody != null ? " /Info 7 0 R" : "")
            + (encrypt ? " /Encrypt 9 0 R" : "") + " >>\nstartxref\n0\n%%EOF\n").getBytes("US-ASCII"));
        return o.toByteArray();
    }

    static byte[] cat(byte[]... parts) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p);
        return o.toByteArray();
    }
    static byte[] a(String s) throws Exception { return s.getBytes("ISO-8859-1"); }

    public static void main(String[] args) throws Exception {
        dir = new File(args.length > 0 ? args[0] : System.getProperty("java.io.tmpdir") + "/bookmeta-test");
        dir.mkdirs();

        // ---------------------------------------------------------------- EPUB
        File e1 = put("123abc.epub", epubBytes("OEBPS/content.opf", opf("UTF-8",
            "<dc:title>  三体：地球往事  </dc:title><dc:creator opf:role=\"aut\">刘慈欣</dc:creator><dc:creator opf:role=\"trl\">某译者</dc:creator><dc:language>zh</dc:language>").getBytes("UTF-8"), true));
        BookMeta.Meta m = BookMeta.read(e1);
        eq("三体：地球往事", m.title, "epub utf-8 title (trimmed)");
        eq("刘慈欣", m.author, "epub author (translator role skipped)");
        eq("三体：地球往事", BookMeta.title(m, e1.getName()), "epub title usable");

        File e2 = put("下载 (3).epub", epubBytes("content.opf", opf("GBK", "<dc:title>红楼梦</dc:title><dc:creator>曹雪芹</dc:creator>").getBytes("GBK"), true));
        m = BookMeta.read(e2);
        eq("红楼梦", m.title, "epub GBK-declared OPF title");
        eq("曹雪芹", m.author, "epub GBK author");

        File e2b = put("gbk-mislabeled.epub", epubBytes("content.opf", opf("UTF-8", "<dc:title>西游记</dc:title>").getBytes("GBK"), true));
        eq("西游记", BookMeta.read(e2b).title, "epub OPF says UTF-8 but bytes are GBK");

        File e3 = put("no-meta.epub", epubBytes("content.opf", opf("UTF-8", "<dc:language>en</dc:language>").getBytes("UTF-8"), true));
        m = BookMeta.read(e3);
        eq("", m.title, "epub without dc:title -> empty");
        eq("", BookMeta.title(m, e3.getName()), "epub without title -> use file name");

        File e4 = put("nocontainer.epub", epubBytes("book/x.opf", opf("UTF-8", "<dc:title>Pride &amp; Prejudice</dc:title><dc:creator>Jane Austen</dc:creator>").getBytes("UTF-8"), false));
        m = BookMeta.read(e4);
        eq("Pride & Prejudice", m.title, "epub without container.xml: find the .opf, decode entities");
        eq("Jane Austen", m.author, "epub author (no role)");

        File e5 = put("Same Name.epub", epubBytes("content.opf", opf("UTF-8", "<dc:title>same_name</dc:title>").getBytes("UTF-8"), true));
        eq("", BookMeta.title(BookMeta.read(e5), e5.getName()), "title equal to file name -> treated as none");

        File e6 = put("broken.epub", a("PK\u0003\u0004 this is not really a zip at all"));
        m = BookMeta.read(e6);
        ok(m != null && m.title.length() == 0 && m.author.length() == 0, "corrupt epub -> empty, no exception");

        File e7 = put("multi.epub", epubBytes("content.opf", opf("UTF-8",
            "<dc:title id=\"t1\">主标题</dc:title><dc:title id=\"t2\">副标题</dc:title><meta refines=\"#t2\" property=\"title-type\">subtitle</meta>"
            + "<dc:creator>甲</dc:creator><dc:creator>乙</dc:creator>").getBytes("UTF-8"), true));
        m = BookMeta.read(e7);
        eq("主标题", m.title, "epub3: first non-subtitle title");
        eq("甲、乙", m.author, "multiple creators joined");

        File e8 = put("garbled.epub", epubBytes("content.opf", opf("UTF-8", "<dc:title>" + new String("中文书名".getBytes("UTF-8"), "ISO-8859-1") + "</dc:title>").getBytes("UTF-8"), true));
        eq("", BookMeta.title(BookMeta.read(e8), e8.getName()), "mojibake title rejected");

        // ---------------------------------------------------------------- MOBI / AZW3
        File m1 = put("下载 (1).mobi", mobiBytes("San_Ti", 65001, "三体".getBytes("UTF-8"),
            new byte[][] { "刘慈欣".getBytes("UTF-8"), "三体（典藏版）".getBytes("UTF-8") }, new int[] { 100, 503 }));
        m = BookMeta.read(m1);
        eq("三体（典藏版）", m.title, "mobi EXTH 503 updated title wins");
        eq("刘慈欣", m.author, "mobi EXTH 100 author");

        File m2 = put("x.azw3", mobiBytes("Some_Book", 65001, "The Full Name".getBytes("UTF-8"),
            new byte[][] { "Author A".getBytes("UTF-8"), "Author B".getBytes("UTF-8") }, new int[] { 100, 100 }));
        m = BookMeta.read(m2);
        eq("The Full Name", m.title, "azw3 full name when no 503");
        eq("Author A、Author B", m.author, "several EXTH 100 joined");

        File m3 = put("gbk.mobi", mobiBytes("gbk", 1252, "水浒传".getBytes("GBK"),
            new byte[][] { "施耐庵".getBytes("GBK") }, new int[] { 100 }));
        m = BookMeta.read(m3);
        eq("水浒传", m.title, "mobi cp1252 header with GBK bytes -> GBK");
        eq("施耐庵", m.author, "mobi GBK author");

        File m4 = put("noexth.mobi", mobiBytes("Palm_Name", 1252, "Caf\u00e9 Stories".getBytes("windows-1252"), null, null));
        m = BookMeta.read(m4);
        eq("Café Stories", m.title, "mobi without EXTH: full name in cp1252");
        eq("", m.author, "mobi without EXTH: no author");

        File m5 = put("nofull.mobi", mobiBytes("Only_Palm_Name", 65001, null, null, null));
        eq("Only Palm Name", BookMeta.read(m5).title, "mobi: fall back to the PalmDB name (underscores -> spaces)");

        byte[] good = mobiBytes("Trunc", 65001, "截断".getBytes("UTF-8"), new byte[][] { "x".getBytes("UTF-8") }, new int[] { 100 });
        File m6 = put("trunc.mobi", java.util.Arrays.copyOf(good, 100));
        m = BookMeta.read(m6);
        ok(m != null && !"截断".equals(m.title), "truncated mobi -> no crash, no bogus title");
        File m7 = put("junk.azw3", a("not a palm database"));
        ok(BookMeta.read(m7).title.length() == 0, "junk azw3 -> empty");

        // ---------------------------------------------------------------- PDF
        File p1 = put("scan_0001.pdf", pdfBytes(a("/Title (The Art of Computer Programming) /Author (Donald E. Knuth)"), false, 0));
        m = BookMeta.read(p1);
        eq("The Art of Computer Programming", m.title, "pdf literal title");
        eq("Donald E. Knuth", BookMeta.author(m, p1.getName()), "pdf author");

        byte[] u16 = "围城".getBytes("UTF-16BE");
        StringBuilder hex = new StringBuilder("FEFF");
        for (byte b : u16) hex.append(String.format("%02X", b & 0xff));
        File p2 = put("a1b2c3.pdf", pdfBytes(a("/Title <" + hex + "> /Author (Administrator)"), false, 0));
        m = BookMeta.read(p2);
        eq("围城", BookMeta.title(m, p2.getName()), "pdf UTF-16BE hex title");
        eq("", BookMeta.author(m, p2.getName()), "pdf author 'Administrator' ignored");

        File p3 = put("report.pdf", pdfBytes(a("/Title (Microsoft Word - report_final.docx) /Author (bob)"), false, 0));
        eq("", BookMeta.title(BookMeta.read(p3), p3.getName()), "pdf 'Microsoft Word - x.docx' rejected");

        File p4 = put("enc.pdf", pdfBytes(a("/Title (secret) "), true, 0));
        eq("", BookMeta.read(p4).title, "encrypted pdf: strings not trusted");

        File p5 = put("noinfo.pdf", pdfBytes(null, false, 0));
        eq("", BookMeta.read(p5).title, "pdf without /Info -> empty");

        File p6 = put("gbk.pdf", pdfBytes(cat(a("/Title ("), "平凡的世界".getBytes("GBK"), a(")")), false, 0));
        eq("平凡的世界", BookMeta.read(p6).title, "pdf raw GBK bytes in a literal string");

        File p7 = put("esc.pdf", pdfBytes(a("/Title (A \\(B\\) \\101\\102 C)"), false, 0));
        eq("A (B) AB C", BookMeta.read(p7).title, "pdf escapes: parens and octal");

        File p8 = put("digits.pdf", pdfBytes(a("/Title (20231105_001)"), false, 0));
        eq("", BookMeta.title(BookMeta.read(p8), p8.getName()), "pdf number-only title rejected");

        File p9 = put("big.pdf", pdfBytes(a("/Title (Far Away Info)"), false, 0));
        // Info 对象在头尾窗口外：中间塞 400 KB，把它挤到中间
        byte[] big = pdfBytes(null, false, 0);
        byte[] mid = new byte[400 * 1024]; java.util.Arrays.fill(mid, (byte) ' ');
        byte[] infoObj = a("7 0 obj\n<< /Title (Middle) >>\nendobj\n");
        byte[] head = java.util.Arrays.copyOf(big, big.length - a("xref\n0 1\n0000000000 65535 f \ntrailer\n<< /Size 8 /Root 1 0 R >>\nstartxref\n0\n%%EOF\n").length);
        File p10 = put("middle.pdf", cat(head, mid, infoObj, mid, a("xref\ntrailer\n<< /Size 8 /Root 1 0 R /Info 7 0 R >>\nstartxref\n0\n%%EOF\n")));
        long t0 = System.nanoTime();
        m = BookMeta.read(p10);
        ok(m.title.length() == 0, "pdf with /Info outside the head/tail windows: not read (only reads the ends)");
        eq("Far Away Info", BookMeta.read(p9).title, "small pdf info found");
        File p11 = put("junk.pdf", a("%PDF-1.4 garbage /Info 3 0 R ((((( <<<< "));
        ok(BookMeta.read(p11).title.length() == 0, "junk pdf -> empty, no exception");

        // ---------------------------------------------------------------- HTML（R66 / #472）
        File h1 = put("123.html", "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"author\" content=\"刘慈欣\"><title>三体 &amp; 黑暗森林</title></head><body><p>正文</p></body></html>".getBytes("UTF-8"));
        m = BookMeta.read(h1);
        eq("三体 & 黑暗森林", m.title, "html utf8 title");
        eq("刘慈欣", m.author, "html utf8 author");
        File h2 = put("gbk.htm", "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=gbk\"><title>红楼梦</title></head><body></body></html>".getBytes("GB18030"));
        eq("红楼梦", BookMeta.read(h2).title, "html gbk title");
        File h3 = put("notitle.html", "<html><body><p>no title</p></body></html>".getBytes("UTF-8"));
        eq("", BookMeta.read(h3).title, "html without title -> empty");
        ok(BookMeta.supported("book.html") && BookMeta.supported("BOOK.HTM"), "supported(html/htm)");

        // ---------------------------------------------------------------- TXT / 其它
        File t1 = put("小说.txt", "第一章".getBytes("UTF-8"));
        eq("", BookMeta.read(t1).title, "txt not parsed");
        ok(!BookMeta.supported("a.txt") && BookMeta.supported("A.AZW3") && BookMeta.supported("b.pdf"), "supported()");

        // ---------------------------------------------------------------- 判断
        ok(!BookMeta.usable("\uFFFD\uFFFD书", "", false), "replacement chars rejected");
        ok(!BookMeta.usable("????", "", false), "question marks rejected");
        ok(BookMeta.usable("Les Misérables", "", true), "French accents fine");
        ok(BookMeta.usable("1984", "", false), "'1984' fine for epub/mobi");
        ok(!BookMeta.usable("C:\\Users\\a\\book.doc", "", true), "path rejected for pdf");
        ok(!BookMeta.usable("unknown", "", false), "'unknown' rejected");

        // ---------------------------------------------------------------- 改名
        final Set<String> taken = new HashSet<String>();
        BookRename.Exists ex = new BookRename.Exists() { @Override public boolean at(File f) { return taken.contains(f.getName()); } };
        File src = new File("/mnt/us/documents/123abc.epub");
        eq("三体_地球往事.epub", BookRename.target(src, "三体/地球往事", ex).getName(), "illegal '/' replaced");
        eq("a_b_c_d_e_f_g_h_i.epub", BookRename.target(src, "a\\b:c*d?e\"f<g>h|i", ex).getName(), "all illegal chars replaced");
        eq("Title.epub", BookRename.target(src, " ..Title.. ", ex).getName(), "leading dots/spaces and trailing dots stripped");
        taken.add("红楼梦.epub"); taken.add("红楼梦 (2).epub");
        eq("红楼梦 (3).epub", BookRename.target(src, "红楼梦", ex).getName(), "same name -> numbered");
        ok(BookRename.target(src, "123abc", ex) == null, "same as current name -> null");
        ok(BookRename.target(src, "///", ex) == null, "nothing left after cleaning -> null");
        eq("123ABC.epub", BookRename.target(src, "123ABC", ex).getName(), "case-only change allowed");
        StringBuilder longT = new StringBuilder(); for (int i = 0; i < 200; i++) longT.append('长');
        File lt = BookRename.target(src, longT.toString(), ex);
        ok(lt != null && lt.getName().getBytes("UTF-8").length <= 190 && lt.getName().endsWith(".epub"), "long title cut to fit 255 bytes");
        eq("/mnt/us/documents", BookRename.target(src, "x", ex).getParent(), "stays in the same folder");

        // 进度键迁移
        Map<String, Object> rd = new HashMap<String, Object>();
        String o = "/sdcard/Books/123abc.epub", n = "/sdcard/Books/三体.epub";
        rd.put("p:" + o, 12); rd.put("t:" + o, 300); rd.put("r:" + o, 99L); rd.put("bm:" + o, "1:20;"); rd.put("d:" + o, true);
        rd.put("ti:" + o, "三体"); rd.put("p:/sdcard/Books/other.epub", 5); rd.put("p:" + o + ".bak", 7);
        BookRename.Edit ed = BookRename.readerKeys(rd, o, n);
        ok(Integer.valueOf(12).equals(ed.put.get("p:" + n)) && Integer.valueOf(300).equals(ed.put.get("t:" + n)), "progress keys moved");
        ok(Long.valueOf(99).equals(ed.put.get("r:" + n)) && "1:20;".equals(ed.put.get("bm:" + n)) && Boolean.TRUE.equals(ed.put.get("d:" + n)), "last-read / bookmarks / done moved with their types");
        ok(ed.remove.contains("p:" + o) && ed.remove.size() == 6, "old keys removed (only this book's)");
        ok(!ed.put.containsKey("p:/sdcard/Books/other.epub") && !ed.remove.contains("p:" + o + ".bak"), "other books untouched (no prefix match)");
        rd.put("p:" + n, 1);
        ok(!ed.empty() && !BookRename.readerKeys(rd, o, n).put.containsKey("p:" + n), "never overwrite a key the new path already has");

        // 阅读档案：路径换掉，key 不变；按路径找得回
        Map<String, Object> jr = new HashMap<String, Object>();
        jr.put("b.abc.t", "123abc"); jr.put("b.abc.p", o); jr.put("b.abc.ms", 600000L); jr.put("b.def.p", "/x/other.epub"); jr.put("books", "abc,def");
        BookRename.Edit je = BookRename.journalPaths(jr, o, n);
        ok(n.equals(je.put.get("b.abc.p")) && je.put.size() == 1 && je.remove.isEmpty(), "journal last path moved, key kept");
        jr.putAll(je.put);
        eq("abc", String.valueOf(BookRename.journalKeyForPath(jr, n)), "journal record found again by the new path");
        ok(BookRename.journalKeyForPath(jr, o) == null, "nothing left at the old path");

        System.out.println(fail == 0 ? "BookMetaTest: ok" : "BookMetaTest: " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
}
