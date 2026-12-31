package com.veradroid.home;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 和 KOReader 互通阅读进度（R32）：KOReader “进度同步”插件（kosync.koplugin）用的公开 HTTP 协议，
 * 服务端是 sync.koreader.rocks 或自建的 koreader-sync-server。
 *
 *   POST /users/create          {"username","password":md5(密码)}         201 = 注册好了，402 = 用户名已被注册
 *   GET  /users/auth            头 x-auth-user / x-auth-key = md5(密码)   200 = 对，401 = 不对
 *   PUT  /syncs/progress        {"document","progress","percentage","device","device_id"}   200 / 202
 *   GET  /syncs/progress/:doc   200 {} = 没有记录；否则 {document, progress, percentage, device, device_id, timestamp(秒)}
 *   所有请求带 Accept: application/vnd.koreader.v1+json。
 *
 * document（书的标识）和 KOReader 一样两种：
 *   部分 MD5（KOReader 默认，util.partialMD5）：从文件里按偏移 1024 << (2*i)（i = -1..10）各取 1024 字节，拼起来算 MD5。
 *     KOReader 是 LuaJIT 的 bit.lshift：移位数只取低 5 位，i = -1 时是 1024 << 30，32 位溢出成 0，所以第一段是从 0 开始；
 *     某个偏移处读不到东西（到了文件尾）就停。
 *   文件名：md5(文件名)（不带目录，带扩展名）。
 * progress：EPUB 是 crengine 的 xpointer（/body/DocFragment[N]/...，N = 书脊里第几个 xhtml，从 1 数），PDF 是页码字符串（从 1 数）。
 *
 * 纯 Java（org.json + java.*），在 JVM 上测（tests/kosync-test.sh）；存储、线程、界面在 {@link KoSync} / {@link KoSyncActivity}。
 * 密码只在注册 / 登录那一下算成 md5，明文不存、不进日志。
 */
final class KoSyncApi {
    private KoSyncApi() { }

    static final String DEFAULT_SERVER = "https://sync.koreader.rocks";
    static final String ACCEPT = "application/vnd.koreader.v1+json";
    /** 打开书时拉一次的超时（连接、读各 5 秒）；不阻塞打开。 */
    static final int TIMEOUT_MS = 5000;
    /** 推送节流：最多每 30 秒一次。 */
    static final long MIN_GAP_MS = 30000L;
    /** 两边差多少才算“不一样”（0–1）。 */
    static final double DIFF = 0.01;
    static final int MAX_BODY = 64 * 1024;

    /** 书的识别方式：部分 MD5（默认，和 KOReader 默认一样）/ 文件名 MD5。 */
    static final int M_PARTIAL = 0, M_FILENAME = 1;

    /** 失败的种类：没网 / 超时、账号不对（401）、用户名已被注册（402）、服务器别的错误、回包读不懂。 */
    static final int E_OFFLINE = 1, E_AUTH = 2, E_EXISTS = 3, E_SERVER = 4, E_BAD = 5;

    static final Charset UTF8 = Charset.forName("UTF-8");

    static final class Failure extends Exception {
        final int kind, code;
        Failure(int kind, int code, String msg) { super(msg); this.kind = kind; this.code = code; }
    }

    static final class Response {
        final int code; final byte[] body;
        Response(int code, byte[] body) { this.code = code; this.body = body == null ? new byte[0] : body; }
        String text() { return new String(body, UTF8); }
    }

    /** 发请求的那一层：测试里换成假的，或者连本机起的假服务器。 */
    interface Transport {
        Response send(String method, String url, Map<String, String> headers, byte[] body, int timeoutMs) throws IOException;
    }

    static final Transport HTTP = new Transport() {
        @Override public Response send(String method, String url, Map<String, String> headers, byte[] body, int timeoutMs) throws IOException {
            HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
            try {
                con.setConnectTimeout(timeoutMs);
                con.setReadTimeout(timeoutMs);
                con.setInstanceFollowRedirects(false);
                con.setUseCaches(false);
                con.setRequestMethod(method);
                for (Map.Entry<String, String> h : headers.entrySet()) con.setRequestProperty(h.getKey(), h.getValue());
                if (body != null) {
                    con.setDoOutput(true);
                    con.setFixedLengthStreamingMode(body.length);
                    OutputStream out = con.getOutputStream();
                    try { out.write(body); } finally { out.close(); }
                }
                int code = con.getResponseCode();
                InputStream in = code >= 400 ? con.getErrorStream() : con.getInputStream();
                return new Response(code, in == null ? new byte[0] : readAll(in, MAX_BODY));
            } finally { con.disconnect(); }
        }
    };

    static byte[] readAll(InputStream in, int max) throws IOException {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (b.size() + n > max) throw new IOException("response too large");
                b.write(buf, 0, n);
            }
            return b.toByteArray();
        } finally { in.close(); }
    }

    // ------------------------------------------------------------------ 哈希

    static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte x : d) { sb.append(Character.forDigit((x >> 4) & 15, 16)); sb.append(Character.forDigit(x & 15, 16)); }
        return sb.toString();
    }

    static MessageDigest md5() {
        try { return MessageDigest.getInstance("MD5"); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static String md5Hex(String s) { return hex(md5().digest(s.getBytes(UTF8))); }

    /** KOReader util.partialMD5：偏移 0、1024、4096、16384 …… 1024 << 20，各取至多 1024 字节；读不到就停。 */
    static String partialMd5(File f) throws IOException {
        RandomAccessFile in = new RandomAccessFile(f, "r");
        try {
            MessageDigest md = md5();
            long len = in.length();
            byte[] buf = new byte[1024];
            for (int i = -1; i <= 10; i++) {
                long off = i < 0 ? 0 : 1024L << (2 * i);
                if (off >= len) break;   // Lua 的 file:read(1024) 在文件尾返回 nil
                in.seek(off);
                int n = 0, r;
                while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) n += r;
                if (n <= 0) break;
                md.update(buf, 0, n);
            }
            return hex(md.digest());
        } finally { in.close(); }
    }

    /** KOReader “文件名”方式：md5(不带目录的文件名)。 */
    static String filenameMd5(String path) {
        String name = path;
        int s = name.lastIndexOf('/');
        if (s >= 0) name = name.substring(s + 1);
        return md5Hex(name);
    }

    static String document(File f, int method) throws IOException {
        return method == M_FILENAME ? filenameMd5(f.getPath()) : partialMd5(f);
    }

    /**
     * 每本书第一次同步时算出的 document 存在阅读器偏好里，键是“前缀:路径”（和进度键一样，书库按书名重命名 / 移动时
     * BlocksFiles.migrateReaderPrefs 用 BookRename.readerKeys 跟着换路径），以后一直用存下的值：
     * 选“文件名”方式的书改了名 document 也不变，和 KOReader 那边照样对得上。两种方式各存一个键，切换方式不互相覆盖。
     * 部分 MD5 还记下文件大小：同一路径换成了另一本书（大小变了）就重算。
     */
    static final String DOC_KEY_PARTIAL = "ksp:", DOC_KEY_FILENAME = "ksf:";

    static String docKey(int method, String path) { return (method == M_FILENAME ? DOC_KEY_FILENAME : DOC_KEY_PARTIAL) + path; }

    static String storeDocument(int method, long size, String doc) { return method == M_FILENAME ? doc : size + ":" + doc; }

    /** 存下的值还能用就返回 document，否则 null（要重算）。 */
    static String storedDocument(String saved, int method, long size) {
        if (saved == null) return null;
        String d = saved;
        if (method != M_FILENAME) {
            int c = saved.indexOf(':');
            if (c <= 0 || !saved.substring(0, c).equals(String.valueOf(size))) return null;
            d = saved.substring(c + 1);
        }
        return d.matches("[0-9a-f]{32}") ? d : null;
    }

    // ------------------------------------------------------------------ 账号 / 请求

    /** 服务器地址：去掉空白和结尾的 /；只认 http(s)://主机；不对返回 null。 */
    static String normServer(String s) {
        if (s == null) return null;
        s = s.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (!s.matches("(?i)https?://[^\\s/?#]+(/[^\\s?#]*)?")) return null;
        return s;
    }

    static boolean validUser(String u) { return u != null && u.trim().length() > 0 && u.trim().length() <= 64 && !u.trim().matches(".*[\\s:].*"); }

    static final class Account {
        final String server, user, key;
        Account(String server, String user, String key) { this.server = server; this.user = user; this.key = key; }
        boolean complete() { return server != null && user != null && user.length() > 0 && key != null && key.length() == 32; }
    }

    static Map<String, String> headers(Account a, boolean auth, boolean json) {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Accept", ACCEPT);
        if (json) h.put("Content-Type", "application/json");
        if (auth) { h.put("x-auth-user", a.user); h.put("x-auth-key", a.key); }
        return h;
    }

    private static Response call(Transport t, String method, String url, Map<String, String> h, byte[] body) throws Failure {
        try {
            return t.send(method, url, h, body, TIMEOUT_MS);
        } catch (IOException e) {
            throw new Failure(E_OFFLINE, 0, "连不上同步服务器（没网或超时）");
        }
    }

    private static Failure fail(Response r) {
        if (r.code == 401) return new Failure(E_AUTH, 401, "用户名或密码不对");
        if (r.code == 402) return new Failure(E_EXISTS, 402, "这个用户名已经有人注册了");
        return new Failure(E_SERVER, r.code, "同步服务器返回错误（" + r.code + "）");
    }

    /** 注册：201 成功；402 用户名已被注册。 */
    static void register(Transport t, Account a) throws Failure {
        JSONObject o = new JSONObject();
        try { o.put("username", a.user); o.put("password", a.key); } catch (JSONException e) { throw new Failure(E_BAD, 0, "bad"); }
        Response r = call(t, "POST", a.server + "/users/create", headers(a, false, true), o.toString().getBytes(UTF8));
        if (r.code != 201) throw fail(r);
    }

    /** 登录（检查账号）：200 成功；401 不对。 */
    static void authorize(Transport t, Account a) throws Failure {
        Response r = call(t, "GET", a.server + "/users/auth", headers(a, true, false), null);
        if (r.code != 200) throw fail(r);
    }

    static final class Progress {
        String document, progress, device, deviceId;
        double percentage;
        long timestamp;   // 秒（服务器给的）
    }

    static JSONObject toJson(Progress p) {
        JSONObject o = new JSONObject();
        try {
            o.put("document", p.document);
            o.put("progress", p.progress);
            o.put("percentage", round4(p.percentage));
            o.put("device", p.device);
            o.put("device_id", p.deviceId);
        } catch (JSONException e) { throw new IllegalArgumentException(e); }
        return o;
    }

    /** 服务器回的进度；{}（没有记录）或缺字段返回 null。 */
    static Progress fromJson(String s) {
        try {
            JSONObject o = new JSONObject(s);
            if (!o.has("percentage") || !o.has("progress")) return null;
            Progress p = new Progress();
            p.document = o.optString("document", null);
            p.progress = o.optString("progress", "");
            double pct = o.optDouble("percentage", Double.NaN);
            if (Double.isNaN(pct) || pct < 0 || pct > 1.0001) return null;
            p.percentage = Math.min(1.0, pct);
            p.device = o.optString("device", "");
            p.deviceId = o.optString("device_id", "");
            p.timestamp = o.optLong("timestamp", 0);
            return p;
        } catch (JSONException e) {
            return null;
        }
    }

    static void push(Transport t, Account a, Progress p) throws Failure {
        Response r = call(t, "PUT", a.server + "/syncs/progress", headers(a, true, true), toJson(p).toString().getBytes(UTF8));
        if (r.code != 200 && r.code != 202) throw fail(r);
    }

    /** 拉这本书的进度；服务器上没有返回 null。 */
    static Progress pull(Transport t, Account a, String document) throws Failure {
        if (document == null || !document.matches("[0-9a-f]{32}")) throw new Failure(E_BAD, 0, "bad document");
        Response r = call(t, "GET", a.server + "/syncs/progress/" + document, headers(a, true, false), null);
        if (r.code != 200) throw fail(r);
        String b = r.text().trim();
        if (b.length() == 0) return null;
        try { new JSONObject(b); } catch (JSONException e) { throw new Failure(E_BAD, 0, "回包读不懂"); }
        Progress p = fromJson(b);
        if (p != null && p.document != null && p.document.length() > 0 && !document.equals(p.document)) return null;
        return p;
    }

    static double round4(double v) { return Math.round(Math.max(0, Math.min(1, v)) * 10000.0) / 10000.0; }

    // ------------------------------------------------------------------ 位置 ↔ progress 字符串

    private static final Pattern FRAG = Pattern.compile("^/body/DocFragment\\[(\\d{1,6})\\]");
    private static final Pattern OWN = Pattern.compile("^veradroid:c(\\d{1,6}):o(\\d{1,9})$");

    /** EPUB：只能定位到书脊里的第几个文件（DocFragment，从 1 数），KOReader 跳到那个文件开头。 */
    static String epubProgress(int fragment) { return "/body/DocFragment[" + fragment + "]/body"; }

    /** xpointer 里的 DocFragment 序号；不是这种格式返回 -1。 */
    static int fragmentOf(String xp) {
        if (xp == null) return -1;
        Matcher m = FRAG.matcher(xp);
        if (!m.find()) return -1;
        int n = Integer.parseInt(m.group(1));
        return n >= 1 ? n : -1;
    }

    /** PDF：页码字符串，从 1 数（KOReader 也是）。 */
    static String pdfProgress(int page0) { return String.valueOf(page0 + 1); }

    /** PDF 页码字符串 → 从 0 数的页；不是正整数返回 -1。 */
    static int pdfPage(String progress) {
        if (progress == null || !progress.trim().matches("\\d{1,7}")) return -1;
        int n = Integer.parseInt(progress.trim());
        return n >= 1 ? n - 1 : -1;
    }

    /** TXT / MOBI / FB2 等：KOReader 的 xpointer 我们算不出来，用自己的格式（章节 + 字符位置），KOReader 那边只看百分比。 */
    static String ownProgress(int chapter, int offset) { return "veradroid:c" + Math.max(0, chapter) + ":o" + Math.max(0, offset); }

    /** 自己格式的 {章节, 位置}；不是返回 null。 */
    static int[] ownPosition(String progress) {
        if (progress == null) return null;
        Matcher m = OWN.matcher(progress);
        return m.matches() ? new int[] { Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)) } : null;
    }

    /** 这个章节文件在书脊（只算 xhtml）里是第几个，从 1 数；不在返回 -1。 */
    static int fragmentForEntry(List<String> spine, String entry) {
        if (spine == null || entry == null) return -1;
        int i = spine.indexOf(entry);
        return i >= 0 ? i + 1 : -1;
    }

    /**
     * DocFragment 序号 → 阅读器里的第几章：那个文件本身是一章就是它；太短被阅读器跳过的文件（分卷页）算到它后面第一个是章的文件上。
     * 对不上返回 -1。
     */
    static int chapterForFragment(List<String> spine, List<String> chapterEntries, int fragment) {
        if (spine == null || chapterEntries == null || fragment < 1 || fragment > spine.size()) return -1;
        for (int s = fragment - 1; s < spine.size(); s++) {
            int c = chapterEntries.indexOf(spine.get(s));
            if (c >= 0) return c;
        }
        return -1;
    }

    /** 按百分比算页（从 0 数），夹在 [first, last] 里（只知道是哪一章时：先跳章再按百分比）。 */
    static int targetPage(double pct, int total, int first, int last) {
        if (total <= 0) return -1;
        int p = (int) Math.round(pct * total) - 1;
        p = Math.max(0, Math.min(total - 1, p));
        if (first >= 0 && last >= first) p = Math.max(first, Math.min(last, p));
        return p;
    }

    /** 本机的百分比：第几页（从 0 数）/ 总页数，和 KOReader 一样第 n 页算 n/总数。 */
    static double percent(int page0, int total) { return total <= 0 ? 0 : round4(Math.min(1.0, (page0 + 1.0) / total)); }

    // ------------------------------------------------------------------ 要不要提示 / 什么时候推

    /**
     * 打开书时拉到的进度要不要问“跳过去？”：别的设备推的、和本机差超过 1%、比本机上次读这本书新（服务器时间是秒）。
     * dismissedTs：这条记录（按 timestamp）上次已经问过、读者选了留在这里，就不再问。
     */
    static boolean shouldOffer(Progress remote, String myDeviceId, double localPct, long localReadMs, long dismissedTs) {
        if (remote == null) return false;
        if (myDeviceId != null && myDeviceId.equals(remote.deviceId)) return false;
        if (Math.abs(remote.percentage - localPct) <= DIFF) return false;
        if (remote.timestamp > 0 && remote.timestamp == dismissedTs) return false;
        return remote.timestamp * 1000L > localReadMs;
    }

    /**
     * 打开书时拉到的进度是别的设备推的、比本机靠前超过 1%：本机追上以前不自动上传（返回要追到的百分比；不用等返回 0）。
     * #677：自带阅读器里停在第一章的书，以前只要读者没跳过去（点了“留在这里”、把询问框关掉，或者这条以前问过），
     * 翻一页就把第一章推上去，成了服务器上“最新”的进度，KOReader 下次打开跟着回到第一章。落后的进度不该盖掉靠前的。
     * 本机自己推的记录不算（同一台设备往回读照常同步）。
     */
    static double holdUntil(Progress remote, String myDeviceId, double localPct) {
        if (remote == null) return 0;
        if (myDeviceId != null && myDeviceId.equals(remote.deviceId)) return 0;
        return remote.percentage - localPct > DIFF ? remote.percentage : 0;
    }

    /** 现在读到 pct：可以上传了吗（本来就不用等，或者已经追到对方的位置附近）。 */
    static boolean mayPush(double holdUntil, double pct) { return holdUntil <= 0 || pct >= holdUntil - DIFF; }

    /** 推送节流：同一时间最多每 30 秒推一次；进度没变（document + progress + 百分比）不推。 */
    static final class Throttle {
        private long lastAt = Long.MIN_VALUE / 2;
        private String lastSig;

        /** -1 = 不用推（没变）；0 = 现在推；> 0 = 再等这么多毫秒。 */
        synchronized long delay(long now, String sig) {
            if (sig == null || sig.equals(lastSig)) return -1;
            long gap = now - lastAt;
            return gap >= MIN_GAP_MS ? 0 : MIN_GAP_MS - gap;
        }
        /** 发出去了（不管成不成）：从现在起算 30 秒。 */
        synchronized void attempted(long now) { lastAt = now; }
        /** 服务器收下了：这个进度以后不再推。 */
        synchronized void pushed(String sig) { lastSig = sig; }
        /** 换了账号 / 服务器：以前推过的不算。 */
        synchronized void reset() { lastSig = null; lastAt = Long.MIN_VALUE / 2; }
    }

    static String sig(Progress p) { return p.document + "|" + p.progress + "|" + round4(p.percentage); }

    /** 手动“拉取最新进度”：服务器上的位置和这里差不到半个百分点，就当作同一处（不用再问跳不跳）。 */
    static boolean samePlace(double remotePct, double localPct) { return Math.abs(remotePct - localPct) < 0.005; }

    /** 设备名：VeraDroid + 机型（机型只留字母数字和少数符号，最多 32 个字）。 */
    static String deviceName(String model) {
        String m = model == null ? "" : model.replaceAll("[^A-Za-z0-9 ._()-]", "").trim();
        if (m.length() > 32) m = m.substring(0, 32);
        return m.length() == 0 ? "VeraDroid" : "VeraDroid " + m;
    }

    /** 新的 device_id：32 位大写十六进制（KOReader 也是这个样子）。 */
    static String newDeviceId() { return java.util.UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.US); }

    /** 提示里显示的对方设备名：服务器给的字符串，去掉控制字符、截短。 */
    static String shownDevice(String d) {
        if (d == null) return "";
        String s = d.replaceAll("[\\p{Cntrl}]", "").trim();
        return s.length() > 24 ? s.substring(0, 24) + "…" : s;
    }
}
