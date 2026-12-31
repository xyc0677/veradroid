package com.veradroid.home;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Inflater;

/**
 * UMD（早年手机上流行的中文电子书格式）。只做文本型；漫画型（整本是图片）打开时说明还不支持。
 *
 * 结构：文件头 89 9B 9A DE，之后是一串
 *   功能块 '#' + 类型(2, 小端) + 标志(1) + 长度(1, 含这 5 个字节) + 内容
 *   附加块 '$' + 校验号(4) + 长度(4, 含这 9 个字节) + 内容
 * 类型：1 = 文件类型（内容第一个字节 1 文本 / 2 漫画）、2 = 书名、3 = 作者（UTF-16LE）、0x0B = 正文总长度（字节）、
 * 0x83 = 章节偏移（后面附加块：每章 4 字节，正文里的字节位置）、0x84 = 章节标题（附加块：1 字节长度 + UTF-16LE）、
 * 0x81 = 正文块顺序（附加块：各正文块的校验号）、0x82 = 封面（附加块：JPEG）、0x0C = 文件结束。
 * 0x81 / 0x82 / 0x83 / 0x84 / 0x87 功能块的内容里有一个 4 字节校验号，等于紧跟着的那个附加块的校验号；
 * 其余附加块是正文：每块 zlib 压缩，解压后 ≤ 32 KB，拼起来是 UTF-16LE 正文（换行是 U+2029）。
 */
final class Umd {
    private Umd() { }

    static final int MAGIC = 0xDE9A9B89;

    static final class Info {
        String title = "", author = "";
        int type;
        long contentLen = -1;
        final List<Long> offsets = new ArrayList<Long>();
        final List<String> titles = new ArrayList<String>();
        byte[] cover;
        /** 正文块：{文件里的位置, 长度}（按出现顺序）；order = 0x81 给的校验号顺序。 */
        final List<long[]> blocks = new ArrayList<long[]>();
        final List<Long> blockChecks = new ArrayList<Long>();
        final List<Long> order = new ArrayList<Long>();
        boolean truncated;
        /** content() 返回的数组里有效的字节数。 */
        int textLen;
    }

    private static int u16(DataInputStream in) throws IOException { int a = in.readUnsignedByte(), b = in.readUnsignedByte(); return a | b << 8; }
    private static long u32(DataInputStream in) throws IOException { long a = in.readUnsignedByte(), b = in.readUnsignedByte(), c = in.readUnsignedByte(), d = in.readUnsignedByte(); return a | b << 8 | c << 16 | d << 24; }
    static long u32(byte[] b, int o) { return (b[o] & 0xffL) | (b[o + 1] & 0xffL) << 8 | (b[o + 2] & 0xffL) << 16 | (b[o + 3] & 0xffL) << 24; }

    static String utf16(byte[] b, int off, int len) {
        len = Math.max(0, Math.min(len, b.length - off)) & ~1;
        return new String(b, off, len, Charset.forName("UTF-16LE")).replace(' ', '\n').replace("\r", "");
    }

    /**
     * 扫一遍文件。headOnly：只要书名 / 作者（到第一个正文块就停）；wantCover：留下封面字节。
     * 正文块只记位置不读，读正文时再按位置解压（10 MB 的 UMD 不用先把压缩数据全读进内存）。
     */
    static Info scan(File f, boolean headOnly, boolean wantCover) throws Exception {
        Info info = new Info();
        CountingStream cs = new CountingStream(new BufferedInputStream(new FileInputStream(f), 65536));
        DataInputStream in = new DataInputStream(cs);
        try {
            long magic;
            try { magic = u32(in); } catch (EOFException e) { throw new Exception("这不是 UMD 文件（太短）"); }
            if ((int) magic != MAGIC) throw new Exception("这不是 UMD 文件（文件头不对）");
            Map<Long, Integer> expect = new HashMap<Long, Integer>();   // 校验号 → 这个附加块是什么（功能块类型）
            int lastType = -1;
            boolean afterSpecial = false;
            while (true) {
                int c;
                try { c = in.readUnsignedByte(); } catch (EOFException e) { break; }
                if (c == '#') {
                    int type = u16(in);
                    in.readUnsignedByte();   // 标志
                    int len = in.readUnsignedByte();
                    byte[] d = new byte[Math.max(0, len - 5)];
                    in.readFully(d);
                    lastType = type;
                    afterSpecial = false;
                    switch (type) {
                        case 0x01: if (d.length > 0) info.type = d[0] & 0xff; break;
                        case 0x02: info.title = clean(utf16(d, 0, d.length)); break;
                        case 0x03: info.author = clean(utf16(d, 0, d.length)); break;
                        case 0x0B: if (d.length >= 4) info.contentLen = u32(d, 0); break;
                        case 0x81: case 0x83: case 0x84: case 0x87:
                            if (d.length >= 4) expect.put(u32(d, d.length - 4), type);
                            afterSpecial = true;
                            break;
                        case 0x82:
                            if (d.length >= 4) expect.put(u32(d, d.length - 4), type);
                            afterSpecial = true;
                            break;
                        case 0x0C: return info;
                        default: break;
                    }
                    if (headOnly && type == 0x84 && info.title.length() > 0) return info;
                } else if (c == '$') {
                    long check = u32(in);
                    long len = u32(in) - 9;
                    if (len < 0 || len > 64L * 1024 * 1024) throw new Exception("UMD 文件损坏（块长度不对）");
                    Integer kind = expect.remove(check);
                    if (kind == null && afterSpecial && (lastType == 0x83 || lastType == 0x84 || lastType == 0x81 || lastType == 0x82 || lastType == 0x87)) kind = lastType;   // 校验号对不上的老文件：紧跟着的那块
                    afterSpecial = false;
                    if (kind == null) {
                        if (headOnly) return info;
                        info.blocks.add(new long[] { cs.pos, len });
                        info.blockChecks.add(check);
                        skip(in, len);
                        continue;
                    }
                    if (kind == 0x82 && !wantCover || kind == 0x87 || len > 16L * 1024 * 1024) { skip(in, len); continue; }
                    byte[] d = new byte[(int) len];
                    in.readFully(d);
                    if (kind == 0x83) {
                        for (int i = 0; i + 4 <= d.length; i += 4) info.offsets.add(u32(d, i));
                    } else if (kind == 0x84) {
                        int i = 0;
                        while (i < d.length) {
                            int l = d[i] & 0xff;
                            i++;
                            info.titles.add(clean(utf16(d, i, l)));
                            i += l;
                        }
                    } else if (kind == 0x81) {
                        for (int i = 0; i + 4 <= d.length; i += 4) info.order.add(u32(d, i));
                    } else if (kind == 0x82) {
                        info.cover = d;
                        if (headOnly) return info;
                    }
                } else {
                    break;   // 不认识的字节：后面不读了（截断 / 损坏）
                }
            }
            info.truncated = true;
            return info;
        } catch (EOFException e) {
            info.truncated = true;
            return info;
        } finally { try { in.close(); } catch (Exception ignored) { } }
    }

    private static void skip(DataInputStream in, long n) throws IOException {
        while (n > 0) { long k = in.skip(n); if (k <= 0) { if (in.read() < 0) throw new EOFException(); k = 1; } n -= k; }
    }

    private static String clean(String s) { return Epub.clean(s.replace('\u0000', ' ')); }

    private static final class CountingStream extends java.io.FilterInputStream {
        long pos;
        CountingStream(InputStream in) { super(in); }
        @Override public int read() throws IOException { int r = super.read(); if (r >= 0) pos++; return r; }
        @Override public int read(byte[] b, int o, int l) throws IOException { int r = super.read(b, o, l); if (r > 0) pos += r; return r; }
        @Override public long skip(long n) throws IOException { long r = super.skip(n); if (r > 0) pos += r; return r; }
    }

    /** 解压全部正文（UTF-16LE 字节）。超过 maxBytes 截断。 */
    static byte[] content(File f, Info info, long maxBytes) throws Exception {
        List<long[]> blocks = new ArrayList<long[]>(info.blocks);
        if (!info.order.isEmpty() && info.order.size() == blocks.size()) {
            // 按 0x81 给的顺序排（几乎所有文件本来就是这个顺序）
            List<long[]> sorted = new ArrayList<long[]>();
            for (long chk : info.order) { int k = info.blockChecks.indexOf(chk); if (k < 0) { sorted = null; break; } sorted.add(blocks.get(k)); }
            if (sorted != null) blocks = sorted;
        }
        long want = info.contentLen > 0 ? Math.min(info.contentLen, maxBytes) : maxBytes;
        Buf out = new Buf((int) Math.min(want + 65536, 64L * 1024 * 1024));
        java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
        Inflater inf = new Inflater();
        byte[] buf = new byte[65536];
        try {
            for (long[] bl : blocks) {
                if (out.size() >= want) { if (info.contentLen > maxBytes) info.truncated = true; break; }
                byte[] z = new byte[(int) bl[1]];
                raf.seek(bl[0]);
                raf.readFully(z);
                inf.reset();
                inf.setInput(z);
                try {
                    while (!inf.finished()) {
                        int n = inf.inflate(buf);
                        if (n == 0) { if (inf.needsInput() || inf.needsDictionary()) break; }
                        out.write(buf, 0, n);
                    }
                } catch (java.util.zip.DataFormatException bad) {
                    info.truncated = true;   // 坏掉的一块：跳过（前后的照常读）
                }
            }
        } catch (EOFException e) {
            info.truncated = true;
        } finally { inf.end(); raf.close(); }
        info.textLen = (int) Math.min(out.size(), want) & ~1;
        return out.raw();   // 不再复制一份（10 MB 的书正文就有二三十 MB）：有效长度是 info.textLen
    }

    private static final class Buf extends java.io.ByteArrayOutputStream {
        Buf(int n) { super(Math.max(32, n)); }
        byte[] raw() { return buf; }
    }

    static Epub.Book load(File f) throws Exception {
        Info info = scan(f, false, false);
        if (info.type == 2) throw new Exception("这是漫画型 UMD（整本是图片），内置阅读器暂不支持，可以用 KOReader 打开");
        if (info.blocks.isEmpty()) throw new Exception("这本 UMD 里没有正文（文件可能不完整）");
        byte[] text = content(f, info, Epub.MAX_CHARS * 2);
        int tl = info.textLen;
        Docs.Builder b = new Docs.Builder("u");
        b.title = info.title.length() > 0 ? info.title : Docs.base(f.getName());
        int n = info.offsets.size();
        if (n == 0) {
            Epub.Chapter c = new Epub.Chapter();
            c.text = Docs.trimEnd(utf16(text, 0, tl)).replace(Epub.IMG, ' ').replace(Epub.INL, ' ');
            b.add(c);
        }
        for (int i = 0; i < n && !b.stop; i++) {
            long s = Math.min(info.offsets.get(i), tl), e = i + 1 < n ? Math.min(info.offsets.get(i + 1), tl) : tl;
            if (e < s) e = s;
            String body = utf16(text, (int) s & ~1, (int) (e - (s & ~1))).replace(Epub.IMG, ' ').replace(Epub.INL, ' ');
            String t = i < info.titles.size() ? info.titles.get(i) : "";
            body = Docs.trimEnd(body.replaceAll("^[\\s\\u3000]+", ""));
            Epub.Chapter c = new Epub.Chapter();
            List<int[]> heads = new ArrayList<int[]>();
            if (t.length() > 0) {
                // 正文第一行本来就是章名的不再重复
                String first = Epub.lineAt(body, 0);
                c.text = first.equals(t) ? body : t + "\n" + body;
                heads.add(new int[] { 0, 1 });
                c.title = t;
            } else c.text = body;
            if (c.text.trim().length() == 0) continue;
            c.heads = heads;
            b.add(c);
        }
        if (info.truncated) b.book.truncated = true;
        text = null;
        Epub.Book book = b.finish();
        // UMD 的目录就是章节表：每章一条（不靠“出现两次以上的标题”去猜）
        if (n >= 1 && !info.titles.isEmpty()) {
            book.toc.clear();
            for (int i = 0; i < book.chapters.size(); i++) book.toc.add(new Epub.TocItem(book.chapters.get(i).title, 0, i, 0));
            book.tocSource = "umd";
        }
        return book;
    }

    static byte[] cover(File f, int maxBytes) {
        try {
            Info i = scan(f, false, true);   // 封面一般在正文后面：整个扫一遍（正文块只跳过不读）
            return i.cover != null && i.cover.length <= maxBytes ? i.cover : null;
        } catch (Throwable t) { return null; }
    }
}
