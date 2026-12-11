// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Kindle 风格的状态栏：顶部一条很窄的白条，左边时间、右边电量，点一下打开下拉面板。
 * 只在“设置 → 桌面 → 状态栏”打开时显示；桌面和面板自己已经有顶栏，所以它们在前台时隐藏。
 * 用 TYPE_PHONE 覆盖在别的 App 上；需要 SYSTEM_ALERT_WINDOW（安装后用 appops 放行）。
 *
 * 让位：容器里没有 SystemUI，系统以为顶上没有状态栏，应用拿到的顶部 inset 是 0，这一条就盖在应用上面
 * （微信读书书架这类“沉浸式状态栏”页面：搜索框被时间压住）。所以另外加一个看不见、不接触摸的 TYPE_STATUS_BAR 窗口，
 * 系统就按真的状态栏给应用留出 status_bar_height（各机型按自己的密度换算）；这一条也用同样的高度，正好盖住让出来的那一截。
 * 全屏的应用（阅读页）系统自己把这个占位窗口藏起来，不让位，和以前一样只盖一条。
 */
public class StatusBarService extends Service {
    private static final String TAG = "VeraStatusBar";
    private static boolean legacySuppressed = false;   // 兼容旧调用方（无 owner）
    private static final java.util.Set<Object> suppressors = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<Object, Boolean>());
    private WindowManager wm;
    private View bar;
    private View reserve;                       // 看不见的 TYPE_STATUS_BAR：只为让系统给应用留出顶部
    private static volatile boolean reserving;  // 占位窗口在：别的页面不用自己再让（Blocks.statusInset）
    private TextView clock, batt;
    private WifiIconView wifiIcon;
    private BtIconView btIcon;
    private final Handler handler = new Handler();
    private final java.io.File hostSleep = new java.io.File(HostLink.CTL + "sleep");
    private long batterySampleHour = -1;
    private int batterySamplePct = -1;
    private boolean batterySampleCharging;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refreshNow();
            scheduleFallbackTick();
        }
    };

    /** 系统的分钟广播 / 改时间 / 改时区：与系统对齐唤醒；关屏时停止自建定时器。 */
    private final BroadcastReceiver timeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (!Intent.ACTION_SCREEN_OFF.equals(i.getAction())) refreshNow();
            scheduleFallbackTick();
        }
    };
    private boolean timeReceiverOn;
    private final CtlWatch.Listener ctl = new CtlWatch.Listener() {
        @Override public void onCtl(String name) {
            if ("status".equals(name) || "batt".equals(name) || "sleep".equals(name)) {
                handler.post(new Runnable() {
                    @Override public void run() {
                        refreshNow();
                        scheduleFallbackTick();
                    }
                });
            }
        }
    };
    private boolean ctlOn;

    /** 时间只显示到分钟：在整分钟后一点点更新。以前固定每 2 分钟一次，时间最多慢 2 分钟（应用里看到 04:13，其实已经 04:14 多）。 */
    private static long toNextMinute() { return 60000 - System.currentTimeMillis() % 60000 + 300; }

    public static void start(Context c) { c.startService(new Intent(c, StatusBarService.class)); }
    public static void stop(Context c) { c.stopService(new Intent(c, StatusBarService.class)); }
    public static synchronized void setSuppressed(boolean v) { legacySuppressed = v; }
    /** 按页面持有者抑止状态栏：避免半屏/透明弹窗或页面切换时互相冲掉抑止态。 */
    /** 下拉面板（经典 / 方块）打开期间的抑止持有者。 */
    static final Object PANEL_OWNER_TOKEN = new Object();
    public static synchronized void suppress(Object owner, boolean v) {
        if (owner == null) { legacySuppressed = v; return; }
        if (v) suppressors.add(owner);
        else suppressors.remove(owner);
    }
    /** 设置的二级页面要不要让开状态栏（#151 #182：以前所有二级页面都藏掉，检查更新时看不到 Wi-Fi、电量和时间）。
     *  用户开着状态栏就照常显示：页面是非全屏主题，系统按占位窗口（TYPE_STATUS_BAR）自动把内容排在它下面。 */
    static boolean hideOnSubPage(Context c) { return !Store.prefs(c, "home").getBoolean("statusbar", false); }
    /** 清除全部抑止持有者（如内置阅读器首帧就绪、需要立刻放出状态栏时）。 */
    static synchronized void releaseAll() {
        legacySuppressed = false;
        suppressors.clear();
    }
    private static synchronized boolean isSuppressed() { return legacySuppressed || !suppressors.isEmpty(); }
    /** 角落小状态（MiniStatusService）用同一套抑止：桌面 / 面板 / 设置页在前台时不显示。 */
    static boolean suppressedNow() { return isSuppressed(); }
    private static final String POLICY_HIDE_STATUS = "immersive.status=*";

    /**
     * 自己画顶部状态栏的全屏应用（KOReader）：我们这一条盖在它的状态栏上面，看起来是两条，还挡住它顶上的一截（#84）。
     * 它在前台时让开，回到别的应用再出来。HostService 每次前台切换时调。
     */
    private static final Object OWN_BAR_APP = new Object();
    static boolean ownsStatusBar(String pkg) { return pkg != null && pkg.startsWith("org.koreader."); }
    static void onForeground(Context c, String pkg) {
        boolean hide = ownsStatusBar(pkg), was;
        synchronized (StatusBarService.class) { was = suppressors.contains(OWN_BAR_APP); }
        if (hide == was) return;
        suppress(OWN_BAR_APP, hide);
        refresh(c);
    }

    /** 同步系统级 policy_control：完整状态栏和顶部角落小状态都关闭时，强制第三方应用隐藏顶部状态栏占位；任一在顶部占位时恢复。 */
    static void syncPolicy(Context c, boolean statusBarOn) {
        if (c == null) return;
        boolean keepTop = statusBarOn || MiniStatusService.wantsTopReserve(c);
        try {
            android.content.ContentResolver cr = c.getContentResolver();
            String cur = android.provider.Settings.Global.getString(cr, "policy_control");
            if (!keepTop) {
                if (!POLICY_HIDE_STATUS.equals(cur)) {
                    android.provider.Settings.Global.putString(cr, "policy_control", POLICY_HIDE_STATUS);
                }
            } else if (POLICY_HIDE_STATUS.equals(cur)) {
                android.provider.Settings.Global.putString(cr, "policy_control", "");
            }
        } catch (Throwable t) {
            Log.w(TAG, "syncPolicy(" + statusBarOn + ") failed: " + t);
        }
    }

    public static void refresh(Context c) {
        MiniStatusService.sync(c);   // 抑止 / 设置变了：角落小状态也跟着显示或隐藏
        if (!Store.prefs(c, "home").getBoolean("statusbar", false)) {
            syncPolicy(c, false);
            stop(c);
            return;
        }
        c.startService(new Intent(c, StatusBarService.class));
    }
    /** 系统按真的状态栏给应用留出顶部了（占位窗口加上了）。 */
    static boolean reserving() { return reserving || MiniStatusService.reserving(); }

    /** 状态栏高度：系统的 status_bar_height（24dp，按各机型的显示密度换算），拿不到时 24dp。 */
    static int height(Context c) {
        try {
            android.content.res.Resources r = android.content.res.Resources.getSystem();
            int id = r.getIdentifier("status_bar_height", "dimen", "android");
            if (id != 0) { int h = r.getDimensionPixelSize(id); if (h > 0) return h; }
        } catch (Throwable ignored) { }
        return Ui.dp(c, 24);
    }

    @Override public IBinder onBind(Intent i) { return null; }
    @Override public int onStartCommand(Intent i, int flags, int startId) {
        boolean on = Store.prefs(this, "home").getBoolean("statusbar", false);
        syncPolicy(this, on);
        if (!on) { hide(); stopSelf(); return START_NOT_STICKY; }
        refreshNow();
        handler.removeCallbacks(tick);
        if (!timeReceiverOn) {
            IntentFilter tf = new IntentFilter(Intent.ACTION_TIME_TICK);
            tf.addAction(Intent.ACTION_TIME_CHANGED); tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            tf.addAction(Intent.ACTION_SCREEN_ON); tf.addAction(Intent.ACTION_SCREEN_OFF);
            try { registerReceiver(timeReceiver, tf); timeReceiverOn = true; } catch (Throwable ignored) { }
        }
        scheduleFallbackTick();
        if (!ctlOn) { CtlWatch.add(ctl); ctlOn = true; }
        return START_STICKY;
    }

    private boolean enabled() {
        return Store.prefs(this, "home").getBoolean("statusbar", false);
    }

    private boolean screenActive() {
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        return !hostSleep.exists() && (pm == null || pm.isInteractive());
    }

    private void scheduleFallbackTick() {
        handler.removeCallbacks(tick);
        if (!timeReceiverOn && screenActive()) handler.postDelayed(tick, toNextMinute());
    }

    private void refreshNow() {
        if (!enabled() || isSuppressed()) { hide(); return; }
        if (!screenActive()) return;
        if (bar != null && builtBlocks != Blocks.on(this)) hide();   // 界面风格换了：按新风格重搭这一条
        show();
        // 主题：statusbar.json 可以关掉时间/电量、改时间格式、在左边加一段文字
        org.json.JSONObject cfg = Theme.statusBar();
        if (clock != null) {
            String fmt = cfg.optString("clock_format", Ui.clockPattern(this));
            String now;
            try { now = new SimpleDateFormat(fmt, Locale.CHINA).format(new Date()); }
            catch (Throwable t) { now = new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date()); }
            String text = cfg.optString("text", "").trim();
            if (!cfg.optBoolean("clock", true)) now = "";
            String clockText = text.length() == 0 ? now : now.length() == 0 ? text : text + "   " + now;
            if (!clockText.equals(String.valueOf(clock.getText()))) clock.setText(clockText);
        }
        java.util.Map<String, String> hst = null;
        try { hst = HostLink.status(this); } catch (Throwable ignored) { }
        if (wifiIcon != null) {
            boolean showWifi = cfg.optBoolean("wifi", true) && hst != null;
            wifiIcon.setVisibility(showWifi ? View.VISIBLE : View.GONE);
            if (showWifi) wifiIcon.setState(MiniLogic.wifiState(hst.get("wifi"), hst.get("lanip")));
        }
        if (btIcon != null) {
            boolean showBt = cfg.optBoolean("battery", true) && cfg.optBoolean("bluetooth", true)
                && hst != null && "1".equals(hst.get("btsupported"));
            btIcon.setVisibility(showBt ? View.VISIBLE : View.GONE);
            if (showBt) btIcon.setState(MiniLogic.btState(hst.get("bton"), hst.get("btdev")));
        }
        if (batt != null) batt.setVisibility(cfg.optBoolean("battery", true) ? View.VISIBLE : View.GONE);
        if (batt != null) {
            int p = -1;
            boolean charging = false;
            int[] hb = HostLink.hostBattery();
            if (hb != null) {
                p = hb[0];
                charging = hb[1] == 1;
            }
            if (p < 0) {
                try {
                    BatteryManager bm = (BatteryManager) getSystemService(BATTERY_SERVICE);
                    if (bm != null) {
                        int raw = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                        if (raw >= 0 && raw <= 100) p = raw;
                        charging = bm.isCharging();
                    }
                } catch (Throwable ignored) { }
            }
            if (p < 0) {
                try {
                    Intent bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                    if (bi != null) {
                        int lv = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                        int sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                        if (lv >= 0 && sc > 0) p = Math.min(100, lv * 100 / sc);
                        int st = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                        charging = (st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL);
                    }
                } catch (Throwable ignored) { }
            }
            if (p < 0 && hst != null) {
                try {
                    int hp = HostLink.num(hst, "battery", -1);
                    if (hp >= 0 && hp <= 100) p = hp;
                    if ("1".equals(hst.get("charging"))) charging = true;
                } catch (Throwable ignored) { }
            }
            String battText = p >= 0 ? p + "%" : "";
            if (!battText.equals(String.valueOf(batt.getText()))) batt.setText(battText);
            long hour = System.currentTimeMillis() / 3600000L;
            if (p >= 0 && (hour != batterySampleHour || p != batterySamplePct || charging != batterySampleCharging)) {
                Stats.sampleBattery(this, p, charging);
                batterySampleHour = hour;
                batterySamplePct = p;
                batterySampleCharging = charging;
            }
        }
    }

    private boolean builtBlocks;
    private int builtHeight;
    private float builtScaled;

    /**
     * 字号封顶（QQ 群 #127，KPW4）：时间 / 电量的字号是 sp，跟着系统字号（和桌面“文字与图标大小”）一起放大，
     * 但这一条的高度是系统的 status_bar_height（24dp）不变，字一大就上下出格、被切掉。按这个字体实际的行高算出这一条
     * 放得下的最大字号，超了就压到这个字号；没超（默认字号）就不动。系统字号再小也不往下压，照常跟着变小。
     */
    private void fitText(TextView tv, int barH) {
        if (tv == null) return;
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        float avail = barH - dp(2) * 2;   // 上下各 2dp 的 padding（见 show()）
        if (avail <= 0) return;
        float size = tv.getTextSize();
        android.graphics.Paint.FontMetrics fm = tv.getPaint().getFontMetrics();
        float ratio = size > 0 ? (fm.descent - fm.ascent) / size : 1.2f;
        if (ratio < 1f || ratio > 2f) ratio = 1.2f;
        float max = avail / ratio;
        if (size > max) tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, (float) Math.floor(max));
    }

    /**
     * 显示密度变了（appprof.sh 给多看这类应用临时换密度）：系统按新密度的 status_bar_height 让位，
     * 这一条也按新高度重搭，不然让出来的那一截有一段没盖住（应用自己的状态栏底色露出来）。
     */
    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (bar == null) return;
        // 高度变了（换密度）或系统字号变了（#127：字号要按新的字号重新封顶）：重搭这一条
        if (height(this) == builtHeight && getResources().getDisplayMetrics().scaledDensity == builtScaled) return;
        removeBar();   // 只换这一条；占位窗口留着改高度（系统里只能有一个状态栏窗口，撤了马上再加会被拒）
        refreshNow();
    }

    private void show() {
        if (bar != null) return;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        builtBlocks = Blocks.on(this);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(Color.WHITE);
        row.setPadding(dp(8), dp(2), dp(4), dp(2));
        clock = Ui.text(this, "", 14, true);
        batt = Ui.text(this, "", 13, true);
        clock.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        batt.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
        // 不抗锯齿：状态栏每分钟只刷时钟那一小块，用的是 DU（只有黑白两级）+ 抖动。抗锯齿字边上的灰点被抖成斜纹，
        // 每分钟换一次图案，看起来就是“左上角斜着闪”（PW6 真机：每 60 s 一次 24x22 的 DU，就是分钟那一位）。纯黑白的字 DU 刷出来和原图一样。
        for (TextView tv : new TextView[] { clock, batt }) {
            tv.setIncludeFontPadding(false);
            tv.getPaint().setAntiAlias(false);
            tv.getPaint().setSubpixelText(false);
        }
        row.addView(clock, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));
        wifiIcon = new WifiIconView(this);
        wifiIcon.setVisibility(View.GONE);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(dp(17), dp(16));
        wp.rightMargin = dp(6);
        row.addView(wifiIcon, wp);
        btIcon = new BtIconView(this, false);
        btIcon.setVisibility(View.GONE);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(16), dp(16));
        bp.rightMargin = dp(6);
        row.addView(btIcon, bp);
        row.addView(batt, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
        // 状态栏只有 20dp 高（现在是系统的 status_bar_height，24dp）。以前用 14dp 的线条箭头（﹀）：线只有 2 像素，墨水屏抖动后又淡又细，看起来像残缺的，
        // 还贴着屏幕右边。改成实心倒三角 ▼（14dp 宽、8dp 高），离右边 10dp；整行仍然都能点开面板。
        View chev = new View(this) {
            private final android.graphics.Paint fill = new android.graphics.Paint();   // 不抗锯齿，理由同上
            private final android.graphics.Path tri = new android.graphics.Path();
            @Override protected void onDraw(android.graphics.Canvas c) {
                float w = getWidth(), h = getHeight();
                fill.setColor(Color.BLACK);
                fill.setStyle(android.graphics.Paint.Style.FILL);
                tri.reset();
                tri.moveTo(0, 0);
                tri.lineTo(w, 0);
                tri.lineTo(w / 2f, h);
                tri.close();
                c.drawPath(tri, fill);
            }
        };
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(14), dp(7));
        cp.leftMargin = dp(10); cp.rightMargin = dp(10);
        if (builtBlocks) {
            // 方块风格：只有时间和电量（粗体），右边留出同样的边距；底下一条实心黑线（2 像素以上，不是会抖成虚线的 1 像素）
            Fonts.apply(batt, true);
            batt.setTextSize(13);
            batt.setPadding(0, 0, dp(8), 0);
        } else row.addView(chev, cp);
        // Click or short pull-down both open the panel.  There is no black
        // divider rule: on e-ink a 1px rule reads as a thick, broken line.
        row.setOnTouchListener(new View.OnTouchListener() {
            private float downY;
            private boolean dragging;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downY = e.getRawY(); dragging = false; return true;
                    case MotionEvent.ACTION_MOVE:
                        if (e.getRawY() - downY > dp(8)) dragging = true;
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        dragging = false;
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (e.getRawX() < 0 || e.getRawY() < 0) { dragging = false; return true; }
                        if (dragging || e.getRawY() - downY > dp(8)) openPanel();
                        else openPanel();
                        return true;
                }
                return false;
            }
        });
        int h = height(this);
        builtHeight = h;
        builtScaled = getResources().getDisplayMetrics().scaledDensity;
        fitText(clock, h);
        fitText(batt, h);
        // 方块风格以前在这一条下面加一道黑线：盖在别的应用上面时就是“多出来一条线”（QQ 群 #104，KT6），和经典风格一样不加
        wrap.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, h));
        addReserve(h);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, h,
                WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.windowAnimations = 0;
        lp.setTitle("VeraStatusBar");
        try {
            wm.addView(wrap, lp);
            bar = wrap;
        } catch (Throwable t) {
            Log.w(TAG, "cannot add status bar: " + t);
            bar = null;
            hide();   // 这一条没加上：占位窗口也撤掉，不然应用顶上空一截
        }
    }

    /**
     * 占位窗口：TYPE_STATUS_BAR（要 STATUS_BAR_SERVICE，平台签名有），透明、不接触摸、不拿焦点。
     * 系统里只能有一个状态栏窗口；容器里没有 SystemUI，所以这里能加上。加不上（老镜像 / 没有权限）就和以前一样只盖一条。
     */
    private void addReserve(int h) {
        if (reserve != null) {
            try {
                WindowManager.LayoutParams rl = (WindowManager.LayoutParams) reserve.getLayoutParams();
                if (rl.height != h) { rl.height = h; wm.updateViewLayout(reserve, rl); }
            } catch (Throwable ignored) { }
            return;
        }
        View v = new View(this);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, h,
                WindowManager.LayoutParams.TYPE_STATUS_BAR,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSPARENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.windowAnimations = 0;
        lp.setTitle("VeraStatusReserve");
        try {
            wm.addView(v, lp);
            reserve = v;
            reserving = true;
        } catch (Throwable t) {
            Log.w(TAG, "status bar reserve not added (apps keep the full height): " + t);
        }
    }

    private void removeBar() {
        if (bar == null) return;
        try { wm.removeView(bar); } catch (Throwable ignored) { }
        bar = null;
    }

    private void hide() {
        removeBar();
        if (reserve != null) {
            // 马上撤（removeView 是异步的）：紧接着再 show 时系统里还有旧的状态栏窗口，新的会被拒
            try { wm.removeViewImmediate(reserve); } catch (Throwable ignored) { }
            reserve = null;
        }
        reserving = false;
    }

    private void openPanel() {
        Perf.begin();
        Panel.open(this);
    }

    private int dp(int v) { return Ui.dp(this, v); }

    @Override public void onDestroy() {
        handler.removeCallbacks(tick);
        if (timeReceiverOn) { try { unregisterReceiver(timeReceiver); } catch (Throwable ignored) { } timeReceiverOn = false; }
        if (ctlOn) { CtlWatch.remove(ctl); ctlOn = false; }
        hide();
        super.onDestroy();
    }

    /** 三态 Wi-Fi 图标：已连上=实线三弧、开着未连=虚线三弧、关闭=带斜杠（纯黑白不抗锯齿）。 */
    static final class WifiIconView extends View {
        private final android.graphics.Paint arc = new android.graphics.Paint();
        private final android.graphics.Paint dot = new android.graphics.Paint();
        private final android.graphics.Paint slash = new android.graphics.Paint();
        private final android.graphics.Paint halo = new android.graphics.Paint();
        private final android.graphics.DashPathEffect dash = new android.graphics.DashPathEffect(new float[] { 3, 3 }, 0);
        private final android.graphics.RectF oval = new android.graphics.RectF();
        private int state = MiniLogic.WIFI_NOLINK;

        WifiIconView(Context c) {
            super(c);
            int sw = Math.max(2, Ui.dp(c, 2));
            arc.setStyle(android.graphics.Paint.Style.STROKE);
            arc.setColor(Color.BLACK);
            arc.setStrokeWidth(sw);
            arc.setAntiAlias(false);
            dot.setStyle(android.graphics.Paint.Style.FILL);
            dot.setColor(Color.BLACK);
            dot.setAntiAlias(false);
            slash.setColor(Color.BLACK);
            slash.setStrokeWidth(sw);
            slash.setAntiAlias(false);
            halo.setColor(Color.WHITE);
            halo.setStrokeWidth(Math.max(4, Ui.dp(c, 4)));
            halo.setAntiAlias(false);
        }

        void setState(int s) {
            if (s != state) { state = s; invalidate(); }
            else if (getWidth() == 0) invalidate();
        }

        @Override protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, by = h * 0.86f, u = Math.min(w, h) * 0.125f;
            c.drawCircle(cx, by - u * 0.2f, Math.max(1.5f, u * 0.55f), dot);
            arc.setPathEffect(state == MiniLogic.WIFI_NOLINK ? dash : null);
            for (int k = 1; k <= 3; k++) {
                float r = u * (0.9f + k * 1.45f);
                oval.set(cx - r, by - r, cx + r, by + r);
                c.drawArc(oval, 225f, 90f, false, arc);
            }
            if (state == MiniLogic.WIFI_OFF) {
                c.drawLine(w * 0.14f, h * 0.12f, w * 0.86f, h * 0.88f, halo);
                c.drawLine(w * 0.14f, h * 0.12f, w * 0.86f, h * 0.88f, slash);
            }
        }
    }

    /** 三态蓝牙图标：已连上=实线、开着未连=虚线、关闭=带斜杠（与角落 Wi-Fi 图标一致，纯黑白不抗锯齿）。 */
    static final class BtIconView extends View {
        private final android.graphics.Paint p = new android.graphics.Paint();
        private final android.graphics.Paint bg = new android.graphics.Paint();
        private final android.graphics.Paint frame = new android.graphics.Paint();
        private final android.graphics.Paint slash = new android.graphics.Paint();
        private final android.graphics.Paint halo = new android.graphics.Paint();
        private final android.graphics.DashPathEffect dash = new android.graphics.DashPathEffect(new float[] { 4, 4 }, 0);
        private final android.graphics.Path path = new android.graphics.Path();
        private final boolean boxed;
        private int state = MiniLogic.BT_OFF;

        BtIconView(Context c, boolean boxed) {
            super(c);
            this.boxed = boxed;
            int sw = Math.max(2, Ui.dp(c, 2));
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setColor(Color.BLACK);
            p.setStrokeWidth(sw);
            p.setAntiAlias(false);
            bg.setColor(Color.WHITE);
            frame.setStyle(android.graphics.Paint.Style.STROKE);
            frame.setColor(Color.BLACK);
            frame.setStrokeWidth(Math.max(1, Ui.dp(c, 1)));
            frame.setAntiAlias(false);
            slash.setColor(Color.BLACK);
            slash.setStrokeWidth(sw);
            slash.setAntiAlias(false);
            halo.setColor(Color.WHITE);
            halo.setStrokeWidth(Math.max(4, Ui.dp(c, 4)));
            halo.setAntiAlias(false);
        }

        void setState(int s) {
            if (s != state) { state = s; invalidate(); }
            else if (getWidth() == 0) invalidate();
        }

        @Override protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), h = getHeight();
            if (boxed) {
                c.drawRect(0, 0, w, h, bg);
                float s = frame.getStrokeWidth() / 2f;
                c.drawRect(s, s, w - s, h - s, frame);
            }
            float cx = w * 0.50f, my = h * 0.50f;
            float padY = h * (boxed ? 0.18f : 0.12f);
            float top = padY, bot = h - padY;
            float rx = cx + Math.min(w, h) * (boxed ? 0.22f : 0.28f);
            float lx = cx - Math.min(w, h) * (boxed ? 0.20f : 0.25f);
            float uy = top + (my - top) * 0.50f;
            float ly = my + (bot - my) * 0.50f;
            p.setPathEffect(state == MiniLogic.BT_ON ? dash : null);
            path.reset();
            path.moveTo(lx, uy);
            path.lineTo(rx, ly);
            path.lineTo(cx, bot);
            path.lineTo(cx, top);
            path.lineTo(rx, uy);
            path.lineTo(lx, ly);
            c.drawPath(path, p);
            if (state == MiniLogic.BT_OFF) {
                c.drawLine(w * 0.16f, h * 0.14f, w * 0.84f, h * 0.86f, halo);
                c.drawLine(w * 0.16f, h * 0.14f, w * 0.84f, h * 0.86f, slash);
            }
        }
    }
}
