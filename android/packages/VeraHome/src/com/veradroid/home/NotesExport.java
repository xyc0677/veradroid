package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 笔记导出框架（批 F，对标 KOReader exporter 插件）：一本书的划线 / 笔记 → 各种格式的文字。
 * 纯 Java（JVM 测试 NotesExportTest 做快照比对），不碰 Android：书名作者、章节名由 NotesHub 在设备上填好再交进来。
 *
 * 格式：md（Markdown，自动导出的那份）、html（可打印）、json、txt（纯文本）、clippings（Kindle My Clippings.txt）、
 * obsidian（每本书一个 md，YAML 头）、joplin（Markdown + Front Matter，Joplin“导入 › MD - Markdown + Front Matter”）、
 * logseq（大纲，属性块）、xmnote（纸间书摘 /send 接口的 JSON）。
 */
final class NotesExport {
    private NotesExport() { }

    static final String MD = "md", HTML = "html", JSON = "json", TXT = "txt", CLIPPINGS = "clippings",
        OBSIDIAN = "obsidian", JOPLIN = "joplin", LOGSEQ = "logseq", XMNOTE = "xmnote";
    /** 导出页里能选的文件格式（xmnote 只走推送） */
    static final String[] FILE_FORMATS = { MD, HTML, JSON, TXT, CLIPPINGS, OBSIDIAN, JOPLIN, LOGSEQ };

    static final class Item {
        int chapter;            // 第几章（从 0 起）；导入了但在书里没找到位置的是 -1
        String chapterTitle;    // 目录里的章节名；不知道是 null
        int start, end;
        String text = "", note = "";
        long time;              // 毫秒；0 = 不知道
        Item() { }
        Item(int chapter, String chapterTitle, int start, int end, String text, String note, long time) {
            this.chapter = chapter; this.chapterTitle = chapterTitle; this.start = start; this.end = end;
            this.text = text == null ? "" : text; this.note = note == null ? "" : note; this.time = time;
        }
        boolean hasNote() { return note != null && note.trim().length() > 0; }
    }

    static final class Book {
        String title = "", author = "", file = "";
        /** TXT 这种整本一章、又没有目录的：不写“第 N 章” */
        boolean noChapters;
        final List<Item> items = new ArrayList<Item>();
        Book() { }
        Book(String title, String author, String file) {
            this.title = title == null ? "" : title.trim(); this.author = author == null ? "" : author.trim(); this.file = file == null ? "" : file;
        }
        String shownTitle() { return title.length() > 0 ? title : "未命名书籍"; }
    }

    // ------------------------------------------------------------------ 文件名

    private static final String[] RESERVED = { "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9" };

    /**
     * 书名 → 文件名（不含扩展名）：Windows / FAT / Obsidian / Logseq 都能用。去掉 \ / : * ? " < > | 和控制字符，
     * Obsidian 链接里有特殊意义的 # ^ [ ] 换成 _，开头的点、结尾的点和空格去掉，Windows 保留名加 _，
     * 最长 80 个字（按码点截，不把表情字劈成两半）。空的用 fallback。
     */
    static String safeName(String title, String fallback) {
        String s = title == null ? "" : title;
        StringBuilder b = new StringBuilder(s.length());
        boolean lastUnderscore = false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            boolean bad = cp < 0x20 || cp == 0x7f || "\\/:*?\"<>|#^[]".indexOf(cp) >= 0 || (cp >= 0x80 && cp < 0xa0)
                || cp == 0x200b || cp == 0xfeff || cp == 0x2028 || cp == 0x2029;
            if (bad || Character.isWhitespace(cp)) {
                int rep = bad ? '_' : ' ';
                if (rep == '_' && lastUnderscore) continue;
                if (rep == ' ' && b.length() > 0 && b.charAt(b.length() - 1) == ' ') continue;
                b.append((char) rep);
                lastUnderscore = rep == '_';
            } else {
                b.appendCodePoint(cp);
                lastUnderscore = false;
            }
        }
        String r = b.toString().trim();
        while (r.startsWith(".") || r.startsWith("_") || r.startsWith(" ")) r = r.substring(1);
        while (r.endsWith(".") || r.endsWith(" ") || r.endsWith("_")) r = r.substring(0, r.length() - 1);
        if (r.codePointCount(0, r.length()) > 80) {
            r = r.substring(0, r.offsetByCodePoints(0, 80));
            while (r.endsWith(".") || r.endsWith(" ")) r = r.substring(0, r.length() - 1);
        }
        if (r.length() == 0) r = fallback == null || fallback.length() == 0 ? "book" : fallback;
        String up = r.toUpperCase(Locale.ROOT);
        int dot = up.indexOf('.');
        String stem = dot >= 0 ? up.substring(0, dot) : up;
        for (String x : RESERVED) if (x.equals(stem)) { r = r + "_"; break; }
        return r;
    }

    /** 扩展名 */
    static String ext(String fmt) {
        if (HTML.equals(fmt)) return ".html";
        if (JSON.equals(fmt) || XMNOTE.equals(fmt)) return ".json";
        if (TXT.equals(fmt) || CLIPPINGS.equals(fmt)) return ".txt";
        return ".md";
    }

    /** 一本书导出时的相对路径（Obsidian / Joplin / Logseq 各放一个子文件夹，正好整个文件夹拷进库里）。 */
    static String relPath(String fmt, Book b) {
        String n = safeName(b.shownTitle(), "book");
        if (OBSIDIAN.equals(fmt)) return "Obsidian/" + n + ".md";
        if (JOPLIN.equals(fmt)) return "Joplin/" + n + ".md";
        if (LOGSEQ.equals(fmt)) return "Logseq/pages/" + n + ".md";
        if (CLIPPINGS.equals(fmt)) return "Clippings/" + n + ".txt";
        return n + ext(fmt);
    }

    /** 这个格式是不是“全部书合成一个文件”（其余的每本书一个文件）。 */
    static boolean combined(String fmt) { return HTML.equals(fmt) || JSON.equals(fmt) || CLIPPINGS.equals(fmt); }

    /** 合成一个文件时的文件名 */
    static String combinedName(String fmt) {
        if (CLIPPINGS.equals(fmt)) return "My Clippings.txt";
        if (JSON.equals(fmt)) return "notes.json";
        return "全部笔记.html";
    }

    static String label(String fmt) {
        if (MD.equals(fmt)) return "Markdown";
        if (HTML.equals(fmt)) return "HTML（可打印）";
        if (JSON.equals(fmt)) return "JSON";
        if (TXT.equals(fmt)) return "纯文本";
        if (CLIPPINGS.equals(fmt)) return "Kindle My Clippings";
        if (OBSIDIAN.equals(fmt)) return "Obsidian";
        if (JOPLIN.equals(fmt)) return "Joplin";
        if (LOGSEQ.equals(fmt)) return "Logseq";
        if (XMNOTE.equals(fmt)) return "纸间书摘";
        return fmt;
    }

    // ------------------------------------------------------------------ 公共

    static String render(String fmt, Book b, long now, TimeZone tz) {
        if (HTML.equals(fmt)) return html(single(b), now, tz);
        if (JSON.equals(fmt)) return json(single(b), now, tz);
        if (TXT.equals(fmt)) return text(b, now, tz);
        if (CLIPPINGS.equals(fmt)) return clippings(single(b), tz);
        if (OBSIDIAN.equals(fmt)) return obsidian(b, now, tz);
        if (JOPLIN.equals(fmt)) return joplin(b, now, tz);
        if (LOGSEQ.equals(fmt)) return logseq(b, tz);
        if (XMNOTE.equals(fmt)) return xmnote(b);
        return markdown(b, now, tz);
    }

    static String renderAll(String fmt, List<Book> books, long now, TimeZone tz) {
        if (HTML.equals(fmt)) return html(books, now, tz);
        if (JSON.equals(fmt)) return json(books, now, tz);
        if (CLIPPINGS.equals(fmt)) return clippings(books, tz);
        StringBuilder sb = new StringBuilder();
        for (Book b : books) sb.append(render(fmt, b, now, tz)).append('\n');
        return sb.toString();
    }

    private static List<Book> single(Book b) { List<Book> l = new ArrayList<Book>(); l.add(b); return l; }

    private static SimpleDateFormat fmt(String p, TimeZone tz) {
        SimpleDateFormat f = new SimpleDateFormat(p, Locale.US);
        f.setTimeZone(tz == null ? TimeZone.getDefault() : tz);
        return f;
    }

    static String when(long ms, TimeZone tz) { return ms > 0 ? fmt("yyyy-MM-dd HH:mm", tz).format(new Date(ms)) : ""; }

    static String iso(long ms, TimeZone tz) {
        if (ms <= 0) return "";
        String s = fmt("yyyy-MM-dd'T'HH:mm:ssZ", tz).format(new Date(ms));
        return s.substring(0, s.length() - 2) + ":" + s.substring(s.length() - 2);   // +0800 → +08:00
    }

    /** 章节怎么称呼：目录里的名字；没有时“第 N 章”；导入了没对上位置的“未定位”；整本一章的 TXT 什么都不写。 */
    static String chapterLabel(Book b, Item e) {
        if (e.chapterTitle != null && e.chapterTitle.trim().length() > 0) return e.chapterTitle.trim();
        if (e.chapter < 0) return "未定位";
        if (b.noChapters) return "";
        return "第 " + (e.chapter + 1) + " 章";
    }

    private static int notes(Book b) { int n = 0; for (Item e : b.items) if (e.hasNote()) n++; return n; }

    private static String clean(String s) { return s == null ? "" : s.replace("\r\n", "\n").replace('\r', '\n').trim(); }

    // ------------------------------------------------------------------ Markdown

    static String markdown(Book b, long now, TimeZone tz) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(oneLine(b.shownTitle())).append("\n\n");
        if (b.author.length() > 0) sb.append("作者：").append(oneLine(b.author)).append("\n\n");
        sb.append("> 导出时间：").append(when(now, tz)).append(" · 共 ").append(b.items.size()).append(" 条高亮/笔记\n\n");
        String lastCh = null;
        for (int i = 0; i < b.items.size(); i++) {
            Item e = b.items.get(i);
            String ch = chapterLabel(b, e);
            if (ch.length() > 0 && !ch.equals(lastCh)) { sb.append("## ").append(oneLine(ch)).append("\n\n"); lastCh = ch; }
            sb.append("### ").append(i + 1).append('.');
            String ts = when(e.time, tz);
            if (ts.length() > 0) sb.append(' ').append(ts);
            sb.append("\n\n");
            for (String line : clean(e.text).split("\n", -1)) sb.append("> ").append(line.trim()).append("\n");
            sb.append("\n");
            if (e.hasNote()) sb.append("**笔记**：").append(clean(e.note).replace("\n", "  \n")).append("\n\n");
            sb.append("---\n\n");
        }
        return sb.toString();
    }

    private static String oneLine(String s) { return s == null ? "" : s.replace('\r', ' ').replace('\n', ' ').trim(); }

    // ------------------------------------------------------------------ HTML

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
            case '&': b.append("&amp;"); break;
            case '<': b.append("&lt;"); break;
            case '>': b.append("&gt;"); break;
            case '"': b.append("&quot;"); break;
            case '\'': b.append("&#39;"); break;
            default: b.append(c);
            }
        }
        return b.toString();
    }

    private static String escBr(String s) { return esc(clean(s)).replace("\n", "<br>\n"); }

    static String html(List<Book> books, long now, TimeZone tz) {
        String title = books.size() == 1 ? books.get(0).shownTitle() : "读书笔记";
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html>\n<html lang=\"zh\">\n<head>\n<meta charset=\"utf-8\">\n")
          .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
          .append("<title>").append(esc(title)).append("</title>\n<style>\n")
          .append("body{font-family:serif;max-width:46em;margin:2em auto;padding:0 1em;color:#000;line-height:1.6}\n")
          .append("h1{font-size:1.6em;margin:1.6em 0 .2em}h2{font-size:1.15em;margin:1.4em 0 .4em;border-bottom:1px solid #000}\n")
          .append(".meta{color:#444;font-size:.9em}.hl{margin:.8em 0;padding:.4em 0 .4em .9em;border-left:3px solid #000;page-break-inside:avoid}\n")
          .append(".note{margin:.3em 0 0;font-style:italic}.time{color:#555;font-size:.8em}\n")
          .append("@media print{body{margin:0;max-width:none}.book{page-break-before:always}.book:first-of-type{page-break-before:auto}}\n")
          .append("</style>\n</head>\n<body>\n");
        sb.append("<p class=\"meta\">导出时间：").append(esc(when(now, tz))).append("</p>\n");
        for (Book b : books) {
            sb.append("<section class=\"book\">\n<h1>").append(esc(b.shownTitle())).append("</h1>\n");
            sb.append("<p class=\"meta\">");
            if (b.author.length() > 0) sb.append(esc(b.author)).append(" · ");
            sb.append(b.items.size()).append(" 条划线，").append(notes(b)).append(" 条笔记</p>\n");
            String lastCh = null;
            for (Item e : b.items) {
                String ch = chapterLabel(b, e);
                if (ch.length() > 0 && !ch.equals(lastCh)) { sb.append("<h2>").append(esc(ch)).append("</h2>\n"); lastCh = ch; }
                sb.append("<div class=\"hl\"><div class=\"text\">").append(escBr(e.text)).append("</div>\n");
                if (e.hasNote()) sb.append("<p class=\"note\">").append(escBr(e.note)).append("</p>\n");
                String ts = when(e.time, tz);
                if (ts.length() > 0) sb.append("<div class=\"time\">").append(esc(ts)).append("</div>\n");
                sb.append("</div>\n");
            }
            sb.append("</section>\n");
        }
        sb.append("</body>\n</html>\n");
        return sb.toString();
    }

    // ------------------------------------------------------------------ JSON

    static String jstr(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder(s.length() + 8);
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
            case '"': b.append("\\\""); break;
            case '\\': b.append("\\\\"); break;
            case '\n': b.append("\\n"); break;
            case '\r': b.append("\\r"); break;
            case '\t': b.append("\\t"); break;
            case '\b': b.append("\\b"); break;
            case '\f': b.append("\\f"); break;
            default:
                if (c < 0x20 || c == 0x2028 || c == 0x2029) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    static String json(List<Book> books, long now, TimeZone tz) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"app\": \"VeraDroid\",\n  \"version\": 1,\n  \"exported\": ").append(jstr(iso(now, tz))).append(",\n  \"books\": [");
        for (int bi = 0; bi < books.size(); bi++) {
            Book b = books.get(bi);
            sb.append(bi == 0 ? "\n" : ",\n");
            sb.append("    {\n      \"title\": ").append(jstr(b.title)).append(",\n      \"author\": ").append(jstr(b.author))
              .append(",\n      \"file\": ").append(jstr(b.file)).append(",\n      \"highlights\": [");
            for (int i = 0; i < b.items.size(); i++) {
                Item e = b.items.get(i);
                sb.append(i == 0 ? "\n" : ",\n");
                sb.append("        {\"chapter\": ").append(e.chapter + 1)
                  .append(", \"chapter_title\": ").append(jstr(chapterLabel(b, e)))
                  .append(", \"start\": ").append(e.start).append(", \"end\": ").append(e.end)
                  .append(", \"text\": ").append(jstr(clean(e.text)))
                  .append(", \"note\": ").append(jstr(clean(e.note)))
                  .append(", \"time\": ").append(e.time > 0 ? e.time / 1000 : 0)
                  .append(", \"datetime\": ").append(jstr(iso(e.time, tz))).append('}');
            }
            sb.append(b.items.isEmpty() ? "]\n    }" : "\n      ]\n    }");
        }
        sb.append(books.isEmpty() ? "]\n}\n" : "\n  ]\n}\n");
        return sb.toString();
    }

    // ------------------------------------------------------------------ 纯文本

    static String text(Book b, long now, TimeZone tz) {
        StringBuilder sb = new StringBuilder();
        sb.append(b.shownTitle()).append('\n');
        if (b.author.length() > 0) sb.append(b.author).append('\n');
        sb.append("导出时间：").append(when(now, tz)).append(" · 共 ").append(b.items.size()).append(" 条\n\n");
        for (Item e : b.items) {
            String ch = chapterLabel(b, e), ts = when(e.time, tz);
            StringBuilder head = new StringBuilder();
            if (ch.length() > 0) head.append(ch);
            if (ts.length() > 0) { if (head.length() > 0) head.append(" · "); head.append(ts); }
            if (head.length() > 0) sb.append('[').append(head).append("]\n");
            sb.append(clean(e.text)).append('\n');
            if (e.hasNote()) sb.append("笔记：").append(clean(e.note)).append('\n');
            sb.append('\n');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ Kindle My Clippings.txt

    /**
     * Kindle 英文固件的样子（Readwise、Clippings.io、KOReader 都认）：“书名 (作者)”、“- Your Highlight on page N | Location a-b | Added on …”、
     * 空行、正文、“==========”。page 写章节号，Location 写章内字符位置；笔记是紧跟着的一条 Your Note，位置 = 划线末尾（导回来能挂上）。
     * 行尾用 CRLF，跟 Kindle 一样。
     */
    static String clippings(List<Book> books, TimeZone tz) {
        SimpleDateFormat f = fmt("EEEE, MMMM d, yyyy h:mm:ss a", tz);
        StringBuilder sb = new StringBuilder();
        String nl = "\r\n";
        for (Book b : books) {
            String head = oneLine(b.shownTitle()) + " (" + (b.author.length() > 0 ? oneLine(b.author) : "Unknown") + ")";
            for (Item e : b.items) {
                String added = e.time > 0 ? " | Added on " + f.format(new Date(e.time)) : "";
                String page = e.chapter >= 0 ? "page " + (e.chapter + 1) + " | " : "";
                sb.append(head).append(nl)
                  .append("- Your Highlight on ").append(page).append("Location ").append(e.start + 1).append('-').append(Math.max(e.start + 1, e.end)).append(added).append(nl)
                  .append(nl).append(clean(e.text).replace("\n", nl)).append(nl).append("==========").append(nl);
                if (e.hasNote()) {
                    sb.append(head).append(nl)
                      .append("- Your Note on ").append(page).append("Location ").append(Math.max(e.start + 1, e.end)).append(added).append(nl)
                      .append(nl).append(clean(e.note).replace("\n", nl)).append(nl).append("==========").append(nl);
                }
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ Obsidian / Joplin / Logseq

    /** YAML 双引号字符串 */
    static String yq(String s) {
        String t = oneLine(s);
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '"' || c == '\\') b.append('\\');
            if (c == '\t') { b.append("\\t"); continue; }
            b.append(c);
        }
        return b.append('"').toString();
    }

    private static long firstTime(Book b) { long t = 0; for (Item e : b.items) if (e.time > 0 && (t == 0 || e.time < t)) t = e.time; return t; }
    private static long lastTime(Book b) { long t = 0; for (Item e : b.items) if (e.time > t) t = e.time; return t; }

    /** Obsidian：YAML 头（书名、作者、条数、时间、标签）+ 按章节分组的引用块；笔记接在引用下面。 */
    static String obsidian(Book b, long now, TimeZone tz) {
        StringBuilder sb = new StringBuilder();
        sb.append("---\n");
        sb.append("title: ").append(yq(b.shownTitle())).append('\n');
        if (b.author.length() > 0) sb.append("author: ").append(yq(b.author)).append('\n');
        sb.append("source: VeraDroid\n");
        sb.append("highlights: ").append(b.items.size()).append('\n');
        long ft = firstTime(b);
        if (ft > 0) sb.append("created: ").append(iso(ft, tz)).append('\n');
        sb.append("exported: ").append(iso(now, tz)).append('\n');
        sb.append("tags:\n  - book\n  - highlights\n");
        sb.append("---\n\n");
        sb.append("# ").append(oneLine(b.shownTitle())).append("\n");
        String lastCh = null;
        for (Item e : b.items) {
            String ch = chapterLabel(b, e);
            if (ch.length() > 0 && !ch.equals(lastCh)) { sb.append("\n## ").append(oneLine(ch)).append("\n"); lastCh = ch; }
            sb.append('\n');
            for (String line : clean(e.text).split("\n", -1)) sb.append("> ").append(line.trim()).append('\n');
            String ts = when(e.time, tz);
            if (ts.length() > 0) sb.append(">\n> — ").append(ts).append('\n');
            if (e.hasNote()) sb.append('\n').append(clean(e.note)).append('\n');
        }
        return sb.toString();
    }

    /** Joplin“MD - Markdown + Front Matter”导入：title / author / created / updated / tags；正文不再重复书名。 */
    static String joplin(Book b, long now, TimeZone tz) {
        StringBuilder sb = new StringBuilder();
        sb.append("---\n");
        sb.append("title: ").append(yq(b.shownTitle())).append('\n');
        if (b.author.length() > 0) sb.append("author: ").append(yq(b.author)).append('\n');
        long ft = firstTime(b), lt = lastTime(b);
        sb.append("created: ").append(iso(ft > 0 ? ft : now, tz)).append('\n');
        sb.append("updated: ").append(iso(lt > 0 ? lt : now, tz)).append('\n');
        sb.append("tags:\n  - 读书笔记\n");
        sb.append("---\n\n");
        sb.append(joplinBody(b, tz));
        return sb.toString();
    }

    /** Joplin 笔记正文（API 推送和文件导出共用）。 */
    static String joplinBody(Book b, TimeZone tz) {
        StringBuilder sb = new StringBuilder();
        if (b.author.length() > 0) sb.append("作者：").append(oneLine(b.author)).append("\n\n");
        String lastCh = null;
        for (Item e : b.items) {
            String ch = chapterLabel(b, e);
            if (ch.length() > 0 && !ch.equals(lastCh)) { sb.append("## ").append(oneLine(ch)).append("\n\n"); lastCh = ch; }
            for (String line : clean(e.text).split("\n", -1)) sb.append("> ").append(line.trim()).append('\n');
            sb.append('\n');
            if (e.hasNote()) sb.append(clean(e.note)).append("\n\n");
            String ts = when(e.time, tz);
            if (ts.length() > 0) sb.append("*").append(ts).append("*\n\n");
        }
        return sb.toString();
    }

    /** Logseq：页属性（title::、author::、tags::），每条划线一个大块，笔记是它下面的子块。 */
    static String logseq(Book b, TimeZone tz) {
        StringBuilder sb = new StringBuilder();
        sb.append("title:: ").append(oneLine(b.shownTitle()).replace("::", ":")).append('\n');
        if (b.author.length() > 0) sb.append("author:: ").append(oneLine(b.author).replace("::", ":")).append('\n');
        sb.append("source:: VeraDroid\ntags:: 读书笔记\n\n");
        String lastCh = null;
        for (Item e : b.items) {
            String ch = chapterLabel(b, e);
            String ind = "";
            if (ch.length() > 0) {
                if (!ch.equals(lastCh)) { sb.append("- ## ").append(oneLine(ch)).append('\n'); lastCh = ch; }
                ind = "\t";
            }
            String[] lines = clean(e.text).split("\n", -1);
            sb.append(ind).append("- > ").append(lines[0].trim()).append('\n');
            for (int i = 1; i < lines.length; i++) sb.append(ind).append("  > ").append(lines[i].trim()).append('\n');
            String ts = when(e.time, tz);
            if (ts.length() > 0) sb.append(ind).append("  time:: ").append(ts).append('\n');
            if (e.hasNote()) {
                String[] nl = clean(e.note).split("\n", -1);
                sb.append(ind).append("\t- ").append(nl[0].trim()).append('\n');
                for (int i = 1; i < nl.length; i++) sb.append(ind).append("\t  ").append(nl[i].trim()).append('\n');
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ 纸间书摘（XMnote）

    /** 纸间书摘“导入书摘”局域网接口 POST http://IP:8080/send 的请求体（字段跟 KOReader exporter 的 xmnote 目标一样）。 */
    static String xmnote(Book b) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"title\":").append(jstr(b.shownTitle())).append(",\"author\":").append(jstr(b.author))
          .append(",\"type\":1,\"locationUnit\":1,\"source\":\"VeraDroid\",\"entries\":[");
        for (int i = 0; i < b.items.size(); i++) {
            Item e = b.items.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"text\":").append(jstr(clean(e.text))).append(",\"note\":").append(jstr(clean(e.note)))
              .append(",\"chapter\":").append(jstr(chapterLabel(b, e)));
            if (e.chapter >= 0) sb.append(",\"page\":").append(e.chapter + 1);
            sb.append(",\"time\":").append(e.time > 0 ? e.time / 1000 : 0).append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    // ------------------------------------------------------------------ zip

    /** 若干 {相对路径, 内容} 打成 zip（文件名 UTF-8）。 */
    static byte[] zip(List<String[]> files) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        ZipOutputStream z = new ZipOutputStream(bo);
        try {
            for (String[] f : files) {
                z.putNextEntry(new ZipEntry(f[0]));
                z.write(f[1].getBytes("UTF-8"));
                z.closeEntry();
            }
        } finally { z.close(); }
        return bo.toByteArray();
    }

    /** 选了几种格式、若干本书：要写出的全部文件 {相对路径, 内容}（同名的书自动加 (2)）。 */
    static List<String[]> files(List<String> fmts, List<Book> books, long now, TimeZone tz) {
        List<String[]> out = new ArrayList<String[]>();
        for (String fmt : fmts) {
            if (combined(fmt)) {
                if (!books.isEmpty()) out.add(new String[] { combinedName(fmt), renderAll(fmt, books, now, tz) });
                continue;
            }
            java.util.Set<String> used = new java.util.HashSet<String>();
            for (Book b : books) {
                String p = relPath(fmt, b);
                String key = p.toLowerCase(Locale.ROOT);
                if (used.contains(key)) {
                    int dot = p.lastIndexOf('.');
                    for (int n = 2; ; n++) {
                        String q = p.substring(0, dot) + " (" + n + ")" + p.substring(dot);
                        if (!used.contains(q.toLowerCase(Locale.ROOT))) { p = q; key = q.toLowerCase(Locale.ROOT); break; }
                    }
                }
                used.add(key);
                out.add(new String[] { p, render(fmt, b, now, tz) });
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ Memos / flomo 一条一条发的内容

    /** 一条划线发到 Memos / flomo 的正文：原文、笔记、出处、标签。 */
    static String memo(Book b, Item e) {
        StringBuilder sb = new StringBuilder();
        sb.append(clean(e.text));
        if (e.hasNote()) sb.append("\n\n").append(clean(e.note));
        sb.append("\n\n——《").append(oneLine(b.shownTitle())).append('》');
        if (b.author.length() > 0) sb.append(' ').append(oneLine(b.author));
        String ch = chapterLabel(b, e);
        if (ch.length() > 0 && e.chapter >= 0) sb.append(" · ").append(oneLine(ch));
        sb.append(" #读书笔记");
        return sb.toString();
    }
}
