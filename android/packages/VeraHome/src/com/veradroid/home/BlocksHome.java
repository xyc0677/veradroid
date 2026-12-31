package com.veradroid.home;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Build;
import android.text.TextUtils;
import android.util.SparseArray;
import android.view.Gravity;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Map;

/**
 * “方块”界面风格（设置／界面风格）：底部四个标签 首页 / 文件 / 应用 / 我的，每个标签和“我的”下面的设置页
 * 都是一棵完整的控件树，挂在同一个 FrameLayout 里只切换可见性（和经典风格的主页 / 书库一样：换页面只刷一次）。
 * 每一页记一个“签名”（它用到的数据），签名没变就直接换上去，变了才在显示之前同步重搭。
 *
 * 数据全部来自现有的地方：书库索引和封面（{@link Lib}）、阅读进度（reader 偏好）、阅读时长（{@link Stats}）、
 * 应用列表和图标（{@link HomeActivity}）、宿主的状态和设置文件（{@link HostLink}）。
 */
final class BlocksHome {
    static final int HOME = 0, FILES = 1, APPS = 2, ME = 3;
    static final int S_DISPLAY = 10, S_POWER = 11, S_STORAGE = 12, S_ABOUT = 13, S_CARDS = 14, S_LIBRARY = 15;
    /** 经典设置的各类做成的方块设置页：S_CATS = 分类列表（全部设置），S_CATS + 1 + t = 第 t 类。只在点进去时搭，回到标签页时拆掉。 */
    static final int S_CATS = 30;
    static int catKey(int t) { return S_CATS + 1 + Math.max(-1, Math.min(HomeActivity.CAT_COUNT - 1, t)); }
    static boolean isCat(int key) { return key >= S_CATS && key <= S_CATS + HomeActivity.CAT_COUNT; }
    /** 设置页之间往里点（设备与关于 → 全部设置 → 手势）时记下来路，返回一层一层退。 */
    private final java.util.ArrayList<Integer> trail = new java.util.ArrayList<Integer>();

    final HomeActivity a;
    final SharedPreferences prefs;
    private final LinearLayout root;
    private final FrameLayout body;
    private final Blocks.Nav nav;
    private final TextView stLeft, stRight, stMid;
    private final SparseArray<View> pages = new SparseArray<View>();
    private final SparseArray<String> sigs = new SparseArray<String>();
    private int cur = -1;
    /** 设置页 / 全部书页的返回去处（一般是“我的”，从首页“全部”进来的回首页）。 */
    int backTo = ME;
    final BlocksFiles files;
    final BlocksSettings settings;

    BlocksHome(HomeActivity activity) {
        a = activity;
        prefs = Store.prefs(a, "home");
        files = new BlocksFiles(this);
        settings = new BlocksSettings(this);
        root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);   // 2026-12 第八轮：手指操作，导航回到底部（左侧竖排是给手写笔设备的）
        LinearLayout col = root;
        // 不涂底色：底下是 HomeActivity 的 page（白纸，首页标签有壁纸时是壁纸，见 HomeActivity.blocksWall）
        // 最上面一行小字：左边名字，右边时间和电量（只在换页面和整分钟时改）
        LinearLayout st = new LinearLayout(a);
        st.setOrientation(LinearLayout.HORIZONTAL);
        st.setGravity(Gravity.CENTER_VERTICAL);
        // 第八轮：像 Kindle 原生的状态行——左边名字、正中时间、右边网络和电量，常规字重，下面不画线，只靠留白
        st.setPadding(dp(20), dp(10), dp(20), dp(4));
        st.setBackgroundColor(Color.WHITE);   // 最上面一行小字不压在壁纸上
        stLeft = Ui.text(a, "", 13, false);
        stLeft.setSingleLine(true);
        st.addView(stLeft, Blocks.weight(1));
        stMid = Ui.text(a, "", 14, true);
        stMid.setGravity(Gravity.CENTER);
        st.addView(stMid, Blocks.weight(1));
        stRight = Ui.text(a, "", 13, false);
        stRight.setGravity(Gravity.END);
        stRight.setSingleLine(true);
        stRight.setVisibility(View.GONE);   // 第十轮：右边改成画出来的 Wi-Fi + 电池图标（文字只留给读屏）
        st.addView(stRight, new LinearLayout.LayoutParams(0, 0));
        stIcons = new StatusIcons(a);
        st.addView(stIcons, new LinearLayout.LayoutParams(0, dp(22), 1));
        col.addView(st);
        stRow = st;
        stRule = Ui.rule(a, 1, Color.BLACK);
        col.addView(stRule);
        stRule.setVisibility(View.GONE);
        body = new FrameLayout(a);
        col.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        nav = new Blocks.Nav(a, new String[] { "首页", "文件", "应用", "我的" },
            new Icons.Kind[] { Icons.Kind.HOME, Icons.Kind.FOLDER, Icons.Kind.GRID, Icons.Kind.USER }, new Blocks.Nav.Listener() {
                @Override public void onTab(int i) {
                    if (i == cur) { if (i == FILES && files.toRoot()) a.changed(); return; }
                    Blocks.swipe(a, order(i) > order(cur) ? Blocks.DIR_LEFT : Blocks.DIR_RIGHT, Blocks.KIND_PAGE);
                    show(i);
                    a.changed();
                }
            });
        root.addView(nav);
        applyNavTabs();
        if (a.standalone) nav.setVisibility(View.GONE);   // 盖在应用上面的设置：没有 首页 / 文件 / 应用 标签
    }

    View root() { return root; }

    static final String NAV_FILES = "nav_files", NAV_APPS = "nav_apps";
    /** #361：设置 › 外观 里可以把底栏的“文件”“应用”拿掉（“首页”“我的”一直在：设置从“我的”进）。 */
    void applyNavTabs() {
        if (nav == null) return;
        boolean f = prefs.getBoolean(NAV_FILES, true), ap = prefs.getBoolean(NAV_APPS, true);
        nav.setTabVisible(FILES, f);
        nav.setTabVisible(APPS, ap);
        if ((cur == FILES && !f) || (cur == APPS && !ap)) show(HOME);
    }

    /** 换页动画的方向：标签从左到右，设置页在“我的”的右边。 */
    private static int order(int key) { return key < 0 ? 0 : key >= 10 ? 4 : key; }

    /** 用户点进某一页（设置分类、全部书……）：往左擦；返回：往右擦。 */
    /** 打开经典设置第 t 类对应的方块设置页（-1 = 全部设置的分类列表）；返回时回到现在这一页。 */
    void openCat(int t) {
        int key = catKey(t);
        if (cur >= 10 && cur != key) trail.add(cur); else if (cur < 10) { trail.clear(); backTo = cur < 0 ? ME : cur; }
        go(key);
    }

    void go(int key) {
        // 儿童模式（R3）：孩子进不了设置页（书库照常），家长输 PIN 放行 30 分钟
        if (key >= 10 && key != S_LIBRARY && Kids.on(a) && !Kids.passing(a)) { KidsActivity.openGate(a); return; }
        if (key < 10 && cur < 10) Blocks.swipe(a, order(key) >= order(cur) ? Blocks.DIR_LEFT : Blocks.DIR_RIGHT, Blocks.KIND_PAGE);
        show(key);
        a.changed();
    }
    int current() { return cur < 0 ? HOME : cur; }
    int dp(int v) { return Ui.dp(a, v); }

    // ------------------------------------------------------------------ switching

    /** 显示一页：签名变了先同步重搭，再只让它可见。 */
    void show(int key) {
        Perf.measure(a.perfRoot(), "blocks " + key);
        if (key == HOME || key == FILES) a.ensureLib();
        if (key < 10) dropCats();
        a.blocksWall(key);
        View v = page(key);
        for (int i = 0; i < body.getChildCount(); i++) {
            View c = body.getChildAt(i);
            int vis = c == v ? View.VISIBLE : View.GONE;
            if (c.getVisibility() != vis) c.setVisibility(vis);
        }
        cur = key;
        if (key >= 10 && key != S_LIBRARY) prefs.edit().putInt("last_blocks_set", key).apply();
        a.syncBar();   // 设置页按用户的状态栏开关显示状态栏，标签页藏掉（#151 #182）
        nav.setActive(key == S_LIBRARY ? HOME : key >= 10 ? ME : key);
        if (key == HOME) { wereadWatch(); WeRead.maybeRefresh(a); }
        if (key == HOME) { tickClock(); BlocksCards.maybeFetchWeather(a, new BlocksCards.Changed() { @Override public void changed() { if (!a.isFinishing() && !a.isDestroyed() && cur == HOME) { dataChanged(); a.changed(); } } }); }
        if (key == ME) refreshMe();
        if (key >= 10) {   // 左上角“‹ 我的”：写上这一页实际会退回到哪里（从首页“全部”进来的是首页，从全部设置点进来的是全部设置……）
            View bl = v.findViewWithTag(Blocks.BACK_TAG);
            if (bl instanceof TextView) { String n = L.t(backName()); if (!n.contentEquals(((TextView) bl).getText())) ((TextView) bl).setText(n); }
        }
        if (key == catKey(HomeActivity.CAT_XFER_)) a.updateTransferInfo();
        a.syncXferTick();
    }

    /** 回到四个标签时把经典设置做成的那几页拆掉（不常用，留着占内存；512 MB 的机型也要跑）。 */
    private void dropCats() {
        trail.clear();
        for (int k = S_CATS; k <= S_CATS + HomeActivity.CAT_COUNT; k++) {
            View v = pages.get(k);
            if (v == null) continue;
            body.removeView(v);
            pages.remove(k);
            sigs.remove(k);
        }
    }

    /** 当前页的数据可能变了（书库扫完、封面做好、应用装卸）：签名变了就重搭当前页（一次刷新）；别的页等显示时再说。 */
    private final Runnable dataChangedLater = new Runnable() { @Override public void run() { dataChanged(); } };
    void dataChanged() {
        // 不用 isShown()：从应用回来的 onResume 里窗口还没显示，那时正要在第一帧之前把页面换好
        if (cur < 0 || root.getParent() == null || root.getVisibility() != View.VISIBLE) return;
        if (a.touching()) { a.afterTouch(dataChangedLater); return; }   // 手指还按着：抬手、点按处理完再换页（见 HomeActivity.touching）
        if (cur == HOME) WeRead.maybeRefresh(a);   // 回到桌面：微信读书卡片该刷新就在后台刷新（最多 6 小时一次）
        String s = sig(cur);
        if (!s.equals(sigs.get(cur))) show(cur);
        else if (cur == ME) refreshMe();
    }

    private View page(int key) {
        String s = sig(key);
        View v = pages.get(key);
        if (v != null && s.equals(sigs.get(key))) return v;
        // 首页：卡片的排列没变时只换掉数据变了的那几张卡片（天气取回来、统计变了、封面做好……），不整页重搭
        if (v != null && key == HOME && patchHome()) { sigs.put(key, s); return v; }
        View nv = build(key);
        if (v != null) body.removeView(v);
        nv.setVisibility(View.GONE);
        body.addView(nv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pages.put(key, nv);
        sigs.put(key, s);
        return nv;
    }

    /** 主页闲下来时：把四个标签先搭好、量好（不可见），第一次点哪个都只是换一棵树。 */
    void prebuild(View warmTarget) {
        for (int k : PREBUILD) {
            View v = pages.get(k);
            if (v != null && sig(k).equals(sigs.get(k))) continue;
            v = page(k);
            a.warmIn(v, body);
            return;   // 一次一页，下一次空闲再搭下一页
        }
    }
    /** 闲下来时先搭好的页：四个标签和“我的”下面的设置页（和经典风格的设置页一样都预先搭）。 */
    private static final int[] PREBUILD = Ui.ONE_CORE ? new int[] { HOME, FILES, APPS, ME }   // 单核：只搭四个标签，设置页点进去时再搭
        : new int[] { HOME, FILES, APPS, ME, S_DISPLAY, S_POWER, S_STORAGE, S_ABOUT, S_CARDS };
    boolean prebuilt() { for (int k : PREBUILD) if (pages.get(k) == null || !sig(k).equals(sigs.get(k))) return false; return true; }

    private String sig(int key) {
        String caps = Blocks.caps(a) + "/" + Fonts.weight(a);   // 英文小字、界面字重变了，每一页都要重搭
        switch (key) {
        case HOME: {
            Calendar c = Calendar.getInstance();
            return caps + "|" + Lib.version() + "|" + prefs.getString(BlocksCards.KEY, BlocksCards.DEFAULT) + "|pz" + prefs.getBoolean("poem_zh", false) + "|tc" + prefs.getBoolean(Deco.TodayStub.CLASSIC_KEY, false) + "|hd" + prefs.getBoolean("home_show_date", true) + "|mc" + prefs.getBoolean(Deco.MastheadView.CLASSIC_KEY, false) + "|" + Stats.weekMs(a) / 60000 + "|" + Stats.bookmarkCount(a)
                + "|" + prefs.getString("la_pkg", "") + "|" + prefs.getLong("la_time", 0) + "|" + BlocksCards.thumbVer + "|" + prefs.getString("blk_readers", "") + "|" + prefs.getLong("wx_at", 0) + prefs.getString("wx_city", "") + "|" + c.get(Calendar.DAY_OF_YEAR)
                + "|" + a.appsVersion() + "|v" + Vocab.version + "|" + prefs.getString("blk_quick", "") + "|" + a.libOn() + "|d" + Blocks.density(a) + "|sm" + Blocks.simpleMode(a) + "|" + prefs.getInt(Blocks.WALLCARD_KEY, 0) + "|" + prefs.getString("name", "VeraDroid") + "|wr" + WeRead.version + "|oh" + OneHand.on(a);
        }
        case FILES: return caps + "|" + files.sig();
        case APPS: return appsSig(caps, a.appsVersion());
        case ME: return caps + "|k" + Kids.version + "|v" + Vocab.version + "." + Vocab.dueCount(a) + "|" + UiMode.isExpert(a) + "|sm" + Blocks.simpleMode(a) + "|" + Stats.monthMs(a) / 60000 + "|" + Stats.bookmarkCount(a) + "|" + Lib.version() + "|" + prefs.getString("name", "VeraDroid");
        case S_LIBRARY: return caps + "|" + Lib.version() + "|" + libSort;
        default: return caps + "|" + settings.sig(key);
        }
    }

    private String appsSig(String caps, long appsVer) {
        return caps + "|" + appsVer + "|" + prefs.getInt("cols", 3) + "|" + prefs.getInt("iconstyle", 0) + "|" + prefs.getString("blk_pins", "") + prefs.getString("blk_hidden", "") + showHidden + prefs.getInt("sort", 0) + "|t" + IconPick.tileVer;
    }

    private View build(int key) {
        switch (key) {
        case HOME: return buildHome();
        case FILES: return files.build();
        case APPS: return buildApps();
        case ME: return buildMe();
        case S_LIBRARY: return buildLibrary();
        default: return settings.build(key);
        }
    }

    /** 已经搭好的某一页作废（设置改了它的内容），下次显示时重搭。 */
    void invalidate(int key) { sigs.put(key, "x"); }

    /** 按返回会回到的那一页叫什么（和 back() 用同一个来路）。 */
    private String backName() {
        int next = trail.isEmpty() ? backTo : trail.get(trail.size() - 1);
        switch (next) {
        case HOME: return "首页";
        case FILES: return "文件";
        case APPS: return "应用";
        case ME: return a.standalone ? "设置" : "我的";
        default: break;
        }
        View p = pages.get(next);
        if (p != null) {
            View t = p.findViewWithTag(Blocks.TITLE_TAG);
            if (t instanceof TextView && ((TextView) t).length() > 0) return ((TextView) t).getText().toString();
        }
        if (next == catKey(-1)) return "全部设置";
        return "返回";
    }

    boolean back() {
        if (inSeries()) { closeSeries(); return true; }   // R39：系列页按返回回到全部书
        if (cur >= 10) {
            Blocks.swipe(a, Blocks.DIR_RIGHT, Blocks.KIND_PAGE);
            int next = trail.isEmpty() ? backTo : trail.remove(trail.size() - 1);
            if (next == ME) prefs.edit().putInt("last_blocks_set", ME).apply();
            show(next);
            a.changed();
            return true;
        }
        if (cur == FILES && files.up()) { a.changed(); return true; }
        if (cur != HOME) { Blocks.swipe(a, Blocks.DIR_RIGHT, Blocks.KIND_PAGE); show(HOME); a.changed(); return true; }
        return true;
    }

    static final String TOPNAME_KEY = "topname";

    /** 自己的状态行（名字 / 时间 / 电量）。开着全局状态栏时藏起来，整个桌面只用全局那一条（#205）。 */
    View stRow, stRule;
    private StatusIcons stIcons;

    /**
     * 第十轮：状态栏右边——像 Kindle / reMarkable 那样用图标而不是“Wi-Fi 未连 · 59%”一串字。
     * Wi-Fi：三道弧 + 圆点；已连三道全画，开着没连只剩最外一道弧和小点，关了是外弧加一道斜杠。
     * 电池：圆角外框 + 正极小头，里面按电量涂黑；充电时框里画一道闪电（白描在黑底上 / 黑描在白底上）；右边数字百分比。
     */
    static final class StatusIcons extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.text.TextPaint tp = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
        private int wifi = -1, pct = -1; private boolean chg;
        StatusIcons(Context c) { super(c); }
        void set(int w, int b, boolean ch) {
            if (w == wifi && b == pct && ch == chg) return;
            wifi = w; pct = b; chg = ch; invalidate();
        }
        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density, h = getHeight(), x = getWidth();
            float cy = h / 2f;
            p.setColor(Color.BLACK);
            // 百分比
            if (pct >= 0) {
                tp.setTypeface(Fonts.typeface(getContext())); tp.setColor(Color.BLACK);
                tp.setTextSize(13 * getResources().getDisplayMetrics().scaledDensity * Ui.uiScale(getContext()));
                tp.setTextAlign(Paint.Align.RIGHT);
                String t = pct + "%";
                Paint.FontMetrics fm = tp.getFontMetrics();
                c.drawText(t, x, cy - (fm.ascent + fm.descent) / 2f, tp);
                x -= tp.measureText(t) + d * 6;
                // 电池
                float bw = d * 24, bh = d * 12, nub = d * 2.2f, r = d * 2.5f, sw = Math.max(1.5f, d * 1.2f);
                float l = x - bw - nub, t0 = cy - bh / 2f;
                p.setStyle(Paint.Style.FILL);
                c.drawRect(x - nub, cy - d * 3, x, cy + d * 3, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw);
                android.graphics.RectF box = new android.graphics.RectF(l + sw / 2, t0 + sw / 2, x - nub - sw / 2, t0 + bh - sw / 2);
                c.drawRoundRect(box, r, r, p);
                float in = sw + d * 1.5f;
                float fw = (box.width() - 2 * (in - sw / 2)) * Math.max(0, Math.min(100, pct)) / 100f;
                p.setStyle(Paint.Style.FILL);
                if (fw > 0) c.drawRect(box.left + in - sw / 2, box.top + in - sw / 2, box.left + in - sw / 2 + fw, box.bottom - in + sw / 2, p);
                if (chg) {   // 闪电：盖在电量上，先白描一圈再画黑
                    Path z = new Path();
                    float mx = box.centerX(), u = bh / 12f;
                    z.moveTo(mx + u * 1.2f, cy - u * 6.5f); z.lineTo(mx - u * 2.6f, cy + u * 0.8f); z.lineTo(mx - u * 0.1f, cy + u * 0.8f);
                    z.lineTo(mx - u * 1.2f, cy + u * 6.5f); z.lineTo(mx + u * 2.6f, cy - u * 0.8f); z.lineTo(mx + u * 0.1f, cy - u * 0.8f); z.close();
                    p.setColor(Color.WHITE); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(d * 2f); c.drawPath(z, p);
                    p.setColor(Color.BLACK); p.setStyle(Paint.Style.FILL); c.drawPath(z, p);
                }
                x = l - d * 14;
            }
            // Wi-Fi：圆心在底部的扇形三道弧
            if (wifi >= 0) {
                // #393：以前 R = 9dp、圆心 by = cy + 0.62R，三道弧半径 R/3、2R/3、R：整个图形落在 cy-3.4dp ~ cy+6.9dp，
                // 比旁边的电池（cy±6dp）整体偏下近 2dp、又矮又扁，最里面一道弧贴着圆点，看起来挤成一团。
                // 改成 R = 10.5dp，内弧从 0.38R 起（圆点和内弧之间留出空隙），图形上下以 cy 居中（外弧顶 = by - R，圆点底 = by + 点半径）
                float sw = Math.max(1.5f, d * 1.5f), dotR = sw * 1.05f;
                float R = d * 10.5f, cx = x - R, by = cy + (R - dotR) / 2f;
                p.setColor(Color.BLACK); p.setStrokeCap(Paint.Cap.ROUND);
                boolean on = wifi == MiniLogic.WIFI_LINK;
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw);
                for (int i = 1; i <= 3; i++) {
                    float rr = R * (0.38f + 0.31f * (i - 1));
                    android.graphics.RectF o = new android.graphics.RectF(cx - rr, by - rr, cx + rr, by + rr);
                    if (on || i == 3) c.drawArc(o, 225, 90, false, p);   // 没连上只剩最外一道弧
                }
                p.setStyle(Paint.Style.FILL);
                if (wifi != MiniLogic.WIFI_OFF) c.drawCircle(cx, by, on ? dotR : sw * 0.8f, p);
                if (wifi == MiniLogic.WIFI_OFF) {   // 关：斜杠
                    p.setStyle(Paint.Style.STROKE);
                    c.drawLine(cx - R * 0.85f, by - R * 1.05f, cx + R * 0.85f, by + R * 0.1f, p);
                }
                p.setStrokeCap(Paint.Cap.BUTT);
            }
        }
    }
    void ownStatus(boolean show) {
        int v = show ? View.VISIBLE : View.GONE;
        if (stRow != null && stRow.getVisibility() != v) stRow.setVisibility(v);
    }

    void refreshStatus(String clock, String state) {
        // 左上角小字单独一项（“顶栏文字”，#827）：以前用的是“桌面标题”，改了标题以后首页大标题和这里同一句话出现两遍
        String name = prefs.getString(TOPNAME_KEY, "VeraDroid");
        if (!name.contentEquals(stLeft.getText())) stLeft.setText(name);
        String r = state.trim().replaceAll("\\s{2,}", " · ");
        if (!r.contentEquals(stRight.getText())) stRight.setText(r);
        Map<String, String> hs = HostLink.status(a);
        int pct = -1;
        try { if (hs.get("battery") != null) pct = Integer.parseInt(hs.get("battery").trim()); } catch (Throwable ignored) { }
        stIcons.set(MiniLogic.wifiState(hs.get("wifi"), hs.get("lanip")), pct, "1".equals(hs.get("charging")));
        stIcons.setContentDescription(r);
        if (!clock.contentEquals(stMid.getText())) stMid.setText(clock);
    }

    // ------------------------------------------------------------------ minute tick: only the clock card's text changes

    private final List<TextView> clocks = new ArrayList<TextView>();
    private final List<BatteryCard> batts = new ArrayList<BatteryCard>();   // R65：电量卡片，跟时钟一样每分钟看一眼
    private int tickDay = -1;
    void tickClock() {
        String t = Ui.clock(a);
        for (TextView v : clocks) if (v.isAttachedToWindow() && !t.contentEquals(v.getText())) v.setText(t);
        for (BatteryCard b : batts) if (b.isAttachedToWindow()) b.refresh(false);   // 电量变 ≥1% / 皮套 / 充电变了 / 满 10 分钟才改字
        int day = Calendar.getInstance().get(Calendar.DAY_OF_YEAR);
        if (tickDay >= 0 && day != tickDay && cur == HOME) dataChanged();   // 过了零点：日期、日历、诗词都换（一天一次）
        tickDay = day;
    }

    // ------------------------------------------------------------------ 首页

    /** 首页上的一张卡片：它是哪张、挂在哪、搭它时用到的数据（{@link #cardSig}）。view 为 null = 那时没搭出来。 */
    private static final class Slot { String id, sig; View view; }
    private final List<Slot> homeSlots = new ArrayList<Slot>();
    private String homeLayoutSig;

    /** 首页的排列：哪些卡片、什么顺序、横竖屏、字体、遮盖、标题里的书数。这些变了要整页重搭。 */
    private String homeLayoutSig() {
        boolean wide = a.getResources().getDisplayMetrics().widthPixels > a.getResources().getDisplayMetrics().heightPixels;
        return Blocks.caps(a) + "/" + Fonts.weight(a) + "|" + prefs.getString(BlocksCards.KEY, BlocksCards.DEFAULT) + "|" + a.libOn()
            + "|d" + Blocks.density(a) + "|sm" + Blocks.simpleMode(a)
            + "|" + prefs.getInt(Blocks.WALLCARD_KEY, 0) + "|" + prefs.getString("name", "VeraDroid") + "|" + wide + "|" + (a.libOn() ? Lib.all().size() : 0) + "|g" + greetBucket()
            + "|mc" + prefs.getBoolean(Deco.MastheadView.CLASSIC_KEY, false)   // 经典刊头（#760）：上面的日期行跟着有无，整页重搭
            + "|oh" + OneHand.on(a);   // #412 单手模式：首页上面空出一块，整页重搭（不是只换卡片）
    }
    /** 问候语换档（早上 / 中午 / 下午 / 晚上、换日）时首页重搭。 */
    private static int greetBucket() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        int hr = cal.get(java.util.Calendar.HOUR_OF_DAY);
        return cal.get(java.util.Calendar.DAY_OF_YEAR) * 100 + (hr < 5 ? 0 : hr < 11 ? 1 : hr < 13 ? 2 : hr < 18 ? 3 : 4);
    }

    /** 一张卡片用到的数据（和 sig(HOME) 里的各项对应：每一项都至少落在一张卡片上）+ 这张卡片的大小（长按改大小后只换这一张，#431 模拟器上发现以前不换）。 */
    private String cardSig(String id) { return cardData(id) + "|cs" + cardSize(id); }
    private String cardData(String id) {
        int day = Calendar.getInstance().get(Calendar.DAY_OF_YEAR);
        if ("continue".equals(id)) return Lib.version() + "|" + prefs.getString("la_pkg", "") + "|" + prefs.getLong("la_time", 0) + "|" + BlocksCards.thumbVer + "|" + prefs.getString("blk_readers", "") + "|" + a.appsVersion();
        if ("stats".equals(id)) return Stats.weekMs(a) / 60000 + "|" + Stats.bookmarkCount(a);
        // 今日小票：今天读的分钟数 / 页数、连续天数、在读的书进度变了就重画；刊头：每天 + 连续天数
        if ("today".equals(id)) return Journal.minutes(a, Journal.today()) + "|" + Journal.dayPages(a, Journal.today()) + "|" + Journal.streak(a) + "|" + Lib.version() + "|" + day + "|tc" + prefs.getBoolean(Deco.TodayStub.CLASSIC_KEY, false);   // 经典小票开关（#431）
        if ("masthead".equals(id)) return day + "|" + Journal.streak(a) + "|mc" + prefs.getBoolean(Deco.MastheadView.CLASSIC_KEY, false);
        if ("recent".equals(id)) return String.valueOf(Lib.version());
        if ("weather".equals(id)) return prefs.getLong("wx_at", 0) + prefs.getString("wx_city", "") + "|" + day;
        if ("apps".equals(id)) return prefs.getString("blk_quick", "") + "|" + a.appsVersion();
        if (BlocksCards.isWidget(id)) return String.valueOf(prefs.getInt("wsz_" + BlocksCards.widgetId(id), 1));
        if ("poem".equals(id)) return day + "|" + prefs.getBoolean("poem_zh", false);
        if ("vocab".equals(id)) return day + "|" + Vocab.version + "|" + Vocab.dueCount(a);
        if (WeRead.CARD_ID.equals(id)) return WeRead.configured(a) + "|" + WeRead.version + "|" + day + WeRead.quoteSig(a);
        if (BatteryCard.ID.equals(id)) return "bat";   // 电量卡片自己按分钟 tick 改字（tickClock），不因电量变化整卡重搭
        return String.valueOf(day);   // 时钟（日期）、日历
    }

    /**
     * 首页的签名变了而排列没变：只重搭数据变了的卡片，换在原来的位置上（其余卡片、标题、翻页条都不动）。
     * 先把要换的都搭好再一起换，搭不出来就返回 false 让调用方整页重搭。调用方保证手指没按在屏幕上（dataChanged）。
     */
    private boolean patchHome() {
        if (homeSlots.isEmpty() || !homeLayoutSig().equals(homeLayoutSig)) return false;
        List<Slot> todo = new ArrayList<Slot>();
        List<String> newSigs = new ArrayList<String>();
        for (Slot sl : homeSlots) {
            String cs = cardSig(sl.id);
            if (cs.equals(sl.sig)) continue;
            if (sl.view == null || !(sl.view.getParent() instanceof ViewGroup)) return false;
            todo.add(sl); newSigs.add(cs);
        }
        if (todo.isEmpty()) return true;
        List<View> made = new ArrayList<View>();
        for (Slot sl : todo) {
            View c = card(sl.id);
            if (c == null) return false;
            if (c.getBackground() == null) c.setBackground(new Blocks.Veil());
            made.add(c);
        }
        for (int i = 0; i < todo.size(); i++) {
            Slot sl = todo.get(i);
            ViewGroup parent = (ViewGroup) sl.view.getParent();
            int idx = parent.indexOfChild(sl.view);
            ViewGroup.LayoutParams lp = sl.view.getLayoutParams();
            dropClocksIn(sl.view);
            parent.removeViewAt(idx);
            parent.addView(made.get(i), idx, lp);
            sl.view = made.get(i);
            sl.sig = newSigs.get(i);
        }
        return true;
    }

    /** 被换掉的卡片里的时钟不再按分钟更新。 */
    private void dropClocksIn(View old) {
        for (int i = clocks.size() - 1; i >= 0; i--) {
            View v = clocks.get(i);
            while (v != null && v != old) v = v.getParent() instanceof View ? (View) v.getParent() : null;
            if (v == old) clocks.remove(i);
        }
        for (int i = batts.size() - 1; i >= 0; i--) {
            View v = batts.get(i);
            while (v != null && v != old) v = v.getParent() instanceof View ? (View) v.getParent() : null;
            if (v == old) batts.remove(i);
        }
    }

    private View buildHome() {
        clocks.clear();
        batts.clear();
        homeSlots.clear();
        homeLayoutSig = homeLayoutSig();
        LinearLayout pg = new LinearLayout(a);
        pg.setOrientation(LinearLayout.VERTICAL);
        // #412：单手模式以前只有经典风格主页认。方块首页也一样：最上面空出 40% 放大的“下拉面板”按钮，
        // 问候语（右边的菜单按钮）和卡片挪到下半屏，卡片放不下就照旧翻页
        View oneHand = OneHand.topSpacer(a);
        if (oneHand != null) pg.addView(oneHand);
        int n = a.libOn() ? Lib.all().size() : 0;
        String customName = prefs.getString("name", "VeraDroid");
        // #361：设置里“桌面标题”留空 = 不显示问候语（对话框一直这么写，新版首页以前没照做），只留日期一行
        String headTitle = customName.trim().length() == 0 ? "" : !"VeraDroid".equals(customName) ? customName : "首页";
        boolean simple = Blocks.simpleMode(a);
        // 第九轮：首页不再写“首页”两个字——顶上是问候语（宋体）+ 日期农历，像翻开一本书的扉页
        LinearLayout head = greetHead(headTitle, simple ? null : Blocks.squareButton(a, Icons.Kind.MORE, new View.OnClickListener() {
            @Override public void onClick(View v) { a.mainMenu(); }
        }));
        head.setBackground(new Blocks.Veil());   // 有壁纸时标题行也垫一层白（按“卡片遮盖”的浓淡）
        // #792：标题留空、日期也不显示时，这一行只剩右边的菜单按钮，白占一大块；菜单里的每一项“我的”里都有，整行不要，只留一点边距
        if (headTitle.length() == 0 && !showHomeDate()) pg.addView(new View(a), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)));
        else pg.addView(head);
        pg.addView(tipBox("home_cards", "长按首页上的任意一块，可以移动或隐藏它"));
        LinearLayout cards = new LinearLayout(a);
        cards.setOrientation(LinearLayout.VERTICAL);
        cards.setPadding(dp(20), 0, dp(18), dp(4));
        // 横屏：两栏，卡片轮流放左右（每栏从上往下排）；竖屏一栏
        boolean wide = a.getResources().getDisplayMetrics().widthPixels > a.getResources().getDisplayMetrics().heightPixels;
        LinearLayout colL = cards, colR = null;
        if (wide) {
            LinearLayout two = new LinearLayout(a);
            two.setOrientation(LinearLayout.HORIZONTAL);
            colL = new LinearLayout(a); colL.setOrientation(LinearLayout.VERTICAL);
            colR = new LinearLayout(a); colR.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams lp1 = Blocks.weight(1); lp1.rightMargin = dp(8);
            LinearLayout.LayoutParams lp2 = Blocks.weight(1); lp2.leftMargin = dp(8);
            two.addView(colL, lp1); two.addView(colR, lp2);
            cards.addView(two, Blocks.match());
        }
        int n0 = 0;
        final int dens = Blocks.density(a);
        for (String id : BlocksCards.order(a)) {
            Slot sl = new Slot();
            sl.id = id;
            sl.sig = cardSig(id);
            homeSlots.add(sl);
            View c = card(id);
            sl.view = c;
            if (c == null) continue;
            if (c.getBackground() == null) c.setBackground(new Blocks.Veil());   // 没有框的卡片（最近阅读……）的字不直接压在壁纸上
            // #355 #357：有壁纸时白底只到字的边上，两头的字看着像被截掉一截——白底里左右各留一点
            if (Theme.hasWallpaper()) c.setPadding(c.getPaddingLeft() + dp(10), c.getPaddingTop(), c.getPaddingRight() + dp(10), c.getPaddingBottom());
            LinearLayout col = colR != null && (n0 % 2 == 1) ? colR : colL;
            col.addView(c, Blocks.gap(a, col.getChildCount() == 0 ? 2 : Density.gapDp(dens)));
            n0++;
            if (id.equals(flashCard) && Blocks.anim(a) > 0) flashOnce(c);
        }
        flashCard = null;
        if (n0 == 0) {
            LinearLayout e = Blocks.empty(a, Icons.Kind.WIDGET, "首页上没有卡片", "点这里挑几张：继续阅读、时钟、日历、天气……", false);
            e.setClickable(true);
            e.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { backTo = HOME; go(S_CARDS); } });
            Blocks.fast(e);
            cards.addView(e, Blocks.match());
        }
        cards.setTag(HOME_CARDS);
        pg.addView(paged(cards), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return pg;
    }

    /**
     * 第二十轮：首页尽量一屏放下，不翻页。以前“继续阅读”下面剩的地方差一点放不下“最近阅读”，整块被挤到第二页，
     * 第一页下半截空着。现在先把“最近阅读”那排封面按书的比例缩小（最多缩到一半）；缩到一半还放不下才照旧翻页。
     * 放得下以后翻页条收起、可用高度变大，封面再长回去，直到刚好填满。
     */
    private static final String HOME_CARDS = "home-cards";
    /**
     * 首页上能跟着缩的东西：row 1 =“继续阅读”的封面，row 2 =“最近阅读”那排封面，row 0 =“继续阅读”右边那一栏的最小高度
     * （跟着封面变矮，进度条还贴着封面底）。h / w 是原来的高 / 宽（w = -1：原来占满一列）。
     */
    static final class FlexCover { final int row, h, w; FlexCover(int row, int h, int w) { this.row = row; this.h = h; this.w = w; } }
    private static void findFlex(View v, List<View> out) {
        if (v.getTag() instanceof FlexCover) out.add(v);
        if (v instanceof ViewGroup) { ViewGroup g = (ViewGroup) v; for (int i = 0; i < g.getChildCount(); i++) findFlex(g.getChildAt(i), out); }
    }
    private static final float FLEX_MIN = 0.6f;
    private boolean fitHome(View content, PageScrollView sv) {
        if (content.getTag() != HOME_CARDS || sv.getHeight() <= 0) return false;
        List<View> fl = new ArrayList<View>();
        findFlex(content, fl);
        // 每一排算一次：原来多高、现在缩掉了多少
        int[] full = new int[3], now = new int[3];
        for (View v : fl) {
            FlexCover f = (FlexCover) v.getTag();
            if (f.row == 0) continue;
            full[f.row] = f.h;
            now[f.row] = v.getLayoutParams() != null ? v.getLayoutParams().height : f.h;
        }
        int rows = full[1] + full[2];
        if (rows <= 0) return false;
        int shrunk = (full[1] - now[1]) + (full[2] - now[2]);
        int over = content.getHeight() + shrunk - sv.getHeight();   // 不缩时会超出多少
        float sc = over <= 0 ? 1f : 1f - (over + dp(2)) / (float) rows;
        if (sc < FLEX_MIN) sc = 1f;   // 缩到六成也放不下：不缩，照旧翻页
        boolean changed = false;
        for (View v : fl) {
            FlexCover f = (FlexCover) v.getTag();
            int nh = Math.round(f.h * sc);
            if (f.row == 0) { if (Math.abs(v.getMinimumHeight() - nh) > 2) { v.setMinimumHeight(nh); changed = true; } continue; }
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            if (lp == null || Math.abs(lp.height - nh) <= 2) continue;
            lp.height = nh;
            lp.width = f.w < 0 ? (sc >= 1f ? ViewGroup.LayoutParams.MATCH_PARENT : nh * 2 / 3) : Math.round(f.w * sc);   // 宽跟着缩，封面不变扁
            v.setLayoutParams(lp);
            if (f.w < 0) spread(v, sc >= 1f ? -1 : nh * 2 / 3);
            changed = true;
        }
        return changed;
    }

    /**
     * “最近阅读”那排封面缩小以后：每一列只有封面那么宽，几列之间的空隙均分，最右一本和内容右边对齐
     * （不然每本都贴着自己那一列的左边，右边空出一截）。w = -1：恢复成等分的列。
     */
    private void spread(View cover, int w) {
        if (!(cover.getParent() instanceof View) || !(((View) cover.getParent()).getParent() instanceof LinearLayout)) return;
        View col = (View) cover.getParent();
        LinearLayout row = (LinearLayout) col.getParent();
        int n = row.getChildCount();
        int avail = row.getWidth() - row.getPaddingLeft() - row.getPaddingRight();
        int gap = w < 0 || n < 2 || avail <= 0 ? dp(16) : Math.max(dp(16), (avail - n * w) / (n - 1));
        for (int i = 0; i < n; i++) {
            View c = row.getChildAt(i);
            LinearLayout.LayoutParams cp = (LinearLayout.LayoutParams) c.getLayoutParams();
            if (w < 0) { cp.width = 0; cp.weight = 1; } else { cp.width = w; cp.weight = 0; }
            cp.leftMargin = i > 0 ? gap : 0;
            c.setLayoutParams(cp);
        }
    }

    /** 内容放不下一屏时一页一页翻（划动或点下面的翻页条）。放得下时翻页条不显示。 */
    /** 刚在“首页卡片”里加上的卡片：第一次出现时整块反色一下再还原（两次小块刷新），告诉你它放在了哪里。 */
    String flashCard;
    private void flashOnce(final View v) {
        Paint p = new Paint();
        p.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[] { -1, 0, 0, 0, 255, 0, -1, 0, 0, 255, 0, 0, -1, 0, 255, 0, 0, 0, 1, 0 }));
        v.setLayerType(View.LAYER_TYPE_SOFTWARE, p);
        v.postDelayed(new Runnable() { @Override public void run() { v.setLayerType(View.LAYER_TYPE_NONE, null); } }, 450);
    }

    View paged(final LinearLayout content) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        final PageScrollView sv = new PageScrollView(a);
        sv.addView(content);
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        final Blocks.Pager pager = new Blocks.Pager(a, new Blocks.Pager.Listener() {
            @Override public void onPage(int dir) { Blocks.swipe(a, dir > 0 ? Blocks.DIR_UP : Blocks.DIR_DOWN, Blocks.KIND_LIST); if (sv.page(dir)) sv.firePage(); }
        });
        Blocks.jumpOnMid(a, pager, sv);   // 点“2 / 5”直接选第几页
        LinearLayout.LayoutParams pp = Blocks.match();
        pp.leftMargin = dp(20); pp.rightMargin = dp(18); pp.bottomMargin = dp(6);
        box.addView(pager, pp);
        final int[] last = { -1, -1 };
        final int[] fits = { 0 };
        final Runnable label = new Runnable() { @Override public void run() {
            if (sv.getHeight() <= 0) return;
            // 首页：先试着把封面缩一缩放进一屏；缩了就等它重新排好版再来算页数（不在排版回调里改尺寸：那样改了也不重排）
            if (fits[0] < 4 && fitHome(content, sv)) { fits[0]++; sv.removeCallbacks(this); sv.postDelayed(this, 60); return; }
            fits[0] = 0;
            int n = sv.pages();
            // 翻页条一出来就占掉一截高度：刚好放得下的首页被它挤成两页，之后它自己又一直不收起（#262 KV：重进桌面就变两页）。
            // 去掉翻页条的高度能一屏放下就当一页，把它收起来。
            if (n > 1 && pager.getVisibility() == View.VISIBLE && sv.getScrollY() == 0) {
                ViewGroup.LayoutParams plp = pager.getLayoutParams();
                int extra = pager.getHeight() + (plp instanceof ViewGroup.MarginLayoutParams ? ((ViewGroup.MarginLayoutParams) plp).topMargin + ((ViewGroup.MarginLayoutParams) plp).bottomMargin : 0);
                if (sv.fitsWith(extra)) n = 1;
            }
            int cur = sv.currentPage();
            if (cur != last[0] || n != last[1]) {
                last[0] = cur;
                last[1] = n;
                pager.set(cur, n);
            }
            int vis = n > 1 ? View.VISIBLE : View.GONE;
            if (pager.getVisibility() != vis) pager.setVisibility(vis);
        } };
        pager.setVisibility(View.GONE);
        sv.setOnPage(new Runnable() { @Override public void run() { label.run(); a.changed(); } });
        final View.OnLayoutChangeListener lcl = new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                    sv.removeCallbacks(label);
                    sv.post(label);
                }
            }
        };
        sv.addOnLayoutChangeListener(lcl);
        content.addOnLayoutChangeListener(lcl);
        sv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { }
            @Override public void onViewDetachedFromWindow(View v) {
                sv.removeCallbacks(label);
            }
        });
        return box;
    }

    /** 长按卡片：上移 / 下移 / 移除 / 管理卡片。卡片里能点的东西也一起接上长按（不然长按会被它们吃掉）。 */
    static final String[] CARD_SIZE_L = { "小", "标准", "大", "特大" };
    private static final float[] CARD_SIZE_F = { 0.85f, 1.0f, 1.2f, 1.4f };
    private int cardSize(String id) { return Math.max(0, Math.min(CARD_SIZE_F.length - 1, Store.prefs(a, "home").getInt("cardsize_" + id, 1))); }

    private View card(final String id) {
        View v;
        Ui.cardScale = CARD_SIZE_F[cardSize(id)];
        try { v = card0(id); } finally { Ui.cardScale = 1.0f; }
        if (v != null && !BlocksCards.isWidget(id)) attachLong(v, new View.OnLongClickListener() { @Override public boolean onLongClick(View x) { cardMenu(id); return true; } });
        if (v == null) return null;
        // 长按卡片 = 上移 / 下移 / 从首页移除 / 管理（以前每张卡片上面有一条“⋯”窄带，吃掉一屏的高度，已去掉）。
        // 加回被移除的卡片：右上角“⋮”菜单里的“添加 / 管理卡片”。
        if (Density.hideCaps(Blocks.density(a))) hideCaps(v);
        return v;
    }

    /** 紧凑档：卡片里的英文小字不要（每张省一行）。 */
    private static void hideCaps(View v) {
        if (v == null) return;
        if (Blocks.CAP_TAG.equals(v.getTag())) { v.setVisibility(View.GONE); return; }
        if (v instanceof ViewGroup) { ViewGroup g = (ViewGroup) v; for (int i = 0; i < g.getChildCount(); i++) hideCaps(g.getChildAt(i)); }
    }

    /**
     * 只接到卡片本身和本来就能点的控件上。以前每个 ViewGroup 都接：setOnLongClickListener 会让它“可长按”，
     * 可长按的控件会吃掉落在它上面的整个触摸，点按就到不了外层那一行的 onClick——“继续阅读”卡片点了没反应
     * （0.95 用户诊断：封面框和右边那一栏盖满了整行，点哪里都被它们吃掉）。不能点的地方长按会冒泡到卡片本身。
     */
    private static void attachLong(View v, View.OnLongClickListener l) { attachLong(v, l, true); }
    private static void attachLong(View v, View.OnLongClickListener l, boolean top) {
        if (top || v.isClickable()) v.setOnLongClickListener(l);
        if (v instanceof ViewGroup) { ViewGroup g = (ViewGroup) v; for (int i = 0; i < g.getChildCount(); i++) attachLong(g.getChildAt(i), l, false); }
    }

    private void cardMenu(final String id) {
        // 只列现在做得到的动作：已经在最上面就没有“上移 / 移到最上”，在最下面就没有“下移 / 移到最下”（以前点了没反应）。
        // 挪完以后这张卡片闪一下（“动画”不是关时），一眼看到它去了哪里。
        final List<String> l0 = BlocksCards.order(a);
        final int i0 = l0.indexOf(id);
        final List<String> labels = new ArrayList<String>();
        final List<Integer> acts = new ArrayList<Integer>();   // 0 移到最上 1 上移 2 下移 3 移到最下 4 移除 5 管理 6 大小 7 微信读书卡片的那句话
        if (i0 > 0) { if (i0 > 1) { labels.add("移到最上"); acts.add(0); } labels.add("上移一格"); acts.add(1); }
        if (i0 >= 0 && i0 < l0.size() - 1) { labels.add("下移一格"); acts.add(2); if (i0 < l0.size() - 2) { labels.add("移到最下"); acts.add(3); } }
        // 微信读书卡片：那句话显示什么（#671）。卡片上的长按都归这个菜单（attachLong 会盖掉卡片自己接的长按），所以入口放在这里
        if (WeRead.CARD_ID.equals(id) && WeRead.configured(a)) { labels.add(0, "卡片上的那句话…"); acts.add(0, 7); }
        if (WeRead.CARD_ID.equals(id) && WeRead.ticket(a) != null) { labels.add(1, "在读这本的阅读小票"); acts.add(1, 8); }
        if (!BlocksCards.isWidget(id)) { labels.add("卡片和文字大小：" + CARD_SIZE_L[cardSize(id)] + "…"); acts.add(6); }
        labels.add("从首页移除"); acts.add(4);
        labels.add("管理首页卡片…"); acts.add(5);
        new VeraDialog.Builder(a).title(BlocksCards.name(a, id)).items(labels.toArray(new String[0]), new VeraDialog.OnPick() {
            @Override public void onPick(int w) {
                int act = acts.get(w);
                List<String> l = BlocksCards.order(a);
                int i = l.indexOf(id);
                if (act == 5) { backTo = HOME; go(S_CARDS); return; }
                if (act == 8) { JournalActivity.openWeRead(a); return; }
                if (act == 7) { WeReadViews.quoteDialog(a); return; }
                if (act == 6) {
                    new VeraDialog.Builder(a).title("「" + BlocksCards.name(a, id) + "」的大小").items(CARD_SIZE_L, new VeraDialog.OnPick() {
                        @Override public void onPick(int k) {
                            Store.prefs(a, "home").edit().putInt("cardsize_" + id, k).commit();
                            flashCard = id;
                            // 卡片大小不在首页签名里：不作废的话 show(HOME) 认为没变，要等下次重搭才变大小（#431 模拟器上发现）
                            invalidate(HOME);
                            show(HOME); a.changed();
                        }
                    }).negative("取消", null).show();
                    return;
                }
                if (i < 0) return;
                if (act == 4) {
                    if (BlocksCards.isWidget(id)) BlocksCards.removeWidget(a, BlocksCards.widgetId(id)); else { l.remove(i); BlocksCards.save(a, l); }
                    UiMode.guide(a, "已从首页移除「" + BlocksCards.name(a, id) + "」。要找回：我的 › 首页卡片与外观");
                } else {
                    l.remove(i);
                    int j = act == 0 ? 0 : act == 1 ? i - 1 : act == 2 ? i + 1 : l.size();
                    l.add(Math.max(0, Math.min(l.size(), j)), id);
                    BlocksCards.save(a, l);
                    flashCard = id;
                }
                show(HOME); a.changed();
            }
        }).negative("取消", null).show();
    }

    private View card0(String id) {
        try {
            if (("masthead".equals(id) || "today".equals(id)) && LaunchGuard.safe) return null;   // 安全模式：不画刊头和小票
            if ("masthead".equals(id)) return new Deco.MastheadView(a);
            if ("today".equals(id)) return new Deco.TodayStub(a);
            if ("continue".equals(id)) return continueCard();
            if ("stats".equals(id)) return statsCard();
            if ("recent".equals(id)) return recentCard();
            if ("clock".equals(id)) return clockCard();
            if ("calendar".equals(id)) return calendarCard();
            if ("weather".equals(id)) return weatherCard();
            if ("poem".equals(id)) return poemCard();
            if ("apps".equals(id)) return quickAppsCard();
            if ("vocab".equals(id)) return vocabCard();
            if (WeRead.CARD_ID.equals(id)) return wereadCard();
            if (BatteryCard.ID.equals(id)) return batteryCard();
            if (BlocksCards.isWidget(id)) return widgetCard(BlocksCards.widgetId(id));
        } catch (Throwable t) { android.util.Log.w("VeraHome", "card " + id + ": " + t); }
        return null;
    }

    /**
     * 屏保“今日卡片”（屏保页选“今日卡片”，宿主 host/&#42;/boot/lib/saver.sh saver_today_draw）：把刊头（日期、农历、诗句、连续阅读）、
     * 天气（设了城市才有）、阅读统计、继续阅读几张卡片画成一张整屏的图，存到 /sdcard/Screensaver/.vd-today.png。
     * 进屏保时 Android 马上要被冻住，来不及现画：桌面每次回到前台 / 离开时先画好，宿主只认当天画的这张，不是当天的就按老做法。
     * 只在竖屏、选了这个模式时画；在主线程上画，所以只在回到桌面停稳 3 秒后、上一张超过 15 分钟或不是今天的才画。
     */
    void renderToday() {
        try {
            if (!"today".equals(HostLink.kv(ScreensaverActivity.SEL).get("mode"))) return;
            java.io.File old = new java.io.File(ScreensaverActivity.SD_DIR, ".vd-today.png");
            long age = System.currentTimeMillis() - old.lastModified();
            if (old.isFile() && age >= 0 && age < 15 * 60 * 1000L && android.text.format.DateUtils.isToday(old.lastModified())) return;   // 刚画过：不重画（主线程上要一两百毫秒）
            android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
            int w = dm.widthPixels, h = dm.heightPixels;
            if (w <= 0 || h <= 0 || w > h) { android.util.Log.i("VeraHome", "today card: skipped (landscape " + w + "x" + h + ")"); return; }
            long t0 = android.os.SystemClock.uptimeMillis();
            // 卡片按首页的样子量高度（不限高：限成整屏时“继续阅读”里撑底的空白会把卡片拉满一屏），从上往下排；
            // 底部单独画一行“已休眠”
            LinearLayout root = new LinearLayout(a);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(dp(20), dp(24), dp(20), 0);
            boolean wx = prefs.getString("wx_city", "").length() > 0;
            boolean reading = lastBook() != null || prefs.getString("la_pkg", null) != null;
            for (String id : new String[] { "masthead", "weather", "stats", "continue", "calendar" }) {
                if ("weather".equals(id) && !wx) continue;
                if ("continue".equals(id) && !reading) continue;   // 没有在读的：不画一张空的“还没有在读的书”
                View c = card0(id);
                if (c == null) continue;
                root.addView(c, Blocks.gap(a, root.getChildCount() == 0 ? 0 : 14));
            }
            root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            root.layout(0, 0, w, root.getMeasuredHeight());
            TextView foot = Ui.text(a, "已休眠 · 按电源键唤醒", 15, false);
            foot.setGravity(Gravity.CENTER);
            foot.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            foot.layout(0, 0, w, foot.getMeasuredHeight());
            Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(bm);
            cv.drawColor(Color.WHITE);
            int avail = h - foot.getMeasuredHeight() - dp(24), mh = root.getMeasuredHeight();
            cv.save();
            cv.clipRect(0, 0, w, avail);
            if (mh < avail) cv.translate(0, (avail - mh) * 2 / 5);   // 内容不满一屏：放在稍高于正中的地方，不全挤在顶上
            root.draw(cv);
            cv.restore();
            cv.save();
            cv.translate(0, h - foot.getMeasuredHeight() - dp(16));
            foot.draw(cv);
            cv.restore();
            java.io.File dir = new java.io.File(ScreensaverActivity.SD_DIR);
            dir.mkdirs();
            java.io.File tmp = new java.io.File(dir, ".vd-today.png.tmp"), out = new java.io.File(dir, ".vd-today.png");
            java.io.FileOutputStream o = new java.io.FileOutputStream(tmp);
            boolean ok;
            try { ok = bm.compress(Bitmap.CompressFormat.PNG, 100, o); } finally { o.close(); }
            bm.recycle();
            if (ok && tmp.renameTo(out)) { out.setReadable(true, false); android.util.Log.i("VeraHome", "today card: " + w + "x" + h + " in " + (android.os.SystemClock.uptimeMillis() - t0) + " ms"); }
            else { tmp.delete(); android.util.Log.w("VeraHome", "today card: could not save"); }
        } catch (Throwable t) { android.util.Log.w("VeraHome", "today card: " + t); }
    }

    private Lib.Book lastBook() {
        if (!a.libOn()) return null;
        Lib.Book best = null;
        for (Lib.Book b : Lib.all()) if (b.lastRead > 1 && b.percent < 100 && !Lib.hiddenKfx(b) && (best == null || b.lastRead > best.lastRead)) best = b;
        return best;
    }

    private View continueCard() {
        final Lib.Book book = lastBook();
        final String laPkg = prefs.getString("la_pkg", null);
        final long laTime = prefs.getLong("la_time", 0);
        final ResolveInfo app = laPkg == null || !BlocksCards.readers(a).contains(laPkg) ? null : a.findApp(laPkg);
        boolean appFirst = app != null && (book == null || laTime > book.lastRead);
        // 新版：书库里有书、只是还没读过——下面“最近阅读”的封面就是下一步，这块不再重复说“挑一本书”
        Lib.Book next = null;
        // （试过拿最近加进来的一本做“下一本”大卡：会把下面带封面的“最近阅读”挤到第二页，第一页反而空一大块，所以还是不显示）
        if (book == null && app == null && a.libOn() && !Lib.all().isEmpty() && !Lib.recentlyRead(1).isEmpty()) return null;
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        // 2026-12 重建：不再是双线框里的一行。栏目头“继续阅读”（右边写多久以前）+ 大封面和大书名，像书店首页的主推位
        card.setBackground(new Blocks.Open(0, 0));
        card.setPadding(0, 0, 0, dp(Math.max(2, Density.continuePadDp(Blocks.density(a)) - 6)));   // 标准档 4，跟着桌面密度
        card.addView(homeHead(next != null ? "下一本" : book == null && app == null ? "开始阅读" : "继续阅读", null, null));
        if (next != null) card.addView(bookRow(next));
        else if (book == null && app == null) card.addView(emptyRow());
        else card.addView(appFirst ? appRow(app, laPkg, laTime) : bookRow(book));
        // 另一个来源也有：下面一行小字，点了直接去
        if (appFirst && book != null) card.addView(alsoRow("也在读：《" + book.title + "》 · " + BlocksCards.ago(book.lastRead), new View.OnClickListener() {
            @Override public void onClick(View v) { openBook(book); } }));
        else if (!appFirst && app != null) card.addView(alsoRow("最近用过：" + a.labelFor(app) + " · " + BlocksCards.ago(laTime), new View.OnClickListener() {
            @Override public void onClick(View v) { openApp(app); } }));
        return card;
    }

    /**
     * 首页栏目头：小号粗体标题（字距略开）+ 下面一道 2 像素粗线；右边可以有一行小字或一个“全部 ›”链接（more 不为 null 时可点）。
     * 首页每一块（继续阅读、最近阅读……）都用它开头，整页一个节奏。
     */
    /** 页头要不要写日期。经典刊头（#760）自己有大号日期和农历：首页放着它时上面不再写一遍 */
    private boolean showHomeDate() {
        return prefs.getBoolean("home_show_date", true)
            && !(Deco.MastheadView.classic(a) && !LaunchGuard.safe && BlocksCards.order(a).contains("masthead"));
    }

    /** 首页页头：大号问候语（自定义了名字就是“下午好，名字”），下面一行日期 · 星期 · 农历。 */
    private LinearLayout greetHead(String custom, View right) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        int hr = cal.get(java.util.Calendar.HOUR_OF_DAY);
        String hi = hr < 5 ? "夜深了" : hr < 11 ? "早上好" : hr < 13 ? "中午好" : hr < 18 ? "下午好" : "晚上好";
        // 自己设的是一句话（长于 6 个字或带标点）就原样显示，不再在前面加“夜深了，”；只有短名字才拼成“下午好，名字”
        boolean noGreet = custom.length() == 0;
        if (!noGreet && !"首页".equals(custom)) hi = custom.length() <= 6 && !custom.matches(".*[\\p{P}\\s].*") ? hi + "，" + custom : custom;
        LinearLayout h = new LinearLayout(a);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.TOP);
        h.setPadding(dp(20), dp(18), dp(16), dp(6));
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(a, hi, 34, false);
        Fonts.title(t);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setTag(Blocks.TITLE_TAG);
        if (!noGreet) l.addView(t);
        boolean showDate = showHomeDate();
        if (showDate) {
            String date = "zh".equals(L.lang()) ? (cal.get(java.util.Calendar.MONTH) + 1) + "月" + cal.get(java.util.Calendar.DAY_OF_MONTH) + "日  星期" + BlocksCards.weekday(cal)
                : L.dateFormat("M月d日 EEE").format(cal.getTime());
            try {
                String[] lu = Lunar.lunar(cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH));
                if (lu != null) date += "  ·  " + Lunar.label(lu);
            } catch (Throwable ignored) { }
            TextView dt = Ui.text(a, date, 15, false);
            dt.setPadding(0, noGreet ? dp(4) : dp(6), 0, 0);
            l.addView(dt);
        }
        if (noGreet && !showDate && right == null) h.setPadding(dp(20), dp(4), dp(16), 0);
        h.addView(l, Blocks.weight(1));
        if (right != null) h.addView(right);
        greetDay = cal.get(java.util.Calendar.DAY_OF_YEAR) * 100 + (hr < 5 ? 0 : hr < 11 ? 1 : hr < 13 ? 2 : hr < 18 ? 3 : 4);
        return h;
    }
    int greetDay;

    /** 一次性提示，放在页头下面，左右和内容对齐。 */
    private View tipBox(String key, String text) {
        View t = Blocks.tip(a, key, text);
        LinearLayout.LayoutParams lp = Blocks.match();
        lp.leftMargin = dp(20); lp.rightMargin = dp(18); lp.topMargin = dp(4); lp.bottomMargin = dp(8);
        t.setLayoutParams(lp);
        UiMode.showAfterOobe(a, t);
        return t;
    }

    private LinearLayout homeHead(String title, String right, View.OnClickListener more) {
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.BOTTOM);
        head.setBackground(new Blocks.BottomRule(Blocks.hairline(a)));
        head.setPadding(0, dp(24), 0, dp(8));
        head.setTag("grouphead");   // 单独放在页面里时（“我的”的“阅读”）：翻页时跟着下面的内容走，不留在页底
        TextView t = Ui.text(a, title, 14, false);
        Blocks.label(t);
        t.setIncludeFontPadding(false);
        head.addView(t, Blocks.weight(1));
        if (right != null || more != null) {
            LinearLayout r = new LinearLayout(a);
            r.setGravity(Gravity.CENTER_VERTICAL);
            TextView rt = Ui.text(a, right == null ? "全部" : right, 14, false);
            rt.setIncludeFontPadding(false);
            r.addView(rt);
            if (more != null) {
                r.addView(new Icons.IconView(a, Icons.Kind.CHEV_R), Blocks.lp(dp(14), dp(14)));
                r.setPadding(dp(16), dp(10), 0, 0);   // 点按区往上、往左放大（字本身很小）
                r.setClickable(true);
                r.setOnClickListener(more);
                Blocks.fast(r);
            }
            head.addView(r);
        }
        return head;
    }

    /**
     * 继续阅读卡片的一行：左边一个带框的封面（或应用离开时的画面），右边顶上一条黑底白字的“继续阅读”，
     * 下面书名、读到哪、章名、格式·大小·时间，最底下“百分比 … 今天”和一条带框的进度条。
     * 这一行的高度固定成封面的高度（右边的内容在这个高度里排：上面靠上，进度条贴底）。
     */
    private LinearLayout continueRow(View coverOrThumb, String title, String l1, String l2, String l3, int pct, String when) {
        return continueRow(coverOrThumb, title, l1, l2, l3, pct, when, "开始读");
    }

    private LinearLayout continueRow(View coverOrThumb, String title, String l1, String l2, String l3, int pct, String when, String goLabel) {
        int cw = coverW(), ch = cw * 4 / 3;
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, 0);   // 封面 / 截图框和上面“继续阅读”的分割线之间留一点空（以前贴在线上，反馈 #329）
        FrameLayout cf = new Blocks.RoundBox(a);
        cf.addView(coverOrThumb, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        row.addView(cf, new LinearLayout.LayoutParams(cw + Blocks.shade(a), ch + Blocks.shade(a)));
        cf.setTag(new FlexCover(1, ch + Blocks.shade(a), cw + Blocks.shade(a)));   // 第二十轮：首页放不下时跟着缩（见 fitHome）
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(2), 0, 0);
        // 书名是这一块的主角：22 号粗体，最多三行（以前 19 号，上面还压着一个“继续阅读”标签）
        TextView t = Ui.text(a, title, 24, false);
        Fonts.title(t);   // 第八轮：书名用宋体 / Bookerly
        t.setMaxLines(3);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        t.setLineSpacing(0, 1.1f);
        col.addView(t);
        View gap = new View(a);
        col.addView(gap, Blocks.lp(1, dp(6)));
        if (l1 != null) { TextView c1 = BlocksCards.line(a, l1, 15, false); c1.setIncludeFontPadding(false); col.addView(c1); }
        if (l2 != null) { TextView c2 = BlocksCards.line(a, l2, 14, false); c2.setIncludeFontPadding(false); c2.setPadding(0, dp(3), 0, 0); col.addView(c2); }
        if (l3 != null) { TextView c3 = BlocksCards.line(a, l3, 12, false); c3.setIncludeFontPadding(false); col.addView(c3); }
        col.addView(new View(a), new LinearLayout.LayoutParams(1, 0, 1));
        if (pct < 0) {   // 没读过的书 / 应用：底下一行“开始读 ›”（整行本来就能点，这是给眼睛的落点）
            // 第二十轮：不再是黑底大胶囊——首页上最黑的一块不该是按钮，而是封面和书名
            LinearLayout go = new LinearLayout(a);
            go.setGravity(Gravity.CENTER_VERTICAL);
            go.setPadding(0, 0, 0, dp(8));
            TextView gt = Ui.text(a, goLabel, 18, false);
            gt.setIncludeFontPadding(false);
            go.addView(gt);
            go.addView(new Icons.IconView(a, Icons.Kind.CHEV_R), Blocks.lp(dp(18), dp(18)));
            col.addView(go);
            col.setMinimumHeight(ch + Blocks.shade(a)); col.setTag(new FlexCover(0, ch + Blocks.shade(a), 0));
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            return row;
        }
        LinearLayout foot = new LinearLayout(a);
        foot.setPadding(0, 0, 0, dp(6));
        TextView fpct = Ui.text(a, pct + "%", 15, true);
        fpct.setSingleLine(true);
        fpct.setEllipsize(TextUtils.TruncateAt.END);
        fpct.setIncludeFontPadding(false);
        TextView fwhen = Ui.text(a, when, 13, false);
        fwhen.setSingleLine(true);
        fwhen.setEllipsize(TextUtils.TruncateAt.END);
        fwhen.setIncludeFontPadding(false);
        foot.addView(fpct, Blocks.weight(1));
        foot.addView(fwhen);
        col.addView(foot);
        col.addView(new Blocks.Progress(a, pct), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)));   // 细轨道 + 黑条（以前一条带框的粗进度条）
        col.setMinimumHeight(ch + Blocks.shade(a)); col.setTag(new FlexCover(0, ch + Blocks.shade(a), 0));
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    /**
     * 还没有在读的书：不再画一个空封面框加一句“去文件里挑一本”（点哪里都行、但看不出能点）。
     * 直接说现在是什么情况，下面两个按钮就是下一步：书库是空的 → 传书 / 打开文件；有书没读过 → 全部书 / 打开文件。
     */
    private View emptyRow() {
        final boolean noBooks = !a.libOn() || Lib.all().isEmpty();
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(16), 0, dp(8));
        // 新版：一句标题 + 两个按钮，不再解释（按钮本身就是下一步）
        TextView t = Ui.text(a, noBooks ? "放一本书进来" : "挑一本书开始读", 24, false);
        t.setPadding(0, 0, 0, dp(16));
        box.addView(t);
        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        TextView primary = Blocks.button(a, noBooks ? "传书到这台设备" : "全部书", true, new View.OnClickListener() { @Override public void onClick(View v) {
            if (noBooks) openCat(HomeActivity.CAT_XFER_); else { backTo = HOME; go(S_LIBRARY); }
        } });
        TextView second = Blocks.button(a, "打开文件", false, new View.OnClickListener() { @Override public void onClick(View v) { files.showSeg(0); show(FILES); a.changed(); } });
        btns.addView(primary, Blocks.weight(1));
        LinearLayout.LayoutParams sp = Blocks.weight(1);
        sp.leftMargin = dp(12);
        btns.addView(second, sp);
        box.addView(btns, Blocks.match());
        return box;
    }

    private View alsoRow(String s, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, dp(5), 0, 0);
        r.addView(Blocks.hair(a));
        LinearLayout line = new LinearLayout(a);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(5), 0, 0);
        TextView lt = BlocksCards.line(a, s, 14, false);
        lt.setIncludeFontPadding(false);
        line.addView(lt, Blocks.weight(1));
        line.addView(new Icons.IconView(a, Icons.Kind.CHEV_R), Blocks.lp(dp(16), dp(16)));
        r.addView(line);
        r.setClickable(true);
        r.setOnClickListener(l);
        Blocks.fast(r);
        return r;
    }

    private int coverW() { return Math.min(dp(Density.coverMaxDp(Blocks.density(a))), a.getResources().getDisplayMetrics().widthPixels / 4); }

    private View bookRow(final Lib.Book b) {
        Bitmap bm = Lib.cover(a, b);
        if (bm == null && Lib.coverMissing(a, b)) { List<Lib.Book> one = new ArrayList<Lib.Book>(); one.add(b); Lib.generate(a, one); }
        String ch = Store.prefs(a, "reader").getString("ch:" + b.path, "");
        // 书名下面：章名（有的话）、格式和大小；百分比和时间只在最底下进度条上方写一次（以前“读到 37%”和底下的“37%”重复）
        boolean fresh = b.lastRead <= 1 && b.percent <= 0;   // 还没读过：底下不画 0% 进度条，换成“开始读”按钮
        String au = b.author != null && b.author.length() > 0 ? b.author : null;
        LinearLayout row = continueRow(new CoverView(a, b, bm, false), b.title, ch.length() > 0 ? ch : au,
            b.ext() + " · " + BlocksCards.size(b.size), null, fresh ? -1 : b.percent, fresh ? "" : BlocksCards.ago(b.lastRead) + "读过");   // 第二十七轮：“上次 今天”读着别扭，改成“今天读过 / 3 分钟前读过”
        row.setClickable(true);
        row.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { openBook(b); } });
        row.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { a.bookMenu(b); return true; } });
        Blocks.fast(row);
        row.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { a.bookMenu(b); return true; } });
        return row;
    }

    private View appRow(final ResolveInfo app, String pkg, long when) {
        Bitmap th = BlocksCards.lastAppThumb(a, pkg);
        View left;
        if (th != null) {
            ImageView iv = new ImageView(a);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(th);
            left = iv;
        } else {
            ImageView iv = new ImageView(a);
            iv.setImageDrawable(a.iconFor(app));
            iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            iv.setBackgroundColor(Color.WHITE);
            left = iv;
        }
        // 第十三轮：不再写“左边是离开时的画面 / 点一下回到这个应用”两行说明，底下一个实心“回到应用”就是下一步（第三方应用不知道读到哪，没有进度条）
        LinearLayout row = continueRow(left, a.labelFor(app), "上次使用 " + BlocksCards.ago(when), null, null, -1, "", "回到应用");
        row.setClickable(true);
        row.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { openApp(app); } });
        Blocks.fast(row);
        return row;
    }

    /** 继续阅读：书的文件不在了（删了 / 挪了 / 存储没挂上）就说一声并重新扫书库，不再什么都不做。 */
    private void openBook(Lib.Book b) {
        if (b.path == null || !new java.io.File(b.path).isFile()) {
            VeraToast.show(a, "找不到《" + b.title + "》的文件了，可能已被删除或移动。正在重新整理书库。");
            Lib.scan(a, 0);
            return;
        }
        try { Lib.open(a, b); } catch (Throwable t) { VeraToast.show(a, "打不开这本书：" + t.getMessage()); }
    }

    /** 继续阅读：应用被卸载 / 停用了就提示，不再静默失败。 */
    private void openApp(ResolveInfo app) {
        String pkg = app.activityInfo.packageName;
        try {
            android.content.pm.ApplicationInfo ai = a.getPackageManager().getApplicationInfo(pkg, 0);
            if (!ai.enabled) { VeraToast.show(a, a.labelFor(app) + " 已被停用，请到“应用”里启用后再打开。"); return; }
        } catch (Throwable t) { VeraToast.show(a, "这个应用已经卸载了。"); prefs.edit().remove("la_pkg").apply(); show(HOME); a.changed(); return; }
        a.launch(app);
    }

    private View statsCard() {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        View.OnClickListener open = new View.OnClickListener() { @Override public void onClick(View v) {
            a.startActivity(new Intent(a, StatsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)); a.overridePendingTransition(0, 0); } };
        LinearLayout t1 = Blocks.tile(a, "This week", "本周阅读时长", Stats.shortDuration(Stats.weekMs(a)));
        LinearLayout t2 = Blocks.tile(a, "Bookmarks", "书签与摘录", String.valueOf(Stats.bookmarkCount(a)));
        for (LinearLayout t : new LinearLayout[] { t1, t2 }) { t.setClickable(true); t.setOnClickListener(open); Blocks.fast(t); }
        r.setBackground(new Blocks.Open(Blocks.hairline(a), Blocks.hairline(a)));   // 上下两道细线，中间一道细竖线：不再是两个框
        r.addView(t1, Blocks.weight(1));
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(Blocks.hairline(a), ViewGroup.LayoutParams.MATCH_PARENT);
        vp.topMargin = dp(10); vp.bottomMargin = dp(10); vp.rightMargin = dp(16);
        r.addView(Blocks.vrule(a), vp);
        r.addView(t2, Blocks.weight(1));
        return r;
    }

    /** 微信读书卡片的数据在后台取到 / 管理网页里连上或断开了：在首页就只重搭这一张（patchHome），不在首页等回来再说。 */
    private void wereadWatch() {
        WeRead.setListener(new Runnable() { @Override public void run() {
            if (!a.isFinishing() && !a.isDestroyed() && cur == HOME) { dataChanged(); a.changed(); }
        } });
    }

    /**
     * 微信读书（R28，官方开放接口，见 WeReadApi）。R58（#457）照用户的 iOS 小组件重画：
     *   上面左边今日阅读大字（数字大、单位小），右边本周 7 根柱子（今天实心黑、标签加粗）；
     *   中间在读的书：封面缩略图 + 书名 + 作者 · 已读 N% + 进度条；
     *   再下面最新一条划线（只在本机显示，最多两行）；
     *   底部一行“本月 X 小时 · 本周 Y 小时 · 比上周日均 +4%”，按实际宽度挑放得下的写法（FitText），不截断。
     * 缺数据的块整块不画（WeReadApi.view：没有按天的数据就没有柱子，大字改成本周总时长；缓存是上一周的就标“上次取到的一周”）。
     * 没在管理网页连接（没有 Key）时不显示。点一下打开微信读书 App（装了的话）。没有动画，数据变了只重搭这一张（刷新频率不变：最多 6 小时一次）。
     */
    private View wereadCard() {
        if (!WeRead.configured(a)) return null;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        ResolveInfo app = null;
        for (String p : WeRead.APP_PKGS) if ((app = a.findApp(p)) != null) break;
        final ResolveInfo wr = app;
        View.OnClickListener open = wr == null ? null : new View.OnClickListener() { @Override public void onClick(View v) { openApp(wr); } };
        LinearLayout head = homeHead("微信读书", wr == null ? "来自微信读书" : "打开 ›", open);
        FrameLayout refBtn = new FrameLayout(a);
        refBtn.setPadding(dp(12), dp(8), dp(6), dp(2));
        refBtn.setContentDescription(L.t("刷新微信读书"));
        refBtn.addView(new Icons.IconView(a, Icons.Kind.REFRESH), new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        refBtn.setClickable(true);
        refBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { WeRead.manualRefresh(a); } });
        Blocks.fast(refBtn, true);
        head.addView(refBtn, Math.max(1, head.getChildCount() - 1));
        // 统计（#717）：近 12 个月的时长、热力格、今年读得最久的书；点卡片上面的时长也进去
        final View.OnClickListener stats0 = new View.OnClickListener() { @Override public void onClick(View v) {
            a.startActivity(new Intent(a, ReadStatsActivity.class).putExtra("tab", ReadStatsActivity.T_WEREAD));
        } };
        TextView stBtn = Ui.text(a, "统计 ›", 13, false);
        stBtn.setPadding(dp(12), dp(8), dp(6), dp(2));
        stBtn.setClickable(true);
        stBtn.setOnClickListener(stats0);
        Blocks.fast(stBtn, true);
        head.addView(stBtn, Math.max(1, head.getChildCount() - 2));
        box.addView(head);
        org.json.JSONObject d = WeRead.card(a);
        if (d == null || !d.has("at")) {
            String why = d != null && d.has("err") ? d.optString("err") : "Wi-Fi 开着、回到首页时去取";
            box.addView(Blocks.empty(a, Icons.Kind.BOOK, d != null && d.has("err") ? "还没取到微信读书的数据" : "正在从微信读书取数据", why, d == null || !d.has("err")), Blocks.match());
            return box;
        }
        WeReadApi.Card v = WeRead.cardView(a, d);
        // ---- 上：今日大字 + 一周柱子
        long bigSec; String bigLabel, bigCap;
        if (v.todaySec >= 0) { bigSec = v.todaySec; bigLabel = "今日阅读"; bigCap = "Today"; }
        else if (v.weekSec >= 0) { bigSec = v.weekSec; bigLabel = "本周阅读"; bigCap = "This week"; }
        else if (v.staleWeekSec >= 0) { bigSec = v.staleWeekSec; bigLabel = "上次取到的一周"; bigCap = "Last fetched week"; }
        else { bigSec = -1; bigLabel = null; bigCap = null; }
        if (bigSec >= 0 || v.hasBars()) {
            LinearLayout top = new LinearLayout(a);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.BOTTOM);
            top.setPadding(0, dp(12), 0, dp(12));
            if (bigSec >= 0) {
                LinearLayout l = new LinearLayout(a);
                l.setOrientation(LinearLayout.VERTICAL);
                TextView big = new TextView(a);
                big.setTextColor(Color.BLACK);
                Fonts.title(big);
                big.setText(bigDuration(bigSec));   // 不设单行：极窄时“1 小时 / 23 分钟”换行，也不截断
                big.setIncludeFontPadding(false);
                l.addView(big);
                LinearLayout cl = new LinearLayout(a);
                cl.setOrientation(LinearLayout.HORIZONTAL);
                cl.setGravity(Gravity.CENTER_VERTICAL);
                cl.setPadding(0, dp(6), 0, 0);
                TextView cap = Blocks.cap(a, bigCap);
                cap.setPadding(0, 0, dp(8), 0);
                cl.addView(cap);
                TextView lb = Ui.text(a, bigLabel, 13, false);
                lb.setMaxLines(2);
                cl.addView(lb);
                l.addView(cl);
                top.addView(l, Blocks.weight(1));
            }
            if (v.hasBars()) {
                WeReadViews.WeekBars bars = new WeReadViews.WeekBars(a);
                bars.setData(v.daily, v.today, WeReadApi.weekdayLabels(L.lang()));
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(76), 1);
                bp.leftMargin = dp(12);
                top.addView(bars, bp);
            }
            top.setBackground(new Blocks.Open(0, Blocks.hairline(a)));
            top.setClickable(true);
            top.setOnClickListener(stats0);
            Blocks.fast(top);
            box.addView(top, Blocks.match());
        }
        // ---- 中：在读的书
        if (v.hasBook()) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(12), 0, dp(4));
            Bitmap cv = WeRead.cover(a);
            if (cv != null) {
                FrameLayout cf = new Blocks.RoundBox(a);
                ImageView iv = new ImageView(a);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setImageBitmap(cv);
                cf.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(44), dp(62));
                cp.rightMargin = dp(14);
                cf.setClickable(true);   // 点封面 = 这本书的阅读小票（#717）
                cf.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { JournalActivity.openWeRead(a); } });
                Blocks.fast(cf, true);
                row.addView(cf, cp);
            }
            LinearLayout col = new LinearLayout(a);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView now = Ui.text(a, "现在在读", 12, false);
            col.addView(now);
            TextView tt = Ui.text(a, v.title, 17, true);
            tt.setSingleLine(true);
            tt.setEllipsize(TextUtils.TruncateAt.END);   // 书名太长在词尾省略（不影响数字）
            col.addView(tt);
            String sub = v.author == null ? "" : v.author;
            if (v.progress >= 0) sub = (sub.length() > 0 ? sub + " · " : "") + L.f("已读 {0}%", v.progress);
            if (sub.length() > 0) {
                TextView st = new TextView(a);
                st.setTextSize(Ui.textSp(13) * Ui.uiScale(a));
                st.setTextColor(Color.BLACK);
                Fonts.apply(st, false);
                st.setText(sub);   // 已经翻译过（作者名不查表）
                st.setSingleLine(true);
                st.setEllipsize(TextUtils.TruncateAt.START);   // 放不下先省掉作者名前面，“已读 N%”总在
                col.addView(st);
            }
            if (v.progress >= 0) {
                LevelBar pb = new LevelBar(a);
                pb.setMax(100);
                pb.setValue(v.progress);
                pb.setEnabled(false);
                pb.setClickable(false);
                LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
                pp.topMargin = dp(6);
                col.addView(pb, pp);
            }
            row.addView(col, Blocks.weight(1));
            box.addView(row, Blocks.match());
        }
        // ---- 最新一条划线
        if (v.markText != null) {
            TextView q = Ui.text(a, "“" + v.markText + "”", 15, false);
            q.setMaxLines(2);
            q.setEllipsize(TextUtils.TruncateAt.END);
            q.setLineSpacing(0, 1.15f);
            q.setPadding(0, dp(10), 0, 0);
            box.addView(q, Blocks.match());
            if (v.markTitle != null && v.markTitle.length() > 0) {
                TextView src = Ui.text(a, v.quoteMode == WeReadApi.Q_RANDOM ? L.f("—— 划线 ·《{0}》", v.markTitle) : "—— 最新划线 ·《" + v.markTitle + "》", 12, false);
                src.setGravity(Gravity.RIGHT);
                src.setSingleLine(true);
                src.setEllipsize(TextUtils.TruncateAt.END);
                box.addView(src, Blocks.match());
            }
        }
        // ---- 底部：本月 · 本周 · 对比（按宽度挑写法，不截断）
        List<String> stats = WeReadApi.statsVariants(v, new WeReadApi.Tr() {
            @Override public String f(String zh, Object... args) { return L.f(zh, args); }
        });
        if (!stats.isEmpty()) {
            WeReadViews.FitText ft = new WeReadViews.FitText(a, 13);
            ft.setVariants(stats);
            ft.setPadding(0, dp(10), 0, 0);
            box.addView(ft, Blocks.match());
        }
        String when = L.dateFormat("M月d日 HH:mm").format(new java.util.Date(d.optLong("at", 0)));
        String foot;
        if (d.optInt("errKind", 0) == WeReadApi.E_AUTH) foot = WeReadApi.MSG_INVALID + "（在管理网页的“微信读书”里粘贴新的 Key）";
        else if (d.has("err") && d.optLong("tryAt", 0) > d.optLong("at", 0)) foot = "离线 · 上次更新 " + when;
        else foot = "更新于 " + when + " · 数据来自微信读书";
        TextView ft = Ui.text(a, foot, 12, false);   // 美术走查：卡片最小字号统一 12（原 11）
        ft.setPadding(0, dp(4), 0, 0);
        ft.setMaxLines(2);
        box.addView(ft);
        if (open != null) { box.setClickable(true); box.setOnClickListener(open); Blocks.fast(box); }
        // 长按卡片出来的是首页卡片的通用菜单（cardMenu），“卡片上的那句话…”在那个菜单的第一项（#671）
        return box;
    }

    /** 大字时长：数字大（40sp，书页数字的字体）、单位小（16sp）：“1 小时 23 分钟”“42 分钟”。单位按界面语言。 */
    private CharSequence bigDuration(long sec) {
        long[] hm = WeReadApi.hm(sec);
        float sc = Ui.uiScale(a);
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
        String[] u = WeReadApi.units(L.lang());
        if (hm[0] > 0) { bigPart(b, String.valueOf(hm[0]), 40 * sc); bigPart(b, " " + u[0] + " ", 16 * sc); }
        if (hm[0] == 0 || hm[1] > 0) { bigPart(b, String.valueOf(hm[1]), 40 * sc); bigPart(b, " " + u[1], 16 * sc); }
        return b;
    }

    private void bigPart(android.text.SpannableStringBuilder b, String s, float sp) {
        int st = b.length();
        b.append(s);
        b.setSpan(new android.text.style.AbsoluteSizeSpan(Math.round(sp), true), st, b.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** 电量（R65 / #468）：Oasis 1 带皮套时“主机 / 皮套”两根电量条，别的机型一根电量条 + 估的续航。点开电量统计。 */
    private View batteryCard() {
        View.OnClickListener open = new View.OnClickListener() { @Override public void onClick(View v) {
            a.startActivity(new Intent(a, StatsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)); a.overridePendingTransition(0, 0); } };
        BatteryCard c = new BatteryCard(a, homeHead("电量", "耗电统计", open));
        c.setClickable(true);
        c.setOnClickListener(open);
        Blocks.fast(c);
        batts.add(c);
        return c;
    }

    /** 生词复习（R2）：今天要复习几个、第一个是什么词；点开生词本。没有生词时一行说明怎么加。 */
    private View vocabCard() {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        View.OnClickListener open = new View.OnClickListener() { @Override public void onClick(View v) { VocabActivity.open(a); a.overridePendingTransition(0, 0); } };
        int total = Vocab.size(a), due = Vocab.dueCount(a);
        box.addView(homeHead("生词复习", total == 0 ? "生词本 ›" : "共 " + total + " 个 ›", open));
        String line;
        if (total == 0) line = "阅读器里查词时点“加入生词本”；Kindle 里查过的词也会自动合进来";
        else if (due == 0) line = "今天的都复习完了";
        else {
            List<Vocab.Word> d = Vocab.due(a, 1);
            line = "今天要复习 " + Math.min(due, VocabActivity.DAILY) + " 个" + (d.isEmpty() ? "" : "：" + d.get(0).w + (due > 1 ? " …" : ""));
        }
        TextView t = Ui.text(a, line, total == 0 ? 15 : 19, total > 0 && due > 0);
        t.setPadding(0, dp(6), 0, dp(10));
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(t);
        box.setClickable(true);
        box.setOnClickListener(open);
        Blocks.fast(box);
        return box;
    }

    private View recentCard() {
        if (!a.libOn()) return null;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        // 栏目头和“继续阅读”同一个样子；右边“全部 N 本 ›”直接写书库里有多少
        box.addView(homeHead("最近阅读", "全部 " + Lib.all().size() + " 本", new View.OnClickListener() { @Override public void onClick(View v) { backTo = HOME; go(S_LIBRARY); } }));
        // 刚读过的书排第一（就算“继续阅读”卡片里也是它）：以前这里把继续阅读那本拿掉、又按“上次阅读和放进来的时间哪个新”排，
        // 读完一本回来列表看着没变，新传进来 / 被改写过的文件（比如 Kindle 书库里的状态文件）反而排在前面
        // 第十一轮：一排 4 本、封面小一号，并且不重复“继续阅读”里那本——以前一排 3 本大封面，在“继续阅读”下面放不下，
        // 整块被挤到第二页，首页第一页下半截空着
        // #370：首页没放“继续阅读”卡片时不能再把刚读的那本拿掉——以前最新一本哪里都不显示，第一位看着像“倒数第二本”
        Lib.Book top = BlocksCards.order(a).contains("continue") ? lastBook() : null;
        List<Lib.Book> list = new ArrayList<Lib.Book>();
        for (Lib.Book b : Lib.recentlyRead(5)) if (list.size() < 4 && (top == null || !b.path.equals(top.path))) list.add(b);
        if (list.isEmpty()) {
            // 群里：加了“最近阅读”卡片却什么都不显示。书库里没有书时上面的空状态已经给了下一步，这里照旧不放；
            // 有书、只是读过的就“继续阅读”那一本时，以前整块消失，看着像坏了——现在留着栏目头，说一句这里会放什么
            if (Lib.all().isEmpty()) return null;
            TextView hint = Ui.text(a, top != null ? "再读别的书，就会排在这里（正在读的《" + top.title + "》在上面“继续阅读”里）" : "读过的书会排在这里", 15, false);
            hint.setPadding(0, dp(10), 0, dp(4));
            box.addView(hint);
            return box;
        }
        final int N = 4;   // 新版：还没读过书时不放一块空的“最近阅读”（上面的空状态已经给了下一步）
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(12), 0, 0);
        int colW = (a.getResources().getDisplayMetrics().widthPixels - dp(38) - dp(16) * (N - 1)) / N;
        int ch = Math.min(colW * 3 / 2, a.getResources().getDisplayMetrics().heightPixels / Density.recentCoverDiv(Blocks.density(a)) + dp(24));   // 第十三轮：下面不写书名了，封面拉回书的比例 2:3   // 横屏 / 小屏：封面别把一页占满
        List<Lib.Book> missing = new ArrayList<Lib.Book>();
        for (int i = 0; i < N; i++) {
            LinearLayout col = new LinearLayout(a);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) cp.leftMargin = dp(16);   // 封面之间多留白（以前 12dp，三本挤在一起）
            if (i < list.size()) {
                final Lib.Book b = list.get(i);
                Bitmap bm = Lib.cover(a, b);
                if (bm == null && Lib.coverMissing(a, b)) missing.add(b);
                FrameLayout cf = new Blocks.RoundBox(a);
                int st = Blocks.stroke(a), sh = Blocks.shade(a);
                cf.setPadding(st, st, st + sh, st + sh);
                cf.addView(new CoverView(a, b, bm, false), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                col.addView(cf, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ch));
                cf.setTag(new FlexCover(2, ch, -1));   // 第二十轮：首页一屏放不下时，这排封面按比例缩小（见 fitHome）
                // 第十三轮：封面下面不再写书名（封面上已经有了，以前同一个书名上下出现两遍），只留一行小字：读到多少 · 什么时候
                TextView meta = Ui.text(a, b.percent >= 100 ? "已读完" : (b.lastRead > 1 ? b.percent + "%" : "未读") + (b.lastRead > 1 ? " · " + BlocksCards.ago(b.lastRead) : ""), 13, false);   // 第二十轮：读完的只写“已读完”（封面缩小后一列放不下时间）
                meta.setSingleLine(true);
                meta.setEllipsize(TextUtils.TruncateAt.END);
                meta.setPadding(0, dp(8), 0, 0);   // 不加字距：“已读完 · 36 分钟前”拉开字距以后一行放不下
                col.setContentDescription(b.title);
                col.addView(meta);
                col.setClickable(true);
                col.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { Lib.open(a, b); } });
                col.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { a.bookMenu(b); return true; } });
            }
            row.addView(col, cp);
        }
        if (!missing.isEmpty()) Lib.generate(a, missing);
        box.addView(row);
        return box;
    }

    private View clockCard() {
        LinearLayout card = Blocks.card(a);
        card.addView(Blocks.cap(a, "Clock"));
        TextView t = Ui.text(a, Ui.clock(a), Density.clockSp(Blocks.density(a)), true);
        t.setGravity(Gravity.CENTER);
        clocks.add(t);
        card.addView(t, Blocks.match());
        TextView d = Ui.text(a, BlocksCards.dateLine(), 15, false);
        d.setGravity(Gravity.CENTER);
        card.addView(d, Blocks.match());
        return card;
    }

    private View calendarCard() {
        LinearLayout card = Blocks.card(a);
        Calendar now = Calendar.getInstance();
        int y = now.get(Calendar.YEAR), m = now.get(Calendar.MONTH) + 1, today = now.get(Calendar.DAY_OF_MONTH);
        String[] lun = Lunar.lunar(y, m, today);
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.BOTTOM);
        head.addView(Blocks.titled(a, "Calendar", y + "年" + m + "月", 18, true), Blocks.weight(1));
        head.addView(Ui.text(a, "zh".equals(L.lang()) ? (lun != null ? "农历" + lun[0] + lun[1] : "") + "  星期" + BlocksCards.weekday(now)
            : Lunar.label(lun) + "  " + L.dateFormat("EEE").format(now.getTime()), 14, false));
        card.addView(head);
        Calendar first = (Calendar) now.clone();
        first.set(Calendar.DAY_OF_MONTH, 1);
        int lead = first.get(Calendar.DAY_OF_WEEK) - 1;   // 周日在最左
        int days = now.getActualMaximum(Calendar.DAY_OF_MONTH);
        String[] labels = BlocksCards.monthLabels(y, m, days);
        LinearLayout wk = new LinearLayout(a);
        wk.setPadding(0, dp(6), 0, dp(2));
        for (String s : new String[] { "日", "一", "二", "三", "四", "五", "六" }) {
            TextView t = Ui.text(a, s, 13, true);
            t.setGravity(Gravity.CENTER);
            wk.addView(t, Blocks.weight(1));
        }
        card.addView(wk);
        card.addView(Blocks.hair(a));
        int cells = ((lead + days + 6) / 7) * 7;
        LinearLayout row = null;
        for (int i = 0; i < cells; i++) {
            if (i % 7 == 0) { row = new LinearLayout(a); card.addView(row); }
            int d = i - lead + 1;
            LinearLayout cell = new LinearLayout(a);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(0, dp(2), 0, dp(2));
            if (d >= 1 && d <= days) {
                boolean on = d == today;
                TextView n = Ui.text(a, String.valueOf(d), 15, on);
                TextView l = Ui.text(a, Lunar.cellShow(labels[d]), 11, false);   // 第二十二轮：农历小字 9→11（墨水屏中文小于 26px 发虚）
                l.setSingleLine(true);
                n.setGravity(Gravity.CENTER);   // 竖排 LinearLayout 的子控件默认占满宽度：字要自己居中
                l.setGravity(Gravity.CENTER);
                if (on) { cell.setBackgroundColor(Color.BLACK); n.setTextColor(Color.WHITE); l.setTextColor(Color.WHITE); }
                cell.addView(n);
                cell.addView(l);
            }
            row.addView(cell, new LinearLayout.LayoutParams(0, dp(42), 1));
        }
        return card;
    }

    private View weatherCard() {
        LinearLayout card = Blocks.card(a);
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        String city = prefs.getString("wx_city", "");
        head.addView(Blocks.titled(a, "Weather", city.length() > 0 ? "天气 · " + city : "天气", 17, true), Blocks.weight(1));
        TextView set = Blocks.button(a, "城市", false, new View.OnClickListener() { @Override public void onClick(View v) {
            BlocksCards.cityDialog(a, new Runnable() { @Override public void run() {
                BlocksCards.maybeFetchWeather(a, new BlocksCards.Changed() { @Override public void changed() {
                    if (!a.isFinishing() && !a.isDestroyed() && cur == HOME) { dataChanged(); a.changed(); }
                } });
                if (!a.isFinishing() && !a.isDestroyed() && cur == HOME) { dataChanged(); a.changed(); }
            } });
        } });
        set.setMinHeight(dp(36));
        set.setPadding(dp(10), dp(4), dp(10), dp(4));
        head.addView(set);
        card.addView(head);
        String json = prefs.getString("wx_norm", null);
        if (city.length() == 0) { card.addView(Blocks.empty(a, Icons.Kind.CLOUD, "还没设城市", "点右上角“城市”。一小时最多取一次，只在 Wi-Fi 开着时取", false), Blocks.match()); return card; }
        if (json == null) { card.addView(Blocks.empty(a, Icons.Kind.CLOUD, "正在取天气", "Wi-Fi 开着、回到首页时去取；取不到不提示", true), Blocks.match()); return card; }
        try {
            org.json.JSONObject o = new org.json.JSONObject(json);
            LinearLayout now = new LinearLayout(a);
            now.setGravity(Gravity.CENTER_VERTICAL);
            now.setPadding(0, dp(4), 0, dp(4));
            now.addView(Ui.text(a, Math.round(o.getDouble("t")) + "°", 40, true));
            LinearLayout desc = new LinearLayout(a);
            desc.setOrientation(LinearLayout.VERTICAL);
            desc.setPadding(dp(14), 0, 0, 0);
            desc.addView(BlocksCards.line(a, o.optString("desc", "—"), 18, true));
            desc.addView(Ui.text(a, "湿度 " + o.optInt("hum", 0) + "%", 13, false));
            now.addView(desc, Blocks.weight(1));
            card.addView(now);
            org.json.JSONArray dd = o.getJSONArray("days");
            LinearLayout days = new LinearLayout(a);
            String[] names = { "今天", "明天", "后天" };
            for (int i = 0; i < Math.min(3, dd.length()); i++) {
                org.json.JSONObject d = dd.getJSONObject(i);
                TextView t = Ui.text(a, names[i] + "\n" + d.optString("desc", "—") + "\n" + Math.round(d.getDouble("lo")) + "° / " + Math.round(d.getDouble("hi")) + "°", 13, false);
                t.setGravity(Gravity.CENTER);
                t.setMaxLines(3);
                t.setBackground(Blocks.plain(a));
                t.setPadding(dp(2), dp(4), dp(2), dp(4));
                LinearLayout.LayoutParams lp = Blocks.weight(1);
                if (i > 0) lp.leftMargin = dp(6);
                days.addView(t, lp);
            }
            card.addView(days);
            long at = prefs.getLong("wx_at", 0);
            boolean fresh = System.currentTimeMillis() - at < 3 * 3600000L && !"0".equals(HostLink.kv(HostLink.CTL + "status").get("wifi"));
            String when = L.dateFormat("M月d日 HH:mm").format(new java.util.Date(at));
            TextView foot = Ui.text(a, (fresh ? "更新于 " : "离线 · 上次更新 ") + when + "  ·  " + BlocksCards.source(o.optString("src")).attribution(), 11, false);
            foot.setPadding(0, dp(4), 0, 0);
            card.addView(foot);
        } catch (Throwable t) { card.addView(Ui.text(a, "天气数据读不出来，稍后再取。", 14, false)); }
        return card;
    }

    private View poemCard() {
        String[] p = BlocksCards.poemOfDay(a);
        if (p == null) return null;
        LinearLayout card = Blocks.card(a);
        card.addView(Blocks.cap(a, "Daily poem"));
        int dn = Blocks.density(a);
        TextView t = Ui.text(a, p[2] + "\n" + p[3], Density.poemSp(dn), false);
        t.setGravity(Gravity.CENTER);
        t.setLineSpacing(0, dn == Density.COMPACT ? 1.15f : 1.3f);
        t.setPadding(0, dp(Density.poemPadDp(dn)), 0, dp(Density.poemPadDp(dn)));
        card.addView(t, Blocks.match());
        TextView w = Ui.text(a, "—— " + p[1] + "《" + p[0] + "》", 13, false);
        w.setGravity(Gravity.RIGHT);
        card.addView(w, Blocks.match());
        return card;
    }

    private View quickAppsCard() {
        LinearLayout card = Blocks.card(a);
        card.addView(Blocks.titled(a, "Quick apps", "快捷应用", 17, true));
        final int dn = Blocks.density(a);
        LinearLayout row = new LinearLayout(a);
        row.setPadding(0, dp(Density.quickTopDp(dn)), 0, 0);
        int n = 0;
        for (String pkg : prefs.getString("blk_quick", "").split(",")) {
            final ResolveInfo ri = pkg.length() == 0 ? null : a.findApp(pkg);
            if (ri == null) continue;
            LinearLayout c = new LinearLayout(a);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            ImageView iv = new ImageView(a);
            iv.setImageDrawable(a.iconFor(ri));
            c.addView(iv, Blocks.lp(dp(Density.quickIconDp(dn)), dp(Density.quickIconDp(dn))));
            TextView t = BlocksCards.line(a, a.labelFor(ri), 13, false);
            t.setGravity(Gravity.CENTER);
            c.addView(t, Blocks.match());
            c.setClickable(true);
            c.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.launch(ri); } });
            Blocks.fast(c);
            row.addView(c, Blocks.weight(1));
            if (++n == 5) break;
        }
        if (n == 0) { card.addView(Blocks.empty(a, Icons.Kind.GRID, "还没挑应用", "我的／首页卡片／快捷应用", false), Blocks.match()); return card; }
        for (; n < 5; n++) row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1));
        card.addView(row);
        return card;
    }

    private View widgetCard(int id) {
        LinearLayout card = Blocks.card(a);
        card.setPadding(dp(4), dp(4), dp(4), dp(4));
        View w = BlocksCards.widgetView(a, id);
        if (w == null) { card.addView(Ui.text(a, "这个小部件已经不在了（应用被卸载？）。在“我的／首页卡片”里移除。", 14, false)); return card; }
        card.addView(w, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(BlocksCards.widgetHeightDp(a, id))));
        return card;
    }

    // ------------------------------------------------------------------ 全部书（首页“最近阅读”的“全部”）

    private int libSort, libPage, libPer, libView = -1;
    /** R39 系列页：点开一摞后只列这一系列的各卷；null = 全部书。libShelfPage = 进去前在第几页。 */
    private String libSeries, libSeriesTitle = "";
    private int libShelfPage;
    private TextView libSeriesBar;
    private LinearLayout libGrid;
    private Icons.IconView libViewIcon;
    private Blocks.Pager libPager;
    private TextView libFmtBtn;

    private static String libFmtLabel() { return L.t(Lib.formatFiltered() ? "格式（已筛选）" : "格式"); }

    private View buildLibrary() {
        LinearLayout pg = new LinearLayout(a);
        pg.setOrientation(LinearLayout.VERTICAL);
        // 右上角：封面网格 / 封面列表 / 纯文字列表（各视图各记各的）
        if (libView < 0) libView = ShelfRows.get(a, "blocks_lib", ShelfRows.GRID);
        View vb = Icons.bar(a, ShelfRows.icon(libView), 24, new View.OnClickListener() { @Override public void onClick(View v) {
            ShelfRows.pick(a, "blocks_lib", libView, false, new ShelfRows.Picked() { @Override public void picked(int m) {
                if (m == libView) return;
                libView = m; libPage = 0;
                if (libViewIcon != null) libViewIcon.setKind(ShelfRows.icon(m));
                renderLibrary(); a.changed();
            } });
        } });
        libViewIcon = (Icons.IconView) ((ViewGroup) vb).getChildAt(0);
        // 套一层 FrameLayout：Blocks.headLinks 会把 LinearLayout 里不是文字的孩子当成按钮间的空隙压成 0 宽（图标就看不见了）
        FrameLayout vbox = new FrameLayout(a);
        vbox.addView(vb);
        // #425：右上角视图图标左边一个“格式”文字入口（多选，只显示勾上的格式；筛过时写“格式（已筛选）”）
        LinearLayout right = new LinearLayout(a);
        right.setOrientation(LinearLayout.HORIZONTAL);
        right.setGravity(Gravity.CENTER_VERTICAL);
        libFmtBtn = Ui.text(a, libFmtLabel(), 16, false);
        libFmtBtn.setGravity(Gravity.CENTER);
        libFmtBtn.setMinHeight(dp(48));
        libFmtBtn.setPadding(dp(8), 0, dp(14), 0);
        libFmtBtn.setClickable(true);
        libFmtBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            a.formatFilterDialog(new Runnable() { @Override public void run() {
                libPage = 0;
                if (libFmtBtn != null) libFmtBtn.setText(libFmtLabel());
                renderLibrary(); a.changed();
            } });
        } });
        Blocks.fast(libFmtBtn);
        right.addView(libFmtBtn);
        right.addView(vbox);
        pg.addView(Blocks.subHead(a, "首页", new View.OnClickListener() {
            @Override public void onClick(View v) { back(); } }, "全部书 · " + Lib.all().size(), right));
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), 0, dp(18), dp(6));
        box.addView(new Blocks.SegBar(a, new String[] { "最近", "书名", "作者", "最近添加" }, libSort, new Blocks.SegBar.Listener() {
            @Override public void onPick(int i) { libSort = i; libPage = 0; renderLibrary(); a.changed(); } }), Blocks.match());
        // 书单（长按书 → 加入书单）：有书单时多一排，最多显示前 4 个
        final List<String> shelves = Lib.shelves(a);
        if (!shelves.isEmpty()) {
            final List<String> show = new ArrayList<String>(shelves.subList(0, Math.min(4, shelves.size())));
            String cur = Lib.activeShelf(a);
            if (cur.length() > 0 && !show.contains(cur)) show.set(show.size() - 1, cur);
            String[] labels = new String[show.size() + 1];
            labels[0] = "全部";
            for (int i = 0; i < show.size(); i++) labels[i + 1] = show.get(i);
            LinearLayout.LayoutParams sp = Blocks.match();
            sp.topMargin = dp(6);
            box.addView(new Blocks.SegBar(a, labels, cur.length() > 0 ? 1 + show.indexOf(cur) : 0, new Blocks.SegBar.Listener() {
                @Override public void onPick(int i) { Lib.setActiveShelf(a, i == 0 ? "" : show.get(i - 1)); libPage = 0; renderLibrary(); a.changed(); } }), sp);
        }
        // R39：系列页时多一行“‹ 系列名 · 已读 3/12”，点它回到全部书（平时不占地方）
        libSeriesBar = Ui.text(a, "", 16, true);
        libSeriesBar.setPadding(0, dp(10), 0, dp(4));
        libSeriesBar.setSingleLine(true);
        libSeriesBar.setEllipsize(android.text.TextUtils.TruncateAt.END);
        libSeriesBar.setClickable(true);
        libSeriesBar.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeSeries(); } });
        Blocks.fast(libSeriesBar);
        libSeriesBar.setVisibility(libSeries != null ? View.VISIBLE : View.GONE);
        box.addView(libSeriesBar, Blocks.match());
        PagedBox grid = new PagedBox(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setListener(new PagedBox.Listener() { @Override public void onPage(int dir) { turnLibrary(dir); } });
        libGrid = grid;
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
        gp.topMargin = dp(10);
        box.addView(grid, gp);
        libPager = new Blocks.Pager(a, new Blocks.Pager.Listener() { @Override public void onPage(int dir) { turnLibrary(dir); } });
        box.addView(libPager, Blocks.gap(a, 8));
        pg.addView(box, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        libPer = 0;
        grid.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (b - t > 0) libGridH = b - t;
                int rows = Math.max(1, (b - t) / libCellH());
                int np = rows * 3;
                if (np != libPer && b - t > 0) { libPer = np; v.post(new Runnable() { @Override public void run() { renderLibrary(); } }); }
            }
        });
        return pg;
    }

    private int libGridH;

    private int libCellH() {
        int w = (a.getResources().getDisplayMetrics().widthPixels - dp(32) - dp(24)) / 3;
        // 一页至少两排：封面高度不超过书格实际高度的一半（#378：以前按“屏幕高 - 300dp”估，比实际书格高，
        // 一半放不下两排，PW5 / PW6 上一页只剩一排三本）。还没排过版时才用估计值。
        int avail = libGridH > 0 ? libGridH - dp(2) : a.getResources().getDisplayMetrics().heightPixels - dp(300);
        return Math.min(w * 4 / 3 + dp(44) + Blocks.shade(a), Math.max(dp(160), avail / 2));
    }

    private void turnLibrary(int dir) {
        Perf.measure(a.perfRoot(), "blocks library page");
        int before = libPage;
        if (libPage + dir >= 0) Blocks.swipe(a, dir > 0 ? Blocks.DIR_UP : Blocks.DIR_DOWN, Blocks.KIND_LIST);
        libPage = Math.max(0, libPage + dir);
        renderLibrary();
        if (before != libPage) a.changed();
    }

    private int libRowH() { return libView == ShelfRows.TEXT ? dp(62) : dp(96); }

    /** 封面列表 / 纯文字列表：一行一本，下面一道细线。 */
    private void renderLibraryRows(List<Lib.Book> all, int from, int to, List<Lib.Book> missing) {
        for (int i = from; i < to; i++) {
            if (i > from) libGrid.addView(Blocks.hair(a));
            Lib.Book b = all.get(i);
            LinearLayout r = libView == ShelfRows.COVERS ? ShelfRows.coverRow(a, b, libRowH(), missing) : ShelfRows.textRow(a, b);
            r.setPadding(dp(2), 0, dp(4), 0);
            libGrid.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, libRowH() - 1));
        }
    }

    private void renderLibrary() {
        if (libGrid == null || libPer <= 0) return;
        libGrid.removeAllViews();
        String shelf = Lib.activeShelf(a);
        List<Lib.Book> all = null;
        if (libSeries != null && Lib.groupSeries) {
            all = Lib.volumes(libSeries);
            if (all.size() < 2) all = null;   // 这一摞散了：回到全部书
        }
        if (all == null) {
            if (libSeries != null) { libSeries = null; libPage = libShelfPage; }
            // R39：同一系列叠成一摞（设置里可以关）
            all = Lib.shelf(a, libSort, Lib.FILTER_ALL, shelf.length() > 0 ? Lib.shelfBooks(a, shelf) : null);
        }
        if (libSeriesBar != null) {
            int vis = libSeries != null ? View.VISIBLE : View.GONE;
            if (libSeries != null) {
                int done = 0;
                for (Lib.Book b : all) if (b.percent >= 100) done++;
                libSeriesBar.setText("‹ " + libSeriesTitle + " · " + L.f("已读 {0}", done + "/" + all.size()));
            }
            if (libSeriesBar.getVisibility() != vis) libSeriesBar.setVisibility(vis);   // 高度变了：书格的布局回调会按新高度重排一次
        }
        boolean grid = libView == ShelfRows.GRID || libView < 0;
        int per = grid ? libPer : Math.max(1, (libGridH > 0 ? libGridH : a.getResources().getDisplayMetrics().heightPixels - dp(300)) / libRowH());
        int pages = Math.max(1, (all.size() + per - 1) / per);
        if (libPage >= pages) libPage = pages - 1;
        List<Lib.Book> missing = new ArrayList<Lib.Book>();
        LinearLayout row = null;
        int from = libPage * per, to = Math.min(all.size(), from + per);
        if (!grid) { renderLibraryRows(all, from, to, missing); from = to; }
        for (int i = from; i < to; i++) {
            if ((i - from) % 3 == 0) { row = new LinearLayout(a); libGrid.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, libCellH())); }
            final Lib.Book b = all.get(i);
            Bitmap bm = Lib.cover(a, b);
            if (bm == null && Lib.coverMissing(a, b)) missing.add(b);
            LinearLayout col = new LinearLayout(a);
            col.setOrientation(LinearLayout.VERTICAL);
            FrameLayout cf = new Blocks.RoundBox(a);
            int st = Blocks.stroke(a), sh = Blocks.shade(a);
            cf.setPadding(st, st, st + sh, st + sh);
            cf.addView(new CoverView(a, b, bm, true), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            col.addView(cf, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            TextView t = BlocksCards.line(a, b.title, 14, true);
            t.setPadding(0, dp(4), 0, 0);
            col.addView(t);
            col.addView(BlocksCards.line(a, b.isStack() ? L.f("系列 · {0} 本", String.valueOf(b.vols.size()))
                : (b.author == null || b.author.length() == 0 ? " " : b.author), 12, false));   // 第二十五轮：没作者时不再写“TXT”（封面角上已有格式角标），留空行保持一排封面一样高
            col.setClickable(true);
            col.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { Lib.open(a, b); } });
            col.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { a.bookMenu(b); return true; } });
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
            cp.setMargins((i - from) % 3 == 0 ? 0 : dp(6), dp(4), (i - from) % 3 == 2 ? 0 : dp(6), dp(8));
            row.addView(col, cp);
        }
        if (row != null) for (int k = (to - from) % 3; k != 0 && k < 3; k++) row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1));
        if (all.isEmpty()) libGrid.addView(Blocks.empty(a, Icons.Kind.BOOK, "书库里还没有书", "用传书网页传进来，或者放进 Books 文件夹", false), Blocks.match());
        if (!missing.isEmpty()) Lib.generate(a, missing);
        if (libView != ShelfRows.TEXT) {   // 下一页（放得下再加上一页）的封面先在后台解好，翻过去时不在主线程逐张解 PNG；文字列表不要封面
            int first = libPage * per;
            List<Lib.Book> want = new ArrayList<Lib.Book>();
            for (int i = to; i < Math.min(all.size(), to + per); i++) want.add(all.get(i));
            for (int i = Math.max(0, first - per); i < first; i++) want.add(all.get(i));
            Lib.prefetch(a, want, to - first);
        }
        libPager.set(libPage + 1, pages);
    }

    /** R39：点开一摞（Lib.open → HomeActivity.openSeries）。 */
    void openSeries(Lib.Book stack) {
        if (stack == null || !stack.isStack()) return;
        if (libSeries == null) libShelfPage = libPage;
        libSeries = stack.seriesKey;
        libSeriesTitle = stack.title;
        libPage = 0;
        if (cur != S_LIBRARY) { backTo = HOME; go(S_LIBRARY); }
        renderLibrary();
        a.changed();
    }

    boolean inSeries() { return cur == S_LIBRARY && libSeries != null; }

    void closeSeries() {
        if (libSeries == null) return;
        libSeries = null;
        libPage = libShelfPage;
        renderLibrary();
        a.changed();
    }

    // ------------------------------------------------------------------ 应用

    private int appPage;
    private LinearLayout appGrid;
    private Blocks.Pager appPager;
    private int appPerPage;

    private View buildApps() {
        appsHeadN = a.appList().size();
        appsVerBuilt = a.appsVersion();
        LinearLayout pg = new LinearLayout(a);
        pg.setOrientation(LinearLayout.VERTICAL);
        pg.addView(Blocks.pageHead(a, "Apps / " + a.appList().size() + " installed", "应用", Blocks.squareButton(a, Icons.Kind.MORE, new View.OnClickListener() {
            @Override public void onClick(View v) { a.mainMenu(); }
        })));
        // 一行工具：排序（点一下换下一种）、显示隐藏的应用
        LinearLayout tools = new LinearLayout(a);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setPadding(dp(20), 0, dp(18), dp(4));
        final String[] sorts = { "最近使用", "最久未用", "名称", "包名", "最近安装" };
        // 排序：点了列出五种、当前的打勾，点哪种就是哪种（以前点一下换下一种，想要“名称”得连点、每点一次整页重刷）
        final int curSort = Math.max(0, Math.min(4, prefs.getInt("sort", 0)));
        // 第十二轮：这一行做成和首页一样的栏目头——左边“全部应用 · N”（字距小字），右边排序是一个安静的文字入口
        TextView cap = Ui.text(a, "全部应用  " + a.appList().size(), 14, false);
        Blocks.label(cap);
        tools.addView(cap);
        tools.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1));
        LinearLayout sortBtn = new LinearLayout(a);
        sortBtn.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
        sortBtn.setMinimumHeight(dp(44));
        sortBtn.setPadding(dp(16), 0, 0, 0);
        sortBtn.addView(Ui.text(a, sorts[curSort], 14, false));
        LinearLayout.LayoutParams dlp = Blocks.lp(dp(14), dp(14));
        dlp.leftMargin = dp(4);
        sortBtn.addView(new Icons.IconView(a, Icons.Kind.CHEV_D), dlp);
        sortBtn.setClickable(true);
        sortBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            new VeraDialog.Builder(a).title("应用排序").selected(curSort).items(sorts, new VeraDialog.OnPick() {
                @Override public void onPick(int w) { if (w != curSort) a.setAppSort(w); }
            }).negative("取消", null).show();
        } });
        Blocks.fast(sortBtn);
        int nh = hidden().size();
        if (nh > 0) {   // 隐藏的应用：一个带下划线的文字入口（以前一个胶囊按钮，和排序挤在一行显得乱）
            TextView hb = Ui.text(a, showHidden ? "收起隐藏的" : "隐藏的 " + nh, 14, false);
            hb.setPaintFlags(hb.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
            hb.setGravity(Gravity.CENTER_VERTICAL);
            hb.setMinHeight(dp(44));
            hb.setPadding(dp(12), 0, dp(4), 0);
            hb.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showHidden = !showHidden; invalidate(APPS); show(APPS); a.changed(); } });
            Blocks.fast(hb);
            tools.addView(hb);
        }
        tools.addView(sortBtn);
        boolean noApps = a.otherApps().isEmpty() && nh == 0;
        if (!noApps) pg.addView(tipBox("apps_long", "长按一个应用，可以隐藏它或看更多操作"));   // 第三十七轮：一个应用都没有时不提示“长按应用”
        tools.setBackground(new Blocks.Open(0, Blocks.hairline(a)));
        tools.setPadding(0, 0, 0, dp(4));
        LinearLayout.LayoutParams tlp = Blocks.match();
        tlp.leftMargin = dp(20); tlp.rightMargin = dp(18);
        if (noApps) {   // 第二十二轮：一个应用都没有时，“全部应用 0 / 排序”没有意义——不显示，换成一句宋体标题 + 一行小字引导
            boolean kid = Kids.on(a) && !Kids.passing(a);   // 儿童模式：家长还没选应用（主线的提示，换成同样的两行排法）
            TextView t0 = Ui.text(a, kid ? "家长还没选能用的应用" : "还没有应用", 26, false);
            Fonts.title(t0);
            t0.setPadding(dp(20), dp(28), dp(18), dp(6));
            pg.addView(t0);
            TextView hint = Ui.text(a, kid ? "请家长在设置里选好" : "点下面的软件商店，挑一个装上", 15, false);
            hint.setPadding(dp(20), 0, dp(18), dp(12));
            pg.addView(hint);
        } else pg.addView(tools, tlp);
        PagedBox grid = new PagedBox(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(20), dp(2), dp(18), dp(4));
        grid.setListener(new PagedBox.Listener() { @Override public void onPage(int dir) { turnApps(dir); } });
        appGrid = grid;
        pg.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        appPager = new Blocks.Pager(a, new Blocks.Pager.Listener() { @Override public void onPage(int dir) { turnApps(dir); } });
        LinearLayout.LayoutParams pp = Blocks.match();
        pp.leftMargin = dp(20); pp.rightMargin = dp(18); pp.bottomMargin = dp(6);
        pg.addView(appPager, pp);
        appPerPage = 0;
        grid.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                int rows = Math.max(1, (b - t - v.getPaddingTop() - v.getPaddingBottom()) / appCellH());
                int np = rows * appCols();
                if (np != appPerPage && b - t > 0) { appPerPage = np; v.post(new Runnable() { @Override public void run() { renderApps(); } }); }
            }
        });
        return pg;
    }

    /** #262：回到桌面一会儿以后，按现在的高度核对应用页每页个数，不对就重排。 */
    void recheckApps() {
        if (appGrid == null || appPerPage <= 0 || appGrid.getHeight() <= 0) return;
        int h = appGrid.getHeight() - appGrid.getPaddingTop() - appGrid.getPaddingBottom();
        if (Math.max(1, h / appCellH()) * appCols() != appPerPage) renderApps();
    }

    private int appCols() { return Math.max(2, Math.min(5, prefs.getInt("cols", 3))); }
    private int appCellH() { return dp(150); }

    private void turnApps(int dir) {
        int before = appPage;
        if (appPage + dir >= 0) Blocks.swipe(a, dir > 0 ? Blocks.DIR_UP : Blocks.DIR_DOWN, Blocks.KIND_LIST);
        appPage = Math.max(0, appPage + dir);
        renderApps();
        if (before != appPage) a.changed();
    }

    private void renderApps() {
        if (appGrid == null || appPerPage <= 0) return;
        { int h = appGrid.getHeight() - appGrid.getPaddingTop() - appGrid.getPaddingBottom();   // #262：按现在的高度 / 密度重算
          if (h > 0) appPerPage = Math.max(1, h / appCellH()) * appCols(); }
        appGrid.removeAllViews();
        List<ResolveInfo> apps = visibleApps();
        // 群里：想把应用页的软件商店藏起来（设置 › 桌面外观与面板；商店还能从“我的”和设置里进）
        final boolean store = !prefs.getBoolean(APP_STORE_HIDE_KEY, false) && !(Kids.on(a) && !Kids.passing(a));   // 儿童模式不放商店
        int total = apps.size() + (store ? 1 : 0);   // 第十二轮：软件商店放在最后一格（应用是主角，商店是“再装一个”）
        int pages = Math.max(1, (total + appPerPage - 1) / appPerPage);
        if (appPage >= pages) appPage = pages - 1;
        int c = appCols(), from = appPage * appPerPage, to = Math.min(total, from + appPerPage);
        LinearLayout row = null;
        for (int i = from; i < to; i++) {
            if ((i - from) % c == 0) {
                row = new LinearLayout(a);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, appCellH());
                appGrid.addView(row, rp);
            }
            View cell = store && i == total - 1 ? appTile(null) : appTile(apps.get(i));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
            lp.setMargins(dp(5), dp(5), dp(5), dp(5));
            row.addView(cell, lp);
        }
        if (row != null) for (int k = (to - from) % c; k != 0 && k < c; k++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1);
            lp.setMargins(dp(5), dp(5), dp(5), dp(5));
            row.addView(new View(a), lp);
        }
        appPager.set(appPage + 1, pages);
        appPager.setVisibility(pages > 1 ? View.VISIBLE : View.INVISIBLE);
    }

    static final String APP_FRAME_KEY = "app_frame", APP_LABEL_KEY = "app_label", APP_STORE_HIDE_KEY = "app_store_hide";
    static final int[] APP_LABEL_SP = { 13, 15, 18, 21 };
    static final String[] APP_LABEL_L = { "小", "标准", "大", "特大" };

    private View appTile(final ResolveInfo ri) {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER);
        if (prefs.getBoolean(APP_FRAME_KEY, false)) c.setBackground(Blocks.frame(a));   // 应用格子的黑框可以关（#260 KV）
        c.setPadding(dp(4), dp(8), dp(4) + Blocks.shade(a), dp(6) + Blocks.shade(a));
        if (ri == null) {   // 第九轮：软件商店做成一个“应用图标”——细线圆角方块里放图标，和别的应用图标一样大
            // 长按可以换图标（和经典桌面同一个文件 vd.tile.store，IconPick）
            c.addView(IconPick.tileIcon(a, IconPick.TILE_STORE, Icons.Kind.STORE, dp(30)), Blocks.lp(dp(60), dp(60)));
        }
        else {
            ImageView iv = new ImageView(a);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageDrawable(a.iconFor(ri));
            c.addView(iv, Blocks.lp(dp(64), dp(64)));
        }
        TextView t = Ui.text(a, ri == null ? "软件商店" : a.labelFor(ri), APP_LABEL_SP[Math.max(0, Math.min(APP_LABEL_SP.length - 1, prefs.getInt(APP_LABEL_KEY, 1)))], false);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(0, dp(10), 0, 0);
        c.addView(t, Blocks.match());
        c.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            if (ri == null) { a.startActivity(new Intent(a, StoreActivity.class)); a.overridePendingTransition(0, 0); }
            else a.launch(ri);
        } });
        if (ri != null) c.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { appMenu(ri); return true; } });
        else c.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { a.tileMenu(IconPick.TILE_STORE, "软件商店"); return true; } });
        if (ri != null && (pins().contains(ri.activityInfo.packageName) || hidden().contains(ri.activityInfo.packageName))) {
            TextView tag = Ui.text(a, hidden().contains(ri.activityInfo.packageName) ? "已隐藏" : "置顶", 12, true);   // 第二十二轮：10→12
            tag.setTextColor(Color.WHITE);
            tag.setBackgroundColor(Color.BLACK);
            tag.setPadding(dp(4), 0, dp(4), 0);
            c.addView(tag, 0);
        }
        return c;
    }

    private boolean showHidden;
    private List<String> list(String key) { List<String> l = new ArrayList<String>(); for (String x : prefs.getString(key, "").split(",")) if (x.length() > 0) l.add(x); return l; }
    List<String> pins() { return list("blk_pins"); }
    List<String> hidden() { return list("blk_hidden"); }

    /** 置顶的在前（按置顶的先后），隐藏的不显示（除非点了“显示隐藏的”），其余按应用排序设置。 */
    private List<ResolveInfo> visibleApps() {
        List<String> pin = pins(), hid = hidden();
        List<ResolveInfo> top = new ArrayList<ResolveInfo>(), rest = new ArrayList<ResolveInfo>();
        for (String p : pin) { ResolveInfo ri = a.findApp(p); if (ri != null && (showHidden || !hid.contains(p))) top.add(ri); }
        for (ResolveInfo ri : a.appList()) { String p = ri.activityInfo.packageName; if (!pin.contains(p) && (showHidden || !hid.contains(p))) rest.add(ri); }
        top.addAll(rest);
        return top;
    }

    private void toggleIn(String key, String pkg) {
        List<String> l = list(key);
        if (!l.remove(pkg)) l.add(pkg);
        prefs.edit().putString(key, TextUtils.join(",", l)).apply();
        invalidate(APPS); show(APPS); a.changed();
    }

    private void appMenu(final ResolveInfo ri) {
        final String pkg = ri.activityInfo.packageName;
        new VeraDialog.Builder(a).title(a.menuTitle(ri)).items(new String[] { "打开", pins().contains(pkg) ? "取消置顶" : "置顶", hidden().contains(pkg) ? "取消隐藏" : "隐藏", "更多（图标、名字、应用优化、保持后台、卸载…）" },
            new VeraDialog.OnPick() { @Override public void onPick(int w) {
                switch (w) {
                case 0: a.launch(ri); break;
                case 1: toggleIn("blk_pins", pkg); break;
                case 2: toggleIn("blk_hidden", pkg); break;
                default: a.appMenu(ri); break;
                }
            } }).negative("取消", null).show();
    }

    /**
     * 应用列表变了（装卸、改名、换图标）。正显示着“应用”页、标题里的个数也没变：只重排格子（不整页重搭，也不排两遍）。
     * 手指按着的时候不动控件树（抬手再做，见 HomeActivity.touching）。
     */
    private final Runnable appsChangedLater = new Runnable() { @Override public void run() { appsChanged(); } };
    void appsChanged() {
        if (a.touching()) { a.afterTouch(appsChangedLater); return; }
        if (pages.get(APPS) != null && appPerPage > 0 && cur == APPS && appsHeadN == a.appList().size()) {
            String old = sigs.get(APPS), caps = Blocks.caps(a) + "/" + Fonts.weight(a);
            // 只有应用列表的版本不一样（排序、列数、置顶 / 隐藏都没变）
            if (old != null && old.equals(appsSig(caps, appsVerBuilt)) && appsVerBuilt != a.appsVersion()) {
                renderApps();
                appsVerBuilt = a.appsVersion();
                sigs.put(APPS, sig(APPS));
            }
        }
        dataChanged();
    }
    /**
     * 固定格子（软件商店）的图标换了：马上重搭当前页。不走 appsChanged 的“手指还按着就等抬手”——
     * 长按弹出的菜单是另一个窗口，桌面这边收不到那次按压的抬起，会一直以为手指按着，要等下一次点桌面才换上。
     */
    void tilesChanged() {
        if (cur < 0 || root.getParent() == null) return;
        String s = sig(cur);
        if (!s.equals(sigs.get(cur))) show(cur);
        else if (cur == APPS) renderApps();
    }
    private int appsHeadN = -1;
    private long appsVerBuilt = -1;

    // ------------------------------------------------------------------ 我的

    private TextView meBattery, meWifi;

    private View buildMe() {
        LinearLayout content = new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), 0, dp(18), dp(8));
        LinearLayout pg = new LinearLayout(a);
        pg.setOrientation(LinearLayout.VERTICAL);
        String nm0 = prefs.getString("name", "VeraDroid");
        // 第九轮：页标题就是这台设备的名字（以前“我的”大标题下面又一行大字设备名，两个标题）
        pg.addView(Blocks.pageHead(a, a.standalone ? "Settings" : "Device / local reader", a.standalone ? "设置" : (nm0.length() > 0 ? nm0 : "VeraDroid"), Blocks.squareButton(a, a.standalone ? Icons.Kind.BACK : Icons.Kind.MORE, new View.OnClickListener() {
            @Override public void onClick(View v) { if (a.standalone) a.finish(); else a.mainMenu(); }
        })));
        // 2026-12 重建：“我的”不再是一摞框（设备框、四个快捷框、三个统计框、两个模式框、两个列表框）。
        // 从上到下：这台设备（名字 + 一行状态）→ 四个快捷开关（只有图标和字）→ 阅读（三个大数字，细竖线隔开）
        // → 常用 / 模式 / 全部设置三组列表。没有外框，靠栏目头的粗线和行间细线分层，文字对齐同一条左边线。
        Map<String, String> st = HostLink.status(a);
        String sysV = SysUpdate.current();
        LinearLayout dev = new LinearLayout(a);
        dev.setOrientation(LinearLayout.VERTICAL);
        dev.setPadding(0, dp(6), 0, dp(10));
        dev.setBackground(new Blocks.Open(0, 0));
        if (a.standalone) {
            TextView devName = BlocksCards.line(a, nm0.length() > 0 ? nm0 : "VeraDroid", 26, false);
            Fonts.title(devName);
            dev.addView(devName);
        }
        // 系统版本和桌面版本一起写：以前只写“VeraHome 2.0.46”，检查更新里看到的是系统版本 2.0.83，用户以为桌面没跟着更新（诊断 #991）
        // 第十一轮：左边一枚实心圆印章（名字的第一个字，宋体白字），右边两行设备信息
        LinearLayout devRow = new LinearLayout(a);
        devRow.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout seal = new FrameLayout(a);
        seal.setBackground(new Blocks.Ring(a, true));
        String nmS = nm0.length() > 0 ? nm0 : "VeraDroid";
        TextView ini = Ui.text(a, nmS.substring(0, Character.charCount(nmS.codePointAt(0))).toUpperCase(java.util.Locale.US), 30, false);
        Fonts.title(ini);
        ini.setTextColor(Color.WHITE);
        ini.setIncludeFontPadding(false);
        seal.addView(ini, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        devRow.addView(seal, Blocks.lp(dp(64), dp(64)));
        LinearLayout devCol = new LinearLayout(a);
        devCol.setOrientation(LinearLayout.VERTICAL);
        devCol.setPadding(dp(16), 0, 0, 0);
        meBattery = BlocksCards.line(a, devLine(st), 16, false);
        devCol.addView(meBattery);
        TextView ver = BlocksCards.line(a, model() + " · Android " + Build.VERSION.RELEASE + (sysV != null ? L.t(" · 系统 ") + sysV + L.t(" · 桌面 ") : " · VeraHome ") + version(), 13, false);
        ver.setPadding(0, dp(4), 0, 0);
        devCol.addView(ver);
        devRow.addView(devCol, Blocks.weight(1));
        dev.addView(devRow, Blocks.match());
        content.addView(dev, Blocks.match());
        // 搜索设置（S1）：设备信息下面一条细框的“搜索框”，点了弹出输入框；结果点一下直接跳到那一项
        LinearLayout sbar = new LinearLayout(a);
        sbar.setGravity(Gravity.CENTER_VERTICAL);
        sbar.setPadding(dp(14), dp(10), dp(14), dp(10));
        android.graphics.drawable.GradientDrawable sbg = new android.graphics.drawable.GradientDrawable();
        sbg.setColor(Color.WHITE);
        sbg.setStroke(Math.max(1, Blocks.hairline(a)), Color.BLACK);
        sbg.setCornerRadius(dp(22));
        sbar.setBackground(sbg);
        sbar.addView(new Icons.IconView(a, Icons.Kind.SEARCH), Blocks.lp(dp(22), dp(22)));
        TextView shint = Ui.text(a, "搜索设置：字号、休眠、Wi-Fi、残影…", 15, false);
        shint.setPadding(dp(10), 0, 0, 0);
        sbar.addView(shint, Blocks.weight(1));
        sbar.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { a.settingsSearch(""); } });
        Blocks.fast(sbar);
        LinearLayout.LayoutParams slp = Blocks.match();
        slp.bottomMargin = dp(8);
        content.addView(sbar, slp);
        // 后台在做的事：系统更新 / 安装应用 / 优化应用（方块进度小卡片，没有就不显示）
        content.addView(TaskCards.strip(a), Blocks.match());
        content.addView(quickRow(st), Blocks.match());
        // 阅读：三个大数字
        int done = 0;
        if (a.libOn()) for (Lib.Book b : Lib.all()) if (b.percent >= 100) done++;
        // 和下面“常用”“全部设置”同一种组头（以前这一个是首页那种细字栏目头，同一页两种样子，还高出 13 像素，
        // 把“常用”整组挤到第 2 页、第 1 页底下空了四分之一屏）
        View readHead = Blocks.sectionHead(a, null, "阅读");
        readHead.setTag("grouphead");
        content.addView(readHead, Blocks.match());
        LinearLayout r2 = new LinearLayout(a);
        r2.setBackground(new Blocks.Open(0, Blocks.hairline(a)));
        r2.setPadding(0, dp(8), 0, dp(8));
        View[] stats = { Blocks.stat(a, Stats.shortDuration(Stats.monthMs(a)), "本月阅读", "This month"),
            Blocks.stat(a, String.valueOf(Journal.streak(a)) + " 天", "连续阅读", "Streak"),
            Blocks.stat(a, String.valueOf(Math.max(done, Journal.finishedCount(a))), "读书票", "Tickets") };
        for (int i = 0; i < stats.length; i++) {
            View v = stats[i];
            if (i > 0) {
                LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(Blocks.hairline(a), ViewGroup.LayoutParams.MATCH_PARENT);
                vp.topMargin = dp(8); vp.bottomMargin = dp(8); vp.rightMargin = dp(16);
                r2.addView(Blocks.vrule(a), vp);
            }
            r2.addView(v, Blocks.weight(1));
            v.setClickable(true);
            // 本月阅读 → 使用统计；连续阅读 / 读书票 → 阅读档案（日历、成就、票夹）
            final Class<?> target = i == 0 ? StatsActivity.class : JournalActivity.class;
            final int tabTicket = i == 2 ? -1 : 0;
            v.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) {
                Intent it = new Intent(a, target);
                if (tabTicket != 0) it.putExtra("tab", 3);
                a.startActivity(it); a.overridePendingTransition(0, 0);
            } });
            Blocks.fast(v);
        }
        content.addView(r2, Blocks.match());

        // 常用：两个精选设置页
        LinearLayout quick = Blocks.openGroup(a, null, "常用");
        Blocks.addRow(quick, Blocks.navRow(a, Icons.Kind.SUN_L, "显示与刷新", "刷新方式 · 亮度 · 文字加黑 · 旋转 · 单应用优化",
            new View.OnClickListener() { @Override public void onClick(View v) { backTo = ME; go(S_DISPLAY); } }));
        Blocks.addRow(quick, Blocks.navRow(a, Icons.Kind.LAYOUT, "首页卡片与外观", "首页卡片 · 界面风格 · 字号 / 字重 · 壁纸",
            new View.OnClickListener() { @Override public void onClick(View v) { backTo = ME; go(S_CARDS); } }));
        int vn = Vocab.size(a), vd = Vocab.dueCount(a);
        Blocks.addRow(quick, Blocks.navRow(a, Icons.Kind.BOOK, "生词本", vn == 0 ? "查过的词每天复习" : "共 " + vn + " 个" + (vd > 0 ? " · 今天 " + Math.min(vd, VocabActivity.DAILY) + " 个" : " · 已复习"),
            new View.OnClickListener() { @Override public void onClick(View v) { VocabActivity.open(a); a.overridePendingTransition(0, 0); } }));
        content.addView(quick, Blocks.match());

        // 模式：使用模式（两档分段，点整行就换）+ 简洁模式（开关）
        LinearLayout modes = Blocks.openGroup(a, null, "模式");
        final boolean expert = UiMode.isExpert(a);
        Blocks.SegBar modeSeg = new Blocks.SegBar(a, new String[] { "小白", "资深" }, expert ? 1 : 0, new Blocks.SegBar.Listener() {
            @Override public void onPick(int i) {
                boolean toExpert = i == 1;
                UiMode.setExpert(a, toExpert, !toExpert);
                a.onUiModeChanged();
                UiMode.guide(a, toExpert ? "已切到资深模式：全部高级自定义与单应用微调已开放" : "已切到小白模式：已套用清爽均衡画质与防残影默认设置");
            }
        });
        Blocks.addRow(modes, sized(Blocks.row(a, "使用模式", expert ? "资深 · 全部自定义项都开放" : "小白 · 省心，自动防残影", modeSeg), modeSeg, 168));
        // 简洁模式（精简桌面与设置）：首页隐藏菜单按钮 + 紧凑卡片，设置页折叠进阶工程项
        final boolean simple = Blocks.simpleMode(a);
        final Blocks.Switch simpleSw = new Blocks.Switch(a, simple, new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) {
                prefs.edit().putBoolean(Blocks.SIMPLE_KEY, on).commit();
                invalidate(HOME);
                invalidate(ME);
                invalidate(S_DISPLAY);
                invalidate(S_POWER);
                invalidate(S_STORAGE);
                invalidate(S_CARDS);
                show(ME);
                a.changed();
                UiMode.guide(a, on ? "已开启简洁模式：首页紧凑排布，设置页已收起进阶项" : "已关闭简洁模式：恢复完整桌面与设置项");
            }
        });
        Blocks.addRow(modes, Blocks.row(a, "简洁模式", simple ? "已开 · 紧凑卡片，进阶设置收起" : "关 · 显示完整菜单和全部设置项", simpleSw));
        // 语言（docs/i18n.md）：跟随系统 / 简体中文 / English / 日本語。行标题三种语言都写上，选错了也找得回来
        Blocks.addRow(modes, Blocks.navRow(a, null, LANG_TITLE, L.NAMES[langIndex(a)], new View.OnClickListener() {
            @Override public void onClick(View v) { langDialog(a); }
        }));

        // 全部设置：和经典风格同一套 7 类（HomeActivity.CATS / CAT_ICON / CAT_HINT）
        LinearLayout list = Blocks.openGroup(a, null, "全部设置");
        for (int i = 0; i < HomeActivity.CATS.length; i++) {
            final int t = i;
            Blocks.addRow(list, Blocks.navRow(a, HomeActivity.CAT_ICON[i], HomeActivity.catName(i), HomeActivity.catHint(i),
                new View.OnClickListener() { @Override public void onClick(View v) { openCat(t); } }));
        }
        content.addView(list, Blocks.match());
        // 第二十一轮：“模式”放到最后（很少改）：以前它夹在中间，“全部设置”被挤成三页，第三页只剩“系统”“我的设备”两行
        content.addView(modes, Blocks.match());
        pg.addView(paged(content), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return pg;
    }

    /** 语言那一行的名字：三种语言都写上，选错了也找得回来。 */
    static final String LANG_TITLE = "语言 · Language · 言語";

    static int langIndex(HomeActivity a) {
        String p = L.pref(a);
        for (int i = 0; i < L.CODES.length; i++) if (L.CODES[i].equals(p)) return i;
        return 0;
    }

    /** 选界面语言（方块“我的 › 模式”、经典“系统”里的那一行、设置搜索的结果共用）。 */
    static void langDialog(final HomeActivity a) {
        final int langSel = langIndex(a);
        new VeraDialog.Builder(a).title(LANG_TITLE).items(L.NAMES, new VeraDialog.OnPick() {
            @Override public void onPick(int i) {
                if (i == langSel) return;
                final String code = L.CODES[i];
                // 只重建这一页不够：下拉面板、状态栏和几个常驻服务里已经建好的文字不会跟着变（实测 12-22：切到英文后
                // 面板一半中文一半英文，要重启桌面进程才全变）。所以存好设置后把桌面进程整个重启一次，系统会马上把它拉起来；
                // 这时桌面早已稳定运行，LaunchGuard 不会把这次当成崩溃。重启期间由单独进程里的“正在切换语言…”页
                // （LangSwitchActivity）接住：它先画出来，再结束这个进程，等桌面重新起来后打开桌面。
                final Runnable go = new Runnable() {
                    @Override public void run() {
                        L.set(a, code);   // 设置在这里同步写盘，下面的新进程读得到
                        try { Panel.close(); } catch (Throwable ignored) { }
                        LangSwitchActivity.start(a);
                    }
                };
                // 先用新语言盖上提示，画出来以后才存设置、改系统语言（改系统语言要等所有应用跟着换，老机型上几秒）。
                // 12-25：盖提示之前也不读词条，那两句话直接写在 RestartCover.langWords 里（以前先读，老机型上英文等 1.5 秒、日文 3 秒多才出提示）。
                // 盖不上才退回小提示。
                if (!RestartCover.showLang(a, L.langOf(a, code), go)) {
                    VeraToast.show(a, "正在切换语言…");
                    a.getWindow().getDecorView().postDelayed(go, 600);
                }
            }
        }).selected(langSel).show();
    }

    /** 我的页的快捷设置（#495）：Wi-Fi 开关、整屏刷新、检查更新、问题反馈 / 上传日志。 */
    private View quickRow(Map<String, String> st) {
        LinearLayout r = new LinearLayout(a);
        boolean wifiOn = !"0".equals(st.get("wifi"));
        final String[][] t = { { "Wi-Fi", wifiOn ? "开" : "关" }, { "整屏刷新", "清残影" }, { "检查更新", "系统更新" }, { "问题反馈", "上传日志" } };
        final Icons.Kind[] k = { Icons.Kind.WIFI, Icons.Kind.REFRESH, Icons.Kind.DOWNLOAD, Icons.Kind.UPLOAD };
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout c = new LinearLayout(a);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            c.setPadding(dp(4), dp(16), dp(4), dp(14));
            // 第九轮：图标放进细线圆（和下拉面板的快捷开关同一个样子；Wi-Fi 开着是实心黑圆）
            FrameLayout disc = new FrameLayout(a);
            final Blocks.Ring ring = new Blocks.Ring(a, i == 0 && wifiOn);
            disc.setBackground(ring);
            final Icons.IconView iv = new Icons.IconView(a, k[i]);
            iv.setInverted(i == 0 && wifiOn);
            disc.addView(iv, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
            c.addView(disc, Blocks.lp(dp(54), dp(54)));
            if (i == 0) { meWifiRing = ring; meWifiIcon = iv; }
            TextView name = Ui.text(a, t[i][0], 14, false);
            name.setPadding(0, dp(8), 0, 0);
            name.setGravity(Gravity.CENTER);
            c.addView(name, Blocks.match());
            final TextView val = Ui.text(a, t[i][1], 12, false);
            val.setGravity(Gravity.CENTER);
            c.addView(val, Blocks.match());
            if (i == 0) meWifi = val;
            c.setClickable(true);
            c.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                switch (idx) {
                case 0: {
                    boolean curWifi = !"0".equals(HostLink.status(a).get("wifi"));
                    boolean next = !curWifi;
                    HostLink.cmd("wifi " + (next ? 1 : 0));
                    HostLink.cmd("status");
                    val.setText(L.t(next ? "开" : "关"));
                    ring.on = next; ring.invalidateSelf(); iv.setInverted(next);
                    UiMode.guide(a, next ? "已开启 Wi-Fi" : "已关闭 Wi-Fi（更省电）");
                    break;
                }
                case 1: HostLink.cmd("clear"); UiMode.guide(a, "已执行整屏刷新，残影已清除"); break;
                case 2: a.fullUpdateDialog(); break;
                default: a.feedbackAndLogDialog(); break;
                }
            } });
            Blocks.fast(c);
            r.addView(c, Blocks.weight(1));
        }
        r.setBackground(new Blocks.Open(0, 0));
        return r;
    }
    private Blocks.Ring meWifiRing;
    private Icons.IconView meWifiIcon;

    /** “我的”顶上那行状态：电量 · 存储 · 系统版本（以前是三个框）。 */
    private String devLine(Map<String, String> st) {
        String sysV = SysUpdate.current();
        return "电量 " + (st.get("battery") == null ? "—" : st.get("battery")) + "%  ·  存储已用 " + storageUsed() + "%";   // 版本号上一行已经有了
    }

    /** 设置行右边的控件给一个固定宽度（分段条默认会占满）。 */
    private static LinearLayout sized(LinearLayout row, View control, int dpW) {
        ViewGroup.LayoutParams lp = control.getLayoutParams();
        if (lp != null) { lp.width = Ui.dp(row.getContext(), dpW); control.setLayoutParams(lp); }
        return row;
    }

    private LinearLayout.LayoutParams cell(int i) {
        LinearLayout.LayoutParams p = Blocks.weight(1);
        if (i > 0) p.leftMargin = dp(8);
        return p;
    }

    /** 电量与 Wi-Fi 每次进“我的”都可能变：只改对应那一格的字。 */
    private void refreshMe() {
        if (meBattery == null && meWifi == null) return;
        Map<String, String> st = HostLink.status(a);
        if (meBattery != null) {
            String s = L.t(devLine(st));   // 走查 12-23：这里以前直接写原文，英文界面每次进“我的”都把译好的这一行写回中文
            if (!s.contentEquals(meBattery.getText())) meBattery.setText(s);
        }
        if (meWifi != null) {
            boolean on = !"0".equals(st.get("wifi"));
            String w = L.t(on ? "开" : "关");
            if (!w.contentEquals(meWifi.getText())) meWifi.setText(w);
            if (meWifiRing != null && meWifiRing.on != on) { meWifiRing.on = on; meWifiRing.invalidateSelf(); meWifiIcon.setInverted(on); }
        }
    }

    String model() {
        String m = null;
        try { m = new java.io.BufferedReader(new java.io.FileReader("/dev/kfb/model")).readLine(); } catch (Throwable ignored) { }
        return m != null && m.trim().length() > 0 ? m.trim() : Build.MODEL;
    }

    String version() {
        try { return String.valueOf(a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionCode); } catch (Throwable t) { return "?"; }  // 写内部版本号（263）：versionName 一直是 2.0.46，被当成桌面没更新（#219）
    }

    String buildDate() {
        try { return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date(a.getPackageManager().getPackageInfo(a.getPackageName(), 0).lastUpdateTime)); }
        catch (Throwable t) { return "?"; }
    }

    static int storageUsed() {
        try {
            android.os.StatFs s = new android.os.StatFs("/data/media/0");
            long total = s.getTotalBytes(), free = s.getAvailableBytes();
            return total <= 0 ? 0 : (int) ((total - free) * 100 / total);
        } catch (Throwable t) { return 0; }
    }
}
