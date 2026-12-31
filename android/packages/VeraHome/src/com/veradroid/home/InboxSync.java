// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;

/** Background Send-to-Kindle pickup: download pending mail attachments into Books/. */
final class InboxSync {
    static final String BASE = "https://veradroid.wenjin.jp";
    private static final long EVERY = 15 * 60 * 1000L;
    private static final long RETRY = 90 * 1000L;
    private static final Object SYNC_LOCK = new Object();
    private static final java.util.concurrent.atomic.AtomicBoolean SYNCING = new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile long lastFailAt;

    interface Result { void done(int count, String error); }

    private InboxSync() { }

    static void maybe(final Context c) {
        final Context appCtx = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        if (Token.get(appCtx).length() == 0) return;
        final SharedPreferences p = Store.prefs(appCtx, "home");
        long now = System.currentTimeMillis();
        if (now - p.getLong("inbox_checked", 0) < EVERY) return;
        if (now - lastFailAt < RETRY) return;
        if (!SYNCING.compareAndSet(false, true)) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    boolean ok;
                    synchronized (SYNC_LOCK) { ok = syncLocked(appCtx, null); }
                    if (ok) p.edit().putLong("inbox_checked", System.currentTimeMillis()).commit();
                    else lastFailAt = System.currentTimeMillis();
                } finally {
                    SYNCING.set(false);
                }
            }
        }, "InboxSync").start();
    }

    static void sync(Context c, Result cb) {
        synchronized (SYNC_LOCK) {
            syncLocked(c, cb);
        }
    }

    private static boolean syncLocked(Context c, Result cb) {
        String token = Token.get(c);
        String device = Update.deviceId(c);
        if (token.length() == 0) { if (cb != null) cb.done(0, "还没有绑定账号"); return false; }
        int n = 0;
        java.util.List<String> titles = new java.util.ArrayList<String>();
        try {
            String base = BASE + "/api/inbox?device_id=" + enc(device) + "&token=" + enc(token);
            JSONObject list = get(base);
            JSONArray files = list.optJSONArray("files");
            if (files == null) { if (cb != null) cb.done(0, null); return true; }
            File dir = new File(Transfer.BOOKS);
            if (!dir.isDirectory() && !dir.mkdirs()) throw new Exception("不能创建 Books 目录");
            for (int i = 0; i < files.length(); i++) {
                JSONObject f = files.getJSONObject(i);
                int id = f.optInt("id", 0);
                if (id > 0 && isSeen(c, id)) {
                    ack(device, token, id);
                    continue;
                }
                String name = safe(f.optString("filename", "book.epub"));
                // 稍后读（N2）：官网把网页 / 公众号文章排成的 EPUB 放进 Books/稍后读，和别的书分开
                File into = dir;
                if ("稍后读".equals(f.optString("subject", ""))) { File rl = new File(dir, "稍后读"); if (rl.isDirectory() || rl.mkdirs()) into = rl; }
                File out = unique(new File(into, name));
                String dl = f.optString("download", "");
                String url = dl + (dl.indexOf('?') >= 0 ? "&" : "?") + "device_id=" + enc(device) + "&token=" + enc(token);
                download(url, out, f.optString("sha256", ""), f.optLong("size", -1));
                if (id > 0) { markSeen(c, id); remember(c, id, out); }
                titles.add(title(out));
                n++;
                ack(device, token, id);
            }
            if (cb != null) cb.done(n, null);
            return true;
        } catch (Exception e) {
            android.util.Log.w("InboxSync", "sync failed: " + e.getMessage());
            if (cb != null) cb.done(n, e.getMessage());
            return false;
        } finally {
            if (n > 0) try { Lib.scan(c, 0); } catch (Throwable ignored) { }
            if (n > 0 && cb == null) {   // 后台自动取件：告诉用户收到了哪本书（书名按 R24 BookMeta 读，读不出用文件名）
                String t = titles.isEmpty() ? "" : titles.get(0);
                VeraToast.show(c, n == 1 ? "邮件传书：收到《" + t + "》，已放进书架" : "邮件传书：收到《" + t + "》等 " + n + " 本书，已放进书架");
            }
        }
    }

    /** 书里写的书名（R24），读不出就用去掉扩展名的文件名 */
    static String title(File f) {
        String t = "";
        try { t = BookMeta.title(BookMeta.read(f), f.getName()); } catch (Throwable ignored) { }
        if (t == null || t.length() == 0) t = BookMeta.base(f.getName());
        return t;
    }

    /** 收件 id -> 放到本机的哪个文件（收件记录页用它显示书名、判断文件还在不在）。只留最近 100 条。 */
    private static void remember(Context c, int id, File out) {
        try {
            SharedPreferences p = Store.prefs(c, "home");
            JSONObject m = new JSONObject(p.getString("inbox_files", "{}"));
            m.put(String.valueOf(id), out.getAbsolutePath());
            if (m.length() > 100) {
                java.util.List<Integer> ids = new java.util.ArrayList<Integer>();
                java.util.Iterator<String> it = m.keys();
                while (it.hasNext()) try { ids.add(Integer.valueOf(it.next())); } catch (Exception ignored) { }
                java.util.Collections.sort(ids);
                for (int i = 0; i < ids.size() - 100; i++) m.remove(String.valueOf(ids.get(i)));
            }
            p.edit().putString("inbox_files", m.toString()).commit();
        } catch (Exception ignored) { }
    }

    static File localFile(Context c, int id) {
        if (id <= 0) return null;
        try {
            String path = new JSONObject(Store.prefs(c, "home").getString("inbox_files", "{}")).optString(String.valueOf(id), "");
            return path.length() > 0 ? new File(path) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isAllowedUrl(URL u) {
        if (u == null || !"https".equalsIgnoreCase(u.getProtocol())) return false;
        String host = u.getHost();
        return "veradroid.wenjin.jp".equalsIgnoreCase(host) || "dl.wenjin.jp".equalsIgnoreCase(host);
    }

    private static void download(String url, File out, String sha, long size) throws Exception {
        if (sha == null || !sha.matches("[0-9a-fA-F]{64}")) throw new Exception("缺少有效的 SHA-256 校验值");
        File dir = out.getParentFile();
        long usable = dir.getUsableSpace();
        if (usable < 64L * 1024 * 1024 || (size > 0 && size > usable - 64L * 1024 * 1024))
            throw new Exception("存储空间不够（剩余不足 64 MB）");
        HttpURLConnection h = null;
        InputStream in = null;
        FileOutputStream fo = null;
        File part = new File(dir, "." + out.getName() + ".part");
        boolean ok = false;
        try {
            if (size >= Dl.SEG_MIN) {
                URL headUrl = new URL(url);
                int headCode = -1;
                for (int hop = 0; hop < 4; hop++) {
                    if (!isAllowedUrl(headUrl)) throw new Exception("拒绝非受信任下载域名");
                    HttpURLConnection hh = (HttpURLConnection) headUrl.openConnection();
                    try {
                        hh.setInstanceFollowRedirects(false);
                        hh.setRequestMethod("HEAD");
                        hh.setConnectTimeout(15000); hh.setReadTimeout(15000);
                        hh.setRequestProperty("User-Agent", "VeraDroid/Inbox");
                        headCode = hh.getResponseCode();
                        if (headCode == 301 || headCode == 302 || headCode == 303 || headCode == 307 || headCode == 308) {
                            String loc = hh.getHeaderField("Location");
                            if (loc == null || loc.length() == 0) { headCode = -1; break; }
                            headUrl = new URL(headUrl, loc);
                            continue;
                        }
                        break;
                    } catch (Exception ignored) {
                        headCode = -1;
                        break;
                    } finally {
                        hh.disconnect();
                    }
                }
                if (headCode == 200 || headCode == 206) {
                    if (!isAllowedUrl(headUrl)) throw new Exception("拒绝非受信任下载域名");
                    Dl.clear(part);
                    Dl.fetchOnce(java.util.Collections.singletonList(headUrl.toString()), part, size, null);
                    if (dir.getUsableSpace() < 64L * 1024 * 1024) throw new Exception("存储空间不够（剩余不足 64 MB）");
                    if (part.length() != size) throw new Exception("文件大小不对");
                    if (!sha256File(part).equalsIgnoreCase(sha)) throw new Exception("SHA-256 校验失败");
                    part.setReadable(true, false);
                    if (!part.renameTo(out)) throw new Exception("保存收件文件失败");
                    out.setReadable(true, false);
                    ok = true;
                    return;
                }
            }
            URL cur = new URL(url);
            int code = -1;
            for (int hop = 0; hop < 4; hop++) {
                if (!isAllowedUrl(cur)) throw new Exception("拒绝非受信任下载域名");
                h = (HttpURLConnection) cur.openConnection();
                h.setInstanceFollowRedirects(false);
                h.setConnectTimeout(15000); h.setReadTimeout(180000);
                h.setRequestProperty("User-Agent", "VeraDroid/Inbox");
                code = h.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = h.getHeaderField("Location");
                    h.disconnect(); h = null;
                    if (loc == null || loc.length() == 0) throw new Exception("收件下载重定向无效");
                    cur = new URL(cur, loc);
                    continue;
                }
                break;
            }
            if (code != 200 || h == null) throw new Exception("收件下载失败 HTTP " + code);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            in = new BufferedInputStream(h.getInputStream(), 65536);
            fo = new FileOutputStream(part);
            byte[] b = new byte[65536]; int n; long done = 0, nextCheck = 1024 * 1024;
            while ((n = in.read(b)) > 0) {
                fo.write(b, 0, n); md.update(b, 0, n); done += n;
                if (done >= nextCheck) {
                    nextCheck = done + 1024 * 1024;
                    if (dir.getUsableSpace() < 64L * 1024 * 1024) throw new Exception("存储空间不够（剩余不足 64 MB）");
                }
            }
            fo.close(); fo = null;
            if (size > 0 && done != size) throw new Exception("文件大小不对");
            if (!hex(md.digest()).equalsIgnoreCase(sha)) throw new Exception("SHA-256 校验失败");
            part.setReadable(true, false);
            if (!part.renameTo(out)) throw new Exception("保存收件文件失败");
            out.setReadable(true, false);
            ok = true;
        } finally {
            if (fo != null) try { fo.close(); } catch (Exception ignored) { }
            if (in != null) try { in.close(); } catch (Exception ignored) { }
            if (h != null) try { h.disconnect(); } catch (Exception ignored) { }
            if (!ok) Dl.clear(part);
        }
    }

    private static String sha256File(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream fis = new BufferedInputStream(new java.io.FileInputStream(f), 65536);
        try {
            byte[] buf = new byte[65536]; int n;
            while ((n = fis.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            fis.close();
        }
        return hex(md.digest());
    }

    private static boolean isSeen(Context c, int id) {
        String s = Store.prefs(c, "home").getString("inbox_seen", "");
        if (s.length() == 0) return false;
        String needle = "," + id + ",";
        return ("," + s + ",").contains(needle);
    }

    private static void markSeen(Context c, int id) {
        SharedPreferences p = Store.prefs(c, "home");
        String cur = p.getString("inbox_seen", "");
        String[] parts = cur.length() == 0 ? new String[0] : cur.split(",");
        StringBuilder sb = new StringBuilder();
        int keep = Math.max(0, parts.length - 199);
        for (int i = keep; i < parts.length; i++) {
            if (parts[i].length() == 0 || parts[i].equals(String.valueOf(id))) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(parts[i]);
        }
        if (sb.length() > 0) sb.append(',');
        sb.append(id);
        p.edit().putString("inbox_seen", sb.toString()).commit();
    }

    private static void ack(String device, String token, int id) throws Exception {
        HttpURLConnection h = null;
        OutputStream o = null;
        try {
            byte[] body = ("device_id=" + enc(device) + "&token=" + enc(token)).getBytes("UTF-8");
            h = (HttpURLConnection) new URL(BASE + "/api/inbox/" + id + "/ack").openConnection();
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(10000); h.setReadTimeout(10000);
            h.setDoOutput(true); h.setRequestMethod("POST");
            h.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            o = h.getOutputStream(); o.write(body); o.close(); o = null;
            int code = h.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("收件确认失败 HTTP " + code);
        } finally {
            if (o != null) try { o.close(); } catch (Exception ignored) { }
            if (h != null) try { h.disconnect(); } catch (Exception ignored) { }
        }
    }

    private static JSONObject get(String url) throws Exception {
        HttpURLConnection h = null;
        InputStream in = null;
        int code;
        String body;
        try {
            h = (HttpURLConnection) new URL(url).openConnection();
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(15000); h.setReadTimeout(30000);
            h.setRequestProperty("User-Agent", "VeraDroid/Inbox");
            code = h.getResponseCode();
            in = code >= 400 ? h.getErrorStream() : h.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192]; int n;
            while (in != null && (n = in.read(b)) > 0) bo.write(b, 0, n);
            body = bo.toString("UTF-8");
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
            if (h != null) try { h.disconnect(); } catch (Exception ignored) { }
        }
        if (code >= 400) {
            String msg = "HTTP " + code;
            try {
                String e = new JSONObject(body).optString("error", "");
                if (e.length() > 0) msg = e;
            } catch (Exception ignored) { }
            throw new Exception(msg);
        }
        try {
            return new JSONObject(body);
        } catch (Exception je) {
            throw new Exception("服务器返回格式异常");
        }
    }

    private static File unique(File f) {
        if (!f.exists()) return f;
        String n = f.getName(); int dot = n.lastIndexOf('.');
        String base = dot > 0 ? n.substring(0, dot) : n, ext = dot > 0 ? n.substring(dot) : "";
        for (int i = 2; ; i++) { File x = new File(f.getParentFile(), base + "-" + i + ext); if (!x.exists()) return x; }
    }

    private static String safe(String s) {
        String n = (s == null ? "" : s).replaceAll("[^A-Za-z0-9._\\-\\u4e00-\\u9fff]", "_");
        if (n.length() > 100) n = n.substring(n.length() - 100);
        while (n.startsWith(".")) n = n.substring(1);
        if (n.length() == 0) n = "book.epub";
        return n;
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    private static String enc(String s) throws Exception { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); }
}
