// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;

/**
 * 后台清理。两种用法，同一套规则：
 *
 * 1. 自动（后台保留应用，键 bg_keep：0 / 1 / 2 / 3 / 4 = 不限，默认 1）：一个用户自己装的应用到了前台，
 *    3 秒后（不和它的启动抢）看后台还活着几个用户应用，超过 N 个就把最久没用的那几个停掉。
 * 2. 手动（面板的“清后台”、电源与时间的“清理后台”）：除了前台那个，后台的用户应用全部停掉，报告清了几个、多出多少内存。
 *
 * 哪些算后台、能不能清只看 BgRule（切换器的“全部关闭”也是它，R57 / #449）：不动 VeraHome、Vera 输入法、系统应用和服务、
 * 前台的应用、标了“保持后台”的应用（应用长按 → 保持后台，键 bgkeep_<包名>）、在跑前台服务的应用（听书、音乐、下载通知）。
 * 普通后台服务（推送、同步、下载）不算在用，照清。用 killBackgroundProcesses，停不掉的用 killUid（见 kill），不用 forceStop：
 * 闹钟、通知、同步不会被清掉；还看得见的（刚换下去）先不动。前台应用的变化来自 HostService 的 TaskStackListener（不轮询）。
 * 每次的决定都写到 logcat（标签 VeraHome，“bgclean …”）。
 */
final class Cleaner {
    /** stopped = 真的停掉了几个；left = 算后台、但这次没停掉的（还看得见 / 刚起了前台服务）；freedMb = MemAvailable 多了几 MB。 */
    interface Done { void done(int stopped, int left, long freedMb); }

    private Cleaner() { }

    static final String LIMIT_KEY = "bg_keep";
    static final String[] LIMIT_L = { "0 个", "1 个", "2 个", "3 个", "不限" };
    private static final String TAG = "VeraHome";

    /** 用户没选过时的默认：957 MB 的机型（PW6 / KS）2 个，512 MB 机型 1 个。一台 PW6 测试机实测（loop0 直读写，桌面 → 微信读书 → 多看 →
     *  静读天下 轮换 3 轮，docs/jank.md 6 节）：1 个 14.7 s / 轮、每次切换读盘中位 171 MB；2 个 8.4 s、24 MB；3 个 8.7 s、23 MB；
     *  MemAvailable 最低 309 / 332 / 316 MB，三种都没有 lmkd / 内核 OOM 杀进程。 */
    static int defaultLimit() {
        long kb = 0;
        try {
            BufferedReader r = new BufferedReader(new FileReader("/proc/meminfo"));
            try {
                String l;
                while ((l = r.readLine()) != null) if (l.startsWith("MemTotal:")) { kb = Long.parseLong(l.replaceAll("[^0-9]", "")); break; }
            } finally { r.close(); }
        } catch (Throwable ignored) { }
        return kb > 0 && kb < 700 * 1024 ? 1 : 2;
    }

    /** 后台最多留几个用户应用；-1 = 不限。 */
    static int limit(Context c) {
        int i = defaultLimit();
        try { i = Store.prefs(c, "home").getInt(LIMIT_KEY, i); } catch (Throwable ignored) { }
        return i >= 4 ? -1 : Math.max(0, i);
    }

    static boolean keepAlive(Context c, String pkg) {
        boolean local = false;
        try { local = Store.prefs(c, "home").getBoolean("bgkeep_" + pkg, false); } catch (Throwable ignored) { }
        return local || Boolean.TRUE.equals(AppProf.keepAliveOverride(pkg));
    }

    static void setKeepAlive(Context c, String pkg, boolean on) {
        try { Store.prefs(c, "home").edit().putBoolean("bgkeep_" + pkg, on).apply(); } catch (Throwable ignored) { }
        AppProf.setKeepAlive(pkg, on);
    }

    /** 用户自己装的应用（不是系统应用、不是我们自己的）。 */
    static boolean userApp(Context c, String pkg) {
        if (pkg == null || pkg.length() == 0 || pkg.equals(c.getPackageName()) || pkg.startsWith("com.veradroid.") || pkg.equals("android") || pkg.startsWith("com.android.")) return false;
        try {
            ApplicationInfo ai = c.getPackageManager().getApplicationInfo(pkg, 0);
            return (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0 && ai.uid >= Process.FIRST_APPLICATION_UID;
        } catch (PackageManager.NameNotFoundException e) { return false; }
    }

    // ------------------------------------------------------------------ 自动

    /** 用户应用最近到过前台的顺序（最近的在最前）。进程内记着；HostService 重启后从头记（没记过的算最久）。 */
    private static final LinkedList<String> recent = new LinkedList<String>();
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static volatile String front;   // read by the VeraBgClean thread
    private static Context appCtx;
    private static final Runnable enforce = new Runnable() { @Override public void run() { enforceNow(); } };

    /** 前台应用变了（HostService 调）。 */
    static void onForeground(Context c, String pkg) {
        appCtx = c.getApplicationContext();
        front = pkg;
        if (!userApp(c, pkg)) return;   // 回到桌面 / 我们自己的页面 / 系统界面：不清理（只在用户应用到前台时）
        recent.remove(pkg);
        recent.addFirst(pkg);
        while (recent.size() > 40) recent.removeLast();
        ui.removeCallbacks(enforce);
        ui.postDelayed(enforce, 3000);
    }

    private static void enforceNow() {
        final Context c = appCtx;
        final int n = c == null ? -1 : limit(c);
        if (n < 0) return;
        final String fg = front;
        final List<String> rec = new ArrayList<String>(recent);   // 主线程上拷一份，后台线程只读拷贝
        new Thread(new Runnable() { @Override public void run() {
            List<String> bg = backgroundUserApps(c, fg);
            // 按最近用过排：记过的按记的顺序，没记过的放最后（最久）
            List<String> order = new ArrayList<String>();
            for (String p : rec) if (bg.contains(p)) order.add(p);
            for (String p : bg) if (!order.contains(p)) order.add(p);
            if (order.size() <= n) { Log.i(TAG, "bgclean: front=" + fg + " background=" + order + " limit=" + n + " -> nothing to stop"); return; }
            List<String> stop = order.subList(n, order.size());
            Log.i(TAG, "bgclean: front=" + fg + " background=" + order + " limit=" + n + " -> stop " + stop);
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            // 刚被换下去的应用在新应用画出来之前还算“看得见”，系统不让杀（模拟器上 Anki 第一次打开要十几秒）：
            // 停不掉就隔 3 秒再试，最多三次；还活着就是有前台服务之类，随它
            List<String> left = new ArrayList<String>(stop);
            for (int round = 0; round < 3 && !left.isEmpty(); round++) {
                if (round > 0) { try { Thread.sleep(3000); } catch (InterruptedException e) { return; } }
                if (front != null && !front.equals(fg)) { Log.i(TAG, "bgclean: front changed to " + front + ", stop retrying"); return; }
                for (String p : left) kill(am, p, false);
                try { Thread.sleep(500); } catch (InterruptedException e) { return; }
                Set<String> still = runningPackages(c);
                List<String> next = new ArrayList<String>();
                for (String p : left) if (still.contains(p)) next.add(p);
                left = next;
            }
            Log.i(TAG, "bgclean: done" + (left.isEmpty() ? "" : ", still running (left alone): " + left));
        } }, "VeraBgClean").start();
    }

    // ------------------------------------------------------------------ 手动

    /** 除了 keepPkg（前台那个）以外，后台的用户应用全部停掉。回调在主线程：停了几个、留下几个、MemAvailable 多了几 MB。 */
    static void run(final Context c, final String keepPkg, final Done cb) {
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override public void run() {
                long before = memAvailableMb();
                final int[] left = new int[1];
                final int n = cleanSync(c, keepPkg, left);
                final long freed = Math.max(0, memAvailableMb() - before);
                if (cb != null) h.post(new Runnable() { @Override public void run() { cb.done(n, left[0], freed); } });
            }
        }, "VeraCleaner").start();
    }

    static int cleanSync(Context c, String keepPkg) { return cleanSync(c, keepPkg, null); }

    /** 同上，在调用的线程里做完（不要在主线程调）：返回真的停掉了几个；leftOut[0] = 算后台但没停掉的个数。 */
    static int cleanSync(Context c, String keepPkg, int[] leftOut) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        List<String> victims = backgroundUserApps(c, keepPkg);
        Log.i(TAG, "bgclean manual: front=" + keepPkg + " stop " + victims);
        if (victims.isEmpty()) return 0;
        java.util.Map<String, Set<Integer>> before = new java.util.HashMap<String, Set<Integer>>();
        for (String p : victims) before.put(p, pids(c, p));
        for (String p : victims) kill(am, p, false);
        // 等原来的进程真的退出（大应用放内存要一会儿，慢的机器上 1 秒多）：最多 3 秒，全退了就不再等
        for (int i = 0; i < 10; i++) {
            try { Thread.sleep(300); } catch (InterruptedException ignored) { }
            boolean all = true;
            for (String p : victims) if (!BgRule.ended(before.get(p), alive(before.get(p)))) { all = false; break; }
            if (all) break;
        }
        int stopped = 0, left = 0;
        // 按进程号算（BgRule.ended）：原来的进程都没了就算清掉了。有“粘性”后台服务的应用（START_STICKY）一两秒后会被系统
        // 重新拉起一个只跑服务的小进程，按包名看“还在跑”就会把真清掉的也算成没清（模拟器实测微信读书 :seg）
        for (String p : victims) if (BgRule.ended(before.get(p), alive(before.get(p)))) stopped++; else { left++; Log.i(TAG, "bgclean: " + p + " still running (visible / foreground service) - left alone; pids " + before.get(p) + " alive " + alive(before.get(p)) + " now " + pids(c, p)); }
        if (leftOut != null && leftOut.length > 0) leftOut[0] = left;
        return stopped;
    }

    /**
     * 用户在切换应用里点了“关闭”：任务已经拿掉了，这里结束它的进程（不在主线程调）。先 killBackgroundProcesses，还活着的
     * 再 killUid（只是进程没了，不是“强行停止”：闹钟、通知、同步还在）；有前台服务的不动。不看“保持后台”（用户点的就是它）。
     * 返回进程是不是没了。
     */
    static boolean closeSync(Context c, String pkg) { return closeSync(c, pkg, null); }

    /** 同上；pidsBefore = 拿掉任务之前记下的进程号（拿掉任务时系统可能已经顺手结束了进程，之后再看就“没在跑”，数不到）。 */
    static boolean closeSync(Context c, String pkg, Set<Integer> pidsBefore) {
        if (pkg == null || !userApp(c, pkg)) return false;
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        Log.i(TAG, "switcher close: " + pkg);
        if (pkg.equals(front)) front = null;   // 切换器盖在它上面：任务已经拿掉，它不再是前台
        Set<Integer> before = pidsBefore != null && !pidsBefore.isEmpty() ? pidsBefore : pids(c, pkg);
        if (before.isEmpty()) return false;
        // 任务已经拿掉，但切换器是盖在它上面的半屏窗口，它的 Activity 要等切换器走了才销毁，这之前它的进程还算“前台”，
        // 所以这里不按 importance 判断。用户点的就是关它；只有在跑前台服务（音乐、下载、朗读）的不动。
        try {
            List<ActivityManager.RunningServiceInfo> svcs = am.getRunningServices(200);
            if (svcs != null) for (ActivityManager.RunningServiceInfo si : svcs)
                if (si.foreground && si.service != null && pkg.equals(si.service.getPackageName())) {
                    Log.i(TAG, "switcher close: " + pkg + " runs a foreground service - process left alone");
                    return false;
                }
        } catch (Throwable ignored) { }
        try { am.killBackgroundProcesses(pkg); } catch (Throwable t) { Log.w(TAG, "switcher close: " + pkg + ": " + t); }
        try { Thread.sleep(300); } catch (InterruptedException ignored) { }
        try {
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            int uid = -1;
            if (procs != null) for (ActivityManager.RunningAppProcessInfo p : procs)
                if (p.pkgList != null && java.util.Arrays.asList(p.pkgList).contains(pkg)) uid = p.uid;
            if (uid >= Process.FIRST_APPLICATION_UID) {
                Object amn = Class.forName("android.app.ActivityManagerNative").getMethod("getDefault").invoke(null);
                amn.getClass().getMethod("killUid", int.class, int.class, String.class).invoke(amn, uid % 100000, uid / 100000, "VeraHome switcher close");
                Log.i(TAG, "switcher close: " + pkg + " process ended (killUid)");
            }
        } catch (Throwable t) { Log.w(TAG, "switcher close killUid " + pkg + ": " + t); }
        for (int i = 0; i < 7; i++) {   // 最多 2 秒等原来的进程退出
            try { Thread.sleep(300); } catch (InterruptedException ignored) { }
            if (BgRule.ended(before, alive(before))) break;
        }
        return BgRule.ended(before, alive(before));
    }

    // ------------------------------------------------------------------ 共用

    /** 一个应用算不算可以清的后台应用（BgRule.judge，清后台 / 自动清理 / 切换器全部关闭共用）。fgSvcs = foregroundServicePackages。 */
    static int judge(Context c, String pkg, String keepPkg, Set<String> fgSvcs) {
        boolean user = userApp(c, pkg);
        return BgRule.judge(pkg, keepPkg, user, user && keepAlive(c, pkg), fgSvcs != null && fgSvcs.contains(pkg));
    }

    /** 现在有进程活着、按 BgRule 可以清的应用。 */
    private static List<String> backgroundUserApps(Context c, String fg) {
        List<String> out = new ArrayList<String>();
        Set<String> fgSvcs = foregroundServicePackages(c);
        for (String p : runningPackages(c)) {
            int why = judge(c, p, fg, fgSvcs);
            if (why == BgRule.CLEAN) out.add(p);
            else if (why == BgRule.KEEP || why == BgRule.FG_SERVICE) Log.i(TAG, "bgclean: " + p + " " + BgRule.WHY[why] + " - kept");
        }
        return out;
    }

    /** 当前正在运行前台服务的应用包名集合（听书、音乐、朗读、下载等）。 */
    static Set<String> foregroundServicePackages(Context c) {
        Set<String> out = new HashSet<String>();
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningServiceInfo> svcs = am.getRunningServices(200);
            if (svcs != null) for (ActivityManager.RunningServiceInfo si : svcs)
                if (si.foreground && si.service != null) out.add(si.service.getPackageName());
        } catch (Throwable ignored) { }
        return out;
    }

    /** 这个包现在活着的进程号（一个应用可以有好几个进程，比如微信读书的 :seg）。 */
    static Set<Integer> pids(Context c, String pkg) {
        Set<Integer> out = new HashSet<Integer>();
        try {
            List<ActivityManager.RunningAppProcessInfo> procs = ((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getRunningAppProcesses();
            if (procs != null) for (ActivityManager.RunningAppProcessInfo p : procs)
                if (p.pkgList != null && java.util.Arrays.asList(p.pkgList).contains(pkg)) out.add(p.pid);
        } catch (Throwable ignored) { }
        return out;
    }

    /** 这些进程号里还活着的（看 /proc/<pid>：系统的进程表要等死亡通知到了才更新，慢的机器上晚一秒多）。 */
    static Set<Integer> alive(Set<Integer> pids) {
        Set<Integer> out = new HashSet<Integer>();
        if (pids != null) for (Integer p : pids) if (new java.io.File("/proc/" + p).exists()) out.add(p);
        return out;
    }

    static Set<String> runningPackages(Context c) {
        Set<String> out = new HashSet<String>();
        try {
            List<ActivityManager.RunningAppProcessInfo> procs = ((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getRunningAppProcesses();
            if (procs != null) for (ActivityManager.RunningAppProcessInfo p : procs) {
                if (p.uid < Process.FIRST_APPLICATION_UID || p.pkgList == null) continue;
                for (String pkg : p.pkgList) out.add(pkg);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /**
     * 停一个后台应用：先 killBackgroundProcesses（7.1 上它只杀“缓存”状态的进程，刚换下去的那个“上一个应用”、有普通后台服务的杀不掉）；
     * 还活着、而且不在用（BgRule.mayEnd：importance ≥ SERVICE，不可见、不可感知、没有前台服务）的，再用 killUid 结束它的进程——
     * 和系统内存不够时杀进程一样，只是进程没了，不是“强行停止”：闹钟、通知、同步、开机广播都还在。
     * 以前这里要 importance ≥ BACKGROUND，有普通后台服务（SERVICE）的一律不动，和切换器“全部关闭”不一致（#449）。
     */
    private static void kill(ActivityManager am, String pkg, boolean userPicked) {
        // never the app in front, also when it came to the front after the list was made (user switched within the 3 s)
        if (pkg.equals(front)) { Log.i(TAG, "bgclean: " + pkg + " is in front now - left alone"); return; }
        try { am.killBackgroundProcesses(pkg); } catch (Throwable t) { Log.w(TAG, "bgclean: " + pkg + ": " + t); }
        try { Thread.sleep(300); } catch (InterruptedException ignored) { }
        try {
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs == null) return;
            int uid = -1;
            boolean mayEnd = true;
            int imp = 0;
            for (ActivityManager.RunningAppProcessInfo p : procs) {
                if (p.pkgList == null || !java.util.Arrays.asList(p.pkgList).contains(pkg)) continue;
                uid = p.uid;
                if (!BgRule.mayEnd(p.importance, userPicked)) { mayEnd = false; imp = p.importance; }
            }
            if (uid < 0) return;   // 已经停了
            if (!mayEnd) { Log.i(TAG, "bgclean: " + pkg + " is visible / has a foreground service (importance " + imp + ") - left alone"); return; }
            if (pkg.equals(front)) { Log.i(TAG, "bgclean: " + pkg + " is in front now - left alone"); return; }
            Object amn = Class.forName("android.app.ActivityManagerNative").getMethod("getDefault").invoke(null);
            amn.getClass().getMethod("killUid", int.class, int.class, String.class).invoke(amn, uid % 100000, uid / 100000, "VeraHome bgclean");
            Log.i(TAG, "bgclean: " + pkg + " process ended (killUid, background only)");
        } catch (Throwable t) { Log.w(TAG, "bgclean killUid " + pkg + ": " + t); }
    }

    /** /proc/meminfo 的可用内存（MB）；3.0 老内核没有 MemAvailable 时回退 MemFree + Buffers + Cached（BgRule.meminfo）。 */
    static long memAvailableMb() { return Math.max(0, BgRule.meminfo(meminfoText())[0]); }

    /** 面板 / 切换器底下那行“可用内存 210 MB / 共 493 MB”（容器里的 /proc/meminfo 就是 Kindle 整机的）。 */
    static String memLine() { return BgRule.memLine(meminfoText()); }

    private static String meminfoText() {
        StringBuilder sb = new StringBuilder();
        try {
            BufferedReader r = new BufferedReader(new FileReader("/proc/meminfo"));
            try {
                String l;
                int n = 0;
                while ((l = r.readLine()) != null && n++ < 12) sb.append(l).append('\n');   // 要的几行都在最前面
            } finally { r.close(); }
        } catch (Throwable ignored) { }
        return sb.toString();
    }

    /**
     * 当前前台正在使用的第三方应用包名；若当前前台是 VeraHome（桌面等）则返回 null。
     * 仅跳过拥有独立任务的覆盖页（PanelActivity / SettingsActivity / SwitcherActivity），
     * 遇到 HomeActivity 或本包其他页面即视为当前在桌面/本应用内，不再下探到已退至后台的第三方任务。
     */
    @SuppressWarnings("deprecation")
    static String foregroundApp(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(4);
            if (tasks == null) return null;
            String self = c.getPackageName();
            for (ActivityManager.RunningTaskInfo t : tasks) {
                if (t.topActivity == null) continue;
                String pkg = t.topActivity.getPackageName();
                if (!pkg.equals(self)) return pkg;
                String cls = t.topActivity.getClassName();
                if (cls != null && (cls.endsWith(".PanelActivity") || cls.endsWith(".SettingsActivity") || cls.endsWith(".SwitcherActivity"))) continue;
                return null;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /** The app the user was in before opening the panel (the task under the panel). */
    @SuppressWarnings("deprecation")
    static String previousApp(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            for (ActivityManager.RunningTaskInfo t : am.getRunningTasks(4)) {
                if (t.topActivity == null) continue;
                String pkg = t.topActivity.getPackageName();
                if (!pkg.equals(c.getPackageName())) return pkg;
            }
        } catch (Throwable ignored) { }
        return null;
    }
}
