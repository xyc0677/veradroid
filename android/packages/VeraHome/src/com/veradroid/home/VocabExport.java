package com.veradroid.home;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 生词本导出 Anki / 表格（批 F）。纯 Java，JVM 测试 VocabExportTest。
 *
 * Anki：TSV 文本，文件头 #separator:tab / #html:true / #columns / #tags column（Anki 2.1.54 起认，老版本把 # 行当注释跳过）。
 * 字段：正面 = 词，背面 = 释义（有词典结果就填）+ 例句（词加粗）+ 出处；第 4 列标签。字段里的 Tab、换行转成 HTML。
 * .apkg 要在设备上建 SQLite（collection.anki2 + 模型 JSON）再打 zip，Anki 版本间格式也在变，不做；TSV 在电脑版 Anki “文件 › 导入”即可。
 * CSV：通用表格（Excel、Numbers、Quizlet），RFC 4180 引号规则，带 BOM 让 Excel 认 UTF-8。
 */
final class VocabExport {
    private VocabExport() { }

    static final class Row {
        String word = "", context = "", book = "", source = "", definition = "";
        long time;
        Row() { }
        Row(String word, String context, String book, String source, long time) {
            this.word = word == null ? "" : word; this.context = context == null ? "" : context; this.book = book == null ? "" : book;
            this.source = source == null ? "" : source; this.time = time;
        }
    }

    static String esc(String s) { return NotesExport.esc(s == null ? "" : s); }

    /** 字段里的换行 → <br>，Tab → 空格（TSV 里 Tab 是分隔符） */
    private static String field(String html) {
        return html.replace("\r\n", "\n").replace('\r', '\n').replace("\n", "<br>").replace('\t', ' ');
    }

    /** 例句里把这个词（不分大小写，整词）加粗；中文等没有词边界的直接找。 */
    static String bold(String ctx, String word) {
        String c = esc(ctx), w = esc(word);
        if (w.trim().length() == 0) return c;
        boolean latin = spaced(word);
        Pattern p = Pattern.compile((latin ? "(?<![\\p{L}])" : "") + "(" + Pattern.quote(w) + (latin ? "[\\p{L}]{0,3}" : "") + ")" + (latin ? "(?![\\p{L}])" : ""),
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        Matcher m = p.matcher(c);
        return m.find() ? c.substring(0, m.start()) + "<b>" + m.group(1) + "</b>" + c.substring(m.end()) : c;
    }

    /**
     * 拉丁 / 西里尔 / 希腊字母（加撇号、连字符、空格）拼成的词：按整词找。
     * 不用正则的 \p{IsLatin}：桌面 JDK 认，Android 的 ICU 正则不认（真机上导出直接抛 U_ILLEGAL_ARGUMENT_ERROR）。
     */
    static boolean spaced(String w) {
        if (w.length() == 0) return false;
        for (int i = 0; i < w.length(); ) {
            int c = w.codePointAt(i);
            i += Character.charCount(c);
            if (c == '\'' || c == '\u2019' || c == '-' || c == ' ') continue;
            if (!Character.isLetter(c)) return false;
            Character.UnicodeScript sc = Character.UnicodeScript.of(c);
            if (sc != Character.UnicodeScript.LATIN && sc != Character.UnicodeScript.CYRILLIC && sc != Character.UnicodeScript.GREEK) return false;
        }
        return true;
    }

    private static String tag(String s) {
        String t = s == null ? "" : s.trim().replaceAll("[\\s\\p{Punct}　，。、：；！？“”‘’（）《》【】]+", "_").replaceAll("^_+|_+$", "");
        return t.length() > 40 ? t.substring(0, 40) : t;
    }

    static String ankiTsv(List<Row> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append("#separator:tab\n#html:true\n#columns:Front\tBack\tSource\tTags\n#tags column:4\n");
        for (Row r : rows) {
            if (r.word.trim().length() == 0) continue;
            StringBuilder back = new StringBuilder();
            if (r.definition.trim().length() > 0) back.append(esc(r.definition.trim())).append("\n\n");
            if (r.context.trim().length() > 0) back.append(bold(r.context.trim(), r.word.trim()));
            StringBuilder src = new StringBuilder();
            if (r.book.length() > 0) src.append(esc("《" + r.book + "》"));
            StringBuilder tags = new StringBuilder("VeraDroid");
            if ("kindle".equals(r.source)) tags.append(" Kindle");
            else if ("koreader".equals(r.source)) tags.append(" KOReader");
            String bt = tag(r.book);
            if (bt.length() > 0) tags.append(' ').append(bt);
            sb.append(field(esc(r.word.trim()))).append('\t').append(field(back.toString().trim())).append('\t')
              .append(field(src.toString())).append('\t').append(tags).append('\n');
        }
        return sb.toString();
    }

    private static String csvCell(String s) {
        String v = s == null ? "" : s.replace("\r\n", "\n").replace('\r', '\n');
        if (v.indexOf(',') >= 0 || v.indexOf('"') >= 0 || v.indexOf('\n') >= 0 || v.startsWith(" ") || v.endsWith(" ")) v = "\"" + v.replace("\"", "\"\"") + "\"";
        // 表格软件把 = + - @ 开头的当公式
        if (v.length() > 0 && "=+-@".indexOf(v.charAt(0)) >= 0) v = "'" + v;
        return v;
    }

    static String csv(List<Row> rows, TimeZone tz) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        f.setTimeZone(tz == null ? TimeZone.getDefault() : tz);
        StringBuilder sb = new StringBuilder("﻿");
        sb.append("word,context,book,source,added\r\n");
        for (Row r : rows) {
            if (r.word.trim().length() == 0) continue;
            sb.append(csvCell(r.word.trim())).append(',').append(csvCell(r.context.trim())).append(',').append(csvCell(r.book)).append(',')
              .append(csvCell(r.source)).append(',').append(r.time > 0 ? f.format(new Date(r.time)) : "").append("\r\n");
        }
        return sb.toString();
    }

    /** KOReader 生词本（vocabulary_builder.sqlite3 的 vocabulary 表）一行 → 例句：前文 + 词 + 后文。 */
    static String koContext(String prev, String word, String next) {
        String p = prev == null ? "" : prev.trim(), n = next == null ? "" : next.trim(), w = word == null ? "" : word.trim();
        if (p.length() == 0 && n.length() == 0) return "";
        boolean cjk = w.length() > 0 && Character.UnicodeScript.of(w.codePointAt(0)) == Character.UnicodeScript.HAN;
        String sep = cjk ? "" : " ";
        StringBuilder b = new StringBuilder();
        if (p.length() > 0) b.append(p).append(sep);
        b.append(w);
        if (n.length() > 0) b.append(n.matches("^[\\p{Punct}，。、；：！？”’）].*") ? "" : sep).append(n);
        return b.toString().replaceAll("\\s+", " ").trim();
    }
}
