// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Battery and reading summary (built-in + 3rd-party readers + optional same-account multi-device sync). */
public class StatsActivity extends Activity {
    private LinearLayout list;
    private TextView sub;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(16), dp(8), dp(16), dp(8));
        setContentView(page);

        TextView title = Ui.text(this, "使用统计", 30, true);
        title.setPadding(0, dp(8), 0, dp(4));
        page.addView(title);

        sub = Ui.text(this, Stats.syncStatusLine(this), 14, false);
        sub.setTextColor(Color.BLACK);
        sub.setPadding(0, 0, 0, dp(8));
        page.addView(sub);

        // 经典样式以前是自由滚动，页顶 / 页底会压住半行（底下两颗按钮被“同步/刷新”压住一半）：改成整页翻，底栏加“上一页 / 页码 / 下一页”。
        // 方块样式照旧交给 Blocks.restyle 换成分页容器和统一的翻页条。
        final boolean classic = !Blocks.on(this);
        final ScrollView scroll = classic ? new PageScrollView(this) : new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.addView(Ui.button(this, "返回", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (classic) {
            final PageScrollView ps = (PageScrollView) scroll;
            final TextView pageNo = Ui.text(this, "", 14, false);
            pageNo.setGravity(Gravity.CENTER);
            final View prev = Ui.button(this, "上一页", 16, false, new View.OnClickListener() {
                @Override public void onClick(View v) { if (ps.page(-1)) ps.firePage(); }
            });
            final View next = Ui.button(this, "下一页", 16, false, new View.OnClickListener() {
                @Override public void onClick(View v) { if (ps.page(1)) ps.firePage(); }
            });
            // 只有一页时两颗翻页按钮不显示（以前照样画着，点了没反应，2.0.204 走查）。用“看不见但占位”：
            // 这里会在排版当中被调用，改成不占位要重新排版，排版当中提的重排会丢。
            prev.setVisibility(View.INVISIBLE);
            next.setVisibility(View.INVISIBLE);
            final Runnable label = new Runnable() { @Override public void run() {
                boolean many = ps.pages() > 1;
                String t = many ? ps.currentPage() + " / " + ps.pages() : "";
                if (!t.equals(String.valueOf(pageNo.getText()))) pageNo.setText(t);
                int vis = many ? View.VISIBLE : View.INVISIBLE;
                if (prev.getVisibility() != vis) { prev.setVisibility(vis); next.setVisibility(vis); }
            } };
            actions.addView(prev, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            actions.addView(pageNo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            actions.addView(next, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            ps.setOnPage(label);
            list.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) { label.run(); }
            });
        }
        actions.addView(Ui.button(this, "同步/刷新", 16, true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (Stats.syncEnabled(StatsActivity.this)) {
                    triggerSync(true);
                } else {
                    render();
                }
            }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(actions);
        Blocks.restyle(this, page, title, actions, "Stats / reading & battery");
        render();
        if (Stats.syncEnabled(this)) {
            Stats.syncAsync(this, false, false, new Stats.SyncCallback() {
                @Override public void onResult(boolean ok, String msg) {
                    runOnUiThread(new Runnable() { @Override public void run() { if (!isFinishing()) render(); } });
                }
            });
        }
    }

    private void triggerSync(final boolean toast) {
        if (toast) VeraToast.show(this, "正在同步阅读统计…");
        Stats.syncAsync(this, true, false, new Stats.SyncCallback() {
            @Override public void onResult(final boolean ok, final String msg) {
                runOnUiThread(new Runnable() { @Override public void run() {
                    if (isFinishing()) return;
                    render();
                    if (toast) VeraToast.show(StatsActivity.this, msg);
                } });
            }
        });
    }

    private void render() {
        sub.setText(L.t(Stats.syncStatusLine(this)));
        list.removeAllViews();
        section("电量", Stats.batteryLines(this));
        section("待机耗电体检（过去 24 小时）", Stats.batteryAudit(this));
        section("阅读总览（含第三方阅读应用）", Stats.readingLines(this));
        section("按应用统计", Stats.appLines(this));

        list.addView(Blocks.sectionTitle(this, "阅读档案", 22));
        TextView jt = Ui.text(this, "连续阅读 " + Journal.streak(this) + " 天 · 读书票 " + Journal.finishedCount(this) + " 张 · 成就 "
            + Journal.unlockedCount(this) + "/" + Journal.badgeTotal() + "　›", 16, false);
        jt.setPadding(0, dp(8), 0, dp(8));
        jt.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            startActivity(new android.content.Intent(StatsActivity.this, JournalActivity.class));
        } });
        list.addView(jt);
        TextView rs = Ui.text(this, "阅读统计：图表、速度、目标、年度报告、导出 / 导入　›", 16, false);
        rs.setPadding(0, dp(4), 0, dp(8));
        rs.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ReadStatsActivity.open(StatsActivity.this, null); } });
        list.addView(rs);
        list.addView(Blocks.sep(this));

        list.addView(Blocks.sectionTitle(this, "多设备互通与管理", 22));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(6), 0, dp(8));

        final boolean bound = Stats.isBound(this);
        final boolean on = Stats.syncEnabled(this);
        String syncLabel = !bound ? "绑定账号开启互通" : (on ? "多设备互通：已开" : "多设备互通：已关");
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp1.rightMargin = dp(8);
        row.addView(Ui.button(this, syncLabel, 15, on, new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!Stats.isBound(StatsActivity.this)) {
                    BindGate.ensureBound(
                        StatsActivity.this,
                        "阅读统计多设备互通",
                        "绑定 VeraDroid 账号后，同一账号下的多台 Kindle 阅读时长将自动汇总互通，且可随时在此开关。",
                        new Runnable() { @Override public void run() {
                            Stats.setSyncEnabled(StatsActivity.this, true);
                            triggerSync(true);
                        } }
                    );
                } else {
                    boolean next = !Stats.syncEnabled(StatsActivity.this);
                    Stats.setSyncEnabled(StatsActivity.this, next);
                    render();
                    if (next) triggerSync(true);
                    else VeraToast.show(StatsActivity.this, "已切换为仅本机统计");
                }
            }
        }), lp1);

        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        row.addView(Ui.button(this, "重置本机阅读统计", 15, false, new View.OnClickListener() {
            @Override public void onClick(View v) { confirmReset(); }
        }), lp2);
        if (Blocks.on(this)) {   // 第十六轮：两颗粗体胶囊换成两行列表（和“我的”页一样，标题 + 小字 + ›），说明缩成一句
            final View syncBtn = row.getChildAt(0), resetBtn = row.getChildAt(1);
            String syncHint = !bound ? "未绑定账号" : (on ? "已开" : "已关");
            LinearLayout r1 = Blocks.navRow(this, "多设备互通", syncHint, new View.OnClickListener() {
                @Override public void onClick(View v) { syncBtn.performClick(); } });
            LinearLayout r2 = Blocks.navRow(this, "重置本机阅读统计", "只计屏幕亮着时的阅读；旧版留下的异常数据可以清掉", new View.OnClickListener() {
                @Override public void onClick(View v) { resetBtn.performClick(); } });
            r1.setPadding(0, r1.getPaddingTop(), r1.getPaddingRight(), r1.getPaddingBottom());
            r2.setPadding(0, r2.getPaddingTop(), r2.getPaddingRight(), r2.getPaddingBottom());
            list.addView(r1);
            // #587：阅读档案是另一份数据，“重置”清不到；清空入口放在它下面
            LinearLayout r3 = Blocks.navRow(this, "清空阅读档案", "阅读日历、连续天数、成就、读书票、按书记录", new View.OnClickListener() {
                @Override public void onClick(View v) { confirmClearJournal(); } });
            r3.setPadding(0, r3.getPaddingTop(), r3.getPaddingRight(), r3.getPaddingBottom());
            list.addView(Blocks.sep(this));
            list.addView(r2);
            list.addView(Blocks.sep(this));
            list.addView(r3);
            return;
        }
        list.addView(row);
        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setPadding(0, dp(8), 0, 0);
        row3.addView(Ui.button(this, "清空阅读档案", 15, false, new View.OnClickListener() {
            @Override public void onClick(View v) { confirmClearJournal(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        list.addView(row3);

        TextView tip = Ui.text(this, "说明：仅统计点亮使用中的有效阅读时长，合盖休眠与锁屏期间不再计入。如旧版本残留异常数据，可点右侧重置。", 13, false);
        tip.setTextColor(Color.BLACK);
        tip.setPadding(0, dp(2), dp(6), dp(20));   // 走查 2.0.199–201：最后一个字被下面的“同步 / 刷新”按钮切掉一截——底下、右边多留一点
        list.addView(tip);
    }

    /** #587：确认框写明清掉什么、不动什么。“取消”是右边实心的主按钮，清空放左边空心（顺手点右下角不会清）。 */
    private void confirmClearJournal() {
        String msg = L.t("会清掉本机的：每天的阅读时长（日历、连续天数）、按书的累计时间和阅读日期、成就、读书票，以及从 KOReader 导入的阅读记录。清了不能恢复。")
            + "\n\n" + L.t("不动：书本身、阅读位置和书签、划线笔记、阅读目标，以及这一页的今日 / 本周 / 累计时长（那一份用“重置本机阅读统计”清）。");
        if (Stats.syncEnabled(this)) msg += "\n\n" + L.t("已开多设备互通：同一账号其它设备上的记录不受影响，仍会合在一起显示；要全部清掉，需要在每台设备上各清一次。");
        new VeraDialog.Builder(this)
            .title("清空阅读档案？")
            .message(msg)
            .negative("清空档案", new Runnable() {
                @Override public void run() {
                    Journal.clearAll(StatsActivity.this);
                    render();
                    VeraToast.show(StatsActivity.this, "阅读档案已清空");
                }
            })
            .positive("取消", null)
            .show();
    }

    private void confirmReset() {
        new VeraDialog.Builder(this)
            .title("重置本机阅读统计")
            .message("将清空本机的今日、本周、累计及各应用阅读时长记录（不影响书签和阅读进度）。阅读档案（日历、成就、读书票）不在这里，要清请用“清空阅读档案”。确定继续？")
            .negative("取消", null)
            .positive("确定重置", new Runnable() {
                @Override public void run() {
                    Stats.resetReading(StatsActivity.this, new Runnable() {
                        @Override public void run() {
                            runOnUiThread(new Runnable() { @Override public void run() {
                                if (isFinishing()) return;
                                render();
                                VeraToast.show(StatsActivity.this, "本机阅读统计已重置");
                            } });
                        }
                    });
                }
            })
            .show();
    }

    private void section(String title, String[] lines) {
        list.addView(Blocks.sectionTitle(this, title, 22));
        for (String line : lines) {
            TextView t = Ui.text(this, line, 16, false);
            t.setPadding(0, dp(5), 0, dp(5));
            list.addView(t);
            list.addView(Blocks.sep(this));
        }
    }

    private int dp(int v) { return Ui.dp(this, v); }

    @Override protected void onResume() {
        super.onResume();
        StatusBarService.suppress(this, StatusBarService.hideOnSubPage(this));
        StatusBarService.refresh(this);
        Stats.sampleBattery(this);
        render();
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
