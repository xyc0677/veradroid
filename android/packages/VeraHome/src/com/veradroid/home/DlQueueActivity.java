package com.veradroid.home;

import android.os.Bundle;
import android.view.View;

import java.io.File;
import java.util.List;

/**
 * 下载队列（批 A）：每本一行——等待 / 下载中（百分比、速度）/ 已完成（显示书里写的书名，点一下打开）/ 失败（原因，点一下重试）。
 * 进度每秒最多刷一次（DlQueue 限速 + Import.fire 合并），墨水屏不闪。
 */
public class DlQueueActivity extends ImportBase {
    private final Runnable onQueue = new Runnable() { @Override public void run() { if (!isFinishing()) render(); } };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        frame("下载队列", null);
        action("清除已完成", false, new View.OnClickListener() { @Override public void onClick(View v) { Import.queue(DlQueueActivity.this).clearFinished(); } });
        finishFrame("Download queue");
        render();
    }

    @Override protected void onResume() { super.onResume(); Import.addListener(onQueue); render(); }
    @Override protected void onPause() { Import.removeListener(onQueue); super.onPause(); }

    private void render() {
        list.removeAllViews();
        DlQueue q = Import.queue(this);
        List<DlQueue.Task> ts = q.snapshot();
        int act = 0, done = 0, fail = 0;
        for (DlQueue.Task t : ts) { if (t.state == DlQueue.DONE) done++; else if (t.state == DlQueue.FAIL) fail++; else act++; }
        status.setText(ts.isEmpty() ? L.t("队列是空的。在云盘、本机文件夹里点一本书，或者粘贴链接，就会加到这里。")
            : L.f("下载中 / 排队 {0}，已完成 {1}，失败 {2}。离开这页也会接着下。", act, done, fail));
        for (int i = ts.size() - 1; i >= 0; i--) {   // 新加的在上面
            final DlQueue.Task t = ts.get(i);
            String title, sub;
            View.OnClickListener click = null;
            if (t.state == DlQueue.DONE) {
                title = t.title.length() > 0 ? "《" + t.title + "》" : t.name;
                sub = L.t("已放进书库") + "  ·  " + new File(t.out).getName() + "  ·  " + Import.size(t.size);
                click = new View.OnClickListener() { @Override public void onClick(View v) { openBook(t); } };
            } else if (t.state == DlQueue.FAIL) {
                title = t.name;
                sub = L.t("失败：") + L.t(t.err) + "  ·  " + L.t("点一下重试");
                click = new View.OnClickListener() { @Override public void onClick(View v) { Import.queue(DlQueueActivity.this).retry(t.id); } };
            } else if (t.state == DlQueue.RUN) {
                title = t.name;
                String pct = t.size > 0 ? (t.done * 100 / t.size) + "%" : Import.size(t.done);
                sub = L.t("下载中") + "  " + pct + (t.size > 0 ? "  ·  " + Import.size(t.done) + " / " + Import.size(t.size) : "")
                    + (t.bps > 0 ? "  ·  " + Import.size(t.bps) + "/s" : "") + (t.err.length() > 0 ? "  ·  " + L.f("第 {0} 次重试（{1}）", t.tries, L.t(t.err)) : "");
            } else {
                title = t.name;
                sub = L.t("等待中") + (t.size > 0 ? "  ·  " + Import.size(t.size) : "");
            }
            row(title, sub, null, click, new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { taskMenu(t); return true; } });
        }
        if (!ts.isEmpty()) para("长按一行：取消下载 / 从列表里去掉。");
    }

    private void openBook(DlQueue.Task t) {
        File f = new File(t.out);
        if (!f.isFile()) { VeraToast.show(this, "文件已经不在了（被移动或删除）"); return; }
        Lib.Book b = null;
        for (Lib.Book x : Lib.all()) if (x.path.equals(f.getAbsolutePath())) b = x;
        if (b == null || !b.builtin()) { VeraToast.show(this, "已在书库里，回书库打开"); return; }
        Lib.openBuiltin(this, b);
    }

    private void taskMenu(final DlQueue.Task t) {
        String act = t.state == DlQueue.DONE ? "从列表里去掉（书留在书库里）" : "取消下载";
        new VeraDialog.Builder(this).title(t.name).items(new String[] { act }, new VeraDialog.OnPick() {
            @Override public void onPick(int w) { Import.queue(DlQueueActivity.this).remove(t.id); }
        }).negative("关闭", null).show();
    }
}
