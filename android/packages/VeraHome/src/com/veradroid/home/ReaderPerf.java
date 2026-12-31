package com.veradroid.home;

import android.os.SystemClock;
import android.util.Log;

/**
 * 阅读器计时日志（perf/reader）：logcat 标签 VeraPerf，每行以 "rp " 开头。默认关，不写盘：
 *   setprop debug.vd.readerperf 1   （下一次打开书生效；0 或不设 = 关；2 = 另外核对分页缓存和预渲染）
 * 打开后每个操作（打开书、翻页、跳章、跳位置、PDF / 漫画换页）只打一行：分段耗时 + 量页面 / 排版 / 画的时间 + 从输入到画完。
 * 屏幕上的“画完”是这一帧交给 SurfaceFlinger 之前；之后显示桥的耗时看宿主 epd 日志（<ctl>/timing 打开时有时间戳，
 * 和 SystemClock.uptimeMillis 同一个 CLOCK_MONOTONIC，日志里的 at= 可以直接对上）。
 * 只在主线程上调 begin / mark / ready / drawn；后台线程只调 log。
 */
final class ReaderPerf {
    private ReaderPerf() { }

    static volatile boolean on;
    /** 1 = 计时；2 = 计时 + 用了分页缓存时再分一遍对比（ReaderActivity.paginateCached）、贴预渲染位图时再画一遍逐字节比（JustifiedText.drawPre），只用来验证。 */
    static volatile int level;

    /** 只在计时打开时生效的对照开关：setprop debug.vd.readerpre 0 = 不预渲染下一页（同一个 APK 前后对比用）。 */
    static volatile boolean noPrerender;

    static void init() {
        try {
            java.lang.reflect.Method m = Class.forName("android.os.SystemProperties").getMethod("getInt", String.class, int.class);
            level = (Integer) m.invoke(null, "debug.vd.readerperf", 0);
            noPrerender = level > 0 && (Integer) m.invoke(null, "debug.vd.readerpre", 1) == 0;
        } catch (Throwable t) { level = 0; noPrerender = false; }
        on = level > 0;
    }

    static void log(String s) { if (on) Log.i("VeraPerf", "rp " + s); }

    private static String op;
    private static long t0, tIn, last, layoutMs;
    private static boolean waiting;
    private static final StringBuilder segs = new StringBuilder();

    /**
     * 开始量一个操作。inputAt：手指按下 / 按键的时间（uptimeMillis，不知道就 0）。
     * async：画面要等后台做完（第一页、PDF 渲染）才算数，ready() 之前的重画不算画完。
     */
    static void begin(String what, long inputAt, boolean async) {
        if (!on) return;
        op = what; t0 = last = SystemClock.uptimeMillis(); tIn = inputAt > 0 && t0 - inputAt < 30000 ? inputAt : 0;
        waiting = async; layoutMs = 0; segs.setLength(0); parts.setLength(0);
    }

    /** 已经在量别的操作（目录跳转里调到 jump）就接着它，否则开始一个；挂着超过 3 秒没画完的旧操作作废。 */
    static void beginIfIdle(String what, long inputAt, boolean async) {
        if (!on) return;
        if (op == null || SystemClock.uptimeMillis() - t0 > 3000) begin(what, inputAt, async);
    }

    /** 这一下的画面要等后台（插图解码）：ready 之前的重画不算。 */
    static void await() { if (on && op != null) waiting = true; }

    static boolean active() { return on && op != null; }

    /** 从上一个记号到现在的一段（同名的几段加在一起写两次也没关系，一行里看得出来）。 */
    static void mark(String seg) {
        if (!on || op == null) return;
        long n = SystemClock.uptimeMillis();
        segs.append(' ').append(seg).append('=').append(n - last);
        last = n;
    }

    /** 后台的活做完、画面已经换上（第一页 / PDF 页）：下一次画完就结束这个操作。 */
    static void ready(String seg) {
        if (!on || op == null) return;
        mark(seg);
        waiting = false;
    }

    private static final StringBuilder parts = new StringBuilder();
    /** 画这一帧时某个控件自己画用了多久（正文 text、页眉页脚 bars）。 */
    static void part(String what, long ms) { if (on && op != null) parts.append(' ').append(what).append('=').append(ms); }

    /** 页面根的 measure + layout 用时（ReaderActivity 的根 FrameLayout 报上来）。 */
    static void laidOut(long ms) { if (on && op != null) layoutMs += ms; }

    /** 页面根画完一帧（draw 用了 drawMs）。 */
    static void drawn(long drawMs) {
        if (!on || op == null) return;
        if (waiting) { parts.setLength(0); return; }
        long now = SystemClock.uptimeMillis();
        Log.i("VeraPerf", "rp " + op + ":" + segs + " layout=" + layoutMs + " draw=" + drawMs + parts
            + " total=" + (now - t0) + (tIn > 0 ? " input->drawn=" + (now - tIn) : "") + " at=" + now);
        op = null;
    }
}
