#!/bin/sh
# 截至今天的阅读小票（R61 / #459）：没读完的书也能随时生成读书票（读完票模板，状态“读到 N%”，读完的仍写“读完”）。
#  1. ProgressTicket（纯 Java）的 JVM 测试 tests-jvm/ProgressTicketTest：进度文案、零记录、读完 / 没读完、天数；
#  2. 静态检查：书库长按（经典 / 方块）和阅读器菜单（系统单 / 转到）都有入口、零记录提示不出空票、
#     模板按 progress 分支、现生成的票不能点星 / 不用按编号的封面缓存、新文字都有 en / ja。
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
    "$JAVAC" -encoding UTF-8 -nowarn -d $T/out $J/ProgressTicket.java $H/tests-jvm/com/veradroid/home/ProgressTicketTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.ProgressTicketTest | grep -v '^ok ' || true
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.ProgressTicketTest >/dev/null || F "ProgressTicketTest"
else echo "progress-ticket: no JDK, JVM part skipped"; fi
grep -q 'import android\.' $J/ProgressTicket.java && F "ProgressTicket must stay plain Java"
L='生成阅读小票（截至今天）'
grep -q "items.add(\"$L\")" $J/HomeActivity.java || F "HomeActivity bookMenu: no entry"
grep -q "opts.add(\"$L\")" $J/BlocksFiles.java || F "BlocksFiles fileMenu: no entry"
[ "$(grep -c "\"$L\"" $J/ReaderActivity.java)" -ge 2 ] || F "ReaderActivity: need entries in sheetSystem and gotoDialog"
sed -n '/private void progressTicket()/,/^    }/p' $J/ReaderActivity.java | grep -q 'recordReading();' || F "reader must record pending time before the ticket"
op=$(sed -n '/static void openProgress/,/^    }/p' $J/JournalActivity.java)
echo "$op" | grep -q 'Journal.progressTicket(c, path, title, author, libPct) == null' && echo "$op" | grep -q 'VeraToast.show(c, "这本书还没有阅读记录' || F "openProgress must toast instead of an empty ticket"
grep -q 'if (!ProgressTicket.hasRecord(d)) return null;' $J/Journal.java || F "Journal.progressTicket must return null without records"
grep -q 'if (t.progress) return coverFor' $J/Journal.java || F "progress ticket must not use the per-number cover cache"
grep -q 't.progress || e.getAction()' $J/JournalActivity.java || F "progress ticket: no star tapping"
grep -q 'final boolean prog = t.progress, partial' $J/TicketArt.java || F "TicketArt.drawFinish must branch on progress"
for s in "$L" '这本书还没有阅读记录，读一会儿再来生成小票' '阅读小票 · READING TICKET' '截至今天 / READING SO FAR' '截至日期 · TO DATE' '截至今天 SO FAR' '读到 {0}%' '读到'; do
    for l in en ja; do grep -qF "$s	" $H/assets/i18n/$l.txt || F "$l.txt: no entry for $s"; done
done
[ $fail = 0 ] && echo "progress-ticket-test: all passed"
exit $fail
