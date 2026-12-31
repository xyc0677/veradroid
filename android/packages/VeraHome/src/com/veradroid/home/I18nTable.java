package com.veradroid.home;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 界面文字查表（纯 Java，JVM 测试见 tests-jvm/.../I18nTableTest.java，方案见 docs/i18n.md）。
 *
 * 词条文件一行一条：中文原文 TAB 译文；“\n”“\t”“\\”是转义；# 开头是注释。
 * 原文里的 {0} {1} … 是变量（“已下载 {0} 本”），译文里按编号放回去；捕获到的变量本身是词条的话也翻译。
 * 查找顺序：精确 → 去掉首尾空白再查 → 句式 → 按换行 / “ · ” / “：”切开逐段查（每段都查到才算）→ 按标点切成几段精确词条拼起来 → 查不到返回 null。
 */
final class I18nTable {
    private final HashMap<String, String> exact = new HashMap<String, String>();
    /** 句式按第一个字面字符分桶（以变量开头的放在 KEY_WILD 桶），省得每次都把所有句式试一遍。 */
    private final HashMap<Character, List<Pat>> pats = new HashMap<Character, List<Pat>>();
    private static final Character KEY_WILD = '\0';
    private final HashMap<String, String> cache = new HashMap<String, String>();
    private static final String MISS = new String("\u0000miss");
    /** 切开“标签：值”后拼回去用的冒号（英文 ": "，日文保留全角“：”）。 */
    String colon = ": ";

    private static final class Pat {
        final Pattern re; final int[] order; final String out;
        final int lit;   // 句式里固定文字的字数：越多越具体，先试（“{0}小时{1}分钟”要排在“{0}分钟”前面）
        Pat(Pattern re, int[] order, String out, int lit) { this.re = re; this.order = order; this.out = out; this.lit = lit; }
    }

    private static final Pattern PH = Pattern.compile("\\{(\\d)\\}");

    int size() { return exact.size(); }   // 句式也记在 exact 里

    int patternCount() { int n = 0; for (List<Pat> l : pats.values()) n += l.size(); return n; }

    void load(Reader r) throws IOException {
        BufferedReader br = new BufferedReader(r);
        String line;
        while ((line = br.readLine()) != null) {
            if (line.length() == 0 || line.charAt(0) == '#') continue;
            int tab = line.indexOf('\t');
            if (tab <= 0 || tab == line.length() - 1) continue;
            put(unescape(line.substring(0, tab)), unescape(line.substring(tab + 1)));
        }
    }

    void put(String zh, String tr) {
        if (zh == null || tr == null || zh.length() == 0 || tr.length() == 0) return;
        cache.clear();
        Matcher m = PH.matcher(zh);
        exact.put(zh, tr);   // 句式原文本身（L.f 先按含 {0} 的整句查）直接命中，不会被更短的句式（“已用 {0}”）抢走
        if (!m.find()) return;
        StringBuilder re = new StringBuilder("^");
        List<Integer> order = new ArrayList<Integer>();
        int last = 0;
        m.reset();
        Character key = null;
        while (m.find()) {
            String lit = zh.substring(last, m.start());
            if (lit.length() > 0) { re.append(Pattern.quote(lit)); if (key == null) key = lit.charAt(0); }
            else if (key == null) key = KEY_WILD;
            re.append("(.+?)");
            order.add(m.group(1).charAt(0) - '0');
            last = m.end();
        }
        String tail = zh.substring(last);
        if (tail.length() > 0) re.append(Pattern.quote(tail));
        re.append('$');
        int[] o = new int[order.size()];
        for (int i = 0; i < o.length; i++) o[i] = order.get(i);
        List<Pat> l = pats.get(key);
        if (l == null) { l = new ArrayList<Pat>(); pats.put(key, l); }
        int lit = PH.matcher(zh).replaceAll("").length();
        int at = 0;
        while (at < l.size() && l.get(at).lit >= lit) at++;
        l.add(at, new Pat(Pattern.compile(re.toString(), Pattern.DOTALL), o, tr, lit));
    }

    /** 译文；查不到返回 null。 */
    synchronized String lookup(String s) {
        if (s == null || s.length() == 0) return null;
        String c = cache.get(s);
        if (c != null) return c == MISS ? null : c;
        String r = find(s, 0);
        if (cache.size() > 4000) cache.clear();
        cache.put(s, r == null ? MISS : r);
        return r;
    }

    /** 只查精确词条（不走句式、不切段），给 L.t(s, 语境) 查“原文#语境”用。 */
    synchronized String exactOnly(String s) { return exact.get(s); }

    static boolean hasCjk(String s) {
        for (int i = 0, n = s.length(); i < n; i++) {
            char ch = s.charAt(i);
            if ((ch >= 0x4e00 && ch <= 0x9fff) || (ch >= 0x3400 && ch <= 0x4dbf) || (ch >= 0x3000 && ch <= 0x303f) || (ch >= 0xff01 && ch <= 0xff5e)) return true;
        }
        return false;
    }

    /** 查一段。返回非 null 时 left = 译文里还夹着几个没翻出来的字（书名、文件名，或者没收的词条），0 = 整句都翻好了。 */
    private String find(String s, int depth) {
        left = 0;
        String r = exact.get(s);
        if (r != null) return r;
        if (!hasCjk(s)) return s;   // 数字、英文、符号：原样
        if (depth > 3) return null;
        // 首尾空白和分隔点（“  设置 ”“ · 已复习”）
        int a = 0, b = s.length();
        while (a < b && edge(s.charAt(a))) a++;
        while (b > a && edge(s.charAt(b - 1))) b--;
        if (a > 0 || b < s.length()) {
            // 有的句式自己带首尾空格（“  可用 · 共 {0}”）：先按原样试一次，整句翻得出来就用
            String raw = tryPats(pats.get(s.charAt(0)), s, depth);
            if (raw != null && left == 0) return raw;
            String core = find(s.substring(a, b), depth + 1);
            return core == null ? null : s.substring(0, a) + core + s.substring(b);
        }
        // 只翻出一部分的先记着，切段或拼接能整句翻出来就用整句的；都不行就用剩得最少的
        String best = pattern(s, depth);
        int bestLeft = left;
        if (best != null && left == 0) return best;
        String[] seps = { "\n", " · ", "：" };   // “：”：“Wi-Fi：已连接”这种标签加值
        for (String sep : seps) {
            String r2 = split(s, sep, depth);
            if (r2 == null) continue;
            if ("：".equals(sep)) r2 = r2.replace("：", colon);
            if (left == 0) return r2;
            if (best == null || left < bestLeft) { best = r2; bestLeft = left; }
        }
        r = join(s);
        left = r != null || best == null ? 0 : bestLeft;
        return r != null ? r : best;
    }

    private static boolean edge(char ch) { return Character.isWhitespace(ch) || ch == '·'; }

    /** 最近一次 find() 剩下几个字没翻出来（只在 lookup 的同步块里用）。 */
    private int left;

    private String pattern(String s, int depth) {
        String r = tryPats(pats.get(s.charAt(0)), s, depth);
        int rl = left;
        if (r != null && rl == 0) return r;
        String w = tryPats(pats.get(KEY_WILD), s, depth);
        if (w != null && (r == null || left < rl)) return w;
        left = rl;
        return r;
    }

    /** 整句翻得出来的句式优先；都只翻出一部分时用剩得最少的，一样多用最具体的那条（“今日 {0}”抢走“今日 1 分钟 · 累计 1 分钟”，走查 2.0.202）。 */
    private String tryPats(List<Pat> l, String s, int depth) {
        if (l == null) return null;
        String best = null;
        int bestLeft = 0;
        for (int i = 0, n = l.size(); i < n; i++) {
            Pat p = l.get(i);
            Matcher m = p.re.matcher(s);
            if (!m.matches()) continue;
            String out = p.out;
            int rest = 0;
            for (int g = 0; g < p.order.length; g++) {
                String v = m.group(g + 1);
                String tv = find(v, depth + 1);
                rest += tv != null ? left : hasCjk(v) ? v.length() : 0;
                out = out.replace("{" + p.order[g] + "}", tv != null ? tv : v);
            }
            out = one(out);
            if (rest == 0) { left = 0; return out; }
            if (best == null || rest < bestLeft) { best = out; bestLeft = rest; }
        }
        left = bestLeft;
        return best;
    }

    private static final Pattern ONE = Pattern.compile(
        "(?<![\\d.,/])(?<!/ )1 (book|app|file|page|day|item|font|image|picture|note|word|time|minute|hour|second|source|device|group|version|highlight|chapter|person|character|widget)s\\b");

    /** 英文句式里变量是 1 时名词用单数：“1 books” → “1 book”。“1 / 1”“2.1”“11”不动。 */
    static String one(String s) { return s.indexOf("1 ") < 0 ? s : ONE.matcher(s).replaceAll("1 $1"); }

    private String split(String s, String sep, int depth) {
        if (s.indexOf(sep) < 0) return null;
        String[] parts = s.split(Pattern.quote(sep), -1);
        StringBuilder sb = new StringBuilder();
        int rest = 0;
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append(sep);
            String p = parts[i];
            if (p.length() == 0) continue;
            String t = find(p, depth + 1);
            if (t == null) return null;
            rest += left;
            sb.append(t);
        }
        left = rest;
        return sb.toString();
    }

    /**
     * 代码里用 + 拼起来的几段常量（“开启后……密码。” + “连续输错……”）：词条是一段一段收的，屏幕上是一整句。
     * 从标点后面切开，每段都有精确词条才算；先试长的。
     */
    private String join(String s) {
        int n = s.length();
        if (n < 12) return null;
        String[] piece = new String[n + 1];   // piece[i] = 从 i 开始那段的译文，next[i] = 那段的结尾；从后往前填
        int[] next = new int[n + 1];
        for (int i = n - 2; i >= 0; i--) {
            if (i > 0 && !cut(s.charAt(i - 1))) continue;
            for (int j = n; j >= i + 2; j--) {
                if (j < n && (piece[j] == null || !cut(s.charAt(j - 1)))) continue;
                String t = exact.get(s.substring(i, j));
                if (t != null) { piece[i] = t; next[i] = j; break; }
            }
        }
        if (piece[0] == null) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i = next[i]) {
            String t = piece[i];
            if (sb.length() > 0 && ".,;:!?)".indexOf(sb.charAt(sb.length() - 1)) >= 0 && !Character.isWhitespace(t.charAt(0)) && t.charAt(0) < 0x2e80) sb.append(' ');
            sb.append(t);
        }
        return sb.toString();
    }

    private static boolean cut(char ch) { return "。，；：！？）”、\n ".indexOf(ch) >= 0; }

    static String unescape(String s) {
        if (s.indexOf('\\') < 0) return s;
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                b.append(n == 'n' ? '\n' : n == 't' ? '\t' : n);
            } else b.append(ch);
        }
        return b.toString();
    }
}
