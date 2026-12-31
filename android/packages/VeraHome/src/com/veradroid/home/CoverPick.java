package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 书的封面图从哪里来（纯 Java，tests-jvm/CoverPickTest 直接测；解码、缩放在 Books / Covers 里做）：
 *   EPUB  OPF 里 meta name=cover → manifest 那一项；否则 properties="cover-image"；否则名字里带 cover 的图；否则第一张图
 *   MOBI / AZW3  EXTH 201（Mobi.cover）
 *   FB2   &lt;coverpage&gt;&lt;image l:href="#id"/&gt; → &lt;binary id="id"&gt;base64&lt;/binary&gt;
 *   DOCX  docProps/thumbnail.jpeg（Word 存盘时可选的缩略图；正文解析是 D1 批的事，这里只读这一个条目）
 *   PDF   第一页（PdfRenderer，只能在 Android 上，见 Books.pdfCover）
 * “用书里第一张插图”：EPUB 按书脊顺序找正文里第一张不是封面、也不是小图标的图；FB2 取正文里第一张不是封面的图。
 * 另外放着几样和封面有关的纯计算：磁盘缓存的文件名、文字封面的版式、内存缓存的上限。
 */
final class CoverPick {
    private CoverPick() { }

    static final int MAX_BYTES = 8 * 1024 * 1024;
    /** 小于这个字节数的图当成装饰（分隔线、生僻字图、小图标），不拿来当插图 */
    static final int MIN_ILLUSTRATION = 6 * 1024;

    private static String ext(File f) {
        String n = f.getName().toLowerCase(Locale.US);
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(dot + 1) : "";
    }

    /** 书里自带的封面图（原始字节）；没有 / 格式不支持 / PDF（要渲染）返回 null。 */
    static byte[] embedded(File f) {
        String e = ext(f);
        try {
            if ("epub".equals(e)) return epubCover(f);
            if ("fb2".equals(e)) return fb2Image(f, true);
            if ("docx".equals(e)) return docxThumb(f);
            if ("mobi".equals(e) || "azw3".equals(e) || "azw".equals(e) || "prc".equals(e)) return Mobi.cover(f, MAX_BYTES);
        } catch (Throwable ignored) { }
        return null;
    }

    /** 书里第一张插图（不是封面）。支持 EPUB、FB2；别的格式返回 null。 */
    static byte[] firstIllustration(File f) {
        String e = ext(f);
        try {
            if ("epub".equals(e)) return epubFirstIllustration(f);
            if ("fb2".equals(e)) return fb2Image(f, false);
        } catch (Throwable ignored) { }
        return null;
    }

    static boolean canIllustrate(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        return n.endsWith(".epub") || n.endsWith(".fb2");
    }

    // ------------------------------------------------------------------ EPUB

    static final class Opf {
        String path = "", base = "";
        String xml = "";
        final Map<String, String> items = new LinkedHashMap<String, String>();   // id -> href
        final Map<String, String> types = new LinkedHashMap<String, String>();   // id -> media-type
        final List<String> spine = new ArrayList<String>();                      // idref
        String coverHref;
    }

    static Opf opf(ZipFile z) {
        Opf o = new Opf();
        String container = text(z, "META-INF/container.xml", 256 * 1024);
        String p = container == null ? null : attr(firstTag(container, "rootfile"), "full-path");
        if (p == null) {
            java.util.Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (n.toLowerCase(Locale.US).endsWith(".opf")) { p = n; break; }
            }
        }
        if (p == null) return o;
        o.path = p;
        o.base = p.contains("/") ? p.substring(0, p.lastIndexOf('/') + 1) : "";
        String xml = text(z, p, 4 * 1024 * 1024);
        if (xml == null) return o;
        o.xml = xml;
        Matcher im = Pattern.compile("(?is)<(?:\\w+:)?item\\b[^>]*>").matcher(xml);
        String propCover = null;
        while (im.find()) {
            String t = im.group();
            String id = attr(t, "id"), href = attr(t, "href");
            if (id == null || href == null) continue;
            o.items.put(id, href);
            String mt = attr(t, "media-type");
            if (mt != null) o.types.put(id, mt.toLowerCase(Locale.US));
            String props = attr(t, "properties");
            if (propCover == null && props != null && props.contains("cover-image")) propCover = href;
        }
        Matcher sm = Pattern.compile("(?is)<(?:\\w+:)?itemref\\b[^>]*>").matcher(xml);
        while (sm.find()) { String r = attr(sm.group(), "idref"); if (r != null) o.spine.add(r); }
        // 1. <meta name="cover" content="id">（属性顺序不定）
        Matcher mm = Pattern.compile("(?is)<(?:\\w+:)?meta\\b[^>]*>").matcher(xml);
        while (mm.find() && o.coverHref == null) {
            String t = mm.group();
            if (!"cover".equalsIgnoreCase(attr(t, "name"))) continue;
            String id = attr(t, "content");
            if (id == null) continue;
            String h = o.items.get(id);
            if (h == null && isImage(id)) h = id;   // 有的书直接把文件名写在 content 里
            if (h != null && isImage(h)) o.coverHref = h;
        }
        // 2. EPUB3 properties="cover-image"
        if (o.coverHref == null && propCover != null) o.coverHref = propCover;
        // 3. 名字里带 cover 的图
        if (o.coverHref == null) for (String h : o.items.values()) if (isImage(h) && h.toLowerCase(Locale.US).contains("cover")) { o.coverHref = h; break; }
        // 4. 第一张图
        if (o.coverHref == null) for (String h : o.items.values()) if (isImage(h)) { o.coverHref = h; break; }
        return o;
    }

    static boolean isImage(String href) {
        String lo = href.toLowerCase(Locale.US);
        int q = lo.indexOf('?'); if (q >= 0) lo = lo.substring(0, q);
        return lo.endsWith(".jpg") || lo.endsWith(".jpeg") || lo.endsWith(".png") || lo.endsWith(".gif") || lo.endsWith(".webp") || lo.endsWith(".bmp");
    }

    /** zip 里实际的条目名：先按百分号解码后的路径找，再按原样找。 */
    static String entry(ZipFile z, String base, String href) {
        if (href == null) return null;
        int hash = href.indexOf('#'); if (hash >= 0) href = href.substring(0, hash);
        String[] tries = { resolve(Epub.pctDecode(base), Epub.pctDecode(href)), resolve(base, href), Epub.pctDecode(href), href };
        for (String t : tries) if (t.length() > 0 && z.getEntry(t) != null) return t;
        return null;
    }

    static byte[] epubCover(File f) throws Exception {
        ZipFile z = new ZipFile(f);
        try {
            Opf o = opf(z);
            String e = entry(z, o.base, o.coverHref);
            return e == null ? null : bytes(z, e, MAX_BYTES);
        } finally { try { z.close(); } catch (Throwable ignored) { } }
    }

    private static final Pattern P_IMG = Pattern.compile("(?is)<(?:img\\b[^>]*?\\bsrc|(?:svg:)?image\\b[^>]*?\\b(?:xlink:)?href)\\s*=\\s*[\"']([^\"']+)[\"']");

    /** 按书脊顺序翻正文（最多前 40 个文件），第一张不是封面、不太小的图。 */
    static byte[] epubFirstIllustration(File f) throws Exception {
        ZipFile z = new ZipFile(f);
        try {
            Opf o = opf(z);
            String cover = entry(z, o.base, o.coverHref);
            int seen = 0;
            for (String id : o.spine) {
                if (++seen > 40) break;
                String href = o.items.get(id);
                String doc = entry(z, o.base, href);
                if (doc == null) continue;
                String html = text(z, doc, 2 * 1024 * 1024);
                if (html == null) continue;
                String dir = doc.contains("/") ? doc.substring(0, doc.lastIndexOf('/') + 1) : "";
                Matcher m = P_IMG.matcher(html);
                while (m.find()) {
                    String src = m.group(1).trim();
                    if (src.startsWith("data:") || src.startsWith("http")) continue;
                    String e = entry(z, dir, src);
                    if (e == null || e.equals(cover)) continue;
                    ZipEntry ze = z.getEntry(e);
                    if (ze.getSize() >= 0 && ze.getSize() < MIN_ILLUSTRATION) continue;
                    byte[] b = bytes(z, e, MAX_BYTES);
                    if (b != null && b.length >= MIN_ILLUSTRATION) return b;
                }
            }
            return null;
        } finally { try { z.close(); } catch (Throwable ignored) { } }
    }

    // ------------------------------------------------------------------ DOCX

    static byte[] docxThumb(File f) throws Exception {
        ZipFile z = new ZipFile(f);
        try {
            for (String n : new String[] { "docProps/thumbnail.jpeg", "docProps/thumbnail.jpg", "docProps/thumbnail.png" }) {
                if (z.getEntry(n) != null) return bytes(z, n, MAX_BYTES);
            }
            return null;
        } finally { try { z.close(); } catch (Throwable ignored) { } }
    }

    // ------------------------------------------------------------------ FB2

    /** cover=true：&lt;coverpage&gt; 指的那张；false：正文里第一张不是封面的图。FB2 的图在文件末尾，读整个文件（上限 24 MB）。 */
    static byte[] fb2Image(File f, boolean cover) throws Exception {
        if (f.length() > 24L * 1024 * 1024) return null;
        byte[] raw = readAll(f, (int) f.length());
        // 图片数据是 ASCII（base64），标签名也是：按 ISO-8859-1 看，不用管书的编码
        String s = new String(raw, "ISO-8859-1");
        String coverId = null;
        Matcher cp = Pattern.compile("(?is)<coverpage\\b[^>]*>(.*?)</coverpage>").matcher(s);
        if (cp.find()) coverId = imageRef(cp.group(1));
        String want = coverId;
        if (!cover) {
            want = null;
            int bodyAt = s.indexOf("<body");
            if (bodyAt < 0) return null;
            Matcher im = Pattern.compile("(?is)<image\\b[^>]*>").matcher(s);
            im.region(bodyAt, s.length());
            while (im.find()) {
                String id = imageRef(im.group());
                if (id != null && !id.equals(coverId)) {
                    byte[] b = fb2Binary(s, id);
                    if (b != null && b.length >= MIN_ILLUSTRATION) return b;
                }
            }
            return null;
        }
        return want == null ? null : fb2Binary(s, want);
    }

    private static String imageRef(String tagOrBlock) {
        Matcher m = Pattern.compile("(?is)<image\\b[^>]*?\\b[\\w]*:?href\\s*=\\s*[\"']#?([^\"']+)[\"']").matcher(tagOrBlock);
        return m.find() ? m.group(1) : null;
    }

    private static byte[] fb2Binary(String s, String id) {
        Matcher m = Pattern.compile("(?is)<binary\\b[^>]*\\bid\\s*=\\s*[\"']" + Pattern.quote(id) + "[\"'][^>]*>(.*?)</binary>").matcher(s);
        if (!m.find()) return null;
        return base64(m.group(1));
    }

    /** 宽松的 base64 解码（跳过换行、空格；API 25 没有 java.util.Base64）。 */
    static byte[] base64(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length() * 3 / 4);
        int acc = 0, bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int v;
            if (c >= 'A' && c <= 'Z') v = c - 'A';
            else if (c >= 'a' && c <= 'z') v = c - 'a' + 26;
            else if (c >= '0' && c <= '9') v = c - '0' + 52;
            else if (c == '+' || c == '-') v = 62;
            else if (c == '/' || c == '_') v = 63;
            else if (c == '=') break;
            else continue;
            acc = (acc << 6) | v;
            bits += 6;
            if (bits >= 8) { bits -= 8; out.write((acc >> bits) & 0xff); }
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ 缓存键、文字封面版式、内存上限

    /** 磁盘缓存里缩好的封面的文件名：路径 + 修改时间 + 大小 + 尺寸，书一变（被替换、重新下载）就换一张。和老版本同一个算法，升级后不用重做。 */
    static String cacheKey(String path, long mtime, long size, int w, int h) {
        return Integer.toHexString((path + ":" + mtime + ":" + size + ":" + w + "x" + h).hashCode());
    }

    /** 文字封面的图案（0..n-1）：只看书名，同一本书永远一样。 */
    static int pattern(String title, int n) {
        String t = title == null ? "" : title;
        return n <= 0 ? 0 : (t.hashCode() & 0x7fffffff) % n;
    }

    /** 文字封面的书名字号（相对封面宽度的百分比，再按长度缩）：短书名大字，长书名小字，下限保证墨水屏上看得清。 */
    static float titleScale(String title) {
        int n = title == null ? 0 : title.codePointCount(0, title.length());
        if (n <= 4) return 0.17f;
        if (n <= 8) return 0.14f;
        if (n <= 14) return 0.115f;
        return 0.095f;
    }

    /**
     * 内存里的封面最多占多少字节：按屏幕大小算（一屏 RGB_565 的字节数的几倍），再不超过进程堆上限的 1/8。
     * 512 MB 机型（lowRam）只留一屏半，其余三屏。PW6（1236×1648）：一屏约 4 MB → 一般 12 MB、512 MB 机型 6 MB。
     */
    static long memBudget(int screenW, int screenH, boolean lowRam, int heapMb) {
        long screen = (long) Math.max(1, screenW) * Math.max(1, screenH) * 2;
        long want = lowRam ? screen * 3 / 2 : screen * 3;
        long cap = heapMb > 0 ? (long) heapMb * 1024 * 1024 / 8 : want;
        long floor = 2L * 1024 * 1024;
        return Math.max(floor, Math.min(want, cap));
    }

    // ------------------------------------------------------------------ zip / xml helpers

    private static byte[] bytes(ZipFile z, String name, int max) throws Exception {
        ZipEntry e = z.getEntry(name);
        if (e == null) return null;
        InputStream in = z.getInputStream(e);
        try { return read(in, max); } finally { try { in.close(); } catch (Throwable ignored) { } }
    }

    private static String text(ZipFile z, String name, int max) {
        try {
            String e = z.getEntry(name) != null ? name : Epub.pctDecode(name);
            byte[] b = bytes(z, e, max);
            return b == null ? null : Epub.decodeText(b, b.length);
        } catch (Throwable t) { return null; }
    }

    private static byte[] read(InputStream in, int max) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[32768];
        int r;
        while ((r = in.read(buf)) > 0) { bo.write(buf, 0, r); if (bo.size() > max) return null; }
        return bo.toByteArray();
    }

    private static byte[] readAll(File f, int n) throws Exception {
        byte[] b = new byte[n];
        FileInputStream in = new FileInputStream(f);
        try { int got = 0; while (got < n) { int r = in.read(b, got, n - got); if (r < 0) break; got += r; } } finally { in.close(); }
        return b;
    }

    private static String firstTag(String xml, String name) {
        Matcher m = Pattern.compile("(?is)<(?:\\w+:)?" + name + "\\b[^>]*>").matcher(xml);
        return m.find() ? m.group() : "";
    }

    static String attr(String tag, String name) {
        if (tag == null) return null;
        Matcher m = Pattern.compile("(?is)(?:^|[\\s\"'/])" + Pattern.quote(name) + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')").matcher(tag);
        if (!m.find()) return null;
        return m.group(1) != null ? m.group(1) : m.group(2);
    }

    static String resolve(String base, String href) {
        String p = href.startsWith("/") ? href.substring(1) : base + href;
        String[] parts = p.split("/");
        ArrayList<String> out = new ArrayList<String>();
        for (String part : parts) {
            if (part.length() == 0 || part.equals(".")) continue;
            if (part.equals("..")) { if (!out.isEmpty()) out.remove(out.size() - 1); }
            else out.add(part);
        }
        StringBuilder sb = new StringBuilder();
        for (String part : out) { if (sb.length() > 0) sb.append('/'); sb.append(part); }
        return sb.toString();
    }

    /**
     * 解码采样率：2 的幂，取最小的那个，使解出来的图不超过目标的 2 倍（留余量缩放后还清楚）。
     * 封面（Books.fromBytes）和桌面固定格子的图标（IconPick.tileBitmap）共用。
     */
    static int sampleSize(int w, int h, int tw, int th) {
        if (w <= 0 || h <= 0) return 1;
        tw = Math.max(1, tw); th = Math.max(1, th);
        int s = 1;
        while (s < (1 << 12) && (w / s > tw * 2 || h / s > th * 2)) s *= 2;
        return s;
    }
}
