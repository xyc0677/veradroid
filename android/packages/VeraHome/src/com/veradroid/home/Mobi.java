package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 内置阅读器的 MOBI / AZW3 / AZW / PRC（没有 DRM 的）：纯 Java，不用 Android 类（tests-jvm 里直接跑）。
 *
 * 文件是 PalmDB：第 0 条记录是头（PalmDOC + MOBI + EXTH），后面是压缩过的正文记录，再后面是图片等资源。
 * 正文解压（PalmDOC LZ77 或 HUFF/CDIC）以后是 HTML：
 *  - 老格式（MOBI 6）：一整个 HTML，章节之间是 &lt;mbp:pagebreak/&gt;，图片写成 &lt;img recindex="00001"&gt;（第一张图片记录起算，从 1 开始）；
 *  - KF8（AZW3，以及 .mobi 合订本里的后半本）：每个“文件”的骨架后面紧跟着它的正文片段，图片写成 src="kindle:embed:000A"（32 进制，从 1 开始）。
 *    骨架里正文插入点前后几乎只有 &lt;html&gt;&lt;head&gt;&lt;body&gt; 这些空壳，按顺序去掉标签以后文字的先后不变，所以这里不重排片段。
 *    正文之外的 CSS / SVG 流（FDST 表）不读。
 * 每一段 HTML 交给 Epub.parseChapter（和 EPUB 同一套文字 / 标题 / 插图处理），图片的“文件名”是 mobirec:&lt;记录号&gt;（Epub.readBytes 认）。
 * 合订本（.mobi 里同时有 MOBI 6 和 KF8）读前半本 MOBI 6：两半的文字一样，MOBI 6 的结构更简单。
 */
final class Mobi {
    private Mobi() { }

    static final String REC = "mobirec:";

    static boolean isMobi(String name) {
        String n = name.toLowerCase(Locale.US);
        return n.endsWith(".mobi") || n.endsWith(".azw3") || n.endsWith(".azw") || n.endsWith(".prc");
    }

    /** 只读需要的记录，不把整本书读进内存。 */
    private static final class Pdb {
        final RandomAccessFile f;
        final long[] off;
        Pdb(File file) throws Exception {
            f = new RandomAccessFile(file, "r");
            try {
                byte[] h = new byte[78];
                f.readFully(h);
                String type = new String(h, 60, 8, "ISO-8859-1");
                if (!type.equals("BOOKMOBI") && !type.equals("TEXtREAd")) throw new Exception("不是 MOBI 文件（" + type.trim() + "）");
                int n = u16(h, 76);
                off = new long[n + 1];
                byte[] t = new byte[n * 8];
                f.readFully(t);
                for (int i = 0; i < n; i++) off[i] = u32(t, i * 8);
                off[n] = f.length();
            } catch (Exception | Error e) {   // a truncated file must not leak the descriptor (the constructor throws, no caller holds it)
                try { f.close(); } catch (Exception ignored) { }
                throw e;
            }
        }
        int count() { return off.length - 1; }
        long recLen(int i) throws Exception {
            if (i < 0 || i >= count()) return -1;
            long a = off[i], b = off[i + 1], flen = f.length();
            if (a < 0 || b < a || b > flen) return -1;
            return b - a;
        }
        byte[] rec(int i) throws Exception { return rec(i, MAX_TABLE_BYTES); }
        byte[] rec(int i, int maxBytes) throws Exception {
            long len = recLen(i);
            if (len < 0 || maxBytes < 0 || len > maxBytes) return null;
            byte[] d = new byte[(int) len];
            f.seek(off[i]);
            f.readFully(d);
            return d;
        }
        void close() { try { f.close(); } catch (Exception ignored) { } }
    }

    static int u16(byte[] b, int o) { return (b[o] & 0xff) << 8 | (b[o + 1] & 0xff); }
    static long u32(byte[] b, int o) { return ((long) (b[o] & 0xff) << 24) | (b[o + 1] & 0xff) << 16 | (b[o + 2] & 0xff) << 8 | (b[o + 3] & 0xff); }

    /** 书的头：从第 hdr 条记录读（合订本的 KF8 半本有自己的第 0 条）。 */
    private static final class Head {
        int base;              // 这半本的第 0 条记录在整个文件里的编号
        int compression, textRecords, encryption, encoding, version;
        long textLength;
        int firstImage = -1, huffRec = -1, huffCount, extraFlags, fdst = -1;
        String title;
        int kf8Boundary = -1;
        int coverOff = -1;     // EXTH 201：封面是第几张图片（从第一张图片记录起算，从 0 开始）
        /** KF8 FDST 表里非正文流（CSS / SVG 等小切片，不保留整块正文） */
        byte[][] flowData;
    }

    private static Head head(Pdb p, int base) throws Exception {
        byte[] r = p.rec(base, MAX_HEAD_BYTES);
        if (r == null || r.length < 16) throw new Exception("MOBI 头读不到");
        Head h = new Head();
        h.base = base;
        h.compression = u16(r, 0);
        h.textLength = u32(r, 4);
        h.textRecords = u16(r, 8);
        h.encryption = u16(r, 12);
        h.encoding = 1252;
        if (r.length >= 0x84 && r[16] == 'M' && r[17] == 'O' && r[18] == 'B' && r[19] == 'I') {
            long hl = u32(r, 20);
            h.encoding = (int) u32(r, 28);
            h.version = (int) u32(r, 0x24);
            long fi = u32(r, 0x6C); if (fi != 0xFFFFFFFFL && fi > 0) h.firstImage = (int) fi;
            long hr = u32(r, 0x70); if (hr != 0xFFFFFFFFL && hr > 0) { h.huffRec = (int) hr; h.huffCount = (int) u32(r, 0x74); }
            if (hl >= 0xE4 && r.length >= 0xF4) h.extraFlags = u16(r, 0xF2);
            if (h.version >= 8 && r.length >= 0xC4) { long fd = u32(r, 0xC0); if (fd != 0xFFFFFFFFL && fd > 0) h.fdst = (int) fd; }
            long no = u32(r, 0x54), nl = u32(r, 0x58);
            if (no > 0 && nl > 0 && no + nl <= r.length) h.title = new String(r, (int) no, (int) nl, cs(h.encoding));
            // EXTH：121 = 合订本里 KF8 半本从第几条记录开始；503 = 书名
            if ((u32(r, 0x80) & 0x40) != 0 && hl <= r.length - 28) {
                int e = (int) (16 + hl);
                if (r[e] == 'E' && r[e + 1] == 'X' && r[e + 2] == 'T' && r[e + 3] == 'H') {
                    long n = u32(r, e + 8);
                    int q = e + 12;
                    for (long k = 0; k < n && q + 8 <= r.length; k++) {
                        int type = (int) u32(r, q);
                        long len = u32(r, q + 4);
                        if (len < 8 || q + len > r.length) break;
                        if (type == 121 && len >= 12) { long b = u32(r, q + 8); if (b != 0xFFFFFFFFL) h.kf8Boundary = (int) b; }
                        if (type == 503 && len > 8) h.title = new String(r, q + 8, (int) len - 8, cs(h.encoding));
                        if (type == 201 && len >= 12) { long c = u32(r, q + 8); if (c != 0xFFFFFFFFL) h.coverOff = (int) c; }
                        q += (int) len;
                    }
                }
            }
        }
        return h;
    }

    private static Charset cs(int enc) { return Charset.forName(enc == 65001 ? "UTF-8" : "windows-1252"); }

    /** 整本：章节 + 目录（按正文里的标题生成，和没有目录的 EPUB 一样）。 */
    static Epub.Book load(File f) throws Exception {
        Pdb p = new Pdb(f);
        try {
            Head h = head(p, 0);
            if (h.encryption != 0) throw new Exception("这本书有 DRM 加密（多半是从亚马逊买的），内置阅读器打不开。没有加密的 MOBI / AZW3 可以直接读");
            if (h.version < 8 && h.kf8Boundary > 0) {
                // 合订本：MOBI 6 那半本读不出来（极少见）时退到 KF8
                try { return build(p, h, f); } catch (Exception e6) { return build(p, head(p, h.kf8Boundary), f); }
            }
            return build(p, h, f);
        } finally { p.close(); }
    }

    private static final int MAX_HEAD_BYTES = 1 * 1024 * 1024;
    private static final int MAX_TEXT_REC_BYTES = 1 * 1024 * 1024;
    private static final int MAX_TABLE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_COVER_BYTES = 8 * 1024 * 1024;
    private static final int MAX_RESOURCE_BYTES = 24 * 1024 * 1024;
    private static final int MAX_TEXT_BYTES = 20 * 1024 * 1024;
    private static final int LOWMEM_TEXT_BYTES = 8 * 1024 * 1024;

    private static boolean isLowMemHeap() {
        long maxHeap = Runtime.getRuntime().maxMemory();
        return maxHeap > 0 && maxHeap <= 128L * 1024 * 1024;
    }

    private static int textLimitBytes() {
        if (!isLowMemHeap()) return MAX_TEXT_BYTES;
        // 低内存机型（PW3 等 128 MB 堆）以前一律 8 MB，30 MB 的 mobi 正文读不全（#274）。按当时真正空着的堆放宽：
        // 正文缓冲 + 拆出来的字符串 + 分页大约是正文字节数的 4~5 倍，所以最多用空闲的五分之一，下限 8 MB，上限 20 MB
        Runtime rt = Runtime.getRuntime();
        long free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory());
        return (int) Math.max(LOWMEM_TEXT_BYTES, Math.min(MAX_TEXT_BYTES, free / 5));
    }

    /** 直接暴露内部缓冲，避免 toByteArray() 在大书上额外复制一份 20 MB 数组导致低内存 OOM。 */
    private static final class DirectBuf extends ByteArrayOutputStream {
        DirectBuf(int cap) { super(cap); }
        byte[] rawBuf() { return buf; }
        int rawLen() { return count; }
    }

    private static final class TextResult {
        final DirectBuf buf;
        final boolean truncated;
        TextResult(DirectBuf buf, boolean truncated) { this.buf = buf; this.truncated = truncated; }
    }

    /** 在截断 UTF-8 字节流时回退掉末尾不完整的多字节字符，避免解码出 U+FFFD。 */
    private static int utf8SafeLen(byte[] b, int len) {
        if (len <= 0) return 0;
        int i = len - 1;
        int cont = 0;
        while (i >= 0 && cont < 3 && (b[i] & 0xC0) == 0x80) { i--; cont++; }
        if (i < 0) return len;
        int lead = b[i] & 0xFF;
        int need;
        if (lead < 0x80) need = 1;
        else if ((lead & 0xE0) == 0xC0) need = 2;
        else if ((lead & 0xF0) == 0xE0) need = 3;
        else if ((lead & 0xF8) == 0xF0) need = 4;
        else return i;
        return (len - i < need) ? i : len;
    }

    private static Epub.Book build(Pdb p, Head h, File f) throws Exception {
        TextResult tr = textBuf(p, h);
        DirectBuf db = tr.buf;
        boolean[] bodyCut = new boolean[] { tr.truncated };
        int textEnd = sliceFdst(p, h, db.rawBuf(), db.rawLen(), tr.truncated, bodyCut);
        boolean bodyTruncated = bodyCut[0];
        if (bodyTruncated && h.encoding == 65001) textEnd = utf8SafeLen(db.rawBuf(), textEnd);
        String html = new String(db.rawBuf(), 0, textEnd, cs(h.encoding));
        db = null;
        boolean kf8 = h.version >= 8;
        Epub.Book book = new Epub.Book();
        book.truncated = bodyTruncated;
        tr = null;
        Epub.MetadataBudget metadata = isLowMemHeap()
            ? new Epub.MetadataBudget(32768, 2 * 1024 * 1024)
            : new Epub.MetadataBudget(131072, 8 * 1024 * 1024);
        long[] total = new long[] { 0 };
        int[] k = new int[] { 0 };
        // 只在书自身的章节边界解析。按长度切 HTML 会破坏跨片的链接、锚点和正文。
        Matcher m = (kf8 ? P_HTMLSTART : P_PAGEBREAK).matcher(html);
        int last = 0;
        StringBuilder cur = new StringBuilder();
        boolean keep = true;
        while (keep && m.find()) {
            int at = m.start();
            if (at > last) cur.append(html, last, at);
            last = kf8 ? at : m.end();
            if (cur.length() >= 2000 || cur.indexOf("<img") >= 0) {
                String part = cur.toString();
                cur = new StringBuilder();
                keep = appendPart(book, part, h, kf8, total, k, metadata);
            }
        }
        if (keep) {
            String tail = null;
            if (cur.length() == 0) {
                if (last < html.length()) tail = last == 0 ? html : html.substring(last);
            } else {
                cur.append(html, last, html.length());
                tail = cur.toString();
            }
            m = null;
            html = null;
            cur = null;
            if (tail != null) appendPart(book, tail, h, kf8, total, k, metadata);
        }
        h.flowData = null;
        book.metadataLimited = metadata.limited;
        if (book.chapters.isEmpty()) throw new Exception("这本 MOBI 里没有读得出来的文字");
        List<String> titles = new ArrayList<String>();
        for (int i = 0; i < book.chapters.size(); i++) titles.add("");
        Epub.nameTitles(book.chapters, titles, h.title);
        Epub.buildToc(book, null, null);
        return book;
    }

    private static boolean appendPart(Epub.Book book, String part, Head h, boolean kf8, long[] total, int[] k,
                                      Epub.MetadataBudget metadata) {
        if (total[0] >= Epub.MAX_CHARS) {
            book.truncated = true;
            return false;
        }
        part = images(part, h, kf8);
        Epub.Chapter c = Epub.parseChapter(part, String.format(Locale.US, "part%04d.html", k[0]++), metadata);
        if (c.text.trim().length() == 0 && c.imgs.isEmpty()) return true;
        if (total[0] + c.text.length() > Epub.MAX_CHARS) {
            book.truncated = true;
            if (!book.chapters.isEmpty()) return false;
            int allow = (int) Math.max(1024L, Epub.MAX_CHARS - total[0]);
            trimChapter(c, allow);
            total[0] += c.text.length();
            c.title = "";
            book.chapters.add(c);
            return false;
        }
        total[0] += c.text.length();
        c.title = "";
        book.chapters.add(c);
        return true;
    }

    /** 截断首章正文时同步裁剪 links / imgs / heads / ids，避免保留指向截断区之外的越界偏移。 */
    static void trimChapter(Epub.Chapter c, int maxLen) {
        if (c == null || c.text == null) return;
        if (maxLen < 0) maxLen = 0;
        if (c.text.length() <= maxLen) return;
        int cut = maxLen;
        int nl = c.text.lastIndexOf('\n', cut);
        if (nl > cut / 2) cut = nl;
        if (cut > 0 && cut < c.text.length() && Character.isLowSurrogate(c.text.charAt(cut))) cut--;
        String was = c.text;
        c.text = c.text.substring(0, cut);
        c.styles = Epub.clipStyles(c.styles, c.text.length());
        Epub.inlineRetext(was, c.text);
        int len = c.text.length();
        if (!c.links.isEmpty()) {
            List<Epub.Link> kept = new ArrayList<Epub.Link>();
            for (Epub.Link lk : c.links) {
                if (lk.start >= 0 && lk.start < len) {
                    if (lk.end > len) lk.end = len;
                    if (lk.end > lk.start) kept.add(lk);
                }
            }
            c.links = kept;
        }
        if (!c.imgs.isEmpty()) {
            List<Epub.Img> kept = new ArrayList<Epub.Img>();
            for (Epub.Img im : c.imgs) {
                if (im.pos >= 0 && im.pos < len) kept.add(im);
            }
            c.imgs = kept;
        }
        if (!c.heads.isEmpty()) {
            List<int[]> kept = new ArrayList<int[]>();
            for (int[] hd : c.heads) {
                if (hd != null && hd.length > 0 && hd[0] >= 0 && hd[0] < len) kept.add(hd);
            }
            c.heads = kept;
        }
        if (!c.ids.isEmpty()) {
            java.util.Map<String, int[]> kept = new java.util.HashMap<String, int[]>();
            for (java.util.Map.Entry<String, int[]> e : c.ids.entrySet()) {
                int[] v = e.getValue();
                if (v != null && v.length > 0 && v[0] >= 0 && v[0] < len) {
                    if (v.length > 1 && v[1] > len) v[1] = len;
                    kept.put(e.getKey(), v);
                }
            }
            c.ids = kept;
        }
    }

    /** 封面图片的原始字节（EXTH 201）；没有返回 null。 */
    static byte[] cover(File f, int maxBytes) {
        int limit = Math.min(maxBytes, MAX_COVER_BYTES);
        if (limit <= 0) return null;
        Pdb p = null;
        try {
            p = new Pdb(f);
            Head h = head(p, 0);
            if (h.coverOff < 0 || h.firstImage < 0) return null;
            return p.rec(h.firstImage + h.coverOff, limit);
        } catch (Throwable t) { return null; }
        finally { if (p != null) p.close(); }
    }

    static String title(File f) {
        Pdb p = null;
        try { p = new Pdb(f); Head h = head(p, 0); return h.title; }
        catch (Throwable t) { return null; }
        finally { if (p != null) p.close(); }
    }

    private static final Pattern P_PAGEBREAK = Pattern.compile("(?i)<mbp:pagebreak[^>]*>");
    private static final Pattern P_HTMLSTART = Pattern.compile("(?i)<html[\\s>]");

    private static final Pattern P_RECINDEX = Pattern.compile("(?i)recindex\\s*=\\s*[\"']?(\\d+)[\"']?");
    private static final Pattern P_EMBED = Pattern.compile("(?i)kindle:embed:([0-9A-V]+)(\\?[^\"'\\s>]*)?");
    private static final Pattern P_FLOW = Pattern.compile("(?i)kindle:flow:([0-9A-V]+)\\?mime=image/svg");
    private static final Pattern P_IMGTAG = Pattern.compile("(?i)<(img|image)\\b[^>]*>");

    /** 图片地址换成 mobirec:&lt;整个文件里的记录号&gt;（Epub.parseChapter 当成普通的 &lt;img src&gt;）。 */
    static String images(String part, Head h, boolean kf8) {
        if (h.firstImage < 0 || part.indexOf("<img") < 0 && part.indexOf("<IMG") < 0 && part.indexOf("kindle:embed") < 0 && part.indexOf("<image") < 0) return part;
        int first = h.base + h.firstImage;
        StringBuffer sb = new StringBuffer();
        Matcher m = P_IMGTAG.matcher(part);
        while (m.find()) {
            String tag = m.group();
            int rec = -1;
            Matcher r = P_RECINDEX.matcher(tag);
            if (r.find()) { try { rec = first + Integer.parseInt(r.group(1)) - 1; } catch (NumberFormatException ignored) { } }
            else {
                Matcher e = P_EMBED.matcher(tag);
                if (e.find()) { try { rec = first + Integer.parseInt(e.group(1), 32) - 1; } catch (NumberFormatException ignored) { } }
                else {
                    // SVG 流（KF8 的封面页）：取 SVG 里的第一张图
                    Matcher fm = P_FLOW.matcher(tag);
                    if (fm.find() && h.flowData != null) {
                        try {
                            int fi = Integer.parseInt(fm.group(1), 32);
                            if (fi > 0 && fi < h.flowData.length && h.flowData[fi] != null) {
                                Matcher se = P_EMBED.matcher(new String(h.flowData[fi], "ISO-8859-1"));
                                if (se.find()) rec = first + Integer.parseInt(se.group(1), 32) - 1;
                            }
                        } catch (Exception ignored) { }
                    }
                }
            }
            String t = tag;
            if (rec >= 0) {
                // <img src / recindex>，KF8 封面页的 SVG <image xlink:href="kindle:embed:…">
                boolean svg = m.group(1).equalsIgnoreCase("image");
                t = tag.replaceAll("(?i)\\s(src|recindex|hirecindex|lorecindex|xlink:href|href)\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)", " ");
                t = svg ? t.replaceFirst("(?i)^<image", "<image xlink:href=\"" + REC + rec + "\"")
                        : t.replaceFirst("(?i)^<img", "<img src=\"" + REC + rec + "\"");
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(t));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** 一条资源记录（插图）。src = mobirec:&lt;n&gt;。 */
    static byte[] resource(File f, String src, int maxBytes) {
        if (src == null || !src.startsWith(REC)) return null;
        int limit = Math.min(maxBytes, MAX_RESOURCE_BYTES);
        if (limit <= 0) return null;
        Pdb p = null;
        try {
            int n = Integer.parseInt(src.substring(REC.length()));
            p = new Pdb(f);
            return p.rec(n, limit);
        } catch (Throwable t) { return null; }
        finally { if (p != null) p.close(); }
    }

    // ------------------------------------------------------------------ 解压

    static byte[] text(Pdb p, Head h) throws Exception {
        TextResult tr = textBuf(p, h);
        DirectBuf db = tr.buf;
        boolean[] bodyCut = new boolean[] { tr.truncated };
        int end = sliceFdst(p, h, db.rawBuf(), db.rawLen(), tr.truncated, bodyCut);
        if (bodyCut[0] && h.encoding == 65001) end = utf8SafeLen(db.rawBuf(), end);
        return java.util.Arrays.copyOf(db.rawBuf(), end);
    }

    private static TextResult textBuf(Pdb p, Head h) throws Exception {
        Huff huff = null;
        if (h.compression == 17480) {
            if (h.huffRec < 0) throw new Exception("MOBI 的 HUFF 表找不到");
            huff = new Huff(p.rec(h.base + h.huffRec, MAX_TABLE_BYTES));
            for (int i = 1; i < h.huffCount; i++) huff.cdic(p.rec(h.base + h.huffRec + i, MAX_TABLE_BYTES));
        } else if (h.compression != 1 && h.compression != 2) throw new Exception("不认识的 MOBI 压缩方式 " + h.compression);
        int textLimit = textLimitBytes();
        boolean truncated = false;
        DirectBuf out = new DirectBuf((int) Math.min(Math.max(h.textLength + 16, 4096L), Math.min(textLimit, 2 * 1024 * 1024)));
        for (int i = 1; i <= h.textRecords; i++) {
            long rlen = p.recLen(h.base + i);
            if (rlen < 0) throw new Exception("MOBI 正文记录损坏（记录 " + i + " 无效）");
            if (rlen > MAX_TEXT_REC_BYTES) throw new Exception("MOBI 单条正文记录过大（超过 " + (MAX_TEXT_REC_BYTES / 1024) + " KB）");
            byte[] r = p.rec(h.base + i, MAX_TEXT_REC_BYTES);
            if (r == null) throw new Exception("MOBI 正文记录读取失败（记录 " + i + "）");
            int n = r.length - trailing(r, h.extraFlags);
            if (n <= 0) continue;
            byte[] d = h.compression == 2 ? palmdoc(r, n) : h.compression == 1 ? java.util.Arrays.copyOf(r, n) : huff.unpack(r, n);
            int rem = textLimit - out.size();
            if (rem <= 0) { truncated = true; break; }
            if (d.length > rem) {
                out.write(d, 0, rem);
                truncated = true;
                break;
            }
            out.write(d, 0, d.length);
            if (out.size() >= textLimit && i < h.textRecords) { truncated = true; break; }
        }
        return new TextResult(out, truncated);
    }

    // KF8：正文之后还有 CSS / SVG 等流（FDST 表），正文只要第一条；仅保留非正文小切片（不驻留整块 all）
    private static int sliceFdst(Pdb p, Head h, byte[] all, int len, boolean rawTruncated, boolean[] bodyCut) throws Exception {
        int end = len;
        boolean cut = rawTruncated;
        if (h.fdst > 0) {
            byte[] fd = p.rec(h.base + h.fdst, MAX_TABLE_BYTES);
            if (fd != null && fd.length >= 20 && fd[0] == 'F' && fd[1] == 'D' && fd[2] == 'S' && fd[3] == 'T' && u32(fd, 8) >= 1) {
                long atL = u32(fd, 4);
                if (atL >= 12 && atL < fd.length) {
                    int cnt = (int) Math.min(u32(fd, 8), 4096), at = (int) atL;
                    byte[][] flowData = new byte[cnt][];
                    long kept = 0, f0end = 0;
                    for (int i = 0; i < cnt && at + i * 8 + 8 <= fd.length; i++) {
                        long a = u32(fd, at + i * 8), b = u32(fd, at + i * 8 + 4);
                        if (i == 0) { f0end = b; continue; }
                        long be = Math.min(b, len);
                        if (a >= 0 && be > a && be - a < 1024 * 1024 && kept + (be - a) <= 2 * 1024 * 1024) {
                            flowData[i] = java.util.Arrays.copyOfRange(all, (int) a, (int) be);
                            kept += (be - a);
                        }
                    }
                    h.flowData = flowData;
                    if (f0end > 0 && f0end <= len) {
                        end = (int) f0end;
                        cut = false;
                    }
                }
            }
        } else if (h.textLength > 0 && h.textLength <= len) {
            end = (int) h.textLength;
            cut = false;
        }
        if (bodyCut != null && bodyCut.length > 0) bodyCut[0] = cut;
        return end;
    }

    /** 每条正文记录末尾的附加数据（多字节字符补齐、索引）有多长，按 MOBI 头的 extra data flags。 */
    static int trailing(byte[] r, int flags) {
        int size = r.length, num = 0;
        for (int fl = flags >> 1; fl != 0; fl >>= 1) {
            if ((fl & 1) != 0) {
                int ptr = size - num, bit = 0, v = 0;
                while (ptr > 0) {
                    int b = r[ptr - 1] & 0xff;
                    v |= (b & 0x7f) << bit;
                    bit += 7; ptr--;
                    if ((b & 0x80) != 0 || bit >= 28) break;
                }
                num += v;
            }
        }
        if ((flags & 1) != 0 && size - num - 1 >= 0) num += (r[size - num - 1] & 3) + 1;
        return Math.max(0, Math.min(size, num));
    }

    private static final int MAX_PALMDOC_OUT = 4 * 1024 * 1024;

    /** PalmDOC（LZ77 变体）。 */
    static byte[] palmdoc(byte[] in, int len) {
        if (len <= 0) return new byte[0];
        if (len > in.length) len = in.length;
        int initCap = (int) Math.min(Math.max(4096L, (long) len * 4), 65536L);
        byte[] buf = new byte[initCap];
        int n = 0, i = 0;
        while (i < len && n < MAX_PALMDOC_OUT) {
            int c = in[i++] & 0xff;
            if (n + 16 > buf.length) {
                int next = Math.min(buf.length * 2, MAX_PALMDOC_OUT + 16);
                if (next <= buf.length) break;
                buf = java.util.Arrays.copyOf(buf, next);
            }
            if (c >= 1 && c <= 8) {
                for (int k = 0; k < c && i < len && n < MAX_PALMDOC_OUT; k++) buf[n++] = in[i++];
            } else if (c < 0x80) {
                buf[n++] = (byte) c;
            } else if (c >= 0xC0) {
                buf[n++] = ' ';
                buf[n++] = (byte) (c ^ 0x80);
            } else {
                if (i >= len) break;
                int c2 = in[i++] & 0xff;
                int x = (c << 8) | c2;
                int dist = (x >> 3) & 0x7FF, cnt = (x & 7) + 3;
                if (dist == 0 || dist > n) continue;
                for (int k = 0; k < cnt && n < MAX_PALMDOC_OUT; k++) { buf[n] = buf[n - dist]; n++; }
            }
        }
        return java.util.Arrays.copyOf(buf, n);
    }

    /** HUFF/CDIC（kindlegen -c2 的压缩）。 */
    static final class Huff {
        private static final int MAX_HUFF_OUT = 2 * 1024 * 1024;
        private static final int MAX_DICT_ENTRIES = 131072;
        private final long maxDictBytes = isLowMemHeap() ? 4L * 1024 * 1024 : 8L * 1024 * 1024;
        final long[][] dict1 = new long[256][];   // {codelen, term, maxcode}
        final long[] mincode = new long[33], maxcode = new long[33];
        final List<byte[]> dict = new ArrayList<byte[]>();
        final List<Boolean> done = new ArrayList<Boolean>();
        private long dictBytes = 0;

        Huff(byte[] h) throws Exception {
            if (h == null || h.length < 24 || h[0] != 'H' || h[1] != 'U' || h[2] != 'F' || h[3] != 'F') throw new Exception("MOBI 的 HUFF 表坏了");
            long off1L = u32(h, 8), off2L = u32(h, 12);
            if (off1L < 24 || off1L + 256L * 4 > h.length || off2L < 24 || off2L + 32L * 8 > h.length) throw new Exception("MOBI 的 HUFF 表坏了");
            int off1 = (int) off1L, off2 = (int) off2L;
            for (int i = 0; i < 256; i++) {
                long v = u32(h, off1 + i * 4);
                long codelen = v & 0x1F, term = v & 0x80, max = v >>> 8;
                if (codelen == 0) throw new Exception("MOBI 的 HUFF 表坏了");   // a 0-bit code consumed nothing: unpack() looped forever
                max = ((max + 1) << (32 - codelen)) - 1;
                dict1[i] = new long[] { codelen, term, max };
            }
            mincode[0] = 0; maxcode[0] = 0;
            for (int cl = 1; cl <= 32; cl++) {
                long mn = u32(h, off2 + (cl - 1) * 8), mx = u32(h, off2 + (cl - 1) * 8 + 4);
                mincode[cl] = mn << (32 - cl);
                maxcode[cl] = ((mx + 1) << (32 - cl)) - 1;
            }
        }

        void cdic(byte[] c) throws Exception {
            if (c == null || c.length < 16 || c[0] != 'C' || c[1] != 'D' || c[2] != 'I' || c[3] != 'C') throw new Exception("MOBI 的 CDIC 表坏了");
            long phrases = u32(c, 8), bits = u32(c, 12);
            if (bits > 20 || phrases < dict.size()) throw new Exception("MOBI 的 CDIC 表坏了");
            long n = Math.min(1L << bits, phrases - dict.size());
            if (n < 0 || dict.size() + n > MAX_DICT_ENTRIES || 16L + n * 2 > c.length) throw new Exception("MOBI 的 CDIC 表坏了");
            for (int i = 0; i < n; i++) {
                int off = u16(c, 16 + i * 2);
                if (16 + off + 2 > c.length) throw new Exception("MOBI 的 CDIC 表坏了");
                int blen = u16(c, 16 + off);
                int l = blen & 0x7fff;
                if (18L + off + l > c.length) throw new Exception("MOBI 的 CDIC 表坏了");
                dictBytes += l + 24L;
                if (dictBytes > maxDictBytes) throw new Exception("MOBI 的 CDIC 字典过大");
                byte[] s = java.util.Arrays.copyOfRange(c, 18 + off, 18 + off + l);
                dict.add(s);
                done.add((blen & 0x8000) != 0);
            }
        }

        byte[] unpack(byte[] in, int len) throws Exception { return unpack(in, len, 0, new long[] { maxDictBytes }); }

        private byte[] unpack(byte[] in, int len, int depth, long[] workBudget) throws Exception {
            if (depth > 32) throw new Exception("MOBI 的 HUFF 数据坏了");
            if (len < 0 || (long) len + 8 > workBudget[0]) throw new Exception("MOBI 的 HUFF 数据过大");
            workBudget[0] -= (long) len + 8;
            byte[] d = java.util.Arrays.copyOf(in, len + 8);
            long bitsleft = (long) len * 8;
            int pos = 0;
            long x = q(d, pos);
            int n = 32;
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(Math.max((long) len * 3, 256L), 65536L));
            while (true) {
                if (n <= 0) { pos += 4; x = q(d, pos); n += 32; }
                long code = (x >>> n) & 0xFFFFFFFFL;
                long[] e = dict1[(int) (code >>> 24)];
                int codelen = (int) e[0];
                long max = e[2];
                if (e[1] == 0) {
                    while (codelen < 32 && code < mincode[codelen]) codelen++;
                    max = maxcode[codelen];
                }
                n -= codelen;
                bitsleft -= codelen;
                if (bitsleft < 0) break;
                int r = (int) ((max - code) >>> (32 - codelen));
                if (r < 0 || r >= dict.size()) throw new Exception("MOBI 的 HUFF 数据坏了");
                byte[] s = dict.get(r);
                if (!done.get(r)) {
                    byte[] prev = s;
                    s = unpack(s, s.length, depth + 1, workBudget);
                    dictBytes += Math.max(0L, (long) s.length - prev.length);
                    if (dictBytes > maxDictBytes) throw new Exception("MOBI 的 HUFF 数据过大");
                    dict.set(r, s);
                    done.set(r, true);
                }
                if (out.size() + s.length > MAX_HUFF_OUT || s.length > workBudget[0]) throw new Exception("MOBI 的 HUFF 数据过大");
                workBudget[0] -= s.length;
                out.write(s, 0, s.length);
                if (pos + 8 > d.length) break;
            }
            return out.toByteArray();
        }

        private static long q(byte[] d, int p) {
            long v = 0;
            for (int i = 0; i < 8; i++) v = (v << 8) | (p + i < d.length ? d[p + i] & 0xff : 0);
            return v;
        }
    }
}
