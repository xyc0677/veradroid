package com.veradroid.home;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/**
 * 笔记推送（NotesPush）对着本机假服务器（127.0.0.1 随机端口，不连公网、不注册账号）：flomo、Readwise、Memos、Joplin、纸间书摘的
 * 请求方法 / 路径 / 鉴权头 / 请求体、发过的不再发、改了笔记再发、错误原因、Joplin 建笔记本 / 更新 / 被删后重建、老签名兼容。
 */
public class NotesPushTest {
    static int fails;
    static void eq(Object a, Object b, String what) { if (a == null ? b != null : !a.equals(b)) { fails++; System.out.println("FAIL " + what + ": [" + a + "] != [" + b + "]"); } }
    static void yes(boolean v, String what) { if (!v) { fails++; System.out.println("FAIL " + what); } }

    static final List<String> log = new ArrayList<String>();   // "METHOD path auth | body"
    static int status = 200;
    static final Map<String, String> joplinNotes = new HashMap<String, String>();
    static boolean joplinHasFolder;
    static int noteSeq;

    static class Mem implements NotesPush.Sent {
        final Map<String, String> m = new HashMap<String, String>();
        @Override public boolean has(String k) { return m.containsKey(k); }
        @Override public void put(String k, String v) { m.put(k, v); }
        @Override public String get(String k) { return m.get(k); }
    }

    static String read(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[1024]; int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return new String(b.toByteArray(), "UTF-8");
    }

    static void reply(HttpExchange x, int code, String body) throws java.io.IOException {
        byte[] b = body.getBytes("UTF-8");
        x.getResponseHeaders().set("Content-Type", "application/json");
        x.sendResponseHeaders(code, b.length == 0 ? -1 : b.length);
        if (b.length > 0) { OutputStream o = x.getResponseBody(); o.write(b); o.close(); } else x.close();
    }

    public static void main(String[] args) throws Exception {
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/", new HttpHandler() { @Override public void handle(HttpExchange x) throws java.io.IOException {
            try {
                String body = read(x.getRequestBody());
                String path = x.getRequestURI().toString();
                String auth = x.getRequestHeaders().getFirst("Authorization");
                synchronized (log) { log.add(x.getRequestMethod() + " " + path + " " + auth + " | " + body); }
                if (path.startsWith("/ping")) { reply(x, 200, "JoplinClipperServer"); return; }
                if (path.startsWith("/folders") && x.getRequestMethod().equals("GET")) {
                    reply(x, 200, "{\"items\":[{\"id\":\"f0\",\"title\":\"Other\"}" + (joplinHasFolder ? ",{\"id\":\"fv\",\"title\":\"VeraDroid\"}" : "") + "],\"has_more\":false}");
                    return;
                }
                if (path.startsWith("/folders")) { joplinHasFolder = true; reply(x, 200, "{\"id\":\"fv\",\"title\":\"VeraDroid\"}"); return; }
                if (path.startsWith("/notes/") && x.getRequestMethod().equals("PUT")) {
                    String id = path.substring(7, path.indexOf('?'));
                    if (!joplinNotes.containsKey(id)) { reply(x, 404, "{\"error\":\"Not found\"}"); return; }
                    joplinNotes.put(id, body); reply(x, 200, "{\"id\":\"" + id + "\"}"); return;
                }
                if (path.startsWith("/notes")) { String id = "n" + (++noteSeq); joplinNotes.put(id, body); reply(x, 200, "{\"id\":\"" + id + "\",\"title\":\"x\"}"); return; }
                if (path.startsWith("/send")) { reply(x, 200, status == 200 ? "{\"code\":200,\"message\":\"ok\"}" : "{\"code\":500,\"message\":\"书摘导入未开启\"}"); return; }
                reply(x, status, status < 300 ? "{}" : "{\"error\":\"nope\"}");
            } catch (Exception e) { e.printStackTrace(); reply(x, 500, ""); }
        } });
        srv.start();
        String base = "http://127.0.0.1:" + srv.getAddress().getPort();
        TimeZone tz = TimeZone.getTimeZone("Asia/Shanghai");

        NotesExport.Book b = new NotesExport.Book("三体", "刘慈欣", "santi.epub");
        b.items.add(new NotesExport.Item(0, "第一章", 0, 5, "第一条", "", 1797494400000L));
        b.items.add(new NotesExport.Item(1, null, 3, 9, "第二条 \"引号\"", "笔记", 1797498000000L));
        List<String> ids = Arrays.asList("0:0:5:1", "1:3:9:2");

        // ---- Memos
        Mem s = new Mem();
        eq(NotesPush.memos(base + "/", "tok", b, ids, s), null, "memos ok");
        eq(log.size(), 2, "memos: one request per highlight");
        yes(log.get(0).startsWith("POST /api/v1/memos Bearer tok | {\"content\":\"第一条\\n\\n——《三体》 刘慈欣 · 第一章 #读书笔记\",\"visibility\":\"PRIVATE\"}"), "memos request: " + log.get(0));
        log.clear();
        eq(NotesPush.memos(base + "/api/v1/memos", "tok", b, ids, s), null, "memos again");
        eq(log.size(), 0, "memos: nothing new, nothing sent (and pasted /api path trimmed)");
        b.items.get(0).note = "后来写的笔记";
        eq(NotesPush.memos(base, "tok", b, ids, s), null, "memos changed note");
        eq(log.size(), 1, "memos: changed note sent again");
        log.clear();
        status = 401;
        b.items.get(1).note = "改了";
        eq(NotesPush.memos(base, "tok", b, ids, s), "访问令牌不对或过期了（HTTP 401）", "memos 401");
        status = 404;
        eq(NotesPush.memos(base, "tok", b, ids, s).startsWith("这个地址上没有 Memos 接口"), true, "memos 404");
        status = 200;
        eq(NotesPush.memos("ftp://x", "tok", b, ids, s), "地址要以 http:// 或 https:// 开头", "memos bad url");
        eq(NotesPush.memos(base, " ", b, ids, s), "还没填访问令牌", "memos no token");
        log.clear();

        // ---- flomo（发送部分；链接格式检查单独测）
        Mem fs = new Mem();
        eq(NotesPush.flomoCheck("https://flomoapp.com/iwh/abc/def/"), null, "flomo url ok");
        yes(NotesPush.flomoCheck(base) != null, "flomo url must be flomoapp.com");
        eq(NotesPush.flomo(base + "/iwh/x", b, ids, fs), null, "flomo ok");
        eq(log.size(), 2, "flomo two");
        yes(log.get(1).contains("\"content\":\"第二条 \\\"引号\\\"\\n\\n改了"), "flomo body escaped: " + log.get(1));
        log.clear();
        // 老 NotesSync 发过的（按书名的签名）不再发
        Mem old = new Mem();
        for (int i = 0; i < 2; i++) old.put("f:" + NotesPush.sig("三体", ids.get(i), b.items.get(i).note), "1");
        eq(NotesPush.flomo(base + "/iwh/x", b, ids, old), null, "flomo legacy");
        eq(log.size(), 0, "legacy signatures honoured");

        // ---- Readwise
        NotesPush.readwiseBase = base;
        Mem rs = new Mem();
        eq(NotesPush.readwise("rwtok", b, ids, rs), null, "readwise ok");
        eq(log.size(), 1, "readwise one batch");
        yes(log.get(0).startsWith("POST /api/v2/highlights/ Token rwtok | {\"highlights\":[{\"text\":\"第一条\",\"title\":\"三体\",\"author\":\"刘慈欣\""), "readwise body: " + log.get(0));
        yes(log.get(0).contains("\"highlighted_at\":\"2026-12-17T08:00:00Z\""), "readwise utc time");
        log.clear();
        eq(NotesPush.readwise("rwtok", b, ids, rs), null, "readwise again");
        eq(log.size(), 0, "readwise nothing new");
        status = 403;
        b.items.get(0).note = "x";
        eq(NotesPush.readwise("bad", b, ids, rs), "Token 不对（在 readwise.io/access_token 复制）", "readwise 403");
        status = 200;
        log.clear();

        // ---- Joplin
        Mem js = new Mem();
        eq(NotesPush.joplin(base, "jt&k", b, js, tz), null, "joplin create");
        String all = String.join("\n", log);
        yes(all.contains("GET /ping"), "joplin ping");
        yes(all.contains("POST /folders?token=jt%26k"), "joplin creates folder, token url-encoded");
        yes(all.contains("POST /notes?token=jt%26k"), "joplin creates note");
        yes(joplinNotes.get("n1").contains("\"parent_id\":\"fv\"") && joplinNotes.get("n1").contains("\"title\":\"三体\""), "joplin note in VeraDroid folder");
        log.clear();
        eq(NotesPush.joplin(base, "jt&k", b, js, tz), null, "joplin unchanged");
        eq(log.size(), 1, "joplin unchanged: only ping");
        log.clear();
        b.items.add(new NotesExport.Item(2, null, 0, 3, "第三条", "", 0));
        eq(NotesPush.joplin(base, "jt&k", b, js, tz), null, "joplin update");
        yes(String.join("\n", log).contains("PUT /notes/n1?token="), "joplin updates the same note");
        joplinNotes.clear();   // 用户在 Joplin 里删了
        b.items.add(new NotesExport.Item(3, null, 0, 3, "第四条", "", 0));
        log.clear();
        eq(NotesPush.joplin(base, "jt&k", b, js, tz), null, "joplin recreate");
        yes(String.join("\n", log).contains("POST /notes?token="), "joplin recreates after 404");
        eq(js.get("j:folder"), "fv", "folder remembered");
        Mem js2 = new Mem();
        log.clear();
        eq(NotesPush.joplin(base, "t", b, js2, tz), null, "joplin finds existing folder");
        yes(!String.join("\n", log).contains("POST /folders"), "existing VeraDroid folder reused");
        eq(NotesPush.joplin("http://127.0.0.1:1", "t", b, new Mem(), tz), "连不上（对方没开服务，或不在同一个网络）", "joplin down");
        log.clear();

        // ---- 纸间书摘
        Mem xs = new Mem();
        String host = "127.0.0.1:" + srv.getAddress().getPort();
        eq(NotesPush.xmnote(host, b, xs), null, "xmnote ok");
        yes(log.get(0).startsWith("POST /send null | {\"title\":\"三体\",\"author\":\"刘慈欣\",\"type\":1,\"locationUnit\":1"), "xmnote body: " + log.get(0));
        log.clear();
        eq(NotesPush.xmnote("http://" + host + "/", b, xs), null, "xmnote unchanged");
        eq(log.size(), 0, "xmnote unchanged not resent");
        status = 500;
        b.items.get(0).note = "又改";
        eq(NotesPush.xmnote(host, b, xs), "纸间书摘：书摘导入未开启", "xmnote app error message");
        status = 200;
        eq(NotesPush.xmnote("not an ip!", b, xs), "填手机上纸间书摘显示的 IP，形如 192.168.1.8", "xmnote bad ip");

        // ---- 杂项
        eq(NotesPush.base("https://memos.example.com/m/123"), "https://memos.example.com", "base strips /m/..");
        eq(NotesPush.base("http://nas:5230/memos/"), "http://nas:5230/memos", "base keeps sub path");
        eq(NotesPush.jsonField("{\"id\":\"a\\\"b\",\"x\":1}", "id"), "a\"b", "jsonField");

        srv.stop(0);
        if (fails > 0) { System.out.println("NotesPushTest: " + fails + " failures"); System.exit(1); }
        System.out.println("NotesPushTest: ok");
    }
}
