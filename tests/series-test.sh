#!/bin/sh
# R39 丛书分卷归组：书架上同一系列叠成一摞、系列页按卷号排、长按移出 / 手动设系列、阅读器最后一页“下一卷”。
#  1. JVM 测试 tests-jvm/SeriesTest：书名规则正例 / 反例各 20 条以上、归组（作者不同不归、单本不成摞、移出 / 手动）、卷号排序、
#     下一卷（跳过同一卷的另一格式）、EPUB calibre:series / EPUB3 belongs-to-collection / FB2 sequence / CBZ ComicInfo、
#     1000 / 2000 本归组耗时（打印 time 行）；
#  2. 静态检查：系列字段跟索引一起存（打开书架不重新解析）、老索引只在后台重读 EPUB / FB2 / CBZ、归组结果缓存、
#     设置开关默认开、两种书库都接上、长按菜单、阅读器下一卷不加定时器 / 动画、新文字都有 en / ja。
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
    "$JAVAC" -encoding UTF-8 -nowarn -d $T/out $J/Series.java $J/BookMeta.java $J/ComicBook.java $J/ImagePager.java $J/MemPolicy.java $H/tests-jvm/com/veradroid/home/SeriesTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.SeriesTest $T/run > $T/log 2>&1 || F "SeriesTest"
    grep -v '^ok ' $T/log
else echo "series: no JDK, JVM part skipped"; fi
for f in Series BookMeta ComicBook; do grep -q '^import android\.' $J/$f.java && F "$f must stay plain Java"; done
L=$J/Lib.java
# 索引：系列名、卷号、版本、书名规则结果都存进 libidx；读索引时直接用（#425 起一行的读写在 LibRules.java，JVM 测试见 library-filter-test）
LR=$J/LibRules.java
grep -q 'b.series = f\[7\]; b.seriesIdx = f\[8\]; b.seriesDone = SERIES_VER.equals(f\[9\])' $LR || F "index must load series fields"
grep -q 'one(b.series) + "\\n" + one(b.seriesIdx)' $LR || F "index must save series fields"
grep -q 'b.hitFor = f\[10\]' $LR || F "index must keep the title-rule result"
# 老索引：只有可能带系列元数据的格式后台重读；不是每次打开书架都解析
grep -q 'if (b.metaDone && !seriesCapable(n)) { b.seriesDone = true; continue; }' $L || F "pumpMeta must skip formats without series metadata"
sed -n '/static List<Book> shelf(/,/^    }/p' $L | grep -q 'readMeta\|BookMeta\.' && F "shelf() must not parse books"
sed -n '/private static List<Book> group(/,/^    }/p' $L | grep -q 'readMeta\|BookMeta\.\|ComicBook\.' && F "group() must not parse books"
grep -q 'if (key.equals(shelfKey) && shelfMemo != null)' $L || F "grouping result must be memoized"
# 书名规则（正则）不在主线程跑：toIn 只用索引里存的结果，新书交给 pumpHits 后台算
sed -n '/private static Series.In toIn(/,/^    }/p' $L | grep -q 'Series.fromTitle' && F "toIn must not run title rules on the main thread"
grep -q 'got\[i\] = Series.fromTitle(titles.get(i))' $L || F "title rules computed in the background (pumpHits)"
grep -q 'if (seriesDirty) { seriesDirty = false; changed(true); }' $L || F "series found while pumping: one redraw at the end"
# 设置：默认开，两种风格都有
grep -q 'static final String SERIES_KEY = "lib_series"' $L && grep -q 'getBoolean(SERIES_KEY, true)' $L || F "setting key / default on"
grep -q 'Lib.SERIES_KEY, true)' $J/HomeActivity.java && grep -q 'Lib.setGroupSeries(HomeActivity.this, on)' $J/HomeActivity.java || F "classic settings switch"
grep -q 'Lib.SERIES_KEY, true)' $J/BlocksSettings.java && grep -q 'Lib.setGroupSeries(a, on)' $J/BlocksSettings.java || F "blocks settings switch"
# 两种书库都用 Lib.shelf，点一摞进系列页、返回键退出系列页
grep -q 'Lib.shelf(a, sort, filter' $J/LibraryPage.java || F "classic library uses Lib.shelf"
grep -q 'Lib.shelf(a, libSort' $J/BlocksHome.java || F "blocks library uses Lib.shelf"
grep -q 'if (b.isStack()) { if (a instanceof HomeActivity) ((HomeActivity) a).openSeries(b); return; }' $L || F "Lib.open: stack opens the series page"
grep -q 'libPage.inSeries()) libPage.closeSeries()' $J/HomeActivity.java || F "back key leaves the classic series page"
grep -q 'if (inSeries()) { closeSeries(); return true; }' $J/BlocksHome.java || F "back key leaves the blocks series page"
grep -q 'Lib.volumes(seriesKey)' $J/LibraryPage.java && grep -q 'Lib.volumes(libSeries)' $J/BlocksHome.java || F "series page lists volumes"
# 封面网格叠影 + 角标；列表一行系列名和进度
grep -q 'if (book.isStack()) { drawStack(c, w, h); return; }' $J/CoverView.java || F "stack cover"
grep -q 'book.volsDone + "/" + book.vols.size()' $J/CoverView.java || F "stack badge read/total"
grep -q 'static String stackSub' $J/ShelfRows.java || F "list row for a stack"
# 长按
grep -q 'if (b.isStack()) { stackMenu(b); return; }' $J/HomeActivity.java || F "long-press a stack"
grep -q 'Lib.removeFromSeries(HomeActivity.this, b)' $J/HomeActivity.java && grep -q 'items.add("手动设系列…")' $J/HomeActivity.java || F "long-press a book: remove / set series"
# 改名 / 删除：手动设置跟着走
grep -q 'moveSeries(c, from, np)' $L && grep -q 'moveSeries(c, b.path, null)' $L || F "rename / delete carry the manual series"
# 阅读器：最后一页才找下一卷，只找一次；不加定时器、动画
R=$J/ReaderActivity.java
grep -q 'nextVolume(total > 1 && page >= total - 1)' $R || F "reader: next volume on the last page"
nv=$(sed -n '/private void nextVolume(boolean atEnd)/,/^    private void openNextVolume/p' $R)
echo "$nv" | grep -q 'Lib.nextVolume(this, path)' || F "reader uses Lib.nextVolume"
echo "$nv" | grep -q 'postDelayed\|animate\|Animation\|Timer' && F "next-volume button: no timers / animation"
# 新文字的 en / ja
for s in '系列 · {0} 本' '已读 {0}' '{0} 本 · 已读 {1}' '移出系列「{0}」' '《{0}》已移出系列' '手动设系列…' '查看各卷' '读《{0}》' '解散这一摞…' '解散「{0}」？' \
         '系列名，比如：三体' '第几卷（数字，可不填）' '《{0}》的系列' '已恢复自动识别系列' '已放进系列「{0}」' '书架按系列叠起来' '下一卷：《{0}》' '打不开下一卷'; do
    for l in en ja; do grep -qF "$s	" $H/assets/i18n/$l.txt || F "$l.txt: no entry for $s"; done
done
[ $fail = 0 ] && echo "series-test: all passed"
exit $fail
