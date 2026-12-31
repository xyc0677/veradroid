package com.veradroid.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/**
 * 阅读器底栏的进度条（#405）：一根细线 + 读过的部分加粗 + 一个方块滑块，和阅读器其它线条图标一个样子。
 * 拖的时候只在落到另一格（另一章 / 另一页）时回调一次（墨水屏每改一次字就刷一次），松手再跳；没有动画。
 */
final class ReaderSeek extends View {
    interface Listener {
        /** 手指拖到 frac（0~1）。 */
        void onDrag(float frac);
        /** 松手在 frac。 */
        void onDrop(float frac);
        /** 拖动被取消（手势中断等）。 */
        void onCancel();
    }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Listener l;
    private float frac;
    private boolean dragging;
    private int steps;   // > 1：一共几格，滑块停在格子中间（按章）；0：连续

    ReaderSeek(Context c, Listener l) {
        super(c);
        this.l = l;
        setClickable(true);
    }

    /** 读到哪里（拖动的时候不跟着改，免得和手指打架）。 */
    void set(float f, int steps) {
        if (dragging) return;
        f = Math.max(0f, Math.min(1f, f));
        if (Math.abs(f - frac) < 0.0005f && steps == this.steps) return;
        frac = f; this.steps = steps;
        invalidate();
    }

    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }

    private float left() { return getPaddingLeft() + dp(8); }
    private float right() { return getWidth() - getPaddingRight() - dp(8); }

    @Override protected void onDraw(Canvas c) {
        float x0 = left(), x1 = right();
        if (x1 <= x0) return;
        float cy = getPaddingTop() + (getHeight() - getPaddingTop() - getPaddingBottom()) / 2f;
        float x = x0 + (x1 - x0) * frac;
        p.setColor(Color.BLACK);
        p.setStyle(Paint.Style.FILL);
        c.drawRect(x0, cy - dp(1), x1, cy + dp(1), p);           // 整条：细线
        c.drawRect(x0, cy - dp(3), x, cy + dp(3), p);            // 读过的：粗线
        float r = dp(dragging ? 11 : 9);
        c.drawRect(x - r, cy - r, x + r, cy + r, p);             // 滑块：黑框白芯
        p.setColor(Color.WHITE);
        float in = dp(3);
        c.drawRect(x - r + in, cy - r + in, x + r - in, cy + r - in, p);
    }

    private float at(float px) {
        float x0 = left(), x1 = right();
        return x1 <= x0 ? 0f : Math.max(0f, Math.min(1f, (px - x0) / (x1 - x0)));
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            dragging = true;
            lastCell = -1;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            move(at(e.getX()));
            return true;
        case MotionEvent.ACTION_MOVE:
            if (dragging) move(at(e.getX()));
            return true;
        case MotionEvent.ACTION_UP:
            if (!dragging) return true;
            dragging = false;
            frac = at(e.getX());
            invalidate();
            if (l != null) l.onDrop(frac);
            return true;
        case MotionEvent.ACTION_CANCEL:
            if (!dragging) return true;
            dragging = false;
            invalidate();
            if (l != null) l.onCancel();
            return true;
        }
        return super.onTouchEvent(e);
    }

    private int lastCell = -1;
    /** 墨水屏：滑块挪了 1% 以上才重画；按章时落到另一格才回调（换一次提示字），连续时每次都回调（调用方字没变就不改）。 */
    private void move(float f) {
        int cell = steps > 1 ? Math.min(steps - 1, (int) (f * steps)) : -2;
        boolean far = Math.abs(f - frac) >= 0.01f;
        if (cell == lastCell && !far) return;
        frac = f;
        invalidate();
        if (cell != lastCell || steps <= 1) { lastCell = cell; if (l != null) l.onDrag(f); }
    }
}
