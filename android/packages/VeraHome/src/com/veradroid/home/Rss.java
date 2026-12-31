package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RSS / Atom 订阅转 EPUB（批 A2，对标 KOReader newsdownloader）。
 * <ul>
 * <li>订阅源列表（增删改、OPML 导入导出）存在 VeraHome 私有目录 rss/feeds.json。</li>
 * <li>抓取：每个源取 RSS 2.0 / RSS 1.0(RDF) / Atom；编码按 BOM → XML 声明 → HTTP charset → UTF-8 的顺序认（GBK、Big5 的老站也行）；
 *     CDATA、实体转义的 HTML、Atom 的 html / xhtml / text 三种内容都认；相对链接按文章地址 / xml:base 解析。</li>
 * <li>只收没收过的文章（按 guid / 链接记住最近 600 条）；每个源有新文章就打成一本 EPUB（{@link EpubWriter}），
 *     放进书库 Books/新闻/源名/，只留最近 N 期，旧的自动删。</li>
 * <li>全文：源里只有摘要（正文太短）时按链接抓网页，取 &lt;article&gt; 或“段落文字最多的那个块”。</li>
 * <li>图片可选：下载、交给 {@link Shrink}（Android 上缩到屏宽、转灰度、JPEG 压缩），单张 / 每期都限大小。</li>
 * <li>每个请求都有超时和大小上限；失败不弹窗，记在源的 lastError 和 rss.log 里。</li>
 * </ul>
 * 纯 Java，不 import android.*（tests-jvm 里用本机假 RSS 服务器测）。
 */
final class Rss {
    private Rss() { }

    static final int MAX_FEED = 4 << 20, MAX_PAGE = 3 << 20, MAX_IMAGE = 3 << 20, MAX_ISSUE_IMAGES = 25 << 20;
    static final int SEEN_KEEP = 600, PER_ARTICLE_IMAGES = 20;
    /** 正文少于这么多字就当“只有摘要”，开了全文抓取时去抓网页 */
    static final int SUMMARY_CHARS = 400;
    static final String NEWS_DIR = "新闻";

    // ------------------------------------------------------------------ 模型

    static final class Item {
        String title = "", link = "", id = "", author = "", html = "", base = "";
        long date;
        String key() { return id.length() > 0 ? id : link.length() > 0 ? link : title + "|" + date; }
    }

    static final class Feed {
        String title = "", link = "", base = "";
        final List<Item> items = new ArrayList<Item>();
    }

    static final class Sub {
        String id = "", url = "", title = "";
        boolean fullText, enabled = true;
        int maxItems = 20;
        long lastFetch, lastOk;
        String lastError = "";
        final LinkedHashSet<String> seen = new LinkedHashSet<String>();

        String label() { return title.length() > 0 ? title : url; }

        Map<String, Object> toJson() {
            return MiniJson.map("id", id, "url", url, "title", title, "fullText", fullText, "enabled", enabled, "maxItems", (long) maxItems,
                "lastFetch", lastFetch, "lastOk", lastOk, "lastError", lastError, "seen", new ArrayList<Object>(seen));
        }
        static Sub fromJson(Map<String, Object> m) {
            Sub s = new Sub();
            s.id = MiniJson.str(m, "id", ""); s.url = MiniJson.str(m, "url", ""); s.title = MiniJson.str(m, "title", "");
            s.fullText = MiniJson.bool(m, "fullText", false); s.enabled = MiniJson.bool(m, "enabled", true);
            s.maxItems = (int) Math.max(1, Math.min(100, MiniJson.num(m, "maxItems", 20)));
            s.lastFetch = MiniJson.num(m, "lastFetch", 0); s.lastOk = MiniJson.num(m, "lastOk", 0);
            s.lastError = MiniJson.str(m, "lastError", "");
            s.seen.addAll(MiniJson.strings(m.get("seen")));
            return s;
        }
    }

    /** 全局设置（和订阅一起存）。schedule：0 关，1 每天一次（有网时），2 只在充电且有网时（大约每天一次）。 */
    static final class Settings {
        int keep = 7, schedule = 0;
        boolean images = true;
        int imageWidth = 1072;
        Map<String, Object> toJson() { return MiniJson.map("keep", (long) keep, "schedule", (long) schedule, "images", images, "imageWidth", (long) imageWidth); }
        static Settings fromJson(Map<String, Object> m) {
            Settings s = new Settings();
            if (m == null) return s;
            s.keep = (int) Math.max(1, Math.min(60, MiniJson.num(m, "keep", 7)));
            s.schedule = (int) Math.max(0, Math.min(2, MiniJson.num(m, "schedule", 0)));
            s.images = MiniJson.bool(m, "images", true);
            s.imageWidth = (int) Math.max(300, Math.min(2000, MiniJson.num(m, "imageWidth", 1072)));
            return s;
        }
    }

    /** 订阅列表 + 设置：dir/feeds.json（600），日志 dir/rss.log。 */
    static final class Store {
        final File dir;
        final List<Sub> subs = new ArrayList<Sub>();
        Settings settings = new Settings();
        Store(File dir) { this.dir = dir; load(); }

        synchronized void load() {
            subs.clear();
            File f = new File(dir, "feeds.json");
            try {
                if (!f.isFile()) return;
                Map<String, Object> m = MiniJson.obj(MiniJson.parse(new String(CalibreLink.readFile(f, 8 << 20), "UTF-8")));
                settings = Settings.fromJson(MiniJson.obj(m.get("settings")));
                List<Object> a = MiniJson.arr(m.get("feeds"));
                if (a != null) for (Object o : a) { Map<String, Object> sm = MiniJson.obj(o); if (sm != null) subs.add(Sub.fromJson(sm)); }
            } catch (Exception ignored) { }
        }

        synchronized void save() throws IOException {
            dir.mkdirs();
            List<Object> a = new ArrayList<Object>();
            for (Sub s : subs) a.add(s.toJson());
            File f = new File(dir, "feeds.json"), tmp = new File(dir, "feeds.json.tmp");
            FileOutputStream o = new FileOutputStream(tmp);
            try { o.write(MiniJson.write(MiniJson.map("settings", settings.toJson(), "feeds", a)).getBytes("UTF-8")); } finally { o.close(); }
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw new IOException("订阅列表存不下"); }
        }

        synchronized Sub get(String id) { for (Sub s : subs) if (s.id.equals(id)) return s; return null; }

        synchronized Sub byUrl(String url) { for (Sub s : subs) if (s.url.equalsIgnoreCase(url)) return s; return null; }

        /** 加一个源；同地址的已经有了就返回那个。 */
        synchronized Sub add(String url, String title) {
            Sub old = byUrl(url);
            if (old != null) { if (old.title.length() == 0 && title != null) old.title = title; return old; }
            Sub s = new Sub();
            s.id = Long.toString(System.currentTimeMillis(), 36) + Integer.toString(subs.size(), 36) + Integer.toString((int) (Math.random() * 1296), 36);
            s.url = url.trim();
            s.title = title == null ? "" : title.trim();
            subs.add(s);
            return s;
        }

        synchronized void remove(String id) { Sub s = get(id); if (s != null) subs.remove(s); }

        synchronized List<Sub> snapshot() { return new ArrayList<Sub>(subs); }

        void log(String line) {
            try {
                dir.mkdirs();
                File f = new File(dir, "rss.log");
                if (f.length() > 64 * 1024) {   // 只留后一半
                    byte[] b = CalibreLink.readFile(f, 1 << 20);
                    FileOutputStream o = new FileOutputStream(f);
                    try { o.write(b, b.length / 2, b.length - b.length / 2); } finally { o.close(); }
                }
                FileOutputStream o = new FileOutputStream(f, true);
                try { o.write((new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date()) + " " + line + "\n").getBytes("UTF-8")); } finally { o.close(); }
            } catch (IOException ignored) { }
        }
    }

    static String validUrl(String u) {
        if (u == null) return null;
        u = u.trim();
        if (u.startsWith("feed://")) u = "http://" + u.substring(7);
        if (!u.matches("(?i)^https?://[^\\s/]+.*")) return null;
        return u;
    }

    // ------------------------------------------------------------------ 编码

    private static final Pattern XML_ENC = Pattern.compile("^\\s*<\\?xml[^>]*?encoding\\s*=\\s*[\"']([A-Za-z0-9._:\\-]+)[\"']");
    private static final Pattern META_CS = Pattern.compile("(?i)<meta[^>]+charset\\s*=\\s*[\"']?([A-Za-z0-9._:\\-]+)");

    /** 字节 → 文字：BOM、XML 声明 / HTML meta 里的编码、HTTP 头的 charset，都没有用 UTF-8（UTF-8 不合法时退回 GB18030）。 */
    static String decode(byte[] b, String httpCharset) {
        if (b.length >= 3 && (b[0] & 0xff) == 0xef && (b[1] & 0xff) == 0xbb && (b[2] & 0xff) == 0xbf) return str(b, 3, "UTF-8");
        if (b.length >= 2 && (b[0] & 0xff) == 0xfe && (b[1] & 0xff) == 0xff) return str(b, 2, "UTF-16BE");
        if (b.length >= 2 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xfe) return str(b, 2, "UTF-16LE");
        String head = new String(b, 0, Math.min(b.length, 2048), Charset.forName("ISO-8859-1"));
        Matcher m = XML_ENC.matcher(head);
        String cs = m.find() ? m.group(1) : null;
        if (cs == null) { Matcher h = META_CS.matcher(head); if (h.find()) cs = h.group(1); }
        if (cs == null) cs = httpCharset;
        if (cs != null) {
            cs = cs.trim();
            if (cs.equalsIgnoreCase("gb2312") || cs.equalsIgnoreCase("gbk") || cs.equalsIgnoreCase("x-gbk")) cs = "GB18030";
            try { if (Charset.isSupported(cs)) return str(b, 0, cs); } catch (Exception ignored) { }
        }
        if (utf8ok(b)) return str(b, 0, "UTF-8");
        return str(b, 0, "GB18030");
    }

    private static String str(byte[] b, int off, String cs) {
        try { return new String(b, off, b.length - off, cs); } catch (Exception e) { return new String(b, off, b.length - off, Charset.forName("UTF-8")); }
    }

    static boolean utf8ok(byte[] b) {
        int i = 0, n = b.length;
        while (i < n) {
            int c = b[i] & 0xff;
            int k = c < 0x80 ? 0 : (c & 0xe0) == 0xc0 ? 1 : (c & 0xf0) == 0xe0 ? 2 : (c & 0xf8) == 0xf0 ? 3 : -1;
            if (k < 0) return false;
            if (i + k >= n) return i + k == n ? false : true;
            for (int j = 1; j <= k; j++) if ((b[i + j] & 0xc0) != 0x80) return false;
            i += k + 1;
        }
        return true;
    }

    static String charsetOf(String contentType) {
        if (contentType == null) return null;
        Matcher m = Pattern.compile("(?i)charset\\s*=\\s*\"?([A-Za-z0-9._:\\-]+)").matcher(contentType);
        return m.find() ? m.group(1) : null;
    }

    // ------------------------------------------------------------------ 解析

    private static final Pattern P_ITEM = Pattern.compile("(?is)<((?:\\w+:)?(?:item|entry))\\b([^>]*)>(.*?)</\\1\\s*>");

    /** 解析 RSS 2.0 / RSS 1.0 (RDF) / Atom。不是订阅源抛 IOException。 */
    static Feed parse(String xml, String feedUrl) throws IOException {
        int first = firstTag(xml);
        if (first < 0) throw new IOException("不是 RSS / Atom 订阅源");
        String root = xml.substring(first, Math.min(xml.length(), first + 400)).toLowerCase(Locale.US);
        boolean atom = root.matches("(?s)^<(\\w+:)?feed\\b.*");
        if (!atom && !root.matches("(?s)^<(\\w+:)?(rss|rdf)\\b.*")) {
            if (root.startsWith("<html") || root.startsWith("<!doctype")) throw new IOException("这是网页，不是订阅源（找找页面上的 RSS 链接）");
            throw new IOException("不是 RSS / Atom 订阅源");
        }
        Feed f = new Feed();
        String head = xml;
        Matcher fi = P_ITEM.matcher(xml);
        if (fi.find()) head = xml.substring(0, fi.start());
        f.base = feedUrl;
        String xb = attrOf(xml.substring(first, Math.min(xml.length(), xml.indexOf('>', first) + 1)), "xml:base");
        if (xb != null) f.base = EpubWriter.Clean.resolve(feedUrl, xb);
        f.title = title(field(head, "title"));
        f.link = atom ? atomLink(head, f.base) : EpubWriter.Clean.resolve(f.base, EpubWriter.Clean.text(field(head, "link")));
        Matcher m = P_ITEM.matcher(xml);
        while (m.find()) {
            String body = m.group(3);
            Item it = new Item();
            it.base = f.base;
            String ib = attrOf("<x" + m.group(2) + ">", "xml:base");
            if (ib != null) it.base = EpubWriter.Clean.resolve(f.base, ib);
            it.title = title(field(body, "title"));
            if (atom) {
                it.link = atomLink(body, it.base);
                it.id = EpubWriter.Clean.text(field(body, "id"));
                it.date = date(EpubWriter.Clean.text(first(field(body, "published"), field(body, "updated"), field(body, "issued"), field(body, "modified"))));
                String a = field(body, "author");
                it.author = EpubWriter.Clean.text(a.contains("<") ? first(field(a, "name"), a) : a);
                it.html = atomContent(body, "content");
                if (EpubWriter.Clean.text(it.html).length() == 0) it.html = atomContent(body, "summary");
            } else {
                it.link = EpubWriter.Clean.resolve(it.base, EpubWriter.Clean.text(field(body, "link")));
                String about = attrOf("<x" + m.group(2) + ">", "rdf:about");
                if (it.link.length() == 0 && about != null) it.link = about;
                String guid = EpubWriter.Clean.text(field(body, "guid"));
                it.id = guid;
                if (it.link.length() == 0 && guid.matches("(?i)^https?://.*")) it.link = guid;
                it.date = date(EpubWriter.Clean.text(first(field(body, "pubDate"), field(body, "dc:date"), field(body, "date"))));
                it.author = EpubWriter.Clean.text(first(field(body, "dc:creator"), field(body, "author"), field(body, "creator")));
                it.html = htmlField(body, "content:encoded");
                if (EpubWriter.Clean.text(it.html).length() == 0) it.html = htmlField(body, "description");
            }
            if (it.link.length() > 0) it.base = it.link.matches("(?i)^https?://.*") ? it.link : it.base;
            if (it.title.length() == 0) { String t = EpubWriter.Clean.text(it.html); it.title = t.length() > 40 ? t.substring(0, 40) + "…" : t; }
            f.items.add(it);
        }
        if (f.title.length() == 0) f.title = MiniHttp.hostOf(feedUrl);
        return f;
    }

    /** 标题：去标签、解实体；常见的“转义了两次”（Atom type="html" 的 &amp;amp;lt;）再解一次实体（不再去标签：解出来的 &lt;x&gt; 是字面）。 */
    static String title(String raw) {
        String t = EpubWriter.Clean.text(raw);
        if (t.matches("(?s).*&(#\\d+|#[xX][0-9a-fA-F]+|[a-zA-Z]{2,8});.*")) t = EpubWriter.Clean.entities(t);
        return t;
    }

    private static int firstTag(String s) {
        int i = 0;
        while (true) {
            i = s.indexOf('<', i);
            if (i < 0 || i + 1 >= s.length()) return -1;
            char c = s.charAt(i + 1);
            if (c == '?' || c == '!') {
                if (s.startsWith("<!--", i)) { int e = s.indexOf("-->", i); if (e < 0) return -1; i = e + 3; }
                else { int e = s.indexOf('>', i); if (e < 0) return -1; i = e + 1; }
                continue;
            }
            return i;
        }
    }

    private static String first(String... s) { for (String x : s) if (x != null && x.trim().length() > 0) return x; return ""; }

    /** 子元素的原始内容（含 CDATA 标记、实体）；qname 可带前缀（content:encoded），不带前缀时也匹配任意前缀。 */
    static String field(String xml, String qname) {
        Matcher m = tagPattern(qname).matcher(xml);
        return m.find() && m.group(4) != null ? m.group(4) : "";
    }

    private static final Map<String, Pattern> PATS = new HashMap<String, Pattern>();
    private static synchronized Pattern tagPattern(String qname) {
        Pattern p = PATS.get(qname);
        if (p != null) return p;
        String q = qname.contains(":") ? Pattern.quote(qname) : "(?:\\w+:)?" + Pattern.quote(qname);
        // 组：1/2 = 自闭合 &lt;x/&gt; 的名字和属性，3 = 名字，4 = 内容
        p = Pattern.compile("(?is)<(" + q + ")\\b([^>]*?)/>|<(" + q + ")\\b[^>]*>(.*?)</\\3\\s*>");
        PATS.put(qname, p);
        return p;
    }

    static String fieldAttrs(String xml, String qname) {
        Matcher m = Pattern.compile("(?is)<(?:\\w+:)?" + Pattern.quote(qname) + "\\b([^>]*)>").matcher(xml);
        return m.find() ? m.group(1) : null;
    }

    /** 字段 → HTML：CDATA 里的原样（就是 HTML），外面的按实体解码一次（RSS 常把 HTML 转义成 &lt;p&gt;）。 */
    static String htmlField(String xml, String qname) {
        Matcher m = tagPattern(qname).matcher(xml);
        if (!m.find()) return "";
        String raw = m.group(4) == null ? "" : m.group(4);
        return unCdata(raw);
    }

    static String unCdata(String raw) {
        StringBuilder b = new StringBuilder();
        int i = 0;
        while (true) {
            int s = raw.indexOf("<![CDATA[", i);
            if (s < 0) { b.append(EpubWriter.Clean.entities(raw.substring(i))); break; }
            b.append(EpubWriter.Clean.entities(raw.substring(i, s)));
            int e = raw.indexOf("]]>", s + 9);
            if (e < 0) { b.append(raw.substring(s + 9)); break; }
            b.append(raw, s + 9, e);
            i = e + 3;
        }
        return b.toString();
    }

    private static String atomContent(String body, String name) {
        Matcher m = Pattern.compile("(?is)<(?:\\w+:)?" + name + "\\b([^>]*)>(.*?)</(?:\\w+:)?" + name + "\\s*>").matcher(body);
        if (!m.find()) return "";
        String type = attrOf("<x" + m.group(1) + ">", "type");
        String raw = m.group(2);
        if (type != null && type.toLowerCase(Locale.US).contains("xhtml")) return raw.replaceAll("(?is)^\\s*<(?:\\w+:)?div\\b[^>]*>(.*)</(?:\\w+:)?div>\\s*$", "$1").replaceAll("<(/?)\\w+:", "<$1");
        String v = unCdata(raw);
        if (type == null || type.equalsIgnoreCase("text")) {
            if (raw.contains("<![CDATA[") && v.matches("(?s).*<[a-zA-Z][^>]*>.*")) return v;   // 好多源 type 不写还塞 HTML
            if (type == null && v.matches("(?s).*</?(p|br|div|img|a)\\b.*")) return v;
            return "<p>" + EpubWriter.esc(v).replace("\n\n", "</p><p>") + "</p>";
        }
        return v;
    }

    private static String atomLink(String xml, String base) {
        Matcher m = Pattern.compile("(?is)<(?:\\w+:)?link\\b([^>]*)/?>").matcher(xml);
        String any = null;
        while (m.find()) {
            String a = "<x" + m.group(1) + ">";
            String href = attrOf(a, "href"), rel = attrOf(a, "rel");
            if (href == null) continue;
            if (rel == null || rel.equals("alternate")) return EpubWriter.Clean.resolve(base, href);
            if (any == null && !rel.equals("self") && !rel.equals("enclosure")) any = href;
        }
        return any == null ? "" : EpubWriter.Clean.resolve(base, any);
    }

    static String attrOf(String tag, String name) {
        Matcher m = Pattern.compile("(?is)\\s" + Pattern.quote(name) + "\\s*=\\s*(\"([^\"]*)\"|'([^']*)')").matcher(tag);
        if (!m.find()) return null;
        return EpubWriter.Clean.entities(m.group(2) != null ? m.group(2) : m.group(3));
    }

    private static final String[] DATE_FMT = { "d MMM yyyy HH:mm:ss Z", "d MMM yyyy HH:mm:ss z", "d MMM yyyy HH:mm Z", "d MMM yyyy HH:mm z", "d MMM yyyy", "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd'T'HH:mmXXX", "yyyy-MM-dd" };

    /** RFC 822 / ISO 8601 的各种写法 → 毫秒；认不出 0。 */
    static long date(String s) {
        if (s == null) return 0;
        s = s.trim().replaceAll("\\s+", " ");
        if (s.length() == 0) return 0;
        // 小数秒超过 3 位（.123456）、+0800 这种 ISO 时区、UT/GMT 后缀
        s = s.replaceAll("^[A-Za-z]{2,9},?\\s+(?=\\d)", "");   // 星期几常写错（严格解析会失败），直接去掉
        s = s.replaceAll("(T\\d\\d:\\d\\d:\\d\\d)\\.(\\d{3})\\d+", "$1.$2").replaceAll("(T\\d\\d:\\d\\d(:\\d\\d(\\.\\d+)?)?)([+-]\\d\\d)(\\d\\d)$", "$1$4:$5")
            .replaceAll(" UT$", " GMT").replaceAll("(T\\d\\d:\\d\\d:\\d\\d(\\.\\d+)?)z$", "$1Z");
        Matcher fr = Pattern.compile("(T\\d\\d:\\d\\d:\\d\\d)\\.(\\d{1,2})(?=[+-]|Z|$)").matcher(s);
        if (fr.find()) s = s.substring(0, fr.start()) + fr.group(1) + "." + (fr.group(2) + "00").substring(0, 3) + s.substring(fr.end());
        for (String f : DATE_FMT) {
            SimpleDateFormat d = new SimpleDateFormat(f, Locale.US);
            d.setTimeZone(TimeZone.getTimeZone("UTC"));
            d.setLenient(false);
            String t = s;
            if (f.endsWith("XXX") && t.endsWith("Z")) t = t.substring(0, t.length() - 1) + "+00:00";
            ParsePosition pp = new ParsePosition(0);
            Date r = d.parse(t, pp);
            if (r != null && pp.getIndex() == t.length()) return r.getTime();
        }
        return 0;
    }

    // ------------------------------------------------------------------ OPML

    static final class Outline { String title = "", url = ""; }

    static List<Outline> parseOpml(String xml) {
        List<Outline> r = new ArrayList<Outline>();
        Matcher m = Pattern.compile("(?is)<outline\\b([^>]*)>").matcher(xml);
        while (m.find()) {
            String a = "<x" + m.group(1) + ">";
            String url = attrOf(a, "xmlUrl");
            if (url == null) url = attrOf(a, "xmlurl");
            if (url == null || validUrl(url) == null) continue;
            Outline o = new Outline();
            o.url = validUrl(url);
            String t = attrOf(a, "title");
            if (t == null || t.length() == 0) t = attrOf(a, "text");
            o.title = t == null ? "" : t.trim();
            r.add(o);
        }
        return r;
    }

    static String toOpml(List<Sub> subs) {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<opml version=\"2.0\">\n<head><title>VeraDroid RSS</title><dateCreated>")
            .append(EpubWriter.esc(new SimpleDateFormat("EEE, d MMM yyyy HH:mm:ss Z", Locale.US).format(new Date()))).append("</dateCreated></head>\n<body>\n");
        for (Sub s : subs) {
            String t = EpubWriter.esc(s.label());
            b.append("<outline type=\"rss\" text=\"").append(t).append("\" title=\"").append(t).append("\" xmlUrl=\"").append(EpubWriter.esc(s.url)).append("\"");
            if (s.fullText) b.append(" vdFullText=\"1\"");
            b.append("/>\n");
        }
        b.append("</body>\n</opml>\n");
        return b.toString();
    }

    // ------------------------------------------------------------------ 全文提取

    private static final Pattern P_TAG = Pattern.compile("<(/?)([a-zA-Z][a-zA-Z0-9]*)\\b[^>]*?(/?)>|<!--.*?-->", Pattern.DOTALL);
    private static final Set<String> CONTAINERS = new java.util.HashSet<String>(Arrays.asList("div", "section", "article", "main", "td", "body"));
    private static final Pattern NOISE = Pattern.compile("(?i)(comment|footer|sidebar|related|share|social|advert|promo|nav|menu|breadcrumb|subscribe)");

    /**
     * 网页正文：有 &lt;article&gt; 用最长的那个；没有就找“直接段落文字最多”的块（div / section / main / td），
     * class/id 像评论、侧栏、分享的块打折。返回那个块的 HTML，没找到返回 null。
     */
    static String extract(String html) {
        if (html == null) return null;
        String h = html.replaceAll("(?is)<(script|style|noscript|svg|form|iframe)\\b.*?</\\1\\s*>", " ");
        // article 标签
        Matcher am = Pattern.compile("(?is)<article\\b[^>]*>(.*?)</article\\s*>").matcher(h);
        String bestA = null;
        while (am.find()) if (bestA == null || textLen(am.group(1)) > textLen(bestA)) bestA = am.group(1);
        if (bestA != null && textLen(bestA) >= 200) return bestA;
        // 段落密度
        final class Box { String tag; int start, innerStart, end = -1; double score; boolean noisy; Box parent; }
        List<Box> all = new ArrayList<Box>();
        List<Box> stack = new ArrayList<Box>();
        int pStart = -1;
        Matcher m = P_TAG.matcher(h);
        while (m.find()) {
            if (m.group(2) == null) continue;
            String t = m.group(2).toLowerCase(Locale.US);
            boolean close = m.group(1).length() > 0;
            if (t.equals("p") || t.equals("pre") || t.equals("blockquote")) {
                if (!close) pStart = m.end();
                else if (pStart >= 0) {
                    int len = textLen(h.substring(pStart, m.start()));
                    pStart = -1;
                    if (!stack.isEmpty() && len > 0) {
                        Box b = stack.get(stack.size() - 1);
                        b.score += len;
                        if (b.parent != null) b.parent.score += len / 2.0;   // 父块也沾光，正文常被包两层
                    }
                }
                continue;
            }
            if (!CONTAINERS.contains(t) || m.group(3).length() > 0) continue;
            if (!close) {
                Box b = new Box();
                b.tag = t; b.start = m.start(); b.innerStart = m.end();
                b.noisy = NOISE.matcher(m.group()).find() && !m.group().matches("(?is).*(content|article|post|entry|main|body|text).*");
                b.parent = stack.isEmpty() ? null : stack.get(stack.size() - 1);
                stack.add(b); all.add(b);
            } else {
                for (int i = stack.size() - 1; i >= 0; i--) {
                    if (stack.get(i).tag.equals(t)) {
                        while (stack.size() > i) { Box b = stack.remove(stack.size() - 1); b.end = m.start(); }
                        break;
                    }
                }
            }
        }
        for (Box b : stack) b.end = h.length();
        Box best = null;
        for (Box b : all) {
            if (b.end < 0 || b.tag.equals("body")) continue;
            double s = b.noisy ? b.score * 0.2 : b.score;
            if (best == null || s > (best.noisy ? best.score * 0.2 : best.score)) best = b;
        }
        if (best != null && best.score >= 150) return h.substring(best.innerStart, best.end);
        if (bestA != null && textLen(bestA) > 0) return bestA;
        return null;
    }

    static int textLen(String html) { return EpubWriter.Clean.text(html).length(); }

    // ------------------------------------------------------------------ 网络

    static final class Got { byte[] body; String type = "", url = ""; }

    /** 网络（测试里可换成假的）。max = 最多读多少字节，超过就报错。 */
    interface Net { Got get(String url, int max, int timeoutMs) throws IOException; }

    static final Net HTTP = new Net() {
        @Override public Got get(String url, int max, final int timeoutMs) throws IOException {
            Map<String, String> h = new LinkedHashMap<String, String>();
            h.put("Accept", "application/rss+xml, application/atom+xml, application/xml;q=0.9, text/html;q=0.8, image/*;q=0.8, */*;q=0.5");
            MiniHttp.Response r;
            MiniHttp.threadTimeouts.set(new int[] { timeoutMs, timeoutMs });
            try { r = MiniHttp.request("GET", url, h, null, null); }
            finally { MiniHttp.threadTimeouts.remove(); }
            final MiniHttp.Response fr = r;
            // 总时长也限住：慢慢滴数据的服务器（每次都不超读超时）到点直接断开
            Thread dog = new Thread(new Runnable() { @Override public void run() {
                try { Thread.sleep(timeoutMs * 3L); fr.close(); } catch (InterruptedException ignored) { }
            } }, "RssDeadline");
            dog.setDaemon(true);
            dog.start();
            try {
                if (r.code >= 400) throw new IOException("HTTP " + r.code);
                if (r.contentLength() > max) throw new IOException("太大（" + r.contentLength() / 1024 + " KB）");
                Got g = new Got();
                g.body = MiniHttp.readAll(r.body, max);
                g.type = r.header("content-type") == null ? "" : r.header("content-type");
                g.url = r.url == null ? url : r.url;
                return g;
            } finally { dog.interrupt(); r.close(); }
        }
    };

    /** 图片缩小 / 转灰度（Android 用 Bitmap 实现）；返回 {数据, mime}，处理不了返回 null（这张图就不要了）。 */
    interface Shrink { Object[] shrink(byte[] img, int maxWidth); }

    /** 不处理，只认常见格式（JVM 测试用）。 */
    static final Shrink AS_IS = new Shrink() {
        @Override public Object[] shrink(byte[] b, int w) {
            String mime = sniff(b);
            return mime == null ? null : new Object[] { b, mime };
        }
    };

    static String sniff(byte[] b) {
        if (b == null || b.length < 4) return null;
        if ((b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8) return "image/jpeg";
        if ((b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F') return "image/gif";
        if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "image/webp";
        return null;
    }

    // ------------------------------------------------------------------ 抓取 → EPUB

    static final class Result {
        String feed = "", error = "";
        int items;
        File file;
        @Override public String toString() { return feed + ": " + (error.length() > 0 ? error : items + " → " + (file == null ? "-" : file.getName())); }
    }

    /** 进度回调（可空）。 */
    interface Progress { void step(String feed, int done, int total); }

    static final class Fetcher {
        final Store store; final File booksRoot; final Net net; final Shrink shrink;
        int feedTimeoutMs = 20000, pageTimeoutMs = 15000, imageTimeoutMs = 15000;
        long now = 0;   // 测试里固定时间
        /** 文章里的图片 / 全文链接可以指向本机（127.x、localhost）吗：默认不行（别让订阅源里的地址去碰本机的传书服务），测试里打开。 */
        boolean allowLocal;
        volatile boolean cancel;
        Fetcher(Store store, File booksRoot, Net net, Shrink shrink) { this.store = store; this.booksRoot = booksRoot; this.net = net; this.shrink = shrink; }

        long now() { return now > 0 ? now : System.currentTimeMillis(); }

        /** 抓全部启用的源。每个源单独成败，一个失败不影响别的。 */
        List<Result> fetchAll(Progress p) {
            List<Result> rs = new ArrayList<Result>();
            List<Sub> subs = store.snapshot();
            int i = 0;
            for (Sub s : subs) {
                if (cancel) break;
                if (p != null) p.step(s.label(), i, subs.size());
                i++;
                if (!s.enabled) continue;
                rs.add(fetch(s));
            }
            try { store.save(); } catch (IOException ignored) { }
            return rs;
        }

        Result fetch(Sub s) {
            Result r = new Result();
            r.feed = s.label();
            s.lastFetch = now();
            try {
                Got g = net.get(s.url, MAX_FEED, feedTimeoutMs);
                Feed f = parse(decode(g.body, charsetOf(g.type)), g.url.length() > 0 ? g.url : s.url);
                if (s.title.length() == 0 && f.title.length() > 0) s.title = f.title;
                r.feed = s.label();
                List<Item> fresh = new ArrayList<Item>();
                for (Item it : f.items) if (!s.seen.contains(it.key())) fresh.add(it);
                // 新的在前（有日期按日期，没有按源里的顺序）
                final List<Item> order = f.items;
                Collections.sort(fresh, new Comparator<Item>() { @Override public int compare(Item a, Item b) {
                    if (a.date != 0 && b.date != 0 && a.date != b.date) return a.date > b.date ? -1 : 1;
                    return order.indexOf(a) - order.indexOf(b);
                } });
                if (fresh.size() > s.maxItems) fresh = new ArrayList<Item>(fresh.subList(0, s.maxItems));
                if (!fresh.isEmpty()) {
                    r.file = build(s, f, fresh);
                    r.items = fresh.size();
                }
                for (Item it : f.items) s.seen.add(it.key());
                while (s.seen.size() > SEEN_KEEP) { String x = s.seen.iterator().next(); s.seen.remove(x); }
                s.lastOk = now();
                s.lastError = "";
                if (r.file != null) prune(s);
                store.log("ok " + s.url + " new=" + r.items + (r.file != null ? " → " + r.file.getName() : ""));
            } catch (Throwable t) {
                r.error = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                s.lastError = r.error;
                store.log("fail " + s.url + " " + r.error);
            }
            return r;
        }

        File dirFor(Sub s) { return new File(new File(booksRoot, NEWS_DIR), safeName(s.label())); }

        File build(Sub s, Feed f, List<Item> items) throws IOException {
            long t = now();
            String day = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(t));
            String stamp = new SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US).format(new Date(t));
            EpubWriter w = new EpubWriter(s.label() + " · " + day, s.label(), guessLang(f, items), "urn:vd-rss:" + s.id + ":" + t);
            w.date = t;
            w.subject = NEWS_DIR;
            w.subtitle = items.size() + " · " + MiniHttp.hostOf(s.url);
            final long[] imgBytes = { 0 };
            final Map<String, String> done = new HashMap<String, String>();
            final EpubWriter fw = w;
            final boolean wantImg = store.settings.images;
            final int width = store.settings.imageWidth;
            for (Item it : items) {
                if (cancel) throw new IOException("取消了");
                String html = it.html;
                String base = it.base;
                if (s.fullText && EpubWriter.Clean.text(html).length() < SUMMARY_CHARS && it.link.matches("(?i)^https?://.*") && (allowLocal || !local(it.link))) {
                    try {
                        Got g = net.get(it.link, MAX_PAGE, pageTimeoutMs);
                        String page = decode(g.body, charsetOf(g.type));
                        String body = extract(page);
                        if (body != null && textLen(body) > EpubWriter.Clean.text(html).length()) { html = body; base = g.url.length() > 0 ? g.url : it.link; }
                    } catch (Throwable e) { store.log("page " + it.link + " " + e.getMessage()); }
                }
                final int[] count = { 0 };
                String body = EpubWriter.Clean.xhtml(html, base, !wantImg ? null : new EpubWriter.Images() {
                    @Override public String put(String src, String alt) {
                        if (done.containsKey(src)) return done.get(src);
                        if (count[0] >= PER_ARTICLE_IMAGES || imgBytes[0] > MAX_ISSUE_IMAGES || !src.matches("(?i)^https?://.*") || (!allowLocal && local(src))) return null;
                        count[0]++;
                        try {
                            Got g = net.get(src, MAX_IMAGE, imageTimeoutMs);
                            Object[] sh = shrink.shrink(g.body, width);
                            if (sh == null) return null;
                            byte[] d = (byte[]) sh[0];
                            if (imgBytes[0] + d.length > MAX_ISSUE_IMAGES) return null;
                            imgBytes[0] += d.length;
                            String href = fw.image(d, (String) sh[1]);
                            done.put(src, href);
                            return href;
                        } catch (Throwable e) { store.log("img " + src + " " + e.getMessage()); return null; }
                    }
                });
                if (body.length() == 0 && it.link.length() > 0) body = "<p>" + EpubWriter.esc(it.link) + "</p>";
                StringBuilder meta = new StringBuilder();
                if (it.author.length() > 0) meta.append(it.author);
                if (it.date > 0) { if (meta.length() > 0) meta.append(" · "); meta.append(new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(it.date))); }
                if (it.link.length() > 0) { if (meta.length() > 0) meta.append(" · "); meta.append(it.link); }
                w.chapter(it.title, body, meta.toString());
            }
            File dir = dirFor(s);
            dir.mkdirs();
            File out = new File(dir, safeName(s.label()) + " " + stamp + ".epub");
            for (int i = 2; out.exists(); i++) out = new File(dir, safeName(s.label()) + " " + stamp + "_" + i + ".epub");
            w.write(out);
            CalibreLink.shareTree(booksRoot, out);  // 新闻/源名/ 和书：别的阅读 App 也能打开
            return out;
        }

        /** 只留最近 keep 期（按文件名里的时间，也就是生成时间）。 */
        List<File> prune(Sub s) {
            List<File> gone = new ArrayList<File>();
            File[] fs = dirFor(s).listFiles();
            if (fs == null) return gone;
            List<File> eps = new ArrayList<File>();
            for (File f : fs) if (f.isFile() && f.getName().endsWith(".epub") && !f.getName().startsWith(".")) eps.add(f);
            // 按文件名里的时间（“源名 yyyy-MM-dd HHmm.epub”，同目录前缀相同）新→旧；不看 mtime（拷贝 / 同步会改）
            Collections.sort(eps, new Comparator<File>() { @Override public int compare(File a, File b) {
                int c = b.getName().compareTo(a.getName());
                if (c != 0) return c;
                return a.lastModified() == b.lastModified() ? 0 : a.lastModified() > b.lastModified() ? -1 : 1;
            } });
            for (int i = store.settings.keep; i < eps.size(); i++) if (eps.get(i).delete()) gone.add(eps.get(i));
            return gone;
        }
    }

    /** 本机地址（回环、未指定）。 */
    static boolean local(String url) {
        String h = MiniHttp.hostOf(url).toLowerCase(Locale.US);
        return h.length() == 0 || h.equals("localhost") || h.endsWith(".localhost") || h.startsWith("127.") || h.equals("0.0.0.0") || h.equals("::1") || h.equals("[::1]");
    }

    static String guessLang(Feed f, List<Item> items) {
        StringBuilder b = new StringBuilder(f.title);
        for (Item it : items) { b.append(it.title); if (b.length() > 400) break; }
        int cjk = 0, kana = 0;
        for (int i = 0; i < b.length(); i++) {
            char c = b.charAt(i);
            if (c >= 0x3040 && c <= 0x30ff) kana++;
            else if (c >= 0x4e00 && c <= 0x9fff) cjk++;
        }
        return kana > 2 ? "ja" : cjk > 2 ? "zh" : "en";
    }

    /** 文件夹 / 文件名：去掉 / \ : * ? " &lt; &gt; | 和控制字符，最长 60 字。 */
    static String safeName(String s) {
        String t = s == null ? "" : s.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f\\x7f]", " ").replaceAll("\\s+", " ").trim();
        while (t.startsWith(".")) t = t.substring(1);
        if (t.length() > 60) t = t.substring(0, 60).trim();
        return t.length() == 0 ? "RSS" : t;
    }

    static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int r;
        while ((r = in.read(b)) > 0) { o.write(b, 0, r); if (o.size() > max) throw new IOException("太大"); }
        return o.toByteArray();
    }
}
