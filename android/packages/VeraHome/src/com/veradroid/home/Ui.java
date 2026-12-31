// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.Layout;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Plain black-and-white widgets for the e-ink panel: thin black frames, pressed = inverted, no shadows or ripples. */
final class Ui {
    /** 时间格式：设置 → 外观里可以选 12 小时制（默认 24 小时）。 */
    static String clockPattern(Context c) {
        try {
            android.content.SharedPreferences p = Store.prefs(c, "home");
            boolean is12 = p.contains("clock12") ? p.getBoolean("clock12", false) : !android.text.format.DateFormat.is24HourFormat(c);
            return is12 ? "a h:mm" : "HH:mm";
        } catch (Throwable t) { return "HH:mm"; }
    }
    static String clock(Context c) {
        return L.dateFormat(clockPattern(c)).format(new java.util.Date());
    }

    private Ui() { }

    /**
     * 后台线程（扫书库、读应用列表、解码图标 / 封面 / 壁纸……）一开始调一下：降成后台优先级。单核的老机型（PW4 i.MX6SLL）上
     * 后台线程和主线程同优先级时各分一半 CPU，主页的第一帧和点按后的重画都要多等一倍；降下来以后主线程闲着时它照样全速跑。
     */
    /** 单核机型（PW4 i.MX6SLL、KT4 等）：主线程上能省的预先工作（预搭设置页之类）少做一些。 */
    static final boolean ONE_CORE = Runtime.getRuntime().availableProcessors() <= 1;

    static void lowPriority() {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); } catch (Throwable ignored) { }
    }

    /** 后台优先级的单线程执行器（{@link #lowPriority}）。 */
    static java.util.concurrent.ExecutorService lowExecutor(final String name) {
        return java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
            @Override public Thread newThread(final Runnable r) {
                Thread t = new Thread(new Runnable() { @Override public void run() { lowPriority(); r.run(); } }, name);
                t.setDaemon(true);
                return t;
            }
        });
    }

    static int dp(Context c, int v) { return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f); }

    private static final float[] UI_SCALE = { 0.85f, 1.0f, 1.2f };

    /** 正在画的那张首页卡片自己的大小（FB-315：每张卡片单独调大小，长按卡片 › 卡片大小）；不在画卡片时是 1。只在主线程用。 */
    static float cardScale = 1.0f;

    static float uiScale(Context c) {
        if (c == null) return cardScale;
        try {
            int i = Store.prefs(c, "home").getInt("size", 1);
            return UI_SCALE[Math.max(0, Math.min(UI_SCALE.length - 1, i))] * cardScale;
        } catch (Throwable t) {
            return 1.0f;
        }
    }

    /**
     * 文字只用一套字号：小注 13（以前 12–13）、说明 14、正文 / 行标题 16（以前 15–17）、小标题 18（以前 18–20）。
     * 以前每个页面各写各的，同一类说明文字这页 13、那页 15，行标题 15 / 16 / 17 都有。12 以下的角标和 21 以上的
     * 页标题、大数字是特意的，不动。
     */
    static final float T_CAPTION = 13f, T_NOTE = 14f, T_BODY = 16f, T_SUB = 18f;
    static float textSp(float sp) {
        if (sp < 11.5f || sp > 20.5f) return sp;
        if (sp < 13.5f) return T_CAPTION;
        if (sp < 14.5f) return T_NOTE;
        if (sp < 17.5f) return T_BODY;
        return T_SUB;
    }

    static TextView text(Context c, String s, float sp, boolean bold) {
        TextView t = new TextView(c);
        t.setText(L.t(s));
        t.setTextSize(textSp(sp) * uiScale(c));
        t.setTextColor(Color.BLACK);
        Fonts.apply(t, bold);
        return t;
    }

    static Drawable frame(Context c, boolean filled) {
        // 方块风格：直角黑框（墨水屏上不画按下状态，见 fast()），和 Blocks 的控件一样
        // 第十轮：经典风格的按钮也是胶囊形（和方块风格同一个外形；经典仍保留按下反色）
        if (Blocks.on(c)) return filled ? Blocks.plainFilled(c) : Blocks.plain(c);
        if (!LaunchGuard.safe) {
            StateListDrawable sl = new StateListDrawable();
            sl.addState(new int[] { android.R.attr.state_pressed }, filled ? Blocks.plain(c) : Blocks.plainFilled(c));
            sl.addState(new int[] {}, filled ? Blocks.plainFilled(c) : Blocks.plain(c));
            return sl;
        }
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(filled ? Color.BLACK : Color.WHITE);
        normal.setStroke(Blocks.stroke(c), Color.BLACK);
        normal.setCornerRadius(Blocks.radius(c));   // 和方块风格同一套线宽和圆角
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(filled ? Color.WHITE : Color.BLACK);
        pressed.setStroke(Blocks.stroke(c), Color.BLACK);
        pressed.setCornerRadius(Blocks.radius(c));
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] { android.R.attr.state_pressed }, pressed);
        s.addState(new int[] {}, normal);
        return s;
    }

    /** 按钮只用两档字号：紧凑的（以前写 13–15）一律 15，普通的（16–18）一律 17；更大的是特意放大的，不动。
     *  以前各页面各写各的 13 / 14 / 15 / 16 / 17 / 18，同样的“返回”“刷新”在不同页面大小不一。 */
    static final float BTN_SMALL = 15f, BTN = 17f;
    static float buttonSp(float sp) { return sp <= 15.5f ? BTN_SMALL : sp <= 18.5f ? BTN : sp; }

    /** 开 / 关一律用开关控件（方块风格 Blocks.Switch，经典风格 Icons.Toggle），不再用写着“开 / 已关闭”的按钮。 */
    static View switchView(Context c, boolean on, Icons.Toggle.Listener l) {
        return Blocks.on(c) ? new Blocks.Switch(c, on, l) : new Icons.Toggle(c, on, l);
    }
    static void setSwitch(View v, boolean on) {
        if (v instanceof Blocks.Switch) ((Blocks.Switch) v).set(on);
        else if (v instanceof Icons.Toggle) ((Icons.Toggle) v).set(on);
    }

    /** 开机直启用不了的原因（宿主 status 里的 directbootwhy） */
    static String directBootWhy(String why) {
        if ("noframework".equals(why)) return "这台 Kindle 缺原生界面的启动配置";
        if ("noscript".equals(why)) return "缺开机直启脚本，先“检查更新”更新一次";
        if ("oldfw".equals(why)) return "Kindle 固件太旧（5.16.2 及以前），先把 Kindle 固件升级到 5.16.3 或更新再用";
        return "所需工具没有执行权限，先更新一次系统";
    }

    /** 列表右边一列按钮的宽度：这几个字样里最宽的那个放得下（日文“インストール”在 104dp 里会截掉最后一个字），最窄 minDp，最宽占屏幕四成。 */
    static int btnCol(Context c, int minDp, String... labels) {
        int w = dp(c, minDp);
        for (String s : labels) {
            TextView b = Blocks.on(c) ? Blocks.button(c, s, true, null) : button(c, s, 15, true, null);   // 实心的字更粗，按它量
            b.setSingleLine(true);
            b.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
            w = Math.max(w, b.getMeasuredWidth() + dp(c, 2));
        }
        return Math.min(w, c.getResources().getDisplayMetrics().widthPixels * 2 / 5);
    }

    static Button button(Context c, String label, float sp, boolean filled, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(L.t(label, "按钮"));
        b.setTextSize(buttonSp(sp) * uiScale(c));   // 和 Ui.text 一样跟着“界面大小”走（以前按钮不放大，字放大了按钮没变）
        // 两种样式同一个规矩：实心的主按钮粗体（黑底白字用常规体在墨水屏上发虚），描边按钮常规体。
        // 以前方块样式下这里一律粗体、经典一律常规，同一个弹窗换个样式字重就不一样（Blocks.button 早就是这个规矩）。
        Fonts.apply(b, filled);
        b.setAllCaps(false);
        b.setMinWidth(dp(c, 56));
        b.setMinimumWidth(dp(c, 56));
        b.setMinHeight(dp(c, 44));
        b.setMinimumHeight(dp(c, 44));
        b.setPadding(dp(c, 14), dp(c, 6), dp(c, 14), dp(c, 6));
        int idle = filled ? Color.WHITE : Color.BLACK, press = filled ? Color.BLACK : Color.WHITE;
        b.setTextColor(new ColorStateList(new int[][] { { android.R.attr.state_pressed }, {} }, new int[] { press, idle }));
        b.setBackground(frame(c, filled));
        if (Blocks.on(c)) { b.setTextColor(idle); b.setMinHeight(dp(c, 48)); b.setMinimumHeight(dp(c, 48)); }
        if (l != null) b.setOnClickListener(l);
        fast(b);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(c, 8);
        b.setLayoutParams(lp);
        return b;
    }

    /**
     * 点按在抬手时立刻生效，不先画“按下”状态：墨水屏上按下高亮是多出来的一帧（显示桥还要为这块小变化等 70 ms），
     * 以前的流程是 按下→高亮帧→抬起→（排队）点击→新页面。可以长按的控件不动，仍走系统的处理。
     * 手指移出控件（或被外面的滚动接管）就不算点击。
     */
    static void fast(View v) { fast(v, false); }

    static void fast(final View v, final boolean disallowParent) {
        final int slop = android.view.ViewConfiguration.get(v.getContext()).getScaledTouchSlop();
        final int longMs = android.view.ViewConfiguration.getLongPressTimeout();
        v.setOnTouchListener(new View.OnTouchListener() {
            private boolean armed, longFired;
            private final Runnable longRun = new Runnable() {
                @Override public void run() {
                    if (armed && v.isAttachedToWindow()) {
                        longFired = true;
                        armed = false;
                        v.performLongClick();
                    }
                }
            };
            @Override public boolean onTouch(View view, android.view.MotionEvent e) {
                if (!view.isEnabled()) return false;
                switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    if (disallowParent && view.getParent() != null) view.getParent().requestDisallowInterceptTouchEvent(true);
                    armed = true;
                    longFired = false;
                    Perf.touch(e);
                    if (view.isLongClickable()) view.postDelayed(longRun, longMs);
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (e.getX() < -slop || e.getY() < -slop || e.getX() > view.getWidth() + slop || e.getY() > view.getHeight() + slop) {
                        view.removeCallbacks(longRun);
                        armed = false;
                    }
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                    view.removeCallbacks(longRun);
                    if (armed && !longFired) { armed = false; clickAfterDispatch(view); }
                    return true;
                default:
                    view.removeCallbacks(longRun);
                    armed = false;
                    return true;
                }
            }
        });
    }

    /**
     * 抬手的点按排到这次触摸分发之后再执行（和系统 View.onTouchEvent 的 PerformClick 一样 post 出去）。
     * 点按常常重搭页面（removeAllViews / 换页）：在分发途中同步改控件树，ViewGroup 正在遍历的 TouchTarget 会指向已回收的
     * 对象，resetCancelNextUpFlag 空指针，主页崩溃（KT5 上有卡住的第二个触点时）。只是往后排一条消息，不会变慢。
     */
    static void clickAfterDispatch(final View v) {
        if (!v.post(new Runnable() { @Override public void run() { if (v.isAttachedToWindow()) v.performClick(); } })) v.performClick();
    }

    static View rule(Context c, int px, int color) {
        View v = new View(c);
        v.setBackgroundColor(color);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px));
        return v;
    }

    /**
     * E-ink friendly EditText: disables Android's 500 ms blinking cursor (zero idle EPD refreshes)
     * and draws a crisp static solid-black insertion caret whenever focused.
     */
    static final class EinkEditText extends EditText {
        private final Paint caret = new Paint();

        EinkEditText(Context c) {
            super(c);
            setCursorVisible(false);
            caret.setColor(Color.BLACK);
            caret.setStyle(Paint.Style.FILL);
            caret.setAntiAlias(false);
        }

        @Override protected void onSelectionChanged(int selStart, int selEnd) {
            super.onSelectionChanged(selStart, selEnd);
            invalidate();
        }

        @Override protected void onFocusChanged(boolean focused, int direction, android.graphics.Rect previouslyFocusedRect) {
            super.onFocusChanged(focused, direction, previouslyFocusedRect);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!isFocused() || !isEnabled()) return;
            int start = getSelectionStart(), end = getSelectionEnd();
            if (start < 0 || start != end) return;
            Layout layout = getLayout();
            if (layout == null) return;
            int len = getText() == null ? 0 : getText().length();
            if (start > len) start = len;
            int line = layout.getLineForOffset(start);
            float cw = Math.max(2f, dp(getContext(), 2));
            float x = getCompoundPaddingLeft() + layout.getPrimaryHorizontal(start);
            int minX = getScrollX() + getCompoundPaddingLeft();
            int maxX = getScrollX() + getWidth() - getCompoundPaddingRight() - (int) Math.ceil(cw);
            if (maxX >= minX) {
                if (x < minX) x = minX;
                else if (x > maxX) x = maxX;
            }
            int topPad = getExtendedPaddingTop();
            int vSpace = getHeight() - topPad - getExtendedPaddingBottom();
            int vGrav = getGravity() & android.view.Gravity.VERTICAL_GRAVITY_MASK;
            int vOff = 0;
            if (vGrav == android.view.Gravity.BOTTOM) vOff = Math.max(0, vSpace - layout.getHeight());
            else if (vGrav == android.view.Gravity.CENTER_VERTICAL) vOff = Math.max(0, (vSpace - layout.getHeight()) / 2);
            float top = topPad + vOff + layout.getLineTop(line) + 1f;
            float bot = topPad + vOff + layout.getLineBottom(line) - 1f;
            if (bot <= top + 4f) bot = top + Math.max(12f, getTextSize());
            canvas.drawRect(x, top, x + cw, bot, caret);
        }
    }

    static EditText editText(Context c) {
        return new EinkEditText(c);
    }
}
