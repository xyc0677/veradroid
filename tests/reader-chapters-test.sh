#!/bin/sh
# #405 阅读器按章：TXT 章节另起一页（断点）、底栏按章跳（上一章 / 下一章、进度条）、大 TXT 章节缓存；#402 面板手机管理小卡片。
# ReaderChapters 的 JVM 测试（JDK 在就跑）+ 接线的静态检查。
cd "$(dirname "$0")/.." || exit 2
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
fail=0
need()   { grep -qF -- "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
grep -q 'import android\.' $S/ReaderChapters.java && { echo "FAIL ReaderChapters.java must stay plain Java"; fail=1; }
need $S/ReaderActivity.java 'lim = ReaderChapters.limit(br, i, lim)' 'pageEnd stops at the next chapter break'
need $S/ReaderActivity.java 'if (g.chapBreak) g.sig += "|CP";' 'chapter page setting is part of the layout signature'
need $S/ReaderActivity.java 'chapterPage = p.getBoolean("chpage", true);' 'chapter page defaults on'
need $S/ReaderActivity.java 'bookToc = txtTocCached(f, c);' 'txt chapters cached'
need $S/ReaderActivity.java 'setTxtBreaks(c, bookToc);' 'breaks set before the first page'
need $S/ReaderActivity.java 'ReaderTurn.prevStartNear(provChapter.text, provStart, cut, ReaderChapters.floor(br, provStart))' 'previous page starts from the chapter break'
need $S/ReaderActivity.java 'if (chromeVisible && !navKeep) toggleChrome();' 'chapter buttons keep the bar open'
need $S/ReaderActivity.java 'navPrev = navButton(true);' 'bottom bar: previous chapter'
need $S/ReaderActivity.java 'nav.addView(blkSeek, ' 'blocks bottom bar: chapter nav'
need $S/Panel.java 'paintXfer(boolean on, String url, String pin)' 'panel: phone management row shows address and PIN'
need $S/BlocksPanel.java 'else xferPop.show();' 'blocks panel: phone management shows the small card'
for l in en ja; do
    for k in '章节另起一页' '上一章' '下一章' '已经是第一章' '已经是最后一章' '第 {0} / {1} 页' '第 {0} 章' '手机管理已打开' '二维码 ›' '‹ 上一章' '下一章 ›' '另起一页' '接着排'; do
        cut -f1 $H/assets/i18n/$l.txt | grep -qxF -- "$k" || { echo "FAIL $l.txt: no entry for $k"; fail=1; }
    done
done
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    o=$(mktemp -d); trap 'rm -rf "$o"' EXIT
    "$JAVAC" -encoding UTF-8 -nowarn -d $o $S/Epub.java $S/Mobi.java $S/ReaderTurn.java $S/ReaderChapters.java $H/tests-jvm/com/veradroid/home/ReaderChaptersTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $o com.veradroid.home.ReaderChaptersTest || fail=1
else
    echo "no JDK here: JVM part skipped"
fi
[ $fail = 0 ] && echo "reader-chapters: ok"
exit $fail
