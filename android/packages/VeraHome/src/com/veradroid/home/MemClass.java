package com.veradroid.home;

import android.app.ActivityManager;
import android.content.Context;

/**
 * “低内存机型”的统一判断（R56）：总内存不到 700 MB 才算（512 MB 的 Kindle 等），读不到总内存才看 isLowRamDevice。
 * VeraDroid 所有机型（1 GB、Scribe 4 GB 也一样，见 device/veradroid/kindle/class/ram-1g.mk）都设了 ro.config.low_ram=true，
 * 直接按 isLowRamDevice 判断，大内存机型也会被当成 512 MB：阅读器不预解码插图、#444 Scribe 漫画只缓存 1 屏、
 * 桌面切后台就清封面缓存。所有地方都走这里（tests/lowram-test.sh 检查别处不再直接调 isLowRamDevice）。
 */
final class MemClass {
    private static volatile int cached = -1;

    private MemClass() { }

    static boolean lowRam(Context c) {
        int v = cached;
        if (v >= 0) return v == 1;
        boolean low = false;
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            low = MemPolicy.lowRam(am.isLowRamDevice(), mi.totalMem);
        } catch (Throwable ignored) { }
        cached = low ? 1 : 0;
        return low;
    }
}
