package com.veradroid.home;

import java.util.Locale;

/**
 * 方块外观风格纯逻辑（#362）：
 * - {@link #WIREFRAME}：线框方格（默认，圆角极简线框，保持现有老用户默认视觉完全不变）
 * - {@link #SHADOW}：硬块阴影（2.0.88 经典直角 + 实黑硬阴影，高对比、零灰阶抗锯齿残影）
 */
final class BlockTheme {
    private BlockTheme() { }

    static final String KEY = "home_block_style";
    static final String WIREFRAME = "wireframe";
    static final String SHADOW = "shadow";
    static final String[] LABELS = { "线框方格", "硬块阴影" };
    static final String[] VALUES = { WIREFRAME, SHADOW };

    /** 归一化偏好值：除明确的 shadow 外，一律回落到默认线框方格，保证升级向后兼容。 */
    static String normalize(String raw) {
        if (raw == null) return WIREFRAME;
        String s = raw.trim().toLowerCase(Locale.US);
        return SHADOW.equals(s) ? SHADOW : WIREFRAME;
    }

    static boolean isShadow(String raw) {
        return SHADOW.equals(normalize(raw));
    }

    static int indexOf(String raw) {
        return isShadow(raw) ? 1 : 0;
    }

    static String valueAt(int idx) {
        return idx == 1 ? SHADOW : WIREFRAME;
    }

    /** 阴影偏移像素：线框方格为 0，硬块阴影为右下至少 3px（3dp）实心纯黑硬阴影。 */
    static int shadePx(String raw, int dp3Px) {
        return isShadow(raw) ? Math.max(3, dp3Px) : 0;
    }

    /** 圆角半径像素：硬块阴影严格 0px 直角，线框方格保持 8dp 圆角。 */
    static int radiusPx(String raw, int dp8Px) {
        return isShadow(raw) ? 0 : Math.max(0, dp8Px);
    }

    /** 外框描边像素：线框方格保持 1.1x（≥2px），硬块阴影使用 2.0.88 经典 1.5x（≥2px）纯黑描边。 */
    static int strokePx(String raw, float density) {
        float mul = isShadow(raw) ? 1.5f : 1.1f;
        return Math.max(2, Math.round(Math.max(0f, density) * mul));
    }

    /** 硬块阴影关闭抗锯齿，杜绝墨水屏灰阶边缘残影；线框方格保持圆角抗锯齿。 */
    static boolean antiAlias(String raw) {
        return !isShadow(raw);
    }

    /** 双线框内圈偏移像素：仅硬块阴影双线框绘制纯黑内圈细线。 */
    static int innerInsetPx(String raw, boolean dbl, int dp4Px) {
        return (isShadow(raw) && dbl) ? Math.max(2, dp4Px) : 0;
    }
}
