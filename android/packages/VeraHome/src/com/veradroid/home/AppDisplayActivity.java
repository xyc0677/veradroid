// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 应用优化（长按应用进入：单独配置刷新方式、全刷间隔、对比度、字号与后台保活）：每个应用独立一套配置，“跟随”即沿用全局设置。
 *
 * 选项是一张表（{@link Knob}）：键、标题、可选值。宿主可以在 /dev/kfb/appknobs 里加选项或换掉内置的（同一个键），
 * 桌面不用改就能显示新的宿主设置。一行一个：
 * <pre>KEY|标题|标签=值,标签=值…</pre>
 * “跟随”自动加在最前面；“#”开头的行不看。保存时只改这页上有的键，profile 里这页不认识的键原样留着。
 * 保持后台不是显示设置，存在桌面自己的偏好里（Cleaner.keepAlive），这一页只是多一个入口；
 * 宿主要是在 appknobs 里声明了 KEEPALIVE 这个键，就交给宿主（存进 profile），不再用桌面的偏好。
 */
public class AppDisplayActivity extends Activity {
    static final String KNOBS = HostLink.KFB + "appknobs";
    static final String KEEP_KEY = "KEEPALIVE";
    /** 只对某些应用的选项（宿主的后台瘦身 appslim.sh 等）：一行 "<包名> KEY|标题|标签=值,…"。 */
    static final String KNOBS_PKG = HostLink.KFB + "appknobs.pkg";

    /** appknobs.pkg 里属于这个包的选项行（去掉包名）。 */
    static List<String> pkgLines(List<String> lines, String pkg) {
        List<String> out = new ArrayList<String>();
        if (pkg == null || pkg.length() == 0) return out;
        for (String l : lines) if (l != null && l.startsWith(pkg + " ")) out.add(l.substring(pkg.length() + 1));
        return out;
    }

    /** 一个选项：labels[0] / values[0] 是“跟随”（值 null = 这个键不写）。 */
    static final class Knob {
        final String key, title;
        final String[] labels, values;
        Seg seg;
        Knob(String key, String title, String[] labels, String[] values) { this.key = key; this.title = title; this.labels = labels; this.values = values; }

        int index(String v) {
            if (v == null) return 0;
            for (int i = 1; i < values.length; i++) if (values[i].equals(v)) return i;
            return 0;
        }

        /** "KEY|标题|标签=值,标签=值"；格式不对返回 null。 */
        static Knob parse(String line) {
            if (line == null) return null;
            line = line.trim();
            if (line.length() == 0 || line.startsWith("#")) return null;
            String[] a = line.split("\\|", 3);
            if (a.length < 3 || !a[0].trim().matches("[A-Z][A-Z0-9_]{0,31}") || a[1].trim().length() == 0) return null;
            List<String> l = new ArrayList<String>(), v = new ArrayList<String>();
            l.add("跟随"); v.add(null);
            for (String o : a[2].split(",")) {
                int eq = o.lastIndexOf('=');
                if (eq <= 0 || eq == o.length() - 1) continue;
                String val = o.substring(eq + 1).trim();
                if (!val.matches("[0-9A-Za-z._-]{1,16}")) continue;
                l.add(o.substring(0, eq).trim()); v.add(val);
            }
            if (l.size() < 2) return null;
            return new Knob(a[0].trim(), a[1].trim(), l.toArray(new String[0]), v.toArray(new String[0]));
        }
    }

    static String[] withFollow(String... a) { String[] r = new String[a.length + 1]; r[0] = "跟随"; System.arraycopy(a, 0, r, 1, a.length); return r; }
    static String[] vals(String... a) { String[] r = new String[a.length + 1]; System.arraycopy(a, 0, r, 1, a.length); return r; }

    /** 内置的选项（与全局统一 4 档刷新模式，消除与全局画质冲突）。 */
    static List<Knob> builtinKnobs(boolean hasScroll) {
        List<Knob> k = new ArrayList<Knob>();
        k.add(new Knob("KFB_SMOOTH", "刷新模式（单独选一项即覆盖全局）", withFollow("高清", "均衡", "快速", "极速"), vals("3", "2", "1", "4")));
        k.add(new Knob("KFB_FLASH", "每几页整屏去残影", withFollow("关闭（不自动全刷）", "每页", "3 页", "6 页", "10 页"), vals("0", "1", "3", "6", "10")));
        if (hasScroll) {
            k.add(new Knob("KFB_IMG", "图片灰度（漫画 / 封面用 16 级灰）", withFollow("开", "关"), vals("25", "0")));
        }
        k.add(new Knob("KFB_CONTRAST", "对比度", withFollow("1.0", "1.3", "1.6", "1.9", "2.2"), vals("1.0", "1.3", "1.6", "1.9", "2.2")));
        k.add(new Knob("KFB_LIGHTF", "浅色过滤（浅灰底变纯白）", withFollow("关", "弱", "中", "强"), vals("0", "1", "2", "3")));
        k.add(new Knob("KFB_DARKEN", "深色增强（文字加黑）", withFollow("关闭", "轻度", "中度", "强力"), vals("0", "1", "2", "3")));
        k.add(new Knob("KFB_BLEACH", "背景漂白（去底灰）", withFollow("关闭", "轻度", "中度", "强力"), vals("0", "1", "2", "3")));
        k.add(new Knob("KFB_ANIM_MODE", "翻页动画（只改动画，不改点哪边翻页）", withFollow("跟随点击", "一律往后", "一律向下", "一律向上", "关"), vals("1", "7", "5", "4", "0")));
        return k;
    }

    /** 内置的 + 宿主声明的（同一个键宿主的盖住内置的，新键排在后面）。 */
    static List<Knob> knobs(boolean hasScroll, List<String> hostLines) {
        List<Knob> k = builtinKnobs(hasScroll);
        if (hostLines != null) for (String line : hostLines) {
            Knob h = Knob.parse(line);
            if (h == null) continue;
            int at = -1;
            for (int i = 0; i < k.size(); i++) if (k.get(i).key.equals(h.key)) at = i;
            if (at >= 0) k.set(at, h); else k.add(h);
        }
        return k;
    }

    /**
     * 自带阅读器（AppProf.READER，#398）在宿主那边单独算一个“应用”，可它跑在桌面自己的进程里、/dev/kfb/fg 写的也是桌面的包名：
     * 只有显示桥的参数（KFB_*）和顶部留白（TOPGAP，宿主按 fg 让）对它管用。系统镜像按进程读的 OEC_*、veradroid-input 按前台包名认的
     * PKTAP / TAPZONE、保持后台 / 自动停止 / 瘦身（按包名找进程）、每应用字号（AppFont 只认第三方包）放上来都是拨了没反应。
     */
    static boolean readerKnob(String key) { return key.startsWith("KFB_") || "TOPGAP".equals(key); }

    static List<Knob> forPkg(List<Knob> ks, String pkg) {
        if (!TapZoneRules.isSelfPackage(pkg)) return ks;
        List<Knob> out = new ArrayList<Knob>();
        for (Knob k : ks) if (readerKnob(k.key)) out.add(k);
        return out;
    }

    /** 把这一页选的值写回 spec：这一页上有的键按选择写（“跟随”= 去掉），这一页不认识的键原样留着。 */
    static String merge(String oldSpec, List<Knob> ks, int[] picked) {
        java.util.Map<String, String> m = AppProf.parse(oldSpec);
        for (int i = 0; i < ks.size(); i++) {
            Knob k = ks.get(i);
            int p = picked[i];
            if (p <= 0 || p >= k.values.length || k.values[p] == null) {
                m.remove(k.key);
                if ("KFB_SMOOTH".equals(k.key)) m.remove("KFB_MODE");
            } else {
                m.put(k.key, k.values[p]);
                if ("KFB_SMOOTH".equals(k.key)) m.remove("KFB_MODE");
            }
        }
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : m.entrySet()) {
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    static List<String> readLines(String path) {
        List<String> out = new ArrayList<String>();
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(path), "UTF-8"));
            try { String l; while ((l = r.readLine()) != null && out.size() < 64) out.add(l); } finally { r.close(); }
        } catch (Exception ignored) { }
        return out;
    }

    private String pkg, label;
    private Seg font, keep;
    private List<Knob> knobs;
    private boolean newHost, hasScroll, hostKeep, dirty, savedOrReset;
    private java.util.Map<String, String[]> table;
    private TextView status;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        pkg = getIntent().getStringExtra("pkg");
        label = getIntent().getStringExtra("label");
        if (pkg == null) pkg = "";
        if (label == null || label.length() == 0) label = pkg;
        Window w = getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        w.setWindowAnimations(0);
        w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL); hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.addView(Icons.bar(this, Icons.Kind.BACK, Blocks.CLASSIC_BACK, new View.OnClickListener() {
            @Override public void onClick(View v) { onBackPressed(); }
        }));
        TextView t = Ui.text(this, label + " · 应用优化", 23, true); t.setPadding(dp(10), 0, 0, 0);
        hd.addView(t); root.addView(hd);
        View hdRule = Ui.rule(this, 2, Color.BLACK);
        root.addView(hdRule);
        Blocks.restyleTop(this, root, hd, hdRule, "Optimise / per app", label + " · 应用优化", null);
        newHost = AppProf.host();
        final boolean expert = UiMode.isExpert(this);
        // 老机型（legacy）的显示桥没有快速滑动 / 图片灰度：宿主发布的设置里没有这两个键就不显示
        hasScroll = HostLink.kv(HostLink.KFB + "settings").containsKey("KFB_SCROLLDU");
        if (newHost) table = AppProf.table();
        List<String> hostLines = null;
        if (newHost) { hostLines = readLines(KNOBS); hostLines.addAll(pkgLines(readLines(KNOBS_PKG), pkg)); }
        knobs = forPkg(knobs(hasScroll, hostLines), pkg);
        final boolean reader = TapZoneRules.isSelfPackage(pkg);
        for (Knob k : knobs) if (KEEP_KEY.equals(k.key)) hostKeep = true;

        // 顶部固定操作条（翻页时始终可见，不会被挤出屏幕）
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.RIGHT);
        row.setPadding(0, dp(6), 0, dp(6));
        row.addView(Ui.button(this, newHost ? "恢复默认" : "恢复跟随", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                savedOrReset = true;
                Store.prefs(AppDisplayActivity.this, "home").edit().remove("appdisp_" + pkg).remove("bgkeep_" + pkg).commit();
                AppFont.set(AppDisplayActivity.this, pkg, 0f);
                if (!hostKeep) Cleaner.setKeepAlive(AppDisplayActivity.this, pkg, false);
                if (newHost) { AppProf.save(pkg, ""); CommunityProf.share(AppDisplayActivity.this, pkg, ""); CommunityProf.declined(AppDisplayActivity.this, pkg); } else HostLink.cmd("appdisp home");
                UiMode.guide(AppDisplayActivity.this, label + " 已恢复默认推荐配置");
                finish();
            }
        }));
        row.addView(Ui.button(this, "完成", 16, true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                savedOrReset = true;
                save();
                UiMode.guide(AppDisplayActivity.this, "已保存「" + label + "」专属优化，切入该应用立即生效");
                finish();
            }
        }));
        root.addView(row);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(4), 0, dp(10));
        // 推荐设置（R34，assets/appreco.conf）：这个应用在表里、这台机器上有那几个键时，顶部一行“推荐设置 · 一键套用 / 撤销”
        recoBox = new LinearLayout(this);
        recoBox.setOrientation(LinearLayout.VERTICAL);
        recoBox.setPadding(0, dp(2), 0, dp(6));
        body.addView(recoBox);
        if (newHost && !reader) {
            AppReco.Entry e = AppReco.find(AppReco.parse(assetLines(AppReco.ASSET)), pkg);
            if (e != null) {
                java.util.Set<String> have = new java.util.HashSet<String>();
                for (Knob k : knobs) have.add(k.key);
                recoOn = AppReco.only(e.spec, have);
                recoNote = e.note;
            }
        }
        String src = newHost ? AppProf.lookup(table, pkg)[0] : "";
        TextView hint = Ui.text(this, (newHost
            ? L.t(src.startsWith("u") ? "当前已启用独立配置。" : src.equals("b") ? "当前使用内置预设（" + AppProf.summary(AppProf.lookup(table, pkg)[1]) + "）。" : "当前沿用全局默认配置。")
              + L.t("选择“跟随”即恢复全局配置；点选下方选项可查看效果说明，点击右上角“完成”或直接返回即可自动保存。")
            : "选择“跟随”即沿用全局配置，调整完成后点击右上角“完成”或直接返回即可自动保存。"), 13, false);
        hint.setTextColor(Color.BLACK); hint.setPadding(0, dp(2), 0, dp(8)); body.addView(hint);

        if (!expert) {
            // 小白模式：放 6 个最核心且小白最常用的选项（刷新模式、对比度、浅色过滤漂白、深色加深、字号、保持后台）
            section(body, "常用应用优化（小白模式 · 退出自动保存）");
            for (Knob k : knobs) {
                if ("KFB_SMOOTH".equals(k.key) || "KFB_CONTRAST".equals(k.key)
                    || ("KFB_ANIM_MODE".equals(k.key) && !"0".equals(HostLink.status(this).get("hasanim")))   // #716：左右都往后翻的应用要单独选“单手”
                    || "KFB_LIGHTF".equals(k.key) || "KFB_DARKEN".equals(k.key) || "KFB_BLEACH".equals(k.key) || "PKTAP".equals(k.key)
                    || "TOPGAP".equals(k.key) || "TAPZONE".equals(k.key) || k.key.startsWith("TAPZONE_")) {
                    k.seg = segKnob(body, k);
                }
            }
            if (!reader) font = seg(body, "应用字号（仅对当前应用生效）", AppFont.LABELS, new Seg.Listener() {
                @Override public void onPick(int idx) {
                    dirty = true;
                    UiMode.guide(AppDisplayActivity.this, idx == 0 ? "字号设为跟随全局" : "该应用字号已选「" + AppFont.LABELS[idx] + "」");
                }
            });
            if (hostKeep) {
                for (Knob k : knobs) if (KEEP_KEY.equals(k.key)) k.seg = segKnob(body, k);
            } else if (Cleaner.userApp(this, pkg)) {
                keep = seg(body, "保持后台（不被自动清理）", new String[] { "关", "开" }, new Seg.Listener() {
                    @Override public void onPick(int idx) {
                        dirty = true;
                        UiMode.guide(AppDisplayActivity.this, idx == 1 ? "开启保持后台：切走后不会自动清理，下次秒回原位置" : "关闭保持后台：切走闲置时自动释放内存");
                    }
                });
            }
            TextView tip = Ui.text(this, "提示：修改后返回即自动保存；如需调整弹窗边框、滚动惯性、加粗字体、独立 DPI 等进阶参数，请前往「我的 › 使用模式」切换至资深模式。", 13, false);
            tip.setPadding(0, dp(12), 0, dp(4));
            body.addView(tip);
        } else {
            // 资深模式：按刷新、排版与后台逻辑分成 3 个清晰分组，并带底部显式翻页条，绝不显示不全
            List<Knob> gRefresh = new ArrayList<Knob>(), gLayout = new ArrayList<Knob>(), gBg = new ArrayList<Knob>();
            for (Knob k : knobs) {
                if (!newHost && !k.key.startsWith("KFB_")) continue;
                if (k.key.startsWith("OEC_W") || k.key.equals("KEEPALIVE") || k.key.equals("BGSTOP") || k.key.equals("SLIM")) gBg.add(k);
                else if (k.key.startsWith("OEC_") || k.key.equals("PKTAP") || k.key.equals("TOPGAP") || k.key.startsWith("TAPZONE")) gLayout.add(k);
                else gRefresh.add(k);
            }
            section(body, "一、刷新与画质");
            for (Knob k : gRefresh) k.seg = segKnob(body, k);
            section(body, "二、排版与交互");
            if (!reader) font = seg(body, "应用字号（仅对当前应用生效）", AppFont.LABELS, new Seg.Listener() {
                @Override public void onPick(int idx) {
                    dirty = true;
                    UiMode.guide(AppDisplayActivity.this, idx == 0 ? "字号设为跟随全局" : "该应用字号已选「" + AppFont.LABELS[idx] + "」，点“完成”或返回保存");
                }
            });
            for (Knob k : gLayout) k.seg = segKnob(body, k);
            section(body, "三、网页与后台");
            for (Knob k : gBg) k.seg = segKnob(body, k);
            if (!hostKeep && Cleaner.userApp(this, pkg))
                keep = seg(body, "保持后台（不被自动清理）", new String[] { "关", "开" }, new Seg.Listener() {
                    @Override public void onPick(int idx) {
                        dirty = true;
                        UiMode.guide(AppDisplayActivity.this, idx == 1 ? "开启保持后台：切走后不会自动清理，下次秒回原位置" : "关闭保持后台：切走闲置时自动释放内存");
                    }
                });
        }

        status = Ui.text(this, "", 13, false); status.setTextColor(Color.BLACK);
        status.setPadding(0, dp(6), 0, dp(4)); body.addView(status);

        if (Blocks.on(this)) {
            root.addView(Blocks.paged(this, body), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            setContentView(root);
        } else {
            final PageScrollView sv = new PageScrollView(this);
            sv.setFillViewport(true);
            sv.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            LinearLayout nav = new LinearLayout(this);
            nav.addView(Ui.button(this, "上一页", 16, false, new View.OnClickListener() { @Override public void onClick(View v) { sv.page(-1); } }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            nav.addView(Ui.button(this, "下一页", 16, false, new View.OnClickListener() { @Override public void onClick(View v) { sv.page(1); } }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            root.addView(nav);
            setContentView(root);
        }
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        load();
        renderReco();
        if (pkg.length() > 0) CommunityProf.askOnce(this);   // 第一次进来问一次要不要匿名分享
    }

    private void section(LinearLayout root, String title) {
        TextView h = Ui.text(this, title, 16, true);
        h.setTextColor(Color.BLACK);
        h.setPadding(0, dp(14), 0, dp(4));
        root.addView(h);
        root.addView(Ui.rule(this, 2, Color.BLACK));
    }

    /** 点屏翻页的风险提示（R33 / R34）：两侧的短按变成翻页键，应用弹窗贴边的按钮会点不动 */
    static final String TAPZONE_TIP = "应用弹窗的按钮点不动时，先在这里关掉点屏翻页";

    private Seg segKnob(LinearLayout root, final Knob k) {
        Seg s = segKnob0(root, k);
        if ("TAPZONE".equals(k.key)) {
            TextView tip = Ui.text(this, TAPZONE_TIP, 12, false);
            tip.setTextColor(Color.BLACK);
            tip.setPadding(0, 0, 0, dp(4));
            root.addView(tip);
        }
        return s;
    }

    private Seg segKnob0(LinearLayout root, final Knob k) {
        return seg(root, k.title, k.labels, new Seg.Listener() {
            @Override public void onPick(int idx) {
                dirty = true;
                if (idx == 0) UiMode.guide(AppDisplayActivity.this, "「" + k.title + "」设为跟随全局设置");
                else UiMode.guide(AppDisplayActivity.this, UiMode.keyEffect(k.key, k.values[idx], k.labels[idx]));
            }
        });
    }

    @Override public void onBackPressed() {
        if (dirty && !savedOrReset) {
            savedOrReset = true;
            save();
            UiMode.guide(this, "已自动保存「" + label + "」专属优化");
        }
        super.onBackPressed();
    }

    private Seg seg(LinearLayout root, String title, String[] labels, Seg.Listener l) {
        // 标题和选项按钮打包成一整块：PageScrollView 翻页时绝不会把标题留在上一页、按钮拆到下一页
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setPadding(0, dp(10), 0, dp(4));
        TextView h = Ui.text(this, title, 14, true); h.setTextColor(Color.BLACK);
        h.setPadding(0, 0, 0, dp(4)); item.addView(h);
        Seg s = new Seg(this, labels, 13, l);
        item.addView(s, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(item, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return s;
    }

    // ---- 推荐设置（R34）：套用 / 撤销都直接存（appset），套用前的值存在本机偏好 appreco（不在设置云备份的 home / reader 里，不上传）
    private LinearLayout recoBox;
    private java.util.Map<String, String> recoOn;
    private String recoNote;

    private List<String> assetLines(String name) {
        List<String> out = new ArrayList<String>();
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(getAssets().open(name), "UTF-8"));
            try { String l; while ((l = r.readLine()) != null && out.size() < 400) out.add(l); } finally { r.close(); }
        } catch (Exception ignored) { }
        return out;
    }

    private android.content.SharedPreferences recoPrefs() { return Store.prefs(this, "appreco"); }

    private void renderReco() {
        if (recoBox == null) return;
        recoBox.removeAllViews();
        if (recoOn == null || recoOn.isEmpty()) { recoBox.setVisibility(View.GONE); return; }
        recoBox.setVisibility(View.VISIBLE);
        java.util.Map<String, String> cur = AppProf.parse(currentSpec());
        boolean done = AppReco.applied(cur, recoOn);
        String snap = recoPrefs().getString("snap_" + pkg, null);
        // 套用以后又在这一页改过这几项：快照不算数了，不再给“撤销”
        if (snap != null && !done) { recoPrefs().edit().remove("snap_" + pkg).remove("prev_" + pkg).apply(); snap = null; }
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        TextView h = Ui.text(this, done ? (snap != null ? "已套用推荐设置" : "已是推荐设置") : "推荐设置", 14, true);
        h.setTextColor(Color.BLACK);
        txt.addView(h);
        TextView sv = Ui.text(this, AppReco.summary(recoOn), 13, false);
        sv.setTextColor(Color.BLACK);
        txt.addView(sv);
        if (recoNote != null && !done) {
            TextView nv = Ui.text(this, recoNote, 12, false);
            nv.setTextColor(Color.BLACK);
            txt.addView(nv);
        }
        line.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (!done) {
            line.addView(Ui.button(this, "一键套用", 14, true, new View.OnClickListener() {
                @Override public void onClick(View v) { applyReco(); }
            }));
        } else if (snap != null) {
            line.addView(Ui.button(this, "撤销", 14, false, new View.OnClickListener() {
                @Override public void onClick(View v) { undoReco(); }
            }));
        }
        recoBox.addView(line);
        recoBox.addView(Ui.rule(this, 1, Color.BLACK));
    }

    private void applyReco() {
        if (recoOn == null || recoOn.isEmpty()) return;
        String before = currentSpec();
        java.util.Map<String, String> cur = AppProf.parse(before);
        String snap = AppReco.snapshot(AppProf.lookup(table, pkg)[0].startsWith("u"), cur, recoOn.keySet());
        java.util.Map<String, String> nm = AppReco.apply(cur, recoOn);
        String spec = AppReco.join(nm);
        recoPrefs().edit().putString("snap_" + pkg, snap).putString("prev_" + pkg, before).commit();
        storeSpec(spec);
        showSpec(nm);
        renderReco();
        UiMode.guide(this, "已套用推荐设置，切入该应用立即生效");
    }

    private void undoReco() {
        String snap = recoPrefs().getString("snap_" + pkg, null);
        if (snap == null) { renderReco(); return; }
        String prev = recoPrefs().getString("prev_" + pkg, "");
        java.util.Map<String, String> cur = AppProf.parse(currentSpec());
        String spec = AppReco.undoSpec(cur, snap, prev);
        recoPrefs().edit().remove("snap_" + pkg).remove("prev_" + pkg).commit();
        if (spec == null) {
            // 原来没有用户自己的一行：删掉，回到内置推荐 / 全局
            AppProf.save(pkg, "");
            if (AppProf.builtin(table, pkg) && prev.length() > 0) table.put(pkg, new String[] { "b", prev }); else table.remove(pkg);
            showSpec(AppProf.parse(prev));
        } else {
            storeSpec(spec.length() > 0 ? spec : AppProf.builtin(table, pkg) ? "-" : "");
            showSpec(AppProf.parse(spec));
        }
        renderReco();
        UiMode.guide(this, "已撤销推荐设置，恢复成套用前的样子");
    }

    /** 存给宿主（不分享：推荐设置不进社区统计），本页的表跟着改 */
    private void storeSpec(String spec) {
        AppProf.save(pkg, spec);
        if (spec.length() == 0) table.remove(pkg);
        else table.put(pkg, new String[] { AppProf.builtin(table, pkg) ? "ub" : "u", spec });
    }

    /** 页面上的选项跟着换（不算用户改的：不置 dirty） */
    private void showSpec(java.util.Map<String, String> m) {
        for (Knob k : knobs) if (k.seg != null) k.seg.select(k.index(m.get(k.key)));
    }

    private String currentSpec() {
        return newHost ? AppProf.lookup(table, pkg)[1] : Store.prefs(this, "home").getString("appdisp_" + pkg, "");
    }

    private void load() {
        java.util.Map<String, String> m = AppProf.parse(currentSpec());
        boolean localKeep = false;
        try { localKeep = Store.prefs(this, "home").getBoolean("bgkeep_" + pkg, false); } catch (Throwable ignored) { }
        for (Knob k : knobs) {
            if (k.seg == null) continue;
            String v = m.get(k.key);
            if (KEEP_KEY.equals(k.key) && v == null && localKeep) v = "1";
            k.seg.select(k.index(v));
        }
        if (font != null) font.select(AppFont.index(AppFont.get(this, pkg)));
        if (keep != null) keep.select(Cleaner.keepAlive(this, pkg) ? 1 : 0);
    }

    private void save() {
        int[] picked = new int[knobs.size()];
        for (int i = 0; i < picked.length; i++) picked[i] = knobs.get(i).seg == null ? -1 : knobs.get(i).seg.selected();
        // 这一页没显示的键（seg == null）不动：merge 里 -1 会去掉它，所以先从列表里拿掉
        List<Knob> shown = new ArrayList<Knob>();
        List<Integer> sp = new ArrayList<Integer>();
        for (int i = 0; i < picked.length; i++) if (picked[i] >= 0) { shown.add(knobs.get(i)); sp.add(picked[i]); }
        int[] p2 = new int[sp.size()];
        for (int i = 0; i < p2.length; i++) p2[i] = sp.get(i);
        String spec = merge(currentSpec(), shown, p2);
        if (font != null) AppFont.set(this, pkg, AppFont.VALUES[Math.max(0, font.selected())]);
        if (keep != null) {
            Cleaner.setKeepAlive(this, pkg, keep.selected() == 1);
        } else if (hostKeep) {
            String ka = AppProf.parse(spec).get(KEEP_KEY);
            try { Store.prefs(this, "home").edit().putBoolean("bgkeep_" + pkg, "1".equals(ka)).apply(); } catch (Throwable ignored) { }
        }
        if (newHost) {
            // 全选“跟随”：有内置推荐的应用存成 "-"（不然内置的会回来），没有的就删掉这一行
            AppProf.save(pkg, spec.length() > 0 ? spec : AppProf.builtin(table, pkg) ? "-" : "");
            CommunityProf.share(this, pkg, spec);   // 同意过匿名分享才传
            return;
        }
        Store.prefs(this, "home").edit().putString("appdisp_" + pkg, spec).commit();
        HostLink.cmd(spec.length() == 0 ? "appdisp home" : "appdisp " + pkg + "|" + spec);
    }

    @Override protected void onResume() {
        super.onResume();
        StatusBarService.suppress(this, StatusBarService.hideOnSubPage(this));
        StatusBarService.refresh(this);
    }

    @Override protected void onStop() {
        StatusBarService.suppress(this, false);
        StatusBarService.refresh(this);
        super.onStop();
    }

    @Override protected void onDestroy() {
        StatusBarService.suppress(this, false);
        super.onDestroy();
    }

    private int dp(int v) { return Ui.dp(this, v); }
}
