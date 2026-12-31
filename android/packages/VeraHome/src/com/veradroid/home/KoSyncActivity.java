package com.veradroid.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * “KOReader 进度同步”设置页（R32）：开关（默认关）、服务器地址、用户名、密码（只存 md5）、注册 / 登录、书的识别方式。
 * 从自带阅读器的“系统”设置单和 VeraHome 设置里进来。联网只在后台线程（{@link KoSync#login}）。
 */
public class KoSyncActivity extends Activity {
    static void open(Context c) {
        Intent it = new Intent(c, KoSyncActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        if (!(c instanceof Activity)) it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(it);
    }

    static final String[] METHOD_L = { "部分 MD5（KOReader 默认）", "文件名" };

    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout body;
    private EditText server, user, pass;
    private boolean busy, gone;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(20), dp(12), dp(20), dp(12));
        setContentView(page);
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.HORIZONTAL);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.addView(Icons.bar(this, Icons.Kind.BACK, Blocks.CLASSIC_BACK, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        }));
        TextView title = Ui.text(this, "KOReader 进度同步", Blocks.CLASSIC_TITLE, true);
        title.setPadding(dp(12), 0, 0, 0);
        t.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(t);
        page.addView(Ui.rule(this, 2, Color.BLACK));
        ScrollView sv = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        render();
    }

    @Override protected void onDestroy() { gone = true; super.onDestroy(); }

    private int dp(int v) { return Ui.dp(this, v); }

    private void render() {
        body.removeAllViews();
        final SharedPreferences p = KoSync.p(this);
        final boolean in = KoSync.loggedIn(this);
        final KoSyncApi.Account a = KoSync.account(this);

        LinearLayout g = Blocks.openGroup(this, null, null);
        Blocks.addRow(g, Blocks.row(this, "同步阅读进度", in ? "打开书时取一次，翻页停下、退出、息屏时传一次" : "先在下面登录",
            new Blocks.Switch(this, in && p.getBoolean(KoSync.K_ON, false), new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) {
                    if (on && !KoSync.loggedIn(KoSyncActivity.this)) { VeraToast.show(KoSyncActivity.this, "先登录或注册"); render(); return; }
                    p.edit().putBoolean(KoSync.K_ON, on).apply();
                    VeraToast.show(KoSyncActivity.this, on ? "KOReader 进度同步已开" : "KOReader 进度同步已关");
                } })));
        Blocks.addRow(g, Blocks.row(this, "书的识别方式", "要和 KOReader 里“文档匹配方式”选的一样",
            new Blocks.Stepper(this, METHOD_L, KoSync.method(this), new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) { p.edit().putInt(KoSync.K_METHOD, i).apply(); } }).wrap()));
        body.addView(g, Blocks.match());

        LinearLayout g2 = Blocks.openGroup(this, null, in ? L.f("已登录：{0}", a.user) : "账号");
        server = field(g2, "服务器地址", a.server != null ? a.server : KoSyncApi.DEFAULT_SERVER, false);
        user = field(g2, "用户名", a.user != null ? a.user : "", false);
        pass = field(g2, "密码", "", true);
        if (in) pass.setHint(L.t("已保存（只存加密后的），要换账号再输入"));
        body.addView(g2, Blocks.gap(this, 16));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        row.addView(Ui.button(this, "登录", 17, true, new View.OnClickListener() { @Override public void onClick(View v) { go(false); } }), lp);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp2.leftMargin = dp(10);
        row.addView(Ui.button(this, "注册新账号", 17, false, new View.OnClickListener() { @Override public void onClick(View v) { go(true); } }), lp2);
        body.addView(row, Blocks.gap(this, 12));
        if (in) {
            body.addView(Ui.button(this, "退出登录", 16, false, new View.OnClickListener() { @Override public void onClick(View v) {
                KoSync.logout(KoSyncActivity.this);
                VeraToast.show(KoSyncActivity.this, "已退出登录，同步已关");
                render();
            } }), Blocks.gap(this, 10));
        }

        TextView n = Ui.text(this, "和 KOReader 的“进度同步”插件用同一个服务器和账号，就能在两边接着读。"
            + "只有打开了才联网；传上去的只有书的哈希（不是书名）、读到哪里、百分比和设备名“VeraDroid + 机型”。密码只保存加密后的结果。\n"
            + "PDF 按页码对得上；EPUB 能对到章，章里按百分比；TXT、MOBI 等只按百分比。两边差 1% 以上、另一边更新时会先问你要不要跳过去。", 14, false);
        n.setPadding(0, dp(14), 0, 0);
        body.addView(n);
    }

    private EditText field(LinearLayout g, String label, String value, boolean password) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(12), dp(8));
        box.addView(Ui.text(this, label, 15, false));
        EditText e = Ui.editText(this);
        e.setSingleLine(true);
        e.setText(value);
        e.setInputType(InputType.TYPE_CLASS_TEXT | (password ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_VARIATION_URI));
        box.addView(e, Blocks.match());
        Blocks.addRow(g, box);
        return e;
    }

    private void go(final boolean register) {
        if (busy) return;
        final String s = String.valueOf(server.getText()), u = String.valueOf(user.getText()), pw = String.valueOf(pass.getText());
        if (pw.length() == 0) { VeraToast.show(this, "请输入密码"); return; }
        busy = true;
        VeraToast.show(this, register ? "正在注册…" : "正在登录…");
        final Context app = getApplicationContext();
        new Thread(new Runnable() { @Override public void run() {
            String err;
            try { err = KoSync.login(app, s, u, pw, register); } catch (Throwable t) { err = "出错了"; }
            final String e = err;
            h.post(new Runnable() { @Override public void run() {
                busy = false;
                if (gone) return;
                if (e != null) { VeraToast.show(KoSyncActivity.this, e); return; }
                VeraToast.show(KoSyncActivity.this, register ? "注册好了，同步已打开" : "登录成功，同步已打开");
                render();
            } });
        } }, "kosync-login").start();
    }
}
