package com.veradroid.home;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStreamReader;
import java.io.FileInputStream;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

/**
 * R58（#457）首页微信读书卡片的数据层：按天的柱子、今日时长、本月、封面地址白名单、缺数据怎么降级、
 * 底部一行在各种宽度 / 中英日下不截断（以前“本周 · 比上周日均 +4%”单行截断成“+4°”）。
 * 编译：WeReadApi + I18nTable + 本文件 + AOSP org.json（tests/weread-test.sh）；参数 1 = assets/i18n 目录。
 */
public class WeReadCardTest {
    static int fails = 0;
    static void check(boolean ok, String what) { if (!ok) { fails++; System.out.println("FAIL " + what); } }

    static final TimeZone SH = TimeZone.getTimeZone("Asia/Shanghai");

    static long mondaySec(long nowMs, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(nowMs);
        int dow = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        c.add(Calendar.DAY_OF_MONTH, -dow);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis() / 1000;
    }

    static long monthSec(long nowMs, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(nowMs);
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis() / 1000;
    }

    static I18nTable table(String dir, String lang) throws Exception {
        I18nTable t = new I18nTable();
        InputStreamReader r = new InputStreamReader(new FileInputStream(dir + "/" + lang + ".txt"), "UTF-8");
        try { t.load(r); } finally { r.close(); }
        return t;
    }

    /** 和 L.f 一样：先按含 {0} 的整句查表，再填变量；zh = 不查表。 */
    static WeReadApi.Tr tr(final I18nTable t) {
        return new WeReadApi.Tr() {
            @Override public String f(String zh, Object... args) {
                String s = t == null ? zh : t.lookup(zh);
                if (s == null) { fails++; System.out.println("FAIL i18n missing: " + zh); s = zh; }
                for (int i = 0; i < args.length; i++) s = s.replace("{" + i + "}", String.valueOf(args[i]));
                return s;
            }
        };
    }

    /** 估算字宽：中日文字 1 em、拉丁字母数字 0.58 em、空格 0.3 em（比真实字体偏宽，测试更严）。 */
    static WeReadApi.Measure measure(final float px) {
        return new WeReadApi.Measure() {
            @Override public float width(String s) {
                float w = 0;
                for (int i = 0; i < s.length(); i++) {
                    char ch = s.charAt(i);
                    w += ch == ' ' ? 0.3f * px : ch > 0x2e7f ? px : 0.58f * px;
                }
                return w;
            }
        };
    }

    static JSONObject fullCache(long now) throws Exception {
        long base = mondaySec(now, TimeZone.getDefault());
        JSONObject wk = new JSONObject("{\"baseTime\":" + base + ",\"totalReadTime\":68760,\"compare\":0.04,\"readDays\":6,\"readTimes\":{"
            + "\"" + base + "\":7200,\"" + (base + 86400) + "\":9000,\"" + (base + 2 * 86400) + "\":5400,\"" + (base + 3 * 86400) + "\":3600,"
            + "\"" + (base + 4 * 86400) + "\":600,\"" + (base + 5 * 86400) + "\":1380,\"" + (base + 6 * 86400) + "\":0}}");
        JSONObject c = new JSONObject();
        c.put("v", 1);
        c.put("week", WeReadApi.week(wk));
        c.put("month", WeReadApi.month(new JSONObject("{\"baseTime\":" + monthSec(now, TimeZone.getDefault()) + ",\"totalReadTime\":219360,\"readDays\":19}")));
        JSONObject r = WeReadApi.reading(new JSONObject("{\"books\":[{\"bookId\":\"3300\",\"title\":\"明亮的夜晚\",\"author\":\"崔恩荣\",\"readUpdateTime\":1765800000,"
            + "\"cover\":\"https://cdn.weread.qq.com/weread/cover/22/s_3300.jpg\"}]}"));
        r.put("progress", 59);
        c.put("reading", r);
        c.put("mark", new JSONObject("{\"text\":\"现在回想起来\",\"title\":\"明亮的夜晚\",\"at\":1}"));
        c.put("at", now);
        return c;
    }

    public static void main(String[] args) throws Exception {
        String dir = args.length > 0 ? args[0] : "android/packages/VeraHome/assets/i18n";
        long now = System.currentTimeMillis();

        // ------------------------------------------------ readTimes → 7 天
        long base = 1765728000L;   // 2025-12-15 周一 00:00 北京时间
        JSONArray d = WeReadApi.daily(new JSONObject("{\"" + base + "\":60,\"" + (base + 86400 * 2) + "\":120,\"" + (base + 86400 * 6 + 3600) + "\":30,"
            + "\"" + (base + 86400 * 7) + "\":999,\"" + (base - 86400) + "\":999,\"x\":5}"), base);
        check(d != null && d.length() == 7, "daily: 7 buckets");
        check(d.getLong(0) == 60 && d.getLong(1) == 0 && d.getLong(2) == 120 && d.getLong(6) == 30, "daily: buckets by day offset (got " + d + ")");
        check(d.getLong(3) + d.getLong(4) + d.getLong(5) == 0, "daily: buckets outside this week dropped");
        JSONArray dm = WeReadApi.daily(new JSONObject("{\"" + (base * 1000 + 86400000L) + "\":90}"), base);
        check(dm != null && dm.getLong(1) == 90, "daily: millisecond keys");
        check(WeReadApi.daily(new JSONObject("{}"), base) == null, "daily: empty readTimes -> null (no fake zeros)");
        check(WeReadApi.daily(null, base) == null && WeReadApi.daily(new JSONObject("{\"1\":5}"), 0) == null, "daily: missing -> null");
        check(WeReadApi.daily(new JSONObject("{\"" + base + "\":-5}"), base).getLong(0) == 0, "daily: negative clamped");
        // 本机时区不是北京：桶的时间戳差几个小时也落在对的那天
        JSONArray dz = WeReadApi.daily(new JSONObject("{\"" + (base + 86400 * 3 - 8 * 3600) + "\":40}"), base - 8 * 3600 + 3600);
        check(dz != null && dz.getLong(3) == 40, "daily: tolerant to a few hours of timezone skew");

        // ------------------------------------------------ 完整数据
        JSONObject full = fullCache(now);
        WeReadApi.Card v = WeReadApi.view(full, now, TimeZone.getDefault());
        int today = WeReadApi.weekday(now, TimeZone.getDefault());
        long[] expect = { 7200, 9000, 5400, 3600, 600, 1380, 0 };
        check(v.hasBars() && v.today == today && v.todaySec == expect[today], "today from readTimes");
        check(v.weekSec == 68760 && v.monthSec == 219360, "week / month seconds");
        check(v.cmp != null && Math.abs(v.cmp - 0.04) < 1e-9, "compare kept");
        check(v.hasBook() && "明亮的夜晚".equals(v.title) && "崔恩荣".equals(v.author) && v.progress == 59, "book");
        check("https://cdn.weread.qq.com/weread/cover/22/s_3300.jpg".equals(v.cover), "cover url kept");
        check("现在回想起来".equals(v.markText), "mark");
        float[] lv = WeReadApi.barLevels(v.daily);
        check(lv.length == 7 && lv[1] == 1f && lv[6] == 0f && lv[0] > 0.79f && lv[0] < 0.81f, "bar levels normalised to the longest day");
        check(WeReadApi.barLevels(new long[7])[3] == 0f, "all-zero week: flat bars, no divide by zero");

        // ------------------------------------------------ 缺数据降级
        // 1) 旧缓存（R58 之前）：没有 daily、没有 month → 不画柱子，大字用本周，底部只有本周 + 对比
        JSONObject old = new JSONObject(full.toString());
        old.getJSONObject("week").remove("daily");
        old.remove("month");
        WeReadApi.Card vo = WeReadApi.view(old, now, TimeZone.getDefault());
        check(!vo.hasBars() && vo.todaySec == -1 && vo.weekSec == 68760 && vo.monthSec == -1, "old cache: no bars, no today, week still shown");
        List<String> so = WeReadApi.statsVariants(vo, tr(null));
        check(!so.isEmpty() && !so.get(0).contains("本月"), "old cache: no month segment (not a fake 0): " + so);
        check(!so.get(0).contains("本周 ") && so.get(0).contains("+4%"), "old cache: big number already is the week total, stats line keeps only the compare: " + so);
        // 2) 新的一周还没刷新：没有柱子、没有对比，标上次那一周
        WeReadApi.Card vs = WeReadApi.view(full, now + 8 * 86400000L, TimeZone.getDefault());
        check(!vs.hasBars() && vs.weekSec == -1 && vs.staleWeekSec == 68760 && vs.cmp == null, "stale week: last week's total only");
        // 3) 上个月的 month
        WeReadApi.Card vm = WeReadApi.view(full, now + 40 * 86400000L, TimeZone.getDefault());
        check(vm.monthSec == -1, "stale month hidden");
        check(WeReadApi.statsVariants(vm, tr(null)).isEmpty(), "stale week + stale month: stats line hidden entirely");
        // 4) 没有在读的书、没有划线、封面地址不可信
        JSONObject nb = new JSONObject(full.toString());
        nb.remove("reading"); nb.remove("mark");
        WeReadApi.Card vn = WeReadApi.view(nb, now, TimeZone.getDefault());
        check(!vn.hasBook() && vn.cover == null && vn.markText == null, "no book / mark -> blocks hidden");
        JSONObject bc = new JSONObject(full.toString());
        bc.getJSONObject("reading").put("cover", "http://evil.example.com/x.jpg");
        check(WeReadApi.view(bc, now, TimeZone.getDefault()).cover == null, "untrusted cover url dropped");
        bc.getJSONObject("reading").remove("progress");
        check(WeReadApi.view(bc, now, TimeZone.getDefault()).progress == -1, "no progress -> no bar");
        // 5) 空缓存
        WeReadApi.Card ve = WeReadApi.view(null, now, TimeZone.getDefault());
        check(!ve.hasBars() && !ve.hasBook() && ve.weekSec == -1 && ve.staleWeekSec == -1, "null cache");
        // 6) 对比 0 → “持平”，不写“+0%”
        JSONObject flat = new JSONObject(full.toString());
        flat.getJSONObject("week").put("cmp", 0.001);
        List<String> sf = WeReadApi.statsVariants(WeReadApi.view(flat, now, TimeZone.getDefault()), tr(null));
        check(sf.get(0).endsWith("与上周日均持平") && !sf.get(0).contains("+0%"), "flat compare wording: " + sf.get(0));

        // ------------------------------------------------ 封面地址白名单
        // #777 导入书的封面地址：_parsecover 后面多余的字截掉，http / “//” 换成 https
        String pc = "https://res.weread.qq.com/wrepub/CB_X_parsecover";
        check(pc.equals(WeReadApi.coverUrlFix(pc + "%epub))")), "cover fix: tail after _parsecover");
        check(pc.equals(WeReadApi.coverUrlFix("http" + pc.substring(5))), "cover fix: http -> https");
        check(pc.equals(WeReadApi.coverUrlFix(" " + pc.substring(6))), "cover fix: // -> https");
        check("https://cdn.weread.qq.com/a.jpg?x=1".equals(WeReadApi.coverUrlFix("https://cdn.weread.qq.com/a.jpg?x=1")), "cover fix: others untouched");
        check("".equals(WeReadApi.coverUrlFix(null)), "cover fix: null");
        check(WeReadApi.coverUrlOk("https://cdn.weread.qq.com/weread/cover/1/s.jpg"), "cover: weread cdn");
        check(WeReadApi.coverUrlOk("https://wfqqreader-1252317822.image.myqcloud.com/cover/1/s.jpg"), "cover: myqcloud");
        check(WeReadApi.coverUrlOk("https://res.weread.qpic.cn/a.jpg"), "cover: qpic");
        for (String bad : new String[] { null, "", "http://cdn.weread.qq.com/a.jpg", "https://qq.com.evil.com/a.jpg", "https://evilqq.com/a.jpg",
                "https://user@cdn.weread.qq.com/a.jpg", "https://cdn.weread.qq.com:8443/a.jpg", "https://cdn.weread.qq.com/a b.jpg", "https://.qq.com/a", "file:///etc/passwd" })
            check(!WeReadApi.coverUrlOk(bad), "cover rejected: " + bad);
        JSONObject sh = WeReadApi.reading(new JSONObject("{\"books\":[{\"bookId\":\"1\",\"title\":\"t\",\"readUpdateTime\":5,\"cover\":\"http://x.example.com/a.jpg\"}]}"));
        check(sh != null && !sh.has("cover"), "reading(): bad cover not cached");
        check("address".equals(sh.optString("coverWhy")) && !sh.toString().contains("example.com"), "reading(): only the reason is kept, not the address");
        check("https://x.qq.com/a.jpg".equals(WeReadApi.reading(new JSONObject("{\"books\":[{\"bookId\":\"1\",\"title\":\"t\",\"readUpdateTime\":5,\"cover\":\"http://x.qq.com/a.jpg\"}]}")).optString("cover")), "reading(): http cover of an allowed host is fetched over https");

        // ------------------------------------------------ 本月接口失败（不是 Key 失效）沿用上次
        WeReadApi.Transport t = new WeReadApi.Transport() {
            @Override public WeReadApi.Response post(String u, java.util.Map<String, String> h, byte[] body, int cm, int rm) throws java.io.IOException {
                String b = new String(body, "UTF-8");
                String r;
                if (b.contains("\"monthly\"")) r = "{\"errcode\":-1}";
                else if (b.contains("/readdata/detail")) r = "{\"baseTime\":" + mondaySec(System.currentTimeMillis(), TimeZone.getDefault()) + ",\"totalReadTime\":60}";
                else r = "{}";
                return new WeReadApi.Response(200, r.getBytes("UTF-8"));
            }
        };
        JSONObject r2 = WeReadApi.refresh(t, "wrk-TESTabcdef0123456789xyz", full, now);
        check(r2.has("month") && r2.getJSONObject("month").getLong("sec") == 219360, "monthly failure keeps last month");
        check(!r2.getJSONObject("week").has("daily"), "no readTimes in reply -> no daily (bars hidden)");
        JSONObject r3 = WeReadApi.refresh(t, "wrk-TESTabcdef0123456789xyz", null, now);
        check(!r3.has("month"), "monthly failure without old -> no month");

        // ------------------------------------------------ 底部一行：各种宽度、中英日都不截断
        // 宽度 = 屏宽 - 左右边距 38dp；density 按机型估：KT 600 宽 ≈1.0、KPW4 1072 ≈2.0、PW6 1072/1236 ≈2.0–2.6
        int[][] screens = { { 600, 100 }, { 758, 100 }, { 1072, 200 }, { 1236, 200 }, { 1236, 260 }, { 1448, 200 } };
        String[] langs = { "zh", "en", "ja" };
        for (String lang : langs) {
            I18nTable tb = "zh".equals(lang) ? null : table(dir, lang);
            // 日文缺词条回退英文那一层 12-25 拿掉了（I18nTable 不再有 fallback），这个测试当时没跟着改，JVM 部分从那以后就编不过；
            // 本机一直没有 org.json 源码、这一段被跳过，所以没人发现
            if ("ja".equals(lang)) tb.colon = "：";
            List<String> vars = WeReadApi.statsVariants(v, tr(tb));
            check(vars.size() >= 3, lang + ": several variants");
            check(vars.get(0).contains("+4%"), lang + ": full variant has the compare: " + vars.get(0));
            for (String s : vars) {
                check(s.indexOf('…') < 0 && s.indexOf('°') < 0, lang + ": no ellipsis / degree sign: " + s);
                if ("en".equals(lang)) check(!I18nTable.hasCjk(s), "en: fully translated: " + s);
                if (s.contains("%")) check(s.contains("+4%"), lang + ": percentage never cut: " + s);
            }
            for (int[] sc : screens) {
                float dens = sc[1] / 100f;
                float avail = sc[0] - 38 * dens;
                WeReadApi.Measure m = measure(13 * dens);
                int i = WeReadApi.pickFit(vars, avail, m);
                if (i >= 0) check(m.width(vars.get(i)) <= avail, lang + " " + sc[0] + "px: picked variant fits");
                else check(m.width(vars.get(vars.size() - 1)) > avail, lang + " " + sc[0] + "px: wrap only when nothing fits");
                // 以前的问题宽度：PW6 上单行放得下（不需要换行），并且是带对比的写法
                if (sc[0] >= 1072) check(i >= 0 && vars.get(i).contains("%"), lang + " " + sc[0] + "px@" + dens + ": fits on one line with the compare (" + (i < 0 ? "-" : vars.get(i)) + ")");
                if (sc[0] == 600 && "zh".equals(lang)) check(i >= 0, "zh KT 600px: some variant fits on one line");
            }
            // 极窄（比如横屏分栏 / 大字号）：都放不下 → -1（整句换行显示，不截断）
            check(WeReadApi.pickFit(vars, 40, measure(13)) == -1, lang + ": very narrow -> wrap");
            check(WeReadApi.pickFit(vars, 0, measure(13)) == -1, lang + ": zero width -> wrap");
        }

        // ------------------------------------------------ 柱子标签、大字单位
        for (String lang : langs) {
            check(WeReadApi.weekdayLabels(lang).length == 7, lang + ": 7 weekday labels");
            check(WeReadApi.units(lang).length == 2, lang + ": units");
        }
        check("一".equals(WeReadApi.weekdayLabels("zh")[0]) && "日".equals(WeReadApi.weekdayLabels("zh")[6]) && "月".equals(WeReadApi.weekdayLabels("ja")[0]), "weekday labels");
        long[] hm = WeReadApi.hm(5000);
        check(hm[0] == 1 && hm[1] == 23 && WeReadApi.hm(2520)[0] == 0 && WeReadApi.hm(2520)[1] == 42 && WeReadApi.hm(-1)[1] == 0, "hm");
        // 词条齐全（卡片上新加的固定文字）
        for (String lang : new String[] { "en", "ja" }) {
            I18nTable tb = table(dir, lang);
            for (String k : new String[] { "今日阅读", "本周阅读", "上次取到的一周", "现在在读", "已读 {0}%", "本月 {0} 小时", "本周 {0} 小时", "比上周日均 {0}", "比上周 {0}",
                    "与上周日均持平", "与上周持平", "微信读书", "打开 ›", "来自微信读书", "—— 最新划线 ·《{0}》" })
                check(tb.lookup(k) != null, lang + ".txt: missing " + k);
        }

        if (fails == 0) System.out.println("WeReadCardTest: ok");
        System.exit(fails == 0 ? 0 : 1);
    }
}
