package com.veradroid.home;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 笔记导出（NotesExport）：每种格式和快照（tests-jvm/com/veradroid/home/notes-snap/）逐字比对；文件名转义；转义（HTML / JSON / YAML）；zip。
 * 用法：java NotesExportTest <快照目录> [update]（update = 重写快照，改了格式以后先看 diff 再提交）。
 */
public class NotesExportTest {
    static int fails;
    static void eq(Object a, Object b, String what) { if (a == null ? b != null : !a.equals(b)) { fails++; System.out.println("FAIL " + what + ": [" + a + "] != [" + b + "]"); } }
    static void yes(boolean v, String what) { if (!v) { fails++; System.out.println("FAIL " + what); } }

    static final TimeZone TZ = TimeZone.getTimeZone("Asia/Shanghai");
    static final long NOW = 1797580800000L;   // 2026-12-18 16:00 +08:00

    static NotesExport.Book sample() {
        NotesExport.Book b = new NotesExport.Book("三体：地球往事", "刘慈欣", "三体.epub");
        b.items.add(new NotesExport.Item(0, "第一章 科学边界", 12, 30, "物理学从来就没有存在过，将来也不会存在。", "", 1797494400000L));
        b.items.add(new NotesExport.Item(0, "第一章 科学边界", 100, 140, "第一行\n第二行 <b>&\"引号\"</b>", "我的想法：\n换行\t制表", 1797498000000L));
        b.items.add(new NotesExport.Item(3, null, 5, 9, "没有目录名的章节", "a\\b \"q\"", 0));
        b.items.add(new NotesExport.Item(-1, null, 0, 6, "导入时没对上位置", "", 1797501600000L));
        return b;
    }

    static NotesExport.Book english() {
        NotesExport.Book b = new NotesExport.Book("Walden; or, Life in the Woods", "Henry David Thoreau", "walden.txt");
        b.noChapters = true;
        b.items.add(new NotesExport.Item(0, null, 0, 20, "I went to the woods because I wished to live deliberately.", "Famous line", 1797494400000L));
        return b;
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args.length > 0 ? args[0] : "notes-snap");
        boolean update = args.length > 1 && "update".equals(args[1]);
        List<NotesExport.Book> both = new ArrayList<NotesExport.Book>(Arrays.asList(sample(), english()));
        String[][] cases = {
            { "md", NotesExport.MD }, { "html", NotesExport.HTML }, { "json", NotesExport.JSON }, { "txt", NotesExport.TXT },
            { "clippings", NotesExport.CLIPPINGS }, { "obsidian", NotesExport.OBSIDIAN }, { "joplin", NotesExport.JOPLIN },
            { "logseq", NotesExport.LOGSEQ }, { "xmnote", NotesExport.XMNOTE },
        };
        for (String[] c : cases) {
            snap(dir, update, c[0] + ".one", NotesExport.render(c[1], sample(), NOW, TZ));
            snap(dir, update, c[0] + ".en", NotesExport.render(c[1], english(), NOW, TZ));
        }
        snap(dir, update, "html.all", NotesExport.renderAll(NotesExport.HTML, both, NOW, TZ));
        snap(dir, update, "json.all", NotesExport.renderAll(NotesExport.JSON, both, NOW, TZ));
        snap(dir, update, "clippings.all", NotesExport.renderAll(NotesExport.CLIPPINGS, both, NOW, TZ));
        snap(dir, update, "memo.one", NotesExport.memo(sample(), sample().items.get(1)));

        // 文件名
        eq(NotesExport.safeName("三体：地球往事", "x"), "三体：地球往事", "full-width colon kept");
        eq(NotesExport.safeName("a/b\\c:d*e?f\"g<h>i|j", "x"), "a_b_c_d_e_f_g_h_i_j", "windows forbidden");
        eq(NotesExport.safeName("Book #1 [draft] ^x", "x"), "Book _1 _draft_ _x", "obsidian link chars");
        eq(NotesExport.safeName("  ..hidden. ", "x"), "hidden", "leading / trailing dots and spaces");
        eq(NotesExport.safeName("con", "x"), "con_", "windows reserved");
        eq(NotesExport.safeName("LPT1.txt", "x"), "LPT1.txt_", "reserved with ext");
        eq(NotesExport.safeName("", "fb"), "fb", "empty fallback");
        eq(NotesExport.safeName("///", "fb"), "fb", "only bad chars");
        eq(NotesExport.safeName("line1\nline2\ttab", "x"), "line1_line2_tab", "control chars");
        eq(NotesExport.safeName("a   b", "x"), "a b", "spaces collapsed");
        StringBuilder emo = new StringBuilder();
        for (int i = 0; i < 79; i++) emo.append('书');
        emo.append("😀😀");
        String e80 = NotesExport.safeName(emo.toString(), "x");
        eq(e80.codePointCount(0, e80.length()), 80, "80 code points");
        yes(e80.endsWith("😀") && !Character.isHighSurrogate(e80.charAt(e80.length() - 1)), "emoji not split");
        eq(NotesExport.relPath(NotesExport.OBSIDIAN, sample()), "Obsidian/三体：地球往事.md", "obsidian path");
        eq(NotesExport.relPath(NotesExport.LOGSEQ, english()), "Logseq/pages/Walden; or, Life in the Woods.md", "logseq path");
        eq(NotesExport.relPath(NotesExport.HTML, english()), "Walden; or, Life in the Woods.html", "html path");

        // 转义
        eq(NotesExport.jstr("a\"b\\c\n\u0001 "), "\"a\\\"b\\\\c\\n\\u0001\\u2028\"", "json escape");
        eq(NotesExport.esc("<a href='x'>&</a>"), "&lt;a href=&#39;x&#39;&gt;&amp;&lt;/a&gt;", "html escape");
        eq(NotesExport.yq("say \"hi\"\\ \n next"), "\"say \\\"hi\\\"\\\\   next\"", "yaml quote");
        eq(NotesExport.iso(NOW, TZ), "2026-12-18T16:00:00+08:00", "iso with colon offset");

        // 同名书、合成文件
        List<NotesExport.Book> dup = new ArrayList<NotesExport.Book>(Arrays.asList(english(), english(), sample()));
        List<String> fmts = Arrays.asList(NotesExport.MD, NotesExport.CLIPPINGS, NotesExport.OBSIDIAN);
        List<String[]> files = NotesExport.files(fmts, dup, NOW, TZ);
        List<String> names = new ArrayList<String>();
        for (String[] f : files) names.add(f[0]);
        eq(names.toString(), "[Walden; or, Life in the Woods.md, Walden; or, Life in the Woods (2).md, 三体：地球往事.md, My Clippings.txt, "
            + "Obsidian/Walden; or, Life in the Woods.md, Obsidian/Walden; or, Life in the Woods (2).md, Obsidian/三体：地球往事.md]", "file list");
        byte[] z = NotesExport.zip(files);
        ZipInputStream zi = new ZipInputStream(new ByteArrayInputStream(z));
        int n = 0;
        ZipEntry ze;
        while ((ze = zi.getNextEntry()) != null) { if (n == 2) eq(ze.getName(), "三体：地球往事.md", "zip utf-8 name"); n++; }
        eq(n, files.size(), "zip entries");

        // 导出的 Clippings 能被导入读回来（位置、笔记挂回划线）
        List<ClippingsImport.Clip> back = ClippingsImport.parse(NotesExport.renderAll(NotesExport.CLIPPINGS, both, NOW, TZ), TZ);
        List<ClippingsImport.Book> bb = ClippingsImport.books(back);
        eq(bb.size(), 2, "round trip books");
        eq(bb.get(0).title, "三体：地球往事", "round trip title");
        eq(bb.get(0).author, "刘慈欣", "round trip author");
        eq(bb.get(0).clips.size(), 4, "round trip clips");
        eq(bb.get(0).clips.get(1).note, "我的想法：\n换行\t制表", "round trip note attached");
        eq(bb.get(0).clips.get(0).time, 1797494400000L, "round trip time");
        eq(bb.get(1).clips.get(0).note, "Famous line", "round trip en note");

        if (fails > 0) { System.out.println("NotesExportTest: " + fails + " failures"); System.exit(1); }
        System.out.println("NotesExportTest: ok");
    }

    static void snap(File dir, boolean update, String name, String got) throws Exception {
        File f = new File(dir, name);
        if (update) { dir.mkdirs(); java.io.FileOutputStream o = new java.io.FileOutputStream(f); try { o.write(got.getBytes("UTF-8")); } finally { o.close(); } return; }
        if (!f.isFile()) { fails++; System.out.println("FAIL snapshot missing: " + f + " (run with update)"); return; }
        String want = new String(read(f), "UTF-8");
        if (!want.equals(got)) {
            fails++;
            int i = 0;
            while (i < want.length() && i < got.length() && want.charAt(i) == got.charAt(i)) i++;
            System.out.println("FAIL snapshot " + name + " differs at " + i + ": want [" + snip(want, i) + "] got [" + snip(got, i) + "]");
        }
    }

    static String snip(String s, int i) { return s.substring(Math.max(0, i - 20), Math.min(s.length(), i + 40)).replace("\n", "\\n"); }

    /** 不用 java.nio.file：这些测试也在 Android 7.1 的 ART 上跑（dalvikvm，ICU 正则），那里没有 File.toPath。 */
    static byte[] read(File f) throws Exception {
        java.io.InputStream in = new java.io.FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            return b.toByteArray();
        } finally { in.close(); }
    }
}
