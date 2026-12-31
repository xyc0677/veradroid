package com.veradroid.home;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * 页眉页脚设置面板（批 C）：上面一块实时预览（用当前这一页的真实书名、页码、时间、电量），下面是预设、我的方案、
 * 页眉 / 页脚各三格选什么、进度条、字号、字重、与正文间距、分隔线、颜色。
 * 面板里改的只动预览；点“完成”才交给阅读页（要重新分页的话按字符位置停在同一处），点“取消”什么也不变。
 */
final class ReaderBarsSheet {
    private ReaderBarsSheet() { }

    interface Host {
        ReaderBars.Scheme scheme();
        /** 当前这一页的取值（预览用）。 */
        ReaderBars.State sample();
        float[] ticks();
        int marginPx();
        int headInset();
        int footInset();
        /** 用这个方案时正文上下各留多少像素（和分页用的同一个函数）。 */
        int[] pads(ReaderBars.Scheme s);
        SharedPreferences prefs();
        void apply(ReaderBars.Scheme s);
    }

    static final String SAVED_KEY = "bars_saved";
    private static final String[] CELL_L = { "左边", "中间", "右边" };

    static void show(final Activity a, final Host h) {
        final ReaderBars.Scheme[] cur = { h.scheme().copy() };
        final Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));

        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setPadding(dp(a, 20), dp(a, 10), dp(a, 20), dp(a, 10));
        TextView head = Ui.text(a, "页眉页脚", 24, true);
        root.addView(head);
        root.addView(Ui.text(a, "预览（点“完成”后用到正文）", 13, false));

        final Preview pv = new Preview(a);
        GradientDrawable frame = new GradientDrawable();
        frame.setColor(Color.WHITE);
        frame.setStroke(Math.max(1, dp(a, 1)), Color.BLACK);
        pv.setBackground(frame);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 230));
        plp.topMargin = dp(a, 4); plp.bottomMargin = dp(a, 8);
        root.addView(pv, plp);

        PageScrollView sv = new PageScrollView(a);
        final LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.WHITE);
        sv.addView(box);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, dp(a, 8), 0, 0);
        btns.addView(Ui.button(a, "取消", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        btns.addView(Ui.button(a, "完成", 16, true, new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); h.apply(cur[0]); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(btns);

        final Runnable[] render = new Runnable[1];
        render[0] = new Runnable() { @Override public void run() {
            pv.show(h, cur[0]);
            build(a, h, box, cur, render[0]);
        } };
        render[0].run();

        d.setContentView(root);
        d.show();
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private static void build(final Activity a, final Host h, final LinearLayout box, final ReaderBars.Scheme[] cur, final Runnable render) {
        box.removeAllViews();
        final ReaderBars.Scheme s = cur[0];
        final ReaderBars.Tr tr = tr();

        section(a, box, "预设");
        int pi = ReaderBars.presetIndex(s);
        LinearLayout r1 = row(a, box), r2 = row(a, box);
        for (int i = 0; i < ReaderBars.PRESETS.length; i++) {
            final String id = ReaderBars.PRESETS[i];
            (i < 3 ? r1 : r2).addView(Ui.button(a, ReaderBars.PRESET_L[i], 14, pi == i, new View.OnClickListener() {
                @Override public void onClick(View v) { cur[0] = ReaderBars.preset(id); render.run(); }
            }), weight());
        }

        section(a, box, "底栏快捷开关");
        LinearLayout qr1 = row(a, box), qr2 = row(a, box);
        qr1.addView(Ui.button(a, "细进度条", 14, ReaderBars.hasFootProg(s), new View.OnClickListener() {
            @Override public void onClick(View v) { cur[0] = ReaderBars.setFootProg(cur[0], !ReaderBars.hasFootProg(cur[0])); render.run(); }
        }), weight());
        qr1.addView(Ui.button(a, "章节标题", 14, ReaderBars.hasFootChapter(s), new View.OnClickListener() {
            @Override public void onClick(View v) { cur[0] = ReaderBars.setFootChapter(cur[0], !ReaderBars.hasFootChapter(cur[0])); render.run(); }
        }), weight());
        qr1.addView(Ui.button(a, "页码 · %", 14, ReaderBars.hasFootPagePct(s), new View.OnClickListener() {
            @Override public void onClick(View v) { cur[0] = ReaderBars.setFootPagePct(cur[0], !ReaderBars.hasFootPagePct(cur[0])); render.run(); }
        }), weight());
        qr2.addView(Ui.button(a, "当前时间", 14, ReaderBars.hasFootTime(s), new View.OnClickListener() {
            @Override public void onClick(View v) { cur[0] = ReaderBars.setFootTime(cur[0], !ReaderBars.hasFootTime(cur[0])); render.run(); }
        }), weight());
        qr2.addView(Ui.button(a, "电池电量", 14, ReaderBars.hasFootBatt(s), new View.OnClickListener() {
            @Override public void onClick(View v) { cur[0] = ReaderBars.setFootBatt(cur[0], !ReaderBars.hasFootBatt(cur[0])); render.run(); }
        }), weight());
        qr2.addView(new View(a), weight());

        // 我的方案：点一下用它，长按删掉
        final List<ReaderBars.Scheme> saved = ReaderBars.parseList(h.prefs().getString(SAVED_KEY, null));
        section(a, box, "我的方案");
        if (!saved.isEmpty()) {
            LinearLayout r = null;
            for (int i = 0; i < saved.size(); i++) {
                if (i % 3 == 0) r = row(a, box);
                final int idx = i;
                final ReaderBars.Scheme sc = saved.get(i);
                View b = Ui.button(a, sc.name.length() > 0 ? sc.name : "方案 " + (i + 1), 14, sc.sameAs(s), new View.OnClickListener() {
                    @Override public void onClick(View v) { cur[0] = sc.copy(); render.run(); }
                });
                b.setOnLongClickListener(new View.OnLongClickListener() {
                    @Override public boolean onLongClick(View v) {
                        new VeraDialog.Builder(a).title("删除方案").message(L.t("删除“") + sc.name + L.t("”？")).negative("取消", null)
                            .positive("删除", new Runnable() { @Override public void run() {
                                saved.remove(idx);
                                h.prefs().edit().putString(SAVED_KEY, ReaderBars.serializeList(saved)).apply();
                                render.run();
                            } }).show();
                        return true;
                    }
                });
                r.addView(b, weight());
            }
            for (int k = saved.size() % 3; k != 0 && k < 3; k++) r.addView(new View(a), weight());
            box.addView(Ui.text(a, "长按方案可以删除。", 12, false));
        }
        LinearLayout sr = row(a, box);
        sr.addView(Ui.button(a, "把现在的设置存成方案…", 14, false, new View.OnClickListener() {
            @Override public void onClick(View v) { saveAs(a, h, cur, saved, render); }
        }), weight());

        barSection(a, box, "页眉", s.head, cur, render, tr);
        barSection(a, box, "页脚", s.foot, cur, render, tr);

        section(a, box, "进度条");
        choice(a, box, new String[] { "不要", "全书", "本章" }, s.prog, new Pick() { public void pick(int i) { s.prog = i; render.run(); } });
        if (s.prog != ReaderBars.PROG_NONE) {
            choice(a, box, new String[] { "放在页眉下", "放在页脚上" }, s.progAt, new Pick() { public void pick(int i) { s.progAt = i; render.run(); } });
            if (s.prog == ReaderBars.PROG_BOOK)
                choice(a, box, new String[] { "不画章节刻度", "画章节刻度" }, s.ticks ? 1 : 0, new Pick() { public void pick(int i) { s.ticks = i == 1; render.run(); } });
        }

        section(a, box, "字号");
        String[] sz = new String[ReaderBars.SIZES.length];
        int szi = 0;
        for (int i = 0; i < sz.length; i++) { sz[i] = String.valueOf(ReaderBars.SIZES[i]); if (ReaderBars.SIZES[i] == s.size) szi = i; }
        choice(a, box, sz, szi, new Pick() { public void pick(int i) { s.size = ReaderBars.SIZES[i]; render.run(); } });
        section(a, box, "字重");
        choice(a, box, new String[] { "标准", "加粗" }, s.bold ? 1 : 0, new Pick() { public void pick(int i) { s.bold = i == 1; render.run(); } });
        section(a, box, "与正文的间距");
        String[] gl = new String[ReaderBars.GAPS.length];
        int gi = 0;
        for (int i = 0; i < gl.length; i++) { gl[i] = ReaderBars.GAPS[i] == 0 ? L.t("默认") : ReaderBars.GAPS[i] + " dp"; if (ReaderBars.GAPS[i] == s.gap) gi = i; }
        choice(a, box, gl, gi, new Pick() { public void pick(int i) { s.gap = ReaderBars.GAPS[i]; render.run(); } });
        section(a, box, "分隔线");
        choice(a, box, new String[] { "没有", "有" }, s.sep ? 1 : 0, new Pick() { public void pick(int i) { s.sep = i == 1; render.run(); } });
        section(a, box, "文字颜色");
        choice(a, box, new String[] { "黑", "深灰", "灰" }, s.gray, new Pick() { public void pick(int i) { s.gray = i; render.run(); } });
        box.addView(Ui.text(a, "时间和电量只在翻页时更新，停在一页时页眉页脚不刷新。整条不要：显示设置里的“极简全屏”。", 12, false));
    }

    private static void barSection(final Activity a, LinearLayout box, String title, final ReaderBars.Bar bar,
                                   final ReaderBars.Scheme[] cur, final Runnable render, ReaderBars.Tr tr) {
        section(a, box, title);
        choice(a, box, new String[] { "显示", "隐藏" }, bar.on ? 0 : 1, new Pick() { public void pick(int i) {
            bar.on = i == 0;
            if (bar.on) ReaderBars.ensureDefaultCells(bar, bar == cur[0].head);
            render.run();
        } });
        if (!bar.on) return;
        for (int i = 0; i < 3; i++) {
            final int ci = i;
            List<String> c = bar.cells.get(i);
            StringBuilder lb = new StringBuilder(L.t(CELL_L[i]) + L.t("：") + " ");
            if (c.isEmpty()) lb.append(L.t("无"));
            for (int k = 0; k < c.size(); k++) { if (k > 0) lb.append(" · "); lb.append(ReaderBars.label(c.get(k), tr)); }
            LinearLayout r = row(a, box);
            TextView b = Ui.button(a, lb.toString(), 14, false, new View.OnClickListener() {
                @Override public void onClick(View v) { pickItems(a, L.t(title(bar, cur[0])) + " · " + L.t(CELL_L[ci]), bar.cells.get(ci), render); }
            });
            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            b.setSingleLine(true);
            b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            r.addView(b, weight());
        }
    }

    private static String title(ReaderBars.Bar bar, ReaderBars.Scheme s) { return bar == s.head ? "页眉" : "页脚"; }

    /** 一格放哪些：点一下加到末尾 / 再点去掉（显示顺序 = 点的先后），最多 6 项。 */
    private static void pickItems(final Activity a, String title, final List<String> cell, final Runnable after) {
        final Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(a, 20), dp(a, 10), dp(a, 20), dp(a, 10));
        root.addView(Ui.text(a, title, 22, true));
        root.addView(Ui.text(a, "点一下加上、再点去掉；一格里几项按点的先后排。", 13, false));
        PageScrollView sv = new PageScrollView(a);
        final LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        sv.addView(box);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        final Runnable[] fill = new Runnable[1];
        fill[0] = new Runnable() { @Override public void run() {
            box.removeAllViews();
            LinearLayout r = null;
            for (int i = 0; i <= ReaderBars.ITEMS.length; i++) {
                if (i % 2 == 0) r = row(a, box);
                if (i == ReaderBars.ITEMS.length) {
                    r.addView(Ui.button(a, "自定义文字…", 14, false, new View.OnClickListener() {
                        @Override public void onClick(View v) { customText(a, cell, fill[0]); }
                    }), weight());
                    break;
                }
                final String code = ReaderBars.ITEMS[i];
                int at = cell.indexOf(code);
                String lb = (at >= 0 ? (at + 1) + ". " : "") + L.t(ReaderBars.ITEM_L[i]);
                r.addView(Ui.button(a, lb, 14, at >= 0, new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (cell.contains(code)) cell.remove(code);
                        else if (cell.size() < 6) cell.add(code);
                        fill[0].run();
                    }
                }), weight());
            }
            for (int k = 0; k < cell.size(); k++) {
                final String code = cell.get(k);
                if (!code.startsWith(ReaderBars.TEXT)) continue;
                LinearLayout tr2 = row(a, box);
                tr2.addView(Ui.button(a, (k + 1) + ". " + ReaderBars.label(code, tr()) + L.t("（点一下去掉）"), 14, true, new View.OnClickListener() {
                    @Override public void onClick(View v) { cell.remove(code); fill[0].run(); }
                }), weight());
            }
        } };
        fill[0].run();
        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, dp(a, 8), 0, 0);
        btns.addView(Ui.button(a, "清空（无）", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { cell.clear(); fill[0].run(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        btns.addView(Ui.button(a, "好", 16, true, new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); after.run(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(btns);
        d.setOnCancelListener(new android.content.DialogInterface.OnCancelListener() {
            @Override public void onCancel(android.content.DialogInterface di) { after.run(); }
        });
        d.setContentView(root);
        d.show();
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private static void customText(final Activity a, final List<String> cell, final Runnable after) {
        final android.widget.EditText in = Ui.editText(a);
        in.setSingleLine(true);
        in.setTextSize(18);
        in.setTypeface(Fonts.typeface(a));
        in.setBackground(Blocks.plain(a));
        in.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
        new VeraDialog.Builder(a).title("自定义文字").view(in).negative("取消", null).positive("加上", new Runnable() { @Override public void run() {
            String t = in.getText().toString().replace('\n', ' ').trim();
            if (t.length() > 40) t = t.substring(0, 40);
            if (t.length() > 0 && cell.size() < 6) cell.add(ReaderBars.TEXT + t);
            after.run();
        } }).show();
    }

    private static void saveAs(final Activity a, final Host h, final ReaderBars.Scheme[] cur, final List<ReaderBars.Scheme> saved, final Runnable render) {
        final android.widget.EditText in = Ui.editText(a);
        in.setSingleLine(true);
        in.setTextSize(18);
        in.setTypeface(Fonts.typeface(a));
        in.setBackground(Blocks.plain(a));
        in.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
        in.setText(L.t("我的方案") + " " + (saved.size() + 1));
        new VeraDialog.Builder(a).title("方案名字").view(in).negative("取消", null).positive("保存", new Runnable() { @Override public void run() {
            String n = in.getText().toString().replace('\n', ' ').trim();
            if (n.length() == 0) return;
            if (n.length() > 24) n = n.substring(0, 24);
            ReaderBars.Scheme sc = cur[0].copy();
            sc.name = n;
            for (int i = saved.size() - 1; i >= 0; i--) if (n.equals(saved.get(i).name)) saved.remove(i);   // 同名覆盖
            while (saved.size() >= 12) saved.remove(0);
            saved.add(sc);
            h.prefs().edit().putString(SAVED_KEY, ReaderBars.serializeList(saved)).apply();
            cur[0].name = n;
            render.run();
        } }).show();
    }

    // ------------------------------------------------------------------ 小工具

    interface Pick { void pick(int i); }

    private static void choice(Activity a, LinearLayout box, String[] labels, int sel, final Pick p) {
        LinearLayout r = row(a, box);
        for (int i = 0; i < labels.length; i++) {
            final int k = i;
            r.addView(Ui.button(a, labels[i], 14, i == sel, new View.OnClickListener() {
                @Override public void onClick(View v) { p.pick(k); }
            }), weight());
        }
    }

    private static void section(Activity a, LinearLayout box, String s) {
        TextView t = Ui.text(a, s, 17, true);
        t.setPadding(0, dp(a, 10), 0, dp(a, 2));
        box.addView(t);
    }

    private static LinearLayout row(Context a, LinearLayout box) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        box.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return r;
    }

    private static LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1); }

    private static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static ReaderBars.Tr tr() { return new ReaderBars.Tr() { public String t(String zh) { return L.t(zh); } }; }

    /** 预览：一小页，上下是页眉页脚，中间几条灰线当正文（正文让出的高度和真分页一样算）。 */
    static final class Preview extends FrameLayout {
        final ReaderBarsView headV, footV;
        int[] pads = { 0, 0 };
        int margin;
        final Paint p = new Paint();

        Preview(Context c) {
            super(c);
            setWillNotDraw(false);
            headV = new ReaderBarsView(c, true);
            footV = new ReaderBarsView(c, false);
            addView(headV, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
            addView(footV, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
            p.setColor(0xFFBBBBBB);
        }

        void show(Host h, ReaderBars.Scheme s) {
            ReaderBars.State st = h.sample();
            ReaderBars.Tr tr = tr();
            for (ReaderBarsView v : new ReaderBarsView[] { headV, footV }) {
                v.configure(s, h.marginPx(), v.top ? h.headInset() : h.footInset());
                ReaderBars.Bar b = v.top ? s.head : s.foot;
                v.setTexts(ReaderBars.cell(b.cells.get(0), st, tr), ReaderBars.cell(b.cells.get(1), st, tr), ReaderBars.cell(b.cells.get(2), st, tr));
                v.setProgress(ReaderBars.progress(s, st), h.ticks());
                v.setVisibility(v.top ? (s.headVisible() ? VISIBLE : GONE) : (s.footVisible() ? VISIBLE : GONE));
            }
            pads = h.pads(s);
            margin = h.marginPx();
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            int m = margin;
            int lh = Math.round(14 * getResources().getDisplayMetrics().density);
            for (int y = pads[0] + lh / 2; y + lh <= getHeight() - pads[1]; y += lh * 3 / 2)
                c.drawRect(m, y, getWidth() - m, y + lh * 2 / 3, p);
        }
    }
}
