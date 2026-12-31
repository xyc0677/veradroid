package com.veradroid.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Map;

/**
 * 微信读书预编译时的全屏锁（宿主 compile.sh 的 COMPILE_LOCK，默认开；2026-12-10 用户要求）。
 * 编的时候微信读书不能用（用着编会被叫停、反复重来，或者拿到半截的代码闪退），所以盖一层全屏、吃掉所有点击，
 * 显示进度条、已用时间和预计剩余时间，编完自己撤掉。只留一个“回到 Kindle”按钮（编译暂停，下次进来接着编）。
 * 宿主写 /dev/kfb/ctl/compile.lockui（KEY=value）：stage=compile|download|wait  start=<开始的秒>  est=<预计秒数>  msg=
 * HostService 收到这个文件就叫 sync()；文件没了（编完 / 回 Kindle / 电量低）下一次 5 秒检查时收起。
 * 墨水屏：每 5 秒才看一次，文字真变了才改，显示桥只收到很小的变化。
 */
final class CompileLock {
    static final String FILE = HostLink.CTL + "compile.lockui";
    private static final long TICK_MS = 5000L;
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static WindowManager wm;
    private static View root;
    private static TextView line1, line2;
    private static Bar bar;
    private static String lastKey = "";
    private static Context app;

    private CompileLock() { }

    static boolean showing() { return root != null; }

    private static final Runnable TICK = new Runnable() {
        @Override public void run() {
            if (!new File(FILE).isFile()) { hide(); return; }
            update();
            H.postDelayed(this, TICK_MS);
        }
    };

    /** 文件在就盖上（已经盖着就只刷新文字），不在就收起 */
    static void sync(Context c) {
        if (c == null) return;
        app = c.getApplicationContext();
        if (!new File(FILE).isFile()) { hide(); return; }
        if (root == null) show(app);
        H.removeCallbacks(TICK);
        H.post(TICK);
    }

    private static TextView text(Context c, float dp, boolean bold) {
        TextView t = new TextView(c);
        t.setTextColor(Color.BLACK);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, dp);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        if (bold) t.getPaint().setFakeBoldText(true);
        return t;
    }

    private static void show(Context c) {
        wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return;
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.WHITE);
        int pad = Ui.dp(c, 32);
        box.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams wrap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);

        TextView title = text(c, 26, true);
        title.setText(L.t("微信读书正在预编译"));
        box.addView(title, wrap);
        TextView sub = text(c, 16, false);
        sub.setText(L.t("编完以后打开书、翻页会快很多。\n编的时候不能使用，编完自动回到刚才的界面。"));
        sub.setLineSpacing(0, 1.2f);
        LinearLayout.LayoutParams lps = new LinearLayout.LayoutParams(wrap);
        lps.topMargin = Ui.dp(c, 16);
        box.addView(sub, lps);
        bar = new Bar(c);
        LinearLayout.LayoutParams lpb = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 28));
        lpb.topMargin = Ui.dp(c, 40);
        box.addView(bar, lpb);
        line1 = text(c, 20, true);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(wrap);
        lp1.topMargin = Ui.dp(c, 20);
        box.addView(line1, lp1);
        line2 = text(c, 16, false);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(wrap);
        lp2.topMargin = Ui.dp(c, 10);
        box.addView(line2, lp2);
        Button exit = Ui.button(c, "回到 Kindle（编译暂停，下次进来接着编）", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { HostLink.cmd("exit"); }
        });
        LinearLayout.LayoutParams lpe = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 56));
        lpe.topMargin = Ui.dp(c, 56);
        box.addView(exit, lpe);
        // 吃掉其余所有点击
        box.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) { return true; }
        });
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_SYSTEM_ERROR,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.OPAQUE);
        lp.windowAnimations = 0;
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.setTitle("VeraDroidCompileLock");
        try {
            wm.addView(box, lp);
            root = box;
            lastKey = "";
            android.util.Log.i("VeraHome", "compile lock: shown");
        } catch (Throwable t) {
            root = null;
            android.util.Log.w("VeraHome", "compile lock: " + t);
        }
    }

    static void hide() {
        H.removeCallbacks(TICK);
        if (root != null && wm != null) {
            try { wm.removeViewImmediate(root); } catch (Throwable ignored) { }
            android.util.Log.i("VeraHome", "compile lock: hidden");
        }
        root = null;
    }

    private static Map<String, String> readKv() {
        Map<String, String> m = new HashMap<String, String>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(FILE), "UTF-8"));
            String l;
            int n = 0;
            while ((l = r.readLine()) != null && n++ < 32) {
                int i = l.indexOf('=');
                if (i > 0) m.put(l.substring(0, i), l.substring(i + 1));
            }
        } catch (Throwable ignored) {
        } finally {
            if (r != null) try { r.close(); } catch (Throwable ignored) { }
        }
        return m;
    }

    private static long num(Map<String, String> m, String k) {
        try { String v = m.get(k); return v == null ? 0L : Long.parseLong(v.trim()); } catch (Throwable e) { return 0L; }
    }

    static String mmss(long s) {
        if (s < 0) s = 0;
        if (s >= 3600) return String.format("%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60);
        return String.format("%d:%02d", s / 60, s % 60);
    }

    private static void update() {
        if (root == null) return;
        Map<String, String> m = readKv();
        String stage = m.get("stage");
        if (stage == null) stage = "compile";
        long now = System.currentTimeMillis() / 1000L;
        long start = num(m, "start"), est = num(m, "est");
        long el = start > 0 ? Math.max(0L, now - start) : 0L;
        int pct = -1;
        String l1, l2;
        if ("download".equals(stage)) {
            l1 = L.t("正在下载预编译好的代码");
            l2 = L.f("已用 {0}（下载好就不用在机器上编了）", mmss(el));
        } else if ("wait".equals(stage)) {
            String msg = m.get("msg");
            l1 = L.t(msg != null && msg.length() > 0 ? msg : "马上开始");
            l2 = L.f("已用 {0}", mmss(el));
        } else if (est > 0) {
            // 按这台机器上次编微信读书用的时间（没有记录就按应用大小）估：最多显示到 99%，超过预计就说“快好了”
            pct = (int) Math.min(99L, el * 100L / est);
            l1 = L.f("进度 {0}%", pct);
            long left = est - el;
            l2 = left > 0 ? L.f("已用 {0} · 预计还要 {1}", mmss(el), mmss(left)) : L.f("已用 {0} · 比预计慢一点，快好了", mmss(el));
        } else {
            l1 = L.t("正在编译");
            l2 = L.f("已用 {0}", mmss(el));
        }
        String key = pct + "|" + l1 + "|" + l2;
        if (key.equals(lastKey)) return;
        lastKey = key;
        bar.setPct(pct);
        line1.setText(l1);
        line2.setText(l2);
    }

    /** 进度条：黑框 + 黑色填充；pct < 0 时只画框 */
    static final class Bar extends View {
        private final Paint frame = new Paint(), fill = new Paint();
        private int pct = -1;
        Bar(Context c) {
            super(c);
            frame.setColor(Color.BLACK); frame.setStyle(Paint.Style.STROKE); frame.setStrokeWidth(4f);
            fill.setColor(Color.BLACK); fill.setStyle(Paint.Style.FILL);
        }
        void setPct(int p) { if (p != pct) { pct = p; invalidate(); } }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            c.drawColor(Color.WHITE);
            c.drawRect(2f, 2f, w - 2f, h - 2f, frame);
            if (pct > 0) c.drawRect(8f, 8f, 8f + (w - 16f) * pct / 100f, h - 8f, fill);
        }
    }
}
