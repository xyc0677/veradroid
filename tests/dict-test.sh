#!/bin/sh
# #401 自带阅读器查词：Dict 的 JVM 测试（造小 StarDict：.dict / dictzip / 普通 gzip / .idx.gz / 64 位偏移 / .syn / 大小写 / 词形 / 子文件夹 / 压缩包提示）+ 接线检查。
cd "$(dirname "$0")/.." || exit 2
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
fail=0
need() { grep -qF -- "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
grep -q 'import android\.' $S/Dict.java && { echo "FAIL Dict.java must stay plain Java"; fail=1; }
need $S/ReaderActivity.java 'Dict.noHit()' 'reader must say why nothing was found'
need $S/VocabActivity.java 'Dict.noHit()' 'vocab must say why nothing was found'
for l in en ja; do need $H/assets/i18n/$l.txt '找到了压缩包 {0}' "$l.txt: archive hint"; need $H/assets/i18n/$l.txt '词典里没查到（有词典读取出错' "$l.txt: read problem"; done
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    o=$(mktemp -d); trap 'rm -rf "$o"' EXIT
    "$JAVAC" -encoding UTF-8 -nowarn -d $o $S/Dict.java $H/tests-jvm/com/veradroid/home/DictTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -Djava.io.tmpdir=$o -cp $o com.veradroid.home.DictTest || fail=1
else
    echo "no JDK here: JVM part skipped"
fi
[ $fail = 0 ] && echo "dict: ok"
exit $fail
