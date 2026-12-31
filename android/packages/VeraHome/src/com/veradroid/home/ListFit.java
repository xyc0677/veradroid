package com.veradroid.home;

/**
 * 一页固定行数的列表：给定可用高度和设计行高，算一页放几行、每行实际多高，让这一页刚好铺满。
 *
 * 以前按设计行高整除，余下的空在页底：PW6 的“文件”页一页 6 行、底下空 135 像素（差 11 像素放不下第 7 行），
 * 7 本书的第 7 本一个人在第 2 页。现在差一点就能多放一行时把每行压矮一点（最多 4%）多放一行，否则把余量摊进每一行
 * （最多加高 18%，再多就留白）。只有整数运算，没有 Android 类。
 */
final class ListFit {
    private ListFit() { }

    /** 返回 { 每页行数, 每行高度 }；minRows = 至少几行。 */
    static int[] fit(int avail, int rowH, int minRows) {
        if (rowH <= 0) return new int[] { Math.max(1, minRows), 1 };
        int n = Math.max(minRows, avail / rowH);
        if (avail <= 0) return new int[] { n, rowH };
        if ((n + 1) * rowH * 96 <= avail * 100) n++;                 // 每行压到 96% 就能多放一行
        int h = avail / n;
        if (h > rowH * 118 / 100) h = rowH * 118 / 100;
        if (h < rowH * 96 / 100) h = rowH;                           // minRows 顶上来的（放不下）：按设计行高，照旧
        return new int[] { n, h };
    }
}
