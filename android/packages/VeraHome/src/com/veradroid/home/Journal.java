package com.veradroid.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 阅读档案：每本书读了多久、哪天开始哪天读完、长期的阅读日历（连续天数）、成就、读书票。
 *
 * Stats 只管“今天 / 本周 / 累计”和按应用的时长，每日数据只留 62 天；这里单独记长期的东西，数据都很小：
 *   prefs "journal"：
 *     m.yyyyMMdd     这一天读了多少分钟（内置阅读器 + 第三方阅读应用都算，只要过了 Stats）
 *     h.N            0..23 点各读了多少毫秒（夜读 / 早读成就）
 *     b.<key>.*      每本书：t 书名 a 作者 p 路径 ms 时长 pg 翻页 s 开始日 l 最近日 f 读完日 n 划线 / 笔记数
 *     books          书的 key 列表（逗号）
 *     hy.YYYY.N      某一年 0..23 点各读了多少毫秒（年度报告；批 B 起才有）
 *     goal.* / rs.* / ko.*  阅读目标、按书按天记录的迁移标记、KOReader 导入说明（见 ReadStore）
 *     a.<id>         成就解锁日（yyyyMMdd）
 *     tk.n / tk.<i>  读书票（JSON），从 1 开始编号
 * 书的 key 用书名的哈希：文件改名 / 挪目录以后档案还在（路径只是最近一次的位置）。
 * 按书按天的明细（阅读速度、预计读完、每日曲线、KOReader 导入）在 ReadStore / ReadStats，key 和这里同一个。
 */
final class Journal {
    private Journal() { }

    static final int MIN_DAY_MIN = 5;   // 一天读满 5 分钟才算“读过”（连续天数、日历）

    static SharedPreferences p(Context c) { return Store.prefs(c, "journal"); }

    static String day(long t) { return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(t)); }
    static String today() { return day(System.currentTimeMillis()); }

    static String key(String title, String author, String path) {
        String t = title == null ? "" : title.trim();
        if (t.length() == 0 && path != null) t = Lib.base(new File(path).getName());
        return ReadStats.titleKey(t);   // 只按书名：阅读器里拿不准作者，书库和阅读器要对上同一份档案
    }

    private static String keyMemoIn, keyMemoOut;

    /**
     * 实际用哪份档案（R24）：先按书名找；按书名没有记录时，找最后路径就是这本书的那份——书库改成显示书里的书名（或关掉这个开关）、
     * 按书名重命名以后，书名变了，档案不能断成两份。只在一边就是文件名时才这样接（同名文件删了又传进另一本书时不并到旧书上）。
     */
    static String keyOf(Context c, String title, String author, String path) {
        String k = key(title, author, path);
        if (c == null || path == null || path.length() == 0) return k;
        try {
            SharedPreferences sp = p(c);
            if (sp.contains("b." + k + ".t") || sp.contains("b." + k + ".ms")) return k;
            String memo = path + "\n" + k;
            synchronized (Journal.class) { if (memo.equals(keyMemoIn) && sp.contains("b." + keyMemoOut + ".p")) return keyMemoOut; }   // 阅读器每翻一页都问
            java.util.Map<String, ?> all = sp.getAll();
            String old = BookRename.journalKeyForPath(all, path);
            if (old == null || old.equals(k)) return k;
            String fileBase = Lib.base(new File(path).getName());
            String t = title == null ? "" : title.trim();
            Object ot = all.get("b." + old + ".t");
            // 记录上的书名就是这个（上一次已经接过、书名写成了新的）、或一边是文件名
            if (t.length() == 0 || t.equals(ot) || t.equals(fileBase) || fileBase.equals(ot)) {
                synchronized (Journal.class) { keyMemoIn = memo; keyMemoOut = old; }
                return old;
            }
        } catch (Throwable ignored) { }
        return k;
    }

    // ------------------------------------------------------------------ recording

    /** Stats.addReading 之后调用：所有阅读（内置 + 第三方）进日历和时段分布。 */
    static void addTime(Context c, long ms) {
        if (ms <= 0) return;
        SharedPreferences sp = p(c);
        long now = System.currentTimeMillis();
        String d = day(now);
        Calendar now0 = Calendar.getInstance();
        int hour = now0.get(Calendar.HOUR_OF_DAY);
        String hy = "hy." + now0.get(Calendar.YEAR) + "." + hour;   // 年度报告：这一年最常几点读
        long dayMs = sp.getLong("x." + d, 0) + ms;    // 毫秒累计，换算成分钟写 m.
        SharedPreferences.Editor ed0 = sp.edit();
        if (!sp.contains("hy.since")) ed0.putString("hy.since", d);   // 按年时段从哪天开始记（那一年不完整时图表用全部的）
        ed0
          .putLong("x." + d, dayMs)
          .putInt("m." + d, (int) (dayMs / 60000L))
          .putLong("h." + hour, sp.getLong("h." + hour, 0) + ms)
          .putLong(hy, sp.getLong(hy, 0) + ms)
          .putLong("total.ms", sp.getLong("total.ms", 0) + ms)
          .apply();
        pruneMs(sp, d);
        try { ReadStore.checkDayGoal(c, minutes(c, d) * 60000L); } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------ 屏保：今日日票

    /** 开关：屏保自动用今日日票（阅读档案概览里打开）。 */
    static boolean autoSaver(Context c) { return p(c).getBoolean("auto_saver", false); }
    static void setAutoSaver(Context c, boolean on) {
        SharedPreferences sp = p(c);
        if (on) {
            // 记下原来的屏保选择，关掉时还原（#220：以前只把图放进屏保文件夹，默认“Kindle 自带屏保”时根本不会用到它）
            String prev = readSel();
            if (prev == null || !prev.contains("file=sd/" + SAVER_FILE)) sp.edit().putString("auto_saver.prev", prev == null ? "" : prev).apply();
        }
        sp.edit().putBoolean("auto_saver", on).putBoolean("auto_saver.pick", on).remove("auto_saver.at").apply();
        if (on) refreshSaver(c, true);
        else {
            String cur = readSel();
            if (cur != null && cur.contains("file=sd/" + SAVER_FILE)) {
                String prev = sp.getString("auto_saver.prev", "");
                if (prev.length() == 0) new File(SAVER_DIR, ".vd-saver").delete(); else writeSel(prev);
            }
            new File(SAVER_DIR, SAVER_FILE).delete();
        }
    }
    static final String SAVER_DIR = "/data/media/0/Screensaver", SAVER_FILE = "阅读日票-今日.png";
    private static volatile boolean saverBusy;
    static String readSel() {
        File f = new File(SAVER_DIR, ".vd-saver");
        if (!f.isFile()) return null;
        try { byte[] b = new byte[(int) Math.min(f.length(), 4096)]; java.io.FileInputStream in = new java.io.FileInputStream(f);
              try { int n = in.read(b); return n <= 0 ? "" : new String(b, 0, n, "UTF-8"); } finally { in.close(); } }
        catch (Exception e) { return null; }
    }
    static void writeSel(String txt) {
        try {
            File dir = new File(SAVER_DIR); dir.mkdirs();
            File tmp = new File(dir, ".vd-saver.tmp");
            FileOutputStream o = new FileOutputStream(tmp);
            try { o.write(txt.getBytes("UTF-8")); } finally { o.close(); }
            tmp.setReadable(true, false);
            tmp.renameTo(new File(dir, ".vd-saver"));
        } catch (Exception ignored) { }
    }
    /** 读了一段（Stats.addReading）或开关刚打开：最多 20 分钟重画一次今天的日票，放进屏保目录（覆盖同一个文件）。 */
    static void refreshSaver(final Context c, boolean now) {
        if (!autoSaver(c) || saverBusy) return;
        final SharedPreferences sp = p(c);
        long t = System.currentTimeMillis();
        if (!now && t - sp.getLong("auto_saver.at", 0) < 20 * 60_000L) return;
        sp.edit().putLong("auto_saver.at", t).apply();
        saverBusy = true;
        final Context app = c.getApplicationContext();
        new Thread(new Runnable() { @Override public void run() {
            try {
                android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
                int w = Math.min(dm.widthPixels, dm.heightPixels), h = Math.max(dm.widthPixels, dm.heightPixels);
                Bitmap bm = TicketArt.render(app, TicketArt.K_DAY, null, w, h);
                File dir = new File(SAVER_DIR); dir.mkdirs();
                File tmp = new File(dir, ".receipt.tmp"), out = new File(dir, SAVER_FILE);
                FileOutputStream o = new FileOutputStream(tmp);
                try { bm.compress(Bitmap.CompressFormat.PNG, 100, o); } finally { o.close(); }
                tmp.setReadable(true, false);
                tmp.renameTo(out);
                bm.recycle();
                // 屏保选成“只用这一张”（宿主每次进屏保读 .vd-saver）
                // 只在刚打开开关后选一次：之后用户在屏保页改成别的，就尊重用户的选择
                if (autoSaver(app) && sp.getBoolean("auto_saver.pick", false)) {
                    writeSel("mode=one\nfile=sd/" + SAVER_FILE + "\n");
                    sp.edit().putBoolean("auto_saver.pick", false).apply();
                }
            } catch (Throwable ignored) {
            } finally { saverBusy = false; }
        } }, "journal-saver").start();
    }

    /** 只留最近两天的毫秒值（m. 才是长期数据）。 */
    private static void pruneMs(SharedPreferences sp, String today) {
        if (today.equals(sp.getString("x.last", ""))) return;
        SharedPreferences.Editor e = sp.edit().putString("x.last", today);
        Calendar old = Calendar.getInstance(); old.add(Calendar.DAY_OF_MONTH, -70);
        String cut = day(old.getTimeInMillis());
        for (String k : sp.getAll().keySet()) {
            if (k.startsWith("x.") && !k.equals("x.last") && !k.equals("x." + today)) e.remove(k);
            // 每天读了哪几本、页码：周票只用最近一周，留 70 天
            else if ((k.startsWith("dl.") || k.startsWith("dp.")) && k.length() >= 11 && k.substring(3, 11).compareTo(cut) < 0) e.remove(k);
        }
        e.apply();
    }

    /** 内置阅读器：这本书又读了 ms 毫秒、翻了 pages 页。按书按天的明细（ReadStore）也记一笔（记在今天）。 */
    static void addBook(Context c, String path, String title, String author, long ms, int pages) {
        if (path == null || (ms <= 0 && pages <= 0)) return;
        String k = keyOf(c, title, author, path);
        try { ReadStore.add(c, k, title == null || title.trim().length() == 0 ? Lib.base(new File(path).getName()) : title, author, ms, pages, 0); } catch (Throwable ignored) { }
        addBookTotals(c, path, title, author, ms, pages);
    }

    /** 只加这本书的累计（ReadStore.record 自己写按天的明细）。返回书的 key。 */
    static String addBookTotals(Context c, String path, String title, String author, long ms, int pages) {
        if (path == null || (ms <= 0 && pages <= 0)) return null;
        SharedPreferences sp = p(c);
        String k = keyOf(c, title, author, path);
        String b = "b." + k + ".";
        String d = today();
        SharedPreferences.Editor e = sp.edit()
          .putString(b + "t", title == null || title.trim().length() == 0 ? Lib.base(new File(path).getName()) : title.trim())
          .putString(b + "a", author == null ? "" : author.trim())
          .putString(b + "p", path)
          .putLong(b + "ms", sp.getLong(b + "ms", 0) + Math.max(0, ms))
          .putInt(b + "pg", sp.getInt(b + "pg", 0) + Math.max(0, pages))
          .putString(b + "l", d)
          .putLong(b + "lt", System.currentTimeMillis())   // R30“按书”：最后阅读的具体时刻（l 只有日期）
          .putInt("pg." + d, sp.getInt("pg." + d, 0) + Math.max(0, pages));
        if (sp.getString(b + "s", "").length() == 0) e.putString(b + "s", d);
        String books = sp.getString("books", "");
        if (!("," + books + ",").contains("," + k + ",")) e.putString("books", books.length() == 0 ? k : books + "," + k);
        e.apply();
        return k;
    }

    /**
     * 内置阅读器翻到第 page 页（从 1 数）、全书 total 页：周票上“这一天读了哪几本、读到第几页”，日票上的进度。
     *   dl.yyyyMMdd     这天读过的书（key，逗号，按先后）
     *   dp.yyyyMMdd.key 这天在这本书里读到的页码
     *   b.key.at / .tot 最近读到第几页 / 共几页
     */
    static void notePage(Context c, String path, String title, int page, int total) {
        if (path == null || page <= 0) return;
        SharedPreferences sp = p(c);
        String k = keyOf(c, title, "", path), d = today();
        if (sp.getInt("dp." + d + "." + k, -1) == page && sp.getInt("b." + k + ".tot", 0) == total) return;
        SharedPreferences.Editor e = sp.edit().putInt("dp." + d + "." + k, page).putInt("b." + k + ".at", page).putInt("b." + k + ".tot", Math.max(0, total))
            .putLong("b." + k + ".lt", System.currentTimeMillis());
        String dl = sp.getString("dl." + d, "");
        if (!("," + dl + ",").contains("," + k + ",")) e.putString("dl." + d, dl.length() == 0 ? k : dl + "," + k);
        if (sp.getString("b." + k + ".t", "").length() == 0) e.putString("b." + k + ".t", title == null || title.length() == 0 ? Lib.base(new File(path).getName()) : title).putString("b." + k + ".p", path);
        e.apply();
    }

    /** 这一天读过的书：{key, 书名, 页码}。 */
    static List<String[]> dayBooks(Context c, String d) {
        SharedPreferences sp = p(c);
        List<String[]> out = new ArrayList<String[]>();
        for (String k : sp.getString("dl." + d, "").split(",")) {
            if (k.length() == 0) continue;
            out.add(new String[] { k, sp.getString("b." + k + ".t", "?"), String.valueOf(sp.getInt("dp." + d + "." + k, 0)) });
        }
        return out;
    }

    static int dayPages(Context c, String d) { return p(c).getInt("pg." + d, 0); }

    /** 每本书的档案字段（日票用）。 */
    static String bookStr(Context c, String path, String title, String field) { return p(c).getString("b." + keyOf(c, title, "", path) + "." + field, ""); }
    static int bookInt(Context c, String path, String title, String field) { return p(c).getInt("b." + keyOf(c, title, "", path) + "." + field, 0); }

    /** 读书票的星级（读完票详情里点评）。 */
    static void setStars(Context c, int no, int stars) {
        SharedPreferences sp = p(c);
        String s = sp.getString("tk." + no, null);
        if (s == null) return;
        try { JSONObject o = new JSONObject(s); o.put("stars", Math.max(0, Math.min(5, stars))); sp.edit().putString("tk." + no, o.toString()).apply(); }
        catch (Throwable ignored) { }
    }

    static void setNotes(Context c, String path, String title, String author, int n) {
        String b = "b." + keyOf(c, title, author, path) + ".";
        p(c).edit().putInt(b + "n", Math.max(0, n)).apply();
    }

    /**
     * 读完一本书（读到最后一页，或在书库里标为已读）。第一次读完发一张读书票；返回新票的编号，已经发过返回 0。
     * quote：票上印的一句（用户的第一条划线；没有就不印）。
     */
    static int finish(Context c, String path, String title, String author, String quote) {
        SharedPreferences sp = p(c);
        String k = keyOf(c, title, author, path);
        String b = "b." + k + ".";
        if (sp.getString(b + "f", "").length() > 0) return 0;
        String d = today();
        addBook(c, path, title, author, 0, 0);   // 没在内置阅读器里读过（第三方读完后手动标记）也建档
        if (sp.getString(b + "s", "").length() == 0) sp.edit().putString(b + "s", d).apply();
        int no = sp.getInt("tk.n", 0) + 1;
        JSONObject t = new JSONObject();
        try {
            t.put("no", no);
            t.put("key", k);
            t.put("title", sp.getString(b + "t", title == null ? "" : title));
            t.put("author", sp.getString(b + "a", author == null ? "" : author));
            t.put("path", path);
            t.put("start", sp.getString(b + "s", d));
            t.put("end", d);
            t.put("ms", sp.getLong(b + "ms", 0));
            t.put("pages", sp.getInt(b + "pg", 0));
            t.put("notes", sp.getInt(b + "n", 0));
            if (quote != null && quote.trim().length() > 0) t.put("quote", clip(quote.trim(), 80));
        } catch (Throwable ignored) { }
        sp.edit().putString(b + "f", d).putInt("tk.n", no).putString("tk." + no, t.toString()).apply();
        try { ReadStore.checkYearGoal(c); } catch (Throwable ignored) { }
        return no;
    }

    /** 删掉本机的一张读书票（社区 #85）：票本身，加上这本书的读完日（不然成就、读完数照样算它）。 */
    static void deleteTicket(Context c, Ticket t) {
        SharedPreferences.Editor e = p(c).edit().remove("tk." + t.no);
        if (t.title != null) e.remove("b." + key(t.title, t.author, t.path) + ".f");
        e.apply();
    }

    /** 取消“已读”：书的读完日去掉（已经发的票留着，票是纪念）。 */
    static void unfinish(Context c, String path, String title, String author) {
        p(c).edit().remove("b." + keyOf(c, title, author, path) + ".f").apply();
    }

    private static String clip(String s, int n) {
        s = s.replaceAll("\\s+", " ");
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }

    // ------------------------------------------------------------------ reading back

    static final class Ticket {
        int no; String title = "", author = "", path = "", start = "", end = "", quote = "";
        long ms; int pages, notes, stars;
        String device = "";   // 同一账号别的设备发的票（多设备互通）：设备名；本机的为空
        boolean progress;     // 截至今天的阅读小票（R61 / #459）：现生成、不存，no = 0
        String status = "读完";   // 票上“状态”：读完 / 读到 N%（progress 票用 ProgressTicket.status）
        int pct = 100;        // 进度条（progress 票）
        boolean weread;       // 微信读书在读那本的小票（#717）：start 可能是空的、ms 可能是 -1（接口没给），票上写“—”
        static Ticket of(String json) {
            Ticket t = new Ticket();
            try {
                JSONObject o = new JSONObject(json);
                t.no = o.optInt("no"); t.title = o.optString("title"); t.author = o.optString("author");
                t.path = o.optString("path"); t.start = o.optString("start"); t.end = o.optString("end");
                t.quote = o.optString("quote"); t.ms = o.optLong("ms"); t.pages = o.optInt("pages"); t.notes = o.optInt("notes"); t.stars = o.optInt("stars");
            } catch (Throwable ignored) { }
            return t;
        }
        /** 开始到读完一共几天（含首尾）。 */
        int days() {
            try {
                SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
                long a = f.parse(start).getTime(), b = f.parse(end).getTime();
                return (int) Math.max(1, Math.round((b - a) / 86400000.0) + 1);
            } catch (Throwable e) { return 1; }
        }
    }

    /**
     * 截至今天的阅读小票（R61 / #459）：书库长按 / 阅读器菜单里随时生成，没读完的书也行。用读完票的模板，
     * 状态写“读到 N%”（读完的仍写“读完”）；时长 / 翻页 / 划线 / 天数都是到今天为止的。
     * 这本书一点阅读记录都没有时返回 null（调用方提示，不出空票）。libPct：书库里的百分比，没有给 -1。
     */
    static Ticket progressTicket(Context c, String path, String title, String author, int libPct) {
        String k = keyOf(c, title, author, path);
        ProgressTicket.Data d = ProgressTicket.fromPrefs(p(c).getAll(), k, libPct);
        if (!ProgressTicket.hasRecord(d)) return null;
        String today = today();
        Ticket t = new Ticket();
        t.progress = true;
        t.title = d.title.length() > 0 ? d.title : title == null || title.trim().length() == 0 ? Lib.base(new File(path).getName()) : title.trim();
        t.author = d.author.length() > 0 ? d.author : author == null ? "" : author.trim();
        t.path = path;
        t.start = ProgressTicket.startDate(d, today);
        t.end = ProgressTicket.endDate(d, today);
        t.ms = d.ms; t.pages = d.pages; t.notes = d.notes;
        t.pct = ProgressTicket.percent(d);
        t.status = ProgressTicket.status(d);
        return t;
    }

    /** 读书票，新的在前：本机的，加上同一账号别的设备的（按书名 + 读完日去重）。 */
    static List<Ticket> tickets(Context c) {
        List<Ticket> out = localTickets(c);
        java.util.Set<String> seen = new java.util.HashSet<String>();
        for (Ticket t : out) seen.add(t.title + "|" + t.end);
        int n = p(c).getInt("tk.n", 0);
        try {
            org.json.JSONArray arr = new org.json.JSONArray(p(c).getString("o.tickets", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                Ticket t = Ticket.of(arr.getJSONObject(i).toString());
                t.device = arr.getJSONObject(i).optString("device", "另一台设备");
                if (!seen.add(t.title + "|" + t.end)) continue;
                t.no = n + out.size() + 1;   // 只是票夹里的序号（别的设备上的编号不一样）
                out.add(t);
            }
        } catch (Throwable ignored) { }
        java.util.Collections.sort(out, new java.util.Comparator<Ticket>() {
            @Override public int compare(Ticket a, Ticket b) { int r = b.end.compareTo(a.end); return r != 0 ? r : b.no - a.no; }
        });
        return out;
    }

    /** 本机自己发的读书票（同步上传用）。 */
    static List<Ticket> localTickets(Context c) {
        SharedPreferences sp = p(c);
        int n = sp.getInt("tk.n", 0);
        List<Ticket> out = new ArrayList<Ticket>();
        for (int i = n; i >= 1; i--) {
            String s = sp.getString("tk." + i, null);
            if (s != null) out.add(Ticket.of(s));
        }
        return out;
    }

    /** 这天读了几分钟：本机（内置 + 第三方阅读应用）+ 同账号别的设备 + 导入的 KOReader 统计。 */
    static int minutes(Context c, String d) {
        Integer o = otherDays(c).get(d);
        return Math.min(1440, p(c).getInt("m." + d, 0) + (o == null ? 0 : o) + ReadStore.koMinutes(c, d));
    }

    // 同一账号别的设备每天读了多少分钟（同步时存在 o.days），解析一次缓存住
    private static java.util.Map<String, Integer> oDays = new java.util.HashMap<String, Integer>();
    private static String oDaysSrc = "";
    static synchronized java.util.Map<String, Integer> otherDays(Context c) {
        String src = p(c).getString("o.days", "{}");
        if (!src.equals(oDaysSrc)) {
            java.util.Map<String, Integer> m = new java.util.HashMap<String, Integer>();
            try {
                JSONObject o = new JSONObject(src);
                java.util.Iterator<String> it = o.keys();
                while (it.hasNext()) { String k = it.next(); m.put(k, o.optInt(k)); }
            } catch (Throwable ignored) { }
            oDays = m; oDaysSrc = src;
        }
        return oDays;
    }
    /** 本机 + 别的设备 + 导入的 KOReader 统计，每天的分钟数。 */
    static java.util.Map<String, Integer> allDays(Context c) {
        java.util.Map<String, Integer> m = new java.util.HashMap<String, Integer>(otherDays(c));
        for (java.util.Map.Entry<String, ?> en : p(c).getAll().entrySet())
            if (en.getKey().startsWith("m.") && en.getValue() instanceof Integer) {
                String d = en.getKey().substring(2);
                Integer o = m.get(d);
                m.put(d, Math.min(1440, (Integer) en.getValue() + (o == null ? 0 : o)));
            }
        try {
            for (java.util.Map.Entry<Integer, Long> en : ReadStore.ledger(c).koDays.entrySet()) {
                String d = String.valueOf(en.getKey());
                Integer o = m.get(d);
                m.put(d, (int) Math.min(1440, en.getValue() / 60000L + (o == null ? 0 : o)));
            }
        } catch (Throwable ignored) { }
        return m;
    }

    /** 连续阅读天数：今天读满了从今天往回数，今天还没读满从昨天往回数（今天还有机会）。 */
    static int streak(Context c) {
        Calendar cal = Calendar.getInstance();
        if (minutes(c, day(cal.getTimeInMillis())) < MIN_DAY_MIN) cal.add(Calendar.DAY_OF_MONTH, -1);
        int n = 0;
        while (minutes(c, day(cal.getTimeInMillis())) >= MIN_DAY_MIN && n < 5000) { n++; cal.add(Calendar.DAY_OF_MONTH, -1); }
        return n;
    }

    static int bestStreak(Context c) {
        SharedPreferences sp = p(c);
        int best = Math.max(sp.getInt("best.streak", 0), streak(c));
        if (best != sp.getInt("best.streak", 0)) sp.edit().putInt("best.streak", best).apply();
        return best;
    }

    static int daysRead(Context c) {
        int n = 0;
        for (Integer v : allDays(c).values()) if (v >= MIN_DAY_MIN) n++;
        return n;
    }

    static long totalMs(Context c) { return p(c).getLong("total.ms", 0) + p(c).getLong("o.total.ms", 0) + ReadStore.koTotalMs(c); }

    static int finishedCount(Context c) { return tickets(c).size(); }

    static int notesTotal(Context c) {
        SharedPreferences sp = p(c);
        int n = 0;
        for (String k : sp.getString("books", "").split(",")) if (k.length() > 0) n += sp.getInt("b." + k + ".n", 0);
        return n;
    }

    static long hourMs(Context c, int from, int to) {   // [from, to)，可以跨零点（23..4）
        SharedPreferences sp = p(c);
        long s = 0;
        for (int h = from; h != to; h = (h + 1) % 24) s += sp.getLong("h." + h, 0);
        return s;
    }

    static int bestDayMin(Context c) {
        int best = 0;
        for (Integer v : allDays(c).values()) best = Math.max(best, v);
        return best;
    }

    static long longestBookMs(Context c) {
        SharedPreferences sp = p(c);
        long best = 0;
        for (String k : sp.getString("books", "").split(",")) if (k.length() > 0 && sp.getString("b." + k + ".f", "").length() > 0)
            best = Math.max(best, sp.getLong("b." + k + ".ms", 0));
        return best;
    }

    static long bookMs(Context c, String path, String title, String author) {
        return p(c).getLong("b." + keyOf(c, title, author, path) + ".ms", 0);
    }

    // ------------------------------------------------------------------ achievements

    static final class Badge {
        final String id, name, desc, mark;   // mark：徽章中间的字（一两个字 / 数字）
        final int group;                     // 0 坚持 1 时长 2 读完 3 笔记 4 习惯
        long have, need;                     // 进度
        String date = "";                    // 解锁日，空 = 未解锁
        Badge(String id, int group, String mark, String name, String desc) { this.id = id; this.group = group; this.mark = mark; this.name = name; this.desc = desc; }
        boolean unlocked() { return date.length() > 0; }
    }

    static final String[] GROUPS = { "坚持", "时长", "读完", "笔记", "习惯" };

    private static List<Badge> defs() {
        List<Badge> l = new ArrayList<Badge>();
        l.add(new Badge("streak3", 0, "3", "三日不辍", "连续 3 天每天读满 5 分钟"));
        l.add(new Badge("streak7", 0, "7", "一周如一", "连续 7 天每天读满 5 分钟"));
        l.add(new Badge("streak30", 0, "30", "月不释卷", "连续 30 天每天读满 5 分钟"));
        l.add(new Badge("streak100", 0, "百", "百日之功", "连续 100 天每天读满 5 分钟"));
        l.add(new Badge("streak365", 0, "年", "岁岁有书", "连续 365 天每天读满 5 分钟"));
        l.add(new Badge("hour1", 1, "1h", "开卷有益", "累计阅读 1 小时"));
        l.add(new Badge("hour10", 1, "10h", "渐入佳境", "累计阅读 10 小时"));
        l.add(new Badge("hour100", 1, "100h", "手不释卷", "累计阅读 100 小时"));
        l.add(new Badge("hour500", 1, "500h", "博览群书", "累计阅读 500 小时"));
        l.add(new Badge("hour1000", 1, "千h", "万卷在胸", "累计阅读 1000 小时"));
        l.add(new Badge("book1", 2, "1", "第一本", "读完第一本书，拿到第一张读书票"));
        l.add(new Badge("book5", 2, "5", "五车之始", "读完 5 本书"));
        l.add(new Badge("book10", 2, "10", "十卷书生", "读完 10 本书"));
        l.add(new Badge("book30", 2, "30", "三十而立", "读完 30 本书"));
        l.add(new Badge("book100", 2, "百", "百城南面", "读完 100 本书"));
        l.add(new Badge("thick", 2, "厚", "啃下大部头", "一本书读了 20 小时以上并读完"));
        l.add(new Badge("note10", 3, "划", "有所得", "累计划线 / 笔记 10 条"));
        l.add(new Badge("note100", 3, "笔", "读书笔记", "累计划线 / 笔记 100 条"));
        l.add(new Badge("note500", 3, "札", "札记满箧", "累计划线 / 笔记 500 条"));
        l.add(new Badge("night", 4, "夜", "挑灯夜读", "深夜 23 点到 4 点累计读满 3 小时"));
        l.add(new Badge("dawn", 4, "晨", "晨读", "清晨 5 点到 8 点累计读满 3 小时"));
        l.add(new Badge("marathon", 4, "长", "一口气", "一天里读满 3 小时"));
        l.add(new Badge("days100", 4, "日", "百日读书", "累计 100 天读满 5 分钟（不必连续）"));
        return l;
    }

    /** 所有成就，带当前进度和解锁日。只读，不解锁（解锁在 check 里）。 */
    static List<Badge> badges(Context c) {
        SharedPreferences sp = p(c);
        int best = bestStreak(c);
        long hours = totalMs(c) / 3600000L;
        int fin = finishedCount(c);
        int notes = notesTotal(c);
        long thick = longestBookMs(c) / 3600000L;
        long night = hourMs(c, 23, 4) / 3600000L, dawn = hourMs(c, 5, 8) / 3600000L;
        int bestDay = bestDayMin(c);
        int days = daysRead(c);
        List<Badge> l = defs();
        for (Badge b : l) {
            String id = b.id;
            if (id.startsWith("streak")) { b.have = best; b.need = Long.parseLong(id.substring(6)); }
            else if (id.startsWith("hour")) { b.have = hours; b.need = Long.parseLong(id.substring(4)); }
            else if (id.startsWith("book")) { b.have = fin; b.need = Long.parseLong(id.substring(4)); }
            else if (id.startsWith("note")) { b.have = notes; b.need = Long.parseLong(id.substring(4)); }
            else if (id.equals("thick")) { b.have = thick; b.need = 20; }
            else if (id.equals("night")) { b.have = night; b.need = 3; }
            else if (id.equals("dawn")) { b.have = dawn; b.need = 3; }
            else if (id.equals("marathon")) { b.have = bestDay; b.need = 180; }
            else if (id.equals("days100")) { b.have = days; b.need = 100; }
            b.date = sp.getString("a." + id, "");
            String od = otherBadgeDate(sp, id);   // 别的设备先解锁的：用更早的那天
            if (od.length() > 0 && (b.date.length() == 0 || od.compareTo(b.date) < 0)) b.date = od;
        }
        return l;
    }

    /** 检查有没有新解锁的成就；有就记下来，并在主线程上弹一条提示。返回新解锁的。 */
    static List<Badge> check(final Context c) {
        SharedPreferences sp = p(c);
        List<Badge> fresh = new ArrayList<Badge>();
        SharedPreferences.Editor e = null;
        String d = today();
        for (Badge b : badges(c)) {
            if (b.unlocked() || b.have < b.need) continue;
            if (e == null) e = sp.edit();
            e.putString("a." + b.id, d);
            b.date = d;
            fresh.add(b);
        }
        if (e != null) e.apply();
        if (!fresh.isEmpty()) {
            final String msg = fresh.size() == 1 ? "获得成就「" + fresh.get(0).name + "」" : "获得 " + fresh.size() + " 个新成就：「" + fresh.get(0).name + "」等";
            new Handler(Looper.getMainLooper()).post(new Runnable() { @Override public void run() {
                try { VeraToast.show(c, msg); } catch (Throwable ignored) { }
            } });
        }
        return fresh;
    }

    static int unlockedCount(Context c) {
        int n = 0;
        for (java.util.Map.Entry<String, ?> en : p(c).getAll().entrySet()) if (en.getKey().startsWith("a.")) n++;
        return n;
    }

    static int badgeTotal() { return defs().size(); }

    private static String otherBadgeDate(SharedPreferences sp, String id) {
        try {
            org.json.JSONArray arr = new org.json.JSONArray(sp.getString("o.badges", "[]"));
            for (int i = 0; i < arr.length(); i++) { JSONObject o = arr.getJSONObject(i); if (id.equals(o.optString("id"))) return o.optString("date", ""); }
        } catch (Throwable ignored) { }
        return "";
    }

    // ------------------------------------------------------------------ 多设备互通（同一账号）

    /**
     * 和统计一起同步（Stats.doSyncBlocking 成功之后，在它的线程里）：上传本机的阅读日历、读书票、成就，收下同一账号别的设备的
     * （o.days / o.tickets / o.badges / o.total.ms）。官网“阅读档案”页看到的就是这些合在一起。返回错误说明，成功返回 null。
     */
    static String syncBlocking(Context c, String token, String did) {
        try {
            SharedPreferences sp = p(c);
            JSONObject days = new JSONObject();
            for (java.util.Map.Entry<String, ?> en : sp.getAll().entrySet())
                if (en.getKey().startsWith("m.") && en.getValue() instanceof Integer && (Integer) en.getValue() > 0) days.put(en.getKey().substring(2), en.getValue());
            org.json.JSONArray tk = new org.json.JSONArray();
            for (Ticket t : localTickets(c)) {
                JSONObject o = new JSONObject();
                o.put("title", t.title); o.put("author", t.author); o.put("start", t.start); o.put("end", t.end);
                o.put("ms", t.ms); o.put("pages", t.pages); o.put("notes", t.notes); o.put("stars", t.stars); o.put("quote", t.quote);
                tk.put(o);
            }
            org.json.JSONArray bg = new org.json.JSONArray();
            for (Badge b : badges(c)) {
                JSONObject o = new JSONObject();
                o.put("id", b.id); o.put("name", b.name); o.put("desc", b.desc); o.put("mark", b.mark); o.put("group", b.group);
                o.put("date", sp.getString("a." + b.id, "")); o.put("have", b.have); o.put("need", b.need);
                bg.put(o);
            }
            JSONObject j = new JSONObject();
            j.put("days", days); j.put("tickets", tk); j.put("badges", bg); j.put("total_ms", sp.getLong("total.ms", 0));
            JSONObject req = new JSONObject();
            req.put("device_id", did); req.put("token", token); req.put("journal", j);
            java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(StoreNet.base() + "/api/journal/sync").openConnection();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            int code;
            try {
                h.setRequestMethod("POST"); h.setDoOutput(true);
                h.setConnectTimeout(12000); h.setReadTimeout(20000);
                h.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                h.setRequestProperty("User-Agent", "VeraDroid/Journal");
                byte[] body = req.toString().getBytes("UTF-8");
                h.setFixedLengthStreamingMode(body.length);
                java.io.OutputStream os = h.getOutputStream();
                try { os.write(body); } finally { os.close(); }
                code = h.getResponseCode();
                java.io.InputStream in = code >= 400 ? h.getErrorStream() : h.getInputStream();
                if (in != null) try { byte[] buf = new byte[4096]; int n; while ((n = in.read(buf)) > 0) bo.write(buf, 0, n); } finally { in.close(); }
            } finally { h.disconnect(); }
            JSONObject resp = new JSONObject(bo.toString("UTF-8"));
            if (code == 404) return null;   // 老服务器没有这个接口：不算错
            if (code >= 400 || !resp.optBoolean("ok", false)) return resp.optString("error", "阅读档案同步失败 (HTTP " + code + ")");
            JSONObject od = resp.optJSONObject("other_days");
            org.json.JSONArray ot = resp.optJSONArray("other_tickets"), ob = resp.optJSONArray("other_badges");
            sp.edit()
              .putString("o.days", od == null ? "{}" : od.toString())
              .putString("o.tickets", ot == null ? "[]" : ot.toString())
              .putString("o.badges", ob == null ? "[]" : ob.toString())
              .putLong("o.total.ms", Math.max(0, resp.optLong("other_total_ms", 0)))
              .putInt("o.devices", resp.optInt("device_count", 1))
              .putLong("o.at", System.currentTimeMillis())
              .apply();
            check(c.getApplicationContext());   // 合起来以后可能刚好够了某个成就
            return null;
        } catch (Throwable t) {
            return "阅读档案同步失败：" + t.getMessage();
        }
    }

    /**
     * #587（KPW6）：清空本机的阅读档案。“重置本机阅读统计”只清 Stats 的时长（read.*），档案是另一份数据，以前没有任何清除入口。
     * 清掉：每天的分钟数、分时段时长、按书的记录、成就、读书票、累计时长、KOReader 导入的记录、按书按天的明细。
     * 不动：阅读目标（goal.*）、迁移标记（rs.*，清了会把旧数据再迁一遍）、别的设备同步来的那份（o.*，下次同步服务器还会给）、
     * 书本身 / 阅读位置 / 书签 / 划线（都不在这份数据里）。返回清掉了多少项。
     */
    static int clearAll(Context c) {
        SharedPreferences sp = p(c);
        SharedPreferences.Editor e = sp.edit();
        int n = 0;
        for (String k : new ArrayList<String>(sp.getAll().keySet())) if (isRecordKey(k)) { e.remove(k); n++; }
        e.commit();
        synchronized (Journal.class) { keyMemoIn = null; keyMemoOut = null; }
        ReadStore.clearAll();
        try {
            File[] fs = Store.cache("ticket").listFiles();
            if (fs != null) for (File f : fs) if (f.isFile()) f.delete();
        } catch (Throwable ignored) { }
        return n;
    }

    /** 这个键是不是阅读记录（清空档案时删）。设置和同步来的别人的数据不算。 */
    static boolean isRecordKey(String k) {
        if (k == null) return false;
        // x.<日期> 是当天的毫秒累计（addTime 用它加上新读的时间再写回 m.<日期>）：不清的话，清空后再读一会儿当天的时间整个回来；
        // best.streak 是“最长连续天数”，成就检查用它。x.last 只是清理旧 x. 键的日期记号，不算记录。（走查 12-24）
        return k.startsWith("m.") || k.startsWith("h.") || k.startsWith("b.") || k.startsWith("hy.") || k.startsWith("a.")
            || k.startsWith("tk.") || k.startsWith("ko.") || k.equals("books") || k.equals("total.ms")
            || (k.startsWith("x.") && !k.equals("x.last")) || k.equals("best.streak")
            // 按天的页数 pg.<日期>、当天读过哪些书 dl.<日期>、每本书当天读到的页 dp.<日期>.<书>（走查 12-24：清空前读 3 页、清空后读 6 页，当天记成 9 页）
            || k.startsWith("pg.") || k.startsWith("dl.") || k.startsWith("dp.");
    }

    /** 关掉互通 / 解绑时：别的设备的数据不再算进来。 */
    static void clearOthers(Context c) {
        p(c).edit().remove("o.days").remove("o.tickets").remove("o.badges").remove("o.total.ms").remove("o.devices").remove("o.at").apply();
    }

    // ------------------------------------------------------------------ ticket covers

    /** 任意一本书的封面缩略图（日票用），缓存按路径。 */
    static Bitmap coverFor(Context c, String path, int w, int h) {
        try {
            File cache = new File(Store.cache("ticket"), "p" + Integer.toHexString(path.hashCode()) + "-" + w + "x" + h + ".png");
            if (cache.isFile()) { Bitmap bm = android.graphics.BitmapFactory.decodeFile(cache.getPath()); if (bm != null) return bm; }
            File f = new File(path);
            if (!f.isFile()) return null;
            Bitmap bm = Books.cover(f, w, h);
            if (bm == null) return null;
            FileOutputStream o = new FileOutputStream(cache);
            try { bm.compress(Bitmap.CompressFormat.PNG, 100, o); } finally { o.close(); }
            return bm;
        } catch (Throwable e) { return null; }
    }

    /** 票上的封面缩略图（后台生成，缓存在应用私有目录）。拿不到返回 null。 */
    static Bitmap ticketCover(Context c, Ticket t, int w, int h) {
        if (t.weread) return WeRead.cover(c);
        if (t.progress) return coverFor(c, t.path, w, h);   // 截至今天的小票没有编号，不能用按编号的缓存
        try {
            File cache = new File(Store.cache("ticket"), t.no + "-" + w + "x" + h + ".png");
            if (cache.isFile()) { Bitmap bm = android.graphics.BitmapFactory.decodeFile(cache.getPath()); if (bm != null) return bm; }
            File f = new File(t.path);
            if (!f.isFile()) return null;
            Bitmap bm = Books.cover(f, w, h);
            if (bm == null) return null;
            FileOutputStream o = new FileOutputStream(cache);
            try { bm.compress(Bitmap.CompressFormat.PNG, 100, o); } finally { o.close(); }
            return bm;
        } catch (Throwable e) { return null; }
    }

    // ------------------------------------------------------------------ 按书（R30 / #407）

    /** 每本本地书一条（BookLog.Entry），最近读的在前；进度和“上次打开”再拿阅读器偏好里的补上（第三方阅读器打开的也有时刻）。 */
    static List<BookLog.Entry> bookLog(Context c) {
        List<BookLog.Entry> out = BookLog.entries(p(c).getAll());
        try {   // KOReader 导入的：对上本地书的加到那本上；对不上的单独一条
            java.util.Map<String, BookLog.Entry> byKey = new java.util.HashMap<String, BookLog.Entry>();
            for (BookLog.Entry e : out) byKey.put(e.key, e);
            for (ReadStats.Book b : ReadStore.ledger(c).books.values()) {
                if (b.koMs <= 0) continue;
                BookLog.Entry e = byKey.get(b.key);
                if (e == null) {
                    e = new BookLog.Entry();
                    e.key = b.key; e.title = b.title; e.author = b.author;
                    int f = b.firstDay(), l = b.lastDay();
                    e.start = f > 0 ? String.valueOf(f) : ""; e.last = l > 0 ? String.valueOf(l) : "";
                    out.add(e);
                }
                e.ms += b.koMs;
            }
        } catch (Throwable ignored) { }
        try {
            SharedPreferences r = Store.prefs(c, "reader");
            for (BookLog.Entry e : out) {
                if (e.path.length() == 0) continue;
                String q = e.path;
                if (!r.contains("p:" + q) && !r.contains("d:" + q) && !r.contains("r:" + q)) continue;
                BookLog.applyReader(e, r.getInt("p:" + q, 0), r.getInt("t:" + q, 0), r.getBoolean("d:" + q, false), r.getLong("r:" + q, 0));
            }
        } catch (Throwable ignored) { }
        BookLog.sort(out);
        return out;
    }

    /** 删掉这几本书的阅读记录（BookLog.forget 说明删哪些、不删哪些）。返回删了几本。 */
    static int forgetBooks(Context c, java.util.Collection<String> keys) {
        if (keys == null || keys.isEmpty()) return 0;
        SharedPreferences sp = p(c);
        try { ReadStore.forget(c, keys); } catch (Throwable ignored) { }   // 按书按天的明细、导入的 KOReader 记录
        BookLog.Edit ed = BookLog.forget(sp.getAll(), keys);
        if (ed.empty()) return 0;
        SharedPreferences.Editor e = sp.edit();
        for (String k : ed.remove) e.remove(k);
        for (java.util.Map.Entry<String, String> en : ed.put.entrySet()) e.putString(en.getKey(), en.getValue());
        e.commit();
        return keys.size();
    }

    /** 删书用：这些文件 / 文件夹（paths）对应的阅读记录（按记录里的路径，再按书名 titles 算 key 补上）。 */
    static java.util.Set<String> keysFor(Context c, java.util.Collection<String> paths, java.util.Collection<String> titles) {
        List<String> extra = new ArrayList<String>();
        if (titles != null) for (String t : titles) if (t != null && t.trim().length() > 0) extra.add(key(t, "", null));
        return BookLog.keysForPaths(p(c).getAll(), paths, extra);
    }

    static String fmtDate(String d) {
        if (d == null || d.length() != 8) return d == null ? "" : d;
        return d.substring(0, 4) + "." + d.substring(4, 6) + "." + d.substring(6);
    }

    static String fmtDur(long ms) {
        long m = ms / 60000L;
        if (m < 60) return m + " 分钟";
        return (m / 60) + " 小时" + (m % 60 > 0 ? " " + (m % 60) + " 分" : "");
    }
}
