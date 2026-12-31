package com.veradroid.home;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * KOReader 进度同步（R32，KoSyncApi.java）：部分 MD5 和 KOReader 一致、JSON 编解码、节流、要不要提示、位置字符串，
 * 协议交互连本机起的假 kosync 服务器（com.sun.net.httpserver，只监听 127.0.0.1）。不连公网、不建任何真账号。
 * java com.veradroid.home.KoSyncApiTest（tests/kosync-test.sh 编译时用 AOSP 的 org.json 源码）
 */
public class KoSyncApiTest {
    static int fails = 0;
    static void check(boolean ok, String what) { if (!ok) { fails++; System.out.println("FAIL " + what); } }

    static String hex(byte[] d) { StringBuilder sb = new StringBuilder(); for (byte b : d) sb.append(String.format("%02x", b & 0xff)); return sb.toString(); }

    /**
     * 参考实现：照 KOReader frontend/util.lua 的 partialMD5 逐行翻过来（不看 KoSyncApi 的写法）：
     *   local step, size = 1024, 1024
     *   for i = -1, 10 do
     *     file:seek("set", lshift(step, 2*i))     -- LuaJIT bit.lshift：32 位，移位数取低 5 位
     *     local sample = file:read(size)          -- 在文件尾（或之后）返回 nil；不够 size 就返回剩下的
     *     if sample then update(sample) else break end
     *   end
     * Java 的 int << 也是 32 位、移位数取低 5 位，和 bit.lshift 一样（i = -1：1024 << 30 溢出成 0）。
     */
    static String luaPartialMd5(File f) throws Exception {
        RandomAccessFile file = new RandomAccessFile(f, "r");
        MessageDigest md = MessageDigest.getInstance("MD5");
        int step = 1024, size = 1024;
        for (int i = -1; i <= 10; i++) {
            int off = step << (2 * i);
            long pos = off & 0xffffffffL;   // bit.lshift 的结果是有符号 32 位；这里不会出现负数，按无符号看也一样
            file.seek(pos);
            byte[] buf = new byte[size];
            int n = file.read(buf, 0, size);
            if (n <= 0) break;              // nil
            int got = n;
            while (got < size) { int r = file.read(buf, got, size - got); if (r <= 0) break; got += r; }
            md.update(buf, 0, got);
        }
        file.close();
        return hex(md.digest());
    }

    static File temp(int size, long seed) throws Exception {
        File f = File.createTempFile("kosync", ".bin");
        f.deleteOnExit();
        byte[] b = new byte[size];
        new Random(seed).nextBytes(b);
        FileOutputStream o = new FileOutputStream(f);
        o.write(b); o.close();
        return f;
    }

    static String md5File(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        InputStream in = new java.io.FileInputStream(f);
        byte[] b = new byte[8192]; int n;
        while ((n = in.read(b)) > 0) md.update(b, 0, n);
        in.close();
        return hex(md.digest());
    }

    public static void main(String[] a) throws Exception {
        hashes();
        json();
        positions();
        throttle();
        offer();
        spine();
        server();
        if (fails == 0) { System.out.println("kosync jvm: ok"); System.exit(0); }
        else { System.out.println("kosync jvm: " + fails + " failed"); System.exit(1); }
    }

    // ------------------------------------------------------------------ 哈希

    static void hashes() throws Exception {
        check(1024 << (2 * -1) == 0, "java int shift = luajit bit.lshift (offset 0 for i = -1)");
        check("900150983cd24fb0d6963f7d28e17f72".equals(KoSyncApi.md5Hex("abc")), "md5(abc)");
        check("d41d8cd98f00b204e9800998ecf8427e".equals(KoSyncApi.md5Hex("")), "md5('')");
        // 大小：空、< 1 KB、正好 1 KB、1 KB + 1、在 4 KB 边界、> 1 MB、> 4 MB、> 16 MB（包含 1024 << 10..12 这几段）
        int[] sizes = { 0, 1, 700, 1023, 1024, 1025, 4096, 4097, 300000, 1048576, 1048577, 1500000, 4194305, 17000000 };
        for (int s : sizes) {
            File f = temp(s, s * 31L + 7);
            String want = luaPartialMd5(f), got = KoSyncApi.partialMd5(f);
            check(want.equals(got), "partial md5 size " + s + ": " + got + " != " + want);
            f.delete();
        }
        File small = temp(700, 1);
        check(KoSyncApi.partialMd5(small).equals(md5File(small)), "< 1 KB: partial md5 = md5 of the whole file");
        // > 1 MB：只看那几段，改别处不变，改其中一段就变
        File big = temp(1500000, 2);
        String h0 = KoSyncApi.partialMd5(big);
        RandomAccessFile r = new RandomAccessFile(big, "rw");
        r.seek(3000); r.write(new byte[] { 1, 2, 3 }); r.close();
        check(h0.equals(KoSyncApi.partialMd5(big)), "byte outside the sampled ranges does not change it");
        r = new RandomAccessFile(big, "rw"); r.seek(1048576 + 10); r.write(new byte[] { 9, 9, 9 }); r.close();
        check(!h0.equals(KoSyncApi.partialMd5(big)), "byte inside the 1 MB sample changes it");
        check(!KoSyncApi.partialMd5(big).equals(md5File(big)), "> 1 MB: not the whole-file md5");
        // 文件名方式：只看文件名，不看目录
        check(KoSyncApi.filenameMd5("/data/media/0/Books/三体.epub").equals(KoSyncApi.md5Hex("三体.epub")), "filename md5 = md5(basename)");
        check(KoSyncApi.filenameMd5("a.pdf").equals(KoSyncApi.md5Hex("a.pdf")), "filename md5 without dir");
        check(KoSyncApi.document(small, KoSyncApi.M_FILENAME).equals(KoSyncApi.md5Hex(small.getName())), "document(filename)");
        check(KoSyncApi.document(small, KoSyncApi.M_PARTIAL).equals(KoSyncApi.partialMd5(small)), "document(partial)");
        small.delete(); big.delete();
        storedDoc();
    }

    /** 存下的 document（按路径的阅读器偏好键）：按书名重命名时跟着迁，改名后还用原来的值。 */
    static void storedDoc() {
        String d = KoSyncApi.md5Hex("旧名字.epub");
        String path = "/data/media/0/Books/旧名字.epub", np = "/data/media/0/Books/三体.epub";
        check(KoSyncApi.docKey(KoSyncApi.M_FILENAME, path).equals("ksf:" + path) && KoSyncApi.docKey(KoSyncApi.M_PARTIAL, path).equals("ksp:" + path), "doc keys are prefix:path");
        String sf = KoSyncApi.storeDocument(KoSyncApi.M_FILENAME, 123, d);
        check(d.equals(KoSyncApi.storedDocument(sf, KoSyncApi.M_FILENAME, 999)), "filename doc reused whatever the size");
        String sp = KoSyncApi.storeDocument(KoSyncApi.M_PARTIAL, 123, d);
        check(d.equals(KoSyncApi.storedDocument(sp, KoSyncApi.M_PARTIAL, 123)), "partial doc reused for the same size");
        check(KoSyncApi.storedDocument(sp, KoSyncApi.M_PARTIAL, 124) == null, "partial doc recomputed when the file changed size");
        check(KoSyncApi.storedDocument(null, KoSyncApi.M_PARTIAL, 1) == null && KoSyncApi.storedDocument("junk", KoSyncApi.M_FILENAME, 1) == null, "bad stored values");
        // 改名：BookRename.readerKeys（BlocksFiles.migrateReaderPrefs 用的）把 ksf: / ksp: 跟着换到新路径，值不变
        Map<String, Object> prefs = new HashMap<String, Object>();
        prefs.put(KoSyncApi.docKey(KoSyncApi.M_FILENAME, path), sf);
        prefs.put(KoSyncApi.docKey(KoSyncApi.M_PARTIAL, path), sp);
        prefs.put("p:" + path, 12);
        prefs.put("ksr:" + path, 1765900000000L);   // 本机最后一次翻到别处的时间（ReaderActivity.KO_MOVED）
        BookRename.Edit e = BookRename.readerKeys(prefs, path, np);
        check(sf.equals(e.put.get("ksf:" + np)) && sp.equals(e.put.get("ksp:" + np)), "rename migrates stored documents: " + e.put);
        check(e.remove.contains("ksf:" + path) && e.remove.contains("ksp:" + path), "old doc keys removed");
        check(Long.valueOf(1765900000000L).equals(e.put.get("ksr:" + np)), "last-move time migrates too");
        // 迁过去以后按新路径取到的还是旧文件名的 md5（和 KOReader 那边对得上），不是新名字的
        String after = KoSyncApi.storedDocument((String) e.put.get(KoSyncApi.docKey(KoSyncApi.M_FILENAME, np)), KoSyncApi.M_FILENAME, 123);
        check(d.equals(after) && !after.equals(KoSyncApi.filenameMd5(np)), "after rename the filename document stays the old one");
    }

    // ------------------------------------------------------------------ JSON

    static void json() throws Exception {
        KoSyncApi.Progress p = new KoSyncApi.Progress();
        p.document = "0123456789abcdef0123456789abcdef"; p.progress = "/body/DocFragment[3]/body"; p.percentage = 0.123456;
        p.device = "VeraDroid PW6"; p.deviceId = "ABCDEF0123456789ABCDEF0123456789"; p.timestamp = 99;
        JSONObject o = KoSyncApi.toJson(p);
        List<String> keys = new ArrayList<String>();
        for (Iterator<String> it = o.keys(); it.hasNext(); ) keys.add(it.next());
        java.util.Collections.sort(keys);
        check(keys.equals(Arrays.asList("device", "device_id", "document", "percentage", "progress")), "push body has exactly the 5 protocol fields: " + keys);
        check(o.getDouble("percentage") == 0.1235, "percentage rounded to 4 places: " + o.get("percentage"));
        check(o.getString("progress").equals(p.progress), "progress");
        check(KoSyncApi.fromJson("{}") == null, "{} = no record");
        check(KoSyncApi.fromJson("not json") == null, "garbage = null");
        check(KoSyncApi.fromJson("{\"percentage\":1.7,\"progress\":\"3\"}") == null, "percentage > 1 rejected");
        check(KoSyncApi.fromJson("{\"percentage\":-0.1,\"progress\":\"3\"}") == null, "percentage < 0 rejected");
        KoSyncApi.Progress q = KoSyncApi.fromJson("{\"document\":\"d\",\"percentage\":0.5,\"progress\":\"12\",\"device\":\"Kobo\",\"device_id\":\"X\",\"timestamp\":1765900000}");
        check(q != null && q.percentage == 0.5 && "12".equals(q.progress) && "Kobo".equals(q.device) && "X".equals(q.deviceId) && q.timestamp == 1765900000L, "decode full record");
        // KOReader 推的 percentage 有时是整数 0 / 1
        KoSyncApi.Progress z = KoSyncApi.fromJson("{\"percentage\":1,\"progress\":\"/body/DocFragment[9]/body/p[1]/text().0\"}");
        check(z != null && z.percentage == 1.0, "integer percentage");
        // 往返
        KoSyncApi.Progress back = KoSyncApi.fromJson(o.toString());
        check(back != null && back.percentage == 0.1235 && back.progress.equals(p.progress) && back.deviceId.equals(p.deviceId), "round trip");
        check(KoSyncApi.deviceName("PW6").equals("VeraDroid PW6"), "device name");
        check(KoSyncApi.deviceName("").equals("VeraDroid"), "device name without model");
        check(KoSyncApi.deviceName("a\"b<script>").equals("VeraDroid abscript"), "device name sanitized");
        check(KoSyncApi.newDeviceId().matches("[0-9A-F]{32}"), "device id format");
        check(!KoSyncApi.newDeviceId().equals(KoSyncApi.newDeviceId()), "device id random");
        check(KoSyncApi.shownDevice("Kobo\n\u0007Libra").equals("KoboLibra"), "shown device strips control chars");
        check("https://sync.koreader.rocks".equals(KoSyncApi.normServer(" https://sync.koreader.rocks/ ")), "normServer trailing slash");
        check("http://192.168.1.2:7200/kosync".equals(KoSyncApi.normServer("http://192.168.1.2:7200/kosync")), "normServer with port + path");
        check(KoSyncApi.normServer("ftp://x") == null && KoSyncApi.normServer("sync.koreader.rocks") == null && KoSyncApi.normServer("https://a b") == null, "normServer rejects");
        check(KoSyncApi.validUser("ajie") && !KoSyncApi.validUser(" ") && !KoSyncApi.validUser("a b") && !KoSyncApi.validUser("a:b"), "validUser");
    }

    // ------------------------------------------------------------------ 位置

    static void positions() {
        check(KoSyncApi.epubProgress(12).equals("/body/DocFragment[12]/body"), "epub progress");
        check(KoSyncApi.fragmentOf("/body/DocFragment[12]/body/div/p[3]/text().0") == 12, "parse koreader xpointer");
        check(KoSyncApi.fragmentOf(KoSyncApi.epubProgress(7)) == 7, "parse our own epub progress");
        check(KoSyncApi.fragmentOf("/FictionBook/body/section[2]/p[4]/text().0") == -1, "fb2 xpointer has no fragment");
        check(KoSyncApi.fragmentOf("/body/DocFragment[0]/body") == -1 && KoSyncApi.fragmentOf(null) == -1 && KoSyncApi.fragmentOf("15") == -1, "bad fragments");
        check(KoSyncApi.pdfProgress(0).equals("1") && KoSyncApi.pdfPage("1") == 0 && KoSyncApi.pdfPage(" 42 ") == 41, "pdf page string is 1-based");
        check(KoSyncApi.pdfPage("0") == -1 && KoSyncApi.pdfPage("/body/x") == -1 && KoSyncApi.pdfPage(null) == -1, "pdf bad page");
        int[] own = KoSyncApi.ownPosition(KoSyncApi.ownProgress(3, 1234));
        check(own != null && own[0] == 3 && own[1] == 1234, "own format round trip");
        check(KoSyncApi.ownPosition("/body/DocFragment[3]/body") == null, "xpointer is not own format");
        List<String> spine = Arrays.asList("OEBPS/cover.xhtml", "OEBPS/vol1.xhtml", "OEBPS/c1.xhtml", "OEBPS/c2.xhtml");
        List<String> chs = Arrays.asList("OEBPS/cover.xhtml", "OEBPS/c1.xhtml", "OEBPS/c2.xhtml");   // vol1 太短被阅读器跳过
        check(KoSyncApi.fragmentForEntry(spine, "OEBPS/c1.xhtml") == 3, "entry -> fragment (1-based)");
        check(KoSyncApi.fragmentForEntry(spine, "nope") == -1, "unknown entry");
        check(KoSyncApi.chapterForFragment(spine, chs, 1) == 0, "fragment 1 -> chapter 0");
        check(KoSyncApi.chapterForFragment(spine, chs, 2) == 1, "skipped fragment -> next chapter");
        check(KoSyncApi.chapterForFragment(spine, chs, 4) == 2, "fragment 4 -> chapter 2");
        check(KoSyncApi.chapterForFragment(spine, chs, 5) == -1 && KoSyncApi.chapterForFragment(spine, chs, 0) == -1, "fragment out of range");
        check(KoSyncApi.targetPage(0.5, 100, -1, -1) == 49, "50% of 100 pages = page 50");
        check(KoSyncApi.targetPage(0.0, 100, -1, -1) == 0 && KoSyncApi.targetPage(1.0, 100, -1, -1) == 99, "ends");
        check(KoSyncApi.targetPage(0.5, 100, 60, 80) == 60, "clamped into chapter (before)");
        check(KoSyncApi.targetPage(0.9, 100, 60, 80) == 80, "clamped into chapter (after)");
        check(KoSyncApi.targetPage(0.7, 100, 60, 80) == 69, "inside chapter keeps percentage");
        check(KoSyncApi.percent(49, 100) == 0.5 && KoSyncApi.percent(99, 100) == 1.0 && KoSyncApi.percent(0, 0) == 0, "local percent");
    }

    // ------------------------------------------------------------------ 节流

    static void throttle() {
        KoSyncApi.Throttle t = new KoSyncApi.Throttle();
        long now = 1000000;
        check(t.delay(now, "a") == 0, "first push goes now");
        t.attempted(now); t.pushed("a");
        check(t.delay(now + 5000, "a") == -1, "unchanged: no push");
        check(t.delay(now + 5000, "b") == 25000, "changed within 30 s: wait the rest");
        check(t.delay(now + 30000, "b") == 0, "after 30 s: push");
        t.attempted(now + 30000);   // 失败（没网）：没有 pushed
        check(t.delay(now + 31000, "b") == 29000, "failed push still counts for the 30 s gap");
        check(t.delay(now + 60000, "b") == 0, "failed one is retried later");
        check(t.delay(now + 60000, null) == -1, "null sig");
        t.reset();
        check(t.delay(now + 60001, "a") == 0, "reset forgets");
        KoSyncApi.Progress p = new KoSyncApi.Progress();
        p.document = "d"; p.progress = "5"; p.percentage = 0.123449;
        KoSyncApi.Progress p2 = new KoSyncApi.Progress();
        p2.document = "d"; p2.progress = "5"; p2.percentage = 0.12344;
        check(KoSyncApi.sig(p).equals(KoSyncApi.sig(p2)), "sig rounds percentage");
    }

    // ------------------------------------------------------------------ 要不要提示

    static void offer() {
        KoSyncApi.Progress r = new KoSyncApi.Progress();
        r.percentage = 0.40; r.deviceId = "OTHER"; r.timestamp = 2000; r.progress = "x";
        long localMs = 1000 * 1000L;   // 本机上次读：1000 秒
        check(KoSyncApi.shouldOffer(r, "ME", 0.10, localMs, 0), "other device, newer, 30% apart: ask");
        check(!KoSyncApi.shouldOffer(r, "OTHER", 0.10, localMs, 0), "our own device: no");
        check(!KoSyncApi.shouldOffer(r, "ME", 0.395, localMs, 0), "within 1%: no");
        check(!KoSyncApi.shouldOffer(r, "ME", 0.41, localMs, 0), "exactly 1%: no");
        check(KoSyncApi.shouldOffer(r, "ME", 0.4101, localMs, 0), "just over 1%: ask");
        // #677：对方更靠前，本机追上以前不自动上传；本机自己推的记录、对方落后或差不多都不用等
        {
            KoSyncApi.Progress far = new KoSyncApi.Progress();
            far.percentage = 0.60; far.deviceId = "KOREADER"; far.timestamp = 100;
            check(KoSyncApi.holdUntil(far, "ME", 0.02) == 0.60, "other device far ahead: hold until its percentage");
            check(KoSyncApi.holdUntil(far, "KOREADER", 0.02) == 0, "our own record: no hold");
            check(KoSyncApi.holdUntil(far, "ME", 0.595) == 0, "within 1%: no hold");
            check(KoSyncApi.holdUntil(far, "ME", 0.80) == 0, "remote behind us: no hold");
            check(KoSyncApi.holdUntil(null, "ME", 0.10) == 0, "no remote record: no hold");
            check(!KoSyncApi.mayPush(0.60, 0.02), "behind the other device: do not push");
            check(!KoSyncApi.mayPush(0.60, 0.58), "still more than 1% behind: do not push");
            check(KoSyncApi.mayPush(0.60, 0.595), "caught up (within 1%): push");
            check(KoSyncApi.mayPush(0.60, 0.75), "past it: push");
            check(KoSyncApi.mayPush(0, 0.01), "nothing to wait for: push");
            // 走查 12-27：跳到对方的 60% 以后按返回退回 9%——按拉到的记录重算，9% 仍然不传；回到 60% 附近、读过去都传
            check(!KoSyncApi.mayPush(KoSyncApi.holdUntil(far, "ME", 0.0958), 0.0958), "back at the old place after a jump: still held");
            check(KoSyncApi.mayPush(KoSyncApi.holdUntil(far, "ME", far.percentage), far.percentage), "at the other device's place: push");
            check(KoSyncApi.mayPush(KoSyncApi.holdUntil(far, "ME", far.percentage + 0.03), far.percentage + 0.03), "past it: push");
            check(KoSyncApi.mayPush(KoSyncApi.holdUntil(null, "ME", 0.0958), 0.0958), "after a manual upload (no record of another device): push");
            // 手动“拉取最新进度”：差不到半个百分点算同一处，不问跳不跳
            check(KoSyncApi.samePlace(0.6200, 0.6230), "0.3% apart: same place");
            check(KoSyncApi.samePlace(0.10, 0.10), "identical: same place");
            check(!KoSyncApi.samePlace(0.62, 0.61), "1% apart: not the same place");
            check(!KoSyncApi.samePlace(0.02, 0.62), "far apart: not the same place");
        }
        check(KoSyncApi.shouldOffer(r, "ME", 0.80, localMs, 0), "remote behind but newer: ask (no silent jump either way)");
        check(!KoSyncApi.shouldOffer(r, "ME", 0.10, 3000 * 1000L, 0), "local read after remote: no");
        check(!KoSyncApi.shouldOffer(r, "ME", 0.10, localMs, 2000), "same record dismissed before: no");
        check(KoSyncApi.shouldOffer(r, "ME", 0.10, localMs, 1999), "newer record than the dismissed one: ask");
        check(KoSyncApi.shouldOffer(r, "ME", 0.10, 0, 0), "never read here: ask");
        check(!KoSyncApi.shouldOffer(null, "ME", 0.10, 0, 0), "no record");
    }

    // ------------------------------------------------------------------ EPUB 书脊（Epub.spineEntries）

    static void spine() throws Exception {
        File f = File.createTempFile("kosync", ".epub");
        f.deleteOnExit();
        ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f));
        put(z, "META-INF/container.xml", "<container><rootfiles><rootfile full-path=\"OPS/content.opf\"/></rootfiles></container>");
        put(z, "OPS/content.opf", "<package><manifest>"
            + "<item id=\"c\" href=\"cover.xhtml\" media-type=\"application/xhtml+xml\"/>"
            + "<item id=\"img\" href=\"p.jpg\" media-type=\"image/jpeg\"/>"
            + "<item id=\"a\" href=\"Text/%E7%AC%AC1.xhtml\" media-type=\"application/xhtml+xml\"/>"
            + "<item id=\"b\" href=\"Text/b.xhtml\" media-type=\"application/xhtml+xml\"/>"
            + "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>"
            + "</manifest><spine toc=\"ncx\"><itemref idref=\"c\"/><itemref idref=\"img\"/><itemref idref=\"a\"/><itemref idref=\"b\" linear=\"no\"/></spine></package>");
        put(z, "OPS/cover.xhtml", "<html><body><p>封面封面封面封面封面</p></body></html>");
        put(z, "OPS/Text/第1.xhtml", "<html><body><p>第一章正文第一章正文第一章正文</p></body></html>");
        put(z, "OPS/Text/b.xhtml", "<html><body><p>附录附录附录附录附录附录附录</p></body></html>");
        z.close();
        List<String> sp = Epub.spineEntries(f);
        check(sp.equals(Arrays.asList("OPS/cover.xhtml", "OPS/Text/第1.xhtml", "OPS/Text/b.xhtml")), "spine: xhtml only, decoded names, image skipped: " + sp);
        Epub.Book b = Epub.load(f);
        List<String> chs = new ArrayList<String>();
        for (Epub.Chapter c : b.chapters) chs.add(c.entry);
        for (String e : chs) check(sp.contains(e), "chapter entry matches a spine name: " + e);
        check(KoSyncApi.fragmentForEntry(sp, "OPS/Text/第1.xhtml") == 2, "image in spine is not a DocFragment");
        check(Epub.spineEntries(new File("/nonexistent.epub")).isEmpty(), "unreadable epub: empty");
        f.delete();
    }

    static void put(ZipOutputStream z, String name, String body) throws Exception {
        z.putNextEntry(new ZipEntry(name)); z.write(body.getBytes("UTF-8")); z.closeEntry();
    }

    // ------------------------------------------------------------------ 假服务器

    /** 照 koreader-sync-server 的行为：用户表、进度表；检查 Accept / Content-Type / x-auth-*。只听 127.0.0.1。 */
    static final class FakeServer implements HttpHandler {
        final Map<String, String> users = new HashMap<String, String>();
        final Map<String, JSONObject> progress = new HashMap<String, JSONObject>();
        final List<String> log = new ArrayList<String>();
        final List<String> bodies = new ArrayList<String>();
        volatile int sleepMs;
        boolean badAccept;
        @Override public void handle(HttpExchange x) {
            try {
                if (sleepMs > 0) Thread.sleep(sleepMs);
                String m = x.getRequestMethod(), path = x.getRequestURI().getPath();
                log.add(m + " " + path);
                if (!"application/vnd.koreader.v1+json".equals(x.getRequestHeaders().getFirst("Accept"))) { badAccept = true; reply(x, 412, "{\"code\":101}"); return; }
                String body = new String(readAll(x.getRequestBody()), "UTF-8");
                if (body.length() > 0) {
                    bodies.add(body);
                    if (!"application/json".equals(x.getRequestHeaders().getFirst("Content-Type"))) { reply(x, 400, "{}"); return; }
                }
                if ("POST".equals(m) && "/users/create".equals(path)) {
                    JSONObject o = new JSONObject(body);
                    String u = o.getString("username");
                    if (users.containsKey(u)) { reply(x, 402, "{\"code\":2002,\"message\":\"Username is already registered.\"}"); return; }
                    users.put(u, o.getString("password"));
                    reply(x, 201, "{\"username\":\"" + u + "\"}");
                    return;
                }
                String u = x.getRequestHeaders().getFirst("x-auth-user"), k = x.getRequestHeaders().getFirst("x-auth-key");
                if (u == null || k == null || !k.equals(users.get(u))) { reply(x, 401, "{\"code\":2001,\"message\":\"Unauthorized\"}"); return; }
                if ("GET".equals(m) && "/users/auth".equals(path)) { reply(x, 200, "{\"authorized\":\"OK\"}"); return; }
                if ("PUT".equals(m) && "/syncs/progress".equals(path)) {
                    JSONObject o = new JSONObject(body);
                    o.put("timestamp", System.currentTimeMillis() / 1000);
                    progress.put(u + "|" + o.getString("document"), o);
                    reply(x, 200, "{\"document\":\"" + o.getString("document") + "\",\"timestamp\":" + o.getLong("timestamp") + "}");
                    return;
                }
                if ("GET".equals(m) && path.startsWith("/syncs/progress/")) {
                    JSONObject o = progress.get(u + "|" + path.substring("/syncs/progress/".length()));
                    reply(x, 200, o == null ? "{}" : o.toString());
                    return;
                }
                reply(x, 404, "{}");
            } catch (Exception e) {
                try { reply(x, 500, "{}"); } catch (Exception ignored) { }
            }
        }
        static void reply(HttpExchange x, int code, String s) throws Exception {
            byte[] b = s.getBytes("UTF-8");
            x.getResponseHeaders().set("Content-Type", "application/json");
            x.sendResponseHeaders(code, b.length);
            OutputStream o = x.getResponseBody(); o.write(b); o.close();
        }
    }

    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream(); byte[] buf = new byte[4096]; int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }

    interface Call { void run() throws KoSyncApi.Failure; }
    static int kindOf(Call c) {
        try { c.run(); return 0; } catch (KoSyncApi.Failure f) { return f.kind; }
    }

    static void server() throws Exception {
        final FakeServer fs = new FakeServer();
        HttpServer hs = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hs.createContext("/", fs);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        hs.setExecutor(pool);
        hs.start();
        try {
            String base = "http://127.0.0.1:" + hs.getAddress().getPort() + "/";   // 结尾的 / 由 normServer 去掉
            final String srv = KoSyncApi.normServer(base);
            final String key = KoSyncApi.md5Hex("secret-pw");
            final KoSyncApi.Account acc = new KoSyncApi.Account(srv, "alice", key);
            check(acc.complete(), "account complete");
            check(kindOf(new Call() { public void run() throws KoSyncApi.Failure { KoSyncApi.authorize(KoSyncApi.HTTP, acc); } }) == KoSyncApi.E_AUTH, "auth before register: 401");
            check(kindOf(new Call() { public void run() throws KoSyncApi.Failure { KoSyncApi.register(KoSyncApi.HTTP, acc); } }) == 0, "register: 201");
            check(key.equals(fs.users.get("alice")), "server got md5(password), not the password");
            for (String b : fs.bodies) check(!b.contains("secret-pw"), "plain password never sent");
            check(kindOf(new Call() { public void run() throws KoSyncApi.Failure { KoSyncApi.register(KoSyncApi.HTTP, acc); } }) == KoSyncApi.E_EXISTS, "register again: 402");
            check(kindOf(new Call() { public void run() throws KoSyncApi.Failure { KoSyncApi.authorize(KoSyncApi.HTTP, acc); } }) == 0, "auth: 200");
            final KoSyncApi.Account wrong = new KoSyncApi.Account(srv, "alice", KoSyncApi.md5Hex("nope"));
            check(kindOf(new Call() { public void run() throws KoSyncApi.Failure { KoSyncApi.authorize(KoSyncApi.HTTP, wrong); } }) == KoSyncApi.E_AUTH, "wrong password: 401");

            final String doc = "0123456789abcdef0123456789abcdef";
            final KoSyncApi.Progress[] got = new KoSyncApi.Progress[1];
            check(kindOf(new Call() { public void run() throws KoSyncApi.Failure { got[0] = KoSyncApi.pull(KoSyncApi.HTTP, acc, doc); } }) == 0 && got[0] == null, "pull with no record: null");
            final KoSyncApi.Progress p = new KoSyncApi.Progress();
            p.document = doc; p.progress = "/body/DocFragment[4]/body"; p.percentage = 0.4567; p.device = "VeraDroid PW6"; p.deviceId = "ABCDEF0123456789ABCDEF0123456789";
            check(kindOf(new Call() { public void run() throws KoSyncApi.Failure { KoSyncApi.push(KoSyncApi.HTTP, acc, p); } }) == 0, "push: 200");
            String last = fs.bodies.get(fs.bodies.size() - 1);
            JSONObject lo = new JSONObject(last);
            check(lo.length() == 5 && lo.getString("document").equals(doc) && lo.getDouble("percentage") == 0.4567, "push body: " + last);
            check(fs.log.contains("PUT /syncs/progress"), "push is PUT /syncs/progress");
            check(kindOf(new Call() { public void run() throws KoSyncApi.Failure { got[0] = KoSyncApi.pull(KoSyncApi.HTTP, acc, doc); } }) == 0 && got[0] != null, "pull after push");
            check(got[0].percentage == 0.4567 && got[0].progress.equals(p.progress) && got[0].deviceId.equals(p.deviceId) && got[0].timestamp > 0, "pulled fields");
            check(fs.log.contains("GET /syncs/progress/" + doc), "pull is GET /syncs/progress/:document");
            check(kindOf(new Call() { public void run() throws KoSyncApi.Failure { KoSyncApi.push(KoSyncApi.HTTP, wrong, p); } }) == KoSyncApi.E_AUTH, "push with wrong key: 401");
            check(kindOf(new Call() { public void run() throws KoSyncApi.Failure { KoSyncApi.pull(KoSyncApi.HTTP, acc, "../users/auth"); } }) == KoSyncApi.E_BAD, "document must be a hash (no path tricks)");
            check(!fs.badAccept, "every request had the koreader Accept header");

            // 超时：服务器 7 秒才回，5 秒放弃，算没网
            fs.sleepMs = 7000;
            long t0 = System.currentTimeMillis();
            int k = kindOf(new Call() { public void run() throws KoSyncApi.Failure { KoSyncApi.pull(KoSyncApi.HTTP, acc, doc); } });
            long dt = System.currentTimeMillis() - t0;
            check(k == KoSyncApi.E_OFFLINE, "slow server: offline failure");
            check(dt >= 4500 && dt < 6900, "gave up after about 5 s: " + dt + " ms");
            fs.sleepMs = 0;
        } finally {
            hs.stop(0);
            pool.shutdownNow();
        }
        // 连不上（端口没人听）
        ServerSocket ss = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
        int port = ss.getLocalPort(); ss.close();
        final KoSyncApi.Account dead = new KoSyncApi.Account("http://127.0.0.1:" + port, "u", KoSyncApi.md5Hex("x"));
        check(kindOf(new Call() { public void run() throws KoSyncApi.Failure { KoSyncApi.authorize(KoSyncApi.HTTP, dead); } }) == KoSyncApi.E_OFFLINE, "connection refused: offline");
    }
}
