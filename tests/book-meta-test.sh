#!/bin/sh
# R24 书名智能识别：书库按书里写的书名 / 作者显示（EPUB OPF、MOBI/AZW3 的 EXTH、PDF 的 Info），文件名不动；可选“按书名重命名”。
#  1. BookMeta / BookRename（纯 Java）的 JVM 测试 tests-jvm/BookMetaTest：自造的最小 EPUB / MOBI / PDF（UTF-8 / GBK、缺字段、损坏），改名与键迁移；
#  2. 静态检查：书库首屏不等解析（扫描里最多顺手读几本，其余后台分批）、按路径+大小+时间缓存、设置开关默认开、长按菜单有改名且确认框写新名字、
#     改名迁进度 / 笔记 / 书单 / 阅读档案路径、阅读档案按路径接上、Kindle 书库里的不改名、网页和家庭书库接上、新文字都有 en / ja。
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
    "$JAVAC" -encoding UTF-8 -nowarn -d $T/out $J/BookMeta.java $J/BookRename.java $H/tests-jvm/com/veradroid/home/BookMetaTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.BookMetaTest $T/run | grep -v '^ok ' || true
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.BookMetaTest $T/run >/dev/null || F "BookMetaTest"
else echo "book-meta: no JDK, JVM part skipped"; fi
for f in BookMeta BookRename; do grep -q '^import android\.' $J/$f.java && F "$f must stay plain Java"; done
# 大文件只读头部：不整个读文件
grep -q 'RandomAccessFile' $J/BookMeta.java && grep -q 'PDF_WINDOW' $J/BookMeta.java || F "BookMeta must only read the head / tail"
grep -q 'readAllBytes\|Files\.read' $J/BookMeta.java && F "BookMeta must not read whole files"
L=$J/Lib.java
# 首屏：扫描线程里最多顺手读 INLINE_META 本，其余后台分批（pumpMeta），扫描里不再整本整本地 Books.info
grep -q 'INLINE_META = 8, BATCH_META = 16' $L || F "inline / batch limits"
grep -q 'pumpMeta(app);' $L || F "scan must start the background title pump"
sed -n '/private static void scanOnMain/,/^    }/p' $L | grep -q 'Books.info' && F "scan must not parse every new book synchronously"
grep -q 'META_VER.equals(f\[6\])' $J/LibRules.java || F "index keeps the parsed title (cache by path + size + mtime)"
grep -q 'static final String META_TITLE_KEY = "lib_meta_title"' $L || F "setting key"
grep -q 'getBoolean(META_TITLE_KEY, true)' $L || F "setting must default to on"
grep -q 'Lib.META_TITLE_KEY, true)' $J/HomeActivity.java && grep -q 'Lib.setShowMeta(HomeActivity.this, on)' $J/HomeActivity.java || F "classic settings switch"
grep -q 'prefs.getBoolean(Lib.META_TITLE_KEY, true)' $J/BlocksSettings.java && grep -q 'Lib.setShowMeta(a, on)' $J/BlocksSettings.java || F "blocks settings switch"
# 改名
grep -q 'items.add("按书名重命名…")' $J/HomeActivity.java || F "long-press menu: rename to title"
sed -n '/private void renameByTitle/,/^    }/p' $J/HomeActivity.java | grep -q 'to.getName()' || F "confirm dialog must show the new name"
grep -q 'BlocksFiles.migrateReaderPrefs(c, from, np)' $L || F "rename must migrate reader keys"
mr=$(sed -n '/static void migrateReaderPrefs/,/^    }/p' $J/BlocksFiles.java)
echo "$mr" | grep -q 'BookNotes.move' && echo "$mr" | grep -q 'Lib.moveInShelves' && echo "$mr" | grep -q 'BookRename.readerKeys' && echo "$mr" | grep -q 'BookRename.journalPaths' || F "migrateReaderPrefs: notes / shelves / reader keys / journal paths"
grep -q 'inKindleLibrary(b.file)) return null' $L || F "books in the Kindle library are not renamed"
grep -q 'static String keyOf(Context c' $J/Journal.java && grep -q 'BookRename.journalKeyForPath' $J/Journal.java || F "Journal must find the record by path when the shown title changes"
# 网页 / 家庭书库
grep -q 'Lib.metaFor(f.getAbsolutePath()' $J/WebAdmin.java || F "web file list carries titles"
grep -q 'itemRes.put("title", t.title)' $J/Transfer.java || F "upload result carries the title"
grep -q 'function bookName(x)' $H/assets/web.html || F "web page shows titles"
grep -q 'static String shownTitle' $J/HomeLibraryActivity.java || F "OPDS list strips file extensions"
# 新文字的 en / ja
for s in '按书名重命名…' '按书名重命名' '找不到这本书的文件了' '已改名为 {0}' '书库显示书名（而不是文件名）' '已下载到书库：《{0}》（{1}）'; do
    for l in en ja; do grep -qF "$s	" $H/assets/i18n/$l.txt || F "$l.txt: no entry for $s"; done
done
[ $fail = 0 ] && echo "book-meta-test: all passed"
exit $fail
