package com.veradroid.home;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 内置阅读器多认的文字格式（D1）：HTML、Markdown、FB2、DOCX、ODT、MHT、UMD、RTF、ZIP 里的书。
 *
 * 做法：全部在内存里转成“简单 XHTML 章节”，交给 EPUB / MOBI 用的同一条管线（Epub.parseChapter → nameTitles → buildToc），
 * 所以标题层级（生成目录）、段落、插图（整页 / 行内）、注释弹框、书内链接都一次到位；阅读页按 MOBI 那一支处理（整本读进来、按章节号 + 字符位置续读）。
 * 粗体 / 斜体（R41）：中间 XHTML 里写成 &lt;vd-b&gt; / &lt;vd-i&gt;（Epub.ZB / ZI）：parseChapter 只记样式的位置，标签本身不占字
 * （普通的 &lt;b&gt; 会被 stripHtml 换成一个空格，中文句子中间多出空格、续读位置也会变）。文字和以前不写标签时一模一样。
 *
 * 插图：DOCX / ODT 本身是 zip，图片的 src 就是 zip 里的文件名，Epub.readBytes 照常读；FB2（base64 的 &lt;binary&gt;）、MHT（MIME 分段）、
 * HTML / Markdown（旁边磁盘上的图片）、UMD 封面、ZIP 里的书由这里通过 Epub.extraRes 提供。
 *
 * 纯 Java（tests-jvm 直接测），不引第三方库、不用 native。
 */
final class Docs {
    private Docs() { }

    static {
        Epub.extraRes = new Epub.ResSource() {
            @Override public byte[] read(File f, String name, int maxBytes) { return resource(f, name, maxBytes); }
        };
    }

    // ------------------------------------------------------------------ 认格式

    /** 能用内置阅读器打开的“文档”类（含不进书库的 HTML、普通 .zip）。 */
    static boolean isDoc(String name) {
        String n = name.toLowerCase(Locale.US);
        return n.endsWith(".html") || n.endsWith(".htm") || n.endsWith(".xhtml") || n.endsWith(".md") || n.endsWith(".markdown") || n.endsWith(".fb2")
            || isRich(n);
    }

    /** 走“转成 XHTML 章节”这一支的格式（阅读页 load() 里和 MOBI 同一个分支）。 */
    static boolean isRich(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        return n.endsWith(".html") || n.endsWith(".htm") || n.endsWith(".xhtml") || n.endsWith(".md") || n.endsWith(".markdown")
            || n.endsWith(".fb2") || n.endsWith(".docx") || n.endsWith(".docm") || n.endsWith(".odt")
            || n.endsWith(".mht") || n.endsWith(".mhtml") || n.endsWith(".umd") || n.endsWith(".rtf") || n.endsWith(".zip");
    }

    /** 整本读进来（后台线程调）。读不出来抛 Exception，消息是给读者看的一句话。 */
    static Epub.Book load(File f) throws Exception {
        String n = f.getName().toLowerCase(Locale.US);
        if (n.endsWith(".zip")) return ZipBook.load(f);
        if (n.endsWith(".docx") || n.endsWith(".docm")) return OfficeDoc.docx(f);
        if (n.endsWith(".odt")) return OfficeDoc.odt(f);
        if (n.endsWith(".umd")) return Umd.load(f);
        if (n.endsWith(".rtf")) return Rtf.load(f);
        if (n.endsWith(".mht") || n.endsWith(".mhtml")) return mht(f);
        if (n.endsWith(".fb2")) return fb2Book(readText(f, MAX_DOC_BYTES), base(f.getName()));
        if (n.endsWith(".md") || n.endsWith(".markdown")) return htmlBook(mdHtml(readText(f, MAX_DOC_BYTES)), base(f.getName()));
        if (n.endsWith(".txt")) return txtBook(readText(f, MAX_DOC_BYTES), base(f.getName()));
        return htmlBook(readText(f, MAX_DOC_BYTES), base(f.getName()));
    }

    /** HTML / FB2 / Markdown / TXT 这种整个读进内存的文件最多多大（和 TXT 的下限一样按 32 MB 封顶）。 */
    static final long MAX_DOC_BYTES = 32L * 1024 * 1024;

    /** 中间 XHTML 写不写粗斜体（见类注释）。写的是不占位置的 &lt;vd-b&gt; / &lt;vd-i&gt;。 */
    static final boolean STYLE_TAGS = true;
    static final String B_ON = "<" + Epub.ZB + ">", B_OFF = "</" + Epub.ZB + ">", I_ON = "<" + Epub.ZI + ">", I_OFF = "</" + Epub.ZI + ">";

    static String base(String n) { int d = n.lastIndexOf('.'); return d > 0 ? n.substring(0, d) : n; }

    static byte[] readBytes(File f, long max) throws IOException {
        long len = f.length();
        if (len > max) throw new IOException("文件太大（超过 " + (max / (1024 * 1024)) + " MB），内存放不下");
        byte[] b = new byte[(int) len];
        InputStream in = new FileInputStream(f);
        int got = 0;
        try { while (got < b.length) { int r = in.read(b, got, b.length - got); if (r < 0) break; got += r; } } finally { in.close(); }
        if (got < b.length) { byte[] c = new byte[got]; System.arraycopy(b, 0, c, 0, got); b = c; }
        return b;
    }

    static String readText(File f, long max) throws IOException {
        byte[] b = readBytes(f, max);
        return Epub.decodeText(b, b.length);
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            String r = c == '&' ? "&amp;" : c == '<' ? "&lt;" : c == '>' ? "&gt;" : c == '"' ? "&quot;" : null;
            if (r == null) { if (b != null) b.append(c); continue; }
            if (b == null) { b = new StringBuilder(s.length() + 16); b.append(s, 0, i); }
            b.append(r);
        }
        return b == null ? s : b.toString();
    }

    // ------------------------------------------------------------------ 章节拼装（所有格式共用）

    /**
     * 把一块一块的 XHTML 拼成章节：遇到一级 / 二级标题（或“第X章”一类的段落）另起一章（阅读页上就是另起一页），
     * 一章太长（CHUNK 字）在段落边界切开，免得几百万字一章解析时内存翻几倍。全书超过 Epub.MAX_CHARS 字后面不读（truncated）。
     */
    static final class Builder {
        final Epub.Book book = new Epub.Book();
        final Epub.MetadataBudget budget;
        private final String prefix;
        private StringBuilder cur = new StringBuilder();
        private boolean sawHeading;
        private boolean body;       // 这一章从上次切开以来有没有正文（只有标题的不切：标题后面紧跟的小标题和它在同一页）
        private long total;
        boolean stop;
        String title = "";
        /** 注释（DOCX 脚注 / 尾注、ODT 注释、FB2 notes）：全书末尾单独一章。 */
        final StringBuilder notes = new StringBuilder();
        String notesTitle = "注释";
        static final int CHUNK = 512 * 1024;
        int splitLevel = 2;

        Builder(String prefix) {
            this.prefix = prefix;
            boolean low = Runtime.getRuntime().maxMemory() > 0 && Runtime.getRuntime().maxMemory() <= 128L * 1024 * 1024;
            budget = low ? new Epub.MetadataBudget(32768, 2 * 1024 * 1024) : new Epub.MetadataBudget(131072, 8 * 1024 * 1024);
        }

        /** 一个块：html 是完整的块元素；level 1~6 = 标题级别，0 = 段落；plain = 段落的纯文字（判断“第X章”用，可以是 null）。 */
        void block(String html, int level, String plain) {
            if (stop) return;
            // “第X章”一类的段落只在全书还没见过标题样式时当章节头（用了标题样式的文档，正文段落以“第二章……”开头不算）
            boolean split = level >= 1 && level <= splitLevel
                || level == 0 && !sawHeading && plain != null && plain.length() <= 40 && plain.indexOf('\n') < 0 && Epub.patLevel(plain.trim()) > 0;
            if (level > 0) sawHeading = true;
            if (split && body) flush();
            else if (cur.length() > CHUNK && level == 0) flush();
            cur.append(html).append('\n');
            if (level == 0) body = true;
        }

        /** 一段没有块结构的 HTML（HTML / Markdown 文件按标题切好的一片）。 */
        void raw(String html) { if (stop) return; flush(); cur.append(html); body = true; flush(); }

        void flush() {
            if (cur.length() == 0) return;
            String html = cur.toString();
            cur = new StringBuilder();
            body = false;
            add(Epub.parseChapter(html, String.format(Locale.US, "%s%04d.html", prefix, book.chapters.size()), budget));
        }

        /** 一章已经解析好的文字（UMD / TXT：不经过 HTML）。 */
        void add(Epub.Chapter c) {
            if (stop || c == null || c.text == null) return;
            if (c.text.trim().length() == 0 && c.imgs.isEmpty()) return;
            if (c.entry == null) c.entry = String.format(Locale.US, "%s%04d.html", prefix, book.chapters.size());
            if (total + c.text.length() > Epub.MAX_CHARS) {
                book.truncated = true;
                stop = true;
                if (!book.chapters.isEmpty()) return;
                Mobi.trimChapter(c, (int) Math.max(1024L, Epub.MAX_CHARS - total));
            }
            total += c.text.length();
            c.title = c.title == null ? "" : c.title;
            book.chapters.add(c);
        }

        long chars() { return total + cur.length(); }

        Epub.Book finish() throws Exception {
            flush();
            int notesAt = -1;
            if (notes.length() > 0 && !stop) {
                body = true;
                flush();
                notesAt = book.chapters.size();
                cur.append("<h2>").append(esc(notesTitle)).append("</h2>\n").append(notes);
                notes.setLength(0);
                flush();
                if (book.chapters.size() == notesAt) notesAt = -1;
            }
            book.metadataLimited = budget.limited;
            if (book.chapters.isEmpty()) throw new Exception("这本书里没有读得出来的文字");
            fixLinks(book.chapters);
            List<String> raw = new ArrayList<String>();
            boolean given = false;
            for (Epub.Chapter c : book.chapters) { raw.add(c.title == null ? "" : c.title); given |= c.title != null && c.title.length() > 0; }
            List<String> keep = new ArrayList<String>(raw);
            Epub.nameTitles(book.chapters, raw, title);
            if (given) for (int i = 0; i < keep.size(); i++) if (keep.get(i).length() > 0) book.chapters.get(i).title = keep.get(i);
            Epub.buildToc(book, null, null);
            if (notesAt >= 0) {   // 注释那一章在目录最后单独一条（不管正文标题用的是哪一级）
                boolean has = false;
                for (Epub.TocItem t : book.toc) if (t.chapter == notesAt) has = true;
                if (!has) book.toc.add(new Epub.TocItem(notesTitle, 0, notesAt, 0));
            }
            return book;
        }
    }

    /** “#id” 链接指向别的章（FB2 / DOCX 的注释在全书末尾）：改成那一章的 entry#id。 */
    static void fixLinks(List<Epub.Chapter> chs) {
        Map<String, String> where = new HashMap<String, String>();
        for (Epub.Chapter c : chs) for (String id : c.ids.keySet()) if (!where.containsKey(id)) where.put(id, c.entry);
        for (Epub.Chapter c : chs) for (Epub.Link k : c.links) {
            int h = k.target.indexOf('#');
            if (h < 0) continue;
            String file = k.target.substring(0, h), frag = k.target.substring(h + 1);
            if (!file.equals(c.entry) || c.ids.containsKey(frag)) continue;
            String e = where.get(frag);
            if (e != null) k.target = e + "#" + frag;
        }
    }

    // ------------------------------------------------------------------ HTML / Markdown / TXT

    private static final Pattern P_BODY = Pattern.compile("(?is)<body\\b[^>]*>");
    private static final Pattern P_HEAD12 = Pattern.compile("(?i)<h[12]\\b");
    private static final Pattern P_TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");

    /** 一个 HTML 文件 → 书：有两个以上 h1 / h2 就按它们切成章（每章另起一页），太长的在 &lt;/p&gt; 处切开。 */
    static Epub.Book htmlBook(String html, String fallbackTitle) throws Exception {
        Builder b = new Builder("h");
        Matcher tm = P_TITLE.matcher(html.length() > 65536 ? html.substring(0, 65536) : html);
        if (tm.find()) b.title = Epub.clean(Epub.htmlToText(tm.group(1).replaceAll("<[^>]+>", " ")));
        if (b.title.length() == 0) b.title = fallbackTitle;
        Matcher bm = P_BODY.matcher(html);
        int start = bm.find() ? bm.end() : 0;
        List<Integer> cuts = new ArrayList<Integer>();
        Matcher hm = P_HEAD12.matcher(html);
        hm.region(start, html.length());
        while (hm.find()) cuts.add(hm.start());
        int from = start;
        if (cuts.size() >= 2) {
            for (int at : cuts) {
                if (at > from && hasBody(html, from, at)) { piece(b, html, from, at); from = at; }   // 只有标题（书名 + 第一章）的不单独成一章
                if (b.stop) break;
            }
        }
        if (!b.stop) piece(b, html, from, html.length());
        return b.finish();
    }

    private static final Pattern P_HEADING_EL = Pattern.compile("(?is)<h[1-6]\\b.*?</h[1-6]\\s*>");

    /** html[from, to) 里除了标题还有没有字 / 图。 */
    static boolean hasBody(String html, int from, int to) {
        String s = html.substring(from, Math.min(to, from + 65536));
        if (s.matches("(?is).*<img\\b.*")) return true;
        s = P_HEADING_EL.matcher(s).replaceAll(" ");
        s = s.replaceAll("(?is)<(script|style|head)\\b.*?</\\1\\s*>", " ").replaceAll("<[^>]*>", " ");
        return Epub.htmlToText(s).trim().length() > 0;
    }

    private static void piece(Builder b, String html, int from, int to) {
        while (from < to && !b.stop) {
            int end = to;
            if (to - from > Builder.CHUNK) {
                int p = html.indexOf("</p>", from + Builder.CHUNK);
                if (p < 0 || p >= to) p = html.indexOf("</P>", from + Builder.CHUNK);
                end = p > 0 && p < to ? p + 4 : to;
            }
            b.raw(html.substring(from, end));
            from = end;
        }
    }

    /** TXT（ZIP 里的）：按“第X章”切章（Epub.txtToc 的规则），每章不经 HTML 直接成章节。 */
    static Epub.Book txtBook(String text, String title) throws Exception {
        text = text.replace("\r\n", "\n").replace('\r', '\n').replace(Epub.IMG, ' ').replace(Epub.INL, ' ');
        text = text.replaceAll("\\n(?:[ \\t\\u3000]*\\n){2,}", "\n\n");
        Builder b = new Builder("t");
        b.title = title;
        Epub.Chapter all = new Epub.Chapter();
        all.text = text;
        Epub.txtToc(all);   // 填 all.heads
        List<int[]> heads = new ArrayList<int[]>();
        for (int[] h : all.heads) if (h[1] >= Epub.PAT_VOLUME) heads.add(h);
        if (heads.size() < 3) { all.heads = heads; b.add(all); return b.finish(); }
        int prev = 0;
        for (int i = 0; i <= heads.size() && !b.stop; i++) {
            int at = i < heads.size() ? heads.get(i)[0] : text.length();
            if (at > prev) {
                String part = text.substring(prev, at);
                int lead = 0;
                while (lead < part.length() && Character.isWhitespace(part.charAt(lead))) lead++;
                Epub.Chapter c = new Epub.Chapter();
                c.text = trimEnd(part.substring(lead));
                List<int[]> hs = new ArrayList<int[]>();
                if (i > 0) hs.add(new int[] { 0, heads.get(i - 1)[1] });
                c.heads = hs;
                b.add(c);
            }
            prev = at;
        }
        return b.finish();
    }

    static String trimEnd(String s) { int n = s.length(); while (n > 0 && Character.isWhitespace(s.charAt(n - 1))) n--; return s.substring(0, n); }

    // Markdown → 简单 HTML：标题、段落、粗斜体、图片、引用、列表、代码块（每行一段）、表格（一行一段，格子用 | 隔开）
    private static final Pattern P_MD_IMG = Pattern.compile("!\\[([^\\]]*)\\]\\(\\s*<?([^)\\s>]+)>?(?:\\s+[\"'][^\"']*[\"'])?\\s*\\)");
    private static final Pattern P_MD_LINK = Pattern.compile("\\[([^\\]]+)\\]\\([^)]*\\)");
    private static final Pattern P_MD_BOLD = Pattern.compile("(\\*\\*|__)(?=\\S)(.+?)(?<=\\S)\\1");
    private static final Pattern P_MD_CODE = Pattern.compile("`([^`]+)`");
    private static final Pattern P_MD_DEL = Pattern.compile("~~(?=\\S)(.+?)(?<=\\S)~~");

    static String mdHtml(String s) {
        StringBuilder out = new StringBuilder(s.length() + s.length() / 4);
        out.append("<html><body>\n");
        String[] lines = s.replace("\r", "").split("\n", -1);
        boolean code = false, front = lines.length > 0 && lines[0].trim().equals("---");
        StringBuilder para = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (front) { if (i > 0 && (l.trim().equals("---") || l.trim().equals("..."))) front = false; continue; }   // 开头的 YAML 信息块
            String t = l.trim();
            if (t.startsWith("```") || t.startsWith("~~~")) { endPara(out, para); code = !code; continue; }
            if (code) { out.append("<p>").append(esc(l.replace("\t", "    "))).append("</p>\n"); continue; }
            if (t.length() == 0) { endPara(out, para); continue; }
            if (t.matches("^(-{3,}|\\*{3,}|_{3,})$")) { endPara(out, para); out.append("<p>* * *</p>\n"); continue; }
            if (t.startsWith("#")) {
                int lv = 0;
                while (lv < t.length() && t.charAt(lv) == '#') lv++;
                if (lv <= 6 && (lv == t.length() || t.charAt(lv) == ' ')) {
                    endPara(out, para);
                    String h = t.substring(lv).trim().replaceFirst("\\s*#+$", "");
                    out.append("<h").append(lv).append('>').append(inline(h)).append("</h").append(lv).append(">\n");
                    continue;
                }
            }
            // Setext 标题：下一行全是 === / ---
            if (i + 1 < lines.length && para.length() == 0 && lines[i + 1].trim().matches("^(=+|-+)$") && lines[i + 1].trim().length() >= 2 && !t.startsWith("|")) {
                int lv = lines[i + 1].trim().charAt(0) == '=' ? 1 : 2;
                out.append("<h").append(lv).append('>').append(inline(t)).append("</h").append(lv).append(">\n");
                i++;
                continue;
            }
            if (t.startsWith(">")) { endPara(out, para); out.append("<blockquote><p>").append(inline(t.replaceFirst("^>+\\s?", ""))).append("</p></blockquote>\n"); continue; }
            if (t.matches("^[-*+]\\s+.*")) { endPara(out, para); out.append("<p>· ").append(inline(t.replaceFirst("^[-*+]\\s+", ""))).append("</p>\n"); continue; }
            if (t.matches("^\\d+[.)]\\s+.*")) { endPara(out, para); out.append("<p>").append(inline(t.replaceFirst("^(\\d+)[.)]\\s+", "$1. "))).append("</p>\n"); continue; }
            if (t.startsWith("|")) {
                endPara(out, para);
                if (t.matches("^[|\\-: ]+$")) continue;   // 表头分隔行
                String row = t.replaceAll("^\\|", "").replaceAll("\\|$", "");
                StringBuilder r = new StringBuilder();
                for (String cell : row.split("\\|", -1)) { if (r.length() > 0) r.append(" | "); r.append(inline(cell.trim())); }
                out.append("<p>").append(r).append("</p>\n");
                continue;
            }
            boolean hard = l.endsWith("  ");
            if (para.length() > 0) {
                char a = para.charAt(para.length() - 1), c0 = t.charAt(0);
                if (!(cjk(a) && cjk(c0)) && a != '>') para.append(' ');
            }
            para.append(inline(t));
            if (hard) para.append("<br/>");
        }
        endPara(out, para);
        out.append("</body></html>");
        return out.toString();
    }

    private static boolean cjk(char c) { return c >= 0x2E80 && c <= 0x9FFF || c >= 0xF900 && c <= 0xFAFF || c >= 0xFF00 && c <= 0xFFEF || c >= 0x3000 && c <= 0x303F; }

    private static void endPara(StringBuilder out, StringBuilder para) {
        if (para.length() == 0) return;
        out.append("<p>").append(para).append("</p>\n");
        para.setLength(0);
    }

    private static String inline(String t) {
        // 原文里的 HTML 标签留着（Markdown 允许内嵌 HTML），单独的 & 不用转
        Matcher m = P_MD_IMG.matcher(t);
        StringBuffer sb = new StringBuffer();
        while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement("<img src=\"" + esc(m.group(2)) + "\" alt=\"" + esc(m.group(1)) + "\"/>"));
        m.appendTail(sb);
        t = sb.toString();
        t = P_MD_LINK.matcher(t).replaceAll("$1");
        t = P_MD_CODE.matcher(t).replaceAll("$1");
        t = P_MD_BOLD.matcher(t).replaceAll(STYLE_TAGS ? B_ON + "$2" + B_OFF : "$2");
        t = P_MD_DEL.matcher(t).replaceAll("$1");
        // 斜体只认 *x*（_ 在文件名、变量名里太常见），而且不在 <img …> 标签里面
        // 不用 \w：Android（ICU）的 \w 包括汉字，“和*斜体*，”会认不出来；JVM 的 \w 只有 ASCII
        if (t.indexOf('*') >= 0) t = P_MD_STAR.matcher(t).replaceAll(STYLE_TAGS ? I_ON + "$1" + I_OFF : "$1");
        return t;
    }

    private static final Pattern P_MD_STAR = Pattern.compile("(?<![A-Za-z0-9_*])\\*(?=\\S)([^*]+?)(?<=\\S)\\*(?![A-Za-z0-9_*])");

    // ------------------------------------------------------------------ FB2

    /** FB2 → 书：section 套几层就是几级标题（顶层 section 另起一章），注释 body 放在全书末尾，图片是 &lt;binary&gt;。 */
    static Epub.Book fb2Book(String xml, String fallbackTitle) throws Exception {
        Builder b = new Builder("f");
        String[] info = fb2Info(xml.length() > 65536 ? xml.substring(0, 65536) : xml);
        b.title = info[0].length() > 0 ? info[0] : fallbackTitle;
        XmlScan x = new XmlScan(new StringReader(xml));
        xml = null;
        int depth = 0;                  // section 层数
        boolean inDesc = false, notesBody = false, inTitle = false, inBinary = false;
        int bodies = 0;
        StringBuilder p = null;         // 正在拼的段落（inline HTML）
        StringBuilder plain = null;
        StringBuilder titleHtml = null, titlePlain = null;
        String pendingId = null;
        String coverId = null;
        boolean inCoverpage = false;
        List<String> rowCells = null;
        StringBuilder cell = null;
        List<Boolean> aStack = new ArrayList<Boolean>();
        int ev;
        while ((ev = x.next()) != XmlScan.END && !b.stop) {
            String n = XmlScan.local(x.name).toLowerCase(Locale.US);
            if (ev == XmlScan.OPEN) {
                if (inBinary) continue;
                if (n.equals("binary")) { inBinary = !x.empty; continue; }
                if (n.equals("description")) { inDesc = true; continue; }
                if (inDesc) {
                    if (n.equals("coverpage")) inCoverpage = true;
                    else if (inCoverpage && n.equals("image") && coverId == null) { String h = href(x.attrs); if (h != null && h.startsWith("#")) coverId = h.substring(1); }
                    continue;
                }
                if (n.equals("body")) {
                    bodies++;
                    notesBody = bodies > 1;   // 第二个 body 起是注释（name="notes" / "comments"，没写名字的也当注释）
                    if (bodies == 1 && coverId != null) b.block("<p><img src=\"fb2/" + esc(coverId) + "\"/></p>", 0, null);
                    continue;
                }
                if (n.equals("section")) {
                    depth++;
                    String id = x.attr("id");
                    if (notesBody) b.notes.append("<aside").append(id != null ? " id=\"" + esc(id) + "\"" : "").append(" class=\"footnote\">");
                    else if (id != null) pendingId = id;
                    continue;
                }
                if (n.equals("title")) { inTitle = true; titleHtml = new StringBuilder(); titlePlain = new StringBuilder(); continue; }
                if (n.equals("tr")) { rowCells = new ArrayList<String>(); continue; }
                if ((n.equals("td") || n.equals("th")) && rowCells != null) { cell = new StringBuilder(); continue; }
                if (n.equals("p") || n.equals("v") || n.equals("subtitle") || n.equals("text-author")) {
                    p = new StringBuilder(); plain = new StringBuilder();
                    String id = x.attr("id");
                    if (id != null) p.append("<a id=\"").append(esc(id)).append("\"></a>");
                    continue;
                }
                StringBuilder tgt = cell != null ? cell : p != null ? p : null;
                if (n.equals("emphasis")) { if (tgt != null && STYLE_TAGS) tgt.append(I_ON); continue; }
                if (n.equals("strong")) { if (tgt != null && STYLE_TAGS) tgt.append(B_ON); continue; }
                if (n.equals("a")) {
                    String h = href(x.attrs);
                    if (tgt != null && h != null && h.startsWith("#")) { tgt.append("<a href=\"").append(esc(h)).append("\" class=\"").append("note".equalsIgnoreCase(x.attr("type")) ? "noteref" : "link").append("\">"); aStack.add(Boolean.TRUE); }
                    else aStack.add(Boolean.FALSE);
                    continue;
                }
                if (n.equals("image")) {
                    String h = href(x.attrs);
                    if (h == null || !h.startsWith("#")) continue;
                    String img = "<img src=\"fb2/" + esc(h.substring(1)) + "\"/>";
                    if (tgt != null) tgt.append(img);
                    else if (notesBody) b.notes.append("<p>").append(img).append("</p>");
                    else b.block("<p>" + img + "</p>", 0, null);
                    continue;
                }
                if (n.equals("empty-line")) { if (p == null && !notesBody && !inTitle) b.block("<p>\u00a0</p>", 0, null); continue; }
                continue;
            }
            if (ev == XmlScan.CLOSE) {
                if (n.equals("binary")) { inBinary = false; continue; }
                if (inBinary) continue;
                if (n.equals("description")) { inDesc = false; inCoverpage = false; continue; }
                if (inDesc) { if (n.equals("coverpage")) inCoverpage = false; continue; }
                if (n.equals("section")) { depth = Math.max(0, depth - 1); if (notesBody) b.notes.append("</aside>\n"); continue; }
                if (n.equals("body")) { notesBody = false; continue; }
                if (n.equals("title") && inTitle) {
                    inTitle = false;
                    String h = titleHtml.toString().trim(), pl = Epub.clean(titlePlain.toString());
                    titleHtml = null; titlePlain = null;
                    if (pl.length() == 0) continue;
                    if (notesBody) {
                        if (depth == 0) b.notesTitle = pl;
                        else b.notes.append("<p><b>").append(h).append("</b></p>");
                        continue;
                    }
                    int lv = Math.min(6, depth + 1);
                    String idAttr = pendingId != null ? " id=\"" + esc(pendingId) + "\"" : "";
                    pendingId = null;
                    b.block("<h" + lv + idAttr + ">" + h + "</h" + lv + ">", lv, pl);
                    continue;
                }
                if ((n.equals("td") || n.equals("th")) && cell != null) { rowCells.add(cell.toString().trim()); cell = null; continue; }
                if (n.equals("tr") && rowCells != null) {
                    StringBuilder r = new StringBuilder();
                    for (String c : rowCells) { if (r.length() > 0) r.append(" | "); r.append(c); }
                    rowCells = null;
                    if (r.length() > 0) { if (notesBody) b.notes.append("<p>").append(r).append("</p>"); else b.block("<p>" + r + "</p>", 0, null); }
                    continue;
                }
                if (n.equals("p") || n.equals("v") || n.equals("subtitle") || n.equals("text-author")) {
                    if (p == null) continue;
                    String h = p.toString(), pl = plain.toString();
                    p = null; plain = null;
                    if (inTitle) { if (titleHtml.length() > 0) { titleHtml.append(' '); titlePlain.append(' '); } titleHtml.append(h); titlePlain.append(pl); continue; }
                    if (pendingId != null) { h = "<a id=\"" + esc(pendingId) + "\"></a>" + h; pendingId = null; }
                    if (notesBody) b.notes.append("<p>").append(h).append("</p>");
                    else b.block("<p>" + h + "</p>", 0, pl);
                    continue;
                }
                StringBuilder tgt = cell != null ? cell : p;
                if (tgt == null) continue;
                if (n.equals("emphasis")) { if (STYLE_TAGS) tgt.append(I_OFF); }
                else if (n.equals("strong")) { if (STYLE_TAGS) tgt.append(B_OFF); }
                else if (n.equals("a")) { if (!aStack.isEmpty() && aStack.remove(aStack.size() - 1)) tgt.append("</a>"); }
                continue;
            }
            if (ev == XmlScan.TEXT) {
                if (inBinary || inDesc) continue;
                String t = x.text;
                if (cell != null) { cell.append(esc(t.replace('\n', ' '))); continue; }
                if (p != null) { p.append(esc(t.replace('\n', ' '))); plain.append(t); continue; }
                if (inTitle && t.trim().length() > 0) { titleHtml.append(esc(t)); titlePlain.append(t); }
            }
        }
        if (p != null && plain.length() > 0) b.block("<p>" + p + "</p>", 0, plain.toString());
        return b.finish();
    }

    private static String href(String attrs) {
        Matcher m = P_HREF.matcher(attrs);
        return m.find() ? XmlScan.decode(m.group(1) != null ? m.group(1) : m.group(2)) : null;
    }
    private static final Pattern P_HREF = Pattern.compile("(?:^|\\s)(?:[\\w-]+:)?href\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");

    /** FB2 的书名 / 作者（书库显示用）。{书名, 作者}，没有就是空串。 */
    static String[] fb2Info(String head) {
        String title = first(head, "(?is)<book-title\\b[^>]*>(.*?)</book-title>");
        String ti = first0(head, "(?is)<title-info\\b[^>]*>(.*?)</title-info>");
        String au = first0(ti.length() > 0 ? ti : head, "(?is)<author\\b[^>]*>(.*?)</author>");
        String fn = first(au, "(?is)<first-name\\b[^>]*>(.*?)</first-name>");
        String mn = first(au, "(?is)<middle-name\\b[^>]*>(.*?)</middle-name>");
        String ln = first(au, "(?is)<last-name\\b[^>]*>(.*?)</last-name>");
        String nick = first(au, "(?is)<nickname\\b[^>]*>(.*?)</nickname>");
        String a = (fn + " " + mn + " " + ln).replaceAll("\\s+", " ").trim();
        // 中文名：姓在前、不加空格（和 BookMeta.fb2 一样）
        if (a.length() > 0 && allCjk(a.replace(" ", ""))) a = (ln + mn + fn).replace(" ", "");
        if (a.length() == 0) a = nick;
        return new String[] { title, a };
    }
    private static boolean allCjk(String s) { for (int i = 0; i < s.length(); i++) if (s.charAt(i) < 0x2E80) return false; return true; }
    private static String first0(String s, String re) { Matcher m = Pattern.compile(re).matcher(s); return m.find() ? m.group(1) : ""; }
    private static String first(String s, String re) {
        Matcher m = Pattern.compile(re).matcher(s);
        return m.find() ? Epub.clean(Epub.htmlToText(m.group(1).replaceAll("<[^>]*>", ""))).trim() : "";
    }

    /** FB2 里 id 的那张 &lt;binary&gt;（base64 解码后）。在字节里找（base64 是 ASCII，GBK / UTF-8 的 FB2 都一样）。 */
    static byte[] fb2Binary(byte[] b, String id, int maxBytes) {
        int from = 0;
        byte[] tag = ascii("<binary");
        while (true) {
            int at = indexOf(b, tag, from, b.length);
            if (at < 0) return null;
            int gt = indexOf(b, ascii(">"), at, Math.min(b.length, at + 4096));
            if (gt < 0) return null;
            String head = new String(b, at, gt - at, Charset.forName("ISO-8859-1"));
            String got = XmlScan.attr(head.substring(7), "id");
            if (id.equals(got) || id.equals(utf8(got))) {
                int end = indexOf(b, ascii("</"), gt, b.length);
                if (end < 0) end = b.length;
                return base64(b, gt + 1, end, maxBytes);
            }
            from = gt;
        }
    }

    private static String utf8(String iso) {
        if (iso == null) return null;
        try { return new String(iso.getBytes("ISO-8859-1"), "UTF-8"); } catch (Exception e) { return iso; }
    }

    static byte[] ascii(String s) { try { return s.getBytes("ISO-8859-1"); } catch (Exception e) { return new byte[0]; } }

    static int indexOf(byte[] b, byte[] pat, int from, int to) {
        if (pat.length == 0) return from;
        outer:
        for (int i = Math.max(0, from); i <= to - pat.length; i++) {
            for (int k = 0; k < pat.length; k++) if (b[i + k] != pat[k]) continue outer;
            return i;
        }
        return -1;
    }

    /** 宽松的 base64：跳过空白和不认识的字符，坏了就返回读到的部分。 */
    static byte[] base64(byte[] b, int from, int to, int maxBytes) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(Math.max(16, (to - from) * 3 / 4));
        int acc = 0, bits = 0;
        for (int i = from; i < to; i++) {
            int c = b[i] & 0xff, v;
            if (c >= 'A' && c <= 'Z') v = c - 'A';
            else if (c >= 'a' && c <= 'z') v = c - 'a' + 26;
            else if (c >= '0' && c <= '9') v = c - '0' + 52;
            else if (c == '+' || c == '-') v = 62;
            else if (c == '/' || c == '_') v = 63;
            else if (c == '=') break;
            else continue;
            acc = acc << 6 | v; bits += 6;
            if (bits >= 8) { bits -= 8; out.write(acc >> bits & 0xff); if (out.size() > maxBytes) return null; }
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ MHT（网页存档：MIME 多部分，HTML + 内嵌图片）

    static final class MimePart { int hs, bs, be; String type = "", charset, cte = "", location, cid; }

    /** MIME 分段：每段的头和正文在 b 里的位置。不是 multipart 时整个文件一段。 */
    static List<MimePart> mimeParts(byte[] b) {
        List<MimePart> out = new ArrayList<MimePart>();
        int he = headerEnd(b, 0);
        String top = new String(b, 0, he < 0 ? Math.min(b.length, 8192) : he, Charset.forName("ISO-8859-1"));
        Map<String, String> th = headers(top);
        String ct = th.containsKey("content-type") ? th.get("content-type") : "";
        String boundary = param(ct, "boundary");
        int bodyStart = he < 0 ? 0 : skipBlank(b, he);
        if (boundary == null) {
            MimePart p = part(th, 0, bodyStart, b.length);
            out.add(p);
            return out;
        }
        byte[] delim = ascii("--" + boundary);
        int at = indexOf(b, delim, bodyStart, b.length);
        while (at >= 0) {
            int ls = lineEnd(b, at);
            if (at + delim.length + 1 < b.length && b[at + delim.length] == '-' && b[at + delim.length + 1] == '-') break;   // 结束分隔线
            int next = indexOf(b, delim, ls, b.length);
            int end = next < 0 ? b.length : next;
            int phe = headerEnd(b, ls);
            if (phe < 0 || phe > end) { at = next; continue; }
            Map<String, String> ph = headers(new String(b, ls, phe - ls, Charset.forName("ISO-8859-1")));
            int bs = skipBlank(b, phe);
            int be = end;
            while (be > bs && (b[be - 1] == '\n' || b[be - 1] == '\r')) be--;
            out.add(part(ph, ls, bs, be));
            at = next;
        }
        return out;
    }

    private static MimePart part(Map<String, String> h, int hs, int bs, int be) {
        MimePart p = new MimePart();
        p.hs = hs; p.bs = bs; p.be = be;
        String ct = h.containsKey("content-type") ? h.get("content-type") : "text/html";
        int semi = ct.indexOf(';');
        p.type = (semi >= 0 ? ct.substring(0, semi) : ct).trim().toLowerCase(Locale.US);
        p.charset = param(ct, "charset");
        p.cte = h.containsKey("content-transfer-encoding") ? h.get("content-transfer-encoding").trim().toLowerCase(Locale.US) : "";
        p.location = h.get("content-location");
        if (p.location != null) p.location = p.location.trim();
        String cid = h.get("content-id");
        if (cid != null) p.cid = cid.trim().replaceAll("^<|>$", "");
        return p;
    }

    private static int lineEnd(byte[] b, int from) { int i = from; while (i < b.length && b[i] != '\n') i++; return Math.min(b.length, i + 1); }
    private static int skipBlank(byte[] b, int at) { return at; }

    /** 头部结束的位置（空行之后的第一个字节）；没有返回 -1。 */
    private static int headerEnd(byte[] b, int from) {
        for (int i = from; i < b.length - 1; i++) {
            if (b[i] == '\n' && b[i + 1] == '\n') return i + 2;
            if (b[i] == '\n' && b[i + 1] == '\r' && i + 2 < b.length && b[i + 2] == '\n') return i + 3;
            if (i - from > 64 * 1024) return -1;
        }
        return -1;
    }

    static Map<String, String> headers(String s) {
        Map<String, String> h = new HashMap<String, String>();
        String key = null;
        StringBuilder val = new StringBuilder();
        for (String line : s.replace("\r", "").split("\n")) {
            if (line.length() == 0) continue;
            if ((line.charAt(0) == ' ' || line.charAt(0) == '\t') && key != null) { val.append(' ').append(line.trim()); continue; }
            if (key != null && !h.containsKey(key)) h.put(key, val.toString().trim());
            int c = line.indexOf(':');
            if (c <= 0) { key = null; continue; }
            key = line.substring(0, c).trim().toLowerCase(Locale.US);
            val.setLength(0);
            val.append(line.substring(c + 1));
        }
        if (key != null && !h.containsKey(key)) h.put(key, val.toString().trim());
        return h;
    }

    static String param(String header, String name) {
        if (header == null) return null;
        Matcher m = Pattern.compile("(?i)(?:^|;)\\s*" + name + "\\s*=\\s*(?:\"([^\"]*)\"|([^;\\s]+))").matcher(header);
        return m.find() ? (m.group(1) != null ? m.group(1) : m.group(2)) : null;
    }

    static byte[] partBytes(byte[] b, MimePart p, int maxBytes) {
        if ("base64".equals(p.cte)) return base64(b, p.bs, p.be, maxBytes);
        if ("quoted-printable".equals(p.cte)) return qp(b, p.bs, p.be);
        int n = Math.min(p.be - p.bs, maxBytes);
        byte[] r = new byte[Math.max(0, n)];
        System.arraycopy(b, p.bs, r, 0, r.length);
        return r;
    }

    static byte[] qp(byte[] b, int from, int to) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(to - from);
        for (int i = from; i < to; i++) {
            int c = b[i] & 0xff;
            if (c == '=') {
                if (i + 1 < to && (b[i + 1] == '\n')) { i += 1; continue; }
                if (i + 2 < to && b[i + 1] == '\r' && b[i + 2] == '\n') { i += 2; continue; }
                if (i + 2 < to) {
                    int h = Character.digit(b[i + 1], 16), l = Character.digit(b[i + 2], 16);
                    if (h >= 0 && l >= 0) { out.write(h * 16 + l); i += 2; continue; }
                }
            }
            out.write(c);
        }
        return out.toByteArray();
    }

    /** MHT 里的主 HTML（第一个 text/html 段）。 */
    static int mainPart(List<MimePart> parts) {
        for (int i = 0; i < parts.size(); i++) if (parts.get(i).type.equals("text/html")) return i;
        for (int i = 0; i < parts.size(); i++) if (parts.get(i).type.startsWith("text/")) return i;
        return parts.isEmpty() ? -1 : 0;
    }

    static String partText(byte[] b, MimePart p) {
        byte[] d = partBytes(b, p, Integer.MAX_VALUE);
        if (p.charset != null) {
            try { return new String(d, Charset.forName(p.charset.trim())); } catch (Throwable ignored) { }
        }
        return Epub.decodeText(d, d.length);
    }

    private static final Pattern P_IMG_TAG = Pattern.compile("(?is)<img\\b[^>]*>");
    private static final Pattern P_SRC = Pattern.compile("(?is)(\\ssrc\\s*=\\s*)(\"[^\"]*\"|'[^']*'|[^\\s>]+)");

    static Epub.Book mht(File f) throws Exception {
        byte[] b = readBytes(f, 64L * 1024 * 1024);
        List<MimePart> parts = mimeParts(b);
        int mi = mainPart(parts);
        if (mi < 0) throw new Exception("这个网页存档里没有网页");
        MimePart main = parts.get(mi);
        String html = partText(b, main);
        Map<String, String> top = headers(new String(b, 0, Math.min(b.length, 8192), Charset.forName("ISO-8859-1")));
        // 图片地址换成 mht/<段号>（相对地址按主网页的 Content-Location 解析；cid: 按 Content-ID）
        Matcher m = P_IMG_TAG.matcher(html);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String tag = m.group();
            Matcher s = P_SRC.matcher(tag);
            if (s.find()) {
                String src = XmlScan.decode(s.group(2).replaceAll("^[\"']|[\"']$", "").trim());
                int idx = findPart(parts, src, main.location);
                if (idx >= 0) tag = tag.substring(0, s.start()) + s.group(1) + "\"mht/" + idx + "\"" + tag.substring(s.end());
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(tag));
        }
        m.appendTail(sb);
        String fallback = mimeWords(top.get("subject"));
        b = null;
        return htmlBook(sb.toString(), fallback != null && fallback.length() > 0 ? fallback : base(f.getName()));
    }

    static int findPart(List<MimePart> parts, String src, String baseUrl) {
        if (src.regionMatches(true, 0, "cid:", 0, 4)) {
            String id = src.substring(4);
            for (int i = 0; i < parts.size(); i++) if (id.equals(parts.get(i).cid)) return i;
            return -1;
        }
        String abs = resolveUrl(baseUrl, src);
        for (int i = 0; i < parts.size(); i++) { String l = parts.get(i).location; if (l != null && (l.equals(abs) || l.equals(src))) return i; }
        // 退一步：文件名一样（存档工具改过目录的）
        String tail = src.replaceAll("[?#].*$", "");
        tail = tail.substring(tail.lastIndexOf('/') + 1);
        if (tail.length() > 0) for (int i = 0; i < parts.size(); i++) { String l = parts.get(i).location; if (l != null && l.replaceAll("[?#].*$", "").endsWith("/" + tail)) return i; }
        return -1;
    }

    static String resolveUrl(String base, String rel) {
        if (base == null || rel.matches("(?i)^[a-z][a-z0-9+.-]*:.*")) return rel;
        try { return new java.net.URI(base).resolve(new java.net.URI(rel.replace(" ", "%20"))).toString(); } catch (Exception e) { return rel; }
    }

    /** 邮件头里的 =?utf-8?B?…?= / =?gbk?Q?…?=。 */
    static String mimeWords(String s) {
        if (s == null) return null;
        Matcher m = Pattern.compile("=\\?([^?]+)\\?([BbQq])\\?([^?]*)\\?=").matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String r = m.group();
            try {
                byte[] raw = ascii(m.group(3));
                byte[] d = m.group(2).equalsIgnoreCase("B") ? base64(raw, 0, raw.length, 1 << 20) : qp(ascii(m.group(3).replace('_', ' ')), 0, raw.length);
                r = new String(d, Charset.forName(m.group(1)));
            } catch (Throwable ignored) { }
            m.appendReplacement(sb, Matcher.quoteReplacement(r));
        }
        m.appendTail(sb);
        return sb.toString().replaceAll("\\?=\\s+=\\?", "").trim();
    }

    // ------------------------------------------------------------------ 插图（Epub.readBytes 先问这里）

    /** 最近一本 MHT / FB2 的原始字节（翻到插图时不用每张都重读文件）：只留一本。 */
    private static File lastFile;
    private static long lastLen, lastMod;
    private static java.lang.ref.SoftReference<byte[]> lastBytes;
    private static List<MimePart> lastParts;

    private static synchronized byte[] cachedBytes(File f, long max) throws IOException {
        byte[] b = lastBytes == null ? null : lastBytes.get();
        if (b != null && f.equals(lastFile) && f.length() == lastLen && f.lastModified() == lastMod) return b;
        b = readBytes(f, max);
        lastFile = f; lastLen = f.length(); lastMod = f.lastModified();
        lastBytes = new java.lang.ref.SoftReference<byte[]>(b);
        lastParts = null;
        return b;
    }

    /** 这几种格式的插图由这里给；别的（EPUB、MOBI、DOCX / ODT 的 zip 条目）返回 null，Epub.readBytes 照旧读。 */
    static byte[] resource(File f, String name, int maxBytes) {
        if (f == null || name == null) return null;
        String n = f.getName().toLowerCase(Locale.US);
        try {
            if (n.endsWith(".zip")) return ZipBook.resource(f, name, maxBytes);
            if (n.endsWith(".fb2") && name.startsWith("fb2/")) {
                return fb2Binary(cachedBytes(f, MAX_DOC_BYTES), name.substring(4), maxBytes);
            }
            if ((n.endsWith(".mht") || n.endsWith(".mhtml")) && name.startsWith("mht/")) {
                byte[] b = cachedBytes(f, 64L * 1024 * 1024);
                List<MimePart> parts;
                synchronized (Docs.class) { if (lastParts == null) lastParts = mimeParts(b); parts = lastParts; }
                int i = Integer.parseInt(name.substring(4));
                if (i < 0 || i >= parts.size()) return null;
                byte[] d = partBytes(b, parts.get(i), maxBytes);
                return d != null && d.length <= maxBytes ? d : null;
            }
            if (n.endsWith(".umd") && name.equals("umd/cover")) return Umd.cover(f, maxBytes);
            if (n.endsWith(".html") || n.endsWith(".htm") || n.endsWith(".xhtml") || n.endsWith(".md") || n.endsWith(".markdown")) {
                // 网页 / Markdown 旁边磁盘上的图片：只认这个文件所在目录（及子目录）里的
                File dir = f.getAbsoluteFile().getParentFile();
                if (dir == null) return null;
                File img = new File(dir, Epub.pctDecode(name));
                String cd = dir.getCanonicalPath(), ci = img.getCanonicalPath();
                if (!ci.startsWith(cd + File.separator) || !img.isFile() || img.length() > maxBytes) return null;
                return readBytes(img, maxBytes);
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /** 封面图（书库缩略图）：FB2 的 coverpage、UMD 的封面。没有返回 null。 */
    static byte[] cover(File f, int maxBytes) {
        String n = f.getName().toLowerCase(Locale.US);
        try {
            if (n.endsWith(".umd")) return Umd.cover(f, maxBytes);
            if (n.endsWith(".fb2")) {
                if (f.length() > MAX_DOC_BYTES) return null;
                byte[] b = readBytes(f, MAX_DOC_BYTES);
                String head = new String(b, 0, Math.min(b.length, 65536), Charset.forName("ISO-8859-1"));
                Matcher m = Pattern.compile("(?is)<coverpage\\b.*?</coverpage>").matcher(head);
                if (!m.find()) return null;
                String h = href(m.group().replaceAll("(?s)^.*?<[\\w:]*image\\b", " "));
                return h != null && h.startsWith("#") ? fb2Binary(b, h.substring(1), maxBytes) : null;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    static boolean hasCover(String name) { String n = name.toLowerCase(Locale.US); return n.endsWith(".umd") || n.endsWith(".fb2"); }

    // ------------------------------------------------------------------ 以前的“转纯文字”（还留着：别处可能用；阅读页不再走这条）

    /** 按扩展名转换；不认识的原样返回（TXT）。 */
    static String convert(String name, String raw) {
        String n = name.toLowerCase(Locale.US);
        try {
            if (n.endsWith(".fb2")) return tidy(html(fb2(raw)));
            if (n.endsWith(".md") || n.endsWith(".markdown")) return tidy(html(mdHtml(raw)));
            if (n.endsWith(".html") || n.endsWith(".htm") || n.endsWith(".xhtml")) return tidy(html(raw));
        } catch (Throwable ignored) { }
        return raw;
    }

    private static final Pattern P_DROP = Pattern.compile("(?is)<(script|style|head|binary|svg)\\b.*?</\\1\\s*>");
    private static final Pattern P_COMMENT = Pattern.compile("(?s)<!--.*?-->");
    private static final Pattern P_BREAK = Pattern.compile("(?i)<\\s*(br|hr)\\b[^>]*>");
    private static final Pattern P_BLOCK_END = Pattern.compile("(?i)</\\s*(p|div|h[1-6]|li|tr|blockquote|section|article|pre|table|ul|ol|dd|dt|title|subtitle|stanza|poem|epigraph|cite)\\s*>");
    private static final Pattern P_BLOCK_START = Pattern.compile("(?i)<\\s*(p|div|h[1-6]|tr|blockquote|section|article|pre|table|title|subtitle|epigraph)\\b[^>]*>");
    private static final Pattern P_LI = Pattern.compile("(?i)<\\s*li\\b[^>]*>");
    private static final Pattern P_IMG = Pattern.compile("(?i)<\\s*img\\b[^>]*?(?:alt\\s*=\\s*\"([^\"]*)\")?[^>]*>");
    private static final Pattern P_TAG = Pattern.compile("(?s)<[^>]*>");

    static String html(String s) {
        s = P_COMMENT.matcher(s).replaceAll("");
        s = P_DROP.matcher(s).replaceAll("");
        s = s.replace("\r", "").replace('\n', ' ').replace('\t', ' ');
        s = P_BREAK.matcher(s).replaceAll("\n");
        s = P_BLOCK_START.matcher(s).replaceAll("\n\n");
        s = P_BLOCK_END.matcher(s).replaceAll("\n\n");
        s = P_LI.matcher(s).replaceAll("\n· ");
        Matcher m = P_IMG.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String alt = m.group(1);
            m.appendReplacement(sb, Matcher.quoteReplacement(alt != null && alt.trim().length() > 0 ? "［图：" + alt.trim() + "］" : ""));
        }
        m.appendTail(sb);
        s = P_TAG.matcher(sb.toString()).replaceAll("");
        return Epub.htmlToText(s);
    }

    private static final Pattern P_FB2_TITLE = Pattern.compile("(?is)<title\\b[^>]*>(.*?)</title\\s*>");
    private static final Pattern P_FB2_DESC = Pattern.compile("(?is)<description\\b.*?</description\\s*>");

    static String fb2(String s) {
        s = P_FB2_DESC.matcher(s).replaceAll("");
        Matcher m = P_FB2_TITLE.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String t = P_TAG.matcher(m.group(1).replaceAll("(?i)</p\\s*>", " ")).replaceAll("").trim();
            m.appendReplacement(sb, Matcher.quoteReplacement("<p>" + t + "</p>"));
        }
        m.appendTail(sb);
        return sb.toString().replaceAll("(?i)<empty-line\\s*/>", "<br/>");
    }

    private static String tidy(String s) {
        StringBuilder b = new StringBuilder(s.length());
        int blank = 0;
        for (String l : s.split("\n", -1)) {
            String t = l.replaceAll("[ \\u00A0]{2,}", " ").trim();
            if (t.length() == 0) { if (++blank <= 1 && b.length() > 0) b.append('\n'); continue; }
            blank = 0;
            b.append(t).append('\n');
        }
        return b.toString().trim();
    }
}
