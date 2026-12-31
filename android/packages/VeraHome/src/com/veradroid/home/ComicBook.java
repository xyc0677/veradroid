package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 漫画包（批 D2）的纯 Java 部分：CBZ（zip）和“仅存储”的 CBR（RAR4，方式 0x30）里列图片、自然排序、
 * 跳过 __MACOSX / 隐藏文件、读 ComicInfo.xml（书名、作者、阅读方向）。解码交给 Android 那边的 ComicPages。
 *
 * CBR：RAR 的压缩算法（LZSS + PPMd + 过滤器 VM）纯 Java 实现要几千行（junrar），不做；只认 RAR4 里不压缩的包，
 * 压缩过的 / RAR5 / 加密的给一句明白的提示（转成 CBZ）。CB7 不做。
 */
final class ComicBook {
    private ComicBook() { }

    static boolean isComic(String nameOrExt) {
        String s = nameOrExt.toLowerCase(Locale.US);
        return s.endsWith("cbz") || s.endsWith("cbr");
    }

    static boolean isImage(String name) {
        String s = name.toLowerCase(Locale.US);
        return s.endsWith(".jpg") || s.endsWith(".jpeg") || s.endsWith(".png") || s.endsWith(".gif")
            || s.endsWith(".webp") || s.endsWith(".bmp");
    }

    /** 不是页面的条目：Mac 打包留下的 __MACOSX、点开头的隐藏文件（._001.jpg）、Thumbs.db。 */
    static boolean skip(String path) {
        String p = path.replace('\\', '/');
        for (String seg : p.split("/")) {
            if (seg.length() == 0) continue;
            if (seg.startsWith(".") || seg.equalsIgnoreCase("__MACOSX")) return true;
        }
        String low = p.toLowerCase(Locale.US);
        return low.endsWith("thumbs.db") || low.endsWith("desktop.ini");
    }

    /** 包里的页面：图片、不跳过的，自然排序。 */
    static List<String> pages(List<String> names) {
        List<String> o = new ArrayList<String>();
        for (String n : names) if (!n.endsWith("/") && isImage(n) && !skip(n)) o.add(n);
        Collections.sort(o, ImagePager.NATURAL);
        return o;
    }

    // ------------------------------------------------------------------ ComicInfo.xml

    static final class Info {
        String title = "", series = "", number = "", volume = "", writer = "", penciller = "";
        /** 0 没写、1 左开（从左往右）、2 右开（日漫，从右往左）。 */
        int dir;

        /** 书名：有 Title 用 Title；没有用“系列 卷 / 话”。 */
        String displayTitle() {
            if (title.length() > 0) return title;
            if (series.length() == 0) return "";
            StringBuilder b = new StringBuilder(series);
            if (volume.length() > 0) b.append(" Vol.").append(volume);
            if (number.length() > 0) b.append(" #").append(number);
            return b.toString();
        }

        String author() {
            if (writer.length() > 0 && penciller.length() > 0 && !writer.equals(penciller)) return writer + " / " + penciller;
            return writer.length() > 0 ? writer : penciller;
        }
    }

    static Info parseComicInfo(String xml) {
        Info i = new Info();
        if (xml == null) return i;
        i.title = tag(xml, "Title");
        i.series = tag(xml, "Series");
        i.number = tag(xml, "Number");
        i.volume = tag(xml, "Volume");
        i.writer = tag(xml, "Writer");
        i.penciller = tag(xml, "Penciller");
        String manga = tag(xml, "Manga").toLowerCase(Locale.US);
        // ComicInfo 2.0：Yes / YesAndRightToLeft / No；“Yes”（日漫）一般也是右开
        if (manga.startsWith("yes")) i.dir = 2;
        else if (manga.equals("no")) i.dir = 1;
        return i;
    }

    private static String tag(String xml, String name) {
        Matcher m = Pattern.compile("(?is)<" + name + "\\b[^>]*>(.*?)</" + name + "\\s*>").matcher(xml);
        if (!m.find()) return "";
        String s = m.group(1).trim();
        if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) s = s.substring(9, s.length() - 3);
        return unescape(s).trim();
    }

    static String unescape(String s) {
        if (s.indexOf('&') < 0) return s;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int semi = c == '&' ? s.indexOf(';', i) : -1;
            if (semi > i && semi - i <= 10) {
                String e = s.substring(i + 1, semi);
                String r = e.equals("amp") ? "&" : e.equals("lt") ? "<" : e.equals("gt") ? ">" : e.equals("quot") ? "\"" : e.equals("apos") ? "'" : null;
                if (r == null && e.startsWith("#")) {
                    try { r = new String(Character.toChars(e.startsWith("#x") || e.startsWith("#X") ? Integer.parseInt(e.substring(2), 16) : Integer.parseInt(e.substring(1)))); }
                    catch (RuntimeException ignored) { }
                }
                if (r != null) { b.append(r); i = semi; continue; }
            }
            b.append(c);
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ 包

    /** 漫画包：条目名列表 + 按名字读字节。 */
    interface Archive extends Closeable {
        List<String> names();
        byte[] read(String name, int max) throws IOException;
    }

    static Archive open(File f) throws IOException {
        byte[] head = new byte[8];
        RandomAccessFile r = new RandomAccessFile(f, "r");
        try { r.readFully(head, 0, (int) Math.min(8, r.length())); } finally { r.close(); }
        if (head[0] == 'R' && head[1] == 'a' && head[2] == 'r' && head[3] == '!') return Rar.open(f);
        return new Zip(f);
    }

    static final class Zip implements Archive {
        private final ZipFile z;
        private final List<String> names = new ArrayList<String>();

        Zip(File f) throws IOException {
            ZipFile zf = new ZipFile(f);
            try { list(zf); }
            catch (IllegalArgumentException e) {
                // 日文 / 中文文件名是 GBK、Shift-JIS 打的包（没有 UTF-8 标记）：按 UTF-8 解名字会报错，换成按字节的 ISO-8859-1 读（名字只用来排序）
                zf.close();
                names.clear();
                zf = new ZipFile(f, Charset.forName("ISO-8859-1"));
                list(zf);
            }
            z = zf;
        }

        private void list(ZipFile zf) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) { ZipEntry e = en.nextElement(); if (!e.isDirectory()) names.add(e.getName()); }
        }

        @Override public List<String> names() { return names; }

        @Override public byte[] read(String name, int max) throws IOException {
            ZipEntry e = z.getEntry(name);
            if (e == null) throw new IOException("no entry " + name);
            InputStream in = z.getInputStream(e);
            try { return readAll(in, e.getSize(), max); } finally { in.close(); }
        }

        @Override public void close() throws IOException { z.close(); }
    }

    static byte[] readAll(InputStream in, long size, int max) throws IOException {
        if (size > max) throw new IOException("entry too large: " + size);
        ByteArrayOutputStream bo = new ByteArrayOutputStream(size > 0 ? (int) size : 65536);
        byte[] b = new byte[65536];
        int r;
        while ((r = in.read(b)) > 0) {
            bo.write(b, 0, r);
            if (bo.size() > max) throw new IOException("entry too large");
        }
        return bo.toByteArray();
    }

    /** 不支持的包：提示用户（阅读页直接显示这句话）。 */
    static final class Unsupported extends IOException {
        Unsupported(String msg) { super(msg); }
    }

    /**
     * RAR 4.x 只读“存储”（不压缩）的条目。块格式：HEAD_CRC(2) TYPE(1) FLAGS(2) SIZE(2) [ADD_SIZE(4)]；
     * 文件头（0x74）：PACK(4) UNP(4) OS(1) CRC(4) TIME(4) VER(1) METHOD(1) NAMELEN(2) ATTR(4) [HIGH_PACK(4) HIGH_UNP(4)] 名字。
     */
    static final class Rar implements Archive {
        private final RandomAccessFile raf;
        private final Map<String, long[]> at = new LinkedHashMap<String, long[]>();   // 名字 → {数据偏移, 长度}
        private final List<String> names = new ArrayList<String>();
        int compressed;

        private Rar(RandomAccessFile raf) { this.raf = raf; }

        static Rar open(File f) throws IOException {
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            Rar r = new Rar(raf);
            try { r.scan(); } catch (IOException e) { raf.close(); throw e; }
            if (r.names.isEmpty() && r.compressed > 0) {
                raf.close();
                throw new Unsupported("这个 CBR 是压缩过的 RAR，内置阅读器只能打开不压缩（仅存储）的 CBR。请在电脑上转成 CBZ（解开后重新打成 zip）再传过来");
            }
            return r;
        }

        private void scan() throws IOException {
            byte[] sig = new byte[8];
            raf.seek(0);
            raf.readFully(sig, 0, 7);
            if (sig[6] == 1) throw new Unsupported("这个 CBR 是 RAR5 格式，内置阅读器暂不支持。请在电脑上转成 CBZ 再传过来");
            if (sig[6] != 0) throw new IOException("not a RAR archive");
            long pos = 7, len = raf.length();
            byte[] h = new byte[7];
            while (pos + 7 <= len) {
                raf.seek(pos);
                raf.readFully(h);
                int type = h[2] & 0xff;
                int flags = u16(h, 3);
                int hsize = u16(h, 5);
                if (hsize < 7) break;
                long add = 0;
                byte[] hdr = new byte[hsize];
                raf.seek(pos);
                raf.readFully(hdr);
                if (type == 0x73 && (flags & 0x0080) != 0) throw new Unsupported("这个 CBR 设了密码，内置阅读器打不开");
                if (type == 0x74 && hsize >= 32) {
                    long pack = u32(hdr, 7);
                    int method = hdr[25] & 0xff;
                    int nameLen = u16(hdr, 26);
                    int off = 32;
                    if ((flags & 0x100) != 0) { pack |= u32(hdr, 32) << 32; off = 40; }
                    String name = rarName(hdr, off, Math.min(nameLen, hsize - off), (flags & 0x200) != 0);
                    boolean dir = (flags & 0xE0) == 0xE0;
                    boolean enc = (flags & 0x04) != 0, split = (flags & 0x03) != 0;
                    add = pack;
                    if (!dir && name.length() > 0) {
                        if (method == 0x30 && !enc && !split) { at.put(name, new long[] { pos + hsize, pack }); names.add(name); }
                        else if (isImage(name)) compressed++;
                    }
                } else if ((flags & 0x8000) != 0 && hsize >= 11) {
                    add = u32(hdr, 7);
                }
                if (type == 0x7B) break;
                pos += hsize + add;
            }
        }

        private static String rarName(byte[] b, int off, int n, boolean unicode) {
            if (n <= 0) return "";
            int end = off + n;
            if (unicode) for (int i = off; i < end; i++) if (b[i] == 0) { end = i; break; }   // 0 后面是 RAR 自己的 Unicode 编码：只取前面的
            String s = new String(b, off, end - off, Charset.forName("UTF-8"));
            return s.replace('\\', '/');
        }

        @Override public List<String> names() { return names; }

        @Override public synchronized byte[] read(String name, int max) throws IOException {
            long[] p = at.get(name);
            if (p == null) throw new IOException("no entry " + name);
            if (p[1] > max) throw new IOException("entry too large: " + p[1]);
            byte[] b = new byte[(int) p[1]];
            raf.seek(p[0]);
            raf.readFully(b);
            return b;
        }

        @Override public void close() throws IOException { raf.close(); }
    }

    private static int u16(byte[] b, int o) { return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8); }
    private static long u32(byte[] b, int o) { return (b[o] & 0xffL) | ((b[o + 1] & 0xffL) << 8) | ((b[o + 2] & 0xffL) << 16) | ((b[o + 3] & 0xffL) << 24); }

    // ------------------------------------------------------------------ 书库用

    /** 包里的 ComicInfo.xml（不分大小写、任意目录）。 */
    static Info info(Archive a) {
        for (String n : a.names()) {
            String low = n.toLowerCase(Locale.US);
            if (low.equals("comicinfo.xml") || low.endsWith("/comicinfo.xml")) {
                try { return parseComicInfo(new String(a.read(n, 1 << 20), "UTF-8")); } catch (IOException ignored) { }
            }
        }
        return new Info();
    }

    /**
     * 封面（第一张图的原始字节，自然排序后的第一页）：给书库封面用（Books.cover 接入点），null = 没有。
     * 解码、缩放由调用方做（BitmapFactory + inSampleSize）。
     */
    static byte[] coverBytes(File f, int max) {
        Archive a = null;
        try {
            a = open(f);
            List<String> p = pages(a.names());
            if (p.isEmpty()) return null;
            // 有的包第一张是“cover.jpg”但排在后面：名字里带 cover 的优先
            for (String n : p) {
                String base = n.substring(n.lastIndexOf('/') + 1).toLowerCase(Locale.US);
                if (base.startsWith("cover") || base.startsWith("00_cover")) return a.read(n, max);
            }
            return a.read(p.get(0), max);
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (a != null) a.close(); } catch (IOException ignored) { }
        }
    }

    /** 书名、作者（ComicInfo.xml；没有就空，调用方用文件名）。给 Books.info。 */
    static String[] titleAuthor(File f) {
        Archive a = null;
        try {
            a = open(f);
            Info i = info(a);
            return new String[] { i.displayTitle(), i.author() };
        } catch (Throwable t) {
            return new String[] { "", "" };
        } finally {
            try { if (a != null) a.close(); } catch (IOException ignored) { }
        }
    }

    /** R39：ComicInfo 里的系列名和卷号 {Series, Number（没有用 Volume）}；没有是两个空串。只读包的目录和那一个小文件。 */
    static String[] series(File f) {
        Archive a = null;
        try {
            a = open(f);
            Info i = info(a);
            return new String[] { i.series, i.number.length() > 0 ? i.number : i.volume };
        } catch (Throwable t) {
            return new String[] { "", "" };
        } finally {
            try { if (a != null) a.close(); } catch (IOException ignored) { }
        }
    }
}
