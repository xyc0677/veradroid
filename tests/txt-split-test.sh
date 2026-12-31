#!/bin/sh
# #399 传书时切开大 TXT：TxtSplit 的 JVM 测试（造 GBK / UTF-8 / UTF-16 大 TXT，查章节完整、编码不坏、每本 ≤ 5 MB、文件名）+ 接线的静态检查。
cd "$(dirname "$0")/.." || exit 2
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
fail=0
need() { grep -qF -- "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
grep -q 'import android\.' $S/TxtSplit.java && { echo "FAIL TxtSplit.java must stay plain Java"; fail=1; }
need $S/Transfer.java 'TxtSplit.split(' 'upload must split when asked'
need $S/Transfer.java '"txtMax", ReaderActivity.txtLimitBytes()' 'state must tell the page the reader limit'
need $H/assets/web.html "url+'&split=1'" 'web page must ask and pass split=1'
for l in en ja; do need $H/assets/i18n/web.$l.txt '已按章节分成 {0} 本' "web.$l.txt: split message"; done
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    o=$(mktemp -d); trap 'rm -rf "$o"' EXIT
    "$JAVAC" -encoding UTF-8 -nowarn -d $o $S/Epub.java $S/Mobi.java $S/TxtSplit.java $H/tests-jvm/com/veradroid/home/TxtSplitTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $o com.veradroid.home.TxtSplitTest || fail=1
else
    echo "no JDK here: JVM part skipped"
fi
[ $fail = 0 ] && echo "txt-split: ok"
exit $fail
