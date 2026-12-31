// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.ime;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * The candidate row, drawn by one view of fixed size:  [<]  candidate candidate ...  [>]
 * Paged, never scrolled: a page holds as many candidates as fit; the arrows (always in the same place, grey when
 * there is nothing that way) go to the next / previous page.  A change is one invalidate of this view only, and
 * none at all when the page on screen would look the same; a tap inverts the touched box until the finger lifts.
 * No animation, no relayout of the keyboard.
 */
final class CandidateBar extends View {
    interface Source {
        /** true when candidate i exists (the source may make it on demand) */
        boolean has(int i);
        String get(int i);
    }

    interface Listener { void onPick(int index); }

    private static final int NONE = -1, PREV = -2, NEXT = -3, HIDE = -4;

    private final float density;
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG), hideText = new Paint(Paint.ANTI_ALIAS_FLAG),
        box = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(), sep = new Paint(), arrow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Source source;
    private Listener listener;
    private Runnable onHide;
    private final List<Integer> pageStarts = new ArrayList<Integer>();
    private int page, first;
    private final List<String> items = new ArrayList<String>();
    private final List<RectF> rects = new ArrayList<RectF>();
    private boolean hasPrev, hasNext;
    private int pressed = NONE;
    /** uptime of the last onDraw (latency logging) */
    long drawnAt;

    CandidateBar(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        text.setColor(Color.BLACK);
        text.setTextSize(24 * c.getResources().getDisplayMetrics().scaledDensity);
        text.setTextAlign(Paint.Align.CENTER);
        hideText.setColor(Color.BLACK);
        hideText.setTextSize(16 * c.getResources().getDisplayMetrics().scaledDensity);
        hideText.setTextAlign(Paint.Align.CENTER);
        box.setStyle(Paint.Style.STROKE);
        box.setStrokeWidth(Math.max(2, Math.round(density * 1.1f)));   // 和键框一样细
        sep.setColor(Color.BLACK);
        box.setColor(Color.BLACK);
        fill.setColor(Color.BLACK);
        arrow.setStyle(Paint.Style.STROKE);
        arrow.setStrokeWidth(Math.max(2, dp(2)));
        arrow.setStrokeJoin(Paint.Join.ROUND);
        arrow.setStrokeCap(Paint.Cap.ROUND);
        setBackgroundColor(Color.WHITE);
        setSoundEffectsEnabled(false);
    }

    private float dp(float v) { return v * density; }

    void setListener(Listener l) { listener = l; }
    void setOnHide(Runnable r) { onHide = r; }

    /** New candidates (null = empty bar), back to the first page.  Redraws only if the page looks different. */
    void setSource(Source s) {
        List<String> old = new ArrayList<String>(items);
        boolean oldPrev = hasPrev, oldNext = hasNext;
        source = s;
        pageStarts.clear();
        pageStarts.add(0);
        page = 0;
        pressed = NONE;
        layoutPage();
        if (!old.equals(items) || oldPrev != hasPrev || oldNext != hasNext) invalidate();
    }

    boolean isEmpty() { return items.isEmpty(); }

    /** the candidates on screen (tests / logging) */
    String describe() {
        StringBuilder b = new StringBuilder("page=" + page + (hasNext ? " more" : ""));
        for (int k = 0; k < items.size(); k++)
            b.append(" [").append(first + k).append(':').append(items.get(k)).append('@').append((int) rects.get(k).centerX()).append(']');
        return b.toString();
    }

    private float arrowW() { return dp(44); }
    private float hideW() { return dp(60); }
    /** Right edge inset dp(4) so with dp(2) centered stroke the outer right edge sits at w - dp(3), aligned with KeyRow's rightmost key. */
    private float hideRight(int w) { return w - dp(4); }
    private float hideLeft(int w) { return hideRight(w) - hideW(); }
    private float nextRight(int w) { return hideLeft(w) - dp(4); }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        layoutPage();
    }

    private void layoutPage() {
        items.clear();
        rects.clear();
        hasPrev = page > 0;
        hasNext = false;
        if (source == null) return;
        int w = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
        int h = getHeight() > 0 ? getHeight() : (int) dp(44);
        // 第三十五轮：第一页没有“上一页”，候选从最左边开始，和上面的拼音对齐（以前空着 46dp 给一个不会出现的箭头）
        float left = hasPrev ? arrowW() + dp(2) : 0, right = nextRight(w) - arrowW() - dp(2), pad = dp(12), gap = dp(4), x = left;
        int i = first = pageStarts.get(page);
        while (source.has(i)) {
            String s = source.get(i);
            float bw = Math.max(text.measureText(s) + 2 * pad, h - dp(4));
            if (x + bw > right) {
                if (items.isEmpty()) bw = right - x;     // one very long candidate: shown cut, still pickable
                else { hasNext = true; break; }
            }
            items.add(s);
            rects.add(new RectF(x, dp(2), x + bw, h - dp(2)));
            x += bw + gap;
            i++;
        }
    }

    private int hit(float x, float y) {
        float slop = dp(12);
        if (y < -slop || y > getHeight() + slop) return NONE;
        int w = getWidth();
        if (x >= hideLeft(w) - dp(2)) return HIDE;
        if (hasPrev && x < arrowW()) return PREV;
        if (x > nextRight(w) - arrowW()) return hasNext ? NEXT : NONE;
        for (int k = 0; k < rects.size(); k++) {
            RectF r = rects.get(k);
            if (x >= r.left - dp(2) && x <= r.right + dp(2)) return k;
        }
        return NONE;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = hit(e.getX(), e.getY());
                if (pressed != NONE) invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pressed != NONE && hit(e.getX(), e.getY()) != pressed) {
                    pressed = NONE;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP: {
                int p = pressed;
                pressed = NONE;
                if (p == NONE) return true;
                if (p != hit(e.getX(), e.getY())) { invalidate(); return true; }
                if (p == HIDE) {
                    invalidate();
                    if (onHide != null) onHide.run();
                } else if (p == PREV) { page--; layoutPage(); invalidate(); }
                else if (p == NEXT) {
                    if (pageStarts.size() <= page + 1) pageStarts.add(first + items.size());
                    page++;
                    layoutPage();
                    invalidate();
                } else {
                    invalidate();               // the picked box goes white again in the same frame as the new list
                    if (listener != null) listener.onPick(first + p);
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                if (pressed != NONE) { pressed = NONE; invalidate(); }
                return true;
        }
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        int h = getHeight();
        float cy = h / 2f;
        Paint.FontMetrics fm = text.getFontMetrics();
        float base = cy - (fm.ascent + fm.descent) / 2;
        // 候选字不再一个个套框：中间用 1 像素短竖线隔开（像手机输入法的候选栏），按下时那一格反白
        float sepH = Math.max(2, Math.round(density * 0.8f)), inset = h * 0.28f;   // 第二十二轮：1 像素在 300ppi 墨水屏上几乎看不见，至少 2 像素
        for (int k = 0; k < items.size(); k++) {
            RectF r = rects.get(k);
            boolean down = pressed == k;
            if (down) c.drawRect(r, fill);
            if (k > 0) { float x = r.left - dp(2) - sepH / 2; c.drawRect(x, inset, x + sepH, h - inset, sep); }
            text.setColor(down ? Color.WHITE : Color.BLACK);
            text.setFakeBoldText(page == 0 && k == 0);   // 首选（空格上屏的那个）加粗
            c.save();
            c.clipRect(r);
            c.drawText(items.get(k), r.centerX(), base, text);
            c.restore();
        }
        text.setColor(Color.BLACK);
        text.setFakeBoldText(false);
        int w = getWidth();
        if (hasPrev || hasNext) {
            if (hasPrev) chevron(c, arrowW() / 2, cy, -1, true, pressed == PREV);
            chevron(c, nextRight(w) - arrowW() / 2, cy, 1, hasNext, pressed == NEXT);
        }
        // 收起键盘：画一个小键盘 + 向下的箭头，不再套框写“收起”
        RectF hr = new RectF(hideLeft(w), dp(4), hideRight(w), h - dp(4));
        boolean hdown = pressed == HIDE;
        if (hdown) c.drawRect(hr, fill);
        hideIcon(c, hr.centerX(), cy, hdown);
        drawnAt = android.os.SystemClock.uptimeMillis();
    }

    /** keyboard outline with two rows of keys, a chevron under it */
    private void hideIcon(Canvas c, float x, float y, boolean down) {
        float hw = dp(13), top = y - dp(11), bot = y + dp(3);
        int col = down ? Color.WHITE : Color.BLACK;
        arrow.setColor(col);
        c.drawRect(x - hw, top, x + hw, bot, arrow);
        fill.setColor(col);
        float k = Math.max(2, dp(2.2f));
        for (int r = 0; r < 2; r++) {
            float ky = top + dp(3.5f) + r * dp(4.5f);
            for (int i = 0; i < 5; i++) {
                float kx = x - hw + dp(4) + i * (2 * hw - dp(8)) / 4f;
                c.drawRect(kx - k / 2, ky, kx + k / 2, ky + k, fill);
            }
        }
        fill.setColor(Color.BLACK);
        float s = dp(5), cy = bot + dp(5);
        c.drawLine(x - s, cy, x, cy + s * 0.8f, arrow);
        c.drawLine(x, cy + s * 0.8f, x + s, cy, arrow);
        arrow.setColor(Color.BLACK);
    }

    /** drawn, not a glyph: the system font has no ‹ › */
    private void chevron(Canvas c, float x, float y, int dir, boolean on, boolean down) {
        if (!on && !down) return;   // 翻不了的方向不画箭头（以前画成浅灰）
        float s = dp(9);
        if (down) c.drawRect(new RectF(x - arrowW() / 2 + dp(2), dp(2), x + arrowW() / 2 - dp(2), getHeight() - dp(2)), fill);
        arrow.setColor(down ? Color.WHITE : Color.BLACK);
        c.drawLine(x - dir * s / 2, y - s, x + dir * s / 2, y, arrow);
        c.drawLine(x + dir * s / 2, y, x - dir * s / 2, y + s, arrow);
    }
}
