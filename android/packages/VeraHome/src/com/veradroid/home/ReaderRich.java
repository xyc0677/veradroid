package com.veradroid.home;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.Spannable;
import android.text.Spanned;
import android.text.TextPaint;

/**
 * ReaderStyle.plan() 算出来的样式变成 span（R41 粗斜体和标题、R51 章首美化 / 首字下沉）。
 * 分页（pageEnd 里的 StaticLayout）和显示（正文 TextView / JustifiedText 两端对齐自己画的那条路）用的是同样的 span、同样的参数，
 * 量出来的宽高一样；JustifiedText.drawRun / runWidth 认 CharacterStyle（以前只认行内图），两端对齐时粗体、放大的字也照样画对。
 */
final class ReaderRich {
    private ReaderRich() { }

    /**
     * 给 sp（= 章节文字从 from 开始的一段）加上 ops 里的样式。tp = 正文的画笔（字体、字号）；ls = 行距倍数。
     * 首字下沉的那一段去掉首行缩进（下沉的字顶替缩进）。
     */
    static void apply(Spannable sp, int[] ops, TextPaint tp, float ls) {
        if (ops == null) return;
        int len = sp.length();
        float px = tp.getTextSize();
        for (int i = 0; i + 4 < ops.length; i += 5) {
            int op = ops[i], a = Math.max(0, Math.min(len, ops[i + 1])), b = Math.max(0, Math.min(len, ops[i + 2]));
            if (b <= a) continue;
            switch (op) {
                case ReaderStyle.OP_CHAR:
                    sp.setSpan(new Style((ops[i + 3] & ReaderStyle.BOLD) != 0, (ops[i + 3] & ReaderStyle.ITALIC) != 0, ops[i + 4] / 1000f), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    break;
                case ReaderStyle.OP_CENTER:
                    if (para(sp, a, b)) {
                        removeIndent(sp, a, b);
                        sp.setSpan(new android.text.style.AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), a, b, Spanned.SPAN_PARAGRAPH);
                    }
                    break;
                case ReaderStyle.OP_LEFT:
                    if (para(sp, a, b)) {
                        removeIndent(sp, a, b);
                        sp.setSpan(new android.text.style.AlignmentSpan.Standard(Layout.Alignment.ALIGN_NORMAL), a, b, Spanned.SPAN_PARAGRAPH);
                    }
                    break;
                case ReaderStyle.OP_GAP:
                    if (para(sp, a, b)) sp.setSpan(new Gap(Math.round(px * ops[i + 3] / 1000f), ls, ops[i + 4]), a, b, Spanned.SPAN_PARAGRAPH);
                    break;
                case ReaderStyle.OP_DROP: {
                    int cap = ops[i + 3];
                    if (cap < a || cap >= b || !para(sp, a, b)) break;
                    removeIndent(sp, a, b);
                    sp.setSpan(new DropCap(tp, ls, sp.charAt(cap), cap - a), a, b, Spanned.SPAN_PARAGRAPH);
                    break;
                }
                case ReaderStyle.OP_HIDE:
                    sp.setSpan(new Hide(), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    break;
                default: break;
            }
        }
    }

    /** 去掉该段落的首行缩进（章节标题居中、首字下沉都不应叠加首行缩进，#504）。 */
    private static void removeIndent(Spannable sp, int a, int b) {
        for (android.text.style.LeadingMarginSpan.Standard s : sp.getSpans(a, b, android.text.style.LeadingMarginSpan.Standard.class))
            if (sp.getSpanStart(s) == a) sp.removeSpan(s);
    }

    /** 段落 span 必须从段首开始、到段尾（换行之后）或整段文字的结尾为止，不然 setSpan 抛异常。 */
    private static boolean para(CharSequence t, int a, int b) {
        return (a == 0 || t.charAt(a - 1) == '\n') && (b == t.length() || t.charAt(b - 1) == '\n');
    }

    /** 粗体 / 斜体 / 放大：和 Android 的 StyleSpan 一样，字体没有粗 / 斜体时用假粗、斜切。量和画用同一个 apply。 */
    static final class Style extends android.text.style.MetricAffectingSpan {
        final boolean bold, italic; final float scale;
        Style(boolean bold, boolean italic, float scale) { this.bold = bold; this.italic = italic; this.scale = scale; }
        @Override public void updateDrawState(TextPaint p) { apply(p); }
        @Override public void updateMeasureState(TextPaint p) { apply(p); }
        private void apply(Paint p) {
            if (scale != 1f) p.setTextSize(p.getTextSize() * scale);
            int style = (bold ? Typeface.BOLD : 0) | (italic ? Typeface.ITALIC : 0);
            if (style == 0) return;
            Typeface old = p.getTypeface();
            int want = (old == null ? 0 : old.getStyle()) | style;
            Typeface tf = old == null ? Typeface.defaultFromStyle(want) : Typeface.create(old, want);
            int fake = want & ~tf.getStyle();
            if ((fake & Typeface.BOLD) != 0) p.setFakeBoldText(true);
            if ((fake & Typeface.ITALIC) != 0) p.setTextSkewX(-0.25f);
            p.setTypeface(tf);
        }
    }

    /** 章首标题上面留白 + 多行标题紧凑行距（#504）：首行顶部加 px，同时抵消 StaticLayout 行距乘法对顶部留白与多行大字号的放大。 */
    static final class Gap implements android.text.style.LineHeightSpan {
        final int px;
        final float ls;
        final int chapLine;
        Gap(int px, float ls) { this(px, ls, ReaderStyle.CHAP_LINE_DEFAULT); }
        Gap(int px, float ls, int chapLine) { this.px = px; this.ls = ls; this.chapLine = ReaderStyle.clampChapLine(chapLine); }
        @Override public void chooseHeight(CharSequence text, int start, int end, int spanstartv, int v, Paint.FontMetricsInt fm) {
            if (!(text instanceof Spanned)) return;
            Spanned sp = (Spanned) text;
            int rawAsc = fm.ascent, rawDesc = fm.descent;
            boolean first = start == sp.getSpanStart(this);
            boolean lastOfPara = end >= sp.getSpanEnd(this) || (end > start && end <= text.length() && text.charAt(end - 1) == '\n');
            boolean lastOfText = end >= text.length();
            int topGap = first ? px : 0;
            if (topGap > 0) { fm.top -= topGap; fm.ascent -= topGap; }
            int delta = ReaderStyle.headDescentDelta(rawAsc, rawDesc, topGap, ls, lastOfPara, lastOfText, chapLine);
            if (delta > 0) { fm.descent -= delta; fm.bottom -= delta; }
        }
    }

    /** 不画、不占宽度（首字下沉时原来的那个字和它前面的缩进）。 */
    static final class Hide extends android.text.style.ReplacementSpan {
        @Override public int getSize(Paint p, CharSequence t, int s, int e, Paint.FontMetricsInt fm) { return 0; }
        @Override public void draw(Canvas c, CharSequence t, int s, int e, float x, int top, int y, int bottom, Paint p) { }
    }

    /**
     * 首字下沉：这一段的头两行让出左边一块，画一个两行高的字（基线和第二行对齐）。大小、让出的宽度在构造时按画笔和行距算好
     * （分页时和显示时一样）；画的字从排好的文字里取（简繁转换以后的字）。不是两端对齐时 Layout 自己调 drawLeadingMargin，
     * 两端对齐时 JustifiedText 按 Decor 调。
     */
    static final class DropCap implements android.text.style.LeadingMarginSpan.LeadingMarginSpan2, JustifiedText.Decor {
        final float capPx; final int margin, capOff;
        DropCap(TextPaint tp, float ls, char ch, int capOff) {
            Paint.FontMetrics fm = tp.getFontMetrics();
            float px = tp.getTextSize();
            float adv = (fm.descent - fm.ascent) * Math.max(1f, ls);
            capPx = (adv + px * 0.88f) / 0.95f;
            TextPaint p = new TextPaint(tp);
            p.setTextSize(capPx);
            p.setFakeBoldText(true);
            margin = Math.round(p.measureText(String.valueOf(ch)) + px * 0.3f);
            this.capOff = capOff;
        }
        @Override public int getLeadingMarginLineCount() { return 2; }
        @Override public int getLeadingMargin(boolean first) { return first ? margin : 0; }
        @Override public void drawLeadingMargin(Canvas c, Paint p, int x, int dir, int top, int baseline, int bottom, CharSequence text, int start, int end, boolean first, Layout l) {
            if (!first || !(text instanceof Spanned) || start != ((Spanned) text).getSpanStart(this) || l == null) return;
            drawCap(c, p, l, l.getLineForOffset(start), text, start, x);
        }
        @Override public void drawDecor(Canvas c, TextPaint p, Layout l, int line, CharSequence text, int start) { drawCap(c, p, l, line, text, start, 0); }
        private void drawCap(Canvas c, Paint p, Layout l, int line, CharSequence text, int start, int x) {
            int at = start + capOff;
            if (at >= text.length()) return;
            int base = line + 1 < l.getLineCount() ? l.getLineBaseline(line + 1) : l.getLineBaseline(line) + (l.getLineBottom(line) - l.getLineTop(line));
            TextPaint cp = new TextPaint(p);
            cp.setTextSize(capPx);
            cp.setFakeBoldText(true);
            cp.setTextSkewX(0f);
            c.drawText(text, at, at + 1, x, base, cp);
        }
    }
}
