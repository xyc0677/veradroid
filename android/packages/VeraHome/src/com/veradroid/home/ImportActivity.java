package com.veradroid.home;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.util.List;

/**
 * “导入书”（批 A）：所有把书弄进书库的办法集中在一页。书库页顶上的“导入”按钮、文件页的“导入书”入口都到这里。
 *  传书网页（二维码）· 邮件传书 · OPDS 家庭书库 · 粘贴链接下载 · 云盘（WebDAV / FTP 账号）· 网盘怎么连（Alist 指引）·
 *  本机文件夹导入 · 下载队列 · 读完自动归档开关。A2：Calibre 无线连接、RSS 订阅。
 */
public class ImportActivity extends ImportBase {
    private final Runnable onQueue = new Runnable() { @Override public void run() { if (!isFinishing()) render(); } };

    static void open(Context c) {
        c.startActivity(new Intent(c, ImportActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        frame("导入书", null);
        action("下载队列", false, new View.OnClickListener() { @Override public void onClick(View v) { go(DlQueueActivity.class); } });
        action("添加云盘", true, new View.OnClickListener() { @Override public void onClick(View v) { pickTemplate(); } });
        finishFrame("Import books");
        render();
        final int tpl = getIntent().getIntExtra("tpl", -1);
        if (tpl >= 0) ui.post(new Runnable() { @Override public void run() { useTemplate(tpl); } });
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == 1 && res == RESULT_OK) ui.post(new Runnable() { @Override public void run() { useTemplate(1); } });
    }

    @Override protected void onResume() {
        super.onResume();
        Import.addListener(onQueue);
        render();
    }

    @Override protected void onPause() {
        Import.removeListener(onQueue);
        super.onPause();
    }

    private void go(Class<?> k) {
        startActivity(new Intent(this, k).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
        overridePendingTransition(0, 0);
    }

    private void render() {
        list.removeAllViews();
        DlQueue q = Import.queue(this);
        int act = q.active();
        status.setText(act > 0 ? L.f("正在下载 {0} 本，离开这页也会接着下", act) : L.t("下载的书都放进本机书库（Books），下完自动出现在书库里。"));

        section("无线传书");
        row("传书网页", "手机或电脑扫二维码，在网页里上传书、整个文件夹", null, click(TransferActivity.class), null);
        row("邮件传书", "把书作为附件发到这台 Kindle 的专属邮箱", null, click(InboxActivity.class), null);
        row("粘贴链接下载", "复制书的下载链接（直链、网盘公开直链）后点这里", null, new View.OnClickListener() {
            @Override public void onClick(View v) { pasteLink(); }
        }, null);

        section("书库服务器");
        row("OPDS 家庭书库", "Calibre 内容服务器、Kavita、Komga、安读", null, new View.OnClickListener() {
            @Override public void onClick(View v) { HomeLibraryActivity.open(ImportActivity.this); overridePendingTransition(0, 0); }
        }, null);
        // A2
        row("Calibre 无线连接", CalibreLinkActivity.Link.connected() ? "已连上 calibre，在电脑上“发送到设备”即可" : "calibre 里“启动无线设备连接”后，直接把书发到这台 Kindle", null, click(CalibreLinkActivity.class), null);
        row("RSS 订阅", "把订阅的博客、新闻每期打成一本 EPUB，放进书库“新闻”文件夹", null, click(RssActivity.class), null);

        section("云盘（WebDAV / FTP）");
        List<RemoteAccounts.Account> accs = Import.accounts(this).all();
        for (final RemoteAccounts.Account a : accs) {
            row(a.label(), RemoteAccounts.typeName(a.type) + " · " + a.url + (a.user.length() > 0 ? " · " + a.user : ""), null,
                new View.OnClickListener() { @Override public void onClick(View v) { RemoteBrowserActivity.open(ImportActivity.this, a.id); } },
                new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { accountMenu(a); return true; } });
        }
        row(accs.isEmpty() ? "添加云盘账号" : "再添加一个账号", "坚果云、群晖、Nextcloud、Alist / OpenList、路由器 FTP…" + (accs.isEmpty() ? "" : "（长按账号可修改、删除）"), null,
            new View.OnClickListener() { @Override public void onClick(View v) { pickTemplate(); } }, null);
        row("百度网盘、阿里云盘、夸克怎么连？", "用 Alist / OpenList 把网盘挂成 WebDAV，看图文步骤", null, new View.OnClickListener() {
            @Override public void onClick(View v) { startActivityForResult(new Intent(ImportActivity.this, AlistGuideActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION), 1); overridePendingTransition(0, 0); }
        }, null);

        section("本机");
        row("从本机文件夹导入", "把内部存储里某个文件夹的书复制进书库", null, new View.OnClickListener() {
            @Override public void onClick(View v) { RemoteBrowserActivity.open(ImportActivity.this, ImportSources.LOCAL); }
        }, null);
        final View sw = Ui.switchView(this, Lib.autoArchiveOn(this), new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { Lib.setAutoArchive(ImportActivity.this, on); }
        });
        row("读完的书移到“已读完”文件夹", "回到书库时，标为读完的书自动移到 Books/已读完（进度、笔记跟着走；Kindle 书库里的书不动）", sw, new View.OnClickListener() {
            @Override public void onClick(View v) { boolean on = !Lib.autoArchiveOn(ImportActivity.this); Lib.setAutoArchive(ImportActivity.this, on); Ui.setSwitch(sw, on); }
        }, null);
        row("下载队列", act > 0 ? L.f("{0} 本在下载或排队", act) : "看下载进度、重试失败的", null, click(DlQueueActivity.class), null);
    }

    private View.OnClickListener click(final Class<?> k) {
        return new View.OnClickListener() { @Override public void onClick(View v) { go(k); } };
    }

    // ------------------------------------------------------------------ 粘贴链接

    private void pasteLink() {
        String clip = "";
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData d = cm == null ? null : cm.getPrimaryClip();
            if (d != null && d.getItemCount() > 0 && d.getItemAt(0).getText() != null) clip = d.getItemAt(0).getText().toString();
        } catch (Throwable ignored) { }
        String found = ImportSources.findUrl(clip);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final EditText in = field(box, found != null ? "已从剪贴板读到链接（可以改）" : "下载链接（http:// 或 https://）", found != null ? found : "", false);
        new VeraDialog.Builder(this).title("粘贴链接下载")
            .message("要是公开的直链（点开就直接下载文件的那种）。网盘分享页一般要登录，下不了：用 Alist 挂成 WebDAV 更稳。")
            .view(box).negative("取消", null)
            .positive("下载", new Runnable() { @Override public void run() {
                String u = ImportSources.findUrl(in.getText().toString());
                if (u == null) { VeraToast.show(ImportActivity.this, "没找到 http:// 或 https:// 开头的链接"); return; }
                try { ImportSources.Url.check(u); } catch (Exception e) { VeraToast.show(ImportActivity.this, e.getMessage()); return; }
                String nm = ImportSources.nameFrom(null, u);
                Import.queue(ImportActivity.this).add(ImportSources.URL, u, nm, -1);
                VeraToast.show(ImportActivity.this, "已加入下载队列");
                go(DlQueueActivity.class);
            } }).show();
    }

    // ------------------------------------------------------------------ 账号

    private void pickTemplate() {
        final String[][] t = RemoteAccounts.TEMPLATES;
        String[] names = new String[t.length];
        for (int i = 0; i < t.length; i++) names[i] = t[i][0];
        new VeraDialog.Builder(this).title("添加哪种云盘？").items(names, new VeraDialog.OnPick() {
            @Override public void onPick(int w) { useTemplate(w); }
        }).negative("取消", null).show();
    }

    private void useTemplate(int w) {
        final String[][] t = RemoteAccounts.TEMPLATES;
        if (w < 0 || w >= t.length || isFinishing()) return;
        RemoteAccounts.Account a = new RemoteAccounts.Account();
        a.type = t[w][1]; a.url = t[w][2]; a.name = t[w][0].startsWith("飞牛") ? "我的 NAS" : t[w][0];
        editAccount(a, t[w][3]);
    }

    private void accountMenu(final RemoteAccounts.Account a) {
        new VeraDialog.Builder(this).title(a.label()).items(new String[] { "浏览", "修改", "删除账号" }, new VeraDialog.OnPick() {
            @Override public void onPick(int w) {
                if (w == 0) RemoteBrowserActivity.open(ImportActivity.this, a.id);
                else if (w == 1) editAccount(a.copy(), null);
                else new VeraDialog.Builder(ImportActivity.this).title("删除账号").message(L.f("删掉“{0}”？只删这台 Kindle 上存的地址和密码，云盘里的文件不受影响。", a.label()))
                    .negative("取消", null).positive("删除", new Runnable() { @Override public void run() {
                        try { Import.accounts(ImportActivity.this).delete(a.id); } catch (Exception e) { VeraToast.show(ImportActivity.this, e.getMessage()); }
                        render();
                    } }).show();
            }
        }).negative("取消", null).show();
    }

    private void editAccount(final RemoteAccounts.Account a, String hint) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final EditText name = field(box, "名字", a.name, false);
        final EditText url = field(box, RemoteAccounts.FTP.equals(a.type) ? "地址（ftp://IP:端口/起始目录）" : "WebDAV 地址", a.url, false);
        final EditText user = field(box, "用户名（没有就空着）", a.user, false);
        final EditText pass = field(box, "密码（加密存在这台 Kindle 上）", a.pass, true);
        final String[] enc = { a.enc };
        if (RemoteAccounts.FTP.equals(a.type)) {
            final android.widget.TextView et = Ui.text(this, "", 15, false);
            et.setPadding(0, dp(10), 0, dp(4));
            final String[] opts = { "auto", "utf-8", "gbk" };
            final String[] labels = { "文件名编码：自动", "文件名编码：UTF-8", "文件名编码：GBK（老路由器 / Windows）" };
            Runnable show = new Runnable() { @Override public void run() { for (int i = 0; i < 3; i++) if (opts[i].equals(enc[0])) et.setText(L.t(labels[i]) + "  ›"); } };
            show.run();
            final Runnable fshow = show;
            et.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                int cur = 0; for (int i = 0; i < 3; i++) if (opts[i].equals(enc[0])) cur = i;
                enc[0] = opts[(cur + 1) % 3]; fshow.run();
            } });
            box.addView(et);
        }
        String msg = hint != null ? hint : null;
        VeraDialog.Builder d = new VeraDialog.Builder(this).title(a.id.length() > 0 ? "修改账号" : "添加 " + RemoteAccounts.typeName(a.type) + " 账号");
        if (msg != null) d.message(msg);
        d.view(box).negative("取消", null).positive("保存并测试", new Runnable() { @Override public void run() {
            final RemoteAccounts.Account n = a.copy();
            n.name = name.getText().toString().trim();
            n.url = RemoteAccounts.normalizeUrl(a.type, url.getText().toString());
            n.user = user.getText().toString().trim();
            n.pass = pass.getText().toString();
            n.enc = enc[0];
            if (n.url.length() < 10) { VeraToast.show(ImportActivity.this, "地址不对"); return; }
            if (n.name.length() == 0) n.name = MiniHttp.hostOf(n.url.replaceFirst("(?i)^ftp", "http"));
            try { n.id = Import.accounts(ImportActivity.this).save(n); } catch (Exception e) { VeraToast.show(ImportActivity.this, e.getMessage()); return; }
            render();
            test(n);
        } }).show();
    }

    private void test(final RemoteAccounts.Account a) {
        status.setText(L.f("正在连接“{0}”…", a.label()));
        new Thread(new Runnable() { @Override public void run() {
            String err = null; int n = 0;
            RemoteFs fs = a.open();
            try { n = fs.list(a.start()).size(); } catch (Throwable t) { err = DlQueue.msg(t); } finally { fs.close(); }
            final String e = err; final int cnt = n;
            ui.post(new Runnable() { @Override public void run() {
                if (isFinishing()) return;
                if (e != null) {
                    status.setText(L.t("连接失败：") + L.t(e));
                    new VeraDialog.Builder(ImportActivity.this).title("连不上").message(L.t(e) + "\n\n" + L.t("账号已经存下，长按它可以修改。"))
                        .positive("知道了", null).show();
                } else {
                    status.setText(L.f("连上了：“{0}”里有 {1} 项", a.label(), cnt));
                    RemoteBrowserActivity.open(ImportActivity.this, a.id);
                }
            } });
        } }, "ImportTest").start();
    }
}
