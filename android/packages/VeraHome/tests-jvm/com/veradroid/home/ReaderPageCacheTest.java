package com.veradroid.home;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 分页磁盘缓存（perf/reader）：存进去的页表原样读回来；排版签名、章节文字、版本、文件尾任何一样不对都不用（照常分页）；
 * 坏页表不让阅读页越界；目录里最多留 MAX_FILES 个。
 * 用一个和 ReaderActivity.paginate 同样走法的“按字数切页”分页器造页表（StaticLayout 在 JVM 里没有）：
 * 第二次打开用缓存得到的页表和重新分页的逐页相同。
 */
public class ReaderPageCacheTest {
    static int fail;
    static void ok(String what, boolean c) { if (!c) { System.out.println("FAIL " + what); fail++; } }

    /** 和 paginate 一样：每章记第一页下标，跳过页首换行，一页最多 per 个字，页尾去掉换行空格。 */
    static ReaderPageCache.Table paginate(List<String> chs, int per) {
        List<int[]> pg = new ArrayList<int[]>(); int[] starts = new int[chs.size()];
        for (int ci = 0; ci < chs.size(); ci++) {
            String s = chs.get(ci); int i = 0; starts[ci] = pg.size();
            while (i < s.length()) {
                while (i < s.length() && (s.charAt(i) == '\n' || s.charAt(i) == '\r')) i++;
                if (i >= s.length()) break;
                int end = Math.min(s.length(), i + per);
                int nl = s.lastIndexOf('\n', end - 1);
                if (nl > i + per / 2 && end < s.length()) end = nl + 1;
                int e = end;
                while (e > i && (s.charAt(e - 1) == '\n' || s.charAt(e - 1) == ' ')) e--;
                if (e > i) pg.add(new int[] { ci, i, e });
                i = end;
            }
        }
        int[] p = new int[pg.size() * 3];
        for (int k = 0; k < pg.size(); k++) System.arraycopy(pg.get(k), 0, p, 3 * k, 3);
        return new ReaderPageCache.Table(p, starts);
    }

    static List<String> book(int seed, int nch) {
        java.util.Random r = new java.util.Random(seed);
        List<String> l = new ArrayList<String>();
        for (int c = 0; c < nch; c++) {
            StringBuilder b = new StringBuilder("第" + (c + 1) + "章\n\n");
            int paras = c == 2 ? 0 : 20 + r.nextInt(60);
            for (int p = 0; p < paras; p++) { int n = 10 + r.nextInt(200); for (int k = 0; k < n; k++) b.append((char) (0x4e00 + r.nextInt(2000))); b.append("。\n"); }
            l.add(c == 2 ? "\n\n" : b.toString());   // 第 3 章只有空行：一页都没有，starts 照样有它
        }
        return l;
    }

    public static void main(String[] a) throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "vd-pgcache-" + System.nanoTime());
        dir.mkdirs();
        List<String> chs = book(7, 12);
        int[] fp = ReaderPageCache.fingerprint(chs);
        String sig = "22|1.35|24|0|null|1224x1580|0|0.35|d2.0|n系统默认|pc1|sdk25|vc334";
        ReaderPageCache.Table first = paginate(chs, 600);
        ok("table valid", ReaderPageCache.valid(first, fp));
        File f = ReaderPageCache.file(dir, "abc-123-456.toc", sig);
        ok("write", ReaderPageCache.write(f, sig, fp, first));
        ok("no tmp left", !new File(f.getPath() + ".tmp").exists());

        // 第二次打开：缓存读回来的和重新分页的逐页相同
        ReaderPageCache.Table cached = ReaderPageCache.read(f, sig, fp);
        ok("read back", cached != null);
        ReaderPageCache.Table again = paginate(book(7, 12), 600);
        ok("cached == repaginated", again.equals(cached));
        ok("page count " + first.count(), cached != null && cached.count() == first.count() && first.count() > 20);

        // 任何一样不对就不用
        ok("other layout sig", ReaderPageCache.read(f, sig.replace("22|", "24|"), fp) == null);
        ok("other layout file name", !ReaderPageCache.file(dir, "abc-123-456.toc", sig.replace("22|", "24|")).equals(f));
        List<String> edited = new ArrayList<String>(chs);
        edited.set(5, edited.get(5).substring(0, 40) + "改" + edited.get(5).substring(41));
        ok("same length, text changed", ReaderPageCache.read(f, sig, ReaderPageCache.fingerprint(edited)) == null);
        List<String> shorter = new ArrayList<String>(chs.subList(0, 11));
        ok("chapter missing (truncated read)", ReaderPageCache.read(f, sig, ReaderPageCache.fingerprint(shorter)) == null);
        RandomAccessFile raf = new RandomAccessFile(f, "rw");
        long len = raf.length();
        raf.setLength(len - 4); raf.close();
        ok("half-written file", ReaderPageCache.read(f, sig, fp) == null);
        ReaderPageCache.write(f, sig, fp, first);
        raf = new RandomAccessFile(f, "rw"); raf.seek(8); raf.writeInt(0x7fff); raf.close();
        ok("old format version", ReaderPageCache.read(f, sig, fp) == null);

        // 坏页表：越界、倒退、starts 对不上
        int[] p = first.pages.clone(); p[3 * 4 + 2] = fp[2 * p[3 * 4]] + 5;
        ok("end past chapter", !ReaderPageCache.valid(new ReaderPageCache.Table(p, first.starts), fp));
        p = first.pages.clone(); p[p.length - 3] = 0;
        ok("chapter goes back", !ReaderPageCache.valid(new ReaderPageCache.Table(p, first.starts), fp));
        int[] st = first.starts.clone(); st[3]++;
        ok("starts mismatch", !ReaderPageCache.valid(new ReaderPageCache.Table(first.pages, st), fp));
        ok("empty chapter has a start", first.starts[2] == first.starts[3]);

        // 最多留 MAX_FILES 个，删最旧的
        for (int i = 0; i < ReaderPageCache.MAX_FILES + 5; i++) {
            File g = ReaderPageCache.file(dir, "book" + i, sig);
            ReaderPageCache.write(g, sig, fp, first);
            g.setLastModified(1_000_000_000_000L + i * 1000L);
        }
        File newest = ReaderPageCache.file(dir, "book-new", sig);
        ReaderPageCache.write(newest, sig, fp, first);
        String[] left = dir.list();
        ok("pruned to " + ReaderPageCache.MAX_FILES + " (" + left.length + ")", left.length == ReaderPageCache.MAX_FILES);
        ok("newest kept", newest.exists());
        ok("oldest gone", !ReaderPageCache.file(dir, "book0", sig).exists());

        // 指纹：长度 + hashCode，空章也行
        ok("fingerprint stable", Arrays.equals(fp, ReaderPageCache.fingerprint(book(7, 12))));
        ok("fingerprint empty", ReaderPageCache.fingerprint(java.util.Collections.singletonList("")).length == 2);

        for (File x : dir.listFiles()) x.delete();
        dir.delete();
        if (fail == 0) System.out.println("ReaderPageCacheTest: ok (" + first.count() + " pages)");
        else { System.out.println("ReaderPageCacheTest: " + fail + " failed"); System.exit(1); }
    }
}
