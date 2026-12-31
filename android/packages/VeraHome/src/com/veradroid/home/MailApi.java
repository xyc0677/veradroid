package com.veradroid.home;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * 邮件传书 2.0 的设备端接口（服务器 mail_api.py）：地址 / 别名、白名单开关、收件记录、接收 / 拒收 / 重试、发件人名单。
 * 鉴权和 /api/inbox 一样用 device_id + token。都是阻塞调用，在后台线程里用；出错抛 Exception（消息是服务器给的中文原因）。
 * 老服务器没有这些接口（404）时，InboxActivity 退回只显示 d- 永久地址。
 */
final class MailApi {
    private MailApi() { }

    static JSONObject info(Context c) throws Exception { return get(c, "/api/mail/info", ""); }
    static JSONObject log(Context c) throws Exception { return get(c, "/api/mail/log", "&limit=60"); }
    static JSONObject senders(Context c) throws Exception { return get(c, "/api/mail/senders", ""); }

    static JSONObject alias(Context c, String alias) throws Exception { return post(c, "/api/mail/alias", "alias=" + enc(alias)); }
    static JSONObject whitelist(Context c, boolean on) throws Exception { return post(c, "/api/mail/settings", "whitelist=" + (on ? 1 : 0)); }
    static JSONObject accept(Context c, int id, boolean remember) throws Exception {
        return post(c, "/api/mail/log/" + id + "/accept", "remember=" + (remember ? 1 : 0));
    }
    static JSONObject reject(Context c, int id, boolean remember) throws Exception {
        return post(c, "/api/mail/log/" + id + "/reject", "remember=" + (remember ? 1 : 0));
    }
    static JSONObject retry(Context c, int id) throws Exception { return post(c, "/api/mail/log/" + id + "/retry", ""); }
    static JSONObject removeSender(Context c, String sender) throws Exception {
        return post(c, "/api/mail/senders/remove", "sender=" + enc(sender));
    }

    /** 老服务器没有 2.0 接口 */
    static boolean missing(Exception e) { return e != null && "HTTP 404".equals(e.getMessage()); }

    private static String auth(Context c) throws Exception {
        String token = Token.get(c);
        if (token.length() == 0) throw new Exception("还没有绑定账号");
        return "device_id=" + enc(Update.deviceId(c)) + "&token=" + enc(token);
    }

    private static JSONObject get(Context c, String path, String extra) throws Exception {
        return call(InboxSync.BASE + path + "?" + auth(c) + extra, null);
    }

    private static JSONObject post(Context c, String path, String form) throws Exception {
        return call(InboxSync.BASE + path, auth(c) + (form.length() > 0 ? "&" + form : ""));
    }

    private static JSONObject call(String url, String form) throws Exception {
        HttpURLConnection h = null;
        InputStream in = null;
        int code;
        String body;
        try {
            h = (HttpURLConnection) new URL(url).openConnection();
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(15000); h.setReadTimeout(30000);
            h.setRequestProperty("User-Agent", "VeraDroid/Inbox");
            if (form != null) {
                byte[] b = form.getBytes("UTF-8");
                h.setDoOutput(true); h.setRequestMethod("POST");
                h.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                OutputStream o = h.getOutputStream();
                try { o.write(b); } finally { o.close(); }
            }
            code = h.getResponseCode();
            in = code >= 400 ? h.getErrorStream() : h.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192]; int n;
            while (in != null && (n = in.read(b)) > 0) { bo.write(b, 0, n); if (bo.size() > 2 * 1024 * 1024) break; }
            body = bo.toString("UTF-8");
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
            if (h != null) try { h.disconnect(); } catch (Exception ignored) { }
        }
        JSONObject j = null;
        try { j = new JSONObject(body); } catch (Exception ignored) { }
        if (code >= 400) {
            String e = j != null ? j.optString("error", "") : "";
            throw new Exception(e.length() > 0 && code != 404 ? e : "HTTP " + code);
        }
        if (j == null) throw new Exception("服务器返回格式异常");
        return j;
    }

    private static String enc(String s) throws Exception { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); }
}
