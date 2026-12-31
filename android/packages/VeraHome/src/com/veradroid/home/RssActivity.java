package com.veradroid.home;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * “RSS 订阅”页（批 A2，对标 KOReader newsdownloader）：订阅源增删改、OPML 导入导出、立即抓取、定时（默认关）、保留期数、图片开关。
 * 每个源有新文章就打成一本 EPUB 放进书库“新闻”文件夹（Books/新闻/源名/）。抓取在 {@link RssJob}，解析和打包在 {@link Rss}。
 */
public class RssActivity extends ImportBase {
    private static volatile RssActivity front;
    private static final Handler UI = new Handler(Looper.getMainLooper());

    static void open(Context c) {
        c.startActivity(new Intent(c, RssActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    static void changed() {
        UI.post(new Runnable() { @Override public void run() { RssActivity a = front; if (a != null && !a.isFinishing()) a.render(); } });
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        frame("RSS 订阅", null);
        action("添加订阅", false, new View.OnClickListener() { @Override public void onClick(View v) { edit(null); } });
        action("立即抓取", true, new View.OnClickListener() { @Override public void onClick(View v) { fetch(null); } });
        finishFrame("RSS feeds");
        render();
    }

    @Override protected void onResume() { super.onResume(); front = this; render(); }
    @Override protected void onPause() { if (front == this) front = null; super.onPause(); }

    private Rss.Store st() { return RssJob.store(this); }

    private static String when(long t) {
        if (t <= 0) return "";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(t));
    }

    void render() {
        list.removeAllViews();
        final Rss.Store st = st();
        String s;
        if (RssJob.running != null) s = RssJob.progress.length() > 0 ? RssJob.progress : L.t("正在抓取…");
        else {
            List<Rss.Result> rs = RssJob.lastResults;
            if (rs == null) s = L.t("每个源有新文章就打成一本 EPUB，放进书库的“新闻”文件夹。");
            else {
                int n = 0, bad = 0;
                for (Rss.Result r : rs) { if (r.file != null) n++; if (r.error.length() > 0) bad++; }
                s = L.f("抓完了：{0} 个源有新文章", n) + (bad > 0 ? L.f("，{0} 个失败（见下面）", bad) : "");
            }
        }
        status.setText(s);

        section(L.f("订阅源（{0}）", st.subs.size()));
        if (st.subs.isEmpty()) para("还没有订阅。点“添加订阅”填 RSS / Atom 地址，或者从 OPML 文件导入。");
        for (final Rss.Sub sub : st.snapshot()) {
            StringBuilder sb = new StringBuilder(sub.url);
            if (!sub.enabled) sb.append(" · ").append(L.t("已停用"));
            if (sub.fullText) sb.append(" · ").append(L.t("抓全文"));
            if (sub.lastError.length() > 0) sb.append("\n").append(L.t("上次失败：")).append(L.t(sub.lastError)).append(" ").append(when(sub.lastFetch));
            else if (sub.lastOk > 0) sb.append("\n").append(L.t("上次成功：")).append(when(sub.lastOk));
            row(sub.label(), sb.toString(), null, new View.OnClickListener() { @Override public void onClick(View v) { menu(sub); } },
                new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { menu(sub); return true; } });
        }

        section("设置");
        final String[] modes = { "关", "每天一次（有网时）", "只在充电时（大约每天一次）" };
        row("定时抓取", L.t(modes[st.settings.schedule]), null, new View.OnClickListener() { @Override public void onClick(View v) {
            new VeraDialog.Builder(RssActivity.this).title("定时抓取").items(modes, new VeraDialog.OnPick() { @Override public void onPick(int w) {
                st.settings.schedule = w; save(); RssJob.schedule(RssActivity.this); render();
            } }).selected(st.settings.schedule).negative("取消", null).show();
        } }, null);
        final int[] keeps = { 3, 5, 7, 14, 30 };
        row("每个源保留最近几期", L.f("{0} 期，更早的自动删除", st.settings.keep), null, new View.OnClickListener() { @Override public void onClick(View v) {
            String[] n = new String[keeps.length];
            int sel = -1;
            for (int i = 0; i < keeps.length; i++) { n[i] = L.f("{0} 期", keeps[i]); if (keeps[i] == st.settings.keep) sel = i; }
            new VeraDialog.Builder(RssActivity.this).title("保留最近几期").items(n, new VeraDialog.OnPick() { @Override public void onPick(int w) {
                st.settings.keep = keeps[w]; save(); render();
            } }).selected(sel).negative("取消", null).show();
        } }, null);
        final View sw = Ui.switchView(this, st.settings.images, new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { st.settings.images = on; save(); }
        });
        row("下载文章里的图片", "转成灰度、压缩到屏幕宽度；关掉更快更省空间", sw, new View.OnClickListener() { @Override public void onClick(View v) {
            st.settings.images = !st.settings.images; save(); Ui.setSwitch(sw, st.settings.images);
        } }, null);
        row("从 OPML 文件导入", "把 .opml 文件放进 Download 或 Books 文件夹（传书网页可以上传）", null, new View.OnClickListener() { @Override public void onClick(View v) { importOpml(); } }, null);
        row("导出为 OPML", "存到 Download/veradroid-rss.opml，可导入别的阅读器", null, new View.OnClickListener() { @Override public void onClick(View v) { exportOpml(); } }, null);
        row("抓取记录", "看最近哪些源、图片、网页没抓到", null, new View.OnClickListener() { @Override public void onClick(View v) { showLog(); } }, null);
    }

    private void save() { try { st().save(); } catch (Exception e) { VeraToast.show(this, e.getMessage()); } }

    private void fetch(final String only) {
        if (RssJob.running != null) { VeraToast.show(this, "正在抓取，稍等"); return; }
        if (st().subs.isEmpty()) { edit(null); return; }
        status.setText(L.t("正在抓取…"));
        new Thread(new Runnable() { @Override public void run() {
            final List<Rss.Result> rs = RssJob.runNow(RssActivity.this, only);
            UI.post(new Runnable() { @Override public void run() {
                if (isFinishing() || rs == null) return;
                render();
                int n = 0;
                for (Rss.Result r : rs) if (r.file != null) n++;
                VeraToast.show(RssActivity.this, n > 0 ? L.f("{0} 本新闻已放进书库“新闻”文件夹", n) : L.t("没有新文章"));
            } });
        } }, "RssFetch").start();
    }

    private void menu(final Rss.Sub s) {
        String[] it = { "现在抓这个", "修改", s.enabled ? "停用（定时和“立即抓取”跳过它）" : "启用", "删除" };
        new VeraDialog.Builder(this).title(s.label()).items(it, new VeraDialog.OnPick() { @Override public void onPick(int w) {
            if (w == 0) fetch(s.id);
            else if (w == 1) edit(s);
            else if (w == 2) { s.enabled = !s.enabled; save(); render(); }
            else new VeraDialog.Builder(RssActivity.this).title("删除订阅")
                .message(L.f("删掉“{0}”？已经生成的新闻书留在书库里。", s.label()))
                .negative("取消", null).positive("删除", new Runnable() { @Override public void run() {
                    st().remove(s.id); save(); RssJob.schedule(RssActivity.this); render();
                } }).show();
        } }).negative("取消", null).show();
    }

    private void edit(final Rss.Sub s) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final EditText url = field(box, "RSS / Atom 地址（http:// 或 https://）", s == null ? "" : s.url, false);
        final EditText name = field(box, "名字（空着用源自己的标题）", s == null ? "" : s.title, false);
        final EditText max = field(box, "每期最多几篇", String.valueOf(s == null ? 20 : s.maxItems), false);
        final boolean[] full = { s != null && s.fullText };
        final android.widget.TextView ft = Ui.text(this, "", 15, false);
        ft.setPadding(0, dp(10), 0, dp(4));
        final Runnable showFt = new Runnable() { @Override public void run() { ft.setText(L.t(full[0] ? "只有摘要时按链接抓全文：开" : "只有摘要时按链接抓全文：关") + "  ›"); } };
        showFt.run();
        ft.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { full[0] = !full[0]; showFt.run(); } });
        box.addView(ft);
        new VeraDialog.Builder(this).title(s == null ? "添加订阅" : "修改订阅").view(box).negative("取消", null).positive("保存", new Runnable() { @Override public void run() {
            String u = Rss.validUrl(url.getText().toString());
            if (u == null) { VeraToast.show(RssActivity.this, "地址要以 http:// 或 https:// 开头"); return; }
            int m;
            try { m = Math.max(1, Math.min(100, Integer.parseInt(max.getText().toString().trim()))); } catch (NumberFormatException e) { m = 20; }
            Rss.Sub t = s;
            if (t == null) {
                if (st().byUrl(u) != null) { VeraToast.show(RssActivity.this, "已经订阅过了"); return; }
                t = st().add(u, name.getText().toString());
            } else { t.url = u; t.title = name.getText().toString().trim(); }
            t.maxItems = m;
            t.fullText = full[0];
            save();
            RssJob.schedule(RssActivity.this);
            render();
            if (s == null) fetch(t.id);
        } }).show();
    }

    // ------------------------------------------------------------------ OPML

    private void importOpml() {
        final List<File> found = new ArrayList<File>();
        for (String d : new String[] { "/data/media/0/Download", Transfer.BOOKS, "/data/media/0" }) {
            File[] fs = new File(d).listFiles();
            if (fs == null) continue;
            for (File f : fs) {
                String n = f.getName().toLowerCase(Locale.US);
                if (f.isFile() && (n.endsWith(".opml") || (n.endsWith(".xml") && n.contains("opml"))) && f.length() < 4 << 20) found.add(f);
            }
        }
        if (found.isEmpty()) {
            new VeraDialog.Builder(this).title("没找到 OPML 文件")
                .message("把从别的阅读器（Feedly、Inoreader、KOReader…）导出的 .opml 文件放进 Download 或 Books 文件夹（可以用传书网页上传），再点一次。")
                .positive("知道了", null).show();
            return;
        }
        String[] names = new String[found.size()];
        for (int i = 0; i < names.length; i++) names[i] = found.get(i).getName();
        new VeraDialog.Builder(this).title("导入哪个文件？").items(names, new VeraDialog.OnPick() { @Override public void onPick(int w) {
            try {
                byte[] b = CalibreLink.readFile(found.get(w), 4 << 20);
                List<Rss.Outline> os = Rss.parseOpml(Rss.decode(b, null));
                int before = st().subs.size();
                for (Rss.Outline o : os) st().add(o.url, o.title);
                save();
                RssJob.schedule(RssActivity.this);
                render();
                VeraToast.show(RssActivity.this, L.f("导入了 {0} 个订阅源（文件里共 {1} 个）", st().subs.size() - before, os.size()));
            } catch (Exception e) { VeraToast.show(RssActivity.this, L.t("读不了这个文件：") + e.getMessage()); }
        } }).negative("取消", null).show();
    }

    private void exportOpml() {
        try {
            File d = new File("/data/media/0/Download");
            d.mkdirs();
            File f = new File(d, "veradroid-rss.opml");
            FileOutputStream o = new FileOutputStream(f);
            try { o.write(Rss.toOpml(st().snapshot()).getBytes("UTF-8")); } finally { o.close(); }
            VeraToast.show(this, L.f("已导出 {0} 个订阅源到 Download/veradroid-rss.opml", st().subs.size()));
        } catch (Exception e) { VeraToast.show(this, L.t("导出失败：") + e.getMessage()); }
    }

    private void showLog() {
        String t;
        try {
            File f = new File(st().dir, "rss.log");
            byte[] b = f.isFile() ? CalibreLink.readFile(f, 1 << 20) : new byte[0];
            String all = new String(b, "UTF-8");
            String[] ls = all.split("\n");
            StringBuilder s = new StringBuilder();
            for (int i = Math.max(0, ls.length - 25); i < ls.length; i++) s.append(ls[i]).append('\n');
            t = s.length() == 0 ? L.t("还没有记录") : s.toString();
        } catch (Exception e) { t = String.valueOf(e.getMessage()); }
        new VeraDialog.Builder(this).title("抓取记录").message(t).positive("知道了", null).show();
    }
}
