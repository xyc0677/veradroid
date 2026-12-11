package com.veradroid.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Calendar;
import java.util.List;

/**
 * 阅读档案：概览（连续天数、累计）、日历（按月的阅读热力格）、成就（徽章墙）、读书票（读完一本书发一张）。
 * 墨水屏：一屏一页，划动或底部“上一页 / 下一页”翻，不滚动；只用黑白灰。
 * Intent extra "ticket"=N：直接打开第 N 张票（阅读器读完时的“看看读书票”）。
 */
public class JournalActivity extends Activity {
    private static final int T_OVERVIEW = 0, T_CAL = 1, T_BADGE = 2, T_TICKET = 3;
    private static final String[] TABS = { "概览", "日历", "成就", "读书票" };

    private int tab = T_OVERVIEW, pageNo = 0, pageCount = 1;
    private int monthOffset = 0;          // 日历：0 = 本月，-1 = 上个月…
    private int openTicket = 0;           // >0：读书票栏里放大显示这一张
    private LinearLayout tabRow;
    private PagedBox body;
    private TextView pager;
    private final Handler ui = new Handler();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        readIntent(getIntent());

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(16), dp(8), dp(16), dp(8));
        setContentView(page);

        TextView title = Ui.text(this, "阅读档案", 30, true);
        title.setPadding(0, dp(8), 0, dp(6));
        page.addView(title);

        tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        page.addView(tabRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        page.addView(Ui.rule(this, dp(2), Color.BLACK));

        body = new PagedBox(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(10), 0, dp(6));
        body.setListener(new PagedBox.Listener() { @Override public void onPage(int dir) { turn(dir); } });
        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.addView(Ui.button(this, "返回", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (tab == T_TICKET && (openTicket > 0 || artKind >= 0)) { openTicket = 0; artKind = -1; render(); } else finish();
            }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        actions.addView(Ui.button(this, "‹", 18, false, new View.OnClickListener() {
            @Override public void onClick(View v) { turn(-1); }
        }), new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        pager = Ui.text(this, "", 15, false);
        pager.setGravity(Gravity.CENTER);
        actions.addView(pager, new LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT));
        actions.addView(Ui.button(this, "›", 18, false, new View.OnClickListener() {
            @Override public void onClick(View v) { turn(1); }
        }), new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(actions);
        Blocks.restyle(this, page, title, actions, "Reading journal");
        Journal.check(getApplicationContext());
        render();
        // 同一账号多设备互通开着：进来时同步一次（成就、读书票、阅读日历），回来后重画
        if (Stats.syncEnabled(this)) Stats.syncAsync(this, false, false, new Stats.SyncCallback() {
            @Override public void onResult(boolean ok, String msg) { ui.post(new Runnable() { @Override public void run() { if (!isFinishing()) render(); } }); }
        });
    }

    /** 启动参数：tab=0..3 分栏；ticket=N 打开第 N 张读完票；art=1 今日日票、art=2 本周周票。 */
    private void readIntent(android.content.Intent it) {
        openTicket = it.getIntExtra("ticket", 0);
        tab = Math.max(0, Math.min(T_TICKET, it.getIntExtra("tab", T_OVERVIEW)));
        int art = it.getIntExtra("art", 0);
        artKind = art == 1 ? TicketArt.K_DAY : art == 2 ? TicketArt.K_WEEK : -1;
        if (openTicket > 0 || artKind >= 0) tab = T_TICKET;
        pageNo = 0;
    }

    @Override protected void onNewIntent(android.content.Intent it) {
        super.onNewIntent(it);
        setIntent(it);
        readIntent(it);
        if (body != null) render();
    }

    private void turn(int dir) {
        if (tab == T_CAL) { monthOffset = Math.min(0, monthOffset - dir); render(); return; }   // 日历：左划 = 上个月
        int n = pageNo + dir;
        if (n < 0 || n >= pageCount) return;
        pageNo = n;
        render();
    }

    private void setTab(int t) {
        if (t == tab && openTicket == 0 && artKind < 0) return;
        tab = t; pageNo = 0; openTicket = 0; artKind = -1; monthOffset = 0;
        render();
    }

    private void render() {
        tabRow.removeAllViews();
        for (int i = 0; i < TABS.length; i++) {
            final int t = i;
            TextView tv = Ui.text(this, TABS[i], 18, i == tab);
            tv.setGravity(Gravity.CENTER);
            if (i == tab) { tv.setBackgroundColor(Color.BLACK); tv.setTextColor(Color.WHITE); }
            tv.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { setTab(t); } });
            tabRow.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }
        body.removeAllViews();
        pageCount = 1;
        switch (tab) {
            case T_OVERVIEW: overview(); break;
            case T_CAL: calendar(); break;
            case T_BADGE: badges(); break;
            default: tickets(); break;
        }
        if (tab == T_CAL) pager.setText(monthOffset == 0 ? "本月" : (-monthOffset) + " 月前");
        else pager.setText(pageCount > 1 ? (pageNo + 1) + " / " + pageCount : "");
    }

    // ------------------------------------------------------------------ 概览

    private void overview() {
        int streak = Journal.streak(this), best = Journal.bestStreak(this);
        LinearLayout big = new LinearLayout(this);
        big.setOrientation(LinearLayout.HORIZONTAL);
        big.addView(stat(String.valueOf(streak), "连续阅读（天）"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        big.addView(stat(String.valueOf(best), "最长连续（天）"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        body.addView(big);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(14), 0, 0);
        row2.addView(stat(String.valueOf(Journal.totalMs(this) / 3600000L), "累计（小时）"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row2.addView(stat(String.valueOf(Journal.finishedCount(this)), "读完（本）"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row2.addView(stat(Journal.unlockedCount(this) + "/" + Journal.badgeTotal(), "成就"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        body.addView(row2);

        body.addView(Blocks.sectionTitle(this, "最近 7 天", 20));
        body.addView(new WeekBars(this), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)));

        int today = Journal.minutes(this, Journal.today());
        String tip;
        if (today >= Journal.MIN_DAY_MIN) tip = "今天已经读了 " + today + " 分钟，连续阅读算上今天了。";
        else if (streak > 0) tip = "今天再读 " + (Journal.MIN_DAY_MIN - today) + " 分钟，连续阅读就到第 " + (streak + 1) + " 天。";
        else tip = "每天读满 " + Journal.MIN_DAY_MIN + " 分钟算一天。内置阅读器和微信读书等阅读应用的时间都算。";
        TextView t = Ui.text(this, tip, 16, false);
        t.setPadding(0, dp(14), 0, 0);
        body.addView(t);
        final boolean auto = Journal.autoSaver(this);
        android.widget.Button sv = Ui.button(this, auto ? "屏保自动用今日日票：开" : "屏保自动用今日日票：关", 15, auto, new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean on = !Journal.autoSaver(JournalActivity.this);
                Journal.setAutoSaver(JournalActivity.this, on);
                VeraToast.show(JournalActivity.this, on ? "已打开：今天的阅读日票放进了屏保图片，读一段会自动更新（屏保设置里选“我的图片”）" : "已关闭，屏保里的今日日票已移除");
                render();
            }
        });
        LinearLayout.LayoutParams svl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svl.topMargin = dp(16);
        body.addView(sv, svl);
        int nd = Journal.p(this).getInt("o.devices", 0);
        String syncLine = Stats.syncEnabled(this)
            ? (nd > 1 ? "已和同一账号的 " + (nd - 1) + " 台设备互通：成就、读书票、日历都是合起来的。网页 veradroid.wenjin.jp → 个人中心 → 阅读档案 也能看。" : "多设备互通已开：同一账号的其它 Kindle 同步后会合在一起，网页“阅读档案”也能看。")
            : "想让多台 Kindle 的成就和读书票合在一起、在网页上看：设置 → 使用统计 → 绑定账号并打开“多设备互通”。";
        TextView syn = Ui.text(this, syncLine, 14, false);
        syn.setTextColor(Color.DKGRAY);
        syn.setPadding(0, dp(10), 0, 0);
        body.addView(syn);
        TextView note = Ui.text(this, "读完一本书（读到最后一页，或在书库里标为已读）会得到一张读书票。", 14, false);
        note.setTextColor(Color.DKGRAY);
        note.setPadding(0, dp(8), 0, 0);
        body.addView(note);
    }

    private View stat(String value, String label) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView v = Ui.text(this, value, 40, true);
        v.setGravity(Gravity.CENTER);
        TextView l = Ui.text(this, label, 14, false);
        l.setTextColor(Color.DKGRAY);
        l.setGravity(Gravity.CENTER);
        box.addView(v);
        box.addView(l);
        return box;
    }

    /** 最近 7 天每天的分钟数，竖条。 */
    private class WeekBars extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        WeekBars(Context c) { super(c); }
        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            int[] m = new int[7]; String[] lab = new String[7];
            Calendar cal = Calendar.getInstance();
            cal.add(Calendar.DAY_OF_MONTH, -6);
            int max = 30;
            String[] wk = { "日", "一", "二", "三", "四", "五", "六" };
            for (int i = 0; i < 7; i++) {
                m[i] = Journal.minutes(getContext(), Journal.day(cal.getTimeInMillis()));
                lab[i] = i == 6 ? "今" : wk[cal.get(Calendar.DAY_OF_WEEK) - 1];
                max = Math.max(max, m[i]);
                cal.add(Calendar.DAY_OF_MONTH, 1);
            }
            float txt = dp(13);
            p.setTextSize(txt);
            p.setTextAlign(Paint.Align.CENTER);
            float colW = w / 7f, barW = colW * 0.5f, top = txt + dp(4), bottom = h - txt - dp(6);
            p.setColor(Color.LTGRAY);
            p.setStrokeWidth(dp(1));
            cv.drawLine(0, bottom, w, bottom, p);
            for (int i = 0; i < 7; i++) {
                float cx = colW * i + colW / 2;
                float bh = (bottom - top) * m[i] / max;
                p.setStyle(Paint.Style.FILL);
                p.setColor(m[i] >= Journal.MIN_DAY_MIN ? Color.BLACK : Color.GRAY);
                if (m[i] > 0) cv.drawRect(cx - barW / 2, bottom - Math.max(dp(2), bh), cx + barW / 2, bottom, p);
                p.setColor(Color.BLACK);
                if (m[i] > 0) cv.drawText(String.valueOf(m[i]), cx, bottom - Math.max(dp(2), bh) - dp(4), p);
                cv.drawText(lab[i], cx, h - dp(2), p);
            }
        }
    }

    // ------------------------------------------------------------------ 日历

    private void calendar() {
        final Calendar cal = Calendar.getInstance();
        cal.set(Calendar.DAY_OF_MONTH, 1);
        cal.add(Calendar.MONTH, monthOffset);
        int y = cal.get(Calendar.YEAR), mo = cal.get(Calendar.MONTH) + 1;
        TextView head = Ui.text(this, y + " 年 " + mo + " 月", 22, true);
        head.setGravity(Gravity.CENTER);
        head.setPadding(0, 0, 0, dp(8));
        body.addView(head);
        body.addView(new MonthGrid(this, cal), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        int total = 0, days = 0, n = cal.getActualMaximum(Calendar.DAY_OF_MONTH);
        Calendar c2 = (Calendar) cal.clone();
        for (int d = 1; d <= n; d++) {
            int m = Journal.minutes(this, Journal.day(c2.getTimeInMillis()));
            total += m; if (m >= Journal.MIN_DAY_MIN) days++;
            c2.add(Calendar.DAY_OF_MONTH, 1);
        }
        TextView sum = Ui.text(this, "这个月读了 " + days + " 天，共 " + Journal.fmtDur(total * 60000L) + "。格子越黑读得越久；左右划动换月份。", 15, false);
        sum.setPadding(0, dp(8), 0, 0);
        body.addView(sum);
    }

    private class MonthGrid extends View {
        private final Calendar first;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        MonthGrid(Context c, Calendar first) { super(c); this.first = (Calendar) first.clone(); }
        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            String[] wk = { "日", "一", "二", "三", "四", "五", "六" };
            float headH = dp(28);
            float cw = w / 7f, ch = Math.min(cw, (h - headH) / 6f);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(dp(14));
            p.setColor(Color.DKGRAY);
            for (int i = 0; i < 7; i++) cv.drawText(wk[i], cw * i + cw / 2, dp(18), p);
            int lead = first.get(Calendar.DAY_OF_WEEK) - 1;
            int n = first.getActualMaximum(Calendar.DAY_OF_MONTH);
            Calendar d = (Calendar) first.clone();
            String today = Journal.today();
            for (int i = 0; i < n; i++) {
                int cell = lead + i, col = cell % 7, row = cell / 7;
                float x = cw * col, yy = headH + ch * row, pad = dp(3);
                String key = Journal.day(d.getTimeInMillis());
                int m = Journal.minutes(getContext(), key);
                int shade = m <= 0 ? 255 : m < Journal.MIN_DAY_MIN ? 225 : m < 30 ? 170 : m < 60 ? 110 : m < 120 ? 55 : 0;
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.rgb(shade, shade, shade));
                RectF r = new RectF(x + pad, yy + pad, x + cw - pad, yy + ch - pad);
                cv.drawRoundRect(r, dp(4), dp(4), p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(key.equals(today) ? dp(3) : dp(1));
                p.setColor(key.equals(today) ? Color.BLACK : Color.LTGRAY);
                cv.drawRoundRect(r, dp(4), dp(4), p);
                p.setStyle(Paint.Style.FILL);
                p.setColor(shade < 128 ? Color.WHITE : Color.BLACK);
                p.setTextSize(dp(15));
                cv.drawText(String.valueOf(i + 1), x + cw / 2, yy + ch / 2 - dp(2), p);
                if (m > 0) { p.setTextSize(dp(11)); cv.drawText(m + "′", x + cw / 2, yy + ch / 2 + dp(14), p); }
                d.add(Calendar.DAY_OF_MONTH, 1);
            }
        }
    }

    // ------------------------------------------------------------------ 成就

    private void badges() {
        List<Journal.Badge> all = Journal.badges(this);
        // 已解锁的在前，同组内按定义顺序
        java.util.Collections.sort(all, new java.util.Comparator<Journal.Badge>() {
            @Override public int compare(Journal.Badge a, Journal.Badge b) {
                if (a.unlocked() != b.unlocked()) return a.unlocked() ? -1 : 1;
                return a.group - b.group;
            }
        });
        int cols = 3, rows = 4, per = cols * rows;
        pageCount = Math.max(1, (all.size() + per - 1) / per);
        pageNo = Math.min(pageNo, pageCount - 1);
        for (int r = 0; r < rows; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < cols; c++) {
                int i = pageNo * per + r * cols + c;
                View cell = i < all.size() ? badgeCell(all.get(i)) : new View(this);
                row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            }
            body.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }
    }

    private View badgeCell(final Journal.Badge b) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.addView(new BadgeView(this, b), new LinearLayout.LayoutParams(dp(78), dp(78)));
        TextView n = Ui.text(this, b.name, 15, b.unlocked());
        n.setGravity(Gravity.CENTER);
        n.setTextColor(b.unlocked() ? Color.BLACK : Color.GRAY);
        box.addView(n);
        TextView s = Ui.text(this, b.unlocked() ? Journal.fmtDate(b.date) : Math.min(b.have, b.need) + " / " + b.need, 12, false);
        s.setGravity(Gravity.CENTER);
        s.setTextColor(Color.DKGRAY);
        box.addView(s);
        box.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            new VeraDialog.Builder(JournalActivity.this).title(b.name)
                .message(b.desc + "\n\n" + (b.unlocked() ? "获得于 " + Journal.fmtDate(b.date) : "进度：" + Math.min(b.have, b.need) + " / " + b.need))
                .positive("好", null).show();
        } });
        return box;
    }

    /** 徽章：已解锁 = 黑底白字的齿边圆章；没解锁 = 灰色虚线圆。 */
    static class BadgeView extends View {
        private final Journal.Badge b;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        BadgeView(Context c, Journal.Badge b) { super(c); this.b = b; }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2, r = Math.min(w, h) / 2 - 2;
            if (b.unlocked()) {
                // 齿边（像邮票 / 印章）：24 个小三角
                Path path = new Path();
                int teeth = 24;
                for (int i = 0; i <= teeth * 2; i++) {
                    double a = Math.PI * i / teeth;
                    float rr = i % 2 == 0 ? r : r * 0.9f;
                    float x = cx + (float) (rr * Math.cos(a)), y = cy + (float) (rr * Math.sin(a));
                    if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
                }
                path.close();
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.BLACK);
                cv.drawPath(path, p);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(Color.WHITE);
                p.setStrokeWidth(r * 0.04f);
                cv.drawCircle(cx, cy, r * 0.72f, p);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.WHITE);
            } else {
                p.setStyle(Paint.Style.STROKE);
                p.setColor(Color.GRAY);
                p.setStrokeWidth(r * 0.05f);
                p.setPathEffect(new DashPathEffect(new float[] { r * 0.12f, r * 0.1f }, 0));
                cv.drawCircle(cx, cy, r * 0.85f, p);
                p.setPathEffect(null);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.GRAY);
            }
            p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            float ts = b.mark.length() >= 3 ? r * 0.5f : b.mark.length() == 2 ? r * 0.62f : r * 0.8f;
            p.setTextSize(ts);
            Paint.FontMetrics fm = p.getFontMetrics();
            cv.drawText(b.mark, cx, cy - (fm.ascent + fm.descent) / 2, p);
        }
    }

    // ------------------------------------------------------------------ 读书票

    private int artKind = -1;   // 票夹里正在看的整张票：TicketArt.K_DAY / K_WEEK；读完票用 openTicket

    private void tickets() {
        final List<Journal.Ticket> all = Journal.tickets(this);
        if (artKind == TicketArt.K_DAY || artKind == TicketArt.K_WEEK) { artDetail(artKind, null); return; }
        if (openTicket > 0) {
            for (Journal.Ticket t : all) if (t.no == openTicket) { artDetail(TicketArt.K_FINISH, t); return; }
            openTicket = 0;
        }
        // 顶上两张“随时有”的票：今日日票、本周周票
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.addView(Ui.button(this, "今日日票 ›", 16, true, new View.OnClickListener() {
            @Override public void onClick(View v) { artKind = TicketArt.K_DAY; render(); } }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp2.leftMargin = dp(8);
        top.addView(Ui.button(this, "本周周票 ›", 16, true, new View.OnClickListener() {
            @Override public void onClick(View v) { artKind = TicketArt.K_WEEK; render(); } }), lp2);
        body.addView(top);
        if (all.isEmpty()) {
            TextView t = Ui.text(this, "还没有读完的书。\n\n读完一本书（在内置阅读器里读到最后一页，或在书库里长按书 → 标为已读），会得到一张读完票：印着书名、读书起止日期、阅读时长、你的评分和第一条划线。", 17, false);
            t.setPadding(0, dp(24), 0, 0);
            body.addView(t);
            return;
        }
        int per = 3;
        pageCount = (all.size() + per - 1) / per;
        pageNo = Math.min(pageNo, pageCount - 1);
        for (int i = pageNo * per; i < pageNo * per + per; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
            lp.topMargin = dp(10);
            if (i >= all.size()) { body.addView(new View(this), lp); continue; }
            final Journal.Ticket t = all.get(i);
            StubView sv = new StubView(this, t);
            sv.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { openTicket = t.no; render(); } });
            body.addView(sv, lp);
        }
    }

    /** 整张票：读完票（可以点星评分）、日票、周票；下面“设为屏保 / 存成图片”。 */
    private void artDetail(final int kind, final Journal.Ticket t) {
        final ArtView av = new ArtView(this, kind, t);
        body.addView(av, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, 0);
        row.addView(Ui.button(this, "设为屏保", 15, false, new View.OnClickListener() {
            @Override public void onClick(View v) { saveArt(kind, t, true); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.leftMargin = dp(8);
        row.addView(Ui.button(this, "存成图片", 15, false, new View.OnClickListener() {
            @Override public void onClick(View v) { saveArt(kind, t, false); }
        }), lp);
        body.addView(row);
    }

    /** 画成整屏图片：屏保目录（屏保轮播会用到）或 VeraDroid/tickets。日票 / 周票按日期命名，同一天 / 同一周覆盖。 */
    private void saveArt(final int kind, final Journal.Ticket t, final boolean saver) {
        final int w = getResources().getDisplayMetrics().widthPixels, h = getResources().getDisplayMetrics().heightPixels;
        final Context app = getApplicationContext();
        VeraToast.show(this, "正在生成…");
        new Thread(new Runnable() { @Override public void run() {
            String msg;
            try {
                Bitmap bm = TicketArt.render(app, kind, t, w, h);
                File dir = new File(saver ? "/data/media/0/Screensaver" : "/data/media/0/VeraDroid/tickets");
                dir.mkdirs();
                String name = kind == TicketArt.K_FINISH ? "读完票-" + String.format(java.util.Locale.US, "%04d", t.no)
                    : kind == TicketArt.K_DAY ? "阅读日票-" + Journal.today() : "阅读周票-" + TicketArt.weekData(app).no;
                if (saver && kind != TicketArt.K_FINISH) {   // 屏保里只留一张最新的日票 / 周票
                    String pfx = kind == TicketArt.K_DAY ? "阅读日票-" : "阅读周票-";
                    File[] old = dir.listFiles();
                    if (old != null) for (File f : old) if (f.getName().startsWith(pfx)) f.delete();
                }
                File f = new File(dir, name + ".png");
                FileOutputStream o = new FileOutputStream(f);
                try { bm.compress(Bitmap.CompressFormat.PNG, 100, o); } finally { o.close(); }
                f.setReadable(true, false);
                msg = saver ? "已放进屏保图片（屏保设置里选“我的图片”就会轮到它）" : "已存到 " + f.getPath();
            } catch (Throwable e) { msg = "没存成：" + e.getMessage(); }
            final String fm = msg;
            ui.post(new Runnable() { @Override public void run() { VeraToast.show(app, fm); } });
        } }).start();
    }

    /** 整张票（TicketArt）。读完票：点星星打分。 */
    private class ArtView extends View {
        final int kind; final Journal.Ticket t;
        Bitmap cover; boolean asked;
        TicketArt.Day day; TicketArt.Week week;
        ArtView(Context c, int kind, Journal.Ticket t) {
            super(c); this.kind = kind; this.t = t;
            if (kind == TicketArt.K_DAY) day = TicketArt.dayData(c);
            if (kind == TicketArt.K_WEEK) week = TicketArt.weekData(c);
        }
        private RectF area() { return new RectF(0, 0, getWidth(), getHeight()); }
        @Override protected void onDraw(Canvas cv) {
            if (!asked) {
                asked = true;
                final Context app = getContext().getApplicationContext();
                final String p = kind == TicketArt.K_FINISH ? t.path : day != null ? day.path : "";
                if (p != null && p.length() > 0) new Thread(new Runnable() { @Override public void run() {
                    final Bitmap bm = kind == TicketArt.K_FINISH ? Journal.ticketCover(app, t, 330, 495) : Journal.coverFor(app, p, 330, 495);
                    if (bm != null) post(new Runnable() { @Override public void run() { cover = bm; if (day != null) day.cover = bm; invalidate(); } });
                } }).start();
            }
            if (kind == TicketArt.K_FINISH) TicketArt.drawFinish(cv, area(), t, cover);
            else if (kind == TicketArt.K_DAY) TicketArt.drawDay(cv, area(), day);
            else TicketArt.drawWeek(cv, area(), week);
        }
        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            if (kind != TicketArt.K_FINISH || e.getAction() != android.view.MotionEvent.ACTION_UP) return true;
            if (t.device.length() > 0) { VeraToast.show(getContext(), "这张票是在「" + t.device + "」上读完的，评分请在那台设备上改"); return true; }
            float s = Math.min(getWidth() / TicketArt.VW, getHeight() / TicketArt.VH);
            float ox = (getWidth() - TicketArt.VW * s) / 2f, oy = (getHeight() - TicketArt.VH * s) / 2f;
            float vx = (e.getX() - ox) / s, vy = (e.getY() - oy) / s;
            if (Math.abs(vy - TicketArt.STAR_Y) < 40) {
                int i = Math.round((vx - TicketArt.STAR_X0) / TicketArt.STAR_DX);
                if (i >= 0 && i < 5) {
                    int stars = t.stars == i + 1 ? 0 : i + 1;   // 再点同一颗 = 清掉
                    t.stars = stars;
                    Journal.setStars(getContext(), t.no, stars);
                    invalidate();
                }
            }
            return true;
        }
    }

    /** 票夹列表里的一张横向小票。 */
    private class StubView extends View {
        final Journal.Ticket t; Bitmap cover; boolean asked;
        StubView(Context c, Journal.Ticket t) { super(c); this.t = t; }
        @Override protected void onDraw(Canvas cv) {
            if (!asked && t.path.length() > 0) {
                asked = true;
                final Context app = getContext().getApplicationContext();
                new Thread(new Runnable() { @Override public void run() {
                    final Bitmap bm = Journal.ticketCover(app, t, 200, 300);
                    if (bm != null) post(new Runnable() { @Override public void run() { cover = bm; invalidate(); } });
                } }).start();
            }
            TicketArt.drawStub(cv, new RectF(0, 0, getWidth(), getHeight()), t, cover);
        }
    }

    private int dp(int v) { return Ui.dp(this, v); }

    @Override protected void onResume() {
        super.onResume();
        StatusBarService.suppress(this, StatusBarService.hideOnSubPage(this));
        StatusBarService.refresh(this);
    }
    @Override protected void onPause() {
        StatusBarService.suppress(this, false);
        StatusBarService.refresh(this);
        super.onPause();
    }
    @Override protected void onDestroy() {
        StatusBarService.suppress(this, false);
        super.onDestroy();
    }
}
