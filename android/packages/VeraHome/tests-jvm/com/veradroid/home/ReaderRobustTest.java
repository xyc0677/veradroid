package com.veradroid.home;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Robustness of the plain-Java reader parsers (hunt 11-26): zero-bit HUFF code (infinite loop), truncated MOBI (fd leak), UTF-8 cut mid-character. */
public class ReaderRobustTest {
    static int fails = 0;
    static void check(boolean ok, String what) { if (!ok) { fails++; System.out.println("FAIL " + what); } }

    public static void main(String[] a) throws Exception {
        // 1. HUFF table with an all-zero dict1 (code length 0): must be rejected, not spin
        final byte[] h = new byte[24 + 1024 + 512];
        h[0] = 'H'; h[1] = 'U'; h[2] = 'F'; h[3] = 'F';
        h[11] = 24;            // off1 = 24 (big endian u32 at 8)
        h[14] = 4; h[15] = 24; // off2 = 1048
        final boolean[] rejected = { false };
        Thread t = new Thread() { public void run() {
            try { new Mobi.Huff(h); } catch (Exception e) { rejected[0] = true; } catch (Throwable e) { }
        } };
        t.setDaemon(true); t.start(); t.join(5000);
        check(!t.isAlive() && rejected[0], "zero-length HUFF code is rejected");

        // 2. truncated .mobi: loading must throw and not leave the descriptor open
        File dir = new File(System.getProperty("java.io.tmpdir"), "vd-robust-" + System.nanoTime()); dir.mkdirs();
        File f = new File(dir, "cut.mobi"); FileOutputStream o = new FileOutputStream(f); o.write(new byte[40]); o.close();
        int before = fds();
        for (int i = 0; i < 50; i++) { try { Mobi.title(f); } catch (Throwable e) { } }
        int after = fds();
        check(before < 0 || after - before < 10, "truncated MOBI leaks no descriptors (" + before + " -> " + after + ")");
        f.delete();

        // 3. UTF-8 text cut in the middle of a character stays UTF-8
        byte[] full = "中文测试一二三".getBytes("UTF-8");
        for (int cut = 1; cut <= 2; cut++) {
            String s = Epub.decodeText(full, full.length - cut);
            check(s.startsWith("中文测试一二") && s.indexOf('三') < 0 && !s.contains("涓"), "UTF-8 cut " + cut + " bytes short: " + s);
        }
        // a real GBK file still goes to GB18030
        byte[] gbk = "中文测试".getBytes("GB18030");
        check(Epub.decodeText(gbk, gbk.length).equals("中文测试"), "GBK still detected");
        try {
            StringBuilder chinese = new StringBuilder();
            StringBuilder linkText = new StringBuilder();
            for (int i = 0; i < 90000; i++) chinese.append("山海。");
            for (int i = 0; i < 13500; i++) linkText.append("continuous linked text ");
            writeMobi(f, "<html><body><p>" + chinese + "</p></body></html>");
            Epub.Book book = Mobi.load(f);
            check(book.chapters.size() == 1 && book.chapters.get(0).text.contentEquals(chinese),
                    "continuous CJK beyond the former chunk limit is preserved");
            writeMobi(f, "<p><a href=\"#target\">" + linkText + "</a></p><p id=\"target\">Target</p>");
            Epub.Chapter chapter = Mobi.load(f).chapters.get(0);
            check(chapter.links.size() == 1 && chapter.links.get(0).end - chapter.links.get(0).start
                    == linkText.toString().trim().length() && chapter.ids.containsKey("target"),
                    "long link and its target survive in the same chapter");
            StringBuilder paragraphs = new StringBuilder();
            for (int i = 0; i < 131100; i++) paragraphs.append("<p>A line of verse.</p>");
            writeMobi(f, paragraphs.append("<p>Last line.</p>").toString());
            book = Mobi.load(f);
            check(!book.truncated && !book.metadataLimited && book.chapters.size() == 1 &&
                    book.chapters.get(0).text.endsWith("Last line."),
                    "plain paragraph tags do not exhaust the metadata budget");
            Epub.MetadataBudget budget = new Epub.MetadataBudget(2, 32);
            chapter = Epub.parseChapter("<a href=\"#kept\">Link</a><p id=\"kept\">First</p>", "first.html", budget);
            Epub.Chapter afterBudget = Epub.parseChapter("<p id=\"extra\">Second</p>", "second.html", budget);
            check(chapter.links.size() == 1 && chapter.ids.containsKey("kept") &&
                    budget.limited && afterBudget.ids.isEmpty() && afterBudget.text.equals("Second"),
                    "metadata budget is shared across chapters without discarding text");
            Epub.Chapter trimmed = Epub.parseChapter(
                    "<h1>H1</h1><img src=\"a.jpg\"/><p id=\"mid\">pre <a href=\"#t2\">spanning-link-text</a> tail</p>" +
                    "<img src=\"b.jpg\"/><h2 id=\"t2\">Tail</h2><p><a href=\"#t2\">late</a></p>",
                    "trim.html");
            int linkStart = trimmed.links.get(0).start;
            int cutAt = linkStart + 6;
            Mobi.trimChapter(trimmed, cutAt);
            int tlen = trimmed.text.length();
            boolean boundsOk = true;
            for (Epub.Link lk : trimmed.links) if (lk.start < 0 || lk.end > tlen || lk.start >= lk.end) boundsOk = false;
            for (Epub.Img im : trimmed.imgs) if (im.pos < 0 || im.pos >= tlen) boundsOk = false;
            for (int[] hd : trimmed.heads) if (hd[0] < 0 || hd[0] >= tlen) boundsOk = false;
            for (int[] iv : trimmed.ids.values()) if (iv[0] < 0 || iv[0] >= tlen || iv[1] > tlen) boundsOk = false;
            check(boundsOk && !trimmed.ids.containsKey("t2") && trimmed.ids.containsKey("mid")
                    && trimmed.ids.get("mid")[1] == tlen && trimmed.links.size() == 1
                    && trimmed.links.get(0).end == tlen && trimmed.imgs.size() == 1
                    && trimmed.imgs.get(0).src.equals("a.jpg"),
                    "trimChapter clips spanning links/ids and prunes out-of-range imgs/heads");
            Epub.Chapter sur = Epub.parseChapter("<p>abcdef\uD83D\uDE00xyz</p>", "sur.html");
            Mobi.trimChapter(sur, 7);
            check(sur.text.equals("abcdef"), "trimChapter avoids splitting UTF-16 surrogate pair");
            Mobi.trimChapter(sur, -5);
            check(sur.text.isEmpty(), "trimChapter handles negative maxLen safely");
        } finally {
            f.delete();
            dir.delete();
        }
        System.out.println(fails == 0 ? "ReaderRobustTest ok" : "ReaderRobustTest FAILED " + fails);
        System.exit(fails == 0 ? 0 : 1);
    }

    private static void writeMobi(File file, String html) throws Exception {
        byte[] text = html.getBytes(StandardCharsets.UTF_8);
        int recordSize = 4096;
        int records = (text.length + recordSize - 1) / recordSize;
        ByteBuffer pdb = ByteBuffer.allocate(80 + (records + 1) * 8);
        pdb.position(60);
        pdb.put("BOOKMOBI".getBytes(StandardCharsets.US_ASCII));
        pdb.putShort(76, (short) (records + 1));
        pdb.putInt(78, pdb.capacity());
        ByteBuffer header = ByteBuffer.allocate(132);
        for (int i = 0; i < records; i++) {
            pdb.putInt(86 + i * 8, pdb.capacity() + header.capacity() + i * recordSize);
        }
        header.putShort(0, (short) 1);
        header.putInt(4, text.length);
        header.putShort(8, (short) records);
        header.putShort(10, (short) recordSize);
        header.position(16);
        header.put("MOBI".getBytes(StandardCharsets.US_ASCII));
        header.putInt(20, 116);
        header.putInt(28, 65001);
        header.putInt(36, 6);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(pdb.array());
            out.write(header.array());
            out.write(text);
        }
    }

    static int fds() { String[] l = new File("/proc/self/fd").list(); return l == null ? -1 : l.length; }
}
