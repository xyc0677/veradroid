package com.veradroid.home;

import java.util.Locale;

/**
 * 点屏翻页区（TAPZONE）的前台页面判断（R67 / #470，纯 Java，tests-jvm/TapZoneRulesTest 直接测）。
 *
 * 问题根因：用户在第三方阅读 App（如微信读书 / 多看 / 掌阅 / 番茄 / 起点 / Legado）的“应用优化”里开启
 * “点屏幕两侧翻页”或“全屏下一页（单手）”后，veradroid-input 只按 /dev/kfb/fg 里的包名拦截短按，
 * 导致切回该应用的书架 / 书库 / 详情 / 设置页时点击书本封面被吞掉转成翻页键，书库里点书打不开。
 * 此外，若 VeraHome 自身包名被写入 TAPZONE，连本地书库也点不开书。
 *
 * 做法：HostService 已知顶层 (pkg, cls)，在非阅读界面通过 TapZones.cover("nonreader", true) 写
 * /dev/kfb/home/tzoff 临时放行触摸，回到阅读页自动恢复点屏翻页。单 Activity 阅读引擎（如 KOReader）不拦截。
 */
final class TapZoneRules {
    private TapZoneRules() { }

    /** 属于 VeraHome 自身或输入法的包名：永不写入 TAPZONE，也不启用点屏翻页拦截。 */
    static boolean isSelfPackage(String pkg) {
        if (pkg == null || pkg.length() == 0) return true;
        return "home".equals(pkg)
            || "com.veradroid.home".equals(pkg)
            || pkg.startsWith("com.veradroid.home.")
            || "com.veradroid.ime".equals(pkg);
    }

    /** 单 Activity 阅读引擎（书架与正文在同一个 Activity，不能按类名放行）。 */
    static boolean isSingleActivityReader(String pkg) {
        if (pkg == null) return false;
        return pkg.equals("org.koreader.launcher") || pkg.startsWith("org.koreader.launcher.");
    }

    /** 明确是非阅读页面（书架 / 书库 / 首页 / 书城 / 搜索 / 详情 / 登录 / 设置等）的短类名关键词。 */
    private static final String[] NON_READER_TOKENS = {
        "bookshelf", "shelf", "bookrack", "bookcase", "library",
        "bookstore", "store", "mall", "discover", "search",
        "setting", "pref", "login", "signin", "auth", "account",
        "profile", "mine", "detail", "bookinfo", "intro",
        "catalog", "directory", "splash", "welcome", "guide",
        "rank", "category", "picker", "browser", "home", "main"
    };

    /**
     * 微信读书（墨水屏版 / 手机版）：阅读页是单独的 ReaderFragmentActivity，书架 / 书城 / 搜索 / 登录都在
     * WeReadFragmentActivity 里（30 份真机诊断：前者出现 1344 次、后者 454 次，另有启动页 LauncherActivity）。
     * 后者的类名里没有上面任何一个关键词，以前被当成阅读页：书架上点两侧的书被换成翻页键，书架跟着滚、点不开书
     * （#645 / #646 / #650）。所以对它不猜关键词：类名里带 reader 的才是阅读页，别的一律不是。
     * 返回 1 = 阅读页，0 = 不是阅读页，-1 = 不是微信读书 / 没有类名（交给下面的通用规则）。
     */
    static int wereadPage(String pkg, String cls) {
        if (pkg == null || !(pkg.equals("com.tencent.weread") || pkg.startsWith("com.tencent.weread."))) return -1;
        if (cls == null || cls.length() == 0) return -1;
        int dot = cls.lastIndexOf('.');
        String simple = (dot >= 0 ? cls.substring(dot + 1) : cls).toLowerCase(Locale.US);
        return simple.contains("reader") ? 1 : 0;
    }

    /**
     * 当前顶层 (pkg, cls) 是否明确为非阅读界面（如书架 / 书库 / 首页 / 详情 / 设置）：
     * 返回 true 时应暂停 tap zone，避免点书或按钮被转成翻页键而打不开。
     */
    static boolean nonReaderActivity(String pkg, String cls) {
        if (isSelfPackage(pkg)) return true;
        if (isSingleActivityReader(pkg)) return false;
        int wr = wereadPage(pkg, cls);
        if (wr >= 0) return wr == 0;
        if (cls == null || cls.length() == 0) return false;
        int dot = cls.lastIndexOf('.');
        String simple = (dot >= 0 ? cls.substring(dot + 1) : cls).toLowerCase(Locale.US);
        if (simple.length() == 0) return false;
        for (String tok : NON_READER_TOKENS) {
            if (simple.contains(tok)) return true;
        }
        return false;
    }
}
