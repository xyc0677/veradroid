// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.view.inputmethod.InputMethodManager;

import java.io.File;
import java.text.Collator;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * VeraDroid home: a paged grid of the installed apps and a settings page with tabs. White background, black text, no
 * animation - everything is drawn on an e-ink panel, so pages change in one step and then get a flashing refresh.
 * Everything that has to reach the Kindle side goes through {@link HostLink}.
 */
public class HomeActivity extends Activity {
    // “恢复默认设置”交给宿主恢复默认的设置项（显示、手势、返回方式）
    static final String[] RESET_KEYS = { "KFB_SETTLE", "KFB_MODE", "KFB_FLASH", "KFB_CONTRAST", "KFB_DITHER", "KFB_INVERT", "KFB_LIGHTF", "KFB_DARKEN", "KFB_GESTURES",
        "RETURN_MODE", "KFB_ANIM_MODE", "KFB_ANIM_STEPS", "KFB_ANIM_DIR", "KFB_ANIM_MIN", "KFB_SWIPE", "KFB_SMOOTH", "KFB_PACE", "KFB_HOLD", "KFB_CLEAN", "KFB_REAGL_MIN",
        "KFB_SCROLLDU", "KFB_SCROLLWFM", "KFB_IMG", "KFB_NEWWIN", "KFB_HZ", "KFB_COLOR", "KFB_STYLUS_INK", "KFB_SAVER_TRANS",
        "KFB_ROTATE", "KFB_AUTO_ROTATE", "PAGE_KEYS_SWAP", "PAGE_KEYS_MAP", "SYSTEM_FONT", "WEBVIEW", "KLIB_BIND", "STORAGE_AUTO",
        "IDLE_FREEZE", "SAVER_EXIT_H", "BG_FREEZE", "LOWMEM", "KINDLE_UI",
        "DNS_MODE", "AD_BLOCK", "WIFI_PS", "APP_COMPILE", "TIME_12_24", "TZ_OVERRIDE", "GESTURE_HINT", "G_EDGE_SENS", "USB_ASK", "LIVE_COVER",
        "G_TL", "G_TR", "G_BL", "G_BR", "G_EDGE_BACK", "G_EDGE_PANEL", "G_TWO_TAP", "G_TWO_LONG", "G_TWO_TAP_ACT", "G_TWO_LONG_ACT", "G_DIAG_SHOT",
        "G_TWO_BACK", "G_TWO_SLIDE", "G_BACK_EXCLUDE", "G_SCROLL_APPS", "G_PEN", "G_PEN_BTN",
        "G_EDGE_THIRDS", "G_EB_L", "G_EB_M", "G_EB_R", "G_EB_HOLD", "G_EB_HOLD_MS" };

    private final Handler handler = new Handler();
    private final List<ResolveInfo> apps = new ArrayList<ResolveInfo>();
    private final Map<String, Long> installed = new HashMap<String, Long>();
    private final Map<String, Long> pkgUpdated = new HashMap<String, Long>();
    private final Map<String, String> appLabels = new HashMap<String, String>();
    private final Map<String, Drawable> iconCache = new HashMap<String, Drawable>();
    private PackageManager pm;
    private SharedPreferences prefs;
    private boolean resumed, inSettings;
    /** 桌面这一刻是不是在屏幕上（onStart 到 onStop 之间）。按主页键时系统先 onPause 再 onNewIntent，这时 resumed 已经是 false，要看它。 */
    private boolean started;
    private int tab = -1, gridPage;
    private String note = "";

    private LinearLayout page;
    private LinearLayout gridHolder, pager;
    private TextView pageLabel;
    private int perPage = 6;
    private long appsLoadedAt;

    // choices that live in this app
    private static final String[] SORTS = { "最近使用", "最久未用", "名称拼音", "包名字母", "最近安装" };
    private static final String[] SIZES = { "小", "中", "大" };
    private static final float[] SIZE_SCALE = { 0.85f, 1.0f, 1.2f };
    private static final String[] DIM_L = { "20%", "30%", "50%", "70%", "原图" };
    private static final String[] WALLMODE_L = { "铺满", "完整显示", "原大小" };
    private static final String[] ICONSTYLE_L = { "原样", "黑白描框" };

    // choices the host applies (labels / values)
    private static final String[] CONTRAST_L = { "1.0 柔和", "1.3 标准", "1.6 较黑", "1.9 很黑", "2.2 最黑" };
    private static final String[] CONTRAST_V = { "1.0", "1.3", "1.6", "1.9", "2.2" };
    private static final String[] DITHER_L = { "关", "开" };   // 宿主 / 显示桥只有开关（settings.sh：1/2/3 都是开，同一种算法）
    private static final String[] DITHER_V = { "0", "3" };
    private static final String[] MODE_L = { "均衡（少残影、不闪屏）", "高灰度（适合图文、略慢）", "最快（纯黑白、残影较多）" };   // 宿主 KFB_MODE=2 叫“最快”；“极速”是刷新档 4（A2）
    private static final String[] MODE_V = { "0", "1", "2" };
    private static final String[] FLASH_L = { "关闭（不自动全刷）", "每页（残影最少）", "每 3 页", "每 6 页", "每 8 页", "每 10 页", "每 20 页", "每 50 页", "每 100 页" };
    // 宿主默认 KFB_FLASH=8（boot/lib/settings.sh）；选项里没有 8 时设置页会错误地显示成“不按页数全刷”
    private static final String[] FLASH_V = { "0", "1", "3", "6", "8", "10", "20", "50", "100" };
    private static final String[] SETTLE_L = { "关", "快（40 毫秒）", "标准（120 毫秒）", "强（250 毫秒）" };
    private static final String[] SETTLE_V = { "0", "40", "120", "250" };
    private static final String[] ANIM_L = { "自动前后页", "一律往后", "跟随手势", "左滑", "右滑", "上滑", "下滑", "关闭（硬刷新）" };
    private static final String[] ANIM_V = { "6", "7", "1", "2", "3", "4", "5", "0" };
    private static final String[] ANIM_STEP_L = { "快（6 步）", "标准（12 步）", "慢（24 步）" };
    private static final String[] ANIM_STEP_V = { "6", "12", "24" };
    private static final String[] ONOFF_L = { "关", "开" };
    private static final String[] ONOFF_V = { "0", "1" };
    private static final String[] RETURN_L = { "后台挂起（切回仅需数秒）", "完全退出（释放全部内存）" };
    private static final String[] DNS_L = { "自动（Wi-Fi 给的）", "阿里 223.5.5.5", "腾讯 119.29.29.29", "Google 8.8.8.8" };
    private static final String[] DNS_V = { "auto", "aliyun", "tencent", "google" };
    private static final String[] RETURN_V = { "freeze", "off" };
    private static final String[] ACT_L = { "不做操作", "返回", "回到桌面", "回到主界面", "打开面板", "切换应用", "清除残影", "反色", "锁屏休眠", "当前应用的显示设置", "阅读小票", "清理后台", "截图", "开关前光" };
    private static final String[] ACT_V = { "none", "back", "home", "kindle", "panel", "switch", "clear", "invert", "sleep", "appopt", "stats", "clean", "screenshot", "frontlight" };
    private static final String[] HOLD_MS_L = { "0.3 秒", "0.5 秒", "0.8 秒", "1.2 秒" };
    private static final String[] HOLD_MS_V = { "300", "500", "800", "1200" };
    // 哪些应用在前台时不做“底边上划返回”（这些应用自己用上划，例如微信读书的阅读工具栏）
    private static final String[] EXCL_L = { "不排除", "微信读书", "微信读书、番茄、晋江" };
    private static final String[] EXCL_V = { "none", "com.tencent.weread.eink,com.tencent.weread", "com.tencent.weread.eink,com.tencent.weread,com.dragon.read,com.jjwxc.reader" };

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            Stats.sampleBattery(HomeActivity.this);
            refreshStatus();
            if (blocks != null && !inSettings) blocks.tickClock(); else syncClassicDeco();
            handler.postDelayed(this, 60000 - System.currentTimeMillis() % 60000 + 200);
        }
    };

    /**
     * 系统的分钟广播 / 改时间 / 改时区：马上跑一次 tick。tick 自己按 uptime 排下一次，Kindle 真睡下去时 uptime 不走，
     * 醒来后要再等最多一分钟；TIME_TICK 按开机时间（含休眠）到期，醒来就到（宿主 alarmfix 之后 AlarmManager 才按时发它）。
     */
    private final BroadcastReceiver timeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { if (resumed) { handler.removeCallbacks(tick); tick.run(); } }
    };
    private boolean timeReceiverOn;

    /** 这是盖在应用上面的单独设置页（SettingsActivity），不是桌面。 */
    boolean standalone;

    /**
     * 显示密度（宿主 appprof.sh：多看在前台时临时换成 320 × 屏宽 / 1080）：桌面自己不跟着重建。以前每换一次密度桌面整个重建一次——
     * 它就在多看下面，重建中的窗口先交出一帧黑底、再一帧大一号的桌面，显示桥照画（PW6 实测：回桌面时 大号桌面 → 半张 → 整屏黑 → 正确的桌面）。
     * 现在 manifest 里声明自己处理 density：换过去又换回来什么都不做；回到桌面后密度真的和建界面时不一样（用户改了系统密度之类）才重建。
     */
    private int builtDpi;
    private float builtFontScale;

    /**
     * 桌面固定按设备本来的密度（ro.sf.lcd_density）排版，不跟着宿主临时换给多看的密度走（0.98 用户反馈：从多看划回来，桌面图标先大一号）。
     * 以前桌面在 onResume 时看到密度不一样，1.5 秒后自己重建一次——宿主换回默认往往更晚（诊断：1.7–6.5 秒，有一次 30 秒没换回），
     * 于是先按 376 重建出一个大一号的桌面，宿主换回来后再重建一次。现在 Activity 的资源一直是默认密度：密度换来换去都不重建、不变样。
     * 用户真的改了设备密度（memory.sh 的 ro.sf.lcd_density）要重启安卓，那时 DENSITY_DEVICE 跟着变。
     */
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        int dev = android.util.DisplayMetrics.DENSITY_DEVICE;
        if (dev > 0) {
            android.content.res.Configuration o = new android.content.res.Configuration();
            // 桌面不跟系统字号走（FB-323：面板里把全局字号调到“大 / 特大”看书，回到桌面字撑出屏幕右边，
            // “本周阅读时长”的数字、书摘、继续阅读都被截掉）。桌面自己有“界面大小”三档，大小由它管。
            o.fontScale = 1.0f;
            o.densityDpi = dev;
            try { applyOverrideConfiguration(o); } catch (Throwable t) { android.util.Log.w("VeraHome", "pin density: " + t); }
        }
    }
    private final Runnable gridRecheck = new Runnable() { @Override public void run() {
        if (!resumed) return;
        if (gridHolder != null && blocks == null) {
            int h = gridHolder.getHeight() - gridHolder.getPaddingTop() - gridHolder.getPaddingBottom();
            if (h > 0 && Math.max(1, h / cellHeight()) * cols() != perPage) renderGrid();
        }
        if (blocks != null) blocks.recheckApps();
    } };
    private final Runnable densityCheck = new Runnable() { @Override public void run() {
        if (resumed && getResources().getConfiguration().densityDpi != builtDpi) recreate();
    } };
    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        handler.removeCallbacks(densityCheck);
        if (resumed && c.densityDpi != builtDpi) handler.postDelayed(densityCheck, 1500);
        if (c.fontScale != builtFontScale) {
            builtFontScale = c.fontScale;
            java.util.Arrays.fill(settingsViews, null);
            java.util.Arrays.fill(settingsSigs, null);
            if (blocks != null) reloadBlocks(blocks.current());
            else if (inSettings) showSettings();
            else if (resumed) { reload(); changed(); }
        }
    }

    /**
     * 回桌面用的 Intent：MAIN + HOME、只限本包、不写组件名。写了组件名（new Intent(c, HomeActivity.class)）的话，
     * ActivityManager 不把它当成桌面，在应用的栈里另开一个任务、再建一个 HomeActivity（onCreate + 整页重搭，
     * 回桌面要多花一倍时间，内存里也多一份主页），之后返回键还会退回到这个副本。这样走的是已经在的那一个（onNewIntent）。
     */
    static Intent homeIntent(Context c) {
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_HOME);
        i.setPackage(c.getPackageName());
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        return i;
    }

    private static volatile boolean crashHandlerInstalled;
    private static void installCrashHandler(final Context appCtx) {
        if (crashHandlerInstalled) return;
        crashHandlerInstalled = true;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread th, Throwable e) {
                DiagConsent.onCrash(appCtx);   // 先问再传（DiagConsent）：没选过就只记下，下次起来时问
                if (prev != null) prev.uncaughtException(th, e);
            }
        });
    }

    @Override protected void onCreate(Bundle b) {
        LaunchGuard.begin(this);   // 连着两次没能正常打开：这次进安全模式（不用 2.0.89 新加的装饰画法）
        super.onCreate(b);
        LaunchGuard.watch(this);
        if (LaunchGuard.safe) getWindow().getDecorView().postDelayed(new Runnable() { @Override public void run() {
            if (!isFinishing()) VeraToast.show(HomeActivity.this, LaunchGuard.classicOnly
                ? "桌面前几次没能正常打开，这次先用经典风格和简单画法；正常用一会儿后下次会自动恢复。"
                : "桌面前几次没能正常打开，这次先关掉首页刊头和书封装饰；正常用一会儿后下次会自动恢复。");
        } }, 1500);
        HostLink.init(this);
        builtDpi = getResources().getConfiguration().densityDpi;
        builtFontScale = getResources().getConfiguration().fontScale;
        Stats.pruneAsync(this);   // 偏好文件里过期的每日统计和已删书的进度键（一天最多一次，后台）
        standalone = getClass() != HomeActivity.class;
        // If VeraHome itself dies, queue a system diagnostic upload before the
        // process goes away. The host watchdog catches native crashes separately.
        installCrashHandler(getApplicationContext());
        pm = getPackageManager();
        prefs = Store.prefs(this, "home");
        Store.purgeLegacyCloud();
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        if (!standalone) {
        startService(new Intent(this, HostService.class));
        boolean sbOn = prefs.getBoolean("statusbar", false);
        StatusBarService.syncPolicy(this, sbOn);
        if (sbOn) StatusBarService.start(this);
        else StatusBarService.stop(this);
        MiniStatusService.sync(this, true);
        NavBarService.apply(this);
        // #562 的老用户：更新之前就已经把手势关了、又没有底部按键和导航球（在全屏应用里回不到桌面）。
        // 设置页里的保底只在“关手势”那一下触发，救不到他们：桌面启动时也查一次，是这种状态就把导航球打开。
        try {
            if (prefs.getInt("navmode", 0) == 0 && !NavBallService.on(this) && gesturesOff()) {
                prefs.edit().putBoolean(NavBallService.KEY_ON, true).commit();
                android.util.Log.i("VeraHome", "gestures are off and there is no other way back home: nav ball turned on");
            }
        } catch (Throwable ignored) { }
        NavBallService.apply(this);
        }
        // the app list changes by itself: the user storage unlocks a moment after we start, and apps get installed / removed
        // from the transfer web page
        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_USER_UNLOCKED);
        pf.addAction(Intent.ACTION_BOOT_COMPLETED);
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pf.addDataScheme("package");
        registerReceiver(pkgReceiver, pf);
        IntentFilter uf = new IntentFilter();
        uf.addAction(Intent.ACTION_USER_UNLOCKED);
        uf.addAction(Intent.ACTION_BOOT_COMPLETED);
        registerReceiver(pkgReceiver, uf);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        setContentView(page);
        // 书库的索引和扫目录不在开机这一刻做：主页上已经没有书了，第一次打开书库（或主页闲下来预先搭书库）时才读
        Perf.coldStart(page);
        themeVer = Theme.version();
        // 开机这一刻不压住第一帧：开机画面盖着屏幕，而 WindowManager 要等主页画出来才算开机完成（压住会拖慢开机）
        if (standalone || getIntent().getBooleanExtra("settings", false)) openSettingsEntry();
        else if (getIntent().getBooleanExtra("library", false) && libOn()) showMain(TAB_LIB);
        else showHome();
        if (!standalone) {
            if (!Store.isPersistent()) {
                storeWasFallback = true;
                handler.postDelayed(storeStyleSync, 1500);
                handler.postDelayed(storeStyleSync, 3500);
                handler.postDelayed(storeStyleSync, 6000);
            }
            handler.postDelayed(new Runnable() { @Override public void run() { if (!isFinishing()) DiagConsent.askIfPending(HomeActivity.this); } }, 3000);
        }
    }

    private boolean storeWasFallback;
    private final Runnable storeStyleSync = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed() || !storeWasFallback) return;
            if (!Store.isPersistent()) return;
            storeWasFallback = false;
            prefs = Store.prefs(HomeActivity.this, "home");
            Blocks.refreshBlockStyle(HomeActivity.this);
            String want = styleName(Blocks.on(HomeActivity.this));
            if (shownStyle != null && !shownStyle.equals(want)) {
                applyStyle(want);
            } else if (Blocks.on(HomeActivity.this) && shownBlockStyle != null && !shownBlockStyle.equals(Blocks.blockStyle(HomeActivity.this))) {
                shownBlockStyle = Blocks.blockStyle(HomeActivity.this);
                reloadBlocks(blocks != null ? blocks.current() : -1);
            }
        }
    };

    /**
     * 主页的网格重搭以后（改了列数 / 大小）：按真实高度排好那一页之前不让窗口画（最多等 ms 毫秒），
     * 不先画一版再改一版（墨水屏上是两次刷新）。到时间还没好也放行（再安排一次重画，免得没人触发）。
     */
    private long holdUntil;
    private void holdFirstFrame(long ms) {
        holdUntil = android.os.SystemClock.uptimeMillis() + ms;
        handler.postDelayed(new Runnable() { @Override public void run() { page.invalidate(); } }, ms + 50);
        Perf.whenAttached(page, new Runnable() { @Override public void run() {
            page.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    boolean ready = inSettings || (appsLoadedAt > 0 && !gridDirty);
                    if (!ready && android.os.SystemClock.uptimeMillis() < holdUntil) return false;
                    page.getViewTreeObserver().removeOnPreDrawListener(this);
                    return true;
                }
            });
        } });
    }

    /** 书库的数据：第一次要用时才读索引、开始监听、后台扫目录。 */
    private boolean libReady;
    /** 设置 → 外观 → “书库”（默认开）。关掉后不显示书库标签和搜索框，也不读索引、不扫目录。 */
    boolean libOn() { return prefs.getBoolean("library", true); }

    void ensureLib() {
        if (libReady || !libOn()) return;
        libReady = true;
        Lib.load(this);
        Lib.addListener(libListener);
        Lib.scan(this, 0);
    }

    private static boolean bootResumeDone;
    private final BroadcastReceiver pkgReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            // 启动后直接回到上次在读的应用：每次 Android 启动只做一次（两个过滤器里都有开机广播，桌面重建也不再做）
            if (Intent.ACTION_BOOT_COMPLETED.equals(i.getAction()) && !standalone && !bootResumeDone) { bootResumeDone = true; BootResume.onBootCompleted(HomeActivity.this); }
            if (storeWasFallback) handler.post(storeStyleSync);
            SwitcherActivity.LABELS.clear();
            SwitcherActivity.ICONS.clear();
            handler.removeCallbacks(reloadSoon);
            handler.postDelayed(reloadSoon, 800);
        }
    };
    private final Runnable reloadSoon = new Runnable() { @Override public void run() { reload(); } };

    private boolean isLowRam() {
        return MemClass.lowRam(this);   // R56：以前按 isLowRamDevice，1 GB 机型切后台也清封面缓存
    }

    /**
     * 退后台或系统内存告警时释放静态封面、图标缓存与离屏设置树。
     * 只清空 Map/静态引用交由 GC 回收，绝不 recycle 可能仍被 View 引用的 Bitmap。
     */
    private void releaseBackgroundCaches(boolean dropSettingsTrees) {
        dropWarm();
        iconCache.clear();
        Lib.trimMemory();
        Theme.trimMemory();
        BlocksCards.trimMemory();
        SwitcherActivity.ICONS.clear();
        if (dropSettingsTrees && page != null) {
            for (int i = 0; i < settingsViews.length; i++) {
                View sv = settingsViews[i];
                if (sv != null && sv.getParent() == page && sv.getVisibility() != View.VISIBLE) {
                    page.removeView(sv);
                    settingsViews[i] = null;
                    settingsSigs[i] = null;
                }
            }
        }
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN
                || level == TRIM_MEMORY_RUNNING_LOW
                || level == TRIM_MEMORY_RUNNING_CRITICAL) {
            releaseBackgroundCaches(!resumed && !inSettings && !standalone);
        }
    }

    @Override protected void onStop() {
        super.onStop();
        started = false;
        StatusBarService.suppress(this, false);
        StatusBarService.refresh(this);
        handler.removeCallbacks(prebuild);
        handler.removeCallbacks(xferTick);
        dropWarm();
        if (standalone) {
            if (isLowRam()) releaseBackgroundCaches(false);
            return;   // 设置页开了个子页面（Wi-Fi、统计……）：回来时还在原来那一页
        }
        BlocksCards.stopListening(this);
        // coming back (back gesture out of an app) should show the app grid, not whatever page we were on last
        if (inSettings) { tab = -1; showHome(); }
        else if (libPage != null && libPage.searching()) libPage.endSearch();
        handler.removeCallbacks(prebuild);
        releaseBackgroundCaches(isLowRam());
    }

    @Override protected void onDestroy() {
        StatusBarService.suppress(this, false);
        handler.removeCallbacksAndMessages(null);
        try { unregisterReceiver(pkgReceiver); } catch (Exception ignored) { }
        Lib.removeListener(libListener);
        stopUploadWatch();
        super.onDestroy();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (standalone || i.getBooleanExtra("settings", false)) openSettingsEntry();
        else if (i.getBooleanExtra("library", false) && libOn()) showMain(TAB_LIB);
        else if (i.getIntExtra("cat", -1) >= 0 && i.getIntExtra("cat", -1) < CATS.length && blocks != null && Blocks.on(this)) { blocks.show(BlocksHome.ME); blocks.openCat(i.getIntExtra("cat", -1)); changed(); }   // 第二十三轮：直接打开某一类设置（截图检查用，以后面板也可以跳）
        else if (inSettings) showHome();
        // 走查 12-23：在“文件 / 应用 / 我的”页按主页回不到“首页”。原因：桌面在前台时按主页键，系统先调 onPause 再送这个 Intent，
        // resumed 已经是 false，下面两行从来不成立。改看 started（桌面还在屏幕上）；从别的应用回来时桌面是 stopped，照旧留在原来那一页
        else if ((resumed || started) && blocks != null && Blocks.on(this)) { if (blocks.current() != BlocksHome.HOME) { blocks.show(BlocksHome.HOME); changed(); } }
        else if ((resumed || started) && mainTab != TAB_HOME) showMain(TAB_HOME);   // 已经在桌面上再按一次主页：回“主页”标签
    }

    @Override protected void onResume() {
        super.onResume();
        if (!standalone) { handler.removeCallbacks(todayCard); handler.postDelayed(todayCard, 3000); }   // 屏保“今日卡片”（BlocksHome.renderToday）
        // 方块风格的“继续阅读”：刚离开的第三方应用最后的画面，趁主页还没画先从显示缓冲里取一张缩略图
        if (Blocks.on(this) && leftForApp && !standalone) { leftForApp = false; try { BlocksCards.captureLastApp(this); } catch (Throwable t) { android.util.Log.w("VeraHome", "lastapp: " + t); } }
        resumed = true;
        if (kidsSeen != Kids.version) { kidsSeen = Kids.version; if (kidsSeen != 0) reload(); }   // 儿童模式开关 / 允许的应用变了：应用列表重排
        // 桌面到了前台：马上告诉宿主（换回默认密度、桌面的显示参数），不等任务栈通知——那个通知有时晚好几秒，偶尔整个漏掉
        if (!standalone) {
            Stats.flushForeground(this);
            Stats.maybeAutoSync(this);
            if (AppProf.host()) HostService.foregroundHome();
            MyFeedback.checkFixed(this);   // 反馈闭环：提交过的反馈修好了就提醒一次（最多 6 小时查一次）
            StoreUpdates.maybe(this);      // 商店里已装的应用有新版本：提醒一次（最多一天查一次）
            SettingsSync.maybeAuto(this);   // 已绑定账号：每天把设置备份一次（换机 / 重装后能恢复）
            // 生词本（R2）：宿主刚拷来新的 Kindle 查词记录时合进来（没变不读），首页“生词复习”卡片 / 我的页跟着变
            if (new java.io.File(Vocab.KINDLE_DB).isFile()) new Thread(new Runnable() { @Override public void run() {
                Ui.lowPriority();
                if (Vocab.importKindle(HomeActivity.this) > 0) runOnUiThread(new Runnable() { @Override public void run() { if (!isFinishing() && blocks != null && !inSettings) blocks.dataChanged(); } });
            } }, "vocab-kindle").start();
        }
        // 离开时密度被换过（多看），回来时宿主马上会换回默认（fg home）：等一会儿还不一样才重建（densityCheck）
        handler.removeCallbacks(densityCheck);
        if (getResources().getConfiguration().densityDpi != builtDpi) handler.postDelayed(densityCheck, 1500);
        // #262：回到桌面时状态栏 / 输入法 / 密度可能还没复原，网格按当时的高度分了页；等它们复原后再核对一次，不对就重排
        handler.removeCallbacks(gridRecheck);
        handler.postDelayed(gridRecheck, 1500);
        // 收起输入法是一次跨进程调用：从应用回来时系统正忙，单核机型上主线程要在这里等一秒多（模拟器实测 1.2 s）才开始画主页。
        // 放到后台线程去发（窗口本来就是 SOFT_INPUT_STATE_ALWAYS_HIDDEN，这只是保险）
        final InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        final android.os.IBinder tok = getWindow().getDecorView().getWindowToken();
        // 晚一秒再发：不和主页这一帧的排版 / 画完通知（同样要进 system_server 的窗口锁）挤在一起
        if (imm != null && tok != null) handler.postDelayed(new Runnable() { @Override public void run() {
            new Thread(new Runnable() { @Override public void run() {
                try { imm.hideSoftInputFromWindow(tok, 0); } catch (Throwable ignored) { }
            } }, "hide-ime").start();
        } }, 1000);
        // 状态栏开着就在桌面各页（经典主页也算）一直显示，关着才让开（#289 #294：以前经典主页回来时一律藏掉，
        // 从“手机管理”返回后状态栏消失，打开开关后也要拉一次下拉面板才出来）
        syncBar();
        // 经典风格：从下拉面板开的“全部设置”是另一个 Activity，改了刊头 / 诗词 / 经典小票等开关返回时这里不会重新 showMain，
        // 主页还是旧的那棵树（#431 模拟器上发现）。签名变了就按新设置重搭
        if (!standalone && !inSettings && !Blocks.on(this) && mainTab == TAB_HOME && homeRoot != null && !homeSig().equals(homeSigBuilt)) showMain(TAB_HOME);
        HostLink.cmd("status");
        long tv = Theme.version();
        if (tv != themeVer) { themeVer = tv; wallApplied = ""; }   // 在传书网页换了壁纸 / 图标
        prefs = Store.prefs(this, "home");
        Blocks.refreshBlockStyle(this);
        if (!standalone && shownStyle != null && !shownStyle.equals(styleName(Blocks.on(this)))) applyStyle(styleName(Blocks.on(this)));
        else if (!standalone && Blocks.on(this) && shownBlockStyle != null && !shownBlockStyle.equals(Blocks.blockStyle(this))) {
            shownBlockStyle = Blocks.blockStyle(this);
            reloadBlocks(blocks != null ? blocks.current() : -1);
        }
        if (standalone) { if (appsLoadedAt == 0) reload(); refreshStatus(); }
        // 经典风格的设置页开着、从它打开的子页面（KOReader 进度同步等）回来：这一页的签名变了就重搭（#662 #663）。
        // 从下拉面板开的“全部设置”是独立窗口（standalone），也要走到这里；签名存在 settingsSigs[分类 + 1]（见 settingsView）。
        // 走查 2.0.210 候选：原来写成 standalone 的 else 分支、下标用的是 tab，从面板进设置时走不到，取到的还是前一个分类
        if (inSettings && tab >= 0 && tab + 1 < settingsSigs.length && settingsSigs[tab + 1] != null && !settingsSig().equals(settingsSigs[tab + 1])) {
            // 重搭出来的是一棵新树，翻页容器从第 1 页开始（走查 2.0.210：在第 3 页点进子页面，回来跳到第 1 页）：
            // 记下原来在第几页，新树排好版、还没画之前翻回去（同一轮排版 + 绘制，屏上只画一次）
            final PageScrollView oldPager = findPager(settingsViews[tab + 1]);
            final int keepPage = oldPager != null ? oldPager.currentPage() : 1;
            showSettings();
            final PageScrollView np = keepPage > 1 ? findPager(settingsViews[tab + 1]) : null;
            if (np != null && np != oldPager) np.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                @Override public void onGlobalLayout() {
                    if (np.getHeight() <= 0 || np.getChildCount() == 0 || np.getChildAt(0).getHeight() <= 0) return;   // 还没排好版，等下一轮
                    np.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                    np.goPage(keepPage);
                    np.firePage();
                }
            });
        }
        else if (!standalone && !inSettings) {
            // Returning from an app does not change the launcher list; keep the existing e-ink grid.
            if (appsLoadedAt == 0) { if (blocks != null) reloadAfterFirstDraw(); else reload(); }
            else if (!iconKey().equals(iconCacheKey)) showHome();   // 主题变了：同步重画这一页
            Update.maybe(this);
            // 从阅读器 / 应用回来：进度、时间在窗口重新画出来之前就同步改好，不留到之后再补一次
            if (libReady && Lib.refreshProgress(this) && libPage != null) { if (mainTab == TAB_LIB) libPage.refresh(); else libPage.refreshSoon(); }
            refreshStatus();
            if (blocks != null && Blocks.on(this)) {
                blocks.dataChanged(); blocksWall(blocks.current());
                // 时钟卡片的签名只到“日期”（perf/home-1core 只重搭数据变了的卡片），离开期间过的分钟要在这里补上，不然要等下一次整分钟
                if (!inSettings) blocks.tickClock();
            } else {
                syncClassicWeRead();
                syncClassicDeco();
            }
            // 自动更新选了“只提醒”而宿主发现了新版本：列出更新内容让用户选。上面刚让宿主重写状态（status），等它写完再看
            handler.removeCallbacks(updateNotice);
            handler.postDelayed(updateNotice, 2000);
            handler.postDelayed(new Runnable() { @Override public void run() { if (resumed && !inSettings && !standalone) UiMode.maybeAsk(HomeActivity.this); } }, 1200);
        }
        if (libReady) Lib.scan(this, 20000);
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 60000 - System.currentTimeMillis() % 60000 + 200);
        if (!timeReceiverOn) {
            IntentFilter tf = new IntentFilter(Intent.ACTION_TIME_TICK);
            tf.addAction(Intent.ACTION_TIME_CHANGED); tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            try { registerReceiver(timeReceiver, tf); timeReceiverOn = true; } catch (Throwable ignored) { }
        }
        showUploadResult();
        if (isXferVisible()) updateTransferInfo();
        syncXferTick();
    }

    private final Runnable updateNotice = new Runnable() { @Override public void run() { if (resumed && !isFinishing()) SysUpdate.maybeNotify(HomeActivity.this); } };

    /** 小白模式 / 资深模式切换后刷新「我的」与各设置页的菜单结构。 */
    void onUiModeChanged() {
        if (blocks != null) {
            blocks.invalidate(BlocksHome.ME);
            blocks.invalidate(BlocksHome.S_DISPLAY);
            blocks.invalidate(BlocksHome.S_POWER);
            blocks.invalidate(BlocksHome.S_STORAGE);
            blocks.invalidate(BlocksHome.S_ABOUT);
            blocks.invalidate(BlocksHome.S_CARDS);
            if (Blocks.on(this)) { blocks.show(blocks.current()); changed(); }
        }
    }

    /** 这次离开主页是去开别的应用（不是自己的阅读器 / 设置页），回来时才取它的画面。 */
    private boolean leftForApp, ownStart;

    /** 所有 startActivity 都走这里：记下打开的是不是 VeraHome 自己的页面（阅读器、统计、商店……）。 */
    @Override public void startActivityForResult(Intent intent, int requestCode, Bundle options) {
        try { android.content.ComponentName cn = intent.getComponent(); ownStart = cn != null && getPackageName().equals(cn.getPackageName()); } catch (Throwable ignored) { }
        super.startActivityForResult(intent, requestCode, options);
    }

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        handler.removeCallbacks(todayCard);
        handler.removeCallbacks(prebuild);
        handler.removeCallbacks(xferTick);
        dropWarm();
        if (Blocks.on(this) && !ownStart && !standalone) { leftForApp = true; BlocksCards.onLeaveHome(this); }
        ownStart = false;
        handler.removeCallbacks(tick);
        if (timeReceiverOn) { try { unregisterReceiver(timeReceiver); } catch (Throwable ignored) { } timeReceiverOn = false; }
        // 抑止态改在 onStop 解除：桌面打开半屏 SwitcherActivity 或透明弹窗时仍可见，不让状态栏叠画到桌面顶栏上
    }

    @Override public void onBackPressed() {
        // 单独的设置页：在根页（“我的”）按返回就关掉，回到原来的应用
        if (standalone && !inSettings && blocks != null && Blocks.on(this) && blocks.current() == BlocksHome.ME) { finish(); return; }
        if (inSettings) settingsBack();
        else if (blocks != null && Blocks.on(this)) blocks.back();
        else if (libPage != null && libPage.searching()) libPage.endSearch();
        else if (libPage != null && libPage.inSeries()) libPage.closeSeries();   // R39：系列页按返回回到书架
    }

    /** R39：点开书架上的一摞（Lib.open 调）：方块风格进“全部书”的系列页，经典风格在书库页里换成系列页。 */
    void openSeries(Lib.Book stack) {
        if (blocks != null && Blocks.on(this)) blocks.openSeries(stack);
        else if (libPage != null) libPage.openSeries(stack);
    }

    /**
     * 手指正按在桌面上：这时不换整页（BlocksHome.dataChanged 等到抬手）。从阅读器 / 应用回来后书库进度、封面、统计会在后台陆续更新，
     * 首页整页重搭——按下落在旧的那一页上、抬手时它已经被换掉，这一下点按就丢了（用户：“继续阅读”“最近阅读”要点两次）。
     */
    private final List<Runnable> afterTouch = new ArrayList<Runnable>();
    /** 触摸入口：只交一根手指给系统、手势中间页面换了就取消、系统分发出错不崩（见 TouchGuard）。 */
    private final TouchGuard touchGuard = new TouchGuard(new TouchGuard.Target() {
        @Override public boolean superDispatch(android.view.MotionEvent e) { return HomeActivity.super.dispatchTouchEvent(e); }
        @Override public void gestureEnded() {
            if (afterTouch.isEmpty()) return;
            final List<Runnable> l = new ArrayList<Runnable>(afterTouch);
            afterTouch.clear();
            // 抬手的点按（performClick）是 post 出去的：排在它后面再重搭，点到的还是原来那一页
            handler.post(new Runnable() { @Override public void run() { for (Runnable x : l) x.run(); } });
        }
    });
    boolean touching() { return touchGuard.active(); }
    void afterTouch(Runnable r) { if (!afterTouch.contains(r)) afterTouch.add(r); }
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        Perf.touch(e);
        return touchGuard.dispatch(e, getWindow().getDecorView());
    }

    private float scale() { return SIZE_SCALE[Math.min(SIZES.length - 1, Math.max(0, prefs.getInt("size", 1)))]; }
    private int dp(int v) { return Ui.dp(this, v); }
    /** A framed value that says what it is now and shows a chevron: tap to go to the next choice. */
    private class ValueButton extends LinearLayout {
        private final TextView label;
        ValueButton(Context c, String t) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(Ui.frame(c, false));
            setPadding(dp(14), dp(8), dp(8), dp(8));
            setClickable(true);
            label = Ui.text(c, t, 18, false);
            label.setDuplicateParentStateEnabled(true);
            label.setTextColor(new android.content.res.ColorStateList(new int[][] { { android.R.attr.state_pressed }, {} }, new int[] { Color.WHITE, Color.BLACK }));
            addView(label);
            addView(new Icons.IconView(c, Icons.Kind.CHEV_R), new LinearLayout.LayoutParams(dp(22), dp(22)));
        }
        void setText(CharSequence t) { label.setText(L.t(t)); }   // 换值时也要过词条表（构造时 Ui.text 过了，换值以前没过，英日文界面一切换就变回中文）
    }

    private ValueButton valueButton(String t, View.OnClickListener l) {
        ValueButton b = new ValueButton(this, t);
        if (l != null) b.setOnClickListener(l);
        return b;
    }

    private TextView text(String s, float sp, boolean bold) { return Ui.text(this, s, sp, bold); }
    private Button button(String s, View.OnClickListener l) { return Ui.button(this, s, 18 * scale(), false, l); }

    /** Pages change in one step; ask for a flashing full refresh right after, so no ghost of the old page stays. */
    void changed() { if (prefs.getBoolean("flashui", false)) HostLink.flashSoon(handler); }

    // ------------------------------------------------------------------ 方块风格（BlocksHome）用到的入口

    /** 方块风格的控件树；经典风格时是 null。 */
    private BlocksHome blocks;
    private final Runnable todayCard = new Runnable() { @Override public void run() { if (blocks != null && resumed) blocks.renderToday(); } };
    /** 从方块风格的设置页进了经典设置的某一类：返回时回到这一页（-1 = 不是从方块风格进来的）。 */
    private int blocksReturn = -1;
    static final int REQ_WIDGET_CONFIG = 41;
    int pendingWidget;
    Runnable pendingWidgetDone;

    View perfRoot() { return page; }
    Handler handler() { return handler; }
    List<ResolveInfo> appList() { return apps; }

    /** 装的应用，不算“Vera 阅读”（桌面自己，#738）：判断“读完没有 / 一个都没装”、按应用调显示效果的地方用这个。 */
    List<ResolveInfo> otherApps() {
        List<ResolveInfo> out = new ArrayList<ResolveInfo>(apps);
        for (int i = out.size() - 1; i >= 0; i--) if (getPackageName().equals(out.get(i).activityInfo.packageName)) out.remove(i);
        return out;
    }
    /** 应用列表的版本：只在列表、顺序、名字或图标设置真变了时加一（见 reload）。 */
    long appsVersion() { return appsGen; }
    private int kidsSeen;
    private long appsGen;
    private String appsIconKey = "";
    ResolveInfo findApp(String pkg) { for (ResolveInfo ri : apps) if (ri.activityInfo.packageName.equals(pkg)) return ri; return null; }
    void refreshStatusNow() { refreshStatus(); }
    /** 方块风格“应用”页的排序按钮：和设置里的“应用排序”是同一个偏好。 */
    void setAppSort(int mode) { prefs.edit().putInt("sort", mode).apply(); reload(); }
    void confirmRestart() { confirm("重启系统？", "正在运行的应用会被关闭。", new Runnable() { @Override public void run() { RestartCover.restart(HomeActivity.this); } }); }

    /** 换界面风格（经典 / 方块）：存下来，马上按新风格显示主页（一次刷新）。 */
    void setStyle(String style) {
        prefs = Store.prefs(this, "home");
        prefs.edit().putString(Blocks.STYLE_KEY, style).commit();
        applyStyle(style);
    }

    /**
     * 现在显示的是哪种风格（showMain 记下）。在别处换了风格（盖在应用上面的设置页 SettingsActivity，或者传书网页）时，
     * 这个桌面还是老样子，要等进程重启才换（测试机实测：从面板“全部设置”换成方块，回到桌面还是经典）。回到前台时对一下，不一样就按新风格重搭。
     */
    private String shownStyle;
    private String shownBlockStyle;
    private static String styleName(boolean blocksOn) { return blocksOn ? "blocks" : "classic"; }

    /** 切换方块外观风格（线框方格 / 硬块阴影）：持久化并立即重绘桌面与下拉面板。 */
    void setBlockStyle(String style) {
        String next = BlockTheme.normalize(style);
        prefs = Store.prefs(this, "home");
        Blocks.setBlockStyle(this, next);
        shownBlockStyle = next;
        BlocksPanel.close();
        settingsViews[0] = null;
        java.util.Arrays.fill(settingsSigs, null);
        if (Blocks.on(this) && blocks != null) {
            reloadBlocks(blocks.current());
        } else if (inSettings) {
            showSettings();
            changed();
        } else {
            changed();
        }
    }

    private void applyStyle(String style) {
        boolean wasInSettings = inSettings || (blocks != null && blocks.current() >= 10 && blocks.current() != BlocksHome.S_LIBRARY);
        int prevTab = inSettings ? tab : -1;
        if (!inSettings && blocks != null) {
            int cur = blocks.current();
            if (BlocksHome.isCat(cur)) prevTab = cur - BlocksHome.S_CATS - 1;
            else if (cur == BlocksHome.S_CARDS) prevTab = CAT_DESK;
        }
        settingsViews[0] = null;   // 设置页上的“界面风格”要跟着变
        java.util.Arrays.fill(settingsSigs, null);
        if (!"blocks".equals(style) && blocks != null) {
            if (blocks.root().getParent() != null) ((ViewGroup) blocks.root().getParent()).removeView(blocks.root());
            blocks = null;
            BlocksCards.stopListening(this);
        }
        shownStyle = styleName("blocks".equals(style));
        shownBlockStyle = Blocks.blockStyle(this);
        tab = -1;
        blocksReturn = -1;
        if (wasInSettings) {
            if ("blocks".equals(style)) {
                int target = (prevTab == CAT_DESK) ? BlocksHome.S_CARDS : (prevTab >= 0 ? BlocksHome.catKey(prevTab) : BlocksHome.ME);
                showBlocks(target);
                if (blocks != null) blocks.backTo = BlocksHome.ME;
            } else {
                tab = prevTab;
                showSettings();
            }
            changed();
            return;
        }
        if (standalone) { openSettingsEntry(); changed(); return; }
        showMain(TAB_HOME);
        changed();
    }

    /** 界面字重之类会改变每一个字的设置：方块的整棵控件树（含顶上一行和底部标签）丢掉重搭，停在 key 那一页（一次刷新）。 */
    void reloadBlocks(int key) {
        if (blocks != null) {
            if (blocks.root().getParent() != null) ((ViewGroup) blocks.root().getParent()).removeView(blocks.root());
            blocks = null;
        }
        showBlocks(key);
        changed();
    }

    /** 方块风格的设置页里点“更多…”：打开经典设置的某一类（-1 = 分类列表），返回时回到 back 那一页。 */
    void openClassicSettings(int t, int back) {
        if (blocks != null && Blocks.on(this)) { blocks.openCat(t); return; }
        blocksReturn = back;
        tab = t;
        showSettings();
        changed();
    }

    /** 经典设置的分类名（方块风格的设置页标题用）。 */
    static String catName(int t) { return t < 0 ? "全部设置" : CATS[Math.min(CATS.length - 1, t)]; }
    static final int CAT_COUNT = 9, CAT_XFER_ = 3, CAT_ABOUT_ = 8;   // 和下面的 CAT_XFER / CAT_ABOUT 一致（静态字段不能前向引用）

    /** 方块风格：这时正在搭方块样子的设置内容（下面的 section / row / action… 都按方块画），bGroup 是当前的分组框。 */
    private boolean bs;
    private LinearLayout bGroup;

    /** 方块风格的“经典设置某一类”：同一份设置项（同样的偏好键和宿主命令），按方块的样子画。 */
    View blocksCategory(int t) {
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(20), 0, dp(18), dp(8));
        int keep = tab;
        tab = t; bs = true; bGroup = null;
        try { fillSettings(list, HostLink.kv(HostLink.KFB + "settings")); }
        finally { bs = false; bGroup = null; tab = keep; }
        return list;
    }

    private LinearLayout bNewGroup(LinearLayout list, String title) {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        // 开放式分组：粗线栏目头 + 行间 1px 细线 + 末行细线；组间距统一 12dp
        g.setBackground(new Blocks.Open(title == null ? Blocks.hairline(this) : 0, Blocks.hairline(this)));
        if (title != null) { TextView ht = Blocks.sectionText(this, title); ht.setTag(HEADER_TAG); g.addView(ht); }
        list.addView(g, Blocks.gap(this, list.getChildCount() == 0 ? 0 : 12));
        return g;
    }

    /** 放进当前分组（没有就开一个不带标题的），两行之间一条细线。 */
    private void bAdd(LinearLayout list, View v) {
        if (bGroup == null) bGroup = bNewGroup(list, null);
        if (bGroup.getChildCount() > 0 && !(bGroup.getChildCount() == 1 && bGroup.getChildAt(0).getTag() == HEADER_TAG)) bGroup.addView(Blocks.hair(this));
        bGroup.addView(v, Blocks.match());
    }
    private static final Object HEADER_TAG = new Object();

    /** 方块的设置行：左边名称和一两行说明，右边放控件（调用方往 tag 上加），与 BlocksSettings 行高字号统一。 */
    private LinearLayout bRow(LinearLayout list, String title, String desc) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(10), 0, dp(10));   // 没有外框了，行和标题左边对齐
        r.setMinimumHeight(dp(58));
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(0, 0, dp(12), 0);
        left.addView(Ui.text(this, title, 17, false));   // 和 Blocks.row / BlocksSettings 一样：名字常规 17，说明 13
        desc = Blocks.brief(this, desc);
        if (desc != null && desc.length() > 0) {
            TextView d = Ui.text(this, desc, 13, false);
            d.setPadding(0, dp(2), 0, 0);
            d.setMaxLines(3);
            d.setEllipsize(android.text.TextUtils.TruncateAt.END);
            left.addView(d);
        }
        r.addView(left, Blocks.weight(1));
        r.setTag(r);
        wholeRowOnAdd(r, r);
        bAdd(list, r);
        return r;
    }

    /**
     * 设置行整行可点（QQ 群 #138，KT6：以前只有右边框起来的两个字有反应，单手拿着够不着）。控件是调用方后来加进 container 的，
     * 这里等它加进来：是状态控件（开关 / 步进器 / 经典风格的值按钮）就把整行的点按交给它；行里有了第二个控件就撤掉（不知道该算哪个）。
     * 会马上执行动作的按钮（action 行）不在这里接，由 action() 按按钮上的字决定。
     */
    private void wholeRowOnAdd(final LinearLayout row, final ViewGroup container) {
        final int base = container.getChildCount();
        container.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            @Override public void onChildViewAdded(View parent, View child) {
                int controls = container.getChildCount() - base;
                if (controls > 1) { Blocks.unWholeRow(row); return; }
                Runnable act = Blocks.rowAction(child);
                if (act == null && child instanceof ValueButton) act = clickOf(child);
                if (act != null) wholeRow(row, act);
            }
            @Override public void onChildViewRemoved(View parent, View child) { }
        });
    }

    private static Runnable clickOf(final View v) {
        return new Runnable() { @Override public void run() { v.performClick(); } };
    }

    private void wholeRow(View row, Runnable act) {
        if (bs) { Blocks.wholeRow(row, act); return; }
        row.setClickable(true);
        final Runnable a = act;
        row.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.run(); } });
        Ui.fast(row);
    }

    /** 按钮上是这些字的 action 行：点下去马上动手（上传、清理）或者是删 / 重置一类，只认按钮本身，不接整行，免得翻页时误触。 */
    /** 只是“进下一级”的按钮字：方块风格里画成“当前值 ›”。 */
    private static final java.util.Set<String> ROW_NAV = new java.util.HashSet<String>(java.util.Arrays.asList(
        "打开", "查看", "选择", "设置", "打开传输", "更改", "反馈",
        "启用", "绑定", "检查"));   // 第三十六轮：这三个点下去都是先弹对话框，不会直接动手，也画成“›”，不再是挤成圆的小胶囊

    /** 说明里以“当前：”开头时，取出当前值（到第一个句号为止）放在行尾。 */
    private static String currentOf(String desc) {
        if (desc == null || !desc.startsWith("当前：")) return null;
        int e = desc.indexOf('。');
        String v = (e > 3 ? desc.substring(3, e) : desc.substring(3)).trim();
        return v.length() == 0 || v.length() > 16 ? null : v;
    }

    private static final java.util.Set<String> ROW_TAP_SKIP = new java.util.HashSet<String>(java.util.Arrays.asList(
        "上传", "清理", "重启", "卸载", "恢复", "去掉", "保存"));

    /** 步进器的值格按最长的选项定宽（括号里的说明不进值格）。 */
    private Blocks.Stepper bStepper(String[] labels, int idx, Blocks.Stepper.Listener l) {
        String[] shortL = new String[labels.length];
        android.graphics.Paint p = new android.graphics.Paint();
        p.setTextSize(16 * getResources().getDisplayMetrics().scaledDensity);
        p.setTypeface(Fonts.typeface(this));
        float w = 0;
        for (int i = 0; i < labels.length; i++) {
            String x = labels[i];
            int k = x.indexOf('（');
            shortL[i] = k > 0 ? x.substring(0, k) : x;
            w = Math.max(w, p.measureText(shortL[i]));
        }
        Blocks.Stepper st = new Blocks.Stepper(this, shortL, idx, l);
        int dpw = (int) (w / getResources().getDisplayMetrics().density) + 24;
        st.setValueWidth(196);   // 第二十四轮：所有步进器一样宽，一页里右边一列左边对齐（以前按字数各宽各的，参差不齐；分两档也还是两列）
        return st;
    }

    /** 和 warm() 一样，但挂到 parent 下面（方块风格的页面挂在它自己的 FrameLayout 里）。 */
    void warmIn(View v, ViewGroup parent) {
        if (page.getWidth() == 0 || parent.getWidth() == 0) return;
        v.measure(View.MeasureSpec.makeMeasureSpec(parent.getWidth(), View.MeasureSpec.EXACTLY),
                  View.MeasureSpec.makeMeasureSpec(parent.getHeight(), View.MeasureSpec.EXACTLY));
        v.layout(0, 0, parent.getWidth(), parent.getHeight());
        try { v.draw(warmCanvas(parent.getWidth(), parent.getHeight())); } catch (Throwable ignored) { }
    }

    /**
     * 预先画一遍用的那张不显示的位图：整个预搭过程共用一张，搭完就放掉（{@link #dropWarm}）。以前每预搭一页就新建一张整屏大小的位图再回收，
     * 开机后五六秒里每 0.3 秒扔掉 2–5 MB，单核的老机型上后台 GC 一直在跑（用户诊断：开机后的 GC 每次都释放几 MB 的大对象）。
     */
    private Bitmap warmBmp;
    private android.graphics.Canvas warmCv;
    private android.graphics.Canvas warmCanvas(int w, int h) {
        if (warmBmp == null || warmBmp.getWidth() != w || warmBmp.getHeight() != h) {
            dropWarm();
            warmBmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
            warmCv = new android.graphics.Canvas(warmBmp);
        }
        return warmCv;
    }
    private void dropWarm() {
        if (warmBmp != null) warmBmp.recycle();
        warmBmp = null; warmCv = null;
    }

    /** 面板 / 宿主里的“设置”：方块风格打开上次的设置页（默认“我的”），经典风格打开上次的设置页。 */
    private void openSettingsEntry() {
        if (Blocks.on(this)) {
            tab = -1; blocksReturn = -1;
            int saved = prefs.getInt("last_blocks_set", BlocksHome.ME);
            if (saved != BlocksHome.ME && (saved < 10 || saved == BlocksHome.S_LIBRARY || saved > BlocksHome.S_CATS + CAT_COUNT)) saved = BlocksHome.ME;
            showBlocks(saved);
            if (saved >= 10 && blocks != null) blocks.backTo = BlocksHome.ME;
            changed();
        } else {
            int saved = prefs.getInt("last_settings_tab", -1);
            if (saved >= -1 && saved < CATS.length) tab = saved;
            showSettings();
        }
    }

    private void showBlocks(int key) {
        Perf.measure(page, "blocks main");
        inSettings = false;
        boolean freshBlocks = blocks == null;
        if (blocks == null) { blocks = new BlocksHome(this); blocks.ownStatus(StatusBarService.hideOnSubPage(this)); if (!standalone) BlocksCards.startListening(this); }   // 开着全局状态栏时方块首页自己那一行一开始就藏起来（#252：从经典切过来两条叠在一起）
        refreshStatus();
        if (appsLoadedAt == 0) reloadAfterFirstDraw();
        else if (prefs.getInt("sort", 0) != loadedSort) reload();
        blocks.show(key < 0 ? blocks.current() : key);
        showOnly(blocks.root());
        if (freshBlocks) syncBar();   // 刚切到方块风格：全局状态栏和桌面自己那一行按开关重新对一次（#252）
        prebuildSettingsSoon();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_WIDGET_CONFIG && pendingWidget != 0) {
            int id = pendingWidget; pendingWidget = 0;
            if (res == RESULT_OK) { BlocksCards.addWidget(this, id); if (pendingWidgetDone != null) pendingWidgetDone.run(); }
            else try { BlocksCards.host(this).deleteAppWidgetId(id); } catch (Throwable ignored) { }
            pendingWidgetDone = null;
        }
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        if (blocks != null) BlocksCards.startListening(this);
    }

    // ------------------------------------------------------------------ home (主页 / 书库)

    static final int TAB_HOME = 0, TAB_LIB = 1;
    private int mainTab = TAB_HOME;
    private LibraryPage libPage;
    private final TextView[] clockViews = new TextView[2], stateViews = new TextView[2], nameViews = new TextView[2];
    private final BlocksHome.StatusIcons[] iconViews = new BlocksHome.StatusIcons[2];
    private long themeVer;

    /** 主题壁纸：只在主页显示，书库和设置页保持白底。 */
    private String wallApplied = "";
    private void applyWallpaper(boolean home) {
        // 状态没变就不碰：主题版本只在回到前台 / 应用里改了主题时更新，换页面时不查文件
        final String key = home + "|" + themeVer + "|" + prefs.getInt("wallpaperdim", 2) + "|" + prefs.getInt("wallmode", 0);
        if (key.equals(wallApplied)) return;
        wallApplied = key;
        int sw = getResources().getDisplayMetrics().widthPixels, sh = getResources().getDisplayMetrics().heightPixels;
        // 只拿已经处理好的那张，主线程不等后台的处理、也不自己解码（Theme.wallpaperIfReady）。还没好就先白底，
        // 后台做好后再贴一次（只重试一次：图打不开时不会来回转）。
        wallHome = home;
        Drawable w = home ? Theme.wallpaperIfReady(this, sw, sh) : null;
        if (w != null) page.setBackground(w); else page.setBackgroundColor(Color.WHITE);
        if (home && w == null && Theme.hasWallpaper() && !wallPending) {
            wallPending = true;
            Theme.prepareAsync(this, new Runnable() { @Override public void run() {
                wallPending = false;
                if (isFinishing() || !wallHome || !key.equals(wallApplied)) return;   // 已经换了页面 / 设置
                Drawable d = Theme.wallpaperIfReady(HomeActivity.this, getResources().getDisplayMetrics().widthPixels,
                                                    getResources().getDisplayMetrics().heightPixels);
                if (d != null) page.setBackground(d);
            } });
        }
    }
    private boolean wallPending, wallHome;

    /**
     * 方块风格：壁纸只铺在“首页”标签下面（和经典风格只在主页显示一样），卡片按“卡片遮盖”画成实心白 / 半透明白。
     * 方块的根控件本身不涂底色，底下就是 page 的背景（白纸或壁纸）。BlocksHome.show 每次换页都会叫这里；
     * 壁纸只取已经在后台处理好的那张（Theme.wallpaperIfReady），主线程不解码。
     */
    void blocksWall(int key) {
        boolean on = key == BlocksHome.HOME && !standalone && Theme.hasWallpaper();
        int nextVeil = on ? Blocks.wallCardAlpha(this) : 255;
        boolean veilChanged = nextVeil != Blocks.veil;
        Blocks.veil = nextVeil;
        applyWallpaper(on);
        if (veilChanged && blocks != null) blocks.root().invalidate();
    }

    void onWallpaperChanged(int blocksKey) {
        themeVer = Theme.version();
        wallApplied = "";
        blocksWall(blocksKey);
    }

    private void showHome() { if (standalone) { finish(); return; } showMain(mainTab); }

    /**
     * 主页和书库是两棵各自完整的控件树（各有一份顶栏和底栏）：点底栏只是换一棵树，标签高亮、顶栏、内容在同一帧里一起变。
     * 以前书库是另一个 Activity：先起窗口、再后台扫目录、再一格一格补封面，墨水屏上要刷四五次。
     */
    private void showMain(int which) {
        if (standalone) { openSettingsEntry(); return; }   // 单独的设置页里换了界面风格：按新风格再开设置
        shownStyle = styleName(Blocks.on(this));
        shownBlockStyle = Blocks.blockStyle(this);
        if (Blocks.on(this)) { showBlocks(which == TAB_LIB && libOn() ? BlocksHome.S_LIBRARY : -1); return; }
        if (which == TAB_LIB && !libOn()) which = TAB_HOME;
        Perf.measure(page, which == TAB_LIB ? "library" : "home");
        inSettings = false;
        mainTab = which;
        syncBar();
        // 图标缓存只在图标大小、样式或主题变了时才丢：以前每回一次主页就把所有图标重新解码一遍
        String ik = iconKey();
        if (!ik.equals(iconCacheKey)) { iconCache.clear(); iconCacheKey = ik; gridRenderedAt = 0; }
        // 主页的控件树搭一次留着：从设置回来只是换回这棵树。影响排版的设置（列数、大小、时钟格式）变了才重搭。
        String sig = homeSig();
        if (homeRoot == null || !sig.equals(homeSigBuilt)) {
            if (libPage != null && libPage.root().getParent() != null) ((ViewGroup) libPage.root().getParent()).removeView(libPage.root());
            libPage = null;
            homeRoot = new LinearLayout(this);
            homeRoot.setOrientation(LinearLayout.VERTICAL);
            homeSigBuilt = sig;
            gridRenderedAt = 0;
            buildHome();
            homeGrid = gridHolder; homePager = pager; homeLabel = pageLabel;
            // 新搭的网格要等第一次排版才知道一页放几个：排好那一页之前不画，免得先画一版再改
            if (page.isAttachedToWindow()) holdFirstFrame(600);
        } else {
            gridHolder = homeGrid; pager = homePager; pageLabel = homeLabel;
        }
        applyWallpaper(which == TAB_HOME);
        refreshStatus();
        if (which == TAB_LIB) {
            ensureLib();
            if (libPage == null) libPage = new LibraryPage(this);
            else libPage.refresh();
            Lib.scan(this, 20000);   // 后台看看有没有新书；没变化就什么都不动
            showOnly(libPage.root());
        } else {
            if (libPage != null && libPage.searching()) libPage.endSearch();
            syncClassicDeco(true);   // 在书库里看完书 / 换了天再点回主页：小票先换新再露出来，不等下一个整分钟
            showOnly(homeRoot);
            syncClassicWeRead();
        }
        // 列表已经有了、排序方式也没变：直接用它画（应用装卸由 pkgReceiver 触发 reload），不再每回主页都重新查一遍
        if (appsLoadedAt == 0 || prefs.getInt("sort", 0) != loadedSort) reload();
        else if (gridRenderedAt < appsLoadedAt) renderGrid();
        prebuildSettingsSoon();
    }

    private LinearLayout homeRoot;
    private String homeSigBuilt;
    private TextView homeLabel;
    private LinearLayout homeGrid, homePager;
    private long gridRenderedAt;

    private String homeSig() {
        boolean cw = prefs.getBoolean("classic_weread", false);
        return cols() + "|" + prefs.getInt("size", 1) + "|" + prefs.getBoolean("clock12", false) + "|" + libOn() + "|" + OneHand.on(this)
            + "|" + prefs.getBoolean("classic_deco", true) + "|" + prefs.getBoolean("poem_zh", false) + "|" + prefs.getBoolean("home_show_date", true)   // 刊头开关 / 诗词只要中文 / 顶部显示日期：改了就重搭主页（#290）
            + "|" + prefs.getBoolean(Deco.TodayStub.CLASSIC_KEY, false)   // 经典小票（#431）
            + "|" + prefs.getBoolean(Deco.MastheadView.CLASSIC_KEY, false)   // 经典刊头（#760）
            + "|" + cw + (cw ? "|" + WeRead.configured(this) + "|" + WeRead.version + WeRead.quoteSig(this) : "");   // 经典首页微信读书卡片（#441）
    }

    /** 经典首页的刊头和今日小票（没有就是 null），和搭它们时用的数据。 */
    private LinearLayout classicDeco;
    private String classicDecoSig;

    private String classicDecoSig() {
        String d = Journal.today();
        return d + "|" + Journal.minutes(this, d) + "|" + Journal.dayPages(this, d) + "|" + Journal.streak(this) + "|" + Lib.version();
    }
    private void fillClassicDeco(LinearLayout deco) {
        classicDecoSig = classicDecoSig();
        // 第十轮：刊头改成书摘以后，日期单独一行写在上面（宋体）；关闭“顶部显示日期”时隐藏
        if (prefs.getBoolean("home_show_date", true) && !Deco.MastheadView.classic(this)) deco.addView(dateLine());   // 经典刊头自己有日期
        deco.addView(new Deco.MastheadView(this), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.topMargin = dp(8);
        deco.addView(new Deco.TodayStub(this), tl);
    }
    /**
     * 经典首页的日期、小票跟着数据走（#703 / #704：隔天唤醒还是昨天的日期和时长，读完微信读书回来时长也不变，重启安卓才更新）。
     * 方块首页每分钟、每次回来都核对卡片（BlocksHome.dataChanged），经典首页以前搭好就不再动。只换这一块，图标网格不重搭。
     */
    private void syncClassicDeco() { syncClassicDeco(false); }
    /** now = 正在切回主页（点“主页”那一下手指可能还算按着），不等松手。 */
    private void syncClassicDeco(boolean now) {
        if (standalone || Blocks.on(this) || inSettings || mainTab != TAB_HOME) return;
        final LinearLayout deco = classicDeco;
        if (deco == null || deco.getParent() == null || (!now && touching()) || classicDecoSig().equals(classicDecoSig)) return;
        deco.removeAllViews();
        fillClassicDeco(deco);
    }

    /** 经典首页微信读书卡片（#441）：开启且已配置 Key 时注册数据变化监听，并在后台按节流自动刷新。 */
    private void syncClassicWeRead() {
        if (standalone || Blocks.on(this) || inSettings || mainTab != TAB_HOME) return;
        if (!prefs.getBoolean("classic_weread", false) || !WeRead.configured(this)) return;
        WeRead.setListener(new Runnable() { @Override public void run() {
            if (!isFinishing() && !isDestroyed() && !standalone && !Blocks.on(HomeActivity.this) && !inSettings && mainTab == TAB_HOME) {
                showMain(TAB_HOME);
                changed();
            }
        } });
        WeRead.maybeRefresh(this);
    }

    /**
     * 顶栏（主页和书库各一份，长得一样）。照 Kindle 主页：最上面一行小字是时间和电量，下面是圆角搜索框，
     * 右边是快捷设置（打开下拉面板）和菜单；最左边多一个“回到 Kindle”，因为我们是跑在 Kindle 里面的另一个系统。
     */
    View topChrome(final int which) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout st = new LinearLayout(this);
        st.setOrientation(LinearLayout.HORIZONTAL);
        st.setPadding(dp(20), dp(8), dp(20), 0);
        // 第十轮：经典风格的状态行也改常规字重 13（以前左右都是粗体 14，整条发黑）
        // 第十轮：和方块风格同一种状态行——左边名字、正中时间（粗）、右边 Wi-Fi 和电池图标
        st.setGravity(Gravity.CENTER_VERTICAL);
        nameViews[which] = Ui.text(this, "", 13, false);
        nameViews[which].setSingleLine(true);
        st.addView(nameViews[which], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        clockViews[which] = Ui.text(this, "", 14, true);
        clockViews[which].setGravity(Gravity.CENTER);
        st.addView(clockViews[which], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        stateViews[which] = Ui.text(this, "", 13, false);
        stateViews[which].setVisibility(View.GONE);
        st.addView(stateViews[which], new LinearLayout.LayoutParams(0, 0));
        iconViews[which] = new BlocksHome.StatusIcons(this);
        st.addView(iconViews[which], new LinearLayout.LayoutParams(0, dp(22), 1));
        box.addView(st);
        statusRows[which] = st;
        if (!StatusBarService.hideOnSubPage(this)) st.setVisibility(View.GONE);   // 开着全局状态栏：新搭的主页不再多一行（syncBar 可能在重搭之前就跑过了）

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(2), dp(8), dp(6));
        bar.addView(Icons.bar(this, Icons.Kind.EXIT, 28, new View.OnClickListener() {
            @Override public void onClick(View v) { exitToKindle(); }
        }));
        // 搜索框在这里只是个按钮（不是输入框，没有焦点和光标）；点了才换成真正的输入框
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable pbg = new GradientDrawable();
        pbg.setColor(Color.WHITE);
        pbg.setStroke(Blocks.hairline(this), Color.BLACK);
        pbg.setCornerRadius(dp(26));
        pill.setBackground(pbg);
        pill.setPadding(dp(14), dp(9), dp(14), dp(9));
        pill.addView(new Icons.IconView(this, Icons.Kind.SEARCH), new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView hint = Ui.text(this, "搜索书名、作者、应用", 16, false);
        hint.setPadding(dp(10), 0, 0, 0);
        hint.setSingleLine(true);
        pill.addView(hint);
        pill.setClickable(true);
        if (!libOn()) pill.setVisibility(View.GONE);   // 搜索在书库页里做：书库关了就不显示
        pill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!libOn()) return;
                if (mainTab != TAB_LIB) showMain(TAB_LIB);
                libPage.beginSearch();
                changed();
            }
        });
        Ui.fast(pill);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        pp.leftMargin = dp(4); pp.rightMargin = dp(4);
        bar.addView(pill, pp);
        bar.addView(Icons.bar(this, Icons.Kind.SLIDERS, 28, new View.OnClickListener() {
            @Override public void onClick(View v) {
                Panel.open(HomeActivity.this);
            }
        }));
        bar.addView(Icons.bar(this, Icons.Kind.MORE, 28, new View.OnClickListener() {
            @Override public void onClick(View v) { mainMenu(); }
        }));
        box.addView(bar);
        return box;
    }

    /** 底栏：主页 / 书库，和 Kindle 的 Home / Library 一样固定在最下面。当前的那个加粗、上面压一条粗线。 */
    View bottomNav(int which) {
        if (!libOn()) { View none = new View(this); none.setVisibility(View.GONE); return none; }   // 只剩“主页”一个标签：整条底栏不要
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.WHITE);
        box.addView(Ui.rule(this, Blocks.hairline(this), Color.BLACK));   // 第十轮：上沿细线（以前 2 px 粗线）
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        final String[] names = { "主页", "书库" };
        final Icons.Kind[] kinds = { Icons.Kind.HOME, Icons.Kind.BOOK };
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            // 第十轮：和方块风格的底栏一样——图标 + 名字，当前的名字加粗、下面一道短黑线
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER);
            line.setPadding(0, dp(12), 0, dp(8));
            line.addView(new Icons.IconView(this, kinds[i]), new LinearLayout.LayoutParams(dp(22), dp(22)));
            TextView t = Ui.text(this, names[i], 16, i == which);
            t.setPadding(dp(8), 0, 0, 0);
            line.addView(t);
            cell.addView(line);
            View mark = new View(this);
            mark.setBackgroundColor(i == which ? Color.BLACK : Color.WHITE);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(20), dp(3));
            mlp.bottomMargin = dp(6);
            cell.addView(mark, mlp);
            cell.setClickable(true);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (idx == mainTab && !inSettings) { if (idx == TAB_LIB && libPage != null && libPage.searching()) { libPage.endSearch(); changed(); } return; }
                    showMain(idx);
                    changed();
                }
            });
            Ui.fast(cell);
            nav.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(nav);
        return box;
    }

    /** 经典首页刊头上面的一行日期（宋体）：12月14日 星期一 · 农历冬月初六。 */
    private boolean userUnlocked() {
        try { return ((android.os.UserManager) getSystemService(USER_SERVICE)).isUserUnlocked(); } catch (Throwable t) { return true; }
    }
    private View dateLine() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        String d = (cal.get(java.util.Calendar.MONTH) + 1) + "月" + cal.get(java.util.Calendar.DAY_OF_MONTH) + "日  星期" + BlocksCards.weekday(cal);
        try {
            String[] lu = Lunar.lunar(cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH));
            if (lu != null) d += "  ·  农历" + lu[0] + lu[1];
        } catch (Throwable ignored) { }
        if (!L.zh()) d = BlocksCards.dateLine();   // 英日文：和方块风格同一种写法（以前把中文拼好再翻：“三 · 农历冬月十五 12/23”）
        TextView t = Ui.text(this, "", 22, false);
        t.setText(d);
        Fonts.title(t);
        t.setPadding(0, 0, 0, dp(12));
        return t;
    }

    /** 顶栏最左边的“回到 Kindle”：默认先问一句（设置 → 电源与休眠 → 回到 Kindle 前确认），防误触。 */
    void exitToKindle() {
        if (!prefs.getBoolean(EXIT_CONFIRM_KEY, true)) { HostLink.cmd("exit"); return; }
        confirm("回到 Kindle？", "VeraDroid 会按“回到 Kindle 的方式”挂起或关闭。可以在“设置”的“电源与休眠”里关掉这个确认。", new Runnable() {
            @Override public void run() { HostLink.cmd("exit"); }
        });
    }
    static final String EXIT_CONFIRM_KEY = "confirm_exit";

    /** 顶栏右边的菜单（Kindle 主页右上角的三点菜单）。 */
    void mainMenu() {
        // 方块首页：加回被移除的卡片 / 调整卡片大小在这里（卡片本身长按 = 单张卡片的菜单）
        final boolean cardsItem = blocks != null && Blocks.on(this) && !inSettings && blocks.current() == BlocksHome.HOME;
        final int off = cardsItem ? 1 : 0;
        String[] names = cardsItem
            ? new String[] { "添加 / 管理卡片", "手机管理", "软件商店", "使用统计", "全部设置", "整屏刷新一次", "回到 Kindle", "关机…" }
            : new String[] { "手机管理", "软件商店", "使用统计", "全部设置", "整屏刷新一次", "回到 Kindle", "关机…" };
        new VeraDialog.Builder(this).dropdown()
            .items(names, new VeraDialog.OnPick() {
                @Override public void onPick(int which) {
                    if (cardsItem && which == 0) { blocks.backTo = BlocksHome.HOME; blocks.go(BlocksHome.S_CARDS); return; }
                    switch (which - off) {
                    case 0: startActivity(new Intent(HomeActivity.this, TransferActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)); overridePendingTransition(0, 0); break;
                    case 1: startActivity(new Intent(HomeActivity.this, StoreActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)); overridePendingTransition(0, 0); break;
                    case 2: startActivity(new Intent(HomeActivity.this, StatsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)); overridePendingTransition(0, 0); break;
                    case 3: if (Blocks.on(HomeActivity.this)) openSettingsCat(-1); else openSettingsEntry(); changed(); break;
                    case 4: HostLink.cmd("clear"); break;
                    case 5: exitToKindle(); break;   // 和顶栏、电源菜单一样看“回到 Kindle 前确认”开关（2.0.199 走查：这里直接退出）
                    default: powerMenu(); break;
                    }
                }
            }).show();
    }

    private void buildHome() {
        View oneHand = OneHand.topSpacer(this);   // 单手模式：上面空出一块（放“下拉面板”），顶栏和网格挪到下半屏
        if (oneHand != null) homeRoot.addView(oneHand);
        homeRoot.addView(topChrome(TAB_HOME));
        homeRoot.addView(Ui.rule(this, Blocks.hairline(this), Color.BLACK));
        // 刊头（日期 / 农历 / 每日一句 / 连续阅读印章）和今日小票：主页上半截不再只是空白里几个图标。prefs classic_deco=false 关掉
        classicDeco = null;
        if (prefs.getBoolean("classic_deco", true) && oneHand == null && !LaunchGuard.safe) {
            LinearLayout deco = new LinearLayout(this);
            deco.setOrientation(LinearLayout.VERTICAL);
            deco.setPadding(dp(20), dp(14), dp(18), 0);
            fillClassicDeco(deco);
            classicDeco = deco;
            homeRoot.addView(deco);
        }
        // 经典首页微信读书卡片（#441）：显示阅读时长与最新划线，默认关，由 prefs classic_weread 控制
        if (oneHand == null && !LaunchGuard.safe && prefs.getBoolean("classic_weread", false) && WeRead.configured(this)) {
            View wrCard = WeReadViews.buildClassicCard(this);
            if (wrCard != null) {
                LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                wp.setMargins(dp(20), dp(8), dp(18), 0);
                homeRoot.addView(wrCard, wp);
            }
        }

        // 主页就是应用网格（原来上面的“继续阅读”去掉了：书都在“书库”里，点书直接接着读）
        PagedBox grid = new PagedBox(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(8), dp(10), dp(8), dp(4));
        grid.setListener(new PagedBox.Listener() {
            @Override public void onPage(int dir) { int before = gridPage; gridPage = Math.max(0, gridPage + dir); renderGrid(); if (gridPage != before) changed(); }
        });
        gridHolder = grid;
        homeRoot.addView(gridHolder, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        pager = new LinearLayout(this);
        pager.setOrientation(LinearLayout.HORIZONTAL);
        pager.setGravity(Gravity.CENTER);
        pager.setPadding(0, dp(2), 0, dp(2));
        pager.addView(Icons.bar(this, Icons.Kind.BACK, 26, new View.OnClickListener() {
            @Override public void onClick(View v) { if (gridPage > 0) { gridPage--; renderGrid(); changed(); } }
        }));
        pageLabel = text("", 16, false);
        pageLabel.setPadding(dp(20), 0, dp(20), 0);
        pager.addView(pageLabel);
        pager.addView(Icons.bar(this, Icons.Kind.CHEV_R, 26, new View.OnClickListener() {
            @Override public void onClick(View v) { int before = gridPage; gridPage++; renderGrid(); if (gridPage != before) changed(); }
        }));
        homeRoot.addView(pager);
        homeRoot.addView(bottomNav(TAB_HOME));

        // how many cells fit depends on the real height of the holder: wait for the first layout
        gridHolder.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                int h = b - t - v.getPaddingTop() - v.getPaddingBottom();
                int rows = Math.max(1, h / cellHeight());
                int np = rows * cols();
                if (np != perPage && h > 0) { perPage = np; gridDirty = true; v.post(new Runnable() { @Override public void run() { renderGrid(); } }); }
            }
        });
    }

    private final Lib.Listener libListener = new Lib.Listener() {
        @Override public void onLibraryChanged(boolean listChanged) {
            if (isFinishing() || isDestroyed()) return;
            if (libPage != null) libPage.onLibraryChanged(listChanged, !inSettings && mainTab == TAB_LIB && blocks == null);
            if (blocks != null && !inSettings) { if (listChanged) blocks.files.forget(); blocks.dataChanged(); }
        }
    };

    /** 长按一本书：和 Kindle 长按封面出来的那张菜单一个思路，只放我们真有的操作。 */
    void bookMenu(final Lib.Book b) {
        if (b.isStack()) { stackMenu(b); return; }
        final List<String> items = new ArrayList<String>();
        final List<Runnable> acts = new ArrayList<Runnable>();
        if (b.builtin()) { items.add("打开"); acts.add(new Runnable() { @Override public void run() { Lib.openBuiltin(HomeActivity.this, b); } }); }
        items.add("用 KOReader 打开"); acts.add(new Runnable() { @Override public void run() { Lib.openKoreader(HomeActivity.this, b); } });
        items.add(b.percent >= 100 ? "标为未读完" : "标为已读"); acts.add(new Runnable() { @Override public void run() { Lib.markDone(HomeActivity.this, b, b.percent < 100); } });
        // R61 / #459：没读完也能随时出一张阅读小票（读完票的模板，状态写“读到 N%”）
        items.add("生成阅读小票（截至今天）"); acts.add(new Runnable() { @Override public void run() {
            JournalActivity.openProgress(HomeActivity.this, b.path, b.title, b.author, b.lastRead > 0 || b.percent > 0 ? b.percent : -1); } });
        items.add("加入 / 移出书单…"); acts.add(new Runnable() { @Override public void run() { shelfPicker(b); } });
        // R39：丛书分卷归组（设置里关了归组就不出现）
        if (Lib.groupSeries) {
            final String sk = Lib.seriesOf(b);
            if (sk != null) {
                items.add(L.f("移出系列「{0}」", Lib.seriesName(sk))); acts.add(new Runnable() { @Override public void run() {
                    Lib.removeFromSeries(HomeActivity.this, b);
                    say(L.f("《{0}》已移出系列", b.title));
                } });
            }
            items.add("手动设系列…"); acts.add(new Runnable() { @Override public void run() { seriesDialog(b, sk); } });
        }
        if (Lib.canArchive(b)) { items.add("移到“已读完”文件夹"); acts.add(new Runnable() { @Override public void run() {   // 批 A：KOReader movetoarchive
            VeraToast.show(HomeActivity.this, Lib.archive(HomeActivity.this, b) != null ? "已移到 Books/已读完" : "移不了（权限或只读）");
        } }); }
        items.add("更换封面…"); acts.add(new Runnable() { @Override public void run() { coverMenu(b); } });
        // #425：只是不想在书库里看到（Kindle 自己的文件、别的应用放的文本……），文件和进度都不动；设置里能恢复
        items.add("不在书库显示"); acts.add(new Runnable() { @Override public void run() { hideFromLibrary(b); } });
        items.add("书籍信息"); acts.add(new Runnable() { @Override public void run() {
            new VeraDialog.Builder(HomeActivity.this).title(b.title)
                .message((b.author != null && b.author.length() > 0 ? "作者：" + b.author + "\n" : "") + "格式：" + b.ext()
                    + "\n大小：" + (b.size >= 1048576 ? (b.size * 10 / 1048576) / 10.0 + " MB" : Math.max(1, b.size / 1024) + " KB")
                    + "\n进度：" + (b.percent >= 100 ? "已读完" : b.lastRead > 0 ? b.percent + "%" : "未读")
                    + "\n位置：" + b.path)
                .positive("知道了", null).show();
        } });
        items.add("默认阅读器…"); acts.add(new Runnable() { @Override public void run() { readerDefaultDialog(); } });
        // R24：文件名是 123abc.epub、“下载 (3).mobi” 这种时，按书里写的书名改文件名（书里没有能用的书名、已经是这个名字、在 Kindle 书库里时不出现）
        final java.io.File renameTo = Lib.renameTarget(b);
        if (renameTo != null) {
            items.add("按书名重命名…"); acts.add(new Runnable() { @Override public void run() { renameByTitle(b, renameTo); } });
        }
        if (b.lastRead > 0 || b.percent > 0 || b.done || !b.hideRecent) {
            items.add("仅移除记录（保留文件）"); acts.add(new Runnable() { @Override public void run() {
                Lib.clearHistory(HomeActivity.this, b.path);
                VeraToast.show(HomeActivity.this, "已移除阅读记录（文件已保留）");
            } });
        }
        items.add("删除文件…"); acts.add(new Runnable() { @Override public void run() {
            // R30 / #407：这本书在阅读档案里有记录时，问要不要一起删（默认不删）
            final java.util.Set<String> rec = Journal.keysFor(HomeActivity.this, java.util.Collections.singletonList(b.path), java.util.Collections.singletonList(b.title));
            final boolean[] alsoLog = { false };
            if (rec.isEmpty()) {
                confirm("删除《" + b.title + "》？", "文件会从设备上删掉，不能恢复。", new Runnable() {
                    @Override public void run() { if (!Lib.delete(HomeActivity.this, b)) VeraToast.show(HomeActivity.this, "删不掉（权限或只读）"); }
                });
                return;
            }
            new VeraDialog.Builder(HomeActivity.this).title(L.f("删除《{0}》？", b.title))
                .message("文件会从设备上删掉，不能恢复。")
                .view(JournalActivity.forgetToggle(HomeActivity.this, alsoLog))
                .negative("取消", null)
                .positive("删除", new Runnable() { @Override public void run() {
                    if (!Lib.delete(HomeActivity.this, b)) { VeraToast.show(HomeActivity.this, "删不掉（权限或只读）"); return; }
                    if (alsoLog[0]) Journal.forgetBooks(HomeActivity.this, rec);
                } }).show();
        } });
        new VeraDialog.Builder(this).title(b.title).items(items.toArray(new String[0]), new VeraDialog.OnPick() {
            @Override public void onPick(int which) { acts.get(which).run(); }
        }).show();
    }

    /**
     * 更换封面：从图片选（VeraDroid/wallpaper、Pictures、Download……里的图，居中裁成书的比例、转灰度）、
     * 用书里第一张插图（EPUB / FB2）、恢复默认（书里自带的封面或文字封面）。存在 .vdhome/state（Covers），改名、重新扫描都不丢。
     */
    void coverMenu(final Lib.Book b) {
        final List<String> items = new ArrayList<String>();
        final List<Runnable> acts = new ArrayList<Runnable>();
        final Covers.Done done = new Covers.Done() { @Override public void done(String err) {
            if (isFinishing()) return;
            say(err != null ? err : "封面已更换");
        } };
        items.add("从图片选…"); acts.add(new Runnable() { @Override public void run() {
            pickImage(L.f("给《{0}》选一张封面", b.title), new PickFile() {
                @Override public void picked(File f) { Covers.setFromFile(HomeActivity.this, b.path, f, done); }
            });
        } });
        if (CoverPick.canIllustrate(b.file.getName())) {
            items.add("用书里第一张插图"); acts.add(new Runnable() { @Override public void run() { Covers.setFromIllustration(HomeActivity.this, b, done); } });
        }
        if (Covers.has(this, b.path)) {
            items.add("恢复默认封面"); acts.add(new Runnable() { @Override public void run() { Covers.clear(HomeActivity.this, b.path); say("已恢复默认封面"); } });
        }
        new VeraDialog.Builder(this).title("更换封面").items(items.toArray(new String[0]), new VeraDialog.OnPick() {
            @Override public void onPick(int which) { acts.get(which).run(); }
        }).negative("取消", null).show();
    }

    /** 确认框里写清楚改成什么名字；进度、书签、笔记、书单、阅读档案跟着走（Lib.rename）。 */
    private void renameByTitle(final Lib.Book b, final java.io.File to) {
        new VeraDialog.Builder(this).title("按书名重命名")
            .message(L.f("文件名会从\n{0}\n改成\n{1}\n\n阅读进度、书签、笔记和阅读档案会跟着这本书。", b.file.getName(), to.getName())
                + (KoSync.byFilename(this) ? "\n\n" + L.t("KOReader 那边按文件名认书，改名后它会当成另一本") : ""))
            .negative("取消", null)
            .positive("改名", new Runnable() { @Override public void run() {
                if (!b.file.isFile()) { VeraToast.show(HomeActivity.this, "找不到这本书的文件了"); return; }
                java.io.File t = to.exists() && !to.getName().equalsIgnoreCase(b.file.getName()) ? Lib.renameTarget(b) : to;   // 确认期间名字被占了：重新起
                if (t == null || Lib.rename(HomeActivity.this, b, t) == null) { VeraToast.show(HomeActivity.this, "改不了名（权限或只读）"); return; }
                VeraToast.show(HomeActivity.this, L.f("已改名为 {0}", t.getName()));
            } }).show();
    }

    /** 这本书在哪些书单里：点一个书单就加入 / 移出；最后一项新建书单（建好直接把这本书放进去）。 */
    void shelfPicker(final Lib.Book b) {
        final List<String> names = Lib.shelves(this);
        String[] items = new String[names.size() + 1];
        for (int i = 0; i < names.size(); i++) items[i] = (Lib.shelfBooks(this, names.get(i)).contains(b.path) ? "✓  " : "　  ") + names.get(i);
        items[names.size()] = "＋ 新建书单";
        new VeraDialog.Builder(this).title("《" + b.title + "》放进书单").items(items, new VeraDialog.OnPick() {
            @Override public void onPick(int which) {
                if (which < names.size()) {
                    String n = names.get(which);
                    boolean in = !Lib.shelfBooks(HomeActivity.this, n).contains(b.path);
                    Lib.setInShelf(HomeActivity.this, n, b.path, in);
                    VeraToast.show(HomeActivity.this, (in ? "已放进书单「" : "已移出书单「") + n + "」");
                    return;
                }
                newShelfDialog(b);
            }
        }).negative("关闭", null).show();
    }

    /** #425：长按“不在书库显示”：记进隐藏清单（一摞是各卷），书库、最近阅读里都不再出现。 */
    void hideFromLibrary(Lib.Book b) {
        Lib.hide(this, b);
        say(L.f("《{0}》不再在书库显示。要恢复：设置 › 已隐藏的书", b.title));
    }

    /** #425：设置里的“已隐藏的书”：点一本恢复它，或者全部恢复。 */
    void hiddenBooksDialog(final Runnable after) {
        final List<String> paths = Lib.hiddenPaths();
        if (paths.isEmpty()) { say("没有隐藏的书"); return; }
        String[] items = new String[paths.size()];
        for (int i = 0; i < items.length; i++) { String n = paths.get(i); items[i] = n.substring(n.lastIndexOf('/') + 1); }
        new VeraDialog.Builder(this).title(L.f("已隐藏的书（{0}）", String.valueOf(paths.size()))).message("点一本让它回到书库。")
            .items(items, new VeraDialog.OnPick() { @Override public void onPick(int which) {
                Lib.unhide(HomeActivity.this, paths.get(which));
                say("已恢复到书库");
                if (after != null) after.run();
            } })
            .negative("关闭", null)
            .positive("全部恢复", new Runnable() { @Override public void run() {
                Lib.unhideAll(HomeActivity.this);
                say("已全部恢复到书库");
                if (after != null) after.run();
            } }).show();
    }

    /**
     * #425：书库的“格式”多选：列出书库里实际有的格式（带本数），勾上的才显示；记住选择（Lib.setFormatsOff）。
     * 一个都不勾 = 全部显示（免得书库空了找不回来）。done 在保存后调（书库重画）。
     */
    void formatFilterDialog(final Runnable done) {
        final List<String[]> fmts = Lib.formats();
        if (fmts.isEmpty()) { say("书库里还没有书"); return; }
        final boolean[] on = new boolean[fmts.size()];
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < fmts.size(); i++) {
            final int at = i;
            on[i] = Lib.formatOn(fmts.get(i)[0]);
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(android.view.Gravity.CENTER_VERTICAL);
            r.setMinimumHeight(Ui.dp(this, 48));
            final Icons.IconView mark = new Icons.IconView(this, Icons.Kind.CHECK);
            mark.setVisibility(on[i] ? View.VISIBLE : View.INVISIBLE);
            final TextView t = Ui.text(this, L.f("{0}（{1} 本）", fmts.get(i)[0], fmts.get(i)[1]), 17, false);
            r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            r.addView(mark, new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
            r.setClickable(true);
            r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                on[at] = !on[at];
                mark.setVisibility(on[at] ? View.VISIBLE : View.INVISIBLE);
            } });
            Ui.fast(r);
            if (i > 0) box.addView(Ui.rule(this, Blocks.hairline(this), Color.BLACK));
            box.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        new VeraDialog.Builder(this).title("显示哪些格式").message("勾上的格式才在书库里显示。")
            .view(box)
            .negative("取消", null)
            .positive("确定", new Runnable() { @Override public void run() {
                List<String> off = new ArrayList<String>();
                for (int i = 0; i < on.length; i++) if (!on[i]) off.add(fmts.get(i)[0]);
                if (off.size() == on.length) { off.clear(); say("一种都没勾，书库显示全部格式"); }
                Lib.setFormatsOff(HomeActivity.this, off);
                if (done != null) done.run();
            } }).show();
    }

    /** R39：长按一摞：打开、继续读下一本没读完的、解散（各卷移出系列）。 */
    void stackMenu(final Lib.Book s) {
        final List<String> items = new ArrayList<String>();
        final List<Runnable> acts = new ArrayList<Runnable>();
        items.add("查看各卷"); acts.add(new Runnable() { @Override public void run() { openSeries(s); } });
        Lib.Book next = null;
        for (Lib.Book v : s.vols) if (v.percent < 100) { next = v; break; }
        if (next != null) {
            final Lib.Book n = next;
            items.add(L.f("读《{0}》", n.title)); acts.add(new Runnable() { @Override public void run() { Lib.open(HomeActivity.this, n); } });
        }
        items.add("不在书库显示"); acts.add(new Runnable() { @Override public void run() { hideFromLibrary(s); } });
        items.add("解散这一摞…"); acts.add(new Runnable() { @Override public void run() {
            confirm(L.f("解散「{0}」？", s.title), "这几本书都移出系列，在书架上分开放。书本身不动；以后可以长按书“手动设系列”放回去。", new Runnable() {
                @Override public void run() { for (Lib.Book v : s.vols) Lib.removeFromSeries(HomeActivity.this, v); }
            });
        } });
        new VeraDialog.Builder(this).title(s.title).items(items.toArray(new String[0]), new VeraDialog.OnPick() {
            @Override public void onPick(int which) { acts.get(which).run(); }
        }).negative("取消", null).show();
    }

    /** R39：手动设系列：系列名 + 第几卷（可空）；名字清空 = 恢复自动识别。 */
    void seriesDialog(final Lib.Book b, String curKey) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final android.widget.EditText name = Ui.editText(this);
        name.setSingleLine(true);
        name.setHint(L.t("系列名，比如：三体"));
        String cur = curKey != null ? Lib.seriesName(curKey) : "";
        if (cur.length() > 0) { name.setText(cur); name.setSelection(cur.length()); }
        box.addView(name);
        final android.widget.EditText no = Ui.editText(this);
        no.setSingleLine(true);
        no.setHint(L.t("第几卷（数字，可不填）"));
        no.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 10);
        box.addView(no, lp);
        new VeraDialog.Builder(this).title(L.f("《{0}》的系列", b.title)).view(box).negative("取消", null)
            .positive("确定", new Runnable() { @Override public void run() {
                String n = String.valueOf(name.getText()).trim();
                double idx = Series.num(String.valueOf(no.getText()));
                Lib.setSeries(HomeActivity.this, b, n, idx);
                say(n.length() == 0 ? "已恢复自动识别系列" : L.f("已放进系列「{0}」", n));
            } }).show();
    }

    void newShelfDialog(final Lib.Book b) {
        final android.widget.EditText in = Ui.editText(this);
        in.setSingleLine(true);
        in.setHint(L.t("书单名，比如：想读、科幻、工作"));
        new VeraDialog.Builder(this).title("新建书单").view(in).negative("取消", null)
            .positive("建立", new Runnable() { @Override public void run() {
                String n = String.valueOf(in.getText()).trim();
                if (!Lib.createShelf(HomeActivity.this, n)) { VeraToast.show(HomeActivity.this, n.length() == 0 ? "名字不能为空" : "已有同名书单或名字太长（最多 20 字）"); return; }
                if (b != null) Lib.setInShelf(HomeActivity.this, n, b.path, true);
                VeraToast.show(HomeActivity.this, b != null ? "已建立书单「" + n + "」并放进这本书" : "已建立书单「" + n + "」");
            } }).show();
    }

    private void readerDefaultDialog() {
        String cur = prefs.getString("reader_default", "builtin");
        new VeraDialog.Builder(this).title("默认阅读器")
            .items(new String[] { "VeraDroid 阅读器（直接打开）", "KOReader", "每次询问" }, new VeraDialog.OnPick() {
                @Override public void onPick(int which) {
                    prefs.edit().putString("reader_default", which == 0 ? "builtin" : which == 1 ? "koreader" : "ask").apply();
                }
            }).selected("koreader".equals(cur) ? 1 : "ask".equals(cur) ? 2 : 0).negative("取消", null).show();
    }

    /** 搜索用：名字里有这段字的应用。 */
    List<ResolveInfo> appsMatching(String q) {
        List<ResolveInfo> out = new ArrayList<ResolveInfo>();
        String s = q.toLowerCase(Locale.US);
        for (ResolveInfo ri : apps) if (labelFor(ri).toLowerCase(Locale.US).contains(s)) out.add(ri);
        return out;
    }

    /** 显示用的名字：用户改过的名字（长按 → 重命名）优先。 */
    String labelFor(ResolveInfo ri) {
        String pkg = ri.activityInfo.packageName;
        String own = prefs.getString("label_" + pkg, null);
        if (own != null && own.length() > 0) return own;
        String label = appLabels.get(pkg);
        return label == null ? String.valueOf(ri.loadLabel(pm)) : label;
    }

    private int loadedSort = -1;

    private int cols() { return Math.max(2, Math.min(5, prefs.getInt("cols", 3))); }
    private int iconPx() { return (int) (dp(84) * scale()); }
    private int cellHeight() { return iconPx() + (int) (dp(64) * scale()) + dp(12); }

    private boolean gridDirty;

    private void renderGrid() {
        if (gridHolder == null) return;
        // 每次都按现在的高度和密度重算一页放几个（#262 KV：从改了密度的应用回来，网格高度没变、不会再触发布局回调，
        // 一直按别的密度算出来的格子数分页，一页放得下也变成两页）
        { int h = gridHolder.getHeight() - gridHolder.getPaddingTop() - gridHolder.getPaddingBottom();
          if (h > 0) perPage = Math.max(1, h / cellHeight()) * cols(); }
        gridDirty = false;
        gridRenderedAt = System.currentTimeMillis();
        gridHolder.removeAllViews();
        // 主页只放已安装的应用；图书馆在底部导航里单独打开。
        java.util.List<ResolveInfo> items = new java.util.ArrayList<ResolveInfo>(apps);
        // store + stats tiles are always first. The Send-to-Kindle tile was only an instruction dialog
        // (Amazon delivers to the native Kindle library, not to VeraDroid), so it is gone.
        // 两个固定格子可以在 设置 → 应用与输入 里隐藏（群反馈 12-11）
        final boolean gStore = prefs.getBoolean("grid_store", true), gStats = prefs.getBoolean("grid_stats", true);
        final int fixed = (gStore ? 1 : 0) + (gStats ? 1 : 0);
        int total = items.size() + fixed;
        int pages = Math.max(1, (total + perPage - 1) / perPage);
        if (gridPage >= pages) gridPage = pages - 1;
        int c = cols(), from = gridPage * perPage, to = Math.min(total, from + perPage);
        LinearLayout row = null;
        for (int i = from; i < to; i++) {
            if ((i - from) % c == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                gridHolder.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cellHeight()));
            }
            if (i < fixed && gStore && i == 0) row.addView(storeCell(), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            else if (i < fixed) row.addView(statsCell(), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            else row.addView(cell(items.get(i - fixed)), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }
        if (row != null) for (int k = (to - from) % c; k != 0 && k < c; k++) row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        // 刚开机、用户数据还没解锁时系统只报得出桌面自己（directBootAware），这时说“还没有其他应用”是错的：解锁后会重新载入
        if (gridPage == 0 && otherApps().isEmpty() && userUnlocked()) {
            TextView empty = text("还没有其他应用，去软件商店装一个", 16, false);   // 第十轮：三段说明改一句话（商店就在上面第一格）
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(32), dp(24), dp(32), 0);
            gridHolder.addView(empty);
        }
        pager.setVisibility(pages > 1 ? View.VISIBLE : View.INVISIBLE);
        pageLabel.setText((gridPage + 1) + " / " + pages);
    }

    /** Pinned store tile: looks like an installed app, but is part of VeraHome. */
    private View storeCell() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(4), dp(10), dp(4), dp(8));
        c.addView(builtinIcon(IconPick.TILE_STORE, Icons.Kind.STORE), new LinearLayout.LayoutParams(iconPx(), iconPx()));
        TextView t = text("软件商店", 16, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(8), 0, 0);
        c.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(HomeActivity.this, StoreActivity.class));
                overridePendingTransition(0, 0);
            }
        });
        c.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { tileMenu(IconPick.TILE_STORE, "软件商店"); return true; } });
        return c;
    }

    /** 第十轮：自带的两格（商店、统计）画成和应用图标一样的样子——细线圆角方块，里面一个小一号的线条图标（以前是整格大粗图标）。 */
    private View builtinIcon(String key, Icons.Kind k) {
        // 长按换过图标的（内置线条图标 / 图片）画那张图，没换过照旧（IconPick.tileIcon）
        return IconPick.tileIcon(this, key, k, Math.max(dp(24), iconPx() * 2 / 5));
    }

    /** Local battery/reading stats; not an installed APK. */
    private View statsCell() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(4), dp(10), dp(4), dp(8));
        c.addView(builtinIcon(IconPick.TILE_STATS, Icons.Kind.CHART), new LinearLayout.LayoutParams(iconPx(), iconPx()));
        TextView t = text("统计", 16, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(8), 0, 0);
        c.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, StatsActivity.class)); overridePendingTransition(0, 0); }
        });
        c.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { tileMenu(IconPick.TILE_STATS, "统计"); return true; } });
        return c;
    }

    private View cell(final ResolveInfo ri) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(4), dp(10), dp(4), dp(8));
        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setImageDrawable(iconFor(ri));
        c.addView(icon, new LinearLayout.LayoutParams(iconPx(), iconPx()));
        TextView t = text(labelFor(ri), 16, false);   // 第十轮：应用名常规字重（以前粗体 17，一屏字都很黑）
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(8), 0, 0);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { launch(ri); } });
        c.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { appMenu(ri); return true; } });
        return c;
    }

    /** 图标样式：0 原样，1 黑白描框（灰度、缩进一圈、外面一个圆角黑框）。 */
    private int iconStyle() { return prefs.getInt("iconstyle", 0) == 1 ? 1 : 0; }
    private String iconCacheKey = "";
    /** 图标缓存的有效条件：图标大小、样式、主题（自定义图标）都没变。 */
    private String iconKey() { return iconPx() + "|" + iconStyle() + "|" + themeVer; }

    /** 网格里的图标：一张正好 iconPx 见方的位图，优先命中内存与磁盘缓存（Store.cache("icons")），避免退后台后翻页重复同步解码 APK。 */
    Drawable iconFor(ResolveInfo ri) {
        String pkg = ri.activityInfo.packageName;
        Drawable cached = iconCache.get(pkg);
        if (cached != null) return cached;
        Long u = pkgUpdated.get(pkg);
        long upd = u != null ? u : 0;
        if (upd == 0) {
            try {
                upd = pm.getPackageInfo(pkg, 0).lastUpdateTime;
                if (upd > 0) pkgUpdated.put(pkg, upd);
            } catch (Throwable ignored) { }
        }
        Drawable d = cachedIcon(ri, iconPx(), iconStyle(), upd, iconKey());
        iconCache.put(pkg, d);
        return d;
    }

    /**
     * 不碰缓存，后台线程也能调。自定义图标（主题目录 / VeraDroid/icons / 老的 Icons 目录）优先，只解到需要的大小；
     * 画到一张 size 见方的位图上，原图马上回收。
     */
    private Drawable loadIcon(ResolveInfo ri, int size, int style) {
        String pkg = ri.activityInfo.packageName;
        Bitmap custom = null;
        File f = Theme.iconFile(pkg);
        if (f != null) custom = Theme.decodeAtLeast(f, size);
        if (custom == null && pkg.equals(getPackageName())) return new android.graphics.drawable.BitmapDrawable(getResources(), IconPick.render(Icons.Kind.BOOK, size, Math.max(1f, size / 128f)));
        Drawable src;
        try { src = custom != null ? new android.graphics.drawable.BitmapDrawable(getResources(), custom) : ri.loadIcon(pm).mutate(); }
        catch (Throwable t) { src = new ColorDrawable(Color.TRANSPARENT); }
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(out);
        if (style == 1) {
            float sw = Math.max(2f, size / 40f);
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setColor(Color.WHITE);
            android.graphics.RectF r = new android.graphics.RectF(sw / 2, sw / 2, size - sw / 2, size - sw / 2);
            c.drawRoundRect(r, size * 0.2f, size * 0.2f, p);
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(sw);
            p.setColor(Color.BLACK);
            c.drawRoundRect(r, size * 0.2f, size * 0.2f, p);
            android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
            m.setSaturation(0);
            src.setColorFilter(new android.graphics.ColorMatrixColorFilter(m));
            int pad = Math.round(size * 0.18f);
            src.setBounds(pad, pad, size - pad, size - pad);
        } else src.setBounds(0, 0, size, size);
        src.draw(c);
        if (custom != null) custom.recycle();
        return new android.graphics.drawable.BitmapDrawable(getResources(), out);
    }

    private int reloadGen;
    private boolean reloadQueued, firstDrawn;

    /**
     * 方块风格开机第一次读应用列表：等主页第一帧画出来再开始。以前 onCreate 和 onResume 各起一个读取线程，
     * 而且图标从磁盘缓存读得快时，结果会赶在第一帧之前回来，首页还没画就要再换一次卡片；读取时对系统服务的一串跨进程调用
     * 也和窗口的第一次排版抢 system_server（单核机型上第一帧要多等几百毫秒）。经典风格的网格要等应用列表（holdFirstFrame），照旧马上读。
     */
    private void reloadAfterFirstDraw() {
        if (reloadGen > 0) return;   // 第一次读取已经开始了（还没回来）
        if (firstDrawn) { reload(); return; }
        if (reloadQueued) return;
        reloadQueued = true;
        Perf.whenAttached(page, new Runnable() { @Override public void run() {
            page.getViewTreeObserver().addOnDrawListener(new android.view.ViewTreeObserver.OnDrawListener() {
                private boolean done;
                @Override public void onDraw() {
                    if (done) return;
                    done = true;
                    final android.view.ViewTreeObserver.OnDrawListener self = this;
                    handler.post(new Runnable() { @Override public void run() {
                        try { page.getViewTreeObserver().removeOnDrawListener(self); } catch (Throwable ignored) { }
                        firstDrawn = true;
                        reloadQueued = false;
                        if (appsLoadedAt == 0) reload();
                    } });
                }
            });
        } });
    }

    /**
     * 后台读应用列表时用：做好的图标（已经按大小、样式画好的那张）存在缓存目录里，下次进程起来直接解这张小 PNG，
     * 不再每次开机都从每个 APK 里读资源、缩放、重画（单核机型上一个应用几十毫秒）。应用更新、图标设置或主题变了，文件名就变了。
     */
    private Drawable cachedIcon(ResolveInfo ri, int size, int style, long upd, String ik) {
        String pkg = ri.activityInfo.packageName;
        File dir = Store.cache("icons");
        String prefix = pkg + "-" + Integer.toHexString(ri.activityInfo.name.hashCode()) + "-";
        String name = prefix + Integer.toHexString((upd + "|" + size + "|" + style + "|" + ik).hashCode()) + ".png";
        File f = new File(dir, name);
        if (upd > 0 && f.isFile()) {
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inScaled = false;
                Bitmap bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                if (bm != null && bm.getWidth() == size) return new android.graphics.drawable.BitmapDrawable(getResources(), bm);
            } catch (Throwable ignored) { }
        }
        Drawable d = loadIcon(ri, size, style);
        if (upd > 0 && d instanceof android.graphics.drawable.BitmapDrawable) {
            File[] old = dir.listFiles();
            if (old != null) for (File x : old) if (x.getName().startsWith(prefix)) x.delete();
            File tmp = new File(dir, name + ".tmp");
            try {
                java.io.FileOutputStream out = new java.io.FileOutputStream(tmp);
                try { ((android.graphics.drawable.BitmapDrawable) d).getBitmap().compress(Bitmap.CompressFormat.PNG, 100, out); } finally { out.close(); }
                if (!tmp.renameTo(f)) tmp.delete();
            } catch (Throwable t) { tmp.delete(); }
        }
        return d;
    }

    /**
     * 重新读已装应用：查询、取名称 / 安装时间、排序、解码图标都在后台线程做，完了回主线程一次换掉列表再画网格。
     * 以前全在主线程：装了几十个应用时，回到主页 / 装卸应用都要卡一下。连着来几次时只用最后一次的结果。
     */
    private void reload() {
        final int gen = ++reloadGen;
        final int mode = prefs.getInt("sort", 0);
        final String self = getPackageName();
        final String ik = iconKey();
        final int size = iconPx(), style = iconStyle();
        new Thread(new Runnable() {
            @Override public void run() {
                Ui.lowPriority();
                final List<ResolveInfo> list = new ArrayList<ResolveInfo>();
                final Map<String, Long> inst = new HashMap<String, Long>();
                final Map<String, Long> updMap = new HashMap<String, Long>();
                final Map<String, String> labels = new HashMap<String, String>();
                final Map<String, Drawable> icons = new HashMap<String, Drawable>();
                try {
                    Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                    final java.util.Set<String> kidsAllow = Kids.on(HomeActivity.this) ? Kids.allowed(HomeActivity.this) : null;
                    for (ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
                        String pkg = ri.activityInfo.packageName;
                        if (self.equals(pkg)) continue;
                        if (kidsAllow != null && !kidsAllow.contains(pkg)) continue;   // 儿童模式：只列家长选的
                        // 系统“文件”选择器（更新时装的数据应用，给要选文件夹的应用用，#160）自带一个“下载”入口：桌面上不显示
                        // （群反馈 12-11：更新后桌面多了个格格不入的“下载”，卸掉它又会让选文件夹的应用打不开）
                        if ("com.android.documentsui".equals(pkg)) continue;
                        ApplicationInfo ai = ri.activityInfo.applicationInfo;
                        // system apps (Settings and the like) are not for this desktop; an updated system app stays visible
                        if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0 && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) continue;
                        list.add(ri);
                        try { labels.put(pkg, String.valueOf(ri.loadLabel(pm))); } catch (Throwable ignored) { }
                        long upd = 0;
                        try { android.content.pm.PackageInfo pi = pm.getPackageInfo(pkg, 0); inst.put(pkg, pi.firstInstallTime); upd = pi.lastUpdateTime; } catch (Exception ignored) { }
                        if (upd > 0) updMap.put(pkg, upd);
                        try { icons.put(pkg, cachedIcon(ri, size, style, upd, ik)); } catch (Throwable ignored) { }
                    }
                    // #738：本地书库在应用列表里也有一个图标，和微信读书这些放在一起（包名就是桌面自己，点开是书库）
                    if (kidsAllow == null && userUnlocked() && prefs.getBoolean(READER_ICON_KEY, true) && prefs.getBoolean("library", true)) {
                        ResolveInfo rd = pm.resolveActivity(new Intent(HomeActivity.this, BookshelfActivity.class), 0);
                        if (rd != null) {
                            list.add(rd);
                            labels.put(self, L.t("Vera 阅读"));
                            try { icons.put(self, loadIcon(rd, size, style)); } catch (Throwable ignored) { }
                        }
                    }
                    final Collator zh = Collator.getInstance(Locale.CHINA);
                    Collections.sort(list, new Comparator<ResolveInfo>() {
                        @Override public int compare(ResolveInfo a, ResolveInfo b) {
                            String pa = a.activityInfo.packageName, pb = b.activityInfo.packageName;
                            switch (mode) {
                            case 0: return Long.compare(prefs.getLong("t_" + pb, 0), prefs.getLong("t_" + pa, 0));
                            case 1: return Long.compare(prefs.getLong("t_" + pa, 0), prefs.getLong("t_" + pb, 0));
                            case 3: return pa.compareToIgnoreCase(pb);
                            case 4: return Long.compare(get(pb), get(pa));
                            default: {
                                String la = labels.get(pa), lb = labels.get(pb);
                                return zh.compare(la == null ? pa : la, lb == null ? pb : lb);
                            }
                            }
                        }
                        private long get(String p) { Long v = inst.get(p); return v == null ? 0 : v; }
                    });
                } catch (Throwable t) { android.util.Log.w("VeraHome", "reload: " + t); }
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (gen != reloadGen || isDestroyed()) return;
                        // 和屏幕上的一样（同样的应用、顺序、名字，图标也是同一套设置做的）就不重画：没有平白多出的一次刷新
                        boolean sameList = sameApps(list, labels) && ik.equals(appsIconKey);
                        boolean same = gridRenderedAt > 0 && ik.equals(iconCacheKey) && sameList;
                        // 方块风格的页面按 appsVersion 认“应用变了没有”：只有列表 / 顺序 / 名字 / 图标设置真变了才算新版本，
                        // 不然每读一次（开机、回到前台、装卸别的应用）首页和应用页都要整页重搭一次
                        if (!sameList) appsGen++;
                        appsIconKey = ik;
                        apps.clear(); apps.addAll(list);
                        installed.clear(); installed.putAll(inst);
                        pkgUpdated.clear(); pkgUpdated.putAll(updMap);
                        appLabels.clear(); appLabels.putAll(labels);
                        if (ik.equals(iconKey())) { iconCache.clear(); iconCache.putAll(icons); iconCacheKey = ik; }
                        appsLoadedAt = System.currentTimeMillis();
                        loadedSort = mode;
                        if (same) gridRenderedAt = appsLoadedAt; else renderGrid();
                        if (blocks != null) blocks.appsChanged();
                    }
                });
            }
        }, "home-reload").start();
    }

    private boolean sameApps(List<ResolveInfo> list, Map<String, String> labels) {
        if (list.size() != apps.size()) return false;
        for (int i = 0; i < list.size(); i++) {
            String a = list.get(i).activityInfo.packageName, b = apps.get(i).activityInfo.packageName;
            if (!a.equals(b) || !String.valueOf(labels.get(a)).equals(String.valueOf(appLabels.get(a)))) return false;
        }
        return true;
    }

    /**
     * 顶栏那一行小字：时间在左，Wi-Fi 和电量在右。只在换页面时和整分钟时更新——以前回到主页 0.8 秒后还要改一次
     *（里面有“可用内存”，每次都不一样），墨水屏上就是页面画完一秒多以后角上又刷一小块。
     */
    private void refreshStatus() {
        String name = prefs.getString("name", "VeraDroid");
        String clock = Ui.clock(this) + (name.length() > 0 ? "    " + name : "");
        Map<String, String> st = HostLink.status(this);
        StringBuilder sb = new StringBuilder();
        int wf = MiniLogic.wifiState(st.get("wifi"), st.get("lanip"));
        if (wf == MiniLogic.WIFI_OFF) sb.append(L.t("Wi-Fi 关")).append("   ");
        else if (wf == MiniLogic.WIFI_LINK) sb.append("Wi-Fi   ");
        else sb.append(L.t("Wi-Fi 未连")).append("   ");
        if (st.get("battery") != null) {
            if ("1".equals(st.get("charging"))) sb.append(L.t("充电中")).append(' ');
            sb.append(st.get("battery")).append("%");
        }
        String state = sb.toString();
        if (blocks != null) blocks.refreshStatus(Ui.clock(this), state);
        for (int i = 0; i < 2; i++) {
            String ck = Ui.clock(this);
            if (clockViews[i] != null && !ck.equals(String.valueOf(clockViews[i].getText()))) clockViews[i].setText(ck);
            if (nameViews[i] != null && !name.equals(String.valueOf(nameViews[i].getText()))) nameViews[i].setText(name);
            if (iconViews[i] != null) {
                int pct = -1;
                try { if (st.get("battery") != null) pct = Integer.parseInt(st.get("battery").trim()); } catch (Throwable ignored) { }
                iconViews[i].set(wf, pct, "1".equals(st.get("charging")));
            }
            if (stateViews[i] != null && !state.equals(String.valueOf(stateViews[i].getText()))) stateViews[i].setText(state);
        }
    }

    private void say(String s) { VeraToast.show(this, s); }

    /** 应用列表里的“Vera 阅读”（本地书库，#738）开关。 */
    static final String READER_ICON_KEY = "grid_reader";

    void launch(ResolveInfo ri) {
        if (getPackageName().equals(ri.activityInfo.packageName)) {   // “Vera 阅读”：就在桌面里，不走启动别的应用那一套
            prefs.edit().putLong("t_" + getPackageName(), System.currentTimeMillis()).apply();
            try { startActivity(new Intent(this, BookshelfActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)); overridePendingTransition(0, 0); }
            catch (Exception e) { say("启动失败：" + e.getMessage()); }
            return;
        }
        final long t0 = android.os.SystemClock.uptimeMillis();
        String pkg = ri.activityInfo.packageName;
        prefs.edit().putLong("t_" + pkg, System.currentTimeMillis()).apply();   // 不在点图标的那一下同步写盘
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        i.setClassName(pkg, ri.activityInfo.name);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            HostLink.cmd("appdirs " + pkg);
            if (AppProf.host()) {
                // 每个应用的显示设置（宿主 appprof.sh：用户的 / 内置推荐）在应用画第一帧之前换好；显示桥挡住纯色的启动窗口
                HostService.launchedPkg = pkg;
                AppProf.launching(pkg);
            } else {
                String spec = prefs.getString("appdisp_" + pkg, "");
                if (spec == null) spec = "";
                if (spec.length() > 0) HostLink.cmd("appdisp " + pkg + "|" + spec);
            }
            AppFont.forForeground(this, pkg, null);   // 启动前就换好字号，免得应用画完一遍再重排一遍
            startActivity(i);
            overridePendingTransition(0, 0);
            // 打开应用的第一段（docs/perf-launch.md）：按下 -> 点击处理 -> startActivity 返回。和 ActivityManager 的 START / Displayed 对着看
            long t1 = android.os.SystemClock.uptimeMillis(), down = Perf.start;
            android.util.Log.i("VeraPerf", "launch " + pkg + ": down->click " + (down > 0 && t0 >= down && t0 - down < 10000 ? (t0 - down) + " ms" : "?")
                + ", click->startActivity " + (t1 - t0) + " ms");
            // JNI/native apps can take a while to paint; ask the host for one
            // full GC16 after the launch so e-ink does not stay on the old screen.
            // 有宿主显示桥时不发（性能）：桥自己挡住加载中的纯色画面，应用第一帧真内容出来时整屏刷一次；1.5 秒这次全刷
            // 多半落在加载中，白闪一下还占住面板，把真正的第一帧往后推
            if (!AppProf.host()) handler.postDelayed(new Runnable() { @Override public void run() { HostLink.cmd("clear"); } }, 1500);
        } catch (Exception e) { say("启动失败：" + e.getMessage()); }
    }

    // ------------------------------------------------------------------ app menu (long press)

    /** 长按菜单的标题：应用名后面带上现在装着的版本号（#665：先后装过不同版本，长按看不出现在是哪一版）。经典和方块桌面都用。 */
    String menuTitle(ResolveInfo ri) {
        String name = labelFor(ri);
        try {
            String v = getPackageManager().getPackageInfo(ri.activityInfo.packageName, 0).versionName;
            if (v != null) v = v.trim();
            if (v != null && v.length() > 0 && v.length() <= 24) return name + "  " + v;
        } catch (Throwable ignored) { }
        return name;
    }

    void appMenu(final ResolveInfo ri) {
        final String pkg = ri.activityInfo.packageName;
        final String name = labelFor(ri);
        final List<String> items = new ArrayList<String>();
        final List<Runnable> acts = new ArrayList<Runnable>();
        items.add("打开"); acts.add(new Runnable() { @Override public void run() { launch(ri); } });
        // 更换图标：内置的墨水屏线条图标、从图片选（后台解码、裁方、转灰度），或者恢复默认（IconPick）
        items.add("更换图标…"); acts.add(new Runnable() { @Override public void run() {
            IconPick.menu(HomeActivity.this, pkg, name, new IconPick.Changed() { @Override public void changed() { iconChanged(pkg); } });
        } });
        items.add("重命名…"); acts.add(new Runnable() { @Override public void run() { renameDialog(ri); } });
        if (pkg.equals(getPackageName())) {   // “Vera 阅读”是桌面的一部分：没有停止、清数据、卸载，只能从列表里拿掉
            items.add("不在应用列表里显示"); acts.add(new Runnable() { @Override public void run() {
                prefs.edit().putBoolean(READER_ICON_KEY, false).apply();
                say("已拿掉。要放回来：设置 › 应用与输入 › 应用列表里显示“Vera 阅读”");
                reload();
            } });
            new VeraDialog.Builder(this).title(name).items(items.toArray(new String[0]), new VeraDialog.OnPick() {
                @Override public void onPick(int which) { acts.get(which).run(); }
            }).show();
            return;
        }
        items.add("应用优化"); acts.add(new Runnable() { @Override public void run() {
            Intent i = new Intent(HomeActivity.this, AppDisplayActivity.class); i.putExtra("pkg", pkg); i.putExtra("label", name); startActivity(i);
        } });
        if (Cleaner.userApp(this, pkg)) {
            final boolean kept = Cleaner.keepAlive(this, pkg);
            items.add(kept ? "保持后台：开（点一下关掉）" : "保持后台：关（点一下打开）"); acts.add(new Runnable() { @Override public void run() {
                Cleaner.setKeepAlive(HomeActivity.this, pkg, !kept);
                say(!kept ? "“" + name + "”会一直留在后台，不会被自动清理" : "“" + name + "”恢复按“后台保留应用”清理");
            } });
        }
        items.add("强制停止"); acts.add(new Runnable() { @Override public void run() { forceStop(pkg); say("已停止 " + name); } });
        items.add("清除缓存"); acts.add(new Runnable() { @Override public void run() { clearCache(pkg); say("已清除缓存"); } });
        items.add("清除数据…"); acts.add(new Runnable() { @Override public void run() {
            confirm("清除“" + name + "”的数据？", "账号登录状态、本地配置与缓存文件将被全部清空，恢复到初次安装时的状态。", new Runnable() {
                @Override public void run() { clearData(pkg); say("已清除数据"); }
            });
        } });
        items.add("卸载…"); acts.add(new Runnable() { @Override public void run() {
            confirm("卸载“" + name + "”？", "将移除该应用及其本地数据，操作不可撤销。", new Runnable() {
                @Override public void run() {
                    uninstall(pkg, name);
                }
            });
        } });
        new VeraDialog.Builder(this).title(menuTitle(ri)).items(items.toArray(new String[0]), new VeraDialog.OnPick() {
            @Override public void onPick(int which) { acts.get(which).run(); }
        }).show();
    }

    /** 桌面自带的固定格子（软件商店、统计）长按：更换图标。经典和方块桌面都用这一个。 */
    void tileMenu(String key, String label) {
        IconPick.menu(this, key, label, new IconPick.Changed() { @Override public void changed() {
            themeVer = Theme.version();
            if (blocks != null) blocks.tilesChanged();
            if (!inSettings && mainTab == TAB_HOME) renderGrid(); else gridRenderedAt = 0;
            HomeActivity.this.changed();   // 不能写 changed()：在这个匿名类里会调到自己，无限递归
        } });
    }

    /** IconPick 用：选一张图片。 */
    void pickImageFor(String title, PickFile cb) { pickImage(title, cb); }

    /** 一个应用的图标换了：只丢它这一个的缓存，同步重画当前这一页（一次刷新）。 */
    private void iconChanged(String pkg) {
        themeVer = Theme.version();
        iconCacheKey = iconKey();       // 别的应用的图标还能用
        iconCache.remove(pkg);
        SwitcherActivity.ICONS.remove(pkg);
        appsGen++; appsIconKey = iconCacheKey;
        if (blocks != null) { blocks.appsChanged(); blocks.tilesChanged(); }   // 菜单是另一个窗口：不等下一次点桌面，现在就换上
        if (!inSettings && mainTab == TAB_HOME) renderGrid(); else gridRenderedAt = 0;
        changed();
    }

    /** 改应用在桌面上显示的名字；留空就恢复原名。存在偏好 label_<包名>。 */
    private void renameDialog(final ResolveInfo ri) {
        final String pkg = ri.activityInfo.packageName;
        final EditText input = Ui.editText(this);
        input.setText(labelFor(ri));
        input.setSingleLine(true);
        input.setTextSize(20);
        input.setTypeface(Fonts.typeface(this));
        input.setBackground(Ui.frame(this, false));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        String orig = appLabels.get(pkg);
        new VeraDialog.Builder(this).title("重命名").message("最多 16 个字；留空恢复原来的名字" + (orig != null ? "（" + orig + "）" : "") + "。")
            .view(input).negative("取消", null)
            .positive("保存", new Runnable() {
                @Override public void run() {
                    String t = input.getText().toString().trim();
                    if (t.length() > 16) t = t.substring(0, 16);
                    if (t.length() == 0 || t.equals(appLabels.get(pkg))) prefs.edit().remove("label_" + pkg).apply();
                    else prefs.edit().putString("label_" + pkg, t).apply();
                    appsGen++;
                    if (blocks != null) blocks.appsChanged();
                    renderGrid();
                    changed();
                }
            }).show();
    }

    interface PickFile { void picked(File f); }

    /**
     * 选一张图片：在后台把常放图片的几个文件夹（VeraDroid/wallpaper、Pictures、Download、DCIM、Books、Kindle 的 documents……）
     * 找一遍，再弹一张列表（新的在前）。没有缩略图：几十张图片一张张解码太慢，墨水屏上也看不出多少。
     */
    private void pickImage(final String title, final PickFile cb) {
        new Thread(new Runnable() {
            @Override public void run() {
                final List<File> imgs = Theme.findImages();
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        if (imgs.isEmpty()) {
                            new VeraDialog.Builder(HomeActivity.this).title(title)
                                .message("没有找到图片。\n\n用传书网页的“主题”页上传，或者把 jpg / png 放进内部存储的 VeraDroid/wallpaper 文件夹、Kindle 的 documents 文件夹，再来选。")
                                .positive("知道了", null).show();
                            return;
                        }
                        String[] names = new String[imgs.size()];
                        for (int i = 0; i < names.length; i++) {
                            File f = imgs.get(i);
                            names[i] = f.getName() + "\n" + Theme.placeLabel(f) + " · " + Math.max(1, f.length() / 1024) + " KB";
                        }
                        new VeraDialog.Builder(HomeActivity.this).title(title).items(names, new VeraDialog.OnPick() {
                            @Override public void onPick(int which) { cb.picked(imgs.get(which)); }
                        }).negative("取消", null).show();
                    }
                });
            }
        }, "pick-image").start();
    }

    private boolean inAnySettings() {
        if (inSettings) return true;
        return blocks != null && Blocks.on(this) && blocks.current() >= 10 && blocks.current() != BlocksHome.S_LIBRARY;
    }

    private void pickWallpaper() {
        pickImage("选择壁纸", new PickFile() {
            @Override public void picked(File f) {
                say("正在处理壁纸…");
                // 复制、解码、缩放、转灰度都在后台；做完才重画设置页（多出“铺法 / 深浅 / 不用壁纸”几行）
                Theme.setWallpaper(HomeActivity.this, f, new Theme.Done() {
                    @Override public void done(String error) {
                        if (isFinishing()) return;
                        if (error != null) say(error);
                        else say("已更换桌面壁纸");
                        themeVer = Theme.version(); wallApplied = "";
                        if (inAnySettings()) { showSettings(); changed(); }
                        else if (blocks != null && Blocks.on(HomeActivity.this)) blocksWall(blocks.current());
                        else if (mainTab == TAB_HOME) applyWallpaper(true);
                    }
                });
            }
        });
    }

    /** VeraDroid 自己的白色对话框：不用 Android 的 Holo/原生关机提示。 */
    private void box(String title, String msg, String[] labels, final Runnable[] actions) {
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setStroke(2, Color.BLACK);
        bg.setCornerRadius(dp(6));
        box.setBackground(bg);
        box.setPadding(dp(24), dp(20), dp(24), dp(16));
        box.addView(text(title, 24, true));
        TextView m = text(msg, 17, false);
        m.setPadding(0, dp(10), 0, dp(18));
        box.addView(m);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.RIGHT);
        for (int i = 0; i < labels.length; i++) {
            final Runnable a = actions[i];
            Button b = Ui.button(this, labels[i], 18 * scale(), i == labels.length - 1, new View.OnClickListener() {
                @Override public void onClick(View v) { d.dismiss(); if (a != null) a.run(); }
            });
            row.addView(b);
        }
        box.addView(row);
        d.setContentView(box);
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.WHITE));
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.82), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setWindowAnimations(0);
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);   // 墨水屏不压暗背景
        }
    }

    private void confirm(String title, String msg, final Runnable yes) {
        box(title, msg, new String[] { "取消", "确定" }, new Runnable[] { null, yes });
    }

    /** 检查系统更新：先列出新版本的更新内容，用户选“更新”才开始（SysUpdate）。 */
    void fullUpdateDialog() { SysUpdate.check(this); }

    void fontDialog() {
        final java.util.List<Books.Font> fonts = Books.fonts();
        final String[] names = new String[fonts.size()];
        int selected = 0;
        String current = prefs.getString("system_font_path", null);
        for (int i = 0; i < fonts.size(); i++) {
            names[i] = fonts.get(i).name;
            if ((fonts.get(i).path == null && current == null) || (fonts.get(i).path != null && fonts.get(i).path.equals(current))) selected = i;
        }
        new VeraDialog.Builder(this)
            .title("系统字体")
            .items(names, new VeraDialog.OnPick() {
                @Override public void onPick(int which) {
                    Books.Font f = fonts.get(which);
                    if (f.path != null && !Fonts.validateRender(new java.io.File(f.path))) {
                        VeraToast.show(HomeActivity.this, Fonts.INVALID_FONT_MSG);
                        return;
                    }
                    prefs.edit().putString("system_font_path", f.path).putString("system_font_name", f.name)
                        .putString("reader_font_path", f.path).putString("reader_font_name", f.name).commit();
                    Store.prefs(HomeActivity.this, "reader").edit().putString("font", f.path).putString("fontName", f.name).commit();
                    say("系统字体已设为 " + f.name);
                    showSettings();
                    if (prefs.getBoolean("system_font_all", true)) systemFontAll(f.path);
                }
            })
            .selected(selected)
            .negative("取消", null)
            .show();
    }

    /**
     * 系统字体也给其他应用用（宿主的 SYSTEM_FONT：开机前把改过的 fonts.xml 和字体文件绑进系统，见 host 的 container.sh）。
     * path = null：其他应用回到原样字体。zygote 开机时预载字体，要重启 Android 才生效：和宿主现在用着的不一样就问一下。
     */
    private void systemFontAll(String path) {
        if (path != null && !Fonts.validateRender(new java.io.File(path))) {
            VeraToast.show(this, Fonts.INVALID_FONT_MSG);
            return;
        }
        HostLink.settings("SYSTEM_FONT=" + (path == null ? "default" : path) + "\n");
        String live = HostLink.kv(HostLink.KFB + "settings").get("SYSTEM_FONT_LIVE");
        if ((path == null ? "" : path).equals(live == null ? "" : live)) return;
        box("重启 Android", "需要重启 Android 才能让其他应用生效（约 1 分钟）。", new String[] { "稍后", "现在重启" },
            new Runnable[] { null, new Runnable() { @Override public void run() { RestartCover.restart(HomeActivity.this); } } });
    }

    /** One Wi-Fi switch instead of separate "open" and "close" actions. */
    private void wifiSwitch(LinearLayout list) {
        final int[] on = { HostLink.num(HostLink.kv(HostLink.CTL + "status"), "wifi", 1) };
        LinearLayout r = row(list, "Wi-Fi", "VeraDroid 通过宿主 Wi-Fi 联网；关闭后软件商店、OTA 和 SSH 都会断开。");
        Icons.Toggle.Listener wl = new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean value) {
                on[0] = value ? 1 : 0;
                HostLink.cmd("wifi " + on[0]);
                HostLink.cmd("status");
                say(value ? "Wi-Fi 已打开" : "Wi-Fi 已关闭");
            }
        };
        ((LinearLayout) r.getTag()).addView(bs ? new Blocks.Switch(this, on[0] == 1, wl) : new Icons.Toggle(this, on[0] == 1, wl));
        action(list, "Wi-Fi 网络", "列出在 Kindle 上保存过的 Wi-Fi，点一个就切换过去；“附近的网络”可以输入密码连接新网络。下拉面板里长按 Wi-Fi 磁贴也能打开。", "选择", new View.OnClickListener() {
            @Override public void onClick(View v) { WifiActivity.open(HomeActivity.this); }
        });
    }

    void textDialog(String title, String hint, final String key, String def, final int max) {
        final EditText input = Ui.editText(this);
        input.setText(prefs.getString(key, def));
        input.setSingleLine(true);
        input.setTextSize(20);
        input.setTypeface(Fonts.typeface(this));
        input.setBackground(Ui.frame(this, false));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        new VeraDialog.Builder(this).title(title).message(hint).view(input).negative("取消", null)
            .positive("保存", new Runnable() {
                @Override public void run() {
                    String t = input.getText().toString().trim();
                    if (t.length() > max) t = t.substring(0, max);
                    prefs.edit().putString(key, t).commit();
                    refreshStatus();
                    showSettings();
                }
            }).show();
    }

    // ------------------------------------------------------------------ 问题反馈 / 日志上传结果

    /** #495：桌面「我的」与设置首页快捷入口：一站式进入问题反馈、上传诊断日志或查看反馈进度。 */
    void feedbackAndLogDialog() {
        String[] items = { "提交问题反馈（附系统日志）", "仅上传系统日志", "查看我的反馈" };
        new VeraDialog.Builder(this).title("问题反馈 / 上传日志").items(items, new VeraDialog.OnPick() {
            @Override public void onPick(int which) {
                if (which == 0) feedbackDialog();
                else if (which == 1) {
                    watchUpload("日志已上传");
                    HostLink.cmd("diag-upload");
                    VeraToast.show(HomeActivity.this, "已开始上传日志…");
                } else MyFeedback.show(HomeActivity.this);
            }
        }).negative("取消", null).show();
    }

    /** 问题反馈：一段话 + 完整系统日志。文字先写到 ctl/feedback.txt，宿主的 feedback 命令把它放进诊断目录再一起上传。 */
    void feedbackDialog() {
        final EditText input = Ui.editText(this);
        input.setHint(L.t("例如：打开某本书以后翻页没有反应"));
        input.setHintTextColor(Color.BLACK);
        input.setTextColor(Color.BLACK);
        input.setMinLines(3);
        input.setMaxLines(5);
        input.setGravity(Gravity.TOP | Gravity.LEFT);
        input.setTextSize(18);
        input.setTypeface(Fonts.typeface(this));
        input.setBackground(Ui.frame(this, false));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        input.setFilters(new android.text.InputFilter[] { new android.text.InputFilter.LengthFilter(500) });
        // 附一张截图（反馈 #678 的建议）：半小时内用下拉面板截过图才问，默认不附，读者点一下才附
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final String shot = latestShot();
        final boolean[] attach = { false };
        final TextView shotRow = new TextView(this);
        shotRow.setTextSize(15);
        shotRow.setTextColor(Color.BLACK);
        shotRow.setTypeface(Fonts.typeface(this));
        shotRow.setPadding(dp(4), dp(12), dp(4), dp(4));
        if (shot != null) {
            // 不用 ☐ / ☑：桌面字体里这两个字都没有，显示成同一个缺字方块，勾没勾看不出来（走查 12-27 第六轮，逐像素相同）。
            // 两种状态各写一整句，附上时前面加 ✓（别的选择列表一直在用，字体里有）。
            final String mins = String.valueOf(FeedbackShot.minutesAgo(new File(FeedbackShot.DIR, shot).lastModified(), System.currentTimeMillis()));
            final String off = L.f("不附截图。点这里附上最近一张（{0} 分钟前截的）", mins);
            final String on = "✓  " + L.f("会附上最近一张截图（{0} 分钟前截的）。点这里取消", mins);
            shotRow.setText(off);
            shotRow.setClickable(true);
            shotRow.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { attach[0] = !attach[0]; shotRow.setText(attach[0] ? on : off); }
            });
        } else {
            shotRow.setText(L.t("想附截图：先在下拉面板点“截图”，半小时内回来提交"));
        }
        body.addView(shotRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new VeraDialog.Builder(this).title("问题反馈")
            .message("最多 500 字。提交后会保存并上传完整系统日志（可能包含打开过的网址和书名），这段话放在日志包里一起发出。")
            .view(body).negative("取消", null)
            .positive("提交", new Runnable() {
                @Override public void run() {
                    String t = input.getText().toString().trim();
                    if (t.length() == 0) { VeraToast.show(HomeActivity.this, "没有填写内容，未提交"); return; }
                    writeShotMarker(attach[0] ? shot : null);   // 先写（或清掉）截图记号，再写文字：宿主看到文字就开始收集
                    if (!writeFeedback(t)) { VeraToast.show(HomeActivity.this, "保存反馈失败，未提交"); return; }
                    watchUpload("反馈已提交");
                    HostLink.cmd("feedback");
                    VeraToast.show(HomeActivity.this, "正在收集日志并上传，大约一两分钟…");
                }
            }).show();
    }

    /** 半小时内截的最新一张截图的文件名；没有返回 null。 */
    private static String latestShot() {
        try {
            File[] fs = new File(FeedbackShot.DIR).listFiles();
            if (fs == null) return null;
            String[] names = new String[fs.length];
            long[] at = new long[fs.length];
            for (int i = 0; i < fs.length; i++) { names[i] = fs[i].isFile() ? fs[i].getName() : null; at[i] = fs[i].lastModified(); }
            return FeedbackShot.pick(names, at, System.currentTimeMillis(), FeedbackShot.MAX_AGE_MS);
        } catch (Throwable t) { return null; }
    }

    /**
     * 要附的截图文件名写进桌面自己的目录（home/feedback.shot）；name = null 是不附，把旧记号删掉。
     * 只写这个别的应用写不了的目录：ctl 谁都能写，不能让别的应用替读者“勾选”。写不了就当没勾。
     */
    private static void writeShotMarker(String name) {
        File home = new File(HostLink.KFB + "home");
        File f = new File(home, "feedback.shot");
        if (name == null || !FeedbackShot.ours(name) || !home.isDirectory() || !home.canWrite()) { f.delete(); return; }
        java.io.FileOutputStream o = null;
        File tmp = new File(home, "feedback.shot.tmp");
        try {
            o = new java.io.FileOutputStream(tmp);
            o.write((name + "\n").getBytes("UTF-8"));
            o.close(); o = null;
            if (!tmp.renameTo(f)) tmp.delete();
        } catch (Exception e) {
            tmp.delete();
        } finally { if (o != null) try { o.close(); } catch (Exception ignored) { } }
    }

    private static boolean writeFeedback(String text) {
        java.io.FileOutputStream o = null;
        File tmp = null;
        try {
            File home = new File(HostLink.KFB + "home");
            File dir = (home.isDirectory() && home.canWrite()) ? home : new File(HostLink.CTL);
            tmp = new File(dir, "feedback.tmp");
            o = new java.io.FileOutputStream(tmp);
            o.write((text + "\n").getBytes("UTF-8"));
            o.close(); o = null;
            if (tmp.renameTo(new File(dir, "feedback.txt"))) return true;
            tmp.delete();
            return false;
        } catch (Exception e) {
            if (tmp != null) tmp.delete();
            return false;
        } finally { if (o != null) try { o.close(); } catch (Exception ignored) { } }
    }

    private static final String UPLOAD_RESULT = "diag.upload.result";
    private CtlWatch.Listener uploadWatch;
    private String uploadTitle, uploadPending;
    private final Runnable uploadTimeout = new Runnable() {
        @Override public void run() { if (uploadWatch != null) uploadDone("ok=0\nerror=等了 6 分钟没有结果，可能没有网络"); }
    };

    /** 等宿主写出上传结果（inotify，不轮询），然后把编号或失败原因告诉用户。 */
    private void watchUpload(String okTitle) {
        stopUploadWatch();
        uploadTitle = okTitle;
        new File(HostLink.CTL + UPLOAD_RESULT).delete();
        uploadWatch = new CtlWatch.Listener() {
            @Override public void onCtl(String path) {
                if (!UPLOAD_RESULT.equals(path)) return;
                handler.post(new Runnable() { @Override public void run() { if (uploadWatch != null) uploadDone(null); } });
            }
        };
        CtlWatch.add(uploadWatch);
        handler.postDelayed(uploadTimeout, 360000);
    }

    private void stopUploadWatch() {
        handler.removeCallbacks(uploadTimeout);
        if (uploadWatch != null) { CtlWatch.remove(uploadWatch); uploadWatch = null; }
    }

    private void uploadDone(String forced) {
        stopUploadWatch();
        Map<String, String> m = new HashMap<String, String>();
        if (forced == null) m = HostLink.kv(HostLink.CTL + UPLOAD_RESULT);
        else for (String l : forced.split("\n")) { int eq = l.indexOf('='); if (eq > 0) m.put(l.substring(0, eq), l.substring(eq + 1)); }
        String id = m.get("id"), err = m.get("error");
        String fb = m.get("fb");
        if ("1".equals(m.get("ok")) && fb != null && m.get("fbkey") != null) {
            MyFeedback.remember(this, fb, m.get("fbkey"));
            uploadFbRef = fb;
            uploadPending = uploadTitle + "\n反馈编号：FB-" + fb + "\n开发者处理后，在 设置 › 我的反馈 里能看到进度；修好了桌面会提醒你。\n日志编号：" + id;
        } else if ("1".equals(m.get("ok")) && id != null) uploadPending = uploadTitle + "\n编号：" + id + "\n联系开发者时报这个编号，就能找到这次的日志。";
        else uploadPending = "上传失败\n" + (err == null || err.length() == 0 ? "没有拿到结果" : err) + "\n日志已保存在 Diagnostics 目录，联网后可以再试。";
        if (resumed) showUploadResult();
    }

    private String uploadFbRef;

    private void showUploadResult() {
        if (uploadPending == null || isFinishing()) return;
        int nl = uploadPending.indexOf('\n');
        String title = uploadPending.substring(0, nl), body = uploadPending.substring(nl + 1);
        uploadPending = null;
        String fb = uploadFbRef; uploadFbRef = null;
        VeraDialog.Builder b = new VeraDialog.Builder(this).title(title).message(body).positive("知道了", null);
        // 有反馈编号：给一个二维码，手机扫码打开官网反馈页补截图 / 录屏（Kindle 上不好传），机型、固件、版本号预填
        if (fb != null && fb.matches("[0-9]{1,9}")) {
            try {
                Map<String, String> st = HostLink.kv(HostLink.CTL + "status");
                String u = MyFeedback.base() + "/feedback?ref=FB-" + fb
                    + "&m=" + java.net.URLEncoder.encode(clean(st.get("hwmodel")), "UTF-8")
                    + "&fw=" + java.net.URLEncoder.encode(clean(st.get("kfw")), "UTF-8")
                    + "&v=" + java.net.URLEncoder.encode(clean(st.get("sysversion")), "UTF-8");
                android.graphics.Bitmap bm = QrGen.make(u, dp(200));
                if (bm != null) {
                    LinearLayout box = new LinearLayout(this);
                    box.setOrientation(LinearLayout.VERTICAL);
                    box.setGravity(Gravity.CENTER_HORIZONTAL);
                    TextView t = Ui.text(this, "想补充截图或录屏：用手机扫码，打开的反馈页已经填好机型和版本", 15, false);
                    t.setPadding(0, dp(4), 0, dp(8));
                    box.addView(t);
                    android.widget.ImageView iv = new android.widget.ImageView(this);
                    iv.setImageBitmap(bm);
                    box.addView(iv, new LinearLayout.LayoutParams(dp(200), dp(200)));
                    b.view(box);
                }
            } catch (Exception ignored) { }
        }
        b.show();
    }

    private static String clean(String v) { return v == null ? "" : v.replaceAll("[^0-9A-Za-z_. -]", ""); }

    /** 面板快捷按钮：点一下加入（按点的先后排序），再点一下拿掉；3 到 12 个，超过 6 个分两排（#733）。 */
    void quickDialog() {
        final boolean btOk = BluetoothActivity.supported();
        final boolean lightOk = LightOff.supported();   // #577：没有前光的机型不列“前光开关”
        final java.util.List<String> chosen = new java.util.ArrayList<String>();
        for (String s : prefs.getString("quick", Panel.QUICK_DEFAULT).split(",")) {
            String k = s.trim();
            if (k.length() > 0 && (btOk || !"bt".equals(k)) && (lightOk || !LightOff.ID.equals(k))) chosen.add(k);
        }
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final TextView[] rows = new TextView[Panel.QUICK_ID.length];
        final Runnable paint = new Runnable() {
            @Override public void run() {
                for (int i = 0; i < rows.length; i++) {
                    if (rows[i] == null) continue;
                    int at = chosen.indexOf(Panel.QUICK_ID[i]);
                    rows[i].setText((at >= 0 ? "［" + (at + 1) + "］ " : "［  ］ ") + L.t(Panel.QUICK_NAME[i]));   // 先翻名字再拼
                    rows[i].setTypeface(null, at >= 0 ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
                }
            }
        };
        for (int i = 0; i < rows.length; i++) {
            final String id = Panel.QUICK_ID[i];
            if (!btOk && "bt".equals(id)) continue;
            if (!lightOk && LightOff.ID.equals(id)) continue;
            TextView r = text("", 18, false);
            r.setPadding(dp(8), dp(9), dp(8), dp(9));
            r.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (chosen.contains(id)) chosen.remove(id);
                    else if (chosen.size() < Panel.QUICK_MAX) chosen.add(id);
                    else say("最多 12 个：先点掉一个");
                    paint.run();
                }
            });
            rows[i] = r;
            box.addView(r);
        }
        paint.run();
        new VeraDialog.Builder(this).title("面板快捷按钮").message("点一下加入（数字是顺序），再点一下拿掉。放 3 到 12 个，超过 6 个分成两排。").view(box)
            .negative("恢复默认", new Runnable() { @Override public void run() { prefs.edit().remove("quick").apply(); showSettings(); } })
            .positive("保存", new Runnable() {
                @Override public void run() {
                    if (chosen.size() < 3) { say("至少选 3 个"); return; }
                    StringBuilder sb = new StringBuilder();
                    for (String s : chosen) { if (sb.length() > 0) sb.append(","); sb.append(s); }
                    prefs.edit().putString("quick", sb.toString()).apply();
                    showSettings();
                }
            }).show();
    }

    private void titleDialog() {
        final EditText input = Ui.editText(this);
        input.setText(prefs.getString("name", "VeraDroid"));
        input.setSingleLine(true);
        input.setTextSize(20);
        input.setTypeface(Fonts.typeface(this));
        input.setBackground(Ui.frame(this, false));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        new VeraDialog.Builder(this)
            .title("桌面标题")
            .message("最多 24 个字；留空就不显示标题。")
            .view(input)
            .negative("取消", null)
            .positive("保存", new Runnable() {
                @Override public void run() {
                    String t = input.getText().toString().trim();
                    if (t.length() > 24) t = t.substring(0, 24);
                    prefs.edit().putString("name", t).commit();
                    refreshStatus();
                    if (blocks != null) blocks.invalidate(BlocksHome.HOME);
                    showSettings();
                }
            }).show();
    }

    /** 账号绑定入口（#367）：本地已绑定则直显已绑定状态与设备信息并后台校验云端；未绑定再进入绑定码输入。 */
    private void accountBindEntry() {
        if (Token.isBound(this)) {
            boundStatusDialog();
        } else {
            bindDialog();
        }
    }

    private void boundStatusDialog() {
        final String cachedUser = Token.boundUser(this);
        final String did = Update.deviceId(this);
        final String mod = Update.model(this);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        final TextView stateTv = Ui.text(this,
            cachedUser.length() > 0 ? "当前状态：已绑定（账号：" + cachedUser + "）" : "当前状态：已绑定",
            16, true);
        stateTv.setPadding(0, 0, 0, dp(6));
        box.addView(stateTv);

        TextView devTv = Ui.text(this, "设备 ID：" + did + "\n机型：" + mod, 14, false);
        devTv.setPadding(0, 0, 0, dp(8));
        box.addView(devTv);

        final TextView cloudTv = Ui.text(this, "正在校验云端绑定状态…", 13, false);
        cloudTv.setPadding(0, 0, 0, dp(10));
        box.addView(cloudTv);

        final android.app.Dialog[] dlgRef = { null };
        View unbindBtn = Ui.button(this, "解除本地绑定", 14, false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirm("解除本地绑定？", "将清除本机保存的绑定凭证，之后可重新绑定账号。", new Runnable() {
                    @Override public void run() {
                        Token.clear(HomeActivity.this);
                        if (dlgRef[0] != null) try { dlgRef[0].dismiss(); } catch (Throwable ignored) { }
                        say("已解除本机绑定");
                        showSettings();
                    }
                });
            }
        });
        box.addView(unbindBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dlgRef[0] = new VeraDialog.Builder(this)
            .title("已绑定账号")
            .view(box)
            .negative("重新绑定", new Runnable() {
                @Override public void run() { bindDialog(); }
            })
            .positive("知道了", null)
            .show();

        Update.verifyBindStatus(this, new Update.BindStatusResult() {
            @Override public void done(int state, String username) {
                if (isFinishing() || isDestroyed()) return;
                if (state == 1) {
                    String u = username != null ? username.trim() : "";
                    if (u.length() > 0) {
                        stateTv.setText(L.t("当前状态：已绑定（账号：" + u + "）"));
                        cloudTv.setText(L.t("云端状态：已确认绑定"));
                        if (!u.equals(cachedUser)) showSettings();
                    } else {
                        cloudTv.setText(L.t("云端状态：已确认绑定"));
                    }
                } else if (state == 0) {
                    stateTv.setText(L.t("当前状态：未绑定"));
                    cloudTv.setText(L.t("云端状态：未绑定（可能已在网页端解绑，可点下方“重新绑定”）"));
                    showSettings();
                } else {
                    cloudTv.setText(L.t("云端状态：暂无法连接服务器，以本机绑定状态为准"));
                }
            }
        });
    }

    private void bindDialog() {
        final EditText input = Ui.editText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setHint(L.t("6 位绑定码"));
        input.setSingleLine(true);
        input.setTextSize(22);
        input.setTypeface(Fonts.typeface(this));
        input.setBackground(Ui.frame(this, false));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        new VeraDialog.Builder(this)
            .title("绑定账号")
            .message("先在 veradroid.wenjin.jp 注册，登录后在“我的设备”生成绑定码。")
            .view(input)
            .negative("取消", null)
            .positive("绑定", new Runnable() {
                @Override public void run() {
                    final String code = input.getText().toString().trim();
                    if (!code.matches("\\d{6}")) { say("请输入 6 位数字"); return; }
                    Update.bind(HomeActivity.this, code, new Update.BindResult() {
                        @Override public void done(final boolean ok, String message) {
                            if (isFinishing() || isDestroyed()) {
                                VeraToast.show(getApplicationContext(), message);
                                return;
                            }
                            say(message);
                            new VeraDialog.Builder(HomeActivity.this)
                                .title(ok ? "绑定成功" : "绑定失败")
                                .message(message)
                                .positive("知道了", new Runnable() { @Override public void run() { if (ok) showSettings(); } })
                                .show();
                        }
                    });
                }
            }).show();
    }

    /** 电源菜单：返回 Kindle / 关闭安卓 / 重启 Kindle（#476）。 */
    void powerMenu() {
        new VeraDialog.Builder(this).title("电源")
            .items(new String[] { "返回 Kindle（冻结在后台）", "关闭安卓（完全退出）", "重启 Kindle（先停安卓再重启）" }, new VeraDialog.OnPick() {
                @Override public void onPick(int which) {
                    if (which == 0) exitToKindle();
                    else if (which == 1) HostLink.cmd("stop");
                    else confirm("重启 Kindle？", "将先安全停止安卓并卸载系统盘，然后重启整台 Kindle 设备。确定重启吗？", new Runnable() {
                        @Override public void run() { HostLink.cmd("reboot_kindle"); }
                    });
                }
            }).negative("取消", null).show();
    }

    // Package manager calls that are hidden from apps; this app is signed with the platform key, so they are allowed.
    private void forceStop(String pkg) {
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.class.getMethod("forceStopPackage", String.class).invoke(am, pkg);
        } catch (Throwable t) { say("失败：" + t); }
    }

    private void clearCache(String pkg) {
        try {
            Class<?> obs = Class.forName("android.content.pm.IPackageDataObserver");
            PackageManager.class.getMethod("deleteApplicationCacheFiles", String.class, obs).invoke(pm, pkg, null);
        } catch (Throwable t) { say("失败：" + t); }
    }

    private void clearData(String pkg) {
        try {
            Class<?> obs = Class.forName("android.content.pm.IPackageDataObserver");
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.class.getMethod("clearApplicationUserData", String.class, obs).invoke(am, pkg, null);
        } catch (Throwable t) { say("失败：" + t); }
    }

    private static boolean isPkgInstalled(Context c, String pkg) {
        try { c.getPackageManager().getPackageInfo(pkg, 0); return true; } catch (Exception e) { return false; }
    }

    private void uninstall(final String pkg, final String label) {
        // deletePackage() needs a privileged observer and silently fails with
        // null. The host runs pm uninstall as root instead.
        HostLink.init(this);
        final String display = (label != null && label.length() > 0) ? label : pkg;
        say("正在卸载 " + display + "…");
        final Context appCtx = getApplicationContext();
        final File res = new File(HostLink.CTL + "uninst." + pkg);
        final boolean hadOld = res.isFile();
        final long oldMod = hadOld ? res.lastModified() : 0L;
        final long oldLen = hadOld ? res.length() : -1L;
        final boolean initGone = !hadOld || res.delete();
        HostLink.cmd("uninstallapp " + pkg);
        new Thread(new Runnable() {
            @Override public void run() {
                boolean sawGone = initGone;
                long until = android.os.SystemClock.uptimeMillis() + 25000L;
                boolean ok = false;
                String failReason = "宿主未响应卸载请求，请重试或重启 VeraDroid";
                while (android.os.SystemClock.uptimeMillis() < until) {
                    try { Thread.sleep(500); } catch (InterruptedException e) { break; }
                    if (!isPkgInstalled(appCtx, pkg)) {
                        ok = true;
                        res.delete();
                        break;
                    }
                    if (!res.isFile()) {
                        sawGone = true;
                    } else if (sawGone || res.lastModified() != oldMod || res.length() != oldLen) {
                        String out = "";
                        java.io.BufferedReader r = null;
                        try {
                            r = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(res), "UTF-8"));
                            String line; StringBuilder sb = new StringBuilder();
                            while ((line = r.readLine()) != null) sb.append(line).append(' ');
                            out = sb.toString().trim();
                        } catch (Exception ignored) { }
                        finally { if (r != null) try { r.close(); } catch (Exception ignored) { } }
                        res.delete();
                        if (out.contains("Success") || !isPkgInstalled(appCtx, pkg)) {
                            ok = true;
                        } else {
                            failReason = out.length() == 0 ? "宿主未返回卸载结果" : out;
                        }
                        break;
                    }
                }
                if (!ok && !isPkgInstalled(appCtx, pkg)) ok = true;
                final String msg = ok ? ("已卸载 " + display) : ("卸载失败：" + failReason);
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) { VeraToast.show(appCtx, msg); return; }
                        say(msg);
                        reload();
                    }
                });
            }
        }, "uninstall-wait").start();
    }

    // ------------------------------------------------------------------ settings (Kindle 式：一页分类，每类一个子页面)

    /** 分类。tab = -1 是分类列表，0..N-1 是各个子页面。 */
    // 设置分类：经典和方块两种风格用同一套名字（名字 + 一行“A · B · C”说明），见 BlocksHome 的设置首页
    // 九类（群反馈 12-11 / #210：按“看什么、在哪改”分，经典和方块是同一份，一个菜单里能找到全部选项）
    static final int CAT_DISPLAY = 0, CAT_DESK = 1, CAT_NET = 2, CAT_XFER = 3, CAT_POWER = 4, CAT_GESTURE = 5, CAT_APPS = 6, CAT_SYS = 7, CAT_ABOUT = 8;
    static final String[] CATS = { "显示与阅读", "桌面与外观", "网络与连接", "文件与传书", "电源与休眠", "手势与导航", "应用与输入", "系统", "我的设备" };
    static final String[] CAT_HINT = { "字体 · 字号 · 刷新 · 翻页动画 · 对比度", "应用网格 · 壁纸 · 图标 · 状态栏 · 下拉面板", "Wi-Fi · 蓝牙翻页器 · DNS",
        "手机 / 电脑浏览器传书 · 装应用 · 管文件", "屏保 · 锁屏密码 · 回到 Kindle · 重启", "边缘滑动 · 双指手势 · 四角长按 · 导航键",
        "软件商店 · 后台应用 · 输入法", "账号 · 系统更新 · 存储空间 · 时间 · 日志 · 恢复", "版本 · 内存 · 阅读档案 · 使用统计 · 问题反馈" };
    static final Icons.Kind[] CAT_ICON = { Icons.Kind.EYE, Icons.Kind.GRID, Icons.Kind.WIFI, Icons.Kind.UPLOAD, Icons.Kind.POWER, Icons.Kind.SWIPE,
        Icons.Kind.STORE, Icons.Kind.SLIDERS, Icons.Kind.DEVICE };
    static String catHint(int t) { return t == CAT_NET && !BluetoothActivity.supported() ? "Wi-Fi · 已保存的网络 · DNS" : CAT_HINT[t]; }

    // ===== 设置搜索（S1）：row() 顺手登记每一项（分类、栏目、名字、说明），搜索时把各类都在不显示的列表里搭一遍收集起来 =====
    private ArrayList<String[]> sIndex;
    private String sSection;
    /** 常见的不同说法：搜其中一个，同组的词都算 */
    private static final String[][] SEARCH_ALIAS = {
        { "字号", "字体大小", "文字大小", "字太小", "字太大", "字大", "字小" },
        { "休眠", "睡眠", "屏保", "待机", "锁屏", "自动关屏" },
        { "亮度", "背光", "前光", "灯光", "色温", "调光", "暖光", "夜间", "护眼" },
        { "wi-fi", "wifi", "无线", "网络", "wlan", "联网" },
        { "家庭书库", "calibre", "opds", "nas", "书库", "kavita", "komga" },
        { "蓝牙", "翻页器", "遥控" },
        { "残影", "刷新", "闪屏", "全刷", "鬼影" },
        { "翻页", "翻页键", "实体翻页键", "翻转实体翻页键", "翻转", "对调", "音量键", "按键" },
        { "翻页动画", "翻页动画方向", "动画方向", "滑动方向", "动画", "一律向上", "一律向下", "跟随点击" },
        { "微信读书", "微信读书卡片", "weread", "卡片", "划线", "首页卡片" },
        { "更新", "检查更新", "系统更新", "升级", "版本", "通道", "回退" },
        { "反馈", "问题反馈", "日志", "上传日志", "诊断", "报错" },
        { "时间", "时钟", "日期", "时区" },
        { "电量", "电池", "耗电", "省电" },
        { "横屏", "旋转", "方向", "竖屏" },
        { "输入法", "键盘", "打字" },
        { "开机直启", "直启", "开机启动", "开机自启", "自启动", "自启", "开机进入", "跳过书库", "原生 kindle" },
        // 群日报 12-23：Kindle 书库里 VeraDroid 的入口变成在读的书的封面，想保持原图标，搜“封面 / 图标”要能找到那个开关
        { "书库显示正在读的书", "封面", "入口图标", "启动图标", "原图标", "书库图标", "入口封面", "在读封面" },
        { "字体", "宋体", "黑体", "楷体" },
        { "手势", "长按", "滑动", "四角" },
        { "壁纸", "背景", "主题", "风格" },
        { "传书", "传输", "上传", "电脑" },
        { "语言", "language", "言語", "界面语言", "系统语言", "英文", "英语", "english", "日文", "日语", "日本語", "简体中文" },
        { "单手", "单手模式", "单手操作", "左手", "右手", "够不着" },   // #412：搜“单手操作”“左手”也能到 桌面与外观 › 单手模式
    };

    private ArrayList<String[]> settingsIndex() {
        ArrayList<String[]> out = new ArrayList<String[]>();
        Map<String, String> host = HostLink.kv(HostLink.KFB + "settings");
        int keepTab = tab; boolean keepBs = bs; LinearLayout keepG = bGroup;
        sIndex = out;
        try {
            for (int t = 0; t < CAT_COUNT; t++) {
                tab = t; sSection = null; bs = false; bGroup = null;
                try { fillSettings(new LinearLayout(this), host); } catch (Throwable e) { android.util.Log.w("VeraHome", "settings index " + t, e); }
            }
        } finally { sIndex = null; sSection = null; tab = keepTab; bs = keepBs; bGroup = keepG; }
        return out;
    }

    void settingsSearch(String last) {
        if (Kids.on(this) && !Kids.passing(this)) { KidsActivity.openGate(this); return; }   // 儿童模式：搜索结果会直接进设置
        final EditText et = Ui.editText(this);
        et.setSingleLine(true);
        et.setTextSize(20);
        et.setHint(L.t("比如 字号、休眠、Wi-Fi"));
        et.setText(last);
        et.setSelection(et.getText().length());
        et.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        final VeraDialog.Builder b = new VeraDialog.Builder(this).title("搜索设置").view(et).negative("取消", null);
        b.positive("搜索", new Runnable() { @Override public void run() { settingsSearchRun(String.valueOf(et.getText()).trim()); } });
        b.show();
        // 2.0.199 走查：搜索框打开后键盘不自己出来，要再点一下输入框。带输入框的对话框默认不弹键盘（多数是改名之类，先看再改），
        // 搜索框打开就是为了打字：窗口拿到焦点以后主动要一次键盘
        et.requestFocus();
        et.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null && et.isAttachedToWindow()) { et.requestFocus(); imm.showSoftInput(et, 0); }
                } catch (Throwable ignored) { }
            }
        }, 350);
    }

    private static boolean hasAny(String hay, List<String> terms) {
        for (String t : terms) if (hay.contains(t)) return true;
        return false;
    }

    private void settingsSearchRun(final String q) {
        if (q.length() == 0) return;
        String ql = q.toLowerCase(Locale.ROOT);
        List<String> terms = new ArrayList<String>();
        terms.add(ql);
        for (String[] g : SEARCH_ALIAS) {
            boolean in = false;
            for (String w : g) if (ql.contains(w) || w.contains(ql) && ql.length() >= 2) in = true;
            if (in) for (String w : g) if (!terms.contains(w)) terms.add(w);
        }
        ArrayList<String[]> idx = settingsIndex();
        // 先名字里有的，再栏目 / 说明里有的；同一类里同名的只留一个
        final ArrayList<String[]> hit = new ArrayList<String[]>();
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        for (int pass = 0; pass < 2; pass++) {
            for (String[] e : idx) {
                String key = e[0] + "|" + e[2];
                if (seen.contains(key)) continue;
                String hay = pass == 0 ? e[2]
                    : (e[1] + " " + e[3] + " " + catName(Integer.parseInt(e[0])));
                // 英文 / 日文界面：中文原文和译文都能搜到（索引里存的是中文原文，界面上看到的是译文）
                if (!L.zh()) hay = hay + " " + (pass == 0 ? L.t(e[2])
                    : L.t(e[1]) + " " + L.t(e[3]) + " " + L.t(catName(Integer.parseInt(e[0]))));
                hay = hay.toLowerCase(Locale.ROOT);
                if (hasAny(hay, terms)) { hit.add(e); seen.add(key); }
            }
        }
        if (hit.isEmpty()) {
            new VeraDialog.Builder(this).title("搜索设置").message("没有找到和“" + q + "”有关的设置。换个说法试试，比如“字号”“休眠”“刷新”。")
                .negative("关闭", null).positive("重新搜索", new Runnable() { @Override public void run() { settingsSearch(q); } }).show();
            return;
        }
        int n = Math.min(hit.size(), 40);
        String[] labels = new String[n];
        for (int i = 0; i < n; i++) {
            String[] e = hit.get(i);
            if (BlocksHome.LANG_TITLE.equals(e[2])) {   // 名字里本来就有“ · ”，拼起来整句查不到译文，先各自翻好
                labels[i] = L.t(e[2]) + "  ·  " + (Blocks.on(this) ? L.t("我的") + " › " + L.t("模式") : L.t(catName(CAT_SYS)));
                continue;
            }
            // 名字、分类、栏目各自翻：先拼再翻会被“回到 {0}”这类句式抢走（走查 2.0.202：“Roll back to Kindle 的方式”）
            labels[i] = L.t(e[2]) + "  ·  " + L.t(catName(Integer.parseInt(e[0]))) + (e[1].length() > 0 ? " › " + L.t(e[1]) : "");
        }
        new VeraDialog.Builder(this).title("“" + q + "”的结果（" + hit.size() + "）").items(labels, new VeraDialog.OnPick() {
            @Override public void onPick(int i) { String[] e = hit.get(i);
                if (BlocksHome.LANG_TITLE.equals(e[2])) { BlocksHome.langDialog(HomeActivity.this); return; }   // 两种风格里位置不同，直接打开选择框
                settingsJump(Integer.parseInt(e[0]), e[2]); }
        }).negative("重新搜索", new Runnable() { @Override public void run() { settingsSearch(q); } }).show();
    }

    private void settingsJump(int t, final String title) {
        openSettingsCat(t);
        handler.postDelayed(new Runnable() { @Override public void run() { locateRow(L.t(title), 0); } }, 250);   // 索引里是中文原文，界面上是译文
    }

    private static TextView findVisibleText(View v, String s) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof TextView && !(v instanceof EditText) && s.contentEquals(((TextView) v).getText())) return (TextView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { TextView r = findVisibleText(g.getChildAt(i), s); if (r != null) return r; }
        }
        return null;
    }

    /** 找到那一行：翻到它所在的那一页（不分页的容器是滚到它、上面留一点），加一圈粗框标出来，3 秒后去掉 */
    private void locateRow(final String title, final int tries) {
        if (isFinishing()) return;
        TextView tv = findVisibleText(getWindow().getDecorView(), title);
        if (tv == null || tv.getHeight() == 0) {
            if (tries < 10) handler.postDelayed(new Runnable() { @Override public void run() { locateRow(title, tries + 1); } }, 200);
            return;
        }
        ScrollView sv = null;
        for (android.view.ViewParent p = tv.getParent(); p != null; p = p.getParent()) if (p instanceof ScrollView) { sv = (ScrollView) p; break; }
        final View row = tv.getParent() instanceof View && tv.getParent().getParent() instanceof View ? (View) tv.getParent().getParent() : tv;
        if (sv != null && sv.getChildCount() > 0) {
            int y = 0;
            for (View v = row; v != null && v != sv.getChildAt(0); v = v.getParent() instanceof View ? (View) v.getParent() : null) y += v.getTop();
            // 分页的容器：翻到那一行所在的页（停的位置和手动翻过去一样），不直接滚
            if (sv instanceof PageScrollView) ((PageScrollView) sv).showY(y);
            else sv.scrollTo(0, Math.max(0, y - dp(24)));
        }
        final GradientDrawable frame = new GradientDrawable();
        frame.setStroke(dp(3), Color.BLACK);
        // 框画在行的外面一圈：行的左边没有留白，字贴着行的左边，框线直接当行的背景会盖住窄的首字母
        // （“Interface style”看着是“nterface style”，2.0.204 走查）。分页容器自己把框画在内容上面，往左右各扩出去一点（页边的留白里）。
        // 不用 ViewOverlay：这套系统是软件绘制，不带背景的容器不画浮层（上机连拍确认过，框根本不出来）。
        if (sv instanceof PageScrollView && sv.getChildCount() > 0) {
            final PageScrollView ps = (PageScrollView) sv;
            View host = sv.getChildAt(0);
            int x = host.getLeft(), y = host.getTop();
            for (View v = row; v != null && v != host; v = v.getParent() instanceof View ? (View) v.getParent() : null) { x += v.getLeft(); y += v.getTop(); }
            int out = dp(FRAME_OUT);
            frame.setColor(Color.TRANSPARENT);
            frame.setBounds(Math.max(0, x - out), y, Math.min(sv.getWidth(), x + row.getWidth() + out), y + row.getHeight());
            // 3 秒从框真正画出来那一帧起算：以前从设上去就算，翻页、排版、整页刷新先用掉近 1 秒，屏上只看得到 2 秒左右
            ps.setMark(frame, new Runnable() { @Override public void run() {
                handler.postDelayed(new Runnable() { @Override public void run() { if (ps.mark() == frame) ps.setMark(null); } }, MARK_MS);
            } });
            return;
        }
        final Drawable old = row.getBackground();
        frame.setColor(Color.WHITE);
        row.setBackground(frame);
        handler.postDelayed(new Runnable() { @Override public void run() { row.setBackground(old); } }, 3000);
    }
    /** 高亮框比那一行左右各宽出多少（dp）：线宽 3，字离框线还有 7 */
    private static final int FRAME_OUT = 10;
    /** 搜索跳转的高亮框在屏上停多久。 */
    private static final int MARK_MS = 3000;

    private void section(LinearLayout list, String title) {
        sSection = title;
        if (bs) { bGroup = bNewGroup(list, title); bGroup.getChildAt(0).setTag(HEADER_TAG); return; }
        TextView h = text(title, 14, false);
        Blocks.label(h);   // 栏目头：字距小字常规 + 细线（以前粗体 + 2 像素粗线）
        h.setPadding(dp(2), dp(24), 0, dp(8));
        h.setTag("grouphead");   // 翻页时跟着下面第一行走，不一个人留在页底（PageScrollView）
        list.addView(h);
        list.addView(Ui.rule(this, 1, Color.BLACK));
    }

    /** 别的页面（经典书库的空状态……）直接打开设置里的某一类 */
    void openCat(int cat) { openSettingsCat(cat); }

    private void openSettingsCat(int cat) {
        if (Kids.on(this) && !Kids.passing(this)) { KidsActivity.openGate(this); return; }
        tab = cat;
        if (Blocks.on(this)) {
            if (blocks == null) { blocks = new BlocksHome(this); blocks.ownStatus(StatusBarService.hideOnSubPage(this)); if (!standalone) BlocksCards.startListening(this); }   // 开着全局状态栏时方块首页自己那一行一开始就藏起来（#252：从经典切过来两条叠在一起）
            blocks.openCat(cat);
            showBlocks(blocks.current());
        } else {
            showSettings();
        }
    }

    /** 主页 / 书库有自己的顶部信息，藏掉全局状态栏；设置各页（经典的设置、方块的设置页）在用户开着状态栏时照常显示（#151 #182）。 */
    /**
     * 状态栏统一（#205）：用户开着“状态栏”时，桌面所有页面（主页、书库、设置各页）都显示全局状态栏，桌面自己画的那一行
     * 小字（经典的时间 / Wi-Fi / 电量，方块的名字 / 时间 / 电量）藏起来——到处都是同一条；关着时只有桌面自己那一行。
     */
    private final View[] statusRows = new View[2];
    void syncBar() {
        boolean barOn = !StatusBarService.hideOnSubPage(this);
        StatusBarService.suppress(this, !barOn);
        StatusBarService.refresh(this);
        for (View r : statusRows) if (r != null) { int v = barOn ? View.GONE : View.VISIBLE; if (r.getVisibility() != v) r.setVisibility(v); }
        if (blocks != null) blocks.ownStatus(!barOn);
    }

    /** 一棵控件树里的第一个翻页容器（没有就是 null）。 */
    static PageScrollView findPager(View v) {
        if (v instanceof PageScrollView) return (PageScrollView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { PageScrollView p = findPager(g.getChildAt(i)); if (p != null) return p; }
        }
        return null;
    }

    private void showSettings() {
        if (tab >= CATS.length || tab < -1) tab = -1;
        // 方块风格：经典设置的各类都是方块的设置页（BlocksHome 里的 S_CATS 一组）。这里的“重画设置页”就是重画当前那一页。
        if (blocks != null && Blocks.on(this)) {
            int cur = blocks.current();
            if (cur >= 10 && cur != BlocksHome.S_LIBRARY) showBlocks(cur);
            else { blocks.openCat(tab); showBlocks(blocks.current()); }
            return;
        }
        Perf.measure(page, tab < 0 ? "settings" : "settings page " + tab);
        inSettings = true;
        prefs.edit().putInt("last_settings_tab", tab).apply();
        handler.removeCallbacks(prebuild);
        handler.removeCallbacks(xferTick);
        applyWallpaper(false);
        showOnly(settingsView(tab));
        syncXferTick();
        syncBar();
    }

    /**
     * 主页、书库和设置各页的控件树都挂在 page 下面，只切换哪个可见：不拆下再挂上（那样每次都要重新挂到窗口、
     * 整棵树重新量一遍）。重搭过的旧树从 page 上拿掉。
     */
    private void showOnly(View v) {
        if (v.getParent() != page) {
            if (v.getParent() != null) ((ViewGroup) v.getParent()).removeView(v);
            page.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        for (int i = page.getChildCount() - 1; i >= 0; i--) {
            View c = page.getChildAt(i);
            if (c == v) { if (c.getVisibility() != View.VISIBLE) c.setVisibility(View.VISIBLE); continue; }
            boolean live = c == homeRoot || (libPage != null && c == libPage.root()) || (blocks != null && c == blocks.root());
            for (View sv : settingsViews) if (c == sv) live = true;
            if (!live) page.removeViewAt(i);
            else if (c.getVisibility() != View.GONE) c.setVisibility(View.GONE);
        }
    }

    /**
     * 设置每一页的控件树缓存起来（下标 = tab + 1）：内容取决于宿主设置 / 状态文件和本应用的偏好，这些没变就直接换上去，
     * 变了（或者是“关于”页：显示可用内存）才重搭。主页闲下来时会把分类列表和各子页面先搭好（prebuild），
     * 所以点进任何一页都只是“换一棵树 + 画一次”。
     */
    private final View[] settingsViews = new View[CATS.length + 1];
    private final String[] settingsSigs = new String[CATS.length + 1];

    private View settingsView(int t) {
        String sig = settingsSig();
        if (t != CAT_ABOUT && settingsViews[t + 1] != null && sig.equals(settingsSigs[t + 1])) return settingsViews[t + 1];
        int keep = tab;
        tab = t;
        LinearLayout sroot = new LinearLayout(this);
        sroot.setOrientation(LinearLayout.VERTICAL);
        buildSettings(sroot);
        tab = keep;
        settingsViews[t + 1] = sroot;
        settingsSigs[t + 1] = sig;
        return sroot;
    }

    String settingsSig() {
        StringBuilder sb = new StringBuilder();
        // 状态文件里设置页只用到 Wi-Fi 开关（电量之类每次都在变，算进来缓存就永远用不上）
        sb.append(new java.util.TreeMap<String, String>(HostLink.kv(HostLink.KFB + "settings"))).append('|')
          .append(HostLink.kv(HostLink.CTL + "status").get("wifi")).append('|').append(SysUpdate.mode()).append('|');
        for (Map.Entry<String, ?> e : new java.util.TreeMap<String, Object>(prefs.getAll()).entrySet()) {
            String k = e.getKey();
            // 和设置页显示无关、又经常变的键：应用最近打开时间、检查更新的时间、每应用显示 / 字号、收件箱同步、书库的排序筛选
            if (k.startsWith("t_") || k.startsWith("update_") || k.startsWith("appdisp_") || k.startsWith("appfont_")
                || k.startsWith("font_") || k.startsWith("inbox") || k.startsWith("lib_") || k.startsWith("label_")
                || k.equals("reader_default") || k.equals("last_settings_tab") || k.equals("last_blocks_set")) continue;
            sb.append(e.getKey()).append('=').append(e.getValue()).append(';');
        }
        sb.append(Transfer.get(this).running()).append('|').append(Theme.hasWallpaper());
        // KOReader 进度同步的开关存在它自己的文件里，不在上面这些偏好里：以前登录、打开以后回到设置页，这一行一直是旧的“没开”
        // （页面按签名缓存，签名没变就不重搭；#662 #663）
        sb.append("|ko").append(KoSync.enabled(this));
        return sb.toString();
    }

    /** 主页显示出来、闲下来以后，把设置各页和书库先搭好并排好版（不可见）。一次搭一页，不长时间占着主线程。 */
    private int prebuildNext = -1;
    private final Runnable prebuild = new Runnable() {
        @Override public void run() {
            if (!resumed || inSettings || isFinishing()) { dropWarm(); return; }
            if (page.getWidth() == 0) { prebuildSettingsSoon(); return; }   // 开机时主页还没排版：等一会儿再搭
            // 预搭一页要在主线程上占几百毫秒（单核机型上更久）：手指按着或刚点过就先不搭，免得点按要排在它后面等
            if (touching() || android.os.SystemClock.uptimeMillis() - Perf.start < 2000) { handler.postDelayed(this, 1000); return; }
            if (blocks != null && Blocks.on(HomeActivity.this)) {
                if (!blocks.prebuilt()) { blocks.prebuild(page); handler.postDelayed(this, 300); } else dropWarm();
                return;   // 方块风格：经典的书库 / 设置页不预先搭（进经典设置时当场搭）
            }
            // 书库页先搭好（第一页的封面这时同步解码）：第一次点“书库”和以后每次一样，只是换一棵树
            if (libOn()) {
                if (libPage == null) { ensureLib(); libPage = new LibraryPage(HomeActivity.this); }
                if (libPage.root().getParent() == null) { warm(libPage.root()); handler.postDelayed(this, 300); return; }
            }
            String sig = settingsSig();
            for (int t = -1; t < CATS.length; t++) {
                if (t == CAT_ABOUT) continue;
                if (settingsViews[t + 1] != null && sig.equals(settingsSigs[t + 1]) && settingsViews[t + 1].getParent() != null) continue;
                View old = settingsViews[t + 1];
                View v = settingsView(t);
                if (old != null && old != v && old.getParent() == page) page.removeView(old);
                warm(v);
                handler.postDelayed(this, 300);
                return;
            }
            dropWarm();
        }
    };

    /** 把一棵还没显示过的控件树挂到 page 上（不可见），量好、排好，再往一张不显示的位图上画一遍。 */
    private void warm(View v) {
        if (v.getParent() != null) return;
        // 先挂到 page 上但不可见（GONE 不参与量 / 画），再手工量一遍、排一遍：真正切过去时尺寸没变，不用再算
        v.setVisibility(View.GONE);
        page.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        v.measure(View.MeasureSpec.makeMeasureSpec(page.getWidth(), View.MeasureSpec.EXACTLY),
                  View.MeasureSpec.makeMeasureSpec(page.getHeight(), View.MeasureSpec.EXACTLY));
        v.layout(0, 0, page.getWidth(), page.getHeight());
        // 再往一张不显示的位图上画一遍：第一次画一页中文要现栅格化每个字形，这一步占了第一次打开的大半时间；
        // 画过一次字形就在进程的缓存里了。位图用完就回收。
        try { v.draw(warmCanvas(page.getWidth(), page.getHeight())); } catch (Throwable ignored) { }
    }

    private void prebuildSettingsSoon() { if (standalone) return; handler.removeCallbacks(prebuild); handler.postDelayed(prebuild, 1500); }

    /** 设置里的“返回”：子页面回分类列表，分类列表回主页。 */
    private void settingsBack() {
        if (blocksReturn >= 0 && blocks != null && Blocks.on(this)) {
            int back = blocksReturn;
            blocksReturn = -1;
            tab = -1;
            showBlocks(back);
        } else if (tab >= 0) { tab = -1; showSettings(); } else showHome();
        changed();
    }

    private static final int PAGE_LABEL_W = 120;

    private void buildSettings(LinearLayout sroot) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(10), dp(16), dp(8));
        bar.addView(Icons.bar(this, Icons.Kind.BACK, 30, new View.OnClickListener() {
            @Override public void onClick(View v) { settingsBack(); }
        }));
        TextView t = text(tab < 0 ? "设置" : CATS[tab], 26, false);
        Fonts.title(t);   // 第十二轮：页标题宋体常规（和方块风格、经典首页一致）
        t.setPadding(dp(8), 0, 0, 0);
        bar.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (tab < 0) bar.addView(Icons.bar(this, Icons.Kind.MORE, 28, new View.OnClickListener() {
            @Override public void onClick(View v) { settingsMenu(); }
        }));
        if (standalone) bar.addView(Icons.bar(this, Icons.Kind.BACK, Blocks.CLASSIC_BACK, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }   // 关掉设置，回到原来的应用
        }));
        sroot.addView(bar);
        sroot.addView(Ui.rule(this, 1, Color.BLACK));

        final PageScrollView sv = new PageScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(16), dp(2), dp(16), dp(24));
        sv.addView(list);
        sroot.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        // 一页一页翻：在列表上划一下，或点下面的箭头
        final LinearLayout pg = new LinearLayout(this);
        pg.setOrientation(LinearLayout.HORIZONTAL);
        pg.setGravity(Gravity.CENTER);
        pg.setPadding(0, dp(2), 0, dp(6));
        final TextView pl = text("", 16, false);
        pl.setGravity(Gravity.CENTER);
        final Runnable label = new Runnable() {
            @Override public void run() {
                String s = sv.currentPage() + " / " + sv.pages();
                if (!s.equals(String.valueOf(pl.getText()))) pl.setText(s);
                int vis = sv.pages() > 1 ? View.VISIBLE : View.INVISIBLE;
                if (pg.getVisibility() != vis) pg.setVisibility(vis);
            }
        };
        pg.addView(Icons.bar(this, Icons.Kind.CHEV_U, 26, new View.OnClickListener() {
            @Override public void onClick(View v) { Perf.measure(page, "settings scroll"); if (sv.page(-1)) { label.run(); changed(); } }
        }));
        // 页码固定宽：第一次写页码是在列表排版当中，那时这一条还没排，自适应宽度的文字会按“空字”的宽度排掉、之后也不再重排，
        // 结果只剩上下箭头、页码是空的，翻一次页才出来（2.0.204 走查）。固定宽度就不靠重新排版。
        pg.addView(pl, new LinearLayout.LayoutParams(dp(PAGE_LABEL_W), ViewGroup.LayoutParams.WRAP_CONTENT));
        pg.addView(Icons.bar(this, Icons.Kind.CHEV_D, 26, new View.OnClickListener() {
            @Override public void onClick(View v) { Perf.measure(page, "settings scroll"); if (sv.page(1)) { label.run(); changed(); } }
        }));
        sv.setOnPage(label);
        list.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int tt, int r, int b, int ol, int ot, int or, int ob) { label.run(); }
        });
        sroot.addView(Ui.rule(this, 1, Color.BLACK));
        sroot.addView(pg);
        fillSettings(list, HostLink.kv(HostLink.KFB + "settings"));
    }

    /** 某一类设置的内容（经典和方块共用同一份：每一项的偏好键、宿主命令都一样，只是 section / row / 控件按风格画）。 */
    private void fillSettings(LinearLayout list, Map<String, String> host) {
        switch (tab) {
        case -1:
            if (sIndex == null) {
                action(list, "搜索设置", "输入关键词（比如 字号、休眠、Wi-Fi、残影），直接跳到那一项。", "搜索", new View.OnClickListener() {
                    @Override public void onClick(View v) { settingsSearch(""); }
                });
                action(list, "检查更新", "检查 VeraDroid 系统与桌面更新，查看更新内容并一键升级。", "检查", new View.OnClickListener() {
                    @Override public void onClick(View v) { fullUpdateDialog(); }
                });
                action(list, "问题反馈 / 上传日志", "提交问题反馈（附系统日志）、直接上传诊断日志或查看处理进度。", "打开", new View.OnClickListener() {
                    @Override public void onClick(View v) { feedbackAndLogDialog(); }
                });
            }
            for (int i = 0; i < CATS.length; i++) category(list, i, catName(i), catHint(i));
            break;
        case CAT_DISPLAY:
            section(list, "屏幕光");
            action(list, "按时间自动调光", LightSchedule.summary(this) + "。亮度和暖光平时在下拉面板里调。", "设置", new View.OnClickListener() {
                @Override public void onClick(View v) { LightSchedule.dialog(HomeActivity.this, null); }
            });
            section(list, "字体");
            action(list, "系统字体", "当前：" + prefs.getString("system_font_name", "系统默认") + "。桌面、设置、阅读器一起换。", "选择", new View.OnClickListener() {
                @Override public void onClick(View v) { fontDialog(); }
            });
            {
                LinearLayout r = row(list, "应用到所有应用", "其他应用（微信读书的“系统默认字体”、设置、浏览器）也用这个字体。重启 Android 生效。");
                Icons.Toggle.Listener tl = new Icons.Toggle.Listener() {
                    @Override public void onToggle(boolean on) {
                        prefs.edit().putBoolean("system_font_all", on).commit();
                        systemFontAll(on ? prefs.getString("system_font_path", null) : null);
                    }
                };
                boolean all = prefs.getBoolean("system_font_all", true);
                ((LinearLayout) r.getTag()).addView(bs ? new Blocks.Switch(this, all, tl) : new Icons.Toggle(this, all, tl));
            }
            action(list, "字体商店", "下载大家分享的字体（都经过审核），可以设为系统字体或阅读字体，也可以在这里删除下载的字体。", "打开", new View.OnClickListener() {
                @Override public void onClick(View v) { FontStoreActivity.open(HomeActivity.this); }
            });
            action(list, "导入字体", "在传输网页上传 .ttf/.otf，会自动进入字体库；再回这里选择。", "打开传输", new View.OnClickListener() {
                @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, TransferActivity.class)); }
            });
            localChoice(list, "文字与图标大小", "调整桌面与设置界面的字号及图标缩放，不影响第三方应用。", "size", SIZES, 0, 1);
            // 应用字号以前只在下拉面板和单个应用的显示设置里：字体相关的都集中到这一组（#159）
            {
                float uf = AppFont.user(this);
                int ui = AppFont.index(uf);
                final String[] fl = { AppFont.LABELS[1], AppFont.LABELS[2], AppFont.LABELS[3], AppFont.LABELS[4] };
                action(list, "应用字号", "第三方应用（微信读书等）里的字号，当前：" + (ui > 0 && ui < AppFont.LABELS.length ? AppFont.LABELS[ui] : "标准")
                    + "。单个应用另设的字号在“应用优化”里。", "选择", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        new VeraDialog.Builder(HomeActivity.this).title("应用字号").items(fl, new VeraDialog.OnPick() {
                            @Override public void onPick(int i) { AppFont.setUser(HomeActivity.this, AppFont.VALUES[i + 1]); reload(); }
                        }).negative("取消", null).show();
                    }
                });
            }
            action(list, "显示与刷新", "屏幕旋转、显示档位（流畅 / 均衡 / 画质），局部刷新和整页刷新分开设。", "打开", new View.OnClickListener() {
                @Override public void onClick(View v) { HostSettingsActivity.open(HomeActivity.this, "display"); }
            });
            section(list, "刷新");
            hostChoice(list, host, "刷新方式", "屏幕上只有一小块变化时（点按钮、翻列表）用的刷新方式。均衡：反应快，残影少；灰度最准：颜色最准，稍慢；最快：只有黑白，最灵敏，残影多。",
                "KFB_MODE", MODE_L, MODE_V, "0");
            hostChoice(list, host, "滑动刷新合并", "滑动、翻页动画时只画停下来的那一帧，不画中间帧：残影少、更省电。关掉则每一帧都刷。", "KFB_SETTLE", SETTLE_L, SETTLE_V, "40");
            hostChoice(list, host, "整屏刷新", "每累计翻页达到设定次数后执行一次全局闪刷，以清除长期累积的墨水残影。", "KFB_FLASH", FLASH_L, FLASH_V, "8");
            localSwitch(list, "换页后整屏刷新", "在桌面翻页、进出设置或切换标签后自动全刷一次以去除残影；默认关闭，改由硬件翻页动画过渡。", "flashui", false);
            action(list, "立即整屏刷新", "立刻执行一次全局黑屏闪刷，适合画面出现明显残影时手动清理。", "刷新", new View.OnClickListener() {
                @Override public void onClick(View v) { HostLink.cmd("clear"); }
            });
            // 反馈 #556：2.0.179 起带深色底的弹层关掉时会对那一块闪刷一次清残影，有人觉得“比以前更闪眼”。给个开关（宿主 KFB_DARKFLASH）
            hostChoice(list, host, "弹层关闭后闪刷", "评论、想法这类带深色底的弹层关掉时，对那一块闪刷一次把残影清干净。觉得闪眼可以关掉；关掉后那一块可能留下淡淡的印子，整屏刷新一次就没了。",
                    "KFB_DARKFLASH", ONOFF_L, ONOFF_V, "1");
            // #413：i.MX 屏（宿主 status 的 imxepd=1：PW2–PW4 / Voyage / Oasis / KT4…）可以让显示桥的等待线程改回旧做法
            // （VD_EPD_IMX_WAITLOCK=1）。宿主收到 EPD_IMX_WAITLOCK 后马上重启显示桥
            if ("1".equals(HostLink.status(this).get("imxepd"))) {
                hostChoice(list, host, "老机型刷新兼容模式", "刷新的等待方式改回旧版的做法。翻页键按一次没反应、按第二次才翻过去，或者点了以后很久才刷新时打开试试。默认关；切换后显示程序马上重启，屏幕会闪一下。",
                    "EPD_IMX_WAITLOCK", ONOFF_L, ONOFF_V, "0");
            }
            if (!"0".equals(HostLink.status(this).get("hasanim"))) {
                section(list, "动画");
                hostChoice(list, host, HostLink.animExperimental(this) ? "翻页动画（实验性）" : "翻页动画", (HostLink.animExperimental(this) ? HostLink.ANIM_EXP_HINT + "。" : "") + "整页变化时用墨水屏控制器的硬件滑动，和 Kindle 原生翻页同一套。跟随手势：按你滑动或点击的方向；也可以固定方向或关闭。",
                    "KFB_ANIM_MODE", ANIM_L, ANIM_V, "0");
                {
                    final String[] animDirL = { "跟随点击", "一律向下", "一律向上", "一律往后" };
                    int dirIdx = ReaderTurn.animDirIndex(host.get("KFB_ANIM_MODE"));
                    final boolean swipeOff = "0".equals(host.get("KFB_SWIPE"));
                    action(list, "翻页动画方向", "只改动画往哪边滑，不改点哪边翻页。点左边也是下一页的应用选“一律往后”", animDirL[dirIdx], new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            new VeraDialog.Builder(HomeActivity.this).title("翻页动画方向").items(animDirL, new VeraDialog.OnPick() {
                                @Override public void onPick(int which) {
                                    String kv = "KFB_ANIM_MODE=" + ReaderTurn.animDirMode(which) + "\nKFB_ANIM_DIR=" + ReaderTurn.animDirVal(which) + "\n";
                                    if (swipeOff) kv += "KFB_SWIPE=2\n";
                                    if (HostLink.settings(kv)) { say("已生效：翻页动画方向 › " + animDirL[which]); showSettings(); }
                                    else say("保存失败");
                                }
                            }).negative("取消", null).show();
                        }
                    });
                }
                hostChoice(list, host, "动画速度", "步数越多越慢越细腻；觉得不跟手就选快。", "KFB_ANIM_STEPS", ANIM_STEP_L, ANIM_STEP_V, "12");
            }
            section(list, "画面");
            hostChoice(list, host, "对比度", "数值越大文字越黑越清楚，图片里的灰色会变深。", "KFB_CONTRAST", CONTRAST_L, CONTRAST_V, "1.3");
            hostChoice(list, host, "灰度抖动", "墨水屏灰度有限，用细密的小点模拟更多层次，图片和插图的过渡更自然。", "KFB_DITHER", DITHER_L, DITHER_V, "3");
            hostChoice(list, host, "屏幕反色", "切换为黑底白字显示，适合暗光或夜间阅读环境。", "KFB_INVERT", ONOFF_L, ONOFF_V, "0");
            hostChoice(list, host, "浅色过滤", Panel.LIGHTF_DESC, "KFB_LIGHTF", Panel.LIGHTF_L, Panel.LIGHTF_V, "0");
            hostChoice(list, host, "深色加深", Panel.DARKEN_DESC, "KFB_DARKEN", ONOFF_L, ONOFF_V, "0");
            break;
        case CAT_DESK:
            section(list, "应用网格");
            localChoice(list, "每行应用数", "列越多图标越小。", "cols", new String[] { "2 个", "3 个", "4 个", "5 个" }, 2, 3);
            localChoice(list, "应用排序", "最近使用：刚用过的在前；最久未用：很久没打开的在前；名称拼音；包名字母；最近安装：新装的在前。", "sort", SORTS, 0, 0);
            section(list, "壁纸与图标");
            final boolean hasWall = Theme.hasWallpaper();
            action(list, "桌面壁纸", (hasWall ? "当前：已设置。" : "当前：没有壁纸（白底）。")
                + "从内部存储的 VeraDroid/wallpaper、Pictures、Download 或 Kindle 的 documents 里选一张图；传书网页的“主题”页也能上传。转成灰度，只在主页（方块风格是“首页”标签）显示。",
                "选择", new View.OnClickListener() {
                @Override public void onClick(View v) { pickWallpaper(); }
            });
            if (hasWall) {
                localChoice(list, "壁纸铺法", "铺满：放大到盖满屏幕，多出来的裁掉；完整显示：整张图都看得到，空出来的地方留白；原大小：不缩放，放在正中间。", "wallmode", WALLMODE_L, 0, 0);
                localChoice(list, "壁纸深浅", "20% 最淡，文字最清楚；原图最深。", "wallpaperdim", DIM_L, 0, 2);
                localChoice(list, "卡片遮盖（方块风格）", "方块风格的首页上，卡片怎么盖住壁纸。实心白卡片：卡片里是白纸，文字最清楚，壁纸只在卡片之间露出来；半透明、通透：卡片里也透出一点壁纸。", Blocks.WALLCARD_KEY, Blocks.WALLCARD_L, 0, 0);
                action(list, "不用壁纸", "回到白底。图片文件不会被删掉。", "去掉", new View.OnClickListener() {
                    // 先问一句：这个按钮在设置页中间，翻页 / 点下一行时一下误触就把壁纸去掉了（测试机实测）
                    @Override public void onClick(View v) { confirm("不用壁纸？", "主页回到白底。图片文件不会被删掉，之后可以在“桌面壁纸”里重新选。", new Runnable() {
                        @Override public void run() { Theme.clearWallpaper(); themeVer = Theme.version(); wallApplied = ""; say("已移除桌面壁纸"); showSettings(); changed(); } }); }
                });
            }
            localChoice(list, "图标样式", "原样：应用自己的图标；黑白描框：转成灰度，外面加一圈黑色圆角框，桌面更整齐。单个应用的图标可以长按它换。", "iconstyle", ICONSTYLE_L, 0, 0);
            section(list, "外观");
            action(list, "桌面标题", (Blocks.on(this) ? "首页最上面的大标题（顶栏左边的小字在下面“顶栏文字”里单独改）。" : "主页和书库最上面、时间旁边的那行字。") + "当前：" + (prefs.getString("name", "VeraDroid").length() == 0 ? "（不显示）" : prefs.getString("name", "VeraDroid")) + "。可以改成一句话，留空就不显示。", "修改", new View.OnClickListener() {
                @Override public void onClick(View v) { titleDialog(); }
            });
            if (Blocks.on(this)) {
                final String tn = prefs.getString(BlocksHome.TOPNAME_KEY, "VeraDroid");
                action(list, "顶栏文字", "主页最上面那条细栏左边的小字（和桌面标题分开设）。当前：" + (tn.length() == 0 ? "（不显示）" : tn) + "。", "修改", new View.OnClickListener() {
                    @Override public void onClick(View v) { textDialog("顶栏文字", "主页顶栏左边的小字，最多 16 个字；留空就不显示。", BlocksHome.TOPNAME_KEY, "VeraDroid", 16); }
                });
            }
            styleChoice(list);
            blockStyleChoice(list);
            localSwitch(list, "英文小字", "方块风格里每个中文标题上面那行小号英文（CONTINUE、THIS WEEK…）。", Blocks.CAPS_KEY, true);
            localSwitch(list, "书库", "主页底部的“书库”标签和顶上的搜索框。只用来开应用的话可以关掉：书库页不再显示，也不再读书的索引、不扫描书的文件夹。", "library", true);
            localSwitch(list, "书库显示书名（而不是文件名）", "按书里写的书名和作者显示（EPUB、MOBI、AZW3、PDF），文件名是 123abc.epub、“下载 (3)” 这种时更好找；关掉后显示文件名。文件本身不改名。", Lib.META_TITLE_KEY, true);
            localSwitch(list, "书架按系列叠起来", "同一套书（三体 1/2/3、第一卷 / 卷二、（上）（下）、书里写的系列）在书架上叠成一摞，点开按卷号排；读到最后一页会出现“下一卷”。关掉后每本分开放。", Lib.SERIES_KEY, true);
            localSwitch(list, "书库不收 Kindle 系统文件", "Kindle 的剪报（My Clippings.txt）、用户指南、.sdr 文件夹里的东西、别的应用放进下载文件夹的日志，不当成书。只按固定的文件名认，不会藏掉普通的书。", Lib.HIDE_SYS_KEY, true);
            action(list, L.f("已隐藏的书（{0}）", String.valueOf(Lib.hiddenPaths().size())), "长按书选“不在书库显示”的书在这里恢复。书库的“筛选 › 格式…”可以只显示某几种格式。", "查看", new View.OnClickListener() {
                @Override public void onClick(View v) { hiddenBooksDialog(new Runnable() { @Override public void run() { if (inSettings) showSettings(); } }); }
            });
            localSwitch(list, "单手模式", Blocks.on(this) ? "首页的标题和卡片挪到下半屏，上面多一个大的“下拉面板”按钮（只改“首页”标签，文件 / 应用 / 我的不变）。"
                : "主页的顶栏和应用挪到下半屏，上面多一个大的“下拉面板”按钮。", OneHand.KEY, false);
            if (!Blocks.on(this)) {   // 经典风格主页上半截：刊头（日期 / 每日诗词）+ 今日阅读小票（#290）
                localSwitch(list, "刊头和阅读小票", "主页上方的日期、每日诗词、连续阅读印章和今日阅读小票。关掉后主页只留应用。", "classic_deco", true);
                localSwitch(list, "每日诗词只要中文", "刊头里不出现英文的读书名句。", "poem_zh", false);
                localSwitch(list, "经典刊头", "刊头用以前的大日期样式：大号日期、星期、农历和连续阅读天数。关掉是现在的每日一句。", Deco.MastheadView.CLASSIC_KEY, false);
                localSwitch(list, "经典小票", "今日阅读小票用以前的锯齿票据样式：条形码、撕口、在读的书和进度。关掉是现在的素净样式。", Deco.TodayStub.CLASSIC_KEY, false);
                localSwitch(list, "微信读书卡片", "在经典主页显示微信读书今日 / 本周阅读时长与最新划线（需先在手机管理网页连接微信读书）。", "classic_weread", false);
            } else {
                // #499：方块风格下也纳入「桌面与外观」和设置搜索索引，点击直达首页卡片管理
                action(list, "微信读书卡片", "在首页卡片中开启或关闭微信读书阅读时长与最新划线卡片（需先在手机管理网页连接微信读书）。", "去设置", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (blocks != null) { blocks.go(BlocksHome.S_CARDS); showBlocks(blocks.current()); }
                    }
                });
            }
            localSwitch(list, "顶部显示日期", "关闭后桌面顶部不显示日期与农历，界面更简洁", "home_show_date", true);
            section(list, "状态栏与小图标");
            localSwitch(list, "状态栏", "在别的应用顶部显示时间和电量，点它打开下拉面板。桌面自己已经有顶栏，所以桌面不重复显示。", "statusbar", false);
            localSwitch(list, "微信读书阅读页不显示状态栏", "打开书正文时让开（微信读书左下角自己有时间），回到书架再显示。", "sb_hide_reader", true);
            localSwitch(list, "阅读时显示 Wi-Fi / 电量小图标", "在别的应用的一个角上显示 Wi-Fi 图标（实线 = 已连接，虚线 = 开着但没连上，划掉 = 已关）和电量 %，点 Wi-Fi 图标可以开 / 关 Wi-Fi。只在状态变化时才重画，不会多刷屏。默认关；上面的“状态栏”开着时不显示。", MiniStatusService.KEY_ON, false);
            localChoice(list, "小图标位置", "上面那个开关打开后，小图标放在屏幕哪个角。", MiniStatusService.KEY_POS, MiniLogic.POS_LABELS, 0, 0);
            localSwitch(list, "小图标里显示时间", "多显示一个时间（每分钟重画一小块，想省电就别开）。默认关。", MiniStatusService.KEY_CLOCK, false);
            localChoice(list, "小图标大小", "角上 Wi-Fi / 电量小图标的大小。", MiniStatusService.KEY_SIZE, MiniLogic.SIZE_LABELS, 1, 0);
            localSwitch(list, "小图标加边框", "关掉后小图标不画外面的细黑框，只有图标和文字。", MiniStatusService.KEY_FRAME, true);
            section(list, "下拉面板");
            action(list, "面板名称", "下拉面板顶部显示的名字，比如“某某的 Kindle”。当前：" + (prefs.getString("panelname", "").length() == 0 ? "（不显示）" : prefs.getString("panelname", "")) + "。", "修改", new View.OnClickListener() {
                @Override public void onClick(View v) { textDialog("面板名称", "最多 16 个字；留空就不显示。", "panelname", "", 16); }
            });
            action(list, "面板快捷按钮", "下拉面板最上面的圆形开关放哪几个、什么顺序。当前 " + prefs.getString("quick", Panel.QUICK_DEFAULT).split(",").length + " 个。", "选择", new View.OnClickListener() {
                @Override public void onClick(View v) { quickDialog(); }
            });
            break;
        case CAT_NET:
            wifiSwitch(list);
            // 蓝牙芯片归 Kindle（Android 里没有蓝牙服务）：宿主说这台机器有 Kindle 的蓝牙栈才显示，配对、连接都经宿主做
            if (BluetoothActivity.supported()) action(list, "蓝牙翻页器", "扫描、配对、连接蓝牙翻页器，选翻页键发成什么键。", "打开", new View.OnClickListener() {
                @Override public void onClick(View v) { BluetoothActivity.open(HomeActivity.this); }
            });
            hostChoice(list, host, "DNS", "自动用 Wi-Fi 给的 DNS；也可以固定成阿里/腾讯/Google。改完立即生效，下次开机沿用。", "DNS_MODE", DNS_L, DNS_V, "auto");
            // 屏蔽广告 SDK 域名（宿主 AD_BLOCK，默认开）。以前开关放在一个已经没有入口的设置页里，用户点不到（官网支线 12-22 核对路径时发现）
            hostChoice(list, host, "屏蔽广告域名", "挡掉常见广告 SDK 的请求，少刷屏、更省电；靠看广告解锁的应用受影响时可以关掉", "AD_BLOCK", ONOFF_L, ONOFF_V, "1");
            break;
        case CAT_XFER:
            buildTransfer(list);
            section(list, "家庭书库");
            action(list, "家庭书库", "浏览家里电脑 / NAS 上的书库（Calibre 内容服务器、Kavita、Komga 等 OPDS 书库），点一本就下载到本机书库。", "打开", new View.OnClickListener() {
                @Override public void onClick(View v) { HomeLibraryActivity.open(HomeActivity.this); }
            });
            section(list, "划线同步");
            action(list, "笔记导入导出", "划线和笔记导出成 HTML、Markdown、Obsidian、Kindle My Clippings 等；推送到 Memos、Joplin、纸间书摘；导入 Kindle 原生标注和 KOReader 划线。", "打开", new View.OnClickListener() {
                @Override public void onClick(View v) { NotesActivity.open(HomeActivity.this); }
            });
            final boolean hasFlomo = prefs.getString(NotesSync.FLOMO_KEY, "").length() > 0;
            final boolean hasRw = prefs.getString(NotesSync.READWISE_KEY, "").length() > 0;
            action(list, "同步到 flomo", (hasFlomo ? "已设置。" : "没设置。") + "书库阅读器里的划线和笔记自动发一条到 flomo（带书名和 #读书笔记 标签）。API 链接在 flomo 网页版 › 设置 › API 里复制；只存在这台 Kindle 上。留空就不同步。", hasFlomo ? "修改" : "设置", new View.OnClickListener() {
                @Override public void onClick(View v) { textDialog("flomo API 链接", "形如 https://flomoapp.com/iwh/…；留空就不同步。保存后，下次划线或写笔记时把这本书还没发过的一起发出去。", NotesSync.FLOMO_KEY, "", 300); }
            });
            action(list, "同步到 Readwise", (hasRw ? "已设置。" : "没设置。") + "划线和笔记自动进 Readwise（按书名归到一本书里），再由它转到 Obsidian、Notion 等。Token 在 readwise.io/access_token 复制；只存在这台 Kindle 上。", hasRw ? "修改" : "设置", new View.OnClickListener() {
                @Override public void onClick(View v) { textDialog("Readwise Token", "在 readwise.io/access_token 复制；留空就不同步。保存后，下次划线或写笔记时把这本书还没发过的一起发出去。", NotesSync.READWISE_KEY, "", 300); }
            });
            section(list, "进度同步");
            action(list, "KOReader 进度同步", KoSync.enabled(this) ? "已开：自带阅读器的进度和 KOReader（进度同步插件）互通。" : "没开。和 KOReader 的“进度同步”插件用同一个服务器和账号，自带阅读器和 KOReader 能接着读。", "设置", new View.OnClickListener() {
                @Override public void onClick(View v) { KoSyncActivity.open(HomeActivity.this); }
            });
            break;
        case CAT_POWER:
            // 屏保原来在“设备与更新”里（用户 2026-12-08：“屏保功能居然在设备与更新里”），挪到显示这一类，单独一组
            section(list, "屏保与锁屏");
            action(list, "屏保", "休眠时显示什么：Kindle 自带、轮换你的图片，或只用一张。", "选择", new View.OnClickListener() {
                @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, ScreensaverActivity.class)); }
            });
            action(list, "锁屏密码", "开机和从 Kindle 屏保醒来时要输入 4–6 位数字密码。忘了可以用 USB 重置。", "设置", new View.OnClickListener() {
                @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, LockSettingsActivity.class)); }
            });
            action(list, "儿童模式", Kids.on(this) ? "已开：桌面只显示家长选好的应用，进设置要家长 PIN。"
                : "家长设一个 PIN，只给孩子用选好的应用；可以每天限时、睡前锁定、先读满多少分钟才能玩。", "设置", new View.OnClickListener() {
                @Override public void onClick(View v) { KidsActivity.openSettings(HomeActivity.this); overridePendingTransition(0, 0); }
            });
            action(list, "读书专注时段", ReadFocusGate.on(this) ? "已开：" + ReadFocus.hhmm(ReadFocusGate.from(this)) + "–" + ReadFocus.hhmm(ReadFocusGate.to(this)) + " · " + ReadFocus.daysLabel(ReadFocusGate.days(this))
                : "到了设定的读书时段，切到不是阅读类的应用时先提醒“现在是读书时间”，等几秒才能继续打开。", "设置", new View.OnClickListener() {
                @Override public void onClick(View v) { ReadFocusActivity.openSettings(HomeActivity.this); overridePendingTransition(0, 0); }
            });
            section(list, "回到 Kindle 与电源");
            String rwhy = BlocksSettings.returnWhyShown(host);
            hostChoice(list, host, "回到 Kindle 的方式", "挂起：系统暂停在后台，再打开几秒就回到现在的界面，但 Kindle 可用内存会少一些。关闭：系统完全退出，内存全部还给 Kindle。",
                "RETURN_MODE", RETURN_L, RETURN_V, "freeze");
            if (returnNote != null) noteText(returnNote, rwhy);
            localSwitch(list, "启动后回到上次在读的应用", "重启 Kindle 或系统完全退出后再进来时，不停在桌面，直接打开最后在用的阅读应用（如微信读书）；最后看的是自带阅读器里的书，就直接翻开那本。从挂起恢复本来就回到原来的界面。", BootResume.KEY_ON, false);
            hostChoice(list, host, "Kindle 书库显示正在读的书", "回到 Kindle 后，书库里 VeraDroid 那一格换成正在读的书的封面（微信读书），点一下直接回来接着读。"
                + "关掉就换回 VeraDroid 图标。自己在 veradroid/covers 里放了入口图片的，以你放的为准。", "LIVE_COVER", ONOFF_L, ONOFF_V, "1");
            localSwitch(list, "回到 Kindle 前确认", "点主页左上角“回到 Kindle”按钮时先问一句，防止误触。默认开。", EXIT_CONFIRM_KEY, true);
            hostChoice(list, host, "插上 USB 线时询问", "Android 在前台时插上数据线：问要不要切到 USB 传输（退回 Kindle，电脑上就能看到 Kindle 盘）。"
                + "只用充电器充电、不想被问就选“不询问”。", "USB_ASK", new String[] { "询问", "不询问" }, new String[] { "1", "0" }, "1");
            // #583（KPW3 0.9.194）：“开机直启”和“锁屏时关 Wi-Fi”以前只在方块样式的电源页 / 经典的“系统与性能”页里，这一页没有，
            // 设置搜索（索引按这一页建）也搜不到。这里各放一行：经典样式点了进真正的开关所在页，方块样式搜索后直接定位到同名的那一行。
            Map<String, String> pst = HostLink.kv(HostLink.CTL + "status");
            if (pst.containsKey("sleepwifioff")) {
                hostChoice(list, host, "锁屏时关 Wi-Fi", "更省电；关掉这项后醒来马上就有网，但待机耗电会多。", "SLEEP_WIFI_OFF", ONOFF_L, ONOFF_V, "1".equals(pst.get("sleepwifioff")) ? "1" : "0");
            }
            final boolean dbHas = "1".equals(pst.get("hasdirectboot")), dbOn = "1".equals(pst.get("directboot"));
            if (dbHas) {
                // 这一行就是开关本身（以前要进“系统 › 系统与性能”那一长页里找）。用和这一页别的项一样的开关控件，开着关着一眼看得出；
                // 点了当场生效，不重建整页（重建会跳回第 1 页，而且宿主状态要过一会儿才更新，重建出来还是旧的）。
                LinearLayout dbRow = row(list, "开机直启 VeraDroid", "重启 Kindle 后跳过亚马逊书库直接进入 VeraDroid（三层防变砖保护）。");
                // 方块样式的行是加进当前分组框（bGroup）里的，不在 list 里：按行真正所在的容器数（12-23 晚上机：数错容器，关着时“设一次”那行没藏起来）
                final LinearLayout dbList = bs && bGroup != null ? bGroup : list;
                final int onceFrom = dbList.getChildCount();
                action(list, "下次重启进原生 Kindle", "仅下一次重启回到原生书库，不关闭开机直启", "设一次", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        HostLink.cmd("directboot kindle-once");
                        UiMode.guide(HomeActivity.this, "已设置：下次重启将进入原生 Kindle");
                    }
                });
                final int onceTo = dbList.getChildCount();
                final Runnable[] dbSet = new Runnable[2];   // [0] 把开关拨回关，[1] 按现在的状态显示 / 隐藏“设一次”那一行
                final boolean[] dbNow = { dbOn };
                dbSet[1] = new Runnable() { @Override public void run() {
                    for (int k = onceFrom; k < onceTo && k < dbList.getChildCount(); k++) dbList.getChildAt(k).setVisibility(dbNow[0] ? View.VISIBLE : View.GONE);
                } };
                Icons.Toggle.Listener dbL = new Icons.Toggle.Listener() {
                    @Override public void onToggle(boolean on) {
                        if (!on) {
                            HostLink.cmd("directboot off");
                            dbNow[0] = false; dbSet[1].run();
                            UiMode.guide(HomeActivity.this, "已关闭开机直启，下次重启恢复原生 Kindle");
                            return;
                        }
                        android.app.Dialog dlg = new VeraDialog.Builder(HomeActivity.this)
                            .title("开启开机直启 VeraDroid？")
                            .message("开机时直接跳过亚马逊书库进入 VeraDroid，省下 80-130 MB 内存。\n\n"
                                + "三层防变砖保护（不改原生分区与引导）：\n"
                                + "1. 随时可在本页关闭恢复原生开机\n"
                                + "2. 点「下次重启进原生 Kindle」单次回到原系统\n"
                                + "3. 若连续 2 次未能完成开机，将自动关闭直启并回到原生 Kindle")
                            .negative("取消", new Runnable() { @Override public void run() { dbSet[0].run(); } })
                            .positive("确认开启", new Runnable() { @Override public void run() {
                                HostLink.cmd("directboot on");
                                dbNow[0] = true; dbSet[1].run();
                                UiMode.guide(HomeActivity.this, "已开启开机直启 VeraDroid（下次重启生效）");
                            } }).show();
                        if (dlg != null) dlg.setOnCancelListener(new android.content.DialogInterface.OnCancelListener() {
                            @Override public void onCancel(android.content.DialogInterface d) { dbSet[0].run(); }
                        });
                        else dbSet[0].run();
                    }
                };
                if (bs) {
                    final Blocks.Switch sw = new Blocks.Switch(this, dbOn, dbL);
                    dbSet[0] = new Runnable() { @Override public void run() { sw.set(false); } };
                    ((LinearLayout) dbRow.getTag()).addView(sw);
                } else {
                    final Icons.Toggle sw = new Icons.Toggle(this, dbOn, dbL);
                    dbSet[0] = new Runnable() { @Override public void run() { sw.set(false); } };
                    ((LinearLayout) dbRow.getTag()).addView(sw);
                }
                dbSet[1].run();
            } else if (dbOn) {
                action(list, "开机直启 VeraDroid", "暂不可用：" + Ui.directBootWhy(pst.get("directbootwhy")), "关闭", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        HostLink.cmd("directboot off");
                        if (v instanceof TextView) ((TextView) v).setText(L.t("已关闭"));
                        v.setEnabled(false);
                        UiMode.guide(HomeActivity.this, "已关闭开机直启，下次重启恢复原生 Kindle");
                    }
                });
            } else {
                row(list, "开机直启 VeraDroid", "暂不可用：" + Ui.directBootWhy(pst.get("directbootwhy")));
            }
            action(list, "重启系统", "只重启系统，大约 1 分钟后回到桌面，Kindle 界面不会出来。应用卡住、反应异常时可以试试。", "重启", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    confirm("重启系统？", "正在运行的应用会被关闭。", new Runnable() { @Override public void run() { RestartCover.restart(HomeActivity.this); } });
                }
            });
            break;
        case CAT_GESTURE:
            section(list, "导航");
            navModeChoice(list);
            navBallChoice(list);
            hostChoice(list, host, "手势提示", "识别到手势时在屏幕边上闪一下提示；应用卡住、2 秒没反应时提示怎么回到 Kindle。", "GESTURE_HINT",
                new String[] { "全部", "只在没响应时", "关" }, new String[] { "all", "stuck", "off" }, "all");
            hostChoice(list, host, "启用手势", "下面所有手势的总开关。关掉后它们都不起作用，单指点按的反应也会快一点；“从最下边往上划：返回”只看它自己的开关。", "KFB_GESTURES", ONOFF_L, ONOFF_V, "1");
            section(list, "单个手势（每个都能单独关，立即生效）");
            hostChoice(list, host, "从最下边往上划：返回", "从屏幕最下边一小条往上划，相当于返回键。和应用自己的上划冲突时可以关掉，或者用下一项只在某些应用里关掉。", "G_EDGE_BACK", ONOFF_L, ONOFF_V, "1");
            hostChoice(list, host, "这些应用里不用上划返回", "微信读书在阅读页上划会呼出底部工具栏。这些应用在前台时，底边上划直接交给应用（含三段模式）；返回或回桌面可用顶部下拉面板或两指左右滑。", "G_BACK_EXCLUDE", EXCL_L, EXCL_V, "com.tencent.weread.eink,com.tencent.weread");
            hostChoice(list, host, "滚动的应用里翻页键翻一整屏", "微信文章、知乎、小红书、浏览器这类只能上下滑的应用：按实体翻页键或双击机身时往下滚一屏（蓝牙翻页器暂不支持），停稳了再刷新，不带惯性。关掉就照常发音量键。",
                "G_SCROLL_APPS", ONOFF_L, new String[] { "none", BlocksSettings.SCROLL_APPS }, BlocksSettings.SCROLL_APPS);
            if ("1".equals(host.get("PAGE_KEYS_HW"))) {
                hostChoice(list, host, "翻转实体翻页键", "对调上下实体翻页键方向：开 = 上键下一页、下键上一页；关 = 上键上一页、下键下一页（立即生效）。", "PAGE_KEYS_SWAP", ONOFF_L, ONOFF_V, "0");
            }
            if ("1".equals(host.get("ACCEL_HW"))) {
                hostChoice(list, host, "重力自动翻转（0° / 180°）", "左右手翻转自动倒屏，实体翻页键同步对调。", "KFB_AUTO_ROTATE", ONOFF_L, ONOFF_V, "1");
            }
            hostChoice(list, host, "底边分三段", "开：从最下边的左、中、右三分之一往上划分别做下面三项，往上划后停住不动做“上划停住”。关：整条底边上划都是返回。要上面的“从最下边往上划”开着。",
                "G_EDGE_THIRDS", ONOFF_L, ONOFF_V, "1");
            hostChoice(list, host, "　左段上划", "默认：当前应用的显示设置（应用优化；在桌面上打开面板）。", "G_EB_L", ACT_L, ACT_V, "appopt");
            hostChoice(list, host, "　中段上划", "默认：回到桌面。", "G_EB_M", ACT_L, ACT_V, "home");
            hostChoice(list, host, "　右段上划", "默认：返回。", "G_EB_R", ACT_L, ACT_V, "back");
            hostChoice(list, host, "　上划后停住", "往上划，手指停住不动一会儿再松开。默认：切换应用（最近任务）。选“不做操作”时三段一划到就生效，不用等松手。", "G_EB_HOLD", ACT_L, ACT_V, "switch");
            hostChoice(list, host, "　停住多久", "停住不动这么久算“上划停住”。", "G_EB_HOLD_MS", HOLD_MS_L, HOLD_MS_V, "500");
            hostChoice(list, host, "从最上边往下划：打开面板", "亮度、色温、通知、关机。", "G_EDGE_PANEL", ONOFF_L, ONOFF_V, "1");
            hostChoice(list, host, "两根手指轻点：清除残影", "整屏刷新一次。", "G_TWO_TAP", ONOFF_L, ONOFF_V, "1");
            hostChoice(list, host, "两根手指同时点对角：截图", "左上和右下，或者右上和左下，和 Kindle 自带的截图手势一样。图片存在 Screenshots 文件夹。", "G_DIAG_SHOT", ONOFF_L, ONOFF_V, "1");
            hostChoice(list, host, "两根手指长按 2 秒：反色", "白字黑底 / 黑字白底切换。", "G_TWO_LONG", ONOFF_L, ONOFF_V, "1");
            hostChoice(list, host, "两根手指左右滑：返回", "相当于返回键。", "G_TWO_BACK", ONOFF_L, ONOFF_V, "1");
            hostChoice(list, host, "边缘滑动灵敏度", "从屏幕底边上划返回、顶边下划开面板。高：靠近边缘一点、滑一小段就算；低：必须贴着边、滑得更长，不容易误触。", "G_EDGE_SENS",
                new String[] { "低", "标准", "高" }, new String[] { "0", "1", "2" }, "1");
            hostChoice(list, host, "两根手指上下滑：亮度 / 色温", "双指同向连续上下滑动平滑调光（防缩放误触）。左亮右暖 = 左半屏调亮度、右半屏调色温，也可固定全屏只调亮度或暖光。", "G_TWO_SLIDE",
                new String[] { "左亮右暖", "仅调亮度", "仅调暖光", "关" }, new String[] { "1", "light", "warmth", "0" }, "1");
            section(list, "四角长按");
            hostChoice(list, host, "左上角长按", "长按屏幕左上角约 2 秒触发指定动作。", "G_TL", ACT_L, ACT_V, "none");
            hostChoice(list, host, "右上角长按", "长按屏幕右上角约 2 秒触发指定动作。", "G_TR", ACT_L, ACT_V, "none");
            hostChoice(list, host, "左下角长按", "长按屏幕左下角约 2 秒触发指定动作。", "G_BL", ACT_L, ACT_V, "kindle");
            hostChoice(list, host, "右下角长按", "长按屏幕右下角约 2 秒触发指定动作。", "G_BR", ACT_L, ACT_V, "none");
            if ("1".equals(host.get("STYLUS_HW"))) {   // 带电磁笔的机型（KS / KS3 / KSC）：笔当手指（R7）
                section(list, "手写笔");
                hostChoice(list, host, "笔当手指", "微信读书这类不认手写笔的应用里也能用笔点、划、翻页（当成手指，没有压感；开着时极速墨迹不画）。关：安卓拿到原始的笔，和以前一样。", "G_PEN", ONOFF_L, ONOFF_V, "0");
                hostChoice(list, host, "笔的侧键", "笔当手指时，按一下笔侧面的按键做什么。", "G_PEN_BTN",
                    new String[] { "返回", "下一页", "上一页", "无" }, new String[] { "back", "pagedown", "pageup", "none" }, "back");
            }
            break;
        case CAT_APPS:
            section(list, "应用");
            localSwitch(list, "应用列表里显示“软件商店”", "经典风格应用列表最前面的软件商店格子。关掉后右上角菜单里仍然能打开。", "grid_store", true);
            localSwitch(list, "应用列表里显示“Vera 阅读”", "本地书库的图标，和微信读书这些应用放在一起，点开就是书库。长按可以换图标、改名字。", READER_ICON_KEY, true);
            localSwitch(list, "应用列表里显示“统计”", "经典风格应用列表里的使用统计格子。关掉后在 我的设备 里仍然能打开。", "grid_stats", true);
            action(list, "软件商店", "安装和更新为墨水屏挑过的应用。", "打开", new View.OnClickListener() {
                @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, StoreActivity.class)); overridePendingTransition(0, 0); }
            });
            localSwitch(list, "用社区推荐的应用设置", "第一次打开一个没调过的应用时，自动用同机型用户最常用的那套刷新、对比度设置（至少 3 人用过才推荐）。", CommunityProf.USE_KEY, true);
            localSwitch(list, "匿名分享我的应用设置", "调好一个应用的显示设置后，匿名上传应用包名、机型和设置值，帮同机型的人少调一遍。不传账号和别的信息。", CommunityProf.SHARE_KEY, false);
            localChoice(list, "后台保留应用", "前台以外最多留几个自己装的应用在后台，多出来的（最久没用的）在换应用 3 秒后停掉，省内存。长按应用选了「保持后台」的不算。",
                Cleaner.LIMIT_KEY, Cleaner.LIMIT_L, 0, Cleaner.defaultLimit());
            section(list, "输入");
            action(list, "输入法", "启用并切换到 Vera 输入法：中文拼音、英文、候选词。安装好输入法后点这里一次即可；以后点输入框会自动弹出。", "启用", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try { pm.getPackageInfo("com.veradroid.ime", 0); }
                    catch (Exception e) { say("还没安装 Vera 输入法（VeraIME.apk）"); return; }
                    final String veraIme = "com.veradroid.ime/.VeraImeService";
                    String enabledRaw = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_INPUT_METHODS);
                    java.util.LinkedHashSet<String> enabled = new java.util.LinkedHashSet<String>();
                    boolean hasVera = false;
                    if (enabledRaw != null && enabledRaw.length() > 0) {
                        for (String part : enabledRaw.split(":")) {
                            String entry = part.trim();
                            if (entry.length() == 0) continue;
                            enabled.add(entry);
                            int semi = entry.indexOf(';');
                            String base = semi >= 0 ? entry.substring(0, semi) : entry;
                            if (veraIme.equals(base)) hasVera = true;
                        }
                    }
                    if (!hasVera) enabled.add(veraIme);
                    StringBuilder sb = new StringBuilder();
                    for (String entry : enabled) {
                        if (sb.length() > 0) sb.append(':');
                        sb.append(entry);
                    }
                    Settings.Secure.putString(getContentResolver(), Settings.Secure.ENABLED_INPUT_METHODS, sb.toString());
                    Settings.Secure.putString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD, veraIme);
                    InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (im != null) im.showInputMethodPicker();
                    say("已启用 Vera 输入法；点输入框试试");
                }
            });
            break;
        case CAT_SYS:
            // 界面语言：方块风格在“我的 › 模式”里已经有一行，这里不重复；经典风格以前没有地方改。搜索索引按经典页建，所以也收得到
            // （以前只有方块那一行，不经过 row()，搜 “Language” 找不到，走查 12-23）
            if (!bs) action(list, BlocksHome.LANG_TITLE, "当前：" + L.NAMES[BlocksHome.langIndex(this)] + "。", "选择", new View.OnClickListener() {
                @Override public void onClick(View v) { BlocksHome.langDialog(HomeActivity.this); }
            });
            section(list, "账号与更新");
            boolean isBound = Token.isBound(this);
            String boundUser = isBound ? Token.boundUser(this) : "";
            action(list,
                isBound ? "账号绑定" : "绑定账号",
                isBound
                    ? ("已绑定" + (boundUser.length() > 0 ? "（账号：" + boundUser + "）" : "") + " · 设备 ID：" + Update.deviceId(this) + "。点击查看状态、重新绑定或解除本地绑定。")
                    : "在网站“我的设备”生成 6 位绑定码，填到这里；绑定后可以在后台看到机器和版本。",
                isBound ? "已绑定" : "绑定",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { accountBindEntry(); }
                });
            action(list, "检查完整系统更新", "检查最新 VeraDroid 整机版本；有新版本先列出更新内容，再由你选“更新”或“以后再说”。有增量补丁时只下载变了的部分。系统更新会短暂退出 Android。", "检查", new View.OnClickListener() {
                @Override public void onClick(View v) { fullUpdateDialog(); }
            });
            if (SysUpdate.rollbackTo() != null) action(list, "回到上一版", "刚更新的版本有问题时，换回更新前的 " + SysUpdate.rollbackTo() + "。只换系统程序，书和应用数据不动；旧版本在更新后保留一天。", "回退", new View.OnClickListener() {
                @Override public void onClick(View v) { SysUpdate.rollbackDialog(HomeActivity.this); }
            });
            action(list, "自动更新", "自动安装：在你回到 Kindle、不用 Android 时自动装新版本（默认）；只提醒：发现新版本时在桌面列出更新内容，由你决定装不装；关闭：只在你自己检查时更新。当前：" + SysUpdate.MODE_L[SysUpdate.mode()] + "。",
                "选择", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    new VeraDialog.Builder(HomeActivity.this).title("自动更新").items(SysUpdate.MODE_L, new VeraDialog.OnPick() {
                        @Override public void onPick(int which) {
                            SysUpdate.setMode(HomeActivity.this, which, new View.OnClickListener() { @Override public void onClick(View x) { showSettings(); } });
                        }
                    }).selected(SysUpdate.mode()).negative("取消", null).show();
                }
            });
            action(list, "更新通道", "选择接收正式版（稳定推荐）或测试版（抢先体验）的系统与桌面更新。当前：" + SysUpdate.CH_L[SysUpdate.channelIndex()] + "。",
                "选择", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    SysUpdate.chooseChannel(HomeActivity.this, new Runnable() { @Override public void run() { showSettings(); } });
                }
            });
            action(list, "更新前备份", BackupActivity.desc(), "选择", new View.OnClickListener() {
                @Override public void onClick(View v) { BackupActivity.choose(HomeActivity.this, new Runnable() { @Override public void run() { showSettings(); } }); }
            });
            action(list, "已备份的数据", "更新前的备份放在 Kindle 上，占多少地方、哪天做的；不要的可以删掉。", "查看", new View.OnClickListener() {
                @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, BackupActivity.class)); }
            });
            action(list, "设置备份与恢复", "把桌面和阅读器的设置备份到官网账号（每天自动一次）；重装或换机后一键恢复。要先绑定账号。", "打开", new View.OnClickListener() {
                @Override public void onClick(View v) { SettingsSync.showDialog(HomeActivity.this); }
            });
            section(list, "系统与存储");
            action(list, "系统与性能", "Wi-Fi 省电、小内存模式、Kindle 界面怎么处置、应用预编译（进度和“全部优化”）。", "打开", new View.OnClickListener() {
                @Override public void onClick(View v) { HostSettingsActivity.open(HomeActivity.this, "system"); }
            });
            action(list, "存储空间", "查看 Android 容器的磁盘容量与已用空间，支持调整上限与按需自动扩容。", "查看", new View.OnClickListener() {
                @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, StorageActivity.class)); }
            });
            section(list, "时间");
            tzChoice(list, host);
            hostChoice(list, host, "时间制式", "跟随 Kindle：与原系统一致；也可以固定成 24 小时或 12 小时制。", "TIME_12_24", BlocksSettings.TIME_L, BlocksSettings.TIME_V, "auto");
            section(list, "日志");
            action(list, "保存完整系统日志", "保存 Kindle dmesg、Android 全部 logcat buffer、所有 dumpsys、getprop、settings、网络、进程和挂载信息到 Diagnostics。日志里可能有打开过的网址和书名。", "保存", new View.OnClickListener() {
                @Override public void onClick(View v) { HostLink.cmd("diag"); ((TextView) v).setText(L.t("已保存")); }
            });
            action(list, "上传完整系统日志", "保存并上传诊断包，按设备 ID 存服务器。" + DiagConsent.CONTENTS, "上传", new View.OnClickListener() {
                @Override public void onClick(View v) { watchUpload("日志已上传"); HostLink.cmd("diag-upload"); VeraToast.show(HomeActivity.this, "已开始上传日志…"); }
            });
            action(list, "桌面崩溃时上传诊断包", "当前：" + DiagConsent.label(this) + "。没选过时不上传，下次打开桌面时问你。", "更改", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    DiagConsent.ask(HomeActivity.this, false, new Runnable() { @Override public void run() { showSettings(); } });
                }
            });
            section(list, "恢复与卸载");
            action(list, "恢复默认设置", "显示、手势、系统和桌面设置回到默认值。已安装的应用和数据不受影响。", "恢复", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    confirm("恢复默认设置？", "显示、手势、系统和桌面设置都会回到默认值。", new Runnable() { @Override public void run() {
                        prefs.edit()
                            .remove("cols").remove("sort").remove("size").remove("flashui").remove("iconstyle")
                            .remove("wallmode").remove("wallpaperdim").remove(Blocks.WALLCARD_KEY).remove("navmode").remove("clock12")
                            .remove("ui_expert").remove("blk_simple").remove("blk_quick").remove("blk_readers").remove(ReaderList.SEEN_KEY).remove(BlocksCards.KEY)
                            .remove("blk_anim").remove("blk_density").remove("quick").remove("panelname").remove("name")
                            .remove("font_weight").remove("statusbar").remove(MiniStatusService.KEY_ON).remove(MiniStatusService.KEY_POS)
                            .remove(MiniStatusService.KEY_CLOCK).remove(MiniStatusService.KEY_SIZE).remove(MiniStatusService.KEY_FRAME).remove("onehand").remove("library")
                            .commit();
                        NavBarService.apply(HomeActivity.this);   // 导航方式回到“手势”：下面又把手势打开了，按键条不能还留着
                        StatusBarService.refresh(HomeActivity.this);
                        MiniStatusService.sync(HomeActivity.this, true);
                        // 不写死数值：KEY=default 让宿主删掉用户改过的值，回到宿主的默认（含机型默认，比如 PW5 的抖动关、REAGL 50%）。
                        // 以前这里写 KFB_DITHER=3 等固定值，把 PW5 的机型默认又盖回去了。
                        StringBuilder r = new StringBuilder();
                        for (String k : RESET_KEYS) r.append(k).append("=default\n");
                        HostLink.settings(r.toString());
                        handler.postDelayed(new Runnable() { @Override public void run() { showSettings(); changed(); } }, 1200);
                    } });
                }
            });
            action(list, "清理残留空间", "清掉更新、卸载、安装失败后留下的没用的占用（旧系统备份、残留的系统盘镜像等），完成后显示 Kindle 可用空间。书、应用数据和备份都不动。", "清理", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    final long t0 = System.currentTimeMillis() / 1000;
                    say("正在清理残留空间…");
                    HostLink.cmd("reclaim");
                    final int[] n = {0};
                    handler.postDelayed(new Runnable() {
                        @Override public void run() {
                            Map<String, String> r = HostLink.kv(HostLink.CTL + "reclaim.result");
                            long t1 = 0;
                            try { t1 = Long.parseLong(r.get("time")); } catch (Exception ignored) { }
                            if (t1 >= t0) { say("已清理 " + r.get("mb") + " MB，Kindle 可用空间 " + r.get("free") + " MB"); }
                            else if (++n[0] < 20) { handler.postDelayed(this, 3000); }
                            else { say("清理还没有结束，稍后在 veradroid/logs/reclaim.log 里看结果"); }
                        }
                    }, 3000);
                }
            });
            action(list, "卸载 VeraDroid", "退出 Android，删除 VeraDroid 系统和 Android 数据；Books、书和绑定 token 保留。需要重新安装才能使用。", "卸载", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    confirm("卸载 VeraDroid？", "会退出 Android 并删除系统/Android 应用数据。Books 和绑定 token 保留。", new Runnable() {
                        @Override public void run() { say("正在卸载…"); HostLink.cmd("uninstall"); }
                    });
                }
            });
            break;
        default:
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            String ver = "0.0";
            try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) { }
            String sysV = SysUpdate.current();
            info(list, sysV != null ? "VeraDroid " + sysV + "（桌面 " + ver + "）" : "VeraDroid " + ver, "作者：ajie · wenjin.jp"
                + "\nAndroid " + Build.VERSION.RELEASE + " · " + Build.MODEL
                + "\n内存 " + (mi.totalMem / (1024 * 1024)) + " MB，可用 " + (mi.availMem / (1024 * 1024)) + " MB"
                + "\n\n开源字体：霞鹜文楷（SIL OFL 1.1）\n繁简字表：OpenCC（Apache 2.0）");
            action(list, "阅读档案", "阅读时长、日历、成就和读书票。", "打开", new View.OnClickListener() {
                @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, JournalActivity.class)); }
            });
            action(list, "使用统计", "仅在本地统计电量变化与各应用使用时长，不会上传任何数据。", "查看", new View.OnClickListener() {
                @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, StatsActivity.class)); }
            });
            action(list, "问题反馈", "写几句遇到的问题，连同完整系统日志一起上传给开发者。点“提交”之前不会发送任何内容。", "反馈", new View.OnClickListener() {
                @Override public void onClick(View v) { feedbackDialog(); }
            });
            action(list, "我的反馈", "在这台 Kindle 上提交过的反馈：编号、处理进度和开发者的回复。", "查看", new View.OnClickListener() {
                @Override public void onClick(View v) { MyFeedback.show(HomeActivity.this); }
            });
        }
    }

    /** 分类列表里的一行：图标、名称、一句说明、右边一个 ›；整行可点。 */
    private void category(LinearLayout list, final int idx, String name, String hint) {
        if (bs) {
            bAdd(list, Blocks.navRow(this, name, hint, new View.OnClickListener() { @Override public void onClick(View v) { if (blocks != null) blocks.openCat(idx); } }));
            return;
        }
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(4), dp(18), 0, dp(18));
        r.addView(new Icons.IconView(this, CAT_ICON[idx]), new LinearLayout.LayoutParams(dp(26), dp(26)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), 0, dp(8), 0);
        col.addView(text(name, 19, false));   // 分类名常规字重：一列八个粗体标题太黑
        TextView h = text(hint, 13, false);
        h.setPadding(0, dp(3), 0, 0);
        h.setSingleLine(true);
        h.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(h);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(new Icons.IconView(this, Icons.Kind.CHEV_R), new LinearLayout.LayoutParams(dp(22), dp(22)));
        r.setClickable(true);
        r.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openSettingsCat(idx); changed(); }
        });
        Ui.fast(r);
        list.addView(r);
        list.addView(Ui.rule(this, 1, Color.BLACK));
    }

    /** 设置页右上角的菜单（Kindle 设置页的三点菜单：更新、设备信息、重启）。 */
    private void settingsMenu() {
        new VeraDialog.Builder(this).items(new String[] { "检查系统更新", "设备信息", "重启系统", "回到 Kindle", "关机…" }, new VeraDialog.OnPick() {
            @Override public void onPick(int which) {
                switch (which) {
                case 0: fullUpdateDialog(); break;
                case 1: openSettingsCat(CAT_ABOUT); changed(); break;
                case 2: confirm("重启系统？", "正在运行的应用会被关闭。", new Runnable() { @Override public void run() { RestartCover.restart(HomeActivity.this); } }); break;
                case 3: exitToKindle(); break;   // 和顶栏、电源菜单一样看“回到 Kindle 前确认”开关（2.0.199 走查：这里直接退出）
                default: powerMenu(); break;
                }
            }
        }).show();
    }

    // ------------------------------------------------------------------ wireless transfer tab

    private TextView xferInfo;

    private boolean isXferVisible() {
        if (xferInfo == null) return false;
        if (blocks != null && Blocks.on(this)) return !inSettings && blocks.current() == BlocksHome.catKey(CAT_XFER_);
        return inSettings && tab == CAT_XFER;
    }

    void syncXferTick() {
        handler.removeCallbacks(xferTick);
        if (resumed && isXferVisible()) handler.postDelayed(xferTick, 4000);
    }

    private final Runnable xferTick = new Runnable() {
        @Override public void run() {
            if (!resumed || !isXferVisible()) return;
            HostLink.cmd("status");
            handler.postDelayed(new Runnable() { @Override public void run() { updateTransferInfo(); } }, 600);
            handler.postDelayed(this, 4000);
        }
    };

    void updateTransferInfo() {
        if (xferInfo == null) return;
        Transfer t = Transfer.get(this);
        StringBuilder sb = new StringBuilder();
        if (t.running()) {
            Map<String, String> st = HostLink.kv(HostLink.CTL + "status");
            String ip = st.get("lanip");
            sb.append(ip == null || ip.length() == 0 ? L.t("正在获取地址…（一直这样的话，请先把 Kindle 连上 Wi-Fi）") : "http://" + ip + ":" + t.port());
            sb.append("\nPIN  ").append(t.pin());
            String work = t.statusText();
            if (work.length() > 0) sb.append("\n\n").append(work.trim());
            else if (t.received() > 0) sb.append("\n\n").append(L.f("已收到 {0} 个文件", t.received()));
        } else {
            sb.append(L.t("已关闭"));
        }
        String info = sb.toString();   // 各段在上面翻好了
        if (!info.equals(String.valueOf(xferInfo.getText()))) xferInfo.setText(info);
        // 第二十四轮：方块风格关着时不再单独一行粗体“已关闭”（开关本身就看得出关着），开着才露出地址和 PIN
        if (bs && xferInfo.getParent() instanceof View) {
            int vis = t.running() ? View.VISIBLE : View.GONE;
            View bx = (View) xferInfo.getParent();
            if (bx.getVisibility() != vis) {
                bx.setVisibility(vis);
                if (bx.getParent() instanceof ViewGroup) {   // 它上面那道细线也一起收（不然两道线叠成一道粗线）
                    ViewGroup pg = (ViewGroup) bx.getParent();
                    int i = pg.indexOfChild(bx);
                    if (i > 0) pg.getChildAt(i - 1).setVisibility(vis);
                }
            }
        }
    }

    private void buildTransfer(LinearLayout list) {
        final Transfer t = Transfer.get(this);
        LinearLayout r = row(list, "手机管理网页", "手机和 Kindle 连同一个 Wi-Fi，在手机浏览器打开下面的地址，输入 PIN，就能传书、装应用（APK 自动安装）、管理文件和应用、改设置，也能粘贴 http(s) 直链下载。");
        Icons.Toggle.Listener xl = new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) {
                if (on) {
                    t.setIdleMinutes(prefs.getInt("xfer_idle", 30));
                    if (!t.start()) say("打不开传输服务：" + t.lastError());
                } else t.stop();
                HostLink.cmd("status");
                handler.postDelayed(new Runnable() { @Override public void run() { showSettings(); } }, 900);
            }
        };
        ((LinearLayout) r.getTag()).addView(bs ? new Blocks.Switch(this, t.running(), xl) : new Icons.Toggle(this, t.running(), xl));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(10), 0, dp(10));
        box.setBackground(Ui.frame(this, false));
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        xferInfo = bs ? Ui.text(this, "", 20, true) : text("", 22, true);
        box.addView(xferInfo);
        if (bs) { box.setBackground(null); box.setPadding(0, dp(10), 0, dp(12)); bAdd(list, box); }
        else {
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.topMargin = dp(8); bp.bottomMargin = dp(8);
            list.addView(box, bp);
            list.addView(Ui.rule(this, 1, Color.BLACK));
        }

        LinearLayout ri = row(list, "自动关闭", "没人用满这么久就自动关掉，省电也更安全。");
        final String[] idleL = { "15 分钟", "30 分钟", "1 小时" };
        final int[] idleV = { 15, 30, 60 };
        int cur = 1;
        for (int i = 0; i < idleV.length; i++) if (idleV[i] == prefs.getInt("xfer_idle", 30)) cur = i;
        if (bs) {
            ((LinearLayout) ri.getTag()).addView(bStepper(idleL, cur, new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) { prefs.edit().putInt("xfer_idle", idleV[i]).commit(); t.setIdleMinutes(idleV[i]); }
            }));
        } else {
        final int[] at = { cur };
        final ValueButton vb = valueButton(idleL[cur], null);
        vb.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                at[0] = (at[0] + 1) % idleV.length;
                vb.setText(idleL[at[0]]);
                prefs.edit().putInt("xfer_idle", idleV[at[0]]).commit();
                t.setIdleMinutes(idleV[at[0]]);
            }
        });
        ((LinearLayout) ri.getTag()).addView(vb);
        }

        updateTransferInfo();
        action(list, "从手机管理 VeraDroid", "单独一页大字显示地址、PIN 和二维码：手机扫一扫，就能传书、装应用、管文件和设置。", "打开", new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, TransferActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)); overridePendingTransition(0, 0); }
        });
        // 无线调试（adb）：默认关，只认传书网页里添加过的电脑公钥，30 分钟后自动关（AdbWifi / 宿主 webadmin.sh）
        LinearLayout ra = row(list, "无线调试 (adb)", AdbWifi.DESC);
        Icons.Toggle.Listener al = new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) {
                AdbWifi.set(HomeActivity.this, on, 30, new Runnable() { @Override public void run() { showSettings(); } });
            }
        };
        ((LinearLayout) ra.getTag()).addView(bs ? new Blocks.Switch(this, AdbWifi.on(), al) : new Icons.Toggle(this, AdbWifi.on(), al));
    }

    private LinearLayout row(LinearLayout list, String title, String desc) {
        if (sIndex != null) sIndex.add(new String[] { String.valueOf(tab), sSection == null ? "" : sSection, title, desc == null ? "" : desc });
        if (bs) return bRow(list, title, desc);
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, dp(12), 0, dp(12));
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(text(title, 20, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.setTag(top);
        r.addView(top);
        if (desc != null && desc.length() > 0) {
            TextView d = text(desc, 14, false);
            d.setTextColor(Color.BLACK);
            d.setPadding(0, dp(4), dp(8), 0);
            d.setMaxLines(3);   // 说明文字不再截成一行
            d.setEllipsize(android.text.TextUtils.TruncateAt.END);
            r.addView(d);
        }
        wholeRowOnAdd(r, top);
        list.addView(r);
        list.addView(Ui.rule(this, 1, Color.BLACK));
        return r;
    }

    /** A list of gestures, each with a small line icon in front. */
    private void gestureRow(LinearLayout list, String title, Icons.Kind[] kinds, String[] texts) {
        LinearLayout r = row(list, title, null);
        for (int i = 0; i < texts.length; i++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(0, dp(6), 0, dp(6));
            line.addView(new Icons.IconView(this, kinds[i]), new LinearLayout.LayoutParams(dp(30), dp(30)));
            TextView t = text(texts[i], 16, false);
            t.setPadding(dp(14), 0, 0, 0);
            line.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            r.addView(line);
        }
    }

    private void info(LinearLayout list, String title, String body) {
        if (bs) {
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setPadding(0, dp(12), 0, dp(12));
            c.addView(Ui.text(this, title, 18, true));
            TextView d = Ui.text(this, body, 15, false);
            d.setPadding(0, dp(6), 0, 0);
            c.addView(d);
            bAdd(list, c);
            return;
        }
        LinearLayout r = row(list, title, null);
        TextView d = text(body, 16, false);
        d.setPadding(0, dp(6), 0, 0);
        r.addView(d);
    }

    private void action(LinearLayout list, String title, String desc, String label, View.OnClickListener l) {
        LinearLayout r = row(list, title, desc);
        if (bs && l != null && ROW_NAV.contains(label)) {   // 第二十三轮：方块风格里“打开 / 选择 / 查看…”只是进下一级——不再每行一个一样的胶囊，改成“当前值 ›”，点整行（Kindle / reMarkable 的设置页都这样）
            final View.OnClickListener go = l;
            final LinearLayout row0 = r;
            LinearLayout tail = new LinearLayout(this);
            tail.setGravity(Gravity.CENTER_VERTICAL);
            String cur = currentOf(desc);
            if (cur != null) {
                TextView tv = Ui.text(this, cur, 15, false);
                tv.setSingleLine(true);
                tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                tv.setMaxWidth(dp(240));
                tail.addView(tv);
            }
            LinearLayout.LayoutParams ilp = Blocks.lp(dp(20), dp(20));
            ilp.leftMargin = dp(8);
            tail.addView(new Icons.IconView(this, Icons.Kind.CHEV_R), ilp);
            tail.setMinimumHeight(dp(48));
            ((LinearLayout) r.getTag()).addView(tail);
            wholeRow(r, new Runnable() { @Override public void run() { go.onClick(row0); } });
            return;
        }
        View b = bs ? Blocks.button(this, label, false, l) : button(label, l);
        ((LinearLayout) r.getTag()).addView(b);
        if (l != null && !ROW_TAP_SKIP.contains(label)) wholeRow(r, clickOf(b));   // 打开 / 选择 / 修改…：点整行也行（#138）
    }

    /** A choice kept in this app: tap the value for the next one; the page is drawn again so everything follows at once. */
    private void localChoice(LinearLayout list, String title, String desc, final String key, final String[] labels, final int offset, int def) {
        LinearLayout r = row(list, title, desc);
        int cur = Math.max(0, Math.min(labels.length - 1, prefs.getInt(key, def) - offset));
        if (bs) {
            ((LinearLayout) r.getTag()).addView(bStepper(labels, cur, new Blocks.Stepper.Listener() {
                @Override public void onStep(int next) { localPicked(key, next + offset); }
            }));
            return;
        }
        final ValueButton vb = valueButton(labels[cur], null);
        vb.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int c = Math.max(0, prefs.getInt(key, def(key)) - offset);
                int next = (c + 1) % labels.length;
                prefs.edit().putInt(key, next + offset).apply();
                // 只有“文字与图标大小”会改变整页排版，才需要重建；其余只换按钮上的字，
                // 不再每点一次就把整页重画（墨水屏上就是一次整屏刷新）。
                if ("size".equals(key)) showSettings(); else vb.setText(labels[next]);
                // 壁纸 / 图标的样子变了：趁还在设置页，在后台先做好，回主页时直接用
                if ("wallmode".equals(key) || "wallpaperdim".equals(key)) Theme.prepareAsync(HomeActivity.this, null);
                if ("iconstyle".equals(key) || "size".equals(key)) reload();
                if (MiniStatusService.KEY_POS.equals(key) || MiniStatusService.KEY_SIZE.equals(key)) MiniStatusService.sync(HomeActivity.this, true);
            }
        });
        ((LinearLayout) r.getTag()).addView(vb);
    }

    /** 选了某个本应用的选项（方块风格的步进器）：和经典的点一下换下一个做同样的事。 */
    private void localPicked(String key, int value) {
        prefs.edit().putInt(key, value).apply();
        if (MiniStatusService.KEY_POS.equals(key) || MiniStatusService.KEY_SIZE.equals(key)) MiniStatusService.sync(this, true);
        if ("size".equals(key)) showSettings();
        if ("wallmode".equals(key) || "wallpaperdim".equals(key)) Theme.prepareAsync(HomeActivity.this, null);
        if (Blocks.WALLCARD_KEY.equals(key) && blocks != null) blocks.invalidate(BlocksHome.HOME);
        if ("iconstyle".equals(key) || "size".equals(key)) reload();
    }

    /** 界面风格：经典（照 Kindle）/ 方块（底部四个标签、卡片式首页）。 */
    private void styleChoice(LinearLayout list) {
        LinearLayout r = row(list, "界面风格", "经典：照 Kindle 的主页和书库。方块：底部 首页 / 文件 / 应用 / 我的 四个标签，首页是可以自己挑的卡片（继续阅读、天气、日历……）。");
        final boolean on = Blocks.on(this);
        if (bs) {
            ((LinearLayout) r.getTag()).addView(new Blocks.Stepper(this, new String[] { "经典", "方块" }, on ? 1 : 0, new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) {
                    String st = i == 1 ? "blocks" : "classic";
                    setStyle(st);
                    UiMode.guide(HomeActivity.this, i == 1 ? "已切换为方块风格" : "已切换为经典风格");
                }
            }).wrap());
            return;
        }
        ((LinearLayout) r.getTag()).addView(valueButton(on ? "方块" : "经典", new View.OnClickListener() {
            @Override public void onClick(View v) {
                setStyle(on ? "classic" : "blocks");
                UiMode.guide(HomeActivity.this, on ? "已切换为经典风格" : "已切换为方块风格");
            }
        }));
    }

    /** 方块外观风格（#362）：线框方格（默认圆角极简线框）/ 硬块阴影（2.0.88 经典直角 + 实黑硬阴影）。 */
    private void blockStyleChoice(LinearLayout list) {
        LinearLayout r = row(list, "方块外观", "线框方格：默认圆角极简线框。硬块阴影：2.0.88 经典直角黑框 + 实心纯黑硬阴影，高对比、零灰阶残影。");
        final int cur = BlockTheme.indexOf(Blocks.blockStyle(this));
        if (bs) {
            ((LinearLayout) r.getTag()).addView(new Blocks.Stepper(this, Blocks.BLOCK_STYLE_L, cur, new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) {
                    String v = BlockTheme.valueAt(i);
                    setBlockStyle(v);
                    UiMode.guide(HomeActivity.this, BlockTheme.isShadow(v) ? "已切换为硬块阴影风格" : "已切换为线框方格风格");
                }
            }).wrap());
            return;
        }
        ((LinearLayout) r.getTag()).addView(valueButton(Blocks.BLOCK_STYLE_L[cur], new View.OnClickListener() {
            @Override public void onClick(View v) {
                String next = BlockTheme.valueAt(cur == 0 ? 1 : 0);
                setBlockStyle(next);
                UiMode.guide(HomeActivity.this, BlockTheme.isShadow(next) ? "已切换为硬块阴影风格" : "已切换为线框方格风格");
            }
        }));
    }

    private static final String[] NAV_L = { "手势", "三大金刚键", "按键 + 手势" };

    /**
     * 反馈 #562：手势总开关关掉以后，如果既没有底部三大金刚键、也没有悬浮导航球，在全屏应用（微信读书）里就回不到桌面了。
     * 关手势时发现没有别的出路，就自动把悬浮导航球打开，并告诉用户。
     */
    private void exitGuard() {
        if (prefs.getInt("navmode", 0) != 0 || NavBallService.on(this)) return;   // 有底部按键，或者导航球本来就开着
        prefs.edit().putBoolean(NavBallService.KEY_ON, true).commit();
        NavBallService.apply(this);
        navBallShow(true);   // 同一页上“悬浮导航球”那一行跟着显示“开”（走查 12-23：球开了，这一行还写着“关”）
        say("手势关掉以后在全屏应用里回不到桌面，已自动打开悬浮导航球");
    }

    /** 手势总开关现在是不是关着（宿主发布的设置；读不到当作开着）。 */
    private boolean gesturesOff() {
        try { return "0".equals(HostLink.kv(HostLink.KFB + "settings").get("KFB_GESTURES")); } catch (Throwable t) { return false; }
    }

    private static final String[] BALL_L = { "关", "开" };
    /** 设置页上“悬浮导航球”那一行现在用的控件（两种界面风格各一种），别处改了开关时用来把显示改对。 */
    private Blocks.Stepper navBallStepper;
    private ValueButton navBallValue;
    private int[] navBallAt;
    private void navBallShow(boolean on) {
        try {
            if (navBallStepper != null) navBallStepper.show(on ? 1 : 0);
            if (navBallValue != null) navBallValue.setText(BALL_L[on ? 1 : 0]);
            if (navBallAt != null) navBallAt[0] = on ? 1 : 0;
        } catch (Throwable ignored) { }
    }
    /** 悬浮导航球（对标清单：文石导航球）：屏幕边上一个可拖动的小圆点，点开是 返回 / 主页 / 多任务 / 整屏刷新 / 下拉面板。 */
    private void navBallChoice(LinearLayout list) {
        LinearLayout r = row(list, "悬浮导航球", "屏幕边上放一个可以拖动的小圆点，点一下展开 返回 / 主页 / 多任务 / 整屏刷新 / 下拉面板，记不住手势时用");
        final int[] at = { NavBallService.on(this) ? 1 : 0 };
        navBallAt = at; navBallStepper = null; navBallValue = null;
        if (bs) {
            navBallStepper = bStepper(BALL_L, at[0], new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) {
                    if (i != 1 && prefs.getInt("navmode", 0) == 0 && gesturesOff()) {
                        say("手势关着、也没有底部按键时不能关导航球，否则在全屏应用里回不到桌面");
                        navBallShow(true);   // 没关成：显示退回“开”
                        return;
                    }
                    prefs.edit().putBoolean(NavBallService.KEY_ON, i == 1).commit();
                    NavBallService.apply(HomeActivity.this);
                }
            });
            ((LinearLayout) r.getTag()).addView(navBallStepper);
            return;
        }
        final ValueButton vb = valueButton(BALL_L[at[0]], null);
        navBallValue = vb;
        vb.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (at[0] == 1 && prefs.getInt("navmode", 0) == 0 && gesturesOff()) {
                    say("手势关着、也没有底部按键时不能关导航球，否则在全屏应用里回不到桌面");
                    return;
                }
                at[0] = 1 - at[0];
                prefs.edit().putBoolean(NavBallService.KEY_ON, at[0] == 1).commit();
                vb.setText(BALL_L[at[0]]);
                NavBallService.apply(HomeActivity.this);
            }
        });
        ((LinearLayout) r.getTag()).addView(vb);
    }

    /** 导航方式：手势（默认）/ 底部三大金刚键（返回 / 主页 / 多任务）/ 两者都要。 */
    private void navModeChoice(LinearLayout list) {
        LinearLayout r = row(list, "导航方式", "手势：从下往上划返回、从上往下划打开面板。三大金刚键：屏幕底部显示 返回 / 主页 / 多任务，应用的显示区域会让出这一条，不会被挡住。");
        final int[] at = { Math.max(0, Math.min(2, prefs.getInt("navmode", 0))) };
        if (bs) {
            ((LinearLayout) r.getTag()).addView(bStepper(NAV_L, at[0], new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) {
                    prefs.edit().putInt("navmode", i).commit();
                    HostLink.settings("KFB_GESTURES=" + (i == 1 ? "0" : "1") + "\n");
                    NavBarService.apply(HomeActivity.this);
                }
            }));
            return;
        }
        final ValueButton vb = valueButton(NAV_L[at[0]], null);
        vb.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                at[0] = (at[0] + 1) % NAV_L.length;
                prefs.edit().putInt("navmode", at[0]).commit();
                vb.setText(NAV_L[at[0]]);
                // 只用按键时关掉其他手势（从最下边往上划的返回仍然保留）
                HostLink.settings("KFB_GESTURES=" + (at[0] == 1 ? "0" : "1") + "\n");
                NavBarService.apply(HomeActivity.this);
            }
        });
        ((LinearLayout) r.getTag()).addView(vb);
    }

    private int def(String key) { return "cols".equals(key) ? 3 : "size".equals(key) ? 1 : Cleaner.LIMIT_KEY.equals(key) ? Cleaner.defaultLimit() : "wallpaperdim".equals(key) ? 2 : 0; }

    private void localSwitch(LinearLayout list, String title, String desc, final String key, boolean def) {
        LinearLayout r = row(list, title, desc);
        Icons.Toggle.Listener tl = new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) {
                prefs.edit().putBoolean(key, on).commit();
                if (READER_ICON_KEY.equals(key) || "library".equals(key)) reload();
                if ("library".equals(key) && !on) {
                    // 书库关了：拆掉书库页、停止监听；主页下次显示时按新的设置重搭（homeSig 里含这个开关）
                    if (libPage != null && libPage.root().getParent() != null) ((ViewGroup) libPage.root().getParent()).removeView(libPage.root());
                    libPage = null;
                    if (libReady) { Lib.removeListener(libListener); libReady = false; }
                    if (mainTab == TAB_LIB) mainTab = TAB_HOME;
                }
                if ("statusbar".equals(key)) {
                    StatusBarService.syncPolicy(HomeActivity.this, on);
                    if (on) StatusBarService.start(HomeActivity.this);
                    else { StatusBarService.setSuppressed(false); StatusBarService.stop(HomeActivity.this); }
                    syncBar();   // 马上按新设置显示 / 让开，不用再拉一次下拉面板
                }
                if (MiniStatusService.KEY_ON.equals(key) || MiniStatusService.KEY_CLOCK.equals(key) || MiniStatusService.KEY_FRAME.equals(key) || "statusbar".equals(key)) MiniStatusService.sync(HomeActivity.this, true);
                if ("clock12".equals(key)) {
                    HostLink.settings("TIME_12_24=" + (on ? "12" : "24") + "\n");
                    refreshStatusNow();
                }
                if (Blocks.CAPS_KEY.equals(key) && blocks != null) { showSettings(); changed(); }
                if ((BlocksHome.NAV_FILES.equals(key) || BlocksHome.NAV_APPS.equals(key)) && blocks != null) { blocks.applyNavTabs(); changed(); }   // 英文小字：方块的页面要重搭
                if ("grid_store".equals(key) || "grid_stats".equals(key)) renderGrid();   // 应用网格按新的设置重画
                if (Lib.META_TITLE_KEY.equals(key)) Lib.setShowMeta(HomeActivity.this, on);
                if (Lib.SERIES_KEY.equals(key)) Lib.setGroupSeries(HomeActivity.this, on);
                if (Lib.HIDE_SYS_KEY.equals(key)) Lib.setHideSys(HomeActivity.this, on);   // #425   // R39   // R24：书库、继续阅读马上换成书名 / 文件名
            }
        };
        ((LinearLayout) r.getTag()).addView(bs ? new Blocks.Switch(this, prefs.getBoolean(key, def), tl) : new Icons.Toggle(this, prefs.getBoolean(key, def), tl));
    }

    /** A setting the host applies at once: tap the value for the next one. */
    /** 手动选时区的列表（值里的 , 代替 /：宿主的设置只收 [0-9A-Za-z._,]）。第一项 = 跟随 Kindle。 */
    static final String[] TZ_L = { "跟随 Kindle", "北京 / 上海 UTC+8", "东京 UTC+9", "首尔 UTC+9", "新加坡 UTC+8", "曼谷 UTC+7", "加尔各答 UTC+5:30", "迪拜 UTC+4", "莫斯科 UTC+3",
        "伦敦", "巴黎 / 柏林", "世界协调时间 UTC", "纽约", "芝加哥", "丹佛", "洛杉矶", "悉尼", "奥克兰" };
    static final String[] TZ_V = { "auto", "Asia,Shanghai", "Asia,Tokyo", "Asia,Seoul", "Asia,Singapore", "Asia,Bangkok", "Asia,Kolkata", "Asia,Dubai", "Europe,Moscow",
        "Europe,London", "Europe,Berlin", "Etc,UTC", "America,New_York", "America,Chicago", "America,Denver", "America,Los_Angeles", "Australia,Sydney", "Pacific,Auckland" };

    /** 时区：默认跟 Kindle；Kindle 没登录 / 没选过时区（宿主读到的是 UTC）时在这里手动选，立即生效。 */
    private void tzChoice(LinearLayout list, Map<String, String> host) {
        String cur = host.get("TZ_OVERRIDE");
        if (cur == null) cur = "auto";
        int ci = 0;
        for (int i = 0; i < TZ_V.length; i++) if (TZ_V[i].equals(cur)) ci = i;
        final int curIdx = ci;
        String now = java.util.TimeZone.getDefault().getID();
        action(list, "时区", "默认跟 Kindle 的时区。如果 Kindle 没登录、时间是自己设的，VeraDroid 里显示成了 UTC，在这里手动选一个。当前：" + TZ_L[ci] + "（系统现在用 " + now + "）。",
            "选择", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    new VeraDialog.Builder(HomeActivity.this).title("时区").items(TZ_L, new VeraDialog.OnPick() {
                        @Override public void onPick(int which) {
                            if (!HostLink.settings("TZ_OVERRIDE=" + TZ_V[which] + "\n")) { say("保存失败"); return; }
                            say("时区：" + TZ_L[which]);
                            showSettings();
                        }
                    }).selected(curIdx).negative("取消", null).show();
                }
            });
    }

    /** “回到 Kindle 的方式”下面那句“为什么现在不能挂起”：不走行说明（方块收起 12 字以上的，经典最多 3 行，正好把原因截掉）。 */
    private TextView returnNote;

    private static void noteText(TextView n, String s) {
        n.setText(s == null ? "" : L.t(s));
        n.setVisibility(s == null ? View.GONE : View.VISIBLE);
    }

    private boolean returnBlocked(final Runnable revert, final TextView note) {
        return BlocksSettings.returnBlocked(this, new BlocksSettings.ReturnBlocked() { @Override public void back(String why) {
            revert.run();
            if (why != null && note != null) noteText(note, BlocksSettings.returnWhy(why));
        } });
    }

    private static int offAt(String[] values) {
        for (int i = 0; i < values.length; i++) if ("off".equals(values[i])) return i;
        return 0;
    }

    private void hostChoice(LinearLayout list, Map<String, String> host, String title, String desc, final String key,
                            final String[] labels, final String[] values, String def) {
        LinearLayout r = row(list, title, desc);
        final TextView note = "RETURN_MODE".equals(key) ? text("", 14, false) : null;
        if (note != null) {
            returnNote = note;
            note.setTextColor(Color.BLACK);
            note.setPadding(0, dp(4), dp(8), 0);
            note.setVisibility(View.GONE);
            (bs ? (LinearLayout) r.getChildAt(0) : r).addView(note);   // 方块：左边标题那一列；经典：说明下面
        }
        String cur = host.get(key);
        if (cur == null) cur = def;
        if ("DNS_MODE".equals(key)) {
            if ("ali".equals(cur)) cur = "aliyun";
            else if ("dnspod".equals(cur)) cur = "tencent";
        }
        // 宿主会把装着的改名双开版微信读书附在名单后面（com.tencent.weread.einl……），对选项时去掉
        if ("G_BACK_EXCLUDE".equals(key)) cur = cur.replaceAll(",com\\.tencent\\.weread\\.(?!eink(,|$))[^,]*", "");
        if (values == ONOFF_V) {
            Icons.Toggle.Listener tl = new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) {
                    if (!HostLink.settings(key + "=" + (on ? "1" : "0") + "\n")) say("保存失败");
                    else if ("KFB_GESTURES".equals(key) && !on) exitGuard();
                }
            };
            ((LinearLayout) r.getTag()).addView(bs ? new Blocks.Switch(this, "1".equals(cur), tl) : new Icons.Toggle(this, "1".equals(cur), tl));
            return;
        }
        int idx = 0;
        for (int i = 0; i < values.length; i++) if (values[i].equals(cur)) idx = i;
        if (bs) {
            final Blocks.Stepper[] sp = new Blocks.Stepper[1];
            sp[0] = bStepper(labels, idx, new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) {
                    if ("RETURN_MODE".equals(key) && "freeze".equals(values[i])
                        && returnBlocked(new Runnable() { @Override public void run() { sp[0].show(offAt(values)); } }, note)) return;
                    String body = ("KFB_MODE".equals(key) || "KFB_SETTLE".equals(key)) ? "KFB_SMOOTH=0\n" + key + "=" + values[i] + "\n" : key + "=" + values[i] + "\n";
                    if (!HostLink.settings(body)) say("保存失败");
                    if ("TIME_12_24".equals(key)) {
                        if ("auto".equals(values[i])) prefs.edit().remove("clock12").apply();
                        else prefs.edit().putBoolean("clock12", "12".equals(values[i])).apply();
                        refreshStatusNow();
                    }
                }
            });
            ((LinearLayout) r.getTag()).addView(sp[0]);
            return;
        }
        final int[] at = { idx };
        final ValueButton b = valueButton(labels[idx], null);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                at[0] = (at[0] + 1) % values.length;
                if ("RETURN_MODE".equals(key) && "freeze".equals(values[at[0]])
                    && returnBlocked(new Runnable() { @Override public void run() { at[0] = offAt(values); b.setText(labels[at[0]]); } }, note)) return;
                b.setText(labels[at[0]]);
                String body = ("KFB_MODE".equals(key) || "KFB_SETTLE".equals(key)) ? "KFB_SMOOTH=0\n" + key + "=" + values[at[0]] + "\n" : key + "=" + values[at[0]] + "\n";
                if (!HostLink.settings(body)) say("保存失败");
                if ("TIME_12_24".equals(key)) {
                    if ("auto".equals(values[at[0]])) prefs.edit().remove("clock12").apply();
                    else prefs.edit().putBoolean("clock12", "12".equals(values[at[0]])).apply();
                    refreshStatusNow();
                }
            }
        });
        ((LinearLayout) r.getTag()).addView(b);
    }
}
