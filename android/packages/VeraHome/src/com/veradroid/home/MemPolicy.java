package com.veradroid.home;

/** MemClass 的纯 Java 部分（tests-jvm 能直接编译）：总内存不到 700 MB 才算低内存，读不到总内存才看 isLowRamDevice（R56）。 */
final class MemPolicy {
    static final long LOW_BYTES = 700L * 1024 * 1024;

    private MemPolicy() { }

    static boolean lowRam(boolean isLowRamDevice, long totalMemBytes) {
        if (totalMemBytes <= 0) return isLowRamDevice;
        return totalMemBytes < LOW_BYTES;
    }
}
