package com.veradroid.home;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/**
 * 方块风格的下拉面板，照 Kindle 自己的快捷设置：一排最多 5 个方块开关、亮度（有暖光的机型再加暖光）、回到 Kindle，
 * 有通知时下面列出通知。其余的（刷新方式、对比度、全刷周期、字号、自动休眠、手势、切换应用、关机……）都在 我的 → 各设置页里。
 *
 * 和经典面板一样是常驻的悬浮窗口：打开只是设成可见、按状态文件核对一遍（变了的控件才改），所以只刷一次；
 * 点面板外面、往上划、按返回都收起。经典风格仍用 {@link Panel}。
 */
final class BlocksPanel {
    private static BlocksPanel instance;

    /** #511：开机空闲期预构建方块面板对象树（不 addView），消除首次下拉冷建卡顿。 */
    static void prewarm(Context c) {
        if (c == null || LockScreen.showing() || isOpen()) return;
        Context app = c.getApplicationContext();
        String conf = conf(app);
        if (instance == null) {
            instance = new BlocksPanel(new android.view.ContextThemeWrapper(app, android.R.style.Theme_Holo_Light_NoActionBar), conf);
        }
    }

    /** 面板窗口可见后异步校准 openedOver，避免打开前同步阻塞一次 AMS getRunningTasks IPC（#511）。 */
    static void syncOpenedOverAsync(final Context app) {
        final BlocksPanel cur = instance;
        if (cur == null || app == null) return;
        cur.handler.post(new Runnable() {
            @Override public void run() {
                if (!isOpen()) return;
                String top = HostService.topActivity(app);
                if (top != null && !top.endsWith("/com.veradroid.home.PanelActivity")) Panel.openedOver = top;
            }
        });
    }

    static void open(Context c) {
        if (LockScreen.showing()) return;
        Context app = c.getApplicationContext();
        String conf = conf(app);
        if (instance != null && !conf.equals(instance.builtConf)) { instance.destroy(); instance = null; }
        if (instance == null) instance = new BlocksPanel(new android.view.ContextThemeWrapper(app, android.R.style.Theme_Holo_Light_NoActionBar), conf);
        instance.open();
    }

    static void close() { if (instance != null) instance.finish(); }
    static boolean isOpen() { return instance != null && instance.showing; }

    /** 影响面板搭法的设置与显示配置：快捷开关、面板名称、英文小字、字重、蓝牙、密度、字号、屏幕尺寸。变了就丢掉常驻的那份重搭。 */
    private static String conf(Context app) {
        try {
            android.content.SharedPreferences sp = Store.prefs(app, "home");
            android.content.res.Configuration cfg = app.getResources().getConfiguration();
            android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
            return sp.getString("quick", Panel.QUICK_DEFAULT) + "|" + sp.getString("panelname", "") + "|" + sp.getBoolean(COMPACT_KEY, false) + "|"
                + Blocks.caps(app) + "|" + Fonts.weight(app) + "|" + BluetoothActivity.supported() + "|"
                + dm.densityDpi + "|" + cfg.fontScale + "|" + dm.widthPixels + "x" + dm.heightPixels;
        } catch (Throwable t) { return ""; }
    }

    /** 和经典面板一样多：切换风格不会少一个按钮（群反馈 12-11）；超过 6 个分两排（#733）。 */
    static final int MAX_TILES = Panel.QUICK_MAX;

    /** #680：面板紧凑排列——各组之间的空、栏目头和列表行都收窄，大多数机型一页就放得下。默认关。 */
    static final String COMPACT_KEY = "panel_compact";
    private final boolean compact;
    private LinearLayout.LayoutParams gap(int topDp) { return Blocks.gap(ctx, compact ? topDp / 3 : topDp); }
    /** 列表行（优化机器状态 / 当前应用 / 重启）：紧凑时矮一截，仍不小于 44dp 好点。 */
    private void rowSize(LinearLayout r, int minDp) {
        int v = dp(compact ? 2 : 8);
        r.setPadding(0, v, 0, v);
        r.setMinimumHeight(dp(compact ? 44 : minDp));
        if (compact) for (int i = 0; i < r.getChildCount(); i++) {
            View c = r.getChildAt(i);
            if (c instanceof LinearLayout && ((LinearLayout) c).getChildCount() == 2) ((LinearLayout) c).getChildAt(0).setVisibility(View.GONE);   // 英文小字
        }
    }

    private final Context ctx;
    private XferPop xferPop;
    private final WindowManager wm;
    private final Handler handler = new Handler();
    private final String builtConf;
    private final Root root;
    private final PageScrollView scroll;
    private final LinearLayout body, top;
    private final View upBtn;
    private boolean attached, showing;
    private TextView clock, info, mem;
    private Blocks.BlockBar light, warm;
    private View lightBox, warmRow, autoRow;
    private Blocks.Switch autoSwitch;
    private LinearLayout notesBox, notesList;
    private TextView notesHead;
    private final java.util.Map<String, Tile> tiles = new java.util.LinkedHashMap<String, Tile>();
    private int wifiOn = 1, invertOn = 0, btOn = 0, animOn = 0, animLast = 1, lightfOn = 0, smoothMode = 2, globalSmoothMode = 2;
    private String wifiSsid = "";
    private boolean wifiConnected = false;
    private boolean appHasSmooth = false;
    private LinearLayout refreshBox, enhanceBox, rotBox;
    private TextView refreshHead;
    private TextView darkenBtn, bleachBtn;
    private final TextView[] presetBtns = new TextView[EinkPresets.ALL.length];
    private int darkenLevel = 0, bleachLevel = 0, globalDarkenLevel = 0, globalBleachLevel = 0;
    private boolean appHasDarken = false, appHasBleach = false;
    private static final String[] DARKEN_LABELS = { "文字加黑：关", "文字加黑：轻", "文字加黑：中", "文字加黑：强" };
    private static final String[] BLEACH_LABELS = { "背景漂白：关", "背景漂白：轻", "背景漂白：中", "背景漂白：强" };
    private final TextView[] refreshBtns = new TextView[4];
    private static final String[] REFRESH_LABELS = { "高清", "漫画/均衡", "快速", "极速" };
    private static final int[] REFRESH_VALS = { 3, 2, 1, 4 };
    private final TextView[] rotBtns = new TextView[4];
    private static final String[] ROT_LABELS = { "竖屏", "横屏右", "倒竖", "横屏左" };
    private static final String[] ROT_VALS = { "0", "90", "180", "270" };
    private String rotMode = "0";
    private String panelName = "";
    private String seen;
    private final Runnable liveSync = new Runnable() { @Override public void run() { if (showing) readStatus(); } };
    private final Runnable guardRecheck = new Runnable() { @Override public void run() { if (showing) readStatus(); } };
    private final Runnable statusReq = new Runnable() { @Override public void run() { if (showing) HostLink.cmd("status"); } };
    private final Runnable statusReqLate = new Runnable() { @Override public void run() { if (showing) HostLink.cmd("status"); } };
    private final Runnable statusOpenReq = new Runnable() { @Override public void run() { if (showing) HostLink.cmd("status"); } };
    private final Runnable notesSync = new Runnable() { @Override public void run() { if (showing) loadNotes(); } };
    private final java.util.Map<String, String> labelCache = new java.util.HashMap<String, String>();
    private final CtlWatch.Listener statusWatch = new CtlWatch.Listener() {
        @Override public void onCtl(String name) {
            if ("status".equals(name)) {
                handler.removeCallbacks(liveSync);
                handler.post(liveSync);
            }
        }
    };

    /** 最外层：返回键收起；点到面板以外、或者往上划，收起。 */
    private final class Root extends LinearLayout {
        private float dx, dy;
        Root() { super(ctx); }
        @Override public boolean dispatchKeyEvent(KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) { if (e.getAction() == KeyEvent.ACTION_UP) finish(); return true; }
            return super.dispatchKeyEvent(e);
        }
        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_OUTSIDE || (a == MotionEvent.ACTION_DOWN && (e.getY() < 0 || e.getY() > getHeight()))) { finish(); return true; }
            if (a == MotionEvent.ACTION_DOWN) { dx = e.getRawX(); dy = e.getRawY(); Perf.touch(e); }
            if (a == MotionEvent.ACTION_UP) {
                float my = e.getRawY() - dy, mx = Math.abs(e.getRawX() - dx);
                boolean canSwipeClose = scroll == null || scroll.pages() <= 1 || scroll.currentPage() >= scroll.pages();
                if (canSwipeClose && my < -dp(70) && -my > mx * 2) {
                    MotionEvent c = MotionEvent.obtain(e);
                    c.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(c);
                    c.recycle();
                    finish();
                    return true;
                }
            }
            return super.dispatchTouchEvent(e);
        }
    }

    /** 方块开关：带投影的方框，图标 + 一行字；开 = 黑底白图标白字。 */
    private final class Tile extends LinearLayout {
        private final Icons.IconView icon;
        private final TextView name;
        private boolean on;
        Tile(Icons.Kind k, String caption, View.OnClickListener l) {
            super(ctx);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            icon = new Icons.IconView(ctx, k);
            // 2026-12 重建：图标放在一个圆里（开 = 实心黑圆白图标），整块不再套方框；像手机控制中心，一眼看出哪几个开着
            FrameLayout disc = new FrameLayout(ctx);
            ring = new Blocks.Ring(ctx, false);
            disc.setBackground(ring);
            disc.addView(icon, new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER));
            addView(disc, Blocks.lp(dp(56), dp(56)));
            name = Ui.text(ctx, caption, 13, false);
            name.setGravity(Gravity.CENTER);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setPadding(0, dp(4), 0, 0);
            addView(name, Blocks.match());
            setPadding(dp(2), dp(8), dp(2), dp(6));
            setMinimumHeight(dp(92));
            paint();
            setClickable(true);
            setOnClickListener(l);
            Blocks.fast(this, true);
        }
        private final Blocks.Ring ring;
        private void paint() {
            ring.on = on;
            ring.invalidateSelf();
            icon.setInverted(on);
            Fonts.apply(name, on);   // 开着的名字加粗
        }
        void set(boolean v) { if (v != on) { on = v; paint(); } }
        void setCaption(String s) { s = L.t(s); if (s != null && !s.contentEquals(name.getText())) name.setText(s); }
    }

    private BlocksPanel(Context c, String conf) {
        ctx = c;
        builtConf = conf;
        boolean cp = false;
        try { cp = Store.prefs(c, "home").getBoolean(COMPACT_KEY, false); } catch (Throwable ignored) { }
        compact = cp;
        wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        try { panelName = Store.prefs(c, "home").getString("panelname", ""); } catch (Throwable ignored) { }
        root = new Root();
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        // 内容在 body 里（左右留边），外包限高翻页滚动容器避免小屏/横屏/多通知裁掉底部并始终保留下方空白点击收起区；
        // 最底下一条贯通全宽的粗黑边（框线 + 投影的厚度），和下面的应用分开
        body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackgroundColor(Color.WHITE);
        body.setPadding(dp(16), dp(8), dp(16), dp(14));
        final int ruleH = Blocks.stroke(ctx) * 3;   // 面板下沿：框线的三倍粗（第二十七轮 2→3，PW6 上 6 像素：没有阴影，只靠这道线和下面的页面分开）
        final int maxBodyH = Math.max(dp(240), (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.85f) - ruleH);
        scroll = new PageScrollView(ctx) {
            @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int mode = MeasureSpec.getMode(heightMeasureSpec);
                int size = MeasureSpec.getSize(heightMeasureSpec);
                int cap = (mode == MeasureSpec.UNSPECIFIED) ? maxBodyH : Math.min(size, maxBodyH);
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST));
            }
        };
        scroll.setBackgroundColor(Color.WHITE);
        scroll.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // #569（KT6 1072×1448）/ 走查 12-23 横屏：面板一页放不下时，下面几块整块挪到下一页，这一页底下空着、又没有任何“还有”的
        // 提示，用户以为“优化机器状态”“当前应用的优化”没了。分页时底下加一条页码条：“1 / 2 · 下面还有”，点它翻页。
        pageStrip = new LinearLayout(ctx);
        pageStrip.setOrientation(LinearLayout.VERTICAL);
        pageStrip.setBackgroundColor(Color.WHITE);
        pageStrip.addView(Ui.rule(ctx, Blocks.hairline(ctx), Color.BLACK));
        LinearLayout ps = new LinearLayout(ctx);
        ps.setGravity(Gravity.CENTER_VERTICAL);
        ps.setPadding(dp(16), 0, dp(16), 0);
        ps.setMinimumHeight(dp(44));
        pageNum = Ui.text(ctx, "1 / 2", 14, true);
        ps.addView(pageNum, Blocks.weight(1));
        pageAct = Ui.text(ctx, "下面还有", 14, false);
        ps.addView(pageAct);
        pageIcon = new Icons.IconView(ctx, Icons.Kind.CHEV_D);
        LinearLayout.LayoutParams pip = Blocks.lp(dp(16), dp(16));
        pip.leftMargin = dp(6);
        ps.addView(pageIcon, pip);
        pageStrip.addView(ps, Blocks.match());
        pageStrip.setClickable(true);
        pageStrip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean last = scroll.currentPage() >= scroll.pages();
                boolean moved = last ? scroll.goPage(1) : scroll.page(1);
                if (moved) scroll.firePage();
            }
        });
        Blocks.fast(pageStrip);
        pageStrip.setVisibility(View.GONE);
        root.addView(pageStrip, Blocks.match());
        scroll.setOnPage(syncStrip);
        scroll.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                scroll.removeCallbacks(afterLayout);
                scroll.post(afterLayout);
            }
        });
        root.addView(Ui.rule(ctx, ruleH, Color.BLACK));

        // 面板名称：独占一行显示在顶部，不和日期/电量挤在同一行被截断
        if (panelName.length() > 0) {
            TextView pn = Ui.text(ctx, panelName, 16, true);
            pn.setSingleLine(true);
            pn.setEllipsize(TextUtils.TruncateAt.END);
            pn.setPadding(0, 0, 0, dp(4));
            body.addView(pn, Blocks.match());
        }
        // 顶上：大字时间，右边日期 / 电量，再右边一个收起的方块
        // #495：老机型（如 PW3）在第三方应用下拉复用面板时，顶部右侧区域偶发黑底白字残留；
        // 显式为 top / tl / clock / info / upBtn / mem 设纯白底、黑字，并禁掉 upBtn 焦点态。
        top = new LinearLayout(ctx);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(Color.WHITE);
        LinearLayout tl = new LinearLayout(ctx);
        tl.setOrientation(LinearLayout.VERTICAL);
        tl.setBackgroundColor(Color.WHITE);
        tl.addView(Blocks.cap(ctx, "Quick settings"));
        clock = Ui.text(ctx, "", 30, false);
        clock.setBackgroundColor(Color.WHITE);
        clock.setTextColor(Color.BLACK);
        Fonts.title(clock);   // 第九轮：时间用 Bookerly / 宋体
        tl.addView(clock);
        top.addView(tl);
        info = Ui.text(ctx, "", 14, false);
        info.setSingleLine(true);
        info.setEllipsize(TextUtils.TruncateAt.END);
        info.setGravity(Gravity.END);
        info.setBackgroundColor(Color.WHITE);
        info.setTextColor(Color.BLACK);
        info.setPadding(dp(12), 0, dp(12), 0);
        top.addView(info, Blocks.weight(1));
        upBtn = Blocks.squareButton(ctx, Icons.Kind.CHEV_U, new View.OnClickListener() { @Override public void onClick(View v) { finish(); } });
        upBtn.setBackgroundColor(Color.WHITE);
        upBtn.setFocusable(false);
        upBtn.setFocusableInTouchMode(false);
        top.addView(upBtn);
        body.addView(top, Blocks.match());
        // #449：可用内存一行（和经典面板、切换器同一句 Cleaner.memLine）；打开面板时更新
        mem = Ui.text(ctx, "", 14, false);
        mem.setSingleLine(true);
        mem.setGravity(Gravity.END);
        mem.setBackgroundColor(Color.WHITE);
        mem.setTextColor(Color.BLACK);
        mem.setPadding(dp(12), 0, dp(12), dp(4));
        body.addView(mem, Blocks.match());

        // 顶部一键导航：回到桌面 | 切换应用 | 息屏 | 回到 Kindle（在任何应用里下拉面板最先看到）
        // 2026-12 重建：四个导航不再是四个方框按钮，而是一条上下细线夹住的工具条，图标 + 字，中间细竖线隔开
        LinearLayout go = new LinearLayout(ctx);
        go.setBackground(new Blocks.Open(Blocks.hairline(ctx), Blocks.hairline(ctx)));
        go.addView(navBtn(Icons.Kind.HOME, "回到桌面", new View.OnClickListener() {
            @Override public void onClick(View v) { goHome(); }
        }), Blocks.weight(1));
        go.addView(navSep());
        go.addView(navBtn(Icons.Kind.SWITCH, "切换应用", new View.OnClickListener() {
            @Override public void onClick(View v) { start(new Intent(ctx, SwitcherActivity.class)); finish(); }
        }), Blocks.weight(1));
        go.addView(navSep());
        go.addView(navBtn(Icons.Kind.MOON, "息屏", new View.OnClickListener() {
            @Override public void onClick(View v) {
                finish();
                Panel.sleepNow(handler);
            }
        }), Blocks.weight(1));
        go.addView(navSep());
        go.addView(navBtn(Icons.Kind.BOOK, "回到 Kindle", new View.OnClickListener() {
            @Override public void onClick(View v) { Panel.confirmExitKindle(ctx, new Runnable() { @Override public void run() { finish(); } }); }
        }), Blocks.weight(1));
        body.addView(go, gap(12));

        // 方块开关：6 个以内一排，再多两排（Panel.quickRows）
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackgroundColor(Color.WHITE);
        String q = Panel.QUICK_DEFAULT;
        try { q = Store.prefs(ctx, "home").getString("quick", Panel.QUICK_DEFAULT); } catch (Throwable ignored) { }
        boolean bt = BluetoothActivity.supported();
        for (String raw : q.split(",")) {
            final String id = raw.trim();
            int k = -1;
            for (int i = 0; i < Panel.QUICK_ID.length; i++) if (Panel.QUICK_ID[i].equals(id)) k = i;
            if (k < 0 || tiles.containsKey(id) || tiles.size() >= MAX_TILES) continue;
            if ("bt".equals(id) && !bt) continue;
            if (LightOff.ID.equals(id) && !LightOff.supported()) continue;   // #577：没有前光的机型不放“前光开关”
            Tile t = new Tile(icon(id), "settings".equals(id) ? "设置" : "invert".equals(id) ? "夜间" : LightOff.ID.equals(id) ? "前光 开" : Panel.QUICK_NAME[k], new View.OnClickListener() {
                @Override public void onClick(View v) { action(id); }
            });
            if ("wifi".equals(id)) t.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { finish(); WifiActivity.open(ctx); return true; } });
            if ("bt".equals(id)) t.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { finish(); BluetoothActivity.open(ctx); return true; } });
            // #206：长按“手机管理”打开手机管理页
            if ("xfer".equals(id)) t.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) {
                finish(); ctx.startActivity(new android.content.Intent(ctx, TransferActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); return true; } });
            tiles.put(id, t);
        }
        Panel.quickRows(ctx, row, tiles.values(), 0);
        if (tiles.size() > 0) body.addView(row, gap(12));
        // #402：点“手机管理”打开后在这排方块下面出地址 + PIN 的小卡片，10 秒后自己收起；点卡片进完整的手机管理页
        xferPop = null;
        if (tiles.containsKey("xfer")) {
            xferPop = new XferPop(ctx, new Runnable() { @Override public void run() { finish(); XferPop.openPage(ctx); } });
            body.addView(xferPop, gap(10));
        }

        // 屏幕光：置顶在刷新/旋转之前，横屏矮屏下拉也能直接调亮度，无需滚动
        LinearLayout g = group("屏幕光");
        light = new Blocks.BlockBar(ctx, 24);
        light.showValue();
        light.setListener(new Blocks.BlockBar.Listener() { @Override public void onCommit(int v) { lastLightSetAt = android.os.SystemClock.uptimeMillis(); HostLink.cmd("light " + v); paintTiles(); } });
        g.addView(levelRow(Icons.Kind.SUN_S, Icons.Kind.SUN_L, light, "light"), Blocks.match());
        warm = new Blocks.BlockBar(ctx, 24);
        warm.showValue();
        warm.setListener(new Blocks.BlockBar.Listener() { @Override public void onCommit(int v) { lastWarmSetAt = android.os.SystemClock.uptimeMillis(); HostLink.cmd("warmth " + v); paintTiles(); } });
        warmRow = levelRow(Icons.Kind.WARM, Icons.Kind.WARM, warm, "warmth");
        View h1 = Blocks.hair(ctx);
        g.addView(h1);
        g.addView(warmRow, Blocks.match());
        warmRow.setTag(h1);
        autoSwitch = new Blocks.Switch(ctx, false, new Icons.Toggle.Listener() { @Override public void onToggle(boolean on) { HostLink.cmd("lightauto " + (on ? 1 : 0)); } });
        autoRow = (LinearLayout) Blocks.flush(Blocks.row(ctx, "自动亮度", "Auto", autoSwitch));
        View h2 = Blocks.hair(ctx);
        g.addView(h2);
        g.addView(autoRow, Blocks.match());
        autoRow.setTag(h2);
        lightBox = g;
        body.addView(g, gap(12));

        // 刷新模式：对标文石 E-Ink 中心，下拉一点即切（高清 / 均衡 / 快速 / 极速 + 一键全刷）；
        // 在第三方应用内切换自动按包名记忆（AppProf），切回该应用自动恢复；在桌面切换则改全局默认。
        refreshBox = group("刷新模式");
        refreshHead = (TextView) refreshBox.getChildAt(0);
        LinearLayout rline = new LinearLayout(ctx);
        rline.setGravity(Gravity.CENTER_VERTICAL);
        rline.setPadding(0, dp(6), 0, dp(6));
        // 四档是一个分段条（外面细框圆角、选中的是内缩黑块），“全刷”是动作不是档位，单独放在右边
        LinearLayout rrow = new SegFrame(ctx);
        for (int i = 0; i < REFRESH_LABELS.length; i++) {
            final int val = REFRESH_VALS[i];
            TextView b = Ui.text(ctx, REFRESH_LABELS[i], 14, true);
            b.setGravity(Gravity.CENTER);
            b.setMinimumHeight(dp(44));
            b.setClickable(true);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { pickRefresh(val); }
            });
            Blocks.fast(b);
            refreshBtns[i] = b;
            rrow.addView(b, Blocks.weight(1));
        }
        rline.addView(rrow, Blocks.weight(1));
        // 第十三轮：“全刷”不再是一颗空心胶囊（和左边的档位混在一起），改成竖线隔开的“图标 + 小字”，一看就是个动作
        View fsep = Blocks.vrule(ctx);
        LinearLayout.LayoutParams fsp = new LinearLayout.LayoutParams(Blocks.hairline(ctx), dp(36));
        fsp.leftMargin = dp(8);
        rline.addView(fsep, fsp);
        LinearLayout fullBtn = new LinearLayout(ctx);
        fullBtn.setOrientation(LinearLayout.VERTICAL);
        fullBtn.setGravity(Gravity.CENTER);
        fullBtn.addView(new Icons.IconView(ctx, Icons.Kind.REFRESH), Blocks.lp(dp(22), dp(22)));
        TextView fl = Ui.text(ctx, "全刷", 12, false);
        fl.setGravity(Gravity.CENTER);
        fl.setPadding(0, dp(3), 0, 0);
        fullBtn.addView(fl);
        fullBtn.setContentDescription("全刷");
        fullBtn.setClickable(true);
        fullBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                finish();
                handler.postDelayed(new Runnable() { @Override public void run() { HostLink.cmd("clear"); } }, 500);
            }
        });
        Blocks.fast(fullBtn);
        fullBtn.setMinimumHeight(dp(56));   // 大字号下英文 / 日文要两行：高度跟着字走，不截断
        rline.addView(fullBtn, new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        refreshBox.addView(rline, Blocks.match());
        paintRefresh();
        body.addView(refreshBox, gap(12));

        // 12-22 走查：1236×1648 屏上这一组下沿比面板可用高度多 1 像素，整组被挤到第二页，首屏刷新模式下面空一大块。
        // 光亮两行、刷新一行、这一组的上下留白各收 2–4dp（共约 24dp），竖屏首屏能放下整组。
        // 画面增强（对标文石 E-Ink 中心）：紧贴刷新模式下方，先提供 4 颗一键 E-Ink 场景预设，下方为文字加黑/背景漂白手动调节胶囊
        enhanceBox = group("画面增强");
        LinearLayout prow = new SegFrame(ctx);
        for (int i = 0; i < EinkPresets.ALL.length; i++) {
            final int idx = i;
            TextView pb = Ui.text(ctx, EinkPresets.ALL[i].label, 14, true);
            pb.setGravity(Gravity.CENTER);
            pb.setSingleLine(true);
            pb.setEllipsize(TextUtils.TruncateAt.END);
            pb.setMinimumHeight(dp(42));
            pb.setClickable(true);
            pb.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { pickPreset(idx); }
            });
            Blocks.fast(pb);
            presetBtns[i] = pb;
            prow.addView(pb, Blocks.weight(1));
        }
        LinearLayout.LayoutParams plp = Blocks.match();
        plp.topMargin = dp(6);
        enhanceBox.addView(prow, plp);
        LinearLayout erow = new LinearLayout(ctx);
        erow.setGravity(Gravity.CENTER_VERTICAL);
        erow.setPadding(0, dp(6), 0, dp(8));
        darkenBtn = enhanceCapsule(DARKEN_LABELS[0], new View.OnClickListener() {
            @Override public void onClick(View v) { cycleEnhance(true); }
        });
        bleachBtn = enhanceCapsule(BLEACH_LABELS[0], new View.OnClickListener() {
            @Override public void onClick(View v) { cycleEnhance(false); }
        });
        LinearLayout.LayoutParams dlp = Blocks.weight(1);
        dlp.rightMargin = dp(8);
        erow.addView(darkenBtn, dlp);
        erow.addView(bleachBtn, Blocks.weight(1));
        enhanceBox.addView(erow, Blocks.match());
        paintEnhance();
        body.addView(enhanceBox, gap(12));

        // 屏幕旋转：一键四向旋转（竖屏 / 横屏·口右 / 倒竖 / 横屏·口左）
        rotBox = group("屏幕旋转");
        LinearLayout rotRow = new SegFrame(ctx);
        for (int i = 0; i < ROT_LABELS.length; i++) {
            final int idx = i;
            TextView b = Ui.text(ctx, ROT_LABELS[i], 14, true);
            b.setGravity(Gravity.CENTER);
            b.setMinimumHeight(dp(42));
            b.setClickable(true);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { pickRotate(idx); }
            });
            Blocks.fast(b);
            rotBtns[i] = b;
            rotRow.addView(b, Blocks.weight(1));
        }
        LinearLayout.LayoutParams rotLp = Blocks.match();
        rotLp.topMargin = dp(10); rotLp.bottomMargin = dp(10);
        rotBox.addView(rotRow, rotLp);
        paintRotate();
        body.addView(rotBox, gap(12));

        // 优化机器状态：一条和“回到 Kindle”一样宽的方框，点了按顺序清后台 / 提速 / 省电，下面出一张结果卡片
        optBar = new LinearLayout(ctx);
        optBar.setGravity(Gravity.CENTER_VERTICAL);
        optBar.setBackground(new Blocks.Open(0, Blocks.hairline(ctx)));   // 一行列表项（以前一个方框）
        optBar.addView(new Icons.IconView(ctx, Icons.Kind.SLIDERS), Blocks.lp(dp(24), dp(24)));
        LinearLayout ot = Blocks.titled(ctx, "Optimize", "优化机器状态", 16, false);
        optLabel = (TextView) ot.getChildAt(1);
        LinearLayout.LayoutParams otp = Blocks.weight(1);
        otp.leftMargin = dp(12);
        optBar.addView(ot, otp);
        optHint = Ui.text(ctx, "清后台 · 提速 · 省电", 12, false);
        optBar.addView(optHint);
        optBar.addView(new Icons.IconView(ctx, Icons.Kind.CHEV_R), Blocks.lp(dp(14), dp(14)));
        optBar.setClickable(true);
        optBar.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { optimize(); } });
        rowSize(optBar, 60);
        Blocks.fast(optBar);
        // #558（KT6 1072×1448）：按钮和结果卡片装在同一块里。以前是正文里分开的两块：矮屏上按钮常在一页最底下，出结果时卡片
        // 整张被挤到下一页，用户看到“正在优化…”变回原样、什么结果都没有。现在两个一起挪页，出结果时翻到这一块（revealOpt）。
        optBox = new LinearLayout(ctx);
        optBox.setOrientation(LinearLayout.VERTICAL);
        optBox.addView(optBar, Blocks.match());
        optCard = new LinearLayout(ctx);
        optCard.setOrientation(LinearLayout.VERTICAL);
        optCard.setBackground(new Blocks.Open(0, Blocks.hairline(ctx)));
        optCard.setPadding(0, dp(6), 0, dp(10));
        optCard.setVisibility(View.GONE);
        optBox.addView(optCard, Blocks.gap(ctx, 8));
        body.addView(optBox, gap(8));

        // 当前应用的显示设置：前台是别的应用时才有（桌面 / 我们自己的页面在前台时收起）
        appBar = new LinearLayout(ctx);
        appBar.setGravity(Gravity.CENTER_VERTICAL);
        appBar.setBackground(new Blocks.Open(0, Blocks.hairline(ctx)));
        appBar.addView(new Icons.IconView(ctx, Icons.Kind.EYE), Blocks.lp(dp(24), dp(24)));
        LinearLayout at = Blocks.titled(ctx, "This app", "当前应用的优化", 16, true);
        LinearLayout.LayoutParams atp = Blocks.weight(1);
        atp.leftMargin = dp(12);
        appBar.addView(at, atp);
        appHint = Ui.text(ctx, "", 12, false);
        appHint.setSingleLine(true);
        appHint.setEllipsize(TextUtils.TruncateAt.END);
        appHint.setMaxWidth(dp(220));
        appBar.addView(appHint);
        appBar.addView(new Icons.IconView(ctx, Icons.Kind.CHEV_R), Blocks.lp(dp(14), dp(14)));
        appBar.setClickable(true);
        appBar.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { openAppDisplay(); } });
        rowSize(appBar, 60);
        Blocks.fast(appBar);
        appBar.setVisibility(View.GONE);
        body.addView(appBar, Blocks.match());

        // #476：安全重启 Kindle（二次确认后先停安卓卸系统盘再重启设备）
        rebootBar = new LinearLayout(ctx);
        rebootBar.setGravity(Gravity.CENTER_VERTICAL);
        rebootBar.setBackground(new Blocks.Open(0, Blocks.hairline(ctx)));
        rebootBar.addView(new Icons.IconView(ctx, Icons.Kind.RESTART), Blocks.lp(dp(22), dp(22)));
        LinearLayout rt = Blocks.titled(ctx, "Power", "重启 Kindle", 16, false);
        LinearLayout.LayoutParams rtp = Blocks.weight(1);
        rtp.leftMargin = dp(12);
        rebootBar.addView(rt, rtp);
        rebootBar.addView(Ui.text(ctx, "先停安卓再重启", 12, false));
        rebootBar.addView(new Icons.IconView(ctx, Icons.Kind.CHEV_R), Blocks.lp(dp(14), dp(14)));
        rebootBar.setClickable(true);
        rebootBar.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { Panel.confirmRebootKindle(ctx, new Runnable() { @Override public void run() { finish(); } }); }
        });
        rowSize(rebootBar, 56);
        Blocks.fast(rebootBar);
        body.addView(rebootBar, Blocks.match());

        // 通知：有才显示
        notesBox = group("通知");
        notesHead = (TextView) notesBox.getChildAt(0);
        notesList = new LinearLayout(ctx);
        notesList.setOrientation(LinearLayout.VERTICAL);
        notesBox.addView(notesList, Blocks.match());
        notesBox.setVisibility(View.GONE);
        body.addView(notesBox, gap(12));
        syncSections();
        for (int i = 0; i < body.getChildCount(); i++) bodyOrder.add(body.getChildAt(i));

    }

    private LinearLayout optBar, optCard, optBox, appBar, rebootBar;
    private LinearLayout pageStrip;
    private TextView pageNum, pageAct;
    private Icons.IconView pageIcon;
    /** 正文各块原来的顺序（fillFirstPage 挪过以后，屏幕尺寸 / 显示的块变了先恢复再重算）。 */
    private final java.util.List<View> bodyOrder = new java.util.ArrayList<View>();
    private String fillKey = "";

    private final Runnable afterLayout = new Runnable() { @Override public void run() { if (!fillFirstPage()) syncStrip.run(); } };

    /** 页码条跟着页数 / 当前页：一页放得下就不显示。最后一页写“回到第一页”。 */
    private final Runnable syncStrip = new Runnable() {
        @Override public void run() {
            if (pageStrip == null || scroll == null) return;
            int pages = scroll.pages();
            boolean multi = pages > 1 && scroll.getHeight() > 0;
            int vis = multi ? View.VISIBLE : View.GONE;
            if (pageStrip.getVisibility() != vis) pageStrip.setVisibility(vis);
            if (!multi) return;
            int cur = scroll.currentPage();
            boolean last = cur >= pages;
            String n = L.t(cur + " / " + pages);
            if (!n.contentEquals(pageNum.getText())) pageNum.setText(n);
            String a = L.t(last ? "回到第一页" : "下面还有");
            if (!a.contentEquals(pageAct.getText())) pageAct.setText(a);
            pageIcon.setKind(last ? Icons.Kind.CHEV_U : Icons.Kind.CHEV_D);
        }
    };

    /**
     * #569：第一页底下空着一大截（下一块整块放不下，挪到了第二页）时，把后面放得下的小块（优化机器状态、当前应用的优化、
     * 重启 Kindle）提到这一页的空白里，不让常用的一栏被藏到第二页。只在停在第一页时挪；屏幕尺寸、各块显示与否变了，
     * 先恢复原来的顺序再算。挪动了返回 true（会重新排版，排完再来一次）。
     */
    private boolean fillFirstPage() {
        if (scroll == null || body == null || bodyOrder.isEmpty()) return false;
        StringBuilder kb = new StringBuilder().append(scroll.getWidth()).append('x').append(scroll.getHeight()).append(':');
        for (View v : bodyOrder) kb.append(v.getVisibility() == View.GONE ? '0' : '1');
        String key = kb.toString();
        if (key.equals(fillKey)) return false;
        if (scroll.getScrollY() != 0 || scroll.getHeight() <= 0) return false;
        boolean reordered = false;
        for (int i = 0; i < bodyOrder.size() && i < body.getChildCount(); i++) if (body.getChildAt(i) != bodyOrder.get(i)) { reordered = true; break; }
        if (reordered) {
            body.removeAllViews();
            for (View v : bodyOrder) body.addView(v);
            return true;   // 排完版再算（key 还没记，下一次进来照算）
        }
        fillKey = key;
        int cut = scroll.pageTop(1);
        if (cut <= 0) return false;
        int free = scroll.getHeight() - cut;
        if (free < dp(48)) return false;
        // 插到第二页的第一块前面；第二页从一块的中间开始（长分组按行切）时不挪：插进去会把那一组拆开
        int at = -1;
        for (int i = 0; i < body.getChildCount(); i++) {
            View c = body.getChildAt(i);
            if (c.getVisibility() == View.GONE) continue;
            if (c.getTop() >= cut - 2) { at = i; break; }
            if (c.getBottom() > cut + 2) return false;
        }
        if (at < 0) return false;
        boolean moved = false;
        View[] small = { optBox, appBar, rebootBar };
        for (View m : small) {
            if (m == null || m.getVisibility() == View.GONE || m.getTop() < cut - 2) continue;
            ViewGroup.MarginLayoutParams mp = (ViewGroup.MarginLayoutParams) m.getLayoutParams();
            int need = m.getHeight() + mp.topMargin + mp.bottomMargin;
            if (need > free) continue;
            body.removeView(m);
            body.addView(m, at);
            at++;
            free -= need;
            moved = true;
        }
        return moved;
    }
    private TextView appHint;
    private String appPkg;

    private String appLabel(String p) {
        if (AppProf.READER.equals(p)) return L.t("本地书库阅读器");
        String cached = labelCache.get(p);
        if (cached != null) return cached;
        String label = p;
        try { label = String.valueOf(ctx.getPackageManager().getApplicationLabel(ctx.getPackageManager().getApplicationInfo(p, 0))); } catch (Throwable ignored) { }
        if (labelCache.size() > 64) labelCache.clear();
        labelCache.put(p, label);
        return label;
    }

    /** 面板底下那个应用（HostService 记的“按哪个应用算显示设置”）；桌面在前台 = null */
    private void syncApp() {
        String p = HostService.profPkg;
        if (p == null || p.equals("home") || p.equals(ctx.getPackageName())) {
            appPkg = null;
            appHasSmooth = false;
            appHasDarken = false;
            appHasBleach = false;
            vis(appBar, false);
            set(refreshHead, "刷新模式 · 全局默认");
            smoothMode = globalSmoothMode;
            darkenLevel = globalDarkenLevel;
            bleachLevel = globalBleachLevel;
            paintRefresh();
            paintEnhance();
            return;
        }
        boolean sameApp = p.equals(appPkg);
        appPkg = p;
        String label = appLabel(p);
        String sum = "";
        int appSmooth = globalSmoothMode;
        int appDarken = globalDarkenLevel;
        int appBleach = globalBleachLevel;
        long nowMs = android.os.SystemClock.uptimeMillis();
        boolean keepRecent = sameApp && (nowMs - lastRefreshSetAt <= 3000L);
        boolean keepEnhance = sameApp && (nowMs - lastEnhanceSetAt <= 3000L);
        if (!keepRecent) appHasSmooth = false;
        if (!keepEnhance) { appHasDarken = false; appHasBleach = false; }
        if (AppProf.host()) {
            String[] r = AppProf.lookup(AppProf.cachedTable(), p);
            sum = (r[0].startsWith("u") ? "" : r[0].equals("b") ? "推荐 · " : "") + AppProf.summary(r[1]);
            Map<String, String> parsed = (!keepRecent || !keepEnhance) ? AppProf.parse(r[1]) : null;
            if (!keepRecent && parsed != null) {
                String sm = parsed.get("KFB_SMOOTH");
                if (sm != null && sm.length() > 0) {
                    try { int v = Integer.parseInt(sm); if (v >= 0 && v <= 4) { appSmooth = v; appHasSmooth = true; } } catch (Throwable ignored) { }
                }
            }
            if (!keepEnhance && parsed != null) {
                String dk = parsed.get("KFB_DARKEN");
                if (dk != null && dk.length() > 0) {
                    try { int v = Integer.parseInt(dk); if (v >= 0 && v <= 3) { appDarken = v; appHasDarken = true; } } catch (Throwable ignored) { }
                }
                String bl = parsed.get("KFB_BLEACH");
                if (bl != null && bl.length() > 0) {
                    try { int v = Integer.parseInt(bl); if (v >= 0 && v <= 3) { appBleach = v; appHasBleach = true; } } catch (Throwable ignored) { }
                }
            }
        }
        set(refreshHead, "刷新模式 · " + label + "（自动记忆）");
        if (!keepRecent) smoothMode = appSmooth;
        if (!keepEnhance) { darkenLevel = appDarken; bleachLevel = appBleach; }
        paintRefresh();
        paintEnhance();
        set(appHint, label + (sum.length() > 0 ? " · " + sum : ""));
        vis(appBar, true);
    }

    /** 切换刷新模式：第三方应用在前台时按包名自动记忆并立即生效；桌面在前台时改全局默认。 */
    private void pickRefresh(int val) {
        lastRefreshSetAt = android.os.SystemClock.uptimeMillis();
        if (appPkg != null && AppProf.host()) {
            appHasSmooth = (val >= 0);
            smoothMode = appHasSmooth ? val : globalSmoothMode;
            paintRefresh();
            Map<String, String> m = AppProf.parse(AppProf.lookup(AppProf.table(), appPkg)[1]);
            if (appHasSmooth) m.put("KFB_SMOOTH", String.valueOf(val));
            else m.remove("KFB_SMOOTH");
            m.remove("KFB_MODE");
            m.remove("KFB_SCROLLDU");
            m.remove("KFB_CLEAN");
            m.remove("KFB_PACE");
            m.remove("KFB_SCROLLWFM");
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : m.entrySet()) {
                if (sb.length() > 0) sb.append(';');
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
            String spec = sb.toString();
            AppProf.save(appPkg, spec);
            CommunityProf.share(ctx, appPkg, spec);
            AppProf.fg(appPkg);
            String label = appPkg;
            try { label = String.valueOf(ctx.getPackageManager().getApplicationLabel(ctx.getPackageManager().getApplicationInfo(appPkg, 0))); } catch (Throwable ignored) { }
            String sum = AppProf.summary(spec);
            set(appHint, label + (sum.length() > 0 ? " · " + sum : ""));
        } else {
            smoothMode = val;
            globalSmoothMode = val;
            paintRefresh();
            HostLink.settings("KFB_SMOOTH=" + val + "\n");
        }
    }

    private TextView enhanceCapsule(String text, View.OnClickListener l) {
        TextView b = Ui.text(ctx, text, 14, true);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMinimumHeight(dp(44));
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        b.setClickable(true);
        b.setOnClickListener(l);
        Blocks.fast(b);
        return b;
    }

    /** 画面增强一键循环切换（关 / 轻 / 中 / 强）：应用内按包名热生效并记忆，桌面改全局并立即热生效。 */
    private void cycleEnhance(boolean isDarken) {
        lastEnhanceSetAt = android.os.SystemClock.uptimeMillis();
        final String key = isDarken ? "KFB_DARKEN" : "KFB_BLEACH";
        final int val;
        if (isDarken) {
            darkenLevel = (darkenLevel + 1) % 4;
            val = darkenLevel;
        } else {
            bleachLevel = (bleachLevel + 1) % 4;
            val = bleachLevel;
        }
        paintEnhance();
        if (appPkg != null && AppProf.host()) {
            if (isDarken) appHasDarken = true; else appHasBleach = true;
            Map<String, String> m = AppProf.parse(AppProf.lookup(AppProf.table(), appPkg)[1]);
            m.put(key, String.valueOf(val));
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : m.entrySet()) {
                if (sb.length() > 0) sb.append(';');
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
            String spec = sb.toString();
            AppProf.save(appPkg, spec);
            AppProf.fg(appPkg);
            String label = appLabel(appPkg);
            String sum = AppProf.summary(spec);
            set(appHint, label + (sum.length() > 0 ? " · " + sum : ""));
        } else {
            if (isDarken) globalDarkenLevel = val; else globalBleachLevel = val;
            HostLink.settings(key + "=" + val + "\n");
        }
    }

    /** 一键 E-Ink 场景预设（对标文石 E-Ink 中心）：联动写入刷新模式 + 文字加黑 + 背景漂白，应用内独立记忆，桌面改全局。 */
    private void pickPreset(int idx) {
        if (idx < 0 || idx >= EinkPresets.ALL.length) return;
        EinkPresets.Preset p = EinkPresets.ALL[idx];
        long now = android.os.SystemClock.uptimeMillis();
        lastRefreshSetAt = now;
        lastEnhanceSetAt = now;
        smoothMode = p.smooth;
        darkenLevel = p.darken;
        bleachLevel = p.bleach;
        paintRefresh();
        paintEnhance();
        if (appPkg != null && AppProf.host()) {
            appHasSmooth = true;
            appHasDarken = true;
            appHasBleach = true;
            String curSpec = AppProf.lookup(AppProf.table(), appPkg)[1];
            String spec = EinkPresets.applyToSpec(curSpec, idx);
            AppProf.save(appPkg, spec);
            CommunityProf.share(ctx, appPkg, spec);
            AppProf.fg(appPkg);
            String label = appLabel(appPkg);
            String sum = AppProf.summary(spec);
            set(appHint, label + (sum.length() > 0 ? " · " + sum : ""));
        } else {
            globalSmoothMode = p.smooth;
            globalDarkenLevel = p.darken;
            globalBleachLevel = p.bleach;
            HostLink.settings(EinkPresets.globalSettingsPayload(idx));
        }
    }

    private void paintPresets() {
        int hit = EinkPresets.match(smoothMode, darkenLevel, bleachLevel);
        for (int i = 0; i < presetBtns.length; i++) {
            TextView b = presetBtns[i];
            if (b == null) continue;
            boolean on = (i == hit);
            b.setBackground(on ? new Blocks.Knob(ctx) : null);
            b.setTextColor(on ? Color.WHITE : Color.BLACK);
            Fonts.apply(b, on);
        }
    }

    private void paintEnhance() {
        paintEnhanceBtn(darkenBtn, DARKEN_LABELS, darkenLevel);
        paintEnhanceBtn(bleachBtn, BLEACH_LABELS, bleachLevel);
        paintPresets();
    }

    private void paintEnhanceBtn(TextView b, String[] labels, int level) {
        if (b == null) return;
        int lv = Math.max(0, Math.min(labels.length - 1, level));
        set(b, labels[lv]);
        boolean on = lv > 0;
        // 美术走查：这两颗是“点一下换一档”的循环按钮，档位已经写在字上（关 / 轻 / 中 / 强）。原来开着就整颗涂黑，
        // 和上面场景预设选中的那一颗加起来一屏三大块黑，看不出哪个才是“当前选中”。现在一直是空心胶囊，开着时字加粗。
        b.setBackground(new Blocks.Pill(ctx));
        b.setTextColor(Color.BLACK);
        Fonts.apply(b, on);
    }

    private void openAppDisplay() {
        if (appPkg == null) return;
        String label = AppProf.READER.equals(appPkg) ? L.t("本地书库阅读器") : appPkg;
        if (!AppProf.READER.equals(appPkg)) {
            try { label = String.valueOf(ctx.getPackageManager().getApplicationLabel(ctx.getPackageManager().getApplicationInfo(appPkg, 0))); } catch (Throwable ignored) { }
        }
        Intent i = new Intent(ctx, AppDisplayActivity.class);
        i.putExtra("pkg", appPkg);
        i.putExtra("label", label);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        finish();
        ctx.startActivity(i);
    }
    private TextView optLabel, optHint;
    private boolean optRunning;

    /** 优化机器状态：开始时只改这一条的字（一次刷新），做完了一次出整张结果卡片（再一次刷新）。 */
    private void optimize() {
        if (optRunning) return;
        optRunning = true;
        set(optLabel, "正在优化…");
        set(optHint, "清后台 › 提速 › 省电");
        final long t0 = System.currentTimeMillis();
        Optimizer.run(ctx, Cleaner.foregroundApp(ctx), new Optimizer.Done() { @Override public void done(Optimizer.Result r) {
            optRunning = false;
            set(optLabel, "优化机器状态");
            set(optHint, "用了 " + Math.max(1, (System.currentTimeMillis() - t0 + 500) / 1000) + " 秒");
            showResult(r);
        } });
    }

    private void showResult(Optimizer.Result r) {
        optCard.removeAllViews();
        optCard.addView(Blocks.cap(ctx, "Result"));
        optCard.addView(Ui.text(ctx, r.summary(), 16, true));
        for (String l : r.details()) { TextView t = Ui.text(ctx, l, 13, false); t.setPadding(0, dp(2), 0, 0); optCard.addView(t); }
        if (!r.tips.isEmpty()) {
            TextView h = Ui.text(ctx, "还可以更省电：", 13, true);
            h.setPadding(0, dp(8), 0, dp(2));
            optCard.addView(h);
            for (final Optimizer.Suggestion s : r.tips) {
                LinearLayout row = new LinearLayout(ctx);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(3), 0, dp(3));
                TextView tt = Ui.text(ctx, s.text, 13, false);
                row.addView(tt, Blocks.weight(1));
                final TextView[] btn = new TextView[1];
                btn[0] = Blocks.button(ctx, s.action, false, new View.OnClickListener() { @Override public void onClick(View v) {
                    s.act.run();
                    btn[0].setText(L.t("已调整"));
                    btn[0].setEnabled(false);
                    seen = null;
                    handler.postDelayed(recheck, 700);
                } });
                btn[0].setMinHeight(dp(40));
                btn[0].setPadding(dp(10), dp(4), dp(10), dp(4));
                row.addView(btn[0]);
                optCard.addView(row, Blocks.match());
            }
        }
        vis(optCard, true);
        revealOpt();
    }

    /** 结果卡片没在这一页上（在下面）就往下翻，直到这一块的底边进到屏幕里或者这一块到了页顶。 */
    private void revealOpt() {
        if (scroll == null || optBox == null) return;
        scroll.post(new Runnable() { @Override public void run() {
            boolean moved = false;
            for (int g = 0; g < 8; g++) {
                int y = scroll.getScrollY();
                if (optBox.getBottom() <= y + scroll.getHeight() || optBox.getTop() <= y) break;
                if (!scroll.page(1)) break;
                moved = true;
            }
            if (moved) scroll.firePage();
        } });
    }

    /** 打开面板时后台正在预编译应用（compile.sh）：按钮右边的小字写进度，不用去设置里找（#558）。 */
    private void paintCompile() {
        if (optRunning || optHint == null) return;
        String hint = "清后台 · 提速 · 省电";
        try {
            java.util.Map<String, String> m = HostLink.kv(HostLink.CTL + "compile.status");
            String st = m.get("state");
            long t = TaskCards.num(m, "time", 0);
            if ("running".equals(st) && (t == 0 || TaskCards.now() - t < 1800)) {
                long i = TaskCards.num(m, "index", 0), n = TaskCards.num(m, "total", 0);
                hint = n > 0 ? L.f("正在后台优化应用 {0}/{1}", i, n) : L.t("正在后台优化应用");
            }
        } catch (Throwable ignored) { }
        set(optHint, hint);
    }

    /** 设置里可以关掉的分组（#260 屏幕旋转，#680 画面增强 / 优化机器状态 / 重启 Kindle）。刷新模式还要看宿主支不支持，在 readStatus 里。 */
    private void syncSections() {
        vis(rotBox, showSection(ctx, "panel_rotate"));
        vis(enhanceBox, showSection(ctx, "panel_enhance"));
        vis(optBox, showSection(ctx, "panel_opt"));
        vis(rebootBar, showSection(ctx, "panel_reboot"));
    }

    /** 面板里的一组要不要显示（设置 → 桌面外观与面板，#260 KV）。 */
    static boolean showSection(android.content.Context c, String key) {
        try { return Store.prefs(c, "home").getBoolean(key, true); } catch (Throwable t) { return true; }
    }

    /** 面板里的一组（2026-12 重建）：栏目头 + 粗线，下面是内容，没有外框。第一个子控件是标题 TextView（刷新 / 通知会改它的字）。 */
    private LinearLayout group(String title) {
        LinearLayout g = new LinearLayout(ctx);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setBackground(new Blocks.Open(0, 0));
        TextView head = Blocks.sectionText(ctx, title);
        if (compact) head.setPadding(0, dp(8), 0, dp(4));
        g.addView(head);
        return g;
    }

    /** 顶上工具条的一格：图标 + 小字，整格可点（高 64dp）。 */
    private View navBtn(Icons.Kind k, String label, View.OnClickListener l) {
        LinearLayout c = new LinearLayout(ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER);
        c.setPadding(0, dp(10), 0, dp(8));
        c.setMinimumHeight(dp(64));
        c.addView(new Icons.IconView(ctx, k), Blocks.lp(dp(24), dp(24)));
        TextView t = Ui.text(ctx, label, 14, false);   // 第十二轮：常规字重（四个都粗体，一条发黑）
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(0, dp(6), 0, 0);
        c.addView(t, Blocks.match());
        c.setClickable(true);
        c.setOnClickListener(l);
        Blocks.fast(c, true);
        return c;
    }

    private View navSep() {
        View v = Blocks.vrule(ctx);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Blocks.hairline(ctx), ViewGroup.LayoutParams.MATCH_PARENT);
        p.topMargin = dp(22); p.bottomMargin = dp(22);   // 竖线短一些，只是个分隔的提示
        v.setLayoutParams(p);
        return v;
    }

    /** 分段条的外框（和 Blocks.SegBar 同一个样子）：圆角细框，里面的格子由 paintRefresh / paintRotate 画选中的黑块。 */
    private static final class SegFrame extends LinearLayout {
        SegFrame(Context c) {
            super(c);
            // 第十二轮：和设置页一样去掉外框，只有选中那一档是一颗黑胶囊（面板上两条长空心胶囊显得笨）
            int st = Blocks.stroke(c);
            setPadding(st, st, st, st);
        }
    }

    /** “− 方块条 +”：两边的方块点一下走一格（一格 = 条上的一个方块）。 */
    private LinearLayout levelRow(Icons.Kind lo, Icons.Kind hi, final Blocks.BlockBar bar, final String cmd) {
        LinearLayout r = new LinearLayout(ctx);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(4), 0, dp(4));
        r.addView(stepBox(lo, 16, new View.OnClickListener() { @Override public void onClick(View v) { step(bar, cmd, -1); } }));   // 减的一头图标小一号（暖光两头以前一样大）
        LinearLayout.LayoutParams bp = Blocks.weight(1);
        bp.leftMargin = dp(4); bp.rightMargin = dp(4);
        r.addView(bar, bp);
        r.addView(stepBox(hi, new View.OnClickListener() { @Override public void onClick(View v) { step(bar, cmd, 1); } }));
        return r;
    }

    private View stepBox(Icons.Kind k, View.OnClickListener l) { return stepBox(k, 24, l); }
    private View stepBox(Icons.Kind k, int sz, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(ctx);   // 只画图标，不套方框（扩大点按区到 56×52dp，且按下时不让外层滚动拦截）
        f.addView(new Icons.IconView(ctx, k), new FrameLayout.LayoutParams(dp(sz), dp(sz), Gravity.CENTER));
        f.setLayoutParams(Blocks.lp(dp(56), dp(52)));
        f.setClickable(true);
        f.setOnClickListener(l);
        Blocks.fast(f, true);
        return f;
    }

    private void step(Blocks.BlockBar bar, String cmd, int dir) {
        int max = Math.max(1, barMax(bar));
        int unit = Math.max(1, Math.round(max / 24f));
        int v = Math.max(0, Math.min(max, bar.value() + dir * unit));
        if (v == bar.value()) return;
        long now = android.os.SystemClock.uptimeMillis();
        if ("light".equals(cmd)) lastLightSetAt = now; else if ("warmth".equals(cmd)) lastWarmSetAt = now;
        bar.setValue(v);
        HostLink.cmd(cmd + " " + v);
    }

    private int lightMax = 24;
    private long lastLightSetAt = 0, lastWarmSetAt = 0, lastBtSetAt = 0, lastRefreshSetAt = 0, lastEnhanceSetAt = 0, lastInvertSetAt = 0, lastWifiSetAt = 0;
    private int barMax(Blocks.BlockBar b) { return lightMax; }

    private static Icons.Kind icon(String id) {
        if ("wifi".equals(id)) return Icons.Kind.WIFI;
        if ("bt".equals(id)) return Icons.Kind.BLUETOOTH;
        if ("invert".equals(id)) return Icons.Kind.MOON;
        if ("clear".equals(id)) return Icons.Kind.REFRESH;
        if ("xfer".equals(id)) return Icons.Kind.UPLOAD;
        if ("shot".equals(id)) return Icons.Kind.CAMERA;
        if ("kindle".equals(id)) return Icons.Kind.EXIT;
        if ("home".equals(id)) return Icons.Kind.HOME;
        if ("clean".equals(id)) return Icons.Kind.CLEAN;
        if ("anim".equals(id)) return Icons.Kind.SWIPE;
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

    /** 和经典面板的快捷开关做同样的事（同样的宿主命令和设置键）。 */
    private void action(String id) {
        if (LightOff.ID.equals(id)) {
            // #577：关到 0 / 恢复到关之前的亮度；亮度条当场跟着变，1.5 秒内不让宿主的旧状态把它改回去
            boolean hw = hasWarm();
            int[] r = LightOff.toggle(ctx, light.value(), hw ? warm.value() : 0, hw, lightMax);
            lastLightSetAt = lastWarmSetAt = android.os.SystemClock.uptimeMillis();
            light.setValue(r[0]);
            if (hw) warm.setValue(r[1]);
            paintTiles();
            return;
        }
        if ("tlock".equals(id)) { finish(); Panel.touchLock(ctx); return; }
        if ("sleep".equals(id)) { finish(); Panel.sleepNow(handler); return; }   // #410：和经典面板同一条路（宿主 sleepnow）
        if ("wifi".equals(id)) {
            wifiOn = wifiOn == 1 ? 0 : 1;
            lastWifiSetAt = android.os.SystemClock.uptimeMillis();
            HostLink.cmd("wifi " + wifiOn);
            paintTiles();
            handler.removeCallbacks(statusReq);
            handler.removeCallbacks(statusReqLate);
            handler.postDelayed(statusReq, 3200L);
            handler.postDelayed(statusReqLate, 6000L);
        }
        else if ("bt".equals(id)) {
            btOn = btOn == 1 ? 0 : 1;
            lastBtSetAt = android.os.SystemClock.uptimeMillis();
            HostLink.cmd(btOn == 1 ? "bt enable" : "bt disable");
            paintTiles();
            VeraToast.show(ctx, btOn == 1 ? "正在打开蓝牙…（长按进入配对）" : "正在关闭蓝牙…");
        }
        else if ("invert".equals(id)) {
            invertOn = invertOn == 1 ? 0 : 1;
            lastInvertSetAt = android.os.SystemClock.uptimeMillis();
            HostLink.cmd("invert");
            paintTiles();
        }
        else if ("clear".equals(id)) {
            // 先收起面板、等它从屏幕上下去（约 0.5 秒）再整屏刷新：以前面板还在时就刷，刷完收起面板又在那块留下残影
            finish();
            handler.postDelayed(new Runnable() { @Override public void run() { HostLink.cmd("clear"); } }, 500);
        }
        else if ("xfer".equals(id)) {
            // 群里反馈“面板里的手机管理点了没反应”：以前只悄悄开 / 关，不给地址；后来打开后整页跳进手机管理页（#402：只想看一眼地址也得再退出来）。
            // 现在打开后在方块下面出地址 + PIN 的小卡片（XferPop，10 秒后收起，点它进完整页），关掉时提示一句
            Transfer t = Transfer.get(ctx);
            if (t.running()) { if (xferPop != null) xferPop.hide(); t.stop(); VeraToast.show(ctx, "已关闭手机管理"); }
            else if (!t.start()) VeraToast.show(ctx, "手机管理没打开：" + t.lastError());
            else if (xferPop == null) { HostLink.cmd("status"); finish(); XferPop.openPage(ctx); return; }
            else xferPop.show();
            HostLink.cmd("status");
            paintTiles();
        }
        else if ("shot".equals(id)) { finish(); handler.postDelayed(new Runnable() { @Override public void run() { WebAdmin.saveScreenshot(ctx, true); } }, 800); }
        else if ("kindle".equals(id)) Panel.confirmExitKindle(ctx, new Runnable() { @Override public void run() { finish(); } });
        else if ("home".equals(id)) goHome();
        else if ("anim".equals(id)) { animOn = animOn > 0 ? 0 : animLast; HostLink.settings("KFB_ANIM_MODE=" + animOn + "\n"); paintTiles(); }
        else if ("lightf".equals(id)) { lightfOn = lightfOn > 0 ? 0 : Panel.lightfLast; HostLink.settings("KFB_LIGHTF=" + lightfOn + "\n"); paintTiles(); }
        else if ("settings".equals(id)) {
            finish();
            SettingsActivity.open(ctx);   // 盖在当前应用上面，返回 / ✕ 回到这个应用
        }
        else if ("switch".equals(id)) { start(new Intent(ctx, SwitcherActivity.class)); finish(); }
        else if ("restart".equals(id)) { finish(); RestartCover.restart(ctx); }
        else if ("rotate".equals(id)) {
            pickRotate(BlocksSettings.quickRotateNext(ctx, rotMode));   // 竖屏 ↔ 上次用的横屏（#259）
        }
        else if ("stop".equals(id)) HostLink.cmd("stop");
        else if ("clean".equals(id)) { String prev = Cleaner.foregroundApp(ctx); finish(); Panel.cleanNow(ctx, prev); }
    }

    /** 回到 VeraDroid 桌面（和经典面板的“桌面”一样）：先收起面板再开桌面。 */
    private void goHome() {
        finish();
        start(HomeActivity.homeIntent(ctx));
    }

    private void start(Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try { ctx.startActivity(i); } catch (Throwable t) { android.util.Log.w("VeraHome", "panel start: " + t); }
    }

    private WindowManager.LayoutParams params() {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.OPAQUE);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.windowAnimations = 0;
        lp.setTitle("VeraPanel");
        return lp;
    }

    /** #495：清除面板复用时可能残留的按下态、选中态、焦点态与软件反色层，并显式加固顶部区域白底黑字。 */
    private static void clearTouchState(View v) {
        if (v == null) return;
        v.setPressed(false);
        v.setSelected(false);
        if (v.isFocused()) v.clearFocus();
        if (v.getLayerType() != View.LAYER_TYPE_NONE) v.setLayerType(View.LAYER_TYPE_NONE, null);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) clearTouchState(g.getChildAt(i));
        }
    }

    private void enforceHeaderSurface() {
        root.setBackgroundColor(Color.WHITE);
        if (scroll != null) scroll.setBackgroundColor(Color.WHITE);
        body.setBackgroundColor(Color.WHITE);
        top.setBackgroundColor(Color.WHITE);
        upBtn.setBackgroundColor(Color.WHITE);
        if (clock != null) { clock.setBackgroundColor(Color.WHITE); clock.setTextColor(Color.BLACK); }
        if (info != null) { info.setBackgroundColor(Color.WHITE); info.setTextColor(Color.BLACK); }
        if (mem != null) { mem.setBackgroundColor(Color.WHITE); mem.setTextColor(Color.BLACK); }
    }

    private void open() {
        if (showing) return;
        showing = true;
        // #523/#524/#534-1：面板盖在第三方阅读应用（如微信读书）上时屏蔽宿主左右边缘点屏翻页区，
        // 避免最右侧“回到 Kindle”、最左侧 Wi-Fi 及背光 ± 按钮被 veradroid-input 吞掉变成翻页键。
        TapZones.cover("panel", true);
        clearTouchState(root);
        enforceHeaderSurface();
        if (scroll != null) scroll.scrollTo(0, 0);
        // #200：面板打开时让开全局状态栏（面板顶上自己有时间和电量）；以前状态栏盖在面板的时钟那一行上
        StatusBarService.suppress(StatusBarService.PANEL_OWNER_TOKEN, true); StatusBarService.refresh(ctx);
        HostLink.epdHint(Panel.PANEL_HINT_MS, Panel.PANEL_HINT_PCT);
        set(clock, Ui.clock(ctx));
        paintMem();
        paintCompile();
        readStatus();
        syncApp();
        if (!attached) {
            Perf.measure(root, "blocks panel");
            try { wm.addView(root, params()); attached = true; }
            catch (Throwable t) { android.util.Log.w("VeraHome", "panel: " + t); showing = false; TapZones.cover("panel", false); return; }
        } else {
            Perf.measure(root, "blocks panel (reused)");
            root.setVisibility(View.VISIBLE);
            root.invalidate();
        }
        CtlWatch.add(statusWatch);
        // #511：通知栏查询延后到首帧之后，status 刷新延后 250ms，避免在面板首次绘制窗口内跨进程 IPC 和宿主 LIPC 抢 CPU
        handler.removeCallbacks(notesSync);
        handler.post(notesSync);
        handler.removeCallbacks(statusOpenReq);
        handler.postDelayed(statusOpenReq, 250L);
        handler.removeCallbacks(recheck);
        handler.postDelayed(recheck, 950L);
        // 宿主写状态文件要读十来个 lipc 属性，慢的机器上（KT6 模拟器）超过 700 ms：再看一次，不然亮度条要到下次打开才出来
        handler.postDelayed(recheck, 2600L);
    }

    private final Runnable recheck = new Runnable() { @Override public void run() { if (showing) readStatus(); } };

    private void finish() {
        if (!showing) return;
        showing = false;
        TapZones.cover("panel", false);
        clearTouchState(root);
        CtlWatch.remove(statusWatch);
        handler.removeCallbacks(recheck);
        handler.removeCallbacks(liveSync);
        handler.removeCallbacks(guardRecheck);
        handler.removeCallbacks(statusReq);
        handler.removeCallbacks(statusReqLate);
        handler.removeCallbacks(statusOpenReq);
        handler.removeCallbacks(notesSync);
        HostLink.epdHint(Panel.PANEL_HINT_MS, Panel.PANEL_HINT_PCT);
        if (xferPop != null) xferPop.hide();
        root.setVisibility(View.GONE);
        StatusBarService.suppress(StatusBarService.PANEL_OWNER_TOKEN, false); StatusBarService.refresh(ctx);
        // 下次打开面板时不再带着上次的结果
        if (!optRunning && optCard != null) { optCard.setVisibility(View.GONE); optCard.removeAllViews(); set(optHint, "清后台 · 提速 · 省电"); }
    }

    private void destroy() {
        CtlWatch.remove(statusWatch);
        handler.removeCallbacksAndMessages(null);
        showing = false;
        TapZones.cover("panel", false);
        if (attached) { try { wm.removeViewImmediate(root); } catch (Throwable ignored) { } attached = false; }
    }

    private static void set(TextView v, String t) { t = L.t(t); if (v != null && !t.contentEquals(v.getText())) v.setText(t); }

    /** 可用内存那一行；读不出 /proc/meminfo 就整行不显示。 */
    private void paintMem() { String m = Cleaner.memLine(); vis(mem, m.length() > 0); set(mem, m); }
    private static void vis(View v, boolean on) { if (v != null && (v.getVisibility() == View.VISIBLE) != on) v.setVisibility(on ? View.VISIBLE : View.GONE); }

    /** 只读状态 / 设置文件；内容没变且不在防回跳窗口内就直接返回（不用 1 秒精度的 lastModified 捷径，避免同秒 status_patch 漏刷新）。 */
    private void readStatus() {
        Map<String, String> st = HostLink.status(ctx);
        Map<String, String> cfg = HostLink.kv(HostLink.KFB + "settings");
        long nowMs = android.os.SystemClock.uptimeMillis();
        boolean guarded = (nowMs - lastLightSetAt <= 1500L) || (nowMs - lastWarmSetAt <= 1500L)
            || (nowMs - lastBtSetAt <= 5000L) || (nowMs - lastRefreshSetAt <= 3000L)
            || (nowMs - lastEnhanceSetAt <= 3000L)
            || (nowMs - lastInvertSetAt <= 3000L) || (nowMs - lastWifiSetAt <= 3000L);
        Transfer xfer = Transfer.get(ctx);
        String curRot = String.valueOf(HostLink.num(cfg, "KFB_ROTATE", 0));
        String key = new java.util.TreeMap<String, String>(st).toString() + new java.util.TreeMap<String, String>(cfg).toString()
            + "|" + xfer.running() + ":" + xfer.port() + ":" + xfer.pin() + "|r=" + curRot + "|" + (System.currentTimeMillis() / 60000L);
        if (!guarded && key.equals(seen)) return;
        seen = guarded ? null : key;
        set(clock, Ui.clock(ctx));
        StringBuilder sb = new StringBuilder();
        sb.append(L.dateFormat("M月d日 EEE").format(new Date()));
        if (st.get("battery") != null) {
            sb.append("  ·  ").append(L.t("电量 " + st.get("battery") + "%" + ("1".equals(st.get("charging")) ? " 充电中" : "")));   // 单独翻：日文日期里有汉字，整句查不到
        }
        set(info, sb.toString());
        lightMax = HostLink.num(st, "lightmax", 24);
        boolean hasLight = HostLink.num(st, "haslight", 1) == 1, hasWarm = HostLink.num(st, "haswarmth", 0) == 1, hasAuto = HostLink.num(st, "haslightauto", 0) == 1;
        vis(lightBox, hasLight);
        vis(warmRow, hasWarm); vis((View) warmRow.getTag(), hasWarm);
        vis(autoRow, hasAuto); vis((View) autoRow.getTag(), hasAuto);
        light.setMax(lightMax); warm.setMax(lightMax);
        if (nowMs - lastLightSetAt > 1500L) light.setValue(HostLink.num(st, "light", 0));
        if (nowMs - lastWarmSetAt > 1500L) warm.setValue(HostLink.num(st, "warmth", 0));
        if (hasAuto && autoSwitch.isOn() != (HostLink.num(st, "lightauto", 0) == 1)) autoSwitch.set(HostLink.num(st, "lightauto", 0) == 1);
        if (nowMs - lastWifiSetAt > 3000L) wifiOn = HostLink.num(st, "wifi", 1);
        String ssidRaw = st.get("ssid");
        String lanRaw = st.get("lanip");
        wifiConnected = (wifiOn == 1) && MiniLogic.wifiConnected(String.valueOf(wifiOn), lanRaw, st.get("wificonn"));
        wifiSsid = (wifiConnected && ssidRaw != null) ? ssidRaw.trim() : "";
        if (nowMs - lastInvertSetAt > 3000L) invertOn = HostLink.num(cfg, "KFB_INVERT", HostLink.num(st, "invert", 0));
        if (nowMs - lastBtSetAt > 5000L) btOn = HostLink.num(st, "bton", 0);
        try { animOn = Integer.parseInt(cfg.get("KFB_ANIM_MODE")); } catch (Throwable ignored) { animOn = 0; }
        if (animOn > 0) animLast = animOn;
        lightfOn = Math.max(0, Math.min(3, HostLink.num(cfg, "KFB_LIGHTF", 0)));
        if (lightfOn > 0) Panel.lightfLast = lightfOn;
        boolean hasSmooth = cfg.containsKey("KFB_SMOOTH");
        vis(refreshBox, hasSmooth && showSection(ctx, "panel_refresh"));
        syncSections();   // 面板留在后台时设置里关掉也要跟着藏（群反馈：关了仍显示）
        if (hasSmooth && nowMs - lastRefreshSetAt > 3000L) {
            globalSmoothMode = HostLink.num(cfg, "KFB_SMOOTH", 2);
            if (appPkg == null || !appHasSmooth) {
                smoothMode = globalSmoothMode;
                paintRefresh();
            }
        }
        if (nowMs - lastEnhanceSetAt > 3000L) {
            globalDarkenLevel = Math.max(0, Math.min(3, HostLink.num(cfg, "KFB_DARKEN", 0)));
            globalBleachLevel = Math.max(0, Math.min(3, HostLink.num(cfg, "KFB_BLEACH", 0)));
            boolean dirty = false;
            if (appPkg == null || !appHasDarken) { darkenLevel = globalDarkenLevel; dirty = true; }
            if (appPkg == null || !appHasBleach) { bleachLevel = globalBleachLevel; dirty = true; }
            if (dirty) paintEnhance();
        }
        rotMode = curRot;
        paintRotate();
        paintTiles();
        if (guarded && showing) {
            long guardWait = 0L;
            if (nowMs - lastLightSetAt <= 1500L) guardWait = Math.max(guardWait, 1500L - (nowMs - lastLightSetAt));
            if (nowMs - lastWarmSetAt <= 1500L) guardWait = Math.max(guardWait, 1500L - (nowMs - lastWarmSetAt));
            if (nowMs - lastBtSetAt <= 5000L) guardWait = Math.max(guardWait, 5000L - (nowMs - lastBtSetAt));
            if (nowMs - lastRefreshSetAt <= 3000L) guardWait = Math.max(guardWait, 3000L - (nowMs - lastRefreshSetAt));
            if (nowMs - lastEnhanceSetAt <= 3000L) guardWait = Math.max(guardWait, 3000L - (nowMs - lastEnhanceSetAt));
            if (nowMs - lastInvertSetAt <= 3000L) guardWait = Math.max(guardWait, 3000L - (nowMs - lastInvertSetAt));
            if (nowMs - lastWifiSetAt <= 3000L) guardWait = Math.max(guardWait, 3000L - (nowMs - lastWifiSetAt));
            handler.removeCallbacks(guardRecheck);
            handler.postDelayed(guardRecheck, Math.max(200L, guardWait + 80L));
        }
    }

    private void pickRotate(final int idx) {
        final String val = ROT_VALS[idx];
        String prev = rotMode;
        int pDeg = 0;
        try { pDeg = Integer.parseInt(prev); } catch (Throwable ignored) { }
        int nDeg = Integer.parseInt(val);
        if (nDeg % 180 != pDeg % 180) {
            Panel.showSystemConfirm(ctx, "切换横竖屏", "切换横竖屏需要重启安卓（约 1 分钟），确定切换吗？", "确定", new Runnable() {
                @Override public void run() {
                    rotMode = val;
                    seen = null;
                    paintRotate();
                    finish();
                    BlocksSettings.applyRotation(ctx, val);   // 横竖互换：先盖上“正在切换横竖屏”再重启
                }
            });
        } else {
            rotMode = val;
            seen = null;
            paintRotate();
            BlocksSettings.applyRotation(ctx, val);
            VeraToast.show(ctx, "已切换为" + ROT_LABELS[idx]);
        }
    }

    private void paintRotate() {
        for (int i = 0; i < rotBtns.length; i++) {
            TextView b = rotBtns[i];
            if (b == null) continue;
            boolean on = ROT_VALS[i].equals(rotMode);
            b.setBackground(on ? new Blocks.Knob(ctx) : null);
            b.setTextColor(on ? Color.WHITE : Color.BLACK);
            Fonts.apply(b, on);
        }
    }

    private void paintRefresh() {
        for (int i = 0; i < refreshBtns.length; i++) {
            TextView b = refreshBtns[i];
            if (b == null) continue;
            boolean on = (smoothMode == REFRESH_VALS[i]);
            b.setBackground(on ? new Blocks.Knob(ctx) : null);
            b.setTextColor(on ? Color.WHITE : Color.BLACK);
            Fonts.apply(b, on);
        }
        paintPresets();
    }

    private void tile(String id, boolean on) { Tile t = tiles.get(id); if (t != null) t.set(on); }

    private boolean hasWarm() { return warmRow != null && warmRow.getVisibility() == View.VISIBLE; }

    private void paintTiles() {
        Tile lo = tiles.get(LightOff.ID);
        if (lo != null && light != null) {   // 亮着 = 实心；名字写“前光 开 / 关”
            boolean lit = LightOff.on(light.value(), warm == null ? 0 : warm.value(), hasWarm());
            lo.set(lit);
            lo.setCaption(lit ? "前光 开" : "前光 关");
        }
        tile("wifi", wifiOn == 1);
        Tile wt = tiles.get("wifi");
        if (wt != null) {
            if (wifiOn != 1) wt.setCaption("Wi-Fi");
            else if (wifiConnected && wifiSsid.length() > 0) wt.setCaption(wifiSsid);
            else wt.setCaption(wifiConnected ? "已连接" : "未连接");
        }
        tile("bt", btOn == 1);
        tile("invert", invertOn == 1);
        tile("anim", animOn > 0);
        tile("lightf", lightfOn > 0);
        tile("xfer", Transfer.get(ctx).running());
    }

    /** 通知：最多 4 条（多的写“还有 n 条”），点一条打开它，右边 × 去掉；一条都没有时整块不显示。 */
    private static final int MAX_NOTES = 4;
    private void loadNotes() {
        StatusBarNotification[] list = NotifService.active();
        java.util.List<StatusBarNotification> show = new java.util.ArrayList<StatusBarNotification>();
        for (StatusBarNotification sbn : list) {
            Notification n = sbn.getNotification();
            if (n == null || n.extras == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
            if (n.extras.getCharSequence(Notification.EXTRA_TITLE) == null && n.extras.getCharSequence(Notification.EXTRA_TEXT) == null) continue;
            show.add(sbn);
        }
        StringBuilder sig = new StringBuilder();
        for (StatusBarNotification s : show) sig.append(s.getKey()).append(s.getPostTime()).append(';');
        if (sig.toString().equals(notesList.getTag())) return;
        notesList.setTag(sig.toString());
        notesList.removeAllViews();
        vis(notesBox, !show.isEmpty());
        if (show.isEmpty()) return;
        set(notesHead, "通知 · " + show.size());
        int clearable = 0;
        for (StatusBarNotification s : show) if (s.isClearable()) clearable++;
        int n0 = 0;
        for (final StatusBarNotification sbn : show) {
            if (n0 >= MAX_NOTES) break;
            Notification n = sbn.getNotification();
            CharSequence nt = n.extras.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence body = n.extras.getCharSequence(Notification.EXTRA_TEXT);
            if (n0 > 0) notesList.addView(Blocks.hair(ctx));
            LinearLayout r = new LinearLayout(ctx);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(12), dp(6), dp(6), dp(6));
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView t = Ui.text(ctx, nt == null ? "" : nt.toString(), 16, true);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(t);
            if (body != null) {
                TextView bt = Ui.text(ctx, body.toString(), 13, false);
                bt.setMaxLines(2);
                bt.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(bt);
            }
            final PendingIntent pi = n.contentIntent;
            col.setClickable(true);
            col.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                try { if (pi != null) pi.send(); } catch (Exception ignored) { }
                NotifService s = NotifService.instance;
                if (s != null && sbn.isClearable()) s.cancelNotification(sbn.getKey());
                finish();
            } });
            Blocks.fast(col);
            r.addView(col, Blocks.weight(1));
            if (sbn.isClearable()) {
                FrameLayout x = new FrameLayout(ctx);
                x.addView(new Icons.IconView(ctx, Icons.Kind.CLOSE), new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
                x.setClickable(true);
                x.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                    NotifService s = NotifService.instance;
                    if (s != null) s.cancelNotification(sbn.getKey());
                    notesList.setTag(null);
                    handler.postDelayed(new Runnable() { @Override public void run() { if (showing) loadNotes(); } }, 150);
                } });
                Blocks.fast(x);
                r.addView(x, Blocks.lp(dp(44), dp(44)));
            }
            notesList.addView(r, Blocks.match());
            n0++;
        }
        if (show.size() > MAX_NOTES || clearable > 0) {
            LinearLayout foot = new LinearLayout(ctx);
            foot.setGravity(Gravity.CENTER_VERTICAL);
            foot.setPadding(dp(12), dp(4), dp(8), dp(8));
            TextView more = Ui.text(ctx, show.size() > MAX_NOTES ? "还有 " + (show.size() - MAX_NOTES) + " 条" : "", 13, false);
            foot.addView(more, Blocks.weight(1));
            if (clearable > 0) {
                foot.addView(Blocks.button(ctx, "全部清除", false, new View.OnClickListener() { @Override public void onClick(View v) {
                    NotifService s = NotifService.instance;
                    if (s != null) for (StatusBarNotification n : NotifService.active()) if (n.isClearable()) s.cancelNotification(n.getKey());
                    notesList.setTag(null);
                    handler.postDelayed(new Runnable() { @Override public void run() { if (showing) loadNotes(); } }, 150);
                } }));
            }
            notesList.addView(Blocks.hair(ctx));
            notesList.addView(foot, Blocks.match());
        }
    }

    private int dp(int v) { return Ui.dp(ctx, v); }
}
