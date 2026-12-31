package com.veradroid.home;

/**
 * 扫描版 PDF / 漫画阅读器的硬件 E-Ink LUT 画面增强会话（对标文石 NeoReader 对比度/去底灰体验）。
 * 纯 Java 逻辑，无 Android 依赖，便于本机 JVM 单元测试。
 *
 * 工作方式：
 * - 单独调节「文字加黑 (KFB_DARKEN 0..3)」与「背景漂白 (KFB_BLEACH 0..3)」时，直接经由 EPD FIFO
 *   写入底层 256 字节 LUT（DARKEN / BLEACH），零 CPU 开销、无需重渲染 PDF 页，且不写入全局 settings.conf；
 * - 选用 E-Ink 场景预设且预设的 KFB_SMOOTH 与当前全局不同步时，先快照全局 (KFB_SMOOTH, KFB_DARKEN, KFB_BLEACH)，
 *   再写入全局设置并同步发 DARKEN / BLEACH 立即生效；
 * - 退出或切离阅读器（onPause / close）时自动恢复原全局设置，避免污染桌面与其它应用。
 */
final class ImageReaderEink {
    private ImageReaderEink() { }

    static final String[] LEVELS = { "关", "轻", "中", "强" };

    /** 宿主控制桥抽象（Android 侧接 HostLink，JVM 测试侧可注入 mock）。 */
    interface Bridge {
        int readGlobal(String key, int def);
        void epd(String line);
        void settings(String payload);
        /**
         * 记下 / 清掉“全局设置被这次阅读临时改过，原值是这些”（snapshot = "smooth;darken;bleach"，null = 清掉）。
         * 预设要换刷新档位时只能临时改全局设置、离开阅读器时改回去；要是这中间桌面进程被系统回收（低内存机型常见），
         * 以前没人改回去，所有应用从此都带着“漫画深黑”之类的参数。记在磁盘上，桌面下次启动时按它恢复（recover）。
         */
        void pending(String snapshot);
    }

    /** 桌面启动时：上次阅读留下的“全局被临时改过”的记录还在，说明没来得及改回去。返回要写回的全局设置（格式不对返回 null）。 */
    static String recoverSettings(String snapshot) {
        if (snapshot == null) return null;
        String[] p = snapshot.split(";");
        if (p.length != 3) return null;
        try {
            int sm = clamp(Integer.parseInt(p[0].trim()), 0, 4), dk = clamp(Integer.parseInt(p[1].trim()), 0, 3), bl = clamp(Integer.parseInt(p[2].trim()), 0, 3);
            return "KFB_SMOOTH=" + sm + "\nKFB_DARKEN=" + dk + "\nKFB_BLEACH=" + bl + "\n";
        } catch (RuntimeException e) { return null; }
    }

    /** 单本书的 E-Ink 增强配置；-1 表示跟随全局。 */
    static final class Config {
        int smooth = -1;
        int darken = -1;
        int bleach = -1;

        boolean isFollowGlobal() {
            return smooth < 0 && darken < 0 && bleach < 0;
        }

        void reset() {
            smooth = -1;
            darken = -1;
            bleach = -1;
        }

        void applyPreset(int presetIndex) {
            if (presetIndex < 0 || presetIndex >= EinkPresets.ALL.length) return;
            EinkPresets.Preset p = EinkPresets.ALL[presetIndex];
            smooth = p.smooth;
            darken = p.darken;
            bleach = p.bleach;
        }

        void setDarken(int level) {
            darken = clamp(level, 0, 3);
        }

        void setBleach(int level) {
            bleach = clamp(level, 0, 3);
        }

        int effectiveSmooth(int globalSmooth) {
            return smooth >= 0 ? smooth : clamp(globalSmooth, 0, 4);
        }

        int effectiveDarken(int globalDarken) {
            return darken >= 0 ? darken : clamp(globalDarken, 0, 3);
        }

        int effectiveBleach(int globalBleach) {
            return bleach >= 0 ? bleach : clamp(globalBleach, 0, 3);
        }

        int matchedPreset(int globalSmooth, int globalDarken, int globalBleach) {
            if (isFollowGlobal()) return -1;
            return EinkPresets.match(
                effectiveSmooth(globalSmooth),
                effectiveDarken(globalDarken),
                effectiveBleach(globalBleach));
        }

        Config copy() {
            Config c = new Config();
            c.smooth = smooth;
            c.darken = darken;
            c.bleach = bleach;
            return c;
        }

        String encode() {
            return "e1;" + smooth + ";" + darken + ";" + bleach;
        }

        static Config decode(String s) {
            Config c = new Config();
            if (s == null || !s.startsWith("e1;")) return c;
            String[] p = s.split(";");
            try {
                if (p.length > 1) c.smooth = clampNullable(Integer.parseInt(p[1]), 0, 4);
                if (p.length > 2) c.darken = clampNullable(Integer.parseInt(p[2]), 0, 3);
                if (p.length > 3) c.bleach = clampNullable(Integer.parseInt(p[3]), 0, 3);
            } catch (RuntimeException ignored) { }
            return c;
        }
    }

    /** 单次阅读窗口内的 E-Ink 增强会话：负责快照原全局值、实时下发 LUT 与退出恢复。 */
    static final class Session {
        private final Bridge bridge;
        private boolean active;
        private boolean settingsTouched;
        private int savedSmooth = 2;
        private int savedDarken = 0;
        private int savedBleach = 0;

        Session(Bridge bridge) {
            this.bridge = bridge;
        }

        synchronized boolean isActive() { return active; }
        synchronized boolean isSettingsTouched() { return settingsTouched; }

        synchronized int baseSmooth() {
            return active ? savedSmooth : clamp(bridge.readGlobal("KFB_SMOOTH", 2), 0, 4);
        }

        synchronized int baseDarken() {
            return active ? savedDarken : clamp(bridge.readGlobal("KFB_DARKEN", 0), 0, 3);
        }

        synchronized int baseBleach() {
            return active ? savedBleach : clamp(bridge.readGlobal("KFB_BLEACH", 0), 0, 3);
        }

        synchronized void apply(Config cfg) {
            if (cfg == null || cfg.isFollowGlobal()) {
                restore();
                return;
            }
            if (!active) {
                savedSmooth = clamp(bridge.readGlobal("KFB_SMOOTH", 2), 0, 4);
                savedDarken = clamp(bridge.readGlobal("KFB_DARKEN", 0), 0, 3);
                savedBleach = clamp(bridge.readGlobal("KFB_BLEACH", 0), 0, 3);
            }
            int targetSmooth = cfg.effectiveSmooth(savedSmooth);
            int targetDarken = cfg.effectiveDarken(savedDarken);
            int targetBleach = cfg.effectiveBleach(savedBleach);
            boolean needSmoothSettings = (targetSmooth != savedSmooth) || settingsTouched;
            if (needSmoothSettings) {
                if (!settingsTouched) bridge.pending(savedSmooth + ";" + savedDarken + ";" + savedBleach);   // 先记下原值，再动全局
                settingsTouched = true;
                bridge.settings(
                    "KFB_SMOOTH=" + targetSmooth
                        + "\nKFB_DARKEN=" + targetDarken
                        + "\nKFB_BLEACH=" + targetBleach + "\n");
            }
            bridge.epd("DARKEN " + targetDarken);
            bridge.epd("BLEACH " + targetBleach);
            active = true;
        }

        synchronized void restore() {
            if (!active) return;
            if (settingsTouched) {
                bridge.settings(
                    "KFB_SMOOTH=" + savedSmooth
                        + "\nKFB_DARKEN=" + savedDarken
                        + "\nKFB_BLEACH=" + savedBleach + "\n");
            }
            bridge.epd("DARKEN " + savedDarken);
            bridge.epd("BLEACH " + savedBleach);
            if (settingsTouched) bridge.pending(null);     // 全局已经改回去了
            active = false;
            settingsTouched = false;
        }
    }

    static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    private static int clampNullable(int v, int lo, int hi) {
        return v < 0 ? -1 : clamp(v, lo, hi);
    }
}
