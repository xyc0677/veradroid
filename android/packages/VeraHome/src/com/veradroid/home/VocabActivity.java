package com.veradroid.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * 生词本（功能清单 R2）：上半是今天的复习（一个词一屏：词、例句、出自哪本书，“看释义”查用户放的词典，“认识 / 不认识”），
 * 下面“全部生词”按页列出，点一个看例句、可以删。墨水屏：不滚动，全部按页翻；每次只换文字，不整页重搭。
 */
public class VocabActivity extends Activity {
    static final int DAILY = 20;   // 每天最多复习几个（Kindle 一下导进来几百个时不压垮人）

    static void open(Context c) {
        c.startActivity(new Intent(c, VocabActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    private LinearLayout body;
    private List<Vocab.Word> queue;
    private int qi, listPage;
    private boolean listMode;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(20), dp(12), dp(20), dp(12));
        setContentView(page);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(Icons.bar(this, Icons.Kind.BACK, Blocks.CLASSIC_BACK, new View.OnClickListener() {
            @Override public void onClick(View v) { if (listMode) { listMode = false; render(); } else finish(); }
        }));
        TextView title = Ui.text(this, "生词本", Blocks.CLASSIC_TITLE, true);
        title.setPadding(dp(12), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(top);
        View rule = Ui.rule(this, 2, Color.BLACK);
        page.addView(rule);
        Blocks.restyleTop(this, page, top, rule, "Word list", "生词本", null);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        queue = Vocab.due(this, DAILY);
        render();
        // Kindle 里查过的词：后台合进来（读 SQLite 要一会儿），有新的再重画
        new Thread(new Runnable() { @Override public void run() {
            Ui.lowPriority();
            final int n = Vocab.importKindle(VocabActivity.this);
            if (n > 0) runOnUiThread(new Runnable() { @Override public void run() {
                if (isFinishing()) return;
                if (!listMode && qi >= queue.size()) { queue = Vocab.due(VocabActivity.this, DAILY); qi = 0; }
                VeraToast.show(VocabActivity.this, "从 Kindle 查过的词里加进来 " + n + " 个");
                render();
            } });
        } }, "vocab-import").start();
    }

    private int dp(int v) { return Ui.dp(this, v); }

    private void render() {
        body.removeAllViews();
        if (listMode) renderList(); else renderReview();
    }

    private void renderReview() {
        int total = Vocab.size(this);
        if (total == 0) {
            TextView t = Ui.text(this, "还没有生词。\n\n在 VeraDroid 阅读器里长按一个字或单词 › 查词 › “加入生词本”；"
                + "在 Kindle 原生阅读器里查过的词也会自动合进来（回到 VeraDroid 时同步）。\n\n查词要先放词典：把 StarDict 格式的词典放进 Kindle 书库的 dict 文件夹。", 18, false);
            t.setPadding(0, dp(24), 0, 0);
            body.addView(t);
            if (Vocab.koreaderDb() != null) {   // 从 KOReader 搬过来的用户：空生词本时正好要导入
                body.addView(Ui.button(this, "导入 KOReader 生词本", 18, false, new View.OnClickListener() {
                    @Override public void onClick(View v) { importKoreader(); } }), Blocks.gap(this, 24));
            }
            return;
        }
        if (qi >= queue.size()) {
            TextView t = Ui.text(this, queue.isEmpty() ? "今天没有要复习的生词" : "今天的 " + queue.size() + " 个生词都复习完了", 22, true);
            t.setPadding(0, dp(32), 0, dp(8));
            body.addView(t);
            body.addView(Ui.text(this, "认识的词会隔 1、2、4、7、15、30 天再出现；不认识的明天再来。", 16, false));
            body.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
            body.addView(Ui.button(this, "全部生词（" + total + "）", 18, false, new View.OnClickListener() {
                @Override public void onClick(View v) { listMode = true; listPage = 0; render(); } }), Blocks.match());
            return;
        }
        final Vocab.Word w = queue.get(qi);
        TextView prog = Ui.text(this, "今天第 " + (qi + 1) + " / " + queue.size() + " 个", 15, false);
        prog.setPadding(0, dp(10), 0, dp(14));
        body.addView(prog);
        TextView word = Ui.text(this, w.w, 40, true);
        Fonts.title(word);
        body.addView(word);
        if (w.ctx.length() > 0) {
            TextView ctx = Ui.text(this, "“" + (w.ctx.length() > 220 ? w.ctx.substring(0, 220) + "…" : w.ctx) + "”", 18, false);
            ctx.setPadding(0, dp(14), 0, dp(4));
            body.addView(ctx);
        }
        TextView from = Ui.text(this, (w.book.length() > 0 ? "《" + w.book + "》 · " : "") + (w.kindle() ? "Kindle 里查过" : "koreader".equals(w.src) ? "KOReader 里查过" : "VeraDroid 阅读器里查过"), 14, false);
        from.setPadding(0, dp(6), 0, dp(10));
        body.addView(from);
        final TextView def = Ui.text(this, "", 16, false);
        def.setMaxLines(9);
        def.setEllipsize(android.text.TextUtils.TruncateAt.END);
        body.addView(def);
        body.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        body.addView(Ui.button(this, "看释义", 17, false, new View.OnClickListener() {
            @Override public void onClick(View v) { define(w.w, def); } }), Blocks.match());
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.rightMargin = dp(8);
        row.addView(Ui.button(this, "不认识", 20, false, new View.OnClickListener() {
            @Override public void onClick(View v) { Vocab.review(VocabActivity.this, w, false); qi++; render(); } }), lp);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        rp.leftMargin = dp(8);
        row.addView(Ui.button(this, "认识", 20, true, new View.OnClickListener() {
            @Override public void onClick(View v) { Vocab.review(VocabActivity.this, w, true); qi++; render(); } }), rp);
        LinearLayout.LayoutParams rowp = Blocks.match();
        rowp.topMargin = dp(10);
        body.addView(row, rowp);
        TextView all = Ui.text(this, "全部生词（" + total + "）  ›", 16, false);
        all.setPadding(0, dp(14), 0, dp(4));
        all.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { listMode = true; listPage = 0; render(); } });
        body.addView(all);
    }

    private void define(final String word, final TextView out) {
        out.setText(L.t("正在查…"));
        new Thread(new Runnable() { @Override public void run() {
            List<Dict.Book> books = Dict.books();
            final String text;
            if (books.isEmpty()) text = L.t("还没有词典：把 StarDict 格式的词典放进 Kindle 书库的 dict 文件夹。");
            else {
                List<Dict.Hit> hits = Dict.lookup(books, word, 0);
                Dict.Hit best = null;
                for (Dict.Hit h : hits) if (h.word.equalsIgnoreCase(word)) { best = h; break; }
                if (best == null && !hits.isEmpty()) best = hits.get(0);
                text = best == null ? L.t(Dict.noHit()) : best.text;
            }
            runOnUiThread(new Runnable() { @Override public void run() { if (!isFinishing()) out.setText(text); } });
        } }, "vocab-def").start();
    }

    private void renderList() {
        final List<Vocab.Word> all = Vocab.all(this);
        final int per = Math.max(5, (getResources().getDisplayMetrics().heightPixels - dp(320)) / dp(56));
        int pages = Math.max(1, (all.size() + per - 1) / per);
        listPage = Math.max(0, Math.min(pages - 1, listPage));
        TextView head = Ui.text(this, "全部生词 " + all.size() + " 个（点一个看例句、删除）", 15, false);
        head.setPadding(0, dp(10), 0, dp(6));
        body.addView(head);
        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.addView(Ui.button(this, "导出（Anki / 表格）", 15, false, new View.OnClickListener() { @Override public void onClick(View v) { exportDialog(); } }),
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tp.leftMargin = dp(8);
        tools.addView(Ui.button(this, "导入 KOReader 生词本", 15, false, new View.OnClickListener() { @Override public void onClick(View v) { importKoreader(); } }), tp);
        body.addView(tools, Blocks.gap(this, 0));
        for (int i = listPage * per; i < Math.min(all.size(), listPage * per + per); i++) {
            final Vocab.Word w = all.get(i);
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.VERTICAL);
            r.setPadding(0, dp(6), 0, dp(6));
            r.setMinimumHeight(dp(52));
            TextView a = Ui.text(this, w.w, 19, true);
            a.setSingleLine(true);
            r.addView(a);
            TextView s = Ui.text(this, (w.book.length() > 0 ? "《" + w.book + "》 · " : "") + (w.kindle() ? "Kindle" : "koreader".equals(w.src) ? "KOReader" : "VeraDroid") + " · " + (w.due <= Vocab.today() ? "今天复习" : (w.due - Vocab.today()) + " 天后复习"), 13, false);
            s.setSingleLine(true);
            s.setEllipsize(android.text.TextUtils.TruncateAt.END);
            r.addView(s);
            r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                new VeraDialog.Builder(VocabActivity.this).title(w.w)
                    .message((w.ctx.length() > 0 ? "“" + w.ctx + "”\n\n" : "") + (w.book.length() > 0 ? "出自《" + w.book + "》" : ""))
                    .positive("删除", new Runnable() { @Override public void run() { Vocab.remove(VocabActivity.this, w); queue.remove(w); render(); } })
                    .negative("关闭", null).show();
            } });
            body.addView(r, Blocks.match());
            body.addView(Ui.rule(this, 1, android.graphics.Color.BLACK));   // 第三十一轮：分隔线不用灰
        }
        body.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        LinearLayout nav = new LinearLayout(this);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.addView(Ui.button(this, "‹ 上一页", 16, false, new View.OnClickListener() { @Override public void onClick(View v) { listPage--; render(); } }));
        TextView pn = Ui.text(this, (listPage + 1) + " / " + pages, 16, true);
        pn.setGravity(Gravity.CENTER);
        nav.addView(pn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        nav.addView(Ui.button(this, "下一页 ›", 16, false, new View.OnClickListener() { @Override public void onClick(View v) { listPage++; render(); } }));
        body.addView(nav, Blocks.match());
    }

    // ------------------------------------------------------------------ 批 F：导出 / 导入

    private void exportDialog() {
        new VeraDialog.Builder(this).title("导出生词本")
            .items(new String[] { "Anki（TSV，电脑版 Anki “文件 › 导入”）", "表格（CSV，Excel / Numbers）" }, new VeraDialog.OnPick() {
                @Override public void onPick(final int which) {
                    final android.content.Context app = getApplicationContext();
                    new Thread(new Runnable() { @Override public void run() {
                        String msg;
                        try {
                            java.util.List<VocabExport.Row> rows = Vocab.rows(app);
                            String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(new java.util.Date());
                            java.io.File f = new java.io.File(NotesHub.outDir(), which == 0 ? "生词本-Anki-" + stamp + ".txt" : "生词本-" + stamp + ".csv");
                            String body = which == 0 ? VocabExport.ankiTsv(rows) : VocabExport.csv(rows, java.util.TimeZone.getDefault());
                            NotesHub.write(f, body.getBytes("UTF-8"));
                            msg = L.f("已导出 {0} 个词：{1}", rows.size(), f.getPath()) + "\n\n" + L.t("传书网页 › 文件 › VeraDroid › notes 里能下载；也可以用数据线拷。");
                        } catch (Throwable t) { msg = L.t("导出失败：") + t.getMessage(); }
                        final String m = msg;
                        runOnUiThread(new Runnable() { @Override public void run() {
                            if (isFinishing()) return;
                            new VeraDialog.Builder(VocabActivity.this).title("导出生词本").message(m).negative("好", null).show();
                        } });
                    } }, "vocab-export").start();
                }
            }).negative("取消", null).show();
    }

    private void importKoreader() {
        final java.io.File f = Vocab.koreaderDb();
        if (f == null) {
            new VeraDialog.Builder(this).title("导入 KOReader 生词本")
                .message("没找到 vocabulary_builder.sqlite3。\n\n它在 KOReader 文件夹的 settings 里（Kindle 上是 koreader/settings/）。把它拷到 Kindle 书库根目录（documents）或 VeraDroid 文件夹，再点一次。只读，不改原文件。")
                .negative("好", null).show();
            return;
        }
        final android.content.Context app = getApplicationContext();
        new Thread(new Runnable() { @Override public void run() {
            final int n = Vocab.importKoreader(app, f);
            runOnUiThread(new Runnable() { @Override public void run() {
                if (isFinishing()) return;
                VeraToast.show(VocabActivity.this, n < 0 ? L.t("读不了这个生词本文件") : L.f("从 KOReader 生词本加进来 {0} 个", n));
                render();
            } });
        } }, "vocab-ko").start();
    }
}
