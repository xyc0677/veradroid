package com.veradroid.home;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Map;

/**
 * 下拉面板（Panel / BlocksPanel）里点“手机管理”打开后，在那排开关下面出的一张小卡片：地址 + PIN，
 * {@link #SHOW_MS} 毫秒后自己收起；点卡片进完整的手机管理页（二维码、已收到几本）。反馈 #402（PW3）：
 * 以前一点就整页跳进手机管理页，只是想看一眼地址也得再退出来。
 *
 * 墨水屏：没有动画、不倒计时（每秒改字就每秒刷一次），只在地址从“正在获取”变成真地址时改一次字。
 */
final class XferPop extends LinearLayout {
    static final int SHOW_MS = 10000;
    private static final int POLL_MS = 1000;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final TextView head, url, pin;
    private final Runnable onOpen;
    private long until;

    /** onOpen：点卡片时（收起面板 + 打开手机管理页由调用方做）。 */
    XferPop(Context c, Runnable onOpen) {
        super(c);
        this.onOpen = onOpen;
        setOrientation(VERTICAL);
        setBackground(Blocks.frame(c));
        int p = Ui.dp(c, 12);
        setPadding(p, Ui.dp(c, 8), p + Blocks.shade(c), Ui.dp(c, 10) + Blocks.shade(c));
        LinearLayout top = new LinearLayout(c);
        top.setGravity(Gravity.CENTER_VERTICAL);
        head = Ui.text(c, "手机管理已打开", 14, true);
        top.addView(head, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        TextView more = Ui.text(c, "二维码 ›", 13, false);
        top.addView(more);
        addView(top);
        url = Ui.text(c, "", 20, true);
        url.setTextColor(Color.BLACK);
        url.setSingleLine(true);
        url.setPadding(0, Ui.dp(c, 4), 0, 0);
        addView(url);
        pin = Ui.text(c, "", 20, true);
        pin.setTextColor(Color.BLACK);
        addView(pin);
        setClickable(true);
        setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { hide(); if (XferPop.this.onOpen != null) XferPop.this.onOpen.run(); }
        });
        setVisibility(GONE);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (getVisibility() != VISIBLE) return;
            long left = until - android.os.SystemClock.uptimeMillis();
            if (left <= 0 || !Transfer.get(getContext()).running()) { hide(); return; }
            paint();                 // 只在地址拿到 / 变了时改字
            h.postDelayed(this, Math.min(POLL_MS, left));
        }
    };

    /** 显示（再点一次重新计时）。 */
    void show() {
        paint();
        until = android.os.SystemClock.uptimeMillis() + SHOW_MS;
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
        h.removeCallbacks(tick);
        h.postDelayed(tick, POLL_MS);
    }

    void hide() {
        h.removeCallbacks(tick);
        if (getVisibility() != GONE) setVisibility(GONE);
    }

    boolean showing() { return getVisibility() == VISIBLE; }

    @Override protected void onDetachedFromWindow() { h.removeCallbacks(tick); super.onDetachedFromWindow(); }

    private void paint() {
        Transfer t = Transfer.get(getContext());
        Map<String, String> st = HostLink.kv(HostLink.CTL + "status");
        String a = address(st.get("lanip"), st.get("ip"), t.port());
        set(url, a.length() == 0 ? L.t("正在获取 Wi-Fi 地址…（先连上 Wi-Fi）") : a);
        set(pin, "PIN  " + t.pin());
    }

    /** http://地址:端口；没有地址返回 ""（lanip 优先，和手机管理页一样）。 */
    static String address(String lanip, String ip, int port) {
        String v = lanip != null && lanip.trim().length() > 0 ? lanip.trim() : ip != null ? ip.trim() : "";
        return v.length() == 0 ? "" : "http://" + v + ":" + port;
    }

    private static void set(TextView v, String s) { if (!s.contentEquals(v.getText())) v.setText(s); }

    /** 打开完整的手机管理页。 */
    static void openPage(Context c) {
        c.startActivity(new Intent(c, TransferActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
}
