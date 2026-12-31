// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

/**
 * 一本书的封面格子，整个只是一个 View：封面图（居中裁切）或者“书名 + 格式”的白底占位，外面一圈 1 像素黑框，
 * 右上角黑底白字的进度角标。以前一格是 FrameLayout + ImageView + 两三个 TextView，一页几十个控件要量要排；
 * 现在一格一个，搭一页和画一页都快，也没有按下状态（墨水屏上按下高亮是多出来的一帧）。
 */
class CoverView extends View {
    private final Lib.Book book;
    private Bitmap bitmap;
    private final boolean badge;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private StaticLayout titleLayout;
    private int titleFor = -1;

    CoverView(Context c, Lib.Book b, Bitmap bm, boolean badge) {
        super(c);
        if (Deco.sCtx == null) Deco.sCtx = c.getApplicationContext();
        book = b;
        bitmap = bm;
        this.badge = badge;
        text.setTypeface(Fonts.typeface(c));
    }

    Lib.Book book() { return book; }
    boolean hasBitmap() { return bitmap != null && !bitmap.isRecycled(); }
    void setBitmap(Bitmap bm) { if (bm != bitmap) { bitmap = bm; invalidate(); } }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (book.isStack()) { drawStack(c, w, h); return; }
        drawBook(c, w, h);
    }

    /**
     * R39 一摞：后面两道叠影（白底黑框，往右上错开），前面是第一卷的封面，右上角“已读/总数”角标。
     * 静态画法，不加动画；整格还是一个 View。
     */
    private void drawStack(Canvas c, int w, int h) {
        int off = Math.max(4, Math.min(w, h) / 26);
        paint.setStyle(Paint.Style.FILL);
        for (int k = 2; k >= 1; k--) {
            // 第 k 层叠影：比封面往右、往上各错开 k 格
            float l = off * k, t = off * (2 - k), r = w - off * (2 - k), b = h - off * k;
            paint.setColor(Color.WHITE);
            c.drawRect(l, t, r, b, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.BLACK);
            paint.setStrokeWidth(Math.max(1, off / 3));
            c.drawRect(l + 0.5f, t + 0.5f, r - 0.5f, b - 0.5f, paint);
            paint.setStyle(Paint.Style.FILL);
        }
        int fw = w - off * 2, fh = h - off * 2;
        c.save();
        c.translate(0, off * 2);
        c.clipRect(0, 0, fw, fh);
        drawBook(c, fw, fh);
        c.restore();
        // 角标：已读卷数 / 总卷数
        String s = book.volsDone + "/" + book.vols.size();
        float bs = Math.max(20f, w / 11f);
        text.setTextSize(bs);
        text.setFakeBoldText(true);
        float tw = text.measureText(s), px = bs * 0.45f, bh = bs * 1.45f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.BLACK);
        c.drawRect(fw - tw - 2 * px, off * 2, fw, off * 2 + bh, paint);
        text.setColor(Color.WHITE);
        c.drawText(s, fw - tw - px, off * 2 + bh - bs * 0.38f, text);
        text.setColor(Color.BLACK);
        text.setFakeBoldText(false);
    }

    private void drawBook(Canvas c, int w, int h) {
        // 方块风格是圆角框：封面也按圆角裁掉四个角，边框画成圆角（#271：方角封面盖住了外框的圆角）
        boolean round = Blocks.on(getContext()) && !(getParent() instanceof Blocks.RoundBox);
        float rad = round ? Math.min(Blocks.radius(getContext()), Math.min(w, h) / 6f) : 0;
        int saved = -1;
        if (round) {
            android.graphics.Path clip = new android.graphics.Path();
            clip.addRoundRect(new android.graphics.RectF(0, 0, w, h), rad, rad, android.graphics.Path.Direction.CW);
            saved = c.save(); c.clipPath(clip);
        }
        if (hasBitmap()) {
            // 居中裁切到格子的比例
            int bw = bitmap.getWidth(), bh = bitmap.getHeight();
            Rect src;
            if ((long) bw * h > (long) bh * w) { int cw = (int) ((long) bh * w / h); src = new Rect((bw - cw) / 2, 0, (bw + cw) / 2, bh); }
            else { int ch = (int) ((long) bw * h / w); src = new Rect(0, (bh - ch) / 2, bw, (bh + ch) / 2); }
            c.drawBitmap(bitmap, src, new Rect(0, 0, w, h), paint);
        } else {
            // 没有封面图：画成一本书（Deco.cover：按书名挑四种版式之一）
            Deco.cover(c, paint, text, book, w, h);
            paint.setPathEffect(null);
            text.setTypeface(Fonts.typeface(getContext()));
            text.setColor(Color.BLACK);
            text.setTextAlign(Paint.Align.LEFT);
        }
        // 第十三轮：外面已经套了 RoundBox（它自己画一圈细框、按圆角裁）就不再画第二道框——以前一本书两圈线，看着像双线框
        if (!(getParent() instanceof Blocks.RoundBox)) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.BLACK);
            paint.setStrokeWidth(hasBitmap() ? 1 : 2);
            float half = hasBitmap() ? 0.5f : 1f;
            if (round) c.drawRoundRect(new android.graphics.RectF(half, half, w - half, h - half), rad, rad, paint);
            else c.drawRect(half, half, w - half, h - half, paint);
        }
        if (badge && !book.isStack() && (book.percent > 0 || book.lastRead > 1)) {
            String s = book.percent >= 100 ? "已读" : book.percent + "%";
            float bs = Math.max(20f, w / 11f);   // 小封面上也要看得清
            text.setTextSize(bs);
            text.setFakeBoldText(true);
            float tw = text.measureText(s), px = bs * 0.45f, bh = bs * 1.45f;
            paint.setStyle(Paint.Style.FILL);
            c.drawRect(w - tw - 2 * px, 0, w, bh, paint);
            text.setColor(Color.WHITE);
            c.drawText(s, w - tw - px, bh - bs * 0.38f, text);
            text.setColor(Color.BLACK);
            // 在读的书底边一道细进度条（白底黑条，外面一圈黑线），一眼看出读到哪；读完的只看角标“已读”
            if (book.percent > 0 && book.percent < 100) {
                float ph = Math.max(4f, h / 60f), y0 = h - ph - Math.max(2f, ph / 2);
                float x0 = Math.max(3f, w / 20f), x1 = w - x0;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.WHITE);
                c.drawRect(x0, y0, x1, y0 + ph, paint);
                paint.setColor(Color.BLACK);
                c.drawRect(x0, y0, x0 + (x1 - x0) * book.percent / 100f, y0 + ph, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1);
                c.drawRect(x0, y0, x1, y0 + ph, paint);
            }
        }
        paint.setStyle(Paint.Style.FILL);
        if (saved >= 0) c.restoreToCount(saved);
    }
}
