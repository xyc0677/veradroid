#!/bin/sh
# 读书专注时段（R27）：JVM 测试 ReadFocusTest（时段跨午夜 / 星期 / 边界、放行冷却、阅读类判断）+ 接线（只挂在 HostService 现有的
# 前台变化检测上、不另起轮询；提示页不逐秒刷新；设置入口）+ en / ja 词条。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
S=$H/src/com/veradroid/home

# ---- 1. JVM
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    T=$(mktemp -d)
    "$JAVAC" -encoding UTF-8 -nowarn -d $T $S/ReadFocus.java $S/AppReco.java $H/tests-jvm/com/veradroid/home/ReadFocusTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.ReadFocusTest || fail=1
    rm -rf $T
else
    echo "readfocus: no JDK, JVM part skipped"
fi
grep -q '^import android\.' $S/ReadFocus.java && F "ReadFocus must stay plain Java (JVM test)"

# ---- 2. 接线
need() { grep -qE "$2" "$1" || F "$(basename "$1"): $3"; }
need $S/HostService.java '^        ReadFocusGate\.onForeground\(this, pkg, cls\);' 'hooked into writeForeground'
[ "$(grep -c 'ReadFocusGate\.' $S/HostService.java)" = 1 ] || F "HostService: only the one foreground hook"
grep -nE 'postDelayed|Timer|scheduleAtFixedRate|AlarmManager' $S/ReadFocusGate.java && F "ReadFocusGate must not poll"
need $S/ReadFocusGate.java 'Kids\.blockReason\(c, pkg\) != null' 'no second layer over kids mode'
need $S/ReadFocusGate.java 'getLaunchIntentForPackage\(pkg\) == null\) return' 'no launcher entry (dialogs, choosers) = let through'
need $S/ReadFocusGate.java 'BlocksCards\.readers\(c\), reco\(c\)' 'reading apps from the readers list + appreco.conf'
need $S/ReadFocusGate.java 'Stats\.readingMs\(c, 1\)' "today's reading minutes from Stats"
need $S/ReadFocusActivity.java 'h\.postDelayed\(reveal, wait \* 1000L\)' 'one delayed reveal'
[ "$(grep -c 'postDelayed' $S/ReadFocusActivity.java)" = 1 ] || F "ReadFocusActivity: no per-second countdown"
need $S/ReadFocusActivity.java 'ReadFocusGate\.grant\(pkg\)' 'continue = 5 min pass'
need $H/AndroidManifest.xml 'android:name="\.ReadFocusActivity"' 'manifest'
need $S/BlocksSettings.java 'ReadFocusActivity\.openSettings\(a\)' 'settings entry'
need $S/HomeActivity.java 'ReadFocusActivity\.openSettings\(HomeActivity\.this\)' 'classic settings entry'
need $S/ReadFocusGate.java 'getBoolean\(K_ON, false\)' 'off by default'

# ---- 3. en / ja
for l in en ja; do
    for s in '读书专注时段' '现在是读书时间' '今天已读 {0} 分钟' '回去读书' '{0} 秒后可以继续打开' '继续打开“{0}”' '“{0}”先放一放' \
             '读书专注时段：开' '读书专注时段：关' '开始时间' '结束时间' '{0}（第二天）' '每天' '工作日' '周末' '等几秒才能继续打开' '{0} 点'; do
        grep -qF "$s	" $H/assets/i18n/$l.txt || F "$l.txt: no $s"
    done
done
# 专注时段判断阅读类只用明确名单，不用 Stats 的关键词猜测（"book" 会把 facebook 算成阅读类而放行）
if grep -q 'isThirdPartyReadingApp' android/packages/VeraHome/src/com/veradroid/home/ReadFocusGate.java; then echo "FAIL: ReadFocusGate uses keyword-guessing isThirdPartyReadingApp"; fail=1; fi
grep -q 'static boolean isListedReadingApp' android/packages/VeraHome/src/com/veradroid/home/Stats.java || { echo "FAIL: Stats.isListedReadingApp missing"; fail=1; }
[ $fail = 0 ] && echo "readfocus: ok"
exit $fail
