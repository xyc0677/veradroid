package com.veradroid.home;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;

/**
 * 自带阅读器的查字典（#293）：用用户自己放进来的 StarDict 词典（.ifo / .idx(.gz) / .dict 或 .dict.dz，可带 .syn），不自带有版权的词典。
 * 放在 Kindle 书库的 dict 文件夹（documents/dict，插线就能拷）或 /sdcard/VeraDroid/dict，往下几层子文件夹都行；
 * 安卓版 KOReader 下载的词典（/sdcard/koreader/data/dict）和下载文件夹里解开的词典也直接能用（#401）。
 *
 * 查法：从长按的那个字开始，取 1~8 个字的所有前缀，一次顺读 .idx（和 .syn）找出哪些是词条（不把整个索引读进内存，低内存机型也能用），
 * 最长的词条排前面。英文不分大小写（和 KOReader 一样），整词查不到再试去掉 -s/-ed/-ing 等词尾的原形。
 * .dict.dz 按 dictzip 的分块表只解开用到的那一块；没有分块表的普通 gzip 才整个解开一份缓存。
 */
final class Dict {
    private Dict() { }

    static final String[] DIRS = { "/data/media/0/KindleLibrary/dict", "/data/media/0/VeraDroid/dict" };
    /** 另外也看的地方：安卓版 KOReader 下载词典的目录、下载文件夹（#401：下载了词典，自带阅读器却说没有） */
    static final String[] EXTRA = { "/data/media/0/koreader/data/dict", "/data/media/0/Download" };
    /** 书库 / VeraDroid 下面这些名字的文件夹也算词典文件夹（不分大小写；Kindle 自己的 dictionaries 是 Kindle 格式，不算） */
    private static final String[] PARENTS = { "/data/media/0/KindleLibrary", "/data/media/0/VeraDroid" };
    private static final Set<String> DIR_NAMES = new HashSet<String>(java.util.Arrays.asList("dict", "dicts", "dictionary", "stardict", "词典", "字典"));
    static final int DEPTH = 3;

    static final String WHERE = "把 StarDict 格式的词典（同名的 .ifo、.idx、.dict 或 .dict.dz 几个文件）放进 Kindle 书库的 dict 文件夹"
        + "（插数据线后在 documents 里新建 dict），或者 VeraDroid/dict，再回来长按查字。可以放好几本，每本一个子文件夹也行。";

    static final class Book {
        final String name, sts;
        final File idx, dict, dz, syn;
        final boolean bits64;
        Book(String name, String sts, File idx, File dict, File dz, File syn, boolean bits64) {
            this.name = name; this.sts = sts; this.idx = idx; this.dict = dict; this.dz = dz; this.syn = syn; this.bits64 = bits64;
        }
        Book(String name, String sts, File idx, File dict, File dz, boolean bits64) { this(name, sts, idx, dict, dz, null, bits64); }
    }

    static final class Hit {
        final String book, word, text;
        Hit(String book, String word, String text) { this.book = book; this.word = word; this.text = text; }
    }

    /** 上一次查词时读不出来的词典（文件坏了、.dict.dz 解不开等），查不到时用来说清楚原因。 */
    static volatile String problem;

    /** 查不到时的提示：有词典读不出来就说是哪本，不只说“没查到”。 */
    static String noHit() {
        String p = problem;
        return p == null ? "词典里没查到" : "词典里没查到（有词典读取出错，可能文件不完整，请重新拷一遍）";
    }

    /** 要找词典的文件夹。 */
    static List<File> roots() {
        List<File> out = new ArrayList<File>();
        Set<String> seen = new HashSet<String>();
        for (String d : DIRS) addRoot(out, seen, new File(d));
        for (String p : PARENTS) {
            File[] fs = new File(p).listFiles();
            if (fs == null) continue;
            for (File f : fs) if (f.isDirectory() && DIR_NAMES.contains(f.getName().toLowerCase(Locale.ROOT))) addRoot(out, seen, f);
        }
        for (String d : EXTRA) addRoot(out, seen, new File(d));
        return out;
    }
    private static void addRoot(List<File> out, Set<String> seen, File f) {
        if (seen.add(f.getPath()) && f.isDirectory()) out.add(f);
    }

    /** 没找到能用的词典时，看看文件夹里放了些什么，说清楚差在哪（群里：“放了 .dict 还说没词典”——只放了三个文件里的一个） */
    static String why() { return why(roots()); }
    static String why(List<File> dirs) {
        List<String> lone = new ArrayList<String>(), other = new ArrayList<String>(), packed = new ArrayList<String>();
        for (File d : dirs) whyScan(d, lone, other, packed, 0);
        StringBuilder m = new StringBuilder();
        if (!packed.isEmpty()) m.append("找到了压缩包 ").append(join(packed)).append("，要先解压：把里面的 .ifo、.idx、.dict（或 .dict.dz）几个文件放进 dict 文件夹。\n\n");
        if (!lone.isEmpty()) m.append("找到了 ").append(join(lone)).append("，但缺少同名的 .ifo 和 .idx：StarDict 词典是 .ifo、.idx、.dict（或 .dict.dz）几个文件一套，要放在一起。\n\n");
        if (!other.isEmpty()) m.append(join(other)).append(" 不是 StarDict 格式（MDict 的 .mdx、Kindle 自带的词典都还不支持），请换 StarDict 版本的词典。\n\n");
        return m.append(WHERE).toString();
    }
    private static String join(List<String> l) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < l.size() && i < 3; i++) { if (i > 0) b.append("、"); b.append(l.get(i)); }
        if (l.size() > 3) b.append(" 等 ").append(l.size()).append(" 个");
        return b.toString();
    }
    private static void whyScan(File dir, List<String> lone, List<String> other, List<String> packed, int depth) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String n = f.getName(), ln = n.toLowerCase(Locale.US);
            if (f.isDirectory()) { if (depth < DEPTH - 1 && !n.startsWith(".")) whyScan(f, lone, other, packed, depth + 1); continue; }
            if (!f.isFile() || n.startsWith(".")) continue;   // 点开头的（Mac 的 ._xxx）不算
            if (ln.endsWith(".dict") || ln.endsWith(".dict.dz") || ln.endsWith(".idx") || ln.endsWith(".idx.gz")) {
                String base = n.substring(0, n.length() - (ln.endsWith(".dict.dz") ? 8 : ln.endsWith(".dict") ? 5 : ln.endsWith(".idx.gz") ? 7 : 4));
                if (findCase(dir, base, ".ifo") == null) lone.add(n);
            } else if (ln.endsWith(".mdx") || ln.endsWith(".mdd") || ln.endsWith(".azw") || ln.endsWith(".mobi") || ln.endsWith(".prc")) {
                if (!isDownloads(dir)) other.add(n);   // 下载文件夹里的 .mobi 多半是书，不是词典
            } else if ((ln.endsWith(".zip") || ln.endsWith(".tar.gz") || ln.endsWith(".tgz") || ln.endsWith(".tar.bz2") || ln.endsWith(".tar.xz")
                    || ln.endsWith(".7z") || ln.endsWith(".rar")) && (!isDownloads(dir) || ln.contains("dict") || ln.contains("词典"))) packed.add(n);
        }
    }
    private static boolean isDownloads(File dir) {
        for (File p = dir; p != null; p = p.getParentFile()) if (p.getPath().equals("/data/media/0/Download")) return true;
        return false;
    }

    /** 找到的词典（每次查都重新看一眼文件夹：用户随时可能拷进来新的）。 */
    static List<Book> books() { return sorted(books(roots()), readOrder(new File(ORDER))); }

    /** 词典的先后（#648）：一行一本，写 .idx 的完整路径；没写进来的排在后面，保持原来的先后。 */
    static final String ORDER = "/data/media/0/VeraDroid/dict-order.txt";
    static List<Book> sorted(List<Book> books, final List<String> order) {
        List<Book> out = new ArrayList<Book>();
        for (String p : order) for (Book b : books) if (b.idx.getPath().equals(p) && !out.contains(b)) out.add(b);
        for (Book b : books) if (!out.contains(b)) out.add(b);
        return out;
    }
    static List<String> readOrder(File f) {
        List<String> out = new ArrayList<String>();
        if (!f.isFile()) return out;
        try { for (String l : new String(readSome(f, 65536), "UTF-8").split("\n")) if (l.trim().length() > 0) out.add(l.trim()); }
        catch (Throwable t) { /* 读不出来就按原来的先后 */ }
        return out;
    }
    /** 把第 i 本排到最前并存下来；返回新的先后。先写临时文件再改名，写到一半断电不会留下半个文件。 */
    static List<Book> moveFirst(List<Book> books, int i, File f) throws Exception {
        List<Book> out = new ArrayList<Book>(books);
        out.add(0, out.remove(i));
        StringBuilder sb = new StringBuilder();
        for (Book b : out) sb.append(b.idx.getPath()).append('\n');
        File dir = f.getParentFile(), tmp = new File(f.getPath() + ".tmp");
        if (!dir.isDirectory()) dir.mkdirs();
        FileOutputStream o = new FileOutputStream(tmp);
        try { o.write(sb.toString().getBytes("UTF-8")); o.getFD().sync(); } finally { o.close(); }
        if (!tmp.renameTo(f)) throw new java.io.IOException("rename");
        return out;
    }
    static List<Book> books(List<File> dirs) {
        List<Book> out = new ArrayList<Book>();
        Set<String> seen = new HashSet<String>();
        for (File d : dirs) scan(d, out, seen, 0);
        return out;
    }

    private static void scan(File dir, List<Book> out, Set<String> seen, int depth) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) { if (depth < DEPTH - 1 && !f.getName().startsWith(".")) scan(f, out, seen, depth + 1); }
            else if (f.isFile() && !f.getName().startsWith(".") && f.getName().toLowerCase(Locale.US).endsWith(".ifo")) {   // 点开头的不认：Mac 拷文件带出的 ._xxx.ifo 不是词典
                Book b = open(f);
                if (b != null && seen.add(b.idx.getPath())) out.add(b);
            }
        }
    }

    /** dir 里 base+ext 的文件，扩展名不分大小写（Windows 上拷来的常见 .IFO / .DICT.DZ）。 */
    private static File findCase(File dir, String base, String ext) {
        File f = new File(dir, base + ext);
        if (f.isFile()) return f;
        f = new File(dir, base + ext.toUpperCase(Locale.US));
        if (f.isFile()) return f;
        String[] ns = dir.list();
        if (ns != null) for (String n : ns) if (n.equalsIgnoreCase(base + ext)) { f = new File(dir, n); if (f.isFile()) return f; }
        return null;
    }

    static Book open(File ifo) {
        try {
            Map<String, String> kv = new HashMap<String, String>();
            byte[] raw = readSome(ifo, 65536);
            String s = new String(raw, "UTF-8");
            if (s.length() > 0 && s.charAt(0) == '\uFEFF') s = s.substring(1);
            for (String line : s.split("\n")) {
                int k = line.indexOf('=');
                if (k > 0) kv.put(line.substring(0, k).trim(), line.substring(k + 1).trim());
            }
            File dir = ifo.getParentFile();
            String base = ifo.getName().substring(0, ifo.getName().length() - 4);
            File idx = findCase(dir, base, ".idx");
            if (idx == null) idx = findCase(dir, base, ".idx.gz");
            if (idx == null) return null;
            File dict = findCase(dir, base, ".dict"), dz = dict == null ? findCase(dir, base, ".dict.dz") : null;
            if (dict == null && dz == null) return null;
            String name = kv.containsKey("bookname") ? kv.get("bookname") : ifo.getName();
            return new Book(name, kv.get("sametypesequence"), idx, dict, dz, findCase(dir, base, ".syn"),
                "64".equals(kv.get("idxoffsetbits")));
        } catch (Throwable t) {
            return null;
        }
    }

    static String fold(String s) { return s.toLowerCase(Locale.ROOT); }

    /** 英文词形：去掉常见词尾猜原形（KOReader 查不到整词时也会这样试）。只在整词查不到时用。 */
    static List<String> stems(String w) {
        List<String> o = new ArrayList<String>();
        String l = fold(w);
        int n = l.length();
        if (n < 3) return o;
        if (l.endsWith("'s") || l.endsWith("\u2019s")) o.add(l.substring(0, n - 2));
        if (l.endsWith("ies") && n > 4) o.add(l.substring(0, n - 3) + "y");
        if (l.endsWith("es") && n > 3) o.add(l.substring(0, n - 2));
        if (l.endsWith("s") && !l.endsWith("ss")) o.add(l.substring(0, n - 1));
        if (l.endsWith("ied") && n > 4) o.add(l.substring(0, n - 3) + "y");
        if (l.endsWith("ier") && n > 4) o.add(l.substring(0, n - 3) + "y");
        if (l.endsWith("iest") && n > 5) o.add(l.substring(0, n - 4) + "y");
        if (l.endsWith("ed") && n > 4) { String b = l.substring(0, n - 2); o.add(b); o.add(b + "e"); undouble(o, b); }
        if (l.endsWith("ing") && n > 5) { String b = l.substring(0, n - 3); o.add(b); o.add(b + "e"); undouble(o, b); }
        if (l.endsWith("er") && n > 4) { String b = l.substring(0, n - 2); o.add(b); o.add(b + "e"); undouble(o, b); }
        if (l.endsWith("est") && n > 5) { String b = l.substring(0, n - 3); o.add(b); o.add(b + "e"); undouble(o, b); }
        if (l.endsWith("ly") && n > 4) o.add(l.substring(0, n - 2));
        o.remove(l);
        return o;
    }
    private static void undouble(List<String> o, String b) {
        int n = b.length();
        if (n >= 3 && b.charAt(n - 1) == b.charAt(n - 2)) o.add(b.substring(0, n - 1));
    }

    /** text 里从 at 开始的那个词：每本词典给出命中的词条（最长的在前），最多 6 条。 */
    static List<Hit> lookup(List<Book> books, String text, int at) { return lookup(books, text, at, false); }
    /** around：手指按在词的中间也要查到（按“馆”查出“图书馆”）：往前最多退 3 个字，凡是包含按住那个字的都算候选，仍只顺读一遍索引。 */
    static List<Hit> lookup(List<Book> books, String text, int at, boolean around) {
        List<Hit> hits = new ArrayList<Hit>();
        problem = null;
        if (text == null || at < 0 || at >= text.length()) return hits;
        // 候选：从 at 起 1~8 个字（跳过前面的空白和标点）；英文按整个单词
        while (at < text.length() && !Character.isLetterOrDigit(text.charAt(at))) at++;
        if (at >= text.length()) return hits;
        List<String> cands = new ArrayList<String>();
        List<String> second = new ArrayList<String>();
        char c0 = text.charAt(at);
        if (c0 < 0x2E80) {
            int s = at, e = at;
            while (s > 0 && Character.isLetter(text.charAt(s - 1)) && text.charAt(s - 1) < 0x2E80) s--;
            while (e < text.length() && Character.isLetter(text.charAt(e)) && text.charAt(e) < 0x2E80) e++;
            if (e == s) e = Math.min(text.length(), s + 1);   // 数字
            String w = text.substring(s, e);
            cands.add(w);
            // 带连字符 / 撇号的整体（well-known、don't）也试一下，排在前面
            int e2 = e;
            while (e2 + 1 < text.length() && (text.charAt(e2) == '-' || text.charAt(e2) == '\'' || text.charAt(e2) == '\u2019')
                    && Character.isLetter(text.charAt(e2 + 1)) && text.charAt(e2 + 1) < 0x2E80) {
                e2++;
                while (e2 < text.length() && Character.isLetter(text.charAt(e2)) && text.charAt(e2) < 0x2E80) e2++;
            }
            if (e2 > e) cands.add(0, text.substring(s, e2).replace('\u2019', '\''));
            second.addAll(stems(w));
        } else {
            for (int n = 1; n <= 8 && at + n <= text.length(); n++) {
                char ch = text.charAt(at + n - 1);
                if (Character.isWhitespace(ch) || !Character.isLetterOrDigit(ch)) break;
                cands.add(text.substring(at, at + n));
            }
            for (int s = at - 1; around && s >= 0 && s >= at - 3; s--) {
                char cs = text.charAt(s);
                if (cs < 0x2E80 || !Character.isLetterOrDigit(cs)) break;
                for (int e = at + 1; e <= text.length() && e - s <= 8; e++) {
                    char ce = text.charAt(e - 1);
                    if (ce < 0x2E80 || !Character.isLetterOrDigit(ce)) break;
                    if (!cands.contains(text.substring(s, e))) cands.add(text.substring(s, e));
                }
            }
        }
        List<String> all = new ArrayList<String>(cands);
        for (String x : second) if (!all.contains(x)) all.add(x);
        for (Book b : books) {
            try {
                Map<String, List<Entry>> found = scan(b, all);
                List<String> order = new ArrayList<String>(cands);
                java.util.Collections.sort(order, new java.util.Comparator<String>() {
                    @Override public int compare(String x, String y) { return y.length() - x.length(); }
                });
                boolean any = false;
                Set<Long> done = new HashSet<Long>();
                for (int pass = 0; pass < 2; pass++) {
                    if (pass == 1) { if (any) break; order = second; }
                    for (String c : order) {
                        List<Entry> es = found.get(fold(c));
                        if (es == null) continue;
                        // 大小写完全一样的排前面（Apple 公司 / apple 苹果都有时）
                        List<Entry> sorted = new ArrayList<Entry>();
                        for (Entry en : es) if (en.word.equals(c)) sorted.add(en);
                        for (Entry en : es) if (!en.word.equals(c)) sorted.add(en);
                        for (Entry en : sorted) {
                            if (!done.add(en.off * 31 + en.size)) continue;
                            String def = read(b, en.off, (int) en.size);
                            if (def != null && def.length() > 0) {
                                hits.add(new Hit(b.name, pass == 1 ? en.head : en.word, def));
                                any = true;
                            }
                            if (hits.size() >= 6) return hits;
                        }
                    }
                }
            } catch (Throwable t) {
                problem = b.name;
            }
        }
        return hits;
    }

    static final class Entry {
        final String word, head;   // word：和候选对上的那个写法（.syn 里的词形或 .idx 词头）；head：.idx 里的词头
        final long off, size;
        Entry(String word, String head, long off, long size) { this.word = word; this.head = head; this.off = off; this.size = size; }
    }

    private static InputStream in(File f) throws Exception {
        InputStream s = new BufferedInputStream(new FileInputStream(f), 65536);
        return f.getName().toLowerCase(Locale.US).endsWith(".gz") ? new BufferedInputStream(new GZIPInputStream(s, 65536), 65536) : s;
    }

    /**
     * 顺读一遍 .syn 和 .idx，记下候选里哪些是词条（不分大小写）：小写候选 → 命中的词条。
     * .syn 里是“词形 → 第几个词条”，先读 .syn 记下序号，读 .idx 时顺便按序号取出来。
     */
    static Map<String, List<Entry>> scan(Book b, List<String> cands) throws Exception {
        Map<String, List<Entry>> out = new HashMap<String, List<Entry>>();
        Set<String> want = new HashSet<String>();
        boolean[] first = new boolean[256];
        int maxLen = 0;
        for (String c : cands) {
            String f = fold(c);
            want.add(f);
            for (String v : new String[] { c, f, c.toUpperCase(Locale.ROOT), f.length() > 0 ? f.substring(0, 1).toUpperCase(Locale.ROOT) + f.substring(1) : f }) {
                byte[] bs = v.getBytes("UTF-8");
                if (bs.length > 0) first[bs[0] & 255] = true;
                maxLen = Math.max(maxLen, bs.length);
            }
        }
        maxLen += 8;   // 大小写换了以后个别字母的 UTF-8 长度会变
        Map<Long, List<String>> synIdx = new HashMap<Long, List<String>>();
        byte[] w = new byte[512];
        if (b.syn != null) {
            InputStream in = in(b.syn);
            try {
                while (true) {
                    int n = 0, ch;
                    while ((ch = in.read()) > 0) { if (n < w.length) w[n] = (byte) ch; n++; }
                    if (ch < 0) break;
                    long num = 0;
                    for (int i = 0; i < 4; i++) { int v = in.read(); if (v < 0) { n = -1; break; } num = (num << 8) | v; }
                    if (n < 0) break;
                    if (n == 0 || n > maxLen || n > w.length || !first[w[0] & 255]) continue;
                    String word = new String(w, 0, n, "UTF-8");
                    if (!want.contains(fold(word))) continue;
                    List<String> l = synIdx.get(num);
                    if (l == null) synIdx.put(num, l = new ArrayList<String>());
                    if (l.size() < 4) l.add(word);
                }
            } finally { in.close(); }
        }
        InputStream in = in(b.idx);
        try {
            int ob = b.bits64 ? 8 : 4;
            for (long k = 0; ; k++) {
                int n = 0, ch;
                while ((ch = in.read()) > 0) { if (n < w.length) w[n] = (byte) ch; n++; }
                if (ch < 0) break;
                long off = 0, size = 0;
                for (int i = 0; i < ob; i++) { int v = in.read(); if (v < 0) return out; off = (off << 8) | v; }
                for (int i = 0; i < 4; i++) { int v = in.read(); if (v < 0) return out; size = (size << 8) | v; }
                List<String> syns = synIdx.isEmpty() ? null : synIdx.get(k);
                boolean maybe = n > 0 && n <= maxLen && n <= w.length && first[w[0] & 255];
                if (!maybe && syns == null) continue;
                String head = new String(w, 0, Math.min(n, w.length), "UTF-8");
                if (maybe && want.contains(fold(head))) add(out, fold(head), new Entry(head, head, off, size));
                if (syns != null) for (String sw : syns) add(out, fold(sw), new Entry(sw, head, off, size));
            }
        } finally {
            in.close();
        }
        return out;
    }
    private static void add(Map<String, List<Entry>> out, String key, Entry e) {
        List<Entry> l = out.get(key);
        if (l == null) out.put(key, l = new ArrayList<Entry>());
        if (l.size() < 8) l.add(e);
    }

    static String read(Book b, long off, int size) throws Exception {
        if (size <= 0 || size > 1 << 20) return null;
        byte[] buf;
        if (b.dict != null) buf = readAt(b.dict, off, size);
        else {
            buf = DictZip.read(b.dz, off, size);
            if (buf == null) {   // 不是 dictzip（没有分块表）的普通 gzip：整个解开一份
                File f = unpacked(b);
                if (f == null) throw new java.io.IOException("cannot unpack " + b.dz);
                buf = readAt(f, off, size);
            }
        }
        return render(b.sts, buf);
    }

    private static byte[] readAt(File f, long off, int size) throws Exception {
        RandomAccessFile r = new RandomAccessFile(f, "r");
        byte[] buf = new byte[size];
        try { r.seek(off); r.readFully(buf); } finally { r.close(); }
        return buf;
    }

    /** dictzip：gzip 头的 FEXTRA 里有 “RA” 分块表，每块单独压缩，按偏移只解开用到的块（不用先整个解压，PW 上几十 MB 的词典也是秒查）。 */
    static final class DictZip {
        final long dataStart;
        final int chunkLen;
        final long[] chunkOff;   // 每块在文件里的起点，最后多一个终点
        private DictZip(long dataStart, int chunkLen, long[] chunkOff) { this.dataStart = dataStart; this.chunkLen = chunkLen; this.chunkOff = chunkOff; }

        private static final Map<String, DictZip> CACHE = new HashMap<String, DictZip>();

        static synchronized DictZip of(File f) throws Exception {
            String key = f.getPath() + "|" + f.length() + "|" + f.lastModified();
            if (CACHE.containsKey(key)) return CACHE.get(key);
            DictZip z = parse(f);
            CACHE.put(key, z);
            return z;
        }

        /** 不是 dictzip 返回 null。 */
        static DictZip parse(File f) throws Exception {
            RandomAccessFile r = new RandomAccessFile(f, "r");
            try {
                byte[] h = new byte[10];
                r.readFully(h);
                if ((h[0] & 255) != 0x1f || (h[1] & 255) != 0x8b || h[2] != 8) return null;
                int flg = h[3] & 255;
                if ((flg & 4) == 0) return null;
                int xlen = r.read() | (r.read() << 8);
                byte[] x = new byte[xlen];
                r.readFully(x);
                int chlen = 0;
                int[] sizes = null;
                for (int p = 0; p + 4 <= xlen; ) {
                    int si1 = x[p] & 255, si2 = x[p + 1] & 255, len = (x[p + 2] & 255) | ((x[p + 3] & 255) << 8);
                    if (si1 == 'R' && si2 == 'A' && p + 4 + len <= xlen && len >= 6) {
                        int q = p + 4;
                        int ver = (x[q] & 255) | ((x[q + 1] & 255) << 8);
                        chlen = (x[q + 2] & 255) | ((x[q + 3] & 255) << 8);
                        int cnt = (x[q + 4] & 255) | ((x[q + 5] & 255) << 8);
                        if (ver != 1 || chlen <= 0 || 6 + 2 * cnt > len) return null;
                        sizes = new int[cnt];
                        for (int i = 0; i < cnt; i++) sizes[i] = (x[q + 6 + 2 * i] & 255) | ((x[q + 7 + 2 * i] & 255) << 8);
                        break;
                    }
                    p += 4 + len;
                }
                if (sizes == null) return null;
                if ((flg & 8) != 0) while (r.read() > 0) { }   // FNAME
                if ((flg & 16) != 0) while (r.read() > 0) { }  // FCOMMENT
                if ((flg & 2) != 0) { r.read(); r.read(); }   // FHCRC
                long start = r.getFilePointer();
                long[] offs = new long[sizes.length + 1];
                offs[0] = start;
                for (int i = 0; i < sizes.length; i++) offs[i + 1] = offs[i] + sizes[i];
                return new DictZip(start, chlen, offs);
            } finally { r.close(); }
        }

        /** 解开 [off, off+size)；不是 dictzip 返回 null。 */
        static byte[] read(File f, long off, int size) throws Exception {
            DictZip z = of(f);
            if (z == null) return null;
            int c0 = (int) (off / z.chunkLen), c1 = (int) ((off + size - 1) / z.chunkLen);
            if (c1 >= z.chunkOff.length - 1) throw new java.io.IOException("offset past end of " + f.getName());
            byte[] out = new byte[size];
            RandomAccessFile r = new RandomAccessFile(f, "r");
            try {
                byte[] plain = new byte[z.chunkLen];
                for (int c = c0; c <= c1; c++) {
                    byte[] comp = new byte[(int) (z.chunkOff[c + 1] - z.chunkOff[c])];
                    r.seek(z.chunkOff[c]);
                    r.readFully(comp);
                    Inflater inf = new Inflater(true);
                    int got = 0;
                    try {
                        inf.setInput(comp);
                        while (got < plain.length) {
                            int k = inf.inflate(plain, got, plain.length - got);
                            if (k == 0) { if (inf.finished() || inf.needsInput() || inf.needsDictionary()) break; }
                            got += k;
                        }
                    } finally { inf.end(); }
                    long cs = (long) c * z.chunkLen;
                    long from = Math.max(off, cs), to = Math.min(off + size, cs + got);
                    if (to <= from) throw new java.io.IOException("short chunk " + c + " in " + f.getName());
                    System.arraycopy(plain, (int) (from - cs), out, (int) (from - off), (int) (to - from));
                }
            } finally { r.close(); }
            return out;
        }
    }

    /** 普通 gzip 的 .dict.dz → .cache/xxx.dict（只做一次）。词典目录写不了（比如只读的文件夹）就放到应用自己的缓存目录。 */
    private static synchronized File unpacked(Book b) {
        String nm = b.dz.getName().replaceAll("(?i)\\.dict\\.dz$", "") + "-" + b.dz.length() + ".dict";
        String tmpdir = System.getProperty("java.io.tmpdir");
        File[] dirs = { new File(b.dz.getParentFile(), ".cache"), tmpdir == null ? null : new File(tmpdir, "dict") };
        for (File dir : dirs) {
            if (dir == null) continue;
            File out = new File(dir, nm);
            if (out.isFile()) return out;
        }
        for (File dir : dirs) {
            if (dir == null) continue;
            dir.mkdirs();
            File out = new File(dir, nm), tmp = new File(dir, nm + ".tmp");
            try {
                InputStream in = new GZIPInputStream(new BufferedInputStream(new FileInputStream(b.dz), 65536), 65536);
                FileOutputStream o = new FileOutputStream(tmp);
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                } finally { o.close(); in.close(); }
                if (tmp.renameTo(out)) return out;
            } catch (Throwable t) {
                // 换下一个目录
            }
            tmp.delete();
        }
        return null;
    }

    /** 词条数据 → 纯文字。sametypesequence 给了就按它排，没给就每段前面一个类型字母。 */
    static String render(String sts, byte[] d) throws Exception {
        StringBuilder sb = new StringBuilder();
        int p = 0;
        if (sts != null && sts.length() > 0) {
            for (int i = 0; i < sts.length() && p < d.length; i++) {
                char t = sts.charAt(i);
                boolean last = i == sts.length() - 1;
                int e = last ? d.length : indexOf(d, p);
                if (Character.isUpperCase(t)) { // 二进制段：前 4 字节是长度
                    if (last || p + 4 > d.length) break;
                    int len = ((d[p] & 255) << 24) | ((d[p + 1] & 255) << 16) | ((d[p + 2] & 255) << 8) | (d[p + 3] & 255);
                    p += 4 + len;
                    continue;
                }
                append(sb, t, new String(d, p, Math.max(0, e - p), "UTF-8"));
                p = e + 1;
            }
        } else {
            while (p < d.length) {
                char t = (char) d[p++];
                if (Character.isUpperCase(t)) {
                    if (p + 4 > d.length) break;
                    int len = ((d[p] & 255) << 24) | ((d[p + 1] & 255) << 16) | ((d[p + 2] & 255) << 8) | (d[p + 3] & 255);
                    p += 4 + len;
                    continue;
                }
                int e = indexOf(d, p);
                append(sb, t, new String(d, p, Math.max(0, e - p), "UTF-8"));
                p = e + 1;
            }
        }
        return sb.toString().trim();
    }

    private static int indexOf(byte[] d, int from) {
        for (int i = from; i < d.length; i++) if (d[i] == 0) return i;
        return d.length;
    }

    private static void append(StringBuilder sb, char type, String s) {
        if (type == 'h' || type == 'g' || type == 'x' || type == 'k') s = stripTags(s);
        if (type == 't') s = "[" + s + "]";
        if (type == 'r' || type == 'n') return;   // 资源文件列表 / WordNet 内部数据，不是给人看的
        if (s.trim().length() == 0) return;
        if (sb.length() > 0) sb.append('\n');
        sb.append(s.trim());
    }

    static String stripTags(String s) {
        s = s.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", "");
        s = s.replaceAll("(?i)<br\\s*/?>|</p>|</div>|</li>", "\n").replaceAll("(?s)<[^>]*>", "");
        s = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ").replace("&amp;", "&");
        return s.replaceAll("[ \\t]+\n", "\n").replaceAll("\n{3,}", "\n\n");
    }

    private static byte[] readSome(File f, int max) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] b = new byte[(int) Math.min(f.length(), max)];
            int n = 0, r;
            while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
            return n == b.length ? b : java.util.Arrays.copyOf(b, n);
        } finally { in.close(); }
    }
}
