package com.veradroid.home;

import java.io.IOException;
import java.io.Reader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 宽松的流式 XML 扫描（DOCX / ODT / FB2 用；纯 Java，不依赖 Android）。
 * 不建树、不校验：一边读一边吐“开标签 / 闭标签 / 文字”，文件截断或标签坏了就当作读完（已经读到的照样能用）。
 * 不展开外部实体（没有 DTD 处理，XXE 无从谈起）；只认 XML 自带的五个实体和数字实体。
 */
final class XmlScan {
    static final int END = 0, OPEN = 1, CLOSE = 2, TEXT = 3;

    private final Reader in;
    private final char[] buf = new char[16384];
    private int pos, len;
    private boolean eof;

    /** 当前标签名（原样，带前缀，例如 w:p）、属性原文、是不是自闭合；TEXT 时 text 是解码后的文字。 */
    String name = "", attrs = "", text = "";
    boolean empty;
    private boolean pendingClose;
    /** 读过的字符数（测试 / 限量用）。 */
    long consumed;

    XmlScan(Reader r) { in = r; }

    private int read() throws IOException {
        if (pos >= len) {
            if (eof) return -1;
            len = in.read(buf, 0, buf.length);
            pos = 0;
            if (len <= 0) { eof = true; len = 0; return -1; }
        }
        consumed++;
        return buf[pos++];
    }

    private int peek() throws IOException {
        if (pos >= len) {
            if (eof) return -1;
            len = in.read(buf, 0, buf.length);
            pos = 0;
            if (len <= 0) { eof = true; len = 0; return -1; }
        }
        return buf[pos];
    }

    /** 下一个事件。自闭合标签 &lt;a/&gt; 先吐 OPEN（empty = true）再吐 CLOSE。 */
    int next() throws IOException {
        if (pendingClose) { pendingClose = false; empty = false; attrs = ""; return CLOSE; }
        StringBuilder sb = null;
        while (true) {
            int c = peek();
            if (c < 0) {
                if (sb != null && sb.length() > 0) { text = decode(sb); return TEXT; }
                return END;
            }
            if (c != '<') {
                if (sb == null) sb = new StringBuilder();
                read();
                sb.append((char) c);
                if (sb.length() > 1 << 20) { text = decode(sb); return TEXT; }   // 极长的文字分段吐，免得一次占太多内存
                continue;
            }
            if (sb != null && sb.length() > 0) { text = decode(sb); return TEXT; }
            read();   // '<'
            int c2 = peek();
            if (c2 == '!') {
                read();
                int p1 = peek();
                if (p1 == '-') { skipUntil("-->"); continue; }   // 注释（开头的 "--" 也被 skipUntil 吃掉）
                if (p1 == '[') {
                    StringBuilder head = new StringBuilder();
                    while (head.length() < 7) { int x = read(); if (x < 0) return END; head.append((char) x); }
                    if (head.toString().equals("[CDATA[")) {
                        StringBuilder cd = new StringBuilder();
                        boolean ok = readUntil("]]>", cd);
                        if (cd.length() > 0) { text = cd.toString(); return TEXT; }
                        if (!ok) return END;
                        continue;
                    }
                }
                skipTag();   // <!DOCTYPE …>（里面可以套 <!ENTITY …>）
                continue;
            }
            if (c2 == '?') { skipUntil("?>"); continue; }
            StringBuilder tag = new StringBuilder();
            boolean closed = false;
            char q = 0;
            while (true) {
                int x = read();
                if (x < 0) break;
                if (q != 0) { if (x == q) q = 0; tag.append((char) x); continue; }
                if (x == '"' || x == '\'') { q = (char) x; tag.append((char) x); continue; }
                if (x == '>') { closed = true; break; }
                tag.append((char) x);
                if (tag.length() > 65536) break;   // 坏掉的标签：不无限读
            }
            if (!closed) return END;
            String t = tag.toString();
            if (t.length() == 0) continue;
            boolean isClose = t.charAt(0) == '/';
            if (isClose) t = t.substring(1);
            int e = t.length();
            boolean self = !isClose && e > 0 && t.charAt(e - 1) == '/';
            if (self) t = t.substring(0, e - 1);
            int sp = 0;
            while (sp < t.length() && !Character.isWhitespace(t.charAt(sp))) sp++;
            name = t.substring(0, sp);
            if (name.length() == 0) continue;
            attrs = sp < t.length() ? t.substring(sp) : "";
            if (isClose) { empty = false; return CLOSE; }
            empty = self;
            pendingClose = self;
            return OPEN;
        }
    }

    private void skipTag() throws IOException {
        int depth = 1;
        while (depth > 0) { int x = read(); if (x < 0) return; if (x == '<') depth++; else if (x == '>') depth--; }
    }

    private void skipUntil(String end) throws IOException { readUntil(end, null); }

    private boolean readUntil(String end, StringBuilder into) throws IOException {
        int m = 0;
        while (true) {
            int x = read();
            if (x < 0) return false;
            if (x == end.charAt(m)) { m++; if (m == end.length()) { if (into != null) into.setLength(Math.max(0, into.length() - (end.length() - 1))); return true; } }
            else m = x == end.charAt(0) ? 1 : 0;
            if (into != null) into.append((char) x);
        }
    }

    /** 当前标签的属性值（按限定名，例如 w:val；找不到再按去掉前缀的本地名找）。没有返回 null。 */
    String attr(String qname) { return attr(attrs, qname); }

    private static final java.util.Map<String, Pattern> AP = new java.util.HashMap<String, Pattern>();

    static String attr(String attrs, String qname) {
        if (attrs == null || attrs.length() == 0) return null;
        Pattern p;
        synchronized (AP) {
            p = AP.get(qname);
            if (p == null) {
                p = Pattern.compile("(?:^|\\s)" + Pattern.quote(qname) + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");
                AP.put(qname, p);
            }
        }
        Matcher m = p.matcher(attrs);
        if (!m.find()) return null;
        String v = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
        return decode(v);
    }

    /** 本地名（去掉 w: 之类的前缀）。 */
    static String local(String n) { int i = n.indexOf(':'); return i >= 0 ? n.substring(i + 1) : n; }

    static String decode(CharSequence s) {
        String t = s.toString();
        if (t.indexOf('&') < 0) return t;
        StringBuilder b = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c != '&') { b.append(c); continue; }
            int semi = t.indexOf(';', i);
            if (semi < 0 || semi - i > 10) { b.append(c); continue; }
            String ent = t.substring(i + 1, semi);
            String rep = null;
            if (ent.equals("lt")) rep = "<";
            else if (ent.equals("gt")) rep = ">";
            else if (ent.equals("amp")) rep = "&";
            else if (ent.equals("quot")) rep = "\"";
            else if (ent.equals("apos")) rep = "'";
            else if (ent.equals("nbsp")) rep = "\u00a0";
            else if (ent.startsWith("#")) {
                try {
                    int cp = ent.length() > 1 && (ent.charAt(1) == 'x' || ent.charAt(1) == 'X') ? Integer.parseInt(ent.substring(2), 16) : Integer.parseInt(ent.substring(1));
                    rep = cp > 0 && cp <= 0x10FFFF && (cp < 0xD800 || cp > 0xDFFF) ? new String(Character.toChars(cp)) : "";
                } catch (NumberFormatException ignored) { }
            }
            if (rep == null) { b.append(c); continue; }
            b.append(rep);
            i = semi;
        }
        return b.toString();
    }
}
