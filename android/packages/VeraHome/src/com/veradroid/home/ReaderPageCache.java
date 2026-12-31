package com.veradroid.home;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Arrays;

/**
 * 分页结果的磁盘缓存（perf/reader）。整本分页在大书上要几十秒到几分钟（模拟器 10 MB TXT 更久），同一本书、同一套排版
 * 第二次打开直接用上次的页表：页码、目录跳转、进度条马上能用，后台不再跑一遍 StaticLayout。
 *
 * 只存页表（每页：第几章、起、止）和每章第一页的下标，不存文字。用不用由三样决定，有一样不对就当没有、照常分页：
 *  - 文件名：书（路径、大小、修改时间，Epub.cacheName）+ 排版签名的 hash；
 *  - 文件里存的完整排版签名（ReaderActivity.Geometry.sig 再加像素密度、字体名、章节断点、版本号）一字不差；
 *  - 每章文字的长度和 hashCode（读书的代码改了、读到的正文不一样就不用）。
 * 放在 cache/readerpages，最多 MAX_FILES 个，写新的时按修改时间删最旧的；每次分页完只写一个文件（几十 KB），不刷盘。
 * 纯 Java（tests-jvm 的 ReaderPageCacheTest）。
 */
final class ReaderPageCache {
    private ReaderPageCache() { }

    /** 格式或分页算法改了就加一（旧缓存自动作废）。 */
    static final int VER = 1;
    static final int MAGIC = 0x56445047;   // "VDPG"
    static final int MAX_FILES = 24;

    /** 一本书的页表：pages = [章, 起, 止] × 页数；starts = 每章第一页的下标（和 ReaderActivity.paginate 的 starts 一样）。 */
    static final class Table {
        final int[] pages; final int[] starts;
        Table(int[] pages, int[] starts) { this.pages = pages; this.starts = starts; }
        int count() { return pages.length / 3; }
        @Override public boolean equals(Object o) {
            return o instanceof Table && Arrays.equals(pages, ((Table) o).pages) && Arrays.equals(starts, ((Table) o).starts);
        }
        @Override public int hashCode() { return Arrays.hashCode(pages) * 31 + Arrays.hashCode(starts); }
    }

    /** 每章文字的指纹：{长度, String.hashCode} 两两一组（hashCode 算一次就记在字符串里；10 MB 的书在 Kindle 上几十毫秒）。 */
    static int[] fingerprint(java.util.List<String> texts) {
        int[] f = new int[texts.size() * 2];
        for (int i = 0; i < texts.size(); i++) { String s = texts.get(i); f[2 * i] = s.length(); f[2 * i + 1] = s.hashCode(); }
        return f;
    }

    static File file(File dir, String bookName, String sig) {
        return new File(dir, bookName + "-" + Integer.toHexString(sig.hashCode()) + ".pg");
    }

    /** 读缓存；没有、读不了或任何一样对不上返回 null。 */
    /** 上一次 read 没用上的原因（只给计时日志看）。 */
    static volatile String lastMiss = "";

    static Table read(File f, String sig, int[] fp) {
        lastMiss = "no file";
        if (f == null || !f.isFile() || f.length() > 64L * 1024 * 1024) return null;
        DataInputStream in = null;
        try {
            in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 65536));
            lastMiss = "header";
            if (in.readInt() != MAGIC || in.readInt() != VER) return null;
            lastMiss = "signature";
            if (!sig.equals(in.readUTF())) return null;
            lastMiss = "text";
            int nf = in.readInt();
            if (nf != fp.length) return null;
            for (int i = 0; i < nf; i++) if (in.readInt() != fp[i]) return null;
            lastMiss = "table";
            int ns = in.readInt();
            if (ns != fp.length / 2) return null;
            int[] starts = new int[ns];
            for (int i = 0; i < ns; i++) starts[i] = in.readInt();
            int np = in.readInt();
            if (np < 0 || np > 50_000_000 / 3) return null;
            int[] pages = new int[np * 3];
            for (int i = 0; i < pages.length; i++) pages[i] = in.readInt();
            if (in.readInt() != MAGIC) return null;    // 写到一半的文件
            Table t = new Table(pages, starts);
            lastMiss = "invalid table";
            if (!valid(t, fp)) return null;
            lastMiss = "";
            return t;
        } catch (Throwable e) {
            lastMiss = "read error " + e.getClass().getSimpleName();
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    /** 页表本身说得通：章号递增、每页在这一章的文字里、starts 和页对得上（坏文件不至于让阅读页越界）。 */
    static boolean valid(Table t, int[] fp) {
        int n = t.count(), nch = fp.length / 2;
        if (t.starts.length != nch) return false;
        int prevCh = 0, prevEnd = 0;
        for (int i = 0; i < n; i++) {
            int ch = t.pages[3 * i], s = t.pages[3 * i + 1], e = t.pages[3 * i + 2];
            if (ch < 0 || ch >= nch || ch < prevCh || s < 0 || e <= s || e > fp[2 * ch]) return false;
            if (ch == prevCh && i > 0 && s < prevEnd) return false;
            prevCh = ch; prevEnd = e;
        }
        int k = 0;
        for (int c = 0; c < nch; c++) {
            while (k < n && t.pages[3 * k] < c) k++;
            if (t.starts[c] != k) return false;
        }
        return true;
    }

    /** 写缓存（先写临时文件再改名）；目录里超过 MAX_FILES 个就删最旧的。失败不要紧，下次照常分页。 */
    static boolean write(File f, String sig, int[] fp, Table t) {
        if (f == null) return false;
        File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return false;
        File tmp = new File(f.getPath() + ".tmp");
        DataOutputStream o = null;
        try {
            o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 65536));
            o.writeInt(MAGIC); o.writeInt(VER); o.writeUTF(sig);
            o.writeInt(fp.length); for (int v : fp) o.writeInt(v);
            o.writeInt(t.starts.length); for (int v : t.starts) o.writeInt(v);
            o.writeInt(t.count()); for (int v : t.pages) o.writeInt(v);
            o.writeInt(MAGIC);
            o.close(); o = null;
            if (!tmp.renameTo(f)) { tmp.delete(); return false; }
        } catch (Throwable e) {
            if (o != null) try { o.close(); } catch (Throwable ignored) { }
            tmp.delete();
            return false;
        }
        prune(dir, f);
        return true;
    }

    static void prune(File dir, File keep) {
        File[] all = dir == null ? null : dir.listFiles();
        if (all == null || all.length <= MAX_FILES) return;
        Arrays.sort(all, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) { return Long.compare(a.lastModified(), b.lastModified()); }
        });
        int extra = all.length - MAX_FILES;
        for (File x : all) {
            if (extra <= 0) break;
            if (x.equals(keep)) continue;
            if (x.delete()) extra--;
        }
    }
}
