package com.veradroid.home;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.widget.ImageView;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * 阅读页的图片模式（PDF / 漫画，批 D2）：一页分成几屏（半页、分栏、适宽、缩放后的格子），裁白边，对比度，
 * 渲染缓存（前后各一屏预渲染，按堆大小限量），双指缩放、拖动平移（抬手后跳一次，墨水屏不连续滚动）、可选双击缩放。
 *
 * 线程：所有渲染都排在阅读页传进来的那条单线程（pdfWorker）上，和以前一样——PdfRenderer 同时只能开一页，
 * onDestroy 也排在这条线上关文档。状态（第几页、第几屏、版面）只在主线程改，后台拿快照。
 * 设置单、缩略图网格、手动裁边在 ImageReaderUi。
 */
final class ImageReader {
    interface Host {
        /** 跳到第 page 页（缩略图网格、页码输入）：走阅读页自己的 jump（返回栈、存进度）。 */
        void jump(int page);
        /** 点按（双击缩放开着时，单击要等一会儿确认不是双击）。 */
        void tap();
        /** 第一屏 / 每次换屏画出来以后（页脚、进度）。 */
        void shown();
    }

    final Activity a;
    final String path;
    final ExecutorService worker;
    final ImageView view;
    final Host host;
    final Handler ui = new Handler(android.os.Looper.getMainLooper());   // 在 pdfWorker 线程上 new 出来：要指定主线程
    volatile PageImages src;
    ImagePager.Settings st;
    private final boolean comic;
    /** 显示区域（像素）；reserveTop / reserveBottom：页眉页脚占的高度（批 C 的 ReaderBars 来设）。 */
    private int sw = 1, sh = 1, reserveTop, reserveBottom;

    private int page = -1, vi;
    private List<float[]> plan;
    private float[] custom;           // 拖过 / 捏过以后的一屏（不在格子上）
    private float[] shownRect;
    private float[] shownPageSize;
    private volatile int gen;
    private Bitmap shown;
    private final ImagePager.Lru<String, Bitmap> cache;
    private final Map<Integer, float[]> cropCache = new HashMap<Integer, float[]>();
    private float[] lastAutoCrop;
    private float[][] bookCrop;       // 全书统一：{单页框, 双页框}
    private int slots;
    private boolean lowRam;
    private final boolean colorScreen;
    private long maxHeap;
    boolean dblTap;
    final ImageReaderEink.Config eink;
    final ImageReaderEink.Session einkSession;
    private volatile boolean einkPaused;

    ImageReader(Activity a, String path, ExecutorService worker, ImageView view, Host host) {
        this.a = a; this.path = path; this.worker = worker; this.view = view; this.host = host;
        comic = ComicBook.isComic(path);
        maxHeap = Runtime.getRuntime().maxMemory();
        lowRam = MemClass.lowRam(a);   // 512 MB 机型更保守（#444 / R56：不能只看 isLowRamDevice，所有机型都是 true）
        colorScreen = HostLink.num(HostLink.status(a), "hascolor", 0) == 1;   // #475：KSC / Colorsoft 彩屏保留色彩
        cache = new ImagePager.Lru<String, Bitmap>(Long.MAX_VALUE, 3, new ImagePager.Weigher<Bitmap>() {
            @Override public long bytes(Bitmap b) { return b.isRecycled() ? 0 : b.getByteCount(); }
        }, new ImagePager.Evict<Bitmap>() {
            @Override public void evicted(final Bitmap b) {
                // 挤出去的如果正显示着，等换掉以后再回收
                ui.post(new Runnable() { @Override public void run() { if (b != shown && !b.isRecycled()) b.recycle(); } });
            }
        });
        st = loadSettings();
        dblTap = prefs().getBoolean("img.dbltap", false);
        eink = ImageReaderEink.Config.decode(prefs().getString("img.eink:" + path, null));
        einkSession = new ImageReaderEink.Session(new ImageReaderEink.Bridge() {
            @Override public int readGlobal(String key, int def) {
                return HostLink.num(HostLink.kv(HostLink.KFB + "settings"), key, def);
            }
            @Override public void epd(String line) { HostLink.epd(line); }
            @Override public void settings(String payload) { HostLink.settings(payload); }
            @Override public void pending(String snapshot) {
                try {
                    SharedPreferences.Editor ed = prefs().edit();
                    if (snapshot == null) ed.remove(EINK_PENDING); else ed.putString(EINK_PENDING, snapshot);
                    ed.commit();     // 要落盘：就是为了进程被回收以后还在
                } catch (Throwable ignored) { }
            }
        });
    }

    static final String EINK_PENDING = "img.eink.pending";

    /**
     * 桌面进程启动时调一次：上次看扫描版 PDF / 漫画时为预设临时改过全局的刷新档位、加黑、漂白，还没改回去进程就没了
     *（被系统回收、崩溃）——按当时记下的原值写回去。平时没有这条记录，什么都不做。
     */
    static void recoverEink(Context c) {
        try {
            SharedPreferences p = Store.prefs(c, "reader");
            String snap = p.getString(EINK_PENDING, null);
            if (snap == null) return;
            String payload = ImageReaderEink.recoverSettings(snap);
            p.edit().remove(EINK_PENDING).commit();
            if (payload == null) return;
            HostLink.settings(payload);
            android.util.Log.i("VeraHome", "eink: global display settings left changed by the last PDF / comic session, restored (" + snap + ")");
        } catch (Throwable t) { android.util.Log.w("VeraHome", "eink recover: " + t); }
    }

    boolean isComic() { return comic; }
    int count() { PageImages s = src; return s == null ? 0 : s.count(); }
    boolean rtl() { return st.rtl; }
    int page() { return page; }

    // ------------------------------------------------------------------ 设置

    SharedPreferences prefs() { return Store.prefs(a, "reader"); }

    private String defKey() { return comic ? "img.def.comic" : "img.def.pdf"; }

    private ImagePager.Settings loadSettings() {
        ImagePager.Settings def = new ImagePager.Settings();
        if (comic) { def.contrast = ImagePager.defaultComicContrast(colorScreen); }   // 黑白屏漫画默认稍加对比度；彩屏默认原色（#475）
        def = ImagePager.Settings.decode(prefs().getString(defKey(), null), def);
        def.zoom = 1f; def.manual = ImagePager.FULL.clone();  // 缩放和手动裁边只跟这一本
        return ImagePager.Settings.decode(prefs().getString("img:" + path, null), def);
    }

    /** 存这一本；版面、裁边方式、对比度这些也记成同类书的默认（下一本 PDF / 漫画沿用）。 */
    void saveSettings() {
        prefs().edit().putString("img:" + path, st.encode()).putString(defKey(), st.encode()).apply();
    }

    // ------------------------------------------------------------------ 墨水屏硬件 LUT 增强（实时生效，不重渲染 PDF 页）

    private void saveEink() {
        SharedPreferences.Editor ed = prefs().edit();
        if (eink.isFollowGlobal()) ed.remove("img.eink:" + path);
        else ed.putString("img.eink:" + path, eink.encode());
        ed.apply();
    }

    void applyEinkPreset(int presetIndex) {
        eink.applyPreset(presetIndex);
        saveEink();
        einkSession.apply(eink);
    }

    void setEinkDarken(int level) {
        eink.setDarken(level);
        saveEink();
        einkSession.apply(eink);
    }

    void setEinkBleach(int level) {
        eink.setBleach(level);
        saveEink();
        einkSession.apply(eink);
    }

    void resetEink() {
        eink.reset();
        saveEink();
        einkSession.restore();
    }

    void resumeEink() {
        einkPaused = false;
        if (!eink.isFollowGlobal()) einkSession.apply(eink);
    }

    void pauseEink() {
        einkPaused = true;
        einkSession.restore();
    }

    void setScreen(int w, int h) { sw = Math.max(1, w); sh = Math.max(1, h); }

    /** 页眉页脚要占的高度（像素）：图片缩在中间那块里（批 C 的 ReaderBars 调；没有页眉时 0）。 */
    void reserve(int top, int bottom) {
        if (top == reserveTop && bottom == reserveBottom) return;
        reserveTop = Math.max(0, top); reserveBottom = Math.max(0, bottom);
        final int t = reserveTop, b = reserveBottom;
        ui.post(new Runnable() { @Override public void run() { view.setPadding(0, t, 0, b); } });   // openPdf 在 pdfWorker 上调
        if (page >= 0 && plan != null) refresh(true);
    }

    private int areaW() { return sw; }
    private int areaH() { return Math.max(1, sh - reserveTop - reserveBottom); }

    // ------------------------------------------------------------------ 打开、第一屏（后台线程）

    /** 后台线程：打开文档，返回页数。 */
    int open(File f) throws Exception {
        src = PageImages.Open.open(f, colorScreen);
        if (comic && !prefs().contains("img:" + path)) {
            int d = src.direction();
            if (d != 0) st.rtl = d == 2;                      // ComicInfo 里写了阅读方向
        }
        long screen = (long) sw * sh * 4;
        slots = ImagePager.cacheSlots(maxHeap, screen, lowRam);
        cache.limit(slots * screen + screen / 2, slots, null);
        return src.count();
    }

    String title() { PageImages s = src; return s == null ? "" : s.title(); }

    /** 后台线程：第 p 页第一屏画好（阅读页的 load 里，和以前的 renderPdf 同一位置）。 */
    Bitmap renderFirst(int p) throws Exception {
        Job j = job(p, 0, false, null);
        page = p; vi = j.vi; plan = j.plan; shownRect = j.rect; shownPageSize = j.size;
        return j.bm;
    }

    /** 主线程：第一屏显示出来。 */
    void showFirst(Bitmap bm) {
        setShown(bm);
        if (!einkPaused && !eink.isFollowGlobal()) einkSession.apply(eink);
        prefetch(gen);
    }

    // ------------------------------------------------------------------ 显示

    private static final class Job {
        int page, vi;
        boolean fresh;      // 不经缓存直接画的（deliver 发现位图被回收后重画的那一次）
        List<float[]> plan;
        float[] rect, size;
        Bitmap bm;
    }

    private String key(int p, float[] r) {
        return p + "@" + Math.round(r[0] * 10000) + "," + Math.round(r[1] * 10000) + "," + Math.round(r[2] * 10000) + "," + Math.round(r[3] * 10000)
            + "|" + st.renderSig() + "|" + areaW() + "x" + areaH();
    }

    /** 后台：算这一页的各屏，画出第 v 屏（last = 最后一屏；rect 给了就画它）。 */
    private Job job(int p, int v, boolean last, float[] rect) throws Exception {
        PageImages s = src;
        Job j = new Job();
        j.page = p;
        j.size = s.size(p);
        float[] crop = cropFor(p, j.size);
        j.plan = ImagePager.plan(st, crop, j.size[0], j.size[1], areaW(), areaH());
        j.vi = last ? j.plan.size() - 1 : Math.max(0, Math.min(j.plan.size() - 1, v));
        j.rect = rect != null ? rect : j.plan.get(j.vi);
        j.bm = renderRect(p, j.rect, j.size);
        return j;
    }

    private Bitmap renderRect(int p, float[] r, float[] size) throws Exception {
        String k = key(p, r);
        Bitmap c = cache.get(k);
        if (c != null && !c.isRecycled()) return c;
        int[] wh = ImagePager.fitSize(r, size[0], size[1], areaW(), areaH());
        long t0 = SystemClock.uptimeMillis();
        Bitmap bm = src.render(p, r, wh[0], wh[1]);
        enhance(bm);
        android.util.Log.i("VeraPerf", "image page " + p + " " + wh[0] + "x" + wh[1] + " in " + (SystemClock.uptimeMillis() - t0) + " ms");
        cache.put(k, bm, shownKey);
        return bm;
    }

    private volatile String shownKey;

    private void enhance(Bitmap bm) {
        if (ImagePager.identity(st.contrast, st.darken)) return;
        int[] lut = ImagePager.lut(st.contrast, st.darken);
        int w = bm.getWidth(), h = bm.getHeight();
        int rows = Math.max(1, 65536 / Math.max(1, w));
        int[] px = new int[w * rows];
        for (int y = 0; y < h; y += rows) {
            int n = Math.min(rows, h - y);
            bm.getPixels(px, 0, w, 0, y, w, n);
            ImagePager.applyLut(px, w * n, lut, colorScreen);
            bm.setPixels(px, 0, w, 0, y, w, n);
        }
    }

    /** 主线程：翻到第 p 页（阅读页 prev / next / jump 之后调）。从后一页退回来时停在这一页的最后一屏。 */
    void show(int p) {
        boolean last = p == page - 1 && page >= 0;
        page = p; vi = 0; custom = null; plan = null;
        request(p, 0, last, null);
    }

    /** 设置改了：重算这一页，尽量停在原来那块附近。 */
    void refresh(boolean keepSpot) {
        cache.clear();
        final float[] near = keepSpot ? shownRect : null;
        custom = null;
        final int g = ++gen;
        final int p = page;
        worker.execute(new Runnable() {
            @Override public void run() {
                if (g != gen) return;
                try {
                    Job j = job(p, 0, false, null);
                    if (near != null) {
                        int v = ImagePager.nearest(j.plan, near);
                        if (v != j.vi) { j.vi = v; j.rect = j.plan.get(v); j.bm = renderRect(p, j.rect, j.size); }
                    }
                    deliver(g, j);
                } catch (Throwable t) { fail(t); }
            }
        });
    }

    /** 主线程：这一页里走一屏（dir 1 / -1）。走得动返回 true；到头了返回 false，由阅读页换页。 */
    boolean step(int dir) {
        if (page < 0 || plan == null) return false;
        int cur = custom != null ? ImagePager.nearest(plan, custom) : vi;
        int to = cur + dir;
        if (to < 0 || to >= plan.size()) return false;
        vi = to; custom = null;
        request(page, to, false, plan.get(to));
        return true;
    }

    private static boolean sameSpot(float[] a, float[] b) {
        for (int k = 0; k < 4; k++) if (Math.abs(a[k] - b[k]) > 0.002f) return false;
        return true;
    }

    /** 这一页还有几屏、第几屏（页脚可以显示“2/4”）。 */
    int[] screens() { return plan == null ? new int[] { 0, 1 } : new int[] { vi, plan.size() }; }

    private void request(final int p, final int v, final boolean last, final float[] rect) {
        final int g = ++gen;
        final List<float[]> known = plan;
        worker.execute(new Runnable() {
            @Override public void run() {
                if (g != gen) return;        // 已经又翻走了
                try {
                    Job j;
                    if (rect != null && known != null) {
                        j = new Job();
                        j.page = p; j.size = src.size(p); j.plan = known; j.vi = v; j.rect = rect;
                        j.bm = renderRect(p, rect, j.size);
                    } else j = job(p, v, last, rect);
                    deliver(g, j);
                } catch (Throwable t) { fail(t); }
            }
        });
    }

    /** 主线程：绕过缓存重画这一屏（rect 为空就按这一页的版面重算第 v 屏）。 */
    private void requestUncached(final int p, final int v, final float[] rect) {
        final int g = ++gen;
        worker.execute(new Runnable() {
            @Override public void run() {
                if (g != gen) return;
                try {
                    PageImages s = src;
                    Job j = new Job();
                    j.page = p; j.size = s.size(p);
                    j.plan = ImagePager.plan(st, cropFor(p, j.size), j.size[0], j.size[1], areaW(), areaH());
                    j.vi = Math.max(0, Math.min(j.plan.size() - 1, v));
                    j.rect = rect != null ? rect : j.plan.get(j.vi);
                    int[] wh = ImagePager.fitSize(j.rect, j.size[0], j.size[1], areaW(), areaH());
                    j.bm = s.render(p, j.rect, wh[0], wh[1]);
                    enhance(j.bm);
                    j.fresh = true;
                    deliver(g, j);
                } catch (Throwable t) { fail(t); }
            }
        });
    }

    private void deliver(final int g, final Job j) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (g != gen || a.isDestroyed()) return;
                if (j.page != page) return;
                if (j.bm == null || j.bm.isRecycled()) {   // 刚好被缓存挤掉回收了：重画一次，这次不进缓存（#444：不能再被挤掉、来回重画）
                    if (!j.fresh) { requestUncached(j.page, j.vi, j.rect); return; }
                    fail(new IllegalStateException("page bitmap recycled")); return;
                }
                plan = j.plan; vi = j.vi; shownRect = j.rect; shownPageSize = j.size;
                setShown(j.bm);
                host.shown();
                prefetch(g);
            }
        });
    }

    private void setShown(Bitmap bm) {
        Bitmap old = shown;
        shown = bm;
        shownKey = shownRect != null && page >= 0 ? key(page, shownRect) : null;
        view.setImageBitmap(bm);
        if (old != null && old != bm && !old.isRecycled() && !cacheHolds(old)) old.recycle();
    }

    private boolean cacheHolds(Bitmap b) {
        for (String k : cache.keys()) if (cache.get(k) == b) return true;
        return false;
    }

    private void fail(Throwable t) {
        if (src == null || a.isFinishing()) return;   // 已经关了
        final String msg = t instanceof ComicBook.Unsupported ? t.getMessage()
            : t instanceof OutOfMemoryError ? "内存不够画这一页（试试关掉缩放或换整页版面）" : "渲染失败：" + t.getMessage();
        if (t instanceof OutOfMemoryError) cache.clear();
        ui.post(new Runnable() { @Override public void run() { VeraToast.show(a, msg); } });
    }

    /** 预渲染：下一屏（这一页的下一格或下一页第一屏）；缓存够 3 屏时再画上一屏。翻走了就停。 */
    private void prefetch(final int g) {
        if (slots < 2 || page < 0 || plan == null) return;
        final int p = page, v = vi, n = count();
        final List<float[]> pl = plan;
        final float[] size = shownPageSize;
        worker.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (g != gen || size == null) return;
                    if (v + 1 < pl.size()) renderRect(p, pl.get(v + 1), size);
                    else if (p + 1 < n) job(p + 1, 0, false, null);
                    if (slots < 3 || g != gen) return;
                    if (v > 0) renderRect(p, pl.get(v - 1), size);
                    else if (p > 0) job(p - 1, 0, true, null);
                } catch (Throwable ignored) { }
            }
        });
    }

    // ------------------------------------------------------------------ 缩略图（后台线程）

    private ImagePager.Lru<String, Bitmap> thumbs;

    /** 后台线程：第 p 页整页缩略图（RGB_565，按字节限量缓存；挤出去的不主动回收，网格上可能还显示着，交给 GC）。 */
    Bitmap thumb(int p, int w, int h) {
        if (thumbs == null) thumbs = new ImagePager.Lru<String, Bitmap>(ImagePager.thumbBudget(maxHeap, lowRam), 200, new ImagePager.Weigher<Bitmap>() {
            @Override public long bytes(Bitmap b) { return b.getByteCount(); }
        }, null);
        String k = p + "/" + w + "x" + h;
        Bitmap b = thumbs.get(k);
        if (b != null) return b;
        try {
            float[] size = src.size(p);
            int[] wh = ImagePager.fitSize(ImagePager.FULL, size[0], size[1], Math.max(16, w), Math.max(16, h));
            Bitmap full = src.render(p, ImagePager.FULL, wh[0], wh[1]);
            b = full.copy(Bitmap.Config.RGB_565, false);
            full.recycle();
            if (b == null) return null;
            thumbs.put(k, b, null);
            return b;
        } catch (Throwable t) { android.util.Log.w("VeraPerf", "image thumb " + p + " failed", t); return null; }
    }

    // ------------------------------------------------------------------ 裁边（后台线程）

    private float[] cropFor(int p, float[] size) throws Exception {
        switch (st.crop) {
        case ImagePager.CROP_MANUAL: return st.manual;
        case ImagePager.CROP_PAGE: {
            float[] c = cropCache.get(p);
            if (c == null) {
                c = ImagePager.settle(lastAutoCrop, detect(p, size), 0.015f);
                lastAutoCrop = c;
                cropCache.put(p, c);
            }
            return c;
        }
        case ImagePager.CROP_BOOK: {
            if (bookCrop == null) bookCrop = bookBoxes();
            return bookCrop[p % 2];
        }
        default: return ImagePager.FULL;
        }
    }

    /** 低分辨率（长边 240 像素）画整页，找内容框。 */
    float[] detect(int p, float[] size) throws Exception {
        int[] wh = ImagePager.fitSize(ImagePager.FULL, size[0], size[1], 240, 240);
        Bitmap b = src.render(p, ImagePager.FULL, wh[0], wh[1]);
        try {
            int w = b.getWidth(), h = b.getHeight();
            int[] px = new int[w * h];
            b.getPixels(px, 0, w, 0, 0, w, h);
            for (int i = 0; i < px.length; i++) px[i] = ImagePager.luma(px[i]);
            return ImagePager.contentBox(px, w, h);
        } finally { b.recycle(); }
    }

    /** 全书统一：抽 10 页，单双页分开取稳定框；结果按文件大小 + 修改时间存起来，下次打开不用再算。 */
    private float[][] bookBoxes() throws Exception {
        File f = new File(path);
        String sig = f.length() + "/" + f.lastModified();
        String saved = prefs().getString("imgbox:" + path, "");
        if (saved.startsWith(sig + ";")) {
            String[] p = saved.substring(sig.length() + 1).split(";");
            if (p.length == 2) return new float[][] { parseBox(p[0]), parseBox(p[1]) };
        }
        int n = src.count();
        int[] pick = ImagePager.samplePages(n, 10);
        List<float[]> even = new ArrayList<float[]>(), odd = new ArrayList<float[]>(), all = new ArrayList<float[]>();
        for (int p : pick) {
            float[] b = detect(p, src.size(p));
            all.add(b);
            (p % 2 == 0 ? even : odd).add(b);
        }
        float[] e = even.size() >= 3 ? ImagePager.stableBox(even) : ImagePager.stableBox(all);
        float[] o = odd.size() >= 3 ? ImagePager.stableBox(odd) : ImagePager.stableBox(all);
        prefs().edit().putString("imgbox:" + path, sig + ";" + boxStr(e) + ";" + boxStr(o)).apply();
        return new float[][] { e, o };
    }

    private static String boxStr(float[] b) { return b[0] + "," + b[1] + "," + b[2] + "," + b[3]; }
    private static float[] parseBox(String s) {
        try {
            String[] p = s.split(",");
            return ImagePager.sane(new float[] { Float.parseFloat(p[0]), Float.parseFloat(p[1]), Float.parseFloat(p[2]), Float.parseFloat(p[3]) });
        } catch (RuntimeException e) { return ImagePager.FULL.clone(); }
    }

    /** 裁边方式、手动框改了：裁边缓存作废。 */
    void cropChanged() {
        cropCache.clear(); lastAutoCrop = null; bookCrop = null;
        refresh(false);
    }

    // ------------------------------------------------------------------ 手势

    private int pinchStart;
    private float pinchD0, pinchFx, pinchFy, downX, downY;
    private boolean pinching, panning;
    private long lastTapAt;
    private float lastTapX, lastTapY;
    private Runnable pendingTap;

    /** 屏幕上的点（页面坐标）换成页面比例。 */
    private float[] toPage(float x, float y) {
        Bitmap b = shown;
        float[] r = custom != null ? custom : shownRect;
        if (b == null || r == null) return null;
        float vw = view.getWidth(), vh = view.getHeight() - reserveTop - reserveBottom;
        float ox = (vw - b.getWidth()) / 2f, oy = reserveTop + (vh - b.getHeight()) / 2f;
        float fx = (x - ox) / b.getWidth(), fy = (y - oy) / b.getHeight();
        return new float[] { r[0] + fx * (r[2] - r[0]), r[1] + fy * (r[3] - r[1]) };
    }

    private float[] bounds() {
        float[] size = shownPageSize;
        try { return size == null ? ImagePager.FULL : cropForUi(); } catch (Throwable t) { return ImagePager.FULL; }
    }
    private float[] cropForUi() {
        if (st.crop == ImagePager.CROP_MANUAL) return st.manual;
        if (st.crop == ImagePager.CROP_PAGE) { float[] c = cropCache.get(page); return c != null ? c : ImagePager.FULL; }
        if (st.crop == ImagePager.CROP_BOOK && bookCrop != null) return bookCrop[page % 2];
        return ImagePager.FULL;
    }

    /**
     * 阅读页 dispatchTouchEvent 最前面调（x / y 是页面坐标）。返回 true = 这次触摸归图片（捏合、放大后拖动、双击），
     * 阅读页不再当翻页 / 划页处理。
     */
    boolean touch(MotionEvent e, float x, float y, int slop) {
        if (page < 0 || shown == null) return false;
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            downX = x; downY = y; pinching = false; panning = false;
            return false;
        case MotionEvent.ACTION_POINTER_DOWN:
            if (e.getPointerCount() == 2) {
                pinching = true; panning = false;
                pinchD0 = dist(e);
                float[] f = toPage((e.getX(0) + e.getX(1)) / 2f, (e.getY(0) + e.getY(1)) / 2f);
                float[] c = shownRect != null ? shownRect : ImagePager.FULL;
                pinchFx = f != null ? f[0] : (c[0] + c[2]) / 2f; pinchFy = f != null ? f[1] : (c[1] + c[3]) / 2f;
                cancelChildren(e);
            }
            return true;
        case MotionEvent.ACTION_MOVE:
            if (pinching) return true;
            if (!panning && st.zoom > 1.01f && (Math.abs(x - downX) > slop || Math.abs(y - downY) > slop)) {
                panning = true;
                cancelChildren(e);
            }
            return panning;
        case MotionEvent.ACTION_POINTER_UP:
            if (pinching && e.getPointerCount() == 2) {
                float d1 = dist(e);
                if (pinchD0 > 0) zoomBy(d1 / pinchD0, pinchFx, pinchFy);
            }
            return true;
        case MotionEvent.ACTION_UP:
            if (pinching) { pinching = false; return true; }
            if (panning) { panning = false; panBy(x - downX, y - downY); return true; }
            if (dblTap && Math.abs(x - downX) < slop && Math.abs(y - downY) < slop) {
                long now = SystemClock.uptimeMillis();
                if (pendingTap != null && now - lastTapAt < 320 && Math.abs(x - lastTapX) < slop * 3 && Math.abs(y - lastTapY) < slop * 3) {
                    ui.removeCallbacks(pendingTap); pendingTap = null;
                    float[] f = toPage(x, y);
                    if (st.zoom > 1.01f) setZoom(1f, 0, 0); else if (f != null) setZoom(2f, f[0], f[1]);
                    cancelChildren(e);
                    return true;
                }
                lastTapAt = now; lastTapX = x; lastTapY = y;
                pendingTap = new Runnable() { @Override public void run() { pendingTap = null; host.tap(); } };
                ui.postDelayed(pendingTap, 320);
                cancelChildren(e);
                return true;
            }
            return false;
        case MotionEvent.ACTION_CANCEL:
            boolean was = pinching || panning;
            pinching = false; panning = false;
            return was;
        default:
            return pinching || panning;
        }
    }

    private void cancelChildren(MotionEvent e) {
        MotionEvent c = MotionEvent.obtain(e);
        c.setAction(MotionEvent.ACTION_CANCEL);
        view.dispatchTouchEvent(c);
        c.recycle();
    }

    private static float dist(MotionEvent e) {
        float dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private void zoomBy(float f, float fx, float fy) {
        if (Math.abs(f - 1f) < 0.12f) return;
        setZoom(ImagePager.clampF(st.zoom * f, 1f, 6f), fx, fy);
    }

    /** 缩放到 z（1 = 适配），放大时停在 (fx, fy) 附近。 */
    void setZoom(float z, final float fx, final float fy) {
        if (z < 1.1f) z = 1f;
        st.zoom = z;
        saveSettings();
        custom = null;
        final int g = ++gen;
        final int p = page;
        final boolean focus = z > 1f;
        cache.clear();
        worker.execute(new Runnable() {
            @Override public void run() {
                if (g != gen) return;
                try {
                    Job j = job(p, 0, false, null);
                    if (focus) {
                        float[] spot = ImagePager.around(fx, fy, j.plan, j.plan.size() > 0 ? union(j.plan) : ImagePager.FULL);
                        j.vi = ImagePager.nearest(j.plan, spot);
                        j.rect = spot;
                        j.bm = renderRect(p, spot, j.size);
                        final float[] sp = spot;
                        ui.post(new Runnable() { @Override public void run() { if (g == gen) custom = sp; } });
                    }
                    deliver(g, j);
                } catch (Throwable t) { fail(t); }
            }
        });
    }

    private static float[] union(List<float[]> pl) {
        float[] u = pl.get(0).clone();
        for (float[] b : pl) { u[0] = Math.min(u[0], b[0]); u[1] = Math.min(u[1], b[1]); u[2] = Math.max(u[2], b[2]); u[3] = Math.max(u[3], b[3]); }
        return u;
    }

    /** 拖动（屏幕像素）：抬手后按拖的距离挪一次（反方向：手往左拖，看右边）。 */
    private void panBy(float dx, float dy) {
        Bitmap b = shown;
        float[] r = custom != null ? custom : shownRect;
        if (b == null || r == null || plan == null) return;
        float fx = -dx / b.getWidth() * (r[2] - r[0]), fy = -dy / b.getHeight() * (r[3] - r[1]);
        final float[] to = ImagePager.pan(r, fx, fy, union(plan));
        if (sameSpot(to, r)) return;
        custom = to;
        request(page, ImagePager.nearest(plan, to), false, to);
    }

    /** PDF 线程上：关文档（阅读页 onDestroy 排在 pdfWorker 上调）。 */
    void close() {
        gen++;
        einkSession.restore();
        PageImages s = src;
        src = null;
        if (s != null) s.close();
        cache.clear();
        if (thumbs != null) thumbs.clear();
    }
}
