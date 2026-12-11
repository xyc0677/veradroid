package com.veradroid.home;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 内置阅读器多认的几种“纯文字”格式：HTML 网页、Markdown、FB2（俄系电子书常用的 XML）。
 * 都转成和 TXT 一样的纯文字（段落之间空一行、标题单独一行），交给 TXT 那一套排版、分页、找“第X章”目录。
 */
final class Docs {
    private Docs() { }

    static boolean isDoc(String name) {
        String n = name.toLowerCase(Locale.US);
        return n.endsWith(".html") || n.endsWith(".htm") || n.endsWith(".xhtml") || n.endsWith(".md") || n.endsWith(".markdown") || n.endsWith(".fb2");
    }

    /** 按扩展名转换；不认识的原样返回（TXT）。 */
    static String convert(String name, String raw) {
        String n = name.toLowerCase(Locale.US);
        try {
            if (n.endsWith(".fb2")) return tidy(html(fb2(raw)));
            if (n.endsWith(".md") || n.endsWith(".markdown")) return tidy(md(raw));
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
        // HTML 里的换行只是空白（<pre> 除外，这里不区分，按空白处理）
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

    // FB2：<title> 是章节标题（里面套 <p>），<empty-line/> 是空行；正文只取 <body>（注释 body 也取，排在后面）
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

    /** FB2 的书名 / 作者（书库显示用）。{书名, 作者}，没有就是空串。 */
    static String[] fb2Info(String head) {
        String title = first(head, "(?is)<book-title\\b[^>]*>(.*?)</book-title>");
        String fn = first(head, "(?is)<author\\b[^>]*>.*?<first-name\\b[^>]*>(.*?)</first-name>");
        String ln = first(head, "(?is)<author\\b[^>]*>.*?<last-name\\b[^>]*>(.*?)</last-name>");
        return new String[] { title, (fn + " " + ln).trim() };
    }
    private static String first(String s, String re) {
        Matcher m = Pattern.compile(re).matcher(s);
        return m.find() ? Epub.htmlToText(P_TAG.matcher(m.group(1)).replaceAll("")).trim() : "";
    }

    // Markdown：去掉标记，留下文字；标题单独成段，代码块原样，链接留文字，图片留说明
    private static final Pattern P_MD_IMG = Pattern.compile("!\\[([^\\]]*)\\]\\([^)]*\\)");
    private static final Pattern P_MD_LINK = Pattern.compile("\\[([^\\]]+)\\]\\([^)]*\\)");
    private static final Pattern P_MD_EMPH = Pattern.compile("(\\*\\*|__|\\*|_|~~|`)(?=\\S)(.+?)(?<=\\S)\\1");

    static String md(String s) {
        StringBuilder out = new StringBuilder(s.length());
        String[] lines = s.replace("\r", "").split("\n", -1);
        boolean code = false, front = lines.length > 0 && lines[0].trim().equals("---");
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (front) { if (i > 0 && l.trim().equals("---")) front = false; continue; }   // 开头的 YAML 信息块
            if (l.trim().startsWith("```") || l.trim().startsWith("~~~")) { code = !code; out.append('\n'); continue; }
            if (code) { out.append(l).append('\n'); continue; }
            String t = l.trim();
            if (t.matches("^(-{3,}|\\*{3,}|_{3,})$")) { out.append('\n'); continue; }
            if (t.startsWith("#")) {
                t = t.replaceFirst("^#{1,6}\\s*", "").replaceFirst("\\s*#+$", "");
                out.append('\n').append(inline(t)).append("\n\n");
                continue;
            }
            if (t.startsWith(">")) t = t.replaceFirst("^>+\\s?", "");
            t = t.replaceFirst("^[-*+]\\s+", "· ").replaceFirst("^(\\d+)[.)]\\s+", "$1. ");
            if (t.startsWith("|")) t = t.replaceAll("\\s*\\|\\s*", "  ").trim();   // 表格：竖线换成空格
            if (t.matches("^[-: ]+$") && t.contains("-") && i > 0 && lines[i - 1].trim().startsWith("|")) continue;
            out.append(inline(t)).append('\n');
        }
        return out.toString();
    }
    private static String inline(String t) {
        t = P_MD_IMG.matcher(t).replaceAll("［图：$1］");
        t = P_MD_LINK.matcher(t).replaceAll("$1");
        for (int k = 0; k < 3; k++) t = P_MD_EMPH.matcher(t).replaceAll("$2");
        return Epub.htmlToText(t);
    }

    /** 每行去掉首尾空白，三个以上空行并成一个空行。 */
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
