package com.veradroid.home;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Calibre“无线设备连接”的设备端（批 A2，docs/reader-roadmap.md 3.2）。对照 calibre 源码
 * src/calibre/devices/smart_device_app/driver.py（SMART_DEVICE_APP）和 KOReader plugins/calibre.koplugin/wireless.lua 写的：
 * <ul>
 * <li>发现：往 calibre 的 5 个广播端口（54982, 48123, 39001, 44044, 59678）发一个 UDP 包（内容随意），calibre 回
 *     “calibre wireless device client (on 主机名);内容服务器端口,设备连接端口”。</li>
 * <li>连接：设备主动连 calibre 的 TCP 端口（长连接）。每帧 = 十进制长度 + JSON 文本 [opcode, {参数}]，长度从 '[' 算起、按字节。
 *     calibre 发命令，设备回 [0(OK), {...}]（有的命令不回，见 {@link #NO_REPLY}）。</li>
 * <li>收书：SEND_BOOK → 回 OK（可改 lpath）→ calibre 紧接着发 length 字节的原始文件内容（不分帧）。</li>
 * <li>书单：GET_BOOK_COUNT → 回 OK {count, willStream, willScan} → 每本再回一帧完整元数据（不用 calibre 的元数据缓存，简单可靠），
 *     带 _is_read_ / _last_read_date_，calibre 设了“已读”同步列时据此改它那边的列。</li>
 * <li>删书：DELETE_BOOK {lpaths} → 先回一个 OK，再每本回 OK {uuid}。删之前问用户一次（{@link Env#confirmDelete}），不同意就只从
 *     “calibre 管理的书”里拿掉、文件留在书库。</li>
 * <li>密码：calibre 设了密码时 GET_INITIALIZATION_INFO 带 passwordChallenge，设备回 passwordHash = sha1(密码 + challenge) 的十六进制。</li>
 * </ul>
 * 纯 Java，不 import android.*（tests-jvm 里用假 calibre 端跑完整握手 → 发书 → 书单 → 删书）。
 */
final class CalibreLink {
    private CalibreLink() { }

    static final int[] BROADCAST_PORTS = { 54982, 48123, 39001, 44044, 59678 };
    static final int DEFAULT_PORT = 9090;   // calibre“启动无线设备连接”默认端口（可在 calibre 里改）
    static final int PROTOCOL_VERSION = 1;
    static final int MAX_FRAME = 32 << 20;  // SET_LIBRARY_INFO 带全部字段元数据，几百 KB；给足余量又不至于被撑爆内存
    static final int PACKET = 8192;

    // opcodes（driver.py SMART_DEVICE_APP.opcodes）
    static final int OK = 0, SET_CALIBRE_DEVICE_INFO = 1, SET_CALIBRE_DEVICE_NAME = 2, GET_DEVICE_INFORMATION = 3,
        TOTAL_SPACE = 4, FREE_SPACE = 5, GET_BOOK_COUNT = 6, SEND_BOOKLISTS = 7, SEND_BOOK = 8, GET_INITIALIZATION_INFO = 9,
        BOOK_DONE = 11, NOOP = 12, DELETE_BOOK = 13, GET_BOOK_FILE_SEGMENT = 14, GET_BOOK_METADATA = 15,
        SEND_BOOK_METADATA = 16, DISPLAY_MESSAGE = 17, CALIBRE_BUSY = 18, SET_LIBRARY_INFO = 19, ERROR = 20,
        GET_COLLECTIONS = 21, UPDATE_COLLECTIONS = 22;
    /** calibre 发了不等回复的命令（_call_client(..., wait_for_response=False)）：回了反而把后面的帧错开。 */
    static boolean noReply(int op) { return op == SEND_BOOKLISTS || op == SEND_BOOK_METADATA || op == BOOK_DONE; }

    static final int MSG_PASSWORD_ERROR = 1, MSG_UPDATE_NEEDED = 2, MSG_SHOW_TOAST = 3;

    /** 收得下的格式（发给 calibre 的 acceptedExtensions，calibre 按这个顺序挑格式转换 / 发送）。 */
    static final String[] EXTENSIONS = { "epub", "azw3", "mobi", "pdf", "fb2", "txt", "docx", "rtf", "cbz", "odt", "md", "azw", "prc", "umd", "fbz", "htmlz", "html", "zip" };

    // ------------------------------------------------------------------ 发现

    static final class Server {
        String host = "", name = "";
        int port, contentPort;
        @Override public String toString() { return name + " " + host + ":" + port; }
    }

    private static final Pattern REPLY = Pattern.compile("calibre wireless device client \\(on (.*)\\);(\\d*),(\\d+)\\s*$");

    /** 解析 calibre 的广播回复：“calibre wireless device client (on 主机名);内容服务器端口,设备连接端口”。不是就 null。 */
    static Server parseReply(String msg, String host) {
        if (msg == null) return null;
        Matcher m = REPLY.matcher(msg.trim());
        if (!m.find()) return null;
        Server s = new Server();
        s.name = m.group(1);
        s.host = host;
        try { s.contentPort = m.group(2).length() > 0 ? Integer.parseInt(m.group(2)) : 0; s.port = Integer.parseInt(m.group(3)); }
        catch (NumberFormatException e) { return null; }
        return s.port > 0 && s.port < 65536 ? s : null;
    }

    /**
     * 往 targets（一般是 255.255.255.255 和本网段广播地址）的每个广播端口发“hello”，收 waitMs 毫秒内的回复。
     * 同一台电脑回多次只算一个。ports 可换（测试里用本机随机端口）。
     */
    static List<Server> discover(List<InetAddress> targets, int[] ports, int waitMs) throws IOException {
        List<Server> found = new ArrayList<Server>();
        DatagramSocket s = new DatagramSocket();
        try {
            s.setBroadcast(true);
            byte[] hello = "hello".getBytes("UTF-8");
            for (InetAddress a : targets)
                for (int p : ports) {
                    try { s.send(new DatagramPacket(hello, hello.length, a, p)); } catch (IOException ignored) { }
                }
            long end = System.currentTimeMillis() + waitMs;
            byte[] buf = new byte[512];
            while (true) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) break;
                s.setSoTimeout((int) Math.max(1, left));
                DatagramPacket pk = new DatagramPacket(buf, buf.length);
                try { s.receive(pk); } catch (SocketTimeoutException e) { break; }
                Server sv = parseReply(new String(pk.getData(), 0, pk.getLength(), "UTF-8"), pk.getAddress().getHostAddress());
                if (sv == null) continue;
                boolean dup = false;
                for (Server o : found) if (o.host.equals(sv.host) && o.port == sv.port) dup = true;
                if (!dup) found.add(sv);
            }
        } finally { s.close(); }
        return found;
    }

    // ------------------------------------------------------------------ 帧

    /** 写一帧：长度（按 UTF-8 字节，JSON 全是 ASCII）+ [op, arg]。 */
    static void send(OutputStream out, int op, Object arg) throws IOException {
        byte[] b = MiniJson.write(java.util.Arrays.asList(op, arg == null ? new LinkedHashMap<String, Object>() : arg)).getBytes("UTF-8");
        synchronized (out) {
            out.write(String.valueOf(b.length).getBytes("US-ASCII"));
            out.write(b);
            out.flush();
        }
    }

    /** 读一帧，返回 [op, arg]；对方正常关了返回 null。长度不对、超长、不是 JSON 数组都算协议错。 */
    static Object[] read(InputStream in) throws IOException {
        long len = 0;
        int digits = 0;
        while (true) {
            int c = in.read();
            if (c < 0) { if (digits == 0) return null; throw new IOException("连接断了"); }
            if (c == '[') break;
            if (c < '0' || c > '9' || ++digits > 10) throw new IOException("calibre 发来的数据不对（帧长度）");
            len = len * 10 + (c - '0');
        }
        if (len < 2 || len > MAX_FRAME) throw new IOException("calibre 发来的数据不对（帧长度 " + len + "）");
        byte[] b = new byte[(int) len];
        b[0] = '[';
        readFully(in, b, 1, b.length - 1);
        Object v;
        try { v = MiniJson.parse(new String(b, "UTF-8")); } catch (IllegalArgumentException e) { throw new IOException("calibre 发来的数据不对（JSON）"); }
        List<Object> a = MiniJson.arr(v);
        if (a == null || a.size() < 1 || !(a.get(0) instanceof Number)) throw new IOException("calibre 发来的数据不对（不是 [opcode, 参数]）");
        Object arg = a.size() > 1 ? a.get(1) : null;
        return new Object[] { ((Number) a.get(0)).intValue(), MiniJson.obj(arg) != null ? arg : new LinkedHashMap<String, Object>() };
    }

    static void readFully(InputStream in, byte[] b, int off, int n) throws IOException {
        while (n > 0) {
            int r = in.read(b, off, n);
            if (r < 0) throw new IOException("连接断了");
            off += r; n -= r;
        }
    }

    // ------------------------------------------------------------------ 小工具

    /** 书库里的书要让别的阅读 App 也能打开（同 Transfer 的约定：文件夹 777、文件 644）。
     *  App 默认 umask 077，不处理的话 Books/Calibre、Books/新闻 只有我们自己读得了。从 f 往上到 stop（不含）为止。 */
    static void shareTree(File stop, File f) {
        if (f == null) return;
        if (f.isFile()) { f.setReadable(true, false); f.setWritable(true, true); f = f.getParentFile(); }
        String st = null;
        try { st = stop == null ? null : stop.getCanonicalPath(); } catch (IOException e) { st = stop.getAbsolutePath(); }
        for (int n = 0; f != null && n < 8; n++, f = f.getParentFile()) {
            String fp;
            try { fp = f.getCanonicalPath(); } catch (IOException e) { fp = f.getAbsolutePath(); }
            if (st != null && fp.equals(st)) break;
            if (st == null || !fp.startsWith(st + File.separator)) break;
            f.setReadable(true, false); f.setWritable(true, false); f.setExecutable(true, false);
        }
    }

    static String sha1Hex(String s) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-1");
            byte[] h = d.digest(s.getBytes("UTF-8"));
            StringBuilder b = new StringBuilder();
            for (byte x : h) b.append(String.format(Locale.US, "%02x", x & 0xff));
            return b.toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** calibre 回传的 lpath 只能是书库里的相对路径：不许绝对路径、..、反斜杠、盘符、控制字符，扩展名得是我们收的。 */
    static boolean safeLpath(String p, boolean checkExt) {
        if (p == null || p.length() == 0 || p.length() > 400) return false;
        if (p.startsWith("/") || p.indexOf('\\') >= 0 || p.matches("^[A-Za-z]:.*")) return false;
        for (int i = 0; i < p.length(); i++) if (p.charAt(i) < 0x20 || p.charAt(i) == 0x7f) return false;
        for (String c : p.split("/", -1)) if (c.length() == 0 || c.equals(".") || c.equals("..") || c.startsWith(".")) return false;
        if (!checkExt) return true;
        String x = ext(p);
        for (String e : EXTENSIONS) if (e.equals(x)) return true;
        return false;
    }

    static String ext(String p) {
        int s = p.lastIndexOf('/'), d = p.lastIndexOf('.');
        return d > s && d >= 0 ? p.substring(d + 1).toLowerCase(Locale.US) : "";
    }

    static String isoUtc(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'+00:00'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    /** Base64 解码（Android 7.1 没有 java.util.Base64；calibre 的封面缩略图是 [宽, 高, base64 JPEG]）。坏的返回 null。 */
    static byte[] base64(String s) {
        if (s == null) return null;
        ByteArrayOutputStream o = new ByteArrayOutputStream(s.length() * 3 / 4);
        int acc = 0, bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int v;
            if (c >= 'A' && c <= 'Z') v = c - 'A';
            else if (c >= 'a' && c <= 'z') v = c - 'a' + 26;
            else if (c >= '0' && c <= '9') v = c - '0' + 52;
            else if (c == '+' || c == '-') v = 62;
            else if (c == '/' || c == '_') v = 63;
            else if (c == '=' || c == '\n' || c == '\r' || c == ' ') continue;
            else return null;
            acc = (acc << 6) | v; bits += 6;
            if (bits >= 8) { bits -= 8; o.write((acc >> bits) & 0xff); }
        }
        return o.toByteArray();
    }

    // ------------------------------------------------------------------ 本地记录（哪些书是 calibre 发来的、它们的元数据）

    /** calibre 发来的一本书：保留 calibre 的元数据（书名、作者、系列、标签、uuid…），文件在 root/lpath。 */
    static final class Book {
        String lpath = "", uuid = "", title = "", authorSort = "", series = "", lastModified = "", pubdate = "";
        List<String> authors = new ArrayList<String>(), tags = new ArrayList<String>();
        double seriesIndex;
        boolean hasSeriesIndex;
        long size;
        String thumb = "";   // 缩略图文件名（store 目录下 thumbs/），没有为空

        String author() {
            StringBuilder b = new StringBuilder();
            for (String a : authors) { if (b.length() > 0) b.append(" & "); b.append(a); }
            return b.toString();
        }
        String seriesLabel() {
            if (series.length() == 0) return "";
            if (!hasSeriesIndex) return series;
            String n = seriesIndex == Math.rint(seriesIndex) ? String.valueOf((long) seriesIndex) : String.valueOf(seriesIndex);
            return series + " #" + n;
        }

        static Book fromCalibre(Map<String, Object> m) {
            Book b = new Book();
            b.update(m);
            return b;
        }
        void update(Map<String, Object> m) {
            if (m == null) return;
            if (m.get("lpath") instanceof String) lpath = (String) m.get("lpath");
            uuid = MiniJson.str(m, "uuid", uuid);
            title = MiniJson.str(m, "title", title);
            authorSort = MiniJson.str(m, "author_sort", authorSort);
            if (m.containsKey("authors")) authors = MiniJson.strings(m.get("authors"));
            if (m.containsKey("tags")) tags = MiniJson.strings(m.get("tags"));
            Object s = m.get("series");
            if (m.containsKey("series")) series = s instanceof String ? (String) s : "";
            Object si = m.get("series_index");
            if (si instanceof Number) { seriesIndex = ((Number) si).doubleValue(); hasSeriesIndex = true; }
            else if (m.containsKey("series_index")) hasSeriesIndex = false;
            lastModified = MiniJson.str(m, "last_modified", lastModified);
            pubdate = MiniJson.str(m, "pubdate", pubdate);
            size = MiniJson.num(m, "size", size);
        }

        /** 回报给 calibre 的元数据（GET_BOOK_COUNT 后每本一帧），字段同 KOReader 存的那份。 */
        Map<String, Object> toCalibre() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("uuid", uuid.length() > 0 ? uuid : MiniJson.NULL);
            m.put("lpath", lpath);
            m.put("last_modified", lastModified.length() > 0 ? lastModified : MiniJson.NULL);
            m.put("size", size);
            m.put("title", title);
            m.put("authors", authors);
            m.put("author_sort", authorSort.length() > 0 ? authorSort : MiniJson.NULL);
            m.put("tags", tags);
            m.put("series", series.length() > 0 ? series : MiniJson.NULL);
            m.put("series_index", hasSeriesIndex ? (Object) seriesIndex : MiniJson.NULL);
            return m;
        }
        Map<String, Object> toJson() {
            Map<String, Object> m = toCalibre();
            if (pubdate.length() > 0) m.put("pubdate", pubdate);
            m.put("thumb", thumb);
            return m;
        }
        static Book fromJson(Map<String, Object> m) {
            Book b = fromCalibre(m);
            b.thumb = MiniJson.str(m, "thumb", "");
            return b;
        }
    }

    /**
     * 本机记录：store/calibre.json（设备 uuid、calibre 给的设备信息、书单），store/thumbs/（calibre 发来的封面缩略图）。
     * 放在 VeraHome 私有目录；书文件本身在 root（Books/Calibre）。
     */
    static final class Store {
        final File dir, root;
        String deviceUuid = "";
        Map<String, Object> deviceInfo = new LinkedHashMap<String, Object>();
        final List<Book> books = new ArrayList<Book>();

        Store(File dir, File root) {
            this.dir = dir; this.root = root;
            load();
        }

        synchronized void load() {
            books.clear();
            File f = new File(dir, "calibre.json");
            try {
                if (f.isFile()) {
                    Map<String, Object> m = MiniJson.obj(MiniJson.parse(new String(readFile(f, 16 << 20), "UTF-8")));
                    deviceUuid = MiniJson.str(m, "deviceUuid", "");
                    Map<String, Object> di = MiniJson.obj(m.get("deviceInfo"));
                    if (di != null) deviceInfo = di;
                    List<Object> a = MiniJson.arr(m.get("books"));
                    if (a != null) for (Object o : a) { Map<String, Object> bm = MiniJson.obj(o); if (bm != null) books.add(Book.fromJson(bm)); }
                }
            } catch (Exception ignored) { }
            if (deviceUuid.length() == 0) { deviceUuid = UUID.randomUUID().toString(); try { save(); } catch (IOException ignored) { } }
        }

        synchronized void save() throws IOException {
            dir.mkdirs();
            List<Object> a = new ArrayList<Object>();
            for (Book b : books) a.add(b.toJson());
            Map<String, Object> m = MiniJson.map("deviceUuid", deviceUuid, "deviceInfo", deviceInfo, "books", a);
            File f = new File(dir, "calibre.json"), tmp = new File(dir, "calibre.json.tmp");
            FileOutputStream o = new FileOutputStream(tmp);
            try { o.write(MiniJson.write(m).getBytes("UTF-8")); o.getFD().sync(); } finally { o.close(); }
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw new IOException("存不下 calibre 书单"); }
        }

        File file(Book b) { return new File(root, b.lpath); }
        File thumb(Book b) { return b.thumb.length() == 0 ? null : new File(new File(dir, "thumbs"), b.thumb); }

        synchronized Book byLpath(String lp) { for (Book b : books) if (b.lpath.equals(lp)) return b; return null; }

        /** 这个文件是不是 calibre 发来的（书库封面、书名兜底用）。 */
        synchronized Book byFile(File f) {
            String p = f.getAbsolutePath();
            for (Book b : books) if (file(b).getAbsolutePath().equals(p)) return b;
            return null;
        }

        /** 文件已经不在了（用户在书库里删了、移走了）的记录去掉；返回去掉几条。 */
        synchronized int prune() {
            int n = 0;
            for (int i = books.size() - 1; i >= 0; i--) {
                if (!file(books.get(i)).isFile()) { dropThumb(books.get(i)); books.remove(i); n++; }
            }
            if (n > 0) try { save(); } catch (IOException ignored) { }
            return n;
        }

        synchronized void put(Book b) {
            Book old = byLpath(b.lpath);
            if (old != null) books.remove(old);
            books.add(b);
        }

        synchronized void remove(Book b) { dropThumb(b); books.remove(b); }

        void dropThumb(Book b) { File t = thumb(b); if (t != null) t.delete(); }

        synchronized List<Book> snapshot() { return new ArrayList<Book>(books); }
    }

    static byte[] readFile(File f, int max) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int r;
            while ((r = in.read(b)) > 0) { o.write(b, 0, r); if (o.size() > max) throw new IOException("文件太大"); }
            return o.toByteArray();
        } finally { in.close(); }
    }

    // ------------------------------------------------------------------ 设备端会话

    /** 会话需要宿主（Android 页面 / 测试）提供的东西。回调都在会话线程上调。 */
    interface Env {
        long freeSpace();
        long totalSpace();
        /** 书库里这本读完了没有（阅读器的“标为已读”）。 */
        boolean isRead(File f);
        /** 最近一次读的时间（毫秒），没读过 0。 */
        long lastRead(File f);
        /** calibre 的“已读”同步列改了（只在设了同步列时调）。 */
        void setRead(File f, boolean read);
        /** calibre 要删这几本：问用户（可以阻塞，会话限时等）。返回 true = 删文件。 */
        boolean confirmDelete(List<Book> books);
        /** 状态变化（显示用）：kind 见 EV_*。 */
        void event(int kind, String text, int a, int b);
        /** 收完一本（已写好文件、记录已存）。 */
        void received(File f, Book b);
        /** 删了几本 / 书单变了：书库重扫。 */
        void libraryChanged();
    }

    static final int EV_CONNECTED = 1, EV_RECEIVING = 2, EV_RECEIVED = 3, EV_DELETED = 4, EV_MESSAGE = 5, EV_CLOSED = 6, EV_PROGRESS = 7;

    static final class Options {
        String deviceName = "VeraDroid Kindle";
        String appVersion = "1";
        String password = "";
        /** calibre 里“已读”是哪一列（如 #read，Yes/No 类型），空 = 不同步已读 */
        String readColumn = "", readDateColumn = "";
        int coverHeight = 240;
    }

    static final class Session {
        final Store store;
        final Env env;
        final Options opt;
        private Socket sock;
        private InputStream in;
        private OutputStream out;
        private volatile boolean closing;
        String libraryName = "", calibreVersion = "", host = "";
        int received, deleted;
        /** calibre 那边说密码不对（DISPLAY_MESSAGE 1）。 */
        volatile boolean badPassword;
        volatile boolean ejected;

        Session(Store store, Env env, Options opt) { this.store = store; this.env = env; this.opt = opt; }

        void connect(String host, int port, int timeoutMs) throws IOException {
            this.host = host;
            Socket s = new Socket();
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            attach(s);
        }

        /** 用现成的 socket（测试）。 */
        void attach(Socket s) throws IOException {
            sock = s;
            in = new BufferedInputStream(s.getInputStream(), 65536);
            out = s.getOutputStream();
        }

        boolean connected() { return sock != null && !sock.isClosed() && !closing; }

        void close() {
            closing = true;
            try { if (sock != null) sock.close(); } catch (IOException ignored) { }
        }

        /**
         * 一直读 calibre 的命令直到断开（或 close）。calibre 空闲时大约每几秒发一个 NOOP，
         * 所以读超时设长一点（默认 10 分钟无任何消息就当断线）。
         */
        void run(int idleTimeoutMs) throws IOException {
            if (idleTimeoutMs > 0) sock.setSoTimeout(idleTimeoutMs);
            try {
                while (!closing) {
                    Object[] f;
                    try { f = read(in); } catch (SocketTimeoutException e) { throw new IOException("calibre 很久没有消息，已断开"); }
                    if (f == null) break;
                    handle((Integer) f[0], MiniJson.obj(f[1]));
                    if (ejected) break;
                }
            } catch (IOException e) {
                if (!closing) throw e;
            } finally {
                close();
                env.event(EV_CLOSED, badPassword ? "密码不对" : "", received, deleted);
            }
        }

        private void reply(Object arg) throws IOException { send(out, OK, arg); }

        void handle(int op, Map<String, Object> a) throws IOException {
            switch (op) {
                case GET_INITIALIZATION_INFO: init(a); break;
                case GET_DEVICE_INFORMATION: {
                    Map<String, Object> di = MiniJson.map("device_store_uuid", store.deviceUuid, "device_name", opt.deviceName);
                    reply(MiniJson.map("device_info", di, "version", opt.appVersion, "device_version", opt.appVersion));
                    break;
                }
                case SET_CALIBRE_DEVICE_INFO:
                    synchronized (store) { store.deviceInfo = a; try { store.save(); } catch (IOException ignored) { } }
                    reply(null);
                    break;
                case SET_CALIBRE_DEVICE_NAME: reply(null); break;
                case TOTAL_SPACE: reply(MiniJson.map("total_space_on_device", env.totalSpace())); break;
                case FREE_SPACE: reply(MiniJson.map("free_space_on_device", env.freeSpace())); break;
                case SET_LIBRARY_INFO:
                    libraryName = MiniJson.str(a, "libraryName", libraryName);
                    reply(null);
                    env.event(EV_CONNECTED, libraryName, 0, 0);
                    break;
                case GET_BOOK_COUNT: bookList(); break;
                case SEND_BOOKLISTS: break;   // 后面跟 count 个 SEND_BOOK_METADATA，都不回
                case SEND_BOOK_METADATA: metadata(a); break;
                case SEND_BOOK: receive(a); break;
                case DELETE_BOOK: delete(a); break;
                case GET_BOOK_FILE_SEGMENT: sendFile(a); break;
                case DISPLAY_MESSAGE: {
                    long kind = MiniJson.num(a, "messageKind", 0);
                    if (kind == MSG_PASSWORD_ERROR) badPassword = true;
                    else if (kind == MSG_SHOW_TOAST) env.event(EV_MESSAGE, MiniJson.str(a, "message", ""), 0, 0);
                    reply(null);   // calibre 这条要等回复（_show_message 用默认 wait_for_response）
                    break;
                }
                case NOOP:
                    if (MiniJson.bool(a, "ejecting", false)) { reply(null); ejected = true; }
                    else if (a.containsKey("count") || a.containsKey("priKey")) { /* 元数据缓存用的，我们不开缓存，不会来 */ }
                    else reply(null);
                    break;
                case BOOK_DONE: break;
                default:
                    if (!noReply(op)) reply(null);
            }
        }

        private void init(Map<String, Object> a) throws IOException {
            List<Object> v = MiniJson.arr(a.get("calibre_version"));
            StringBuilder vs = new StringBuilder();
            if (v != null) for (Object o : v) { if (vs.length() > 0) vs.append('.'); vs.append(o); }
            calibreVersion = vs.toString();
            libraryName = MiniJson.str(a, "currentLibraryName", "");
            String challenge = MiniJson.str(a, "passwordChallenge", "");
            Map<String, Object> pl = new LinkedHashMap<String, Object>();
            // 扩展名本身的长度（同 KOReader）。calibre 用 250 - (40 + 这个值) 当路径上限：填大了书名会被截成几个字
            for (String e : EXTENSIONS) pl.put(e, (long) e.length());
            Map<String, Object> r = new LinkedHashMap<String, Object>();
            r.put("versionOK", MiniJson.num(a, "serverProtocolVersion", PROTOCOL_VERSION) == PROTOCOL_VERSION);
            r.put("maxBookContentPacketLen", (long) PACKET);
            r.put("acceptedExtensions", java.util.Arrays.asList((Object[]) EXTENSIONS));
            r.put("extensionPathLengths", pl);
            r.put("passwordHash", opt.password.length() > 0 && challenge.length() > 0 ? sha1Hex(opt.password + challenge) : "");
            r.put("canStreamBooks", true);
            r.put("canStreamMetadata", true);
            r.put("canReceiveBookBinary", true);
            r.put("canDeleteMultipleBooks", true);
            r.put("canUseCachedMetadata", false);
            r.put("cacheUsesLpaths", true);
            r.put("canSendOkToSendbook", true);
            r.put("canAcceptLibraryInfo", true);
            r.put("willAskForUpdateBooks", false);
            r.put("setTempMarkWhenReadInfoSynced", false);
            r.put("useUuidFileNames", false);
            r.put("coverHeight", (long) opt.coverHeight);
            r.put("deviceKind", "Kindle (VeraDroid)");
            r.put("deviceName", opt.deviceName);
            r.put("appName", "VeraDroid");
            r.put("ccVersionNumber", opt.appVersion);
            if (opt.readColumn.length() > 0) r.put("isReadSyncCol", opt.readColumn);
            if (opt.readDateColumn.length() > 0) r.put("isReadDateSyncCol", opt.readDateColumn);
            reply(r);
            env.event(EV_CONNECTED, libraryName, 0, 0);
        }

        private void bookList() throws IOException {
            store.prune();
            List<Book> bs = store.snapshot();
            reply(MiniJson.map("count", (long) bs.size(), "willStream", true, "willScan", true));
            for (Book b : bs) {
                Map<String, Object> m = b.toCalibre();
                File f = store.file(b);
                m.put("size", f.length());
                m.put("_is_read_", env.isRead(f));
                long lr = env.lastRead(f);
                m.put("_last_read_date_", lr > 0 ? isoUtc(lr) : MiniJson.NULL);
                reply(m);
            }
        }

        /** calibre 把它那边改过的元数据发回来（书名、系列、已读列…）：更新本地记录；设了已读列就同步到阅读器。 */
        private void metadata(Map<String, Object> a) {
            Map<String, Object> d = MiniJson.obj(a.get("data"));
            if (d == null) return;
            String lp = MiniJson.str(d, "lpath", "");
            Book b = store.byLpath(lp);
            if (b != null) {
                synchronized (store) { b.update(d); }
                if (opt.readColumn.length() > 0 && d.get(opt.readColumn) instanceof Boolean) {
                    boolean r = (Boolean) d.get(opt.readColumn);
                    File f = store.file(b);
                    if (env.isRead(f) != r) env.setRead(f, r);
                }
            }
            if (MiniJson.num(a, "index", 0) + 1 >= MiniJson.num(a, "count", 0)) {
                try { store.save(); } catch (IOException ignored) { }
            }
        }

        private void receive(Map<String, Object> a) throws IOException {
            String lp = MiniJson.str(a, "lpath", "");
            long len = MiniJson.num(a, "length", -1);
            int no = (int) MiniJson.num(a, "thisBook", 0), total = (int) MiniJson.num(a, "totalBooks", 1);
            boolean wantsOk = MiniJson.bool(a, "wantsSendOkToSendbook", false);
            Map<String, Object> md = MiniJson.obj(a.get("metadata"));
            String err = null;
            String clean = lp.replace("\u0000", "");
            if (!safeLpath(clean, true)) err = "文件名不安全或格式不支持：" + lp;
            else if (len < 0 || len > (4L << 30)) err = "文件大小不对";
            else if (md == null) err = "缺少书的元数据";
            else if (env.freeSpace() >= 0 && env.freeSpace() < len + (8 << 20)) err = "Kindle 空间不够";
            File target = null;
            if (err == null) {
                target = new File(store.root, clean);
                try {
                    String rootC = store.root.getCanonicalPath() + File.separator;
                    target.getParentFile().mkdirs();
                    if (!target.getParentFile().getCanonicalPath().concat(File.separator).startsWith(rootC)) err = "路径跑出了书库";
                } catch (IOException e) { err = "建不了文件夹"; }
            }
            if (err != null) {
                if (wantsOk) { send(out, ERROR, MiniJson.map("message", err)); return; }
                // 很老的 calibre 不等回复，直接发文件：读掉丢弃
                if (len > 0) skip(len);
                env.event(EV_MESSAGE, err, no, total);
                return;
            }
            if (wantsOk) reply(MiniJson.map("lpath", clean));
            Book b = Book.fromCalibre(md);
            b.lpath = clean;
            if (b.title.length() == 0) b.title = clean;
            env.event(EV_RECEIVING, b.title, no + 1, total);
            File part = new File(target.getParentFile(), "." + target.getName() + ".part");
            OutputStream fo = new FileOutputStream(part);
            long left = len;
            try {
                byte[] buf = new byte[65536];
                long lastNote = System.currentTimeMillis();
                while (left > 0) {
                    int r = in.read(buf, 0, (int) Math.min(buf.length, left));
                    if (r < 0) throw new IOException("书没传完连接就断了");
                    fo.write(buf, 0, r);
                    left -= r;
                    if (System.currentTimeMillis() - lastNote > 1000) {
                        lastNote = System.currentTimeMillis();
                        env.event(EV_PROGRESS, b.title, (int) ((len - left) * 100 / Math.max(1, len)), total);
                    }
                }
            } finally {
                try { fo.close(); } catch (IOException ignored) { }
                if (left > 0) part.delete();
            }
            if (target.exists() && !target.delete()) { part.delete(); throw new IOException("旧文件删不掉：" + target); }
            if (!part.renameTo(target)) { part.delete(); throw new IOException("存不下：" + target); }
            shareTree(store.root.getParentFile(), target);
            b.size = len;
            saveThumb(b, md.get("thumbnail"));
            synchronized (store) { store.put(b); store.save(); }
            received++;
            env.received(target, b);
            env.event(EV_RECEIVED, b.title, no + 1, total);
        }

        private void skip(long n) throws IOException {
            byte[] buf = new byte[65536];
            while (n > 0) {
                int r = in.read(buf, 0, (int) Math.min(buf.length, n));
                if (r < 0) throw new IOException("连接断了");
                n -= r;
            }
        }

        /** 封面缩略图 [宽, 高, base64 JPEG] → store/thumbs/xxx.jpg。坏的、太大的不要。 */
        private void saveThumb(Book b, Object t) {
            List<Object> a = MiniJson.arr(t);
            if (a == null || a.size() < 3 || !(a.get(2) instanceof String)) return;
            String s = (String) a.get(2);
            if (s.length() > 2 << 20) return;
            byte[] img = base64(s);
            if (img == null || img.length < 4) return;
            File dir = new File(store.dir, "thumbs");
            dir.mkdirs();
            store.dropThumb(b);
            String name = Integer.toHexString((b.lpath + "|" + b.uuid).hashCode()) + (img[0] == (byte) 0x89 ? ".png" : ".jpg");
            try {
                FileOutputStream o = new FileOutputStream(new File(dir, name));
                try { o.write(img); } finally { o.close(); }
                b.thumb = name;
            } catch (IOException ignored) { }
        }

        private void delete(Map<String, Object> a) throws IOException {
            List<String> lps = MiniJson.strings(a.get("lpaths"));
            reply(null);
            List<Book> bs = new ArrayList<Book>();
            for (String lp : lps) { Book b = store.byLpath(lp); if (b != null && safeLpath(lp, false)) bs.add(b); }
            boolean ok = !bs.isEmpty() && env.confirmDelete(bs);
            int n = 0;
            List<String> uuids = new ArrayList<String>();
            for (String lp : lps) {
                Book b = store.byLpath(lp);
                String uuid = b != null ? b.uuid : "";
                if (b != null && safeLpath(lp, false)) {
                    if (ok) {
                        File f = store.file(b);
                        if (!f.exists() || f.delete()) n++;
                        // 空了的作者文件夹顺手删（不出书库根）
                        File p = f.getParentFile();
                        while (p != null && !p.equals(store.root) && p.getAbsolutePath().startsWith(store.root.getAbsolutePath()) && p.delete()) p = p.getParentFile();
                    }
                    // 不同意删：文件留着，变成书库里的普通书（不再归 calibre 管，calibre 那边也不再显示在设备上）
                    synchronized (store) { store.remove(b); }
                }
                uuids.add(uuid);
            }
            try { store.save(); } catch (IOException ignored) { }
            deleted += n;
            if (!bs.isEmpty()) {
                env.libraryChanged();
                env.event(EV_DELETED, ok ? "" : "kept", n, bs.size());
            }
            for (String u : uuids) reply(MiniJson.map("uuid", u));
        }

        /** calibre“从设备添加到书库”：回 OK {fileLength} 再发原始字节。只给 calibre 发来的书（在 store 里的）。 */
        private void sendFile(Map<String, Object> a) throws IOException {
            String lp = MiniJson.str(a, "lpath", "");
            Book b = store.byLpath(lp);
            File f = b == null || !safeLpath(lp, false) ? null : store.file(b);
            if (f == null || !f.isFile()) { send(out, ERROR, MiniJson.map("message", "not on device")); return; }
            long len = f.length();
            reply(MiniJson.map("fileLength", len));
            InputStream fi = new FileInputStream(f);
            try {
                byte[] buf = new byte[65536];
                long left = len;
                synchronized (out) {
                    while (left > 0) {
                        int r = fi.read(buf, 0, (int) Math.min(buf.length, left));
                        if (r < 0) { java.util.Arrays.fill(buf, (byte) 0); r = (int) Math.min(buf.length, left); }
                        out.write(buf, 0, r);
                        left -= r;
                    }
                    out.flush();
                }
            } finally { fi.close(); }
        }
    }
}
