package com.veradroid.home;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 导入的划线对书（NotesImport.match）、在书里找位置（locate）、并进已有笔记去重（merge）。 */
public class NotesImportTest {
    static int fails;
    static void eq(Object a, Object b, String what) { if (a == null ? b != null : !a.equals(b)) { fails++; System.out.println("FAIL " + what + ": [" + a + "] != [" + b + "]"); } }

    public static void main(String[] args) {
        List<NotesImport.Cand> lib = Arrays.asList(
            new NotesImport.Cand("/b/santi.epub", "刘慈欣", "三体", "三体", "santi"),
            new NotesImport.Cand("/b/santi2.epub", "刘慈欣", "三体Ⅱ：黑暗森林", "三体Ⅱ：黑暗森林", "santi2"),
            new NotesImport.Cand("/b/dune.mobi", "Frank Herbert", "Dune", "Dune", "dune"),
            new NotesImport.Cand("/b/dune-fake.epub", "Somebody Else", "Dune", "Dune", "dune-fake"),
            new NotesImport.Cand("/b/walden.txt", "", "Walden", "", "Walden (Z-Library)"),
            new NotesImport.Cand("/b/a1.epub", "", "Same Title", "", "a1"),
            new NotesImport.Cand("/b/a2.epub", "", "Same Title", "", "a2"));
        eq(NotesImport.match("三体", "刘慈欣", lib), "/b/santi.epub", "exact title");
        eq(NotesImport.match("三体Ⅱ：黑暗森林 (典藏版)", "刘慈欣", lib), "/b/santi2.epub", "subtitle / edition notes");
        eq(NotesImport.match("Dune", "Frank Herbert", lib), "/b/dune.mobi", "author breaks the tie");
        eq(NotesImport.match("Walden; or, Life in the Woods", "Henry David Thoreau", lib), "/b/walden.txt", "longer title contains the short one");
        eq(NotesImport.match("Moby Dick", "Herman Melville", lib), null, "title too different");
        eq(NotesImport.match("Walden", "Henry David Thoreau", lib), "/b/walden.txt", "file name with (Z-Library)");
        eq(NotesImport.match("Same Title", "", lib), null, "two equally good: refuse");
        eq(NotesImport.match("不存在的书", "", lib), null, "missing");
        eq(NotesImport.match("", "", lib), null, "empty title");
        eq(NotesImport.titleKey("The Hobbit: or There and Back Again.epub"), "thehobbit", "main title only");
        eq(NotesImport.titleKey("【精校版】"), "精校版", "all in brackets kept");

        List<String> ch = Arrays.asList("封面", "第一章\n\n物理学从来就没有存在过，\n将来也不会存在。\n\n下一段。", "第二章 给岁月以文明，而不是给文明以岁月。这是一段足够长的正文，用来测试只按开头找。");
        int nx = ch.get(1).indexOf("下一段。");
        eq(Arrays.toString(NotesImport.locate(ch, "下一段。", -1)), "[1, " + nx + ", " + (nx + 4) + "]", "exact");
        int[] r = NotesImport.locate(ch, "物理学从来就没有存在过， 将来也不会存在。", -1);
        eq(r == null ? null : ch.get(r[0]).substring(r[1], r[2]), "物理学从来就没有存在过，\n将来也不会存在。", "whitespace-insensitive");
        eq(Arrays.toString(NotesImport.locate(ch, "给岁月以文明", 2)), "[2, 4, 10]", "hint chapter");
        int[] h = NotesImport.locate(ch, "给岁月以文明，而不是给文明以岁月。这是一段足够长的【尾巴和书里不一样】", -1);
        eq(h == null ? null : h[0] + ":" + h[1], "2:4", "prefix match");
        eq(NotesImport.locate(ch, "完全不在书里", -1), null, "not found");
        eq(NotesImport.locate(null, "x", -1), null, "no text (PDF)");
        eq(NotesImport.locate(ch, "   ", -1), null, "blank quote");

        List<NotesImport.Hl> have = new ArrayList<NotesImport.Hl>();
        have.add(new NotesImport.Hl("1:0:5:1", 1, 4, 30, "物理学从来就没有存在过，将来也不会存在。", "", 1L));
        have.add(new NotesImport.Hl("2:4:20:2", 2, 4, 20, "给岁月以文明，而不是给文明以岁月", "已有笔记", 2L));
        List<NotesImport.Hl> in = new ArrayList<NotesImport.Hl>();
        in.add(new NotesImport.Hl("k1", 1, 4, 30, "物理学从来就没有存在过 将来也不会存在", "导入的笔记", 3L));     // 同一条（标点空白不同）→ 补笔记
        in.add(new NotesImport.Hl("k2", 2, 4, 20, "给岁月以文明，而不是给文明以岁月。", "已有笔记", 4L));                             // 完全一样 → 跳过
        in.add(new NotesImport.Hl("k3", 1, nx, nx + 4, "下一段。", "", 5L));                                          // 新的
        in.add(new NotesImport.Hl("k4", -1, 0, 6, "书里找不到的", "", 6L));                                      // 新的，没位置
        in.add(new NotesImport.Hl("k5", 2, 0, 20, "第二章 给岁月以文明，而不是给文明以岁月。", "", 7L));       // 包含已有那条且位置重叠 → 同一条
        in.add(new NotesImport.Hl("k6", -1, 0, 1, "", "只有笔记", 8L));                                          // 书签上的笔记
        in.add(new NotesImport.Hl("k7", -1, 0, 1, "", "只有笔记", 9L));                                          // 同一条再来
        NotesImport.Result res = NotesImport.merge(have, in);
        eq(res.added + "/" + res.noted + "/" + res.dup + "/" + res.unplaced, "3/1/3/2", "merge counts");
        eq(have.size(), 5, "merged size");
        eq(have.get(0).note, "导入的笔记", "note filled in");
        eq(have.get(1).note, "已有笔记", "note not duplicated");
        // 再导一次全部重复
        List<NotesImport.Hl> again = new ArrayList<NotesImport.Hl>();
        for (NotesImport.Hl x : in) again.add(new NotesImport.Hl(x.id, x.chapter, x.start, x.end, x.text, x.note, x.time));
        NotesImport.Result r2 = NotesImport.merge(have, again);
        eq(r2.added + "/" + r2.noted, "0/0", "second import adds nothing");
        NotesImport.Hl a = new NotesImport.Hl(null, 0, 0, 1, "abc", "", 5L), b = new NotesImport.Hl(null, 0, 0, 1, "ABC!", "", 5L);
        eq(NotesImport.id("kindle", a), NotesImport.id("kindle", b), "id ignores case / punctuation");

        if (fails > 0) { System.out.println("NotesImportTest: " + fails + " failures"); System.exit(1); }
        System.out.println("NotesImportTest: ok");
    }
}
