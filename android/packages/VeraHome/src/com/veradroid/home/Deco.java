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
 *   - TodayStub：今日小票（今天读了多久、几页、连续天数 + 本周），点开是阅读日票；
 *     设置里“经典小票”打开后画回第九轮以前的锯齿票据（#431）
 * 墨水屏：只用黑、深灰、浅灰、白；整块静态画，没有动画。
 */
final class Deco {
    private Deco() { }

    static Typeface font(Typeface fallback, String... names) {
        if (LaunchGuard.safe) return fallback;   // 安全模式：不借 Kindle 的字体文件
        for (String n : names) {
            java.io.File f = new java.io.File("/data/media/0/KindleFonts", n);
            if (f.isFile()) try { return Typeface.createFromFile(f); } catch (Throwable ignored) { }
        }
        return fallback;
    }
    private static Typeface display, serif, serifB, song, songB;
    /** 画占位封面时取字体用（Fonts.serif 要 Context；Application 级，不会泄漏 Activity）。 */
    static volatile Context sCtx;
    static synchronized Typeface display() { if (display == null) display = font(Typeface.create(Typeface.SERIF, Typeface.BOLD), "Baskerville-Bold.ttf", "BookerlyDisplay-Bold.ttf", "Bookerly-Bold.ttf", "Palatino-Bold.ttf"); return display; }
    static synchronized Typeface serif() { if (serif == null) serif = font(Typeface.create(Typeface.SERIF, Typeface.NORMAL), "Bookerly-Regular.ttf", "Baskerville-Regular.ttf", "Palatino-Regular.ttf"); return serif; }
    static synchronized Typeface serifBold() { if (serifB == null) serifB = font(Typeface.create(Typeface.SERIF, Typeface.BOLD), "Bookerly-Bold.ttf", "Baskerville-Bold.ttf", "Palatino-Bold.ttf"); return serifB; }
    static synchronized Typeface song() { if (song == null) song = font(Typeface.DEFAULT, "STSongMedium.ttf", "STSongTC.ttf"); return song; }
    static synchronized Typeface songBold() { if (songB == null) songB = font(Typeface.DEFAULT_BOLD, "STSongBold.ttf", "STSongMedium.ttf"); return songB; }

    // 小字 / 点线以前用 60 灰（墨水屏上抖成网点、发虚），统一成纯黑；封面图案里的浅灰纹理保留
    static final int INK = Color.BLACK, DARK = Color.BLACK, MID = Color.rgb(120, 120, 120), LIGHT = Color.rgb(205, 205, 205);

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
        /** 首页卡片单独的大小（FB-315），建卡片时从 Ui.cardScale 取一次。 */
        private final float sc = Ui.cardScale;
        private float dd() { return getResources().getDisplayMetrics().density * sc; }
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.text.TextPaint tp = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
        private String[] poem;
        private int streak;
        private String lunar = "";
        /** 经典刊头开关（#760）：打开后画回第九轮（b7515f48）以前的大日期刊头；默认关 = 现在的书摘。 */
        static final String CLASSIC_KEY = "mast_classic";
        static boolean classic(Context c) {
            try { return Store.prefs(c, "home").getBoolean(CLASSIC_KEY, false); } catch (Throwable t) { return false; }
        }
        /** 建的时候读一次（改了开关首页按签名重搭，会新建）。 */
        private final boolean classic;
        MastheadView(final Context c) {
            super(c);
            classic = classic(c);
            try { poem = BlocksCards.poemOfDay(c); } catch (Throwable ignored) { }
            try { streak = Journal.streak(c); } catch (Throwable ignored) { }
            try {   // 农历 + 节气：“农历冬月十二 · 大雪”
                Calendar n = Calendar.getInstance();
                int y = n.get(Calendar.YEAR), m = n.get(Calendar.MONTH) + 1, dd = n.get(Calendar.DAY_OF_MONTH);
                String[] l = Lunar.lunar(y, m, dd);
                String term = Lunar.term(y, m, dd);
                if (l != null) lunar = Lunar.label(l) + (term != null ? " · " + Lunar.termShow(term) : "");
            } catch (Throwable ignored) { }
            setClickable(true);
            setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
                Intent it = new Intent(c, JournalActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
                c.startActivity(it);
            } });
        }
        /**
         * 第九轮：报头改成“今日书摘”——日期挪到首页顶上的问候语里，这里只留一句书摘：
         * 左上一个大号引号，宋体 / Bookerly 的引文，右下一行出处。不画框、不画线，靠留白。
         */
        private android.text.StaticLayout quote(int w) {
            if (poem == null) return null;
            String line = poem[2] + (poem[3] != null && poem[3].length() > 0 ? "\n" + poem[3] : "");
            float d = dd();
            tp.setTypeface(Fonts.serif(getContext())); tp.setColor(INK); tp.setTextSize(d * 17); tp.setFakeBoldText(false);
            int tw = (int) Math.max(d * 80, w - d * 34);
            return new android.text.StaticLayout(line, tp, tw, android.text.Layout.Alignment.ALIGN_NORMAL, 1.3f, 0, false);
        }
        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws);
            float d = dd();
            android.text.StaticLayout l = quote(w);
            if (classic && (l == null || inside(w, d) != null)) { setMeasuredDimension(w, (int) (d * BIG)); return; }
            int lines = l == null ? 0 : Math.min(4, l.getLineCount());
            int qh = l == null ? 0 : l.getLineBottom(lines - 1);
            setMeasuredDimension(w, l == null ? 0 : (int) ((classic ? d * BIG : 0) + d * 18 + qh + d * 22));
        }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), d = dd();
            if (classic) {
                drawBig(cv, w, d);
                if (inside(w, d) != null) return;
                cv.translate(0, d * BIG);   // 窄屏中间放不下：诗句照现在的样式排在日期下面
            }
            android.text.StaticLayout l = quote((int) w);
            if (l == null) return;
            tp.setTypeface(serifBold()); tp.setColor(INK); tp.setTextSize(d * 44);
            cv.drawText("\u201C", 0, d * 42, tp);
            int lines = Math.min(4, l.getLineCount());
            tp.setTypeface(Fonts.serif(getContext())); tp.setTextSize(d * 17);
            cv.save(); cv.translate(d * 34, d * 18); cv.clipRect(0, 0, w, l.getLineBottom(lines - 1)); l.draw(cv); cv.restore();
            tp.setTypeface(Fonts.typeface(getContext())); tp.setTextSize(d * 13); tp.setTextAlign(Paint.Align.RIGHT);
            String by = "—— " + poem[1] + (poem[0] != null && poem[0].length() > 0 ? "《" + poem[0] + "》" : "");
            while (by.length() > 6 && tp.measureText(by) > w - d * 34) by = by.substring(0, by.length() - 2) + "…";
            cv.drawText(by, w, d * 18 + l.getLineBottom(lines - 1) + d * 17, tp);
            tp.setTextAlign(Paint.Align.LEFT);
        }

        /** 大日期刊头的高度（单位和 dd 相同）；左边日期、右边连续天数占的宽度。 */
        private static final int BIG = 118, LEFT = 262, RIGHT = 90;
        /** 诗句排进日期和连续天数中间：放不下先缩字号，再不行返回 null（排到下面），不截断诗句。 */
        private android.text.StaticLayout inside(float w, float d) {
            int tw = (int) (w - d * (LEFT + 10 + RIGHT));
            if (poem == null || tw < d * 100) return null;
            String line = poem[2] + (poem[3] != null && poem[3].length() > 0 ? "\n" + poem[3] : "");
            tp.setTypeface(Fonts.serif(getContext())); tp.setColor(INK); tp.setFakeBoldText(false); tp.setTextAlign(Paint.Align.LEFT);
            for (int sz = 15; sz >= 12; sz--) {
                tp.setTextSize(d * sz);
                android.text.StaticLayout l = new android.text.StaticLayout(line, tp, tw, android.text.Layout.Alignment.ALIGN_NORMAL, 1.2f, 0, false);
                if (l.getHeight() <= d * 66) return l;
            }
            return null;
        }
        /**
         * 经典刊头：大号日期 │ 月份 年 / 星期 / 农历 …… 每日一句 …… 连续阅读天数，上下各一条细线。
         * 和旧版的区别：跟着卡片大小（dd）、中文以外的界面不叠中英两行、窄屏时诗句挪到下面（旧版直接不显示）。
         */
        private void drawBig(Canvas cv, float w, float d) {
            boolean zh = L.zh();
            Calendar cal = Calendar.getInstance();
            int mon = cal.get(Calendar.MONTH), dow = cal.get(Calendar.DAY_OF_WEEK) - 1;
            float hl = Math.max(1, Math.round(d * 0.6f));
            p.setStyle(Paint.Style.FILL); p.setColor(INK); p.setPathEffect(null);
            cv.drawRect(0, Math.round(d * 2), w, Math.round(d * 2) + hl, p);
            float top = d * 14;
            tp.setFakeBoldText(false); tp.setTextAlign(Paint.Align.LEFT);
            tp.setTypeface(display()); tp.setColor(INK); tp.setTextSize(d * 74);
            String day = String.valueOf(cal.get(Calendar.DAY_OF_MONTH));
            cv.drawText(day, 0, top + d * 66, tp);
            float x = tp.measureText(day) + d * 14;
            cv.drawRect(x, top + d * 8, x + d * 2, top + d * 86, p);
            x += d * 12;
            tp.setTypeface(Typeface.create(Fonts.serif(getContext()), Typeface.BOLD)); tp.setTextSize(d * 17);
            cv.drawText(zh ? EN_MON[mon] + " · " + CN_MON[mon] + " " + cal.get(Calendar.YEAR) : L.dateFormat("yyyy年M月").format(cal.getTime()), x, top + d * 22, tp);
            tp.setTextSize(d * 19);
            String wd = zh ? CN_DOW[dow] : L.dateFormat("EEEE").format(cal.getTime());
            cv.drawText(wd, x, top + d * 50, tp);
            if (zh) {
                float ww = tp.measureText(wd);
                tp.setTypeface(serif()); tp.setTextSize(d * 13);
                cv.drawText("· " + EN_DOW[dow], x + ww + d * 6, top + d * 50, tp);
            }
            tp.setTypeface(Fonts.serif(getContext())); tp.setTextSize(d * 15);
            if (lunar != null && lunar.length() > 0) cv.drawText(lunar, x, top + d * 76, tp);
            tp.setTextAlign(Paint.Align.RIGHT);
            tp.setTypeface(display()); tp.setTextSize(d * 44);
            cv.drawText(String.valueOf(streak), w, top + d * 52, tp);
            tp.setTypeface(Fonts.typeface(getContext())); tp.setTextSize(d * 12);
            cv.drawText(L.t("连续天数"), w, top + d * 72, tp);
            tp.setTextAlign(Paint.Align.LEFT);
            android.text.StaticLayout l = inside(w, d);   // 画的时候 tp 还是它排版时的字体字号，中间不能改
            if (l != null) {
                float q0 = d * (LEFT + 10), q1 = w - d * RIGHT;
                cv.drawRect(q0 - d * 10, top + d * 8, q0 - d * 10 + hl, top + d * 86, p);
                int bottom = l.getHeight();
                cv.save(); cv.translate(q0, top + d * 4); l.draw(cv); cv.restore();
                tp.setTextSize(d * 12); tp.setTextAlign(Paint.Align.RIGHT);
                String by = "—— " + poem[1] + (poem[0] != null && poem[0].length() > 0 ? "《" + poem[0] + "》" : "");
                int n = by.length();
                if (tp.measureText(by) > q1 - q0) {
                    while (n > 1 && tp.measureText(by.substring(0, n) + "…") > q1 - q0) n--;
                    by = by.substring(0, n) + "…";
                }
                cv.drawText(by, q1, top + d * 4 + bottom + d * 14, tp);
                tp.setTextAlign(Paint.Align.LEFT);
            }
            cv.drawRect(0, Math.round(d * (BIG - 6)), w, Math.round(d * (BIG - 6)) + hl, p);
        }
    }

    /**
     * 今日小票：默认是第九轮起的素净“今天”（三个数字 + 本周）；设置里打开“经典小票”（prefs home / today_classic，#431）
     * 画回第九轮以前的锯齿票据：左边“TODAY”大字和日期，中间三格（今天读了多久 / 翻了几页 / 连续几天），
     * 右边在读的书和进度，底下细条形码。点它打开阅读日票。
     */
    static class TodayStub extends View {
        /** 经典小票开关（#431）：默认关 = 现在的新样式。 */
        static final String CLASSIC_KEY = "today_classic";
        static boolean classic(Context c) {
            try { return Store.prefs(c, "home").getBoolean(CLASSIC_KEY, false); } catch (Throwable t) { return false; }
        }
        /** 建卡片时读一次开关（改了开关首页按签名重搭，会新建这张卡）。 */
        private final boolean classic;
        /** 首页卡片单独的大小（FB-315），建卡片时从 Ui.cardScale 取一次。 */
        private final float sc = Ui.cardScale;
        private float dd() { return getResources().getDisplayMetrics().density * sc; }
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.text.TextPaint tp = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
        private TicketArt.Day day;
        TodayStub(final Context c) {
            super(c);
            classic = classic(c);
            try { day = TicketArt.dayData(c); } catch (Throwable ignored) { }
            setClickable(true);
            setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
                c.startActivity(new Intent(c, JournalActivity.class).putExtra("art", 1).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
            } });
        }
        /**
         * 第九轮：不再是锯齿票据（英文小字、条形码、撕口），改成一条素净的“今天”：
         * 三个数字（Bookerly）+ 名字，细竖线隔开；宽的屏幕右边再放“本周”（第二十九轮起，以前是“在读”的书名）。上下各一条细线。
         */
        @Override protected void onMeasure(int ws, int hs) { setMeasuredDimension(MeasureSpec.getSize(ws), (int) (dd() * (classic ? 118 : 96))); }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), d = dd();
            if (day == null) return;
            if (classic) { drawClassic(cv, w, h, d); return; }
            float hl = Math.max(1, Math.round(d * 0.6f));
            p.setStyle(Paint.Style.FILL); p.setColor(INK); p.setPathEffect(null);
            cv.drawRect(0, 0, w, hl, p);
            cv.drawRect(0, h - hl, w, h, p);
            int streak = 0;
            try { streak = Journal.streak(getContext()); } catch (Throwable ignored) { }
            String[][] cells = { { TicketArt.shortMin(day.todayMin), L.t("今天读了") }, { String.valueOf(day.todayPages), L.t("翻页") }, { String.valueOf(streak), L.t("连续天数") } };
            boolean wide = w > d * 380;
            float colW = (wide ? w * 0.62f : w) / 3f;
            for (int i = 0; i < 3; i++) {
                float x = i * colW + (i == 0 ? 0 : d * 16);
                tp.setTypeface(Fonts.serif(getContext())); tp.setColor(INK); tp.setTextSize(d * 30); tp.setFakeBoldText(false);
                cv.drawText(cells[i][0], x, d * 50, tp);
                tp.setTypeface(Fonts.typeface(getContext())); tp.setTextSize(d * 13);
                cv.drawText(cells[i][1], x, d * 74, tp);
                if (i > 0) cv.drawRect(i * colW, d * 22, i * colW + hl, h - d * 22, p);
            }
            if (wide) {
                float rx = w * 0.62f + d * 16, rw = w - rx;
                cv.drawRect(w * 0.62f, d * 22, w * 0.62f + hl, h - d * 22, p);
                tp.setTypeface(Fonts.typeface(getContext())); tp.setTextSize(d * 13);
                // 第二十九轮：右边不再写“在读 某书”（和上面“继续阅读”重复），改成“本周”：一共读了多久 + 最近 7 天七个小方块，
                // 读满一天（≥ MIN_DAY_MIN 分钟）涂黑、没读满空心，今天那格下面一道短线（Kobo 的“人话数字”，不画图表）
                int[] wk = new int[7]; int sum = 0;
                long now = System.currentTimeMillis();
                for (int k = 0; k < 7; k++) {
                    try { wk[k] = Journal.minutes(getContext(), Journal.day(now - (6 - k) * 86400000L)); } catch (Throwable ignored) { }
                    sum += wk[k];
                }
                cv.drawText(L.t("本周"), rx, d * 32, tp);
                tp.setTypeface(Fonts.serif(getContext())); tp.setTextSize(d * 20);
                cv.drawText(TicketArt.shortMin(sum), rx, d * 56, tp);
                float sq = Math.round(Math.min(d * 12, (rw - d * 6 * 6) / 7f)), gap = sq > 0 ? (rw - sq * 7) / 6f : 0;   // 整数像素：墨水屏上小数坐标的边会被抗锯齿摊成灰点
                gap = Math.min(gap, d * 8);
                float sy = Math.round(d * 66), sw = Math.max(2f, Math.round(d));
                for (int k = 0; k < 7; k++) {
                    float sx = Math.round(rx + k * (sq + gap));
                    if (wk[k] >= Journal.MIN_DAY_MIN) { p.setStyle(Paint.Style.FILL); cv.drawRect(sx, sy, sx + sq, sy + sq, p); }
                    else { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw); cv.drawRect(sx + sw / 2, sy + sw / 2, sx + sq - sw / 2, sy + sq - sw / 2, p); }
                    if (k == 6) { p.setStyle(Paint.Style.FILL); cv.drawRect(sx, sy + sq + d * 3, sx + sq, sy + sq + d * 3 + sw, p); }
                }
                p.setStyle(Paint.Style.FILL);
            }
        }

        /**
         * 经典小票（#431，b7515f48 第九轮以前的画法）：左右锯齿 + 上下直边，左边 27% 处一道撕口（虚线），
         * 左“阅读日票 · RECEIPT / TODAY / 日期 / 状态”，中间三格，右“在读”书名 + 进度，底下细条形码。
         * 和旧版的区别：跟着卡片大小（dd）、中文以外的界面语言不叠中英两行、
         * 窄屏（宽不到 380 单位，例如 6 寸机型或卡片调大）不放右边的“在读”，三格和条形码铺到右边，字不越过票边。
         */
        private void drawClassic(Canvas cv, float w, float h, float d) {
            boolean zh = L.zh();
            boolean wide = w > d * 440;   // 经典票中间三格要的地方多：比素净样式（380）早一点改成窄版
            // 外形：左右锯齿 + 上下直边，撕口
            Path body = new Path();
            body.addRect(d * 2, d * 2, w - d * 2, h - d * 2, Path.Direction.CW);
            Path cut = new Path();
            float bite = d * 6, step = d * 18;
            for (float y = step / 2; y < h; y += step) { cut.addCircle(d * 2, y, bite, Path.Direction.CW); cut.addCircle(w - d * 2, y, bite, Path.Direction.CW); }
            float split = w * (wide ? 0.27f : 0.30f);
            cut.addCircle(split, d * 2, d * 9, Path.Direction.CW); cut.addCircle(split, h - d * 2, d * 9, Path.Direction.CW);
            body.op(cut, Path.Op.DIFFERENCE);
            p.setPathEffect(null);
            p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE); cv.drawPath(body, p);   // 票面白底：设了壁纸也看得清
            p.setStyle(Paint.Style.STROKE); p.setColor(INK); p.setStrokeWidth(Math.max(2f, Math.round(d * 2))); cv.drawPath(body, p);
            p.setStrokeWidth(Math.max(1f, Math.round(d * 1.2f))); p.setPathEffect(new DashPathEffect(new float[] { d * 4, d * 3 }, 0));
            cv.drawLine(split, d * 14, split, h - d * 14, p); p.setPathEffect(null);
            // 左：阅读日票 / TODAY / 日期 / 状态
            float room = split - d * 26;
            tp.setFakeBoldText(false); tp.setTextAlign(Paint.Align.LEFT);
            tp.setTypeface(Typeface.DEFAULT); tp.setColor(DARK);
            fitText(cv, zh ? "阅读日票 · RECEIPT" : "RECEIPT", d * 18, d * 24, room, d * 10, d * 7);
            tp.setTypeface(display()); tp.setColor(INK);
            fitText(cv, "TODAY", d * 16, d * 58, split - d * 30, d * 30, d * 14);
            tp.setTypeface(serifBold()); tp.setColor(DARK);
            // 日期 + 星期：窄屏上会伸过票中间的虚线（#290）。先缩字，还放不下就只留一种星期
            int k = day.weekday.indexOf(" · ");
            String cnDow = k > 0 ? day.weekday.substring(0, k) : day.weekday, enDow = k > 0 ? day.weekday.substring(k + 3) : "";
            String dl = zh ? day.date + "  " + cnDow + " " + enDow : day.date + "  " + (enDow.length() > 0 ? enDow : L.t(cnDow));
            float dsz = d * 13; tp.setTextSize(dsz);
            while (dsz > d * 10 && tp.measureText(dl) > room) { dsz -= d * 0.5f; tp.setTextSize(dsz); }
            if (tp.measureText(dl) > room) dl = day.date + " " + (zh ? cnDow : enDow);
            if (tp.measureText(dl) > room) dl = day.date;
            cv.drawText(dl, d * 18, d * 80, tp);
            tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setColor(INK);
            fitText(cv, zh ? "状态：" + day.status : L.t("状态") + ": " + L.t(day.status), d * 18, d * 102, room, d * 15, d * 10);
            // 中：三格（窄屏铺到右边）
            int streak = 0;
            try { streak = Journal.streak(getContext()); } catch (Throwable ignored) { }
            String[][] cells = { { "READING", "今日时长", TicketArt.shortMin(day.todayMin) }, { "PAGES", "今日翻页", String.valueOf(day.todayPages) }, { "STREAK", "连续天数", String.valueOf(streak) } };
            float cx0 = split + d * 14, cx1 = wide ? w * 0.66f : w - d * 16, colW = (cx1 - cx0) / 3;
            for (int i = 0; i < 3; i++) {
                float x = cx0 + colW * i;
                tp.setTypeface(Typeface.DEFAULT); tp.setColor(DARK);
                if (zh) {   // 中文：上面英文小字、下面中文名
                    fitText(cv, cells[i][0], x, d * 26, colW - d * 14, d * 9.5f, d * 7);
                    fitText(cv, cells[i][1], x, d * 41, colW - d * 14, d * 11, d * 8);
                } else {    // 英文 / 日文：只写一行译名，不叠两遍
                    fitText(cv, L.t(cells[i][1]), x, d * 36, colW - d * 14, d * 11, d * 7);
                }
                tp.setTypeface(serifBold()); tp.setColor(INK);
                fitText(cv, cells[i][2], x, d * 74, colW - d * 16, d * 24, d * 12);   // 竖线在下一格 x - 7：留出空隙
                if (i > 0) { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1f, Math.round(d))); p.setColor(DARK); cv.drawLine(x - d * 7, d * 16, x - d * 7, d * 80, p); }
            }
            // 右：在读的书 + 进度（只在宽的票上）
            if (wide) {
                float rx = w * 0.68f, rw = w - d * 18 - rx;
                tp.setTypeface(Typeface.DEFAULT); tp.setColor(DARK);
                fitText(cv, zh ? "在读 READING" : L.t("在读"), rx, d * 26, rw, d * 10, d * 7);
                tp.setTypeface(songBold()); tp.setFakeBoldText(true); tp.setTextSize(d * 16); tp.setColor(INK);
                String open = zh ? "《" : "", close = zh ? "》" : "";
                String t = day.title.length() > 0 ? open + day.title + close : L.t("还没开始");
                // 书名太长时截短：每轮从书名原文少取一个字，一定会结束（2.0.89 白屏的死循环教训，f1297490）
                if (day.title.length() > 0 && tp.measureText(t) > rw) {
                    int n = day.title.length() - 1;
                    while (n > 1 && tp.measureText(open + day.title.substring(0, n) + "…" + close) > rw) n--;
                    t = open + day.title.substring(0, Math.max(1, n)) + "…" + close;
                }
                cv.drawText(t, rx, d * 50, tp);
                tp.setFakeBoldText(false);
                if (day.total > 0) {
                    float frac = Math.max(0.02f, Math.min(1f, day.at / (float) day.total));
                    float y0 = Math.round(d * 60), y1 = Math.round(d * 66);
                    p.setStyle(Paint.Style.STROKE); p.setColor(INK); p.setStrokeWidth(Math.max(1, Math.round(d * 0.6f)));
                    cv.drawRect(rx, y0, rx + rw, y1, p);   // 进度条底：细框
                    p.setStyle(Paint.Style.FILL); cv.drawRect(rx, y0, Math.round(rx + rw * frac), y1, p);
                    tp.setTypeface(serif()); tp.setColor(DARK);
                    fitText(cv, day.at + " / " + day.total + (zh ? " 页" : L.t("页")) + " · " + Math.round(frac * 100) + "%", rx, d * 82, rw, d * 11, d * 8);
                }
            }
            // 底：细条形码 + 小字（条宽取整像素，墨水屏上不糊成灰）
            long seed = 1125899906842597L;
            for (char ch : (day.no + day.title).toCharArray()) seed = 31 * seed + ch;
            java.util.Random rnd = new java.util.Random(seed);
            float bx = Math.round(split + d * 14), by = Math.round(h - d * 31), bh = Math.round(d * 10), unit = Math.max(1f, Math.round(d));
            p.setStyle(Paint.Style.FILL); p.setColor(INK);
            while (bx < w - d * 20) { float bw = unit * (1 + rnd.nextInt(3)); cv.drawRect(bx, by, Math.min(bx + bw, w - d * 20), by + bh, p); bx += bw + unit * (1 + rnd.nextInt(2)); }
            tp.setTypeface(Typeface.MONOSPACE); tp.setColor(DARK);
            fitText(cv, "NO." + day.no + " · " + L.t("点开看完整日票"), split + d * 14, h - d * 7, w - split - d * 34, d * 9, d * 7);
        }
        /** 写一行字：放不下先缩字号（最小 min），还放不下就截短加“…”（每轮少一个字，一定结束）。 */
        private void fitText(Canvas cv, String s, float x, float y, float room, float size, float min) {
            float sz = size; tp.setTextSize(sz);
            while (sz > min && tp.measureText(s) > room) { sz -= Math.max(0.5f, size / 40f); tp.setTextSize(sz); }
            if (room > 0 && tp.measureText(s) > room) {
                int n = s.length() - 1;
                while (n > 1 && tp.measureText(s.substring(0, n) + "…") > room) n--;
                s = s.substring(0, Math.max(1, n)) + "…";
            }
            cv.drawText(s, x, y, tp);
        }
    }

    // ------------------------------------------------------------------ 占位封面

    /**
     * 没有封面图的书：按书名哈希挑一种版式，画成一本书的样子（墨水屏灰度）。
     * 0 双线框 + 宋体竖排感的大字；1 顶部深色书名条；2 左侧书脊 + 斜纹头；3 中间圆章。
     */
    static void cover(Canvas c, Paint p, android.text.TextPaint tp, Lib.Book b, int w, int h) {
        String title = b.title == null ? "" : b.title;
        int style = (title.hashCode() & 0x7fffffff) % 4;
        float u = Math.min(w, h) / 100f;
        c.drawColor(Color.WHITE);
        if (LaunchGuard.safe || u <= 0) { plainCover(c, p, tp, title, b.ext(), w, h); return; }
        p.setPathEffect(null);
        String ext = b.ext().toUpperCase(Locale.US);
        String author = b.author == null ? "" : b.author;
        // 第十一轮：占位封面改成“书系设计封面”——上半部按书名生成一幅纯黑白几何图案（同心圆、斜条、点阵、色块、日出、棋盘），
        // 下半部白底：宋体 / Bookerly 书名、作者、右下格式。同一本书每次都一样，一排书各不相同，又是同一套书系的样子。
        int h2 = title.hashCode() & 0x7fffffff;
        int pat = CoverPick.pattern(title, 6);   // 只看书名：同一本书每次都一样（tests-jvm CoverPickTest）
        // 列表里的小封面（不到 140 像素宽）放不下书名和作者：图案铺满，中间白底方块里写书名头两个字，墨水屏上也认得出
        boolean tiny = w < 140;
        float m = u * 6;                      // 外边距
        float pb = tiny ? h - m : h * 0.56f;  // 图案区底边
        p.setStyle(Paint.Style.FILL); p.setColor(INK);
        c.save();
        c.clipRect(m, m, w - m, pb);
        float L = m, T = m, R = w - m, B = pb, W = R - L, H = B - T, cx = (L + R) / 2f, cy = (T + B) / 2f;
        float lw = Math.max(1.5f, u * 1.4f);
        switch (pat) {
        case 0: {   // 同心圆，偏到一角
            float ox = L + W * (0.25f + ((h2 >> 4) % 3) * 0.25f), oy = B;
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(lw * 1.6f);
            for (float r = u * 6; r < W * 1.4f; r += u * 7) c.drawCircle(ox, oy, r, p);
            break; }
        case 1: {   // 斜条纹，粗细交替
            p.setStyle(Paint.Style.STROKE);
            int k = 0;
            for (float x = L - H; x < R + H; x += u * 8, k++) { p.setStrokeWidth(k % 3 == 0 ? u * 4 : lw); c.drawLine(x, B, x + H, T, p); }
            break; }
        case 2: {   // 点阵，越往下点越大
            int cols = 7; float gap = W / cols;
            for (int i = 0; i < cols; i++) for (float y = T + gap / 2; y < B; y += gap) {
                float rr = gap * 0.12f + gap * 0.30f * (y - T) / H;
                c.drawCircle(L + gap * (i + 0.5f), y, rr, p);
            }
            break; }
        case 3: {   // 瑞士风长短横块
            float bh = H / 9f;
            for (int i = 0; i < 9; i += 2) {
                float len = W * (0.35f + (((h2 >> (i + 2)) & 7) / 7f) * 0.6f);
                if (((h2 >> i) & 1) == 0) c.drawRect(L, T + i * bh, L + len, T + (i + 1) * bh, p);
                else c.drawRect(R - len, T + i * bh, R, T + (i + 1) * bh, p);
            }
            break; }
        case 4: {   // 日出：一轮实心半圆 + 下面水平线
            float r = W * 0.30f, hy = T + H * 0.62f;
            c.drawCircle(cx, hy, r, p);
            c.drawRect(L, hy, R, B, p);
            p.setColor(Color.WHITE);
            for (float y = hy + u * 3; y < B; y += u * 5) c.drawRect(L, y, R, y + Math.max(1f, u * 1.2f), p);
            p.setColor(INK);
            break; }
        default: {  // 黑白三角棋盘
            float sz = W / 4f;
            for (int i = 0; i < 4; i++) for (int j = 0; j * sz < H; j++) {
                float x0 = L + i * sz, y0 = T + j * sz;
                Path tr = new Path();
                if (((i + j + h2) & 1) == 0) { tr.moveTo(x0, y0); tr.lineTo(x0 + sz, y0); tr.lineTo(x0, y0 + sz); }
                else { tr.moveTo(x0 + sz, y0); tr.lineTo(x0 + sz, y0 + sz); tr.lineTo(x0, y0 + sz); }
                tr.close(); c.drawPath(tr, p);
            }
            break; }
        }
        c.restore();
        p.setStyle(Paint.Style.FILL); p.setColor(INK);
        if (tiny) {
            String head = title.length() == 0 ? ext : title.substring(0, title.offsetByCodePoints(0, Math.min(2, title.codePointCount(0, title.length()))));
            tp.setTypeface(Fonts.serif(sCtx)); tp.setFakeBoldText(true); tp.setColor(INK);
            tp.setTextSize(w * 0.32f);
            float bw = Math.min(w - m * 2, tp.measureText(head) + w * 0.16f), bh = w * 0.5f;
            p.setColor(Color.WHITE);
            c.drawRect((w - bw) / 2, (h - bh) / 2, (w + bw) / 2, (h + bh) / 2, p);
            p.setColor(INK);
            tp.setTextAlign(Paint.Align.CENTER);
            c.drawText(head, w / 2f, h / 2f + tp.getTextSize() * 0.36f, tp);
            tp.setTextAlign(Paint.Align.LEFT); tp.setFakeBoldText(false);
            return;
        }
        c.drawRect(m, pb, w - m, pb + Math.max(1f, u * 0.8f), p);   // 图案下沿一道线
        // 书名
        tp.setTypeface(Fonts.serif(sCtx)); tp.setFakeBoldText(false); tp.setColor(INK);
        // 字号按书名长短（CoverPick.titleScale）：短书名大字，长书名小一号但不小于 8% 宽，墨水屏上看得清
        float ts = Math.max(u * 8, Math.min(u * 16, w * CoverPick.titleScale(title)));
        tp.setTextSize(ts);
        int tw = (int) (w - m * 2 - u * 2);
        android.text.StaticLayout tl = new android.text.StaticLayout(title, tp, Math.max(1, tw), android.text.Layout.Alignment.ALIGN_NORMAL, 1.1f, 0, false);
        float ty = pb + u * 6;
        float room = h - u * 16 - ty;
        int lines = tl.getLineCount();
        while (lines > 1 && tl.getLineBottom(lines - 1) > room) lines--;
        c.save(); c.translate(m + u, ty); c.clipRect(0, 0, tw, tl.getLineBottom(lines - 1)); tl.draw(c); c.restore();
        tp.setTypeface(Fonts.typeface(sCtx)); tp.setTextSize(u * 5.5f);
        String au = author;
        while (au.length() > 1 && tp.measureText(au) > w * 0.6f) au = au.substring(0, au.length() - 2) + "…";
        if (au.length() > 0) c.drawText(au, m + u, h - u * 8, tp);
        tp.setTextAlign(Paint.Align.RIGHT); tp.setLetterSpacing(0.12f);
        c.drawText(ext, w - m - u, h - u * 8, tp);
        tp.setLetterSpacing(0); tp.setTextAlign(Paint.Align.LEFT);
    }
    /** 安全模式的书封：白底细框，书名居中，格式名在下（2.0.88 以前的画法）。 */
    private static void plainCover(Canvas c, Paint p, android.text.TextPaint tp, String title, String ext, int w, int h) {
        p.setStyle(Paint.Style.STROKE); p.setColor(INK); p.setStrokeWidth(Math.max(1, w / 80f));
        c.drawRect(1, 1, w - 1, h - 1, p);
        tp.setTypeface(Typeface.DEFAULT_BOLD); tp.setFakeBoldText(false); tp.setColor(INK);
        float ts = Math.max(12f, w / 8.5f);
        tp.setTextSize(ts);
        int pad = Math.max(6, w / 12), lw = Math.max(10, w - 2 * pad);
        android.text.StaticLayout l = new android.text.StaticLayout(title, tp, lw, android.text.Layout.Alignment.ALIGN_CENTER, 1.1f, 0, false);
        int lines = Math.min(l.getLineCount(), h > w ? 4 : 2);
        int th = lines > 0 ? l.getLineBottom(lines - 1) : 0;
        c.save(); c.translate(pad, Math.max(4, (h - th) / 2 - h / 14)); c.clipRect(0, 0, lw, th); l.draw(c); c.restore();
        tp.setTextSize(ts * 0.62f); tp.setTextAlign(Paint.Align.CENTER);
        c.drawText(ext == null ? "" : ext.toUpperCase(Locale.US), w / 2f, h - ts * 0.7f, tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }
    private static void titleBlock(Canvas c, android.text.TextPaint tp, String s, float x, float y, float w, float hMax, float u, int color) {
        tp.setTypeface(songBold()); tp.setFakeBoldText(true); tp.setColor(color);
        float size = u * 13;
        android.text.StaticLayout l;
        for (int guard = 0; ; guard++) {
            tp.setTextSize(size);
            l = new android.text.StaticLayout(s, tp, (int) Math.max(10, w), android.text.Layout.Alignment.ALIGN_CENTER, 1.1f, 0, false);
            if (l.getHeight() <= hMax || size < u * 6 || guard >= 12 || u <= 0) break;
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
