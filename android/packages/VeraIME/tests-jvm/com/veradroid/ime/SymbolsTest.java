package com.veradroid.ime;

import java.util.HashSet;
import java.util.Set;

/**
 * #484：VeraIME 中文全角标点符号表与英文/半角符号页单元测试。
 * java -cp … com.veradroid.ime.SymbolsTest
 */
public class SymbolsTest {
    static int fail = 0;
    static void ok(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fail++; }

    public static void main(String[] args) {
        // 1. 中文全角标点页必须包含全部常用全角标点，且无重复
        String[][] cn = Symbols.rows(true);
        ok(cn.length == 3, "Chinese symbol page has 3 rows");
        Set<String> cnSet = new HashSet<String>();
        for (String[] row : cn) {
            for (String s : row) {
                ok(s != null && s.length() > 0, "non-empty cn symbol");
                ok(cnSet.add(s), "no duplicate cn symbol: " + s);
            }
        }
        String[] requiredCn = {
            "，", "。", "、", "：", "；", "！", "？",
            "“", "”", "‘", "’",
            "（", "）", "《", "》", "【", "】",
            "……", "——", "～"
        };
        for (String s : requiredCn) {
            ok(cnSet.contains(s), "required Chinese full-width symbol present: " + s);
        }

        // 2. 英文/半角符号页完整保留数字与 URL/半角标点
        String[][] en = Symbols.rows(false);
        ok(en.length == 3, "English symbol page has 3 rows");
        Set<String> enSet = new HashSet<String>();
        for (String[] row : en) for (String s : row) ok(enSet.add(s), "no duplicate en symbol: " + s);
        for (String s : new String[] { "0", "1", "9", "-", "/", ":", ";", "(", ")", "$", "&", "@", ".", ",", "?", "!", "'", "\"", "_", "+", "=", "%", "#" }) {
            ok(enSet.contains(s), "required ASCII symbol present: " + s);
        }

        // 3. 默认页选择规则：中文普通框进中文全角页，英文/假名/密码/URL/邮箱进半角页
        ok(Symbols.defaultChinese(true, false, false, false, false), "Chinese normal field -> CN symbols");
        ok(!Symbols.defaultChinese(false, false, false, false, false), "English mode -> EN symbols");
        ok(!Symbols.defaultChinese(true, true, false, false, false), "Kana mode -> EN symbols");
        ok(!Symbols.defaultChinese(true, false, true, false, false), "Password field -> EN symbols");
        ok(!Symbols.defaultChinese(true, false, false, true, false), "URI field -> EN symbols");
        ok(!Symbols.defaultChinese(true, false, false, false, true), "Email field -> EN symbols");

        // 4. 每一行在各种墨水屏宽度下都能被 KeyGrid 正常切分
        int[] widths = { 600, 758, 1072, 1272, 1860 };
        for (boolean page : new boolean[] { true, false }) {
            for (String[] row : Symbols.rows(page)) {
                float[] w = new float[row.length];
                for (int i = 0; i < w.length; i++) w[i] = 1f;
                for (int sw : widths) {
                    int[] e = KeyGrid.edges(sw, w);
                    boolean valid = e.length == row.length + 1 && e[0] == 0 && e[row.length] == sw;
                    for (int i = 0; i < row.length; i++) valid &= (e[i + 1] - e[i]) >= 40;
                    ok(valid, "KeyGrid edges valid for page=" + (page ? "cn" : "en") + " cols=" + row.length + " w=" + sw);
                }
            }
        }

        System.out.println(fail == 0 ? "SymbolsTest: all passed" : "SymbolsTest: " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
}
