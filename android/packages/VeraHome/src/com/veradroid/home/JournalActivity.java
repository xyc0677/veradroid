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
    private static final int T_OVERVIEW = 0, T_CAL = 1, T_BADGE = 2, T_TICKET = 3, T_BOOKS = 4;
    private static final String[] TABS = { "概览", "日历", "成就", "读书票", "按书" };   // R30：按书放最后，tab=0..3 的老入口不变

    private int tab = T_OVERVIEW, pageNo = 0, pageCount = 1;
    private int monthOffset = 0;          // 日历：0 = 本月，-1 = 上个月…
    private int openTicket = 0;           // >0：读书票栏里放大显示这一张
    private Journal.Ticket progressT;     // 截至今天的阅读小票（R61 / #459，书库长按 / 阅读器菜单打开），null = 没有
    private LinearLayout tabRow;
    private PagedBox body;
    private TextView pager;
    private Blocks.Pager bpager;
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
        if (Blocks.on(this)) {   // 第十七轮：分栏是一排文字标签（当前的粗体 + 下划线），下面一条细线；不再是黑底方块 + 2dp 粗线
            page.addView(tabRow, Blocks.match());
            page.addView(Blocks.hair(this));
        } else {
        page.addView(tabRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        page.addView(Ui.rule(this, dp(2), Color.BLACK));
        }

        body = new PagedBox(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(10), 0, dp(6));
        body.setListener(new PagedBox.Listener() { @Override public void onPage(int dir) { turn(dir); } });
        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.addView(Ui.button(this, "返回", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (progressT != null) { finish(); return; }   // 从书库 / 阅读器直接来看小票的：返回就回去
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
        if (Blocks.on(this)) {   // 方块风格：底部“‹ 页码 ›”换成和别的页面一样的翻页条
            int at = page.indexOfChild(actions);
            page.removeView(actions);
            bpager = new Blocks.Pager(this, new Blocks.Pager.Listener() { @Override public void onPage(int dir) { turn(dir); } });
            if (at >= 0) page.addView(bpager, at, Blocks.gap(this, 8));
        }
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
        tab = Math.max(0, Math.min(T_BOOKS, it.getIntExtra("tab", T_OVERVIEW)));
        int art = it.getIntExtra("art", 0);
        artKind = art == 1 ? TicketArt.K_DAY : art == 2 ? TicketArt.K_WEEK : -1;
        progressT = null;
        String pp = it.getStringExtra("progress_path");
        if (pp != null && pp.length() > 0)
            progressT = Journal.progressTicket(this, pp, it.getStringExtra("progress_title"), it.getStringExtra("progress_author"), it.getIntExtra("progress_pct", -1));
        if (it.getBooleanExtra("weread_ticket", false)) progressT = WeRead.ticket(this);
        if (openTicket > 0 || artKind >= 0 || progressT != null) tab = T_TICKET;
        pageNo = 0;
    }

    /**
     * 书库长按 / 阅读器菜单的“生成阅读小票（截至今天）”（R61 / #459）：没有阅读记录就提示，不出空票；
     * 有就打开票夹里的整张票（下面照旧是“设为屏保 / 存成图片”）。libPct：书库里的百分比，没有给 -1。
     */
    static void openProgress(Context c, String path, String title, String author, int libPct) {
        if (path == null || path.length() == 0 || Journal.progressTicket(c, path, title, author, libPct) == null) {
            VeraToast.show(c, "这本书还没有阅读记录，读一会儿再来生成小票");
            return;
        }
        android.content.Intent it = new android.content.Intent(c, JournalActivity.class).putExtra("progress_path", path)
            .putExtra("progress_title", title == null ? "" : title).putExtra("progress_author", author == null ? "" : author)
            .putExtra("progress_pct", libPct);
        if (!(c instanceof Activity)) it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(it);
    }

    /** 微信读书在读那本的小票（#717）：首页卡片点封面、长按菜单里进。 */
    static void openWeRead(Context c) {
        if (WeRead.ticket(c) == null) { VeraToast.show(c, "还没取到在读的书，先点卡片上的刷新"); return; }
        c.startActivity(new android.content.Intent(c, JournalActivity.class).putExtra("weread_ticket", true));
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
        if (t == tab && openTicket == 0 && artKind < 0 && progressT == null) return;
        tab = t; pageNo = 0; openTicket = 0; artKind = -1; monthOffset = 0; progressT = null;
        render();
    }

    private void render() {
        tabRow.removeAllViews();
        for (int i = 0; i < TABS.length; i++) {
            final int t = i;
            TextView tv = Ui.text(this, TABS[i], 18, i == tab);
            tv.setGravity(Gravity.CENTER);
            tv.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { setTab(t); } });
            if (Blocks.on(this)) {
                tv.setTextSize(Ui.textSp(17) * Ui.uiScale(this));
                tv.setPadding(0, dp(10), 0, dp(12));
                if (i == tab) tv.setBackground(new Blocks.SegBar.Underline(this));
                Blocks.fast(tv);
                LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tl.rightMargin = dp(28);
                tabRow.addView(tv, tl);
                continue;
            }
            if (i == tab) { tv.setBackgroundColor(Color.BLACK); tv.setTextColor(Color.WHITE); }
            tabRow.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }
        body.removeAllViews();
        pageCount = 1;
        switch (tab) {
            case T_OVERVIEW: overview(); break;
            case T_CAL: calendar(); break;
            case T_BADGE: badges(); break;
            case T_BOOKS: books(); break;
            default: tickets(); break;
        }
        if (tab == T_CAL) pager.setText(L.t(monthOffset == 0 ? "本月" : monthOffset == -1 ? "上个月" : (-monthOffset) + " 月前"));
        else pager.setText(pageCount > 1 ? (pageNo + 1) + " / " + pageCount : "");
        if (bpager != null) {
            if (tab == T_CAL) bpager.label(monthOffset == 0 ? "本月" : monthOffset == -1 ? "上个月" : (-monthOffset) + " 月前", monthOffset < 0, true);   // ‹ 往本月走、› 往前翻
            else bpager.set(pageNo + 1, Math.max(1, pageCount));
        }
    }

    // ------------------------------------------------------------------ 概览

    private void overview() {
        int streak = Journal.streak(this), best = Journal.bestStreak(this);
        // #565：整页放进 FitColumn，大字号 + 行距大的系统字体一页装不下时整页按比例缩小文字（以前下面几行被翻页条压住 / 切掉）
        FitColumn col = new FitColumn(this);
        body.addView(col, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout big = new LinearLayout(this);
        big.setOrientation(LinearLayout.HORIZONTAL);
        // 第三十四轮：第一排补上“今天（分钟）”，两排都是三个，不再上二下三
        big.addView(stat(String.valueOf(Journal.minutes(this, Journal.today())), "今天（分钟）"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        big.addView(stat(String.valueOf(streak), "连续阅读（天）"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        big.addView(stat(String.valueOf(best), "最长连续（天）"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        col.addView(big);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(14), 0, 0);
        row2.addView(stat(String.valueOf(Journal.totalMs(this) / 3600000L), "累计（小时）"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row2.addView(stat(String.valueOf(Journal.finishedCount(this)), "读完（本）"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row2.addView(stat(Journal.unlockedCount(this) + "/" + Journal.badgeTotal(), "成就"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        col.addView(row2);

        col.addView(Blocks.sectionTitle(this, "最近 7 天", 20));
        col.addFlex(new WeekBars(this), dp(150));
        // 批 B：阅读统计（周 / 月 / 年图表、目标、年度报告、导出、导入 KOReader）
        int goal = ReadStore.goalDay(this);
        String sh = goal > 0 ? L.f("每日目标 {0} 分钟", goal) : L.t("图表 · 目标 · 年报");
        LinearLayout statsRow = Blocks.navRow(this, "阅读统计", sh, new View.OnClickListener() {
            @Override public void onClick(View v) { ReadStatsActivity.open(JournalActivity.this, null); } });
        col.addView(statsRow, Blocks.gap(this, 8));

        int today = Journal.minutes(this, Journal.today());
        String tip;
        if (today >= Journal.MIN_DAY_MIN) tip = "今天已经读了 " + today + " 分钟，连续阅读算上今天了。";
        else if (streak > 0) tip = "今天再读 " + (Journal.MIN_DAY_MIN - today) + " 分钟，连续阅读就到第 " + (streak + 1) + " 天。";
        else tip = "每天读满 " + Journal.MIN_DAY_MIN + " 分钟算一天。内置阅读器和微信读书等阅读应用的时间都算。";
        TextView t = Ui.text(this, tip, 16, false);
        t.setPadding(0, dp(14), 0, 0);
        col.addView(t);
        final boolean auto = Journal.autoSaver(this);
        // 开关一律用开关控件（以前是一个写着“：开 / ：关”的长按钮）
        LinearLayout sr = new LinearLayout(this);
        sr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout sc = new LinearLayout(this);
        sc.setOrientation(LinearLayout.VERTICAL);
        sc.addView(Ui.text(this, "屏保自动用今日日票", Blocks.on(this) ? 17 : 16, !Blocks.on(this)));
        sc.addView(Ui.text(this, "休眠屏保换成今天的阅读日票，读一段会自动更新", 13, false));
        sr.addView(sc, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        sr.addView(Ui.switchView(this, auto, new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) {
                Journal.setAutoSaver(JournalActivity.this, on);
                VeraToast.show(JournalActivity.this, on ? "已打开：休眠屏保改成今天的阅读日票，读一段会自动更新" : "已关闭，屏保恢复成原来的设置");
            }
        }));
        LinearLayout.LayoutParams svl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svl.topMargin = dp(16);
        col.addView(sr, svl);
        int nd = Journal.p(this).getInt("o.devices", 0);
        String syncLine = Stats.syncEnabled(this)
            ? (nd > 1 ? "已和同一账号的 " + (nd - 1) + " 台设备互通：成就、读书票、日历都是合起来的。网页 veradroid.wenjin.jp › 个人中心 › 阅读档案 也能看。" : "多设备互通已开：同一账号的其它 Kindle 同步后会合在一起，网页“阅读档案”也能看。")
            : "想让多台 Kindle 的成就和读书票合在一起、在网页上看：设置 › 使用统计 › 绑定账号并打开“多设备互通”。";
        if (Blocks.on(this) && !Stats.syncEnabled(this)) return;   // 第十七轮：方块风格不再在页尾堆两段说明（互通的入口在“使用统计”里）
        TextView syn = Ui.text(this, syncLine, 14, false);
        syn.setTextColor(Color.BLACK);
        syn.setPadding(0, dp(10), 0, 0);
        col.addView(syn);
        TextView note = Ui.text(this, "读完一本书（读到最后一页，或在书库里标为已读）会得到一张读书票。", 14, false);
        note.setTextColor(Color.BLACK);
        note.setPadding(0, dp(8), 0, 0);
        col.addView(note);
    }

    private View stat(String value, String label) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        boolean blk = Blocks.on(this);
        TextView v = Ui.text(this, value, blk ? 44 : 40, !blk);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);   // #565：宽字体下数字放不下时由 FitColumn 整页缩小，不折行、不切掉
        if (blk) Fonts.title(v);   // 第十七轮：数字用宋体 / Bookerly 常规（和首页“今日阅读”、存储页的大数字一致；Bookerly 的数字本来就是低反差的，看着像黑体，第二十轮查过是对的）
        TextView l = Ui.text(this, label, 14, false);
        l.setTextColor(Color.BLACK);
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
            p.setColor(Color.BLACK);
            p.setStyle(Paint.Style.FILL);   // 整数坐标上画实心条：1 像素线落在小数坐标上会被抗锯齿摊成两行灰点
            cv.drawRect(0, (int) bottom, w, (int) bottom + Blocks.hairline(getContext()), p);
            for (int i = 0; i < 7; i++) {
                float cx = colW * i + colW / 2;
                float bh = (bottom - top) * m[i] / max;
                // 够一天（≥ MIN_DAY_MIN 分钟）= 实心黑柱；不够 = 空心框柱（纯黑白，不用灰）
                boolean full = m[i] >= Journal.MIN_DAY_MIN;
                p.setStyle(full ? Paint.Style.FILL : Paint.Style.STROKE);
                p.setStrokeWidth(Blocks.stroke(getContext()));
                p.setColor(Color.BLACK);
                if (m[i] > 0) cv.drawRect(cx - barW / 2, bottom - Math.max(dp(2), bh), cx + barW / 2, bottom, p);
                p.setStyle(Paint.Style.FILL);
                if (m[i] > 0) cv.drawText(String.valueOf(m[i]), cx, bottom - Math.max(dp(2), bh) - dp(4), p);
                cv.drawText(L.t(lab[i]), cx, h - dp(2), p);
            }
            int sum = 0; for (int v : m) sum += v;
            if (sum == 0) {   // 第二十三轮：一周都没读时图表区是一大块空白，中间写一句话，说明这里会出现什么
                p.setTextSize(dp(16));
                cv.drawText(L.t("这 7 天还没有阅读记录，读一会儿这里就有柱子"), w / 2f, (top + bottom) / 2f + dp(6), p);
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
        TextView sum = Ui.text(this, "这个月读了 " + days + " 天，共 " + Journal.fmtDur(total * 60000L) + "。读满 " + Journal.MIN_DAY_MIN + " 分钟底下一条黑带，满一小时整格涂黑；左右划动换月份。", 15, false);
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
            p.setColor(Color.BLACK);
            for (int i = 0; i < 7; i++) cv.drawText(L.t(wk[i]), cw * i + cw / 2, dp(18), p);
            int lead = first.get(Calendar.DAY_OF_WEEK) - 1;
            int n = first.getActualMaximum(Calendar.DAY_OF_MONTH);
            Calendar d = (Calendar) first.clone();
            String today = Journal.today();
            for (int i = 0; i < n; i++) {
                int cell = lead + i, col = cell % 7, row = cell / 7;
                float x = cw * col, yy = headH + ch * row, pad = dp(3);
                String key = Journal.day(d.getTimeInMillis());
                int m = Journal.minutes(getContext(), key);
                // 第三十轮：不再用五级灰度（墨水屏上灰阶发脏，也违背纯黑白）。读满一天：底下一条黑带，里面白字写分钟；
                // 读够一小时：整格涂黑。没读满的只写分钟数。
                boolean full = m >= 60, band = !full && m >= Journal.MIN_DAY_MIN;
                RectF r = new RectF(Math.round(x + pad) + 0.5f, Math.round(yy + pad) + 0.5f, Math.round(x + cw - pad) - 0.5f, Math.round(yy + ch - pad) - 0.5f);   // 对齐像素中心，1 像素框不发灰
                p.setStyle(Paint.Style.FILL);
                p.setColor(full ? Color.BLACK : Color.WHITE);
                cv.drawRoundRect(r, dp(4), dp(4), p);
                float bandTop = Math.round(r.bottom - dp(20));
                if (band) {
                    p.setColor(Color.BLACK);
                    cv.save(); cv.clipRect(r.left, bandTop, r.right + 1, r.bottom + 1);
                    cv.drawRoundRect(r, dp(4), dp(4), p);
                    cv.restore();
                }
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(key.equals(today) ? dp(3) : Blocks.hairline(getContext()));
                p.setColor(Color.BLACK);
                cv.drawRoundRect(r, dp(4), dp(4), p);
                p.setStyle(Paint.Style.FILL);
                p.setColor(full ? Color.WHITE : Color.BLACK);
                p.setTextSize(dp(15));
                cv.drawText(String.valueOf(i + 1), x + cw / 2, band ? (yy + pad + bandTop) / 2 + dp(5) : yy + ch / 2 - dp(2), p);
                if (m > 0) {
                    p.setTextSize(dp(12));
                    p.setColor(full || band ? Color.WHITE : Color.BLACK);
                    cv.drawText(m + "′", x + cw / 2, band ? bandTop + dp(15) : yy + ch / 2 + dp(14), p);
                }
                d.add(Calendar.DAY_OF_MONTH, 1);
            }
        }
    }

    // ------------------------------------------------------------------ 按书（R30 / #407）

    static final int BOOK_ROWS = 7;   // 一页几本（不滚动，左右划 / 底部翻页）

    /** 每本本地书一行：书名；累计时间 · 进度 · 最后阅读。最近读的在前。点一下看详情，长按删除这本书的阅读记录。 */
    private void books() {
        final List<BookLog.Entry> all = Journal.bookLog(this);
        if (all.isEmpty()) {
            TextView t = Ui.text(this, "还没有本地书的阅读记录。用内置阅读器读书后，这里会按书列出阅读时间、进度和最后阅读的时间。", 16, false);
            t.setPadding(0, dp(12), 0, 0);
            body.addView(t);
            return;
        }
        pageCount = Math.max(1, (all.size() + BOOK_ROWS - 1) / BOOK_ROWS);
        pageNo = Math.min(pageNo, pageCount - 1);
        TextView head = Ui.text(this, L.f("共 {0} 本，最近读的在前。长按一本可以删除它的阅读记录。", all.size()), 14, false);
        head.setPadding(0, 0, 0, dp(6));
        body.addView(head);
        for (int r = 0; r < BOOK_ROWS; r++) {
            int i = pageNo * BOOK_ROWS + r;
            View row = i < all.size() ? bookRow(all.get(i)) : new View(this);
            body.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            if (i < all.size()) body.addView(Blocks.hair(this));
        }
    }

    static String bookLine(BookLog.Entry e) {
        String dur = e.ms >= 60000L ? L.t(Journal.fmtDur(e.ms)) : L.t("不到 1 分钟");
        String pct = e.percent >= 100 ? L.t("已读完") : e.percent >= 0 ? L.f("进度 {0}%", e.percent) : L.t("进度未知");
        return L.f("累计 {0} · {1} · 最后 {2}", dur, pct, lastText(e));
    }

    static String lastText(BookLog.Entry e) {
        if (e.lastAt > 0) return new java.text.SimpleDateFormat("yyyy.MM.dd HH:mm", java.util.Locale.US).format(new java.util.Date(e.lastAt));
        return e.last.length() > 0 ? Journal.fmtDate(e.last) : "—";
    }

    private View bookRow(final BookLog.Entry e) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(0, dp(4), 0, dp(4));
        TextView t = Ui.text(this, "", 17, true);
        t.setText("《" + e.title + "》");   // 书名不翻译
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        box.addView(t);
        TextView l = Ui.text(this, "", 14, false);
        l.setText(bookLine(e));
        l.setSingleLine(true);
        l.setEllipsize(android.text.TextUtils.TruncateAt.END);
        box.addView(l);
        box.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { bookDetail(e); } });
        box.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { confirmForget(e); return true; } });
        return box;
    }

    /** 点一本书：按书统计页（每日柱状、累计曲线、速度、预计读完；ReadStatsActivity）。 */
    private void bookDetail(final BookLog.Entry e) {
        ReadStatsActivity.open(this, e.key);
    }

    /**
     * 删书确认框里的“同时删除阅读记录”开关（R30 / #407），默认关 = 记录留着。on[0] 跟着开关变。
     * 删书的人看得到这本书在阅读档案里的记录；不删的话以后还能在“按书”里长按单独删。
     */
    static View forgetToggle(Context c, final boolean[] on) {
        on[0] = false;
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(c, 12), 0, 0);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(Ui.text(c, "同时删除阅读记录", 16, true));
        col.addView(Ui.text(c, "阅读档案里这本书的累计时间、进度和日期。默认保留。", 13, false));
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(Ui.switchView(c, false, new Icons.Toggle.Listener() { @Override public void onToggle(boolean v) { on[0] = v; } }));
        return r;
    }

    private static int dp(Context c, int v) { return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f); }

    /** 确认框：“取消”是右边实心的主按钮，删除放左边空心（和 #406 一样，顺手点右下角不会删）。 */
    private void confirmForget(final BookLog.Entry e) {
        new VeraDialog.Builder(this).title(L.f("删除《{0}》的阅读记录？", e.title))
            .message("这本书的累计阅读时间、进度和阅读日期会从阅读档案里删掉，删了不能恢复。\n\n不动：书本身、阅读位置和书签、划线笔记、每天的阅读时长（日历、连续天数）、成就和读书票。")
            .negative("删除记录", new Runnable() { @Override public void run() {
                java.util.List<String> k = new java.util.ArrayList<String>();
                k.add(e.key);
                Journal.forgetBooks(JournalActivity.this, k);
                VeraToast.show(JournalActivity.this, "已删除这本书的阅读记录");
                render();
            } })
            .positive("取消", null).show();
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
        n.setTextColor(Color.BLACK);
        box.addView(n);
        TextView s = Ui.text(this, b.unlocked() ? Journal.fmtDate(b.date) : Math.min(b.have, b.need) + " / " + b.need, 12, false);
        s.setGravity(Gravity.CENTER);
        s.setTextColor(Color.BLACK);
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
                p.setColor(Color.BLACK);
                p.setStrokeWidth(r * 0.05f);
                p.setPathEffect(new DashPathEffect(new float[] { r * 0.12f, r * 0.1f }, 0));
                cv.drawCircle(cx, cy, r * 0.85f, p);
                p.setPathEffect(null);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.BLACK);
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
        if (progressT != null) { artDetail(TicketArt.K_FINISH, progressT); return; }
        if (artKind == TicketArt.K_DAY || artKind == TicketArt.K_WEEK) { artDetail(artKind, null); return; }
        if (openTicket > 0) {
            for (Journal.Ticket t : all) if (t.no == openTicket) { artDetail(TicketArt.K_FINISH, t); return; }
            openTicket = 0;
        }
        // 顶上两张“随时有”的票：今日日票、本周周票
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.addView(Ui.button(this, "今日日票 ›", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { artKind = TicketArt.K_DAY; render(); } }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp2.leftMargin = dp(8);
        top.addView(Ui.button(this, "本周周票 ›", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { artKind = TicketArt.K_WEEK; render(); } }), lp2);
        body.addView(top);
        if (all.isEmpty()) {
            TextView t = Ui.text(this, "还没有读完的书。\n\n读完一本书（在内置阅读器里读到最后一页，或在书库里长按书 › 标为已读），会得到一张读完票：印着书名、读书起止日期、阅读时长、你的评分和第一条划线。", 17, false);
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
        // 本机发的读书票可以删（社区 #85：翻页器连翻到最后一页，误发了票、多了成就）；别的设备同步来的在那台设备上删
        if (kind == TicketArt.K_FINISH && t.no > 0 && (t.device == null || t.device.length() == 0)) {
            LinearLayout.LayoutParams dp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            dp2.leftMargin = dp(8);
            row.addView(Ui.button(this, "删掉这张", 15, false, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    new VeraDialog.Builder(JournalActivity.this).title("删掉这张读书票？")
                        .message("这张《" + t.title + "》的读书票和它带来的成就一起去掉（书的阅读进度不变）。删掉后不能恢复。")
                        .negative("取消", null).positive("删掉", new Runnable() { @Override public void run() {
                            Journal.deleteTicket(getApplicationContext(), t);
                            openTicket = 0; artKind = -1; render();
                        } }).show();
                }
            }), dp2);
        }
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
                String name = kind == TicketArt.K_FINISH && t.progress ? "阅读小票-" + safeName(t.title) + "-" + Journal.today()   // 同一本书同一天覆盖
                    : kind == TicketArt.K_FINISH ? "读完票-" + String.format(java.util.Locale.US, "%04d", t.no)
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
                if (saver) {   // 直接设成休眠屏保（只用这一张）；以前只放进文件夹，默认“Kindle 自带屏保”时用不到（#220）
                    Journal.writeSel("mode=one\nfile=sd/" + f.getName() + "\n");
                    if (Journal.autoSaver(app)) Journal.p(app).edit().putBoolean("auto_saver", false).apply();
                }
                msg = saver ? "已设为休眠屏保（屏保设置里可以改回轮换或 Kindle 自带）" : "已存到 " + f.getPath();
            } catch (Throwable e) { msg = "没存成：" + e.getMessage(); }
            final String fm = msg;
            ui.post(new Runnable() { @Override public void run() { VeraToast.show(app, fm); } });
        } }).start();
    }

    /** 文件名里不能有的字符换掉，太长截短。 */
    static String safeName(String s) {
        String r = (s == null ? "" : s).replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        if (r.length() > 40) r = r.substring(0, 40);
        return r.length() == 0 ? "book" : r;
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
                if (t != null && t.weread || p != null && p.length() > 0) new Thread(new Runnable() { @Override public void run() {
                    final Bitmap bm = kind == TicketArt.K_FINISH ? Journal.ticketCover(app, t, 330, 495) : Journal.coverFor(app, p, 330, 495);
                    if (bm != null) post(new Runnable() { @Override public void run() {
                        cover = bm; if (day != null) day.cover = bm; invalidate();
                        // 封面比整张票晚到，后补的那一块按快速刷新画，灰阶不全，要双击清残影才完整（#254 KT6）：画上以后自动整屏刷一次
                        postDelayed(new Runnable() { @Override public void run() { if (isAttachedToWindow()) HostLink.cmd("clear"); } }, 350);
                    } });
                } }).start();
            }
            if (kind == TicketArt.K_FINISH) TicketArt.drawFinish(cv, area(), t, cover);
            else if (kind == TicketArt.K_DAY) TicketArt.drawDay(cv, area(), day);
            else TicketArt.drawWeek(cv, area(), week);
        }
        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            if (kind != TicketArt.K_FINISH || t.progress || e.getAction() != android.view.MotionEvent.ACTION_UP) return true;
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

    private boolean resumedOnce;

    @Override protected void onResume() {
        super.onResume();
        if (resumedOnce && tab == T_BOOKS) render();   // 按书统计页里删了记录，回来时列表跟着变
        resumedOnce = true;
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
