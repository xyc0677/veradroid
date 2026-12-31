package com.veradroid.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.RectShape;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 阅读小票（FB-317）：看书时用手势随时叫出来的一张小卡片——今天 / 本周 / 累计读了多久，电量，现在几点。
 * 盖在当前应用上面（透明主题，下面的书不重排），点哪里都收起。手势设置里把某个角 / 边设成“阅读小票”就能用。
 */
public class ReceiptActivity extends Activity {
    private int dp(int v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout root = new FrameLayout(this);
        root.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { finish(); } });

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(26), dp(22), dp(26), dp(20));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setStroke(dp(2), Color.BLACK);
        bg.setCornerRadius(dp(4));
        card.setBackground(bg);
        card.setClickable(true);
        card.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { finish(); } });

        TextView title = Ui.text(this, "阅读小票", 22, true);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        Fonts.title(title);
        card.addView(title);
        TextView when = Ui.text(this, L.dateFormat("yyyy-MM-dd  EEE  HH:mm").format(new Date()), 13, false);
        when.setGravity(Gravity.CENTER_HORIZONTAL);
        when.setPadding(0, dp(4), 0, 0);
        card.addView(when);
        card.addView(dash(), dashLp());

        String[] lines;
        try { lines = Stats.readingLines(this); } catch (Throwable t) { lines = new String[0]; }
        for (String l : lines) {
            int sp = l.indexOf(' ');
            row(card, sp > 0 ? l.substring(0, sp) : l, sp > 0 ? l.substring(sp + 1) : "");
        }
        long week = 0;
        try { week = Stats.weekMs(this); } catch (Throwable ignored) { }
        if (week > 0) row(card, "日均", Stats.shortDuration(week / 7));
        card.addView(dash(), dashLp());
        // 微信读书（R28）：单独一行，不和上面本机的统计相加（在微信读书 App 里读的时间本机也记了一份，加起来会重复）
        String wr = WeRead.weekHours(this);
        if (wr != null) {
            row(card, "微信读书本周", wr + " 小时（来自微信读书）");
            card.addView(dash(), dashLp());
        }

        int[] hb = null;
        try { hb = HostLink.hostBattery(); } catch (Throwable ignored) { }
        if (hb != null && hb[0] >= 0) row(card, "电量", hb[0] + "%" + (hb[1] == 1 ? " · 充电中" : ""));
        TextView foot = Ui.text(this, "点任意处收起", 12, false);
        foot.setGravity(Gravity.CENTER_HORIZONTAL);
        foot.setPadding(0, dp(14), 0, 0);
        card.addView(foot);

        int w = Math.min(getResources().getDisplayMetrics().widthPixels - dp(48), dp(420));
        root.addView(card, new FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        setContentView(root);
    }

    private void row(LinearLayout card, String k, String v) {
        LinearLayout r = new LinearLayout(this);
        r.setPadding(0, dp(6), 0, dp(6));
        TextView kt = Ui.text(this, k, 16, false);
        TextView vt = Ui.text(this, v, 16, true);
        vt.setGravity(Gravity.END);
        r.addView(kt, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(vt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(r);
    }

    /** 小票上的虚线 */
    private View dash() {
        View v = new View(this);
        ShapeDrawable d = new ShapeDrawable(new RectShape());
        d.getPaint().setColor(Color.BLACK);
        d.getPaint().setStyle(Paint.Style.STROKE);
        d.getPaint().setStrokeWidth(dp(2));
        d.getPaint().setPathEffect(new DashPathEffect(new float[] { dp(6), dp(5) }, 0));
        v.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        v.setBackground(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[] { d }) {
            @Override public void draw(android.graphics.Canvas c) {
                Paint p = d.getPaint();
                float y = getBounds().centerY();
                c.drawLine(getBounds().left, y, getBounds().right, y, p);
            }
        });
        return v;
    }

    private LinearLayout.LayoutParams dashLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        lp.topMargin = dp(12); lp.bottomMargin = dp(10);
        return lp;
    }
}
