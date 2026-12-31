package com.veradroid.home;

/**
 * 阅读器后台预渲染 / 预解码占的内存什么时候放（perf/reader，S14）。纯 Java，tests-jvm 的 ReaderPrerenderPolicyTest 测。
 * 下一页的两张 ALPHA_8 位图 + 预解码的一张插图合计约 6–8 MB：离开前台（onStop）、系统喊内存紧（onTrimMemory）就立刻放掉，
 * 回到前台、下一次翻页再重新画；512 MB 机型不预解码插图（只预渲染文字页）。
 */
final class ReaderPrerenderPolicy {
    private ReaderPrerenderPolicy() { }

    /** ComponentCallbacks2 的常量（这里抄数字，纯 Java 测试用不到 android.jar）。 */
    static final int TRIM_MEMORY_RUNNING_MODERATE = 5, TRIM_MEMORY_RUNNING_LOW = 10, TRIM_MEMORY_RUNNING_CRITICAL = 15,
        TRIM_MEMORY_UI_HIDDEN = 20, TRIM_MEMORY_BACKGROUND = 40, TRIM_MEMORY_MODERATE = 60, TRIM_MEMORY_COMPLETE = 80;

    /** onTrimMemory(level)：RUNNING_LOW 及以上（含 RUNNING_CRITICAL、UI_HIDDEN、BACKGROUND、MODERATE、COMPLETE）都放。 */
    static boolean releaseOnTrim(int level) { return level >= TRIM_MEMORY_RUNNING_LOW; }

    /**
     * 低内存机型 = 总内存不到 700 MB（MemClass，R56）（512 MB 的 Kindle 等）。只有读不到总内存时才看 isLowRamDevice：
     * VeraDroid 所有机型（1 GB 的也一样，见 device/veradroid/kindle/class/ram-1g.mk、veradroid_kindle.mk）都设了
     * ro.config.low_ram=true，按它判断的话插图预解码在哪台机器上都不会开。
     */
    static boolean lowRam(boolean isLowRamDevice, long totalMemBytes) {
        return MemPolicy.lowRam(isLowRamDevice, totalMemBytes);   // R56：统一按 MemClass（不到 700 MB）
    }

    /** 能不能在后台先把下一页的插图解码好：低内存机型不做（插图解码一张就是几 MB）。 */
    static boolean prefetchImages(boolean lowRam) { return !lowRam; }
}
