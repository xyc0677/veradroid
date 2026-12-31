package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 批 A2：CalibreLink（calibre“无线设备连接”设备端）。JVM 里按 calibre driver.py 的做法模拟 calibre 端：
 * UDP 广播回复 → TCP 握手（GET_INITIALIZATION_INFO 带密码挑战、GET_DEVICE_INFORMATION、SET_CALIBRE_DEVICE_INFO、FREE_SPACE、
 * SET_LIBRARY_INFO）→ 书单（空）→ 发两本书（中文书名、系列、封面缩略图；数据小块小块地发）→ 不安全路径被 ERROR 拒绝 →
 * SEND_BOOKLISTS / SEND_BOOK_METADATA（已读列同步）→ NOOP → 书单（2 本，带 _is_read_）→ 取回文件 → 删书（同意 / 不同意）→
 * DISPLAY_MESSAGE → 断开。另测错密码、帧解析、lpath 安全检查。只用 127.0.0.1。tests/calibre-rss-test.sh 跑。
 */
public class CalibreLinkTest {
    static int fails;
    static void check(boolean ok, String what) { System.out.println((ok ? "ok   " : "FAIL ") + what); if (!ok) fails++; }

    // ---- 假 calibre：照 driver.py 的 _call_client / _read_string_from_net 写，和设备端代码不共用读帧函数
    static final class Calibre {
        final Socket s; final InputStream in; final OutputStream out;
        Calibre(Socket s) throws Exception { this.s = s; in = s.getInputStream(); out = s.getOutputStream(); }
        void send(int op, Object arg) throws Exception {
            String js = MiniJson.write(Arrays.asList(op, arg));
            byte[] b = js.getBytes("UTF-8");
            byte[] all = (b.length + js).getBytes("UTF-8");
            // 故意分成小块发，测试设备端拼帧
            for (int i = 0; i < all.length; i += 7) { out.write(all, i, Math.min(7, all.length - i)); out.flush(); }
        }
        Object[] recv() throws Exception {
            byte[] data = new byte[] { '0' };
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int c;
            while ((c = in.read()) != '[') { if (c < 0) return null; head.write(c); }
            int total = Integer.parseInt(head.toString("US-ASCII"));
            byte[] b = new byte[total]; b[0] = '[';
            int pos = 1;
            while (pos < total) { int r = in.read(b, pos, total - pos); if (r < 0) return null; pos += r; }
            List<Object> a = MiniJson.arr(MiniJson.parse(new String(b, "UTF-8")));
            return new Object[] { ((Number) a.get(0)).intValue(), MiniJson.obj(a.get(1)) };
        }
        Object[] call(int op, Object arg) throws Exception { send(op, arg); return recv(); }
    }

    static Map<String, Object> m(Object... kv) { return MiniJson.map(kv); }

    static final class TestEnv implements CalibreLink.Env {
        boolean allowDelete = true;
        final Map<String, Boolean> read = new HashMap<String, Boolean>();
        final List<String> events = new ArrayList<String>();
        int asked, changed;
        final List<File> got = new ArrayList<File>();
        public long freeSpace() { return 5L << 30; }
        public long totalSpace() { return 8L << 30; }
        public boolean isRead(File f) { Boolean b = read.get(f.getAbsolutePath()); return b != null && b; }
        public long lastRead(File f) { return isRead(f) ? 1766000000000L : 0; }
        public void setRead(File f, boolean r) { read.put(f.getAbsolutePath(), r); events.add("setRead " + f.getName() + " " + r); }
        public boolean confirmDelete(List<CalibreLink.Book> bs) { asked++; return allowDelete; }
        public synchronized void event(int kind, String text, int a, int b) { events.add(kind + ":" + text + ":" + a + "/" + b); }
        public void received(File f, CalibreLink.Book b) { got.add(f); }
        public void libraryChanged() { changed++; }
    }

    static byte[] rnd(int n, long seed) { byte[] b = new byte[n]; new Random(seed).nextBytes(b); return b; }

    static String b64(byte[] d) {
        String T = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < d.length; i += 3) {
            int n = (d[i] & 0xff) << 16 | (i + 1 < d.length ? (d[i + 1] & 0xff) << 8 : 0) | (i + 2 < d.length ? d[i + 2] & 0xff : 0);
            s.append(T.charAt(n >> 18 & 63)).append(T.charAt(n >> 12 & 63));
            s.append(i + 1 < d.length ? T.charAt(n >> 6 & 63) : '=').append(i + 2 < d.length ? T.charAt(n & 63) : '=');
        }
        return s.toString();
    }

    static boolean othersCanRead(File f) throws Exception {
        java.util.Set<java.nio.file.attribute.PosixFilePermission> p = java.nio.file.Files.getPosixFilePermissions(f.toPath());
        if (!p.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_READ)) return false;
        java.util.Set<java.nio.file.attribute.PosixFilePermission> d = java.nio.file.Files.getPosixFilePermissions(f.getParentFile().toPath());
        return d.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_EXECUTE) && d.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_READ);
    }

    static boolean same(File f, byte[] b) throws Exception { return f.isFile() && Arrays.equals(CalibreLink.readFile(f, 1 << 26), b); }

    public static void main(String[] args) throws Exception {
        File tmp = new File(args.length > 0 ? args[0] : System.getProperty("java.io.tmpdir"), "calibretest-" + System.nanoTime());
        tmp.mkdirs();
        frames();
        lpaths();
        discover();
        fullSession(tmp);
        wrongPassword(tmp);
        System.out.println(fails == 0 ? "CalibreLinkTest: all ok" : "CalibreLinkTest: " + fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }

    static void frames() throws Exception {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        CalibreLink.send(bo, CalibreLink.OK, m("t", "中文 \"q\"", "n", 3L));
        String w = bo.toString("UTF-8");
        int br = w.indexOf('[');
        check(Integer.parseInt(w.substring(0, br)) == w.length() - br, "frame length counts from '[' in bytes");
        check(w.indexOf('中') < 0 && w.contains("\\u4e2d"), "frames are pure ASCII (\\u escapes), like json.dumps");
        Object[] f = CalibreLink.read(new java.io.ByteArrayInputStream(bo.toByteArray()));
        check(f[0].equals(0) && "中文 \"q\"".equals(MiniJson.str(MiniJson.obj(f[1]), "t", "")), "frame round trip");
        // 两帧挨着
        java.io.ByteArrayOutputStream two = new java.io.ByteArrayOutputStream();
        CalibreLink.send(two, 12, m()); CalibreLink.send(two, 5, m("x", 1L));
        java.io.ByteArrayInputStream tin = new java.io.ByteArrayInputStream(two.toByteArray());
        check(CalibreLink.read(tin)[0].equals(12) && CalibreLink.read(tin)[0].equals(5) && CalibreLink.read(tin) == null, "back-to-back frames, clean EOF");
        boolean bad = false;
        try { CalibreLink.read(new java.io.ByteArrayInputStream("99999999999[0,{}]".getBytes("US-ASCII"))); } catch (java.io.IOException e) { bad = true; }
        check(bad, "absurd frame length rejected");
        bad = false;
        try { CalibreLink.read(new java.io.ByteArrayInputStream("6{0:1}".getBytes("US-ASCII"))); } catch (java.io.IOException e) { bad = true; }
        check(bad, "garbage rejected");
        // Python json.dumps 的样子：空格、嵌套、null、浮点、true
        Object v = MiniJson.parse("[9, {\"calibre_version\": [8, 3, 0], \"a\": null, \"f\": 1.5, \"ok\": true, \"s\": \"\\u5f20\\u4e09\"}]");
        Map<String, Object> o = MiniJson.obj(MiniJson.arr(v).get(1));
        check(o.get("a") == MiniJson.NULL && MiniJson.dbl(o, "f", 0) == 1.5 && MiniJson.bool(o, "ok", false) && "张三".equals(o.get("s")), "python-style JSON parsed");
        check("ab".equals(new String(CalibreLink.base64("YWI="), "UTF-8")) && CalibreLink.base64("@@") == null, "base64");
        check(CalibreLink.sha1Hex("abc").equals("a9993e364706816aba3e25717850c26c9cd0d89d"), "sha1 hex");
    }

    static void lpaths() {
        check(CalibreLink.safeLpath("鲁迅/呐喊 - 鲁迅.epub", true), "lpath: author folder + chinese ok");
        check(!CalibreLink.safeLpath("../x.epub", true), "lpath: .. rejected");
        check(!CalibreLink.safeLpath("/etc/x.epub", true), "lpath: absolute rejected");
        check(!CalibreLink.safeLpath("a\\b.epub", true), "lpath: backslash rejected");
        check(!CalibreLink.safeLpath("C:x.epub", true), "lpath: drive rejected");
        check(!CalibreLink.safeLpath("a/.hidden.epub", true), "lpath: hidden rejected");
        check(!CalibreLink.safeLpath("evil.apk", true), "lpath: apk rejected");
        check(!CalibreLink.safeLpath("a//b.epub", true), "lpath: empty component rejected");
    }

    static void discover() throws Exception {
        final DatagramSocket fake = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        final int[] hellos = { 0 };
        Thread t = new Thread(new Runnable() { public void run() {
            try {
                byte[] b = new byte[100];
                for (int i = 0; i < 2; i++) {
                    DatagramPacket p = new DatagramPacket(b, b.length);
                    fake.receive(p);
                    hellos[0]++;
                    byte[] r = "calibre wireless device client (on my-pc);8080,9090".getBytes("UTF-8");
                    fake.send(new DatagramPacket(r, r.length, p.getAddress(), p.getPort()));
                }
            } catch (Exception e) { }
        } });
        t.setDaemon(true); t.start();
        List<InetAddress> to = new ArrayList<InetAddress>();
        to.add(InetAddress.getByName("127.0.0.1"));
        // 同一端口发两次（像多个广播地址时），回两次但只算一台
        List<CalibreLink.Server> got = CalibreLink.discover(to, new int[] { fake.getLocalPort(), fake.getLocalPort() }, 1500);
        fake.close();
        check(got.size() == 1 && got.get(0).port == 9090 && got.get(0).contentPort == 8080 && "my-pc".equals(got.get(0).name) && "127.0.0.1".equals(got.get(0).host), "discover: parses calibre's broadcast reply, dedups: " + got);
        CalibreLink.Server s = CalibreLink.parseReply("calibre wireless device client (on DESKTOP-01 (x));,9091", "10.0.0.2");
        check(s != null && s.port == 9091 && s.contentPort == 0 && s.name.equals("DESKTOP-01 (x)"), "discover: no content server port");
        check(CalibreLink.parseReply("hello", "x") == null, "discover: ignores others");
    }

    static void fullSession(File tmp) throws Exception {
        final File root = new File(tmp, "Books/Calibre"), sdir = new File(tmp, "private/calibre");
        CalibreLink.Store store = new CalibreLink.Store(sdir, root);
        String uuid0 = store.deviceUuid;
        check(uuid0.length() > 30 && new CalibreLink.Store(sdir, root).deviceUuid.equals(uuid0), "device uuid kept across restarts");
        final TestEnv env = new TestEnv();
        CalibreLink.Options opt = new CalibreLink.Options();
        opt.password = "s3cret";
        opt.readColumn = "#read";
        final CalibreLink.Session ses = new CalibreLink.Session(store, env, opt);
        ServerSocket ss = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        final Throwable[] runErr = { null };
        ses.connect("127.0.0.1", ss.getLocalPort(), 3000);
        Thread dev = new Thread(new Runnable() { public void run() { try { ses.run(20000); } catch (Throwable e) { runErr[0] = e; } } });
        dev.setDaemon(true); dev.start();
        Calibre c = new Calibre(ss.accept());

        // 1. 握手（driver.py open()）
        String challenge = "2026-12-18T09:00:00.123456+00:00";
        Object[] r = c.call(CalibreLink.GET_INITIALIZATION_INFO, m("serverProtocolVersion", 1L, "validExtensions", Arrays.asList("epub", "pdf"),
            "passwordChallenge", challenge, "currentLibraryName", "我的书库", "currentLibraryUUID", "lib-1", "calibre_version", Arrays.asList(8L, 3L, 0L),
            "canSupportUpdateBooks", true, "canSupportLpathChanges", true));
        Map<String, Object> info = MiniJson.obj(r[1]);
        check(r[0].equals(0) && MiniJson.bool(info, "versionOK", false), "init: OK + versionOK");
        check(CalibreLink.sha1Hex("s3cret" + challenge).equals(MiniJson.str(info, "passwordHash", "")), "init: password hash = sha1(password + challenge)");
        check(MiniJson.bool(info, "canStreamBooks", false) && MiniJson.bool(info, "canStreamMetadata", false) && MiniJson.bool(info, "canReceiveBookBinary", false)
            && MiniJson.bool(info, "canDeleteMultipleBooks", false), "init: the four flags calibre insists on (else 'app too old')");
        check(MiniJson.num(info, "maxBookContentPacketLen", 0) > 0 && MiniJson.strings(info.get("acceptedExtensions")).contains("epub"), "init: packet len + extensions");
        check("#read".equals(MiniJson.str(info, "isReadSyncCol", "")), "init: read sync column");
        // calibre: maxlen = 250 - (40 + extensionPathLengths[ext])；真 calibre 联调时填 200 把书名截成了 “Neb).epub”
        long epl = MiniJson.num(MiniJson.obj(info.get("extensionPathLengths")), "epub", 999);
        check(250 - (40 + epl) >= 150, "init: extension path length leaves room for author/title path");
        check(MiniJson.bool(info, "canSendOkToSendbook", false) && !MiniJson.bool(info, "canUseCachedMetadata", true), "init: OK-to-sendbook, no metadata cache");

        r = c.call(CalibreLink.GET_DEVICE_INFORMATION, m());
        Map<String, Object> di = MiniJson.obj(MiniJson.obj(r[1]).get("device_info"));
        check(uuid0.equals(MiniJson.str(di, "device_store_uuid", "")), "device info: store uuid");
        di.put("location_code", "main"); di.put("last_library_uuid", "lib-1");
        r = c.call(CalibreLink.SET_CALIBRE_DEVICE_INFO, di);
        check(r[0].equals(0) && "lib-1".equals(MiniJson.str(new CalibreLink.Store(sdir, root).deviceInfo, "last_library_uuid", "")), "SET_CALIBRE_DEVICE_INFO saved");
        r = c.call(CalibreLink.FREE_SPACE, m());
        check(MiniJson.num(MiniJson.obj(r[1]), "free_space_on_device", 0) == 5L << 30, "free space");
        r = c.call(CalibreLink.TOTAL_SPACE, m());
        check(MiniJson.num(MiniJson.obj(r[1]), "total_space_on_device", 0) == 8L << 30, "total space");
        r = c.call(CalibreLink.SET_LIBRARY_INFO, m("libraryName", "我的书库", "libraryUuid", "lib-1", "fieldMetadata", m("title", m("datatype", "text")), "otherInfo", m()));
        check(r[0].equals(0), "SET_LIBRARY_INFO ack");

        // 2. 书单（空）
        r = c.call(CalibreLink.GET_BOOK_COUNT, m("canStream", true, "canScan", true, "willUseCachedMetadata", false, "supportsSync", true, "canSupportBookFormatSync", true));
        check(MiniJson.num(MiniJson.obj(r[1]), "count", -1) == 0 && MiniJson.bool(MiniJson.obj(r[1]), "willStream", false), "book count 0");

        // 3. 发书（_put_file）
        byte[] img = rnd(3000, 7); img[0] = (byte) 0xff; img[1] = (byte) 0xd8;
        byte[] b1 = rnd(70000, 1), b2 = rnd(123457, 2);
        Map<String, Object> md1 = m("title", "呐喊", "authors", Arrays.asList("鲁迅"), "author_sort", "Lu Xun", "series", "鲁迅全集", "series_index", 2.0,
            "tags", Arrays.asList("小说"), "uuid", "u-1", "lpath", "鲁迅/呐喊 - 鲁迅.epub", "last_modified", "2026-12-01T10:00:00+00:00", "size", (long) b1.length,
            "thumbnail", Arrays.asList(160L, 240L, b64(img)), "#read", false);
        r = c.call(CalibreLink.SEND_BOOK, m("lpath", "鲁迅/呐喊 - 鲁迅.epub", "length", (long) b1.length, "metadata", md1, "thisBook", 0L, "totalBooks", 2L,
            "willStreamBooks", true, "willStreamBinary", true, "wantsSendOkToSendbook", true, "canSupportLpathChanges", true));
        check(r[0].equals(0) && "鲁迅/呐喊 - 鲁迅.epub".equals(MiniJson.str(MiniJson.obj(r[1]), "lpath", "")), "SEND_BOOK: OK with lpath");
        for (int i = 0; i < b1.length; i += 4096) { c.out.write(b1, i, Math.min(4096, b1.length - i)); c.out.flush(); }
        Map<String, Object> md2 = m("title", "Pride and Prejudice", "authors", Arrays.asList("Jane Austen"), "uuid", "u-2", "lpath", "Jane Austen/Pride.pdf",
            "last_modified", "2026-12-02T10:00:00+00:00", "series", MiniJson.NULL, "series_index", MiniJson.NULL);
        r = c.call(CalibreLink.SEND_BOOK, m("lpath", "Jane Austen/Pride.pdf", "length", (long) b2.length, "metadata", md2, "thisBook", 1L, "totalBooks", 2L,
            "willStreamBooks", true, "willStreamBinary", true, "wantsSendOkToSendbook", true));
        check(r[0].equals(0), "SEND_BOOK #2 OK");
        c.out.write(b2); c.out.flush();
        // 不安全的路径：回 ERROR，calibre 不发内容
        r = c.call(CalibreLink.SEND_BOOK, m("lpath", "../../evil.epub", "length", 10L, "metadata", m("title", "x"), "thisBook", 0L, "totalBooks", 1L, "wantsSendOkToSendbook", true));
        check(r[0].equals(CalibreLink.ERROR) && MiniJson.str(MiniJson.obj(r[1]), "message", "").length() > 0, "SEND_BOOK with ../ → ERROR");
        check(!new File(tmp, "evil.epub").exists() && !new File(tmp, "Books/evil.epub").exists(), "nothing written outside");

        // 4. 书单元数据（不回复）+ NOOP（回复）——NOOP 的回复要能紧跟着对上
        c.send(CalibreLink.SEND_BOOKLISTS, m("count", 1L, "collections", m(), "willStreamMetadata", true, "supportsSync", true));
        Map<String, Object> upd = new java.util.LinkedHashMap<String, Object>(md1);
        upd.remove("thumbnail"); upd.put("#read", true); upd.put("title", "呐喊（修订）");
        c.send(CalibreLink.SEND_BOOK_METADATA, m("index", 0L, "count", 1L, "data", upd, "supportsSync", true));
        r = c.call(CalibreLink.NOOP, m());
        check(r != null && r[0].equals(0) && MiniJson.obj(r[1]).isEmpty(), "NOOP right after metadata frames (no stray replies)");

        File f1 = new File(root, "鲁迅/呐喊 - 鲁迅.epub"), f2 = new File(root, "Jane Austen/Pride.pdf");
        check(same(f1, b1) && same(f2, b2), "both books byte-identical under Books/Calibre/<lpath>");
        check(env.got.size() == 2, "received callback x2");
        check(othersCanRead(f1) && othersCanRead(f2), "received books readable by other apps (dirs 777 / files 644)");
        CalibreLink.Book k1 = store.byLpath("鲁迅/呐喊 - 鲁迅.epub");
        check(k1 != null && "鲁迅".equals(k1.author()) && "鲁迅全集 #2".equals(k1.seriesLabel()) && k1.tags.contains("小说"), "calibre metadata kept (author, series, tags)");
        check(k1 != null && "呐喊（修订）".equals(k1.title), "SEND_BOOK_METADATA updates the title");
        File th = k1 == null ? null : store.thumb(k1);
        check(th != null && same(th, img), "cover thumbnail saved");
        check(env.isRead(f1), "read column true → marked read locally");
        CalibreLink.Store again = new CalibreLink.Store(sdir, root);
        check(again.books.size() == 2 && again.byLpath("Jane Austen/Pride.pdf") != null && !again.byLpath("Jane Austen/Pride.pdf").hasSeriesIndex, "store persisted (null series ok)");
        check(!new File(root, "鲁迅/.呐喊 - 鲁迅.epub.part").exists(), "no .part left");

        // 5. 再要书单：2 本，带已读
        r = c.call(CalibreLink.GET_BOOK_COUNT, m("canStream", true, "canScan", true, "willUseCachedMetadata", false));
        long n = MiniJson.num(MiniJson.obj(r[1]), "count", -1);
        check(n == 2, "book count 2");
        Map<String, Map<String, Object>> list = new HashMap<String, Map<String, Object>>();
        for (int i = 0; i < n; i++) { Object[] x = c.recv(); Map<String, Object> bm = MiniJson.obj(x[1]); list.put(MiniJson.str(bm, "lpath", ""), bm); }
        Map<String, Object> l1 = list.get("鲁迅/呐喊 - 鲁迅.epub");
        check(l1 != null && "u-1".equals(l1.get("uuid")) && Boolean.TRUE.equals(l1.get("_is_read_")) && l1.get("_last_read_date_") instanceof String
            && MiniJson.num(l1, "size", 0) == b1.length && MiniJson.strings(l1.get("authors")).contains("鲁迅"), "booklist entry: uuid, size, authors, _is_read_, _last_read_date_");
        Map<String, Object> l2 = list.get("Jane Austen/Pride.pdf");
        check(l2 != null && Boolean.FALSE.equals(l2.get("_is_read_")) && l2.get("_last_read_date_") == MiniJson.NULL, "booklist entry 2 unread");

        // 6. calibre 从设备取回文件
        r = c.call(CalibreLink.GET_BOOK_FILE_SEGMENT, m("lpath", "Jane Austen/Pride.pdf", "position", 0L, "canStream", true, "canStreamBinary", true));
        long fl = MiniJson.num(MiniJson.obj(r[1]), "fileLength", -1);
        byte[] back = new byte[(int) Math.max(0, fl)];
        CalibreLink.readFully(c.in, back, 0, back.length);
        check(r[0].equals(0) && Arrays.equals(back, b2), "GET_BOOK_FILE_SEGMENT streams the file");
        r = c.call(CalibreLink.GET_BOOK_FILE_SEGMENT, m("lpath", "../x.epub", "position", 0L));
        check(r[0].equals(CalibreLink.ERROR), "GET_BOOK_FILE_SEGMENT outside → ERROR");

        // 7. 删书：不同意 → 文件留下、不再归 calibre 管；同意 → 删掉（连空文件夹）
        env.allowDelete = false;
        r = c.call(CalibreLink.DELETE_BOOK, m("lpaths", Arrays.asList("Jane Austen/Pride.pdf")));
        Object[] r2 = c.recv();
        check(r[0].equals(0) && r2[0].equals(0) && "u-2".equals(MiniJson.str(MiniJson.obj(r2[1]), "uuid", "")), "DELETE_BOOK: OK then OK{uuid} per book");
        check(env.asked == 1 && f2.isFile() && store.byLpath("Jane Austen/Pride.pdf") == null, "declined: file kept, dropped from calibre's list");
        env.allowDelete = true;
        r = c.call(CalibreLink.DELETE_BOOK, m("lpaths", Arrays.asList("鲁迅/呐喊 - 鲁迅.epub", "not/there.epub")));
        Object[] d1 = c.recv(), d2 = c.recv();
        check(r[0].equals(0) && "u-1".equals(MiniJson.str(MiniJson.obj(d1[1]), "uuid", "")) && d2[0].equals(0), "DELETE_BOOK two lpaths (one unknown) → three replies");
        check(env.asked == 2 && !f1.exists() && !f1.getParentFile().exists() && root.isDirectory(), "deleted (and empty author folder), root kept");
        check(th != null && !th.exists(), "thumbnail removed with the book");
        check(env.changed == 2, "library rescan requested " + env.changed);
        r = c.call(CalibreLink.GET_BOOK_COUNT, m());
        check(MiniJson.num(MiniJson.obj(r[1]), "count", -1) == 0, "book count back to 0");

        // 8. 提示消息、未知命令、断开
        r = c.call(CalibreLink.DISPLAY_MESSAGE, m("messageKind", 3L, "message", "同步列不存在"));
        check(r[0].equals(0) && env.events.contains(CalibreLink.EV_MESSAGE + ":同步列不存在:0/0"), "DISPLAY_MESSAGE toast acked + shown");
        r = c.call(CalibreLink.GET_COLLECTIONS, m());
        check(r[0].equals(0), "unknown-to-us command still answered");
        r = c.call(CalibreLink.NOOP, m("ejecting", true));
        check(r[0].equals(0), "eject acked");
        dev.join(5000);
        check(!dev.isAlive() && runErr[0] == null && !ses.connected(), "session ended cleanly after eject");
        check(env.events.get(env.events.size() - 1).startsWith(CalibreLink.EV_CLOSED + ":"), "closed event");
        ss.close();
    }

    static void wrongPassword(File tmp) throws Exception {
        CalibreLink.Store store = new CalibreLink.Store(new File(tmp, "p2"), new File(tmp, "B2"));
        TestEnv env = new TestEnv();
        CalibreLink.Options opt = new CalibreLink.Options();
        opt.password = "wrong";
        final CalibreLink.Session ses = new CalibreLink.Session(store, env, opt);
        ServerSocket ss = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        ses.connect("127.0.0.1", ss.getLocalPort(), 3000);
        Thread dev = new Thread(new Runnable() { public void run() { try { ses.run(20000); } catch (Throwable e) { } } });
        dev.setDaemon(true); dev.start();
        Calibre c = new Calibre(ss.accept());
        Object[] r = c.call(CalibreLink.GET_INITIALIZATION_INFO, m("serverProtocolVersion", 1L, "passwordChallenge", "c1", "calibre_version", Arrays.asList(7L, 0L, 0L)));
        boolean mismatch = !CalibreLink.sha1Hex("right" + "c1").equals(MiniJson.str(MiniJson.obj(r[1]), "passwordHash", ""));
        c.call(CalibreLink.DISPLAY_MESSAGE, m("messageKind", 1L, "currentLibraryName", "x"));
        c.s.close();   // calibre 关连接
        dev.join(5000);
        check(mismatch && ses.badPassword && !dev.isAlive() && env.events.contains(CalibreLink.EV_CLOSED + ":密码不对:0/0"), "wrong password reported");
        ss.close();
    }
}
