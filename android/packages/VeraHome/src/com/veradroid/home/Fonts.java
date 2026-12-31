// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Context;
import android.graphics.Typeface;
import android.widget.TextView;

import java.io.File;

/**
 * VeraDroid 桌面自己的界面字体。
 *
 * - 设置里选了“系统字体”（霞鹜文楷之类，键 system_font_path）：一律用它，粗体是它的合成粗体（和以前一样）；
 *   方块风格界面字重选“粗”时正文也用它的合成粗体（这种字体一般只有一种字重，没有真粗体可换）。
 * - 经典风格：系统默认字体（Roboto + DroidSansFallback），和以前一样。
 * - 方块风格：界面字重（显示与刷新 → 界面字重，键 ui_weight：0 常规 / 1 中粗 / 2 粗，默认 1）。
 *   中粗 / 粗用真正的粗字形，不是把细字描粗：英文和数字用 Kindle 自带的 Amazon Ember（Medium / Bold / Heavy），
 *   中文用 Kindle 自带的华文黑体（STHeitiMedium / STHeitiBold）。这些字体只在运行时从机器上读
 *   （宿主把 /usr/java/lib/fonts 只读挂在 /data/media/0/KindleFonts），不拷进镜像、不进仓库。
 *   机器上没有这些字体时退回系统的 Roboto Bold + DroidSansFallback（中文是合成粗体）。
 *
 * Typeface 都缓存起来：以前每个 TextView 都去解析一遍 18 MB 的楷体，界面明显发卡。字体文件是 mmap 的，不占 Java 堆。
 */
final class Fonts {
    private Fonts() { }

    static final String WEIGHT_KEY = "ui_weight";
    static final String[] WEIGHT_L = { "常规", "中粗", "粗" };
    static final String KINDLE = "/data/media/0/KindleFonts/";

    /**
     * 0 常规，1 中粗（默认），2 粗。只在方块风格、没有选系统字体时起作用。
     * 默认从“粗”改成“中粗”（2026-12 美术调整）：“粗”档正文用 Bold、标题用 Heavy，整页都是粗字，没有层次；
     * “中粗”正文 Medium、标题 Bold，墨水屏上对比度照样够，标题和正文分得开。自己选过的不受影响。
     */
    static final int DEFAULT_WEIGHT = 0;   // 第八轮：默认“常规”（Ember Regular + 华文黑体），粗体只给栏目名和当前项
    static int weight(Context c) {
        try { return Math.max(0, Math.min(2, Store.prefs(c, "home").getInt(WEIGHT_KEY, DEFAULT_WEIGHT))); } catch (Throwable t) { return DEFAULT_WEIGHT; }
    }

    private static volatile String cachedKey;
    private static volatile Typeface cached, cachedBold;
    /** 用的是拼起来的粗体（Amazon Ember 的行高比 Roboto 大）：去掉字体自带的上下留白，行高和以前差不多，页面不因为换字体多出一页。 */
    private static volatile boolean tight;
    /**
     * 正文 / 粗体角色要不要“描粗”（Skia 的 fake bold，画字时每一笔加一圈）。只有一种字重的字体（选的系统字体、
     * 没有华文黑体时的 DroidSansFallback）靠它变粗。Typeface.create(tf, BOLD) 在 7.1 上对这种从文件读的字体并不总会描粗
     * （真机上实测正文没变粗），所以直接在画笔上开。
     */
    private static volatile boolean bodyFake, boldFake;
    private static volatile boolean lastRealCjk;

    private static synchronized void load(Context c) {
        String p = "";
        boolean blocks = false;
        int w = 0;
        try {
            p = Store.prefs(c, "home").getString("system_font_path", "");
            blocks = Blocks.on(c);
            w = weight(c);
        } catch (Throwable ignored) { }
        if (p == null) p = "";
        String key = p + "|" + blocks + "|" + w;
        if (key.equals(cachedKey) && cached != null) return;
        cachedKey = key;
        cached = null; cachedBold = null; tight = false; bodyFake = false; boldFake = false;
        if (p.length() > 0) {
            try { cached = Typeface.createFromFile(p); } catch (Throwable ignored) { }
            // 选了系统字体（霞鹜文楷之类，只有一种字重）：方块风格里粗体描粗；界面字重“粗”时正文也描粗
            if (cached != null && blocks) { boldFake = w > 0; bodyFake = w == 2; if (w > 0) cachedBold = cached; }
        } else if (w == 0) {   // 第十轮：经典风格也用 Kindle 字体（以前经典一直是系统默认字体）
            // 常规档以前直接用 Roboto + DroidSansFallback（系统默认字体，中英文不搭）；现在也用 Kindle 自己的字体
            cached = family("Regular", "STHeitiMedium");
            cachedBold = family("Bold", "STHeitiBold");
            boldFake = cachedBold != null && !lastRealCjk;
            tight = cached != null;
        } else if (w > 0) {
            // 正文 / 粗体两种角色各用哪一档字形
            cached = family(w == 2 ? "Bold" : "Medium", w == 2 ? "STHeitiBold" : "STHeitiMedium");
            bodyFake = cached != null && !lastRealCjk && w == 2;
            cachedBold = family(w == 2 ? "Heavy" : "Bold", "STHeitiBold");
            boldFake = cachedBold != null && !lastRealCjk;
            tight = cached != null;
        }
        if (cached == null) { cached = Typeface.DEFAULT; bodyFake = false; }
        if (cachedBold == null) { cachedBold = Typeface.create(cached, Typeface.BOLD); boldFake = false; }
    }

    /**
     * 一个由几套字体拼起来的 Typeface：先英文（Amazon Ember 的某一档，没有就 Roboto Bold），再中文（华文黑体的某一档），
     * 后面接系统的后备字体（日文、符号……）。逐字找第一个有这个字的字体。
     * Android 7.1 的 FontFamily / createFromFamiliesWithDefault 是隐藏接口，用反射调（我们是平台签名的系统应用）。
     * 机器上没有华文黑体时 lastRealCjk = false，调用方给这一角色开描粗（中文是 DroidSansFallback）。
     */
    private static Typeface family(String emberWeight, String heiti) {
        lastRealCjk = false;
        try {
            String latin = KINDLE + "Amazon-Ember-" + emberWeight + ".ttf";
            if (!new File(latin).canRead()) latin = "/system/fonts/Roboto-Bold.ttf";
            String cjk = KINDLE + heiti + ".ttf";
            boolean realCjk = new File(cjk).canRead();
            Class<?> ff = Class.forName("android.graphics.FontFamily");
            java.lang.reflect.Method add = ff.getMethod("addFont", String.class, int.class);
            java.util.List<Object> fams = new java.util.ArrayList<Object>();
            Object a = ff.newInstance();
            if ((Boolean) add.invoke(a, latin, 0)) fams.add(a);
            if (realCjk) { Object b = ff.newInstance(); if ((Boolean) add.invoke(b, cjk, 0)) fams.add(b); else realCjk = false; }
            if (fams.isEmpty()) return null;
            Object arr = java.lang.reflect.Array.newInstance(ff, fams.size());
            for (int i = 0; i < fams.size(); i++) java.lang.reflect.Array.set(arr, i, fams.get(i));
            Typeface t = (Typeface) Typeface.class.getMethod("createFromFamiliesWithDefault", arr.getClass()).invoke(null, arr);
            lastRealCjk = realCjk;
            return t;
        } catch (Throwable e) {
            android.util.Log.w("VeraHome", "ui font: " + e);
            return null;
        }
    }

    static Typeface typeface(Context c) { load(c); return cached; }

    static final String INVALID_FONT_MSG = "该字体不兼容当前系统（可能为可变字体或格式损坏），已阻止启用以防白屏";

    /**
     * 实际用当前系统的 FreeType/Skia 渲染一小段文字，提前拦住可变字体（fvar/CFF2）或损坏字体，避免设为系统字体后整机白屏。
     */
    static boolean validateRender(File f) {
        if (f == null || !f.isFile() || !f.canRead() || f.length() < 16384) return false;
        android.graphics.Bitmap bm = null;
        try {
            Typeface tf = Typeface.createFromFile(f);
            if (tf == null) return false;
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setTypeface(tf);
            p.setTextSize(24f);
            p.setColor(android.graphics.Color.BLACK);
            android.graphics.Paint.FontMetrics fm = p.getFontMetrics();
            if (fm == null) return false;
            float h = fm.descent - fm.ascent;
            if (Float.isNaN(h) || Float.isInfinite(h) || h <= 4f || h >= 120f) return false;
            bm = android.graphics.Bitmap.createBitmap(96, 48, android.graphics.Bitmap.Config.ARGB_8888);
            bm.eraseColor(android.graphics.Color.WHITE);
            android.graphics.Canvas cv = new android.graphics.Canvas(bm);
            float baseline = 24f - (fm.ascent + fm.descent) * 0.5f;
            if (Float.isNaN(baseline) || Float.isInfinite(baseline) || baseline < 4f || baseline > 44f) baseline = 32f;
            cv.drawText(L.t("中Aa0"), 4f, baseline, p);
            int[] px = new int[96 * 48];
            bm.getPixels(px, 0, 96, 0, 0, 96, 48);
            for (int i = 0; i < px.length; i++) {
                if ((px[i] & 0x00FFFFFF) != 0x00FFFFFF) return true;
            }
            return false;
        } catch (Throwable e) {
            android.util.Log.w("VeraHome", "validateRender failed for " + f + ": " + e);
            return false;
        } finally {
            if (bm != null) bm.recycle();
        }
    }

    /**
     * 换系统字体（设置里的“系统字体”和字体商店都走这里）：桌面 / 设置 / 阅读器一起换；开着“应用到所有应用”时
     * 告诉宿主（SYSTEM_FONT），和宿主现在用着的不一样就问要不要重启 Android。path = null：回到系统默认。
     */
    static boolean setSystem(final android.app.Activity a, String path, String name) {
        if (path != null) {
            String base = new File(path).getName();
            if (path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0 || path.indexOf('\0') >= 0
                    || base.length() == 0 || base.indexOf('\n') >= 0 || base.indexOf('\r') >= 0 || base.indexOf('/') >= 0) {
                VeraToast.show(a, "字体文件名无效");
                return false;
            }
            if (!validateRender(new File(path))) {
                VeraToast.show(a, INVALID_FONT_MSG);
                return false;
            }
        }
        android.content.SharedPreferences prefs = Store.prefs(a, "home");
        prefs.edit().putString("system_font_path", path).putString("system_font_name", name)
            .putString("reader_font_path", path).putString("reader_font_name", name).commit();
        Store.prefs(a, "reader").edit().putString("font", path).putString("fontName", name).commit();
        if (!prefs.getBoolean("system_font_all", true)) return true;
        HostLink.settings("SYSTEM_FONT=" + (path == null ? "default" : path) + "\n");
        String live = HostLink.kv(HostLink.KFB + "settings").get("SYSTEM_FONT_LIVE");
        if ((path == null ? "" : path).equals(live == null ? "" : live)) return true;
        new VeraDialog.Builder(a).title("重启 Android").message("需要重启 Android 才能让其他应用也用这个字体（约 1 分钟）。桌面和阅读器已经换好了。")
            .negative("稍后", null).positive("现在重启", new Runnable() { @Override public void run() { RestartCover.restart(a); } }).show();
        return true;
    }

    /** 只换阅读器的正文字体（阅读器自己的设置里存的那一份也改掉，不然它还用上次选的）。path = null：系统默认。 */
    static void setReader(Context c, String path, String name) {
        Store.prefs(c, "home").edit().putString("reader_font_path", path).putString("reader_font_name", name).commit();
        Store.prefs(c, "reader").edit().putString("font", path).putString("fontName", name).commit();
    }

    static Typeface bold(Context c) { load(c); return cachedBold; }

    /**
     * 标题字体（第八轮）：中文华文宋体、英文数字 Bookerly——Kindle 自带的书籍字体，页面大标题和书名用它，像一本书的扉页。
     * 机器上没有就用系统衬线体。选了“系统字体”的用户照旧用自己选的。
     */
    private static volatile Typeface serifTf;
    private static volatile boolean serifTried;
    static Typeface serif(Context c) {
        // #360：选了系统字体时，刊头的每日一句 / 诗句也用它（以前固定 Bookerly + 宋体，和界面其它字对不上）
        try {
            String sp = Store.prefs(c, "home").getString("system_font_path", "");
            if (sp != null && sp.length() > 0) { Typeface u = typeface(c); if (u != null) return u; }
        } catch (Throwable ignored) { }
        if (serifTried) return serifTf;
        synchronized (Fonts.class) {
            if (!serifTried) {
                Typeface t = null;
                if (!LaunchGuard.safe) t = pair(KINDLE + "Bookerly-Regular.ttf", KINDLE + "STSongMedium.ttf");
                serifTf = t != null ? t : Typeface.SERIF;
                serifTried = true;
            }
        }
        return serifTf;
    }

    /** 大标题、书名：用标题字体（选了系统字体时用系统字体）。 */
    static void title(TextView t) {
        Context c = t.getContext();
        String p = "";
        try { p = Store.prefs(c, "home").getString("system_font_path", ""); } catch (Throwable ignored) { }
        if (p != null && p.length() > 0) { apply(t, false); return; }
        t.setTypeface(serif(c));
        t.getPaint().setFakeBoldText(false);
    }

    private static Typeface pair(String latin, String cjk) {
        try {
            if (!new File(latin).canRead() || !new File(cjk).canRead()) return null;
            Class<?> ff = Class.forName("android.graphics.FontFamily");
            java.lang.reflect.Method add = ff.getMethod("addFont", String.class, int.class);
            Object a = ff.newInstance(), b = ff.newInstance();
            if (!(Boolean) add.invoke(a, latin, 0) || !(Boolean) add.invoke(b, cjk, 0)) return null;
            Object arr = java.lang.reflect.Array.newInstance(ff, 2);
            java.lang.reflect.Array.set(arr, 0, a);
            java.lang.reflect.Array.set(arr, 1, b);
            return (Typeface) Typeface.class.getMethod("createFromFamiliesWithDefault", arr.getClass()).invoke(null, arr);
        } catch (Throwable e) { android.util.Log.w("VeraHome", "serif font: " + e); return null; }
    }

    static void apply(TextView t, boolean bold) {
        load(t.getContext());
        t.setTypeface(bold ? cachedBold : cached);
        boolean fake = bold ? boldFake : bodyFake;
        if (fake || t.getPaint().isFakeBoldText()) t.getPaint().setFakeBoldText(fake);
        if (tight) t.setIncludeFontPadding(false);
    }
}
