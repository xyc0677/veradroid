package com.veradroid.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * “方块”界面风格的共用控件：直角黑框卡片、黑底白字的分组标题条、中文标题上面一行可关掉的英文小字、
 * 步进器“‹ 值 ›”（代替滑条）、方块格子的级别条、“‹ 1/4 ›”翻页条、底部四个标签的导航。
 *
 * 墨水屏规则和经典风格一样：没有动画、没有按下高亮（点按在抬手时生效，见 {@link Ui#fast}）、纯黑白、
 * 改一个值只重画那一个控件。尺寸都按 dp 算，四种屏幕（1072/1236/1264/1272 宽）和横屏都用同一套比例。
 */
final class Blocks {
    private Blocks() { }

    static final String STYLE_KEY = "ui_style", CAPS_KEY = "ui_caps", DENSITY_KEY = "ui_density", SIMPLE_KEY = "simple_mode";
    static final String BLOCK_STYLE_KEY = BlockTheme.KEY;
    static final String BLOCK_STYLE_WIREFRAME = BlockTheme.WIREFRAME;
    static final String BLOCK_STYLE_SHADOW = BlockTheme.SHADOW;
    static final String[] BLOCK_STYLE_L = BlockTheme.LABELS;
    private static volatile String blockStyleCache;

    /** 方块外观风格：默认 "wireframe"（圆角线框方格），可选 "shadow"（2.0.88 经典直角 + 实黑硬阴影）。 */
    static String blockStyle(Context c) {
        String cached = blockStyleCache;
        if (cached != null) return cached;
        return refreshBlockStyle(c);
    }

    /** 从 SharedPreferences 重新读取方块外观风格并刷新内存缓存。 */
    static String refreshBlockStyle(Context c) {
        String v = BLOCK_STYLE_WIREFRAME;
        if (c != null) {
            try { v = BlockTheme.normalize(Store.prefs(c, "home").getString(BLOCK_STYLE_KEY, BLOCK_STYLE_WIREFRAME)); }
            catch (Throwable ignored) { }
        }
        blockStyleCache = v;
        return v;
    }

    /** 持久化并立即更新方块外观风格缓存。 */
    static void setBlockStyle(Context c, String style) {
        String v = BlockTheme.normalize(style);
        blockStyleCache = v;
        if (c != null) {
            try { Store.prefs(c, "home").edit().putString(BLOCK_STYLE_KEY, v).commit(); }
            catch (Throwable ignored) { }
        }
    }

    /** 当前是否启用 2.0.88 经典「硬块阴影」风格（默认 false，保持现有圆角线框方格完全不变）。 */
    static boolean hardShadow(Context c) {
        return BlockTheme.isShadow(blockStyle(c));
    }

    /** 简洁模式（默认关）：精简首页与设置，首页卡片采用紧凑布局。 */
    static boolean simpleMode(Context c) {
        try { return Store.prefs(c, "home").getBoolean(SIMPLE_KEY, false); } catch (Throwable t) { return false; }
    }

    /** 设置里选了“方块”风格（默认经典）。 */
    static boolean on(Context c) {
        if (LaunchGuard.classicOnly) return false;   // 连着四次没能正常打开：这次运行先用经典风格（设置不改）
        try { return "blocks".equals(Store.prefs(c, "home").getString(STYLE_KEY, "blocks")); } catch (Throwable t) { return false; }
    }

    /** 首页卡片大小：0 紧凑 / 1 标准（默认）/ 2 宽松，见 Density。简洁模式下自动使用紧凑档。 */
    static int density(Context c) {
        if (simpleMode(c)) return Density.COMPACT;
        try { return Density.clamp(Store.prefs(c, "home").getInt(DENSITY_KEY, Density.STANDARD)); } catch (Throwable t) { return Density.STANDARD; }
    }

    /** 英文小字（每个中文标题上面那一行）。默认开，设置里可以关。 */
    static boolean caps(Context c) {
        // 2026-12 新版：默认不再印英文大写小字（设置里还能打开）
        try { return Store.prefs(c, "home").getBoolean(CAPS_KEY, false); } catch (Throwable t) { return false; }
    }

    static int dp(Context c, int v) { return Ui.dp(c, v); }

    // ------------------------------------------------------------------ 墨水屏动画（设置 → 显示与刷新 → 动画：关 / 简洁 / 完整）

    static final String ANIM_KEY = "ui_anim";
    static final String[] ANIM_L = { "关", "简洁", "完整" };
    /** 0 关，1 简洁（默认：换页 / 设置单用两三步硬件擦除），2 完整（再加按下反色、卡片加入时闪一下边框）。 */
    static int anim(Context c) {
        try { return Math.max(0, Math.min(2, Store.prefs(c, "home").getInt(ANIM_KEY, 1))); } catch (Throwable t) { return 1; }
    }

    static final int DIR_DOWN = 0, DIR_UP = 1, DIR_LEFT = 2, DIR_RIGHT = 3;
    static final int KIND_PAGE = 0, KIND_SHEET = 1, KIND_LIST = 2;

    /**
     * 下一次画面变化用墨水屏控制器的硬件擦除（MTK swipe，显示桥的 SWIPE 一次性命令）：只有几步，不是连续动画；
     * 中间帧是控制器自己的快刷，最后一帧是 REAGL（GLR16），不闪、不留残影。i.MX 的机型没有这个功能，桥会直接照常刷新。
     */
    static void swipe(Context c, int dir, int kind) {
        int lv = anim(c);
        if (lv == 0) return;
        int steps = kind == KIND_LIST ? lv : lv + 1;   // 简洁：翻列表 1 步、换页 / 设置单 2 步；完整：2 / 3 步
        HostLink.epd("SWIPE " + dir + " " + steps);
    }

    /**
     * 和 {@link Ui#fast} 一样抬手时才生效；动画选“完整”时，按下的那一刻把这个方块反色（墨水屏上是一次很快的小块 DU 刷新），
     * 抬手时还原，像 Kindle 原生的按下反馈。其余档位不画按下状态（少一次刷新）。
     */
    static void fast(final View v) { fast(v, false); }

    static void fast(final View v, final boolean disallowParent) {
        final int slop = android.view.ViewConfiguration.get(v.getContext()).getScaledTouchSlop();
        final int longMs = android.view.ViewConfiguration.getLongPressTimeout();
        v.setOnTouchListener(new View.OnTouchListener() {
            private boolean armed, inverted, longFired;
            private final Runnable longRun = new Runnable() {
                @Override public void run() {
                    if (armed && v.isAttachedToWindow()) {
                        longFired = true;
                        armed = false;
                        invert(v, false);
                        v.performLongClick();
                    }
                }
            };
            private void invert(View view, boolean on) {
                if (on == inverted) return;
                inverted = on;
                if (on) {
                    Paint p = new Paint();
                    p.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[] { -1, 0, 0, 0, 255, 0, -1, 0, 0, 255, 0, 0, -1, 0, 255, 0, 0, 0, 1, 0 }));
                    view.setLayerType(View.LAYER_TYPE_SOFTWARE, p);
                } else view.setLayerType(View.LAYER_TYPE_NONE, null);
            }
            @Override public boolean onTouch(View view, MotionEvent e) {
                if (!view.isEnabled()) return false;
                switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (disallowParent && view.getParent() != null) view.getParent().requestDisallowInterceptTouchEvent(true);
                    armed = true;
                    longFired = false;
                    Perf.touch(e);
                    if (view.isLongClickable()) view.postDelayed(longRun, longMs);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (e.getX() < -slop || e.getY() < -slop || e.getX() > view.getWidth() + slop || e.getY() > view.getHeight() + slop) {
                        view.removeCallbacks(longRun);
                        armed = false;
                        invert(view, false);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    view.removeCallbacks(longRun);
                    invert(view, false);
                    if (armed && !longFired) { armed = false; Ui.clickAfterDispatch(view); }
                    return true;
                default:
                    view.removeCallbacks(longRun);
                    armed = false;
                    invert(view, false);
                    return true;
                }
            }
        });
    }

    /** 直角黑框（墨水屏上圆角边缘会抖成灰点，方块风格全部用直角）。 */
    static GradientDrawable box(Context c, int strokePx, boolean filled) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(filled ? Color.BLACK : Color.WHITE);
        if (strokePx > 0) g.setStroke(strokePx, Color.BLACK);
        return g;
    }

    /** 外框线宽：默认线框方格 1.1x（≥2px），硬块阴影 2.0.88 经典 1.5x（≥2px 纯黑描边）。 */
    static int stroke(Context c) { return BlockTheme.strokePx(blockStyle(c), c.getResources().getDisplayMetrics().density); }
    /**
     * 设计规范（2026-12 美术调整）：线只有两种粗细。框线 = stroke（PW6 上 2 像素，卡片、按钮、开关、对话框），
     * 细线 = hairline（PW6 上 1 像素，列表行之间、分组标题下面、页内分隔）。以前框 3 像素、行间线 2 像素，整页线条偏粗偏重。
     */
    static int hairline(Context c) { return Math.max(1, Math.round(c.getResources().getDisplayMetrics().density * 0.6f)); }
    /**
     * 投影宽度。默认「线框方格」为 0（圆角极简线框）；切换「硬块阴影」时恢复 2.0.88 经典右下 3dp 实心纯黑硬偏移阴影。
     */
    static int shade(Context c) { return BlockTheme.shadePx(blockStyle(c), dp(c, 3)); }
    /** 卡片圆角半径：默认「线框方格」8dp 圆角，「硬块阴影」0px 直角。 */
    static int radius(Context c) { return BlockTheme.radiusPx(blockStyle(c), dp(c, 8)); }

    /**
     * 方块风格的主框：默认「线框方格」画圆角极简线框；切换「硬块阴影」时恢复 2.0.88 经典直角黑框 + 右下方实心纯黑硬阴影（零抗锯齿残影），可选纯黑双线内框。
     * 硬阴影模式下框画在 [0, w-投影) × [0, h-投影)，投影在右边和下边；放内容的控件要在右边和下边多留出投影的宽度（见 {@link #framePad}）。
     */
    static final class Frame extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Context ctx;
        private final int customStroke;
        private final boolean wantShadow, wantDouble, filled;
        private int rad;
        /** 胶囊形（第八轮）：线框方格模式下圆角 = 高度的一半（最多 pillCap），按钮、分段条用；硬块阴影模式下保持直角。 */
        private int pillCap = 0;
        Frame pill(Context c) { pillCap = dp(c, 28); return this; }
        private final android.graphics.RectF rf = new android.graphics.RectF();
        private final android.graphics.Path clip = new android.graphics.Path();
        Frame(Context c, boolean shadow, boolean dbl, boolean filled) {
            ctx = c.getApplicationContext() != null ? c.getApplicationContext() : c;
            customStroke = 0;
            wantShadow = shadow;
            wantDouble = dbl;
            this.filled = filled;
            rad = radius(c);
        }
        /** 指定线宽（封面、缩略图用 1 像素细框）。 */
        Frame(Context c, int strokePx, boolean filled) {
            ctx = c.getApplicationContext() != null ? c.getApplicationContext() : c;
            customStroke = strokePx;
            wantShadow = false;
            wantDouble = false;
            this.filled = filled;
            rad = radius(c);
        }
        private int strokePx() { return customStroke > 0 ? customStroke : stroke(ctx); }
        int shadePx() { return wantShadow ? shade(ctx) : 0; }
        private int innerPx() { return BlockTheme.innerInsetPx(blockStyle(ctx), wantDouble, dp(ctx, 4)); }
        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            int st = strokePx();
            if (hardShadow(ctx)) {
                int sh = shadePx(), inner = innerPx();
                int l = b.left, t = b.top, r = b.right - sh, bt = b.bottom - sh;
                p.setAntiAlias(false);
                p.setColor(Color.BLACK);
                p.setStyle(Paint.Style.FILL);
                if (sh > 0) {
                    c.drawRect(l + sh, bt, b.right, b.bottom, p);
                    c.drawRect(r, t + sh, b.right, bt, p);
                }
                if (filled) {
                    c.drawRect(l, t, r, bt, p);
                } else {
                    fillWhite(c, l, t, r, bt, p);
                    p.setColor(Color.BLACK);
                    c.drawRect(l, t, r, t + st, p);
                    c.drawRect(l, bt - st, r, bt, p);
                    c.drawRect(l, t, l + st, bt, p);
                    c.drawRect(r - st, t, r, bt, p);
                    if (inner > 0) {
                        int w1 = Math.max(1, st / 2);
                        c.drawRect(l + inner, t + inner, r - inner, t + inner + w1, p);
                        c.drawRect(l + inner, bt - inner - w1, r - inner, bt - inner, p);
                        c.drawRect(l + inner, t + inner, l + inner + w1, bt - inner, p);
                        c.drawRect(r - inner - w1, t + inner, r - inner, bt - inner, p);
                    }
                }
                return;
            }
            p.setAntiAlias(true);
            float half = st / 2f;
            rf.set(b.left + half, b.top + half, b.right - half, b.bottom - half);
            rad = pillCap > 0 ? (int) Math.min(pillCap, rf.height() / 2f) : radius(ctx);
            if (filled) {
                p.setStyle(Paint.Style.FILL); p.setColor(Color.BLACK);
                c.drawRoundRect(rf, rad, rad, p);
                return;
            }
            // 白底（有壁纸时按“卡片遮盖”画纱窗）裁成圆角
            clip.reset(); clip.addRoundRect(rf, rad, rad, android.graphics.Path.Direction.CW);
            c.save(); c.clipPath(clip);
            fillWhite(c, b.left, b.top, b.right, b.bottom, p);
            c.restore();
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(st); p.setColor(Color.BLACK);
            c.drawRoundRect(rf, rad, rad, p);
            p.setStyle(Paint.Style.FILL);
        }
        /**
         * 分页把这个框切成两半时补的那条边（PageScrollView）：y 是切口（画布坐标），l / r 是框的左右（r 含投影）。
         * top = 下一页顶上的边（画在切口下面），否则是这一页底下的边（画在切口上面）。双线框连里面那条细线一起补。
         */
        void drawCut(Canvas c, int l, int rWithShadow, int y, boolean top) {
            if (filled) return;
            int st = strokePx(), sh = shadePx(), inner = innerPx();
            int r = rWithShadow - sh, w1 = Math.max(1, st / 2);
            p.setAntiAlias(!hardShadow(ctx));
            p.setColor(Color.BLACK);
            p.setStyle(Paint.Style.FILL);
            if (top) {
                c.drawRect(l, y, r, y + st, p);
                if (inner > 0) c.drawRect(l + inner, y + inner, r - inner, y + inner + w1, p);
            } else {
                c.drawRect(l, y - st, r, y, p);
                if (inner > 0) c.drawRect(l + inner, y - inner - w1, r - inner, y - inner, p);
            }
        }
        int edge() { return strokePx() + innerPx() + 2; }
        /** 里面放了自带底色的格子（选中的黑块、白块）时：先按内沿裁掉，画完再把边框补画在最上面。 */
        void clipInside(Canvas c, int w, int h) {
            int st = strokePx();
            if (hardShadow(ctx)) {
                int sh = shadePx();
                c.clipRect(st, st, w - sh - st, h - sh - st);
                return;
            }
            float in = st;
            int curRad = pillCap > 0 ? (int) Math.min(pillCap, (h - st) / 2f) : radius(ctx);
            clip.reset();
            clip.addRoundRect(new android.graphics.RectF(in, in, w - in, h - in), Math.max(1, curRad - st), Math.max(1, curRad - st), android.graphics.Path.Direction.CW);
            c.clipPath(clip);
        }
        void strokeOver(Canvas c, int w, int h) {
            if (filled) return;
            int st = strokePx();
            if (hardShadow(ctx)) {
                int sh = shadePx(), r = w - sh, bt = h - sh;
                p.setAntiAlias(false);
                p.setStyle(Paint.Style.FILL); p.setColor(Color.BLACK);
                c.drawRect(0, 0, r, st, p);
                c.drawRect(0, bt - st, r, bt, p);
                c.drawRect(0, 0, st, bt, p);
                c.drawRect(r - st, 0, r, bt, p);
                return;
            }
            p.setAntiAlias(true);
            float half = st / 2f;
            rf.set(half, half, w - half, h - half);
            int curRad = pillCap > 0 ? (int) Math.min(pillCap, rf.height() / 2f) : radius(ctx);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(st); p.setColor(Color.BLACK);
            c.drawRoundRect(rf, curRad, curRad, p);
            p.setStyle(Paint.Style.FILL);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /**
     * 首页有壁纸时卡片里面的白底有多“实”（255 = 实心白，壁纸只在卡片之间露出来）。只有首页画在壁纸上，
     * 别的页面底下是白纸，半透明的白和实心白画出来一样，所以用一个全局值就够了（HomeActivity.blocksWall 设）。
     */
    static volatile int veil = 255;
    static final String WALLCARD_KEY = "blk_wallcard";
    static final String[] WALLCARD_L = { "实心白卡片", "半透明", "通透" };
    /**
     * 半透明不用半透明的白（墨水屏的“对比度”会把淡灰拉成白，半透明和实心看起来一样），而是“纱窗”：
     * 4×4 里 12 个（半透明）/ 8 个（通透）像素涂白，其余露出壁纸。值 = 涂白的像素数，16 = 实心。
     */
    private static final int[] WALLCARD_A = { 16, 12, 8 };
    static int wallCardAlpha(Context c) {
        int m = 0;
        try { m = Store.prefs(c, "home").getInt(WALLCARD_KEY, 0); } catch (Throwable ignored) { }
        return WALLCARD_A[m < 0 || m >= WALLCARD_A.length ? 0 : m] >= 16 ? 255 : WALLCARD_A[m];
    }
    private static final android.util.SparseArray<android.graphics.BitmapShader> SCREENS = new android.util.SparseArray<android.graphics.BitmapShader>();
    /** 按 veil 填白：255 = 实心；否则用“纱窗”网点。 */
    static void fillWhite(Canvas c, int l, int t, int r, int b, Paint p) {
        int v = veil;
        p.setColor(Color.WHITE);
        if (v >= 16) { c.drawRect(l, t, r, b, p); return; }
        android.graphics.BitmapShader sh = SCREENS.get(v);
        if (sh == null) {
            // Use ARGB_8888 (opaque white / transparent) instead of ALPHA_8 so HWUI & Skia
            // both render the 4x4 Bayer screen-door pattern identically.
            int[] px = new int[16];
            for (int i = 0; i < 16; i++) px[i] = Theme.BAYER[i] < v ? Color.WHITE : Color.TRANSPARENT;
            android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888);
            bm.setPixels(px, 0, 4, 0, 0, 4, 4);
            sh = new android.graphics.BitmapShader(bm, android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT);
            SCREENS.put(v, sh);
        }
        p.setFilterBitmap(false);
        p.setShader(sh);
        c.drawRect(l, t, r, b, p);
        p.setShader(null);
    }

    /** 没有框的一块白底，跟着 {@link #veil}（首页标题行压在壁纸上时用）。 */
    static final class Veil extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint();
        @Override public void draw(Canvas c) { android.graphics.Rect r = getBounds(); fillWhite(c, r.left, r.top, r.right, r.bottom, p); }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    static Frame frame(Context c) { return new Frame(c, true, false, false); }
    static Frame frameDouble(Context c) { return new Frame(c, true, true, false); }
    static Frame plain(Context c) { return new Frame(c, false, false, false).pill(c); }
    static Frame plainFilled(Context c) { return new Frame(c, false, false, true).pill(c); }

    /** 给带投影的框设内边距：四边 pad，右边和下边再加投影宽度。 */
    static void framePad(View v, int padDp) {
        Context c = v.getContext();
        int p = dp(c, padDp), s = shade(c);
        v.setPadding(p, p, p + s, p + s);
    }

    /** 小号英文大写字（关掉英文小字时返回 GONE 的控件，调用方不用判断）。 */
    static final String CAP_TAG = "blk_cap";
    static TextView cap(Context c, String en) {
        TextView t = Ui.text(c, en == null ? "" : en.toUpperCase(Locale.US), 10, true);
        t.setTag(CAP_TAG);
        t.setLetterSpacing(0.12f);   // 现代简约：英文小字无衬线、字距略开
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        if (en == null || !caps(c)) t.setVisibility(View.GONE);
        return t;
    }

    /** 英文小字 + 中文标题，竖着两行。 */
    static LinearLayout titled(Context c, String en, String zh, float sp, boolean bold) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.addView(cap(c, en));
        TextView t = Ui.text(c, zh, sp, bold);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        l.addView(t);
        return l;
    }

    /** 黑底白字的分组标题条。 */
    /**
     * 分组标题（现代简约）：左对齐粗体字，下面一道细黑线，不再是整条黑底反白。
     * 用一个带底线的背景画（BottomRule），所以还是一个 TextView，调用方的布局参数不用改。
     */
    static TextView header(Context c, String zh) {
        TextView t = Ui.text(c, zh, 14, true);
        t.setTextColor(Color.BLACK);
        t.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        t.setLetterSpacing(0.06f);
        t.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 6));
        t.setTag("grouphead");   // 翻页时跟着下面的卡片走，不一个人留在页底（PageScrollView）；放进框里时 group() 会改成 GROUP_HEAD
        // 卡片外面的分组标题不画线（下面紧跟着卡片的上框，画了就是双线）；放进框里当组头时用 ruled() 加一道细线
        return t;
    }

    /** 框里的组头：底下一道 1 像素细线。 */
    static <T extends View> T ruled(T v) {
        Context c = v.getContext();
        v.setBackground(new BottomRule(hairline(c)));
        v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), dp(c, 8));
        return v;
    }
    static View header(Context c, Icons.Kind icon, String zh) {
        if (icon == null) return ruled(header(c, zh));
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        bar.setBackground(new BottomRule(hairline(c)));
        bar.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 8));
        Icons.IconView iv = new Icons.IconView(c, icon);
        LinearLayout.LayoutParams ilp = lp(dp(c, 18), dp(c, 18));
        ilp.rightMargin = dp(c, 8);
        bar.addView(iv, ilp);
        TextView t = Ui.text(c, zh, 14, true);
        t.setTextColor(Color.BLACK);
        t.setLetterSpacing(0.06f);
        bar.addView(t);
        return bar;
    }

    /** 只在顶边画一道线的背景（翻页条用）。 */
    static final class TopRule extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint();
        private final int w;
        TopRule(int w) { this.w = w; p.setColor(Color.BLACK); }
        @Override public void draw(Canvas c) { android.graphics.Rect r = getBounds(); c.drawRect(r.left, r.top, r.right, r.top + w, p); }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** 只在底边画一道线的背景（分组标题用）。 */
    static final class BottomRule extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint();
        private final int w;
        BottomRule(int w) { this.w = w; p.setColor(Color.BLACK); }
        @Override public void draw(Canvas c) { android.graphics.Rect r = getBounds(); c.drawRect(r.left, r.bottom - w, r.right, r.bottom, p); }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /**
     * 竖排的卡片（2026-12 重建）：不再套框。顶上一道 1 像素细线把它和上一块分开，内容和页标题对齐同一条左边线，
     * 靠留白和字号分层次（杂志 / Kindle 原生的做法），不再一页十几个框套框。有壁纸时底下照样垫白（Open）。
     */
    static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        if (hardShadow(c)) {
            l.setBackground(frame(c));
            framePad(l, 14);
            return l;
        }
        l.setBackground(new Open(hairline(c), 0));
        // 上下留白跟着“桌面密度”走（紧凑 7 / 4、标准 14 / 10、宽松 18 / 14）：第四轮改成开放式排版时写死成了标准档
        int p = Density.cardPadDp(density(c));
        l.setPadding(0, dp(c, p + 2), 0, dp(c, Math.max(4, p - 2)));
        return l;
    }

    /** 开放式块的背景：按 veil 垫白（有壁纸时字不直接压在壁纸上），顶上 / 底下可选一道线（0 = 不画）。 */
    static final class Open extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint();
        private final int top, bottom;
        Open(int topPx, int bottomPx) { top = topPx; bottom = bottomPx; }
        @Override public void draw(Canvas c) {
            android.graphics.Rect r = getBounds();
            fillWhite(c, r.left, r.top, r.right, r.bottom, p);
            p.setColor(Color.BLACK);
            if (top > 0) c.drawRect(r.left, r.top, r.right, r.top + top, p);
            if (bottom > 0) c.drawRect(r.left, r.bottom - bottom, r.right, r.bottom, p);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /**
     * 分组标题（开放式分组用）：小号粗体、字距略开，下面一道 2 像素粗线——像 Kindle 设置页和报纸的栏目头。
     * 组里的行之间是 1 像素细线，组的最后一行下面再一道细线收住。
     */
    static View sectionHead(Context c, Icons.Kind icon, String title) {
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.LEFT | Gravity.BOTTOM);
        bar.setBackground(new BottomRule(stroke(c)));   // 分组标题用 2px 清晰黑线，区别于行间 1px 细线
        bar.setPadding(0, dp(c, 18), 0, dp(c, 8));
        TextView t = Ui.text(c, title, 13, true);
        t.setLetterSpacing(0.08f);
        t.setTextColor(Color.BLACK);
        t.setIncludeFontPadding(false);
        bar.addView(t);
        bar.setTag(GROUP_HEAD);
        return bar;
    }

    /** 只有字的栏目头（调用方要拿它改字时用）：和 sectionHead 同一个样子。 */
    /** 栏目标题：第十轮起是小一号的常规字、加字距（杂志的栏目名那样），不再是粗体。 */
    static void label(TextView t) {
        t.setLetterSpacing(0.18f);
        Fonts.apply(t, false);
    }

    /** 左边一道黑竖线（提示、引文）。 */
    static final class LeftBar extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint(); private final int w;
        LeftBar(int w) { this.w = w; p.setColor(Color.BLACK); }
        @Override public void draw(Canvas c) { android.graphics.Rect b = getBounds(); c.drawRect(b.left, b.top, b.left + w, b.bottom, p); }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    static TextView sectionText(Context c, String title) {
        TextView t = Ui.text(c, title, 13, true);
        t.setLetterSpacing(0.08f);
        t.setTextColor(Color.BLACK);
        t.setBackground(new BottomRule(stroke(c)));
        t.setPadding(0, dp(c, 18), 0, dp(c, 8));
        t.setTag(GROUP_HEAD);
        return t;
    }

    /** 圆形底（下拉面板的快捷开关）：线框方格 = 细框圆 / 实心黑圆；硬块阴影 = 直角黑框 / 实心黑块 + 右下硬阴影。 */
    static final class Ring extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Context ctx;
        boolean on;
        Ring(Context c, boolean on) {
            ctx = c.getApplicationContext() != null ? c.getApplicationContext() : c;
            this.on = on;
            p.setColor(Color.BLACK);
        }
        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            int st = stroke(ctx);
            if (hardShadow(ctx)) {
                int sh = Math.max(2, dp(ctx, 2));
                int l = b.left, t = b.top, r = b.right - sh, bt = b.bottom - sh;
                p.setAntiAlias(false);
                p.setColor(Color.BLACK);
                p.setStyle(Paint.Style.FILL);
                c.drawRect(l + sh, bt, b.right, b.bottom, p);
                c.drawRect(r, t + sh, b.right, bt, p);
                if (on) {
                    c.drawRect(l, t, r, bt, p);
                } else {
                    p.setColor(Color.WHITE);
                    c.drawRect(l, t, r, bt, p);
                    p.setColor(Color.BLACK);
                    c.drawRect(l, t, r, t + st, p);
                    c.drawRect(l, bt - st, r, bt, p);
                    c.drawRect(l, t, l + st, bt, p);
                    c.drawRect(r - st, t, r, bt, p);
                }
                return;
            }
            p.setAntiAlias(true);
            float r = Math.min(b.width(), b.height()) / 2f;
            p.setColor(Color.BLACK);
            p.setStyle(on ? Paint.Style.FILL : Paint.Style.STROKE);
            p.setStrokeWidth(st);
            c.drawCircle(b.exactCenterX(), b.exactCenterY(), on ? r : r - st / 2f, p);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** 开放式分组：sectionHead + 行（addRow 加，行间细线），没有外框。title 为 null 时只有行。 */
    static LinearLayout openGroup(Context c, Icons.Kind icon, String title) {
        LinearLayout g = new LinearLayout(c);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setTag("split");
        g.setBackground(new Open(0, hairline(c)));
        if (title != null) g.addView(sectionHead(c, icon, title));
        return g;
    }

    /** 行放进开放式分组：左右不再留框内边距，文字和页标题对齐同一条左边线（上下内边距不变）。 */
    static View flush(View row) {
        if (row != null) row.setPadding(0, row.getPaddingTop(), 0, row.getPaddingBottom());
        return row;
    }

    /**
     * 空状态 / 读取中：居中一个带框的图标、一行粗体标题、一行说明；读取中再加一条方块进度（静止的，不做动画）。
     * 用来代替一句孤零零的提示文字。
     */
    static LinearLayout empty(Context c, Icons.Kind icon, String title, String hint, boolean loading) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(dp(c, 20), dp(c, 28), dp(c, 20), dp(c, 28));
        FrameLayout ib = new FrameLayout(c);
        ib.addView(new Icons.IconView(c, icon), new FrameLayout.LayoutParams(dp(c, 40), dp(c, 40), Gravity.CENTER));
        l.addView(ib, lp(dp(c, 60) + shade(c), dp(c, 60) + shade(c)));
        TextView t = Ui.text(c, title, 17, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(c, 12), 0, dp(c, 4));
        l.addView(t, match());
        if (hint != null && hint.length() > 0) {
            TextView h = Ui.text(c, hint, 13, false);
            h.setGravity(Gravity.CENTER);
            l.addView(h, match());
        }
        if (loading) {
            BlockBar b = new BlockBar(c, 8);
            b.noPercent();
            b.setValue(3);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(c, 200), ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.topMargin = dp(c, 12);
            l.addView(b, bp);
        }
        return l;
    }

    /** 黑底白字的小标签（“继续阅读”）。 */
    static TextView chip(Context c, String s) {
        // 细框小标签（以前黑底白字：首页最显眼的地方是一条黑块，抢了书名的风头）
        TextView t = Ui.text(c, s, 13, true);
        t.setTextColor(Color.BLACK);
        t.setBackground(new Pill(c));
        t.setPadding(dp(c, 10), dp(c, 3), dp(c, 10), dp(c, 3));
        t.setGravity(Gravity.CENTER);
        return t;
    }

    /** 两头半圆的细框（小标签用）；硬块阴影模式下为纯黑直角框。 */
    static final class Pill extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Context ctx;
        private final int st;
        Pill(Context c) {
            ctx = c.getApplicationContext() != null ? c.getApplicationContext() : c;
            st = hairline(c) + 1;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(st);
            p.setColor(Color.BLACK);
        }
        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            if (hardShadow(ctx)) {
                int sw = Math.max(2, stroke(ctx));
                p.setAntiAlias(false);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.BLACK);
                c.drawRect(b.left, b.top, b.right, b.top + sw, p);
                c.drawRect(b.left, b.bottom - sw, b.right, b.bottom, p);
                c.drawRect(b.left, b.top, b.left + sw, b.bottom, p);
                c.drawRect(b.right - sw, b.top, b.right, b.bottom, p);
                return;
            }
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(st);
            p.setColor(Color.BLACK);
            float h = st / 2f, r = (b.height() - st) / 2f;
            c.drawRoundRect(new android.graphics.RectF(b.left + h, b.top + h, b.right - h, b.bottom - h), r, r, p);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** 文件类型角标：细框里的 TXT / EPUB / JPG。 */
    static TextView badge(Context c, String s) {
        TextView t = Ui.text(c, s, 9, true);
        t.setBackground(plain(c));
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(c, 2), dp(c, 2), dp(c, 2), dp(c, 2));
        return t;
    }

    static LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }
    static LinearLayout.LayoutParams weight(float wt) { return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, wt); }
    static LinearLayout.LayoutParams match() { return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); }
    static LinearLayout.LayoutParams gap(Context c, int topDp) { LinearLayout.LayoutParams p = match(); p.topMargin = dp(c, topDp); return p; }

    /**
     * 2026-12 新版：行下面不再挂一两行解释。短的（≤12 字，多半是当前状态，如“开”“30 分钟”“已连接”）照常显示，
     * 长的说明默认收起——要讲的用法改成第一次用到时的一次性提示（{@link #tip}）。设置里 row_hints 打开可以恢复。
     */
    static final String HINTS_KEY = "row_hints";
    static String brief(Context c, String desc) {
        if (desc == null) return null;
        if (desc.length() <= 12) return desc;
        try { if (Store.prefs(c, "home").getBoolean(HINTS_KEY, false)) return desc; } catch (Throwable ignored) { }
        return null;
    }

    /**
     * 一次性提示（用引导代替整页说明）：细框圆角里一句话 + “知道了”；点了以后这条（按 key 记）再也不出现。
     * 已经看过的返回一个 GONE 的空 View，调用方不用判断。
     */
    static View tip(final Context c, final String key, String text) {
        final android.content.SharedPreferences sp = Store.prefs(c, "home");
        if (sp.getBoolean("tip_" + key, false)) { View v = new View(c); v.setVisibility(View.GONE); return v; }
        final LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        // 第十轮：不再是带框的提示块（像系统警告），改成左边一道黑竖线 + 一句话，像书页边的批注
        l.setBackground(new LeftBar(dp(c, 3)));
        l.setPadding(dp(c, 16), dp(c, 4), 0, dp(c, 4));
        TextView t = Ui.text(c, text, 15, false);
        t.setLineSpacing(0, 1.1f);
        l.addView(t, weight(1));
        TextView ok = Ui.text(c, "知道了", 14, false);
        ok.setPaintFlags(ok.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(dp(c, 14), 0, dp(c, 10), 0);
        ok.setMinHeight(dp(c, 44));
        ok.setClickable(true);
        ok.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            sp.edit().putBoolean("tip_" + key, true).apply();
            l.setVisibility(View.GONE);
        } });
        fast(ok);
        l.addView(ok);
        return l;
    }

    /** 设置行：左边中文 + 英文小字，右边一个控件；下面一条细线。 */
    static LinearLayout row(Context c, String zh, String en, final View control) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(c, 16), dp(c, 10), dp(c, 12), dp(c, 10));
        r.setMinimumHeight(dp(c, 58));
        LinearLayout left = new LinearLayout(c);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(0, 0, control != null ? dp(c, 12) : 0, 0);
        // 行标题用常规字重（规范：粗体只给页标题、分组标题、卡片标题和数字；以前每一行都是粗体，整页发黑、没有层次）
        TextView t = Ui.text(c, zh, 17, false);
        left.addView(t);
        // 第二行本来是英文小字（全大写、10 号字、“显示英文小字”关掉就隐藏）。很多设置行在这里传的是中文说明：
        // 夹在里面的英文被转成大写（“直接进入 VERADROID”），字比同一组里别的行的说明小，关掉英文小字时说明整行消失。
        // 含中文的就按 navRow 的说明文字显示。
        if (en != null && !en.matches("[\\x00-\\x7F]*")) {
            en = brief(c, en);
        }
        if (en != null && !en.matches("[\\x00-\\x7F]*")) {
            TextView h = Ui.text(c, en, 13, false);
            h.setSingleLine(false);
            h.setMaxLines(2);
            h.setEllipsize(TextUtils.TruncateAt.END);
            h.setPadding(0, dp(c, 2), 0, 0);
            left.addView(h);
        } else left.addView(cap(c, en));
        r.addView(left, weight(1));
        if (control != null) {
            r.addView(control);
            wholeRow(r, control);
        }
        return r;
    }

    /**
     * 整行都能点（QQ 群 #138：以前只有右边那个小框 / 两个字有反应，单手拿着 Kindle 时够不着）：行里是一个“状态”控件
     * （开关、步进器、只有两档的分段条）时，点这一行的任何地方都等于点它——开关就切换，步进器等于点中间的值（下一档 / 打开选择表），
     * 两档分段就换到另一档。别的控件（会立刻执行动作的按钮之类）不接管，返回 null。
     */
    static Runnable rowAction(final View control) {
        if (control == null) return null;
        if (control instanceof Switch || control instanceof Icons.Toggle) {
            return new Runnable() { @Override public void run() { control.performClick(); } };
        }
        if (control instanceof Stepper) {
            return new Runnable() { @Override public void run() { ((Stepper) control).tap(); } };
        }
        if (control instanceof SegBar && ((SegBar) control).count() == 2) {
            return new Runnable() { @Override public void run() { ((SegBar) control).flip(); } };
        }
        return null;
    }

    /** 把 row 整行的点按交给 control（见 {@link #rowAction}）；control 不是状态控件时什么都不做，返回 false。 */
    static boolean wholeRow(View row, View control) {
        return wholeRow(row, rowAction(control));
    }

    static boolean wholeRow(View row, final Runnable act) {
        if (row == null || act == null) return false;
        row.setClickable(true);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { act.run(); }
        });
        fast(row);
        return true;
    }

    /** 撤掉 {@link #wholeRow}（行里后来又加了第二个控件：点空白处不知道该算哪个）。 */
    static void unWholeRow(View row) {
        if (row == null) return;
        row.setOnTouchListener(null);
        row.setOnClickListener(null);
        row.setClickable(false);
    }

    /** 竖排列表里两行之间的细线。 */
    static View hair(Context c) { return Ui.rule(c, hairline(c), Color.BLACK); }
    static View vrule(Context c) { View v = new View(c); v.setBackgroundColor(Color.BLACK); return v; }

    /** 统计小方块：英文小字、中文名、右下大数字。 */
    static LinearLayout tile(Context c, String en, String zh, String value) {
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(LinearLayout.HORIZONTAL);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(0, dp(c, 8), dp(c, 12), dp(c, 8));   // 不套框：并排时调用方在中间放细竖线
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.addView(cap(c, en));
        TextView z = Ui.text(c, zh, 13, false);
        z.setSingleLine(true);
        l.addView(z);
        t.addView(l, weight(1));
        TextView v = Ui.text(c, value, 22, true);
        v.setSingleLine(true);
        v.setTag("value");
        t.addView(v);
        return t;
    }

    /** 竖排的统计格：大数字在上，名字在下（“我的”页三格一排）。 */
    static LinearLayout stat(Context c, String value, String zh, String en) {
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(0, dp(c, 6), dp(c, 8), dp(c, 6));   // 不套框：大数字 + 名字，并排时中间细竖线
        TextView v = Ui.text(c, value, 30, false);
        Fonts.title(v);   // 第八轮：数字用 Bookerly，像书里的页码
        v.setSingleLine(true);
        t.addView(v);
        TextView z = Ui.text(c, zh, 13, false);
        z.setSingleLine(true);
        t.addView(z);
        t.addView(cap(c, en));
        return t;
    }

    /** 列表里一行可以点的条目：可选左侧矢量图标 + 左对齐标题 + 小字说明，右边一个 ›。 */
    static LinearLayout navRow(Context c, String zh, String hint, View.OnClickListener l) {
        return navRow(c, null, zh, hint, l);
    }

    static LinearLayout navRow(Context c, Icons.Kind icon, String zh, String hint, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(c, 16), dp(c, 10), dp(c, 12), dp(c, 10));
        r.setMinimumHeight(dp(c, 58));
        if (icon != null) {
            LinearLayout.LayoutParams ilp = lp(dp(c, 22), dp(c, 22));
            ilp.rightMargin = dp(c, 16);
            r.addView(new Icons.IconView(c, icon), ilp);
        }
        LinearLayout mid = new LinearLayout(c);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setGravity(Gravity.LEFT);
        mid.setPadding(0, 0, dp(c, 12), 0);
        TextView t = Ui.text(c, zh, 17, false);
        t.setGravity(Gravity.LEFT);
        mid.addView(t);
        hint = brief(c, hint);
        if (hint != null) {
            TextView h = Ui.text(c, hint, 13, false);
            h.setGravity(Gravity.LEFT);
            h.setSingleLine(false);
            h.setMaxLines(2);
            h.setEllipsize(TextUtils.TruncateAt.END);
            h.setPadding(0, dp(c, 2), 0, 0);
            mid.addView(h);
        }
        r.addView(mid, weight(1));
        r.addView(new Icons.IconView(c, Icons.Kind.CHEV_R), lp(dp(c, 14), dp(c, 14)));   // 右边的 › 小一号，只做提示
        r.setClickable(true);
        r.setOnClickListener(l);
        Blocks.fast(r);
        return r;
    }

    /** 方框里的图标按钮（页面右上角的“⋯”、设置页的返回）。 */
    static View squareButton(Context c, Icons.Kind k, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(c);
        // 不再套方框：页头右上角的返回 / ⋯ 只画图标（点按区域仍是 48dp 见方）。框只留给真正的按钮和卡片，页头更干净
        int s = dp(c, 48) + shade(c);
        Icons.IconView iv = new Icons.IconView(c, k);
        f.addView(iv, new FrameLayout.LayoutParams(dp(c, 24), dp(c, 24), Gravity.CENTER));
        f.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        f.setClickable(true);
        f.setOnClickListener(l);
        Blocks.fast(f);
        return f;
    }

    /** 文字按钮：直角黑框，filled = 黑底白字。 */
    static TextView button(Context c, String s, boolean filled, View.OnClickListener l) {
        TextView t = Ui.text(c, L.t(s, "按钮"), Ui.BTN, filled);   // 第八轮：描边按钮常规字重，只有主按钮粗体
        t.setGravity(Gravity.CENTER);
        t.setTextColor(filled ? Color.WHITE : Color.BLACK);
        t.setBackground(filled ? plainFilled(c) : plain(c));
        t.setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8));
        t.setMinHeight(dp(c, 48));
        t.setClickable(true);
        t.setOnClickListener(l);
        Blocks.fast(t);
        return t;
    }

    /**
     * 子页面的页头（2026-12 重建）：左上角一行“‹ 我的”（写明回到哪一页，点按区 44dp 高），下面大标题，右边可以放一个按钮。
     * 以前返回键是右上角一个孤零零的“‹”，和“⋯”在同一个位置，进了几层以后不知道会退到哪里。
     * 回到哪一页的名字由调用方填（BlocksHome.show 每次显示时更新，标签上打了 BACK_TAG）。
     */
    static final String BACK_TAG = "blk_backlabel", TITLE_TAG = "blk_pagetitle";
    static LinearLayout subHead(Context c, String backLabel, View.OnClickListener back, String zh, View right) {
        LinearLayout h = new LinearLayout(c);
        h.setOrientation(LinearLayout.VERTICAL);
        h.setPadding(dp(c, 20), dp(c, 6), dp(c, 16), dp(c, 10));
        LinearLayout b = new LinearLayout(c);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(0, 0, dp(c, 24), 0);
        b.addView(new Icons.IconView(c, Icons.Kind.BACK), lp(dp(c, 18), dp(c, 18)));
        TextView bl = Ui.text(c, backLabel == null ? "返回" : backLabel, 15, false);
        bl.setTag(BACK_TAG);
        bl.setSingleLine(true);
        bl.setPadding(dp(c, 4), 0, 0, 0);
        b.addView(bl);
        b.setMinimumHeight(dp(c, 44));
        b.setClickable(true);
        b.setOnClickListener(back);
        fast(b);
        h.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(c, 44)));
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.text(c, zh, 30, false);
        Fonts.title(t);   // 第八轮：页标题用宋体 / Bookerly
        t.setTag(TITLE_TAG);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(t, weight(1));
        if (right != null) { headLinks(c, right); row.addView(right); }
        h.addView(row, match());
        return h;
    }

    /**
     * 第二十轮：页头右边的按钮（“附近”“刷新”“全部删除”……）不再是胶囊，改成一个字一个字的链接，
     * 像 Kindle 书库页顶上的“排序”“筛选”：页头只有标题是重的，动作是轻的。点按区照旧 48dp 高。
     * 只处理普通按钮（有底框的 TextView，或者一排都是这种按钮）；图标按钮、开关之类不动。
     */
    static void headLinks(Context c, View v) {
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            if (t.getBackground() == null || !t.isClickable()) return;
            t.setBackground(null);
            t.setTextColor(Color.BLACK);
            Fonts.apply(t, false);
            t.setTextSize(Ui.textSp(16) * Ui.uiScale(c));
            t.setPadding(dp(c, 24), 0, 0, 0);   // 留白放左边：几个链接之间隔开，最右一个和下面内容右边对齐
            t.setMinHeight(dp(c, 48));
            t.setMinimumHeight(dp(c, 48));
            t.setGravity(Gravity.CENTER);
            return;
        }
        if (!(v instanceof LinearLayout)) return;
        LinearLayout l = (LinearLayout) v;
        for (int i = 0; i < l.getChildCount(); i++) {
            View k = l.getChildAt(i);
            if (k instanceof TextView ? k.getBackground() == null || !k.isClickable() : k instanceof ViewGroup || k.isClickable()) return;   // 混着别的东西：不动
        }
        for (int i = 0; i < l.getChildCount(); i++) {
            View k = l.getChildAt(i);
            if (k instanceof TextView) headLinks(c, k);
            else k.setLayoutParams(new LinearLayout.LayoutParams(0, 1));   // 按钮之间的空隙：链接自己有左右留白
        }
    }

    /** 页面最上面的标题区：英文小字一行（可以带数字，如 “LIBRARY / 12 BOOKS”）、大标题、右边一个方框按钮。 */
    static LinearLayout pageHead(Context c, String en, String zh, View right) {
        LinearLayout h = new LinearLayout(c);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(dp(c, 20), dp(c, 18), dp(c, 16), dp(c, 10));
        LinearLayout l = titled(c, en, zh, 32, false);   // 大标题常规字重，靠字号和留白撑场面
        Fonts.title((TextView) l.getChildAt(1));   // 第八轮：宋体 / Bookerly
        h.addView(l, weight(1));
        if (right != null) h.addView(right);
        return h;
    }


    /**
     * 单独一个 Activity（Wi-Fi、蓝牙、存储空间、统计……）在方块风格下的页头：英文小字 + 大标题，右边是 extra（可以没有）和一个返回方块。
     * 和“我的”下面的设置页同一个样子。
     */
    static LinearLayout activityHead(final android.app.Activity a, String en, String zh, View extra) {
        // 返回在左上角（“‹ 返回”），右边只放这一页自己的按钮
        LinearLayout h = subHead(a, "返回", new View.OnClickListener() { @Override public void onClick(View v) { a.onBackPressed(); } }, zh, extra);
        h.setPadding(dp(a, 16), dp(a, 2), dp(a, 16), dp(a, 8));
        return h;
    }

    /**
     * 别的应用上面的状态栏（StatusBarService，盖在窗口上面）在这一页会不会显示：显示的话内容从它下面开始。
     * 这几页自己在 onResume 里把状态栏藏起来了（setSuppressed），不用让。
     * 状态栏的占位窗口在的时候，系统已经把顶部让出来了（窗口的 inset），这里不能再让一次。
     */
    static int statusInset(android.app.Activity a) {
        if (a instanceof StatsActivity || a instanceof StorageActivity || a instanceof BackupActivity || a instanceof StoreActivity || a instanceof FontStoreActivity || a instanceof InboxActivity || a instanceof HomeLibraryActivity
            || a instanceof TransferActivity || a instanceof HomeActivity || a instanceof LockSettingsActivity || a instanceof ScreensaverActivity
            || a instanceof WifiActivity || a instanceof BluetoothActivity || a instanceof HostSettingsActivity || a instanceof AppDisplayActivity || a instanceof FilePickerActivity) return 0;
        try { if (!Store.prefs(a, "home").getBoolean("statusbar", false)) return 0; } catch (Throwable ignored) { }
        if (StatusBarService.reserving()) return 0;
        return StatusBarService.height(a);
    }

    /**
     * 在已经有左右边距的根布局里加方块页头（根布局的边距改成 16dp，页头自己不再留左右边距）。
     * 给那些整页是一个竖排 LinearLayout 的 Activity 用：只换页头，下面的内容照旧。
     */
    static LinearLayout headInto(android.app.Activity a, LinearLayout root, String en, String zh, View extra) {
        root.setPadding(dp(a, 16), statusInset(a), dp(a, 16), dp(a, 12));
        LinearLayout h = activityHead(a, en, zh, extra);
        h.setPadding(0, dp(a, 10), 0, dp(a, 8));
        root.addView(h, 0, match());
        return h;
    }

    /**
     * 只能整页翻的内容区（PageScrollView）+ 下面的翻页条“‹ 1/3 ›”（只有一页时不占地方）。
     * 翻页停在条目的边上（见 PageScrollView.page），一次只换一次画面。
     */
    static LinearLayout paged(Context c, View content) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        final PageScrollView sv = new PageScrollView(c);
        sv.addView(content, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        final Context cc = c;
        final Pager pager = new Pager(c, new Pager.Listener() {
            @Override public void onPage(int dir) { swipe(cc, dir > 0 ? DIR_UP : DIR_DOWN, KIND_LIST); if (sv.page(dir)) sv.firePage(); }
        });
        jumpOnMid(c, pager, sv);
        LinearLayout.LayoutParams pp = match();
        pp.topMargin = dp(c, 6);
        box.addView(pager, pp);
        final int[] last = { -1, -1 };
        final Runnable sync = new Runnable() { @Override public void run() {
            if (sv.getHeight() <= 0) return;
            int n = sv.pages();
            int cur = sv.currentPage();
            if (cur != last[0] || n != last[1]) {
                last[0] = cur;
                last[1] = n;
                pager.set(cur, n);
            }
            int vis = n > 1 ? View.VISIBLE : View.GONE;
            if (pager.getVisibility() != vis) pager.setVisibility(vis);
        } };
        pager.setVisibility(View.GONE);
        sv.setOnPage(sync);
        final android.view.ViewTreeObserver.OnPreDrawListener pdl = new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (sv.getHeight() <= 0) return true;
                int n = sv.pages();
                int cur = sv.currentPage();
                if (cur != last[0] || n != last[1]) {
                    last[0] = cur;
                    last[1] = n;
                    pager.set(cur, n);
                }
                int vis = n > 1 ? View.VISIBLE : View.GONE;
                if (pager.getVisibility() != vis) {
                    pager.setVisibility(vis);
                    return false;   // 跳过未放翻页条的半成品帧，立刻重排后再一次画齐（墨水屏少一次整屏重刷）
                }
                android.view.ViewTreeObserver vto = sv.getViewTreeObserver();
                if (vto.isAlive()) vto.removeOnPreDrawListener(this);
                return true;
            }
        };
        sv.getViewTreeObserver().addOnPreDrawListener(pdl);
        final View.OnLayoutChangeListener lcl = new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                    sv.removeCallbacks(sync);
                    sv.post(sync);
                }
            }
        };
        sv.addOnLayoutChangeListener(lcl);
        content.addOnLayoutChangeListener(lcl);
        sv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { }
            @Override public void onViewDetachedFromWindow(View v) {
                sv.removeCallbacks(sync);
                android.view.ViewTreeObserver vto = sv.getViewTreeObserver();
                if (vto.isAlive()) vto.removeOnPreDrawListener(pdl);
            }
        });
        return box;
    }

    /**
     * 点翻页条中间的“2 / 5”：列出所有页，点哪页直接到哪页（以前要一下一下点“下一页”）。只有两页时直接翻到另一页。
     */
    static void jumpOnMid(final Context c, final Pager pager, final PageScrollView sv) {
        pager.onMidTap(new View.OnClickListener() { @Override public void onClick(View v) {
            final int n = sv.pages(), cur = sv.currentPage();
            if (n <= 1) return;
            if (n == 2 || !(c instanceof android.app.Activity)) { if (sv.goPage(cur < n ? cur + 1 : 1)) sv.firePage(); return; }
            String[] items = new String[n];
            for (int i = 0; i < n; i++) items[i] = "第 " + (i + 1) + " 页";
            new VeraDialog.Builder((android.app.Activity) c).title("跳到第几页").selected(cur - 1).items(items, new VeraDialog.OnPick() {
                @Override public void onPick(int w) { if (sv.goPage(w + 1)) sv.firePage(); }
            }).negative("取消", null).show();
        } });
    }

    /**
     * 老样子的简单页（大标题、中间一个列表、最下面一排“返回 / 刷新…”）在方块风格下换装：
     * 大标题换成方块页头（右边返回方块），最下面那排去掉“返回”、其余按钮等宽；能拖着滚的 ScrollView 换成整页翻 + 翻页条。
     * 经典风格什么都不做。actions 的第一个按钮必须是“返回”。
     */
    static void restyle(android.app.Activity a, LinearLayout page, TextView title, LinearLayout actions, String en) {
        if (!on(a)) { classicHead(a, page, title, actions); return; }
        String zh = String.valueOf(title.getText());
        page.removeView(title);
        headInto(a, page, en, zh, null);
        if (actions != null && actions.getChildCount() > 0) {
            actions.removeViewAt(0);
            for (int i = 0; i < actions.getChildCount(); i++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                lp.leftMargin = i == 0 ? 0 : dp(a, 8);
                actions.getChildAt(i).setLayoutParams(lp);
            }
            if (actions.getChildCount() == 0) page.removeView(actions);
            else { actions.setPadding(0, dp(a, 10), 0, 0); toolbar(a, actions); }
        }
        for (int i = 0; i < page.getChildCount(); i++) {
            View ch = page.getChildAt(i);
            if (ch instanceof android.widget.ScrollView && !(ch instanceof PageScrollView) && ((ViewGroup) ch).getChildCount() == 1) {
                ViewGroup.LayoutParams lp = ch.getLayoutParams();
                View content = ((ViewGroup) ch).getChildAt(0);
                ((ViewGroup) ch).removeView(content);
                page.removeViewAt(i);
                page.addView(paged(a, content), i, lp);
            }
        }
    }

    /**
     * 第十五轮：页面底下那排按钮（同步 / 搜索 / 应用更新……）改成一条扁平工具条：上面一条细线，按钮去掉胶囊框、常规字，
     * 中间用短竖线隔开——像 Kindle 阅读页底下的工具栏。以前一排三四颗粗体胶囊（有的还是黑底），比页面内容还抢眼。
     */
    static void toolbar(Context c, LinearLayout actions) {
        java.util.List<View> items = new java.util.ArrayList<View>();
        for (int i = 0; i < actions.getChildCount(); i++) items.add(actions.getChildAt(i));
        for (View v : items) if (!(v instanceof TextView)) return;   // 不是一排普通按钮的就不动
        actions.removeAllViews();
        actions.setBackground(new Open(hairline(c), 0));
        actions.setPadding(0, dp(c, 4), 0, 0);
        for (int i = 0; i < items.size(); i++) {
            TextView t = (TextView) items.get(i);
            if (i > 0) {
                View sep = vrule(c);
                sep.setTag(TB_SEP);
                LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(hairline(c), dp(c, 24));
                sp.gravity = Gravity.CENTER_VERTICAL;
                actions.addView(sep, sp);
            }
            t.setBackground(null);
            t.setTextColor(Color.BLACK);
            Fonts.apply(t, false);
            t.setTextSize(Ui.textSp(16) * Ui.uiScale(c));
            t.setMinHeight(dp(c, 52));
            t.setMinimumHeight(dp(c, 52));
            t.setGravity(Gravity.CENTER);
            actions.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        // 第二十八轮：按钮后来被隐藏（家庭书库的“返回”“搜索”）时，它旁边的竖线也要跟着收，不然底栏一头挂着一道孤零零的竖线
        fixSeps(actions);
        final LinearLayout bar = actions;
        actions.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() { fixSeps(bar); }
        });
    }

    private static final Object TB_SEP = new Object();

    /** 竖线只在“前面有看得见的按钮、后面这个按钮也看得见”时显示。 */
    static void fixSeps(LinearLayout bar) {
        boolean seen = false;
        for (int i = 0; i < bar.getChildCount(); i++) {
            View v = bar.getChildAt(i);
            if (v.getTag() == TB_SEP) {
                View next = i + 1 < bar.getChildCount() ? bar.getChildAt(i + 1) : null;
                int vis = seen && next != null && next.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE;
                if (v.getVisibility() != vis) v.setVisibility(vis);
            } else if (v.getVisibility() == View.VISIBLE) seen = true;
        }
    }

    /** 经典风格的页头尺寸：所有单独页面一样（返回键 28、标题 24 粗体、下面 2 px 黑线），见 classicHead / Wi-Fi / 蓝牙。 */
    static final int CLASSIC_BACK = 28, CLASSIC_TITLE = 24;

    /**
     * 经典风格下，“大标题 + 底部一排按钮（第一个是返回）”的老页面换成和 Wi-Fi、蓝牙一样的“‹ 标题”顶栏 + 一条线，
     * 底栏里的“返回”拿掉（返回在顶栏左边），剩下的按钮平分一行。以前这些页面标题 30、别的页面 24，返回键有的在上有的在下。
     */
    static void classicHead(final android.app.Activity a, LinearLayout page, TextView title, LinearLayout actions) {
        int at = page.indexOfChild(title);
        if (at < 0) return;
        String zh = String.valueOf(title.getText());
        page.removeView(title);
        LinearLayout hd = new LinearLayout(a);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.addView(Icons.bar(a, Icons.Kind.BACK, CLASSIC_BACK, new View.OnClickListener() { @Override public void onClick(View v) { a.onBackPressed(); } }));
        TextView t = Ui.text(a, zh, CLASSIC_TITLE, true);
        t.setPadding(dp(a, 10), 0, 0, 0);
        hd.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        hd.setPadding(0, dp(a, 4), 0, dp(a, 4));
        page.addView(hd, at);
        View r = Ui.rule(a, 2, android.graphics.Color.BLACK);
        page.addView(r, at + 1);
        View gap = new View(a);
        page.addView(gap, at + 2, new LinearLayout.LayoutParams(1, dp(a, 6)));
        if (actions != null && actions.getChildCount() > 0) {
            actions.removeViewAt(0);
            for (int i = 0; i < actions.getChildCount(); i++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                lp.leftMargin = i == 0 ? 0 : dp(a, 8);
                actions.getChildAt(i).setLayoutParams(lp);
            }
            if (actions.getChildCount() == 0) page.removeView(actions);
            else actions.setPadding(0, dp(a, 8), 0, 0);
        }
    }

    /**
     * 老样子的“‹ 标题”顶栏（+ 下面一条线）在方块风格下换成方块页头；extra 是原来顶栏右边的按钮（可以为 null，会从顶栏里拿出来）。
     * 经典风格什么都不做。
     */
    static void restyleTop(android.app.Activity a, LinearLayout page, View top, View rule, String en, String zh, View extra) {
        if (!on(a)) return;
        if (extra != null && extra.getParent() != null) ((ViewGroup) extra.getParent()).removeView(extra);
        page.removeView(top);
        if (rule != null) page.removeView(rule);
        headInto(a, page, en, zh, extra);
    }

    /** 把几个控件从原来的父布局里拿出来，放进主卡片（线框方格：开放式上下细线；硬块阴影：2.0.88 双线框 + 实黑硬阴影）。 */
    static LinearLayout boxed(Context c, View... views) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        if (hardShadow(c)) {
            l.setBackground(frameDouble(c));
            framePad(l, 14);
        } else {
            l.setBackground(new Open(hairline(c), hairline(c)));
            l.setPadding(0, dp(c, 14), 0, dp(c, 14));
        }
        for (View v : views) { if (v.getParent() != null) ((ViewGroup) v.getParent()).removeView(v); l.addView(v, match()); }
        return l;
    }

    /** 列表里的小标题：方块风格是黑底白字的标题条，经典风格是粗体字。 */
    static TextView sectionTitle(Context c, String s, float classicSp) {
        if (on(c)) {   // 栏目头 + 粗线（以前黑底白字标题条）
            TextView h = sectionText(c, s);
            LinearLayout.LayoutParams lp = match();
            lp.bottomMargin = dp(c, 2);
            h.setLayoutParams(lp);
            h.setTag("grouphead");   // 翻页时不让栏目标题一个人留在页底（“使用统计”第 1 页底只剩“阅读档案”四个字，内容在第 2 页）
            return h;
        }
        TextView h = Ui.text(c, s, Ui.T_SUB, true);   // 经典风格的小节标题统一 18（以前各页传 15 / 16 / 20 / 22）
        h.setTag("grouphead");
        h.setPadding(0, dp(c, 10), 0, dp(c, 4));
        return h;
    }

    /** 列表里两行之间的线：方块风格是黑色细线，经典风格是浅灰线。 */
    static View sep(Context c) { return hair(c); }   // 两种风格都是 1 像素黑细线（以前经典风格是浅灰线）

    /**
     * 盖在别的页面上的单子（切换应用、每个应用的显示效果）：双线框 + 投影，左右上下留 16dp 透明的边，框整个看得见。
     * 返回给 setContentView 用的外层。
     */
    static View sheet(android.app.Activity a, LinearLayout root) { return sheet(a, root, true); }

    /** see-through = 单子以外透明（下面的应用看得见，主题是悬浮窗口时）；否则单子以外白色（不透明的 Activity 下面不画，透明会是黑的）。 */
    static View sheet(android.app.Activity a, LinearLayout root, boolean seeThrough) {
        int ip = dp(a, 14) + stroke(a);
        root.setBackground(frameDouble(a));
        root.setPadding(ip, ip, ip + shade(a), ip + shade(a));
        a.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(seeThrough ? Color.TRANSPARENT : Color.WHITE));
        FrameLayout wrap = new FrameLayout(a);
        int m = dp(a, 16);
        wrap.setPadding(m, m, m, m);
        wrap.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    /** 分组框：黑底标题条（title 为 null 时没有）+ 带投影的外框，里面的行用 {@link #addRow} 加（行之间细线）。 */
    static LinearLayout group(Context c, String title) { return openGroup(c, null, title); }   // 2026-12 重建：分组不再套框
    private static final Object GROUP_HEAD = new Object();

    static void addRow(LinearLayout g, View row) {
        int n = g.getChildCount();
        if (n > 0 && !(n == 1 && g.getChildAt(0).getTag() == GROUP_HEAD)) g.addView(hair(g.getContext()));
        if (g.getBackground() instanceof Open) flush(row);
        g.addView(row, match());
    }

    /** 页面最下面的一排按钮（返回 / 刷新……）：上面一条粗黑线，按钮等宽。 */
    static LinearLayout bottomBar(Context c) {
        LinearLayout b = new LinearLayout(c);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 12));
        return b;
    }

    /**
     * 分页列表（和“文件”页一样）：双线框里一页放整数行，下面翻页条；划一下或点箭头翻页，一次只换一页的行（墨水屏一次刷新）。
     * 行高固定（rowDp），所以每页正好放整行，不会有半行。调用方给行数和每一行的控件，数据变了调 {@link #refresh()}。
     * 没有数据时显示 empty（可以为 null）。
     */
    static final class PagedList extends LinearLayout {
        interface Rows { int count(); View row(int i); }
        private final Rows rows;
        private final int rowH;
        private final LinearLayout list;
        private final Pager pager;
        private View empty;
        private int page, perPage;

        PagedList(Context c, int rowDp, Rows r) {
            super(c);
            rows = r;
            rowH = dp(c, rowDp);
            setOrientation(VERTICAL);
            list = new LinearLayout(c);
            list.setOrientation(VERTICAL);
            list.setBackground(new Open(hairline(c), hairline(c)));   // 分页列表不套双线框：上下各一道细线，行间细线
            PagedBox pbox = new PagedBox(c);
            pbox.setOrientation(VERTICAL);
            pbox.setListener(new PagedBox.Listener() { @Override public void onPage(int dir) { turn(dir); } });
            pbox.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            addView(pbox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            pager = new Pager(c, new Pager.Listener() { @Override public void onPage(int dir) { turn(dir); } });
            addView(pager, gap(c, 8));
            pbox.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int l, int t, int rr, int b, int ol, int ot, int or, int ob) {
                    int np = Math.max(2, (b - t - dp(getContext(), 12) - shade(getContext())) / (rowH + 1));
                    if (np != perPage && b - t > 0) { perPage = np; v.post(new Runnable() { @Override public void run() { render(); } }); }
                }
            });
        }

        void setEmpty(View v) { empty = v; }
        void refresh() { render(); }
        void toFirst() { page = 0; render(); }

        private void turn(int dir) {
            int pages = pages();
            int np = Math.max(0, Math.min(pages - 1, page + dir));
            if (np == page) return;
            swipe(getContext(), dir > 0 ? DIR_UP : DIR_DOWN, KIND_LIST);
            page = np;
            render();
        }

        private int pages() { return perPage <= 0 ? 1 : Math.max(1, (rows.count() + perPage - 1) / perPage); }

        private void render() {
            if (perPage <= 0) return;
            int n = rows.count(), pages = pages();
            if (page >= pages) page = pages - 1;
            list.removeAllViews();
            int from = page * perPage, to = Math.min(n, from + perPage);
            for (int i = from; i < to; i++) {
                if (i > from) list.addView(hair(getContext()));
                list.addView(rows.row(i), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowH));
            }
            if (n == 0 && empty != null) { if (empty.getParent() != null) ((ViewGroup) empty.getParent()).removeView(empty); list.addView(empty, match()); }
            pager.set(page + 1, pages);
            int vis = pages > 1 ? View.VISIBLE : View.INVISIBLE;
            if (pager.getVisibility() != vis) pager.setVisibility(vis);
        }
    }

    /** 列表里常用的一行：左边图标（可以没有）、中间粗体名字和一行说明，右边一个控件（可以没有）。 */
    static LinearLayout listRow(Context c, Icons.Kind icon, String name, String hint, View right) {
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(c, 12), dp(c, 4), dp(c, 10), dp(c, 4));
        if (icon != null) {
            Icons.IconView iv = new Icons.IconView(c, icon);
            LinearLayout.LayoutParams ip = lp(dp(c, 26), dp(c, 26));
            ip.rightMargin = dp(c, 12);
            r.addView(iv, ip);
        }
        LinearLayout mid = new LinearLayout(c);
        mid.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(c, name, 17, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        mid.addView(t);
        if (hint != null && hint.length() > 0) {
            TextView h = Ui.text(c, hint, 12, false);
            h.setSingleLine(false);
            h.setMaxLines(2);
            h.setEllipsize(TextUtils.TruncateAt.END);
            mid.addView(h);
        }
        r.addView(mid, weight(1));
        if (right != null) {
            LinearLayout.LayoutParams rp = right instanceof Icons.IconView ? lp(dp(c, 18), dp(c, 18))   // 图标没有自己的大小，不给定宽会占满一行
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.leftMargin = dp(c, 8);
            r.addView(right, rp);
        }
        return r;
    }

    // ------------------------------------------------------------------ switch（方块开关）

    /**
     * 开关（两种界面风格共用这一种画法，见 {@link Icons.Toggle}）：胶囊形，关 = 细框 + 左边一个黑色圆点，
     * 开 = 实心黑胶囊 + 右边一个白色圆点。和 Kindle 原生 / iOS 的开关一个读法；控件 44dp 高（点按区域），胶囊本身 28dp。
     */
    static void drawPill(Canvas c, Paint p, Context ctx, int w, int h, boolean on) {
        int st = stroke(ctx);
        float ph = dp(ctx, 28), pw = Math.min(w, dp(ctx, 52));
        float l = w - pw, t = (h - ph) / 2f, r = w, b = t + ph, rad = ph / 2f;
        if (hardShadow(ctx)) {
            int il = Math.round(l), it = Math.round(t), ir = Math.round(r), ib = Math.round(b);
            p.setAntiAlias(false);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.BLACK);
            if (on) {
                c.drawRect(il, it, ir, ib, p);
            } else {
                c.drawRect(il, it, ir, it + st, p);
                c.drawRect(il, ib - st, ir, ib, p);
                c.drawRect(il, it, il + st, ib, p);
                c.drawRect(ir - st, it, ir, ib, p);
            }
            int pad = dp(ctx, 4) + st, ks = Math.max(dp(ctx, 10), Math.round(ph) - pad * 2);
            int kl = on ? (ir - pad - ks) : (il + pad);
            int kt = it + (Math.round(ph) - ks) / 2;
            p.setColor(on ? Color.WHITE : Color.BLACK);
            c.drawRect(kl, kt, kl + ks, kt + ks, p);
            return;
        }
        p.setAntiAlias(true);
        p.setColor(Color.BLACK);
        android.graphics.RectF rf = new android.graphics.RectF(l + st / 2f, t + st / 2f, r - st / 2f, b - st / 2f);
        if (on) { p.setStyle(Paint.Style.FILL); c.drawRoundRect(rf, rad, rad, p); }
        else { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(st); c.drawRoundRect(rf, rad, rad, p); }
        float kr = ph / 2f - dp(ctx, 5), cy = (t + b) / 2f, cx = on ? r - ph / 2f : l + ph / 2f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(on ? Color.WHITE : Color.BLACK);
        c.drawCircle(cx, cy, kr, p);
    }

    /** 胶囊开关，见 {@link #drawPill}。点一下切换，只重画它自己。 */
    static final class Switch extends View {
        private boolean on;
        private final Icons.Toggle.Listener l;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Switch(Context c, boolean on, Icons.Toggle.Listener l) {
            super(c);
            this.on = on; this.l = l;
            setClickable(true);
            setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { Switch.this.on = !Switch.this.on; invalidate(); if (Switch.this.l != null) Switch.this.l.onToggle(Switch.this.on); } });
            Blocks.fast(this);
        }
        boolean isOn() { return on; }
        void set(boolean v) { if (v != on) { on = v; invalidate(); } }
        @Override protected void onMeasure(int w, int h) { setMeasuredDimension(dp(getContext(), 60), dp(getContext(), 44)); }
        @Override protected void onDraw(Canvas c) { drawPill(c, p, getContext(), getWidth(), getHeight(), on); }
    }

    // ------------------------------------------------------------------ stepper “‹ 值 ›”

    /** 步进器：两边是方框箭头，中间是框起来的当前值。一次走一格；改了只重画中间那格字。 */
    static final class Stepper extends LinearLayout {
        interface Listener { void onStep(int index); }
        private final String[] labels;
        private int index;
        private final TextView value;
        private Listener listener;
        private boolean wrap, stopEnds;

        Stepper(Context c, String[] labels, int index, Listener l) {
            super(c);
            this.labels = labels;
            this.index = Math.max(0, Math.min(labels.length - 1, index));
            listener = l;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            int h = dp(c, 40);
            // 一整个细框胶囊“‹ │ 值 │ ›”：紧凑宽度 + 单行省略，防止长选项折行撑歪行高
            setBackground(plain(c));
            addView(arrow(c, Icons.Kind.BACK, -1), new LinearLayout.LayoutParams(dp(c, 38), h));
            addView(sepLine(c), new LinearLayout.LayoutParams(hairline(c), dp(c, 20)));
            value = Ui.text(c, labels[this.index], 14, true);
            value.setGravity(Gravity.CENTER);
            value.setSingleLine(true);
            value.setMinHeight(h);
            value.setPadding(dp(c, 6), dp(c, 2), dp(c, 6), dp(c, 2));
            value.setEllipsize(TextUtils.TruncateAt.END);
            value.setTextColor(Color.BLACK);
            value.setClickable(true);
            value.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
                if (Stepper.this.labels.length <= 1) return;
                // 三档以上：点中间的值（或整行）弹出全部选项，一眼看到、一次点中（以前要一下一下往后轮，轮过头还得从头再来）。
                // 两档的还是点一下换另一档；左右箭头照旧一次走一格
                if (Stepper.this.labels.length >= 3 && getContext() instanceof android.app.Activity) { pick((android.app.Activity) getContext()); return; }
                if (wrap || Stepper.this.index + 1 < Stepper.this.labels.length) step(1);
                else {
                    Stepper.this.index = 0;
                    value.setText(L.t(Stepper.this.labels[0]));
                    if (listener != null) listener.onStep(0);
                }
            } });
            Blocks.fast(value);
            LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(dp(c, 120), ViewGroup.LayoutParams.WRAP_CONTENT);
            addView(value, vp);
            addView(sepLine(c), new LinearLayout.LayoutParams(hairline(c), dp(c, 20)));
            addView(arrow(c, Icons.Kind.CHEV_R, 1), new LinearLayout.LayoutParams(dp(c, 38), h));
        }

        /** 只改显示到第 i 档，不通知监听（别处已经把设置改了，或者这次改动被拒绝要退回去时用）。 */
        void show(int i) {
            index = Math.max(0, Math.min(labels.length - 1, i));
            value.setText(L.t(labels[index]));
        }

        /** 走到头以后从另一头接着（选项不分大小时用，比如字体、开关类）。 */
        Stepper wrap() { wrap = true; return this; }

        /** 走到头就停住，不从另一头接着（字号这种有大小顺序的：调到最大时多按一下，字会突然变成最小）。 */
        Stepper stopAtEnds() { stopEnds = true; return this; }

        /** 点中间的值：给“字体”这种选项多的打开一张选择表。 */
        Stepper onValueTap(View.OnClickListener l) { value.setClickable(true); value.setOnClickListener(l); Blocks.fast(value); return this; }

        void setValueWidth(int dpw) { value.getLayoutParams().width = dp(getContext(), dpw); }

        private static View sepLine(Context c) { View v = vrule(c); return v; }

        /** 整行点按（{@link Blocks#rowAction}）：和点中间的值一样。 */
        void tap() { value.performClick(); }

        private View arrow(Context c, Icons.Kind k, final int dir) {
            FrameLayout f = new FrameLayout(c);
            f.addView(new Icons.IconView(c, k), new FrameLayout.LayoutParams(dp(c, 16), dp(c, 16), Gravity.CENTER));
            f.setClickable(true);
            f.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { step(dir); } });
            Blocks.fast(f, true);
            return f;
        }

        private void pick(android.app.Activity act) {
            new VeraDialog.Builder(act).items(labels, new VeraDialog.OnPick() {
                @Override public void onPick(int i) {
                    if (i == index || i < 0 || i >= labels.length) return;
                    index = i;
                    value.setText(L.t(labels[index]));
                    if (listener != null) listener.onStep(index);
                }
            }).selected(index).show();
        }

        void step(int dir) {
            int n = index + dir;
            if (stopEnds && (n < 0 || n >= labels.length)) return;
            // 走到头接着从另一头开始（#218：选项多的时候不用一路点回去）
            n = (n + labels.length) % labels.length;
            if (n < 0 || n >= labels.length || n == index) return;
            index = n;
            value.setText(L.t(labels[index]));
            if (listener != null) listener.onStep(index);
        }

        void set(int i) {
            i = Math.max(0, Math.min(labels.length - 1, i));
            if (i == index) return;
            index = i;
            value.setText(L.t(labels[index]));
        }

        int index() { return index; }
    }

    // ------------------------------------------------------------------ block bar（方块级别条）

    /**
     * 一排方块表示级别（亮度之类）：点哪一格就是哪一级，抬手时生效；最左边一格之前点一下 = 0。
     * 手指拖动时不跟着画（墨水屏上会一路刷），只在抬手时画一次。右边显示百分比。
     */
    static final class BlockBar extends View {
        interface Listener { void onCommit(int level); }
        private final Paint p = new Paint();
        private int blocks = 10, level, max = 10;
        private Listener listener;
        /** 0 = 无文字，1 = 百分比（"50%"），2 = 数值档位（"12"，与 Kindle 原厂亮度/暖光一致） */
        private int labelMode = 1;

        BlockBar(Context c, int blocks) {
            super(c);
            this.blocks = Math.max(2, blocks);
            max = this.blocks;
            p.setAntiAlias(false);
            p.setTextSize(dp(c, 12));
            p.setTypeface(Fonts.typeface(c));
        }

        void setListener(Listener l) { listener = l; setClickable(l != null); }
        /** 真实值的范围（亮度 0..24 之类）；格子数不变，按比例换算。 */
        void setMax(int m) { max = Math.max(1, m); invalidate(); }
        void setValue(int v) { int nv = Math.max(0, Math.min(max, v)); if (nv != level) { level = nv; invalidate(); } }
        int value() { return level; }
        void noPercent() { labelMode = 0; }
        void showValue() { labelMode = 2; p.setTextSize(dp(getContext(), 14)); invalidate(); }

        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), dp(getContext(), 30));   // 略矮一点（以前 34dp），一排 24 格不那么像一堵墙
        }

        private int labelW() {
            if (labelMode == 0) return 0;
            return dp(getContext(), labelMode == 2 ? 36 : 48);   // 含和轨道之间的 8dp 空隙
        }

        @Override protected void onDraw(Canvas c) {
            // 2026-12 重建：线框方格用圆角轨道 + 黑色填充；硬块阴影用直角纯黑轨道 + 实心填充（零抗锯齿残影）
            int w = getWidth() - labelW(), h = getHeight();
            int th = dp(getContext(), 14), st = stroke(getContext());
            float top = (h - th) / 2f, rad = th / 2f;
            int filled = Math.round(level * blocks / (float) max);
            float fx = w * filled / (float) blocks;
            if (hardShadow(getContext())) {
                int it = Math.round(top), ib = it + th, ifx = Math.round(fx);
                p.setAntiAlias(false);
                p.setColor(Color.BLACK);
                p.setStyle(Paint.Style.FILL);
                if (ifx > 0) c.drawRect(0, it, Math.min(w, Math.max(st * 2, ifx)), ib, p);
                c.drawRect(0, it, w, it + st, p);
                c.drawRect(0, ib - st, w, ib, p);
                c.drawRect(0, it, st, ib, p);
                c.drawRect(w - st, it, w, ib, p);
            } else {
                p.setAntiAlias(true);
                p.setColor(Color.BLACK);
                if (fx > 0) { p.setStyle(Paint.Style.FILL); c.drawRoundRect(new android.graphics.RectF(0, top, Math.max(th, fx), top + th), rad, rad, p); }
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(st);
                c.drawRoundRect(new android.graphics.RectF(st / 2f, top + st / 2f, w - st / 2f, top + th - st / 2f), rad, rad, p);
                p.setAntiAlias(false);
            }
            if (labelMode != 0) {
                p.setStyle(Paint.Style.FILL);
                String s = labelMode == 2 ? String.valueOf(level) : ((level * 100 / max) + "%");
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText(s, getWidth(), h / 2f + p.getTextSize() / 2.8f, p);
            }
        }

        private float downX;
        private boolean dragged;
        private int startLevel;

        private int xToCell(float x, int w) {
            if (x <= 0) return 0;
            if (x >= w) return blocks - 1;
            return Math.min(blocks - 1, (int) (x * blocks / Math.max(1, w)));
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (listener == null) return false;
            int w = getWidth() - labelW();
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                getParent().requestDisallowInterceptTouchEvent(true);
                Perf.touch(e);
                downX = e.getX();
                dragged = false;
                startLevel = level;
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE) {
                if (Math.abs(e.getX() - downX) > dp(getContext(), 6)) dragged = true;
                if (dragged) {
                    int nb = e.getX() <= dp(getContext(), 4) ? 0 : xToCell(e.getX(), w) + 1;
                    int nv = Math.max(0, Math.min(max, Math.round(nb * max / (float) blocks)));
                    if (nv != level) { level = nv; invalidate(); }
                }
                return true;
            }
            if (act == MotionEvent.ACTION_UP || (act == MotionEvent.ACTION_CANCEL && dragged)) {
                int slop = dp(getContext(), 24);
                if (act == MotionEvent.ACTION_UP && (e.getY() < -slop || e.getY() > getHeight() + slop)) {
                    if (level != startLevel) { level = startLevel; invalidate(); }
                    return true;
                }
                int nv;
                if (dragged) {
                    int nb = e.getX() <= dp(getContext(), 4) ? 0 : xToCell(e.getX(), w) + 1;
                    nv = Math.round(nb * max / (float) blocks);
                } else {
                    int cell = xToCell(e.getX(), w);
                    // 静止点击：点在当前最后一格亮着的格子上时退一格（方便点回 0）
                    int filled = Math.round(startLevel * blocks / (float) max);
                    int nb = (cell + 1 == filled) ? cell : cell + 1;
                    nv = Math.round(nb * max / (float) blocks);
                }
                nv = Math.max(0, Math.min(max, nv));
                level = nv;
                invalidate();
                if (nv != startLevel || act == MotionEvent.ACTION_UP) listener.onCommit(level);
                return true;
            }
            return true;
        }
    }

    /** 阅读进度：一道 1 像素细轨道，读过的部分是一条 4dp 的黑条（不画框）。 */
    static final class Progress extends View {
        private final Paint p = new Paint();
        private int pct;
        Progress(Context c, int pct) { super(c); this.pct = Math.max(0, Math.min(100, pct)); p.setColor(Color.BLACK); }
        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight(), hl = hairline(getContext()), bar = dp(getContext(), 4);
            int mid = h / 2;
            c.drawRect(0, mid - hl / 2f, w, mid - hl / 2f + hl, p);
            if (pct > 0) c.drawRect(0, mid - bar / 2, Math.max(bar, w * pct / 100), mid - bar / 2 + bar, p);
        }
    }

    // ------------------------------------------------------------------ segmented tabs

    /** 连在一起的几格，选中的那格黑底白字（文件页的“最近 / 书籍 / 图片 / 笔记”、刷新档位）。 */
    /** 圆角框里放方形内容（封面、缩略图）：内容按圆角裁掉，边框画在最上面。 */
    static final class RoundBox extends android.widget.FrameLayout {
        RoundBox(Context c) { super(c); int st = hairline(c); setBackground(new Frame(c, st, false)); setPadding(st, st, st, st); }   // 封面 / 缩略图：1 像素细框
        @Override protected void dispatchDraw(Canvas c) {
            Frame f = (Frame) getBackground();
            c.save(); f.clipInside(c, getWidth(), getHeight());
            super.dispatchDraw(c);
            c.restore();
            f.strokeOver(c, getWidth(), getHeight());
        }
    }

    /** 分段条里选中的那格：线框方格为内缩 3dp 黑色圆角块；硬块阴影为内缩纯黑直角块（零抗锯齿）。 */
    static final class Knob extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Context ctx;
        private final int in;
        Knob(Context c) {
            ctx = c.getApplicationContext() != null ? c.getApplicationContext() : c;
            in = dp(c, 3);
            p.setColor(Color.BLACK);
        }
        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            if (hardShadow(ctx)) {
                p.setAntiAlias(false);
                c.drawRect(b.left + in, b.top + in, b.right - in, b.bottom - in, p);
                return;
            }
            p.setAntiAlias(true);
            float r = (b.height() - 2f * in) / 2f;   // 胶囊形，和外框一样
            c.drawRoundRect(new android.graphics.RectF(b.left + in, b.top + in, b.right - in, b.bottom - in), r, r, p);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    static final class SegBar extends LinearLayout {
        interface Listener { void onPick(int i); }
        private final TextView[] cells;
        private int selected = -1;
        private final Listener listener;

        SegBar(Context c, String[] labels, int sel, final Listener l) {
            super(c);
            listener = l;
            setOrientation(HORIZONTAL);
            setBackground(new Frame(c, hairline(c), false).pill(c));   // 外框细线胶囊，里面的黑胶囊表示选中
            int pad = hairline(c);
            setPadding(pad, pad, pad, pad);
            cells = new TextView[labels.length];
            int maxLen = 0;
            for (String lb : labels) if (lb != null && lb.length() > maxLen) maxLen = lb.length();
            float textSp = (labels.length >= 5 || (labels.length >= 4 && maxLen >= 4)) ? 13 : (labels.length >= 4 ? 14 : 15);
            int barH = dp(c, 40);
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                TextView t = Ui.text(c, labels[i], textSp, true);
                t.setGravity(Gravity.CENTER);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                t.setPadding(dp(c, 4), dp(c, 2), dp(c, 4), dp(c, 2));
                t.setClickable(true);
                t.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { if (idx != selected) { select(idx); if (l != null) l.onPick(idx); } } });
                Blocks.fast(t);
                cells[i] = t;
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, barH, 1);
                addView(t, p);   // 格子之间不再画竖线：选中的那格是一块内缩的黑色圆角，其余是白底黑字
            }
            selected = Integer.MIN_VALUE;   // 一排都不选（sel=-1）时也要走一遍 select，把字重设成常规
            select(sel);
        }

        void select(int i) {
            if (i == selected) return;
            selected = i;
            for (int k = 0; k < cells.length; k++) {
                boolean on = k == i;
                if (tabs) {   // 文字标签：选中的粗体 + 字下面一道短黑线
                    cells[k].setBackground(on ? new Underline(getContext()) : null);
                    cells[k].setTextColor(Color.BLACK);
                } else {
                    cells[k].setBackground(on ? new Knob(getContext()) : null);
                    cells[k].setTextColor(on ? Color.WHITE : Color.BLACK);
                }
                Fonts.apply(cells[k], on);   // 选中的粗体，其余常规：一排字不再一样黑
            }
        }

        /**
         * 第九轮：改成 Kindle 书库那样的一排文字标签（左对齐、不等宽），当前的粗体 + 下面一道黑线，整排下面一条细线。
         * 页面导航（文件页的“最近 / 书籍 / 图片 / 笔记”）用；设置里的选项仍是胶囊分段条。
         */
        /**
         * 设置页选项胶囊：保留清晰的细黑线胶囊外框与内缩纯黑选中块，避免无框时选项文字漂浮、边界不清。
         */
        SegBar chips() {
            return this;
        }

        private boolean tabs;
        SegBar tabs() {
            tabs = true;
            Context c = getContext();
            setBackground(new Open(0, hairline(c)));
            setPadding(0, 0, 0, 0);
            for (TextView t : cells) {
                t.setTextSize(Ui.textSp(17) * Ui.uiScale(c));
                t.setPadding(0, dp(c, 10), 0, dp(c, 12));
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                p.rightMargin = dp(c, 28);
                t.setLayoutParams(p);
            }
            int s = selected; selected = -1; select(s);
            return this;
        }

        /** 标签下面的短黑线（字宽，3dp 高，贴着底边）。 */
        static final class Underline extends android.graphics.drawable.Drawable {
            private final Paint p = new Paint();
            private final int h;
            Underline(Context c) { h = dp(c, 3); p.setColor(Color.BLACK); }
            @Override public void draw(Canvas c) { android.graphics.Rect b = getBounds(); c.drawRect(b.left, b.bottom - h, b.right, b.bottom, p); }
            @Override public void setAlpha(int a) { }
            @Override public void setColorFilter(android.graphics.ColorFilter f) { }
            @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        }

        @Override protected void dispatchDraw(Canvas c) {
            if (getBackground() instanceof Frame) {
                Frame f = (Frame) getBackground();
                c.save(); f.clipInside(c, getWidth(), getHeight());
                super.dispatchDraw(c);
                c.restore();
                f.strokeOver(c, getWidth(), getHeight());
            } else super.dispatchDraw(c);
        }

        int selected() { return selected; }
        int count() { return cells.length; }

        /** 两档的分段条：换到另一档（整行点按用）。 */
        void flip() {
            if (cells.length != 2) return;
            int n = selected == 0 ? 1 : 0;
            select(n);
            if (listener != null) listener.onPick(n);
        }
    }

    // ------------------------------------------------------------------ pager “‹ 1/4 ›”

    /** 翻页条：左右两个方框箭头，中间“第几页 / 共几页”（当前页码黑底）。 */
    static final class Pager extends LinearLayout {
        interface Listener { void onPage(int dir); }
        private final TextView cur, total;

        Pager(Context c, final Listener l) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            // 不再套整条外框、页码也不再是黑底反白：两头是文字按钮，中间“2 / 5”（当前页粗体）。像 Kindle 书库底部的页码
            setBackground(new TopRule(hairline(c)));
            setPadding(0, 0, shade(c), shade(c));
            int h = dp(c, 48);
            addView(pageBtn(c, "‹ 上一页", -1, l), new LinearLayout.LayoutParams(dp(c, 116), h));
            addView(new View(c), new LinearLayout.LayoutParams(0, h));
            LinearLayout mid = new LinearLayout(c);
            mid.setGravity(Gravity.CENTER);
            cur = Ui.text(c, "1", 15, true);
            mid.addView(cur);
            total = Ui.text(c, " / 1", 15, false);
            mid.addView(total);
            addView(mid, new LinearLayout.LayoutParams(0, h, 1));
            addView(new View(c), new LinearLayout.LayoutParams(0, h));
            addView(pageBtn(c, "下一页 ›", 1, l), new LinearLayout.LayoutParams(dp(c, 116), h));
        }

        private View pageBtn(Context c, String label, final int dir, final Listener l) {
            TextView t = Ui.text(c, label, 15, true);
            t.setGravity(Gravity.CENTER);
            t.setTextColor(Color.BLACK);
            t.setClickable(true);
            t.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { if (l != null) l.onPage(dir); } });
            Blocks.fast(t);
            return t;
        }

        /** 点中间的页码（目录：输入第几条）。 */
        void onMidTap(OnClickListener l) { View mid = getChildAt(2); mid.setClickable(true); mid.setOnClickListener(l); }

        void set(int page1, int pages) {
            String a = String.valueOf(page1), b = " / " + pages;
            a = L.t(a); if (!a.contentEquals(cur.getText())) cur.setText(a);
            b = L.t(b); if (!b.contentEquals(total.getText())) total.setText(b);
            // 第一页的“上一页”、最后一页的“下一页”变灰、点了没反应（以前末页“下一页”和别的页一样黑，看着还能翻）
            edge(getChildAt(0), page1 > 1);
            edge(getChildAt(4), page1 < pages);
        }

        /** 中间显示一段文字（日历：“本月”“2 月前”），两头按钮按 prev / next 决定能不能点。 */
        void label(String text, boolean prev, boolean next) {
            text = L.t(text); if (!text.contentEquals(cur.getText())) cur.setText(text);
            if (total.length() > 0) total.setText("");
            edge(getChildAt(0), prev);
            edge(getChildAt(4), next);
        }

        private static void edge(View v, boolean on) {
            if (!(v instanceof TextView)) return;
            TextView t = (TextView) v;
            int col = on ? Color.BLACK : Color.TRANSPARENT;   // 到头了直接不显示（不用灰字）
            if (t.getCurrentTextColor() != col) t.setTextColor(col);
            if (t.isEnabled() != on) t.setEnabled(on);
        }
    }

    // ------------------------------------------------------------------ bottom navigation

    /** 底部四个标签：图标 + 名字，当前的那个上面压一条粗黑线、名字加粗。 */
    /**
     * 底部导航（第八轮）：上面一条 1 像素细线，四格图标 + 名字。
     * 当前那格：图标下面的名字加粗，名字下面一道短黑线（16dp × 2dp）；其余常规。整条 64dp 高，手指好点。
     */
    static final class Nav extends LinearLayout {
        interface Listener { void onTab(int i); }
        private final View[] marks;
        private final TextView[] names;
        private final View[] cells;
        private int active = -1;

        Nav(final Context c, String[] labels, Icons.Kind[] kinds, final Listener l) {
            super(c);
            setOrientation(VERTICAL);
            setBackgroundColor(Color.WHITE);
            addView(Ui.rule(c, hairline(c), Color.BLACK));
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(HORIZONTAL);
            marks = new View[labels.length];
            names = new TextView[labels.length];
            cells = new View[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                LinearLayout cell = new LinearLayout(c);
                cell.setOrientation(VERTICAL);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setPadding(0, dp(c, 9), 0, dp(c, 6));
                cell.addView(new Icons.IconView(c, kinds[i]), lp(dp(c, 24), dp(c, 24)));
                TextView t = Ui.text(c, labels[i], 13, false);
                t.setGravity(Gravity.CENTER);
                t.setPadding(0, dp(c, 3), 0, dp(c, 4));
                names[i] = t;
                cell.addView(t, match());
                View m = new View(c);
                marks[i] = m;
                cell.addView(m, lp(dp(c, 16), dp(c, 2)));
                cell.setClickable(true);
                cell.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { if (l != null) l.onTab(idx); } });
                Blocks.fast(cell);
                cells[i] = cell;
                row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            addView(row);
        }

        /** #361：底栏可以只放几项（隐藏的标签不占位置，其余平分）。 */
        void setTabVisible(int i, boolean on) {
            if (i >= 0 && i < cells.length) cells[i].setVisibility(on ? View.VISIBLE : View.GONE);
        }

        void setActive(int i) {
            if (i == active) return;
            active = i;
            for (int k = 0; k < marks.length; k++) {
                marks[k].setBackgroundColor(k == i ? Color.BLACK : Color.WHITE);
                Fonts.apply(names[k], k == i);
            }
        }
    }

    /** 只在右边画一条竖线（左侧导航和内容之间）。 */
    static final class RightRule extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint();
        private final int w;
        RightRule(int w) { this.w = w; p.setColor(Color.BLACK); }
        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            c.drawColor(Color.WHITE);
            c.drawRect(b.right - w, b.top, b.right, b.bottom, p);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }
}
