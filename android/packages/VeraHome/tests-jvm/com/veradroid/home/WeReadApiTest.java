package com.veradroid.home;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/**
 * 微信读书（R28，WeReadApi.java）：回包解析（字段按官方 Skill 文档 readdata.md / shelf.md / book.md / notes.md 的说明拼的回包）、
 * 5 个接口的白名单、错误码、刷新流程、Key 的存放和权限。不连网：Transport 换成假的。
 * java com.veradroid.home.WeReadApiTest（tests/weread-test.sh 编译时用真的 org.json 源码）
 */
public class WeReadApiTest {
    static int fails = 0;
    static void check(boolean ok, String what) { if (!ok) { fails++; System.out.println("FAIL " + what); } }

    static final String KEY = "wrk-TESTabcdef0123456789xyz";

    // ---- 按文档字段拼的回包（文档只给了请求示例和字段表，没有完整回包示例）
    static final String READDATA = "{\"baseTime\":%d,\"readTimes\":{\"%d\":3600},\"readDays\":3,\"totalReadTime\":12600,"
        + "\"dayAverageReadTime\":1800,\"compare\":0.2,\"readLongest\":[{\"book\":{\"bookId\":\"695233\",\"title\":\"三体\"},\"readTime\":7200}],"
        + "\"readStat\":[{\"stat\":\"读过\",\"counts\":\"2本\"}],\"upgrade_info\":{\"msg\":\"x\"}}";
    static final String SHELF = "{\"books\":["
        + "{\"bookId\":\"111\",\"title\":\"读完的书\",\"author\":\"甲\",\"readUpdateTime\":1765900000,\"finishReading\":1,\"secret\":0},"
        + "{\"bookId\":\"695233\",\"title\":\"三体\",\"author\":\"刘慈欣\",\"readUpdateTime\":1765800000,\"finishReading\":0,\"secret\":0,\"readerLink\":\"https://x\"},"
        + "{\"bookId\":\"222\",\"title\":\"旧书\",\"author\":\"乙\",\"readUpdateTime\":1700000000,\"finishReading\":0,\"secret\":1}],"
        + "\"albums\":[{\"albumInfo\":{\"albumId\":\"a1\",\"name\":\"有声书\"},\"albumInfoExtra\":{\"secret\":0,\"lectureReadUpdateTime\":1769999999}}],"
        + "\"mp\":{},\"bookCount\":3}";
    static final String PROGRESS = "{\"bookId\":\"695233\",\"book\":{\"chapterUid\":12,\"chapterOffset\":300,\"progress\":45,\"updateTime\":1765800000,\"recordReadingTime\":36000,\"isStartReading\":1},\"timestamp\":1765900000}";
    static final String NOTEBOOKS = "{\"totalBookCount\":5,\"totalNoteCount\":80,\"hasMore\":1,\"books\":[{\"bookId\":\"695233\",\"book\":{\"title\":\"三体\",\"author\":\"刘慈欣\"},"
        + "\"reviewCount\":2,\"noteCount\":10,\"bookmarkCount\":1,\"readingProgress\":45,\"markedStatus\":0,\"sort\":1765850000}]}";
    static final String MARKS = "{\"updated\":["
        + "{\"bookmarkId\":\"b1\",\"bookId\":\"695233\",\"chapterUid\":12,\"markText\":\"弱小和无知不是生存的障碍，傲慢才是。\",\"createTime\":1765840000,\"type\":1,\"range\":\"10-30\",\"colorStyle\":1},"
        + "{\"bookmarkId\":\"b2\",\"bookId\":\"695233\",\"chapterUid\":3,\"markText\":\"给岁月以文明，\\n而不是给文明以岁月。\",\"createTime\":1765849999,\"type\":1,\"range\":\"5-9\",\"colorStyle\":2}],"
        + "\"chapters\":[{\"chapterUid\":12,\"chapterIdx\":12,\"title\":\"第十二章\"}],\"book\":{\"title\":\"三体\"}}";

    /** 假的发送层：记下每次请求，按 api_name 回包。 */
    static final class Fake implements WeReadApi.Transport {
        final List<JSONObject> bodies = new ArrayList<JSONObject>();
        final List<Map<String, String>> heads = new ArrayList<Map<String, String>>();
        final Map<String, String> replies = new HashMap<String, String>();
        final Map<String, IOException> throwFor = new HashMap<String, IOException>();
        int code = 200;
        String url;
        @Override public WeReadApi.Response post(String u, Map<String, String> h, byte[] body, int cm, int rm) throws IOException {
            url = u;
            try {
                JSONObject b = new JSONObject(new String(body, "UTF-8"));
                bodies.add(b); heads.add(h);
                String api = b.getString("api_name");
                if (throwFor.containsKey(api)) throw throwFor.get(api);
                String r = replies.get(api);
                return new WeReadApi.Response(code, (r == null ? "{\"errcode\":-1}" : r).getBytes("UTF-8"));
            } catch (org.json.JSONException e) { throw new IOException("bad body"); }
        }
    }

    static long mondayNow() {
        Calendar c = Calendar.getInstance(TimeZone.getDefault());
        int dow = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        c.add(Calendar.DAY_OF_MONTH, -dow);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis() / 1000;
    }

    static Fake fakeAll() {
        Fake f = new Fake();
        long base = mondayNow();
        f.replies.put("/readdata/detail", String.format(READDATA, base, base));   // weekly / monthly 同一个回包（测试够用）
        f.replies.put("/shelf/sync", SHELF);
        f.replies.put("/book/getprogress", PROGRESS);
        f.replies.put("/user/notebooks", NOTEBOOKS);
        f.replies.put("/book/bookmarklist", MARKS);
        return f;
    }

    static boolean rejects(String api, Map<String, Object> p) {
        try { WeReadApi.check(api, p); return false; } catch (IllegalArgumentException e) { return true; }
    }

    public static void main(String[] a) throws Exception {
        // ------------------------------------------------ 白名单
        check(WeReadApi.ALLOWED.size() == 5, "exactly 5 apis");
        for (String api : new String[] { "/store/search", "/html/import", "/review/list/mine", "/_list", "/book/info", "/book/readinfo", "/user/profile", "/book/recommend", "/readdata/detail ", "", null })
            check(rejects(api, WeReadApi.params()), "rejects " + api);
        check(!rejects("/readdata/detail", WeReadApi.params("mode", "weekly")), "readdata weekly ok");
        check(!rejects("/readdata/detail", WeReadApi.params("mode", "monthly")), "readdata monthly ok (R58)");
        check(rejects("/readdata/detail", WeReadApi.params("mode", "annually")), "readdata annually rejected");
        check(rejects("/readdata/detail", WeReadApi.params("mode", "overall")), "readdata overall rejected");
        check(rejects("/readdata/detail", WeReadApi.params()), "readdata without mode rejected");
        check(rejects("/readdata/detail", WeReadApi.params("mode", "weekly", "baseTime", 0)), "readdata extra param rejected");
        check(!rejects("/readdata/detail", WeReadApi.params("mode", "monthly", "baseTime", 1796054400L)), "readdata of one month ok (#717)");
        check(!rejects("/readdata/detail", WeReadApi.params("mode", "annually", "baseTime", 0L)), "readdata annually baseTime 0 ok (#717)");
        check(rejects("/readdata/detail", WeReadApi.params("mode", "annually", "baseTime", 1796054400L)), "readdata another year rejected");
        check(rejects("/readdata/detail", WeReadApi.params("mode", "monthly", "baseTime", 0L)), "readdata month 0 rejected");
        check(rejects("/readdata/detail", WeReadApi.params("mode", "weekly", "baseTime", 1796054400L)), "readdata weekly with baseTime rejected");
        check(!rejects("/shelf/sync", WeReadApi.params()), "shelf ok");
        // 在读那本的累计时长和开始时间（阅读小票，#717）：没给 / 不合理的不写
        JSONObject bt = new JSONObject(); WeReadApi.bookTime(new JSONObject(PROGRESS), bt, 1796400000000L);
        check(bt.optLong("rec") == 36000 && !bt.has("start"), "recordReadingTime kept, no start time invented");
        bt = new JSONObject(); WeReadApi.bookTime(new JSONObject("{\"book\":{\"startReadingTime\":1760000000,\"updateTime\":1765800000}}"), bt, 1796400000000L);
        check(bt.optLong("start") == 1760000000L && !bt.has("rec"), "start kept, no reading time invented");
        for (String bad : new String[] { "{\"startReadingTime\":0}", "{\"startReadingTime\":1797000000}", "{\"startReadingTime\":1765900000,\"updateTime\":1765800000}" }) {
            bt = new JSONObject(); WeReadApi.bookTime(new JSONObject("{\"book\":" + bad + "}"), bt, 1796400000000L);
            check(bt.length() == 0, "bad start time dropped: " + bad);
        }
        check(rejects("/shelf/sync", WeReadApi.params("x", 1)), "shelf with param rejected");
        check(!rejects("/user/notebooks", WeReadApi.params("count", 1)), "notebooks count 1 ok");
        check(rejects("/user/notebooks", WeReadApi.params("count", 20)), "notebooks count 20 rejected");
        check(rejects("/user/notebooks", WeReadApi.params("count", 1, "lastSort", 5)), "notebooks paging rejected");
        check(rejects("/user/notebooks", WeReadApi.params("params", "{\"count\":1}")), "params wrapper rejected");
        check(!rejects("/book/getprogress", WeReadApi.params("bookId", "695233")), "progress ok");
        check(!rejects("/book/bookmarklist", WeReadApi.params("bookId", "695233")), "bookmarklist ok");
        check(rejects("/book/bookmarklist", WeReadApi.params("bookid", "695233")), "bookmarklist wrong case rejected");
        check(rejects("/book/getprogress", WeReadApi.params("bookId", "1\"x")), "progress bad id rejected");
        check(rejects("/book/getprogress", WeReadApi.params("bookId", 695233)), "progress numeric id rejected");
        Fake none = new Fake();
        try { WeReadApi.call(none, KEY, "/html/import", WeReadApi.params()); check(false, "call import should throw"); }
        catch (IllegalArgumentException e) { check(none.bodies.isEmpty(), "nothing sent for a disallowed api"); check(e.getMessage().indexOf(KEY) < 0, "no key in whitelist error"); }

        // ------------------------------------------------ 请求格式（SKILL.md：平铺、带 skill_version、Bearer）
        JSONObject body = new JSONObject(new String(WeReadApi.body("/user/notebooks", WeReadApi.params("count", 1)), "UTF-8"));
        check("/user/notebooks".equals(body.getString("api_name")), "api_name");
        check(body.getInt("count") == 1 && !body.has("params"), "flat params");
        check("1.0.7".equals(body.getString("skill_version")), "skill_version 1.0.7");
        check(WeReadApi.URL.equals("https://i.weread.qq.com/api/agent/gateway"), "gateway url");

        // ------------------------------------------------ 解析
        long base = mondayNow();
        JSONObject wk = WeReadApi.week(new JSONObject(String.format(READDATA, base, base)));
        check(wk.getLong("sec") == 12600, "totalReadTime seconds");
        check(Math.abs(wk.getDouble("cmp") - 0.2) < 1e-9, "compare");
        check(wk.getInt("days") == 3 && wk.getLong("base") == base, "readDays / baseTime");
        check(!WeReadApi.week(new JSONObject("{\"totalReadTime\":60}")).has("cmp"), "no compare when absent");
        JSONObject rd = WeReadApi.reading(new JSONObject(SHELF));
        check(rd != null && "695233".equals(rd.getString("bookId")) && "三体".equals(rd.getString("title")), "reading = latest unfinished book (albums ignored)");
        check(WeReadApi.reading(new JSONObject("{\"books\":[{\"bookId\":\"1\",\"finishReading\":1,\"readUpdateTime\":5}]}")) == null, "all finished -> none");
        check(WeReadApi.reading(new JSONObject("{}")) == null, "empty shelf");
        check(WeReadApi.progress(new JSONObject(PROGRESS)) == 45, "progress 45");
        check(WeReadApi.progress(new JSONObject("{\"book\":{\"progress\":1}}")) == 1, "progress 1 means 1%");
        check(WeReadApi.progress(new JSONObject("{\"book\":{}}")) == -1, "progress missing");
        JSONObject nb = WeReadApi.notebook(new JSONObject(NOTEBOOKS));
        check(nb != null && "695233".equals(nb.getString("bookId")) && "三体".equals(nb.getString("title")), "notebook first book");
        check(WeReadApi.notebook(new JSONObject("{\"books\":[]}")) == null, "no notebooks");
        JSONObject mk = WeReadApi.latestMark(new JSONObject(MARKS), "x");
        check(mk != null && mk.getString("text").equals("给岁月以文明， 而不是给文明以岁月。") && mk.getLong("at") == 1765849999L, "latest highlight by createTime, whitespace folded");
        check("三体".equals(mk.getString("title")), "mark book title");
        check(WeReadApi.latestMark(new JSONObject("{\"updated\":[]}"), "t") == null, "no highlights");
        // #671：最近的几条划线（新的在前），给“随机一条”用
        org.json.JSONArray ms = WeReadApi.marks(new JSONObject(MARKS), "x", 20);
        check(ms.length() == 2 && ms.getJSONObject(0).getLong("at") == 1765849999L && ms.getJSONObject(1).getString("text").startsWith("弱小和无知"), "marks: newest first");
        check("三体".equals(ms.getJSONObject(1).getString("title")), "marks carry the book title");
        check(WeReadApi.marks(new JSONObject(MARKS), "x", 1).length() == 1, "marks: at most max");
        check(WeReadApi.marks(new JSONObject("{\"updated\":[{\"markText\":\"  \"}]}"), "t", 5).length() == 0, "marks: blank highlights skipped");
        check(WeReadApi.marks(new JSONObject("{}"), "t", 5).length() == 0 && WeReadApi.marks(null, "t", 5).length() == 0, "marks: nothing to read");
        // 卡片上显示哪一句
        JSONObject qc = new JSONObject();
        qc.put("mark", ms.getJSONObject(0)); qc.put("marks", ms);
        String[] q = WeReadApi.quote(qc, WeReadApi.Q_LATEST, "自己的话", 7);
        check(q != null && q[0].startsWith("给岁月以文明") && "三体".equals(q[1]), "quote: latest by default (custom text ignored)");
        check(WeReadApi.quote(qc, WeReadApi.Q_RANDOM, null, 0)[0].startsWith("给岁月以文明") && WeReadApi.quote(qc, WeReadApi.Q_RANDOM, null, 1)[0].startsWith("弱小和无知")
            && WeReadApi.quote(qc, WeReadApi.Q_RANDOM, null, 2)[0].startsWith("给岁月以文明") && WeReadApi.quote(qc, WeReadApi.Q_RANDOM, null, -1)[0].startsWith("弱小和无知"), "quote: random walks the kept highlights by seed");
        q = WeReadApi.quote(qc, WeReadApi.Q_CUSTOM, "  路漫漫其修远兮，\n吾将上下而求索  ", 3);
        check("路漫漫其修远兮， 吾将上下而求索".equals(q[0]) && "".equals(q[1]), "quote: the reader's own sentence, cleaned, no source");
        check(WeReadApi.quote(qc, WeReadApi.Q_CUSTOM, "   ", 3)[0].startsWith("给岁月以文明"), "quote: empty custom text falls back to the latest highlight");
        check(WeReadApi.quote(null, WeReadApi.Q_CUSTOM, "一句话", 3)[0].equals("一句话"), "quote: custom works without any card data");
        JSONObject oldc = new JSONObject(); oldc.put("mark", ms.getJSONObject(1));
        check(WeReadApi.quote(oldc, WeReadApi.Q_RANDOM, null, 5)[0].startsWith("弱小和无知"), "quote: random on an old cache without marks falls back to the latest");
        check(WeReadApi.quote(new JSONObject(), WeReadApi.Q_RANDOM, null, 5) == null && WeReadApi.quote(null, WeReadApi.Q_LATEST, null, 5) == null, "quote: nothing to show");
        StringBuilder longs = new StringBuilder(); for (int i = 0; i < 300; i++) longs.append('字');
        check(WeReadApi.cleanCustom(longs.toString()).length() <= WeReadApi.CUSTOM_MAX + 1 && WeReadApi.cleanCustom(null).equals(""), "custom text is capped");
        WeReadApi.Card qv = WeReadApi.view(qc, 3600000L * 5 + 1, java.util.TimeZone.getTimeZone("UTC"), WeReadApi.Q_RANDOM, null);
        check(qv.markText.startsWith("弱小和无知") && qv.quoteMode == WeReadApi.Q_RANDOM && !qv.markOwn, "view: random pick by the hour");
        qv = WeReadApi.view(qc, 1, java.util.TimeZone.getTimeZone("UTC"), WeReadApi.Q_CUSTOM, "一句话");
        check("一句话".equals(qv.markText) && qv.markOwn && "".equals(qv.markTitle), "view: own sentence");
        check(WeReadApi.view(qc, 1, java.util.TimeZone.getTimeZone("UTC")).markText.startsWith("给岁月以文明"), "view: three-argument form still shows the latest");

        // ------------------------------------------------ 错误码
        String[][] errs = { { "{\"errcode\":-2010,\"errmsg\":\"x\"}", "2" }, { "{\"errcode\":-2012}", "2" }, { "{\"errcode\":-1,\"errmsg\":\"busy\"}", "3" }, { "not json", "4" } };
        for (String[] e : errs) {
            try { WeReadApi.parse(new WeReadApi.Response(200, e[0].getBytes("UTF-8"))); check(false, "should fail: " + e[0]); }
            catch (WeReadApi.Failure f) {
                check(f.kind == Integer.parseInt(e[1]), "kind for " + e[0] + " = " + f.kind);
                if (f.kind == WeReadApi.E_AUTH) check("连接已失效，请重新获取 Key".equals(f.getMessage()), "auth message");
            }
        }
        try { WeReadApi.parse(new WeReadApi.Response(502, "<html>".getBytes("UTF-8"))); check(false, "502"); } catch (WeReadApi.Failure f) { check(f.kind == WeReadApi.E_SERVER && f.getMessage().contains("502"), "http 502"); }
        check(WeReadApi.parse(new WeReadApi.Response(200, "{\"errcode\":0,\"books\":[]}".getBytes("UTF-8"))).has("books"), "errcode 0 ok");
        check(WeReadApi.parse(new WeReadApi.Response(200, "{\"books\":[]}".getBytes("UTF-8"))).has("books"), "no errcode ok");

        // ------------------------------------------------ 一次完整刷新
        Fake f = fakeAll();
        long now = System.currentTimeMillis();
        JSONObject c = WeReadApi.refresh(f, KEY, null, now);
        check(c.optJSONArray("marks") != null && c.getJSONArray("marks").length() == 2, "refresh keeps the recent highlights for the random pick");
        check(f.bodies.size() == 6, "6 requests (readdata weekly + monthly), got " + f.bodies.size());
        String[] order = { "/readdata/detail", "/readdata/detail", "/shelf/sync", "/book/getprogress", "/user/notebooks", "/book/bookmarklist" };
        for (int i = 0; i < Math.min(6, f.bodies.size()); i++) {
            JSONObject b = f.bodies.get(i);
            check(order[i].equals(b.getString("api_name")), "order " + i);
            check("1.0.7".equals(b.getString("skill_version")), "version in " + order[i]);
            check(WeReadApi.ALLOWED.contains(b.getString("api_name")), "allowed " + i);
            check(("Bearer " + KEY).equals(f.heads.get(i).get("Authorization")), "bearer header " + i);
            check(b.toString().indexOf(KEY) < 0, "key not in body " + i);
        }
        check("weekly".equals(f.bodies.get(0).getString("mode")), "weekly mode sent");
        check("monthly".equals(f.bodies.get(1).getString("mode")), "monthly mode sent");
        check(f.bodies.get(4).getInt("count") == 1, "notebooks count 1 sent");
        check(c.getJSONObject("month").getLong("sec") == 12600, "cache month");
        check("https://i.weread.qq.com/api/agent/gateway".equals(f.url), "posted to gateway");
        check(c.getJSONObject("week").getLong("sec") == 12600, "cache week");
        check(c.getJSONObject("reading").getInt("progress") == 45 && "三体".equals(c.getJSONObject("reading").getString("title")), "cache reading");
        check(!c.getJSONObject("reading").has("bookId"), "cache keeps no bookId");
        check(c.getJSONObject("mark").getString("text").startsWith("给岁月以文明"), "cache mark");
        check(c.getLong("at") == now && c.optBoolean("upgrade"), "cache at / upgrade flag");
        check(c.toString().indexOf(KEY) < 0 && c.toString().indexOf("Bearer") < 0, "no key in cache");
        check(c.toString().indexOf("readLongest") < 0 && c.toString().indexOf("readerLink") < 0, "cache only keeps card fields");
        check(WeReadApi.weekSec(c, now, TimeZone.getDefault()) == 12600, "weekSec this week");
        check(WeReadApi.weekSec(c, now + 8 * 86400000L, TimeZone.getDefault()) == -1, "weekSec next week = stale");

        // 后面几个接口失败（不是 Key 失效）：沿用上次的那一块
        Fake f2 = fakeAll();
        f2.replies.put("/shelf/sync", "{\"errcode\":-1}");
        f2.throwFor.put("/user/notebooks", new SocketTimeoutException("t"));
        JSONObject c2 = WeReadApi.refresh(f2, KEY, c, now + 1);
        check("三体".equals(c2.getJSONObject("reading").getString("title")) && c2.getJSONObject("mark").has("text"), "partial failure keeps old blocks");
        // 第一个接口 Key 失效：整次失败
        Fake f3 = fakeAll();
        f3.replies.put("/readdata/detail", "{\"errcode\":-2012,\"errmsg\":\"expired\"}");
        try { WeReadApi.refresh(f3, KEY, c, now); check(false, "auth should throw"); }
        catch (WeReadApi.Failure e) {
            check(e.kind == WeReadApi.E_AUTH && f3.bodies.size() == 1, "auth stops after first call");
            JSONObject fc = WeReadApi.failed(c, e, now + 5);
            check(fc.getInt("errKind") == WeReadApi.E_AUTH && fc.getJSONObject("week").getLong("sec") == 12600, "failed() keeps last result");
            check(!WeReadApi.due(fc, now + 365L * 86400000L), "no automatic retry with an expired key");
        }
        // 后面的接口 Key 失效也整次失败
        Fake f4 = fakeAll();
        f4.replies.put("/book/bookmarklist", "{\"errcode\":-2010}");
        try { WeReadApi.refresh(f4, KEY, c, now); check(false, "auth later should throw"); } catch (WeReadApi.Failure e) { check(e.kind == WeReadApi.E_AUTH, "auth on later call"); }
        // 没网
        Fake f5 = fakeAll();
        f5.throwFor.put("/readdata/detail", new java.net.UnknownHostException("i.weread.qq.com"));
        try { WeReadApi.refresh(f5, KEY, c, now); check(false, "offline should throw"); }
        catch (WeReadApi.Failure e) {
            check(e.kind == WeReadApi.E_OFFLINE, "offline kind");
            JSONObject fc = WeReadApi.failed(c, e, now);
            check(!WeReadApi.due(fc, now + 10 * 60000L) && WeReadApi.due(fc, now + 31 * 60000L), "offline retry after 30 min");
        }

        // ------------------------------------------------ 刷新频率
        check(WeReadApi.due(null, now), "due when never fetched");
        check(!WeReadApi.due(c, now + 3600000L), "not due after 1 h");
        check(WeReadApi.due(c, now + 6 * 3600000L), "due after 6 h");

        // ------------------------------------------------ Key
        check(KEY.equals(WeReadApi.normalizeKey("  " + KEY + "\n")), "trim");
        check(KEY.equals(WeReadApi.normalizeKey("export WEREAD_API_KEY=" + KEY)), "export line");
        check(KEY.equals(WeReadApi.normalizeKey("Bearer " + KEY)), "bearer prefix");
        check(KEY.equals(WeReadApi.normalizeKey("\"" + KEY + "\"")), "quotes");
        check(WeReadApi.normalizeKey("sk-abc12345") == null && WeReadApi.normalizeKey("wrk-") == null && WeReadApi.normalizeKey("wrk-abc def123") == null && WeReadApi.normalizeKey(null) == null, "bad keys");
        String h = WeReadApi.hint(KEY);
        check(h.startsWith("wrk-TE") && h.endsWith("9xyz") && h.length() < 14 && !h.contains("abcdef0123"), "hint shows only both ends: " + h);

        // ------------------------------------------------ 存储：700 / 600，断开后都删掉
        File dir = new File(Files.createTempDirectory("wr").toFile(), "weread");
        WeReadApi.Vault v = new WeReadApi.Vault(dir);
        check(v.key() == null && !v.hasKey(), "empty vault");
        v.saveKey("Bearer " + KEY);
        check(KEY.equals(v.key()) && v.hasKey(), "key saved normalized");
        check("rw-------".equals(PosixFilePermissions.toString(Files.getPosixFilePermissions(v.keyFile().toPath()))), "key file 600");
        check("rwx------".equals(PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.toPath()))), "dir 700");
        v.saveCache(c);
        check("rw-------".equals(PosixFilePermissions.toString(Files.getPosixFilePermissions(v.cacheFile().toPath()))), "cache file 600");
        check(new String(Files.readAllBytes(v.cacheFile().toPath()), "UTF-8").indexOf(KEY) < 0, "key not in cache file");
        check(v.cache() != null && v.cache().getJSONObject("week").getLong("sec") == 12600, "cache round trip");
        String[] names = dir.list();
        check(names != null && names.length == 2, "only key + cache.json in the dir");
        try { v.saveKey("nonsense"); check(false, "bad key saved"); } catch (IOException e) { check(KEY.equals(v.key()), "bad key does not overwrite"); }
        v.clear();
        check(!v.keyFile().exists() && !v.cacheFile().exists() && v.key() == null && v.cache() == null, "disconnect deletes key and cache");
        // #671：卡片上那句话的选择也放在这个私有目录里（600）；没存过 = 最新一条；乱七八糟的 mode 当成最新
        check(v.quotePref().optInt("mode", 0) == WeReadApi.Q_LATEST && v.quotePref().optString("text", "").equals(""), "no quote choice yet");
        v.saveQuotePref(WeReadApi.Q_CUSTOM, "  一句\n话  ");
        check(v.quotePref().getInt("mode") == WeReadApi.Q_CUSTOM && "一句 话".equals(v.quotePref().getString("text")), "quote choice round trip, text cleaned");
        check("rw-------".equals(PosixFilePermissions.toString(Files.getPosixFilePermissions(v.quoteFile().toPath()))), "quote file 600");
        v.saveQuotePref(WeReadApi.Q_RANDOM, null);
        check(v.quotePref().getInt("mode") == WeReadApi.Q_RANDOM && "一句 话".equals(v.quotePref().getString("text")), "changing the mode keeps the reader's sentence");
        v.saveQuotePref(99, null);
        check(v.quotePref().getInt("mode") == WeReadApi.Q_LATEST, "unknown mode is stored as latest");

        // ------------------------------------------------ 显示
        check("3小时30分钟".equals(WeReadApi.dur(12600)) && "45分钟".equals(WeReadApi.dur(2700)) && "2小时".equals(WeReadApi.dur(7200)) && "0分钟".equals(WeReadApi.dur(-5)), "dur");
        check("3.5".equals(WeReadApi.hours(12600)) && "0.0".equals(WeReadApi.hours(0)) && "1.0".equals(WeReadApi.hours(3599)), "hours");
        check("+20%".equals(WeReadApi.cmp(0.2)) && "-15%".equals(WeReadApi.cmp(-0.15)) && "持平".equals(WeReadApi.cmp(0.001)), "cmp");
        TimeZone sh = TimeZone.getTimeZone("Asia/Shanghai");
        Calendar mon = Calendar.getInstance(sh); mon.set(2026, Calendar.DECEMBER, 14, 0, 0, 0); mon.set(Calendar.MILLISECOND, 0);
        long baseSec = mon.getTimeInMillis() / 1000;
        check(WeReadApi.isThisWeek(baseSec, mon.getTimeInMillis() + 3 * 86400000L, sh), "same week");
        check(!WeReadApi.isThisWeek(baseSec, mon.getTimeInMillis() + 7 * 86400000L + 3600000L, sh), "next week");
        check(WeReadApi.isThisWeek(baseSec, mon.getTimeInMillis() + 86400000L, TimeZone.getTimeZone("America/Los_Angeles")), "other timezone tolerated");

        if (fails == 0) System.out.println("WeReadApiTest: ok");
        System.exit(fails == 0 ? 0 : 1);
    }
}
