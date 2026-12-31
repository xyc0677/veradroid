package com.veradroid.home;

/**
 * 界面语言“跟随系统”的规则（纯 Java，测试见 tests-jvm/.../LangRuleTest.java；方案见 docs/i18n.md 2.6）。
 *
 * 桌面、第三方应用、宿主画面用同一种语言，依据只有一个：Android 的系统语言。宿主没有 VD_LANG 时直接读它（common.sh vd_desk_lang）。
 * 所以选了具体语言再选回“跟随系统”时，Android 的系统语言也要还原。
 */
final class LangRule {
    private LangRule() { }

    static boolean explicit(String code) { return "zh".equals(code) || "en".equals(code) || "ja".equals(code); }

    /** 系统语言 → 界面语言：zh* 中文（空的也算），ja* 日文，其它英文。宿主 vd_desk_lang 是同一套。 */
    static String of(String tag) {
        if (tag == null || tag.length() == 0 || tag.startsWith("zh")) return "zh";
        return tag.startsWith("ja") ? "ja" : "en";
    }

    /**
     * 从 from 换到 to 时，要记下来的“原来的系统语言”：只在从“跟随系统”换到具体语言时记（那时系统语言还没被我们改过）；
     * 不用记返回 null。
     */
    static String remember(String from, String to, String sysTag) {
        return !explicit(from) && explicit(to) && sysTag != null && sysTag.length() > 0 ? sysTag : null;
    }

    /**
     * 选回“跟随系统”时系统语言改成什么：记着原来的就用原来的；老版本里选过、没记下来的，按 Kindle 自己的语言（宿主发布的 KINDLE_LANG）；
     * 都没有 = 中文（出厂的样子）。
     */
    static String restoreTag(String saved, String kindle) {
        if (saved != null && saved.length() > 0) return saved;
        return "en".equals(kindle) ? "en-US" : "ja".equals(kindle) ? "ja-JP" : "zh-CN";
    }
}
