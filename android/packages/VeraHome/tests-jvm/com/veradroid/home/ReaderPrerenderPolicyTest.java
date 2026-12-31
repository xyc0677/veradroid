package com.veradroid.home;

/** ReaderPrerenderPolicy：什么时候放预渲染 / 预解码的内存、哪些机型不预解码插图。 */
public class ReaderPrerenderPolicyTest {
    static int fail;
    static void ok(String what, boolean c) { if (!c) { System.out.println("FAIL " + what); fail++; } }

    public static void main(String[] a) {
        ok("RUNNING_MODERATE keeps", !ReaderPrerenderPolicy.releaseOnTrim(ReaderPrerenderPolicy.TRIM_MEMORY_RUNNING_MODERATE));
        ok("level 0 keeps", !ReaderPrerenderPolicy.releaseOnTrim(0));
        int[] rel = { ReaderPrerenderPolicy.TRIM_MEMORY_RUNNING_LOW, ReaderPrerenderPolicy.TRIM_MEMORY_RUNNING_CRITICAL, ReaderPrerenderPolicy.TRIM_MEMORY_UI_HIDDEN,
            ReaderPrerenderPolicy.TRIM_MEMORY_BACKGROUND, ReaderPrerenderPolicy.TRIM_MEMORY_MODERATE, ReaderPrerenderPolicy.TRIM_MEMORY_COMPLETE };
        for (int l : rel) ok("release at trim level " + l, ReaderPrerenderPolicy.releaseOnTrim(l));
        // 和 android.content.ComponentCallbacks2 的数值一致
        ok("constants", ReaderPrerenderPolicy.TRIM_MEMORY_RUNNING_LOW == 10 && ReaderPrerenderPolicy.TRIM_MEMORY_UI_HIDDEN == 20
            && ReaderPrerenderPolicy.TRIM_MEMORY_RUNNING_CRITICAL == 15 && ReaderPrerenderPolicy.TRIM_MEMORY_COMPLETE == 80);
        long mb = 1024L * 1024;
        ok("512 MB is low", ReaderPrerenderPolicy.lowRam(false, 512 * mb));
        ok("512 MB + low_ram flag is low", ReaderPrerenderPolicy.lowRam(true, 512 * mb));
        ok("1 GB Kindle with ro.config.low_ram=true is not low (every VeraDroid sets the flag)", !ReaderPrerenderPolicy.lowRam(true, 957 * mb));
        ok("unknown total memory: fall back to the flag", ReaderPrerenderPolicy.lowRam(true, 0));
        ok("699 MB is low", ReaderPrerenderPolicy.lowRam(false, 699 * mb));
        ok("700 MB is not low", !ReaderPrerenderPolicy.lowRam(false, 700 * mb));
        ok("1 GB is not low", !ReaderPrerenderPolicy.lowRam(false, 1024 * mb));
        ok("unknown total memory is not low", !ReaderPrerenderPolicy.lowRam(false, 0));
        ok("low RAM: no image prefetch", !ReaderPrerenderPolicy.prefetchImages(true));
        ok("normal: image prefetch", ReaderPrerenderPolicy.prefetchImages(false));
        if (fail == 0) System.out.println("ReaderPrerenderPolicyTest: ok");
        else { System.out.println("ReaderPrerenderPolicyTest: " + fail + " failed"); System.exit(1); }
    }
}
