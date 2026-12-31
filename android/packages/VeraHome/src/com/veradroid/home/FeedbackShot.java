package com.veradroid.home;

/**
 * 问题反馈附一张截图（反馈 #678 里提的建议）：挑最近的一张、校验名字。纯 Java（JVM 测试 FeedbackShotTest）。
 * 只认我们自己截的（下拉面板的“截图”存成 Screenshots/screen-年月日-时分秒.png），只在读者勾选时才附；
 * 宿主那边（cmd.sh feedback_shot_*）再按同样的名字规则、PNG 文件头和大小查一遍才拷进日志包。
 */
final class FeedbackShot {
    static final String DIR = "/data/media/0/Screenshots";
    /** 多久以内截的才问要不要附：再早的多半和这次要说的问题无关。 */
    static final long MAX_AGE_MS = 30 * 60 * 1000L;

    private FeedbackShot() { }

    /** 名字是不是 screen-yyyyMMdd-HHmmss.png（一个字符都不多）。 */
    static boolean ours(String name) {
        if (name == null || name.length() != 26 || !name.startsWith("screen-") || !name.endsWith(".png") || name.charAt(15) != '-') return false;
        for (int i = 7; i < 22; i++) {
            if (i == 15) continue;
            char ch = name.charAt(i);
            if (ch < '0' || ch > '9') return false;
        }
        return true;
    }

    /** names / mtimes 一一对应：maxAgeMs 以内、最新的一张的名字；没有返回 null。时间在将来的（改过钟）不要。 */
    static String pick(String[] names, long[] mtimes, long now, long maxAgeMs) {
        if (names == null || mtimes == null) return null;
        String best = null;
        long bestAt = Long.MIN_VALUE;
        for (int i = 0; i < names.length && i < mtimes.length; i++) {
            if (!ours(names[i])) continue;
            long age = now - mtimes[i];
            if (age < 0 || age > maxAgeMs) continue;
            if (mtimes[i] > bestAt) { bestAt = mtimes[i]; best = names[i]; }
        }
        return best;
    }

    /** 几分钟前截的（不足一分钟是 0）。 */
    static int minutesAgo(long mtime, long now) { return (int) Math.max(0, (now - mtime) / 60000L); }
}
