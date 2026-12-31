package com.veradroid.home;

import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 重启 Android（包括横竖屏互换）时盖满整屏的提示页。
 *
 * 以前：点“确定”后只有一条 2 秒多的小提示，宿主收拾容器要十来秒，这段时间屏幕上还是原来的页面，点什么都没反应，
 * 看着像没点上或者卡死了（走查 12-23 问题 11：约 12 秒没有反馈）。
 * 现在：先把这一页画出来，再给宿主发命令；它一直留在屏上，直到宿主的开机画面盖上来（Android 停掉时墨水屏保持最后一帧）。
 * 宿主一直没动手（命令没送到、这次不用重启）时 60 秒后自己撤掉并说一声，不会把人关在这一页里。
 */
final class RestartCover {
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final long INK_MS = 700;          // 画完第一帧后，等墨水屏把它刷出来再发命令
    private static final long COVER_INK_MS = 300;    // 换语言：后面的活不会让屏幕停掉，显示桥的合并等待（120 毫秒）过去就行
    private static final long NO_FRAME_MS = 3000;    // 一直没画出来也照样发
    static final long GIVE_UP_MS = 60000;
    private static boolean showing;

    private RestartCover() { }

    /** 重启 Android。 */
    static void restart(Context c) { run(c, "正在重启 Android…", "restart"); }

    /** 盖上提示页再发 cmd。已经盖着时不重复发（连点两下只重启一次）。 */
    static void run(final Context c, final String title, final String cmd) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            H.post(new Runnable() { @Override public void run() { RestartCover.run(c, title, cmd); } });
            return;
        }
        if (showing) return;
        final Context ctx = c.getApplicationContext();
        final WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        final LinearLayout v = page(ctx, L.t(title), L.t("大约 1 分钟，较慢的机器要久一些。不用操作，请稍候"));
        if (!add(wm, v)) { HostLink.cmd(cmd); return; }   // 盖不上：照旧直接重启
        showing = true;
        final Runnable send = new Runnable() { @Override public void run() { HostLink.cmd(cmd); } };
        afterFirstFrame(v, send, INK_MS);
        H.postDelayed(new Runnable() {
            @Override public void run() {
                showing = false;
                try { wm.removeViewImmediate(v); } catch (Throwable ignored) { }
                VeraToast.show(ctx, "重启没有开始，请再试一次");
            }
        }, GIVE_UP_MS);
    }

    /**
     * “正在切换语言…”和下面那句，按切换后的语言直接写在这里，不查词条：这一页要在点下后马上画出来，而读一遍词条在老机型上
     * 英文 1.2 秒、日文近 3 秒（12-25 在 kv-5136 上量的）。和 assets/i18n 里的译文要一致，tests/i18n-test.sh 会对。
     */
    static String[] langWords(String l) {
        if ("en".equals(l)) return new String[] { "Switching language…", "Restarting the home screen, one moment" };
        if ("ja".equals(l)) return new String[] { "言語を切り替えています…", "ホーム画面を再起動しています。しばらくお待ちください" };
        return new String[] { "正在切换语言…", "桌面正在重新启动，请稍候" };
    }

    /** 盖上“正在切换语言…”（l = 切换后的语言）；then 同 show。 */
    static boolean showLang(Context c, String l, Runnable then) {
        String[] w = langWords(l);
        return show(c, w[0], w[1], then);
    }

    /**
     * 只盖一页、不发命令（换界面语言用）：桌面主进程自己先盖上“正在切换语言…”，再去启动单独进程里的提示页。
     * 走查 12-23 下午（2.0.191 候选）：选完语言后先整屏变黑 2.8–4.3 秒才出现提示页——那段是 :lang 进程在启动、它的页还没画出来。
     * 这一层属于主进程，主进程被结束时系统自动撤掉，露出下面已经画好的提示页（同样的字）。盖不上返回 false。
     */
    /** title / sub 原样显示，不再翻译。then 在这一页画出第一帧、墨水屏来得及刷出来以后跑一次（一直没画出来也只等 3 秒）。返回 false 时不跑，由调用方处理。 */
    private static boolean show(Context c, String title, String sub, final Runnable then) {
        try {
            Context ctx = c.getApplicationContext();
            LinearLayout v = page(ctx, title, sub);
            if (!add((WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE), v)) return false;
            if (then != null) afterFirstFrame(v, then, COVER_INK_MS);
            return true;
        } catch (Throwable e) { android.util.Log.w("VeraHome", "cover: " + e); return false; }
    }

    /**
     * v 画完第一帧再等一会儿跑 job；NO_FRAME_MS 内一帧都没画出来也照样跑。只跑一次。
     * onPreDraw 在画之前触发，所以先 post 一下，等这一帧真的画完交出去再开始计时。这一帧什么时候刷到墨水屏上，应用里没有回调；
     * 从盖上到画完用了多久，就再等多久（至少 ms，最多 2 秒）：机器忙的时候画得慢，合成和刷屏也慢。
     */
    private static void afterFirstFrame(LinearLayout v, final Runnable job, final long ms) {
        final Runnable r = new Runnable() {
            private boolean ran;
            @Override public void run() { if (!ran) { ran = true; job.run(); } }   // 3 秒后才画出第一帧时不跑第二次
        };
        final long t0 = android.os.SystemClock.uptimeMillis();
        H.postDelayed(r, NO_FRAME_MS);
        v.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            private boolean seen;
            @Override public boolean onPreDraw() {
                if (!seen) {
                    seen = true;
                    H.removeCallbacks(r);
                    H.post(new Runnable() {
                        @Override public void run() {
                            H.postDelayed(r, Math.max(ms, Math.min(2000, android.os.SystemClock.uptimeMillis() - t0)));
                        }
                    });
                }
                return true;
            }
        });
    }

    /** title / sub 原样显示（调用方已经翻好）：换语言时本进程的词条还是旧语言，不能再过一遍。 */
    static LinearLayout page(Context ctx, String title, String sub) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.WHITE);
        root.setClickable(true);   // 挡住下面页面的点按
        int pad = Ui.dp(ctx, 32);
        root.setPadding(pad, pad, pad, pad);
        TextView t = Ui.text(ctx, "", 24, true);
        t.setText(title);
        t.setGravity(Gravity.CENTER);
        Fonts.title(t);
        root.addView(t);
        TextView s = Ui.text(ctx, "", 15, false);
        s.setText(sub);
        s.setGravity(Gravity.CENTER);
        s.setPadding(0, Ui.dp(ctx, 14), 0, 0);
        root.addView(s);
        return root;
    }

    private static boolean add(WindowManager wm, LinearLayout v) {
        int[] types = { WindowManager.LayoutParams.TYPE_SYSTEM_ERROR, WindowManager.LayoutParams.TYPE_SYSTEM_ALERT };
        for (int i = 0; i < types.length; i++) {
            try {
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, types[i],
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    android.graphics.PixelFormat.OPAQUE);
                lp.windowAnimations = 0;
                lp.setTitle("VeraRestart");
                wm.addView(v, lp);
                return true;
            } catch (Throwable e) { android.util.Log.w("VeraHome", "restart cover (type=" + types[i] + "): " + e); }
        }
        return false;
    }
}
