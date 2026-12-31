// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.List;

/** Switch between the apps that are running (recent tasks), or go to the home screen. */
public class SwitcherActivity extends Activity {
    /** 包名 -> 名称 / 图标，进程内缓存。应用更新后名称图标可能变：装卸应用时 HomeActivity 会清掉。 */
    static final java.util.Map<String, String> LABELS = new java.util.HashMap<String, String>();
    static final java.util.Map<String, android.graphics.drawable.Drawable.ConstantState> ICONS = new java.util.HashMap<String, android.graphics.drawable.Drawable.ConstantState>();
    private static long iconsThemeVer = -1;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        w.setWindowAnimations(0);
        w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);   // no dark shade behind (e-ink: it would show as a gray block)
        setFinishOnTouchOutside(true);

        LinearLayout root = new LinearLayout(this);
        this.root = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setPadding(Ui.dp(this, 18), Ui.dp(this, 14), Ui.dp(this, 18), Ui.dp(this, 14));
        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.addView(new Icons.IconView(this, Icons.Kind.SWITCH), new LinearLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 30)));
        android.widget.TextView ht = Ui.text(this, "切换应用", 22, true);
        ht.setPadding(Ui.dp(this, 10), 0, 0, 0);
        hd.addView(ht);
        root.addView(hd);
        root.addView(Ui.rule(this, 2, Color.BLACK));
        blk = Blocks.on(this);
        if (blk) {   // 第十四轮：去掉图标和粗黑线，宋体常规标题 + 右边一行小字（有几个在后台），下面一条细线，和设置页的页头一个样子
            hd.removeAllViews();
            ht = Ui.text(this, "切换应用", 26, false);
            Fonts.title(ht);
            hd.addView(ht, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            countLabel = Ui.text(this, "", 13, false);
            hd.addView(countLabel);
            hd.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 10));
            root.removeViewAt(1);
            root.addView(Blocks.hair(this));
        }

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView sv = blk ? new PageScrollView(this) : new ScrollView(this);
        sv.addView(list);
        // 列表可以长过一屏（一页一页翻）；底下的内存和“全部关闭”固定在列表下面，不跟着翻走（weight：放不下时先压列表）
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        footBox = new LinearLayout(this);
        footBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(footBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        fill();
        if (blk) {   // 方块风格：单子左右留出边，框和投影整个看得见；单子以外是透明的（下面的应用照旧）
            setContentView(Blocks.sheet(this, root));
        } else
        setContentView(root);
        Perf.measure(root, "switcher");
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout list, footBox;
    private android.widget.TextView countLabel;
    private View root;
    private boolean blk;
    private int appCount;

    /** 正在运行的应用 + “桌面”。每次打开都重新取（任务会变），窗口和外框留着复用。 */
    private void fill() {
        long tv = Theme.version();
        if (tv != iconsThemeVer) { ICONS.clear(); iconsThemeVer = tv; }
        list.removeAllViews();
        final PackageManager pm = getPackageManager();
        final ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        final int iconPx = Ui.dp(this, 48);
        int n = 0;
        try {
            @SuppressWarnings("deprecation")
            List<ActivityManager.RecentTaskInfo> tasks = am.getRecentTasks(12, ActivityManager.RECENT_IGNORE_UNAVAILABLE);
            for (final ActivityManager.RecentTaskInfo t : tasks) {
                if (t.baseIntent == null) continue;
                ComponentName cn = t.baseIntent.getComponent();
                if (cn == null) continue;
                String pkg = cn.getPackageName();
                if (pkg.equals(getPackageName())) {
                    if (cn.getClassName().equals(ReaderActivity.class.getName()) && reader(am, t)) n++;
                    continue;
                }
                String label = LABELS.get(pkg);
                android.graphics.drawable.Drawable icon = null;
                android.graphics.drawable.Drawable.ConstantState cs = ICONS.get(pkg);
                if (label == null || cs == null) {
                    // 第一次见到这个应用才去问 PackageManager、解码图标；之后用进程里缓存的（切换器每次打开都要快）
                    try {
                        if (label == null) {
                            label = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
                            LABELS.put(pkg, label);
                        }
                        java.io.File cf = Theme.iconFile(pkg);
                        android.graphics.Bitmap cb = cf != null ? Theme.decodeAtLeast(cf, iconPx) : null;
                        icon = cb != null ? new android.graphics.drawable.BitmapDrawable(getResources(), cb) : pm.getApplicationIcon(pkg);
                        if (icon != null && icon.getConstantState() != null) ICONS.put(pkg, icon.getConstantState());
                    } catch (Exception ignored) { if (label == null) label = pkg; }
                } else icon = cs.newDrawable(getResources());
                final Intent open = new Intent(t.baseIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                final int id = t.id;
                final String tpkg = pkg;
                // 关闭用 persistentId：开机从磁盘恢复、还没起来过的任务 id 是 -1（7.1 getRecentTasks），removeTask 要的是 persistentId
                list.addView(item(label, null, icon, tpkg, t.persistentId, new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        // 和桌面点图标一样：先让宿主换好这个应用的显示参数 / 显示密度、显示桥挡住纯色的启动窗口，再把任务调到前面
                        // （以前只靠任务栈通知，宿主晚 0.1–5 秒才知道；多看要换密度，阅读页会先按旧密度重建一次、再重建一次）
                        if (AppProf.host()) { HostService.launchedPkg = tpkg; AppProf.launching(tpkg); }
                        AppFont.forForeground(SwitcherActivity.this, tpkg, null);
                        try {
                            if (id >= 0) am.moveTaskToFront(id, 0);
                            else startActivity(open);
                        } catch (Exception e) {
                            try { startActivity(open); }
                            catch (Throwable t2) { VeraToast.show(SwitcherActivity.this, "无法打开此应用"); }
                        }
                        leave();
                    }
                }));
                n++;
            }
        } catch (Throwable ignored) { }
        if (n == 0) {
            android.widget.TextView none = Ui.text(this, "没有正在运行的应用", 18, false);
            none.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 20));
            list.addView(none);
        }
        list.addView(item("桌面", Icons.Kind.HOME, null, null, -1, new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(HomeActivity.homeIntent(SwitcherActivity.this));
                leave();
            }
        }));
        appCount = n;
        count();
        footBox.removeAllViews();
        footBox.addView(footer(n));
    }

    // ------------------------------------------------------------------ 关闭 / 锁 / 全部关闭

    /**
     * 底下一行：左边“可用 / 总内存”，右边“全部关闭”。点垃圾桶不问，锁着的留下，关完回桌面。
     * 内存只在打开切换器、关掉一个应用以后各读一次（/proc/meminfo），不定时刷新。
     */
    private void count() {
        if (countLabel != null) countLabel.setText(L.t(appCount > 0 ? appCount + " 个在后台" : ""));
    }

    private View footer(int apps) {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.HORIZONTAL);
        f.setGravity(Gravity.CENTER_VERTICAL);
        f.setPadding(0, Ui.dp(this, 12), 0, 0);
        mem = Ui.text(this, memLine(), blk ? 13 : 15, false);
        f.addView(mem, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (apps > 0) {
            View.OnClickListener all = new View.OnClickListener() { @Override public void onClick(View v) { closeAll(); } };
            f.addView(blk ? Blocks.button(this, "全部关闭", false, all) : Ui.button(this, "全部关闭", 16, false, all));
        }
        return f;
    }

    private android.widget.TextView mem;

    /** 和面板同一行（Cleaner.memLine / BgRule.memLine）。 */
    static String memLine() { return Cleaner.memLine(); }

    /** 自带阅读器（#732）：和别的应用一样列出来，名字用正在看的书。 */
    private boolean reader(final ActivityManager am, final ActivityManager.RecentTaskInfo t) {
        String title = ReaderActivity.liveTitle();
        if (title == null) {
            // 页面已经不在了（桌面进程重启过）：那本书还在就能点回去；书没了就是一条点不开的空记录，拿掉
            String p = BootResume.lastBook(this);
            if (p == null || !new java.io.File(p).exists()) { removeTask(t.persistentId); return false; }
            title = ReaderActivity.titleOf(this, p);
        }
        final int id = t.id;
        list.addView(item(title != null ? title : "本地阅读器", Icons.Kind.BOOK, null, getPackageName(), t.persistentId, new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    if (id >= 0) am.moveTaskToFront(id, 0);
                    else startActivity(new Intent(SwitcherActivity.this, ReaderActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
                } catch (Throwable e) { VeraToast.show(SwitcherActivity.this, "无法打开此应用"); }
                leave();
            }
        }));
        return true;
    }

    /** 切换器正底下就是阅读器（在书里打开的切换器）：点叉那一刻看最近任务里除切换器外的第一条。getRunningTasks 的先后靠不住（实测排在别的应用后面）。 */
    private boolean overReader() {
        StringBuilder sb = new StringBuilder();
        boolean r = false, first = true;
        try {
            @SuppressWarnings("deprecation")
            List<ActivityManager.RecentTaskInfo> l = ((ActivityManager) getSystemService(ACTIVITY_SERVICE)).getRecentTasks(4, 0);
            for (ActivityManager.RecentTaskInfo t : l) {
                ComponentName cn = t.baseIntent == null ? null : t.baseIntent.getComponent();
                sb.append(cn == null ? "?" : cn.getShortClassName()).append(' ');
                if (cn == null || cn.getClassName().equals(SwitcherActivity.class.getName())) continue;
                if (first) r = cn.getClassName().equals(ReaderActivity.class.getName());
                first = false;
            }
        } catch (Throwable t) { sb.append(t); }
        android.util.Log.i("VeraHome", "switcher: close reader, tasks " + sb + "over=" + r);
        return r;
    }

    /** 正底下的那本书被叉掉了：点空白 / 按返回时没有东西可以露出来，回桌面（以前卡在白底弹窗上，或者露出一个不相干的旧页面）。 */
    private boolean underGone;

    /** 已经去别处了（点了某个应用 / 桌面）：关掉切换器，不再自己回桌面。 */
    private void leave() { underGone = false; finish(); }

    /** 这个应用能不能在切换器里关：VeraHome、输入法、系统应用不关（关了也会马上被拉起来）。 */
    private boolean closable(String pkg) {
        return pkg != null && !pkg.equals(getPackageName()) && Cleaner.userApp(this, pkg);
    }

    /** 关掉一个应用：把它的任务从最近任务里拿掉，再在后台结束它的进程（和“清后台”同一套：有前台服务的不杀）。 */
    private void close(final String pkg, int taskId, View row) {
        final boolean own = pkg.equals(getPackageName());   // 自带阅读器：只关那一页，桌面自己的进程不动
        if (own && overReader()) underGone = true;
        if (!own || !ReaderActivity.closeLive()) removeTask(taskId);   // 阅读器自己关掉时，最近任务里的那条跟着没了（autoRemoveFromRecents）
        if (row != null && row.getParent() == list) {
            list.removeView(row);
            appCount = Math.max(0, appCount - 1);
            count();
            if (appCount == 0) {
                android.widget.TextView none = Ui.text(this, "没有正在运行的应用", 18, false);
                none.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 20));
                list.addView(none, 0);
                footBox.removeAllViews();
                footBox.addView(footer(0));
            }
        }
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() { @Override public void run() {
            if (!own) Cleaner.closeSync(SwitcherActivity.this, pkg);
            h.post(new Runnable() { @Override public void run() { if (mem != null) mem.setText(L.t(memLine())); } });
        } }, "VeraSwitchClose").start();
    }

    /** 全部关闭：锁着的（保持后台）和正在运行前台服务的留下，其余的关掉，然后回桌面，关完报一句关了几个、多出多少内存。 */
    private void closeAll() {
        final ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        final java.util.List<String> pkgs = new java.util.ArrayList<String>();
        final java.util.Map<String, java.util.Set<Integer>> pidsBefore = new java.util.HashMap<String, java.util.Set<Integer>>();
        final long before = Cleaner.memAvailableMb();   // 拿掉任务之前量：拿掉任务时系统已经会放掉一部分
        final java.util.Set<String> fgSvcs = Cleaner.foregroundServicePackages(this);
        final java.util.Set<String> fgPkgs = new java.util.HashSet<String>();
        try {
            @SuppressWarnings("deprecation")
            List<ActivityManager.RecentTaskInfo> tasks = am.getRecentTasks(24, ActivityManager.RECENT_IGNORE_UNAVAILABLE);
            for (ActivityManager.RecentTaskInfo t : tasks) {
                if (t.baseIntent == null || t.baseIntent.getComponent() == null) continue;
                String pkg = t.baseIntent.getComponent().getPackageName();
                if (pkg.equals(getPackageName()) && t.baseIntent.getComponent().getClassName().equals(ReaderActivity.class.getName())) {
                    if (!ReaderActivity.closeLive()) removeTask(t.persistentId);
                    continue;
                }
                // 和“清后台”同一套判断（BgRule，R57 / #449）：保持后台、非用户应用、前台服务的留下
                int why = pkg.equals(getPackageName()) ? BgRule.NOT_USER : Cleaner.judge(this, pkg, null, fgSvcs);
                if (why == BgRule.FG_SERVICE) { fgPkgs.add(pkg); continue; }
                if (why != BgRule.CLEAN) continue;
                // 先记下进程号再拿掉任务：拿掉任务时系统会顺手结束没有服务的进程，之后再看“在不在跑”就数不到（R57）
                if (!pkgs.contains(pkg)) { pkgs.add(pkg); pidsBefore.put(pkg, Cleaner.pids(this, pkg)); }
                removeTask(t.persistentId);   // 恢复出来的任务 t.id 是 -1
            }
        } catch (Throwable ignored) { }
        final int fgKept = fgPkgs.size();
        final android.content.Context app = getApplicationContext();
        startActivity(HomeActivity.homeIntent(this));   // MAIN / HOME: the existing home task (perf/general a357cf1)
        leave();
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() { @Override public void run() {
            int n = 0, stillKept = 0;
            for (String p : pkgs) {
                java.util.Set<Integer> b = pidsBefore.get(p);
                if (b == null || b.isEmpty()) continue;   // 本来就没有进程：只是一条最近任务记录
                if (Cleaner.closeSync(app, p, b)) n++;
                else stillKept++;
            }
            final int closed = n;
            final int kept = fgKept + stillKept;
            final long freed = Math.max(0, Cleaner.memAvailableMb() - before);
            h.post(new Runnable() { @Override public void run() {
                String msg;
                if (pkgs.isEmpty() && kept == 0) msg = "没有可以关闭的应用（锁着的不关）";
                else if (closed == 0 && kept > 0) msg = kept + " 个应用正在运行前台服务，未强制关闭";
                else if (closed == 0) msg = "已清理 " + pkgs.size() + " 条最近任务记录";
                else if (kept > 0) msg = "已关闭 " + closed + " 个应用（" + kept + " 个有前台服务未关），多出约 " + freed + " MB 内存";
                else msg = "已关闭 " + closed + " 个应用，多出约 " + freed + " MB 内存";
                VeraToast.show(app, msg);
            } });
        } }, "VeraSwitchCloseAll").start();
    }

    /** IActivityManager.removeTask（7.1 隐藏接口，要 REMOVE_TASKS，VeraHome 是平台签名）。 */
    private static void removeTask(int taskId) {
        if (taskId < 0) return;
        try {
            Object amn = Class.forName("android.app.ActivityManagerNative").getMethod("getDefault").invoke(null);
            amn.getClass().getMethod("removeTask", int.class).invoke(amn, taskId);
        } catch (Throwable t) { android.util.Log.w("VeraHome", "switcher removeTask " + taskId + ": " + t); }
    }

    /** 切换器常驻（singleInstance）：关掉时把它的任务放到后面，下次打开回到这个实例，只重新填列表。 */
    @Override public void finish() {
        if (underGone) { underGone = false; startActivity(HomeActivity.homeIntent(this)); }
        if (!moveTaskToBack(true)) super.finish();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        underGone = false;
        if (blk != Blocks.on(this)) { recreate(); return; }
        Perf.measure(root, "switcher (reused)");
        fill();
    }

    private View item(String label, Icons.Kind kind, android.graphics.drawable.Drawable icon, final String pkg, final int taskId, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        if (kind != null) {
            // 和应用图标同宽（48dp 的格子里画 32dp 的线条图标），名字才对得齐
            android.widget.FrameLayout ib = new android.widget.FrameLayout(this);
            ib.addView(new Icons.IconView(this, kind), new android.widget.FrameLayout.LayoutParams(Ui.dp(this, 32), Ui.dp(this, 32), Gravity.CENTER));
            r.addView(ib, new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)));
        }
        if (icon != null) {
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(icon);
            r.addView(iv, new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)));
        }
        android.widget.TextView t = Ui.text(this, label, blk ? 19 : 22, false);   // 第十四轮：应用名常规字重（以前方块风格一行行粗体）
        t.setPadding(Ui.dp(this, (icon != null || kind != null) ? 16 : 0), 0, 0, 0);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.setOnClickListener(l);
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final boolean reader = getPackageName().equals(pkg);   // 自带阅读器：能关，没有“保持后台”这回事
        if (reader || closable(pkg)) {
            // 锁 = 保持后台（和应用长按菜单里的是同一个开关）：点一下就换，不问；锁着的不会被“全部关闭”和自动清理关掉
            final View lock = Icons.bar(this, Cleaner.keepAlive(this, pkg) ? Icons.Kind.LOCK : Icons.Kind.UNLOCK, 26, null);
            lock.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                boolean on = !Cleaner.keepAlive(SwitcherActivity.this, pkg);
                Cleaner.setKeepAlive(SwitcherActivity.this, pkg, on);
                ((Icons.IconView) ((ViewGroup) lock).getChildAt(0)).setKind(on ? Icons.Kind.LOCK : Icons.Kind.UNLOCK);
            } });
            lock.setContentDescription("锁定");
            if (!reader) r.addView(lock);
            View x = Icons.bar(this, Icons.Kind.CLOSE, 26, new View.OnClickListener() {
                @Override public void onClick(View v) { close(pkg, taskId, box); }
            });
            x.setContentDescription("关闭");
            LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            xl.leftMargin = Ui.dp(this, 6);
            r.addView(x, xl);
        }
        box.addView(r);
        box.addView(blk ? Blocks.hair(this) : Ui.rule(this, 1, Color.BLACK));
        if (blk) { r.setClickable(true); Blocks.fast(r); }
        return box;
    }
}
