package com.veradroid.home;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 每个应用的显示设置，宿主那一半在 host/{pw6,k49,legacy}/boot/lib/appprof.sh（三份相同）。
 *
 * 宿主管设置：内置推荐（boot/appprofiles.conf）+ 用户自己存的（$SYS/settings.apps，和 settings.conf 放在一起，升级不动），
 * 合并后的表发布在 /dev/kfb/appprof（"包名 b|u|ub spec"，b 内置、u 用户、ub 用户的盖住了内置的，spec 为 "-" = 全跟随全局）。
 * 桌面只负责：前台应用变了告诉宿主（"fg 包名"）、点开应用前先说一声（"fg" + 显示桥的 LAUNCH）、把用户改的存过去（"appset"）。
 *
 * 老宿主没有 /dev/kfb/appprof：退回以前的做法（桌面自己存 appdisp_包名，打开应用时发 appdisp）。
 */
final class AppProf {
    private AppProf() { }

    static final String TABLE = HostLink.KFB + "appprof";
    /** 冷启动时显示桥最多替应用挡多久的纯色启动窗口（epd.c LAUNCH） */
    static final int LAUNCH_MS = 5000;

    /** 宿主认得每个应用的显示设置（appprof.sh）。 */
    static boolean host() { return new File(TABLE).exists(); }

    /** 启动第三方应用前的统一预启动钩子：同步 appdirs、应用专属显示档位/DPI 与独立字号。 */
    static void prepareLaunch(Context c, String pkg) {
        if (c == null || pkg == null || pkg.length() == 0) return;
        HostLink.cmd("appdirs " + pkg);
        if (host()) {
            HostService.launchedPkg = pkg;
            launching(pkg);
            CommunityProf.maybeApply(c, pkg);   // 没有用户设置：问一下同机型用户最常用的那套
        } else {
            String spec = Store.prefs(c, "home").getString("appdisp_" + pkg, "");
            if (spec != null && spec.length() > 0) HostLink.cmd("appdisp " + pkg + "|" + spec);
        }
        AppFont.forForeground(c, pkg, null);
    }

    /** 合并后的表：包名（可以以 * 结尾 = 前缀）→ {来源 b|u, spec} */
    static Map<String, String[]> table() {
        Map<String, String[]> m = new LinkedHashMap<String, String[]>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(TABLE), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                String[] a = line.trim().split("\\s+");
                if (a.length >= 3) m.put(a[0], new String[] { a[1], a[2] });
            }
        } catch (Exception ignored) {
        } finally {
            if (r != null) try { r.close(); } catch (Exception ignored) { }
        }
        return m;
    }

    private static final Object KA_LOCK = new Object();
    private static long kaMtime = -1, kaLen = -1;
    private static Map<String, String[]> kaTable;

    /** 带 mtime+length 缓存的 appprof 表（只读快照，避免面板每次下拉重复打开解析 /dev/kfb/appprof，#511）。 */
    static Map<String, String[]> cachedTable() {
        File f = new File(TABLE);
        if (!f.exists()) return new LinkedHashMap<String, String[]>();
        long mt = f.lastModified(), len = f.length();
        synchronized (KA_LOCK) {
            if (kaTable == null || mt != kaMtime || len != kaLen) {
                kaTable = table();
                kaMtime = mt;
                kaLen = len;
            }
            return new LinkedHashMap<String, String[]>(kaTable);
        }
    }

    /**
     * 宿主 /dev/kfb/appprof 里该包的 KEEPALIVE 设置：
     *   Boolean.TRUE  -> KEEPALIVE=1（保持后台，不被自动/手动清理）
     *   Boolean.FALSE -> KEEPALIVE=0（显式关闭保持后台）
     *   null          -> 未在宿主表设置（回退桌面本地 bgkeep_ 偏好）
     */
    static Boolean keepAliveOverride(String pkg) {
        if (pkg == null || pkg.length() == 0) return null;
        File f = new File(TABLE);
        if (!f.exists()) return null;
        long mt = f.lastModified(), len = f.length();
        String spec;
        synchronized (KA_LOCK) {
            if (kaTable == null || mt != kaMtime || len != kaLen) {
                kaTable = table();
                kaMtime = mt;
                kaLen = len;
            }
            spec = lookup(kaTable, pkg)[1];
        }
        if (spec == null || spec.length() == 0) return null;
        String v = parse(spec).get(AppDisplayActivity.KEEP_KEY);
        if ("1".equals(v)) return Boolean.TRUE;
        if ("0".equals(v)) return Boolean.FALSE;
        return null;
    }

    /** 宿主 appprof 表里该包是否开启了非 0 的 TAPZONE（R67 / #470：仅对开启了点屏翻页的前台应用监测书架/阅读页切换）。 */
    static boolean hasTapZone(String pkg) {
        if (pkg == null || pkg.length() == 0 || TapZoneRules.isSelfPackage(pkg)) return false;
        File f = new File(TABLE);
        if (!f.exists()) return false;
        long mt = f.lastModified(), len = f.length();
        String spec;
        synchronized (KA_LOCK) {
            if (kaTable == null || mt != kaMtime || len != kaLen) {
                kaTable = table();
                kaMtime = mt;
                kaLen = len;
            }
            spec = lookup(kaTable, pkg)[1];
        }
        if (spec == null || spec.length() == 0) return false;
        String v = parse(spec).get("TAPZONE");
        return v != null && v.length() > 0 && !"0".equals(v);
    }

    /** 桌面长按 / 切换器加锁切换保活时，同步写入宿主 appprof 的 KEEPALIVE=1/0 并刷新内存缓存。 */
    static void setKeepAlive(String pkg, boolean on) {
        if (pkg == null || pkg.length() == 0) return;
        File f = new File(TABLE);
        if (!f.exists()) return;
        long mt = f.lastModified(), len = f.length();
        String spec;
        synchronized (KA_LOCK) {
            if (kaTable == null || mt != kaMtime || len != kaLen) {
                kaTable = table();
                kaMtime = mt;
                kaLen = len;
            }
            Map<String, String> m = parse(lookup(kaTable, pkg)[1]);
            m.put(AppDisplayActivity.KEEP_KEY, on ? "1" : "0");
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : m.entrySet()) {
                if (sb.length() > 0) sb.append(';');
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
            spec = sb.toString();
            kaTable.put(pkg, new String[] { builtin(kaTable, pkg) ? "ub" : "u", spec });
        }
        HostLink.cmd("appset " + pkg + "|" + spec);
    }

    /** 仅恢复所有用户单独设置过的应用的显示类键（KFB_* / DENSITY），保留 KEEPALIVE / BGSTOP / SLIM / OEC_* 等非显示配置。 */
    static void resetDisplayAll() {
        Map<String, String[]> t = table();
        for (Map.Entry<String, String[]> e : t.entrySet()) {
            String pkg = e.getKey();
            String[] v = e.getValue();
            if (pkg == null || v == null || v.length < 2 || !v[0].startsWith("u")) continue;
            if ("-".equals(v[1])) { save(pkg, ""); continue; }
            Map<String, String> m = parse(v[1]);
            boolean changed = false;
            java.util.Iterator<String> it = m.keySet().iterator();
            while (it.hasNext()) {
                String k = it.next();
                if (k.startsWith("KFB_") || "DENSITY".equals(k)) { it.remove(); changed = true; }
            }
            if (!changed) continue;
            if (m.isEmpty()) {
                save(pkg, "");
            } else {
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, String> me : m.entrySet()) {
                    if (sb.length() > 0) sb.append(';');
                    sb.append(me.getKey()).append('=').append(me.getValue());
                }
                save(pkg, sb.toString());
            }
        }
    }

    /** 这个应用现在的设置：{来源 b|u|"", spec（"" = 跟随全局）}；用户的 > 内置精确 > 内置前缀（最长的） */
    static String[] lookup(Map<String, String[]> t, String pkg) {
        String[] hit = t.get(pkg);
        if (hit == null) {
            int best = -1;
            for (Map.Entry<String, String[]> e : t.entrySet()) {
                String k = e.getKey();
                if (!k.endsWith("*")) continue;
                String pre = k.substring(0, k.length() - 1);
                if (pkg.startsWith(pre) && pre.length() > best) { best = pre.length(); hit = e.getValue(); }
            }
        }
        if (hit == null) return new String[] { "", "" };
        return new String[] { hit[0], "-".equals(hit[1]) ? "" : hit[1] };
    }

    /** 内置推荐里有没有这个应用（用户全选“跟随”时要存成 "-"，否则内置的会回来） */
    static boolean builtin(Map<String, String[]> t, String pkg) {
        String[] b = t.get(pkg);
        if (b != null && b[0].indexOf('b') >= 0) return true;
        for (Map.Entry<String, String[]> e : t.entrySet()) {
            String k = e.getKey();
            if (k.endsWith("*") && e.getValue()[0].indexOf('b') >= 0 && pkg.startsWith(k.substring(0, k.length() - 1))) return true;
        }
        return false;
    }

    static Map<String, String> parse(String spec) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        if (spec == null) return m;
        for (String p : spec.split(";")) {
            int eq = p.indexOf('=');
            if (eq > 0) m.put(p.substring(0, eq).trim(), p.substring(eq + 1).trim());
        }
        return m;
    }

    /** 一行说明：灰度最准 · 每 6 页全刷 · 快速滑动 */
    static String summary(String spec) {
        Map<String, String> m = parse(spec);
        List<String> l = new ArrayList<String>();
        String sm = m.get("KFB_SMOOTH");
        if (sm != null && !sm.equals("0")) l.add("3".equals(sm) ? "高清" : "2".equals(sm) ? "均衡" : "1".equals(sm) ? "快速" : "4".equals(sm) ? "极速" : "自定义");
        String md = m.get("KFB_MODE");
        if (md != null && (sm == null || sm.equals("0"))) l.add("0".equals(md) ? "均衡" : "1".equals(md) ? "灰度最准" : "2".equals(md) ? "最快" : "自动");
        String f = m.get("KFB_FLASH");
        if (f != null) l.add("0".equals(f) ? "不全刷" : "1".equals(f) ? "每页全刷" : "每 " + f + " 页全刷");
        if (m.containsKey("KFB_CONTRAST")) l.add("对比度 " + m.get("KFB_CONTRAST"));
        String s = m.get("KFB_SCROLLDU");
        if (s != null) l.add("0".equals(s) ? "快速滑动关" : "快速滑动");
        String im = m.get("KFB_IMG");
        if (im != null) l.add("0".equals(im) ? "图片灰度关" : "图片灰度");
        if (m.containsKey("KFB_LIGHTF")) l.add("浅色过滤");
        if (m.containsKey("KFB_DARKEN") && !"0".equals(m.get("KFB_DARKEN"))) l.add("深色加深");
        if (m.containsKey("KFB_BLEACH") && !"0".equals(m.get("KFB_BLEACH"))) l.add("背景漂白");
        if (m.containsKey("KFB_ANIM_MODE")) l.add("0".equals(m.get("KFB_ANIM_MODE")) ? "无翻页动画" : "翻页动画");
        String tg = m.get("TOPGAP");
        if (tg != null && !"0".equals(tg)) l.add("顶部留白");
        if (l.isEmpty()) return "跟随全局";
        StringBuilder b = new StringBuilder();
        for (String x : l) { if (b.length() > 0) b.append(" · "); b.append(x); }
        return b.toString();
    }

    /** 这个应用单独记着的刷新档位（内置推荐或用户选的）；没有（跟随全局）返回 -1。 */
    static int smoothOf(Map<String, String[]> t, String pkg) {
        try {
            String v = parse(lookup(t, pkg)[1]).get("KFB_SMOOTH");
            if (v == null || v.length() == 0) return -1;
            int n = Integer.parseInt(v.trim());
            return n >= 0 && n <= 4 ? n : -1;
        } catch (Throwable e) { return -1; }
    }

    /**
     * 把一条设置（spec）里的刷新档位换成 val，返回新的 spec。和下拉面板 BlocksPanel.pickRefresh 同一套规则：
     * 档位决定的那几项（KFB_MODE / KFB_SCROLLDU / KFB_CLEAN / KFB_PACE / KFB_SCROLLWFM）一并去掉，免得旧值盖住新档位。纯函数。
     */
    static String withSmooth(String spec, int val) {
        Map<String, String> m = parse(spec);
        m.put("KFB_SMOOTH", String.valueOf(val));
        m.remove("KFB_MODE"); m.remove("KFB_SCROLLDU"); m.remove("KFB_CLEAN"); m.remove("KFB_PACE"); m.remove("KFB_SCROLLWFM");
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) {
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    /** 自带阅读器报给宿主的“包名”（宿主按普通应用处理：全局翻页动画、翻页计数、可单独设参数），见 HostService.writeForeground。 */
    static final String READER = "com.veradroid.home.reader";
    static void fg(String pkg) { HostLink.cmd("fg " + pkg); }

    /** 桌面自己要打开一个应用（点图标 / 切换应用 / 宿主的 ctl/app）：先换好显示参数，再让显示桥挡住纯色的启动窗口。 */
    static void launching(String pkg) {
        if (!host()) return;
        HostLink.epd("LAUNCH " + LAUNCH_MS);
        fg(pkg);
        // 记下宿主现在按哪个应用设置的：任务栈通知漏了（或应用秒退）时，回桌面照样会发 "fg home" 把密度换回来
        // （以前这里不记，profPkg 还是 "home"，回来时以为没变，多看的密度留了 30 秒）
        HostService.profPkg = pkg;
        if (wantsDensity(pkg)) awaitHost(pkg);
    }

    private static final Object DENS_LOCK = new Object();
    private static long densMtime = -1, densLen = -1;
    private static List<String> densRules;

    /** 宿主要给这个应用换显示密度（appprof.sh 发布的 density.apps：内置表里带 DENSITY 的包名，可以以 * 结尾）。老宿主没有这个文件。 */
    static boolean wantsDensity(String pkg) {
        if (pkg == null || pkg.length() == 0) return false;
        File f = new File(HostLink.KFB + "density.apps");
        if (!f.exists()) return false;
        long len = f.length();
        if (len == 0L) return false;
        long mt = f.lastModified();
        List<String> rules;
        synchronized (DENS_LOCK) {
            if (densRules == null || mt != densMtime || len != densLen) {
                List<String> list = new ArrayList<String>();
                BufferedReader r = null;
                try {
                    r = new BufferedReader(new FileReader(f));
                    String k;
                    while ((k = r.readLine()) != null) {
                        k = k.trim();
                        if (k.length() > 0) list.add(k);
                    }
                } catch (Exception ignored) {
                } finally {
                    if (r != null) try { r.close(); } catch (Exception ignored) { }
                }
                densRules = list;
                densMtime = mt;
                densLen = len;
            }
            rules = densRules;
        }
        for (int i = 0; i < rules.size(); i++) {
            String k = rules.get(i);
            if (k.equals(pkg) || (k.endsWith("*") && pkg.startsWith(k.substring(0, k.length() - 1)))) return true;
        }
        return false;
    }

    /**
     * 等宿主处理完这次 "fg"（它把包名写进 density.fg）再 startActivity：系统密度在应用的 Activity 建起来之前就换好，
     * 不然 Activity 先按旧密度建、马上又整个重建一次（多看冷启动多出一帧黑屏、慢 1–2 秒，PW6 实测）。平时约 0.1 秒，最多等 0.5 秒。
     */
    static void awaitHost(String pkg) {
        long end = android.os.SystemClock.uptimeMillis() + 500;
        File f = new File(HostLink.KFB + "density.fg");
        while (android.os.SystemClock.uptimeMillis() < end) {
            BufferedReader r = null;
            try {
                r = new BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
                String v = r.readLine();
                if (v != null && v.trim().equals(pkg)) return;
            } catch (Exception ignored) {
            } finally {
                if (r != null) try { r.close(); } catch (Exception ignored) { }
            }
            android.os.SystemClock.sleep(10);
        }
    }

    /** spec："" = 删掉用户的（回到内置推荐 / 全局），"-" = 全跟随，否则 KEY=v;KEY=v */
    static void save(String pkg, String spec) {
        synchronized (KA_LOCK) {
            if (kaTable != null && pkg != null && pkg.length() > 0) {
                if (spec == null || spec.length() == 0) kaTable = null;
                else kaTable.put(pkg, new String[] { builtin(kaTable, pkg) ? "ub" : "u", spec });
            }
        }
        HostLink.cmd("appset " + pkg + "|" + spec);
    }

    private static final java.util.concurrent.atomic.AtomicBoolean MIGRATING = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * 老版本桌面存在自己偏好里的 appdisp_包名：交给宿主，宿主的表里真的出现这一条之后才删掉偏好里的那一项
     * （命令没送到 / 宿主还没发布表 / 宿主丢了这一行时留着，下次启动再来；宿主已有用户设置时不覆盖；重复执行没有副作用）。
     * 在后台线程里做：等宿主确认要几秒，不能卡住 HostService.onCreate。
     */
    static void migrate(final Context c) {
        if (!host()) return;
        final SharedPreferences p = Store.prefs(c, "home");
        final Map<String, String> old = new LinkedHashMap<String, String>();
        for (Map.Entry<String, ?> en : p.getAll().entrySet()) {
            String k = en.getKey();
            if (!k.startsWith("appdisp_")) continue;
            Object v = en.getValue();
            old.put(k.substring(8), v == null ? "" : String.valueOf(v));
        }
        if (old.isEmpty() || !MIGRATING.compareAndSet(false, true)) return;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    List<String> safe = AppProfMigration.run(old, new AppProfMigration.Host() {
                        @Override public Map<String, String[]> table() { return AppProf.table(); }
                        @Override public boolean send(String pkg, String spec) { return HostLink.cmdSync("appset " + pkg + "|" + spec); }
                        @Override public void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { } }
                    });
                    SharedPreferences.Editor e = p.edit();
                    int n = 0;
                    for (String pkg : safe) {
                        String cur = p.getString("appdisp_" + pkg, null);
                        if (cur != null && cur.equals(old.get(pkg))) { e.remove("appdisp_" + pkg); n++; }   // changed meanwhile: leave it
                    }
                    if (n > 0) e.commit();
                    if (n > 0) android.util.Log.i("VeraHome", "appprof: " + n + " per-app display settings are on the host now");
                    if (safe.size() < old.size()) android.util.Log.i("VeraHome", "appprof: " + (old.size() - safe.size()) + " old per-app settings kept for the next start");
                } catch (Throwable x) { android.util.Log.w("VeraHome", "appprof migrate: " + x);
                } finally { MIGRATING.set(false); }
            }
        }, "appprof-migrate");
        t.setDaemon(true);
        t.start();
    }
}
