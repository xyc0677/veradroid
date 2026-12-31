package com.veradroid.home;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 自写的 EPUB 打包器（批 A2，RSS 转 EPUB 用；对标 KOReader newsdownloader 的 epubdownloadbackend）。
 * 产出 EPUB 3（同时带 EPUB 2 的 toc.ncx，老阅读器也认）：mimetype（不压缩、排第一）、container.xml、content.opf、nav.xhtml、
 * toc.ncx、封面页（标题、日期、目录）、每篇文章一个 XHTML、图片。
 * 另带 {@link Clean}：把任意网页 HTML 清成合法 XHTML 片段——只留正文标签，去脚本、样式、表单、iframe、追踪像素，图片交给调用方决定
 * （下载到书里 / 丢掉）。纯 Java，不 import android.*；产物能被 Epub.load 读出（tests-jvm 往返测试）。
 */
final class EpubWriter {
    final String title, author, lang, id;
    String description = "", publisher = "VeraDroid", subject = "";
    long date = System.currentTimeMillis();
    /** 封面页上日期下面那行小字（如“共 12 篇 · 来自 xx”），可空 */
    String subtitle = "";

    static final class Chapter {
        final String title, body, meta;
        Chapter(String title, String body, String meta) { this.title = title; this.body = body; this.meta = meta; }
    }
    static final class Res {
        final String href, mime; final byte[] data;
        Res(String href, String mime, byte[] data) { this.href = href; this.mime = mime; this.data = data; }
    }

    final List<Chapter> chapters = new ArrayList<Chapter>();
    final List<Res> images = new ArrayList<Res>();
    private final Set<String> hrefs = new HashSet<String>();

    EpubWriter(String title, String author, String lang, String id) {
        this.title = title == null || title.trim().length() == 0 ? "Untitled" : title.trim();
        this.author = author == null ? "" : author.trim();
        this.lang = lang == null || lang.length() == 0 ? "zh" : lang;
        this.id = id == null || id.length() == 0 ? "urn:uuid:" + java.util.UUID.randomUUID() : id;
    }

    /** 加一章。body 必须是合法 XHTML 片段（用 Clean 出来的就是）；meta 是标题下面那行灰字（作者 · 日期 · 链接），可空。 */
    void chapter(String title, String body, String meta) { chapters.add(new Chapter(title == null || title.trim().length() == 0 ? "—" : title.trim(), body == null ? "" : body, meta)); }

    /** 加一张图，返回它在章节文件里的相对地址（images/xxx）。 */
    String image(byte[] data, String mime) {
        String ext = mime.contains("png") ? "png" : mime.contains("gif") ? "gif" : mime.contains("webp") ? "webp" : "jpg";
        String href = "images/img" + (images.size() + 1) + "." + ext;
        while (hrefs.contains(href)) href = "images/img" + (images.size() + hrefs.size() + 2) + "." + ext;
        hrefs.add(href);
        images.add(new Res(href, mimeOf(ext), data));
        return href;
    }

    static String mimeOf(String ext) {
        return ext.equals("png") ? "image/png" : ext.equals("gif") ? "image/gif" : ext.equals("webp") ? "image/webp" : "image/jpeg";
    }

    void write(File out) throws IOException {
        File tmp = new File(out.getParentFile(), "." + out.getName() + ".tmp");
        OutputStream fo = new BufferedOutputStream(new FileOutputStream(tmp), 65536);
        boolean ok = false;
        try {
            write(fo);
            fo.close();
            fo = null;
            if (out.exists() && !out.delete()) throw new IOException("旧文件删不掉：" + out);
            if (!tmp.renameTo(out)) throw new IOException("存不下：" + out);
            ok = true;
        } finally {
            if (fo != null) try { fo.close(); } catch (IOException ignored) { }
            if (!ok) tmp.delete();
        }
    }

    void write(OutputStream os) throws IOException {
        ZipOutputStream z = new ZipOutputStream(os);
        // mimetype：第一个、不压缩、没有额外字段（OCF 规定）
        byte[] mt = "application/epub+zip".getBytes("US-ASCII");
        ZipEntry e = new ZipEntry("mimetype");
        e.setMethod(ZipEntry.STORED);
        e.setSize(mt.length);
        CRC32 crc = new CRC32(); crc.update(mt); e.setCrc(crc.getValue());
        z.putNextEntry(e); z.write(mt); z.closeEntry();
        z.setLevel(6);
        put(z, "META-INF/container.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">\n"
            + "  <rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles>\n</container>\n");
        put(z, "OEBPS/style.css", CSS);
        put(z, "OEBPS/title.xhtml", titlePage());
        for (int i = 0; i < chapters.size(); i++) put(z, "OEBPS/" + chFile(i), chapterPage(i));
        put(z, "OEBPS/nav.xhtml", nav());
        put(z, "OEBPS/toc.ncx", ncx());
        put(z, "OEBPS/content.opf", opf());
        z.setLevel(1);   // 图片本来就压过
        for (Res r : images) { z.putNextEntry(new ZipEntry("OEBPS/" + r.href)); z.write(r.data); z.closeEntry(); }
        z.finish();
    }

    private static void put(ZipOutputStream z, String name, String s) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        z.write(s.getBytes("UTF-8"));
        z.closeEntry();
    }

    static String chFile(int i) { return String.format(Locale.US, "a%03d.xhtml", i + 1); }

    static final String CSS = "body{margin:0 4%;line-height:1.5}h1{font-size:1.4em;margin:.6em 0 .2em}h2{font-size:1.2em}"
        + ".meta{color:#555;font-size:.8em;margin-bottom:1em}.cover h1{font-size:1.8em;margin-top:2em}.cover .date{font-size:1em}"
        + "img{max-width:100%;height:auto}figure{margin:1em 0}figcaption{font-size:.8em;color:#555}blockquote{margin:.5em 1em;font-style:italic}"
        + "pre{white-space:pre-wrap;font-size:.85em}ol.toc li{margin:.3em 0}\n";

    private String head(String t) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE html>\n<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" xml:lang=\""
            + esc(lang) + "\" lang=\"" + esc(lang) + "\">\n<head><meta charset=\"UTF-8\"/><title>" + esc(t) + "</title><link rel=\"stylesheet\" type=\"text/css\" href=\"style.css\"/></head>\n<body>\n";
    }

    String dateText() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        return f.format(new Date(date));
    }

    private String titlePage() {
        StringBuilder b = new StringBuilder(head(title));
        b.append("<div class=\"cover\"><h1>").append(esc(title)).append("</h1>\n<p class=\"date\">").append(esc(dateText())).append("</p>\n");
        if (subtitle.length() > 0) b.append("<p class=\"meta\">").append(esc(subtitle)).append("</p>\n");
        b.append("</div>\n<ol class=\"toc\">\n");
        for (int i = 0; i < chapters.size(); i++) b.append("<li><a href=\"").append(chFile(i)).append("\">").append(esc(chapters.get(i).title)).append("</a></li>\n");
        b.append("</ol>\n</body>\n</html>\n");
        return b.toString();
    }

    private String chapterPage(int i) {
        Chapter c = chapters.get(i);
        StringBuilder b = new StringBuilder(head(c.title));
        b.append("<h1>").append(esc(c.title)).append("</h1>\n");
        if (c.meta != null && c.meta.length() > 0) b.append("<p class=\"meta\">").append(esc(c.meta)).append("</p>\n");
        b.append(c.body).append("\n</body>\n</html>\n");
        return b.toString();
    }

    private String nav() {
        StringBuilder b = new StringBuilder(head(title));
        b.append("<nav epub:type=\"toc\" id=\"toc\"><h1>").append(esc(title)).append("</h1>\n<ol>\n");
        for (int i = 0; i < chapters.size(); i++) b.append("<li><a href=\"").append(chFile(i)).append("\">").append(esc(chapters.get(i).title)).append("</a></li>\n");
        b.append("</ol></nav>\n</body>\n</html>\n");
        return b.toString();
    }

    private String ncx() {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\">\n<head><meta name=\"dtb:uid\" content=\"")
            .append(esc(id)).append("\"/><meta name=\"dtb:depth\" content=\"1\"/></head>\n<docTitle><text>").append(esc(title)).append("</text></docTitle>\n<navMap>\n");
        for (int i = 0; i < chapters.size(); i++)
            b.append("<navPoint id=\"n").append(i + 1).append("\" playOrder=\"").append(i + 1).append("\"><navLabel><text>").append(esc(chapters.get(i).title))
                .append("</text></navLabel><content src=\"").append(chFile(i)).append("\"/></navPoint>\n");
        b.append("</navMap>\n</ncx>\n");
        return b.toString();
    }

    private String opf() {
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"bookid\" xml:lang=\"")
            .append(esc(lang)).append("\">\n<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n")
            .append("<dc:identifier id=\"bookid\">").append(esc(id)).append("</dc:identifier>\n")
            .append("<dc:title>").append(esc(title)).append("</dc:title>\n")
            .append("<dc:language>").append(esc(lang)).append("</dc:language>\n");
        if (author.length() > 0) b.append("<dc:creator>").append(esc(author)).append("</dc:creator>\n");
        if (publisher.length() > 0) b.append("<dc:publisher>").append(esc(publisher)).append("</dc:publisher>\n");
        if (subject.length() > 0) b.append("<dc:subject>").append(esc(subject)).append("</dc:subject>\n");
        if (description.length() > 0) b.append("<dc:description>").append(esc(description)).append("</dc:description>\n");
        b.append("<dc:date>").append(iso.format(new Date(date))).append("</dc:date>\n")
            .append("<meta property=\"dcterms:modified\">").append(iso.format(new Date(date))).append("</meta>\n</metadata>\n<manifest>\n")
            .append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n")
            .append("<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n")
            .append("<item id=\"css\" href=\"style.css\" media-type=\"text/css\"/>\n")
            .append("<item id=\"title\" href=\"title.xhtml\" media-type=\"application/xhtml+xml\"/>\n");
        for (int i = 0; i < chapters.size(); i++) b.append("<item id=\"a").append(i + 1).append("\" href=\"").append(chFile(i)).append("\" media-type=\"application/xhtml+xml\"/>\n");
        for (int i = 0; i < images.size(); i++) b.append("<item id=\"img").append(i + 1).append("\" href=\"").append(images.get(i).href).append("\" media-type=\"").append(images.get(i).mime).append("\"/>\n");
        b.append("</manifest>\n<spine toc=\"ncx\">\n<itemref idref=\"title\"/>\n");
        for (int i = 0; i < chapters.size(); i++) b.append("<itemref idref=\"a").append(i + 1).append("\"/>\n");
        b.append("</spine>\n</package>\n");
        return b.toString();
    }

    /** XML 转义（文字和属性都能用）；顺手去掉 XML 1.0 不允许的控制字符。 */
    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&#39;"); break;
                default:
                    if (c < 0x20 && c != '\n' && c != '\t' && c != '\r') break;
                    if (c == 0xfffe || c == 0xffff) break;
                    b.append(c);
            }
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ 网页 HTML → 干净的 XHTML 片段

    /** 图片怎么处理：返回书里的相对地址（已下载进书）或 null（丢掉这张图）。src 已按文章地址解析成绝对地址。 */
    interface Images { String put(String absSrc, String alt); }

    static final class Clean {
        /** 保留的标签 → 允许的属性（只这些）。 */
        private static final Map<String, String[]> KEEP = new HashMap<String, String[]>();
        private static final Set<String> VOID = new HashSet<String>(), DROP_ALL = new HashSet<String>(), BLOCK = new HashSet<String>();
        static {
            String[] none = {};
            for (String t : new String[] { "p", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "blockquote", "pre", "code", "em", "i", "strong", "b", "u", "s",
                "sub", "sup", "figure", "figcaption", "table", "thead", "tbody", "tr", "dl", "dt", "dd", "small", "q", "cite", "mark", "del", "ins", "abbr" }) KEEP.put(t, none);
            KEEP.put("a", new String[] { "href" });
            KEEP.put("img", new String[] { "src", "alt" });
            KEEP.put("td", new String[] { "colspan", "rowspan" });
            KEEP.put("th", new String[] { "colspan", "rowspan" });
            KEEP.put("br", none);
            KEEP.put("hr", none);
            for (String t : new String[] { "br", "hr", "img", "meta", "link", "input", "source", "wbr", "area", "base", "col", "embed", "param", "track" }) VOID.add(t);
            for (String t : new String[] { "script", "style", "noscript", "iframe", "object", "embed", "form", "button", "select", "textarea", "svg", "math", "canvas",
                "video", "audio", "template", "head", "title", "nav", "aside", "footer", "header", "menu" }) DROP_ALL.add(t);
            for (String t : new String[] { "p", "div", "section", "article", "main", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "blockquote", "pre", "figure",
                "figcaption", "table", "tr", "dl", "dt", "dd", "hr", "br", "center" }) BLOCK.add(t);
        }

        /** 追踪像素 / 统计图：1×1、0×0，或者地址里一看就是统计的。 */
        private static final Pattern TRACKER = Pattern.compile("(?i)(feedburner\\.com/~r|feeds\\.feedburner|/~ff/|doubleclick|pixel|tracking|tracker|beacon|/stat(s)?\\?|"
            + "google-analytics|googletagmanager|quantserve|scorecardresearch|count\\.gif|spacer\\.gif|blank\\.gif|1x1|wp\\.com/i/blank|statcounter|mf\\.gif|open\\.gif|/emimp/|/wf/open)");

        static boolean tracker(String src, String w, String h) {
            if (small(w) && small(h)) return true;
            return src != null && TRACKER.matcher(src).find();
        }
        private static boolean small(String v) {
            if (v == null) return false;
            Matcher m = Pattern.compile("^\\s*(\\d+)").matcher(v);
            return m.find() && Integer.parseInt(m.group(1)) <= 2;
        }

        private static final Pattern TAG = Pattern.compile("<!--.*?-->|<!\\[CDATA\\[(.*?)\\]\\]>|<![^>]*>|<\\?[^>]*>|<(/?)([a-zA-Z][a-zA-Z0-9:-]*)((?:\\s+[^\\s=/>]+(?:\\s*=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s>]+))?)*)\\s*(/?)>", Pattern.DOTALL);
        private static final Pattern ATTR = Pattern.compile("([^\\s=/>]+)(?:\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+))?");

        /**
         * 网页 HTML → XHTML 片段。base 用来把相对链接、相对图片地址解析成绝对地址；imgs 为 null 时图片全丢。
         * 不认识的标签去掉、内容留下；div/section 之类变成段落；保证标签成对、嵌套正确、实体全部变成字符再转义。
         */
        static String xhtml(String html, String base, Images imgs) {
            if (html == null) return "";
            StringBuilder out = new StringBuilder(html.length());
            List<String> open = new ArrayList<String>();
            int dropDepth = 0;
            String dropTag = null;
            Matcher m = TAG.matcher(html);
            int pos = 0;
            boolean pOpen = false;   // 由 div 之类开出来的“隐式段落”
            while (true) {
                boolean found = m.find(pos);
                int end = found ? m.start() : html.length();
                if (dropDepth == 0 && end > pos) text(out, html.substring(pos, end), open);
                if (!found) break;
                pos = m.end();
                String whole = m.group();
                if (whole.startsWith("<![CDATA[")) { if (dropDepth == 0) text(out, m.group(1), open); continue; }
                if (m.group(3) == null) continue;   // 注释、doctype
                String name = m.group(3).toLowerCase(Locale.US);
                int ci = name.indexOf(':');
                if (ci >= 0) name = name.substring(ci + 1);
                boolean closing = m.group(2).length() > 0, selfClose = m.group(5).length() > 0;
                if (dropDepth > 0) {
                    if (name.equals(dropTag)) { if (closing) dropDepth--; else if (!selfClose) dropDepth++; }
                    continue;
                }
                if (DROP_ALL.contains(name)) {
                    if (!closing && !selfClose && !VOID.contains(name)) { dropDepth = 1; dropTag = name; }
                    continue;
                }
                Map<String, String> at = closing ? null : attrs(m.group(4));
                String keep = name;
                if (name.equals("div") || name.equals("section") || name.equals("article") || name.equals("main") || name.equals("center")) keep = "p";
                else if (name.equals("tt") || name.equals("kbd") || name.equals("samp") || name.equals("var")) keep = "code";
                else if (name.equals("strike")) keep = "s";
                else if (name.equals("big")) keep = "strong";
                if (!KEEP.containsKey(keep)) {
                    if (BLOCK.contains(name)) out.append('\n');
                    continue;   // 不认识的标签：去掉，内容留下
                }
                if (closing) {
                    close(out, open, keep);
                    continue;
                }
                if (keep.equals("img")) {
                    String src = at.get("src");
                    if (src == null || src.length() == 0) src = at.get("data-src");
                    if (src == null || src.length() == 0) { String ss = at.get("srcset"); if (ss != null) src = ss.trim().split("[\\s,]+")[0]; }
                    if (src == null || src.startsWith("data:") || tracker(src, at.get("width"), at.get("height"))) continue;
                    String abs = resolve(base, src);
                    String alt = at.get("alt") == null ? "" : at.get("alt");
                    String local = imgs == null ? null : imgs.put(abs, alt);
                    if (local == null) { if (alt.trim().length() > 0 && !alt.trim().equalsIgnoreCase("image")) text(out, "[" + alt.trim() + "]", open); continue; }
                    out.append("<img src=\"").append(esc(local)).append("\" alt=\"").append(esc(alt)).append("\"/>");
                    continue;
                }
                if (VOID.contains(keep)) { out.append('<').append(keep).append("/>"); if (keep.equals("br") || keep.equals("hr")) out.append('\n'); continue; }
                // 块级标签不能塞进段落 / 行内标签里：先把它们关掉
                if (BLOCK.contains(keep) || keep.equals("table") || keep.equals("tbody") || keep.equals("thead") || keep.equals("td") || keep.equals("th")) {
                    if (keep.equals("li")) closeUntil(out, open, "ul", "ol");
                    else if (keep.equals("td") || keep.equals("th")) closeUntil(out, open, "tr");
                    else if (keep.equals("tr")) closeUntil(out, open, "table", "tbody", "thead");
                    else if (keep.equals("dt") || keep.equals("dd")) closeUntil(out, open, "dl");
                    else closeInline(out, open, keep);
                }
                if (keep.equals("li") && !inside(open, "ul", "ol")) { open.add("ul"); out.append("<ul>"); }
                if ((keep.equals("td") || keep.equals("th")) && !inside(open, "tr")) { if (!inside(open, "table")) { open.add("table"); out.append("<table>"); } open.add("tr"); out.append("<tr>"); }
                if (keep.equals("tr") && !inside(open, "table")) { open.add("table"); out.append("<table>"); }
                out.append('<').append(keep);
                if (keep.equals("a")) {
                    String href = at.get("href");
                    if (href != null && !href.startsWith("#") && !href.toLowerCase(Locale.US).startsWith("javascript:")) out.append(" href=\"").append(esc(resolve(base, href))).append('"');
                } else for (String an : KEEP.get(keep)) {
                    String v = at.get(an);
                    if (v != null && v.matches("\\d{1,3}")) out.append(' ').append(an).append("=\"").append(v).append('"');
                }
                if (selfClose) { out.append("></").append(keep).append('>'); continue; }
                out.append('>');
                open.add(keep);
            }
            while (!open.isEmpty()) out.append("</").append(open.remove(open.size() - 1)).append('>');
            String r = out.toString().replaceAll("<p>\\s*</p>", "").replaceAll("\n{3,}", "\n\n").trim();
            return r;
        }

        private static boolean inside(List<String> open, String... names) {
            for (int i = open.size() - 1; i >= 0; i--) for (String n : names) if (open.get(i).equals(n)) return true;
            return false;
        }
        /** 关到（不含）最近的 names 之一；没有就什么都不关。 */
        private static void closeUntil(StringBuilder out, List<String> open, String... names) {
            int at = -1;
            for (int i = open.size() - 1; i >= 0 && at < 0; i--) for (String n : names) if (open.get(i).equals(n)) { at = i; break; }
            if (at < 0) return;
            while (open.size() > at + 1) out.append("</").append(open.remove(open.size() - 1)).append('>');
        }
        /** 开块级标签前：关掉开着的 p 和行内标签（列表、引用、表格格子里可以套块）。 */
        private static void closeInline(StringBuilder out, List<String> open, String next) {
            while (!open.isEmpty()) {
                String t = open.get(open.size() - 1);
                if (t.equals("li") || t.equals("blockquote") || t.equals("td") || t.equals("th") || t.equals("dd") || t.equals("figure") || t.equals("ul") || t.equals("ol")) {
                    if ((t.equals("ul") || t.equals("ol")) && !next.equals("ul") && !next.equals("ol")) { out.append("</").append(open.remove(open.size() - 1)).append('>'); continue; }
                    break;
                }
                out.append("</").append(open.remove(open.size() - 1)).append('>');
            }
        }
        private static void close(StringBuilder out, List<String> open, String name) {
            int at = open.lastIndexOf(name);
            if (at < 0) return;   // 没开过：丢掉这个关标签
            while (open.size() > at) out.append("</").append(open.remove(open.size() - 1)).append('>');
        }

        private static void text(StringBuilder out, String s, List<String> open) {
            String t = entities(s);
            boolean pre = open.contains("pre");
            if (!pre) t = t.replaceAll("[ \\t\\r\\n\\u000b\\f]+", " ");
            if (t.length() == 0) return;
            // 表格结构里直接出现的文字（不在格子里）丢掉空白
            if (!open.isEmpty()) {
                String top = open.get(open.size() - 1);
                if ((top.equals("table") || top.equals("tr") || top.equals("tbody") || top.equals("thead") || top.equals("ul") || top.equals("ol") || top.equals("dl")) && t.trim().length() == 0) return;
            }
            out.append(esc(t));
        }

        static Map<String, String> attrs(String s) {
            Map<String, String> m = new HashMap<String, String>();
            if (s == null) return m;
            Matcher a = ATTR.matcher(s);
            while (a.find()) {
                String v = a.group(2);
                if (v == null) v = "";
                else if (v.startsWith("\"") || v.startsWith("'")) v = v.substring(1, v.length() - 1);
                m.put(a.group(1).toLowerCase(Locale.US), entities(v));
            }
            return m;
        }

        private static final Map<String, Integer> ENT = new HashMap<String, Integer>();
        static {
            Object[] e = { "amp", 38, "lt", 60, "gt", 62, "quot", 34, "apos", 39, "nbsp", 160, "copy", 169, "reg", 174, "trade", 8482, "hellip", 8230,
                "mdash", 8212, "ndash", 8211, "lsquo", 8216, "rsquo", 8217, "ldquo", 8220, "rdquo", 8221, "laquo", 171, "raquo", 187, "bull", 8226,
                "middot", 183, "times", 215, "divide", 247, "deg", 176, "euro", 8364, "pound", 163, "yen", 165, "cent", 162, "sect", 167, "para", 182,
                "eacute", 233, "egrave", 232, "agrave", 224, "aacute", 225, "uuml", 252, "ouml", 246, "auml", 228, "szlig", 223, "ccedil", 231,
                "iacute", 237, "oacute", 243, "uacute", 250, "ntilde", 241, "Eacute", 201, "Uuml", 220, "Ouml", 214, "Auml", 196, "thinsp", 8201,
                "ensp", 8194, "emsp", 8195, "zwj", 8205, "zwnj", 8204, "shy", 173, "prime", 8242, "Prime", 8243, "larr", 8592, "rarr", 8594,
                "uarr", 8593, "darr", 8595, "le", 8804, "ge", 8805, "ne", 8800, "plusmn", 177, "frac12", 189, "frac14", 188, "frac34", 190, "iexcl", 161, "iquest", 191 };
            for (int i = 0; i < e.length; i += 2) ENT.put((String) e[i], (Integer) e[i + 1]);
        }
        private static final Pattern P_ENT = Pattern.compile("&(#[xX][0-9a-fA-F]{1,6}|#\\d{1,7}|[a-zA-Z][a-zA-Z0-9]{1,8});?");

        /** HTML 实体 → 字符（认识的）；不认识的原样留着（之后整体转义，显示成 &amp;xxx;）。 */
        static String entities(String s) {
            if (s.indexOf('&') < 0) return s;
            Matcher m = P_ENT.matcher(s);
            StringBuffer b = new StringBuffer();
            while (m.find()) {
                String g = m.group(1);
                int cp = -1;
                try {
                    if (g.startsWith("#x") || g.startsWith("#X")) cp = Integer.parseInt(g.substring(2), 16);
                    else if (g.startsWith("#")) cp = Integer.parseInt(g.substring(1));
                    else { Integer v = ENT.get(g); if (v != null) cp = v; }
                } catch (NumberFormatException ignored) { }
                String rep;
                if (cp == 160) rep = " ";
                else if (cp > 0 && cp <= 0x10ffff && Character.isValidCodePoint(cp) && !(cp >= 0xd800 && cp <= 0xdfff)) rep = new String(Character.toChars(cp));
                else rep = m.group();
                m.appendReplacement(b, Matcher.quoteReplacement(rep));
            }
            m.appendTail(b);
            return b.toString();
        }

        /** 网页里的纯文字（标题、摘要用）：去标签、解实体、合并空白。 */
        static String text(String html) {
            if (html == null) return "";
            String s = html.replaceAll("(?is)<!\\[CDATA\\[(.*?)\\]\\]>", "$1");
            s = s.replaceAll("(?is)<(script|style)\\b.*?</\\1\\s*>", " ").replaceAll("(?s)<[^>]*>", " ");
            return entities(s).replaceAll("[\\s\\u00a0]+", " ").trim();
        }

        /** 相对地址 → 绝对地址（RFC 3986 的简单情形够用：协议相对、根相对、目录相对、?、#）。 */
        static String resolve(String base, String href) {
            if (href == null) return "";
            href = href.trim();
            if (base == null || base.length() == 0 || href.matches("(?i)^[a-z][a-z0-9+.-]*:.*")) return href;
            try { return new java.net.URL(new java.net.URL(base), href).toString(); } catch (Exception e) { return href; }
        }
    }
}
