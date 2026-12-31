package com.veradroid.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 读书票的画法：在一张 1000 x 1340 的虚拟画布上画，按目标矩形等比缩放（列表里的小票、整页大票、屏保图片都用它）。
 * 三种票：读完票（读完一本书发的）、阅读日票（今天）、阅读周票（七日阅读路线）。墨水屏：只用黑、深灰、浅灰、白。
 *
 * 票的样子：上下两条锯齿票边；中间撕口处左右各一个半圆缺口、票外伸出一小段横线；栏头是中英双语的小字；
 * 大标题用衬线粗体；右上是编号栏和“状态”大字；点状虚线分隔；底部按编号生成的条形码和一行小字、五个小圆点。
 */
final class TicketArt {
    private TicketArt() { }

    static final float VW = 1000f, VH = 1340f;
    static final int K_FINISH = 0, K_DAY = 1, K_WEEK = 2;

    /** 日票 / 周票要用的数据（读完票直接用 Journal.Ticket）。 */
    static final class Day {
        String no = "", status = "", startDate = "", weekday = "", date = "";
        String title = "", author = "", path = "";
        int at, total, stars;
        long bookMs; int todayPages, todayMin; int bookPages; long totalMs; int totalPages;
        Bitmap cover;
    }
    static final class Week {
        String no = "", gate = "", week = "", range = "";
        String[] dow = new String[7], date = new String[7]; int[] min = new int[7];
        List<String[]>[] books;   // 每天 {key, 书名, 页码}
        int today = -1;           // 今天在第几格（0..6），不在这周 = -1
        int totalMin, activeDays, finished, pages;
        String weread;            // 微信读书本周小时数（“3.5”），没连接 / 没取到 = null；单独一行，不加进上面的本机统计
    }

    // ------------------------------------------------------------------ paints

    private static final Paint P = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final TextPaint T = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    // 衬线体借 Kindle 自己的字体（挂在 /data/media/0/KindleFonts，各机型多少不一）：英文大标题 Baskerville，
    // 日期数字 Bookerly，中文书名 / 摘录 华文宋体；一个都没有就退回系统字体（这个镜像里系统没有衬线体）
    private static Typeface font(Typeface fallback, String... names) {
        for (String n : names) {
            java.io.File f = new java.io.File("/data/media/0/KindleFonts", n);
            if (f.isFile()) try { return Typeface.createFromFile(f); } catch (Throwable ignored) { }
        }
        return fallback;
    }
    private static final Typeface DISPLAY = font(Typeface.create(Typeface.SERIF, Typeface.BOLD), "Baskerville-Bold.ttf", "BookerlyDisplay-Bold.ttf", "Bookerly-Bold.ttf", "Palatino-Bold.ttf", "AmazonEmberSerif_Bd.ttf");
    private static final Typeface SERIF_B = font(Typeface.create(Typeface.SERIF, Typeface.BOLD), "Bookerly-Bold.ttf", "Baskerville-Bold.ttf", "Palatino-Bold.ttf", "AmazonEmberSerif_Bd.ttf");
    private static final Typeface SERIF = font(Typeface.create(Typeface.SERIF, Typeface.NORMAL), "Bookerly-Regular.ttf", "Baskerville-Regular.ttf", "Palatino-Regular.ttf", "AmazonEmberSerif_Rg.ttf");
    private static final Typeface SONG_B = font(SANS_B_FALLBACK(), "STSongBold.ttf", "STSongMedium.ttf", "STSongTCBold.ttf");
    private static final Typeface SONG = font(Typeface.DEFAULT, "STSongMedium.ttf", "STSongTC.ttf");
    private static Typeface SANS_B_FALLBACK() { return Typeface.DEFAULT_BOLD; }
    private static final Typeface SANS_B = Typeface.DEFAULT_BOLD;
    private static final Typeface SANS = Typeface.DEFAULT;
    private static final int INK = Color.BLACK, DARK = Color.BLACK, MID = Color.BLACK, LIGHT = Color.WHITE;   // 第三十一轮：读书票也只用纯黑白（以前三级灰，墨水屏上发脏）

    /** 把虚拟画布映射到 r（等比、居中）。之后所有坐标都按 1000 x 1340 写。 */
    private static void enter(Canvas cv, RectF r) {
        float s = Math.min(r.width() / VW, r.height() / VH);
        cv.save();
        cv.translate(r.left + (r.width() - VW * s) / 2f, r.top + (r.height() - VH * s) / 2f);
        cv.scale(s, s);
    }

    private static void text(Canvas cv, String s, float x, float y, float size, Typeface tf, int color, Paint.Align a) {
        T.setTypeface(tf); T.setTextSize(size); T.setColor(color); T.setTextAlign(a); T.setFakeBoldText(tf == SONG_B);
        cv.drawText(s == null ? "" : L.t(s), x, y, T);   // 界面语言（docs/i18n.md）：中文原样
        T.setTextAlign(Paint.Align.LEFT); T.setFakeBoldText(false);
    }
    private static float width(String s, float size, Typeface tf) { T.setTypeface(tf); T.setTextSize(size); return T.measureText(s); }
    /** 一行放不下就缩字号，再不行截断加省略号。 */
    private static void fit(Canvas cv, String s, float x, float y, float maxW, float size, float minSize, Typeface tf, int color) {
        s = s == null ? "" : L.t(s);
        float sz = size;
        while (sz > minSize && width(s, sz, tf) > maxW) sz -= 2;
        String t = s;
        if (width(t, sz, tf) > maxW) { while (t.length() > 1 && width(t + "…", sz, tf) > maxW) t = t.substring(0, t.length() - 1); t = t + "…"; }
        text(cv, t, x, y, sz, tf, color, Paint.Align.LEFT);
    }
    /** 多行文字，最多 lines 行；返回画完以后的底边 y。 */
    private static float para(Canvas cv, String s, float x, float y, float w, float size, Typeface tf, int color, int lines) {
        T.setTypeface(tf); T.setTextSize(size); T.setColor(color); T.setFakeBoldText(tf == SONG_B);
        StaticLayout l = new StaticLayout(s == null ? "" : L.t(s), T, (int) w, Layout.Alignment.ALIGN_NORMAL, 1.15f, 0, false);
        if (l.getLineCount() > lines) {
            String cut = s.substring(0, Math.max(1, l.getLineEnd(lines - 1) - 1)) + "…";
            l = new StaticLayout(cut, T, (int) w, Layout.Alignment.ALIGN_NORMAL, 1.15f, 0, false);
        }
        cv.save(); cv.translate(x, y); l.draw(cv); cv.restore();
        T.setFakeBoldText(false);
        return y + l.getLineBottom(Math.min(lines, l.getLineCount()) - 1);
    }
    private static void line(Canvas cv, float x0, float y0, float x1, float y1, float w, int color) {
        P.setStyle(Paint.Style.STROKE); P.setStrokeWidth(w); P.setColor(color); P.setPathEffect(null);
        cv.drawLine(x0, y0, x1, y1, P);
    }
    private static void dots(Canvas cv, float x0, float x1, float y) {
        P.setStyle(Paint.Style.FILL); P.setColor(DARK);
        for (float x = x0; x <= x1; x += 13) cv.drawCircle(x, y, 2.4f, P);
    }
    private static void dashV(Canvas cv, float x, float y0, float y1) {
        P.setStyle(Paint.Style.STROKE); P.setStrokeWidth(2); P.setColor(MID);
        P.setPathEffect(new DashPathEffect(new float[] { 8, 7 }, 0));
        cv.drawLine(x, y0, x, y1, P);
        P.setPathEffect(null);
    }

    /**
     * 票的外形：上下锯齿（半圆咬口），左右在 notchYs 处各一个半圆缺口、缺口外伸出一小段横线。白底，黑线。
     */
    private static void outline(Canvas cv, float[] notchYs) {
        float l = 70, r = 930, t = 40, b = 1300, bite = 20, step = 62;
        Path body = new Path();
        body.addRect(l, t, r, b, Path.Direction.CW);
        Path cut = new Path();
        int n = (int) ((r - l) / step);
        float off = l + ((r - l) - (n - 1) * step) / 2f;
        for (int i = 0; i < n; i++) { cut.addCircle(off + i * step, t, bite, Path.Direction.CW); cut.addCircle(off + i * step, b, bite, Path.Direction.CW); }
        for (float y : notchYs) { cut.addCircle(l, y, 26, Path.Direction.CW); cut.addCircle(r, y, 26, Path.Direction.CW); }
        body.op(cut, Path.Op.DIFFERENCE);
        P.setPathEffect(null);
        P.setStyle(Paint.Style.FILL); P.setColor(Color.WHITE); cv.drawPath(body, P);
        P.setStyle(Paint.Style.STROKE); P.setColor(INK); P.setStrokeWidth(2); cv.drawPath(body, P);   // 外框细一点（群反馈 12-11）
        for (float y : notchYs) { line(cv, 10, y, 44, y, 3, INK); line(cv, 956, y, 990, y, 3, INK); }
    }

    /** 票头：左边小字栏头 / 大标题 / 副标题；竖线；右边编号、状态小字、状态大字。返回票头底边。 */
    private static float header(Canvas cv, String kicker, String big, String sub, String no, String statusLabel, String status) {
        text(cv, kicker, 110, 112, 26, SANS, DARK, Paint.Align.LEFT);
        float bs = 96;
        while (bs > 50 && width(big, bs, DISPLAY) > 560) bs -= 4;
        text(cv, big, 106, 212, bs, DISPLAY, INK, Paint.Align.LEFT);
        text(cv, sub, 110, 262, 24, SANS, DARK, Paint.Align.LEFT);
        line(cv, 700, 70, 700, 300, 3, INK);
        float ns = 26;
        while (ns > 16 && width(no, ns, Typeface.MONOSPACE) > 172) ns -= 1;   // 编号别压到竖线
        text(cv, no, 890, 112, ns, Typeface.MONOSPACE, INK, Paint.Align.RIGHT);
        text(cv, statusLabel, 890, 160, 22, SANS, DARK, Paint.Align.RIGHT);
        float ss = 104;
        status = L.t(status);   // 按译文量宽度（“读到 37%”的英文 / 日文更长，#459）
        while (ss > 36 && width(status, ss, SANS_B) > 180) ss -= 4;
        text(cv, status, 890, 270, ss, SANS_B, INK, Paint.Align.RIGHT);
        return 300;
    }

    /** 三栏信息条：{小标题, 值} x 3，上下点线。 */
    private static void infoRow(Canvas cv, float y, String[][] cols) {
        dots(cv, 100, 900, y);
        float[] xs = { 110, 395, 650 }, ends = { 375, 630, 900 };
        for (int i = 0; i < 3; i++) {
            text(cv, cols[i][0], xs[i], y + 40, 21, SANS, DARK, Paint.Align.LEFT);
            fit(cv, cols[i][1], xs[i], y + 88, ends[i] - xs[i] - 10, 38, 22, SERIF_B, INK);
            if (i > 0) line(cv, xs[i] - 18, y + 22, xs[i] - 18, y + 100, 2, DARK);
        }
        dots(cv, 100, 900, y + 118);
    }

    /** 五角星（空心 / 实心）。 */
    private static void star(Canvas cv, float cx, float cy, float r, boolean fill) {
        Path p = new Path();
        for (int i = 0; i < 10; i++) {
            double a = -Math.PI / 2 + i * Math.PI / 5;
            float rr = i % 2 == 0 ? r : r * 0.45f;
            float x = cx + (float) (rr * Math.cos(a)), y = cy + (float) (rr * Math.sin(a));
            if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
        }
        p.close();
        P.setPathEffect(null);
        P.setStyle(fill ? Paint.Style.FILL : Paint.Style.STROKE); P.setStrokeWidth(3); P.setColor(INK);
        cv.drawPath(p, P);
    }
    /** 星级的位置（详情页点星用）：第 i 颗星的中心 x（虚拟坐标），y 见 STAR_Y。 */
    static final float STAR_Y = 646, STAR_X0 = 132, STAR_DX = 52, STAR_R = 22;

    private static void cover(Canvas cv, Bitmap bm, String title, RectF r) {
        if (bm != null) { cv.drawBitmap(bm, null, r, null); }
        else {
            P.setStyle(Paint.Style.FILL); P.setColor(Color.WHITE); cv.drawRect(r, P);
            P.setStyle(Paint.Style.STROKE); P.setStrokeWidth(2); P.setColor(MID); cv.drawRect(r.left + 14, r.top + 14, r.right - 14, r.bottom - 14, P);
            String first = title != null && title.length() > 0 ? title.substring(0, 1) : "书";
            text(cv, first, r.centerX(), r.centerY() + 40, 120, SONG_B, DARK, Paint.Align.CENTER);
        }
        P.setStyle(Paint.Style.STROKE); P.setStrokeWidth(3); P.setColor(INK); cv.drawRect(r, P);
    }

    private static void progress(Canvas cv, float x, float y, float w, float frac) {
        P.setPathEffect(null);
        P.setStyle(Paint.Style.STROKE); P.setStrokeWidth(2); P.setColor(INK); cv.drawRect(x + 1, y + 1, x + w - 1, y + 15, P);   // 槽：黑细框，不再浅灰底
        P.setStyle(Paint.Style.FILL); cv.drawRect(x, y, x + w * Math.max(0.015f, Math.min(1f, frac)), y + 16, P);
    }

    /** 摘要格：{英文, 中文, 值}。 */
    private static void summary(Canvas cv, float y, String title, String[] groups, String[][] cells) {
        text(cv, title, 110, y + 40, 32, SANS_B, INK, Paint.Align.LEFT);
        line(cv, 100, y + 62, 900, y + 62, 3, INK);
        int n = cells.length;
        float colW = 800f / n;
        if (groups != null) {   // 分组小标题（今日 / 总计）：每组占两格，两边短线
            float gw = 800f / groups.length;
            for (int g = 0; g < groups.length; g++) {
                float cx = 100 + gw * g + gw / 2;
                text(cv, groups[g], cx, y + 100, 24, SANS, DARK, Paint.Align.CENTER);
                line(cv, 100 + gw * g + 20, y + 92, cx - 40, y + 92, 2, DARK);
                line(cv, cx + 40, y + 92, 100 + gw * (g + 1) - 20, y + 92, 2, DARK);
            }
        }
        float top = y + (groups != null ? 112 : 80);
        for (int i = 0; i < n; i++) {
            float x = 100 + colW * i + 12;
            text(cv, cells[i][0], x, top + 30, 20, SANS, DARK, Paint.Align.LEFT);
            text(cv, cells[i][1], x, top + 58, 22, SANS, DARK, Paint.Align.LEFT);
            fit(cv, cells[i][2], x, top + 118, colW - 24, 48, 24, SERIF_B, INK);
            if (i > 0) line(cv, 100 + colW * i, top + 6, 100 + colW * i, top + 130, 2, DARK);
        }
        line(cv, 100, top + 148, 900, top + 148, 2, DARK);
    }

    /** 条形码：按 seed 生成粗细不一的竖条（同一张票每次画都一样），两端带箭头。 */
    private static void barcode(Canvas cv, String seed, float y, float h, boolean arrows) {
        long v = 1125899906842597L;
        for (int i = 0; i < seed.length(); i++) v = 31 * v + seed.charAt(i);
        java.util.Random rnd = new java.util.Random(v);
        float x0 = arrows ? 170 : 120, x1 = arrows ? 830 : 880, x = x0;
        P.setStyle(Paint.Style.FILL); P.setColor(INK); P.setPathEffect(null);
        while (x < x1) {
            float w = 3 + rnd.nextInt(4) * 3;
            if (x + w > x1) break;
            cv.drawRect(x, y, x + w, y + h, P);
            x += w + 3 + rnd.nextInt(3) * 3;
        }
        if (arrows) {
            Path a = new Path();
            a.moveTo(x0 - 16, y + h / 2); a.lineTo(x0 - 2, y + h / 2 - 22); a.lineTo(x0 - 2, y + h / 2 + 22); a.close();
            a.moveTo(x1 + 16, y + h / 2); a.lineTo(x1 + 2, y + h / 2 - 22); a.lineTo(x1 + 2, y + h / 2 + 22); a.close();
            cv.drawPath(a, P);
        }
    }

    private static void footer(Canvas cv, String caption, int active) {
        text(cv, caption, 500, 1246, 21, SANS, DARK, Paint.Align.CENTER);
        P.setStyle(Paint.Style.FILL); P.setColor(INK);
        for (int i = 0; i < 5; i++) cv.drawCircle(452 + i * 24, 1268, i == active ? 5 : 3, P);
    }

    // ------------------------------------------------------------------ 读完票

    static void drawFinish(Canvas cv, RectF r, Journal.Ticket t, Bitmap coverBm) {
        enter(cv, r);
        outline(cv, new float[] { 860 });
        // 截至今天的阅读小票（R61 / #459）：同一个模板，没有票号（印日期），状态写“读到 N%”，读完的仍写“读完”
        final boolean prog = t.progress, partial = prog && !"读完".equals(t.status);
        String no = prog ? "NO. P" + t.end : "NO. T" + String.format(Locale.US, "%05d", t.no);
        if (!prog) header(cv, "读书票 · READING TICKET", "FINISHED", "读完一本书 / ONE BOOK, FINISHED", no, "状态 · STATUS", "读完");
        else if (partial) header(cv, "阅读小票 · READING TICKET", "SO FAR", "截至今天 / READING SO FAR", no, "状态 · STATUS", t.status);
        else header(cv, "阅读小票 · READING TICKET", "FINISHED", "读完一本书 / ONE BOOK, FINISHED", no, "状态 · STATUS", "读完");
        infoRow(cv, 318, new String[][] {
            { "开始日期 · START", t.start.length() == 0 ? "—" : Journal.fmtDate(t.start) },
            { partial ? "截至日期 · TO DATE" : "读完日期 · END", Journal.fmtDate(t.end) },
            { "历时 · DAYS", t.start.length() == 0 ? "—" : t.days() + " 天" } });
        // 书目
        text(cv, "书目 BOOK", 110, 500, 26, SANS, DARK, Paint.Align.LEFT);
        float y = para(cv, t.title, 110, 512, 540, 46, SONG_B, INK, 2);
        if (t.author.length() > 0) fit(cv, "作者：" + t.author, 110, y + 40, 540, 28, 20, SANS, DARK);
        if (!prog) {   // 现生成的小票不存，没地方记评分：不画星
            for (int i = 0; i < 5; i++) star(cv, STAR_X0 + i * STAR_DX, STAR_Y, STAR_R, i < t.stars);
            text(cv, t.stars > 0 ? "（我的评分）" : "（点星评分）", STAR_X0 + 5 * STAR_DX - 10, STAR_Y + 10, 24, SANS, DARK, Paint.Align.LEFT);
        }
        if (t.quote.length() > 0) {
            line(cv, 112, 692, 112, 770, 4, MID);
            para(cv, "“" + t.quote + "”", 128, 688, 520, 26, SONG, DARK, 3);
        } else if (t.weread) {
            text(cv, "数据来自微信读书", 110, 724, 28, SANS, DARK, Paint.Align.LEFT);
        } else {
            text(cv, "共翻 " + t.pages + " 页 · 划线 " + t.notes + " 条", 110, 724, 28, SANS, DARK, Paint.Align.LEFT);
        }
        int pct = partial ? Math.max(0, Math.min(100, t.pct)) : 100;
        progress(cv, 110, 790, 520, pct / 100f);
        text(cv, partial ? "读到" : "读完", 110, 840, 24, SANS, DARK, Paint.Align.LEFT);
        text(cv, pct + "%", 630, 840, 24, SANS_B, INK, Paint.Align.RIGHT);
        cover(cv, coverBm, t.title, new RectF(680, 470, 900, 800));
        dots(cv, 110, 890, 860);
        if (t.weread) summary(cv, 870, "微信读书 WEREAD", null, new String[][] {   // 接口不给翻页数，划线数也没有：不写 0
            { "READING TIME", "阅读时长", t.ms < 0 ? "—" : shortDur(t.ms) },
            { "PROGRESS", "阅读进度", t.pct + "%" },
            { "DAYS", "历时天数", t.start.length() == 0 ? "—" : String.valueOf(t.days()) } });
        else summary(cv, 870, partial ? "截至今天 SO FAR" : "阅读摘要 SUMMARY", null, new String[][] {
            { "READING TIME", "阅读时长", shortDur(t.ms) },
            { "PAGES", "翻页", String.valueOf(t.pages) },
            { "NOTES", "划线笔记", String.valueOf(t.notes) },
            { "DAYS", "历时天数", String.valueOf(t.days()) } });
        barcode(cv, (prog ? "P" + t.end : "T" + t.no) + t.title, 1124, 72, false);
        footer(cv, prog ? "阅读记录 · READING LOG · " + Journal.fmtDate(t.end) : "阅读记录 · READING LOG · T" + String.format(Locale.US, "%05d", t.no), 0);
        cv.restore();
    }

    // ------------------------------------------------------------------ 阅读日票

    static void drawDay(Canvas cv, RectF r, Day d) {
        enter(cv, r);
        outline(cv, new float[] { 860 });
        header(cv, "阅读日票", "READ RECEIPT", "今日阅读轨迹 / TODAY'S READING TRAIL", "NO. " + d.no, "状态", d.status);
        infoRow(cv, 318, new String[][] {
            { "开始日期 · DATE", d.startDate.length() > 0 ? d.startDate : "—" },
            { "今日星期 · DAY", d.weekday },
            { "当天日期 · DATE", d.date } });
        text(cv, "当前阅读 READING", 110, 500, 26, SANS, DARK, Paint.Align.LEFT);
        if (d.title.length() == 0) {
            para(cv, "今天还没有打开内置阅读器读书。读微信读书等应用的时间也会算进下面的“今日”。", 110, 520, 540, 32, SANS, INK, 4);
        } else {
            float y = para(cv, d.title, 110, 512, 540, 46, SONG_B, INK, 2);
            if (d.author.length() > 0) fit(cv, "作者：" + d.author, 110, y + 40, 540, 28, 20, SANS, DARK);
            for (int i = 0; i < 5; i++) star(cv, STAR_X0 + i * STAR_DX, STAR_Y, STAR_R, i < d.stars);
            text(cv, "本书已读：" + shortDur(d.bookMs), 110, 724, 30, SANS, INK, Paint.Align.LEFT);
            float frac = d.total > 0 ? d.at / (float) d.total : 0;
            progress(cv, 110, 770, 520, frac);
            text(cv, d.total > 0 ? d.at + " / " + d.total + " 页" : "—", 110, 830, 28, SANS, DARK, Paint.Align.LEFT);
            text(cv, d.total > 0 ? Math.round(frac * 100) + "%" : "", 630, 830, 28, SANS, DARK, Paint.Align.RIGHT);
            cover(cv, d.cover, d.title, new RectF(680, 470, 900, 800));
        }
        dots(cv, 110, 890, 860);
        summary(cv, 870, "今日摘要 SUMMARY", new String[] { "今日", "总计" }, new String[][] {
            { "PAGES READ", "阅读页数", d.todayPages + "页" },
            { "READING TIME", "阅读时长", shortMin(d.todayMin) },
            { "PAGES READ", "阅读页数", d.totalPages + "页" },
            { "READING TIME", "阅读时长", shortDur(d.totalMs) } });
        barcode(cv, "D" + d.no, 1140, 62, false);
        footer(cv, "阅读记录 · READING LOG · " + d.no, 1);
        cv.restore();
    }

    // ------------------------------------------------------------------ 阅读周票

    static void drawWeek(Canvas cv, RectF r, Week w) {
        enter(cv, r);
        outline(cv, new float[] { 640 });
        // 票头（右栏换成检票口）
        text(cv, "阅读周票 · READING WEEK PASS", 110, 112, 26, SANS, DARK, Paint.Align.LEFT);
        float bs = 96;
        while (bs > 50 && width("WEEK TICKET", bs, DISPLAY) > 600) bs -= 4;
        text(cv, "WEEK TICKET", 106, 212, bs, DISPLAY, INK, Paint.Align.LEFT);
        text(cv, "七日阅读路线 / SEVEN DAY LINE", 110, 262, 24, SANS, DARK, Paint.Align.LEFT);
        dashV(cv, 726, 70, 300);
        float wn = 24;
        while (wn > 15 && width("NO. " + w.no, wn, Typeface.MONOSPACE) > 150) wn -= 1;
        text(cv, "NO. " + w.no, 890, 108, wn, Typeface.MONOSPACE, INK, Paint.Align.RIGHT);
        text(cv, "连续 · STREAK", 890, 150, 20, SANS, DARK, Paint.Align.RIGHT);
        text(cv, w.gate, 890, 226, 72, DISPLAY, INK, Paint.Align.RIGHT);
        Path tri = new Path(); tri.moveTo(872, 248); tri.lineTo(896, 248); tri.lineTo(884, 264); tri.close();
        P.setStyle(Paint.Style.FILL); P.setColor(INK); cv.drawPath(tri, P);
        text(cv, "WEEK PASS", 890, 292, 20, SANS, DARK, Paint.Align.RIGHT);
        infoRow(cv, 318, new String[][] { { "周次 · WEEK", w.week }, { "起止日期 · VALID", w.range }, { "有效期 · VALID", "7 DAYS" } });
        // 七日路线：星期 / 日期 / 时长，一条线串起七个点（今天的点大一些），下面挂当天读的书
        float x0 = 160, step = 680f / 6;   // 两头留出书名的位置，不出票边
        for (int i = 0; i < 7; i++) {
            float cx = x0 + step * i;
            text(cv, w.dow[i], cx, 500, 24, SERIF_B, INK, Paint.Align.CENTER);
            text(cv, w.date[i], cx, 530, 20, SERIF, DARK, Paint.Align.CENTER);
            text(cv, shortMin(w.min[i]), cx, 562, 22, SERIF_B, w.min[i] > 0 ? INK : MID, Paint.Align.CENTER);
        }
        line(cv, 96, 596, 904, 596, 3, INK);
        for (int i = 0; i < 7; i++) {
            float cx = x0 + step * i;
            P.setStyle(Paint.Style.FILL); P.setColor(INK);
            cv.drawCircle(cx, 596, i == w.today ? 15 : 7, P);
            if (i == w.today) { P.setColor(Color.WHITE); cv.drawCircle(cx, 596, 6, P); }
        }
        dots(cv, 110, 890, 640);
        for (int i = 0; i < 7; i++) {
            float cx = x0 + step * i, y = 656;
            List<String[]> bl = w.books == null ? null : w.books[i];
            if (bl == null || bl.isEmpty()) continue;
            int shown = 0;
            for (String[] b : bl) {
                if (shown >= 3) break;
                line(cv, cx, y, cx, y + 26, 2, DARK);
                String t = "《" + b[1] + "》";
                float ts = 19;
                while (t.length() > 4 && width(t, ts, SONG_B) > step - 8) t = "《" + b[1].substring(0, Math.max(1, t.length() - 4)) + "…》";
                text(cv, t, cx, y + 52, ts, SONG_B, INK, Paint.Align.CENTER);
                text(cv, "第 " + b[2] + " 页", cx, y + 76, 17, SONG, DARK, Paint.Align.CENTER);
                y += 90; shown++;
            }
        }
        summary(cv, 940, "本周 WEEKLY", null, new String[][] {
            { "READING TIME", "阅读时长", shortMin(w.totalMin) },
            { "ACTIVE DAYS", "阅读天数", String.valueOf(w.activeDays) },
            { "FINISHED", "读完数量", String.valueOf(w.finished) },
            { "PAGES READ", "阅读页数", String.valueOf(w.pages) } });
        if (w.weread != null) text(cv, "微信读书本周 " + w.weread + " 小时（来自微信读书）", 500, 1212, 26, SONG_B, INK, Paint.Align.CENTER);   // 占条形码的位置
        else barcode(cv, "W" + w.no, 1180, 44, true);
        footer(cv, "保持阅读 · KEEP READING · " + w.week, 2);
        cv.restore();
    }

    // ------------------------------------------------------------------ 列表里的小票

    /** 票夹列表里的一张横向小票：左边书名 / 日期 / 时长，撕口，右边封面和日期戳。 */
    static void drawStub(Canvas cv, RectF r, Journal.Ticket t, Bitmap coverBm) {
        float w = r.width(), h = r.height();
        cv.save(); cv.translate(r.left, r.top);
        float u = h / 100f;
        float split = w - h * 0.75f;
        Path body = new Path();
        body.addRect(2, 2, w - 2, h - 2, Path.Direction.CW);
        Path cut = new Path();
        float bite = u * 5, step = u * 16;
        for (float y = step / 2; y < h; y += step) { cut.addCircle(0, y, bite * 0.8f, Path.Direction.CW); cut.addCircle(w, y, bite * 0.8f, Path.Direction.CW); }
        cut.addCircle(split, 0, bite * 1.3f, Path.Direction.CW); cut.addCircle(split, h, bite * 1.3f, Path.Direction.CW);
        body.op(cut, Path.Op.DIFFERENCE);
        P.setPathEffect(null);
        P.setStyle(Paint.Style.FILL); P.setColor(Color.WHITE); cv.drawPath(body, P);
        P.setStyle(Paint.Style.STROKE); P.setStrokeWidth(Math.max(1.5f, u * 0.42f)); P.setColor(INK); cv.drawPath(body, P);
        P.setStrokeWidth(Math.max(1f, u * 0.3f)); P.setColor(DARK); P.setPathEffect(new DashPathEffect(new float[] { u * 2, u * 1.6f }, 0));
        cv.drawLine(split, bite * 1.6f, split, h - bite * 1.6f, P); P.setPathEffect(null);

        float x = u * 8;
        text(cv, "读书票 · READING TICKET", x, u * 16, u * 6.5f, SANS, DARK, Paint.Align.LEFT);
        text(cv, "NO. T" + String.format(Locale.US, "%05d", t.no), split - u * 6, u * 16, u * 6.5f, Typeface.MONOSPACE, INK, Paint.Align.RIGHT);
        line(cv, x, u * 21, split - u * 6, u * 21, Math.max(2, u * 0.5f), INK);
        fit(cv, "《" + t.title + "》", x, u * 40, split - x - u * 8, u * 14, u * 8, SONG_B, INK);
        fit(cv, (t.author.length() > 0 ? t.author + " · " : "") + Journal.fmtDate(t.start) + " — " + Journal.fmtDate(t.end), x, u * 54, split - x - u * 8, u * 7.5f, u * 5, SANS, DARK);
        fit(cv, "阅读 " + Journal.fmtDur(t.ms) + (t.notes > 0 ? " · 划线 " + t.notes + " 条" : "") + (t.device.length() > 0 ? " · 来自 " + t.device : ""), x, u * 66, split - x - u * 8, u * 7.5f, u * 5, SANS, DARK);
        for (int i = 0; i < 5; i++) star(cv, x + u * 5 + i * u * 11, u * 77, u * 4, i < t.stars);
        // 底部小条形码
        cv.save(); cv.translate(x, u * 84); cv.scale((split - x - u * 10) / 760f, u * 9 / 80f); cv.translate(-120, 0);
        barcode(cv, "T" + t.no + t.title, 0, 80, false); cv.restore();

        float cw = h * 0.42f, chh = cw * 1.4f;
        RectF cr = new RectF(split + (w - split - cw) / 2, u * 8, split + (w - split + cw) / 2, u * 8 + chh);
        if (coverBm != null) cv.drawBitmap(coverBm, null, cr, null);
        else { P.setStyle(Paint.Style.FILL); P.setColor(Color.WHITE); cv.drawRect(cr, P);
               text(cv, t.title.length() > 0 ? t.title.substring(0, 1) : "书", cr.centerX(), cr.centerY() + cw * 0.18f, cw * 0.5f, SONG_B, DARK, Paint.Align.CENTER); }
        P.setStyle(Paint.Style.STROKE); P.setStrokeWidth(Math.max(1.5f, u * 0.5f)); P.setColor(INK); cv.drawRect(cr, P);
        String md = t.end.length() == 8 ? t.end.substring(4, 6) + "." + t.end.substring(6) : "";
        text(cv, md, cr.centerX(), cr.bottom + u * 12, u * 9, SERIF_B, INK, Paint.Align.CENTER);
        text(cv, t.end.length() == 8 ? t.end.substring(0, 4) + " 读完" : "", cr.centerX(), cr.bottom + u * 20, u * 6, SANS, DARK, Paint.Align.CENTER);
        cv.restore();
    }

    // ------------------------------------------------------------------ data

    static String shortDur(long ms) { return shortMin((int) (ms / 60000L)); }
    static String shortMin(int m) { return m < 60 ? m + "m" : (m / 60) + "h " + (m % 60 < 10 ? "0" : "") + (m % 60) + "m"; }

    private static final String[] CN_DOW = { "周日", "周一", "周二", "周三", "周四", "周五", "周六" };
    private static final String[] EN_DOW = { "SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT" };

    /** 今天的日票数据：书 = 最近一次在内置阅读器里读的（今天读过的优先）。 */
    static Day dayData(Context c) {
        Day d = new Day();
        Calendar cal = Calendar.getInstance();
        String today = Journal.today();
        d.no = "D" + today;
        d.weekday = CN_DOW[cal.get(Calendar.DAY_OF_WEEK) - 1] + " · " + EN_DOW[cal.get(Calendar.DAY_OF_WEEK) - 1];
        d.date = Journal.fmtDate(today);
        d.todayMin = Journal.minutes(c, today);
        d.todayPages = Journal.dayPages(c, today);
        d.status = d.todayMin >= Journal.MIN_DAY_MIN ? "在读" : d.todayMin > 0 ? "开卷" : "待读";
        String path = null, title = null;
        List<String[]> books = Journal.dayBooks(c, today);
        if (!books.isEmpty()) {
            String k = books.get(books.size() - 1)[0];
            path = Journal.p(c).getString("b." + k + ".p", null); title = books.get(books.size() - 1)[1];
        } else {
            for (Lib.Book b : Lib.recentlyRead(1)) if (b.lastRead > 0) { path = b.path; title = b.title; }
        }
        if (path != null) {
            d.path = path; d.title = title == null ? "" : title;
            d.author = Journal.bookStr(c, path, title, "a");
            for (Lib.Book b : Lib.all()) if (b.path.equals(path) && b.author != null && b.author.length() > 0) d.author = b.author;
            d.startDate = Journal.fmtDate(Journal.bookStr(c, path, title, "s"));
            d.at = Journal.bookInt(c, path, title, "at"); d.total = Journal.bookInt(c, path, title, "tot");
            d.bookMs = Journal.bookMs(c, path, title, "");
            d.totalPages = Journal.bookInt(c, path, title, "pg");
            d.totalMs = d.bookMs;
        }
        return d;
    }

    @SuppressWarnings("unchecked")
    static Week weekData(Context c) {
        Week w = new Week();
        Calendar cal = Calendar.getInstance();
        cal.setFirstDayOfWeek(Calendar.MONDAY);
        int dow = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7;   // 周一 = 0
        cal.add(Calendar.DAY_OF_MONTH, -dow);
        w.today = dow;
        Calendar wk = (Calendar) cal.clone(); wk.setMinimalDaysInFirstWeek(4);
        int weekNo = wk.get(Calendar.WEEK_OF_YEAR);
        w.week = "W" + weekNo;
        w.no = "WT" + cal.get(Calendar.YEAR) + "-" + (weekNo < 10 ? "0" : "") + weekNo;
        w.gate = String.valueOf(Journal.streak(c));
        SimpleDateFormat md = new SimpleDateFormat("MM.dd", Locale.US), ymd = new SimpleDateFormat("yyyy.MM.dd", Locale.US);
        String first = ymd.format(cal.getTime());
        w.books = new List[7];
        String startKey = Journal.day(cal.getTimeInMillis());
        for (int i = 0; i < 7; i++) {
            String d = Journal.day(cal.getTimeInMillis());
            w.dow[i] = new String[] { "MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN" }[i];
            w.date[i] = md.format(cal.getTime());
            w.min[i] = Journal.minutes(c, d);
            w.books[i] = Journal.dayBooks(c, d);
            w.totalMin += w.min[i];
            if (w.min[i] >= Journal.MIN_DAY_MIN) w.activeDays++;
            w.pages += Journal.dayPages(c, d);
            if (i < 6) cal.add(Calendar.DAY_OF_MONTH, 1);
        }
        String endKey = Journal.day(cal.getTimeInMillis());
        w.range = first + " — " + md.format(cal.getTime());
        for (Journal.Ticket t : Journal.tickets(c)) if (t.end.compareTo(startKey) >= 0 && t.end.compareTo(endKey) <= 0) w.finished++;
        w.weread = WeRead.weekHours(c);
        return w;
    }

    /** 画成整屏图片（屏保 / 存图）：白底，票居中，四周留白。 */
    static Bitmap render(Context c, int kind, Journal.Ticket t, int w, int h) {
        Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bm);
        cv.drawColor(Color.WHITE);
        RectF r = new RectF(w * 0.03f, h * 0.03f, w * 0.97f, h * 0.97f);
        if (kind == K_FINISH && t != null) drawFinish(cv, r, t, Journal.ticketCover(c, t, 330, 495));
        else if (kind == K_DAY) { Day d = dayData(c); if (d.path.length() > 0) d.cover = Journal.coverFor(c, d.path, 330, 495); drawDay(cv, r, d); }
        else drawWeek(cv, r, weekData(c));
        return bm;
    }

    static String today() { return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()); }
}
