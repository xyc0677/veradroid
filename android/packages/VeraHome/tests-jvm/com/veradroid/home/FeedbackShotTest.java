package com.veradroid.home;

/** 问题反馈附截图：文件名规则、挑最近一张。 */
public class FeedbackShotTest {
    static int fails = 0;
    static void check(boolean ok, String what) { if (!ok) { fails++; System.out.println("FAIL " + what); } }

    public static void main(String[] a) {
        check(FeedbackShot.ours("screen-20261227-031502.png"), "our own name");
        String[] bad = { null, "", "screen-20261227-031502.PNG", "screen-20261227-031502.png.tmp", ".screen-20261227-031502.png.tmp", "screen-2026122-0315021.png",
            "screen-20261227_031502.png", "screen-2026122a-031502.png", "../screen-20261227-031502.png", "screen-20261227-031502.jpg", "Screen-20261227-031502.png",
            "screen-20261227-031502 .png", "screen-20261227-03150２.png" };
        for (String b : bad) check(!FeedbackShot.ours(b), "not ours: " + b);

        long now = 1000L * 3600 * 1000;
        long m = 60000L;
        String[] names = { "screen-20261227-030000.png", "screen-20261227-031000.png", "photo.png", "screen-20261227-020000.png", null, "screen-20261227-040000.png" };
        long[] at = { now - 12 * m, now - 2 * m, now - 1 * m, now - 80 * m, now, now + 5 * m };
        check("screen-20261227-031000.png".equals(FeedbackShot.pick(names, at, now, FeedbackShot.MAX_AGE_MS)), "newest of our own within half an hour (other names, the future and old ones skipped)");
        check(FeedbackShot.pick(new String[] { "screen-20261227-020000.png" }, new long[] { now - 31 * m }, now, FeedbackShot.MAX_AGE_MS) == null, "older than half an hour: none");
        check("screen-20261227-020000.png".equals(FeedbackShot.pick(new String[] { "screen-20261227-020000.png" }, new long[] { now - 30 * m }, now, FeedbackShot.MAX_AGE_MS)), "exactly half an hour still counts");
        check(FeedbackShot.pick(null, at, now, 1) == null && FeedbackShot.pick(names, null, now, 1) == null && FeedbackShot.pick(new String[0], new long[0], now, 1) == null, "nothing to pick from");
        check(FeedbackShot.pick(names, new long[] { now }, now, FeedbackShot.MAX_AGE_MS).equals("screen-20261227-030000.png"), "shorter time list: only the paired entries");
        check(FeedbackShot.minutesAgo(now - 2 * m - 59000, now) == 2 && FeedbackShot.minutesAgo(now - 30000, now) == 0 && FeedbackShot.minutesAgo(now + m, now) == 0, "minutes ago");
        if (fails == 0) System.out.println("FeedbackShotTest: ok");
        System.exit(fails == 0 ? 0 : 1);
    }
}
