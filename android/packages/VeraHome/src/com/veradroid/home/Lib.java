// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 书库的数据：进程里只有一份，书库页用它。主页上不再有书，所以第一次打开书库（或主页闲下来预先搭书库）时才读索引。
 *
 * 为什么不放在页面里：页面切换必须一帧画完，不能先画空页、几百毫秒后再把书和封面补上（墨水屏上就是刷两次）。
 * 所以书单、书名、作者都存一份索引（偏好文件 libidx），进程一起来就同步读进来；扫目录（/mnt/us 是 FUSE，会卡）
 * 永远在后台做，扫完和手里的一样就什么都不动。封面只在内存里留最近用到的几十张，磁盘上有缩好的 PNG，
 * 翻到新一页时同步解码（每张几毫秒），没生成过的才后台生成、生成完合并成一次重画。
 *
 * 除了标明“后台”的方法，其余都只在主线程调用。
 */
final class Lib {
    private Lib() { }

    static final int SORT_RECENT = 0, SORT_TITLE = 1, SORT_AUTHOR = 2, SORT_ADDED = 3;
    static final int FILTER_ALL = 0, FILTER_READING = 1, FILTER_UNREAD = 2, FILTER_DONE = 3;

    /** 存进索引的字段在 LibEntry 里（纯 Java，索引读写能在电脑上测）。 */
    static final class Book extends LibEntry {
        final File file;
        int percent;          // 0..100
        boolean done;         // 用户标为已读
        long lastRead;        // 上次打开的时间；0 = 没打开过
        boolean hideRecent;   // 用户从“最近阅读”中移除（保留文件）；重新打开后恢复
        /** 一摞（书架上叠起来的系列）：vols 是按卷号排好的各卷；不是一摞时为 null。seriesKey 给一摞和它的各卷用。 */
        List<Book> vols;
        String seriesKey;
        int volsDone;
        Book(String p) { super(p); file = new File(p); }
        String ext() { return vols != null && !vols.isEmpty() ? vols.get(0).ext() : Lib.ext(file.getName()); }   // 一摞：第一卷的格式
        /** 排“最近”用：读过的按上次打开，没读过的按放进来的时间。 */
        long recent() { return Math.max(lastRead, mtime); }
        boolean isStack() { return vols != null; }
        boolean builtin() {
            String n = path.toLowerCase(Locale.US);
            return n.endsWith(".txt") || n.endsWith(".epub") || n.endsWith(".pdf") || Mobi.isMobi(n) || Docs.isDoc(n) || ComicBook.isComic(n);
        }
    }

    interface Listener { void onLibraryChanged(boolean listChanged); }

    private static final List<Book> books = new ArrayList<Book>();
    private static final Map<String, Book> known = new HashMap<String, Book>();
    private static final List<Listener> listeners = new ArrayList<Listener>();
    private static final ExecutorService worker = Ui.lowExecutor("lib");
    /** 书库的后台线程顺带做一点很小的写盘（Perf 的耗时记录）：不为它另起线程，主线程不写盘。 */
    static void later(Runnable r) { try { worker.execute(r); } catch (Throwable ignored) { } }
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static boolean loaded, scanning, rescanPending;
    private static long scannedAt;
    private static int version;

    static void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    static void removeListener(Listener l) { listeners.remove(l); }
    static int version() { return version; }
    static void bump() { version++; }
    static List<Book> all() { return books; }
    static boolean isEmpty() { return books.isEmpty(); }

    private static void changed(boolean list) {
        version++;
        for (Listener l : new ArrayList<Listener>(listeners)) l.onLibraryChanged(list);
    }

    // ------------------------------------------------------------------ index + progress

    /** 进程起来后第一次用：从索引里同步读出书单（不碰 FUSE），再读一遍进度。 */
    static void load(Context c) {
        if (loaded) return;
        loaded = true;
        loadPrefs(c);   // 先知道“显示书名”开关，索引里读出来的书马上按它显示
        try {
            SharedPreferences idx = Store.prefs(c, "libidx");
            // 老版本没有 FB2 / DOCX 的封面，生成过一次就记成“没有封面”：升级后这两种重新取一次（__cover2 由 saveIndex 写上）
            boolean retryCovers = !idx.getBoolean(COVER_GEN, false);
            for (Map.Entry<String, ?> e : idx.getAll().entrySet()) {
                String k = e.getKey();
                if (!k.startsWith("/") || !(e.getValue() instanceof String)) continue;
                if (hideSys && LibRules.systemFile(k)) continue;   // #425：以前收进来的剪报 / 用户指南，升级后第一屏就不再出现
                if (LibRules.excludedHtml(k)) continue;            // R66 / #472：Download/Downloads 目录下的网页不进书库
                Book b = new Book(k);
                // 一行的格式和新旧版本互读见 LibRules.encode（只往尾部追加字段）
                if (!LibRules.decode(b, (String) e.getValue(), retryCovers)) continue;
                applyTitle(b);
                books.add(b);
                known.put(k, b);
            }
        } catch (Throwable ignored) { }
        loadSeriesPrefs(c);
        loadHidden(c);
        snapMeta();
        refreshProgress(c);
    }

    /** 给别的线程（传书网页的文件列表）看的书名缓存：路径 → {书名, 作者, 大小, 时间}，只放显示的是书名的书。整个换，不改里面。 */
    private static volatile Map<String, String[]> metaSnap = new HashMap<String, String[]>();

    private static void snapMeta() {
        Map<String, String[]> m = new HashMap<String, String[]>();
        if (showMeta) for (Book b : books) {
            if (b.metaTitle == null || b.metaTitle.length() == 0) continue;
            m.put(b.path, new String[] { b.metaTitle, b.metaAuthor == null ? "" : b.metaAuthor, String.valueOf(b.size), String.valueOf(b.mtime) });
        }
        metaSnap = m;
    }

    /** 任意线程：这本书的书名和作者（缓存里有、文件没变、开关开着才有），否则 null。 */
    static String[] metaFor(String path, long size, long mtime) {
        String[] m = metaSnap.get(path);
        if (m == null || !String.valueOf(size).equals(m[2]) || !String.valueOf(mtime).equals(m[3])) return null;
        return new String[] { m[0], m[1] };
    }

    /** 索引里的“没有封面”是按哪一版的封面来源记的（见 load）。 */
    private static final String COVER_GEN = "__cover2";

    private static void saveIndex(Context c) {
        snapMeta();
        try {
            SharedPreferences.Editor e = Store.prefs(c, "libidx").edit().clear().putBoolean("__migrated", true).putBoolean(COVER_GEN, true);
            for (Book b : books) e.putString(b.path, LibRules.encode(b));
            e.apply();
        } catch (Throwable ignored) { }
    }

    /** 重新读阅读进度（阅读器写在 reader 偏好里）。返回有没有变。 */
    static boolean refreshProgress(Context c) {
        boolean ch = false;
        try {
            SharedPreferences p = Store.prefs(c, "reader");
            for (Book b : books) {
                int at = p.getInt("p:" + b.path, 0), total = p.getInt("t:" + b.path, 0);
                boolean done = p.getBoolean("d:" + b.path, false);
                int pct = done ? 100 : total > 0 ? Math.min(100, (at + 1) * 100 / total) : 0;
                boolean hr = p.getBoolean("hr:" + b.path, false);
                long r = hr ? 0 : p.getLong("r:" + b.path, total > 0 ? 1 : 0);   // 旧版本读过的书没有时间，只知道读过
                if (pct != b.percent || done != b.done || r != b.lastRead || hr != b.hideRecent) ch = true;
                b.percent = pct; b.done = done; b.lastRead = r; b.hideRecent = hr;
            }
        } catch (Throwable ignored) { }
        if (ch) version++;
        return ch;
    }

    private static final String[] PROGRESS_PFX = { "p:", "t:", "c:", "o:", "e:", "ch:", "st:", "fl:" };

    static void markDone(Context c, Book b, boolean done) {
        SharedPreferences p = Store.prefs(c, "reader");
        SharedPreferences.Editor e = p.edit().putBoolean("d:" + b.path, done);
        if (!done) {
            int at = p.getInt("p:" + b.path, 0), total = p.getInt("t:" + b.path, 0);
            if (total > 0 && (at + 1) * 100 / total >= 100) {
                for (String pfx : PROGRESS_PFX) e.remove(pfx + b.path);
            }
        }
        e.apply();
        b.done = done;
        // 阅读档案：标为已读 = 读完了（第一次发读书票）；取消已读只去掉读完日，票留着
        try {
            if (done) { if (Journal.finish(c, b.path, b.title, b.author, "") > 0) Journal.check(c.getApplicationContext()); }
            else Journal.unfinish(c, b.path, b.title, b.author);
        } catch (Throwable ignored) { }
        if (done) b.percent = 100; else refreshProgress(c);
        changed(true);
    }

    static void touch(Context c, Book b) {
        b.lastRead = System.currentTimeMillis();
        b.hideRecent = false;
        Store.prefs(c, "reader").edit().putLong("r:" + b.path, b.lastRead).remove("hr:" + b.path).apply();
        version++;
    }

    /** 这次没打开成（没权限、文件坏了）：撤掉刚才 touch 记的“读过”，不让它占着首页的“继续阅读”。书还在书库里。 */
    static void openFailed(Context c, String path) {
        if (c == null || path == null || path.length() == 0) return;
        Store.prefs(c, "reader").edit().remove("r:" + path).apply();
        Book b = known.get(path);
        if (b != null) b.lastRead = 0;
        changed(true);
    }

    /** 仅从“最近阅读”移除（不删磁盘文件，保留进度；再次打开时自动回到最近列表）。 */
    static void removeFromRecent(Context c, String path) {
        if (c == null || path == null || path.length() == 0) return;
        Store.prefs(c, "reader").edit().remove("r:" + path).putBoolean("hr:" + path, true).apply();
        Book b = known.get(path);
        if (b != null) {
            b.lastRead = 0;
            b.hideRecent = true;
        }
        changed(true);
    }

    /** 仅移除阅读记录（清除进度/书签/最近记录，保留磁盘文件）。 */
    static void clearHistory(Context c, String path) {
        if (c == null || path == null || path.length() == 0) return;
        purgeReaderState(c, path);
        Store.prefs(c, "reader").edit().putBoolean("hr:" + path, true).apply();
        Book b = known.get(path);
        if (b != null) {
            b.percent = 0;
            b.done = false;
            b.lastRead = 0;
            b.hideRecent = true;
            if (!inLibraryDirs(b.file)) {
                books.remove(b);
                known.remove(path);
                covers.remove(path);
                saveIndex(c);
            }
        }
        changed(true);
    }

    /** 内部存储根目录里 books / BOOKS 这类文件夹（LibRules.altBookDirs）；每次扫书库时更新。 */
    private static volatile List<String> altBooks = new ArrayList<String>();
    private static List<String> altBookDirs() {
        List<String> l;
        try { l = LibRules.altBookDirs("/data/media/0", new File("/data/media/0").list()); } catch (Throwable t) { l = new ArrayList<String>(); }
        altBooks = l;
        return l;
    }

    private static boolean inLibraryDirs(File f) {
        if (f == null) return false;
        File parent = f.getParentFile();
        if (parent == null) return false;
        String p = parent.getAbsolutePath();
        List<String> roots = new ArrayList<String>(java.util.Arrays.asList(Transfer.BOOKS, "/data/media/0/Download", "/data/media/0/KindleBooks", Transfer.KINDLE));
        roots.addAll(altBooks);
        for (String root : roots) {
            if (p.equals(root)) return true;
            if (p.startsWith(root + "/") && p.substring(root.length() + 1).split("/").length < SCAN_DEPTH) return true;   // 子文件夹（扫描同样深）
        }
        return false;
    }

    // ------------------------------------------------------------------ scan (background)

    /** 后台重新扫一遍书的目录；和手里的一样就不通知任何人。minAgeMs：离上次扫描不到这么久就不扫。任意线程可调。 */
    static void scan(Context c, final long minAgeMs) {
        if (c == null) return;
        loadPrefs(c);
        final Context app = c.getApplicationContext();
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(new Runnable() {
                @Override public void run() { scanOnMain(app, minAgeMs); }
            });
            return;
        }
        scanOnMain(app, minAgeMs);
    }

    /** 书库目录里的文件，往下最多 SCAN_DEPTH 层。跳过隐藏目录、KOReader 的 .sdr、词典和系统目录。 */
    static final int SCAN_DEPTH = 3;
    private static void walk(File dir, int depth, List<File> out, int[] budget) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (budget[0] <= 0) return;
            String n = f.getName();
            if (f.isDirectory()) {
                if (depth + 1 >= SCAN_DEPTH || n.startsWith(".") || n.endsWith(".sdr") || n.equalsIgnoreCase("dictionaries")
                    || n.equals("Android") || n.equals("LOST.DIR") || n.equalsIgnoreCase("fonts")) continue;
                walk(f, depth + 1, out, budget);
            } else if (isBook(n) && !(hideSys && LibRules.systemFile(f.getPath())) && !LibRules.excludedHtml(f.getPath())) { out.add(f); budget[0]--; }
        }
    }

    private static void scanOnMain(final Context app, long minAgeMs) {
        load(app);
        if (scanning) {
            if (minAgeMs == 0) rescanPending = true;
            return;
        }
        if (minAgeMs > 0 && System.currentTimeMillis() - scannedAt < minAgeMs) return;
        scanning = true;
        boolean submitted = false;
        try {
            final Map<String, Book> snapshot = new HashMap<String, Book>(known);
            worker.execute(new Runnable() {
                @Override public void run() {
                    final List<Book> found = new ArrayList<Book>();
                    final List<Object[]> updates = new ArrayList<Object[]>();   // 旧书文件变了：{book, mtime, size, info}
                    final boolean[] differs = { false };
                    final int[] inline = { 0 };
                    final long inlineUntil = System.currentTimeMillis() + 800;
                    try {
                        final java.util.HashSet<String> seen = new java.util.HashSet<String>();
                        List<File> dirList = new ArrayList<File>(java.util.Arrays.asList(new File(Transfer.BOOKS), new File("/data/media/0/Download"),
                                        new File("/data/media/0/KindleBooks"),
                                        new File(Transfer.KINDLE), new File(Transfer.KINDLE + "/Downloads")));
                        for (String alt : altBookDirs()) dirList.add(new File(alt));   // #700：books / BOOKS 也是书库文件夹
                        File[] dirs = dirList.toArray(new File[0]);
                        List<File[]> lists = new ArrayList<File[]>();
                        // 子文件夹也扫（最多 3 层、5000 个文件）：按作者 / 系列放进文件夹的书以前进不了书库
                        int[] budget = { 5000 };
                        for (File dir : dirs) { List<File> acc = new ArrayList<File>(); walk(dir, 0, acc, budget); lists.add(acc.toArray(new File[0])); }
                        lists.add(history(app));   // 在“文件”里从别的文件夹打开读过的书也算书库里的书（不然“最近阅读”永远没有它）
                        for (File[] fs : lists) {
                            if (fs == null) continue;
                            for (File f : fs) {
                                if (!isBook(f.getName()) || !f.isFile()) continue;
                                if (hideSys && LibRules.systemFile(f.getAbsolutePath())) continue;   // #425：剪报、用户指南、.sdr 里的、日志（“文件”里点开读过的也不收）
                                if (LibRules.excludedHtml(f.getAbsolutePath())) continue;            // R66 / #472：Download/Downloads 里的网页杂项不进书库
                                String key = f.getAbsolutePath();
                                if (!seen.add(key)) continue;
                                long mt = f.lastModified(), sz = f.length();
                                Book b = snapshot.get(key);
                                if (b == null) {
                                    b = new Book(key);
                                    b.mtime = mt; b.size = sz;
                                    // 新书：少的时候顺手读掉书名（和书一起出来，只刷一次）；一下来很多本时先用文件名，后台分批读（pumpMeta）
                                    if (inline[0] < INLINE_META && System.currentTimeMillis() < inlineUntil) { inline[0]++; parseMeta(b); }
                                    differs[0] = true;
                                } else if (b.mtime != mt || b.size != sz) {
                                    String[] got = null;
                                    if (inline[0] < INLINE_META && System.currentTimeMillis() < inlineUntil) { inline[0]++; got = readMeta(f); }
                                    updates.add(new Object[] { b, mt, sz, got });
                                    differs[0] = true;
                                }
                                found.add(b);
                            }
                        }
                        if (found.size() != snapshot.size()) differs[0] = true;
                    } catch (Throwable t) {
                        android.util.Log.w("VeraHome", "lib scan: " + t);
                        differs[0] = false;
                    } finally {
                        ui.post(new Runnable() {
                            @Override public void run() {
                                try {
                                    scannedAt = System.currentTimeMillis();
                                    if (differs[0]) {
                                        for (Object[] u : updates) {
                                            Book b = (Book) u[0];
                                            b.mtime = (Long) u[1]; b.size = (Long) u[2];
                                            String[] got = (String[]) u[3];
                                            if (got != null) { b.metaTitle = got[0]; b.metaAuthor = got[1]; b.metaDone = true; b.series = got[2]; b.seriesIdx = got[3]; b.seriesDone = true; }
                                            else { b.metaDone = false; b.seriesDone = false; }   // 文件换了：后台重新读
                                            applyTitle(b);
                                            b.noCover = false;
                                            covers.remove(b.path);
                                        }
                                        books.clear(); books.addAll(found);
                                        known.clear();
                                        for (Book b : found) known.put(b.path, b);
                                        for (String k : new ArrayList<String>(covers.keys())) if (!known.containsKey(k)) covers.remove(k);
                                        refreshProgress(app);
                                        saveIndex(app);
                                        changed(true);
                                    }
                                    pumpMeta(app);
                                } catch (Throwable t) {
                                    android.util.Log.w("VeraHome", "lib scan apply: " + t);
                                } finally {
                                    scanning = false;
                                    if (rescanPending) {
                                        rescanPending = false;
                                        scanOnMain(app, 0);
                                    }
                                }
                            }
                        });
                    }
                }
            });
            submitted = true;
        } catch (Throwable t) {
            android.util.Log.w("VeraHome", "lib scan submit: " + t);
        } finally {
            if (!submitted) {
                scanning = false;
                rescanPending = false;
            }
        }
    }

    /** 阅读器读过（有上次阅读时间）、还在的书，不管在哪个文件夹。后台线程调。 */
    private static File[] history(Context c) {
        List<File> out = new ArrayList<File>();
        try {
            for (String k : Store.prefs(c, "reader").getAll().keySet()) {
                if (!k.startsWith("r:/")) continue;
                File f = new File(k.substring(2));
                if (isBook(f.getName()) && !LibRules.excludedHtml(f.getAbsolutePath()) && f.isFile()) out.add(f);
            }
        } catch (Throwable t) { android.util.Log.w("VeraHome", "lib history: " + t); }
        return out.toArray(new File[0]);
    }

    /** 打开了一本书库里还没有的书（“文件”里别的文件夹）：马上加进书库，回到主页“最近阅读”里就有它（不等下一次扫描）。 */
    static void adopt(Context c, Book b) {
        if (!loaded || known.containsKey(b.path) || !isBook(b.file.getName()) || (hideSys && LibRules.systemFile(b.path))) return;
        if (LibRules.excludedHtml(b.path)) return;
        try {
            b.mtime = b.file.lastModified(); b.size = b.file.length();
            parseMeta(b);
        } catch (Throwable ignored) { }
        books.add(b);
        known.put(b.path, b);
        if (scanning) rescanPending = true;
        saveIndex(c);
        version++;   // 不通知页面（正要打开阅读器，主页这时别重画）；回到主页时按签名重搭
    }

    // ------------------------------------------------------------------ R24 书名智能识别

    /** 索引里第 7 个字段：元数据按这一版规则读过了（见 LibRules.META_VER）。 */
    static final String META_VER = LibRules.META_VER;
    /** 一次扫描里顺手读书名的最多本数（再多就后台分批）；后台每批最多几本、每批最多多久。 */
    static final int INLINE_META = 8, BATCH_META = 16;
    static final long BATCH_MS = 1500;
    /** 设置“书库显示书名（而不是文件名）”，默认开。 */
    static final String META_TITLE_KEY = "lib_meta_title";
    static boolean showMeta = true;

    /** 书库里显示的书名：开关开着、书里有能用的书名就用它，否则文件名。 */
    static void applyTitle(Book b) {
        b.title = showMeta && b.metaTitle != null && b.metaTitle.length() > 0 ? b.metaTitle : b.fileTitle();
        b.author = b.metaAuthor == null ? "" : b.metaAuthor;
    }

    /**
     * 读一本书的书名、作者（判断过能不能用）和 R39 的系列名、卷号：{书名, 作者, 系列, 卷号}，没有的是空串。
     * 后台线程调（只读文件头部；CBZ 只读目录和 ComicInfo.xml）。
     */
    static String[] readMeta(File f) {
        try {
            String n = f.getName();
            if (BookMeta.supported(n)) {
                BookMeta.Meta m = BookMeta.read(f);
                return new String[] { BookMeta.title(m, n), BookMeta.author(m, n), m.series, m.seriesIndex };
            }
            if (n.toLowerCase(Locale.US).endsWith(".cbz")) {   // R39：漫画只取 ComicInfo 的 Series / Number，书名照旧用文件名
                String[] s = ComicBook.series(f);
                return new String[] { "", "", s[0], s[1] };
            }
        } catch (Throwable ignored) { }
        return new String[] { "", "", "", "" };   // TXT 等：不读
    }

    /** 可能带系列元数据的格式（EPUB / FB2 / FB2.ZIP / CBZ）：老索引升级时只有这些要在后台重读一遍。 */
    static boolean seriesCapable(String name) {
        String n = name.toLowerCase(Locale.US);
        return n.endsWith(".epub") || n.endsWith(".fb2") || n.endsWith(".fb2.zip") || n.endsWith(".cbz");
    }

    /** 当场读（扫描线程里、或打开一本书库里没有的书时）并应用。 */
    private static void parseMeta(Book b) {
        String[] m = readMeta(b.file);
        b.metaTitle = m[0]; b.metaAuthor = m[1]; b.metaDone = true;
        b.series = m[2]; b.seriesIdx = m[3]; b.seriesDone = true;
        applyTitle(b);
    }

    private static boolean metaPumping, seriesDirty;

    /**
     * 后台把还没按新规则读过书名的书分批读掉：每批最多 BATCH_META 本 / BATCH_MS 毫秒，读完一批只在显示的书名真变了时通知一次（一次重画），
     * 隔一会儿再下一批。不碰书库首屏：首屏用的是索引里存的书名。只在主线程调。
     */
    static void pumpMeta(Context c) {
        if (metaPumping || c == null) return;
        final Context app = c.getApplicationContext();
        final List<Book> todo = new ArrayList<Book>();
        boolean quick = false;
        for (Book b : books) {
            if (b.metaDone && b.seriesDone) continue;
            String n = b.file.getName();
            if (b.metaDone && !seriesCapable(n)) { b.seriesDone = true; continue; }   // R39：PDF / MOBI / TXT 没有系列元数据，不用重读
            if (!BookMeta.supported(n) && !seriesCapable(n)) {
                // 不读的格式：不用开线程
                b.metaTitle = ""; b.metaAuthor = b.metaAuthor == null ? "" : b.metaAuthor; b.metaDone = true; b.seriesDone = true;
                String before = b.title; applyTitle(b); quick |= !before.equals(b.title);
                continue;
            }
            todo.add(b);
            if (todo.size() >= BATCH_META) break;
        }
        if (quick) changed(true);
        if (todo.isEmpty()) {
            saveIndexSoon(app);
            // R39：升级后补读的系列是一批批进来的，墨水屏上不每批重画一次，读完了才通知一次
            if (seriesDirty) { seriesDirty = false; changed(true); }
            return;
        }
        metaPumping = true;
        try {
            worker.execute(new Runnable() {
                @Override public void run() {
                    final List<String[]> got = new ArrayList<String[]>();
                    long until = System.currentTimeMillis() + BATCH_MS;
                    for (Book b : todo) {
                        if (got.size() > 0 && System.currentTimeMillis() > until) break;
                        got.add(readMeta(b.file));
                    }
                    ui.post(new Runnable() {
                        @Override public void run() {
                            metaPumping = false;
                            boolean ch = false;
                            for (int i = 0; i < got.size(); i++) {
                                Book b = todo.get(i);
                                if (known.get(b.path) != b) continue;   // 这期间删了 / 改名了
                                String t0 = b.title, a0 = b.author, s0 = b.series + "#" + b.seriesIdx;
                                b.metaTitle = got.get(i)[0]; b.metaAuthor = got.get(i)[1]; b.metaDone = true;
                                b.series = got.get(i)[2]; b.seriesIdx = got.get(i)[3]; b.seriesDone = true;
                                if (!s0.equals(b.series + "#" + b.seriesIdx)) { seriesDirty = true; version++; }
                                applyTitle(b);
                                if (!t0.equals(b.title) || !a0.equals(b.author)) ch = true;
                            }
                            saveIndexSoon(app);
                            if (ch) changed(true);
                            ui.postDelayed(new Runnable() { @Override public void run() { pumpMeta(app); } }, 400);
                        }
                    });
                }
            });
        } catch (Throwable t) { metaPumping = false; }
    }

    private static boolean saveQueued;
    /** 分批读书名时别每批都整个重写索引：合并成 2 秒一次。 */
    private static void saveIndexSoon(final Context app) {
        if (saveQueued) return;
        saveQueued = true;
        ui.postDelayed(new Runnable() { @Override public void run() { saveQueued = false; saveIndex(app); } }, 2000);
    }

    /** 设置里切换“书库显示书名”：所有书的显示名跟着换，通知一次。 */
    static void setShowMeta(Context c, boolean on) {
        try { Store.prefs(c, "home").edit().putBoolean(META_TITLE_KEY, on).apply(); } catch (Throwable ignored) { }
        showMeta = on;
        for (Book b : books) applyTitle(b);
        sortedKey = null;
        saveIndex(c.getApplicationContext());
        changed(true);
    }

    /** 这本书按书名改名会改成什么（不能改返回 null：书里没有能用的书名、名字一样、在 Kindle 书库里）。 */
    static File renameTarget(Book b) {
        if (b == null || b.metaTitle == null || b.metaTitle.length() == 0 || inKindleLibrary(b.file)) return null;
        File t = BookRename.target(b.file, b.metaTitle, BookRename.DISK);
        return t == null || WebAdmin.checkName(t.getName()) == null ? null : t;
    }

    /** Kindle 自己的书库（documents）：那里的书不改名，免得 Kindle 原生书库的记录和进度对不上。 */
    static boolean inKindleLibrary(File f) {
        String p = f == null ? "" : f.getAbsolutePath();
        return p.startsWith(Transfer.KINDLE + "/") || p.startsWith("/mnt/us/");
    }

    /**
     * 按书名改名：改文件名（同名的 KOReader / Kindle 侧车文件夹 .sdr 一起改），进度、书签、笔记、书单、阅读档案的路径跟着迁，
     * 书库里换成新路径的一本（封面、显示的书名不变）。返回新的 Book；失败返回 null（文件没动）。主线程调。
     */
    static Book rename(Context c, Book b, File to) {
        if (b == null || to == null) return null;
        String from = b.path;
        File sdr = new File(b.file.getParentFile(), base(b.file.getName()) + ".sdr");
        if (!b.file.renameTo(to)) return null;
        if (sdr.isDirectory()) {
            File sdrTo = new File(to.getParentFile(), base(to.getName()) + ".sdr");
            if (!sdrTo.exists()) sdr.renameTo(sdrTo);
        }
        String np = to.getAbsolutePath();
        BlocksFiles.migrateReaderPrefs(c, from, np);   // 进度键（reader）、笔记、书单、阅读档案路径
        Book nb = new Book(np);
        nb.mtime = to.lastModified(); nb.size = to.length();
        nb.percent = b.percent; nb.done = b.done; nb.lastRead = b.lastRead; nb.hideRecent = b.hideRecent; nb.noCover = b.noCover;
        nb.metaTitle = b.metaTitle; nb.metaAuthor = b.metaAuthor; nb.metaDone = b.metaDone;
        nb.series = b.series; nb.seriesIdx = b.seriesIdx; nb.seriesDone = b.seriesDone; nb.hitFor = b.hitFor; nb.hit = b.hit;
        moveSeries(c, from, np);
        moveHidden(c, from, np);
        applyTitle(nb);
        int i = books.indexOf(b);
        if (i >= 0) books.set(i, nb); else books.add(nb);
        known.remove(from);
        known.put(np, nb);
        Bitmap bm = covers.remove(from);
        if (bm != null) covers.put(np, bm);
        saveIndex(c);
        changed(true);
        return nb;
    }

    /** “最近阅读”：读过的书按上次阅读时间排（最新的在前）；不够 n 本再用最近放进来的没读过的书补上。 */
    static List<Book> recentlyRead(int n) {
        List<Book> read = new ArrayList<Book>(), unread = new ArrayList<Book>();
        for (Book b : books) {
            if (b.hideRecent || hiddenKfx(b) || hidden.contains(b.path)) continue;
            (b.lastRead > 1 ? read : unread).add(b);
        }
        Collections.sort(read, new Comparator<Book>() { @Override public int compare(Book a, Book b) {
            int r = Long.compare(b.lastRead, a.lastRead); return r != 0 ? r : a.path.compareTo(b.path); } });
        Collections.sort(unread, new Comparator<Book>() { @Override public int compare(Book a, Book b) {
            int r = Long.compare(b.mtime, a.mtime); return r != 0 ? r : a.path.compareTo(b.path); } });
        List<Book> out = new ArrayList<Book>();
        for (Book b : read) { if (out.size() >= n) break; out.add(b); }
        for (Book b : unread) { if (out.size() >= n) break; out.add(b); }
        return out;
    }

    // ------------------------------------------------------------------ R39 丛书分卷归组

    /** 索引里第 10 个字段：系列元数据按这一版读过了（见 LibRules.SERIES_VER）。 */
    static final String SERIES_VER = LibRules.SERIES_VER;
    /** 设置“书架按系列叠起来”，默认开。 */
    static final String SERIES_KEY = "lib_series";
    static boolean groupSeries = true;
    /** 一摞的路径前缀（不是文件，不会被打开 / 删除）。 */
    static final String STACK = "\u0000series/";

    /** 一摞显示用的那一本（第一卷）；不是一摞就是它自己。 */
    static Book face(Book b) { return b != null && b.vols != null && !b.vols.isEmpty() ? b.vols.get(0) : b; }

    /** 手动设置（prefs "series"）：路径 → “系列名\n卷号”，或 "-" = 用户移出了系列。 */
    private static final Map<String, String> manual = new HashMap<String, String>();
    private static void loadSeriesPrefs(Context c) {
        manual.clear();
        try {
            for (Map.Entry<String, ?> e : Store.prefs(c, "series").getAll().entrySet())
                if (e.getValue() instanceof String) manual.put(e.getKey(), (String) e.getValue());
        } catch (Throwable ignored) { }
    }

    /** 改名 / 删除（to = null）时手动设置跟着走。 */
    static void moveSeries(Context c, String from, String to) {
        String v = manual.remove(from);
        if (v == null) return;
        SharedPreferences.Editor e = Store.prefs(c, "series").edit().remove(from);
        if (to != null) { manual.put(to, v); e.putString(to, v); }
        e.apply();
    }

    /** 手动设系列（name 空 = 恢复自动识别）。index 可以是 NaN。 */
    static void setSeries(Context c, Book b, String name, double index) {
        if (b == null || b.isStack()) return;
        String n = name == null ? "" : name.replace('\n', ' ').trim();
        SharedPreferences.Editor e = Store.prefs(c, "series").edit();
        if (n.length() == 0) { manual.remove(b.path); e.remove(b.path); }
        else { String v = n + "\n" + Series.fmt(index); manual.put(b.path, v); e.putString(b.path, v); }
        e.apply();
        changed(true);
    }

    /** 移出系列：这本书不再归进任何一摞（再手动设系列可以放回去）。 */
    static void removeFromSeries(Context c, Book b) {
        if (b == null || b.isStack()) return;
        manual.put(b.path, "-");
        Store.prefs(c, "series").edit().putString(b.path, "-").apply();
        changed(true);
    }

    static boolean manualSeries(Book b) { String v = b == null ? null : manual.get(b.path); return v != null && !v.equals("-"); }

    static void setGroupSeries(Context c, boolean on) {
        try { Store.prefs(c, "home").edit().putBoolean(SERIES_KEY, on).apply(); } catch (Throwable ignored) { }
        groupSeries = on;
        changed(true);
    }


    /** Book → Series.In：书名规则的结果按书名缓存在 Book 上（存进索引，下次进程起来不用重算）。 */
    private static Series.In toIn(Book b) {
        Series.In x = new Series.In();
        x.ref = b; x.path = b.path; x.title = b.title; x.author = b.author == null ? "" : b.author;
        x.metaSeries = b.series == null ? "" : b.series;
        x.metaIndex = Series.num(b.seriesIdx);
        String m = manual.get(b.path);
        if ("-".equals(m)) x.removed = true;
        else if (m != null) { int i = m.indexOf('\n'); x.manual = i < 0 ? m : m.substring(0, i); x.manualIndex = i < 0 ? Double.NaN : Series.num(m.substring(i + 1)); }
        // 书名规则的结果：索引里存着；新书 / 书名变了的先当“认不出”，交给后台算（单核机型上正则是最贵的一步，不在主线程跑）
        if (b.hitFor == null || !b.hitFor.equals(b.title)) { x.titleHit = null; hitsTodo.add(b); }
        else x.titleHit = b.hit;
        x.titleHitKnown = true;
        return x;
    }

    /** 给一串排好序的书分摞（主线程）。每本书的 seriesKey 填上；一摞是新的 Book（isStack）。 */
    private static List<Book> group(List<Book> list) {
        List<Series.In> in = new ArrayList<Series.In>(list.size());
        for (Book b : list) { b.seriesKey = null; in.add(toIn(b)); }
        List<Object> g = Series.group(in);
        List<Book> out = new ArrayList<Book>(g.size());
        for (Object o : g) {
            if (o instanceof Series.In) { out.add((Book) ((Series.In) o).ref); continue; }
            Series.Group gr = (Series.Group) o;
            Book s = new Book(STACK + gr.key);
            s.title = gr.name;
            s.vols = new ArrayList<Book>();
            for (Series.In x : gr.vols) { Book v = (Book) x.ref; v.seriesKey = gr.key; s.vols.add(v); }
            s.seriesKey = gr.key;
            Book f = s.vols.get(0);
            s.author = f.author; s.mtime = f.mtime; s.noCover = f.noCover;
            for (Book v : s.vols) { if (v.percent >= 100) s.volsDone++; s.lastRead = Math.max(s.lastRead, v.lastRead); s.mtime = Math.max(s.mtime, v.mtime); }
            s.percent = s.volsDone * 100 / s.vols.size();
            out.add(s);
        }
        pumpHits();
        return out;
    }

    private static final List<Book> hitsTodo = new ArrayList<Book>();
    private static boolean hitsRunning;

    /** 后台算书名规则（一批全算完），回到主线程记到书上、存索引，真有新系列才通知一次（一次重画）。 */
    private static void pumpHits() {
        if (hitsRunning || hitsTodo.isEmpty()) return;
        final List<Book> todo = new ArrayList<Book>();
        for (Book b : new java.util.LinkedHashSet<Book>(hitsTodo)) if (b.hitFor == null || !b.hitFor.equals(b.title)) todo.add(b);
        hitsTodo.clear();
        if (todo.isEmpty()) return;
        final List<String> titles = new ArrayList<String>(todo.size());
        for (Book b : todo) titles.add(b.title);
        hitsRunning = true;
        try {
            worker.execute(new Runnable() { @Override public void run() {
                final Series.Hit[] got = new Series.Hit[titles.size()];
                long t0 = System.currentTimeMillis();
                for (int i = 0; i < got.length; i++) got[i] = Series.fromTitle(titles.get(i));
                final long ms = System.currentTimeMillis() - t0;
                ui.post(new Runnable() { @Override public void run() {
                    hitsRunning = false;
                    boolean any = false;
                    for (int i = 0; i < got.length; i++) {
                        Book b = todo.get(i);
                        if (!titles.get(i).equals(b.title)) continue;   // 这期间书名又变了：下次再算
                        b.hitFor = titles.get(i); b.hit = got[i];
                        if (got[i] != null) any = true;
                    }
                    if (got.length >= 100) android.util.Log.i("VeraHome", "series title rules " + got.length + " books " + ms + " ms (background)");
                    if (appCtx != null) saveIndexSoon(appCtx);
                    if (any) changed(true);
                    pumpHits();
                } });
            } });
        } catch (Throwable t) { hitsRunning = false; }
    }

    private static Context appCtx;
    private static String shelfKey;
    private static List<Book> shelfMemo;

    /**
     * 书架上显示的一串：sorted 排好、筛好，开着“按系列叠起来”时同一系列叠成一摞（放在它排得最前的那一卷的位置）。
     * 按 version / 排序 / 筛选 / 书单缓存，书库翻页不重算。只在主线程调。
     */
    static List<Book> shelf(Context c, int sort, int filter, java.util.Set<String> only) {
        if (appCtx == null && c != null) appCtx = c.getApplicationContext();
        long s0 = System.currentTimeMillis();
        List<Book> sorted = sorted(sort, filter, null, only);
        long sortMs = System.currentTimeMillis() - s0;
        if (!groupSeries) return sorted;
        String key = version + "|" + books.size() + "|" + sort + "|" + filter + "|" + hideKfx + "|" + fmtKey + "|" + hidden.size() + "|" + (only == null ? "-" : only.size() + ":" + only.hashCode());
        if (key.equals(shelfKey) && shelfMemo != null) return new ArrayList<Book>(shelfMemo);
        long t0 = System.currentTimeMillis();
        List<Book> out = group(sorted);
        long ms = System.currentTimeMillis() - t0;
        if (ms > 30 || sorted.size() >= 500) android.util.Log.i("VeraHome", "series group " + sorted.size() + " books " + ms + " ms (sort " + sortMs + " ms)");
        shelfKey = key; shelfMemo = new ArrayList<Book>(out);
        return out;
    }

    private static String allKey;
    private static Map<String, List<Book>> allMemo;

    /** 整个书库（不管筛选）的分摞：系列键 → 按卷号排好的各卷。系列页和“下一卷”用。主线程。 */
    private static Map<String, List<Book>> allSeries() {
        String key = version + "|" + books.size() + "|" + hideKfx + "|" + hidden.size();
        if (key.equals(allKey) && allMemo != null) return allMemo;
        List<Book> list = new ArrayList<Book>();
        for (Book b : books) if (!hiddenKfx(b) && !hidden.contains(b.path)) list.add(b);
        Map<String, List<Book>> m = new HashMap<String, List<Book>>();
        for (Book b : group(list)) if (b.isStack()) m.put(b.seriesKey, b.vols);
        allKey = key; allMemo = m;
        return m;
    }

    /** 系列页：这一摞的各卷（按卷号）。没有了（都删了 / 移出了）返回空表。 */
    static List<Book> volumes(String seriesKey) {
        List<Book> v = seriesKey == null ? null : allSeries().get(seriesKey);
        return v == null ? new ArrayList<Book>() : new ArrayList<Book>(v);
    }

    /** 这本书在哪一摞里（整个书库算），没有返回 null。 */
    static String seriesOf(Book b) {
        if (b == null || !groupSeries) return null;
        for (Map.Entry<String, List<Book>> e : allSeries().entrySet()) if (e.getValue().contains(b)) return e.getKey();
        return null;
    }

    /** 系列显示名。 */
    static String seriesName(String seriesKey) {
        for (Book b : shelfMemo == null ? new ArrayList<Book>() : shelfMemo) if (b.isStack() && b.seriesKey.equals(seriesKey)) return b.title;
        List<Book> v = volumes(seriesKey);
        if (v.isEmpty()) return "";
        List<Book> g = group(v);
        return g.size() == 1 && g.get(0).isStack() ? g.get(0).title : "";
    }

    /** 阅读器读到最后一页：同一系列的下一卷（开着归组才有；同一卷的别的格式跳过）。主线程。 */
    static Book nextVolume(Context c, String path) {
        if (c == null || path == null) return null;
        load(c);
        loadPrefs(c);
        if (!groupSeries) return null;
        Book cur = known.get(path);
        if (cur == null) return null;
        for (List<Book> vols : allSeries().values()) {
            if (!vols.contains(cur)) continue;
            List<Series.In> in = new ArrayList<Series.In>();
            for (Book b : vols) in.add(toIn(b));
            Series.group(in);   // 填卷号
            List<Series.In> sortedIn = new ArrayList<Series.In>(in);
            Series.sortVolumes(sortedIn);
            Series.In n = Series.next(sortedIn, path);
            return n == null ? null : (Book) n.ref;
        }
        return null;
    }

    // ------------------------------------------------------------------ #425 系统文件、不在书库显示、格式筛选

    /** 设置“书库不收 Kindle 系统文件”（剪报、用户指南、.sdr 里的、日志），默认开。规则见 LibRules.systemFile。 */
    static final String HIDE_SYS_KEY = "lib_hide_sys";
    static volatile boolean hideSys = true;

    static void setHideSys(Context c, boolean on) {
        try { Store.prefs(c, "home").edit().putBoolean(HIDE_SYS_KEY, on).apply(); } catch (Throwable ignored) { }
        hideSys = on;
        scan(c, 0);   // 关掉：下一次扫描把它们收回来；打开：扫描时去掉
    }

    /** 长按“不在书库显示”的书（prefs "libhide"：路径 → true）。不删文件、不动进度；设置里能一本本恢复或全部恢复。 */
    private static final java.util.Set<String> hidden = new java.util.LinkedHashSet<String>();

    private static void loadHidden(Context c) {
        hidden.clear();
        try { for (Map.Entry<String, ?> e : Store.prefs(c, "libhide").getAll().entrySet()) if (e.getKey().startsWith("/") && Boolean.TRUE.equals(e.getValue())) hidden.add(e.getKey()); }   // Store 自己的 __migrated 不是书
        catch (Throwable ignored) { }
    }

    static boolean isHidden(Book b) { return b != null && hidden.contains(b.path); }
    static List<String> hiddenPaths() { return new ArrayList<String>(hidden); }

    static void hide(Context c, Book b) {
        if (b == null) return;
        List<Book> list = b.isStack() ? b.vols : java.util.Collections.singletonList(b);   // 一摞：各卷都藏起来
        SharedPreferences.Editor e = Store.prefs(c, "libhide").edit();
        for (Book v : list) { hidden.add(v.path); e.putBoolean(v.path, true); }
        e.apply();
        changed(true);
    }

    static void unhide(Context c, String path) {
        if (!hidden.remove(path)) return;
        Store.prefs(c, "libhide").edit().remove(path).apply();
        changed(true);
    }

    static void unhideAll(Context c) {
        if (hidden.isEmpty()) return;
        hidden.clear();
        Store.prefs(c, "libhide").edit().clear().putBoolean("__migrated", true).apply();
        changed(true);
    }

    /** 改名 / 删除（to = null）时隐藏标记跟着走。 */
    private static void moveHidden(Context c, String from, String to) {
        if (!hidden.remove(from)) return;
        SharedPreferences.Editor e = Store.prefs(c, "libhide").edit().remove(from);
        if (to != null) { hidden.add(to); e.putBoolean(to, true); }
        e.apply();
    }

    /** 书库“格式”筛选里关掉的格式（prefs home "lib_fmt_off"，逗号分隔；空 = 全部显示）。存“关掉的”，新出现的格式默认显示。 */
    static final String FMT_OFF_KEY = "lib_fmt_off";
    private static java.util.Set<String> fmtOff = new java.util.HashSet<String>();
    private static String fmtKey = "";

    static boolean formatFiltered() { return !fmtOff.isEmpty(); }
    static boolean formatOn(String fmt) { return !fmtOff.contains(fmt); }

    /** 书库里实际有的格式和本数（不算隐藏的书和不列的 KFX），多的在前：{格式, 本数}。主线程。 */
    static List<String[]> formats() {
        final Map<String, Integer> n = new HashMap<String, Integer>();
        for (Book b : books) {
            if (hiddenKfx(b) || hidden.contains(b.path)) continue;
            String f = LibRules.format(b.path);
            Integer x = n.get(f);
            n.put(f, x == null ? 1 : x + 1);
        }
        for (String f : fmtOff) if (!n.containsKey(f)) n.put(f, 0);   // 关掉了、现在没有书的也列出来，好打开
        List<String> keys = new ArrayList<String>(n.keySet());
        Collections.sort(keys, new Comparator<String>() { @Override public int compare(String a, String b) {
            int r = n.get(b) - n.get(a); return r != 0 ? r : a.compareTo(b); } });
        List<String[]> out = new ArrayList<String[]>();
        for (String k : keys) out.add(new String[] { k, String.valueOf(n.get(k)) });
        return out;
    }

    /** 保存“关掉的格式”（off 空 = 全部显示）。 */
    static void setFormatsOff(Context c, java.util.Collection<String> off) {
        List<String> l = new ArrayList<String>(off);
        Collections.sort(l);
        StringBuilder sb = new StringBuilder();
        for (String x : l) { if (sb.length() > 0) sb.append(','); sb.append(x); }
        String v = sb.toString();
        try { Store.prefs(c, "home").edit().putString(FMT_OFF_KEY, v).apply(); } catch (Throwable ignored) { }
        fmtOff = new java.util.HashSet<String>(l); fmtKey = v;
        changed(true);
    }

    // ------------------------------------------------------------------ views of the list

    // ------------------------------------------------------------------ 书单（用户自己把书分组，像收藏夹）

    /** prefs "shelf"：names = 书单名（换行分隔，按建立顺序）；s.<名字> = 这个书单里的书路径（换行分隔）。 */
    static List<String> shelves(Context c) {
        List<String> out = new ArrayList<String>();
        for (String n : Store.prefs(c, "shelf").getString("names", "").split("\n")) if (n.trim().length() > 0) out.add(n);
        return out;
    }
    static java.util.Set<String> shelfBooks(Context c, String name) {
        java.util.Set<String> out = new java.util.LinkedHashSet<String>();
        if (name == null || name.length() == 0) return out;
        for (String p : Store.prefs(c, "shelf").getString("s." + name, "").split("\n")) if (p.length() > 0) out.add(p);
        return out;
    }
    static boolean createShelf(Context c, String name) {
        name = name == null ? "" : name.replace('\n', ' ').trim();
        if (name.length() == 0 || name.length() > 20) return false;
        List<String> all = shelves(c);
        if (all.contains(name)) return false;
        all.add(name);
        Store.prefs(c, "shelf").edit().putString("names", join(all)).apply();
        version++;
        return true;
    }
    static void deleteShelf(Context c, String name) {
        List<String> all = shelves(c);
        all.remove(name);
        Store.prefs(c, "shelf").edit().putString("names", join(all)).remove("s." + name).apply();
        if (name.equals(activeShelf(c))) setActiveShelf(c, "");
        version++;
        changed(true);
    }
    static void setInShelf(Context c, String name, String path, boolean in) {
        java.util.Set<String> s = shelfBooks(c, name);
        if (in) s.add(path); else s.remove(path);
        Store.prefs(c, "shelf").edit().putString("s." + name, join(new ArrayList<String>(s))).apply();
        version++;
        changed(true);
    }
    /** 书改名 / 挪了位置：书单里的路径跟着换。 */
    static void moveInShelves(Context c, String from, String to) {
        for (String n : shelves(c)) {
            java.util.Set<String> s = shelfBooks(c, n);
            if (s.remove(from)) { s.add(to); Store.prefs(c, "shelf").edit().putString("s." + n, join(new ArrayList<String>(s))).apply(); }
        }
    }
    /** 书库当前只看哪个书单（空 = 不限）。经典书库的“筛选”和方块书库的书单栏共用。 */
    static String activeShelf(Context c) {
        String n = Store.prefs(c, "shelf").getString("active", "");
        return n.length() > 0 && shelves(c).contains(n) ? n : "";
    }
    static void setActiveShelf(Context c, String name) {
        Store.prefs(c, "shelf").edit().putString("active", name == null ? "" : name).apply();
        version++;
    }
    private static String join(List<String> l) {
        StringBuilder b = new StringBuilder();
        for (String s : l) { if (b.length() > 0) b.append('\n'); b.append(s); }
        return b.toString();
    }

    /** 按书单筛（only = null 不限）。 */
    static List<Book> sorted(final int sort, int filter, String query, java.util.Set<String> only) {
        List<Book> all = sorted(sort, filter, query);
        if (only == null) return all;
        List<Book> out = new ArrayList<Book>();
        for (Book b : all) if (only.contains(b.path)) out.add(b);
        return out;
    }

    /** 书库 / 文件页里不列 KFX（Kindle 专有格式，这边打不开；从 Kindle 书库带过来的一大堆挡着找能读的书，反馈 #331）。默认不列，设置里可以改回来 */
    static final String HIDE_KFX_KEY = "lib_hide_kfx";
    static boolean hideKfx = true;
    /** 设置里关了 KFX 时，最近阅读 / 继续阅读也不出现它（#373） */
    static boolean hiddenKfx(Book b) { return hideKfx && b != null && b.path != null && b.path.toLowerCase(Locale.US).endsWith(".kfx"); }
    static void loadPrefs(Context c) {
        try {
            SharedPreferences h = Store.prefs(c, "home");
            hideKfx = h.getBoolean(HIDE_KFX_KEY, true);
            groupSeries = h.getBoolean(SERIES_KEY, true);
            hideSys = h.getBoolean(HIDE_SYS_KEY, true);
            String fo = h.getString(FMT_OFF_KEY, "");
            if (!fo.equals(fmtKey)) {
                java.util.Set<String> set = new java.util.HashSet<String>();
                for (String x : fo.split(",")) if (x.length() > 0) set.add(x);
                fmtOff = set; fmtKey = fo;
            }
            final boolean sm = h.getBoolean(META_TITLE_KEY, true);
            if (sm != showMeta) {
                Runnable r = new Runnable() { @Override public void run() {
                    if (sm == showMeta) return;
                    showMeta = sm; for (Book b : books) applyTitle(b); version++;
                } };
                if (Looper.myLooper() == Looper.getMainLooper()) r.run(); else ui.post(r);   // books 只在主线程动
            }
        } catch (Throwable ignored) { }
    }

    /**
     * 上一次排好的结果：书库翻页、回到书库、首页“书库”卡片每次都要整个书单按中文排序（Collator，书多时单核上几十到上百毫秒），
     * 而书单、进度、排序方式都没变。书单或进度一变 version 就加一（books 的条数也算进去），不会拿到旧结果。只在主线程用。
     */
    private static String sortedKey;
    private static List<Book> sortedMemo;

    static List<Book> sorted(final int sort, int filter, String query) {
        String key = version + "|" + books.size() + "|" + sort + "|" + filter + "|" + hideKfx + "|" + fmtKey + "|" + hidden.size() + "|" + (query == null ? "" : query);
        boolean main = Looper.myLooper() == Looper.getMainLooper();
        if (main && key.equals(sortedKey) && sortedMemo != null) return new ArrayList<Book>(sortedMemo);
        List<Book> out = sorted0(sort, filter, query);
        if (main) { sortedKey = key; sortedMemo = new ArrayList<Book>(out); }
        return out;
    }

    private static List<Book> sorted0(final int sort, int filter, String query) {
        List<Book> out = new ArrayList<Book>();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
        for (Book b : books) {
            if (hideKfx && b.path != null && b.path.toLowerCase(Locale.US).endsWith(".kfx")) continue;
            if (hidden.contains(b.path)) continue;                                   // #425：长按“不在书库显示”的
            if (!fmtOff.isEmpty() && fmtOff.contains(LibRules.format(b.path))) continue;   // #425：筛选里关掉的格式
            if (filter == FILTER_READING && !(b.lastRead > 0 && b.percent < 100)) continue;
            if (filter == FILTER_UNREAD && (b.lastRead > 0 || b.percent > 0)) continue;
            if (filter == FILTER_DONE && b.percent < 100) continue;
            if (q.length() > 0 && !b.title.toLowerCase(Locale.US).contains(q)
                && !(b.author != null && b.author.toLowerCase(Locale.US).contains(q))) continue;
            out.add(b);
        }
        final Collator zh = Collator.getInstance(Locale.CHINA);
        Collections.sort(out, new Comparator<Book>() {
            @Override public int compare(Book a, Book b) {
                int r = 0;
                switch (sort) {
                case SORT_TITLE: r = LibRules.byTitle(zh, a.title, b.title); break;
                case SORT_AUTHOR: r = zh.compare(a.author == null ? "" : a.author, b.author == null ? "" : b.author);
                    if (r == 0) r = LibRules.byTitle(zh, a.title, b.title); break;
                case SORT_ADDED: r = Long.compare(b.mtime, a.mtime); break;
                default: r = Long.compare(b.recent(), a.recent()); break;
                }
                return r != 0 ? r : a.path.compareTo(b.path);
            }
        });
        return out;
    }

    // ------------------------------------------------------------------ covers

    private static boolean lowRam(Context c) {
        return MemClass.lowRam(c);   // R56：以前按 isLowRamDevice，1 GB 机型封面缓存、最近阅读也只用低档
    }

    /** 封面只有一种尺寸（书库三列时一格的宽度），列表视图的小封面由它缩放。 */
    static int coverW(Context c) {
        int screen = c.getResources().getDisplayMetrics().widthPixels;
        int pad = Ui.dp(c, 14) * 2 + Ui.dp(c, 10) * 2;
        int natural = Math.max(120, (screen - pad - Ui.dp(c, 8) * 2) / 3);
        // 以前小内存机型封顶 180（那时每本书常驻一张）；现在内存里最多二十来张，用格子的实际宽度，不再放大发虚
        return Math.min(natural, 400);
    }
    static int coverH(Context c) { return coverW(c) * 3 / 2; }

    /**
     * 内存里的封面按字节限量（CoverPick.memBudget：按屏幕大小算，512 MB 机型一屏半、其余三屏，且不超过堆上限的 1/8）。
     * PW6 上一张约 470 KB（一般约 26 张，小内存约 13 张），6 寸机型一张约 320 KB。以前是按张数（18 / 24 张）。
     * 挤出去的不 recycle：可能还挂在某个不可见的格子上，等它被换掉后由 GC 回收。
     */
    private static final CoverLru<Bitmap> covers = new CoverLru<Bitmap>(6L * 1024 * 1024, new CoverLru.Sizer<Bitmap>() {
        @Override public int size(Bitmap b) { try { return b.getByteCount(); } catch (Throwable t) { return 1; } }
    });
    private static boolean budgetSet;

    /** 第一次用到时按这台机器定上限。 */
    private static void budget(Context c) {
        if (budgetSet) return;
        budgetSet = true;
        try {
            android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
            int heap = ((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryClass();
            covers.setMax(CoverPick.memBudget(dm.widthPixels, dm.heightPixels, lowRam(c), heap));
        } catch (Throwable ignored) { }
    }

    /** 调试 / 回报用：内存封面缓存现在几张、多少字节、上限多少。 */
    static String coverMemInfo() { return covers.size() + " 张 " + (covers.bytes() >> 10) + " KB / 上限 " + (covers.max() >> 10) + " KB"; }

    /** 退后台或系统内存紧张时清空静态封面缓存（不 recycle，交由 GC 回收，避免 View 绘制崩溃）。 */
    static void trimMemory() {
        covers.clear();
    }

    /** 用户自己换的封面（Covers）优先；否则磁盘缓存里按“路径 + 修改时间 + 大小 + 尺寸”命名的那张。 */
    private static File coverFile(Context c, Book b) {
        File own = Covers.file(c, b.path);
        if (own != null) return own;
        File dir = Store.cache("covers");
        return new File(dir, CoverPick.cacheKey(b.path, b.mtime, b.size, coverW(c), coverH(c)) + ".png");
    }

    /** 换了 / 恢复了封面（Covers 调）：丢掉内存里那张，取消“没有封面”的标记，书库重画一次。只在主线程调。 */
    static void coverChanged(Context c, String path) {
        covers.remove(path);
        Book b = known.get(path);
        if (b != null) b.noCover = false;
        saveIndex(c.getApplicationContext());
        changed(false);
    }

    /** 按文件找书库里的那本（网页上传封面用：网页给的路径可能是另一个挂载点 / 软链）。 */
    static Book find(File f) {
        if (f == null) return null;
        Book b = known.get(f.getAbsolutePath());
        if (b != null) return b;
        try {
            String cp = f.getCanonicalPath();
            for (Book x : new ArrayList<Book>(books)) if (x.file.getCanonicalPath().equals(cp)) return x;
        } catch (Throwable ignored) { }
        return null;
    }

    /** 同步拿封面：内存里有就用，否则解码磁盘上缩好的那张。都没有返回 null（需要的话调 generate）。 */
    static Bitmap cover(Context c, Book b) {
        b = face(b);
        Bitmap bm = covers.get(b.path);
        if (bm != null && !bm.isRecycled()) return bm;
        budget(c);
        if (b.noCover && !Covers.has(c, b.path)) return null;
        try {
            File f = coverFile(c, b);
            if (!f.isFile()) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;   // 每像素 2 字节；墨水屏只有灰度，看不出差别
            bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (bm != null) covers.put(b.path, bm);
            return bm;
        } catch (Throwable t) { return null; }
    }

    private static final java.util.HashSet<String> prefetching = new java.util.HashSet<String>();

    /**
     * 书库下一页（或上一页）的封面先在后台低优先级线程解好放进内存：以前翻到那一页时才在主线程逐张解 PNG
     * （一页 6-12 张，单核机型上一张十几到几十毫秒，翻页要多等几百毫秒才出帧）。只预取放得下的张数，不把当前页挤出缓存。
     * 只在主线程调。
     */
    static void prefetch(Context c, List<Book> want, int keep) {
        if (want == null || want.isEmpty()) return;
        final Context app = c.getApplicationContext();
        final List<Book> todo = new ArrayList<Book>();
        final List<File> files = new ArrayList<File>();
        budget(app);
        // 只预取放得下的：按一张封面的字节数算还能放几张，不把当前页挤出缓存
        long one = (long) coverW(app) * coverH(app) * 2;
        int room = (int) Math.min(want.size(), Math.max(0, covers.max() / Math.max(1, one) - Math.max(0, keep)));
        for (Book b0 : want) {
            Book b = face(b0);
            if (todo.size() >= room) break;
            if (b.noCover || prefetching.contains(b.path)) continue;
            Bitmap bm = covers.get(b.path);
            if (bm != null && !bm.isRecycled()) continue;
            prefetching.add(b.path);
            todo.add(b);
            files.add(coverFile(app, b));
        }
        if (todo.isEmpty()) return;
        worker.execute(new Runnable() {
            @Override public void run() {
                for (int i = 0; i < todo.size(); i++) {
                    final Book b = todo.get(i);
                    final File f = files.get(i);
                    Bitmap bm = null;
                    try {
                        if (f.isFile()) {
                            BitmapFactory.Options o = new BitmapFactory.Options();
                            o.inPreferredConfig = Bitmap.Config.RGB_565;
                            bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                        }
                    } catch (Throwable ignored) { }
                    final Bitmap got = bm;
                    ui.post(new Runnable() { @Override public void run() {
                        prefetching.remove(b.path);
                        if (got == null || !f.equals(coverFile(app, b))) return;   // 这期间书换了（封面文件名跟着变）：不用旧的
                        Bitmap cur = covers.get(b.path);
                        if (cur == null || cur.isRecycled()) covers.put(b.path, got);
                    } });
                }
            }
        });
    }

    /** 这本书的封面还没生成过（既不在磁盘上，也没标记为“没有封面”）。 */
    static boolean coverMissing(Context c, Book b) {
        b = face(b);
        if (b.noCover || Covers.has(c, b.path)) return false;
        Bitmap bm = covers.get(b.path);
        return (bm == null || bm.isRecycled()) && !coverFile(c, b).isFile();
    }

    private static final java.util.HashSet<String> generating = new java.util.HashSet<String>();

    /** 后台给这些书生成封面缩略图；全部做完后只通知一次（一次重画）。 */
    static void generate(Context c, List<Book> want) {
        final Context app = c.getApplicationContext();
        budget(app);
        final List<Book> todo = new ArrayList<Book>();
        for (Book b0 : want) { Book b = face(b0); if (coverMissing(app, b) && generating.add(b.path)) todo.add(b); }
        if (todo.isEmpty()) return;
        final int cw = coverW(app), ch = coverH(app);
        worker.execute(new Runnable() {
            @Override public void run() {
                final Map<Book, Bitmap> made = new HashMap<Book, Bitmap>();
                for (Book b : todo) {
                    Bitmap bm = null;
                    try {
                        bm = Books.cover(b.file, cw, ch);
                        if (bm != null) {
                            File out = coverFile(app, b);
                            out.getParentFile().mkdirs();
                            File tmp = new File(out.getParentFile(), out.getName() + ".tmp");
                            FileOutputStream fo = null;
                            try {
                                fo = new FileOutputStream(tmp);
                                bm.compress(Bitmap.CompressFormat.PNG, 100, fo);
                                fo.flush();
                                fo.close();
                                fo = null;
                                if (!tmp.renameTo(out)) tmp.delete();
                            } finally {
                                if (fo != null) try { fo.close(); } catch (Throwable ignored) { }
                                if (tmp.exists()) tmp.delete();
                            }
                            if (bm.getConfig() != Bitmap.Config.RGB_565) {
                                Bitmap small = bm.copy(Bitmap.Config.RGB_565, false);
                                if (small != null) { bm.recycle(); bm = small; }
                            }
                        }
                    } catch (Throwable ignored) { }
                    made.put(b, bm);
                }
                prune(app);
                ui.post(new Runnable() {
                    @Override public void run() {
                        boolean any = false;
                        for (Map.Entry<Book, Bitmap> e : made.entrySet()) {
                            Book b = e.getKey();
                            generating.remove(b.path);
                            if (e.getValue() == null) b.noCover = true;
                            else { covers.put(b.path, e.getValue()); any = true; }
                        }
                        saveIndex(app);
                        if (any) changed(false);
                    }
                });
            }
        });
    }

    private static void prune(Context c) {
        try {
            File[] fs = Store.cache("covers").listFiles();
            int keep = lowRam(c) ? 120 : 300;
            if (fs == null || fs.length <= keep) return;
            java.util.Arrays.sort(fs, new Comparator<File>() {
                @Override public int compare(File a, File b) { return Long.compare(a.lastModified(), b.lastModified()); }
            });
            for (int i = 0; i < fs.length - keep; i++) fs[i].delete();
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------ open / delete

    /** 点一本书：直接进阅读器，回到上次的位置。只有用户自己在菜单里选了“每次询问”才问。 */
    static void open(final Activity a, final Book b) {
        if (b.isStack()) { if (a instanceof HomeActivity) ((HomeActivity) a).openSeries(b); return; }   // R39：一摞 → 系列页
        // KFX：Kindle 专有格式（亚马逊的书基本都带版权保护），内置阅读器和 KOReader 都打不开（群反馈 12-11：“书架上有 KFX”）
        if (b.path != null && b.path.toLowerCase(Locale.US).endsWith(".kfx")) {
            new VeraDialog.Builder(a).title(b.title)
                .message("KFX 是 Kindle 专有的电子书格式，通常带版权保护，VeraDroid 的阅读器和 KOReader 都打不开。\n\n请回到 Kindle，在原生书库里打开这本书。")
                .positive("回到 Kindle", new Runnable() { @Override public void run() { HostLink.cmd("exit"); } })
                .negative("取消", null).show();
            return;
        }
        String def = Store.prefs(a, "home").getString("reader_default", "builtin");
        if (!b.builtin() || ("koreader".equals(def) && koreaderInstalled(a))) { openKoreader(a, b); return; }
        if ("ask".equals(def)) {
            new VeraDialog.Builder(a).title(b.title)
                .items(new String[] { "用 VeraDroid 阅读器", koreaderInstalled(a) ? "用 KOReader 打开" : "安装 KOReader" }, new VeraDialog.OnPick() {
                    @Override public void onPick(int which) {
                        if (which == 0) openBuiltin(a, b);
                        else if (koreaderInstalled(a)) openKoreader(a, b);
                        else a.startActivity(new Intent(a, StoreActivity.class));
                    }
                }).negative("取消", null).show();
            return;
        }
        openBuiltin(a, b);
    }

    static void openBuiltin(Activity a, Book b) {
        adopt(a, b);
        touch(a, b);
        Intent i = new Intent(a, ReaderActivity.class);
        i.putExtra("path", b.path);
        i.putExtra("title", b.title);
        i.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        ReaderActivity.opening = true;   // 状态栏等阅读器第一页一起出来（见 HomeActivity.onPause）
        try { a.startActivity(i); } catch (RuntimeException e) { ReaderActivity.opening = false; throw e; }
        a.overridePendingTransition(0, 0);
    }

    static boolean koreaderInstalled(Context c) {
        try { c.getPackageManager().getPackageInfo("org.koreader.launcher", 0); return true; }
        catch (Exception e) { return false; }
    }

    static void openKoreader(Activity a, Book b) {
        String n = b.path.toLowerCase(Locale.US);
        String mime = n.endsWith(".epub") ? "application/epub+zip"
            : n.endsWith(".pdf") ? "application/pdf"
            : n.endsWith(".cbz") ? "application/x-cbz"
            : n.endsWith(".mobi") || n.endsWith(".azw3") || n.endsWith(".azw") ? "application/x-mobipocket-ebook"
            : "*/*";
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.fromFile(b.file), mime);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            android.content.pm.ResolveInfo ri = a.getPackageManager().resolveActivity(i, 0);
            if (ri != null && ri.activityInfo != null) {
                String targetPkg = ri.activityInfo.packageName;
                if (targetPkg != null && !targetPkg.equals("android") && !targetPkg.equals(a.getPackageName())) {
                    AppProf.prepareLaunch(a, targetPkg);
                }
            }
        } catch (Throwable ignored) { }
        // targetSdk 25：带 file:// 的 Intent 会被 StrictMode 拦下（FileUriExposedException），书一本也打不开。
        // KOReader / 静读天下都按文件路径记进度，所以仍给 file://，只在这一次 startActivity 时放开这条检查（/sdcard 对所有应用可读）。
        android.os.StrictMode.VmPolicy vp = android.os.StrictMode.getVmPolicy();
        android.os.StrictMode.setVmPolicy(new android.os.StrictMode.VmPolicy.Builder().build());
        try { a.startActivity(i); adopt(a, b); touch(a, b); }
        catch (ActivityNotFoundException e) { VeraToast.show(a, b.builtin() ? "还没装 KOReader，可在软件商店安装" : "这种格式要用 KOReader 打开，可在软件商店安装"); }
        catch (Exception e) { VeraToast.show(a, "打不开 KOReader：" + e.getMessage()); }
        finally { android.os.StrictMode.setVmPolicy(vp); }
    }

    private static final String[] READER_PFX = { "p:", "t:", "s:", "c:", "o:", "e:", "ch:", "st:", "fl:", "r:", "hr:", "bm:", "d:" };

    /** 删书后同步清理该路径在 reader 偏好里的书签与全部进度键。 */
    static void purgeReaderState(Context c, String path) {
        if (c == null || path == null || path.length() == 0) return;
        try {
            SharedPreferences p = Store.prefs(c, "reader");
            SharedPreferences.Editor e = null;
            for (String pfx : READER_PFX) {
                String k = pfx + path;
                if (p.contains(k)) {
                    if (e == null) e = p.edit();
                    e.remove(k);
                }
            }
            if (e != null) e.apply();
        } catch (Throwable ignored) { }
    }

    /** 文件已在后台删掉后，同步移除书库内存索引（任意线程可调，自动切回主线程）。 */
    static void removeFromIndex(Context c, final String path) {
        if (c == null || path == null) return;
        final Context app = c.getApplicationContext();
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(new Runnable() { @Override public void run() { removeFromIndex(app, path); } });
            return;
        }
        Book b = known.remove(path);
        if (b == null) return;
        books.remove(b);
        covers.remove(path);
        saveIndex(app);
        changed(true);
    }

    static boolean delete(Context c, Book b) {
        if (!b.file.delete()) return false;
        purgeReaderState(c, b.path);
        BookNotes.purge(c, b.path);
        Covers.forget(c, b.path);
        moveSeries(c, b.path, null);
        moveHidden(c, b.path, null);
        books.remove(b);
        known.remove(b.path);
        covers.remove(b.path);
        saveIndex(c);
        changed(true);
        return true;
    }

    // ------------------------------------------------------------------ names

    static boolean isBook(String n) {
        String s = n.toLowerCase(Locale.US);
        // 越狱工具放在 Kindle 书库里的标记文件，不是书
        if (s.startsWith("jailbroken") || s.startsWith(".")) return false;
        // Kindle 自己往 documents 里丢的崩溃报告（KPPMainApp…_crash_….txt）也不是书
        if (s.contains("_crash_") || s.startsWith("kppmainapp")) return false;
        return s.endsWith(".epub") || s.endsWith(".pdf") || s.endsWith(".txt")
            || s.endsWith(".mobi") || s.endsWith(".azw3") || s.endsWith(".azw")
            || s.endsWith(".kfx") || s.endsWith(".prc")
            || s.endsWith(".fb2") || s.endsWith(".md") || s.endsWith(".markdown")
            || s.endsWith(".html") || s.endsWith(".htm")   // R66 / #472：documents / Books 下的 HTML 进书库，Download(s) 里的由 LibRules.excludedHtml 排除
            || s.endsWith(".docx") || s.endsWith(".odt") || s.endsWith(".rtf") || s.endsWith(".umd") || s.endsWith(".mht") || s.endsWith(".mhtml")
            || s.endsWith(".fb2.zip") || s.endsWith(".txt.zip") || s.endsWith(".epub.zip") || s.endsWith(".umd.zip")
            || s.endsWith(".cbz") || s.endsWith(".cbr");   // D2 漫画   // D1；普通 .zip 不进书库（不一定是书），在“文件”里点开用内置阅读器
    }

    static String base(String n) {
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    static String ext(String n) {
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(dot + 1).toUpperCase(Locale.US) : "BOOK";
    }

    // ------------------------------------------------------------------ 读完归档（批 A，KOReader movetoarchive）

    /** 读完的书移到这里（本机 Books 下面，书库照样扫得到）。 */
    static final String ARCHIVE_DIR = Transfer.BOOKS + "/已读完";
    static final String ARCHIVE_PREF = "archive_done";

    static boolean inArchive(File f) {
        String p = f == null ? "" : f.getAbsolutePath();
        return p.startsWith(ARCHIVE_DIR + "/");
    }

    /** 这本书能不能移到“已读完”（Kindle 书库里的不动、已经在里面的不动、不在本机书库文件夹里的不动）。 */
    static boolean canArchive(Book b) {
        if (b == null || b.file == null || !b.file.isFile() || inArchive(b.file) || inKindleLibrary(b.file)) return false;
        String p = b.file.getAbsolutePath();
        for (String root : new String[] { Transfer.BOOKS, "/data/media/0/Download", "/data/media/0/KindleBooks" }) if (p.startsWith(root + "/")) return true;
        for (String root : altBooks) if (p.startsWith(root + "/")) return true;
        return false;
    }

    /** 移到“已读完”文件夹（进度、笔记、书单跟着走，同 rename）。主线程调；返回新的 Book，不能移返回 null。 */
    static Book archive(Context c, Book b) {
        if (!canArchive(b)) return null;
        File dir = new File(ARCHIVE_DIR);
        dir.mkdirs();
        File to = Transfer.uniqueFile(dir, b.file.getName());
        return rename(c, b, to);
    }

    static boolean autoArchiveOn(Context c) { return Store.prefs(c, "reader").getBoolean(ARCHIVE_PREF, false); }
    static void setAutoArchive(Context c, boolean on) { Store.prefs(c, "reader").edit().putBoolean(ARCHIVE_PREF, on).apply(); }

    /** 开了“读完自动归档”：把已读完的书移过去（回到书库时调，阅读器开着时不调）。主线程。返回移了几本。 */
    static int autoArchive(Context c) {
        if (c == null || !autoArchiveOn(c)) return 0;
        load(c);
        refreshProgress(c);
        int n = 0;
        for (Book b : new ArrayList<Book>(books)) {
            if (b.done && canArchive(b) && archive(c, b) != null) n++;
        }
        return n;
    }
}
