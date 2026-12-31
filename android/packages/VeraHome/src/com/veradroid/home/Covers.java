package com.veradroid.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Map;

/**
 * 用户自己换的书封面（长按书 → 更换封面；传书网页的文件管理里“上传封面”）。
 *
 *   /data/media/0/.vdhome/state/covers-own/&lt;随机名&gt;.png     缩好（书库封面尺寸）、转成灰度的封面
 *   偏好 coverown：书的完整路径 → 上面的文件名
 *
 * 和书库索引、阅读进度放在同一个 .vdhome/state 下（Store），不在 cache 里：清缓存、重新扫描书库都不会丢。
 * 书改名 / 移动时跟着走（BlocksFiles.migrateReaderPrefs / migrateReaderPrefsDir 调 move / moveDir），删书时一起删。
 * Lib.coverFile 先看这里，所以内存缓存、预取、生成都不用另外分支。
 */
final class Covers {
    private Covers() { }

    private static final String PREFS = "coverown";
    private static final Handler ui = new Handler(Looper.getMainLooper());

    interface Done { void done(String err); }

    private static SharedPreferences p(Context c) { return Store.prefs(c, PREFS); }
    private static File dir() { File d = Store.data("covers-own"); d.mkdirs(); return d; }

    static boolean has(Context c, String path) {
        return path != null && p(c).getString(path, null) != null;
    }

    /** 这本书自己换的封面文件；没有返回 null。不 stat（主线程上每格都要调）：文件丢了解码失败就当没有图。 */
    static File file(Context c, String path) {
        String n = path == null ? null : p(c).getString(path, null);
        return n == null ? null : new File(dir(), n);
    }

    /** 从图片文件换封面（后台解码、居中裁切成书库封面的比例、转灰度、存 PNG）。done 在主线程回调，err == null 表示成功。 */
    static void setFromFile(final Context c, final String path, final File img, final Done done) {
        run(c, path, new Src() { @Override public Bitmap get(int w, int h) {
            Bitmap b = Theme.decodeAtLeast(img, Math.max(w, h));
            return b == null ? null : Books.fit(b, w, h);
        } }, "这张图打不开", done);
    }

    /** 网页上传的图片字节。 */
    static void setFromBytes(final Context c, final String path, final byte[] data, final Done done) {
        run(c, path, new Src() { @Override public Bitmap get(int w, int h) { return Books.fromBytes(data, w, h); } }, "这不是能打开的图片（jpg / png / webp）", done);
    }

    /** 用书里第一张插图（EPUB / FB2）。 */
    static void setFromIllustration(final Context c, final Lib.Book b, final Done done) {
        run(c, b.path, new Src() { @Override public Bitmap get(int w, int h) { return Books.fromBytes(CoverPick.firstIllustration(b.file), w, h); } },
            "书里没有找到插图", done);
    }

    /** 恢复默认（书里自带的封面，或者文字封面）。 */
    static void clear(Context c, String path) {
        File f = file(c, path);
        if (f == null) return;
        p(c).edit().remove(path).apply();
        f.delete();
        Lib.coverChanged(c, path);
    }

    /** 书删掉了：封面一起删（不通知书库，Lib.delete 自己会重画）。 */
    static void forget(Context c, String path) {
        File f = file(c, path);
        if (f == null) return;
        p(c).edit().remove(path).apply();
        f.delete();
    }

    /** 书改名 / 移动：封面跟着新路径。 */
    static void move(Context c, String from, String to) {
        if (from == null || to == null || from.equals(to)) return;
        SharedPreferences sp = p(c);
        String n = sp.getString(from, null);
        if (n == null) return;
        sp.edit().remove(from).putString(to, n).apply();
    }

    /** 整个文件夹改名 / 移动：前缀相同的都换成新前缀。 */
    static void moveDir(Context c, String fromDir, String toDir) {
        if (fromDir == null || toDir == null) return;
        String a = fromDir.endsWith("/") ? fromDir : fromDir + "/", b = toDir.endsWith("/") ? toDir : toDir + "/";
        if (a.equals(b)) return;
        SharedPreferences sp = p(c);
        SharedPreferences.Editor e = null;
        for (Map.Entry<String, ?> en : new ArrayList<Map.Entry<String, ?>>(sp.getAll().entrySet())) {
            String k = en.getKey();
            if (!k.startsWith(a) || !(en.getValue() instanceof String)) continue;
            if (e == null) e = sp.edit();
            e.remove(k).putString(b + k.substring(a.length()), (String) en.getValue());
        }
        if (e != null) e.apply();
    }

    // ------------------------------------------------------------------

    private interface Src { Bitmap get(int w, int h); }

    private static void run(final Context c0, final String path, final Src src, final String failMsg, final Done done) {
        final Context c = c0.getApplicationContext();
        final int w = Lib.coverW(c), h = Lib.coverH(c);
        new Thread(new Runnable() { @Override public void run() {
            String err = null, name = null;
            Bitmap bm = null, gray = null;
            try {
                bm = src.get(w, h);
                if (bm == null) err = failMsg;
                else {
                    gray = grayscale(bm);
                    name = Long.toHexString(System.currentTimeMillis()) + "-" + Integer.toHexString(path.hashCode()) + ".png";
                    File d = dir(), out = new File(d, name), tmp = new File(d, "." + name + ".tmp");
                    FileOutputStream o = new FileOutputStream(tmp);
                    try { gray.compress(Bitmap.CompressFormat.PNG, 100, o); } finally { o.close(); }
                    if (!tmp.renameTo(out)) { tmp.delete(); err = "保存失败"; name = null; }
                }
            } catch (Throwable t) {
                err = "保存失败：" + t.getMessage();
            } finally {
                if (bm != null && bm != gray) bm.recycle();
                if (gray != null) gray.recycle();
            }
            final String fe = err, fn = name;
            ui.post(new Runnable() { @Override public void run() {
                if (fn != null) {
                    File old = file(c, path);
                    p(c).edit().putString(path, fn).apply();
                    if (old != null && !old.getName().equals(fn)) old.delete();
                    Lib.coverChanged(c, path);
                }
                if (done != null) done.done(fe);
            } });
        } }, "cover-set").start();
    }

    /** 转灰度（墨水屏只有灰度；彩色图直接显示时颜色深浅和看到的不一样，先转好，预览和实际一致）。 */
    static Bitmap grayscale(Bitmap src) {
        Bitmap out = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        cv.drawColor(Color.WHITE);
        ColorMatrix m = new ColorMatrix();
        m.setSaturation(0);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setColorFilter(new ColorMatrixColorFilter(m));
        cv.drawBitmap(src, 0, 0, p);
        return out;
    }

    /** 测试 / 预览用：直接解出这本书自己换的封面。 */
    static Bitmap decode(Context c, String path) {
        File f = file(c, path);
        if (f == null || !f.isFile()) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
    }
}
