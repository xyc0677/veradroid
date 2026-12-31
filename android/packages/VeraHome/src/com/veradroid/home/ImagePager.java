package com.veradroid.home;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 图片页（PDF / 漫画，批 D2）的纯 Java 部分：裁白边、版面切分（半页 / 分栏 / 适宽 / 缩放分屏）、
 * 对比度与加深的查表、渲染缓存的限量。不碰 android.*，JVM 上直接测（tests-jvm/ImagePagerTest）。
 *
 * 坐标一律用“页面比例”：{左, 上, 右, 下}，0..1。屏幕上显示的每一屏是页面里的一个矩形（视图），
 * 按比例缩到屏幕里居中画。翻页先在这一页的视图之间走，走完才换页。
 */
final class ImagePager {
    private ImagePager() { }

    static final float[] FULL = { 0f, 0f, 1f, 1f };

    /** 版面：自动（竖屏整页、横屏适宽）、整页、上下半页、左右两栏、适宽（按宽度放大、往下分屏）。 */
    static final int LAYOUT_AUTO = 0, LAYOUT_PAGE = 1, LAYOUT_HALVES = 2, LAYOUT_COLUMNS = 3, LAYOUT_WIDTH = 4;
    /** 裁边：不裁、每页自动、全书统一（单双页分开）、手动。 */
    static final int CROP_OFF = 0, CROP_PAGE = 1, CROP_BOOK = 2, CROP_MANUAL = 3;

    // ------------------------------------------------------------------ 设置

    /** 一本书的图片设置（存成一行文字，见 encode / decode）。 */
    static final class Settings {
        int layout = LAYOUT_AUTO;
        int crop = CROP_OFF;
        /** 缩放倍数（1 = 按版面适配）；大于 1 时这一屏按格子分成几屏，点按一屏一屏跳。 */
        float zoom = 1f;
        boolean rtl;
        /** 漫画宽图（双页拼图）自动切成两个半页。 */
        boolean splitWide = true;
        /** 对比度 0–3、加深（伽马）0–3。 */
        int contrast, darken;
        /** 手动裁边（页面比例）。 */
        float[] manual = FULL.clone();

        String encode() {
            return "v1;" + layout + ";" + crop + ";" + zoom + ";" + (rtl ? 1 : 0) + ";" + (splitWide ? 1 : 0) + ";" + contrast + ";" + darken
                + ";" + manual[0] + "," + manual[1] + "," + manual[2] + "," + manual[3];
        }

        static Settings decode(String s, Settings def) {
            Settings o = def != null ? def.copy() : new Settings();
            if (s == null || !s.startsWith("v1;")) return o;
            String[] p = s.split(";");
            try {
                if (p.length > 1) o.layout = clampI(Integer.parseInt(p[1]), 0, 4);
                if (p.length > 2) o.crop = clampI(Integer.parseInt(p[2]), 0, 3);
                if (p.length > 3) o.zoom = clampF(Float.parseFloat(p[3]), 1f, 6f);
                if (p.length > 4) o.rtl = "1".equals(p[4]);
                if (p.length > 5) o.splitWide = "1".equals(p[5]);
                if (p.length > 6) o.contrast = clampI(Integer.parseInt(p[6]), 0, 3);
                if (p.length > 7) o.darken = clampI(Integer.parseInt(p[7]), 0, 3);
                if (p.length > 8) {
                    String[] m = p[8].split(",");
                    if (m.length == 4) {
                        float[] b = { Float.parseFloat(m[0]), Float.parseFloat(m[1]), Float.parseFloat(m[2]), Float.parseFloat(m[3]) };
                        o.manual = sane(b);
                    }
                }
            } catch (RuntimeException ignored) { }
            return o;
        }

        Settings copy() {
            Settings o = new Settings();
            o.layout = layout; o.crop = crop; o.zoom = zoom; o.rtl = rtl; o.splitWide = splitWide;
            o.contrast = contrast; o.darken = darken; o.manual = manual.clone();
            return o;
        }

        /** 影响渲染结果的部分（缓存键用）。 */
        String renderSig() { return contrast + "/" + darken; }
    }

    static int clampI(int v, int lo, int hi) { return v < lo ? lo : v > hi ? hi : v; }
    static float clampF(float v, float lo, float hi) { return v < lo ? lo : v > hi ? hi : v; }

    /** 矩形规整：在 0..1 里、左小于右、至少 10% 宽高；不合法就是整页。 */
    static float[] sane(float[] b) {
        if (b == null || b.length != 4) return FULL.clone();
        for (float v : b) if (Float.isNaN(v) || Float.isInfinite(v)) return FULL.clone();
        float l = clampF(b[0], 0f, 1f), t = clampF(b[1], 0f, 1f), r = clampF(b[2], 0f, 1f), d = clampF(b[3], 0f, 1f);
        if (r - l < 0.1f || d - t < 0.1f) return FULL.clone();
        return new float[] { l, t, r, d };
    }

    // ------------------------------------------------------------------ 文件名自然排序

    /** 自然排序：数字按数值比（page2 在 page10 前面），其余不分大小写；路径按“/”一段一段比。 */
    static int naturalCompare(String a, String b) {
        String[] pa = a.split("/"), pb = b.split("/");
        int n = Math.min(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            // 同一层里：文件夹（后面还有段）排在文件后面？漫画包一般一层文件夹，按名字比即可
            int c = naturalSegment(pa[i], pb[i]);
            if (c != 0) return c;
        }
        return pa.length - pb.length;
    }

    private static int naturalSegment(String a, String b) {
        int i = 0, j = 0, la = a.length(), lb = b.length();
        int tie = 0;
        while (i < la && j < lb) {
            char ca = a.charAt(i), cb = b.charAt(j);
            if (isDigit(ca) && isDigit(cb)) {
                int si = i, sj = j;
                while (i < la && isDigit(a.charAt(i))) i++;
                while (j < lb && isDigit(b.charAt(j))) j++;
                int zi = si, zj = sj;
                while (zi < i - 1 && a.charAt(zi) == '0') zi++;
                while (zj < j - 1 && b.charAt(zj) == '0') zj++;
                int lenA = i - zi, lenB = j - zj;
                if (lenA != lenB) return lenA - lenB;
                for (int k = 0; k < lenA; k++) {
                    int d = a.charAt(zi + k) - b.charAt(zj + k);
                    if (d != 0) return d;
                }
                if (tie == 0) tie = (zi - si) - (zj - sj);   // 一样大：前导零少的在前（1 在 01 前），只在别处都一样时才用
                continue;
            }
            char ua = Character.toLowerCase(ca), ub = Character.toLowerCase(cb);
            if (ua != ub) {
                // 分隔符（空格 _ - .）排在字母数字前面：“p 1” 在 “p1a” 前
                boolean sa = isSep(ua), sb = isSep(ub);
                if (sa != sb) return sa ? -1 : 1;
                return ua - ub;
            }
            if (tie == 0 && ca != cb) tie = ca - cb;
            i++; j++;
        }
        if (i < la || j < lb) return (la - i) - (lb - j);
        return tie;
    }

    private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }
    private static boolean isSep(char c) { return c == ' ' || c == '_' || c == '-' || c == '.'; }

    static final Comparator<String> NATURAL = new Comparator<String>() {
        @Override public int compare(String a, String b) { return naturalCompare(a, b); }
    };

    // ------------------------------------------------------------------ 裁白边

    /** ARGB → 亮度 0..255。 */
    static int luma(int argb) {
        int r = (argb >> 16) & 0xff, g = (argb >> 8) & 0xff, b = argb & 0xff;
        return (r * 77 + g * 150 + b * 29) >> 8;
    }

    /** 纸色：亮度直方图里 90% 分位（文字页大部分是纸）。 */
    static int paper(int[] lum, int n) {
        int[] hist = new int[256];
        for (int i = 0; i < n; i++) hist[lum[i] & 0xff]++;
        int want = (int) (n * 0.10f), acc = 0;
        for (int v = 255; v >= 0; v--) { acc += hist[v]; if (acc > want) return v; }
        return 255;
    }

    /**
     * 内容框：低分辨率灰度图（每个像素 0..255，w×h）里非纸色的范围，返回页面比例。
     * 扫描件边上的黑边（扫描仪阴影：外圈 10% 里过半是黑的行 / 列）不算内容；零星噪点（一行只有几个点、前后两行都没有）不算。
     * 空白页返回整页；框太小（不到页面 40%）按中心放大到 40%，免得一页只有一行字时被放到很大。
     */
    static float[] contentBox(int[] lum, int w, int h) {
        if (lum == null || w < 8 || h < 8 || lum.length < w * h) return FULL.clone();
        int bg = paper(lum, w * h);
        int th = Math.max(24, bg - 48);
        boolean[] skipCol = new boolean[w], skipRow = new boolean[h];
        int bandW = Math.max(1, w / 10), bandH = Math.max(1, h / 10);
        // 外圈的黑边：从边上往里连着的、几乎全黑（85% 以上）的列 / 行，最多 10%。先按列找，再按行找（行里不算已经认定的黑边列）。
        // 满版插图边上也可能很黑，但不会整条 85% 都是黑的，一断就停。
        for (int side = 0; side < 2; side++) {
            for (int k = 0; k < bandW; k++) {
                int x = side == 0 ? k : w - 1 - k, dark = 0;
                for (int y = 0; y < h; y++) if (lum[y * w + x] < th) dark++;
                if (dark * 100 < h * 85) break;
                skipCol[x] = true;
            }
        }
        int usableW = 0;
        for (int x = 0; x < w; x++) if (!skipCol[x]) usableW++;
        for (int side = 0; side < 2; side++) {
            for (int k = 0; k < bandH; k++) {
                int y = side == 0 ? k : h - 1 - k, dark = 0;
                for (int x = 0; x < w; x++) if (!skipCol[x] && lum[y * w + x] < th) dark++;
                if (dark * 100 < usableW * 85) break;
                skipRow[y] = true;
            }
        }
        int[] rows = new int[h], cols = new int[w];
        for (int y = 0; y < h; y++) {
            if (skipRow[y]) continue;
            int off = y * w;
            for (int x = 0; x < w; x++) {
                if (skipCol[x]) continue;
                if (lum[off + x] < th) { rows[y]++; cols[x]++; }
            }
        }
        int minRow = Math.max(2, w / 100), minCol = Math.max(2, h / 100);   // 一行只有一两个点 = 噪点
        int top = firstRun(rows, minRow, 0, h, 1), bottom = firstRun(rows, minRow, h - 1, -1, -1);
        int left = firstRun(cols, minCol, 0, w, 1), right = firstRun(cols, minCol, w - 1, -1, -1);
        if (top < 0 || bottom < top || left < 0 || right < left) return FULL.clone();
        float padX = 0.012f, padY = 0.012f;
        float l = left / (float) w - padX, t = top / (float) h - padY;
        float r = (right + 1) / (float) w + padX, b = (bottom + 1) / (float) h + padY;
        return minSize(new float[] { clampF(l, 0f, 1f), clampF(t, 0f, 1f), clampF(r, 0f, 1f), clampF(b, 0f, 1f) }, 0.4f);
    }

    /** 从 from 往 dir 方向找第一个“有内容”的位置：这一格够数，且后面两格里至少一格也够数（单独一条噪点线跳过）。 */
    private static int firstRun(int[] cnt, int min, int from, int end, int dir) {
        for (int i = from; i != end; i += dir) {
            if (cnt[i] < min) continue;
            int n1 = i + dir, n2 = i + 2 * dir;
            boolean near = (n1 >= 0 && n1 < cnt.length && cnt[n1] >= min) || (n2 >= 0 && n2 < cnt.length && cnt[n2] >= min);
            if (near || cnt[i] >= min * 8) return i;
        }
        return -1;
    }

    /** 框至少 frac 宽高：不够就以中心往两边放，碰边往回挪。 */
    static float[] minSize(float[] b, float frac) {
        float[] o = b.clone();
        for (int a = 0; a < 2; a++) {
            float lo = o[a], hi = o[a + 2];
            if (hi - lo >= frac) continue;
            float c = (lo + hi) / 2f;
            lo = c - frac / 2f; hi = c + frac / 2f;
            if (lo < 0) { hi -= lo; lo = 0; }
            if (hi > 1) { lo -= hi - 1; hi = 1; }
            o[a] = clampF(lo, 0f, 1f); o[a + 2] = clampF(hi, 0f, 1f);
        }
        return o;
    }

    /**
     * 全书统一的裁边框：抽样各页的内容框取分位数（左 / 上取 10% 分位、右 / 下取 90% 分位），
     * 个别满版的插图页、只有一行字的章末页都不会把框拉偏。3 页以下直接取并集。
     */
    static float[] stableBox(List<float[]> boxes) {
        if (boxes == null || boxes.isEmpty()) return FULL.clone();
        int n = boxes.size();
        if (n <= 3) {
            float[] u = boxes.get(0).clone();
            for (float[] b : boxes) { u[0] = Math.min(u[0], b[0]); u[1] = Math.min(u[1], b[1]); u[2] = Math.max(u[2], b[2]); u[3] = Math.max(u[3], b[3]); }
            return u;
        }
        float[] out = new float[4];
        for (int k = 0; k < 4; k++) {
            float[] v = new float[n];
            for (int i = 0; i < n; i++) v[i] = boxes.get(i)[k];
            Arrays.sort(v);
            float q = k < 2 ? 0.10f : 0.90f;
            out[k] = v[Math.min(n - 1, Math.max(0, Math.round(q * (n - 1))))];
        }
        return sane(out);
    }

    /** 每页自动裁边时防抖：和上一页的框每边相差都不到 tol，就沿用上一页（墨水屏上文字位置不跳）。 */
    static float[] settle(float[] prev, float[] cur, float tol) {
        if (prev == null) return cur;
        for (int k = 0; k < 4; k++) if (Math.abs(prev[k] - cur[k]) > tol) return cur;
        return prev;
    }

    /** 抽样哪些页算全书裁边框：跳过头尾各 1 页（封面、版权页），均匀取最多 max 页。 */
    static int[] samplePages(int count, int max) {
        if (count <= 0) return new int[0];
        int from = count > 4 ? 1 : 0, to = count > 4 ? count - 2 : count - 1;
        int span = to - from + 1;
        int n = Math.min(max, span);
        int[] o = new int[n];
        for (int i = 0; i < n; i++) o[i] = from + (int) ((long) i * span / n + (span / n) / 2);
        return o;
    }

    // ------------------------------------------------------------------ 版面

    /** 宽图（双页拼图）：宽比高大 15% 以上。 */
    static boolean isWide(float w, float h) { return w > 0 && h > 0 && w > h * 1.15f; }

    /** 版面“自动”落到哪一种：横屏适宽，竖屏整页。 */
    static int effectiveLayout(int layout, int sw, int sh) {
        if (layout != LAYOUT_AUTO) return layout;
        return sw > sh ? LAYOUT_WIDTH : LAYOUT_PAGE;
    }

    /**
     * 这一页要显示的各屏（页面比例矩形，按阅读顺序）。
     * crop：裁边后的范围；pw / ph：页面原始宽高（任意单位，只用比例）；sw / sh：显示区域像素。
     */
    static List<float[]> plan(Settings s, float[] crop, float pw, float ph, int sw, int sh) {
        float[] r = sane(crop);
        List<float[]> base = new ArrayList<float[]>();
        int lay = effectiveLayout(s.layout, sw, sh);
        boolean fitWidth = false;
        float rw = (r[2] - r[0]) * pw, rh = (r[3] - r[1]) * ph;
        if (s.splitWide && (lay == LAYOUT_PAGE) && sh > sw && isWide(rw, rh)) {
            float mid = (r[0] + r[2]) / 2f;
            float[] left = { r[0], r[1], mid, r[3] }, right = { mid, r[1], r[2], r[3] };
            if (s.rtl) { base.add(right); base.add(left); } else { base.add(left); base.add(right); }
        } else if (lay == LAYOUT_HALVES) {
            float ov = (r[3] - r[1]) * 0.03f, mid = (r[1] + r[3]) / 2f;
            base.add(new float[] { r[0], r[1], r[2], mid + ov });
            base.add(new float[] { r[0], mid - ov, r[2], r[3] });
        } else if (lay == LAYOUT_COLUMNS) {
            float ov = (r[2] - r[0]) * 0.01f, mid = (r[0] + r[2]) / 2f;
            float[] left = { r[0], r[1], mid + ov, r[3] }, right = { mid - ov, r[1], r[2], r[3] };
            if (s.rtl) { base.add(right); base.add(left); } else { base.add(left); base.add(right); }
            fitWidth = true;
        } else {
            base.add(r);
            fitWidth = lay == LAYOUT_WIDTH;
        }
        List<float[]> out = new ArrayList<float[]>();
        for (float[] b : base) tiles(b, pw, ph, sw, sh, fitWidth, s.zoom, s.rtl, out);
        return out;
    }

    /** 一块区域按屏幕切成格子：先适配（整块或按宽），再乘缩放；比屏幕大的方向按 6% 重叠分成几屏。 */
    static void tiles(float[] b, float pw, float ph, int sw, int sh, boolean fitWidth, float zoom, boolean rtl, List<float[]> out) {
        float bw = (b[2] - b[0]) * pw, bh = (b[3] - b[1]) * ph;
        if (bw <= 0 || bh <= 0 || sw <= 0 || sh <= 0) { out.add(b.clone()); return; }
        float sc = fitWidth ? sw / bw : Math.min(sw / bw, sh / bh);
        sc *= Math.max(1f, zoom);
        if (zoom > 1.01f) sc *= 0.96f;             // 放大时留 4% 余量给相邻格子重叠：2 倍正好 2×2 屏，不会因为重叠多出一排
        float vw = sw / sc, vh = sh / sc;          // 一屏能看到的页面范围（页面单位）
        float[] xs = steps(bw, vw), ys = steps(bh, vh);
        for (int yi = 0; yi < ys.length; yi += 2) {
            for (int k = 0; k < xs.length; k += 2) {
                int xi = rtl ? xs.length - 2 - k : k;
                float x0 = b[0] + xs[xi] / pw, x1 = b[0] + xs[xi + 1] / pw;
                float y0 = b[1] + ys[yi] / ph, y1 = b[1] + ys[yi + 1] / ph;
                out.add(new float[] { x0, y0, Math.min(b[2], x1), Math.min(b[3], y1) });
            }
        }
    }

    /** 长度 len 用窗口 win 分成几段（相邻至少重叠 2%，屏数尽量少），返回 [起, 止, 起, 止, …]。 */
    static float[] steps(float len, float win) {
        if (win >= len * 0.995f) return new float[] { 0f, len };
        float stride = win * 0.98f;
        int n = (int) Math.ceil((len - win) / stride) + 1;
        float[] o = new float[n * 2];
        float step = (len - win) / (n - 1);
        for (int i = 0; i < n; i++) { o[i * 2] = i * step; o[i * 2 + 1] = i * step + win; }
        return o;
    }

    /** 离给定矩形中心最近的那一屏。 */
    static int nearest(List<float[]> plan, float[] v) {
        if (plan == null || plan.isEmpty() || v == null) return 0;
        float cx = (v[0] + v[2]) / 2f, cy = (v[1] + v[3]) / 2f;
        int best = 0; float bd = Float.MAX_VALUE;
        for (int i = 0; i < plan.size(); i++) {
            float[] p = plan.get(i);
            float dx = (p[0] + p[2]) / 2f - cx, dy = (p[1] + p[3]) / 2f - cy;
            float d = dx * dx + dy * dy;
            if (d < bd) { bd = d; best = i; }
        }
        return best;
    }

    /** 平移一屏：按页面比例移动 dx / dy，不出 bounds。 */
    static float[] pan(float[] v, float dx, float dy, float[] bounds) {
        float w = v[2] - v[0], h = v[3] - v[1];
        float x0 = v[0] + dx, y0 = v[1] + dy;
        if (w >= bounds[2] - bounds[0]) x0 = bounds[0]; else x0 = clampF(x0, bounds[0], bounds[2] - w);
        if (h >= bounds[3] - bounds[1]) y0 = bounds[1]; else y0 = clampF(y0, bounds[1], bounds[3] - h);
        return new float[] { x0, y0, x0 + Math.min(w, bounds[2] - bounds[0]), y0 + Math.min(h, bounds[3] - bounds[1]) };
    }

    /** 以 (fx, fy)（页面比例）为中心、按缩放后的一屏大小取一个矩形（双指 / 双击放大后先停在手指那里）。 */
    static float[] around(float fx, float fy, List<float[]> plan, float[] bounds) {
        if (plan == null || plan.isEmpty()) return bounds.clone();
        float[] t = plan.get(0);
        float w = t[2] - t[0], h = t[3] - t[1];
        return pan(new float[] { fx - w / 2f, fy - h / 2f, fx + w / 2f, fy + h / 2f }, 0f, 0f, bounds);
    }

    /** 页面矩形渲染到 sw×sh 里的位图大小（按比例适配，至少 1 像素）。 */
    static int[] fitSize(float[] rect, float pw, float ph, int sw, int sh) {
        float w = Math.max(1e-3f, (rect[2] - rect[0]) * pw), h = Math.max(1e-3f, (rect[3] - rect[1]) * ph);
        float sc = Math.min(sw / w, sh / h);
        return new int[] { Math.max(1, Math.round(w * sc)), Math.max(1, Math.round(h * sc)) };
    }

    /** 漫画的图片切片：解码时用多大的 inSampleSize（2 的幂，解出来的不小于要显示的大小）。 */
    static int sampleSize(int srcW, int srcH, int needW, int needH) {
        int s = 1;
        while (srcW / (s * 2) >= needW && srcH / (s * 2) >= needH) s *= 2;
        return s;
    }

    // ------------------------------------------------------------------ 对比度 / 加深

    private static final int[] BLACK = { 0, 16, 32, 48 }, WHITE = { 255, 240, 226, 212 };
    private static final float[] GAMMA = { 1f, 1.3f, 1.6f, 2.0f };

    /** 灰度查表：对比度把黑点往上、白点往下拉（纸更白、字更黑），加深用伽马压暗中间调（扫描件发灰、漫画网点发淡时用）。 */
    static int[] lut(int contrast, int darken) {
        int c = clampI(contrast, 0, 3), d = clampI(darken, 0, 3);
        int lo = BLACK[c], hi = WHITE[c];
        double g = GAMMA[d];
        int[] t = new int[256];
        for (int v = 0; v < 256; v++) {
            double x = (v - lo) / (double) (hi - lo);
            x = x < 0 ? 0 : x > 1 ? 1 : x;
            t[v] = (int) Math.round(255 * Math.pow(x, g));
        }
        return t;
    }

    static boolean identity(int contrast, int darken) { return contrast <= 0 && darken <= 0; }

    /** 漫画默认对比度（#475）：黑白屏默认 1 增强灰阶网点；彩屏（KSC/Colorsoft）默认 0 保留原始色彩。 */
    static int defaultComicContrast(boolean colorScreen) { return colorScreen ? 0 : 1; }

    /** 把一行 ARGB 像素换成查表后的灰度（黑白墨水屏）。 */
    static void applyLut(int[] px, int n, int[] lut) {
        for (int i = 0; i < n; i++) {
            int v = lut[luma(px[i])];
            px[i] = 0xff000000 | (v << 16) | (v << 8) | v;
        }
    }

    /** 彩屏（KSC / Colorsoft，#475）：按 RGB 通道分别查表，在调整对比度 / 加深时完整保留彩色与色相。 */
    static void applyLutColor(int[] px, int n, int[] lut) {
        for (int i = 0; i < n; i++) {
            int c = px[i];
            int r = lut[(c >> 16) & 0xff];
            int g = lut[(c >> 8) & 0xff];
            int b = lut[c & 0xff];
            px[i] = (c & 0xff000000) | (r << 16) | (g << 8) | b;
        }
    }

    /** 按屏幕类型应用对比度 / 加深查表：彩屏走逐通道 RGB 保留彩色，黑白屏转灰度。 */
    static void applyLut(int[] px, int n, int[] lut, boolean colorScreen) {
        if (colorScreen) applyLutColor(px, n, lut);
        else applyLut(px, n, lut);
    }

    // ------------------------------------------------------------------ 缓存

    /**
     * 渲染缓存最多放几屏（含正在显示的那一屏）：堆上限的 1/5（低内存机型 1/8）除以一屏的字节数，1–4 屏。
     * 1 屏 = 不预渲染；2 屏 = 预渲染下一屏；3 屏以上前后各一屏。
     */
    /**
     * 图片缓存按“低内存机型”算不算（#444）：看总内存（不到 700 MB 算低内存），读不到总内存才看 isLowRamDevice。
     * VeraDroid 所有机型都设了 ro.config.low_ram=true（同 ReaderPrerenderPolicy.lowRam 的说明），以前按它判断，
     * 4 GB 的 Scribe 也只给堆的 1/8，大屏只剩 1 屏缓存。
     */
    static boolean lowRam(boolean isLowRamDevice, long totalMemBytes) {
        return MemPolicy.lowRam(isLowRamDevice, totalMemBytes);   // R56：统一按 MemClass
    }

    static int cacheSlots(long maxHeap, long screenBytes, boolean lowRam) {
        if (screenBytes <= 0) return 1;
        long budget = lowRam ? maxHeap / 8 : maxHeap / 5;
        long n = budget / screenBytes;
        return (int) Math.max(1, Math.min(4, n));
    }

    /** 缩略图缓存上限（字节）：堆上限的 1/16，低内存 1/24，至少 2 MB。 */
    static long thumbBudget(long maxHeap, boolean lowRam) {
        return Math.max(2L << 20, lowRam ? maxHeap / 24 : maxHeap / 16);
    }

    interface Weigher<V> { long bytes(V v); }
    interface Evict<V> { void evicted(V v); }

    /** 按字节限量的 LRU（最近用过的放最后）；被挤出去的交给 evict（Android 那边回收位图）。 */
    static final class Lru<K, V> {
        private final LinkedHashMap<K, V> map = new LinkedHashMap<K, V>(16, 0.75f, true);
        private final Weigher<V> w;
        private final Evict<V> ev;
        private long max, size;
        private int maxCount;

        Lru(long maxBytes, int maxCount, Weigher<V> w, Evict<V> ev) { this.max = maxBytes; this.maxCount = maxCount; this.w = w; this.ev = ev; }

        synchronized V get(K k) { return map.get(k); }
        synchronized boolean has(K k) { return map.containsKey(k); }
        synchronized int count() { return map.size(); }
        synchronized long bytes() { return size; }

        /**
         * 放进去；keep 是不能挤掉的（正在显示的），挤掉别的。刚放进去的这一个也不挤（#444）：只够一屏的时候
         * （Scribe 1986×2648 一屏 21 MB，缓存只给 1 屏），以前留着正显示的、把刚画好的下一页挤掉回收，
         * 主线程拿到的是回收过的位图就重画，重画完又被挤掉——死循环，页码变了画面一直不变。
         * 所以这时会暂时多占一屏（正显示的 + 刚画的），下一次放的时候再挤。
         */
        synchronized void put(K k, V v, K keep) {
            V old = map.remove(k);
            if (old != null) { size -= w.bytes(old); if (old != v && ev != null) ev.evicted(old); }
            map.put(k, v);
            size += w.bytes(v);
            trim(keep, k);
        }

        synchronized void limit(long maxBytes, int maxCount, K keep) { this.max = maxBytes; this.maxCount = maxCount; trim(keep, null); }

        private void trim(K keep, K fresh) {
            Iterator<Map.Entry<K, V>> it = map.entrySet().iterator();
            while ((size > max || map.size() > maxCount) && it.hasNext()) {
                Map.Entry<K, V> e = it.next();
                if (keep != null && keep.equals(e.getKey())) continue;
                if (fresh != null && fresh.equals(e.getKey())) continue;
                if (map.size() == 1) break;
                it.remove();
                size -= w.bytes(e.getValue());
                if (ev != null) ev.evicted(e.getValue());
            }
        }

        synchronized void clear() {
            for (V v : map.values()) if (ev != null) ev.evicted(v);
            map.clear();
            size = 0;
        }

        synchronized List<K> keys() { return new ArrayList<K>(map.keySet()); }
    }

    // ------------------------------------------------------------------ 缩略图网格

    /** 缩略图网格一屏几列几行：页面竖长、屏幕竖长时 3×3；横屏 4×2；大屏（宽 ≥ 1200 像素）多一列。 */
    static int[] gridDims(int sw, int sh) {
        int cols = sw > sh ? 4 : 3, rows = sw > sh ? 2 : 3;
        if (Math.min(sw, sh) >= 1200) { cols++; rows++; }
        return new int[] { cols, rows };
    }

    /** 第 page 页在网格的第几屏。 */
    static int gridScreen(int page, int perScreen) { return perScreen <= 0 ? 0 : page / perScreen; }

    static List<String> sorted(List<String> names) {
        List<String> o = new ArrayList<String>(names);
        Collections.sort(o, NATURAL);
        return o;
    }
}
