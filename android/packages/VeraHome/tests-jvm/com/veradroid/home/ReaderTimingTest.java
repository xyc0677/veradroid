package com.veradroid.home;

import java.util.List;
import java.util.TimeZone;

/**
 * 阅读页计时只记一次（批 C 接批 B 的 Tracker）：照 ReaderActivity 的调用顺序（onResume → 翻页 → 每 5 页 / 60 秒 record →
 * 往回翻 / 跳转 → onPause → record → 读完检查再 record）走一遍，写出去的毫秒和页数加起来正好等于读的，没有一段被写两次。
 * “写出去”= ReadStore.record 做的事：drain 一次，交给 Stats.addReading + Journal + 按天明细（这里只累加）。
 */
public class ReaderTimingTest {
    static int fail;
    static void eq(String what, long want, long got) { if (want != got) { System.out.println("FAIL " + what + ": want " + want + ", got " + got); fail++; } }

    static long wroteMs; static int wrotePages, records;
    /** ReaderActivity.recordReading → ReadStore.record：没有攒着的就什么也不写。 */
    static void record(ReadStats.Tracker t) {
        if (!t.hasPending()) return;
        records++;
        List<long[]> parts = t.drain();
        for (long[] p : parts) { wroteMs += p[1]; wrotePages += (int) p[2]; }
    }
    /** ReaderActivity.noteReadTurn */
    static void turn(ReadStats.Tracker t, long up, long wall, int delta) {
        t.turn(up, wall, delta, 300, false);
        if (t.pendingMs() >= 60_000L || t.pendingPages() >= 5) record(t);
    }

    public static void main(String[] a) {
        ReadStats.Tracker t = new ReadStats.Tracker(TimeZone.getTimeZone("Asia/Tokyo"));
        long up = 1_000_000, wall = 1_800_000_000_000L;
        t.resume(up, wall, false);
        for (int i = 0; i < 12; i++) { up += 20_000; wall += 20_000; turn(t, up, wall, 1); }   // 12 页，每页 20 秒
        up += 15_000; wall += 15_000; turn(t, up, wall, -1);   // 往回翻：时间算，页不算
        up += 5_000; wall += 5_000; turn(t, up, wall, 0);       // 目录跳转
        up += 30_000; wall += 30_000;
        t.pause(up, wall, false); record(t);                    // onPause
        record(t);                                              // 读完检查（maybeFinished）又调一次：不能重复
        eq("ms written once", 12 * 20_000 + 15_000 + 5_000 + 30_000, wroteMs);
        eq("pages written once (back / jump not counted)", 12, wrotePages);
        eq("session ms", wroteMs, t.sessionMs());
        eq("nothing left", 0, t.pendingMs());
        // 回来再读：resume 之前离开的时间不算
        t.resume(up + 3_600_000, wall + 3_600_000, false);
        up += 3_600_000 + 10_000; wall += 3_600_000 + 10_000;
        turn(t, up, wall, 1);
        t.pause(up, wall, false); record(t);
        eq("time away not counted", 12 * 20_000 + 50_000 + 10_000, wroteMs);
        eq("pages after resume", 13, wrotePages);
        if (fail == 0) System.out.println("ReaderTimingTest: ok (" + records + " records)");
        else { System.out.println("ReaderTimingTest: " + fail + " failed"); System.exit(1); }
    }
}
