package com.veradroid.home;

import java.util.ArrayList;
import java.util.List;

/**
 * 阅读器底部进度拖动预览与「返回跳前页」跳转历史（纯 Java，tests-jvm/ReaderJumpTest 直接测）。
 * 对标 KOReader / Kindle 原生 Skim 预览与返回上一阅读位置：
 * <ul>
 * <li>{@link #preview}：根据拖动比例 frac 计算目标章节索引、精确页码与百分比（松手前不触发正文重排）。</li>
 * <li>{@link History}：记住目录跳转 / 拖动进度条前的页码栈（连续 5 秒内链式跳转只记最早一页；
 *     翻满 5 页后收起正文悬浮返回条，但底部主菜单里的「返回跳前页」仍保留最近一次跳前位置，直到手动返回或再次跳转）。</li>
 * </ul>
 */
final class ReaderJump {
    private ReaderJump() { }

    static final int MAX_STACK = 10;
    static final long CHAIN_MS = 5000L;
    static final int BACK_KEEP_TURNS = 5;

    static final class Preview {
        final int tocIndex;    // 目标目录项下标，无目录时 -1
        final int page;        // 目标页码（0-based），未分页完成时 -1
        final int totalPages;  // 总页数，未分页完成时 0
        final int percent;     // 0..100

        Preview(int tocIndex, int page, int totalPages, int percent) {
            this.tocIndex = tocIndex;
            this.page = page;
            this.totalPages = totalPages;
            this.percent = percent;
        }
    }

    static float clamp01(float f) {
        if (!(f > 0f)) return 0f;
        return f >= 1f ? 1f : f;
    }

    /**
     * 计算进度条拖到 frac (0..1) 时的目标预览信息。
     * @param frac 拖动比例
     * @param chapterMode 是否按目录分格（!isPdf && tocCount > 1）
     * @param tocCount 目录条数
     * @param tocAt 各目录项对应的起始页码（可为 null 或尚未映射完成）
     * @param totalPages 全书总页数（分页中为 0）
     */
    static Preview preview(float frac, boolean chapterMode, int tocCount, int[] tocAt, int totalPages) {
        float f = clamp01(frac);
        int total = Math.max(0, totalPages);
        int tocIdx = -1;
        int pg = -1;
        if (chapterMode && tocCount > 0) {
            tocIdx = ReaderChapters.indexForFraction(tocCount, f);
            if (tocIdx >= 0 && tocAt != null && tocIdx < tocAt.length && total > 0) {
                pg = Math.max(0, Math.min(total - 1, tocAt[tocIdx]));
            }
        } else {
            if (total > 0) {
                pg = Math.max(0, Math.min(total - 1, Math.round(f * (total - 1))));
                if (tocCount > 0 && tocAt != null && tocAt.length > 0) {
                    int idx = ReaderChapters.indexAt(tocAt, pg);
                    if (idx >= 0 && idx < tocCount) tocIdx = idx;
                }
            } else if (tocCount > 0) {
                tocIdx = ReaderChapters.indexForFraction(tocCount, f);
            }
        }
        int pct;
        if (total > 0 && pg >= 0) {
            pct = Math.min(100, Math.max(0, (pg + 1) * 100 / total));
        } else if (chapterMode && tocCount > 0 && tocIdx >= 0) {
            pct = Math.min(100, Math.max(0, (tocIdx + 1) * 100 / tocCount));
        } else {
            pct = Math.round(f * 100f);
        }
        return new Preview(tocIdx, pg, total, pct);
    }

    /**
     * 跳转历史：区分「正文悬浮返回条 / 返回键」（翻满 5 页后自动收起）与「底部主菜单返回跳前页」（持续保留最近一次跳前页）。
     */
    static final class History {
        private final List<Integer> stack = new ArrayList<Integer>();
        private int lastJumpFrom = -1;
        private long lastJumpAt;
        private int lastJumpTo = -1;
        private int turnsSinceJump;
        /**
         * 和 stack 一一对应：这一条认不认返回键。同步“跳过去”那一条不认——这时按返回是想退出这本书，不是退回跳之前的位置。
         * 记在每一条上，不用一个总开关（走查 12-27 第七轮：同步跳转后 5 页内又手动跳了一次，第二次按返回退回了同步之前那一页，
         * 因为弹栈 / 压栈都把总开关设回了“认”）。
         */
        private final List<Boolean> keys = new ArrayList<Boolean>();

        /** 记录一次带链式去重的跳转（目录、进度条拖动松手、页码跳转等）。 */
        void recordJump(int from, int to, long nowMs) {
            if (from < 0 || to < 0 || to == from) return;
            boolean chain = lastJumpTo >= 0 && nowMs - lastJumpAt < CHAIN_MS && from == lastJumpTo;
            if (!chain) push(from);
            lastJumpAt = nowMs;
            lastJumpTo = to;
        }

        /**
         * 进度同步的“跳过去”：照样记下原来那一页（悬浮的“‹ 返回第 N 页”和菜单里的“返回跳前页”都还能用），但返回键不认它。
         * 走查 12-27：跳到 61% 以后想按返回退出，结果退回了第 4 页；下次再打开停在第 4 页，随后把 2.67% 传了上去（#677）。
         */
        void recordSyncJump(int from, int to, long nowMs) {
            int before = stack.size();
            recordJump(from, to, nowMs);
            if (stack.size() > before) keys.set(keys.size() - 1, Boolean.FALSE);   // 真的记下了一条才算（跳到原地、紧接着上一跳的不压栈）
        }

        /** 返回键该不该退回上一处：有悬浮条、并且栈顶不是同步跳转留下的。 */
        boolean backKey() { return !stack.isEmpty() && keys.get(keys.size() - 1); }

        /** 直接压栈（书内链接、搜索结果、书签、笔记跳转）。 */
        void push(int from) {
            if (from < 0) return;
            stack.add(from);
            keys.add(Boolean.TRUE);
            while (stack.size() > MAX_STACK) { stack.remove(0); keys.remove(0); }
            lastJumpFrom = from;
            turnsSinceJump = 0;
        }

        /** 翻了一页：翻满 BACK_KEEP_TURNS 页后收起悬浮返回条（清空 stack），但保留 lastJumpFrom 供底部主菜单「返回跳前页」使用。 */
        boolean onPageTurn() {
            if (stack.isEmpty()) return false;
            if (++turnsSinceJump >= BACK_KEEP_TURNS) {
                stack.clear();
                keys.clear();
                return true;
            }
            return false;
        }

        boolean hasChip() { return !stack.isEmpty(); }

        int peekChip() { return stack.isEmpty() ? -1 : stack.get(stack.size() - 1); }

        boolean hasMenuTarget() { return !stack.isEmpty() || lastJumpFrom >= 0; }

        int peekMenuTarget() { return !stack.isEmpty() ? stack.get(stack.size() - 1) : lastJumpFrom; }

        /** 从悬浮条 / 返回键返回（只在 stack 非空时生效）。 */
        int popChip(int totalPages) {
            if (stack.isEmpty()) return -1;
            int target = stack.remove(stack.size() - 1);
            keys.remove(keys.size() - 1);
            lastJumpFrom = stack.isEmpty() ? -1 : stack.get(stack.size() - 1);
            turnsSinceJump = 0;
            lastJumpTo = -1;
            return clampPage(target, totalPages);
        }

        /** 从底部主菜单「返回跳前页」返回（stack 非空则弹栈，否则使用保留的 lastJumpFrom）。 */
        int popMenu(int totalPages) {
            if (!stack.isEmpty()) return popChip(totalPages);
            if (lastJumpFrom < 0) return -1;
            int target = lastJumpFrom;
            lastJumpFrom = -1;
            turnsSinceJump = 0;
            lastJumpTo = -1;
            return clampPage(target, totalPages);
        }

        private static int clampPage(int p, int totalPages) {
            return Math.max(0, Math.min(Math.max(0, totalPages - 1), p));
        }
    }
}
