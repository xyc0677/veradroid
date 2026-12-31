package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

/** #401 自带阅读器查词：用造出来的小 StarDict 词典查 .dict / dictzip(.dict.dz) / 普通 gzip / .idx.gz / 64 位偏移 / .syn / 大小写 / 词形 / 多层子文件夹 / 压缩包提示。 */
public class DictTest {
    static int fails = 0;
    static void check(boolean ok, String what) { if (!ok) { fails++; System.out.println("FAIL " + what); } }

    static final String[][] WORDS = {
        { "Apple", "苹果公司" }, { "apple", "苹果" }, { "run", "跑；奔跑" }, { "happy", "快乐的" },
        { "stop", "停止" }, { "中国", "国名" }, { "中国人", "中国的人" }, { "well-known", "众所周知的" },
    };

    /** 写一套词典，返回 .dict 明文。mode: plain / dictzip / gzip；idxgz：索引压成 .idx.gz；bits64：64 位偏移 */
    static void make(File dir, String base, String mode, boolean idxgz, boolean bits64, boolean upperExt, int chunk) throws Exception {
        dir.mkdirs();
        // StarDict 要求按 g_ascii_strcasecmp 排序，这里查词是顺读，顺序不影响
        ByteArrayOutputStream dict = new ByteArrayOutputStream(), idx = new ByteArrayOutputStream(), syn = new ByteArrayOutputStream();
        String pad = "";
        for (int i = 0; i < 400; i++) pad += "填充文字";   // 让词条跨过几个 dictzip 块
        for (int i = 0; i < WORDS.length; i++) {
            byte[] def = ("<b>" + WORDS[i][1] + "</b><br>" + (i == 2 ? pad : "")).getBytes("UTF-8");
            long off = dict.size();
            dict.write(def);
            idx.write(WORDS[i][0].getBytes("UTF-8")); idx.write(0);
            if (bits64) { idx.write(be((int) (off >>> 32))); }
            idx.write(be((int) off)); idx.write(be(def.length));
        }
        // .syn：ran / running → run（第 2 个），happier → happy（第 3 个）
        for (Object[] s : new Object[][] { { "ran", 2 }, { "Running", 2 }, { "happier", 3 } }) {
            syn.write(((String) s[0]).getBytes("UTF-8")); syn.write(0); syn.write(be((Integer) s[1]));
        }
        String ifo = "StarDict's dict ifo file\nversion=3.0.0\r\nbookname=测试词典-" + base + "\r\nwordcount=" + WORDS.length
            + "\nsynwordcount=3\nidxfilesize=" + idx.size() + "\nsametypesequence=h\n" + (bits64 ? "idxoffsetbits=64\n" : "");
        write(new File(dir, base + (upperExt ? ".IFO" : ".ifo")), ifo.getBytes("UTF-8"));
        write(new File(dir, base + ".syn"), syn.toByteArray());
        if (idxgz) write(new File(dir, base + ".idx.gz"), gzip(idx.toByteArray()));
        else write(new File(dir, base + (upperExt ? ".IDX" : ".idx")), idx.toByteArray());
        byte[] d = dict.toByteArray();
        if (mode.equals("plain")) write(new File(dir, base + ".dict"), d);
        else if (mode.equals("gzip")) write(new File(dir, base + ".dict.dz"), gzip(d));
        else write(new File(dir, base + (upperExt ? ".DICT.DZ" : ".dict.dz")), dictzip(d, chunk));
    }

    static byte[] be(int v) { return new byte[] { (byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v }; }
    static void write(File f, byte[] b) throws Exception { FileOutputStream o = new FileOutputStream(f); o.write(b); o.close(); }
    static byte[] gzip(byte[] b) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); GZIPOutputStream g = new GZIPOutputStream(o); g.write(b); g.close(); return o.toByteArray();
    }

    /** 和 dictzip 一样：每块单独压缩（全刷新），gzip 头 FEXTRA 里写 RA 分块表，带 FNAME。 */
    static byte[] dictzip(byte[] d, int chlen) throws Exception {
        List<byte[]> chunks = new ArrayList<byte[]>();
        for (int p = 0; p < d.length; p += chlen) {
            Deflater df = new Deflater(9, true);
            df.setInput(Arrays.copyOfRange(d, p, Math.min(d.length, p + chlen)));
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            boolean last = p + chlen >= d.length;
            if (last) { df.finish(); while (!df.finished()) { int n = df.deflate(buf); o.write(buf, 0, n); } }
            else { int n; do { n = df.deflate(buf, 0, buf.length, Deflater.FULL_FLUSH); o.write(buf, 0, n); } while (n == buf.length); }
            df.end();
            chunks.add(o.toByteArray());
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[] { 0x1f, (byte) 0x8b, 8, 4 | 8, 0, 0, 0, 0, 2, 3 });
        int len = 6 + 2 * chunks.size();
        int xlen = 4 + len;
        out.write(xlen & 255); out.write(xlen >> 8);
        out.write('R'); out.write('A'); out.write(len & 255); out.write(len >> 8);
        out.write(1); out.write(0); out.write(chlen & 255); out.write(chlen >> 8); out.write(chunks.size() & 255); out.write(chunks.size() >> 8);
        for (byte[] c : chunks) { out.write(c.length & 255); out.write(c.length >> 8); }
        out.write("x.dict".getBytes("UTF-8")); out.write(0);
        for (byte[] c : chunks) out.write(c);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32(); crc.update(d);
        long v = crc.getValue();
        for (int i = 0; i < 4; i++) out.write((int) (v >>> (8 * i)) & 255);
        for (int i = 0; i < 4; i++) out.write((d.length >>> (8 * i)) & 255);
        return out.toByteArray();
    }

    static String first(List<Dict.Book> bs, String text, int at) {
        List<Dict.Hit> h = Dict.lookup(bs, text, at);
        return h.isEmpty() ? null : h.get(0).word + "=" + h.get(0).text;
    }

    /** #648 词典顺序：点哪本哪本到最前；没记过的排后面；记下的词典删了不影响 */
    static void order(File root) throws Exception {
        List<File> roots = new ArrayList<File>();
        for (String n : new String[] { "a", "b", "c" }) { File d = new File(root, "ord/" + n); make(d, n, "plain", false, false, false, 200); roots.add(d); }
        List<Dict.Book> bs = Dict.books(roots);
        File f = new File(root, "ord/new/dict-order.txt");
        check(Dict.readOrder(f).isEmpty(), "order: no file yet");
        bs = Dict.moveFirst(bs, 2, f);
        check(names(Dict.sorted(Dict.books(roots), Dict.readOrder(f))).equals("cab"), "order: c first " + names(bs));
        bs = Dict.moveFirst(bs, 2, f);
        check(names(Dict.sorted(Dict.books(roots), Dict.readOrder(f))).equals("bca"), "order: then b first " + names(bs));
        List<File> two = new ArrayList<File>(roots); two.remove(1);
        File nd = new File(root, "ord/z"); make(nd, "z", "plain", false, false, false, 200); two.add(nd);
        check(names(Dict.sorted(Dict.books(two), Dict.readOrder(f))).equals("caz"), "order: b removed, z new");
        check(Dict.lookup(Dict.sorted(Dict.books(roots), Dict.readOrder(f)), "apple", 0).get(0).book.equals(bs.get(0).name), "order: first hit from the first book");
        String t = "我是中国人，在这里";
        check(Dict.lookup(bs, t, 4).isEmpty(), "plain lookup starts at the pressed character");
        List<Dict.Hit> h = Dict.lookup(bs, t, 4, true);
        check(!h.isEmpty() && h.get(0).word.equals("中国人"), "around: pressing 人 finds 中国人");
        h = Dict.lookup(bs, t, 3, true);
        check(h.size() >= 2 && h.get(0).word.equals("中国人") && h.get(1).word.equals("中国"), "around: longest first");
        check(Dict.lookup(bs, t, 7, true).isEmpty(), "around: does not cross punctuation");
        check(Dict.lookup(bs, t, 0, true).isEmpty(), "around: start of text");
    }
    static String names(List<Dict.Book> bs) { StringBuilder s = new StringBuilder(); for (Dict.Book b : bs) s.append(b.idx.getName().charAt(0)); return s.toString(); }

    public static void main(String[] a) throws Exception {
        File root = new File(System.getProperty("java.io.tmpdir"), "vd-dict-" + System.nanoTime());
        order(root);
        String[][] kinds = { { "plain", "0", "0", "0" }, { "dictzip", "0", "0", "0" }, { "gzip", "0", "0", "0" },
            { "dictzip", "1", "1", "1" }, { "plain", "1", "1", "0" } };
        for (int k = 0; k < kinds.length; k++) {
            String[] kd = kinds[k];
            File dir = new File(root, "case" + k);
            File book = new File(dir, "sub/deeper");   // 两层子文件夹（KOReader 词典解开后常见）
            make(book, "d" + k, kd[0], kd[1].equals("1"), kd[2].equals("1"), kd[3].equals("1"), 200);
            List<File> roots = new ArrayList<File>(); roots.add(dir);
            List<Dict.Book> bs = Dict.books(roots);
            String tag = kd[0] + (kd[1].equals("1") ? "+idx.gz" : "") + (kd[2].equals("1") ? "+64" : "") + (kd[3].equals("1") ? "+UPPER" : "");
            check(bs.size() == 1, tag + ": found the dictionary two folders down (" + bs.size() + ")");
            if (bs.isEmpty()) continue;
            check(bs.get(0).syn != null, tag + ": .syn picked up");
            if (bs.get(0).dz != null) check((Dict.DictZip.parse(bs.get(0).dz) != null) == kd[0].equals("dictzip"), tag + ": dictzip chunk table " + (kd[0].equals("dictzip") ? "used" : "absent -> unpack"));
            String r;
            r = first(bs, "An apple a day", 4);
            check("apple=苹果".equals(r), tag + ": exact case wins: " + r);
            r = first(bs, "APPLE pie", 1);
            check(r != null && r.startsWith("apple=") || r != null && r.startsWith("Apple="), tag + ": case-insensitive: " + r);
            r = first(bs, "He ran home.", 4);
            check(r != null && r.startsWith("ran=跑"), tag + ": .syn ran -> run: " + r);
            r = first(bs, "Running fast", 0);
            check(r != null && r.startsWith("Running=跑") && r.contains("填充文字填充文字"), tag + ": .syn + entry spanning chunks: " + (r == null ? null : r.length()));
            r = first(bs, "She stopped.", 5);
            check("stop=停止".equals(r), tag + ": stem stopped -> stop: " + r);
            r = first(bs, "the happiest", 5);
            check(r != null && r.startsWith("happy="), tag + ": stem happiest -> happy: " + r);
            r = first(bs, "a well-known fact", 3);
            check("well-known=众所周知的".equals(r), tag + ": hyphenated word: " + r);
            r = first(bs, "我是中国人。", 2);
            check("中国人=中国的人".equals(r), tag + ": CJK longest prefix: " + r);
            check(first(bs, "xyzzy", 0) == null, tag + ": unknown word -> no hit");
            check(Dict.problem == null, tag + ": no read problem");
        }
        // 坏掉的 dictzip：报“读取出错”而不是默默没查到
        File bad = new File(root, "bad");
        make(bad, "b", "dictzip", false, false, false, 200);
        File dz = new File(bad, "b.dict.dz");
        byte[] all = java.nio.file.Files.readAllBytes(dz.toPath());
        write(dz, Arrays.copyOf(all, 60));
        List<File> br = new ArrayList<File>(); br.add(bad);
        List<Dict.Hit> h = Dict.lookup(Dict.books(br), "run", 0);
        check(h.isEmpty() && Dict.problem != null && Dict.noHit().contains("读取出错"), "truncated .dict.dz reports a read problem");
        // 压缩包 / 只放了 .dict / MDict 的提示
        File odd = new File(root, "odd"); odd.mkdirs();
        write(new File(odd, "stardict-langdao-ec-gb-2.4.2.tar.bz2"), new byte[10]);
        write(new File(odd, "lonely.dict.dz"), new byte[10]);
        write(new File(odd, "oxford.mdx"), new byte[10]);
        List<File> or = new ArrayList<File>(); or.add(odd);
        check(Dict.books(or).isEmpty(), "no usable book in odd folder");
        String why = Dict.why(or);
        check(why.contains("压缩包 stardict-langdao") && why.contains("要先解压"), "why(): archive hint");
        check(why.contains("lonely.dict.dz") && why.contains("缺少同名"), "why(): lone .dict.dz hint");
        check(why.contains("oxford.mdx") && why.contains("不是 StarDict"), "why(): mdx hint");
        check(Dict.roots() != null, "roots() works without the device folders");
        if (fails > 0) { System.out.println("DictTest: " + fails + " failed"); System.exit(1); }
        System.out.println("DictTest: ok");
    }
}
