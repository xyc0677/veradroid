package com.veradroid.home;

import android.content.Context;
import android.graphics.Canvas;
import android.text.Layout;
import android.text.TextPaint;
import android.widget.TextView;

/**
 * 阅读器正文：两端对齐（API 25 的 StaticLayout 还没有 JUSTIFICATION_MODE，那是 API 26 才有的）。
 *
 * 断行完全交给 TextView 自己的 StaticLayout（左对齐，和分页用的是同一套参数），这里只改“画”：
 * 每一行算出离右边距还差多少，平均分到这一行里能拉开的地方——
 * 中日韩文字（含全角标点；—— …… 和弯引号不算，它们只在挨着汉字的一边拉开）两两之间、中日韩文字和西文之间，西文只在空格处（单词里面不拆开）。
 * 段落最后一行（行尾是换行）、整页最后一行而这一段到这里就结束了，都照常左对齐。
 * 行尾的空格不算宽度（不拉开，右边贴齐的是最后一个可见字符，句号逗号就在行尾贴着右边距）；
 * 一行里没地方拉开（一个很长的单词 / 网址）或每处要拉开得太多（超过两个字宽），也照常左对齐，免得字被拉得七零八落。
 * 所以分页、续读位置、书签都不受影响：每页放哪些字和左对齐时一模一样。
 */
final class JustifiedText extends TextView {
    private boolean justify;
    /** 这一页最后一行之后这一段还没完（翻到下一页接着）：最后一行也要两端对齐。 */
    private boolean continues;

    JustifiedText(Context c) { super(c); }

    void setJustify(boolean on) { if (on != justify) { justify = on; invalidate(); } }
    void setContinues(boolean on) { if (on != continues) { continues = on; invalidate(); } }
    boolean justify() { return justify; }

    /** 这一页上能点的链接（EPUB 的注释号、目录链接）：[起, 止) 两两一组，按这一页文字里的位置。画成虚下划线。 */
    private int[] links = new int[0];
    void setLinks(int[] l) { links = l == null ? new int[0] : l; invalidate(); }

    /** 这一页上的高亮与选中：[起, 止, flags] 三元组；flags: 1=高亮 2=含笔记 4=当前选中。 */
    static final int HL_SAVED = 1, HL_NOTE = 2, HL_SEL = 4;
    /** #330：划线的样子。0 = 底色 + 下划线（原来的样子），1 = 只划下划线，2 = 只铺底色（高亮）。选中时一直铺底色。 */
    static volatile int hlStyle = 0;
    private int[] highlights = new int[0];
    void setHighlights(int[] h) { highlights = h == null ? new int[0] : h; invalidate(); }

    // 竖排（VText）：区域大小、行距、缩进和分页时用的一样，由阅读器每页设好
    private boolean vertical; private float vW, vH, vLs = 1.4f; private int vIndent; private boolean vPara;
    void setVertical(boolean on, float w, float h, float ls, int indent, boolean paraStart) {
        vertical = on; vW = w; vH = h; vLs = ls; vIndent = indent; vPara = paraStart; invalidate();
    }
    boolean isVertical() { return vertical; }

    @Override protected void onDraw(Canvas canvas) {
        boolean perf = !offscreen && ReaderPerf.active();
        long t0 = perf ? android.os.SystemClock.uptimeMillis() : 0;
        boolean usedPre = drawPre(canvas);
        if (!usedPre) drawPage(canvas);
        if (perf) ReaderPerf.part(usedPre ? "pre" : "text", android.os.SystemClock.uptimeMillis() - t0);
        Runnable r = afterDraw;
        if (r != null && !offscreen) { afterDraw = null; post(r); }
    }

    // ------------------------------------------------------------------ 下一页预渲染（perf/reader）

    /**
     * 阅读页在读者看这一页的时候，用一个不上屏的 JustifiedText（同样的字体、字号、行距、边距、对齐、颜色）在后台线程把下一页
     * 画进一张 ALPHA_8 位图（只有字的覆盖度，1272×1696 约 2 MB）。翻过去时这一页的状态签名（页 + 排版 + 控件的每一项设置 + 文字）
     * 和位图的一样，就直接按字的颜色把位图贴上去，不再一个字一个字地光栅化（模拟器上画一页字 250 ms 左右）。
     * 断行用的是同一个控件类、同样的参数，画出来的像素和直接画一样；签名有一点不同（改了字号、加了高亮、有链接 / 行内图的页
     * 根本不预渲染）就照常画。
     */
    private String pageKey = "";
    void setPageKey(String k) { pageKey = k == null ? "" : k; }
    private android.graphics.Bitmap pre;
    private String preSig;
    private final android.graphics.Paint prePaint = new android.graphics.Paint();
    void setPrerendered(android.graphics.Bitmap b, String sig) { pre = b; preSig = sig; }
    android.graphics.Bitmap prerendered() { return pre; }
    /** 不上屏、在后台线程画的那一个：不计时、不触发 afterDraw。 */
    boolean offscreen;
    /** 下一次画完以后在主线程跑一次（阅读页用它排下一页的预渲染：等这一页画完再做，不和这一页抢 CPU）。 */
    Runnable afterDraw;

    private boolean drawPre(Canvas c) {
        android.graphics.Bitmap b = pre;
        if (b == null || preSig == null || b.isRecycled() || vertical || pageKey.length() == 0) return false;
        if (b.getWidth() != getWidth() || b.getHeight() != getHeight() || getScrollX() != 0 || getScrollY() != 0) return false;
        if (!preSig.equals(stateSig())) return false;
        prePaint.setColor(getCurrentTextColor());
        c.drawBitmap(b, 0, 0, prePaint);
        if (ReaderPerf.level >= 2) {   // 只在验证时：这一页照常画进同样的位图，逐字节比
            android.graphics.Bitmap chk = android.graphics.Bitmap.createBitmap(b.getWidth(), b.getHeight(), android.graphics.Bitmap.Config.ALPHA_8);
            chk.eraseColor(0);
            Canvas cc = new Canvas(chk);
            cc.clipRect(0, 0, getWidth(), getHeight());
            drawPage(cc);
            ReaderPerf.log("prerender verify " + (chk.sameAs(b) ? "same" : "DIFF") + " " + pageKey);
            chk.recycle();
        }
        return true;
    }

    /** 决定这一页画出来什么样的全部东西（文字本身用长度 + hash，页和样式由阅读页的 pageKey 说明）。 */
    String stateSig() {
        TextPaint p = getPaint();
        CharSequence t = getText();
        StringBuilder b = new StringBuilder(200);
        b.append(pageKey).append('|').append(getWidth()).append('x').append(getHeight())
         .append('|').append(getPaddingLeft()).append(',').append(getPaddingTop()).append(',').append(getPaddingRight()).append(',').append(getPaddingBottom())
         .append('|').append(p.getTextSize()).append('|').append(System.identityHashCode(p.getTypeface()))
         .append('|').append(p.isFakeBoldText()).append(p.getStyle()).append(p.getStrokeWidth()).append(p.getFlags()).append(p.getLetterSpacing()).append(p.getTextScaleX())
         .append('|').append(getLineSpacingMultiplier()).append(',').append(getLineSpacingExtra())
         .append('|').append(getGravity()).append(getBreakStrategy()).append(getHyphenationFrequency()).append(getIncludeFontPadding())
         .append('|').append(justify).append(continues).append(vertical).append(links.length).append(highlights.length).append(hlStyle)
         .append('|').append(getCurrentTextColor()).append('|').append(t.length()).append('|').append(t.toString().hashCode());
        return b.toString();
    }

    private void drawPage(Canvas canvas) {
        if (vertical) {
            TextPaint vp = getPaint();
            vp.setColor(getCurrentTextColor());
            float w = vW > 0 ? vW : getWidth() - getCompoundPaddingLeft() - getCompoundPaddingRight();
            float h = vH > 0 ? vH : getHeight() - getExtendedPaddingTop() - getExtendedPaddingBottom();
            if (highlights.length >= 3) drawVerticalHighlights(canvas, vp, w, h, true);
            VText.draw(canvas, String.valueOf(getText()), vp, getCompoundPaddingLeft(), getExtendedPaddingTop(), w, h, vLs, vIndent, vPara);
            if (highlights.length >= 3) drawVerticalHighlights(canvas, vp, w, h, false);
            return;
        }
        Layout l = getLayout();
        if (l != null && highlights.length >= 3) drawHighlightTints(canvas, l);
        if (!justify || l == null) {
            super.onDraw(canvas);
            if (l != null && highlights.length >= 3) drawHighlightLines(canvas, l);
            if (l != null && links.length > 0) drawLinks(canvas, l);
            return;
        }
        CharSequence text = l.getText();
        TextPaint p = getPaint();
        p.setColor(getCurrentTextColor());
        p.drawableState = getDrawableState();
        canvas.save();
        canvas.translate(getCompoundPaddingLeft(), getExtendedPaddingTop());
        int top = getScrollY(), bottom = top + getHeight();
        int n = l.getLineCount();
        for (int line = 0; line < n; line++) {
            if (l.getLineBottom(line) < top) continue;
            if (l.getLineTop(line) > bottom) break;
            int s = l.getLineStart(line), e = l.getLineEnd(line);
            int ve = e;                                            // 去掉行尾的换行和空白
            while (ve > s && isTrailingSpace(text.charAt(ve - 1))) ve--;
            boolean centered = l.getParagraphAlignment(line) == Layout.Alignment.ALIGN_CENTER;
            boolean headLine = text instanceof android.text.Spanned && ((android.text.Spanned) text).getSpans(s, e, ReaderRich.Gap.class).length > 0;
            boolean paraEnd = e > s && text.charAt(e - 1) == '\n' || line == n - 1 && !continues;
            float left = l.getParagraphLeft(line);                 // 首行缩进（LeadingMarginSpan）已经算在里面
            float avail = l.getParagraphRight(line) - left;
            int base = l.getLineBaseline(line);
            int lt = l.getLineTop(line), lb = l.getLineBottom(line);
            if (centered || headLine || paraEnd || ve <= s || !drawJustified(canvas, text, s, ve, left, avail, base, p, lt, lb)) {
                if (ve > s) drawRun(canvas, text, s, ve, centered ? l.getLineLeft(line) : Math.max(left, l.getLineLeft(line)), base, p, lt, lb);
            }
        }
        if (text instanceof android.text.Spanned) {   // 首字下沉（ReaderRich.DropCap）：两端对齐时 Layout 不画页边，这里画
            android.text.Spanned sp = (android.text.Spanned) text;
            for (Decor d : sp.getSpans(0, text.length(), Decor.class)) {
                int st = sp.getSpanStart(d), line = l.getLineForOffset(st);
                if (l.getLineStart(line) == st && l.getLineTop(line) <= bottom) d.drawDecor(canvas, p, l, line, text, st);
            }
        }
        canvas.restore();
        if (highlights.length >= 3) drawHighlightLines(canvas, l);
        if (links.length > 0) drawLinks(canvas, l);
    }

    /** 两端对齐时要自己画的段落装饰（首字下沉）：line = 段落第一行。 */
    interface Decor { void drawDecor(Canvas c, TextPaint p, Layout l, int line, CharSequence text, int start); }

    /** 墨水屏浅灰底色（不遮挡黑字，在单色墨水屏上清晰可读）。 */
    private void drawHighlightTints(Canvas canvas, Layout l) {
        CharSequence text = l.getText();
        android.graphics.Paint hp = new android.graphics.Paint();
        hp.setStyle(android.graphics.Paint.Style.FILL);
        canvas.save();
        canvas.translate(getCompoundPaddingLeft(), getExtendedPaddingTop());
        for (int k = 0; k + 2 < highlights.length; k += 3) {
            int a = Math.max(0, highlights[k]), b = Math.min(text.length(), highlights[k + 1]), fl = highlights[k + 2];
            if (b <= a) continue;
            if ((fl & HL_SEL) == 0 && hlStyle == 1) continue;
            hp.setColor((fl & HL_SEL) != 0 ? 0xFFD4D4D4 : hlStyle == 2 ? 0xFFC8C8C8 : 0xFFE8E8E8);
            for (int line = l.getLineForOffset(a); line < l.getLineCount() && l.getLineStart(line) < b; line++) {
                float[] r = span(l, text, line, a, b);
                if (r == null) continue;
                canvas.drawRect(r[0], l.getLineTop(line), r[1], l.getLineBottom(line), hp);
            }
        }
        canvas.restore();
    }

    /** 高亮下方的清晰黑实线（带笔记的高亮加粗并在末尾画小圆点标记）。 */
    private void drawHighlightLines(Canvas canvas, Layout l) {
        CharSequence text = l.getText();
        android.graphics.Paint lp = new android.graphics.Paint();
        lp.setColor(getCurrentTextColor());
        float th = Math.max(2f, getTextSize() / 13f);
        canvas.save();
        canvas.translate(getCompoundPaddingLeft(), getExtendedPaddingTop());
        for (int k = 0; k + 2 < highlights.length; k += 3) {
            int a = Math.max(0, highlights[k]), b = Math.min(text.length(), highlights[k + 1]), fl = highlights[k + 2];
            if (b <= a) continue;
            boolean hasNote = (fl & HL_NOTE) != 0;
            if (hlStyle == 2 && !hasNote) continue;   // 只铺底色：不画下划线（带笔记的仍画，好认出有笔记）
            float lineTh = hasNote ? th * 1.5f : th;
            float lastX1 = -1, lastY = -1;
            for (int line = l.getLineForOffset(a); line < l.getLineCount() && l.getLineStart(line) < b; line++) {
                float[] r = span(l, text, line, a, b);
                if (r == null) continue;
                float y = l.getLineBaseline(line) + th * 1.8f;
                canvas.drawRect(r[0], y, r[1], y + lineTh, lp);
                lastX1 = r[1]; lastY = y + lineTh / 2f;
            }
            if (hasNote && lastX1 >= 0) canvas.drawCircle(lastX1 + th * 1.2f, lastY, th * 1.1f, lp);
        }
        canvas.restore();
    }

    private float vw() { return vW > 0 ? vW : getWidth() - getCompoundPaddingLeft() - getCompoundPaddingRight(); }
    private float vh() { return vH > 0 ? vH : getHeight() - getExtendedPaddingTop() - getExtendedPaddingBottom(); }

    /** 竖排的选中 / 高亮（以前竖排根本不能划线、查词，群反馈）：tint = 先铺浅灰底（选中更深一点），否则在字的左边画竖线（竖排的“下划线”） */
    private void drawVerticalHighlights(Canvas canvas, TextPaint vp, float w, float h, final boolean tint) {
        final CharSequence text = getText();
        if (text == null || text.length() == 0) return;
        final android.graphics.Paint hp = new android.graphics.Paint();
        final float th = Math.max(2f, getTextSize() / 14f);
        canvas.save();
        canvas.translate(getCompoundPaddingLeft(), getExtendedPaddingTop());
        final Canvas cv = canvas;
        for (int k = 0; k + 2 < highlights.length; k += 3) {
            int a = Math.max(0, highlights[k]), b = Math.min(text.length(), highlights[k + 1]);
            final int fl = highlights[k + 2];
            if (b <= a) continue;
            if (tint) { if ((fl & HL_SEL) == 0 && hlStyle == 1) continue; hp.setStyle(android.graphics.Paint.Style.FILL); hp.setColor((fl & HL_SEL) != 0 ? 0xFFD4D4D4 : hlStyle == 2 ? 0xFFC8C8C8 : 0xFFE8E8E8); }
            else { if ((fl & HL_SAVED) == 0) continue; if (hlStyle == 2 && (fl & HL_NOTE) == 0) continue; hp.setColor(getCurrentTextColor()); hp.setStrokeWidth((fl & HL_NOTE) != 0 ? th * 1.5f : th); }
            VText.boxes(text, vp, w, h, vLs, vIndent, vPara, a, b, new VText.Box() {
                @Override public void box(int i, float cx, float y, float adv, float colW) {
                    float half = getTextSize() / 2f;
                    if (tint) cv.drawRect(cx - half - 1, y, cx + half + 1, y + adv, hp);
                    else { float lx = cx - half - th * 1.5f; cv.drawLine(lx, y, lx, y + adv, hp); }
                } });
        }
        canvas.restore();
    }

    /** 点按坐标 (x, y) 对应的字符偏移，点在正文外返回 -1。 */
    int offsetAt(float x, float y) {
        if (vertical) {
            CharSequence vt = getText();
            if (vt == null || vt.length() == 0) return -1;
            return VText.offsetAt(vt, getPaint(), vw(), vh(), vLs, vIndent, vPara, x - getCompoundPaddingLeft(), y - getExtendedPaddingTop());
        }
        Layout l = getLayout();
        if (l == null || l.getText().length() == 0) return -1;
        int lx = (int) (x - getCompoundPaddingLeft());
        int ly = (int) (y - getExtendedPaddingTop());
        if (ly < 0 || ly > l.getHeight()) return -1;
        int line = l.getLineForVertical(ly);
        if (line < 0 || line >= l.getLineCount()) return -1;
        int off = l.getOffsetForHorizontal(line, Math.max(0, lx));
        // getOffsetForHorizontal 给的是离手指最近的字间缝：点在一个字的右半边会落到下一个字上（查词查成后一个字，#293）。
        // 要的是手指底下那个字：缝在手指右边就退一个
        if (off > l.getLineStart(line) && l.getPrimaryHorizontal(off) > lx) off--;
        return Math.max(0, Math.min(l.getText().length() - 1, off));
    }

    /** 点按坐标 (x, y) 命中的已保存高亮下标（highlights 里的三元组索引），未命中返回 -1。 */
    int highlightAt(float x, float y, float slop) {
        if (vertical) {
            if (highlights.length < 3) return -1;
            int off = offsetAt(x, y);
            if (off < 0) return -1;
            for (int k = 0; k + 2 < highlights.length; k += 3)
                if ((highlights[k + 2] & HL_SAVED) != 0 && off >= highlights[k] && off < highlights[k + 1]) return k / 3;
            return -1;
        }
        Layout l = getLayout();
        if (l == null || highlights.length < 3) return -1;
        CharSequence text = l.getText();
        x -= getCompoundPaddingLeft(); y -= getExtendedPaddingTop();
        for (int k = 0; k + 2 < highlights.length; k += 3) {
            if ((highlights[k + 2] & HL_SAVED) == 0) continue;
            int a = Math.max(0, highlights[k]), b = Math.min(text.length(), highlights[k + 1]);
            if (b <= a) continue;
            for (int line = l.getLineForOffset(a); line < l.getLineCount() && l.getLineStart(line) < b; line++) {
                float[] r = span(l, text, line, a, b);
                if (r == null) continue;
                float top = l.getLineTop(line), bot = l.getLineBottom(line);
                if (x >= r[0] - slop && x <= r[1] + slop && y >= top - slop * 0.4f && y <= bot + slop * 0.4f) return k / 3;
            }
        }
        return -1;
    }

    /** 链接下面画一条短横线组成的虚线（墨水屏上清楚，又和正文的下划线区分开）。 */
    private void drawLinks(Canvas canvas, Layout l) {
        CharSequence text = l.getText();
        android.graphics.Paint lp = new android.graphics.Paint();
        lp.setColor(getCurrentTextColor());
        float th = Math.max(2f, getTextSize() / 14f);
        float dash = getTextSize() / 4f;
        canvas.save();
        canvas.translate(getCompoundPaddingLeft(), getExtendedPaddingTop());
        for (int k = 0; k + 1 < links.length; k += 2) {
            int a = Math.max(0, links[k]), b = Math.min(text.length(), links[k + 1]);
            if (b <= a) continue;
            for (int line = l.getLineForOffset(a); line < l.getLineCount() && l.getLineStart(line) < b; line++) {
                float[] r = span(l, text, line, a, b);
                if (r == null) continue;
                float y = l.getLineBaseline(line) + th * 2;
                for (float x = r[0]; x < r[1]; x += dash * 1.6f) canvas.drawRect(x, y, Math.min(r[1], x + dash), y + th, lp);
            }
        }
        canvas.restore();
    }

    /** 第 line 行里 [a, b) 这几个字在屏幕上的左右边（两端对齐时按拉开后的位置），不在这一行返回 null。 */
    private float[] span(Layout l, CharSequence text, int line, int a, int b) {
        int s = l.getLineStart(line), e = l.getLineEnd(line);
        int ve = e;
        while (ve > s && isTrailingSpace(text.charAt(ve - 1))) ve--;
        int x0 = Math.max(a, s), x1 = Math.min(b, ve);
        if (x1 <= x0) return null;
        float per = justify ? perOf(l, text, line, s, e, ve) : -1;
        return new float[] { xAt(l, text, line, s, ve, x0, per, false), xAt(l, text, line, s, ve, x1, per, true) };
    }

    /** 这一行两端对齐时每处拉开多少；这一行照常左对齐返回 -1（和 onDraw 的判断一样）。 */
    private float perOf(Layout l, CharSequence text, int line, int s, int e, int ve) {
        if (l.getParagraphAlignment(line) == Layout.Alignment.ALIGN_CENTER) return -1;
        boolean paraEnd = e > s && text.charAt(e - 1) == '\n' || line == l.getLineCount() - 1 && !continues;
        if (paraEnd || ve <= s) return -1;
        TextPaint p = getPaint();
        int lead = s;
        while (lead < ve && text.charAt(lead) == '\u3000') lead++;
        int gaps = 0;
        float natural = 0;
        int runStart = s;
        for (int i = s + 1; i <= ve; i++) {
            if (i == ve || i > lead && breakBetween(text.charAt(i - 1), text.charAt(i))) {
                natural += runWidth(text, runStart, i, p);
                if (i < ve) gaps++;
                runStart = i;
            }
        }
        float extra = l.getParagraphRight(line) - l.getParagraphLeft(line) - natural;
        if (gaps == 0 || extra <= 0) return -1;
        float per = extra / gaps;
        return per > 2 * p.getTextSize() ? -1 : per;
    }

    private float xAt(Layout l, CharSequence text, int line, int s, int ve, int off, float per, boolean isEnd) {
        if (per < 0) {
            // 选到一行最后一个字：off 是这一行的结尾 = 下一行的开头，getPrimaryHorizontal 给的是下一行最左边，
            // 右边比左边还小，这一行的底色和下划线就画不出来（#321：长按选中 / 选整段时，排满的整行都不显示高亮）
            if (isEnd && off > s && l.getLineForOffset(off) != line)
                return l.getPrimaryHorizontal(off - 1) + getPaint().measureText(text, off - 1, off);
            return l.getPrimaryHorizontal(off);
        }
        TextPaint p = getPaint();
        int lead = s;
        while (lead < ve && text.charAt(lead) == '\u3000') lead++;
        float x = l.getParagraphLeft(line);
        int runStart = s;
        for (int i = s + 1; i <= off; i++) {
            boolean brk = i < ve && i > lead && breakBetween(text.charAt(i - 1), text.charAt(i));
            if (i == off || brk) {
                x += runWidth(text, runStart, i, p);
                if (brk && (i < off || !isEnd)) x += per;
                runStart = i;
            }
        }
        return x;
    }

    /**
     * 点在 (x, y)（这个控件里的坐标）附近的链接是第几组（links 里的下标 / 2），没有返回 -1。
     * 注释号常常只有一个字，手指点不准：上下差一行之内、左右差 slop 像素之内都算，取最近的。
     */
    int linkAt(float x, float y, float slop) {
        Layout l = getLayout();
        if (l == null || links.length == 0) return -1;
        CharSequence text = l.getText();
        x -= getCompoundPaddingLeft(); y -= getExtendedPaddingTop();
        int best = -1; float bestD = Float.MAX_VALUE;
        for (int k = 0; k + 1 < links.length; k += 2) {
            int a = Math.max(0, links[k]), b = Math.min(text.length(), links[k + 1]);
            if (b <= a) continue;
            for (int line = l.getLineForOffset(a); line < l.getLineCount() && l.getLineStart(line) < b; line++) {
                float[] r = span(l, text, line, a, b);
                if (r == null) continue;
                float top = l.getLineTop(line), bot = l.getLineBottom(line);
                float dx = x < r[0] ? r[0] - x : x > r[1] ? x - r[1] : 0;
                float dy = y < top ? top - y : y > bot ? y - bot : 0;
                if (dx > slop || dy > slop * 0.6f) continue;
                float d = dx + dy;
                if (d < bestD) { bestD = d; best = k / 2; }
            }
        }
        return best;
    }

    /** 画一行两端对齐的字；不适合拉开就返回 false（调用的人照常画）。 */
    private static boolean drawJustified(Canvas c, CharSequence t, int s, int e, float x, float avail, int y, TextPaint p, int top, int bottom) {
        // 先数能拉开的地方，同时量出自然宽度（按“段”量：两个拉开点之间的字一起量，西文单词的字距不变）
        // 段首用全角空格缩进的（中文 TXT 常见“　　”）：缩进那几个空格不拉开，各段首行缩进一样宽
        int lead = s;
        while (lead < e && t.charAt(lead) == '\u3000') lead++;
        int gaps = 0;
        float natural = 0;
        int runStart = s;
        for (int i = s + 1; i <= e; i++) {
            if (i == e || i > lead && breakBetween(t.charAt(i - 1), t.charAt(i))) {
                natural += runWidth(t, runStart, i, p);
                if (i < e) gaps++;
                runStart = i;
            }
        }
        float extra = avail - natural;
        if (gaps == 0 || extra <= 0) return false;
        float per = extra / gaps;
        if (per > 2 * p.getTextSize()) return false;              // 每处要拉开两个字宽以上：这一行左对齐更好看
        runStart = s;
        for (int i = s + 1; i <= e; i++) {
            if (i == e || i > lead && breakBetween(t.charAt(i - 1), t.charAt(i))) {
                x += drawRun(c, t, runStart, i, x, y, p, top, bottom) + per;
                runStart = i;
            }
        }
        return true;
    }

    /**
     * 画 t[s, e) 的字，返回画了多宽。中间有行内图（ReplacementSpan，#288）的话图自己画、宽度按图算；有字的样式
     * （R41 粗体、斜体、放大的标题，CharacterStyle）就一段一段换画笔画：canvas.drawText 不管 span，以前两端对齐的行里图只画出占位字。
     */
    static float drawRun(Canvas c, CharSequence t, int s, int e, float x, int y, TextPaint p, int top, int bottom) {
        if (!hasRep(t, s, e)) { c.drawText(t, s, e, x, y, p); return p.measureText(t, s, e); }
        return styledRun(c, t, s, e, x, y, p, top, bottom);
    }

    /** t[s, e) 里有没有 span 要管（行内图、字的样式）：普通 String 直接没有。 */
    private static boolean hasRep(CharSequence t, int s, int e) {
        if (!(t instanceof android.text.Spanned) || e <= s) return false;
        for (int i = s; i < e; i++) if (t.charAt(i) == Epub.INL) return true;
        return ((android.text.Spanned) t).getSpans(s, e, android.text.style.CharacterStyle.class).length > 0;
    }

    /** t[s, e) 画出来多宽（行内图按图的宽度算，字的样式按 span 量） */
    static float runWidth(CharSequence t, int s, int e, TextPaint p) {
        if (!hasRep(t, s, e)) return p.measureText(t, s, e);
        return styledRun(null, t, s, e, 0, 0, p, 0, 0);
    }

    /** 后台预渲染线程也画：每条线程自己一支临时画笔。 */
    private static final ThreadLocal<TextPaint> WORK = new ThreadLocal<TextPaint>() { @Override protected TextPaint initialValue() { return new TextPaint(); } };

    /** 按 span 的边界一段一段量（c == null）或画，返回宽度。 */
    private static float styledRun(Canvas c, CharSequence t, int s, int e, float x, int y, TextPaint p, int top, int bottom) {
        android.text.Spanned sp = (android.text.Spanned) t;
        float x0 = x;
        int i = s;
        while (i < e) {
            int nx = Math.max(i + 1, Math.min(e, sp.nextSpanTransition(i, e, android.text.style.CharacterStyle.class)));
            android.text.style.CharacterStyle[] cs = sp.getSpans(i, nx, android.text.style.CharacterStyle.class);
            android.text.style.ReplacementSpan rs = null;
            for (android.text.style.CharacterStyle k : cs)
                if (k instanceof android.text.style.ReplacementSpan && sp.getSpanStart(k) <= i && sp.getSpanEnd(k) > i) { rs = (android.text.style.ReplacementSpan) k; break; }
            if (rs != null) {
                int se = Math.max(i + 1, Math.min(e, sp.getSpanEnd(rs)));
                float w = rs.getSize(p, t, i, se, null);
                if (c != null) rs.draw(c, t, i, se, x, top, y, bottom, p);
                x += w; i = se;
                continue;
            }
            TextPaint wp = p;
            if (cs.length > 0) {
                wp = WORK.get();
                wp.set(p);
                for (android.text.style.CharacterStyle k : cs) {
                    if (sp.getSpanStart(k) > i || sp.getSpanEnd(k) <= i) continue;
                    if (c != null) k.updateDrawState(wp);
                    else if (k instanceof android.text.style.MetricAffectingSpan) ((android.text.style.MetricAffectingSpan) k).updateMeasureState(wp);
                }
            }
            if (c != null) c.drawText(t, i, nx, x, y, wp);
            x += wp.measureText(t, i, nx);
            i = nx;
        }
        return x - x0;
    }

    /** a 和 b 之间能不能拉开：空格后面、中日韩文字的前后（代理对中间、组合附加符号前面不行）。 */
    static boolean breakBetween(char a, char b) {
        if (Character.isHighSurrogate(a) || Character.isLowSurrogate(b)) return false;
        if (Character.getType(b) == Character.NON_SPACING_MARK || Character.getType(b) == Character.ENCLOSING_MARK) return false;
        if (a == '\u00A0' || b == '\u00A0') return false;             // 不断行空格：两边粘在一起
        if (b == ' ') return false;                                // 空格本身算前一个单词的一部分，拉开点在空格后面
        if (a == ' ') return true;
        return cjk(a) || cjk(b);
    }

    private static boolean isTrailingSpace(char c) { return c == '\n' || c == '\r' || c == ' ' || c == '\t'; }

    /** 中日韩文字、假名、注音、全角标点和全角字母（这些字之间都可以均匀拉开）。 */
    static boolean cjk(char c) {
        return c >= 0x2E80 && c <= 0x9FFF      // 部首、CJK 符号与标点（含全角空格、「」《》。、）、假名、注音、统一汉字
            || c >= 0xAC00 && c <= 0xD7AF      // 韩文
            || c >= 0xF900 && c <= 0xFAFF      // 兼容汉字
            || c >= 0xFE30 && c <= 0xFE4F      // 竖排兼容标点
            || c >= 0xFF00 && c <= 0xFFEF;     // 全角 ASCII 与全角标点（，！？：；（））
        // —— …… 和弯引号不算：中英文里都用，算进来英文的 ago—never 会被拉成 ago — never；挨着汉字时汉字那一边照样拉开，两个破折号之间不拉开（—— 不会断开）
    }
}
