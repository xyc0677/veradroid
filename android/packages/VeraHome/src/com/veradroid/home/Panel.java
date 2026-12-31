// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.content.Context;
import android.graphics.PixelFormat;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.os.Handler;
import android.service.notification.StatusBarNotification;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/**
 * 下拉面板，照 Kindle 的“快捷操作”：从顶边下划（或点状态栏、点主页顶栏的快捷设置）出来一张盖住上半屏的面板。
 * 第一屏只有三样：一排圆形开关、亮度条、色温条。墨水屏特有的东西（刷新方式、整屏刷新、对比度、翻页动画、字号、
 * 当前应用的显示效果）收在“显示”一行后面；其余（传书、休眠、切换应用、清理后台、关机）收在“更多”后面；通知在右上角的铃铛里。
 * 这三页是在面板里原地换内容，面板的大小不变，所以每次只是面板这一块刷一次。
 *
 * 面板是一个悬浮窗口（和状态栏一样由本进程直接加到 WindowManager 上），不是 Activity：
 * 以前是 Activity，每次打开都要走一遍“暂停下面的应用 → 切任务 → 恢复面板 → 建窗口”，面板自己画得再快，
 * 从手势到出帧也要多出一百多毫秒；关掉时下面的应用还要被恢复一次（有的应用会因此重画甚至重新加载）。
 * 现在窗口一直挂着，打开只是把它设成可见、按宿主状态文件核对一遍（变了的控件才改），下面的应用不知道面板来过。
 * 打开面板本身不写任何设置，也不发会改状态的命令。
 */
final class Panel {
    private static Panel instance;

    /** 打开面板（已经开着就什么都不做）。任何线程以外的地方都从主线程调。 */
    /** 打开面板时前台的 activity（包名/类名，不算 PanelActivity）。前台换成别的 activity（按了 HOME、切了应用、开了新页面）就收起面板。 */
    static volatile String openedOver;
    static void onForeground(String act) {   // HostService 调（主线程）：前台的 activity 变了
        if (act == null || act.endsWith("/com.veradroid.home.PanelActivity")) return;
        if (openedOver != null && !act.equals(openedOver) && isOpen()) { android.util.Log.i("VeraHome", "panel: foreground " + act + " (opened over " + openedOver + ") - closing"); close(); }
    }

    /** #511：开机空闲期预构建面板对象树（不 addView，不占窗口/焦点），消除首次下拉冷建卡顿。 */
    static void prewarm(Context c) {
        if (c == null || LockScreen.showing() || isOpen()) return;
        if (Blocks.on(c)) { BlocksPanel.prewarm(c); return; }
        Context app = c.getApplicationContext();
        String sig = conf(app);
        if (instance == null) {
            instance = new Panel(new android.view.ContextThemeWrapper(app, android.R.style.Theme_Holo_Light_NoActionBar), sig);
        }
    }

    static void open(Context c) {
        if (LockScreen.showing()) return;
        // #511：优先用 HostService.fgAct 避免在面板呈现前同步阻塞一次 AMS getRunningTasks(1) IPC；
        // 窗口可见后立刻异步校准 openedOver，兼顾“打开后 2.5 秒不误收起”与首帧零阻塞。
        final Context app = c.getApplicationContext();
        String curFg = HostService.fgAct;
        if (curFg != null && !curFg.endsWith("/com.veradroid.home.PanelActivity")) {
            openedOver = curFg;
        } else {
            String top = HostService.topActivity(c);
            openedOver = top != null && !top.endsWith("/com.veradroid.home.PanelActivity") ? top : curFg;
        }
        if (Blocks.on(c)) {
            if (instance != null && instance.showing) instance.finish();
            BlocksPanel.open(c);
            BlocksPanel.syncOpenedOverAsync(app);
            return;
        }
        BlocksPanel.close();
        String sig = conf(app);
        // 设置或显示配置变化（快捷按钮 / 面板名称 / 蓝牙能力 / 密度 / 字号 / 屏幕尺寸）：常驻的那份是按旧配置搭的，丢掉重搭
        if (instance != null && !sig.equals(instance.builtConf)) { instance.destroy(); instance = null; }
        if (instance == null) instance = new Panel(new android.view.ContextThemeWrapper(app, android.R.style.Theme_Holo_Light_NoActionBar), sig);
        instance.open();
        instance.handler.post(new Runnable() {
            @Override public void run() {
                if (!isOpen()) return;
                String top = HostService.topActivity(app);
                if (top != null && !top.endsWith("/com.veradroid.home.PanelActivity")) openedOver = top;
            }
        });
    }

    private static String conf(Context app) {
        String quick = QUICK_DEFAULT, name = "";
        try {
            android.content.SharedPreferences sp = Store.prefs(app, "home");
            quick = sp.getString("quick", QUICK_DEFAULT);
            name = sp.getString("panelname", "");
        } catch (Throwable ignored) { }
        android.content.res.Configuration cfg = app.getResources().getConfiguration();
        android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
        return quick + "|" + name + "|" + BluetoothActivity.supported() + "|"
            + dm.densityDpi + "|" + cfg.fontScale + "|" + dm.widthPixels + "x" + dm.heightPixels;
    }

    static void close() { openedOver = null; if (instance != null) instance.finish(); BlocksPanel.close(); }
    static boolean isOpen() { return (instance != null && instance.showing) || BlocksPanel.isOpen(); }

    private final Context ctx;
    private final WindowManager wm;
    private Frame frame;
    private boolean attached, showing;

    /** 面板的最外层：收返回键；点到面板下面（窗口以外）就收起。 */
    private final class Frame extends LinearLayout {
        Frame() { super(ctx); }
        @Override public boolean dispatchKeyEvent(KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (e.getAction() == KeyEvent.ACTION_UP) { if (current != P_MAIN) show(P_MAIN); else finish(); }
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE
                || (e.getActionMasked() == MotionEvent.ACTION_DOWN && (e.getY() < 0 || e.getY() > getHeight()))) { finish(); return true; }
            Perf.touch(e);
            return super.dispatchTouchEvent(e);
        }
    }

    private final Handler handler = new Handler();
    private LinearLayout root, notes;
    private TextView clock, info, mem, title, contrastValue, xferLine, cleanLabel, offLabel;
    private View backBtn, bellBtn, clearNotesBtn;
    private LevelBar light, warm;
    private View lightRow, warmRow, sleepRow;
    private Check autoLight;
    private final LinearLayout[] pages = new LinearLayout[5];
    private final View[] pageContainers = new View[5];
    private final ScrollView[] pageScrolls = new ScrollView[5];
    private static final int P_MAIN = 0, P_DISPLAY = 1, P_MORE = 2, P_NOTES = 3, P_XFER = 4;
    private static final String[] PAGE_TITLE = { "", "显示", "更多", "通知", "手机管理" };
    private int current = P_MAIN;
    private final boolean[] built = new boolean[5];

    // 第一屏的圆形开关（设置里可以自己挑 3 到 12 个、排顺序，键 quick；超过一排的放第二排，#733）：id -> 开关
    private final java.util.Map<String, Round> quick = new java.util.LinkedHashMap<String, Round>();
    static final String[] QUICK_ID = { "wifi", "bt", "invert", "clear", "settings", "clean", "xfer", "shot", "kindle", "anim", "switch", "restart", "stop", "lightf", "home", "rotate", "tlock", "sleep", "lightoff" };
    static final String[] QUICK_NAME = { "Wi-Fi", "蓝牙", "反色", "清残影", "全部设置", "清后台", "手机管理", "截图", "回 Kindle", "翻页动画", "切换应用", "重启安卓", "关闭安卓", "浅色过滤", "回桌面", "旋转", "触摸锁", "息屏", "前光开关" };
    /** 浅色过滤（宿主 KFB_LIGHTF）：比阈值浅的颜色变纯白（epd.c build_lut）；深色加深（KFB_DARKEN）：其余部分再压深一档 */
    static final String[] LIGHTF_L = { "关", "弱", "中", "强" };
    static final String[] LIGHTF_V = { "0", "1", "2", "3" };
    static final String LIGHTF_DESC = "比一定亮度浅的颜色直接变成纯白：去掉浅灰、米色、浅绿的底色和半透明的灰色蒙层，抖动噪点和大面积变化少了，闪刷少、字更清楚。"
        + "弱：只去接近白的底色；中：一般的浅灰 / 护眼绿底；强：连中浅灰也去掉（浅灰的字和图会丢）。";
    static final String DARKEN_DESC = "没有被滤成白的部分再压深一档：浅灰的字变黑，更清楚；图片会偏暗。";
    static int lightfLast = 2;       // 快捷开关重新打开时用的档位（上次用过的，默认“中”）
    /** 默认这一排和 Kindle 的一样是五个：联网、蓝牙、深色、（同步换成）清残影、全部设置。没有蓝牙的机型不显示蓝牙。 */
    static final String QUICK_DEFAULT = "wifi,bt,invert,clear,settings,clean";
    /** #733：两种面板都最多 12 个。6 个以内一排；再多分成两排，两排个数一样或上面多一个，按钮不会挤得比 6 个一排更窄。 */
    static final int QUICK_MAX = 12, QUICK_ROW = 6;
    static int quickPerRow(int n) { return n <= QUICK_ROW ? n : (n + 1) / 2; }

    /** 把按钮按排数放进 box（竖着的）；第二排不满时补空位，上下两排对齐。 */
    static void quickRows(Context c, LinearLayout box, java.util.Collection<? extends View> items, int rowGap) {
        int per = quickPerRow(items.size()), i = 0;
        LinearLayout row = null;
        for (View v : items) {
            if (i % per == 0) {
                row = new LinearLayout(c);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) lp.topMargin = rowGap;
                box.addView(row, lp);
            }
            row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            i++;
        }
        for (; per > 0 && i % per != 0; i++) row.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1));
    }

    private String panelName = "", builtConf = "";
    private boolean btOk;            // 宿主说这台机器有 Kindle 的蓝牙栈（status 里 btsupported=1）
    private int btOn = 0;
    private Seg mode, flash, sleep, font;
    private Icons.Toggle animToggle, xferToggle;
    private int wifiOn = 1, invertOn = 0;
    private int contrastIdx = 1;
    private int lightfOn = 0;        // 宿主的 KFB_LIGHTF（全局）：0 = 关
    private int animOn = 0;          // 宿主的 KFB_ANIM_MODE：0 = 关，1–5 = 开（跟随手势 / 左右上下滑）
    private int animLast = 1;        // 上次打开时用的模式，重新打开时恢复它（不再一律改成 1）
    private String seenStatus = null;  // 上次画面板时 status + settings 的原文：没变就不再画一遍（墨水屏）
    private long lastLightSetAt = 0, lastWarmSetAt = 0, lastBtSetAt = 0, lastModeSetAt = 0, lastWifiSetAt = 0;
    private boolean offArmed;
    private final Runnable liveSync = new Runnable() { @Override public void run() { if (showing) readStatus(); } };
    private final Runnable guardRecheck = new Runnable() { @Override public void run() { if (showing) readStatus(); } };
    private final Runnable statusReq = new Runnable() { @Override public void run() { if (showing) HostLink.cmd("status"); } };
    private final Runnable statusReqLate = new Runnable() { @Override public void run() { if (showing) HostLink.cmd("status"); } };
    private final Runnable statusOpenReq = new Runnable() { @Override public void run() { if (showing) HostLink.cmd("status"); } };
    private final CtlWatch.Listener statusWatch = new CtlWatch.Listener() {
        @Override public void onCtl(String name) {
            if ("status".equals(name)) {
                handler.removeCallbacks(liveSync);
                handler.post(liveSync);
            }
        }
    };

    private static final String[] CONTRAST = { "1.0", "1.3", "1.6", "1.9", "2.2" };
    private static final String[] MODE_V = { "0", "1", "2" };
    private static final String[] FLASH_V = { "0", "1", "3", "6", "8", "10", "20", "50", "100" };   // 8 是宿主默认值，必须在表里
    private static final int[] SLEEP_S = { 300, 600, 1800, 3600 };
    private static final float[] FONT_S = { AppFont.VALUES[1], AppFont.VALUES[2], AppFont.VALUES[3], AppFont.VALUES[4] };

    private Panel(Context c, String sig) {
        ctx = c;
        builtConf = sig;
        wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        btOk = BluetoothActivity.supported();
        try { panelName = Store.prefs(c, "home").getString("panelname", ""); } catch (Throwable ignored) { }

        frame = new Frame();
        frame.setOrientation(LinearLayout.VERTICAL);
        root = frame;
        root.setBackgroundColor(Color.WHITE);

        if (panelName.length() > 0) {
            TextView pn = Ui.text(ctx, panelName, 16, true);
            pn.setSingleLine(true);
            pn.setEllipsize(android.text.TextUtils.TruncateAt.END);
            pn.setPadding(dp(18), dp(8), dp(18), 0);
            root.addView(pn);
        }

        // 顶上一行：时间、日期 / 电量（第一屏）或“‹ 标题”（其余几页）；右边通知和收起
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(10), dp(6), dp(8), 0);
        backBtn = Icons.bar(ctx, Icons.Kind.BACK, 26, new View.OnClickListener() {
            @Override public void onClick(View v) { show(P_MAIN); }
        });
        backBtn.setVisibility(View.GONE);
        top.addView(backBtn);
        title = Ui.text(ctx, "", 22, false);
        Fonts.title(title);   // 第十二轮：子页标题和时间用宋体常规，和桌面的页标题一致
        title.setVisibility(View.GONE);
        top.addView(title);
        clock = Ui.text(ctx, "", 28, false);
        Fonts.title(clock);
        clock.setPadding(dp(8), 0, 0, 0);
        top.addView(clock);
        info = Ui.text(ctx, "", 14, false);
        info.setPadding(dp(12), 0, 0, 0);
        info.setSingleLine(true);
        info.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bellBtn = Icons.bar(ctx, Icons.Kind.BELL, 26, new View.OnClickListener() {
            @Override public void onClick(View v) { show(P_NOTES); }
        });
        top.addView(bellBtn);
        top.addView(Icons.bar(ctx, Icons.Kind.CHEV_U, 28, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        }));
        root.addView(top);
        // #449：下拉面板里看得到还剩多少内存（MemAvailable，容器里的 /proc/meminfo 就是 Kindle 整机的）；打开面板、清完后台时更新
        mem = Ui.text(ctx, "", 14, false);
        mem.setPadding(dp(18), 0, dp(18), dp(2));
        mem.setSingleLine(true);
        root.addView(mem);

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), 0, dp(18), 0);
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        for (int i = 0; i < pages.length; i++) {
            LinearLayout p = new LinearLayout(ctx);
            p.setOrientation(LinearLayout.VERTICAL);
            if (i == P_NOTES) {
                p.setVisibility(View.GONE);
                content.addView(p, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                pageContainers[i] = p;
            } else {
                ScrollView sv = new ScrollView(ctx);
                sv.setFillViewport(true);
                sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
                sv.setVerticalScrollBarEnabled(false);
                sv.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
                sv.addView(p, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                content.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                pageScrolls[i] = sv;
                pageContainers[i] = sv;
            }
            pages[i] = p;
        }
        // 面板底边：一条粗黑线，和下面的应用明确分开
        root.addView(Ui.rule(ctx, dp(2), Color.BLACK));

        // 只搭第一屏；其余三页第一次点到时才搭
        build(P_MAIN);
    }

    /** 高度固定：竖屏半屏多一点，横屏或矮屏放宽到 80%（仍留出底部点击收起区），换页时不变大变小。 */
    private WindowManager.LayoutParams params() {
        android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        boolean compact = dm.heightPixels < dm.widthPixels || dm.heightPixels < dp(640);
        float ratio = compact ? 0.80f : 0.56f;
        if (!compact && quick.size() > QUICK_ROW) ratio = 0.67f;   // #733：快捷按钮两排时加高一排，“更多”那行不会被挤到下面看不见
        int panelH = Math.min((int) (dm.heightPixels * ratio), Math.max(dp(240), dm.heightPixels - dp(64)));
        panelH = Math.max(panelH, Math.min(contentHeight(dm.widthPixels), dm.heightPixels));   // #739：第一屏放不下就加高，最多铺满，不用再往上划才看到“更多”
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, panelH,
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,      // 比状态栏那条（TYPE_PHONE）高一层，盖在它上面，不用先把它撤掉
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.windowAnimations = 0;
        lp.setTitle("VeraPanel");
        return lp;
    }

    /** 第一屏全部露出来要多高（顶栏 + 内容 + 底边）；正显示着别的页时不量，返回 0。 */
    private int contentHeight(int width) {
        if (current != P_MAIN) return 0;
        try {
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            return root.getMeasuredHeight();
        } catch (Throwable t) { return 0; }
    }

    // 面板打开 / 收起时的一次性显示提示（epd.c HINT）：这段时间里变化超过屏幕 PANEL_HINT_PCT % 的帧用 REAGL，不用 DU
    static final int PANEL_HINT_MS = 1200, PANEL_HINT_PCT = 20;

    private void open() {
        if (showing) return;
        showing = true;
        TapZones.cover("panel", true);   // 点屏翻页区：面板两侧的按钮不能变成翻页键
        HostLink.epdHint(PANEL_HINT_MS, PANEL_HINT_PCT);
        // #200：面板打开时让开全局状态栏（面板顶上自己有时间和电量）；以前状态栏盖在面板的时钟那一行上
        StatusBarService.suppress(StatusBarService.PANEL_OWNER_TOKEN, true); StatusBarService.refresh(ctx);
        if (attached) Perf.measure(root, "panel (reused)");
        if (pageScrolls[current] != null) pageScrolls[current].scrollTo(0, 0);
        paintClock();
        paintMem();
        readStatus();
        if (!attached) {
            Perf.measure(root, "panel");
            try { wm.addView(frame, params()); attached = true; }
            catch (Throwable t) { android.util.Log.w("VeraHome", "panel: " + t); showing = false; TapZones.cover("panel", false); return; }
        } else {
            // 上次打开以后多了暖光条之类：趁还没显示换成新的高度
            WindowManager.LayoutParams lp = params(), cur = (WindowManager.LayoutParams) frame.getLayoutParams();
            if (cur != null && lp.height != cur.height) try { wm.updateViewLayout(frame, lp); } catch (Throwable ignored) { }
            frame.setVisibility(View.VISIBLE);
        }
        CtlWatch.add(statusWatch);
        // #511：延后 250ms 再请求宿主刷新 status，避免首帧软件渲染黄金窗口内宿主 status_write fork LIPC 抢 CPU
        handler.removeCallbacks(statusOpenReq);
        handler.postDelayed(statusOpenReq, 250L);
        handler.removeCallbacks(recheck);
        handler.postDelayed(recheck, 950L);
        // 宿主写状态文件要读十来个 lipc 属性，慢的机器上（KT6 模拟器）超过 700 ms：再看一次，不然亮度条要到下次打开才出来
        handler.postDelayed(recheck, 2600L);
    }

    /** 收起：窗口留着，只是不可见；趁这时换回第一屏，下次出来第一帧就是对的。 */
    private void finish() {
        if (!showing) return;
        showing = false;
        TapZones.cover("panel", false);
        CtlWatch.remove(statusWatch);
        handler.removeCallbacks(recheck);
        handler.removeCallbacks(liveSync);
        handler.removeCallbacks(guardRecheck);
        handler.removeCallbacks(statusReq);
        handler.removeCallbacks(statusReqLate);
        handler.removeCallbacks(statusOpenReq);
        HostLink.epdHint(PANEL_HINT_MS, PANEL_HINT_PCT);
        frame.setVisibility(View.GONE);
        if (current != P_MAIN) show(P_MAIN);
        else if (pageScrolls[P_MAIN] != null) pageScrolls[P_MAIN].scrollTo(0, 0);
        StatusBarService.suppress(StatusBarService.PANEL_OWNER_TOKEN, false); StatusBarService.refresh(ctx);
    }

    private void destroy() {
        CtlWatch.remove(statusWatch);
        handler.removeCallbacksAndMessages(null);
        showing = false;
        TapZones.cover("panel", false);
        if (attached) { try { wm.removeViewImmediate(frame); } catch (Throwable ignored) { } attached = false; }
    }

    private void startActivity(Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try { ctx.startActivity(i); } catch (Throwable t) { android.util.Log.w("VeraHome", "panel start: " + t); }
    }

    /** 面板里的一句提示（面板不是 Activity，弹不了我们的提示框）：写在顶上那行小字的位置。 */
    private void hint(String s) { set(info, s); seenStatus = null; }

    /** 宿主 700 ms 内写回新的状态；只有内容真的变了才再画（一般不变）。 */
    private final Runnable recheck = new Runnable() { @Override public void run() { if (showing) readStatus(); } };

    // ------------------------------------------------------------------ small widgets

    /** 圆形开关：一个圆圈里一个图标，下面一行小字；开 = 黑底白图标。没有按下状态（墨水屏上那是多出来的一帧）。 */
    private final class Round extends LinearLayout {
        private final Icons.IconView icon;
        private final View disc;
        private final TextView label;
        private boolean on;

        Round(Icons.Kind kind, String caption, View.OnClickListener l) {
            super(ctx);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout d = new LinearLayout(ctx);
            d.setGravity(Gravity.CENTER);
            icon = new Icons.IconView(ctx, kind);
            icon.setDuplicateParentStateEnabled(false);
            d.addView(icon, new LinearLayout.LayoutParams(dp(28), dp(28)));
            disc = d;
            addView(d, new LinearLayout.LayoutParams(dp(60), dp(60)));
            TextView t = Ui.text(ctx, caption, 13, false);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(0, dp(4), 0, 0);
            addView(t);
            label = t;
            paint();
            setClickable(true);
            setOnClickListener(l);
            Ui.fast(this, true);
        }

        private void paint() {
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(on ? Color.BLACK : Color.WHITE);
            g.setStroke(2, Color.BLACK);
            disc.setBackground(g);
            icon.setInverted(on);
        }

        void set(boolean v) { if (v != on) { on = v; paint(); } }
        void setLabel(String s) { s = L.t(s); if (s != null && !s.contentEquals(label.getText())) label.setText(s); }
    }

    /** 方框打勾的复选框，自己画（系统的 CheckBox 带灰色和动画）。 */
    private final class Check extends View {
        private boolean on;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Check() { super(ctx); }
        void set(boolean v) { if (v != on) { on = v; invalidate(); } }
        boolean get() { return on; }
        // 第十三轮：方形勾选框换成和设置页一样的胶囊开关（开 = 黑底白圆点在右，关 = 细框黑圆点在左）
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), st = 2, r = (h - st) / 2f;
            android.graphics.RectF tr = new android.graphics.RectF(st / 2, st / 2, w - st / 2, h - st / 2);
            p.setColor(Color.BLACK);
            p.setStyle(on ? Paint.Style.FILL_AND_STROKE : Paint.Style.STROKE);
            p.setStrokeWidth(st);
            c.drawRoundRect(tr, r, r, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(on ? Color.WHITE : Color.BLACK);
            float kr = r - Math.max(3, h / 7f);
            c.drawCircle(on ? w - h / 2f : h / 2f, h / 2f, kr, p);
        }
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(5), 0, dp(5));
        return r;
    }

    /** 一行“名称 …… 控件”。 */
    private LinearLayout labeled(String name, View control, int controlWeightPercent) {
        LinearLayout r = row();
        TextView t = Ui.text(ctx, name, 16, false);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 100 - controlWeightPercent));
        if (controlWeightPercent > 0) r.addView(control, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, controlWeightPercent));
        else r.addView(control);
        return r;
    }

    /** 一行可以点进去的入口：名称、右边一句说明和 ›。 */
    private View nav(String name, String hint, View.OnClickListener l) {
        LinearLayout r = row();
        r.setPadding(0, dp(12), 0, dp(12));
        r.addView(Ui.text(ctx, name, 18, false));
        TextView h = Ui.text(ctx, hint, 14, false);
        h.setGravity(Gravity.END);
        h.setSingleLine(true);
        h.setPadding(dp(12), 0, dp(4), 0);
        r.addView(h, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(new Icons.IconView(ctx, Icons.Kind.CHEV_R), new LinearLayout.LayoutParams(dp(20), dp(20)));
        r.setClickable(true);
        r.setOnClickListener(l);
        Ui.fast(r);
        return r;
    }

    private LevelBar slider(LinearLayout parent, Icons.Kind lo, Icons.Kind hi, final String cmd) {
        LinearLayout r = row();
        final LevelBar bar = new LevelBar(ctx);
        bar.setListener(new LevelBar.Listener() {
            @Override public void onCommit(int v) {
                long now = android.os.SystemClock.uptimeMillis();
                if ("light".equals(cmd)) lastLightSetAt = now; else if ("warmth".equals(cmd)) lastWarmSetAt = now;
                HostLink.cmd(cmd + " " + v);
                paintToggles();   // “前光开关”跟着亮度条变
            }
        });
        // 两端的小 / 大图标就是 − / +：点一下走一格（扩大点按区并阻止外层 ScrollView 误拦截）
        View loBtn = Icons.bar(ctx, lo, 26, new View.OnClickListener() {
            @Override public void onClick(View v) {
                bar.setValue(bar.getValue() - 1);
                long now = android.os.SystemClock.uptimeMillis();
                if ("light".equals(cmd)) lastLightSetAt = now; else if ("warmth".equals(cmd)) lastWarmSetAt = now;
                HostLink.cmd(cmd + " " + bar.getValue());
                paintToggles();
            }
        });
        loBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        loBtn.setMinimumWidth(dp(52));
        loBtn.setMinimumHeight(dp(48));
        Ui.fast(loBtn, true);
        r.addView(loBtn);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(34), 1);
        bp.leftMargin = dp(2); bp.rightMargin = dp(2);
        r.addView(bar, bp);
        View hiBtn = Icons.bar(ctx, hi, 30, new View.OnClickListener() {
            @Override public void onClick(View v) {
                bar.setValue(bar.getValue() + 1);
                long now = android.os.SystemClock.uptimeMillis();
                if ("light".equals(cmd)) lastLightSetAt = now; else if ("warmth".equals(cmd)) lastWarmSetAt = now;
                HostLink.cmd(cmd + " " + bar.getValue());
                paintToggles();
            }
        });
        hiBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        hiBtn.setMinimumWidth(dp(52));
        hiBtn.setMinimumHeight(dp(48));
        Ui.fast(hiBtn, true);
        r.addView(hiBtn);
        parent.addView(r);
        return bar;
    }

    private View bigButton(String label, View.OnClickListener l) {
        TextView t = Ui.text(ctx, label, 16, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(6), dp(11), dp(6), dp(11));
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.WHITE);
        g.setStroke(2, Color.BLACK);
        g.setCornerRadius(dp(6));
        t.setBackground(g);
        t.setClickable(true);
        t.setOnClickListener(l);
        Ui.fast(t);
        return t;
    }

    private View navItem(Icons.Kind k, String label, View.OnClickListener l) {
        LinearLayout c = new LinearLayout(ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER);
        c.setPadding(0, dp(10), 0, dp(8));
        c.setMinimumHeight(dp(60));
        c.addView(new Icons.IconView(ctx, k), new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView t = Ui.text(ctx, label, 14, false);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(0, dp(5), 0, 0);
        c.addView(t);
        c.setClickable(true);
        c.setOnClickListener(l);
        Ui.fast(c, true);
        return c;
    }

    private View navSep() {
        View v = new View(ctx);
        v.setBackgroundColor(Color.BLACK);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Blocks.hairline(ctx), ViewGroup.LayoutParams.MATCH_PARENT);
        p.topMargin = dp(20); p.bottomMargin = dp(20);
        v.setLayoutParams(p);
        return v;
    }

    private void addCell(LinearLayout r, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        if (r.getChildCount() > 0) lp.leftMargin = dp(8);
        r.addView(v, lp);
    }

    // ------------------------------------------------------------------ pages

    private void build(int i) {
        if (built[i]) return;
        built[i] = true;
        switch (i) {
        case P_MAIN: buildMain(pages[i]); break;
        case P_DISPLAY: buildDisplay(pages[i]); break;
        case P_MORE: buildMore(pages[i]); break;
        case P_XFER: buildXfer(pages[i]); break;
        default: buildNotes(pages[i]); break;
        }
    }

    /** 在面板里原地换一页：标题行和内容同一帧换。 */
    private void show(int idx) {
        Perf.measure(root, "panel page " + idx);
        boolean fresh = !built[idx];
        build(idx);
        current = idx;
        boolean main = idx == P_MAIN;
        backBtn.setVisibility(main ? View.GONE : View.VISIBLE);
        title.setVisibility(main ? View.GONE : View.VISIBLE);
        title.setText(L.t(PAGE_TITLE[idx]));
        clock.setVisibility(main ? View.VISIBLE : View.GONE);
        info.setVisibility(main ? View.VISIBLE : View.INVISIBLE);
        bellBtn.setVisibility(idx == P_NOTES ? View.INVISIBLE : View.VISIBLE);
        for (int i = 0; i < pages.length; i++) pageContainers[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
        if (pageScrolls[idx] != null) pageScrolls[idx].scrollTo(0, 0);
        if (fresh) { seenStatus = null; readStatus(); }   // 新搭的控件按当前状态填一次
        if (idx == P_DISPLAY) readLocal();
        if (idx == P_NOTES) loadNotes();
        if (idx == P_MORE && offArmed) { offArmed = false; offLabel.setText(L.t("关闭安卓")); }
    }

    private void buildMain(LinearLayout p) {
        // 第十二轮：三个方框按钮改成一条上下细线夹住的工具条（图标 + 字，中间短竖线隔开），和方块风格的面板一致
        LinearLayout go = new LinearLayout(ctx);
        go.setOrientation(LinearLayout.HORIZONTAL);
        go.setBackground(new Blocks.Open(Blocks.hairline(ctx), Blocks.hairline(ctx)));
        go.addView(navItem(Icons.Kind.HOME, "回到桌面", new View.OnClickListener() {
            @Override public void onClick(View v) { openHome(false); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        go.addView(navSep());
        go.addView(navItem(Icons.Kind.SWITCH, "切换应用", new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(ctx, SwitcherActivity.class)); finish(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        go.addView(navSep());
        go.addView(navItem(Icons.Kind.BOOK, "回到 Kindle", new View.OnClickListener() {
            @Override public void onClick(View v) { confirmExitKindle(ctx, new Runnable() { @Override public void run() { finish(); } }); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = dp(8);
        p.addView(go, glp);

        String conf = QUICK_DEFAULT;
        try {
            android.content.SharedPreferences sp = Store.prefs(ctx, "home");
            conf = sp.getString("quick", QUICK_DEFAULT);
            panelName = sp.getString("panelname", "");
        } catch (Throwable ignored) { }
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, dp(10), 0, dp(8));
        int n = 0;
        for (String raw : conf.split(",")) {
            final String id = raw.trim();
            int k = -1;
            for (int i = 0; i < QUICK_ID.length; i++) if (QUICK_ID[i].equals(id)) k = i;
            if (k < 0 || quick.containsKey(id) || n >= QUICK_MAX) continue;
            if ("bt".equals(id) && !btOk) continue;   // 这台机器没有蓝牙（或宿主太旧，不能在这里配对）
            if (LightOff.ID.equals(id) && !LightOff.supported()) continue;   // #577：没有前光的机型不放“前光开关”
            Round t = new Round(quickIcon(id), QUICK_NAME[k], new View.OnClickListener() {
                @Override public void onClick(View v) { quickAction(id); }
            });
            if ("wifi".equals(id)) t.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) { finish(); WifiActivity.open(ctx); return true; }
            });
            if ("bt".equals(id)) t.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    finish();
                    startActivity(new Intent(ctx, BluetoothActivity.class));
                    return true;
                }
            });
            // #206：长按“手机管理”打开手机管理页（地址、二维码、PIN），点一下还是开 / 关
            if ("xfer".equals(id)) t.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    finish();
                    startActivity(new Intent(ctx, TransferActivity.class));
                    return true;
                }
            });
            quick.put(id, t);
            n++;
        }
        quickRows(ctx, r, quick.values(), dp(8));
        if (n > 0) p.addView(r);
        light = slider(p, Icons.Kind.SUN_S, Icons.Kind.SUN_L, "light");
        lightRow = (View) light.getParent();
        // 自动亮度：有光线传感器的机型（宿主状态里 haslightauto=1）才显示，挂在亮度条那一行的最右边
        autoLight = new Check();
        final LinearLayout auto = new LinearLayout(ctx);
        auto.setOrientation(LinearLayout.HORIZONTAL);
        auto.setGravity(Gravity.CENTER_VERTICAL);
        auto.setPadding(dp(8), dp(6), 0, dp(6));
        TextView at = Ui.text(ctx, "自动", 15, false);
        at.setPadding(0, 0, dp(8), 0);
        auto.addView(at);
        auto.addView(autoLight, new LinearLayout.LayoutParams(dp(44), dp(24)));
        auto.setClickable(true);
        auto.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { autoLight.set(!autoLight.get()); HostLink.cmd("lightauto " + (autoLight.get() ? 1 : 0)); }
        });
        Ui.fast(auto);
        auto.setVisibility(View.GONE);
        ((LinearLayout) lightRow).addView(auto);
        autoLight.setTag(auto);
        warm = slider(p, Icons.Kind.WARM, Icons.Kind.WARM, "warmth");
        warmRow = (View) warm.getParent();

        // 剩下的高度留在最下面（以前留在亮度条和“显示”之间，KV 没有暖光时中间空出一大块）
        LinearLayout.LayoutParams navTop = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        navTop.topMargin = dp(12);
        p.addView(Ui.rule(ctx, 1, Color.BLACK), navTop);
        View xn = nav("手机管理", "手机扫码传书、装应用", new View.OnClickListener() {
            @Override public void onClick(View v) { show(P_XFER); }
        });
        xferLine = (TextView) ((LinearLayout) xn).getChildAt(1);
        p.addView(xn);
        p.addView(Ui.rule(ctx, 1, Color.BLACK));
        p.addView(nav("显示", "刷新方式、对比度、翻页动画、字号", new View.OnClickListener() {
            @Override public void onClick(View v) { show(P_DISPLAY); }
        }));
        p.addView(Ui.rule(ctx, 1, Color.BLACK));
        p.addView(nav("更多", "休眠、切换应用、关闭安卓", new View.OnClickListener() {
            @Override public void onClick(View v) { show(P_MORE); }
        }));
        p.addView(new View(ctx), new LinearLayout.LayoutParams(1, 0, 1));
    }

    private static Icons.Kind quickIcon(String id) {
        if ("wifi".equals(id)) return Icons.Kind.WIFI;
        if ("bt".equals(id)) return Icons.Kind.BLUETOOTH;
        if ("invert".equals(id)) return Icons.Kind.INVERT;
        if ("clear".equals(id)) return Icons.Kind.REFRESH;
        if ("xfer".equals(id)) return Icons.Kind.UPLOAD;
        if ("shot".equals(id)) return Icons.Kind.CAMERA;
        if ("kindle".equals(id)) return Icons.Kind.EXIT;
        if ("home".equals(id)) return Icons.Kind.HOME;
        if ("clean".equals(id)) return Icons.Kind.CLEAN;
        if ("anim".equals(id)) return Icons.Kind.SWITCH;
        if ("lightf".equals(id)) return Icons.Kind.EYE;
        if ("settings".equals(id)) return Icons.Kind.GEAR;
        if ("switch".equals(id)) return Icons.Kind.GRID;
        if ("restart".equals(id)) return Icons.Kind.RESTART;
        if ("rotate".equals(id)) return Icons.Kind.ROTATE;
        if ("tlock".equals(id)) return Icons.Kind.LOCK;
        if ("sleep".equals(id)) return Icons.Kind.SLEEP;
        if (LightOff.ID.equals(id)) return Icons.Kind.SUN_L;
        return Icons.Kind.POWER;
    }

    /**
     * 触摸锁（快捷开关“触摸锁”）：屏幕点了、划了都没反应，只能用翻页键 / 蓝牙翻页器翻页——躺着看书被子、手掌碰到屏幕不会乱翻。
     * 宿主 cmd.sh touchlock 建 $W/touchlock，veradroid-input 把整段触摸吞掉；按电源键休眠再唤醒、重启 Android 都会解开。
     */
    static void touchLock(Context c) {
        HostLink.cmd("touchlock 1");
        VeraToast.show(c, "触摸已锁：点屏幕不会有反应，翻页键照常。按电源键休眠、再按一下唤醒就解开");
    }

    private void quickAction(String id) {
        if ("wifi".equals(id)) {
            wifiOn = wifiOn == 1 ? 0 : 1;
            lastWifiSetAt = android.os.SystemClock.uptimeMillis();
            HostLink.cmd("wifi " + wifiOn);
            paintToggles();
            handler.removeCallbacks(statusReq);
            handler.removeCallbacks(statusReqLate);
            handler.postDelayed(statusReq, 3200L);
            handler.postDelayed(statusReqLate, 6000L);
        }
        else if ("bt".equals(id)) toggleBt();
        else if ("invert".equals(id)) { invertOn = invertOn == 1 ? 0 : 1; HostLink.cmd("invert"); paintToggles(); }
        else if (LightOff.ID.equals(id)) {
            // #577：关到 0 / 恢复到关之前的亮度；亮度条当场跟着变，1.5 秒内不让宿主的旧状态把它改回去
            boolean hw = hasWarm();
            int[] r = LightOff.toggle(ctx, light.getValue(), hw ? warm.getValue() : 0, hw, light.getMax());
            lastLightSetAt = lastWarmSetAt = android.os.SystemClock.uptimeMillis();
            light.setValue(r[0]);
            if (hw) warm.setValue(r[1]);
            paintToggles();
        }
        else if ("rotate".equals(id)) {
            int curDeg = HostLink.num(HostLink.kv(HostLink.KFB + "settings"), "KFB_ROTATE", 0);
            String cur = String.valueOf(curDeg);
            final String[] order = BlocksSettings.ROTATE_V;
            final int fIdx = BlocksSettings.quickRotateNext(ctx, cur);   // 竖屏 ↔ 上次用的横屏（#259）
            int newDeg = Integer.parseInt(order[fIdx]);
            if (newDeg % 180 != curDeg % 180) {
                showSystemConfirm(ctx, "切换横竖屏", "切换横竖屏需要重启安卓（约 1 分钟），确定切换吗？", "确定", new Runnable() {
                    @Override public void run() {
                        finish();
                        BlocksSettings.applyRotation(ctx, order[fIdx]);   // 横竖互换：先盖上“正在切换横竖屏”再重启
                    }
                });
            } else {
                BlocksSettings.applyRotation(ctx, order[fIdx]);
                Round rot = quick.get("rotate");
                if (rot != null) rot.setLabel("旋转 " + newDeg + "°");
                VeraToast.show(ctx, "旋转已切换为：" + BlocksSettings.ROTATE_L[fIdx]);
            }
        }
        else if ("clear".equals(id)) {
            // 先收起面板、等它从屏幕上下去（约 0.5 秒）再整屏刷新：以前面板还在时就刷，刷完收起面板又在那块留下残影
            finish();
            handler.postDelayed(new Runnable() { @Override public void run() { HostLink.cmd("clear"); } }, 500);
        }
        else if ("xfer".equals(id)) toggleXfer();
        else if ("shot".equals(id)) screenshot();
        else if ("kindle".equals(id)) confirmExitKindle(ctx, new Runnable() { @Override public void run() { finish(); } });
        else if ("home".equals(id)) openHome(false);
        else if ("anim".equals(id)) toggleAnim();
        else if ("lightf".equals(id)) { lightfOn = lightfOn > 0 ? 0 : lightfLast; HostLink.settings("KFB_LIGHTF=" + lightfOn + "\n"); paintToggles(); }
        else if ("settings".equals(id)) { finish(); SettingsActivity.open(ctx); }   // 盖在当前应用上面，返回回到它
        else if ("switch".equals(id)) { startActivity(new Intent(ctx, SwitcherActivity.class)); finish(); }
        else if ("restart".equals(id)) { finish(); RestartCover.restart(ctx); }
        else if ("stop".equals(id)) HostLink.cmd("stop");
        else if ("clean".equals(id)) { final String prev = Cleaner.foregroundApp(ctx); finish(); cleanNow(ctx, prev); }
        else if ("tlock".equals(id)) { finish(); touchLock(ctx); }
        else if ("sleep".equals(id)) { finish(); sleepNow(handler); }
    }

    /**
     * #488 面板“回到 Kindle”防误触：遵循与主页相同的“回到 Kindle 前确认”开关（默认开），
     * 避免下拉面板点“回到桌面”附近时一碰即退出安卓。
     */
    static void confirmExitKindle(final Context ctx, final Runnable onConfirmed) {
        boolean ask = true;
        try { ask = Store.prefs(ctx, "home").getBoolean(HomeActivity.EXIT_CONFIRM_KEY, true); } catch (Throwable ignored) { }
        if (!ask) {
            HostLink.cmd("exit");
            if (onConfirmed != null) onConfirmed.run();
            return;
        }
        showSystemConfirm(ctx, "回到 Kindle？", "将退出 VeraDroid 回到 Kindle 原生界面。", "回到 Kindle", new Runnable() {
            @Override public void run() {
                HostLink.cmd("exit");
                if (onConfirmed != null) onConfirmed.run();
            }
        });
    }

    /**
     * #476 面板“重启 Kindle”二次确认：经宿主受信任命令 reboot_kindle 先安全执行 stop.sh 停容器卸系统盘，再重启 Kindle。
     */
    static void confirmRebootKindle(final Context ctx, final Runnable onConfirmed) {
        showSystemConfirm(ctx, "重启 Kindle？", "将先安全停止安卓并卸载系统盘，然后重启整台 Kindle 设备。确定重启吗？", "重启 Kindle", new Runnable() {
            @Override public void run() {
                HostLink.cmd("reboot_kindle");
                if (onConfirmed != null) onConfirmed.run();
            }
        });
    }

    /** 系统自带的对话框主题在这套精简过的系统里画不出白底和边框，按钮文字还会被转成全大写（实测找 bug 支线 12-22）：
     *  显示以后自己补上白底黑框、黑字，按钮不转大写。失败不影响对话框本身。 */
    private static void styleSystemConfirm(android.app.AlertDialog d, Context c) {
        try {
            android.view.Window w = d.getWindow();
            if (w != null) {
                android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
                bg.setColor(android.graphics.Color.WHITE);
                bg.setStroke(Blocks.stroke(c), android.graphics.Color.BLACK);   // 和方块风格同一套框线、圆角（dp(2) 在 PW6 上是 4 像素，比别的框粗一倍）
                bg.setCornerRadius(Blocks.radius(c));
                // 窗口是方的：圆角外面的透明像素在这套系统里显示成黑色（四个角各一个小黑角）。底下垫一层方的白底。
                w.setBackgroundDrawable(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[] {
                    new android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE), bg }));
            }
            // Holo 对话框标题是亮蓝字、下面一条亮蓝分隔线，墨水屏上是一条灰带：改成黑字、细黑线
            android.content.res.Resources rs = c.getResources();
            android.view.View tt = d.findViewById(rs.getIdentifier("alertTitle", "id", "android"));
            if (tt instanceof android.widget.TextView) ((android.widget.TextView) tt).setTextColor(android.graphics.Color.BLACK);
            android.view.View dv = d.findViewById(rs.getIdentifier("titleDivider", "id", "android"));
            if (dv != null) {
                dv.setBackgroundColor(android.graphics.Color.BLACK);
                android.view.ViewGroup.LayoutParams lp = dv.getLayoutParams();
                if (lp != null) { lp.height = Blocks.hairline(c); dv.setLayoutParams(lp); }
            }
            for (int which : new int[] { android.content.DialogInterface.BUTTON_POSITIVE, android.content.DialogInterface.BUTTON_NEGATIVE }) {
                android.widget.Button b = d.getButton(which);
                if (b == null) continue;
                b.setAllCaps(false);
                b.setTextColor(android.graphics.Color.BLACK);
                b.setTextSize(16);
            }
            android.view.View m = d.findViewById(android.R.id.message);
            if (m instanceof android.widget.TextView) ((android.widget.TextView) m).setTextColor(android.graphics.Color.BLACK);
        } catch (Throwable t) { android.util.Log.w("VeraHome", "panel confirm style: " + t); }
    }

    static void showSystemConfirm(Context ctx, String title, String msg, String okLabel, final Runnable onOk) {
        final Context c = ctx instanceof android.view.ContextThemeWrapper
            ? ctx : new android.view.ContextThemeWrapper(ctx.getApplicationContext(), android.R.style.Theme_Holo_Light_NoActionBar);
        int[] types = new int[] {
            WindowManager.LayoutParams.TYPE_SYSTEM_ERROR,
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        };
        for (int i = 0; i < types.length; i++) {
            try {
                android.app.AlertDialog d = new android.app.AlertDialog.Builder(c, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                    .setTitle(L.t(title))
                    .setMessage(L.t(msg))
                    .setNegativeButton(L.t("取消"), null)
                    .setPositiveButton(L.t(okLabel), new android.content.DialogInterface.OnClickListener() {
                        @Override public void onClick(android.content.DialogInterface dialog, int which) {
                            if (onOk != null) onOk.run();
                        }
                    }).create();
                d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(android.content.DialogInterface dialog) {
                        TapZones.cover("dialog", false);
                    }
                });
                android.view.Window w = d.getWindow();
                if (w != null) {
                    w.setType(types[i]);
                    w.setWindowAnimations(0);
                    w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                    // Material 对话框带 30px 阴影高度，窗口表面四周各多出 60px 画阴影（surfaceInsets）；这套系统画不出半透明阴影，
                    // 那一圈成了贯通全宽的一条黑带，补的黑框也淹在里面看不见（12-22 模拟器：面板“回到 Kindle？”）。显示前去掉阴影。
                    try { w.setElevation(0f); w.getDecorView().setElevation(0f); } catch (Throwable ignored) { }
                }
                TapZones.cover("dialog", true);
                d.show();
                styleSystemConfirm(d, c);
                return;
            } catch (Throwable t) {
                TapZones.cover("dialog", false);
                android.util.Log.w("VeraHome", "panel confirm dialog (type=" + types[i] + "): " + t);
            }
        }
    }

    /**
     * #410 快捷按钮“息屏”：马上让 Kindle 进休眠 / 屏保，和按一下电源键一样（宿主 cmd.sh sleepnow：powerd powerButton，
     * 不行再 powerd_test -p；之后照常走 sleep.sh 的 goingToScreenSaver 画屏保、冻结）。和“更多”页里的“息屏”是同一条路。
     * 先收起面板再等 150 毫秒发命令：面板还没从屏幕上下去就休眠，屏保前最后一帧会带着面板。
     */
    static void sleepNow(Handler h) {
        h.postDelayed(new Runnable() { @Override public void run() { HostLink.cmd("sleepnow"); } }, 150);
    }

    /** 面板的“清后台”：除了前台那个，后台的用户应用都停掉（判断见 BgRule），在屏幕下方提示清了几个、多出多少内存、现在可用多少。 */
    static void cleanNow(final Context c, String front) {
        Cleaner.run(c, front, new Cleaner.Done() { @Override public void done(int stopped, int left, long freedMb) {
            String m = Cleaner.memLine();   // 两句分开翻（L.t 按整句查表）
            VeraToast.show(c, L.t(BgRule.cleanMsg(stopped, left, freedMb)) + (m.length() > 0 ? "\n" + L.t(m) : ""));
        } });
    }

    private void openHome(boolean settings) {
        finish();
        Intent i = HomeActivity.homeIntent(ctx);
        if (settings) i.putExtra("settings", true);
        startActivity(i);
    }

    /** 蓝牙归 Kindle 管（Android 里没有蓝牙服务）。点一下只是开关（和 Wi-Fi 方块一样，用户反馈 PW6 1.01：点了进设置页不符合直觉），
     *  命令经宿主开关 Kindle 的蓝牙（bt.sh 的 enable / disable，打开最多约 15 秒）；配对、按键映射在长按打开的“蓝牙翻页器”页里。 */
    private void toggleBt() {
        btOn = btOn == 1 ? 0 : 1;
        lastBtSetAt = android.os.SystemClock.uptimeMillis();
        HostLink.cmd(btOn == 1 ? "bt enable" : "bt disable");
        paintToggles();
        VeraToast.show(ctx, btOn == 1 ? "正在打开蓝牙…（长按进入配对）" : "正在关闭蓝牙…");
    }

    private void toggleAnim() {
        animOn = animOn > 0 ? 0 : animLast;
        HostLink.settings("KFB_ANIM_MODE=" + animOn + "\n");
        paintToggles();
    }

    private void toggleXfer() {
        // 开着时主屏“手机管理”那一行直接写地址和 PIN（#739）；以前在开关下面弹一张 10 秒后收起的小卡片
        Transfer t = Transfer.get(ctx);
        if (t.running()) t.stop();
        else if (!t.start()) VeraToast.show(ctx, "手机管理没打开：" + t.lastError());
        HostLink.cmd("status");
        paintToggles();
        handler.postDelayed(new Runnable() { @Override public void run() { paintToggles(); } }, 900);
    }

    /** “手机管理”页（#739）：开关、地址、PIN、二维码，和“显示”“更多”一样是面板里的一页。 */
    private void buildXfer(LinearLayout p) {
        LinearLayout xr = row();
        xferState = Ui.text(ctx, "", 16, false);
        xr.addView(xferState, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        xferToggle = new Icons.Toggle(ctx, Transfer.get(ctx).running(), new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { toggleXfer(); }
        });
        xr.addView(xferToggle);
        p.addView(xr);
        xferUrl = Ui.text(ctx, "", 20, false);
        p.addView(xferUrl);
        xferPin = Ui.text(ctx, "", 28, true);
        xferPin.setPadding(0, dp(2), 0, dp(6));
        p.addView(xferPin);
        xferQr = new android.widget.ImageView(ctx);
        xferQr.setBackgroundColor(Color.WHITE);
        LinearLayout.LayoutParams q = new LinearLayout.LayoutParams(dp(QR_DP), dp(QR_DP));
        q.gravity = Gravity.CENTER_HORIZONTAL;
        p.addView(xferQr, q);
        xferHint = Ui.text(ctx, "手机扫码免输 PIN，直接打开管理网页", 14, false);
        xferHint.setGravity(Gravity.CENTER_HORIZONTAL);
        xferHint.setPadding(0, dp(4), 0, dp(8));
        p.addView(xferHint);
        p.addView(Ui.rule(ctx, 1, Color.BLACK));
        p.addView(nav("完整页面", "已收到几本、复制地址", new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); XferPop.openPage(ctx); }
        }));
    }

    private static final int QR_DP = 168;
    private TextView xferState, xferUrl, xferPin, xferHint;
    private android.widget.ImageView xferQr;
    private String xferQrUrl = "";

    private void paintXfer(boolean on, String url, String pin) {
        if (xferLine != null) set(xferLine, !on ? L.t("手机扫码传书、装应用") : (url.length() == 0 ? L.t("（先连上 Wi-Fi）") : url) + "  PIN " + pin);
        if (xferState == null) return;
        xferToggle.set(on);
        set(xferState, L.t(on ? "传输已打开" : "传输已关闭"));
        set(xferUrl, !on ? L.t("打开后，手机和 Kindle 连同一个 Wi-Fi 就能传书、装应用") : url.length() == 0 ? L.t("正在获取 Wi-Fi 地址…（先连上 Wi-Fi）") : url);
        set(xferPin, on ? "PIN  " + pin : "");
        String u = on && url.length() > 0 ? url + "/?pin=" + pin : "";
        if (u.equals(xferQrUrl) && u.length() > 0) return;
        android.graphics.Bitmap bm = u.length() == 0 ? null : QrGen.make(u, dp(QR_DP));
        xferQrUrl = bm == null ? "" : u;
        if (bm != null) xferQr.setImageBitmap(bm);
        int vis = bm == null ? View.INVISIBLE : View.VISIBLE;   // 占着位置：开、关时下面那行不跳
        xferQr.setVisibility(vis); xferHint.setVisibility(vis);
    }

    private void screenshot() {
        // 先收起面板再截，不然截到的是面板自己
        finish();
        handler.postDelayed(new Runnable() { @Override public void run() { WebAdmin.saveScreenshot(ctx, true); } }, 800);
    }

    /** “显示”：真·文石 BOOX 电子墨水中心，4 档一键模式与设置页完全同步，全部即时生效。 */
    private static final String[] BOOX_SMOOTH_V = { "3", "2", "1", "4" };
    private void buildDisplay(LinearLayout p) {
        mode = new Seg(ctx, new String[] { "高清阅读", "日常均衡", "快速滑屏", "极速 A2" }, 15, new Seg.Listener() {
            @Override public void onPick(int i) {
                lastModeSetAt = android.os.SystemClock.uptimeMillis();
                // 第三方应用在前台：改这个应用自己的刷新档位（和块状面板一样）。以前这里只改全局，应用自己存过档位时
                // 在这个应用里选了“极速”也不生效（反馈 #164：KPW6 微信读书存了“高清”，面板选极速后每一帧都卡）
                String fg = HostService.profPkg;
                if (fg != null && !"home".equals(fg) && AppProf.host()) {
                    java.util.Map<String, String> m = AppProf.parse(AppProf.lookup(AppProf.table(), fg)[1]);
                    m.put("KFB_SMOOTH", BOOX_SMOOTH_V[i]);
                    m.remove("KFB_MODE"); m.remove("KFB_SCROLLDU"); m.remove("KFB_CLEAN"); m.remove("KFB_PACE"); m.remove("KFB_SCROLLWFM");
                    StringBuilder sb = new StringBuilder();
                    for (java.util.Map.Entry<String, String> e : m.entrySet()) {
                        if (sb.length() > 0) sb.append(';');
                        sb.append(e.getKey()).append('=').append(e.getValue());
                    }
                    AppProf.save(fg, sb.toString());
                    CommunityProf.share(ctx, fg, sb.toString());
                    AppProf.fg(fg);
                    return;
                }
                HostLink.settings("KFB_SMOOTH=" + BOOX_SMOOTH_V[i] + "\n");
            }
        });
        p.addView(labeled("刷新模式", mode, 76));
        flash = new Seg(ctx, new String[] { "不全刷", "每页", "3 页", "6 页", "8 页", "10 页", "20 页", "50 页", "100 页" }, 15, new Seg.Listener() {
            @Override public void onPick(int i) { HostLink.settings("KFB_FLASH=" + FLASH_V[i] + "\n"); }
        });
        p.addView(labeled("整屏刷新", flash, 76));
        font = new Seg(ctx, new String[] { "小", "标准", "大", "特大" }, 15, new Seg.Listener() {
            @Override public void onPick(int i) { AppFont.setUser(ctx, FONT_S[i]); }
        });
        p.addView(labeled("应用字号", font, 76));
        LinearLayout cr = new LinearLayout(ctx);
        cr.setOrientation(LinearLayout.HORIZONTAL);
        cr.setGravity(Gravity.CENTER_VERTICAL);
        cr.addView(Icons.bar(ctx, Icons.Kind.MINUS, 24, new View.OnClickListener() {
            @Override public void onClick(View v) { setContrast(contrastIdx - 1); }
        }));
        contrastValue = Ui.text(ctx, CONTRAST[contrastIdx], 18, true);
        contrastValue.setGravity(Gravity.CENTER);
        cr.addView(contrastValue, new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        cr.addView(Icons.bar(ctx, Icons.Kind.PLUS, 24, new View.OnClickListener() {
            @Override public void onClick(View v) { setContrast(contrastIdx + 1); }
        }));
        LinearLayout two = row();
        two.addView(Ui.text(ctx, "对比度", 16, false));
        two.addView(cr);
        two.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1));
        two.addView(Ui.text(ctx, HostLink.animExperimental(ctx) ? "翻页动画(实验)" : "翻页动画", 16, false));
        animToggle = new Icons.Toggle(ctx, animOn > 0, new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { animOn = on ? animLast : 0; HostLink.settings("KFB_ANIM_MODE=" + animOn + "\n"); paintToggles(); }
        });
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.leftMargin = dp(10);
        two.addView(animToggle, tp);
        p.addView(two);
        p.addView(new View(ctx), new LinearLayout.LayoutParams(1, 0, 1));
        p.addView(Ui.rule(ctx, 1, Color.BLACK));
        // 每个应用单独一套显示效果：针对打开面板前正在用的那个应用
        p.addView(nav("当前应用的优化", "刷新、全刷、对比度、字号，只对这一个应用生效", new View.OnClickListener() {
            @Override public void onClick(View v) {
                String pkg = Cleaner.foregroundApp(ctx);
                String label = pkg;
                // 本地书库的阅读器在前台：它是我们自己的包，foregroundApp 不算它；宿主那边它单独算一个应用（#398）
                if (pkg == null && AppProf.READER.equals(HostService.profPkg)) { pkg = AppProf.READER; label = L.t("本地书库阅读器"); }
                else if (pkg == null) { hint("现在前台是桌面：长按桌面上的应用图标，选“应用优化”"); return; }
                else try { label = String.valueOf(ctx.getPackageManager().getApplicationLabel(ctx.getPackageManager().getApplicationInfo(pkg, 0))); } catch (Throwable ignored) { }
                Intent i = new Intent(ctx, AppDisplayActivity.class);
                i.putExtra("pkg", pkg);
                i.putExtra("label", label);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                startActivity(i);
                finish();
            }
        }));
    }

    private void buildMore(LinearLayout p) {
        sleep = new Seg(ctx, new String[] { "5 分", "10 分", "30 分", "1 小时" }, 15, new Seg.Listener() {
            @Override public void onPick(int i) { HostLink.cmd("sleeptime " + SLEEP_S[i]); }
        });
        sleepRow = labeled("自动休眠", sleep, 76);
        p.addView(sleepRow);

        LinearLayout go = row();
        addCell(go, bigButton("桌面", new View.OnClickListener() { @Override public void onClick(View v) { openHome(false); } }));
        addCell(go, bigButton("切换应用", new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(ctx, SwitcherActivity.class)); finish(); }
        }));
        addCell(go, bigButton("截图", new View.OnClickListener() { @Override public void onClick(View v) { screenshot(); } }));
        p.addView(go);
        LinearLayout go2 = row();
        cleanLabel = (TextView) bigButton("清理后台", new View.OnClickListener() {
            @Override public void onClick(View v) {
                cleanLabel.setText(L.t("清理中…"));
                String prev = Cleaner.foregroundApp(ctx);   // 打开面板前正在用的应用，清理时保留
                Cleaner.run(ctx, prev, new Cleaner.Done() {
                    @Override public void done(int stopped, int left, long freedMb) {
                        cleanLabel.setText(L.t(stopped == 0 ? (left == 0 ? "没有后台应用" : left + " 个正在使用") : "已清理 " + stopped + " 个"));
                        paintMem();
                    }
                });
            }
        });
        addCell(go2, cleanLabel);
        addCell(go2, bigButton("息屏", new View.OnClickListener() {
            @Override public void onClick(View v) {
                finish();
                sleepNow(handler);
            }
        }));
        addCell(go2, bigButton("回 Kindle", new View.OnClickListener() {
            @Override public void onClick(View v) { confirmExitKindle(ctx, new Runnable() { @Override public void run() { finish(); } }); }
        }));
        offLabel = (TextView) bigButton("关闭安卓", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!offArmed) { offArmed = true; offLabel.setText(L.t("再点一次关闭安卓")); return; }
                HostLink.cmd("stop");
            }
        });
        addCell(go2, offLabel);
        p.addView(go2);
        LinearLayout goPower = row();
        addCell(goPower, bigButton("重启 Kindle", new View.OnClickListener() {
            @Override public void onClick(View v) { confirmRebootKindle(ctx, new Runnable() { @Override public void run() { finish(); } }); }
        }));
        p.addView(goPower);
        // 优化机器状态（和方块面板同一套：清后台 → 提速 → 省电）；结果写在按钮上
        final TextView opt = (TextView) bigButton("优化机器状态（清后台 · 提速 · 省电）", null);
        opt.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            opt.setText(L.t("正在优化…"));
            Optimizer.run(ctx, Cleaner.foregroundApp(ctx), new Optimizer.Done() { @Override public void done(Optimizer.Result r) {
                StringBuilder sb = new StringBuilder(r.summary());
                for (Optimizer.Suggestion s : r.tips) sb.append("\n建议：").append(s.text);
                opt.setText(L.t(sb.toString()));
            } });
        } });
        LinearLayout go3 = row();
        addCell(go3, opt);
        p.addView(go3);
    }

    private void buildNotes(LinearLayout p) {
        notes = new LinearLayout(ctx);
        notes.setOrientation(LinearLayout.VERTICAL);
        PageScrollView sv = new PageScrollView(ctx);
        sv.addView(notes);
        p.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        clearNotesBtn = bigButton("全部清除", new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (StatusBarNotification n : NotifService.active()) {
                    NotifService s = NotifService.instance;
                    if (s != null && n.isClearable()) s.cancelNotification(n.getKey());
                }
                handler.postDelayed(new Runnable() { @Override public void run() { if (showing) loadNotes(); } }, 150);
            }
        });
        p.addView(clearNotesBtn);
    }

    // ------------------------------------------------------------------ state

    private void setContrast(int idx) {
        int next = Math.max(0, Math.min(CONTRAST.length - 1, idx));
        if (next == contrastIdx) return;
        contrastIdx = next;
        contrastValue.setText(L.t(CONTRAST[contrastIdx]));
        HostLink.settings("KFB_CONTRAST=" + CONTRAST[contrastIdx] + "\n");
    }

    private static void set(TextView v, String t) { t = L.t(t); if (v != null && !t.equals(String.valueOf(v.getText()))) v.setText(t); }
    private static void vis(View v, boolean on) { if (v != null && (v.getVisibility() == View.VISIBLE) != on) v.setVisibility(on ? View.VISIBLE : View.GONE); }

    private void paintClock() { set(clock, Ui.clock(ctx)); }

    /** 可用内存那一行；读不出 /proc/meminfo 就整行不显示。 */
    private void paintMem() { String m = Cleaner.memLine(); vis(mem, m.length() > 0); set(mem, m); }

    /** 应用字号是 Android 这边的设置，进“显示”页时才读（读用户全局字号，不把单应用临时 FONT_SCALE 错当全局值）。 */
    private void readLocal() {
        if (font == null) return;
        float fs = AppFont.user(ctx);
        int best = 0;
        for (int i = 0; i < FONT_S.length; i++) if (Math.abs(FONT_S[i] - fs) < Math.abs(FONT_S[best] - fs)) best = i;
        font.select(best);
    }

    /** 按宿主的状态文件和设置文件核对控件。只读不写；内容没变且不在防回跳窗口内就直接返回。 */
    private void readStatus() {
        Map<String, String> st = HostLink.status(ctx);
        Map<String, String> cfg = HostLink.kv(HostLink.KFB + "settings");
        long nowMs = android.os.SystemClock.uptimeMillis();
        boolean guarded = (nowMs - lastLightSetAt <= 1500L) || (nowMs - lastWarmSetAt <= 1500L)
            || (nowMs - lastBtSetAt <= 5000L) || (nowMs - lastModeSetAt <= 3000L)
            || (nowMs - lastWifiSetAt <= 3000L);
        Transfer xfer = Transfer.get(ctx);
        String key = new java.util.TreeMap<String, String>(st).toString() + new java.util.TreeMap<String, String>(cfg).toString()
            + "|" + xfer.running() + ":" + xfer.port() + ":" + xfer.pin();
        if (!guarded && key.equals(seenStatus)) return;
        seenStatus = guarded ? null : key;
        StringBuilder sb = new StringBuilder(L.dateFormat("M月d日 EEE").format(new Date()));
        if (st.get("battery") != null) {
            sb.append("  电量 ").append(st.get("battery")).append("%");
            if ("1".equals(st.get("charging"))) sb.append("（充电中）");
        }
        set(info, sb.toString());
        int max = HostLink.num(st, "lightmax", 24);
        // Older hosts do not send these flags; treat missing as "present".
        vis(lightRow, HostLink.num(st, "haslight", 1) == 1);
        vis(warmRow, HostLink.num(st, "haswarmth", 1) == 1);
        vis((View) autoLight.getTag(), HostLink.num(st, "haslightauto", 0) == 1);
        autoLight.set(HostLink.num(st, "lightauto", 0) == 1);
        if (light.getMax() != max) light.setMax(max);
        if (nowMs - lastLightSetAt > 1500L && light.getValue() != HostLink.num(st, "light", 0)) light.setValue(HostLink.num(st, "light", 0));
        if (warm.getMax() != max) warm.setMax(max);
        if (nowMs - lastWarmSetAt > 1500L && warm.getValue() != HostLink.num(st, "warmth", 0)) warm.setValue(HostLink.num(st, "warmth", 0));
        if (nowMs - lastWifiSetAt > 3000L) wifiOn = HostLink.num(st, "wifi", 1);
        invertOn = HostLink.num(st, "invert", 0);
        if (nowMs - lastBtSetAt > 5000L) btOn = HostLink.num(st, "bton", 0);
        try { animOn = Integer.parseInt(cfg.get("KFB_ANIM_MODE")); } catch (Throwable ignored) { animOn = 0; }
        if (animOn > 0) animLast = animOn;
        lightfOn = Math.max(0, Math.min(3, HostLink.num(cfg, "KFB_LIGHTF", 0)));
        if (lightfOn > 0) lightfLast = lightfOn;
        paintToggles();
        if (mode != null && nowMs - lastModeSetAt > 3000L) {
            String curSm = cfg.get("KFB_SMOOTH");
            int mIdx = -1;
            if (curSm == null || curSm.length() == 0) mIdx = 1;
            else if (!"0".equals(curSm)) {
                for (int i = 0; i < BOOX_SMOOTH_V.length; i++) if (BOOX_SMOOTH_V[i].equals(curSm)) { mIdx = i; break; }
            }
            mode.select(mIdx);
        }
        if (flash != null) pick(flash, FLASH_V, cfg.get("KFB_FLASH"), 0);
        String c = cfg.get("KFB_CONTRAST");
        contrastIdx = nearest(CONTRAST, c, 1);
        set(contrastValue, CONTRAST[contrastIdx]);
        if (sleep != null) {
            vis(sleepRow, HostLink.num(st, "hassleeptime", 1) == 1);
            int sl = HostLink.num(st, "sleep", 600), bi = 1;
            for (int i = 0; i < SLEEP_S.length; i++) if (Math.abs(SLEEP_S[i] - sl) < Math.abs(SLEEP_S[bi] - sl)) bi = i;
            sleep.select(bi);
        }
        if (guarded && showing) {
            long guardWait = 0L;
            if (nowMs - lastLightSetAt <= 1500L) guardWait = Math.max(guardWait, 1500L - (nowMs - lastLightSetAt));
            if (nowMs - lastWarmSetAt <= 1500L) guardWait = Math.max(guardWait, 1500L - (nowMs - lastWarmSetAt));
            if (nowMs - lastBtSetAt <= 5000L) guardWait = Math.max(guardWait, 5000L - (nowMs - lastBtSetAt));
            if (nowMs - lastModeSetAt <= 3000L) guardWait = Math.max(guardWait, 3000L - (nowMs - lastModeSetAt));
            if (nowMs - lastWifiSetAt <= 3000L) guardWait = Math.max(guardWait, 3000L - (nowMs - lastWifiSetAt));
            handler.removeCallbacks(guardRecheck);
            handler.postDelayed(guardRecheck, Math.max(200L, guardWait + 80L));
        }
    }

    private void pick(Seg s, String[] values, String cur, int def) {
        s.select(nearest(values, cur, def));
    }

    /** 表里没有的值（设置页的整屏刷新还有 10 / 20 页，网页的对比度还有 1.5 / 2.0 / 2.5）选最接近的一项，不再退回第一项“不全刷”。 */
    private static int nearest(String[] values, String cur, int def) {
        int idx = def;
        for (int i = 0; i < values.length; i++) if (values[i].equals(cur)) return i;
        try {
            double v = Double.parseDouble(cur), best = Double.MAX_VALUE;
            for (int i = 0; i < values.length; i++) {
                double d = Math.abs(Double.parseDouble(values[i]) - v);
                if (d < best) { best = d; idx = i; }
            }
        } catch (Throwable ignored) { }
        return idx;
    }

    private void on(String id, boolean v) { Round r = quick.get(id); if (r != null) r.set(v); }

    private boolean hasWarm() { return warmRow != null && warmRow.getVisibility() == View.VISIBLE; }

    private void paintToggles() {
        Transfer t = Transfer.get(ctx);
        Round lo = quick.get(LightOff.ID);
        if (lo != null && light != null) {   // 亮着 = 实心；名字写“前光 开 / 关”，一眼看得出现在的状态
            boolean lit = LightOff.on(light.getValue(), warm == null ? 0 : warm.getValue(), hasWarm());
            lo.set(lit);
            lo.setLabel(lit ? "前光 开" : "前光 关");
        }
        on("wifi", wifiOn == 1);
        on("bt", btOn == 1);
        on("invert", invertOn == 1);
        on("anim", animOn > 0);
        on("lightf", lightfOn > 0);
        on("xfer", t.running());
        Round rot = quick.get("rotate");
        if (rot != null) {
            int curDeg = HostLink.num(HostLink.kv(HostLink.KFB + "settings"), "KFB_ROTATE", 0);
            rot.setLabel("旋转 " + curDeg + "°");
        }
        if (animToggle != null) animToggle.set(animOn > 0);
        java.util.Map<String, String> st = t.running() ? HostLink.kv(HostLink.CTL + "status") : null;
        paintXfer(t.running(), st == null ? "" : XferPop.address(st.get("lanip"), st.get("ip"), t.port()), t.running() ? t.pin() : "");
    }

    private void loadNotes() {
        if (notes == null) return;
        notes.removeAllViews();
        StatusBarNotification[] list = NotifService.active();
        int shown = 0, clearable = 0;
        for (final StatusBarNotification sbn : list) {
            Notification n = sbn.getNotification();
            if (n == null || n.extras == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
            CharSequence nt = n.extras.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence body = n.extras.getCharSequence(Notification.EXTRA_TEXT);
            if (nt == null && body == null) continue;
            LinearLayout r = new LinearLayout(ctx);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(0, dp(6), 0, dp(6));
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(Ui.text(ctx, nt == null ? "" : nt.toString(), 17, true));
            if (body != null) {
                TextView bt = Ui.text(ctx, body.toString(), 14, false);
                bt.setMaxLines(2);
                bt.setEllipsize(android.text.TextUtils.TruncateAt.END);
                col.addView(bt);
            }
            final PendingIntent pi = n.contentIntent;
            col.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try { if (pi != null) pi.send(); } catch (Exception ignored) { }
                    NotifService s = NotifService.instance;
                    if (s != null && sbn.isClearable()) s.cancelNotification(sbn.getKey());
                    finish();
                }
            });
            r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (sbn.isClearable()) {
                clearable++;
                r.addView(Icons.bar(ctx, Icons.Kind.CLOSE, 22, new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        NotifService s = NotifService.instance;
                        if (s != null) s.cancelNotification(sbn.getKey());
                        handler.postDelayed(new Runnable() { @Override public void run() { if (showing) loadNotes(); } }, 150);
                    }
                }));
            }
            notes.addView(r);
            notes.addView(Ui.rule(ctx, 1, Color.BLACK));
            shown++;
        }
        if (clearNotesBtn != null) clearNotesBtn.setVisibility(clearable > 0 ? View.VISIBLE : View.GONE);
        if (shown == 0) {
            TextView none = Ui.text(ctx, NotifService.instance == null ? "通知功能还没有就绪" : "没有通知", 16, false);
            none.setPadding(0, dp(14), 0, dp(10));
            notes.addView(none);
        }
    }

    private int dp(int v) { return Ui.dp(ctx, v); }
}
