package com.veradroid.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.File;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 微信读书卡片（R28）在 Android 这边的一层：Key / 缓存放在哪、什么时候在后台刷新、卡片和管理网页怎么拿数据。
 * 接口、解析、白名单在 {@link WeReadApi}（纯 Java，JVM 上测）。
 *
 * 存哪：VeraHome 自己的私有目录 /data/user_de/0/com.veradroid.home/files/weread（目录 700，key / cache.json 600）。
 * 不放 /data/media/0/.vdhome：那里在卸载时会整个留到 Kindle 存储的 veradroid/backup/media-keep；也不写进 home / reader 偏好
 * （设置云备份 SettingsSync 备份的就是那两份）。诊断包（宿主 watchdog.sh diag_save）只收日志和系统状态，不收应用数据目录。
 * 日志只写“成功 / 失败种类 + 错误码”，不写 Key、请求头和回包。
 *
 * 什么时候刷新：首页显示出来时（BlocksHome.show / dataChanged），有 Key、Wi-Fi 开着、离上次超过 6 小时（上次是没网则 30 分钟），
 * 在后台线程取；管理网页“测试连接”和粘贴 Key 后马上取一次。网络请求从不在主线程。
 */
final class WeRead {
    private WeRead() { }

    static final String CARD_ID = "weread";
    static final String[] APP_PKGS = { "com.tencent.weread.eink", "com.tencent.weread" };

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final Object LOCK = new Object(), REFRESH = new Object();
    /** 每次存 Key / 断开加一：刷新途中换了 Key 或断开了，取回来的数据不写回。 */
    private static volatile int gen;
    private static WeReadApi.Vault vault;
    private static volatile JSONObject mem;
    private static volatile boolean memLoaded;
    private static volatile Boolean configured;
    /** 卡片数据每变一次加一（首页的签名里用）。 */
    static volatile long version = 1;
    private static Runnable listener;

    static synchronized WeReadApi.Vault vault(Context c) {
        if (vault == null) vault = new WeReadApi.Vault(dir(c));
        return vault;
    }

    /** /data/user_de/0/com.veradroid.home/files/weread */
    static File dir(Context c) {
        Context d = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        try { d = d.createDeviceProtectedStorageContext(); } catch (Throwable ignored) { }
        return new File(d.getFilesDir(), "weread");
    }

    static boolean configured(Context c) {
        Boolean b = configured;
        if (b == null) { b = vault(c).hasKey(); configured = b; }
        return b;
    }

    /** 卡片数据（可能为 null：刚连上还没取到）。第一次从文件读，之后用内存里的。 */
    static JSONObject card(Context c) {
        if (!memLoaded) { mem = vault(c).cache(); memLoaded = true; }
        return mem;
    }

    // ---- 近 12 个月每天读了多久、今年排行（#717，阅读统计 › 微信读书）：只有打开那一页才取
    private static volatile JSONObject hist;
    private static volatile boolean histLoaded;
    private static final AtomicBoolean HIST_RUNNING = new AtomicBoolean(false);

    /** 可能为 null：还没取过。 */
    static JSONObject history(Context c) {
        if (!histLoaded) { hist = vault(c).hist(); histLoaded = true; }
        return hist;
    }

    static boolean historyRunning() { return HIST_RUNNING.get(); }

    /** 该取就在后台取，取完（成功或失败）在主线程调 done。返回 false = 这次不用取 / 取不了，done 不会被调。 */
    static boolean refreshHistory(Context c, final Runnable done) {
        if (!configured(c) || !WeReadHist.due(history(c), System.currentTimeMillis()) || wifiOff()) return false;
        if (!HIST_RUNNING.compareAndSet(false, true)) return false;
        final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        new Thread(new Runnable() { @Override public void run() {
            try {
                WeReadApi.Vault v = vault(app);
                int g = gen;
                String key = v.key();
                if (key != null) {
                    JSONObject next = WeReadHist.refresh(WeReadApi.HTTP, key, history(app), System.currentTimeMillis());
                    key = null;
                    synchronized (LOCK) {
                        if (g == gen && v.hasKey()) {   // 取的途中断开 / 换了 Key：不写回
                            hist = next; histLoaded = true;
                            try { v.writePrivate(v.histFile(), next.toString().getBytes(WeReadApi.UTF8)); }
                            catch (Exception e) { android.util.Log.w("VeraHome", "weread: history not saved"); }
                        }
                    }
                    int kind = next.optInt("errKind", 0);
                    android.util.Log.i("VeraHome", "weread: history " + (kind == 0 ? "ok" : "failed kind=" + kind));
                }
            } catch (Throwable t) { android.util.Log.w("VeraHome", "weread: history crashed: " + t.getClass().getSimpleName()); }
            finally { HIST_RUNNING.set(false); }
            UI.post(done);
        } }, "weread-hist").start();
        return true;
    }

    // ---- 卡片上那句话怎么选（#671）：和 Key 放在同一个私有目录里，只在本机；内存里留一份，首页每次重排不读文件
    private static volatile JSONObject quotePref;
    private static JSONObject qp(Context c) {
        JSONObject o = quotePref;
        if (o == null) { o = vault(c).quotePref(); quotePref = o; }
        return o;
    }
    static int quoteMode(Context c) {
        int m = qp(c).optInt("mode", WeReadApi.Q_LATEST);
        return m == WeReadApi.Q_RANDOM || m == WeReadApi.Q_CUSTOM ? m : WeReadApi.Q_LATEST;
    }
    static String quoteCustom(Context c) { return qp(c).optString("text", ""); }
    static void setQuote(Context c, int mode, String custom) {
        try { vault(c).saveQuotePref(mode, custom); } catch (java.io.IOException e) { android.util.Log.w("VeraHome", "weread: quote choice not saved"); }
        quotePref = null;
        changed();
    }
    /** 首页签名里用：随机一句每小时换，所以选了“随机”时签名跟着小时变；别的选法不变。 */
    static String quoteSig(Context c) { return quoteMode(c) == WeReadApi.Q_RANDOM ? "|h" + (System.currentTimeMillis() / 3600000L) : ""; }
    /** 首页两种卡片都用这个：按读者的选择挑好那句话。 */
    static WeReadApi.Card cardView(Context c, JSONObject d) {
        return WeReadApi.view(d, System.currentTimeMillis(), java.util.TimeZone.getDefault(), quoteMode(c), quoteCustom(c));
    }

    /** 首页卡片改变时要做的事（BlocksHome 设，主线程上调）。 */
    static void setListener(Runnable r) { listener = r; }

    private static void changed() {
        version++;
        UI.post(new Runnable() { @Override public void run() { Runnable l = listener; if (l != null) try { l.run(); } catch (Throwable ignored) { } } });
    }

    private static boolean wifiOff() {
        try { return "0".equals(HostLink.kv(HostLink.CTL + "status").get("wifi")); } catch (Throwable t) { return false; }
    }

    /** 手动刷新节流间隔（15 秒，避免误连点频繁请求接口）。 */
    static final long MANUAL_COOLDOWN_MS = 15_000L;
    private static volatile long lastManualAt;

    /** 首页微信读书卡片手动刷新按钮：带 15 秒防连点节流，后台拉取后自动重画卡片。 */
    static void manualRefresh(final Context c) {
        if (!configured(c)) return;
        if (wifiOff()) { VeraToast.show(c, "Wi-Fi 未打开，无法刷新微信读书"); return; }
        if (RUNNING.get()) { VeraToast.show(c, "正在刷新微信读书…"); return; }
        long now = android.os.SystemClock.uptimeMillis();
        if (lastManualAt > 0 && now - lastManualAt < MANUAL_COOLDOWN_MS) {
            VeraToast.show(c, "刚刚刷新过，请稍后再试");
            return;
        }
        if (!RUNNING.compareAndSet(false, true)) { VeraToast.show(c, "正在刷新微信读书…"); return; }
        lastManualAt = now;
        VeraToast.show(c, "正在刷新微信读书…");
        final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        new Thread(new Runnable() { @Override public void run() {
            String err = null;
            try { err = refreshNow(app); }
            catch (Throwable t) { android.util.Log.w("VeraHome", "weread: manual refresh crashed: " + t.getClass().getSimpleName()); err = "刷新失败"; }
            finally { RUNNING.set(false); }
            final String fe = err;
            UI.post(new Runnable() { @Override public void run() {
                if (fe != null && fe.length() > 0) VeraToast.show(app, fe);
            } });
        } }, "weread-manual").start();
    }

    /** 首页显示时调：该刷新就在后台刷新，取完回主线程通知卡片。 */
    static void maybeRefresh(final Context c) {
        if (!configured(c) || RUNNING.get()) return;
        if (!WeReadApi.due(card(c), System.currentTimeMillis())) return;
        if (wifiOff()) return;   // 没网：不算一次尝试，卡片照旧显示上次的结果
        if (!RUNNING.compareAndSet(false, true)) return;
        final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        new Thread(new Runnable() { @Override public void run() {
            try { refreshNow(app); } catch (Throwable t) { android.util.Log.w("VeraHome", "weread: refresh crashed: " + t.getClass().getSimpleName()); }
            finally { RUNNING.set(false); }
        } }, "weread").start();
    }

    /** 立刻刷新一次（阻塞，不能在主线程调）。返回 null = 成功，否则是给用户看的原因。 */
    static String refreshNow(Context c) {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("weread: network on the main thread");
        synchronized (REFRESH) {   // 同一时间只跑一次；存 Key / 断开不等它（只用 LOCK 做很短的事）
            WeReadApi.Vault v = vault(c);
            int g = gen;
            String key = v.key();
            if (key == null) return "还没有连接微信读书";
            JSONObject old = card(c);
            long now = System.currentTimeMillis();
            String err = null;
            JSONObject next;
            try {
                next = WeReadApi.refresh(WeReadApi.HTTP, key, old, now);
                android.util.Log.i("VeraHome", "weread: refresh ok");
            } catch (WeReadApi.Failure f) {
                next = WeReadApi.failed(old, f, now);
                err = f.getMessage();
                android.util.Log.i("VeraHome", "weread: refresh failed kind=" + f.kind + (f.errcode != 0 ? " errcode=" + f.errcode : ""));
            }
            key = null;
            // 封面（R58）：只在这次刷新成功、地址变了（或文件没了）时下一次；失败不影响卡片其它部分
            String cvNew = coverUrl(next), cvOld = coverUrl(old);
            if (err == null && cvNew == null) { JSONObject rd = next == null ? null : next.optJSONObject("reading"); if (rd != null) android.util.Log.i("VeraHome", "weread: no cover for the current book (" + rd.optString("coverWhy", "?") + ")"); }
            boolean cvKeep = cvNew != null && cvNew.equals(cvOld) && v.coverFile().isFile();
            byte[] cvJpeg = null;
            if (err == null && cvNew != null && !cvKeep) cvJpeg = fetchCover(cvNew, MemClass.lowRam(c) ? COVER_W_LOW : COVER_W);
            synchronized (LOCK) {
                if (g != gen || !v.hasKey()) return "连接刚刚改过，请再试一次";
                try { v.saveCache(next); } catch (Exception e) { android.util.Log.w("VeraHome", "weread: cache not saved"); }
                mem = next; memLoaded = true;
                if (err == null && !cvKeep) {
                    if (cvJpeg != null) { try { v.writePrivate(v.coverFile(), cvJpeg); } catch (Exception e) { v.coverFile().delete(); } }
                    else v.coverFile().delete();   // 换了书又没下到封面：不留上一本的
                }
            }
            changed();
            return err;
        }
    }

    /** 封面存多宽（像素）：卡片上封面约 48dp 宽；512 MB 机型（MemClass.lowRam）存小一号。 */
    static final int COVER_W = 288, COVER_W_LOW = 88;   // 288：阅读小票上封面比卡片大一倍多（#717）
    private static final int COVER_MAX_BYTES = 1 << 20;
    private static volatile Bitmap coverBm;
    private static volatile long coverAt;

    private static String coverUrl(JSONObject cache) {
        JSONObject r = cache == null ? null : cache.optJSONObject("reading");
        String u = r == null ? null : r.optString("cover", null);
        return WeReadApi.coverUrlOk(u) ? u : null;
    }

    /** 下封面、缩到 w 像素宽、转成 JPEG（后台线程）。不带 Key 和任何请求头；最多跟一次跳转（目标也要是允许的域名）；超过 1 MB 不要。失败返回 null。 */
    private static byte[] fetchCover(String url, int w) {
        if (!WeReadApi.coverUrlOk(url)) return null;
        java.net.HttpURLConnection con = null;
        try {
            for (int hop = 0; ; hop++) {
                con = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                con.setConnectTimeout(WeReadApi.CONNECT_MS);
                con.setReadTimeout(WeReadApi.READ_MS);
                con.setInstanceFollowRedirects(false);
                con.setUseCaches(false);
                int code = con.getResponseCode();
                if (code == 200) break;
                String to = code >= 301 && code <= 308 && hop == 0 ? con.getHeaderField("Location") : null;
                if (to != null) to = WeReadApi.coverUrlFix(to);
                if (to == null || !WeReadApi.coverUrlOk(to)) { android.util.Log.i("VeraHome", "weread: cover not fetched (http " + code + ")"); return null; }
                con.disconnect(); url = to;       // 只跟一次，而且只跟到同样允许的图片域名
            }
            byte[] raw = WeReadApi.readAll(con.getInputStream(), COVER_MAX_BYTES);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            if (o.outWidth <= 0 || o.outHeight <= 0 || o.outHeight > o.outWidth * 4) { android.util.Log.i("VeraHome", "weread: cover is not a usable picture"); return null; }
            int ss = 1;
            while (o.outWidth / (ss * 2) >= w) ss *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = ss;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            if (b == null) return null;
            int h = Math.max(1, Math.round(b.getHeight() * (w / (float) b.getWidth())));
            Bitmap s = b.getWidth() > w ? Bitmap.createScaledBitmap(b, w, h, true) : b;
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            s.compress(Bitmap.CompressFormat.JPEG, 85, out);
            if (s != b) s.recycle();
            b.recycle();
            return out.toByteArray();
        } catch (Throwable t) {
            android.util.Log.i("VeraHome", "weread: cover not fetched (" + t.getClass().getSimpleName() + ")");
            return null;
        } finally { if (con != null) con.disconnect(); }
    }

    /** 在读这本的阅读小票（#717，用“截至今天的阅读小票”那个模板）；还没取到在读的书就是 null。不另外联网，都是上次刷新时存的。 */
    static Journal.Ticket ticket(Context c) {
        JSONObject d = configured(c) ? card(c) : null, r = d == null ? null : d.optJSONObject("reading");
        if (r == null || r.optString("title", "").length() == 0) return null;
        Journal.Ticket t = new Journal.Ticket();
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US);
        t.progress = true; t.weread = true;
        t.title = r.optString("title"); t.author = r.optString("author", "");
        long at = r.optLong("readAt", 0), st = r.optLong("start", 0), rec = r.optLong("rec", 0);
        t.end = at > 0 ? f.format(new java.util.Date(at * 1000L)) : Journal.today();
        t.start = st > 0 && (at <= 0 || st <= at) ? f.format(new java.util.Date(st * 1000L)) : "";
        t.ms = rec > 0 ? rec * 1000L : -1;
        t.pct = Math.max(0, Math.min(100, r.optInt("progress", 0)));
        t.status = "读到 " + t.pct + "%";
        JSONObject m = d.optJSONObject("mark");
        if (m != null && t.title.equals(m.optString("title", ""))) t.quote = m.optString("text", "");
        return t;
    }

    /** 卡片上的封面（主线程调；文件没变就用内存里的那张，不重复解码）。没有就 null（卡片不放封面位置）。 */
    static Bitmap cover(Context c) {
        try {
            File f = vault(c).coverFile();
            long m = f.isFile() ? f.lastModified() : 0;
            if (m == 0) { coverBm = null; coverAt = 0; return null; }
            Bitmap b = coverBm;
            if (b != null && m == coverAt && !b.isRecycled()) return b;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            b = BitmapFactory.decodeFile(f.getPath(), o);
            coverBm = b; coverAt = b == null ? 0 : m;
            return b;
        } catch (Throwable t) { return null; }
    }

    /** 管理网页粘贴 Key：存好（600），首页卡片加进排列（还没有的话）。返回 null = 成功，否则原因。 */
    static String saveKey(Context c, String raw) {
        String k = WeReadApi.normalizeKey(raw);
        if (k == null) return "这不像微信读书的 Key（应以 wrk- 开头）";
        synchronized (LOCK) {
            WeReadApi.Vault v = vault(c);
            try { v.saveKey(k); } catch (Exception e) { return "保存失败"; }
            v.cacheFile().delete();   // 换了账号：上一个 Key 的数据不留
            v.coverFile().delete();
            v.histFile().delete();
            coverBm = null; coverAt = 0;
            hist = null; histLoaded = true;
            mem = null; memLoaded = true; configured = Boolean.TRUE; gen++;
        }
        try {
            List<String> l = BlocksCards.order(c);
            if (!l.contains(CARD_ID)) { l.add(l.contains("masthead") ? 1 : 0, CARD_ID); BlocksCards.save(c, l); }
        } catch (Throwable ignored) { }
        android.util.Log.i("VeraHome", "weread: key saved");
        changed();
        return null;
    }

    /** 断开：删 Key 和缓存。首页卡片随之不显示（排列里留着这一项，没有 Key 时它不画）。 */
    static void disconnect(Context c) {
        synchronized (LOCK) {
            vault(c).clear();
            hist = null; histLoaded = true;
            mem = null; memLoaded = true; configured = Boolean.FALSE; gen++;
            coverBm = null; coverAt = 0;
        }
        android.util.Log.i("VeraHome", "weread: disconnected");
        changed();
    }

    /** 管理网页的状态：只给 Key 的前后几位、上次刷新时间和原因、本周时长；不给书名和划线（只在本机显示）。 */
    static JSONObject status(Context c) throws Exception {
        JSONObject o = new JSONObject();
        WeReadApi.Vault v = vault(c);
        String key = v.key();
        o.put("ok", true);
        o.put("configured", key != null);
        if (key == null) return o;
        o.put("hint", WeReadApi.hint(key));
        JSONObject cache = card(c);
        if (cache != null) {
            o.put("at", cache.optLong("at", 0));
            o.put("tryAt", cache.optLong("tryAt", 0));
            if (cache.has("err")) { o.put("err", cache.optString("err")); o.put("invalid", cache.optInt("errKind", 0) == WeReadApi.E_AUTH); }
            long ws = WeReadApi.weekSec(cache, System.currentTimeMillis(), TimeZone.getDefault());
            if (ws >= 0) o.put("week", WeReadApi.dur(ws));
            o.put("upgrade", cache.optBoolean("upgrade", false));
        }
        o.put("running", RUNNING.get());
        return o;
    }

    /** 小票 / 周票上那一行：本周微信读书的小时数（“3.5”）；没连接、没取到、不是本周的数据都返回 null。 */
    static String weekHours(Context c) {
        try {
            if (!configured(c)) return null;
            long s = WeReadApi.weekSec(card(c), System.currentTimeMillis(), TimeZone.getDefault());
            return s < 0 ? null : WeReadApi.hours(s);
        } catch (Throwable t) { return null; }
    }
}
