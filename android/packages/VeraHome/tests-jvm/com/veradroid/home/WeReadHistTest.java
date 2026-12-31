package com.veradroid.home;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** WeReadHist（#717）：按月取、只补缺的月份、服务器没认 baseTime 时不当成“没读”、断网留住已取到的、六个数、排行。 */
public class WeReadHistTest {
    static int fails;
    static void check(boolean ok, String what) { if (!ok) { fails++; System.out.println("FAIL " + what); } }

    static final class Fake implements WeReadApi.Transport {
        final List<JSONObject> bodies = new ArrayList<JSONObject>();
        int failAfter = -1; boolean ignoreBase; String err;
        final TreeMap<Integer, Long> truth = new TreeMap<Integer, Long>();   // yyyymmdd → 秒
        @Override public WeReadApi.Response post(String u, Map<String, String> h, byte[] body, int cm, int rm) throws IOException {
            try {
                JSONObject b = new JSONObject(new String(body, "UTF-8"));
                bodies.add(b);
                if (failAfter >= 0 && bodies.size() > failAfter) throw new java.net.SocketTimeoutException("t");
                if (err != null) return new WeReadApi.Response(200, err.getBytes("UTF-8"));
                JSONObject o = new JSONObject();
                if ("annually".equals(b.getString("mode"))) {
                    o.put("readLongest", new JSONArray("[{\"book\":{\"title\":\"第九特区\"},\"readTime\":587940},{\"albumInfo\":{\"name\":\"有声书\"},\"readTime\":3600},{\"book\":{\"title\":\"\"},\"readTime\":5},{\"book\":{\"title\":\"没时长\"}}]"));
                } else {
                    int ym = ignoreBase ? 202612 : WeReadHist.day(b.getLong("baseTime") * 1000L) / 100;
                    long sum = 0; JSONObject rt = new JSONObject();
                    for (Map.Entry<Integer, Long> e : truth.entrySet()) if (e.getKey() / 100 == ym) {
                        rt.put(String.valueOf(WeReadHist.monthStart(ym) + (e.getKey() % 100 - 1) * 86400L), e.getValue()); sum += e.getValue();
                    }
                    if (!ignoreBase) o.put("baseTime", WeReadHist.monthStart(ym));
                    o.put("readTimes", rt); o.put("totalReadTime", sum);
                }
                return new WeReadApi.Response(200, o.toString().getBytes("UTF-8"));
            } catch (org.json.JSONException e) { throw new IOException("bad body"); }
        }
    }

    static long at(int day, int hour) { return (WeReadHist.monthStart(day / 100) + (day % 100 - 1) * 86400L + hour * 3600L) * 1000L; }

    public static void main(String[] a) throws Exception {
        String key = "wrk-TESTabcdef0123456789xyz";
        check(WeReadHist.monthStart(202612) == 1796054400L, "2026-12-01 00:00 +8 = " + WeReadHist.monthStart(202612));
        check(WeReadHist.addMonths(202601, -1) == 202512 && WeReadHist.addMonths(202512, 1) == 202601 && WeReadHist.addMonths(202612, -11) == 202601, "addMonths");
        Fake f = new Fake();
        for (int d = 20261220; d <= 20261226; d++) f.truth.put(d, 3600L);
        f.truth.put(20261201, 600L); f.truth.put(20260105, 7200L); f.truth.put(20261130, 60L);
        long now = at(20261227, 9);
        JSONObject h = WeReadHist.refresh(f, key, null, now);
        check(f.bodies.size() == 13, "first time: 12 months + rank, got " + f.bodies.size());
        check(!h.has("err") && h.getLong("at") == now, "ok");
        check(!f.bodies.toString().contains("wrk-"), "key not in the body");
        TreeMap<Integer, Long> days = WeReadHist.days(h);
        check(days.size() == f.truth.size() && days.get(20260105) == 7200000L, "days " + days);
        check(WeReadHist.since(h) == 20260101, "since " + WeReadHist.since(h));
        JSONArray rk = h.getJSONArray("rank");
        check(rk.length() == 2 && rk.getJSONObject(0).getString("t").equals("第九特区") && rk.getJSONObject(1).getString("t").equals("有声书"), "rank " + rk);
        WeReadHist.Sum s = WeReadHist.sum(days, 20261227);
        check(s.today == 0 && s.streak == 7, "today not read yet: streak counts from yesterday (" + s.streak + ")");
        check(s.week == 6 * 3600000L, "week = Mon 21 .. Sun 27: " + s.week);
        check(s.month == 7 * 3600000L + 600000L && s.monthAvg == s.month / 27, "month " + s.month);
        check(s.year == s.month + 60000L + 7200000L, "year " + s.year);
        check(WeReadHist.sum(days, 20261229).streak == 0, "a whole day missed: streak over");

        // 第二天：只补本月 + 排行；过了月初两天，上个月补最后一次以后就不再取
        f.bodies.clear(); f.truth.put(20261227, 1800L);
        check(!WeReadHist.due(h, now + 29 * 60000L) && WeReadHist.due(h, now + 30 * 60000L), "due again after 30 min (#761)");
        h = WeReadHist.refresh(f, key, h, at(20261228, 8));
        check(f.bodies.size() == 2, "next day: this month + rank, got " + f.bodies.size());
        check(WeReadHist.days(h).get(20261227) == 1800000L, "new day merged");
        f.bodies.clear(); h = WeReadHist.refresh(f, key, h, at(20270104, 8));
        check(f.bodies.size() == 3, "new year: January + December once more + rank, got " + f.bodies.size());
        f.bodies.clear(); h = WeReadHist.refresh(f, key, h, at(20270105, 8));
        check(f.bodies.size() == 2, "December is final now, got " + f.bodies.size());

        // 中途断网：已经取到的月份留着，下次只补剩下的
        Fake g = new Fake(); g.truth.putAll(f.truth); g.failAfter = 4;
        JSONObject p = WeReadHist.refresh(g, key, null, now);
        check(p.getInt("errKind") == WeReadApi.E_OFFLINE && p.getJSONObject("months").length() == 4 && !p.has("at"), "offline half way keeps 4 months");
        check(WeReadHist.due(p, now + 31 * 60000L) && !WeReadHist.due(p, now + 60000L), "retry after 30 min");
        g.failAfter = -1; g.bodies.clear(); p = WeReadHist.refresh(g, key, p, now + 31 * 60000L);
        check(!p.has("err") && g.bodies.size() == 10, "continues: this month again + 8 missing + rank, got " + g.bodies.size());

        // 服务器没认 baseTime（每次都回本月）：别的月份不能记成“一天没读”
        Fake i = new Fake(); i.truth.putAll(f.truth); i.ignoreBase = true;
        JSONObject q = WeReadHist.refresh(i, key, null, now);
        check(q.getJSONObject("months").length() == 1 && WeReadHist.since(q) == 20261201, "ignored baseTime: only the real month is stored " + q.getJSONObject("months"));
        check(!WeReadHist.merge(new JSONObject(), 202611, new JSONObject("{\"totalReadTime\":60}")), "total without days is not an empty month");
        check(WeReadHist.merge(new JSONObject(), 202611, new JSONObject("{\"totalReadTime\":0,\"readTimes\":{}}")), "a month without reading is fine");

        // Key 失效：不再自动试
        Fake k = new Fake(); k.err = "{\"errcode\":-2012}";
        JSONObject e = WeReadHist.refresh(k, key, h, now);
        check(e.getInt("errKind") == WeReadApi.E_AUTH && !WeReadHist.due(e, now + 99 * 3600000L) && WeReadHist.days(e).size() > 5, "bad key: keeps the data, stops");
        System.out.println(fails == 0 ? "WeReadHistTest: ok" : "WeReadHistTest: " + fails + " failed");
        if (fails > 0) System.exit(1);
    }
}
