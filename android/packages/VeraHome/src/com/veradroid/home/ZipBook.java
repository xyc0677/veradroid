package com.veradroid.home;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * ZIP 里的书（.fb2.zip、网上下的“书名.zip”里装着 TXT / EPUB……）。
 * 只有一本：解到缓存目录（java.io.tmpdir/vdzip，Android 上就是应用自己的 cache）直接按那本书的格式读；
 * 有好几本：拼成一本，第一页是“压缩包里的书”的列表（点书名跳过去），目录里每本书一条、下面是它自己的目录。
 * 插图：Epub.readBytes → Docs.resource → 这里，转去读解出来的那本书。
 */
final class ZipBook {
    private ZipBook() { }

    /** 压缩包里认作书的文件（PDF / KFX / 压缩包里再套压缩包不算）。 */
    static boolean bookName(String name) {
        String n = name.toLowerCase(Locale.US);
        int slash = n.lastIndexOf('/');
        String leaf = slash >= 0 ? n.substring(slash + 1) : n;
        if (leaf.startsWith(".") || n.startsWith("__macosx/") || n.contains("/__macosx/")) return false;
        return n.endsWith(".epub") || n.endsWith(".txt") || n.endsWith(".fb2") || n.endsWith(".mobi") || n.endsWith(".azw3") || n.endsWith(".azw")
            || n.endsWith(".prc") || n.endsWith(".docx") || n.endsWith(".odt") || n.endsWith(".umd") || n.endsWith(".rtf") || n.endsWith(".md")
            || n.endsWith(".markdown") || n.endsWith(".html") || n.endsWith(".htm") || n.endsWith(".xhtml") || n.endsWith(".mht") || n.endsWith(".mhtml");
    }

    /** 打开压缩包：文件名不是 UTF-8 的（Windows 中文压缩软件打的包是 GBK）换 GBK 再开。 */
    static ZipFile open(File f) throws Exception {
        ZipFile z;
        try { z = new ZipFile(f); }
        catch (java.util.zip.ZipException e) {
            // 有的 Java 打开时就校验文件名：GBK 文件名直接报“坏的条目名”，换 GBK 再试一次
            try { return new ZipFile(f, Charset.forName("GBK")); }
            catch (java.util.zip.ZipException e2) { throw new Exception("压缩包损坏，打不开"); }
        }
        try {
            for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) en.nextElement().getName();
            return z;
        } catch (IllegalArgumentException bad) {
            try { z.close(); } catch (Exception ignored) { }
            return new ZipFile(f, Charset.forName("GBK"));
        }
    }

    /** 压缩包里的书，按路径排好（同一个压缩包每次顺序一样：插图按序号找书）。 */
    static List<ZipEntry> books(ZipFile z) {
        List<ZipEntry> out = new ArrayList<ZipEntry>();
        for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
            ZipEntry e = en.nextElement();
            if (!e.isDirectory() && bookName(e.getName())) out.add(e);
        }
        java.util.Collections.sort(out, new java.util.Comparator<ZipEntry>() {
            @Override public int compare(ZipEntry a, ZipEntry b) { return a.getName().compareTo(b.getName()); }
        });
        return out;
    }

    static File cacheDir() {
        File d = new File(System.getProperty("java.io.tmpdir", "/tmp"), "vdzip");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    /** 单本最多解多大。 */
    static final long MAX_INNER = 256L * 1024 * 1024;

    private static String key(File zip) { String k = Epub.cacheName(zip); return k.endsWith(".toc") ? k.substring(0, k.length() - 4) : k; }

    /** 第 idx 本解到缓存（已经解过、大小对得上就直接用）。 */
    static File extract(File zip, ZipFile z, ZipEntry e, int idx) throws Exception {
        String n = e.getName().toLowerCase(Locale.US);
        String ext = n.substring(n.lastIndexOf('.'));
        File out = new File(cacheDir(), key(zip) + "-" + idx + ext);
        if (out.isFile() && (e.getSize() < 0 || out.length() == e.getSize())) { out.setLastModified(System.currentTimeMillis()); return out; }
        if (e.getSize() > MAX_INNER) throw new Exception("压缩包里的书太大（超过 256 MB）");
        trim();
        File tmp = new File(out.getPath() + ".part");
        InputStream in = z.getInputStream(e);
        FileOutputStream o = new FileOutputStream(tmp);
        long total = 0;
        boolean ok = false;
        try {
            byte[] buf = new byte[65536];
            int k;
            while ((k = in.read(buf)) > 0) { o.write(buf, 0, k); total += k; if (total > MAX_INNER) throw new Exception("压缩包里的书太大（超过 256 MB）"); }
            ok = true;
        } catch (java.util.zip.ZipException trunc) {
            ok = total > 0;   // 压缩包截断：解出多少用多少（TXT / FB2 能读前面一部分）
        } catch (java.io.EOFException trunc) {
            ok = total > 0;
        } finally {
            try { in.close(); } catch (Exception ignored) { }
            o.close();
        }
        if (!ok) { tmp.delete(); throw new Exception("压缩包损坏，书解不出来"); }
        if (!tmp.renameTo(out)) { tmp.delete(); throw new Exception("缓存目录写不进去"); }
        return out;
    }

    /** 缓存里只留最近用过的 4 个压缩包解出来的书。 */
    private static void trim() {
        File[] fs = cacheDir().listFiles();
        if (fs == null) return;
        java.util.Map<String, Long> groups = new java.util.HashMap<String, Long>();
        for (File f : fs) {
            String n = f.getName();
            int dash = n.lastIndexOf('-');
            if (dash <= 0) continue;
            String g = n.substring(0, dash);
            Long t = groups.get(g);
            if (t == null || f.lastModified() > t) groups.put(g, f.lastModified());
        }
        if (groups.size() < 4) return;
        List<java.util.Map.Entry<String, Long>> l = new ArrayList<java.util.Map.Entry<String, Long>>(groups.entrySet());
        java.util.Collections.sort(l, new java.util.Comparator<java.util.Map.Entry<String, Long>>() {
            @Override public int compare(java.util.Map.Entry<String, Long> a, java.util.Map.Entry<String, Long> b) { return Long.compare(b.getValue(), a.getValue()); }
        });
        for (int i = 3; i < l.size(); i++) for (File f : fs) if (f.getName().startsWith(l.get(i).getKey() + "-")) f.delete();
    }

    /** 解出来的一本书 → Book（按它自己的格式）。 */
    static Epub.Book loadInner(File inner, String name) throws Exception {
        String n = inner.getName().toLowerCase(Locale.US);
        if (n.endsWith(".epub")) return Epub.load(inner);
        if (Mobi.isMobi(n)) return Mobi.load(inner);
        if (n.endsWith(".txt")) return Docs.txtBook(Docs.readText(inner, Docs.MAX_DOC_BYTES), name);
        return Docs.load(inner);
    }

    static String leaf(String entry) { String s = entry.substring(entry.lastIndexOf('/') + 1); return Docs.base(s); }

    static Epub.Book load(File zip) throws Exception {
        ZipFile z = open(zip);
        try {
            List<ZipEntry> list = books(z);
            if (list.isEmpty()) throw new Exception("压缩包里没有能读的书（支持 TXT、EPUB、FB2、MOBI、DOCX、ODT、UMD、RTF、Markdown、网页）");
            if (list.size() == 1) return loadInner(extract(zip, z, list.get(0), 0), leaf(list.get(0).getName()));
            return many(zip, z, list);
        } finally { try { z.close(); } catch (Exception ignored) { } }
    }

    static final int MAX_BOOKS = 60;

    /** 好几本：拼成一本。第一章是书单（每本一个链接），每本的章节 entry 前加 zN/，插图前加 zipbook:N:。 */
    private static Epub.Book many(File zip, ZipFile z, List<ZipEntry> list) throws Exception {
        Epub.Book all = new Epub.Book();
        List<String> names = new ArrayList<String>(), firsts = new ArrayList<String>(), why = new ArrayList<String>();
        long total = 0;
        List<Epub.TocItem> toc = new ArrayList<Epub.TocItem>();
        List<Epub.Chapter> chs = new ArrayList<Epub.Chapter>();
        for (int i = 0; i < list.size(); i++) {
            String name = leaf(list.get(i).getName());
            names.add(name);
            firsts.add(null);
            if (i >= MAX_BOOKS || total >= Epub.MAX_CHARS) { why.add("太多 / 太大，没有载入：请解压后分别打开"); all.truncated = true; continue; }
            Epub.Book b;
            try { b = loadInner(extract(zip, z, list.get(i), i), name); }
            catch (Throwable t) { why.add("打不开：" + (t instanceof OutOfMemoryError ? "内存不够" : String.valueOf(t.getMessage()))); continue; }
            long size = 0;
            for (Epub.Chapter c : b.chapters) size += c.text.length();
            if (total + size > Epub.MAX_CHARS && !chs.isEmpty()) { why.add("太大，没有载入：请解压后单独打开"); all.truncated = true; total = Epub.MAX_CHARS; continue; }
            why.add(null);
            int base = chs.size() + 1;   // +1：书单那一章在最前面
            String pre = "z" + i + "/";
            for (Epub.Chapter c : b.chapters) {
                c.entry = pre + c.entry;
                for (Epub.Link k : c.links) k.target = pre + k.target;
                if (!c.imgs.isEmpty()) {
                    List<Epub.Img> im = new ArrayList<Epub.Img>();
                    for (Epub.Img g : c.imgs) im.add(new Epub.Img(g.pos, "zipbook:" + i + ":" + g.src, g.inline));
                    c.imgs = im;
                }
                List<Epub.Img> inl = Epub.inlineAll(c.text);   // 行内图：表里那份列表就地改
                for (int k = 0; k < inl.size(); k++) { Epub.Img g = inl.get(k); try { inl.set(k, new Epub.Img(g.pos, "zipbook:" + i + ":" + g.src, true)); } catch (UnsupportedOperationException ignored) { } }
                chs.add(c);
            }
            if (!b.chapters.isEmpty()) firsts.set(i, b.chapters.get(0).entry);
            toc.add(new Epub.TocItem(name, 0, base, 0));
            for (Epub.TocItem t : b.toc) toc.add(new Epub.TocItem(t.title, t.depth + 1, base + t.chapter, t.offset));
            total += size;
            all.truncated |= b.truncated;
        }
        StringBuilder idx = new StringBuilder("<html><body><h1>").append(Docs.esc(leaf(zip.getName()))).append("</h1>\n<p>")
            .append("压缩包里有 ").append(list.size()).append(" 本书：</p>\n");
        for (int i = 0; i < names.size(); i++) {
            idx.append("<p>").append(i + 1).append(". ");
            if (firsts.get(i) != null) idx.append("<a href=\"").append(Docs.esc(firsts.get(i))).append("\">").append(Docs.esc(names.get(i))).append("</a>");
            else idx.append(Docs.esc(names.get(i)));
            String w = i < why.size() ? why.get(i) : null;
            if (w != null) idx.append("（").append(Docs.esc(w)).append("）");
            idx.append("</p>\n");
        }
        idx.append("</body></html>");
        Epub.Chapter index = Epub.parseChapter(idx.toString(), "zindex.html");
        index.title = leaf(zip.getName());
        all.chapters.add(index);
        all.chapters.addAll(chs);
        all.toc.add(new Epub.TocItem(index.title, 0, 0, 0));
        all.toc.addAll(toc);
        all.tocSource = "zip";
        if (chs.isEmpty()) throw new Exception("压缩包里的书都打不开");
        return all;
    }

    // ------------------------------------------------------------------ 插图

    private static String lastKey;
    private static List<String> lastNames;

    private static synchronized List<String> names(File zip) {
        String k = key(zip);
        if (k.equals(lastKey) && lastNames != null) return lastNames;
        List<String> n = new ArrayList<String>();
        ZipFile z = null;
        try { z = open(zip); for (ZipEntry e : books(z)) n.add(e.getName()); }
        catch (Throwable ignored) { }
        finally { if (z != null) try { z.close(); } catch (Exception ignored) { } }
        lastKey = k; lastNames = n;
        return n;
    }

    static byte[] resource(File zip, String name, int maxBytes) throws Exception {
        int idx = 0;
        String src = name;
        if (name.startsWith("zipbook:")) {
            int c = name.indexOf(':', 8);
            if (c < 0) return null;
            idx = Integer.parseInt(name.substring(8, c));
            src = name.substring(c + 1);
        } else if (names(zip).size() != 1) return null;
        List<String> n = names(zip);
        if (idx < 0 || idx >= n.size()) return null;
        String inner = n.get(idx).toLowerCase(Locale.US);
        File f = new File(cacheDir(), key(zip) + "-" + idx + inner.substring(inner.lastIndexOf('.')));
        if (!f.isFile()) {
            ZipFile z = open(zip);
            try {
                List<ZipEntry> l = books(z);
                if (idx >= l.size()) return null;
                f = extract(zip, z, l.get(idx), idx);
            } finally { try { z.close(); } catch (Exception ignored) { } }
        }
        return Epub.readBytes(f, src, maxBytes);
    }
}
