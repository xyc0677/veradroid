package com.veradroid.home;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 阅读档案“按书”（R30 / #407）：本地书一本一条——累计阅读时间、进度、最后阅读时间，最近读的在前；删掉某本书的阅读记录。
 * 纯 Java（不碰 Android），输入是 prefs "journal" 的 getAll()（键的含义见 Journal 顶上的注释），tests-jvm/BookLogTest 在 JVM 上测。
 *
 * 一本书的阅读记录 = b.&lt;key&gt;.* 全部键、"books" 列表里的这一项、每天的 dl.yyyyMMdd 列表里的这一项和 dp.yyyyMMdd.&lt;key&gt; 页码。
 * 不删：每天的阅读分钟（m. / x. / pg.，日历、连续天数、累计小时用的是按天合计，分不出是哪本书的）、成就、读书票（在“读书票”里单独删）。
 */
final class BookLog {
    private BookLog() { }

    static final class Entry {
        String key, title = "", author = "", path = "", start = "", last = "", finished = "";
        long ms, lastAt;          // 累计毫秒；最后阅读的时刻（毫秒，0 = 只知道日期 last）
        int pages, at, tot;       // 累计翻页；最近读到第几页 / 共几页（内置阅读器记的）
        int percent = -1;         // 0..100；-1 = 不知道
    }

    /** 阅读器偏好里这本书的进度（Lib.refreshProgress 同一个算法）：读到第 at 页（从 0 数）/ 共 total 页、标为已读、上次打开时刻。 */
    static void applyReader(Entry e, int at, int total, boolean done, long openedAt) {
        if (done) e.percent = 100;
        else if (total > 0) e.percent = Math.max(e.percent, Math.min(100, (at + 1) * 100 / total));
        if (openedAt > e.lastAt) e.lastAt = openedAt;
    }

    /** 所有有记录的书，最近读的在前（同一天里没有时刻的排在有时刻的后面），再按书名。 */
    static List<Entry> entries(Map<String, ?> all) {
        Map<String, Entry> m = new LinkedHashMap<String, Entry>();
        for (String k : str(all, "books").split(",")) if (k.length() > 0) m.put(k, null);
        for (String k : all.keySet()) {   // notePage 只记了页码、没进 "books" 的书也算
            if (!k.startsWith("b.")) continue;
            int dot = k.indexOf('.', 2);
            if (dot > 2) m.put(k.substring(2, dot), null);
        }
        List<Entry> out = new ArrayList<Entry>();
        for (String k : m.keySet()) {
            String b = "b." + k + ".";
            Entry e = new Entry();
            e.key = k;
            e.title = str(all, b + "t");
            e.author = str(all, b + "a");
            e.path = str(all, b + "p");
            e.ms = num(all, b + "ms");
            e.pages = (int) num(all, b + "pg");
            e.start = str(all, b + "s");
            e.last = str(all, b + "l");
            e.finished = str(all, b + "f");
            e.lastAt = num(all, b + "lt");
            e.at = (int) num(all, b + "at");
            e.tot = (int) num(all, b + "tot");
            if (e.finished.length() > 0) e.percent = 100;
            else if (e.tot > 0 && e.at > 0) e.percent = Math.min(100, e.at * 100 / e.tot);
            if (e.title.length() == 0 && e.ms <= 0 && e.at <= 0) continue;   // 只剩笔记数之类的残片
            if (e.title.length() == 0) e.title = "?";
            out.add(e);
        }
        sort(out);
        return out;
    }

    static void sort(List<Entry> out) {
        Collections.sort(out, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) {
                long x = sortTime(a), y = sortTime(b);
                if (x != y) return x > y ? -1 : 1;
                return a.title.compareTo(b.title);
            }
        });
    }

    /** 排序用的时刻：有 lastAt 用它；只有日期的当作那天 0 点（同一天里排在有具体时刻的后面）。 */
    static long sortTime(Entry e) {
        long d = dayStart(e.last);
        return Math.max(e.lastAt, d);
    }

    static long dayStart(String yyyymmdd) {
        if (yyyymmdd == null || yyyymmdd.length() != 8) return 0;
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
            f.setLenient(false);
            return f.parse(yyyymmdd).getTime();
        } catch (Exception e) { return 0; }
    }

    /** 记录里的路径落在 paths（文件，或被删的文件夹）里的书；再加上按书名算出来的 key（extraKeys，只收确实有记录的）。 */
    static Set<String> keysForPaths(Map<String, ?> all, Collection<String> paths, Collection<String> extraKeys) {
        Set<String> out = new LinkedHashSet<String>();
        if (paths != null && !paths.isEmpty()) {
            for (Entry e : entries(all)) {
                if (e.path.length() == 0) continue;
                for (String p : paths) {
                    if (p == null || p.length() == 0) continue;
                    if (e.path.equals(p) || e.path.startsWith(p.endsWith("/") ? p : p + "/")) { out.add(e.key); break; }
                }
            }
        }
        if (extraKeys != null) for (String k : extraKeys) if (k != null && has(all, k)) out.add(k);
        return out;
    }

    static boolean has(Map<String, ?> all, String key) {
        String b = "b." + key + ".";
        for (String k : all.keySet()) if (k.startsWith(b)) return true;
        return ("," + str(all, "books") + ",").contains("," + key + ",");
    }

    /** 删掉 keys 这几本书的阅读记录要做的改动：remove 里的键删掉，put 里的键改成新值（列表去掉这几项）。 */
    static final class Edit {
        final List<String> remove = new ArrayList<String>();
        final Map<String, String> put = new LinkedHashMap<String, String>();
        boolean empty() { return remove.isEmpty() && put.isEmpty(); }
    }

    static Edit forget(Map<String, ?> all, Collection<String> keys) {
        Edit ed = new Edit();
        if (keys == null || keys.isEmpty()) return ed;
        Set<String> ks = new LinkedHashSet<String>(keys);
        for (Map.Entry<String, ?> en : all.entrySet()) {
            String k = en.getKey();
            if (k.startsWith("b.")) {
                int dot = k.indexOf('.', 2);
                if (dot > 2 && ks.contains(k.substring(2, dot))) ed.remove.add(k);
            } else if (k.startsWith("dp.") && k.length() > 12 && k.charAt(11) == '.') {
                if (ks.contains(k.substring(12))) ed.remove.add(k);
            } else if (k.equals("books") || (k.startsWith("dl.") && k.length() == 11)) {
                String v = en.getValue() instanceof String ? (String) en.getValue() : "";
                String nv = without(v, ks);
                if (!nv.equals(v)) {
                    if (nv.length() == 0 && !k.equals("books")) ed.remove.add(k); else ed.put.put(k, nv);
                }
            }
        }
        Collections.sort(ed.remove);
        return ed;
    }

    static String without(String list, Set<String> drop) {
        StringBuilder sb = new StringBuilder();
        for (String k : list.split(",")) {
            if (k.length() == 0 || drop.contains(k)) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(k);
        }
        return sb.toString();
    }

    static String str(Map<String, ?> all, String k) {
        Object v = all.get(k);
        return v instanceof String ? (String) v : "";
    }

    static long num(Map<String, ?> all, String k) {
        Object v = all.get(k);
        return v instanceof Number ? ((Number) v).longValue() : 0L;
    }
}
