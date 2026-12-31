package com.veradroid.home;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * R39 丛书分卷归组的纯 Java 部分（不 import android.*，tests-jvm/SeriesTest 在电脑上测）：
 *   1. 书名规则：没有元数据时从书名里认出“系列名 + 卷号”（三体 1、xxx 第一卷、卷二、（上）（中）（下）、Vol. 3、全角数字、中文数字）。
 *      宁可认不出也不要认错：拉丁字母书名只认明确的 Vol / Book / Part / # 标记（Apollo 13、Catch-22 不算）；括号里的阿拉伯数字不算
 *      （“三体 (1).epub”是浏览器重复下载的副本，不是第一卷）；没有括号、没有“卷 / 册”的“上 / 下”不算（下一站、上下五千年）。
 *   2. 归组：元数据（EPUB calibre:series / EPUB3 belongs-to-collection、CBZ ComicInfo、FB2 sequence）和手动设置优先，书名规则兜底；
 *      书名规则认出来的、作者都知道却不一样的不归到一起；一组至少两本才叠成一摞。
 *   3. 卷内排序：按卷号，卷号一样（同一卷的 EPUB 和 MOBI）按书名自然排序。
 * 所有方法都不抛异常。书库每次排完序后调 group（1000 本 JVM 上几毫秒，见 series-test.sh），书名规则的结果由调用方按书名缓存。
 */
final class Series {
    private Series() { }

    /** 从书名认出的系列：显示名、归组用的键、卷号。 */
    static final class Hit {
        final String name, key;
        final double index;
        Hit(String name, double index) { this.name = name; this.key = key(name); this.index = index; }
        @Override public String toString() { return name + "#" + fmt(index); }
    }

    // ------------------------------------------------------------------ 数字

    private static final String CN_DIGITS = "零〇一二三四五六七八九", CN_FORMAL = "零〇壹贰叁肆伍陆柒捌玖";
    private static final String ROMAN_U = "ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩⅪⅫ";

    /** 全角数字、字母、空格换成半角。 */
    static String half(String s) {
        if (s == null) return "";
        StringBuilder b = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            char r = c >= '！' && c <= '～' && !(c == '（' || c == '）' || c == '：' || c == '，') ? (char) (c - 0xFEE0)
                : c == '　' ? ' ' : c;
            if (r != c && b == null) { b = new StringBuilder(s.length()); b.append(s, 0, i); }
            if (b != null) b.append(r);
        }
        return b == null ? s : b.toString();
    }

    /** 中文数字（一 … 九十九、百、两、大写壹贰叁）→ 整数；认不出返回 -1。 */
    static int cn(String s) {
        if (s == null || s.length() == 0 || s.length() > 5) return -1;
        int total = 0, cur = -1;
        boolean any = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int d = CN_DIGITS.indexOf(c);
            if (d < 0) d = CN_FORMAL.indexOf(c);
            if (d >= 0) { d = d <= 1 ? 0 : d - 1; cur = d; any = true; continue; }
            if (c == '两') { cur = 2; any = true; continue; }
            if (c == '十' || c == '拾') { total += (cur < 0 ? 1 : cur) * 10; cur = -1; any = true; continue; }
            if (c == '百' || c == '佰') { total += (cur < 0 ? 1 : cur) * 100; cur = -1; any = true; continue; }
            return -1;
        }
        if (!any) return -1;
        return total + (cur < 0 ? 0 : cur);
    }

    /** 罗马数字（Ⅰ…Ⅻ 单字、ASCII I…XX）→ 整数；认不出 -1。 */
    static int roman(String s) {
        if (s == null || s.length() == 0) return -1;
        if (s.length() == 1 && ROMAN_U.indexOf(s.charAt(0)) >= 0) return ROMAN_U.indexOf(s.charAt(0)) + 1;
        String u = s.toUpperCase(Locale.US);
        if (!u.matches("X{0,2}(IX|IV|V?I{0,3})") || u.length() == 0) return -1;
        int v = 0, prev = 0;
        for (int i = u.length() - 1; i >= 0; i--) {
            int x = u.charAt(i) == 'I' ? 1 : u.charAt(i) == 'V' ? 5 : 10;
            v += x < prev ? -x : x;
            prev = Math.max(prev, x);
        }
        return v;
    }

    private static final String[] EN_NUM = { "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve" };

    /** 卷号文字 → 数：阿拉伯（可带小数，calibre 的 2.0 / 1.5）、全角、中文、罗马、英文 one…twelve；认不出 NaN。 */
    static double num(String s) {
        if (s == null) return Double.NaN;
        String t = half(s).trim();
        if (t.length() == 0) return Double.NaN;
        if (t.matches("\\d{1,4}(\\.\\d{1,3})?")) { try { return Double.parseDouble(t); } catch (NumberFormatException e) { return Double.NaN; } }
        int c = cn(t);
        if (c >= 0) return c;
        int r = roman(t);
        if (r > 0) return r;
        String lo = t.toLowerCase(Locale.US);
        for (int i = 0; i < EN_NUM.length; i++) if (EN_NUM[i].equals(lo)) return i + 1;
        return Double.NaN;
    }

    static String fmt(double d) {
        if (Double.isNaN(d)) return "";
        return d == Math.floor(d) && Math.abs(d) < 1e6 ? String.valueOf((long) d) : String.valueOf(d);
    }

    // ------------------------------------------------------------------ 书名规则

    /** 卷号：阿拉伯 / 中文 / 大写中文 / Ⅰ…Ⅻ。 */
    private static final String N = "(\\d{1,3}(?:\\.\\d)?|[零〇一二三四五六七八九十百两壹贰叁肆伍陆柒捌玖拾]{1,4}|[ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩⅪⅫ])";
    /** 系列名和卷号之间、卷号和副标题之间的分隔。 */
    private static final String SEP = "[\\s_\\-·・:：,，、—~]";
    private static final String OPEN = "[（(\\[【〔「]", CLOSE = "[)）\\]】〕」]";

    /** 第 N 卷 / 部 / 册 / 集 / 辑 / 本 / 季 / 篇（“部分”不算）；后面可以直接接副标题。 */
    private static final Pattern P_DI = Pattern.compile("^(.+?)" + SEP + "*" + OPEN + "?第\\s*" + N + "\\s*([卷部册集辑本季篇])(?!分)" + CLOSE + "?(?:" + SEP + "*(.*))?$");
    /** 卷 N / 卷之 N：后面必须是结尾或分隔（“卷积神经网络”不算）。 */
    private static final Pattern P_JUAN = Pattern.compile("^(.+?)" + SEP + "*" + OPEN + "?卷之?\\s*" + N + CLOSE + "?(?:" + SEP + "+(.*))?$");
    /** （上）（中）（下）/（上册）、或者不带括号但带“卷 / 册 / 部 / 集 / 篇”的“上册”“下卷”。 */
    private static final Pattern P_UD_BR = Pattern.compile("^(.+?)\\s*" + OPEN + "\\s*([上中下])\\s*[卷册部集篇]?\\s*" + CLOSE + "$");
    private static final Pattern P_UD = Pattern.compile("^(.+?)" + SEP + "*([上中下])([卷册部集篇])$");
    /** 拉丁标记：Vol. 3 / Volume 3 / v01 / Book 2 / Part II / Tome 4 / Band 2 / Bd. 2 / #12。 */
    private static final Pattern P_EN = Pattern.compile("(?i)^(.+?)(?:" + SEP + "|[(\\[,.])+(?:vol(?:ume)?\\.?|v(?=\\d)|book|bk\\.|part|pt\\.|tome|band|bd\\.|#)\\s*"
        + "(\\d{1,3}(?:\\.\\d)?|[ivx]{1,5}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)(?![a-z0-9])[)\\]]?(?:" + SEP + "*[:.\\-,]?\\s*(.*))?$");
    /** 括号里的中文数字：明朝那些事儿（一）。括号里的阿拉伯数字不算（下载副本“xxx (1)”）。 */
    private static final Pattern P_BR_CN = Pattern.compile("^(.+?)\\s*" + OPEN + "\\s*([一二三四五六七八九十壹贰叁肆伍陆柒捌玖拾]{1,3})\\s*" + CLOSE + "$");
    /** 汉字 / 假名书名后面直接（或隔空格）跟卷号，后面是结尾或“分隔 + 副标题”：三体 1、三体2：黑暗森林、鬼吹灯2、進撃の巨人 3、三体 II。 */
    private static final Pattern P_CJK = Pattern.compile("^(.*[\\u3040-\\u30ff\\u3400-\\u9fff\\uf900-\\ufaff》」』])" + SEP + "*"
        + "(\\d{1,3}|[ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩⅪⅫ]|(?<=\\s)[IVX]{1,4})(?:(?:" + SEP + "|[（(])+(.+))?$");

    /** 书名末尾的版本 / 格式标签：（精校版）[epub] 【完整版】 —— 不是卷号，认之前先去掉。 */
    private static final Pattern TAIL_TAG = Pattern.compile("(?i)\\s*" + OPEN + "[^)）\\]】〕」]*(版|校|全本|完本|完结|典藏|插图|epub|mobi|azw3?|pdf|txt|kindle|kf8)[^)）\\]】〕」]*" + CLOSE + "\\s*$");

    /** 不能当系列名的：空、纯数字 / 符号、浏览器 / 系统给的默认文件名。 */
    private static boolean badBase(String b) {
        String k = key(b);
        if (k.length() == 0) return true;
        if (k.matches("[0-9]+")) return true;
        boolean letter = false;
        for (int i = 0; i < k.length(); i++) if (Character.isLetter(k.charAt(i))) { letter = true; break; }
        if (!letter) return true;
        return k.equals("下载") || k.equals("download") || k.equals("未命名") || k.equals("untitled") || k.equals("新建文本文档")
            || k.equals("新建文档") || k.equals("document") || k.equals("book") || k.equals("第") || k.equals("卷");
    }

    /** 系列名两头去掉分隔符、书名号。 */
    private static String trimBase(String b) {
        String t = b.trim();
        t = t.replaceAll("^[\\s_\\-·・:：,，、—~]+|[\\s_\\-·・:：,，、—~]+$", "");
        if (t.startsWith("《") && t.endsWith("》") && t.indexOf('》') == t.length() - 1) t = t.substring(1, t.length() - 1);
        else if (t.startsWith("《") && t.indexOf('》') < 0) t = t.substring(1);
        return t.trim();
    }

    private static Hit hit(String base, double idx) {
        String b = trimBase(base);
        if (Double.isNaN(idx) || idx < 0 || idx > 300 || b.length() < 1 || badBase(b)) return null;
        // 只有一个字的系列名（“书 1”）太容易误判
        if (key(b).length() < 2) return null;
        return new Hit(b, idx);
    }

    /**
     * 先粗看一眼：书名里连一个可能是卷号的字（数字、全角数字、第 / 卷 / 上中下、中文数字、Ⅰ…Ⅻ、拉丁字母 v / b / p / t / #）都没有，
     * 就不跑正则（大书库里大部分书名是这样；单核机型上正则是归组里最贵的一步）。
     */
    static boolean maybe(String t) {
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c >= '0' && c <= '9' || c >= '\uFF10' && c <= '\uFF19' || c == '#') return true;
            if (c == '第' || c == '卷' || c == '上' || c == '中' || c == '下') return true;
            if (c >= '\u2160' && c <= '\u216B') return true;
            if (CN_DIGITS.indexOf(c) >= 0 || CN_FORMAL.indexOf(c) >= 0 || c == '十' || c == '拾' || c == '两' || c == '百') return true;
            if (c == 'v' || c == 'V' || c == 'b' || c == 'B' || c == 'p' || c == 'P' || c == 't' || c == 'T' || c == 'I' || c == 'X' || c == 'o' || c == 'O') return true;
        }
        return false;
    }

    /** 从书名认系列；认不出返回 null。 */
    static Hit fromTitle(String title) {
        try {
            if (title == null || !maybe(title)) return null;
            String t = half(title).replaceAll("[\\s\\u00a0]+", " ").trim();
            for (int i = 0; i < 3; i++) { Matcher m = TAIL_TAG.matcher(t); if (!m.find() || m.start() == 0) break; t = t.substring(0, m.start()).trim(); }
            if (t.length() < 2 || t.length() > 120) return null;
            Matcher m = P_DI.matcher(t);
            if (m.matches()) { Hit h = hit(m.group(1), num(m.group(2))); if (h != null) return h; }
            m = P_JUAN.matcher(t);
            if (m.matches()) { Hit h = hit(m.group(1), num(m.group(2))); if (h != null) return h; }
            m = P_UD_BR.matcher(t);
            if (m.matches()) return hit(m.group(1), ud(m.group(2)));
            m = P_UD.matcher(t);
            if (m.matches()) return hit(m.group(1), ud(m.group(2)));
            m = P_BR_CN.matcher(t);
            if (m.matches()) return hit(m.group(1), num(m.group(2)));
            m = P_EN.matcher(t);
            if (m.matches()) return hit(m.group(1), num(m.group(2)));
            m = P_CJK.matcher(t);
            if (m.matches()) {
                String base = m.group(1);
                // “三体 2”：系列名前面的部分不能以“第”结尾（那是“第 2”）；“2023 年”“3 种”之类单位直接接在数字后面的不会匹配（要分隔）
                if (base.endsWith("第") || base.endsWith("卷")) return null;
                String tail = m.group(3);
                if (tail != null && tail.matches("^[版年月日号期届次个种岁天章节回话].*")) return null;
                return hit(base, num(m.group(2)));
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static double ud(String s) { return "上".equals(s) ? 1 : "中".equals(s) ? 2 : 3; }

    /** 归组用的键：小写、全角转半角、去掉空白和标点（《三体》、三体、三 体 是同一个）。 */
    static String key(String s) {
        if (s == null) return "";
        String t = half(s).toLowerCase(Locale.US);
        StringBuilder b = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isLetterOrDigit(c)) b.append(c);
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ 归组

    /** 一本书归组要用的东西。ref 是调用方自己的对象（Lib.Book）。 */
    static final class In {
        Object ref;
        String title = "", author = "", path = "";
        /** 元数据里的系列和卷号（没有是空串 / NaN）。 */
        String metaSeries = "";
        double metaIndex = Double.NaN;
        /** 手动：manual != null 时用它（index 可以 NaN）；removed = 用户“移出系列”。 */
        String manual;
        double manualIndex = Double.NaN;
        boolean removed;
        /** 书名规则的结果（调用方可以传缓存好的；null 时按 title 现算，NO_HIT 表示算过了、没有）。 */
        Hit titleHit;
        boolean titleHitKnown;
        // 结果
        String seriesKey, seriesName;
        double index = Double.NaN;
    }

    /** 一摞：显示名、键、按卷号排好的各卷。 */
    static final class Group {
        String name, key;
        final List<In> vols = new ArrayList<In>();
    }

    private static Hit titleHit(In b) {
        if (!b.titleHitKnown) { b.titleHit = fromTitle(b.title); b.titleHitKnown = true; }
        return b.titleHit;
    }

    private static String auKey(String a) { return key(a); }

    /**
     * 给排好序的书分组：返回和 in 同样顺序的列表，元素是 In（单本）或 Group（一摞，放在它第一本出现的位置）。
     * 每个 In 的 seriesKey / seriesName / index 会填上（不成组的也填，系列页、下一卷用）。
     */
    static List<Object> group(List<In> in) {
        // 1. 每本书的系列来源：手动 > 元数据 > 书名规则
        Map<String, List<In>> strong = new LinkedHashMap<String, List<In>>();   // 键 → 手动 / 元数据
        Map<String, List<In>> weak = new LinkedHashMap<String, List<In>>();     // 键|作者 → 书名规则
        Map<String, String> strongName = new HashMap<String, String>();
        List<In> bare = new ArrayList<In>();
        for (In b : in) {
            b.seriesKey = null; b.seriesName = null; b.index = Double.NaN;
            if (b.removed) continue;
            String name = null; double idx = Double.NaN;
            if (b.manual != null && key(b.manual).length() > 0) { name = b.manual.trim(); idx = b.manualIndex; }
            else if (b.metaSeries != null && key(b.metaSeries).length() > 0) { name = b.metaSeries.trim(); idx = b.metaIndex; }
            if (name != null) {
                String k = key(name);
                List<In> l = strong.get(k);
                if (l == null) { strong.put(k, l = new ArrayList<In>()); strongName.put(k, name); }
                l.add(b);
                b.seriesKey = k; b.seriesName = name; b.index = idx;
                continue;
            }
            Hit h = titleHit(b);
            if (h != null) {
                String wk = h.key + "|" + auKey(b.author);
                List<In> l = weak.get(wk);
                if (l == null) weak.put(wk, l = new ArrayList<In>());
                l.add(b);
                b.seriesKey = h.key; b.seriesName = h.name; b.index = h.index;
            } else bare.add(b);
        }
        // 2. 书名规则里没写作者的，同名系列只有一个有作者的那组时并过去
        Map<String, List<String>> byKey = new HashMap<String, List<String>>();
        for (String wk : weak.keySet()) {
            String k = wk.substring(0, wk.indexOf('|'));
            List<String> l = byKey.get(k);
            if (l == null) byKey.put(k, l = new ArrayList<String>());
            l.add(wk);
        }
        for (Map.Entry<String, List<String>> e : byKey.entrySet()) {
            String noAu = e.getKey() + "|";
            if (!e.getValue().contains(noAu) || e.getValue().size() != 2) continue;
            String other = e.getValue().get(0).equals(noAu) ? e.getValue().get(1) : e.getValue().get(0);
            weak.get(other).addAll(weak.remove(noAu));
        }
        // 3. 书名规则的组并进同名的元数据 / 手动系列（作者对得上，或有一边不知道作者）
        for (String wk : new ArrayList<String>(weak.keySet())) {
            String k = wk.substring(0, wk.indexOf('|')), au = wk.substring(wk.indexOf('|') + 1);
            List<In> s = strong.get(k);
            if (s == null) continue;
            boolean okAu = au.length() == 0;
            boolean anyAu = false;
            for (In x : s) { String xa = auKey(x.author); if (xa.length() > 0) { anyAu = true; if (xa.equals(au)) okAu = true; } }
            if (okAu || !anyAu) s.addAll(weak.remove(wk));
        }
        // 4. 不带卷号的同名书（“三体” + “三体2：黑暗森林” + “三体3”）：组里都是书名规则认的、没有第 1 卷、作者对得上时算第 1 卷
        //    先按系列键把书名规则的组索引好，每本书只查一次表（书多时不做 n×m 的比较）
        Map<String, List<String>> weakByKey = new HashMap<String, List<String>>();
        for (String wk : weak.keySet()) {
            String gk = wk.substring(0, wk.indexOf('|'));
            List<String> l = weakByKey.get(gk);
            if (l == null) weakByKey.put(gk, l = new ArrayList<String>());
            l.add(wk);
        }
        if (!weakByKey.isEmpty()) for (In b : bare) {
            List<String> cands = weakByKey.get(key(b.title));
            if (cands == null) continue;
            String ba = auKey(b.author);
            for (String wk : cands) {
                String au = wk.substring(wk.indexOf('|') + 1);
                if (au.length() > 0 && ba.length() > 0 && !au.equals(ba)) continue;
                List<In> l = weak.get(wk);
                boolean has1 = false, allNum = true;
                for (In x : l) { if (x.index <= 1) has1 = true; if (Double.isNaN(x.index)) allNum = false; }
                if (has1 || !allNum) continue;
                l.add(b);
                b.seriesKey = l.get(0).seriesKey; b.seriesName = l.get(0).seriesName; b.index = 1;
                break;
            }
        }
        // 5. 至少两本才成一摞；按卷号排。摞放在排序里最靠前的那一本的位置（一遍扫完，书多时不做 n×m 的查找）
        Map<In, List<In>> owner = new HashMap<In, List<In>>();
        List<List<In>> all = new ArrayList<List<In>>(strong.values());
        all.addAll(weak.values());
        for (List<In> l : all) if (l.size() >= 2) for (In x : l) owner.put(x, l);
        java.util.Set<List<In>> placed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<List<In>, Boolean>());
        List<Object> out = new ArrayList<Object>(in.size());
        for (In b : in) {
            List<In> l = owner.get(b);
            if (l == null) { out.add(b); continue; }
            if (!placed.add(l)) continue;
            Group g = new Group();
            g.vols.addAll(l);
            sortVolumes(g.vols);
            g.key = l.get(0).seriesKey;
            g.name = displayName(g.vols, strongName.get(g.key));
            for (In x : g.vols) x.seriesKey = g.key;
            out.add(g);
        }
        return out;
    }

    private static String displayName(List<In> vols, String strong) {
        if (strong != null && strong.length() > 0) return strong;
        for (In x : vols) if (x.seriesName != null && x.seriesName.length() > 0 && x.titleHit != null) return x.seriesName;
        return vols.get(0).seriesName != null ? vols.get(0).seriesName : vols.get(0).title;
    }

    /** 按卷号排（没有卷号的放最后），卷号一样按书名自然排序，再按路径。 */
    static void sortVolumes(List<In> vols) {
        Collections.sort(vols, new Comparator<In>() {
            @Override public int compare(In a, In b) {
                boolean an = Double.isNaN(a.index), bn = Double.isNaN(b.index);
                if (an != bn) return an ? 1 : -1;
                if (!an) { int r = Double.compare(a.index, b.index); if (r != 0) return r; }
                int r = natural(a.title, b.title);
                return r != 0 ? r : a.path.compareTo(b.path);
            }
        });
    }

    /** 自然排序：数字按大小（卷2 < 卷10）。 */
    static int natural(String a, String b) {
        a = a == null ? "" : a; b = b == null ? "" : b;
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char x = a.charAt(i), y = b.charAt(j);
            if (Character.isDigit(x) && Character.isDigit(y)) {
                int si = i, sj = j;
                while (i < a.length() && Character.isDigit(a.charAt(i))) i++;
                while (j < b.length() && Character.isDigit(b.charAt(j))) j++;
                String na = a.substring(si, i).replaceFirst("^0+(?=.)", ""), nb = b.substring(sj, j).replaceFirst("^0+(?=.)", "");
                if (na.length() != nb.length()) return na.length() - nb.length();
                int r = na.compareTo(nb);
                if (r != 0) return r;
            } else {
                if (x != y) return x - y;
                i++; j++;
            }
        }
        return (a.length() - i) - (b.length() - j);
    }

    /** 排好序的卷里，path 的下一卷（没有返回 null）。 */
    static In next(List<In> vols, String path) {
        for (int i = 0; i < vols.size() - 1; i++) if (vols.get(i).path.equals(path)) {
            In cur = vols.get(i);
            for (int j = i + 1; j < vols.size(); j++) {
                In n = vols.get(j);
                // 同一卷的另一个格式（EPUB 和 MOBI 都在）不算下一卷
                if (!Double.isNaN(cur.index) && !Double.isNaN(n.index) && n.index == cur.index) continue;
                return n;
            }
            return null;
        }
        return null;
    }
}
