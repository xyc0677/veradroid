package com.veradroid.home;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Kindle 原生阅读器的 documents/My Clippings.txt（Kindle 自己划的线、写的笔记）解析（批 F）。纯 Java，JVM 测试 ClippingsImportTest。
 *
 * 每条之间一行 "=========="；第 1 行“书名 (作者)”，第 2 行“- 类型 + 页码 / 位置 | 添加时间”，空一行后是正文。第 2 行随固件语言变：
 *   英文  - Your Highlight on page 12 | Location 123-125 | Added on Tuesday, March 5, 2024 9:12:33 AM
 *   老英文 - Highlight Loc. 1234-36 | Added on Wednesday, March 21, 2012, 10:07 PM（结束位置只写后几位）
 *   简中  - 您在第 12 页（位置 #123-125）的标注 | 添加于 2024年3月5日星期二 下午9:12:33
 *   繁中  - 您在位置 #123-125 的畫線 | 新增於 2024年3月5日 星期二 下午9:12:33
 *   日文  - 12ページ|位置No. 123-125のハイライト |作成日: 2024年3月5日火曜日 21:12:33
 *   德文  - Ihre Markierung auf Seite 12 | Position 123-125 | Hinzugefügt am Dienstag, 5. März 2024 21:12:33
 *   法文  - Votre surlignement sur la page 12 | emplacement 123-125 | Ajouté le mardi 5 mars 2024 21:12:33
 *   西文  - Tu subrayado en la página 12 | posición 123-125 | Añadido el martes, 5 de marzo de 2024 21:12:33
 *   意文  - La tua evidenziazione a pagina 12 | posizione 123-125 | Aggiunto in data martedì 5 marzo 2024 21:12:33
 *   葡文  - Seu destaque na página 12 | posição 123-125 | Adicionado: terça-feira, 5 de março de 2024 21:12:33
 * 书签不要；笔记挂到位置对得上的划线下面；Kindle 改过范围的划线会再记一条（新的盖旧的）；完全一样的重复只留一条。
 */
final class ClippingsImport {
    private ClippingsImport() { }

    static final int HIGHLIGHT = 0, NOTE = 1, BOOKMARK = 2;

    static final class Clip {
        String title = "", author = "";
        int kind = HIGHLIGHT;
        int page = -1, locStart = -1, locEnd = -1;
        long time;              // 毫秒，0 = 读不出来
        String text = "", note = "";
    }

    static final class Book {
        final String title, author;
        final List<Clip> clips = new ArrayList<Clip>();
        Book(String t, String a) { title = t; author = a; }
    }

    // 类型关键词（小写比较）
    private static final String[] BOOKMARK_W = { "bookmark", "书签", "書籤", "ブックマーク", "lesezeichen", "signet", "marcador", "segnalibro", "marque-page", "закладка" };
    private static final String[] NOTE_W = { "note", "笔记", "筆記", "附註", "注释", "メモ", "notiz", "nota", "заметка" };

    private static final Pattern PAGE = Pattern.compile("(?i)(?:\\bpage|\\bseite|\\bpágina|\\bpagina|\\bстраница|第)\\s*#?\\s*(\\d+)|(\\d+)\\s*(?:ページ|页|頁)");
    private static final Pattern LOC = Pattern.compile("(?i)(?:\\blocation|\\bloc\\.|\\bposition|\\bemplacement|\\bposición|\\bposizione|\\bposição|\\bместо|位置\\s*(?:no\\.)?)\\s*#?\\s*(\\d+)(?:\\s*-\\s*(\\d+))?");

    /** 文件文字（已解码）→ 全部条目（书签也在，kind=BOOKMARK）。 */
    static List<Clip> parse(String s, TimeZone tz) {
        List<Clip> r = new ArrayList<Clip>();
        if (s == null) return r;
        s = s.replace("\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n');
        for (String block : s.split("\n?={8,}[ \\t]*(?:\n|$)")) {
            String[] lines = block.split("\n", -1);
            int i = 0;
            while (i < lines.length && lines[i].trim().isEmpty()) i++;
            if (i + 1 >= lines.length) continue;
            String head = lines[i].replace("\uFEFF", "").trim(), meta = lines[i + 1].trim();
            if (!meta.startsWith("-")) continue;
            Clip c = new Clip();
            String[] ta = splitTitle(head);
            c.title = ta[0];
            c.author = ta[1];
            String[] parts = meta.substring(1).split("\\|");
            String kindPart = parts[0].toLowerCase(Locale.ROOT);
            // 日文：“12ページ|位置No. 123-125のハイライト”——类型在第二段
            String kindAll = meta.toLowerCase(Locale.ROOT);
            int dateIdx = -1;
            for (int k = 0; k < parts.length; k++) if (isDatePart(parts[k])) { dateIdx = k; break; }
            String kinds = dateIdx > 0 ? join(parts, 0, dateIdx).toLowerCase(Locale.ROOT) : kindPart;
            if (has(kinds, BOOKMARK_W)) c.kind = BOOKMARK;
            else if (hasNote(kinds)) c.kind = NOTE;
            else c.kind = HIGHLIGHT;
            String where = dateIdx > 0 ? join(parts, 0, dateIdx) : (dateIdx == 0 ? "" : kindAll);
            Matcher m = PAGE.matcher(where);
            if (m.find()) c.page = toInt(m.group(1) != null ? m.group(1) : m.group(2));
            m = LOC.matcher(where);
            if (m.find()) {
                c.locStart = toInt(m.group(1));
                c.locEnd = m.group(2) != null ? fixEnd(m.group(1), m.group(2)) : c.locStart;
            }
            if (dateIdx >= 0) c.time = parseDate(stripDateLabel(parts[dateIdx]), tz);
            StringBuilder t = new StringBuilder();
            for (int k = i + 2; k < lines.length; k++) {
                if (t.length() > 0) t.append('\n');
                t.append(lines[k]);
            }
            c.text = t.toString().trim();
            r.add(c);
        }
        return r;
    }

    private static String join(String[] p, int from, int to) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < to; i++) { if (b.length() > 0) b.append('|'); b.append(p[i]); }
        return b.toString();
    }

    private static boolean has(String s, String[] words) { for (String w : words) if (s.contains(w)) return true; return false; }

    /** “note”也出现在别的词里（“annotation”），按词边界看；中日文直接包含。 */
    private static boolean hasNote(String s) {
        for (String w : NOTE_W) {
            if (w.charAt(0) < 0x80) { if (Pattern.compile("(?<![a-z])" + Pattern.quote(w) + "(?![a-z])").matcher(s).find()) return true; }
            else if (s.contains(w)) return true;
        }
        return false;
    }

    private static final Pattern DATE_LABEL = Pattern.compile("(?i)^\\s*(?:added on|added|添加于|新增於|加入於|作成日\\s*[:：]?|hinzugefügt am|ajouté le|añadido el|aggiunto in data|aggiunto il|adicionado(?: em)?\\s*:?|toegevoegd op|добавлено)\\s*[:：]?\\s*");

    private static boolean isDatePart(String p) { return DATE_LABEL.matcher(p).find() || Pattern.compile("\\d{4}").matcher(p).find() && Pattern.compile("\\d{1,2}:\\d{2}").matcher(p).find(); }

    private static String stripDateLabel(String p) { return DATE_LABEL.matcher(p).replaceFirst("").trim(); }

    private static int toInt(String s) { try { return Integer.parseInt(s); } catch (Exception e) { return -1; } }

    /** 老固件“1234-36”：结束位置只写了后几位，按开头补齐。 */
    static int fixEnd(String a, String b) {
        int s = toInt(a), e = toInt(b);
        if (e >= s || b.length() >= a.length()) return e;
        int full = toInt(a.substring(0, a.length() - b.length()) + b);
        if (full >= s) return full;
        int bumped = toInt(String.valueOf(toInt(a.substring(0, a.length() - b.length())) + 1) + b);   // 1298-02 → 1302
        return bumped >= s ? bumped : s;
    }

    /** "书名 (作者)" / "书名（作者）" → {书名, 作者}；书名本身带括号的按最后一对算。 */
    static String[] splitTitle(String h) {
        h = h.trim();
        char last = h.isEmpty() ? 0 : h.charAt(h.length() - 1);
        if (last == ')' || last == '）') {
            int depth = 0;
            for (int i = h.length() - 1; i >= 0; i--) {
                char ch = h.charAt(i);
                if (ch == ')' || ch == '）') depth++;
                else if (ch == '(' || ch == '（') {
                    depth--;
                    if (depth == 0) {
                        String t = h.substring(0, i).trim();
                        String a = h.substring(i + 1, h.length() - 1).trim();
                        if (!t.isEmpty()) return new String[] { t, a };
                        break;
                    }
                }
            }
        }
        return new String[] { h, "" };
    }

    // ------------------------------------------------------------------ 日期

    private static final String[][] MONTHS = {
        { "january", "jan", "januar", "janvier", "janv", "enero", "gennaio", "janeiro", "januari", "января", "jänner" },
        { "february", "feb", "februar", "février", "févr", "febrero", "febbraio", "fevereiro", "februari", "февраля" },
        { "march", "mar", "märz", "mars", "marzo", "março", "maart", "марта" },
        { "april", "apr", "avril", "abril", "aprile", "апреля" },
        { "may", "mai", "mayo", "maggio", "maio", "mei", "мая" },
        { "june", "jun", "juni", "juin", "junio", "giugno", "junho", "июня" },
        { "july", "jul", "juli", "juillet", "julio", "luglio", "julho", "июля" },
        { "august", "aug", "août", "agosto", "augustus", "августа" },
        { "september", "sep", "sept", "septembre", "septiembre", "settembre", "setembro", "сентября" },
        { "october", "oct", "oktober", "octobre", "octubre", "ottobre", "outubro", "октября" },
        { "november", "nov", "novembre", "noviembre", "novembro", "ноября" },
        { "december", "dec", "dezember", "décembre", "diciembre", "dicembre", "dezembro", "декабря" },
    };

    private static final Pattern CJK_DATE = Pattern.compile("(\\d{4})\\s*年\\s*(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日");
    private static final Pattern ISO_DATE = Pattern.compile("(\\d{4})[-/.](\\d{1,2})[-/.](\\d{1,2})");
    private static final Pattern DMY_DATE = Pattern.compile("(\\d{1,2})[/.](\\d{1,2})[/.](\\d{4})");
    private static final Pattern TIME = Pattern.compile("(\\d{1,2})[:：](\\d{2})(?:[:：](\\d{2}))?");
    private static final Pattern PM = Pattern.compile("(?i)(\\bp\\.?\\s?m\\b\\.?|下午|午後|晚上|中午)");
    private static final Pattern AM = Pattern.compile("(?i)(\\ba\\.?\\s?m\\b\\.?|上午|午前|凌晨|早上)");
    private static final Pattern WORD = Pattern.compile("[\\p{L}]+");

    /** 各种语言的 Kindle 日期 → 毫秒（按 tz 的本地时间）；读不出来返回 0。 */
    static long parseDate(String s, TimeZone tz) {
        if (s == null) return 0;
        String t = s.trim();
        int y = -1, mo = -1, d = -1, hh = 0, mm = 0, ss = 0;
        Matcher tm = TIME.matcher(t);
        String rest = t;
        if (tm.find()) {
            hh = toInt(tm.group(1)); mm = toInt(tm.group(2)); ss = tm.group(3) != null ? toInt(tm.group(3)) : 0;
            rest = t.substring(0, tm.start()) + " " + t.substring(tm.end());
            boolean pm = PM.matcher(t).find(), am = !pm && AM.matcher(t).find();
            if (pm && hh < 12) hh += 12;
            if (am && hh == 12) hh = 0;
        }
        Matcher m = CJK_DATE.matcher(rest);
        if (m.find()) { y = toInt(m.group(1)); mo = toInt(m.group(2)); d = toInt(m.group(3)); }
        else if ((m = ISO_DATE.matcher(rest)).find()) { y = toInt(m.group(1)); mo = toInt(m.group(2)); d = toInt(m.group(3)); }
        else if ((m = DMY_DATE.matcher(rest)).find()) { d = toInt(m.group(1)); mo = toInt(m.group(2)); y = toInt(m.group(3)); }
        else {
            String low = rest.toLowerCase(Locale.ROOT);
            Matcher w = WORD.matcher(low);
            while (w.find() && mo < 0) {
                String word = w.group();
                for (int i = 0; i < 12 && mo < 0; i++) for (String n : MONTHS[i]) if (n.equals(word) || (n.length() >= 3 && word.length() > 3 && word.startsWith(n) && n.length() >= 4)) { mo = i + 1; break; }
            }
            Matcher yr = Pattern.compile("(?<!\\d)(\\d{4})(?!\\d)").matcher(low);
            if (yr.find()) y = toInt(yr.group(1));
            Matcher dd = Pattern.compile("(?<!\\d)(\\d{1,2})(?!\\d)").matcher(low);
            while (dd.find()) { int v = toInt(dd.group(1)); if (v >= 1 && v <= 31) { d = v; break; } }
        }
        if (y < 1970 || mo < 1 || mo > 12 || d < 1 || d > 31 || hh > 23 || mm > 59 || ss > 59) return 0;
        Calendar c = Calendar.getInstance(tz == null ? TimeZone.getDefault() : tz, Locale.US);
        c.clear();
        c.set(y, mo - 1, d, hh, mm, ss);
        return c.getTimeInMillis();
    }

    // ------------------------------------------------------------------ 按书分组、去重、笔记挂上

    static String norm(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) b.appendCodePoint(Character.toLowerCase(cp));
        }
        return b.toString();
    }

    /** 书签不要；同一本书的重复 / 改过范围的划线合成一条；笔记挂到位置对得上的划线下面（挂不上的单独一条，原文空）。 */
    static List<Book> books(List<Clip> clips) {
        Map<String, Book> m = new LinkedHashMap<String, Book>();
        List<Clip> notes = new ArrayList<Clip>();
        for (Clip c : clips) {
            if (c.kind == BOOKMARK) continue;
            if (c.text.isEmpty()) continue;
            String k = norm(c.title) + "\u0000" + norm(c.author);
            Book b = m.get(k);
            if (b == null) { b = new Book(c.title, c.author); m.put(k, b); }
            if (c.kind == NOTE) { notes.add(c); continue; }
            String nc = norm(c.text);
            boolean merged = false;
            for (int i = b.clips.size() - 1; i >= 0; i--) {
                Clip o = b.clips.get(i);
                String no = norm(o.text);
                boolean same = no.equals(nc);
                boolean overlap = o.locStart >= 0 && c.locStart >= 0 && o.locStart <= c.locEnd && c.locStart <= o.locEnd && (no.contains(nc) || nc.contains(no));
                if (same || overlap) {
                    if (nc.length() >= no.length()) { c.note = o.note; if (c.time == 0) c.time = o.time; b.clips.set(i, c); }
                    merged = true;
                    break;
                }
            }
            if (!merged) b.clips.add(c);
        }
        for (Clip n : notes) {
            Book b = m.get(norm(n.title) + "\u0000" + norm(n.author));
            Clip host = null;
            int at = n.locStart;
            for (int i = b.clips.size() - 1; i >= 0 && at >= 0; i--) {
                Clip h = b.clips.get(i);
                if (h.kind != HIGHLIGHT || h.locStart < 0) continue;
                if (at >= h.locStart && at <= h.locEnd) { if (host == null || h.locEnd == at) host = h; if (h.locEnd == at) break; }
            }
            if (host != null) {
                if (host.note.length() == 0) host.note = n.text;
                else if (!norm(host.note).contains(norm(n.text))) host.note = host.note + "\n" + n.text;
                continue;
            }
            boolean dup = false;
            for (Clip o : b.clips) if (o.kind == NOTE && norm(o.text).equals(norm(n.text))) { dup = true; break; }
            if (!dup) b.clips.add(n);
        }
        List<Book> out = new ArrayList<Book>();
        for (Book b : m.values()) if (!b.clips.isEmpty()) out.add(b);
        return out;
    }
}
