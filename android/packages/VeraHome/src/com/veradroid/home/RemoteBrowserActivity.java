package com.veradroid.home;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * 远程浏览（批 A）：云盘账号（WebDAV / FTP）或本机文件夹。点文件夹进去，点书加进下载队列，长按文件夹 = 把里面的书都加进队列。
 * 下载在 DlQueue 的后台线程里，离开这页照样下；底部“下载队列”看进度。
 */
public class RemoteBrowserActivity extends ImportBase {
    private String src;
    private String rootPath = "/", path = "/";
    private RemoteFs fs;
    private RemoteAccounts.Account account;
    private List<RemoteFs.Entry> entries = new ArrayList<RemoteFs.Entry>();
    private volatile boolean loading;
    private TextView queueBtn;
    private final Runnable onQueue = new Runnable() { @Override public void run() { if (!isFinishing()) queueLabel(); } };

    static void open(Context c, String src) {
        c.startActivity(new Intent(c, RemoteBrowserActivity.class).putExtra("src", src).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        src = getIntent().getStringExtra("src");
        if (src == null) src = ImportSources.LOCAL;
        String title;
        if (ImportSources.LOCAL.equals(src)) {
            fs = new ImportSources.Local(new java.io.File(Import.LOCAL_ROOT));
            title = "本机文件夹";
        } else {
            account = Import.accounts(this).get(src);
            if (account == null) { VeraToast.show(this, "这个账号已经删了"); finish(); return; }
            fs = account.open();
            rootPath = account.start();
            title = account.label();
        }
        path = rootPath;
        frame(title, new View.OnClickListener() { @Override public void onClick(View v) { up(); } });
        queueBtn = (TextView) action("下载队列", false, new View.OnClickListener() { @Override public void onClick(View v) {
            startActivity(new Intent(RemoteBrowserActivity.this, DlQueueActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
            overridePendingTransition(0, 0);
        } });
        action("本页的书全下", true, new View.OnClickListener() { @Override public void onClick(View v) { allHere(); } });
        finishFrame(ImportSources.LOCAL.equals(src) ? "Import from a folder" : "Cloud / " + RemoteAccounts.typeName(account.type));
        load();
    }

    @Override protected void onResume() { super.onResume(); Import.addListener(onQueue); queueLabel(); }
    @Override protected void onPause() { Import.removeListener(onQueue); super.onPause(); }

    @Override protected void onDestroy() {
        final RemoteFs f = fs;
        if (f != null) new Thread(new Runnable() { @Override public void run() { f.close(); } }, "RemoteClose").start();
        super.onDestroy();
    }

    @Override public void onBackPressed() { up(); }

    private void up() {
        if (loading) return;
        if (path.equals(rootPath) || path.equals("/")) { finish(); return; }
        path = RemoteFs.Paths.parent(path);
        load();
    }

    private void queueLabel() {
        if (queueBtn == null) return;
        int n = Import.queue(this).active();
        queueBtn.setText(n > 0 ? L.f("下载队列（{0}）", n) : L.t("下载队列"));
    }

    private void load() {
        if (loading) return;
        loading = true;
        status.setText(L.t("正在读取…") + "  " + path);
        final String p = path;
        new Thread(new Runnable() { @Override public void run() {
            List<RemoteFs.Entry> got = null; String err = null;
            try { got = fs.list(p); } catch (Throwable t) { err = DlQueue.msg(t); }
            final List<RemoteFs.Entry> g = got; final String e = err;
            ui.post(new Runnable() { @Override public void run() {
                loading = false;
                if (isFinishing()) return;
                if (e != null) {
                    status.setText(L.t("读不出来：") + L.t(e));
                    list.removeAllViews();
                    row("再试一次", p, null, new View.OnClickListener() { @Override public void onClick(View v) { load(); } }, null);
                    return;
                }
                entries = g;
                render();
            } });
        } }, "RemoteList").start();
    }

    private void render() {
        list.removeAllViews();
        int dirs = 0, books = 0;
        for (RemoteFs.Entry e : entries) { if (e.dir) dirs++; else if (Lib.isBook(e.name)) books++; }
        status.setText((path.equals("/") ? "/" : path) + "   " + L.f("{0} 个文件夹，{1} 本书", dirs, books));
        if (!path.equals(rootPath) && !path.equals("/")) {
            row("‹ 上一级", RemoteFs.Paths.parent(path), null, new View.OnClickListener() { @Override public void onClick(View v) { up(); } }, null);
        }
        if (entries.isEmpty()) { para("这个文件夹是空的。"); return; }
        final SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd", L.locale());
        for (final RemoteFs.Entry e : entries) {
            if (e.dir) {
                row(e.name + "  ›", "文件夹（长按：把里面的书都下载）", null,
                    new View.OnClickListener() { @Override public void onClick(View v) { path = e.path; load(); } },
                    new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { folderMenu(e); return true; } });
            } else {
                boolean book = Lib.isBook(e.name);
                String sub = Import.size(e.size) + (e.mtime > 0 ? "  ·  " + df.format(new Date(e.mtime)) : "") + (book ? "" : "  ·  " + L.t("不是书库认识的格式"));
                row(e.name, sub, null, new View.OnClickListener() { @Override public void onClick(View v) { fileTap(e); } }, null);
            }
        }
    }

    private void fileTap(final RemoteFs.Entry e) {
        if (!Import.downloadable(e.name)) { VeraToast.show(this, "安装包和脚本不从这里下载"); return; }
        if (!Lib.isBook(e.name)) {
            new VeraDialog.Builder(this).title(e.name).message("书库不认识这种格式，下载后在“文件”里能看到。还是下载？")
                .negative("取消", null).positive("下载", new Runnable() { @Override public void run() { enqueue(e); toastAdded(1); } }).show();
            return;
        }
        enqueue(e);
        toastAdded(1);
    }

    private void enqueue(RemoteFs.Entry e) { Import.queue(this).add(src, e.path, e.name, e.size); }

    private void toastAdded(int n) {
        VeraToast.show(this, n == 1 ? L.t("已加入下载队列") : L.f("已把 {0} 本加入下载队列", n));
        queueLabel();
    }

    private void allHere() {
        int n = 0;
        for (RemoteFs.Entry e : entries) if (!e.dir && Lib.isBook(e.name)) { enqueue(e); n++; }
        if (n == 0) VeraToast.show(this, "这一页没有书"); else toastAdded(n);
    }

    private void folderMenu(final RemoteFs.Entry d) {
        new VeraDialog.Builder(this).title(d.name).items(new String[] { "打开", "下载里面的书（不含子文件夹）" }, new VeraDialog.OnPick() {
            @Override public void onPick(int w) {
                if (w == 0) { path = d.path; load(); return; }
                status.setText(L.t("正在读取…") + "  " + d.path);
                new Thread(new Runnable() { @Override public void run() {
                    int n = 0; String err = null;
                    try { for (RemoteFs.Entry e : fs.list(d.path)) if (!e.dir && Lib.isBook(e.name)) { enqueue(e); n++; } }
                    catch (Throwable t) { err = DlQueue.msg(t); }
                    final int cnt = n; final String er = err;
                    ui.post(new Runnable() { @Override public void run() {
                        if (isFinishing()) return;
                        if (er != null) VeraToast.show(RemoteBrowserActivity.this, er);
                        else if (cnt == 0) VeraToast.show(RemoteBrowserActivity.this, "这个文件夹里没有书");
                        else toastAdded(cnt);
                        render();
                    } });
                } }, "RemoteFolder").start();
            }
        }).negative("取消", null).show();
    }
}
