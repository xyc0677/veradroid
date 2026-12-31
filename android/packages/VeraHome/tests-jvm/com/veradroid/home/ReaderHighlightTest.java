package com.veradroid.home;

import java.util.TimeZone;

/**
 * Day 19B 自带阅读器高亮划线与批注笔记核心逻辑单元测试（纯 Java）。
 * 覆盖：墨水屏长按抗抖动判定、空白/标点落点吸附、中文词/句/段边界、英文句号与小数点区分、
 * 渐进扩选（词 -> 整句 -> 整段）及 NotesExport Markdown 导出格式校验。
 */
public final class ReaderHighlightTest {
    private static void eq(Object a, Object b, String msg) {
        if (a == null ? b != null : !a.equals(b)) throw new AssertionError(msg + ": expected=" + b + " actual=" + a);
    }

    private static void ok(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        // 1. 墨水屏长按容忍半径：至少 18dp 且不小于 touchSlop * 2
        eq(36f, ReaderHighlight.longPressSlopPx(16f, 36f), "min 18dp floor");
        eq(48f, ReaderHighlight.longPressSlopPx(24f, 36f), "2x touchSlop");
        ok(ReaderHighlight.withinLongPressSlop(10f, 10f, 36f), "small diagonal jitter stays valid");
        ok(ReaderHighlight.withinLongPressSlop(36f, 0f, 36f), "exact radius stays valid");
        ok(!ReaderHighlight.withinLongPressSlop(30f, 30f, 36f), "large move cancels long press");
        ok(ReaderHighlight.LONG_PRESS_MS >= 300L && ReaderHighlight.LONG_PRESS_MS <= 450L, "snappy e-ink long press duration");

        // 2. 空白/换行/标点落点吸附：不因按在句号或段尾空格而选不到
        String zh = "春天来了，微风轻轻吹过。湖面泛起层层涟漪！\n第二段在这里开始。";
        int dotIdx = zh.indexOf('。');
        int snappedDot = ReaderHighlight.snapOffset(zh, dotIdx);
        ok(ReaderHighlight.isCjk(zh.charAt(snappedDot)), "punctuation snaps to adjacent CJK char");
        int nlIdx = zh.indexOf('\n');
        int snappedNl = ReaderHighlight.snapOffset(zh, nlIdx);
        ok(ReaderHighlight.isCjk(zh.charAt(snappedNl)), "newline snaps to adjacent content char");

        // 3. 中文句边界（含闭合引号）与段落边界
        String zhQuote = "他说：“读书使人充实。”接着又翻开下一页。\n第二段内容。";
        int p1 = zhQuote.indexOf("充");
        int[] sb1 = ReaderHighlight.sentenceBounds(zhQuote, p1);
        eq("他说：“读书使人充实。”", zhQuote.substring(sb1[0], sb1[1]), "Chinese sentence keeps closing quote");
        int p2 = zhQuote.indexOf("翻");
        int[] sb2 = ReaderHighlight.sentenceBounds(zhQuote, p2);
        eq("接着又翻开下一页。", zhQuote.substring(sb2[0], sb2[1]), "Second sentence starts after previous closing quote");
        int[] pb1 = ReaderHighlight.paragraphBounds(zhQuote, p1);
        eq("他说：“读书使人充实。”接着又翻开下一页。", zhQuote.substring(pb1[0], pb1[1]), "Paragraph spans both sentences");

        // 4. 英文句号拆分 + 保留小数点/版本号
        String en = "Pi is 3.14 today. Next sentence starts here!";
        int piOff = en.indexOf("3.14");
        int[] enSent1 = ReaderHighlight.sentenceBounds(en, piOff);
        eq("Pi is 3.14 today.", en.substring(enSent1[0], enSent1[1]), "Decimal point does not split English sentence");
        int nextOff = en.indexOf("Next");
        int[] enSent2 = ReaderHighlight.sentenceBounds(en, nextOff);
        eq("Next sentence starts here!", en.substring(enSent2[0], enSent2[1]), "Second English sentence");

        // 5. 初始选区与渐进扩选（词 -> 整句 -> 整段）
        int[] initZh = ReaderHighlight.initialBounds(zh, zh.indexOf('微'), false);
        ok(initZh != null && initZh[1] > initZh[0], "initial Chinese selection non-empty");
        ok(ReaderHighlight.canExpandToSentence(zh, initZh[0], initZh[1]), "Chinese word can expand to sentence");
        int[] sentZh = ReaderHighlight.sentenceBounds(zh, (initZh[0] + initZh[1]) / 2);
        eq("春天来了，微风轻轻吹过。", zh.substring(sentZh[0], sentZh[1]), "Expanded Chinese sentence");
        ok(!ReaderHighlight.canExpandToSentence(zh, sentZh[0], sentZh[1]), "Full sentence cannot expand to sentence again");
        ok(ReaderHighlight.canExpandToParagraph(zh, sentZh[0], sentZh[1]), "Single sentence can expand to paragraph");
        int[] paraZh = ReaderHighlight.paragraphBounds(zh, (sentZh[0] + sentZh[1]) / 2);
        eq("春天来了，微风轻轻吹过。湖面泛起层层涟漪！", zh.substring(paraZh[0], paraZh[1]), "Expanded Chinese paragraph");
        ok(!ReaderHighlight.canExpandToParagraph(zh, paraZh[0], paraZh[1]), "Full paragraph cannot expand further");

        int[] initEn = ReaderHighlight.initialBounds(en, en.indexOf("sentence") + 2, false);
        eq("sentence", en.substring(initEn[0], initEn[1]), "English initial selection picks full word");
        ok(ReaderHighlight.canExpandToSentence(en, initEn[0], initEn[1]), "English word can expand to sentence");

        // 6. 一键导出 Markdown 内容结构校验（书名、章节、摘录引用、批注、时间）
        NotesExport.Book bk = new NotesExport.Book("月亮与六便士", "毛姆", "moon.epub");
        bk.items.add(new NotesExport.Item(0, "第一章", 10, 26, "满地都是六便士，他却抬头看见了月亮。", "全书核心隐喻", 1700000000000L));
        String md = NotesExport.markdown(bk, 1700003600000L, TimeZone.getTimeZone("Asia/Shanghai"));
        ok(md.contains("# 月亮与六便士"), "Markdown contains book title");
        ok(md.contains("## 第一章"), "Markdown contains chapter heading");
        ok(md.contains("> 满地都是六便士，他却抬头看见了月亮。"), "Markdown contains blockquote excerpt");
        ok(md.contains("**笔记**：全书核心隐喻"), "Markdown contains annotation");
        ok(md.contains("2023-11-15"), "Markdown contains timestamp");

        System.out.println("ReaderHighlightTest: ok");
    }
}
