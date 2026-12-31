package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * R39 丛书分卷归组：Series（书名规则、归组、卷内排序、下一卷）+ BookMeta / ComicBook 读系列元数据。
 * java -cp … com.veradroid.home.SeriesTest <临时目录>
 */
public class SeriesTest {
    static int fail = 0;
    static void ok(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fail++; }
    static void eq(String want, String got, String m) { ok(want.equals(got), m + (want.equals(got) ? "" : "  want=[" + want + "] got=[" + got + "]")); }

    /** 正例：书名 → 系列名#卷号。 */
    static final String[][] POS = {
        { "三体 1", "三体#1" },
        { "三体2：黑暗森林", "三体#2" },
        { "三体3 死神永生", "三体#3" },
        { "三体 Ⅱ", "三体#2" },
        { "三体 II", "三体#2" },
        { "鬼吹灯2", "鬼吹灯#2" },
        { "冰与火之歌 第一卷：权力的游戏", "冰与火之歌#1" },
        { "冰与火之歌第二卷 列王的纷争", "冰与火之歌#2" },
        { "斗罗大陆 第十二部", "斗罗大陆#12" },
        { "明朝那些事儿 第3部", "明朝那些事儿#3" },
        { "明朝那些事儿（叁）", "明朝那些事儿#3" },
        { "明朝那些事儿(一)", "明朝那些事儿#1" },
        { "射雕英雄传 第１册", "射雕英雄传#1" },
        { "射雕英雄传 第２册", "射雕英雄传#2" },
        { "全职高手 卷二", "全职高手#2" },
        { "史记 卷之十", "史记#10" },
        { "平凡的世界（上）", "平凡的世界#1" },
        { "平凡的世界（中）", "平凡的世界#2" },
        { "平凡的世界(下)", "平凡的世界#3" },
        { "围城 上册", "围城#1" },
        { "围城（下册）", "围城#3" },
        { "The Lord of the Rings Vol. 3", "The Lord of the Rings#3" },
        { "Dune, Book 2", "Dune#2" },
        { "Berserk v01", "Berserk#1" },
        { "Saga #12", "Saga#12" },
        { "Les Misérables Tome 4", "Les Misérables#4" },
        { "Foundation Part II", "Foundation#2" },
        { "Harry Potter Volume Seven", "Harry Potter#7" },
        { "進撃の巨人 3", "進撃の巨人#3" },
        { "《三体》第一部", "三体#1" },
        { "庆余年 第五卷（精校版）", "庆余年#5" },
        { "三体 ２", "三体#2" },
        { "雪中悍刀行 第二十集", "雪中悍刀行#20" },
        { "大明王朝 第1季", "大明王朝#1" },
    };

    /** 反例：不该认成系列。 */
    static final String[] NEG = {
        "1984", "三体", "三体全集", "第一次世界大战", "第二性", "第三帝国的兴亡", "第七天", "百年孤独", "二十四史", "十万个为什么",
        "Apollo 13", "Catch-22", "Fahrenheit 451", "Windows 10 使用手册", "Python 3 编程", "零基础学Python3", "我的2019", "北京 2008",
        "卷积神经网络", "上下五千年", "下一站", "三体 (1)", "三体(2)", "下载 (3)", "新建文本文档 (2)", "2001：太空漫游", "World War II",
        "斗罗大陆2绝世唐门", "活着（精校版）", "人类简史：从动物到上帝", "MP3", "Web3 入门", "1Q84", "第2版", "某书 第三版", "从零开始 第一部分",
        "孙子兵法 36计", "三十六计", "四世同堂", "书 1", "123", "Ocean's 11",
    };

    static Series.In in(String path, String title, String author) {
        Series.In x = new Series.In();
        x.path = path; x.title = title; x.author = author == null ? "" : author; x.ref = path;
        return x;
    }

    static String show(List<Object> g) {
        StringBuilder b = new StringBuilder();
        for (Object o : g) {
            if (b.length() > 0) b.append(" | ");
            if (o instanceof Series.Group) {
                Series.Group gr = (Series.Group) o;
                b.append('[').append(gr.name).append(':');
                for (int i = 0; i < gr.vols.size(); i++) { if (i > 0) b.append(','); b.append(gr.vols.get(i).path); }
                b.append(']');
            } else b.append(((Series.In) o).path);
        }
        return b.toString();
    }

    static File dir;

    static byte[] zip(String[][] entries) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        ZipOutputStream z = new ZipOutputStream(bo);
        for (String[] e : entries) { z.putNextEntry(new ZipEntry(e[0])); z.write(e[1].getBytes("UTF-8")); z.closeEntry(); }
        z.close();
        return bo.toByteArray();
    }

    static File put(String name, byte[] b) throws Exception {
        File f = new File(dir, name); FileOutputStream o = new FileOutputStream(f); o.write(b); o.close(); return f;
    }

    static File epub(String name, String meta) throws Exception {
        String opf = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\">"
            + "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:opf=\"http://www.idpf.org/2007/opf\">" + meta + "</metadata><manifest/><spine/></package>";
        return put(name, zip(new String[][] {
            { "mimetype", "application/epub+zip" },
            { "META-INF/container.xml", "<?xml version=\"1.0\"?><container><rootfiles><rootfile full-path=\"OEBPS/content.opf\"/></rootfiles></container>" },
            { "OEBPS/content.opf", opf } }));
    }

    public static void main(String[] args) throws Exception {
        dir = new File(args.length > 0 ? args[0] : System.getProperty("java.io.tmpdir"));
        dir.mkdirs();
        // ---------------------------------------------------------- 数字
        ok(Series.cn("一") == 1 && Series.cn("十") == 10 && Series.cn("十二") == 12 && Series.cn("二十") == 20 && Series.cn("二十三") == 23
            && Series.cn("一百零五") == 105 && Series.cn("叁") == 3 && Series.cn("两") == 2 && Series.cn("x") == -1, "中文数字");
        ok(Series.roman("IV") == 4 && Series.roman("XII") == 12 && Series.roman("Ⅻ") == 12 && Series.roman("IIII") == -1 && Series.roman("ABC") == -1, "罗马数字");
        ok(Series.num("２") == 2 && Series.num("2.0") == 2 && Series.num("1.5") == 1.5 && Double.isNaN(Series.num("abc")), "卷号文字");
        eq("三体", Series.half("三体"), "half 不动汉字");
        eq("12 ab", Series.half("１２　ａｂ"), "全角转半角");

        // ---------------------------------------------------------- 书名规则
        int pos = 0, neg = 0;
        for (String[] p : POS) {
            Series.Hit h = Series.fromTitle(p[0]);
            eq(p[1], h == null ? "null" : h.toString(), "正例 " + p[0]);
            pos++;
        }
        for (String n : NEG) {
            Series.Hit h = Series.fromTitle(n);
            ok(h == null, "反例 " + n + (h == null ? "" : "  got=" + h));
            neg++;
        }
        ok(pos >= 20 && neg >= 20, "正例 " + pos + " 条、反例 " + neg + " 条（都要 ≥ 20）");

        // ---------------------------------------------------------- 归组
        List<Series.In> l = new ArrayList<Series.In>();
        l.add(in("a", "三体3：死神永生", "刘慈欣"));
        l.add(in("x", "活着", "余华"));
        l.add(in("b", "三体", "刘慈欣"));
        l.add(in("c", "三体2：黑暗森林", "刘慈欣"));
        eq("[三体:b,c,a] | x", show(Series.group(l)), "不带卷号的同名书算第 1 卷、按卷号排、摞放在第一本出现的位置");

        l.clear();
        l.add(in("a", "Python 3 编程", "甲")); l.add(in("b", "Python 2 编程", "乙"));
        eq("a | b", show(Series.group(l)), "认不出的不归组");

        l.clear();
        l.add(in("a", "我的世界 1", "甲")); l.add(in("b", "我的世界 2", "乙"));
        eq("a | b", show(Series.group(l)), "书名规则认出但作者不同：不归组");

        l.clear();
        l.add(in("a", "我的世界 1", "甲")); l.add(in("b", "我的世界 2", ""));
        eq("[我的世界:a,b]", show(Series.group(l)), "一边没作者：归组");

        l.clear();
        l.add(in("a", "三体 1", ""));
        eq("a", show(Series.group(l)), "只有一本不成摞");

        l.clear();
        Series.In m1 = in("m1", "地球往事", "刘慈欣"); m1.metaSeries = "三体"; m1.metaIndex = 1;
        Series.In m2 = in("m2", "黑暗森林", "刘慈欣"); m2.metaSeries = "三体"; m2.metaIndex = 2;
        Series.In m3 = in("m3", "三体3", "刘慈欣");
        l.add(m3); l.add(m2); l.add(m1);
        eq("[三体:m1,m2,m3]", show(Series.group(l)), "元数据系列 + 书名规则同名的并在一起");

        l.clear();
        Series.In r1 = in("r1", "三体 1", ""), r2 = in("r2", "三体 2", ""), r3 = in("r3", "三体 3", "");
        r2.removed = true;
        l.add(r1); l.add(r2); l.add(r3);
        eq("[三体:r1,r3] | r2", show(Series.group(l)), "移出系列");

        l.clear();
        Series.In s1 = in("s1", "乱七八糟的名字", ""), s2 = in("s2", "另一个名字", "");
        s1.manual = "我的丛书"; s1.manualIndex = 2; s2.manual = "我的丛书"; s2.manualIndex = 1;
        l.add(s1); l.add(s2);
        eq("[我的丛书:s2,s1]", show(Series.group(l)), "手动设系列");

        l.clear();
        for (int i : new int[] { 10, 2, 1, 11 }) l.add(in("v" + i, "全职高手 第" + i + "卷", ""));
        eq("[全职高手:v1,v2,v10,v11]", show(Series.group(l)), "卷号按数值排（2 < 10）");

        l.clear();
        Series.In e1 = in("e1.epub", "三体 2", ""), e2 = in("e2.mobi", "三体 2", ""), e3 = in("e3", "三体 3", ""), e0 = in("e0", "三体 1", "");
        l.add(e3); l.add(e2); l.add(e1); l.add(e0);
        Series.Group g = (Series.Group) Series.group(l).get(0);
        eq("e3", Series.next(g.vols, "e1.epub").path, "下一卷跳过同一卷的另一个格式");
        eq("e1.epub", Series.next(g.vols, "e0").path, "第 1 卷的下一卷");
        ok(Series.next(g.vols, "e3") == null, "最后一卷没有下一卷");
        ok(Series.natural("卷2", "卷10") < 0 && Series.natural("a", "b") < 0, "自然排序");

        // ---------------------------------------------------------- 元数据
        File f1 = epub("cal.epub", "<dc:title>黑暗森林</dc:title><dc:creator>刘慈欣</dc:creator>"
            + "<meta name=\"calibre:series\" content=\"三体\"/><meta content=\"2.0\" name=\"calibre:series_index\"/>");
        BookMeta.Meta mm = BookMeta.read(f1);
        eq("三体#2", mm.series + "#" + Series.fmt(Series.num(mm.seriesIndex)), "EPUB calibre:series / series_index（属性顺序不同）");
        File f2 = epub("e3.epub", "<dc:title>The Two Towers</dc:title><meta property=\"belongs-to-collection\" id=\"c01\">The Lord of the Rings</meta>"
            + "<meta refines=\"#c01\" property=\"collection-type\">series</meta><meta refines=\"#c01\" property=\"group-position\">2</meta>");
        mm = BookMeta.read(f2);
        eq("The Lord of the Rings#2", mm.series + "#" + mm.seriesIndex, "EPUB3 belongs-to-collection + group-position");
        File f3 = epub("plain.epub", "<dc:title>活着</dc:title>");
        eq("", BookMeta.read(f3).series, "没有系列的 EPUB");
        File f4 = put("s.fb2", ("<?xml version=\"1.0\" encoding=\"utf-8\"?><FictionBook><description><title-info><book-title>Книга</book-title>"
            + "<sequence name=\"Дозоры\" number=\"3\"/></title-info></description></FictionBook>").getBytes("UTF-8"));
        mm = BookMeta.read(f4);
        eq("Дозоры#3", mm.series + "#" + mm.seriesIndex, "FB2 sequence");
        File f5 = put("c.cbz", zip(new String[][] { { "ComicInfo.xml", "<ComicInfo><Series>海贼王</Series><Number>12</Number></ComicInfo>" }, { "001.jpg", "x" } }));
        String[] cs = ComicBook.series(f5);
        eq("海贼王#12", cs[0] + "#" + cs[1], "CBZ ComicInfo Series / Number");
        File f6 = put("c2.cbz", zip(new String[][] { { "a/ComicInfo.xml", "<ComicInfo><Series>X</Series><Volume>4</Volume></ComicInfo>" } }));
        cs = ComicBook.series(f6);
        eq("X#4", cs[0] + "#" + cs[1], "CBZ 没有 Number 时用 Volume");

        // ---------------------------------------------------------- 大书库耗时
        List<Series.In> big = new ArrayList<Series.In>();
        String[] names = { "三体", "全职高手", "冰与火之歌", "明朝那些事儿", "鬼吹灯", "盗墓笔记", "诛仙", "斗破苍穹" };
        for (int i = 0; i < 2000; i++) {
            String t;
            if (i % 4 == 0) t = names[i % names.length] + " 第" + (i / 8 + 1) + "卷";
            else if (i % 4 == 1) t = "单本书 " + i + " 的书名（精校版）";
            else if (i % 4 == 2) t = "Some English Book " + i;
            else t = "随便一本书" + Integer.toHexString(i * 7919);
            big.add(in("/b/" + i + ".epub", t, i % 3 == 0 ? "作者" + (i % 5) : ""));
        }
        for (int n : new int[] { 1000, 2000 }) {
            List<Series.In> sub = big.subList(0, n);
            Series.group(new ArrayList<Series.In>(sub));   // 预热
            for (Series.In x : sub) x.titleHitKnown = false;
            long t0 = System.nanoTime();
            List<Object> r = Series.group(new ArrayList<Series.In>(sub));
            long cold = (System.nanoTime() - t0) / 1000;
            t0 = System.nanoTime();
            Series.group(new ArrayList<Series.In>(sub));
            long warm = (System.nanoTime() - t0) / 1000;
            System.out.println("time " + n + " 本：第一次（含书名规则）" + cold / 1000.0 + " ms，书名结果缓存后 " + warm / 1000.0 + " ms，分组后 " + r.size() + " 项");
            ok(cold < 500_000 && warm < 100_000, n + " 本归组耗时（JVM）：冷 " + cold / 1000 + " ms / 热 " + warm / 1000 + " ms");
        }

        System.out.println(fail == 0 ? "SeriesTest: all passed" : "SeriesTest: " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
}
