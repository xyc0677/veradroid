package com.veradroid.home;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.Iterator;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

/**
 * 微信读书的历史阅读时长（#717）：近 12 个月每天读了多久 + 今年读得最久的几本书，给“阅读统计 › 微信读书”用。
 *
 * 接口还是 WeReadApi 白名单里的 /readdata/detail：
 *   mode=monthly, baseTime=某月 1 日 00:00（北京时间，秒）→ readTimes{ 当天 00:00 的秒 : 读了几秒 }
 *   mode=annually, baseTime=0                          → readLongest[]{ book{title} | albumInfo{name}, readTime }
 * 省电省流量：打开统计页才取；过完的月份取到一次就不再取；
 * 之后打开时离上次超过半小时，只补“本月 + 上个月（刚过完时）+ 排行”，两三个小请求。
 *
 * 缓存 history.json：{ v, at, tryAt, days{ "20261227": 秒 }, months{ "202612": 取到的时间 ms }, rank[{t 书名, s 秒}], err?, errKind? }。
 * 日期一律按北京时间切（readTimes 的键就是北京时间的零点），和微信读书 App 里看到的同一天对得上。
 * 纯 Java，JVM 上测（tests/weread-test.sh）。
 */
final class WeReadHist {
    private WeReadHist() { }

    static final TimeZone TZ = TimeZone.getTimeZone("Asia/Shanghai");
    static final int MONTHS = 12, RANK_MAX = 10;
    /** 打开统计页时，数据超过这么久就再取一次。以前是 20 小时：下午看过一次，夜里再看还是下午的数（#761）。 */
    static final long FRESH_MS = 30 * 60 * 1000L;

    /** 毫秒 → yyyymmdd（北京时间）。 */
    static int day(long ms) {
        Calendar c = Calendar.getInstance(TZ);
        c.setTimeInMillis(ms);
        return c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH);
    }

    static int addMonths(int ym, int n) {
        int m = ym / 100 * 12 + ym % 100 - 1 + n;
        return m / 12 * 100 + m % 12 + 1;
    }

    /** yyyymm 的 1 日 00:00（北京时间），秒。 */
    static long monthStart(int ym) {
        Calendar c = Calendar.getInstance(TZ);
        c.clear();
        c.set(ym / 100, ym % 100 - 1, 1, 0, 0, 0);
        return c.getTimeInMillis() / 1000L;
    }

    /** 这个月还要不要取：没取过；或者上次取的时候这个月还没过完（多留两天，等离线设备补传）。 */
    static boolean need(JSONObject months, int ym) {
        long at = months == null ? 0 : months.optLong(String.valueOf(ym), 0);
        return at < (monthStart(addMonths(ym, 1)) + 2 * 86400L) * 1000L;
    }

    static boolean due(JSONObject h, long now) {
        if (h == null) return true;
        int kind = h.optInt("errKind", 0);
        if (kind == WeReadApi.E_AUTH) return false;
        long at = h.optLong("tryAt", 0);
        long gap = kind == 0 ? FRESH_MS : WeReadApi.RETRY_OFFLINE_MS;
        return at <= 0 || now < at || now - at >= gap;
    }

    /**
     * 把一个月的回包并进 days。返回 false = 回包不是这个月的（服务器没认 baseTime）或者读不懂：不能当成“这个月一天没读”。
     * 有总时长却没有按天数据也算读不懂。
     */
    static boolean merge(JSONObject days, int ym, JSONObject o) throws JSONException {
        long base = o.optLong("baseTime", 0);
        if (base > 0 && day((base + 6 * 3600L) * 1000L) / 100 != ym) return false;
        JSONObject rt = o.optJSONObject("readTimes");
        TreeMap<Integer, Long> got = new TreeMap<Integer, Long>();
        boolean other = false;
        if (rt != null) for (Iterator<String> it = rt.keys(); it.hasNext(); ) {
            String k = it.next();
            long ts;
            try { ts = Long.parseLong(k.trim()); } catch (NumberFormatException e) { continue; }
            if (ts > 100000000000L) ts /= 1000;
            int d = day((ts + 6 * 3600L) * 1000L);   // 零点往后 6 小时再取日期：容得下键差几个小时
            if (d / 100 != ym) { other = true; continue; }
            long v = Math.max(0, Math.min(86400, rt.optLong(k, 0)));
            Long was = got.get(d);
            got.put(d, Math.min(86400, v + (was == null ? 0 : was)));
        }
        if (got.isEmpty() && (other || o.optLong("totalReadTime", 0) > 0)) return false;
        for (int d = ym * 100 + 1; d <= ym * 100 + 31; d++) days.remove(String.valueOf(d));
        for (Map.Entry<Integer, Long> e : got.entrySet()) if (e.getValue() > 0) days.put(String.valueOf(e.getKey()), e.getValue());
        return true;
    }

    /** readLongest → [{t, s}]，按接口给的顺序，至多 RANK_MAX 条。 */
    static JSONArray rank(JSONObject o) throws JSONException {
        JSONArray out = new JSONArray(), a = o.optJSONArray("readLongest");
        for (int i = 0; a != null && i < a.length() && out.length() < RANK_MAX; i++) {
            JSONObject x = a.optJSONObject(i);
            if (x == null) continue;
            JSONObject b = x.optJSONObject("book"), al = x.optJSONObject("albumInfo");
            String t = b == null ? "" : b.optString("title", "");
            if (t.length() == 0 && al != null) t = al.optString("name", "");
            long s = x.optLong("readTime", 0);
            if (t.length() == 0 || s <= 0) continue;
            JSONObject r = new JSONObject();
            r.put("t", WeReadApi.clip(t, 80));
            r.put("s", s);
            out.put(r);
        }
        return out;
    }

    /** 取一次。不抛异常：失败时已经取到的月份照样留下，原因写在 err / errKind，下次接着补。 */
    static JSONObject refresh(WeReadApi.Transport t, String key, JSONObject old, long now) {
        JSONObject h;
        try { h = old == null ? new JSONObject() : new JSONObject(old.toString()); } catch (JSONException e) { h = new JSONObject(); }
        try {
            h.put("v", 1);
            h.put("tryAt", now);
            h.remove("err"); h.remove("errKind");
            JSONObject days = h.optJSONObject("days"), months = h.optJSONObject("months");
            if (days == null) h.put("days", days = new JSONObject());
            if (months == null) h.put("months", months = new JSONObject());
            int cur = day(now) / 100;
            try {
                for (int i = 0; i < MONTHS; i++) {   // 先取最近的：中途断网也先看到最近几个月
                    int ym = addMonths(cur, -i);
                    if (!need(months, ym)) continue;
                    if (merge(days, ym, WeReadApi.call(t, key, WeReadApi.READDATA, WeReadApi.params("mode", "monthly", "baseTime", Long.valueOf(monthStart(ym))))))
                        months.put(String.valueOf(ym), now);
                }
                h.put("rank", rank(WeReadApi.call(t, key, WeReadApi.READDATA, WeReadApi.params("mode", "annually", "baseTime", Long.valueOf(0)))));
                h.put("rankYear", cur / 100);
                h.put("at", now);
            } catch (WeReadApi.Failure f) {
                h.put("err", f.getMessage());
                h.put("errKind", f.kind);
            }
            int oldest = addMonths(cur, 1 - 2 * MONTHS);   // 留两年，够“去年”翻看；更早的丢掉
            for (JSONObject m : new JSONObject[] { days, months }) {
                java.util.ArrayList<String> drop = new java.util.ArrayList<String>();
                for (Iterator<String> it = m.keys(); it.hasNext(); ) { String k = it.next(); if (num(k) / (m == days ? 100 : 1) < oldest) drop.add(k); }
                for (String k : drop) m.remove(k);
            }
        } catch (JSONException ignored) { }
        return h;
    }

    private static int num(String s) { try { return Integer.parseInt(s); } catch (NumberFormatException e) { return 0; } }

    /** 每天读了几毫秒（和 ReadStore.allDays 一样的样子，统计页直接用）。 */
    static TreeMap<Integer, Long> days(JSONObject h) {
        TreeMap<Integer, Long> m = new TreeMap<Integer, Long>();
        JSONObject d = h == null ? null : h.optJSONObject("days");
        if (d != null) for (Iterator<String> it = d.keys(); it.hasNext(); ) { String k = it.next(); int n = num(k); long s = d.optLong(k, 0); if (n > 0 && s > 0) m.put(n, s * 1000L); }
        return m;
    }

    /** 从哪天起有数据（取到的最早一个月的 1 号）；一个月都没取到 = 0。 */
    static int since(JSONObject h) {
        JSONObject m = h == null ? null : h.optJSONObject("months");
        int min = 0;
        if (m != null) for (Iterator<String> it = m.keys(); it.hasNext(); ) { int k = num(it.next()); if (k > 0 && (min == 0 || k < min)) min = k; }
        return min == 0 ? 0 : min * 100 + 1;
    }

    /** 总览六个数（毫秒 / 天）。 */
    static final class Sum { long today, week, month, year, monthAvg; int streak; }

    static Sum sum(TreeMap<Integer, Long> all, int today) {
        Sum s = new Sum();
        int mon = ReadStats.monday(today);
        for (Map.Entry<Integer, Long> e : all.headMap(today, true).entrySet()) {
            int d = e.getKey(); long v = e.getValue();
            if (d == today) s.today = v;
            if (d >= mon) s.week += v;
            if (d / 100 == today / 100) s.month += v;
            if (d / 10000 == today / 10000) s.year += v;
        }
        s.monthAvg = s.month / Math.max(1, today % 100);
        int d = all.containsKey(today) ? today : ReadStats.addDays(today, -1);   // 今天还没读：从昨天往回数，不算断
        while (all.containsKey(d)) { s.streak++; d = ReadStats.addDays(d, -1); }
        return s;
    }
}
