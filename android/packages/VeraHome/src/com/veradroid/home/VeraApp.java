package com.veradroid.home;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;

/**
 * Global e-ink UI polish for every VeraHome Activity:
 * Theme.Holo.Light.NoActionBar inherits android:windowContentOverlay = @drawable/ab_solid_shadow_holo,
 * which draws a ~1.5 mm gray gradient bar across the very top of every Activity window.
 * Clearing android.R.id.content's foreground before the first frame removes that gray bar globally
 * without needing AOSP resource changes.
 */
public class VeraApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        // “正在切换语言…”页（LangSwitchActivity）的单独进程：只画那两句话，词条不读（老机型上 1–3 秒），别的（宿主通道、下载续传）都归主进程
        if (procName().endsWith(":lang")) return;
        HostLink.init(this);
        L.init(this);   // 界面语言（docs/i18n.md）：中文模式不加载词条
        Import.init(this);   // 批 A：下载队列续传、读完自动归档
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) { clearTopShadow(a); }
            @Override public void onActivityStarted(Activity a) { clearTopShadow(a); }
            @Override public void onActivityResumed(Activity a) { clearTopShadow(a); }
            @Override public void onActivityPaused(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
    }

    private static String procName() {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream("/proc/self/cmdline");
            byte[] b = new byte[128];
            int n = in.read(b);
            in.close();
            int e = 0;
            while (e < n && b[e] != 0) e++;
            return new String(b, 0, e, "UTF-8");
        } catch (Throwable t) { return ""; }
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN
                || level == TRIM_MEMORY_RUNNING_LOW
                || level == TRIM_MEMORY_RUNNING_CRITICAL) {
            Lib.trimMemory();
            Theme.trimMemory();
            BlocksCards.trimMemory();
            SwitcherActivity.ICONS.clear();
        }
    }

    static void clearTopShadow(Activity a) {
        if (a == null) return;
        try {
            View c = a.findViewById(android.R.id.content);
            if (c instanceof FrameLayout && ((FrameLayout) c).getForeground() != null) {
                ((FrameLayout) c).setForeground(null);
            }
        } catch (Throwable ignored) { }
    }
}
