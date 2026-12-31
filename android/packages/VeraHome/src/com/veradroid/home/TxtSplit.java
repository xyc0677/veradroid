package com.veradroid.home;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.List;

/**
 * 传书时把太大的 TXT 切成几本（#399：自带阅读器 TXT 整本读进内存，KPW3 这类 512 MB 机器上超过上限的打不开）。
 * 只按原始字节切、不重新编码：GBK / UTF-8 / Big5 里换行字节 0x0A 不会出现在多字节字的中间，所以在换行处切开每一本都还是完整的字；
 * UTF-16 按两字节对齐找换行，后面几本补上原文件的 BOM。
 * 先流式扫一遍找章节标题行（复用阅读器目录的 Epub.patLevel：第…章 / 回 / 节 / 卷、序章、楔子、番外……），
 * 每本在“不超过上限的最后一个章节开头”切；一章就超过上限、或找不到 3 个以上的章节标题，就在上限以内的最后一个换行处切。
 * 整本不读进内存（老机型堆小），一次只用 64 KB 缓冲。纯 Java，JVM 测试 tests-jvm/TxtSplitTest。
 */
final class TxtSplit {
    private TxtSplit() { }

    /** 每本的上限（含 BOM）。 */
    static final long PIECE = 5L * 1024 * 1024;

    interface Namer { File name(File dir, String name); }

    /** 切出来的结果：files 按顺序；byChapter = 按章节切的（false = 没找到章节，按大小在换行处切）。 */
    static final class Result { List<File> files = new ArrayList<File>(); boolean byChapter; }

    /** 编码：BOM 长度、每个字的单位字节（1 或 2）、UTF-16 时的字节序。 */
    static final class Enc { int bom; int unit = 1; boolean be; String cs; }

    static Enc detect(File f) throws IOException {
        byte[] b = new byte[65536];
        int n = readFully(f, b);
        Enc e = new Enc();
        if (n >= 2 && (b[0] & 0xff) == 0xFF && (b[1] & 0xff) == 0xFE) { e.bom = 2; e.unit = 2; e.cs = "UTF-16LE"; }
        else if (n >= 2 && (b[0] & 0xff) == 0xFE && (b[1] & 0xff) == 0xFF) { e.bom = 2; e.unit = 2; e.be = true; e.cs = "UTF-16BE"; }
        else if (n >= 3 && (b[0] & 0xff) == 0xEF && (b[1] & 0xff) == 0xBB && (b[2] & 0xff) == 0xBF) { e.bom = 3; e.cs = "UTF-8"; }
        else {
            String u16 = Epub.utf16NoBom(b, n);
            if (u16 != null) { e.unit = 2; e.be = u16.endsWith("BE"); e.cs = u16; }
        }
        return e;
    }

    private static int readFully(File f, byte[] b) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            int n = 0;
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
            return n;
        } finally { try { in.close(); } catch (IOException ignored) { } }
    }

    /** 一行（不含换行）解成字：UTF-16 按检测到的；其余先严格 UTF-8，不是再 GB18030（GBK 的超集），Big5 也试一下标题。 */
    static String decodeLine(Enc e, byte[] b, int off, int len) {
        if (e.cs != null && e.unit == 2) return new String(b, off, len, Charset.forName(e.cs));
        try {
            CharsetDecoder d = Charset.forName("UTF-8").newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
            return d.decode(ByteBuffer.wrap(b, off, len)).toString();
        } catch (Exception notUtf8) { }
        String gb = new String(b, off, len, Charset.forName("GB18030"));
        if (Epub.patLevel(Epub.clean(gb)) == 0) {
            try {
                if (Charset.isSupported("Big5")) {
                    String big5 = new String(b, off, len, Charset.forName("Big5"));
                    if (Epub.patLevel(Epub.clean(big5)) != 0) return big5;
                }
            } catch (Throwable ignored) { }
        }
        return gb;
    }

    /**
     * 第一遍：每个可以切的章节开头（行首的字节位置）。卷名下面紧跟着（中间只有空行）的第一章不算切点，
     * 免得“第一卷”和它的第一章分到两本里。标题行最多 40 字，这里只解 256 字节以内的行。
     */
    static List<Long> heads(File f, Enc e) throws IOException {
        List<Long> out = new ArrayList<Long>();
        byte[] line = new byte[256];
        int ll = 0;                 // 这一行已收的字节（超过 256 记成 -1：太长，不是标题也不是空行）
        long lineStart = e.bom, pos = e.bom;
        boolean prevHead = false;   // 上一个非空行是标题
        InputStream in = new FileInputStream(f);
        try {
            skip(in, e.bom);
            byte[] buf = new byte[65536];
            int carry = -1;         // UTF-16：上一块剩下的半个单位
            int r;
            while ((r = in.read(buf)) > 0) {
                for (int i = 0; i < r; i++) {
                    byte c = buf[i];
                    boolean nl;
                    if (e.unit == 1) nl = c == '\n';
                    else {
                        if (((pos - e.bom) & 1) == 0) { carry = c & 0xff; nl = false; }
                        else { int hi = e.be ? carry : c & 0xff, lo = e.be ? c & 0xff : carry; nl = hi == 0 && lo == '\n'; }
                    }
                    pos++;
                    if (nl) {
                        int len = ll - (e.unit == 2 ? 1 : 0);   // UTF-16：换行单位的前半个字节已经进了 line
                        prevHead = endLine(e, line, len, ll < 0, lineStart, out, prevHead);
                        ll = 0;
                        lineStart = pos;
                    } else if (ll >= 0) {
                        if (ll < line.length) line[ll++] = c; else ll = -1;
                    }
                }
            }
            if (pos > lineStart) endLine(e, line, ll, ll < 0, lineStart, out, prevHead);
        } finally { try { in.close(); } catch (IOException ignored) { } }
        return out;
    }

    private static boolean endLine(Enc e, byte[] line, int len, boolean tooLong, long start, List<Long> out, boolean prevHead) {
        if (tooLong) return false;
        if (len > 0 && e.unit == 1 && line[len - 1] == '\r') len--;
        String s = Epub.clean(decodeLine(e, line, 0, Math.max(0, len)));
        if (s.length() == 0) return prevHead;           // 空行不改“上一行是标题”
        if (Epub.patLevel(s) == 0) return false;
        if (!prevHead && start > e.bom) out.add(start);  // 正文第一行就是标题：不用在 0 处切
        return true;
    }

    private static void skip(InputStream in, long n) throws IOException {
        while (n > 0) { long k = in.skip(n); if (k <= 0) { if (in.read() < 0) return; k = 1; } n -= k; }
    }

    /** [from, to] 里最后一个换行之后的位置（单位对齐）；没有返回 -1。 */
    static long lastBreak(RandomAccessFile raf, Enc e, long from, long to) throws IOException {
        byte[] b = new byte[65536];
        long end = to;
        while (end > from) {
            long st = Math.max(from, end - b.length);
            if (e.unit == 2 && ((st - e.bom) & 1) != 0) st++;
            int n = (int) (end - st);
            if (n <= 0) break;
            raf.seek(st);
            raf.readFully(b, 0, n);
            for (int i = n - e.unit; i >= 0; i -= 1) {
                if (e.unit == 1) { if (b[i] == '\n') return st + i + 1; }
                else if (((st + i - e.bom) & 1) == 0) {
                    int hi = e.be ? b[i] & 0xff : b[i + 1] & 0xff, lo = e.be ? b[i + 1] & 0xff : b[i] & 0xff;
                    if (hi == 0 && lo == '\n') return st + i + 2;
                }
            }
            end = st;
        }
        return -1;
    }

    /** 一行就超过上限（几乎不会有）：UTF-8 往回退到一个字的开头；其他编码按单位对齐。 */
    private static long charCut(RandomAccessFile raf, Enc e, long s, long target) throws IOException {
        if (e.unit == 2) return target - ((target - e.bom) & 1);
        long c = target;
        for (int k = 0; k < 4 && c > s + 1; k++) {
            raf.seek(c);
            int v = raf.read();
            if (v < 0 || (v & 0xC0) != 0x80) break;
            c--;
        }
        return c;
    }

    /** 切点（每本的起始字节，不含第一本的 0）。 */
    static List<Long> cuts(File f, Enc e, long piece, Result res) throws IOException {
        long len = f.length();
        List<Long> hs = heads(f, e);
        boolean useHeads = hs.size() >= 3;              // 3 个以上章节标题才算这本书有章节（同 Epub.txtToc）
        res.byChapter = useHeads;
        List<Long> out = new ArrayList<Long>();
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            long s = e.bom;
            int hi = 0;
            while (true) {
                long room = piece - e.bom;   // 第一本本来就带 BOM，后面几本补上 BOM：都要预留
                if (len - s <= room) break;
                long target = s + room;
                long cut = -1;
                if (useHeads) {
                    while (hi < hs.size() && hs.get(hi) <= s) hi++;
                    int k = hi;
                    while (k < hs.size() && hs.get(k) <= target) { cut = hs.get(k); k++; }
                }
                if (cut <= s) cut = lastBreak(raf, e, s + 1, target);
                if (cut <= s) cut = charCut(raf, e, s, target);
                if (cut <= s) cut = target;
                out.add(cut);
                s = cut;
            }
        } finally { raf.close(); }
        return out;
    }

    /**
     * 把 src 切成几本放到 dir：“书名（1／3）.txt”（文件名里不能有半角斜杠，用全角的）。不超过上限返回 null（不用切）。写到一半出错会删掉已写的、留着原文件。
     * 成功不删原文件：由调用的决定。
     */
    static Result split(File src, File dir, long piece, Namer namer) throws IOException {
        if (src.length() <= piece) return null;
        Enc e = detect(src);
        Result res = new Result();
        List<Long> cs = cuts(src, e, piece, res);
        if (cs.isEmpty()) return null;
        String name = src.getName(), base = name, ext = ".txt";
        int dot = name.lastIndexOf('.');
        if (dot > 0) { base = name.substring(0, dot); ext = name.substring(dot); }
        int total = cs.size() + 1;
        byte[] bom = new byte[e.bom];
        if (e.bom > 0) readFully(src, bom);
        List<File> tmp = new ArrayList<File>();
        RandomAccessFile raf = new RandomAccessFile(src, "r");
        try {
            byte[] buf = new byte[65536];
            for (int i = 0; i < total; i++) {
                long st = i == 0 ? 0 : cs.get(i - 1), en = i < cs.size() ? cs.get(i) : src.length();
                File t = new File(dir, ".vdsplit-" + i + "-" + System.nanoTime());
                tmp.add(t);
                OutputStream o = new FileOutputStream(t);
                try {
                    if (i > 0 && e.bom > 0) o.write(bom);
                    raf.seek(st);
                    long left = en - st;
                    while (left > 0) {
                        int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                        if (n < 0) throw new IOException("文件变短了");
                        o.write(buf, 0, n);
                        left -= n;
                    }
                } finally { o.close(); }
            }
            for (int i = 0; i < total; i++) {
                File d = namer.name(dir, base + "（" + (i + 1) + "／" + total + "）" + ext);
                if (!tmp.get(i).renameTo(d)) throw new IOException("改名失败：" + d.getName());
                tmp.set(i, d);
                res.files.add(d);
            }
        } catch (IOException ex) {
            for (File t : tmp) t.delete();
            throw ex;
        } finally { raf.close(); }
        return res;
    }
}
