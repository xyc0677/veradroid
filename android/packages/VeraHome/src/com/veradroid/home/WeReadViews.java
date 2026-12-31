package com.veradroid.home;

import android.content.Context;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/**
 * 首页微信读书卡片（R58，#457）用的两个小控件。墨水屏友好：纯黑白（今天实心黑、其它天黑框空心，没有灰也没有渐变），
 * 不做动画，数据不变就不重画（setData 只在值变了时 invalidate；卡片本身只在缓存变了 / 换了一天时重搭）。
 */
final class WeReadViews {
    private WeReadViews() { }

    /**
     * 一周 7 根柱子（周一到周日），下面一排星期标签。今天的柱子实心黑、标签加粗；其它天画黑框空心柱（美术走查：原来的中灰在
     * 墨水屏上抖成网点、和周票 / “本周”小方块的实心 = 今天、空心 = 别的天也不一致）；没读的那天只画一道细底线。
     * 高度按这周最长的一天归一（{@link WeReadApi#barLevels}）。
     */
    static final class WeekBars extends View {
        private final Paint bar = new Paint(), lab = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float[] lv = new float[0];
        private int today = -1;
        private String[] labels = WeReadApi.weekdayLabels("zh");
        private final float density;

        WeekBars(Context c) {
            super(c);
            density = c.getResources().getDisplayMetrics().density;
            bar.setAntiAlias(false);   // 方块直角：墨水屏上不出灰边
            lab.setTextAlign(Paint.Align.CENTER);
            lab.setColor(Color.BLACK);
            lab.setTextSize(12 * c.getResources().getDisplayMetrics().scaledDensity * Ui.uiScale(c));
        }

        void setData(long[] daily, int todayIdx, String[] weekdayLabels) {
            float[] n = WeReadApi.barLevels(daily);
            if (java.util.Arrays.equals(n, lv) && todayIdx == today && java.util.Arrays.equals(weekdayLabels, labels)) return;
            lv = n; today = todayIdx; if (weekdayLabels != null && weekdayLabels.length == 7) labels = weekdayLabels;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            int n = lv.length;
            if (n == 0) return;
            int w = getWidth() - getPaddingLeft() - getPaddingRight(), h = getHeight() - getPaddingTop() - getPaddingBottom();
            Paint.FontMetrics fm = lab.getFontMetrics();
            float labH = fm.descent - fm.ascent;
            float gap = 4 * density;
            float area = h - labH - gap - 4 * density;   // 底下留出“今天”那道短线
            if (area <= 4 || w <= 0) return;
            float slot = w / (float) n;
            float bw = Math.max(3 * density, Math.min(slot * 0.5f, 14 * density));
            float base = getPaddingTop() + area;
            float tick = Math.max(2f, density * 1.2f);
            for (int i = 0; i < n; i++) {
                float cx = getPaddingLeft() + slot * (i + 0.5f);
                boolean t = i == today;
                float bh = lv[i] <= 0 ? tick : Math.max(tick * 2, area * lv[i]);
                float l = Math.round(cx - bw / 2), r = Math.round(cx + bw / 2), top = Math.round(base - bh), bot = Math.round(base);
                if (t || lv[i] <= 0 || bh < tick * 3) {
                    bar.setStyle(Paint.Style.FILL);
                    c.drawRect(l, top, r, bot, bar);
                } else {   // 别的天：空心柱，框线和底线同粗，对齐到整像素
                    bar.setStyle(Paint.Style.FILL);
                    int sw = Math.max(1, Math.round(tick));
                    c.drawRect(l, top, r, top + sw, bar);
                    c.drawRect(l, bot - sw, r, bot, bar);
                    c.drawRect(l, top, l + sw, bot, bar);
                    c.drawRect(r - sw, top, r, bot, bar);
                }
                lab.setTypeface(t ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                lab.setFakeBoldText(t);
                c.drawText(labels[i], cx, base + gap - fm.ascent, lab);
                if (t) {   // 今天：标签下面再加一道短黑线（细字体里加粗不明显）
                    float lw = Math.max(lab.measureText(labels[i]), bw);
                    float y = base + gap - fm.ascent + fm.descent + density;
                    bar.setStyle(Paint.Style.FILL);
                    c.drawRect(cx - lw / 2, y, cx + lw / 2, y + tick, bar);
                }
            }
        }
    }

    /**
     * 一行统计文字，按自己实际拿到的宽度从几种写法里挑第一种一行放得下的（{@link WeReadApi#pickFit}）；
     * 都放不下就用最完整的那种、换行显示。不设省略号：不会再出现“+4%”被截成“+4°”那种半截字（#457）。
     */
    static final class FitText extends TextView {
        private List<String> variants;
        private int fitW = -1;

        FitText(Context c, float sp) {
            super(c);
            setTextSize(Ui.textSp(sp) * Ui.uiScale(c));
            setTextColor(Color.BLACK);
            Fonts.apply(this, false);
        }

        /** variants 已经翻译好（L.f），从长到短。空列表 = 不显示。 */
        void setVariants(List<String> v) {
            variants = v;
            fitW = -1;
            setVisibility(v == null || v.isEmpty() ? GONE : VISIBLE);
            if (v != null && !v.isEmpty()) setText(v.get(0));
            requestLayout();
        }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            if (variants != null && !variants.isEmpty() && MeasureSpec.getMode(wSpec) != MeasureSpec.UNSPECIFIED) {
                int avail = MeasureSpec.getSize(wSpec) - getCompoundPaddingLeft() - getCompoundPaddingRight();
                if (avail != fitW) {
                    fitW = avail;
                    final Paint p = getPaint();
                    int i = WeReadApi.pickFit(variants, avail, new WeReadApi.Measure() {
                        @Override public float width(String s) { return p.measureText(s); }
                    });
                    String t = variants.get(i < 0 ? 0 : i);
                    setMaxLines(i < 0 ? Integer.MAX_VALUE : 1);
                    if (!t.contentEquals(getText())) setText(t);
                }
            }
            super.onMeasure(wSpec, hSpec);
        }
    }

    /**
     * 经典首页紧凑微信读书卡片（#441）：顶部标题行（“微信读书” + 今日 / 本周时长摘要 + 右侧 15 秒节流刷新按钮），
     * 下方显示最多 2 行最新划线与书名出处；无数据时显示简洁占位提示。点击卡片主体打开微信读书。
     * 未配置 Key 时返回 null。
     */
    static View buildClassicCard(final HomeActivity a) {
        if (!WeRead.configured(a)) return null;
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setStroke(Blocks.hairline(a), Color.BLACK);
        bg.setCornerRadius(Ui.dp(a, 6));
        card.setBackground(bg);
        card.setPadding(Ui.dp(a, 12), Ui.dp(a, 8), Ui.dp(a, 10), Ui.dp(a, 8));

        // 顶部标题行：微信读书 + 今日/本周时长摘要 + 手动刷新按钮
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = Ui.text(a, "微信读书", 14, true);
        head.addView(title);

        JSONObject d = WeRead.card(a);
        WeReadApi.Card v = (d != null && d.has("at")) ? WeRead.cardView(a, d) : null;
        List<String> summaryVariants = buildSummaryVariants(v);
        FitText sumView = new FitText(a, 12);
        sumView.setVariants(summaryVariants);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sp.leftMargin = Ui.dp(a, 8);
        if (summaryVariants.isEmpty()) {
            View spacer = new View(a);
            head.addView(spacer, sp);
        } else {
            head.addView(sumView, sp);
        }

        FrameLayout refBtn = new FrameLayout(a);
        refBtn.setPadding(Ui.dp(a, 10), Ui.dp(a, 4), Ui.dp(a, 4), Ui.dp(a, 4));
        refBtn.setContentDescription(L.t("刷新微信读书"));
        refBtn.addView(new Icons.IconView(a, Icons.Kind.REFRESH),
            new FrameLayout.LayoutParams(Ui.dp(a, 16), Ui.dp(a, 16), Gravity.CENTER));
        refBtn.setClickable(true);
        refBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { WeRead.manualRefresh(a); }
        });
        Ui.fast(refBtn, true);
        head.addView(refBtn);
        card.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 下方内容区：无数据占位 / 最新划线 + 书名出处
        if (v == null) {
            String hint = (d != null && d.has("err") && d.optString("err", "").length() > 0)
                ? L.t(d.optString("err")) : L.t("Wi-Fi 开着时自动同步，或点右侧刷新");
            TextView tv = new TextView(a);
            tv.setTextSize(Ui.textSp(12) * Ui.uiScale(a));
            tv.setTextColor(Color.BLACK);
            Fonts.apply(tv, false);
            tv.setText(hint);
            tv.setMaxLines(2);
            tv.setPadding(0, Ui.dp(a, 4), 0, 0);
            card.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else if (v.markText != null && v.markText.length() > 0) {
            TextView q = new TextView(a);
            q.setTextSize(Ui.textSp(13) * Ui.uiScale(a));
            q.setTextColor(Color.BLACK);
            Fonts.apply(q, false);
            String mark = v.markText.length() > 80 ? v.markText.substring(0, 79) + "\u2026" : v.markText;
            q.setText("\u201C" + mark + "\u201D");
            q.setMaxLines(2);
            q.setLineSpacing(0, 1.15f);
            q.setPadding(0, Ui.dp(a, 5), 0, 0);
            card.addView(q, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (v.markTitle != null && v.markTitle.length() > 0) {
                TextView src = new TextView(a);
                src.setTextSize(Ui.textSp(12) * Ui.uiScale(a));   // 美术走查：11 号在 300ppi 墨水屏上偏细偏小，统一到卡片最小字号 12
                src.setTextColor(Color.BLACK);
                Fonts.apply(src, false);
                src.setText(L.f("——《{0}》", v.markTitle));
                src.setGravity(Gravity.RIGHT);
                src.setMaxLines(1);
                src.setPadding(0, Ui.dp(a, 2), 0, 0);
                card.addView(src, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        } else if (summaryVariants.isEmpty()) {
            TextView empty = Ui.text(a, "暂无阅读时长与划线记录", 12, false);
            empty.setPadding(0, Ui.dp(a, 4), 0, 0);
            card.addView(empty, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        card.setClickable(true);
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                for (String p : WeRead.APP_PKGS) {
                    ResolveInfo ri = a.findApp(p);
                    if (ri != null) { a.launch(ri); return; }
                }
            }
        });
        card.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View view) { quoteDialog(a); return true; }
        });
        Ui.fast(card);
        return card;
    }

    /** 长按卡片：那句话显示什么（#671）。最新一条划线 / 随机一条划线 / 自己写一句。 */
    static void quoteDialog(final android.app.Activity a) {
        final int cur = WeRead.quoteMode(a);
        String[] items = {
            (cur == WeReadApi.Q_LATEST ? "✓  " : "　  ") + L.t("最新一条划线"),
            (cur == WeReadApi.Q_RANDOM ? "✓  " : "　  ") + L.t("随机一条划线（每小时换一句）"),
            (cur == WeReadApi.Q_CUSTOM ? "✓  " : "　  ") + L.t("自己写一句…"),
        };
        new VeraDialog.Builder(a).title("卡片上的那句话").items(items, new VeraDialog.OnPick() {
            @Override public void onPick(int which) {
                if (which == 0) { WeRead.setQuote(a, WeReadApi.Q_LATEST, null); return; }
                if (which == 1) { WeRead.setQuote(a, WeReadApi.Q_RANDOM, null); return; }
                final android.widget.EditText in = Ui.editText(a);
                in.setHint(L.t("写一句想每天看到的话"));
                in.setText(WeRead.quoteCustom(a));
                in.setMaxLines(3);
                new VeraDialog.Builder(a).title("自己写一句").view(in).negative("取消", null)
                    .positive("保存", new Runnable() { @Override public void run() {
                        String s = WeReadApi.cleanCustom(String.valueOf(in.getText()));
                        if (s.length() == 0) { VeraToast.show(a, "没有写字：还是显示最新一条划线"); WeRead.setQuote(a, WeReadApi.Q_LATEST, ""); return; }
                        WeRead.setQuote(a, WeReadApi.Q_CUSTOM, s);
                    } }).show();
            }
        }).show();
    }

    private static List<String> buildSummaryVariants(WeReadApi.Card v) {
        List<String> out = new ArrayList<String>();
        if (v == null) return out;
        String today = v.todaySec >= 0 ? L.f("今日 {0}", shortDur(v.todaySec)) : null;
        String week = v.weekSec >= 0 ? L.f("本周 {0} 小时", WeReadApi.hours(v.weekSec)) : null;
        if (today != null && week != null) {
            out.add(today + " · " + week);
            out.add(today);
            out.add(week);
        } else if (today != null) {
            out.add(today);
        } else if (week != null) {
            out.add(week);
        } else if (v.staleWeekSec >= 0) {
            out.add(L.f("上次一周 {0} 小时", WeReadApi.hours(v.staleWeekSec)));
        }
        return out;
    }

    private static String shortDur(long sec) {
        long[] hm = WeReadApi.hm(sec);
        String[] u = WeReadApi.units(L.lang());
        if (hm[0] > 0 && hm[1] > 0) return hm[0] + u[0] + hm[1] + u[1];
        if (hm[0] > 0) return hm[0] + u[0];
        return hm[1] + u[1];
    }
}
