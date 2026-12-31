package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 书里写的书名和作者（R24 书名智能识别）。推过来的书常叫 123abc.epub、“下载 (3).mobi”，书库按这里读出来的显示。
 *   EPUB：META-INF/container.xml → OPF 的 dc:title / dc:creator
 *   MOBI / AZW3 / AZW / PRC：PalmDB 头的名字、MOBI 头的 full name、EXTH 100（作者）/ 503（更新的书名）
 *   PDF：trailer 里 /Info 指向的字典的 /Title、/Author（只在明显像个书名时用：很多 PDF 写的是“Microsoft Word - xxx.doc”）
 *   D1：DOCX（docProps/core.xml）、ODT（meta.xml）、FB2 / FB2.ZIP（title-info）、UMD（文件头功能块）、RTF（\\info）、MHT（Subject）。
 *   TXT 等其它格式：不读。
 * 只读文件头部（PDF 读头尾各一小段），不会把大文件整个读进来；读不出、乱码、和文件名一样都按“没有”处理（返回空串）。
 * 纯 Java（不 import android.*）：tests-jvm/BookMetaTest 在电脑上用自造的小样本测。所有方法都不抛异常。
 */
final class BookMeta {
    private BookMeta() { }

    static final class Meta {
        String title = "", author = "";
        /** R39：系列名和卷号（原样的文字，卷号由 Series.num 解析）；没有是空串。 */
        String series = "", seriesIndex = "";
        Meta() { }
        Meta(String t, String a) { title = t == null ? "" : t; author = a == null ? "" : a; }
    }

    /** 读一次最多这么多：OPF、MOBI 第 0 条记录、PDF 头 / 尾各一段。 */
    static final int MAX_OPF = 512 * 1024, MAX_REC0 = 256 * 1024, PDF_WINDOW = 128 * 1024;

    /** 会读元数据的格式。 */
    static boolean supported(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        return n.endsWith(".epub") || n.endsWith(".pdf") || isMobi(n)
            || n.endsWith(".docx") || n.endsWith(".docm") || n.endsWith(".odt") || n.endsWith(".fb2") || n.endsWith(".fb2.zip")
            || n.endsWith(".umd") || n.endsWith(".rtf") || n.endsWith(".mht") || n.endsWith(".mhtml")   // D1
            || n.endsWith(".html") || n.endsWith(".htm");   // R66 / #472
    }

    static boolean isMobi(String lowerName) {
        return lowerName.endsWith(".mobi") || lowerName.endsWith(".azw3") || lowerName.endsWith(".azw") || lowerName.endsWith(".prc");
    }

    /** 原样（已清理空白 / 实体）的书名、作者；不支持的格式、读不出来都是两个空串。不判断能不能用（见 title()）。 */
    static Meta read(File f) {
        try {
            String n = f.getName().toLowerCase(Locale.US);
            if (n.endsWith(".epub")) return epub(f);
            if (isMobi(n)) return mobi(f);
            if (n.endsWith(".pdf")) return pdf(f);
            if (n.endsWith(".docx") || n.endsWith(".docm")) return zipXml(f, "docProps/core.xml", false);
            if (n.endsWith(".odt")) return zipXml(f, "meta.xml", true);
            if (n.endsWith(".fb2")) return fb2(head(f, HEAD));
            if (n.endsWith(".fb2.zip")) return fb2zip(f);
            if (n.endsWith(".umd")) return umd(head(f, HEAD));
            if (n.endsWith(".rtf")) return rtf(head(f, HEAD));
            if (n.endsWith(".mht") || n.endsWith(".mhtml")) return mht(head(f, HEAD));
            if (n.endsWith(".html") || n.endsWith(".htm")) return html(head(f, HEAD));
        } catch (Throwable ignored) { }
        return new Meta();
    }

    /** 能拿来显示的书名：不能用（空、乱码、和文件名一样、PDF 的明显不是书名）返回空串。 */
    static String title(Meta m, String fileName) {
        if (m == null) return "";
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.US);
        return usable(m.title, base(fileName), lower.endsWith(".pdf")) ? m.title : "";
    }

    /** 能拿来显示的作者（PDF 的作者常是“Administrator”“user”之类的电脑用户名，按 strict 过滤）。 */
    static String author(Meta m, String fileName) {
        if (m == null) return "";
        boolean pdf = fileName != null && fileName.toLowerCase(Locale.US).endsWith(".pdf");
        String a = m.author;
        if (!usable(a, "", pdf)) return "";
        if (pdf && a.matches("(?i)(administrator|admin|user|owner|unknown|author|[a-z]{1,2}|pc|lenovo|microsoft.*|作者|未知|佚名)")) return "";
        return a;
    }

    // ------------------------------------------------------------------ 判断

    /**
     * 这串字能不能当书名显示。strict（PDF）：再挡掉软件自动写的“Microsoft Word - a.doc”、路径、纯数字之类。
     * fileBase：文件名去掉扩展名；和它一样（忽略大小写、空格、下划线、横线）时算“没有”，照文件名显示就行。
     */
    static boolean usable(String s, String fileBase, boolean strict) {
        if (s == null) return false;
        String t = s.trim();
        if (t.length() == 0 || t.length() > 300) return false;
        if (garbled(t)) return false;
        String lo = t.toLowerCase(Locale.US);
        if (lo.equals("unknown") || lo.equals("untitled") || lo.equals("no title") || lo.equals("none") || lo.equals("null")
            || t.equals("未知") || t.equals("无标题") || t.equals("未命名") || t.equals("无") || t.equals("标题")) return false;
        if (fileBase != null && fileBase.length() > 0 && squash(t).equals(squash(fileBase))) return false;
        if (strict) {
            if (t.length() < 2) return false;
            if (lo.startsWith("microsoft ") || lo.startsWith("untitled") || lo.startsWith("document") || lo.startsWith("doc1")
                || lo.startsWith("slide ") || lo.startsWith("powerpoint ") || lo.startsWith("word ") || lo.startsWith("print ")) return false;
            if (lo.matches(".*\\.(docx?|pdf|txt|rtf|tex|dvi|ps|indd|pptx?|xlsx?|wps|html?|qxd|pages|odt|cdr|ai|psd)$")) return false;
            if (t.indexOf('/') >= 0 || t.indexOf('\\') >= 0) return false;   // 路径（C:\Users\…\a.doc）
            if (lo.matches("[\\d\\s_\\-.()#]+")) return false;                 // 纯数字 / 编号
            if (lo.matches("[a-z0-9]{1,3}")) return false;
        }
        return true;
    }

    /** 乱码：替换符、控制字符、私用区；按 Latin-1 误读的 UTF-8（“Ã©”“ä¸­æ–‡”）；一串问号。 */
    static boolean garbled(String t) {
        int latin1 = 0, letters = 0, q = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '\uFFFD' || (c < 0x20 && c != '\t') || (c >= 0x7f && c < 0xa0)) return true;
            if (c >= '\uE000' && c <= '\uF8FF') return true;
            if (c == '?') q++;
            if (c >= 0xa0 && c <= 0xff) latin1++;
            if (Character.isLetterOrDigit(c)) letters++;
            if ((c == 'Ã' || c == 'Â' || c == 'Ä' || c == 'Å' || c == 'æ' || c == 'ç' || c == 'å' || c == 'è' || c == 'é' || c == 'ä' || c == 'ï')
                && i + 1 < t.length()) {
                char d = t.charAt(i + 1);
                if (d >= 0x80 && d <= 0xbf) return true;               // UTF-8 的续字节被当成 Latin-1
            }
        }
        if (q >= 3 && q * 2 >= t.length()) return true;
        if (letters == 0) return true;                                  // 一个字母数字汉字都没有
        // 一大半是 Latin-1 扩展字符：法文德文书名不会这样，GBK / UTF-8 被按 cp1252 解出来的会
        return latin1 >= 4 && latin1 * 2 > t.length();
    }

    private static String squash(String s) {
        return s.toLowerCase(Locale.US).replaceAll("[\\s_\\-.·]+", "");
    }

    static String base(String n) {
        if (n == null) return "";
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    /** 去首尾空白、把换行和连续空白并成一个空格、解开常见的 XML 实体和 CDATA。 */
    static String clean(String s) {
        if (s == null) return "";
        String t = s;
        if (t.startsWith("<![CDATA[") && t.endsWith("]]>")) t = t.substring(9, t.length() - 3);
        t = t.replaceAll("<[^>]*>", "");
        t = entities(t);
        if (t.length() > 0 && t.charAt(0) == '\uFEFF') t = t.substring(1);
        t = t.replaceAll("[\\s\\u00a0\\u3000]+", " ").trim();
        return t;
    }

    private static final Pattern ENT = Pattern.compile("&(#x[0-9a-fA-F]+|#\\d+|amp|lt|gt|quot|apos|nbsp);");
    static String entities(String s) {
        if (s.indexOf('&') < 0) return s;
        Matcher m = ENT.matcher(s);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String e = m.group(1), r;
            try {
                if (e.startsWith("#x")) r = new String(Character.toChars(Integer.parseInt(e.substring(2), 16)));
                else if (e.startsWith("#")) r = new String(Character.toChars(Integer.parseInt(e.substring(1))));
                else if (e.equals("amp")) r = "&"; else if (e.equals("lt")) r = "<"; else if (e.equals("gt")) r = ">";
                else if (e.equals("quot")) r = "\""; else if (e.equals("apos")) r = "'"; else r = " ";
            } catch (Throwable t) { r = m.group(); }
            m.appendReplacement(out, Matcher.quoteReplacement(r));
        }
        m.appendTail(out);
        return out.toString();
    }

    // ------------------------------------------------------------------ 字节 → 文字

    /** 严格按 cs 解码；有一个字节不对就返回 null。 */
    static String strict(byte[] b, int off, int len, String cs) {
        try {
            return Charset.forName(cs).newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b, off, len)).toString();
        } catch (CharacterCodingException e) { return null; }
        catch (Throwable t) { return null; }
    }

    private static boolean ascii(byte[] b, int off, int len) {
        for (int i = off; i < off + len; i++) if ((b[i] & 0x80) != 0) return false;
        return true;
    }

    private static boolean hasCjk(String s) {
        for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); if (c >= 0x3000 && c <= 0x9fff || c >= 0xac00 && c <= 0xd7af || c >= 0xff00 && c <= 0xffef) return true; }
        return false;
    }

    /**
     * 编码拿不准的一段字节（MOBI 写着 cp1252、PDF 不是 UTF-16 的字符串）：纯 ASCII 直接用；是合法 UTF-8 就按 UTF-8；
     * 合法 GBK 且解出汉字就按 GBK（国内工具做的 MOBI / PDF 常把 GBK 直接塞进去）；否则用 fallback。
     */
    static String guess(byte[] b, int off, int len, String fallback) {
        if (len <= 0) return "";
        if (ascii(b, off, len)) return new String(b, off, len, Charset.forName("US-ASCII"));
        String u = strict(b, off, len, "UTF-8");
        if (u != null) return u;
        String g = strict(b, off, len, "GB18030");
        if (g != null && hasCjk(g)) return g;
        try { return new String(b, off, len, Charset.forName(fallback)); } catch (Throwable t) { return new String(b, off, len, Charset.forName("ISO-8859-1")); }
    }

    // ------------------------------------------------------------------ EPUB

    static Meta epub(File f) {
        ZipFile z = null;
        try { z = new ZipFile(f); return epub(z); }
        catch (Throwable t) { return new Meta(); }
        finally { try { if (z != null) z.close(); } catch (Throwable ignored) { } }
    }

    private static final Pattern ROOTFILE = Pattern.compile("(?is)<(?:\\w+:)?rootfile\\b[^>]*?full-path\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern XML_ENC = Pattern.compile("(?i)<\\?xml[^>]*encoding\\s*=\\s*[\"']([A-Za-z0-9_\\-]+)[\"']");
    private static final Pattern DC_TITLE = Pattern.compile("(?is)<dc:title\\b([^>]*)>(.*?)</dc:title\\s*>");
    private static final Pattern DC_CREATOR = Pattern.compile("(?is)<dc:creator\\b([^>]*)>(.*?)</dc:creator\\s*>");
    private static final Pattern DC_TITLE_ANY = Pattern.compile("(?is)<(?:\\w+:)?title\\b([^>]*)>(.*?)</(?:\\w+:)?title\\s*>");
    private static final Pattern DC_CREATOR_ANY = Pattern.compile("(?is)<(?:\\w+:)?creator\\b([^>]*)>(.*?)</(?:\\w+:)?creator\\s*>");
    private static final Pattern ID_ATTR = Pattern.compile("(?i)\\bid\\s*=\\s*[\"']([^\"']+)[\"']");

    static Meta epub(ZipFile z) {
        Meta m = new Meta();
        try {
            String opf = null;
            byte[] c = entry(z, "META-INF/container.xml", 64 * 1024);
            if (c != null) {
                Matcher rm = ROOTFILE.matcher(xmlText(c));
                if (rm.find()) opf = entities(rm.group(1).trim());
            }
            if (opf == null || z.getEntry(opf) == null) {
                String found = null;
                java.util.Enumeration<? extends ZipEntry> en = z.entries();
                while (en.hasMoreElements()) {
                    String e = en.nextElement().getName();
                    if (e.toLowerCase(Locale.US).endsWith(".opf")) { found = e; break; }
                }
                if (found == null && opf != null) {   // full-path 写成了百分号编码 / 大小写不对
                    String dec = pct(opf);
                    if (z.getEntry(dec) != null) found = dec;
                }
                opf = found;
            }
            if (opf == null) return m;
            byte[] x = entry(z, opf, MAX_OPF);
            if (x == null) return m;
            String xml = xmlText(x);
            int end = xml.indexOf("</metadata");
            if (end < 0) end = xml.indexOf(":metadata>", Math.max(0, xml.indexOf("metadata") + 8));
            String md = end > 0 ? xml.substring(0, end) : xml;
            m.title = firstTitle(md);
            m.author = creators(md);
            series(md, m);
        } catch (Throwable ignored) { }
        return m;
    }

    private static final Pattern META_TAG = Pattern.compile("(?is)<(?:\\w+:)?meta\\b([^>]*?)(?:/>|>(.*?)</(?:\\w+:)?meta\\s*>)");
    private static String attr(String attrs, String name) {
        Matcher a = Pattern.compile("(?is)(?:^|\\s)" + name + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')").matcher(attrs);
        return a.find() ? entities(a.group(1) != null ? a.group(1) : a.group(2)).trim() : "";
    }

    /**
     * R39 系列：EPUB2 calibre 的 &lt;meta name="calibre:series" content=…/&gt; + calibre:series_index（属性顺序任意）；
     * EPUB3 的 &lt;meta property="belongs-to-collection" id=…&gt; + refines 指过来的 collection-type（series / set，没写也算）和 group-position。
     * calibre 的优先（它写的最常见，EPUB3 的 collection 有时是“丛书 / 出版社书系”）。
     */
    static void series(String md, Meta m) {
        try {
            Matcher t = META_TAG.matcher(md);
            String calS = "", calI = "";
            List3 coll = new List3();
            java.util.Map<String, String> ctype = new java.util.HashMap<String, String>(), cpos = new java.util.HashMap<String, String>();
            while (t.find()) {
                String attrs = t.group(1), body = t.group(2) == null ? "" : clean(t.group(2));
                String name = attr(attrs, "name"), prop = attr(attrs, "property");
                if (name.equalsIgnoreCase("calibre:series")) calS = clean(attr(attrs, "content"));
                else if (name.equalsIgnoreCase("calibre:series_index")) calI = attr(attrs, "content");
                else if (prop.equalsIgnoreCase("belongs-to-collection") && body.length() > 0) coll.add(attr(attrs, "id"), body);
                else if (prop.equalsIgnoreCase("collection-type")) ctype.put(attr(attrs, "refines").replaceFirst("^#", ""), body.toLowerCase(Locale.US));
                else if (prop.equalsIgnoreCase("group-position")) cpos.put(attr(attrs, "refines").replaceFirst("^#", ""), body);
            }
            if (calS.length() > 0 && !garbled(calS)) { m.series = calS; m.seriesIndex = calI; return; }
            for (int i = 0; i < coll.ids.size(); i++) {
                String id = coll.ids.get(i), ty = ctype.get(id);
                if (ty != null && !ty.equals("series") && !ty.equals("set")) continue;
                if (garbled(coll.names.get(i))) continue;
                m.series = coll.names.get(i);
                String pos = cpos.get(id);
                m.seriesIndex = pos == null ? "" : pos;
                return;
            }
        } catch (Throwable ignored) { }
    }

    private static final class List3 {
        final java.util.List<String> ids = new java.util.ArrayList<String>(), names = new java.util.ArrayList<String>();
        void add(String id, String n) { ids.add(id); names.add(n); }
    }

    /** 第一个 dc:title（EPUB3 里有 refines 指成 subtitle 的跳过）。 */
    private static String firstTitle(String md) {
        Matcher t = DC_TITLE.matcher(md);
        String first = null;
        while (t.find()) {
            String v = clean(t.group(2));
            if (v.length() == 0) continue;
            if (first == null) first = v;
            Matcher id = ID_ATTR.matcher(t.group(1));
            if (id.find() && Pattern.compile("(?is)refines\\s*=\\s*[\"']#" + Pattern.quote(id.group(1)) + "[\"'][^>]*>\\s*(subtitle|collection|edition)").matcher(md).find()) continue;
            return v;
        }
        if (first != null) return first;
        Matcher a = DC_TITLE_ANY.matcher(md);
        while (a.find()) { String v = clean(a.group(2)); if (v.length() > 0) return v; }
        return "";
    }

    /** 作者：dc:creator（EPUB2 有 opf:role 时只要 aut），多个用“、”连起来，最多三个。 */
    private static String creators(String md) {
        StringBuilder out = new StringBuilder();
        int n = 0;
        Matcher c = DC_CREATOR.matcher(md);
        boolean any = false;
        while (c.find()) {
            any = true;
            String attrs = c.group(1);
            Matcher role = Pattern.compile("(?i)role\\s*=\\s*[\"']([^\"']*)[\"']").matcher(attrs);
            if (role.find() && !role.group(1).equalsIgnoreCase("aut") && role.group(1).length() > 0) continue;
            String v = clean(c.group(2));
            if (v.length() == 0 || out.indexOf(v) >= 0) continue;
            if (out.length() > 0) out.append('、');
            out.append(v);
            if (++n >= 3) break;
        }
        if (!any) {
            Matcher a = DC_CREATOR_ANY.matcher(md);
            if (a.find()) return clean(a.group(2));
        }
        if (out.length() == 0) {   // 只有标了别的 role 的（比如全写成 edt）：还是拿第一个
            Matcher a = DC_CREATOR.matcher(md);
            if (a.find()) return clean(a.group(2));
        }
        return out.toString();
    }

    private static String pct(String s) {
        try { return java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8"); } catch (Throwable t) { return s; }
    }

    /** XML 字节按声明的编码解（没声明 / 不认识按 UTF-8；有 BOM 按 BOM）。 */
    static String xmlText(byte[] b) {
        int n = b.length;
        if (n >= 2 && (b[0] & 0xff) == 0xfe && (b[1] & 0xff) == 0xff) return new String(b, 2, n - 2, Charset.forName("UTF-16BE"));
        if (n >= 2 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xfe) return new String(b, 2, n - 2, Charset.forName("UTF-16LE"));
        int off = n >= 3 && (b[0] & 0xff) == 0xef && (b[1] & 0xff) == 0xbb && (b[2] & 0xff) == 0xbf ? 3 : 0;
        String head = new String(b, off, Math.min(200, n - off), Charset.forName("ISO-8859-1"));
        Matcher e = XML_ENC.matcher(head);
        String cs = "UTF-8";
        if (off == 0 && e.find()) {
            String d = e.group(1).toUpperCase(Locale.US);
            if (d.equals("GB2312") || d.equals("GBK") || d.equals("GB18030") || d.equals("CP936")) cs = "GB18030";
            else if (Charset.isSupported(d)) cs = d;
        }
        if (cs.equals("UTF-8")) {
            String s = strict(b, off, n - off, "UTF-8");
            if (s != null) return s;
            String g = strict(b, off, n - off, "GB18030");   // 写着 UTF-8 其实是 GBK 的（国内一些制书工具）
            if (g != null) return g;
        }
        try { return new String(b, off, n - off, Charset.forName(cs)); } catch (Throwable t) { return new String(b, off, n - off, Charset.forName("UTF-8")); }
    }

    private static byte[] entry(ZipFile z, String name, int max) {
        InputStream in = null;
        try {
            ZipEntry e = z.getEntry(name);
            if (e == null) return null;
            in = z.getInputStream(e);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) > 0) { bo.write(buf, 0, Math.min(r, max - bo.size())); if (bo.size() >= max) break; }
            return bo.toByteArray();
        } catch (Throwable t) { return null; }
        finally { try { if (in != null) in.close(); } catch (Throwable ignored) { } }
    }

    // ------------------------------------------------------------------ D1：DOCX / ODT / FB2 / FB2.ZIP / UMD / RTF / MHT

    /** 这些格式只读开头这么多。 */
    static final int HEAD = 64 * 1024;

    static byte[] head(File f, int max) throws java.io.IOException {
        RandomAccessFile r = new RandomAccessFile(f, "r");
        try {
            byte[] b = new byte[(int) Math.min(max, r.length())];
            r.readFully(b);
            return b;
        } finally { r.close(); }
    }

    private static final Pattern META_INITIAL = Pattern.compile("(?is)<meta:initial-creator\\b[^>]*>(.*?)</meta:initial-creator\\s*>");

    /** DOCX 的 docProps/core.xml、ODT 的 meta.xml：dc:title / dc:creator（ODT 先看 meta:initial-creator）。 */
    static Meta zipXml(File f, String name, boolean odt) {
        ZipFile z = null;
        try {
            z = new ZipFile(f);
            byte[] b = entry(z, name, MAX_OPF);
            if (b == null) return new Meta();
            String x = xmlText(b);
            Matcher t = DC_TITLE_ANY.matcher(x), a = DC_CREATOR_ANY.matcher(x);
            String author = "";
            if (odt) { Matcher i = META_INITIAL.matcher(x); if (i.find()) author = clean(i.group(1)); }
            if (author.length() == 0 && a.find()) author = clean(a.group(2));
            return new Meta(t.find() ? clean(t.group(2)) : "", author);
        } catch (Throwable e) { return new Meta(); }
        finally { try { if (z != null) z.close(); } catch (Throwable ignored) { } }
    }

    private static final Pattern FB2_TITLE = Pattern.compile("(?is)<book-title\\b[^>]*>(.*?)</book-title\\s*>");
    private static final Pattern FB2_TINFO = Pattern.compile("(?is)<title-info\\b[^>]*>(.*?)</title-info\\s*>");
    private static final Pattern FB2_SEQ = Pattern.compile("(?is)<sequence\\b([^>]*)/?>");
    private static final Pattern FB2_AUTHOR = Pattern.compile("(?is)<author\\b[^>]*>(.*?)</author\\s*>");

    private static String tag(String s, String name) {
        Matcher m = Pattern.compile("(?is)<" + name + "\\b[^>]*>(.*?)</" + name + "\\s*>").matcher(s);
        return m.find() ? clean(m.group(1)) : "";
    }

    /** FB2 开头的 description/title-info：book-title、第一个 author（名 中间名 姓；都是汉字时不加空格；没有就用 nickname）。 */
    static Meta fb2(byte[] b) {
        String x = xmlText(b);
        Matcher ti = FB2_TINFO.matcher(x);
        String info = ti.find() ? ti.group(1) : x;
        Matcher tm = FB2_TITLE.matcher(info);
        String title = tm.find() ? clean(tm.group(1)) : "";
        String author = "";
        Matcher am = FB2_AUTHOR.matcher(info);
        if (am.find()) {
            String a = am.group(1);
            String fn = tag(a, "first-name"), mn = tag(a, "middle-name"), ln = tag(a, "last-name");
            boolean cjk = hasCjk(fn + ln) && !(fn + mn + ln).matches(".*[A-Za-z].*");
            author = cjk ? (ln + fn).replace(" ", "") : (fn + " " + mn + " " + ln).replaceAll("\\s+", " ").trim();
            if (author.length() == 0) author = tag(a, "nickname");
        }
        Meta out = new Meta(title, author);
        Matcher sq = FB2_SEQ.matcher(info);   // R39：<sequence name="…" number="3"/>
        if (sq.find()) {
            String sn = attr(sq.group(1), "name");
            if (sn.length() > 0 && !garbled(sn)) { out.series = sn; out.seriesIndex = attr(sq.group(1), "number"); }
        }
        return out;
    }

    /** .fb2.zip：压缩包里第一本 .fb2 的开头。 */
    static Meta fb2zip(File f) {
        ZipFile z = null;
        try {
            try { z = new ZipFile(f); for (java.util.Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) en.nextElement().getName(); }
            catch (IllegalArgumentException gbkNames) { if (z != null) z.close(); z = new ZipFile(f, Charset.forName("GBK")); }
            catch (java.util.zip.ZipException gbkNames) { z = new ZipFile(f, Charset.forName("GBK")); }
            for (java.util.Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory() || !e.getName().toLowerCase(Locale.US).endsWith(".fb2")) continue;
                byte[] b = entry(z, e.getName(), HEAD);
                return b == null ? new Meta() : fb2(b);
            }
        } catch (Throwable t) { /* 坏的压缩包 */ }
        finally { try { if (z != null) z.close(); } catch (Throwable ignored) { } }
        return new Meta();
    }

    /** UMD 文件头（89 9B 9A DE）后的功能块：类型 2 = 书名、3 = 作者（UTF-16LE）。见 Umd.java。 */
    static Meta umd(byte[] b) {
        if (b.length < 4 || (b[0] & 0xff) != 0x89 || (b[1] & 0xff) != 0x9b || (b[2] & 0xff) != 0x9a || (b[3] & 0xff) != 0xde) return new Meta();
        String title = "", author = "";
        int i = 4;
        while (i + 5 <= b.length) {
            if (b[i] == '#') {
                int type = (b[i + 1] & 0xff) | (b[i + 2] & 0xff) << 8, len = b[i + 4] & 0xff;
                if (len < 5 || i + len > b.length) break;
                int dl = (len - 5) & ~1;
                if (type == 2) title = clean(new String(b, i + 5, dl, Charset.forName("UTF-16LE")));
                else if (type == 3) author = clean(new String(b, i + 5, dl, Charset.forName("UTF-16LE")));
                i += len;
            } else break;   // 第一个附加块（$）之前书名、作者都已经有了
        }
        return new Meta(title.replace('\u0000', ' ').trim(), author.replace('\u0000', ' ').trim());
    }

    /** RTF 的 {\\info{\\title …}{\\author …}}：\\'xx 按 \\ansicpg（936 = GBK…），反斜杠 u 数字是 Unicode。 */
    static Meta rtf(byte[] b) {
        String s = new String(b, Charset.forName("ISO-8859-1"));
        if (!s.startsWith("{\\rtf")) return new Meta();
        Matcher cp = Pattern.compile("\\\\ansicpg(\\d+)").matcher(s);
        String cs = "windows-1252";
        if (cp.find()) {
            int n = Integer.parseInt(cp.group(1));
            cs = n == 936 ? "GBK" : n == 950 ? "Big5" : n == 932 ? "Shift_JIS" : n == 949 ? "x-windows-949" : n == 65001 ? "UTF-8" : "windows-" + n;
        }
        return new Meta(rtfField(s, "title", cs), rtfField(s, "author", cs));
    }

    private static String rtfField(String s, String name, String cs) {
        int at = s.indexOf("{\\" + name);
        if (at < 0) return "";
        int i = at + name.length() + 2;
        if (i < s.length() && Character.isLetter(s.charAt(i))) return "";   // \\titlepg 之类
        StringBuilder out = new StringBuilder();
        ByteArrayOutputStream pend = new ByteArrayOutputStream();
        int skip = 0;
        while (i < s.length() && s.charAt(i) != '}') {
            char c = s.charAt(i);
            if (c == '\\' && i + 3 < s.length() && s.charAt(i + 1) == '\'') {
                try { int v = Integer.parseInt(s.substring(i + 2, i + 4), 16); if (skip > 0) skip--; else pend.write(v); } catch (NumberFormatException ignored) { }
                i += 4;
                continue;
            }
            if (pend.size() > 0) { try { out.append(new String(pend.toByteArray(), Charset.forName(cs))); } catch (Throwable t) { out.append(new String(pend.toByteArray(), Charset.forName("ISO-8859-1"))); } pend.reset(); }
            if (c == '\\') {
                Matcher m = RTF_WORD.matcher(s);
                if (m.find(i) && m.start() == i) {
                    if (m.group(1).equals("u") && m.group(2) != null) { int v = Integer.parseInt(m.group(2)); out.append((char) (v < 0 ? v + 65536 : v)); skip = 1; }
                    i = m.end();
                    continue;
                }
                i += 2;
                continue;
            }
            if (c == '{') { i++; continue; }
            if (c != '\r' && c != '\n') { if (skip > 0) skip--; else out.append(c); }
            i++;
        }
        if (pend.size() > 0) { try { out.append(new String(pend.toByteArray(), Charset.forName(cs))); } catch (Throwable ignored) { } }
        return clean(out.toString());
    }
    private static final Pattern RTF_WORD = Pattern.compile("\\\\([a-zA-Z]+)(-?\\d+)? ?");

    /** MHT（网页存档）：邮件头的 Subject（=?utf-8?B?…?= 这种也解开），没有就用第一个 &lt;title&gt;（只认没编码的）。 */
    static Meta mht(byte[] b) {
        String s = new String(b, Charset.forName("ISO-8859-1"));
        int he = s.indexOf("\r\n\r\n"); if (he < 0) he = s.indexOf("\n\n");
        String headers = he < 0 ? "" : s.substring(0, he).replaceAll("\r?\n[ \t]+", " ");
        Matcher m = Pattern.compile("(?im)^Subject:\\s*(.*)$").matcher(headers);
        String title = "";
        if (m.find()) title = clean(mimeWords(m.group(1).trim()));
        if (title.length() == 0) {
            Matcher t = Pattern.compile("(?is)<title[^>]*>(.*?)</title>").matcher(s);
            if (t.find()) title = clean(guess(t.group(1).getBytes(Charset.forName("ISO-8859-1")), 0, t.group(1).length(), "windows-1252"));
        }
        return new Meta(title, "");
    }

    /** HTML / HTM（R66 / #472）：从头部提取 &lt;title&gt; 与 &lt;meta name="author"&gt;。 */
    static Meta html(byte[] b) {
        if (b == null || b.length == 0) return new Meta();
        String s = new String(b, Charset.forName("ISO-8859-1"));
        String cs = "windows-1252";
        Matcher cm = Pattern.compile("(?is)<meta\\b[^>]*charset\\s*=\\s*[\"']?([A-Za-z0-9_\\-]+)").matcher(s);
        if (cm.find()) {
            String cand = cm.group(1).trim();
            try { if (Charset.isSupported(cand)) cs = cand; } catch (Throwable ignored) { }
        }
        String title = "", author = "";
        Matcher tm = Pattern.compile("(?is)<title[^>]*>(.*?)</title>").matcher(s);
        if (tm.find()) {
            byte[] tb = tm.group(1).getBytes(Charset.forName("ISO-8859-1"));
            title = clean(decodeHtmlBytes(tb, cs));
        }
        Matcher am = Pattern.compile("(?is)<meta\\b[^>]*>").matcher(s);
        while (am.find()) {
            String tag = am.group();
            if (!Pattern.compile("(?i)\\bname\\s*=\\s*[\"']author[\"']").matcher(tag).find()) continue;
            Matcher val = Pattern.compile("(?is)\\bcontent\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')").matcher(tag);
            if (val.find()) {
                String raw = val.group(1) != null ? val.group(1) : val.group(2);
                byte[] ab = raw.getBytes(Charset.forName("ISO-8859-1"));
                author = clean(decodeHtmlBytes(ab, cs));
                break;
            }
        }
        return new Meta(title, author);
    }

    private static String decodeHtmlBytes(byte[] raw, String cs) {
        if (raw == null || raw.length == 0) return "";
        if (!"windows-1252".equals(cs)) {
            String dec = strict(raw, 0, raw.length, cs);
            if (dec != null) return dec;
        }
        return guess(raw, 0, raw.length, cs);
    }

    static String mimeWords(String s) {
        Matcher m = Pattern.compile("=\\?([^?]+)\\?([BbQq])\\?([^?]*)\\?=").matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String r = m.group();
            try {
                byte[] d;
                if (m.group(2).equalsIgnoreCase("B")) d = javaBase64(m.group(3));
                else {
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    String q = m.group(3).replace('_', ' ');
                    for (int i = 0; i < q.length(); i++) {
                        char c = q.charAt(i);
                        if (c == '=' && i + 2 < q.length()) { o.write(Integer.parseInt(q.substring(i + 1, i + 3), 16)); i += 2; } else o.write(c);
                    }
                    d = o.toByteArray();
                }
                r = new String(d, Charset.forName(m.group(1)));
            } catch (Throwable ignored) { }
            m.appendReplacement(sb, Matcher.quoteReplacement(r));
        }
        m.appendTail(sb);
        return sb.toString().replaceAll("\\?=\\s+=\\?", "");
    }

    private static byte[] javaBase64(String s) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        int acc = 0, bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int v = c >= 'A' && c <= 'Z' ? c - 'A' : c >= 'a' && c <= 'z' ? c - 'a' + 26 : c >= '0' && c <= '9' ? c - '0' + 52 : c == '+' ? 62 : c == '/' ? 63 : -1;
            if (v < 0) continue;
            acc = acc << 6 | v; bits += 6;
            if (bits >= 8) { bits -= 8; o.write(acc >> bits & 0xff); }
        }
        return o.toByteArray();
    }

    // ------------------------------------------------------------------ MOBI / AZW3

    static int u16(byte[] b, int o) { return (b[o] & 0xff) << 8 | (b[o + 1] & 0xff); }
    static long u32(byte[] b, int o) { return ((long) (b[o] & 0xff) << 24) | (b[o + 1] & 0xff) << 16 | (b[o + 2] & 0xff) << 8 | (b[o + 3] & 0xff); }

    static Meta mobi(File f) {
        Meta m = new Meta();
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            long size = raf.length();
            if (size < 78 + 8) return m;
            byte[] h = new byte[78 + 16];
            raf.readFully(h, 0, (int) Math.min(h.length, size));
            int nrec = u16(h, 76);
            if (nrec <= 0) return m;
            long r0 = u32(h, 78);
            long r1 = nrec > 1 ? u32(h, 78 + 8) : size;
            String type = new String(h, 60, 8, Charset.forName("ISO-8859-1"));
            // PalmDB 名字：32 字节，0 结尾；写书工具常把空格换成下划线、截到 31 个字节
            int nl = 0;
            while (nl < 32 && h[nl] != 0) nl++;
            String pdbName = guess(h, 0, nl, "windows-1252").replace('_', ' ').trim();
            if (r0 < 78 || r0 >= size) { m.title = clean(pdbName); return m; }
            long end = r1 > r0 && r1 <= size ? r1 : size;
            int len = (int) Math.min(MAX_REC0, end - r0);
            if (len < 16) { m.title = clean(pdbName); return m; }
            byte[] r = new byte[len];
            raf.seek(r0);
            raf.readFully(r);
            boolean isMobi = len >= 24 && r[16] == 'M' && r[17] == 'O' && r[18] == 'B' && r[19] == 'I';
            if (!isMobi) {   // PalmDOC（.prc / .pdb 文字书）：只有 PalmDB 名字
                if (type.startsWith("TEXtREAd") || type.startsWith("BOOKMOBI")) m.title = clean(pdbName);
                return m;
            }
            int mhLen = (int) u32(r, 20);
            int enc = len >= 32 ? (int) u32(r, 28) : 1252;
            String cs = enc == 65001 ? "UTF-8" : "windows-1252";
            String full = "";
            if (len >= 92) {
                long no = u32(r, 84), nlen = u32(r, 88);
                if (no > 0 && nlen > 0 && nlen < 4096 && no + nlen <= len) full = dec(r, (int) no, (int) nlen, cs);
            }
            String t503 = "";
            StringBuilder authors = new StringBuilder();
            boolean exth = len >= 132 && (u32(r, 128) & 0x40) != 0;
            int q = 16 + mhLen;
            if (exth && q + 12 <= len && r[q] == 'E' && r[q + 1] == 'X' && r[q + 2] == 'T' && r[q + 3] == 'H') {
                long cnt = u32(r, q + 8);
                int p = q + 12;
                for (long i = 0; i < cnt && p + 8 <= len; i++) {
                    long et = u32(r, p), el = u32(r, p + 4);
                    if (el < 8 || p + el > len) break;
                    if (et == 100) {
                        String a = clean(dec(r, p + 8, (int) el - 8, cs));
                        if (a.length() > 0 && authors.indexOf(a) < 0) { if (authors.length() > 0) authors.append('、'); authors.append(a); }
                    } else if (et == 503 && t503.length() == 0) {
                        t503 = clean(dec(r, p + 8, (int) el - 8, cs));
                    }
                    p += (int) el;
                }
            }
            full = clean(full);
            String best = t503;
            if (!usable(best, "", false)) best = full;
            if (!usable(best, "", false)) best = clean(pdbName);
            m.title = best;
            m.author = authors.toString();
        } catch (Throwable ignored) {
        } finally {
            try { if (raf != null) raf.close(); } catch (Throwable ignored) { }
        }
        return m;
    }

    /** MOBI 里的字符串：写 65001 的照 UTF-8（坏了再猜）；写 1252 的先猜 UTF-8 / GBK。 */
    private static String dec(byte[] b, int off, int len, String cs) {
        if ("UTF-8".equals(cs)) { String s = strict(b, off, len, "UTF-8"); if (s != null) return s; }
        return guess(b, off, len, "windows-1252");
    }

    // ------------------------------------------------------------------ PDF

    private static final Pattern P_INFO = Pattern.compile("/Info\\s+(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern P_ENCRYPT = Pattern.compile("/Encrypt\\s*(\\d+\\s+\\d+\\s+R|<<)");

    /** 只读文件头、尾各 PDF_WINDOW 字节：/Info 字典在这两段里找不到（压在对象流里、在文件中间）就算没有。 */
    static Meta pdf(File f) {
        Meta m = new Meta();
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            long size = raf.length();
            if (size < 32) return m;
            int hl = (int) Math.min(PDF_WINDOW, size);
            byte[] head = new byte[hl];
            raf.readFully(head);
            if (!new String(head, 0, Math.min(1024, hl), Charset.forName("ISO-8859-1")).contains("%PDF")) return m;
            byte[] tail;
            if (size <= PDF_WINDOW) tail = head;
            else {
                int tl = (int) Math.min(PDF_WINDOW, size - hl);
                tail = new byte[tl];
                raf.seek(size - tl);
                raf.readFully(tail);
            }
            String ts = new String(tail, Charset.forName("ISO-8859-1"));
            String hs = tail == head ? ts : new String(head, Charset.forName("ISO-8859-1"));
            // 最后一个 /Info（增量更新时后面的才是新的）；线性化的 PDF 只在开头的 trailer 里写
            String infoNum = null, infoGen = null;
            for (String s : new String[] { ts, hs }) {
                Matcher im = P_INFO.matcher(s);
                while (im.find()) { infoNum = im.group(1); infoGen = im.group(2); }
                if (infoNum != null) {
                    if (P_ENCRYPT.matcher(s).find()) return m;   // 加密的 PDF：字符串也是加密的
                    break;
                }
            }
            if (infoNum == null) return m;
            Pattern obj = Pattern.compile("(?:^|[^0-9])" + infoNum + "\\s+" + infoGen + "\\s+obj\\b");
            String dict = null;
            byte[] src = null; int at = -1;
            for (int pass = 0; pass < 2 && dict == null; pass++) {
                String s = pass == 0 ? ts : hs;
                byte[] b = pass == 0 ? tail : head;
                Matcher om = obj.matcher(s);
                int last = -1;
                while (om.find()) last = om.end();
                if (last < 0) continue;
                int open = s.indexOf("<<", last);
                if (open < 0 || open - last > 64) continue;
                int close = dictEnd(s, open);
                if (close < 0) continue;
                dict = s.substring(open, close);
                src = b; at = open;
            }
            if (dict == null) return m;
            m.title = clean(pdfString(dict, src, at, "/Title"));
            m.author = clean(pdfString(dict, src, at, "/Author"));
        } catch (Throwable ignored) {
        } finally {
            try { if (raf != null) raf.close(); } catch (Throwable ignored) { }
        }
        return m;
    }

    /** << … >> 的结尾（跳过字符串里的括号、嵌套的字典）。 */
    private static int dictEnd(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length() - 1 && i < open + 65536; i++) {
            char c = s.charAt(i);
            if (c == '(') {   // 字面字符串：配对括号，跳过 \ 转义
                int d = 1; i++;
                for (; i < s.length() && d > 0; i++) { char x = s.charAt(i); if (x == '\\') i++; else if (x == '(') d++; else if (x == ')') d--; }
                i--;
                continue;
            }
            if (c == '<' && s.charAt(i + 1) == '<') { depth++; i++; continue; }
            if (c == '>' && s.charAt(i + 1) == '>') { depth--; i++; if (depth == 0) return i + 1; }
        }
        return -1;
    }

    /** 字典里 key 对应的字符串值：(字面) 或 <十六进制>；FE FF 开头按 UTF-16BE，否则猜（UTF-8 / GBK / PDFDocEncoding≈Latin-1）。 */
    static String pdfString(String dict, byte[] raw, int base, String key) {
        Matcher k = Pattern.compile(Pattern.quote(key) + "(?![A-Za-z])\\s*").matcher(dict);
        if (!k.find()) return "";
        int i = k.end();
        if (i >= dict.length()) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        char c = dict.charAt(i);
        if (c == '(') {
            int d = 1;
            for (i = i + 1; i < dict.length(); i++) {
                char x = dict.charAt(i);
                if (x == '\\' && i + 1 < dict.length()) {
                    char y = dict.charAt(++i);
                    switch (y) {
                    case 'n': bo.write('\n'); break; case 'r': bo.write('\r'); break; case 't': bo.write('\t'); break;
                    case 'b': bo.write('\b'); break; case 'f': bo.write('\f'); break;
                    case '\r': if (i + 1 < dict.length() && dict.charAt(i + 1) == '\n') i++; break;
                    case '\n': break;
                    default:
                        if (y >= '0' && y <= '7') {
                            int v = y - '0', n = 1;
                            while (n < 3 && i + 1 < dict.length() && dict.charAt(i + 1) >= '0' && dict.charAt(i + 1) <= '7') { v = v * 8 + (dict.charAt(++i) - '0'); n++; }
                            bo.write(v & 0xff);
                        } else bo.write(y & 0xff);
                    }
                    continue;
                }
                if (x == '(') d++;
                else if (x == ')' && --d == 0) break;
                bo.write(x & 0xff);   // dict 是按 ISO-8859-1 从原始字节解的：一个字符就是一个字节
            }
        } else if (c == '<' && (i + 1 >= dict.length() || dict.charAt(i + 1) != '<')) {
            StringBuilder hex = new StringBuilder();
            for (i = i + 1; i < dict.length() && dict.charAt(i) != '>'; i++) {
                char x = dict.charAt(i);
                if (Character.digit(x, 16) >= 0) hex.append(x);
            }
            if (hex.length() % 2 == 1) hex.append('0');
            for (int j = 0; j + 1 < hex.length(); j += 2) bo.write(Integer.parseInt(hex.substring(j, j + 2), 16));
        } else return "";
        byte[] b = bo.toByteArray();
        if (b.length >= 2 && (b[0] & 0xff) == 0xfe && (b[1] & 0xff) == 0xff) return new String(b, 2, b.length - 2, Charset.forName("UTF-16BE"));
        if (b.length >= 2 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xfe) return new String(b, 2, b.length - 2, Charset.forName("UTF-16LE"));
        if (b.length >= 3 && (b[0] & 0xff) == 0xef && (b[1] & 0xff) == 0xbb && (b[2] & 0xff) == 0xbf) return new String(b, 3, b.length - 3, Charset.forName("UTF-8"));
        return guess(b, 0, b.length, "ISO-8859-1");
    }
}
