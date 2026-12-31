// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/**
 * 邮件传书：显示本机的收件地址（d-设备ID 永久地址 + 可选的易记别名），复制 / 二维码，
 * 白名单开关，收件记录（来源、状态、接收 / 拒收 / 重试），并把待收文件拉到 Books/。
 * 服务器没有 2.0 接口时（老服务器）只显示永久地址和同步，和以前一样。
 */
public class InboxActivity extends Activity {
    static final String MAIL_DOMAIN = "k.wenjin.jp";
    static final String BIND_REASON = "邮件传书要先绑定 VeraDroid 账号：收到的书按账号保管和确认，别人拿到地址也冒用不了。同一账号可以绑定多台设备。";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView addr, addrSub, status;
    private LinearLayout list, tools;
    private View syncBtn, wlSwitch;
    private volatile boolean syncing;
    private String permanent, alias = "";
    private boolean v2, whitelist, receiving;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        permanent = "d-" + Update.deviceId(this).toLowerCase(java.util.Locale.US) + "@" + MAIL_DOMAIN;   // 收件只走子域 k.wenjin.jp（wenjin.jp 本身是别的邮箱）

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(16), dp(8), dp(16), dp(8));
        setContentView(page);

        TextView title = Ui.text(this, "邮箱收件", 30, true);
        title.setPadding(0, dp(8), 0, dp(4));
        page.addView(title);

        addr = Ui.text(this, permanent, 14, false);
        addr.setTextColor(Color.BLACK);
        addr.setPadding(0, 0, 0, dp(2));
        page.addView(addr);
        addrSub = Ui.text(this, "", 13, false);
        addrSub.setPadding(0, 0, 0, dp(6));
        addrSub.setVisibility(View.GONE);
        page.addView(addrSub);

        // 复制 / 二维码 / 易记地址
        tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.addView(Ui.button(this, "复制地址", 15, false, new View.OnClickListener() {
            @Override public void onClick(View v) { copy(shown()); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        tools.addView(Ui.button(this, "二维码", 15, false, new View.OnClickListener() {
            @Override public void onClick(View v) { qr(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        tools.addView(Ui.button(this, "易记地址…", 15, false, new View.OnClickListener() {
            @Override public void onClick(View v) { aliasDialog(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(tools);

        // 白名单开关（服务器支持 2.0 才显示）
        LinearLayout wl = new LinearLayout(this);
        wl.setOrientation(LinearLayout.HORIZONTAL);
        wl.setGravity(Gravity.CENTER_VERTICAL);
        wl.setPadding(0, dp(8), 0, dp(4));
        TextView wlText = Ui.text(this, "只收信任发件人的邮件（关着时，陌生人发来的书要你点“接收”）", 14, false);
        wl.addView(wlText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        wlSwitch = Ui.switchView(this, false, new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { setWhitelist(on); }
        });
        wl.addView(wlSwitch);
        wl.setVisibility(View.GONE);
        wl.setTag("wl");
        page.addView(wl);

        status = Ui.text(this, "正在检查邮箱…", 15, false);
        status.setPadding(0, dp(4), 0, dp(6));
        page.addView(status);

        PageScrollView sv = new PageScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(6), 0, dp(2));
        actions.addView(Ui.button(this, "返回", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        actions.addView(Ui.button(this, "发件人名单", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { sendersDialog(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        syncBtn = Ui.button(this, "同步", 16, true, new View.OnClickListener() {
            @Override public void onClick(View v) { sync(); }
        });
        actions.addView(syncBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(actions);
        Blocks.restyle(this, page, title, actions, "Inbox / mail to Kindle");
        if (Blocks.on(this)) {   // 第十七轮：邮箱地址是这页唯一要记的东西——小标签 + 宋体大字，状态放下面一行小字
            int at = page.indexOfChild(addr);
            TextView lab = Ui.text(this, "把书发到", 13, false);
            Blocks.label(lab);
            lab.setPadding(0, dp(16), 0, dp(4));
            page.addView(lab, at);
            Fonts.title(addr);
            addr.setTextSize(Ui.textSp(24) * Ui.uiScale(this));
            addr.setTextIsSelectable(true);
            addr.setPadding(0, 0, 0, dp(4));
            status.setTextSize(Ui.textSp(14) * Ui.uiScale(this));
            int si = page.indexOfChild(status);
            page.addView(Blocks.hair(this), si);
            status.setPadding(0, dp(12), 0, dp(6));
        } else {   // 第二十轮：经典风格也让地址好认——一行“把书发到”，地址放大、可以选中复制（以前 14 号小字夹在标题下面）
            TextView lab = Ui.text(this, "把书发到", 14, false);
            lab.setPadding(0, dp(12), 0, dp(2));
            page.addView(lab, page.indexOfChild(addr));
            addr.setTextSize(Ui.textSp(20) * Ui.uiScale(this));
            addr.setTextIsSelectable(true);
            addr.setPadding(0, 0, 0, dp(4));
        }

        if (!bound()) { showUnbound(); return; }
        sync();
    }

    private boolean bound() { String t = Token.get(this); return t != null && t.length() > 0; }

    /** 没绑定账号：不显示地址、不去服务器取，直接请用户先绑定；绑定成功后重开这一页 */
    private void showUnbound() {
        addr.setText(L.t("绑定账号后才有收件地址"));
        tools.setVisibility(View.GONE);
        addrSub.setVisibility(View.GONE);
        status.setText(L.t(BIND_REASON));
        if (syncBtn instanceof TextView) ((TextView) syncBtn).setText(L.t("绑定账号"));
        BindGate.ensureBound(this, L.t("邮件传书"), L.t(BIND_REASON), new Runnable() { @Override public void run() { recreate(); } });
    }

    /** 给别人的地址：有易记别名就用别名，否则用永久地址 */
    private String shown() { return alias.length() > 0 ? alias : permanent; }

    private void showAddr() {
        addr.setText(shown());
        if (alias.length() > 0) {
            addrSub.setText(L.t("永久地址（不会变，别名停用后也照收）：") + permanent);
            addrSub.setVisibility(View.VISIBLE);
        } else if (v2) {
            addrSub.setText(L.t("可以设一个好记的地址，比如 xiaoming@k.wenjin.jp。在 Z-Library 等网站的“发送到邮箱 / Kindle”里填这个地址。"));
            addrSub.setVisibility(View.VISIBLE);
        } else {
            addrSub.setVisibility(View.GONE);
        }
    }

    private void copy(String s) {
        try {
            ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("VeraDroid", s));
            say("已复制：" + s);
        } catch (Exception e) {
            say("复制失败");
        }
    }

    /** 二维码内容就是地址本身：手机扫出来是一行文字，可以直接复制，粘贴到 Z-Library 等网站的设置里 */
    private void qr() {
        String s = shown();
        Bitmap bm = QrGen.make(s, dp(220));
        if (bm == null) { say("地址太长，生成不了二维码"); return; }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView t = Ui.text(this, "用手机扫码，扫出来的文字就是收件地址，复制后填到网站的“发送到邮箱 / Kindle”设置里", 15, false);
        t.setPadding(0, dp(4), 0, dp(8));
        box.addView(t);
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(bm);
        box.addView(iv, new LinearLayout.LayoutParams(dp(220), dp(220)));
        TextView a = Ui.text(this, s, 16, true);
        a.setGravity(Gravity.CENTER);
        a.setPadding(0, dp(8), 0, 0);
        box.addView(a);
        new VeraDialog.Builder(this).title("收件地址").view(box).positive("知道了", null).show();
    }

    private void aliasDialog() {
        if (!v2) { say("服务器还不支持易记地址，先用上面的永久地址"); return; }
        final EditText in = Ui.editText(this);
        in.setSingleLine(true);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        in.setTextSize(20);
        in.setPadding(dp(12), dp(10), dp(12), dp(10));
        String cur = alias.length() > 0 ? alias.substring(0, alias.indexOf('@')) : "";
        in.setText(cur);
        VeraDialog.Builder b = new VeraDialog.Builder(this).title("易记地址")
            .message("只填 @ 前面的部分：4–32 位小写字母、数字或 . _ -，比如 xiaoming 或 xiaoming.k。改名后旧名字 30 天内不会给别人；d- 开头的永久地址一直有效。")
            .view(in).negative("取消", null)
            .positive("保存", new Runnable() { @Override public void run() {
                String v = in.getText().toString().trim().toLowerCase(java.util.Locale.US);
                int at = v.indexOf('@');
                if (at >= 0) v = v.substring(0, at);
                if (v.length() == 0) { say("没填名字"); return; }
                saveAlias(v);
            } });
        if (alias.length() > 0) {
            b.message("现在是 " + alias + "。改成别的名字直接保存；想停用，把名字清空后点“停用”。")
             .negative("停用", new Runnable() { @Override public void run() {
                 new VeraDialog.Builder(InboxActivity.this).title("停用易记地址？")
                     .message("停用后发到 " + alias + " 的邮件会被退回；永久地址 " + permanent + " 不受影响。")
                     .negative("取消", null)
                     .positive("停用", new Runnable() { @Override public void run() { saveAlias(""); } }).show();
             } });
        }
        b.show();
    }

    private void saveAlias(final String v) {
        bg(new Job() {
            JSONObject r;
            @Override public void run() throws Exception { r = MailApi.alias(InboxActivity.this, v); }
            @Override public void done() {
                alias = r.optString("alias", "");
                showAddr();
                say(alias.length() > 0 ? "以后发到 " + alias + " 就行" : "已停用易记地址");
            }
        });
    }

    private void setWhitelist(final boolean on) {
        bg(new Job() {
            @Override public void run() throws Exception { MailApi.whitelist(InboxActivity.this, on); }
            @Override public void done() {
                whitelist = on;
                say(on ? "只收信任名单里的发件人；陌生人的邮件会被退回" : "陌生人发来的书会先放在下面，等你点接收");
            }
            @Override public void fail(String e) { Ui.setSwitch(wlSwitch, whitelist); super.fail(e); }
        });
    }

    private void sendersDialog() {
        if (!v2) { say("服务器还不支持发件人名单"); return; }
        bg(new Job() {
            JSONArray items;
            @Override public void run() throws Exception { items = MailApi.senders(InboxActivity.this).optJSONArray("items"); }
            @Override public void done() {
                if (items == null || items.length() == 0) { say("名单是空的：在收件记录里点“接收 / 拒收”会自动加进来"); return; }
                final String[] who = new String[items.length()];
                String[] labels = new String[items.length()];
                for (int i = 0; i < items.length(); i++) {
                    JSONObject o = items.optJSONObject(i);
                    who[i] = o.optString("sender");
                    labels[i] = ("block".equals(o.optString("state")) ? "拦截  " : "信任  ") + who[i];
                }
                new VeraDialog.Builder(InboxActivity.this).title("发件人名单（点一项移出名单）").items(labels, new VeraDialog.OnPick() {
                    @Override public void onPick(final int i) {
                        bg(new Job() {
                            @Override public void run() throws Exception { MailApi.removeSender(InboxActivity.this, who[i]); }
                            @Override public void done() { say("已移出：" + who[i]); }
                        });
                    }
                }).negative("关闭", null).show();
            }
        });
    }

    private void sync() {
        if (!bound()) { showUnbound(); return; }
        if (syncing) return;
        syncing = true;
        if (syncBtn != null) syncBtn.setEnabled(false);
        status.setText(L.t("正在同步到 Books…"));
        new Thread(new Runnable() {
            @Override public void run() {
                JSONObject info = null, log = null;
                String infoErr = null;
                try { info = MailApi.info(InboxActivity.this); } catch (Exception e) { infoErr = MailApi.missing(e) ? null : e.getMessage(); }
                final int[] got = new int[1];
                final String[] err = new String[1];
                InboxSync.sync(InboxActivity.this, new InboxSync.Result() {
                    @Override public void done(int count, String error) { got[0] = count; err[0] = error; }
                });
                if (got[0] > 0) try { Lib.scan(InboxActivity.this, 0); } catch (Throwable ignored) { }
                if (info != null) try { log = MailApi.log(InboxActivity.this); } catch (Exception ignored) { }
                final JSONObject fi = info, fl = log;
                final String fie = infoErr;
                ui.post(new Runnable() { @Override public void run() {
                    syncing = false;
                    if (isFinishing()) return;
                    if (syncBtn != null) syncBtn.setEnabled(true);
                    applyInfo(fi);
                    renderLog(fl);
                    if (err[0] != null) { status.setText(L.t("同步失败")); say(err[0]); return; }
                    String s = got[0] > 0 ? "已收 " + got[0] + " 个文件到 Books" : "没有待收文件";
                    if (fi != null && fi.optInt("pending", 0) > 0) s += "；" + fi.optInt("pending") + " 个等你确认";
                    if (fi != null && !fi.optBoolean("pro", true)) s = "邮箱收件是 Pro 功能，开通后发到上面的地址就能收";
                    if (fie != null && fi == null) s += "（" + fie + "）";
                    status.setText(L.t(s));
                    if (got[0] > 0) VeraToast.show(InboxActivity.this, "已放到书架");
                }});
            }
        }, "InboxUI").start();
    }

    private void applyInfo(JSONObject info) {
        v2 = info != null;
        receiving = info != null && info.optBoolean("receiving", false);
        if (info != null) {
            String p = info.optString("permanent", "");
            if (p.length() > 0) permanent = p;
            alias = info.optString("alias", "");
            whitelist = info.optBoolean("whitelist", false);
            Ui.setSwitch(wlSwitch, whitelist);
        }
        View wl = ((View) status.getParent()).findViewWithTag("wl");
        if (wl != null) wl.setVisibility(v2 ? View.VISIBLE : View.GONE);
        showAddr();
    }

    private void renderLog(JSONObject log) {
        list.removeAllViews();
        JSONArray items = log == null ? null : log.optJSONArray("items");
        if (!receiving) {
            // 服务器收件入口还没开通：明说，免得用户把书发到这个地址却一直收不到
            TextView n = Ui.text(this, "邮件收件服务还在开通中，现在发到上面地址的书还收不到。开通后会在更新日志里说明；在这之前请用传书网页、云盘或链接导入。", 14, true);
            n.setPadding(0, dp(8), 0, dp(8));
            list.addView(n);
        }
        if (items == null || items.length() == 0) {
            if (v2) {
                TextView t = Ui.text(this, "还没有收件记录。支持 EPUB、MOBI、AZW3、PDF、TXT、FB2、DOCX、ZIP 等书籍文件，每个不超过 80 MB；只有下载链接的邮件会记在这里，可以复制链接用浏览器下载。", 14, false);
                t.setPadding(0, dp(8), 0, 0);
                list.addView(t);
            }
            return;
        }
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o != null) list.addView(row(o));
        }
    }

    private View row(final JSONObject o) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, dp(8), 0, dp(8));
        final String st = o.optString("status");
        String name = o.optString("filename", "");
        // 已放进书架的：显示书里写的书名（R24 BookMeta），文件被删了就用文件名
        File f = InboxSync.localFile(this, o.optInt("inbox_id", 0));
        if ("delivered".equals(st) && f != null && f.isFile()) name = InboxSync.title(f);
        if (name.length() == 0) {
            if ("link".equals(o.optString("kind"))) name = "下载链接";
            else name = o.optString("subject", "").length() > 0 ? o.optString("subject") : "（没有附件）";
        }
        TextView t = Ui.text(this, name, 16, true);
        r.addView(t);
        String from = o.optString("sender", "");
        String when = o.optString("created_at", "");
        if (when.length() >= 16) when = when.substring(5, 10) + " " + when.substring(11, 16);
        String line = (from.length() > 0 ? "来自 " + from + " · " : "") + o.optString("status_text", st) + (when.length() > 0 ? " · " + when + " UTC" : "");
        TextView m = Ui.text(this, line, 13, false);
        r.addView(m);
        String reason = o.optString("reason", "");
        if (reason.length() > 0 && !"pending".equals(st)) r.addView(Ui.text(this, reason, 13, false));
        final String url = o.optString("url", "");
        if (url.length() > 0) {
            TextView u = Ui.text(this, url.length() > 90 ? url.substring(0, 90) + "…" : url, 12, false);
            r.addView(u);
        }
        LinearLayout acts = new LinearLayout(this);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        final int id = o.optInt("id");
        if (o.optBoolean("can_decide")) {
            acts.addView(Ui.button(this, "接收", 15, true, new View.OnClickListener() {
                @Override public void onClick(View v) { decide(id, true); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            acts.addView(Ui.button(this, "拒收", 15, false, new View.OnClickListener() {
                @Override public void onClick(View v) { decide(id, false); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        if (o.optBoolean("can_retry")) {
            acts.addView(Ui.button(this, "重试", 15, false, new View.OnClickListener() {
                @Override public void onClick(View v) { retry(id); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        if (url.length() > 0) {
            acts.addView(Ui.button(this, "复制链接", 15, false, new View.OnClickListener() {
                @Override public void onClick(View v) { copy(url); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        if (acts.getChildCount() > 0) { acts.setPadding(0, dp(4), 0, 0); r.addView(acts); }
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(r);
        wrap.addView(Ui.rule(this, Math.max(1, dp(1) / 2), 0xFFBBBBBB));
        return wrap;
    }

    private void decide(final int id, final boolean accept) {
        new VeraDialog.Builder(this).title(accept ? "接收这封邮件的书？" : "拒收？")
            .message(accept ? "收下后放进书架，并把这个发件人加入信任名单，以后它发来的书直接收。"
                            : "删掉这个文件，并把这个发件人加入拦截名单，以后它的邮件直接退回。")
            .negative("取消", null)
            .positive(accept ? "接收" : "拒收", new Runnable() { @Override public void run() {
                bg(new Job() {
                    @Override public void run() throws Exception {
                        if (accept) MailApi.accept(InboxActivity.this, id, true); else MailApi.reject(InboxActivity.this, id, true);
                    }
                    @Override public void done() { sync(); }
                });
            } }).show();
    }

    private void retry(final int id) {
        bg(new Job() {
            @Override public void run() throws Exception { MailApi.retry(InboxActivity.this, id); }
            @Override public void done() {
                say("服务器正在重新下载，稍后点“同步”");
                ui.postDelayed(new Runnable() { @Override public void run() { if (!isFinishing()) sync(); } }, 8000);
            }
        });
    }

    /** 后台跑一个网络操作，回主线程收尾 */
    private abstract class Job {
        abstract void run() throws Exception;
        void done() { }
        void fail(String e) { say(e == null ? "操作失败" : e); }
    }

    private void bg(final Job j) {
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null;
                try { j.run(); } catch (Exception e) { err = MailApi.missing(e) ? "服务器还不支持这个功能" : e.getMessage(); if (err == null) err = "网络错误"; }
                final String fe = err;
                ui.post(new Runnable() { @Override public void run() {
                    if (isFinishing()) return;
                    if (fe != null) j.fail(fe); else j.done();
                }});
            }
        }, "InboxOp").start();
    }

    private void say(String s) { VeraToast.show(this, s); }
    private int dp(int v) { return Ui.dp(this, v); }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        StatusBarService.suppress(this, false);
        super.onDestroy();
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
}
