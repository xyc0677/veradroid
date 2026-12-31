package com.veradroid.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.util.Map;

/**
 * 社区共享的应用显示方案（功能清单 ★2）。
 *
 * - 分享：用户在“应用显示设置”里存了一个应用的刷新 / 对比度等设置，同意过分享的话匿名传上去（只有包名、机型、设置值；
 *   服务器按设备去重，一台设备一票）。第一次存时问一次要不要分享。
 * - 使用：第一次打开一个应用、它又没有用户自己的设置时，问服务器“同机型用户最常用的那套”（至少 3 台设备、占多数才给），
 *   有就用上并提示一句；在应用显示设置里点“恢复默认”就还原。可以在设置里关。
 * 只认显示相关的几个键（ALLOWED），值只能是短数字：别人传什么奇怪的东西过来也用不上。
 */
final class CommunityProf {
    private CommunityProf() { }

    static final String[] ALLOWED = { "KFB_SMOOTH", "KFB_MODE", "KFB_FLASH", "KFB_CONTRAST", "KFB_SCROLLDU", "KFB_IMG", "KFB_LIGHTF", "KFB_DARKEN", "KFB_ANIM_MODE" };
    static final String SHARE_KEY = "cprof_share";   // 没有这个键 = 还没问过
    static final String USE_KEY = "cprof_use";
    private static final long RETRY = 7L * 24 * 3600 * 1000;

    private static SharedPreferences p(Context c) { return Store.prefs(c, "home"); }

    /** 只留显示相关的键、短数字值；没有剩下的返回 ""。 */
    static String clean(String spec) {
        StringBuilder b = new StringBuilder();
        Map<String, String> m = AppProf.parse(spec);
        for (String k : ALLOWED) {
            String v = m.get(k);
            if (v == null || !v.matches("[0-9]{1,3}(\\.[0-9]{1,2})?")) continue;
            if (b.length() > 0) b.append(';');
            b.append(k).append('=').append(v);
        }
        return b.toString();
    }

    /**
     * 社区那套（只有几个显示键）叠在这个应用现在的内置推荐上再存：用户的一行整体代替内置的一行（appprof.sh），
     * 以前只存社区的几个键，内置推荐里的 OEC_*（关惯性、黑边弹窗……）、KFB_SCROLLDU 等就跟着没了。
     * 和内置一样的值宿主照内置推荐处理（用户全局设过就听全局的），不一样的才算这个应用单独的。
     */
    static String overBuiltin(String builtin, String community) {
        Map<String, String> m = AppProf.parse(builtin);
        Map<String, String> c = AppProf.parse(community);
        if (c.containsKey("KFB_SMOOTH") || c.containsKey("KFB_MODE")) { m.remove("KFB_SMOOTH"); m.remove("KFB_MODE"); }   // 两套刷新档位不混
        m.putAll(c);
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) {
            if (b.length() > 0) b.append(';');
            b.append(e.getKey()).append('=').append(e.getValue());
        }
        return b.toString();
    }

    /** “应用优化”里点了“恢复默认”：用过社区那套的应用以后不再自动套用（以前 7 天后重试，社区的设置又回来了）。 */
    static void declined(Context c, String pkg) {
        if (c == null || pkg == null || pkg.length() == 0) return;
        SharedPreferences sp = p(c.getApplicationContext());
        if (!sp.contains("cprof_applied_" + pkg)) return;
        sp.edit().putLong("cprof_try_" + pkg, Long.MAX_VALUE).remove("cprof_applied_" + pkg).apply();
    }

    static boolean asked(Context c) { return p(c).contains(SHARE_KEY); }
    static boolean sharing(Context c) { return p(c).getBoolean(SHARE_KEY, false); }
    static boolean using(Context c) { return p(c).getBoolean(USE_KEY, true); }

    private static String json(String s) { return org.json.JSONObject.quote(s == null ? "" : s); }

    /** 存了一个应用的设置以后调（任何线程）：同意过分享才传。spec 为空 = 撤回这台设备对这个应用的那一票。 */
    static void share(final Context c, final String pkg, final String spec) {
        final Context app = c.getApplicationContext();
        if (!sharing(app) || pkg == null || pkg.length() == 0) return;
        new Thread(new Runnable() { @Override public void run() {
            try {
                String body = "{\"device_id\":" + json(Update.deviceId(app)) + ",\"pkg\":" + json(pkg) + ",\"model\":" + json(Update.model(app))
                    + ",\"spec\":" + json(clean(spec)) + "}";
                java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(StoreNet.base() + "/api/appprof/share").openConnection();
                try {
                    h.setRequestMethod("POST"); h.setDoOutput(true); h.setConnectTimeout(10000); h.setReadTimeout(15000);
                    h.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    byte[] b = body.getBytes("UTF-8");
                    h.setFixedLengthStreamingMode(b.length);
                    java.io.OutputStream os = h.getOutputStream();
                    try { os.write(b); } finally { os.close(); }
                    h.getResponseCode();
                } finally { h.disconnect(); }
            } catch (Throwable t) { android.util.Log.w("CommunityProf", "share: " + t.getMessage()); }
        } }, "cprof-share").start();
    }

    /** 第一次打开应用显示设置页时问一次要不要分享（之后存设置时按答案分享）。 */
    static void askOnce(final android.app.Activity a) {
        if (asked(a)) return;
        new VeraDialog.Builder(a).title("匿名分享这套设置？")
            .message("把这个应用的显示设置（只有应用包名、机型和设置值，不含账号和设备信息）分享出去。同机型的人第一次打开这个应用时，"
                + "会自动用大家最常用的那一套。以后可以在 设置 › 应用显示设置 里关。")
            .positive("分享", new Runnable() { @Override public void run() { p(a).edit().putBoolean(SHARE_KEY, true).apply(); } })
            .negative("不分享", new Runnable() { @Override public void run() { p(a).edit().putBoolean(SHARE_KEY, false).apply(); } })
            .show();
    }

    /** 打开一个应用前调（AppProf.prepareLaunch）：没有用户设置、没试过的才去问。 */
    static void maybeApply(Context c, final String pkg) {
        final Context app = c.getApplicationContext();
        if (!AppProf.host() || !using(app) || pkg == null || pkg.length() == 0) return;
        final SharedPreferences sp = p(app);
        long tried = sp.getLong("cprof_try_" + pkg, 0);
        if (tried == Long.MAX_VALUE || System.currentTimeMillis() - tried < RETRY) return;   // MAX = 用户恢复过默认（declined）
        String[] cur = AppProf.table().get(pkg);
        if (cur != null && cur[0].indexOf('u') >= 0) return;   // 用户自己设过：不动
        sp.edit().putLong("cprof_try_" + pkg, System.currentTimeMillis()).apply();
        new Thread(new Runnable() { @Override public void run() {
            try {
                String url = StoreNet.base() + "/api/appprof/top?pkg=" + java.net.URLEncoder.encode(pkg, "UTF-8") + "&model=" + java.net.URLEncoder.encode(Update.model(app), "UTF-8");
                java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                String txt;
                try {
                    h.setConnectTimeout(8000); h.setReadTimeout(10000);
                    if (h.getResponseCode() != 200) return;
                    java.io.InputStream in = h.getInputStream();
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    try { byte[] buf = new byte[2048]; int n; while ((n = in.read(buf)) > 0 && bo.size() < 16384) bo.write(buf, 0, n); } finally { in.close(); }
                    txt = bo.toString("UTF-8");
                } finally { h.disconnect(); }
                org.json.JSONObject o = new org.json.JSONObject(txt);
                final String spec = clean(o.optString("spec", ""));
                final int n = o.optInt("count", 0);
                if (spec.length() == 0 || n < 3) return;
                Map<String, String[]> t = AppProf.table();
                String[] now = t.get(pkg);
                if (now != null && now[0].indexOf('u') >= 0) return;   // 这几秒里用户自己设了
                AppProf.save(pkg, overBuiltin(AppProf.lookup(t, pkg)[1], spec));
                sp.edit().putString("cprof_applied_" + pkg, spec).apply();
                if (pkg.equals(HostService.profPkg)) AppProf.fg(pkg);   // 已经在前台：马上按新设置刷
                new Handler(Looper.getMainLooper()).post(new Runnable() { @Override public void run() {
                    VeraToast.show(app, "已用 " + n + " 位同机型用户常用的显示设置（" + AppProf.summary(spec) + "）；不合适就在应用显示设置里恢复默认");
                } });
            } catch (Throwable t) { android.util.Log.w("CommunityProf", "top: " + t.getMessage()); }
        } }, "cprof-top").start();
    }
}
