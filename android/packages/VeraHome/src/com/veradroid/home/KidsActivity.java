package com.veradroid.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 儿童模式（R3）的三个画面：
 * - 拦截（extra block = 包名，why = 原因）：说明为什么不能开，“回到桌面”，家长输 PIN 放行 30 分钟（放行后直接打开那个应用）；
 * - 设置（默认）：没设过 PIN 先设；开着儿童模式时先输 PIN；
 * - 关口（extra gate）：孩子点设置页时先输 PIN，对了放行 30 分钟。
 */
public class KidsActivity extends Activity {
    static void openSettings(Context c) {
        c.startActivity(new Intent(c, KidsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }
    static void openGate(Context c) {
        c.startActivity(new Intent(c, KidsActivity.class).putExtra("gate", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    private LinearLayout page, body;
    private TextView titleView;
    private String blockPkg, why;
    private boolean gate;
    private int appsPage = -1;   // >= 0：在选应用
    private List<String[]> apps;   // {pkg, label}

    // PIN 键盘
    private final StringBuilder typed = new StringBuilder();
    private TextView dots, msg;
    private String firstPin;
    private int pinStep;   // 0 = 输家长 PIN 验证，1 = 新 PIN 第一次，2 = 新 PIN 第二次
    private Runnable afterPin;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        blockPkg = getIntent().getStringExtra("block");
        why = getIntent().getStringExtra("why");
        gate = getIntent().getBooleanExtra("gate", false);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(20), dp(12), dp(20), dp(12));
        setContentView(page);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(Icons.bar(this, Icons.Kind.BACK, Blocks.CLASSIC_BACK, new View.OnClickListener() {
            @Override public void onClick(View v) { onBackPressed(); }
        }));
        titleView = Ui.text(this, "儿童模式", Blocks.CLASSIC_TITLE, true);
        titleView.setPadding(dp(12), 0, 0, 0);
        top.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(top);
        View rule = Ui.rule(this, 2, Color.BLACK);
        page.addView(rule);
        Blocks.restyleTop(this, page, top, rule, "Kids mode", "儿童模式", null);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        start();
    }

    @Override protected void onNewIntent(Intent it) {
        super.onNewIntent(it);
        setIntent(it);
        blockPkg = it.getStringExtra("block");
        why = it.getStringExtra("why");
        gate = it.getBooleanExtra("gate", false);
        appsPage = -1;
        start();
    }

    private void start() {
        if (blockPkg != null) { renderBlock(); return; }
        if (gate) { askPin("家长 PIN", new Runnable() { @Override public void run() { Kids.grantPass(KidsActivity.this); VeraToast.show(KidsActivity.this, "已解锁 30 分钟"); finish(); } }); return; }
        if (!Kids.hasPin(this)) { newPin(new Runnable() { @Override public void run() { renderSettings(); } }); return; }
        if (Kids.on(this) && !Kids.passing(this)) { askPin("家长 PIN", new Runnable() { @Override public void run() { Kids.grantPass(KidsActivity.this); renderSettings(); } }); return; }
        renderSettings();
    }

    @Override public void onBackPressed() {
        if (appsPage >= 0) { appsPage = -1; renderSettings(); return; }
        if (blockPkg != null) { goHome(); return; }
        finish();
    }

    private void goHome() {
        startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(getPackageName())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        finish();
    }

    private int dp(int v) { return Ui.dp(this, v); }

    private String label(String pkg) {
        try { PackageManager pm = getPackageManager(); return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))); }
        catch (Throwable t) { return pkg; }
    }

    // ---------------------------------------------------------------- 拦截

    private void renderBlock() {
        body.removeAllViews();
        titleView.setText(L.t("先休息一下"));
        TextView a = Ui.text(this, "“" + label(blockPkg) + "”现在不能打开", 24, true);
        a.setPadding(0, dp(32), 0, dp(12));
        body.addView(a);
        body.addView(Ui.text(this, why == null ? "" : why, 19, false));
        TextView s = Ui.text(this, "今天读书 " + Kids.readMsToday(this) / 60000L + " 分钟 · 玩 " + Kids.playedMs(this) / 60000L + " 分钟", 15, false);
        s.setPadding(0, dp(16), 0, 0);
        body.addView(s);
        body.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        body.addView(Ui.button(this, "回到桌面", 20, true, new View.OnClickListener() { @Override public void onClick(View v) { goHome(); } }), Blocks.match());
        LinearLayout.LayoutParams lp = Blocks.match();
        lp.topMargin = dp(10);
        body.addView(Ui.button(this, "家长：输 PIN 放行 30 分钟", 16, false, new View.OnClickListener() { @Override public void onClick(View v) {
            askPin("家长 PIN", new Runnable() { @Override public void run() {
                Kids.grantPass(KidsActivity.this);
                Intent it = getPackageManager().getLaunchIntentForPackage(blockPkg);
                if (it != null) try { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) { }
                finish();
            } });
        } }), lp);
    }

    // ---------------------------------------------------------------- 设置

    private void renderSettings() {
        body.removeAllViews();
        titleView.setText(L.t("儿童模式"));
        final boolean on = Kids.on(this);
        LinearLayout g = Blocks.openGroup(this, null, null);
        Blocks.addRow(g, Blocks.navRow(this, on ? "儿童模式：开" : "儿童模式：关", on ? "开着 · 点一下关" : "点一下打开",
            new View.OnClickListener() { @Override public void onClick(View v) {
                if (!on && Kids.allowed(KidsActivity.this).isEmpty()) VeraToast.show(KidsActivity.this, "还没选应用：孩子只能用 VeraDroid 自己的阅读器");
                Kids.p(KidsActivity.this).edit().putBoolean("on", !on).putLong("pass_until", 0).apply();
                Kids.changed();
                VeraToast.show(KidsActivity.this, on ? "儿童模式已关" : "儿童模式已开：再进设置要输家长 PIN");
                if (!on) { goHome(); return; }
                renderSettings();
            } }));
        int na = Kids.allowed(this).size();
        Blocks.addRow(g, Blocks.navRow(this, "允许的应用", na == 0 ? "一个也没选" : "已选 " + na + " 个",
            new View.OnClickListener() { @Override public void onClick(View v) { appsPage = 0; renderApps(); } }));
        final int[] lims = { 0, 30, 45, 60, 90, 120 };
        int lim = Kids.limitMin(this);
        Blocks.addRow(g, Blocks.navRow(this, "每天能玩多久", lim == 0 ? "不限（阅读不算）" : lim + " 分钟（阅读不算）",
            pickInt("每天能玩多久", lims, "不限", "limit")));
        final int[] rfs = { 0, 15, 20, 30, 45, 60 };
        int rf = Kids.readFirstMin(this);
        Blocks.addRow(g, Blocks.navRow(this, "先读后玩", rf == 0 ? "不要求" : "先读满 " + rf + " 分钟",
            pickInt("先读后玩", rfs, "不要求", "readfirst")));
        Blocks.addRow(g, Blocks.navRow(this, "睡前锁定", Kids.bedOn(this) ? Kids.hhmm(Kids.bedFrom(this)) + " – " + Kids.hhmm(Kids.bedTo(this)) : "关",
            new View.OnClickListener() { @Override public void onClick(View v) { pickBed(); } }));
        body.addView(g, Blocks.match());

        LinearLayout g2 = Blocks.openGroup(this, null, "今天");
        Blocks.addRow(g2, Blocks.navRow(this, "读书 " + Kids.readMsToday(this) / 60000L + " 分钟 · 玩 " + Kids.playedMs(this) / 60000L + " 分钟",
            Kids.passing(this) ? "放行中 · 点一下结束" : null, new View.OnClickListener() { @Override public void onClick(View v) {
                if (Kids.passing(KidsActivity.this)) { Kids.endPass(KidsActivity.this); VeraToast.show(KidsActivity.this, "放行已结束"); renderSettings(); }
            } }));
        Blocks.addRow(g2, Blocks.navRow(this, "改家长 PIN", "4–6 位数字",
            new View.OnClickListener() { @Override public void onClick(View v) { newPin(new Runnable() { @Override public void run() { VeraToast.show(KidsActivity.this, "家长 PIN 已改"); renderSettings(); } }); } }));
        body.addView(g2, Blocks.match());
        TextView n = Ui.text(this, "孩子回到 Kindle 不受限制：Kindle 原生只能看书。开着儿童模式时，进设置和这一页都要家长 PIN。", 14, false);
        n.setPadding(0, dp(12), 0, 0);
        body.addView(n);
    }

    private View.OnClickListener pickInt(final String title, final int[] vals, final String zeroLabel, final String key) {
        return new View.OnClickListener() { @Override public void onClick(View v) {
            String[] names = new String[vals.length];
            int sel = 0, cur = Kids.p(KidsActivity.this).getInt(key, "limit".equals(key) ? 60 : 0);
            for (int i = 0; i < vals.length; i++) { names[i] = vals[i] == 0 ? zeroLabel : vals[i] + " 分钟"; if (vals[i] == cur) sel = i; }
            new VeraDialog.Builder(KidsActivity.this).title(title).items(names, new VeraDialog.OnPick() { @Override public void onPick(int i) {
                Kids.p(KidsActivity.this).edit().putInt(key, vals[i]).apply(); Kids.changed(); renderSettings();
            } }).selected(sel).negative("取消", null).show();
        } };
    }

    private void pickBed() {
        final int[][] opts = { { 20 * 60 + 30, 6 * 60 + 30 }, { 21 * 60, 7 * 60 }, { 21 * 60 + 30, 7 * 60 }, { 22 * 60, 7 * 60 }, { 22 * 60 + 30, 7 * 60 } };
        String[] names = new String[opts.length + 1];
        names[0] = "关";
        int sel = 0;
        for (int i = 0; i < opts.length; i++) {
            names[i + 1] = Kids.hhmm(opts[i][0]) + " – " + Kids.hhmm(opts[i][1]);
            if (Kids.bedOn(this) && Kids.bedFrom(this) == opts[i][0] && Kids.bedTo(this) == opts[i][1]) sel = i + 1;
        }
        new VeraDialog.Builder(this).title("睡前锁定").items(names, new VeraDialog.OnPick() { @Override public void onPick(int i) {
            android.content.SharedPreferences.Editor ed = Kids.p(KidsActivity.this).edit();
            if (i == 0) ed.putBoolean("bed", false);
            else ed.putBoolean("bed", true).putInt("bed_from", opts[i - 1][0]).putInt("bed_to", opts[i - 1][1]);
            ed.apply(); Kids.changed(); renderSettings();
        } }).selected(sel).negative("取消", null).show();
    }

    // ---------------------------------------------------------------- 选应用

    private void loadApps() {
        apps = new ArrayList<String[]>();
        PackageManager pm = getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Set<String> seen = new java.util.HashSet<String>();
        for (ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(getPackageName()) || "com.android.documentsui".equals(pkg) || !seen.add(pkg)) continue;
            ApplicationInfo ai = ri.activityInfo.applicationInfo;
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0 && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) continue;
            apps.add(new String[] { pkg, String.valueOf(ri.loadLabel(pm)) });
        }
        final java.text.Collator zh = java.text.Collator.getInstance(java.util.Locale.CHINA);
        Collections.sort(apps, new Comparator<String[]>() { @Override public int compare(String[] a, String[] b) { return zh.compare(a[1], b[1]); } });
    }

    private void renderApps() {
        if (apps == null) loadApps();
        body.removeAllViews();
        titleView.setText(L.t("允许的应用"));
        final Set<String> allow = Kids.allowed(this);
        int per = Math.max(5, (getResources().getDisplayMetrics().heightPixels - dp(240)) / dp(58));
        int pages = Math.max(1, (apps.size() + per - 1) / per);
        appsPage = Math.max(0, Math.min(pages - 1, appsPage));
        TextView h = Ui.text(this, "点一下选上 / 取消；阅读应用（不计“玩”的时长）后面标着“阅读”", 15, false);
        h.setPadding(0, dp(10), 0, dp(6));
        body.addView(h);
        if (apps.isEmpty()) body.addView(Ui.text(this, "还没装别的应用", 18, false));
        for (int i = appsPage * per; i < Math.min(apps.size(), appsPage * per + per); i++) {
            final String pkg = apps.get(i)[0];
            boolean in = allow.contains(pkg);
            TextView r = Ui.text(this, (in ? "✓  " : "　  ") + apps.get(i)[1] + (Kids.isPlay(pkg) ? "" : "  · 阅读"), 19, in);
            r.setPadding(0, dp(12), 0, dp(12));
            r.setSingleLine(true);
            r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                Set<String> s = Kids.allowed(KidsActivity.this);
                if (!s.remove(pkg)) s.add(pkg);
                Kids.p(KidsActivity.this).edit().putStringSet("apps", s).apply();
                Kids.changed();
                renderApps();
            } });
            body.addView(r, Blocks.match());
            body.addView(Ui.rule(this, 1, android.graphics.Color.BLACK));   // 第三十一轮：分隔线不用灰
        }
        body.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        LinearLayout nav = new LinearLayout(this);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.addView(Ui.button(this, "‹ 上一页", 16, false, new View.OnClickListener() { @Override public void onClick(View v) { appsPage--; renderApps(); } }));
        TextView pn = Ui.text(this, (appsPage + 1) + " / " + pages, 16, true);
        pn.setGravity(Gravity.CENTER);
        nav.addView(pn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        nav.addView(Ui.button(this, "下一页 ›", 16, false, new View.OnClickListener() { @Override public void onClick(View v) { appsPage++; renderApps(); } }));
        body.addView(nav, Blocks.match());
        LinearLayout.LayoutParams dl = Blocks.match();
        dl.topMargin = dp(8);
        body.addView(Ui.button(this, "完成", 18, true, new View.OnClickListener() { @Override public void onClick(View v) { appsPage = -1; renderSettings(); } }), dl);
    }

    // ---------------------------------------------------------------- PIN 键盘

    private void askPin(String title, Runnable ok) { pinStep = 0; afterPin = ok; renderPad(title); }
    private void newPin(Runnable ok) { pinStep = 1; afterPin = ok; renderPad("设家长 PIN（4–6 位数字）"); }

    private void renderPad(String title) {
        body.removeAllViews();
        typed.setLength(0);
        TextView t = Ui.text(this, title, 22, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(24), 0, dp(8));
        body.addView(t, Blocks.match());
        dots = Ui.text(this, " ", 30, true);
        dots.setGravity(Gravity.CENTER);
        body.addView(dots, Blocks.match());
        msg = Ui.text(this, Kids.waitMs(this) > 0 ? "输错太多次，" + (Kids.waitMs(this) / 60000 + 1) + " 分钟后再试" : " ", 15, false);
        msg.setGravity(Gravity.CENTER);
        msg.setPadding(0, dp(4), 0, dp(12));
        body.addView(msg, Blocks.match());
        String[][] keys = { { "1", "2", "3" }, { "4", "5", "6" }, { "7", "8", "9" }, { "删除", "0", "确定" } };
        for (String[] row : keys) {
            LinearLayout r = new LinearLayout(this);
            for (final String k : row) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(64), 1);
                lp.setMargins(dp(4), dp(4), dp(4), dp(4));
                r.addView(Ui.button(this, k, k.length() > 1 ? 18 : 26, k.equals("确定"), new View.OnClickListener() { @Override public void onClick(View v) { press(k); } }), lp);
            }
            body.addView(r, Blocks.match());
        }
    }

    private void press(String k) {
        if (k.equals("删除")) { if (typed.length() > 0) typed.setLength(typed.length() - 1); showDots(); return; }
        if (!k.equals("确定")) { if (typed.length() < 6) typed.append(k); showDots(); return; }
        String pin = typed.toString();
        typed.setLength(0);
        showDots();
        if (pinStep == 0) {
            if (Kids.waitMs(this) > 0) { msg.setText(L.t("输错太多次，" + (Kids.waitMs(this) / 60000 + 1) + " 分钟后再试")); return; }
            if (Kids.checkPin(this, pin)) { afterPin.run(); return; }
            msg.setText(L.t(Kids.waitMs(this) > 0 ? "输错太多次，" + (Kids.waitMs(this) / 60000 + 1) + " 分钟后再试" : "PIN 不对"));
            return;
        }
        if (pinStep == 1) {
            if (pin.length() < 4 || pin.length() > 6) { msg.setText(L.t("要 4–6 位数字")); return; }
            firstPin = pin; pinStep = 2; msg.setText(L.t("再输一次确认")); return;
        }
        if (!pin.equals(firstPin)) { pinStep = 1; firstPin = null; msg.setText(L.t("两次不一样，请重新输入")); return; }
        Kids.setPin(this, pin);
        firstPin = null;
        afterPin.run();
    }

    private void showDots() {
        StringBuilder d = new StringBuilder();
        for (int i = 0; i < typed.length(); i++) { if (i > 0) d.append(' '); d.append('●'); }
        if (dots != null) dots.setText(d.length() == 0 ? " " : d.toString());
    }
}
