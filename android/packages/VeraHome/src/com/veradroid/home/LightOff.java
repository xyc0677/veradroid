package com.veradroid.home;

import android.content.Context;

/**
 * 面板快捷按钮“前光开关”（#577 KV）：点一下把前光（有暖光的机型连暖光）关到 0，再点一下恢复到关之前的亮度。
 * 关之前的两个值记在偏好里（重启后还在）；从来没记过、或者记下的都是 0（用户自己把条拖到 0）时恢复到一个看得见的默认亮度。
 * next() 只有整数运算，方便在 JVM 上测（tests/panel-lightoff-test.sh）。
 */
final class LightOff {
    private LightOff() { }

    static final String ID = "lightoff";
    private static final String KEY_L = "lightoff_l", KEY_W = "lightoff_w";

    /** 前光算不算开着：亮度或暖光有一个不是 0。 */
    static boolean on(int light, int warm, boolean hasWarm) { return light > 0 || (hasWarm && warm > 0); }

    /** 没有记录时恢复到的亮度：大约四成，至少 1。 */
    static int fallback(int max) { return Math.max(1, Math.min(Math.max(1, max), Math.max(1, max) * 10 / 24)); }

    /** 点一下以后的 { 亮度, 暖光 }。savedL / savedW = 上次关之前记下的值（没有就传 0）。 */
    static int[] next(int light, int warm, boolean hasWarm, int savedL, int savedW, int max) {
        if (!hasWarm) { warm = 0; savedW = 0; }
        if (on(light, warm, hasWarm)) return new int[] { 0, 0 };
        int m = Math.max(1, max);
        int l = Math.max(0, Math.min(m, savedL)), w = Math.max(0, Math.min(m, savedW));
        if (l <= 0 && w <= 0) l = fallback(m);
        return new int[] { l, w };
    }

    /** 执行一次开 / 关：该记的记下，给宿主发 light / warmth，返回新的 { 亮度, 暖光 }（调用方据此更新亮度条）。 */
    static int[] toggle(Context c, int light, int warm, boolean hasWarm, int max) {
        android.content.SharedPreferences sp = Store.prefs(c, "home");
        if (on(light, warm, hasWarm)) sp.edit().putInt(KEY_L, light).putInt(KEY_W, hasWarm ? warm : 0).apply();
        int[] r = next(light, warm, hasWarm, sp.getInt(KEY_L, 0), sp.getInt(KEY_W, 0), max);
        HostLink.cmd("light " + r[0]);
        if (hasWarm) HostLink.cmd("warmth " + r[1]);
        return r;
    }

    /** 这台机器有没有前光（宿主状态 haslight；读不到按有）。没有前光的机型面板上不放这个按钮。 */
    static boolean supported() {
        try { return HostLink.num(HostLink.kv(HostLink.CTL + "status"), "haslight", 1) == 1; } catch (Throwable t) { return true; }
    }
}
