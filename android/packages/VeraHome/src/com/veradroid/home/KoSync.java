package com.veradroid.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * KOReader 进度同步（R32）在 Android 这边的一层：设置存哪、什么时候在后台拉 / 推。协议、哈希、节流在 {@link KoSyncApi}。
 *
 * 存哪：VeraHome 私有目录里单独一份偏好（device-protected 的 shared_prefs/kosync.xml）：开关、服务器、用户名、
 * md5(密码)（明文从不保存）、书的识别方式、本机 device_id（随机 UUID）、“这条进度问过了、读者说留在这里”的记录。
 * 不放 home / reader 偏好（设置云备份 SettingsSync 只备份那两份），不放 /data/media（卸载时会留到 Kindle 存储）。
 *
 * 什么时候联网：只有用户自己在设置里打开了、而且登录过才发。打开书时拉一次（5 秒超时，不挡打开）；
 * 翻页停下、退出书、息屏时推（{@link KoSyncApi.Throttle}：最多每 30 秒一次，进度没变不推，被节流的那次到点后补推最新的）。
 * 没网 / 失败都不弹错，日志只写失败种类。网络请求都在后台的一个线程上排队。
 */
final class KoSync {
    private KoSync() { }

    static final String K_ON = "on", K_SERVER = "server", K_USER = "user", K_KEY = "key", K_METHOD = "method", K_DEVICE_ID = "device_id";
    private static final String K_DISMISSED = "d:";

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final ExecutorService NET = Executors.newSingleThreadExecutor();
    private static final KoSyncApi.Throttle THROTTLE = new KoSyncApi.Throttle();
    /** 路径 + 大小 + 修改时间 + 方式 → document（部分 MD5 要读文件，同一本书不重复算）。 */
    private static final Map<String, String> DOCS = new HashMap<String, String>();
    private static KoSyncApi.Progress pending;
    private static Context pendingCtx;
    private static final Runnable FIRE = new Runnable() { @Override public void run() {
        final KoSyncApi.Progress p; final Context c;
        synchronized (KoSync.class) { p = pending; c = pendingCtx; pending = null; pendingCtx = null; }
        if (p != null && c != null) NET.execute(new Runnable() { @Override public void run() { send(c, p); } });
    } };

    static SharedPreferences p(Context c) {
        Context d = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        try { d = d.createDeviceProtectedStorageContext(); } catch (Throwable ignored) { }
        return d.getSharedPreferences("kosync", Context.MODE_PRIVATE);
    }

    static KoSyncApi.Account account(Context c) {
        SharedPreferences p = p(c);
        return new KoSyncApi.Account(p.getString(K_SERVER, KoSyncApi.DEFAULT_SERVER), p.getString(K_USER, null), p.getString(K_KEY, null));
    }

    static boolean loggedIn(Context c) { return account(c).complete(); }

    /** 开关开着、而且登录过。 */
    static boolean enabled(Context c) {
        try { return p(c).getBoolean(K_ON, false) && loggedIn(c); } catch (Throwable t) { return false; }
    }

    static int method(Context c) { return p(c).getInt(K_METHOD, KoSyncApi.M_PARTIAL) == KoSyncApi.M_FILENAME ? KoSyncApi.M_FILENAME : KoSyncApi.M_PARTIAL; }

    static synchronized String deviceId(Context c) {
        SharedPreferences p = p(c);
        String id = p.getString(K_DEVICE_ID, null);
        if (id == null || !id.matches("[0-9A-F]{32}")) { id = KoSyncApi.newDeviceId(); p.edit().putString(K_DEVICE_ID, id).commit(); }
        return id;
    }

    static String deviceName(Context c) { return KoSyncApi.deviceName(Update.model(c)); }

    private static boolean wifiOff() {
        try { return "0".equals(HostLink.kv(HostLink.CTL + "status").get("wifi")); } catch (Throwable t) { return false; }
    }

    /**
     * 这本书的 document；读不了返回 null。不在主线程调。第一次算出来存进阅读器偏好（KoSyncApi.docKey，按路径，改名时跟着迁），
     * 以后一直用存下的：按文件名识别的书改了名也还是原来那个 document。
     */
    static String document(Context c, String path) {
        File f = new File(path);
        if (!f.isFile()) return null;
        int m = method(c);
        SharedPreferences rp = null;
        try {
            rp = Store.prefs(c, "reader");
            String hit = KoSyncApi.storedDocument(rp.getString(KoSyncApi.docKey(m, path), null), m, f.length());
            if (hit != null) return hit;
        } catch (Throwable ignored) { }
        String k = path + "|" + f.length() + "|" + f.lastModified() + "|" + m;
        String d;
        synchronized (DOCS) { d = DOCS.get(k); }
        if (d == null) {
            try { d = KoSyncApi.document(f, m); } catch (Throwable t) { return null; }
            synchronized (DOCS) { if (DOCS.size() > 64) DOCS.clear(); DOCS.put(k, d); }
        }
        if (rp != null) try { rp.edit().putString(KoSyncApi.docKey(m, path), KoSyncApi.storeDocument(m, f.length(), d)).apply(); } catch (Throwable ignored) { }
        return d;
    }

    /** 按书名重命名的确认框要不要多说一句：开着同步、而且按文件名认书。 */
    static boolean byFilename(Context c) { return enabled(c) && method(c) == KoSyncApi.M_FILENAME; }

    // ------------------------------------------------------------------ 账号（设置页用，阻塞，不在主线程调）

    /**
     * 注册（register = true）或登录：成功就把服务器、用户名、md5(密码) 存下并打开同步，返回 null；否则返回给用户看的原因。
     * 密码明文只在这里算一次 md5，不保存。
     */
    static String login(Context c, String server, String user, String password, boolean register) {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("kosync: network on the main thread");
        String s = KoSyncApi.normServer(server);
        if (s == null) return "服务器地址不对（要以 http:// 或 https:// 开头）";
        if (!KoSyncApi.validUser(user)) return "用户名不能为空，也不能有空格";
        if (password == null || password.length() == 0) return "请输入密码";
        KoSyncApi.Account a = new KoSyncApi.Account(s, user.trim(), KoSyncApi.md5Hex(password));
        try {
            if (register) KoSyncApi.register(KoSyncApi.HTTP, a);
            else KoSyncApi.authorize(KoSyncApi.HTTP, a);
        } catch (KoSyncApi.Failure f) {
            android.util.Log.i("VeraHome", "kosync: " + (register ? "register" : "auth") + " failed kind=" + f.kind + " code=" + f.code);
            return f.getMessage();
        }
        p(c).edit().putString(K_SERVER, s).putString(K_USER, a.user).putString(K_KEY, a.key).putBoolean(K_ON, true).commit();
        THROTTLE.reset();
        android.util.Log.i("VeraHome", "kosync: " + (register ? "registered" : "logged in"));
        return null;
    }

    static void logout(Context c) {
        p(c).edit().remove(K_KEY).putBoolean(K_ON, false).commit();
        THROTTLE.reset();
        synchronized (KoSync.class) { pending = null; pendingCtx = null; }
        UI.removeCallbacks(FIRE);
    }

    // ------------------------------------------------------------------ 拉

    /**
     * failed：这次没问到服务器（没网、超时、服务器出错、算不出这本书的编号）。和“服务器上没有这本书的记录”
     * （remote = null、failed = false）不是一回事：没问到的时候不能当成没有记录就把本机的位置推上去（#677）。
     */
    interface Pulled { void done(String document, KoSyncApi.Progress remote, boolean failed); }

    /** 打开书时调：后台拉这本书的进度，回主线程交给 cb。 */
    static void pull(Context c, final String path, final Pulled cb) {
        final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        if (!enabled(app)) { cb.done(null, null, true); return; }
        NET.execute(new Runnable() { @Override public void run() {
            String doc = null; KoSyncApi.Progress r = null; boolean failed = true;
            try {
                doc = document(app, path);
                if (doc != null && !wifiOff()) { r = KoSyncApi.pull(KoSyncApi.HTTP, account(app), doc); failed = false; }
            } catch (KoSyncApi.Failure f) {
                android.util.Log.i("VeraHome", "kosync: pull failed kind=" + f.kind + " code=" + f.code);
            } catch (Throwable t) {
                android.util.Log.w("VeraHome", "kosync: pull crashed: " + t.getClass().getSimpleName());
            }
            final String d = doc; final KoSyncApi.Progress rr = r; final boolean ff = failed;
            UI.post(new Runnable() { @Override public void run() { cb.done(d, rr, ff); } });
        } });
    }

    static long dismissed(Context c, String doc) { return doc == null ? 0 : p(c).getLong(K_DISMISSED + doc, 0); }

    /** 读者对这条（按服务器 timestamp）说了“留在这里”：同一条不再问。 */
    static void dismiss(Context c, String doc, long ts) {
        if (doc == null) return;
        SharedPreferences p = p(c);
        SharedPreferences.Editor e = p.edit();
        int n = 0;
        for (String k : p.getAll().keySet()) if (k.startsWith(K_DISMISSED)) n++;
        if (n > 300) for (String k : p.getAll().keySet()) if (k.startsWith(K_DISMISSED)) e.remove(k);
        e.putLong(K_DISMISSED + doc, ts).apply();
    }

    // ------------------------------------------------------------------ 推

    /** 现在的位置：progress（见 KoSyncApi 的几种格式）+ 百分比。节流后在后台推。 */
    static void offer(Context c, final String path, final String progress, final double pct) {
        if (path == null || progress == null) return;
        final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        if (!enabled(app)) return;
        NET.execute(new Runnable() { @Override public void run() {
            try {
                String doc = document(app, path);
                if (doc == null) return;
                KoSyncApi.Progress p = new KoSyncApi.Progress();
                p.document = doc; p.progress = progress; p.percentage = KoSyncApi.round4(pct);
                p.device = deviceName(app); p.deviceId = deviceId(app);
                long d = THROTTLE.delay(System.currentTimeMillis(), KoSyncApi.sig(p));
                if (d < 0) return;
                if (d == 0) { synchronized (KoSync.class) { pending = null; pendingCtx = null; } UI.removeCallbacks(FIRE); send(app, p); return; }
                synchronized (KoSync.class) { pending = p; pendingCtx = app; }
                UI.removeCallbacks(FIRE);
                UI.postDelayed(FIRE, d);
            } catch (Throwable t) {
                android.util.Log.w("VeraHome", "kosync: offer crashed: " + t.getClass().getSimpleName());
            }
        } });
    }

    /** 手动上传的结果：why = null 是服务器收下了；否则是给读者看的原因。 */
    interface Pushed { void done(String why); }

    /**
     * 读者点了“上传本书进度”（#677 / #696）：不看节流、不看“对方更靠前先不传”，现在就把这里的位置传上去，
     * 结果回主线程告诉读者。排着队还没发的那一条作废（它比这一条旧）。
     */
    static void pushNow(Context c, final String path, final String progress, final double pct, final Pushed cb) {
        final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        if (!enabled(app) || path == null || progress == null) { cb.done("进度同步没有打开"); return; }
        NET.execute(new Runnable() { @Override public void run() {
            String why = null;
            try {
                String doc = document(app, path);
                if (doc == null) why = "认不出这本书，传不了";
                else if (wifiOff()) why = "Wi-Fi 没有连上，传不了";
                else {
                    KoSyncApi.Progress p = new KoSyncApi.Progress();
                    p.document = doc; p.progress = progress; p.percentage = KoSyncApi.round4(pct);
                    p.device = deviceName(app); p.deviceId = deviceId(app);
                    synchronized (KoSync.class) { pending = null; pendingCtx = null; }
                    UI.removeCallbacks(FIRE);
                    THROTTLE.attempted(System.currentTimeMillis());
                    KoSyncApi.push(KoSyncApi.HTTP, account(app), p);
                    THROTTLE.pushed(KoSyncApi.sig(p));
                    android.util.Log.i("VeraHome", "kosync: manual push ok");
                }
            } catch (KoSyncApi.Failure f) {
                android.util.Log.i("VeraHome", "kosync: manual push failed kind=" + f.kind + " code=" + f.code);
                why = f.getMessage() != null && f.getMessage().length() > 0 ? f.getMessage() : "没有传上去，稍后再试";
            } catch (Throwable t) {
                android.util.Log.w("VeraHome", "kosync: manual push crashed: " + t.getClass().getSimpleName());
                why = "没有传上去，稍后再试";
            }
            final String w = why;
            UI.post(new Runnable() { @Override public void run() { cb.done(w); } });
        } });
    }

    /** 在 NET 线程上。 */
    private static void send(Context c, KoSyncApi.Progress p) {
        if (!enabled(c) || wifiOff()) return;
        String sig = KoSyncApi.sig(p);
        if (THROTTLE.delay(System.currentTimeMillis(), sig) < 0) return;
        THROTTLE.attempted(System.currentTimeMillis());
        try {
            KoSyncApi.push(KoSyncApi.HTTP, account(c), p);
            THROTTLE.pushed(sig);
        } catch (KoSyncApi.Failure f) {
            android.util.Log.i("VeraHome", "kosync: push failed kind=" + f.kind + " code=" + f.code);
        }
    }

    /** 拉到的就是现在的位置（打开后没动）：当作推过了，不再推一遍。 */
    static void sameAsRemote(String doc, KoSyncApi.Progress remote, String progress, double pct) {
        if (doc == null || remote == null || progress == null) return;
        KoSyncApi.Progress p = new KoSyncApi.Progress();
        p.document = doc; p.progress = progress; p.percentage = KoSyncApi.round4(pct);
        if (progress.equals(remote.progress) && Math.abs(KoSyncApi.round4(pct) - KoSyncApi.round4(remote.percentage)) < 0.00005) THROTTLE.pushed(KoSyncApi.sig(p));
    }
}
