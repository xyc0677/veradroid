package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * RTF（基础）：段落、标题（\outlinelevelN 或样式名 heading N / 标题 N）、粗斜体、表格（一行一段）、
 * 中文：反斜杠-u 数字（Unicode，后面跳过 uc 指定个数 个替代字符）和 \'xx（按字体的 \fcharset 或文档的 \ansicpg 解码：936 = GBK、950 = Big5……）。
 * 不管：图片（\pict）、页眉页脚、域代码指令（只要显示结果 \fldrslt）、颜色字体字号。
 */
final class Rtf {
    private Rtf() { }

    /** 这些目的地整组跳过（\* 开头的也跳过）。fonttbl / stylesheet / info 单独解析。 */
    private static final Set<String> SKIP = new HashSet<String>(java.util.Arrays.asList(
        "colortbl", "pict", "object", "header", "headerl", "headerr", "headerf", "footer", "footerl", "footerr", "footerf",
        "fldinst", "themedata", "colorschememapping", "datastore", "latentstyles", "listtable", "listoverridetable", "rsidtbl",
        "generator", "xmlnstbl", "mmathPr", "pgdsctbl", "filetbl", "revtbl", "bkmkstart", "bkmkend", "nonshppict", "shp",
        "shpinst", "sp", "sn", "sv", "objdata", "blipuid", "comment", "annotation", "atnid", "atnauthor", "ftnsep", "ftnsepc",
        "aftnsep", "aftnsepc", "listtext", "pntext", "pntxta", "pntxtb", "userprops", "docvar", "wgrffmtfilter", "xmlopen", "xmlclose"));

    static final class State implements Cloneable {
        boolean skip, bold, italic;
        int uc = 1;
        String dest = "";       // 当前组的目的地（fonttbl / stylesheet / info / title / author …）
        int font = -1;
        State copy() { try { return (State) clone(); } catch (CloneNotSupportedException e) { return this; } }
    }

    static String charsetOf(int fcharset) {
        switch (fcharset) {
            case 128: return "Shift_JIS";
            case 129: return "x-windows-949";
            case 134: return "GBK";
            case 136: return "Big5";
            case 161: return "windows-1253";
            case 162: return "windows-1254";
            case 177: return "windows-1255";
            case 178: return "windows-1256";
            case 186: return "windows-1257";
            case 204: return "windows-1251";
            case 222: return "x-windows-874";
            case 238: return "windows-1250";
            default: return null;
        }
    }

    static String codepage(int cp) {
        switch (cp) {
            case 936: return "GBK";
            case 950: return "Big5";
            case 932: return "Shift_JIS";
            case 949: return "x-windows-949";
            case 65001: return "UTF-8";
            case 874: return "x-windows-874";
            default: return cp >= 1250 && cp <= 1258 ? "windows-" + cp : "windows-1252";
        }
    }

    private static Charset cs(String name) {
        try { if (name != null && Charset.isSupported(name)) return Charset.forName(name); } catch (Throwable ignored) { }
        try { return Charset.forName("windows-1252"); } catch (Throwable t) { return Charset.forName("ISO-8859-1"); }
    }

    /** 解析结果：一段一段（html, 纯文字, 标题级别），以及 info 里的书名 / 作者。 */
    static final class Doc {
        final List<Object[]> paras = new ArrayList<Object[]>();
        String title = "", author = "";
        boolean truncated;
    }

    static Doc parse(byte[] b, int len, boolean infoOnly) { return new Parser(b, len, infoOnly).run(); }

    private static final class Parser {
        final byte[] b; final int len; final boolean infoOnly;
        final Doc doc = new Doc();
        final Map<Integer, String> fontCs = new HashMap<Integer, String>();
        final Map<Integer, Integer> styleLevel = new HashMap<Integer, Integer>();
        String ansi = "windows-1252";
        final List<State> stack = new ArrayList<State>();
        State st = new State();
        final StringBuilder html = new StringBuilder(), plain = new StringBuilder();
        final StringBuilder destText = new StringBuilder();          // fonttbl / stylesheet / info 里一项的字
        final ByteArrayOutputStream pend = new ByteArrayOutputStream();   // \'xx 攒着，换别的再按字符集一起解（GBK 两个字节一个字）
        int level, curFont = -1, curStyle = -1, skipChars;
        boolean openB, openI, inTable;
        final List<String> row = new ArrayList<String>();

        Parser(byte[] b, int len, boolean infoOnly) { this.b = b; this.len = Math.min(len, b.length); this.infoOnly = infoOnly; }

        private void out(String s) {
            if (st.skip) return;
            if (st.dest.length() > 0) { destText.append(s); return; }
            if (infoOnly) return;
            syncStyle();
            html.append(Docs.esc(s));
            plain.append(s);
        }

        /** 粗 / 斜跟着组走（{\\b 粗体} 出组就不粗了）：写字之前把 html 里开着的标签对齐到当前状态 */
        private void syncStyle() {
            if (!Docs.STYLE_TAGS) return;   // 见 Docs 类注释
            if (openI && !st.italic) { html.append(Docs.I_OFF); openI = false; }
            if (openB && !st.bold) { html.append(Docs.B_OFF); openB = false; }
            if (!openB && st.bold) { html.append(Docs.B_ON); openB = true; }
            if (!openI && st.italic) { html.append(Docs.I_ON); openI = true; }
        }

        private void flushBytes() {
            if (pend.size() == 0) return;
            String s = new String(pend.toByteArray(), cs(st.font >= 0 && fontCs.containsKey(st.font) ? fontCs.get(st.font) : ansi));
            pend.reset();
            out(s);
        }

        private void endPara() {
            if (inTable || infoOnly) return;   // 表格里的 \\par：等 \\cell / \\row
            if (openI) html.append(Docs.I_OFF);
            if (openB) html.append(Docs.B_OFF);
            openB = openI = false;
            String h = html.toString().trim(), p = plain.toString();
            html.setLength(0); plain.setLength(0);
            if (p.trim().length() == 0) return;
            h = h.replaceAll("<vd-b>\\s*</vd-b>|<vd-i>\\s*</vd-i>", "");
            doc.paras.add(new Object[] { h, p, level });
        }

        private void cell() {
            if (openI) html.append(Docs.I_OFF);
            if (openB) html.append(Docs.B_OFF);
            openB = openI = false;
            row.add(html.toString().trim());
            html.setLength(0); plain.setLength(0);
        }

        Doc run() {
            int i = 0;
            while (i < len) {
                int c = b[i] & 0xff;
                if (c == '{' || c == '}' || c == '\\' && !(i + 1 < len && b[i + 1] == '\'')) flushBytes();
                if (c == '{') { stack.add(st); st = st.copy(); i++; continue; }
                if (c == '}') {
                    String was = st.dest;
                    if (was.length() > 0 && (stack.isEmpty() || !was.equals(stack.get(stack.size() - 1).dest))) {
                        String t = destText.toString();
                        if (was.equals("title") && doc.title.length() == 0) doc.title = Epub.clean(t);
                        else if (was.equals("author") && doc.author.length() == 0) doc.author = Epub.clean(t);
                        else if (was.equals("styleentry") && curStyle >= 0) {
                            int lv = OfficeDoc.headingByName(t.replace(";", "").trim());
                            if (lv > 0 && !styleLevel.containsKey(curStyle)) styleLevel.put(curStyle, lv);
                        }
                        destText.setLength(0);
                    }
                    st = stack.isEmpty() ? new State() : stack.remove(stack.size() - 1);
                    i++;
                    if (infoOnly && was.equals("info")) return doc;
                    continue;
                }
                if (c == '\r' || c == '\n') { i++; continue; }
                if (c != '\\') {
                    i++;
                    if (skipChars > 0) { skipChars--; continue; }
                    if (st.skip) continue;
                    if (c >= 0x80) { pend.write(c); continue; }
                    flushBytes();   // \\'b5\\'da 后面紧跟的空格 / 字母：先把攒着的汉字写出去
                    out(c == '\t' ? " " : String.valueOf((char) c));
                    continue;
                }
                i++;
                if (i >= len) break;
                int d = b[i] & 0xff;
                if (d == '\'') {
                    if (i + 2 < len) {
                        int h = Character.digit(b[i + 1], 16), l = Character.digit(b[i + 2], 16);
                        i += 3;
                        if (skipChars > 0) { skipChars--; continue; }
                        if (h >= 0 && l >= 0 && !st.skip) pend.write(h * 16 + l);
                    } else i = len;
                    continue;
                }
                if (!Character.isLetter(d)) {
                    i++;
                    if (d == '*') { st.skip = true; continue; }   // \\* 可选目的地：不认识就整组跳过
                    if (skipChars > 0) { skipChars--; continue; }
                    if (st.skip) continue;
                    if (d == '\n' || d == '\r') { endPara(); continue; }
                    out(d == '~' ? "\u00a0" : d == '_' ? "-" : d == '\\' || d == '{' || d == '}' ? String.valueOf((char) d) : "");
                    continue;
                }
                int ws = i;
                while (i < len && Character.isLetter(b[i] & 0xff) && i - ws < 32) i++;
                String word = new String(b, ws, i - ws, Charset.forName("ISO-8859-1"));
                int ns = i;
                boolean hasNum = false;
                if (i < len && (b[i] == '-' || Character.isDigit(b[i]))) { i++; while (i < len && Character.isDigit(b[i]) && i - ns < 12) i++; hasNum = true; }
                int num = 0;
                if (hasNum) { try { num = Integer.parseInt(new String(b, ns, i - ns, Charset.forName("ISO-8859-1"))); } catch (NumberFormatException e) { num = 0; } }
                if (i < len && b[i] == ' ') i++;
                if (word.equals("u")) {
                    int cp = num < 0 ? num + 65536 : num;
                    out(String.valueOf((char) cp));
                    skipChars = st.uc;
                    continue;
                }
                skipChars = 0;
                if (word.equals("ansicpg")) { ansi = codepage(num); continue; }
                if (word.equals("uc")) { st.uc = Math.max(0, num); continue; }
                if (st.skip) continue;
                if (SKIP.contains(word)) { st.skip = true; continue; }
                if (word.equals("fonttbl")) { st.dest = "fonttbl"; continue; }
                if (word.equals("stylesheet")) { st.dest = "stylesheet"; continue; }
                if (word.equals("info")) { st.dest = "info"; continue; }
                if (st.dest.equals("fonttbl") || st.dest.equals("fontentry")) {
                    if (word.equals("f")) { curFont = num; st.dest = "fontentry"; }
                    else if (word.equals("fcharset") && curFont >= 0) { String x = charsetOf(num); if (x != null) fontCs.put(curFont, x); }
                    continue;
                }
                if (st.dest.equals("stylesheet") || st.dest.equals("styleentry")) {
                    if (word.equals("s")) { curStyle = num; st.dest = "styleentry"; }
                    else if (word.equals("outlinelevel") && curStyle >= 0 && num >= 0 && num < 9) styleLevel.put(curStyle, Math.min(6, num + 2));
                    else if (word.equals("f")) st.font = num;
                    continue;
                }
                if (st.dest.equals("info") || st.dest.equals("title") || st.dest.equals("author")) {
                    if (word.equals("title") || word.equals("author")) st.dest = word;
                    else if (st.dest.equals("info")) st.skip = true;   // info 里别的（创建时间等）
                    continue;
                }
                if (st.dest.length() > 0 || infoOnly) continue;
                if (word.equals("par") || word.equals("sect") || word.equals("page")) { endPara(); continue; }
                if (word.equals("pard")) { level = 0; inTable = false; continue; }
                if (word.equals("intbl")) { inTable = true; continue; }
                if (word.equals("cell")) { cell(); continue; }
                if (word.equals("row")) {
                    if (plain.toString().trim().length() > 0) cell();
                    StringBuilder r = new StringBuilder(), rp = new StringBuilder();
                    for (String x : row) { if (x.length() == 0) continue; if (r.length() > 0) { r.append(" | "); rp.append(" | "); } r.append(x); rp.append(x.replaceAll("<[^>]+>", "")); }
                    row.clear();
                    html.setLength(0); plain.setLength(0);
                    if (r.length() > 0) doc.paras.add(new Object[] { r.toString(), Epub.htmlToText(rp.toString()), 0 });
                    inTable = false;
                    continue;
                }
                if (word.equals("line")) { syncStyle(); html.append("<br/>"); plain.append('\n'); continue; }
                if (word.equals("tab")) { out(" "); continue; }
                if (word.equals("emdash")) { out("\u2014"); continue; }
                if (word.equals("endash")) { out("\u2013"); continue; }
                if (word.equals("lquote")) { out("\u2018"); continue; }
                if (word.equals("rquote")) { out("\u2019"); continue; }
                if (word.equals("ldblquote")) { out("\u201C"); continue; }
                if (word.equals("rdblquote")) { out("\u201D"); continue; }
                if (word.equals("bullet")) { out("\u2022"); continue; }
                if (word.equals("outlinelevel")) { if (num >= 0 && num < 9) level = Math.min(6, num + 2); continue; }
                if (word.equals("s")) { Integer l = styleLevel.get(num); if (l != null) level = l; continue; }
                if (word.equals("f")) { st.font = num; continue; }
                if (word.equals("b")) { st.bold = !hasNum || num != 0; continue; }
                if (word.equals("i")) { st.italic = !hasNum || num != 0; continue; }
                if (word.equals("plain")) { st.bold = st.italic = false; continue; }
            }
            flushBytes();
            if (!stack.isEmpty()) doc.truncated = true;
            inTable = false;
            endPara();
            return doc;
        }
    }

    static Epub.Book load(File f) throws Exception {
        byte[] b = Docs.readBytes(f, Docs.MAX_DOC_BYTES);
        if (b.length < 5 || !new String(b, 0, 5, Charset.forName("ISO-8859-1")).equals("{\\rtf")) throw new Exception("这不是 RTF 文件（开头不是 {\\rtf）");
        Doc d = parse(b, b.length, false);
        b = null;
        Docs.Builder bd = new Docs.Builder("r");
        bd.title = d.title.length() > 0 ? d.title : Docs.base(f.getName());
        for (Object[] p : d.paras) {
            if (bd.stop) break;
            int lv = (Integer) p[2];
            String plain = (String) p[1];
            if (lv > 0 && plain.trim().length() > 80) lv = 0;
            if (lv > 0) bd.block("<h" + lv + ">" + p[0] + "</h" + lv + ">", lv, plain);
            else bd.block("<p>" + p[0] + "</p>", 0, plain);
        }
        if (d.truncated) bd.book.truncated = true;
        return bd.finish();
    }

    /** {书名, 作者}（\info 里的 \title / \author），只看开头 64 KB。 */
    static String[] info(byte[] head, int len) {
        Doc d = parse(head, len, true);
        return new String[] { d.title, d.author };
    }
}
