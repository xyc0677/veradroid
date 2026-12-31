#!/bin/sh
# 阅读统计 / 继续阅读算上 Reeden（R64 / #463–#467）：
#  1. ReaderList（纯 Java）的 JVM 测试 tests-jvm/ReaderListTest：默认名单含 app.reeden.eink；改过名单的老用户只补新默认项，删掉的不加回；
#  2. 静态检查：BlocksCards.readers 走迁移；保存名单时记下已见过的默认项；恢复默认 / 重置清掉；Stats 阅读统计认 app.reeden.。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
J=$H/src/com/veradroid/home
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    mkdir -p $T/out
    "$JAVAC" -encoding UTF-8 -nowarn -d $T/out $J/ReaderList.java $H/tests-jvm/com/veradroid/home/ReaderListTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.ReaderListTest | grep -v '^ok ' || true
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.ReaderListTest >/dev/null || F "ReaderListTest"
else echo "reader-list: no JDK, JVM part skipped"; fi
grep -q 'import android\.' $J/ReaderList.java && F "ReaderList must stay plain Java"
grep -q 'static final String READERS_DEFAULT = ReaderList.DEFAULT;' $J/BlocksCards.java || F "BlocksCards must use ReaderList.DEFAULT"
sed -n '/static List<String> readers(Context c)/,/^    }/p' $J/BlocksCards.java | grep -q 'ReaderList.migrate(saved, seen, READERS_DEFAULT)' || F "readers() must migrate edited lists"
grep -q 'putString(ReaderList.SEEN_KEY, BlocksCards.READERS_DEFAULT)' $J/BlocksSettings.java || F "readersDialog save must record seen defaults"
grep -q 'remove("blk_readers").remove(ReaderList.SEEN_KEY)' $J/BlocksSettings.java || F "restore default must clear seen"
grep -q 'remove("blk_readers").remove(ReaderList.SEEN_KEY)' $J/HomeActivity.java || F "home reset must clear seen"
grep -q '"app.reeden."' $J/Stats.java || F "Stats READING_PREFIXES: no Reeden"
grep -q 'BUILTIN_LABELS.put("app.reeden.eink", "Reeden")' $J/Stats.java || F "Stats: no Reeden label"
grep -q '^app.reeden.eink' host/pw6/boot/appprofiles.conf || F "package name evidence (appprofiles) missing"
[ $fail = 0 ] && echo "reader-list-test: all passed"
exit $fail
