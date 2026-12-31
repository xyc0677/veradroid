package com.veradroid.home;

import java.io.File;
import java.util.HashSet;
import java.util.Set;

/**
 * 宿主的“点屏幕两侧翻页”（应用优化里的 TAPZONE，veradroid-input 的 tap zones，反馈 #414–416）：前台应用开了这项时，
 * 屏幕左右两侧的短按变成翻页键，点按本身不给应用。可桌面自己盖在应用上面的窗口（下拉面板、锁屏密码）不换前台包名，
 * 它们两侧的按钮也会被吃掉：这些窗口开着时放一个标记文件 /dev/kfb/home/tzoff（宿主 $X/home，只有桌面能写），
 * veradroid-input 看到就不转换。进程死了留下的标记：下次启动 HostService 时清掉；30 分钟以上的旧标记 veradroid-input 也不认。
 * 只在主线程调；文件在 tmpfs 上，建 / 删都是一次系统调用。
 */
final class TapZones {
    private TapZones() { }
    private static final Set<String> OWNERS = new HashSet<String>();
    static final String MARK = HostLink.KFB + "home/tzoff";

    /** owner 的窗口盖上（on）/ 撤掉。盖上时总是重写一次（刷新时间）。 */
    static synchronized void cover(String owner, boolean on) {
        if (on) OWNERS.add(owner); else if (!OWNERS.remove(owner)) return;
        File f = new File(MARK);
        try {
            if (!OWNERS.isEmpty()) HostLink.writeAtomic(f, "1\n".getBytes("UTF-8"));
            else f.delete();
        } catch (Throwable ignored) { }
    }

    /** HostService 启动：上一个进程留下的标记作废。 */
    static synchronized void reset() {
        OWNERS.clear();
        try { new File(MARK).delete(); } catch (Throwable ignored) { }
    }
}
