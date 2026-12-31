package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/** TxtSplit（#399 传书时切开大 TXT）：造 GBK / UTF-8 / UTF-16 的大 TXT，看切出来的每本。tests/txt-split-test.sh 跑。 */
public class TxtSplitTest {
    static int fail = 0;
    static void check(boolean ok, String what) { if (!ok) { System.out.println("FAIL " + what); fail++; } }

    static final String PARA = "　　他抬头看了看天，云层压得很低，远处的山影在雾里若隐若现。这一路走来，已经不知过了多少个日夜。\n";

    /** 造一本书：chapters 章，每章 paras 段；vol > 0 时每 vol 章前加一个“第X卷”；返回文本。 */
    static String book(int chapters, int paras, int vol, boolean heads) {
        StringBuilder b = new StringBuilder("书名：测试\n作者：某人\n\n");
        for (int c = 1; c <= chapters; c++) {
            if (vol > 0 && (c - 1) % vol == 0) b.append("第").append((c - 1) / vol + 1).append("卷 风起\n\n");
            if (heads) b.append("第").append(c).append("章 第").append(c).append("个故事\n");
            else b.append("　　（").append(c).append("）\n");
            for (int p = 0; p < paras; p++) b.append(PARA);
            b.append('\n');
        }
        return b.toString();
    }

    static File write(File dir, String name, byte[] data) throws Exception {
        File f = new File(dir, name);
        OutputStream o = new FileOutputStream(f);
        o.write(data);
        o.close();
        return f;
    }

    static final TxtSplit.Namer NAMER = new TxtSplit.Namer() {
        @Override public File name(File dir, String n) { return new File(dir, n); }
    };

    /** 通用检查：个数、文件名、每本大小、拼回去和原文一样（去掉补的 BOM）、每本都能整本解码。 */
    static List<File> run(String tag, File dir, File src, byte[] orig, int bom, String cs, boolean wantChapter) throws Exception {
        TxtSplit.Result r = TxtSplit.split(src, dir, TxtSplit.PIECE, NAMER);
        check(r != null, tag + ": not split");
        if (r == null) return null;
        int n = r.files.size();
        check(n >= 2, tag + ": only " + n + " piece");
        check(n == (int) Math.ceil(orig.length / (double) TxtSplit.PIECE) || n == (int) Math.ceil(orig.length / (double) TxtSplit.PIECE) + 1,
            tag + ": piece count " + n + " for " + orig.length + " bytes");
        check(r.byChapter == wantChapter, tag + ": byChapter=" + r.byChapter);
        String base = src.getName().replaceAll("\\.txt$", "");
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (int i = 0; i < n; i++) {
            File f = r.files.get(i);
            check(f.getName().equals(base + "（" + (i + 1) + "／" + n + "）.txt"), tag + ": name " + f.getName());
            check(f.length() <= TxtSplit.PIECE, tag + ": " + f.getName() + " is " + f.length() + " bytes");
            byte[] b = Files.readAllBytes(f.toPath());
            if (i > 0 && bom > 0) {
                check(Arrays.equals(Arrays.copyOf(b, bom), Arrays.copyOf(orig, bom)), tag + ": piece " + (i + 1) + " lacks BOM");
                all.write(b, bom, b.length - bom);
            } else all.write(b);
            String txt = Epub.decodeText(b, b.length);
            check(txt.indexOf('�') < 0, tag + ": piece " + (i + 1) + " decodes with U+FFFD");
            String strict = new String(b, bom, b.length - bom, Charset.forName(cs));
            check(txt.equals(strict), tag + ": piece " + (i + 1) + " reader decodes it in another charset");
            String first = firstLine(txt);
            if (i > 0 && wantChapter) check(Epub.patLevel(first) != 0, tag + ": piece " + (i + 1) + " starts with \"" + first + "\"");
            if (!wantChapter) check(txt.endsWith("\n") || i == n - 1, tag + ": piece " + (i + 1) + " not cut at a line end");
            if (i < n - 1) {
                String last = lastLine(txt);
                check(Epub.patLevel(last) != Epub.PAT_VOLUME, tag + ": piece " + (i + 1) + " ends with volume heading " + last);
            }
        }
        check(Arrays.equals(all.toByteArray(), orig), tag + ": pieces joined != original");
        return r.files;
    }

    static String firstLine(String t) {
        for (String l : t.split("\n")) { String c = Epub.clean(l); if (c.length() > 0) return c; }
        return "";
    }
    static String lastLine(String t) {
        String[] ls = t.split("\n");
        for (int i = ls.length - 1; i >= 0; i--) { String c = Epub.clean(ls[i]); if (c.length() > 0) return c; }
        return "";
    }

    static File fresh(File root, String name) { File d = new File(root, name); d.mkdirs(); return d; }

    public static void main(String[] a) throws Exception {
        File root = Files.createTempDirectory("txtsplit").toFile();
        // 1. UTF-8，章节（约 13 MB）
        String s1 = book(1000, 90, 0, true);
        byte[] u8 = s1.getBytes("UTF-8");
        File d1 = fresh(root, "u8");
        run("utf8", d1, write(d1, "长篇网文.txt", u8), u8, 0, "UTF-8", true);
        // 2. GBK，分卷 + 章节（约 11 MB），卷名不能和它的第一章分开
        String s2 = book(1100, 90, 2, true);
        byte[] gbk = s2.getBytes("GBK");
        File d2 = fresh(root, "gbk");
        run("gbk", d2, write(d2, "仙侠合集.txt", gbk), gbk, 0, "GBK", true);
        // 3. UTF-8 带 BOM、CRLF、没有章节标题：按大小在换行处切
        String s3 = book(500, 120, 0, false).replace("\n", "\r\n");
        byte[] bomU8 = ("﻿" + s3).getBytes("UTF-8");
        File d3 = fresh(root, "nohead");
        run("utf8-bom-nohead", d3, write(d3, "无章节.txt", bomU8), bomU8, 3, "UTF-8", false);
        // 4. UTF-16LE 带 BOM，章节
        String s4 = book(700, 90, 0, true);
        byte[] u16 = ("﻿" + s4).getBytes("UTF-16LE");
        File d4 = fresh(root, "u16");
        run("utf16le", d4, write(d4, "记事本Unicode.txt", u16), u16, 2, "UTF-16LE", true);
        // 5. 一章就超过 5 MB（GBK）：那一章在换行处切开，其余照章节
        StringBuilder b5 = new StringBuilder(book(30, 90, 0, true));
        b5.append("第31章 超长的一章\n");
        while (b5.length() < 4_500_000) b5.append(PARA);
        b5.append(book(30, 90, 0, true).replace("第", "第1"));
        byte[] big = b5.toString().getBytes("GBK");
        File d5 = fresh(root, "huge");
        TxtSplit.Result r5 = TxtSplit.split(write(d5, "大章.txt", big), d5, TxtSplit.PIECE, NAMER);
        check(r5 != null && r5.files.size() >= 2, "huge-chapter: not split");
        if (r5 != null) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            for (File f : r5.files) { check(f.length() <= TxtSplit.PIECE, "huge-chapter: " + f.getName() + " too big"); byte[] b = Files.readAllBytes(f.toPath()); all.write(b); check(b[b.length - 1] == '\n', "huge-chapter: " + f.getName() + " not cut at a line end"); }
            check(Arrays.equals(all.toByteArray(), big), "huge-chapter: joined != original");
        }
        // 6. 不到 5 MB：不切
        File d6 = fresh(root, "small");
        byte[] small = book(50, 20, 0, true).getBytes("UTF-8");
        check(TxtSplit.split(write(d6, "短篇.txt", small), d6, TxtSplit.PIECE, NAMER) == null, "small: should not split");
        check(new File(d6, "短篇.txt").exists() && d6.list().length == 1, "small: left extra files");
        // 7. 切完目录里没有留下临时文件
        for (File d : new File[] { d1, d2, d3, d4, d5 }) for (String n : d.list()) check(!n.startsWith(".vdsplit"), d.getName() + ": temp file left " + n);
        System.out.println("utf8 " + u8.length + "B gbk " + gbk.length + "B utf16 " + u16.length + "B -> "
            + new File(root, "u8").list().length + "/" + new File(root, "gbk").list().length + "/" + new File(root, "u16").list().length + " files (incl. original)");
        if (fail == 0) System.out.println("TxtSplitTest: ok");
        System.exit(fail == 0 ? 0 : 1);
    }
}
