package com.veradroid.home;

/**
 * 自带阅读器的书内样式（R41）和章节首页（R51）：算一页文字上要加哪些样式，纯 Java（tests-jvm 直接测），真正的 span 在 ReaderRich。
 *
 * 样式来自 Epub.parseChapter 记下的 Chapter.styles（{起, 止, 种类} 三元组，按起点排好；文字本身一个字不变，续读位置、书签不受影响）：
 *   - 粗体 / 斜体（R41，“保留书里的粗体斜体和标题”开着时）；
 *   - h1~h6 标题：按级别放大、加粗（R41）；
 *   - 章首标题（R51，“章节首页美化”开着时）：一章开头的那个标题（h1~h6，或只有位置的 ST_CHAP：class 带 title 的段落、“第X章”一行、
 *     TXT 的目录行）再放大一些、加粗、居中，上面留出空白；可选首字下沉（默认关）：标题后第一段的第一个字占两行高。
 *
 * 分页（ReaderActivity.pageEnd）和显示（styled）都调 plan()，同一段文字得到的样式一模一样，分出来的页和画出来的页对得上；
 * 这几个开关和 Epub.STYLE_VER 都进排版签名（sig()），换了开关分页缓存、预渲染都不会拿旧的用。
 */
final class ReaderStyle {
    private ReaderStyle() { }

    /** plan() 的输出：五个一组 {操作, 起, 止, 参数, 参数2}，起止是相对这一段文字（from）的位置。 */
    static final int OP_CHAR = 1;     // 字的样式：参数 = BOLD / ITALIC 位，参数2 = 放大倍数 × 1000
    static final int OP_CENTER = 2;   // 段落居中（起止在段落边界上）
    static final int OP_GAP = 3;      // 段落第一行上面留白：参数 = 字高的倍数 × 1000
    static final int OP_DROP = 4;     // 首字下沉的段落：参数 = 那个字的位置（相对 from）
    static final int OP_HIDE = 5;     // 不画、不占宽度（首字下沉时原来那个字和它前面的缩进空格）
    static final int OP_LEFT = 6;     // 段落左对齐且去掉首行缩进（章节标题选择左对齐时）
    static final int BOLD = 1, ITALIC = 2;

    /** h1~h6 放大的倍数 */
    private static final float[] HEAD_SCALE = { 1.6f, 1.4f, 1.25f, 1.15f, 1.05f, 1.0f };
    /** 章首标题放大的默认倍数、上面留白（字高的倍数） */
    static final float CHAP_SCALE = 1.5f, CHAP_GAP = 2.5f;
    /** 章节标题字号放大档位（0 小 / 1 标准 / 2 大 / 3 特大）；默认 1 = 1.5 倍（与旧版一致） */
    static final float[] CHAP_SCALES = { 1.25f, 1.5f, 1.75f, 2.0f };
    static final int CHAP_SIZE_DEFAULT = 1;
    /** 章节标题对齐方式：0 居中（默认）、1 左对齐 */
    static final int CHAP_ALIGN_CENTER = 0, CHAP_ALIGN_LEFT = 1;
    /** 多行章节标题内部紧凑行距上限、标题末行与正文衔接行距上限（#504：避免大字号标题叠加正文大行距与顶部留白导致行距过大） */
    static final float HEAD_LINE_SPACING = 1.18f, HEAD_LAST_SPACING = 1.35f;
    /** 章节标题行距档位（0 紧凑 / 1 标准 / 2 宽松）；默认 1 = 1.18 / 1.35（与旧版一致） */
    static final float[] HEAD_LINE_SPACINGS = { 1.12f, 1.18f, 1.30f };
    static final float[] HEAD_LAST_SPACINGS = { 1.30f, 1.35f, 1.45f };
    static final int CHAP_LINE_DEFAULT = 1;
    /** 首字下沉：那一段至少多少字（太短的段落两行高的字会压到下一段） */
    static final int DROP_MIN = 24;

    static float headScale(int lv) { return lv >= 1 && lv <= 6 ? HEAD_SCALE[lv - 1] : 1f; }
    static int clampChapSize(int v) { return Math.max(0, Math.min(CHAP_SCALES.length - 1, v)); }
    static int clampChapAlign(int v) { return v == CHAP_ALIGN_LEFT ? CHAP_ALIGN_LEFT : CHAP_ALIGN_CENTER; }
    static int clampChapLine(int v) { return Math.max(0, Math.min(HEAD_LINE_SPACINGS.length - 1, v)); }
    static float chapScale(int chapSize) { return CHAP_SCALES[clampChapSize(chapSize)]; }
    static float headLineSpacing(int chapLine) { return HEAD_LINE_SPACINGS[clampChapLine(chapLine)]; }
    static float headLastSpacing(int chapLine) { return HEAD_LAST_SPACINGS[clampChapLine(chapLine)]; }

    /**
     * 计算章节标题行在 LineHeightSpan.chooseHeight 中需要回扣的 descent/bottom 像素（#504）。
     * StaticLayout 在 chooseHeight 之后按 (descent - ascent) * (ls - 1) 追加行距到本行底部：
     * 1) 首行若加了 topGap（ascent -= topGap），不回扣会把 topGap * (ls - 1) 凭空加到第一行与第二行之间；
     * 2) 多行标题字号已放大，套用正文大行距会让换行间距过大，内部行收紧到 headLineSpacing(chapLine)，末行收紧到 headLastSpacing(chapLine)。
     */
    static int headDescentDelta(int rawAsc, int rawDesc, int topGap, float ls, boolean lastOfPara, boolean lastOfText) {
        return headDescentDelta(rawAsc, rawDesc, topGap, ls, lastOfPara, lastOfText, CHAP_LINE_DEFAULT);
    }

    static int headDescentDelta(int rawAsc, int rawDesc, int topGap, float ls, boolean lastOfPara, boolean lastOfText, int chapLine) {
        if (lastOfText || ls <= 1f) return 0;
        int h = rawDesc - rawAsc;
        if (h <= 0) return 0;
        float cap = lastOfPara ? headLastSpacing(chapLine) : headLineSpacing(chapLine);
        float effLs = Math.min(ls, cap);
        float num = h * (ls - effLs) + Math.max(0, topGap) * (ls - 1f);
        if (num <= 0f) return 0;
        return Math.round(num / ls);
    }

    /** 进排版签名的部分（几个开关 + 样式解析版本 + 非默认章节标题样式）；全关时是空串，全默认时与旧签名完全一致（不破坏旧缓存）。 */
    static String sig(boolean rich, boolean chap, boolean drop) {
        return sig(rich, chap, drop, CHAP_SIZE_DEFAULT, CHAP_ALIGN_CENTER, CHAP_LINE_DEFAULT);
    }

    static String sig(boolean rich, boolean chap, boolean drop, int chapSize, int chapAlign, int chapLine) {
        if (!rich && !chap) return "";
        int cs = clampChapSize(chapSize), ca = clampChapAlign(chapAlign), cl = clampChapLine(chapLine);
        String base = "|S" + (rich ? "r" : "") + (chap ? "c" : "") + (chap && drop ? "d" : "") + Epub.STYLE_VER;
        if (!chap || (cs == CHAP_SIZE_DEFAULT && ca == CHAP_ALIGN_CENTER && cl == CHAP_LINE_DEFAULT)) return base;
        return base + "-h" + cs + ca + cl;
    }

    /** styles 里第一个“章首标题”的下标（没有 -1）：ST_CHAP，或者一章开头（前面只有空白、插图）的 h1~h6。 */
    static int chapIndex(String text, int[] styles) {
        if (styles == null) return -1;
        for (int i = 0; i + 2 < styles.length; i += 3) {
            if (styles[i] > 2000) break;
            int k = styles[i + 2];
            if (k == Epub.ST_CHAP || k > Epub.ST_HEAD && k <= Epub.ST_HEAD + 6) return Epub.blankBefore(text, styles[i]) ? i : -1;
        }
        return -1;
    }

    /**
     * text[from, to) 这一段上要加的样式（见 OP_*）。styles = Epub.stylesOf(text)；rich = 粗斜体和标题，chap = 章首美化，drop = 首字下沉。
     * 没有要加的返回 null。只看和这一段有交叠的几条（按起点二分，再往前看几条跨进来的），整本几千条也不慢。
     */
    static int[] plan(String text, int[] styles, int from, int to, boolean rich, boolean chap, boolean drop) {
        return plan(text, styles, from, to, rich, chap, drop, CHAP_SIZE_DEFAULT, CHAP_ALIGN_CENTER, CHAP_LINE_DEFAULT);
    }

    static int[] plan(String text, int[] styles, int from, int to, boolean rich, boolean chap, boolean drop, int chapSize, int chapAlign, int chapLine) {
        if (styles == null || styles.length < 3 || to <= from || !rich && !chap) return null;
        int n = styles.length / 3;
        int lo = 0, hi = n;                       // 第一条起点 >= to 的
        while (lo < hi) { int mid = (lo + hi) >>> 1; if (styles[3 * mid] < to) lo = mid + 1; else hi = mid; }
        int first = lo;
        for (int k = lo - 1, seen = 0; k >= 0 && seen < 64 && from - styles[3 * k] < 20000; k--, seen++) if (styles[3 * k + 1] > from) first = k;
        int chapAt = chap ? chapIndex(text, styles) : -1;
        int scaleMilli = Math.round(chapScale(chapSize) * 1000);
        int alignOp = clampChapAlign(chapAlign) == CHAP_ALIGN_LEFT ? OP_LEFT : OP_CENTER;
        int cl = clampChapLine(chapLine);
        int[] out = new int[16];
        int m = 0;
        for (int k = first; k < lo; k++) {
            int a = styles[3 * k], b = styles[3 * k + 1], kind = styles[3 * k + 2];
            if (b <= from || a >= to) continue;
            int ca = Math.max(a, from) - from, cb = Math.min(b, to) - from;
            boolean isChap = chap && (kind == Epub.ST_CHAP || 3 * k == chapAt);
            if (isChap) {
                out = put(out, m, OP_CHAR, ca, cb, BOLD, scaleMilli); m += 5;
                int ps = paraStart(text, Math.max(a, from), from), pe = paraEnd(text, Math.max(b, from) - 1, to);
                out = put(out, m, alignOp, ps - from, pe - from, 0, 0); m += 5;
                if (a >= from) {
                    out = put(out, m, OP_GAP, ps - from, paraEnd(text, a, to) - from, Math.round(CHAP_GAP * 1000), cl); m += 5;
                    if (drop) {
                        int[] d = dropCap(text, b, to);
                        if (d != null && d[0] >= from) {
                            out = put(out, m, OP_DROP, d[0] - from, d[2] - from, d[1] - from, 0); m += 5;
                            out = put(out, m, OP_HIDE, d[0] - from, d[1] + 1 - from, 0, 0); m += 5;
                        }
                    }
                }
            } else if (!rich || kind == Epub.ST_CHAP) {
                continue;
            } else if (kind == Epub.ST_BOLD) {
                out = put(out, m, OP_CHAR, ca, cb, BOLD, 1000); m += 5;
            } else if (kind == Epub.ST_ITALIC) {
                out = put(out, m, OP_CHAR, ca, cb, ITALIC, 1000); m += 5;
            } else if (kind > Epub.ST_HEAD && kind <= Epub.ST_HEAD + 6) {
                out = put(out, m, OP_CHAR, ca, cb, BOLD, Math.round(headScale(kind - Epub.ST_HEAD) * 1000)); m += 5;
            }
        }
        return m == 0 ? null : java.util.Arrays.copyOf(out, m);
    }

    private static int[] put(int[] o, int m, int op, int a, int b, int p1, int p2) {
        if (m + 5 > o.length) o = java.util.Arrays.copyOf(o, o.length * 2);
        o[m] = op; o[m + 1] = a; o[m + 2] = b; o[m + 3] = p1; o[m + 4] = p2;
        return o;
    }

    /** pos 所在段落的开头（不早于 from）。 */
    static int paraStart(String t, int pos, int from) {
        int p = pos > 0 ? t.lastIndexOf('\n', pos - 1) + 1 : 0;
        return Math.max(p, from);
    }

    /** pos 所在段落的结尾（含换行，不晚于 to）。 */
    static int paraEnd(String t, int pos, int to) {
        int e = t.indexOf('\n', Math.max(0, pos));
        return e < 0 ? to : Math.min(e + 1, to);
    }

    /**
     * 标题（结束在 headEnd）后面第一段正文：{段首, 下沉的那个字, 段尾（含换行，不晚于 to）}；没有合适的返回 null。
     * 段首的空格 / 全角空格跳过（下沉的字顶替缩进）；第一个字不是文字（引号、插图、注释号这类）、段落太短都不下沉。
     */
    static int[] dropCap(String t, int headEnd, int to) {
        int n = Math.min(t.length(), to);
        int p = t.indexOf('\n', headEnd);
        if (p < 0) return null;
        p++;
        while (p < n && t.charAt(p) == '\n') p++;
        if (p >= n) return null;
        int q = p;
        while (q < n && (t.charAt(q) == ' ' || t.charAt(q) == '　' || t.charAt(q) == '\t')) q++;
        if (q >= n || q - p > 4) return null;
        char c = t.charAt(q);
        if (!Character.isLetterOrDigit(c) || Character.isSurrogate(c)) return null;
        int e = t.indexOf('\n', q);
        int len = (e < 0 ? t.length() : e) - q;
        if (len < DROP_MIN) return null;
        return new int[] { p, q, e < 0 ? n : Math.min(e + 1, n) };
    }

    /** TXT 的目录行 → 章首样式（ST_CHAP，到那一行的行尾）。offsets 按目录顺序；没有返回 null。 */
    static int[] txtHeads(String text, int[] offsets) {
        if (offsets == null || offsets.length == 0) return null;
        int[] o = new int[offsets.length * 3];
        int m = 0, last = -1, n = text.length();
        for (int a : offsets) {
            if (a < 0 || a >= n || a <= last) continue;
            int e = text.indexOf('\n', a);
            if (e < 0) e = n;
            while (e > a && Character.isWhitespace(text.charAt(e - 1))) e--;
            if (e <= a || e - a > 80) continue;
            o[m++] = a; o[m++] = e; o[m++] = Epub.ST_CHAP;
            last = a;
        }
        return m == 0 ? null : java.util.Arrays.copyOf(o, m);
    }
}
