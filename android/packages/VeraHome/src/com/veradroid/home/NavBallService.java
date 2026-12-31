// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.input.InputManager;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.LinearLayout;
import java.lang.reflect.Method;

/**
 * 悬浮导航球（对标清单：文石导航球）。手势很全但新用户记不住：屏幕边上放一个可以拖动的小圆点，点一下展开五个动作——
 * 返回、主页、多任务、整屏刷新、下拉面板，再点一下收起。默认关（设置 › 导航里打开）。
 * 墨水屏：没有动画；拖动时不跟手重画，松手才挪一次；展开 / 收起各只改一次布局。
 */
public class NavBallService extends Service {
    private static final String TAG = "VeraNavBall";
    static final String KEY_ON = "navball", KEY_X = "navball_x", KEY_Y = "navball_y";
    static final int BALL_DP = 46, GAP_DP = 6;

    static boolean on(Context c) { return Store.prefs(c, "home").getBoolean(KEY_ON, false); }
    static void apply(Context c) {
        Intent i = new Intent(c, NavBallService.class);
        try { if (on(c)) c.startService(i); else c.stopService(i); }
        catch (Throwable t) { Log.w(TAG, "apply: " + t); }
    }

    /** 松手时球落在哪：不出屏幕。纯函数，JVM 可测。 */
    static int clamp(int v, int size, int screen) {
        if (screen <= size) return 0;
        return v < 0 ? 0 : (v > screen - size ? screen - size : v);
    }

    /**
     * 屏幕尺寸变了（转屏）以后球该落在哪一边的坐标。纯函数，JVM 可测。
     * 贴着右 / 下半边的，保持到那一边的距离；在左 / 上半边的，保持到这一边的距离。以前坐标原样不动：
     * 竖屏贴右边的球转成横屏后停在屏幕中部（走查 12-23）。
     */
    static int rotated(int v, int size, int oldScreen, int newScreen) {
        if (oldScreen <= 0 || oldScreen == newScreen) return clamp(v, size, newScreen);
        int far = oldScreen - (v + size);                      // 到右 / 下边的距离
        return clamp(v + size / 2 > oldScreen / 2 ? newScreen - size - Math.max(0, far) : v, size, newScreen);
    }

    private WindowManager wm;
    private LinearLayout root, menu;
    private View ball;
    private WindowManager.LayoutParams lp;
    private boolean open;
    private int ballPx, gapPx;
    /** 上一次摆球时的屏幕宽高（转屏时用来换算位置）。 */
    private int[] scr;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (root == null) show();
        return START_STICKY;
    }

    @Override public void onDestroy() {
        if (root != null && wm != null) { try { wm.removeView(root); } catch (Throwable t) { Log.w(TAG, "remove: " + t); } }
        root = null;
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (root == null || lp == null) return;
        int[] n = screen();
        if (scr != null && scr[0] == n[0] && scr[1] == n[1]) return;
        if (open) toggle(false);
        lp.x = rotated(lp.x, ballPx, scr == null ? 0 : scr[0], n[0]);
        lp.y = rotated(lp.y, ballPx, scr == null ? 0 : scr[1], n[1]);
        scr = n;
        try { wm.updateViewLayout(root, lp); } catch (Throwable t) { Log.w(TAG, "rotate: " + t); }
    }

    private int[] screen() {
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        return new int[] { m.widthPixels, m.heightPixels };
    }

    private void show() {
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        ballPx = Ui.dp(this, BALL_DP); gapPx = Ui.dp(this, GAP_DP);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setVisibility(View.GONE);
        menu.addView(action(Icons.Kind.BACK, new Runnable() { @Override public void run() { key(KeyEvent.KEYCODE_BACK); } }));
        menu.addView(action(Icons.Kind.HOME, new Runnable() { @Override public void run() {
            try { startActivity(HomeActivity.homeIntent(NavBallService.this)); } catch (Throwable t) { Log.w(TAG, "home: " + t); } } }));
        menu.addView(action(Icons.Kind.SWITCH, new Runnable() { @Override public void run() {
            try {
                Intent i = new Intent(NavBallService.this, SwitcherActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                startActivity(i);
            } catch (Throwable t) { Log.w(TAG, "recents: " + t); } } }));
        menu.addView(action(Icons.Kind.REFRESH, new Runnable() { @Override public void run() { HostLink.cmd("clear"); } }));
        menu.addView(action(Icons.Kind.SLIDERS, new Runnable() { @Override public void run() {
            try { Panel.open(NavBallService.this); } catch (Throwable t) { Log.w(TAG, "panel: " + t); } } }));
        root.addView(menu);
        ball = ballView();
        root.addView(ball, new LinearLayout.LayoutParams(ballPx, ballPx));

        // 走查 12-23：菜单展开后点外面不收起，一直盖着正文
        root.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE && open) toggle(false);
                return false;
            }
        });
        int[] s = screen();
        scr = s;
        SharedPreferences p = Store.prefs(this, "home");
        lp = new WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.x = clamp(p.getInt(KEY_X, s[0] - ballPx - gapPx), ballPx, s[0]);
        lp.y = clamp(p.getInt(KEY_Y, s[1] * 6 / 10), ballPx, s[1]);
        lp.windowAnimations = 0;
        lp.setTitle("VeraNavBall");
        try { wm.addView(root, lp); }
        catch (Throwable t) { Log.w(TAG, "cannot add nav ball: " + t); root = null; stopSelf(); }
    }

    private GradientDrawable box(boolean round) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.WHITE);
        g.setStroke(Blocks.stroke(this), Color.BLACK);   // 和方块风格同一套框线、圆角
        if (round) g.setShape(GradientDrawable.OVAL); else g.setCornerRadius(Blocks.radius(this));
        return g;
    }

    private View action(Icons.Kind k, final Runnable r) {
        LinearLayout b = new LinearLayout(this);
        b.setGravity(Gravity.CENTER);
        b.setBackground(box(false));
        b.addView(new Icons.IconView(this, k), new LinearLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24)));
        Ui.fast(b);
        b.setClickable(true);
        b.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            if (LockScreen.showing()) return;
            toggle(false);               // 先收起，再做动作：动作打开的页面不被展开的菜单挡着
            r.run();
        } });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ballPx, ballPx);
        p.bottomMargin = gapPx;
        b.setLayoutParams(p);
        return b;
    }

    private View ballView() {
        LinearLayout b = new LinearLayout(this);
        b.setGravity(Gravity.CENTER);
        b.setBackground(box(true));
        View dot = new View(this);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL); d.setColor(Color.BLACK);
        dot.setBackground(d);
        b.addView(dot, new LinearLayout.LayoutParams(Ui.dp(this, 12), Ui.dp(this, 12)));
        final int slop = ViewConfiguration.get(this).getScaledTouchSlop() * 2;
        b.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy; boolean drag;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: dx = e.getRawX(); dy = e.getRawY(); drag = false; return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!drag && (Math.abs(e.getRawX() - dx) > slop || Math.abs(e.getRawY() - dy) > slop)) drag = true;
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (LockScreen.showing()) return true;
                        if (drag) moveBy((int) (e.getRawX() - dx), (int) (e.getRawY() - dy));
                        else toggle(!open);
                        return true;
                    default: return true;
                }
            }
        });
        return b;
    }

    /** 菜单在球的上面：展开时窗口往上长，球留在原地。 */
    private int menuPx() { return (ballPx + gapPx) * menu.getChildCount(); }

    /** 展开时窗口往上挪了多少（球靠近屏幕顶时放不下整串菜单，只挪到 0，菜单不出屏）。 */
    private int shift;

    private void toggle(boolean want) {
        if (root == null || want == open) return;
        open = want;
        menu.setVisibility(open ? View.VISIBLE : View.GONE);
        if (open) { shift = Math.min(menuPx(), lp.y); lp.y -= shift; }
        else { lp.y += shift; shift = 0; }
        // 只在菜单展开时要“点在外面”的通知（FLAG_WATCH_OUTSIDE_TOUCH：点按本身照常落到下面的应用）；
        // 收起时去掉，平时每次点屏幕不用多唤醒桌面进程一次
        if (open) lp.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        else lp.flags &= ~WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        try { wm.updateViewLayout(root, lp); } catch (Throwable t) { Log.w(TAG, "toggle: " + t); }
    }

    private void moveBy(int mx, int my) {
        if (root == null) return;
        if (open) toggle(false);
        int[] s = screen();
        lp.x = clamp(lp.x + mx, ballPx, s[0]);
        lp.y = clamp(lp.y + my, ballPx, s[1]);
        try { wm.updateViewLayout(root, lp); } catch (Throwable t) { Log.w(TAG, "move: " + t); }
        Store.prefs(this, "home").edit().putInt(KEY_X, lp.x).putInt(KEY_Y, lp.y).apply();
    }

    private void key(int code) {
        try {
            InputManager im = (InputManager) getSystemService(Context.INPUT_SERVICE);
            Method m = InputManager.class.getMethod("injectInputEvent", InputEvent.class, int.class);
            long now = SystemClock.uptimeMillis();
            for (int action : new int[] { KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP }) {
                KeyEvent e = new KeyEvent(now, now, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                    KeyEvent.FLAG_FROM_SYSTEM | KeyEvent.FLAG_VIRTUAL_HARD_KEY, InputDevice.SOURCE_KEYBOARD);
                m.invoke(im, e, 0);
            }
        } catch (Throwable t) { Log.w(TAG, "inject key failed: " + t); }
    }
}
