package com.veradroid.home;

/**
 * BlockTheme 纯 JVM 单测（#362：2.0.88 经典直角 + 实黑硬阴影与默认圆角线框方格并存）。
 */
public final class BlockThemeTest {
    private static void eq(Object want, Object got, String msg) {
        if (want == null ? got != null : !want.equals(got)) {
            throw new AssertionError(msg + ": want=" + want + " got=" + got);
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        // 1. 归一化与向后兼容：null / 空串 / 未知值一律回落到默认 wireframe
        eq(BlockTheme.WIREFRAME, BlockTheme.normalize(null), "null -> wireframe");
        eq(BlockTheme.WIREFRAME, BlockTheme.normalize(""), "empty -> wireframe");
        eq(BlockTheme.WIREFRAME, BlockTheme.normalize("unknown"), "unknown -> wireframe");
        eq(BlockTheme.WIREFRAME, BlockTheme.normalize("wireframe"), "wireframe -> wireframe");
        eq(BlockTheme.SHADOW, BlockTheme.normalize("shadow"), "shadow -> shadow");
        eq(BlockTheme.SHADOW, BlockTheme.normalize("  SHADOW "), "trimmed uppercase shadow");

        // 2. 索引与双向映射
        eq(0, BlockTheme.indexOf(null), "default index 0");
        eq(0, BlockTheme.indexOf(BlockTheme.WIREFRAME), "wireframe index 0");
        eq(1, BlockTheme.indexOf(BlockTheme.SHADOW), "shadow index 1");
        eq(BlockTheme.WIREFRAME, BlockTheme.valueAt(0), "valueAt 0");
        eq(BlockTheme.SHADOW, BlockTheme.valueAt(1), "valueAt 1");
        eq(BlockTheme.WIREFRAME, BlockTheme.valueAt(-1), "valueAt negative fallback");
        eq(BlockTheme.WIREFRAME, BlockTheme.valueAt(99), "valueAt out-of-range fallback");

        // 3. 默认线框方格参数保持完全不变
        eq(0, BlockTheme.shadePx(BlockTheme.WIREFRAME, 6), "wireframe shade=0");
        eq(16, BlockTheme.radiusPx(BlockTheme.WIREFRAME, 16), "wireframe radius=dp8");
        eq(2, BlockTheme.strokePx(BlockTheme.WIREFRAME, 1.5f), "wireframe stroke 1.5x density");
        eq(2, BlockTheme.strokePx(BlockTheme.WIREFRAME, 2.0f), "wireframe stroke 2.0x density");
        assertTrue(BlockTheme.antiAlias(BlockTheme.WIREFRAME), "wireframe antiAlias=true");
        eq(0, BlockTheme.innerInsetPx(BlockTheme.WIREFRAME, true, 8), "wireframe no inner inset");

        // 4. 硬块阴影参数：0px 直角 + >=3px 硬阴影 + 2px+ 纯黑描边 + 零抗锯齿 + 双线内圈
        eq(3, BlockTheme.shadePx(BlockTheme.SHADOW, 2), "shadow shade min 3px");
        eq(6, BlockTheme.shadePx(BlockTheme.SHADOW, 6), "shadow shade dp3");
        eq(0, BlockTheme.radiusPx(BlockTheme.SHADOW, 16), "shadow radius=0");
        eq(2, BlockTheme.strokePx(BlockTheme.SHADOW, 1.0f), "shadow stroke min 2px");
        eq(3, BlockTheme.strokePx(BlockTheme.SHADOW, 2.0f), "shadow stroke 2.0x density -> 3px");
        assertTrue(!BlockTheme.antiAlias(BlockTheme.SHADOW), "shadow antiAlias=false");
        eq(0, BlockTheme.innerInsetPx(BlockTheme.SHADOW, false, 8), "shadow single frame inner=0");
        eq(8, BlockTheme.innerInsetPx(BlockTheme.SHADOW, true, 8), "shadow double frame inner=dp4");

        // 5. 词条常量校验
        eq(2, BlockTheme.LABELS.length, "2 labels");
        eq("线框方格", BlockTheme.LABELS[0], "label 0");
        eq("硬块阴影", BlockTheme.LABELS[1], "label 1");
        eq("home_block_style", BlockTheme.KEY, "pref key");

        System.out.println("BlockThemeTest OK");
    }
}
