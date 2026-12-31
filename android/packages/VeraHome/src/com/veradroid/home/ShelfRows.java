package com.veradroid.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * 书架的三种看法，经典书库（LibraryPage）、方块风格的“全部书”（BlocksHome）、方块“文件 → 最近”（BlocksFiles）共用：
 *   GRID   封面网格（各自原来的画法）
 *   COVERS 封面列表：左边小封面，右边书名、作者、进度条和“读到 37% · 3 天前”
 *   TEXT   纯文字列表：一行书名，一行作者 · 格式，右边进度（一页放得最多，翻得最快）
 * 每个视图各记各的（偏好 home 里 shelf_view_&lt;视图&gt;）。
 */
final class ShelfRows {
    private ShelfRows() { }

    static final int GRID = 0, COVERS = 1, TEXT = 2;
    static final String[] NAMES = { "封面网格", "封面列表", "纯文字列表" };

    static int get(Context c, String view, int def) {
        int v = Store.prefs(c, "home").getInt("shelf_view_" + view, def);
        return v < GRID || v > TEXT ? def : v;
    }

    static void set(Context c, String view, int mode) { Store.prefs(c, "home").edit().putInt("shelf_view_" + view, mode).apply(); }

    static Icons.Kind icon(int mode) { return mode == GRID ? Icons.Kind.GRID : mode == COVERS ? Icons.Kind.LAYOUT : Icons.Kind.LIST; }

    interface Picked { void picked(int mode); }

    /** 选一种看法（noGrid：这个视图没有网格，只给两种）。 */
    static void pick(final HomeActivity a, final String view, int cur, final boolean noGrid, final Picked cb) {
        final String[] items = noGrid ? new String[] { NAMES[COVERS], NAMES[TEXT] } : NAMES;
        new VeraDialog.Builder(a).title("书架显示").items(items, new VeraDialog.OnPick() {
            @Override public void onPick(int which) {
                int m = noGrid ? which + 1 : which;
                set(a, view, m);
                cb.picked(m);
            }
        }).selected(noGrid ? Math.max(0, cur - 1) : cur).negative("取消", null).show();
    }

    /** R39 一摞在列表里的第二行：“系列 · 12 本”（有作者时带上作者）。 */
    static String stackSub(Lib.Book b) {
        return (b.author != null && b.author.length() > 0 ? b.author + " · " : "") + L.f("系列 · {0} 本", String.valueOf(b.vols.size()));
    }

    /** 一摞的进度：“已读 3/12”。 */
    static String stackProgress(Lib.Book b) { return L.f("已读 {0}", b.volsDone + "/" + b.vols.size()); }

    static String progress(Lib.Book b) {
        if (b.isStack()) return stackProgress(b);
        if (b.percent >= 100) return "已读完";
        if (b.percent > 0 || b.lastRead > 1) return b.percent + "%";
        return "未读";
    }

    /** 封面列表的一行：高 rowH，左边 2:3 的小封面。没有封面图的书加进 missing（调用方统一后台生成）。 */
    static LinearLayout coverRow(final HomeActivity a, final Lib.Book b, int rowH, List<Lib.Book> missing) {
        int d = Ui.dp(a, 1);
        LinearLayout line = new LinearLayout(a);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        int th = rowH - d * 14;
        android.graphics.Bitmap bm = Lib.cover(a, b);
        if (bm == null && missing != null && Lib.coverMissing(a, b)) missing.add(b);
        CoverView cv = new CoverView(a, b, bm, false);
        line.addView(cv, new LinearLayout.LayoutParams(th * 2 / 3, th));
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(d * 14, 0, d * 6, 0);
        TextView t = Ui.text(a, b.title, 17, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        Fonts.title(t);
        col.addView(t);
        String au = b.isStack() ? stackSub(b) : b.author != null && b.author.length() > 0 ? b.author : b.ext();
        TextView s = Ui.text(a, au, 14, false);
        s.setSingleLine(true);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        s.setPadding(0, d * 2, 0, 0);
        col.addView(s);
        LinearLayout pr = new LinearLayout(a);
        pr.setGravity(Gravity.CENTER_VERTICAL);
        pr.setPadding(0, d * 8, 0, 0);
        boolean started = b.isStack() ? b.volsDone > 0 : b.percent > 0 && b.percent < 100;
        if (started) {
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, d * 6, 1);
            bp.rightMargin = d * 10;
            pr.addView(new Bar(a, b.percent), bp);
        }
        String when = b.lastRead > 1 && !b.isStack() ? " · " + BlocksCards.ago(b.lastRead) : "";
        TextView pt = Ui.text(a, progress(b) + (b.percent >= 100 ? "" : when), 13, false);
        pt.setSingleLine(true);
        pr.addView(pt, started ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        col.addView(pr, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        line.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        hook(a, line, b);
        return line;
    }

    /** 纯文字列表的一行。 */
    static LinearLayout textRow(final HomeActivity a, final Lib.Book b) {
        int d = Ui.dp(a, 1);
        LinearLayout line = new LinearLayout(a);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(a, b.title, 17, false);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        Fonts.title(t);
        col.addView(t);
        String sub = b.isStack() ? stackSub(b) : (b.author != null && b.author.length() > 0 ? b.author + " · " : "") + b.ext();
        TextView s = Ui.text(a, sub, 13, false);
        s.setSingleLine(true);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(s);
        line.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView p = b.isStack() ? Ui.text(a, b.volsDone + "/" + b.vols.size(), 15, false) : Ui.text(a, b.percent >= 100 ? "读完" : b.percent > 0 || b.lastRead > 1 ? b.percent + "%" : "", 15, b.percent >= 100);
        p.setPadding(d * 10, 0, 0, 0);
        line.addView(p);
        hook(a, line, b);
        return line;
    }

    private static void hook(final HomeActivity a, View v, final Lib.Book b) {
        v.setClickable(true);
        v.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { Lib.open(a, b); } });
        v.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View x) { a.bookMenu(b); return true; } });
    }

    /** 细进度条：一圈黑线，读过的部分涂黑。 */
    static final class Bar extends View {
        private final int pct;
        private final Paint p = new Paint();
        Bar(Context c, int pct) { super(c); this.pct = Math.max(0, Math.min(100, pct)); }
        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            p.setColor(Color.BLACK);
            p.setStyle(Paint.Style.FILL);
            c.drawRect(0, 0, w * pct / 100f, h, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1, h / 5));
            c.drawRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, p);
        }
    }
}
