package com.veradroid.home;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

import java.util.Calendar;
import java.util.Locale;

/**
 * 装饰：桌面（经典 / 方块）和读书票共用的“印刷品”风格。
 *   - 字体：借 Kindle 自带的（/data/media/0/KindleFonts）：英文衬线 Baskerville / Bookerly，中文宋体 STSong；没有就退回系统字体
 *   - MastheadView：首页刊头（报纸报头：大号日期、星期、农历、每日一句、连续阅读印章）
 *   - TodayStub：今日小票（今天读了多久、几页、连续天数、在读的书；锯齿票边、条形码），点开是阅读日票
 * 墨水屏：只用黑、深灰、浅灰、白；整块静态画，没有动画。
 */
final class Deco {
    private Deco() { }

    static Typeface font(Typeface fallback, String... names) {
        for (String n : names) {
            java.io.File f = new java.io.File("/data/media/0/KindleFonts", n);
            if (f.isFile()) try { return Typeface.createFromFile(f); } catch (Throwable ignored) { }
        }
        return fallback;
    }
    private static Typeface display, serif, serifB, song, songB;
    static synchronized Typeface display() { if (display == null) display = font(Typeface.create(Typeface.SERIF, Typeface.BOLD), "Baskerville-Bold.ttf", "BookerlyDisplay-Bold.ttf", "Bookerly-Bold.ttf", "Palatino-Bold.ttf"); return display; }
    static synchronized Typeface serif() { if (serif == null) serif = font(Typeface.create(Typeface.SERIF, Typeface.NORMAL), "Bookerly-Regular.ttf", "Baskerville-Regular.ttf", "Palatino-Regular.ttf"); return serif; }
    static synchronized Typeface serifBold() { if (serifB == null) serifB = font(Typeface.create(Typeface.SERIF, Typeface.BOLD), "Bookerly-Bold.ttf", "Baskerville-Bold.ttf", "Palatino-Bold.ttf"); return serifB; }
    static synchronized Typeface song() { if (song == null) song = font(Typeface.DEFAULT, "STSongMedium.ttf", "STSongTC.ttf"); return song; }
    static synchronized Typeface songBold() { if (songB == null) songB = font(Typeface.DEFAULT_BOLD, "STSongBold.ttf", "STSongMedium.ttf"); return songB; }

    static final int INK = Color.BLACK, DARK = Color.rgb(60, 60, 60), MID = Color.rgb(120, 120, 120), LIGHT = Color.rgb(205, 205, 205);

    static void dots(Canvas cv, Paint p, float x0, float x1, float y, float r, float gap) {
        p.setStyle(Paint.Style.FILL); p.setColor(DARK); p.setPathEffect(null);
        for (float x = x0; x <= x1; x += gap) cv.drawCircle(x, y, r, p);
    }
    /** 报纸式双线：上粗下细。 */
    static void doubleRule(Canvas cv, Paint p, float x0, float x1, float y, float thick) {
        p.setStyle(Paint.Style.FILL); p.setColor(INK); p.setPathEffect(null);
        cv.drawRect(x0, y, x1, y + thick, p);
        cv.drawRect(x0, y + thick * 2.2f, x1, y + thick * 2.6f, p);
    }
    /** 小菱形花饰 ◆，两边短线：—— ◆ —— */
    static void fleuron(Canvas cv, Paint p, float cx, float cy, float s, float arm) {
        p.setStyle(Paint.Style.FILL); p.setColor(INK); p.setPathEffect(null);
        Path d = new Path();
        d.moveTo(cx, cy - s); d.lineTo(cx + s, cy); d.lineTo(cx, cy + s); d.lineTo(cx - s, cy); d.close();
        cv.drawPath(d, p);
        p.setStrokeWidth(Math.max(1, s / 3)); p.setStyle(Paint.Style.STROKE);
        cv.drawLine(cx - s * 2 - arm, cy, cx - s * 2, cy, p);
        cv.drawLine(cx + s * 2, cy, cx + s * 2 + arm, cy, p);
    }

    private static final String[] CN_DOW = { "星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六" };
    private static final String[] EN_DOW = { "SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY" };
    private static final String[] EN_MON = { "JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC" };
    private static final String[] CN_MON = { "一月", "二月", "三月", "四月", "五月", "六月", "七月", "八月", "九月", "十月", "十一月", "十二月" };

    /**
     * 首页刊头：
     *   ════════════════════════ (双线)
     *   11 │ DEC · 十二月 2026        “每日一句……”        (连续)
     *      │ 星期五 · FRIDAY            —— 作者《题》       ( 9 天)
     *      │ 冬月十二
     *   ··························································
     */
    static class MastheadView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.text.TextPaint tp = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
        private String[] poem;
        private int streak;
        private String lunar = "";
        MastheadView(final Context c) {
            super(c);
            try { poem = BlocksCards.poemOfDay(c); } catch (Throwable ignored) { }
            try { streak = Journal.streak(c); } catch (Throwable ignored) { }
            try {   // 农历 + 节气：“农历冬月十二 · 大雪”
                Calendar n = Calendar.getInstance();
                int y = n.get(Calendar.YEAR), m = n.get(Calendar.MONTH) + 1, dd = n.get(Calendar.DAY_OF_MONTH);
                String[] l = Lunar.lunar(y, m, dd);
                String term = Lunar.term(y, m, dd);
                if (l != null) lunar = "农历" + l[0] + l[1] + (term != null ? " · " + term : "");
            } catch (Throwable ignored) { }
            setClickable(true);
            setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
                Intent it = new Intent(c, JournalActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
                c.startActivity(it);
            } });
        }
        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws);
            setMeasuredDimension(w, Ui.dp(getContext(), 132));
        }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
            Calendar cal = Calendar.getInstance();
            doubleRule(cv, p, 0, w, d * 2, d * 2.5f);
            float top = d * 14;
            // 大号日期
            tp.setTypeface(display()); tp.setColor(INK); tp.setTextSize(d * 74);
            String day = String.valueOf(cal.get(Calendar.DAY_OF_MONTH));
            float dayW = tp.measureText(day);
            cv.drawText(day, 0, top + d * 66, tp);
            float x = dayW + d * 14;
            p.setStyle(Paint.Style.FILL); p.setColor(INK);
            cv.drawRect(x, top + d * 8, x + d * 2, top + d * 86, p);
            x += d * 12;
            tp.setTypeface(serifBold()); tp.setTextSize(d * 17);
            cv.drawText(EN_MON[cal.get(Calendar.MONTH)] + " · " + CN_MON[cal.get(Calendar.MONTH)] + " " + cal.get(Calendar.YEAR), x, top + d * 22, tp);
            tp.setTypeface(songBold()); tp.setTextSize(d * 19); tp.setFakeBoldText(true);
            cv.drawText(CN_DOW[cal.get(Calendar.DAY_OF_WEEK) - 1], x, top + d * 50, tp);
            tp.setFakeBoldText(false);
            float cnW = tp.measureText(CN_DOW[0]);
            tp.setTypeface(serif()); tp.setTextSize(d * 13); tp.setColor(DARK);
            cv.drawText("· " + EN_DOW[cal.get(Calendar.DAY_OF_WEEK) - 1], x + cnW + d * 6, top + d * 50, tp);
            tp.setTypeface(song()); tp.setTextSize(d * 15);
            if (lunar != null && lunar.length() > 0) cv.drawText(lunar, x, top + d * 76, tp);
            float leftEnd = x + d * 150;
            // 右边：连续阅读印章（圆形双圈）
            float sr = d * 36, scx = w - sr - d * 2, scy = top + d * 46;
            p.setStyle(Paint.Style.STROKE); p.setColor(INK); p.setStrokeWidth(d * 2);
            cv.drawCircle(scx, scy, sr, p);
            p.setStrokeWidth(d * 1); cv.drawCircle(scx, scy, sr * 0.84f, p);
            tp.setTypeface(Typeface.DEFAULT); tp.setColor(DARK); tp.setTextSize(d * 10); tp.setTextAlign(Paint.Align.CENTER);
            cv.drawText("连续阅读", scx, scy - sr * 0.38f, tp);
            tp.setTypeface(display()); tp.setColor(INK); tp.setTextSize(d * 28);
            cv.drawText(String.valueOf(streak), scx, scy + d * 10, tp);
            tp.setTypeface(Typeface.DEFAULT); tp.setColor(DARK); tp.setTextSize(d * 10);
            cv.drawText("DAYS · 天", scx, scy + sr * 0.62f, tp);
            tp.setTextAlign(Paint.Align.LEFT);
            // 中间：每日一句（宋体）
            float qx0 = Math.max(leftEnd, w * 0.46f), qx1 = scx - sr - d * 14;
            if (poem != null && qx1 - qx0 > d * 80) {
                String line = poem[2] + (poem[3] != null && poem[3].length() > 0 ? "\n" + poem[3] : "");
                tp.setTypeface(song()); tp.setColor(INK); tp.setTextSize(d * 15);
                android.text.StaticLayout l = new android.text.StaticLayout(line, tp, (int) (qx1 - qx0), android.text.Layout.Alignment.ALIGN_NORMAL, 1.2f, 0, false);
                int lines = Math.min(3, l.getLineCount());
                cv.save(); cv.translate(qx0, top + d * 10); cv.clipRect(0, 0, qx1 - qx0, l.getLineBottom(lines - 1)); l.draw(cv); cv.restore();
                tp.setTextSize(d * 12); tp.setColor(DARK); tp.setTextAlign(Paint.Align.RIGHT);
                String by = "—— " + poem[1] + "《" + poem[0] + "》";
                while (by.length() > 6 && tp.measureText(by) > qx1 - qx0) by = by.substring(0, by.length() - 2) + "…";
                cv.drawText(by, qx1, top + d * 10 + l.getLineBottom(lines - 1) + d * 18, tp);
                tp.setTextAlign(Paint.Align.LEFT);
                p.setStyle(Paint.Style.FILL); p.setColor(LIGHT);
                cv.drawRect(qx0 - d * 10, top + d * 8, qx0 - d * 8, top + d * 84, p);
            }
            dots(cv, p, d * 2, w - d * 2, h - d * 6, d * 1.3f, d * 6);
        }
    }

    /**
     * 今日小票：一条横的小票（左右锯齿），左边“今日 TODAY”大字和日期，中间三格（今天读了多久 / 翻了几页 / 连续几天），
     * 右边在读的书和进度，底下细条形码。点它打开阅读日票。
     */
    static class TodayStub extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.text.TextPaint tp = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
        private TicketArt.Day day;
        TodayStub(final Context c) {
            super(c);
            try { day = TicketArt.dayData(c); } catch (Throwable ignored) { }
            setClickable(true);
            setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
                c.startActivity(new Intent(c, JournalActivity.class).putExtra("art", 1).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
            } });
        }
        @Override protected void onMeasure(int ws, int hs) { setMeasuredDimension(MeasureSpec.getSize(ws), Ui.dp(getContext(), 118)); }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
            if (day == null) return;
            // 外形：左右锯齿 + 上下直边，左边 28% 处一道撕口
            Path body = new Path();
            body.addRect(d * 2, d * 2, w - d * 2, h - d * 2, Path.Direction.CW);
            Path cut = new Path();
            float bite = d * 6, step = d * 18;
            for (float y = step / 2; y < h; y += step) { cut.addCircle(d * 2, y, bite, Path.Direction.CW); cut.addCircle(w - d * 2, y, bite, Path.Direction.CW); }
            float split = w * 0.27f;
            cut.addCircle(split, d * 2, d * 9, Path.Direction.CW); cut.addCircle(split, h - d * 2, d * 9, Path.Direction.CW);
            body.op(cut, Path.Op.DIFFERENCE);
            p.setPathEffect(null);
            p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE); cv.drawPath(body, p);
            p.setStyle(Paint.Style.STROKE); p.setColor(INK); p.setStrokeWidth(d * 2); cv.drawPath(body, p);
            p.setStrokeWidth(d * 1.2f); p.setPathEffect(new DashPathEffect(new float[] { d * 4, d * 3 }, 0));
            cv.drawLine(split, d * 14, split, h - d * 14, p); p.setPathEffect(null);
            // 左：TODAY / 今日 / 日期
            tp.setTypeface(Typeface.DEFAULT); tp.setColor(DARK); tp.setTextSize(d * 10);
            cv.drawText("阅读日票 · RECEIPT", d * 18, d * 24, tp);
            tp.setTypeface(display()); tp.setColor(INK); tp.setTextSize(d * 30);
            float ts = d * 30;
            while (ts > d * 14 && tp.measureText("TODAY") > split - d * 30) { ts -= d; tp.setTextSize(ts); }
            cv.drawText("TODAY", d * 16, d * 58, tp);
            tp.setTypeface(serifBold()); tp.setTextSize(d * 13); tp.setColor(DARK);
            cv.drawText(day.date + "  " + day.weekday.replace(" · ", " "), d * 18, d * 80, tp);
            tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setTextSize(d * 15); tp.setColor(INK);
            cv.drawText("状态：" + day.status, d * 18, d * 102, tp);
            // 中：三格
            int streak = 0;
            try { streak = Journal.streak(getContext()); } catch (Throwable ignored) { }
            String[][] cells = { { "READING", "今日时长", TicketArt.shortMin(day.todayMin) }, { "PAGES", "今日翻页", String.valueOf(day.todayPages) }, { "STREAK", "连续天数", String.valueOf(streak) } };
            float cx0 = split + d * 14, colW = (w * 0.66f - cx0) / 3;
            for (int i = 0; i < 3; i++) {
                float x = cx0 + colW * i;
                tp.setTypeface(Typeface.DEFAULT); tp.setTextSize(d * 9.5f); tp.setColor(DARK);
                cv.drawText(cells[i][0], x, d * 26, tp);
                tp.setTextSize(d * 11); cv.drawText(cells[i][1], x, d * 41, tp);
                tp.setTypeface(serifBold()); tp.setTextSize(d * 24); tp.setColor(INK);
                float vs = d * 24;
                while (vs > d * 12 && tp.measureText(cells[i][2]) > colW - d * 8) { vs -= d; tp.setTextSize(vs); }
                cv.drawText(cells[i][2], x, d * 74, tp);
                if (i > 0) { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(d); p.setColor(DARK); cv.drawLine(x - d * 7, d * 16, x - d * 7, d * 80, p); }
            }
            // 右：在读的书 + 进度
            float rx = w * 0.68f, rw = w - d * 18 - rx;
            tp.setTypeface(Typeface.DEFAULT); tp.setTextSize(d * 10); tp.setColor(DARK);
            cv.drawText("在读 READING", rx, d * 26, tp);
            tp.setTypeface(songBold()); tp.setFakeBoldText(true); tp.setTextSize(d * 16); tp.setColor(INK);
            String t = day.title.length() > 0 ? "《" + day.title + "》" : "还没开始";
            while (t.length() > 3 && tp.measureText(t) > rw) t = t.substring(0, t.length() - 2) + (t.endsWith("》") ? "…》" : "…");
            cv.drawText(t, rx, d * 50, tp);
            tp.setFakeBoldText(false);
            if (day.total > 0) {
                float frac = Math.max(0.02f, Math.min(1f, day.at / (float) day.total));
                p.setStyle(Paint.Style.FILL); p.setColor(LIGHT); cv.drawRect(rx, d * 60, rx + rw, d * 66, p);
                p.setColor(INK); cv.drawRect(rx, d * 60, rx + rw * frac, d * 66, p);
                tp.setTypeface(serif()); tp.setTextSize(d * 11); tp.setColor(DARK);
                cv.drawText(day.at + " / " + day.total + " 页 · " + Math.round(frac * 100) + "%", rx, d * 82, tp);
            }
            // 底：细条形码 + 小字
            long seed = 1125899906842597L;
            for (char ch : (day.no + day.title).toCharArray()) seed = 31 * seed + ch;
            java.util.Random rnd = new java.util.Random(seed);
            float bx = split + d * 14, by = h - d * 31, bh = d * 10;
            p.setStyle(Paint.Style.FILL); p.setColor(INK);
            while (bx < w - d * 20) { float bw = d * (1 + rnd.nextInt(3)); cv.drawRect(bx, by, bx + bw, by + bh, p); bx += bw + d * (1 + rnd.nextInt(2)); }
            tp.setTypeface(Typeface.MONOSPACE); tp.setTextSize(d * 9); tp.setColor(DARK);
            cv.drawText("NO." + day.no + " · 点开看完整日票", split + d * 14, h - d * 7, tp);
        }
    }

    // ------------------------------------------------------------------ 占位封面

    /**
     * 没有封面图的书：按书名哈希挑一种版式，画成一本书的样子（墨水屏灰度）。
     * 0 双线框 + 宋体竖排感的大字；1 顶部深色书名条；2 左侧书脊 + 斜纹头；3 中间圆章。
     */
    static void cover(Canvas c, Paint p, android.text.TextPaint tp, Lib.Book b, int w, int h) {
        String title = b.title == null ? "" : b.title;
        int style = Math.abs(title.hashCode()) % 4;
        float u = Math.min(w, h) / 100f;
        c.drawColor(Color.WHITE);
        p.setPathEffect(null);
        String ext = b.ext().toUpperCase(Locale.US);
        String author = b.author == null ? "" : b.author;
        switch (style) {
        case 0: {   // 双线框
            p.setStyle(Paint.Style.STROKE); p.setColor(INK); p.setStrokeWidth(u * 1.6f);
            c.drawRect(u * 6, u * 6, w - u * 6, h - u * 6, p);
            p.setStrokeWidth(u * 0.6f);
            c.drawRect(u * 10, u * 10, w - u * 10, h - u * 10, p);
            fleuron(c, p, w / 2f, u * 20, u * 2.2f, u * 10);
            titleBlock(c, tp, title, u * 14, h * 0.30f, w - u * 28, h * 0.42f, u, INK);
            fleuron(c, p, w / 2f, h - u * 26, u * 2.2f, u * 10);
            small(c, tp, author.length() > 0 ? author : ext, w / 2f, h - u * 15, u, DARK);
            break; }
        case 1: {   // 顶部深色书名条
            p.setStyle(Paint.Style.FILL); p.setColor(Color.rgb(40, 40, 40));
            c.drawRect(0, h * 0.14f, w, h * 0.58f, p);
            p.setColor(Color.WHITE); c.drawRect(u * 6, h * 0.14f + u * 3, w - u * 6, h * 0.14f + u * 3.8f, p);
            c.drawRect(u * 6, h * 0.58f - u * 3.8f, w - u * 6, h * 0.58f - u * 3, p);
            titleBlock(c, tp, title, u * 10, h * 0.18f, w - u * 20, h * 0.36f, u, Color.WHITE);
            small(c, tp, ext, w / 2f, h * 0.09f, u, DARK);
            small(c, tp, author.length() > 0 ? author : "VERADROID", w / 2f, h * 0.70f, u, DARK);
            dots(c, p, u * 14, w - u * 14, h * 0.78f, u * 0.8f, u * 4);
            break; }
        case 2: {   // 左书脊 + 斜纹头
            p.setStyle(Paint.Style.FILL); p.setColor(Color.rgb(70, 70, 70));
            c.drawRect(0, 0, w * 0.12f, h, p);
            p.setColor(LIGHT); p.setStrokeWidth(u * 1.2f); p.setStyle(Paint.Style.STROKE);
            c.save(); c.clipRect(w * 0.12f, 0, w, h * 0.22f);
            for (float x = -h; x < w; x += u * 6) c.drawLine(x, h * 0.22f, x + h * 0.22f, 0, p);
            c.restore();
            p.setColor(INK); p.setStrokeWidth(u * 0.8f); c.drawLine(w * 0.12f, h * 0.22f, w, h * 0.22f, p);
            titleBlock(c, tp, title, w * 0.18f, h * 0.30f, w * 0.76f, h * 0.40f, u, INK);
            small(c, tp, author.length() > 0 ? author : ext, w * 0.56f, h - u * 12, u, DARK);
            break; }
        default: {  // 中间圆章
            p.setStyle(Paint.Style.STROKE); p.setColor(INK); p.setStrokeWidth(u * 1.2f);
            c.drawRect(u * 5, u * 5, w - u * 5, h - u * 5, p);
            float r = Math.min(w, h) * 0.34f, cx = w / 2f, cy = h * 0.42f;
            c.drawCircle(cx, cy, r, p);
            p.setStrokeWidth(u * 0.5f); c.drawCircle(cx, cy, r * 0.86f, p);
            String first = title.length() > 0 ? title.substring(0, 1) : "书";
            tp.setTypeface(songBold()); tp.setFakeBoldText(true); tp.setColor(INK); tp.setTextSize(r * 0.95f); tp.setTextAlign(Paint.Align.CENTER);
            c.drawText(first, cx, cy + r * 0.33f, tp);
            tp.setFakeBoldText(false); tp.setTextAlign(Paint.Align.LEFT);
            titleBlock(c, tp, title, u * 10, h * 0.72f, w - u * 20, h * 0.16f, u * 0.8f, INK);
            small(c, tp, ext, w / 2f, h - u * 10, u, DARK);
            break; }
        }
    }
    private static void titleBlock(Canvas c, android.text.TextPaint tp, String s, float x, float y, float w, float hMax, float u, int color) {
        tp.setTypeface(songBold()); tp.setFakeBoldText(true); tp.setColor(color);
        float size = u * 13;
        android.text.StaticLayout l;
        while (true) {
            tp.setTextSize(size);
            l = new android.text.StaticLayout(s, tp, (int) Math.max(10, w), android.text.Layout.Alignment.ALIGN_CENTER, 1.1f, 0, false);
            if (l.getHeight() <= hMax || size < u * 6) break;
            size -= u;
        }
        int lines = l.getLineCount();
        while (lines > 1 && l.getLineBottom(lines - 1) > hMax) lines--;
        float th = l.getLineBottom(lines - 1);
        c.save(); c.translate(x, y + (hMax - th) / 2); c.clipRect(0, 0, w, th); l.draw(c); c.restore();
        tp.setFakeBoldText(false);
    }
    private static void small(Canvas c, android.text.TextPaint tp, String s, float cx, float y, float u, int color) {
        tp.setTypeface(serifBold()); tp.setColor(color); tp.setTextSize(u * 6.5f); tp.setTextAlign(Paint.Align.CENTER);
        String t = s;
        while (t.length() > 2 && tp.measureText(t) > u * 86) t = t.substring(0, t.length() - 2) + "…";
        c.drawText(t, cx, y, tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }
}
