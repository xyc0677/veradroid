package com.veradroid.home;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 方块风格“我的”下面的设置页：用步进器“‹ 值 ›”和方块级别条，不用滑条；每页几个黑底标题分组。
 * 这里只放最常用的几项，偏好键和宿主设置键都是现有的（KFB_SMOOTH / KFB_FLASH / KFB_CONTRAST / KFB_INVERT /
 * RETURN_MODE / TIME_12_24、light / warmth / sleeptime 命令）；其余的从每页最下面“更多…”进经典设置的对应分类，一项不少。
 */
final class BlocksSettings {
    private final BlocksHome h;
    private final HomeActivity a;
    private final SharedPreferences prefs;

    static final String[] SMOOTH_L = { "自定义", "快速", "均衡", "高清", "极速" };
    static final String[] FLASH_L = { "关闭（不自动全刷）", "每页", "3 页", "6 页", "8 页", "10 页", "20 页", "50 页", "100 页" };
    static final String[] FLASH_V = { "0", "1", "3", "6", "8", "10", "20", "50", "100" };
    static final String[] CONTRAST_L = { "1.0 柔和", "1.3 标准", "1.6 较黑", "1.9 很黑", "2.2 最黑" };
    static final String[] CONTRAST_V = { "1.0", "1.3", "1.6", "1.9", "2.2" };
    static final String[] SLEEP_L = { "5 分钟", "10 分钟", "30 分钟", "1 小时" };
    static final int[] SLEEP_S = { 300, 600, 1800, 3600 };
    static final String[] RETURN_L = { "挂起", "关闭" };
    static final String[] RETURN_V = { "freeze", "off" };
    static final String[] TIME_L = { "跟随 Kindle", "24 小时", "12 小时" };
    static final String[] TIME_V = { "auto", "24", "12" };
    static final String[] ANIM_L = { "关", "自动前后页", "单手模式", "跟随手势", "右→左", "左→右", "下→上", "上→下" };
    static final String[] ANIM_V = { "0", "6", "7", "1", "2", "3", "4", "5" };
    static final String[] ROTATE_L = { "竖屏 0°", "横屏 90°（充电口在右）", "倒竖 180°", "横屏 270°（充电口在左）" };
    static final String[] ROTATE_V = { "0", "90", "180", "270" };
    static final String[] HZ_L = { "30 Hz 省电", "60 Hz 跟手" };
    static final String[] HZ_V = { "30", "60" };
    static final String[] DNS_L = { "自动（路由器）", "阿里 223", "腾讯 119", "Google 8.8" };
    static final String[] DNS_V = { "auto", "aliyun", "tencent", "google" };
    static final String[] FONT_L = { "小", "标准", "大", "特大" };
    static final float[] FONT_S = { AppFont.VALUES[1], AppFont.VALUES[2], AppFont.VALUES[3], AppFont.VALUES[4] };
    private int pendingSmooth = -1;
    private long pendingSmoothAt = 0;

    BlocksSettings(BlocksHome home) { h = home; a = home.a; prefs = home.prefs; }

    private int dp(int v) { return Ui.dp(a, v); }

    static final String[] CAT_EN = { "Wi-Fi & Bluetooth", "Display & refresh", "Gestures", "Apps & home", "Transfer", "Device & update", "About" };

    String sig(int key) {
        if (BlocksHome.isCat(key)) {
            int t = key - BlocksHome.S_CATS - 1;
            // “关于”页显示可用内存：每分钟算新的一次；其余按设置文件 + 偏好（和经典设置页同一个签名）
            return a.settingsSig() + (t == HomeActivity.CAT_ABOUT_ ? "|" + System.currentTimeMillis() / 60000 : "");
        }
        Map<String, String> st = HostLink.kv(HostLink.CTL + "status");
        String cfg = new java.util.TreeMap<String, String>(HostLink.kv(HostLink.KFB + "settings")).toString();
        String em = (UiMode.isExpert(a) ? "E" : "S") + (Blocks.simpleMode(a) ? "1|" : "0|");
        switch (key) {
        case BlocksHome.S_DISPLAY: {
            String ps = (pendingSmooth >= 0 && android.os.SystemClock.uptimeMillis() - pendingSmoothAt <= 3000L) ? "|ps=" + pendingSmooth : "";
            return em + cfg + ps + prefs.getString("quick", "") + prefs.getString("panelname", "") + AppFont.user(a) + st.get("light") + st.get("warmth") + st.get("lightmax") + st.get("haslight") + st.get("haswarmth") + st.get("hascolor") + Blocks.on(a);
        }
        case BlocksHome.S_POWER: return em + cfg + st.get("sleep") + prefs.getBoolean("clock12", false) + "|" + prefs.getInt(Cleaner.LIMIT_KEY, Cleaner.defaultLimit()) + "|" + SysUpdate.channel() + "|" + java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_YEAR);
        case BlocksHome.S_STORAGE: return em + cfg + "|" + st.get("wifi") + "|" + st.get("lanip") + "|" + st.get("ip") + "|" + Transfer.get(a).running() + "|" + AdbWifi.on() + "|" + BlocksHome.storageUsed();
        case BlocksHome.S_CARDS: return em + prefs.getString(BlocksCards.KEY, BlocksCards.DEFAULT) + "|" + prefs.getString("blk_quick", "") + "|" + prefs.getString("wx_city", "") + "|" + prefs.getString("blk_readers", "") + "|" + prefs.getString("quick", "") + "|" + prefs.getString("panelname", "") + "|" + Blocks.anim(a) + "|d" + Blocks.density(a) + "|" + a.appsVersion();
        default: return em + SysUpdate.channel();
        }
    }

    View build(int key) {
        if (BlocksHome.isCat(key)) {
            int t = key - BlocksHome.S_CATS - 1;
            return shell(t < 0 ? "All settings" : CAT_EN[t], HomeActivity.catName(t), (LinearLayout) a.blocksCategory(t));
        }
        switch (key) {
        case BlocksHome.S_DISPLAY: return display();
        case BlocksHome.S_POWER: return power();
        case BlocksHome.S_STORAGE: return storage();
        case BlocksHome.S_CARDS: return cards();
        default: return about();
        }
    }

    /** 设置页的外壳：标题区（右边一个返回方块）+ 可以翻页的内容。 */
    private LinearLayout shell(String en, String zh, LinearLayout content) {
        LinearLayout pg = new LinearLayout(a);
        pg.setOrientation(LinearLayout.VERTICAL);
        pg.addView(Blocks.pageHead(a, en, zh, Blocks.squareButton(a, Icons.Kind.BACK, new View.OnClickListener() {
            @Override public void onClick(View v) { h.back(); }
        })));
        pg.addView(h.paged(content), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return pg;
    }

    private LinearLayout content() {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(16), 0, dp(16), dp(8));
        return l;
    }

    /** 一个分组：黑底标题条（支持反白矢量图标）+ 外框，里面的行用细线隔开；打 split 标让 PageScrollView 按行连续铺满每页不留大段空洞。 */
    private LinearLayout group(LinearLayout content, String title) {
        return group(content, null, title);
    }

    private LinearLayout group(LinearLayout content, Icons.Kind icon, String title) {
        LinearLayout g = new LinearLayout(a);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setTag("split");
        g.setBackground(Blocks.frame(a));
        int st = Blocks.stroke(a), sh = Blocks.shade(a);
        g.setPadding(st, st, st + sh, st + sh);
        g.addView(Blocks.header(a, icon, title));
        content.addView(g, Blocks.gap(a, content.getChildCount() == 0 ? 4 : 10));
        return g;
    }

    private LinearLayout segRow(String title, String hint, String[] labels, int sel, Blocks.SegBar.Listener l) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(dp(12), dp(8), dp(10), dp(10));
        r.addView(Ui.text(a, title, 16, true));
        if (hint != null && hint.length() > 0) {
            TextView h = Ui.text(a, hint, 12, false);
            h.setPadding(0, dp(2), 0, dp(6));
            r.addView(h);
        }
        Blocks.SegBar bar = new Blocks.SegBar(a, labels, sel, l);
        r.addView(bar, Blocks.match());
        Blocks.wholeRow(r, bar);   // 只有两档（关 / 开）时点整行就换另一档（#138）
        return r;
    }

    private void add(LinearLayout g, View row) {
        if (g.getChildCount() > 1) g.addView(Blocks.hair(a));
        g.addView(row, Blocks.match());
    }

    /** 标签在左、宽控件（级别条 / 分段）占满右边的一行。 */
    private LinearLayout wideRow(String zh, String en, View control) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(12), dp(8), dp(10), dp(8));
        r.setMinimumHeight(dp(60));
        LinearLayout left = new LinearLayout(a);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(Ui.text(a, zh, 17, true));
        left.addView(Blocks.cap(a, en));
        r.addView(left, Blocks.lp(dp(104), ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(control, Blocks.weight(1));
        return r;
    }

    private static int idx(String[] vals, String cur, int def) {
        for (int i = 0; i < vals.length; i++) if (vals[i].equals(cur)) return i;
        return def;
    }

    private void host(String kv) { if (!HostLink.settings(kv + "\n")) VeraToast.show(a, "保存失败"); }

    private View toggle(boolean on, Icons.Toggle.Listener l) { return new Blocks.Switch(a, on, l); }

    /** 简洁模式下将次要/工程项收纳进可展开的「进阶设置」容器，保持主设置页清爽。 */
    private void addCollapsibleAdvanced(LinearLayout parent, final String title, final LinearLayout advBody) {
        final boolean[] open = { false };
        advBody.setVisibility(View.GONE);
        // ▸ ▾ 方块风格的粗体字里没有，会显示成方框：用文字
        final TextView hdr = Ui.text(a, title + "  展开 ›", 15, true);
        hdr.setPadding(dp(12), dp(12), dp(12), dp(12));
        hdr.setBackground(Blocks.frame(a));
        hdr.setClickable(true);
        hdr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                open[0] = !open[0];
                hdr.setText(title + (open[0] ? "  收起" : "  展开 ›"));
                advBody.setVisibility(open[0] ? View.VISIBLE : View.GONE);
                a.changed();
            }
        });
        Blocks.fast(hdr);
        parent.addView(hdr, Blocks.gap(a, 14));
        parent.addView(advBody, Blocks.match());
    }

    static void applyRotation(android.content.Context c, String val) {
        int deg = 0;
        try { deg = Integer.parseInt(val); } catch (Throwable ignored) { }
        if (deg != 0 && deg != 90 && deg != 180 && deg != 270) deg = 0;
        try {
            android.provider.Settings.System.putInt(c.getContentResolver(), android.provider.Settings.System.ACCELEROMETER_ROTATION, 0);
            android.provider.Settings.System.putInt(c.getContentResolver(), android.provider.Settings.System.USER_ROTATION, 0);
        } catch (Throwable ignored) { }
        HostLink.cmd("rotate " + deg);
    }

    // ------------------------------------------------------------------ 显示与刷新

    private View display() {
        LinearLayout c = content();
        final Map<String, String> st = HostLink.kv(HostLink.CTL + "status");
        final Map<String, String> cfg = HostLink.kv(HostLink.KFB + "settings");
        int max = HostLink.num(st, "lightmax", 24);
        int segs = Math.max(1, Math.min(24, max));
        if (HostLink.num(st, "haslight", 1) == 1) {
            LinearLayout g = group(c, Icons.Kind.SUN_L, "屏幕光");
            Blocks.BlockBar cool = new Blocks.BlockBar(a, segs);
            cool.showValue();
            cool.setMax(max);
            cool.setValue(HostLink.num(st, "light", 0));
            cool.setListener(new Blocks.BlockBar.Listener() { @Override public void onCommit(int v) { HostLink.cmd("light " + v); } });
            add(g, wideRow("亮度", "Front light", cool));
            if (HostLink.num(st, "haswarmth", 0) == 1) {
                Blocks.BlockBar warm = new Blocks.BlockBar(a, segs);
                warm.showValue();
                warm.setMax(max);
                warm.setValue(HostLink.num(st, "warmth", 0));
                warm.setListener(new Blocks.BlockBar.Listener() { @Override public void onCommit(int v) { HostLink.cmd("warmth " + v); } });
                add(g, wideRow("暖光", "Warm light", warm));
            }
        }
        final boolean expert = UiMode.isExpert(a);
        LinearLayout g = group(c, Icons.Kind.EYE, "电子墨水中心 · 开箱即用");
        int sm = Math.max(0, Math.min(4, HostLink.num(cfg, "KFB_SMOOTH", 2)));
        if (pendingSmooth >= 0) {
            if (sm == pendingSmooth || android.os.SystemClock.uptimeMillis() - pendingSmoothAt > 3000L) pendingSmooth = -1;
            else sm = pendingSmooth;
        }
        LinearLayout smRow = new LinearLayout(a);
        smRow.setOrientation(LinearLayout.VERTICAL);
        smRow.setPadding(dp(12), dp(8), dp(10), dp(10));
        smRow.addView(Ui.text(a, "一键刷新模式（全局立即生效）", 17, true));
        final String[] booxNames = { "高清阅读", "日常均衡", "快速滑屏", "极速 A2" };   // 和设置页同名：3 高清 / 2 均衡 / 1 快速 / 4 极速（A2）
        final int[] booxMap = { 3, 2, 1, 4 };
        final String[] booxDesc = {
            "【高清阅读 · 类似文石普通模式】16 级灰度最锐利，字迹如纸、几乎无残影；适合纯文字书、PDF 与论文。",
            "【漫画 / 图文均衡 · 类似文石快速模式】清晰与流畅兼顾、翻页快且自动清残影；漫画、图文与微信读书首选（推荐）。",
            "【快速滑屏 · 类似文石极速模式】DU 快刷，列表拖动和刷网页跟手，停手后自动补刷清晰文字。",
            "【极速 A2 · 类似文石 X 模式】A2 最高帧率刷新，适合高频滑动与动态页面，停手自动清残影。"
        };
        int booxSel = -1;
        for (int bi = 0; bi < booxMap.length; bi++) if (booxMap[bi] == sm) { booxSel = bi; break; }
        final TextView descView = Ui.text(a, booxSel >= 0 ? booxDesc[booxSel] : "【自定义刷新】当前为专家自定义底层参数，点下方任一档位可切换为开箱即用预设。", 13, false);
        descView.setPadding(0, dp(4), 0, dp(8));
        smRow.addView(descView);
        smRow.addView(new Blocks.SegBar(a, booxNames, booxSel, new Blocks.SegBar.Listener() {
            @Override public void onPick(int i) {
                int m = booxMap[i];
                pendingSmooth = m;
                pendingSmoothAt = android.os.SystemClock.uptimeMillis();
                descView.setText(booxDesc[i]);
                host("KFB_SMOOTH=" + m);
                VeraToast.show(a, "已切换：" + booxNames[i] + "（全局立即生效）");
                UiMode.guide(a, booxDesc[i]);
            }
        }), Blocks.match());
        add(g, smRow);
        add(g, segRow("文字加黑（对比度）", "点一下直选，让淡灰字变浓黑更像纸书",
            new String[] { "柔和", "标准", "偏黑", "浓黑", "超黑" },
            idx(CONTRAST_V, cfg.get("KFB_CONTRAST"), 1), new Blocks.SegBar.Listener() {
                @Override public void onPick(int i) { host("KFB_CONTRAST=" + CONTRAST_V[i]); VeraToast.show(a, "已生效：文字加黑 → " + CONTRAST_L[i]); }
            }));
        add(g, segRow("页面去灰底（漂白）", "把网页或书籍的淡灰/米黄底色漂白成纯白",
            new String[] { "关闭", "轻度", "中度", "强力" },
            idx(Panel.LIGHTF_V, cfg.get("KFB_LIGHTF"), 0), new Blocks.SegBar.Listener() {
                @Override public void onPick(int i) { host("KFB_LIGHTF=" + Panel.LIGHTF_V[i]); VeraToast.show(a, "已生效：去灰底 → " + Panel.LIGHTF_L[i]); }
            }));
        final String[] qFlashL = { "关", "3 页", "6 页", "8 页", "10 页", "20 页" };
        final String[] qFlashV = { "0", "3", "6", "8", "10", "20" };
        add(g, segRow("自动全刷防残影", "每翻几页自动全屏闪刷彻底清残影",
            qFlashL, idx(qFlashV, cfg.get("KFB_FLASH"), 3), new Blocks.SegBar.Listener() {
                @Override public void onPick(int i) { host("KFB_FLASH=" + qFlashV[i]); VeraToast.show(a, "已生效：自动全刷 → " + qFlashL[i]); }
            }));
        if (!"0".equals(HostLink.status(a).get("hasanim"))) {
            boolean animExp = HostLink.animExperimental(a);
            add(g, Blocks.row(a, animExp ? "阅读翻页动画（实验）" : "阅读翻页动画", "仅看书时生效，设置页绝不触发（点中间可直选）", new Blocks.Stepper(a, ANIM_L, idx(ANIM_V, cfg.get("KFB_ANIM_MODE"), 0), new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) {
                    String kv = "KFB_ANIM_MODE=" + ANIM_V[i];
                    if (!"0".equals(ANIM_V[i]) && "0".equals(cfg.get("KFB_SWIPE"))) kv += "\nKFB_SWIPE=2";
                    host(kv);
                    VeraToast.show(a, "已生效：阅读翻页动画 → " + ANIM_L[i]);
                } })));
        }
        if (cfg.containsKey("KFB_IMG")) {
            add(g, Blocks.row(a, "漫画 / 图片二次清晰刷新", "翻页后对漫画/插图补刷 16 级灰度，关闭可减少二次闪烁", toggle(HostLink.num(cfg, "KFB_IMG", 0) > 0, new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) { host("KFB_SMOOTH=0\nKFB_IMG=" + (on ? 25 : 0)); VeraToast.show(a, on ? "已开启漫画/图片二次清晰刷新" : "已关闭漫画/图片二次清晰刷新"); } })));
        }
        if (cfg.containsKey("KFB_DITHER")) {
            final String[] dithL = { "关", "开" };   // 显示桥只有开关：以前三个算法名都是同一种效果，名字还和设置页对调
            final String[] dithV = { "0", "3" };
            add(g, segRow("漫画网点抖动", "漫画 / 插图用细密网点模拟更多灰阶（推荐开）",
                dithL, "0".equals(cfg.get("KFB_DITHER")) ? 0 : 1, new Blocks.SegBar.Listener() {
                    @Override public void onPick(int i) { host("KFB_DITHER=" + dithV[i]); VeraToast.show(a, "已生效：漫画网点抖动 → " + dithL[i]); }
                }));
        }
        if (HostLink.num(st, "hascolor", 0) == 1) {
            final String[] colorL = { "黑白", "标准彩色", "鲜艳彩色" };
            final String[] colorV = { "0", "1", "2" };
            add(g, Blocks.row(a, "彩色显示", "Colorsoft 彩色屏显示（纯看文字可切黑白提速）", new Blocks.Stepper(a, colorL, idx(colorV, cfg.get("KFB_COLOR"), 1), new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) { host("KFB_COLOR=" + colorV[i]); VeraToast.show(a, "已生效：彩色显示 → " + colorL[i]); } })));
        }
        add(g, Blocks.row(a, "反色（夜间模式）", "黑底白字显示，夜晚关灯阅读更护眼", toggle("1".equals(cfg.get("KFB_INVERT")), new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { host("KFB_INVERT=" + (on ? 1 : 0)); VeraToast.show(a, on ? "已开启夜间反色" : "已关闭夜间反色"); } })));
        add(g, Blocks.row(a, "立即整屏去残影", "手动全屏黑白闪刷一次，立刻清除所有残影", Blocks.button(a, "去残影", false, new View.OnClickListener() {
            @Override public void onClick(View v) { HostLink.cmd("clear"); VeraToast.show(a, "已执行整屏刷新"); } })));
        if ("1".equals(cfg.get("STYLUS_HW"))) {
            add(g, Blocks.row(a, "手写笔极速直绘墨迹", "KS3 / KSC 专属：<12ms 底层跟手笔迹，抬笔自动补刷清晰矢量线条", toggle(!"0".equals(cfg.get("KFB_STYLUS_INK")), new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) {
                    host("KFB_STYLUS_INK=" + (on ? 1 : 0));
                    VeraToast.show(a, on ? "已开启手写笔极速直绘墨迹" : "已关闭手写笔极速直绘墨迹");
                } })));
        }

        LinearLayout fg = group(c, Icons.Kind.FONT, "字体、字号与单应用优化");
        // 系统字体 / 字体商店：经典风格的“显示与刷新”里一直有，方块风格 1.07 起这页没有入口（12-09 两台 0.9.76 机内反馈：“方块风格里显示选项没有字体调节”）
        add(fg, Blocks.navRow(a, "系统字体", "当前：" + Store.prefs(a, "home").getString("system_font_name", "系统默认") + " · 桌面、设置、阅读器一起换", new View.OnClickListener() {
            @Override public void onClick(View v) { a.fontDialog(); } }));
        add(fg, Blocks.navRow(a, "字体商店", "下载大家分享的字体，或用 Kindle fonts 文件夹里的字体", new View.OnClickListener() {
            @Override public void onClick(View v) { FontStoreActivity.open(a); } }));
        float fs = AppFont.user(a);
        int fi = 0;
        for (int i = 0; i < FONT_S.length; i++) if (Math.abs(FONT_S[i] - fs) < Math.abs(FONT_S[fi] - fs)) fi = i;
        add(fg, segRow("应用字号", "一键调节阅读器与软件文字大小（界面字号见「桌面与外观」）", FONT_L, fi, new Blocks.SegBar.Listener() {
            @Override public void onPick(int i) { AppFont.setUser(a, FONT_S[i]); VeraToast.show(a, "已生效：应用字号 → " + FONT_L[i]); } }));
        add(fg, Blocks.navRow(a, "单应用独立优化", "想单独给某款 App 调刷新或字号点这里（不设则跟全局走）", new View.OnClickListener() {
            @Override public void onClick(View v) { appDisplayPicker(); } }));

        LinearLayout hw = group(c, Icons.Kind.REFRESH, "屏幕方向");
        final int[] curRot = { idx(ROTATE_V, cfg.get("KFB_ROTATE"), 0) };
        final Blocks.Stepper[] rotStep = new Blocks.Stepper[1];
        final Runnable[] doPickRot = new Runnable[1];
        final int[] pendingRot = { 0 };
        doPickRot[0] = new Runnable() {
            @Override public void run() {
                final int target = pendingRot[0];
                String val = ROTATE_V[target];
                int curDeg = Integer.parseInt(ROTATE_V[curRot[0]]);
                int newDeg = Integer.parseInt(val);
                if (newDeg % 180 != curDeg % 180) {
                    android.app.Dialog dlg = new VeraDialog.Builder(a)
                        .title("切换屏幕方向")
                        .message("切换为「" + ROTATE_L[target] + "」将重启 Android，后台未保存的内容会丢失。确定继续吗？")
                        .negative("取消", new Runnable() { @Override public void run() { rotStep[0].set(curRot[0]); } })
                        .positive("确认切换", new Runnable() { @Override public void run() {
                            curRot[0] = target;
                            applyRotation(a, ROTATE_V[target]);
                        } }).show();
                    if (dlg != null) dlg.setOnCancelListener(new android.content.DialogInterface.OnCancelListener() {
                        @Override public void onCancel(android.content.DialogInterface d) { rotStep[0].set(curRot[0]); }
                    });
                    else rotStep[0].set(curRot[0]);
                } else {
                    curRot[0] = target;
                    applyRotation(a, val);
                    VeraToast.show(a, "已切换为" + ROTATE_L[target]);
                }
            }
        };
        rotStep[0] = new Blocks.Stepper(a, ROTATE_L, curRot[0], new Blocks.Stepper.Listener() {
            @Override public void onStep(final int i) { pendingRot[0] = i; doPickRot[0].run(); }
        }).wrap();
        rotStep[0].onValueTap(new View.OnClickListener() {
            @Override public void onClick(View v) {
                new VeraDialog.Builder(a).title("屏幕旋转").items(ROTATE_L, new VeraDialog.OnPick() {
                    @Override public void onPick(int which) {
                        if (which == curRot[0]) return;
                        rotStep[0].set(which);
                        pendingRot[0] = which;
                        doPickRot[0].run();
                    }
                }).selected(curRot[0]).negative("取消", null).show();
            }
        });
        add(hw, Blocks.row(a, "屏幕旋转", "支持四向旋转（点中间值可直选）", rotStep[0]));
        if ("1".equals(cfg.get("ACCEL_HW"))) {
            add(hw, Blocks.row(a, "重力自动翻转（0°↔180°）", "左右手翻转自动倒屏，实体翻页键同步对调", toggle(!"0".equals(cfg.get("KFB_AUTO_ROTATE")), new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) {
                    host("KFB_AUTO_ROTATE=" + (on ? "1" : "0"));
                    VeraToast.show(a, on ? "已开启重力自动翻转" : "已关闭重力自动翻转");
                }
            })));
        }
        if ("1".equals(cfg.get("PAGE_KEYS_HW"))) {
            add(hw, Blocks.row(a, "翻转实体翻页键", "对调上下实体翻页键（立即生效）", toggle("1".equals(cfg.get("PAGE_KEYS_SWAP")), new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) {
                    host("PAGE_KEYS_SWAP=" + (on ? "1" : "0"));
                    VeraToast.show(a, on ? "已翻转实体翻页键" : "已恢复默认翻页键");
                }
            })));
        }

        // 所有底层/专业微调项统一折叠进「专业进阶调节」，默认不打扰日常使用
        LinearLayout advDisp = new LinearLayout(a);
        advDisp.setOrientation(LinearLayout.VERTICAL);
        LinearLayout gAdv = group(advDisp, Icons.Kind.SLIDERS, "专业进阶调节");
        add(gAdv, Blocks.row(a, "细字加深", "把很淡的细笔画额外加黑（可能略增锯齿）", toggle("1".equals(cfg.get("KFB_DARKEN")), new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { host("KFB_DARKEN=" + (on ? 1 : 0)); VeraToast.show(a, on ? "已开启细字加深" : "已关闭细字加深"); } })));
        add(gAdv, Blocks.row(a, "切软件时整屏清残影", "切换前台软件时首屏整屏闪刷一次", toggle("1".equals(cfg.get("KFB_NEWWIN")), new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { host("KFB_NEWWIN=" + (on ? 1 : 0)); VeraToast.show(a, on ? "已开启切软件整屏清残影" : "已关闭切软件整屏清残影"); } })));
        if (expert) {
            add(gAdv, Blocks.row(a, "界面刷新节奏", "30 Hz 省电，60 Hz 更跟手（重启生效）", new Blocks.Stepper(a, HZ_L, idx(HZ_V, cfg.get("KFB_HZ"), 0), new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) { host("KFB_HZ=" + HZ_V[i]); VeraToast.show(a, "已设刷新节奏 → " + HZ_L[i] + "（重启生效）"); } })));
            if ("1".equals(cfg.get("WEBVIEW_ALT_OK"))) {
                add(gAdv, Blocks.navRow(a, "实验性网页内核（Chromium 119）", "支持现代网页，会多占内存，点此下载或切换", new View.OnClickListener() {
                    @Override public void onClick(View v) { HostSettingsActivity.open(a, "webview"); } }));
            }
        }
        addCollapsibleAdvanced(c, expert ? "专业进阶调节（细字加深 / 60Hz / 网页内核）" : "专业进阶调节（细字加深 / 切软件清残影）", advDisp);
        return shell("E-Ink Center", "显示与刷新", c);
    }

    // ------------------------------------------------------------------ 电源、输入与系统

    private View power() {
        LinearLayout c = content();
        final boolean expert = UiMode.isExpert(a);
        Map<String, String> st = HostLink.kv(HostLink.CTL + "status");
        Map<String, String> cfg = HostLink.kv(HostLink.KFB + "settings");
        LinearLayout g = group(c, Icons.Kind.POWER, "电源与返回");
        if (HostLink.num(st, "hassleeptime", 1) == 1) {
            int sl = HostLink.num(st, "sleep", 600), bi = 1;
            for (int i = 0; i < SLEEP_S.length; i++) if (Math.abs(SLEEP_S[i] - sl) < Math.abs(SLEEP_S[bi] - sl)) bi = i;
            add(g, segRow("自动休眠", "静置后自动锁屏省电（点一下直选）", SLEEP_L, bi, new Blocks.SegBar.Listener() {
                @Override public void onPick(int i) {
                    HostLink.cmd("sleeptime " + SLEEP_S[i]);
                    VeraToast.show(a, "已生效：自动休眠 → " + SLEEP_L[i]);
                    UiMode.guide(a, "自动休眠已设为 " + SLEEP_L[i] + "：不操作屏幕后自动休眠省电");
                } }));
        }
        add(g, segRow("回到 Kindle", "切回原系统时挂起或关闭安卓", RETURN_L, idx(RETURN_V, cfg.get("RETURN_MODE"), 0), new Blocks.SegBar.Listener() {
            @Override public void onPick(int i) {
                host("RETURN_MODE=" + RETURN_V[i]);
                VeraToast.show(a, "已生效：回到 Kindle → " + RETURN_L[i]);
                UiMode.guide(a, UiMode.keyEffect("RETURN_MODE", RETURN_V[i], RETURN_L[i]));
            } }));
        if ("1".equals(st.get("hasdirectboot"))) {
            final boolean dbOn = "1".equals(st.get("directboot"));
            final Blocks.Switch[] dbSw = new Blocks.Switch[1];
            dbSw[0] = new Blocks.Switch(a, dbOn, new Icons.Toggle.Listener() {
                @Override public void onToggle(final boolean on) {
                    if (on) {
                        android.app.Dialog dlg = new VeraDialog.Builder(a)
                            .title("开启开机直启 VeraDroid？")
                            .message("开机时直接跳过亚马逊书库进入 VeraDroid，省下 80-130 MB 内存。\n\n"
                                + "三层防变砖保护（不改原生分区与引导）：\n"
                                + "1. 随时可在本页关闭恢复原生开机\n"
                                + "2. 点「下次重启进原生 Kindle」单次回到原系统\n"
                                + "3. 若连续 2 次未能完成开机，将自动关闭直启并回到原生 Kindle")
                            .negative("取消", new Runnable() { @Override public void run() { dbSw[0].set(false); } })
                            .positive("确认开启", new Runnable() { @Override public void run() {
                                HostLink.cmd("directboot on");
                                UiMode.guide(a, "已开启开机直启 VeraDroid（下次重启生效）");
                                dbSw[0].postDelayed(new Runnable() { @Override public void run() { if (!a.isFinishing()) a.reloadBlocks(BlocksHome.S_POWER); } }, 600);
                            } }).show();
                        if (dlg != null) dlg.setOnCancelListener(new android.content.DialogInterface.OnCancelListener() {
                            @Override public void onCancel(android.content.DialogInterface d) { dbSw[0].set(false); }
                        });
                    } else {
                        HostLink.cmd("directboot off");
                        UiMode.guide(a, "已关闭开机直启，下次重启恢复原生 Kindle");
                        dbSw[0].postDelayed(new Runnable() { @Override public void run() { if (!a.isFinishing()) a.reloadBlocks(BlocksHome.S_POWER); } }, 600);
                    }
                }
            });
            add(g, Blocks.row(a, "开机直启 VeraDroid", "重启后跳过亚马逊书库直接进入 VeraDroid（三层防变砖保护）", dbSw[0]));
            if (dbOn) {
                add(g, Blocks.row(a, "下次重启进原生 Kindle", "仅下一次重启回到原生书库，不关闭开机直启", Blocks.button(a, "设一次", false, new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        HostLink.cmd("directboot kindle-once");
                        UiMode.guide(a, "已设置：下次重启将进入原生 Kindle");
                    }
                })));
            }
        } else {
            // 不支持时也显示这一行并说明原因：以前直接不显示，用户以为找错了菜单（#105，PW5 2.10.68）
            add(g, Blocks.row(a, "开机直启 VeraDroid", "暂不可用：" + ("noframework".equals(st.get("directbootwhy")) ? "这台 Kindle 缺原生界面的启动配置" : "noscript".equals(st.get("directbootwhy")) ? "缺开机直启脚本，先“检查更新”更新一次" : "所需工具没有执行权限，先更新一次系统"), null));
        }
        LinearLayout btns = new LinearLayout(a);
        btns.setPadding(dp(10), dp(10), dp(10), dp(10));
        btns.addView(Blocks.button(a, "回 Kindle", false, new View.OnClickListener() { @Override public void onClick(View v) { HostLink.cmd("exit"); } }), Blocks.weight(1));
        View s1 = new View(a); btns.addView(s1, Blocks.lp(dp(8), 1));
        btns.addView(Blocks.button(a, "重启系统", false, new View.OnClickListener() { @Override public void onClick(View v) { a.confirmRestart(); } }), Blocks.weight(1));
        View s2 = new View(a); btns.addView(s2, Blocks.lp(dp(8), 1));
        // 和“回 Kindle”“重启系统”一样描边：实心黑底在这套界面里表示“当前选中”，关机这种操作不该像是已经选上了
        btns.addView(Blocks.button(a, "关机…", false, new View.OnClickListener() { @Override public void onClick(View v) { a.powerMenu(); } }), Blocks.weight(1));
        add(g, btns);
        LinearLayout tools = new LinearLayout(a);
        tools.setPadding(dp(10), dp(10), dp(10), dp(10));
        tools.addView(Blocks.button(a, "切换应用", false, new View.OnClickListener() { @Override public void onClick(View v) {
            a.startActivity(new Intent(a, SwitcherActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)); a.overridePendingTransition(0, 0); } }), Blocks.weight(1));
        View s3 = new View(a); tools.addView(s3, Blocks.lp(dp(8), 1));
        final TextView clean = Blocks.button(a, "清理后台", false, null);
        clean.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            if (!clean.isEnabled()) return;
            clean.setEnabled(false);
            clean.setText("清理中…");
            Cleaner.run(a, null, new Cleaner.Done() { @Override public void done(int stopped, long freedMb) {
                if (a.isFinishing()) return;
                clean.setEnabled(true);
                String msg = stopped == 0 ? "没有后台应用" : "已清理 " + stopped + " 个 · 约 " + freedMb + " MB";
                clean.setText(msg);
                UiMode.guide(a, stopped == 0 ? "当前没有多余后台应用" : "已释放 " + freedMb + " MB 内存，系统更流畅");
            } });
        } });
        tools.addView(clean, Blocks.weight(1));
        add(g, tools);
        final boolean simple = Blocks.simpleMode(a);
        LinearLayout advPow = simple ? new LinearLayout(a) : null;
        if (advPow != null) advPow.setOrientation(LinearLayout.VERTICAL);
        LinearLayout gAdv = simple ? group(advPow, Icons.Kind.LOCK, "后台、安全与维护") : g;
        if (expert) {
            LinearLayout bk = new LinearLayout(a);
            bk.setOrientation(LinearLayout.VERTICAL);
            bk.addView(segRow("后台保留应用", "超出上限的后台应用自动停掉省内存（长按设为常驻的除外）", Cleaner.LIMIT_L,
                Math.max(0, Math.min(4, prefs.getInt(Cleaner.LIMIT_KEY, Cleaner.defaultLimit()))), new Blocks.SegBar.Listener() {
                    @Override public void onPick(int i) {
                        prefs.edit().putInt(Cleaner.LIMIT_KEY, i).apply();
                        VeraToast.show(a, "已生效：后台保留 → " + Cleaner.LIMIT_L[i]);
                        UiMode.guide(a, "后台保留应用已设为「" + Cleaner.LIMIT_L[i] + "」：超出数量的闲置应用切走 3 秒后自动释放内存");
                    } }), Blocks.match());
            add(gAdv, bk);
        }
        add(g, Blocks.navRow(a, "锁屏壁纸 / 屏保", "自定义休眠锁屏壁纸与屏保图片", new View.OnClickListener() {
            @Override public void onClick(View v) { a.startActivity(new Intent(a, ScreensaverActivity.class)); } }));
        add(gAdv, Blocks.navRow(a, "锁屏密码", "开机 / 唤醒时输入 PIN", new View.OnClickListener() {
            @Override public void onClick(View v) { a.startActivity(new Intent(a, LockSettingsActivity.class)); } }));

        LinearLayout op = group(c, Icons.Kind.SLIDERS, expert ? "输入与手势" : "输入法与系统更新");
        add(op, Blocks.navRow(a, "输入法切换", "启用或切换已安装的第三方输入法", new View.OnClickListener() {
            @Override public void onClick(View v) { a.startActivity(new Intent(a, ImeSettingsActivity.class)); a.overridePendingTransition(0, 0); } }));
        if (expert) {
            add(op, Blocks.navRow(a, "手势与导航键", "边缘滑动 · 双指手势 · 四角长按 · 导航键", new View.OnClickListener() {
                @Override public void onClick(View v) { h.openCat(2); } }));
        } else {
            c.addView(new TaskCards.Update(a, false), Blocks.gap(a, 10));
            add(op, Blocks.navRow(a, "检查系统更新", "有新版本优先下载增量补丁", new View.OnClickListener() {
                @Override public void onClick(View v) { a.fullUpdateDialog(); } }));
            LinearLayout opAdv = simple ? gAdv : op;
            add(opAdv, Blocks.navRow(a, "更新通道", "当前：" + SysUpdate.CH_L[SysUpdate.channelIndex()], new View.OnClickListener() {
                @Override public void onClick(View v) {
                    SysUpdate.chooseChannel(a, new Runnable() {
                        @Override public void run() { if (h.current() == BlocksHome.S_POWER) { h.invalidate(BlocksHome.S_POWER); h.show(BlocksHome.S_POWER); a.changed(); } }
                    });
                } }));
            backupRows(opAdv, BlocksHome.S_POWER);
            // 阅读统计、问题反馈不是“输入法与系统更新”：单独一组（简洁模式下照旧收在进阶设置里）
            LinearLayout misc = simple ? gAdv : group(c, Icons.Kind.CHART, "统计与反馈");
            add(misc, Blocks.navRow(a, "阅读统计", "查看电量、阅读时长与多设备同步", new View.OnClickListener() {
                @Override public void onClick(View v) { a.startActivity(new Intent(a, StatsActivity.class)); a.overridePendingTransition(0, 0); } }));
            add(misc, Blocks.navRow(a, "问题反馈", "遇到卡顿或报错可一键附日志反馈", new View.OnClickListener() {
                @Override public void onClick(View v) { a.feedbackDialog(); } }));
        }

        if (expert) {
            LinearLayout t = group(simple ? advPow : c, Icons.Kind.CLOCK, "时间与日期");
            add(t, segRow("时间制式", "12 / 24 小时制", TIME_L, idx(TIME_V, cfg.get("TIME_12_24"), 0), new Blocks.SegBar.Listener() {
                @Override public void onPick(int i) {
                    host("TIME_12_24=" + TIME_V[i]);
                    if (i == 0) prefs.edit().remove("clock12").apply();
                    else prefs.edit().putBoolean("clock12", i == 2).apply();
                    a.refreshStatusNow();
                    VeraToast.show(a, "已生效：时间制式 → " + TIME_L[i]);
                    UiMode.guide(a, "时间制式已设为「" + TIME_L[i] + "」并立即生效");
                } }));
            java.util.TimeZone tz = java.util.TimeZone.getDefault();
            int off = tz.getOffset(System.currentTimeMillis()) / 60000;
            add(t, Blocks.row(a, "时区", "Time zone", new Blocks.Stepper(a, HomeActivity.TZ_L, idx(HomeActivity.TZ_V, cfg.get("TZ_OVERRIDE"), 0), new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) {
                    host("TZ_OVERRIDE=" + HomeActivity.TZ_V[i]);
                    UiMode.guide(a, "时区已设为「" + HomeActivity.TZ_L[i] + "」并立即生效");
                } })));
            add(t, Blocks.row(a, "现在是", "System zone", Ui.text(a, "GMT" + (off >= 0 ? "+" : "-") + Math.abs(off) / 60 + (off % 60 != 0 ? ":" + Math.abs(off % 60) : "") + "（" + tz.getID() + "）", 15, false)));
            java.util.Calendar cal = java.util.Calendar.getInstance();
            add(t, Blocks.row(a, "日期", "Date", Ui.text(a, cal.get(java.util.Calendar.YEAR) + " 年 " + (cal.get(java.util.Calendar.MONTH) + 1) + " 月 " + cal.get(java.util.Calendar.DAY_OF_MONTH) + " 日", 15, false)));
            TextView note = Ui.text(a, "日期和时间跟 Kindle 同步（Kindle 联网自动对时）。时区默认也跟 Kindle；Kindle 没登录、显示成 UTC 时，在上面手动选一个。", 12, false);
            note.setPadding(dp(12), dp(6), dp(12), dp(10));
            add(t, note);
        }
        if (advPow != null) addCollapsibleAdvanced(c, "进阶设置", advPow);
        // 页标题和设置首页上的入口同名（入口叫“电源与系统”，点进来以前标题是“系统与更新”）
        return shell("Power / system", "电源与系统", c);   // 两种模式、两种风格同一个名字
    }

    // ------------------------------------------------------------------ 网络与传书

    private View storage() {
        LinearLayout c = content();
        final boolean expert = UiMode.isExpert(a);
        final Map<String, String> st = HostLink.kv(HostLink.CTL + "status");
        final Map<String, String> cfg = HostLink.kv(HostLink.KFB + "settings");

        LinearLayout n = group(c, Icons.Kind.WIFI, "网络与蓝牙");
        add(n, Blocks.row(a, "Wi-Fi", "无线联网开关", toggle(HostLink.num(st, "wifi", 1) == 1, new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) {
                HostLink.cmd("wifi " + (on ? 1 : 0)); HostLink.cmd("status");
                UiMode.guide(a, on ? "已开启 Wi-Fi，正在连接已保存网络" : "已关闭 Wi-Fi，待机更省电");
            } })));
        add(n, Blocks.navRow(a, "Wi-Fi 网络", "切换已保存的网络，或连接附近的新网络", new View.OnClickListener() {
            @Override public void onClick(View v) { WifiActivity.open(a); } }));
        if (BluetoothActivity.supported()) add(n, Blocks.navRow(a, "蓝牙翻页器", "扫描、配对、连接蓝牙翻页器", new View.OnClickListener() {
            @Override public void onClick(View v) { BluetoothActivity.open(a); } }));
        final boolean simple = Blocks.simpleMode(a);
        LinearLayout advNet = (simple && expert) ? new LinearLayout(a) : null;
        if (advNet != null) advNet.setOrientation(LinearLayout.VERTICAL);
        LinearLayout gNetAdv = advNet != null ? group(advNet, Icons.Kind.SLIDERS, "网络与调试进阶") : null;
        if (expert) {
            String curDns = cfg.get("DNS_MODE");
            if ("ali".equals(curDns)) curDns = "aliyun";
            else if ("dnspod".equals(curDns)) curDns = "tencent";
            add(gNetAdv != null ? gNetAdv : n, segRow("DNS 解析", "国内推荐自动或阿里 223（点一下直选）", DNS_L, idx(DNS_V, curDns, 0), new Blocks.SegBar.Listener() {
                @Override public void onPick(int i) {
                    host("DNS_MODE=" + DNS_V[i]);
                    VeraToast.show(a, "已生效：DNS → " + DNS_L[i]);
                    UiMode.guide(a, "DNS 已设为「" + DNS_L[i] + "」并立即生效");
                } }));
        }

        LinearLayout w = group(c, Icons.Kind.UPLOAD, "手机管理");
        final Transfer t = Transfer.get(a);
        add(w, Blocks.row(a, "手机管理网页", "同一 Wi-Fi 下用手机/电脑浏览器传书、装应用、管文件和设置", toggle(t.running(), new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) {
                if (on) {
                    t.setIdleMinutes(prefs.getInt("xfer_idle", 30));
                    if (!t.start()) VeraToast.show(a, "打不开传输服务：" + t.lastError());
                    else UiMode.guide(a, "已开启手机管理：用手机或电脑浏览器打开下方地址");
                } else {
                    t.stop();
                    UiMode.guide(a, "已关闭手机管理网页");
                }
                HostLink.cmd("status");
                a.handler().postDelayed(new Runnable() { @Override public void run() { if (h.current() == BlocksHome.S_STORAGE) { h.show(BlocksHome.S_STORAGE); a.changed(); } } }, 900);
            } })));
        String ip = st.get("lanip");
        if (ip == null || ip.length() == 0) ip = st.get("ip");
        TextView addr = Ui.text(a, t.running() ? (ip == null || ip.length() == 0 ? "正在获取地址…" : "http://" + ip + ":" + t.port()) + "\nPIN  " + t.pin()
            : "打开后，手机和 Kindle 连同一个 Wi-Fi，在浏览器里输入这里显示的地址和 PIN。", t.running() ? 20 : 13, t.running());
        addr.setPadding(dp(12), dp(8), dp(12), dp(10));
        add(w, addr);
        add(w, Blocks.navRow(a, "从手机管理 VeraDroid", "全屏大字显示网址、PIN 和二维码，手机扫一扫就连上", new View.OnClickListener() {
            @Override public void onClick(View v) { a.startActivity(new Intent(a, TransferActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)); a.overridePendingTransition(0, 0); } }));
        if (expert) {
            // 无线调试（adb）：仅资深模式显示
            LinearLayout adbTarget = gNetAdv != null ? gNetAdv : w;
            add(adbTarget, Blocks.row(a, "无线调试 (adb)", "仅给电脑 ADB 调试用（30 分钟自动关）", toggle(AdbWifi.on(), new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) {
                    AdbWifi.set(a, on, 30, new Runnable() { @Override public void run() {
                        if (h.current() == BlocksHome.S_STORAGE) { h.show(BlocksHome.S_STORAGE); a.changed(); }
                    } });
                    UiMode.guide(a, on ? "正在开启无线 ADB 调试（30 分钟后自动关闭）" : "已关闭无线 ADB 调试");
                } })));
            TextView adbNote = Ui.text(a, AdbWifi.DESC, 13, false);
            adbNote.setPadding(dp(12), dp(4), dp(12), dp(10));
            add(adbTarget, adbNote);
            (advNet != null ? advNet : c).addView(new TaskCards.Net(a), Blocks.gap(a, 14));
        }
        if (advNet != null) addCollapsibleAdvanced(c, "进阶设置", advNet);

        LinearLayout g = group(c, Icons.Kind.FOLDER, "存储空间");
        LinearLayout use = new LinearLayout(a);
        use.setOrientation(LinearLayout.VERTICAL);
        use.setPadding(dp(12), dp(10), dp(12), dp(10));
        long total = 0, free = 0;
        try { android.os.StatFs s = new android.os.StatFs("/data/media/0"); total = s.getTotalBytes(); free = s.getAvailableBytes(); } catch (Throwable ignored) { }
        use.addView(Ui.text(a, "已用 " + gb(total - free) + " / 共 " + gb(total) + "，剩 " + gb(free), 16, true));
        Blocks.BlockBar bar = new Blocks.BlockBar(a, 20);
        bar.setMax(100);
        bar.setValue(BlocksHome.storageUsed());
        LinearLayout.LayoutParams bp = Blocks.match(); bp.topMargin = dp(6);
        use.addView(bar, bp);
        add(g, use);
        add(g, Blocks.navRow(a, "扩容与空间管理", "调大调小 Android 可用空间、快满自动扩容", new View.OnClickListener() {
            @Override public void onClick(View v) { a.startActivity(new Intent(a, StorageActivity.class)); } }));
        return shell("Network / phone", "网络与手机管理", c);
    }

    /**
     * 更新前备份：方式（设置、阅读进度和书 / 只备份设置和阅读进度 / 不备份）和“已备份的数据”（看有哪些、多大、哪天做的，可以删）。
     * 以前方块风格里没有这两项（只在经典设置“设备与更新”里，方块的“备份、日志与恢复/卸载”才绕得进去）：用户（PW6 1.81）说备份关不掉、
     * 也看不到备份了什么。小白和资深模式的“系统”页都放一份。
     */
    private void backupRows(LinearLayout g, final int page) {
        final String[] cur = { BackupActivity.MODE_L[BackupActivity.mode()] };
        add(g, Blocks.navRow(a, "更新前备份", "当前：" + cur[0] + (BackupActivity.off() ? "（更新出问题无法恢复）" : "") + "。点这里改成不备份 / 只备份设置", new View.OnClickListener() {
            @Override public void onClick(View v) {
                BackupActivity.choose(a, new Runnable() { @Override public void run() { if (h.current() == page) { h.invalidate(page); h.show(page); a.changed(); } } });
            } }));
        add(g, Blocks.navRow(a, "已备份的数据", "看以前更新时做的备份有多大、哪天做的，不要的可以删", new View.OnClickListener() {
            @Override public void onClick(View v) { a.startActivity(new Intent(a, BackupActivity.class)); a.overridePendingTransition(0, 0); } }));
    }

    private String quickNames() {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String id : prefs.getString("quick", Panel.QUICK_DEFAULT).split(",")) {
            for (int i = 0; i < Panel.QUICK_ID.length; i++) if (Panel.QUICK_ID[i].equals(id.trim()) && n < BlocksPanel.MAX_TILES) {
                if ("bt".equals(id.trim()) && !BluetoothActivity.supported()) continue;
                if (sb.length() > 0) sb.append(" · ");
                sb.append(Panel.QUICK_NAME[i]); n++;
            }
        }
        return sb.toString();
    }

    /** 每个应用的显示效果：挑一个应用，进它的显示效果页（和长按应用图标 → 显示效果是同一页）。 */
    private void appDisplayPicker() {
        final List<ResolveInfo> apps = new java.util.ArrayList<ResolveInfo>(a.appList());
        if (apps.isEmpty()) { VeraToast.show(a, "还没有安装应用"); return; }
        // 新宿主（appprof.sh）：每个应用后面写上现在用的是什么；单独设置过的排在前面，最上面一项“全部恢复默认”
        final boolean nh = AppProf.host();
        final java.util.Map<String, String[]> t = nh ? AppProf.table() : null;
        int users = 0;
        if (nh) {
            java.util.List<ResolveInfo> mine = new java.util.ArrayList<ResolveInfo>(), rest = new java.util.ArrayList<ResolveInfo>();
            for (ResolveInfo ri : apps) (AppProf.lookup(t, ri.activityInfo.packageName)[0].startsWith("u") ? mine : rest).add(ri);
            users = mine.size();
            apps.clear(); apps.addAll(mine); apps.addAll(rest);
        }
        final int off = users > 0 ? 1 : 0;
        String[] names = new String[apps.size() + off];
        if (off > 0) names[0] = "全部恢复默认（" + users + " 个单独设置过的应用）";
        for (int i = 0; i < apps.size(); i++) {
            String n = a.labelFor(apps.get(i));
            if (nh) {
                String[] r = AppProf.lookup(t, apps.get(i).activityInfo.packageName);
                if (r[0].startsWith("u")) n += "  · 已单独设置：" + AppProf.summary(r[1]);
                else if (r[0].equals("b")) n += "  · 推荐：" + AppProf.summary(r[1]);
            }
            names[i + off] = n;
        }
        new VeraDialog.Builder(a).title("优化哪个应用").items(names, new VeraDialog.OnPick() {
            @Override public void onPick(int w) {
                if (off > 0 && w == 0) {
                    new VeraDialog.Builder(a).title("全部恢复默认").message("单独设置过的应用显示优化都回到内置推荐 / 全局设置（保活、精简、字号等不受影响）。")
                        .negative("取消", null).positive("恢复", new Runnable() { @Override public void run() {
                            AppProf.resetDisplayAll(); VeraToast.show(a, "已恢复默认"); } }).show();
                    return;
                }
                ResolveInfo ri = apps.get(w - off);
                Intent i = new Intent(a, AppDisplayActivity.class);
                i.putExtra("pkg", ri.activityInfo.packageName);
                i.putExtra("label", a.labelFor(ri));
                a.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
                a.overridePendingTransition(0, 0);
            }
        }).negative("取消", null).show();
    }

    private static String gb(long b) { return b >= 1073741824L ? String.format(java.util.Locale.US, "%.1f GB", b / 1073741824.0) : (b / 1048576) + " MB"; }

    // ------------------------------------------------------------------ 设备与关于

    private View about() {
        LinearLayout c = content();
        LinearLayout g = group(c, Icons.Kind.DEVICE, "设备信息");
        android.app.ActivityManager am = (android.app.ActivityManager) a.getSystemService(android.content.Context.ACTIVITY_SERVICE);
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        add(g, Blocks.row(a, "机型", "Model", Ui.text(a, h.model(), 15, false)));
        add(g, Blocks.row(a, "系统", "Android", Ui.text(a, "Android " + Build.VERSION.RELEASE, 15, false)));
        add(g, Blocks.row(a, "桌面版本", "Launcher", Ui.text(a, h.version() + " · " + h.buildDate(), 15, false)));
        add(g, Blocks.row(a, "内存", "Memory", Ui.text(a, (mi.availMem >> 20) + " / " + (mi.totalMem >> 20) + " MB 可用", 15, false)));
        // 系统更新的进度（宿主写 ctl/update.status；没有在更新时不占地方）
        c.addView(new TaskCards.Update(a, false), Blocks.gap(a, 14));
        LinearLayout m = group(c, Icons.Kind.GEAR, "性能与维护");
        String[][] rows = {
            { "系统与性能", "Wi-Fi 省电 · 低内存策略 · Kindle 界面 · 应用预编译" },
            { "检查系统更新", "有新版本优先下载增量补丁" },
            { "更新通道", "当前：" + SysUpdate.CH_L[SysUpdate.channelIndex()] },
            { "阅读统计", "电量、阅读时长与多设备同步" },
            { "问题反馈", "连同系统日志一起上传" },
            { "备份、日志与恢复/卸载", "绑定账号 · 导出日志 · 恢复默认 · 卸载 VeraDroid" } };
        for (int i = 0; i < rows.length; i++) {
            final int k = i;
            add(m, Blocks.navRow(a, rows[i][0], rows[i][1], new View.OnClickListener() { @Override public void onClick(View v) {
                switch (k) {
                case 0: HostSettingsActivity.open(a, "system"); break;
                case 1: a.fullUpdateDialog(); break;
                case 2: SysUpdate.chooseChannel(a, new Runnable() {
                    @Override public void run() { if (h.current() == BlocksHome.S_ABOUT) { h.invalidate(BlocksHome.S_ABOUT); h.show(BlocksHome.S_ABOUT); a.changed(); } }
                }); break;
                case 3: a.startActivity(new Intent(a, StatsActivity.class)); a.overridePendingTransition(0, 0); break;
                case 4: a.feedbackDialog(); break;
                default: h.openCat(5); break;
                }
            } }));
        }
        backupRows(m, BlocksHome.S_ABOUT);
        return shell("About / maintenance", "关于与维护", c);
    }

    // ------------------------------------------------------------------ 桌面与外观

    private View cards() {
        LinearLayout c = content();
        final List<String> order = BlocksCards.order(a);
        List<String> rows = new ArrayList<String>(order);
        for (String id : BlocksCards.IDS) if (!rows.contains(id)) rows.add(id);
        LinearLayout sz = group(c, Icons.Kind.LAYOUT, "卡片大小");
        add(sz, segRow("卡片大小 / 密度", Density.HINTS[Blocks.density(a)], Density.LABELS, Blocks.density(a), new Blocks.SegBar.Listener() {
            @Override public void onPick(int i) {
                prefs.edit().putInt(Blocks.DENSITY_KEY, i).commit();
                h.invalidate(BlocksHome.HOME);
                h.show(BlocksHome.S_CARDS);
                VeraToast.show(a, "已生效：卡片密度 → " + Density.LABELS[i]);
                UiMode.guide(a, "首页卡片大小已设为「" + Density.LABELS[i] + "」：" + Density.HINTS[i]);
                a.changed();
            } }));
        LinearLayout g = group(c, Icons.Kind.GRID, "首页卡片（从上到下）");
        for (final String id : rows) {
            final boolean on = order.contains(id);
            LinearLayout r = new LinearLayout(a);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(12), dp(6), dp(8), dp(6));
            r.setMinimumHeight(dp(56));
            LinearLayout left = new LinearLayout(a);
            left.setOrientation(LinearLayout.VERTICAL);
            TextView name = BlocksCards.line(a, BlocksCards.name(a, id), 16, on);
            left.addView(name);
            left.addView(Blocks.cap(a, BlocksCards.en(id)));
            r.addView(left, Blocks.weight(1));
            if (BlocksCards.isWidget(id)) {
                final int wid = BlocksCards.widgetId(id);
                r.addView(Blocks.squareButton(a, Icons.Kind.MORE, new View.OnClickListener() { @Override public void onClick(View v) { widgetMenu(wid); } }));
            } else {
                final View tg;
                r.addView(tg = toggle(on, new Icons.Toggle.Listener() { @Override public void onToggle(boolean v) {
                    List<String> l = BlocksCards.order(a);
                    if (v && !l.contains(id)) { l.add(id); h.flashCard = id; } else if (!v) l.remove(id);
                    saveOrder(l);
                    UiMode.guide(a, (v ? "已在首页显示「" : "已在首页隐藏「") + BlocksCards.name(a, id) + "」卡片");
                } }));
                Blocks.wholeRow(r, tg);   // 点卡片名字那一行也能显示 / 隐藏（#138）；上移 / 下移按钮照旧
            }
            if (on) {
                View sp = new View(a); r.addView(sp, Blocks.lp(dp(8), 1));
                r.addView(Blocks.squareButton(a, Icons.Kind.CHEV_U, new View.OnClickListener() { @Override public void onClick(View v) { move(id, -1); } }));
                View sp2 = new View(a); r.addView(sp2, Blocks.lp(dp(6), 1));
                r.addView(Blocks.squareButton(a, Icons.Kind.CHEV_D, new View.OnClickListener() { @Override public void onClick(View v) { move(id, 1); } }));
            }
            add(g, r);
        }
        LinearLayout more = group(c, Icons.Kind.WIDGET, "卡片内容");
        add(more, Blocks.navRow(a, "添加 Android 小部件", "已安装应用提供的小部件，更新最多一分钟一次", new View.OnClickListener() {
            @Override public void onClick(View v) { BlocksCards.pickWidget(a, new Runnable() { @Override public void run() { refresh(); } }); } }));
        add(more, Blocks.navRow(a, "继续阅读认哪些应用", "已认 " + installedReaders() + " 个已安装的阅读应用（浏览器默认不算）", new View.OnClickListener() {
            @Override public void onClick(View v) { readersDialog(); } }));
        List<String> q = installedQuick();
        add(more, Blocks.navRow(a, "快捷应用", q.isEmpty() ? "还没挑" : "已挑 " + q.size() + " 个", new View.OnClickListener() {
            @Override public void onClick(View v) { quickApps(); } }));
        String city = prefs.getString("wx_city", "");
        add(more, Blocks.navRow(a, "天气城市", city.length() == 0 ? "还没设" : city, new View.OnClickListener() {
            @Override public void onClick(View v) { BlocksCards.cityDialog(a, new Runnable() { @Override public void run() { refresh(); } }); } }));

        LinearLayout ui = group(c, Icons.Kind.EYE, "桌面外观与面板");
        add(ui, Blocks.row(a, "简洁模式（精简桌面与设置）", "首页紧凑排布、隐藏菜单按钮，设置页折叠进阶项", toggle(Blocks.simpleMode(a), new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) {
                prefs.edit().putBoolean(Blocks.SIMPLE_KEY, on).commit();
                h.invalidate(BlocksHome.HOME);
                h.invalidate(BlocksHome.ME);
                h.invalidate(BlocksHome.S_DISPLAY);
                h.invalidate(BlocksHome.S_POWER);
                h.invalidate(BlocksHome.S_STORAGE);
                h.show(BlocksHome.S_CARDS);
                a.changed();
                UiMode.guide(a, on ? "已开启简洁模式" : "已关闭简洁模式");
            } })));
        add(ui, segRow("界面风格", "一键切换经典简约或方块风格", new String[] { "经典", "方块" }, Blocks.on(a) ? 1 : 0, new Blocks.SegBar.Listener() {
            @Override public void onPick(int i) {
                a.setStyle(i == 1 ? "blocks" : "classic");
                UiMode.guide(a, i == 1 ? "已切换为方块风格" : "已切换为经典风格");
            } }));
        add(ui, segRow("桌面翻页动画", "切页时的水墨过渡效果（设置页绝不触发）", Blocks.ANIM_L, Blocks.anim(a), new Blocks.SegBar.Listener() {
            @Override public void onPick(int i) {
                prefs.edit().putInt(Blocks.ANIM_KEY, i).apply();
                VeraToast.show(a, "已生效：桌面翻页动画 → " + Blocks.ANIM_L[i]);
                UiMode.guide(a, "桌面翻页动画已设为「" + Blocks.ANIM_L[i] + "」");
            } }));
        add(ui, Blocks.navRow(a, "下拉面板快捷开关", "最多 5 个：" + quickNames(), new View.OnClickListener() {
            @Override public void onClick(View v) { a.quickDialog(); } }));
        add(ui, Blocks.navRow(a, "面板名称", prefs.getString("panelname", "").length() == 0 ? "（不显示）" : prefs.getString("panelname", ""), new View.OnClickListener() {
            @Override public void onClick(View v) { a.textDialog("面板名称", "最多 16 个字；留空就不显示。", "panelname", "", 16); } }));
        final String[] uiSizeL = { "小", "中", "大" };
        int uiSz = Math.max(0, Math.min(2, prefs.getInt("size", 1)));
        add(ui, segRow("界面字号", "一键调整桌面与设置界面文字大小", uiSizeL, uiSz, new Blocks.SegBar.Listener() {
            @Override public void onPick(int i) {
                prefs.edit().putInt("size", i).commit();
                a.reloadBlocks(BlocksHome.S_CARDS);
                VeraToast.show(a, "已生效：界面字号 → " + uiSizeL[i]);
            } }));
        add(ui, segRow("界面字重", "一键调整桌面与设置文字粗细", Fonts.WEIGHT_L, Fonts.weight(a), new Blocks.SegBar.Listener() {
            @Override public void onPick(int i) {
                prefs.edit().putInt(Fonts.WEIGHT_KEY, i).commit();
                a.reloadBlocks(BlocksHome.S_CARDS);
                VeraToast.show(a, "已生效：界面字重 → " + Fonts.WEIGHT_L[i]);
            } }));
        add(ui, Blocks.row(a, "英文装饰小字", "标题上方的英文辅助标签", toggle(Blocks.caps(a), new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { prefs.edit().putBoolean(Blocks.CAPS_KEY, on).commit(); h.show(BlocksHome.S_CARDS); a.changed(); } })));
        add(ui, Blocks.navRow(a, "锁屏壁纸 / 屏保", "设置休眠锁屏时显示的壁纸图片", new View.OnClickListener() {
            @Override public void onClick(View v) { a.startActivity(new Intent(a, ScreensaverActivity.class)); } }));
        add(ui, Blocks.navRow(a, "壁纸、图标与状态栏", "自定义壁纸 · 图标包 · 顶部状态栏开关", new View.OnClickListener() {
            @Override public void onClick(View v) { h.openCat(3); } }));
        return shell("Home / appearance", "桌面与外观", c);
    }

    private void refresh() { h.invalidate(BlocksHome.HOME); if (h.current() == BlocksHome.S_CARDS) { h.show(BlocksHome.S_CARDS); a.changed(); } }

    private void saveOrder(List<String> l) {
        BlocksCards.save(a, l);
        if (BlocksCards.hasWidgets(a)) BlocksCards.startListening(a);
        refresh();
    }

    private void move(String id, int dir) {
        List<String> l = BlocksCards.order(a);
        int i = l.indexOf(id), j = i + dir;
        if (i < 0 || j < 0 || j >= l.size()) return;
        l.set(i, l.get(j));
        l.set(j, id);
        saveOrder(l);
    }

    private void widgetMenu(final int id) {
        int sz = prefs.getInt("wsz_" + id, 1);
        new VeraDialog.Builder(a).title(BlocksCards.name(a, "w" + id))
            .items(new String[] { "高度：小", "高度：中", "高度：大", "移除这个小部件" }, new VeraDialog.OnPick() {
                @Override public void onPick(int w) {
                    if (w < 3) prefs.edit().putInt("wsz_" + id, w).apply();
                    else BlocksCards.removeWidget(a, id);
                    refresh();
                }
            }).selected(sz).negative("取消", null).show();
    }

    private int installedReaders() { int n = 0; for (String p : BlocksCards.readers(a)) if (a.findApp(p) != null) n++; return n; }

    /** 继续阅读认哪些应用：已安装的应用一个个列出来，点一下勾上 / 去掉。 */
    private void readersDialog() {
        final List<ResolveInfo> apps = a.appList();
        if (apps.isEmpty()) { VeraToast.show(a, "还没有安装应用"); return; }
        final List<String> chosen = BlocksCards.readers(a);
        final LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        final TextView[] rows = new TextView[apps.size()];
        final Runnable paint = new Runnable() { @Override public void run() {
            for (int i = 0; i < rows.length; i++) rows[i].setText((chosen.contains(apps.get(i).activityInfo.packageName) ? "[x] " : "[  ] ") + a.labelFor(apps.get(i)));
        } };
        for (int i = 0; i < rows.length; i++) {
            final String pkg = apps.get(i).activityInfo.packageName;
            TextView r = Ui.text(a, "", 18, false);
            r.setPadding(dp(8), dp(9), dp(8), dp(9));
            r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { if (!chosen.remove(pkg)) chosen.add(pkg); paint.run(); } });
            rows[i] = r;
            box.addView(r);
        }
        paint.run();
        PageScrollView sv = new PageScrollView(a);
        sv.addView(box);
        sv.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.min(dp(420), a.getResources().getDisplayMetrics().heightPixels / 2)));
        new VeraDialog.Builder(a).title("继续阅读认哪些应用").message("从这些应用回到桌面时，首页“继续阅读”会记下它和离开时的画面。").view(sv)
            .negative("恢复默认", new Runnable() { @Override public void run() { prefs.edit().remove("blk_readers").apply(); refresh(); } })
            .positive("保存", new Runnable() { @Override public void run() { prefs.edit().putString("blk_readers", android.text.TextUtils.join(",", chosen)).apply(); refresh(); } }).show();
    }

    private List<String> installedQuick() {
        String raw = prefs.getString("blk_quick", "");
        List<String> valid = new ArrayList<String>();
        boolean dirty = false;
        // The app list loads asynchronously: before it is there every package looks "uninstalled" and the saved list used to be wiped.
        boolean loaded = !a.appList().isEmpty();
        for (String s : raw.split(",")) {
            if (s.length() == 0) continue;
            if (!loaded) { if (!valid.contains(s)) valid.add(s); continue; }
            if (a.findApp(s) != null && !valid.contains(s)) valid.add(s);
            else dirty = true;
        }
        if (dirty) prefs.edit().putString("blk_quick", android.text.TextUtils.join(",", valid)).apply();
        return valid;
    }

    /** 快捷应用：点一下加入（按点的先后排），再点一下拿掉；最多 5 个。 */
    private void quickApps() {
        final List<ResolveInfo> apps = a.appList();
        if (apps.isEmpty()) { VeraToast.show(a, "还没有安装应用"); return; }
        final List<String> chosen = installedQuick();
        final LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        final TextView[] rows = new TextView[apps.size()];
        final Runnable paint = new Runnable() { @Override public void run() {
            for (int i = 0; i < rows.length; i++) {
                int at = chosen.indexOf(apps.get(i).activityInfo.packageName);
                rows[i].setText((at >= 0 ? "[" + (at + 1) + "] " : "[  ] ") + a.labelFor(apps.get(i)));
            }
        } };
        for (int i = 0; i < rows.length; i++) {
            final String pkg = apps.get(i).activityInfo.packageName;
            TextView r = Ui.text(a, "", 18, false);
            r.setPadding(dp(8), dp(9), dp(8), dp(9));
            r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                if (chosen.contains(pkg)) chosen.remove(pkg); else if (chosen.size() < 5) chosen.add(pkg); else VeraToast.show(a, "最多 5 个");
                paint.run();
            } });
            rows[i] = r;
            box.addView(r);
        }
        paint.run();
        PageScrollView sv = new PageScrollView(a);
        sv.addView(box);
        sv.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.min(dp(420), a.getResources().getDisplayMetrics().heightPixels / 2)));
        new VeraDialog.Builder(a).title("快捷应用").message("点一下加入（数字是顺序），再点一下拿掉。最多 5 个。").view(sv).negative("取消", null)
            .positive("保存", new Runnable() { @Override public void run() {
                prefs.edit().putString("blk_quick", android.text.TextUtils.join(",", chosen)).apply();
                if (!BlocksCards.order(a).contains("apps") && !chosen.isEmpty()) { List<String> l = BlocksCards.order(a); l.add("apps"); BlocksCards.save(a, l); }
                refresh();
            } }).show();
    }

}
