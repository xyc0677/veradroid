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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 阅读器高亮与笔记存储（按书路径哈希分文件保存 JSON，在 /data/media/0/.vdhome/state/files/book_notes，跟着 Android 内部存储走，
 * 卸载重装、全新安装都留着；以前在应用私有目录，第一次用时接过来，见 Carry。同时支持导出 Markdown 到
 * /sdcard/VeraDroid/notes/<书名>.md 方便通过 USB 直接读取；更多格式、推送、导入见 NotesExport / NotesHub / NotesActivity）。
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
            Store.carriedMove(ctx, rel(from), rel(to));
        } catch (Throwable ignored) { }
    }

    /** 书的文件删掉了：笔记一起删（导出的 Markdown 留在 VeraDroid/notes 里）。 */
    static void purge(Context ctx, String bookPath) {
        try { Store.carriedDelete(ctx, rel(bookPath)); } catch (Throwable ignored) { }   // 私有目录里老的那份一起删，不会再“复活”
    }

    private static String rel(String bookPath) { return "book_notes/" + keyFor(bookPath) + ".json"; }

    /** 在 Store 的 files/book_notes 里（跟着 Android 内部存储走：卸载重装、全新安装都留着），见 Carry。 */
    private static File storeFile(Context ctx, String bookPath) { return Store.carried(ctx, rel(bookPath)); }

    /** 笔记文件的修改时间（0 = 没有）：阅读器放在后台时，别处改过笔记就重新打开。 */
    static long stamp(Context ctx, String bookPath) { return storeFile(ctx, bookPath).lastModified(); }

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
        lastCtx = ctx == null ? null : ctx.getApplicationContext();
        lastPath = bookPath;
        lastList = list;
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

    static String safeFileName(String title) { return NotesExport.safeName(title, "book"); }

    /** 这本书有没有存过笔记（导出页列书用；不读内容）。 */
    static boolean has(Context ctx, String bookPath) {
        File f = storeFile(ctx, bookPath);
        return f.isFile() && f.length() > 4;
    }

    // 阅读器保存笔记时先 save(ctx, 路径, 列表) 再 exportMarkdown(书名, 同一个列表) / NotesSync.push：记下刚存的那本书的路径，
    // 导出时就能带上作者、章节名，推送时能按书找（阅读器那边不用改）。只认同一个列表对象。
    private static volatile Object lastList;
    private static volatile String lastPath;
    private static volatile Context lastCtx;

    /** 刚保存的是这个列表的话，返回它的书路径；否则 null。 */
    static String pathOf(List<Entry> list) { return list != null && list == lastList ? lastPath : null; }
    static Context ctxOf(List<Entry> list) { return list != null && list == lastList ? lastCtx : null; }

    /** 导出 Markdown 到 /sdcard/VeraDroid/notes/<书名>.md（USB、传书网页可直接读取）；内容由 NotesExport 统一生成。 */
    static File exportMarkdown(String bookTitle, List<Entry> list) {
        String title = (bookTitle == null || bookTitle.trim().isEmpty()) ? "未命名书籍" : bookTitle.trim();
        return NotesHub.autoMarkdown(ctxOf(list), pathOf(list), title, list);
    }

    /** 取 text 中包含 offset 的完整句子 [start, end)；去掉首尾空白。 */
    static int[] sentenceBounds(String text, int offset) {
        return ReaderHighlight.sentenceBounds(text, offset);
    }

    /** 取 text 中包含 offset 的完整段落 [start, end)；去掉首尾空白。 */
    static int[] paragraphBounds(String text, int offset) {
        return ReaderHighlight.paragraphBounds(text, offset);
    }
}
