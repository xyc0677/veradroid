package com.veradroid.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * 长按桌面上的格子 → 更换图标：一组墨水屏风格的黑白线条图标（Icons 里画的，24 个），或者从图片选（裁成正方形、转灰度），
 * 或者恢复默认。存在 Theme 的 icons/&lt;键&gt;.png：第三方应用的键是包名，桌面自带的固定格子（软件商店、统计）是 vd.tile.store / vd.tile.stats。
 * 经典桌面和方块桌面都按同一个文件画，换一次两边都生效。
 */
final class IconPick {
    private IconPick() { }

    static final Icons.Kind[] KINDS = {
        Icons.Kind.BOOK, Icons.Kind.SHELF, Icons.Kind.STORE, Icons.Kind.CHART, Icons.Kind.PIE, Icons.Kind.CALENDAR,
        Icons.Kind.STAR, Icons.Kind.HEART, Icons.Kind.CLOUD, Icons.Kind.DOWNLOAD, Icons.Kind.GEAR, Icons.Kind.FOLDER,
        Icons.Kind.CAMERA, Icons.Kind.MUSIC, Icons.Kind.MAP, Icons.Kind.BULB, Icons.Kind.COFFEE, Icons.Kind.MOON,
        Icons.Kind.SUN_L, Icons.Kind.PEN, Icons.Kind.DICT, Icons.Kind.GLOBE, Icons.Kind.ALARM, Icons.Kind.GIFT,
    };
    static final String[] NAMES = {
        "书", "书架", "商店", "统计", "图表", "日历", "星", "心", "云", "下载", "设置", "文件夹",
        "相机", "音乐", "地图", "灯泡", "咖啡", "月亮", "太阳", "笔", "字典", "地球", "闹钟", "礼物",
    };

    static final String TILE_STORE = "vd.tile.store", TILE_STATS = "vd.tile.stats";

    interface Changed { void changed(); }

    /** 更换图标的菜单。canDefault：有“恢复默认”可选时才列出来。 */
    static void menu(final HomeActivity a, final String key, final String label, final Changed cb) {
        final java.util.List<String> items = new java.util.ArrayList<String>();
        final java.util.List<Runnable> acts = new java.util.ArrayList<Runnable>();
        items.add("内置图标…"); acts.add(new Runnable() { @Override public void run() { builtin(a, key, label, cb); } });
        items.add("从图片选…"); acts.add(new Runnable() { @Override public void run() {
            a.pickImageFor(L.f("给“{0}”选一张图标", label), new HomeActivity.PickFile() {
                @Override public void picked(final File f) {
                    new Thread(new Runnable() { @Override public void run() {
                        final String err = Theme.setIcon(key, f);
                        a.runOnUiThread(new Runnable() { @Override public void run() {
                            if (a.isFinishing()) return;
                            if (err != null) VeraToast.show(a, err); else done(cb);
                        } });
                    } }, "icon-set").start();
                }
            });
        } });
        if (Theme.hasOwnIcon(key)) {
            items.add("恢复默认图标"); acts.add(new Runnable() { @Override public void run() { Theme.clearIcon(key); done(cb); } });
        }
        new VeraDialog.Builder(a).title(L.f("更换图标：{0}", label)).items(items.toArray(new String[0]), new VeraDialog.OnPick() {
            @Override public void onPick(int which) { acts.get(which).run(); }
        }).negative("取消", null).show();
    }

    /** 固定格子的图标换过几次：方块桌面拿它进页面签名，换了就重搭应用页。 */
    static int tileVer;

    private static void done(Changed cb) {
        CACHE.clear();
        tileVer++;
        if (cb != null) cb.changed();
    }

    /** 一页 6 列 × 4 行，点一个就换上。 */
    private static void builtin(final HomeActivity a, final String key, String label, final Changed cb) {
        int d = Ui.dp(a, 1);
        LinearLayout grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        final android.app.Dialog[] dlg = new android.app.Dialog[1];
        final int cols = 6;
        LinearLayout row = null;
        for (int i = 0; i < KINDS.length; i++) {
            if (i % cols == 0) {
                row = new LinearLayout(a);
                row.setOrientation(LinearLayout.HORIZONTAL);
                grid.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            }
            final Icons.Kind k = KINDS[i];
            LinearLayout cell = new LinearLayout(a);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(d * 2, d * 8, d * 2, d * 6);
            FrameLayout box = new FrameLayout(a);
            box.setBackground(new Blocks.Frame(a, Blocks.hairline(a), false));
            box.addView(new Icons.IconView(a, k), new FrameLayout.LayoutParams(d * 26, d * 26, Gravity.CENTER));
            cell.addView(box, new LinearLayout.LayoutParams(d * 44, d * 44));
            TextView t = Ui.text(a, NAMES[i], 12, false);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, d * 4, 0, 0);
            cell.addView(t);
            cell.setClickable(true);
            Ui.fast(cell);
            cell.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                Bitmap bm = render(k, 256);
                String err = Theme.saveIcon(key, bm);
                bm.recycle();
                if (dlg[0] != null) try { dlg[0].dismiss(); } catch (Throwable ignored) { }
                if (err != null) VeraToast.show(a, err); else done(cb);
            } });
            row.addView(cell, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        }
        dlg[0] = new VeraDialog.Builder(a).title(L.f("选一个图标：{0}", label)).view(grid).negative("取消", null).show();
    }

    /**
     * 内置图标画成一张 size 见方的 PNG：透明底，细线圆角方框里一个线条图标（和桌面自带格子同一个样子）。
     * 线宽按 256 像素重新定：直接放大 24 格的图，线会粗得发糊。
     */
    static Bitmap render(Icons.Kind k, int size) { return render(k, size, Math.max(2f, size / 64f)); }

    static Bitmap render(Icons.Kind k, int size, float sw) {
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        float r = size * 0.2f;
        android.graphics.RectF box = new android.graphics.RectF(sw / 2, sw / 2, size - sw / 2, size - sw / 2);
        c.drawRoundRect(box, r, r, p);
        p.setStyle(android.graphics.Paint.Style.STROKE);
        p.setStrokeWidth(sw);
        p.setColor(Color.BLACK);
        c.drawRoundRect(box, r, r, p);
        int g = Math.round(size * 0.5f);
        c.save();
        c.translate((size - g) / 2f, (size - g) / 2f);
        Icons.draw(c, k, g, Color.BLACK);
        c.restore();
        return out;
    }

    // ------------------------------------------------------------------ 固定格子

    private static final Map<String, Bitmap> CACHE = new HashMap<String, Bitmap>();
    private static long cacheVer;

    /**
     * 固定格子换过的图标（解一次留在内存里，Theme 变了就重解）；没换过返回 null。
     * 图标文件可能是用户自己放进主题目录的大图：先只读尺寸，再按格子边长 px 采样解码（同封面的做法），不整张解。
     */
    static Bitmap tileBitmap(String key, int px) {
        long v = Theme.version();
        if (v != cacheVer) { CACHE.clear(); cacheVer = v; }
        String ck = key + "@" + px;
        if (CACHE.containsKey(ck)) return CACHE.get(ck);
        Bitmap bm = null;
        File f = Theme.iconFile(key);
        if (f != null) {
            try {
                BitmapFactory.Options b = new BitmapFactory.Options();
                b.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), b);
                if (b.outWidth > 0 && b.outHeight > 0) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inSampleSize = CoverPick.sampleSize(b.outWidth, b.outHeight, px, px);
                    bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                }
            } catch (Throwable ignored) { }
        }
        CACHE.put(ck, bm);
        return bm;
    }

    /**
     * 桌面自带格子的图标：换过就是那张图（铺满方块），没换过是细线圆角方块里的线条图标 def。
     * boxPx 方块边长，glyphPx 里面线条图标的大小。
     */
    static View tileIcon(Context c, String key, Icons.Kind def, int glyphPx) {
        Bitmap bm = tileBitmap(key, glyphPx * 5 / 2);   // 格子边长约是线条图标的 2.5 倍
        if (bm != null) {
            ImageView iv = new ImageView(c);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageBitmap(bm);
            return iv;
        }
        FrameLayout box = new FrameLayout(c);
        box.setBackground(new Blocks.Frame(c, Blocks.hairline(c), false));
        box.addView(new Icons.IconView(c, def), new FrameLayout.LayoutParams(glyphPx, glyphPx, Gravity.CENTER));
        return box;
    }
}
