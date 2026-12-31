package com.veradroid.home;

import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/** KOReader metadata.*.lua 的只读解析（KoLua）：转义、长字符串、注释、嵌套表、数字、坏文件；新旧两种划线格式。 */
public class KoLuaTest {
    static int fails;
    static void eq(Object a, Object b, String what) { if (a == null ? b != null : !a.equals(b)) { fails++; System.out.println("FAIL " + what + ": [" + a + "] != [" + b + "]"); } }

    static final TimeZone TZ = TimeZone.getTimeZone("Asia/Shanghai");

    static long t(int y, int mo, int d, int h, int mi, int s) {
        Calendar c = Calendar.getInstance(TZ); c.clear(); c.set(y, mo - 1, d, h, mi, s); return c.getTimeInMillis();
    }

    public static void main(String[] args) {
        // 基本值
        Map<Object, Object> m = KoLua.map(KoLua.parse("-- we can read Lua syntax here!\nreturn {\n  [\"a\"] = 1, b = -2.5, [3] = true, [\"n\"] = nil, 'x', \"y\"; z = 0x1F,\n  e = 1e3,\n}\n"));
        eq(m.get("a"), 1L, "int");
        eq(m.get("b"), -2.5, "float");
        eq(m.get(3L), Boolean.TRUE, "int key bool");
        eq(m.containsKey("n"), false, "nil dropped");
        eq(m.get(1L), "x", "positional 1");
        eq(m.get(2L), "y", "positional 2");
        eq(m.get("z"), 31L, "hex");
        eq(m.get("e"), 1000.0, "exponent");
        // 字符串转义
        eq(KoLua.parse("\"a\\nb\\tc\\\\d\\\"e\\'f\""), "a\nb\tc\\d\"e'f", "simple escapes");
        eq(KoLua.parse("'\\228\\184\\173\\230\\150\\135'"), "中文", "decimal byte escapes as UTF-8");
        eq(KoLua.parse("\"\\xE4\\xB8\\xAD\""), "中", "hex byte escapes");
        eq(KoLua.parse("\"\\u{4E2D}\\u{1F600}\""), "中😀", "unicode escapes");
        eq(KoLua.parse("\"a\\z   \n   b\""), "ab", "\\z skips whitespace");
        eq(KoLua.parse("\"line1\\\nline2\""), "line1\nline2", "escaped newline");
        eq(KoLua.parse("[[\nlong\nstring ]] ]]"), null, "trailing junk after long string");
        eq(KoLua.parse("[[\nlong\nstring]]"), "long\nstring", "long string drops first newline");
        eq(KoLua.parse("[==[a]]b]=]c]==]"), "a]]b]=]c", "level-2 long string");
        eq(KoLua.parse("\"中文直接写\""), "中文直接写", "raw UTF-8");
        // 注释
        Map<Object, Object> c = KoLua.map(KoLua.parse("return { --[[ block\ncomment ]] a = 1, -- line\n --[==[ x ]==] b = 2 }"));
        eq(c.get("a"), 1L, "after block comment");
        eq(c.get("b"), 2L, "after level comment");
        // 嵌套
        Object deep = KoLua.parse("return { a = { b = { c = { [1] = { d = \"deep\" } } } } }");
        eq(KoLua.str(KoLua.map(KoLua.list(KoLua.map(KoLua.map(KoLua.map(deep).get("a")).get("b")).get("c")).get(0)).get("d")), "deep", "nested tables");
        // 坏文件
        eq(KoLua.parse("return { a = 1"), null, "unclosed table");
        eq(KoLua.parse("return { a = \"x }"), null, "unclosed string");
        eq(KoLua.parse("return { a = os.execute('rm') }"), null, "code is not data");
        eq(KoLua.parse("return { a = 1 } extra"), null, "trailing data");
        eq(KoLua.parse("\"bad \\q escape\""), null, "unknown escape");
        StringBuilder bomb = new StringBuilder("return ");
        for (int i = 0; i < 200; i++) bomb.append('{');
        for (int i = 0; i < 200; i++) bomb.append('}');
        eq(KoLua.parse(bomb.toString()), null, "too deep refused");
        eq(KoLua.parse(null), null, "null");

        // 新格式 annotations
        String neu = "-- ./book.sdr/metadata.epub.lua\nreturn {\n"
            + "    [\"annotations\"] = {\n"
            + "        [1] = {\n            [\"chapter\"] = \"第一章 \\\"开端\\\"\",\n            [\"datetime\"] = \"2024-05-01 10:20:30\",\n"
            + "            [\"drawer\"] = \"lighten\",\n            [\"note\"] = \"我的笔记\\\n第二行\",\n            [\"page\"] = \"/body/DocFragment[3]/body/p[5]/text().12\",\n"
            + "            [\"pageno\"] = 15,\n            [\"pos0\"] = \"/body/DocFragment[3]/body/p[5]/text().12\",\n"
            + "            [\"pos1\"] = \"/body/DocFragment[3]/body/p[5]/text().80\",\n            [\"text\"] = \"划线的原文\",\n        },\n"
            + "        [2] = {\n            [\"chapter\"] = \"第二章\",\n            [\"datetime\"] = \"2024-05-02 08:00:00\",\n            [\"page\"] = \"/body/DocFragment[4]/body/p[1]/text().0\",\n"
            + "            [\"text\"] = \"in 第二章\",\n        },\n"
            + "        [3] = {\n            [\"chapter\"] = \"第三章\",\n            [\"datetime\"] = \"2024-05-03 08:00:00\",\n            [\"note\"] = \"书签上的笔记\",\n"
            + "            [\"page\"] = \"/body/DocFragment[5]/body/p[1]/text().0\",\n        },\n"
            + "        [4] = {\n            [\"datetime\"] = \"2024-04-30 08:00:00\",\n            [\"pos0\"] = { [\"page\"] = 3, [\"x\"] = 10.5, [\"y\"] = 20 },\n"
            + "            [\"pos1\"] = { [\"page\"] = 3, [\"x\"] = 100, [\"y\"] = 40 },\n            [\"text\"] = \"PDF 划线\",\n            [\"pageno\"] = 3,\n        },\n"
            + "    },\n"
            + "    [\"doc_props\"] = {\n        [\"authors\"] = \"作者甲\\\n作者乙\",\n        [\"title\"] = \"测试书\",\n    },\n"
            + "    [\"partial_md5_checksum\"] = \"abc\",\n    [\"percent_finished\"] = 0.25,\n}\n";
        Object root = KoLua.parse(neu);
        List<KoLua.Ann> an = KoLua.annotations(root, TZ);
        eq(an.size(), 3, "new format: plain bookmark dropped, bookmark with note kept");
        eq(an.get(0).text, "PDF 划线", "sorted by time");
        eq(an.get(0).pageno, 3, "pdf pageno");
        eq(an.get(0).fragment, -1, "pdf has no fragment");
        eq(an.get(1).text, "划线的原文", "text");
        eq(an.get(1).note, "我的笔记\n第二行", "note with escaped newline");
        eq(an.get(1).chapter, "第一章 \"开端\"", "chapter with quotes");
        eq(an.get(1).fragment, 2, "DocFragment[3] -> spine 2");
        eq(an.get(1).time, t(2024, 5, 1, 10, 20, 30), "datetime");
        eq(an.get(2).bookmark, true, "bookmark flag");
        eq(an.get(2).note, "书签上的笔记", "bookmark note");
        eq(an.get(2).text, "", "bookmark has no text");
        String[] ta = KoLua.titleAuthor(root);
        eq(ta[0] + "|" + ta[1], "测试书|作者甲,作者乙", "doc_props");

        // 老格式 highlight + bookmarks
        String old = "return {\n  [\"highlight\"] = {\n    [12] = {\n      [1] = {\n        [\"chapter\"] = \"Ch 1\",\n        [\"datetime\"] = \"2021-01-02 03:04:05\",\n"
            + "        [\"pos0\"] = \"/body/DocFragment[2]/body/p[1]/text().0\",\n        [\"pos1\"] = \"/body/DocFragment[2]/body/p[1]/text().9\",\n        [\"text\"] = \"Old style\",\n      },\n"
            + "      [2] = {\n        [\"datetime\"] = \"2021-01-02 03:05:00\",\n        [\"text\"] = \"No note here\",\n      },\n    },\n  },\n"
            + "  [\"bookmarks\"] = {\n    [1] = {\n      [\"datetime\"] = \"2021-01-02 03:04:05\",\n      [\"highlighted\"] = true,\n      [\"notes\"] = \"Old style\",\n"
            + "      [\"page\"] = \"/body/DocFragment[2]/body/p[1]/text().0\",\n      [\"text\"] = \"A real note\",\n    },\n"
            + "    [2] = {\n      [\"datetime\"] = \"2021-01-02 03:05:00\",\n      [\"highlighted\"] = true,\n      [\"notes\"] = \"No note here\",\n"
            + "      [\"text\"] = \"Page 12 No note here @ 2021-01-02 03:05:00\",\n    },\n"
            + "    [3] = {\n      [\"datetime\"] = \"2021-01-03 00:00:00\",\n      [\"notes\"] = \"Page 30\",\n      [\"page\"] = 30,\n      [\"text\"] = \"Page 30 @ 2021-01-03 00:00:00\",\n    },\n  },\n}\n";
        List<KoLua.Ann> ao = KoLua.annotations(KoLua.parse(old), TZ);
        eq(ao.size(), 2, "old format: plain bookmark dropped");
        eq(ao.get(0).text + "|" + ao.get(0).note + "|" + ao.get(0).fragment, "Old style|A real note|1", "old note joined by datetime");
        eq(ao.get(1).text + "|" + ao.get(1).note, "No note here|", "auto bookmark text is not a note");

        if (fails > 0) { System.out.println("KoLuaTest: " + fails + " failures"); System.exit(1); }
        System.out.println("KoLuaTest: ok");
    }
}
