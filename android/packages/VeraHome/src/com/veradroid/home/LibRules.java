package com.veradroid.home;

import java.util.Locale;

/**
 * 书库的几条纯规则（不碰 Android，tests-jvm/LibFilterTest 直接测）：
 *  - systemFile：Kindle / 别的应用自己放的、不是书的文件（剪报、用户指南、.sdr 里的东西、日志），扫描时就不收（反馈 #425）；
 *  - format：书库“格式”筛选用的格式名（.fb2.zip 算 FB2、.markdown 算 MD）；
 *  - encode / decode：书库索引 libidx 里一本书的一行。
 */
final class LibRules {
    private LibRules() { }

    // ------------------------------------------------------------------ Kindle 系统文件 / 日志（#425）

    /** Kindle 用户指南（各语言）：文件名去掉空格、下划线、连字符、撇号后以 kindle 开头，并且带这些词之一。 */
    private static final String[] GUIDE = {
        "usersguide", "userguide", "quickstartguide",
        "用户指南", "用戶指南", "用户手册", "用戶手冊", "使用指南", "使用手册", "使用手冊", "用户使用指南",
        "ユーザーズガイド", "ユーザーガイド", "利用ガイド",
        "benutzerhandbuch", "guidedelutilisateur", "guidadellutente", "guiadelusuario", "guíadelusuario", "guiadousuario", "guiadoutilizador",
        "gebruikershandleiding",
    };

    /** TXT 里明显是日志 / 崩溃记录的文件名开头（别的应用丢进 Download 的）。只认这些，宁可漏掉也不误伤书。 */
    private static final String[] LOG_TXT = {
        "logcat", "bugreport", "dumpstate", "tombstone_", "anr_", "traces_", "crash_", "crash-", "crashlog", "debug_log", "debuglog",
        "app_log", "applog", "error_log", "errorlog",
    };

    /**
     * 是不是“系统 / 日志文件”，不该进书库（path 可以只是文件名）。规则从严：只认 Kindle 固定的文件名和明显的日志名，
     * 普通书名里碰巧有 log、guide 的都不算。
     */
    /**
     * 内部存储根目录里，名字和 Books 只差大小写的文件夹（books、BOOKS…）：用户自己建的，也当书库文件夹扫（#700：
     * 建了 books 放进 txt，书库里找不到——内部存储分大小写，以前只认 Books）。names = 根目录下的名字，root 不带结尾的 /。
     */
    static java.util.List<String> altBookDirs(String root, String[] names) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (names == null || root == null) return out;
        for (String n : names) if (n != null && n.equalsIgnoreCase("Books") && !n.equals("Books")) out.add(root + "/" + n);
        java.util.Collections.sort(out);
        return out;
    }

    static boolean systemFile(String path) {
        if (path == null) return false;
        String p = path.replace('\\', '/');
        // .sdr（KOReader / Kindle 的侧车文件夹）里的东西、隐藏文件夹里的东西
        String low = p.toLowerCase(Locale.US);
        int slash = low.lastIndexOf('/');
        String dir = slash >= 0 ? low.substring(0, slash + 1) : "";
        if (dir.contains(".sdr/") || dir.contains("/.")) return true;
        String n = low.substring(slash + 1);
        if (n.startsWith(".")) return true;
        // 越狱标记、Kindle 崩溃报告（以前在 Lib.isBook 里，留着）
        if (n.startsWith("jailbroken") || n.contains("_crash_") || n.startsWith("kppmainapp")) return true;
        // Kindle 剪报：My Clippings.txt（拷来拷去会变成 My Clippings (1).txt / My Clippings-2.txt）
        if (n.startsWith("my clippings") && n.endsWith(".txt")) return true;
        if (n.startsWith("my_clippings") && n.endsWith(".txt")) return true;
        // Kindle 用户指南
        String sq = squeeze(n);
        if (sq.startsWith("kindle")) for (String g : GUIDE) if (sq.contains(g)) return true;
        // 日志：*.log.txt、logcat*.txt……（只管 TXT；.log 本来就不是书库认的格式）
        if (n.endsWith(".txt")) {
            String b = n.substring(0, n.length() - 4);
            if (b.endsWith(".log") || b.equals("log") || b.equals("logs") || b.equals("traces") || b.endsWith("_log") || b.endsWith("-log")) return true;
            for (String s : LOG_TXT) if (b.startsWith(s)) return true;
            // log_20261218 / log-3 / log1：log 后面直接是编号（Log Horizon 这种书名不算）
            int i = 3;
            if (b.startsWith("log") && b.length() > 3) {
                if (b.charAt(3) == '_' || b.charAt(3) == '-') i = 4;
                if (i < b.length() && Character.isDigit(b.charAt(i))) return true;
            }
        }
        return false;
    }

    /** 是不是 HTML 书文件（.html / .htm）。 */
    static boolean isHtml(String path) {
        if (path == null) return false;
        String low = path.toLowerCase(Locale.US);
        return low.endsWith(".html") || low.endsWith(".htm");
    }

    /**
     * 下载目录里存下来的网页杂项不进书库（R66 / #472）：
     * documents（KindleLibrary）/ Books / KindleBooks 等书库目录里的 .html/.htm 允许自动收录，
     * Download / Downloads（及其子目录）里的 .html/.htm 仍然排除（在“文件”里仍可点开）。
     */
    static boolean excludedHtml(String path) {
        if (!isHtml(path)) return false;
        String p = path.replace('\\', '/').toLowerCase(Locale.US);
        int slash = p.lastIndexOf('/');
        if (slash < 0) return false;
        String dir = "/" + p.substring(0, slash + 1);
        return dir.contains("/download/") || dir.contains("/downloads/");
    }

    /** 去掉空格、下划线、连字符、点、撇号（Kindle_Users_Guide / Kindle User's Guide / Kindle-用户指南 一样对待）。 */
    private static String squeeze(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ' || c == '_' || c == '-' || c == '.' || c == '\'' || c == '’' || c == '　') continue;
            b.append(c);
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ 格式名（筛选用）

    /** 书库“格式”筛选用的名字：EPUB / PDF / TXT / MOBI / AZW3 / AZW / CBZ ……；压缩包按里面的格式算，.markdown 算 MD。 */
    static String format(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        if (n.endsWith(".zip")) {
            String in = n.substring(0, n.length() - 4);
            int d = in.lastIndexOf('.');
            if (d > 0 && in.length() - d <= 5) n = in;   // x.fb2.zip → x.fb2
        }
        int dot = n.lastIndexOf('.');
        String e = dot > 0 ? n.substring(dot + 1) : "";
        if (e.equals("markdown")) e = "md";
        else if (e.equals("mhtml")) e = "mht";
        else if (e.equals("htm")) e = "html";
        return e.length() == 0 ? "BOOK" : e.toUpperCase(Locale.US);
    }

    // ------------------------------------------------------------------ 索引 libidx 的一行

    /** 第 7 个字段：元数据按这一版规则读过了（规则改了就换个值，老索引会在后台重读一遍）。 */
    static final String META_VER = "m2";
    /** 第 10 个字段：系列元数据按这一版读过了（规则改了换个值，后台只重读 EPUB / FB2 / CBZ）。 */
    static final String SERIES_VER = "s1";
    /** 书名规则结果里的分隔符（书名、系列名里出现时换成空格）。 */
    static final char SEP = '\u0001';

    /**
     * 一本书在索引里的值：字段用换行分开，只往尾部追加。
     *   0 mtime  1 size  2 显示的书名  3 作者  4 没有封面(1/0)  5 书里的书名  6 META_VER       ← 2.0.152 及以前只有这些
     *   7 系列名  8 卷号  9 SERIES_VER  10 书名规则结果（书名 SEP 系列 SEP 卷号）            ← R39 追加
     * 旧版（2.0.152）读的时候只看前 7 个、要求至少 4 个，多出来的字段不看；它再存一次会把尾部去掉，
     * 新版读到没有尾部的行就当作“系列没读过”，后台只重读 EPUB / FB2 / CBZ。以后再加字段也只能接在 10 后面。
     */
    static String encode(LibEntry b) {
        return b.mtime + "\n" + b.size + "\n" + b.title.replace('\n', ' ') + "\n"
            + (b.metaAuthor == null ? "" : b.metaAuthor.replace('\n', ' ')) + "\n" + (b.noCover ? "1" : "0")
            + "\n" + (b.metaTitle == null ? "" : b.metaTitle.replace('\n', ' ')) + "\n" + (b.metaDone ? META_VER : "0")
            + "\n" + one(b.series) + "\n" + one(b.seriesIdx) + "\n" + (b.seriesDone ? SERIES_VER : "0")
            + "\n" + (b.hitFor == null ? "" : one(b.hitFor) + SEP + (b.hit == null ? String.valueOf(SEP) : one(b.hit.name) + SEP + Series.fmt(b.hit.index)));
    }

    static String one(String s) { return s == null ? "" : s.replace('\n', ' ').replace(SEP, ' '); }

    /**
     * 读回一行（b 是按路径新建的）。坏行返回 false（跳过这本，下次扫描再收）。
     * retryCovers：老版本没有 FB2 / DOCX 封面，记成“没有封面”的这两种重新取一次。
     */
    static boolean decode(LibEntry b, String v, boolean retryCovers) {
        if (v == null) return false;
        String[] f = v.split("\n", -1);
        if (f.length < 4) return false;
        try { b.mtime = Long.parseLong(f[0]); b.size = Long.parseLong(f[1]); } catch (Exception ex) { return false; }
        b.noCover = f.length > 4 && "1".equals(f[4]);
        if (b.noCover && retryCovers) { String lo = b.path.toLowerCase(Locale.US); if (lo.endsWith(".fb2") || lo.endsWith(".docx")) b.noCover = false; }
        if (f.length > 6 && META_VER.equals(f[6])) { b.metaTitle = f[5]; b.metaAuthor = f[3]; b.metaDone = true; }
        else {   // 老索引：书名（EPUB / MOBI 以前也读过）先照旧用着，后台按新规则重新读一遍
            if (f[2].length() > 0 && !f[2].equals(b.fileTitle())) b.metaTitle = f[2];
            b.metaAuthor = f[3];
        }
        if (f.length > 10) {   // R39
            b.series = f[7]; b.seriesIdx = f[8]; b.seriesDone = SERIES_VER.equals(f[9]);
            int x = f[10].indexOf(SEP);
            if (x >= 0) {
                b.hitFor = f[10].substring(0, x);
                String[] h = f[10].substring(x + 1).split(String.valueOf(SEP), -1);
                if (h.length == 2 && h[0].length() > 0) { double d = Series.num(h[1]); if (!Double.isNaN(d)) b.hit = new Series.Hit(h[0], d); }
            }
        }
        return true;
    }

    /** 按书名：里面的数字按数值比（第 2 卷在第 10 卷前面），其余照中文排序。以前数字也按字符比：1、10–19、2、20–29（群反馈 12-31）。 */
    static int byTitle(java.util.Comparator<Object> zh, String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            int si = i, sj = j;
            boolean da = digit(a.charAt(i)), db = digit(b.charAt(j));
            if (da != db) break;
            while (i < a.length() && digit(a.charAt(i)) == da) i++;
            while (j < b.length() && digit(b.charAt(j)) == da) j++;
            String x = a.substring(si, i), y = b.substring(sj, j);
            int r;
            if (da) {
                x = x.replaceFirst("^0+(?=.)", ""); y = y.replaceFirst("^0+(?=.)", "");
                r = x.length() != y.length() ? x.length() - y.length() : x.compareTo(y);
            } else {
                // 只有一边到了数字 / 结尾时，整段比较仍然成立：“三体”在“三体全集”前
                r = zh.compare(x, y);
            }
            if (r != 0) return r;
        }
        return zh.compare(a.substring(i), b.substring(j));
    }
    private static boolean digit(char c) { return c >= '0' && c <= '9'; }
}
