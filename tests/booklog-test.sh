#!/bin/sh
# 阅读档案“按书”（R30 / #407 KPW5）：本地书一本一条（累计时间、进度、最后阅读），长按删除这本书的阅读记录；书库删书时问要不要一起删（默认不删）。
#  1. BookLog（纯 Java）的 JVM 测试 tests-jvm/BookLogTest；
#  2. 静态检查：JournalActivity 有“按书”分栏且老的 tab=0..3 不变、删除记录的确认框“取消”是右边实心主按钮、
#     删书的两处（经典书库长按、方块“文件”删除）都接了默认关的开关、Journal 记下最后阅读时刻、新文字都有 en / ja。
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
    "$JAVAC" -encoding UTF-8 -nowarn -d $T/out $J/BookLog.java $H/tests-jvm/com/veradroid/home/BookLogTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.BookLogTest | grep -v '^ok ' || true
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.BookLogTest >/dev/null || F "BookLogTest"
else echo "booklog: no JDK, JVM part skipped"; fi
grep -q 'import android\.' $J/BookLog.java && F "BookLog must stay plain Java"
A=$J/JournalActivity.java
grep -q '"概览", "日历", "成就", "读书票", "按书"' $A || F "按书 tab must be appended (old tab=0..3 intents unchanged)"
grep -q 'T_BOOKS = 4' $A && grep -q 'Math.min(T_BOOKS, it.getIntExtra("tab"' $A || F "tab extra must reach T_BOOKS"
grep -q 'case T_BOOKS: books(); break;' $A || F "render must draw books()"
grep -q 'setOnLongClickListener' $A || F "long-press on a book row"
cf=$(sed -n '/private void confirmForget/,/^    }/p' $A)
echo "$cf" | grep -q '\.negative("删除记录"' || F "confirmForget: delete must be the left, outlined button"
echo "$cf" | grep -q '\.positive("取消", null)' || F "confirmForget: 取消 must be the right, filled (default) button"
ft=$(sed -n '/static View forgetToggle/,/^    }/p' $A)
echo "$ft" | grep -q 'on\[0\] = false' && echo "$ft" | grep -q 'switchView(c, false' || F "forgetToggle must default to off"
sed -n '/private void books()/,/private void confirmForget/p' $A | grep -q 'Animation\|animate()' && F "no animations on e-ink"
hm=$(sed -n '/items.add("删除文件…")/,/^        } });/p' $J/HomeActivity.java)
echo "$hm" | grep -q 'JournalActivity.forgetToggle' && echo "$hm" | grep -q 'if (alsoLog\[0\]) Journal.forgetBooks' || F "HomeActivity book delete must offer forgetting the record"
echo "$hm" | grep -q 'if (!Lib.delete(HomeActivity.this, b)) { VeraToast' || F "HomeActivity: forget only after the file is really deleted"
bf=$(sed -n '/private void deleteDialog/,/^    }/p' $J/BlocksFiles.java)
echo "$bf" | grep -q 'JournalActivity.forgetToggle(a, alsoLog)' && echo "$bf" | grep -q 'if (forgetLog && !deletedPaths.isEmpty())' || F "BlocksFiles delete must offer forgetting the record (only for really deleted files)"
grep -q 'putLong(b + "lt"' $J/Journal.java && grep -q 'putLong("b." + k + ".lt"' $J/Journal.java || F "Journal must record the last-read time"
# 新文字的 en / ja
for s in '按书' '不到 1 分钟' '进度未知' '共 {0} 本，最近读的在前。长按一本可以删除它的阅读记录。' '累计 {0} · {1} · 最后 {2}' '删除《{0}》的阅读记录？' '删除记录' '删除记录…' '同时删除阅读记录' '已删除这本书的阅读记录' '最后阅读：{0}' '位置：{0}（文件已不在）'; do
    for l in en ja; do grep -qF "$s	" $H/assets/i18n/$l.txt || F "$l.txt: no entry for $s"; done
done
python3 tools/i18n/extract.py todo en 2>/dev/null | grep -E 'JournalActivity.java|BlocksFiles.java|HomeActivity.java' | grep -E '按书|阅读记录|累计|最后阅读|位置：|翻页：|开始：|读完：|进度' && F "untranslated new strings above"
[ $fail = 0 ] && echo "booklog-test: all passed"
exit $fail
