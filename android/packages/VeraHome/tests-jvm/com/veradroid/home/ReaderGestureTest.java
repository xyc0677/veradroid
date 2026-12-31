package com.veradroid.home;

/** R47 双指改字号、R48 边缘调光的算法（ReaderGesture）。 */
public class ReaderGestureTest {
    static int fail;
    static void ok(String what, boolean c) { if (!c) { System.out.println("FAIL " + what); fail++; } }

    public static void main(String[] a) {
        // 连着调字号：每次重新分页后，最初那一页的开头都还在屏上（以前以新一页的开头为准，越调越往回跑）
        int kc = -1, ko = 0, start = 37 * 900, len = 900;
        for (int k = 0; k < 29; k++) {
            if (ReaderGesture.anchorLost(kc, ko, 2, start, start + len)) { kc = 2; ko = start; }
            len = Math.max(40, len - 29); start = ko / len * len;
        }
        if (ko != 37 * 900 || start > ko || start + len <= ko) throw new AssertionError("anchor drifted: " + ko + " page " + start + "+" + len);
        if (!ReaderGesture.anchorLost(2, 100, 2, 101, 200) || !ReaderGesture.anchorLost(2, 200, 2, 100, 200) || !ReaderGesture.anchorLost(1, 150, 2, 100, 200)
            || ReaderGesture.anchorLost(2, 100, 2, 100, 100)) throw new AssertionError("anchorLost");

        int lo = ReaderGesture.SIZE_MIN, hi = ReaderGesture.SIZE_MAX;
        ok("jitter is not a pinch", ReaderGesture.pinchSize(22, 400, 420, lo, hi) == 22);
        ok("spread 1.5x", ReaderGesture.pinchSize(22, 400, 600, lo, hi) == 33);
        ok("pinch 0.7x", ReaderGesture.pinchSize(22, 400, 280, lo, hi) == 15);
        ok("upper limit", ReaderGesture.pinchSize(30, 200, 800, lo, hi) == hi);
        ok("lower limit", ReaderGesture.pinchSize(20, 800, 100, lo, hi) == lo);
        ok("no span0", ReaderGesture.pinchSize(22, 0, 300, lo, hi) == 22);
        ok("out-of-range base clamped", ReaderGesture.pinchSize(90, 400, 400, lo, hi) == hi);

        ok("left edge", ReaderGesture.edgeSide(10, 1272, 76) == -1);
        ok("right edge", ReaderGesture.edgeSide(1262, 1272, 76) == 1);
        ok("middle", ReaderGesture.edgeSide(600, 1272, 76) == 0);
        ok("edge width 6% or more", ReaderGesture.edgeWidth(1272, 48) > 76 && ReaderGesture.edgeWidth(300, 48) == 48);

        ok("vertical swipe", ReaderGesture.vertical(5, 80, 40));
        ok("horizontal is not", !ReaderGesture.vertical(80, 30, 40));
        ok("small is not", !ReaderGesture.vertical(0, 30, 40));
        ok("diagonal is not", !ReaderGesture.vertical(50, 90, 40));

        ok("up = brighter", ReaderGesture.edgeValue(10, 24, -300, 1696) > 10);
        ok("down = darker", ReaderGesture.edgeValue(10, 24, 300, 1696) < 10);
        ok("60% of the height = whole range", ReaderGesture.edgeValue(0, 24, -1696 * 0.6f, 1696) == 24);
        ok("clamped at 0", ReaderGesture.edgeValue(3, 24, 1600, 1696) == 0);
        ok("clamped at max", ReaderGesture.edgeValue(20, 24, -1600, 1696) == 24);
        ok("no movement keeps", ReaderGesture.edgeValue(7, 24, 0, 1696) == 7);
        ok("max 0 -> 0", ReaderGesture.edgeValue(7, 0, -100, 1696) == 0);
        if (fail == 0) System.out.println("ReaderGestureTest: ok");
        else { System.out.println("ReaderGestureTest: " + fail + " failed"); System.exit(1); }
    }
}
