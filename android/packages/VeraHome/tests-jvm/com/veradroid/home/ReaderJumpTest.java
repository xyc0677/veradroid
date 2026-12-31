package com.veradroid.home;

/**
 * Day 18B：阅读器底部进度拖动预览与「返回跳前页」跳转历史纯 Java 单元测试（tests/day18-reader-jump-test.sh）。
 */
public class ReaderJumpTest {
    static int fail;

    static void eq(String what, Object want, Object got) {
        if (want == null ? got != null : !want.equals(got)) {
            System.out.println("FAIL " + what + ": want " + want + ", got " + got);
            fail++;
        }
    }

    static void ok(String what, boolean v) {
        if (!v) {
            System.out.println("FAIL " + what);
            fail++;
        }
    }

    public static void main(String[] args) {
        // ---- 1. 进度拖动预览（有目录按章 + 精确页码/百分比）
        int[] tocAt = { 0, 10, 25, 60, 99 };
        ReaderJump.Preview p0 = ReaderJump.preview(0f, true, 5, tocAt, 100);
        eq("ch start tocIdx", 0, p0.tocIndex);
        eq("ch start page", 0, p0.page);
        eq("ch start pct", 1, p0.percent);

        ReaderJump.Preview pMid = ReaderJump.preview(0.5f, true, 5, tocAt, 100);
        eq("ch mid tocIdx", 2, pMid.tocIndex);
        eq("ch mid page", 25, pMid.page);
        eq("ch mid pct", 26, pMid.percent);

        ReaderJump.Preview pEnd = ReaderJump.preview(1f, true, 5, tocAt, 100);
        eq("ch end tocIdx", 4, pEnd.tocIndex);
        eq("ch end page", 99, pEnd.page);
        eq("ch end pct", 100, pEnd.percent);

        // 越界与 NaN 比例兜底
        ReaderJump.Preview pNan = ReaderJump.preview(Float.NaN, true, 5, tocAt, 100);
        eq("NaN clamps to 0", 0, pNan.tocIndex);
        eq("NaN page", 0, pNan.page);
        ReaderJump.Preview pOver = ReaderJump.preview(1.8f, true, 5, tocAt, 100);
        eq("over 1 clamps to last", 4, pOver.tocIndex);
        eq("over 1 page", 99, pOver.page);

        // 尚未分页完成（totalPages=0, tocAt=null）：仍按目录数预览章节与百分比
        ReaderJump.Preview pPaginating = ReaderJump.preview(0.5f, true, 5, null, 0);
        eq("paginating tocIdx", 2, pPaginating.tocIndex);
        eq("paginating page unknown", -1, pPaginating.page);
        eq("paginating pct", 60, pPaginating.percent);

        // ---- 2. 无目录 / 按页拖动预览（精确页码 + 百分比，若有 tocAt 也能反查所属章节）
        ReaderJump.Preview pPage = ReaderJump.preview(0.5f, false, 0, null, 201);
        eq("page mode tocIdx", -1, pPage.tocIndex);
        eq("page mode page", 100, pPage.page);
        eq("page mode pct", 50, pPage.percent);

        ReaderJump.Preview pPageWithToc = ReaderJump.preview(0.30f, false, 5, tocAt, 100);
        eq("page mode with tocAt resolves chapter", 2, pPageWithToc.tocIndex);
        eq("page mode with tocAt page", 30, pPageWithToc.page);
        eq("page mode with tocAt pct", 31, pPageWithToc.percent);

        ReaderJump.Preview pEmpty = ReaderJump.preview(0.4f, false, 0, null, 0);
        eq("empty book page", -1, pEmpty.page);
        eq("empty book pct", 40, pEmpty.percent);

        // ---- 2b. 进度同步的“跳过去”：悬浮条和菜单照样能回去，返回键不认（走查 12-27，#677）
        ReaderJump.History sh = new ReaderJump.History();
        sh.recordSyncJump(4, 150, 1000L);
        ok("sync jump: chip is there", sh.hasChip());
        eq("sync jump: chip target", 4, sh.peekChip());
        ok("sync jump: menu target is there", sh.hasMenuTarget());
        ok("sync jump: the back key does not go back", !sh.backKey());
        sh.onPageTurn(); sh.onPageTurn();
        ok("sync jump: still not after two page turns", !sh.backKey());
        eq("sync jump: the chip still returns to the old page", 4, sh.popChip(250));
        ok("sync jump: nothing left for the back key", !sh.backKey() && !sh.hasChip());
        sh.recordSyncJump(4, 150, 2000L);
        sh.recordJump(150, 200, 60000L);
        ok("a normal jump after the sync jump: back key works again", sh.backKey());
        eq("it goes back to where the normal jump started", 150, sh.popChip(250));
        ok("underneath is the sync entry again: the back key exits instead of going back before the sync jump", sh.hasChip() && !sh.backKey());
        eq("the chip can still take the reader back to the page before the sync jump", 4, sh.popChip(250));
        // 压满栈把最早的挤掉以后，两张表还是对齐的
        ReaderJump.History fh = new ReaderJump.History();
        fh.recordSyncJump(1, 500, 1000L);
        for (int i = 0; i < 40; i++) fh.push(600 + i);
        ok("after many pushes the top entry is a normal one", fh.backKey());
        int pops = 0; while (fh.hasChip()) { fh.popChip(1000); pops++; if (pops > 100) break; }
        ok("popping everything leaves nothing for the back key", !fh.backKey() && pops <= 40 + 1);
        ReaderJump.History nh = new ReaderJump.History();
        ok("empty history: back key exits", !nh.backKey());
        nh.recordJump(12, 45, 1000L);
        ok("normal jump: back key goes back", nh.backKey());
        nh.recordSyncJump(45, 45, 2000L);
        ok("sync jump to the same page records nothing and keeps the back key", nh.backKey());

        // ---- 3. 跳转历史与「返回跳前页」
        ReaderJump.History h = new ReaderJump.History();
        ok("initially no chip", !h.hasChip());
        ok("initially no menu target", !h.hasMenuTarget());
        eq("pop empty menu", -1, h.popMenu(100));

        // 跳到同一页不压栈
        h.recordJump(12, 12, 1000L);
        ok("same-page jump does not push", !h.hasMenuTarget());

        // 拖动进度条 / 目录跳转：记录跳前页 12
        h.recordJump(12, 45, 2000L);
        ok("has chip after jump", h.hasChip());
        eq("chip target", 12, h.peekChip());
        eq("menu target", 12, h.peekMenuTarget());

        // 5 秒内连续再跳（链式去重）：保留最早跳前页 12，不压入 45
        h.recordJump(45, 80, 4500L);
        eq("chain jump keeps original 12", 12, h.peekChip());
        eq("chain jump menu keeps 12", 12, h.peekMenuTarget());

        // 翻 4 页：悬浮条还在
        for (int i = 0; i < 4; i++) ok("turn " + (i + 1) + " keeps chip", !h.onPageTurn());
        ok("still has chip after 4 turns", h.hasChip());

        // 第 5 页：悬浮条收起（避免返回键劫持退出），但底部主菜单「返回跳前页」仍保留 12
        ok("5th turn clears chip", h.onPageTurn());
        ok("chip cleared after 5 turns", !h.hasChip());
        eq("popChip returns -1 after clear", -1, h.popChip(100));
        ok("menu target still kept after 5 turns", h.hasMenuTarget());
        eq("menu target is still 12", 12, h.peekMenuTarget());

        // 点击底部主菜单「返回跳前页」：回到第 12 页并清空
        eq("popMenu returns 12", 12, h.popMenu(100));
        ok("menu target cleared after return", !h.hasMenuTarget());

        // 多级跳转栈（超过 5 秒的两次独立跳转）
        h.recordJump(5, 30, 10000L);
        h.recordJump(30, 70, 20000L);
        eq("first pop returns 30", 30, h.popMenu(100));
        eq("second pop returns 5", 5, h.popMenu(100));
        ok("stack exhausted", !h.hasMenuTarget());

        // 栈上限 MAX_STACK=10 与页数缩小时越界钳制
        for (int i = 0; i < 15; i++) h.push(i * 10);
        eq("clamped to totalPages-1", 49, h.popMenu(50));

        if (fail > 0) {
            System.out.println(fail + " failed");
            System.exit(1);
        }
        System.out.println("ReaderJumpTest: ok");
    }
}
