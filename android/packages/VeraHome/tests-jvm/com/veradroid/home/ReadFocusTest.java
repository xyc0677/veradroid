package com.veradroid.home;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/** 读书专注时段（R27）：时段（跨午夜、星期、边界）、放行冷却、阅读类 / 放行 / 其它的归类。 */
public class ReadFocusTest {
    static int fails = 0;
    static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) { System.out.println("FAIL " + what + ": want " + want + " got " + got); fails++; }
    }
    static void ok(boolean b, String what) { if (!b) { System.out.println("FAIL " + what); fails++; } }

    static final int SUN = 1, MON = 2, TUE = 3, FRI = 6, SAT = 7;
    static int m(int h, int min) { return h * 60 + min; }
    static int bit(int dow) { return 1 << (dow - 1); }

    public static void main(String[] a) {
        int all = ReadFocus.ALL_DAYS;
        // ---- 同一天的时段 21:00–23:00，边界：开始算、结束不算
        int f = m(21, 0), t = m(23, 0);
        ok(!ReadFocus.inWindow(f, t, all, MON, m(20, 59)), "20:59 before");
        ok(ReadFocus.inWindow(f, t, all, MON, m(21, 0)), "21:00 start inclusive");
        ok(ReadFocus.inWindow(f, t, all, MON, m(22, 59)), "22:59 inside");
        ok(!ReadFocus.inWindow(f, t, all, MON, m(23, 0)), "23:00 end exclusive");
        ok(!ReadFocus.inWindow(f, t, all, MON, 0), "midnight outside");
        // ---- 跨午夜 22:30–01:00
        f = m(22, 30); t = m(1, 0);
        ok(ReadFocus.inWindow(f, t, all, MON, m(22, 30)), "x start");
        ok(ReadFocus.inWindow(f, t, all, MON, m(23, 59)), "x before midnight");
        ok(ReadFocus.inWindow(f, t, all, TUE, 0), "x 00:00");
        ok(ReadFocus.inWindow(f, t, all, TUE, m(0, 59)), "x 00:59");
        ok(!ReadFocus.inWindow(f, t, all, TUE, m(1, 0)), "x 01:00 end exclusive");
        ok(!ReadFocus.inWindow(f, t, all, TUE, m(12, 0)), "x noon outside");
        ok(!ReadFocus.inWindow(f, t, all, TUE, m(22, 29)), "x 22:29 outside");
        // ---- 星期：按时段开始那天算
        int friOnly = bit(FRI);
        ok(ReadFocus.inWindow(f, t, friOnly, FRI, m(23, 0)), "fri night, fri ticked");
        ok(ReadFocus.inWindow(f, t, friOnly, SAT, m(0, 30)), "sat 00:30 belongs to fri");
        ok(!ReadFocus.inWindow(f, t, friOnly, SAT, m(23, 0)), "sat night, sat not ticked");
        ok(!ReadFocus.inWindow(f, t, friOnly, FRI, m(0, 30)), "fri 00:30 belongs to thu");
        int sunOnly = bit(SUN);
        ok(ReadFocus.inWindow(f, t, sunOnly, MON, m(0, 10)), "mon 00:10 belongs to sun (wrap 1 -> 7)");
        ok(ReadFocus.inWindow(f, t, bit(SAT), SUN, m(0, 10)), "sun 00:10 belongs to sat");
        ok(!ReadFocus.inWindow(m(21, 0), m(23, 0), bit(MON), TUE, m(22, 0)), "same-day window, other day");
        ok(ReadFocus.inWindow(m(21, 0), m(23, 0), bit(MON), MON, m(22, 0)), "same-day window, ticked day");
        // ---- 没有时段
        ok(!ReadFocus.inWindow(m(21, 0), m(21, 0), all, MON, m(21, 0)), "start == end -> never");
        ok(!ReadFocus.inWindow(m(21, 0), m(23, 0), 0, MON, m(22, 0)), "no days -> never");
        ok(!ReadFocus.dayOn(all, 0) && !ReadFocus.dayOn(all, 8), "bad dow");
        // ---- 说明文字
        eq("每天", ReadFocus.daysLabel(all), "every day");
        eq("工作日", ReadFocus.daysLabel(bit(MON) | bit(TUE) | bit(4) | bit(5) | bit(FRI)), "weekdays");
        eq("周末", ReadFocus.daysLabel(bit(SAT) | bit(SUN)), "weekend");
        eq("周一 · 周三 · 周日", ReadFocus.daysLabel(bit(MON) | bit(4) | bit(SUN)), "mon wed sun");
        eq("21:00", ReadFocus.hhmm(m(21, 0)), "hhmm");
        eq("0:05", ReadFocus.hhmm(5), "hhmm small");
        eq(10, ReadFocus.waitSec(0), "wait default");
        eq(5, ReadFocus.waitSec(5), "wait 5");
        eq(30, ReadFocus.waitSec(30), "wait 30");
        eq(10, ReadFocus.waitSec(7), "wait odd -> default");

        // ---- 放行冷却：5 分钟，按应用
        ReadFocus.Passes p = new ReadFocus.Passes();
        long now = 1000000L;
        ok(!p.passing("com.x", now), "no pass yet");
        p.grant("com.x", now);
        ok(p.passing("com.x", now), "pass right away");
        ok(p.passing("com.x", now + ReadFocus.PASS_MS - 1), "pass until 5 min");
        ok(!p.passing("com.y", now + 1000), "other app not passed");
        ok(!p.passing("com.x", now + ReadFocus.PASS_MS), "expired at 5 min");
        ok(!p.passing("com.x", now + 1000), "expired entry removed");
        p.grant("com.x", now);
        ok(!p.passing("com.x", now - 1000), "clock went back -> not passed");
        p.grant("com.x", now); p.clear();
        ok(!p.passing("com.x", now), "clear");
        ok(!p.passing(null, now), "null pkg");

        // ---- 归类
        String self = "com.veradroid.home";
        List<String> readers = Arrays.asList("com.tencent.weread.eink", "org.koreader.launcher");
        List<AppReco.Entry> reco = AppReco.parse(Arrays.asList("# c", "com.dragon.read TAPZONE_KEY=1", "com.zhangyue.* OEC_PAGEKEY=1"));
        HashSet<String> imes = new HashSet<String>(Collections.singletonList("com.sohu.inputmethod.sogou"));
        HashSet<String> imes2 = new HashSet<String>(Collections.singletonList("com.baidu.input"));
        eq(ReadFocus.READING, ReadFocus.classify(self, ReadFocus.READER_CLS, self, imes, readers, reco, false), "built-in reader");
        eq(ReadFocus.EXEMPT, ReadFocus.classify(self, "com.veradroid.home.HomeActivity", self, imes, readers, reco, false), "home");
        eq(ReadFocus.EXEMPT, ReadFocus.classify(self, "com.veradroid.home.PanelActivity", self, imes, readers, reco, false), "panel");
        eq(ReadFocus.EXEMPT, ReadFocus.classify(self, "com.veradroid.home.ReadFocusActivity", self, imes, readers, reco, false), "our own page");
        eq(ReadFocus.READING, ReadFocus.classify("com.tencent.weread.eink", "x", self, imes, readers, reco, false), "readers list");
        eq(ReadFocus.READING, ReadFocus.classify("com.dragon.read", "x", self, imes, readers, reco, false), "appreco exact");
        eq(ReadFocus.READING, ReadFocus.classify("com.zhangyue.iReader.Eink", "x", self, imes, readers, reco, false), "appreco prefix");
        eq(ReadFocus.READING, ReadFocus.classify("com.some.novelapp", "x", self, imes, readers, reco, true), "stats reading app");
        eq(ReadFocus.EXEMPT, ReadFocus.classify("com.veradroid.ime", "x", self, imes, readers, reco, false), "VeraIME / VeraDroid tools");
        eq(ReadFocus.EXEMPT, ReadFocus.classify("com.android.settings", "x", self, imes, readers, reco, false), "settings");
        eq(ReadFocus.EXEMPT, ReadFocus.classify("com.android.systemui", "x", self, imes, readers, reco, false), "system ui");
        eq(ReadFocus.EXEMPT, ReadFocus.classify("android", "com.android.internal.app.ResolverActivity", self, imes, readers, reco, false), "system dialog");
        eq(ReadFocus.EXEMPT, ReadFocus.classify("com.android.packageinstaller", "x", self, imes, readers, reco, false), "installer");
        eq(ReadFocus.EXEMPT, ReadFocus.classify("com.sohu.inputmethod.sogou", "x", self, imes, readers, reco, false), "ime");
        eq(ReadFocus.EXEMPT, ReadFocus.classify("com.baidu.input", "x", self, imes2, readers, reco, false), "ime from the enabled list");
        eq(ReadFocus.OTHER, ReadFocus.classify("com.baidu.input", "x", self, imes, readers, reco, false), "not an ime here");
        eq(ReadFocus.EXEMPT, ReadFocus.classify("com.android.dialer", "x", self, imes, readers, reco, false), "dialer");
        eq(ReadFocus.EXEMPT, ReadFocus.classify("com.android.deskclock", "x", self, imes, readers, reco, false), "alarm clock");
        eq(ReadFocus.EXEMPT, ReadFocus.classify("com.xiaomi.alarmclock", "x", self, imes, readers, reco, false), "other alarm clock");
        eq(ReadFocus.OTHER, ReadFocus.classify("com.ss.android.ugc.aweme", "x", self, imes, readers, reco, false), "short video");
        eq(ReadFocus.OTHER, ReadFocus.classify("org.mozilla.firefox", "x", self, imes, readers, reco, false), "browser");
        eq(ReadFocus.OTHER, ReadFocus.classify("com.android.browser", "x", self, imes, readers, reco, false), "aosp browser is not exempt");
        eq(ReadFocus.EXEMPT, ReadFocus.classify("", "", self, imes, readers, reco, false), "empty");
        eq(ReadFocus.OTHER, ReadFocus.classify("com.tencent.mm", "x", self, null, null, null, false), "null lists");

        if (fails == 0) System.out.println("ReadFocusTest: ok"); else System.exit(1);
    }
}
