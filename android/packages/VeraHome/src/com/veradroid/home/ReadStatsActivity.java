package com.veradroid.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 阅读统计（批 B）：图表（周 / 月 / 年，时段分布）、目标（每日分钟、每年本数）、年度报告、数据（导出 CSV / JSON、导入 KOReader）；
 * 还有按书详情（Intent extra "book" = 阅读档案的书 key）：每日柱状、累计曲线、速度、预计读完。
 * 墨水屏：纯黑白、不滚动不动画，左右划 / 底部 ‹ › 换周期；数据来自 ReadStore / Journal，计算在 ReadStats。
 */
public class ReadStatsActivity extends Activity {
    static final int T_CHART = 0, T_GOAL = 1, T_YEAR = 2, T_DATA = 3, T_WEREAD = 4;
    private static final String[] TABS = { "图表", "目标", "年报", "数据" };
    private static final int P_WEEK = 0, P_MONTH = 1, P_YEAR = 2, P_OVER = 3;   // P_OVER 总览：只有“微信读书”有

    private int tab = T_CHART, period = P_WEEK, offset = 0;
    private int chartPeriod = P_WEEK;   // “图表”自己的周期：去过“微信读书”再回来还是原来那个
    private boolean older = true;       // 还能不能往更早翻（微信读书只取了一段时间）
    private String bookKey;            // 非空：按书详情
    private LinearLayout tabRow;
    private PagedBox body;
    private TextView pager;
    private Blocks.Pager bpager;
    private final Handler ui = new Handler();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        bookKey = getIntent().getStringExtra("book");
        tab = Math.max(0, Math.min(T_WEREAD, getIntent().getIntExtra("tab", T_CHART)));
        if (tab == T_WEREAD && !WeRead.configured(this)) tab = T_CHART;
        if (tab == T_WEREAD) period = P_OVER;

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(16), dp(8), dp(16), dp(8));
        setContentView(page);

        TextView title = Ui.text(this, bookKey != null ? "按书统计" : "阅读统计", 30, true);
        title.setPadding(0, dp(8), 0, dp(6));
        page.addView(title);

        tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        if (bookKey == null) {
            if (Blocks.on(this)) { page.addView(tabRow, Blocks.match()); page.addView(Blocks.hair(this)); }
            else { page.addView(tabRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))); page.addView(Ui.rule(this, dp(2), Color.BLACK)); }
        }

        body = new PagedBox(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(10), 0, dp(6));
        body.setListener(new PagedBox.Listener() { @Override public void onPage(int dir) { turn(dir); } });
        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.addView(Ui.button(this, "返回", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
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
        Blocks.restyle(this, page, title, actions, bookKey != null ? "Book statistics" : "Reading statistics");
        if (Blocks.on(this)) {
            int at = page.indexOfChild(actions);
            page.removeView(actions);
            bpager = new Blocks.Pager(this, new Blocks.Pager.Listener() { @Override public void onPage(int dir) { turn(dir); } });
            if (at >= 0) page.addView(bpager, at, Blocks.gap(this, 8));
        }
        try { Stats.flushForeground(this); } catch (Throwable ignored) { }
        render();
    }

    /** 转屏 / 改字号：几本书、热力格多大都是按屏幕算的，重摆一遍。 */
    @Override public void onConfigurationChanged(android.content.res.Configuration c) { super.onConfigurationChanged(c); render(); }

    /** 左划（dir = +1）= 往前一个周期；‹ = 往前，› = 往回到现在。 */
    private void turn(int dir) {
        if (bookKey != null || tab == T_GOAL || tab == T_DATA || period == P_OVER) return;
        if (dir > 0 && !older) return;
        offset = Math.min(0, offset - dir);
        render();
    }

    private void setTab(int t) {
        if (t == tab) return;
        if (tab == T_WEREAD) period = chartPeriod;
        else if (t == T_WEREAD) { chartPeriod = period; period = P_OVER; }
        tab = t; offset = 0;
        render();
    }

    private void render() {
        tabRow.removeAllViews();
        if (tab == T_WEREAD && !WeRead.configured(this)) { tab = T_CHART; period = chartPeriod; offset = 0; }   // 开着这一页时从网页断开了
        older = true;
        int tabs = TABS.length + (WeRead.configured(this) ? 1 : 0);   // 连了微信读书才有第五栏（#717）
        if (bookKey == null) for (int i = 0; i < tabs; i++) {
            final int t = i;
            TextView tv = Ui.text(this, i == T_WEREAD ? "微信读书" : TABS[i], 18, i == tab);
            tv.setGravity(Gravity.CENTER);
            tv.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { setTab(t); } });
            if (Blocks.on(this)) {
                tv.setTextSize(Ui.textSp(17) * Ui.uiScale(this));
                tv.setPadding(0, dp(10), 0, dp(12));
                if (i == tab) tv.setBackground(new Blocks.SegBar.Underline(this));
                Blocks.fast(tv);
                LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tl.rightMargin = dp(tabs > TABS.length ? 20 : 28);
                tabRow.addView(tv, tl);
                continue;
            }
            if (i == tab) { tv.setBackgroundColor(Color.BLACK); tv.setTextColor(Color.WHITE); }
            tabRow.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }
        body.removeAllViews();
        String label = "";
        boolean paged = false;
        if (bookKey != null) bookDetail();
        else switch (tab) {
            case T_GOAL: goals(); break;
            case T_YEAR: label = String.valueOf(ReadStore.today() / 10000 + offset); paged = true; yearReport(); break;
            case T_DATA: data(); break;
            case T_WEREAD: label = weread(); paged = period != P_OVER; break;
            default: periods(false); label = chart(ReadStore.allDays(this), false); paged = true; break;
        }
        pager.setText(L.t(label));
        if (bpager != null) {
            if (paged) bpager.label(label, offset < 0, older);
            else bpager.label("", false, false);
        }
    }

    // ------------------------------------------------------------------ 图表

    private void periods(boolean wr) {
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        String[] names = wr ? new String[] { "总览", "周", "月", "年" } : new String[] { "周", "月", "年" };
        for (int i = 0; i < names.length; i++) {
            final int p = wr ? (i == 0 ? P_OVER : i - 1) : i;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i < names.length - 1) lp.rightMargin = dp(8);
            seg.addView(Ui.button(this, names[i], 16, p == period, new View.OnClickListener() {
                @Override public void onClick(View v) { if (period != p) { period = p; offset = 0; render(); } }
            }), lp);
        }
        body.addView(seg);
    }

    // ------------------------------------------------------------------ 微信读书（#717）

    private boolean wrAsked;   // 这次打开已经问过服务器：换周期重画时不再问

    private String weread() {
        if (!wrAsked) {
            wrAsked = true;
            WeRead.refreshHistory(this, new Runnable() { @Override public void run() { if (!isFinishing() && !isDestroyed() && tab == T_WEREAD) render(); } });
        }
        org.json.JSONObject h = WeRead.history(this);
        int since = WeReadHist.since(h);
        if (since == 0) {
            boolean run = WeRead.historyRunning();
            String err = h == null ? "" : h.optString("err", "");
            body.addView(Blocks.empty(this, Icons.Kind.BOOK, run ? "正在从微信读书取数据" : "还没取到微信读书的数据",
                run ? "第一次要取 12 个月，大约半分钟" : err.length() > 0 ? err : "打开 Wi-Fi 后再进这一页", run), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            return "";
        }
        periods(true);
        TreeMap<Integer, Long> all = WeReadHist.days(h);
        String label = period == P_OVER ? wereadOverview(h, all) : chart(all, true);
        long at = h.optLong("at", 0);
        String foot = h.has("err") ? h.optString("err") : at > 0 ? L.f("来自微信读书，{0} 更新", L.dateFormat("M月d日 HH:mm").format(new java.util.Date(at))) : "";
        if (WeRead.historyRunning()) foot = L.t("正在更新…");
        TextView f = Ui.text(this, foot, 13, false);
        f.setPadding(0, dp(6), 0, 0);
        body.addView(f);
        return label;
    }

    /** 六个数、今年读得最久的书、今年的热力格。 */
    private String wereadOverview(org.json.JSONObject h, TreeMap<Integer, Long> all) {
        int today = WeReadHist.day(System.currentTimeMillis());
        WeReadHist.Sum s = WeReadHist.sum(all, today);
        String[][] n = { { dur(s.today), "今日" }, { dur(s.week), "本周" }, { dur(s.month), "本月" },
            { dur(s.year), "今年" }, { dur(s.monthAvg), "本月日均" }, { L.f("{0} 天", s.streak), "连续阅读" } };
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setPadding(0, dp(12), 0, dp(10));
            for (int i = r * 3; i < r * 3 + 3; i++) {
                LinearLayout c = new LinearLayout(this);
                c.setOrientation(LinearLayout.VERTICAL);
                TextView v = Ui.text(this, n[i][0], 20, true);
                v.setSingleLine(true);
                v.setEllipsize(android.text.TextUtils.TruncateAt.END);
                c.addView(v);
                c.addView(Ui.text(this, n[i][1], 13, false));
                row.addView(c, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            body.addView(row);
            body.addView(Blocks.hair(this));
        }
        // 剩下的地方：热力格先留够（格子大小跟着屏幕宽度走），书单按真正剩下的高度放得下几本放几本；横屏太矮时书单整块不放，
        // 还不够热力格就把格子缩小（以前至少放一本、热力格高度写死，6 寸横屏上只剩一行多格子）
        LinearLayout rest = new LinearLayout(this);
        rest.setOrientation(LinearLayout.VERTICAL);
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        View heatTitle = Blocks.sectionTitle(this, "全年热力格", 18);
        int heatH = (int) (dm.widthPixels / 54f * 7) + dp(18);
        org.json.JSONArray rk = h.optJSONArray("rank");
        if (rk != null && rk.length() > 0 && h.optInt("rankYear", 0) == today / 10000) {
            FitRows list = new FitRows(this, heatTitle, heatH);
            LinearLayout lh = new LinearLayout(this);   // 标题也是一行：一本都放不下时跟着不放
            lh.setOrientation(LinearLayout.VERTICAL);
            lh.addView(Blocks.sectionTitle(this, "今年读得最久", 18));
            list.addView(lh);
            rest.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            for (int i = 0; i < rk.length(); i++) {
                org.json.JSONObject o = rk.optJSONObject(i);
                if (o == null) continue;
                LinearLayout row = new LinearLayout(this);
                row.setPadding(0, dp(3), 0, dp(3));
                TextView t = new TextView(this);   // 书名不查翻译表
                t.setTextSize(Ui.textSp(15) * Ui.uiScale(this));
                t.setTextColor(Color.BLACK);
                Fonts.apply(t, false);
                t.setText((i + 1) + ". " + o.optString("t"));
                t.setSingleLine(true);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                TextView d = Ui.text(this, dur(o.optLong("s", 0) * 1000L), 14, true);
                d.setPadding(dp(8), 0, 0, 0);
                row.addView(d);
                list.addView(row);
            }
        }
        rest.addView(heatTitle);
        rest.addView(new HeatGrid(this, all, today / 10000, today), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        body.addView(rest, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return "";
    }

    /** wr = 微信读书的数据：没有每日目标、来源和时段分布；比取到的更早的日子没有数据，不和它比。 */
    private String chart(TreeMap<Integer, Long> all, boolean wr) {
        ReadStats.Ledger led = ReadStore.ledger(this);
        int today = wr ? WeReadHist.day(System.currentTimeMillis()) : ReadStore.today();
        int from, n; String head, label;
        long[] vals; String[] labs; int hi = -1;
        if (period == P_WEEK) {
            from = ReadStats.addDays(ReadStats.monday(today), 7 * offset);
            n = 7;
            vals = ReadStats.series(all, from, n);
            labs = new String[] { L.t("一"), L.t("二"), L.t("三"), L.t("四"), L.t("五"), L.t("六"), L.t("日") };
            if (offset == 0) hi = ReadStats.daysBetween(from, today);
            head = fmtShort(from) + " – " + fmtShort(ReadStats.addDays(from, 6));
            label = offset == 0 ? "本周" : offset == -1 ? "上周" : L.f("{0} 周前", -offset);
        } else if (period == P_MONTH) {
            int y = today / 10000, m = today / 100 % 100 + offset;
            while (m < 1) { m += 12; y--; }
            from = y * 10000 + m * 100 + 1;
            n = ReadStats.daysInMonth(y, m);
            vals = ReadStats.series(all, from, n);
            labs = new String[n];
            for (int i = 0; i < n; i++) labs[i] = (i == 0 || (i + 1) % 5 == 0) ? String.valueOf(i + 1) : "";
            if (offset == 0) hi = today % 100 - 1;
            head = L.f("{0} 年 {1} 月", y, m);
            label = offset == 0 ? "本月" : offset == -1 ? "上个月" : L.f("{0} 月前", -offset);
        } else {
            int y = today / 10000 + offset;
            from = y * 10000 + 101;
            n = ReadStats.daysBetween(from, (y + 1) * 10000 + 101);
            vals = ReadStats.months(all, y);
            labs = new String[12];
            for (int i = 0; i < 12; i++) labs[i] = String.valueOf(i + 1);
            if (offset == 0) hi = today / 100 % 100 - 1;
            head = L.f("{0} 年", y);
            label = offset == 0 ? "今年" : String.valueOf(y);
        }
        if (wr) older = from > WeReadHist.since(WeRead.history(this));   // 再往前没取过：不让翻到一页空的
        TextView ht = Ui.text(this, head, 20, true);
        ht.setGravity(Gravity.CENTER);
        ht.setPadding(0, dp(10), 0, dp(4));
        body.addView(ht);
        long goal = !wr && (period == P_WEEK || period == P_MONTH) ? ReadStore.goalDay(this) * 60000L : 0;
        body.addView(new Bars(this, vals, labs, hi, period != P_MONTH, goal, period == P_YEAR), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3));

        // 合计、日均、读了几天、来源
        long sum = 0; int days = 0; int to = ReadStats.addDays(from, n - 1);
        for (Map.Entry<Integer, Long> e : all.subMap(from, true, to, true).entrySet()) { sum += e.getValue(); if (e.getValue() >= Journal.MIN_DAY_MIN * 60000L) days++; }
        int elapsed = Math.max(1, Math.min(n, ReadStats.daysBetween(from, today) + 1));
        if (offset < 0) elapsed = n;
        long builtin = 0, ko = 0;
        for (Long v : led.localDays.subMap(from, true, to, true).values()) builtin += v;
        for (Long v : led.koDays.subMap(from, true, to, true).values()) ko += v;
        long other = Math.max(0, sum - builtin - ko);
        TextView s1 = Ui.text(this, L.f("合计 {0} · 日均 {1} · 读了 {2} 天", dur(sum), dur(sum / elapsed), days), 16, false);
        s1.setPadding(0, dp(6), 0, 0);
        body.addView(s1);
        if (!wr) {
        StringBuilder src = new StringBuilder(L.f("内置阅读器 {0}", dur(builtin)));
        if (other > 0) src.append(" · ").append(L.f("其它阅读应用 {0}", dur(other)));
        if (ko > 0) src.append(" · ").append(L.f("KOReader 导入 {0}", dur(ko)));
        TextView s2 = Ui.text(this, src.toString(), 14, false);
        s2.setTextColor(Color.BLACK);
        body.addView(s2);
        }
        if (period != P_YEAR) {   // 和上一个周期比
            int pf = period == P_WEEK ? ReadStats.addDays(from, -7) : prevMonthStart(from);
            int pn = period == P_WEEK ? 7 : ReadStats.daysBetween(pf, from);
            long prev = 0;
            for (Long v : all.subMap(pf, true, ReadStats.addDays(pf, pn - 1), true).values()) prev += v;
            if ((prev > 0 || sum > 0) && (!wr || pf >= WeReadHist.since(WeRead.history(this)))) {
                String cmp = prev == 0 ? L.t("上一个周期没有记录") : sum >= prev ? L.f("比上一个周期多 {0}", dur(sum - prev)) : L.f("比上一个周期少 {0}", dur(prev - sum));
                body.addView(Ui.text(this, cmp, 14, false));
            }
        }

        if (period == P_YEAR) {
            body.addView(Blocks.sectionTitle(this, "全年热力格", 18));
            body.addView(new HeatGrid(this, all, today / 10000 + offset, today), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2));
            TextView k = Ui.text(this, L.f("小点 = 读过；半格 = 读满 {0} 分钟；整格黑 = 满 1 小时", Journal.MIN_DAY_MIN), 13, false);
            body.addView(k);
        } else if (!wr) {
            int y = today / 10000;
            long[] hrs = ReadStore.yearHours(this, y);
            boolean thisYear = hrs != null;
            if (hrs == null) hrs = ReadStore.allHours(this);
            body.addView(Blocks.sectionTitle(this, thisYear ? "时段分布（今年）" : "时段分布（全部）", 18));
            String[] hl = new String[24];
            for (int i = 0; i < 24; i++) hl[i] = i % 6 == 0 ? String.valueOf(i) : "";
            body.addView(new Bars(this, hrs, hl, offset == 0 ? ReadStore.hourNow() : -1, false, 0, true), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2));
        }
        return label;
    }

    private static int prevMonthStart(int first) {
        int y = first / 10000, m = first / 100 % 100 - 1;
        if (m < 1) { m = 12; y--; }
        return y * 10000 + m * 100 + 1;
    }

    private static String fmtShort(int d) { return (d / 100 % 100) + "." + (d % 100); }

    static String dur(long ms) {
        if (ms < 60000L) return ms <= 0 ? L.t("0 分钟") : L.t("不到 1 分钟");
        return L.t(Journal.fmtDur(ms));
    }

    /** 柱状图：纯黑白，实心柱；hi = 今天 / 当前那根（加粗框）；goal > 0 画一条目标线。值按分钟写在柱顶（hours = true 时按小时）。 */
    private class Bars extends View {
        final long[] v; final String[] lab; final int hi; final boolean values; final long goal; final boolean hours;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Bars(Context c, long[] v, String[] lab, int hi, boolean values, long goal, boolean hours) {
            super(c); this.v = v; this.lab = lab; this.hi = hi; this.values = values; this.goal = goal; this.hours = hours;
        }
        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight(), n = v.length;
            if (n == 0) return;
            long max = Math.max(goal, 30 * 60000L);
            long sum = 0;
            for (long x : v) { max = Math.max(max, x); sum += x; }
            float txt = dp(12);
            p.setTextSize(txt);
            p.setTextAlign(Paint.Align.CENTER);
            p.setColor(Color.BLACK);
            float colW = w / (float) n, barW = Math.max(2, colW * (n > 12 ? 0.62f : 0.5f));
            float top = (values ? txt + dp(4) : dp(4)), bottom = h - txt - dp(6);
            p.setStyle(Paint.Style.FILL);
            cv.drawRect(0, (int) bottom, w, (int) bottom + Blocks.hairline(getContext()), p);
            if (goal > 0 && goal <= max) {   // 目标线：一排短横（纯黑，不用灰）
                float gy = (int) (bottom - (bottom - top) * goal / max);
                for (float x = 0; x < w; x += dp(10)) cv.drawRect(x, gy, Math.min(w, x + dp(5)), gy + Blocks.hairline(getContext()), p);
            }
            for (int i = 0; i < n; i++) {
                float cx = colW * i + colW / 2;
                float bh = (bottom - top) * v[i] / max;
                if (v[i] > 0) {
                    p.setStyle(Paint.Style.FILL);
                    cv.drawRect((int) (cx - barW / 2), (int) (bottom - Math.max(dp(2), bh)), (int) (cx + barW / 2), (int) bottom, p);
                    if (values) {
                        long m = v[i] / 60000L;
                        String s = hours ? (m >= 60 ? (m / 60) + "h" : m + "′") : String.valueOf(m);
                        cv.drawText(s, cx, bottom - Math.max(dp(2), bh) - dp(4), p);
                    }
                }
                if (i == hi) {   // 当前：柱子下面一块实心标记
                    cv.drawRect((int) (cx - barW / 2), (int) bottom + dp(2), (int) (cx + barW / 2), (int) bottom + dp(4), p);
                }
                if (lab[i] != null && lab[i].length() > 0) cv.drawText(lab[i], cx, h - dp(2), p);
            }
            if (sum == 0) {
                p.setTextSize(dp(15));
                cv.drawText(L.t("这段时间还没有阅读记录"), w / 2f, (top + bottom) / 2f, p);
            }
        }
    }

    /** 全年热力格：53 列（周）× 7 行（周一到周日），纯黑白四档：空 / 小点 / 下半格 / 整格。 */
    /** 一行一行往下放，放不下的整行不画；下面那块（标题 + 固定高度）的地方先扣掉。第一行是标题，只放得下它时一行都不放。 */
    private static final class FitRows extends ViewGroup {
        final View below; final int belowH; int shown;
        FitRows(Context c, View below, int belowH) { super(c); this.below = below; this.belowH = belowH; }
        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws), any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            int max = Integer.MAX_VALUE;
            if (MeasureSpec.getMode(hs) != MeasureSpec.UNSPECIFIED) {
                below.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), any);
                int m = below.getLayoutParams() instanceof MarginLayoutParams ? ((MarginLayoutParams) below.getLayoutParams()).topMargin + ((MarginLayoutParams) below.getLayoutParams()).bottomMargin : 0;
                max = MeasureSpec.getSize(hs) - below.getMeasuredHeight() - m - belowH;
            }
            int h = 0;
            shown = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), any);
                if (shown == i && h + v.getMeasuredHeight() <= max) { h += v.getMeasuredHeight(); shown++; }
            }
            if (shown == 1) { shown = 0; h = 0; }
            setMeasuredDimension(w, h);
        }
        @Override protected void onLayout(boolean ch, int l, int t, int r, int b) {
            int y = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                int h = i < shown ? v.getMeasuredHeight() : 0;
                v.layout(0, y, i < shown ? r - l : 0, y + h);
                y += h;
            }
        }
    }

    private class HeatGrid extends View {
        final Map<Integer, Long> days; final int year, today;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        HeatGrid(Context c, Map<Integer, Long> days, int year, int today) { super(c); this.days = days; this.year = year; this.today = today; }
        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            int start = ReadStore.yearGridStart(year);
            int cols = 54;
            float labW = dp(18);
            float cell = Math.min((w - labW) / cols, (h - dp(16)) / 7f);
            float gap = Math.max(1, cell * 0.15f);
            p.setColor(Color.BLACK);
            p.setTextSize(dp(10));
            p.setTextAlign(Paint.Align.LEFT);
            String[] wk = { "一", "", "三", "", "五", "", "日" };
            for (int r = 0; r < 7; r++) if (wk[r].length() > 0) cv.drawText(L.t(wk[r]), 0, dp(14) + cell * r + cell * 0.8f, p);
            int lastMonth = 0;
            for (int i = 0; i < cols * 7; i++) {
                int d = ReadStats.addDays(start, i);
                int col = i / 7, row = i % 7;
                if (d / 10000 != year) continue;
                if (d > today) break;
                float x = labW + col * cell, y = dp(14) + row * cell;
                int mo = d / 100 % 100;
                if (mo != lastMonth && row == 0 || (mo != lastMonth && d % 100 == 1)) {
                    p.setStyle(Paint.Style.FILL);
                    cv.drawText(String.valueOf(mo), x, dp(10), p);
                    lastMonth = mo;
                }
                Long v0 = days.get(d);
                long v = v0 == null ? 0 : v0;
                float l = (int) (x + gap), t = (int) (y + gap), r2 = (int) (x + cell - gap), b = (int) (y + cell - gap);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Blocks.hairline(getContext()));
                cv.drawRect(l, t, r2, b, p);
                p.setStyle(Paint.Style.FILL);
                if (v >= 3600000L) cv.drawRect(l, t, r2, b, p);
                else if (v >= Journal.MIN_DAY_MIN * 60000L) cv.drawRect(l, (int) ((t + b) / 2), r2, b, p);
                else if (v > 0) { float c = (l + r2) / 2, cy = (t + b) / 2; cv.drawRect((int) (c - gap), (int) (cy - gap), (int) (c + gap) + 1, (int) (cy + gap) + 1, p); }
            }
        }
    }

    /** 累计曲线：折线 + 点，纯黑。 */
    private class Curve extends View {
        final long[] cum; final String[] lab;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Curve(Context c, long[] cum, String[] lab) { super(c); this.cum = cum; this.lab = lab; }
        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight(), n = cum.length;
            if (n == 0) return;
            long max = Math.max(60000L, cum[n - 1]);
            float txt = dp(12), top = txt + dp(4), bottom = h - txt - dp(6), left = dp(4), right = w - dp(4);
            p.setColor(Color.BLACK);
            p.setTextSize(txt);
            p.setStyle(Paint.Style.FILL);
            cv.drawRect(0, (int) bottom, w, (int) bottom + Blocks.hairline(getContext()), p);
            p.setStrokeWidth(Blocks.stroke(getContext()));
            float px = -1, py = -1;
            for (int i = 0; i < n; i++) {
                float x = n == 1 ? (left + right) / 2 : left + (right - left) * i / (n - 1);
                float y = bottom - (bottom - top) * cum[i] / max;
                if (px >= 0) cv.drawLine(px, py, x, y, p);
                cv.drawCircle(x, y, dp(3), p);
                px = x; py = y;
            }
            p.setTextAlign(Paint.Align.RIGHT);
            cv.drawText(L.t(Journal.fmtDur(cum[n - 1])), right, txt, p);
            p.setTextAlign(Paint.Align.LEFT);
            if (lab.length > 0) cv.drawText(lab[0], left, h - dp(2), p);
            p.setTextAlign(Paint.Align.RIGHT);
            if (lab.length > 1) cv.drawText(lab[lab.length - 1], right, h - dp(2), p);
        }
    }

    // ------------------------------------------------------------------ 按书

    private void bookDetail() {
        ReadStats.Ledger led = ReadStore.ledger(this);
        final ReadStats.Book b = led.books.get(bookKey);
        BookLog.Entry e = null;
        for (BookLog.Entry x : Journal.bookLog(this)) if (x.key.equals(bookKey)) { e = x; break; }
        String title = e != null ? e.title : b != null ? b.title : "?";
        TextView t = Ui.text(this, "", 22, true);
        t.setText("《" + title + "》");
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        body.addView(t);
        if (e != null && e.author.length() > 0) body.addView(Ui.text(this, e.author, 15, false));

        int today = ReadStore.today();
        int at = e != null ? e.at : 0, tot = e != null ? e.tot : 0;
        ReadStats.Estimate est = ReadStats.estimate(b, ReadStore.overallSpeed(this), at, tot, -1, 0, 0, 0, today);
        long ms = Math.max(est.bookMs, e != null ? e.ms : 0);
        LinearLayout r1 = new LinearLayout(this);
        r1.setPadding(0, dp(12), 0, 0);
        r1.addView(stat(ms >= 60000L ? Journal.fmtDur(ms).replace(" 分钟", "′").replace(" 小时", "h").replace(" 分", "′") : "—", "累计时长"), Blocks.weight(1));
        r1.addView(stat(b == null ? "0" : String.valueOf(b.readDays()), "读了几天"), Blocks.weight(1));
        String pct = e == null || e.percent < 0 ? "—" : e.percent + "%";
        r1.addView(stat(pct, "进度"), Blocks.weight(1));
        body.addView(r1);
        LinearLayout r2 = new LinearLayout(this);
        r2.setPadding(0, dp(10), 0, 0);
        r2.addView(stat(est.pagesPerHour > 0 ? String.valueOf(Math.round(est.pagesPerHour)) : "—", est.fromAll ? "页/小时（全部书平均）" : "页/小时"), Blocks.weight(1));
        r2.addView(stat(est.charsPerMin > 0 ? String.valueOf(Math.round(est.charsPerMin)) : "—", "字/分钟"), Blocks.weight(1));
        r2.addView(stat(est.bookLeftMs >= 0 ? (est.bookLeftMs < 60000L ? "<1′" : Journal.fmtDur(est.bookLeftMs).replace(" 分钟", "′").replace(" 小时", "h").replace(" 分", "′")) : "—", "预计还要"), Blocks.weight(1));
        body.addView(r2);

        StringBuilder m = new StringBuilder();
        if (est.finishDays > 0) m.append(L.f("按最近的节奏，大约 {0} 天后（{1}）读完", est.finishDays, ReadStats.fmtDay(est.finishDay))).append('\n');
        else if (est.finishDays == 0 && e != null && e.finished.length() == 0 && at > 0) m.append(L.t("已经到最后一页了")).append('\n');
        if (e != null && e.start.length() > 0) m.append(L.f("开始：{0}", Journal.fmtDate(e.start))).append("　");
        if (e != null) m.append(L.f("最后阅读：{0}", JournalActivity.lastText(e)));
        if (e != null && e.finished.length() > 0) m.append("　").append(L.f("读完：{0}", Journal.fmtDate(e.finished)));
        if (b != null && b.koMs > 0) m.append('\n').append(L.f("其中 KOReader 导入 {0}", dur(b.koMs)));
        if (est.pagesPerHour <= 0) m.append('\n').append(L.t("多读几页（5 页、3 分钟以上）就能算出阅读速度和预计时间。"));
        if (est.charsPerMin <= 0 && est.pagesPerHour > 0) m.append('\n').append(L.t("字/分钟要等阅读页记录字数后才有（新版阅读页）。"));
        TextView mt = Ui.text(this, m.toString().trim(), 14, false);
        mt.setPadding(0, dp(10), 0, 0);
        body.addView(mt);

        // 最近读过的 30 天：每日柱状 + 累计曲线
        java.util.List<Integer> ds = new java.util.ArrayList<Integer>();
        if (b != null) for (Integer d : b.days.descendingKeySet()) { if (d > 0 && b.days.get(d)[0] > 0) ds.add(0, d); if (ds.size() >= 30) break; }
        if (ds.isEmpty()) {
            TextView none = Ui.text(this, "还没有按天的记录：用内置阅读器读这本书后，这里会出现每天的柱子和累计曲线。", 15, false);
            none.setPadding(0, dp(16), 0, 0);
            body.addView(none);
            body.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        } else {
            long[] v = new long[ds.size()], cum = new long[ds.size()];
            String[] lab = new String[ds.size()];
            long base = 0;
            if (b != null) for (Map.Entry<Integer, long[]> en : b.days.entrySet()) if (en.getKey() < ds.get(0)) base += en.getValue()[0];
            long run = base;
            for (int i = 0; i < v.length; i++) {
                v[i] = b.days.get(ds.get(i))[0];
                run += v[i]; cum[i] = run;
                lab[i] = (i == 0 || i == v.length - 1 || v.length <= 10) ? fmtShort(ds.get(i)) : "";
            }
            body.addView(Blocks.sectionTitle(this, L.f("每天读了多久（最近 {0} 个阅读日）", v.length), 18));
            body.addView(new Bars(this, v, lab, -1, v.length <= 15, 0, true), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            body.addView(Blocks.sectionTitle(this, "累计时长", 18));
            body.addView(new Curve(this, cum, lab), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }
        TextView del = Ui.text(this, "删除这本书的阅读记录…", 15, false);
        del.setPadding(0, dp(10), 0, dp(4));
        del.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            new VeraDialog.Builder(ReadStatsActivity.this).title("删除这本书的阅读记录？")
                .message("这本书的累计时间、每天的记录、进度和日期会从阅读档案和阅读统计里删掉，删了不能恢复。")
                .negative("删除记录", new Runnable() { @Override public void run() {
                    java.util.List<String> k = new java.util.ArrayList<String>();
                    k.add(bookKey);
                    Journal.forgetBooks(ReadStatsActivity.this, k);
                    VeraToast.show(ReadStatsActivity.this, "已删除这本书的阅读记录");
                    finish();
                } })
                .positive("取消", null).show();
        } });
        body.addView(del);
    }

    private View stat(String value, String label) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        boolean blk = Blocks.on(this);
        TextView v = Ui.text(this, value, blk ? 34 : 30, !blk);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        if (blk) Fonts.title(v);
        TextView l = Ui.text(this, label, 13, false);
        l.setTextColor(Color.BLACK);
        l.setGravity(Gravity.CENTER);
        box.addView(v);
        box.addView(l);
        return box;
    }

    // ------------------------------------------------------------------ 目标

    private static final int[] DAY_STEPS = { 0, 5, 10, 15, 20, 30, 45, 60, 90, 120, 180 };

    private void goals() {
        final int g = ReadStore.goalDay(this);
        body.addView(Blocks.sectionTitle(this, "每天读多久", 20));
        body.addView(stepper(g <= 0 ? L.t("不设") : L.f("{0} 分钟", g), new Runnable() { @Override public void run() { ReadStore.setGoalDay(ReadStatsActivity.this, step(g, -1)); render(); } },
            new Runnable() { @Override public void run() { ReadStore.setGoalDay(ReadStatsActivity.this, step(g, 1)); render(); } }));
        int today = Journal.minutes(this, Journal.today());
        if (g > 0) {
            body.addView(new Progress(this, today, g), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));
            String s = today >= g ? L.f("今天读了 {0} 分钟，已达成", today) : L.f("今天读了 {0} 分钟，还差 {1} 分钟", today, g - today);
            body.addView(Ui.text(this, s, 16, false));
            int met = 0, mon = ReadStats.monday(ReadStore.today());
            for (int i = 0; i < 7; i++) {
                int d = ReadStats.addDays(mon, i);
                if (d > ReadStore.today()) break;
                if (Journal.minutes(this, String.valueOf(d)) >= g) met++;
            }
            body.addView(Ui.text(this, L.f("本周达成 {0} 天", met), 14, false));
        } else body.addView(Ui.text(this, L.f("今天读了 {0} 分钟。设一个每日目标，读满时会提示一次，图表上也会画出目标线。", today), 15, false));

        final int gy = ReadStore.goalYear(this);
        int y = ReadStore.today() / 10000;
        body.addView(Blocks.sectionTitle(this, L.f("{0} 年读几本", y), 20));
        body.addView(stepper(gy <= 0 ? L.t("不设") : L.f("{0} 本", gy), new Runnable() { @Override public void run() { ReadStore.setGoalYear(ReadStatsActivity.this, Math.max(0, gy - 1)); render(); } },
            new Runnable() { @Override public void run() { ReadStore.setGoalYear(ReadStatsActivity.this, gy + 1); render(); } }));
        int fin = ReadStore.finishedTitles(this, y).size();
        if (gy > 0) {
            body.addView(new Progress(this, fin, gy), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));
            int should = ReadStats.onTrack(gy, ReadStore.today());
            String s = fin >= gy ? L.f("今年已读完 {0} 本，目标达成", fin)
                : fin == should ? L.f("今年已读完 {0} 本，正好跟上进度", fin)
                : fin > should ? L.f("今年已读完 {0} 本，按进度应读完 {1} 本，领先 {2} 本", fin, should, fin - should)
                : L.f("今年已读完 {0} 本，按进度应读完 {1} 本，落后 {2} 本", fin, should, should - fin);
            body.addView(Ui.text(this, s, 16, false));
        } else body.addView(Ui.text(this, L.f("今年已读完 {0} 本（读到最后一页或在书库标为已读）。", fin), 15, false));
        TextView note = Ui.text(this, "目标只在本机，不设就不提示。每天的分钟数包括内置阅读器、微信读书等阅读应用和导入的 KOReader 记录。", 13, false);
        note.setPadding(0, dp(16), 0, 0);
        body.addView(note);
    }

    private static int step(int cur, int dir) {
        int i = 0;
        while (i < DAY_STEPS.length - 1 && DAY_STEPS[i] < cur) i++;
        if (DAY_STEPS[i] != cur && dir < 0) return DAY_STEPS[Math.max(0, i - 1)];
        return DAY_STEPS[Math.max(0, Math.min(DAY_STEPS.length - 1, i + dir))];
    }

    private View stepper(String value, final Runnable minus, final Runnable plus) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(6), 0, dp(6));
        r.addView(Ui.button(this, "−", 18, false, new View.OnClickListener() { @Override public void onClick(View v) { minus.run(); } }), new LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView t = Ui.text(this, value, 24, true);
        t.setGravity(Gravity.CENTER);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(Ui.button(this, "+", 18, false, new View.OnClickListener() { @Override public void onClick(View v) { plus.run(); } }), new LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT));
        return r;
    }

    /** 进度条：黑框，读了的部分涂黑。 */
    private class Progress extends View {
        final long have, need;
        final Paint p = new Paint();
        Progress(Context c, long have, long need) { super(c); this.have = have; this.need = need; }
        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            int pad = dp(6);
            p.setColor(Color.BLACK);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Blocks.stroke(getContext()));
            cv.drawRect(1, pad, w - 1, h - pad, p);
            p.setStyle(Paint.Style.FILL);
            float f = need <= 0 ? 0 : Math.min(1f, have / (float) need);
            if (f > 0) cv.drawRect(1, pad, (int) (1 + (w - 2) * f), h - pad, p);
        }
    }

    // ------------------------------------------------------------------ 年报

    private void yearReport() {
        int y = ReadStore.today() / 10000 + offset;
        ReadStats.YearReport r = ReadStore.year(this, y);
        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(Color.WHITE);
        TextView h = Ui.text(this, L.f("{0} 年度阅读报告", y), 24, true);
        h.setGravity(Gravity.CENTER);
        card.addView(h);
        if (r.totalMs <= 0 && r.finished == 0) {
            TextView t = Ui.text(this, L.f("{0} 年还没有阅读记录。", y), 16, false);
            t.setPadding(0, dp(20), 0, 0);
            card.addView(t);
            body.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            return;
        }
        LinearLayout a = new LinearLayout(this);
        a.setPadding(0, dp(12), 0, 0);
        a.addView(stat(String.valueOf(r.totalMs / 3600000L), "小时"), Blocks.weight(1));
        a.addView(stat(String.valueOf(r.daysRead), "天"), Blocks.weight(1));
        a.addView(stat(String.valueOf(r.finished), "本读完"), Blocks.weight(1));
        card.addView(a);
        LinearLayout b = new LinearLayout(this);
        b.setPadding(0, dp(8), 0, 0);
        b.addView(stat(String.valueOf(r.longestStreak), "最长连续（天）"), Blocks.weight(1));
        b.addView(stat(String.valueOf(r.pages), "页"), Blocks.weight(1));
        b.addView(stat(r.pagesPerHour > 0 ? String.valueOf(Math.round(r.pagesPerHour)) : "—", "页/小时"), Blocks.weight(1));
        card.addView(b);
        card.addView(Blocks.sectionTitle(this, "每月", 18));
        String[] ml = new String[12];
        for (int i = 0; i < 12; i++) ml[i] = String.valueOf(i + 1);
        card.addView(new Bars(this, r.months, ml, -1, true, 0, true), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        StringBuilder s = new StringBuilder();
        if (r.bestDay > 0) s.append(L.f("读得最多的一天：{0}，{1}", ReadStats.fmtDay(r.bestDay), dur(r.bestDayMs))).append('\n');
        if (r.bestMonth >= 0) s.append(L.f("读得最多的月份：{0} 月，{1}", r.bestMonth + 1, dur(r.bestMonthMs))).append('\n');
        if (r.topTitle.length() > 0) s.append(L.f("陪你最久的书：《{0}》，{1}", r.topTitle, dur(r.topMs))).append('\n');
        if (r.topHour >= 0) s.append(L.f("最常在 {0} 点前后读", r.topHour)).append(' ').append(L.t(slot(r.topHour))).append('\n');
        if (r.books > 0) s.append(L.f("用内置阅读器读了 {0} 本书", r.books)).append('\n');
        if (r.koMs > 0) s.append(L.f("其中 KOReader 导入 {0}", dur(r.koMs))).append('\n');
        int gy = ReadStore.goalYear(this);
        if (gy > 0 && offset == 0) s.append(r.finished >= gy ? L.f("年度目标 {0} 本：达成", gy) : L.f("年度目标 {0} 本：还差 {1} 本", gy, gy - r.finished)).append('\n');
        if (!r.finishedTitles.isEmpty()) {
            StringBuilder ts = new StringBuilder();
            int k = 0;
            for (String t : r.finishedTitles) { if (k++ >= 6) { ts.append(" …"); break; } if (ts.length() > 0) ts.append(' '); ts.append("《").append(t).append("》"); }
            s.append(L.t("读完的书：")).append(ts);
        }
        TextView st = Ui.text(this, "", 15, false);
        st.setText(s.toString().trim());
        st.setPadding(0, dp(8), 0, 0);
        card.addView(st);
        body.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        final int year = y;
        TextView save = Ui.text(this, "存成图片 ›", 15, false);
        save.setPadding(0, dp(6), 0, 0);
        save.setGravity(Gravity.END);
        save.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { saveCard(card, year); } });
        body.addView(save, Blocks.match());
    }

    private static String slot(int h) {
        if (h >= 5 && h < 9) return "（清晨）";
        if (h >= 9 && h < 12) return "（上午）";
        if (h >= 12 && h < 18) return "（下午）";
        if (h >= 18 && h < 23) return "（晚上）";
        return "（深夜）";
    }

    /** 年报这一屏存成 PNG（/sdcard/VeraDroid/stats/，传书网页能下载；也可以拿去当屏保）。 */
    private void saveCard(View card, int year) {
        try {
            int w = card.getWidth(), h = card.getHeight();
            if (w <= 0 || h <= 0) return;
            Bitmap bm = Bitmap.createBitmap(w + dp(32), h + dp(32), Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bm);
            c.drawColor(Color.WHITE);
            c.translate(dp(16), dp(16));
            card.draw(c);
            File d = new File(ReadStore.EXPORT_DIR);
            d.mkdirs();
            File f = new File(d, "annual-report-" + year + ".png");
            FileOutputStream o = new FileOutputStream(f);
            try { bm.compress(Bitmap.CompressFormat.PNG, 100, o); } finally { o.close(); }
            f.setReadable(true, false);
            bm.recycle();
            VeraToast.show(this, L.f("已存到 {0}", f.getPath()));
        } catch (Throwable e) { VeraToast.show(this, L.f("没存成：{0}", String.valueOf(e.getMessage()))); }
    }

    // ------------------------------------------------------------------ 数据

    private void data() {
        ReadStats.Ledger l = ReadStore.ledger(this);
        int books = 0, days = 0;
        java.util.Set<Integer> ds = new java.util.HashSet<Integer>();
        for (ReadStats.Book b : l.books.values()) { if (b.ms > 0) books++; for (Integer d : b.days.keySet()) if (d > 0) ds.add(d); }
        days = ds.size();
        body.addView(Blocks.sectionTitle(this, "导出", 20));
        body.addView(Ui.text(this, L.f("按书按天的记录：{0} 本书、{1} 天。导出到 /sdcard/VeraDroid/stats/，在传书网页的“文件”里可以下载。", books, days), 15, false));
        LinearLayout ex = new LinearLayout(this);
        ex.setPadding(0, dp(8), 0, dp(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.rightMargin = dp(8);
        ex.addView(Ui.button(this, "导出 CSV（表格）", 15, false, new View.OnClickListener() { @Override public void onClick(View v) { export(false); } }), lp);
        ex.addView(Ui.button(this, "导出 JSON", 15, false, new View.OnClickListener() { @Override public void onClick(View v) { export(true); } }), Blocks.weight(1));
        body.addView(ex);

        body.addView(Blocks.sectionTitle(this, "导入 KOReader 统计", 20));
        body.addView(Ui.text(this, "KOReader 的阅读统计在 koreader/settings/statistics.sqlite3。把它用传书网页传到“下载”文件夹，或插线拷到 Kindle 的 documents，再点下面导入。按文件（部分 MD5）或书名对上本地的书；再导入一次会整份替换上次导入的。", 14, false));
        String last = ReadStore.lastImport(this);
        if (last.length() > 0) { TextView lt = Ui.text(this, "", 14, true); lt.setText(last); lt.setPadding(0, dp(6), 0, 0); body.addView(lt); }
        LinearLayout im = new LinearLayout(this);
        im.setPadding(0, dp(8), 0, dp(4));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp2.rightMargin = dp(8);
        im.addView(Ui.button(this, "导入 KOReader 统计", 15, true, new View.OnClickListener() { @Override public void onClick(View v) { pickKoreader(); } }), lp2);
        if (last.length() > 0) im.addView(Ui.button(this, "移除导入的数据", 15, false, new View.OnClickListener() { @Override public void onClick(View v) {
            new VeraDialog.Builder(ReadStatsActivity.this).title("移除导入的 KOReader 数据？")
                .message("只删导入进来的 KOReader 记录，本机的阅读记录不动。之后可以重新导入。")
                .negative("移除", new Runnable() { @Override public void run() { ReadStore.removeKoreader(ReadStatsActivity.this); render(); } })
                .positive("取消", null).show();
        } }), Blocks.weight(1));
        else im.addView(new View(this), Blocks.weight(1));
        body.addView(im);

        body.addView(Blocks.sectionTitle(this, "说明", 20));
        TextView n = Ui.text(this, "计时只算亮屏在看的时间：息屏、屏保不算；一页停太久（发呆、放在桌上）最多算 5 分钟，知道你的速度后按平均一页的 4 倍封顶；快速翻过的页不算进速度。老版本的阅读时长已经并进来：分得出哪天读哪本的按天记，分不出的只算在这本书的合计里。", 13, false);
        body.addView(n);
    }

    private void export(final boolean json) {
        final Context app = getApplicationContext();
        VeraToast.show(this, "正在导出…");
        new Thread(new Runnable() { @Override public void run() {
            final File f = ReadStore.export(app, json);
            ui.post(new Runnable() { @Override public void run() {
                VeraToast.show(app, f == null ? L.t("导出失败") : L.f("已导出到 {0}", f.getPath()));
            } });
        } }).start();
    }

    private void pickKoreader() {
        final List<File> fs = ReadStore.findKoreaderDbs();
        if (fs.isEmpty()) {
            new VeraDialog.Builder(this).title("没找到 KOReader 统计文件")
                .message("在这些地方找过：KOReader（安卓版）的 settings、下载、Kindle 书库（documents）、VeraDroid、Books。文件名里要有 statistics，比如 statistics.sqlite3。")
                .positive("好", null).show();
            return;
        }
        if (fs.size() == 1) { confirmImport(fs.get(0)); return; }
        String[] names = new String[fs.size()];
        for (int i = 0; i < names.length; i++) names[i] = fs.get(i).getPath();
        new VeraDialog.Builder(this).title("选一份 KOReader 统计")
            .items(names, new VeraDialog.OnPick() { @Override public void onPick(int i) { confirmImport(fs.get(i)); } })
            .negative("取消", null).show();
    }

    private void confirmImport(final File f) {
        new VeraDialog.Builder(this).title("导入 KOReader 统计？")
            .message(L.f("{0}（{1} KB）\n\n会替换上次导入的 KOReader 数据；本机的记录不动。", f.getPath(), f.length() / 1024))
            .negative("取消", null)
            .positive("导入", new Runnable() { @Override public void run() { doImport(f); } }).show();
    }

    private void doImport(final File f) {
        final Context app = getApplicationContext();
        VeraToast.show(this, "正在导入…");
        new Thread(new Runnable() { @Override public void run() {
            String msg;
            try {
                KoStatsImport.Result r = ReadStore.importKoreader(app, f);
                msg = L.f("导入了 {0} 本书、{1} 条逐页记录，共 {2}。\n按文件对上 {3} 本，按书名对上 {4} 本，其余 {5} 本单独建档。",
                    r.books, r.rows, dur(r.ms), r.byMd5, r.byTitle, r.unmatched);
                try { Journal.check(app); } catch (Throwable ignored) { }
            } catch (Throwable e) {
                msg = L.f("导入失败：{0}", String.valueOf(e.getMessage()));
            }
            final String m = msg;
            ui.post(new Runnable() { @Override public void run() {
                if (isFinishing()) { VeraToast.show(app, m); return; }
                render();
                new VeraDialog.Builder(ReadStatsActivity.this).title("KOReader 统计").message(m).positive("好", null).show();
            } });
        } }).start();
    }

    private int dp(int v) { return Ui.dp(this, v); }

    static void open(Context c, String bookKey) {
        Intent it = new Intent(c, ReadStatsActivity.class);
        if (bookKey != null) it.putExtra("book", bookKey);
        c.startActivity(it);
    }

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
