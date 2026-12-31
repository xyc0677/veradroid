package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * 批 A：MiniHttp + WebDav + DlQueue 用本地假 WebDAV 服务器测（不连任何公网服务）。
 *  - 四家 multistatus 样本（坚果云、群晖、Nextcloud、Alist）：前缀、绝对 / 相对 href、大小写 %xx、404 propstat、自身条目、&amp;。
 *  - Basic、Digest（qop=auth）认证；密码错报 AuthException；401 无账号。
 *  - 中文 / 空格 / + 号文件名的 URL 编码往返；chunked 响应；Range 续传；20 MB 大文件 md5 一致。
 *  - 下载队列：服务器中途断线 → 自动重试并从断点续（Range），完成回调；取消；进程重启后续传。
 * tests/import-test.sh 跑。
 */
public class WebDavTest {
    static int fails;
    static void check(boolean ok, String what) { System.out.println((ok ? "ok   " : "FAIL ") + what); if (!ok) fails++; }

    // ------------------------------------------------------------------ 假服务器

    static final class Fake implements Runnable {
        final ServerSocket ss;
        final Map<String, byte[]> files = new HashMap<String, byte[]>();   // 解码后的路径 → 内容
        final Map<String, String> props = new HashMap<String, String>();   // 编码后的请求路径 → multistatus 原文
        String user, pass;
        boolean digest, chunked;
        long dropAfter = -1;      // GET 写这么多字节后断开（模拟断线），用一次后清掉
        int gets, rangeGets;
        String lastRange;
        String nonce = "dcd98b7102dd2f0e8b11d0f600bfb0c093";
        Fake() throws Exception { ss = new ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")); Thread t = new Thread(this); t.setDaemon(true); t.start(); }
        int port() { return ss.getLocalPort(); }
        public void run() {
            while (true) {
                try { final Socket s = ss.accept(); Thread t = new Thread(new Runnable() { public void run() { try { handle(s); } catch (Exception e) { } finally { try { s.close(); } catch (Exception e) { } } } }); t.setDaemon(true); t.start(); }
                catch (Exception e) { return; }
            }
        }
        void handle(Socket s) throws Exception {
            InputStream in = s.getInputStream();
            String req = MiniHttp.line(in);
            if (req == null) return;
            Map<String, String> h = new HashMap<String, String>();
            for (String l; (l = MiniHttp.line(in)) != null && l.length() > 0; ) { int c = l.indexOf(':'); h.put(l.substring(0, c).trim().toLowerCase(Locale.US), l.substring(c + 1).trim()); }
            int len = h.containsKey("content-length") ? Integer.parseInt(h.get("content-length")) : 0;
            byte[] body = new byte[len]; int got = 0; while (got < len) { int n = in.read(body, got, len - got); if (n < 0) break; got += n; }
            String[] p = req.split(" ");
            String method = p[0], path = p[1];
            OutputStream o = s.getOutputStream();
            if (user != null && !authed(method, path, h.get("authorization"))) {
                String www = digest ? "Digest realm=\"vd\", qop=\"auth\", nonce=\"" + nonce + "\", opaque=\"5ccc069c403ebaf9f0171e9517f40e41\"" : "Basic realm=\"vd\"";
                o.write(("HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: " + www + "\r\nContent-Length: 0\r\n\r\n").getBytes("UTF-8"));
                return;
            }
            if (method.equals("PROPFIND")) {
                if (!"1".equals(h.get("depth"))) { o.write("HTTP/1.1 400 Bad\r\nContent-Length: 0\r\n\r\n".getBytes()); return; }
                String x = props.get(path);
                if (x == null) { o.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes()); return; }
                byte[] b = x.getBytes("UTF-8");
                if (chunked) {
                    o.write("HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml\r\nTransfer-Encoding: chunked\r\n\r\n".getBytes());
                    for (int i = 0; i < b.length; i += 37) { int n = Math.min(37, b.length - i); o.write((Integer.toHexString(n) + ";ext=1\r\n").getBytes()); o.write(b, i, n); o.write("\r\n".getBytes()); }
                    o.write("0\r\nX-Trailer: 1\r\n\r\n".getBytes());
                } else {
                    o.write(("HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml; charset=utf-8\r\nContent-Length: " + b.length + "\r\n\r\n").getBytes());
                    o.write(b);
                }
                return;
            }
            if (method.equals("GET")) {
                gets++;
                byte[] f = files.get(MiniHttp.decodePath(path));
                if (f == null) { o.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes()); return; }
                long a = 0, z = f.length - 1;
                String r = h.get("range");
                lastRange = r;
                if (r != null) {
                    rangeGets++;
                    a = Long.parseLong(r.substring(6, r.indexOf('-')));
                    if (a >= f.length) { o.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + f.length + "\r\nContent-Length: 0\r\n\r\n").getBytes()); return; }
                    o.write(("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes " + a + "-" + z + "/" + f.length + "\r\nContent-Length: " + (z - a + 1) + "\r\n\r\n").getBytes());
                } else o.write(("HTTP/1.1 200 OK\r\nContent-Type: application/epub+zip\r\nContent-Length: " + f.length + "\r\n\r\n").getBytes());
                long lim = dropAfter;
                if (lim >= 0) dropAfter = -1;
                long sent = 0;
                for (long i = a; i <= z; i += 65536) {
                    int n = (int) Math.min(65536, z - i + 1);
                    if (lim >= 0 && sent + n > lim) { o.write(f, (int) i, (int) (lim - sent)); o.flush(); return; }   // 断线
                    o.write(f, (int) i, n); sent += n;
                }
                return;
            }
            o.write("HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\n\r\n".getBytes());
        }
        boolean authed(String method, String uri, String a) {
            if (a == null) return false;
            if (!digest) return a.equals("Basic " + MiniHttp.base64((user + ":" + pass).getBytes(MiniHttp.utf8())));
            if (!a.startsWith("Digest ")) return false;
            Map<String, String> p = MiniHttp.params(a.substring(7));
            String ha1 = MiniHttp.md5(user + ":vd:" + pass), ha2 = MiniHttp.md5(method + ":" + p.get("uri"));
            String want = MiniHttp.md5(ha1 + ":" + nonce + ":" + p.get("nc") + ":" + p.get("cnonce") + ":auth:" + ha2);
            return want.equals(p.get("response")) && uri.equals(p.get("uri")) && user.equals(p.get("username"));
        }
    }

    // ------------------------------------------------------------------ 四家样本

    static final String JIANGUOYUN = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\"?><d:multistatus xmlns:d=\"DAV:\" xmlns:s=\"http://ns.jianguoyun.com\">"
        + "<d:response><d:href>/dav/%E6%88%91%E7%9A%84%E5%9D%9A%E6%9E%9C%E4%BA%91/</d:href><d:propstat><d:prop><d:getlastmodified>Mon, 01 Jan 2024 08:00:00 GMT</d:getlastmodified>"
        + "<d:getcontentlength>0</d:getcontentlength><d:owner>u@example.com</d:owner><d:getcontenttype>httpd/unix-directory</d:getcontenttype><d:displayname>我的坚果云</d:displayname>"
        + "<d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        + "<d:response><d:href>/dav/%E6%88%91%E7%9A%84%E5%9D%9A%E6%9E%9C%E4%BA%91/%E4%B8%89%E4%BD%93%20%E5%85%A8%E9%9B%86.epub</d:href><d:propstat><d:prop>"
        + "<d:getlastmodified>Tue, 02 Jan 2024 10:30:00 GMT</d:getlastmodified><d:getcontentlength>2048</d:getcontentlength><d:getcontenttype>application/epub+zip</d:getcontenttype>"
        + "<d:displayname>三体 全集.epub</d:displayname><d:resourcetype/></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        + "<d:response><d:href>/dav/%E6%88%91%E7%9A%84%E5%9D%9A%E6%9E%9C%E4%BA%91/%E5%B0%8F%E8%AF%B4/</d:href><d:propstat><d:prop><d:getlastmodified>Tue, 02 Jan 2024 10:30:00 GMT</d:getlastmodified>"
        + "<d:getcontentlength>0</d:getcontentlength><d:displayname>小说</d:displayname><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        + "<d:response><d:href>/dav/%E6%88%91%E7%9A%84%E5%9D%9A%E6%9E%9C%E4%BA%91/.DS_Store</d:href><d:propstat><d:prop><d:getcontentlength>6148</d:getcontentlength><d:resourcetype/></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        + "</d:multistatus>";

    static String synology(int port) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<D:multistatus xmlns:D=\"DAV:\" xmlns:ns0=\"DAV:\">\n"
        + "<D:response xmlns:lp1=\"DAV:\" xmlns:lp2=\"http://apache.org/dav/props/\" xmlns:g0=\"DAV:\">\n<D:href>http://127.0.0.1:" + port + "/home/Books/</D:href>\n"
        + "<D:propstat>\n<D:prop>\n<lp1:resourcetype><D:collection/></lp1:resourcetype>\n<lp1:getlastmodified>Tue, 02 Jan 2024 03:04:05 GMT</lp1:getlastmodified>\n</D:prop>\n<D:status>HTTP/1.1 200 OK</D:status>\n</D:propstat>\n"
        + "<D:propstat>\n<D:prop>\n<g0:displayname/>\n<g0:getcontentlength/>\n</D:prop>\n<D:status>HTTP/1.1 404 Not Found</D:status>\n</D:propstat>\n</D:response>\n"
        + "<D:response xmlns:lp1=\"DAV:\" xmlns:g0=\"DAV:\">\n<D:href>http://127.0.0.1:" + port + "/home/Books/Tom%20%26%20Jerry%2B1.mobi</D:href>\n"
        + "<D:propstat>\n<D:prop>\n<lp1:resourcetype/>\n<lp1:getcontentlength>4096</lp1:getcontentlength>\n<lp1:getlastmodified>Wed, 03 Jan 2024 03:04:05 GMT</lp1:getlastmodified>\n</D:prop>\n<D:status>HTTP/1.1 200 OK</D:status>\n</D:propstat>\n"
        + "<D:propstat>\n<D:prop>\n<g0:displayname/>\n</D:prop>\n<D:status>HTTP/1.1 404 Not Found</D:status>\n</D:propstat>\n</D:response>\n"
        + "<D:response xmlns:lp1=\"DAV:\">\n<D:href>/home/Books/%E6%BC%AB%E7%94%BB/</D:href>\n<D:propstat>\n<D:prop>\n<lp1:resourcetype><D:collection/></lp1:resourcetype>\n</D:prop>\n<D:status>HTTP/1.1 200 OK</D:status>\n</D:propstat>\n</D:response>\n"
        + "</D:multistatus>\n";
    }

    static final String NEXTCLOUD = "<?xml version=\"1.0\"?>\n<d:multistatus xmlns:d=\"DAV:\" xmlns:s=\"http://sabredav.org/ns\" xmlns:oc=\"http://owncloud.org/ns\" xmlns:nc=\"http://nextcloud.org/ns\">"
        + "<d:response><d:href>/remote.php/dav/files/alice/Books/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype><d:getlastmodified>Fri, 05 Jan 2024 12:00:00 GMT</d:getlastmodified></d:prop>"
        + "<d:status>HTTP/1.1 200 OK</d:status></d:propstat><d:propstat><d:prop><d:getcontentlength/><d:displayname/></d:prop><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat></d:response>"
        + "<d:response><d:href>/remote.php/dav/files/alice/Books/%e7%ba%a2%e6%a5%bc%e6%a2%a6%20(1).txt</d:href><d:propstat><d:prop><d:resourcetype/><d:getcontentlength>777</d:getcontentlength>"
        + "<d:getlastmodified>Fri, 05 Jan 2024 12:00:00 GMT</d:getlastmodified></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat><d:propstat><d:prop><d:displayname/></d:prop><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat></d:response>"
        + "</d:multistatus>";

    static final String ALIST = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><D:multistatus xmlns:D=\"DAV:\">"
        + "<D:response><D:href>/dav/</D:href><D:propstat><D:prop><D:resourcetype><D:collection xmlns:D=\"DAV:\"/></D:resourcetype><D:displayname></D:displayname>"
        + "<D:getlastmodified>Thu, 01 Jan 1970 00:00:00 GMT</D:getlastmodified></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"
        + "<D:response><D:href>/dav/%E7%99%BE%E5%BA%A6%E7%BD%91%E7%9B%98/</D:href><D:propstat><D:prop><D:resourcetype><D:collection xmlns:D=\"DAV:\"/></D:resourcetype>"
        + "<D:displayname>百度网盘</D:displayname><D:getlastmodified>Sat, 06 Jan 2024 01:02:03 GMT</D:getlastmodified></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"
        + "<D:response><D:href>/dav/%E8%AF%BB%E4%B9%A6%E7%AC%94%E8%AE%B0&amp;%E6%91%98%E5%BD%95.pdf</D:href><D:propstat><D:prop><D:resourcetype></D:resourcetype>"
        + "<D:displayname>读书笔记&amp;摘录.pdf</D:displayname><D:getcontentlength>12345</D:getcontentlength><D:getlastmodified>Sat, 06 Jan 2024 01:02:03 GMT</D:getlastmodified>"
        + "<D:getcontenttype>application/pdf</D:getcontenttype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"
        + "</D:multistatus>";

    static RemoteFs.Entry find(List<RemoteFs.Entry> l, String name) { for (RemoteFs.Entry e : l) if (e.name.equals(name)) return e; return null; }

    public static void main(String[] args) throws Exception {
        MiniHttp.readTimeoutMs = 5000;
        // ---- 纯解析
        List<RemoteFs.Entry> j = WebDav.parse(JIANGUOYUN, "/dav", "/我的坚果云");
        check(j.size() == 2, "jianguoyun: 2 entries (self and .DS_Store skipped): " + j);
        check(j.size() == 2 && j.get(0).dir && j.get(0).name.equals("小说") && j.get(0).path.equals("/我的坚果云/小说"), "jianguoyun: folder first, decoded path");
        RemoteFs.Entry st = find(j, "三体 全集.epub");
        check(st != null && st.size == 2048 && !st.dir && st.mtime == 1704191400000L, "jianguoyun: file size / mtime / space");
        List<RemoteFs.Entry> sy = WebDav.parse(synology(5005), "/home", "/Books");
        check(sy.size() == 2, "synology: absolute + relative hrefs, 404 propstat ignored: " + sy);
        RemoteFs.Entry tj = find(sy, "Tom & Jerry+1.mobi");
        check(tj != null && tj.size == 4096 && tj.path.equals("/Books/Tom & Jerry+1.mobi"), "synology: %26 / %2B / + kept literally");
        check(find(sy, "漫画") != null && find(sy, "漫画").dir, "synology: lp1: prefix collection");
        List<RemoteFs.Entry> nc = WebDav.parse(NEXTCLOUD, "/remote.php/dav/files/alice", "/Books");
        check(nc.size() == 1 && nc.get(0).name.equals("红楼梦 (1).txt") && nc.get(0).size == 777, "nextcloud: lowercase %xx, empty displayname: " + nc);
        List<RemoteFs.Entry> al = WebDav.parse(ALIST, "/dav", "/");
        check(al.size() == 2 && al.get(0).name.equals("百度网盘") && al.get(0).dir, "alist: root lists mounted drive: " + al);
        check(find(al, "读书笔记&摘录.pdf") != null && find(al, "读书笔记&摘录.pdf").size == 12345, "alist: &amp; in href");
        check(WebDav.parse("<html>nope</html>", "/", "/").isEmpty(), "garbage: nothing");

        // ---- 编码
        String enc = MiniHttp.encodePath("/dav/我的 书/a+b&c#1.epub");
        check(enc.equals("/dav/%E6%88%91%E7%9A%84%20%E4%B9%A6/a+b&c%231.epub"), "encodePath: " + enc);
        check(MiniHttp.decodePath(enc).equals("/dav/我的 书/a+b&c#1.epub"), "decodePath round trip");
        check(MiniHttp.decodePath("/a/%C8%FD%CC%E5.txt").equals("/a/三体.txt"), "decodePath: GBK fallback");
        check(MiniHttp.encodePath("/x%20y").equals("/x%20y"), "encodePath keeps %XX");
        check(MiniHttp.base64("Aladdin:open sesame".getBytes()).equals("QWxhZGRpbjpvcGVuIHNlc2FtZQ=="), "base64");

        // ---- 假服务器：Basic、列目录、下载
        Fake f = new Fake();
        String base = "http://127.0.0.1:" + f.port() + "/dav/";
        f.user = "reader@example.com"; f.pass = "app-pass 1";
        f.props.put("/dav/", JIANGUOYUN.replace("/dav/%E6%88%91%E7%9A%84%E5%9D%9A%E6%9E%9C%E4%BA%91/", "/dav/").replace("/dav/%E6%88%91%E7%9A%84%E5%9D%9A%E6%9E%9C%E4%BA%91", "/dav"));
        f.props.put("/dav/%E6%88%91%E7%9A%84%E5%9D%9A%E6%9E%9C%E4%BA%91/", JIANGUOYUN);
        byte[] small = "PK fake epub 三体".getBytes("UTF-8");
        f.files.put("/dav/我的坚果云/三体 全集.epub", small);
        WebDav dav = new WebDav(base, f.user, f.pass);
        List<RemoteFs.Entry> root = dav.list("/");
        check(root.size() == 2 && find(root, "三体 全集.epub") != null, "basic auth list root: " + root);
        List<RemoteFs.Entry> sub = dav.list("/我的坚果云");
        check(sub.size() == 2, "list chinese folder (request path percent-encoded)");
        RemoteFs.Stream s = dav.open("/我的坚果云/三体 全集.epub", 0);
        byte[] got = MiniHttp.readAll(s.in, 1 << 20); s.close();
        check(java.util.Arrays.equals(got, small) && s.total == small.length, "GET chinese + space name");
        s = dav.open("/我的坚果云/三体 全集.epub", 5);
        got = MiniHttp.readAll(s.in, 1 << 20); s.close();
        check(s.offset == 5 && got.length == small.length - 5 && "bytes=5-".equals(f.lastRange), "GET Range resumes at offset");
        s = dav.open("/我的坚果云/三体 全集.epub", small.length);
        check(s.offset == small.length && s.total == small.length && MiniHttp.readAll(s.in, 10).length == 0, "416 = already complete");
        s.close();
        boolean authFail = false;
        try { new WebDav(base, f.user, "wrong").list("/"); } catch (MiniHttp.AuthException e) { authFail = true; }
        check(authFail, "basic: wrong password -> AuthException");
        boolean noAcct = false;
        try { new WebDav(base, "", "").list("/"); } catch (MiniHttp.AuthException e) { noAcct = true; }
        check(noAcct, "no account on a protected server -> AuthException");
        boolean nf = false;
        try { dav.list("/没有"); } catch (java.io.IOException e) { nf = e.getMessage().contains("404"); }
        check(nf, "missing folder -> 404 message");

        // ---- Digest + chunked
        f.digest = true; f.chunked = true;
        List<RemoteFs.Entry> d2 = new WebDav(base, f.user, f.pass).list("/我的坚果云");
        check(d2.size() == 2, "digest (qop=auth) + chunked PROPFIND");
        authFail = false;
        try { new WebDav(base, f.user, "nope").list("/"); } catch (MiniHttp.AuthException e) { authFail = true; }
        check(authFail, "digest: wrong password -> AuthException (no endless retry)");
        f.digest = false; f.chunked = false;

        // ---- 大文件 + 断线续传（下载队列）
        byte[] big = new byte[20 << 20];
        new Random(42).nextBytes(big);
        f.files.put("/dav/我的坚果云/大书.pdf", big);
        File tmp = java.nio.file.Files.createTempDirectory("vdq").toFile();
        final File books = new File(tmp, "Books"), state = new File(tmp, "state");
        final String fu = f.user, fp = f.pass;
        final String[] finishedTitle = { null };
        final int[] changes = { 0 };
        DlQueue.RETRY_MS = 100;
        DlQueue.Env env = new DlQueue.Env() {
            public RemoteFs fs(String src) { return new WebDav(base, fu, fp); }
            public File target(DlQueue.Task t) { return new File(books, t.name); }
            public String finished(DlQueue.Task t, File out) { finishedTitle[0] = "《" + t.name + "》"; return "大书"; }
            public void changed() { changes[0]++; }
        };
        DlQueue q = new DlQueue(state, new File(books, ".vddl"), env);
        f.dropAfter = 7 << 20;   // 下到 7 MB 断线
        f.rangeGets = 0;
        DlQueue.Task t = q.add("acct1", "/我的坚果云/大书.pdf", "大书.pdf", big.length);
        check(q.add("acct1", "/我的坚果云/大书.pdf", "大书.pdf", big.length) == t, "same file not queued twice");
        for (int i = 0; i < 300 && t.state != DlQueue.DONE && t.state != DlQueue.FAIL; i++) Thread.sleep(100);
        File out = new File(books, "大书.pdf");
        check(t.state == DlQueue.DONE, "queue: done after a dropped connection (" + t.err + ")");
        check(f.rangeGets >= 1 && t.tries == 1, "queue: retried once with Range (rangeGets=" + f.rangeGets + ", tries=" + t.tries + ")");
        check(out.isFile() && java.util.Arrays.equals(java.nio.file.Files.readAllBytes(out.toPath()), big), "queue: 20 MB file identical after resume");
        check("大书".equals(t.title) && finishedTitle[0] != null, "queue: finished callback gives the book title");
        check(!new File(books, ".vddl/" + t.id + ".part").exists(), "queue: no .part left");
        check(changes[0] > 0, "queue: UI notified");

        // 进程“重启”：任务存盘后由新的 DlQueue 接着下
        f.dropAfter = 3 << 20;
        DlQueue.AUTO_TRIES = 1;
        f.files.put("/dav/我的坚果云/b.epub", big);
        DlQueue.Task t2 = q.add("acct1", "/我的坚果云/b.epub", "b.epub", big.length);
        for (int i = 0; i < 300 && t2.state != DlQueue.FAIL && t2.state != DlQueue.DONE; i++) Thread.sleep(50);
        check(t2.state == DlQueue.FAIL && new File(books, ".vddl/" + t2.id + ".part").length() == (3 << 20), "one try only: failed, 3 MB part kept");
        DlQueue q2 = new DlQueue(state, new File(books, ".vddl"), env);
        DlQueue.Task again = null;
        for (DlQueue.Task x : q2.snapshot()) if (x.id.equals(t2.id)) again = x;
        check(again != null && again.state == DlQueue.FAIL && again.err.length() > 0, "queue persisted with the error");
        f.rangeGets = 0;
        q2.retry(t2.id);
        for (int i = 0; i < 300 && again.state != DlQueue.DONE && again.state != DlQueue.FAIL; i++) Thread.sleep(50);
        check(again.state == DlQueue.DONE && f.rangeGets == 1 && "bytes=3145728-".equals(f.lastRange), "after restart: resumed from 3 MB (" + f.lastRange + ")");
        check(java.util.Arrays.equals(java.nio.file.Files.readAllBytes(new File(books, "b.epub").toPath()), big), "after restart: file identical");

        // 取消
        DlQueue.AUTO_TRIES = 3;
        f.files.put("/dav/c.txt", big);
        final java.util.concurrent.CountDownLatch slow = new java.util.concurrent.CountDownLatch(1);
        DlQueue.Task t3 = q2.add("acct1", "/c.txt", "c.txt", big.length);
        q2.remove(t3.id);
        for (int i = 0; i < 100 && q2.snapshot().contains(t3); i++) Thread.sleep(50);
        check(!q2.snapshot().contains(t3) && !new File(books, "c.txt").exists(), "cancel: task gone, no file");
        q2.clearFinished();
        check(q2.snapshot().isEmpty(), "clear finished");

        // ---- 链接下载：文件名、回环地址拦截
        check("三体.epub".equals(ImportSources.nameFrom("attachment; filename*=UTF-8''%E4%B8%89%E4%BD%93.epub", "http://x/y")), "Content-Disposition filename*");
        check("a b.txt".equals(ImportSources.nameFrom(null, "https://h/p/a%20b.txt?sig=1")), "name from url path");
        check("https://pan.example.com/s/1a?pwd=x".equals(ImportSources.findUrl("链接：https://pan.example.com/s/1a?pwd=x 提取码 x")), "findUrl in share text");
        boolean blocked = false;
        try { ImportSources.Url.check("http://127.0.0.1:" + f.port() + "/x"); } catch (java.io.IOException e) { blocked = true; }
        check(blocked, "url download: loopback blocked");

        System.out.println(fails == 0 ? "WebDavTest: all ok" : "WebDavTest: " + fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
