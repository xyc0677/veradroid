package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 内置阅读器的 EPUB 解析（纯 Java，不用 Android 类：tests-jvm 里直接跑）。
 *
 * 章节（chapters）= 书脊（spine）里的每一个正文文件，分页、续读位置、书签都按“第几个文件 + 字符位置”记。
 * 目录（toc）是另一张表：每一条 = 标题 + 层级 + 落在哪个文件的哪个字。来源按顺序：
 * EPUB3 的 nav.xhtml / EPUB2 的 toc.ncx（嵌套的 navPoint、ol 记成层级，href 里的 #id 落到文件里的那个字）；
 * 书里没有目录、目录明显不全（正文里“第X章”的标题比目录多得多）时，按正文里的标题（h1~h6、class 带 title/chapter 的段落、
 * “第X章 / 第X卷 / 序章 / 番外……”开头的短行）生成，和 KOReader 用 NCX、没有就用标题的做法一样。
 *
 * 以前：最多只读书脊里的前 120 个文件、全书最多 600 万字，目录就是这些文件本身，标题先取 &lt;title&gt;（网文 EPUB 里每个文件都是书名），
 * 一个文件里有好几章的书只有一条目录。
 */
final class Epub {
    private Epub() { }

    static class Chapter {
        String title; String text; String entry;
        /** EPUB 里的 id → 在 text 里的位置；块级元素（p / li / aside……）的 id 还记下结束位置和标签名（注释正文用）。 */
        Map<String, int[]> ids = java.util.Collections.emptyMap();   // {起, 止(-1 = 不知道), 是不是注释元素 1/0, 是不是块 1/0, 是不是 h1~h6 1/0}
        List<Link> links = java.util.Collections.emptyList();
        /** 这个文件里的标题：{在 text 里的位置, 级别}；级别 1~6 = h1~h6，3 = class 带 title / chapter 的段落，PAT_* = “第X章”一类的短行。 */
        List<int[]> heads = java.util.Collections.emptyList();
        /** 正文里的插图：每张在 text 里占一个 IMG 字符（单独一行），翻到它时整页显示这张图（ReaderActivity）。 */
        List<Img> imgs = java.util.Collections.emptyList();
        /** R41 书里的样式：{起, 止, 种类} 三个一组（ST_BOLD / ST_ITALIC / ST_HEAD + 级别 / ST_CHAP），按起点排好；没有是 null。只记位置，text 一个字都不变。 */
        int[] styles;
        /** text 里 pos 处的插图；没有返回 null。 */
        Img imgAt(int pos) { for (Img g : imgs) if (g.pos == pos) return g; return null; }
    }
    /** 一张插图：pos = 在章节文字里的位置（那个字是 IMG），src = EPUB 里的文件名（已按章节文件的目录解析好）。 */
    static final class Img {
        final int pos; final String src;
        /** 夹在一行字中间的图（公式、分数、生僻字图）：跟着文字排，不单独占一页；在 text 里的字是 INL */
        final boolean inline;
        Img(int pos, String src) { this(pos, src, false); }
        Img(int pos, String src, boolean inline) { this.pos = pos; this.src = src; this.inline = inline; }
    }
    /** 行内图在正文里的占位字符（#288）。书里原有的这个字会被换成空格。 */
    static final char INL = '\uFFFB';
    /**
     * 章节文字（按对象本身，不按内容）→ 里面的行内图。阅读器排版时按位置找图。
     * 打开着的阅读页计数：每个阅读页打开时 inlineAcquire、关掉时 inlineRelease，最后一个关掉时清空。
     * 以前用 WeakHashMap（按内容比较）：整本重新解析后表里留的是先读的那一章的字符串，它被回收后整条没了，图全变成空框；
     * 也不能在打开新阅读页时清空：同时有两个阅读页（从桌面续读又开了一个）时会把前一个的表清掉。
     */
    private static final java.util.IdentityHashMap<String, List<Img>> INLINE = new java.util.IdentityHashMap<String, List<Img>>();
    private static int inlineUsers;
    static void inlineAcquire() { synchronized (INLINE) { inlineUsers++; } }
    static void inlineRelease() { synchronized (INLINE) { if (--inlineUsers <= 0) { inlineUsers = 0; INLINE.clear(); STYLES.clear(); } } }
    private static void inlinePut(String text, List<Img> l) { synchronized (INLINE) { INLINE.put(text, l); } }
    /**
     * R41：章节文字（按对象认）→ 它的样式（Chapter.styles）。排版（ReaderActivity.pageEnd / styled）只拿得到文字，按它查。
     * 只在有阅读页开着（inlineAcquire 过）时记：书库、笔记汇总这些地方也解析章节，不能一直攒着；最后一个阅读页关掉时和行内图一起清空。
     */
    private static final java.util.IdentityHashMap<String, int[]> STYLES = new java.util.IdentityHashMap<String, int[]>();
    static void stylePut(String text, int[] st) {
        if (text == null || st == null || st.length < 3) return;
        synchronized (INLINE) { if (inlineUsers > 0) STYLES.put(text, st); }
    }
    static int[] stylesOf(String text) {
        if (text == null) return null;
        synchronized (INLINE) { return STYLES.isEmpty() ? null : STYLES.get(text); }
    }
    /** 章节文字换成了 newText（截掉了后面一段）：行内图跟过去 */
    static void inlineRetext(String oldText, String newText) {
        synchronized (INLINE) {
            int[] st = STYLES.get(oldText);
            if (st != null) { int[] k = clipStyles(st, newText.length()); if (k != null) STYLES.put(newText, k); }
            List<Img> l = INLINE.get(oldText);
            if (l == null) return;
            List<Img> k = new ArrayList<Img>();
            for (Img g : l) if (g.pos < newText.length()) k.add(g);
            if (!k.isEmpty()) INLINE.put(newText, k);
        }
    }
    /** 样式种类（Chapter.styles 三元组的第三个）：粗体、斜体、h1~h6 标题（ST_HEAD + 级别）、章首标题（只有位置的标题：class 带 title 的段落、“第X章”一行、TXT 目录行）。 */
    static final int ST_BOLD = 1, ST_ITALIC = 2, ST_HEAD = 10, ST_CHAP = 20;
    /** 样式解析的版本：改了认哪些标签、怎么算范围就加一（进排版签名，分页缓存跟着失效）。 */
    static final int STYLE_VER = 2;
    /** 文字截短到 n 个字：超出的样式去掉、跨过的截短；一条不剩返回 null。 */
    static int[] clipStyles(int[] st, int n) {
        if (st == null) return null;
        int[] o = new int[st.length];
        int k = 0;
        for (int i = 0; i + 2 < st.length; i += 3) {
            int a = st[i], b = Math.min(st[i + 1], n);
            if (a >= n || b <= a) continue;
            o[k++] = a; o[k++] = b; o[k++] = st[i + 2];
        }
        return k == 0 ? null : k == o.length ? o : java.util.Arrays.copyOf(o, k);
    }
    /** text 里 pos 处的行内图；没有返回 null */
    static Img inlineAt(String text, int pos) {
        List<Img> l;
        synchronized (INLINE) { l = text == null ? null : INLINE.get(text); }
        if (l == null) return null;
        for (Img g : l) if (g.pos == pos) return g;
        return null;
    }
    /** text 里全部行内图（读尺寸时一次读完一章的） */
    static List<Img> inlineAll(String text) {
        List<Img> l;
        synchronized (INLINE) { l = text == null ? null : INLINE.get(text); }
        return l == null ? java.util.Collections.<Img>emptyList() : l;
    }
    /** 插图在正文里的占位字符（Unicode 的“对象替换字符”）。书里原有的这个字会被换成空格，所以它一定是插图。 */
    static final char IMG = '\uFFFC';
    /** 正文里的一个书内链接：text[start, end) 是链接文字，target = “章节文件#id” 或 “章节文件”。 */
    static final class Link {
        int start, end; String target; boolean noteref, back;
        /** 链接里是一张图（多看的注释号图标） */
        boolean img;
        /** 注释直接写在图片的 alt 里（QQ 阅读 / 微信读书的 &lt;img class="qqreader-footnote" alt="注释文字"&gt;、多看的同类写法）：弹出来就是它 */
        String inline;
    }

    /** 目录里的一条。chapter = chapters 里的下标，offset = 那个文件文字里的字符位置。 */
    static final class TocItem {
        final String title; final int depth, chapter, offset;
        TocItem(String title, int depth, int chapter, int offset) { this.title = title; this.depth = depth; this.chapter = chapter; this.offset = offset; }
        @Override public String toString() { return depth + "|" + chapter + ":" + offset + "|" + title; }
    }

    static final class Book {
        final List<Chapter> chapters = new ArrayList<Chapter>();
        final List<TocItem> toc = new ArrayList<TocItem>();
        /** 目录从哪来：nav / ncx / headings / files（调试和测试看） */
        String tocSource = "files";
        /** 书太大（超过 MAX_CHARS 字）后面没读进来 */
        boolean truncated;
        boolean metadataLimited;
    }

    /** 全书最多读多少字（UTF-16 字符）：1600 万字 ≈ 32 MB 内存。以前 600 万字、120 个文件。 */
    static final long MAX_CHARS = 16L * 1024 * 1024;
    /** 单个文件最多读多少字节（几章合在一个文件里的书一个文件就有几 MB）。以前 2 MB。 */
    static final int MAX_ENTRY = 8 * 1024 * 1024;

    static final int PAT_VOLUME = 10, PAT_CHAPTER = 11;

    // 正则都只编译一次（ART 上 String.replaceAll 每次都重新编译：1000 多个文件的书光编译正则就要十几秒）
    private static final Map<String, Pattern[]> ATTR = new HashMap<String, Pattern[]>();
    private static final Map<String, Pattern> CLOSE = new HashMap<String, Pattern>();
    private static final Pattern P_STRIP0 = Pattern.compile("(?is)<head[^>]*>.*?</head>");
    private static final Pattern P_STRIP1 = Pattern.compile("(?is)<script[^>]*>.*?</script>");
    private static final Pattern P_STRIP2 = Pattern.compile("(?is)<style[^>]*>.*?</style>");
    private static final Pattern P_COMMENT = Pattern.compile("(?s)<!--.*?-->");
    private static final Pattern P_RAW_NL = Pattern.compile("[\\r\\n]+");
    private static final Pattern P_STRIP3 = Pattern.compile("(?i)<br\\s*/?>");
    private static final Pattern P_STRIP4 = Pattern.compile("(?i)</p\\s*>");
    private static final Pattern P_STRIP5 = Pattern.compile("(?i)</div\\s*>");
    private static final Pattern P_STRIP6 = Pattern.compile("(?i)</h[1-6]\\s*>");
    private static final Pattern P_STRIP7 = Pattern.compile("(?i)<li[^>]*>");
    private static final Pattern P_STRIP8 = Pattern.compile("(?s)<[^>]+>");
    private static final Pattern P_STRIP9 = Pattern.compile("[ \\t\\x0B\\f]+");
    private static final Pattern P_STRIP10 = Pattern.compile("\\n[ \\t]+");
    private static final Pattern P_TRAIL_WS = Pattern.compile("[ \\t]+\\n");
    private static final Pattern P_STRIP11 = Pattern.compile("\\n{3,}");
    private static final Pattern P_ANYTAG = Pattern.compile("<[^>]+>");
    private static final Pattern P_SCHEME = Pattern.compile("(?i)^[a-z][a-z0-9+.-]*:.*");
    private static final Pattern P_HTMLEXT = Pattern.compile("(?i).*\\.(x?html?|htm)$");
    private static final Pattern P_NUMENT = Pattern.compile("&#([xX]?)([0-9a-fA-F]{1,7});");
    private static final Pattern P_ITEM = Pattern.compile("(?is)<(?:\\w+:)?item\\b[^>]*>");
    private static final Pattern P_SPINE = Pattern.compile("(?is)<(?:\\w+:)?spine\\b[^>]*>");
    private static final Pattern P_ITEMREF = Pattern.compile("(?is)<(?:\\w+:)?itemref\\b[^>]*>");

    private static String findOpf(ZipFile z) {
        String opf = null;
        String container = readEntry(z, "META-INF/container.xml");
        if (container != null) opf = attr(container, "rootfile", "full-path");
        if (opf == null) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (n.toLowerCase(Locale.US).endsWith(".opf")) { opf = n; break; }
            }
        }
        return opf;
    }

    static Book load(File f) throws Exception {
        ZipFile z = new ZipFile(f);
        try {
            String opf = findOpf(z);
            if (opf == null) throw new Exception("EPUB 缺少 OPF");
            String opfXml = readEntry(z, opf);
            if (opfXml == null) throw new Exception("EPUB 的 OPF 读不到");
            String base = opf.contains("/") ? opf.substring(0, opf.lastIndexOf('/') + 1) : "";

            Map<String, String> items = new HashMap<String, String>();
            String ncxHref = null, navHref = null;
            List<String> htmlItems = new ArrayList<String>();
            Matcher im = P_ITEM.matcher(opfXml);
            while (im.find()) {
                String tag = im.group();
                String id = attr(tag, "id"), href = attr(tag, "href");
                if (href == null) continue;
                if (id != null) items.put(id, href);
                String mt = String.valueOf(attr(tag, "media-type")).toLowerCase(Locale.US);
                String props = String.valueOf(attr(tag, "properties")).toLowerCase(Locale.US);
                if (mt.contains("dtbncx") && ncxHref == null) ncxHref = href;
                if ((" " + props + " ").contains(" nav ") && navHref == null) navHref = href;
                if (P_HTMLEXT.matcher(href).matches()) htmlItems.add(href);
            }
            Matcher spineTag = P_SPINE.matcher(opfXml);
            if (spineTag.find()) { String tocId = attr(spineTag.group(), "toc"); if (tocId != null && items.containsKey(tocId)) ncxHref = items.get(tocId); }
            List<String> order = new ArrayList<String>();
            Matcher sp = P_ITEMREF.matcher(opfXml);
            while (sp.find()) {
                String idref = attr(sp.group(), "idref");
                if (idref != null && items.containsKey(idref)) order.add(items.get(idref));
            }
            if (order.isEmpty()) order.addAll(htmlItems);
            String bookTitle = null;
            Matcher dt = Pattern.compile("(?is)<dc:title[^>]*>(.*?)</dc:title>").matcher(opfXml);
            if (dt.find()) bookTitle = clean(htmlToText(dt.group(1)));

            Book book = new Book();
            // 书脊里每个文件 → 读进来的第几章（太短被跳过的文件，比如只有“第一卷”三个字的分卷页，算到它后面那一章上）
            Map<String, Integer> spineAt = new HashMap<String, Integer>();
            List<String> skipped = new ArrayList<String>();
            List<String> rawTitles = new ArrayList<String>();
            long total = 0;
            for (String href : order) {
                // 章的文件名一律存解码后的（OPF 里常写成 %E7%AC%AC1.xhtml）：书内链接的目标也是解码后的，两边对得上才能跳过去
                String name = resolve(base, pctDecode(href));
                String html = readEntry(z, name);
                if (html == null) { String raw = resolve(base, href); html = readEntry(z, raw); if (html != null) name = raw; }
                if (html == null) { html = readEntry(z, href); name = href; }
                if (html == null) continue;
                Chapter c = parseChapter(html, name);
                if (c.text.length() < 8 && c.imgs.isEmpty()) { skipped.add(name); continue; }   // 只有图的页（封面、插画页）要留着
                if (total + c.text.length() > MAX_CHARS && !book.chapters.isEmpty()) { book.truncated = true; break; }
                total += c.text.length();
                int idx = book.chapters.size();
                for (String s : skipped) spineAt.put(s, idx);
                skipped.clear();
                spineAt.put(name, idx);
                rawTitles.add(titleTag(html));
                book.chapters.add(c);
            }
            nameTitles(book.chapters, rawTitles, bookTitle);

            // 书里的目录：nav 和 ncx 都有时用条目多的那个
            List<TocItem> nav = null, ncx = null;
            if (navHref != null) {
                String name = resolve(base, pctDecode(navHref));
                String xml = readEntry(z, name);
                if (xml == null) { String raw = resolve(base, navHref); xml = readEntry(z, raw); if (xml != null) name = raw; }
                if (xml != null) nav = resolveToc(parseNav(xml), dirOf(name), spineAt, book.chapters);
            }
            if (ncxHref != null) {
                String name = resolve(base, pctDecode(ncxHref));
                String xml = readEntry(z, name);
                if (xml == null) { String raw = resolve(base, ncxHref); xml = readEntry(z, raw); if (xml != null) name = raw; }
                if (xml != null) ncx = resolveToc(parseNcx(xml), dirOf(name), spineAt, book.chapters);
            }
            List<TocItem> given = null; String src = null;
            if (nav != null && !nav.isEmpty() && (ncx == null || nav.size() >= ncx.size())) { given = nav; src = "nav"; }
            else if (ncx != null && !ncx.isEmpty()) { given = ncx; src = "ncx"; }
            buildToc(book, given, src);
            return book;
        } finally {
            try { z.close(); } catch (Exception ignored) { }
        }
    }

    /**
     * 第一次打开：只读书脊里第一个够长的文件（就是 load() 里的第 0 章）先显示出来，整本在后台读。
     * 以前第一次打开要先把整本读完才出第一页（1200 章的书在 1 GHz 的 Kindle 上要半分钟）。
     */
    static Chapter firstChapter(File f) throws Exception {
        ZipFile z = new ZipFile(f);
        try {
            String opf = findOpf(z);
            String opfXml = opf != null ? readEntry(z, opf) : null;
            if (opfXml == null) return null;
            String base = opf.contains("/") ? opf.substring(0, opf.lastIndexOf('/') + 1) : "";
            Map<String, String> items = new HashMap<String, String>();
            List<String> htmlItems = new ArrayList<String>();
            Matcher im = P_ITEM.matcher(opfXml);
            while (im.find()) {
                String id = attr(im.group(), "id"), href = attr(im.group(), "href");
                if (href == null) continue;
                if (id != null) items.put(id, href);
                if (P_HTMLEXT.matcher(href).matches()) htmlItems.add(href);
            }
            List<String> order = new ArrayList<String>();
            Matcher sp = P_ITEMREF.matcher(opfXml);
            while (sp.find()) {
                String href = items.get(attr(sp.group(), "idref"));
                if (href != null) order.add(href);
            }
            if (order.isEmpty()) order.addAll(htmlItems);
            int tries = 0;
            for (String href : order) {
                if (tries++ >= 64) break;
                String name = resolve(base, pctDecode(href));
                String html = readEntry(z, name);
                if (html == null) { String raw = resolve(base, href); html = readEntry(z, raw); if (html != null) name = raw; }
                if (html == null) { html = readEntry(z, href); name = href; }
                if (html == null) continue;
                Chapter c = parseChapter(html, name);
                if (c.text.length() < 8 && c.imgs.isEmpty()) continue;
                c.title = "";
                return c;
            }
            return null;
        } finally {
            try { z.close(); } catch (Exception ignored) { }
        }
    }

    /**
     * KOReader 进度同步（R32）用：书脊里的 xhtml 文件，按顺序，名字和 {@link Chapter#entry} 一样解析过。
     * crengine 给每个 media-type 是 application/xhtml+xml 的书脊文件一个 DocFragment（从 1 数），别的类型（图片等）不算；
     * 一个都没有时（media-type 写成 text/html 的书）退回按扩展名算。读不出返回空表。
     */
    static List<String> spineEntries(File f) {
        List<String> out = new ArrayList<String>();
        ZipFile z = null;
        try {
            z = new ZipFile(f);
            String opf = findOpf(z);
            String opfXml = opf != null ? readEntry(z, opf) : null;
            if (opfXml == null) return out;
            String base = opf.contains("/") ? opf.substring(0, opf.lastIndexOf('/') + 1) : "";
            Map<String, String> items = new HashMap<String, String>();
            Map<String, String> types = new HashMap<String, String>();
            Matcher im = P_ITEM.matcher(opfXml);
            while (im.find()) {
                String id = attr(im.group(), "id"), href = attr(im.group(), "href");
                if (id == null || href == null) continue;
                items.put(id, href);
                types.put(id, String.valueOf(attr(im.group(), "media-type")).trim().toLowerCase(Locale.US));
            }
            List<String> strict = new ArrayList<String>(), loose = new ArrayList<String>();
            Matcher sp = P_ITEMREF.matcher(opfXml);
            while (sp.find()) {
                String id = attr(sp.group(), "idref");
                String href = id == null ? null : items.get(id);
                if (href == null) continue;
                String name = resolve(base, pctDecode(href));
                if (z.getEntry(name) == null) { String raw = resolve(base, href); if (z.getEntry(raw) != null) name = raw; else if (z.getEntry(href) != null) name = href; }
                if ("application/xhtml+xml".equals(types.get(id))) strict.add(name);
                if (String.valueOf(types.get(id)).contains("html") || P_HTMLEXT.matcher(href).matches()) loose.add(name);
            }
            out.addAll(strict.isEmpty() ? loose : strict);
        } catch (Throwable ignored) {
        } finally {
            try { if (z != null) z.close(); } catch (Exception ignored) { }
        }
        return out;
    }

    // ------------------------------------------------------------------ 目录缓存

    /** 目录缓存：下次打开时整本还没读完目录就能用（跳到某一章只读那一个文件）。 */
    static final class Cached { final List<String> entries = new ArrayList<String>(); final List<TocItem> toc = new ArrayList<TocItem>(); String source; }

    // vdtoc4：行内图（#288）不再单独占一行，章节里的字符位置变了
    // vdtoc2：只有插图的章节（封面、插画页）不再跳过，章节编号和 vdtoc1 对不上
    private static final String CACHE_VER = "vdtoc4";

    /** 缓存文件名：路径 + 大小 + 修改时间，书换了就是另一个文件。 */
    static String cacheName(File book) {
        return Integer.toHexString(book.getAbsolutePath().hashCode()) + "-" + Long.toHexString(book.length()) + "-" + Long.toHexString(book.lastModified()) + ".toc";
    }

    static void saveCache(Book b, File to) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append(CACHE_VER).append('\t').append(b.chapters.size()).append('\t').append(b.toc.size()).append('\t').append(b.tocSource).append('\n');
            for (Chapter c : b.chapters) sb.append(c.entry.replace('\n', ' ')).append('\n');
            for (TocItem t : b.toc) sb.append(t.depth).append('\t').append(t.chapter).append('\t').append(t.offset).append('\t').append(t.title.replace('\n', ' ')).append('\n');
            File tmp = new File(to.getPath() + ".tmp");
            java.io.FileOutputStream o = new java.io.FileOutputStream(tmp);
            try { o.write(sb.toString().getBytes("UTF-8")); } finally { o.close(); }
            if (!tmp.renameTo(to)) tmp.delete();
        } catch (Throwable ignored) { }
    }

    static Cached readCache(File from) {
        if (from == null || !from.isFile() || from.length() > 16 * 1024 * 1024) return null;
        try {
            byte[] buf = new byte[(int) from.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(from);
            try { int n = 0; while (n < buf.length) { int r = in.read(buf, n, buf.length - n); if (r < 0) break; n += r; } } finally { in.close(); }
            String[] lines = new String(buf, "UTF-8").split("\n", -1);
            String[] h = lines[0].split("\t");
            if (h.length < 4 || !CACHE_VER.equals(h[0])) return null;
            int nc = Integer.parseInt(h[1]), nt = Integer.parseInt(h[2]);
            if (lines.length < 1 + nc + nt) return null;
            Cached c = new Cached();
            c.source = h[3];
            for (int i = 0; i < nc; i++) c.entries.add(lines[1 + i]);
            for (int i = 0; i < nt; i++) {
                String[] f = lines[1 + nc + i].split("\t", 4);
                int ch = Integer.parseInt(f[1]);
                if (ch < 0 || ch >= nc) return null;
                c.toc.add(new TocItem(f.length > 3 ? f[3] : "", Integer.parseInt(f[0]), ch, Integer.parseInt(f[2])));
            }
            return c;
        } catch (Throwable t) { return null; }
    }

    /** 续读时先只读上次那一章（不解析整本书）。 */
    static Chapter loadChapter(File f, String entry) throws Exception {
        ZipFile z = new ZipFile(f);
        try {
            String html = readEntry(z, entry);
            if (html == null) return null;
            Chapter c = parseChapter(html, entry);
            c.title = "";
            return c;
        } finally {
            try { z.close(); } catch (Exception ignored) { }
        }
    }

    // ------------------------------------------------------------------ 目录

    /** 目录文件里的一条，还没对到章节上。 */
    static final class RawToc { String title; String href; int depth; }

    /** toc.ncx：navMap 里的 navPoint 按文件里的顺序（嵌套的记层级）；navLabel/text 是标题，content/@src 是位置。pageList / navList 不要。 */
    static List<RawToc> parseNcx(String xml) {
        List<RawToc> out = new ArrayList<RawToc>();
        List<RawToc> stack = new ArrayList<RawToc>();
        Matcher m = TAG.matcher(xml);
        boolean inMap = false, inLabel = false;
        while (m.find()) {
            String name = m.group(2).toLowerCase(Locale.US);
            int colon = name.indexOf(':');
            if (colon >= 0) name = name.substring(colon + 1);    // <ncx:navPoint>
            boolean close = m.group(1).length() > 0, empty = m.group(3).trim().endsWith("/");
            if ("navmap".equals(name)) { inMap = !close; continue; }
            if (!inMap) continue;
            if ("navpoint".equals(name)) {
                if (close) { if (!stack.isEmpty()) stack.remove(stack.size() - 1); }
                else {
                    RawToc r = new RawToc(); r.depth = stack.size();
                    out.add(r);
                    if (!empty) stack.add(r);
                }
            } else if ("navlabel".equals(name)) inLabel = !close && !empty;
            else if ("text".equals(name) && !close && inLabel && !stack.isEmpty()) {
                RawToc r = stack.get(stack.size() - 1);
                int e = indexOfClose(xml, m.end(), "text");
                if (e > m.end() && r.title == null) r.title = clean(htmlToText(P_ANYTAG.matcher(xml.substring(m.end(), e)).replaceAll(" ")));
            } else if ("content".equals(name) && !close && !stack.isEmpty()) {
                RawToc r = stack.get(stack.size() - 1);
                if (r.href == null) r.href = attr(m.group(3), "src");
            }
        }
        return out;
    }

    /** EPUB3 nav.xhtml：epub:type="toc" 的 nav（没有就第一个 nav）里的 ol/li；li 里的 a 是一条，只有 span 的 li 是分组标题（落到它下面第一条）。 */
    static List<RawToc> parseNav(String xml) {
        List<RawToc> out = new ArrayList<RawToc>();
        Matcher nm = Pattern.compile("(?is)<(?:\\w+:)?nav\\b([^>]*)>").matcher(xml);
        int from = -1, firstNav = -1;
        while (nm.find()) {
            if (firstNav < 0) firstNav = nm.end();
            String a = nm.group(1).toLowerCase(Locale.US);
            if (a.matches("(?s).*(epub:type|role)\\s*=\\s*[\"'][^\"']*\\b(doc-)?toc\\b.*")) { from = nm.end(); break; }
        }
        if (from < 0) from = firstNav;
        if (from < 0) return out;
        int to = indexOfClose(xml, from, "nav");
        if (to < 0) to = xml.length();
        String s = xml.substring(from, to);
        Matcher m = TAG.matcher(s);
        int depth = -1;
        RawToc li = null;
        while (m.find()) {
            String name = m.group(2).toLowerCase(Locale.US);
            boolean close = m.group(1).length() > 0;
            if ("ol".equals(name) || "ul".equals(name)) { depth += close ? -1 : 1; li = null; }
            else if ("li".equals(name)) {
                if (close) li = null;
                else { li = new RawToc(); li.depth = Math.max(0, depth); out.add(li); }
            } else if (("a".equals(name) || "span".equals(name)) && !close && li != null && li.title == null) {
                int e = indexOfClose(s, m.end(), name);
                if (e < 0) continue;
                li.title = clean(htmlToText(P_ANYTAG.matcher(s.substring(m.end(), e)).replaceAll(" ")));
                if ("a".equals(name)) li.href = attr(m.group(3), "href");
            }
        }
        return out;
    }

    /** 目录条目对到章节上：文件 → 第几章，#id → 那一章里的字符位置。对不上文件的条目不要；没有位置的分组标题落到下一条上。 */
    static List<TocItem> resolveToc(List<RawToc> raw, String dir, Map<String, Integer> spineAt, List<Chapter> chs) {
        Map<String, Integer> lower = new HashMap<String, Integer>();
        for (Map.Entry<String, Integer> e : spineAt.entrySet()) lower.put(e.getKey().toLowerCase(Locale.US), e.getValue());
        int n = raw.size();
        int[] ch = new int[n], off = new int[n];
        for (int i = 0; i < n; i++) {
            ch[i] = -1;
            String href = raw.get(i).href;
            if (href == null || href.length() == 0 || P_SCHEME.matcher(href).matches()) continue;
            int hash = href.indexOf('#');
            String file = pctDecode(hash >= 0 ? href.substring(0, hash) : href), frag = hash >= 0 ? pctDecode(href.substring(hash + 1)) : "";
            if (file.length() == 0) continue;
            String name = resolve(dir, file);
            Integer at = spineAt.get(name);
            if (at == null) at = lower.get(name.toLowerCase(Locale.US));
            if (at == null) continue;
            ch[i] = at;
            int[] info = frag.length() > 0 ? chs.get(at).ids.get(frag) : null;
            // 跳过的短文件（分卷页）落在下一章开头；#id 只在它本来的文件里找
            off[i] = info != null && name.equals(chs.get(at).entry) ? info[0] : 0;
        }
        for (int i = n - 2; i >= 0; i--) if (ch[i] < 0 && raw.get(i).href == null && ch[i + 1] >= 0) { ch[i] = ch[i + 1]; off[i] = off[i + 1]; }
        List<TocItem> out = new ArrayList<TocItem>();
        for (int i = 0; i < n; i++) {
            if (ch[i] < 0) continue;
            String t = raw.get(i).title;
            if (t == null || t.length() == 0) t = headAt(chs.get(ch[i]), off[i]);
            if (t == null || t.length() == 0) t = chs.get(ch[i]).title;
            out.add(new TocItem(t, raw.get(i).depth, ch[i], off[i]));
        }
        return out;
    }

    /**
     * 定下目录：书里有目录就用它，除非正文里“第X章”一类的标题比它多得多（目录只列了前一部分 / 只列文件，一个文件里好几章）——那就用正文标题；
     * 目录没覆盖到、自己又有标题的文件不少于 3 个时（书脊比目录长），把这些文件的标题补进去。没有目录：正文标题，再不行就一个文件一条。
     */
    static void buildToc(Book b, List<TocItem> given, String src) {
        List<TocItem> heads = headings(b.chapters);
        int pat = 0;
        for (Chapter c : b.chapters) for (int[] h : c.heads) if (h[1] >= PAT_VOLUME) pat++;
        b.toc.clear();
        if (given != null && given.size() >= 2 && !(pat >= 3 && pat > given.size() * 3 / 2 + 2 && heads.size() > given.size())) {
            b.toc.addAll(given); b.tocSource = src;
            fillGaps(b, heads);
        } else if (heads.size() >= 2) { b.toc.addAll(withVolumes(heads, given)); b.tocSource = "headings"; }
        else if (given != null && !given.isEmpty()) { b.toc.addAll(given); b.tocSource = src; }
        else {
            for (int i = 0; i < b.chapters.size(); i++) b.toc.add(new TocItem(b.chapters.get(i).title, 0, i, 0));
            b.tocSource = "files";
        }
    }

    /** 分卷标题：第N卷 / 册 / 部 / 集 / 篇，Volume N / Part N / Book N。 */
    private static final Pattern VOLUME_LIKE = Pattern.compile(
        "^(?:第\\s*[0-9０-９零〇一二三四五六七八九十百千万两]{1,9}\\s*[卷部集篇册]|(?:volume|vol\\.?|part|book)\\s*[0-9ivxlc]+\\b)", Pattern.CASE_INSENSITIVE);

    /**
     * 正文标题盖过了书里的目录（目录只列了“卷 / 册”，正文里每一册的章又各自从“第一章”数起）时，书里的分卷条目不能丢：
     * 合订本（阿加莎全集一类）丢了它们，目录里就只剩一长串重复的“第一章”，没有地方跳到第二册。
     * 只捡分卷条目（有下一层的条目，或者标题像“第N册 / Volume N”）；标题和那一章里的正文标题一样的不重复收（目录只是列短了的网文）。
     * 收进来以后正文标题往下缩一层，卷在上、章在下。
     */
    static List<TocItem> withVolumes(List<TocItem> heads, List<TocItem> given) {
        if (given == null || given.isEmpty()) return heads;
        int minDepth = Integer.MAX_VALUE;
        for (TocItem t : given) minDepth = Math.min(minDepth, t.depth);
        List<TocItem> vols = new ArrayList<TocItem>();
        for (int i = 0; i < given.size(); i++) {
            TocItem t = given.get(i);
            if (t.depth != minDepth) continue;
            boolean parent = i + 1 < given.size() && given.get(i + 1).depth > t.depth;
            if (!parent && !VOLUME_LIKE.matcher(t.title).find()) continue;
            boolean dup = false;
            for (TocItem h : heads) if (h.chapter == t.chapter && h.title.equals(t.title)) { dup = true; break; }
            if (!dup) vols.add(t);
        }
        if (vols.isEmpty()) return heads;
        List<TocItem> out = new ArrayList<TocItem>(heads.size() + vols.size());
        int j = 0;
        for (TocItem h : heads) {
            while (j < vols.size() && !before(h, vols.get(j))) { TocItem v = vols.get(j++); out.add(new TocItem(v.title, 0, v.chapter, v.offset)); }
            out.add(new TocItem(h.title, h.depth + 1, h.chapter, h.offset));
        }
        while (j < vols.size()) { TocItem v = vols.get(j++); out.add(new TocItem(v.title, 0, v.chapter, v.offset)); }
        return out;
    }

    private static void fillGaps(Book b, List<TocItem> heads) {
        boolean[] covered = new boolean[b.chapters.size()];
        for (TocItem t : b.toc) covered[t.chapter] = true;
        List<TocItem> add = new ArrayList<TocItem>();
        int last = -1;
        for (TocItem h : heads) {
            if (covered[h.chapter] || h.chapter == last) continue;   // 每个没覆盖到的文件只补它的第一个标题
            add.add(h); last = h.chapter;
        }
        if (add.size() < 3) return;
        int minDepth = Integer.MAX_VALUE;
        for (TocItem t : b.toc) minDepth = Math.min(minDepth, t.depth);
        List<TocItem> out = new ArrayList<TocItem>(b.toc.size() + add.size());
        int j = 0;
        for (TocItem t : b.toc) {
            while (j < add.size() && before(add.get(j), t)) { TocItem h = add.get(j++); out.add(new TocItem(h.title, minDepth, h.chapter, h.offset)); }
            out.add(t);
        }
        while (j < add.size()) { TocItem h = add.get(j++); out.add(new TocItem(h.title, minDepth, h.chapter, h.offset)); }
        b.toc.clear(); b.toc.addAll(out);
    }

    private static boolean before(TocItem a, TocItem b) { return a.chapter < b.chapter || a.chapter == b.chapter && a.offset < b.offset; }

    /**
     * 正文标题生成的目录。有“第X章”一类的短行（3 个以上）就只用它们（卷 → 第 0 层、章 → 第 1 层）：网文里 h 标签常常是书名、作者、“正文”；
     * 没有就用 h1~h6 / class 带 title 的段落里（出现两次以上的）最高的两级。
     */
    static List<TocItem> headings(List<Chapter> chs) {
        int pat = 0, vol = 0;
        int[] perLevel = new int[8];
        for (Chapter c : chs) for (int[] h : c.heads) {
            if (h[1] >= PAT_VOLUME) { pat++; if (h[1] == PAT_VOLUME) vol++; }
            else perLevel[h[1]]++;
        }
        // 标签标题取出现两次以上的最高两级（只出现一次的 h1 多半是书名）
        int l1 = -1, l2 = -1;
        for (int lv = 1; lv <= 6; lv++) if (perLevel[lv] >= 2) { if (l1 < 0) l1 = lv; else if (l2 < 0) l2 = lv; }
        List<TocItem> out = new ArrayList<TocItem>();
        for (int ci = 0; ci < chs.size(); ci++) {
            Chapter c = chs.get(ci);
            for (int[] h : c.heads) {
                int depth;
                if (pat >= 3) {
                    if (h[1] < PAT_VOLUME) continue;
                    depth = h[1] == PAT_VOLUME || vol == 0 ? 0 : 1;
                } else {
                    if (h[1] != l1 && h[1] != l2) continue;
                    depth = h[1] == l1 ? 0 : 1;
                }
                String t = lineAt(c.text, h[0]);
                if (t.length() > 0) out.add(new TocItem(t, depth, ci, h[0]));
            }
        }
        return out;
    }

    /** “第一章 / 第12章 / 第一百零三回 / 第三卷 / 序章 / 楔子 / 番外……”开头、40 字以内的一行。卷、部、集、篇算分卷。 */
    private static final Pattern CHAP = Pattern.compile(
        "^(?:第\\s*[0-9０-９零〇一二三四五六七八九十百千万两]{1,9}\\s*([章节回卷部集篇册幕话])|(序章|序言|序幕|楔子|引子|尾声|后记|终章|番外|大结局)|(?:chapter|CHAPTER|Chapter)\\s*[0-9]+)");

    /** 一行是不是章节标题：PAT_VOLUME / PAT_CHAPTER，不是返回 0。 */
    static int patLevel(String line) {
        if (line.length() == 0 || line.length() > 40) return 0;
        char c0 = line.charAt(0);
        if (c0 != '第' && "序楔引尾后终番大Cc".indexOf(c0) < 0) return 0;
        Matcher m = CHAP.matcher(line);
        if (!m.find()) return 0;
        String k = m.group(1);
        if (k != null && "卷部集篇册".contains(k)) return PAT_VOLUME;
        // 句子不算（“第一章就写到这里了，……”）：标题里一般没有句号 / 逗号连着一大段
        if (line.length() > 24 && (line.indexOf('。') >= 0 || line.indexOf('，') > 0 && line.indexOf('，') < 12)) return 0;
        return PAT_CHAPTER;
    }

    /** 从 pos 开始的那一行（去掉首尾空白），太长的不算标题。 */
    static String lineAt(String text, int pos) {
        int i = Math.max(0, Math.min(text.length(), pos));
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) i++;
        int e = text.indexOf('\n', i);
        if (e < 0) e = text.length();
        String t = clean(text.substring(i, e));
        return t.length() > 60 ? t.substring(0, 60) + "…" : t;
    }

    /** TXT：正文里“第X章”一类的行（3 个以上）当目录；没有返回 null（不显示目录，和以前一样）。 */
    static List<TocItem> txtToc(Chapter c) { return txtToc(c, null); }

    /** 同上；heads 不是 null 时直接用（ReaderChapters 的标题缓存：几十 MB 的 TXT 不用每次打开都整本找一遍）。 */
    static List<TocItem> txtToc(Chapter c, List<int[]> heads) {
        c.heads = heads != null ? heads : findHeads(c.text, java.util.Collections.<Object[]>emptyList());
        int pat = 0;
        for (int[] h : c.heads) if (h[1] >= PAT_VOLUME) pat++;
        if (pat < 3) return null;
        List<Chapter> one = new ArrayList<Chapter>();
        one.add(c);
        return headings(one);
    }

    /** 目录条目没写标题：用它落的那个位置后面紧跟着的标题。 */
    private static String headAt(Chapter c, int off) {
        for (int[] h : c.heads) if (h[0] >= off && h[0] - off < 200) return lineAt(c.text, h[0]);
        return null;
    }

    /** 空白（含全角空格、不换行空格、BOM）合成一个空格，去掉首尾。 */
    static String clean(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        boolean sp = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\uFEFF') continue;
            if (Character.isWhitespace(ch) || ch == '\u3000' || ch == '\u00a0') { sp = b.length() > 0; continue; }
            if (sp) { b.append(' '); sp = false; }
            b.append(ch);
        }
        return b.toString();
    }

    private static String dirOf(String entry) { return entry.contains("/") ? entry.substring(0, entry.lastIndexOf('/') + 1) : ""; }

    private static int indexOfClose(String s, int from, String name) {
        Pattern p;
        synchronized (ATTR) {
            p = CLOSE.get(name);
            if (p == null) { p = Pattern.compile("(?i)</(?:\\w+:)?" + Pattern.quote(name) + "\\s*>"); CLOSE.put(name, p); }
        }
        Matcher m = p.matcher(s);
        return m.find(from) ? m.start() : -1;
    }

    private static String titleTag(String html) {
        Matcher m = TITLE.matcher(html);
        return m.find() ? clean(htmlToText(m.group(1))) : "";
    }
    private static final Pattern TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");

    /**
     * 每个文件自己的标题（书里没有目录、也找不到正文标题时目录就是这些）：先取文件里的第一个标题；
     * 再取 &lt;title&gt;，但它是书名、或者一半以上的文件都是同一个 &lt;title&gt;（网文 EPUB 常见）就不算；再取第一行短字；最后“第 N 节”。
     */
    static void nameTitles(List<Chapter> chs, List<String> rawTitles, String bookTitle) {
        Map<String, Integer> count = new HashMap<String, Integer>();
        for (String t : rawTitles) if (t.length() > 0) { Integer n = count.get(t); count.put(t, n == null ? 1 : n + 1); }
        for (int i = 0; i < chs.size(); i++) {
            Chapter c = chs.get(i);
            String t = c.heads.isEmpty() ? "" : lineAt(c.text, c.heads.get(0)[0]);
            if (t.length() == 0) {
                String r = rawTitles.get(i);
                Integer n = count.get(r);
                if (r.length() > 0 && !r.equals(bookTitle) && (chs.size() < 4 || n == null || n * 2 <= chs.size())) t = r;
            }
            if (t.length() == 0) { String l = lineAt(c.text, 0); if (l.length() > 0 && l.length() <= 30 && l.indexOf(IMG) < 0 && l.indexOf(INL) < 0) t = l; }
            if (t.length() == 0 && !c.imgs.isEmpty() && c.text.trim().length() <= 1) t = "插图";
            if (t.length() == 0) t = "第 " + (i + 1) + " 节";
            c.title = t;
        }
    }

    // ------------------------------------------------------------------ 读文件

    static String readEntry(ZipFile z, String name) {
        try {
            ZipEntry e = z.getEntry(name);
            if (e == null) {
                String decoded = pctDecode(name);
                if (!decoded.equals(name)) e = z.getEntry(decoded);
            }
            if (e == null) return null;
            InputStream in = z.getInputStream(e);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try {
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) { bo.write(b, 0, n); if (bo.size() > MAX_ENTRY) break; }
            } finally {
                try { in.close(); } catch (Exception ignored) { }
            }
            byte[] raw = bo.toByteArray();
            return decodeText(raw, raw.length);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 文本编码识别（EPUB 章节与 TXT 电子书共用）：
     * 1. UTF-16LE / UTF-16BE / UTF-8 BOM 精确识别并去 BOM；
     * 2. 无 BOM 时用严格 UTF-8 解码校验，遇到任何非法 UTF-8 序列即改用 GB18030（回退 GBK），
     *    彻底解决短中文 TXT 误判为 UTF-8 乱码与 Windows/网文 UTF-16 TXT 整本乱码。
     */
    static String decodeText(byte[] b, int len) {
        if (b == null || len <= 0) return "";
        int n = Math.min(len, b.length);
        String s;
        if (n >= 2 && (b[0] & 0xff) == 0xFF && (b[1] & 0xff) == 0xFE) {
            s = new String(b, 2, n - 2, Charset.forName("UTF-16LE"));
        } else if (n >= 2 && (b[0] & 0xff) == 0xFE && (b[1] & 0xff) == 0xFF) {
            s = new String(b, 2, n - 2, Charset.forName("UTF-16BE"));
        } else if (n >= 3 && (b[0] & 0xff) == 0xEF && (b[1] & 0xff) == 0xBB && (b[2] & 0xff) == 0xBF) {
            s = new String(b, 3, n - 3, Charset.forName("UTF-8"));
        } else if (utf16NoBom(b, n) != null) {
            s = new String(b, 0, n, Charset.forName(utf16NoBom(b, n)));
        } else {
            s = null;
            String declared = sniffXmlEncoding(b, n);
            if (declared != null && !declared.equalsIgnoreCase("utf-8") && !declared.equalsIgnoreCase("utf8")) {
                try {
                    if (Charset.isSupported(declared)) s = new String(b, 0, n, Charset.forName(declared));
                } catch (Throwable ignored) { }
            }
            if (s == null) {
                try {
                    java.nio.charset.CharsetDecoder dec = Charset.forName("UTF-8").newDecoder()
                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
                    s = dec.decode(java.nio.ByteBuffer.wrap(b, 0, n)).toString();
                } catch (java.nio.charset.CharacterCodingException badUtf8) {
                    // A read cut at a size cap (or a half-downloaded file) can end in the middle of a multi-byte character:
                    // that alone must not turn the whole text into GB18030 mojibake.
                    for (int k = 1; k <= 3 && s == null && n - k > 0; k++) {
                        try {
                            s = Charset.forName("UTF-8").newDecoder()
                                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                                .decode(java.nio.ByteBuffer.wrap(b, 0, n - k)).toString();
                        } catch (java.nio.charset.CharacterCodingException stillBad) { }
                    }
                    if (s == null && looksMostlyUtf8(b, n)) {
                        try {
                            s = Charset.forName("UTF-8").newDecoder()
                                .onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
                                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPLACE)
                                .decode(java.nio.ByteBuffer.wrap(b, 0, n)).toString();
                        } catch (java.nio.charset.CharacterCodingException ignored) { }
                    }
                    if (s == null) s = gbOrBig5(b, n);
                    if (s == null) for (String cs : new String[] { "GB18030", "GBK" }) {
                        try { s = new String(b, 0, n, Charset.forName(cs)); break; } catch (Throwable ignored) { }
                    }
                }
            }
            if (s == null) s = new String(b, 0, n, Charset.forName("UTF-8"));
        }
        if (s.length() > 0 && s.charAt(0) == '\uFEFF') s = s.substring(1);
        return s;
    }

    /**
     * 没有 BOM 的 UTF-16（Windows 记事本“Unicode”存的一些 TXT）：前 8 KB 里 0 字节很多，而且几乎都落在同一种奇偶位置上。
     * 返回 "UTF-16LE" / "UTF-16BE"，不像就返回 null。
     */
    static String utf16NoBom(byte[] b, int n) {
        int m = Math.min(n, 8192) & ~1;
        if (m < 64) return null;
        int even = 0, odd = 0;
        for (int i = 0; i < m; i++) if (b[i] == 0) { if ((i & 1) == 0) even++; else odd++; }
        int z = even + odd;
        if (z * 10 < m) return null;                       // 0 字节不到 10%：不是
        if (odd * 10 >= z * 9) return "UTF-16LE";          // 低字节在前：ASCII 的 0 在奇数位
        if (even * 10 >= z * 9) return "UTF-16BE";
        return null;
    }

    /** 中文 TXT 不是 UTF-8 时：GBK（GB18030）还是繁体的 Big5。两种都解一遍前 64 KB，哪个常用字多就用哪个。 */
    private static final String COMMON = "的一是不了人我在有他这中大来上个们到说为子和你地出道也时年得就那要下以生会自着去之过家学对可她里后小么心多天而能好都然没日于起还发成事只作当想看文无开手十用主行方又如前所本见经头面"
        + "這來個們說為時會著過學對裡後麼沒於還發當無開見經頭麵";
    static String gbOrBig5(byte[] b, int n) {
        int m = Math.min(n, 65536);
        try {
            String gb = new String(b, 0, m, Charset.forName("GB18030"));
            if (!Charset.isSupported("Big5")) return null;
            java.nio.charset.CharsetDecoder dec = Charset.forName("Big5").newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
            String big5;
            try { big5 = dec.decode(java.nio.ByteBuffer.wrap(b, 0, m)).toString(); }
            catch (java.nio.charset.CharacterCodingException e) {
                // 截在半个字上也会失败：去掉最后一个字节再试一次；还不行就不是 Big5
                try { big5 = Charset.forName("Big5").newDecoder()
                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                        .decode(java.nio.ByteBuffer.wrap(b, 0, Math.max(0, m - 1))).toString(); }
                catch (java.nio.charset.CharacterCodingException e2) { return null; }
            }
            if (hits(big5) > hits(gb) * 2) return new String(b, 0, n, Charset.forName("Big5"));
        } catch (Throwable ignored) { }
        return null;
    }
    private static int hits(String t) {
        int h = 0;
        for (int i = 0; i < t.length(); i++) if (COMMON.indexOf(t.charAt(i)) >= 0) h++;
        return h;
    }

    /**
     * Fast byte-level UTF-8 structure check on up to 64KB: returns true when the buffer
     * is overwhelmingly valid multi-byte UTF-8 with <5% stray corrupt bytes, so a single
     * malformed byte does not trigger GB18030 mojibake.
     */
    static boolean looksMostlyUtf8(byte[] b, int n) {
        int limit = Math.min(n, 65536);
        int validMb = 0;
        int badBytes = 0;
        int i = 0;
        while (i < limit) {
            int c0 = b[i] & 0xff;
            if (c0 < 0x80) {
                i++;
            } else if (c0 >= 0xC2 && c0 <= 0xDF) {
                if (i + 1 < limit && (b[i + 1] & 0xC0) == 0x80) {
                    validMb++;
                    i += 2;
                } else {
                    badBytes++;
                    i++;
                }
            } else if (c0 >= 0xE0 && c0 <= 0xEF) {
                if (i + 2 < limit) {
                    int c1 = b[i + 1] & 0xff;
                    int c2 = b[i + 2] & 0xff;
                    boolean ok = (c1 & 0xC0) == 0x80 && (c2 & 0xC0) == 0x80
                        && !(c0 == 0xE0 && c1 < 0xA0)
                        && !(c0 == 0xED && c1 >= 0xA0);
                    if (ok) {
                        validMb++;
                        i += 3;
                        continue;
                    }
                }
                badBytes++;
                i++;
            } else if (c0 >= 0xF0 && c0 <= 0xF4) {
                if (i + 3 < limit) {
                    int c1 = b[i + 1] & 0xff;
                    int c2 = b[i + 2] & 0xff;
                    int c3 = b[i + 3] & 0xff;
                    boolean ok = (c1 & 0xC0) == 0x80 && (c2 & 0xC0) == 0x80 && (c3 & 0xC0) == 0x80
                        && !(c0 == 0xF0 && c1 < 0x90)
                        && !(c0 == 0xF4 && c1 >= 0x90);
                    if (ok) {
                        validMb++;
                        i += 4;
                        continue;
                    }
                }
                badBytes++;
                i++;
            } else {
                badBytes++;
                i++;
            }
        }
        return validMb >= 8 && badBytes * 20 <= validMb;
    }

    private static final Pattern P_XML_ENC = Pattern.compile("(?is)<\\?xml[^>]*encoding\\s*=\\s*[\"']([A-Za-z0-9._-]+)[\"']");

    private static String sniffXmlEncoding(byte[] b, int n) {
        int headLen = Math.min(n, 256);
        if (headLen < 20) return null;
        String head = new String(b, 0, headLen, Charset.forName("ISO-8859-1"));
        Matcher m = P_XML_ENC.matcher(head);
        return m.find() ? m.group(1).trim() : null;
    }

    /** 百分号解码（UTF-8），+ 不动；解不了就原样返回。 */
    static String pctDecode(String s) {
        if (s == null || s.indexOf('%') < 0) return s;
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            for (int i = 0; i < s.length(); ) {
                char ch = s.charAt(i);
                if (ch == '%' && i + 3 <= s.length()) {
                    int v = Integer.parseInt(s.substring(i + 1, i + 3), 16);
                    b.write(v); i += 3;
                } else { b.write(String.valueOf(ch).getBytes("UTF-8")); i++; }
            }
            return new String(b.toByteArray(), "UTF-8");
        } catch (Throwable t) { return s; }
    }

    static String resolve(String base, String href) {
        String p = base + href;
        p = p.replace("%20", " ");
        String[] parts = p.split("/");
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        for (String part : parts) {
            if (part.length() == 0 || part.equals(".")) continue;
            if (part.equals("..")) { if (!out.isEmpty()) out.remove(out.size() - 1); }
            else out.add(part);
        }
        StringBuilder sb = new StringBuilder();
        for (String part : out) { if (sb.length() > 0) sb.append('/'); sb.append(part); }
        return sb.toString();
    }

    static String attr(String tag, String name, String attrName) {
        if (tag.indexOf(attrName.charAt(0)) < 0 && tag.indexOf(Character.toUpperCase(attrName.charAt(0))) < 0) return null;
        Pattern[] ps;
        synchronized (ATTR) {
            ps = ATTR.get(attrName);
            if (ps == null) {
                ps = new Pattern[] { Pattern.compile("(?is)(?:^|[\\s\"'/])" + Pattern.quote(attrName) + "\\s*=\\s*\"([^\"]*)\""),
                    Pattern.compile("(?is)(?:^|[\\s\"'/])" + Pattern.quote(attrName) + "\\s*=\\s*'([^']*)'") };
                ATTR.put(attrName, ps);
            }
        }
        Matcher m = ps[0].matcher(tag);
        if (m.find()) return m.group(1);
        m = ps[1].matcher(tag);
        if (m.find()) return m.group(1);
        return null;
    }
    static String attr(String tag, String attrName) { return attr(tag, null, attrName); }



    /** 标记字符：私用区，书里不会有。标记夹在原来的文字里走完 stripHtml 的整套替换，最后拿掉并记下位置。 */
    private static final char MK = '\uE000', MK_END = '\uE001';
    private static final Pattern TAG = Pattern.compile("<(/?)([A-Za-z][\\w:.-]*)([^>]*)>");
    private static final java.util.Set<String> BLOCKS = new java.util.HashSet<String>(java.util.Arrays.asList(
        "p", "li", "div", "aside", "section", "dd", "dt", "td", "blockquote", "ol", "ul", "dl", "table", "body", "h1", "h2", "h3", "h4", "h5", "h6"));
    private static final java.util.Set<String> NO_NEST_BLOCKS = new java.util.HashSet<String>(java.util.Arrays.asList(
        "p", "dd", "dt", "h1", "h2", "h3", "h4", "h5", "h6"));

    /**
     * 一章的 HTML → 文字 + id 的位置 + 书内链接。文字和以前的 stripHtml 一模一样（续读位置、书签都按字符位置记，不能变），
     * 只是另外记下：每个带 id 的元素从哪个字开始（块级元素还有到哪里结束）、每个 &lt;a href&gt; 盖住哪几个字、指向哪里。
     */
    /** Shared across the chapters of a MOBI book to bound retained navigation and image metadata. */
    static final class MetadataBudget {
        private int items;
        private int chars;
        boolean limited;

        MetadataBudget(int items, int chars) {
            this.items = items;
            this.chars = chars;
        }

        boolean take(int length) {
            if (items <= 0 || length < 0 || length > chars) {
                limited = true;
                return false;
            }
            items--;
            chars -= length;
            return true;
        }
    }

    static Chapter parseChapter(String html, String entry) {
        return parseChapter(html, entry, null);
    }

    static Chapter parseChapter(String html, String entry, MetadataBudget budget) {
        Chapter c = new Chapter();
        c.entry = entry;
        String s = html;
        html = null;
        s = replaceLiteral(s, P_COMMENT, " ");
        s = replaceLiteral(s, P_STRIP0, " ");
        s = replaceLiteral(s, P_STRIP1, " ");
        s = replaceLiteral(s, P_STRIP2, " ");
        if (s.indexOf(MK) >= 0 || s.indexOf(MK_END) >= 0) { s = s.replace(MK, ' ').replace(MK_END, ' '); }
        if (s.indexOf(IMG) >= 0) s = s.replace(IMG, ' ');
        if (s.indexOf(INL) >= 0) s = s.replace(INL, ' ');
        Matcher m = TAG.matcher(s);
        if (!m.find()) { c.text = stripHtml(s); return c; }
        String dir = entry.contains("/") ? entry.substring(0, entry.lastIndexOf('/') + 1) : "";
        List<String> idNames = new ArrayList<String>();
        List<int[]> idInfo = new ArrayList<int[]>();             // {是注释 1/0, 是块 1/0, 是标题 1/0}
        List<Link> links = new ArrayList<Link>();
        List<String> imgSrc = new ArrayList<String>();
        List<Object[]> headRaw = new ArrayList<Object[]>();     // {级别, 标题标签里的 HTML}
        java.util.Map<String, Integer> headingEnds = new java.util.HashMap<String, Integer>();
        java.util.Map<String, List<Integer>> blockStack = new java.util.HashMap<String, List<Integer>>();
        StringBuilder out = new StringBuilder(s.length() + 64);
        int last = 0, open = -1, aDepth = 0;
        // R41 粗体 / 斜体 / 标题：开、关的地方插标记（B b / T t / H级别 h），和 id、链接一样最后拿掉、记下位置；文字不变。
        // 嵌套的同种标签只记最外层；<span> 按 style / class 认粗斜体，用栈配对。
        int boldDepth = 0, italDepth = 0, headOpen = 0;
        List<Integer> spanKinds = new ArrayList<Integer>();
        do {
            int start = m.start(), end = m.end();
            String name = m.group(2).toLowerCase(Locale.US);
            out.append(s, last, start);
            int sk = styleKind(name);
            boolean zero = name.equals(ZB) || name.equals(ZI);   // Docs 转出来的粗斜体：标签本身不变成空格（以前根本不写）
            if (m.start(1) != m.end(1)) {
                if ("span".equals(name)) sk = spanKinds.isEmpty() ? 0 : spanKinds.remove(spanKinds.size() - 1);
                if ((sk & 1) != 0 && boldDepth > 0 && --boldDepth == 0) out.append(MK).append('b').append(MK_END);
                if ((sk & 2) != 0 && italDepth > 0 && --italDepth == 0) out.append(MK).append('t').append(MK_END);
                if (NO_NEST_BLOCKS.contains(name) || "li".equals(name)) {
                    // 段落完了：没关上的 <b> / <i>（坏 HTML 常见）到这里为止，不让后面整章都变粗
                    if (boldDepth > 0) { out.append(MK).append('b').append(MK_END); boldDepth = 0; }
                    if (italDepth > 0) { out.append(MK).append('t').append(MK_END); italDepth = 0; }
                }
                if (headOpen > 0 && name.length() == 2 && name.charAt(0) == 'h' && name.charAt(1) >= '1' && name.charAt(1) <= '6') {
                    out.append(MK).append('h').append(MK_END); headOpen = 0;
                }
                if (zero) { last = end; continue; }
                if (BLOCKS.contains(name)) {
                    List<Integer> st = blockStack.get(name);
                    if (st != null && !st.isEmpty()) {
                        int popped = st.remove(st.size() - 1);
                        if (popped >= 0) out.append(MK).append('X').append(popped).append(MK_END);
                    }
                }
                if ("a".equals(name) && open >= 0) {
                    if (aDepth > 0) aDepth--;
                    else { out.append(MK).append('E').append(MK_END); open = -1; }
                }
            } else {
                String at = m.group(3);
                boolean selfClose = at.trim().endsWith("/");
                boolean block = BLOCKS.contains(name);
                if ("span".equals(name)) { sk = selfClose ? 0 : spanKind(at); if (!selfClose && spanKinds.size() < 512) spanKinds.add(sk); }
                if (!selfClose && (sk & 1) != 0 && boldDepth++ == 0) out.append(MK).append('B').append(MK_END);
                if (!selfClose && (sk & 2) != 0 && italDepth++ == 0) out.append(MK).append('T').append(MK_END);
                if (zero) { last = end; continue; }
                if (!selfClose && name.length() == 2 && name.charAt(0) == 'h' && name.charAt(1) >= '1' && name.charAt(1) <= '6') {
                    if (headOpen > 0) out.append(MK).append('h').append(MK_END);
                    headOpen = name.charAt(1) - '0';
                    out.append(MK).append('H').append(headOpen).append(MK_END);
                }
                if (block && !selfClose && NO_NEST_BLOCKS.contains(name)) {
                    List<Integer> st = blockStack.get(name);
                    if (st != null && !st.isEmpty()) {
                        int popped = st.remove(st.size() - 1);
                        if (popped >= 0) out.append(MK).append('X').append(popped).append(MK_END);
                    }
                }
                int hl = headLevel(name, at);
                if (hl > 0 && !selfClose) {
                    // A missing close tag is cached as well, so repeated headings
                    // cannot rescan the same tail of a long chapter.
                    Integer close = headingEnds.get(name);
                    if (close == null || (close >= 0 && close < end)) {
                        close = indexOfClose(s, end, name);
                        headingEnds.put(name, close);
                    }
                    int limit = Math.min(close, end + 4000);
                    if (limit > end && (budget == null || budget.take(limit - end))) {
                        headRaw.add(new Object[] { hl, s.substring(end, limit) });
                    }
                }
                int blockId = -1;
                String id = attr(at, "id");
                if (id == null && "a".equals(name)) id = attr(at, "name");
                if (id != null && id.length() > 0 && (budget == null || budget.take(id.length()))) {
                    int n = idNames.size();
                    String type = (String.valueOf(attr(at, "epub:type")) + " " + String.valueOf(attr(at, "class")) + " " + String.valueOf(attr(at, "role"))).toLowerCase(Locale.US);
                    // 注释元素：aside，或 epub:type / class / role 带 note（footnote、endnote、rearnote……）。
                    // 但注释号本身（noteref、带 href 的 <a>）和回链（backlink、footnote-back）不是：从注释“返回正文”时要跳回去，
                    // 以前 pandoc 一类的书（<a id="fnref1" class="footnote-ref">）回链也弹出一个注释框
                    boolean note = "aside".equals(name) || type.contains("note") && !type.contains("noteref") && !type.contains("back")
                        && !type.contains("-ref") && !("a".equals(name) && attr(at, "href") != null);
                    boolean head = name.length() == 2 && name.charAt(0) == 'h' && name.charAt(1) >= '1' && name.charAt(1) <= '6';
                    idNames.add(id); idInfo.add(new int[] { note ? 1 : 0, block ? 1 : 0, head ? 1 : 0 });
                    out.append(MK).append('I').append(n).append(MK_END);
                    if (block && !selfClose) blockId = n;
                }
                if (block && !selfClose) {
                    List<Integer> st = blockStack.get(name);
                    if (blockId >= 0) {
                        if (st == null) { st = new ArrayList<Integer>(); blockStack.put(name, st); }
                        if (st.size() < 256) st.add(blockId);
                    } else if (st != null && !st.isEmpty() && st.size() < 256) {
                        st.add(-1);
                    }
                }
                if (("img".equals(name) || "image".equals(name)) && at.indexOf('=') >= 0) {
                    if (open >= 0) links.get(open).img = true;
                    String alt = attr(at, "alt");
                    String ty = (String.valueOf(attr(at, "class")) + " " + String.valueOf(attr(at, "epub:type"))).toLowerCase(Locale.US);
                    if (alt != null && ty.contains("note")) {
                        alt = clean(htmlToText(alt));
                        if (alt.length() >= 2 && (open < 0 || links.get(open).inline == null) &&
                            (budget == null || budget.take(alt.length()))) {
                            if (open >= 0) { links.get(open).inline = alt; }
                            else {   // 不在链接里的注释图：自己就是一个注释号（点了弹 alt 里的字）
                                Link k = new Link();
                                k.target = entry; k.noteref = true; k.img = true; k.inline = alt;
                                int ln = links.size();
                                links.add(k);
                                out.append(MK).append('L').append(ln).append(MK_END).append(MK).append('E').append(MK_END);
                            }
                        }
                    }
                    String src = picture(name, at);
                    if (src != null && open < 0 && !ty.contains("note") &&
                        (budget == null || budget.take(src.length()))) {
                        out.append(MK).append('G').append(imgSrc.size()).append(MK_END);
                        imgSrc.add(resolve(dir, pctDecode(src)));
                    }
                }
                String href = "a".equals(name) ? attr(at, "href") : null;
                if (href != null && href.length() > 0 && !P_SCHEME.matcher(href).matches()) {
                    if (open >= 0) { out.append(MK).append('E').append(MK_END); open = -1; aDepth = 0; }
                    if (budget != null && !budget.take(href.length())) {
                        out.append(s, start, end);
                        last = end;
                        continue;
                    }
                    Link k = new Link();
                    int hash = href.indexOf('#');
                    String file = hash >= 0 ? href.substring(0, hash) : href, frag = hash >= 0 ? href.substring(hash + 1) : "";
                    file = pctDecode(file); frag = pctDecode(frag);   // 不用 URLDecoder：它把 + 当空格（文件名里的 + 就对不上了）
                    String target = file.length() == 0 ? entry : resolve(dir, file);
                    k.target = frag.length() > 0 ? target + "#" + frag : target;
                    String type = (String.valueOf(attr(at, "epub:type")) + " " + String.valueOf(attr(at, "class")) + " " + String.valueOf(attr(at, "role"))).toLowerCase(Locale.US);
                    k.back = type.contains("back") || type.contains("return");   // backlink、footnote-back、doc-backlink、returnlink……
                    k.noteref = !k.back && (type.contains("noteref") || type.contains("footnote") || type.contains("endnote") || type.contains("-ref"));
                    k.img = type.contains("note");   // 多看的 class="duokan-footnote"：链接里没有字也是注释号
                    open = links.size();
                    links.add(k);
                    out.append(MK).append('L').append(open).append(MK_END);
                    if (selfClose) { out.append(MK).append('E').append(MK_END); open = -1; aDepth = 0; }
                } else if ("a".equals(name) && open >= 0 && !selfClose) {
                    aDepth++;
                }
            }
            out.append(s, start, end);
            last = end;
        } while (m.find());
        out.append(s, last, s.length());
        if (open >= 0) out.append(MK).append('E').append(MK_END);
        String marked = out.toString();
        out = null;
        m = null;
        s = null;
        html = null;
        marked = stripHtml(marked);
        // 拿掉标记、记下位置。只在标记的地方补做 stripHtml 本来会做的空白合并（标记把两个空格 / 换行隔开了），
        // 别处一个字都不动：没有链接的书得到的文字和以前完全一样
        StringBuilder t = new StringBuilder(marked.length());
        int[] idStart = new int[idNames.size()], idEnd = new int[idNames.size()];
        java.util.Arrays.fill(idStart, -1); java.util.Arrays.fill(idEnd, -1);
        int[] linkStart = new int[links.size()], linkEnd = new int[links.size()];
        java.util.Arrays.fill(linkStart, -1); java.util.Arrays.fill(linkEnd, -1);
        int cur = -1;
        boolean afterMark = false;
        List<Img> imgs = new ArrayList<Img>();
        int[] stOpen = { -1, -1, -1 };   // 粗、斜、标题 开始的位置
        int headLv = 0;
        List<int[]> sty = new ArrayList<int[]>();
        for (int i = 0; i < marked.length(); i++) {
            char ch = marked.charAt(i);
            if (ch == MK) {
                int e = marked.indexOf(MK_END, i);
                if (e < 0) break;
                char kind = marked.charAt(i + 1);
                int n = -1;
                try { if (e > i + 2) n = Integer.parseInt(marked.substring(i + 2, e)); } catch (NumberFormatException ignored) { }
                int pos = t.length();
                if (kind == 'I' && n >= 0 && n < idStart.length) idStart[n] = pos;
                else if (kind == 'X' && n >= 0 && n < idEnd.length) idEnd[n] = pos;
                else if (kind == 'L' && n >= 0 && n < linkStart.length) { linkStart[n] = pos; cur = n; }
                else if (kind == 'E' && cur >= 0) { linkEnd[cur] = pos; cur = -1; }
                else if (kind == 'B' || kind == 'T') { int k = kind == 'B' ? 0 : 1; if (stOpen[k] < 0) stOpen[k] = pos; }
                else if (kind == 'b' || kind == 't') {
                    int k = kind == 'b' ? 0 : 1;
                    if (stOpen[k] >= 0 && sty.size() < MAX_STYLES) sty.add(new int[] { stOpen[k], pos, k == 0 ? ST_BOLD : ST_ITALIC });
                    stOpen[k] = -1;
                }
                else if (kind == 'H' && n >= 1 && n <= 6) { stOpen[2] = pos; headLv = n; }
                else if (kind == 'h') {
                    if (stOpen[2] >= 0 && sty.size() < MAX_STYLES) sty.add(new int[] { stOpen[2], pos, ST_HEAD + headLv });
                    stOpen[2] = -1;
                }
                else if (kind == 'G' && n >= 0 && n < imgSrc.size() && inlineHere(t, marked, e + 1)) {
                    // 前后同一行里都有字的图（公式、分数）：跟着文字排（#288），不单独占一页
                    imgs.add(new Img(t.length(), imgSrc.get(n), true));
                    t.append(INL);
                }
                else if (kind == 'G' && n >= 0 && n < imgSrc.size()) {
                    // 插图单独占一行：前后都是换行（翻页时整页显示这张图，前后的字照常排）
                    int len = t.length();
                    if (len > 0 && t.charAt(len - 1) == ' ') { t.setLength(len - 1); len--; }
                    if (len > 0 && t.charAt(len - 1) != '\n') t.append('\n');
                    imgs.add(new Img(t.length(), imgSrc.get(n)));
                    t.append(IMG).append('\n');
                }
                i = e;
                afterMark = true;
                continue;
            }
            if (afterMark) {
                int len = t.length();
                char prev = len > 0 ? t.charAt(len - 1) : '\n';
                boolean ws = ch == ' ' || ch == '\t';
                if (len == 0 && (ws || ch == '\n')) continue;
                if (ws && (prev == ' ' || prev == '\n')) continue;
                if (ch == '\n' && prev == '\n' && len > 1 && t.charAt(len - 2) == '\n') continue;
                if (ch == '\n' && prev == ' ') { t.setLength(len - 1); }
                if (!ws && ch != '\n') afterMark = false;
            }
            t.append(ch);
        }
        int n = t.length();
        while (n > 0 && Character.isWhitespace(t.charAt(n - 1))) n--;
        t.setLength(n);
        c.text = t.toString();
        if (!imgs.isEmpty()) {
            List<Img> keep = new ArrayList<Img>(), inl = new ArrayList<Img>();
            for (Img g : imgs) if (g.pos < n) { if (g.inline) inl.add(g); else keep.add(g); }
            c.imgs = keep;
            if (!inl.isEmpty()) inlinePut(c.text, inl);
        }
        java.util.Map<String, int[]> ids = new java.util.HashMap<String, int[]>();
        for (int i = 0; i < idNames.size(); i++) {
            if (idStart[i] < 0 || ids.containsKey(idNames.get(i))) continue;
            int st = Math.min(idStart[i], n), en = idEnd[i] < 0 ? -1 : Math.min(idEnd[i], n);
            ids.put(idNames.get(i), new int[] { st, en, idInfo.get(i)[0], idInfo.get(i)[1], idInfo.get(i)[2] });
        }
        c.ids = ids;
        List<Link> kept = new ArrayList<Link>();
        for (int i = 0; i < links.size(); i++) {
            Link k = links.get(i);
            k.start = Math.min(linkStart[i], n); k.end = Math.min(linkEnd[i] < 0 ? linkStart[i] : linkEnd[i], n);
            if (k.start < 0) continue;
            while (k.start < k.end && Character.isWhitespace(c.text.charAt(k.start))) k.start++;
            while (k.end > k.start && Character.isWhitespace(c.text.charAt(k.end - 1))) k.end--;
            if (k.end <= k.start && !k.back && (k.img || k.inline != null) && (k.target.indexOf('#') > 0 || k.inline != null)) {
                // 没有字的链接：注释号是一张小图（多看格式 <a class="duokan-footnote"><img/></a> 很常见）。以前整个丢掉，这种注释根本点不开。
                // 只有链接里真有图（或者 class 带 note）才这样挂：多看注释框里那个空的回链 <a href="#…-back"></a> 以前也挂到了正文最后一个字上
                // 正文不能多出字（续读位置、书签都按字符位置记）：链接挂在它前面那个字上（行首就挂后面那个字），那个字画虚下划线、点了弹注释
                int p = Math.min(k.start, n);
                while (p > 0 && Character.isWhitespace(c.text.charAt(p - 1))) p--;
                if (p > 0) { k.start = p - 1; k.end = p; }
                else { p = Math.min(k.start, n); while (p < n && Character.isWhitespace(c.text.charAt(p))) p++; if (p < n) { k.start = p; k.end = p + 1; } }
                k.noteref = true;
            }
            if (k.end > k.start) kept.add(k);
        }
        c.links = kept;
        c.heads = findHeads(c.text, headRaw, budget);
        for (int k = 0; k < 3; k++) if (stOpen[k] >= 0 && sty.size() < MAX_STYLES) sty.add(new int[] { stOpen[k], n, k == 0 ? ST_BOLD : k == 1 ? ST_ITALIC : ST_HEAD + headLv });
        c.styles = packStyles(c.text, sty, c.heads);
        stylePut(c.text, c.styles);
        return c;
    }

    /** 一章最多记多少段样式（满了后面的不加粗，文字照常）。 */
    private static final int MAX_STYLES = 20000;
    /** Docs 转出来的粗体 / 斜体标签（FB2 的 strong / emphasis、Markdown、RTF）：只记样式，标签本身不占位置（不变成空格）。 */
    static final String ZB = "vd-b", ZI = "vd-i";
    private static final Pattern P_ZERO_TAG = Pattern.compile("</?vd-[bi]>");

    /** 标签名 → 粗体 1 / 斜体 2（span 另外看属性）。 */
    private static int styleKind(String name) {
        switch (name) {
            case "b": case "strong": case ZB: return 1;
            case "i": case "em": case "cite": case "dfn": case ZI: return 2;
            default: return 0;
        }
    }

    /** &lt;span&gt; 的 style / class 里写的粗斜体（多看、掌阅的书常用 class="bold"）。 */
    static int spanKind(String at) {
        if (at.indexOf('=') < 0) return 0;
        int k = 0;
        String st = attr(at, "style");
        if (st != null) {
            String v = st.toLowerCase(Locale.US).replace(" ", "");
            if (v.contains("font-weight:bold") || v.contains("font-weight:bolder") || v.matches(".*font-weight:[6-9]00.*")) k |= 1;
            if (v.contains("font-style:italic") || v.contains("font-style:oblique")) k |= 2;
        }
        String cl = attr(at, "class");
        if (cl != null) {
            String v = cl.toLowerCase(Locale.US);
            if (v.contains("bold") || v.contains("strong")) k |= 1;
            if (v.contains("italic") || v.contains("emph")) k |= 2;
        }
        return k;
    }

    /**
     * 记下的样式 → Chapter.styles：去掉两头的空白、空的不要、按起点排好。开头那个标题不是 h1~h6（class 带 title 的段落、“第X章”一行）时
     * 补一条 ST_CHAP（只到那一行的行尾），章首美化（R51）用。
     */
    static int[] packStyles(String text, List<int[]> sty, List<int[]> heads) {
        int n = text.length();
        List<int[]> out = new ArrayList<int[]>(sty.size() + 1);
        boolean headAtStart = false;
        for (int[] r : sty) {
            int a = Math.max(0, Math.min(r[0], n)), b = Math.max(0, Math.min(r[1], n));
            while (a < b && Character.isWhitespace(text.charAt(a))) a++;
            while (b > a && Character.isWhitespace(text.charAt(b - 1))) b--;
            if (b <= a) continue;
            out.add(new int[] { a, b, r[2] });
            if (r[2] > ST_HEAD && r[2] <= ST_HEAD + 6 && blankBefore(text, a)) headAtStart = true;
        }
        if (!headAtStart && heads != null && !heads.isEmpty()) {
            int a = heads.get(0)[0];
            if (a >= 0 && a < n && blankBefore(text, a)) {
                int e = text.indexOf('\n', a);
                if (e < 0) e = n;
                while (e > a && Character.isWhitespace(text.charAt(e - 1))) e--;
                if (e > a) out.add(new int[] { a, e, ST_CHAP });
            }
        }
        if (out.isEmpty()) return null;
        java.util.Collections.sort(out, new java.util.Comparator<int[]>() {
            @Override public int compare(int[] x, int[] y) { return x[0] != y[0] ? (x[0] < y[0] ? -1 : 1) : x[2] - y[2]; }
        });
        int[] o = new int[out.size() * 3];
        for (int i = 0; i < out.size(); i++) { int[] r = out.get(i); o[3 * i] = r[0]; o[3 * i + 1] = r[1]; o[3 * i + 2] = r[2]; }
        return o;
    }

    /** text[0, pos) 里只有空白和插图（pos 处是这一章的第一行字）；太远（2000 字以后）不算。 */
    static boolean blankBefore(String text, int pos) {
        if (pos > 2000) return false;
        for (int i = 0; i < pos; i++) {
            char ch = text.charAt(i);
            if (!Character.isWhitespace(ch) && ch != '\u3000' && ch != IMG) return false;
        }
        return true;
    }

    /**
     * &lt;img src&gt; / SVG 的 &lt;image xlink:href&gt;：要整页显示的插图的文件名；不是插图返回 null。
     * 不要的：没有地址的、data: / http: 这类外部地址、明确标了很小尺寸的（生僻字图、行内小图标：width / height 都不到 64）、
     * class 像是行内字图的（gaiji、char、emoji、icon、inline）。注释号的小图在调用处（在 &lt;a&gt; 里、class 带 note）已经排除。
     */
    static String picture(String name, String at) {
        if (!"img".equals(name) && !"image".equals(name)) return null;
        String src = "img".equals(name) ? attr(at, "src") : attr(at, "xlink:href");
        if (src == null && "image".equals(name)) src = attr(at, "href");
        if (src == null) return null;
        src = src.trim();
        if (src.length() == 0 || P_SCHEME.matcher(src).matches() && !src.startsWith(Mobi.REC)) return null;
        int q = src.indexOf('#'); if (q >= 0) src = src.substring(0, q);
        q = src.indexOf('?'); if (q >= 0) src = src.substring(0, q);
        if (src.length() == 0) return null;
        String cls = String.valueOf(attr(at, "class")).toLowerCase(Locale.US);
        if (cls.contains("gaiji") || cls.contains("char") || cls.contains("emoji") || cls.contains("icon") || cls.contains("inline")) return null;
        int w = px(attr(at, "width")), h = px(attr(at, "height"));
        if (w > 0 && w < 64 && (h <= 0 || h < 64) || h > 0 && h < 64 && w <= 0) return null;
        return src;
    }
    /**
     * 插图标记处是不是在一行字的中间：前面（已经排好的 t 的最后一个字）不是换行，后面（marked 里 from 之后、跳过空格和别的标记）
     * 到换行之前还有字。这样的图是行内的公式、分数、生僻字图，跟着文字排；单独一段的图照旧整页显示。
     */
    static boolean inlineHere(CharSequence t, String marked, int from) {
        int len = t.length();
        int b = len - 1;
        while (b >= 0 && (t.charAt(b) == ' ' || t.charAt(b) == '\t')) b--;
        if (b < 0 || t.charAt(b) == '\n' || t.charAt(b) == IMG) return false;
        for (int i = from; i < marked.length(); i++) {
            char ch = marked.charAt(i);
            if (ch == MK) { int e = marked.indexOf(MK_END, i); if (e < 0) return false; i = e; continue; }   // 链接 / 锚点 / 下一张图的标记跳过（连着几张公式图都算行内）
            if (ch == ' ' || ch == '\t' || ch == '\u00A0') continue;
            return ch != '\n' && ch != '\r';
        }
        return false;
    }

    /** "120" / "120px" → 120；百分比、em 等返回 -1（不知道多大）。 */
    private static int px(String v) {
        if (v == null) return -1;
        v = v.trim().toLowerCase(Locale.US);
        if (v.endsWith("px")) v = v.substring(0, v.length() - 2).trim();
        if (v.length() == 0 || v.length() > 6) return -1;
        for (int i = 0; i < v.length(); i++) if ((v.charAt(i) < '0' || v.charAt(i) > '9') && v.charAt(i) != '.') return -1;
        try { return (int) Float.parseFloat(v); } catch (NumberFormatException e) { return -1; }
    }

    /** 别的格式自己管插图（Docs：FB2 / MHT / 网页 / UMD 封面 / ZIP 里的书）：返回 null 表示不归它管，照旧按 zip 条目读。 */
    interface ResSource { byte[] read(File f, String name, int maxBytes); }
    static volatile ResSource extraRes;

    /** EPUB 里一个文件的原始字节（插图用）；读不到返回 null。最多 maxBytes。 */
    static byte[] readBytes(File f, String name, int maxBytes) {
        ResSource xr = extraRes;
        if (xr != null && name != null) { byte[] r = xr.read(f, name, maxBytes); if (r != null) return r; }
        if (name != null && name.startsWith(Mobi.REC)) return Mobi.resource(f, name, maxBytes);
        ZipFile z = null;
        try {
            z = new ZipFile(f);
            ZipEntry e = z.getEntry(name);
            if (e == null) { String d = pctDecode(name); if (!d.equals(name)) e = z.getEntry(d); }
            if (e == null) return null;
            InputStream in = z.getInputStream(e);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try {
                byte[] b = new byte[16384];
                int k;
                while ((k = in.read(b)) > 0) { bo.write(b, 0, k); if (bo.size() > maxBytes) return null; }
            } finally { try { in.close(); } catch (Exception ignored) { } }
            return bo.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            if (z != null) try { z.close(); } catch (Exception ignored) { }
        }
    }

    /** h1~h6 → 1~6；class / epub:type 带 title、chapter、heading 的 p / div → 3（note、subtitle 不算）。 */
    private static int headLevel(String name, String at) {
        if (name.length() == 2 && name.charAt(0) == 'h' && name.charAt(1) >= '1' && name.charAt(1) <= '6') return name.charAt(1) - '0';
        if (!"p".equals(name) && !"div".equals(name)) return 0;
        if (at.indexOf('=') < 0) return 0;
        String type = (String.valueOf(attr(at, "class")) + " " + String.valueOf(attr(at, "epub:type"))).toLowerCase(Locale.US);
        if (type.contains("note") || type.contains("subtitle")) return 0;
        return type.contains("title") || type.contains("chapter") || type.contains("heading") ? 3 : 0;
    }

    /**
     * 这个文件里的标题在 text 里的位置：标签标题按它的第一行字在 text 里往后找（不在文字里插标记：续读位置按字符记，文字一个字都不能变）；
     * 再加上“第X章”一类的短行。按位置排好。
     */
    static List<int[]> findHeads(String text, List<Object[]> headRaw) {
        return findHeads(text, headRaw, null);
    }

    private static List<int[]> findHeads(String text, List<Object[]> headRaw, MetadataBudget budget) {
        List<int[]> hs = new ArrayList<int[]>();
        int from = 0;
        int lastP = -1;
        for (Object[] r : headRaw) {
            String line = lineAt(stripHtml((String) r[1]), 0);
            if (line.endsWith("…")) line = line.substring(0, line.length() - 1);
            if (line.length() == 0) continue;
            int lv = (Integer) r[0];
            if (lastP >= 0 && text.startsWith(line, lastP)) {
                int[] prev = hs.get(hs.size() - 1);
                if (lv < prev[1]) prev[1] = lv;
                continue;
            }
            int p = text.indexOf(line, from);
            if (p < 0 && line.length() > 6) p = text.indexOf(line.substring(0, 6), from);
            if (p < 0) {
                String first = line.split(" ")[0];
                if (first.length() >= 2) {
                    int q = from;
                    while (q >= 0 && q < text.length()) {
                        int k = text.indexOf(first, q);
                        if (k < 0) break;
                        int ls = k > 0 ? text.lastIndexOf('\n', k - 1) + 1 : 0;
                        boolean atLineStart = true;
                        for (int j = ls; j < k; j++) {
                            char ch = text.charAt(j);
                            if (ch != ' ' && ch != '\u3000' && ch != '\t') { atLineStart = false; break; }
                        }
                        if (atLineStart) { p = k; break; }
                        q = k + 1;
                    }
                }
            }
            if (p < 0) continue;
            hs.add(new int[] { p, lv });
            lastP = p;
            from = p + 1;
        }
        int n = text.length();
        for (int i = 0; i < n; ) {
            int e = text.indexOf('\n', i);
            if (e < 0) e = n;
            int a = i;
            while (a < e && (text.charAt(a) == ' ' || text.charAt(a) == '\u3000' || text.charAt(a) == '\t')) a++;
            if (a < e && e - a <= 60) {
                char c0 = text.charAt(a);
                if (c0 == '第' || "序楔引尾后终番大Cc".indexOf(c0) >= 0) {
                    int lv = patLevel(clean(text.substring(a, e)));
                    if (lv > 0 && (budget == null || budget.take(0))) hs.add(new int[] { a, lv });
                }
            }
            i = e + 1;
        }
        if (hs.size() > 1) java.util.Collections.sort(hs, new java.util.Comparator<int[]>() {
            @Override public int compare(int[] x, int[] y) { return x[0] != y[0] ? (x[0] < y[0] ? -1 : 1) : 0; }
        });
        return hs;
    }

    // ------------------------------------------------------------------ 注释

    /** 弹出来的注释：文字（最多 NOTE_MAX 字），more = 后面还有（弹框里出“全文”） */
    static final class Note {
        final String text; final boolean more;
        Note(String text, boolean more) { this.text = text; this.more = more; }
        @Override public String toString() { return (more ? "+" : "") + text; }
    }
    static final int NOTE_MAX = 1500;

    /** 像注释号的链接文字：[1]、(2)、〔3〕、注1、[注]、①、¹、*、†、a…… */
    private static final String NOTE_NUM = "(?:[0-9０-９]{1,3}|[a-zA-Z]|[*＊†‡§※]{1,3}|[①-⑳⑴-⒇㈠-㈩]|[¹²³⁴-⁹⁰]{1,3}|[ⅰ-ⅹⅠ-Ⅹ]|[一二三四五六七八九十]{1,3})";
    private static final Pattern NOTE_MARK = Pattern.compile("^[\\[(（〔【<［⁽]?\\s*(?:(?:注|註|note|Note|NOTE)\\s*" + NOTE_NUM + "?|" + NOTE_NUM + ")\\s*[\\])）〕】>］⁾]?$");
    /** 注释正文里一行开头的注释号（[5]、（5）、注5、5.）：没有元素边界时，下一条注释从这里开始 */
    private static final Pattern NOTE_LEAD = Pattern.compile("^[ \\u3000\\t·]*(?:[\\[［(（〔【⁽]\\s*(?:注|註)?\\s*[0-9０-９]{1,3}\\s*[\\]］)）〕】⁾]|(?:注|註)\\s*[0-9０-９]{1,3}|[①-⑳⑴-⒇]|[0-9]{1,3}[.、．])");
    /** 回链的字：↩ ↑ ^ 返回 / 回到正文…… */
    private static final Pattern BACK_MARK = Pattern.compile("^[\\[(（〔【［]?\\s*(?:[↩↑⏎↵⤴⬆^︿]|返回|回到正文|返回正文|回正文|back|Back|return)[\\uFE0E\\uFE0F]?\\s*[\\])）〕】］]?$");

    static boolean noteMark(String label) { return label != null && label.length() > 0 && label.length() <= 8 && NOTE_MARK.matcher(label).matches(); }

    /** 这个位置前面（同一行里）只有空白、li 的“· ”或者开括号：是一行（一条注释）的开头 */
    static boolean lineStart(String t, int pos) {
        for (int i = Math.min(pos, t.length()) - 1; i >= 0; i--) {
            char ch = t.charAt(i);
            if (ch == '\n') return true;
            if (ch != ' ' && ch != '　' && ch != '\t' && ch != '·' && "[［(（〔【⁽".indexOf(ch) < 0) return false;
        }
        return true;
    }

    /**
     * 点了正文里的链接 k（链接的字 label），它指向 target 这一章里的 frag：是注释就返回注释的文字，不是注释（目录、回链、
     * 指向正文中间的锚点）或者取不出字就返回 null——调用方直接跳过去，不弹中间那个框。
     *
     * 算注释：目标是 aside / epub:type 或 class 带 note 的元素（footnote、endnote、rearnote……），或者链接像个注释号
     * （noteref、多看的注释图、[5] 这种字）而目标是一条注释的开头（一个块：p / li / div，或者一行开头的锚点）。
     * 指向一段正文中间的锚点的是回链（注释里的 [5] 跳回正文），跳回去。注释直接写在图片 alt 里的弹 alt。
     */
    static Note note(Link k, String label, Chapter target, String frag) {
        if (k == null || k.back) return null;
        int[] info = target == null || frag == null || frag.length() == 0 ? null : target.ids.get(frag);
        Note n = null;
        if (info != null) {
            boolean heading = info.length > 4 && info[4] == 1;
            boolean entry = info[3] == 1 && !heading || lineStart(target.text, info[0]);
            boolean marker = k.noteref || k.img || noteMark(label) || info[3] == 1 && !heading && label != null && label.length() <= 6;
            if (info[2] == 1 || marker && entry) n = noteAt(target, info, label);
        }
        if ((n == null || n.text.length() == 0) && k.inline != null) n = new Note(k.inline.length() > NOTE_MAX ? k.inline.substring(0, NOTE_MAX) + "…" : k.inline, false);
        return n == null || n.text.length() == 0 ? null : n;
    }

    /**
     * 注释的文字：块级元素（aside / li / p / div）到它结束为止；目标是段落里的锚点（结束不知道）就到这一段结束（空一行）。
     * 两种都在下一条注释开始的地方截住：后面一行开头的另一个锚点 / 注释号链接 / “[6]”一类的字（一串 div、只隔一个换行的
     * 注释以前一下子带上后面几十条）。开头的回链（“[5]”、↩）和 li 的“· ”去掉，结尾的回链（↩、返回）也去掉。
     */
    static Note noteAt(Chapter c, int[] info, String label) {
        if (c == null || info == null) return null;
        String t = c.text;
        int L = t.length();
        int st = Math.max(0, Math.min(L, info[0]));
        int en = info[1] > st ? Math.min(info[1], L) : -1;
        if (en < 0) { en = t.indexOf('\n', st + 1); if (en < 0) en = L; }
        int b = st;
        while (b < en && (Character.isWhitespace(t.charAt(b)) || t.charAt(b) == '　' || t.charAt(b) == '·')) b++;
        // 下一条注释：这一条第一行之后、一行开头的锚点 / 链接 / 注释号（li 的开头是“\n· ”：从第一个字算起）
        int nl = t.indexOf('\n', b);
        if (nl >= 0 && nl < en) {
            int next = en;
            for (int[] v : c.ids.values()) if (v[0] > nl && v[0] < next && lineStart(t, v[0])) next = v[0];
            for (Link k : c.links) if (k.start > nl && k.start < next && lineStart(t, k.start) && noteMark(t.substring(k.start, k.end).trim())) next = k.start;
            for (int i = nl; i >= 0 && i < next; i = t.indexOf('\n', i + 1)) {
                Matcher m = NOTE_LEAD.matcher(t.substring(i + 1, Math.min(next, i + 24)));
                if (m.lookingAt()) { next = i + 1; break; }
            }
            // 往回退到那一行的开头（“· ”、括号不留在上一条后面）
            while (next > b && next < en && t.charAt(next - 1) != '\n') next--;
            if (next > b) en = Math.min(en, next);
        }
        // 开头：空白、“· ”（上面已经跳过），然后是回链 / 注释号
        st = b;
        for (Link k : c.links) {
            if (k.start > b || k.end <= b || k.end > en) continue;
            String l = t.substring(k.start, k.end).trim();
            if (k.back || noteMark(l) || BACK_MARK.matcher(l).matches() || l.equals(label)) { b = k.end; break; }
        }
        String lab = label == null ? "" : label.trim();
        if (b == st || b < en && lineStart(t, b)) {
            String rest = t.substring(b, Math.min(en, b + 24));
            if (lab.length() > 0 && rest.startsWith(lab)) b += lab.length();
            else if (noteMark(lab)) {
                String core = lab.replaceAll("[\\[\\]()（）〔〕【】<>［］⁽⁾\\s]|注|註", "");
                if (core.length() > 0) {
                    Matcher m = Pattern.compile("^[\\[［(（〔【<⁽]?\\s*(?:注|註)?\\s*" + Pattern.quote(core) + "\\s*[\\]］)）〕】>⁾]?").matcher(rest);
                    if (m.lookingAt() && m.end() > 0) b += m.end();
                }
            }
        }
        while (b < en && (Character.isWhitespace(t.charAt(b)) || "\u3000·.．、:：]］)）〕】⁾".indexOf(t.charAt(b)) >= 0)) b++;
        // 结尾的回链
        int e = en;
        while (e > b && Character.isWhitespace(t.charAt(e - 1))) e--;
        for (Link k : c.links) {
            if (k.start < b || k.end > e || k.end < e - 1) continue;
            String l = t.substring(k.start, k.end).trim();
            if (k.back || BACK_MARK.matcher(l).matches()) { e = k.start; break; }
        }
        boolean more = e - b > NOTE_MAX;
        if (more) e = b + NOTE_MAX;
        if (e <= b) return new Note("", false);
        String s = t.substring(b, e).trim();
        if (s.startsWith("· ")) s = s.substring(2).trim();
        if (more) s += "…";
        return new Note(s, more);
    }

    static String stripHtml(String s) {
        if (s.indexOf("vd-") >= 0) s = replaceLiteral(s, P_ZERO_TAG, "");   // Docs 的粗斜体标签：不占位置（标题、注释框的字和以前一样）
        s = replaceLiteral(s, P_COMMENT, " ");
        s = replaceLiteral(s, P_STRIP0, " ");
        s = replaceLiteral(s, P_STRIP1, " ");
        s = replaceLiteral(s, P_STRIP2, " ");
        // HTML 源码里的原始换行/缩进不是断行，先折叠为空格，避免与 </p> 的换行叠加成 2-3 行空白
        s = replaceLiteral(s, P_RAW_NL, " ");
        s = replaceLiteral(s, P_STRIP3, "\n");
        s = replaceLiteral(s, P_STRIP4, "\n");
        s = replaceLiteral(s, P_STRIP5, "\n");
        s = replaceLiteral(s, P_STRIP6, "\n\n");
        s = replaceLiteral(s, P_STRIP7, "\n· ");
        s = replaceLiteral(s, P_STRIP8, " ");
        s = htmlToText(s);
        s = replaceLiteral(s, P_STRIP9, " ");
        s = replaceLiteral(s, P_STRIP10, "\n");
        s = replaceLiteral(s, P_TRAIL_WS, "\n");
        s = replaceLiteral(s, P_STRIP11, "\n\n");
        return s.trim();
    }

    // All these substitutions shrink the matched range. Pre-sizing avoids retaining
    // a geometrically grown buffer while normalizing a large logical chapter.
    private static String replaceLiteral(String input, Pattern pattern, String replacement) {
        Matcher match = pattern.matcher(input);
        if (!match.find()) return input;
        StringBuilder result = new StringBuilder(input.length());
        int from = 0;
        do {
            result.append(input, from, match.start()).append(replacement);
            from = match.end();
        } while (match.find());
        return result.append(input, from, input.length()).toString();
    }

    static String htmlToText(String s) {
        if (s == null || s.indexOf('&') < 0) return s == null ? "" : s;
        s = s.replace("&nbsp;", " ").replace("&ensp;", " ").replace("&emsp;", "\u3000").replace("&thinsp;", " ")
             .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
             .replace("&mdash;", "\u2014").replace("&ndash;", "\u2013").replace("&hellip;", "\u2026")
             .replace("&ldquo;", "\u201C").replace("&rdquo;", "\u201D").replace("&lsquo;", "\u2018").replace("&rsquo;", "\u2019")
             .replace("&middot;", "\u00B7").replace("&bull;", "\u2022").replace("&copy;", "\u00A9").replace("&reg;", "\u00AE").replace("&trade;", "\u2122")
             .replace("&times;", "\u00D7").replace("&divide;", "\u00F7").replace("&plusmn;", "\u00B1").replace("&deg;", "\u00B0")
             .replace("&laquo;", "\u00AB").replace("&raquo;", "\u00BB");
        if (s.indexOf("&#") >= 0) {
            Matcher m = P_NUMENT.matcher(s);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                try {
                    int cp = Integer.parseInt(m.group(2), m.group(1).length() > 0 ? 16 : 10);
                    if (cp <= 0 || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) {
                        m.appendReplacement(sb, "");
                    } else {
                        m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(cp))));
                    }
                } catch (Exception e) {
                    m.appendReplacement(sb, "");
                }
            }
            m.appendTail(sb);
            s = sb.toString();
        }
        return s.replace("&amp;", "&");
    }
}
