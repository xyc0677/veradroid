package com.veradroid.home;

import java.util.List;

/** 首页电量卡片（R65 / #468）：battery.log 估续航（数据不够不给数）、重画节流（≥1% 或 10 分钟）。 */
public class BatteryEstimateTest {
    static int fails;
    static void eq(Object a, Object b, String what) {
        if (a == null ? b != null : !a.equals(b)) { fails++; System.out.println("FAIL " + what + ": [" + a + "] != [" + b + "]"); }
        else System.out.println("ok " + what);
    }

    /** 从 t0 起每 10 分钟一行，电量从 p0 每行掉 dpr（整数，按行累计），充电 chg。 */
    static String log(long t0, int rows, int p0, double perRow, int chg) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < rows; i++) b.append(t0 + i * 600L).append(' ').append((int) Math.round(p0 - perRow * i)).append(' ').append(chg).append(" run awake=3 busy=10\n");
        return b.toString();
    }

    public static void main(String[] args) {
        long now = 2_000_000_000L;
        // 解析：坏行跳过、电量超范围跳过
        List<long[]> r = BatteryEstimate.parse("1 50 0 run\nbad line\n2 150 0 run\n3 49 0 frozen awake=1 busy=2\n\n4 x 0 run\n");
        eq(r.size(), 2, "parse skips bad rows");
        eq(BatteryEstimate.parse(null).size(), 0, "parse null");

        // 记录不够 3 小时：不给数
        String shortLog = log(now - 2 * 3600, 12, 80, 1, 0);   // 2 小时，掉 11%
        eq(BatteryEstimate.hoursLeft(BatteryEstimate.parse(shortLog), 69, false, now), -1.0, "under 3h -> no estimate");
        // 6 小时只掉 2%：不给数
        String flat = log(now - 6 * 3600, 37, 80, 2.0 / 36, 0);
        eq(BatteryEstimate.hoursLeft(BatteryEstimate.parse(flat), 78, false, now), -1.0, "drop < 3% -> no estimate");
        // 6 小时掉 12%（2%/h），剩 60% -> 30 小时
        String six = log(now - 6 * 3600, 37, 72, 12.0 / 36, 0);
        double h = BatteryEstimate.hoursLeft(BatteryEstimate.parse(six), 60, false, now);
        eq(Math.round(h), 30L, "2%/h with 60% -> ~30h");
        eq(BatteryEstimate.label(h)[0], "预计还能用约 {0} 小时", "label hours");
        eq(BatteryEstimate.label(h)[1], "30", "label hours value");
        // 正在充电 / 电量未知：不给数
        eq(BatteryEstimate.hoursLeft(BatteryEstimate.parse(six), 60, true, now), -1.0, "charging -> no estimate");
        eq(BatteryEstimate.hoursLeft(BatteryEstimate.parse(six), -1, false, now), -1.0, "unknown pct -> no estimate");
        // 充电段不算：一半在充电（电量上升）、一半放电 3 小时掉 6%
        String mix = log(now - 9 * 3600, 19, 40, -2, 1) + log(now - 6 * 3600 + 600, 19, 80, 6.0 / 18, 0);
        double hm = BatteryEstimate.hoursLeft(BatteryEstimate.parse(mix), 74, false, now);
        eq(Math.round(hm), 37L, "charging rows ignored (2%/h, 74% -> ~37h)");
        // 48 小时以前的不算
        String old = log(now - 80 * 3600, 37, 90, 1, 0);
        eq(BatteryEstimate.hoursLeft(BatteryEstimate.parse(old), 50, false, now), -1.0, "older than 48h ignored");
        // 天 / 不到 1 小时 / 上限
        eq(BatteryEstimate.label(96)[0], "预计还能用约 {0} 天", "label days");
        eq(BatteryEstimate.label(96)[1], "4", "label days value");
        eq(BatteryEstimate.label(0.5)[0], "预计还能用不到 1 小时", "label < 1h");
        eq(BatteryEstimate.label(-1) == null, true, "label none");
        String slow = log(now - 47 * 3600, 283, 100, 3.0 / 282, 0);   // 47 小时掉 3%
        eq(BatteryEstimate.hoursLeft(BatteryEstimate.parse(slow), 97, false, now) <= BatteryEstimate.MAX_HOURS, true, "capped");

        // 重画节流
        long t = 1_000_000L;
        eq(BatteryEstimate.due(0, -2, -2, false, 50, -1, false, t), true, "first draw");
        eq(BatteryEstimate.due(t, 50, -1, false, 50, -1, false, t + 60_000), false, "same pct within 10 min -> no redraw");
        eq(BatteryEstimate.due(t, 50, -1, false, 49, -1, false, t + 60_000), true, "1% change -> redraw");
        eq(BatteryEstimate.due(t, 50, 80, false, 50, 79, false, t + 60_000), true, "cover change -> redraw");
        eq(BatteryEstimate.due(t, 50, -1, false, 50, -1, true, t + 60_000), true, "plugged in -> redraw");
        eq(BatteryEstimate.due(t, 50, -1, false, 50, -1, false, t + 10 * 60_000), true, "10 min -> redraw");
        eq(BatteryEstimate.due(t, 50, -1, false, 50, -1, false, t - 5), true, "clock went back -> redraw");

        if (fails > 0) { System.out.println(fails + " FAILED"); System.exit(1); }
        System.out.println("BatteryEstimateTest: all passed");
    }
}
