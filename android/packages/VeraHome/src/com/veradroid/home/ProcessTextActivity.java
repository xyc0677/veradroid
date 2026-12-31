// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import java.util.List;

/**
 * 在任何应用里划词查词（对标清单第 4 项：文石 / 掌阅的系统级查词）。别的应用选中文字后，系统选择菜单里会多出“查词”
 * （ACTION_PROCESS_TEXT）：用自带阅读器同一套 StarDict 词典查，能加入生词本，来源记成那个应用的名字。
 * 透明页，只弹一个对话框，关掉就结束，不进最近任务。微信读书这类自己画选择菜单的应用不会显示这一项。
 */
public class ProcessTextActivity extends Activity {
    static final int MAX_TEXT = 200;

    /** 选中的文字整理成要查的内容：去掉首尾空白和换行，太长只取前面一段。纯函数，JVM 可测。 */
    static String clean(CharSequence cs) {
        if (cs == null) return "";
        String s = cs.toString().replace('\n', ' ').replace('\r', ' ').trim();
        return s.length() > MAX_TEXT ? s.substring(0, MAX_TEXT) : s;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent it = getIntent();
        final String text = clean(it == null ? null : it.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT));
        if (text.length() == 0) { finish(); return; }
        final String from = sourceName();
        new Thread(new Runnable() { @Override public void run() {
            Ui.lowPriority();
            final List<Dict.Book> books = Dict.books();
            final List<Dict.Hit> hits = books.isEmpty() ? null : Dict.lookup(books, text, 0);
            final String why = books.isEmpty() ? Dict.why() : null;
            runOnUiThread(new Runnable() { @Override public void run() {
                if (isFinishing()) return;
                final Runnable done = new Runnable() { @Override public void run() { finish(); } };
                Dialog d;
                if (books.isEmpty()) {
                    d = new VeraDialog.Builder(ProcessTextActivity.this).title("还没有词典").message(why).negative("知道了", done).show();
                } else if (hits == null || hits.isEmpty()) {
                    // 提示用应用级的悬浮窗：挂在这个页面上的话，下一行 finish() 会把它一起撤掉（走查 12-23：查不到 / 加生词本都没有提示）
                    VeraToast.show(getApplicationContext(), Dict.noHit());
                    finish();
                    return;
                } else {
                    StringBuilder sb = new StringBuilder();
                    for (Dict.Hit h : hits) {
                        if (sb.length() > 0) sb.append("\n\n");
                        String t = h.text.length() > 1500 ? h.text.substring(0, 1500) + "…" : h.text;
                        sb.append("【").append(h.word).append("】").append(books.size() > 1 ? "  " + h.book : "").append('\n').append(t);
                    }
                    final String vw = hits.get(0).word;
                    final boolean had = Vocab.has(ProcessTextActivity.this, vw);
                    d = new VeraDialog.Builder(ProcessTextActivity.this).title("查词").message(sb.toString())
                        .positive(had ? "已在生词本" : "加入生词本", new Runnable() { @Override public void run() {
                            boolean added = Vocab.add(ProcessTextActivity.this, vw, text.equals(vw) ? "" : text, from);
                            VeraToast.show(getApplicationContext(), added ? "已加入生词本：" + vw + "（首页“生词复习”卡片 / 我的 › 生词本）" : "“" + vw + "”已经在生词本里");
                            finish();
                        } })
                        .negative("关闭", done).show();
                }
                if (d != null) d.setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface di) { finish(); } });
            } });
        } }, "dict-pt").start();
    }

    /** 是哪个应用叫的：生词本里当“出处”。取不到就空着。 */
    private String sourceName() {
        try {
            String pkg = getCallingPackage();
            if (pkg == null && getReferrer() != null) pkg = getReferrer().getHost();
            if (pkg == null || pkg.equals(getPackageName())) return "";
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence l = pm.getApplicationLabel(ai);
            return l == null ? pkg : l.toString();
        } catch (Throwable t) { return ""; }
    }
}
