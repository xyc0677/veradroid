// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.pdf.PdfRenderer;
import android.os.Bundle;
import android.os.Handler;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.veradroid.home.Epub.Chapter;
import com.veradroid.home.Epub.Link;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 内置阅读器：TXT/EPUB 按页显示文字，PDF 用系统 PdfRenderer 逐页显示。
 * 左右点按或底部箭头翻页；EPUB 有目录；文字可以调字号；进度记在 App 私有 prefs 里。
 */
public class ReaderActivity extends Activity {
    private String path, ext;
    private TextView title, pageInfo;
    private JustifiedText content;
    /** 正文里行内图（公式、分数，#288）的尺寸和位图缓存 */
    private InlineImage.Store inlStore;
    private boolean inlAcquired;
    private ImageView pdfView;
    private LinearLayout textBox;
    private View topBar, bottomBar, aaBtn, bookmarkBox;
    private Icons.IconView bookmarkIcon;
    /** 页眉页脚（批 C，ReaderBars / ReaderBarsView / ReaderBarsSheet）。 */
    private ReaderBarsView headBar, footBar;
    private ReaderBars.Scheme bars = ReaderBars.preset(ReaderBars.DEFAULT);
    private ReaderBars.State lastBars;
    private volatile String bookAuthor;
    private boolean chromeVisible = false;

    private final List<Page> pages = new ArrayList<Page>();
    private final List<Chapter> chapters = new ArrayList<Chapter>();
    private final List<Integer> chapterStart = new ArrayList<Integer>();
    /** 目录（Epub.TocItem：标题、层级、第几个文件的第几个字）和每一条所在的页（分完页才有）。 */
    private final List<Epub.TocItem> toc = new ArrayList<Epub.TocItem>();
    private int[] tocAt = new int[0];
    /** 整本读完、还没分完页时的章节（目录跳转、往后翻页先用它们）；目录缓存里的每章文件名（整本还没读完时跳章用）。 */
    private List<Chapter> preChapters;
    private List<String> tocEntries;
    private int page, textSize = 22;
    private String fontPath, fontName = "系统默认", bookTitle = "";
    private float lineSpacing = 1.35f;
    /** 对齐：0 左对齐、1 居中、2 两端对齐（两端对齐和左对齐断行一样，只是画的时候把每行拉满，见 JustifiedText）。 */
    private int marginDp = 24, vmarginDp = 32, align = 0;
    /** 段距（字高的倍数，0 = 没有；默认 0.35em 配合单换行段落紧凑自然）、首行缩进（字数）、极简全屏（不显示页脚）、点按方式（0 左边上一页 / 1 全屏下一页）。 */
    private float paraSpacing = 0.35f;
    private int indent = 0, tapMode = 0;
    /** 点按翻页：0 左边四分之一上一页（Kindle）、1 全屏下一页、2 三栏（左上一页 / 中间菜单 / 右下一页） */
    static final String[] TAP_L = { "左边上一页", "全屏下一页", "三栏" };
    private boolean minimal;
    /** 竖排（VText）、简繁转换（Zh.OFF / TO_TRAD / TO_SIMP），群反馈 12-11 */
    private boolean vertical; private int zhMode;
    private int fontWeight; // 0=标准, 1=偏粗, 2=加粗
    /** R41 保留书里的粗体斜体和标题（默认开）；R51 章节首页美化（默认开）、首字下沉（默认关）；章节标题字号/对齐/行距；R48 屏幕左右边缘上下划调亮度 / 色温（默认开）。 */
    private boolean richOn = true, chapHead = true, dropCap = false, edgeLight = true;
    /** 长按一个词直接出释义（#647，默认关）：按住拖动选一段时照旧出高亮菜单 */
    private boolean lpLookup;
    private int chapSize = ReaderStyle.CHAP_SIZE_DEFAULT, chapAlign = ReaderStyle.CHAP_ALIGN_CENTER, chapLine = ReaderStyle.CHAP_LINE_DEFAULT;
    private int provSavedPage = -1, provSavedTotal = 0;
    /** 方块风格（主页设置里选的界面风格）：点屏幕中间出上下两条工具栏，下面六个按钮各开一张设置单。 */
    private boolean blk;
    private View blkTop, blkBottom, openCard;
    private LinearLayout sheetBox;
    private LinearLayout sheetFixed;   // 设置单顶上不跟着滚的部分（排版：标题 + 三档，#301）
    private LinearLayout sheetCard;    // 第三十三轮：固定部分 + 滚动部分放进同一张卡片（以前两个框上下叠着）
    private ScrollView sheetScrollV;
    private TextView blkTitle, blkClock;
    private View[] toolMarks;
    private View[] toolCells;
    private int sheetOpen = -1;
    private boolean isPdf;
    /** PDF / 漫画（批 D2）：ImageReader 管版面、裁边、缩放、缓存；pdfPages 是页数。 */
    private volatile ImageReader img;
    private int pdfPages;
    /** EPUB 插图页 */
    private ImageView imgView;
    private Bitmap imgBitmap;
    private int imgToken;
    private volatile int pdfGen;
    private volatile boolean gone;   // onDestroy 之后：排队的 PDF 活不再做
    private volatile boolean destroyed;
    private static int liveInstances;
    private boolean counted;
    private final java.util.concurrent.ExecutorService pdfWorker = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler();
    /**
     * 阅读计时（批 B 的 ReadStats.Tracker）：单页封顶（不知道速度时 5 分钟，知道后按速度）、离开时末段最多 2 分钟、息屏不算、
     * 快速翻找的页不算页数。写盘只走 ReadStore.record（使用统计、阅读档案、按书按天一次写全，不要再另外记使用统计和阅读档案）。
     */
    private ReadStats.Tracker tracker;
    /** 屏幕上这一页有多少字（翻走时报给计时器，算字 / 分钟）。 */
    private int shownChars;
    /** 分页还没做完时先显示的那一页（从上次的位置直接排出来）：章、起止字符位置。 */
    private Chapter provChapter;
    private int provIndex = -1, provStart, provEnd;
    private int pendingJumpChapter = -1, pendingJumpOffset;
    private boolean firstShown;
    private int availH, availW;
    private String leftBase = "";

    private static class Page { int chapter; int start, end; }

    /** 阅读页的根：ReaderPerf 打开时量 measure / layout / draw（关着时只多一个判断）。 */
    static final class PerfFrame extends FrameLayout {
        PerfFrame(android.content.Context c) { super(c); }
        @Override protected void onMeasure(int w, int h) {
            if (!ReaderPerf.active()) { super.onMeasure(w, h); return; }
            long t = SystemClock.uptimeMillis();
            super.onMeasure(w, h);
            ReaderPerf.laidOut(SystemClock.uptimeMillis() - t);
        }
        @Override protected void onLayout(boolean ch, int l, int t, int r, int b) {
            if (!ReaderPerf.active()) { super.onLayout(ch, l, t, r, b); return; }
            long t0 = SystemClock.uptimeMillis();
            super.onLayout(ch, l, t, r, b);
            ReaderPerf.laidOut(SystemClock.uptimeMillis() - t0);
        }
        @Override public void draw(Canvas c) {
            if (!ReaderPerf.active()) { super.draw(c); return; }
            long t = SystemClock.uptimeMillis();
            super.draw(c);
            ReaderPerf.drawn(SystemClock.uptimeMillis() - t);
        }
    }

    /**
     * 测量脚本用的调试广播（只在 ReaderPerf 打开时注册）：am broadcast -a com.veradroid.home.READER_PERF --es go <动作>，
     * 动作 next / prev / nextch / prevch / seek:0.8（进度条松手）/ page:0.8（按页跳到 80%）。
     */
    private android.content.BroadcastReceiver perfRx;
    private void perfReceiver(boolean on) {
        if (!on) { if (perfRx != null) { try { unregisterReceiver(perfRx); } catch (Throwable ignored) { } perfRx = null; } return; }
        if (!ReaderPerf.on || perfRx != null) return;
        perfRx = new android.content.BroadcastReceiver() {
            @Override public void onReceive(android.content.Context c, Intent i) {
                String go = String.valueOf(i.getStringExtra("go"));
                Perf.begin();
                if ("next".equals(go)) next();
                else if ("prev".equals(go)) prev();
                else if ("nextch".equals(go)) nextChapter();
                else if ("prevch".equals(go)) prevChapter();
                else if (go.startsWith("seek:")) seekGo(Float.parseFloat(go.substring(5)));
                else if (go.startsWith("page:")) { int n = isPdf ? pdfPages : pages.size(); if (n > 0) jump(Math.round(Float.parseFloat(go.substring(5)) * (n - 1))); }
            }
        };
        registerReceiver(perfRx, new android.content.IntentFilter("com.veradroid.home.READER_PERF"));
    }   // [start, end) = 这一页在章节文字里的字符范围（文字不另存一份：长篇网文要多占几十 MB）

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        synchronized (ReaderActivity.class) { liveInstances++; }
        counted = true;
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        // 主题是“半透明”的，只为了不要系统先画一张白色的启动窗口（墨水屏上就是先闪一页空白）；窗口本身不透明，
        // 第一页画出来以后再转成普通的全屏 Activity（见 frameShown）
        getWindow().setFormat(android.graphics.PixelFormat.OPAQUE);
        // Theme.Translucent.NoTitleBar defaults to black statusBarColor: paint white so the status bar inset never shows as a black bar.
        Window rw = getWindow();
        rw.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        rw.setStatusBarColor(Color.WHITE);
        rw.getDecorView().setSystemUiVisibility(
            rw.getDecorView().getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        openedAt = SystemClock.uptimeMillis();
        path = norm(getIntent().getStringExtra("path"));
        if (path == null) path = norm(BootResume.lastBook(this));   // 重启以后从“切换应用”里点回来：系统只记得有这个任务，不记得是哪本书
        if (path == null) { finish(); return; }
        live = new java.lang.ref.WeakReference<ReaderActivity>(this);
        Epub.inlineAcquire();
        inlAcquired = true;
        inlStore = new InlineImage.Store(new File(path));
        inlStore.onLoaded = new Runnable() { @Override public void run() { if (content != null) content.invalidate(); } };
        bookNotes.clear();
        bookNotes.addAll(BookNotes.load(this, path));
        String name = new File(path).getName();
        int dot = name.lastIndexOf('.');
        ext = dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.US) : "";
        loadStyle();
        blk = Blocks.on(this);
        ReaderPerf.init();
        ReaderPerf.begin("open " + ext, 0, true);

        // 整页是一层正文，工具栏盖在它上面（点屏幕顶部才出现）：出不出工具栏正文都不重排，墨水屏只刷工具栏那两条。
        FrameLayout pageView = new PerfFrame(this);
        pageRoot = pageView;
        pageView.setBackgroundColor(Color.WHITE);
        if (bgMode != 3) applyBackground();   // 图片背景在加载线程里先读好，和第一页一起出来（见 load）
        // 单独横屏（#264）：不转整个系统（那要重启安卓），只把这一页横过来画；触摸由 Android 按旋转自动换算
        if (rot != 0) setContentView(new RotFrame(this, pageView, rot)); else setContentView(pageView);
        Perf.measure(pageView, "reader");

        FrameLayout holder = new FrameLayout(this);
        pageView.addView(holder, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        content = new JustifiedText(this);
        content.setTextSize(textSize);
        content.setTextColor(Color.BLACK);
        Fonts.apply(content, false);
        content.setLineSpacing(0, lineSpacing);
        content.setGravity(Gravity.TOP | Gravity.START);
        applyStyle();
        content.setClickable(true);
        content.setLongClickable(true);
        content.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { turnAt(v); }
        });
        content.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                if (isPdf || chromeVisible || swiped || lastX < 0) return false;
                // R48：按在左右边缘调光带里（只有页边空白那么宽）先停一下再划，是要调亮度 / 色温，不是选字
                if (edgeSide != 0) return false;
                if (lpFired || selDragging) return true;
                cancelLongPress();
                selDragging = true;   // 手指不抬起接着拖：一个字一个字地扩 / 缩选中范围（#321：长按只能选一整句 / 整段）
                boolean ok = selectTextAt(lastX, lastY, false);
                if (!ok || selStart < 0) selDragging = false;
                else { selAnchorS = selStart; selAnchorE = selEnd; selMoved = false; }
                return ok;
            }
        });
        holder.addView(content, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pdfView = new ImageView(this);
        pdfView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        pdfView.setVisibility(View.GONE);
        // PDF 时正文 TextView 是 GONE：图片上也要能点按翻页、叫出工具栏
        pdfView.setClickable(true);
        pdfView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { turnAt(v); }
        });
        holder.addView(pdfView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // EPUB 插图页：翻到插图（章节文字里的 Epub.IMG）时盖在正文上，整页按比例显示（setPageText）
        imgView = new ImageView(this);
        imgView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imgView.setBackgroundColor(Color.WHITE);
        imgView.setVisibility(View.GONE);
        imgView.setClickable(true);
        imgView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { turnAt(v); }
        });
        holder.addView(imgView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 页眉页脚（批 C）：默认方案“经典”= 以前的页脚（左边“本章还剩几页”，右边“第几页 / 共几页 · 百分比 · 时间 · 电量”），没有页眉。
        // 只在翻页时更新（paintBars），停在一页时不刷屏。
        headBar = new ReaderBarsView(this, true);
        footBar = new ReaderBarsView(this, false);
        holder.addView(headBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        holder.addView(footBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        configureBars();
        applyStyle();   // FB #492：第 233 行调 applyStyle 时 footBar 还没建好，这里补算含页眉页脚的正文留白

        // 顶部工具栏：返回、书名、Aa（字体和版式）、转到（目录 / 书签 / 位置）、书签
        LinearLayout topBox = new LinearLayout(this);
        topBox.setOrientation(LinearLayout.VERTICAL);
        topBox.setBackgroundColor(Color.WHITE);
        topBox.setClickable(true);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(22), dp(8), dp(6));   // 上面 18dp 是状态栏那一条
        top.addView(Icons.bar(this, Icons.Kind.BACK, 30, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); overridePendingTransition(0, 0); }
        }));
        title = Ui.text(this, dot > 0 ? name.substring(0, dot) : name, 18, true);
        title.setPadding(dp(8), 0, dp(6), 0);
        title.setMaxLines(1);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        aaBtn = Icons.bar(this, Icons.Kind.FONT, 30, new View.OnClickListener() {
            @Override public void onClick(View v) { displayDialog(); }
        });
        top.addView(aaBtn);
        top.addView(Icons.bar(this, Icons.Kind.TOC, 30, new View.OnClickListener() {
            @Override public void onClick(View v) { gotoDialog(); }
        }));
        View bm = Icons.bar(this, Icons.Kind.BOOKMARK, 30, new View.OnClickListener() {
            @Override public void onClick(View v) { toggleBookmark(); }
        });
        bookmarkIcon = (Icons.IconView) ((ViewGroup) bm).getChildAt(0);
        bookmarkIcon.setDuplicateParentStateEnabled(false);
        bookmarkBox = bm;
        top.addView(bm);
        topBox.addView(top);
        topBox.addView(Ui.rule(this, 2, Color.BLACK));
        topBar = topBox;
        topBox.setVisibility(View.GONE);
        pageView.addView(topBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // 底部工具栏：拖动预览卡片 + 进度条（有目录时一格一章，拖着看“章节名 + 精确页码/百分比”，松手跳；没有目录按页）
        // + 上一章 / 位置 / 下一章 + 快捷操作（夜间模式 / 返回跳前页）
        LinearLayout bottomBox = new LinearLayout(this);
        bottomBox.setOrientation(LinearLayout.VERTICAL);
        bottomBox.setBackgroundColor(Color.WHITE);
        bottomBox.setClickable(true);
        bottomBox.addView(buildSeekPreviewCard(false), seekPreviewLp());
        bottomBox.addView(Ui.rule(this, 2, Color.BLACK));
        seekBar = new ReaderSeek(this, new ReaderSeek.Listener() {
            @Override public void onDrag(float f) { seekPreview(f); }
            @Override public void onDrop(float f) { seekGo(f); }
            @Override public void onCancel() { seekCancel(); }
        });
        seekBar.setPadding(dp(14), 0, dp(14), 0);
        bottomBox.addView(seekBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(dp(12), 0, dp(12), dp(6));
        navPrev = navButton(true);
        bottom.addView(navPrev);
        pageInfo = Ui.text(this, "", 15, false);
        pageInfo.setGravity(Gravity.CENTER);
        pageInfo.setSingleLine(true);
        pageInfo.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bottom.addView(pageInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        navNext = navButton(false);
        bottom.addView(navNext);
        bottomBox.addView(bottom);
        bottomBox.addView(Ui.rule(this, 1, Color.BLACK));
        bottomBox.addView(buildQuickBar(false), Blocks.match());
        bottomBar = bottomBox;
        bottomBox.setVisibility(View.GONE);
        pageView.addView(bottomBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        availH = prefs().getInt(availHKey(), 0);
        availW = prefs().getInt("w" + availHKey(), 0);
        content.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                int hh = b - t, ww = r - l;
                // 横屏时正文区比整屏窄（系统栏占掉一截）：按实际宽度分页，不然竖排最左几列、横排行尾会被截掉（#285）
                boolean hChg = hh > 0 && hh != (availH > 0 ? availH : scrH());
                boolean wChg = ww > 0 && ww != (availW > 0 ? availW : scrW());
                if (!hChg && !wChg) return;
                android.util.Log.i("VeraHome", "reader: text area " + ww + "x" + hh + " px, screen " + scrW() + "x" + scrH());
                if (hh > 0) availH = hh;
                if (ww > 0) availW = ww;
                prefs().edit().putInt(availHKey(), availH).putInt("w" + availHKey(), availW).apply();
                if (!pages.isEmpty()) v.post(new Runnable() { @Override public void run() { rebuildKeepPosition(); } });
            }
        });
        if (blk) buildBlocksChrome(pageView, dot > 0 ? name.substring(0, dot) : name);
        ReaderPerf.mark("onCreate");
        // 方块风格：第一页慢（大书、模拟器）时不让上一屏一直停着，最多等 1.5 秒就先出一张“正在打开”的卡片
        holdFirstFrame(pageView, blk ? Math.min(1500, holdMs()) : holdMs());
        load();
    }

    /**
     * 打开书时窗口先不画（最多等 ms 毫秒），等第一页的字排好了再画：墨水屏上只刷一次，直接出字。
     * 以前先画一页空白，整本书分完页（1 秒多）再出字，是两次刷新。
     */
    private long holdUntil;
    private void holdFirstFrame(final View root, long ms) {
        holdUntil = SystemClock.uptimeMillis() + ms;
        ui.postDelayed(new Runnable() { @Override public void run() { firstShown = true; root.invalidate(); } }, ms + 50);
        Perf.whenAttached(root, new Runnable() { @Override public void run() {
            root.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    if (!firstShown && SystemClock.uptimeMillis() < holdUntil) return false;
                    root.getViewTreeObserver().removeOnPreDrawListener(this);
                    frameShown();
                    return true;
                }
            });
        } });
    }

    /** 最多等第一页多久（毫秒）。调试时可以用属性 debug.vd.readerhold 改（模拟器比真机慢几倍）。 */
    private static int holdMs() {
        try { return (Integer) Class.forName("android.os.SystemProperties").getMethod("getInt", String.class, int.class).invoke(null, "debug.vd.readerhold", 4000); }
        catch (Throwable t) { return 4000; }
    }

    /** 书库正在打开阅读器：桌面暂停时先不放出状态栏，等阅读器第一页一起画（墨水屏上少一次顶边的小刷新）。 */
    static volatile boolean opening;

    private long openedAt;
    private volatile String firstTiming = "";
    private boolean framed;

    /** 第一页要画了：状态栏这时才出来（和第一页同一次刷新），然后转回不透明的全屏 Activity，让桌面正常停下。 */
    private void frameShown() {
        if (framed) return;
        framed = true;
        opening = false;
        android.util.Log.i("VeraPerf", "reader first page ready " + (SystemClock.uptimeMillis() - openedAt) + " ms after onCreate" + (firstShown ? "" : " (timed out)") + firstTiming);
        if (resumedNow) { StatusBarService.releaseAll(); StatusBarService.refresh(this); }
        ui.post(new Runnable() { @Override public void run() {
            try { Activity.class.getMethod("convertFromTranslucent").invoke(ReaderActivity.this); } catch (Throwable ignored) { }
        } });
    }
    private boolean resumedNow;

    /** 分页用的画笔、宽、高：主线程上取好，后台线程只读。 */
    private static final class Geometry {
        android.text.TextPaint tp; int w, h; android.text.Layout.Alignment al; String sig; int indentPx, paraPx; float lineSpacing;
        boolean vertical; int indentChars;
        boolean chapBreak;   // #405：TXT 章节另起一页
        boolean rich, chap, drop;   // R41 / R51（竖排时都不用：VText 只画纯文字）
        int chapSize, chapAlign, chapLine;
    }

    private String availHKey() {
        return "availH_" + scrW() + "x" + scrH();
    }

    private void applyFontWeight(android.graphics.Paint p, float textPx) {
        if (fontWeight == 2) {
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setStrokeWidth(0f);
            p.setFakeBoldText(true);
        } else if (fontWeight == 1) {
            p.setFakeBoldText(false);
            p.setStyle(android.graphics.Paint.Style.FILL_AND_STROKE);
            p.setStrokeWidth(Math.max(0.6f, textPx * 0.025f));
        } else {
            p.setFakeBoldText(false);
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setStrokeWidth(0f);
        }
    }

    /** 正文宽度放下整数个汉字后余下的像素；余数太大（字号极大）时不动。 */
    private static int cjkSlack(android.graphics.Paint tp, int w) {
        float adv = tp.measureText("\u4e2d");
        if (adv < 4f || w <= 0) return 0;
        int n = (int) (w / adv);
        if (n < 4) return 0;
        int s = (int) Math.floor(w - n * adv - 0.5f);
        return s > 0 && s < adv ? s : 0;
    }

    private Geometry geometry() {
        Geometry g = new Geometry();
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        g.tp = new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        g.tp.setTypeface(typeface());
        float px = textSize * dm.scaledDensity;
        g.tp.setTextSize(px);
        applyFontWeight(g.tp, px);
        g.w = Math.max(200, Math.min(scrW(), availW > 0 ? availW : scrW()) - 2 * dp(marginDp));
        if (!vertical) g.w -= cjkSlack(g.tp, g.w);
        // 正文区域高度：隐藏工具栏时正文占满整屏（默认 vmarginDp=32 -> 上边距 dp(34) 给状态栏，下边距 dp(30) 给页脚）。
        // 打开书时正文还没排版，先按屏幕高度算；排版后实际高度不一样才改（见 onCreate 里的监听），前后用的是同一个数。
        int viewH = availH > 0 ? availH : scrH();
        int[] pads = barsPads(bars);   // 页眉页脚占的高度算进分页（经典方案和以前一样：上 dp(上下边距+2)、下 dp(max(20, 上下边距-2))）
        int topPad = pads[0], botPad = pads[1];
        g.h = Math.max(240, viewH - topPad - botPad);
        g.al = align == 1 ? android.text.Layout.Alignment.ALIGN_CENTER : android.text.Layout.Alignment.ALIGN_NORMAL;
        g.sig = textSize + "|" + lineSpacing + "|" + marginDp + "|" + align + "|" + fontPath + "|" + g.w + "x" + g.h
            + (fontWeight == 2 ? "|B" : fontWeight == 1 ? "|W1" : "")
            + (effIndent() > 0 || paraSpacing > 0 ? "|" + effIndent() + "|" + paraSpacing : "");
        g.indentPx = Math.round(effIndent() * textSize * dm.scaledDensity);
        g.paraPx = Math.round(paraSpacing * textSize * dm.scaledDensity);
        g.lineSpacing = lineSpacing;
        g.vertical = vertical; g.indentChars = Math.max(0, Math.min(2, effIndent()));
        if (vertical) g.sig += "|V";
        g.chapBreak = chapterPage && plainText();
        if (g.chapBreak) g.sig += "|CP";
        g.rich = richOn && !vertical; g.chap = chapHead && !vertical; g.drop = dropCap && g.chap;
        g.chapSize = chapSize; g.chapAlign = chapAlign; g.chapLine = chapLine;
        g.sig += ReaderStyle.sig(g.rich, g.chap, g.drop, g.chapSize, g.chapAlign, g.chapLine);   // 换了样式开关或章节标题样式：分页缓存、续读时的页码都不拿旧的
        return g;
    }

    /**
     * 后台读书。续读的书先只排上次停下的那一页（TXT：读全文后从记下的字符位置排一页；EPUB：只读那一章），
     * 马上显示；整本书再在后台分页，分完后页码对上，屏幕上的字不变。
     */
    private void load() {
        flushSave();
        final File f = new File(path);
        final Geometry g = isPdfExt() ? null : geometry();
        final int loadGen = rebuildGen;
        final SharedPreferences p = prefs();
        final boolean hasPos = p.contains("c:" + path);
        syncSince = p.getLong("r:" + path, 0);   // 先显示的那一页一存盘，r: 就变成“现在”了：外部进度要和打开以前的比
        koStart(p.getLong(KO_MOVED + path, 0));  // KOReader 进度同步：后台拉一次（只在第一次 load）
        final int c0 = p.getInt("c:" + path, 0), o0 = p.getInt("o:" + path, 0);
        final String entry0 = p.getString("e:" + path, null);
        final boolean fresh = !p.contains("p:" + path);          // 没打开过：从头排第一页
        final String savedSig = p.getString("st:" + path, ""), savedLeft = p.getString("fl:" + path, "");
        final int savedPg = p.getInt("p:" + path, 0), savedTotal = p.getInt("t:" + path, 0);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    if (bgMode == 3 && !isPdfExt()) {
                        // 图片背景：在排第一页之前读好（缓存文件几十毫秒），和第一页同一帧出来，不多刷一次
                        loadBgInk();
                        ui.post(new Runnable() { @Override public void run() { applyBackground(); } });
                    }
                    long t0 = SystemClock.uptimeMillis();
                    // 书名书库里已经有了（Intent 带过来），不为它先解析一遍 EPUB 的 OPF
                    String given = getIntent().getStringExtra("title");
                    if (given != null && given.trim().length() > 0) bookTitle = given.trim();
                    else { String bt = Books.info(f).title; if (bt != null && bt.trim().length() > 0) bookTitle = bt; }
                    final long tTitle = SystemClock.uptimeMillis();
                    if (isPdfExt()) {
                        // 打开和第一页都放在 pdfWorker 上做：onDestroy 只等这条线程做完才关文档。
                        // 以前在这条加载线程里渲染，开着大 PDF 马上返回时，文档会在渲染途中被关掉（原生层崩溃）
                        final Bitmap first;
                        try {
                            first = pdfWorker.submit(new java.util.concurrent.Callable<Bitmap>() {
                                @Override public Bitmap call() throws Exception {
                                    if (gone) throw new Exception("已关闭");
                                    openPdf(f);
                                    return renderPdf(page);
                                }
                            }).get();
                        } catch (java.util.concurrent.ExecutionException e) { throw e.getCause(); }
                        ui.post(new Runnable() { @Override public void run() { showPdfFirst(first); } });
                        return;
                    }
                    List<Chapter> all = null;
                    List<Epub.TocItem> bookToc = null;
                    String bookNotice = null;
                    Chapter first = null;
                    int firstIdx = 0, from = 0;
                    if ("epub".equals(ext)) {
                        if (hasPos && entry0 != null) { first = Epub.loadChapter(f, entry0); firstIdx = c0; from = o0; }
                        else if (fresh) {
                            first = Epub.firstChapter(f);
                            if (first == null) { Epub.Book b = loadBook(f); all = b.chapters; bookToc = b.toc; if (!all.isEmpty()) first = all.get(0); }
                        }
                        // 目录缓存：整本读完之前目录就能用
                        final Epub.Cached cached = Epub.readCache(tocCache(f));
                        if (cached != null) ui.post(new Runnable() { @Override public void run() {
                            if (toc.isEmpty()) { toc.addAll(cached.toc); tocEntries = cached.entries; }
                        } });
                    } else if (Mobi.isMobi(f.getName()) || Docs.isRich(f.getName())) {   // D1：DOCX / ODT / FB2 / HTML / MD / MHT / UMD / RTF / ZIP 转成 XHTML 章节，和 MOBI 同一支
                        // MOBI / AZW3（没有 DRM）：整本解压成 HTML，按 EPUB 的办法排；续读按存下的章节号 + 字符位置
                        Epub.Book b = Docs.isRich(f.getName()) ? Docs.load(f) : Mobi.load(f);
                        all = b.chapters; bookToc = b.toc;
                        if (b.truncated) bookNotice = "书籍超出读取上限，部分正文未加载";
                        else if (b.metadataLimited) bookNotice = "部分目录、链接或插图超出读取上限";
                        if (all.isEmpty()) throw new Exception("这本书里没有读得出来的文字");
                        if (hasPos && c0 >= 0 && c0 < all.size()) { first = all.get(c0); firstIdx = c0; from = o0; }
                        else if (hasPos || fresh) { first = all.get(0); firstIdx = 0; from = 0; }
                    } else {
                        Chapter c = new Chapter();
                        c.title = f.getName();
                        c.text = Docs.convert(f.getName(), readText(f)).replace(Epub.IMG, ' ').replace(Epub.INL, ' ');   // HTML / Markdown / FB2 先转成纯文字；IMG 只表示 EPUB 插图
                        if (c.text.trim().length() == 0) throw new Exception("这是一个空文件");
                        all = new ArrayList<Chapter>();
                        all.add(c);
                        long tc0 = SystemClock.uptimeMillis();
                        bookToc = txtTocCached(f, c);   // TXT 网文：“第X章”一行一行找出来当目录（按文件缓存，大 TXT 不用每次整本找）
                        setTxtBreaks(c, bookToc);       // #405：章节另起一页的断点，排第一页之前就要有
                        setTxtHeads(c, bookToc);        // R51：目录行当章首标题（放大、居中、上面留白），也要在排第一页之前
                        if (ReaderPerf.on) ReaderPerf.log("open txt: toc+breaks " + (SystemClock.uptimeMillis() - tc0) + " ms");
                        if (hasPos || fresh) { first = c; from = hasPos ? o0 : 0; }
                    }
                    if (first != null && from >= 0 && from < first.text.length()) {
                        long t1 = SystemClock.uptimeMillis();
                        final Chapter fc = first; final int fi = firstIdx, start = skipBreaks(first.text, from);
                        final int end = pageEnd(first.text, start, g);
                        firstTiming = ": read " + (t1 - t0) + " ms, one page " + (SystemClock.uptimeMillis() - t1) + " ms";
                        ReaderPerf.log("open load: thread at +" + (t0 - openedAt) + " ms, title " + (tTitle - t0) + " ms, read " + (t1 - tTitle) + " ms, one page " + (SystemClock.uptimeMillis() - t1) + " ms");
                        // 排版条件和上次存进度时一样：页码、本章剩几页直接用存下的，分完页以后也是这几个数，页脚不会再变
                        final boolean same = g.sig.equals(savedSig) && start == o0 && fi == c0;
                        ui.post(new Runnable() { @Override public void run() {
                            showFirst(fc, fi, start, end, same ? savedPg : -1, same ? savedTotal : 0, same ? savedLeft : "");
                        } });
                    }
                    if (destroyed) return;
                    if (all == null) {
                        Epub.Book b = loadBook(f); all = b.chapters; bookToc = b.toc;
                        if (!b.chapters.isEmpty()) Epub.saveCache(b, tocCache(f));
                    }
                    if (destroyed) return;
                    if (all.isEmpty()) throw new Exception("EPUB 里没有可读的章节");
                    final List<Chapter> chs = all;
                    final List<Epub.TocItem> tc = bookToc;
                    final String notice = bookNotice;
                    // 分页前：目录换成整本读出来的那份，翻页 / 跳章先用读进来的章节（大书分页要几十秒）
                    ui.post(new Runnable() { @Override public void run() {
                        if (destroyed || isDestroyed()) return;
                        preChapters = chs;
                        provBookReady();
                        if (tc != null) { toc.clear(); toc.addAll(tc); tocEntries = null; }
                        if (notice != null) VeraToast.show(ReaderActivity.this, notice);
                    } });
                    final List<Page> pg = new ArrayList<Page>();
                    final List<Integer> starts = new ArrayList<Integer>();
                    long tp0 = SystemClock.uptimeMillis();
                    boolean cached = paginateCached(f, chs, g, pg, starts, loadGen);
                    if (destroyed || loadGen != rebuildGen) return;
                    android.util.Log.i("VeraPerf", "reader whole book: " + pg.size() + " pages in " + (SystemClock.uptimeMillis() - tp0) + " ms (background" + (cached ? ", page cache" : "") + ")");
                    ui.post(new Runnable() { @Override public void run() { if (destroyed || isDestroyed() || loadGen != rebuildGen || !pages.isEmpty()) return; if (tc != null) { toc.clear(); toc.addAll(tc); } installPages(chs, pg, starts, g.sig); } });
                } catch (Throwable t) {
                    if (destroyed) return;
                    final String msg = String.valueOf(t.getMessage());
                    final String why = openFailReason(t, msg);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            opened();
                            openFailed = true;   // 菜单里那行进度不再一直写“分页中…”；这次的停留也不算阅读时长
                            try { Lib.openFailed(ReaderActivity.this, path); } catch (Throwable ignored) { }
                            content.setJustify(false);
                            // 第三十二轮：不再把路径和 Java 异常原文直接甩给读者；写成“标题 + 书名 + 一句人话原因 + 怎么办”
                            String name = path != null ? new File(path).getName() : "";
                            // 12-23：直接把带返回键的菜单显示出来（以前要“先点中间、再点左上角”两步才出得去）；前面空两行，标题不被顶栏盖住
                            content.setText("\n\n" + L.t("打不开这本书") + "\n\n" + name + "\n\n" + why + "\n\n" + L.t("点左上角 ‹ 回到书库。"));
                            try { if (!chromeVisible) toggleChrome(); } catch (Throwable ignored) { }
                            content.setVisibility(View.VISIBLE);
                            firstShown = true;
                            ReaderPerf.ready("failed");
                        }
                    });
                }
            }
        }, "reader-load").start();
    }

    /** 打不开时给读者看的原因：常见的几种翻成人话，其余才带上原始信息。 */
    private static String openFailReason(Throwable t, String msg) {
        String m = msg == null ? "" : msg;
        if (t instanceof OutOfMemoryError) return L.t("这本书太大，内存不够打开。");
        if (m.contains("Permission denied") || m.contains("EACCES")) return L.t("没有读这个文件的权限。把它重新拷进书库再试。");
        if (m.contains("No such file") || m.contains("ENOENT")) return L.t("文件已经不在了：可能被删除或移走了。");
        if (t instanceof java.util.zip.ZipException || m.contains("zip") || m.contains("ZIP")) return L.t("文件损坏，或不是有效的 EPUB。");
        return L.t("出错原因：") + L.t(m);
    }

    private boolean isPdfExt() { return "pdf".equals(ext) || ComicBook.isComic(ext); }   // D2：漫画包也走图片页

    private static File tocCache(File book) { return new File(Store.cache("readertoc"), Epub.cacheName(book)); }

    /**
     * TXT 的目录：标题位置按文件缓存（ReaderChapters.encode，路径 + 大小 + 修改时间 + 正文字数对得上才用）。
     * 几十 MB 的网文整本找一遍“第X章”在 Kindle 上要好几秒（在加载线程上，不卡主线程，但每次打开都要等）。
     */
    private static List<Epub.TocItem> txtTocCached(File f, Chapter c) {
        File cf = new File(Store.cache("readertoc"), Epub.cacheName(f) + ".ch");
        List<int[]> heads = null;
        try {
            if (cf.isFile() && cf.length() < 8L * 1024 * 1024) heads = ReaderChapters.decode(new String(readAll(cf), "UTF-8"), c.text.length());
        } catch (Throwable ignored) { }
        long t0 = SystemClock.uptimeMillis();
        List<Epub.TocItem> toc = Epub.txtToc(c, heads);
        if (heads == null) {
            android.util.Log.i("VeraPerf", "reader txt chapters: " + c.heads.size() + " heads in " + (SystemClock.uptimeMillis() - t0) + " ms");
            try {
                File tmp = new File(cf.getPath() + ".tmp");
                java.io.FileOutputStream o = new java.io.FileOutputStream(tmp);
                try { o.write(ReaderChapters.encode(c.text.length(), c.heads).getBytes("UTF-8")); } finally { o.close(); }
                if (!tmp.renameTo(cf)) tmp.delete();
            } catch (Throwable ignored) { }
        }
        return toc;
    }

    private static byte[] readAll(File f) throws java.io.IOException {
        byte[] buf = new byte[(int) f.length()];
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try { int n = 0; while (n < buf.length) { int r = in.read(buf, n, buf.length - n); if (r < 0) break; n += r; } } finally { in.close(); }
        return buf;
    }

    /**
     * #405：TXT 各章连着排，新的一章从页面中间开始。目录里每一条的行首是一个断点，pageEnd 排到断点为止（设置“章节另起一页”，默认开）。
     * 只有 TXT 这类整本一个“文件”的书有断点（EPUB 本来就一个文件一章、从新的一页开始）。brText 用来认是不是这一章的文字。
     */
    private volatile String brText;
    private volatile int[] brAt;
    private boolean chapterPage = true;

    private void setTxtBreaks(Chapter c, List<Epub.TocItem> tc) {
        if (tc == null || tc.isEmpty()) { brAt = null; brText = null; return; }
        int[] offs = new int[tc.size()];
        for (int k = 0; k < offs.length; k++) offs[k] = tc.get(k).offset;
        brAt = ReaderChapters.breaks(c.text, offs);
        brText = c.text;
    }

    /** R51：TXT 的目录行 → 章首样式（按文字对象记在 Epub 的样式表里，分页、显示都按它查）。 */
    private static void setTxtHeads(Chapter c, List<Epub.TocItem> tc) {
        if (tc == null || tc.isEmpty()) return;
        int[] offs = new int[tc.size()];
        for (int k = 0; k < offs.length; k++) offs[k] = tc.get(k).offset;
        c.styles = ReaderStyle.txtHeads(c.text, offs);
        Epub.stylePut(c.text, c.styles);
    }

    /** 这本书是不是整本一个“文件”的纯文字（TXT / HTML / Markdown / FB2），章节另起一页只对它们起作用。 */
    private boolean plainText() { return !"epub".equals(ext) && !isPdfExt() && !Mobi.isMobi(path == null ? "" : new File(path).getName()) && !Docs.isRich(path == null ? "" : path); }

    private static Epub.Book loadBook(File f) throws Exception {
        long t0 = SystemClock.uptimeMillis();
        Epub.Book b = Epub.load(f);
        android.util.Log.i("VeraPerf", "reader epub: " + b.chapters.size() + " files, toc " + b.toc.size() + " (" + b.tocSource + ")"
            + (b.truncated ? ", truncated" : "") + " in " + (SystemClock.uptimeMillis() - t0) + " ms");
        return b;
    }

    /** 分页之前先显示的那一页。 */
    private void showFirst(Chapter c, int idx, int start, int end, int savedPage, int savedTotal, String left) {
        if (isDestroyed() || !pages.isEmpty()) return;
        opened();
        provChapter = c; provIndex = idx; provStart = start; provEnd = end;
        content.setVisibility(View.VISIBLE);
        pdfView.setVisibility(View.GONE);
        preGen++;
        nextPageKey = provKey(c.text, start, end);
        setPageText(styled(c.text, start, end), c.text, start, end);
        if (!vertical) content.afterDraw = prerenderNext;
        if (bookTitle.length() > 0) title.setText(bookTitle);
        provSavedPage = savedPage;
        provSavedTotal = savedTotal;
        showBars();
        if (savedPage >= 0 && savedTotal > 0) {
            int pg = Math.min(savedPage, savedTotal - 1);
            String right = (pg + 1) + " / " + savedTotal + " · " + Math.min(100, (pg + 1) * 100 / savedTotal) + "%";
            ReaderBars.State st = barsBase();
            st.page = pg; st.total = savedTotal; st.leftOverride = left;
            st.chapter = c.title != null ? c.title.trim() : "";
            paintBars(st);
            pageInfo.setText(right);
            firstShown = true;
        } else {
            paintProvProgress(0);
            // 页码还不知道（第一次打开、或者改过字号）：分页多半很快就完，稍等一下让页码和字一起出来；等不到就先出字
            ui.postDelayed(new Runnable() { @Override public void run() { firstShown = true; content.invalidate(); } }, 300);
        }
        ReaderPerf.ready("firstpage");
    }

    // 电量：翻页时 60 秒内复用上次读到的（以前每翻一页都 registerReceiver 一次，跨进程调用）。只读粘性广播 / 宿主状态，零额外唤醒
    private Intent batCache;
    private long batAt;
    /** {电量 %（-1 = 不知道）, 充电中 1 / 0}。 */
    private int[] battery() {
        int pct = -1;
        boolean charging = false;
        try {
            long nowUp = SystemClock.uptimeMillis();
            if (batCache == null || nowUp - batAt > 60_000L) {
                batCache = registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                batAt = nowUp;
            }
            Intent bi = batCache;
            if (bi != null) {
                int lv = bi.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
                int sc = bi.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
                if (lv >= 0 && sc > 0) pct = Math.min(100, lv * 100 / sc);
                int st = bi.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1);
                charging = (st == android.os.BatteryManager.BATTERY_STATUS_CHARGING || st == android.os.BatteryManager.BATTERY_STATUS_FULL);
            }
        } catch (Throwable ignored) { }
        if (pct < 0) {
            try {
                java.util.Map<String, String> hst = HostLink.status(this);
                int hp = HostLink.num(hst, "battery", -1);
                if (hp >= 0 && hp <= 100) pct = hp;
                if ("1".equals(hst.get("charging"))) charging = true;
            } catch (Throwable ignored) { }
        }
        return new int[] { pct, charging ? 1 : 0 };
    }

    // ------------------------------------------------------------------ 页眉页脚（批 C）

    /** 每一页都一样的：书名、作者、时间、电量、这次读了多久。时间、电量只在这里（翻页时）取。 */
    private ReaderBars.State barsBase() {
        ReaderBars.State st = new ReaderBars.State();
        st.title = bookTitle;
        st.author = bookAuthor == null ? "" : bookAuthor;
        boolean clk = bars.uses(ReaderBars.TIME) || bars.uses(ReaderBars.CLOCK_BATT);
        if (clk) st.clock = Ui.clock(this);
        if (bars.uses(ReaderBars.BATT) || bars.uses(ReaderBars.BATT_ICON) || bars.uses(ReaderBars.CLOCK_BATT)) {
            int[] b = battery();
            st.batt = b[0]; st.charging = b[1] == 1;
        }
        st.sessionMs = tracker == null ? 0 : tracker.sessionMs();
        if (bars.uses(ReaderBars.AUTHOR) && bookAuthor == null) ensureAuthor();
        return st;
    }

    /**
     * 已读时长、预计剩余（批 B：ReadStore.estimate——这本书的历史速度和这次的速度加权，样本少时用全部书的平均）。
     * 这次还没写盘的那段（tracker 攒着的）也算进去。
     */
    private ReaderBars.Est barsEstimate(int page, int total, int chLeft) {
        ReaderBars.Est r = new ReaderBars.Est();
        try {
            ReadStats.Tracker t = tracker();
            ReadStats.Estimate e = ReadStore.estimate(this, path, bookTitle, page + 1, total, chLeft, t.pendingMs(), t.pendingPages(), 0);
            r.chMs = e.chapterLeftMs; r.bookMs = e.bookLeftMs; r.readMs = e.bookMs;
        } catch (Throwable ignored) { }
        return r;
    }

    /** 作者要用时才读（EPUB 的 OPF；打开书时不为它多解析一遍）。 */
    private boolean authorLoading;
    private void ensureAuthor() {
        if (authorLoading || path == null) return;
        authorLoading = true;
        new Thread(new Runnable() { @Override public void run() {
            String au = "";
            try { Books.Info i = Books.info(new File(path)); if (i != null && i.author != null) au = i.author.trim(); } catch (Throwable ignored) { }
            final String fa = au;
            ui.post(new Runnable() { @Override public void run() {
                bookAuthor = fa;
                if (destroyed) return;
                if (lastBars != null) { lastBars.author = fa; paintBars(lastBars); }
            } });
        } }, "reader-author").start();
    }

    /** 把这一页的数写到页眉页脚上（字没变的格子不动）。 */
    private void paintBars(ReaderBars.State st) {
        lastBars = st;
        if (headBar == null || footBar == null) return;
        ReaderBars.Tr tr = ReaderBarsSheet.tr();
        float frac = ReaderBars.progress(bars, st);
        float[] tk = bars.ticks && bars.prog == ReaderBars.PROG_BOOK ? barsTicks(st.total) : null;
        for (ReaderBarsView v : new ReaderBarsView[] { headBar, footBar }) {
            ReaderBars.Bar b = v.top ? bars.head : bars.foot;
            if (b.on) v.setTexts(ReaderBars.cell(b.cells.get(0), st, tr), ReaderBars.cell(b.cells.get(1), st, tr), ReaderBars.cell(b.cells.get(2), st, tr));
            else v.setTexts("", "", "");
            v.setProgress(frac, tk);
        }
        showBars();
    }

    /** 章节刻度：每章开头那一页（有目录按目录，没有按文件）。 */
    private float[] barsTicks(int total) {
        if (isPdf || pages.isEmpty() || total <= 1) return new float[0];
        int[] at;
        if (tocAt.length > 1) at = tocAt;
        else { at = new int[chapterStart.size()]; for (int i = 0; i < at.length; i++) at[i] = chapterStart.get(i); }
        return ReaderBars.ticks(at, total, 0.006f);
    }

    /** 页眉离屏幕顶多远：开着状态栏（或顶上的角落小状态）时让到它下面。 */
    private int barsHeadInset() {
        boolean sb = false;
        try { sb = Store.prefs(this, "home").getBoolean("statusbar", false) || MiniStatusService.wantsTopReserve(this); } catch (Throwable ignored) { }
        return dp(sb ? 22 : 6);
    }

    /** 正文上下留白（像素）：以前的上下边距，页眉页脚要更多时加上。geometry() 和 applyStyle() 都用它。 */
    private int[] barsPads(ReaderBars.Scheme s) {
        int baseTop = minimal ? dp(vmarginDp) : dp(vmarginDp + 2);
        int baseBot = minimal ? dp(vmarginDp) : dp(Math.max(20, vmarginDp - 2));
        if (footBar == null || s == null) return new int[] { baseTop, baseBot };
        int th = footBar.textHeight();
        if (s.size != footBar.scheme().size || s.bold != footBar.scheme().bold) {
            // 预览里换了字号：按新字号量一行
            ReaderBarsView probe = new ReaderBarsView(this, false);
            probe.configure(s, 0, 0);
            th = probe.textHeight();
        }
        return ReaderBars.pads(s, minimal, baseTop, baseBot, barsHeadInset(), dp(6), th, footBar.progH(), footBar.sepH(), dp(s.gap), dp(4));
    }

    private void configureBars() {
        if (headBar == null || footBar == null) return;
        headBar.configure(bars, dp(marginDp), barsHeadInset());
        footBar.configure(bars, dp(marginDp), dp(6));
        showBars();
    }

    /** 极简全屏：整条藏起来（和以前一样是 INVISIBLE）；方案里没有的那条 GONE。 */
    private void showBars() {
        if (headBar == null || footBar == null) return;
        int h = minimal ? View.INVISIBLE : bars.headVisible() ? View.VISIBLE : View.GONE;
        int f = minimal ? View.INVISIBLE : bars.footVisible() ? View.VISIBLE : View.GONE;
        if (headBar.getVisibility() != h) headBar.setVisibility(h);
        if (footBar.getVisibility() != f) footBar.setVisibility(f);
        imgBarsChanged();
    }

    /** 重画当前页的页眉页脚（换方案、回到阅读器时）。 */
    private void repaintBars() {
        if ((isPdf ? pdfPages : pages.size()) > 0) paintProgress();
        else if (provSavedTotal > 0 || provChapter != null) paintProvProgress(0);
    }

    /** 极简全屏开关：页眉页脚让出的高度变了就按字符位置重新分页。 */
    private void setMinimal(boolean on) {
        if (on == minimal) return;
        String before = isPdf ? "" : geometry().sig;
        minimal = on;
        saveStyle();
        showBars();
        if (!isPdf && !before.equals(geometry().sig)) rebuildKeepPosition();
        else { applyStyle(); if (!on) repaintBars(); }
    }

    /** 设置面板点了“完成”：存下、换上，正文高度变了就按字符位置重新分页（停在同一段文字）。 */
    private void applyBars(ReaderBars.Scheme s) {
        String before = isPdf || isPdfExt() ? "" : geometry().sig;
        bars = s;
        // FB #492：之前开着极简全屏时，用户在页眉页脚设置里配了可见内容并点“完成”，自动关掉极简全屏，避免设置完看不到
        if (ReaderBars.shouldClearMinimal(minimal, s)) {
            minimal = false;
            saveStyle();
            if (blk && sheetOpen == 3) openSheet(3);
        }
        try { prefs().edit().putString("bars", ReaderBars.serialize(s)).commit(); } catch (Throwable ignored) { }
        configureBars();
        if (!(isPdf || isPdfExt()) && !before.equals(geometry().sig)) { rebuildKeepPosition(); return; }
        applyStyle();
        repaintBars();
    }

    private void openBarsSheet() {
        ReaderBarsSheet.show(this, new ReaderBarsSheet.Host() {
            @Override public ReaderBars.Scheme scheme() { return bars; }
            @Override public ReaderBars.State sample() {
                if (lastBars == null) { ReaderBars.State st = barsBase(); st.page = 0; st.total = 0; return st; }
                // 预览也要时间、电量（当前方案可能没用到，上一页没取）
                ReaderBars.State st = lastBars;
                if (st.clock == null || st.clock.length() == 0) st.clock = Ui.clock(ReaderActivity.this);
                if (st.batt < 0) { int[] b = battery(); st.batt = b[0]; st.charging = b[1] == 1; }
                if (st.author == null || st.author.length() == 0) { if (bookAuthor == null) ensureAuthor(); else st.author = bookAuthor; }
                if (st.bookMs < 0) st.bookMs = barsEstimate(st.page, st.total, st.chLeft).readMs;
                return st;
            }
            @Override public float[] ticks() { return barsTicks(isPdf ? pdfPages : pages.size()); }
            @Override public int marginPx() { return dp(marginDp); }
            @Override public int headInset() { return barsHeadInset(); }
            @Override public int footInset() { return dp(6); }
            @Override public int[] pads(ReaderBars.Scheme s) { return barsPads(s); }
            @Override public SharedPreferences prefs() { return ReaderActivity.this.prefs(); }
            @Override public void apply(ReaderBars.Scheme s) { applyBars(s); }
        });
    }

    /** 整本尚未分完页时的页脚显示：保留估算页码或“分页中…”，不再在翻页后把底栏清空导致消失。 */
    private void paintProvProgress(int delta) {
        showBars();
        String chTitle = (provChapter != null && provChapter.title != null) ? provChapter.title.trim() : "";
        ReaderBars.State st = barsBase();
        st.chapter = chTitle;
        if (provSavedTotal > 0 && provSavedPage >= 0) {
            if (delta != 0) provSavedPage = Math.max(0, Math.min(provSavedTotal - 1, provSavedPage + delta));
            int pct = Math.min(100, (provSavedPage + 1) * 100 / provSavedTotal);
            String right = (provSavedPage + 1) + " / " + provSavedTotal + " · " + pct + "%";
            st.page = provSavedPage; st.total = provSavedTotal;
            st.leftOverride = chTitle.length() > 0 ? chTitle : "分页中…";
            paintBars(st);
            if (pageInfo != null) pageInfo.setText(right);
        } else {
            st.leftOverride = chTitle;
            paintBars(st);
            if (pageInfo != null) pageInfo.setText(L.t("分页中…"));
        }
        if (chromeVisible) paintSeek();
    }

    /** 整本书分好页了：换上真正的页表，找到正显示的那一页。字没变就只对一下页码（通常和已经显示的一样，屏幕不动）。 */
    private void installPages(List<Chapter> chs, List<Page> pg, List<Integer> starts, String sig) {
        if (isDestroyed()) return;
        ReaderPerf.log("open installed " + pg.size() + " pages " + (SystemClock.uptimeMillis() - openedAt) + " ms after onCreate");
        opened();
        chapters.clear(); chapters.addAll(chs);
        pages.clear(); pages.addAll(pg);
        chapterStart.clear(); chapterStart.addAll(starts);
        isPdf = false;
        mapToc();
        if (pages.isEmpty()) { firstShown = true; return; }
        ui.post(koCheck);   // 这一页定下来以后再看拉到的 KOReader 进度
        provTurnGen++;
        int pendingTurn = provPending;
        provPending = 0;
        if (pendingJumpChapter >= 0) {
            int ch = pendingJumpChapter, off = pendingJumpOffset;
            pendingJumpChapter = -1; pendingJumpOffset = 0;
            page = pageAt(ch, off);
            provChapter = null; provIndex = -1;
            if (!sig.equals(geometry().sig)) { rebuildKeepPosition(); firstShown = true; return; }
            showText();
            firstShown = true;
            return;
        }
        // 续读时先显示的那一章按存下的章节号读进来；章节号在新版里可能变了（只有插图的封面 / 插画页以前被跳过、现在算一章）：
        // 按文件名对回整本里的那一章
        if (provIndex >= 0 && provChapter != null && provChapter.entry != null
                && (provIndex >= chs.size() || !provChapter.entry.equals(chs.get(provIndex).entry))) {
            for (int k = 0; k < chs.size(); k++) if (provChapter.entry.equals(chs.get(k).entry)) { provIndex = k; break; }
        }
        if (provIndex >= 0) page = pageAt(provIndex, provStart);
        else page = savedTextPage();
        int synced = syncedPage();
        if (synced >= 0 && synced != page) { page = synced; provIndex = -1; }
        boolean sameText = provIndex >= 0 && pages.get(page).chapter == provIndex && pages.get(page).start == provStart
            && pageText(pages.get(page)).equals(String.valueOf(content.getText()));
        if (pendingTurn > 0 && page < pages.size() - 1) { page++; sameText = false; }
        else if (pendingTurn < 0 && page > 0) { page--; sameText = false; }
        provChapter = null; provIndex = -1;
        if (!sig.equals(geometry().sig)) { rebuildKeepPosition(); firstShown = true; return; }   // 分页时改了字号等
        if (sameText) { paintProgress(); savePage(); }
        else showText();
        firstShown = true;
    }

    // ------------------------------------------------------------------ turning

    /** 翻页 / 跳转：delta 往后 +1、往前 -1、跳转 0（只有往后翻才算读了一页）。 */
    private void noteReadTurn(int delta) {
        ReadStats.Tracker t = tracker();
        boolean sleeping = new File(HostLink.CTL + "sleep").exists();
        t.turn(SystemClock.uptimeMillis(), System.currentTimeMillis(), delta, shownChars, sleeping);
        if (t.pendingMs() >= 60_000L || t.pendingPages() >= 5) recordReading();
    }

    private ReadStats.Tracker tracker() {
        if (tracker == null) tracker = ReadStore.tracker(this, path, bookTitle);
        return tracker;
    }

    /** 把计时器攒着的写进统计（ReadStore.record：使用统计 + 阅读档案汇总 + 按天明细，只此一处）。 */
    private void recordReading() {
        if (tracker == null || path == null || openFailed) return;   // 没打开成的书不记时长（首页会多出“今天读了 1 分钟”）
        try { ReadStore.record(this, path, bookTitle, tracker); } catch (Throwable t) { android.util.Log.w("VeraHome", "reader: record " + t); }
    }

    private void prev() {
        ReaderPerf.begin(isPdf ? "img prev" : "prev", Perf.start, isPdf);
        if (imgStep(-1)) return;
        turned(-1);
        if (isPdf) {
            if (page > 0) { page--; noteReadTurn(-1); showPdf(page); }
        } else if (pages.isEmpty() && provChapter != null) {
            provPrev();
        } else if (page > 0) { page--; noteReadTurn(-1); showText(); }
    }

    /**
     * 整本还没分完页时往回翻（以前这里什么也不做：大书打开后十几秒到几十秒里点左边没反应）。
     * 本章里有上一页：按整本分页的切法从章首排到这一页，取前一页；在章首：整本已读进来就翻到上一章最后一页，
     * 还没读进来就记下这一下，读进来马上翻（provPending）。
     */
    private void alignProvIndex(List<Chapter> list) {
        if (list == null || provChapter == null || provChapter.entry == null) return;
        if (provIndex >= 0 && provIndex < list.size() && provChapter.entry.equals(list.get(provIndex).entry)) return;
        for (int k = 0; k < list.size(); k++) if (provChapter.entry.equals(list.get(k).entry)) { provIndex = k; return; }
    }

    private int alignProvEntryIndex(List<String> entries) {
        if (entries == null || entries.isEmpty()) return provIndex;
        if (provChapter != null && provChapter.entry != null) {
            if (provIndex >= 0 && provIndex < entries.size() && provChapter.entry.equals(entries.get(provIndex))) return provIndex;
            for (int k = 0; k < entries.size(); k++) if (provChapter.entry.equals(entries.get(k))) { provIndex = k; return k; }
        }
        return provIndex;
    }

    private void provPrev() {
        final Geometry g = geometry();
        ReaderTurn.Cut cut = new ReaderTurn.Cut() { @Override public int end(String s, int from) { return pageEnd(s, from, g); } };
        int[] br = g.chapBreak && provChapter.text == brText ? brAt : null;
        int s = ReaderTurn.prevStartNear(provChapter.text, provStart, cut, ReaderChapters.floor(br, provStart));
        if (s >= 0) { showProv(provChapter, provIndex, s); return; }
        if (preChapters != null) {
            alignProvIndex(preChapters);
            for (int k = provIndex - 1; k >= 0; k--) {
                Chapter c = preChapters.get(k);
                if (skipBreaks(c.text, 0) < c.text.length()) {
                    showProv(c, k, Math.max(0, ReaderTurn.prevStartNear(c.text, Integer.MAX_VALUE, cut)));
                    return;
                }
            }
            return;
        }
        if (provIndex <= 0) return;                          // 全书第一页
        waitForBook(-1);
    }

    /** 整本还没读进来、这一下要跨章：优先用目录缓存按需单章直达，拿不到再记下方向等整本读完自动补翻。 */
    private int provPending;
    private int provTurnGen;
    private void waitForBook(final int dir) {
        final List<String> entries = tocEntries;
        if (entries != null && "epub".equals(ext) && provChapter != null) {
            final int cur = alignProvEntryIndex(entries);
            final int nextIdx = cur + (dir > 0 ? 1 : -1);
            if (nextIdx < 0 || nextIdx >= entries.size()) return;
            final int gen = ++provTurnGen;
            final File f = new File(path);
            final List<String> snap = new ArrayList<String>(entries);
            new Thread(new Runnable() {
                @Override public void run() {
                    Chapter found = null;
                    int foundIdx = -1;
                    for (int k = nextIdx; k >= 0 && k < snap.size(); k += (dir > 0 ? 1 : -1)) {
                        if (destroyed || gen != provTurnGen) return;
                        try {
                            Chapter c = Epub.loadChapter(f, snap.get(k));
                            if (c != null && skipBreaks(c.text, 0) < c.text.length()) { found = c; foundIdx = k; break; }
                        } catch (Throwable ignored) { }
                    }
                    final Chapter fc = found; final int fi = foundIdx;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (destroyed || isDestroyed() || gen != provTurnGen) return;
                            if (!pages.isEmpty()) { if (dir > 0) next(); else prev(); return; }
                            if (fc != null) {
                                provPending = 0;
                                if (dir > 0) showProv(fc, fi, 0);
                                else {
                                    final Geometry g = geometry();
                                    ReaderTurn.Cut cut = new ReaderTurn.Cut() { @Override public int end(String s, int from) { return pageEnd(s, from, g); } };
                                    showProv(fc, fi, Math.max(0, ReaderTurn.prevStartNear(fc.text, Integer.MAX_VALUE, cut)));
                                }
                                return;
                            }
                            if (preChapters != null) { provPending = 0; if (dir > 0) next(); else prev(); return; }
                            provPending = dir;
                            VeraToast.show(ReaderActivity.this, "还在读这本书，读好就翻");
                        }
                    });
                }
            }, "reader-provturn").start();
            return;
        }
        provPending = dir;
        VeraToast.show(this, "还在读这本书，读好就翻");
    }
    /** load 读完整本（preChapters 设好）后调：补上等着的那一下翻页或待跳目标。 */
    private void provBookReady() {
        alignProvIndex(preChapters);
        if (pendingJumpChapter >= 0 && pages.isEmpty() && preChapters != null && pendingJumpChapter < preChapters.size()) {
            int ch = pendingJumpChapter, off = pendingJumpOffset;
            pendingJumpChapter = -1; pendingJumpOffset = 0;
            provPending = 0;
            showProv(preChapters.get(ch), ch, off);
            return;
        }
        int d = provPending;
        provPending = 0;
        if (d == 0 || !pages.isEmpty() || provChapter == null) return;
        if (d > 0) next(); else prev();
    }

    private void next() {
        ReaderPerf.begin(isPdf ? "img next" : "next", Perf.start, isPdf);
        if (imgStep(1)) return;
        turned(1);
        if (isPdf) {
            if (page < pdfPages - 1) { page++; noteReadTurn(1); showPdf(page); }
        } else if (pages.isEmpty() && provChapter != null && !ReaderTurn.chapterHasMore(provChapter.text, provEnd)) {
            // 还没分完页、这一章翻完了：整本已经读进来就跳过空章排下一章第一页；还没读进来就按需读或等它
            if (preChapters == null) waitForBook(1);
            else {
                alignProvIndex(preChapters);
                for (int k = Math.max(0, provIndex + 1); k < preChapters.size(); k++) {
                    Chapter c = preChapters.get(k);
                    if (skipBreaks(c.text, 0) < c.text.length()) { showProv(c, k, 0); return; }
                }
            }
        } else if (pages.isEmpty() && provChapter != null) {
            // 整本还没分完页：从这一页的末尾接着排下一页（页码等分完再显示）
            Geometry g = geometry();
            int start = skipBreaks(provChapter.text, provEnd);
            preGen++;
            provStart = start; provEnd = provNextEnd(provChapter.text, start, g);
            noteReadTurn(1);
            nextPageKey = provKey(provChapter.text, provStart, provEnd);
            setPageText(styled(provChapter.text, provStart, provEnd), provChapter.text, provStart, provEnd);
            if (!vertical) content.afterDraw = prerenderNext;
            paintProvProgress(1);
            savePage();
        } else if (page < pages.size() - 1) { page++; noteReadTurn(1); showText(); }
    }

    /**
     * 点按区域和 Kindle 一样：屏幕最上面一条 = 叫出 / 收起工具栏；左边四分之一 = 上一页；其余 = 下一页。
     * 工具栏开着时点正文任何地方都是收起它。
     */
    private void turnAt(View v) {
        float w = v.getWidth(), h = v.getHeight();
        if (chromeVisible) { toggleChrome(); return; }
        if (v == content && lastX >= 0 && followLinkAt()) return;
        if (v == content && lastX >= 0 && tapHighlightAt()) return;
        if (v == content && highlightMode && lastX >= 0 && selectTextAt(lastX, lastY, false)) return;
        if (lastX < 0 || w <= 0) { next(); return; }
        // 全屏下一页：无论经典还是方块风格，仅顶部条带唤出工具栏，其余区域一律下一页
        if (tapMode == 1) { if (lastY < h * 0.14f) toggleChrome(); else next(); return; }
        // 三栏：左三分之一上一页、中间一栏叫出 / 收起工具栏、右三分之一下一页
        // 竖排时点按方向：默认和横排一样（左边上一页、右边下一页，#266）；排版里可以改成“像翻纸书”（左边下一页）
        float tx = flipTaps() ? w - lastX : lastX;
        if (tapMode == 2) { if (tx < w / 3f) prev(); else if (tx > w * 2 / 3f) next(); else toggleChrome(); return; }
        // 默认模式（tapMode == 0，经典与方块风格统一）：顶部条带或屏幕中间区域叫出工具栏，左边四分之一上一页，其余下一页
        if (lastY < h * 0.14f || (tx > w / 3f && tx < w * 2 / 3f && lastY > h / 4f && lastY < h * 3 / 4f)) toggleChrome();
        else if (tx < w / 4f) prev();
        else next();
    }
    private float lastX = -1, lastY = -1;
    private boolean swiped;

    /** 单独横屏的角度：0 竖屏；270 = 横屏（左，顶边在左手）；90 = 横屏（右）。 */
    private int rot;
    /** 页面的逻辑宽高：横屏时是屏幕的高和宽。分页、背景、弹框都按它算。 */
    private int scrW() { android.util.DisplayMetrics dm = getResources().getDisplayMetrics(); return rot == 0 ? dm.widthPixels : dm.heightPixels; }
    private int scrH() { android.util.DisplayMetrics dm = getResources().getDisplayMetrics(); return rot == 0 ? dm.heightPixels : dm.widthPixels; }
    private final float[] tpt = new float[2];
    private final android.graphics.Matrix tinv = new android.graphics.Matrix();
    /** 触摸点换成页面（pageRoot）里的坐标：竖屏时就是窗口坐标，和以前一样。 */
    private float[] pagePoint(android.view.MotionEvent e) {
        tpt[0] = e.getX(); tpt[1] = e.getY();
        if (rot != 0 && pageRoot != null) {
            tpt[0] -= pageRoot.getLeft(); tpt[1] -= pageRoot.getTop();
            pageRoot.getMatrix().invert(tinv);
            tinv.mapPoints(tpt);
        }
        return tpt;
    }
    /** 正文在页面里的位置（横屏时不能用 getLocationInWindow：那是转过以后的屏幕坐标）。 */
    private void contentLoc(int[] loc) {
        if (rot == 0) { content.getLocationInWindow(loc); return; }
        int x = 0, y = 0;
        for (View v = content; v != null && v != pageRoot; v = (View) v.getParent()) {
            x += v.getLeft() - v.getScrollX(); y += v.getTop() - v.getScrollY();
            if (!(v.getParent() instanceof View)) break;
        }
        loc[0] = x; loc[1] = y;
    }

    /** 把一个子控件按 rot 度横过来铺满整屏：子控件量成（屏高 × 屏宽），绕中心转。 */
    static final class RotFrame extends ViewGroup {
        private final View child; private final int deg;
        RotFrame(android.content.Context c, View child, int deg) { super(c); this.child = child; this.deg = deg; addView(child); setBackgroundColor(Color.WHITE); }
        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
            setMeasuredDimension(w, h);
            child.measure(MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY));
        }
        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int w = r - l, h = b - t, cw = child.getMeasuredWidth(), ch = child.getMeasuredHeight();
            int cl = (w - cw) / 2, ct = (h - ch) / 2;
            child.layout(cl, ct, cl + cw, ct + ch);
            child.setPivotX(cw / 2f); child.setPivotY(ch / 2f);
            child.setRotation(deg);
        }
    }
    /** 竖排时左右翻页对调（像翻纸书：左边下一页）。默认不对调，和横排一样（#266）。 */
    private boolean vflip;
    /** 竖排或全局居中不用首行缩进（横排的设置留着，切回横排/左对齐自动恢复，#279 / #504）。 */
    private int effIndent() { return vertical || align == 1 ? 0 : indent; }
    private boolean flipTaps() { return vertical && vflip && !isPdf || isPdf && img != null && img.rtl(); }   // D2：右开漫画点左边下一页
    static final String[] LAND_L = { "竖屏", "横屏（左）", "横屏（右）" };
    private int landIndex() { return rot == 270 ? 1 : rot == 90 ? 2 : 0; }
    /** 换阅读页方向：存下来，重开这一页（停在同一处：进度在 onPause 里存过）。 */
    private void setLand(int i) {
        if (i == landIndex()) return;
        prefs().edit().putInt("land", i).apply();
        VeraToast.show(this, i == 0 ? "阅读页回到竖屏" : "阅读页已横过来（只转阅读页，设置等对话框仍是竖的）");
        recreate();
    }
    private void setVflip(boolean on) { vflip = on; prefs().edit().putBoolean("vflip", on).apply(); }
    private boolean lpPending, lpFired;
    private float lpDownX, lpDownY;
    private final Runnable lpRun = new Runnable() {
        @Override public void run() {
            if (!lpPending || isFinishing() || destroyed) return;
            lpPending = false;
            if (isPdf || chromeVisible || swiped || pinching || edgeActive || edgeSide != 0 || notePop != null || hlPop != null) return;
            selDragging = true;
            boolean ok = selectTextAt(lpDownX, lpDownY, false);
            if (!ok || selStart < 0) {
                selDragging = false;
                return;
            }
            lpFired = true;
            selAnchorS = selStart; selAnchorE = selEnd; selMoved = false;
            long now = SystemClock.uptimeMillis();
            android.view.MotionEvent c = android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_CANCEL, lpDownX, lpDownY, 0);
            ReaderActivity.super.dispatchTouchEvent(c);
            c.recycle();
        }
    };
    private void cancelLongPress() {
        if (lpPending) { lpPending = false; ui.removeCallbacks(lpRun); }
    }

    /** 左右划翻页：往左划下一页，往右划上一页；抬手时翻一次，不跟手。 */
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        Perf.touch(e);
        if (autoTurnSec > 0 && e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) stopAutoTurn("自动翻页已停止");
        if (e.getActionMasked() == android.view.MotionEvent.ACTION_POINTER_DOWN) cancelLongPress();
        // R47：一根手指按久了已经进了“长按选字”，第二根手指才落下：是捏合，不是选字（选中的去掉，交给下面的捏合）
        if (selDragging && e.getActionMasked() == android.view.MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount() == 2 && !isPdf && !isPdfExt()) {
            selDragging = false;
            closeHighlightBar();
        }
        if (selDragging) {
            float[] dp0 = pagePoint(e);
            switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_MOVE: selDragTo(dp0[0], dp0[1], false); return true;
            case android.view.MotionEvent.ACTION_UP: {
                android.view.MotionEvent c = android.view.MotionEvent.obtain(e);   // 正文那边别留着“按下”状态
                c.setAction(android.view.MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(c);
                c.recycle();
                selDragging = false;
                lpFired = false;
                selDragTo(dp0[0], dp0[1], true);
                refreshPageHighlights();
                if (selStart >= 0 && selEnd > selStart) {
                    CharSequence cs = content.getText();
                    if (lpLookup && !selMoved && lookupOff >= selStart && lookupOff < selEnd && cs != null) lookupWord(cs.toString(), lookupOff, dp0[1]);
                    else showHighlightBar(null, selStart, selEnd, false, dp0[1]);
                }
                swiped = false;
                return true; }
            case android.view.MotionEvent.ACTION_CANCEL:
                selDragging = false;
                lpFired = false;
                if (selStart >= 0 && selEnd > selStart) showHighlightBar(null, selStart, selEnd, false, lastY);
                return true;
            default: break;
            }
        }
        if (notePop != null || hlPop != null) { cancelLongPress(); return super.dispatchTouchEvent(e); }   // 注释框 / 高亮操作栏开着：不翻页、不划页
        int touchSlop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
        int slop = touchSlop * 4;
        float[] pp = pagePoint(e); final float ex = pp[0], ey = pp[1];
        if (gestureTouch(e, ex, ey, slop)) return true;   // R47 双指改字号、R48 边缘调光：认出来以后整个手势都归它，不翻页
        if (isPdf && img != null && !chromeVisible && img.touch(e, ex, ey, slop / 2)) return true;   // D2：捏合缩放、放大后拖动、双击
        switch (e.getActionMasked()) {
        case android.view.MotionEvent.ACTION_DOWN:
            lastX = ex; lastY = ey; swiped = false; lpFired = false;
            cancelLongPress();
            if (!isPdf && !chromeVisible && edgeSide == 0 && e.getPointerCount() == 1) {
                lpDownX = ex; lpDownY = ey; lpPending = true;
                ui.postDelayed(lpRun, ReaderHighlight.LONG_PRESS_MS);
            }
            break;
        case android.view.MotionEvent.ACTION_MOVE:
            if (lpPending) {
                float lpSlop = ReaderHighlight.longPressSlopPx(touchSlop, dp(ReaderHighlight.LONG_PRESS_SLOP_MIN_DP));
                if (!ReaderHighlight.withinLongPressSlop(ex - lpDownX, ey - lpDownY, lpSlop)) cancelLongPress();
            }
            if (!swiped && !chromeVisible && Math.abs(ex - lastX) > slop && Math.abs(ex - lastX) > 2 * Math.abs(ey - lastY)) {
                cancelLongPress();
                swiped = true;
                android.view.MotionEvent c = android.view.MotionEvent.obtain(e);
                c.setAction(android.view.MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(c);
                c.recycle();
            }
            if (swiped) return true;
            break;
        case android.view.MotionEvent.ACTION_UP:
            cancelLongPress();
            if (swiped) { if ((ex < lastX) != flipTaps()) next(); else prev(); swiped = false; return true; }
            // 拖动过的手指不算点按。底边上划“返回”（宿主手势，veradroid-input）在认出手势之前会先把按下交给 Android，
            // 认出来以后用“抬起”收回这次触摸——Android 看到的是一次往上拖的点按，以前正文就先翻一页再退出。
            // 竖着拖、斜着拖都不翻页；真正的点按抖动远小于这个距离。
            if (!chromeVisible && (Math.abs(ex - lastX) > slop / 2 || Math.abs(ey - lastY) > slop / 2)) {
                android.view.MotionEvent c = android.view.MotionEvent.obtain(e);
                c.setAction(android.view.MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(c);
                c.recycle();
                return true;
            }
            break;
        case android.view.MotionEvent.ACTION_CANCEL:
            cancelLongPress();
            if (swiped) { swiped = false; return true; }
            break;
        }
        return super.dispatchTouchEvent(e);
    }

    // ------------------------------------------------------------------ R47 双指缩放改字号、R48 边缘上下划调亮度 / 色温（算法在 ReaderGesture）

    private boolean pinching;
    private float pinchSpan0;
    private int pinchBase, pinchTarget;
    /** 边缘手势：按在哪条边（-1 左、1 右、0 不是）、认出来了没有、起点、开始时的值和最大值、现在的值 */
    private int edgeSide, edgeKind, edgeBase, edgeMax, edgeVal, edgeSent = -1, edgeSentKind;
    private boolean edgeActive;
    private float edgeX0, edgeY0;
    private long edgeSentAt;
    private TextView gestHint;

    private static float span(android.view.MotionEvent e) {
        if (e.getPointerCount() < 2) return 0f;
        float dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    /** 已经交给正文 / 图片页的这次触摸收回来（它们别当成点按、长按、拖动）。 */
    private void cancelChildren(android.view.MotionEvent e, float ex, float ey) {
        android.view.MotionEvent c = android.view.MotionEvent.obtain(e);
        c.setAction(android.view.MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(c);
        if (isPdf && img != null) try { img.touch(c, ex, ey, 0); } catch (Throwable ignored) { }
        c.recycle();
    }

    private boolean gestureTouch(android.view.MotionEvent e, float ex, float ey, int slop) {
        int am = e.getActionMasked();
        // R47：文字书第二根手指落下就是捏合（PDF / 漫画的捏合是放大图片，ImageReader 自己管）。捏的时候只提示字号，松手重排一次
        if (!isPdf && !isPdfExt()) {
            if (am == android.view.MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount() == 2 && !chromeVisible && !edgeActive && !pinching) {
                pinching = true;
                cancelLongPress();
                pinchSpan0 = span(e);
                pinchBase = pinchTarget = textSize;
                swiped = false;
                cancelChildren(e, ex, ey);
                showGestHint(L.f("字号 {0}", textSize), 0);
                return true;
            }
            if (pinching) {
                if (am == android.view.MotionEvent.ACTION_MOVE && e.getPointerCount() >= 2) {
                    int t = ReaderGesture.pinchSize(pinchBase, pinchSpan0, span(e), ReaderGesture.SIZE_MIN, ReaderGesture.SIZE_MAX);
                    if (t != pinchTarget) { pinchTarget = t; showGestHint(L.f("字号 {0}", t), 0); }
                } else if (am == android.view.MotionEvent.ACTION_UP || am == android.view.MotionEvent.ACTION_CANCEL) {
                    pinching = false;
                    hideGestHint(am == android.view.MotionEvent.ACTION_UP && pinchTarget != textSize ? 0 : 600);
                    if (am == android.view.MotionEvent.ACTION_UP && pinchTarget != textSize) setTextSize(pinchTarget);   // 只重排这一次，字号存进设置
                }
                return true;
            }
        }
        // R48：左右边缘的窄带里按下、竖着划
        if (!edgeLight || chromeVisible) { edgeSide = 0; return false; }
        float pw = pageRoot != null && pageRoot.getWidth() > 0 ? pageRoot.getWidth() : scrW();
        float ph = pageRoot != null && pageRoot.getHeight() > 0 ? pageRoot.getHeight() : scrH();
        if (am == android.view.MotionEvent.ACTION_DOWN) {
            edgeSide = ReaderGesture.edgeSide(ex, pw, ReaderGesture.edgeWidth(pw, dp(24)));
            edgeActive = false; edgeX0 = ex; edgeY0 = ey;
            return false;
        }
        if (edgeActive) {
            if (am == android.view.MotionEvent.ACTION_MOVE) {
                int v = ReaderGesture.edgeValue(edgeBase, edgeMax, ey - edgeY0, ph);
                if (v != edgeVal) { edgeVal = v; showGestHint(edgeLabel(), edgeKind); sendEdgeSoon(); }
            } else if (am == android.view.MotionEvent.ACTION_UP || am == android.view.MotionEvent.ACTION_CANCEL) {
                edgeActive = false; edgeSide = 0; swiped = false;
                sendEdge();
                hideGestHint(900);
            }
            return true;
        }
        if (edgeSide != 0 && am == android.view.MotionEvent.ACTION_MOVE) {
            if (e.getPointerCount() > 1) { edgeSide = 0; return false; }
            if (!ReaderGesture.vertical(ex - edgeX0, ey - edgeY0, slop / 2f)) return false;
            java.util.Map<String, String> st = HostLink.status(this);
            // 左边亮度：宿主报了前光才算；右边色温：宿主明说有（haswarmth=1）才算，没有色温的机器右边缘照常（不响应）
            boolean ok = edgeSide < 0 ? st.containsKey("light") && HostLink.num(st, "haslight", 1) == 1 : HostLink.num(st, "haswarmth", 0) == 1;
            if (!ok) { edgeSide = 0; return false; }
            edgeKind = edgeSide;
            edgeMax = Math.max(1, edgeSide < 0 ? HostLink.num(st, "lightmax", 24) : HostLink.num(st, "warmthmax", HostLink.num(st, "lightmax", 24)));
            edgeBase = edgeVal = ReaderGesture.clamp(HostLink.num(st, edgeSide < 0 ? "light" : "warmth", 0), 0, edgeMax);
            edgeY0 = ey;
            edgeActive = true;
            cancelLongPress();
            swiped = false;
            cancelChildren(e, ex, ey);
            showGestHint(edgeLabel(), edgeKind);
            return true;
        }
        if (am == android.view.MotionEvent.ACTION_UP || am == android.view.MotionEvent.ACTION_CANCEL) edgeSide = 0;
        return false;
    }

    private String edgeLabel() { return L.f(edgeKind < 0 ? "亮度 {0} / {1}" : "色温 {0} / {1}", edgeVal, edgeMax); }

    private final Runnable edgeSendR = new Runnable() { @Override public void run() { sendEdge(); } };
    /** 划的时候最多每 250 ms 发一次（宿主设一次前光要走 lipc，发太密命令会排队），停下 / 抬手时补发最后的值。 */
    private void sendEdgeSoon() {
        long wait = 250 - (SystemClock.uptimeMillis() - edgeSentAt);
        ui.removeCallbacks(edgeSendR);
        if (wait <= 0) sendEdge(); else ui.postDelayed(edgeSendR, wait);
    }
    private void sendEdge() {
        ui.removeCallbacks(edgeSendR);
        if (edgeVal == edgeSent && edgeKind == edgeSentKind) return;
        edgeSent = edgeVal; edgeSentKind = edgeKind; edgeSentAt = SystemClock.uptimeMillis();
        HostLink.cmd((edgeKind < 0 ? "light " : "warmth ") + edgeVal);
    }

    private void setEdgeLight(boolean on) { edgeLight = on; saveStyle(); }

    private final Runnable hideHintR = new Runnable() { @Override public void run() { if (gestHint != null) gestHint.setVisibility(View.GONE); } };
    /** 手势的数值提示：pos 0 = 屏幕中间（字号），-1 / 1 = 靠左 / 靠右（亮度 / 色温）。只在字变了时 setText（墨水屏只刷这一小块）。 */
    private void showGestHint(String text, int pos) {
        if (pageRoot == null) return;
        ui.removeCallbacks(hideHintR);
        if (gestHint == null) {
            gestHint = Ui.text(this, "", 22, true);
            gestHint.setTextColor(Color.BLACK);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor(Color.WHITE); bg.setStroke(dp(2), Color.BLACK); bg.setCornerRadius(dp(8));
            gestHint.setBackground(bg);
            gestHint.setPadding(dp(18), dp(10), dp(18), dp(10));
            gestHint.setTag("gestHint");
        }
        int g = pos < 0 ? Gravity.CENTER_VERTICAL | Gravity.LEFT : pos > 0 ? Gravity.CENTER_VERTICAL | Gravity.RIGHT : Gravity.CENTER;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, g);
        lp.leftMargin = lp.rightMargin = dp(40);
        if (gestHint.getParent() == null) pageRoot.addView(gestHint, lp);
        else if (((FrameLayout.LayoutParams) gestHint.getLayoutParams()).gravity != g) gestHint.setLayoutParams(lp);
        if (!text.contentEquals(gestHint.getText())) gestHint.setText(text);
        if (gestHint.getVisibility() != View.VISIBLE) gestHint.setVisibility(View.VISIBLE);
        gestHint.bringToFront();
    }
    private void hideGestHint(long delay) {
        if (gestHint == null) return;
        ui.removeCallbacks(hideHintR);
        if (delay <= 0) hideHintR.run(); else ui.postDelayed(hideHintR, delay);
    }

    private void toggleChrome() {
        chromeVisible = !chromeVisible;
        int v = chromeVisible ? View.VISIBLE : View.GONE;
        if (!chromeVisible) hideSeekPreview();
        if (blk) {
            if (chromeVisible) { paintBlocksTop(); paintSeek(); paintQuickBar(); } else { openSheet(-1); tickBarsClock(); }
            blkTop.setVisibility(v);
            blkBottom.setVisibility(v);
            return;
        }
        if (chromeVisible) { paintBookmark(); paintSeek(); paintQuickBar(); } else tickBarsClock();
        topBar.setVisibility(v);
        bottomBar.setVisibility(v);
    }

    // ------------------------------------------------------------------ #405 按章跳：进度条 + 上一章 / 下一章

    private ReaderSeek seekBar;
    private LinearLayout navPrev, navNext;
    /** 上一章 / 下一章按钮跳的时候不收起底栏（连点几下一章一章往后跳）。 */
    private boolean navKeep;
    /** 方块模式：目录单里进度条拖动时显示“第 N 章 标题”的那一行。 */
    private TextView blkSeekLabel;

    /** 有目录（两条以上）：按章跳；没有（或 PDF）按页。 */
    private boolean chapterMode() { return !isPdf && toc.size() > 1; }

    private LinearLayout navButton(final boolean back) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(4), dp(6), dp(4), dp(6));
        Icons.IconView ic = new Icons.IconView(this, back ? Icons.Kind.BACK : Icons.Kind.CHEV_R);
        TextView t = Ui.text(this, back ? "上一章" : "下一章", 15, false);
        t.setTag("navLabel");
        if (back) { b.addView(ic, new LinearLayout.LayoutParams(dp(30), dp(30))); b.addView(t); }
        else { b.addView(t); b.addView(ic, new LinearLayout.LayoutParams(dp(30), dp(30))); }
        b.setClickable(true);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!chapterMode()) { if (back) prev(); else next(); return; }
                if (back) prevChapter(); else nextChapter();
            }
        });
        Ui.fast(b);
        navBtns.add(b);
        return b;
    }
    private final List<LinearLayout> navBtns = new ArrayList<LinearLayout>();

    /** 方块模式底栏上的那行字：现在这一章（按章）或第几页（按页）。 */
    private boolean openFailed;
    private String hereLabel() {
        if (openFailed) return L.t("打不开这本书");
        if (chapterMode()) return seekLabel(ReaderChapters.fractionForIndex(toc.size(), Math.max(0, curToc())));
        int total = isPdf ? pdfPages : pages.size();
        return total > 0 ? L.f("第 {0} / {1} 页", page + 1, total) : L.t("分页中…");
    }

    /** 进度条位置、按钮上的字（按章 / 按页）。底栏开着时跟着翻页 / 跳转更新。 */
    private void paintSeek() {
        boolean ch = chapterMode();
        for (LinearLayout b : navBtns) {
            View t = b.findViewWithTag("navLabel");
            int vis = ch ? View.VISIBLE : View.GONE;
            if (t != null && t.getVisibility() != vis) t.setVisibility(vis);
        }
        for (ReaderSeek sb : new ReaderSeek[] { seekBar, blkSeek }) {
            if (sb == null || !sb.isAttachedToWindow()) continue;
            if (ch) {
                int n = toc.size();
                sb.set(ReaderChapters.fractionForIndex(n, Math.max(0, curToc())), n);
            } else {
                int total = isPdf ? pdfPages : pages.size();
                sb.set(total > 1 ? page / (float) (total - 1) : 0f, 0);
            }
        }
        if (blk && blkSeekLabel != null) { String t = hereLabel(); if (!t.contentEquals(blkSeekLabel.getText())) blkSeekLabel.setText(t); }
    }

    private ReaderSeek blkSeek;
    private LinearLayout blkPreviewCard, classicPreviewCard;
    private TextView blkPreviewTitle, blkPreviewMeta, classicPreviewTitle, classicPreviewMeta;
    private LinearLayout blkNightBtn, classicNightBtn;
    private Icons.IconView blkNightIcon, classicNightIcon;
    private TextView blkNightTxt, classicNightTxt, blkBackBtn, classicBackBtn, blkNotesBtn, classicNotesBtn;
    private int lastNightPainted = -1;
    private int lastBackPainted = Integer.MIN_VALUE;
    private int lastNotesPainted = Integer.MIN_VALUE;

    private LinearLayout.LayoutParams seekPreviewLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(12); lp.rightMargin = dp(12); lp.topMargin = dp(6); lp.bottomMargin = dp(6);
        return lp;
    }

    /** 拖动进度条时上方弹出的 2px 方格预览卡片（章节名 + 精确页码/百分比），松手前不重排正文。 */
    private LinearLayout buildSeekPreviewCard(boolean blocks) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(Blocks.plain(this));
        card.setPadding(dp(14), dp(8), dp(14), dp(8));
        TextView t1 = Ui.text(this, "", 15, true);
        t1.setTextColor(Color.BLACK);
        t1.setSingleLine(true);
        t1.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t1.setGravity(Gravity.CENTER);
        card.addView(t1, Blocks.match());
        TextView t2 = Ui.text(this, "", 13, false);
        t2.setTextColor(Color.BLACK);
        t2.setSingleLine(true);
        t2.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t2.setGravity(Gravity.CENTER);
        t2.setPadding(0, dp(2), 0, 0);
        card.addView(t2, Blocks.match());
        card.setVisibility(View.GONE);
        if (blocks) { blkPreviewCard = card; blkPreviewTitle = t1; blkPreviewMeta = t2; }
        else { classicPreviewCard = card; classicPreviewTitle = t1; classicPreviewMeta = t2; }
        return card;
    }

    // ---- 自动翻页（对标清单：KOReader autoturn / 掌阅）：每隔 N 秒翻一页，碰一下屏幕就停。期间请宿主别进屏保（autoturn 1，
    // 宿主 15 分钟收不到续期就自己恢复），所以这里每 5 分钟续一次；最长连续 2 小时。
    static final int[] AUTO_TURN_SECS = { 0, 15, 30, 45, 60, 90, 120 };
    static final long AUTO_TURN_MAX_MS = 2 * 60 * 60 * 1000L, AUTO_TURN_RENEW_MS = 5 * 60 * 1000L;
    private int autoTurnSec;
    private long autoTurnStart, autoTurnRenew;
    private final Runnable autoTurnTick = new Runnable() { @Override public void run() {
        if (autoTurnSec <= 0 || !resumedNow || isFinishing()) return;
        long now = SystemClock.uptimeMillis();
        if (now - autoTurnStart >= AUTO_TURN_MAX_MS) { stopAutoTurn("自动翻页已连续 2 小时，先停下"); return; }
        if (now - autoTurnRenew >= AUTO_TURN_RENEW_MS) { autoTurnRenew = now; HostLink.cmd("autoturn 1"); }
        next();
        ui.postDelayed(this, autoTurnSec * 1000L);
    } };
    private void startAutoTurn(int sec) {
        ui.removeCallbacks(autoTurnTick);
        if (sec <= 0) { stopAutoTurn(autoTurnSec > 0 ? "自动翻页已停止" : null); return; }
        autoTurnSec = sec;
        autoTurnStart = autoTurnRenew = SystemClock.uptimeMillis();
        // 走查 12-23：选完间隔后底部菜单还盖着正文，页在菜单后面翻；用手点掉菜单又等于“碰一下就停”。开始时先把菜单收起
        if (chromeVisible) toggleChrome();
        HostLink.cmd("autoturn 1");
        ui.postDelayed(autoTurnTick, sec * 1000L);
        VeraToast.show(this, L.f("自动翻页：每 {0} 秒翻一页，碰一下屏幕就停", sec));
    }
    private void stopAutoTurn(String say) {
        ui.removeCallbacks(autoTurnTick);
        if (autoTurnSec <= 0) return;
        autoTurnSec = 0;
        HostLink.cmd("autoturn 0");
        if (say != null) VeraToast.show(this, say);
    }
    private void autoTurnDialog() {
        final String[] labels = new String[AUTO_TURN_SECS.length];
        int sel = 0;
        for (int i = 0; i < AUTO_TURN_SECS.length; i++) {
            labels[i] = AUTO_TURN_SECS[i] == 0 ? L.t("关") : L.f("每 {0} 秒", AUTO_TURN_SECS[i]);
            if (AUTO_TURN_SECS[i] == autoTurnSec) sel = i;
        }
        new VeraDialog.Builder(this).title("自动翻页").items(labels, new VeraDialog.OnPick() {
            @Override public void onPick(int which) { startAutoTurn(AUTO_TURN_SECS[which]); }
        }).selected(sel).negative("取消", null).show();
    }

    /** 底部主菜单快捷行：一键切换日/夜反色 + 高亮笔记入口 + 返回跳前页（2px 纯黑白方格，零动画低刷）。 */
    private LinearLayout buildQuickBar(boolean blocks) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(6), dp(12), dp(6));

        LinearLayout nightBtn = new LinearLayout(this);
        nightBtn.setOrientation(LinearLayout.HORIZONTAL);
        nightBtn.setGravity(Gravity.CENTER);
        nightBtn.setBackground(Blocks.plain(this));
        nightBtn.setPadding(dp(8), dp(6), dp(8), dp(6));
        nightBtn.setMinimumHeight(dp(44));
        Icons.IconView nightIcon = new Icons.IconView(this, Icons.Kind.MOON);
        nightBtn.addView(nightIcon, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView nightTxt = Ui.text(this, "夜间模式", 14, false);
        nightTxt.setSingleLine(true);
        nightTxt.setPadding(dp(5), 0, 0, 0);
        nightBtn.addView(nightTxt);
        nightBtn.setClickable(true);
        nightBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { toggleNightInvert(); } });
        Blocks.fast(nightBtn);
        row.addView(nightBtn, Blocks.weight(1));

        TextView notesBtn = Ui.text(this, "高亮笔记", 14, false);
        notesBtn.setGravity(Gravity.CENTER);
        notesBtn.setSingleLine(true);
        notesBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        notesBtn.setBackground(Blocks.plain(this));
        notesBtn.setPadding(dp(8), dp(6), dp(8), dp(6));
        notesBtn.setMinimumHeight(dp(44));
        notesBtn.setClickable(true);
        notesBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { openNotesPanel(); } });
        Blocks.fast(notesBtn);
        LinearLayout.LayoutParams np = Blocks.weight(1);
        np.leftMargin = dp(8);
        row.addView(notesBtn, np);

        TextView backBtn = Ui.text(this, "‹ 返回跳前页", 14, false);
        backBtn.setGravity(Gravity.CENTER);
        backBtn.setSingleLine(true);
        backBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        backBtn.setBackground(Blocks.plain(this));
        backBtn.setPadding(dp(8), dp(6), dp(8), dp(6));
        backBtn.setMinimumHeight(dp(44));
        backBtn.setClickable(true);
        backBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { goBackFromMenu(); } });
        Blocks.fast(backBtn);
        LinearLayout.LayoutParams bp = Blocks.weight(1);
        bp.leftMargin = dp(8);
        row.addView(backBtn, bp);

        if (blocks) { blkNightBtn = nightBtn; blkNightIcon = nightIcon; blkNightTxt = nightTxt; blkNotesBtn = notesBtn; blkBackBtn = backBtn; }
        else { classicNightBtn = nightBtn; classicNightIcon = nightIcon; classicNightTxt = nightTxt; classicNotesBtn = notesBtn; classicBackBtn = backBtn; }
        return row;
    }

    /** 底部快捷栏“高亮笔记”：方块模式直达目录单的笔记标签页，经典模式直接打开全书高亮与笔记弹窗。 */
    private void openNotesPanel() {
        if (isPdf) return;
        if (blk) {
            if (!chromeVisible) toggleChrome();
            tocSeg = 2;
            openSheet(0);
        } else {
            notesDialog();
        }
    }

    private boolean isNightInvert() {
        return "1".equals(HostLink.kv(HostLink.KFB + "settings").get("KFB_INVERT"));
    }

    private void toggleNightInvert() {
        boolean on = !isNightInvert();
        HostLink.settings("KFB_INVERT=" + (on ? 1 : 0) + "\n");
        paintQuickBar(on);
        if (blk && sheetOpen == 4) openSheet(4);
        VeraToast.show(this, on ? "已开启夜间反色" : "已关闭夜间反色");
    }

    private void paintQuickBar() { paintQuickBar(isNightInvert()); }

    private void paintQuickBar(boolean nightOn) {
        int nightState = nightOn ? 1 : 0;
        if (nightState != lastNightPainted) {
            lastNightPainted = nightState;
            LinearLayout[] btns = { blkNightBtn, classicNightBtn };
            Icons.IconView[] ics = { blkNightIcon, classicNightIcon };
            TextView[] txts = { blkNightTxt, classicNightTxt };
            for (int i = 0; i < btns.length; i++) {
                if (btns[i] == null) continue;
                btns[i].setBackground(nightOn ? Blocks.plainFilled(this) : Blocks.plain(this));
                ics[i].setKind(nightOn ? Icons.Kind.SUN_S : Icons.Kind.MOON);
                ics[i].setInverted(nightOn);
                txts[i].setText(L.t(nightOn ? "日间模式" : "夜间模式"));
                txts[i].setTextColor(nightOn ? Color.WHITE : Color.BLACK);
            }
        }
        int notesKey = isPdf ? -1 : bookNotes.size();
        if (notesKey != lastNotesPainted) {
            lastNotesPainted = notesKey;
            String nLabel = notesKey > 0 ? L.f("高亮笔记（{0}）", notesKey) : L.t("高亮笔记");
            for (TextView nb : new TextView[] { blkNotesBtn, classicNotesBtn }) {
                if (nb == null) continue;
                nb.setVisibility(isPdf ? View.GONE : View.VISIBLE);
                if (!isPdf && !nLabel.contentEquals(nb.getText())) nb.setText(nLabel);
            }
        }
        int backTarget = jumpHistory.peekMenuTarget();
        if (backTarget != lastBackPainted) {
            lastBackPainted = backTarget;
            boolean hasBack = backTarget >= 0;
            String label = hasBack ? L.f("‹ 返回跳前页（{0}）", backTarget + 1) : L.t("‹ 返回跳前页");
            for (TextView b : new TextView[] { blkBackBtn, classicBackBtn }) {
                if (b == null) continue;
                if (!label.contentEquals(b.getText())) b.setText(label);
                b.setTextColor(Color.BLACK);   // 美术走查：没有跳前位置时不再用 0x777777 灰字（墨水屏上抖成网点、像坏了）；字里不带页码就是没有，点了会提示“暂无跳前位置”
            }
        }
    }

    private String chapterTitleFor(int tocIdx) {
        if (tocIdx < 0 || tocIdx >= toc.size()) return "";
        String title = toc.get(tocIdx).title == null ? "" : toc.get(tocIdx).title.trim();
        if (title.length() > 0 && Epub.patLevel(Epub.clean(title)) != 0) return title;
        return L.f("第 {0} 章", tocIdx + 1) + (title.length() > 0 ? " · " + title : "");
    }

    private String seekMeta(ReaderJump.Preview pv) {
        if (pv.totalPages > 0 && pv.page >= 0) return L.f("第 {0} / {1} 页", pv.page + 1, pv.totalPages) + " · " + pv.percent + "%";
        if (chapterMode() && pv.tocIndex >= 0) return (pv.tocIndex + 1) + " / " + toc.size() + " · " + pv.percent + "%";
        return L.t("分页中…");
    }

    /** 拖动进度条时的提示字：按章 = “章节名 · 百分比”，按页 = “第 x / y 页 · 百分比”。 */
    private String seekLabel(float f) {
        int total = isPdf ? pdfPages : pages.size();
        ReaderJump.Preview pv = ReaderJump.preview(f, chapterMode(), toc.size(), tocAt, total);
        String ch = chapterTitleFor(pv.tocIndex);
        if (ch.length() > 0) return ch + " · " + pv.percent + "%";
        return seekMeta(pv);
    }

    private void seekPreview(float f) {
        int total = isPdf ? pdfPages : pages.size();
        ReaderJump.Preview pv = ReaderJump.preview(f, chapterMode(), toc.size(), tocAt, total);
        String ch = chapterTitleFor(pv.tocIndex);
        String meta = seekMeta(pv);
        LinearLayout card = blk ? blkPreviewCard : classicPreviewCard;
        TextView t1 = blk ? blkPreviewTitle : classicPreviewTitle;
        TextView t2 = blk ? blkPreviewMeta : classicPreviewMeta;
        if (card != null && t1 != null && t2 != null) {
            String top = ch.length() > 0 ? ch : meta;
            if (!top.contentEquals(t1.getText())) t1.setText(top);
            if (ch.length() > 0) {
                if (!meta.contentEquals(t2.getText())) t2.setText(meta);
                if (t2.getVisibility() != View.VISIBLE) t2.setVisibility(View.VISIBLE);
            } else if (t2.getVisibility() != View.GONE) {
                t2.setVisibility(View.GONE);
            }
            if (card.getVisibility() != View.VISIBLE) card.setVisibility(View.VISIBLE);
        }
        TextView tv = blk ? blkSeekLabel : pageInfo;
        if (tv == null) return;
        String t = ch.length() > 0 ? ch + " · " + pv.percent + "%" : meta;
        if (!t.contentEquals(tv.getText())) tv.setText(t);
    }

    private void hideSeekPreview() {
        if (blkPreviewCard != null && blkPreviewCard.getVisibility() != View.GONE) blkPreviewCard.setVisibility(View.GONE);
        if (classicPreviewCard != null && classicPreviewCard.getVisibility() != View.GONE) classicPreviewCard.setVisibility(View.GONE);
    }

    private void seekCancel() {
        hideSeekPreview();
        paintSeek();
        paintProgress();
    }

    private void seekGo(float f) {
        hideSeekPreview();
        ReaderPerf.begin("seek " + Math.round(f * 100) + "%", Perf.start, true);
        if (chapterMode()) { gotoToc(ReaderChapters.indexForFraction(toc.size(), f)); return; }
        int total = isPdf ? pdfPages : pages.size();
        if (total > 0) { jump(Math.round(f * (total - 1))); return; }
        paintProvProgress(0);    // 还没分完页：不能按页跳，提示字换回来
        paintSeek();
    }

    /** 按目录：上一章的第一页（已经在第一章返回 -1）。分完页按页算（同一页上的几条算一章），没分完按字符位置。 */
    private int prevChapterIndex() {
        if (!pages.isEmpty() && tocAt.length == toc.size()) return ReaderChapters.prevTarget(tocAt, page);
        int cur = curToc();
        return cur > 0 ? cur - 1 : -1;
    }

    private int nextChapterIndex() {
        if (!pages.isEmpty() && tocAt.length == toc.size()) return ReaderChapters.nextTarget(tocAt, page);
        int cur = curToc();
        return cur + 1 < toc.size() ? cur + 1 : -1;
    }

    private void prevChapter() { navChapter(prevChapterIndex(), "已经是第一章"); }
    private void nextChapter() { navChapter(nextChapterIndex(), "已经是最后一章"); }

    private void navChapter(int k, String none) {
        if (k < 0) { VeraToast.show(this, none); return; }
        navKeep = true;
        try { gotoToc(k); } finally { navKeep = false; }
        paintSeek();
        if (blk && sheetOpen == 0) sheetToc(-1);   // 方块模式：目录单开着时高亮跟着换到这一章
    }

    /** 页脚和底栏的文字：第几页 / 共几页 · 百分比；本章还剩几页（读了几页以后按这次的速度估个时间）。 */
    private void paintProgress() {
        int total = isPdf ? pdfPages : pages.size();
        if (total <= 0) return;
        int pct = Math.min(100, (page + 1) * 100 / total);
        String right = (page + 1) + " / " + total + " · " + pct + "%";
        String left = "";
        leftBase = "";
        ReaderBars.State st = barsBase();
        st.page = page; st.total = total;
        if (!isPdf && !pages.isEmpty() && (chapterStart.size() > 1 || tocAt.length > 1)) {
            int ch = pages.get(Math.max(0, Math.min(pages.size() - 1, page))).chapter;
            int begin = chapterStart.get(Math.max(0, Math.min(chapterStart.size() - 1, ch)));
            int end = ch + 1 < chapterStart.size() ? chapterStart.get(ch + 1) : pages.size();
            if (tocAt.length > 1) {
                // 按目录算“本章”：一个文件里好几章、或者一章拆成几个文件（Calibre 的 index_split_*）都对
                end = pages.size();
                begin = 0;
                for (int at : tocAt) { if (at > page && at < end) end = at; if (at <= page && at > begin) begin = at; }
            }
            int remain = Math.max(0, end - page - 1);
            left = remain == 0 ? "本章最后一页" : "本章还剩 " + remain + " 页";
            leftBase = left;   // 下次打开时分页前先显示的那句（不带“约 M 分钟”）
            st.chLeft = remain;
            st.chPage = Math.max(0, page - begin);
            st.chTotal = Math.max(1, end - begin);
        }
        if (!isPdf && !pages.isEmpty()) {
            int ti = curToc();
            Page cp = pages.get(Math.max(0, Math.min(pages.size() - 1, page)));
            if (ti >= 0) st.chapter = toc.get(ti).title;
            else if (cp.chapter < chapters.size() && chapters.get(cp.chapter).title != null) st.chapter = String.valueOf(chapters.get(cp.chapter).title);
            if (st.chapter != null) st.chapter = st.chapter.trim();
        }
        if ((bars.uses(ReaderBars.EST_CH) || bars.uses(ReaderBars.EST_BOOK) || bars.uses(ReaderBars.CH_LEFT_EST) || bars.uses(ReaderBars.BOOK_TIME))) {
            ReaderBars.Est e = barsEstimate(page, total, st.chLeft);
            st.estChMs = e.chMs; st.estBookMs = e.bookMs; st.bookMs = e.readMs;
        }
        paintBars(st);
        if (!right.equals(String.valueOf(pageInfo.getText()))) pageInfo.setText(right);
        if (chromeVisible) paintSeek();
        if (chromeVisible) paintBookmark();
    }

    // ------------------------------------------------------------------ bookmarks / go to

    /** 书签存在 reader 偏好的 bm:<路径> 里：文字书是“章:字符位置”，PDF 是页码，分号隔开。 */
    private List<String> bookmarks() {
        List<String> out = new ArrayList<String>();
        for (String x : prefs().getString("bm:" + path, "").split(";")) if (x.length() > 0) out.add(x);
        return out;
    }

    private String bookmarkKey() {
        if (isPdf) return String.valueOf(page);
        if (pages.isEmpty()) {
            if (provChapter != null && provIndex >= 0) return provIndex + ":" + provStart;
            return null;
        }
        Page p = pages.get(Math.max(0, Math.min(pages.size() - 1, page)));
        return p.chapter + ":" + p.start;
    }

    private int bookmarkPage(String key) {
        try {
            if (isPdf) return Math.max(0, Math.min(pdfPages - 1, Integer.parseInt(key)));
            String[] f = key.split(":");
            return pageAt(Integer.parseInt(f[0]), Integer.parseInt(f[1]));
        } catch (Throwable t) { return -1; }
    }

    /** 解析文字书签 "章:字符位置"，返回 {chapter, offset}；格式不对返回 null。 */
    private static int[] parseTextBookmark(String key) {
        if (key == null) return null;
        int sep = key.indexOf(':');
        if (sep <= 0) return null;
        try {
            int ch = Integer.parseInt(key.substring(0, sep));
            int off = Integer.parseInt(key.substring(sep + 1));
            if (ch < 0 || off < 0) return null;
            return new int[] { ch, off };
        } catch (Throwable t) { return null; }
    }

    /** 正在分页/重排时按书签字符偏移 / 文本总长估算进度（无章节文本时仅显示“排版中”）。 */
    private String pendingBookmarkLabel(String key) {
        int[] pos = parseTextBookmark(key);
        if (pos == null) return "排版中";
        List<Chapter> src = !chapters.isEmpty() ? chapters : preChapters;
        if (src == null || src.isEmpty() || pos[0] >= src.size()) return "排版中";
        long totalLen = 0, before = 0;
        for (int i = 0; i < src.size(); i++) {
            int len = src.get(i).text.length();
            if (i < pos[0]) before += len;
            else if (i == pos[0]) before += Math.min(pos[1], len);
            totalLen += len;
        }
        if (totalLen <= 0) return "排版中";
        int pct = (int) Math.max(0, Math.min(100, before * 100L / totalLen));
        return "排版中 · " + pct + "%";
    }

    /** 跳到书签：已分页直接按页跳；分页/重排中按章节+字符偏移立即预览或挂起待跳。 */
    private void jumpBookmark(String key) {
        if (isPdf) {
            if (pdfPages <= 0) { VeraToast.show(this, "正在排版分页，请稍候…"); return; }
            int p = bookmarkPage(key);
            if (p >= 0) jump(p);
            return;
        }
        if (!pages.isEmpty()) {
            int p = bookmarkPage(key);
            if (p >= 0) jump(p);
            return;
        }
        int[] pos = parseTextBookmark(key);
        if (pos == null) return;
        if (chromeVisible) toggleChrome();
        List<Chapter> src = !chapters.isEmpty() ? chapters : preChapters;
        if (src != null && pos[0] < src.size()) {
            showProv(src.get(pos[0]), pos[0], pos[1]);
            return;
        }
        pendingJumpChapter = pos[0];
        pendingJumpOffset = pos[1];
        VeraToast.show(this, "正在排版分页，完成后自动跳转…");
    }

    private boolean isBookmarkHere(String key) {
        if (isPdf) return bookmarkPage(key) == page;
        if (pages.isEmpty()) {
            if (provChapter == null || provIndex < 0) return false;
            try {
                String[] f = key.split(":");
                int ch = Integer.parseInt(f[0]), off = Integer.parseInt(f[1]);
                return ch == provIndex && off >= provStart && off < Math.max(provStart + 1, provEnd);
            } catch (Throwable t) { return false; }
        }
        return bookmarkPage(key) == page;
    }

    private boolean bookmarkedHere() {
        for (String k : bookmarks()) if (isBookmarkHere(k)) return true;
        return false;
    }

    /** 这一页有书签时图标画成黑底白线。 */
    private void paintBookmark() {
        boolean on = bookmarkedHere();
        bookmarkIcon.setInverted(on);
        if (on) {
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setColor(Color.BLACK);
            g.setCornerRadius(dp(8));
            bookmarkBox.setBackground(g);
        } else bookmarkBox.setBackground(null);
    }

    private void toggleBookmark() {
        String key = bookmarkKey();
        if (key == null) return;
        List<String> l = bookmarks();
        boolean had = false;
        for (java.util.Iterator<String> it = l.iterator(); it.hasNext(); ) if (isBookmarkHere(it.next())) { it.remove(); had = true; }
        if (!had) l.add(key);
        StringBuilder sb = new StringBuilder();
        for (String k : l) { if (sb.length() > 0) sb.append(';'); sb.append(k); }
        prefs().edit().putString("bm:" + path, sb.toString()).apply();
        paintBookmark();
    }

    /**
     * 跳到第 to 页（目录、书签、百分比、页码）。和书内链接一样记下原来那一页，左下角出“‹ 返回第 N 页”；
     * 几秒内接着跳（百分比步进器一步一步点）只记最早那一页。
     */
    private void jump(int to) { jump(to, false); }

    /** sync = 进度同步的“跳过去”：照样能从悬浮条和菜单回到原来那页，但返回键不认（按返回是退出这本书）。 */
    private void jump(int to, boolean sync) {
        ReaderPerf.beginIfIdle("jump", Perf.start, isPdf);
        int total = isPdf ? pdfPages : pages.size();
        if (total <= 0) return;
        pendingJumpChapter = -1;
        int from = page;
        page = Math.max(0, Math.min(total - 1, to));
        if (sync) jumpHistory.recordSyncJump(from, page, android.os.SystemClock.uptimeMillis());
        else jumpHistory.recordJump(from, page, android.os.SystemClock.uptimeMillis());
        if (chromeVisible && !navKeep) toggleChrome();
        if (isPdf) showPdf(page); else showText();
        paintBackChip();
        paintQuickBar();
    }

    private void pushBack(int from) {
        jumpHistory.push(from);
    }

    /**
     * 显示桥的“按页数全刷”（KFB_FLASH，设置里的“全刷周期”）：宿主按前台的包开关数页（appprof.sh：桌面 com.veradroid.home
     * 在前台时发 FLIPCOUNT 0，桌面换页不算翻书）。阅读器也在桌面这个包里，所以以前在自带阅读器里翻多少页都不全刷，
     * 深色 / 反色页面上残影越积越重（2026-11-21 用户反馈；测试机的 epd 日志每次翻页都是“flip not counted (FLIPCOUNT 0)”）。
     * 阅读器在前台时自己打开数页：进来时、每翻一页（宿主切回桌面时那条 FLIPCOUNT 0 可能晚到）；离开时关掉。
     */
    private void flipCount(boolean on) { HostLink.epd(on ? "FLIPCOUNT 1" : "FLIPCOUNT 0"); }

    /**
     * 翻页动画开关也是按前台的包给的：桌面这个包在前台时宿主发 ANIM 0（设置页不能动画），阅读器也在这个包里，
     * 所以老机型（i.MX，没有一次性 SWIPE）和 KFB_SWIPE=2 的机型（只认 ANIM，不认 SWIPE）在自带阅读器里一直没有动画，
     * 微信读书里却有（#283）。阅读器在前台时按全局设置打开，离开时关掉。
     */
    private void animOn(boolean on) {
        if (!on) { HostLink.epd("ANIM 0"); return; }
        java.util.Map<String, String> cfg = HostLink.kv(HostLink.KFB + "settings");
        int m = HostLink.num(cfg, "KFB_ANIM_MODE", 0);
        if (m <= 0) return;
        HostLink.epd("ANIM " + m + " " + HostLink.num(cfg, "KFB_ANIM_DIR", 0) + " " + HostLink.num(cfg, "KFB_ANIM_STEPS", 3) + " " + HostLink.num(cfg, "KFB_ANIM_MIN", 50));
    }

    /**
     * 翻页动画（模式里的开关 = 宿主的 KFB_ANIM_MODE，全局）。显示桥只在“变化面积超过 KFB_ANIM_MIN（45%）”时才让控制器滑动；
     * 阅读器的一页字只有字形变了，行距大的页、章尾半页、标题页常常不到这个比例，所以开关打开也看不出区别（PW5 用户反馈“没效果”）。
     * 阅读器知道这一下就是翻页：开着动画时直接请显示桥把下一次变化滑进来（SWIPE 一次性，方向按翻页方向，步数用 KFB_ANIM_STEPS）。
     * 关着、或者宿主说这台机器不用硬件滑动（KFB_SWIPE=0，Kindle 2024）时什么都不发。
     */
    private void slideTurn(int dir) {
        java.util.Map<String, String> cfg = HostLink.kv(HostLink.KFB + "settings");
        int d = ReaderTurn.slideDir(HostLink.num(cfg, "KFB_ANIM_MODE", 0), "0".equals(cfg.get("KFB_SWIPE")), dir);
        if (d < 0) return;
        HostLink.epd("SWIPE " + d + " " + Math.max(1, Math.min(30, HostLink.num(cfg, "KFB_ANIM_STEPS", 12))));
    }

    /** 每翻一页调一次（dir 1 下一页 / -1 上一页）：跳转后读了 BACK_KEEP_TURNS 页，“返回”就收起。 */
    private void turned(int dir) {
        Perf.measure(content, dir > 0 ? "reader next" : "reader prev");
        flipCount(true);
        slideTurn(dir);
        if (jumpHistory.onPageTurn()) paintBackChip();
    }

    /** “转到”：目录、书签、按位置跳。 */
    private void gotoDialog() {
        final int total = isPdf ? pdfPages : pages.size();
        final List<String> items = new ArrayList<String>();
        final List<Runnable> acts = new ArrayList<Runnable>();
        if (!isPdf && toc.size() > 1) { items.add("目录（" + toc.size() + " 条）"); acts.add(new Runnable() { @Override public void run() { showToc(); } }); }
        final List<String> bms = bookmarks();
        if (!bms.isEmpty() && (!isPdf || total > 0)) { items.add("书签（" + bms.size() + " 个）"); acts.add(new Runnable() { @Override public void run() { bookmarkDialog(); } }); }
        if (!isPdf) {
            items.add("在书中搜索…");
            acts.add(new Runnable() { @Override public void run() { searchDialog(); } });
            items.add("笔记 / 高亮（" + bookNotes.size() + " 条）");
            acts.add(new Runnable() { @Override public void run() { notesDialog(); } });
            items.add(highlightMode ? "关闭划词高亮模式" : "开启划词高亮模式（点按即高亮）");
            acts.add(new Runnable() { @Override public void run() { toggleHighlightMode(); } });
        }
        if (isPdf && img != null && total > 0) {   // D2：页面缩略图、页码
            items.add("页面浏览（缩略图）"); acts.add(new Runnable() { @Override public void run() { ImageReaderUi.grid(ReaderActivity.this, img); } });
            items.add("跳到页码…"); acts.add(new Runnable() { @Override public void run() { ImageReaderUi.gotoPage(ReaderActivity.this, img); } });
        }
        if (total > 0) {
            items.add("开头"); acts.add(new Runnable() { @Override public void run() { jump(0); } });
            for (final int pc : new int[] { 10, 25, 50, 75, 90 }) {
                items.add("跳到 " + pc + "%"); acts.add(new Runnable() { @Override public void run() { jump(total * pc / 100); } });
            }
        }
        if (items.isEmpty()) {
            VeraToast.show(this, "正在排版分页，请稍候…");
            return;
        }
        if (total <= 0 && items.size() == 1) {
            acts.get(0).run();
            return;
        }
        if (path != null && path.length() > 0) { items.add("生成阅读小票（截至今天）"); acts.add(new Runnable() { @Override public void run() { progressTicket(); } }); }   // R61 / #459
        items.add(autoTurnSec > 0 ? L.f("自动翻页（每 {0} 秒）…", autoTurnSec) : L.t("自动翻页…")); acts.add(new Runnable() { @Override public void run() { autoTurnDialog(); } });
        // 经典风格没有方块菜单的“系统”页：开着 KOReader 进度同步时，两个手动按钮放在这里（走查 12-27：经典风格里找不到）
        if (KoSync.enabled(this) && path != null && path.length() > 0) {
            items.add("上传本书进度"); acts.add(new Runnable() { @Override public void run() { koManualPush(); } });
            items.add("拉取最新进度"); acts.add(new Runnable() { @Override public void run() { koManualPull(); } });
        }
        new VeraDialog.Builder(this).title("转到").items(items.toArray(new String[0]), new VeraDialog.OnPick() {
            @Override public void onPick(int which) { acts.get(which).run(); }
        }).negative("取消", null).show();
    }

    private void bookmarkDialog() {
        final List<String> bms = bookmarks();
        final List<String> keys = new ArrayList<String>();
        List<String> names = new ArrayList<String>();
        int total = isPdf ? pdfPages : pages.size();
        for (String k : bms) {
            if (total <= 0) {
                if (isPdf || parseTextBookmark(k) == null) continue;
                names.add(pendingBookmarkLabel(k));
                keys.add(k);
                continue;
            }
            int pg = bookmarkPage(k);
            if (pg < 0) continue;
            String label = "第 " + (pg + 1) + " 页 · " + ((pg + 1) * 100 / Math.max(1, total)) + "%";
            if (!isPdf && pg < pages.size()) {
                String t = pageText(pages.get(pg)).replace('\n', ' ').trim();
                label += "  " + (t.length() > 18 ? t.substring(0, 18) + "…" : t);
            }
            names.add(label);
            keys.add(k);
        }
        if (names.isEmpty()) { VeraToast.show(this, "正在排版分页，请稍候…"); return; }
        new VeraDialog.Builder(this).title("书签").items(names.toArray(new String[0]), new VeraDialog.OnPick() {
            @Override public void onPick(int which) { jumpBookmark(keys.get(which)); }
        }).negative("取消", null).show();
    }

    private void showText() {
        if (pages.isEmpty()) return;
        Page p = pages.get(Math.max(0, Math.min(pages.size() - 1, page)));
        applyStyle();
        String ch = chapters.get(p.chapter).text;
        preGen++;                       // 还没画完的预渲染不要了（翻得快时不和这一页抢 CPU）
        nextPageKey = pageKey(p);
        setPageText(styled(ch, p.start, p.end), ch, p.start, p.end);   // 没有要加的样式时 styled 就是这一页的字（不建 Spannable）
        if (!vertical) content.afterDraw = prerenderNext;
        paintProgress();
        if (blk && chromeVisible) paintBlocksTop();
        if (bookTitle.length() > 0 && !bookTitle.equals(String.valueOf(title.getText()))) title.setText(bookTitle);
        savePage();
        maybeShowHighlightHint();
    }

    private boolean hlHintChecked;
    private void markHighlightUsed() {
        hlHintChecked = true;
        if (!prefs().getBoolean("hl_hint_shown", false)) prefs().edit().putBoolean("hl_hint_shown", true).apply();
    }
    /** 首次打开文字书时的轻量引导提示（只弹一次，不弹窗不整屏刷新）。 */
    private void maybeShowHighlightHint() {
        if (hlHintChecked || isPdf) return;
        hlHintChecked = true;
        if (!bookNotes.isEmpty() || prefs().getBoolean("hl_hint_shown", false)) return;
        prefs().edit().putBoolean("hl_hint_shown", true).apply();
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (isFinishing() || destroyed || chromeVisible || hlPop != null) return;
                VeraToast.show(ReaderActivity.this, "长按正文即可高亮划线与批注，也可点底部「高亮笔记」查看和导出");
            }
        }, 1200);
    }

    // ------------------------------------------------------------------ 书内链接：注释弹出来看，目录类链接跳过去（带“返回”）

    private Chapter shownChap;
    private int shownStart;
    private final List<Link> shownLinks = new ArrayList<Link>();
    private final ReaderJump.History jumpHistory = new ReaderJump.History();
    private TextView backChip;

    /** 这一页上的链接交给正文控件画虚下划线、做点按判断。 */
    private void markLinks(String chapter, int start, int len) {
        Chapter c = null;
        if (provChapter != null && provChapter.text == chapter) c = provChapter;
        else for (Chapter x : chapters) if (x.text == chapter) { c = x; break; }
        shownChap = c; shownStart = start;
        shownLinks.clear();
        if (c == null || c.links.isEmpty()) { content.setLinks(null); return; }
        List<Integer> r = new ArrayList<Integer>();
        for (Link k : c.links) {
            if (k.end <= start || k.start >= start + len) continue;
            shownLinks.add(k);
            r.add(Math.max(0, k.start - start)); r.add(Math.min(len, k.end - start));
        }
        int[] a = new int[r.size()];
        for (int i = 0; i < a.length; i++) a[i] = r.get(i);
        content.setLinks(a);
    }

    private boolean followLinkAt() {
        if (isPdf || shownLinks.isEmpty()) return false;
        int[] loc = new int[2];
        contentLoc(loc);
        int i = content.linkAt(lastX - loc[0], lastY - loc[1], dp(16));
        if (i < 0 || i >= shownLinks.size()) return false;
        // 注释号那一行的上下边（窗口坐标）：注释框贴着这一行放，不切半行字
        noteLineTop = noteLineBot = -1;
        android.text.Layout l = content.getLayout();
        if (l != null) {
            int off = Math.max(0, Math.min(l.getText().length(), shownLinks.get(i).start - shownStart));
            int line = l.getLineForOffset(off), y0 = loc[1] + content.getExtendedPaddingTop();
            noteLineTop = y0 + l.getLineTop(line); noteLineBot = y0 + l.getLineBottom(line);
        }
        follow(shownLinks.get(i));
        return true;
    }

    private void follow(final Link k) {
        int hash = k.target.indexOf('#');
        final String entry = hash >= 0 ? k.target.substring(0, hash) : k.target;
        final String frag = hash >= 0 ? k.target.substring(hash + 1) : "";
        final String label = shownChap == null ? "" : shownChap.text.substring(Math.max(0, k.start), Math.min(shownChap.text.length(), k.end)).trim();
        int ci = -1;
        Chapter ch = null;
        for (int i = 0; i < chapters.size(); i++) if (entry.equals(chapters.get(i).entry)) { ci = i; ch = chapters.get(i); break; }
        if (ch == null && provChapter != null && entry.equals(provChapter.entry)) ch = provChapter;
        if (ch != null) {
            // 是注释就弹出注释的字；不是注释（目录、回链），或者取不出字，第一下就直接跳过去（不再弹一个只有“跳到注释处”的框）
            Epub.Note n = Epub.note(k, label, ch, frag);
            int[] info = frag.length() > 0 ? ch.ids.get(frag) : null;
            int off = info == null ? 0 : info[0];
            if (n != null) showNote(n, ci, off);
            else jumpTo(ci, off);
            return;
        }
        // 注释文件不在正文顺序里（或者整本还没读完）：单独读那一个文件，只弹出注释
        final File f = new File(path);
        new Thread(new Runnable() { @Override public void run() {
            Chapter c = null;
            try { c = Epub.loadChapter(f, entry); } catch (Throwable ignored) { }
            final Epub.Note n = Epub.note(k, label, c, frag);
            final boolean found = c != null;
            ui.post(new Runnable() { @Override public void run() {
                if (isDestroyed()) return;
                if (n != null) { showNote(n, -1, 0); return; }
                VeraToast.show(ReaderActivity.this, found ? "这个链接指向的内容不在正文里" : "这个链接指向的内容不在书里");
            } });
        } }, "reader-note").start();
    }

    // ------------------------------------------------------------------ 注释弹框（微信读书那样：点注释号，旁边出一个小框直接是注释的字）
    //
    // 不用对话框：对话框是另一个窗口，有暗化层、淡入淡出，墨水屏上按 DU 局部刷，框里的灰字和底下的正文叠在一起（KPW5 用户的视频）。
    // 现在是正文窗口里的一层：白底、黑框、黑字，没有阴影 / 透明 / 动画。出来前一刻和收起前一刻各给显示桥发一行
    // “H R x y w h”（display/epd.c：下一帧这一块每个像素用 REAGL 重刷），这一块整个刷干净，不留底下那页的残影。

    private FrameLayout notePop;
    private int noteLineTop = -1, noteLineBot = -1;
    private final int[] noteRect = new int[4];

    private void showNote(final Epub.Note n, final int ci, final int off) { showNote(n, ci, off, false); }

    private void showNote(final Epub.Note n, final int ci, final int off, final boolean tall) {
        closeNote(false);
        FrameLayout scrim = new FrameLayout(this);     // 整屏透明（画面不变，不刷屏）：点框外面收起，不翻页
        scrim.setClickable(true);
        scrim.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeNote(true); } });
        int W = pageRoot.getWidth() > 0 ? pageRoot.getWidth() : scrW();
        int H = pageRoot.getHeight() > 0 ? pageRoot.getHeight() : scrH();
        int side = dp(8), pad = dp(14), st = Math.max(2, dp(2)), gap = dp(30);   // 框比正文左右各宽出一点：盖住的行两头不露半个字
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setStroke(st, Color.BLACK);
        box.setBackground(bg);
        box.setPadding(pad + st, pad + st, pad + st, pad + st);
        box.setClickable(true);   // 点框里也收起
        box.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeNote(true); } });
        TextView tv = new TextView(this);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Math.max(15, textSize - 3));
        Fonts.apply(tv, false);
        tv.setTextColor(Color.BLACK);
        tv.setLineSpacing(0, Math.min(lineSpacing, 1.4f));
        tv.setIncludeFontPadding(true);
        // 框放在注释号那一行的下面（注释号在下半屏就放上面），最多占半屏；放不下就截断，出“全文”
        boolean below = lastY < 0 || lastY < H / 2f;
        // 框的上边 / 下边：注释号那一行的下面 / 上面（量不到行就按点的位置留一行的距离）
        int y = below ? (noteLineBot >= 0 ? noteLineBot + dp(4) : lastY < 0 ? H / 3 : (int) lastY + gap)
                      : (noteLineTop >= 0 ? noteLineTop - dp(4) : (int) lastY - gap);
        int room = tall ? H - 2 * dp(40) : below ? H - y - dp(12) : y - dp(12);
        room = Math.max(room, H / 4);
        if (!tall) room = Math.min(room, H / 2);
        int textW = W - 2 * side - 2 * (pad + st);
        int lineH = tv.getLineHeight();
        int btnH = dp(40);
        int maxLines = Math.max(2, (room - 2 * (pad + st)) / Math.max(1, lineH));
        android.text.StaticLayout sl = new android.text.StaticLayout(n.text, tv.getPaint(), Math.max(1, textW),
            android.text.Layout.Alignment.ALIGN_NORMAL, Math.min(lineSpacing, 1.4f), 0, true);
        boolean cut = sl.getLineCount() > maxLines;
        if (cut || n.more) maxLines = Math.max(2, (room - 2 * (pad + st) - btnH) / Math.max(1, lineH));
        cut = cut || n.more;
        if (sl.getLineCount() > maxLines) {   // 截在第 maxLines 行末尾，加“…”
            int end = sl.getLineEnd(maxLines - 1);
            tv.setText(n.text.substring(0, Math.max(0, Math.min(n.text.length(), end - 1))).trim() + "…");
        } else tv.setText(n.text);
        box.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (cut && (ci >= 0 && !pages.isEmpty() || !tall)) {
            TextView all = Ui.text(this, "全文 ›", 15, true);
            all.setTextColor(Color.BLACK);
            all.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            all.setPadding(dp(12), 0, 0, 0);
            all.setClickable(true);
            all.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                // 注释在正文里：跳过去看（带“‹ 返回第 N 页”）；不在正文里（单独的注释文件）：框拉高到差不多整屏
                if (ci >= 0 && !pages.isEmpty()) { closeNote(true); jumpTo(ci, off); }
                else { closeNote(true); showNote(n, ci, off, true); }
            } });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, btnH);
            lp.gravity = Gravity.END;
            box.addView(all, lp);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            tall ? Gravity.CENTER_VERTICAL : below ? Gravity.TOP : Gravity.BOTTOM);
        lp.leftMargin = side; lp.rightMargin = side;
        if (!tall) { if (below) lp.topMargin = y; else lp.bottomMargin = H - y; }
        scrim.addView(box, lp);
        notePop = scrim;
        final View fbox = box;
        // 第一帧画出去之前：量出框在屏幕上的位置，告诉显示桥这一块用闪刷
        box.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                fbox.getViewTreeObserver().removeOnPreDrawListener(this);
                int[] loc = new int[2];
                fbox.getLocationOnScreen(loc);
                int m = dp(4);
                noteRect[0] = Math.max(0, loc[0] - m); noteRect[1] = Math.max(0, loc[1] - m);
                noteRect[2] = fbox.getWidth() + 2 * m; noteRect[3] = fbox.getHeight() + 2 * m;
                if (rot != 0) { android.util.DisplayMetrics sdm = getResources().getDisplayMetrics(); noteRect[0] = 0; noteRect[1] = 0; noteRect[2] = sdm.widthPixels; noteRect[3] = sdm.heightPixels; }   // 横屏：框的屏幕位置转过了，整屏算
                epdClean();
                return true;
            }
        });
        pageRoot.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /**
     * 下一帧里注释框那一块整块重刷干净（display/epd.c 的 H 提示，500 ms 内的下一帧有效；没有显示桥就什么也不发生）。
     * 用 R（REAGL，FULL：这一块每个像素都重新驱动，16 级灰，不闪）：H 的 F 是整屏闪刷（force_full），每点一次注释整屏黑一下太重；
     * 桥自己翻页清残影用的也是 REAGL。4 位波形的 i.MX 机型上桥换成 GL16 FULL。
     */
    private void epdClean() {
        if (noteRect[2] <= 0 || noteRect[3] <= 0) return;
        HostLink.epd("H R " + noteRect[0] + " " + noteRect[1] + " " + noteRect[2] + " " + noteRect[3]);
    }

    /** 收起注释框。clean：框那一块再闪刷一次（框下面的正文露出来时不留框的残影）。 */
    private boolean closeNote(boolean clean) {
        if (notePop == null) return false;
        if (clean) epdClean();
        pageRoot.removeView(notePop);
        notePop = null;
        return true;
    }

    /** 跳到书里另一处，记下现在这一页：左下角出一个“返回”，点了回来。 */
    // ------------------------------------------------------------------ 书内搜索

    private String lastQuery = "";

    /** 书内全文搜索：输入关键词，在整本书的文字里找（最多 200 处），列出“第几页 · 前后文”，点一条跳过去（可“返回”）。 */
    private void searchDialog() {
        if (isPdf) { VeraToast.show(this, "PDF 暂不支持搜索"); return; }
        if (chapters.isEmpty()) { VeraToast.show(this, "还在读这本书，稍等一下再搜"); return; }
        final android.widget.EditText in = Ui.editText(this);
        in.setSingleLine(true);
        in.setHint(L.t("要找的字词"));
        in.setText(lastQuery);
        in.setSelection(lastQuery.length());
        new VeraDialog.Builder(this).title("在书中搜索").view(in)
            .negative("取消", null)
            .positive("搜索", new Runnable() { @Override public void run() {
                String q = String.valueOf(in.getText()).trim();
                if (q.length() == 0) return;
                lastQuery = q;
                runSearch(q);
            } }).show();
    }

    private void runSearch(final String q) {
        final List<Chapter> snap = new ArrayList<Chapter>(chapters);
        VeraToast.show(this, "正在搜索…");
        new Thread(new Runnable() { @Override public void run() {
            final List<int[]> hits = new ArrayList<int[]>();
            final List<String> labels = new ArrayList<String>();
            String ql = q.toLowerCase(Locale.ROOT);
            outer:
            for (int ci = 0; ci < snap.size(); ci++) {
                String t = snap.get(ci).text;
                if (t == null) continue;
                String tl = t.toLowerCase(Locale.ROOT);
                int from = 0;
                while (true) {
                    int at = tl.indexOf(ql, from);
                    if (at < 0) break;
                    hits.add(new int[] { ci, at });
                    int a = Math.max(0, at - 12), b = Math.min(t.length(), at + q.length() + 18);
                    String snip = (a > 0 ? "…" : "") + t.substring(a, b).replace('\n', ' ').trim() + (b < t.length() ? "…" : "");
                    labels.add(snip);
                    if (hits.size() >= 200) break outer;
                    from = at + Math.max(1, q.length());
                }
            }
            ui.post(new Runnable() { @Override public void run() {
                if (isFinishing() || destroyed) return;
                if (hits.isEmpty()) { VeraToast.show(ReaderActivity.this, "书里没有找到“" + q + "”"); return; }
                String[] names = new String[hits.size()];
                for (int i = 0; i < names.length; i++) {
                    int[] h = hits.get(i);
                    String where = pages.isEmpty() ? "" : "第 " + (pageAt(h[0], h[1]) + 1) + " 页 · ";
                    names[i] = where + labels.get(i);
                }
                new VeraDialog.Builder(ReaderActivity.this).title("“" + q + "”  共 " + hits.size() + (hits.size() >= 200 ? "+" : "") + " 处")
                    .items(names, new VeraDialog.OnPick() { @Override public void onPick(int which) {
                        int[] h = hits.get(which);
                        jumpTo(h[0], h[1]);
                    } })
                    .negative("关闭", null).show();
            } });
        } }, "reader-search").start();
    }

    private void jumpTo(int ci, int off) {
        if (ci < 0) return;
        if (pages.isEmpty()) { VeraToast.show(this, "还在分页，稍等一下再点"); return; }
        int to = pageAt(ci, off);
        if (to == page) return;
        pushBack(page);
        page = to;
        noteReadTurn(0);
        showText();
        paintBackChip();
    }

    /**
     * 翻页器 / 按键翻页（蓝牙翻页器经宿主 vdbtkeys 映射成 音量± / PageUp·Down / 方向键，见 BT_PT_MAP；宿主的轻点手势也可以发音量-）：
     * 以前内置阅读器不认这些键，翻页器在这里没用。下一页：音量-、PageDown、→、↓、空格；上一页：音量+、PageUp、←、↑。
     * 音量键整个吃掉（不弹系统音量条）。按住不放的自动重复不算（墨水屏上连翻几页看不清）。
     */
    private static int keyDir(int code) {
        switch (code) {
        case android.view.KeyEvent.KEYCODE_VOLUME_DOWN: case android.view.KeyEvent.KEYCODE_PAGE_DOWN: case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
        case android.view.KeyEvent.KEYCODE_DPAD_DOWN: case android.view.KeyEvent.KEYCODE_SPACE: case android.view.KeyEvent.KEYCODE_MEDIA_NEXT:
            return 1;
        case android.view.KeyEvent.KEYCODE_VOLUME_UP: case android.view.KeyEvent.KEYCODE_PAGE_UP: case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
        case android.view.KeyEvent.KEYCODE_DPAD_UP: case android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            return -1;
        }
        return 0;
    }

    @Override public boolean onKeyDown(int keyCode, android.view.KeyEvent event) {
        int d = keyDir(keyCode);
        if (d == 0) return super.onKeyDown(keyCode, event);
        if (notePop != null) { if (event.getRepeatCount() == 0) closeNote(true); return true; }   // 翻页键先收起注释框
        if (hlPop != null) { if (event.getRepeatCount() == 0) closeHighlightBar(); return true; }
        if (event.getRepeatCount() == 0) {
            Perf.start = event.getDownTime();
            if (chromeVisible) toggleChrome();
            if (d > 0) next(); else prev();
        }
        return true;
    }

    @Override public boolean onKeyUp(int keyCode, android.view.KeyEvent event) {
        return keyDir(keyCode) != 0 || super.onKeyUp(keyCode, event);
    }

    @Override public void onBackPressed() {
        if (closeHighlightBar()) return;
        if (closeNote(true)) return;
        if (highlightMode) { highlightMode = false; hlModeBadge(); VeraToast.show(this, "已退出划词高亮模式"); return; }
        // 菜单开着时返回 = 收起菜单回到正文，不退出这本书（#282）
        if (blk && sheetOpen >= 0) { openSheet(-1); return; }
        if (chromeVisible) { toggleChrome(); return; }
        if (jumpHistory.backKey() && !chromeVisible) { goBack(); return; }
        super.onBackPressed();
    }

    private void goBack() {
        int total = isPdf ? pdfPages : pages.size();
        int to = jumpHistory.popChip(total);
        if (to < 0) return;
        applyBackPage(to);
    }

    private void goBackFromMenu() {
        int total = isPdf ? pdfPages : pages.size();
        int to = jumpHistory.popMenu(total);
        if (to < 0) { VeraToast.show(this, "暂无跳前位置"); return; }
        applyBackPage(to);
    }

    private void applyBackPage(int to) {
        page = to;
        if (chromeVisible) toggleChrome();
        if (isPdf) showPdf(page); else showText();
        paintBackChip();
        paintQuickBar();
    }

    private void paintBackChip() {
        if (backChip == null) {
            // 放在页脚正中（左右是“本章还剩”和页码，中间空着），不盖正文的最后一行
            backChip = Ui.text(this, "‹ 返回", 14, true);
            backChip.setTextColor(Color.BLACK);
            backChip.setBackground(Blocks.plain(this));
            int st = Blocks.stroke(this);
            backChip.setPadding(dp(14) + st, dp(3) + st, dp(14) + st, dp(3) + st);
            backChip.setClickable(true);
            backChip.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { goBack(); } });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = dp(2);
            ((FrameLayout) content.getParent()).addView(backChip, lp);
        }
        int chipTarget = jumpHistory.peekChip();
        int vis = chipTarget < 0 ? View.GONE : View.VISIBLE;
        if (chipTarget >= 0) {
            String t = L.f("‹ 返回第 {0} 页", chipTarget + 1);
            if (!t.contentEquals(backChip.getText())) backChip.setText(t);
        }
        if (backChip.getVisibility() != vis) backChip.setVisibility(vis);
    }

    /** 正文换成这一页；两端对齐时要知道这一页最后一行后面这一段是不是还没完（没完的话最后一行也拉满）。 */
    private void setPageText(CharSequence t, String chapter, int start, int end) {
        ReaderPerf.mark("prep");
        content.setPageKey(nextPageKey);
        nextPageKey = "";
        shownChars = Math.max(0, end - start);
        closeHighlightBar();
        Epub.Img im = start < chapter.length() && chapter.charAt(start) == Epub.IMG ? imgOf(chapter, start) : null;
        if (im != null) { showImage(im); content.setLinks(null); content.setHighlights(null); content.setText(""); return; }
        hideImage();
        content.setContinues(continuesAfter(chapter, start, end));
        if (vertical) {
            Geometry g = geometry();
            content.setVertical(true, g.w, g.h, g.lineSpacing, g.indentChars, start == 0 || chapter.charAt(start - 1) == '\n');
            content.setLinks(null); content.setHighlights(null);
            shownChapIdx = -1;
        } else {
            content.setVertical(false, 0, 0, 0, 0, false);
            markLinks(chapter, start, t.length());
            markHighlights(chapter, start, t.length());
        }
        CharSequence zt = Zh.convert(this, t, zhMode);
        ReaderPerf.mark("marks");
        content.setText(zt);
        ReaderPerf.ready("setText");
    }

    /** 这一页最后一行之后这一段还没完（JustifiedText.setContinues）。 */
    private static boolean continuesAfter(String chapter, int start, int end) {
        int i = start + trimEnd(chapter.substring(start, Math.min(chapter.length(), Math.max(start, end)))).length();
        while (i < chapter.length() && (chapter.charAt(i) == ' ' || chapter.charAt(i) == '\t')) i++;
        return i < chapter.length() && chapter.charAt(i) != '\n' && chapter.charAt(i) != '\r';
    }

    // ------------------------------------------------------------------ 下一页预渲染（perf/reader，见 JustifiedText.drawPre）

    /** 下一次 setPageText 显示的是哪一页（showText 设；别的路径显示的临时页、插图页是空串 = 不用预渲染）。 */
    private String nextPageKey = "";
    private int preGen;
    private final android.graphics.Bitmap[] preBufs = new android.graphics.Bitmap[2];
    private final java.util.concurrent.ExecutorService preWorker = java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
        @Override public Thread newThread(final Runnable r) {
            return new Thread(new Runnable() { @Override public void run() {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);   // 让着主线程和显示桥
                r.run();
            } }, "reader-prerender");
        }
    });

    /** 页 + 影响这一页文字和样式的设置（控件本身的设置由 JustifiedText.stateSig 另外比）。 */
    private String pageKey(Page p) {
        return p.chapter + ":" + p.start + ":" + p.end + "|" + effIndent() + "|" + paraSpacing + "|" + zhMode + "|" + textSize + "|" + align + styleKey();
    }

    /** 临时页（整本还没分完页）的页签名：章节文字按对象认（同一章同一个 String）。 */
    private String provKey(String text, int start, int end) {
        return "p" + System.identityHashCode(text) + ":" + start + ":" + end + "|" + effIndent() + "|" + paraSpacing + "|" + zhMode + "|" + textSize + "|" + align + styleKey();
    }

    /** R41 / R51 的开关与章节标题样式（换了参数同一页画出来不一样，预渲染的不能用）。 */
    private String styleKey() { return vertical ? "" : ReaderStyle.sig(richOn, chapHead, chapHead && dropCap, chapSize, chapAlign, chapLine); }

    /** 能不能预渲染 c 的 [start, end)：插图页、有行内图、有链接、有高亮的页照常画。 */
    private boolean plainRange(Chapter c, int ci, int start, int end) {
        String ch = c.text;
        if (start >= ch.length() || ch.charAt(start) == Epub.IMG || InlineImage.has(ch, start, end)) return false;
        for (Link k : c.links) if (k.end > start && k.start < end) return false;
        for (BookNotes.Entry e : bookNotes) if (e.chapter == ci && e.end > start && e.start < end) return false;
        return true;
    }

    /** 这一页画完以后（JustifiedText.afterDraw）：后台把下一页画好。 */
    private final Runnable prerenderNext = new Runnable() { @Override public void run() { prerender(page + 1); } };

    private boolean canPrerender() {
        return !destroyed && !isFinishing() && resumedNow && !isPdf && !vertical && !ReaderPerf.noPrerender && content.getVisibility() == View.VISIBLE
            && content.getWidth() > 0 && content.getHeight() > 0;
    }

    private void prerender(int n) {
        if (!canPrerender()) return;
        if (pages.isEmpty()) { prerenderProv(); return; }
        if (n < 0 || n >= pages.size()) return;
        Page p = pages.get(n);
        Chapter c = chapters.get(p.chapter);
        if (p.start < c.text.length() && c.text.charAt(p.start) == Epub.IMG) {
            Epub.Img im = c.imgAt(p.start);
            if (im != null) prefetchImage(im);
            return;
        }
        if (!plainRange(c, p.chapter, p.start, p.end)) return;
        CharSequence t = styled(c.text, p.start, p.end);
        renderShadow(t, continuesAfter(c.text, p.start, p.end), pageKey(p), ++preGen);
    }

    /**
     * 整本还没分完页时（大 TXT 第一次打开要好几分钟）：下一页从哪儿到哪儿也在后台先排好（next() 里对得上就不用在主线程上排），
     * 再把它画好。排的是同一个 pageEnd、同一套排版（签名、字体名、章节断点都一样才用），结果和翻页时当场排的一样。
     */
    private int[] provNext;
    private String provNextText, provNextSig;

    private String provSig(Geometry g) { return g.sig + "|" + fontName + "|" + System.identityHashCode(brAt); }

    private void prerenderProv() {
        if (provChapter == null || provPending != 0) return;
        final Chapter c = provChapter;
        final int ci = provIndex;
        final String text = c.text;
        final int start = skipBreaks(text, provEnd);
        if (start >= text.length()) return;                 // 这一章完了：下一章的第一页照常排
        final Geometry g = geometry();
        final String sig = provSig(g);
        final int gen = ++preGen;
        preWorker.execute(new Runnable() { @Override public void run() {
            if (gen != preGen || destroyed) return;
            final int end;
            try { end = pageEnd(text, start, g); } catch (Throwable e) { return; }
            ui.post(new Runnable() { @Override public void run() {
                if (gen != preGen || destroyed || provChapter != c || !pages.isEmpty() || !sig.equals(provSig(geometry()))) return;
                provNext = new int[] { start, end }; provNextText = text; provNextSig = sig;
                if (!canPrerender() || !plainRange(c, ci, start, end)) return;
                renderShadow(styled(text, start, end), continuesAfter(text, start, end), provKey(text, start, end), gen);
            } });
        } });
    }

    /** 临时页往后翻：后台排好的下一页对得上就用它的终点，否则当场排。 */
    private int provNextEnd(String text, int start, Geometry g) {
        int[] pn = provNext;
        provNext = null;
        if (pn != null && pn[0] == start && provNextText == text && provSig(g).equals(provNextSig)) return pn[1];
        return pageEnd(text, start, g);
    }

    /** 主线程：照正文控件的样子建一个不上屏的 JustifiedText；后台线程排版、画进 ALPHA_8 位图，交回主线程。 */
    private void renderShadow(CharSequence t, boolean continues, String key, final int gen) {
        final int w = content.getWidth(), h = content.getHeight();
        long t0 = SystemClock.uptimeMillis();
        final JustifiedText sh = new JustifiedText(this);
        sh.offscreen = true;
        sh.setTypeface(content.getTypeface());
        sh.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, content.getTextSize());
        android.text.TextPaint cp = content.getPaint(), sp = sh.getPaint();
        sp.setFlags(cp.getFlags()); sp.setFakeBoldText(cp.isFakeBoldText()); sp.setStyle(cp.getStyle()); sp.setStrokeWidth(cp.getStrokeWidth());
        sp.setTextScaleX(cp.getTextScaleX()); sp.setLetterSpacing(cp.getLetterSpacing());
        sh.setLineSpacing(content.getLineSpacingExtra(), content.getLineSpacingMultiplier());
        sh.setBreakStrategy(content.getBreakStrategy());
        sh.setHyphenationFrequency(content.getHyphenationFrequency());
        sh.setIncludeFontPadding(content.getIncludeFontPadding());
        sh.setPadding(content.getPaddingLeft(), content.getPaddingTop(), content.getPaddingRight(), content.getPaddingBottom());
        sh.setGravity(content.getGravity());
        sh.setTextColor(content.getCurrentTextColor());
        sh.setJustify(content.justify());
        sh.setContinues(continues);
        sh.setPageKey(key);
        sh.setText(Zh.convert(this, t, zhMode));
        android.graphics.Bitmap cur = content.prerendered();
        final int slot = preBufs[0] != cur ? 0 : 1;
        android.graphics.Bitmap b0 = preBufs[slot];
        final android.graphics.Bitmap reuse = b0 != null && !b0.isRecycled() && b0.getWidth() == w && b0.getHeight() == h ? b0 : null;
        final long tUi = SystemClock.uptimeMillis() - t0;
        preWorker.execute(new Runnable() { @Override public void run() {
            if (gen != preGen || destroyed) return;
            try {
                long t1 = SystemClock.uptimeMillis();
                sh.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
                sh.layout(0, 0, w, h);
                if (gen != preGen || destroyed) return;     // 排版的工夫里读者已经翻走了：不画了，CPU 让给新的一页
                final android.graphics.Bitmap b = reuse != null ? reuse : android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ALPHA_8);
                b.eraseColor(0);
                sh.draw(new Canvas(b));
                final String sig = sh.stateSig();
                ReaderPerf.log("prerender: ui " + tUi + " ms, background " + (SystemClock.uptimeMillis() - t1) + " ms");
                ui.post(new Runnable() { @Override public void run() {
                    if (gen != preGen || destroyed) return;
                    preBufs[slot] = b;
                    content.setPrerendered(b, sig);
                } });
            } catch (Throwable e) { android.util.Log.w("VeraHome", "reader: prerender " + e); }
        } });
    }

    // ------------------------------------------------------------------ 高亮与笔记（长按或划词模式选中段落/句子，JSON 持久化 + Markdown 导出）

    private final List<BookNotes.Entry> bookNotes = new ArrayList<BookNotes.Entry>();
    private final List<BookNotes.Entry> shownNotes = new ArrayList<BookNotes.Entry>();
    private int shownChapIdx = -1;
    private int shownPageLen;
    private int selStart = -1, selEnd = -1;
    /** 长按后手指还按着：拖动改选中范围（锚点 = 长按选中的那一句），抬起再出操作栏。 */
    private boolean selDragging, selMoved;
    private int selAnchorS = -1, selAnchorE = -1;
    private long selDragDrawn;
    /** 长按时手指下那个字在本页文字里的位置（查字典从这里开始取词，#293）。 */
    private int lookupOff = -1;
    private boolean highlightMode;
    private FrameLayout hlPop;

    private int chapterIndexOf(String chapterText) {
        if (provChapter != null && provChapter.text == chapterText && provIndex >= 0) return provIndex;
        for (int i = 0; i < chapters.size(); i++) if (chapters.get(i).text == chapterText) return i;
        if (!pages.isEmpty() && page >= 0 && page < pages.size()) return pages.get(page).chapter;
        return 0;
    }

    private void markHighlights(String chapter, int start, int len) {
        shownChapIdx = chapterIndexOf(chapter);
        shownPageLen = len;
        refreshPageHighlights();
    }

    private void refreshPageHighlights() {
        shownNotes.clear();
        if (isPdf || shownChapIdx < 0 || shownPageLen <= 0) { content.setHighlights(null); return; }
        List<Integer> arr = new ArrayList<Integer>();
        for (BookNotes.Entry e : bookNotes) {
            if (e.chapter != shownChapIdx) continue;
            if (e.end <= shownStart || e.start >= shownStart + shownPageLen) continue;
            shownNotes.add(e);
            arr.add(Math.max(0, e.start - shownStart));
            arr.add(Math.min(shownPageLen, e.end - shownStart));
            arr.add(JustifiedText.HL_SAVED | (e.hasNote() ? JustifiedText.HL_NOTE : 0));
        }
        if (selStart >= 0 && selEnd > selStart) {
            arr.add(selStart);
            arr.add(Math.min(shownPageLen, selEnd));
            arr.add(JustifiedText.HL_SEL);
        }
        if (arr.isEmpty()) { content.setHighlights(null); return; }
        int[] a = new int[arr.size()];
        for (int i = 0; i < a.length; i++) a[i] = arr.get(i);
        content.setHighlights(a);
    }

    private boolean tapHighlightAt() {
        if (isPdf || shownNotes.isEmpty()) return false;
        int[] loc = new int[2];
        contentLoc(loc);
        int idx = content.highlightAt(lastX - loc[0], lastY - loc[1], dp(10));
        if (idx < 0 || idx >= shownNotes.size()) return false;
        showHighlightBar(shownNotes.get(idx), -1, -1, false, lastY);
        return true;
    }

    private boolean selectTextAt(float rawX, float rawY, boolean wholeParagraph) {
        if (isPdf || shownChapIdx < 0) return false;
        CharSequence cs = content.getText();
        if (cs == null || cs.length() == 0) return false;
        int[] loc = new int[2];
        contentLoc(loc);
        int off = content.offsetAt(rawX - loc[0], rawY - loc[1]);
        if (off < 0) return false;
        String pageStr = cs.toString();
        int snapped = ReaderHighlight.snapOffset(pageStr, off);
        if (snapped < 0) return false;
        lookupOff = snapped;
        int[] bounds = ReaderHighlight.initialBounds(pageStr, snapped, wholeParagraph);
        if (bounds == null || bounds[1] <= bounds[0]) return false;
        markHighlightUsed();
        selStart = bounds[0];
        selEnd = bounds[1];
        refreshPageHighlights();
        // 如果选中范围已经存在高亮，直接打开该高亮的操作栏
        int absS = shownStart + selStart, absE = shownStart + selEnd;
        for (BookNotes.Entry e : shownNotes) {
            if (e.start < absE && e.end > absS) {
                selStart = selEnd = -1;
                refreshPageHighlights();
                showHighlightBar(e, -1, -1, false, rawY);
                return true;
            }
        }
        if (!selDragging) showHighlightBar(null, selStart, selEnd, wholeParagraph, rawY);
        return true;
    }

    /** 拖动选择：手指一动，选中范围就是“按下的那个字”到“手指这个字”之间（可以比一整句短，#369）；英文两头对齐到整个词。 */
    private boolean selDragTo(float x, float y, boolean force) {
        int[] loc = new int[2];
        contentLoc(loc);
        int off = content.offsetAt(x - loc[0], y - loc[1]);
        CharSequence cs = content.getText();
        if (off < 0 || cs == null) return false;
        int n = cs.length();
        int ns = selAnchorS, ne = selAnchorE;
        int p = lookupOff;
        if (p >= 0 && p < n && off != p) {
            String t = cs.toString();
            int a = Math.min(p, off), b = Math.max(p, off);
            ns = ReaderHighlight.isWordChar(t.charAt(a)) ? ReaderHighlight.wordBounds(t, a)[0] : a;
            ne = ReaderHighlight.isWordChar(t.charAt(b)) ? ReaderHighlight.wordBounds(t, b)[1] : Math.min(n, b + 1);
        } else if (off < selAnchorS) ns = off;
        else if (off >= selAnchorE) ne = Math.min(n, off + 1);
        if (ns == selStart && ne == selEnd) return false;
        selStart = ns; selEnd = ne; selMoved = true;
        long now = SystemClock.uptimeMillis();
        if (force || now - selDragDrawn > 180) { selDragDrawn = now; refreshPageHighlights(); }   // 墨水屏：拖得快时别每个字都重画
        return true;
    }

    /** 查字典（#293）：后台读用户放进来的 StarDict 词典，查到了弹窗显示。 */
    /** barY >= 0：长按直接查（#647），查不到或没有词典时改出高亮菜单，不让这次长按落空。 */
    private void lookupWord(final String page, final int at, final float barY) {
        final int s0 = selStart, e0 = selEnd;
        new Thread(new Runnable() { @Override public void run() {
            Ui.lowPriority();
            final List<Dict.Book> books = Dict.books();
            final List<Dict.Hit> hits = books.isEmpty() ? null : Dict.lookup(books, page, at, true);
            final String why = books.isEmpty() ? Dict.why() : null;   // Kindle 书库那个目录走 FUSE，别在主线程列
            runOnUiThread(new Runnable() { @Override public void run() {
                if (isFinishing()) return;
                if (barY >= 0) {
                    if (selStart != s0 || selEnd != e0 || hlPop != null) return;   // 等释义时翻页了 / 又选了别的
                    if (hits == null || hits.isEmpty()) {
                        showHighlightBar(null, s0, e0, false, barY);
                        VeraToast.show(ReaderActivity.this, books.isEmpty() ? "还没有词典" : Dict.noHit());
                        return;
                    }
                    closeHighlightBar();
                }
                if (books.isEmpty()) {
                    new VeraDialog.Builder(ReaderActivity.this).title("还没有词典").message(why).negative("知道了", null).show();
                    return;
                }
                if (hits == null || hits.isEmpty()) { VeraToast.show(ReaderActivity.this, Dict.noHit()); return; }
                StringBuilder sb = new StringBuilder();
                for (Dict.Hit h : hits) {
                    if (sb.length() > 0) sb.append("\n\n");
                    String t = h.text.length() > 1500 ? h.text.substring(0, 1500) + "…" : h.text;
                    sb.append("【").append(h.word).append("】").append(books.size() > 1 ? "  " + h.book : "").append('\n').append(t);
                }
                // 生词本（R2）：查到的第一个（最长的）词连同这一句、书名一起记下，以后按遗忘曲线复习
                final String vw = hits.get(0).word;
                final boolean had = Vocab.has(ReaderActivity.this, vw);
                new VeraDialog.Builder(ReaderActivity.this).title("查词").message(sb.toString())
                    .positive(had ? "已在生词本" : "加入生词本", new Runnable() { @Override public void run() {
                        String ctx = "";
                        int[] sb2 = BookNotes.sentenceBounds(page, Math.max(0, Math.min(page.length() - 1, at)));
                        if (sb2 != null && sb2[1] > sb2[0]) ctx = page.substring(sb2[0], sb2[1]).replace('\n', ' ').trim();
                        boolean added = Vocab.add(ReaderActivity.this, vw, ctx, bookTitle);
                        VeraToast.show(ReaderActivity.this, added ? "已加入生词本：" + vw + "（首页“生词复习”卡片 / 我的 › 生词本）" : "“" + vw + "”已经在生词本里");
                    } })
                    .negative("关闭", null).show();
            } });
        } }, "dict").start();
    }

    /** 词典顺序（#648）：点哪本，哪本排到最前。 */
    private void dictOrderDialog() {
        new Thread(new Runnable() { @Override public void run() {
            final List<Dict.Book> books = Dict.books();
            final String why = books.isEmpty() ? Dict.why() : null;
            runOnUiThread(new Runnable() { @Override public void run() {
                if (isFinishing()) return;
                if (books.isEmpty()) new VeraDialog.Builder(ReaderActivity.this).title("还没有词典").message(why).negative("知道了", null).show();
                else dictOrderDialog(books);
            } });
        } }, "dict-order").start();
    }
    private void dictOrderDialog(final List<Dict.Book> books) {
        String[] names = new String[books.size()];
        for (int i = 0; i < names.length; i++) names[i] = (i + 1) + ". " + books.get(i).name;
        new VeraDialog.Builder(this).title("词典顺序").message("查词时按这个先后显示。点一本，把它排到最前。")
            .items(names, new VeraDialog.OnPick() { @Override public void onPick(int i) {
                if (i == 0) return;
                try { dictOrderDialog(Dict.moveFirst(books, i, new java.io.File(Dict.ORDER))); }
                catch (Throwable t) { VeraToast.show(ReaderActivity.this, "没保存成功，请再试一次"); }
            } }).negative("关闭", null).show();
    }

    private boolean closeHighlightBar() {
        boolean had = hlPop != null || selStart >= 0;
        if (hlPop != null && pageRoot != null) pageRoot.removeView(hlPop);
        hlPop = null;
        if (selStart >= 0 || selEnd >= 0) {
            selStart = selEnd = -1;
            refreshPageHighlights();
        }
        return had;
    }

    private void showHighlightBar(final BookNotes.Entry existing, final int lStart, final int lEnd, final boolean isPara, final float tapY) {
        if (pageRoot == null) return;
        if (hlPop != null) { pageRoot.removeView(hlPop); hlPop = null; }
        final String quote;
        if (existing != null) quote = existing.text;
        else {
            CharSequence cs = content.getText();
            if (cs == null || lStart < 0 || lEnd <= lStart || lEnd > cs.length()) return;
            quote = cs.subSequence(lStart, lEnd).toString().trim();
        }
        if (quote.isEmpty()) return;

        FrameLayout scrim = new FrameLayout(this);
        scrim.setClickable(true);
        scrim.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeHighlightBar(); } });

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setStroke(dp(2), Color.BLACK);
        // 圆角和别处的卡片、对话框同一套（走查 12-23 v42：长按选字的工具条是直角，别处都是圆角）
        bg.setCornerRadius(Blocks.radius(this));
        box.setBackground(bg);
        box.setClickable(true);

        String preview = quote.replace('\n', ' ');
        if (preview.length() > 64) preview = preview.substring(0, 64) + "…";
        TextView qv = Ui.text(this, "「" + preview + "」", 14, true);
        qv.setMaxLines(2);
        qv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        box.addView(qv);

        if (existing != null && existing.hasNote()) {
            TextView nv = Ui.text(this, "笔记：" + existing.note, 14, false);
            nv.setPadding(0, dp(6), 0, 0);
            nv.setMaxLines(4);
            nv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            box.addView(nv);
        }

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, dp(10), 0, 0);

        if (existing == null) {
            btns.addView(hlBtn("高亮", true, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    saveNewHighlight(lStart, lEnd, quote, "");
                    closeHighlightBar();
                    VeraToast.show(ReaderActivity.this, "已添加高亮");
                }
            }), hlBtnLp(false));
            btns.addView(hlBtn("批注", false, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    closeHighlightBar();
                    editNoteDialog(null, lStart, lEnd, quote);
                }
            }), hlBtnLp(true));
            btns.addView(hlBtn("复制", false, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    copyText(quote);
                    closeHighlightBar();
                }
            }), hlBtnLp(true));
            box.addView(btns);

            CharSequence curCs = content.getText();
            String pageStr = curCs == null ? "" : curCs.toString();
            boolean canSent = ReaderHighlight.canExpandToSentence(pageStr, lStart, lEnd);
            boolean canPara = !isPara && ReaderHighlight.canExpandToParagraph(pageStr, lStart, lEnd);
            boolean canLookup = lookupOff >= lStart && lookupOff < lEnd;
            if (canSent || canPara || canLookup) {
                LinearLayout row2 = new LinearLayout(this);
                row2.setOrientation(LinearLayout.HORIZONTAL);
                row2.setPadding(0, dp(8), 0, 0);
                if (canSent) {
                    row2.addView(hlBtn("选整句", false, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            CharSequence cs = content.getText();
                            if (cs == null) return;
                            int[] sb = ReaderHighlight.sentenceBounds(cs.toString(), (lStart + lEnd) / 2);
                            if (sb != null && (sb[0] != lStart || sb[1] != lEnd)) {
                                selStart = sb[0]; selEnd = sb[1];
                                refreshPageHighlights();
                                showHighlightBar(null, selStart, selEnd, false, tapY);
                            } else VeraToast.show(ReaderActivity.this, "已是整句");
                        }
                    }), hlBtnLp(row2.getChildCount() > 0));
                }
                if (canPara) {
                    row2.addView(hlBtn("选整段", false, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            CharSequence cs = content.getText();
                            if (cs == null) return;
                            int[] pb = ReaderHighlight.paragraphBounds(cs.toString(), (lStart + lEnd) / 2);
                            if (pb != null && (pb[0] != lStart || pb[1] != lEnd)) {
                                selStart = pb[0]; selEnd = pb[1];
                                refreshPageHighlights();
                                showHighlightBar(null, selStart, selEnd, true, tapY);
                            } else VeraToast.show(ReaderActivity.this, "已是整段");
                        }
                    }), hlBtnLp(row2.getChildCount() > 0));
                }
                if (canLookup) {
                    final int at = lookupOff;
                    row2.addView(hlBtn("查词", false, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            CharSequence cs = content.getText();
                            closeHighlightBar();
                            if (cs != null) lookupWord(cs.toString(), at, -1);
                        }
                    }), hlBtnLp(row2.getChildCount() > 0));
                }
                box.addView(row2);
            }
        } else {
            btns.addView(hlBtn(existing.hasNote() ? "改批注" : "写批注", true, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    closeHighlightBar();
                    editNoteDialog(existing, -1, -1, existing.text);
                }
            }), hlBtnLp(false));
            btns.addView(hlBtn("复制", false, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    copyText(existing.hasNote() ? existing.text + "\n笔记：" + existing.note : existing.text);
                    closeHighlightBar();
                }
            }), hlBtnLp(true));
            btns.addView(hlBtn("删除高亮", false, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    deleteHighlight(existing);
                    closeHighlightBar();
                    VeraToast.show(ReaderActivity.this, "已删除高亮");
                }
            }), hlBtnLp(true));
            box.addView(btns);
        }

        int ph = pageRoot.getHeight();
        boolean placeTop = ph > 0 && tapY > ph * 0.55f;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            placeTop ? Gravity.TOP : Gravity.BOTTOM);
        lp.leftMargin = dp(16); lp.rightMargin = dp(16);
        if (placeTop) lp.topMargin = dp(36); else lp.bottomMargin = dp(36);
        scrim.addView(box, lp);
        hlPop = scrim;
        pageRoot.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private TextView hlBtn(String text, boolean primary, View.OnClickListener l) {
        TextView t = Ui.text(this, text, 15, primary);
        t.setGravity(Gravity.CENTER);
        t.setMinimumHeight(dp(44));
        t.setPadding(dp(8), dp(10), dp(8), dp(10));
        t.setBackground(Ui.frame(this, primary));   // 和别处按钮同一个外形（胶囊 / 圆角），不再是直角框
        t.setTextColor(primary ? Color.WHITE : Color.BLACK);
        t.setClickable(true);
        t.setOnClickListener(l);
        Ui.fast(t);
        return t;
    }

    private LinearLayout.LayoutParams hlBtnLp(boolean gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        if (gap) lp.leftMargin = dp(8);
        return lp;
    }

    private void saveNewHighlight(int lStart, int lEnd, String quote, String note) {
        int absS = shownStart + lStart, absE = shownStart + lEnd;
        long now = System.currentTimeMillis();
        String id = shownChapIdx + ":" + absS + ":" + absE + ":" + now;
        bookNotes.add(new BookNotes.Entry(id, shownChapIdx, absS, absE, quote, note, now));
        persistBookNotes(false);
        refreshPageHighlights();
        paintQuickBar();
    }

    /**
     * 读到最后一页：第一次读完这本书时发一张读书票（Journal.finish）。只翻到末尾看一眼的不算：这本书在内置阅读器里
     * 至少读过 10 分钟（加上这一次还没记账的时间）。
     */
    private boolean finishChecked = false;
    private void maybeFinished() {
        if (finishChecked || path == null) return;
        long ms = Journal.bookMs(this, path, bookTitle, "") + (tracker == null ? 0 : tracker.pendingMs());
        if (ms < 10 * 60_000L) return;
        finishChecked = true;
        recordReading();   // 先把这一段记上，票上的时长才是全的
        String quote = bookNotes.isEmpty() ? "" : bookNotes.get(0).text;
        final int no = Journal.finish(this, path, bookTitle, "", quote);
        if (no <= 0) return;
        prefs().edit().putBoolean("d:" + path, true).apply();
        Journal.check(getApplicationContext());
        ui.postDelayed(new Runnable() { @Override public void run() {
            if (isFinishing() || destroyed) return;
            new VeraDialog.Builder(ReaderActivity.this)
                .title("读完了")
                .message("《" + (bookTitle.length() > 0 ? bookTitle : new File(path).getName()) + "》读完了，这是你的第 " + no + " 张读书票。")
                .negative("好", null)
                .positive("看看读书票", new Runnable() { @Override public void run() {
                    startActivity(new android.content.Intent(ReaderActivity.this, JournalActivity.class).putExtra("ticket", no));
                } })
                .show();
        } }, 600);
    }

    /**
     * R61 / #459：截至今天的阅读小票。先把计时器攒着的这一段记上（票上的时长才是全的），读到哪页也记一下，
     * 再按阅读档案出票；一点记录都没有时 JournalActivity.openProgress 自己提示。
     */
    private void progressTicket() {
        if (path == null) return;
        recordReading();
        int total = isPdf ? pdfPages : pages.size();
        if (total > 0) try { Journal.notePage(this, path, bookTitle, Math.max(1, Math.min(total, page + 1)), total); } catch (Throwable ignored) { }
        JournalActivity.openProgress(this, path, bookTitle, "", -1);
    }

    // ------------------------------------------------------------------ R39 下一卷

    private TextView nextVolBtn;
    private boolean nextVolLooked;
    private Lib.Book nextVol;

    /**
     * 读到最后一页：同一系列有下一卷（Lib.nextVolume：开着归组、同一卷的别的格式跳过）时，页面底部出现“下一卷：《xx》”，
     * 点了直接打开下一卷、关掉这一本。没有下一卷就什么都不出现。只在到了最后一页时找一次；按钮是静态的，不加动画、不加定时器。
     */
    private void nextVolume(boolean atEnd) {
        if (!atEnd) { if (nextVolBtn != null && nextVolBtn.getVisibility() != View.GONE) nextVolBtn.setVisibility(View.GONE); return; }
        if (!nextVolLooked) {
            nextVolLooked = true;
            try { nextVol = Lib.nextVolume(this, path); } catch (Throwable t) { nextVol = null; }
        }
        if (nextVol == null || pageRoot == null || !nextVol.file.isFile()) return;
        if (nextVolBtn == null) {
            nextVolBtn = hlBtn(L.f("下一卷：《{0}》", nextVol.title), true, new View.OnClickListener() {
                @Override public void onClick(View v) { openNextVolume(); }
            });
            nextVolBtn.setSingleLine(true);
            nextVolBtn.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            nextVolBtn.setTextSize(17);
            nextVolBtn.setPadding(dp(20), dp(12), dp(20), dp(12));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.leftMargin = dp(24); lp.rightMargin = dp(24); lp.bottomMargin = dp(56);
            pageRoot.addView(nextVolBtn, lp);
        }
        if (nextVolBtn.getVisibility() != View.VISIBLE) nextVolBtn.setVisibility(View.VISIBLE);
    }

    // ------------------------------------------------------------------ 回桌面时书还开着（#732：单独一个任务）

    private static java.lang.ref.WeakReference<ReaderActivity> live;
    /** 离开时的样子（bookSig）；null = 没离开过。 */
    private String leftSig;
    /** 这一个实例作废了，马上按最新的书 / 设置重建：之后不再存进度（不然旧位置会盖掉别处同步来的）。 */
    private boolean stale;

    /** 同一个文件的几种写法（/sdcard、/storage/emulated/0）都记在 /data/media/0 下面：进度和书库里的书对得上。 */
    static String norm(String p) {
        if (p == null) return null;
        for (String pre : new String[] { "/sdcard/", "/storage/emulated/0/", "/storage/self/primary/" })
            if (p.startsWith(pre)) return "/data/media/0/" + p.substring(pre.length());
        return p;
    }

    /** 开着的那本书的名字（切换应用里显示）；没开着返回 null。 */
    static String liveTitle() {
        ReaderActivity r = live == null ? null : live.get();
        if (r == null || r.destroyed || r.isFinishing() || r.path == null) return null;
        return r.bookTitle != null && r.bookTitle.length() > 0 ? r.bookTitle : titleOf(r, r.path);
    }

    /** 一本书的名字：打开过的用书里写的书名，没有就用文件名（不带后缀）。 */
    static String titleOf(android.content.Context c, String p) {
        String t = Store.prefs(c, "reader").getString("ti:" + p, null);
        if (t != null && t.trim().length() > 0) return t;
        String n = new File(p).getName();
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    /** 切换应用里点“关闭 / 全部关闭”：关掉放在后台的阅读器（进度离开时已经存好）。没开着返回 false。 */
    static boolean closeLive() {
        ReaderActivity r = live == null ? null : live.get();
        if (r == null || r.destroyed || r.isFinishing()) return false;
        r.finish();
        return true;
    }

    /** 自动归档之前：开着的那本已经读完了就先关掉（归档要移动文件）。 */
    static void closeFinished() {
        ReaderActivity r = live == null ? null : live.get();
        if (r == null || r.destroyed || r.resumedNow || r.isFinishing() || r.path == null) return;
        if (r.prefs().getBoolean("d:" + r.path, false)) r.finish();
    }

    /** 文件、阅读设置（字体 / 排版……）、这本书的进度 / 书签 / 读完标记、笔记：离开以后有一样变了，回来就要重新打开。 */
    private String bookSig() {
        StringBuilder b = new StringBuilder();
        try {
            File f = new File(path);
            b.append(f.length()).append('|').append(f.lastModified()).append('|').append(BookNotes.stamp(this, path)).append('|');
            java.util.Map<String, ?> all = prefs().getAll();
            long h = 0;
            for (java.util.Map.Entry<String, ?> e : all.entrySet())
                if (e.getKey().indexOf('/') < 0 && !sigSkip(e.getKey())) h += e.getKey().hashCode() * 31L + String.valueOf(e.getValue()).hashCode();
            b.append(h);
            for (String k : new String[] { "p:", "c:", "o:", "bm:", "d:" }) b.append('|').append(all.get(k + path));
        } catch (Throwable ignored) { }
        return b.toString();
    }

    /** 不影响排版的记录（量到的正文高度、提示看过没有、自动归档开关）：变了不用重新打开。 */
    private static boolean sigSkip(String k) {
        return k.startsWith("availH") || k.startsWith("wavailH") || k.equals("hl_hint_shown") || k.equals(Lib.ARCHIVE_PREF);
    }

    private void reopen(String why) {
        stale = true;
        android.util.Log.i("VeraHome", "reader: reopen (" + why + ")");
        ui.removeCallbacks(saveNow);
        recreate();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        String p = norm(i.getStringExtra("path"));
        if (p == null || isFinishing()) { opening = false; return; }
        setIntent(i);
        if (!p.equals(path)) { reopen("another book"); return; }
        opening = false;       // 同一本：原样接着看（onResume 里核对设置和进度变没变）
        koAgain = true;        // KOReader 进度同步：不用重新打开，原地再问一次服务器（#762：以前开着同步的人每次都要重新加载）
    }

    private void openNextVolume() {
        Lib.Book n = nextVol;
        if (n == null || isFinishing()) return;
        flushSave();
        if (n.builtin()) {      // 就在这个页面里换成下一卷（onNewIntent）
            try { Lib.openBuiltin(this, n); } catch (Throwable t) { VeraToast.show(this, "打不开下一卷"); }
            return;
        }
        try {
            Lib.open(this, n);
        } catch (Throwable t) { VeraToast.show(this, "打不开下一卷"); return; }
        finish();
        overridePendingTransition(0, 0);
    }

    private void deleteHighlight(BookNotes.Entry e) {
        bookNotes.remove(e);
        persistBookNotes(false);
        refreshPageHighlights();
        paintQuickBar();
    }

    private void exportNotesMarkdown() {
        if (bookNotes.isEmpty()) {
            VeraToast.show(this, "还没有高亮或笔记可导出");
            return;
        }
        persistBookNotes(true);
    }

    private void persistBookNotes(boolean toastExport) {
        BookNotes.save(this, path, bookNotes);
        Journal.setNotes(this, path, bookTitle, "", bookNotes.size());
        File md = BookNotes.exportMarkdown(bookTitle.length() > 0 ? bookTitle : new File(path).getName(), bookNotes);
        NotesSync.push(this, bookTitle.length() > 0 ? bookTitle : new File(path).getName(), bookNotes);   // N4：发到用户自己的 flomo / Readwise
        if (toastExport) {
            if (md != null) VeraToast.show(this, L.f("已导出 Markdown：{0}", md.getAbsolutePath()));
            else VeraToast.show(this, "导出失败，请检查存储权限");
        }
    }

    private void editNoteDialog(final BookNotes.Entry existing, final int lStart, final int lEnd, final String quote) {
        final android.widget.EditText in = Ui.editText(this);
        in.setSingleLine(false);
        in.setMinLines(3);
        in.setMaxLines(6);
        in.setGravity(Gravity.TOP | Gravity.START);
        in.setHint(L.t("输入你的读书笔记…"));
        if (existing != null && existing.note != null) {
            in.setText(existing.note);
            in.setSelection(existing.note.length());
        }
        String preview = quote.replace('\n', ' ');
        if (preview.length() > 48) preview = preview.substring(0, 48) + "…";
        new VeraDialog.Builder(this)
            .title(existing != null && existing.hasNote() ? "编辑笔记" : "写笔记")
            .message("「" + preview + "」")
            .view(in)
            .negative("取消", null)
            .positive("保存", new Runnable() {
                @Override public void run() {
                    String txt = String.valueOf(in.getText()).trim();
                    if (existing != null) {
                        existing.note = txt;
                        persistBookNotes(false);
                        refreshPageHighlights();
                        VeraToast.show(ReaderActivity.this, "笔记已保存");
                    } else {
                        saveNewHighlight(lStart, lEnd, quote, txt);
                        VeraToast.show(ReaderActivity.this, txt.isEmpty() ? "已添加高亮" : "已保存高亮与笔记");
                    }
                    if (blk && sheetOpen == 0) sheetToc(tocPage);
                }
            }).show();
    }

    private void copyText(String s) {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("VeraHome", s));
            VeraToast.show(this, "已复制到剪贴板");
        } catch (Throwable ignored) { }
    }

    private void toggleHighlightMode() {
        highlightMode = !highlightMode;
        if (chromeVisible) toggleChrome();
        hlModeBadge();
        VeraToast.show(this, highlightMode ? "划词高亮已开启：点按句子即可高亮，点右上角“退出划线”结束" : "已关闭划词高亮模式");
    }

    /** 划词高亮模式开着时右上角一直有个“退出划线”胶囊（FB-308：以前只能用返回手势退出，看不出怎么退）。 */
    private TextView hlBadge;
    private void hlModeBadge() {
        if (pageRoot == null) return;
        if (!highlightMode) { if (hlBadge != null) { pageRoot.removeView(hlBadge); hlBadge = null; } return; }
        if (hlBadge != null) return;
        hlBadge = Blocks.button(this, "划线中 · 退出", true, new View.OnClickListener() {
            @Override public void onClick(View v) { if (highlightMode) toggleHighlightMode(); }
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.START);   // 页脚左边那一块：不盖住正文
        lp.bottomMargin = dp(2); lp.leftMargin = dp(12);
        pageRoot.addView(hlBadge, lp);
    }

    /** 笔记在哪一章；导入后没对上原文的（chapter = -1）写“未定位”，不要显示成“第0章”。 */
    static String noteWhere(BookNotes.Entry e, boolean spaced) {
        if (e.chapter < 0) return L.t("未定位");
        return spaced ? "第 " + (e.chapter + 1) + " 章" : "第" + (e.chapter + 1) + "章";
    }

    private void noteItemMenu(final BookNotes.Entry e) {
        String preview = e.text.replace('\n', ' ');
        if (preview.length() > 40) preview = preview.substring(0, 40) + "…";
        String msg = "「" + preview + "」" + (e.hasNote() ? "\n\n笔记：" + e.note : "");
        String[] acts = { "跳转到原文", e.hasNote() ? "编辑笔记" : "添加笔记", "复制内容", "删除高亮" };
        new VeraDialog.Builder(this).title(noteWhere(e, true)).message(msg)
            .items(acts, new VeraDialog.OnPick() {
                @Override public void onPick(int which) {
                    if (which == 0) {
                        if (e.chapter < 0) { VeraToast.show(ReaderActivity.this, "这条还没对上原文的位置"); return; }
                        if (chromeVisible) toggleChrome();
                        jumpTo(e.chapter, e.start);
                    } else if (which == 1) {
                        editNoteDialog(e, -1, -1, e.text);
                    } else if (which == 2) {
                        copyText(e.hasNote() ? e.text + "\n笔记：" + e.note : e.text);
                    } else {
                        deleteHighlight(e);
                        VeraToast.show(ReaderActivity.this, "已删除高亮");
                        if (blk && sheetOpen == 0) sheetToc(tocPage);
                    }
                }
            }).negative("关闭", null).show();
    }

    private void notesDialog() {
        if (bookNotes.isEmpty()) {
            new VeraDialog.Builder(this).title("笔记 / 高亮")
                .message("还没有高亮或笔记。\n\n在正文中长按任意句子/段落（或开启「划词高亮模式」）即可添加高亮与笔记，自动导出到 /sdcard/VeraDroid/notes/。")
                .positive("开启划词高亮", new Runnable() { @Override public void run() { toggleHighlightMode(); } })
                .negative("知道了", null).show();
            return;
        }
        final List<BookNotes.Entry> snap = new ArrayList<BookNotes.Entry>(bookNotes);
        String[] names = new String[snap.size()];
        for (int i = 0; i < snap.size(); i++) {
            BookNotes.Entry e = snap.get(i);
            String q = e.text.replace('\n', ' ').trim();
            if (q.length() > 22) q = q.substring(0, 22) + "…";
            names[i] = noteWhere(e, false) + " · " + q + (e.hasNote() ? " [笔记]" : "");
        }
        new VeraDialog.Builder(this).title("笔记 / 高亮（" + snap.size() + " 条）")
            .items(names, new VeraDialog.OnPick() {
                @Override public void onPick(int which) { noteItemMenu(snap.get(which)); }
            })
            .positive("导出 Markdown", new Runnable() { @Override public void run() { exportNotesMarkdown(); } })
            .negative("关闭", null).show();
    }

    /** chapter 这段文字是哪一章（正在显示的临时章、整本读进来的章节）；它在 pos 处的插图。 */
    private Epub.Img imgOf(String chapter, int pos) {
        if (provChapter != null && provChapter.text == chapter) return provChapter.imgAt(pos);
        for (Chapter c : chapters) if (c.text == chapter) return c.imgAt(pos);
        List<Chapter> pre = preChapters;
        if (pre != null) for (Chapter c : pre) if (c.text == chapter) return c.imgAt(pos);
        return null;
    }

    /** 整页显示一张插图：在后台从 EPUB 里读出来、按屏幕缩小解码；读不出来就显示一行说明（不卡在空白页上）。 */
    private void showImage(final Epub.Img im) {
        final int token = ++imgToken;
        final File book = new File(path);
        final int w = Math.max(1, content.getWidth() > 0 ? content.getWidth() : scrW());
        final int h = Math.max(1, content.getHeight() > 0 ? content.getHeight() : scrH());
        imgView.setVisibility(View.VISIBLE);
        // 预渲染时已经解好了（翻到插图页的前一页就在后台解码）：直接换上，不再开线程
        Bitmap ready = imgPre;
        String key = im.src + "@" + w + "x" + h;
        imgPre = null;
        if (ready != null && key.equals(imgPreKey) && !ready.isRecycled()) {
            Bitmap old = imgBitmap;
            imgBitmap = ready;
            imgView.setImageBitmap(ready);
            if (old != null && old != ready && !old.isRecycled()) old.recycle();
            ReaderPerf.mark("imgcached");
            return;
        }
        if (ready != null && !ready.isRecycled()) ready.recycle();
        ReaderPerf.await();
        new Thread(new Runnable() { @Override public void run() {
            final Bitmap fb = decodeImage(book, im.src, w, h);
            ui.post(new Runnable() { @Override public void run() {
                if (isDestroyed() || token != imgToken || imgView.getVisibility() != View.VISIBLE) { if (fb != null) fb.recycle(); return; }
                Bitmap old = imgBitmap;
                imgBitmap = fb;
                if (fb != null) imgView.setImageBitmap(fb);
                else { imgView.setImageDrawable(null); content.setText(L.t("（这张插图读不出来：" + im.src + "）")); imgView.setVisibility(View.GONE); }
                if (old != null && old != fb && !old.isRecycled()) old.recycle();
                ReaderPerf.ready("img");
            } });
        } }, "reader-img").start();
    }

    /** EPUB 插图：从书里读出来，按屏幕大小缩小（2 的幂）解码成 RGB_565。读不出来返回 null。 */
    private static Bitmap decodeImage(File book, String src, int w, int h) {
        Bitmap bm = null;
        try {
            byte[] b = Epub.readBytes(book, src, 24 * 1024 * 1024);
            if (b != null) {
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length, o);
                int ss = 1;
                while (o.outWidth / (ss * 2) >= w || o.outHeight / (ss * 2) >= h) ss *= 2;
                o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = ss;
                o.inPreferredConfig = Bitmap.Config.RGB_565;   // 墨水屏只有灰度：省一半内存
                bm = android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length, o);
            }
        } catch (Throwable ignored) { }
        return bm;
    }

    /** 下一页是插图页时在后台先解好的那张（只留一张；showImage 用掉或换掉）。 */
    private Bitmap imgPre;
    private String imgPreKey;

    /** 512 MB 机型（总内存 < 700 MB，见 MemClass）：只预渲染文字页，不预解码插图（S14）。 */
    private Boolean lowRamPre;
    private boolean lowRamPre() {
        if (lowRamPre == null) {
            lowRamPre = MemClass.lowRam(this);   // R56
        }
        return lowRamPre;
    }

    /**
     * 放掉预渲染的下一页位图和预解码的插图（约 6–8 MB）：离开前台（onStop）、onTrimMemory 喊内存紧时调用；
     * 还在排的作废（preGen 加一）。回到前台后这一页再画一次时（afterDraw）照常重新排下一页。
     */
    private void releasePrerender(String why) {
        preGen++;
        provNext = null;
        if (content != null) content.setPrerendered(null, null);
        preBufs[0] = preBufs[1] = null;          // 后台线程手里的那张由它自己丢（gen 对不上不会交回来）
        Bitmap ip = imgPre;
        imgPre = null; imgPreKey = null;
        if (ip != null && ip != imgBitmap && !ip.isRecycled()) ip.recycle();
        ReaderPerf.log("prerender released (" + why + ")");
    }

    @Override protected void onStop() {
        releasePrerender("stop");
        // 书留在后台（#732）：从菜单里点“回到桌面”走的，再回来应该是正文，不是还开着的菜单（走查第 12 轮；菜单顶上的时间也停在走的那一刻）
        if (chromeVisible && !isFinishing()) toggleChrome();
        super.onStop();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (ReaderPrerenderPolicy.releaseOnTrim(level)) releasePrerender("trim " + level);
    }

    private void prefetchImage(final Epub.Img im) {
        if (!ReaderPrerenderPolicy.prefetchImages(lowRamPre())) return;
        final File book = new File(path);
        final int w = Math.max(1, content.getWidth() > 0 ? content.getWidth() : scrW());
        final int h = Math.max(1, content.getHeight() > 0 ? content.getHeight() : scrH());
        final String key = im.src + "@" + w + "x" + h;
        if (key.equals(imgPreKey) && imgPre != null) return;
        final int gen = ++preGen;
        preWorker.execute(new Runnable() { @Override public void run() {
            if (gen != preGen || destroyed) return;
            long t0 = SystemClock.uptimeMillis();
            final Bitmap bm = decodeImage(book, im.src, w, h);
            ReaderPerf.log("prefetch image " + im.src + " in " + (SystemClock.uptimeMillis() - t0) + " ms");
            ui.post(new Runnable() { @Override public void run() {
                if (gen != preGen || destroyed || bm == null) { if (bm != null) bm.recycle(); return; }
                Bitmap old = imgPre;
                imgPre = bm; imgPreKey = key;
                if (old != null && old != bm && !old.isRecycled() && old != imgBitmap) old.recycle();
            } });
        } });
    }

    private void hideImage() {
        if (imgView == null || imgView.getVisibility() == View.GONE && imgBitmap == null) return;
        imgToken++;
        imgView.setVisibility(View.GONE);
        imgView.setImageDrawable(null);
        if (imgBitmap != null && !imgBitmap.isRecycled()) imgBitmap.recycle();
        imgBitmap = null;
    }

    /** 一键竖排 / 回到横排：重新分页，停在同一段文字。 */
    void setVertical(boolean on) {
        if (on == vertical) return;
        vertical = on;
        saveStyle();
        if (isPdf || isPdfExt()) { VeraToast.show(this, "PDF 是固定版式，不能竖排"); return; }
        rebuildKeepPosition();
        VeraToast.show(this, on ? "已切换为竖排：从右往左读，划线 / 笔记请回横排使用" : "已切换为横排");
    }

    /** 简繁转换：只换显示的字，长度不变，不用重新分页。 */
    void setZh(int m) {
        m = Math.max(0, Math.min(2, m));
        if (m == zhMode) return;
        zhMode = m;
        saveStyle();
        rebuildKeepPosition();
    }

    private void setTextSize(int v) {
        int n = Math.max(ReaderGesture.SIZE_MIN, Math.min(ReaderGesture.SIZE_MAX, v));
        if (n == textSize) return;
        textSize = n;
        saveStyle();
        if (isPdf || isPdfExt()) return;
        rebuildKeepPosition();
    }

    /** 章节 + 字符位置所在的那一页（重新分页后也是同一段文字）。 */
    private int pageAt(int chapter, int offset) {
        if (pages.isEmpty() || chapterStart.isEmpty()) return 0;
        chapter = Math.max(0, Math.min(chapterStart.size() - 1, chapter));
        int from = chapterStart.get(chapter);
        int to = chapter + 1 < chapterStart.size() ? chapterStart.get(chapter + 1) : pages.size();
        int best = Math.min(from, pages.size() - 1);
        for (int i = from; i < to; i++) { if (pages.get(i).start <= offset) best = i; else break; }
        return Math.max(0, Math.min(pages.size() - 1, best));
    }

    /** 在主线程上把整本重新分页（改了字号 / 行距 / 边距 / 字体时）。 */
    private void buildPages() {
        List<Page> pg = new ArrayList<Page>();
        List<Integer> starts = new ArrayList<Integer>();
        paginate(chapters, geometry(), pg, starts);
        pages.clear(); pages.addAll(pg);
        chapterStart.clear(); chapterStart.addAll(starts);
        mapToc();
    }

    /** 跳过页首的空行（每页都不以空行开头）。 */
    private static int skipBreaks(String s, int i) { return ReaderTurn.skipBreaks(s, i); }

    /**
     * 从 i 开始一页放得下的文字到哪里为止：用和正文 TextView 相同的画笔、宽度、行距排一遍，取放得下的整行。
     * 以前按“每页多少字”估算，不算换行：短段落 / 对话多的书每页末尾几行被裁掉。
     */
    private int pageEnd(String s, int i, Geometry g) {
        // 插图（Epub.IMG）自己占一页；文字页排到下一张插图之前为止
        if (i < s.length() && s.charAt(i) == Epub.IMG) return i + 1;
        int lim = ReaderTurn.markerLimit(s, Epub.IMG, i, ReaderTurn.MAX_PAGE_SPAN);   // bounded: indexOf scanned the rest of the chapter for every page
        if (g.chapBreak) { int[] br = brAt; if (br != null && s == brText) lim = ReaderChapters.limit(br, i, lim); }   // #405：新的一章从新的一页开始
        if (g.vertical) return VText.fit(s, i, lim, g.tp, g.w, g.h, g.lineSpacing > 0 ? g.lineSpacing : lineSpacing, g.indentChars);
        float px = g.tp.getTextSize();
        float ls = g.lineSpacing > 0 ? g.lineSpacing : lineSpacing;
        int perLine = Math.max(6, (int) (g.w / (px * fontWidth())));
        int lines = Math.max(3, (int) (g.h / (px * ls)));
        int cpp = Math.max(220, Math.min(1400, perLine * lines));      // 只用来决定每次取多长一段去排版
        int win = cpp * 2;
        int end;
        while (true) {
            int stop = Math.min(lim, i + win);
            CharSequence src = s; int from = i, to = stop;
            boolean inl = InlineImage.has(s, i, stop);
            int[] ops = g.rich || g.chap ? ReaderStyle.plan(s, Epub.stylesOf(s), i, stop, g.rich, g.chap, g.drop, g.chapSize, g.chapAlign, g.chapLine) : null;   // R41 / R51：和 styled() 同一份样式
            if (g.indentPx > 0 || g.paraPx > 0 || inl || ops != null) {
                src = spans(s, i, stop, g.indentPx, g.paraPx); from = 0; to = src.length();
                if (inl) InlineImage.attach((android.text.Spannable) src, s, i, inlStore, g.tp.getTextSize(), g.w, g.h);
                if (ops != null) ReaderRich.apply((android.text.Spannable) src, ops, g.tp, ls);
            }
            android.text.StaticLayout sl = android.text.StaticLayout.Builder.obtain(src, from, to, g.tp, g.w)
                .setAlignment(g.al).setLineSpacing(0f, ls).setIncludePad(true)
                .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE).build();
            int fit = 0;                                         // 完整放得下的行数
            int lc = sl.getLineCount();
            while (fit < lc && sl.getLineBottom(fit) <= g.h) fit++;
            if (fit >= lc && stop < lim && win < 20000) { win *= 2; continue; }   // 这一段全放下了还有余：取长一点再排
            if (fit <= 0) fit = 1;                               // 一行都放不下（字号极大）也要前进
            int le = sl.getLineEnd(fit - 1);
            if (sl.getLineStart(0) != i) le += i;                  // 行偏移是相对这一段的还是相对全文的，按第一行的起点判断
            end = fit >= lc ? stop : le;
            break;
        }
        if (end > lim) end = lim;
        if (end <= i) end = Math.min(s.length(), i + 1);
        return end;
    }

    /** 整本分页（后台线程也能调：只读 chs 和 g）。 */
    private void paginate(List<Chapter> chs, Geometry g, List<Page> out, List<Integer> starts) {
        paginate(chs, g, out, starts, -1);
    }

    /** 整本分页（expectedGen >= 0 时若 rebuildGen 变化则提前中止，避免旧排版任务白跑）。 */
    private void paginate(List<Chapter> chs, Geometry g, List<Page> out, List<Integer> starts, int expectedGen) {
        for (int ci = 0; ci < chs.size(); ci++) {
            if (destroyed || (expectedGen >= 0 && expectedGen != rebuildGen)) return;
            String s = chs.get(ci).text;
            int i = 0;
            starts.add(out.size());
            while (i < s.length()) {
                if (destroyed || (expectedGen >= 0 && expectedGen != rebuildGen)) return;
                i = skipBreaks(s, i);
                if (i >= s.length()) break;
                int end = pageEnd(s, i, g);
                Page p = new Page();
                p.chapter = ci;
                p.start = i;
                int e = end;
                while (e > i && (s.charAt(e - 1) == '\n' || s.charAt(e - 1) == '\r' || s.charAt(e - 1) == ' ')) e--;   // 和以前的 trimEnd 一样
                p.end = e;
                if (e > i) out.add(p);
                i = end;
            }
        }
    }

    /**
     * 整本分页，先看磁盘上的分页缓存（ReaderPageCache）：同一本书、同一套排版上次分好的页表直接用；没有就照常分页，分完存一份。
     * 缓存里的页表就是上次 paginate 的结果（同一份代码、同样的文字和排版签名），翻到哪页、每页哪些字都和重新分页一样；
     * setprop debug.vd.readerperf 2 时用了缓存还会再分一遍对比，日志里写 same / DIFF。返回 true = 用的缓存。
     */
    private boolean paginateCached(File book, List<Chapter> chs, Geometry g, List<Page> out, List<Integer> starts, int expectedGen) {
        String sig = null; int[] fp = null; File cf = null;
        try {
            List<String> texts = new ArrayList<String>(chs.size());
            for (Chapter c : chs) texts.add(c.text);
            long t0 = SystemClock.uptimeMillis();
            fp = ReaderPageCache.fingerprint(texts);
            sig = pageCacheSig(g);
            cf = ReaderPageCache.file(Store.cache("readerpages"), Epub.cacheName(book), sig);
            ReaderPageCache.Table t = ReaderPageCache.read(cf, sig, fp);
            ReaderPerf.log("page cache " + (t != null ? "hit " + t.count() + " pages" : "miss (" + ReaderPageCache.lastMiss + ", " + cf.getName() + ")") + " in " + (SystemClock.uptimeMillis() - t0) + " ms");
            if (t != null) {
                fromTable(t, out, starts);
                if (ReaderPerf.level >= 2) {
                    List<Page> chk = new ArrayList<Page>(); List<Integer> chkS = new ArrayList<Integer>();
                    long t1 = SystemClock.uptimeMillis();
                    paginate(chs, g, chk, chkS, expectedGen);
                    if (!destroyed && (expectedGen < 0 || expectedGen == rebuildGen))
                        ReaderPerf.log("page cache verify " + (t.equals(toTable(chk, chkS)) ? "same" : "DIFF") + " (" + chk.size() + " pages paginated in " + (SystemClock.uptimeMillis() - t1) + " ms)");
                }
                return true;
            }
        } catch (Throwable e) { cf = null; out.clear(); starts.clear(); }
        paginate(chs, g, out, starts, expectedGen);
        if (cf != null && !destroyed && (expectedGen < 0 || expectedGen == rebuildGen) && !out.isEmpty()) {
            long t0 = SystemClock.uptimeMillis();
            boolean ok = ReaderPageCache.write(cf, sig, fp, toTable(out, starts));
            ReaderPerf.log("page cache write " + ok + " in " + (SystemClock.uptimeMillis() - t0) + " ms");
        }
        return false;
    }

    /** 分页缓存的完整签名：排版签名再加上它没写进去、但影响分页的东西。 */
    private String pageCacheSig(Geometry g) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        StringBuilder b = new StringBuilder(g.sig).append("|d").append(dm.scaledDensity).append("|n").append(fontName);
        if (fontPath != null && fontPath.length() > 0) { File ff = new File(fontPath); b.append("|ff").append(ff.length()).append('.').append(ff.lastModified()); }
        int[] br = brAt;
        if (g.chapBreak && br != null) b.append("|br").append(java.util.Arrays.hashCode(br)).append('.').append(br.length);
        b.append("|pc").append(ReaderPageCache.VER).append("|sdk").append(android.os.Build.VERSION.SDK_INT);
        try { b.append("|vc").append(getPackageManager().getPackageInfo(getPackageName(), 0).versionCode); } catch (Throwable ignored) { }
        return b.toString();
    }

    private static ReaderPageCache.Table toTable(List<Page> pg, List<Integer> starts) {
        int[] p = new int[pg.size() * 3];
        for (int i = 0; i < pg.size(); i++) { Page x = pg.get(i); p[3 * i] = x.chapter; p[3 * i + 1] = x.start; p[3 * i + 2] = x.end; }
        int[] s = new int[starts.size()];
        for (int i = 0; i < s.length; i++) s[i] = starts.get(i);
        return new ReaderPageCache.Table(p, s);
    }

    private static void fromTable(ReaderPageCache.Table t, List<Page> out, List<Integer> starts) {
        int n = t.count();
        for (int i = 0; i < n; i++) { Page x = new Page(); x.chapter = t.pages[3 * i]; x.start = t.pages[3 * i + 1]; x.end = t.pages[3 * i + 2]; out.add(x); }
        for (int v : t.starts) starts.add(v);
    }

    private static String trimEnd(String t) {
        int e = t.length();
        while (e > 0 && (t.charAt(e - 1) == '\n' || t.charAt(e - 1) == '\r' || t.charAt(e - 1) == ' ')) e--;
        return t.substring(0, e);
    }

    private String pageText(Page p) { return chapters.get(p.chapter).text.substring(p.start, p.end); }

    /**
     * 目录每一条在第几页（分完页 / 重新分页以后算一次）。目录是空的（老书、TXT 没找到“第X章”）就按文件一个一条，和以前一样。
     */
    private void mapToc() {
        if (toc.isEmpty() && chapters.size() > 1)
            for (int i = 0; i < chapters.size(); i++) toc.add(new Epub.TocItem(String.valueOf(chapters.get(i).title), 0, i, 0));
        int[] at = new int[toc.size()];
        for (int i = 0; i < at.length; i++) at[i] = pageAt(toc.get(i).chapter, toc.get(i).offset);
        tocAt = at.length > 1 ? at : new int[0];
    }

    /** 现在这一页属于目录的哪一条（最后一个不在这一页后面的条目）；没有目录 -1。 */
    private int curToc() {
        int ch, end;
        if (!pages.isEmpty()) { Page p = pages.get(Math.max(0, Math.min(pages.size() - 1, page))); ch = p.chapter; end = p.end; }
        else if (provIndex >= 0) { ch = provIndex; end = provEnd; }     // 还没分完页：按先显示的那一页
        else return -1;
        int best = -1;
        for (int i = 0; i < toc.size(); i++) {
            Epub.TocItem t = toc.get(i);
            if (t.chapter < ch || t.chapter == ch && t.offset < end) {
                if (best < 0) best = i;
                else { Epub.TocItem b = toc.get(best); if (t.chapter > b.chapter || t.chapter == b.chapter && t.offset >= b.offset) best = i; }
            }
        }
        return best;
    }

    /**
     * 跳到目录第 i 条。分完页了按页跳；还没分完：整本已经读进来就直接排那一章的那一页，
     * 没读完就按目录缓存里的文件名单独读那一个文件（大书第一次打开以外，目录一打开就能用）。
     */
    private int tocJumpGen;

    private void gotoToc(int i) {
        if (i < 0 || i >= toc.size()) return;
        ReaderPerf.begin("toc " + i, Perf.start, true);
        final int gen = ++tocJumpGen;
        final Epub.TocItem t = toc.get(i);
        if (!pages.isEmpty()) { jump(pageAt(t.chapter, t.offset)); return; }
        if (chromeVisible && !navKeep) toggleChrome();
        List<Chapter> src = !chapters.isEmpty() ? chapters : preChapters;
        if (src != null && t.chapter < src.size()) { showProv(src.get(t.chapter), t.chapter, t.offset); return; }
        if (tocEntries == null || t.chapter >= tocEntries.size() || !"epub".equals(ext)) {
            pendingJumpChapter = t.chapter; pendingJumpOffset = t.offset;
            VeraToast.show(this, "正在排版分页，完成后自动跳转…");
            return;
        }
        final String entry = tocEntries.get(t.chapter);
        final File f = new File(path);
        new Thread(new Runnable() { @Override public void run() {
            Chapter c = null;
            try { c = Epub.loadChapter(f, entry); } catch (Throwable ignored) { }
            final Chapter fc = c;
            ui.post(new Runnable() { @Override public void run() {
                if (isDestroyed() || gen != tocJumpGen) return;
                if (fc == null) { VeraToast.show(ReaderActivity.this, "这一章读不出来"); return; }
                showProv(fc, t.chapter, t.offset);
            } });
        } }, "reader-tocjump").start();
    }

    /** 还没分完页时显示某一章的某个位置（分完页后 installPages 按 provIndex / provStart 找回这一页）。 */
    private void showProv(Chapter c, int idx, int off) {
        provTurnGen++;
        pendingJumpChapter = -1;
        if (!pages.isEmpty()) { jump(pageAt(idx, off)); return; }
        int start = skipBreaks(c.text, Math.max(0, Math.min(off, c.text.length())));
        if (start >= c.text.length()) start = skipBreaks(c.text, 0);
        if (start >= c.text.length()) return;
        int end = pageEnd(c.text, start, geometry());
        provChapter = c; provIndex = idx; provStart = start; provEnd = end;
        noteReadTurn(0);
        applyStyle();
        content.setVisibility(View.VISIBLE);
        preGen++;
        nextPageKey = provKey(c.text, start, end);
        setPageText(styled(c.text, start, end), c.text, start, end);
        if (!vertical) content.afterDraw = prerenderNext;
        paintProvProgress(0);
        paintBookmark();
        savePage();
    }

    /** 目录条目显示的字：分卷下面的章缩进两格。 */
    private String tocLabel(int i) {
        Epub.TocItem t = toc.get(i);
        if (t.depth <= 0) return t.title;
        StringBuilder b = new StringBuilder();
        for (int d = 0; d < Math.min(4, t.depth); d++) b.append("\u3000");
        return b.append(t.title).toString();
    }

    /**
     * 经典风格的目录：一页几条（按屏幕高算），‹ › 或左右 / 上下划翻页，点中间的页码输入第几条；打开时翻到现在读的这一章。
     * 以前是一个对话框里一条一个按钮全部列出来：一千多章的网文要建一千多个控件、在墨水屏上一屏屏往下翻。
     */
    private int tocDlgPage;
    private void showToc() {
        if (toc.size() <= 1) return;
        final int cur = curToc();
        // 行数 + 下面的翻页条要放得进对话框正文的限高（VeraDialog：屏高 65%）。以前按 62% 算行数、再加翻页条就超了，对话框外面
        // 又套一层翻页条（空的那层），看着像两个分页器（反馈 #332）
        final int per = Math.max(4, Math.min(14, (int) ((scrH() * 0.65f - dp(72)) / dp(50))));
        final int pagesN = (toc.size() + per - 1) / per;
        tocDlgPage = cur >= 0 ? cur / per : 0;
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        final PagedBox rows = new PagedBox(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        body.addView(rows, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, per * dp(50)));
        LinearLayout nav = new LinearLayout(this);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        final TextView pageNo = Ui.text(this, "", 16, true);
        pageNo.setGravity(Gravity.CENTER);
        final Dialog[] dlg = new Dialog[1];
        final Runnable[] fill = new Runnable[1];
        fill[0] = new Runnable() { @Override public void run() {
            tocDlgPage = Math.max(0, Math.min(pagesN - 1, tocDlgPage));
            rows.removeAllViews();
            for (int n = tocDlgPage * per; n < Math.min(toc.size(), tocDlgPage * per + per); n++) {
                final int to = n;
                TextView t = Ui.text(ReaderActivity.this, tocLabel(n), 17, n == cur);
                t.setSingleLine(true);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.setPadding(dp(12), 0, dp(12), 0);
                if (n == cur) { t.setBackgroundColor(Color.BLACK); t.setTextColor(Color.WHITE); }
                t.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { if (dlg[0] != null) dlg[0].dismiss(); gotoToc(to); } });
                rows.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));
            }
            pageNo.setText((tocDlgPage + 1) + " / " + pagesN);
        } };
        rows.setListener(new PagedBox.Listener() { @Override public void onPage(int dir) { tocDlgPage += dir; fill[0].run(); } });
        nav.addView(Ui.button(this, "‹", 18, false, new View.OnClickListener() { @Override public void onClick(View v) { tocDlgPage--; fill[0].run(); } }));
        nav.addView(pageNo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        nav.addView(Ui.button(this, "›", 18, false, new View.OnClickListener() { @Override public void onClick(View v) { tocDlgPage++; fill[0].run(); } }));
        pageNo.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            tocNumberInput(new OnTocNumber() { @Override public void go(int n) { tocDlgPage = n / per; fill[0].run(); } });
        } });
        body.addView(nav, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        fill[0].run();
        dlg[0] = new VeraDialog.Builder(this).title("目录（" + toc.size() + " 条）").view(body).negative("关闭", null).show();
    }

    private interface OnTocNumber { void go(int index); }

    /** 输入第几条目录（1 起），翻到那一条所在的目录页。 */
    private void tocNumberInput(final OnTocNumber cb) {
        final android.widget.EditText in = Ui.editText(this);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        in.setSingleLine(true);
        in.setTextSize(22);
        in.setPadding(dp(12), dp(10), dp(12), dp(10));
        new VeraDialog.Builder(this).title("翻到第几条").message("1 – " + toc.size()).view(in).negative("取消", null)
            .positive("翻过去", new Runnable() { @Override public void run() {
                try { cb.go(Math.max(0, Math.min(toc.size() - 1, Integer.parseInt(in.getText().toString().trim()) - 1))); } catch (Throwable ignored) { }
            } }).show();
    }

    // ------------------------------------------------------------------ pdf

    private void openPdf(File f) throws Exception {
        ImageReader r = new ImageReader(this, path, pdfWorker, pdfView, imgHost);
        r.setScreen(scrW(), scrH());
        int[] rp = imgPads;
        r.reserve(rp[0], rp[1]);
        pdfPages = r.open(f);
        img = r;
        page = Math.max(0, Math.min(pdfPages - 1, savedPage()));
        if (bookTitle.length() == 0 && r.title().length() > 0) bookTitle = r.title();
    }

    /** 后台线程渲染第一屏（ImageReader：版面、裁边、对比度都在里面）。 */
    private Bitmap renderPdf(int index) throws Exception {
        return img.renderFirst(index);
    }

    private final ImageReader.Host imgHost = new ImageReader.Host() {
        @Override public void jump(int p) { ReaderActivity.this.jump(p); }
        @Override public void tap() { turnAt(pdfView); }
        @Override public void shown() { ReaderPerf.ready("render"); }   // 批 C 的 ReaderBars：图片模式下要按“第几屏”刷新页脚时也接这里
    };

    /** 页眉页脚占的高度：图片缩在中间，不让页脚压在图上（showBars 时更新，方案 / 极简全屏一换就重排）。 */
    private volatile int[] imgPads = { 0, 0 };
    private void imgBarsChanged() {
        if (!isPdfExt() || headBar == null || footBar == null) return;
        int top = 0, bot = 0;
        try {
            if (!minimal && bars != null) {
                int th = footBar.textHeight();
                if (bars.headVisible()) top = barsHeadInset() + (bars.head.shows() ? th : 0) + (bars.progAtHead() ? footBar.progH() : 0) + (bars.sep ? footBar.sepH() : 0) + dp(bars.gap) + dp(4);
                if (bars.footVisible()) bot = dp(6) + (bars.foot.shows() ? th : 0) + (bars.progAtFoot() ? footBar.progH() : 0) + (bars.sep ? footBar.sepH() : 0) + dp(bars.gap) + dp(4);
            }
        } catch (Throwable ignored) { }
        imgPads = new int[] { top, bot };
        if (img != null && isPdf) img.reserve(top, bot);
    }

    /** 图片模式里先在这一页的几屏之间走（半页、分栏、放大后的格子），走到头才换页。 */
    private boolean imgStep(int dir) {
        if (!isPdf || img == null || !img.step(dir)) return false;
        turned(dir);
        return true;
    }

    /** 图片设置单（版面、裁边、缩放、对比度、方向、缩略图）。 */
    private void imgOptions() {
        if (img == null) return;
        if (blk && sheetOpen >= 0) openSheet(-1);
        if (chromeVisible) toggleChrome();
        ImageReaderUi.options(this, img);
    }

    /** PDF 第一页：图和页码一起出来。 */
    private void showPdfFirst(Bitmap bm) {
        if (isDestroyed()) { bm.recycle(); return; }
        opened();
        isPdf = true;
        content.setVisibility(View.GONE);
        pdfView.setVisibility(View.VISIBLE);
        // 字体 / 排版对图片没用：“Aa”和方块风格的“字体”格子换成图片设置，“排版”藏起来
        aaBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { imgOptions(); } });
        if (toolCells != null && toolCells.length > 2) {
            toolCells[1].setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { imgOptions(); } });
            View lab = toolCells[1] instanceof ViewGroup && ((ViewGroup) toolCells[1]).getChildCount() > 2 ? ((ViewGroup) toolCells[1]).getChildAt(2) : null;
            if (lab instanceof TextView) ((TextView) lab).setText(L.t(img != null && img.isComic() ? "漫画" : "PDF"));
            toolCells[2].setVisibility(View.GONE);
        }
        if (bookTitle.length() > 0) title.setText(bookTitle);
        img.showFirst(bm);
        paintProgress();
        savePage();
        firstShown = true;
        ReaderPerf.ready("firstpage");
        ui.post(koCheck);
    }

    private void showPdf(final int index) {
        if (img == null) return;
        isPdf = true;
        paintProgress();
        img.show(index);
        savePage();
    }

    // ------------------------------------------------------------------ text extraction

    /**
     * TXT / HTML 等纯文字一次读进来的上限（#399：以前一律 8 MB，网文合集动辄十几二十 MB 打不开）。
     * 读的时候字节数组 + 解码用的字符缓冲（UTF-8 按一字节一字符预留，是字节数的 2 倍）+ 解出的字符串 + 换行规整的副本同时在堆里，
     * 峰值约为文件大小的 4~5 倍（和 Mobi.textLimitBytes 同一个估算）：按当时真正空着的堆的五分之一放宽，
     * 下限仍是 8 MB（老版本一直能开的大小），上限 32 MB（单章整本分页在老机型上已要好几分钟，再大意义不大）。
     */
    static final long TXT_MIN_LIMIT = 8L * 1024 * 1024, TXT_MAX_LIMIT = 32L * 1024 * 1024;
    static long txtLimitBytes() {
        Runtime rt = Runtime.getRuntime();
        long free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory());
        return Math.max(TXT_MIN_LIMIT, Math.min(TXT_MAX_LIMIT, free / 5));
    }

    private static String readText(File f) throws Exception {
        long len = f.length();
        long max = len > TXT_MIN_LIMIT ? txtLimitBytes() : TXT_MIN_LIMIT;
        if (len > max) throw new Exception(L.f("文件太大（超过 {0} MB），内存放不下。可以在电脑上把它分成几个文件再传", max / (1024 * 1024)));
        long t0 = SystemClock.uptimeMillis();
        byte[] b = new byte[(int) len];
        FileInputStream in = new FileInputStream(f);
        int n = 0;
        try {
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
        } finally {
            try { in.close(); } catch (Exception ignored) { }
        }
        long t1 = SystemClock.uptimeMillis();
        String txt = Epub.decodeText(b, n);
        long t2 = SystemClock.uptimeMillis();
        txt = txt.replace("\r\n", "\n").replace('\r', '\n');
        // 折叠连续 2 个以上的空行（含仅含空白的空行），避免网文 TXT 段落间出现 2-3 行空白
        txt = P_TXT_BLANKS.matcher(txt).replaceAll("\n\n");
        if (ReaderPerf.on) ReaderPerf.log("open txt: io " + (t1 - t0) + " ms, decode " + (t2 - t1) + " ms, newlines+blanks " + (SystemClock.uptimeMillis() - t2) + " ms (" + n / 1024 + " KB, " + txt.length() + " chars)");
        return txt;
    }

    private static final Pattern P_TXT_BLANKS = Pattern.compile("\\n(?:[ \\t\\u3000]*\\n){2,}");


    // ------------------------------------------------------------------ progress

    private SharedPreferences prefs() { return Store.prefs(this, "reader"); }

    /**
     * 手机管理 / 电脑管理工具放进 documents/.vdsync/inbox 的进度（docs/progress-sync.md）：比本机上次读到的新，就跳过去。
     * 本机自己格式的（带章节 + 位置）直接用；别的按开头那几个字在全书里找，找不到按百分比。没有返回 -1。
     */
    private long syncSince = -1;
    private int syncedPage() {
        try {
            if (isPdf || pages.isEmpty()) return -1;
            SharedPreferences p = prefs();
            long since = syncSince >= 0 ? syncSince : p.getLong("r:" + path, 0);
            syncSince = -1;
            org.json.JSONObject o = ProgressSync.pending(p, path, since);
            if (o == null) return -1;
            int pg = -1;
            if ("veradroid".equals(o.optString("source")) && o.has("chapter") && o.optInt("chapter") < chapters.size()) pg = pageAt(o.optInt("chapter"), o.optInt("offset"));
            if (pg < 0) {
                List<String> ts = new ArrayList<String>();
                for (Chapter c : chapters) ts.add(c.text == null ? "" : c.text);
                int[] at = ProgressSync.locate(ts, o.optString("snippet", null), o.optDouble("percent", -1));
                if (at != null) pg = pageAt(at[0], at[1]);
            }
            if (pg < 0 && o.has("percent")) pg = (int) Math.round(o.optDouble("percent") * pages.size()) - 1;
            ProgressSync.consume(o.optString("key"));
            if (pg < 0) return -1;
            String src = o.optString("source");
            VeraToast.show(this, "已跳到" + ("pc".equals(src) ? "电脑" : "手机") + "上的阅读进度");
            return Math.max(0, Math.min(pages.size() - 1, pg));
        } catch (Throwable t) {
            return -1;
        }
    }

    private int savedPage() {
        flushSave();
        try { return prefs().getInt("p:" + path, 0); } catch (Throwable t) { return 0; }
    }

    /**
     * 文字书的续读位置：按“章节 + 字符位置”存（c: / o:），不按页码。字号是所有书共用的，以前在一本书里改了字号，
     * 别的书按旧页码续读就偏到别处去了。没有新记录的老进度才退回用页码。
     */
    private int savedTextPage() {
        flushSave();
        try {
            SharedPreferences p = prefs();
            if (p.contains("c:" + path)) return pageAt(p.getInt("c:" + path, 0), p.getInt("o:" + path, 0));
        } catch (Throwable ignored) { }
        return Math.max(0, Math.min(pages.size() - 1, savedPage()));
    }

    /**
     * 翻页时不当场写进度：reader 偏好文件里是每本书的进度、书签（书多时几十上百 KB），每次 apply 都要整份重写 XML 再 fsync，
     * 正好和这一页的排版、出帧、显示桥算差异抢同一个 CPU（单核机型上最明显）。改成停手 SAVE_DELAY_MS 后写一次（连翻几页只写一次），
     * 离开阅读器（onPause）、重新读进度之前马上补写，所以存下的位置不会比以前旧。
     */
    private static final long SAVE_DELAY_MS = 1500L;
    private boolean savePending;
    private final Runnable saveNow = new Runnable() { @Override public void run() { savePending = false; savePageNow(); } };

    private void savePage() {
        int total = isPdf ? pdfPages : pages.size();
        if (total > 0 && page >= total - 1 && total > 1) maybeFinished();   // 读完票照旧当场出
        nextVolume(total > 1 && page >= total - 1);   // R39：最后一页出现“下一卷”
        savePending = true;
        ui.removeCallbacks(saveNow);
        ui.postDelayed(saveNow, SAVE_DELAY_MS);
    }

    /** 还有没写下去的翻页进度：马上写（读进度之前、离开阅读器时）。 */
    private void flushSave() {
        if (!savePending || stale) return;
        ui.removeCallbacks(saveNow);
        saveNow.run();
    }

    private void savePageNow() {
        if (openFailed) return;   // 没打开成：没有进度可存，也别把“上次阅读时间”写成现在
        try {
            int total = isPdf ? pdfPages : pages.size();
            if (total <= 0) {
                // 整本还没分完页（先显示的那一页）：只记位置，不动页码和总页数
                if (!isPdf && provIndex >= 0) {
                    SharedPreferences p0 = prefs();
                    SharedPreferences.Editor e = p0.edit();
                    if (p0.getInt("c:" + path, -1) != provIndex || p0.getInt("o:" + path, -1) != provStart) e.putLong(KO_MOVED + path, System.currentTimeMillis());
                    e.putInt("c:" + path, provIndex).putInt("o:" + path, provStart)
                        .putLong("r:" + path, System.currentTimeMillis()).remove("hr:" + path);
                    // 从目录跳到了别的章：续读时先读的那个文件也要跟着改（以前这里只在同一章里往后翻，文件名不会变）
                    if (provChapter != null && provChapter.entry != null) e.putString("e:" + path, provChapter.entry);
                    e.apply();
                }
                return;
            }
            Journal.notePage(this, path, bookTitle, page + 1, total);   // 周票：这一天读到第几页
            SharedPreferences p0 = prefs();
            SharedPreferences.Editor e = p0.edit();
            // 位置真的变了才记“本机最后一次读到别处”的时间（r: 在书库点开书时就被改成“现在”，不能拿来比 KOReader 那边新不新）
            if (isPdf ? p0.getInt("p:" + path, -1) != page : (!pages.isEmpty() && (p0.getInt("c:" + path, -1) != pages.get(Math.max(0, Math.min(pages.size() - 1, page))).chapter
                    || p0.getInt("o:" + path, -1) != pages.get(Math.max(0, Math.min(pages.size() - 1, page))).start))) e.putLong(KO_MOVED + path, System.currentTimeMillis());
            e.putInt("p:" + path, page).putInt("t:" + path, total)
                 .putInt("s:" + path, textSize);       // p: / t: 还给图书馆算百分比
            e.putLong("r:" + path, System.currentTimeMillis()).remove("hr:" + path);   // 上次阅读时间：书库“最近”排序用
            if (!isPdf && !pages.isEmpty()) {
                Page cur = pages.get(Math.max(0, Math.min(pages.size() - 1, page)));
                e.putInt("c:" + path, cur.chapter).putInt("o:" + path, cur.start);
                // 进度同步用：这一页开头的几十个字（外部阅读器靠它找到同一处），书名
                if (cur.chapter < chapters.size() && chapters.get(cur.chapter).text != null) {
                    String tx = chapters.get(cur.chapter).text;
                    String sn = tx.substring(Math.min(tx.length(), cur.start), Math.min(tx.length(), cur.start + 60)).replace("\n", "").replace("\r", "").replace(String.valueOf(Epub.IMG), "").replace(String.valueOf(Epub.INL), "").trim();
                    if (sn.length() > 40) sn = sn.substring(0, 40);
                    if (sn.length() > 0) e.putString("sn:" + path, sn);
                }
                if (bookTitle != null && bookTitle.length() > 0) e.putString("ti:" + path, bookTitle);
                // 下次打开时先只排这一页用：EPUB 这一章的文件名、排版条件、页脚左边那句
                if (cur.chapter < chapters.size() && chapters.get(cur.chapter).entry != null) e.putString("e:" + path, chapters.get(cur.chapter).entry);
                int ti = curToc();
                if (ti >= 0) e.putString("ch:" + path, toc.get(ti).title);   // 方块主页“继续阅读”显示的章名
                else if (chapters.size() > 1 && cur.chapter < chapters.size()) e.putString("ch:" + path, String.valueOf(chapters.get(cur.chapter).title));
                e.putString("st:" + path, geometry().sig).putString("fl:" + path, leftBase);
            }
            e.apply();   // 翻页时不在主线程同步写盘
            koPush();    // KOReader 进度同步（节流在 KoSync 里）
        } catch (Throwable ignored) { }
    }

    @Override protected void onResume() {
        super.onResume();
        if (stale) return;
        if (leftSig != null) {
            String was = leftSig;
            leftSig = null;
            if (!new File(path).isFile()) { stale = true; VeraToast.show(getApplicationContext(), "这本书已经移走或删除了"); finish(); overridePendingTransition(0, 0); return; }
            if (!openFailed && !was.equals(bookSig())) { reopen("settings, progress or file changed while away"); return; }
        }
        if (koAgain) { koAgain = false; koRecheck(); }
        flipCount(true);
        animOn(true);
        if (isPdf && img != null) img.resumeEink();
        tracker().resume(SystemClock.uptimeMillis(), System.currentTimeMillis(), new File(HostLink.CTL + "sleep").exists());
        resumedNow = true;
        BootResume.noteReader(this, path);
        // 阅读器一直开着、在手机 / 电脑上接着读了：回来时也看一眼 .vdsync/inbox（打开书时 load 里也看）
        if (!isPdf && !pages.isEmpty()) {
            int sp = syncedPage();
            if (sp >= 0 && sp != page) { pushBack(page); page = sp; showText(); }
        }
        perfReceiver(true);
        if (content != null && !vertical && !isPdf) content.afterDraw = prerenderNext;   // onStop 放掉了：回到前台这一页重画后再排下一页（不另外 invalidate，墨水屏不多刷一次）
        Stats.sampleBattery(this);
        if (framed) { StatusBarService.setSuppressed(false); StatusBarService.refresh(this); }
        if (headBar != null && footBar != null) configureBars();
        if (!minimal && footBar != null) repaintBars();
    }

    /**
     * 页眉页脚上的时间只在翻页时取（墨水屏：不开定时器、不每分钟局部刷一次，见 tests/reader-bars-test.sh）。
     * 但停在一页时开菜单 / 对话框再关上，屏幕本来就要重画，那一刻顺手把时间更新到现在（12-22 走查：PDF 打开时 3:55，
     * 菜单顶上已经 3:56，选完“漫画深黑”回到页面底栏还是 3:55）。只改时间那一格，字没变就什么都不动。
     */
    private void tickBarsClock() {
        if (destroyed || minimal || bars == null || lastBars == null || headBar == null || footBar == null) return;
        if (!(bars.uses(ReaderBars.TIME) || bars.uses(ReaderBars.CLOCK_BATT))) return;
        String now = Ui.clock(this);
        if (now.equals(lastBars.clock)) return;
        lastBars.clock = now;
        ReaderBars.Tr tr = ReaderBarsSheet.tr();
        for (ReaderBarsView v : new ReaderBarsView[] { headBar, footBar }) {
            ReaderBars.Bar b = v.top ? bars.head : bars.foot;
            if (b.on) v.setTexts(ReaderBars.cell(b.cells.get(0), lastBars, tr), ReaderBars.cell(b.cells.get(1), lastBars, tr), ReaderBars.cell(b.cells.get(2), lastBars, tr));
        }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) tickBarsClock();   // 对话框、选单关掉回到页面
    }

    @Override protected void onPause() {
        cancelLongPress();
        stopAutoTurn(null);
        resumedNow = false;
        perfReceiver(false);
        opening = false;
        if (stale) { super.onPause(); return; }
        flipCount(false);
        animOn(false);
        if (isPdf && img != null) img.pauseEink();
        boolean sleeping = new File(HostLink.CTL + "sleep").exists();
        tracker().pause(SystemClock.uptimeMillis(), System.currentTimeMillis(), sleeping);
        recordReading();
        savePending = true;
        flushSave();
        exportProgress();
        leftSig = bookSig();
        StatusBarService.setSuppressed(false);
        StatusBarService.refresh(this);
        super.onPause();
    }

    /** 离开阅读器时把全部进度写进书库的 .vdsync/progress.json（手机 / 电脑管理工具读）。 */
    private void exportProgress() {
        final SharedPreferences p = prefs();
        String v = "?";
        try { v = String.valueOf(getPackageManager().getPackageInfo(getPackageName(), 0).versionCode); } catch (Throwable ignored) { }
        final String dev = "VeraDroid VeraHome " + v;
        new Thread(new Runnable() { @Override public void run() { ProgressSync.export(p, dev); } }, "progress-export").start();
    }

    // ------------------------------------------------------------------ KOReader 进度同步（R32，KoSync / KoSyncApi）

    /** 本机最后一次真的翻到别处的时间（reader 偏好，按路径，改名时跟着迁）：和 KOReader 那边的进度比谁新用它。 */
    static final String KO_MOVED = "ksr:";
    /** 打开书时拉到的进度（null = 没有 / 没拉到）、这本书的 document、拉之前本机上次读这本书的时间。 */
    private KoSyncApi.Progress koRemote;
    private String koDoc;
    private long koLocalReadMs;
    /** 拉过了、该问的也问过了：这之前不推（不然打开时的旧位置会先把 KOReader 那边更新的进度盖掉）。 */
    private boolean koStarted, koReady, koAsking;
    /** 打开时没问到服务器（没网 / 超时 / 出错）：先不推，下次要推的时候再拉一次（最多一分钟一次）。 */
    private boolean koPullFailed;
    private long koPullAt;
    /** 对方（别的设备）比这里靠前：读到这个百分比附近以前不自动上传（KoSyncApi.holdUntil）；0 = 不用等。 */
    private double koHold;
    /** EPUB 书脊里的 xhtml 文件（DocFragment 序号用），后台读。 */
    private volatile List<String> koSpine;
    private android.content.BroadcastReceiver koScreenOff;
    private final Runnable koCheck = new Runnable() { @Override public void run() { koMaybeOffer(); } };

    private void koStart(long localReadMs) {
        if (koStarted) return;
        koStarted = true;
        if (!KoSync.enabled(this)) return;
        koLocalReadMs = localReadMs;
        if ("epub".equals(ext)) {
            final File f = new File(path);
            new Thread(new Runnable() { @Override public void run() { koSpine = Epub.spineEntries(f); } }, "kosync-spine").start();
        }
        koScreenOff = new android.content.BroadcastReceiver() {
            @Override public void onReceive(android.content.Context c, Intent i) { flushSave(); koPush(); }
        };
        try { registerReceiver(koScreenOff, new android.content.IntentFilter(Intent.ACTION_SCREEN_OFF)); } catch (Throwable t) { koScreenOff = null; }
        koPull();
    }

    /** 从桌面又点开同一本：和刚打开时一样问一次服务器，对方更新就问要不要跳；问到之前不推。书不重新加载。 */
    private boolean koAgain;
    private void koRecheck() {
        if (!koStarted || koAsking || openFailed) return;   // 还没读到 load 那一步：它自己会拉
        long moved = prefs().getLong(KO_MOVED + path, 0);
        koStop();
        koStarted = false; koReady = false; koPullFailed = false;
        koRemote = null; koHold = 0;
        koStart(moved);
    }

    private void koPull() {
        koPullFailed = false;
        koPullAt = android.os.SystemClock.elapsedRealtime();
        KoSync.pull(this, path, new KoSync.Pulled() { @Override public void done(String doc, KoSyncApi.Progress remote, boolean failed) {
            if (destroyed) return;
            // 没问到服务器不等于服务器上没有记录：这时把本机的位置推上去，网络一恢复就可能盖掉 KOReader 那边更靠前的进度（#677）
            if (failed) { koPullFailed = true; return; }
            koDoc = doc; koRemote = remote;
            if (remote == null) { koReady = true; koPush(); return; }
            koMaybeOffer();
        } });
    }

    /** 现在的位置写成 {progress, 百分比}；还算不出（没分完页、EPUB 书脊还没读到）返回 null。 */
    private Object[] koHere() {
        if (isPdf) {
            if (pdfPages <= 0) return null;
            return new Object[] { KoSyncApi.pdfProgress(page), KoSyncApi.percent(page, pdfPages) };
        }
        if (pages.isEmpty()) return null;
        Page cur = pages.get(Math.max(0, Math.min(pages.size() - 1, page)));
        double pct = KoSyncApi.percent(page, pages.size());
        if ("epub".equals(ext)) {
            List<String> sp = koSpine;
            if (sp == null || cur.chapter >= chapters.size()) return null;
            int frag = KoSyncApi.fragmentForEntry(sp, chapters.get(cur.chapter).entry);
            return new Object[] { frag > 0 ? KoSyncApi.epubProgress(frag) : KoSyncApi.ownProgress(cur.chapter, cur.start), pct };
        }
        return new Object[] { KoSyncApi.ownProgress(cur.chapter, cur.start), pct };
    }

    /** 翻页停下（savePageNow）、退出书（onPause）、息屏时：交给 KoSync 节流后推。 */
    private void koPush() {
        if (!koReady && koPullFailed && !koAsking && android.os.SystemClock.elapsedRealtime() - koPullAt >= 60000L) { koPull(); return; }
        if (!koReady || koAsking) return;
        Object[] h = koHere();
        if (h == null) return;
        // 每次都按拉到的那条记录重算，不是存一次用到底：“跳过去”以后 5 页之内按返回键会退回跳之前的位置，
        // 以前这时等待已经清掉，落后的位置照常上传（走查 12-27：服务器 61% 被改回 9.58%，#677 没堵全）。
        // 读者自己点“上传本书进度”以后 koRemote 清空，就不再拦。
        koHold = KoSyncApi.holdUntil(koRemote, KoSync.deviceId(this), (Double) h[1]);
        if (!KoSyncApi.mayPush(koHold, (Double) h[1])) return;   // 对方更靠前，这里还没追上：不把落后的进度推上去
        KoSync.offer(this, path, (String) h[0], (Double) h[1]);
    }

    /** 拉到的进度和分好的页都有了：差得多、对方更新，就问一句；不静默跳。 */
    private void koMaybeOffer() {
        if (koReady || koAsking || destroyed) return;
        final KoSyncApi.Progress r = koRemote;
        int total = isPdf ? pdfPages : pages.size();
        if (r == null || total <= 0) return;   // 分完页（installPages / showPdfFirst）再来
        double local = KoSyncApi.percent(page, total);
        // 对方更靠前：不管这次问不问、读者选哪个，追上以前都不自动上传（选“跳过去”以后位置一样，下面清掉）
        koHold = KoSyncApi.holdUntil(r, KoSync.deviceId(this), local);
        if (!KoSyncApi.shouldOffer(r, KoSync.deviceId(this), local, koLocalReadMs, KoSync.dismissed(this, koDoc))) {
            Object[] h = koHere();
            if (h != null) KoSync.sameAsRemote(koDoc, r, (String) h[0], (Double) h[1]);
            koReady = true;
            koPush();
            return;
        }
        koAsking = true;
        String pct = String.valueOf(Math.round(r.percentage * 100));
        String dev = KoSyncApi.shownDevice(r.device);
        String msg = dev.length() > 0 ? L.f("KOReader 上读到了 {0}%（{1}），跳过去？", pct, dev) : L.f("KOReader 上读到了 {0}%，跳过去？", pct);
        final String doc = koDoc;
        android.app.Dialog d = new VeraDialog.Builder(this).title("KOReader 进度同步").message(msg)
            .negative("留在这里", new Runnable() { @Override public void run() { KoSync.dismiss(ReaderActivity.this, doc, r.timestamp); koDone(); } })
            .positive("跳过去", new Runnable() { @Override public void run() { koJump(r); koHold = 0; koDone(); } })
            .show();
        if (d == null) { koDone(); return; }
        // 点对话框外面 / 返回键关掉：当作“留在这里”但不记下（下次打开再问）；按钮的动作先跑完再看
        d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface di) { ui.post(new Runnable() { @Override public void run() { if (koAsking) koDone(); } }); }
        });
    }

    private void koDone() {
        koAsking = false;
        koReady = true;
        koPush();
    }

    /** 菜单里的“上传本书进度”：读者自己要传，不管对方是不是更靠前，现在就传，传完说一声（#677 / #696）。 */
    private void koManualPush() {
        Object[] h = koHere();
        if (h == null) { VeraToast.show(this, "这本书还在排版，稍等一下再传"); return; }
        final String pct = String.valueOf(Math.round(((Double) h[1]) * 100));
        VeraToast.show(this, "正在上传进度…");
        KoSync.pushNow(this, path, (String) h[0], (Double) h[1], new KoSync.Pushed() { @Override public void done(String why) {
            if (destroyed) return;
            if (why != null) { VeraToast.show(ReaderActivity.this, L.f("进度没有传上去：{0}", L.t(why))); return; }
            koRemote = null; koHold = 0; koPullFailed = false; koReady = true;   // 读者自己定了以这里为准：服务器上现在是本机的记录，以后照常自动上传
            VeraToast.show(ReaderActivity.this, L.f("已上传本书进度：{0}%", pct));
        } });
    }

    /** 菜单里的“拉取最新进度”：现在问一次服务器，告诉读者那边读到哪了；和这里不一样就问跳不跳（不静默跳）。 */
    private void koManualPull() {
        if (koAsking) return;
        VeraToast.show(this, "正在拉取进度…");
        KoSync.pull(this, path, new KoSync.Pulled() { @Override public void done(String doc, final KoSyncApi.Progress r, boolean failed) {
            if (destroyed || koAsking) return;
            if (failed) { VeraToast.show(ReaderActivity.this, "没有连上同步服务器，稍后再试"); return; }
            koDoc = doc; koRemote = r; koPullFailed = false;
            if (r == null) { koReady = true; VeraToast.show(ReaderActivity.this, "服务器上还没有这本书的进度"); return; }
            int total = isPdf ? pdfPages : pages.size();
            if (total <= 0) { VeraToast.show(ReaderActivity.this, "这本书还在排版，稍等一下再拉"); return; }
            double local = KoSyncApi.percent(page, total);
            String pct = String.valueOf(Math.round(r.percentage * 100));
            if (KoSyncApi.samePlace(r.percentage, local)) {
                koHold = 0; koReady = true;
                VeraToast.show(ReaderActivity.this, L.f("服务器上也是 {0}%，和这里一样", pct));
                return;
            }
            koHold = KoSyncApi.holdUntil(r, KoSync.deviceId(ReaderActivity.this), local);
            String dev = KoSyncApi.shownDevice(r.device);
            String here = String.valueOf(Math.round(local * 100));
            String msg = dev.length() > 0 ? L.f("服务器上读到了 {0}%（{1}），这里是 {2}%。跳过去？", pct, dev, here)
                                          : L.f("服务器上读到了 {0}%，这里是 {1}%。跳过去？", pct, here);
            koAsking = true;
            android.app.Dialog d = new VeraDialog.Builder(ReaderActivity.this).title("KOReader 进度同步").message(msg)
                .negative("留在这里", new Runnable() { @Override public void run() { koAsking = false; koReady = true; } })
                .positive("跳过去", new Runnable() { @Override public void run() { koJump(r); koHold = 0; koAsking = false; koReady = true; } })
                .show();
            if (d == null) { koAsking = false; koReady = true; return; }
            d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                @Override public void onDismiss(android.content.DialogInterface di) { ui.post(new Runnable() { @Override public void run() { if (koAsking) { koAsking = false; koReady = true; } } }); }
            });
        } });
    }

    /** 跳到拉到的进度：PDF 按页码；EPUB 能认出 DocFragment 就先定到那一章、再在章里按百分比；本机自己的格式按章节 + 位置；别的按百分比。 */
    private void koJump(KoSyncApi.Progress r) {
        int total = isPdf ? pdfPages : pages.size();
        if (total <= 0) return;
        int to = -1;
        if (isPdf) {
            to = KoSyncApi.pdfPage(r.progress);
            if (to >= total) to = -1;
        } else {
            int[] own = KoSyncApi.ownPosition(r.progress);
            if (own != null && own[0] < chapters.size()) to = pageAt(own[0], own[1]);
            int frag = KoSyncApi.fragmentOf(r.progress);
            if (to < 0 && frag > 0 && koSpine != null) {
                List<String> entries = new ArrayList<String>();
                for (Chapter c : chapters) entries.add(c.entry);
                int ci = KoSyncApi.chapterForFragment(koSpine, entries, frag);
                if (ci >= 0 && ci < chapterStart.size()) {
                    int first = chapterStart.get(ci), last = ci + 1 < chapterStart.size() ? chapterStart.get(ci + 1) - 1 : total - 1;
                    to = KoSyncApi.targetPage(r.percentage, total, first, last);
                }
            }
        }
        if (to < 0) to = KoSyncApi.targetPage(r.percentage, total, -1, -1);
        jump(to, true);
    }

    private void koStop() {
        if (koScreenOff != null) { try { unregisterReceiver(koScreenOff); } catch (Throwable ignored) { } koScreenOff = null; }
    }

    @Override protected void onDestroy() {
        destroyed = true;
        koStop();
        opening = false;
        pdfGen++;
        gone = true;
        preGen++;
        preWorker.shutdown();
        if (content != null) { content.afterDraw = null; content.setPrerendered(null, null); }
        preBufs[0] = preBufs[1] = null;
        if (imgPre != null && imgPre != imgBitmap) imgPre.recycle();
        imgPre = null;
        ui.removeCallbacksAndMessages(null);
        if (inlStore != null) { inlStore.onLoaded = null; inlStore.clear(); }
        if (inlAcquired) { inlAcquired = false; Epub.inlineRelease(); }
        // 关文档也排在 PDF 线程上：等正在渲染的那一页画完再关。以前这里最多等 2 秒就关，大 PDF 一页要画 4 秒多，
        // close() 因为页面还开着失败，文档留给 finalize 去关；finalize 又要等全局的 PDF 锁，超过 10 秒整个桌面进程被杀（实测连开 4 次就崩）。
        try {
            pdfWorker.execute(new Runnable() {
                @Override public void run() {
                    try { if (img != null) img.close(); } catch (Throwable ignored) { }
                }
            });
        } catch (Throwable ignored) { }
        pdfWorker.shutdown();
        if (pdfView != null) pdfView.setImageDrawable(null);
        hideImage();
        if (pageRoot != null) pageRoot.setBackground(null);
        if (counted) {
            counted = false;
            synchronized (ReaderActivity.class) {
                if (liveInstances > 0) liveInstances--;
                if (liveInstances == 0) releaseBgCaches();
            }
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ display / fonts

    private void loadStyle() {
        try {
            SharedPreferences p = prefs();
            SharedPreferences home = Store.prefs(this, "home");
            textSize = p.getInt("size", 22);
            fontPath = p.getString("font", home.getString("reader_font_path", null));
            fontName = p.getString("fontName", home.getString("reader_font_name", "系统默认"));
            lineSpacing = p.getFloat("line", 1.35f);
            marginDp = p.getInt("margin", 24);
            vmarginDp = Math.max(16, Math.min(80, p.getInt("vmargin", 32)));
            align = Math.max(0, Math.min(2, p.getInt("align", 0)));
            paraSpacing = p.getFloat("para", 0.35f);
            indent = p.getInt("indent", 0);
            minimal = p.getBoolean("minimal", false);
            bars = ReaderBars.parse(p.getString("bars", null));   // 没存过 = “经典”（升级前的页脚）
            JustifiedText.hlStyle = Math.max(0, Math.min(2, p.getInt("hlstyle", 0)));
            vertical = p.getBoolean("vertical", false);
            vflip = p.getBoolean("vflip", false);
            int land = p.getInt("land", 0);
            rot = land == 1 ? 270 : land == 2 ? 90 : 0;
            zhMode = Math.max(0, Math.min(2, p.getInt("zh", 0)));
            if (p.contains("fontWeight")) fontWeight = Math.max(0, Math.min(2, p.getInt("fontWeight", 0)));
            else fontWeight = p.getBoolean("bold", false) ? 2 : 0;
            tapMode = p.getInt("tapmode", 0);
            chapterPage = p.getBoolean("chpage", true);
            richOn = p.getBoolean("rich", true); chapHead = p.getBoolean("chaphead", true); dropCap = p.getBoolean("dropcap", false);
            chapSize = ReaderStyle.clampChapSize(p.getInt("chapsize", ReaderStyle.CHAP_SIZE_DEFAULT));
            chapAlign = ReaderStyle.clampChapAlign(p.getInt("chapalign", ReaderStyle.CHAP_ALIGN_CENTER));
            chapLine = ReaderStyle.clampChapLine(p.getInt("chapline", ReaderStyle.CHAP_LINE_DEFAULT));
            edgeLight = p.getBoolean("edgelight", true);
            lpLookup = p.getBoolean("lplookup", false);
            bgMode = Math.max(0, Math.min(BG_L.length - 1, p.getInt("bg", 0)));
            bgImg = p.getString("bgimg", null);
            bgAlpha = Math.max(0, Math.min(100, p.getInt("reader_bg_alpha", 100)));
        } catch (Throwable ignored) { }
    }

    /** #405：章节另起一页（TXT）开 / 关：整本重新分页，停在同一段文字。 */
    private void setChapterPage(boolean on) {
        if (on == chapterPage) return;
        chapterPage = on;
        saveStyle();
        rebuildKeepPosition();
    }

    /** R41 / R51 的开关：整本重新分页，停在同一段文字。which：0 粗斜体和标题、1 章首美化、2 首字下沉。 */
    private void setStyleOpt(int which, boolean on) {
        if (which == 0) { if (richOn == on) return; richOn = on; }
        else if (which == 1) { if (chapHead == on) return; chapHead = on; }
        else { if (dropCap == on) return; dropCap = on; }
        saveStyle();
        if (isPdf || isPdfExt()) return;
        rebuildKeepPosition();
    }

    private void saveStyle() {
        try {
            prefs().edit().putInt("size", textSize).putString("font", fontPath).putString("fontName", fontName)
                .putFloat("line", lineSpacing).putInt("margin", marginDp).putInt("vmargin", vmarginDp).putInt("align", align)
                .putFloat("para", paraSpacing).putInt("indent", indent).putBoolean("minimal", minimal).putBoolean("vertical", vertical).putInt("zh", zhMode).putBoolean("bold", fontWeight == 2).putInt("fontWeight", fontWeight).putInt("tapmode", tapMode)
                .putBoolean("chpage", chapterPage).putBoolean("rich", richOn).putBoolean("chaphead", chapHead).putBoolean("dropcap", dropCap)
                .putInt("chapsize", chapSize).putInt("chapalign", chapAlign).putInt("chapline", chapLine).putBoolean("edgelight", edgeLight).putBoolean("lplookup", lpLookup)
                .putInt("bg", bgMode).putString("bgimg", bgImg).putInt("reader_bg_alpha", bgAlpha).commit();
            Store.prefs(this, "home").edit().putString("reader_font_path", fontPath)
                .putString("reader_font_name", fontName).commit();
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------ 阅读背景：纯白 / 浅灰 / 纸张纹理 / 自己的图片

    static final String[] BG_L = { "纯白", "浅灰", "纸张", "图片" };
    static final String[] BG_ALPHA_L = { "0%", "20%", "40%", "60%", "80%", "100%" };
    static final int[] BG_ALPHA_V = { 0, 20, 40, 60, 80, 100 };
    /** 图片背景最深处的墨量（255 = 原图）：压到 22% 以内（网点最密 4 / 16），黑字的对比度不受影响，墨水屏上只是一层淡淡的底纹。 */
    private static final int BG_KEEP = 56;
    private int bgMode;
    private int bgAlpha = 100;
    private String bgImg;
    private FrameLayout pageRoot;
    /** 处理好的背景图（屏幕大小的 8 位墨量图），几个阅读器窗口共用；换了图 / 屏幕大小才重做。 */
    private static Bitmap bgInk;
    private static String bgInkKey = "";

    private String bgKey(File f, int w, int h) { return f.getAbsolutePath() + "|" + f.lastModified() + "|" + f.length() + "|" + w + "x" + h + "|" + BG_KEEP + "|dots"; }

    /** 后台线程：图片背景的墨量图（内存里有就用，没有读缓存文件，再没有才解码原图）。 */
    private Bitmap loadBgInk() {
        if (bgImg == null) return null;
        File f = new File(bgImg);
        if (!f.isFile()) return null;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = scrW(), h = scrH();
        String key = bgKey(f, w, h);
        synchronized (ReaderActivity.class) {
            if (bgInk != null && !bgInk.isRecycled() && key.equals(bgInkKey)) return bgInk;
            File dir = Store.cache("readerbg");
            File cf = new File(dir, Integer.toHexString(key.hashCode()) + ".a8");
            if (!cf.isFile()) { File[] old = dir.listFiles(); if (old != null) for (File o : old) o.delete(); }
            Bitmap b = Theme.inkImage(f, w, h, BG_KEEP, cf);
            if (b == null) return null;
            bgInk = b; bgInkKey = key;   // 旧的那张可能还画在别的阅读器窗口上：不 recycle，交给 GC
            return b;
        }
    }

    /**
     * 纹理都用纯黑的小点（网点）画：墨水屏的“对比度”设置会把很淡的灰拉成白（真机上对比度 2.2 时 #EAEAEA 整个变白），纯黑点不受影响。
     * 浅灰 = 4×4 里 2 个点（12%）；纸张 = 随机的稀疏颗粒（约 3%）。都是平铺的小块，翻页时画起来和纯色一样快。
     */
    private static Bitmap greyTile, paperTile;
    private static synchronized Bitmap greyTile() {
        if (greyTile != null) return greyTile;
        byte[] px = new byte[16];
        for (int i = 0; i < 16; i++) px[i] = (byte) (Theme.BAYER[i] < 2 ? 255 : 0);
        Bitmap b = Bitmap.createBitmap(4, 4, Bitmap.Config.ALPHA_8);
        b.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(px));
        return greyTile = b;
    }
    private static synchronized Bitmap paperTile() {
        if (paperTile != null && !paperTile.isRecycled()) return paperTile;
        int n = 256;
        byte[] px = new byte[n * n];
        java.util.Random r = new java.util.Random(7);
        for (int i = 0; i < px.length; i++) if (r.nextInt(1000) < 22) px[i] = (byte) 255;
        // 几处两三个点连在一起的小颗粒（纸浆里的杂质），不画横竖的直线：平铺以后直线会排成看得出的格子
        for (int k = 0; k < 90; k++) {
            int x = r.nextInt(n), y = r.nextInt(n);
            px[y * n + x] = (byte) 255;
            px[((y + r.nextInt(2)) % n) * n + (x + 1) % n] = (byte) 255;
        }
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ALPHA_8);
        b.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(px));
        return paperTile = b;
    }

    /**
     * 阅读背景：平铺的网点第一次画的时候铺成一张屏幕大小的 8 位墨量图（软件渲染下平铺着画每次要 30 ms 左右），
     * 之后和图片背景一样：白底上按墨量贴一张 8 位图（测试机实测 10–15 ms；合成成 RGB_565 再贴反而要 20 ms，要做格式转换）。
     * 铺好的图几个阅读器窗口共用，换了背景 / 屏幕大小才重做。
     */
    private static Bitmap spread, spreadFrom;
    private static int spreadW, spreadH;

    private static synchronized Bitmap spread(Bitmap tile, int w, int h) {
        if (spread != null && !spread.isRecycled() && spreadFrom == tile && spreadW == w && spreadH == h) return spread;
        int tw = tile.getWidth(), th = tile.getHeight();
        byte[] t = new byte[tile.getRowBytes() * th];
        tile.copyPixelsToBuffer(java.nio.ByteBuffer.wrap(t));
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8);
        int stride = b.getRowBytes(), trb = tile.getRowBytes();
        byte[] out = new byte[stride * h];
        for (int y = 0; y < h; y++) {
            int src = (y % th) * trb, dst = y * stride;
            for (int x = 0; x < w; x += tw) System.arraycopy(t, src, out, dst + x, Math.min(tw, w - x));
        }
        b.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(out));
        spread = b; spreadFrom = tile; spreadW = w; spreadH = h;
        return b;
    }

    /** 最后一个阅读器实例退出时释放整屏背景位图缓存，避免在 512MB 设备上常驻占用内存。 */
    private static synchronized void releaseBgCaches() {
        if (bgInk != null) {
            if (!bgInk.isRecycled()) bgInk.recycle();
            bgInk = null;
            bgInkKey = "";
        }
        if (spread != null) {
            if (!spread.isRecycled()) spread.recycle();
            spread = null;
            spreadFrom = null;
            spreadW = 0;
            spreadH = 0;
        }
        if (paperTile != null) {
            if (!paperTile.isRecycled()) paperTile.recycle();
            paperTile = null;
        }
    }

    private static final class BgDrawable extends android.graphics.drawable.Drawable {
        private final Bitmap ink; private final boolean tile; private final int alphaPct;
        private final android.graphics.Paint p = new android.graphics.Paint();
        private int logged;
        BgDrawable(Bitmap ink, boolean tile, int alphaPct) {
            this.ink = ink; this.tile = tile; this.alphaPct = Math.max(0, Math.min(100, alphaPct));
            p.setColor(Color.BLACK);
            p.setAlpha(this.alphaPct * 255 / 100);
        }
        @Override public void draw(android.graphics.Canvas c) {
            long t0 = logged < 3 ? System.nanoTime() : 0;
            android.graphics.Rect r = getBounds();
            c.drawColor(Color.WHITE);
            if (alphaPct <= 0 || ink.isRecycled() || r.width() <= 0 || r.height() <= 0) return;
            Bitmap b = tile ? spread(ink, r.width(), r.height()) : ink;
            if (b == null || b.isRecycled()) return;
            if (r.width() == b.getWidth() && r.height() == b.getHeight()) c.drawBitmap(b, r.left, r.top, p);
            else c.drawBitmap(b, null, r, p);
            // 前几次记一下画背景用了多久（翻页时多出来的就是这一点）
            if (logged < 3) { logged++; android.util.Log.i("VeraPerf", "reader bg " + (tile ? "tile" : "image") + " draw " + (System.nanoTime() - t0) / 1000 + " us"); }
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }

    /** 按 bgMode 换背景。图片背景还没处理好时先白底，后台做好再贴（只有第一次选图时会这样）。 */
    private void applyBackground() {
        if (pageRoot == null) return;
        // 有背景图时整页都由 pageRoot 画（不透明），窗口自己的白底不用再涂一遍（每翻一页省一次整屏填充）
        getWindow().setBackgroundDrawable(bgMode == 0 ? new android.graphics.drawable.ColorDrawable(Color.WHITE) : null);
        if (bgMode == 1) pageRoot.setBackground(new BgDrawable(greyTile(), true, bgAlpha));
        else if (bgMode == 2) pageRoot.setBackground(new BgDrawable(paperTile(), true, bgAlpha));
        else if (bgMode == 3) {
            Bitmap b = bgInk;
            File f = bgImg == null ? null : new File(bgImg);
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            if (b != null && !b.isRecycled() && f != null && bgKey(f, scrW(), scrH()).equals(bgInkKey)) { pageRoot.setBackground(new BgDrawable(b, false, bgAlpha)); return; }
            pageRoot.setBackgroundColor(Color.WHITE);
            new Thread(new Runnable() { @Override public void run() {
                final Bitmap nb = loadBgInk();
                ui.post(new Runnable() { @Override public void run() {
                    if (isDestroyed() || destroyed || bgMode != 3) return;
                    if (nb == null) { VeraToast.show(ReaderActivity.this, "背景图片打不开，先用白底"); return; }
                    if (nb.isRecycled()) return;
                    pageRoot.setBackground(new BgDrawable(nb, false, bgAlpha));
                } });
            } }, "reader-bg").start();
        } else pageRoot.setBackgroundColor(Color.WHITE);
    }

    private int bgAlphaIndex() {
        int best = BG_ALPHA_V.length - 1;
        for (int i = 0; i < BG_ALPHA_V.length; i++) if (Math.abs(BG_ALPHA_V[i] - bgAlpha) < Math.abs(BG_ALPHA_V[best] - bgAlpha)) best = i;
        return best;
    }

    private void setBg(int mode) {
        if (mode == 3 && (bgImg == null || !new File(bgImg).isFile())) { pickBgImage(); return; }
        bgMode = mode; saveStyle(); applyBackground();
    }

    /** 选背景图：和桌面壁纸同一批文件夹（VeraDroid/wallpaper、Pictures、Download、Kindle 的 documents……）。 */
    private void pickBgImage() {
        new Thread(new Runnable() { @Override public void run() {
            final List<File> imgs = Theme.findImages();
            ui.post(new Runnable() { @Override public void run() {
                if (isDestroyed()) return;
                if (imgs.isEmpty()) {
                    new VeraDialog.Builder(ReaderActivity.this).title("阅读背景")
                        .message("没有找到图片。\n\n用传书网页上传，或者把 jpg / png 放进内部存储的 VeraDroid/wallpaper 文件夹、Kindle 的 documents 文件夹，再来选。")
                        .positive("知道了", null).show();
                    return;
                }
                String[] names = new String[imgs.size()];
                for (int i = 0; i < names.length; i++) names[i] = imgs.get(i).getName() + "\n" + Theme.placeLabel(imgs.get(i)) + " · " + Math.max(1, imgs.get(i).length() / 1024) + " KB";
                new VeraDialog.Builder(ReaderActivity.this).title("选择背景图片").items(names, new VeraDialog.OnPick() {
                    @Override public void onPick(int which) {
                        bgImg = imgs.get(which).getAbsolutePath();
                        bgMode = 3; saveStyle();
                        VeraToast.show(ReaderActivity.this, "正在处理背景图片…");
                        applyBackground();
                        if (sheetOpen == 3) openSheet(3);
                    }
                }).negative("取消", new Runnable() { @Override public void run() { if (sheetOpen == 3) openSheet(3); } }).show();
            } });
        } }, "reader-bg-pick").start();
    }

    private void applyStyle() {
        if (content == null) return;
        content.setTypeface(typeface());
        content.setTextSize(textSize);
        applyFontWeight(content.getPaint(), content.getTextSize());
        content.setLineSpacing(0, lineSpacing);
        // 和 buildPages 的排版保持一致。只在不一样时才设：这两个 setter 不比较新旧值，每次都会扔掉排版、整棵控件树重新量一遍（每翻一页都走这里）
        if (content.getBreakStrategy() != android.text.Layout.BREAK_STRATEGY_SIMPLE) content.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        if (content.getHyphenationFrequency() != android.text.Layout.HYPHENATION_FREQUENCY_NONE) content.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        content.setIncludeFontPadding(true);
        int m = dp(marginDp);
        // 中文一行放整数个字，余下的宽度两边平分，左右边距才对称（#380）。和 geometry() 用同一个算法。
        int slack = vertical ? 0 : cjkSlack(content.getPaint(), Math.max(200, Math.min(scrW(), availW > 0 ? availW : scrW()) - 2 * m));
        int[] pads = barsPads(bars);   // 默认 vmarginDp=32 -> 上 34dp 状态栏 / 下 30dp 页脚；页眉页脚要更多时再加（和 geometry() 同一个数）
        content.setPadding(m + slack / 2, pads[0], m + slack - slack / 2, pads[1]);
        content.setGravity(align == 1 ? (Gravity.TOP | Gravity.CENTER_HORIZONTAL) : (Gravity.TOP | Gravity.START));
        content.setJustify(align == 2);
        content.invalidate();
    }

    // 每翻一页都会走到这里：字体文件（18 MB 的霞鹜文楷）只解析一次
    private String cachedFontPath;
    private Typeface cachedTypeface;
    private static final java.util.HashMap<String, Typeface> TF_CACHE = new java.util.HashMap<String, Typeface>();
    private Typeface typeface() {
        if (fontPath != null && fontPath.length() > 0) {
            if (fontPath.equals(cachedFontPath) && cachedTypeface != null) return cachedTypeface;
            try {
                // 进程里共用同一个 Typeface：每打开一本书都新建一个的话，Skia 的字形缓存按字体实例算，第一页的字全要重新光栅化
                File ff = new File(fontPath);
                String key = fontPath + "|" + ff.lastModified() + "|" + ff.length();
                Typeface tf;
                synchronized (TF_CACHE) {
                    tf = TF_CACHE.get(key);
                    if (tf == null) {
                        tf = Typeface.createFromFile(fontPath);
                        if (TF_CACHE.size() >= 3) TF_CACHE.clear();   // 最多留几种（换字体时不无限积累）
                        TF_CACHE.put(key, tf);
                    }
                }
                cachedTypeface = tf;
                cachedFontPath = fontPath;
                return cachedTypeface;
            } catch (Throwable ignored) {
                // remember the failure: savePage()/geometry() call this on every page turn, a corrupt font was re-parsed each time
                cachedFontPath = fontPath; cachedTypeface = Typeface.DEFAULT;
            }
        }
        return Typeface.DEFAULT;
    }

    private float fontWidth() {
        String n = fontName == null ? "" : fontName.toLowerCase(Locale.US);
        if (n.contains("bookerly") || n.contains("baskerville") || n.contains("英文")) return 0.58f;
        if (n.contains("等宽") || n.contains("mono")) return 0.62f;
        return 0.96f;
    }

    /**
     * 改了字号 / 行距 / 边距 / 字体、正文区域高度变了：整本重新分页，停在同一段文字。
     * 以前在主线程上整本重排（buildPages）：大 TXT 在 512 MB 的 PW5 上要十几秒，触摸 5 秒没回应就是 ANR
     * （用户诊断：5 次“Input dispatching timed out”，主线程都在 rebuildKeepPosition → paginate → StaticLayout）。
     * 现在和打开书时一样：先用新排版只排当前这一页马上显示（showFirst 的临时页，可以往后翻），整本在后台线程分完再换上
     * 页表（installPages 按字符位置找回这一页；期间又改了排版，它发现 sig 不对会再来一次）。rebuildGen 丢掉过时的结果。
     */
    private volatile int rebuildGen;
    private int keepChapter = -1, keepOffset;   // 调排版时要留在屏上的那个字；翻到不含它的页就作废

    private void rebuildKeepPosition() {
        if (isPdf || isPdfExt()) return;
        if (pages.isEmpty()) {
            applyStyle();
            Geometry g = geometry();
            if (provChapter != null) {
                int start = skipBreaks(provChapter.text, Math.min(Math.max(0, provStart), provChapter.text.length()));
                provStart = start;
                provEnd = start < provChapter.text.length() ? pageEnd(provChapter.text, start, g) : provChapter.text.length();
                setPageText(styled(provChapter.text, provStart, provEnd), provChapter.text, provStart, provEnd);
                provSavedPage = -1; provSavedTotal = 0;
                paintProvProgress(0);
            }
            List<Chapter> src = !chapters.isEmpty() ? chapters : preChapters;
            if (src != null && !src.isEmpty()) {
                startRepaginate(new ArrayList<Chapter>(src), g);
            }
            return;
        }
        Page cur = pages.get(Math.max(0, Math.min(pages.size() - 1, page)));
        // 按字符位置：换了字号 / 行距 / 边距还停在同一段文字。连着调的时候一直以第一次调之前那一页的开头为准：
        // 以前每次都拿新一页的开头当位置，新的一页又从更前面开始，连点十几下字号就往回跑几十段
        final int chapter = cur.chapter;
        if (ReaderGesture.anchorLost(keepChapter, keepOffset, chapter, cur.start, cur.end)) { keepChapter = chapter; keepOffset = cur.start; }
        final int offset = keepOffset;
        final List<Chapter> chs = new ArrayList<Chapter>(chapters);
        final Geometry g = geometry();
        if (chapter < 0 || chapter >= chs.size()) { buildPages(); page = pageAt(chapter, offset); showText(); return; }
        Chapter c = chs.get(chapter);
        int start = skipBreaks(c.text, Math.min(offset, c.text.length()));
        int end = start < c.text.length() ? pageEnd(c.text, start, g) : c.text.length();
        if (preChapters == null) preChapters = chs;
        pages.clear(); chapterStart.clear();
        applyStyle();
        showFirst(c, chapter, start, end, -1, 0, "");
        startRepaginate(chs, g);
    }

    private void startRepaginate(final List<Chapter> chs, final Geometry g) {
        final int gen = ++rebuildGen;
        new Thread(new Runnable() {
            @Override public void run() {
                if (destroyed || gen != rebuildGen) return;
                final List<Page> pg = new ArrayList<Page>();
                final List<Integer> starts = new ArrayList<Integer>();
                long t0 = SystemClock.uptimeMillis();
                try {
                    paginateCached(new File(path), chs, g, pg, starts, gen);
                } catch (Throwable t) {
                    android.util.Log.w("VeraHome", "reader: repaginate failed", t);
                    ui.post(new Runnable() { @Override public void run() {
                        if (destroyed || isDestroyed() || isFinishing()) return;
                        android.widget.Toast.makeText(ReaderActivity.this, L.t("重排失败，请重试"), android.widget.Toast.LENGTH_SHORT).show();
                    } });
                    return;
                }
                if (destroyed || gen != rebuildGen) return;
                android.util.Log.i("VeraPerf", "reader repaginate: " + pg.size() + " pages in " + (SystemClock.uptimeMillis() - t0) + " ms (background)");
                ui.post(new Runnable() { @Override public void run() {
                    if (destroyed || gen != rebuildGen || isDestroyed() || !pages.isEmpty()) return;
                    installPages(chs, pg, starts, g.sig);
                } });
            }
        }, "reader-repaginate").start();
    }

    private void displayDialog() {
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        PageScrollView sv = new PageScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(10), dp(20), dp(20));
        box.setBackgroundColor(Color.WHITE);
        sv.addView(box);

        TextView h = Ui.text(this, "排版与字体", 24, true);
        box.addView(h);
        box.addView(Ui.rule(this, 1, Color.BLACK));

        // 一键竖排 / 简繁（群反馈 12-11）
        box.addView(Ui.text(this, "排版方向", 17, true));
        LinearLayout dirRow = new LinearLayout(this);
        dirRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] dirL = { "横排", "竖排（从右往左）" };
        for (int i = 0; i < dirL.length; i++) {
            final boolean vv = i == 1;
            dirRow.addView(Ui.button(this, dirL[i], 14, vertical == vv, new View.OnClickListener() {
                @Override public void onClick(View v) { d.dismiss(); setVertical(vv); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(dirRow);
        if (vertical) {
            LinearLayout vfRow = new LinearLayout(this);
            vfRow.setOrientation(LinearLayout.HORIZONTAL);
            final String[] vfL = { "左上一页 右下一页", "左下一页（像纸书）" };
            for (int i = 0; i < vfL.length; i++) {
                final boolean fv = i == 1;
                vfRow.addView(Ui.button(this, vfL[i], 14, vflip == fv, new View.OnClickListener() {
                    @Override public void onClick(View v) { d.dismiss(); setVflip(fv); }
                }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            box.addView(vfRow);
        }
        box.addView(Ui.text(this, "屏幕方向（只转阅读页）", 17, true));
        LinearLayout landRow = new LinearLayout(this);
        landRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < LAND_L.length; i++) {
            final int li = i;
            landRow.addView(Ui.button(this, LAND_L[i], 14, landIndex() == i, new View.OnClickListener() {
                @Override public void onClick(View v) { d.dismiss(); setLand(li); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(landRow);
        box.addView(Ui.text(this, "简繁", 17, true));
        LinearLayout zhRow = new LinearLayout(this);
        zhRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < Zh.LABELS.length; i++) {
            final int zv = i;
            zhRow.addView(Ui.button(this, Zh.LABELS[i], 14, zhMode == i, new View.OnClickListener() {
                @Override public void onClick(View v) { d.dismiss(); setZh(zv); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(zhRow);

        // 字体单独一层（点了出列表）：字体多的时候，整张单子不用再上下翻
        LinearLayout fontRow = new LinearLayout(this);
        fontRow.setOrientation(LinearLayout.HORIZONTAL);
        fontRow.setGravity(Gravity.CENTER_VERTICAL);
        fontRow.setPadding(0, dp(6), 0, dp(2));
        fontRow.addView(Ui.text(this, "字体", 17, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        fontRow.addView(Ui.button(this, fontName + "  ›", 15, false, new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); fontList(); }
        }));
        box.addView(fontRow);

        box.addView(Ui.text(this, "字号", 17, true));
        LinearLayout sizeRow = new LinearLayout(this);
        sizeRow.setOrientation(LinearLayout.HORIZONTAL);
        sizeRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView sizeVal = Ui.text(this, String.valueOf(textSize), 18, true);
        sizeVal.setGravity(Gravity.CENTER);
        sizeRow.addView(Ui.button(this, "A-", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { setTextSize(textSize - 2); sizeVal.setText(String.valueOf(textSize)); }
        }));
        sizeRow.addView(sizeVal, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        sizeRow.addView(Ui.button(this, "A+", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { setTextSize(textSize + 2); sizeVal.setText(String.valueOf(textSize)); }
        }));
        box.addView(sizeRow);

        box.addView(Ui.text(this, "粗细", 17, true));
        LinearLayout boldRow = new LinearLayout(this);
        boldRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] wLabels = { "标准", "偏粗", "加粗" };
        for (int wi = 0; wi < wLabels.length; wi++) {
            final int wVal = wi;
            boldRow.addView(Ui.button(this, wLabels[wi], 14, fontWeight == wi, new View.OnClickListener() {
                @Override public void onClick(View v) { if (fontWeight != wVal) { fontWeight = wVal; saveStyle(); rebuildKeepPosition(); } d.dismiss(); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(boldRow);

        box.addView(Ui.text(this, "行距", 17, true));
        LinearLayout lineRow = new LinearLayout(this);
        lineRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] lineNames = { "紧凑", "标准", "宽松", "很松" };
        float[] lineVals = { 1.2f, 1.4f, 1.6f, 1.8f };
        for (int i = 0; i < lineNames.length; i++) {
            final float lv = lineVals[i];
            View b = Ui.button(this, lineNames[i], 14, Math.abs(lineSpacing - lv) < 0.01f, new View.OnClickListener() {
                @Override public void onClick(View v) { lineSpacing = lv; saveStyle(); rebuildKeepPosition(); d.dismiss(); }
            });
            lineRow.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(lineRow);

        // 段距、首行缩进：方块风格的“排版”里一直有，经典风格这里以前没有（QQ 群 #85：“方块模式有首行缩进，经典模式没有”）。取值和方块风格同一套。
        box.addView(Ui.text(this, "段距", 17, true));
        LinearLayout paraRow = new LinearLayout(this);
        paraRow.setOrientation(LinearLayout.HORIZONTAL);
        final float[] paraV = { 0f, 0.35f, 0.75f, 1.5f };
        final String[] paraL = { "无", "0.35 行", "0.75 行", "1.5 行" };
        final int curPara = nearest(paraV, paraSpacing);
        for (int i = 0; i < paraV.length; i++) {
            final float pv = paraV[i];
            paraRow.addView(Ui.button(this, paraL[i], 14, i == curPara, new View.OnClickListener() {
                @Override public void onClick(View v) { paraSpacing = pv; saveStyle(); rebuildKeepPosition(); d.dismiss(); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(paraRow);

        box.addView(Ui.text(this, "首行缩进", 17, true));
        LinearLayout indentRow = new LinearLayout(this);
        indentRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] indentL = { "无", "1 字", "2 字" };
        for (int i = 0; i < indentL.length; i++) {
            final int iv = i;
            indentRow.addView(Ui.button(this, indentL[i], 14, Math.max(0, Math.min(2, indent)) == i, new View.OnClickListener() {
                @Override public void onClick(View v) { indent = iv; saveStyle(); rebuildKeepPosition(); d.dismiss(); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(indentRow);

        box.addView(Ui.text(this, "左右边距", 17, true));
        LinearLayout marginRow = new LinearLayout(this);
        marginRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] marginNames = { "小", "中", "大" };
        int[] marginVals = { 12, 24, 36 };
        for (int i = 0; i < marginNames.length; i++) {
            final int mv = marginVals[i];
            View b = Ui.button(this, marginNames[i], 14, marginDp == mv, new View.OnClickListener() {
                @Override public void onClick(View v) { marginDp = mv; saveStyle(); configureBars(); rebuildKeepPosition(); d.dismiss(); }
            });
            marginRow.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(marginRow);

        box.addView(Ui.text(this, "上下边距", 17, true));
        LinearLayout vmarginRow = new LinearLayout(this);
        vmarginRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] vmarginNames = { "紧凑", "小", "标准", "大" };
        int[] vmarginVals = { 16, 24, 32, 48 };
        for (int i = 0; i < vmarginNames.length; i++) {
            final int vmv = vmarginVals[i];
            View b = Ui.button(this, vmarginNames[i], 14, vmarginDp == vmv, new View.OnClickListener() {
                @Override public void onClick(View v) { vmarginDp = vmv; saveStyle(); rebuildKeepPosition(); d.dismiss(); }
            });
            vmarginRow.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(vmarginRow);

        box.addView(Ui.text(this, "对齐", 17, true));
        LinearLayout alignRow = new LinearLayout(this);
        alignRow.setOrientation(LinearLayout.HORIZONTAL);
        View left = Ui.button(this, "左对齐", 14, align == 0, new View.OnClickListener() {
            @Override public void onClick(View v) { align = 0; saveStyle(); rebuildKeepPosition(); d.dismiss(); }
        });
        View center = Ui.button(this, "居中", 14, align == 1, new View.OnClickListener() {
            @Override public void onClick(View v) { align = 1; saveStyle(); rebuildKeepPosition(); d.dismiss(); }
        });
        View both = Ui.button(this, "两端对齐", 14, align == 2, new View.OnClickListener() {
            @Override public void onClick(View v) { align = 2; saveStyle(); rebuildKeepPosition(); d.dismiss(); }
        });
        alignRow.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        alignRow.addView(center, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        alignRow.addView(both, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(alignRow);

        // #405：TXT 新的一章从新的一页开始（默认开）
        if (plainText()) {
            box.addView(Ui.text(this, "章节另起一页", 17, true));
            LinearLayout cpRow = new LinearLayout(this);
            cpRow.setOrientation(LinearLayout.HORIZONTAL);
            final String[] cpL = { "另起一页", "接着排" };
            for (int i = 0; i < cpL.length; i++) {
                final boolean cv = i == 0;
                cpRow.addView(Ui.button(this, cpL[i], 14, chapterPage == cv, new View.OnClickListener() {
                    @Override public void onClick(View v) { d.dismiss(); setChapterPage(cv); }
                }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            box.addView(cpRow);
        }

        // R41 / R51：书里的粗斜体和标题、章节首页美化、首字下沉；R48 边缘滑动调光
        if (!isPdf && !isPdfExt()) {
            final String[] optT = { "书里的粗体、斜体和标题", "章节首页美化（标题放大、上方留白）", "首字下沉" };
            final boolean[] optV = { richOn, chapHead, dropCap };
            for (int o = 0; o < optT.length; o++) {
                if (o == 2 && !chapHead) continue;
                final int which = o;
                box.addView(Ui.text(this, optT[o], 17, true));
                LinearLayout oRow = new LinearLayout(this);
                oRow.setOrientation(LinearLayout.HORIZONTAL);
                final String[] oL = o == 0 ? new String[] { "保留", "不要" } : new String[] { "开", "关" };
                for (int i = 0; i < 2; i++) {
                    final boolean ov = i == 0;
                    oRow.addView(Ui.button(this, oL[i], 14, optV[o] == ov, new View.OnClickListener() {
                        @Override public void onClick(View v) { d.dismiss(); setStyleOpt(which, ov); }
                    }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                }
                box.addView(oRow);
            }
            if (chapHead) {
                box.addView(Ui.text(this, "章节标题字号", 17, true));
                LinearLayout csRow = new LinearLayout(this);
                csRow.setOrientation(LinearLayout.HORIZONTAL);
                for (int i = 0; i < CHAP_SIZE_L.length; i++) {
                    final int csv = i;
                    csRow.addView(Ui.button(this, CHAP_SIZE_L[i], 14, chapSize == i, new View.OnClickListener() {
                        @Override public void onClick(View v) { chapSize = csv; saveStyle(); rebuildKeepPosition(); d.dismiss(); }
                    }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                }
                box.addView(csRow);

                box.addView(Ui.text(this, "章节标题对齐", 17, true));
                LinearLayout caRow = new LinearLayout(this);
                caRow.setOrientation(LinearLayout.HORIZONTAL);
                for (int i = 0; i < CHAP_ALIGN_L.length; i++) {
                    final int cav = i;
                    caRow.addView(Ui.button(this, CHAP_ALIGN_L[i], 14, chapAlign == i, new View.OnClickListener() {
                        @Override public void onClick(View v) { chapAlign = cav; saveStyle(); rebuildKeepPosition(); d.dismiss(); }
                    }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                }
                box.addView(caRow);

                box.addView(Ui.text(this, "章节标题行距", 17, true));
                LinearLayout clRow = new LinearLayout(this);
                clRow.setOrientation(LinearLayout.HORIZONTAL);
                for (int i = 0; i < CHAP_LINE_L.length; i++) {
                    final int clv = i;
                    clRow.addView(Ui.button(this, CHAP_LINE_L[i], 14, chapLine == i, new View.OnClickListener() {
                        @Override public void onClick(View v) { chapLine = clv; saveStyle(); rebuildKeepPosition(); d.dismiss(); }
                    }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                }
                box.addView(clRow);
            }
        }
        box.addView(Ui.text(this, "屏幕左边缘上下划调亮度、右边缘调色温", 17, true));
        LinearLayout elRow = new LinearLayout(this);
        elRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 2; i++) {
            final boolean ev = i == 0;
            elRow.addView(Ui.button(this, ev ? "开" : "关", 14, edgeLight == ev, new View.OnClickListener() {
                @Override public void onClick(View v) { d.dismiss(); setEdgeLight(ev); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(elRow);

        if (!isPdf) {
            box.addView(Ui.text(this, "长按一个词直接出释义（按住拖动仍是选字）", 17, true));
            LinearLayout lkRow = new LinearLayout(this);
            lkRow.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < 2; i++) {
                final boolean lv = i == 0;
                lkRow.addView(Ui.button(this, lv ? "开" : "关", 14, lpLookup == lv, new View.OnClickListener() {
                    @Override public void onClick(View v) { d.dismiss(); lpLookup = lv; saveStyle(); }
                }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            lkRow.addView(Ui.button(this, "词典顺序…", 14, false, new View.OnClickListener() {
                @Override public void onClick(View v) { d.dismiss(); dictOrderDialog(); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            box.addView(lkRow);
        }

        // 经典模式也能切全屏（以前只有方块模式的“显示”里有，反馈 #338 #342）
        box.addView(Ui.text(this, "全屏阅读（不显示页脚的页码 / 进度）", 17, true));
        LinearLayout minRow = new LinearLayout(this);
        minRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] minL = { "显示页脚", "全屏" };
        for (int i = 0; i < minL.length; i++) {
            final boolean mv = i == 1;
            minRow.addView(Ui.button(this, minL[i], 14, minimal == mv, new View.OnClickListener() {
                @Override public void onClick(View v) { d.dismiss(); setMinimal(mv); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(minRow);
        View barsBtn = Ui.button(this, "页眉页脚…", 14, false, new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); openBarsSheet(); }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(4);
        box.addView(barsBtn, blp);

        box.addView(Ui.text(this, "点按翻页", 17, true));
        LinearLayout tapRow = new LinearLayout(this);
        tapRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < TAP_L.length; i++) {
            final int m = i;
            tapRow.addView(Ui.button(this, TAP_L[i], 14, tapMode == i, new View.OnClickListener() {
                @Override public void onClick(View v) { tapMode = m; saveStyle(); d.dismiss(); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(tapRow);

        box.addView(Ui.text(this, "阅读背景", 17, true));
        LinearLayout bgRow = new LinearLayout(this);
        bgRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < BG_L.length; i++) {
            final int m = i;
            bgRow.addView(Ui.button(this, i == 3 && bgMode == 3 ? "换图片" : BG_L[i], 14, bgMode == i, new View.OnClickListener() {
                @Override public void onClick(View v) { d.dismiss(); if (m == 3 && bgMode == 3) pickBgImage(); else setBg(m); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(bgRow);

        if (bgMode != 0) {
            box.addView(Ui.text(this, "阅读背景透明度", 17, true));
            LinearLayout baRow = new LinearLayout(this);
            baRow.setOrientation(LinearLayout.HORIZONTAL);
            int curAi = bgAlphaIndex();
            for (int i = 0; i < BG_ALPHA_L.length; i++) {
                final int v = BG_ALPHA_V[i];
                baRow.addView(Ui.button(this, BG_ALPHA_L[i], 13, i == curAi, new View.OnClickListener() {
                    @Override public void onClick(View view) { bgAlpha = v; saveStyle(); applyBackground(); d.dismiss(); }
                }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            box.addView(baRow);
        }

        View close = Ui.button(this, "关闭", 16, true, new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(16);
        box.addView(close, clp);

        d.setContentView(sv);
        d.show();
        w.setGravity(Gravity.BOTTOM);
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        // 只占下面一半：上半屏还能看到正文，改字号 / 行距 / 字体时直接看到效果（以前几乎盖满整屏，反馈 #342）。放不下的上下划 / 翻页看
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(dp(320), getResources().getDisplayMetrics().heightPixels * 11 / 20));
    }

    /** “排版与字体”的第二层：字体列表（当前的选中），选了就换、回到正文。 */
    private void fontList() {
        final List<Books.Font> fonts = Books.fonts();
        String[] names = new String[fonts.size()];
        int cur = 0;
        for (int i = 0; i < names.length; i++) {
            Books.Font f = fonts.get(i);
            names[i] = f.name;
            if ((f.path == null && fontPath == null) || (f.path != null && f.path.equals(fontPath))) cur = i;
        }
        new VeraDialog.Builder(this).title("字体").items(names, new VeraDialog.OnPick() {
            @Override public void onPick(int which) {
                fontPath = fonts.get(which).path; fontName = fonts.get(which).name; saveStyle(); rebuildKeepPosition();
            }
        }).selected(cur).negative("返回", new Runnable() { @Override public void run() { displayDialog(); } }).show();
    }


    // ------------------------------------------------------------------ 段距 / 首行缩进（不改文字，只加排版标记，书签和续读的字符位置不变）

    /** 段落最后一行下面多留 px 像素。 */
    private static final class ParaGap implements android.text.style.LineHeightSpan {
        final int px;
        ParaGap(int px) { this.px = px; }
        @Override public void chooseHeight(CharSequence text, int start, int end, int spanstartv, int v, android.graphics.Paint.FontMetricsInt fm) {
            if (end > 0 && end <= text.length() && text.charAt(end - 1) == '\n' && text instanceof android.text.Spanned && end == ((android.text.Spanned) text).getSpanEnd(this)) {
                fm.descent += px; fm.bottom += px;
            }
        }
    }

    /** s[i, stop) 复制一份，每段加上缩进 / 段距。firstIsPara：第一段是不是从段首开始（翻到段落中间的那一页不缩进）。 */
    private static CharSequence spans(String s, int i, int stop, int indentPx, int paraPx) {
        return spans(s.substring(i, stop), i == 0 || s.charAt(i - 1) == '\n', indentPx, paraPx);
    }

    private static CharSequence spans(String t, boolean firstIsPara, int indentPx, int paraPx) {
        android.text.SpannableString sp = new android.text.SpannableString(t);
        int ps = 0, n = t.length();
        while (ps < n) {
            int nl = t.indexOf('\n', ps);
            int pe = nl < 0 ? n : nl + 1;
            if (pe > ps) {
                char c0 = t.charAt(ps);
                boolean emptyLine = c0 == '\n';
                boolean hasLead = emptyLine || c0 == '　' || c0 == ' ' || c0 == '\t';
                if (indentPx > 0 && !hasLead && (ps > 0 || firstIsPara))
                    sp.setSpan(new android.text.style.LeadingMarginSpan.Standard(indentPx, 0), ps, pe, android.text.Spanned.SPAN_PARAGRAPH);
                if (paraPx > 0 && nl >= 0 && !emptyLine) sp.setSpan(new ParaGap(paraPx), ps, pe, android.text.Spanned.SPAN_PARAGRAPH);
            }
            ps = pe;
        }
        return sp;
    }

    /** 正文里显示的那一页文字：chapter[start, end) 去掉页尾空行，按需要加缩进 / 段距。 */
    private CharSequence styled(String chapter, int start, int end) {
        String t = trimEnd(chapter.substring(start, end));
        boolean inl = InlineImage.has(t, 0, t.length());
        boolean rs = (richOn || chapHead) && !vertical;
        int[] ops = rs ? ReaderStyle.plan(chapter, Epub.stylesOf(chapter), start, start + t.length(), richOn, chapHead, chapHead && dropCap, chapSize, chapAlign, chapLine) : null;
        if (effIndent() <= 0 && paraSpacing <= 0 && !inl && ops == null) return t;
        float sd = getResources().getDisplayMetrics().scaledDensity;
        CharSequence cs = spans(t, start == 0 || chapter.charAt(start - 1) == '\n', Math.round(effIndent() * textSize * sd), Math.round(paraSpacing * textSize * sd));
        Geometry g = inl && !vertical || ops != null ? geometry() : null;
        if (inl && !vertical) InlineImage.attach((android.text.Spannable) cs, chapter, start, inlStore, g.tp.getTextSize(), g.w, g.h);
        if (ops != null) ReaderRich.apply((android.text.Spannable) cs, ops, g.tp, g.lineSpacing);   // 和 pageEnd 一样的画笔、行距：分页和显示对得上
        return cs;
    }

    // ------------------------------------------------------------------ 方块风格：顶栏、底部六个按钮、设置单

    private static final String[] TOOLS = { "目录", "字体", "排版", "显示", "模式", "系统" };
    private static final Icons.Kind[] TOOL_ICONS = { Icons.Kind.TOC, Icons.Kind.FONT, Icons.Kind.LAYOUT, Icons.Kind.EYE, Icons.Kind.INVERT, Icons.Kind.GEAR };

    private void buildBlocksChrome(FrameLayout pageView, String name) {
        // 顶栏：返回、章名、时间、电量
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setBackgroundColor(Color.WHITE);
        top.setClickable(true);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(22), dp(14), dp(8));
        row.addView(Blocks.squareButton(this, Icons.Kind.BACK, new View.OnClickListener() { @Override public void onClick(View v) { finish(); overridePendingTransition(0, 0); } }));
        blkTitle = Ui.text(this, name, 16, true);
        blkTitle.setSingleLine(true);
        blkTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        blkTitle.setGravity(Gravity.CENTER);
        blkTitle.setPadding(dp(10), 0, dp(10), 0);
        row.addView(blkTitle, Blocks.weight(1));
        blkClock = Ui.text(this, "", 14, false);
        row.addView(blkClock);
        top.addView(row);
        top.addView(Ui.rule(this, 2, Color.BLACK));
        top.setVisibility(View.GONE);
        blkTop = top;
        pageView.addView(top, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // 底部：设置单（盖在正文上）+ 六个按钮
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setClickable(true);
        bottom.setBackgroundColor(Color.WHITE);   // 设置单和按钮条之间、两边的空隙不透出正文
        sheetBox = new LinearLayout(this);
        sheetBox.setOrientation(LinearLayout.VERTICAL);
        sheetBox.setPadding(dp(12), dp(8), dp(12), dp(10));
        sheetBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams sp = Blocks.match();
        sp.leftMargin = dp(12); sp.rightMargin = dp(12); sp.bottomMargin = dp(8);
        // 设置单太长时（竖排多一行等）不能盖满全屏、挡住工具栏：限高，超出的部分上下划翻页（#281）
        sheetFixed = new LinearLayout(this);
        sheetFixed.setOrientation(LinearLayout.VERTICAL);
        sheetFixed.setPadding(dp(12), dp(8), dp(12), 0);
        sheetFixed.setVisibility(View.GONE);
        sheetCard = new LinearLayout(this);
        sheetCard.setOrientation(LinearLayout.VERTICAL);
        sheetCard.setBackground(Blocks.frame(this));
        sheetCard.setPadding(0, 0, Blocks.shade(this), Blocks.shade(this));
        sheetCard.setVisibility(View.GONE);
        sheetCard.addView(sheetFixed, Blocks.match());
        PageScrollView sheetScroll = new PageScrollView(this) {
            @Override protected void onMeasure(int wm, int hm) {
                int cap = Math.max(dp(200), (int) (scrH() * 0.62f));
                if (sheetFixed != null && sheetFixed.getVisibility() == View.VISIBLE) {
                    sheetFixed.measure(wm, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    cap = Math.max(dp(160), cap - sheetFixed.getMeasuredHeight() - dp(4));
                }
                int hs = View.MeasureSpec.getSize(hm);
                if (View.MeasureSpec.getMode(hm) == View.MeasureSpec.UNSPECIFIED || hs > cap) hm = View.MeasureSpec.makeMeasureSpec(cap, View.MeasureSpec.AT_MOST);
                super.onMeasure(wm, hm);
            }
            // 放不下时右边画一条常驻滚动条（#296：半屏菜单看不出下面 / 上面还有，要有滑动条）
            private final Paint bar = new Paint();
            @Override public void draw(Canvas c) {
                super.draw(c);
                View ch = getChildCount() > 0 ? getChildAt(0) : null;
                int vh = getHeight(), th = ch == null ? 0 : ch.getHeight();
                if (ch == null || th <= vh + dp(2)) return;
                float x = getWidth() - dp(7), top = getScrollY() + dp(10), len = vh - dp(20);
                float thumb = Math.max(dp(24), len * vh / th), at = top + (len - thumb) * getScrollY() / Math.max(1, th - vh);
                bar.setColor(0xFF000000); bar.setStrokeWidth(dp(1)); c.drawLine(x, top, x, top + len, bar);
                bar.setStrokeWidth(dp(4)); c.drawLine(x, at, x, at + thumb, bar);
            }
        };
        sheetScroll.addView(sheetBox, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheetScrollV = sheetScroll;
        sheetScroll.noTailPad = true;
        sheetScroll.setVisibility(View.GONE);
        sheetCard.addView(sheetScroll, Blocks.match());
        bottom.addView(sheetCard, sp);
        bottom.addView(buildSeekPreviewCard(true), seekPreviewLp());
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Color.WHITE);
        bar.addView(Ui.rule(this, 2, Color.BLACK));
        // #405：工具条上面一行“第 N 章 · 标题” + 上一章 / 进度条 / 下一章（没有目录的书按页）
        blkSeekLabel = Ui.text(this, "", 14, false);
        blkSeekLabel.setSingleLine(true);
        blkSeekLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        blkSeekLabel.setGravity(Gravity.CENTER);
        blkSeekLabel.setPadding(dp(16), dp(6), dp(16), 0);
        bar.addView(blkSeekLabel, Blocks.match());
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setPadding(dp(8), 0, dp(8), 0);
        nav.addView(navButton(true));
        blkSeek = new ReaderSeek(this, new ReaderSeek.Listener() {
            @Override public void onDrag(float f) { seekPreview(f); }
            @Override public void onDrop(float f) { seekGo(f); }
            @Override public void onCancel() { seekCancel(); }
        });
        nav.addView(blkSeek, new LinearLayout.LayoutParams(0, dp(44), 1));
        nav.addView(navButton(false));
        bar.addView(nav, Blocks.match());
        bar.addView(Blocks.hair(this));
        bar.addView(buildQuickBar(true), Blocks.match());
        bar.addView(Blocks.hair(this));
        LinearLayout tools = new LinearLayout(this);
        toolMarks = new View[TOOLS.length];
        toolCells = new View[TOOLS.length];
        for (int i = 0; i < TOOLS.length; i++) {
            final int idx = i;
            LinearLayout cell = new LinearLayout(this);
            toolCells[i] = cell;
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            View m = new View(this);
            toolMarks[i] = m;
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(48), dp(6));
            mp.bottomMargin = dp(4);
            cell.addView(m, mp);
            cell.addView(new Icons.IconView(this, TOOL_ICONS[i]), Blocks.lp(dp(24), dp(24)));
            TextView t = Ui.text(this, TOOLS[i], 13, false);
            t.setPadding(0, dp(2), 0, dp(10));
            t.setGravity(Gravity.CENTER);
            cell.addView(t, Blocks.match());
            cell.setPadding(dp(4), 0, dp(4), 0);
            cell.setClickable(true);
            cell.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { openSheet(sheetOpen == idx ? -1 : idx); } });
            Blocks.fast(cell);
            tools.addView(cell, Blocks.weight(1));
        }
        bar.addView(tools);
        bottom.addView(bar, Blocks.match());
        bottom.setVisibility(View.GONE);
        blkBottom = bottom;
        pageView.addView(bottom, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        // “正在打开”卡片：第一页准备好以前一直在；第一页在 1.5 秒内好了的话它根本不会被画出来
        LinearLayout card = Blocks.card(this);
        card.setBackground(Blocks.frameDouble(this));
        card.setPadding(dp(18), dp(14), dp(18) + Blocks.shade(this), dp(16) + Blocks.shade(this));
        LinearLayout head = new LinearLayout(this);
        head.addView(Blocks.cap(this, "Opening / " + ext.toUpperCase(Locale.US)), Blocks.weight(1));
        head.addView(Blocks.cap(this, "Please wait"));
        card.addView(head);
        TextView tt = Ui.text(this, name, 20, true);
        tt.setSingleLine(true);
        tt.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(tt);
        TextView st = Ui.text(this, "正在打开这本书…", 14, false);
        st.setPadding(0, dp(4), 0, dp(8));
        card.addView(st);
        Blocks.BlockBar bb = new Blocks.BlockBar(this, 10);
        bb.noPercent();
        bb.setValue(3);
        card.addView(bb, Blocks.match());
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams((int) (scrW() * 0.72), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        openCard = card;
        pageView.addView(card, cp);
    }

    /** 第一页（或出错信息）已经放上去了：收起“正在打开”的卡片。 */
    private void opened() {
        if (openCard != null && openCard.getVisibility() != View.GONE) openCard.setVisibility(View.GONE);
    }

    private void paintBlocksTop() {
        if (blkTitle == null) return;
        String t = bookTitle.length() > 0 ? bookTitle : String.valueOf(blkTitle.getText());
        if (!isPdf && !pages.isEmpty() && chapters.size() > 1) {
            int ch = pages.get(Math.max(0, Math.min(pages.size() - 1, page))).chapter;
            if (ch < chapters.size() && chapters.get(ch).title != null) t = chapters.get(ch).title;
        }
        if (!t.contentEquals(blkTitle.getText())) blkTitle.setText(t);
        java.util.Map<String, String> st = HostLink.status(this);
        String c = Ui.clock(this) + (st.get("battery") != null ? "   " + st.get("battery") + "%" : "");
        if (!c.contentEquals(blkClock.getText())) blkClock.setText(c);
    }

    /** 打开第 i 张设置单（-1 = 收起）。同一时间只有一张；换内容只重画底部这一块。 */
    private void openSheet(int i) {
        if (isPdf && (i == 1 || i == 2)) return;
        if (i != sheetOpen && (i < 0) != (sheetOpen < 0)) Blocks.swipe(this, i < 0 ? Blocks.DIR_DOWN : Blocks.DIR_UP, Blocks.KIND_SHEET);
        sheetOpen = i;
        for (int k = 0; k < toolMarks.length; k++) toolMarks[k].setBackgroundColor(k == i ? Color.BLACK : Color.WHITE);
        sheetBox.removeAllViews();
        if (sheetFixed != null) { sheetFixed.removeAllViews(); sheetFixed.setVisibility(View.GONE); }
        if (i < 0) { sheetBox.setVisibility(View.GONE); if (sheetScrollV != null) sheetScrollV.setVisibility(View.GONE); if (sheetCard != null) sheetCard.setVisibility(View.GONE); return; }
        switch (i) {
        case 0: sheetToc(-1); break;
        case 1: sheetFont(); break;
        case 2: sheetLayout(); break;
        case 3: sheetDisplay(); break;
        case 4: sheetMode(); break;
        default: sheetSystem(); break;
        }
        sheetBox.setVisibility(View.VISIBLE);
        if (sheetScrollV != null) { sheetScrollV.setVisibility(View.VISIBLE); sheetScrollV.scrollTo(0, 0); }
        if (sheetCard != null) sheetCard.setVisibility(View.VISIBLE);
    }

    private void sheetHead(String en, String zh) {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.addView(Blocks.titled(this, en, zh, 16, true), Blocks.weight(1));
        h.setPadding(0, 0, 0, dp(6));
        sheetBox.addView(h);
    }

    private void sheetRow(String zh, String en, View control) {
        LinearLayout r = Blocks.row(this, zh, en, control);
        r.setPadding(0, dp(4), 0, dp(4));
        r.setMinimumHeight(dp(52));
        sheetBox.addView(r, Blocks.match());
    }

    /** 目录 / 书签 / 笔记：一页 6 条，翻页条翻，点翻页条中间的页码输入第几条。pg = -1：翻到现在读的这一章。 */
    private int tocPage, tocSeg;
    private void sheetToc(int pg) {
        sheetBox.removeAllViews();
        tocPage = pg;
        final List<String> bms = bookmarks();
        boolean hasToc = !isPdf && toc.size() > 1;
        boolean hasNotesTab = !isPdf;
        if (!hasToc && tocSeg == 0) tocSeg = 1;
        if (!hasNotesTab && tocSeg == 2) tocSeg = hasToc ? 0 : 1;
        sheetHead("Contents", tocSeg == 2 ? "笔记与高亮" : hasToc ? "目录" : "书签");
        final List<String> segLabels = new ArrayList<String>();
        final List<Integer> segKinds = new ArrayList<Integer>();
        if (hasToc) { segLabels.add("目录（" + toc.size() + "）"); segKinds.add(0); }
        segLabels.add("书签（" + bms.size() + "）"); segKinds.add(1);
        if (hasNotesTab) { segLabels.add("笔记（" + bookNotes.size() + "）"); segKinds.add(2); }
        if (!isPdf) { segLabels.add("搜索"); segKinds.add(3); }
        int segIdx = segKinds.indexOf(tocSeg);
        if (segIdx < 0) { segIdx = 0; tocSeg = segKinds.get(0); }
        if (segLabels.size() > 1) {
            sheetBox.addView(new Blocks.SegBar(this, segLabels.toArray(new String[0]), segIdx,
                new Blocks.SegBar.Listener() { @Override public void onPick(int k) {
                    if (segKinds.get(k) == 3) { searchDialog(); return; }   // 搜索：弹输入框，不换分栏
                    tocSeg = segKinds.get(k); sheetToc(-1);
                } }), Blocks.match());
        }
        final List<String> names = new ArrayList<String>();
        final List<Integer> targets = new ArrayList<Integer>();
        final List<String> bmKeys = new ArrayList<String>();
        final List<BookNotes.Entry> noteSnap = new ArrayList<BookNotes.Entry>();
        int highlight = -1;
        if (tocSeg == 0 && hasToc) {
            highlight = curToc();
            for (int c = 0; c < toc.size(); c++) { names.add(tocLabel(c)); targets.add(-1 - c); }   // 负数 = 目录第几条（还没分完页也能跳）
        } else if (tocSeg == 2 && hasNotesTab) {
            noteSnap.addAll(bookNotes);
            for (int i = 0; i < noteSnap.size(); i++) {
                BookNotes.Entry e = noteSnap.get(i);
                String q = e.text.replace('\n', ' ').trim();
                if (q.length() > 22) q = q.substring(0, 22) + "…";
                names.add(noteWhere(e, false) + " · " + q + (e.hasNote() ? " [笔记]" : ""));
                targets.add(i);
            }
        } else {
            int total = isPdf ? pdfPages : pages.size();
            for (String k : bms) {
                if (total <= 0) {
                    if (!isPdf && parseTextBookmark(k) == null) continue;
                    names.add(isPdf ? "排版中" : pendingBookmarkLabel(k));
                    targets.add(bmKeys.size());
                    bmKeys.add(k);
                    continue;
                }
                int p = bookmarkPage(k);
                if (p < 0) continue;
                names.add("第 " + (p + 1) + " 页 · " + ((p + 1) * 100 / Math.max(1, total)) + "%");
                targets.add(bmKeys.size());
                bmKeys.add(k);
            }
        }
        final int per = 6, pages0 = Math.max(1, (names.size() + per - 1) / per);
        if (pg < 0) tocPage = highlight >= 0 ? highlight / per : 0;   // 打开时翻到现在读的这一章（以前翻回第 1 页也会被拉回这里）
        tocPage = Math.max(0, Math.min(pages0 - 1, tocPage));
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackground(Blocks.plain(this));
        for (int n = tocPage * per; n < Math.min(names.size(), tocPage * per + per); n++) {
            final int to = targets.get(n);
            TextView t = Ui.text(this, names.get(n), 15, n == highlight);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(dp(10), 0, dp(10), 0);
            t.setGravity(Gravity.CENTER_VERTICAL);
            if (n == highlight) { t.setBackgroundColor(Color.BLACK); t.setTextColor(Color.WHITE); }
            t.setClickable(true);
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (tocSeg == 2) noteItemMenu(noteSnap.get(to));
                    else if (to < 0) gotoToc(-1 - to);
                    else jumpBookmark(bmKeys.get(to));
                }
            });
            Blocks.fast(t);
            if (list.getChildCount() > 0) list.addView(Blocks.hair(this));
            list.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));
        }
        if (names.isEmpty()) {
            String emptyMsg = tocSeg == 2 ? "长按正文句子/段落（或点下方划词高亮）即可添加高亮与笔记。" : "这本书没有目录，也还没有书签。";
            TextView t = Ui.text(this, emptyMsg, 15, false);
            t.setPadding(dp(2), dp(14), dp(2), dp(14));
            list.setBackground(null);   // 第三十三轮：空的时候不套框（一圈胶囊框包一句话，像个输入框）
            list.addView(t);
        }
        sheetBox.addView(list, Blocks.gap(this, 6));
        if (tocSeg == 2) {
            LinearLayout nr = new LinearLayout(this);
            nr.setOrientation(LinearLayout.HORIZONTAL);
            nr.addView(Blocks.button(this, highlightMode ? "退出划词高亮" : "划词高亮模式", highlightMode, new View.OnClickListener() {
                @Override public void onClick(View v) { toggleHighlightMode(); }
            }), Blocks.weight(1));
            LinearLayout.LayoutParams ep = Blocks.weight(1);
            ep.leftMargin = dp(8);
            nr.addView(Blocks.button(this, "导出 Markdown", false, new View.OnClickListener() {
                @Override public void onClick(View v) { exportNotesMarkdown(); }
            }), ep);
            sheetBox.addView(nr, Blocks.gap(this, 6));
        } else if (isPdf || tocSeg == 1 || !hasToc) {
            final boolean marked = bookmarkedHere();
            sheetRow(marked ? "当前页已加书签" : "当前页书签", marked ? "Tap to remove" : "Add bookmark here",
                Blocks.button(this, marked ? "移除书签" : "添加书签", !marked, new View.OnClickListener() {
                    @Override public void onClick(View v) { toggleBookmark(); sheetToc(tocPage); }
                }));
        }
        if (pages0 > 1) {
            Blocks.Pager pager = new Blocks.Pager(this, new Blocks.Pager.Listener() { @Override public void onPage(int dir) { sheetToc(Math.max(0, tocPage + dir)); } });
            pager.set(tocPage + 1, pages0);
            if (tocSeg == 0 && hasToc) pager.onMidTap(new View.OnClickListener() { @Override public void onClick(View v) {
                tocNumberInput(new OnTocNumber() { @Override public void go(int n) { sheetToc(n / per); } });
            } });
            sheetBox.addView(pager, Blocks.gap(this, 6));
        }
        // 跳到：百分比步进器（一步 5%），点中间的值输入页码
        final int total = isPdf ? pdfPages : pages.size();
        if (total > 1) {
            final String[] pct = new String[21];
            for (int i = 0; i <= 20; i++) pct[i] = (i * 5) + "%";
            final int curPct = Math.min(100, page * 100 / Math.max(1, total - 1));
            Blocks.Stepper js = new Blocks.Stepper(this, pct, Math.round(curPct / 5f), new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) { jump(Math.min(total - 1, (total - 1) * i * 5 / 100)); } });
            js.onValueTap(new View.OnClickListener() { @Override public void onClick(View v) { pageInput(total); } });
            sheetRow("跳到 · 第 " + (page + 1) + " / " + total + " 页", "Go to (tap value: page)", js);
        }
    }

    /** 输入页码跳过去。 */
    private void pageInput(final int total) {
        final android.widget.EditText in = Ui.editText(this);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        in.setSingleLine(true);
        in.setTextSize(22);
        in.setBackground(Blocks.plain(this));
        in.setPadding(dp(12), dp(10), dp(12), dp(10));
        in.setText(String.valueOf(page + 1));
        new VeraDialog.Builder(this).title("跳到第几页").message("1 – " + total).view(in).negative("取消", null)
            .positive("跳过去", new Runnable() { @Override public void run() {
                try { jump(Integer.parseInt(in.getText().toString().trim()) - 1); } catch (Throwable ignored) { }
            } }).show();
    }

    /** 字体：字体（点中间的名字出一张一页 6 个的选择表）、字号。 */
    private void sheetFont() {
        sheetHead("Font", "字体");
        final List<Books.Font> fonts = Books.fonts();
        String[] names = new String[fonts.size()];
        int cur = 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = fonts.get(i).name;
            Books.Font f = fonts.get(i);
            if ((f.path == null && fontPath == null) || (f.path != null && f.path.equals(fontPath))) cur = i;
        }
        Blocks.Stepper fs = new Blocks.Stepper(this, names, cur, new Blocks.Stepper.Listener() { @Override public void onStep(int i) {
            fontPath = fonts.get(i).path; fontName = fonts.get(i).name; saveStyle(); rebuildKeepPosition(); } }).wrap();
        fs.onValueTap(new View.OnClickListener() { @Override public void onClick(View v) { fontPicker(0); } });
        sheetRow("字体", "Font family", fs);
        final String[] sizes = new String[(ReaderGesture.SIZE_MAX - ReaderGesture.SIZE_MIN) / 2 + 1];
        for (int i = 0; i < sizes.length; i++) sizes[i] = String.valueOf(ReaderGesture.SIZE_MIN + i * 2);
        sheetRow("字号", "Font size", new Blocks.Stepper(this, sizes, Math.max(0, Math.min(sizes.length - 1, (textSize - ReaderGesture.SIZE_MIN) / 2)), new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { setTextSize(ReaderGesture.SIZE_MIN + i * 2); } }).stopAtEnds());
        sheetRow("粗细", "Font weight", new Blocks.Stepper(this, new String[] { "标准", "偏粗", "加粗" }, fontWeight, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { fontWeight = i; saveStyle(); rebuildKeepPosition(); } }).wrap());
        TextView imp = Ui.text(this, "导入字体：把 .ttf / .otf 放进内部存储的 Fonts 文件夹（或用传书网页上传），这里就会多出来。", 12, false);
        imp.setPadding(0, dp(6), 0, 0);
        sheetBox.addView(imp, Blocks.match());
    }

    private void fontPicker(final int pg) {
        sheetBox.removeAllViews();
        sheetHead("Quick select", "选择字体");
        final List<Books.Font> fonts = Books.fonts();
        final int per = 6, pages0 = Math.max(1, (fonts.size() + per - 1) / per);
        final int p = Math.max(0, Math.min(pages0 - 1, pg));
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = p * per; i < Math.min(fonts.size(), p * per + per); i++) {
            final Books.Font f = fonts.get(i);
            boolean on = (f.path == null && fontPath == null) || (f.path != null && f.path.equals(fontPath));
            TextView t = Blocks.button(this, f.name, on, new View.OnClickListener() { @Override public void onClick(View v) {
                fontPath = f.path; fontName = f.name; saveStyle(); rebuildKeepPosition(); openSheet(1); } });
            LinearLayout.LayoutParams lp = Blocks.match(); lp.topMargin = dp(4);
            list.addView(t, lp);
        }
        sheetBox.addView(list);
        Blocks.Pager pager = new Blocks.Pager(this, new Blocks.Pager.Listener() { @Override public void onPage(int dir) { fontPicker(p + dir); } });
        pager.set(p + 1, pages0);
        sheetBox.addView(pager, Blocks.gap(this, 8));
    }

    private static final float[] LINE_V = { 1.0f, 1.1f, 1.15f, 1.2f, 1.25f, 1.3f, 1.35f, 1.4f, 1.45f, 1.5f, 1.6f, 1.7f, 1.8f, 2.0f };
    private static final float[] PARA_V = { 0f, 0.15f, 0.25f, 0.35f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f };
    private static final int[] MARGIN_V = { 8, 12, 16, 20, 24, 28, 32, 36, 44, 56 };
    private static final int[] VMARGIN_V = { 16, 20, 24, 28, 32, 38, 44, 52, 60, 72 };
    private static final String[] CHAP_SIZE_L = { "小", "标准", "大", "特大" };
    private static final String[] CHAP_ALIGN_L = { "居中", "左对齐" };
    private static final String[] CHAP_LINE_L = { "紧凑", "标准", "宽松" };

    private static String[] labels(float[] v, String unit) { String[] o = new String[v.length]; for (int i = 0; i < v.length; i++) o[i] = (v[i] == 0 ? "无" : String.format(Locale.US, "%.2f", v[i]).replaceAll("0+$", "").replaceAll("\\.$", "") + unit); return o; }
    private static int nearest(float[] v, float x) { int b = 0; for (int i = 0; i < v.length; i++) if (Math.abs(v[i] - x) < Math.abs(v[b] - x)) b = i; return b; }

    /** 排版：行距、段距、左右边距、上下边距、首行缩进、对齐、章节标题样式。每改一项整本按字符位置重新分页，停在同一段字上。 */
    private void sheetLayout() {
        sheetHead("Layout", "排版");
        // 标题和常用三档固定在上面，下面的细项单独上下翻（#301）
        if (sheetFixed != null) {
            View head = sheetBox.getChildAt(sheetBox.getChildCount() - 1);
            sheetBox.removeView(head);
            sheetFixed.addView(head);
            sheetFixed.setVisibility(View.VISIBLE);
        }
        final LinearLayout fixedBox = sheetFixed != null ? sheetFixed : sheetBox;
        // 常用的三档放最上面（#297）：一点就换（行距 + 段距 + 左右边距 + 上下边距一起）
        final float[][] preset = { { 1.2f, 0.25f, 16, 24 }, { 1.35f, 0.35f, 24, 32 }, { 1.6f, 0.5f, 32, 44 } };
        int ps = -1;
        for (int i = 0; i < 3; i++) if (Math.abs(lineSpacing - preset[i][0]) < 0.01f && Math.abs(paraSpacing - preset[i][1]) < 0.01f && marginDp == (int) preset[i][2] && vmarginDp == (int) preset[i][3]) ps = i;
        fixedBox.addView(new Blocks.SegBar(this, new String[] { "紧凑", "标准", "宽松" }, ps, new Blocks.SegBar.Listener() { @Override public void onPick(int i) {
            lineSpacing = preset[i][0]; paraSpacing = preset[i][1]; marginDp = (int) preset[i][2]; vmarginDp = (int) preset[i][3];
            saveStyle(); configureBars(); rebuildKeepPosition(); openSheet(2);
        } }), Blocks.gap(this, 2));
        // 一键竖排 / 简繁（群反馈 12-11）
        sheetRow("排版方向", "Direction", new Blocks.Stepper(this, new String[] { "横排", "竖排" }, vertical ? 1 : 0, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { setVertical(i == 1); openSheet(2); } }));
        sheetRow("屏幕方向", "Orientation", new Blocks.Stepper(this, LAND_L, landIndex(), new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { setLand(i); } }));
        if (vertical) sheetRow("竖排翻页", "Vertical taps", new Blocks.Stepper(this, new String[] { "左上一页 右下一页", "左下一页（像纸书）" }, vflip ? 1 : 0, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { setVflip(i == 1); } }));
        sheetRow("简繁", "Chinese script", new Blocks.Stepper(this, Zh.LABELS, zhMode, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { setZh(i); } }));
        String[] lineL = new String[LINE_V.length];
        for (int i = 0; i < lineL.length; i++) lineL[i] = String.format(Locale.US, "%.2f", LINE_V[i]).replaceAll("0$", "") + " 倍";
        sheetRow("行距", "Line height", new Blocks.Stepper(this, lineL, nearest(LINE_V, lineSpacing), new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { lineSpacing = LINE_V[i]; saveStyle(); rebuildKeepPosition(); } }));
        sheetRow("段距", "Paragraph spacing", new Blocks.Stepper(this, labels(PARA_V, " 行"), nearest(PARA_V, paraSpacing), new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { paraSpacing = PARA_V[i]; saveStyle(); rebuildKeepPosition(); } }));
        String[] mL = new String[MARGIN_V.length];
        int mi = 0;
        for (int i = 0; i < mL.length; i++) { mL[i] = MARGIN_V[i] + " dp"; if (Math.abs(MARGIN_V[i] - marginDp) < Math.abs(MARGIN_V[mi] - marginDp)) mi = i; }
        sheetRow("左右边距", "Margin", new Blocks.Stepper(this, mL, mi, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { marginDp = MARGIN_V[i]; saveStyle(); configureBars(); rebuildKeepPosition(); } }));
        String[] vmL = new String[VMARGIN_V.length];
        int vmi = 0;
        for (int i = 0; i < vmL.length; i++) { vmL[i] = VMARGIN_V[i] + " dp"; if (Math.abs(VMARGIN_V[i] - vmarginDp) < Math.abs(VMARGIN_V[vmi] - vmarginDp)) vmi = i; }
        sheetRow("上下边距", "Vertical margin", new Blocks.Stepper(this, vmL, vmi, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { vmarginDp = VMARGIN_V[i]; saveStyle(); rebuildKeepPosition(); } }));
        if (!vertical) sheetRow("首行缩进", "First-line indent", new Blocks.Stepper(this, new String[] { "无", "1 字", "2 字" }, Math.max(0, Math.min(2, indent)), new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { indent = i; saveStyle(); rebuildKeepPosition(); } }));
        sheetRow("对齐", "Alignment", new Blocks.Stepper(this, new String[] { "左对齐", "居中", "两端对齐" }, Math.max(0, Math.min(2, align)), new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { align = i; saveStyle(); rebuildKeepPosition(); } }).wrap());
        if (plainText()) sheetRow("章节另起一页", "Chapter on new page", new Blocks.Switch(this, chapterPage, new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { setChapterPage(on); } }));
        // R41 / R51
        sheetRow("书里的粗体、斜体和标题", "Bold, italic & headings", new Blocks.Switch(this, richOn, new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { setStyleOpt(0, on); } }));
        sheetRow("章节首页美化", "Chapter opening", new Blocks.Switch(this, chapHead, new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { setStyleOpt(1, on); openSheet(2); } }));
        if (chapHead) {
            sheetRow("章节标题字号", "Chapter title size", new Blocks.Stepper(this, CHAP_SIZE_L, chapSize, new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) { chapSize = i; saveStyle(); rebuildKeepPosition(); } }));
            sheetRow("章节标题对齐", "Chapter title alignment", new Blocks.Stepper(this, CHAP_ALIGN_L, chapAlign, new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) { chapAlign = i; saveStyle(); rebuildKeepPosition(); } }).wrap());
            sheetRow("章节标题行距", "Chapter title spacing", new Blocks.Stepper(this, CHAP_LINE_L, chapLine, new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) { chapLine = i; saveStyle(); rebuildKeepPosition(); } }).wrap());
            sheetRow("首字下沉", "Drop cap", new Blocks.Switch(this, dropCap, new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) { setStyleOpt(2, on); } }));
        }
        // #330：划线和高亮分开——喜欢不显眼的只要下划线，喜欢显眼的只要灰底
        sheetRow("划线样式", "Highlight style", new Blocks.Stepper(this, new String[] { "底色加下划线", "只要下划线", "只要底色" }, JustifiedText.hlStyle, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { JustifiedText.hlStyle = i; try { prefs().edit().putInt("hlstyle", i).commit(); } catch (Throwable ignored) { } content.invalidate(); } }).wrap());
    }

    /** 显示：刷新档位（宿主的 KFB_SMOOTH，整个系统一起）、全刷周期（KFB_FLASH）、极简全屏（不要页脚）。 */
    private void sheetDisplay() {
        sheetHead("Display", "显示");
        java.util.Map<String, String> cfg = HostLink.kv(HostLink.KFB + "settings");
        LinearLayout sm = new LinearLayout(this);
        sm.setOrientation(LinearLayout.VERTICAL);
        sm.setPadding(0, dp(4), 0, dp(6));
        // 走查 12-23：这里写“刷新档位（全局）：均衡”，下拉面板里同一个阅读器却是“高清（自动记忆）”。阅读器在宿主那边是一个
        // 单独的“应用”（AppProf.READER），有自己记着的档位（内置推荐或在面板里选过）时，全局那一档对它不起作用。
        // 有单独档位：这里显示并修改它（和面板一致）；没有：和以前一样显示、修改全局。
        final int ownSm = AppProf.host() ? AppProf.smoothOf(AppProf.cachedTable(), AppProf.READER) : -1;
        final boolean own = ownSm >= 0 && ownSm < BlocksSettings.SMOOTH_L.length;
        sm.addView(Blocks.titled(this, "Refresh mode", own ? "刷新档位（本阅读器）" : "刷新档位（全局）", 16, true));
        sm.addView(new Blocks.SegBar(this, BlocksSettings.SMOOTH_L, own ? ownSm : Math.max(0, Math.min(BlocksSettings.SMOOTH_L.length - 1, HostLink.num(cfg, "KFB_SMOOTH", 2))), new Blocks.SegBar.Listener() {
            @Override public void onPick(int i) {
                if (!own) { HostLink.settings("KFB_SMOOTH=" + i + "\n"); return; }
                AppProf.save(AppProf.READER, AppProf.withSmooth(AppProf.lookup(AppProf.table(), AppProf.READER)[1], i));
                AppProf.fg(AppProf.READER);   // 立即按新档位生效
            } }), Blocks.gap(this, 4));
        sheetBox.addView(sm, Blocks.match());
        int fi = 4;
        for (int i = 0; i < BlocksSettings.FLASH_V.length; i++) if (BlocksSettings.FLASH_V[i].equals(cfg.get("KFB_FLASH"))) fi = i;
        sheetRow("全刷周期", "Full refresh", new Blocks.Stepper(this, BlocksSettings.FLASH_L, fi, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { HostLink.settings("KFB_FLASH=" + BlocksSettings.FLASH_V[i] + "\n"); } }));
        sheetRow("极简全屏", "Minimal mode", new Blocks.Switch(this, minimal, new Icons.Toggle.Listener() { @Override public void onToggle(boolean on) {
            setMinimal(on); if (sheetOpen == 3) openSheet(3); } }));
        // 对标 KOReader 底栏：2px 方格黑白极简风格快捷模式 + 独立项开关
        int fm = ReaderBars.footMode(bars, minimal);
        LinearLayout fb = new LinearLayout(this);
        fb.setOrientation(LinearLayout.VERTICAL);
        fb.setPadding(0, dp(4), 0, dp(6));
        fb.addView(Blocks.titled(this, "Bottom bar", "阅读底栏", 16, true));
        fb.addView(new Blocks.SegBar(this, ReaderBars.FOOT_MODE_L, fm, new Blocks.SegBar.Listener() {
            @Override public void onPick(int i) {
                applyBars(ReaderBars.withFootMode(bars, i));
                if (sheetOpen == 3) openSheet(3);
            }
        }), Blocks.gap(this, 4));
        sheetBox.addView(fb, Blocks.match());
        if (fm != ReaderBars.FOOT_MODE_HIDDEN) {
            sheetRow("细进度条", "Progress bar", new Blocks.Switch(this, ReaderBars.hasFootProg(bars), new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) { applyBars(ReaderBars.setFootProg(bars, on)); if (sheetOpen == 3) openSheet(3); }
            }));
            if (ReaderBars.hasFootProg(bars)) {
                sheetRow("进度条范围", "Progress scope", new Blocks.Stepper(this, new String[] { "全书", "本章" },
                    bars.prog == ReaderBars.PROG_CHAPTER ? 1 : 0, new Blocks.Stepper.Listener() {
                        @Override public void onStep(int i) {
                            ReaderBars.Scheme nx = bars.copy();
                            nx.prog = i == 1 ? ReaderBars.PROG_CHAPTER : ReaderBars.PROG_BOOK;
                            nx.progAt = ReaderBars.AT_FOOT;
                            applyBars(nx);
                        }
                    }));
            }
            sheetRow("章节标题", "Chapter title", new Blocks.Switch(this, ReaderBars.hasFootChapter(bars), new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) { applyBars(ReaderBars.setFootChapter(bars, on)); if (sheetOpen == 3) openSheet(3); }
            }));
            sheetRow("页码与百分比", "Page & percent", new Blocks.Switch(this, ReaderBars.hasFootPagePct(bars), new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) { applyBars(ReaderBars.setFootPagePct(bars, on)); if (sheetOpen == 3) openSheet(3); }
            }));
            sheetRow("当前时间", "Clock", new Blocks.Switch(this, ReaderBars.hasFootTime(bars), new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) { applyBars(ReaderBars.setFootTime(bars, on)); if (sheetOpen == 3) openSheet(3); }
            }));
            sheetRow("电池电量", "Battery", new Blocks.Switch(this, ReaderBars.hasFootBatt(bars), new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) { applyBars(ReaderBars.setFootBatt(bars, on)); if (sheetOpen == 3) openSheet(3); }
            }));
        }
        sheetRow("页眉页脚", "Header & footer", Blocks.button(this, "更多自定义", false, new View.OnClickListener() {
            @Override public void onClick(View v) { openBarsSheet(); } }));
        sheetRow("阅读背景", "Background", new Blocks.Stepper(this, BG_L, bgMode, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { setBg(i); if (sheetOpen == 3) openSheet(3); } }));
        if (bgMode != 0) sheetRow("阅读背景透明度", "Opacity", new Blocks.Stepper(this, BG_ALPHA_L, bgAlphaIndex(), new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { bgAlpha = BG_ALPHA_V[i]; saveStyle(); applyBackground(); } }));
        if (bgMode == 3) sheetRow("背景图片", "Image", Blocks.button(this, "换一张", false, new View.OnClickListener() {
            @Override public void onClick(View v) { pickBgImage(); } }));
    }

    /** 模式：反色、翻页动画、点按翻页的方式。 */
    private void sheetMode() {
        sheetHead("Mode", "模式");
        java.util.Map<String, String> cfg = HostLink.kv(HostLink.KFB + "settings");
        sheetRow("反色（夜间）", "Invert", new Blocks.Switch(this, "1".equals(cfg.get("KFB_INVERT")), new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { HostLink.settings("KFB_INVERT=" + (on ? 1 : 0) + "\n"); paintQuickBar(on); } }));
        final int animCur = HostLink.num(cfg, "KFB_ANIM_MODE", 0);
        final int[] animLast = { animCur > 0 ? animCur : 1 };
        sheetRow(HostLink.animExperimental(this) ? "翻页动画（实验性）" : "翻页动画", HostLink.animExperimental(this) ? HostLink.ANIM_EXP_HINT : "Page slide · all apps", new Blocks.Switch(this, animCur > 0, new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { HostLink.settings("KFB_ANIM_MODE=" + (on ? animLast[0] : 0) + "\n"); } }));
        sheetRow("点按翻页", "Tap zones", new Blocks.Stepper(this, TAP_L, tapMode, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { tapMode = i; saveStyle(); } }).wrap());
        sheetRow("边缘滑动调光", "Left edge: light · right edge: warmth", new Blocks.Switch(this, edgeLight, new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { setEdgeLight(on); } }));
        if (!isPdf) {
            sheetRow("长按直接查词", "Hold a word to look it up", new Blocks.Switch(this, lpLookup, new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) { lpLookup = on; saveStyle(); } }));
            sheetBox.addView(Blocks.button(this, "词典顺序…", false, new View.OnClickListener() {
                @Override public void onClick(View v) { dictOrderDialog(); } }), Blocks.gap(this, 8));
        }
    }

    /** 系统：书签、跳转、清残影、面板、回桌面、回 Kindle。 */
    private void sheetSystem() {
        sheetHead("System", "系统");
        String[][] b = { { bookmarkedHere() ? "去掉书签" : "加书签", "跳转…", "整屏刷新" }, { "下拉面板", "回到桌面", "回 Kindle" } };
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            for (int k = 0; k < 3; k++) {
                final int id = r * 3 + k;
                TextView t = Blocks.button(this, b[r][k], false, new View.OnClickListener() { @Override public void onClick(View v) {
                    switch (id) {
                    case 0: toggleBookmark(); openSheet(5); break;
                    case 1: gotoDialog(); break;
                    case 2: HostLink.cmd("clear"); break;
                    case 3: Panel.open(ReaderActivity.this); break;
                    case 4: startActivity(HomeActivity.homeIntent(ReaderActivity.this)); overridePendingTransition(0, 0); break;   // 书留在后台，再点“继续阅读”直接回来
                    default: HostLink.cmd("exit"); break;
                    }
                } });
                LinearLayout.LayoutParams lp = Blocks.weight(1);
                if (k > 0) lp.leftMargin = dp(8);
                row.addView(t, lp);
            }
            sheetBox.addView(row, Blocks.gap(this, r == 0 ? 2 : 8));
        }
        // 看书时直接收进书单（#255：以前要退回书库长按才能放）
        if (path != null && path.length() > 0) sheetBox.addView(Blocks.button(this, "放进书单…", false, new View.OnClickListener() {
            @Override public void onClick(View v) { shelfDialog(); } }), Blocks.gap(this, 8));
        if (path != null && path.length() > 0) sheetBox.addView(Blocks.button(this, "生成阅读小票（截至今天）", false, new View.OnClickListener() {
            @Override public void onClick(View v) { progressTicket(); } }), Blocks.gap(this, 8));
        sheetBox.addView(Blocks.button(this, KoSync.enabled(this) ? "KOReader 进度同步（已开）…" : "KOReader 进度同步…", false, new View.OnClickListener() {
            @Override public void onClick(View v) { KoSyncActivity.open(ReaderActivity.this); } }), Blocks.gap(this, 8));
        // 开着同步、打开的是一本书：两个手动按钮（#677 / #696：自动同步信不过的时候，读者自己说了算）
        if (KoSync.enabled(this) && path != null && path.length() > 0) {
            sheetBox.addView(Blocks.button(this, "上传本书进度", false, new View.OnClickListener() {
                @Override public void onClick(View v) { koManualPush(); } }), Blocks.gap(this, 8));
            sheetBox.addView(Blocks.button(this, "拉取最新进度", false, new View.OnClickListener() {
                @Override public void onClick(View v) { koManualPull(); } }), Blocks.gap(this, 8));
        }
    }

    /** 这本书在哪些书单里：点一个加入 / 移出；最后一项新建书单并放进去（和书库长按的“放进书单”一样）。 */
    private void shelfDialog() {
        final List<String> names = Lib.shelves(this);
        String[] items = new String[names.size() + 1];
        for (int i = 0; i < names.size(); i++) items[i] = (Lib.shelfBooks(this, names.get(i)).contains(path) ? "✓  " : "　  ") + names.get(i);
        items[names.size()] = "＋ 新建书单";
        String t = bookTitle.length() > 0 ? bookTitle : new File(path).getName();
        new VeraDialog.Builder(this).title("《" + t + "》放进书单").items(items, new VeraDialog.OnPick() {
            @Override public void onPick(int which) {
                if (which < names.size()) {
                    String n = names.get(which);
                    boolean in = !Lib.shelfBooks(ReaderActivity.this, n).contains(path);
                    Lib.setInShelf(ReaderActivity.this, n, path, in);
                    VeraToast.show(ReaderActivity.this, (in ? "已放进书单「" : "已移出书单「") + n + "」");
                    return;
                }
                final android.widget.EditText in = Ui.editText(ReaderActivity.this);
                in.setSingleLine(true);
                in.setHint(L.t("书单名，比如：想读、科幻、工作"));
                new VeraDialog.Builder(ReaderActivity.this).title("新建书单").view(in).negative("取消", null)
                    .positive("建立", new Runnable() { @Override public void run() {
                        String n = String.valueOf(in.getText()).trim();
                        if (!Lib.createShelf(ReaderActivity.this, n)) { VeraToast.show(ReaderActivity.this, n.length() == 0 ? "名字不能为空" : "已有同名书单或名字太长（最多 20 字）"); return; }
                        Lib.setInShelf(ReaderActivity.this, n, path, true);
                        VeraToast.show(ReaderActivity.this, "已建立书单「" + n + "」并放进这本书");
                    } }).show();
            }
        }).negative("关闭", null).show();
    }

    private int dp(int v) { return Ui.dp(this, v); }
}
