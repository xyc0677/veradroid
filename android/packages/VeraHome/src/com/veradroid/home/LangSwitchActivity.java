package com.veradroid.home;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.view.KeyEvent;
import android.widget.LinearLayout;

/**
 * 换界面语言时盖在最上面的“正在切换语言…”页（走查 12-23 问题 7）。
 *
 * 以前：存好设置后桌面进程把自己结束，系统再把它拉起来；这中间屏幕上一个窗口都没有，墨水屏上全黑约 10 秒、什么字都没有。
 * 现在：这一页跑在单独的进程（:lang）里，先画出来，再由它结束桌面主进程；桌面是 persistent 应用，系统马上重新拉起主进程，
 * 这一页等主进程起来以后再打开桌面（打开前在最上层再盖一层同样的字，压住系统给桌面放的白色启动窗），桌面画好、这一页退到后面时自己关掉。
 * 整个过程屏幕上一直是这句话，没有黑屏也没有白屏。
 * 主进程一直没起来（8 秒）也照样打开桌面（打开时系统会起进程）；最多 20 秒后无论如何关掉自己。
 */
public class LangSwitchActivity extends Activity {
    static final String EXTRA_PID = "pid";
    private final Handler h = new Handler();
    private int oldPid;
    private long t0;
    private boolean killed, homeSent;
    static final long COVER_HOLD_MS = 700;
    private static final long POLL_MS = 150;

    /** 桌面主进程里调：打开这一页（它会结束调用方所在的进程）。打不开时退回老办法：自己结束进程。 */
    static void start(Activity a) {
        try {
            Intent i = new Intent(a, LangSwitchActivity.class);
            i.putExtra(EXTRA_PID, android.os.Process.myPid());
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            a.startActivity(i);
        } catch (Throwable e) {
            android.os.Process.killProcess(android.os.Process.myPid());
        }
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        oldPid = getIntent() != null ? getIntent().getIntExtra(EXTRA_PID, 0) : 0;
        // 和主进程盖的那层同一页、同样的字；按刚存的设置定语言，不读词条（读了要多等 1–3 秒）
        String[] w = RestartCover.langWords(L.stored(this));
        LinearLayout root = RestartCover.page(this, w[0], w[1]);
        setContentView(root);
        VeraApp.clearTopShadow(this);   // 这个进程的 VeraApp 不注册全局回调，顶上那条灰色阴影在这里自己去掉
        t0 = android.os.SystemClock.uptimeMillis();
        // 先让这一页真的画出来，再结束桌面主进程：主进程盖着的那层白底提示跟着主进程一起消失，这时下面必须已经是这一页
        // （以前固定等 900 毫秒，慢的机器上这一页还没画出来主进程就没了，中间露出黑屏）。第一帧画出后再等 700 毫秒；
        // 一直画不出来也只等 4 秒。
        h.postDelayed(killOld, 4000);
        root.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            private boolean seen;
            @Override public boolean onPreDraw() {
                if (!seen) { seen = true; h.removeCallbacks(killOld); h.postDelayed(killOld, 700); }
                return true;
            }
        });
        h.postDelayed(new Runnable() { @Override public void run() { finish(); } }, 20000);
    }

    private final Runnable killOld = new Runnable() {
        @Override public void run() {
            if (oldPid > 0 && oldPid != android.os.Process.myPid()) {
                try { android.os.Process.killProcess(oldPid); } catch (Throwable ignored) { }
            }
            killed = true;
            h.postDelayed(waitMain, POLL_MS);
        }
    };

    /** 等系统把桌面主进程重新拉起来（新 pid）就打开桌面。不用再等它起好服务：打开桌面的请求会排在进程初始化后面，屏幕上一直是提示。 */
    private final Runnable waitMain = new Runnable() {
        @Override public void run() {
            boolean up = mainUp();
            long el = android.os.SystemClock.uptimeMillis() - t0;
            if (up || el > 8000) { h.post(openHome); return; }
            h.postDelayed(this, POLL_MS);
        }
    };

    private final Runnable openHome = new Runnable() {
        @Override public void run() {
            if (homeSent) return;
            homeSent = true;
            // 走查 12-23 晚（2.0.194）：提示页之后、桌面出来之前有 3 秒以上的纯白——那是系统给桌面放的“启动中”白窗，
            // 盖在这一页上面，桌面第一帧画出来才撤。打开桌面之前先在最上层再盖一层同样的字（属于这个进程，进程结束时系统自动撤掉），
            // 白窗就被压在下面看不到；等桌面画好、这一页被停掉后再关。
            RestartCover.showLang(LangSwitchActivity.this, L.stored(LangSwitchActivity.this), null);
            try {
                Intent i = new Intent(Intent.ACTION_MAIN);
                i.addCategory(Intent.CATEGORY_HOME);
                i.setPackage(getPackageName());
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Throwable e) {
                finish();
            }
        }
    };

    private boolean mainUp() {
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            java.util.List<ActivityManager.RunningAppProcessInfo> ps = am.getRunningAppProcesses();
            if (ps == null) return false;
            for (ActivityManager.RunningAppProcessInfo p : ps) {
                if (getPackageName().equals(p.processName) && p.pid != oldPid) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** 桌面盖上来、这一页退到后面：任务完成。 */
    @Override protected void onStop() {
        super.onStop();
        // 系统在桌面画完第一帧、主线程空下来以后才停这一页；再留一小会儿让桌面把首屏内容填好，然后关掉（最上层那层字跟着进程一起消失）
        if (homeSent) h.postDelayed(new Runnable() { @Override public void run() { finish(); } }, COVER_HOLD_MS);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) return true;   // 切换中不让返回（返回到的是正被结束的桌面）
        return super.dispatchKeyEvent(e);
    }

    @Override protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
        // 这个进程只为这一页存在：关掉以后不留着占内存
        if (isFinishing()) android.os.Process.killProcess(android.os.Process.myPid());
    }
}
