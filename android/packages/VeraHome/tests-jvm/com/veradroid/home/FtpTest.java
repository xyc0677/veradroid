package com.veradroid.home;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 批 A：Ftp 客户端 + RemoteAccounts（密码加密存、删除）。本地假 FTP 服务器两种脾气：
 *  新式（FEAT 有 UTF8、MLST，EPSV）和老式（不认 FEAT / EPSV，PASV 回 0,0,0,0 内网地址，LIST 是 GBK，Unix + Windows 两种行）。
 *  REST 续传、SIZE、550、错密码 530。tests/import-test.sh 跑。
 */
public class FtpTest {
    static int fails;
    static void check(boolean ok, String what) { System.out.println((ok ? "ok   " : "FAIL ") + what); if (!ok) fails++; }

    static final class Fake implements Runnable {
        final ServerSocket ss;
        final boolean modern;
        final Map<String, byte[]> files = new HashMap<String, byte[]>();
        int rests;
        Fake(boolean modern) throws Exception { this.modern = modern; ss = new ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")); Thread t = new Thread(this); t.setDaemon(true); t.start(); }
        int port() { return ss.getLocalPort(); }
        public void run() {
            while (true) {
                try { final Socket s = ss.accept(); Thread t = new Thread(new Runnable() { public void run() { try { session(s); } catch (Exception e) { } finally { try { s.close(); } catch (Exception e) { } } } }); t.setDaemon(true); t.start(); }
                catch (Exception e) { return; }
            }
        }
        void session(Socket s) throws Exception {
            String cs = modern ? "UTF-8" : "GBK";
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), cs));
            OutputStream o = s.getOutputStream();
            say(o, "220 fake ftp", cs);
            ServerSocket pasv = null;
            String cwd = "/", user = null;
            long rest = 0;
            for (String l; (l = in.readLine()) != null; ) {
                String c = l.contains(" ") ? l.substring(0, l.indexOf(' ')).toUpperCase() : l.toUpperCase();
                String arg = l.contains(" ") ? l.substring(l.indexOf(' ') + 1) : "";
                if (c.equals("USER")) { user = arg; say(o, "331 pass", cs); }
                else if (c.equals("PASS")) say(o, "kindle".equals(user) && "pw".equals(arg) ? "230 ok" : "530 Login incorrect.", cs);
                else if (c.equals("FEAT")) { if (modern) say(o, "211-Features:\r\n UTF8\r\n MLST type*;size*;modify*;\r\n SIZE\r\n REST STREAM\r\n211 End", cs); else say(o, "500 unknown", cs); }
                else if (c.equals("OPTS")) say(o, "200 utf8 on", cs);
                else if (c.equals("TYPE")) say(o, "200 binary", cs);
                else if (c.equals("EPSV")) {
                    if (!modern) { say(o, "500 no", cs); continue; }
                    pasv = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
                    say(o, "229 Entering Extended Passive Mode (|||" + pasv.getLocalPort() + "|)", cs);
                } else if (c.equals("PASV")) {
                    pasv = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
                    int p = pasv.getLocalPort();
                    say(o, "227 Entering Passive Mode (0,0,0,0," + (p >> 8) + "," + (p & 255) + ").", cs);   // 路由器常见：回 0.0.0.0
                } else if (c.equals("MLSD")) {
                    if (!modern) { say(o, "500 no", cs); if (pasv != null) pasv.close(); continue; }
                    String dir = arg.length() > 0 ? arg : cwd;
                    if (!dir.equals("/") && !dir.equals("/书库")) { say(o, "550 no such dir", cs); pasv.close(); continue; }
                    say(o, "150 here", cs);
                    Socket d = pasv.accept(); pasv.close();
                    OutputStream dout = d.getOutputStream();
                    String body = dir.equals("/")
                        ? "type=cdir;modify=20240101000000; .\r\ntype=dir;modify=20240101000000; 书库\r\ntype=file;size=5;modify=20240102030405; readme.txt\r\n"
                        : "type=pdir; ..\r\ntype=file;size=" + files.get("/书库/围城 钱钟书.epub").length + ";modify=20240102030405; 围城 钱钟书.epub\r\ntype=file;size=1; .hidden\r\n";
                    dout.write(body.getBytes(cs)); d.close();
                    say(o, "226 done", cs);
                } else if (c.equals("CWD")) {
                    if (arg.equals("/") || arg.equals("/书库")) { cwd = arg; say(o, "250 ok", cs); } else say(o, "550 no", cs);
                } else if (c.equals("LIST")) {
                    say(o, "150 here", cs);
                    Socket d = pasv.accept(); pasv.close();
                    String body = cwd.equals("/")
                        ? "total 8\r\ndrwxr-xr-x    2 0        0            4096 Jan 01  2024 书库\r\n-rw-r--r--    1 0        0               5 Mar 05 12:30 read me.txt\r\nlrwxrwxrwx    1 0  0  9 Jan 01  2024 link -> 书库\r\n"
                        : "01-02-24  03:04PM       <DIR>          漫画\r\n01-02-24  03:04PM                " + files.get("/书库/围城 钱钟书.epub").length + " 围城 钱钟书.epub\r\n";
                    d.getOutputStream().write(body.getBytes(cs)); d.close();
                    say(o, "226 done", cs);
                } else if (c.equals("SIZE")) {
                    byte[] f = files.get(arg);
                    say(o, f == null ? "550 no" : "213 " + f.length, cs);
                } else if (c.equals("REST")) { rest = Long.parseLong(arg); rests++; say(o, "350 rest ok", cs); }
                else if (c.equals("RETR")) {
                    byte[] f = files.get(arg);
                    if (f == null) { say(o, "550 no such file", cs); pasv.close(); continue; }
                    say(o, "150 sending", cs);
                    Socket d = pasv.accept(); pasv.close();
                    d.getOutputStream().write(f, (int) rest, (int) (f.length - rest)); d.close();
                    rest = 0;
                    say(o, "226 done", cs);
                } else if (c.equals("QUIT")) { say(o, "221 bye", cs); return; }
                else say(o, "502 not implemented", cs);
            }
        }
        static void say(OutputStream o, String s, String cs) throws Exception { o.write((s + "\r\n").getBytes(cs)); o.flush(); }
    }

    static RemoteFs.Entry find(List<RemoteFs.Entry> l, String name) { for (RemoteFs.Entry e : l) if (e.name.equals(name)) return e; return null; }

    public static void main(String[] args) throws Exception {
        MiniHttp.readTimeoutMs = 5000;
        // ---- 行解析
        RemoteFs.Entry u = Ftp.parseList("-rw-r--r--   1 user  group   123456 Dec 31  2023 My Book (2).epub", "/a");
        check(u != null && !u.dir && u.size == 123456 && u.name.equals("My Book (2).epub") && u.path.equals("/a/My Book (2).epub"), "unix LIST line with spaces");
        RemoteFs.Entry d = Ftp.parseList("drwxr-xr-x 3 1000 1000 4096 Jan  5 09:07 小说", "/");
        check(d != null && d.dir && d.size == -1 && d.path.equals("/小说"), "unix dir line (time, no year)");
        RemoteFs.Entry w = Ftp.parseList("12-25-23  11:00AM       <DIR>          My Documents", "/");
        check(w != null && w.dir && w.name.equals("My Documents"), "windows <DIR> line");
        RemoteFs.Entry w2 = Ftp.parseList("12-25-23  11:00AM            2048 a b.pdf", "/x");
        check(w2 != null && !w2.dir && w2.size == 2048 && w2.name.equals("a b.pdf"), "windows file line");
        check(Ftp.parseList("total 12", "/") == null, "total line skipped");
        RemoteFs.Entry ln = Ftp.parseList("lrwxrwxrwx 1 0 0 11 Jan 01  2024 b.epub -> ../x/b.epub", "/");
        check(ln != null && !ln.dir && ln.name.equals("b.epub"), "symlink to a file");
        RemoteFs.Entry m = Ftp.parseMlsd("type=file;size=42;modify=20240102030405; 三体.epub", "/");
        check(m != null && m.size == 42 && m.mtime == 1704164645000L && m.name.equals("三体.epub"), "MLSD line");
        check(Ftp.parseMlsd("type=cdir; .", "/") == null, "MLSD cdir skipped");
        int[] pv = Ftp.parsePasv("227 Entering Passive Mode (192,168,1,1,195,80).");
        check(pv != null && pv[4] * 256 + pv[5] == 50000, "PASV reply");
        check(Ftp.startPath("ftp://h:2121/书/").equals("/书") && Ftp.startPath("ftp://h").equals("/"), "start path from url");
        Ftp hp = new Ftp("ftp://user@[::1]:2121/x", "", "", "auto");
        check(hp.host.equals("::1") && hp.port == 2121 && hp.user.equals("anonymous"), "host / port / anonymous");

        byte[] book = new byte[3 << 20];
        new Random(7).nextBytes(book);
        for (int mode = 0; mode < 2; mode++) {
            boolean modern = mode == 0;
            String tag = modern ? "modern: " : "legacy: ";
            Fake f = new Fake(modern);
            f.files.put("/书库/围城 钱钟书.epub", book);
            String url = "ftp://127.0.0.1:" + f.port() + "/";
            Ftp ftp = new Ftp(url, "kindle", "pw", "auto");
            List<RemoteFs.Entry> root = ftp.list("/");
            check(find(root, "书库") != null && find(root, "书库").dir, tag + "root has the chinese folder " + root);
            check(root.size() == (modern ? 2 : 3), tag + "entries (cdir dropped / total dropped)");
            List<RemoteFs.Entry> sub = ftp.list("/书库");
            RemoteFs.Entry e = find(sub, "围城 钱钟书.epub");
            check(e != null && e.size == book.length, tag + "file listed with size: " + sub);
            RemoteFs.Stream s = ftp.open("/书库/围城 钱钟书.epub", 0);
            byte[] got = MiniHttp.readAll(s.in, 8 << 20); s.close();
            check(java.util.Arrays.equals(got, book) && s.total == book.length, tag + "RETR whole file (" + got.length + ")");
            s = ftp.open("/书库/围城 钱钟书.epub", 1000);
            got = MiniHttp.readAll(s.in, 8 << 20); s.close();
            check(s.offset == 1000 && got.length == book.length - 1000 && f.rests == 1, tag + "REST resume");
            boolean nf = false;
            try { ftp.open("/书库/没有.epub", 0); } catch (java.io.IOException x) { nf = true; }
            check(nf, tag + "missing file -> error");
            check(ftp.list("/书库").size() == sub.size(), tag + "reconnects after an error");
            ftp.close();
            boolean bad = false;
            try { new Ftp(url, "kindle", "nope", "auto").list("/"); } catch (MiniHttp.AuthException x) { bad = true; }
            check(bad, tag + "530 -> AuthException");

            // 走下载队列
            File tmp = java.nio.file.Files.createTempDirectory("vdftp").toFile();
            final File books = new File(tmp, "Books");
            final String fu = url;
            DlQueue q = new DlQueue(new File(tmp, "st"), new File(books, ".vddl"), new DlQueue.Env() {
                public RemoteFs fs(String src) { return new Ftp(fu, "kindle", "pw", "auto"); }
                public File target(DlQueue.Task t) { return new File(books, t.name); }
                public String finished(DlQueue.Task t, File out) { return ""; }
                public void changed() { }
            });
            DlQueue.Task t = q.add("ftp1", "/书库/围城 钱钟书.epub", "围城 钱钟书.epub", -1);
            for (int i = 0; i < 200 && t.state != DlQueue.DONE && t.state != DlQueue.FAIL; i++) Thread.sleep(50);
            check(t.state == DlQueue.DONE && java.util.Arrays.equals(java.nio.file.Files.readAllBytes(new File(books, "围城 钱钟书.epub").toPath()), book), tag + "queue download via FTP (" + t.err + ")");
        }

        // ---- 账号：密码加密、600、删除
        File dir = new File(java.nio.file.Files.createTempDirectory("vdacc").toFile(), "remote");
        RemoteAccounts ra = new RemoteAccounts(dir);
        RemoteAccounts.Account a = new RemoteAccounts.Account();
        a.type = RemoteAccounts.WEBDAV; a.name = "坚果云\t测试"; a.url = "https://dav.jianguoyun.com/dav/"; a.user = "me@example.com"; a.pass = "secret-应用密码";
        String id = ra.save(a);
        RemoteAccounts.Account b = new RemoteAccounts.Account();
        b.type = RemoteAccounts.FTP; b.url = "ftp://192.168.1.1/"; b.enc = "gbk";
        String id2 = ra.save(b);
        String raw = new String(java.nio.file.Files.readAllBytes(new File(dir, "accounts.txt").toPath()), "UTF-8");
        check(!raw.contains("secret") && raw.contains("g1:"), "password not stored in plain text");
        check(new RemoteAccounts(dir).get(id).pass.equals("secret-应用密码") && new RemoteAccounts(dir).get(id).name.equals("坚果云\t测试"), "password decrypts; tab in name survives");
        check(new RemoteAccounts(dir).get(id2).enc.equals("gbk") && new RemoteAccounts(dir).get(id2).pass.equals(""), "ftp account, empty password");
        java.util.Set<java.nio.file.attribute.PosixFilePermission> perm = java.nio.file.Files.getPosixFilePermissions(new File(dir, "accounts.txt").toPath());
        java.util.Set<java.nio.file.attribute.PosixFilePermission> kp = java.nio.file.Files.getPosixFilePermissions(new File(dir, "key").toPath());
        java.util.Set<java.nio.file.attribute.PosixFilePermission> dp = java.nio.file.Files.getPosixFilePermissions(dir.toPath());
        check(java.nio.file.attribute.PosixFilePermissions.toString(perm).equals("rw-------") && java.nio.file.attribute.PosixFilePermissions.toString(kp).equals("rw-------")
            && java.nio.file.attribute.PosixFilePermissions.toString(dp).equals("rwx------"), "files 600, dir 700: " + perm + " " + kp + " " + dp);
        new File(dir, "key").delete();
        check(new RemoteAccounts(dir).get(id).pass.equals(""), "without the key file the password is unreadable");
        a.id = id; a.pass = "new"; ra.save(a);
        check(ra.all().size() == 2 && ra.get(id).pass.equals("new"), "edit replaces in place");
        ra.delete(id);
        check(ra.all().size() == 1 && ra.get(id) == null, "delete one");
        ra.delete(id2);
        check(!new File(dir, "accounts.txt").exists() && !new File(dir, "key").exists(), "delete all: file and key removed");
        check(RemoteAccounts.normalizeUrl("webdav", "nas:5005").equals("http://nas:5005") && RemoteAccounts.normalizeUrl("ftp", "1.2.3.4").equals("ftp://1.2.3.4"), "url normalize");

        System.out.println(fails == 0 ? "FtpTest: all ok" : "FtpTest: " + fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
