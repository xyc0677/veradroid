package com.veradroid.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * “笔记导入导出”（批 F）：书库阅读器的划线 / 笔记导出成各种格式（存到 VeraDroid/notes，传书网页能下载）、
 * 推送到用户自己填的 flomo / Readwise / Memos / Joplin / 纸间书摘、导入 Kindle 原生的 My Clippings.txt 和 KOReader 的划线；生词本导出在生词本页。
 * 从设置 › 传书与同步 › 划线同步进来。读写文件、联网都在后台线程。
 */
public class NotesActivity extends Activity {
    static void open(Context c) {
        Intent it = new Intent(c, NotesActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        if (!(c instanceof Activity)) it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(it);
    }

    private LinearLayout body;
    private List<Lib.Book> all = new ArrayList<Lib.Book>();
    private volatile List<Lib.Book> withNotes;      // 后台数完以前是 null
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
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(Icons.bar(this, Icons.Kind.BACK, Blocks.CLASSIC_BACK, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        }));
        TextView title = Ui.text(this, "笔记导入导出", Blocks.CLASSIC_TITLE, true);
        title.setPadding(dp(12), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(top);
        View rule = Ui.rule(this, 2, Color.BLACK);
        page.addView(rule);
        Blocks.restyleTop(this, page, top, rule, "Notes", "笔记导入导出", null);
        ScrollView sv = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        Lib.load(this);
        all = new ArrayList<Lib.Book>(Lib.all());
        render();
        recount();
    }

    @Override protected void onDestroy() { gone = true; super.onDestroy(); }

    private int dp(int v) { return Ui.dp(this, v); }

    private void recount() {
        final Context app = getApplicationContext();
        final List<Lib.Book> snap = new ArrayList<Lib.Book>(all);
        new Thread(new Runnable() { @Override public void run() {
            Ui.lowPriority();
            final List<Lib.Book> l = NotesHub.booksWithNotes(app, snap);
            runOnUiThread(new Runnable() { @Override public void run() { if (!gone) { withNotes = l; render(); } } });
        } }, "notes-count").start();
    }

    private void render() {
        body.removeAllViews();
        // ---- 导出
        LinearLayout g = Blocks.openGroup(this, null, "导出");
        final List<String> fmts = NotesHub.formats(this);
        StringBuilder fl = new StringBuilder();
        for (String f : fmts) { if (fl.length() > 0) fl.append(L.sep()); fl.append(L.t(NotesExport.label(f))); }
        Blocks.addRow(g, row("导出格式", fl.toString(), Ui.button(this, "选择", 15, false, new View.OnClickListener() {
            @Override public void onClick(View v) { formatDialog(); } })));
        String n = withNotes == null ? L.t("正在数…") : L.f("{0} 本书有笔记", withNotes.size());
        Blocks.addRow(g, row("导出全部书", n, Ui.button(this, "导出", 15, true, new View.OnClickListener() {
            @Override public void onClick(View v) { if (withNotes != null) export(withNotes); } })));
        Blocks.addRow(g, row("只导出一本", "从有笔记的书里选", Ui.button(this, "选书", 15, false, new View.OnClickListener() {
            @Override public void onClick(View v) { pickBook(); } })));
        body.addView(g, Blocks.match());
        hint(L.f("存到 {0}（每次一个带日期的文件夹，外加一个同名 zip）。传书网页 › 文件 › VeraDroid › notes 能下载；也可以插数据线拷。"
            + "Obsidian、Joplin、Logseq 各是一个文件夹，整个拷进库里即可（Joplin 用“导入 › MD - Markdown + Front Matter”）。", NotesHub.outDir().getPath()));

        // ---- 推送
        LinearLayout g2 = Blocks.openGroup(this, null, "推送到");
        for (final String t : NotesPush.TARGETS) {
            boolean on = NotesHub.configured(this, t);
            String err = NotesHub.lastError(this, t);
            String st = !on ? L.t("没设置") : (NotesHub.auto(this, t) ? L.t("已设置 · 写笔记时自动发") : L.t("已设置 · 手动发"));
            if (on && err.length() > 0) st = st + "\n" + L.t("上次失败：") + err;
            Blocks.addRow(g2, row(NotesPush.label(t), st, Ui.button(this, on ? "修改" : "设置", 15, false, new View.OnClickListener() {
                @Override public void onClick(View v) { targetDialog(t); } })));
        }
        body.addView(g2, Blocks.gap(this, 16));
        body.addView(Ui.button(this, "把全部书推送到已设置的目标", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { pushAll(); } }), Blocks.gap(this, 10));
        hint("地址和令牌都是你自己填的，只存在这台 Kindle 上（flomo、Readwise 跟着设置备份；Memos、Joplin、纸间书摘不备份）。只有填了才会联网；失败的下次再试，同一个错误只提示一次。");

        // ---- 导入
        LinearLayout g3 = Blocks.openGroup(this, null, "导入");
        boolean hasClip = new File(NotesHub.CLIPPINGS).isFile();
        Blocks.addRow(g3, row("Kindle 原生阅读器的标注", hasClip ? "documents/My Clippings.txt" : L.t("没找到 documents/My Clippings.txt（在 Kindle 阅读器里划过线才有）"),
            Ui.button(this, "导入", 15, false, new View.OnClickListener() { @Override public void onClick(View v) { importClippings(); } })));
        Blocks.addRow(g3, row("KOReader 的划线和笔记", "书旁边的 .sdr 文件夹（metadata.*.lua）",
            Ui.button(this, "导入", 15, false, new View.OnClickListener() { @Override public void onClick(View v) { importKoreader(); } })));
        body.addView(g3, Blocks.gap(this, 16));
        hint("按书名（和作者）对上书库里的书，在书里找到原文就画在书页上；同一条不会重复加，原来没写笔记的补上笔记。原文件只读不改。");

        // ---- 生词本
        LinearLayout g4 = Blocks.openGroup(this, null, "生词本");
        Blocks.addRow(g4, Blocks.navRow(this, "生词本导出 / 导入", "导出 Anki（TSV）或表格（CSV）；导入 KOReader 生词本", new View.OnClickListener() {
            @Override public void onClick(View v) { VocabActivity.open(NotesActivity.this); } }));
        body.addView(g4, Blocks.gap(this, 16));
    }

    /** 设置行：标题 + 一直显示的状态文字（Blocks.row 的第二行在“显示说明”关着时长句会藏起来，这里的状态、错误原因要看得到）+ 右边按钮。 */
    private LinearLayout row(String title, String status, View control) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(16), dp(8), dp(12), dp(8));
        r.setMinimumHeight(dp(60));
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(Ui.text(this, title, 17, false));
        if (status != null && status.length() > 0) {
            TextView h = Ui.text(this, status, 13, false);
            h.setMaxLines(3);
            h.setEllipsize(android.text.TextUtils.TruncateAt.END);
            h.setPadding(0, dp(2), dp(8), 0);
            left.addView(h);
        }
        r.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (control != null) r.addView(control);
        return r;
    }

    private void hint(String s) {
        TextView t = Ui.text(this, s, 14, false);
        t.setPadding(0, dp(8), 0, dp(4));
        body.addView(t);
    }

    // ------------------------------------------------------------------ 导出

    private void formatDialog() {
        final List<String> sel = NotesHub.formats(this);
        final String[] keys = NotesExport.FILE_FORMATS;
        String[] names = new String[keys.length + 1];
        for (int i = 0; i < keys.length; i++) names[i] = (sel.contains(keys[i]) ? "✓ " : "　 ") + L.t(NotesExport.label(keys[i]));
        names[keys.length] = L.t("完成");
        new VeraDialog.Builder(this).title("导出格式（可多选）")
            .items(names, new VeraDialog.OnPick() { @Override public void onPick(int which) {
                if (which >= keys.length) { render(); return; }
                List<String> now = new ArrayList<String>();
                for (String k : keys) if (k.equals(keys[which]) != sel.contains(k)) now.add(k);
                if (now.isEmpty()) { VeraToast.show(NotesActivity.this, "至少选一种"); now.add(keys[which]); }
                NotesHub.setFormats(NotesActivity.this, now);
                formatDialog();
            } })
            .negative("关闭", new Runnable() { @Override public void run() { render(); } }).show();
    }

    private void pickBook() {
        if (withNotes == null) { VeraToast.show(this, "还在数，稍等"); return; }
        if (withNotes.isEmpty()) { VeraToast.show(this, "还没有书有笔记"); return; }
        final List<Lib.Book> l = new ArrayList<Lib.Book>(withNotes);
        String[] names = new String[l.size()];
        for (int i = 0; i < l.size(); i++) names[i] = l.get(i).title;
        new VeraDialog.Builder(this).title("选一本书导出")
            .items(names, new VeraDialog.OnPick() { @Override public void onPick(int which) {
                List<Lib.Book> one = new ArrayList<Lib.Book>();
                one.add(l.get(which));
                export(one);
            } }).negative("取消", null).show();
    }

    private void export(final List<Lib.Book> books) {
        if (busy) return;
        if (books.isEmpty()) { VeraToast.show(this, "还没有书有笔记"); return; }
        busy = true;
        VeraToast.show(this, "正在导出…");
        final Context app = getApplicationContext();
        final List<String> fmts = NotesHub.formats(this);
        new Thread(new Runnable() { @Override public void run() {
            String msg;
            try {
                File[] r = NotesHub.export(app, books, fmts);
                msg = L.f("已导出 {0} 本书的笔记：\n{1}\n{2}", books.size(), r[0].getPath(), r[1].getName());
            } catch (Throwable t) { msg = L.t("导出失败：") + t.getMessage(); }
            done("导出", msg);
        } }, "notes-export").start();
    }

    private void done(final String title, final String msg) {
        runOnUiThread(new Runnable() { @Override public void run() {
            busy = false;
            if (gone) return;
            render();
            new VeraDialog.Builder(NotesActivity.this).title(title).message(msg).negative("好", null).show();
        } });
    }

    // ------------------------------------------------------------------ 推送

    private EditText field(LinearLayout box, String label, String value, String hint, boolean secret) {
        TextView l = Ui.text(this, label, 15, false);
        l.setPadding(0, dp(8), 0, dp(2));
        box.addView(l);
        EditText e = Ui.editText(this);
        e.setSingleLine(true);
        e.setText(value);
        if (hint != null) e.setHint(L.t(hint));
        e.setInputType(InputType.TYPE_CLASS_TEXT | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_VARIATION_URI));
        e.setBackground(Ui.frame(this, false));
        e.setPadding(dp(10), dp(8), dp(10), dp(8));
        box.addView(e, Blocks.match());
        return e;
    }

    private void targetDialog(final String t) {
        final SharedPreferences home = Store.prefs(this, "home"), q = NotesHub.p(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final EditText a, b;
        final String msg;
        if (NotesPush.FLOMO.equals(t)) {
            a = field(box, "API 链接", home.getString(NotesSync.FLOMO_KEY, ""), "https://flomoapp.com/iwh/…", false); b = null;
            msg = "flomo 网页版 › 设置 › API 里复制。每条划线发一条记录（带书名和 #读书笔记）。留空就不发。";
        } else if (NotesPush.READWISE.equals(t)) {
            a = field(box, "Access Token", home.getString(NotesSync.READWISE_KEY, ""), null, true); b = null;
            msg = "在 readwise.io/access_token 复制。划线按书名归到一本书里，再由 Readwise 转到 Obsidian、Notion 等。留空就不发。";
        } else if (NotesPush.MEMOS.equals(t)) {
            a = field(box, "Memos 地址", q.getString(NotesHub.K_MEMOS_URL, ""), "https://memos.example.com", false);
            b = field(box, "访问令牌", q.getString(NotesHub.K_MEMOS_TOKEN, ""), null, true);
            msg = "你自己搭的 Memos（0.18 以后）。令牌在 Memos 网页 › 设置 › 我的账号 › 访问令牌 里自己新建后复制过来。每条划线一条私密 memo，带 #读书笔记。两项都留空就不发。";
        } else if (NotesPush.JOPLIN.equals(t)) {
            a = field(box, "Joplin 地址", q.getString(NotesHub.K_JOPLIN_URL, ""), "http://192.168.1.5:41184", false);
            b = field(box, "令牌", q.getString(NotesHub.K_JOPLIN_TOKEN, ""), null, true);
            msg = "电脑上 Joplin › 设置 › 网页剪藏器：打开服务，令牌在“高级选项”里。每本书一条笔记，放在“VeraDroid”笔记本，以后更新同一条。"
                + "Joplin 默认只让本机连，要在电脑上把 41184 端口转出来；做不到就用导出里的 Joplin 文件夹导入。";
        } else {
            a = field(box, "手机的 IP", q.getString(NotesHub.K_XMNOTE_IP, ""), "192.168.1.8", false); b = null;
            msg = "手机和 Kindle 连同一个 Wi-Fi，纸间书摘 App 里打开“导入书摘 › 通过局域网”，把它显示的 IP 填在这里，然后点“把全部书推送”。整本书一起发。";
        }
        final View autoRow;
        final boolean[] autoOn = { NotesHub.auto(this, t) };
        if (NotesPush.MEMOS.equals(t) || NotesPush.JOPLIN.equals(t)) {
            autoRow = Blocks.row(this, "写笔记时自动发", null, new Blocks.Switch(this, autoOn[0], new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) { autoOn[0] = on; } }));
            box.addView(autoRow, Blocks.match());
        }
        new VeraDialog.Builder(this).title(NotesPush.label(t)).message(msg).view(box).negative("取消", null)
            .positive("保存", new Runnable() { @Override public void run() {
                String va = String.valueOf(a.getText()).trim(), vb = b == null ? "" : String.valueOf(b.getText()).trim();
                if (va.length() > 400) va = va.substring(0, 400);
                if (vb.length() > 400) vb = vb.substring(0, 400);
                if (NotesPush.FLOMO.equals(t)) {
                    if (va.length() > 0 && NotesPush.flomoCheck(va) != null) { VeraToast.show(NotesActivity.this, NotesPush.flomoCheck(va)); return; }
                    home.edit().putString(NotesSync.FLOMO_KEY, va).commit();
                } else if (NotesPush.READWISE.equals(t)) home.edit().putString(NotesSync.READWISE_KEY, va).commit();
                else if (NotesPush.MEMOS.equals(t)) {
                    if (va.length() > 0 && NotesPush.base(va) == null) { VeraToast.show(NotesActivity.this, "地址要以 http:// 或 https:// 开头"); return; }
                    q.edit().putString(NotesHub.K_MEMOS_URL, va).putString(NotesHub.K_MEMOS_TOKEN, vb).putBoolean(NotesHub.K_AUTO + t, autoOn[0]).commit();
                } else if (NotesPush.JOPLIN.equals(t)) {
                    if (va.length() > 0 && NotesPush.base(va) == null) { VeraToast.show(NotesActivity.this, "地址要以 http:// 开头"); return; }
                    q.edit().putString(NotesHub.K_JOPLIN_URL, va).putString(NotesHub.K_JOPLIN_TOKEN, vb).putBoolean(NotesHub.K_AUTO + t, autoOn[0]).commit();
                } else q.edit().putString(NotesHub.K_XMNOTE_IP, va).commit();
                NotesHub.report(getApplicationContext(), t, null, false);   // 改了设置，旧的错误不再显示
                render();
            } }).show();
    }

    private void pushAll() {
        if (busy) return;
        if (withNotes == null || withNotes.isEmpty()) { VeraToast.show(this, withNotes == null ? "还在数，稍等" : "还没有书有笔记"); return; }
        final List<String> ts = new ArrayList<String>();
        for (String t : NotesPush.TARGETS) if (NotesHub.configured(this, t)) ts.add(t);
        if (ts.isEmpty()) { VeraToast.show(this, "先设置一个推送目标"); return; }
        busy = true;
        VeraToast.show(this, "正在推送…");
        final Context app = getApplicationContext();
        final List<Lib.Book> books = new ArrayList<Lib.Book>(withNotes);
        new Thread(new Runnable() { @Override public void run() {
            StringBuilder sb = new StringBuilder();
            for (String t : ts) {
                if (sb.length() > 0) sb.append('\n');
                try { sb.append(NotesHub.pushAll(app, t, books)); } catch (Throwable x) { sb.append(NotesPush.label(t)).append("：").append(x.getMessage()); }
            }
            done("推送", sb.toString());
        } }, "notes-push-all").start();
    }

    // ------------------------------------------------------------------ 导入

    private void importClippings() {
        if (busy) return;
        final File f = new File(NotesHub.CLIPPINGS);
        if (!f.isFile()) {
            new VeraDialog.Builder(this).title("导入 Kindle 标注")
                .message("没找到 Kindle 书库里的 My Clippings.txt。在 Kindle 原生阅读器里划线、写笔记以后才会有；VeraDroid 开着时也能读到它。")
                .negative("好", null).show();
            return;
        }
        busy = true;
        VeraToast.show(this, "正在导入…（要在书里找原文，大书会慢一点）");
        final Context app = getApplicationContext();
        final List<Lib.Book> snap = new ArrayList<Lib.Book>(all);
        new Thread(new Runnable() { @Override public void run() {
            Ui.lowPriority();
            String msg;
            try { msg = NotesHub.importClippings(app, f, snap).text(); }
            catch (Throwable t) { msg = L.t("导入失败：") + t.getMessage(); }
            List<Lib.Book> l = NotesHub.booksWithNotes(app, snap);
            withNotes = l;
            done("导入 Kindle 标注", msg);
        } }, "notes-import").start();
    }

    private void importKoreader() {
        if (busy) return;
        busy = true;
        VeraToast.show(this, "正在找 KOReader 的 .sdr…");
        final Context app = getApplicationContext();
        final List<Lib.Book> snap = new ArrayList<Lib.Book>(all);
        new Thread(new Runnable() { @Override public void run() {
            Ui.lowPriority();
            String msg;
            try {
                if (!NotesHub.hasKoreaderData(snap)) msg = L.t("书库里的书旁边都没有 KOReader 的 .sdr 文件夹。KOReader 默认把划线存在书旁边的“书名.sdr”里；如果你在 KOReader 里改成了存到 docsettings 或按哈希存，这里找不到。");
                else msg = NotesHub.importKoreader(app, snap).text();
            } catch (Throwable t) { msg = L.t("导入失败：") + t.getMessage(); }
            withNotes = NotesHub.booksWithNotes(app, snap);
            done("导入 KOReader 划线", msg);
        } }, "notes-import-ko").start();
    }
}
