package com.veradroid.home;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 下拉面板「一键 E-Ink 场景预设」（对标文石 BOOX E-Ink 中心）。
 * 纯 Java 逻辑，无 Android 依赖，便于本机 JVM 单元测试。
 *
 * 4 个预设均由 (KFB_SMOOTH, KFB_DARKEN, KFB_BLEACH) 唯一确定：
 *   0 清晰文字：高清模式(3) + 文字加黑轻(1) + 背景漂白轻(1)
 *   1 均衡图文：均衡模式(2) + 文字加黑关(0) + 背景漂白关(0)
 *   2 漫画深黑：均衡模式(2) + 文字加黑中(2) + 背景漂白中(2)
 *   3 极速滑动：快速模式(1) + 文字加黑关(0) + 背景漂白关(0)
 */
final class EinkPresets {
    private EinkPresets() { }

    static final class Preset {
        final String label;
        final int smooth;
        final int darken;
        final int bleach;

        Preset(String label, int smooth, int darken, int bleach) {
            this.label = label;
            this.smooth = smooth;
            this.darken = darken;
            this.bleach = bleach;
        }
    }

    static final Preset[] ALL = {
        new Preset("清晰文字", 3, 1, 1),
        new Preset("均衡图文", 2, 0, 0),
        new Preset("漫画深黑", 2, 2, 2),
        new Preset("极速滑动", 1, 0, 0),
    };

    /** 返回当前参数完全匹配的预设下标；若手动微调偏离所有预设则返回 -1。 */
    static int match(int smooth, int darken, int bleach) {
        for (int i = 0; i < ALL.length; i++) {
            Preset p = ALL[i];
            if (p.smooth == smooth && p.darken == darken && p.bleach == bleach) return i;
        }
        return -1;
    }

    /**
     * 将预设写入应用专属 spec 字符串：保留非冲突键（如 DENSITY / KEEPALIVE / TAPZONE / KFB_ANIM_MODE），
     * 清除与 KFB_SMOOTH 冲突的细项键，并原子写入 KFB_SMOOTH / KFB_DARKEN / KFB_BLEACH。
     */
    static String applyToSpec(String currentSpec, int presetIndex) {
        if (presetIndex < 0 || presetIndex >= ALL.length) return currentSpec == null ? "" : currentSpec;
        Preset p = ALL[presetIndex];
        Map<String, String> m = parseSpec(currentSpec);
        m.put("KFB_SMOOTH", String.valueOf(p.smooth));
        m.put("KFB_DARKEN", String.valueOf(p.darken));
        m.put("KFB_BLEACH", String.valueOf(p.bleach));
        m.remove("KFB_MODE");
        m.remove("KFB_SCROLLDU");
        m.remove("KFB_CLEAN");
        m.remove("KFB_PACE");
        m.remove("KFB_SCROLLWFM");
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) {
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    /** 生成写入全局设置（HostLink.settings）的多行配置。 */
    static String globalSettingsPayload(int presetIndex) {
        if (presetIndex < 0 || presetIndex >= ALL.length) return "";
        Preset p = ALL[presetIndex];
        return "KFB_SMOOTH=" + p.smooth + "\nKFB_DARKEN=" + p.darken + "\nKFB_BLEACH=" + p.bleach + "\n";
    }

    private static Map<String, String> parseSpec(String spec) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        if (spec == null || "-".equals(spec)) return m;
        for (String part : spec.split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) {
                String k = part.substring(0, eq).trim();
                String v = part.substring(eq + 1).trim();
                if (k.length() > 0) m.put(k, v);
            }
        }
        return m;
    }
}
