package com.veradroid.home;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 读书专注时段（R27）的安卓一半：设置（home 偏好里的 focus_* 键，跟着设置云备份走）、接 HostService 的前台变化、盖提示页。
 * 判断规则都在纯 Java 的 ReadFocus 里。不另起轮询：只在 HostService.writeForeground 发现前台应用换了的时候看一次。
 */
final class ReadFocusGate {
    private ReadFocusGate() { }

    static final String K_ON = "focus_on", K_FROM = "focus_from", K_TO = "focus_to", K_DAYS = "focus_days", K_WAIT = "focus_wait";

    static SharedPreferences p(Context c) { return Store.prefs(c, "home"); }
    static boolean on(Context c) { return p(c).getBoolean(K_ON, false); }
    static int from(Context c) { return p(c).getInt(K_FROM, ReadFocus.DEF_FROM); }
    static int to(Context c) { return p(c).getInt(K_TO, ReadFocus.DEF_TO); }
    static int days(Context c) { return p(c).getInt(K_DAYS, ReadFocus.ALL_DAYS); }
    static int waitSec(Context c) { return ReadFocus.waitSec(p(c).getInt(K_WAIT, ReadFocus.DEF_WAIT)); }

    static boolean inWindowNow(Context c) {
        Calendar k = Calendar.getInstance();
        return ReadFocus.inWindow(from(c), to(c), days(c), k.get(Calendar.DAY_OF_WEEK), k.get(Calendar.HOUR_OF_DAY) * 60 + k.get(Calendar.MINUTE));
    }

    static long readMinToday(Context c) { return Stats.readingMs(c, 1) / 60000L; }

    // ---------------------------------------------------------------- 前台

    private static final ReadFocus.Passes PASSES = new ReadFocus.Passes();
    private static String lastPkg;
    private static String lastReading;           // 最近在前台的阅读类：包名，或 AppProf.READER（自带阅读器）
    private static String lastBlockPkg;
    private static long lastBlockAt;
    private static List<AppReco.Entry> reco;

    static String lastReading() { return lastReading; }

    /** 提示页上点了“继续打开”：这个应用 5 分钟内再切进来不拦。 */
    static void grant(String pkg) { PASSES.grant(pkg, SystemClock.elapsedRealtime()); }

    /** HostService.writeForeground 每次看栈顶都调；只在前台应用换了时才做事。 */
    static void onForeground(Context c, String pkg, String cls) {
        if (pkg == null) pkg = "";
        boolean changed = !pkg.equals(lastPkg) || (c.getPackageName().equals(pkg) && ReadFocus.READER_CLS.equals(cls));
        lastPkg = pkg;
        if (!changed || pkg.length() == 0) return;
        try {
            String self = c.getPackageName();
            int kind;
            if (pkg.equals(self)) kind = ReadFocus.READER_CLS.equals(cls) ? ReadFocus.READING : ReadFocus.EXEMPT;
            else kind = ReadFocus.classify(pkg, cls, self, null, BlocksCards.readers(c), reco(c), Stats.isListedReadingApp(pkg));
            if (kind == ReadFocus.READING) { lastReading = pkg.equals(self) ? AppProf.READER : pkg; return; }
            if (on(c)) android.util.Log.i("VeraFocus", "fg " + pkg + " kind=" + kind + " window=" + inWindowNow(c));
            if (kind == ReadFocus.EXEMPT || !on(c) || !inWindowNow(c)) return;
            long now = SystemClock.elapsedRealtime();
            if (PASSES.passing(pkg, now)) return;
            // 输入法（有的带桌面图标）、没有桌面入口的（系统对话框、选择器、分享面板）：放行
            if (ReadFocus.isExempt(pkg, cls, self, imes(c))) return;
            if (c.getPackageManager().getLaunchIntentForPackage(pkg) == null) return;
            if (Kids.blockReason(c, pkg) != null) return;   // 儿童模式已经盖了自己的说明，不再叠一层
            if (pkg.equals(lastBlockPkg) && now - lastBlockAt < 3000) return;   // 1.5 秒后的复查还看见它：提示页正在起来
            lastBlockPkg = pkg; lastBlockAt = now;
            android.util.Log.i("VeraFocus", "reading time: hold " + pkg);
            c.startActivity(new Intent(c, ReadFocusActivity.class).putExtra("block", pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (Throwable t) { android.util.Log.w("VeraFocus", "foreground: " + t); }
    }

    private static Set<String> imes(Context c) {
        Set<String> s = new HashSet<String>();
        try {
            InputMethodManager im = (InputMethodManager) c.getSystemService(Context.INPUT_METHOD_SERVICE);
            for (InputMethodInfo i : im.getInputMethodList()) s.add(i.getPackageName());
        } catch (Throwable ignored) { }
        return s;
    }

    private static synchronized List<AppReco.Entry> reco(Context c) {
        if (reco != null) return reco;
        List<String> lines = new ArrayList<String>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(c.getAssets().open(AppReco.ASSET), "UTF-8"));
            for (String l; (l = r.readLine()) != null; ) lines.add(l);
        } catch (Throwable ignored) {
        } finally { try { if (r != null) r.close(); } catch (Throwable ignored) { } }
        reco = AppReco.parse(lines);
        return reco;
    }
}
