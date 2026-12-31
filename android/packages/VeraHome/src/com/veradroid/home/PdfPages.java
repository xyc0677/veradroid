package com.veradroid.home;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import java.io.File;

/** PDF 页（系统 PdfRenderer / pdfium）：按矩形渲染 = 用矩阵把那一块放大平移到位图里，不用先画整页再裁。 */
final class PdfPages implements PageImages {
    private final ParcelFileDescriptor pfd;
    private final PdfRenderer pdf;
    private final float[][] sizes;

    PdfPages(File f) throws Exception {
        pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        try { pdf = new PdfRenderer(pfd); }
        catch (Exception e) { pfd.close(); throw e; }
        sizes = new float[pdf.getPageCount()][];
    }

    @Override public int count() { return sizes.length; }

    @Override public float[] size(int index) {
        float[] s = sizes[index];
        if (s != null) return s;
        PdfRenderer.Page p = pdf.openPage(index);
        try { s = new float[] { Math.max(1, p.getWidth()), Math.max(1, p.getHeight()) }; } finally { p.close(); }
        sizes[index] = s;
        return s;
    }

    @Override public Bitmap render(int index, float[] rect, int outW, int outH) {
        PdfRenderer.Page p = pdf.openPage(index);
        try {
            float pw = Math.max(1, p.getWidth()), ph = Math.max(1, p.getHeight());
            if (sizes[index] == null) sizes[index] = new float[] { pw, ph };
            Bitmap bm = Bitmap.createBitmap(Math.max(1, outW), Math.max(1, outH), Bitmap.Config.ARGB_8888);
            bm.eraseColor(Color.WHITE);
            float rw = (rect[2] - rect[0]) * pw, rh = (rect[3] - rect[1]) * ph;
            Matrix m = new Matrix();
            m.postTranslate(-rect[0] * pw, -rect[1] * ph);
            m.postScale(outW / rw, outH / rh);
            p.render(bm, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            return bm;
        } finally { p.close(); }
    }

    @Override public String title() { return ""; }
    @Override public int direction() { return 0; }

    @Override public void close() {
        try { pdf.close(); } catch (Throwable ignored) { }
        try { pfd.close(); } catch (Throwable ignored) { }
    }
}
