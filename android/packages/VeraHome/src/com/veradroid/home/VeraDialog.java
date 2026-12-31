// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** All VeraDroid dialogs are drawn here: white paper, thin black frame, no Holo/Material. */
final class VeraDialog {
    interface OnPick { void onPick(int index); }

    static final class Builder {
        private final Activity a;
        private String title, message, negative, positive;
        private String[] items;
        private int selected = -1;
        private View extra;
        private OnPick pick;
        private Runnable negativeAction, positiveAction;
        private boolean positiveKeepOpen;

        Builder(Activity a) { this.a = a; }

        Builder title(String s) { title = L.t(s); return this; }
        Builder message(String s) { message = L.t(s); return this; }
        Builder view(View v) { extra = v; return this; }
        Builder items(String[] s, OnPick p) { items = L.t(s); pick = p; return this; }
        Builder selected(int i) { selected = i; return this; }
        /** 第十八轮：右上角“⋮”的菜单——贴着右上角往下掉的窄菜单（约半屏宽），不再是屏幕正中的大对话框。 */
        Builder dropdown() { dropdown = true; return this; }
        private boolean dropdown;
        Builder negative(String label, Runnable action) { negative = L.t(label, "按钮"); negativeAction = action; return this; }
        Builder positive(String label, Runnable action) { positive = L.t(label, "按钮"); positiveKeepOpen = false; positiveAction = action; return this; }
        Builder positive(String label, boolean keepOpen, Runnable action) { positive = L.t(label, "按钮"); positiveKeepOpen = keepOpen; positiveAction = action; return this; }

        Dialog show() {
            if (a == null || a.isFinishing() || a.isDestroyed()) return null;
            final EditText inputField = findEditText(extra);
            final Dialog d = new Dialog(a);
            d.requestWindowFeature(Window.FEATURE_NO_TITLE);
            d.setCanceledOnTouchOutside(inputField == null);

            final Runnable hideIme = inputField == null ? null : new Runnable() {
                @Override public void run() {
                    InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null && inputField.getWindowToken() != null) {
                        imm.hideSoftInputFromWindow(inputField.getWindowToken(), 0);
                    }
                    inputField.clearFocus();
                }
            };

            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(24), dp(22), dp(24), dp(18));
            if (hideIme != null) {
                box.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { hideIme.run(); }
                });
            }
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.WHITE);
            bg.setStroke(Blocks.stroke(a), Color.BLACK);
            bg.setCornerRadius(Blocks.radius(a));
            box.setBackground(bg);
            // 方块风格：对话框也是直角双线框 + 投影，选项是直角框，选中的黑底
            final boolean blk = Blocks.on(a);
            if (blk) {
                box.setBackground(Blocks.frameDouble(a));
                box.setPadding(dp(24), dp(22), dp(24) + Blocks.shade(a), dp(18) + Blocks.shade(a));
            }
            if (dropdown) { int sh = blk ? Blocks.shade(a) : 0; box.setPadding(dp(18), dp(4), dp(18) + sh, dp(4) + sh); }

            if (title != null && title.length() > 0) {
                TextView t = Ui.text(a, title, 23, false);   // 第八轮：对话框标题用宋体
                Fonts.title(t);
                t.setPadding(0, 0, 0, dp(8));
                box.addView(t);
            }

            LinearLayout body = new LinearLayout(a);
            body.setOrientation(LinearLayout.VERTICAL);
            if (message != null && message.length() > 0) {
                TextView m = Ui.text(a, message, 16, false);
                m.setTextColor(Color.BLACK);   // 只用纯黑白（以前经典风格是深灰字，墨水屏上发虚）
                m.setLineSpacing(0, 1.15f);
                m.setPadding(0, dp(4), 0, dp(12));
                body.addView(m);
            }
            if (extra != null) {
                // 闪烁的光标会让墨水屏每 0.5 秒刷一小块：普通 EditText 关掉系统闪烁光标，EinkEditText 自带静态不闪烁光标
                if (extra instanceof EditText) ((EditText) extra).setCursorVisible(false);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = dp(12);
                body.addView(extra, lp);
            }
            if (items != null) {
                // 选项是一张列表：行与行之间 1 像素细线，选中的那一项粗体 + 右边一个对勾。
                // 以前每一项一个框、选中的整块黑底白字，一屏选项全是框，选中项又是一大块黑（翻开对话框时要刷一大片）
                for (int i = 0; i < items.length; i++) {
                    final int at = i;
                    LinearLayout r = new LinearLayout(a);
                    r.setOrientation(LinearLayout.HORIZONTAL);
                    r.setGravity(Gravity.CENTER_VERTICAL);
                    r.setMinimumHeight(dp(52));
                    r.setPadding(dp(4), dp(8), dp(4), dp(8));
                    TextView b = Ui.text(a, items[i], 17, i == selected);
                    b.setGravity(Gravity.CENTER_VERTICAL);
                    r.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                    if (i == selected) {
                        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(20), dp(20));
                        cp.leftMargin = dp(12);
                        r.addView(new Icons.IconView(a, Icons.Kind.CHECK), cp);
                    }
                    r.setClickable(true);
                    r.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            d.dismiss();
                            if (pick != null) pick.onPick(at);
                        }
                    });
                    Ui.fast(r);
                    if (i > 0) body.addView(Ui.rule(a, Blocks.hairline(a), Color.BLACK));
                    body.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
            }

            final int maxBodyH = Math.max(dp(160), (int) (a.getResources().getDisplayMetrics().heightPixels * 0.65f));
            final PageScrollView sv = new PageScrollView(a) {
                @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                    int mode = MeasureSpec.getMode(heightMeasureSpec);
                    int size = MeasureSpec.getSize(heightMeasureSpec);
                    int cap = (mode == MeasureSpec.UNSPECIFIED) ? maxBodyH : Math.min(size, maxBodyH);
                    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST));
                }
            };
            sv.setBackgroundColor(Color.TRANSPARENT);
            sv.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            final LinearLayout pager = new LinearLayout(a);
            pager.setOrientation(LinearLayout.HORIZONTAL);
            pager.setGravity(Gravity.CENTER_VERTICAL);
            pager.setPadding(0, dp(8), 0, 0);
            pager.setVisibility(View.GONE);
            final TextView pageInfo = Ui.text(a, "", 14, false);
            pageInfo.setGravity(Gravity.CENTER);
            // 上一页 / 下一页画成矢量箭头：以前是文字 ▲ ▼，经典风格用用户选的系统字体，很多字体里没有这两个字，显示成方框（#126，KT7）
            final View prevBtn = pageButton(a, Icons.Kind.CHEV_U, blk, new View.OnClickListener() {
                @Override public void onClick(View v) { if (sv.page(-1)) sv.firePage(); }
            });
            final View nextBtn = pageButton(a, Icons.Kind.CHEV_D, blk, new View.OnClickListener() {
                @Override public void onClick(View v) { if (sv.page(1)) sv.firePage(); }
            });
            pager.addView(prevBtn);
            pager.addView(pageInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            pager.addView(nextBtn);
            box.addView(pager, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            final Runnable syncPager = new Runnable() {
                @Override public void run() {
                    int pages = sv.pages();
                    boolean multi = pages > 1;
                    int vis = multi ? View.VISIBLE : View.GONE;
                    if (pager.getVisibility() != vis) pager.setVisibility(vis);
                    if (multi) {
                        int cur = sv.currentPage();
                        String label = cur + " / " + pages;
                        if (!label.contentEquals(pageInfo.getText())) pageInfo.setText(label);
                        prevBtn.setEnabled(cur > 1);
                        nextBtn.setEnabled(cur < pages);
                    }
                }
            };
            sv.setOnPage(syncPager);
            sv.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    sv.post(syncPager);
                }
            });

            if (negative != null || positive != null) {
                LinearLayout row = new LinearLayout(a);
                row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(14), 0, 0);
                if (hideIme != null) {
                    View kb = Ui.button(a, "收起键盘", 15, false, new View.OnClickListener() {
                        @Override public void onClick(View v) { hideIme.run(); }
                    });
                    if (blk) kb.setBackground(Blocks.plain(a));
                    ((LinearLayout.LayoutParams) kb.getLayoutParams()).leftMargin = 0;
                    row.addView(kb);
                    row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1));
                }
                if (negative != null) {
                    View b = Ui.button(a, negative, 16, false, new View.OnClickListener() {
                        @Override public void onClick(View v) { if (hideIme != null) hideIme.run(); d.dismiss(); if (negativeAction != null) negativeAction.run(); }
                    });
                    if (blk) b.setBackground(Blocks.plain(a));
                    row.addView(b);
                }
                if (positive != null) {
                    View b = Ui.button(a, positive, 16, true, new View.OnClickListener() {
                        @Override public void onClick(View v) { if (hideIme != null) hideIme.run(); if (!positiveKeepOpen) d.dismiss(); if (positiveAction != null) positiveAction.run(); }
                    });
                    if (blk) b.setBackground(Blocks.plainFilled(a));
                    row.addView(b);
                }
                box.addView(row);
            }

            d.setContentView(box);
            // #523/#524：先配好 Window 位置、宽度、无动画、无灰暗蒙层再 show()，
            // 避免墨水屏先在屏幕中央带暗背景/进场动画画一帧、再跳到右上角重画造成叠影与卡顿。
            Window w = d.getWindow();
            if (w != null) {
                View dc = d.findViewById(android.R.id.content);
                if (dc instanceof android.widget.FrameLayout) ((android.widget.FrameLayout) dc).setForeground(null);
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setWindowAnimations(0);
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);   // 墨水屏不压暗背景，黑框已经够清楚
                int width = (int) (a.getResources().getDisplayMetrics().widthPixels * (dropdown ? 0.5 : 0.86));
                if (dropdown) width = Math.max(width, dp(260));
                w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (dropdown) {
                    w.setGravity(Gravity.TOP | Gravity.END);
                    WindowManager.LayoutParams lp = w.getAttributes();
                    lp.x = dp(10);
                    lp.y = dp(64);
                    w.setAttributes(lp);
                } else if (inputField != null) {
                    w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
                    w.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                    WindowManager.LayoutParams lp = w.getAttributes();
                    lp.y = dp(24);
                    w.setAttributes(lp);
                } else {
                    w.setGravity(Gravity.CENTER);
                }
            }
            if (dropdown) {
                HostLink.epdHint(600, 15);
                d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(android.content.DialogInterface dialog) {
                        HostLink.epdHint(600, 15);
                    }
                });
            }
            d.show();
            return d;
        }

        private static EditText findEditText(View v) {
            if (v instanceof EditText) return (EditText) v;
            if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    EditText found = findEditText(vg.getChildAt(i));
                    if (found != null) return found;
                }
            }
            return null;
        }

        private int dp(int v) { return Ui.dp(a, v); }
    }

    /** 翻页小按钮：方框里一个画出来的箭头（不靠字体里有没有 ▲ ▼）；到头了变灰。 */
    static View pageButton(Context c, Icons.Kind k, boolean blk, View.OnClickListener l) {
        android.widget.FrameLayout f = new android.widget.FrameLayout(c) {
            android.graphics.drawable.Drawable bg;
            // 到头了整个按钮都不显示（箭头和外框一起藏，位置照留）：以前只藏箭头，剩一个空的圆角框，像坏了的按钮（走查 12-23 v26）
            @Override public void setEnabled(boolean e) {
                super.setEnabled(e);
                View k = getChildAt(0);
                if (k != null) k.setVisibility(e ? View.VISIBLE : View.INVISIBLE);
                if (bg == null && getBackground() != null) bg = getBackground();
                android.graphics.drawable.Drawable want = e ? bg : null;
                if (getBackground() != want) setBackground(want);
            }
        };
        f.setBackground(blk ? Blocks.plain(c) : Ui.frame(c, false));
        int s = Ui.dp(c, 20);
        f.addView(new Icons.IconView(c, k), new android.widget.FrameLayout.LayoutParams(s, s, Gravity.CENTER));
        f.setClickable(true);
        f.setOnClickListener(l);
        Ui.fast(f);
        f.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(c, 56), Ui.dp(c, blk ? 48 : 44)));
        return f;
    }
}
