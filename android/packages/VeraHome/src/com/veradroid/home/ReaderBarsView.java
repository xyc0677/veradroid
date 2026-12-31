package com.veradroid.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.style.ReplacementSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/**
 * 阅读页的一条页眉或页脚（批 C）：左 / 中 / 右三格字（三个单行 TextView，和升级前页脚同一种字）+ 可选的细进度条（带章节刻度）+ 分隔线。
 * 只在 ReaderActivity 翻页时 {@link #setTexts} / {@link #setProgress}，字和进度都没变就不 invalidate——停在一页时不刷屏。
 * 怎么分宽度、怎么让正文让位在 {@link ReaderBars}（纯 Java，有测试）。
 */
final class ReaderBarsView extends ViewGroup {
    final boolean top;
    private final TextView[] cells = new TextView[3];
    private final String[] shown = { "", "", "" };
    private ReaderBars.Scheme scheme = ReaderBars.preset(ReaderBars.DEFAULT);
    private String cfgKey = "";
    private int margin, inset;
    private float frac = -1;
    private float[] ticks = new float[0];
    private final Paint line = new Paint();
    private final float dp;

    ReaderBarsView(Context c, boolean top) {
        super(c);
        this.top = top;
        dp = c.getResources().getDisplayMetrics().density;
        setWillNotDraw(false);
        setClickable(false);
        line.setAntiAlias(false);
        for (int i = 0; i < 3; i++) {
            TextView t = Ui.text(c, "", 12, false);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setGravity(i == 0 ? Gravity.START : i == 1 ? Gravity.CENTER_HORIZONTAL : Gravity.END);
            cells[i] = t;
            addView(t);
        }
    }

    private int dp(float v) { return Math.round(v * dp); }

    /** 方案、左右边距（和正文一样）、离屏幕边多远（页眉：顶；页脚：底，升级前是 dp(6)）。 */
    void configure(ReaderBars.Scheme s, int marginPx, int insetPx) {
        String k = ReaderBars.serialize(s) + "|" + marginPx + "|" + insetPx;
        if (k.equals(cfgKey)) return;
        cfgKey = k;
        scheme = s;
        margin = marginPx;
        inset = insetPx;
        int color = s.gray == ReaderBars.GRAY_MID ? 0xFF808080 : s.gray == ReaderBars.GRAY_DARK ? 0xFF4A4A4A : Color.BLACK;
        for (int i = 0; i < 3; i++) {
            TextView t = cells[i];
            // 12 号不加粗 = 升级前页脚的 TextView（Ui.text(…, 12, false)）：同一个字体、同一个字号
            Fonts.apply(t, s.bold);
            t.setTextSize(Ui.textSp(12) * Ui.uiScale(getContext()) * s.size / 12f);
            t.setTextColor(color);
        }
        line.setColor(color);
        th = 0;
        requestLayout();   // 换方案时才调（很少）：哪条显示、字号、进度条位置都可能变
        invalidate();
    }

    ReaderBars.Scheme scheme() { return scheme; }

    /** 一行字多高（像素）：分页时算正文让出多少用。 */
    private int th;
    int textHeight() {
        if (th > 0) return th;
        TextView t = cells[0];
        t.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        th = t.getMeasuredHeight();
        return th;
    }

    int progH() { return dp(7); }
    int sepH() { return dp(5); }

    private boolean barShows() { return top ? scheme.head.shows() : scheme.foot.shows(); }
    private boolean progHere() { return top ? scheme.progAtHead() : scheme.progAtFoot(); }

    /** 三格的字。和上次一样就什么也不做。 */
    void setTexts(String l, String c, String r) {
        String[] v = { l == null ? "" : l, c == null ? "" : c, r == null ? "" : r };
        boolean changed = false;
        for (int i = 0; i < 3; i++) {
            if (v[i].equals(shown[i])) continue;
            shown[i] = v[i];
            cells[i].setText(spanned(v[i]));
            changed = true;
        }
        if (changed) requestLayout();
    }

    String text(int i) { return shown[i]; }

    void setProgress(float f, float[] t) {
        if (t == null) t = new float[0];
        if (Math.abs(f - frac) < 1e-4f && java.util.Arrays.equals(t, ticks)) return;
        frac = f; ticks = t;
        if (progHere()) invalidate();
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int th = textHeight();
        int h = inset + (barShows() ? th : 0) + (progHere() ? progH() : 0) + (scheme.sep ? sepH() : 0);
        for (TextView t : cells) t.measure(MeasureSpec.makeMeasureSpec(Math.max(0, w), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(th, MeasureSpec.EXACTLY));
        setMeasuredDimension(w, h);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int W = (r - l) - 2 * margin, H = b - t;
        if (!barShows() || W <= 0) { for (TextView c : cells) c.layout(0, 0, 0, 0); return; }
        float[] nat = new float[3];
        for (int i = 0; i < 3; i++) {
            CharSequence s = cells[i].getText();
            nat[i] = s.length() == 0 ? 0 : (float) Math.ceil(android.text.Layout.getDesiredWidth(s, cells[i].getPaint()));
        }
        float[] a = ReaderBars.alloc(W, dp(8), nat[0], nat[1], nat[2]);
        int th = textHeight();
        int y = top ? inset : H - inset - th;
        int[] x = { margin, margin + Math.round((W - a[1]) / 2f), margin + W - Math.round(a[2]) };
        for (int i = 0; i < 3; i++) {
            int cw = Math.round(a[i]);
            if (cw <= 0) { cells[i].layout(0, 0, 0, 0); continue; }
            cells[i].measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(th, MeasureSpec.EXACTLY));
            cells[i].layout(x[i], y, x[i] + cw, y + th);
        }
    }

    @Override protected void onDraw(Canvas c) {
        if (!ReaderPerf.active()) { drawBars(c); return; }
        long t0 = android.os.SystemClock.uptimeMillis();
        drawBars(c);
        ReaderPerf.part("bars", android.os.SystemClock.uptimeMillis() - t0);
    }

    private void drawBars(Canvas c) {
        int W = getWidth() - 2 * margin, H = getHeight();
        if (W <= 0) return;
        int th = barShows() ? textHeight() : 0;
        // 从靠屏幕边往正文方向：字、进度条、分隔线
        int edge = top ? inset + th : H - inset - th;
        int dir = top ? 1 : -1;
        if (progHere()) {
            int mid = edge + dir * dp(3.5f);
            line.setStrokeWidth(0);
            int fg = line.getColor();
            // 纯黑白模式用 1px 实黑底轨 + 粗黑进度条（零灰阶抖动，对标 KOReader 低残影细进度条）
            int track = scheme.gray == ReaderBars.GRAY_BLACK ? Color.BLACK : 0xFF808080;
            line.setColor(track);
            c.drawRect(margin, mid, margin + W, mid + 1, line);
            line.setColor(fg);
            int fillW = frac >= 0 ? Math.round(W * frac) : 0;
            int barTop = mid - dp(1), barBot = mid + dp(1) + 1;
            if (frac >= 0 && fillW > 0) c.drawRect(margin, barTop, margin + fillW, barBot, line);
            if (scheme.prog == ReaderBars.PROG_BOOK && scheme.ticks) {
                int tw = Math.max(1, dp(0.7f));
                int tkTop = mid - dp(2.5f), tkBot = mid + dp(2.5f) + 1;
                for (float f : ticks) {
                    int tx = margin + Math.round(W * f);
                    c.drawRect(tx, tkTop, tx + tw, tkBot, line);
                    // 已读区内的章节刻度中间留 1px 白口，纯黑白墨水屏上依然清晰可辨
                    if (frac >= 0 && tx > margin && tx + tw < margin + fillW) {
                        line.setColor(Color.WHITE);
                        c.drawRect(tx, barTop, tx + tw, barBot, line);
                        line.setColor(fg);
                    }
                }
            }
            edge += dir * progH();
        }
        if (scheme.sep) {
            int ly = edge + dir * dp(3);
            c.drawRect(margin, ly, margin + W, ly + Math.max(1, dp(0.6f)), line);
        }
    }

    /** 电量图标记号换成小电池。 */
    private CharSequence spanned(String s) {
        int a = s.indexOf(ReaderBars.ICON_A);
        if (a < 0) return s;
        SpannableString sp = new SpannableString(s);
        while (a >= 0) {
            int e = s.indexOf(ReaderBars.ICON_B, a);
            if (e < 0) break;
            String v = s.substring(a + 1, e);
            boolean chg = v.endsWith("+");
            int pct;
            try { pct = Integer.parseInt(chg ? v.substring(0, v.length() - 1) : v); } catch (NumberFormatException x) { pct = 0; }
            sp.setSpan(new Battery(pct, chg), a, e + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            a = s.indexOf(ReaderBars.ICON_A, e);
        }
        return sp;
    }

    /** 电池图标：外框 + 正极头 + 按电量填黑；充电时框里画个“+”留白。宽约 1.7 个字高，关抗锯齿避免墨水屏灰边。 */
    static final class Battery extends ReplacementSpan {
        final int pct; final boolean charging;
        private final Paint q = new Paint();
        private final RectF box = new RectF();
        Battery(int pct, boolean charging) {
            this.pct = Math.max(0, Math.min(100, pct));
            this.charging = charging;
            q.setAntiAlias(false);
        }
        @Override public int getSize(Paint p, CharSequence t, int s, int e, Paint.FontMetricsInt fm) {
            if (fm != null) { Paint.FontMetricsInt f = p.getFontMetricsInt(); fm.ascent = f.ascent; fm.descent = f.descent; fm.top = f.top; fm.bottom = f.bottom; }
            return Math.round(p.getTextSize() * 1.6f);
        }
        @Override public void draw(Canvas c, CharSequence t, int s, int e, float x, int top, int y, int bottom, Paint p) {
            float h = p.getTextSize() * 0.62f, w = p.getTextSize() * 1.3f, sw = Math.max(1f, Math.round(p.getTextSize() / 14f));
            float y0 = Math.round(y - h - p.getTextSize() * 0.04f);
            q.setColor(p.getColor());
            q.setStyle(Paint.Style.STROKE);
            q.setStrokeWidth(sw);
            box.set(x + sw / 2, y0, x + w, y0 + h);
            c.drawRect(box, q);
            q.setStyle(Paint.Style.FILL);
            c.drawRect(x + w, y0 + h * 0.3f, x + w + sw * 2, y0 + h * 0.7f, q);
            float in = sw * 2;
            float fw = (w - sw / 2 - 2 * in) * pct / 100f;
            if (fw > 0) c.drawRect(box.left + in, y0 + in, box.left + in + fw, y0 + h - in, q);
            if (charging) {
                q.setColor(Color.WHITE);
                float cx = box.centerX(), cy = box.centerY(), r = h * 0.28f;
                c.drawRect(cx - r, cy - sw * 0.8f, cx + r, cy + sw * 0.8f, q);
                c.drawRect(cx - sw * 0.8f, cy - r, cx + sw * 0.8f, cy + r, q);
            }
        }
    }
}
