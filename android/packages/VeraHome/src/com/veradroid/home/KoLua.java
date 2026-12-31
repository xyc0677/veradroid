package com.veradroid.home;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 只读解析 KOReader 的书设置文件（书旁边 xxx.sdr/metadata.epub.lua，批 F）：一个 “return { ... }” 的 Lua 表字面量。
 * 只认数据：表、字符串（"…" '…' 带转义 \n \t \\ \" \ddd \xhh、u 加花括号的码点、\z，和 [[…]] [==[…]==] 长字符串）、数字、true/false/nil、
 * 注释（-- 和 --[[ ]]）。不执行任何代码；遇到别的东西就报错（返回 null）。纯 Java，JVM 测试 KoLuaTest。
 *
 * 表 → LinkedHashMap：[1] 这种整数键是 Long，"name" / name= 是 String，位置值从 1 开始编号。数字 → Long 或 Double。
 */
final class KoLua {
    private final String s;
    private int i;
    private int depth;

    private KoLua(String s) { this.s = s; }

    static final class Bad extends Exception { Bad(String m) { super(m); } }

    /** 解析整个文件；不是合法的数据表返回 null。 */
    static Object parse(String src) {
        if (src == null) return null;
        try {
            KoLua p = new KoLua(src.startsWith("﻿") ? src.substring(1) : src);
            p.ws();
            if (p.s.startsWith("return", p.i) && !p.identAt(p.i + 6)) { p.i += 6; p.ws(); }
            Object v = p.value();
            p.ws();
            if (p.i < p.s.length() && p.s.charAt(p.i) == ';') { p.i++; p.ws(); }
            if (p.i != p.s.length()) throw new Bad("trailing data at " + p.i);
            return v;
        } catch (Bad e) {
            return null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean identAt(int k) { return k < s.length() && (Character.isLetterOrDigit(s.charAt(k)) || s.charAt(k) == '_'); }

    private void ws() throws Bad {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == 0x0b) { i++; continue; }
            if (c == '-' && i + 1 < s.length() && s.charAt(i + 1) == '-') {
                i += 2;
                int lvl = longOpen();
                if (lvl >= 0) { longBody(lvl); continue; }
                while (i < s.length() && s.charAt(i) != '\n') i++;
                continue;
            }
            break;
        }
    }

    /** 在 [ 上：是 [[ / [==[ 就跳过开头并返回等号个数，否则 -1（不动位置）。 */
    private int longOpen() {
        if (i >= s.length() || s.charAt(i) != '[') return -1;
        int k = i + 1, n = 0;
        while (k < s.length() && s.charAt(k) == '=') { k++; n++; }
        if (k < s.length() && s.charAt(k) == '[') { i = k + 1; return n; }
        return -1;
    }

    private String longBody(int lvl) throws Bad {
        StringBuilder close = new StringBuilder("]");
        for (int k = 0; k < lvl; k++) close.append('=');
        close.append(']');
        int end = s.indexOf(close.toString(), i);
        if (end < 0) throw new Bad("unclosed long bracket");
        String body = s.substring(i, end);
        i = end + close.length();
        if (body.startsWith("\r\n")) body = body.substring(2);
        else if (body.startsWith("\n") || body.startsWith("\r")) body = body.substring(1);
        return body;
    }

    private Object value() throws Bad {
        ws();
        if (i >= s.length()) throw new Bad("eof");
        char c = s.charAt(i);
        if (c == '{') return table();
        if (c == '"' || c == '\'') return string(c);
        if (c == '[') { int lvl = longOpen(); if (lvl >= 0) return longBody(lvl); throw new Bad("bad ["); }
        if (c == '-' || c == '.' || (c >= '0' && c <= '9')) return number();
        if (word("true")) return Boolean.TRUE;
        if (word("false")) return Boolean.FALSE;
        if (word("nil")) return null;
        throw new Bad("unexpected '" + c + "' at " + i);
    }

    private boolean word(String w) {
        if (s.startsWith(w, i) && !identAt(i + w.length())) { i += w.length(); return true; }
        return false;
    }

    private Map<Object, Object> table() throws Bad {
        if (++depth > 64) throw new Bad("too deep");
        i++;   // {
        Map<Object, Object> t = new LinkedHashMap<Object, Object>();
        long pos = 1;
        while (true) {
            ws();
            if (i >= s.length()) throw new Bad("unclosed table");
            char c = s.charAt(i);
            if (c == '}') { i++; break; }
            Object key = null, val;
            boolean keyed = false;
            if (c == '[' && longOpenPeek() < 0) {
                i++;
                key = value();
                ws();
                expect(']');
                ws();
                expect('=');
                keyed = true;
            } else if (Character.isLetter(c) || c == '_') {
                int st = i;
                while (identAt(i)) i++;
                String name = s.substring(st, i);
                ws();
                if (i < s.length() && s.charAt(i) == '=' && !(i + 1 < s.length() && s.charAt(i + 1) == '=')) { i++; key = name; keyed = true; }
                else i = st;
            }
            val = value();
            if (keyed) {
                if (key instanceof Double && ((Double) key) == Math.rint((Double) key)) key = Long.valueOf(((Double) key).longValue());
                if (key == null) throw new Bad("nil key");
                if (val != null) t.put(key, val); else t.remove(key);
            } else {
                if (val != null) t.put(Long.valueOf(pos), val);
                pos++;
            }
            ws();
            if (i < s.length() && (s.charAt(i) == ',' || s.charAt(i) == ';')) { i++; continue; }
            ws();
            if (i < s.length() && s.charAt(i) == '}') { i++; break; }
            throw new Bad("expected , or } at " + i);
        }
        depth--;
        return t;
    }

    private int longOpenPeek() { int save = i; int l = longOpen(); i = save; return l; }

    private void expect(char c) throws Bad {
        if (i >= s.length() || s.charAt(i) != c) throw new Bad("expected " + c + " at " + i);
        i++;
    }

    private Object number() throws Bad {
        int st = i;
        boolean neg = false;
        if (s.charAt(i) == '-') { neg = true; i++; }
        if (s.startsWith("0x", i) || s.startsWith("0X", i)) {
            i += 2;
            int hs = i;
            while (i < s.length() && Character.digit(s.charAt(i), 16) >= 0) i++;
            if (hs == i) throw new Bad("bad hex");
            long v = Long.parseLong(s.substring(hs, i), 16);
            return neg ? -v : v;
        }
        while (i < s.length() && "0123456789.eE+-".indexOf(s.charAt(i)) >= 0) {
            char c = s.charAt(i);
            if ((c == '+' || c == '-') && !(s.charAt(i - 1) == 'e' || s.charAt(i - 1) == 'E')) break;
            i++;
        }
        String n = s.substring(st, i);
        if (n.equals("-") || n.isEmpty()) throw new Bad("bad number");
        if (n.equals("-nan") || n.equals("nan")) return Double.NaN;
        try {
            if (n.indexOf('.') < 0 && n.indexOf('e') < 0 && n.indexOf('E') < 0) return Long.parseLong(n);
            return Double.parseDouble(n);
        } catch (NumberFormatException e) {
            throw new Bad("bad number " + n);
        }
    }

    private String string(char q) throws Bad {
        i++;
        StringBuilder b = new StringBuilder();
        java.io.ByteArrayOutputStream raw = null;   // \ddd / \xhh 是字节：攒起来按 UTF-8 解
        while (true) {
            if (i >= s.length()) throw new Bad("unclosed string");
            char c = s.charAt(i++);
            if (c == q) break;
            if (c == '\n') throw new Bad("newline in string");
            if (c != '\\') { raw = flush(raw, b); b.append(c); continue; }
            if (i >= s.length()) throw new Bad("bad escape");
            char e = s.charAt(i++);
            switch (e) {
            case 'n': raw = flush(raw, b); b.append('\n'); break;
            case 't': raw = flush(raw, b); b.append('\t'); break;
            case 'r': raw = flush(raw, b); b.append('\r'); break;
            case 'a': raw = flush(raw, b); b.append('\007'); break;
            case 'b': raw = flush(raw, b); b.append('\b'); break;
            case 'f': raw = flush(raw, b); b.append('\f'); break;
            case 'v': raw = flush(raw, b); b.append('\013'); break;
            case '\\': raw = flush(raw, b); b.append('\\'); break;
            case '"': raw = flush(raw, b); b.append('"'); break;
            case '\'': raw = flush(raw, b); b.append('\''); break;
            case '\n': raw = flush(raw, b); b.append('\n'); if (i < s.length() && s.charAt(i) == '\r') i++; break;
            case '\r': raw = flush(raw, b); b.append('\n'); if (i < s.length() && s.charAt(i) == '\n') i++; break;
            case 'z': raw = flush(raw, b); while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; break;
            case 'x': {
                if (i + 2 > s.length()) throw new Bad("bad \\x");
                int v = Integer.parseInt(s.substring(i, i + 2), 16);
                i += 2;
                if (raw == null) raw = new java.io.ByteArrayOutputStream();
                raw.write(v);
                break;
            }
            case 'u': {
                raw = flush(raw, b);
                if (i >= s.length() || s.charAt(i) != '{') throw new Bad("bad \\u");
                int end = s.indexOf('}', i);
                if (end < 0) throw new Bad("bad \\u");
                b.appendCodePoint(Integer.parseInt(s.substring(i + 1, end), 16));
                i = end + 1;
                break;
            }
            default:
                if (e >= '0' && e <= '9') {
                    int v = e - '0', n = 1;
                    while (n < 3 && i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') { v = v * 10 + (s.charAt(i++) - '0'); n++; }
                    if (v > 255) throw new Bad("bad \\ddd");
                    if (raw == null) raw = new java.io.ByteArrayOutputStream();
                    raw.write(v);
                } else throw new Bad("bad escape \\" + e);
            }
        }
        flush(raw, b);
        return b.toString();
    }

    private static java.io.ByteArrayOutputStream flush(java.io.ByteArrayOutputStream raw, StringBuilder b) {
        if (raw != null && raw.size() > 0) {
            try { b.append(new String(raw.toByteArray(), "UTF-8")); } catch (java.io.UnsupportedEncodingException ignored) { }
        }
        return null;
    }

    // ------------------------------------------------------------------ KOReader 的划线 / 笔记

    static final class Ann {
        String text = "", note = "", chapter = "";
        long time;           // 毫秒
        int pageno = -1;     // KOReader 里的页码（排版相关，只作参考）
        int fragment = -1;   // EPUB：/body/DocFragment[N] → 书脊第 N 个文件（从 0 起）
        boolean bookmark;    // 书签（没有划线原文）
    }

    static String str(Object o) { return o instanceof String ? (String) o : o == null ? "" : String.valueOf(o); }

    @SuppressWarnings("unchecked")
    static Map<Object, Object> map(Object o) { return o instanceof Map ? (Map<Object, Object>) o : null; }

    /** 表里的位置值（[1] [2] …）按顺序 */
    static List<Object> list(Object o) {
        List<Object> out = new ArrayList<Object>();
        Map<Object, Object> m = map(o);
        if (m == null) return out;
        List<Long> keys = new ArrayList<Long>();
        for (Object k : m.keySet()) if (k instanceof Long) keys.add((Long) k);
        Collections.sort(keys);
        for (Long k : keys) out.add(m.get(k));
        return out;
    }

    private static final Pattern FRAG = Pattern.compile("DocFragment\\[(\\d+)\\]");
    private static final Pattern DT = Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2})[ T](\\d{2}):(\\d{2}):(\\d{2})");

    static long dateTime(String s, TimeZone tz) {
        Matcher m = DT.matcher(s == null ? "" : s);
        if (!m.find()) return 0;
        Calendar c = Calendar.getInstance(tz == null ? TimeZone.getDefault() : tz, Locale.US);
        c.clear();
        c.set(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)) - 1, Integer.parseInt(m.group(3)),
            Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)), Integer.parseInt(m.group(6)));
        return c.getTimeInMillis();
    }

    private static int fragOf(Object pos) {
        Matcher m = FRAG.matcher(str(pos));
        return m.find() ? Integer.parseInt(m.group(1)) - 1 : -1;
    }

    private static int intOf(Object o) {
        if (o instanceof Long) return (int) (long) (Long) o;
        if (o instanceof Double) return (int) (double) (Double) o;
        try { return Integer.parseInt(str(o).trim()); } catch (Exception e) { return -1; }
    }

    /**
     * metadata.*.lua 解析结果 → 划线和笔记。新格式（KOReader 2024.04 起）：annotations = { {text, note, chapter, datetime, pos0, pos1, pageno}, … }，
     * 没有 pos0 的是书签。老格式：highlight = { [页] = { {text, chapter, datetime, pos0} } } + bookmarks = { {notes=原文, text=笔记, highlighted=true, datetime} }。
     * 按时间排好。
     */
    static List<Ann> annotations(Object root, TimeZone tz) {
        List<Ann> out = new ArrayList<Ann>();
        Map<Object, Object> r = map(root);
        if (r == null) return out;
        if (r.get("annotations") != null) {
            for (Object o : list(r.get("annotations"))) {
                Map<Object, Object> a = map(o);
                if (a == null) continue;
                Ann n = new Ann();
                n.text = str(a.get("text")).trim();
                n.note = str(a.get("note")).trim();
                n.chapter = str(a.get("chapter")).trim();
                n.time = dateTime(str(a.get("datetime")), tz);
                n.pageno = a.get("pageno") != null ? intOf(a.get("pageno")) : intOf(a.get("page"));
                Object p0 = a.get("pos0") != null ? a.get("pos0") : a.get("page");
                n.fragment = fragOf(p0);
                n.bookmark = a.get("pos0") == null;
                if (n.bookmark) { if (n.note.length() == 0) continue; n.text = ""; }
                if (n.text.length() == 0 && n.note.length() == 0) continue;
                out.add(n);
            }
        } else {
            // 老格式：先收 highlight，再用 bookmarks 里的同一时间（或同一原文）找笔记
            Map<Object, Object> hl = map(r.get("highlight"));
            if (hl != null) {
                for (Object page : hl.values()) {
                    for (Object o : list(page)) {
                        Map<Object, Object> a = map(o);
                        if (a == null) continue;
                        Ann n = new Ann();
                        n.text = str(a.get("text")).trim();
                        n.chapter = str(a.get("chapter")).trim();
                        n.time = dateTime(str(a.get("datetime")), tz);
                        n.fragment = fragOf(a.get("pos0"));
                        if (n.text.length() > 0) out.add(n);
                    }
                }
            }
            for (Object o : list(r.get("bookmarks"))) {
                Map<Object, Object> a = map(o);
                if (a == null) continue;
                boolean high = Boolean.TRUE.equals(a.get("highlighted"));
                String quote = str(a.get("notes")).trim();
                String text = str(a.get("text")).trim();
                long t = dateTime(str(a.get("datetime")), tz);
                if (high) {
                    // text 是“第 N 页 原文 @ 时间”这种自动生成的，KOReader 有笔记时才换成用户写的
                    boolean auto = text.length() == 0 || text.contains(quote) && text.contains("@");
                    Ann host = null;
                    for (Ann n : out) if (n.time == t && t > 0 || n.text.equals(quote)) { host = n; break; }
                    if (host == null && quote.length() > 0) {
                        host = new Ann(); host.text = quote; host.chapter = str(a.get("chapter")).trim(); host.time = t; host.fragment = fragOf(a.get("pos0"));
                        out.add(host);
                    }
                    if (host != null && !auto) host.note = text;
                } else if (text.length() > 0 && !text.contains("@")) {
                    Ann n = new Ann(); n.bookmark = true; n.note = text; n.chapter = str(a.get("chapter")).trim(); n.time = t; n.fragment = fragOf(a.get("page"));
                    out.add(n);
                }
            }
        }
        Collections.sort(out, new Comparator<Ann>() { @Override public int compare(Ann a, Ann b) { return Long.compare(a.time, b.time); } });
        return out;
    }

    /** doc_props 里的书名、作者（没有就空）。 */
    static String[] titleAuthor(Object root) {
        Map<Object, Object> r = map(root);
        Map<Object, Object> p = r == null ? null : map(r.get("doc_props"));
        if (p == null && r != null) p = map(r.get("stats"));
        if (p == null) return new String[] { "", "" };
        return new String[] { str(p.get("title")).trim(), str(p.get("authors")).replace('\n', ',').trim() };
    }
}
