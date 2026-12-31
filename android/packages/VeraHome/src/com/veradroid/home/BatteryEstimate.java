package com.veradroid.home;

import java.util.ArrayList;
import java.util.List;

/**
 * 首页电量卡片（R65 / #468）的纯逻辑（纯 Java，JVM 测试 tests-jvm/BatteryEstimateTest）：
 *  - 按宿主的电量记录（/dev/kfb/battery.log，每行“秒 电量 充电0/1 状态 …”，最多每 10 分钟一行）估算还能用多久；
 *  - 什么时候卡片该重画（电量变 ≥1%、皮套电量 / 充电状态变了，或者离上次画过了 10 分钟）。
 *
 * 估算只用最近 48 小时里不插电、电量没回升的段（中间休眠的时间也算进去，和实际“放着也会掉”的用法一致）；
 * 累计不到 3 小时或一共只掉了不到 3% 时数字没意义，返回 -1，卡片上就只显示电量，不写一个假的续航。
 */
final class BatteryEstimate {
    private BatteryEstimate() { }

    static final long WINDOW_S = 48L * 3600;
    static final long MIN_SPAN_S = 3L * 3600;
    static final int MIN_DROP = 3;
    static final long REDRAW_MS = 10L * 60 * 1000;
    /** 估出来超过 60 天按 60 天算（几乎不用的机器，掉电全是测量误差）。 */
    static final double MAX_HOURS = 60 * 24;

    /** 解析 battery.log：每行 [秒, 电量, 充电]，格式不对的行跳过。 */
    static List<long[]> parse(String text) {
        List<long[]> rows = new ArrayList<long[]>();
        if (text == null) return rows;
        for (String ln : text.split("\n")) {
            String[] f = ln.trim().split("\\s+");
            if (f.length < 3) continue;
            try {
                long t = Long.parseLong(f[0]);
                int p = Integer.parseInt(f[1]);
                int c = Integer.parseInt(f[2]);
                if (p < 0 || p > 100) continue;
                rows.add(new long[] { t, p, c });
            } catch (NumberFormatException ignored) { }
        }
        return rows;
    }

    /** 还能用多少小时；数据不够、正在充电、电量未知时返回 -1。 */
    static double hoursLeft(List<long[]> rows, int pct, boolean charging, long nowS) {
        if (charging || pct < 0 || pct > 100 || rows == null) return -1;
        long from = nowS - WINDOW_S, secs = 0;
        int drop = 0;
        for (int i = 1; i < rows.size(); i++) {
            long[] a = rows.get(i - 1), b = rows.get(i);
            if (a[0] < from) continue;
            if (a[2] == 1 || b[2] == 1) continue;           // 充电的段
            long dt = b[0] - a[0];
            int dp = (int) (a[1] - b[1]);
            if (dt <= 0 || dt > 3 * 86400 || dp < 0) continue;   // 时间回拨 / 电量回升（校准、换电池）
            secs += dt; drop += dp;
        }
        if (secs < MIN_SPAN_S || drop < MIN_DROP) return -1;
        double h = pct / (drop * 3600.0 / secs);
        return Math.min(h, MAX_HOURS);
    }

    /** 卡片上的续航文字（中文原文，上屏时 L.f 翻译）；-1 返回 null（不显示）。 */
    static String[] label(double hours) {
        if (hours < 0) return null;
        if (hours < 1) return new String[] { "预计还能用不到 1 小时" };
        if (hours < 48) return new String[] { "预计还能用约 {0} 小时", String.valueOf(Math.round(hours)) };
        return new String[] { "预计还能用约 {0} 天", String.valueOf(Math.round(hours / 24)) };
    }

    /** 该不该重画：第一次、电量 / 皮套电量 / 充电状态变了，或者离上次画过了 10 分钟。 */
    static boolean due(long lastAt, int lastPct, int lastCover, boolean lastChg, int pct, int cover, boolean chg, long nowMs) {
        if (lastAt <= 0) return true;
        if (pct != lastPct || cover != lastCover || chg != lastChg) return true;
        return nowMs - lastAt >= REDRAW_MS || nowMs < lastAt;
    }
}
