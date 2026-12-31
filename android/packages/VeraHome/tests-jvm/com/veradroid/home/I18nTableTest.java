package com.veradroid.home;

import java.io.StringReader;

/** 界面文字查表（I18nTable）：精确、首尾空白、句式和变量、拼接长句切段、日文没有英文兜底、转义、非中文原样。 */
public class I18nTableTest {
    static int fails;
    static void eq(Object a, Object b, String what) { if (a == null ? b != null : !a.equals(b)) { fails++; System.out.println("FAIL " + what + ": [" + a + "] != [" + b + "]"); } }

    public static void main(String[] args) throws Exception {
        I18nTable en = new I18nTable();
        en.load(new StringReader("# comment\n设置\tSettings\n返回 Kindle\tBack to Kindle\n已下载 {0} 本\t{0} books downloaded\n"
                + "打开 {0}\tOpen {0}\n{0} 和 {1}\t{1} and {0}\n第一行\\n第二行\tLine one\\nLine two\n资深\tAdvanced\n全部自定义项都开放\tAll options unlocked\n"
                + "Wi-Fi\tWi-Fi\n已连接\tConnected\n坏行没有译文\n\t空键\n"));
        eq(en.lookup("设置"), "Settings", "exact");
        eq(en.lookup("  设置 "), "  Settings ", "trim keeps spaces");
        eq(en.lookup("已下载 12 本"), "12 books downloaded", "pattern");
        en.put("已用 {0}", "Elapsed {0}"); en.put("已用 {0}（下载中）", "Elapsed {0} (downloading)");
        eq(en.lookup("已用 {0}（下载中）"), "Elapsed {0} (downloading)", "pattern key looked up literally beats a shorter pattern");
        en.put("{0}分钟", "{0} min"); en.put("{0}小时{1}分钟", "{0} h {1} min");
        eq(en.lookup("2小时30分钟"), "2 h 30 min", "more specific pattern tried first");
        eq(en.lookup("打开 设置"), "Open Settings", "captured group translated");
        eq(en.lookup("甲 和 乙"), "乙 and 甲", "reordered placeholders, untranslated groups kept");
        eq(en.lookup("第一行\n第二行"), "Line one\nLine two", "escaped newline in key");
        eq(en.lookup("设置\n\n返回 Kindle"), "Settings\n\nBack to Kindle", "split by newline");
        eq(en.lookup("资深 · 全部自定义项都开放"), "Advanced · All options unlocked", "split by dot");
        eq(en.lookup("Wi-Fi：已连接"), "Wi-Fi: Connected", "label：value");
        eq(en.lookup("设置\n没有这条"), null, "one part missing -> null");
        eq(en.lookup("没有这条"), null, "missing");
        eq(en.lookup("abc 123"), "abc 123", "non-Chinese unchanged");
        eq(en.lookup(""), null, "empty");
        eq(en.lookup("坏行没有译文"), null, "bad line ignored");
        eq(en.lookup("已下载 3 本"), "3 books downloaded", "cache does not break patterns");
        eq(en.lookup("已下载 3 本"), "3 books downloaded", "cached");
        en.load(new StringReader("共 {0} 个{1}\t{0} in total{1}\n已复习\treviewed\n当前：{0}\tNow: {0}\n"));
        eq(en.lookup("共 5 个 · 已复习"), "5 in total · reviewed", "group with leading dot");
        eq(en.lookup("当前：三体"), "Now: 三体", "untranslatable group (book title) kept");
        eq(en.lookup("设置 · 资深"), "Settings · Advanced", "split after pattern miss");

        // 走查 2.0.203：词条自己带首尾空格的句式；变量是 1 时名词用单数
        en.load(new StringReader("  可用 · 共 {0}\t  free of {0}\n共 {0} 本\t{0} books\n{0} 个应用\t{0} apps\n"));
        eq(en.lookup("  可用 · 共 4.2 GB"), "  free of 4.2 GB", "pattern whose key starts with spaces");
        eq(en.lookup("共 1 本"), "1 book", "singular");
        eq(en.lookup("共 11 本"), "11 books", "11 stays plural");
        eq(en.lookup("共 2.1 本"), "2.1 books", "2.1 stays plural");
        eq(I18nTable.one("page 1 / 1 pages, 3/1 books"), "page 1 / 1 pages, 3/1 books", "fractions untouched");

        I18nTable ja = new I18nTable();
        ja.colon = "：";
        ja.load(new StringReader("设置\t設定\nWi-Fi\tWi-Fi\n已连接\t接続済み\n"));
        eq(ja.lookup("设置"), "設定", "ja exact");
        eq(ja.lookup("返回 Kindle"), null, "ja has no English fallback");
        eq(ja.lookup("Wi-Fi：已连接"), "Wi-Fi：接続済み", "ja keeps full-width colon");
        eq(I18nTable.unescape("a\\\\b\\tc"), "a\\b\tc", "unescape");
        if (args.length == 2) parity(args[0], args[1]);
        if (fails == 0) System.out.println("I18nTableTest: ok"); else System.exit(1);
    }

    /**
     * 日文没有英文兜底（多读一份在老机型上要 1 秒多），所以英文有的原文日文都要查得到。
     * 只有拼句子用的半截（“正在删除 ”，末尾带空格）可以缺：日文语序不同，走整句的句式。
     */
    static void parity(String enFile, String jaFile) throws Exception {
        I18nTable ja = new I18nTable();
        java.io.Reader r = new java.io.InputStreamReader(new java.io.FileInputStream(jaFile), "UTF-8");
        ja.load(r); r.close();
        java.io.BufferedReader b = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(enFile), "UTF-8"));
        for (String l; (l = b.readLine()) != null; ) {
            int tab = l.indexOf('\t');
            if (l.length() == 0 || l.charAt(0) == '#' || tab <= 0) continue;
            String k = I18nTable.unescape(l.substring(0, tab));
            if (k.endsWith(" ")) continue;
            if ((k.indexOf('#') > 0 ? ja.exactOnly(k) : ja.lookup(k)) == null) { fails++; System.out.println("FAIL ja.txt has no translation for: " + k); }
        }
        b.close();
    }
}
