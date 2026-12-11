package com.veradroid.home;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 阅读器高亮与笔记存储（按书路径哈希分文件保存在应用私有目录 JSON，同时支持导出 Markdown 到
 * /sdcard/VeraDroid/notes/<书名>.md 方便通过 USB 直接读取）。
 */
final class BookNotes {
    private static final String TAG = "VeraHome";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    static final class Entry {
        final String id;
        final int chapter;
        final int start;
        final int end;
        final String text;
        String note;
        final long createdAt;

        Entry(String id, int chapter, int start, int end, String text, String note, long createdAt) {
            this.id = id;
            this.chapter = chapter;
            this.start = start;
            this.end = end;
            this.text = text == null ? "" : text;
            this.note = note == null ? "" : note;
            this.createdAt = createdAt;
        }

        boolean hasNote() { return note != null && !note.trim().isEmpty(); }
    }

    private static final Comparator<Entry> ORDER = new Comparator<Entry>() {
        @Override public int compare(Entry a, Entry b) {
            if (a.chapter != b.chapter) return a.chapter - b.chapter;
            if (a.start != b.start) return a.start - b.start;
            return Long.compare(a.createdAt, b.createdAt);
        }
    };

    private static String keyFor(String bookPath) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest((bookPath == null ? "" : bookPath).getBytes(UTF8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8 && i < d.length; i++) {
                int v = d[i] & 0xff;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString((bookPath == null ? "" : bookPath).hashCode());
        }
    }

    /** 书改名 / 挪了位置：笔记文件跟着换名（笔记按路径的哈希存）。 */
    static void move(Context ctx, String from, String to) {
        try {
            File a = storeFile(ctx, from), b = storeFile(ctx, to);
            if (a.isFile() && !b.exists()) a.renameTo(b);
        } catch (Throwable ignored) { }
    }

    /** 书的文件删掉了：笔记一起删（导出的 Markdown 留在 VeraDroid/notes 里）。 */
    static void purge(Context ctx, String bookPath) {
        try { File a = storeFile(ctx, bookPath); if (a.isFile()) a.delete(); } catch (Throwable ignored) { }
    }

    private static File storeFile(Context ctx, String bookPath) {
        File dir = new File(ctx.getFilesDir(), "book_notes");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, keyFor(bookPath) + ".json");
    }

    static List<Entry> load(Context ctx, String bookPath) {
        List<Entry> out = new ArrayList<Entry>();
        File f = storeFile(ctx, bookPath);
        if (!f.isFile()) return out;
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            JSONArray arr = new JSONArray(new String(bos.toByteArray(), UTF8));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                int ch = o.optInt("chapter", 0);
                int st = o.optInt("start", 0);
                int en = o.optInt("end", st);
                if (en <= st) continue;
                String id = o.optString("id", ch + ":" + st + ":" + en);
                String txt = o.optString("text", "");
                String nt = o.optString("note", "");
                long ts = o.optLong("createdAt", 0L);
                out.add(new Entry(id, ch, st, en, txt, nt, ts));
            }
            Collections.sort(out, ORDER);
        } catch (Throwable t) {
            Log.w(TAG, "BookNotes load failed: " + t);
        }
        return out;
    }

    static void save(Context ctx, String bookPath, List<Entry> list) {
        Collections.sort(list, ORDER);
        File f = storeFile(ctx, bookPath);
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try {
            JSONArray arr = new JSONArray();
            for (Entry e : list) {
                JSONObject o = new JSONObject();
                o.put("id", e.id);
                o.put("chapter", e.chapter);
                o.put("start", e.start);
                o.put("end", e.end);
                o.put("text", e.text);
                o.put("note", e.note);
                o.put("createdAt", e.createdAt);
                arr.put(o);
            }
            FileOutputStream fos = new FileOutputStream(tmp);
            fos.write(arr.toString(2).getBytes(UTF8));
            fos.flush();
            fos.close();
            if (!tmp.renameTo(f)) {
                FileOutputStream fos2 = new FileOutputStream(f);
                fos2.write(arr.toString(2).getBytes(UTF8));
                fos2.close();
                tmp.delete();
            }
        } catch (Throwable t) {
            Log.w(TAG, "BookNotes save failed: " + t);
            tmp.delete();
        }
    }

    static String safeFileName(String title) {
        String s = title == null ? "" : title.trim();
        s = s.replaceAll("[\\\\/:*?\"<>|\\r\\n]+", "_");
        if (s.isEmpty()) s = "book";
        if (s.length() > 64) s = s.substring(0, 64);
        return s;
    }

    /** 导出 Markdown 到 /sdcard/VeraDroid/notes/<书名>.md（USB 可直接读取）。 */
    static File exportMarkdown(String bookTitle, List<Entry> list) {
        String title = (bookTitle == null || bookTitle.trim().isEmpty()) ? "未命名书籍" : bookTitle.trim();
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(title).append("\n\n");
        sb.append("> 导出时间：").append(fmt.format(new Date()))
          .append(" · 共 ").append(list.size()).append(" 条高亮/笔记\n\n");
        for (int i = 0; i < list.size(); i++) {
            Entry e = list.get(i);
            String ts = e.createdAt > 0 ? fmt.format(new Date(e.createdAt)) : "";
            sb.append("### ").append(i + 1).append(". 第 ").append(e.chapter + 1).append(" 章");
            if (!ts.isEmpty()) sb.append(" · ").append(ts);
            sb.append("\n\n");
            String quote = e.text.replace("\r", "").trim();
            for (String line : quote.split("\n")) {
                sb.append("> ").append(line.trim()).append("\n");
            }
            sb.append("\n");
            if (e.hasNote()) {
                sb.append("**笔记**：").append(e.note.trim()).append("\n\n");
            }
            sb.append("---\n\n");
        }
        String fn = safeFileName(title) + ".md";
        File[] dirs = { new File("/sdcard/VeraDroid/notes"), new File("/data/media/0/VeraDroid/notes") };
        for (File dir : dirs) {
            try {
                if (!dir.exists()) dir.mkdirs();
                if (!dir.isDirectory()) continue;
                File out = new File(dir, fn);
                FileOutputStream fos = new FileOutputStream(out);
                fos.write(sb.toString().getBytes(UTF8));
                fos.flush();
                fos.close();
                return out;
            } catch (Throwable ignored) { }
        }
        return null;
    }

    private static boolean isSentenceEnd(char c) {
        return c == '。' || c == '！' || c == '？' || c == '；' || c == '!' || c == '?' || c == ';' || c == '\n' || c == '\r';
    }

    private static boolean isCloseQuote(char c) {
        return c == '”' || c == '’' || c == '」' || c == '』' || c == '》' || c == '）' || c == '"' || c == ')' || c == ']';
    }

    private static boolean isBlank(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u3000';
    }

    /** 取 text 中包含 offset 的完整句子 [start, end)；去掉首尾空白。 */
    static int[] sentenceBounds(String text, int offset) {
        if (text == null || text.isEmpty()) return null;
        int len = text.length();
        int pos = Math.max(0, Math.min(len - 1, offset));
        int s = pos;
        while (s > 0 && !isSentenceEnd(text.charAt(s - 1))) s--;
        int e = pos + 1;
        while (e < len && !isSentenceEnd(text.charAt(e - 1))) e++;
        while (e < len && isCloseQuote(text.charAt(e))) e++;
        while (s < e && isBlank(text.charAt(s))) s++;
        while (e > s && isBlank(text.charAt(e - 1))) e--;
        if (e <= s) return paragraphBounds(text, offset);
        return new int[] { s, e };
    }

    /** 取 text 中包含 offset 的完整段落 [start, end)；去掉首尾空白。 */
    static int[] paragraphBounds(String text, int offset) {
        if (text == null || text.isEmpty()) return null;
        int len = text.length();
        int pos = Math.max(0, Math.min(len - 1, offset));
        int s = pos;
        while (s > 0 && text.charAt(s - 1) != '\n' && text.charAt(s - 1) != '\r') s--;
        int e = pos + 1;
        while (e < len && text.charAt(e) != '\n' && text.charAt(e) != '\r') e++;
        while (s < e && isBlank(text.charAt(s))) s++;
        while (e > s && isBlank(text.charAt(e - 1))) e--;
        if (e <= s) return null;
        return new int[] { s, e };
    }
}
