package com.veradroid.home;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/**
 * 微信读书官方开放接口（R28，反馈 #400）：桌面上一张“微信读书”卡片、阅读小票上一行“微信读书本周”。
 * 接口以官方 Skill 文档（weread-skills 1.0.7：SKILL.md、readdata.md、shelf.md、book.md、notes.md）为准：
 *   统一入口 POST https://i.weread.qq.com/api/agent/gateway，JSON 体 = api_name + 业务参数平铺 + skill_version，
 *   头 Authorization: Bearer wrk-…（用户自己在微信读书 App“我的 → 设置 → 微信读书 Skill”或 weread.qq.com/r/weread-skills 取）。
 *
 * 只读、只用 5 个接口，参数也写死（{@link #check}，发请求前一定过一遍）：
 *   /readdata/detail  mode=weekly        本周总时长 totalReadTime（秒）、与上一周期日均对比 compare、按天分桶 readTimes（R58：一周 7 根柱子、今日时长）
 *   /readdata/detail  mode=monthly       本月总时长 totalReadTime、有效阅读天数 readDays（R58：卡片底部“本月 X 小时”）
 *   /shelf/sync       （无参数）          书架里最近读的、没读完的那本（books[].readUpdateTime 最大、finishReading != 1），含封面地址 cover
 *   /book/getprogress bookId             它的进度 book.progress（0–100，1 = 1%）
 *   /user/notebooks   count=1            最近有笔记的那本书（按 sort = 最近笔记时间排）
 *   /book/bookmarklist bookId            它的划线 updated[]，取 createTime 最新的一条
 *
 * 封面图（R58）：只在刷新时按 books[].cover 下载一次（地址变了才重下），只认 https 和腾讯的图片域名（{@link #coverUrlOk}），
 * 不带 Key / 请求头；下载和缩小在 {@link WeRead}。
 *
 * 这个类是纯 Java（只用 org.json 和 java.*），在 JVM 上测（tests/weread-test.sh）；存储目录、线程、界面在 {@link WeRead}。
 * Key 和请求头永远不写进日志、异常信息和缓存；缓存只存卡片要显示的几个字段。
 */
final class WeReadApi {
    private WeReadApi() { }

    static final String URL = "https://i.weread.qq.com/api/agent/gateway";
    static final String SKILL_VERSION = "1.0.7";
    static final String READDATA = "/readdata/detail", SHELF = "/shelf/sync", PROGRESS = "/book/getprogress",
        NOTEBOOKS = "/user/notebooks", MARKS = "/book/bookmarklist";
    /** 只允许这 5 个只读接口。 */
    static final List<String> ALLOWED = Collections.unmodifiableList(Arrays.asList(READDATA, SHELF, PROGRESS, NOTEBOOKS, MARKS));
    static final int CONNECT_MS = 10000, READ_MS = 15000;
    static final int MAX_BODY = 4 << 20;
    /** 自动刷新：最多 6 小时一次；上次是没网 / 超时的，30 分钟后回到首页再试。 */
    static final long REFRESH_MS = 6 * 3600 * 1000L, RETRY_OFFLINE_MS = 30 * 60 * 1000L;
    static final String MSG_INVALID = "连接已失效，请重新获取 Key";
    static final String MSG_OFFLINE = "连不上微信读书（没网或超时），显示的是上次的结果";
    static final int MARK_MAX = 280;

    /** 失败的种类：没网 / 超时、Key 失效（-2010 / -2012）、服务器返回别的错误、回包读不懂。 */
    static final int E_OFFLINE = 1, E_AUTH = 2, E_SERVER = 3, E_BAD = 4;

    static final Charset UTF8 = Charset.forName("UTF-8");

    static final class Failure extends Exception {
        final int kind, errcode;
        Failure(int kind, int errcode, String msg) { super(msg); this.kind = kind; this.errcode = errcode; }
    }

    static final class Response {
        final int code; final byte[] body;
        Response(int code, byte[] body) { this.code = code; this.body = body; }
    }

    /** 发 POST 的那一层：测试里换成假的，检查请求头和请求体。 */
    interface Transport {
        Response post(String url, Map<String, String> headers, byte[] body, int connectMs, int readMs) throws IOException;
    }

    static final Transport HTTP = new Transport() {
        @Override public Response post(String url, Map<String, String> headers, byte[] body, int connectMs, int readMs) throws IOException {
            HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
            try {
                con.setConnectTimeout(connectMs);
                con.setReadTimeout(readMs);
                con.setInstanceFollowRedirects(false);
                con.setUseCaches(false);
                con.setDoOutput(true);
                con.setRequestMethod("POST");
                for (Map.Entry<String, String> h : headers.entrySet()) con.setRequestProperty(h.getKey(), h.getValue());
                con.setFixedLengthStreamingMode(body.length);
                OutputStream out = con.getOutputStream();
                try { out.write(body); } finally { out.close(); }
                int code = con.getResponseCode();
                InputStream in = code >= 400 ? con.getErrorStream() : con.getInputStream();
                return new Response(code, in == null ? new byte[0] : readAll(in, MAX_BODY));
            } finally { con.disconnect(); }
        }
    };

    static byte[] readAll(InputStream in, int max) throws IOException {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (b.size() + n > max) throw new IOException("response too large");
                b.write(buf, 0, n);
            }
            return b.toByteArray();
        } finally { in.close(); }
    }

    // ------------------------------------------------------------------ 请求：白名单

    /** 请求参数是否就是允许的那几种（接口名 + 参数名 + 参数值）。不是就抛 IllegalArgumentException，不发请求。 */
    static void check(String api, Map<String, Object> p) {
        if (api == null || !ALLOWED.contains(api)) throw new IllegalArgumentException("weread api not allowed: " + api);
        if (p == null) throw new IllegalArgumentException("no params");
        if (READDATA.equals(api)) {
            Object m = p.get("mode"), bt = p.get("baseTime");
            boolean ok = p.size() == 1 && ("weekly".equals(m) || "monthly".equals(m));
            // #717 历史：某个月（baseTime = 月初的秒）、今年读得最久的书（annually, baseTime = 0）
            if (p.size() == 2 && bt instanceof Long)
                ok = "monthly".equals(m) && (Long) bt > 1400000000L && (Long) bt < 4102444800L || "annually".equals(m) && (Long) bt == 0;
            if (!ok) throw new IllegalArgumentException(api + ": only mode=weekly / monthly [baseTime] / annually baseTime=0");
        } else if (SHELF.equals(api)) {
            if (!p.isEmpty()) throw new IllegalArgumentException(api + ": no params");
        } else if (NOTEBOOKS.equals(api)) {
            Object n = p.get("count");
            if (p.size() != 1 || !(n instanceof Integer) || (Integer) n != 1) throw new IllegalArgumentException(api + ": only count=1");
        } else {   // PROGRESS / MARKS
            if (p.size() != 1 || !(p.get("bookId") instanceof String) || !bookIdOk((String) p.get("bookId"))) throw new IllegalArgumentException(api + ": only bookId");
        }
    }

    static boolean bookIdOk(String id) {
        if (id == null || id.length() == 0 || id.length() > 64) return false;
        for (int i = 0; i < id.length(); i++) { char c = id.charAt(i); if (c <= ' ' || c == '"' || c == '\\' || c > '~') return false; }
        return true;
    }

    static Map<String, Object> params(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** 请求体：{"api_name": …, 业务参数平铺, "skill_version": "1.0.7"}（SKILL.md：不要包在 params 里）。 */
    static byte[] body(String api, Map<String, Object> p) {
        check(api, p);
        try {
            JSONObject o = new JSONObject();
            o.put("api_name", api);
            for (Map.Entry<String, Object> e : p.entrySet()) o.put(e.getKey(), e.getValue());
            o.put("skill_version", SKILL_VERSION);
            return o.toString().getBytes(UTF8);
        } catch (JSONException e) { throw new IllegalArgumentException("json"); }
    }

    static Map<String, String> headers(String key) {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Authorization", "Bearer " + key);
        h.put("Content-Type", "application/json; charset=utf-8");
        h.put("Accept", "application/json");
        return h;
    }

    /** 发一个（白名单里的）请求，返回回包 JSON。异常信息里只有错误码，没有 Key、请求头和回包内容。 */
    static JSONObject call(Transport t, String key, String api, Map<String, Object> p) throws Failure {
        byte[] b = body(api, p);
        if (normalizeKey(key) == null) throw new Failure(E_AUTH, 0, MSG_INVALID);
        Response r;
        try { r = t.post(URL, headers(key), b, CONNECT_MS, READ_MS); }
        catch (UnknownHostException e) { throw new Failure(E_OFFLINE, 0, MSG_OFFLINE); }
        catch (ConnectException e) { throw new Failure(E_OFFLINE, 0, MSG_OFFLINE); }
        catch (SocketTimeoutException e) { throw new Failure(E_OFFLINE, 0, MSG_OFFLINE); }
        catch (IOException e) { throw new Failure(E_OFFLINE, 0, MSG_OFFLINE); }
        return parse(r);
    }

    /** 回包：errcode 非 0 = 错误（-2010 / -2012 = Key 失效）；没有 errcode 或为 0 = 成功。 */
    static JSONObject parse(Response r) throws Failure {
        JSONObject o;
        try { o = new JSONObject(new String(r.body == null ? new byte[0] : r.body, UTF8)); }
        catch (JSONException e) {
            if (r.code / 100 != 2) throw new Failure(E_SERVER, 0, "微信读书服务器返回 HTTP " + r.code);
            throw new Failure(E_BAD, 0, "微信读书的回包读不出来");
        }
        int ec = o.optInt("errcode", 0);
        if (ec == -2010 || ec == -2012) throw new Failure(E_AUTH, ec, MSG_INVALID);
        if (ec != 0) throw new Failure(E_SERVER, ec, "微信读书返回错误（" + ec + "）");
        if (r.code / 100 != 2) throw new Failure(E_SERVER, 0, "微信读书服务器返回 HTTP " + r.code);
        return o;
    }

    // ------------------------------------------------------------------ 回包 → 卡片数据（字段含义见 readdata.md / shelf.md / book.md / notes.md）

    /** /readdata/detail（weekly）→ {base 周一 00:00（秒）, sec 总时长（秒）, cmp 与上周日均对比（有才有）, days 有效阅读天数}。 */
    static JSONObject week(JSONObject o) throws JSONException {
        JSONObject w = new JSONObject();
        w.put("base", o.optLong("baseTime", 0));
        w.put("sec", Math.max(0, o.optLong("totalReadTime", 0)));
        if (o.has("compare") && !o.isNull("compare")) {
            double c = o.optDouble("compare", Double.NaN);
            if (!Double.isNaN(c) && !Double.isInfinite(c)) w.put("cmp", c);
        }
        if (o.has("readDays")) w.put("days", o.optInt("readDays", 0));
        JSONArray daily = daily(o.optJSONObject("readTimes"), w.optLong("base", 0));
        if (daily != null) w.put("daily", daily);
        return w;
    }

    /**
     * readTimes（readdata.md：key = 分桶起始时间戳（秒），value = 秒；weekly 按天分桶）→ 周一到周日 7 个数（秒）。
     * 桶按离 baseTime 几天放（四舍五入，容得下服务器和本机时区差几个小时）；落在这周以外的桶不要。
     * 没有 readTimes、或者一个桶都对不上就 null（卡片不画柱子，不拿 0 充数）。
     */
    static JSONArray daily(JSONObject rt, long baseSec) {
        if (rt == null || baseSec <= 0) return null;
        long[] d = new long[7];
        int hit = 0;
        for (Iterator<String> it = rt.keys(); it.hasNext(); ) {
            String k = it.next();
            long ts;
            try { ts = Long.parseLong(k.trim()); } catch (NumberFormatException e) { continue; }
            if (ts > 100000000000L) ts /= 1000;   // 万一是毫秒
            long idx = Math.round((ts - baseSec) / 86400.0);
            if (idx < 0 || idx > 6) continue;
            long v = rt.optLong(k, 0);
            if (v < 0) v = 0;
            if (v > 86400) v = 86400;
            d[(int) idx] += v;
            hit++;
        }
        if (hit == 0) return null;
        JSONArray a = new JSONArray();
        for (long v : d) a.put(Math.min(86400, v));
        return a;
    }

    /** /readdata/detail（monthly）→ {base 月初 00:00（秒）, sec 本月总时长（秒）, days 有效阅读天数}。 */
    static JSONObject month(JSONObject o) throws JSONException {
        JSONObject m = new JSONObject();
        m.put("base", o.optLong("baseTime", 0));
        m.put("sec", Math.max(0, o.optLong("totalReadTime", 0)));
        if (o.has("readDays")) m.put("days", o.optInt("readDays", 0));
        return m;
    }

    /** /shelf/sync → 最近读的、没读完的那本电子书：{bookId, title, author, readAt}；没有就 null。专辑（有声书）不算。 */
    static JSONObject reading(JSONObject shelf) throws JSONException {
        JSONArray books = shelf.optJSONArray("books");
        if (books == null) return null;
        JSONObject best = null;
        long bestAt = -1;
        for (int i = 0; i < books.length(); i++) {
            JSONObject b = books.optJSONObject(i);
            if (b == null || b.optInt("finishReading", 0) == 1) continue;
            String id = b.optString("bookId", "");
            if (!bookIdOk(id)) continue;
            long at = b.optLong("readUpdateTime", 0);
            if (at > bestAt) { bestAt = at; best = b; }
        }
        if (best == null || bestAt <= 0) return null;
        JSONObject r = new JSONObject();
        r.put("bookId", best.optString("bookId"));
        r.put("title", clip(best.optString("title", ""), 80));
        r.put("author", clip(best.optString("author", ""), 60));
        r.put("readAt", bestAt);
        String cv = coverUrlFix(best.optString("cover", ""));
        if (coverUrlOk(cv)) r.put("cover", cv);
        else r.put("coverWhy", cv.length() == 0 ? "empty" : "address");   // 只记原因，不记地址（#777）
        return r;
    }

    /** /book/getprogress → book.progress（0–100 的整数，1 = 1%）；没有就 -1。 */
    static int progress(JSONObject o) {
        JSONObject b = o.optJSONObject("book");
        if (b == null || !b.has("progress")) return -1;
        int p = b.optInt("progress", -1);
        return p < 0 ? -1 : Math.min(100, p);
    }

    /**
     * 同一个回包里这本书一共读了几秒、从哪天开始读（阅读小票用，#717）→ r.rec / r.start（秒）。接口没给或者明显不对就不写：
     * 票上显示“—”，不编。开始时间要在 2000 年以后、不晚于现在和最后一次阅读。
     */
    static void bookTime(JSONObject o, JSONObject r, long nowMs) throws JSONException {
        JSONObject b = o.optJSONObject("book");
        if (b == null) return;
        long rec = b.optLong("recordReadingTime", 0), st = b.optLong("startReadingTime", 0), up = b.optLong("updateTime", 0);
        if (rec > 0) r.put("rec", rec);
        if (st >= 946684800L && st <= nowMs / 1000L && (up <= 0 || st <= up)) r.put("start", st);
    }

    /** /user/notebooks（count=1）→ 最近有笔记的那本书 {bookId, title}；没有就 null。 */
    static JSONObject notebook(JSONObject o) throws JSONException {
        JSONArray books = o.optJSONArray("books");
        if (books == null || books.length() == 0) return null;
        JSONObject b = books.optJSONObject(0);
        if (b == null) return null;
        String id = b.optString("bookId", "");
        JSONObject info = b.optJSONObject("book");
        if (!bookIdOk(id) && info != null) id = info.optString("bookId", "");
        if (!bookIdOk(id)) return null;
        JSONObject r = new JSONObject();
        r.put("bookId", id);
        r.put("title", clip(info == null ? "" : info.optString("title", ""), 80));
        return r;
    }

    /** /book/bookmarklist → createTime 最新的一条划线 {text, at, title}；没有划线就 null。 */
    static JSONObject latestMark(JSONObject o, String fallbackTitle) throws JSONException {
        JSONArray u = o.optJSONArray("updated");
        if (u == null) return null;
        JSONObject best = null;
        long bestAt = -1;
        for (int i = 0; i < u.length(); i++) {
            JSONObject m = u.optJSONObject(i);
            if (m == null) continue;
            String t = m.optString("markText", "").trim();
            if (t.length() == 0) continue;
            long at = m.optLong("createTime", 0);
            if (at > bestAt) { bestAt = at; best = m; }
        }
        if (best == null) return null;
        String title = fallbackTitle == null ? "" : fallbackTitle;
        JSONObject book = o.optJSONObject("book");
        if (book != null && book.optString("title", "").length() > 0) title = book.optString("title");
        JSONObject r = new JSONObject();
        r.put("text", clip(best.optString("markText", "").trim().replaceAll("\\s+", " "), MARK_MAX));
        r.put("at", Math.max(0, bestAt));
        r.put("title", clip(title, 80));
        return r;
    }

    /** 卡片上那句话怎么选（#671）：最新一条划线（默认）/ 从最近的划线里随机一条 / 读者自己写的一句。 */
    static final int Q_LATEST = 0, Q_RANDOM = 1, Q_CUSTOM = 2;
    static final int MARKS_KEEP = 20, CUSTOM_MAX = 120;

    /** /book/bookmarklist → 最新的至多 max 条划线 [{text, at, title}]，新的在前；没有就是空数组。 */
    static JSONArray marks(JSONObject o, String fallbackTitle, int max) throws JSONException {
        JSONArray out = new JSONArray();
        JSONArray u = o == null ? null : o.optJSONArray("updated");
        if (u == null || max <= 0) return out;
        List<JSONObject> all = new java.util.ArrayList<JSONObject>();
        for (int i = 0; i < u.length(); i++) {
            JSONObject m = u.optJSONObject(i);
            if (m != null && m.optString("markText", "").trim().length() > 0) all.add(m);
        }
        java.util.Collections.sort(all, new java.util.Comparator<JSONObject>() {
            @Override public int compare(JSONObject a, JSONObject b) {
                long x = a.optLong("createTime", 0), y = b.optLong("createTime", 0);
                return x == y ? 0 : (x > y ? -1 : 1);
            }
        });
        String title = fallbackTitle == null ? "" : fallbackTitle;
        JSONObject book = o.optJSONObject("book");
        if (book != null && book.optString("title", "").length() > 0) title = book.optString("title");
        for (int i = 0; i < all.size() && i < max; i++) {
            JSONObject r = new JSONObject();
            r.put("text", clip(all.get(i).optString("markText", "").trim().replaceAll("\\s+", " "), MARK_MAX));
            r.put("at", Math.max(0, all.get(i).optLong("createTime", 0)));
            r.put("title", clip(title, 80));
            out.put(r);
        }
        return out;
    }

    /** 读者自己写的那句：去掉首尾空白、换行并成空格、最多 CUSTOM_MAX 个字；空的就是 ""。 */
    static String cleanCustom(String s) {
        if (s == null) return "";
        return clip(s.trim().replaceAll("\\s+", " "), CUSTOM_MAX);
    }

    /**
     * 卡片上显示哪一句 → {文字, 出处书名（可以是 ""）}；没有可显示的返回 null。
     * 自己写的：写了就用它（没有出处）。随机：从缓存的 marks 里按 seed 挑（seed 一小时变一次，同一小时里不乱跳）。
     * 这两样用不上（没写 / 缓存里还没有 marks）就退回最新一条划线。
     */
    static String[] quote(JSONObject cache, int mode, String custom, long seed) {
        if (mode == Q_CUSTOM) {
            String c = cleanCustom(custom);
            if (c.length() > 0) return new String[] { c, "" };
        }
        if (cache == null) return null;
        if (mode == Q_RANDOM) {
            JSONArray ms = cache.optJSONArray("marks");
            int n = ms == null ? 0 : ms.length();
            if (n > 0) {
                JSONObject m = ms.optJSONObject((int) (((seed % n) + n) % n));
                if (m != null && m.optString("text", "").length() > 0) return new String[] { m.optString("text"), m.optString("title", "") };
            }
        }
        JSONObject mk = cache.optJSONObject("mark");
        if (mk != null && mk.optString("text", "").length() > 0) return new String[] { mk.optString("text"), mk.optString("title", "") };
        return null;
    }

    /**
     * 封面地址先整理一下（#777）：自己导入的书，地址在 “_parsecover” 后面常带着多余的字（下拉面板读应用缓存时见过，#579 / #595），
     * 截到那里为止；http:// 和 “//” 开头的换成 https（图片域名都支持）。其它原样。
     */
    static String coverUrlFix(String u) {
        if (u == null) return "";
        u = u.trim();
        if (u.startsWith("http://")) u = "https://" + u.substring(7);
        else if (u.startsWith("//")) u = "https:" + u;
        int i = u.indexOf("_parsecover");
        return i > 0 ? u.substring(0, i + 11) : u;
    }

    /**
     * 封面地址能不能下：只认 https、腾讯的图片域名（*.qq.com / *.qpic.cn / *.myqcloud.com / *.gtimg.com），
     * 不带用户名密码和端口，长度有限。其它一律不下（卡片上封面位置就不放）。
     */
    static boolean coverUrlOk(String u) {
        if (u == null || u.length() < 12 || u.length() > 512 || !u.startsWith("https://")) return false;
        for (int i = 0; i < u.length(); i++) { char c = u.charAt(i); if (c <= ' ' || c > '~' || c == '"' || c == '\\' || c == '<' || c == '>') return false; }
        int e = u.indexOf('/', 8);
        String host = (e < 0 ? u.substring(8) : u.substring(8, e)).toLowerCase(java.util.Locale.US);
        if (host.length() == 0 || host.indexOf('@') >= 0 || host.indexOf(':') >= 0) return false;
        for (String ok : new String[] { ".qq.com", ".qpic.cn", ".myqcloud.com", ".gtimg.com" })
            if (host.endsWith(ok) && host.length() > ok.length()) return true;
        return false;
    }

    static String clip(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }

    // ------------------------------------------------------------------ 一次刷新

    /**
     * 按顺序调 5 个接口（readdata 调两次：weekly、monthly），拼成新的卡片数据（只留卡片要的字段，不留 bookId 以外的标识）。
     * 第一个接口（本周时长）失败就整次失败（没网 / Key 失效 / 服务器错），调用方保留上次的结果；
     * 后面几个失败（不是 Key 失效）只影响自己那一块，那一块沿用 old 里的。
     */
    static JSONObject refresh(Transport t, String key, JSONObject old, long now) throws Failure {
        try {
            JSONObject out = new JSONObject();
            out.put("v", 1);
            JSONObject wk = call(t, key, READDATA, params("mode", "weekly"));
            out.put("week", week(wk));
            if (wk.has("upgrade_info")) out.put("upgrade", true);   // 非阻塞的升级提示：只记一下，不跟着下载任何东西
            // 本月（R58，卡片底部一行）：失败（不是 Key 失效）就沿用上次的
            try { out.put("month", month(call(t, key, READDATA, params("mode", "monthly")))); }
            catch (Failure f) {
                if (f.kind == E_AUTH) throw f;
                if (old != null && old.has("month")) out.put("month", old.get("month"));
            }
            // 在读
            try {
                JSONObject r = reading(call(t, key, SHELF, params()));
                if (r != null) {
                    int p = -1;
                    try { JSONObject pg = call(t, key, PROGRESS, params("bookId", r.getString("bookId"))); p = progress(pg); bookTime(pg, r, now); }
                    catch (Failure f) { if (f.kind == E_AUTH) throw f; }
                    r.put("progress", p);
                    r.remove("bookId");
                    out.put("reading", r);
                }
            } catch (Failure f) {
                if (f.kind == E_AUTH) throw f;
                if (old != null && old.has("reading")) out.put("reading", old.get("reading"));
            }
            // 最新一条划线
            try {
                JSONObject nb = notebook(call(t, key, NOTEBOOKS, params("count", 1)));
                if (nb != null) {
                    JSONObject bl = call(t, key, MARKS, params("bookId", nb.getString("bookId")));
                    JSONObject m = latestMark(bl, nb.optString("title"));
                    if (m != null) out.put("mark", m);
                    JSONArray ms = marks(bl, nb.optString("title"), MARKS_KEEP);   // “随机一条”从这里挑（#671）
                    if (ms.length() > 0) out.put("marks", ms);
                }
            } catch (Failure f) {
                if (f.kind == E_AUTH) throw f;
                if (old != null && old.has("mark")) out.put("mark", old.get("mark"));
                if (old != null && old.has("marks")) out.put("marks", old.get("marks"));
            }
            out.put("at", now);
            out.put("tryAt", now);
            return out;
        } catch (JSONException e) { throw new Failure(E_BAD, 0, "微信读书的回包读不出来"); }
    }

    /** 失败后的缓存：卡片数据照旧（显示上次的结果），记下这次的时间和原因。 */
    static JSONObject failed(JSONObject old, Failure f, long now) {
        JSONObject o;
        try { o = old == null ? new JSONObject() : new JSONObject(old.toString()); } catch (JSONException e) { o = new JSONObject(); }
        try {
            o.put("v", 1);
            o.put("tryAt", now);
            o.put("err", f.getMessage());
            o.put("errKind", f.kind);
            if (f.errcode != 0) o.put("errcode", f.errcode);
        } catch (JSONException ignored) { }
        return o;
    }

    /** 现在该不该自动刷新（不含“有没有 Key、有没有 Wi-Fi”）：Key 失效了不再自动试，等用户重新粘贴。 */
    static boolean due(JSONObject cache, long now) {
        if (cache == null) return true;
        int kind = cache.optInt("errKind", 0);
        if (kind == E_AUTH) return false;
        long tryAt = cache.optLong("tryAt", 0);
        long gap = kind == E_OFFLINE ? RETRY_OFFLINE_MS : REFRESH_MS;
        return tryAt <= 0 || now - tryAt >= gap || now < tryAt;
    }

    // ------------------------------------------------------------------ 显示用

    /** 秒 → “X小时Y分钟”（readdata.md：阅读时长单位是秒）。 */
    static String dur(long sec) {
        long m = Math.max(0, sec) / 60;
        if (m < 60) return m + "分钟";
        return (m / 60) + "小时" + (m % 60 == 0 ? "" : (m % 60) + "分钟");
    }

    /** 秒 → 小时，一位小数（小票上用：“3.5 小时”）。 */
    static String hours(long sec) {
        long t = Math.round(Math.max(0, sec) / 360.0);   // 0.1 小时
        return (t / 10) + "." + (t % 10);
    }

    /** compare（与上一周期日均的比例）→ “+20%” / “-15%” / “持平”。 */
    static String cmp(double c) {
        long p = Math.round(c * 100);
        if (p == 0) return "持平";
        return (p > 0 ? "+" : "") + p + "%";
    }

    /** baseTime（这一周的周一 00:00，秒）是不是本周：服务端按北京时间算，本机时区可能不同，前后放宽两天。 */
    static boolean isThisWeek(long baseSec, long nowMs, TimeZone tz) {
        if (baseSec <= 0) return false;
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(nowMs);
        int dow = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7;   // 周一 = 0
        c.add(Calendar.DAY_OF_MONTH, -dow);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        return Math.abs(baseSec * 1000L - c.getTimeInMillis()) < 2 * 86400000L;
    }

    /** 本周的微信读书秒数；缓存里不是本周的数据（新的一周还没刷新）就 -1。 */
    static long weekSec(JSONObject cache, long nowMs, TimeZone tz) {
        if (cache == null) return -1;
        JSONObject w = cache.optJSONObject("week");
        if (w == null || !isThisWeek(w.optLong("base", 0), nowMs, tz)) return -1;
        return w.optLong("sec", 0);
    }

    /** 这个月的月初（readdata monthly 的 baseTime，秒）是不是本月：和 isThisWeek 一样前后放宽两天。 */
    static boolean isThisMonth(long baseSec, long nowMs, TimeZone tz) {
        if (baseSec <= 0) return false;
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(nowMs);
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        return Math.abs(baseSec * 1000L - c.getTimeInMillis()) < 2 * 86400000L;
    }

    /** 周一 = 0 … 周日 = 6（按本机时区）。 */
    static int weekday(long nowMs, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(nowMs);
        return (c.get(Calendar.DAY_OF_WEEK) + 5) % 7;
    }

    // ------------------------------------------------------------------ R58：卡片要显示什么（纯 Java，JVM 上测缺数据怎么降级）

    /**
     * 首页卡片的数据（R58，参考 #457 用户的 iOS 小组件）。每一块缺数据就是 -1 / null，卡片把那一块整个藏起来，不拿 0 充数：
     *   今日：本周 readTimes 里今天那一格；没有按天的数据 → 大字改成本周总时长（标“本周阅读”）；
     *   柱子：本周 7 天，daily == null 就不画；
     *   缓存还是上一周的（新的一周还没刷新）：大字是那一周的总时长，标“上次取到的一周”，没有柱子、没有对比；
     *   本月：monthly 的 totalReadTime，不是本月的就不显示。
     */
    static final class Card {
        long todaySec = -1, weekSec = -1, monthSec = -1, staleWeekSec = -1;
        long[] daily;
        int today = -1;
        Double cmp;
        String title, author, cover;
        int progress = -1;
        String markText, markTitle;
        /** 那句话是按哪种方式选的（Q_*）；markOwn = 显示的是读者自己写的那句。 */
        int quoteMode;
        boolean markOwn;

        boolean hasBars() { return daily != null && today >= 0; }
        boolean hasBook() { return title != null && title.length() > 0; }
    }

    static Card view(JSONObject cache, long nowMs, TimeZone tz) { return view(cache, nowMs, tz, Q_LATEST, null); }

    /** quoteMode / custom：卡片上那句话怎么选（Q_*）。 */
    static Card view(JSONObject cache, long nowMs, TimeZone tz, int quoteMode, String custom) {
        Card v = new Card();
        v.quoteMode = quoteMode;
        String[] q = quote(cache, quoteMode, custom, nowMs / 3600000L);
        if (q != null) { v.markText = q[0]; v.markTitle = q[1]; v.markOwn = quoteMode == Q_CUSTOM && q[1].length() == 0 && cleanCustom(custom).equals(q[0]); }
        if (cache == null) return v;
        JSONObject w = cache.optJSONObject("week");
        if (w != null) {
            if (isThisWeek(w.optLong("base", 0), nowMs, tz)) {
                v.weekSec = Math.max(0, w.optLong("sec", 0));
                if (w.has("cmp")) { double c = w.optDouble("cmp", Double.NaN); if (!Double.isNaN(c) && !Double.isInfinite(c)) v.cmp = c; }
                JSONArray d = w.optJSONArray("daily");
                if (d != null && d.length() == 7) {
                    v.daily = new long[7];
                    for (int i = 0; i < 7; i++) v.daily[i] = Math.max(0, d.optLong(i, 0));
                    v.today = weekday(nowMs, tz);
                    v.todaySec = v.daily[v.today];
                }
            } else v.staleWeekSec = Math.max(0, w.optLong("sec", 0));
        }
        JSONObject m = cache.optJSONObject("month");
        if (m != null && isThisMonth(m.optLong("base", 0), nowMs, tz)) v.monthSec = Math.max(0, m.optLong("sec", 0));
        JSONObject r = cache.optJSONObject("reading");
        if (r != null && r.optString("title", "").length() > 0) {
            v.title = r.optString("title");
            v.author = r.optString("author", "");
            v.progress = r.optInt("progress", -1);
            if (v.progress > 100) v.progress = 100;
            String cv = r.optString("cover", "");
            if (coverUrlOk(cv)) v.cover = cv;
        }
        return v;
    }

    /** 大字：{小时, 分钟}（“1 小时 23 分钟”“42 分钟”分开排版：数字大、单位小）。 */
    static long[] hm(long sec) {
        long m = Math.max(0, sec) / 60;
        return new long[] { m / 60, m % 60 };
    }

    /** 文案经翻译（L.f）后的句子：JVM 测试里换成直接查 assets/i18n 的表。 */
    interface Tr { String f(String zh, Object... args); }

    /** 量一段字有多宽（像素）：卡片上用 TextView 的 Paint，测试里用估算。 */
    interface Measure { float width(String s); }

    /**
     * 底部一行“本月 X 小时 · 本周 Y 小时 · 比上周日均 +4%”的几种写法，从长到短（#457：以前“本周 · 比上周日均 +4%”挤在大字左边，
     * 单行截断成“+4°”）。卡片按实际宽度挑第一种一行放得下的（{@link #pickFit}）；都放不下就用第一种、允许换行——
     * 任何时候都不截断，不出现半个百分号。缺的块（没有本月 / 不是本周 / 没有对比）直接不写。没有任何一块就是空列表（这一行藏起来）。
     */
    static List<String> statsVariants(Card v, Tr tr) {
        String month = v.monthSec >= 0 ? tr.f("本月 {0} 小时", hours(v.monthSec)) : null;
        // 没有今日数据时大字已经是本周总时长：这里不再重复写一遍“本周 Y 小时”
        String week = v.weekSec >= 0 && v.todaySec >= 0 ? tr.f("本周 {0} 小时", hours(v.weekSec)) : null;
        String full = null, shrt = null;
        if (v.cmp != null && v.weekSec >= 0) {
            long p = Math.round(v.cmp * 100);
            if (p == 0) { full = tr.f("与上周日均持平"); shrt = tr.f("与上周持平"); }
            else { full = tr.f("比上周日均 {0}", cmp(v.cmp)); shrt = tr.f("比上周 {0}", cmp(v.cmp)); }
        }
        List<String> out = new java.util.ArrayList<String>();
        addVariant(out, month, week, full);
        addVariant(out, month, week, shrt);
        addVariant(out, month, week, null);
        addVariant(out, null, week, shrt);
        addVariant(out, null, week, null);
        addVariant(out, null, null, shrt);
        return out;
    }

    private static void addVariant(List<String> out, String... parts) {
        StringBuilder b = new StringBuilder();
        for (String s : parts) if (s != null && s.length() > 0) b.append(b.length() == 0 ? "" : " · ").append(s);
        if (b.length() > 0 && !out.contains(b.toString())) out.add(b.toString());
    }

    /** 第一种在 avail 像素内一行放得下的写法的下标；都放不下返回 -1（调用方用第 0 种、允许换行）。 */
    static int pickFit(List<String> variants, float avail, Measure m) {
        if (avail <= 0) return -1;
        for (int i = 0; i < variants.size(); i++) if (m.width(variants.get(i)) <= avail) return i;
        return -1;
    }

    /** 大字的单位 {小时, 分钟}（中 / 英 / 日）：英文用缩写，和数字挨着不占地方。 */
    static String[] units(String lang) {
        if ("en".equals(lang)) return new String[] { "h", "min" };
        if ("ja".equals(lang)) return new String[] { "時間", "分" };
        return new String[] { "小时", "分钟" };
    }

    /** 周一到周日的柱子标签（中 / 英 / 日）。 */
    static String[] weekdayLabels(String lang) {
        if ("en".equals(lang)) return new String[] { "M", "T", "W", "T", "F", "S", "S" };
        if ("ja".equals(lang)) return new String[] { "月", "火", "水", "木", "金", "土", "日" };
        return new String[] { "一", "二", "三", "四", "五", "六", "日" };
    }

    /** 柱子高度（0–1）：按这周最长的一天归一；没读的那天是 0（卡片画一道细底线）。 */
    static float[] barLevels(long[] daily) {
        float[] f = new float[daily == null ? 0 : daily.length];
        long max = 0;
        for (int i = 0; i < f.length; i++) max = Math.max(max, daily[i]);
        for (int i = 0; i < f.length; i++) f[i] = max <= 0 ? 0f : daily[i] / (float) max;
        return f;
    }

    // ------------------------------------------------------------------ Key

    /**
     * 用户粘贴的 Key → 干净的 “wrk-…”；不像 Key 就 null。顺手去掉常见的多余部分：
     * 前后空白、引号、“Bearer ”、“export WEREAD_API_KEY=”（SKILL 文档里的写法）。
     */
    static String normalizeKey(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.startsWith("export ")) s = s.substring(7).trim();
        if (s.startsWith("WEREAD_API_KEY=")) s = s.substring(15).trim();
        if (s.regionMatches(true, 0, "Bearer ", 0, 7)) s = s.substring(7).trim();
        if (s.length() >= 2 && (s.charAt(0) == '"' || s.charAt(0) == '\'') && s.charAt(s.length() - 1) == s.charAt(0)) s = s.substring(1, s.length() - 1).trim();
        if (!s.startsWith("wrk-") || s.length() < 8 || s.length() > 256) return null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~' || c == '+' || c == '/' || c == '=';
            if (!ok) return null;
        }
        return s;
    }

    /** 只回显前后几位：“wrk-ab…wxyz”。 */
    static String hint(String key) {
        if (key == null || key.length() == 0) return "";
        int n = key.length();
        if (n <= 12) return key.substring(0, Math.min(4, n)) + "…";
        return key.substring(0, 6) + "…" + key.substring(n - 4);
    }

    // ------------------------------------------------------------------ 存储：只在 VeraHome 自己的私有目录

    /**
     * 一个目录里两个文件：key（Key 本身）和 cache.json（卡片数据 + 上次刷新的时间和原因），在读的书有封面时多一个 cover.jpg。目录 700、文件 600，
     * 先写临时文件、改好权限再改名，任何时刻都没有别人能读的版本。目录由 {@link WeRead#dir} 给：
     * /data/user_de/0/com.veradroid.home/files/weread（不在 /data/media、/sdcard、/mnt/us 下，不进设置云备份、诊断包和卸载时留下的 media-keep）。
     */
    static final class Vault {
        final File dir;
        Vault(File dir) { this.dir = dir; }
        File keyFile() { return new File(dir, "key"); }
        File cacheFile() { return new File(dir, "cache.json"); }
        /** 在读那本书的封面（R58，已经缩小过的 JPEG）。 */
        File coverFile() { return new File(dir, "cover.jpg"); }
        /** 近 12 个月每天读了多久 + 今年排行（WeReadHist，#717）。 */
        File histFile() { return new File(dir, "history.json"); }

        synchronized String key() {
            byte[] b = read(keyFile(), 4096);
            return b == null ? null : normalizeKey(new String(b, UTF8));
        }
        synchronized boolean hasKey() { return keyFile().isFile() && keyFile().length() > 0; }

        synchronized void saveKey(String key) throws IOException {
            String k = normalizeKey(key);
            if (k == null) throw new IOException("bad key");
            writePrivate(keyFile(), k.getBytes(UTF8));
        }

        synchronized JSONObject cache() {
            byte[] b = read(cacheFile(), 1 << 20);
            if (b == null) return null;
            try { return new JSONObject(new String(b, UTF8)); } catch (JSONException e) { return null; }
        }

        synchronized JSONObject hist() {
            byte[] b = read(histFile(), 1 << 20);
            if (b == null) return null;
            try { return new JSONObject(new String(b, UTF8)); } catch (JSONException e) { return null; }
        }

        synchronized void saveCache(JSONObject o) throws IOException { writePrivate(cacheFile(), o.toString().getBytes(UTF8)); }

        /** 卡片上那句话怎么选（#671）：{mode, text}，和 Key、缓存放在同一个私有目录里；断开时不删（读者自己写的话留着）。 */
        File quoteFile() { return new File(dir, "quote.json"); }
        synchronized JSONObject quotePref() {
            byte[] b = read(quoteFile(), 4096);
            if (b == null) return new JSONObject();
            try { return new JSONObject(new String(b, UTF8)); } catch (JSONException e) { return new JSONObject(); }
        }
        synchronized void saveQuotePref(int mode, String text) throws IOException {
            JSONObject o = quotePref();
            try { o.put("mode", mode == Q_RANDOM || mode == Q_CUSTOM ? mode : Q_LATEST); if (text != null) o.put("text", cleanCustom(text)); }
            catch (JSONException e) { throw new IOException("bad quote pref"); }
            writePrivate(quoteFile(), o.toString().getBytes(UTF8));
        }

        /** 断开：删掉 Key 和缓存（先用零覆盖一遍 Key）。 */
        synchronized void clear() {
            File k = keyFile();
            if (k.isFile()) {
                try { FileOutputStream o = new FileOutputStream(k); try { o.write(new byte[(int) Math.min(4096, k.length())]); o.getFD().sync(); } finally { o.close(); } } catch (IOException ignored) { }
            }
            k.delete();
            cacheFile().delete();
            coverFile().delete();
            histFile().delete();
            File[] left = dir.listFiles();
            if (left != null) for (File f : left) if (f.getName().startsWith(".tmp")) f.delete();
        }

        private void ensureDir() throws IOException {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("mkdir failed");
            ownerOnly(dir, true);
        }

        void writePrivate(File f, byte[] data) throws IOException {
            ensureDir();
            File tmp = new File(dir, ".tmp." + f.getName() + "." + Thread.currentThread().getId());
            tmp.delete();
            FileOutputStream o = new FileOutputStream(tmp);
            try {
                ownerOnly(tmp, false);   // 写内容之前先收紧
                o.write(data);
                o.getFD().sync();
            } finally { o.close(); }
            ownerOnly(tmp, false);
            if (!tmp.renameTo(f)) { tmp.delete(); throw new IOException("rename failed"); }
        }

        static void ownerOnly(File f, boolean exec) {
            f.setReadable(false, false); f.setReadable(true, true);
            f.setWritable(false, false); f.setWritable(true, true);
            f.setExecutable(false, false); if (exec) f.setExecutable(true, true);
        }

        static byte[] read(File f, int max) {
            if (!f.isFile() || f.length() > max) return null;
            try { return readAll(new FileInputStream(f), max); } catch (IOException e) { return null; }
        }
    }

    /** 测试用：把 JSONObject 的键排一下（日志里不用，只为比较）。 */
    static String keys(JSONObject o) {
        StringBuilder b = new StringBuilder();
        java.util.List<String> l = new java.util.ArrayList<String>();
        for (Iterator<String> it = o.keys(); it.hasNext(); ) l.add(it.next());
        Collections.sort(l);
        for (String s : l) b.append(b.length() == 0 ? "" : ",").append(s);
        return b.toString();
    }
}
