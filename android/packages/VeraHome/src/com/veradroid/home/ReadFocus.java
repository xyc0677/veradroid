package com.veradroid.home;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 读书专注时段（功能清单 R27）的纯 Java 部分（JVM 测试 tests-jvm/.../ReadFocusTest.java，不许 import android.*）：
 * - 时段判断：开始 / 结束是一天里的分钟数，结束 < 开始 = 跨午夜（21:00–01:00）；星期按“时段开始的那一天”算
 *   （周五勾了、周六没勾：周五 23:00 起到周六 01:00 都算周五的时段）。开始 == 结束 = 没有时段。
 * - 应用归类：阅读类（自带阅读器、R34 推荐表 appreco.conf、首页“继续阅读”的阅读应用名单、阅读统计认的阅读应用）不拦；
 *   VeraHome 自己、VeraDroid 的其它组件、设置、下拉面板 / 系统界面、系统对话框、输入法、电话 / 闹钟一律放行。
 * - 放行冷却：点了“继续打开”的那个应用 5 分钟内再切进来不拦（时钟由调用方给，测试不用等）。
 * 安卓那一半（读设置、接前台变化、盖提示页）在 ReadFocusGate / ReadFocusActivity。
 */
final class ReadFocus {
    private ReadFocus() { }

    static final int DEF_FROM = 21 * 60, DEF_TO = 23 * 60;
    static final int ALL_DAYS = 0x7f;           // 第 (Calendar.DAY_OF_WEEK - 1) 位：周日 = 第 0 位 …… 周六 = 第 6 位
    static final int[] WAITS = { 5, 10, 20, 30 };
    static final int DEF_WAIT = 10;
    static final long PASS_MS = 5 * 60000L;     // 放行后多久内同一应用不再拦

    static final int EXEMPT = 0, READING = 1, OTHER = 2;

    /** 自带阅读器（Stats / AppProf 里自带阅读器单独算的那个“应用”） */
    static final String READER_CLS = "com.veradroid.home.ReaderActivity";

    /** 等待秒数只认 5 / 10 / 20 / 30，别的值回到 10。 */
    static int waitSec(int v) {
        for (int w : WAITS) if (w == v) return v;
        return DEF_WAIT;
    }

    // ---------------------------------------------------------------- 时段

    /** dow = Calendar.DAY_OF_WEEK（1 = 周日 …… 7 = 周六） */
    static boolean dayOn(int mask, int dow) {
        if (dow < 1 || dow > 7) return false;
        return (mask & (1 << (dow - 1))) != 0;
    }

    static int prevDow(int dow) { return dow <= 1 ? 7 : dow - 1; }

    /** minute = 0..1439；跨午夜时凌晨那一段算前一天的时段。 */
    static boolean inWindow(int from, int to, int mask, int dow, int minute) {
        if (from == to || mask == 0) return false;
        if (from < to) return minute >= from && minute < to && dayOn(mask, dow);
        if (minute >= from) return dayOn(mask, dow);
        if (minute < to) return dayOn(mask, prevDow(dow));
        return false;
    }

    static String hhmm(int m) { return String.format(Locale.US, "%d:%02d", m / 60, m % 60); }

    /** 设置页那一行的星期说明：每天 / 工作日 / 周末 / 周一 · 周三 · 周五（用“ · ”分段，界面查表时逐段翻译） */
    static String daysLabel(int mask) {
        mask &= ALL_DAYS;
        if (mask == ALL_DAYS) return "每天";
        if (mask == 0) return "没选星期";
        if (mask == 0x3e) return "工作日";
        if (mask == 0x41) return "周末";
        StringBuilder b = new StringBuilder();
        String[] n = { "周一", "周二", "周三", "周四", "周五", "周六", "周日" };
        int[] dows = { 2, 3, 4, 5, 6, 7, 1 };
        for (int i = 0; i < 7; i++) {
            if (!dayOn(mask, dows[i])) continue;
            if (b.length() > 0) b.append(" · ");
            b.append(n[i]);
        }
        return b.toString();
    }

    // ---------------------------------------------------------------- 归类

    /** 一律放行的系统组件：设置、系统界面、安装器、电话、闹钟、文件选择器（阅读应用开书要用）…… */
    static final String[] EXEMPT_EXACT = {
        "android", "com.android.systemui", "com.android.settings", "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.android.permissioncontroller", "com.android.dialer", "com.android.phone", "com.android.server.telecom", "com.android.incallui",
        "com.android.contacts", "com.android.emergency", "com.android.deskclock", "com.google.android.deskclock", "com.android.documentsui",
        "com.android.shell", "com.android.providers.downloads.ui",
    };

    static boolean isExempt(String pkg, String cls, String self, Set<String> imes) {
        if (pkg == null || pkg.length() == 0) return true;
        if (pkg.equals(self) || pkg.startsWith("com.veradroid.")) return true;   // 桌面、设置、下拉面板、工具页、输入法 VeraIME……
        for (String e : EXEMPT_EXACT) if (e.equals(pkg)) return true;
        if (imes != null && imes.contains(pkg)) return true;
        String low = pkg.toLowerCase(Locale.US);
        return low.contains("inputmethod") || low.contains("deskclock") || low.contains("alarmclock") || low.endsWith(".alarm")
            || low.contains("dialer") || low.contains("incallui");
    }

    static boolean isReading(String pkg, String cls, String self, Collection<String> readers, List<AppReco.Entry> reco, boolean statsReading) {
        if (pkg == null || pkg.length() == 0) return false;
        if (pkg.equals(self)) return READER_CLS.equals(cls);
        if (statsReading) return true;
        if (readers != null && readers.contains(pkg)) return true;
        return reco != null && AppReco.find(reco, pkg) != null;
    }

    /** 阅读类优先（自带阅读器也在 VeraHome 里），其次放行，剩下的才是“非阅读类”。 */
    static int classify(String pkg, String cls, String self, Set<String> imes, Collection<String> readers, List<AppReco.Entry> reco, boolean statsReading) {
        if (isReading(pkg, cls, self, readers, reco, statsReading)) return READING;
        if (isExempt(pkg, cls, self, imes)) return EXEMPT;
        return OTHER;
    }

    // ---------------------------------------------------------------- 放行冷却

    static final class Passes {
        private final Map<String, Long> until = new HashMap<String, Long>();
        void grant(String pkg, long now) { if (pkg != null) until.put(pkg, now + PASS_MS); }
        boolean passing(String pkg, long now) {
            Long u = pkg == null ? null : until.get(pkg);
            if (u == null) return false;
            if (now < u && now >= u - PASS_MS) return true;
            until.remove(pkg);   // 过期（或时钟倒回去了）：清掉
            return false;
        }
        void clear() { until.clear(); }
    }
}
