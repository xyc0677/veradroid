package com.veradroid.home;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 统一生词本（功能清单 R2）：VeraDroid 阅读器里查过、点了“加入生词本”的词，和 Kindle 原生阅读器里查过的词
 * （宿主 kvocab.sh 只读拷来的 /sdcard/VeraDroid/.kindle-vocab.db）合成一本，按遗忘曲线每天出要复习的词。
 *
 * 存在 Store 的 files/vocab.json（以前在应用私有目录，见 Carry）：[{w, ctx, book, src, t, lv, due}]，due 是“第几天”（从 1970 起的本地日期）。
 * Kindle 的词导进来以后状态也记在这里；删掉的词记在 gone 里，下次导入不再加回来。Kindle 的 vocab.db 绝不写。
 */
final class Vocab {
    private Vocab() { }

    /** 认识以后隔几天再复习（第 lv 档）；不认识回到第 0 档，明天再来 */
    static final int[] GAP = { 1, 2, 4, 7, 15, 30, 60 };
    static final String KINDLE_DB = "/data/media/0/VeraDroid/.kindle-vocab.db";
    private static final String TAG = "VeraVocab";

    static final class Word {
        String w, ctx, book, src; long t; int lv, due;
        String key() { return w.toLowerCase(Locale.ROOT).trim(); }
        boolean kindle() { return "kindle".equals(src); }
    }

    private static List<Word> words;
    private static java.util.Set<String> gone;
    private static long kindleSig = -1;
    static int version;

    static int today() {
        Calendar c = Calendar.getInstance();
        long off = c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET);
        return (int) ((System.currentTimeMillis() + off) / 86400000L);
    }

    // .vdhome/state/files/vocab.json：跟着 Android 内部存储走（卸载重装、全新安装都留着）；以前在私有目录 files/，第一次用时接过来（Carry）
    private static File file(Context c) { return Store.carried(c, "vocab.json"); }

    private static synchronized void load(Context c) {
        if (words != null) return;
        words = new ArrayList<Word>();
        gone = new java.util.HashSet<String>();
        try {
            File f = file(c);
            if (f.isFile()) {
                org.json.JSONObject o = new org.json.JSONObject(new String(Dl.read(f), "UTF-8"));
                org.json.JSONArray a = o.optJSONArray("words");
                for (int i = 0; a != null && i < a.length(); i++) {
                    org.json.JSONObject j = a.getJSONObject(i);
                    Word w = new Word();
                    w.w = j.optString("w"); w.ctx = j.optString("ctx", ""); w.book = j.optString("book", ""); w.src = j.optString("src", "vera");
                    w.t = j.optLong("t"); w.lv = j.optInt("lv"); w.due = j.optInt("due");
                    if (w.w.length() > 0) words.add(w);
                }
                org.json.JSONArray g = o.optJSONArray("gone");
                for (int i = 0; g != null && i < g.length(); i++) gone.add(g.getString(i));
                kindleSig = o.optLong("ksig", -1);
            }
        } catch (Throwable t) { android.util.Log.w(TAG, "load: " + t); }
    }

    private static synchronized void save(Context c) {
        try {
            org.json.JSONArray a = new org.json.JSONArray();
            for (Word w : words) {
                org.json.JSONObject j = new org.json.JSONObject();
                j.put("w", w.w); j.put("ctx", w.ctx); j.put("book", w.book); j.put("src", w.src); j.put("t", w.t); j.put("lv", w.lv); j.put("due", w.due);
                a.put(j);
            }
            org.json.JSONArray g = new org.json.JSONArray();
            for (String s : gone) g.put(s);
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("words", a); o.put("gone", g); o.put("ksig", kindleSig);
            File f = file(c), tmp = new File(f.getPath() + ".tmp");
            java.io.FileOutputStream out = new java.io.FileOutputStream(tmp);
            try { out.write(o.toString().getBytes("UTF-8")); out.getFD().sync(); } finally { out.close(); }
            if (!tmp.renameTo(f)) android.util.Log.w(TAG, "save: rename failed");
        } catch (Throwable t) { android.util.Log.w(TAG, "save: " + t); }
        version++;
    }

    private static Word find(String key) {
        for (Word w : words) if (w.key().equals(key)) return w;
        return null;
    }

    /** 阅读器里点“加入生词本”。已经有了就更新例句，返回 false。 */
    static synchronized boolean add(Context c, String word, String ctx, String book) {
        load(c);
        if (word == null || word.trim().length() == 0) return false;
        Word w = find(word.toLowerCase(Locale.ROOT).trim());
        if (w != null) { if (ctx != null && ctx.length() > 0) w.ctx = ctx; save(c); return false; }
        w = new Word();
        w.w = word.trim(); w.ctx = ctx == null ? "" : ctx; w.book = book == null ? "" : book; w.src = "vera";
        w.t = System.currentTimeMillis(); w.lv = 0; w.due = today() + 1;   // 今天刚查过，明天开始复习
        gone.remove(w.key());
        words.add(w);
        save(c);
        return true;
    }

    static synchronized boolean has(Context c, String word) {
        load(c);
        return word != null && find(word.toLowerCase(Locale.ROOT).trim()) != null;
    }

    static synchronized void remove(Context c, Word w) {
        load(c);
        words.remove(w);
        gone.add(w.key());
        save(c);
    }

    /** 复习一个词：认识 → 升一档、隔几天再来；不认识 → 回第 0 档、明天再来。 */
    static synchronized void review(Context c, Word w, boolean known) {
        load(c);
        if (known) { w.lv = Math.min(GAP.length - 1, w.lv + 1); w.due = today() + GAP[w.lv]; }
        else { w.lv = 0; w.due = today() + 1; }
        save(c);
    }

    /** 全部生词（最近加的在前）。 */
    static synchronized List<Word> all(Context c) {
        load(c);
        List<Word> out = new ArrayList<Word>(words);
        Collections.sort(out, new Comparator<Word>() { @Override public int compare(Word a, Word b) { return Long.compare(b.t, a.t); } });
        return out;
    }

    /** 今天该复习的（到期最早的在前；Kindle 一下导进来几百个时每天最多 limit 个）。 */
    static synchronized List<Word> due(Context c, int limit) {
        load(c);
        int d = today();
        List<Word> out = new ArrayList<Word>();
        for (Word w : words) if (w.due <= d) out.add(w);
        Collections.sort(out, new Comparator<Word>() { @Override public int compare(Word a, Word b) { return a.due != b.due ? a.due - b.due : Long.compare(a.t, b.t); } });
        return out.size() > limit ? new ArrayList<Word>(out.subList(0, limit)) : out;
    }

    static synchronized int dueCount(Context c) {
        load(c);
        int d = today(), n = 0;
        for (Word w : words) if (w.due <= d) n++;
        return n;
    }

    static synchronized int size(Context c) { load(c); return words.size(); }

    /**
     * 合进 Kindle 原生查过的词（后台线程调）。vocab.db 的表（Kindle 固件里一直是这样）：
     * WORDS(id "en:apple", word, stem, lang, timestamp)、LOOKUPS(word_key, book_key, usage 例句, timestamp)、BOOK_INFO(id, title)。
     * 没变（文件大小 + 修改时间）就不读。返回新加了几个。
     */
    static int importKindle(Context c) {
        File f = new File(KINDLE_DB);
        if (!f.isFile()) return 0;
        long sig = f.length() * 31 + f.lastModified() + new File(KINDLE_DB + "-wal").lastModified();
        synchronized (Vocab.class) { load(c); if (sig == kindleSig) return 0; }
        List<Word> got = new ArrayList<Word>();
        android.database.sqlite.SQLiteDatabase db = null;
        android.database.Cursor cur = null;
        try {
            db = android.database.sqlite.SQLiteDatabase.openDatabase(f.getPath(), null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            cur = db.rawQuery("SELECT w.word, l.usage, b.title, l.timestamp FROM LOOKUPS l JOIN WORDS w ON l.word_key = w.id"
                + " LEFT JOIN BOOK_INFO b ON l.book_key = b.id ORDER BY l.timestamp", null);
            while (cur.moveToNext()) {
                Word w = new Word();
                w.w = cur.getString(0) == null ? "" : cur.getString(0).trim();
                w.ctx = cur.getString(1) == null ? "" : cur.getString(1).trim();
                w.book = cur.getString(2) == null ? "" : cur.getString(2).trim();
                w.t = cur.getLong(3);
                if (w.t < 1000000000000L) w.t *= 1000;   // 有的固件存秒
                w.src = "kindle";
                if (w.w.length() > 0 && w.w.length() <= 64) got.add(w);
            }
        } catch (Throwable t) {
            android.util.Log.w(TAG, "kindle vocab.db: " + t);
            return 0;
        } finally {
            if (cur != null) try { cur.close(); } catch (Throwable ignored) { }
            if (db != null) try { db.close(); } catch (Throwable ignored) { }
        }
        int added = 0;
        synchronized (Vocab.class) {
            load(c);
            int d = today();
            for (Word w : got) {
                String k = w.key();
                if (gone.contains(k)) continue;
                Word have = find(k);
                if (have != null) { if (have.ctx.length() == 0 && w.ctx.length() > 0) have.ctx = w.ctx; continue; }
                w.lv = 0; w.due = d;
                words.add(w); added++;
            }
            kindleSig = sig;
            save(c);
        }
        if (added > 0) android.util.Log.i(TAG, "kindle vocab: " + added + " new words");
        return added;
    }

    // ------------------------------------------------------------------ 批 F：导出 Anki / 表格，导入 KOReader 生词本

    /** 导出用：全部生词（按加入时间，早的在前）。 */
    static synchronized List<VocabExport.Row> rows(Context c) {
        load(c);
        List<Word> l = new ArrayList<Word>(words);
        Collections.sort(l, new Comparator<Word>() { @Override public int compare(Word a, Word b) { return Long.compare(a.t, b.t); } });
        List<VocabExport.Row> out = new ArrayList<VocabExport.Row>();
        for (Word w : l) out.add(new VocabExport.Row(w.w, w.ctx, w.book, w.src, w.t));
        return out;
    }

    /** KOReader 生词本放在哪：用户拷到 Kindle 书库根目录、VeraDroid 文件夹或下载目录（KOReader 自己的 settings 目录 Android 里看不到）。 */
    static File koreaderDb() {
        String[] c = { "/data/media/0/KindleLibrary/vocabulary_builder.sqlite3", "/data/media/0/VeraDroid/vocabulary_builder.sqlite3",
            "/data/media/0/Download/vocabulary_builder.sqlite3", "/data/media/0/koreader/settings/vocabulary_builder.sqlite3" };
        for (String p : c) { File f = new File(p); if (f.isFile()) return f; }
        return null;
    }

    /**
     * 合进 KOReader 的生词本（只读）：vocabulary(word, title_id, create_time 秒, prev_context, next_context) + title(id, name)。
     * 已有的词不重复加（没有例句时补上），删掉过的不加回来。返回新加了几个；读不了返回 -1。后台线程调。
     */
    static int importKoreader(Context c, File f) {
        List<Word> got = new ArrayList<Word>();
        android.database.sqlite.SQLiteDatabase db = null;
        android.database.Cursor cur = null;
        try {
            db = android.database.sqlite.SQLiteDatabase.openDatabase(f.getPath(), null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            cur = db.rawQuery("SELECT v.word, v.prev_context, v.next_context, t.name, v.create_time FROM vocabulary v LEFT JOIN title t ON v.title_id = t.id ORDER BY v.create_time", null);
            while (cur.moveToNext()) {
                Word w = new Word();
                w.w = cur.getString(0) == null ? "" : cur.getString(0).trim();
                w.ctx = VocabExport.koContext(cur.getString(1), w.w, cur.getString(2));
                w.book = cur.getString(3) == null ? "" : cur.getString(3).trim();
                w.t = cur.getLong(4);
                if (w.t < 1000000000000L) w.t *= 1000;
                w.src = "koreader";
                if (w.w.length() > 0 && w.w.length() <= 64) got.add(w);
            }
        } catch (Throwable t) {
            android.util.Log.w(TAG, "koreader vocab: " + t);
            return -1;
        } finally {
            if (cur != null) try { cur.close(); } catch (Throwable ignored) { }
            if (db != null) try { db.close(); } catch (Throwable ignored) { }
        }
        int added = 0;
        synchronized (Vocab.class) {
            load(c);
            int d = today();
            for (Word w : got) {
                String k = w.key();
                if (gone.contains(k)) continue;
                Word have = find(k);
                if (have != null) { if (have.ctx.length() == 0 && w.ctx.length() > 0) have.ctx = w.ctx; continue; }
                w.lv = 0; w.due = d;
                words.add(w); added++;
            }
            save(c);
        }
        return added;
    }
}
