package com.veradroid.home;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Word（DOCX，word/document.xml）和 OpenDocument 文本（ODT，content.xml）→ 简单 XHTML 章节（Docs.Builder）。
 * 只保留：段落、标题样式（→ h1~h6，生成目录；“标题 / Title”样式 = h1，标题 1 = h2……）、
 * 图片（zip 里的文件名，阅读器照 EPUB 的办法读）、列表（· 开头）、表格（一行一段，格子之间“ | ”）、脚注 / 尾注（全书末尾一章，正文里点了弹出）。
 * 不管：页眉页脚、批注、修订里删掉的字、文本框的位置、分栏、字体字号颜色。
 * XML 一边解压一边扫（XmlScan），几十 MB 的 document.xml 也不整个读进内存；文件截断了能读多少算多少。
 */
final class OfficeDoc {
    private OfficeDoc() { }

    static ZipFile open(File f, String what) throws Exception {
        try { return new ZipFile(f); }
        catch (java.util.zip.ZipException e) { throw new Exception("文件损坏，不是有效的 " + what + " 文档"); }
    }

    static Reader reader(ZipFile z, ZipEntry e) throws Exception {
        InputStream in = z.getInputStream(e);
        return new java.io.BufferedReader(new InputStreamReader(in, "UTF-8"), 65536);
    }

    // ================================================================== DOCX

    static Epub.Book docx(File f) throws Exception {
        ZipFile z = open(f, "Word（DOCX）");
        try {
            ZipEntry doc = z.getEntry("word/document.xml");
            if (doc == null) {
                // 主文档不一定叫 document.xml：按 [Content_Types].xml / _rels/.rels 找 officeDocument
                Map<String, String> root = rels(z, "_rels/.rels", "");
                for (Map.Entry<String, String> e : root.entrySet()) if (e.getValue().endsWith(".xml") && z.getEntry(e.getValue()) != null && e.getValue().startsWith("word/")) { doc = z.getEntry(e.getValue()); break; }
            }
            if (doc == null) throw new Exception("这不是 Word 文档（缺 word/document.xml）");
            String docName = doc.getName();
            String dir = docName.contains("/") ? docName.substring(0, docName.lastIndexOf('/') + 1) : "";
            Docx d = new Docx();
            d.rels = rels(z, dir + "_rels/" + docName.substring(dir.length()) + ".rels", dir);
            d.levels = docxStyles(z, dir + "styles.xml");
            Docs.Builder b = new Docs.Builder("w");
            String[] meta = core(z);
            b.title = meta[0].length() > 0 ? meta[0] : Docs.base(f.getName());
            d.b = b;
            try { d.pass(reader(z, doc)); }
            catch (java.util.zip.ZipException trunc) { b.book.truncated = true; }
            catch (java.io.EOFException trunc) { b.book.truncated = true; }
            // 脚注 / 尾注：按正文里出现的顺序放在全书末尾
            if (!d.noteOrder.isEmpty() && !b.stop) {
                Map<String, StringBuilder> bodies = new HashMap<String, StringBuilder>();
                for (String part : new String[] { "footnotes", "endnotes" }) {
                    ZipEntry e = z.getEntry(dir + part + ".xml");
                    if (e == null) continue;
                    Docx nd = new Docx();
                    nd.rels = rels(z, dir + "_rels/" + part + ".xml.rels", dir);
                    nd.levels = d.levels;
                    nd.b = b;
                    nd.notePrefix = part.startsWith("foot") ? "fn" : "en";
                    nd.noteBodies = bodies;
                    try { nd.pass(reader(z, e)); } catch (Exception ignored) { }
                }
                for (String[] k : d.noteOrder) {
                    StringBuilder body = bodies.get(k[0]);
                    b.notes.append("<aside id=\"").append(k[0]).append("\" class=\"footnote\"><p>").append(k[1]).append(' ')
                        .append(body == null ? "" : body.toString().replaceAll("^<p>|</p>$", "")).append("</p></aside>\n");
                }
            }
            return b.finish();
        } finally { try { z.close(); } catch (Exception ignored) { } }
    }

    /** docProps/core.xml 的 {书名, 作者}。 */
    static String[] core(ZipFile z) {
        String t = "", a = "";
        try {
            ZipEntry e = z.getEntry("docProps/core.xml");
            if (e == null) return new String[] { t, a };
            XmlScan x = new XmlScan(reader(z, e));
            String in = null;
            int ev;
            while ((ev = x.next()) != XmlScan.END) {
                if (ev == XmlScan.OPEN) in = XmlScan.local(x.name);
                else if (ev == XmlScan.CLOSE) in = null;
                else if (in != null) {
                    if (in.equals("title") && t.length() == 0) t = Epub.clean(x.text);
                    else if (in.equals("creator") && a.length() == 0) a = Epub.clean(x.text);
                }
            }
        } catch (Throwable ignored) { }
        return new String[] { t, a };
    }

    /** .rels：Id → zip 里的完整路径（相对 dir；外部链接不要）。 */
    static Map<String, String> rels(ZipFile z, String path, String dir) {
        Map<String, String> m = new HashMap<String, String>();
        try {
            ZipEntry e = z.getEntry(path);
            if (e == null) return m;
            XmlScan x = new XmlScan(reader(z, e));
            int ev;
            while ((ev = x.next()) != XmlScan.END) {
                if (ev != XmlScan.OPEN || !XmlScan.local(x.name).equals("Relationship")) continue;
                String id = x.attr("Id"), target = x.attr("Target");
                if (id == null || target == null || "External".equalsIgnoreCase(x.attr("TargetMode"))) continue;
                m.put(id, target.startsWith("/") ? target.substring(1) : Epub.resolve(dir, target));
            }
        } catch (Throwable ignored) { }
        return m;
    }

    /** styles.xml：段落样式 Id → 标题级别（Title = 1，heading N / 标题 N = N+1，大纲级别 N = N+2）；基于别的样式的跟着它。 */
    static Map<String, Integer> docxStyles(ZipFile z, String path) {
        Map<String, Integer> lv = new HashMap<String, Integer>();
        Map<String, String> basedOn = new HashMap<String, String>();
        try {
            ZipEntry e = z.getEntry(path);
            if (e == null) return lv;
            XmlScan x = new XmlScan(reader(z, e));
            String cur = null;
            int ev;
            while ((ev = x.next()) != XmlScan.END) {
                if (ev == XmlScan.CLOSE) { if (XmlScan.local(x.name).equals("style")) cur = null; continue; }
                if (ev != XmlScan.OPEN) continue;
                String n = XmlScan.local(x.name);
                if (n.equals("style")) { cur = x.attr("w:styleId"); continue; }
                if (cur == null) continue;
                if (n.equals("name")) {
                    int l = headingByName(x.attr("w:val"));
                    if (l > 0) lv.put(cur, l);
                } else if (n.equals("basedOn")) {
                    String v = x.attr("w:val"); if (v != null) basedOn.put(cur, v);
                } else if (n.equals("outlineLvl") && !lv.containsKey(cur)) {
                    try { int o = Integer.parseInt(x.attr("w:val")); if (o >= 0 && o < 9) lv.put(cur, Math.min(6, o + 2)); } catch (Exception ignored) { }
                }
            }
        } catch (Throwable ignored) { }
        for (String id : new ArrayList<String>(basedOn.keySet())) {
            if (lv.containsKey(id)) continue;
            String p = basedOn.get(id);
            for (int k = 0; p != null && k < 8; k++) { Integer l = lv.get(p); if (l != null) { lv.put(id, l); break; } p = basedOn.get(p); }
        }
        return lv;
    }

    static int headingByName(String name) {
        if (name == null) return 0;
        String s = name.trim().toLowerCase(Locale.US);
        if (s.equals("title") || s.equals("标题") || s.equals("書名") || s.equals("表題")) return 1;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(?:heading|标题|標題|見出し)\\s*([1-9])$").matcher(s);
        if (m.find()) return Math.min(6, Integer.parseInt(m.group(1)) + 1);
        return 0;
    }

    /** 一遍扫 document.xml（或 footnotes.xml / endnotes.xml）。 */
    static final class Docx {
        Docs.Builder b;
        Map<String, String> rels;
        Map<String, Integer> levels;
        /** 正文里注释号出现的顺序：{锚点 id, 显示的号}。 */
        final List<String[]> noteOrder = new ArrayList<String[]>();
        /** 扫注释文件时：注释 id → 正文（多段）；notePrefix = fn / en。 */
        Map<String, StringBuilder> noteBodies;
        String notePrefix;
        private String curNote;
        private int noteNo;

        private final List<StringBuilder[]> paras = new ArrayList<StringBuilder[]>();   // 段落栈（文本框里还能套段落）：{html, 纯文字}
        private int level;          // 最外层段落的标题级别
        private boolean list;
        private boolean bold, italic;
        private boolean inPPr, inRPr, inText;
        private int skip;           // 跳过的元素套了几层（删掉的修订、域代码、mc:Fallback……）
        private String skipName;
        private int tbl;
        private List<String> row;
        private StringBuilder cell;
        private int imgW, imgH;
        private String fldChar;     // 域代码：begin 到 separate 之间是指令，不是正文

        void pass(Reader r) throws Exception {
            XmlScan x = new XmlScan(r);
            int ev;
            while ((ev = x.next()) != XmlScan.END) {
                if (b.stop) return;
                String q = x.name;
                String n = XmlScan.local(q);
                if (skip > 0) {
                    if (ev == XmlScan.OPEN && q.equals(skipName) && !x.empty) skip++;
                    else if (ev == XmlScan.CLOSE && q.equals(skipName)) skip--;
                    continue;
                }
                if (ev == XmlScan.OPEN) open(x, q, n);
                else if (ev == XmlScan.CLOSE) close(q, n);
                else if (ev == XmlScan.TEXT && inText && !paras.isEmpty() && !"instr".equals(fldChar)) text(x.text);
            }
            while (!paras.isEmpty()) endPara();
        }

        private void startSkip(XmlScan x, String q) { if (!x.empty) { skip = 1; skipName = q; } }

        private void open(XmlScan x, String q, String n) {
            if (n.equals("del") || n.equals("moveFrom") || n.equals("instrText") || n.equals("delText") || q.equals("mc:Fallback")
                || n.equals("commentReference") || n.equals("sectPr") || q.equals("w:rPrChange") || q.equals("w:pPrChange")) { startSkip(x, q); return; }
            if (noteBodies != null && (q.equals("w:footnote") || q.equals("w:endnote"))) {
                String t = x.attr("w:type");
                if (t != null && !t.equals("normal")) { startSkip(x, q); return; }
                curNote = notePrefix + x.attr("w:id");
                return;
            }
            if (q.equals("w:p")) { paras.add(new StringBuilder[] { new StringBuilder(), new StringBuilder() }); if (paras.size() == 1) { level = 0; list = false; } return; }
            if (q.equals("w:pPr")) { inPPr = true; return; }
            if (inPPr) {
                if (paras.size() != 1) return;
                if (q.equals("w:pStyle")) { Integer l = levels.get(x.attr("w:val")); if (l != null) level = l; }
                else if (q.equals("w:outlineLvl")) { try { int o = Integer.parseInt(x.attr("w:val")); if (o >= 0 && o < 9) level = Math.min(6, o + 2); } catch (Exception ignored) { } }
                else if (q.equals("w:numPr")) list = true;
                return;
            }
            if (q.equals("w:r")) { bold = false; italic = false; return; }
            if (q.equals("w:rPr")) { inRPr = true; return; }
            if (inRPr) {
                if (q.equals("w:b")) bold = on(x.attr("w:val"));
                else if (q.equals("w:i")) italic = on(x.attr("w:val"));
                return;
            }
            if (q.equals("w:t")) { inText = true; return; }
            if (q.equals("w:fldChar")) { String t = x.attr("w:fldCharType"); fldChar = "begin".equals(t) ? "instr" : null; return; }
            if (paras.isEmpty()) {
                if (q.equals("w:tbl")) tbl++;
                else if (q.equals("w:tr")) { if (tbl == 1) row = new ArrayList<String>(); }
                else if (q.equals("w:tc")) { if (tbl == 1) cell = new StringBuilder(); }
                return;
            }
            StringBuilder h = paras.get(paras.size() - 1)[0], pl = paras.get(paras.size() - 1)[1];
            if (q.equals("w:tab") || q.equals("w:ptab")) { h.append(' '); pl.append(' '); }
            else if (q.equals("w:br") || q.equals("w:cr")) { String t = x.attr("w:type"); if (t == null || t.equals("textWrapping")) { h.append("<br/>"); pl.append('\n'); } }
            else if (q.equals("w:noBreakHyphen")) { h.append('-'); pl.append('-'); }
            else if (q.equals("wp:extent")) { imgW = emu(x.attr("cx")); imgH = emu(x.attr("cy")); }
            else if (q.equals("a:blip")) { image(h, x.attr("r:embed")); }
            else if (q.equals("v:imagedata")) { image(h, x.attr("r:id")); }
            else if (q.equals("w:footnoteReference") || q.equals("w:endnoteReference")) {
                String id = (q.equals("w:footnoteReference") ? "fn" : "en") + x.attr("w:id");
                String no = String.valueOf(++noteNo);
                noteOrder.add(new String[] { id, "[" + no + "]" });
                h.append("<a href=\"#").append(id).append("\" class=\"noteref\">[").append(no).append("]</a>");
            }
        }

        private void close(String q, String n) {
            if (q.equals("w:pPr")) { inPPr = false; return; }
            if (q.equals("w:rPr")) { inRPr = false; return; }
            if (q.equals("w:t")) { inText = false; return; }
            if (q.equals("w:fldChar")) return;
            if (q.equals("w:p")) { endPara(); return; }
            if (q.equals("w:footnote") || q.equals("w:endnote")) { curNote = null; return; }
            if (!paras.isEmpty()) return;
            if (q.equals("w:tc") && tbl == 1 && cell != null && row != null) { row.add(cell.toString().trim()); cell = null; }
            else if (q.equals("w:tr") && tbl == 1 && row != null) {
                StringBuilder r = new StringBuilder();
                for (String c : row) { if (c.length() == 0) continue; if (r.length() > 0) r.append(" | "); r.append(c); }
                row = null;
                if (r.length() > 0) emit("<p>" + r + "</p>", 0, null);
            }
            else if (q.equals("w:tbl")) tbl = Math.max(0, tbl - 1);
        }

        private void endPara() {
            StringBuilder[] p = paras.remove(paras.size() - 1);
            String h = p[0].toString(), pl = p[1].toString();
            if (!paras.isEmpty()) {   // 文本框里的段落：并进外面那一段
                StringBuilder[] o = paras.get(paras.size() - 1);
                if (pl.trim().length() > 0 || h.contains("<img")) { o[0].append(' ').append(h); o[1].append(' ').append(pl); }
                return;
            }
            boolean img = h.contains("<img");
            if (pl.trim().length() == 0 && !img) return;
            if (tbl > 0 && cell != null) { if (cell.length() > 0) cell.append(' '); cell.append(h); return; }
            if (tbl > 0) return;   // 表格里套的表格：外面那格已经收了
            int lv = level;
            if (lv > 0 && pl.trim().length() > 80) lv = 0;   // 套了标题样式的一大段正文不算标题
            if (lv > 0) emit("<h" + lv + ">" + h + "</h" + lv + ">", lv, pl);
            else emit("<p>" + (list ? "· " : "") + h + "</p>", 0, pl);
        }

        private void emit(String html, int lv, String plain) {
            if (noteBodies != null) {
                if (curNote == null) return;
                StringBuilder sb = noteBodies.get(curNote);
                if (sb == null) { sb = new StringBuilder(); noteBodies.put(curNote, sb); }
                else sb.append("<br/>");
                sb.append(html.replaceAll("^<(?:p|h\\d)>|</(?:p|h\\d)>$", ""));
                return;
            }
            b.block(html, lv, plain);
        }

        private void text(String t) {
            StringBuilder[] p = paras.get(paras.size() - 1);
            // 粗 / 斜只认出来不写标签：排版管线把行内标签换成空格，中文里会多出空格（EPUB 也一样），而且它也不画粗斜体
            p[0].append(Docs.esc(t));
            p[1].append(t);
        }

        private void image(StringBuilder h, String rid) {
            String src = rid == null ? null : rels.get(rid);
            if (src == null) return;
            String lsrc = src.toLowerCase(Locale.US);
            if (!(lsrc.endsWith(".png") || lsrc.endsWith(".jpg") || lsrc.endsWith(".jpeg") || lsrc.endsWith(".gif") || lsrc.endsWith(".bmp") || lsrc.endsWith(".webp"))) return;   // EMF / WMF 画不出来
            h.append("<img src=\"").append(Docs.esc(src)).append('"');
            if (imgW > 0 && imgH > 0) h.append(" width=\"").append(imgW).append("\" height=\"").append(imgH).append('"');
            h.append("/>");
            imgW = imgH = 0;
        }
    }

    static boolean on(String v) { return v == null || !(v.equals("0") || v.equalsIgnoreCase("false") || v.equalsIgnoreCase("off") || v.equalsIgnoreCase("none")); }

    /** EMU（1/914400 英寸）→ 96 dpi 像素。 */
    static int emu(String v) { try { return (int) (Long.parseLong(v) / 9525); } catch (Exception e) { return 0; } }

    // ================================================================== ODT

    static Epub.Book odt(File f) throws Exception {
        ZipFile z = open(f, "OpenDocument（ODT）");
        try {
            ZipEntry content = z.getEntry("content.xml");
            if (content == null) throw new Exception("这不是 ODT 文档（缺 content.xml）");
            Odt d = new Odt();
            Docs.Builder b = new Docs.Builder("o");
            String[] meta = odtMeta(z);
            b.title = meta[0].length() > 0 ? meta[0] : Docs.base(f.getName());
            d.b = b;
            ZipEntry st = z.getEntry("styles.xml");
            if (st != null) { try { d.styles(reader(z, st)); } catch (Exception ignored) { } }
            try { d.pass(reader(z, content)); }
            catch (java.util.zip.ZipException trunc) { b.book.truncated = true; }
            catch (java.io.EOFException trunc) { b.book.truncated = true; }
            for (Map.Entry<String, String> e : d.notes.entrySet()) b.notes.append(e.getValue()).append('\n');
            return b.finish();
        } finally { try { z.close(); } catch (Exception ignored) { } }
    }

    /** meta.xml 的 {书名, 作者}。 */
    static String[] odtMeta(ZipFile z) {
        String t = "", a = "", ia = "";
        try {
            ZipEntry e = z.getEntry("meta.xml");
            if (e == null) return new String[] { t, a };
            XmlScan x = new XmlScan(reader(z, e));
            String in = null;
            int ev;
            while ((ev = x.next()) != XmlScan.END) {
                if (ev == XmlScan.OPEN) in = x.name;
                else if (ev == XmlScan.CLOSE) in = null;
                else if (in != null) {
                    if (in.equals("dc:title") && t.length() == 0) t = Epub.clean(x.text);
                    else if (in.equals("meta:initial-creator") && ia.length() == 0) ia = Epub.clean(x.text);
                    else if (in.equals("dc:creator") && a.length() == 0) a = Epub.clean(x.text);
                }
            }
        } catch (Throwable ignored) { }
        return new String[] { t, ia.length() > 0 ? ia : a };
    }

    static final class Odt {
        Docs.Builder b;
        /** 样式名 → {粗, 斜, 标题级别}，以及父样式。 */
        final Map<String, int[]> st = new HashMap<String, int[]>();
        final Map<String, String> parent = new HashMap<String, String>();
        final Map<String, String> notes = new LinkedHashMap<String, String>();

        private final List<StringBuilder[]> paras = new ArrayList<StringBuilder[]>();
        private final List<Integer> paraLevel = new ArrayList<Integer>();
        private final List<int[]> spans = new ArrayList<int[]>();   // 套着的 span：{粗, 斜}
        private String curStyle;
        private boolean listItemFirst;
        private int tbl;
        private List<String> row;
        private StringBuilder cell;
        private int skip;
        private String skipName;
        private String noteId;
        private StringBuilder noteCite, noteBody;
        private int noteDepth = -1;     // 注释开始时段落栈有多深（注释里的段落进 noteBody）
        private int noteNo;
        private boolean inCite;
        private int frameW, frameH;

        void styles(Reader r) throws Exception { scanStyles(new XmlScan(r), false); }

        private boolean scanStyles(XmlScan x, boolean stopAtBody) throws Exception {
            int ev;
            while ((ev = x.next()) != XmlScan.END) {
                if (ev == XmlScan.CLOSE) { if (x.name.equals("style:style")) curStyle = null; continue; }
                if (ev != XmlScan.OPEN) continue;
                if (stopAtBody && x.name.equals("office:body")) return true;
                if (x.name.equals("style:style")) {
                    curStyle = x.attr("style:name");
                    if (curStyle == null) continue;
                    int[] v = st.get(curStyle);
                    if (v == null) { v = new int[3]; st.put(curStyle, v); }
                    String p = x.attr("style:parent-style-name");
                    if (p != null) parent.put(curStyle, p);
                    String ol = x.attr("style:default-outline-level");
                    if (ol != null) { try { v[2] = Math.min(6, Integer.parseInt(ol) + 1); } catch (Exception ignored) { } }
                    String dn = x.attr("style:display-name");
                    int hn = headingByName(dn != null ? dn : curStyle.replace("_20_", " "));
                    if (hn > 0 && v[2] == 0) v[2] = hn;
                    if (x.empty) curStyle = null;
                } else if (x.name.equals("style:text-properties") && curStyle != null) {
                    int[] v = st.get(curStyle);
                    String w = x.attr("fo:font-weight"), s = x.attr("fo:font-style");
                    if (w != null) v[0] = w.equals("bold") || w.matches("[6-9]00") ? 1 : -1;
                    if (s != null) v[1] = s.equals("italic") || s.equals("oblique") ? 1 : -1;
                }
            }
            return false;
        }

        /** 样式的 {粗, 斜, 标题级别}，没写的从父样式继承。 */
        int[] style(String name) {
            int[] r = new int[3];
            String n = name;
            for (int k = 0; n != null && k < 10; k++) {
                int[] v = st.get(n);
                if (v != null) { if (r[0] == 0) r[0] = v[0]; if (r[1] == 0) r[1] = v[1]; if (r[2] == 0) r[2] = v[2]; }
                else if (r[2] == 0) r[2] = headingByName(n.replace("_20_", " "));   // styles.xml 里没写的内置样式（Title、Heading_20_1）
                n = parent.get(n);
            }
            return r;
        }

        void pass(Reader r) throws Exception {
            XmlScan x = new XmlScan(r);
            if (!scanStyles(x, true)) return;
            int ev;
            while ((ev = x.next()) != XmlScan.END) {
                if (b.stop) return;
                String q = x.name;
                if (skip > 0) {
                    if (ev == XmlScan.OPEN && q.equals(skipName) && !x.empty) skip++;
                    else if (ev == XmlScan.CLOSE && q.equals(skipName)) skip--;
                    continue;
                }
                if (ev == XmlScan.OPEN) open(x, q);
                else if (ev == XmlScan.CLOSE) close(q);
                else if (ev == XmlScan.TEXT) text(x.text);
            }
            while (!paras.isEmpty()) endPara();
        }

        private void open(XmlScan x, String q) {
            if (q.equals("office:annotation") || q.equals("text:tracked-changes") || q.equals("text:sequence-decls") || q.equals("office:forms")
                || q.equals("draw:object") || q.equals("svg:desc") || q.equals("svg:title")) {
                if (!x.empty) { skip = 1; skipName = q; }
                return;
            }
            if (q.equals("text:p") || q.equals("text:h")) {
                paras.add(new StringBuilder[] { new StringBuilder(), new StringBuilder() });
                int[] s = style(x.attr("text:style-name"));
                int lv = s[2];
                if (q.equals("text:h")) {
                    try { lv = Math.min(6, Integer.parseInt(x.attr("text:outline-level")) + 1); } catch (Exception e) { lv = lv > 0 ? lv : 2; }
                }
                paraLevel.add(lv);
                spans.add(new int[] { s[0] > 0 ? 1 : 0, s[1] > 0 ? 1 : 0 });
                if (listItemFirst && paras.size() == 1 && noteBody == null) { paras.get(0)[0].append("· "); listItemFirst = false; }
                if (x.empty) endPara();
                return;
            }
            if (q.equals("text:list-item")) { listItemFirst = true; return; }
            if (q.equals("table:table")) { tbl++; return; }
            if (q.equals("table:table-row")) { if (tbl == 1 && paras.isEmpty()) row = new ArrayList<String>(); return; }
            if (q.equals("table:table-cell")) { if (tbl == 1 && paras.isEmpty()) cell = new StringBuilder(); return; }
            if (q.equals("text:note")) {
                noteId = x.attr("text:id");
                if (noteId == null) noteId = "odtnote" + (noteNo + 1);
                noteNo++;
                noteCite = new StringBuilder();
                noteBody = new StringBuilder();
                noteDepth = paras.size();
                return;
            }
            if (q.equals("text:note-citation")) { inCite = true; return; }
            if (q.equals("draw:frame")) { frameW = len(x.attr("svg:width")); frameH = len(x.attr("svg:height")); return; }
            if (paras.isEmpty()) return;
            StringBuilder[] p = paras.get(paras.size() - 1);
            if (q.equals("text:span")) {
                int[] s = style(x.attr("text:style-name"));
                int[] top = spans.isEmpty() ? new int[2] : spans.get(spans.size() - 1);
                spans.add(new int[] { s[0] > 0 ? 1 : s[0] < 0 ? 0 : top[0], s[1] > 0 ? 1 : s[1] < 0 ? 0 : top[1] });
                if (x.empty) spans.remove(spans.size() - 1);
                return;
            }
            if (q.equals("text:s")) { int c = 1; try { c = Math.max(1, Math.min(64, Integer.parseInt(x.attr("text:c")))); } catch (Exception ignored) { } for (int i = 0; i < c; i++) { p[0].append(' '); p[1].append(' '); } return; }
            if (q.equals("text:tab")) { p[0].append(' '); p[1].append(' '); return; }
            if (q.equals("text:line-break")) { p[0].append("<br/>"); p[1].append('\n'); return; }
            if (q.equals("draw:image")) {
                String h = x.attr("xlink:href");
                if (h == null || h.matches("(?i)^[a-z][a-z0-9+.-]*:.*") || h.startsWith("./Object")) return;
                if (h.startsWith("./")) h = h.substring(2);
                String lh = h.toLowerCase(Locale.US);
                if (!(lh.endsWith(".png") || lh.endsWith(".jpg") || lh.endsWith(".jpeg") || lh.endsWith(".gif") || lh.endsWith(".bmp") || lh.endsWith(".webp"))) return;
                p[0].append("<img src=\"").append(Docs.esc(h)).append('"');
                if (frameW > 0 && frameH > 0) p[0].append(" width=\"").append(frameW).append("\" height=\"").append(frameH).append('"');
                p[0].append("/>");
            }
        }

        private void close(String q) {
            if (q.equals("text:p") || q.equals("text:h")) { endPara(); return; }
            if (q.equals("text:span")) { if (spans.size() > paras.size()) spans.remove(spans.size() - 1); return; }
            if (q.equals("text:note-citation")) { inCite = false; return; }
            if (q.equals("text:note")) {
                String id = noteId, cite = noteCite.toString().trim(), body = noteBody.toString();
                noteId = null; noteCite = null; noteBody = null; noteDepth = -1;
                if (cite.length() == 0) cite = String.valueOf(noteNo);
                notes.put(id, "<aside id=\"" + Docs.esc(id) + "\" class=\"footnote\"><p>[" + Docs.esc(cite) + "] " + body + "</p></aside>");
                if (!paras.isEmpty()) paras.get(paras.size() - 1)[0].append("<a href=\"#").append(Docs.esc(id)).append("\" class=\"noteref\">[").append(Docs.esc(cite)).append("]</a>");
                return;
            }
            if (q.equals("draw:frame")) { frameW = frameH = 0; return; }
            if (q.equals("text:list-item")) { listItemFirst = false; return; }
            if (!paras.isEmpty()) return;
            if (q.equals("table:table-cell") && tbl == 1 && cell != null && row != null) { row.add(cell.toString().trim()); cell = null; }
            else if (q.equals("table:table-row") && tbl == 1 && row != null) {
                StringBuilder r = new StringBuilder();
                for (String c : row) { if (c.length() == 0) continue; if (r.length() > 0) r.append(" | "); r.append(c); }
                row = null;
                if (r.length() > 0) b.block("<p>" + r + "</p>", 0, null);
            }
            else if (q.equals("table:table")) tbl = Math.max(0, tbl - 1);
        }

        private void text(String t) {
            if (inCite) { if (noteCite != null) noteCite.append(t); return; }
            if (paras.isEmpty()) return;
            t = t.replace('\n', ' ').replace('\r', ' ');
            StringBuilder[] p = paras.get(paras.size() - 1);
            p[0].append(Docs.esc(t));   // 粗 / 斜不写标签（见 Docx.text）
            p[1].append(t);
        }

        private void endPara() {
            StringBuilder[] p = paras.remove(paras.size() - 1);
            int lv = paraLevel.remove(paraLevel.size() - 1);
            while (spans.size() > paras.size()) spans.remove(spans.size() - 1);
            String h = p[0].toString(), pl = p[1].toString();
            boolean img = h.contains("<img");
            if (pl.trim().length() == 0 && !img) return;
            if (noteBody != null && paras.size() >= noteDepth) {   // 注释正文
                if (noteBody.length() > 0) noteBody.append("<br/>");
                noteBody.append(h);
                return;
            }
            if (!paras.isEmpty()) { StringBuilder[] o = paras.get(paras.size() - 1); o[0].append(' ').append(h); o[1].append(' ').append(pl); return; }
            if (tbl > 0) { if (cell != null) { if (cell.length() > 0) cell.append(' '); cell.append(h); } return; }
            if (lv > 0 && pl.trim().length() > 80) lv = 0;
            if (lv > 0) b.block("<h" + lv + ">" + h + "</h" + lv + ">", lv, pl);
            else b.block("<p>" + h + "</p>", 0, pl);
        }
    }

    /** ODF 的长度（2.5cm、1in、30mm、12pt、100px）→ 96 dpi 像素。 */
    static int len(String v) {
        if (v == null) return 0;
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^([0-9.]+)\\s*(cm|mm|in|pt|px|pc)?$").matcher(v.trim());
            if (!m.find()) return 0;
            double d = Double.parseDouble(m.group(1));
            String u = m.group(2) == null ? "px" : m.group(2);
            double px = u.equals("cm") ? d * 37.795 : u.equals("mm") ? d * 3.7795 : u.equals("in") ? d * 96 : u.equals("pt") ? d * 96 / 72 : u.equals("pc") ? d * 16 : d;
            return (int) Math.round(px);
        } catch (Exception e) { return 0; }
    }
}
