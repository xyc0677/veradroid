package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * D1 文字类新格式：java com.veradroid.home.DocFormatsTest &lt;临时目录&gt; [perf]
 * 每种格式都自造最小样本：正常、中文（GBK / UTF-8）、缺字段、损坏 / 截断、超大段落；断言章节数、标题、正文片段、图片条目。
 * 带 perf：再造 10 MB 的 DOCX / UMD，量打开时间和内存。
 */
public class DocFormatsTest {
    static int fails = 0, checks = 0;
    static void check(boolean ok, String what) { checks++; if (!ok) { fails++; System.out.println("FAIL " + what); } else System.out.println("ok   " + what); }

    static File dir;
    static byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13, 'I', 'H', 'D', 'R', 0, 0, 0, 100, 0, 0, 0, 80, 8, 0, 0, 0, 0, 1, 2, 3 };
    static byte[] JPG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F', 0, 1, 2, 3, (byte) 0xFF, (byte) 0xD9 };

    static byte[] u8(String s) { return s.getBytes(Charset.forName("UTF-8")); }

    static File write(String name, byte[] b) throws Exception {
        File f = new File(dir, name);
        FileOutputStream o = new FileOutputStream(f);
        o.write(b);
        o.close();
        return f;
    }

    static byte[] zip(Map<String, byte[]> entries, Charset names) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        ZipOutputStream z = names == null ? new ZipOutputStream(bo) : new ZipOutputStream(bo, names);
        for (Map.Entry<String, byte[]> e : entries.entrySet()) {
            z.putNextEntry(new ZipEntry(e.getKey()));
            z.write(e.getValue());
            z.closeEntry();
        }
        z.close();
        return bo.toByteArray();
    }

    static byte[] cut(byte[] b, double frac) { byte[] c = new byte[(int) (b.length * frac)]; System.arraycopy(b, 0, c, 0, c.length); return c; }

    static String allText(Epub.Book b) { StringBuilder s = new StringBuilder(); for (Epub.Chapter c : b.chapters) s.append(c.text).append("\n§\n"); return s.toString(); }

    static int images(Epub.Book b) { int n = 0; for (Epub.Chapter c : b.chapters) n += c.imgs.size() + Epub.inlineAll(c.text).size(); return n; }

    static boolean imagesReadable(File f, Epub.Book b, byte[] want) {
        for (Epub.Chapter c : b.chapters) {
            List<Epub.Img> all = new ArrayList<Epub.Img>(c.imgs);
            all.addAll(Epub.inlineAll(c.text));
            for (Epub.Img g : all) {
                byte[] got = Epub.readBytes(f, g.src, 1 << 24);
                if (got == null || !java.util.Arrays.equals(got, want)) { System.out.println("     unreadable image " + g.src + " in " + f.getName()); return false; }
            }
        }
        return true;
    }

    static List<String> tocTitles(Epub.Book b) { List<String> l = new ArrayList<String>(); for (Epub.TocItem t : b.toc) l.add(t.title); return l; }

    static void show(String n, Epub.Book b) {
        if (System.getenv("DOCFMT_DUMP") != null) System.out.println("----- " + n + "\n" + allText(b).replace(Epub.IMG, '#').replace(Epub.INL, '@'));
        System.out.println("     " + n + ": " + b.chapters.size() + " chapters, toc " + b.toc.size() + " (" + b.tocSource + "), images " + images(b) + (b.truncated ? ", truncated" : ""));
        for (Epub.TocItem t : b.toc) System.out.println("       toc " + t);
    }

    /** 打开不能崩：要么读出来，要么抛一句人话（不是 NPE / 数组越界）。 */
    static Epub.Book safe(File f, String what) {
        try { Epub.Book b = Docs.load(f); check(true, what + ": opened (" + b.chapters.size() + " chapters" + (b.truncated ? ", truncated" : "") + ")"); return b; }
        catch (Exception e) { check(e.getMessage() != null && e.getMessage().length() > 0 && !(e instanceof RuntimeException), what + ": friendly error \"" + e.getMessage() + "\""); return null; }
        catch (Throwable t) { check(false, what + ": crashed " + t); t.printStackTrace(); return null; }
    }

    // ------------------------------------------------------------------ DOCX

    static String docxDoc(String body) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" "
            + "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" xmlns:wp=\"x\" xmlns:a=\"y\" xmlns:mc=\"z\" xmlns:v=\"v\"><w:body>" + body
            + "<w:sectPr><w:pgSz w:w=\"11906\"/></w:sectPr></w:body></w:document>";
    }
    static String wp(String style, String runs) { return "<w:p><w:pPr>" + (style != null ? "<w:pStyle w:val=\"" + style + "\"/>" : "") + "<w:tabs><w:tab w:val=\"left\"/></w:tabs></w:pPr>" + runs + "</w:p>"; }
    static String wr(String t) { return "<w:r><w:t xml:space=\"preserve\">" + t + "</w:t></w:r>"; }
    static String wrb(String t) { return "<w:r><w:rPr><w:b/></w:rPr><w:t>" + t + "</w:t></w:r>"; }
    static String wri(String t) { return "<w:r><w:rPr><w:i w:val=\"1\"/><w:b w:val=\"0\"/></w:rPr><w:t>" + t + "</w:t></w:r>"; }
    static String wimg(String rid, long cx, long cy) {
        return "<w:r><w:drawing><wp:inline><wp:extent cx=\"" + cx + "\" cy=\"" + cy + "\"/><a:graphic><a:graphicData><pic:pic><pic:blipFill><a:blip r:embed=\"" + rid + "\"/></pic:blipFill></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r>";
    }

    static final String DOCX_STYLES = "<?xml version=\"1.0\"?><w:styles xmlns:w=\"w\">"
        + "<w:style w:type=\"paragraph\" w:styleId=\"a\"><w:name w:val=\"Normal\"/></w:style>"
        + "<w:style w:type=\"paragraph\" w:styleId=\"a3\"><w:name w:val=\"Title\"/></w:style>"
        + "<w:style w:type=\"paragraph\" w:styleId=\"1\"><w:name w:val=\"heading 1\"/><w:pPr><w:outlineLvl w:val=\"0\"/></w:pPr></w:style>"
        + "<w:style w:type=\"paragraph\" w:styleId=\"2\"><w:name w:val=\"heading 2\"/></w:style>"
        + "<w:style w:type=\"paragraph\" w:styleId=\"MyHead\"><w:name w:val=\"我的标题\"/><w:basedOn w:val=\"1\"/></w:style>"
        + "</w:styles>";
    static final String DOCX_RELS = "<?xml version=\"1.0\"?><Relationships xmlns=\"r\">"
        + "<Relationship Id=\"rId5\" Type=\"image\" Target=\"media/image1.png\"/>"
        + "<Relationship Id=\"rId6\" Type=\"image\" Target=\"media/pic.emf\"/>"
        + "<Relationship Id=\"rId9\" Type=\"hyperlink\" Target=\"http://example.com/a.png\" TargetMode=\"External\"/></Relationships>";
    static final String CORE = "<?xml version=\"1.0\"?><cp:coreProperties xmlns:cp=\"c\" xmlns:dc=\"d\"><dc:title>测试文档</dc:title><dc:creator>张三</dc:creator></cp:coreProperties>";

    static void docx() throws Exception {
        String body = wp("a3", wr("测试文档"))
            + wp("1", wr("第一章 开始"))
            + wp(null, wr("这是第一章的") + wrb("粗体") + wri("斜体") + wr("正文。") + "<w:r><w:footnoteReference w:id=\"2\"/></w:r>")
            + wp(null, "<w:del><w:r><w:delText>删掉的字</w:delText></w:r></w:del>" + wr("修订后") + "<w:r><w:fldChar w:fldCharType=\"begin\"/></w:r><w:r><w:instrText>PAGE</w:instrText></w:r><w:r><w:fldChar w:fldCharType=\"separate\"/></w:r>" + wr("域结果"))
            + wp(null, wimg("rId5", 952500, 762000))
            + wp(null, wimg("rId6", 952500, 762000) + wr("EMF 图不要"))
            + "<w:tbl><w:tr><w:tc>" + wp(null, wr("甲")) + "</w:tc><w:tc>" + wp(null, wr("乙")) + "</w:tc></w:tr><w:tr><w:tc>" + wp(null, wr("丙")) + "</w:tc><w:tc>" + wp(null, wr("丁")) + "</w:tc></w:tr></w:tbl>"
            + wp(null, "<w:pPr><w:numPr><w:ilvl w:val=\"0\"/></w:numPr></w:pPr>" + wr("列表项"))
            + wp("MyHead", wr("第二章 继续"))
            + wp(null, wr("本章正文") + "<w:r><w:tab/></w:r>" + wr("跳格") + "<w:r><w:br/></w:r>" + wr("换行"))
            + "<mc:AlternateContent><mc:Choice>" + wp(null, wr("新版内容")) + "</mc:Choice><mc:Fallback>" + wp(null, wr("旧版重复")) + "</mc:Fallback></mc:AlternateContent>";
        String notes = "<?xml version=\"1.0\"?><w:footnotes xmlns:w=\"w\"><w:footnote w:type=\"separator\" w:id=\"-1\"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>"
            + "<w:footnote w:id=\"2\">" + wp(null, "<w:r><w:footnoteRef/></w:r>" + wr("这是脚注的内容")) + "</w:footnote></w:footnotes>";
        Map<String, byte[]> e = new LinkedHashMap<String, byte[]>();
        e.put("[Content_Types].xml", u8("<Types/>"));
        e.put("word/document.xml", u8(docxDoc(body)));
        e.put("word/styles.xml", u8(DOCX_STYLES));
        e.put("word/_rels/document.xml.rels", u8(DOCX_RELS));
        e.put("word/footnotes.xml", u8(notes));
        e.put("word/media/image1.png", PNG);
        e.put("word/media/pic.emf", new byte[] { 1, 2, 3 });
        e.put("docProps/core.xml", u8(CORE));
        File f = write("正常.docx", zip(e, null));
        Epub.Book b = Docs.load(f);
        show("docx", b);
        String t = allText(b);
        check(b.chapters.size() == 3, "docx: 3 chapters (两章 + 注释), got " + b.chapters.size());
        List<String> toc = tocTitles(b);
        check(toc.contains("第一章 开始") && toc.contains("第二章 继续") && toc.contains("注释"), "docx: toc has both headings (style + basedOn) and notes: " + toc);
        check(t.contains("这是第一章的粗体斜体正文。"), "docx: runs joined (bold / italic runs: no stray spaces)");
        check(!t.contains("删掉的字") && t.contains("修订后") && !t.contains("PAGE") && t.contains("域结果"), "docx: deleted text / field code skipped, field result kept");
        check(t.contains("甲 | 乙") && t.contains("丙 | 丁"), "docx: table rows as text");
        check(t.contains("· 列表项"), "docx: list item bullet");
        check(t.contains("新版内容") && !t.contains("旧版重复"), "docx: mc:Fallback skipped");
        check(t.contains("本章正文 跳格\n换行"), "docx: tab / br");
        check(t.contains("这是脚注的内容"), "docx: footnote body in notes chapter");
        check(images(b) == 1, "docx: 1 image (EMF dropped), got " + images(b));
        check(imagesReadable(f, b, PNG), "docx: image readable via Epub.readBytes");
        boolean noteLink = false;
        for (Epub.Chapter c : b.chapters) for (Epub.Link k : c.links) if (k.noteref && k.target.endsWith("#fn2") && !k.target.startsWith(c.entry)) noteLink = true;
        check(noteLink, "docx: footnote ref links to the notes chapter");
        BookMeta.Meta m = BookMeta.read(f);
        check("测试文档".equals(m.title) && "张三".equals(m.author), "docx meta: " + m.title + " / " + m.author);

        // 缺字段：没有 styles / rels / core，没有标题 → 一章，书名用文件名
        e = new LinkedHashMap<String, byte[]>();
        e.put("word/document.xml", u8(docxDoc(wp("1", wr("没有样式表的标题")) + wp(null, wr("只有正文")) + wp(null, wimg("rId5", 100, 100)))));
        f = write("缺字段.docx", zip(e, null));
        b = Docs.load(f);
        show("docx-missing", b);
        check(b.chapters.size() == 1 && allText(b).contains("只有正文") && images(b) == 0, "docx missing fields: one chapter, image without rels dropped");
        m = BookMeta.read(f);
        check(m.title.length() == 0, "docx missing core.xml: no meta title");
        // 中文“第X章”段落没有标题样式：按“第X章”切章、生成目录
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 4; i++) sb.append(wp(null, wr("第" + "一二三四".charAt(i - 1) + "章 无样式"))).append(wp(null, wr("正文" + i + "。")));
        e.put("word/document.xml", u8(docxDoc(sb.toString())));
        f = write("无样式中文.docx", zip(e, null));
        b = Docs.load(f);
        show("docx-pat", b);
        check(b.chapters.size() == 4 && b.toc.size() == 4 && b.toc.get(2).title.equals("第三章 无样式"), "docx: 第X章 paragraphs split + toc");

        // 损坏 / 截断
        byte[] good = zip(docxEntries(), null);
        safe(write("截断.docx", cut(good, 0.6)), "docx truncated 60%");
        safe(write("垃圾.docx", u8("this is not a zip")), "docx garbage");
        e = new LinkedHashMap<String, byte[]>();
        e.put("word/document.xml", u8(docxDoc(wp(null, wr("未闭合的段落")) + "<w:p><w:r><w:t>半截")));
        b = safe(write("半截xml.docx", zip(e, null)), "docx broken xml");
        check(b != null && allText(b).contains("未闭合的段落") && allText(b).contains("半截"), "docx broken xml: text before the break kept");
        e.put("word/document.xml", u8("<w:document><w:body></w:body></w:document>"));
        safe(write("空.docx", zip(e, null)), "docx empty body");

        // 超大段落：一段 200 万字
        StringBuilder big = new StringBuilder(2000000);
        while (big.length() < 2000000) big.append("很长的一段没有换行的文字");
        e.put("word/document.xml", u8(docxDoc(wp(null, wr(big.toString())) + wp(null, wr("结尾")))));
        f = write("超大段落.docx", zip(e, null));
        long t0 = System.currentTimeMillis();
        b = Docs.load(f);
        check(allText(b).length() > 2000000 && allText(b).contains("结尾"), "docx 2M-char paragraph: loaded in " + (System.currentTimeMillis() - t0) + " ms");
    }

    static Map<String, byte[]> docxEntries() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) sb.append(wp(i % 50 == 0 ? "1" : null, wr((i % 50 == 0 ? "第" + (i / 50 + 1) + "章" : "段落") + i + " 一些文字一些文字一些文字")));
        Map<String, byte[]> e = new LinkedHashMap<String, byte[]>();
        e.put("docProps/core.xml", u8(CORE));
        e.put("word/styles.xml", u8(DOCX_STYLES));
        e.put("word/document.xml", u8(docxDoc(sb.toString())));
        return e;
    }

    // ------------------------------------------------------------------ ODT

    static void odt() throws Exception {
        String content = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><office:document-content xmlns:office=\"o\" xmlns:text=\"t\" xmlns:style=\"s\" xmlns:fo=\"f\" xmlns:table=\"tb\" xmlns:draw=\"d\" xmlns:xlink=\"x\" xmlns:svg=\"sv\">"
            + "<office:automatic-styles><style:style style:name=\"T1\" style:family=\"text\"><style:text-properties fo:font-weight=\"bold\"/></style:style>"
            + "<style:style style:name=\"T2\" style:family=\"text\"><style:text-properties fo:font-style=\"italic\"/></style:style>"
            + "<style:style style:name=\"P9\" style:family=\"paragraph\" style:parent-style-name=\"Title\"/></office:automatic-styles>"
            + "<office:body><office:text><text:sequence-decls><text:sequence-decl text:name=\"Figure\"/></text:sequence-decls>"
            + "<text:p text:style-name=\"P9\">ODT 书名</text:p>"
            + "<text:h text:outline-level=\"1\">第一章 起</text:h>"
            + "<text:p>正文<text:span text:style-name=\"T1\">粗</text:span><text:span text:style-name=\"T2\">斜</text:span>结束<text:s text:c=\"2\"/>空格<text:tab/>跳格<text:line-break/>换行"
            + "<text:note text:id=\"ftn1\" text:note-class=\"footnote\"><text:note-citation>1</text:note-citation><text:note-body><text:p>ODT 的注释</text:p></text:note-body></text:note>。</text:p>"
            + "<text:p><draw:frame svg:width=\"5cm\" svg:height=\"4cm\"><draw:image xlink:href=\"Pictures/a.png\"/></draw:frame></text:p>"
            + "<text:list><text:list-item><text:p>项目一</text:p></text:list-item><text:list-item><text:p>项目二</text:p></text:list-item></text:list>"
            + "<table:table><table:table-row><table:table-cell><text:p>甲</text:p></table:table-cell><table:table-cell><text:p>乙</text:p></table:table-cell></table:table-row></table:table>"
            + "<office:annotation><text:p>批注不要</text:p></office:annotation>"
            + "<text:h text:outline-level=\"1\">第二章 承</text:h><text:p>这是第二章的正文</text:p>"
            + "</office:text></office:body></office:document-content>";
        String meta = "<?xml version=\"1.0\"?><office:document-meta xmlns:office=\"o\" xmlns:dc=\"d\" xmlns:meta=\"m\"><office:meta><dc:title>ODT 测试</dc:title><meta:initial-creator>李四</meta:initial-creator><dc:creator>王五</dc:creator></office:meta></office:document-meta>";
        Map<String, byte[]> e = new LinkedHashMap<String, byte[]>();
        e.put("mimetype", u8("application/vnd.oasis.opendocument.text"));
        e.put("content.xml", u8(content));
        e.put("meta.xml", u8(meta));
        e.put("Pictures/a.png", PNG);
        File f = write("正常.odt", zip(e, null));
        Epub.Book b = Docs.load(f);
        show("odt", b);
        String t = allText(b);
        check(b.chapters.size() == 3, "odt: 3 chapters (两章 + 注释), got " + b.chapters.size());
        check(tocTitles(b).contains("第一章 起") && tocTitles(b).contains("第二章 承"), "odt: toc " + tocTitles(b));
        check(t.contains("正文粗斜结束 空格 跳格\n换行"), "odt: spans / text:s / tab / line-break");
        check(t.contains("ODT 的注释") && t.contains("[1]"), "odt: note citation + body");
        check(t.contains("· 项目一") && t.contains("· 项目二"), "odt: list items");
        check(t.contains("甲 | 乙"), "odt: table row");
        check(!t.contains("批注不要"), "odt: annotation skipped");
        check(images(b) == 1 && imagesReadable(f, b, PNG), "odt: 1 image readable");
        BookMeta.Meta m = BookMeta.read(f);
        check("ODT 测试".equals(m.title) && "李四".equals(m.author), "odt meta: " + m.title + " / " + m.author);
        // 缺 meta、截断、坏
        e.remove("meta.xml");
        f = write("缺meta.odt", zip(e, null));
        check(BookMeta.read(f).title.length() == 0 && Docs.load(f).chapters.size() == 3, "odt without meta.xml");
        safe(write("截断.odt", cut(zip(e, null), 0.5)), "odt truncated");
        e.remove("content.xml");
        safe(write("无content.odt", zip(e, null)), "odt without content.xml");
    }

    // ------------------------------------------------------------------ FB2

    static String fb2(String enc, boolean notes) {
        return "<?xml version=\"1.0\" encoding=\"" + enc + "\"?>\n<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\" xmlns:l=\"http://www.w3.org/1999/xlink\">"
            + "<description><title-info><author><first-name>雪</first-name><last-name>曹</last-name></author><book-title>红楼梦（节选）</book-title>"
            + "<coverpage><image l:href=\"#cover.jpg\"/></coverpage></title-info></description>"
            + "<body><title><p>红楼梦</p></title>"
            + "<section id=\"s1\"><title><p>第一回</p><p>甄士隐梦幻识通灵</p></title><p>此开卷第一回也。<emphasis>作者</emphasis>自云<a l:href=\"#n1\" type=\"note\">[1]</a>。</p>"
            + "<empty-line/><image l:href=\"#pic.png\"/><p>有图<image l:href=\"#pic.png\"/>在中间</p>"
            + "<section><title><p>小节</p></title><p>小节正文</p></section></section>"
            + "<section><title><p>第二回</p></title><poem><stanza><v>诗句一</v><v>诗句二</v></stanza></poem><table><tr><td>格一</td><td>格二</td></tr></table></section>"
            + "</body>"
            + (notes ? "<body name=\"notes\"><title><p>注释</p></title><section id=\"n1\"><title><p>1</p></title><p>这是注释一。</p></section></body>" : "")
            + "<binary id=\"cover.jpg\" content-type=\"image/jpeg\">" + java.util.Base64.getMimeEncoder().encodeToString(JPG) + "</binary>"
            + "<binary id=\"pic.png\" content-type=\"image/png\">\n" + java.util.Base64.getMimeEncoder().encodeToString(PNG) + "\n</binary>"
            + "</FictionBook>";
    }

    static void fb2() throws Exception {
        for (String enc : new String[] { "UTF-8", "GBK" }) {
            File f = write("红楼-" + enc + ".fb2", fb2(enc, true).getBytes(Charset.forName(enc)));
            Epub.Book b = Docs.load(f);
            show("fb2-" + enc, b);
            String t = allText(b);
            check(b.chapters.size() == 4 && b.chapters.get(0).text.trim().equals(String.valueOf(Epub.IMG)), "fb2 " + enc + ": 4 chapters (封面页 + 两回 + 注释), got " + b.chapters.size());
            check(tocTitles(b).contains("第一回 甄士隐梦幻识通灵") && tocTitles(b).contains("第二回") && tocTitles(b).contains("注释"), "fb2 " + enc + ": toc " + tocTitles(b));
            check(t.replace(" ", "").contains("此开卷第一回也。作者自云[1]。") && t.contains("小节正文") && t.contains("诗句一") && t.contains("格一 | 格二"), "fb2 " + enc + ": text");
            check(t.contains("这是注释一。"), "fb2 " + enc + ": notes body");
            check(images(b) == 3, "fb2 " + enc + ": cover + block + inline image = 3, got " + images(b));
            boolean ok = true;
            for (Epub.Chapter c : b.chapters) for (Epub.Img g : c.imgs) { byte[] d = Epub.readBytes(f, g.src, 1 << 20); ok &= d != null && (java.util.Arrays.equals(d, PNG) || java.util.Arrays.equals(d, JPG)); }
            check(ok, "fb2 " + enc + ": images decoded from <binary>");
            boolean link = false;
            for (Epub.Chapter c : b.chapters) for (Epub.Link k : c.links) if (k.noteref && k.target.endsWith("#n1")) { link = true; Epub.Chapter tgt = null; for (Epub.Chapter x : b.chapters) if (k.target.startsWith(x.entry + "#")) tgt = x; check(tgt != null && tgt.ids.containsKey("n1"), "fb2 " + enc + ": note link resolves to notes chapter"); }
            check(link, "fb2 " + enc + ": note link");
            BookMeta.Meta m = BookMeta.read(f);
            check("红楼梦（节选）".equals(m.title) && "曹雪".equals(m.author), "fb2 " + enc + " meta: " + m.title + " / " + m.author);
            byte[] cov = Docs.cover(f, 1 << 20);
            check(cov != null && java.util.Arrays.equals(cov, JPG), "fb2 " + enc + ": cover bytes");
        }
        // 缺字段：没有 description、没有 title
        File f = write("无描述.fb2", u8("<FictionBook><body><section><p>只有一段</p></section></body></FictionBook>"));
        Epub.Book b = Docs.load(f);
        check(b.chapters.size() == 1 && allText(b).contains("只有一段") && BookMeta.read(f).title.length() == 0, "fb2 without description");
        // 截断 / 坏 XML（未声明的实体、没闭合）
        safe(write("截断.fb2", cut(u8(fb2("UTF-8", true)), 0.5)), "fb2 truncated");
        b = safe(write("坏实体.fb2", u8("<FictionBook><body><section><p>前&nbsp;后&bogus;尾</p><p>未闭合")), "fb2 bad entity / unclosed");
        check(b != null && allText(b).contains("前 后&bogus;尾") && allText(b).contains("未闭合"), "fb2 lenient text");
        // FB2.ZIP
        Map<String, byte[]> e = new LinkedHashMap<String, byte[]>();
        e.put("红楼.fb2", u8(fb2("UTF-8", true)));
        f = write("红楼.fb2.zip", zip(e, null));
        b = Docs.load(f);
        show("fb2.zip", b);
        check(b.chapters.size() == 4 && images(b) == 3 && imagesReadable2(f, b), "fb2.zip: same book, images readable through the zip");
        check("红楼梦（节选）".equals(BookMeta.read(f).title), "fb2.zip meta: " + BookMeta.read(f).title);
    }

    static boolean imagesReadable2(File f, Epub.Book b) {
        for (Epub.Chapter c : b.chapters) {
            List<Epub.Img> all = new ArrayList<Epub.Img>(c.imgs);
            all.addAll(Epub.inlineAll(c.text));
            for (Epub.Img g : all) { byte[] d = Epub.readBytes(f, g.src, 1 << 20); if (d == null || !(java.util.Arrays.equals(d, PNG) || java.util.Arrays.equals(d, JPG))) { System.out.println("     unreadable " + g.src); return false; } }
        }
        return true;
    }

    // ------------------------------------------------------------------ ZIP

    static void zips() throws Exception {
        // 单本 TXT（GBK，文件名 GBK）
        String txt = "前言\n这是前言。\n\n第一章 风起\n风起了。\n\n第二章 云涌\n云涌了。\n\n第三章 雨落\n雨落了。\n";
        Map<String, byte[]> e = new LinkedHashMap<String, byte[]>();
        e.put("小说/三体.txt", txt.getBytes("GBK"));
        e.put("__MACOSX/小说/._三体.txt", new byte[] { 0, 1 });
        File f = write("三体.zip", zip(e, Charset.forName("GBK")));
        Epub.Book b = Docs.load(f);
        show("zip-txt", b);
        check(b.chapters.size() == 4 && b.toc.size() == 3 && b.toc.get(0).title.equals("第一章 风起"), "zip txt (GBK names + GBK text): 4 chapters, toc 3");
        check(allText(b).contains("云涌了。") && allText(b).contains("这是前言。"), "zip txt: text decoded");
        // 单本 UTF-8 TXT、没有章节
        e = new LinkedHashMap<String, byte[]>();
        e.put("short.txt", u8("就一段话，没有章节。"));
        b = Docs.load(write("short.zip", zip(e, null)));
        check(b.chapters.size() == 1 && allText(b).contains("没有章节"), "zip txt without chapters");
        // 多本：书单 + 每本
        e = new LinkedHashMap<String, byte[]>();
        e.put("a/第一本.txt", u8("第一章 甲\n一。\n第二章 乙\n二。\n第三章 丙\n三。\n"));
        e.put("b/第二本.fb2", u8(fb2("UTF-8", false)));
        e.put("c/坏的.docx", u8("not a zip"));
        e.put("readme.pdf", u8("%PDF"));
        f = write("合集.zip", zip(e, null));
        b = Docs.load(f);
        show("zip-many", b);
        String t = allText(b);
        check(b.chapters.get(0).text.contains("压缩包里有 3 本书") && t.contains("第一本") && t.contains("第二本") && t.contains("坏的（打不开"), "zip many: index page lists 3 books (PDF ignored), bad one marked");
        check(b.toc.size() >= 1 + 1 + 3 + 1 + 2 && b.toc.get(1).title.equals("第一本") && b.toc.get(1).depth == 0 && b.toc.get(2).depth == 1, "zip many: toc nests each book: " + tocTitles(b));
        int linkOk = 0;
        for (Epub.Link k : b.chapters.get(0).links) for (Epub.Chapter c : b.chapters) if (k.target.equals(c.entry)) linkOk++;
        check(linkOk == 2, "zip many: index links point at first chapter of each book (" + linkOk + ")");
        check(images(b) == 3 && imagesReadable2(f, b), "zip many: images of inner fb2 readable (zipbook: prefix)");
        // 空 / 坏 / 截断
        e = new LinkedHashMap<String, byte[]>();
        e.put("a.pdf", u8("%PDF"));
        safe(write("无书.zip", zip(e, null)), "zip without books");
        safe(write("坏.zip", u8("PK garbage")), "zip garbage");
        e = new LinkedHashMap<String, byte[]>();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3000; i++) sb.append("第").append(i + 1).append("章 标题\n正文正文正文正文").append(i).append("\n");
        e.put("big.txt", u8(sb.toString()));
        safe(write("截断.zip", cut(zip(e, null), 0.5)), "zip truncated");
    }

    // ------------------------------------------------------------------ UMD

    static void seg(ByteArrayOutputStream o, int type, byte[] d) { o.write('#'); o.write(type & 0xff); o.write(type >> 8 & 0xff); o.write(0); o.write(5 + d.length); o.write(d, 0, d.length); }
    static void add(ByteArrayOutputStream o, long check, byte[] d) { o.write('$'); le(o, check); le(o, 9 + d.length); o.write(d, 0, d.length); }
    static void le(ByteArrayOutputStream o, long v) { o.write((int) (v & 0xff)); o.write((int) (v >> 8 & 0xff)); o.write((int) (v >> 16 & 0xff)); o.write((int) (v >> 24 & 0xff)); }
    static byte[] le(long v) { ByteArrayOutputStream o = new ByteArrayOutputStream(); le(o, v); return o.toByteArray(); }
    static byte[] u16(String s) { return s.getBytes(Charset.forName("UTF-16LE")); }

    /** 按 UMD 规格写一本文本 UMD（正文按 32 KB 一块 zlib 压缩）。 */
    static byte[] umd(String title, String author, String[] titles, String[] bodies, boolean cover, int type) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(0x89); o.write(0x9B); o.write(0x9A); o.write(0xDE);
        seg(o, 1, new byte[] { (byte) type, 0x12, 0x34 });
        if (title != null) seg(o, 2, u16(title));
        if (author != null) seg(o, 3, u16(author));
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        List<Long> offs = new ArrayList<Long>();
        for (String bd : bodies) { offs.add((long) text.size()); byte[] x = u16(bd.replace("\n", " ")); text.write(x, 0, x.length); }
        byte[] all = text.toByteArray();
        seg(o, 0x0B, le(all.length));
        ByteArrayOutputStream ob = new ByteArrayOutputStream();
        for (long v : offs) le(ob, v);
        seg(o, 0x83, le(0x1001)); add(o, 0x1001, ob.toByteArray());
        ByteArrayOutputStream tb = new ByteArrayOutputStream();
        for (String t : titles) { byte[] x = u16(t); tb.write(x.length); tb.write(x, 0, x.length); }
        seg(o, 0x84, le(0x1002)); add(o, 0x1002, tb.toByteArray());
        List<Long> checks = new ArrayList<Long>();
        Random r = new Random(7);
        for (int at = 0; at < all.length; at += 32768) {
            int n = Math.min(32768, all.length - at);
            Deflater d = new Deflater();
            d.setInput(all, at, n); d.finish();
            ByteArrayOutputStream zb = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            while (!d.finished()) { int k = d.deflate(buf); zb.write(buf, 0, k); }
            d.end();
            long chk = 0x20000000L + r.nextInt(1 << 20);
            checks.add(chk);
            add(o, chk, zb.toByteArray());
            if (at == 0) { seg(o, 0xF1, new byte[16]); seg(o, 0x0A, le(0x5555)); }
        }
        ByteArrayOutputStream cb = new ByteArrayOutputStream();
        for (long c : checks) le(cb, c);
        seg(o, 0x81, le(0x1003)); add(o, 0x1003, cb.toByteArray());
        if (cover) { byte[] cd = new byte[] { 1, 4, 16, 0, 0 }; seg(o, 0x82, cd); add(o, 0x1004, JPG); }
        seg(o, 0x87, new byte[] { 0x10, (byte) 0xd0, 5, 16, 0, 0 }); add(o, 0x1005, new byte[] { 0, 0, 0, 0 });
        seg(o, 0x0C, le(o.size() + 9));
        return o.toByteArray();
    }

    static void umd() throws Exception {
        String[] titles = { "第一章 初见", "第二章 再会", "第三章 别离" };
        String[] bodies = { "第一章 初见\n那年春天。\n他们相遇。", "雨下了一夜。\n第二天放晴。", "最后一章。\n完。" };
        File f = write("测试.umd", umd("测试 UMD", "无名氏", titles, bodies, true, 1));
        Epub.Book b = Docs.load(f);
        show("umd", b);
        String t = allText(b);
        check(b.chapters.size() == 3 && b.toc.size() == 3 && b.toc.get(1).title.equals("第二章 再会"), "umd: 3 chapters + toc");
        check(t.contains("那年春天。\n他们相遇。") && t.contains("第二章 再会\n雨下了一夜。") && !t.contains("第一章 初见\n第一章 初见"), "umd: text (U+2029 → newline, title not doubled)");
        BookMeta.Meta m = BookMeta.read(f);
        check("测试 UMD".equals(m.title) && "无名氏".equals(m.author), "umd meta: " + m.title + " / " + m.author);
        check(java.util.Arrays.equals(Docs.cover(f, 1 << 20), JPG), "umd cover");
        // 多块（> 32 KB 正文）
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 6000; i++) big.append("第").append(i).append("句话。");
        f = write("多块.umd", umd("多块", null, new String[] { "一", "二" }, new String[] { big.toString(), "第二章的字" }, false, 1));
        b = Docs.load(f);
        check(b.chapters.size() == 2 && b.chapters.get(0).text.contains("第5999句话。") && allText(b).contains("第二章的字") && BookMeta.read(f).author.length() == 0, "umd multi-block (" + big.length() * 2 / 32768 + "+ blocks), no author");
        // 漫画型、截断、坏头
        safe(write("漫画.umd", umd("漫画", null, new String[] { "一" }, new String[] { "x" }, false, 2)), "umd comic");
        Epub.Book tb = safe(write("截断.umd", cut(umd("截断", null, new String[] { "一", "二" }, new String[] { big.toString(), "尾巴" }, false, 1), 0.6)), "umd truncated");
        safe(write("坏头.umd", u8("not umd at all")), "umd bad magic");
        safe(write("空.umd", new byte[] { (byte) 0x89, (byte) 0x9B, (byte) 0x9A, (byte) 0xDE }), "umd header only");
    }

    // ------------------------------------------------------------------ RTF

    static void rtf() throws Exception {
        String r = "{\\rtf1\\ansi\\ansicpg936\\deff0{\\fonttbl{\\f0\\fnil\\fcharset134 \\'cb\\'ce\\'cc\\'e5;}{\\f1\\fswiss Arial;}}"
            + "{\\colortbl;\\red0\\green0\\blue0;}{\\stylesheet{\\s0 Normal;}{\\s1\\outlinelevel0 heading 1;}}"
            + "{\\info{\\title \\'b2\\'e2\\'ca\\'d4RTF}{\\author \\u24352?\\u19977?}{\\creatim\\yr2020}}"
            + "{\\*\\generator Msftedit;}\\pard\\s1 \\'b5\\'da\\'d2\\'bb\\'d5\\'c2 \\'bf\\'aa\\'ca\\'bc\\par"
            + "\\pard \\f0 \\'d5\\'fd\\'ce\\'c4{\\b \\'b4\\'d6\\'cc\\'e5}{\\i \\'d0\\'b1}\\uc1\\u20013?\\u25991?\\par"
            + "{\\pict\\pngblip 89504e47}\\pard \\f1 English \\ldblquote quoted\\rdblquote\\tab tab\\line line\\par"
            + "\\pard\\intbl A\\cell B\\cell\\row"
            + "\\pard\\s1 \\'b5\\'da\\'b6\\'fe\\'d5\\'c2\\par \\pard {\\field{\\*\\fldinst HYPERLINK \"x\"}{\\fldrslt \\'c1\\'b4\\'bd\\'d3}}\\par}";
        File f = write("测试.rtf", r.getBytes("ISO-8859-1"));
        Epub.Book b = Docs.load(f);
        show("rtf", b);
        String t = allText(b);
        check(b.chapters.size() == 2 && tocTitles(b).contains("第一章 开始") && tocTitles(b).contains("第二章"), "rtf: 2 chapters by outline level: " + tocTitles(b));
        check(t.contains("正文粗体斜中文"), "rtf: GBK \\'xx + \\uN text");
        check(t.contains("English “quoted” tab\nline") && t.contains("A | B") && t.contains("链接") && !t.contains("HYPERLINK") && !t.contains("89504e47") && !t.contains("Msftedit"), "rtf: quotes / tab / line / table / field result; pict + generator skipped");
        BookMeta.Meta m = BookMeta.read(f);
        check("测试RTF".equals(m.title) && "张三".equals(m.author), "rtf meta: " + m.title + " / " + m.author);
        // Big5 字体（fcharset136）、没有 info、截断
        String big5 = "{\\rtf1\\ansi{\\fonttbl{\\f0\\fcharset136 MingLiU;}}\\f0 " + hex("繁體中文", "Big5") + "\\par}";
        b = Docs.load(write("big5.rtf", big5.getBytes("ISO-8859-1")));
        check(allText(b).contains("繁體中文") && BookMeta.read(new File(dir, "big5.rtf")).title.length() == 0, "rtf Big5 font charset, no info");
        safe(write("截断.rtf", cut(r.getBytes("ISO-8859-1"), 0.5)), "rtf truncated");
        safe(write("不是.rtf", u8("hello")), "rtf not rtf");
    }

    static String hex(String s, String cs) throws Exception {
        StringBuilder b = new StringBuilder();
        for (byte x : s.getBytes(cs)) b.append(String.format("\\'%02x", x & 0xff));
        return b.toString();
    }

    // ------------------------------------------------------------------ MHT

    static void mht() throws Exception {
        String html = "<html><head><meta charset=\"gb2312\"><title>网页标题</title><style>p{}</style></head><body><h1>第一节</h1><p>正文一<b>粗</b></p>"
            + "<p><img src=\"images/a.png\"></p><p>行内<img src=\"cid:pic2@x\" width=\"200\" height=\"100\">图</p><h1>第二节</h1><p>正文二</p>"
            + "<p><img src=\"http://other.example/none.png\"></p></body></html>";
        String b64 = java.util.Base64.getMimeEncoder().encodeToString(PNG);
        String qp = qpEncode(html.getBytes("GBK"));
        String m = "From: <Saved by Blink>\r\nSubject: =?utf-8?B?" + java.util.Base64.getEncoder().encodeToString(u8("存档的网页")) + "?=\r\nMIME-Version: 1.0\r\n"
            + "Content-Type: multipart/related;\r\n\ttype=\"text/html\";\r\n\tboundary=\"----MultipartBoundary--abc\"\r\n\r\n"
            + "------MultipartBoundary--abc\r\nContent-Type: text/html; charset=\"gb2312\"\r\nContent-Transfer-Encoding: quoted-printable\r\nContent-Location: http://site.example/dir/page.html\r\n\r\n"
            + qp + "\r\n"
            + "------MultipartBoundary--abc\r\nContent-Type: image/png\r\nContent-Transfer-Encoding: base64\r\nContent-Location: http://site.example/dir/images/a.png\r\n\r\n" + b64 + "\r\n"
            + "------MultipartBoundary--abc\r\nContent-Type: image/png\r\nContent-Transfer-Encoding: base64\r\nContent-ID: <pic2@x>\r\n\r\n" + b64 + "\r\n"
            + "------MultipartBoundary--abc--\r\n";
        File f = write("存档.mht", m.getBytes("ISO-8859-1"));
        Epub.Book b = Docs.load(f);
        show("mht", b);
        String t = allText(b);
        check(b.chapters.size() == 2 && tocTitles(b).contains("第一节") && tocTitles(b).contains("第二节"), "mht: 2 chapters by h1: " + tocTitles(b));
        check(t.contains("正文一 粗") && t.contains("正文二") && !t.contains("p{}"), "mht: GB2312 quoted-printable decoded");
        check(images(b) == 2 && imagesReadable(f, b, PNG), "mht: 2 images (Content-Location + cid), external dropped");
        BookMeta.Meta mm = BookMeta.read(f);
        check("网页标题".equals(mm.title) || "存档的网页".equals(mm.title), "mht meta title: " + mm.title);
        // 不是 multipart 的、截断的
        safe(write("单段.mht", u8("Content-Type: text/html; charset=utf-8\r\n\r\n<html><body><p>只有网页</p></body></html>")), "mht single part");
        safe(write("截断.mht", cut(m.getBytes("ISO-8859-1"), 0.3)), "mht truncated");
        safe(write("空.mht", new byte[0]), "mht empty");
    }

    static String qpEncode(byte[] b) {
        StringBuilder s = new StringBuilder();
        int col = 0;
        for (byte x : b) {
            int c = x & 0xff;
            String e = c >= 33 && c <= 126 && c != '=' ? String.valueOf((char) c) : String.format("=%02X", c);
            if (col + e.length() > 72) { s.append("=\r\n"); col = 0; }
            s.append(e); col += e.length();
        }
        return s.toString();
    }

    // ------------------------------------------------------------------ HTML / Markdown

    static void htmlMd() throws Exception {
        File sub = new File(dir, "web"); sub.mkdirs();
        new File(sub, "img").mkdirs();
        FileOutputStream o = new FileOutputStream(new File(sub, "img/p.png")); o.write(PNG); o.close();
        String html = "<html><head><title>本地网页</title><meta charset=\"gbk\"></head><body><h2>甲章</h2><p>甲章正文<i>斜</i></p><p><img src=\"img/p.png\"></p>"
            + "<h2>乙章</h2><p>乙章正文</p><p><img src=\"../../etc/passwd\"></p></body></html>";
        o = new FileOutputStream(new File(sub, "page.html")); o.write(html.getBytes("GBK")); o.close();
        File f = new File(sub, "page.html");
        Epub.Book b = Docs.load(f);
        show("html", b);
        check(b.chapters.size() == 2 && tocTitles(b).contains("甲章") && allText(b).contains("甲章正文 斜"), "html (GBK): 2 chapters by h2, text");
        int good = 0;
        for (Epub.Chapter c : b.chapters) for (Epub.Img g : c.imgs) if (Epub.readBytes(f, g.src, 1 << 20) != null) good++;
        check(good == 1, "html: image next to the file readable, ../ path outside refused (" + good + ")");
        String md = "---\ntitle: x\n---\n# 文档标题\n\n## 第一部分\n\n这是**粗体**和*斜体*，还有`代码`和[链接](http://x)。\n中文软换行\n接着写。\n\n![插图](img/p.png)\n\n- 列表一\n- 列表二\n\n| 列A | 列B |\n|---|---|\n| 1 | 2 |\n\n```\ncode line1\ncode line2\n```\n\n## 第二部分\n\n> 引用\n\n这是第二部分的正文。\n";
        o = new FileOutputStream(new File(sub, "note.md")); o.write(u8(md)); o.close();
        f = new File(sub, "note.md");
        b = Docs.load(f);
        show("md", b);
        String t = allText(b);
        check(b.chapters.size() == 2 && tocTitles(b).contains("第一部分") && tocTitles(b).contains("第二部分"), "md: 2 chapters: " + tocTitles(b));
        check(t.contains("这是粗体和斜体，还有代码和链接。 中文软换行接着写。") || t.contains("这是粗体和斜体，还有代码和链接。中文软换行接着写。"), "md: inline marks removed, CJK soft wrap joined");
        check(t.contains("· 列表一") && t.contains("列A | 列B") && t.contains("1 | 2") && t.contains("code line1\ncode line2") && t.contains("引用") && !t.contains("title: x"), "md: lists / table / code / quote / front matter");
        check(images(b) == 1 && imagesReadable(f, b, PNG), "md: image readable");
        // 超大段落 HTML（一段 300 万字，没有标题）→ 按 </p> 切块也不丢字
        StringBuilder big = new StringBuilder("<html><body>");
        for (int i = 0; i < 30; i++) { big.append("<p>"); for (int k = 0; k < 10000; k++) big.append("十个字十个字十个字十"); big.append("</p>"); }
        big.append("<p>最后一段</p></body></html>");
        f = write("大网页.html", u8(big.toString()));
        long t0 = System.currentTimeMillis();
        b = Docs.load(f);
        long n = 0; for (Epub.Chapter c : b.chapters) n += c.text.length();
        check(n >= 3000000 && allText(b).contains("最后一段") && b.chapters.size() >= 5, "html 3M chars: " + b.chapters.size() + " chunks, " + n + " chars, " + (System.currentTimeMillis() - t0) + " ms");
        // 截断的 HTML、空文件
        safe(write("半截.html", u8("<html><body><h1>标题</h1><p>正文没有结")), "html truncated");
        safe(write("空.md", new byte[0]), "md empty");
    }

    // ------------------------------------------------------------------ 性能

    static String randomCjk(Random r, int n) {
        StringBuilder s = new StringBuilder(n);
        for (int i = 0; i < n; i++) s.append((char) (0x4E00 + r.nextInt(3500)));
        return s.toString();
    }

    static long peak;
    static volatile boolean sampling;

    static long used() { Runtime rt = Runtime.getRuntime(); return rt.totalMemory() - rt.freeMemory(); }

    static void measure(String what, File f) throws Exception {
        for (int i = 0; i < 3; i++) { System.gc(); Thread.sleep(50); }
        long base = used();
        peak = base;
        sampling = true;
        Thread s = new Thread(new Runnable() { public void run() { while (sampling) { long u = used(); if (u > peak) peak = u; try { Thread.sleep(2); } catch (InterruptedException e) { return; } } } });
        s.start();
        long t0 = System.nanoTime();
        Epub.Book b = Docs.load(f);
        long ms = (System.nanoTime() - t0) / 1000000;
        sampling = false;
        s.join();
        long chars = 0; for (Epub.Chapter c : b.chapters) chars += c.text.length();
        for (int i = 0; i < 3; i++) { System.gc(); Thread.sleep(50); }
        long retained = used() - base;
        System.out.println(String.format("PERF %s: %.1f MB file, %d chapters, toc %d, %.1f M chars, open %d ms, peak heap +%d MB, retained %d MB%s",
            what, f.length() / 1048576.0, b.chapters.size(), b.toc.size(), chars / 1e6, ms, (peak - base) >> 20, retained >> 20, b.truncated ? " (truncated)" : ""));
        check(b.chapters.size() > 10 && chars > 1000000, "perf " + what + ": loaded");
        b = null;
    }

    static void perf() throws Exception {
        Random r = new Random(1);
        // 10 MB DOCX：500 章，每章若干段随机汉字（随机字压不小，文件约 10 MB）
        File f = new File(dir, "perf10m.docx");
        ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f));
        z.putNextEntry(new ZipEntry("word/styles.xml")); z.write(u8(DOCX_STYLES)); z.closeEntry();
        z.putNextEntry(new ZipEntry("word/document.xml"));
        z.write(u8("<?xml version=\"1.0\"?><w:document xmlns:w=\"w\"><w:body>"));
        int ch = 0;
        while (f.length() < 1 || ch < 100000) {
            z.write(u8(wp("1", wr("第" + (ch + 1) + "章 随机标题"))));
            for (int p = 0; p < 20; p++) z.write(u8(wp(null, wr(randomCjk(r, 350)) + wrb(randomCjk(r, 20)))));
            ch++;
            if (ch % 50 == 0) { z.flush(); if (f.length() >= 10L * 1024 * 1024) break; }
        }
        z.write(u8("</w:body></w:document>"));
        z.closeEntry();
        z.close();
        measure("DOCX", f);
        // 10 MB UMD：正文 zlib 后约 10 MB
        List<String> ts = new ArrayList<String>(), bs = new ArrayList<String>();
        long bytes = 0;
        int i = 0;
        while (bytes < 10L * 1024 * 1024) {
            ts.add("第" + (i + 1) + "章");
            String body = randomCjk(r, 6000);
            bs.add(body);
            bytes += body.length() * 3 / 2;   // 随机汉字 zlib 后约 1.5 字节一个
            i++;
        }
        f = write("perf10m.umd", umd("性能测试", "机器", ts.toArray(new String[0]), bs.toArray(new String[0]), false, 1));
        ts = null; bs = null;
        measure("UMD", f);
    }

    /** 一张 300x200 的灰底图（中间画个框和字），只在 samples 模式用 */
    static byte[] picture(String fmt, int rgb) throws Exception {
        java.awt.image.BufferedImage im = new java.awt.image.BufferedImage(300, 200, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = im.createGraphics();
        g.setColor(new java.awt.Color(0xeeeeee)); g.fillRect(0, 0, 300, 200);
        g.setColor(new java.awt.Color(rgb)); g.setStroke(new java.awt.BasicStroke(8)); g.drawRect(20, 20, 260, 160); g.drawLine(20, 20, 280, 180); g.drawLine(280, 20, 20, 180);
        g.dispose();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(im, fmt, o);
        return o.toByteArray();
    }

    public static void main(String[] a) throws Exception {
        dir = new File(a.length > 0 ? a[0] : System.getProperty("java.io.tmpdir"), "docfmt");
        dir.mkdirs();
        System.setProperty("java.io.tmpdir", dir.getAbsolutePath());
        if (a.length > 2 && a[1].equals("open")) { measure(a[2], new File(dir, a[2])); System.exit(fails == 0 ? 0 : 1); }   // 只量打开（样本由 perf 先造好）：配合 -Xmx 找最小堆
        if (a.length > 1 && a[1].equals("perf")) { perf(); System.out.println(fails == 0 ? "PASS perf" : "FAILED"); System.exit(fails == 0 ? 0 : 1); }
        if (a.length > 1 && a[1].equals("samples")) {   // 上机截图用：插图换成真的能解码的图片
            PNG = picture("png", 0x333333);
            JPG = picture("jpg", 0x777777);
        }
        docx();
        odt();
        fb2();
        zips();
        umd();
        rtf();
        mht();
        htmlMd();
        check(Docs.isRich("a.DOCX") && Docs.isRich("b.fb2.zip") && Docs.isRich("c.umd") && !Docs.isRich("d.txt") && !Docs.isRich("e.epub") && !Docs.isRich("f.pdf"), "isRich");
        System.out.println(fails == 0 ? "PASS " + checks + " checks" : "FAILED " + fails + " of " + checks);
        System.exit(fails == 0 ? 0 : 1);
    }
}
