// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.ScrollView;

/**
 * E-ink friendly scrolling: a swipe turns one page when the finger lifts (no
 * following the finger, no fling, no animation), so the panel redraws once.
 * The up/down buttons do the same.
 */
class PageScrollView extends ScrollView {
    private final int slop;
    private float downX, downY;
    private boolean dragging;

    PageScrollView(Context c) {
        super(c);
        slop = Math.max(12, ViewConfiguration.get(c).getScaledTouchSlop());
        setVerticalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setSmoothScrollingEnabled(false);
    }

    private boolean canPageScroll() {
        if (getChildCount() <= 0) return false;
        int realH = Math.max(0, getChildAt(0).getHeight() - tailPad);
        return realH > getHeight();
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            downX = e.getX();
            downY = e.getY();
            dragging = false;
            return false;
        case MotionEvent.ACTION_MOVE: {
            if (!canPageScroll()) return false;
            float dx = Math.abs(e.getX() - downX);
            float dy = Math.abs(e.getY() - downY);
            if (dy > slop && dy > dx) {
                dragging = true;
                return true;
            }
            return false;
        }
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL:
            dragging = false;
            return false;
        }
        return false;
    }

    private Runnable onPage;
    /** 翻了一页以后调用（更新页码之类）。 */
    void setOnPage(Runnable r) { onPage = r; }
    /** 用按钮翻页以后调用：和划动翻页一样通知（页码立刻跟上，不等下一次排版）。 */
    void firePage() { if (onPage != null) onPage.run(); }

    /**
     * 手指划动时内容不跟着动（墨水屏上跟手滚动 = 一路连着刷）：抬手时按划的方向整页翻一次，只换一次画面。
     */
    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            downY = e.getY();
            dragging = false;
            return true;
        case MotionEvent.ACTION_MOVE:
            if (Math.abs(e.getY() - downY) > slop) dragging = true;
            return true;
        case MotionEvent.ACTION_UP:
            if (dragging && page(e.getY() < downY ? 1 : -1) && onPage != null) onPage.run();
            dragging = false;
            return true;
        case MotionEvent.ACTION_CANCEL:
            dragging = false;
            return true;
        }
        return true;
    }

    @Override public void fling(int velocityY) { /* no inertia */ }

    /** 从第一页开始按 page() 的规则一页页往下算，得到每一页的顶边（页数、当前页都按它算，和真翻页一致）。 */
    /**
     * 页码条每次排版完都要问页数和当前页（各算一遍 stops，每次把整棵内容树走一遍）；窗口里随便哪里排一次版，所有翻页页面的监听都会被叫到。
     * 内容没有重新排版过（onLayout 没来过、垫的空白也没变）时，用上次算好的。
     */
    private int layoutGen, stopsGen = -1, stopsPad, stopsH;
    private java.util.List<Integer> stopsCache;
    /** 画在内容上面的一个标记（内容坐标；设置搜索跳过来时框住那一行）。null = 去掉。 */
    private android.graphics.drawable.Drawable mark;
    private Runnable markShown;
    void setMark(android.graphics.drawable.Drawable d) { setMark(d, null); }
    /** shown：这个标记第一次真正画出来以后调一次（“显示 3 秒”从这时起算，不从设上去的时候算）。 */
    void setMark(android.graphics.drawable.Drawable d, Runnable shown) { mark = d; markShown = d == null ? null : shown; invalidate(); }
    android.graphics.drawable.Drawable mark() { return mark; }
    @Override public void draw(android.graphics.Canvas c) {
        super.draw(c);
        if (mark != null) {
            mark.draw(c);
            if (markShown != null) { Runnable r = markShown; markShown = null; post(r); }
        }
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        inLayout = true;
        try { super.onLayout(changed, l, t, r, b); } finally { inLayout = false; }
        layoutGen++;
        try { layoutPage(); } finally { pageCheck(); }
    }

    /**
     * 排版收尾后页码变了（当前页 / 总页数）就再通知一次页码标签。经典设置页的页码是在列表排版时刷新的，那时这里还没把滚动位置
     * 恢复好：“电源与休眠”第 2 页打开开机直启再关掉，内容还在第 2 页，页码却写“1 / 2”，翻一次页才改回来（2.0.196 走查）。
     * 放到下一拍再通知：标签改字会要求重新排版，不能在排版当中做。
     */
    private int lastPageKey = -1;
    private void pageCheck() {
        if (onPage == null) return;
        int key = currentPage() * 1000 + pages();
        if (key == lastPageKey) return;
        boolean first = lastPageKey < 0;
        lastPageKey = key;
        if (!first) post(new Runnable() { @Override public void run() { firePage(); } });
    }

    private void layoutPage() {
        // 内容变了（设置页“应用预编译”那一行状态字变长 / 变短）时 ScrollView 自己会挪滚动位置（夹到新的底边、或者让刚点过的按钮
        // 离开上边的渐隐区），翻好的页就错开半行，页顶露出上一条的下半截（测试机 VeraHome 88：点“立即优化”以后）。翻页翻到哪就停在哪。
        if (getChildCount() > 0) {
            android.view.View ch = getChildAt(0);
            int h = getHeight();
            int realH = Math.max(0, ch.getHeight() - tailPad);
            int realMax = Math.max(0, realH - h);
            if (realMax == 0) {
                if (tailPad > 0) {
                    ch.setPadding(ch.getPaddingLeft(), ch.getPaddingTop(), ch.getPaddingRight(), Math.max(0, ch.getPaddingBottom() - tailPad));
                    tailPad = 0;
                }
                pageY = 0;
                if (getScrollY() != 0) super.scrollTo(0, 0);
                return;
            }
            // 内容高度变了（“我的”页上面的任务卡片消失、设置页某一行出现 / 消失）：上面的内容挪了位置，原来停的地方多半已经不是
            // 页顶——往下翻和往回翻从此对不上，两页会重复同一行、点按也会点到别的行（12-23 KV 模拟器：第 3 页往下翻从“桌面与外观”
            // 开始，往回翻从“网络与连接”开始）。挪到离原位置最近的页顶上。
            // 要在下面“夹到能滚到的范围”之前做：内容变短时（“电源与休眠”第 2 页关掉开机直启，少了一行）原位置已经超出范围，
            // 先夹再对齐就只剩第 1 页可选，整页跳回第 1 页（12-23 晚上机）。最后一页的页顶够不着时把底下垫的空白补足。
            if (realH != lastRealH) {
                boolean first = lastRealH < 0;
                lastRealH = realH;
                if (!first && pageY > 0) {
                    int best = -1;
                    for (int st : stops0()) if (best < 0 || Math.abs(st - pageY) < Math.abs(best - pageY)) best = st;
                    if (best >= 0) {
                        if (Math.abs(best - pageY) > 2) pageY = best;
                        int need = pageY - realMax - tailPad;
                        if (need > 0) {
                            ch.setPadding(ch.getPaddingLeft(), ch.getPaddingTop(), ch.getPaddingRight(), ch.getPaddingBottom() + need);
                            tailPad += need;
                            post(new Runnable() { @Override public void run() { requestLayout(); } });
                        }
                    }
                }
            }
            if (pageY >= realH) {
                if (tailPad > 0) {
                    ch.setPadding(ch.getPaddingLeft(), ch.getPaddingTop(), ch.getPaddingRight(), Math.max(0, ch.getPaddingBottom() - tailPad));
                    tailPad = 0;
                }
                pageY = realMax;
            } else if (tailPad > 0) {
                int needPad = Math.max(0, pageY - realMax);
                if (tailPad > needPad) {
                    int drop = tailPad - needPad;
                    ch.setPadding(ch.getPaddingLeft(), ch.getPaddingTop(), ch.getPaddingRight(), Math.max(0, ch.getPaddingBottom() - drop));
                    tailPad = needPad;
                }
            }
            int max = Math.max(0, realMax + tailPad);
            if (pageY > max) pageY = max;
            if (pageY >= 0 && getScrollY() != pageY) {
                int y = Math.min(pageY, max);
                if (y != getScrollY()) super.scrollTo(0, y);
            }
        }
    }

    /** 页面上的控件拿到焦点 / 要求显示某块区域时不自动滚：这里只按整页翻（自动滚会停在两页之间）。 */
    @Override protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect rect) { return 0; }

    /** 最后一次翻页（或回到顶）停的位置；排版以后照样停在这里。 */
    private int pageY = 0;
    private int lastRealH = -1;   // 上次排版时内容的高度（不算垫的空白）；变了才重新对齐页顶
    private boolean inLayout;   // ScrollView 排版时自己调的 scrollTo（夹底边、滚到焦点）不算翻页

    private java.util.List<Integer> stops() {
        if (stopsCache != null && stopsGen == layoutGen && stopsPad == tailPad && stopsH == getHeight()) return stopsCache;
        java.util.List<Integer> out = stops0();
        stopsCache = out; stopsGen = layoutGen; stopsPad = tailPad; stopsH = getHeight();
        return out;
    }

    private java.util.List<Integer> stops0() {
        return stopsOf(leaves(), getChildCount() > 0 ? getChildAt(0).getHeight() - tailPad : 0, getHeight());
    }

    /** 各页的顶边：items = 条目，content = 内容总高（不算垫的空白），h = 一屏的高度。纯计算（tests/page-tail-test.sh 直接跑它）。 */
    static java.util.List<Integer> stopsOf(java.util.List<int[]> items, int content, int h) {
        java.util.List<Integer> out = new java.util.ArrayList<Integer>();
        out.add(0);
        if (h <= 0) return out;
        int end = lastBottom(items, content), y = 0;
        for (int guard = 0; guard < 200 && y + h < end; guard++) {
            int target = y + (h - h / 10);
            int nt = nextTop(items, y, h);
            if (nt > y) target = nt;
            if (target <= y) break;
            y = target;
            out.add(y);
        }
        return out;
    }

    /**
     * 最后一个条目的底边。页数按它算，不按内容总高：最后一条下面只剩留白和分组收尾的细线，超出屏底几个像素时不为它们多出一页
     * （日文“系统”设置第 3 页刚好多几个像素，“下一页”翻出几乎空白的第 4 页，2.0.206 走查）。没有条目时照旧用内容总高。
     */
    private static int lastBottom(java.util.List<int[]> items, int content) {
        int b = 0;
        for (int[] it : items) if (it[1] - it[0] > THIN && it[1] > b) b = it[1];
        return b > 0 ? Math.min(b, content) : content;
    }

    /**
     * 页数和当前页：两种风格都按 stops()（和真翻页一样的规则）算。经典风格以前用“内容高 / 屏高”估页数，内容高里还算上了
     * 最后一页垫的空白：在最后一页再点 ▼ 还能往下翻出空白页，页数也跟着涨（用户视频：设置“显示与刷新”2 / 4 之后一直是白页）。
     */
    int pages() { return stops().size(); }

    /** 第 i 页（从 0 数）的顶边，内容坐标；没有这一页返回 -1。面板用它算第一页底下空着多少（#569）。 */
    int pageTop(int i) {
        java.util.List<Integer> st = stops();
        return i >= 0 && i < st.size() ? st.get(i) : -1;
    }

    /** 内容（不算垫的空白）在多给 extra 像素高度时能不能一屏放下：翻页条占着的那截高度算回来再看（#262）。 */
    boolean fitsWith(int extra) {
        if (getChildCount() == 0 || getHeight() <= 0) return true;
        return getChildAt(0).getHeight() - tailPad <= getHeight() + extra;
    }

    /** 直接到第 n1 页（从 1 数）：一页一页按真翻页的规则走过去，停的位置和手动翻到那里一样。 */
    boolean goPage(int n1) {
        int start = currentPage();
        if (n1 == start) return false;
        for (int guard = 0; guard < 200 && currentPage() < n1; guard++) if (!page(1)) break;
        for (int guard = 0; guard < 200 && currentPage() > n1; guard++) if (!page(-1)) break;
        return currentPage() != start;
    }

    /** 内容坐标 y 落在第几页（从 1 数）。 */
    int pageOfY(int y) {
        java.util.List<Integer> st = stops();
        int n = 1;
        for (int i = 0; i < st.size(); i++) if (st.get(i) <= y) n = i + 1;
        return n;
    }

    /**
     * 翻到内容坐标 y 所在的那一页，并通知页码（设置搜索点结果以后定位到那一行用）。以前调用方直接 scrollTo 到那一行：
     * 停在两页中间，页码还是“1 / 2”，“下一页”没反应、也没有“上一页”，要用手滑一下才恢复（2.0.202–203 走查）。
     */
    void showY(int y) {
        goPage(pageOfY(Math.max(0, y)));
        firePage();
    }

    int currentPage() {
        java.util.List<Integer> st = stops();
        int y = getScrollY(), n = 1;
        for (int i = 0; i < st.size(); i++) if (st.get(i) <= y + 2) n = i + 1;
        return n;
    }

    /**
     * 翻一页。尽量停在一行的边上：往下翻时，这一页最下面那个没显示全的条目成为下一页的第一条；
     * 往上翻时反过来。这样不会有条目被切成两半、上一页看半行下一页看半行。
     */
    /** 不垫空白：最后一页底部对齐（阅读器的设置单：#301 翻到底下半截一片空白） */
    boolean noTailPad;

    boolean page(int dir) {
        int content = getChildCount() > 0 ? getChildAt(0).getHeight() : 0;
        int h = getHeight();
        int max = Math.max(0, content - h);
        int y = getScrollY();
        if (dir > 0 && y + h >= lastBottom(leaves(), content - tailPad)) return false;   // 已经是最后一页（下面只剩留白、收尾的线和垫的空白）：两种风格都停住，不再翻出空白页
        int target = y + dir * (h - h / 10);
        if (getChildCount() > 0) {
            // 分组框里的每一行也算一个条目（设置页一个分组常常比一屏还高），翻页停在行的边上（经典风格的列表也一样）
            java.util.List<int[]> items = leaves();
            if (dir > 0) {
                int nt = nextTop(items, y, h);
                if (nt > y) target = nt;
            } else {
                // 往回翻：回到上一个真正的页顶（和往下翻停过的位置一样；第一页是 0，不是第一个条目的顶边）
                target = 0;
                for (int st : stops()) if (st < y - 2) target = st;
            }
        }
        // 最后一页：内容不够一整屏时，原来会被夹到“底部对齐”，于是最后一页顶上露出上一页条目的下半截。
        // 改成在内容底下垫空白，让最后一页也从一个条目的顶边开始。
        if (dir > 0 && target > max && target > y && getChildCount() > 0 && !noTailPad) {
            final android.view.View ch = getChildAt(0);
            final int pad = tailPad + (target - max);
            final int to = target;
            ch.setPadding(ch.getPaddingLeft(), ch.getPaddingTop(), ch.getPaddingRight(), ch.getPaddingBottom() - tailPad + pad);
            tailPad = pad;
            ch.measure(MeasureSpec.makeMeasureSpec(ch.getWidth(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            ch.layout(ch.getLeft(), ch.getTop(), ch.getLeft() + ch.getMeasuredWidth(), ch.getTop() + ch.getMeasuredHeight());
            scrollTo(0, to);
            return true;
        }
        target = Math.max(0, Math.min(max, target));
        if (target == y) return false;
        scrollTo(0, target);
        return true;
    }

    /**
     * 条目（内容坐标的 [上, 下]），按从上到下：内容的每个子控件；比七成屏幕还高的竖排分组（LinearLayout，设置页的长分组）
     * 再拆成它里面的每一行。矮一些的卡片（首页的天气、日历）整张算一条，不会被拆开、丢了框的下边。
     */
    private java.util.List<int[]> leaves() {
        java.util.List<int[]> out = new java.util.ArrayList<int[]>();
        if (getChildCount() == 0 || !(getChildAt(0) instanceof android.view.ViewGroup)) return out;
        android.view.ViewGroup g = (android.view.ViewGroup) getChildAt(0);
        for (int i = 0; i < g.getChildCount(); i++) {
            android.view.View c = g.getChildAt(i);
            if (c.getVisibility() == GONE) continue;
            if (c instanceof android.widget.LinearLayout && ((android.widget.LinearLayout) c).getOrientation() == android.widget.LinearLayout.VERTICAL
                && ((android.view.ViewGroup) c).getChildCount() > 2 && ("split".equals(c.getTag()) || c.getHeight() > getHeight() / 5)) {
                android.view.ViewGroup cg = (android.view.ViewGroup) c;
                // 分组的顶边；紧挨在它上面、标了 grouphead 的组名行（设置首页“常用设置（小白）”）算进来，跟着分组一起走
                int gTop = c.getTop();
                if (i > 0) {
                    android.view.View pv = g.getChildAt(i - 1);
                    if (pv.getVisibility() != GONE && "grouphead".equals(pv.getTag())) gTop = pv.getTop();
                }
                for (int k = 0; k < cg.getChildCount(); k++) {
                    android.view.View r = cg.getChildAt(k);
                    if (r.getVisibility() == GONE || r.getHeight() <= 4) continue;   // 细线不算条目
                    // 分组的第一行是分组标题（黑底白字的 TextView）：标记出来，翻页时不让它一个人留在页底
                    out.add(new int[] { c.getTop() + r.getTop(), c.getTop() + r.getBottom(), k == 0 && (r instanceof android.widget.TextView || r.getBackground() instanceof Blocks.BottomRule) ? 1 : 0, gTop, c.getBottom() });
                }
            } else out.add(new int[] { c.getTop(), c.getBottom(), "grouphead".equals(c.getTag()) ? 1 : 0, -1, -1 });   // 卡片外的分组标题也不留在页底
        }
        return out;
    }

    /**
     * 从 y 开始的这一屏，下一页从哪里开始：这一屏最下面那个没显示全的条目的顶边（-1 = 没有）。它前面紧挨着的要是分组标题，
     * 标题跟着它一起去下一页（用户 2026-12-08：页底只剩一条黑底的“刷新”“画面”标题，下面的设置全在下一页）。
     */
    /** 不高过这么多像素的条目当细线 */
    private static final int THIN = 4;
    private static int nextTop(java.util.List<int[]> items, int y, int h) {
        for (int k = 0; k < items.size(); k++) {
            int[] it = items.get(k);
            if (it[1] <= y + h) continue;
            if (it[0] <= y) return -1;
            // 一屏装得下的分组不从中间切开：整组（连同上面的组名行）去下一页。以前切开以后，下一页那几行没有组名，
            // 本页只剩组名和一两行（2026-12-08 模拟器：设置首页“常用设置（小白）”只剩 1 行，“输入法与系统更新”只剩 1 行）。
            // 比七成屏还高的分组照旧按行切（整组挪也放不进一页）。
            if (it.length > 4 && it[3] >= 0 && it[3] > y && it[3] < it[0] && it[4] - it[3] <= h * 7 / 10) return it[3];
            // 标题和它下面第一行之间可能隔着一条细线（经典设置的栏目标题下面有一条线）：跳过细线往上找标题。
            // 以前只看紧挨着的那一条，经典“电源与休眠”第 1 页底只剩“回到 Kindle 与电源”几个字和一条线（2.0.204 走查）。
            int j = k - 1;
            while (j > 0 && items.get(j)[2] != 1 && items.get(j)[1] - items.get(j)[0] <= THIN) j--;
            if (j >= 0) { int[] hd = items.get(j); if (hd.length > 2 && hd[2] == 1 && hd[0] > y) return hd[0]; }
            return it[0];
        }
        return -1;
    }

    /**
     * 这一屏最下面没显示全的那一条不画（它会是下一页的第一条），屏幕上不出现半行。以前只有方块风格这样，经典风格的设置页
     * 底下会露出半条：标题在、说明被切掉，要翻到下一屏才看得全（用户反馈：“自动优化新装的应用”）。
     */
    @Override protected void dispatchDraw(android.graphics.Canvas c) {
        int cut = -1;
        if (getChildCount() > 0) {
            int y = getScrollY(), h = getHeight();
            if (getChildAt(0).getHeight() > h) {
                int nt = nextTop(leaves(), y, h);
                if (nt > y && nt < y + h) cut = nt;
            }
        }
        if (cut >= 0) cut = liftCut(cut);
        if (cut < 0) { super.dispatchDraw(c); drawCutEdges(c, -1); return; }
        // 不画那一条（以前是盖一块白色）：底下是什么就露出什么——方块首页有壁纸时盖白会在壁纸上留一块白条
        c.save();
        c.clipRect(0, getScrollY(), getWidth(), cut);
        super.dispatchDraw(c);
        c.restore();
        drawCutEdges(c, cut);
    }

    /**
     * 一个带框的分组（Blocks.Frame）跨页时，框的上边只在第一页、下边只在最后一页：中间的页顶上 / 底下是开口的
     * （用户 2026-12-08：“这里上面怎么是没有横线”）。在切口补上那条边。cut = 这一页内容实际画到哪（-1 = 屏幕底）。
     */
    private void drawCutEdges(android.graphics.Canvas c, int cut) {
        if (getChildCount() == 0 || !(getChildAt(0) instanceof android.view.ViewGroup)) return;
        android.view.ViewGroup g = (android.view.ViewGroup) getChildAt(0);
        int y = getScrollY(), bottom = cut >= 0 ? cut : y + getHeight();
        cutEdges(c, g, g.getLeft(), g.getTop(), y, bottom, 2);
    }

    /** 切口刚好落在一个框的上边下面（这一页只剩框顶、一行内容都没有）：切口提到框顶上，框顶跟着框去下一页。 */
    private int liftCut(int cut) {
        if (getChildCount() == 0 || !(getChildAt(0) instanceof android.view.ViewGroup)) return cut;
        android.view.ViewGroup g = (android.view.ViewGroup) getChildAt(0);
        for (int i = 0; i < g.getChildCount(); i++) {
            android.view.View v = g.getChildAt(i);
            if (v.getVisibility() != VISIBLE || !(v.getBackground() instanceof Blocks.Frame)) continue;
            int t = g.getTop() + v.getTop();
            if (t < cut && cut - t <= 2 * ((Blocks.Frame) v.getBackground()).edge() && t > getScrollY()) return t;
        }
        return cut;
    }

    private static void cutEdges(android.graphics.Canvas c, android.view.ViewGroup g, int ox, int oy, int y, int bottom, int depth) {
        for (int i = 0; i < g.getChildCount(); i++) {
            android.view.View v = g.getChildAt(i);
            if (v.getVisibility() != VISIBLE) continue;
            int t = oy + v.getTop(), b = oy + v.getBottom(), l = ox + v.getLeft(), r = ox + v.getRight();
            if (b <= y || t >= bottom) continue;
            android.graphics.drawable.Drawable bg = v.getBackground();
            if (bg instanceof Blocks.Frame) {
                Blocks.Frame f = (Blocks.Frame) bg;
                int e = f.edge();
                if (t < y && b > y + e) f.drawCut(c, l, r, y, true);
                // 框的底边（不算投影）在切口下面就补一条；只差几个像素的也补，否则最后一页的框没有底边（页数不再为这几个像素多出一页）
                if (t < bottom - e && b - f.shadePx() > bottom) f.drawCut(c, l, r, bottom, false);
            } else if (depth > 0 && v instanceof android.view.ViewGroup) {
                cutEdges(c, (android.view.ViewGroup) v, l, t, y, bottom, depth - 1);
            }
        }
    }

    /** page() 为了让最后一页从条目顶边开始而在内容底下垫的空白；回到第一页时去掉。 */
    private int tailPad;

    @Override public void scrollTo(int x, int y) {
        super.scrollTo(x, y);
        if (!inLayout) pageY = getScrollY();
        if (y == 0 && tailPad > 0 && getChildCount() > 0) {
            android.view.View ch = getChildAt(0);
            ch.setPadding(ch.getPaddingLeft(), ch.getPaddingTop(), ch.getPaddingRight(), Math.max(0, ch.getPaddingBottom() - tailPad));
            tailPad = 0;
        }
    }
}
