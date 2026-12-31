package com.veradroid.home;

import android.graphics.Bitmap;

import java.io.File;

/**
 * 图片页的来源（批 D2）：PDF（PdfPages，系统 PdfRenderer）和漫画包（ComicPages，CBZ / 仅存储的 CBR）。
 * 阅读页只认这个接口：页数、页面宽高、把页面里的一块矩形画成指定大小的位图。
 * 所有方法都在同一条后台线程上调（PdfRenderer 同时只能开一页）。
 */
interface PageImages {
    int count();

    /** 页面原始宽高（PDF 是点，图片是像素；只用比例）。 */
    float[] size(int index) throws Exception;

    /** 把页面里的矩形 rect（页面比例 {左, 上, 右, 下}）画成 outW × outH 的 ARGB 位图（白底）。 */
    Bitmap render(int index, float[] rect, int outW, int outH) throws Exception;

    /** 书名（漫画包的 ComicInfo；PDF 没有，返回空）。 */
    String title();

    /** 默认阅读方向：0 没说、1 左开、2 右开。 */
    int direction();

    void close();

    final class Open {
        private Open() { }

        static PageImages open(File f) throws Exception { return open(f, false); }

        static PageImages open(File f, boolean colorScreen) throws Exception {
            String n = f.getName().toLowerCase(java.util.Locale.US);
            if (ComicBook.isComic(n)) return new ComicPages(f, colorScreen);
            return new PdfPages(f);
        }
    }
}
