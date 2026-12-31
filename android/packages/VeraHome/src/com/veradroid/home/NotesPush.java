package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 笔记推送目标（批 F）：flomo、Readwise（原来 NotesSync 里的，搬过来统一）、Memos（自建）、Joplin（Web Clipper 接口）、纸间书摘（局域网）。
 * 纯 Java（只用 java.net），JVM 测试 NotesPushTest 用本机假服务器测，不连公网。地址和 token 都是用户自己在设置里填的；
 * 我们不替用户注册、不带默认 token。哪条发过记在 Sent 里（设备上是 SharedPreferences），只发没发过的。
 * 返回 null = 成功；否则是给人看的原因。
 */
final class NotesPush {
    private NotesPush() { }

    static final String FLOMO = "flomo", READWISE = "readwise", MEMOS = "memos", JOPLIN = "joplin", XMNOTE = "xmnote";
    static final String[] TARGETS = { FLOMO, READWISE, MEMOS, JOPLIN, XMNOTE };

    /** 发过的记录（设备上是 prefs “notes_sync”）。 */
    interface Sent {
        boolean has(String key);
        void put(String key, String value);
        String get(String key);
    }

    static String readwiseBase = "https://readwise.io";   // 测试换成本机假服务器

    static String label(String t) {
        if (FLOMO.equals(t)) return "flomo";
        if (READWISE.equals(t)) return "Readwise";
        if (MEMOS.equals(t)) return "Memos";
        if (JOPLIN.equals(t)) return "Joplin";
        if (XMNOTE.equals(t)) return "纸间书摘";
        return t;
    }

    /** 老 NotesSync 的签名：书名 + 条目 id + 笔记内容（改了笔记算新的一条）。只用来认出升级前发过的。 */
    static String sig(String book, String entryId, String note) {
        return Integer.toHexString((book + "|" + entryId + "|" + (note == null ? "" : note)).hashCode());
    }

    /** 现在的签名不带书名（条目 id 里有创建时间，本来就分得开）：阅读器和导出页给的书名不一样时也不会重发。 */
    static String sig2(String entryId, String note) {
        return Integer.toHexString(("v2|" + entryId + "|" + (note == null ? "" : note)).hashCode());
    }

    static boolean done(Sent s, String p, String book, String id, String note) { return s.has(p + "2:" + sig2(id, note)) || s.has(p + ":" + sig(book, id, note)); }
    static String key(String p, String id, String note) { return p + "2:" + sig2(id, note); }

    // ------------------------------------------------------------------ flomo

    static String flomoCheck(String url) {
        if (url == null || !url.trim().matches("(?i)https://flomoapp\\.com/iwh/.+")) return "API 链接不对（在 flomo 网页版 › 设置 › API 里复制，形如 https://flomoapp.com/iwh/…）";
        return null;
    }

    /** 每条划线一条 flomo 记录；ids[i] 是那一条的 id（老 NotesSync 用 BookNotes.Entry.id 算签名）。 */
    static String flomo(String url, NotesExport.Book b, List<String> ids, Sent sent) {
        for (int i = 0; i < b.items.size(); i++) {
            NotesExport.Item e = b.items.get(i);
            if (done(sent, "f", b.shownTitle(), ids.get(i), e.note)) continue;
            String sig = key("f", ids.get(i), e.note);
            try {
                Resp r = http("POST", url, null, "{\"content\":" + NotesExport.jstr(NotesExport.memo(b, e)) + "}");
                if (r.code >= 200 && r.code < 300) sent.put(sig, "1");
                else return r.code == 401 || r.code == 403 || r.code == 404 ? "API 链接无效（HTTP " + r.code + "）" : "HTTP " + r.code;
            } catch (Exception ex) { return why(ex); }
        }
        return null;
    }

    // ------------------------------------------------------------------ Readwise

    static String readwise(String token, NotesExport.Book b, List<String> ids, Sent sent) {
        StringBuilder arr = new StringBuilder("[");
        List<String> keys = new ArrayList<String>();
        for (int i = 0; i < b.items.size(); i++) {
            NotesExport.Item e = b.items.get(i);
            if (done(sent, "r", b.shownTitle(), ids.get(i), e.note)) continue;
            String sig = key("r", ids.get(i), e.note);
            String text = e.text.length() > 8000 ? e.text.substring(0, 8000) : e.text;
            if (keys.size() > 0) arr.append(',');
            arr.append("{\"text\":").append(NotesExport.jstr(text)).append(",\"title\":").append(NotesExport.jstr(b.shownTitle()));
            if (b.author.length() > 0) arr.append(",\"author\":").append(NotesExport.jstr(b.author));
            arr.append(",\"source_type\":\"veradroid\",\"category\":\"books\"");
            if (e.hasNote()) arr.append(",\"note\":").append(NotesExport.jstr(e.note));
            if (e.time > 0) arr.append(",\"highlighted_at\":").append(NotesExport.jstr(isoUtc(e.time)));
            arr.append(",\"location\":").append(Math.max(1, e.chapter + 1)).append(",\"location_type\":\"order\"}");
            keys.add(sig);
        }
        if (keys.isEmpty()) return null;
        arr.append(']');
        try {
            Resp r = http("POST", readwiseBase + "/api/v2/highlights/", "Token " + token.trim(), "{\"highlights\":" + arr + "}");
            if (r.code >= 200 && r.code < 300) { for (String k : keys) sent.put(k, "1"); return null; }
            if (r.code == 401 || r.code == 403) return "Token 不对（在 readwise.io/access_token 复制）";
            return "HTTP " + r.code;
        } catch (Exception ex) { return why(ex); }
    }

    static String isoUtc(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    // ------------------------------------------------------------------ Memos（自建）

    /** “https://memos.example.com/” → 去掉结尾斜杠和误贴的 /api…、/m/…；不是 http(s) 的返回 null。 */
    static String base(String url) {
        if (url == null) return null;
        String u = url.trim();
        if (!u.matches("(?i)https?://[^\\s/]+.*")) return null;
        u = u.replaceAll("(?i)/(api|m|explore|auth|home|notes|ping)(/.*)?$", "");
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    /**
     * Memos（0.18 以后的 /api/v1/memos，Authorization: Bearer 访问令牌；令牌由用户在 Memos 设置 › 我的账号 › 访问令牌里自己建）。
     * 一条划线一条私密 memo，带 #读书笔记 标签。
     */
    static String memos(String url, String token, NotesExport.Book b, List<String> ids, Sent sent) {
        String base = base(url);
        if (base == null) return "地址要以 http:// 或 https:// 开头";
        if (token == null || token.trim().length() == 0) return "还没填访问令牌";
        for (int i = 0; i < b.items.size(); i++) {
            NotesExport.Item e = b.items.get(i);
            if (done(sent, "m", b.shownTitle(), ids.get(i), e.note)) continue;
            String sig = key("m", ids.get(i), e.note);
            try {
                Resp r = http("POST", base + "/api/v1/memos", "Bearer " + token.trim(),
                    "{\"content\":" + NotesExport.jstr(NotesExport.memo(b, e)) + ",\"visibility\":\"PRIVATE\"}");
                if (r.code >= 200 && r.code < 300) { sent.put(sig, "1"); continue; }
                if (r.code == 401 || r.code == 403) return "访问令牌不对或过期了（HTTP " + r.code + "）";
                if (r.code == 404) return "这个地址上没有 Memos 接口（HTTP 404），检查地址；太老的 Memos（0.18 以前）不支持";
                return "HTTP " + r.code;
            } catch (Exception ex) { return why(ex); }
        }
        return null;
    }

    // ------------------------------------------------------------------ Joplin（Web Clipper 接口）

    /**
     * Joplin 桌面版“网页剪藏器”服务（默认 http://电脑IP:41184，令牌在 Joplin 设置 › 网页剪藏器 › 高级选项里）。
     * 每本书一条笔记，放进“VeraDroid”笔记本（没有就建）；记住笔记 id，以后更新同一条（PUT），被删了就重建。
     * 注意 Joplin 默认只听本机 127.0.0.1，要从 Kindle 连，得在电脑上转发端口——做不到就用“导出 › Joplin”文件导入。
     */
    static String joplin(String url, String token, NotesExport.Book b, Sent sent, TimeZone tz) {
        String base = base(url);
        if (base == null) return "地址要以 http:// 开头，形如 http://192.168.1.5:41184";
        if (token == null || token.trim().length() == 0) return "还没填令牌";
        String tk;
        try { tk = URLEncoder.encode(token.trim(), "UTF-8"); } catch (Exception e) { tk = token.trim(); }
        try {
            Resp ping = http("GET", base + "/ping", null, null);
            if (ping.code != 200 || !ping.body.contains("JoplinClipperServer")) return "这个地址上没有 Joplin 网页剪藏器服务（在 Joplin 设置 › 网页剪藏器里打开）";
            String folder = sent.get("j:folder");
            if (folder == null || folder.length() == 0) {
                folder = joplinFolder(base, tk);
                if (folder == null) return "建不了“VeraDroid”笔记本（令牌对吗？）";
                sent.put("j:folder", folder);
            }
            String body = NotesExport.joplinBody(b, tz);
            String bodySig = Integer.toHexString(body.hashCode());
            String key = "j:" + Integer.toHexString((b.file.length() > 0 ? b.file : b.shownTitle()).hashCode());   // 按文件名认书（阅读器和导出页给的书名可能不一样）
            String prev = sent.get(key);
            String noteId = prev != null && prev.indexOf(' ') > 0 ? prev.substring(0, prev.indexOf(' ')) : null;
            if (prev != null && prev.endsWith(" " + bodySig)) return null;   // 没变
            String json = "{\"title\":" + NotesExport.jstr(b.shownTitle()) + ",\"body\":" + NotesExport.jstr(body) + ",\"parent_id\":" + NotesExport.jstr(folder) + "}";
            Resp r = null;
            if (noteId != null) {
                r = http("PUT", base + "/notes/" + noteId + "?token=" + tk, null, json);
                if (r.code == 404) r = null;   // 用户删了，重建
            }
            if (r == null) {
                r = http("POST", base + "/notes?token=" + tk, null, json);
                noteId = jsonField(r.body, "id");
            }
            if (r.code == 403 || r.code == 401) return "令牌不对（HTTP " + r.code + "）";
            if (r.code < 200 || r.code >= 300 || noteId == null) {
                if (r.code == 404 || r.code == 500) sent.put("j:folder", "");   // 笔记本可能被删了，下次重找
                return "HTTP " + r.code;
            }
            sent.put(key, noteId + " " + bodySig);
            return null;
        } catch (Exception ex) { return why(ex); }
    }

    private static String joplinFolder(String base, String tk) throws Exception {
        for (int page = 1; page <= 20; page++) {
            Resp r = http("GET", base + "/folders?token=" + tk + "&fields=id,title&page=" + page, null, null);
            if (r.code != 200) return null;
            Matcher m = Pattern.compile("\\{[^{}]*\\}").matcher(r.body);
            while (m.find()) {
                String o = m.group();
                if ("VeraDroid".equals(jsonField(o, "title"))) return jsonField(o, "id");
            }
            if (!r.body.contains("\"has_more\":true")) break;
        }
        Resp c = http("POST", base + "/folders?token=" + tk, null, "{\"title\":\"VeraDroid\"}");
        return c.code >= 200 && c.code < 300 ? jsonField(c.body, "id") : null;
    }

    /** 简单 JSON 里取一个字符串字段（Joplin 的回复很简单，不值得为它带解析器到 JVM 测试里）。 */
    static String jsonField(String json, String k) {
        if (json == null) return null;
        Matcher m = Pattern.compile("\"" + Pattern.quote(k) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        return m.find() ? m.group(1).replace("\\\"", "\"").replace("\\\\", "\\") : null;
    }

    // ------------------------------------------------------------------ 纸间书摘（XMnote）

    /** 纸间书摘 App 里“导入书摘 › 局域网”给的 IP（手机和 Kindle 同一个 Wi-Fi）；端口 8080，接口 /send。整本一起发，它自己合并。 */
    static String xmnote(String ip, NotesExport.Book b, Sent sent) {
        String h = ip == null ? "" : ip.trim().replaceAll("(?i)^https?://", "").replaceAll("/.*$", "");
        if (!h.matches("[A-Za-z0-9.\\-]+(:\\d{1,5})?")) return "填手机上纸间书摘显示的 IP，形如 192.168.1.8";
        if (h.indexOf(':') < 0) h = h + ":8080";
        String body = NotesExport.xmnote(b);
        String key = "x:" + Integer.toHexString((b.file.length() > 0 ? b.file : b.shownTitle()).hashCode());
        String sig = Integer.toHexString(body.hashCode());
        if (sig.equals(sent.get(key))) return null;
        try {
            Resp r = http("POST", "http://" + h + "/send", null, body);
            if (r.code != 200) return "HTTP " + r.code;
            Matcher cm = Pattern.compile("\"code\"\\s*:\\s*(\\d+)").matcher(r.body);
            String code = cm.find() ? cm.group(1) : "200";
            if (!"200".equals(code)) { String msg = jsonField(r.body, "message"); return "纸间书摘：" + (msg != null ? msg : "code " + code); }
            sent.put(key, sig);
            return null;
        } catch (Exception ex) { return why(ex); }
    }

    // ------------------------------------------------------------------ HTTP

    static final class Resp { int code; String body = ""; }

    static Resp http(String method, String url, String auth, String json) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(false);   // 带着 token 不跟去别的地方
            c.setRequestMethod(method);
            c.setRequestProperty("User-Agent", "VeraDroid-Notes/2");
            c.setRequestProperty("Accept", "application/json");
            if (auth != null) c.setRequestProperty("Authorization", auth);
            if (json != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] b = json.getBytes("UTF-8");
                c.setFixedLengthStreamingMode(b.length);
                OutputStream os = c.getOutputStream();
                try { os.write(b); } finally { os.close(); }
            }
            Resp r = new Resp();
            r.code = c.getResponseCode();
            try {
                InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
                if (in != null) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[2048];
                    int n;
                    while ((n = in.read(buf)) > 0 && bo.size() < 1 << 20) bo.write(buf, 0, n);
                    in.close();
                    r.body = new String(bo.toByteArray(), "UTF-8");
                }
            } catch (Exception ignored) { }
            return r;
        } finally { c.disconnect(); }
    }

    static String why(Exception ex) {
        if (ex instanceof java.net.UnknownHostException) return "连不上网（找不到这个地址）";
        if (ex instanceof java.net.ConnectException) return "连不上（对方没开服务，或不在同一个网络）";
        if (ex instanceof java.net.SocketTimeoutException) return "等太久没有回应";
        if (ex instanceof javax.net.ssl.SSLException) return "https 连接失败（检查日期时间是否正确）";
        if (ex instanceof java.net.MalformedURLException) return "地址格式不对";
        String m = ex.getMessage();
        return m == null ? ex.getClass().getSimpleName() : m;
    }
}
