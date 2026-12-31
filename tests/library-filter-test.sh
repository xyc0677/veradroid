#!/bin/sh
# #425 书库里混进 Kindle 系统文件：
#  1. JVM 测试 tests-jvm/LibFilterTest：LibRules.systemFile 正例（剪报、各语言用户指南、.sdr 里的、隐藏文件夹、下载里的日志）/
#     反例（名字里碰巧有 log / guide / kindle / clippings 的真书）、LibRules.format、libidx 一行的新旧版本互读
#     （2.0.152 读 R39 之后写的索引、2.0.152 写回后新版再读、坏行两边都跳过）；
#  2. 静态检查：扫描时就过滤（walk + 阅读历史 + 读索引 + adopt）、设置开关默认开、长按“不在书库显示”、隐藏清单单独存
#     （不进 libidx，旧版不认也不出错）、设置里能恢复 / 全部恢复、格式多选两种书库都有并且记住、新文字都有 en / ja。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
J=$H/src/com/veradroid/home
L=$J/Lib.java
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    mkdir -p $T/out
    "$JAVAC" -encoding UTF-8 -nowarn -d $T/out $J/LibRules.java $J/LibEntry.java $J/Series.java $H/tests-jvm/com/veradroid/home/LibFilterTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.LibFilterTest > $T/log 2>&1 || F "LibFilterTest"
    grep -v '^ok ' $T/log
else echo "library-filter: no JDK, JVM part skipped"; fi
for f in LibRules LibEntry; do grep -q '^import android\.' $J/$f.java && F "$f must stay plain Java"; done

# 索引：Lib 只通过 LibRules 读写一行；Book 的索引字段在 LibEntry 里
grep -q 'static final class Book extends LibEntry' $L || F "Lib.Book extends LibEntry"
grep -q 'e.putString(b.path, LibRules.encode(b))' $L || F "saveIndex uses LibRules.encode"
grep -q 'LibRules.decode(b, (String) e.getValue(), retryCovers)' $L || F "load uses LibRules.decode"
grep -q 'static final String META_VER = LibRules.META_VER' $L && grep -q 'static final String SERIES_VER = LibRules.SERIES_VER' $L || F "one META_VER / SERIES_VER"
# 只往尾部追加：f[0..6] 的含义不能动
grep -q 'b.mtime = Long.parseLong(f\[0\]); b.size = Long.parseLong(f\[1\])' $J/LibRules.java || F "index: mtime / size stay at 0 / 1"
grep -q 'if (f.length > 10) {' $J/LibRules.java || F "index: R39 fields only read when present"

# 扫描时过滤
grep -q 'isBook(n) && !(hideSys && LibRules.systemFile(f.getPath()))' $L || F "walk must skip system files"
grep -q 'LibRules.excludedHtml(f.getPath())' $L || F "walk must skip download html"
grep -q 'if (hideSys && LibRules.systemFile(f.getAbsolutePath())) continue;' $L || F "scan (incl. reading history) must skip system files"
grep -q 'if (LibRules.excludedHtml(f.getAbsolutePath())) continue;' $L || F "scan must skip download html"
grep -q 'if (hideSys && LibRules.systemFile(k)) continue;' $L || F "index load must drop system files"
grep -q 'if (LibRules.excludedHtml(k)) continue;' $L || F "index load must drop download html"
grep -q '(hideSys && LibRules.systemFile(b.path))) return;' $L || F "adopt must not add system files"
grep -q 'if (LibRules.excludedHtml(b.path)) return;' $L || F "adopt must not add download html"
grep -q 's.endsWith(".html") || s.endsWith(".htm")' $L || F "Lib.isBook must recognize .html / .htm (R66)"
grep -q 'static final String HIDE_SYS_KEY = "lib_hide_sys"' $L && grep -q 'hideSys = h.getBoolean(HIDE_SYS_KEY, true)' $L || F "system-file switch key / default on"
grep -q 'Lib.HIDE_SYS_KEY, true)' $J/HomeActivity.java && grep -q 'Lib.setHideSys(HomeActivity.this, on)' $J/HomeActivity.java || F "classic settings switch"
grep -q 'Lib.HIDE_SYS_KEY, true)' $J/BlocksSettings.java && grep -q 'Lib.setHideSys(a, on)' $J/BlocksSettings.java || F "blocks settings switch"

# 不在书库显示：单独的 prefs，不进 libidx
grep -q 'Store.prefs(c, "libhide")' $L && grep -q 'e.getKey().startsWith("/") && Boolean.TRUE.equals(e.getValue())' $L || F "hidden list in its own prefs (only paths, not __migrated)"
sed -n '/static String encode(/,/^    }/p' $J/LibRules.java | grep -q 'hidden\|fmtOff' && F "hidden / formats must not go into libidx"
grep -q 'if (hidden.contains(b.path)) continue;' $L || F "library list skips hidden books"
grep -q 'b.hideRecent || hiddenKfx(b) || hidden.contains(b.path)' $L || F "recent reading skips hidden books"
grep -q 'moveHidden(c, from, np)' $L && grep -q 'moveHidden(c, b.path, null)' $L || F "rename / delete carry the hidden mark"
grep -q 'items.add("不在书库显示"); acts.add(new Runnable() { @Override public void run() { hideFromLibrary(b); } });' $J/HomeActivity.java || F "long-press a book: hide"
grep -q 'hideFromLibrary(s)' $J/HomeActivity.java || F "long-press a stack: hide"
grep -q 'Lib.unhide(HomeActivity.this, paths.get(which))' $J/HomeActivity.java && grep -q 'Lib.unhideAll(HomeActivity.this)' $J/HomeActivity.java || F "settings: restore one / all"
grep -q 'hiddenBooksDialog(' $J/BlocksSettings.java || F "blocks settings: hidden books"
grep -q '已隐藏的书（{0}）' $J/HomeActivity.java || F "classic settings: hidden books"

# 格式多选：两种书库都有，记住
grep -q 'static final String FMT_OFF_KEY = "lib_fmt_off"' $L && grep -q 'h.getString(FMT_OFF_KEY, "")' $L || F "format filter persisted"
grep -q 'fmtOff.contains(LibRules.format(b.path))' $L || F "format filter applied in sorted0"
grep -q 'fmtKey + "|" + hidden.size()' $L || F "sort / shelf memo keys include the format filter"
grep -q 'a.formatFilterDialog(' $J/LibraryPage.java || F "classic library: format filter"
grep -q 'a.formatFilterDialog(' $J/BlocksHome.java || F "blocks library: format filter"
grep -q 'static List<String\[\]> formats()' $L || F "formats listed from the library"

# 新文字的 en / ja
for s in '不在书库显示' '《{0}》不再在书库显示。要恢复：设置 › 已隐藏的书' '已隐藏的书（{0}）' '点一本让它回到书库。' '全部恢复' '已恢复到书库' '已全部恢复到书库' '没有隐藏的书' \
         '显示哪些格式' '勾上的格式才在书库里显示。' '{0}（{1} 本）' '一种都没勾，书库显示全部格式' '格式…' '格式…（已筛选）' '{0} · 部分格式' '格式' '格式（已筛选）' \
         '书库不收 Kindle 系统文件' '查看'; do
    for l in en ja; do grep -qF "$s	" $H/assets/i18n/$l.txt || F "$l.txt: no entry for $s"; done
done
[ $fail = 0 ] && echo "library-filter-test: all passed"
exit $fail
