package com.veradroid.home;

/**
 * 阅读页的两种手势的算法（纯 Java，tests-jvm 直接测；触摸分发在 ReaderActivity.dispatchTouchEvent）：
 *   R47 双指缩放改字号：捏合时只算“松手后会是几号字”并提示，不重排（墨水屏每排一次都要整屏刷）；松手才按这个字号重排一次。
 *   R48 屏幕左边缘上下划调前光亮度、右边缘调色温：从边缘一条窄带里按下、明显是竖着划才算（横划照常翻页、点按照常点），
 *       往上划变亮 / 变暖，划过屏幕高度的 60% 走完整个范围。
 */
final class ReaderGesture {
    private ReaderGesture() { }

    /** 字号上下限（和阅读页设置里的一样） */
    /** 上次调排版记下的字（第 kc 章第 ko 个字）已经不在现在这一页（第 c 章，start 到 end）里了：要重新记。 */
    static boolean anchorLost(int kc, int ko, int c, int start, int end) { return kc != c || ko < start || ko >= Math.max(end, start + 1); }

    static final int SIZE_MIN = 14, SIZE_MAX = 72;   // 上限原来 40，KPW3 用户嫌小（#713）
    /** 两指距离变化不到这么多（比例）不算捏合：手指放上去的抖动不改字号 */
    static final float PINCH_DEAD = 0.08f;

    /** 捏合开始时字号 base、两指距离 span0，现在距离 span：松手后用的字号（上下限之内）。 */
    static int pinchSize(int base, float span0, float span, int min, int max) {
        if (span0 <= 1f || span <= 0f) return clamp(base, min, max);
        float r = span / span0;
        if (Math.abs(r - 1f) < PINCH_DEAD) return clamp(base, min, max);
        return clamp(Math.round(base * r), min, max);
    }

    /** 按下的位置在哪条边上：-1 左边缘、1 右边缘、0 都不是。edge = 边缘带的宽度（像素）。 */
    static int edgeSide(float x, float w, float edge) {
        if (w <= 0 || edge <= 0) return 0;
        if (x < edge) return -1;
        if (x > w - edge) return 1;
        return 0;
    }

    /** 边缘带宽度：屏幕宽度的 6%，至少 minPx（大约一个指尖）。 */
    static float edgeWidth(float w, float minPx) { return Math.max(minPx, w * 0.06f); }

    /** 从按下到现在移动了 (dx, dy)：是不是一次竖着的划动（超过 slop、竖的至少是横的两倍）。 */
    static boolean vertical(float dx, float dy, float slop) {
        return Math.abs(dy) > slop && Math.abs(dy) > 2 * Math.abs(dx);
    }

    /** 开始时的值 base（0..max），手指往下移动了 dy（往上是负）、屏幕高 h：现在的值。 */
    static int edgeValue(int base, int max, float dy, float h) {
        if (max <= 0 || h <= 0) return 0;
        int v = base + Math.round(-dy / (h * 0.6f) * max);
        return clamp(v, 0, max);
    }

    static int clamp(int v, int lo, int hi) { return v < lo ? lo : v > hi ? hi : v; }
}
