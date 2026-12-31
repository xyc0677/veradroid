package com.veradroid.home;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * FTP 客户端（批 A）：被动模式（EPSV，不行再 PASV），MLSD 优先、LIST 兜底（Unix / Windows 两种格式），REST + RETR 续传。
 * 文件名编码：服务器说支持 UTF8 就用 UTF-8（并发 OPTS UTF8 ON），否则按账号设置（自动 = GBK，路由器 / 老 Windows 常见）。
 * 路由器 U 盘、手机上的 FTP 服务器、群晖都能用。只读：不上传、不删。纯 Java。
 * 一个 Ftp 对象一条控制连接，方法都加锁（下载队列和浏览页不共用对象）。
 */
final class Ftp implements RemoteFs {
    final String host;
    final int port;
    final String user, pass;
    String encoding;            // "utf-8" / "gbk" / "auto"
    String charset = "UTF-8";
    private Socket ctl;
    private BufferedReader rd;
    private OutputStream wr;
    private boolean mlsd = true, epsv = true;
    private String lastReply = "";

    Ftp(String url, String user, String pass, String encoding) {
        String u = url.trim();
        if (u.toLowerCase(Locale.US).startsWith("ftp://")) u = u.substring(6);
        int sl = u.indexOf('/');
        if (sl >= 0) u = u.substring(0, sl);
        int at = u.lastIndexOf('@');
        if (at >= 0) u = u.substring(at + 1);
        int c = u.lastIndexOf(':');
        int p = 21;
        if (c > 0 && u.indexOf(']') < c) { try { p = Integer.parseInt(u.substring(c + 1)); } catch (Exception ignored) { } u = u.substring(0, c); }
        if (u.startsWith("[") && u.endsWith("]")) u = u.substring(1, u.length() - 1);
        host = u; port = p;
        this.user = user == null || user.length() == 0 ? "anonymous" : user;
        this.pass = user == null || user.length() == 0 ? "veradroid@" : (pass == null ? "" : pass);
        this.encoding = encoding == null ? "auto" : encoding;
    }

    /** 账号地址里写的起始目录（ftp://host/书/ → /书），没有就是 /。 */
    static String startPath(String url) {
        String u = url.trim();
        if (u.toLowerCase(Locale.US).startsWith("ftp://")) u = u.substring(6);
        int sl = u.indexOf('/');
        return sl < 0 ? "/" : RemoteFs.Paths.norm(MiniHttp.decodePath(u.substring(sl)));
    }

    // ------------------------------------------------------------------ 控制连接

    private synchronized void connect() throws IOException {
        if (ctl != null && !ctl.isClosed()) return;
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), MiniHttp.connectTimeoutMs);
        s.setSoTimeout(MiniHttp.readTimeoutMs);
        ctl = s;
        wr = s.getOutputStream();
        rd = new BufferedReader(new InputStreamReader(s.getInputStream(), "ISO-8859-1"));
        expect(reply(), 2, "FTP 服务器没有回应");
        int r = cmd("USER " + user);
        if (r == 331 || r == 332) r = cmd("PASS " + pass);
        if (r == 530) { close(); throw new MiniHttp.AuthException("用户名或密码不对"); }
        expect(r, 2, "登录失败");
        boolean utf = false;
        if (cmd("FEAT") / 100 == 2) {
            String f = lastReply.toUpperCase(Locale.US);
            utf = f.contains("UTF8");
            mlsd = f.contains("MLST");
        }
        if ("utf-8".equals(encoding)) utf = true;
        if ("gbk".equals(encoding)) utf = false;
        if (utf) { cmd("OPTS UTF8 ON"); charset = "UTF-8"; } else charset = "auto".equals(encoding) ? "GBK" : encoding.toUpperCase(Locale.US);
        expect(cmd("TYPE I"), 2, "TYPE I 失败");
    }

    private void expect(int code, int cls, String why) throws IOException {
        if (code / 100 != cls) throw new IOException(why + "：" + lastReply.trim());
    }

    /** 发命令（文件名按 charset 编码），读回复码。 */
    private int cmd(String c) throws IOException {
        // 控制连接按 ISO-8859-1 读写：先把命令按 charset 变成字节，再一字节一字符送出去
        byte[] b = (c + "\r\n").getBytes(charset);
        wr.write(b);
        wr.flush();
        return reply();
    }

    private int reply() throws IOException {
        String l = rd.readLine();
        if (l == null) throw new IOException("FTP 连接断了");
        StringBuilder all = new StringBuilder(l).append('\n');
        if (l.length() >= 4 && l.charAt(3) == '-') {
            String end = l.substring(0, 3) + " ";
            while ((l = rd.readLine()) != null) { all.append(l).append('\n'); if (l.startsWith(end)) break; }
        }
        lastReply = all.toString();
        try { return Integer.parseInt(lastReply.substring(0, 3)); } catch (Exception e) { throw new IOException("FTP 回复不对：" + lastReply); }
    }

    private Socket data() throws IOException {
        if (epsv) {
            int r = cmd("EPSV");
            if (r == 229) {
                int a = lastReply.indexOf("(|||"), b = a < 0 ? -1 : lastReply.indexOf('|', a + 4);
                if (a >= 0 && b > a) {
                    int p = Integer.parseInt(lastReply.substring(a + 4, b));
                    return open(host, p);
                }
            }
            epsv = false;
        }
        expect(cmd("PASV"), 2, "被动模式失败");
        int[] hp = parsePasv(lastReply);
        if (hp == null) throw new IOException("被动模式回复看不懂：" + lastReply.trim());
        // 很多路由器 / NAT 后面的服务器回的是内网地址或 0.0.0.0：一律连控制连接的那台主机
        return open(host, hp[4] * 256 + hp[5]);
    }

    static int[] parsePasv(String r) {
        int a = r.indexOf('('), b = r.indexOf(')', a + 1);
        String s = a >= 0 && b > a ? r.substring(a + 1, b) : r.replaceAll("^\\d{3}[^\\d]*", "");
        String[] p = s.trim().split(",");
        if (p.length < 6) return null;
        int[] v = new int[6];
        try { for (int i = 0; i < 6; i++) v[i] = Integer.parseInt(p[i].trim().replaceAll("\\D.*$", "")); } catch (Exception e) { return null; }
        return v;
    }

    private Socket open(String h, int p) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(h, p), MiniHttp.connectTimeoutMs);
        s.setSoTimeout(MiniHttp.readTimeoutMs);
        return s;
    }

    private String wire(String path) { return path; }

    // ------------------------------------------------------------------ RemoteFs

    @Override public synchronized List<Entry> list(String path) throws IOException {
        try { return list0(path); } catch (IOException e) { close(); throw e; }   // 出错后控制连接的状态说不清：断开，下次重连
    }

    private List<Entry> list0(String path) throws IOException {
        connect();
        String p = RemoteFs.Paths.norm(path);
        List<Entry> out = new ArrayList<Entry>();
        if (mlsd) {
            Socket d = data();
            int r = cmd("MLSD " + wire(p));
            if (r / 100 == 1) {
                for (String l : lines(d)) { Entry e = parseMlsd(l, p); if (e != null) out.add(e); }
                expect(reply(), 2, "列目录失败");
                WebDav.sort(out);
                return out;
            }
            try { d.close(); } catch (Exception ignored) { }
            if (r == 550) throw new IOException("找不到这个文件夹");
            mlsd = false;
        }
        Socket d = data();
        // LIST 不认带空格的路径的服务器不少：先 CWD 再 LIST
        int cw = cmd("CWD " + wire(p));
        if (cw / 100 != 2) { try { d.close(); } catch (Exception ignored) { } throw new IOException("找不到这个文件夹：" + lastReply.trim()); }
        int r = cmd("LIST");
        if (r / 100 != 1) { try { d.close(); } catch (Exception ignored) { } throw new IOException("列目录失败：" + lastReply.trim()); }
        for (String l : lines(d)) { Entry e = parseList(l, p); if (e != null) out.add(e); }
        expect(reply(), 2, "列目录失败");
        WebDav.sort(out);
        return out;
    }

    private List<String> lines(Socket d) throws IOException {
        List<String> l = new ArrayList<String>();
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(d.getInputStream(), charset));
            for (String s; (s = br.readLine()) != null; ) if (s.trim().length() > 0) l.add(s);
        } finally { try { d.close(); } catch (Exception ignored) { } }
        return l;
    }

    @Override public synchronized Stream open(String path, long offset) throws IOException {
        try { return open0(path, offset); } catch (IOException e) { close(); throw e; }
    }

    private Stream open0(String path, long offset) throws IOException {
        connect();
        String p = RemoteFs.Paths.norm(path);
        long total = -1;
        if (cmd("SIZE " + wire(p)) == 213) try { total = Long.parseLong(lastReply.substring(4).trim()); } catch (Exception ignored) { }
        if (total >= 0 && offset >= total && offset > 0) {
            Stream s = new Stream(); s.in = new java.io.ByteArrayInputStream(new byte[0]); s.offset = offset; s.total = total; return s;
        }
        final Socket d = data();
        long at = 0;
        if (offset > 0 && cmd("REST " + offset) == 350) at = offset;
        int r = cmd("RETR " + wire(p));
        if (r / 100 != 1) { try { d.close(); } catch (Exception ignored) { } throw new IOException(r == 550 ? "文件不在了或没有权限" : "下载失败：" + lastReply.trim()); }
        Stream s = new Stream();
        s.in = d.getInputStream();
        s.offset = at;
        s.total = total;
        s.closer = new Runnable() { @Override public void run() {
            try { d.close(); } catch (Exception ignored) { }
            try { reply(); } catch (Exception e) { close(); }   // 226 / 426（中途取消）
        } };
        return s;
    }

    @Override public synchronized void close() {
        try { if (ctl != null && !ctl.isClosed()) { wr.write("QUIT\r\n".getBytes("ISO-8859-1")); wr.flush(); } } catch (Exception ignored) { }
        try { if (ctl != null) ctl.close(); } catch (Exception ignored) { }
        ctl = null;
    }

    // ------------------------------------------------------------------ 目录行解析

    /** MLSD 一行：type=file;size=123;modify=20240101120000; 名字 */
    static Entry parseMlsd(String l, String dir) {
        int sp = l.indexOf(' ');
        if (sp < 0) return null;
        String facts = l.substring(0, sp), name = l.substring(sp + 1);
        if (name.equals(".") || name.equals("..")) return null;
        Entry e = new Entry();
        e.name = name;
        e.path = RemoteFs.Paths.child(dir, name);
        for (String f : facts.split(";")) {
            int eq = f.indexOf('=');
            if (eq < 0) continue;
            String k = f.substring(0, eq).toLowerCase(Locale.US), v = f.substring(eq + 1);
            if (k.equals("type")) {
                String t = v.toLowerCase(Locale.US);
                if (t.equals("cdir") || t.equals("pdir")) return null;
                e.dir = t.equals("dir");
            } else if (k.equals("size")) try { e.size = Long.parseLong(v); } catch (Exception ignored) { }
            else if (k.equals("modify") && v.length() >= 14) {
                Calendar c = Calendar.getInstance(TimeZone.getTimeZone("GMT"));
                try {
                    c.set(Integer.parseInt(v.substring(0, 4)), Integer.parseInt(v.substring(4, 6)) - 1, Integer.parseInt(v.substring(6, 8)),
                        Integer.parseInt(v.substring(8, 10)), Integer.parseInt(v.substring(10, 12)), Integer.parseInt(v.substring(12, 14)));
                    c.set(Calendar.MILLISECOND, 0);
                    e.mtime = c.getTimeInMillis();
                } catch (Exception ignored) { }
            }
        }
        if (name.startsWith(".") && !e.dir) return null;
        return e;
    }

    private static final String[] MON = { "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec" };

    /**
     * LIST 一行。Unix：drwxr-xr-x 1 owner group 4096 Jan  1 12:00 名字（名字里可以有空格；符号链接去掉“ -> 目标”）；
     * Windows / IIS：01-02-24  03:04PM  <DIR>  名字 或 01-02-24  03:04PM  12345 名字。
     */
    static Entry parseList(String l, String dir) {
        if (l.startsWith("total ")) return null;
        Entry e = new Entry();
        java.util.regex.Matcher w = java.util.regex.Pattern.compile("^(\\d{2})-(\\d{2})-(\\d{2,4})\\s+(\\d{1,2}):(\\d{2})(AM|PM)?\\s+(<DIR>|\\d+)\\s+(.+)$", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(l);
        if (w.find()) {
            e.dir = w.group(7).equalsIgnoreCase("<DIR>");
            if (!e.dir) e.size = Long.parseLong(w.group(7));
            e.name = w.group(8);
        } else {
            java.util.regex.Matcher u = java.util.regex.Pattern.compile(
                "^([\\-dlbcps])[\\-rwxsStTl@+.]{9,10}\\s+\\d+\\s+\\S+\\s+(?:\\S+\\s+)?(\\d+)\\s+(\\w{3})\\s+(\\d{1,2})\\s+(\\d{1,2}:\\d{2}|\\d{4})\\s(.+)$").matcher(l);
            if (!u.find()) return null;
            char t = u.group(1).charAt(0);
            e.dir = t == 'd';
            if (t == 'l') { int ar = u.group(6).indexOf(" -> "); e.name = ar > 0 ? u.group(6).substring(0, ar) : u.group(6); e.dir = !Lib0.looksLikeFile(e.name); }
            else e.name = u.group(6);
            try { e.size = Long.parseLong(u.group(2)); } catch (Exception ignored) { }
            String mon = u.group(3).toLowerCase(Locale.US);
            int mi = -1;
            for (int i = 0; i < 12; i++) if (MON[i].equals(mon)) mi = i;
            if (mi >= 0) {
                Calendar c = Calendar.getInstance();
                int day = Integer.parseInt(u.group(4));
                String ty = u.group(5);
                if (ty.contains(":")) {
                    int year = c.get(Calendar.YEAR);
                    c.set(year, mi, day, Integer.parseInt(ty.substring(0, ty.indexOf(':'))), Integer.parseInt(ty.substring(ty.indexOf(':') + 1)), 0);
                    if (c.getTimeInMillis() > System.currentTimeMillis() + 86400000L) c.add(Calendar.YEAR, -1);   // 不写年份的是最近半年
                } else c.set(Integer.parseInt(ty), mi, day, 0, 0, 0);
                c.set(Calendar.MILLISECOND, 0);
                e.mtime = c.getTimeInMillis();
            }
        }
        if (e.name == null || e.name.equals(".") || e.name.equals("..")) return null;
        if (e.name.startsWith(".") && !e.dir) return null;
        if (e.dir) e.size = -1;
        e.path = RemoteFs.Paths.child(dir, e.name);
        return e;
    }

    /** 符号链接看名字猜是不是文件（有常见扩展名就当文件）。 */
    static final class Lib0 {
        static boolean looksLikeFile(String n) { return RemoteFs.Paths.ext(n).matches("[a-z0-9]{1,5}") && n.indexOf('.') > 0; }
    }

}
