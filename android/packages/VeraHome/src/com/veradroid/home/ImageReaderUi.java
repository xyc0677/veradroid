package com.veradroid.home;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** 图片模式的界面（批 D2）：设置单（版面、裁边、缩放、对比度、方向……）、缩略图网格、手动裁边、页码跳转。 */
final class ImageReaderUi {
    private ImageReaderUi() { }

    static final String[] LAYOUTS = { "自动", "整页", "上下半页", "左右两栏", "适宽（往下分屏）" };
    static final String[] CROPS = { "不裁", "每页自动", "全书统一", "手动" };
    static final String[] LEVELS = { "关", "弱", "中", "强" };
    static final float[] ZOOMS = { 1f, 1.5f, 2f, 3f };
    static final String[] ZOOM_L = { "适配", "1.5 倍", "2 倍", "3 倍" };

    /** 图片设置单（工具栏的“Aa” / 方块风格“图片”格子）。 */
    static void options(final Activity a, final ImageReader r) {
        final ImagePager.Settings s = r.st;
        final List<String> items = new ArrayList<String>();
        final List<Runnable> acts = new ArrayList<Runnable>();
        items.add(L.t("页面浏览（缩略图）")); acts.add(new Runnable() { @Override public void run() { grid(a, r); } });
        items.add(L.t("跳到页码…")); acts.add(new Runnable() { @Override public void run() { gotoPage(a, r); } });
        items.add(L.f("版面：{0}", L.t(LAYOUTS[s.layout]))); acts.add(new Runnable() { @Override public void run() {
            pick(a, "版面", LAYOUTS, s.layout, "横屏时“自动”按宽度放大；扫描论文、双栏 PDF 用“左右两栏”，一页分几屏依次翻", new Pick() {
                @Override public void on(int i) { s.layout = i; r.saveSettings(); r.refresh(false); }
            });
        } });
        items.add(L.f("裁白边：{0}", L.t(CROPS[s.crop]))); acts.add(new Runnable() { @Override public void run() {
            pick(a, "裁白边", CROPS, s.crop, "“全书统一”抽 10 页量出一个框（单双页分开），翻页时文字不跳；“手动”自己拖四条边", new Pick() {
                @Override public void on(int i) {
                    if (i == ImagePager.CROP_MANUAL) { cropEditor(a, r); return; }
                    s.crop = i; r.saveSettings(); r.cropChanged();
                }
            });
        } });
        items.add(L.f("墨水屏增强：{0}", einkSummary(r))); acts.add(new Runnable() { @Override public void run() {
            einkMenu(a, r);
        } });
        items.add(L.f("缩放：{0}", L.t(zoomLabel(s.zoom)))); acts.add(new Runnable() { @Override public void run() {
            pick(a, "缩放", ZOOM_L, zoomIndex(s.zoom), "放大后点按一屏一屏跳（不连续滚动）；也可以两指捏合缩放、按住拖动挪位置", new Pick() {
                @Override public void on(int i) { r.setZoom(ZOOMS[i], 0.5f, 0f); }
            });
        } });
        items.add(L.f("对比度：{0}", L.t(LEVELS[s.contrast]))); acts.add(new Runnable() { @Override public void run() {
            pick(a, "对比度", LEVELS, s.contrast, "纸更白、字更黑：扫描件发灰时调高", new Pick() {
                @Override public void on(int i) { s.contrast = i; r.saveSettings(); r.refresh(true); }
            });
        } });
        items.add(L.f("加深：{0}", L.t(LEVELS[s.darken]))); acts.add(new Runnable() { @Override public void run() {
            pick(a, "加深", LEVELS, s.darken, "压暗中间调（伽马）：漫画网点、细线太淡时调高", new Pick() {
                @Override public void on(int i) { s.darken = i; r.saveSettings(); r.refresh(true); }
            });
        } });
        items.add(L.t(s.rtl ? "阅读方向：右开（从右往左）" : "阅读方向：左开（从左往右）")); acts.add(new Runnable() { @Override public void run() {
            s.rtl = !s.rtl; r.saveSettings(); r.refresh(false);
            VeraToast.show(a, s.rtl ? "右开：点左边下一页，宽图先看右半" : "左开：点右边下一页");
        } });
        if (r.isComic()) {
            items.add(L.t(s.splitWide ? "宽图切成两半：开" : "宽图切成两半：关")); acts.add(new Runnable() { @Override public void run() {
                s.splitWide = !s.splitWide; r.saveSettings(); r.refresh(false);
            } });
        }
        items.add(L.t(r.dblTap ? "双击缩放：开" : "双击缩放：关")); acts.add(new Runnable() { @Override public void run() {
            r.dblTap = !r.dblTap;
            r.prefs().edit().putBoolean("img.dbltap", r.dblTap).apply();
            VeraToast.show(a, r.dblTap ? "双击放大 / 还原；单击翻页会晚约 0.3 秒" : "已关闭双击缩放");
        } });
        new VeraDialog.Builder(a).title(r.isComic() ? "漫画" : "PDF").items(items.toArray(new String[0]), new VeraDialog.OnPick() {
            @Override public void onPick(int which) { acts.get(which).run(); }
        }).negative("关闭", null).show();
    }

    interface Pick { void on(int i); }

    private static void pick(Activity a, String title, String[] names, int sel, String note, final Pick p) {
        new VeraDialog.Builder(a).title(title).message(note).items(names, new VeraDialog.OnPick() {
            @Override public void onPick(int which) { p.on(which); }
        }).selected(sel).negative("取消", null).show();
    }

    static String zoomLabel(float z) { return ZOOM_L[zoomIndex(z)]; }
    static int zoomIndex(float z) {
        int best = 0;
        for (int i = 1; i < ZOOMS.length; i++) if (Math.abs(ZOOMS[i] - z) < Math.abs(ZOOMS[best] - z)) best = i;
        return best;
    }

    // ------------------------------------------------------------------ 墨水屏硬件 LUT 增强

    private static String einkSummary(ImageReader r) {
        if (r.eink.isFollowGlobal()) return L.t("跟随全局");
        int gs = r.einkSession.baseSmooth(), gd = r.einkSession.baseDarken(), gb = r.einkSession.baseBleach();
        int hit = r.eink.matchedPreset(gs, gd, gb);
        if (hit >= 0) return L.t(EinkPresets.ALL[hit].label);
        int d = r.eink.effectiveDarken(gd), b = r.eink.effectiveBleach(gb);
        return L.f("加黑{0} · 漂白{1}", L.t(ImageReaderEink.LEVELS[d]), L.t(ImageReaderEink.LEVELS[b]));
    }

    /** 扫描版 PDF / 漫画的 E-Ink 画面增强子菜单：一键场景预设 + 独立文字加黑 / 背景漂白（底层 LUT 实时生效，不重渲染页面）。 */
    static void einkMenu(final Activity a, final ImageReader r) {
        final int gs = r.einkSession.baseSmooth();
        final int gd = r.einkSession.baseDarken();
        final int gb = r.einkSession.baseBleach();
        final int hit = r.eink.matchedPreset(gs, gd, gb);
        final int curDarken = r.eink.effectiveDarken(gd);
        final int curBleach = r.eink.effectiveBleach(gb);
        final List<String> items = new ArrayList<String>();
        final List<Runnable> acts = new ArrayList<Runnable>();
        // 第一项始终是“跟随全局”，写明全局现在是哪种效果；正在跟随时标“（当前）”，不再只在改过之后才出现
        final boolean follow = r.eink.isFollowGlobal();
        int gHit = EinkPresets.match(gs, gd, gb);
        String gSum = gHit >= 0 ? L.t(EinkPresets.ALL[gHit].label)
            : L.f("加黑{0} · 漂白{1}", L.t(ImageReaderEink.LEVELS[Math.max(0, Math.min(3, gd))]),
                L.t(ImageReaderEink.LEVELS[Math.max(0, Math.min(3, gb))]));
        String followLab = L.f("跟随全局：{0}", gSum);
        items.add(follow ? L.f("{0}（当前）", followLab) : followLab);
        acts.add(new Runnable() { @Override public void run() {
            if (!r.eink.isFollowGlobal()) r.resetEink();
            VeraToast.show(a, "已恢复跟随全局墨水屏设置");
        } });
        for (int i = 0; i < EinkPresets.ALL.length; i++) {
            final int idx = i;
            final EinkPresets.Preset p = EinkPresets.ALL[i];
            String lab = L.t(p.label);
            items.add(idx == hit ? L.f("{0}（当前）", lab) : lab);
            acts.add(new Runnable() { @Override public void run() {
                r.applyEinkPreset(idx);
                VeraToast.show(a, L.f("已应用：{0}", L.t(p.label)));
            } });
        }
        items.add(L.f("文字加黑：{0}", L.t(ImageReaderEink.LEVELS[curDarken])));
        acts.add(new Runnable() { @Override public void run() {
            pick(a, "文字加黑", ImageReaderEink.LEVELS, curDarken, "把发淡的灰字和细笔画压深，翻页不变慢", new Pick() {
                @Override public void on(int i) {
                    r.setEinkDarken(i);
                    VeraToast.show(a, L.f("已生效：文字加黑 › {0}", L.t(ImageReaderEink.LEVELS[i])));
                }
            });
        } });
        items.add(L.f("背景漂白：{0}", L.t(ImageReaderEink.LEVELS[curBleach])));
        acts.add(new Runnable() { @Override public void run() {
            pick(a, "背景漂白", ImageReaderEink.LEVELS, curBleach, "把扫描件的灰底、泛黄纸色变白，深色字不受影响", new Pick() {
                @Override public void on(int i) {
                    r.setEinkBleach(i);
                    VeraToast.show(a, L.f("已生效：背景漂白 › {0}", L.t(ImageReaderEink.LEVELS[i])));
                }
            });
        } });
        new VeraDialog.Builder(a).title("墨水屏增强")
            .message("让扫描件的字更黑、底色更白。只对这本书生效，下次打开这本书还在；离开阅读器后恢复全局设置")
            .items(items.toArray(new String[0]), new VeraDialog.OnPick() {
                @Override public void onPick(int which) { acts.get(which).run(); }
            }).negative("关闭", null).show();
    }

    // ------------------------------------------------------------------ 页码

    static void gotoPage(final Activity a, final ImageReader r) {
        final int n = r.count();
        if (n <= 0) return;
        final EditText in = Ui.editText(a);
        in.setInputType(InputType.TYPE_CLASS_NUMBER);
        in.setHint(L.f("1 – {0}", n));
        new VeraDialog.Builder(a).title("跳到页码").message(L.f("现在第 {0} 页，共 {1} 页", r.page() + 1, n)).view(in)
            .positive("跳转", new Runnable() { @Override public void run() {
                try {
                    int p = Integer.parseInt(in.getText().toString().trim());
                    r.host.jump(Math.max(1, Math.min(n, p)) - 1);
                } catch (NumberFormatException e) { VeraToast.show(a, "请输入页码数字"); }
            } }).negative("取消", null).show();
    }

    // ------------------------------------------------------------------ 缩略图网格

    /** 整屏的缩略图网格：一屏 3×3（横屏 4×2），上一屏 / 下一屏按钮翻（不滚动），点一张跳过去。 */
    static void grid(final Activity a, final ImageReader r) {
        final int n = r.count();
        if (n <= 0) return;
        final Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = d.getWindow();
        if (w != null) { w.setBackgroundDrawable(new ColorDrawable(Color.WHITE)); w.setWindowAnimations(0); }
        android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
        final int[] dims = ImagePager.gridDims(dm.widthPixels, dm.heightPixels);
        final int per = dims[0] * dims[1];
        final int[] screen = { ImagePager.gridScreen(Math.max(0, r.page()), per) };
        final int[] tok = { 0 };
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setPadding(Ui.dp(a, 12), Ui.dp(a, 24), Ui.dp(a, 12), Ui.dp(a, 8));
        final TextView head = Ui.text(a, "", 17, true);
        head.setGravity(Gravity.CENTER);
        head.setPadding(0, 0, 0, Ui.dp(a, 8));
        root.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final LinearLayout gridBox = new LinearLayout(a);
        gridBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(gridBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout nav = new LinearLayout(a);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER);
        final Runnable[] paint = new Runnable[1];
        nav.addView(Ui.button(a, "上一屏", 16, false, new View.OnClickListener() { @Override public void onClick(View v) {
            if (screen[0] > 0) { screen[0]--; paint[0].run(); }
        } }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        nav.addView(Ui.button(a, "关闭", 16, false, new View.OnClickListener() { @Override public void onClick(View v) { d.dismiss(); } }),
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        nav.addView(Ui.button(a, "下一屏", 16, false, new View.OnClickListener() { @Override public void onClick(View v) {
            if ((screen[0] + 1) * per < n) { screen[0]++; paint[0].run(); }
        } }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(nav, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final int cellW = (dm.widthPixels - Ui.dp(a, 24)) / dims[0];
        final int cellH = (dm.heightPixels - Ui.dp(a, 140)) / dims[1];
        paint[0] = new Runnable() {
            @Override public void run() {
                final int t = ++tok[0];
                gridBox.removeAllViews();
                int first = screen[0] * per, last = Math.min(n, first + per);
                head.setText(L.f("第 {0}–{1} 页 / 共 {2} 页", first + 1, last, n));
                final List<ImageView> cells = new ArrayList<ImageView>();
                for (int row = 0; row < dims[1]; row++) {
                    LinearLayout line = new LinearLayout(a);
                    line.setOrientation(LinearLayout.HORIZONTAL);
                    for (int c = 0; c < dims[0]; c++) {
                        final int p = first + row * dims[0] + c;
                        LinearLayout cell = new LinearLayout(a);
                        cell.setOrientation(LinearLayout.VERTICAL);
                        cell.setGravity(Gravity.CENTER_HORIZONTAL);
                        cell.setPadding(Ui.dp(a, 6), Ui.dp(a, 6), Ui.dp(a, 6), Ui.dp(a, 2));
                        if (p < last) {
                            ImageView iv = new ImageView(a);
                            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                            iv.setBackground(Ui.frame(a, false));
                            iv.setPadding(Ui.dp(a, 6), Ui.dp(a, 6), Ui.dp(a, 6), Ui.dp(a, 6));   // 缩略图别压到圆角框上
                            cell.addView(iv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
                            TextView num = Ui.text(a, String.valueOf(p + 1), 13, p == r.page());
                            num.setGravity(Gravity.CENTER);
                            cell.addView(num);
                            cells.add(iv);
                            cell.setClickable(true);
                            cell.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                                d.dismiss();
                                if (p != r.page()) r.host.jump(p);
                            } });
                        }
                        line.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
                    }
                    gridBox.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
                }
                // 缩略图在 PDF 线程上一张张画（不和翻页抢：关掉网格后排着的不再画）
                for (int i = 0; i < cells.size(); i++) {
                    final int p = first + i;
                    final ImageView iv = cells.get(i);
                    r.worker.execute(new Runnable() { @Override public void run() {
                        if (t != tok[0]) return;   // 关掉网格时 tok 加一（paint 在 show 之前跑，不能看 isShowing）
                        final Bitmap b = r.thumb(p, cellW - Ui.dp(a, 16), cellH - Ui.dp(a, 30));
                        if (b == null) return;
                        r.ui.post(new Runnable() { @Override public void run() {
                            if (t == tok[0] && !b.isRecycled()) iv.setImageBitmap(b);
                        } });
                    } });
                }
            }
        };
        d.setContentView(root);
        d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface di) { tok[0]++; }
        });
        paint[0].run();
        d.show();
    }

    // ------------------------------------------------------------------ 手动裁边

    /** 手动裁边：当前页的小图上一个框，拖四条边（拖最近的那条）；“用自动结果”先按内容框摆好。 */
    static void cropEditor(final Activity a, final ImageReader r) {
        final ImagePager.Settings s = r.st;
        final float[] box = (s.crop == ImagePager.CROP_MANUAL ? s.manual : ImagePager.FULL).clone();
        final CropView cv = new CropView(a, box);
        android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
        final int tw = (int) (dm.widthPixels * 0.7f), th = (int) (dm.heightPixels * 0.55f);
        cv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, th));
        final int p = Math.max(0, r.page());
        r.worker.execute(new Runnable() { @Override public void run() {
            final Bitmap b = r.thumb(p, tw, th);
            float[] auto = null;
            try { auto = r.detect(p, r.src.size(p)); } catch (Throwable ignored) { }
            final float[] au = auto;
            r.ui.post(new Runnable() { @Override public void run() { cv.setPage(b); cv.auto = au; } });
        } });
        LinearLayout box2 = new LinearLayout(a);
        box2.setOrientation(LinearLayout.VERTICAL);
        box2.addView(cv);
        LinearLayout row = new LinearLayout(a);
        row.addView(Ui.button(a, "用自动结果", 15, false, new View.OnClickListener() { @Override public void onClick(View v) {
            if (cv.auto != null) { System.arraycopy(cv.auto, 0, cv.box, 0, 4); cv.invalidate(); }
        } }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(Ui.button(a, "整页", 15, false, new View.OnClickListener() { @Override public void onClick(View v) {
            System.arraycopy(ImagePager.FULL, 0, cv.box, 0, 4); cv.invalidate();
        } }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box2.addView(row);
        new VeraDialog.Builder(a).title("手动裁边").message("拖动框的四条边；全书每页都按这个框裁").view(box2)
            .positive("确定", new Runnable() { @Override public void run() {
                s.manual = ImagePager.sane(cv.box);
                s.crop = ImagePager.CROP_MANUAL;
                r.saveSettings();
                r.cropChanged();
            } }).negative("取消", null).show();
    }

    /** 裁边框编辑：页面小图居中，四周半透明遮住要裁掉的部分。 */
    static final class CropView extends View {
        final float[] box;
        float[] auto;
        private Bitmap page;
        private final Paint line = new Paint(), shade = new Paint(), bmp = new Paint(Paint.FILTER_BITMAP_FLAG);
        private int edge = -1;
        private float ox, oy, pw, ph;

        CropView(Context c, float[] box) {
            super(c);
            this.box = box;
            line.setColor(Color.BLACK);
            line.setStrokeWidth(Ui.dp(c, 2));
            line.setStyle(Paint.Style.STROKE);
            shade.setColor(0x99000000);
        }

        void setPage(Bitmap b) { page = b; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            if (page == null) return;
            float sc = Math.min(getWidth() / (float) page.getWidth(), getHeight() / (float) page.getHeight());
            pw = page.getWidth() * sc; ph = page.getHeight() * sc;
            ox = (getWidth() - pw) / 2f; oy = (getHeight() - ph) / 2f;
            c.drawBitmap(page, null, new android.graphics.RectF(ox, oy, ox + pw, oy + ph), bmp);
            float l = ox + box[0] * pw, t = oy + box[1] * ph, rr = ox + box[2] * pw, b = oy + box[3] * ph;
            c.drawRect(ox, oy, ox + pw, t, shade);
            c.drawRect(ox, b, ox + pw, oy + ph, shade);
            c.drawRect(ox, t, l, b, shade);
            c.drawRect(rr, t, ox + pw, b, shade);
            c.drawRect(l, t, rr, b, line);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (page == null || pw <= 0) return false;
            float fx = (e.getX() - ox) / pw, fy = (e.getY() - oy) / ph;
            switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float[] d = { Math.abs(fx - box[0]), Math.abs(fy - box[1]), Math.abs(fx - box[2]), Math.abs(fy - box[3]) };
                edge = 0;
                for (int k = 1; k < 4; k++) if (d[k] < d[edge]) edge = k;
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
                if (edge < 0) return true;
                float v = ImagePager.clampF(edge % 2 == 0 ? fx : fy, 0f, 1f);
                if (edge == 0) box[0] = Math.min(v, box[2] - 0.1f);
                else if (edge == 1) box[1] = Math.min(v, box[3] - 0.1f);
                else if (edge == 2) box[2] = Math.max(v, box[0] + 0.1f);
                else box[3] = Math.max(v, box[1] + 0.1f);
                // 墨水屏：拖动时不每一帧都重画，抬手才画（中间只在移动够 2% 时画一次）
                if (e.getActionMasked() == MotionEvent.ACTION_UP) { edge = -1; invalidate(); }
                else if (Math.abs(v - lastV) > 0.02f) { lastV = v; invalidate(); }
                return true;
            default:
                return true;
            }
        }
        private float lastV = -1;
    }
}
