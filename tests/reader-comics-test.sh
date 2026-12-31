#!/bin/sh
# D2 图片类：CBZ / 仅存储 CBR 漫画 + PDF 增强（docs/reader-roadmap.md 批 D2）。
#  1. tests-jvm/ImagePagerTest：自然排序、ComicInfo、CBZ / CBR（仅存储；压缩 / RAR5 给提示）、宽图判定与切半、白边检测（合成位图：
#     白纸 / 灰纸 + 噪点 / 扫描黑边 / 空白页 / 满版图 / 双栏）、全书统一框去离群、防抖、30 页稳定性、半页 / 分栏 / 适宽 / 缩放分屏、
#     对比度查表、缓存屏数（按堆大小，512 MB 机型更保守）、LRU 不挤掉正在显示的、设置编码。
#     VD_PERF=1 时量 100 页 CBZ 打开、内容框、整屏查表、版面计算、JPEG 解码缩放（ImageIO，只作量级参考）。
#  2. 静态检查：纯 Java 部分不碰 android.*；不引第三方库和 native；阅读页只在 PDF 段和几处一行钩子里改；书库认 cbz / cbr；
#     渲染都在 pdfWorker 上；词条齐全。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
J=$H/src/com/veradroid/home
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    mkdir -p $T/out $T/run
    "$JAVAC" -encoding UTF-8 -nowarn -d $T/out $J/ImagePager.java $J/ComicBook.java $J/MemPolicy.java $H/tests-jvm/com/veradroid/home/ImagePagerTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Djava.awt.headless=true -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.ImagePagerTest $T/run ${VD_PERF:+perf} > $T/log 2>&1 || F "ImagePagerTest"
    grep -v '^ok ' $T/log
    # 有 API 25 的 android.jar 时把图片模式的 Android 类编一遍（VD_ANDROID_JAR）
    AJ=${VD_ANDROID_JAR:-}
    if [ -n "$AJ" ] && [ -f "$AJ" ]; then
        e=$("$JAVAC" -encoding UTF-8 -nowarn -Xmaxerrs 3000 -source 8 -target 8 -proc:none -bootclasspath "$AJ" -sourcepath $H/src -d $T/api25 \
            $J/ImageReader.java $J/ImageReaderUi.java $J/PdfPages.java $J/ComicPages.java $J/PageImages.java $J/ReaderActivity.java 2>&1 \
            | grep -E '/(ImageReader|ImageReaderUi|PdfPages|ComicPages|PageImages|ImagePager|ComicBook|ReaderActivity)\.java:[0-9]+: error')
        [ -z "$e" ] || { F "API 25 compile errors:"; echo "$e"; }
    fi
else echo "reader-comics: no JDK, JVM part skipped"; fi
for f in ImagePager ComicBook; do grep -q '^import android\.' $J/$f.java && F "$f must stay plain Java"; done
grep -qE 'System.loadLibrary|^import (org\.apache|javax\.xml|com\.github)' $J/ImagePager.java $J/ComicBook.java $J/ComicPages.java $J/PdfPages.java $J/ImageReader.java $J/ImageReaderUi.java && F "no third-party / native"
# 渲染：PdfRenderer 只在 PdfPages（和书库封面 Books），按矩形用矩阵渲染；漫画区域解码 + inSampleSize
grep -q 'new PdfRenderer' $J/ReaderActivity.java && F "reader: PdfRenderer must go through PageImages"
grep -q 'p.render(bm, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)' $J/PdfPages.java || F "PdfPages: matrix render of a rect"
grep -q 'BitmapRegionDecoder.newInstance' $J/ComicPages.java && grep -q 'ImagePager.sampleSize' $J/ComicPages.java || F "ComicPages: region decode with sample size"
# 线程：都在阅读页的 pdfWorker 上，Handler 指主线程（ImageReader 在 pdfWorker 上 new）
grep -q 'new ImageReader(this, path, pdfWorker, pdfView, imgHost)' $J/ReaderActivity.java || F "reader: ImageReader on pdfWorker"
grep -q 'new Handler(android.os.Looper.getMainLooper())' $J/ImageReader.java || F "ImageReader: main-looper handler"
grep -q 'if (img != null) img.close()' $J/ReaderActivity.java || F "reader: close on pdfWorker in onDestroy"
# 阅读页钩子（批 C 同时在改页脚 / geometry / 计时：只许这几处）
R=$J/ReaderActivity.java
grep -q 'if (imgStep(-1)) return;' $R && grep -q 'if (imgStep(1)) return;' $R || F "reader: prev / next step inside a page"
grep -q 'isPdf && img != null && img.rtl()' $R || F "reader: rtl taps"
grep -q 'img.touch(e, ex, ey, slop / 2)' $R || F "reader: pinch / pan hook"
grep -q 'ComicBook.isComic(ext)' $R || F "reader: comics use the image path"
[ "$(grep -c 'img\.' $R)" -le 16 ] || F "reader: ImageReader used in more places than expected ($(grep -c 'img\.' $R))"
# 缓存按内存：低内存机型更保守
grep -q 'lowRam = MemClass.lowRam(a);' $J/ImageReader.java || F "low-RAM cache limit"
# #444：只看 isLowRamDevice 的话所有机型都算低内存（ro.config.low_ram=true），Scribe 大屏只剩 1 屏缓存
grep -q 'am.isLowRamDevice() ||' $J/ImageReader.java && F "#444: isLowRamDevice alone must not decide the image cache"
# #444：位图被挤掉回收时只重画一次、绕过缓存，不能 request 回去死循环
grep -q 'requestUncached(j.page, j.vi, j.rect)' $J/ImageReader.java || F "#444: recycled bitmap -> one uncached redraw"
grep -q 'request(j.page, j.vi, false, null); return; }   // 刚好被缓存挤掉' $J/ImageReader.java && F "#444: old redraw loop still there"
# #475：彩屏（KSC / Colorsoft）漫画保留彩色，不能被 applyLut 转成灰度
grep -q 'HostLink.num(HostLink.status(a), "hascolor", 0) == 1' $J/ImageReader.java || F "#475: detect color screen via hascolor"
grep -q 'ImagePager.applyLut(px, w \* n, lut, colorScreen)' $J/ImageReader.java || F "#475: ImageReader enhance must pass colorScreen"
grep -q 'ImagePager.defaultComicContrast(colorScreen)' $J/ImageReader.java || F "#475: default comic contrast must respect colorScreen"
grep -q 'colorScreen ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565' $J/ComicPages.java || F "#475: ComicPages uses ARGB_8888 on color screen"
# 书库
grep -q 's.endsWith(".cbz") || s.endsWith(".cbr")' $J/Lib.java || F "Lib.isBook: cbz / cbr"
grep -q 'ComicBook.isComic(n)' $J/Lib.java || F "Lib.Book.builtin: comics"
grep -q 'ComicBook.titleAuthor(f)' $J/Books.java || F "Books.info: ComicInfo"
grep -q 'static byte\[\] coverBytes(File f, int max)' $J/ComicBook.java || F "ComicBook.coverBytes for library covers"
# 词条
for k in '页面浏览（缩略图）' '裁白边：{0}' '左右两栏' '这个 CBR 是 RAR5 格式，内置阅读器暂不支持。请在电脑上转成 CBZ 再传过来'; do
    for l in en ja; do grep -qF "$k	" $H/assets/i18n/$l.txt || F "i18n $l: $k"; done
done
[ $fail = 0 ] && echo "reader-comics: ok"
exit $fail
