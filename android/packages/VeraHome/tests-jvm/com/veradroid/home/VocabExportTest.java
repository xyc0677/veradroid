package com.veradroid.home;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/** 生词本导出：Anki TSV（文件头、HTML 转义、加粗、Tab/换行、标签）、CSV（引号、公式注入、BOM）、KOReader 例句拼接。 */
public class VocabExportTest {
    static int fails;
    static void eq(Object a, Object b, String what) { if (a == null ? b != null : !a.equals(b)) { fails++; System.out.println("FAIL " + what + ": [" + a + "] != [" + b + "]"); } }

    public static void main(String[] args) {
        List<VocabExport.Row> rows = new ArrayList<VocabExport.Row>();
        rows.add(new VocabExport.Row("serendipity", "It was pure Serendipity that we met.", "Some Book: A Novel", "vera", 1797494400000L));
        VocabExport.Row r2 = new VocabExport.Row("run", "He runs <fast>\tand\nfar & wide.", "", "kindle", 0);
        r2.definition = "v. 跑";
        rows.add(r2);
        rows.add(new VocabExport.Row("  ", "", "", "vera", 0));   // 空词跳过
        rows.add(new VocabExport.Row("書", "我在讀書。", "日記", "koreader", 0));
        String tsv = VocabExport.ankiTsv(rows);
        String want = "#separator:tab\n#html:true\n#columns:Front\tBack\tSource\tTags\n#tags column:4\n"
            + "serendipity\tIt was pure <b>Serendipity</b> that we met.\t《Some Book: A Novel》\tVeraDroid Some_Book_A_Novel\n"
            + "run\tv. 跑<br><br>He <b>runs</b> &lt;fast&gt; and<br>far &amp; wide.\t\tVeraDroid Kindle\n"
            + "書\t我在讀<b>書</b>。\t《日記》\tVeraDroid KOReader 日記\n";
        eq(tsv, want, "anki tsv");
        for (String line : tsv.split("\n")) if (!line.startsWith("#")) eq(line.split("\t", -1).length, 4, "4 columns: " + line);
        eq(VocabExport.bold("Running late, run!", "run"), "Running late, <b>run</b>!", "whole word, not inside another word");

        List<VocabExport.Row> c = new ArrayList<VocabExport.Row>();
        c.add(new VocabExport.Row("=cmd", "say \"hi\", ok", "Book, Two", "vera", 1797494400000L));
        String csv = VocabExport.csv(c, TimeZone.getTimeZone("Asia/Shanghai"));
        eq(csv, "﻿word,context,book,source,added\r\n'=cmd,\"say \"\"hi\"\", ok\",\"Book, Two\",vera,2026-12-17 16:00\r\n", "csv");

        eq(VocabExport.koContext("He was very", "serendipitous", "today."), "He was very serendipitous today.", "ko context");
        eq(VocabExport.koContext("我在", "讀書", "。"), "我在讀書。", "ko context cjk");
        eq(VocabExport.koContext("", "word", ""), "", "no context");
        eq(VocabExport.koContext("End of", "line", ", then"), "End of line, then", "punctuation after");

        if (fails > 0) { System.out.println("VocabExportTest: " + fails + " failures"); System.exit(1); }
        System.out.println("VocabExportTest: ok");
    }
}
