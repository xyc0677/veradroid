package com.veradroid.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 双模式与效果引导（小白模式 / 资深玩家模式）：
 * - 小白模式（默认）：隐藏底层 DIY 参数，开机推荐均衡+自动清残影，只保留清晰场景预设与常用设置。
 * - 资深模式：开放全部底层刷新、单应用 11 项优化、手势、内存与实验功能。
 * - 无论哪种模式，修改任何设置都给出通俗易懂的即时效果说明（{@link #guide}）。
 */
final class UiMode {
    static final String KEY_EXPERT = "ui_expert";
    static final String KEY_CHOSEN = "ui_mode_v";
    static final int CUR_VER = 2;
    private static boolean oobeShowing;
    private static int oobeSeq;
    /**
     * 引导和宿主的提示框（HostService.notice，比如实验机型的“自检已完成”）不叠在一起（PW4 模拟器上两个框压在一起，2026-11-26）：
     * 引导开着时来的提示等引导结束再弹（runAfterOobe）；提示框开着时轮到引导，就等提示框关了再出（noticeClosed）。
     */
    private static final java.util.ArrayList<Runnable> afterOobe = new java.util.ArrayList<Runnable>();
    private static java.lang.ref.WeakReference<HomeActivity> askAfterNotice;
    private static final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    private UiMode() { }

    static boolean oobeShowing() { return oobeShowing; }

    /** 引导没在显示就马上做，否则引导三步都走完（或被关掉）以后再做。主线程调用。 */
    static void runAfterOobe(Runnable r) {
        if (!oobeShowing) { r.run(); return; }
        afterOobe.add(r);
    }

    /**
     * 第四十一轮：首次开机时“上手”引导框和首页的长按提示条一起出来，两层引导叠在一起。
     * 引导还没看过（或正在显示）就先把提示藏起来，引导走完再显示；过 3 秒引导也没出来（比如被别的框挡着没弹）就照常显示。
     */
    static void showAfterOobe(Context c, final View v) {
        boolean pending = oobeShowing;
        try { pending = pending || Store.prefs(c, "home").getInt(KEY_CHOSEN, 0) < CUR_VER; } catch (Throwable ignored) { }
        if (!pending || v.getVisibility() != View.VISIBLE) return;   // 已经点过“知道了”的提示本来就藏着，别再放出来
        v.setVisibility(View.GONE);
        final boolean[] done = { false };
        final Runnable show = new Runnable() { @Override public void run() { if (done[0]) return; done[0] = true; v.setVisibility(View.VISIBLE); } };
        afterOobe.add(show);
        main.postDelayed(new Runnable() { @Override public void run() { if (!oobeShowing) { afterOobe.remove(show); show.run(); } } }, 3000);
    }

    /** 一步引导框关掉了：下一步（如果有）会在这之前或紧接着把 oobeShowing 设回 true；过一会儿还是 false 才算引导结束。 */
    private static void oobeMaybeDone() {
        main.postDelayed(new Runnable() { @Override public void run() {
            if (oobeShowing || afterOobe.isEmpty()) return;
            java.util.ArrayList<Runnable> l = new java.util.ArrayList<Runnable>(afterOobe);
            afterOobe.clear();
            for (Runnable r : l) { try { r.run(); } catch (Throwable ignored) { } }
        } }, 600);
    }

    /** 宿主的提示框关掉了（HostService）：之前因为它没弹的引导现在弹。 */
    static void noticeClosed() {
        final HomeActivity a = askAfterNotice == null ? null : askAfterNotice.get();
        askAfterNotice = null;
        if (a == null) return;
        main.postDelayed(new Runnable() { @Override public void run() { if (!a.isFinishing()) maybeAsk(a); } }, 400);
    }

    static boolean isExpert(Context c) {
        try { return Store.prefs(c, "home").getBoolean(KEY_EXPERT, false); } catch (Throwable t) { return false; }
    }

    static void setExpert(Context c, boolean expert, boolean applyDefault) {
        SharedPreferences p = Store.prefs(c, "home");
        p.edit().putBoolean(KEY_EXPERT, expert).putInt(KEY_CHOSEN, CUR_VER).commit();
        if (!expert && applyDefault) {
            // 小白模式自动套用开箱即用推荐配置：均衡刷新 + 标准对比度 1.3 + 每 6 页清残影（空闲冻结默认关，省电更稳）。
            // 不再写 SAVER_EXIT_H=8：隔夜醒来直接退出 Android、重启 Kindle 界面要一两分钟，PW4 用户当成死机（2026-11-26）；宿主默认 0，
            // 以前写进去的由宿主 settings_migrate_saverexit 删一次
            HostLink.settings("KFB_SMOOTH=2\nKFB_CONTRAST=1.3\nKFB_LIGHTF=0\nKFB_DARKEN=0\nKFB_FLASH=6\nIDLE_FREEZE=0\n");
        }
    }

    /** 首次开机 3 步墨水屏引导页（OOBE），引导完成后写入 CUR_VER 不再弹出。 */
    static void maybeAsk(final HomeActivity a) {
        if (a == null || a.standalone || a.isFinishing() || oobeShowing) return;
        SharedPreferences p = Store.prefs(a, "home");
        if (p.getInt(KEY_CHOSEN, 0) >= CUR_VER) return;
        if (HostService.noticeShowing()) { askAfterNotice = new java.lang.ref.WeakReference<HomeActivity>(a); return; }
        showOobeStep(a, 1);
    }

    private static void showOobeStep(final HomeActivity a, final int step) {
        if (a == null || a.isFinishing()) { oobeSeq++; oobeShowing = false; oobeMaybeDone(); return; }
        final int mySeq = ++oobeSeq;
        oobeShowing = true;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int dp8 = Ui.dp(a, 8), dp12 = Ui.dp(a, 12);
        final android.content.DialogInterface.OnDismissListener clearShowing = new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface d) {
                if (mySeq != oobeSeq) return;
                oobeShowing = false;
                oobeMaybeDone();
                // 用返回键 / 点框外 / 回 Kindle 关掉引导时以前什么都不记，每次进桌面又从第 1 步弹出来。
                // 过一会儿还没有下一步引导框，就记成“看过了”（不套用推荐配置，保持现状）
                main.postDelayed(new Runnable() { @Override public void run() {
                    if (oobeShowing) return;
                    try {
                        SharedPreferences sp = Store.prefs(a, "home");
                        if (sp.getInt(KEY_CHOSEN, 0) < CUR_VER) sp.edit().putInt(KEY_CHOSEN, CUR_VER).commit();
                    } catch (Throwable ignored) { }
                } }, 800);
            }
        };

        if (step == 1) {
            // 新版引导：每一步一张“图标 + 一句话”，不写说明书
            box.addView(hero(a, Icons.Kind.CHEV_D, "从屏幕顶部往下滑", "打开面板：刷新模式、亮度、回到 Kindle"));
            box.addView(hero(a, Icons.Kind.REFRESH, "每个应用记住自己的刷新模式", "看书用高清，刷网页用快速，切回来自动恢复"));
            android.app.Dialog d1 = new VeraDialog.Builder(a)
                .title("上手 · 1 / 3")
                .view(box)
                .negative("跳过", new Runnable() {
                    @Override public void run() {
                        setExpert(a, false, true);
                        a.onUiModeChanged();
                    }
                })
                .positive("下一步", new Runnable() {
                    @Override public void run() { showOobeStep(a, 2); }
                })
                .show();
            if (d1 != null) d1.setOnDismissListener(clearShowing);
            else if (mySeq == oobeSeq) { oobeShowing = false; oobeMaybeDone(); }
            return;
        }

        if (step == 2) {
            box.addView(hero(a, Icons.Kind.BOOK, "按住左下角 2 秒", "任何时候都能回到 Kindle"));
            box.addView(hero(a, Icons.Kind.POWER, "按电源键休眠", "安卓会一起冻结，醒来接着用"));
            android.app.Dialog d2 = new VeraDialog.Builder(a)
                .title("上手 · 2 / 3")
                .view(box)
                .negative("上一步", new Runnable() {
                    @Override public void run() { showOobeStep(a, 1); }
                })
                .positive("下一步", new Runnable() {
                    @Override public void run() { showOobeStep(a, 3); }
                })
                .show();
            if (d2 != null) d2.setOnDismissListener(clearShowing);
            else if (mySeq == oobeSeq) { oobeShowing = false; oobeMaybeDone(); }
            return;
        }

        TextView intro = Ui.text(a, "选一种用法，以后在“我的”里随时换", 16, false);
        intro.setPadding(0, 0, 0, Ui.dp(a, 14));
        box.addView(intro);

        LinearLayout c1 = choiceCard(a, "简单（推荐）", "只留常用项，开箱即用");
        box.addView(c1);
        box.addView(new View(a), new LinearLayout.LayoutParams(1, dp8));

        LinearLayout c2 = choiceCard(a, "全部", "打开所有高级选项，自己调");
        box.addView(c2);

        final android.app.Dialog[] ref = { null };
        c1.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                setExpert(a, false, true);
                if (ref[0] != null) ref[0].dismiss();
                a.onUiModeChanged();
                guide(a, "已设好，开始阅读吧");
            }
        });
        c2.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                setExpert(a, true, false);
                if (ref[0] != null) ref[0].dismiss();
                a.onUiModeChanged();
                guide(a, "已打开全部选项");
            }
        });
        ref[0] = new VeraDialog.Builder(a)
            .title("上手 · 3 / 3")
            .view(box)
            .positive("用简单模式", new Runnable() {
                @Override public void run() {
                    setExpert(a, false, true);
                    a.onUiModeChanged();
                    guide(a, "已设好，开始阅读吧");
                }
            })
            .negative("用全部模式", new Runnable() {
                @Override public void run() {
                    setExpert(a, true, false);
                    a.onUiModeChanged();
                    guide(a, "已打开全部选项");
                }
            })
            .show();
        if (ref[0] != null) ref[0].setOnDismissListener(clearShowing);
        else if (mySeq == oobeSeq) { oobeShowing = false; oobeMaybeDone(); }
    }

    /** 引导的一格：上面一个大图标，下面一句粗体、一行小字，居中。 */
    private static View hero(Context c, Icons.Kind k, String title, String line) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        l.setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 14));
        l.addView(new Icons.IconView(c, k), new LinearLayout.LayoutParams(Ui.dp(c, 44), Ui.dp(c, 44)));
        TextView t = Ui.text(c, title, 22, false);
        Fonts.title(t);
        t.setGravity(android.view.Gravity.CENTER);
        t.setPadding(0, Ui.dp(c, 12), 0, 0);
        l.addView(t, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView d = Ui.text(c, line, 15, false);
        d.setGravity(android.view.Gravity.CENTER);
        d.setPadding(0, Ui.dp(c, 4), 0, 0);
        l.addView(d, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return l;
    }

    /** 引导里的一段说明（2026-12 重建）：不套框，上面一条细线，标题 + 说明，像一页说明书的一小节。 */
    private static LinearLayout modeCard(Context c, String title, String desc) {
        if (!Blocks.on(c)) return choiceCard(c, title, desc);
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(new Blocks.Open(Blocks.hairline(c), 0));
        l.setPadding(0, Ui.dp(c, 12), 0, Ui.dp(c, 12));
        l.addView(Ui.text(c, title, 17, true));
        TextView d = Ui.text(c, desc, 14, false);
        d.setPadding(0, Ui.dp(c, 6), 0, 0);
        d.setLineSpacing(0, 1.15f);
        l.addView(d);
        return l;
    }

    /** 可以点的选项（第 3 步选模式）：细框圆角，点了就选它；右边一个 ›，看得出能点。 */
    private static LinearLayout choiceCard(Context c, String title, String desc) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Blocks.on(c) ? new Blocks.Frame(c, Blocks.hairline(c), false) : Ui.frame(c, false));
        int p = Ui.dp(c, 14);
        l.setPadding(p, p, p, p);
        l.addView(Ui.text(c, title, 18, true));
        TextView d = Ui.text(c, desc, 14, false);
        d.setPadding(0, Ui.dp(c, 6), 0, 0);
        l.addView(d);
        l.setClickable(true);
        return l;
    }

    /** 改完设置后的即时通俗效果说明（小白和资深模式通用）。 */
    static void guide(Context c, String msg) {
        if (c != null && msg != null && msg.length() > 0) VeraToast.show(c, msg);
    }

    static String smoothEffect(int mode) {
        switch (mode) {
        case 1: return "已切到快速模式（DU 快刷跟手）：滑动整页丝滑移动，停手 0.3 秒无闪补刷变清晰";
        case 2: return "已切到均衡模式（推荐默认）：翻页高清、滑动自动快刷，停手 0.35 秒无闪补刷清残影";
        case 3: return "已切到高清模式：文字最锐利、残影最少，最适合纯看书精读";
        case 4: return "已切到极速模式（A2 常驻）：高频滚动/漫画最跟手，停手自动补刷、周期温和清残影";
        default: return "已切到自定义模式：已展开下方底层刷新细项，可按需手动微调";
        }
    }

    static String keyEffect(String key, String val, String label) {
        if ("KFB_SMOOTH".equals(key)) {
            try { return smoothEffect(Integer.parseInt(val)); } catch (Exception e) { return "已更新刷新模式：" + label; }
        }
        if ("KFB_COLOR".equals(key)) return "0".equals(val) ? "已切换为黑白模式：关闭彩色滤镜，纯文字更锐利、刷新更快" : "2".equals(val) ? "已切换为鲜艳彩色（4096 色增强饱和度）：适合漫画、封面与彩色批注" : "已切换为标准彩色（Colorsoft 原生 4096 色 CFA）";
        if ("KFB_CONTRAST".equals(key)) return "对比度已设为 " + label + "：数值越高淡字越黑，背景浅灰也会略加深";
        if ("KFB_LIGHTF".equals(key)) return "0".equals(val) ? "已关闭浅色过滤：保留原始浅灰背景" : "浅色过滤已设为「" + label + "」：浅灰/米色底自动漂白成纯白，减少残影";
        if ("KFB_DARKEN".equals(key)) return "1".equals(val) ? "已开启深色加深：把偏灰细字统一加黑，对比更清晰" : "已关闭深色加深：恢复原图灰阶";
        if ("KFB_INVERT".equals(key)) return "1".equals(val) ? "已开启黑底白字反色模式（夜间阅读更护眼）" : "已恢复白底黑字正常显示";
        if ("KFB_FLASH".equals(key)) return "0".equals(val) ? "已关闭按页自动闪刷：不再定时黑白闪屏（可随时手动清残影）" : "已设为" + label + "整屏闪刷一次：定期彻底清除累积残影";
        if ("KFB_HZ".equals(key)) return "60".equals(val) ? "已选 60 Hz 刷新节奏：重启安卓后生效，滑动更跟手（耗电略增）" : "已选 30 Hz 省电节奏：重启安卓后生效，续航更长";
        if ("KFB_ROTATE".equals(key)) return "0".equals(val) ? "已切换为竖屏显示" : "180".equals(val) ? "已倒置 180° 显示" : "正在重启安卓切换横屏（约 1 分钟）";
        if ("RETURN_MODE".equals(key)) return "freeze".equals(val) ? "回到 Kindle 设为挂起：1 秒切回原系统，再进安卓免重启" : "回到 Kindle 设为关闭：完全释放内存，最省电";
        if ("WIFI_PS".equals(key)) return "Wi-Fi 省电已设为「" + label + "」：操作、下载或传书时自动提速，静止阅读时省电";
        if ("KFB_MODE".equals(key)) return "局部刷新已设为「" + label + "」：" + ("2".equals(val) ? "黑白最快响应，停手 0.45 秒自动补刷清残影" : "1".equals(val) ? "16 级灰度最清晰，速度稍慢" : "兼顾速度与清晰度");
        if ("KFB_SCROLLWFM".equals(key)) return "1".equals(val) ? "已开启 A2 极速滚动：拖动更跟手，停手自动清残影" : "已切回标准 DU 滚动：拖动更清晰";
        if ("KFB_SCROLLDU".equals(key)) return "0".equals(val) ? "已关闭快速滑动：拖动列表保持高灰度" : "已开启快速滑动：拖动走黑白快刷，停手自动补刷高清";
        if ("KFB_IMG".equals(key)) return "0".equals(val) ? "已关闭图片二次清晰刷新：翻页不再对插图二次补刷" : "已开启图片二次清晰刷新：漫画与封面自动补刷 16 级灰度";
        if ("KFB_NEWWIN".equals(key)) return "1".equals(val) ? "已开启打开软件时整屏刷新：切换应用首屏自动整屏清残影" : "已关闭打开软件时整屏刷新：切换应用不额外闪刷";
        if ("KFB_REAGL_MIN".equals(key)) return "整页判定阈值已设为「" + label + "」：单次变化超过此面积时走高清整页刷新";
        if ("KFB_ANIM_MODE".equals(key)) return "0".equals(val) ? "已关闭硬件翻页滑动动画：翻页直出画面更快" : "翻页动画方向已设为「" + label + "」";
        if ("BG_FREEZE".equals(key)) return "1".equals(val) ? "已开启实验性后台冻结（切走 15 秒后冻结）：若遇后台下载中断或缓存丢失请改回关闭" : "已关闭自动冻结后台：后台应用正常保活，避免广播超时强杀与缓存丢失";
        if ("KLIB_BIND".equals(key)) return "ro".equals(val) ? "已设为只读挂载 Kindle 原机书库：重启 Android 后可安全查看与阅读原机书籍" : "1".equals(val) ? "已设为读写挂载 Kindle 原机书库：重启 Android 后生效" : "已关闭实验机型 Kindle 书库挂载：重启 Android 后生效";
        if ("IDLE_FREEZE".equals(key)) return "0".equals(val) ? "已关闭阅读空闲冻结：看书期间保持安卓常驻" : "已开启阅读空闲省电（" + label + "）：看书不动屏自动冻住安卓省电，一碰屏瞬间唤醒";
        if ("SAVER_EXIT_H".equals(key)) return "0".equals(val) ? "已关闭长时间锁屏自动回 Kindle" : "已设为锁屏超过 " + label + " 自动退回 Kindle，避免隔夜耗电";
        if ("LOWMEM".equals(key)) return "小内存模式已设为「" + label + "」：下次重启安卓后生效，内存更充裕";
        if ("KINDLE_UI".equals(key)) return "Kindle 界面策略已设为「" + label + "」：下次启动安卓生效（停掉腾内存最多，挂起切回最快）";
        if ("APP_COMPILE".equals(key)) return "auto".equals(val) ? "已开启自动应用预编译：闲置时自动优化新装应用，启动更快" : "已关闭自动应用预编译：不再在后台自动编译";
        if ("WEBVIEW".equals(key)) return "alt".equals(val) ? "已选择 Chromium 119 新内核：下载完成并重启安卓后兼容更多现代网页" : "已切回自带精简内核：重启安卓后生效，更省内存";
        if ("KEEPALIVE".equals(key)) return "1".equals(val) ? "开启后台保活：切走后不会自动清理该应用，下次秒回原页" : "关闭后台保活：切走闲置时按需回收内存";
        if ("BGSTOP".equals(key) || "SLIM".equals(key)) return "0".equals(val) ? "已恢复正常后台策略" : "已开启后台省电瘦身：减少无用后台服务，省电省内存";
        if ("TAPZONE".equals(key) && "100".equals(val)) return "全屏点按翻页：短按哪里都是下一页，只有左边 15% 的窄边是上一页（左右对调时窄边在右边）；顶部和底部的工具栏、长按和滑动照常\n" + AppDisplayActivity.TAPZONE_TIP;
        if ("TAPZONE".equals(key)) return "0".equals(val) ? "已关闭点屏幕两侧翻页：点哪里都交给应用" : "点屏幕两侧翻页已设为「" + label + "」：短按左侧上一页、右侧下一页，中间、长按和滑动照常\n" + AppDisplayActivity.TAPZONE_TIP;
        if ("TAPZONE_SWAP".equals(key)) return "1".equals(val) ? "点屏翻页已左右对调：短按左侧下一页、右侧上一页" : "点屏翻页恢复左侧上一页、右侧下一页";
        if ("TAPZONE_KEY".equals(key)) return "1".equals(val) ? "点屏翻页改发音量键（应用不认翻页键时用）" : "点屏翻页发翻页键";
        if (key != null && key.startsWith("OEC_")) {
            if (key.contains("DPI")) return "应用缩放已选「" + label + "」：调整该应用整体界面和控件大小";
            if (key.contains("FLING") || key.contains("SCROLL")) return "滑动惯性已选「" + label + "」：在墨水屏上减少多余惯性滑动与残影";
            if (key.contains("DARK") || key.contains("BLACK") || key.contains("BOLD") || key.contains("TEXT")) return "文字增强已选「" + label + "」：让偏浅字体更黑更清晰";
            if (key.contains("WHITE") || key.contains("BG")) return "背景漂白已选「" + label + "」：把浅灰或彩色底色漂白成纯白";
            if (key.contains("ANIM")) return "应用动画已选「" + label + "」：去掉过渡动画可减少闪烁与残影";
            if (key.contains("BORDER") || key.contains("DIALOG") || key.contains("EDGE")) return "界面边框/边缘已选「" + label + "」：让白底按钮与弹窗轮廓更分明";
            if (key.contains("W")) return "网页显示优化已选「" + label + "」：下次进入该应用网页生效";
            return "应用专属微调已选「" + label + "」：点“完成”后切入该应用生效";
        }
        return "已修改为「" + label + "」并立即生效";
    }
}
