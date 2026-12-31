package com.veradroid.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 读书专注时段（R27）的两个画面：
 * - 提示（extra block = 包名）：“现在是读书时间”，今天已读多久，“回去读书”随时能点；N 秒后才出现“继续打开”。
 *   墨水屏：没有动画、不逐秒刷新倒计时——先写一行静态的“N 秒后可以继续打开”，时间到了只把这一行换成按钮（一次局部刷新）。
 * - 设置（默认）：开关、时段（可跨午夜）、星期、等待秒数。
 */
public class ReadFocusActivity extends Activity {
    static void openSettings(Context c) {
        c.startActivity(new Intent(c, ReadFocusActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout page, body;
    private View top, rule;
    private TextView titleView;
    private String blockPkg;
    private Runnable reveal;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(20), dp(12), dp(20), dp(12));
        setContentView(page);
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.HORIZONTAL);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.addView(Icons.bar(this, Icons.Kind.BACK, Blocks.CLASSIC_BACK, new View.OnClickListener() {
            @Override public void onClick(View v) { onBackPressed(); }
        }));
        titleView = Ui.text(this, "读书专注时段", Blocks.CLASSIC_TITLE, true);
        titleView.setPadding(dp(12), 0, 0, 0);
        t.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(t);
        rule = Ui.rule(this, 2, Color.BLACK);
        page.addView(rule);
        top = t;
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        blockPkg = getIntent().getStringExtra("block");
        start();
    }

    @Override protected void onNewIntent(Intent it) {
        super.onNewIntent(it);
        setIntent(it);
        blockPkg = it.getStringExtra("block");
        start();
    }

    @Override protected void onDestroy() {
        if (reveal != null) h.removeCallbacks(reveal);
        super.onDestroy();
    }

    private void start() {
        if (reveal != null) { h.removeCallbacks(reveal); reveal = null; }
        if (blockPkg != null) renderBlock(); else renderSettings();
    }

    /** 提示页上按返回 = 回去读书（不给一键绕过）；设置页按返回就是关掉。 */
    @Override public void onBackPressed() {
        if (blockPkg != null) { backToReading(); return; }
        finish();
    }

    private int dp(int v) { return Ui.dp(this, v); }

    private String label(String pkg) {
        try { PackageManager pm = getPackageManager(); return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))); }
        catch (Throwable t) { return pkg; }
    }

    // ---------------------------------------------------------------- 提示

    private void renderBlock() {
        body.removeAllViews();
        top.setVisibility(View.GONE);
        rule.setVisibility(View.GONE);
        final String pkg = blockPkg;
        final int wait = ReadFocusGate.waitSec(this);
        body.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        TextView a = Ui.text(this, "现在是读书时间", 30, true);
        a.setGravity(Gravity.CENTER);
        body.addView(a, Blocks.match());
        TextView w = Ui.text(this, "读书专注时段 " + ReadFocus.hhmm(ReadFocusGate.from(this)) + "–" + ReadFocus.hhmm(ReadFocusGate.to(this)), 17, false);
        w.setGravity(Gravity.CENTER);
        w.setPadding(0, dp(10), 0, 0);
        body.addView(w, Blocks.match());
        TextView r = Ui.text(this, "今天已读 " + ReadFocusGate.readMinToday(this) + " 分钟", 22, false);
        r.setGravity(Gravity.CENTER);
        r.setPadding(0, dp(28), 0, 0);
        body.addView(r, Blocks.match());
        TextView app = Ui.text(this, "“" + label(pkg) + "”先放一放", 18, false);
        app.setGravity(Gravity.CENTER);
        app.setPadding(0, dp(10), 0, 0);
        body.addView(app, Blocks.match());
        body.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        body.addView(Ui.button(this, "回去读书", 22, true, new View.OnClickListener() { @Override public void onClick(View v) { backToReading(); } }), Blocks.match());

        // “继续打开”的位置一开始就留好（同样高），先放一行静态字；时间到了只换这一块
        final LinearLayout slot = new LinearLayout(this);
        slot.setOrientation(LinearLayout.VERTICAL);
        slot.setMinimumHeight(dp(56));
        slot.setGravity(Gravity.CENTER);
        final TextView note = Ui.text(this, wait + " 秒后可以继续打开", 16, false);
        note.setGravity(Gravity.CENTER);
        slot.addView(note, Blocks.match());
        LinearLayout.LayoutParams sp = Blocks.match();
        sp.topMargin = dp(12);
        sp.bottomMargin = dp(8);
        body.addView(slot, sp);
        reveal = new Runnable() { @Override public void run() {
            reveal = null;
            if (isFinishing() || !pkg.equals(blockPkg)) return;
            slot.removeAllViews();
            slot.addView(Ui.button(ReadFocusActivity.this, "继续打开“" + label(pkg) + "”", 17, false, new View.OnClickListener() {
                @Override public void onClick(View v) { continueApp(pkg); } }), Blocks.match());
        } };
        h.postDelayed(reveal, wait * 1000L);
    }

    private void continueApp(String pkg) {
        ReadFocusGate.grant(pkg);
        android.util.Log.i("VeraFocus", "pass " + pkg + " for 5 min");
        Intent it = getPackageManager().getLaunchIntentForPackage(pkg);
        if (it != null) try { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION)); } catch (Throwable ignored) { }
        blockPkg = null;
        finish();
        overridePendingTransition(0, 0);
    }

    /** 回到最近的阅读应用；最近读的是自带阅读器（或不知道）就回首页，首页的“继续阅读”卡片接着读。 */
    private void backToReading() {
        String r = ReadFocusGate.lastReading();
        if (r == null) r = Store.prefs(this, "home").getString("la_pkg", null);
        Intent it = null;
        if (r != null && !AppProf.READER.equals(r)) it = getPackageManager().getLaunchIntentForPackage(r);
        if (it != null) {
            try { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION)); blockPkg = null; finish(); overridePendingTransition(0, 0); return; }
            catch (Throwable ignored) { }
        }
        startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(getPackageName())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        blockPkg = null;
        finish();
        overridePendingTransition(0, 0);
    }

    // ---------------------------------------------------------------- 设置

    private void renderSettings() {
        body.removeAllViews();
        top.setVisibility(View.VISIBLE);
        rule.setVisibility(View.VISIBLE);
        titleView.setText(L.t("读书专注时段"));
        final boolean on = ReadFocusGate.on(this);
        LinearLayout g = Blocks.openGroup(this, null, null);
        Blocks.addRow(g, Blocks.navRow(this, on ? "读书专注时段：开" : "读书专注时段：关", on ? "开着 · 点一下关" : "点一下打开",
            new View.OnClickListener() { @Override public void onClick(View v) {
                ReadFocusGate.p(ReadFocusActivity.this).edit().putBoolean(ReadFocusGate.K_ON, !on).apply();
                VeraToast.show(ReadFocusActivity.this, on ? "读书专注时段已关" : "读书专注时段已开");
                renderSettings();
            } }));
        Blocks.addRow(g, Blocks.navRow(this, "开始时间", ReadFocus.hhmm(ReadFocusGate.from(this)),
            new View.OnClickListener() { @Override public void onClick(View v) { pickTime("开始时间", ReadFocusGate.K_FROM, ReadFocusGate.from(ReadFocusActivity.this)); } }));
        int f = ReadFocusGate.from(this), t = ReadFocusGate.to(this);
        Blocks.addRow(g, Blocks.navRow(this, "结束时间", ReadFocus.hhmm(t) + (t < f ? "（第二天）" : ""),
            new View.OnClickListener() { @Override public void onClick(View v) { pickTime("结束时间", ReadFocusGate.K_TO, ReadFocusGate.to(ReadFocusActivity.this)); } }));
        body.addView(g, Blocks.match());

        LinearLayout g2 = Blocks.openGroup(this, null, "星期 · " + ReadFocus.daysLabel(ReadFocusGate.days(this)));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, dp(8));
        String[] names = { "一", "二", "三", "四", "五", "六", "日" };
        final int[] dows = { 2, 3, 4, 5, 6, 7, 1 };
        int mask = ReadFocusGate.days(this);
        for (int i = 0; i < 7; i++) {
            final int bit = 1 << (dows[i] - 1);
            boolean in = (mask & bit) != 0;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            lp.leftMargin = dp(2); lp.rightMargin = dp(2);
            View b = Ui.button(this, names[i], 16, in, new View.OnClickListener() { @Override public void onClick(View v) {
                int m = ReadFocusGate.days(ReadFocusActivity.this) ^ bit;
                ReadFocusGate.p(ReadFocusActivity.this).edit().putInt(ReadFocusGate.K_DAYS, m).apply();
                renderSettings();
            } });
            ((TextView) b).setMinWidth(0); b.setMinimumWidth(0);
            b.setPadding(0, dp(6), 0, dp(6));
            row.addView(b, lp);
        }
        Blocks.addRow(g2, row);
        body.addView(g2, Blocks.gap(this, 16));

        LinearLayout g3 = Blocks.openGroup(this, null, "等几秒才能继续打开");
        String[] wl = new String[ReadFocus.WAITS.length];
        int sel = 0, cur = ReadFocusGate.waitSec(this);
        for (int i = 0; i < wl.length; i++) { wl[i] = ReadFocus.WAITS[i] + " 秒"; if (ReadFocus.WAITS[i] == cur) sel = i; }
        Blocks.SegBar bar = new Blocks.SegBar(this, wl, sel, new Blocks.SegBar.Listener() { @Override public void onPick(int i) {
            ReadFocusGate.p(ReadFocusActivity.this).edit().putInt(ReadFocusGate.K_WAIT, ReadFocus.WAITS[i]).apply();
        } }).chips();
        LinearLayout.LayoutParams bp = Blocks.match();
        bp.topMargin = dp(8); bp.bottomMargin = dp(8);
        g3.addView(bar, bp);
        body.addView(g3, Blocks.gap(this, 16));

        TextView n = Ui.text(this, "时段里切到不是阅读类的应用时，先盖一页“现在是读书时间”，可以马上回去读书，等几秒后也可以继续打开；"
            + "继续打开的应用 5 分钟内不再提醒。阅读应用、自带阅读器、桌面、设置、输入法、电话和闹钟不受影响。今天已读 "
            + ReadFocusGate.readMinToday(this) + " 分钟。", 14, false);
        n.setPadding(0, dp(14), 0, 0);
        body.addView(n);
    }

    private void pickTime(final String title, final String key, int cur) {
        String[] hours = new String[24];
        for (int i = 0; i < 24; i++) hours[i] = i + " 点";
        final int curMin = cur % 60;
        new VeraDialog.Builder(this).title(title).items(hours, new VeraDialog.OnPick() { @Override public void onPick(final int hr) {
            final int[] mins = { 0, 15, 30, 45 };
            String[] ml = new String[mins.length];
            int sel = 0;
            for (int i = 0; i < mins.length; i++) { ml[i] = ReadFocus.hhmm(hr * 60 + mins[i]); if (mins[i] == curMin) sel = i; }
            new VeraDialog.Builder(ReadFocusActivity.this).title(title).items(ml, new VeraDialog.OnPick() { @Override public void onPick(int i) {
                ReadFocusGate.p(ReadFocusActivity.this).edit().putInt(key, hr * 60 + mins[i]).apply();
                if (ReadFocusGate.from(ReadFocusActivity.this) == ReadFocusGate.to(ReadFocusActivity.this))
                    VeraToast.show(ReadFocusActivity.this, "开始和结束一样：没有时段，不会提醒");
                renderSettings();
            } }).selected(sel).negative("取消", null).show();
        } }).selected(cur / 60).negative("取消", null).show();
    }
}
