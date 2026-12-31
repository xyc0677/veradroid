package com.veradroid.home;

/**
 * “哪些算后台、能不能清”的唯一一套规则（R57 / 反馈 #449）。面板的“清后台”、电源与时间的“清理后台”、优化机器状态、
 * 后台保留应用（自动）、切换器的“全部关闭”都按这里判断，不再各写一套。纯 Java，tests-jvm/BgRuleTest 直接测。
 *
 * #449 以前不一致的地方：
 *   - 切换器“全部关闭”（关完回到桌面）只跳过 前台服务 / 保持后台 / 非用户应用，其余的照杀（closeSync 不看 importance）；
 *   - “清后台”（Cleaner.kill）除此之外还要求进程 importance ≥ BACKGROUND(400)，有普通后台服务（importance SERVICE = 300，
 *     掌阅的 ServiceDownloadNC、微信读书的推送 / 同步服务都是）就“有服务在跑，不动”，一个都没停，于是报“后台没有可以清理的应用”。
 *   - “清掉了没有”两边都按“包名还有没有进程”数，但隔的时间不同（清后台 800 ms，全部关闭 300 ms）。有粘性后台服务的应用
 *     （START_STICKY：下载、同步）被结束后一两秒系统就为服务重新拉起一个小进程：清后台数的时候它已经回来了，算“没清掉”；
 *     全部关闭数得早，算“关掉了”。模拟器（kv-5136，0.9.160 原版桌面）微信读书带着后台服务：清后台报“后台没有可以清理的应用”，
 *     其实两个进程都已经结束、被重新拉起（进程号变了）。现在两边都按进程号数（ended，看 /proc/<pid>，最多等 3 秒）：原来的进程都退出了就算清掉。
 *   同一台机器上，同样两个阅读器，“清后台”说没得清、“全部关闭”回到桌面时却清掉两个、约 150 MB。
 * 现在两边一样：只有 前台（正在用的那个）、非用户应用（系统 / VeraHome / 输入法）、标了保持后台的、在跑前台服务的（听书、
 * 音乐、朗读、下载通知）不清；普通后台服务不再算“正在用”。自动清理多一条：还看得见（importance < SERVICE：可见 / 可感知，
 * 刚换下去、新应用还没画出来的那一刻）的先不动，隔 3 秒再试；用户点的（切换器关一个 / 全部关闭，任务已经拿掉）不看这条。
 */
final class BgRule {
    private BgRule() { }

    /** 判断结果：CLEAN = 可以清；其余是留下的原因（写日志用）。 */
    static final int CLEAN = 0, FRONT = 1, NOT_USER = 2, KEEP = 3, FG_SERVICE = 4;
    static final String[] WHY = { "clean", "front", "not a user app", "保持后台", "foreground service" };

    /** android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE（7.1 = 300）。比它小 = 前台 / 可见 / 可感知。 */
    static final int IMPORTANCE_SERVICE = 300;

    /**
     * 一个有进程活着的应用算不算“可以清的后台应用”。
     * @param keepPkg 前台（正在用、或打开面板前在用）的那个，可以是 null（在桌面上）
     */
    static int judge(String pkg, String keepPkg, boolean userApp, boolean keepAlive, boolean fgService) {
        if (pkg == null || pkg.length() == 0) return NOT_USER;
        if (pkg.equals(keepPkg)) return FRONT;
        if (!userApp) return NOT_USER;
        if (keepAlive) return KEEP;
        if (fgService) return FG_SERVICE;
        return CLEAN;
    }

    /**
     * 进程现在还能不能结束（judge 已经说可以清以后，动手前再看一眼进程状态）。
     * @param userPicked 用户在切换器里点的关闭：任务已经拿掉，它只是还没来得及从屏幕上下去，不看可见
     */
    static boolean mayEnd(int importance, boolean userPicked) {
        return userPicked || importance >= IMPORTANCE_SERVICE;
    }

    /** 清后台的结果一句话（两种面板、设置页共用；中文原文，上屏时 L.t 按句式翻）。left = 算后台但这次没停掉的。 */
    static String cleanMsg(int stopped, int left, long freedMb) {
        if (stopped == 0 && left == 0) return "后台没有可以清理的应用";
        if (stopped == 0) return left + " 个后台应用正在使用（前台服务或还在显示），没有清理";
        if (left > 0) return "已清理 " + stopped + " 个应用，释放约 " + freedMb + " MB（" + left + " 个正在使用的留下）";
        return "已清理 " + stopped + " 个应用，释放约 " + freedMb + " MB";
    }

    /**
     * 清没清掉：动手前的进程号一个都不在了就算清掉（清后台、切换器关闭共用）。系统随后为“粘性”后台服务重新拉起的新进程
     * （新进程号）不算没清掉。动手前就没有进程的不算。
     */
    static boolean ended(java.util.Set<Integer> before, java.util.Set<Integer> now) {
        if (before == null || before.isEmpty()) return false;
        if (now == null) return true;
        for (Integer p : before) if (now.contains(p)) return false;
        return true;
    }

    // ---------------------------------------------------------------- 可用内存

    /** /proc/meminfo 的全文 → { 可用 MB, 总共 MB }。3.0 老内核没有 MemAvailable 时用 MemFree + Buffers + Cached。读不出是 { -1, -1 }。 */
    static long[] meminfo(String text) {
        long total = -1, avail = -1, free = 0, buffers = 0, cached = 0;
        if (text != null) for (String l : text.split("\n")) {
            if (l.startsWith("MemTotal:")) total = kb(l) / 1024;
            else if (l.startsWith("MemAvailable:")) avail = kb(l) / 1024;
            else if (l.startsWith("MemFree:")) free = kb(l);
            else if (l.startsWith("Buffers:")) buffers = kb(l);
            else if (l.startsWith("Cached:")) cached = kb(l);
        }
        if (total <= 0) return new long[] { -1, -1 };
        if (avail < 0) avail = (free + buffers + cached) / 1024;
        return new long[] { avail, total };
    }

    /** “可用内存 210 MB / 共 493 MB”（中文原文，上屏时 L.t 按句式翻）；读不出是空串。 */
    static String memLine(String meminfoText) {
        long[] m = meminfo(meminfoText);
        return m[1] <= 0 ? "" : "可用内存 " + m[0] + " MB / 共 " + m[1] + " MB";
    }

    private static long kb(String l) {
        try { return Long.parseLong(l.replaceAll("[^0-9]", "")); } catch (NumberFormatException e) { return 0; }
    }
}
