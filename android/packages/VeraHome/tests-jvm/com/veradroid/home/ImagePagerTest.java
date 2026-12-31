package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 批 D2：ImagePager（裁白边、版面切分、对比度、缓存）和 ComicBook（自然排序、ComicInfo、CBZ / 仅存储 CBR）。
 * 用法：java ImagePagerTest <临时目录> [perf]
 */
public class ImagePagerTest {
    static int fail;
    static void ok(String what, boolean v) { if (!v) { System.out.println("FAIL " + what); fail++; } else System.out.println("ok " + what); }
    static boolean near(float a, float b, float tol) { return Math.abs(a - b) <= tol; }
    static boolean nearBox(float[] a, float[] b, float tol) { for (int k = 0; k < 4; k++) if (!near(a[k], b[k], tol)) return false; return true; }
    static String s(float[] b) { return String.format("{%.3f,%.3f,%.3f,%.3f}", b[0], b[1], b[2], b[3]); }

    public static void main(String[] args) throws Exception {
        File dir = new File(args.length > 0 ? args[0] : System.getProperty("java.io.tmpdir"));
        dir.mkdirs();
        natural();
        comicInfo();
        archives(dir);
        wide();
        crop();
        stable();
        layouts();
        lutCache();
        settings();
        if (args.length > 1 && "perf".equals(args[1])) perf(dir);
        System.out.println(fail == 0 ? "ImagePagerTest: all ok" : "ImagePagerTest: " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ 自然排序

    static void natural() {
        List<String> in = Arrays.asList("p10.jpg", "p2.jpg", "p1.jpg", "P3.jpg", "p02.jpg", "cover.jpg", "p1a.jpg", "p 1.jpg", "ch2/001.jpg", "ch10/001.jpg", "ch2/010.jpg", "ch2/002.jpg");
        List<String> got = ImagePager.sorted(in);
        List<String> want = Arrays.asList("ch2/001.jpg", "ch2/002.jpg", "ch2/010.jpg", "ch10/001.jpg", "cover.jpg", "p 1.jpg", "p1.jpg", "p1a.jpg", "p2.jpg", "p02.jpg", "P3.jpg", "p10.jpg");
        ok("natural sort " + got, got.equals(want));
        ok("natural: 9 < 10", ImagePager.naturalCompare("img9.png", "img10.png") < 0);
        ok("natural: long numbers", ImagePager.naturalCompare("a12345678901234567890", "a12345678901234567891") < 0);
        ok("natural: case-insensitive", ImagePager.naturalCompare("ABC", "abd") < 0);
        ok("natural: equal", ImagePager.naturalCompare("x01", "x01") == 0);
        List<String> names = Arrays.asList("__MACOSX/._001.jpg", "._002.jpg", "comic/.hidden.jpg", "comic/002.JPG", "comic/001.jpeg", "ComicInfo.xml", "Thumbs.db", "comic/", "notes.txt", "comic/010.webp", "comic/003.png");
        ok("pages skip mac / hidden / non-images", ComicBook.pages(names).equals(Arrays.asList("comic/001.jpeg", "comic/002.JPG", "comic/003.png", "comic/010.webp")));
    }

    // ------------------------------------------------------------------ ComicInfo

    static void comicInfo() {
        String xml = "<?xml version=\"1.0\"?><ComicInfo xmlns:xsi=\"x\"><Title>Tom &amp; Jerry</Title><Series>Cats</Series><Number>3</Number>"
            + "<Writer>A. Writer</Writer><Penciller>B. Artist</Penciller><Manga>YesAndRightToLeft</Manga></ComicInfo>";
        ComicBook.Info i = ComicBook.parseComicInfo(xml);
        ok("comicinfo title", "Tom & Jerry".equals(i.displayTitle()));
        ok("comicinfo author", "A. Writer / B. Artist".equals(i.author()));
        ok("comicinfo rtl", i.dir == 2);
        ComicBook.Info j = ComicBook.parseComicInfo("<ComicInfo><Series>One Piece</Series><Volume>12</Volume><Number>100</Number><Writer>尾田栄一郎</Writer><Manga>Yes</Manga></ComicInfo>");
        ok("comicinfo series title " + j.displayTitle(), "One Piece Vol.12 #100".equals(j.displayTitle()));
        ok("comicinfo manga yes = rtl", j.dir == 2);
        ok("comicinfo cjk author", "尾田栄一郎".equals(j.author()));
        ok("comicinfo manga no = ltr", ComicBook.parseComicInfo("<ComicInfo><Manga>No</Manga></ComicInfo>").dir == 1);
        ok("comicinfo missing", ComicBook.parseComicInfo("<ComicInfo/>").dir == 0 && ComicBook.parseComicInfo(null).displayTitle().isEmpty());
        ok("comicinfo numeric entity", "é!".equals(ComicBook.parseComicInfo("<ComicInfo><Title>&#233;&#x21;</Title></ComicInfo>").title));
        ok("comicinfo cdata", "<b>".equals(ComicBook.parseComicInfo("<ComicInfo><Title><![CDATA[<b>]]></Title></ComicInfo>").title));
    }

    // ------------------------------------------------------------------ CBZ / CBR

    static byte[] fakeImage(int n) { byte[] b = new byte[64 + n % 7]; b[0] = (byte) 0xff; b[1] = (byte) 0xd8; b[2] = (byte) n; return b; }

    static File cbz(File dir, String name, int pages, boolean info) throws Exception {
        File f = new File(dir, name);
        ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f));
        List<Integer> order = new ArrayList<Integer>();
        for (int i = 1; i <= pages; i++) order.add(i);
        java.util.Collections.shuffle(order, new Random(7));   // 包里的顺序是乱的
        for (int i : order) { z.putNextEntry(new ZipEntry("Vol1/page" + i + ".jpg")); z.write(fakeImage(i)); z.closeEntry(); }
        z.putNextEntry(new ZipEntry("__MACOSX/Vol1/._page1.jpg")); z.write(new byte[10]); z.closeEntry();
        if (info) { z.putNextEntry(new ZipEntry("ComicInfo.xml")); z.write("<ComicInfo><Title>Sample</Title><Writer>W</Writer><Manga>YesAndRightToLeft</Manga></ComicInfo>".getBytes("UTF-8")); z.closeEntry(); }
        z.close();
        return f;
    }

    /** RAR4 块：CRC 不校验（读的那边也不校验），只要结构对。 */
    static void rarBlock(ByteArrayOutputStream o, int type, int flags, byte[] body) {
        int size = 7 + body.length;
        o.write(0); o.write(0); o.write(type); o.write(flags & 0xff); o.write(flags >> 8); o.write(size & 0xff); o.write(size >> 8);
        o.write(body, 0, body.length);
    }
    static void le32(ByteArrayOutputStream o, long v) { for (int k = 0; k < 4; k++) o.write((int) (v >> (8 * k)) & 0xff); }

    static File rar(File dir, String name, int method) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(new byte[] { 'R', 'a', 'r', '!', 0x1a, 0x07, 0x00 }, 0, 7);
        rarBlock(o, 0x73, 0, new byte[6]);
        for (String n : new String[] { "b\\10.png", "b\\2.png", "b\\1.png" }) {
            byte[] data = fakeImage(n.length());
            byte[] nb = n.getBytes("UTF-8");
            ByteArrayOutputStream h = new ByteArrayOutputStream();
            le32(h, data.length); le32(h, data.length); h.write(2); le32(h, 0); le32(h, 0); h.write(29); h.write(method);
            h.write(nb.length & 0xff); h.write(nb.length >> 8); le32(h, 0x20); h.write(nb, 0, nb.length);
            rarBlock(o, 0x74, 0x8000, h.toByteArray());
            o.write(data, 0, data.length);
        }
        rarBlock(o, 0x7B, 0, new byte[0]);
        File f = new File(dir, name);
        FileOutputStream fo = new FileOutputStream(f); fo.write(o.toByteArray()); fo.close();
        return f;
    }

    static void archives(File dir) throws Exception {
        File f = cbz(dir, "t.cbz", 12, true);
        ComicBook.Archive a = ComicBook.open(f);
        List<String> p = ComicBook.pages(a.names());
        ok("cbz: 12 pages in natural order", p.size() == 12 && p.get(0).equals("Vol1/page1.jpg") && p.get(1).equals("Vol1/page2.jpg") && p.get(11).equals("Vol1/page12.jpg"));
        ok("cbz: read page bytes", a.read(p.get(4), 1 << 20)[2] == 5);
        ComicBook.Info i = ComicBook.info(a);
        ok("cbz: ComicInfo in the archive", "Sample".equals(i.displayTitle()) && i.dir == 2);
        a.close();
        byte[] cover = ComicBook.coverBytes(f, 1 << 20);
        ok("cover = first page", cover != null && cover[2] == 1);
        String[] ta = ComicBook.titleAuthor(f);
        ok("titleAuthor", "Sample".equals(ta[0]) && "W".equals(ta[1]));
        ok("titleAuthor of a broken file is empty", ComicBook.titleAuthor(new File(dir, "missing.cbz"))[0].isEmpty());
        ok("cover of a broken file is null", ComicBook.coverBytes(new File(dir, "missing.cbz"), 100) == null);

        File r = rar(dir, "t.cbr", 0x30);
        ComicBook.Archive ra = ComicBook.open(r);
        List<String> rp = ComicBook.pages(ra.names());
        ok("cbr store: 3 pages sorted " + rp, rp.equals(Arrays.asList("b/1.png", "b/2.png", "b/10.png")));
        ok("cbr store: read bytes", ra.read("b/10.png", 1000)[2] == 8);
        ra.close();
        try { ComicBook.open(rar(dir, "c.cbr", 0x33)).close(); ok("compressed cbr must be refused", false); }
        catch (ComicBook.Unsupported e) { ok("compressed cbr: clear message", e.getMessage().contains("CBZ")); }
        File r5 = new File(dir, "r5.cbr");
        FileOutputStream fo = new FileOutputStream(r5); fo.write(new byte[] { 'R', 'a', 'r', '!', 0x1a, 0x07, 0x01, 0x00, 0, 0, 0, 0 }); fo.close();
        try { ComicBook.open(r5).close(); ok("rar5 must be refused", false); }
        catch (ComicBook.Unsupported e) { ok("rar5: clear message", e.getMessage().contains("RAR5")); }
        ok("isComic", ComicBook.isComic("A.CBZ") && ComicBook.isComic("cbr") && !ComicBook.isComic("x.cb7") && !ComicBook.isComic("x.zip"));
    }

    // ------------------------------------------------------------------ 宽图

    static void wide() {
        ok("wide spread 2400x1700", ImagePager.isWide(2400, 1700));
        ok("portrait page not wide", !ImagePager.isWide(1200, 1700));
        ok("square-ish not wide", !ImagePager.isWide(1100, 1000));
        ImagePager.Settings s = new ImagePager.Settings();
        List<float[]> p = ImagePager.plan(s, ImagePager.FULL, 2400, 1700, 1264, 1680);
        ok("wide page -> two halves on portrait screen", p.size() == 2 && near(p.get(0)[2], 0.5f, 0.001f) && near(p.get(1)[0], 0.5f, 0.001f));
        s.rtl = true;
        p = ImagePager.plan(s, ImagePager.FULL, 2400, 1700, 1264, 1680);
        ok("rtl: right half first", p.get(0)[0] >= 0.5f - 0.001f);
        s.splitWide = false;
        ok("split off: one view", ImagePager.plan(s, ImagePager.FULL, 2400, 1700, 1264, 1680).size() == 1);
        s.splitWide = true;
        ok("landscape screen: wide page not split", ImagePager.plan(s, ImagePager.FULL, 2400, 1700, 1680, 1264).size() >= 1
            && ImagePager.plan(s, ImagePager.FULL, 2400, 1700, 1680, 1264).get(0)[2] - ImagePager.plan(s, ImagePager.FULL, 2400, 1700, 1680, 1264).get(0)[0] > 0.9f);
    }

    // ------------------------------------------------------------------ 裁白边

    /** 合成页面：白纸（灰度 paper）上 [l,t,r,b] 范围里每隔几行一行“字”。 */
    static int[] page(int w, int h, float l, float t, float r, float b, int paper, long seed, float noise) {
        int[] px = new int[w * h];
        Arrays.fill(px, paper);
        Random rnd = new Random(seed);
        for (int y = (int) (t * h); y < (int) (b * h); y++) {
            if ((y / 3) % 2 == 1) continue;   // 行距
            for (int x = (int) (l * w); x < (int) (r * w); x++) if (rnd.nextInt(3) > 0) px[y * w + x] = 20 + rnd.nextInt(40);
        }
        for (int i = 0; i < (int) (noise * w * h); i++) px[rnd.nextInt(w * h)] = 30;   // 零星噪点
        return px;
    }

    static void crop() {
        int w = 200, h = 260;
        float[] box = ImagePager.contentBox(page(w, h, 0.15f, 0.1f, 0.85f, 0.9f, 250, 1, 0), w, h);
        ok("text block found " + s(box), nearBox(box, new float[] { 0.138f, 0.088f, 0.862f, 0.912f }, 0.02f));
        box = ImagePager.contentBox(page(w, h, 0.2f, 0.15f, 0.8f, 0.85f, 215, 2, 0.0005f), w, h);
        ok("gray scan paper + speckles " + s(box), nearBox(box, new float[] { 0.188f, 0.138f, 0.812f, 0.862f }, 0.03f));
        // 扫描仪的黑边：左边 6%、下边 5% 整条黑
        int[] px = page(w, h, 0.2f, 0.15f, 0.8f, 0.85f, 245, 3, 0);
        for (int y = 0; y < h; y++) for (int x = 0; x < (int) (0.06f * w); x++) px[y * w + x] = 10;
        for (int y = (int) (0.95f * h); y < h; y++) for (int x = 0; x < w; x++) px[y * w + x] = 15;
        box = ImagePager.contentBox(px, w, h);
        ok("scanner black borders ignored " + s(box), nearBox(box, new float[] { 0.188f, 0.138f, 0.812f, 0.862f }, 0.03f));
        int[] blank = new int[w * h]; Arrays.fill(blank, 255);
        ok("blank page = full page", nearBox(ImagePager.contentBox(blank, w, h), ImagePager.FULL, 0f));
        box = ImagePager.contentBox(page(w, h, 0.3f, 0.1f, 0.7f, 0.14f, 250, 4, 0), w, h);
        ok("one-line page kept at least 40% tall " + s(box), box[3] - box[1] >= 0.399f && box[1] <= 0.1f + 0.001f);
        int[] full = page(w, h, 0f, 0f, 1f, 1f, 250, 5, 0);
        ok("full-bleed image: no crop", nearBox(ImagePager.contentBox(full, w, h), ImagePager.FULL, 0.02f));
        ok("bad input = full", nearBox(ImagePager.contentBox(new int[3], 1, 3), ImagePager.FULL, 0f));
        ok("two columns: one box spanning both", nearBox(ImagePager.contentBox(twoCol(w, h), w, h), new float[] { 0.088f, 0.088f, 0.912f, 0.912f }, 0.03f));
    }

    static int[] twoCol(int w, int h) {
        int[] a = page(w, h, 0.1f, 0.1f, 0.47f, 0.9f, 250, 9, 0), b = page(w, h, 0.53f, 0.1f, 0.9f, 0.9f, 250, 10, 0);
        for (int i = 0; i < a.length; i++) a[i] = Math.min(a[i], b[i]);
        return a;
    }

    static void stable() {
        List<float[]> boxes = new ArrayList<float[]>();
        Random r = new Random(11);
        for (int i = 0; i < 20; i++) {
            float j = (r.nextFloat() - 0.5f) * 0.02f;
            boxes.add(new float[] { 0.12f + j, 0.1f + j, 0.88f + j, 0.9f + j });
        }
        boxes.add(new float[] { 0f, 0f, 1f, 1f });          // 满版插图
        boxes.add(new float[] { 0.3f, 0.1f, 0.7f, 0.5f });  // 章末短页
        float[] st = ImagePager.stableBox(boxes);
        ok("stable box ignores outliers " + s(st), st[0] > 0.1f && st[0] < 0.125f && st[2] > 0.875f && st[2] < 0.9f && st[1] > 0.08f && st[3] < 0.92f);
        ok("stable box of 2 = union", nearBox(ImagePager.stableBox(Arrays.asList(new float[] { .1f, .2f, .8f, .9f }, new float[] { .2f, .1f, .9f, .8f })), new float[] { .1f, .1f, .9f, .9f }, 0f));
        ok("stable box of none = full", nearBox(ImagePager.stableBox(new ArrayList<float[]>()), ImagePager.FULL, 0f));
        // 每页自动裁边的防抖：差 1% 以内沿用上一页
        float[] a = { .1f, .1f, .9f, .9f };
        ok("settle keeps previous within tolerance", ImagePager.settle(a, new float[] { .105f, .095f, .9f, .91f }, 0.015f) == a);
        float[] b = { .2f, .1f, .9f, .9f };
        ok("settle takes new box on a real change", ImagePager.settle(a, b, 0.015f) == b);
        // 合成 30 页：同一版心、随机行长，检测结果互相之间最多差 2%
        float maxDiff = 0; float[] first = null;
        for (int i = 0; i < 30; i++) {
            float[] bx = ImagePager.contentBox(page(200, 260, 0.15f, 0.1f, 0.85f, 0.9f, 245 + i % 8, 100 + i, 0.0003f), 200, 260);
            if (first == null) first = bx;
            for (int k = 0; k < 4; k++) maxDiff = Math.max(maxDiff, Math.abs(bx[k] - first[k]));
        }
        ok("crop stable across 30 synthetic pages (max diff " + maxDiff + ")", maxDiff <= 0.02f);
        int[] sp = ImagePager.samplePages(300, 10);
        ok("sample pages skip cover / last " + Arrays.toString(sp), sp.length == 10 && sp[0] >= 1 && sp[9] <= 298);
        ok("sample pages small book", ImagePager.samplePages(3, 10).length == 3 && ImagePager.samplePages(0, 10).length == 0);
    }

    // ------------------------------------------------------------------ 版面

    static void layouts() {
        ImagePager.Settings s = new ImagePager.Settings();
        float pw = 612, ph = 792; int sw = 1264, sh = 1680;
        float[] crop = { 0.1f, 0.08f, 0.9f, 0.92f };
        ok("page: one view = crop", ImagePager.plan(s, crop, pw, ph, sw, sh).size() == 1 && nearBox(ImagePager.plan(s, crop, pw, ph, sw, sh).get(0), crop, 0.0001f));
        s.layout = ImagePager.LAYOUT_HALVES;
        List<float[]> h = ImagePager.plan(s, crop, pw, ph, sw, sh);
        ok("halves: 2 views top then bottom, overlapping", h.size() == 2 && h.get(0)[1] < h.get(1)[1] && h.get(0)[3] > h.get(1)[1] && near(h.get(1)[3], 0.92f, 0.001f));
        s.layout = ImagePager.LAYOUT_COLUMNS;
        List<float[]> c = ImagePager.plan(s, crop, pw, ph, sw, sh);
        // 一栏宽 0.4×612，按屏宽放大后栏高约 2.0 屏：加上重叠每栏 3 屏，共 6 屏：左栏从上到下，再右栏
        ok("columns: " + c.size() + " views", c.size() == 6);
        ok("columns: left column first, top to bottom", c.get(0)[0] < 0.2f && c.get(2)[0] < 0.2f && c.get(0)[1] < c.get(1)[1] && c.get(1)[1] < c.get(2)[1] && c.get(3)[0] > 0.45f);
        ok("columns: covers the column height", near(c.get(0)[1], 0.08f, 0.001f) && near(c.get(2)[3], 0.92f, 0.001f) && c.get(0)[3] > c.get(1)[1]);
        float aspect = (c.get(0)[2] - c.get(0)[0]) * pw / ((c.get(0)[3] - c.get(0)[1]) * ph);
        ok("columns: each view has the screen aspect (" + aspect + ")", near(aspect, sw / (float) sh, 0.02f));
        s.rtl = true;
        ok("columns rtl: right column first", ImagePager.plan(s, crop, pw, ph, sw, sh).get(0)[0] > 0.45f);
        s.rtl = false;
        s.layout = ImagePager.LAYOUT_AUTO;
        List<float[]> land = ImagePager.plan(s, crop, pw, ph, sh, sw);
        ok("auto on landscape = fit width, " + land.size() + " screens down", land.size() >= 2 && near(land.get(0)[0], 0.1f, 0.001f) && near(land.get(0)[2], 0.9f, 0.001f)
            && land.get(1)[1] > land.get(0)[1] && near(land.get(land.size() - 1)[3], 0.92f, 0.001f));
        s.layout = ImagePager.LAYOUT_PAGE; s.zoom = 2f;
        List<float[]> z = ImagePager.plan(s, crop, pw, ph, sw, sh);
        ok("zoom 2x: 2x2 tiles (" + z.size() + ")", z.size() == 4 && z.get(0)[1] == z.get(1)[1] && z.get(0)[0] < z.get(1)[0]);
        s.rtl = true;
        ok("zoom rtl: right tile first in a row", ImagePager.plan(s, crop, pw, ph, sw, sh).get(0)[0] > ImagePager.plan(s, crop, pw, ph, sw, sh).get(1)[0]);
        ok("nearest tile", ImagePager.nearest(z, new float[] { 0.6f, 0.6f, 0.9f, 0.9f }) == 3);
        float[] moved = ImagePager.pan(z.get(0), 5f, 5f, crop);
        ok("pan clamps to bounds " + s(moved), near(moved[2], 0.9f, 0.001f) && near(moved[3], 0.92f, 0.001f));
        float[] steps = ImagePager.steps(100, 40);
        ok("steps overlap and cover " + Arrays.toString(steps), steps[0] == 0 && near(steps[steps.length - 1], 100, 0.01f) && steps[2] < steps[1]);
        int[] fit = ImagePager.fitSize(new float[] { 0, 0, 1, 0.5f }, 612, 792, 1264, 1680);
        ok("fit size keeps aspect " + Arrays.toString(fit), fit[0] == 1264 && near(fit[1], 1264f * 396 / 612, 1.5f));
        ok("sample size", ImagePager.sampleSize(4000, 6000, 1000, 1500) == 4 && ImagePager.sampleSize(1000, 1500, 1264, 1680) == 1);
        ok("sane rejects bad boxes", nearBox(ImagePager.sane(new float[] { .5f, .5f, .52f, .9f }), ImagePager.FULL, 0f) && nearBox(ImagePager.sane(new float[] { Float.NaN, 0, 1, 1 }), ImagePager.FULL, 0f));
        ok("effective layout", ImagePager.effectiveLayout(0, 100, 200) == ImagePager.LAYOUT_PAGE && ImagePager.effectiveLayout(0, 200, 100) == ImagePager.LAYOUT_WIDTH && ImagePager.effectiveLayout(3, 200, 100) == 3);
    }

    // ------------------------------------------------------------------ 对比度 / 缓存

    static void lutCache() {
        int[] id = ImagePager.lut(0, 0);
        boolean same = true; for (int v = 0; v < 256; v++) same &= id[v] == v;
        ok("lut 0/0 is identity", same && ImagePager.identity(0, 0));
        int[] c3 = ImagePager.lut(3, 0);
        ok("contrast: paper whiter, ink blacker", c3[220] == 255 && c3[40] == 0 && c3[128] > 100 && c3[128] < 160);
        int[] d3 = ImagePager.lut(0, 3);
        ok("darken: mid tones darker, ends fixed", d3[128] < 80 && d3[0] == 0 && d3[255] == 255);
        boolean mono = true; for (int v = 1; v < 256; v++) mono &= d3[v] >= d3[v - 1] && c3[v] >= c3[v - 1];
        ok("lut monotonic", mono);
        int[] px = { 0xffff0000, 0xff808080 };
        ImagePager.applyLut(px, 2, id);
        ok("applyLut -> gray", px[0] == 0xff4c4c4c && px[1] == 0xff808080);
        // #475：彩屏（KSC / Colorsoft）CBZ 保留彩色，不把 RGB 压成灰度
        int[] cpx = { 0xffff2010, 0xff10cc40, 0xff2040ff, 0xff808080 };
        ImagePager.applyLut(cpx, 4, id, true);
        ok("applyLut color identity keeps RGB", cpx[0] == 0xffff2010 && cpx[1] == 0xff10cc40 && cpx[2] == 0xff2040ff && cpx[3] == 0xff808080);
        int[] cpx2 = { 0xffe03020, 0xff808080 };
        ImagePager.applyLut(cpx2, 2, ImagePager.lut(1, 0), true);
        int r2 = (cpx2[0] >> 16) & 0xff, g2 = (cpx2[0] >> 8) & 0xff, b2 = cpx2[0] & 0xff;
        ok("applyLut color contrast preserves hue (red stays red, not gray)", r2 > g2 + 120 && r2 > b2 + 120 && g2 > b2);
        ok("applyLut color gray pixel stays neutral", ((cpx2[1] >> 16) & 0xff) == ((cpx2[1] >> 8) & 0xff) && ((cpx2[1] >> 8) & 0xff) == (cpx2[1] & 0xff));
        ok("defaultComicContrast: color=0, mono=1", ImagePager.defaultComicContrast(true) == 0 && ImagePager.defaultComicContrast(false) == 1);
        long screen = 1264L * 1680 * 4;
        ok("cache: 256 MB heap -> 4 screens", ImagePager.cacheSlots(256L << 20, screen, false) == 4);
        ok("cache: 512 MB device (low ram, 128 MB heap) -> 1 (" + ImagePager.cacheSlots(128L << 20, screen, true) + ")", ImagePager.cacheSlots(128L << 20, screen, true) == 1);
        ok("cache: 512 MB device, 192 MB heap -> 2", ImagePager.cacheSlots(192L << 20, screen, true) == 2);
        ok("cache: tiny heap -> 1", ImagePager.cacheSlots(32L << 20, screen, false) == 1);
        ok("thumb budget min 2 MB", ImagePager.thumbBudget(16L << 20, true) == 2L << 20);
        final int[] evicted = { 0 };
        ImagePager.Lru<String, byte[]> lru = new ImagePager.Lru<String, byte[]>(250, 10, new ImagePager.Weigher<byte[]>() {
            public long bytes(byte[] b) { return b.length; }
        }, new ImagePager.Evict<byte[]>() { public void evicted(byte[] b) { evicted[0]++; } });
        lru.put("a", new byte[100], null); lru.put("b", new byte[100], null);
        lru.get("a");                                  // a 最近用过
        lru.put("c", new byte[100], null);             // 挤掉 b
        ok("lru evicts least recently used", lru.has("a") && !lru.has("b") && lru.has("c") && evicted[0] == 1 && lru.bytes() == 200);
        lru.put("d", new byte[100], "a");              // a 正显示：挤 c
        ok("lru keeps the shown entry", lru.has("a") && !lru.has("c") && lru.has("d"));
        lru.limit(1000, 1, "d");
        ok("lru count limit keeps the shown entry", lru.count() == 1 && lru.has("d"));
        lru.put("big", new byte[5000], null);
        ok("lru never empties itself", lru.count() == 1 && lru.has("big"));
        lru.clear();
        ok("lru clear", lru.count() == 0 && lru.bytes() == 0);
        // #444：只够一屏（Scribe 1986×2648，一屏 21 MB）：正显示第 0 页，画好的第 1 页不能被当场挤掉
        long scribe = 1986L * 2648 * 4;
        final List<String> gone = new ArrayList<String>();
        ImagePager.Lru<String, String> one = new ImagePager.Lru<String, String>(scribe + scribe / 2, 1, new ImagePager.Weigher<String>() {
            public long bytes(String b) { return 1986L * 2648 * 4; }
        }, new ImagePager.Evict<String>() { public void evicted(String b) { gone.add(b); } });
        one.put("p0", "bm0", null);
        one.put("p1", "bm1", "p0");
        ok("#444 one slot: freshly rendered page survives while page 0 is shown", one.has("p1") && one.has("p0") && gone.isEmpty());
        one.put("p2", "bm2", "p1");            // 翻到第 1 页以后再画第 2 页：挤掉第 0 页
        ok("#444 one slot: next put evicts the old page, keeps shown + fresh", !one.has("p0") && one.has("p1") && one.has("p2") && gone.equals(Arrays.asList("bm0")));
        one.put("p3", "bm3", null);            // 没有正显示的：只留刚画的
        ok("#444 one slot, nothing shown: only the fresh one stays", one.count() == 1 && one.has("p3"));
        // #444：VeraDroid 所有机型 ro.config.low_ram=true，低内存要按总内存算
        ok("#444 lowRam: 4 GB Scribe with low_ram flag is not low", !ImagePager.lowRam(true, 3858412L * 1024));
        ok("#444 lowRam: 512 MB is low", ImagePager.lowRam(true, 512L << 20) && ImagePager.lowRam(false, 512L << 20));
        ok("#444 lowRam: unknown total -> flag", ImagePager.lowRam(true, 0) && !ImagePager.lowRam(false, -1));
        ok("#444 Scribe 256 MB heap: 2 slots (was 1 with the low-ram budget)", ImagePager.cacheSlots(256L << 20, scribe, false) == 2 && ImagePager.cacheSlots(256L << 20, scribe, true) == 1);
        ok("grid 3x3 portrait, 4x2 landscape, bigger on large screens",
            Arrays.equals(ImagePager.gridDims(758, 1024), new int[] { 3, 3 }) && Arrays.equals(ImagePager.gridDims(1024, 758), new int[] { 4, 2 }) && Arrays.equals(ImagePager.gridDims(1264, 1680), new int[] { 4, 4 }));
        ok("grid screen of page", ImagePager.gridScreen(20, 9) == 2 && ImagePager.gridScreen(0, 9) == 0);
    }

    static void settings() {
        ImagePager.Settings s = new ImagePager.Settings();
        s.layout = 3; s.crop = 3; s.zoom = 2.5f; s.rtl = true; s.splitWide = false; s.contrast = 2; s.darken = 1; s.manual = new float[] { .1f, .2f, .8f, .9f };
        ImagePager.Settings t = ImagePager.Settings.decode(s.encode(), null);
        ok("settings round trip", t.encode().equals(s.encode()));
        ok("settings junk -> defaults", ImagePager.Settings.decode("garbage", null).encode().equals(new ImagePager.Settings().encode()));
        ImagePager.Settings u = ImagePager.Settings.decode("v1;9;9;99;1;0;9;9;x", null);
        ok("settings clamped", u.layout == 4 && u.crop == 3 && u.zoom == 6f && u.contrast == 3);
    }

    // ------------------------------------------------------------------ 性能（JVM 上能量的部分）

    static void perf(File dir) throws Exception {
        // 100 页 CBZ（每页 300 KB 的“图”）：打开 + 列表 + 自然排序 + ComicInfo
        File f = new File(dir, "perf100.cbz");
        ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f));
        z.setLevel(0);
        Random r = new Random(1);
        byte[] img = new byte[300 * 1024]; r.nextBytes(img);
        for (int i = 100; i >= 1; i--) { z.putNextEntry(new ZipEntry("chapter " + (i / 20) + "/p" + i + ".jpg")); z.write(img); z.closeEntry(); }
        z.putNextEntry(new ZipEntry("ComicInfo.xml")); z.write("<ComicInfo><Title>P</Title></ComicInfo>".getBytes()); z.closeEntry();
        z.close();
        for (int warm = 0; warm < 3; warm++) { ComicBook.Archive a = ComicBook.open(f); ComicBook.pages(a.names()); ComicBook.info(a); a.close(); }
        long t0 = System.nanoTime();
        int rounds = 20;
        for (int k = 0; k < rounds; k++) {
            ComicBook.Archive a = ComicBook.open(f);
            List<String> p = ComicBook.pages(a.names());
            ComicBook.info(a);
            a.read(p.get(0), 1 << 22);
            a.close();
        }
        System.out.printf("PERF open 100-page CBZ (%d MB, list+sort+ComicInfo+first page): %.2f ms%n", f.length() >> 20, (System.nanoTime() - t0) / 1e6 / rounds);
        // 单屏处理（不含解码 / pdfium）：低分辨率内容框 + 版面 + 整屏查表
        int[] small = page(240, 310, 0.15f, 0.1f, 0.85f, 0.9f, 248, 3, 0.0003f);
        int[] screen = new int[1264 * 1680];
        for (int i = 0; i < screen.length; i++) screen[i] = 0xff000000 | (i * 2654435761L % 256 == 0 ? 0 : 0xf0f0f0);
        int[] lut = ImagePager.lut(2, 2);
        for (int w = 0; w < 5; w++) { ImagePager.contentBox(small, 240, 310); ImagePager.applyLut(screen.clone(), screen.length, lut); }
        t0 = System.nanoTime();
        for (int k = 0; k < 50; k++) ImagePager.contentBox(small, 240, 310);
        System.out.printf("PERF contentBox 240x310: %.2f ms%n", (System.nanoTime() - t0) / 1e6 / 50);
        t0 = System.nanoTime();
        for (int k = 0; k < 10; k++) ImagePager.applyLut(screen, screen.length, lut);
        System.out.printf("PERF contrast LUT 1264x1680: %.2f ms%n", (System.nanoTime() - t0) / 1e6 / 10);
        ImagePager.Settings s = new ImagePager.Settings(); s.layout = ImagePager.LAYOUT_COLUMNS; s.zoom = 2f;
        t0 = System.nanoTime();
        for (int k = 0; k < 10000; k++) ImagePager.plan(s, new float[] { .1f, .1f, .9f, .9f }, 612, 792, 1264, 1680);
        System.out.printf("PERF plan (columns, zoom 2): %.4f ms%n", (System.nanoTime() - t0) / 1e6 / 10000);
        // 用 JDK 的 ImageIO 模拟“解一张漫画页 + 缩到屏幕”（真机用 BitmapFactory，只作量级参考）
        java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(1800, 2600, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = bi.createGraphics();
        g.setColor(java.awt.Color.WHITE); g.fillRect(0, 0, 1800, 2600); g.setColor(java.awt.Color.BLACK);
        for (int i = 0; i < 400; i++) g.drawLine(r.nextInt(1800), r.nextInt(2600), r.nextInt(1800), r.nextInt(2600));
        g.dispose();
        ByteArrayOutputStream jo = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(bi, "jpg", jo);
        byte[] jpg = jo.toByteArray();
        for (int w = 0; w < 3; w++) javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(jpg));
        t0 = System.nanoTime();
        for (int k = 0; k < 5; k++) {
            java.awt.image.BufferedImage d = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(jpg));
            java.awt.image.BufferedImage out = new java.awt.image.BufferedImage(1162, 1680, java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D og = out.createGraphics();
            og.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            og.drawImage(d, 0, 0, 1162, 1680, null); og.dispose();
        }
        System.out.printf("PERF decode %d KB JPEG 1800x2600 + scale to 1162x1680 (ImageIO, Mac): %.1f ms%n", jpg.length >> 10, (System.nanoTime() - t0) / 1e6 / 5);
    }
}
