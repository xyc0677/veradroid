package com.veradroid.home;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;

import java.io.File;
import java.util.List;

/**
 * 漫画包的页（CBZ / 仅存储的 CBR）：每次从包里读出那张图的字节，只解要显示的那一块（BitmapRegionDecoder），
 * 按要显示的大小用 inSampleSize 缩着解——一张 4000 像素的扫描图不会整张按原大解进内存（512 MB 机型会 OOM）。
 */
final class ComicPages implements PageImages {
    /** 一张图最大 40 MB（再大的多半不是漫画页）。 */
    private static final int MAX_IMAGE = 40 << 20;
    private final ComicBook.Archive arc;
    private final List<String> pages;
    private final float[][] sizes;
    private final ComicBook.Info info;
    private final boolean colorScreen;

    ComicPages(File f) throws Exception { this(f, false); }

    ComicPages(File f, boolean colorScreen) throws Exception {
        this.colorScreen = colorScreen;
        arc = ComicBook.open(f);
        pages = ComicBook.pages(arc.names());
        if (pages.isEmpty()) { arc.close(); throw new ComicBook.Unsupported("这个漫画包里没有图片"); }
        sizes = new float[pages.size()][];
        info = ComicBook.info(arc);
    }

    @Override public int count() { return pages.size(); }

    @Override public float[] size(int index) throws Exception {
        float[] s = sizes[index];
        if (s != null) return s;
        byte[] d = arc.read(pages.get(index), MAX_IMAGE);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(d, 0, d.length, o);
        s = new float[] { Math.max(1, o.outWidth), Math.max(1, o.outHeight) };
        sizes[index] = s;
        return s;
    }

    @Override public Bitmap render(int index, float[] rect, int outW, int outH) throws Exception {
        byte[] d = arc.read(pages.get(index), MAX_IMAGE);
        BitmapFactory.Options b = new BitmapFactory.Options();
        b.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(d, 0, d.length, b);
        int iw = Math.max(1, b.outWidth), ih = Math.max(1, b.outHeight);
        sizes[index] = new float[] { iw, ih };
        Rect src = new Rect(Math.round(rect[0] * iw), Math.round(rect[1] * ih), Math.round(rect[2] * iw), Math.round(rect[3] * ih));
        if (src.width() < 1 || src.height() < 1) src.set(0, 0, iw, ih);
        int sample = ImagePager.sampleSize(src.width(), src.height(), outW, outH);
        Bitmap part = null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = colorScreen ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;   // 彩屏保真全彩与透明通道；黑白屏省一半内存
        try {
            BitmapRegionDecoder rd = BitmapRegionDecoder.newInstance(d, 0, d.length, false);
            try { part = rd.decodeRegion(src, o); } finally { rd.recycle(); }
        } catch (Exception e) {
            part = null;   // GIF / BMP 之类不支持区域解码：整张缩着解，再裁
        }
        Rect from;
        if (part == null) {
            o.inSampleSize = ImagePager.sampleSize(iw, ih, Math.max(1, outW * iw / Math.max(1, src.width())), Math.max(1, outH * ih / Math.max(1, src.height())));
            part = BitmapFactory.decodeByteArray(d, 0, d.length, o);
            if (part == null) throw new java.io.IOException("图片解不开：" + pages.get(index));
            float sx = part.getWidth() / (float) iw, sy = part.getHeight() / (float) ih;
            from = new Rect(Math.round(src.left * sx), Math.round(src.top * sy), Math.round(src.right * sx), Math.round(src.bottom * sy));
        } else {
            from = new Rect(0, 0, part.getWidth(), part.getHeight());
        }
        d = null;
        try {
            Bitmap out = Bitmap.createBitmap(Math.max(1, outW), Math.max(1, outH), Bitmap.Config.ARGB_8888);
            out.eraseColor(Color.WHITE);
            Canvas c = new Canvas(out);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(part, from, new RectF(0, 0, outW, outH), p);
            return out;
        } finally { part.recycle(); }
    }

    @Override public String title() { return info.displayTitle(); }
    @Override public int direction() { return info.dir; }

    @Override public void close() {
        try { arc.close(); } catch (Throwable ignored) { }
    }
}
