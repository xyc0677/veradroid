package com.veradroid.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Map;

/**
 * 首页“电量”卡片（R65 / #468，群友在 Oasis 1 上自己做了个皮套电量小部件，做成内置卡片）。
 *
 * Oasis 1 的充电皮套有自己的电池（sysfs soda_fg，docs/prior-art.md）。容器里那份 capacity 被电量镜像盖成了主机电量，
 * 所以由宿主读原始 sysfs，写进 $X/ctl/batt 的 cover=（host/&#42;/boot/lib/status.sh status_cover_lines）。
 * 有 cover= 就画“主机 / 皮套”两根电量条；没有就一根电量条 + 按 battery.log 估的续航（数据不够不写）。
 *
 * 墨水屏：黑白，不整卡重搭。桌面每分钟的 tick 调 {@link #refresh}，只有电量变 ≥1%、皮套电量 / 充电状态变了，
 * 或者离上次过了 10 分钟才去读记录、改字，字和条没变就不动控件（不触发重绘）。
 */
final class BatteryCard extends LinearLayout {
    static final String ID = "battery";

    private final TextView mainLabel, mainPct, coverPct, note;
    private final Bar mainBar, coverBar;
    private final LinearLayout coverRow;
    private long lastAt;
    private int lastPct = -2, lastCover = -2;
    private boolean lastChg;

    BatteryCard(Context c, View head) {
        super(c);
        setOrientation(VERTICAL);
        if (head != null) addView(head);
        LinearLayout r1 = row(c);
        mainLabel = label(c, "主机");
        mainBar = new Bar(c);
        mainPct = pct(c);
        r1.addView(mainLabel); r1.addView(mainBar, Blocks.weight(1)); r1.addView(mainPct);
        addView(r1, Blocks.match());
        coverRow = row(c);
        coverBar = new Bar(c);
        coverPct = pct(c);
        coverRow.addView(label(c, "皮套")); coverRow.addView(coverBar, Blocks.weight(1)); coverRow.addView(coverPct);
        addView(coverRow, Blocks.match());
        note = Ui.text(c, "", 14, false);
        note.setPadding(0, Ui.dp(c, 2), 0, Ui.dp(c, 8));
        addView(note, Blocks.match());
        refresh(true);
    }

    private static LinearLayout row(Context c) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(c, 10), 0, Ui.dp(c, 4));
        return r;
    }

    private static TextView label(Context c, String s) {
        TextView t = Ui.text(c, s, 15, false);
        t.setMinWidth(Ui.dp(c, 44));
        t.setPadding(0, 0, Ui.dp(c, 10), 0);
        return t;
    }

    private static TextView pct(Context c) {
        TextView t = Ui.text(c, "", 20, true);
        t.setMinWidth(Ui.dp(c, 64));
        t.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        return t;
    }

    private static void set(TextView t, String s) { if (!s.contentEquals(t.getText())) t.setText(s); }
    private static void vis(View v, boolean on) { int x = on ? VISIBLE : GONE; if (v.getVisibility() != x) v.setVisibility(x); }

    /** 每分钟 tick / 回到首页时调。force = 刚搭好时。 */
    void refresh(boolean force) {
        Map<String, String> b = HostLink.kv(HostLink.CTL + "batt");
        int[] hb = HostLink.hostBattery();
        int pct = hb != null ? hb[0] : -1;
        boolean chg = hb != null && hb[1] == 1;
        if (hb == null) {   // 宿主没写 ctl/batt（模拟器 / 老宿主）：退回 Android 自己的电量
            try { Map<String, String> s = HostLink.status(getContext()); pct = Integer.parseInt(s.get("battery").trim()); chg = "1".equals(s.get("charging")); }
            catch (Throwable ignored) { }
        }
        int cover = -1;
        try { cover = Integer.parseInt(String.valueOf(b.get("cover")).trim()); } catch (Throwable ignored) { }
        if (cover > 100) cover = -1;
        long now = System.currentTimeMillis();
        if (!force && !BatteryEstimate.due(lastAt, lastPct, lastCover, lastChg, pct, cover, chg, now)) return;
        lastAt = now; lastPct = pct; lastCover = cover; lastChg = chg;

        boolean hasCover = cover >= 0;
        vis(mainLabel, hasCover);   // 只有一块电池时不写行名（卡片标题已经是“电量”）
        set(mainLabel, L.t("主机"));
        set(mainPct, pct >= 0 ? pct + "%" : "—");
        mainBar.set(pct);
        vis(coverRow, hasCover);
        if (hasCover) { set(coverPct, cover + "%"); coverBar.set(cover); }
        String n = null;
        if (chg) n = L.t("正在充电");
        else if (!hasCover) {   // 有皮套时两块电池一起放电，单看主机的记录估不准：不写续航
            String[] l = BatteryEstimate.label(BatteryEstimate.hoursLeft(
                BatteryEstimate.parse(readLog()), pct, false, now / 1000));
            if (l != null) n = l.length > 1 ? L.f(l[0], l[1]) : L.t(l[0]);
            // #555：记录还不够（不到 3 小时或掉电不到 3%）时以前什么都不写，用户以为没有这个功能
            else if (pct >= 0) n = L.t("预计续航：再用几个小时后显示");
        }
        vis(note, n != null);
        if (n != null) set(note, n);
    }

    private static String readLog() {
        java.io.File f = new java.io.File(HostLink.KFB + "battery.log");
        if (!f.canRead() || f.length() > 256 * 1024) return null;
        try {
            byte[] d = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try { int o = 0; while (o < d.length) { int r = in.read(d, o, d.length - o); if (r < 0) break; o += r; } }
            finally { in.close(); }
            return new String(d, "UTF-8");
        } catch (Throwable t) { return null; }
    }

    /** 一根电量条：细黑框，按百分比填黑。值没变不重画。 */
    static final class Bar extends View {
        private final Paint p = new Paint();
        private int v = -1;
        Bar(Context c) { super(c); p.setAntiAlias(false); p.setColor(Color.BLACK); setMinimumHeight(Ui.dp(c, 14)); }
        void set(int x) { if (x != v) { v = x; invalidate(); } }
        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), Ui.dp(getContext(), 14));
        }
        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight(), st = Math.max(1, Ui.dp(getContext(), 1));
            int pad = Ui.dp(getContext(), 2);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(st);
            c.drawRect(st / 2f, st / 2f, w - st / 2f, h - st / 2f, p);
            if (v > 0) {
                p.setStyle(Paint.Style.FILL);
                int inner = w - 2 * (st + pad);
                c.drawRect(st + pad, st + pad, st + pad + inner * Math.min(100, v) / 100f, h - st - pad, p);
            }
        }
    }
}
