package com.veradroid.home;

import android.app.Activity;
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
import android.widget.TextView;

/**
 * 导书几页（ImportActivity / RemoteBrowserActivity / DlQueueActivity / AlistGuideActivity）共用的骨架：
 * 标题、状态行、可整页翻的列表、底部按钮条；经典 / 方块两种风格都由 Blocks.restyle 处理（同 InboxActivity、HomeLibraryActivity）。
 */
abstract class ImportBase extends Activity {
    final Handler ui = new Handler(Looper.getMainLooper());
    LinearLayout page, list, actions;
    TextView titleView, status;

    void frame(String title, View.OnClickListener back) {
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(16), dp(8), dp(16), dp(8));
        setContentView(page);
        titleView = Ui.text(this, title, 30, true);
        titleView.setPadding(0, dp(8), 0, dp(4));
        page.addView(titleView);
        status = Ui.text(this, "", 14, false);
        status.setPadding(0, dp(4), 0, dp(6));
        page.addView(status);
        PageScrollView sv = new PageScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(6), 0, dp(2));
        actions.addView(Ui.button(this, "返回", 16, false, back != null ? back : new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    }

    /** 底部再加一个按钮（frame 之后、finishFrame 之前）。 */
    View action(String label, boolean filled, View.OnClickListener l) {
        View b = Ui.button(this, label, 16, filled, l);
        actions.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return b;
    }

    void finishFrame(String en) {
        page.addView(actions);
        Blocks.restyle(this, page, titleView, actions, en);
    }

    void setTitle2(String s) { if (titleView != null && titleView.getParent() != null) titleView.setText(L.t(s)); }

    TextView section(String s) {
        TextView t = Ui.text(this, s, 14, true);
        t.setPadding(0, dp(16), 0, dp(2));
        if (Blocks.on(this)) Blocks.label(t);
        list.addView(t);
        return t;
    }

    /** 一行：标题 + 灰色小字（可空）+ 右边可选控件；点整行 = l。返回外层（带分隔线）。 */
    View row(String title, String sub, View right, View.OnClickListener l, View.OnLongClickListener lc) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(11), 0, dp(11));
        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(this, title, 18, false);
        t.setTextColor(Color.BLACK);
        txt.addView(t);
        if (sub != null && sub.length() > 0) {
            TextView s = Ui.text(this, sub, 13, false);
            s.setPadding(0, dp(2), 0, 0);
            txt.addView(s);
        }
        r.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (right != null) r.addView(right);
        if (l != null) { r.setClickable(true); r.setOnClickListener(l); }
        if (lc != null) r.setOnLongClickListener(lc);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(r);
        View rule = new View(this);
        rule.setBackgroundColor(Color.BLACK);
        wrap.addView(rule, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        list.addView(wrap);
        return wrap;
    }

    TextView para(String s) {
        TextView t = Ui.text(this, s, 15, false);
        t.setTextColor(Color.BLACK);
        t.setPadding(0, dp(4), 0, dp(6));
        t.setLineSpacing(0, 1.15f);
        list.addView(t);
        return t;
    }

    EditText field(LinearLayout box, String hint, String val, boolean secret) {
        TextView l = Ui.text(this, hint, 14, false);
        l.setPadding(0, dp(8), 0, dp(2));
        box.addView(l);
        EditText e = Ui.editText(this);
        e.setSingleLine(true);
        e.setText(val);
        e.setInputType(secret ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
            : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return e;
    }

    int dp(int v) { return Ui.dp(this, v); }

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

    @Override protected void onCreate(Bundle b) { super.onCreate(b); }
}
