package com.veradroid.home;

/**
 * 阅读器在整本书分完页之前的翻页（纯 Java，tests-jvm/ReaderTurnTest 直接测）。
 *
 * 打开一本书时先只排正在读的那一页（ReaderActivity.showFirst / showProv），整本书在后台读完、分完页才有页表。
 * 大书（上千章的网文）要十几秒到几十秒；以前这段时间里“上一页”什么也不做（prev() 只认页表），
 * 翻到一章的最后一页时整本还没读进来，“下一页”也什么都不做——看起来就是点左边不回翻、章末点了不进下一章。
 * 这里用和整本分页（ReaderActivity.paginate）同样的切法，从章首排到当前位置，找出上一页的起点。
 */
final class ReaderTurn {
    private ReaderTurn() { }

    /** 从 from 开始一页排到哪里（ReaderActivity.pageEnd：画笔、宽高、行距都和正文一样）。 */
    interface Cut { int end(String s, int from); }

    /** 跳过页首的空行（每页都不以空行开头；和 ReaderActivity.paginate 一致）。 */
    static int skipBreaks(String s, int i) {
        while (i < s.length() && (s.charAt(i) == '\n' || s.charAt(i) == '\r')) i++;
        return i;
    }

    /**
     * 这一章里、起点在 before 之前的最后一页的起点；before 前面没有页了（已经是本章第一页）返回 -1。
     * before = Integer.MAX_VALUE：本章最后一页的起点（往回翻进上一章时用）；空章返回 -1。
     */
    static int prevStart(String s, int before, Cut cut) {
        int i = 0, last = -1;
        while (i < s.length()) {
            i = skipBreaks(s, i);
            if (i >= s.length() || i >= before) break;
            last = i;
            int e = cut.end(s, i);
            i = e > i ? e : i + 1;       // 排不下一个字也要往前走，不会死循环
        }
        return last;
    }

    /** Longest text a single page can span (ReaderActivity.pageEnd never takes a window above this). */
    static final int MAX_PAGE_SPAN = 41000;

    /**
     * Where the next picture marker is, looking at most {@code span} chars ahead (s.length() or i + span when there is none).
     * pageEnd used s.indexOf(marker, i) = a scan to the end of the chapter on EVERY page: O(n^2) over a long picture-less chapter
     * (an 8 MB TXT is one chapter: minutes of pagination, and 'previous page' before pagination finished froze the UI thread).
     */
    static int markerLimit(String s, char marker, int i, int span) {
        int to = (int) Math.min((long) s.length(), (long) i + span);
        for (int k = i; k < to; k++) if (s.charAt(k) == marker) return k;
        return to;
    }

    /** How far back from the current page prevStartNear starts laying pages out. */
    static final int NEAR_SPAN = 30000;

    /**
     * prevStart for long chapters: only lays out the last NEAR_SPAN chars before {@code before} (from a paragraph start) instead of the
     * whole chapter from char 0 (4000+ pageEnd calls on the UI thread for a 3M-char TXT read to 90%: ANR). Short chapters
     * behave exactly like prevStart. The page grid can be shifted against the full pagination; it is only used until that is done.
     */
    static int prevStartNear(String s, int before, Cut cut) {
        int b = Math.min(before, s.length());
        if (b <= 2 * NEAR_SPAN) return prevStart(s, before, cut);
        int from = b - NEAR_SPAN;
        int nl = s.indexOf('\n', from);
        if (nl >= 0 && nl < b - 1000) from = nl + 1;
        int i = from, last = -1;
        while (i < s.length()) {
            i = skipBreaks(s, i);
            if (i >= s.length() || i >= before) break;
            last = i;
            int e = cut.end(s, i);
            i = e > i ? e : i + 1;
        }
        return last;
    }

    /**
     * prevStartNear，但知道 before 所在这一段从 floor 开始（TXT 章节另起一页：floor = 本章标题的行首，ReaderChapters.floor）：
     * 段内不长就从 floor 排起，和整本分页（每章从断点重新排）完全一致；floor = 0 或者段太长时同 prevStartNear。
     */
    static int prevStartNear(String s, int before, Cut cut, int floor) {
        int b = Math.min(before, s.length());
        if (floor <= 0 || floor >= b || b - floor > 2 * NEAR_SPAN) return prevStartNear(s, before, cut);
        int i = floor, last = -1;
        while (i < s.length()) {
            i = skipBreaks(s, i);
            if (i >= s.length() || i >= before) break;
            last = i;
            int e = cut.end(s, i);
            i = e > i ? e : i + 1;
        }
        return last;
    }

    /** 这一页 [start, end) 之后本章还有字吗（没有 = 本章最后一页，下一页要进下一章）。 */
    static boolean chapterHasMore(String s, int end) {
        return skipBreaks(s, Math.max(0, end)) < s.length();
    }

    /** 显示桥 SWIPE 的方向（0 下 1 上 2 左 3 右），-1 = 不动画。mode：0 关、1 跟随、2 左、3 右、4 上、5 下、6 自动前后页（下一页往左、上一页往右）。 */
    static int slideDir(int mode, boolean noSwipe, int dir) {
        if (mode <= 0 || mode > 7 || noSwipe) return -1;   // 7 单手模式：和自动前后页一样按翻页方向
        switch (mode) {
        case 2: return 2;
        case 3: return 3;
        case 4: return 1;
        case 5: return 0;
        default: return dir < 0 ? 3 : 2;
        }
    }

    /** 系统设置 → 显示“翻页动画方向”（R67 / #470）：0 跟随点击、1 一律向下、2 一律向上、3 单手（点哪边都是下一页）。 */
    static int animDirIndex(String mode) {
        if ("5".equals(mode)) return 1;
        if ("4".equals(mode)) return 2;
        if ("7".equals(mode)) return 3;   // #716：以前显示成“跟随点击”，碰一下就把单手改掉了
        return 0;
    }

    /** 方向档位 → KFB_ANIM_MODE（1 跟随点击/手势、5 向下、4 向上）。 */
    static String animDirMode(int index) {
        if (index == 1) return "5";
        if (index == 2) return "4";
        if (index == 3) return "7";
        return "1";
    }

    /** 方向档位 → KFB_ANIM_DIR（0 下、1 上、2 左/默认）。 */
    static String animDirVal(int index) {
        if (index == 1) return "0";
        if (index == 2) return "1";
        return "2";
    }
}
