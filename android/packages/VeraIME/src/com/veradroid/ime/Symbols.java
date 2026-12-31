// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.ime;

/**
 * 符号键盘布局与默认页规则（#484：补全中文全角标点，同时保留英文 / 半角符号页）。
 * 纯 Java，不依赖 Android，供 VeraImeService 与 tests-jvm/SymbolsTest 共用。
 */
final class Symbols {
    private Symbols() { }

    /** 中文全角标点页（3 行）：前两行放齐常用全角标点（含顿号、全角冒号/分号/引号/书名号/方括号/省略号/破折号/波浪号）。 */
    static final String[][] CN_ROWS = {
        { "，", "。", "、", "：", "；", "！", "？", "……", "——", "～" },
        { "“", "”", "‘", "’", "（", "）", "《", "》", "【", "】" },
        { "「", "」", "·", "￥", "％", "＋", "－", "＝", "／", "＠" },
    };

    /** 英文 / 半角符号与网址常用页（保留原有数字与 URL 符号）。 */
    static final String[][] EN_ROWS = {
        { "1", "2", "3", "4", "5", "6", "7", "8", "9", "0" },
        { "-", "/", ":", ";", "(", ")", "$", "&", "@" },
        { ".", ",", "?", "!", "'", "\"", "_", "+", "=", "%", "#" },
    };

    static String[][] rows(boolean chinesePage) {
        return chinesePage ? CN_ROWS : EN_ROWS;
    }

    /** 点“符”时默认进入中文全角符号页还是英文/半角符号页：中文普通输入默认进中文全角页，密码/网址/邮箱/英文/假名进半角页。 */
    static boolean defaultChinese(boolean chinese, boolean kana, boolean passwordField, boolean uriField, boolean emailField) {
        return chinese && !kana && !passwordField && !uriField && !emailField;
    }
}
