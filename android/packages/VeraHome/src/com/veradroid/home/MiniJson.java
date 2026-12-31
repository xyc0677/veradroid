package com.veradroid.home;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 小 JSON（批 A2）：Calibre 无线连接、RSS 订阅列表用。对象 → LinkedHashMap&lt;String,Object&gt;，数组 → ArrayList，
 * 数字 → Long（整数）或 Double，true/false → Boolean，null → NULL。写出时非 ASCII 一律 \\uXXXX（Calibre 那边按字节数算帧长，
 * 全 ASCII 最稳，和 Python json.dumps 默认一致）。纯 Java，不 import android.*（tests-jvm 直接测）。
 */
final class MiniJson {
    private MiniJson() { }

    /** JSON 的 null（Map 里放 Java null 分不清“没有这个键”）。 */
    static final Object NULL = new Object() { @Override public String toString() { return "null"; } };

    static final int MAX_DEPTH = 64;

    static Object parse(String s) {
        P p = new P(s);
        p.ws();
        Object v = p.value(0);
        p.ws();
        if (p.i != s.length()) throw new IllegalArgumentException("trailing data at " + p.i);
        return v;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> obj(Object o) { return o instanceof Map ? (Map<String, Object>) o : null; }
    @SuppressWarnings("unchecked")
    static List<Object> arr(Object o) { return o instanceof List ? (List<Object>) o : null; }

    static String str(Map<String, Object> m, String k, String def) {
        Object v = m == null ? null : m.get(k);
        return v instanceof String ? (String) v : v instanceof Number || v instanceof Boolean ? String.valueOf(v) : def;
    }
    static long num(Map<String, Object> m, String k, long def) {
        Object v = m == null ? null : m.get(k);
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof String) try { return Long.parseLong(((String) v).trim()); } catch (Exception ignored) { }
        return def;
    }
    static double dbl(Map<String, Object> m, String k, double def) {
        Object v = m == null ? null : m.get(k);
        if (v instanceof Number) return ((Number) v).doubleValue();
        return def;
    }
    static boolean bool(Map<String, Object> m, String k, boolean def) {
        Object v = m == null ? null : m.get(k);
        return v instanceof Boolean ? (Boolean) v : def;
    }
    static List<String> strings(Object o) {
        List<String> r = new ArrayList<String>();
        List<Object> a = arr(o);
        if (a != null) for (Object x : a) if (x instanceof String) r.add((String) x);
        return r;
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    static String write(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v, 0);
        return b.toString();
    }

    private static void write(StringBuilder b, Object v, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("too deep");
        if (v == null || v == NULL) b.append("null");
        else if (v instanceof String) quote(b, (String) v);
        else if (v instanceof Boolean) b.append(((Boolean) v) ? "true" : "false");
        else if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) b.append("null");
            else if (d == Math.rint(d) && Math.abs(d) < 1e15) b.append((long) d).append(".0");
            else b.append(d);
        } else if (v instanceof Number) b.append(((Number) v).longValue());
        else if (v instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Object o : ((Map<?, ?>) v).entrySet()) {
                Map.Entry<?, ?> e = (Map.Entry<?, ?>) o;
                if (!first) b.append(", ");
                first = false;
                quote(b, String.valueOf(e.getKey()));
                b.append(": ");
                write(b, e.getValue(), depth + 1);
            }
            b.append('}');
        } else if (v instanceof Iterable) {
            b.append('[');
            Iterator<?> it = ((Iterable<?>) v).iterator();
            boolean first = true;
            while (it.hasNext()) { if (!first) b.append(", "); first = false; write(b, it.next(), depth + 1); }
            b.append(']');
        } else if (v instanceof Object[]) {
            b.append('[');
            Object[] a = (Object[]) v;
            for (int i = 0; i < a.length; i++) { if (i > 0) b.append(", "); write(b, a[i], depth + 1); }
            b.append(']');
        } else quote(b, String.valueOf(v));
    }

    static void quote(StringBuilder b, String s) {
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
                    if (c < 0x20 || c > 0x7e) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        b.append('"');
    }

    private static final class P {
        final String s; int i;
        P(String s) { this.s = s; }
        void ws() { while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\n' || s.charAt(i) == '\r' || s.charAt(i) == '\t')) i++; }
        IllegalArgumentException err(String m) { return new IllegalArgumentException(m + " at " + i); }
        Object value(int depth) {
            if (depth > MAX_DEPTH) throw err("too deep");
            if (i >= s.length()) throw err("unexpected end");
            char c = s.charAt(i);
            if (c == '{') {
                i++;
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                ws();
                if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
                while (true) {
                    ws();
                    if (i >= s.length() || s.charAt(i) != '"') throw err("key expected");
                    String k = string();
                    ws();
                    if (i >= s.length() || s.charAt(i) != ':') throw err("':' expected");
                    i++; ws();
                    m.put(k, value(depth + 1));
                    ws();
                    if (i >= s.length()) throw err("unexpected end");
                    if (s.charAt(i) == ',') { i++; continue; }
                    if (s.charAt(i) == '}') { i++; return m; }
                    throw err("',' or '}' expected");
                }
            }
            if (c == '[') {
                i++;
                List<Object> a = new ArrayList<Object>();
                ws();
                if (i < s.length() && s.charAt(i) == ']') { i++; return a; }
                while (true) {
                    ws();
                    a.add(value(depth + 1));
                    ws();
                    if (i >= s.length()) throw err("unexpected end");
                    if (s.charAt(i) == ',') { i++; continue; }
                    if (s.charAt(i) == ']') { i++; return a; }
                    throw err("',' or ']' expected");
                }
            }
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return NULL; }
            if (s.startsWith("NaN", i)) { i += 3; return Double.NaN; }   // Python json.dumps 允许 NaN
            if (s.startsWith("Infinity", i)) { i += 8; return Double.POSITIVE_INFINITY; }
            if (s.startsWith("-Infinity", i)) { i += 9; return Double.NEGATIVE_INFINITY; }
            int st = i;
            boolean real = false;
            if (c == '-') i++;
            while (i < s.length()) {
                char d = s.charAt(i);
                if (d >= '0' && d <= '9') i++;
                else if (d == '.' || d == 'e' || d == 'E' || d == '+' || d == '-') { real = true; i++; }
                else break;
            }
            if (st == i || (i == st + 1 && c == '-')) throw err("bad value");
            String n = s.substring(st, i);
            try {
                if (!real) return Long.parseLong(n);
            } catch (NumberFormatException e) { /* 超过 long：按 double */ }
            try { return Double.parseDouble(n); } catch (NumberFormatException e) { throw err("bad number"); }
        }
        String string() {
            i++;
            StringBuilder b = null;
            int st = i;
            while (true) {
                if (i >= s.length()) throw err("unterminated string");
                char c = s.charAt(i);
                if (c == '"') { String r = b == null ? s.substring(st, i) : b.append(s, st, i).toString(); i++; return r; }
                if (c == '\\') {
                    if (b == null) b = new StringBuilder();
                    b.append(s, st, i);
                    if (i + 1 >= s.length()) throw err("bad escape");
                    char e = s.charAt(i + 1);
                    i += 2;
                    switch (e) {
                        case 'n': b.append('\n'); break;
                        case 'r': b.append('\r'); break;
                        case 't': b.append('\t'); break;
                        case 'b': b.append('\b'); break;
                        case 'f': b.append('\f'); break;
                        case 'u':
                            if (i + 4 > s.length()) throw err("bad \\u");
                            try { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); } catch (NumberFormatException x) { throw err("bad \\u"); }
                            i += 4;
                            break;
                        default: b.append(e);
                    }
                    st = i;
                } else i++;
            }
        }
    }
}
