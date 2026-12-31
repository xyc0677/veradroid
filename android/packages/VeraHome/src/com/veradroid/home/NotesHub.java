package com.veradroid.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Pattern;

/**
 * 笔记导入导出的设备端（批 F）：把 BookNotes 的笔记连同书名、作者、章节名交给 NotesExport 写文件；推送到用户自己填的目标（NotesPush）；
 * 导入 Kindle 的 My Clippings.txt 和 KOReader 的 .sdr（ClippingsImport / KoLua → NotesImport 找书、找位置、去重并进 BookNotes）。
 * 联网只在后台线程；失败只记下来，自动推送时同一个错误只提示一次。
 */
final class NotesHub {
    private NotesHub() { }

    private static final String TAG = "VeraNotes";
    static final String PREFS = "notes_targets";      // Memos / Joplin / 纸间书摘的地址和令牌：只在本机，不进设置备份（SettingsSync 只备份 home / reader）
    static final String SENT = "notes_sync";          // 发过哪些（和老 NotesSync 同一个文件，升级后不重发）
    static final String K_MEMOS_URL = "memos_url", K_MEMOS_TOKEN = "memos_token", K_JOPLIN_URL = "joplin_url", K_JOPLIN_TOKEN = "joplin_token",
        K_XMNOTE_IP = "xmnote_ip", K_AUTO = "auto_", K_FORMATS = "export_formats";
    static final String CLIPPINGS = Transfer.KINDLE + "/My Clippings.txt";

    static SharedPreferences p(Context c) { return Store.prefs(c, PREFS); }

    // ------------------------------------------------------------------ 位置

    /** /sdcard/VeraDroid/notes（传书网页 › 文件 › VeraDroid › notes 能下载；USB 也能拷） */
    static File outDir() {
        File[] dirs = { new File("/sdcard/VeraDroid/notes"), new File("/data/media/0/VeraDroid/notes") };
        for (File d : dirs) { if (!d.isDirectory()) d.mkdirs(); if (d.isDirectory() && d.canWrite()) return d; }
        return dirs[0];
    }

    // ------------------------------------------------------------------ 书 → 导出模型

    private static boolean plainText(String path) {
        String n = path.toLowerCase(Locale.US);
        return !(n.endsWith(".epub") || Mobi.isMobi(n) || n.endsWith(".pdf"));
    }

    /** 这本书的书名作者（书库里有就用书库的）、章节名（阅读器存下的目录缓存）。 */
    static NotesExport.Book book(Context c, String path, String title, List<BookNotes.Entry> list) { return book(c, path, title, list, false); }

    /** cheap：在界面线程上（阅读器保存笔记时）只读 EPUB 的目录缓存，不为 TXT 读整本正文。 */
    static NotesExport.Book book(Context c, String path, String title, List<BookNotes.Entry> list, boolean cheap) {
        String t = title, a = "";
        try {
            if (path != null) for (Lib.Book b : new ArrayList<Lib.Book>(Lib.all())) {
                if (!path.equals(b.path)) continue;
                if (t == null || t.length() == 0) t = b.title;
                a = b.metaAuthor != null && b.metaAuthor.length() > 0 ? b.metaAuthor : b.author == null ? "" : b.author;
                break;
            }
        } catch (Throwable ignored) { }
        if ((t == null || t.length() == 0) && path != null) t = stem(new File(path).getName());
        NotesExport.Book nb = new NotesExport.Book(t, a, path == null ? "" : new File(path).getName());
        List<Epub.TocItem> toc = path == null || (cheap && plainText(path)) ? null : toc(new File(path), !cheap);
        nb.noChapters = path != null && plainText(path) && (toc == null || toc.isEmpty());
        for (BookNotes.Entry e : list) {
            nb.items.add(new NotesExport.Item(e.chapter, tocTitle(toc, e.chapter, e.start), e.start, e.end, e.text, e.note, e.createdAt));
        }
        return nb;
    }

    static String stem(String n) { int d = n.lastIndexOf('.'); return d > 0 ? n.substring(0, d) : n; }

    private static String tocTitle(List<Epub.TocItem> toc, int ch, int off) {
        if (toc == null || ch < 0) return null;
        Epub.TocItem best = null;
        for (Epub.TocItem t : toc) {
            if (t.chapter < ch || t.chapter == ch && t.offset <= off) { if (best == null || t.chapter > best.chapter || t.chapter == best.chapter && t.offset >= best.offset) best = t; }
        }
        return best == null || best.title == null || best.title.trim().length() == 0 ? null : best.title.trim();
    }

    /**
     * 阅读器存下的目录：EPUB 用 readertoc 缓存；TXT 用“第X章”位置缓存（文件不大时读一遍正文拿标题）。
     * 没有缓存（书没在阅读器里打开过，比如刚导入的 Kindle 标注）时，parse = true 就把 EPUB / MOBI 解析一遍拿目录；都没有返回 null。
     */
    static List<Epub.TocItem> toc(File f, boolean parse) {
        try {
            String n = f.getName().toLowerCase(Locale.US);
            if (n.endsWith(".epub")) {
                Epub.Cached c = Epub.readCache(new File(Store.cache("readertoc"), Epub.cacheName(f)));
                if (c != null) return c.toc;
            }
            if (parse && (n.endsWith(".epub") || Mobi.isMobi(n)) && f.length() <= 64L * 1024 * 1024) {
                Epub.Book b = n.endsWith(".epub") ? Epub.load(f) : Mobi.load(f);
                return b.toc;
            }
            if (n.endsWith(".epub")) return null;
            if (plainText(f.getPath())) {
                File cf = new File(Store.cache("readertoc"), Epub.cacheName(f) + ".ch");
                if (!cf.isFile() || f.length() > 8L * 1024 * 1024) return null;
                String text = text(f);
                if (text == null) return null;
                List<int[]> heads = ReaderChapters.decode(new String(Dl.read(cf), "UTF-8"), text.length());
                if (heads == null) return null;
                Epub.Chapter ch = new Epub.Chapter();
                ch.title = f.getName();
                ch.text = text;
                return Epub.txtToc(ch, heads);
            }
        } catch (Throwable t) { Log.w(TAG, "toc " + f + ": " + t); }
        return null;
    }

    private static final Pattern P_TXT_BLANKS = Pattern.compile("\\n(?:[ \\t\\u3000]*\\n){2,}");

    /** 和阅读器一样把 TXT / HTML / MD / FB2 读成纯文字（位置才对得上）；太大返回 null。 */
    static String text(File f) throws Exception {
        long len = f.length();
        if (len > 24L * 1024 * 1024) return null;
        byte[] b = Dl.read(f);
        String txt = Epub.decodeText(b, b.length).replace("\r\n", "\n").replace('\r', '\n');
        txt = P_TXT_BLANKS.matcher(txt).replaceAll("\n\n");
        return Docs.convert(f.getName(), txt).replace(Epub.IMG, ' ').replace(Epub.INL, ' ');
    }

    /** 每章的正文（导入时找位置用）；PDF / 读不了返回 null。 */
    static List<String> chapters(File f) {
        try {
            String n = f.getName().toLowerCase(Locale.US);
            if (n.endsWith(".pdf") || n.endsWith(".kfx")) return null;
            List<String> out = new ArrayList<String>();
            if (n.endsWith(".epub") || Mobi.isMobi(n)) {
                Epub.Book b = n.endsWith(".epub") ? Epub.load(f) : Mobi.load(f);
                for (Epub.Chapter c : b.chapters) out.add(c.text == null ? "" : c.text);
                return out;
            }
            String t = text(f);
            if (t == null) return null;
            out.add(t);
            return out;
        } catch (Throwable t) {
            Log.w(TAG, "chapters " + f + ": " + t);
            return null;
        }
    }

    // ------------------------------------------------------------------ 导出

    /** 有笔记的书（书库里的）。后台线程调。 */
    static List<Lib.Book> booksWithNotes(Context c, List<Lib.Book> all) {
        List<Lib.Book> out = new ArrayList<Lib.Book>();
        for (Lib.Book b : all) if (BookNotes.has(c, b.path)) out.add(b);
        return out;
    }

    static List<String> formats(Context c) {
        String s = p(c).getString(K_FORMATS, NotesExport.MD + "," + NotesExport.HTML);
        List<String> out = new ArrayList<String>();
        for (String f : s.split(",")) for (String k : NotesExport.FILE_FORMATS) if (k.equals(f.trim())) out.add(k);
        if (out.isEmpty()) out.add(NotesExport.MD);
        return out;
    }

    static void setFormats(Context c, List<String> fmts) {
        StringBuilder b = new StringBuilder();
        for (String f : fmts) { if (b.length() > 0) b.append(','); b.append(f); }
        p(c).edit().putString(K_FORMATS, b.toString()).apply();
    }

    /**
     * 导出这些书：写到 notes/导出-日期时间/ 下（每种格式一个文件或文件夹），再打一个同名 zip。返回 {文件夹, zip}；失败抛异常。
     */
    static File[] export(Context c, List<Lib.Book> books, List<String> fmts) throws Exception {
        List<NotesExport.Book> nbs = new ArrayList<NotesExport.Book>();
        for (Lib.Book b : books) {
            List<BookNotes.Entry> l = BookNotes.load(c, b.path);
            if (!l.isEmpty()) nbs.add(book(c, b.path, b.title, l));
        }
        long now = System.currentTimeMillis();
        List<String[]> files = NotesExport.files(fmts, nbs, now, TimeZone.getDefault());
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date(now));
        File root = outDir();
        String name = books.size() == 1 ? NotesExport.safeName(nbs.isEmpty() ? "book" : nbs.get(0).shownTitle(), "book") + "-" + stamp : "导出-" + stamp;
        File dir = new File(root, name);
        for (String[] f : files) write(new File(dir, f[0]), f[1].getBytes("UTF-8"));
        File zip = new File(root, name + ".zip");
        write(zip, NotesExport.zip(files));
        return new File[] { dir, zip };
    }

    static void write(File f, byte[] data) throws Exception {
        File p = f.getParentFile();
        if (p != null && !p.isDirectory() && !p.mkdirs()) throw new java.io.IOException("建不了文件夹 " + p);
        File tmp = new File(f.getPath() + ".tmp");
        FileOutputStream o = new FileOutputStream(tmp);
        try { o.write(data); } finally { o.close(); }
        if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw new java.io.IOException("写不了 " + f); }
    }

    /** 阅读器每次保存笔记时那份自动 Markdown（/sdcard/VeraDroid/notes/<书名>.md），见 BookNotes.exportMarkdown。 */
    static File autoMarkdown(Context c, String path, String title, List<BookNotes.Entry> list) {
        NotesExport.Book nb = c != null ? book(c, path, title, list, true) : new NotesExport.Book(title, "", "");
        if (c == null) for (BookNotes.Entry e : list) nb.items.add(new NotesExport.Item(e.chapter, null, e.start, e.end, e.text, e.note, e.createdAt));
        if (nb.title.length() == 0) nb.title = title == null ? "" : title;
        String md = NotesExport.markdown(nb, System.currentTimeMillis(), TimeZone.getDefault());
        File f = new File(outDir(), NotesExport.safeName(nb.shownTitle(), "book") + ".md");
        try { write(f, md.getBytes("UTF-8")); return f; } catch (Throwable t) { Log.w(TAG, "md: " + t); return null; }
    }

    // ------------------------------------------------------------------ 推送

    private static NotesPush.Sent sent(Context c) {
        final SharedPreferences s = c.getSharedPreferences(SENT, Context.MODE_PRIVATE);
        return new NotesPush.Sent() {
            @Override public boolean has(String k) { return s.getBoolean(k, false) || s.contains("s:" + k); }
            @Override public void put(String k, String v) { if ("1".equals(v)) s.edit().putBoolean(k, true).apply(); else s.edit().putString("s:" + k, v).apply(); }
            @Override public String get(String k) { return s.getString("s:" + k, null); }
        };
    }

    static boolean configured(Context c, String t) {
        SharedPreferences h = Store.prefs(c, "home"), q = p(c);
        if (NotesPush.FLOMO.equals(t)) return h.getString(NotesSync.FLOMO_KEY, "").trim().length() > 0;
        if (NotesPush.READWISE.equals(t)) return h.getString(NotesSync.READWISE_KEY, "").trim().length() > 0;
        if (NotesPush.MEMOS.equals(t)) return q.getString(K_MEMOS_URL, "").length() > 0 && q.getString(K_MEMOS_TOKEN, "").length() > 0;
        if (NotesPush.JOPLIN.equals(t)) return q.getString(K_JOPLIN_URL, "").length() > 0 && q.getString(K_JOPLIN_TOKEN, "").length() > 0;
        if (NotesPush.XMNOTE.equals(t)) return q.getString(K_XMNOTE_IP, "").length() > 0;
        return false;
    }

    /** 保存笔记时自动发：flomo / Readwise 一直是自动的；Memos 默认自动；Joplin 默认不自动（电脑不一定开着）；纸间书摘只手动（要手机上先打开局域网导入）。 */
    static boolean auto(Context c, String t) {
        if (NotesPush.FLOMO.equals(t) || NotesPush.READWISE.equals(t)) return true;
        if (NotesPush.XMNOTE.equals(t)) return false;
        return p(c).getBoolean(K_AUTO + t, NotesPush.MEMOS.equals(t));
    }

    static boolean anyAuto(Context c) {
        for (String t : NotesPush.TARGETS) if (configured(c, t) && auto(c, t)) return true;
        return false;
    }

    /** 发一本书到一个目标。返回 null = 成功。后台线程调。 */
    static String pushOne(Context c, String target, NotesExport.Book b, List<String> ids) {
        SharedPreferences h = Store.prefs(c, "home"), q = p(c);
        NotesPush.Sent s = sent(c);
        if (NotesPush.FLOMO.equals(target)) {
            String u = h.getString(NotesSync.FLOMO_KEY, "").trim();
            String bad = NotesPush.flomoCheck(u);
            return bad != null ? bad : NotesPush.flomo(u, b, ids, s);
        }
        if (NotesPush.READWISE.equals(target)) return NotesPush.readwise(h.getString(NotesSync.READWISE_KEY, ""), b, ids, s);
        if (NotesPush.MEMOS.equals(target)) return NotesPush.memos(q.getString(K_MEMOS_URL, ""), q.getString(K_MEMOS_TOKEN, ""), b, ids, s);
        if (NotesPush.JOPLIN.equals(target)) return NotesPush.joplin(q.getString(K_JOPLIN_URL, ""), q.getString(K_JOPLIN_TOKEN, ""), b, s, TimeZone.getDefault());
        if (NotesPush.XMNOTE.equals(target)) return NotesPush.xmnote(q.getString(K_XMNOTE_IP, ""), b, s);
        return "?";
    }

    private static List<String> ids(List<BookNotes.Entry> l) {
        List<String> out = new ArrayList<String>();
        for (BookNotes.Entry e : l) out.add(e.id);
        return out;
    }

    /** 阅读器保存笔记以后（NotesSync.push 转过来）：后台发到所有开了自动的目标；同一个错误只提示一次。 */
    static void autoPush(Context ctx, final String path, final String title, List<BookNotes.Entry> entries) {
        if (entries == null || entries.isEmpty() || !anyAuto(ctx)) return;
        final Context app = ctx.getApplicationContext();
        final List<BookNotes.Entry> copy = new ArrayList<BookNotes.Entry>(entries);
        new Thread(new Runnable() { @Override public void run() {
            try {
                NotesExport.Book b = book(app, path, title, copy);
                if (title != null && title.length() > 0) b.title = title;   // 签名按阅读器给的书名算（和老 NotesSync 一样）
                for (String t : NotesPush.TARGETS) {
                    if (!configured(app, t) || !auto(app, t)) continue;
                    String err;
                    try { err = pushOne(app, t, b, ids(copy)); } catch (Throwable x) { err = String.valueOf(x); }
                    report(app, t, err, true);
                }
            } catch (Throwable t) { Log.w(TAG, "auto push: " + t); }
        } }, "notes-push").start();
    }

    /** 手动“推送全部书”：返回每个目标的结果文字。后台线程调。 */
    static String pushAll(Context c, String target, List<Lib.Book> books) {
        int ok = 0;
        String err = null;
        for (Lib.Book lb : books) {
            List<BookNotes.Entry> l = BookNotes.load(c, lb.path);
            if (l.isEmpty()) continue;
            NotesExport.Book b = book(c, lb.path, lb.title, l);
            String e;
            try { e = pushOne(c, target, b, ids(l)); } catch (Throwable x) { e = String.valueOf(x); }
            if (e == null) ok++; else { err = e; break; }
        }
        report(c, target, err, false);
        return err == null ? L.f("{0}：发了 {1} 本书", NotesPush.label(target), ok) : NotesPush.label(target) + "：" + err;
    }

    /** 记下最近一次结果；自动推送失败时同一个原因只弹一次提示（不刷屏）。 */
    static void report(final Context c, final String target, final String err, boolean auto) {
        SharedPreferences s = c.getSharedPreferences(SENT, Context.MODE_PRIVATE);
        String key = "err:" + target, prev = s.getString(key, "");
        if (err == null) { if (prev.length() > 0) s.edit().remove(key).apply(); return; }
        Log.w(TAG, target + ": " + err);
        s.edit().putString(key, err).putLong("errat:" + target, System.currentTimeMillis()).apply();
        if (auto && !err.equals(prev)) {
            new Handler(Looper.getMainLooper()).post(new Runnable() { @Override public void run() {
                VeraToast.show(c, L.f("笔记没发到 {0}：{1}", NotesPush.label(target), err));
            } });
        }
    }

    static String lastError(Context c, String target) {
        return c.getSharedPreferences(SENT, Context.MODE_PRIVATE).getString("err:" + target, "");
    }

    // ------------------------------------------------------------------ 导入

    private static List<NotesImport.Cand> cands(List<Lib.Book> all) {
        List<NotesImport.Cand> out = new ArrayList<NotesImport.Cand>();
        for (Lib.Book b : all) {
            if (b.path.toLowerCase(Locale.US).endsWith(".kfx")) continue;
            out.add(new NotesImport.Cand(b.path, b.metaAuthor != null && b.metaAuthor.length() > 0 ? b.metaAuthor : b.author, b.title, b.metaTitle, b.fileTitle()));
        }
        return out;
    }

    static final class Summary {
        int books, added, noted, dup, unplaced, unmatched, bookmarks;
        final List<String> missing = new ArrayList<String>();
        String text() {
            StringBuilder b = new StringBuilder();
            b.append(L.f("{0} 本书：新加 {1} 条，补上笔记 {2} 条，已有的 {3} 条没重复加。", books, added, noted, dup));
            if (unplaced > 0) b.append('\n').append(L.f("{0} 条在书里没找到对应的文字，放在笔记列表里，但书页上不会画线。", unplaced));
            if (unmatched > 0) {
                b.append('\n').append(L.f("{0} 本书在书库里没找到：", unmatched));
                for (int i = 0; i < Math.min(5, missing.size()); i++) b.append("\n· ").append(missing.get(i));
                if (missing.size() > 5) b.append("\n…");
            }
            return b.toString();
        }
    }

    /** 一本书要并进来的划线：找位置、去重、存。 */
    private static void mergeInto(Context c, Lib.Book book, List<NotesImport.Hl> in, Summary sum) {
        List<String> chs = chapters(book.file);
        for (NotesImport.Hl h : in) {
            int[] at = h.text.length() == 0 ? null : NotesImport.locate(chs, h.text, h.chapter);
            if (at != null) { h.chapter = at[0]; h.start = at[1]; h.end = at[2]; }
            else { h.chapter = -1; h.start = 0; h.end = Math.max(1, h.text.length()); }
            if (h.text.length() == 0) { h.text = h.note; h.note = ""; }   // 只有笔记（书签上的、挂不上划线的）：笔记当原文显示，不再重复一遍
        }
        List<BookNotes.Entry> have = BookNotes.load(c, book.path);
        List<NotesImport.Hl> hs = new ArrayList<NotesImport.Hl>();
        for (BookNotes.Entry e : have) hs.add(new NotesImport.Hl(e.id, e.chapter, e.start, e.end, e.text, e.note, e.createdAt));
        int before = hs.size();
        NotesImport.Result r = NotesImport.merge(hs, in);
        sum.added += r.added; sum.noted += r.noted; sum.dup += r.dup; sum.unplaced += r.unplaced;
        if (r.added == 0 && r.noted == 0) return;
        List<BookNotes.Entry> out = new ArrayList<BookNotes.Entry>();
        for (int i = 0; i < hs.size(); i++) {
            NotesImport.Hl h = hs.get(i);
            if (i < before) { BookNotes.Entry e = have.get(i); e.note = h.note; out.add(e); }
            else out.add(new BookNotes.Entry(h.id, h.chapter, h.start, h.end, h.text, h.note, h.time > 0 ? h.time : System.currentTimeMillis()));
        }
        BookNotes.save(c, book.path, out);
        Journal.setNotes(c, book.path, book.title, "", out.size());
    }

    /** Kindle 原生阅读器的 documents/My Clippings.txt → 对应的书。后台线程调。all：书库快照。 */
    static Summary importClippings(Context c, File file, List<Lib.Book> all) throws Exception {
        if (!file.isFile()) throw new java.io.FileNotFoundException(file.getPath());
        byte[] raw = Dl.read(file);
        String s = Epub.decodeText(raw, raw.length);
        List<ClippingsImport.Clip> clips = ClippingsImport.parse(s, TimeZone.getDefault());
        Summary sum = new Summary();
        for (ClippingsImport.Clip k : clips) if (k.kind == ClippingsImport.BOOKMARK) sum.bookmarks++;
        List<NotesImport.Cand> cands = cands(all);
        for (ClippingsImport.Book kb : ClippingsImport.books(clips)) {
            String path = NotesImport.match(kb.title, kb.author, cands);
            Lib.Book book = path == null ? null : find(all, path);
            if (book == null) { sum.unmatched++; sum.missing.add(kb.title); continue; }
            sum.books++;
            List<NotesImport.Hl> in = new ArrayList<NotesImport.Hl>();
            for (ClippingsImport.Clip k : kb.clips) {
                NotesImport.Hl h = new NotesImport.Hl();
                h.text = k.kind == ClippingsImport.NOTE ? "" : k.text;
                h.note = k.kind == ClippingsImport.NOTE ? k.text : k.note;
                h.time = k.time;
                h.id = NotesImport.id("kindle", h);
                in.add(h);
            }
            mergeInto(c, book, in, sum);
        }
        return sum;
    }

    private static Lib.Book find(List<Lib.Book> all, String path) { for (Lib.Book b : all) if (b.path.equals(path)) return b; return null; }

    /** KOReader 的书设置：书旁边的 <书名>.sdr/metadata.<扩展名>.lua（KOReader 默认放在书旁边）。 */
    static File koMeta(File book) {
        String n = book.getName();
        File sdr = new File(book.getParentFile(), stem(n) + ".sdr");
        if (!sdr.isDirectory()) return null;
        int d = n.lastIndexOf('.');
        File f = new File(sdr, "metadata." + (d > 0 ? n.substring(d + 1).toLowerCase(Locale.US) : "") + ".lua");
        if (f.isFile()) return f;
        File[] l = sdr.listFiles();
        if (l != null) for (File x : l) if (x.getName().startsWith("metadata.") && x.getName().endsWith(".lua") && !x.getName().endsWith(".old")) return x;
        return null;
    }

    /** 书库里每本书旁边有 KOReader 的 .sdr 就把里面的划线 / 笔记导进来。后台线程调。 */
    static Summary importKoreader(Context c, List<Lib.Book> all) {
        Summary sum = new Summary();
        for (Lib.Book book : all) {
            File meta = koMeta(book.file);
            if (meta == null || meta.length() > 16L * 1024 * 1024) continue;
            Object root;
            try { root = KoLua.parse(new String(Dl.read(meta), "UTF-8")); } catch (Throwable t) { root = null; }
            if (root == null) { Log.w(TAG, "ko lua unreadable: " + meta); continue; }
            List<KoLua.Ann> anns = KoLua.annotations(root, TimeZone.getDefault());
            if (anns.isEmpty()) continue;
            sum.books++;
            List<NotesImport.Hl> in = new ArrayList<NotesImport.Hl>();
            for (KoLua.Ann a : anns) {
                NotesImport.Hl h = new NotesImport.Hl();
                h.text = a.text; h.note = a.note; h.time = a.time;
                h.chapter = a.fragment;   // 先当提示：EPUB 书脊第几个文件
                h.id = NotesImport.id("ko", h);
                in.add(h);
            }
            mergeInto(c, book, in, sum);
        }
        return sum;
    }

    static boolean hasKoreaderData(List<Lib.Book> all) {
        for (Lib.Book b : all) if (koMeta(b.file) != null) return true;
        return false;
    }
}
