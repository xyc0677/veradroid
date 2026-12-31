package com.veradroid.home;

/** 下拉面板「一键 E-Ink 场景预设」单元测试（EinkPresets.java）。 */
public class EinkPresetsTest {
    static int fails = 0;

    static void eq(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) {
            System.out.println("FAIL " + what + ": want=" + want + " got=" + got);
            fails++;
        }
    }

    static void ok(boolean b, String what) {
        if (!b) {
            System.out.println("FAIL " + what);
            fails++;
        }
    }

    public static void main(String[] args) {
        eq(4, EinkPresets.ALL.length, "4 presets defined");
        eq("清晰文字", EinkPresets.ALL[0].label, "preset 0 label");
        eq("均衡图文", EinkPresets.ALL[1].label, "preset 1 label");
        eq("漫画深黑", EinkPresets.ALL[2].label, "preset 2 label");
        eq("极速滑动", EinkPresets.ALL[3].label, "preset 3 label");

        // 精确匹配
        eq(0, EinkPresets.match(3, 1, 1), "match crisp text");
        eq(1, EinkPresets.match(2, 0, 0), "match balanced");
        eq(2, EinkPresets.match(2, 2, 2), "match comic");
        eq(3, EinkPresets.match(1, 0, 0), "match fast scroll");

        // 手动微调偏离任意一项时自动取消高亮（返回 -1）
        eq(-1, EinkPresets.match(3, 0, 1), "deviated darken");
        eq(-1, EinkPresets.match(3, 1, 2), "deviated bleach");
        eq(-1, EinkPresets.match(4, 0, 0), "deviated smooth");
        eq(-1, EinkPresets.match(2, 2, 1), "deviated comic bleach");

        // applyToSpec：保留非冲突键、清除 KFB_SMOOTH 冲突键、写入三项参数
        String spec = EinkPresets.applyToSpec("DENSITY=240;KEEPALIVE=1;KFB_MODE=1;KFB_PACE=50;KFB_ANIM_MODE=0", 2);
        ok(spec.contains("DENSITY=240"), "preserve DENSITY");
        ok(spec.contains("KEEPALIVE=1"), "preserve KEEPALIVE");
        ok(spec.contains("KFB_ANIM_MODE=0"), "preserve KFB_ANIM_MODE");
        ok(!spec.contains("KFB_MODE="), "strip conflicting KFB_MODE");
        ok(!spec.contains("KFB_PACE="), "strip conflicting KFB_PACE");
        ok(spec.contains("KFB_SMOOTH=2"), "set KFB_SMOOTH=2");
        ok(spec.contains("KFB_DARKEN=2"), "set KFB_DARKEN=2");
        ok(spec.contains("KFB_BLEACH=2"), "set KFB_BLEACH=2");

        // 从 "-" 或 null 覆盖
        String fromDash = EinkPresets.applyToSpec("-", 0);
        eq("KFB_SMOOTH=3;KFB_DARKEN=1;KFB_BLEACH=1", fromDash, "applyToSpec from dash");

        // 全局配置串
        eq("KFB_SMOOTH=1\nKFB_DARKEN=0\nKFB_BLEACH=0\n", EinkPresets.globalSettingsPayload(3), "global payload");

        if (fails > 0) System.exit(1);
        System.out.println("EinkPresetsTest OK");
    }
}
