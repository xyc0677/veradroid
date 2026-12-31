package com.veradroid.home;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 封面：java com.veradroid.home.CoverPickTest [放着 imgtest*.mobi / *.azw3 的目录]
 * 各种格式的封面从哪里取（EPUB 四种写法、FB2 coverpage、DOCX 缩略图、MOBI EXTH 201）、“第一张插图”、
 * 文字封面版式的确定性、磁盘缓存键、内存缓存按字节的上限（CoverLru / memBudget）。测试书在临时目录里现做。
 */
public class CoverPickTest {
    static int fails = 0, checks = 0;
    static void check(boolean ok, String what) { checks++; if (!ok) { fails++; System.out.println("FAIL " + what); } else System.out.println("ok   " + what); }

    static final Random R = new Random(7);
    /** 假图片：JPEG 头 + 随机字节（CoverPick 只取字节，不解码）。 */
    static byte[] img(int n, int tag) { byte[] b = new byte[n]; R.nextBytes(b); b[0] = (byte) 0xFF; b[1] = (byte) 0xD8; b[2] = (byte) tag; return b; }

    static File tmp;

    static File zip(String name, Object... kv) throws Exception {
        File f = new File(tmp, name);
        ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f));
        for (int i = 0; i < kv.length; i += 2) {
            z.putNextEntry(new ZipEntry((String) kv[i]));
            Object v = kv[i + 1];
            z.write(v instanceof byte[] ? (byte[]) v : ((String) v).getBytes("UTF-8"));
            z.closeEntry();
        }
        z.close();
        return f;
    }

    static final String CONTAINER = "<?xml version=\"1.0\"?><container><rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>";
    static String opf(String meta, String manifest, String spine) {
        return "<?xml version=\"1.0\"?><package xmlns=\"http://www.idpf.org/2007/opf\"><metadata><dc:title>书</dc:title>" + meta + "</metadata><manifest>"
            + manifest + "</manifest><spine>" + spine + "</spine></package>";
    }
    static String page(String body) { return "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:xlink=\"http://www.w3.org/1999/xlink\"><body>" + body + "</body></html>"; }

    public static void main(String[] args) throws Exception {
        tmp = new File(System.getProperty("java.io.tmpdir"), "vd-cover-" + System.nanoTime());
        tmp.mkdirs();
        byte[] cover = img(20000, 1), pic = img(30000, 2), other = img(9000, 3), tiny = img(800, 4);

        // 1. EPUB：<meta name="cover" content="id">，content 在 name 前面也认
        File e1 = zip("meta.epub", "META-INF/container.xml", CONTAINER,
            "OEBPS/content.opf", opf("<meta content=\"cv\" name=\"cover\"/>",
                "<item id=\"a\" href=\"images/a.jpg\" media-type=\"image/jpeg\"/><item id=\"cv\" href=\"images/c%20v.jpg\" media-type=\"image/jpeg\"/>"
                + "<item id=\"t\" href=\"text/c1.xhtml\" media-type=\"application/xhtml+xml\"/>", "<itemref idref=\"t\"/>"),
            "OEBPS/images/a.jpg", other, "OEBPS/images/c v.jpg", cover,
            "OEBPS/text/c1.xhtml", page("<p>x</p><img src=\"../images/tiny.png\"/><img src=\"../images/c%20v.jpg\"/><img src=\"../images/p.jpg\"/>"),
            "OEBPS/images/tiny.png", tiny, "OEBPS/images/p.jpg", pic);
        check(Arrays.equals(CoverPick.embedded(e1), cover), "EPUB meta name=cover（百分号转义的文件名）");
        check(Arrays.equals(CoverPick.firstIllustration(e1), pic), "EPUB 第一张插图：跳过小图和封面");

        // 2. EPUB3：properties="cover-image"
        File e2 = zip("prop.epub", "META-INF/container.xml", CONTAINER,
            "OEBPS/content.opf", opf("", "<item id=\"x\" href=\"x.png\" media-type=\"image/png\"/><item id=\"c\" properties=\"cover-image\" href=\"img/front.jpg\" media-type=\"image/jpeg\"/>", ""),
            "OEBPS/x.png", other, "OEBPS/img/front.jpg", cover);
        check(Arrays.equals(CoverPick.embedded(e2), cover), "EPUB3 properties=cover-image");

        // 3. 名字里带 cover 的图
        File e3 = zip("name.epub", "META-INF/container.xml", CONTAINER,
            "OEBPS/content.opf", opf("", "<item id=\"x\" href=\"x.jpg\" media-type=\"image/jpeg\"/><item id=\"y\" href=\"MyCover.JPG\" media-type=\"image/jpeg\"/>", ""),
            "OEBPS/x.jpg", other, "OEBPS/MyCover.JPG", cover);
        check(Arrays.equals(CoverPick.embedded(e3), cover), "EPUB 名字带 cover 的图");

        // 4. 什么都没写：第一张图；没有 container.xml 也能找到 opf
        File e4 = zip("first.epub", "content.opf", opf("", "<item id=\"t\" href=\"t.xhtml\"/><item id=\"y\" href=\"pics/one.png\"/><item id=\"z\" href=\"pics/two.png\"/>", "<itemref idref=\"t\"/>"),
            "t.xhtml", page("<svg><image xlink:href=\"pics/two.png\"/></svg>"), "pics/one.png", cover, "pics/two.png", other);
        check(Arrays.equals(CoverPick.embedded(e4), cover), "EPUB 没写封面：第一张图");
        check(Arrays.equals(CoverPick.firstIllustration(e4), other), "EPUB SVG <image xlink:href> 也算插图");

        // 5. 没有图的 EPUB
        File e5 = zip("noimg.epub", "META-INF/container.xml", CONTAINER, "OEBPS/content.opf", opf("", "<item id=\"t\" href=\"t.xhtml\"/>", "<itemref idref=\"t\"/>"), "OEBPS/t.xhtml", page("<p>字</p>"));
        check(CoverPick.embedded(e5) == null, "EPUB 没有图：null（文字封面）");
        check(CoverPick.firstIllustration(e5) == null, "EPUB 没有插图：null");

        // 6. FB2：coverpage + 正文里的插图（base64 带换行）
        String b64c = b64(cover), b64p = b64(pic);
        String fb2 = "<?xml version=\"1.0\" encoding=\"utf-8\"?><FictionBook xmlns:l=\"http://www.w3.org/1999/xlink\"><description><title-info>"
            + "<book-title>书名</book-title><coverpage><image l:href=\"#cover.jpg\"/></coverpage></title-info></description>"
            + "<body><p>正文</p><image l:href=\"#cover.jpg\"/><image xlink:href=\"#p1\"/></body>"
            + "<binary id=\"cover.jpg\" content-type=\"image/jpeg\">" + wrap(b64c) + "</binary><binary content-type=\"image/jpeg\" id=\"p1\">" + wrap(b64p) + "</binary></FictionBook>";
        File f1 = new File(tmp, "book.fb2");
        FileOutputStream fo = new FileOutputStream(f1); fo.write(fb2.getBytes("UTF-8")); fo.close();
        check(Arrays.equals(CoverPick.embedded(f1), cover), "FB2 coverpage → binary（base64 有换行）");
        check(Arrays.equals(CoverPick.firstIllustration(f1), pic), "FB2 第一张插图跳过封面");

        // 7. DOCX：docProps/thumbnail.jpeg
        File d1 = zip("doc.docx", "[Content_Types].xml", "<Types/>", "word/document.xml", "<w:document/>", "docProps/thumbnail.jpeg", cover);
        check(Arrays.equals(CoverPick.embedded(d1), cover), "DOCX docProps/thumbnail.jpeg");
        File d2 = zip("nothumb.docx", "word/document.xml", "<w:document/>");
        check(CoverPick.embedded(d2) == null, "DOCX 没有缩略图：null");

        // 8. 其它
        File txt = new File(tmp, "a.txt"); fo = new FileOutputStream(txt); fo.write("hello".getBytes()); fo.close();
        check(CoverPick.embedded(txt) == null, "TXT 没有封面");
        File bad = new File(tmp, "bad.epub"); fo = new FileOutputStream(bad); fo.write("not a zip".getBytes()); fo.close();
        check(CoverPick.embedded(bad) == null, "坏 EPUB 不抛异常");
        check(CoverPick.canIllustrate("a.EPUB") && CoverPick.canIllustrate("b.fb2") && !CoverPick.canIllustrate("c.pdf"), "哪些格式能用第一张插图");

        // 9. MOBI / AZW3（有 calibre 转好的测试书才测）
        if (args.length > 0) {
            File[] fs = new File(args[0]).listFiles();
            int n = 0;
            if (fs != null) for (File f : fs) {
                String nm = f.getName().toLowerCase();
                if (!(nm.endsWith(".mobi") || nm.endsWith(".azw3"))) continue;
                byte[] b = CoverPick.embedded(f);
                check(b != null && b.length > 100 && ((b[0] & 0xff) == 0x89 || (b[0] & 0xff) == 0xFF), f.getName() + ": EXTH 201 封面是图片");
                n++;
            }
            if (n == 0) System.out.println("skip MOBI（目录里没有 .mobi / .azw3）");
        } else System.out.println("skip MOBI（没给测试书目录）");

        // 10. base64
        check(new String(CoverPick.base64("aGVs\nbG8g d29y\r\nbGQ="), "UTF-8").equals("hello world"), "base64 跳过空白、遇 = 停");

        // 11. 文字封面版式：只看书名，确定；6 种都用得上
        check(CoverPick.pattern("三体", 6) == CoverPick.pattern("三体", 6), "同一书名同一版式");
        check(CoverPick.pattern("三体", 6) == ("三体".hashCode() & 0x7fffffff) % 6, "版式算法和老版本一样（升级后封面不变）");
        boolean[] used = new boolean[6];
        for (int i = 0; i < 200; i++) used[CoverPick.pattern("书" + i, 6)] = true;
        boolean all = true; for (boolean u : used) all &= u;
        check(all, "200 个书名用到全部 6 种版式");
        check(CoverPick.pattern(null, 6) == CoverPick.pattern("", 6) && CoverPick.pattern("x", 0) == 0, "空书名 / n=0 不出错");
        check(CoverPick.titleScale("短") > CoverPick.titleScale("一个比较长的书名在这里") && CoverPick.titleScale("一个非常非常长的书名一直写一直写下去还没完") >= 0.09f, "长书名字号小一些但有下限");

        // 12. 磁盘缓存键
        String k = CoverPick.cacheKey("/b/a.epub", 100, 200, 380, 570);
        check(k.equals(Integer.toHexString("/b/a.epub:100:200:380x570".hashCode())), "缓存键和老版本一样（升级不重做封面）");
        check(!k.equals(CoverPick.cacheKey("/b/a.epub", 101, 200, 380, 570)), "修改时间变了换键");
        check(!k.equals(CoverPick.cacheKey("/b/a.epub", 100, 201, 380, 570)), "大小变了换键");
        check(!k.equals(CoverPick.cacheKey("/b/a.epub", 100, 200, 300, 450)), "尺寸变了换键");
        check(!k.equals(CoverPick.cacheKey("/b/b.epub", 100, 200, 380, 570)), "路径变了换键");

        // 13. 内存上限
        long pw6 = CoverPick.memBudget(1236, 1648, false, 256), pw6low = CoverPick.memBudget(1236, 1648, true, 256);
        System.out.println("     memBudget PW6 " + (pw6 >> 10) + " KB, 512MB " + (pw6low >> 10) + " KB, 6寸 " + (CoverPick.memBudget(758, 1024, true, 128) >> 10) + " KB");
        check(pw6 == 1236L * 1648 * 2 * 3, "PW6 一般机型：三屏");
        check(pw6low == 1236L * 1648 * 2 * 3 / 2, "512 MB 机型：一屏半");
        check(CoverPick.memBudget(1236, 1648, false, 48) == 48L * 1024 * 1024 / 8, "不超过堆上限的 1/8");
        check(CoverPick.memBudget(10, 10, true, 0) == 2L * 1024 * 1024, "下限 2 MB");

        // 解码采样率（封面和桌面固定格子图标共用）：大图按格子尺寸缩，不整张解
        check(CoverPick.sampleSize(4000, 4000, 150, 150) == 16, "4000px 图标解到 150px 格子：采样 16（解出 250px）");
        check(4000 / CoverPick.sampleSize(4000, 4000, 150, 150) <= 300, "采样后不超过格子 2 倍");
        check(CoverPick.sampleSize(256, 256, 150, 150) == 1, "256px 内置图标不采样");
        check(CoverPick.sampleSize(1200, 1800, 300, 450) == 2, "封面 1200x1800 → 300x450：采样 2");
        check(CoverPick.sampleSize(0, 100, 50, 50) == 1 && CoverPick.sampleSize(100, 100, 0, 0) >= 1, "尺寸无效时不出错");
        int one = 380 * 570 * 2;
        System.out.println("     PW6 一张封面 " + (one >> 10) + " KB：一般 " + pw6 / one + " 张，512MB " + pw6low / one + " 张");
        check(pw6low / one >= 12, "512 MB 机型至少放得下两页（12 张）");

        // 14. CoverLru：按字节挤掉最久没用的
        CoverLru<byte[]> lru = new CoverLru<byte[]>(1000, new CoverLru.Sizer<byte[]>() { @Override public int size(byte[] b) { return b.length; } });
        lru.put("a", new byte[400]); lru.put("b", new byte[400]);
        lru.get("a");                       // a 最近用过
        lru.put("c", new byte[400]);        // 超了：挤掉 b
        check(lru.get("b") == null && lru.get("a") != null && lru.get("c") != null, "LRU 挤掉最久没用的");
        check(lru.bytes() == 800 && lru.bytes() <= lru.max(), "字节数记得对、不超上限");
        lru.put("a", new byte[100]);
        check(lru.bytes() == 500, "替换同一个键：字节数按新的算");
        lru.remove("c");
        check(lru.bytes() == 100 && lru.size() == 1, "remove 扣掉字节");
        lru.put("big", new byte[5000]);
        check(lru.size() == 1 && lru.get("big") != null, "比上限还大的一张：只留它自己（能显示）");
        lru.setMax(10000); lru.put("x", new byte[3000]); lru.setMax(4000);
        check(lru.bytes() <= 4000 || lru.size() == 1, "调小上限马上挤");
        lru.clear();
        check(lru.size() == 0 && lru.bytes() == 0, "clear");
        for (int i = 0; i < 1000; i++) { lru.setMax(4000); lru.put("k" + i, new byte[300 + i % 7]); }
        check(lru.bytes() <= 4000, "连续放 1000 张一直不超上限（" + lru.size() + " 张，" + lru.bytes() + " 字节）");

        for (File f : tmp.listFiles()) f.delete();
        tmp.delete();
        System.out.println(checks + " checks, " + fails + " failed");
        if (fails > 0) System.exit(1);
    }

    static String b64(byte[] b) {
        String T = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < b.length; i += 3) {
            int n = (b[i] & 0xff) << 16 | (i + 1 < b.length ? (b[i + 1] & 0xff) << 8 : 0) | (i + 2 < b.length ? b[i + 2] & 0xff : 0);
            sb.append(T.charAt(n >> 18 & 63)).append(T.charAt(n >> 12 & 63));
            sb.append(i + 1 < b.length ? T.charAt(n >> 6 & 63) : '=').append(i + 2 < b.length ? T.charAt(n & 63) : '=');
        }
        return sb.toString();
    }
    static String wrap(String s) { StringBuilder sb = new StringBuilder(); for (int i = 0; i < s.length(); i += 76) sb.append(s, i, Math.min(s.length(), i + 76)).append('\n'); return sb.toString(); }
}
