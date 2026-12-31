package com.veradroid.home;

import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

/** Kindle My Clippings.txt 解析（ClippingsImport）：多种固件语言的类型 / 页码 / 位置 / 日期、BOM、CRLF、书名里的括号、去重、笔记挂到划线、书签不要。 */
public class ClippingsImportTest {
    static int fails;
    static void eq(Object a, Object b, String what) { if (a == null ? b != null : !a.equals(b)) { fails++; System.out.println("FAIL " + what + ": [" + a + "] != [" + b + "]"); } }

    static final TimeZone TZ = TimeZone.getTimeZone("Asia/Shanghai");

    static long t(int y, int mo, int d, int h, int mi, int s) {
        Calendar c = Calendar.getInstance(TZ);
        c.clear();
        c.set(y, mo - 1, d, h, mi, s);
        return c.getTimeInMillis();
    }

    static ClippingsImport.Clip one(String head, String meta, String body) {
        List<ClippingsImport.Clip> l = ClippingsImport.parse(head + "\r\n" + meta + "\r\n\r\n" + body + "\r\n==========\r\n", TZ);
        if (l.size() != 1) { fails++; System.out.println("FAIL parse count " + l.size() + " for " + meta); return new ClippingsImport.Clip(); }
        return l.get(0);
    }

    static void check(String what, ClippingsImport.Clip c, int kind, int page, int ls, int le, long time) {
        eq(c.kind, kind, what + " kind");
        eq(c.page, page, what + " page");
        eq(c.locStart, ls, what + " loc start");
        eq(c.locEnd, le, what + " loc end");
        eq(c.time, time, what + " time");
    }

    public static void main(String[] args) {
        long T = t(2024, 3, 5, 21, 12, 33);
        check("en", one("Dune (Frank Herbert)", "- Your Highlight on page 12 | Location 123-125 | Added on Tuesday, March 5, 2024 9:12:33 PM", "x"), 0, 12, 123, 125, T);
        check("en loc only", one("Dune (Frank Herbert)", "- Your Highlight on Location 1234-1236 | Added on Tuesday, March 5, 2024 9:12:33 PM", "x"), 0, -1, 1234, 1236, T);
        check("en note", one("Dune (Frank Herbert)", "- Your Note on page 12 | Location 125 | Added on Tuesday, March 5, 2024 9:12:33 PM", "x"), 1, 12, 125, 125, T);
        check("en bookmark", one("Dune (Frank Herbert)", "- Your Bookmark on page 3 | Location 40 | Added on Tuesday, March 5, 2024 9:12:33 PM", ""), 2, 3, 40, 40, T);
        check("en 12 AM", one("A (B)", "- Your Highlight on Location 5-6 | Added on Tuesday, March 5, 2024 12:05:00 AM", "x"), 0, -1, 5, 6, t(2024, 3, 5, 0, 5, 0));
        check("en 12 PM", one("A (B)", "- Your Highlight on Location 5-6 | Added on Tuesday, March 5, 2024 12:05:00 PM", "x"), 0, -1, 5, 6, t(2024, 3, 5, 12, 5, 0));
        check("old en", one("Old Book (Someone)", "- Highlight Loc. 1234-36 | Added on Wednesday, March 21, 2012, 10:07 PM", "x"), 0, -1, 1234, 1236, t(2012, 3, 21, 22, 7, 0));
        check("old en carry", one("Old Book (Someone)", "- Highlight Loc. 1298-02 | Added on Wednesday, March 21, 2012, 10:07 PM", "x"), 0, -1, 1298, 1302, t(2012, 3, 21, 22, 7, 0));
        check("zh", one("三体 (刘慈欣)", "- 您在第 12 页（位置 #123-125）的标注 | 添加于 2024年3月5日星期二 下午9:12:33", "x"), 0, 12, 123, 125, T);
        check("zh loc", one("三体 (刘慈欣)", "- 您在位置 #1234-1236的标注 | 添加于 2024年3月5日星期二 下午9:12:33", "x"), 0, -1, 1234, 1236, T);
        check("zh note", one("三体 (刘慈欣)", "- 您在位置 #1236 的笔记 | 添加于 2024年3月5日星期二 上午9:12:33", "x"), 1, -1, 1236, 1236, t(2024, 3, 5, 9, 12, 33));
        check("zh bookmark", one("三体 (刘慈欣)", "- 您在第 3 页（位置 #40）的书签 | 添加于 2024年3月5日星期二 下午9:12:33", ""), 2, 3, 40, 40, T);
        check("zh noon", one("三体 (刘慈欣)", "- 您在位置 #1-2的标注 | 添加于 2024年3月5日星期二 下午12:30:00", "x"), 0, -1, 1, 2, t(2024, 3, 5, 12, 30, 0));
        check("zh-tw", one("三體 (劉慈欣)", "- 您在位置 #123-125 的畫線 | 新增於 2024年3月5日 星期二 下午9:12:33", "x"), 0, -1, 123, 125, T);
        check("zh-tw note", one("三體 (劉慈欣)", "- 您在位置 #125 的筆記 | 新增於 2024年3月5日 星期二 下午9:12:33", "x"), 1, -1, 125, 125, T);
        check("ja", one("ノルウェイの森 (村上春樹)", "- 12ページ|位置No. 123-125のハイライト |作成日: 2024年3月5日火曜日 21:12:33", "x"), 0, 12, 123, 125, T);
        check("ja loc", one("ノルウェイの森 (村上春樹)", "- 位置No. 123-125のハイライト |作成日: 2024年3月5日火曜日 21:12:33", "x"), 0, -1, 123, 125, T);
        check("ja note", one("ノルウェイの森 (村上春樹)", "- 位置No. 125のメモ |作成日: 2024年3月5日火曜日 21:12:33", "x"), 1, -1, 125, 125, T);
        check("ja bookmark", one("ノルウェイの森 (村上春樹)", "- 位置No. 40のブックマーク |作成日: 2024年3月5日火曜日 21:12:33", ""), 2, -1, 40, 40, T);
        check("de", one("Der Process (Franz Kafka)", "- Ihre Markierung auf Seite 12 | Position 123-125 | Hinzugefügt am Dienstag, 5. März 2024 21:12:33", "x"), 0, 12, 123, 125, T);
        check("de note", one("Der Process (Franz Kafka)", "- Ihre Notiz bei Position 125 | Hinzugefügt am Dienstag, 5. März 2024 21:12:33", "x"), 1, -1, 125, 125, T);
        check("de bookmark", one("Der Process (Franz Kafka)", "- Ihr Lesezeichen bei Position 40 | Hinzugefügt am Dienstag, 5. März 2024 21:12:33", ""), 2, -1, 40, 40, T);
        check("fr", one("L'Étranger (Albert Camus)", "- Votre surlignement sur la page 12 | emplacement 123-125 | Ajouté le mardi 5 mars 2024 21:12:33", "x"), 0, 12, 123, 125, T);
        check("fr note", one("L'Étranger (Albert Camus)", "- Votre note à l'emplacement 125 | Ajouté le mardi 5 mars 2024 21:12:33", "x"), 1, -1, 125, 125, T);
        check("fr bookmark", one("L'Étranger (Albert Camus)", "- Votre signet à l'emplacement 40 | Ajouté le mardi 5 mars 2024 21:12:33", ""), 2, -1, 40, 40, T);
        check("es", one("Cien años de soledad (Gabriel García Márquez)", "- Tu subrayado en la página 12 | posición 123-125 | Añadido el martes, 5 de marzo de 2024 21:12:33", "x"), 0, 12, 123, 125, T);
        check("es note", one("Cien años de soledad (Gabriel García Márquez)", "- Tu nota en la posición 125 | Añadido el martes, 5 de marzo de 2024 21:12:33", "x"), 1, -1, 125, 125, T);
        check("it", one("Il nome della rosa (Umberto Eco)", "- La tua evidenziazione a pagina 12 | posizione 123-125 | Aggiunto in data martedì 5 marzo 2024 21:12:33", "x"), 0, 12, 123, 125, T);
        check("it bookmark", one("Il nome della rosa (Umberto Eco)", "- Il tuo segnalibro a pagina 3 | posizione 40 | Aggiunto in data martedì 5 marzo 2024 21:12:33", ""), 2, 3, 40, 40, T);
        check("pt", one("Dom Casmurro (Machado de Assis)", "- Seu destaque na página 12 | posição 123-125 | Adicionado: terça-feira, 5 de março de 2024 21:12:33", "x"), 0, 12, 123, 125, T);
        check("pt note", one("Dom Casmurro (Machado de Assis)", "- Sua nota na posição 125 | Adicionado: terça-feira, 5 de março de 2024 21:12:33", "x"), 1, -1, 125, 125, T);

        // 日期单独
        eq(ClippingsImport.parseDate("Thursday, 7 March 2024 08:01:02", TZ), t(2024, 3, 7, 8, 1, 2), "en-GB day month");
        eq(ClippingsImport.parseDate("2024-03-07 08:01:02", TZ), t(2024, 3, 7, 8, 1, 2), "iso");
        eq(ClippingsImport.parseDate("nonsense", TZ), 0L, "junk date");
        eq(ClippingsImport.parseDate("Sunday, May 12, 2019 1:02:03 a.m.", TZ), t(2019, 5, 12, 1, 2, 3), "a.m.");
        eq(ClippingsImport.parseDate("2019年5月12日星期日 凌晨1:02:03", TZ), t(2019, 5, 12, 1, 2, 3), "凌晨");

        // 书名
        eq(join(ClippingsImport.splitTitle("The Book (Vol. 2) (Some Author)")), "The Book (Vol. 2)|Some Author", "title with parens");
        eq(join(ClippingsImport.splitTitle("三体（刘慈欣）")), "三体|刘慈欣", "full width parens");
        eq(join(ClippingsImport.splitTitle("Personal Doc")), "Personal Doc|", "no author");
        eq(join(ClippingsImport.splitTitle("(Only Parens)")), "(Only Parens)|", "only parens");

        // 整个文件：BOM、CRLF、多行正文、去重、改范围、笔记挂上、书签不要
        String file = "﻿三体 (刘慈欣)\r\n- 您在位置 #100-102的标注 | 添加于 2024年3月5日星期二 下午9:00:00\r\n\r\n给岁月以文明\r\n==========\r\n"
            + "三体 (刘慈欣)\r\n- 您在位置 #100-105的标注 | 添加于 2024年3月5日星期二 下午9:01:00\r\n\r\n给岁月以文明，而不是给文明以岁月。\r\n==========\r\n"
            + "三体 (刘慈欣)\r\n- 您在位置 #105 的笔记 | 添加于 2024年3月5日星期二 下午9:02:00\r\n\r\n名句\r\n==========\r\n"
            + "三体 (刘慈欣)\r\n- 您在位置 #300 的书签 | 添加于 2024年3月5日星期二 下午9:03:00\r\n\r\n\r\n==========\r\n"
            + "三体 (刘慈欣)\r\n- 您在位置 #400-401的标注 | 添加于 2024年3月5日星期二 下午9:04:00\r\n\r\n第一段\r\n第二段\r\n==========\r\n"
            + "三体 (刘慈欣)\r\n- 您在位置 #400-401的标注 | 添加于 2024年3月5日星期二 下午9:04:00\r\n\r\n第一段\r\n第二段\r\n==========\r\n"
            + "三体 (刘慈欣)\r\n- 您在位置 #900 的笔记 | 添加于 2024年3月5日星期二 下午9:05:00\r\n\r\n没有对应划线的笔记\r\n==========\r\n"
            + "Dune (Frank Herbert)\r\n- Your Highlight on page 1 | Location 10-12 | Added on Tuesday, March 5, 2024 9:12:33 PM\r\n\r\nFear is the mind-killer.\r\n==========\r\n"
            + "Only Bookmarks (X)\r\n- Your Bookmark on Location 5 | Added on Tuesday, March 5, 2024 9:12:33 PM\r\n\r\n\r\n==========\r\n"
            + "garbage without meta\r\n==========\r\n";
        List<ClippingsImport.Clip> all = ClippingsImport.parse(file, TZ);
        eq(all.size(), 9, "parsed blocks");
        eq(all.get(4).text, "第一段\n第二段", "multi-line body");
        eq(all.get(0).title, "三体", "BOM stripped from title");
        List<ClippingsImport.Book> bs = ClippingsImport.books(all);
        eq(bs.size(), 2, "books (bookmark-only book dropped)");
        ClippingsImport.Book tb = bs.get(0);
        eq(tb.clips.size(), 3, "三体 clips after dedupe");
        eq(tb.clips.get(0).text, "给岁月以文明，而不是给文明以岁月。", "extended highlight replaces shorter");
        eq(tb.clips.get(0).note, "名句", "note attached by location");
        eq(tb.clips.get(1).text, "第一段\n第二段", "exact duplicate kept once");
        eq(tb.clips.get(2).kind, ClippingsImport.NOTE, "orphan note kept as a note");
        eq(bs.get(1).clips.get(0).text, "Fear is the mind-killer.", "en book");

        if (fails > 0) { System.out.println("ClippingsImportTest: " + fails + " failures"); System.exit(1); }
        System.out.println("ClippingsImportTest: ok");
    }

    /** String.join 在 Android 7.1（API 25）上没有（这些测试也在 ART 上跑）。 */
    static String join(String[] a) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.length; i++) { if (i > 0) b.append('|'); b.append(a[i]); }
        return b.toString();
    }
}
