package com.veradroid.home;

/**
 * 角落小状态（Wi-Fi + 电量）的纯逻辑：没有 Android 类，JVM 能直接测（tests/mini-status-test.sh）。
 * 目标：墨水屏上只在“显示的东西真的变了”时才重画——电量每变 1%（以前按 5% 一档，和 Kindle 自己显示的对不上，#275）、Wi-Fi 三态、可选的分钟。
 */
final class MiniLogic {
    private MiniLogic() { }

    static final int WIFI_OFF = 0, WIFI_NOLINK = 1, WIFI_LINK = 2;
    static final int BT_OFF = 0, BT_ON = 1, BT_CONN = 2;
    static final int TOP_RIGHT = 0, TOP_LEFT = 1, BOTTOM_RIGHT = 2, BOTTOM_LEFT = 3;
    static final String[] POS_LABELS = { "右上角", "左上角", "右下角", "左下角" };
    static final int STEP = 1;
    static final String[] SIZE_LABELS = { "小", "标准", "大", "特大" };
    static final float[] SIZE_SCALE = { 0.85f, 1f, 1.3f, 1.6f };
    static float scale(int i) { return SIZE_SCALE[i < 0 || i >= SIZE_SCALE.length ? 1 : i]; }

    static int clampPos(int p) { return p < TOP_RIGHT || p > BOTTOM_LEFT ? TOP_RIGHT : p; }
    static boolean right(int pos) { return clampPos(pos) == TOP_RIGHT || clampPos(pos) == BOTTOM_RIGHT; }
    static boolean top(int pos) { return clampPos(pos) == TOP_RIGHT || clampPos(pos) == TOP_LEFT; }

    /** 显示的电量：按 STEP 往下取整（现在 STEP = 1，就是原数）；100 以上显示 100；读不到（<0）返回 -1。 */
    static int battStep(int pct) {
        if (pct < 0) return -1;
        if (pct >= 100) return 100;
        return pct / STEP * STEP;
    }

    /** 校验是否为有效局域网 IPv4（排除空串、0.x、回环 127.x 与链路本地 169.254.x 假地址，#367）。 */
    static boolean isValidLanIp(String lanip) {
        if (lanip == null) return false;
        String ip = lanip.trim();
        if (ip.length() < 7 || ip.indexOf('.') < 0) return false;
        if (ip.startsWith("0.") || ip.startsWith("127.") || ip.startsWith("169.254.")) return false;
        return true;
    }

    /** Wi-Fi 是否真实已连上：开关开、wificonn 未报 0、且具备有效局域网 IP（#367）。 */
    static boolean wifiConnected(String wifi, String lanip, String wificonn) {
        if ("0".equals(wifi)) return false;
        if ("0".equals(wificonn)) return false;
        return isValidLanIp(lanip);
    }

    /** Wi-Fi：宿主 status 里 wifi=0|1 是无线电开关，lanip 有有效地址才算连上。 */
    static int wifiState(String wifi, String lanip) {
        if ("0".equals(wifi)) return WIFI_OFF;
        return isValidLanIp(lanip) ? WIFI_LINK : WIFI_NOLINK;
    }

    /** 蓝牙：宿主 status 里 bton=1 开着，btdev 非空算已连上设备。 */
    static int btState(String bton, String btdev) {
        if (!"1".equals(bton)) return BT_OFF;
        return btdev != null && btdev.trim().length() > 0 ? BT_CONN : BT_ON;
    }

    /** 画面签名：不一样才重画。clockMin < 0 = 不显示时间。 */
    static String signature(int wifi, int pct, boolean charging, int clockMin, int pos) {
        return wifi + "|" + battStep(pct) + "|" + (charging ? 1 : 0) + "|" + clockMin + "|" + clampPos(pos);
    }

    static String signature(int wifi, int bt, boolean btSup, int pct, boolean charging, int clockMin, int pos) {
        return signature(wifi, pct, charging, clockMin, pos) + "|" + (btSup ? bt : -1);
    }

    static boolean changed(String last, String now) { return last == null || !last.equals(now); }

    static String battText(int pct, boolean charging) {
        int s = battStep(pct);
        return s < 0 ? "" : s + "%" + (charging ? "+" : "");
    }

    /** 时间用的“分钟”：小时 * 60 + 分，用来比较（不显示时间时 -1）。 */
    static int clockMinute(boolean show, int hour, int minute) { return show ? hour * 60 + minute : -1; }
}
