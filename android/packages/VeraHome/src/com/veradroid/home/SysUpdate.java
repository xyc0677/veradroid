package com.veradroid.home;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 整机系统更新（宿主的 bootstrap，不是 VeraHome 自己的 APK 更新 {@link Update}）：
 * “检查系统更新”先问服务器最新版本，有新版本就把这之间每一版的更新内容列出来，用户自己选“更新”或“以后再说”，
 * 选了更新才让宿主开始（cmd fullupdate）。以前一点就直接开始下载、退出 Android。
 *
 * 线路按内核分（和宿主 auto-update.sh 一样）：5.x = PW6 包（/api/bootstrap），4.9 = 其他机型（bootstrap-k49.json），
 * 3.x / 4.1 = 老机型（bootstrap-legacy.json）；装的是按类别编的系统（$VD/image-class）时先看那个类别的版本。
 * 更新内容来自 /api/changelog?line=…&since=当前版本（服务器上的 changelog.json）；接口还没有时只显示版本号。
 *
 * 设置里“自动更新：自动安装 / 只提醒 / 关闭”存在宿主的 $VD/autoupdate（1 / notify / 0）。只提醒时宿主发现新版本
 * 只写 $VD/update.available，桌面回到前台时（{@link #maybeNotify}）弹出同一个对话框，每个版本只弹一次。
 * 容器里看不到 $VD：版本、类别、自动更新方式、发现的新版本都从宿主状态 ctl/status 读（status.sh 的 sysversion 等）。
 */
final class SysUpdate {
    /** 测试时可以让它问别的服务器（root 才能设：setprop debug.vd.updatebase http://测试服务器:端口），平时就是官网。 */
    private static String base() {
        try {
            String b = (String) Class.forName("android.os.SystemProperties").getMethod("get", String.class, String.class).invoke(null, "debug.vd.updatebase", "");
            if (b != null && b.matches("https?://[A-Za-z0-9.:-]+")) return b;
        } catch (Throwable ignored) { }
        return "https://veradroid.wenjin.jp";
    }
    private static final String VD = "/mnt/base-us/veradroid";
    static final String[] MODE_L = { "自动安装", "只提醒", "关闭" };
    static final String[] MODE_V = { "1", "notify", "0" };
    static final String[] CH_L = { "正式版（稳定推荐）", "测试版（抢先体验）" };
    static final String[] CH_V = { "stable", "beta" };
    private static final java.util.concurrent.atomic.AtomicBoolean BUSY = new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile long lastNetKickMs = 0L;

    private SysUpdate() { }

    static String readLine(String path) {
        try {
            File f = new File(path);
            if (!f.isFile()) return null;
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            try { String s = r.readLine(); return s == null ? null : s.trim(); } finally { r.close(); }
        } catch (Throwable t) { return null; }
    }

    /** 宿主写的状态（ctl/status）：容器里看不到 $VD，系统版本、自动更新方式都从这里来。 */
    private static String st(String key) {
        String v = HostLink.kv(HostLink.CTL + "status").get(key);
        return v == null ? "" : v.trim();
    }

    /** 现在装的系统版本（宿主状态里的 sysversion = $VD/version）；老宿主没有这一项时返回 null。 */
    static String current() {
        String v = st("sysversion");
        return v.matches("[0-9]+(\\.[0-9]+){0,3}") ? v : null;
    }

    /** pw6 / k49 / legacy：按内核版本，和宿主 auto-update.sh 的判断一样。 */
    static String line() {
        String k = System.getProperty("os.version", "");
        if (k.startsWith("3.") || k.startsWith("4.1.")) return "legacy";
        if (k.startsWith("4.9.") || k.startsWith("4.")) return "k49";
        return "pw6";
    }

    private static String appendAuth(String url, Context ctx) {
        if (ctx == null) return url;
        try {
            StringBuilder sb = new StringBuilder(url);
            String did = Update.deviceId(ctx);
            if (did != null && did.length() > 0) {
                sb.append(sb.indexOf("?") >= 0 ? "&device_id=" : "?device_id=").append(StoreNet.enc(did));
            }
            String tok = Token.get(ctx);
            if (tok != null && tok.length() > 0) {
                sb.append(sb.indexOf("?") >= 0 ? "&token=" : "?token=").append(StoreNet.enc(tok));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return url;
        }
    }

    /** 更新通道：从宿主 /dev/kfb/settings 读 UPDATE_CHANNEL，仅 "beta" 返回 "beta"，其余返回 "stable"。 */
    static String channel() {
        String v = HostLink.kv(HostLink.KFB + "settings").get("UPDATE_CHANNEL");
        return "beta".equals(v != null ? v.trim() : "") ? "beta" : "stable";
    }

    static boolean isBeta() {
        return "beta".equals(channel());
    }

    static int channelIndex() {
        return isBeta() ? 1 : 0;
    }

    private static String metaUrl(Context ctx, String line, boolean beta) {
        long t = System.currentTimeMillis() / 1000;
        if (beta) {
            if ("legacy".equals(line)) return appendAuth(base() + "/static/bootstrap-legacy-beta.json?t=" + t, ctx);
            if ("k49".equals(line)) return appendAuth(base() + "/static/bootstrap-k49-beta.json?t=" + t, ctx);
            return appendAuth(base() + "/api/bootstrap?channel=beta&t=" + t, ctx);
        }
        if ("legacy".equals(line)) return appendAuth(base() + "/static/bootstrap-legacy.json?t=" + t, ctx);
        if ("k49".equals(line)) return appendAuth(base() + "/static/bootstrap-k49.json?t=" + t, ctx);
        return appendAuth(base() + "/api/bootstrap?t=" + t, ctx);
    }

    /** 点分版本号：a 比 b 新。 */
    /** "2.0.102" → "2.0."：同一条版本线。 */
    static String series(String v) {
        int k = v == null ? -1 : v.lastIndexOf('.');
        return k > 0 ? v.substring(0, k + 1) : String.valueOf(v);
    }

    /** 最后一段减 n（不小于 0）："2.0.102", 6 → "2.0.96"。 */
    static String older(String v, int n) {
        try {
            int k = v.lastIndexOf('.');
            return v.substring(0, k + 1) + Math.max(0, Integer.parseInt(v.substring(k + 1)) - n);
        } catch (Throwable t) { return "0"; }
    }

    static boolean newer(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = 0, q = 0;
            try { p = i < x.length ? Integer.parseInt(x[i]) : 0; } catch (NumberFormatException ignored) { }
            try { q = i < y.length ? Integer.parseInt(y[i]) : 0; } catch (NumberFormatException ignored) { }
            if (p != q) return p > q;
        }
        return false;
    }

    private static final class ServerErrorException extends Exception {
        ServerErrorException(String msg) { super(msg); }
    }

    private static final class HostFetchResult {
        final boolean handled;
        final String body;
        HostFetchResult(boolean handled, String body) { this.handled = handled; this.body = body; }
    }

    private static String parseResponse(Context ctx, int code, String raw) throws Exception {
        if (code == 401 || code == 403) {
            JSONObject j = null;
            try { j = new JSONObject(raw); } catch (Throwable ignored) { }
            String ec = j != null ? j.optString("code", "") : "";
            String em = j != null ? j.optString("error", "") : "";
            if (j != null && ("bind_required".equals(ec) || "token_invalid".equals(ec))) {
                if (ctx != null) Token.clear(ctx);
                throw new BindGate.BindRequiredException(em.length() > 0 ? em : BindGate.OTA_REASON_TEXT);
            }
            if (j != null && ("ip_blocked".equals(ec) || em.length() > 0)) {
                throw new ServerErrorException(em.length() > 0 ? em : "当前网络访问受限，请稍后再试");
            }
            throw new Exception("HTTP " + code);
        }
        if (code >= 500) throw new java.io.IOException("HTTP " + code);
        if (code >= 400) return null;
        return raw;
    }

    private static String getDirect(Context ctx, String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(12000); h.setReadTimeout(18000);
        h.setUseCaches(false);
        h.setRequestProperty("User-Agent", "VeraDroid/SysUpdate");
        h.setRequestProperty("Connection", "close");
        h.setRequestProperty("Cache-Control", "no-cache");
        InputStream in = null;
        try {
            int code = h.getResponseCode();
            in = code >= 400 ? h.getErrorStream() : h.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192]; int n;
            while (in != null && (n = in.read(b)) > 0 && bo.size() < 512 * 1024) bo.write(b, 0, n);
            return parseResponse(ctx, code, bo.toString("UTF-8"));
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
            h.disconnect();
        }
    }

    private static void kickHostNetHeal() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastNetKickMs < 10000L) return;
        lastNetKickMs = now;
        try { HostLink.cmd("netcheck"); } catch (Throwable ignored) { }
    }

    private static HostFetchResult getViaHost(Context ctx, String url) throws Exception {
        if (ctx == null) return new HostFetchResult(false, null);
        HostLink.init(ctx);
        byte[] rawBytes = HostReq.run(ctx, "updatefetch", null, url, 25000L);
        if (rawBytes == null || rawBytes.length == 0) return new HostFetchResult(false, null);
        String text = new String(rawBytes, "UTF-8");
        int nl = text.indexOf('\n');
        String first = (nl >= 0 ? text.substring(0, nl) : text).trim();
        if (!first.startsWith("http=")) return new HostFetchResult(false, null);
        int code;
        try { code = Integer.parseInt(first.substring(5).trim()); }
        catch (NumberFormatException e) { return new HostFetchResult(false, null); }
        String body = nl >= 0 ? text.substring(nl + 1) : "";
        return new HostFetchResult(true, parseResponse(ctx, code, body));
    }

    private static String get(Context ctx, String url) throws Exception {
        Exception firstErr;
        try {
            return getDirect(ctx, url);
        } catch (BindGate.BindRequiredException be) {
            throw be;
        } catch (ServerErrorException se) {
            throw se;
        } catch (Exception e) {
            firstErr = e;
        }
        // #517：长时间锁屏唤醒后容器内可能遇到半开 socket / DNS 负缓存 / slirp 异常，触发宿主网络自愈并优先走宿主 curl 兜底
        kickHostNetHeal();
        try {
            HostFetchResult hr = getViaHost(ctx, url);
            if (hr.handled) return hr.body;
        } catch (BindGate.BindRequiredException be) {
            throw be;
        } catch (ServerErrorException se) {
            throw se;
        } catch (Exception ignored) { }
        // 老宿主或宿主侧暂未恢复时：短暂退避后再尝试一次容器直连
        try { Thread.sleep(1800L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        try {
            return getDirect(ctx, url);
        } catch (BindGate.BindRequiredException be) {
            throw be;
        } catch (ServerErrorException se) {
            throw se;
        } catch (Exception secondErr) {
            throw secondErr != null ? secondErr : firstErr;
        }
    }

    static final class Info {
        String current, latest, line, error, bindError;
        boolean beta;
        List<JSONObject> entries;   // null = 服务器还没有 /api/changelog 或读不到
    }

    /** 后台线程：仅查最新系统版本号（不拉 changelog），供 WebAdmin.updateInfo() 复用一致的 imageclass + 内核线路逻辑。 */
    static String latestVersion(Context ctx) {
        String icJson = null, famJson = null;
        boolean beta = isBeta();
        String ic = st("imageclass");
        if (ic.matches("[A-Za-z0-9_-]{1,32}")) {
            String suffix = beta ? "-beta.json?t=" : ".json?t=";
            try { icJson = get(ctx, appendAuth(base() + "/static/bootstrap-" + ic + suffix + System.currentTimeMillis() / 1000, ctx)); }
            catch (Throwable ignored) { }
        }
        try { famJson = get(ctx, metaUrl(ctx, line(), beta)); }
        catch (Throwable ignored) { }
        String icVer = "", famVer = "";
        if (icJson != null) try { icVer = new JSONObject(icJson).optString("version", ""); } catch (Throwable ignored) { }
        if (famJson != null) try { famVer = new JSONObject(famJson).optString("version", ""); } catch (Throwable ignored) { }
        if (icVer.length() > 0 && (famVer.length() == 0 || !newer(famVer, icVer))) return icVer;
        return famVer.length() > 0 ? famVer : null;
    }

    /** 后台线程：最新版本 + 两版之间的更新内容。 */
    static Info fetch(Context ctx) {
        Info i = new Info();
        i.current = current();
        i.line = line();
        i.beta = isBeta();
        try {
            String icJson = null, famJson = null;
            BindGate.BindRequiredException bindReq = null;
            String serverErr = null;
            String ic = st("imageclass");
            if (ic.matches("[A-Za-z0-9_-]{1,32}")) {
                String suffix = i.beta ? "-beta.json?t=" : ".json?t=";
                try { icJson = get(ctx, appendAuth(base() + "/static/bootstrap-" + ic + suffix + System.currentTimeMillis() / 1000, ctx)); }
                catch (BindGate.BindRequiredException be) { bindReq = be; }
                catch (ServerErrorException se) { serverErr = se.getMessage(); }
                catch (Throwable ignored) { }
            }
            try { famJson = get(ctx, metaUrl(ctx, i.line, i.beta)); }
            catch (BindGate.BindRequiredException be) { bindReq = be; }
            catch (ServerErrorException se) { serverErr = se.getMessage(); }
            catch (Throwable ignored) { }
            String icVer = "", famVer = "";
            if (icJson != null) try { icVer = new JSONObject(icJson).optString("version", ""); } catch (Throwable ignored) { }
            if (famJson != null) try { famVer = new JSONObject(famJson).optString("version", ""); } catch (Throwable ignored) { }
            if (icJson == null && famJson == null) {
                if (bindReq != null) { i.bindError = bindReq.getMessage(); return i; }
                if (serverErr != null && serverErr.length() > 0) { i.error = serverErr; return i; }
                i.error = "连不上更新服务器";
                return i;
            }
            // 同时核对按类别清单与家族清单，取版本更新者，避免类别清单滞后导致误报“已是最新版本”
            if (icVer.length() > 0 && (famVer.length() == 0 || !newer(famVer, icVer))) i.latest = icVer;
            else i.latest = famVer;
            if (i.latest.length() == 0) { i.error = "服务器没有给出版本号"; return i; }
            if (i.current == null) return i;   // 老宿主不报版本：只能给出最新版本号
            // 已是最新：也把最近几版改了什么拉下来（群里常问“更新了什么”，以前这里只说版本号）
            boolean upToDate = !newer(i.latest, i.current);
            try {
                String since = upToDate ? older(i.current, 6) : i.current;
                String cl = get(ctx, appendAuth(base() + "/api/changelog?line=" + i.line + "&since=" + java.net.URLEncoder.encode(since, "UTF-8"), ctx));
                if (cl != null) {
                    JSONArray a = new JSONObject(cl).optJSONArray("entries");
                    if (a != null) {
                        i.entries = new ArrayList<JSONObject>();
                        String pre = series(i.current);
                        for (int k = 0; k < a.length(); k++) {
                            JSONObject e = a.optJSONObject(k);
                            if (e == null) continue;
                            String v = e.optString("version", "0");
                            // 服务器按版本号比大小，三条线的条目混在一起（2.0.x / 2.10.x / 0.9.x）：只留本机这条线的
                            if (!series(v).equals(pre)) continue;
                            if (!newer(v, i.latest)) i.entries.add(e);
                        }
                        if (upToDate && i.entries.size() > 5) i.entries = new ArrayList<JSONObject>(i.entries.subList(0, 5));
                    }
                }
            } catch (Throwable ignored) { }
        } catch (Throwable t) { i.error = "检查失败，请检查网络"; }
        return i;
    }

    /** “检查系统更新”：查完再弹对话框（有新版本：更新内容 + 更新 / 以后再说；没有：说一声）。 */
    static void check(final Activity a) {
        HostLink.init(a);
        if (running()) { progress(a, null); return; }   // 已经在更新：不再查一遍、不再开第二个安装器，直接看进度
        if (!BindGate.ensureBound(a, "系统更新", BindGate.OTA_REASON_TEXT, new Runnable() {
            @Override public void run() { check(a); }
        })) return;
        if (!BUSY.compareAndSet(false, true)) { VeraToast.show(a, "正在检查更新…"); return; }
        VeraToast.show(a, "正在检查系统更新…");
        new Thread(new Runnable() { @Override public void run() {
            final Info i;
            try { i = fetch(a.getApplicationContext()); } finally { BUSY.set(false); }
            new Handler(Looper.getMainLooper()).post(new Runnable() { @Override public void run() {
                if (a.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && a.isDestroyed())) return;
                if (i.bindError != null) {
                    BindGate.showBindDialog(a, "系统更新", i.bindError, new Runnable() {
                        @Override public void run() { check(a); }
                    });
                    return;
                }
                if (i.error != null) {
                    // 设置的二级页面里没有顶部状态栏，看不到 Wi-Fi 开没开，只看到“检查失败”（#151）：没开就直接说，并给个按钮
                    if ("0".equals(st("wifi"))) {
                        new VeraDialog.Builder(a).title("Wi-Fi 没有打开").message("检查更新要联网。打开 Wi-Fi 以后会自动再检查一次。")
                            .negative("取消", null)
                            .positive("打开 Wi-Fi", new Runnable() { @Override public void run() {
                                HostLink.cmd("wifi 1");
                                VeraToast.show(a, "正在打开 Wi-Fi，连上后自动检查更新…");
                                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() { @Override public void run() {
                                    if (!a.isFinishing()) check(a);
                                } }, 12000);
                            } }).show();
                        return;
                    }
                    VeraToast.show(a, i.error); return;
                }
                if (i.current != null && !newer(i.latest, i.current)) {
                    StringBuilder m = new StringBuilder("现在装的是 " + i.current + "，服务器上最新的也是 " + i.latest + "。");
                    if (i.entries != null && !i.entries.isEmpty()) {
                        m.append("\n\n最近更新了：");
                        for (JSONObject e : i.entries) {
                            m.append("\n\n").append(e.optString("version")).append("  ").append(e.optString("title"));
                            JSONArray it = e.optJSONArray("items");
                            if (it != null) for (int k = 0; k < it.length(); k++) m.append("\n· ").append(it.optString(k));
                        }
                    }
                    new VeraDialog.Builder(a).title("已是最新版本").message(m.toString()).positive("好", null).show();
                    return;
                }
                show(a, i);
            } });
        } }, "sysupdate-check").start();
    }

    /** 自动更新选了“只提醒”（或开着自动更新却一直没机会装）、宿主发现了新版本：回到桌面时弹一次（同一个版本点过“以后再说”就不再弹）。 */
    static void maybeNotify(final Activity a) {
        HostLink.init(a);
        final String v = st("update_available"), cur = current();
        // 自动更新开着时宿主也会写 update_available：用户一直待在 Android 里，新版本等了 24 小时还没机会装（#189）
        if (v.length() == 0 || cur == null || !newer(v, cur) || "0".equals(st("autoupdate"))) return;
        final SharedPreferences p = Store.prefs(a, "home");
        if (v.equals(p.getString("sysupdate_later", ""))) return;
        if (!BUSY.compareAndSet(false, true)) return;
        new Thread(new Runnable() { @Override public void run() {
            final Info i;
            try { i = fetch(a.getApplicationContext()); } finally { BUSY.set(false); }
            new Handler(Looper.getMainLooper()).post(new Runnable() { @Override public void run() {
                if (a.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && a.isDestroyed())
                    || i.bindError != null || i.error != null || i.latest == null || i.current == null || !newer(i.latest, i.current)) return;
                if (i.latest.equals(p.getString("sysupdate_later", ""))) return;
                show(a, i);
            } });
        } }, "sysupdate-notify").start();
    }

    private static void show(final Activity a, final Info i) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        if (i.entries == null || i.entries.isEmpty()) {
            box.addView(text(a, "更新内容暂时拿不到，可以在官网的“更新日志”页看。", 16, false, 0));
        } else {
            for (JSONObject e : i.entries) {
                String title = e.optString("title", "");
                int colon = title.indexOf('：');
                String head = e.optString("version", "") + "  ·  " + e.optString("date", "");
                box.addView(text(a, head, 17, true, 10));
                if (colon > 0 && colon + 1 < title.length()) box.addView(text(a, title.substring(colon + 1), 16, true, 2));
                JSONArray items = e.optJSONArray("items");
                if (items != null) for (int k = 0; k < items.length(); k++) box.addView(text(a, "· " + items.optString(k), 15, false, 4));
            }
        }
        box.addView(text(a, "更新时会短暂退出 Android；数据、书架、绑定账号都保留。有增量补丁时只下载变了的部分。", 13, false, 14));
        // 更新前备份关着（设置 → 设备与更新 → 更新前备份）：更新前说清楚
        if (BackupActivity.off()) box.addView(text(a, "更新前备份已关闭：这次不备份，更新出问题时无法恢复。可以在 设置 › 设备与更新 › 更新前备份 里打开。", 15, true, 10));
        else {   // 群反馈：每次更新备份书库都很久、事先不知道能改 —— 在这里直接说并能点开改（最多备份 1 分钟，超时自动改轻量）
            TextView bk = text(a, "更新前备份：" + BackupActivity.MODE_L[BackupActivity.mode()] + "（最多 1 分钟）。嫌慢点这里改成“只备份设置和阅读进度” ›", 14, false, 10);
            bk.setOnClickListener(new View.OnClickListener() { @Override public void onClick(final View v) {
                BackupActivity.choose(a, new Runnable() { @Override public void run() {
                    ((TextView) v).setText(L.t("更新前备份：" + BackupActivity.MODE_L[BackupActivity.mode()] + "（点这里再改 ›）"));
                } });
            } });
            box.addView(bk);
        }
        // 更新内容放在固定高度的一块里一页一页翻（划动或点“上一页 / 下一页”），“更新 / 以后再说”一直在下面看得见
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        final PageScrollView sv = new PageScrollView(a);
        sv.addView(box);
        int h = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.5f);
        wrap.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, h));
        LinearLayout nav = new LinearLayout(a);
        nav.setGravity(android.view.Gravity.CENTER_VERTICAL);
        final TextView pg = Ui.text(a, "", 14, false);
        pg.setGravity(android.view.Gravity.CENTER);
        final Runnable label = new Runnable() { @Override public void run() {
            int n = sv.pages();
            pg.setText(L.t(n > 1 ? sv.currentPage() + " / " + n + " 页" : ""));
        } };
        nav.addView(Ui.button(a, "上一页", 15, false, new View.OnClickListener() { @Override public void onClick(View v) { if (sv.page(-1)) sv.firePage(); } }));
        nav.addView(pg, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        nav.addView(Ui.button(a, "下一页", 15, false, new View.OnClickListener() { @Override public void onClick(View v) { if (sv.page(1)) sv.firePage(); } }));
        wrap.addView(nav);
        sv.setOnPage(label);
        sv.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() { label.run(); }
        });
        new VeraDialog.Builder(a)
            .title((i.beta ? "测试版 " : "新版本 ") + i.latest)
            .message((i.current == null ? "这次更新的内容：" : "现在是 " + i.current + "。这次更新的内容：") + (BackupActivity.off() ? "\n（更新前备份已关闭，更新出问题时无法恢复）" : ""))
            .view(wrap)
            .negative("以后再说", new Runnable() { @Override public void run() {
                Store.prefs(a, "home").edit().putString("sysupdate_later", i.latest).apply();
            } })
            .positive("更新", new Runnable() { @Override public void run() {
                HostLink.init(a);
                if (!BindGate.ensureBound(a, "系统更新", BindGate.OTA_REASON_TEXT, new Runnable() {
                    @Override public void run() {
                        if (a.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && a.isDestroyed())) return;
                        HostLink.init(a);
                        HostLink.cmd("fullupdate");
                        progress(a, i.latest);
                    }
                })) return;
                HostLink.cmd("fullupdate");
                progress(a, i.latest);
            } }).show();
    }

    /** 系统更新正在进行（宿主的 ctl/update.status 一小时内有进展）。 */
    static boolean running() {
        Map<String, String> m = TaskCards.read(TaskCards.UPDATE);
        return TaskCards.active(m.get("state")) && TaskCards.now() - TaskCards.num(m, "time", 0) < 3600;
    }

    /**
     * 点了“更新”以后马上给看得见的进度（用户诊断，KT6：以前只弹一句“几秒后会退出”，可安装器要先在后台
     * 下载、核对，慢网下二三十分钟 Android 都不退出，看上去就是“点了更新一直没反应”，有人就去重装了）。
     * 对话框里放的就是“设备与关于”页那张进度卡片（跟着 ctl/update.status 走，出错时写明代码和原因）。
     */
    static void progress(final Activity a, String latest) {
        if (a.isFinishing()) return;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(text(a, (latest == null ? "系统更新" : "更新到 " + latest) + "：先在后台下载和核对（网速慢时要十几分钟，这期间可以照常用），"
            + "都好了才退出 Android 安装，装完自动回来。关掉这个窗口不影响更新，进度也可以在 设置 › 设备与关于 里看。", 15, false, 0));
        final TextView waitHint = text(a, "正在通知宿主开始更新，请稍候…", 15, true, 12);
        box.addView(waitHint);
        final long minTimeSec = latest != null ? System.currentTimeMillis() / 1000L : 0L;
        final TaskCards.Update card = new TaskCards.Update(a, false, minTimeSec);
        box.addView(card, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        final Handler h = new Handler(Looper.getMainLooper());
        final long startAt = android.os.SystemClock.uptimeMillis();
        final Runnable check = new Runnable() {
            @Override public void run() {
                if (card.getVisibility() == View.VISIBLE) {
                    waitHint.setVisibility(View.GONE);
                    return;
                }
                if (android.os.SystemClock.uptimeMillis() - startAt >= 15000L) {
                    waitHint.setText(L.t("超过 15 秒未收到宿主响应：请尝试重启 VeraDroid 或检查网络连接后再试。"));
                    waitHint.setVisibility(View.VISIBLE);
                    h.postDelayed(this, 1000L);
                    return;
                }
                h.postDelayed(this, 500L);
            }
        };
        box.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { h.post(check); }
            @Override public void onViewDetachedFromWindow(View v) { h.removeCallbacksAndMessages(null); }
        });
        new VeraDialog.Builder(a).title("正在更新").view(box).positive("在后台继续", null).show();
    }

    private static TextView text(Activity a, String s, float sp, boolean bold, int topDp) {
        TextView t = Ui.text(a, s, sp, bold);
        t.setTextColor(Color.BLACK);
        t.setPadding(0, Ui.dp(a, topDp), 0, 0);
        return t;
    }

    // ------------------------------------------------------------------ 回到上一版（宿主 rollback.sh）

    /** 能回到哪个版本：宿主开机完成后写 ctl/rollback.avail（更新后旧版保留一天）；没有就是 null */
    static String rollbackTo() {
        String v = HostLink.kv(HostLink.CTL + "rollback.avail").get("to");
        return v == null || !v.matches("[0-9A-Za-z._-]{1,40}") ? null : v;
    }

    static void rollbackDialog(final Activity a) {
        final String to = rollbackTo();
        if (to == null) {
            new VeraDialog.Builder(a).title("回到上一版")
                .message("现在没有可以回去的旧版本。\n更新后旧版本只保留一天（新版本正常用满一天后清掉）；Kindle 自带存储较小的机型（KT5、KT6、PW5）更新时不保留旧版本。\n需要的话可以用旧版本的离线包重新安装。")
                .positive("知道了", null).show();
            return;
        }
        String cur = current();
        new VeraDialog.Builder(a).title("回到上一版")
            .message("从 " + (cur == null ? "现在的版本" : cur) + " 回到 " + to + "。\n\n· 只换回系统程序，书、应用和应用里的数据都不动。\n· VeraDroid 会重新启动，第一次开机要重新优化应用，可能要几分钟。\n· 自动更新会改成“只提醒”，免得马上又装回去；以后可以在这里改回来。")
            .negative("取消", null)
            .positive("回到 " + to, new Runnable() {
                @Override public void run() {
                    VeraToast.show(a, "正在回到 " + to + "，VeraDroid 马上重新启动…");
                    HostLink.cmd("rollback");
                }
            }).show();
    }

    // ------------------------------------------------------------------ 设置：自动更新（宿主的 $VD/autoupdate）

    /** 现在的自动更新方式（MODE_V 里的下标）；读不到按“自动安装”（宿主默认）。 */
    static int mode() {
        String v = st("autoupdate");
        if ("0".equals(v)) return 2;
        if ("notify".equals(v)) return 1;
        return 0;
    }

    /** 选自动更新方式：交给宿主（管理请求 autoupdate，只认 VeraHome 自己的请求）。done 在主线程跑，参数是结果说明。 */
    static void setMode(final Activity a, final int idx, final View.OnClickListener done) {
        new Thread(new Runnable() { @Override public void run() {
            byte[] r = HostReq.run(a, "autoupdate", MODE_V[idx], null, 15000);
            final boolean ok = r != null && new String(r).contains("ok=1");
            new Handler(Looper.getMainLooper()).post(new Runnable() { @Override public void run() {
                VeraToast.show(a.getApplicationContext(), ok ? "自动更新：" + MODE_L[idx] : "没能改自动更新设置（宿主没有回应）");
                HostLink.cmd("status");
                if (done != null) {
                    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override public void run() { if (!a.isFinishing()) done.onClick(null); }
                    }, 1200);
                }
            } });
        } }, "sysupdate-mode").start();
    }

    /** 切换更新通道（stable / beta）：通过管理请求 updatechannel 持久化写入宿主配置并同步 $VD/channel。 */
    static void setChannel(final Activity a, final String ch, final View.OnClickListener done) {
        final String val = "beta".equals(ch) ? "beta" : "stable";
        final String label = "beta".equals(val) ? CH_L[1] : CH_L[0];
        new Thread(new Runnable() { @Override public void run() {
            byte[] r = HostReq.run(a, "updatechannel", val, null, 15000);
            final boolean ok = r != null && new String(r).contains("ok=1");
            new Handler(Looper.getMainLooper()).post(new Runnable() { @Override public void run() {
                VeraToast.show(a.getApplicationContext(), ok ? "更新通道：" + label : "没能切换更新通道（宿主没有回应）");
                HostLink.cmd("status");
                if (done != null) {
                    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override public void run() { if (!a.isFinishing()) done.onClick(null); }
                    }, 800);
                }
            } });
        } }, "sysupdate-channel").start();
    }

    /** 弹出双选项对话框切换更新通道，切换完成后回调 done 刷新当前设置页。 */
    static void chooseChannel(final Activity a, final Runnable done) {
        new VeraDialog.Builder(a).title("更新通道")
            .message("正式版经过完整验证，适合日常稳定使用；测试版可抢先体验新功能与修复。")
            .items(CH_L, new VeraDialog.OnPick() {
                @Override public void onPick(int which) {
                    setChannel(a, CH_V[which], done == null ? null : new View.OnClickListener() {
                        @Override public void onClick(View x) { done.run(); }
                    });
                }
            }).selected(channelIndex()).negative("取消", null).show();
    }
}
