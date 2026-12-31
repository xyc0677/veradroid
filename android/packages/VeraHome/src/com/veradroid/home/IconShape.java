package com.veradroid.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;

/**
 * 商店列表里应用图标的外形（#621 #622）：以前图标放在按钮用的胶囊框里，56dp 见方的框正好被画成一个整圆，
 * 方图标的四角压在圆线上。现在和桌面图标一个规矩：圆角矩形，圆角 = 边长的 20%。
 * 图标自己四角是透明的（本来就是圆的、圆角的）原样画，不再套框；四角有颜色的方图裁成圆角再描一圈边。
 */
final class IconShape {
    private IconShape() { }

    /** 圆角占边长的比例，和桌面图标（HomeActivity.loadIcon）一样。 */
    static final float CORNER = 0.2f;
    /** 角上这么不透明就算“方图铺满了”。 */
    static final int OPAQUE = 128;

    static int radius(int size) { return Math.round(size * CORNER); }

    /** 四个角的透明度（0–255）里有一个不透明：图铺到了角上，要裁圆角、描边；全透明：图标自带外形，不套框。 */
    static boolean fullBleed(int[] cornerAlpha) {
        if (cornerAlpha == null) return false;
        for (int a : cornerAlpha) if (a >= OPAQUE) return true;
        return false;
    }

    /**
     * 图自己靠边有没有一圈深色（自带边框，或者整块深色底）：四条边各从中点往里看边长的 10%，都碰到深色就算有。
     * 有的话只裁圆角、不再描边（再描一圈就成了双线框）。px 是 size×size 的 ARGB。
     */
    static boolean ownEdge(int[] px, int size) {
        if (px == null || size < 10 || px.length < size * size) return false;
        int n = Math.max(2, size / 10), m = size / 2, e = size - 1;
        boolean l = false, r = false, t = false, b = false;
        for (int i = 0; i < n; i++) {
            l |= dark(px[m * size + i]);
            r |= dark(px[m * size + e - i]);
            t |= dark(px[i * size + m]);
            b |= dark(px[(e - i) * size + m]);
        }
        return l && r && t && b;
    }

    private static boolean dark(int argb) {
        int a = argb >>> 24, lum = (((argb >> 16) & 255) * 3 + ((argb >> 8) & 255) * 6 + (argb & 255)) / 10;
        return a >= OPAQUE && lum < 128;
    }

    /** 把图标画成 size 见方的一张图；后台线程可以调。 */
    static Drawable tile(Context c, Drawable src, int size, int stroke) {
        if (src == null || size <= 0) return src;
        try {
            Bitmap raw = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas rc = new Canvas(raw);
            Drawable d = src.getConstantState() != null ? src.getConstantState().newDrawable().mutate() : src;
            d.setBounds(0, 0, size, size);
            d.draw(rc);
            int e = size - 1;
            int[] al = { Color.alpha(raw.getPixel(0, 0)), Color.alpha(raw.getPixel(e, 0)), Color.alpha(raw.getPixel(0, e)), Color.alpha(raw.getPixel(e, e)) };
            if (!fullBleed(al)) return new BitmapDrawable(c.getResources(), raw);
            int[] px = new int[size * size];
            raw.getPixels(px, 0, size, 0, 0, size, size);
            boolean edge = ownEdge(px, size);
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas oc = new Canvas(out);
            float half = edge ? 0 : stroke / 2f, rad = radius(size);
            RectF rf = new RectF(half, half, size - half, size - half);
            Path clip = new Path();
            clip.addRoundRect(rf, rad, rad, Path.Direction.CW);
            oc.save();
            oc.clipPath(clip);
            oc.drawBitmap(raw, 0, 0, null);
            oc.restore();
            raw.recycle();
            if (edge) return new BitmapDrawable(c.getResources(), out);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(stroke);
            p.setColor(Color.BLACK);
            oc.drawRoundRect(rf, rad, rad, p);
            return new BitmapDrawable(c.getResources(), out);
        } catch (Throwable t) { return src; }
    }

    /** 没有图标、只写首字的格子用的框：同一个圆角。 */
    static Drawable letterBox(int size, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.WHITE);
        g.setStroke(stroke, Color.BLACK);
        g.setCornerRadius(radius(size));
        return g;
    }
}
