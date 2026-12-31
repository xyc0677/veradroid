package com.veradroid.home;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.List;
import java.util.Map;

/**
 * RSS 定时抓取（批 A2）+ 抓取的 Android 一侧（图片转灰度压缩、抓完重扫书库）。
 * 定时默认关。开了以后用 JobScheduler 每 3 小时醒一次（要求有网络），醒来再看条件：
 *  “每天一次”= 离上次成功抓取满 20 小时；“充电时”= 正在充电（Kindle 宿主报的，或安卓自己的电池状态）且满 20 小时。
 * Android 冻结（回到 Kindle、睡眠）时任务不跑，回来后补。
 */
public class RssJob extends JobService {
    static final int JOB_ID = 0x7a2;
    static final long PERIOD_MS = 3 * 3600 * 1000L, GAP_MS = 20 * 3600 * 1000L;

    private static final Object LOCK = new Object();
    private static Rss.Store store;
    static volatile Rss.Fetcher running;
    static volatile String progress = "";
    static volatile List<Rss.Result> lastResults;
    static final Handler UI = new Handler(Looper.getMainLooper());

    static synchronized Rss.Store store(Context c) {
        if (store == null) {
            File d = new File(Import.dir(c), "rss");
            d.mkdirs();
            CalibreLinkActivity.privDir(d);
            store = new Rss.Store(d);
        }
        return store;
    }

    /** 按设置开 / 关定时任务。 */
    static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        int mode = store(c).settings.schedule;
        if (mode == 0 || store(c).subs.isEmpty()) { js.cancel(JOB_ID); return; }
        JobInfo.Builder b = new JobInfo.Builder(JOB_ID, new ComponentName(c, RssJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(PERIOD_MS)
            .setPersisted(true);
        try { js.schedule(b.build()); } catch (Throwable ignored) { }
    }

    static boolean charging(Context c) {
        try {
            Map<String, String> st = HostLink.kv(HostLink.CTL + "status");
            if ("1".equals(st.get("charging"))) return true;
        } catch (Throwable ignored) { }
        try {
            Intent b = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int s = b == null ? -1 : b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            return s == BatteryManager.BATTERY_STATUS_CHARGING || s == BatteryManager.BATTERY_STATUS_FULL;
        } catch (Throwable t) { return false; }
    }

    /** 定时醒来时要不要抓：见类说明。 */
    static boolean due(Context c) {
        Rss.Store st = store(c);
        int mode = st.settings.schedule;
        if (mode == 0) return false;
        long last = Store.prefs(c, "rss").getLong("lastAuto", 0);
        if (System.currentTimeMillis() - last < GAP_MS) return false;
        return mode == 1 || charging(c);
    }

    @Override public boolean onStartJob(final JobParameters params) {
        final Context ac = getApplicationContext();
        if (!due(ac) || running != null) return false;
        new Thread(new Runnable() { @Override public void run() {
            boolean any = false;
            try { any = runNow(ac, null) != null; }
            finally {
                if (any) Store.prefs(ac, "rss").edit().putLong("lastAuto", System.currentTimeMillis()).apply();
                jobFinished(params, false);
            }
        } }, "RssJob").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        Rss.Fetcher f = running;
        if (f != null) f.cancel = true;
        return false;
    }

    /** 抓一遍（全部启用的源；only != null 时只抓那一个）。同一时间只跑一个。返回结果，正在跑返回 null。在后台线程调。 */
    static List<Rss.Result> runNow(final Context c, String only) {
        final Context ac = c.getApplicationContext();
        Rss.Fetcher f;
        synchronized (LOCK) {
            if (running != null) return null;
            f = new Rss.Fetcher(store(ac), new File(Transfer.BOOKS), Rss.HTTP, shrink());
            running = f;
        }
        List<Rss.Result> rs;
        try {
            if (only != null) {
                rs = new java.util.ArrayList<Rss.Result>();
                Rss.Sub s = store(ac).get(only);
                if (s != null) { progress = s.label(); rs.add(f.fetch(s)); }
                try { store(ac).save(); } catch (Exception ignored) { }
            } else {
                rs = f.fetchAll(new Rss.Progress() { @Override public void step(String feed, int done, int total) {
                    progress = L.f("正在抓第 {0}/{1} 个：{2}", done + 1, total, feed);
                    RssActivity.changed();
                } });
            }
        } finally {
            synchronized (LOCK) { running = null; }
            progress = "";
        }
        lastResults = rs;
        // 只有出了新一期才让书库重扫（没新文章就不动书库界面，墨水屏不多刷一次）
        boolean fresh = false;
        if (rs != null) for (Rss.Result r : rs) if (r != null && r.file != null) fresh = true;
        if (fresh) UI.post(new Runnable() { @Override public void run() { try { Lib.scan(ac, 0); } catch (Throwable ignored) { } } });
        RssActivity.changed();
        return rs;
    }

    /** 图片：按屏宽缩小（解码时就降采样，免得大图占内存）、转灰度、JPEG 70；GIF 取第一帧。 */
    static Rss.Shrink shrink() {
        return new Rss.Shrink() {
            @Override public Object[] shrink(byte[] img, int maxW) {
                if (Rss.sniff(img) == null) return null;
                try {
                    BitmapFactory.Options b = new BitmapFactory.Options();
                    b.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(img, 0, img.length, b);
                    if (b.outWidth <= 0 || b.outHeight <= 0) return null;
                    if (b.outWidth < 24 && b.outHeight < 24) return null;   // 小图标、表情：不要
                    int sample = 1;
                    while (b.outWidth / (sample * 2) >= maxW || (long) (b.outWidth / sample) * (b.outHeight / sample) > 4L << 20) sample *= 2;
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inSampleSize = sample;
                    Bitmap src = BitmapFactory.decodeByteArray(img, 0, img.length, o);
                    if (src == null) return null;
                    int w = src.getWidth(), h = src.getHeight();
                    if (w > maxW) { h = Math.max(1, h * maxW / w); w = maxW; }
                    Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    Canvas cv = new Canvas(out);
                    cv.drawColor(0xffffffff);   // 透明 PNG 垫白底
                    Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
                    ColorMatrix cm = new ColorMatrix();
                    cm.setSaturation(0);
                    p.setColorFilter(new ColorMatrixColorFilter(cm));
                    cv.drawBitmap(src, null, new android.graphics.Rect(0, 0, w, h), p);
                    src.recycle();
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    out.compress(Bitmap.CompressFormat.JPEG, 70, bo);
                    out.recycle();
                    return new Object[] { bo.toByteArray(), "image/jpeg" };
                } catch (Throwable t) { return null; }
            }
        };
    }
}
