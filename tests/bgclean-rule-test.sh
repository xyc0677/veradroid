#!/bin/sh
# R57 / 反馈 #449：“清后台”说没有可清的，切换器“全部关闭”回到桌面却清掉两个约 150 MB——两处对“哪些算后台、能不能清”各判断各的。
# 现在只有 BgRule 一套：JVM 测 BgRuleTest（规则 / 可用内存一行 / 结果文案 / en ja 词条），再核对各个入口都走它、没有人自己另写判断，
# 两种下拉面板都显示可用内存。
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
    "$JAVAC" -encoding UTF-8 -nowarn -d $T $S/BgRule.java $S/I18nTable.java $H/tests-jvm/com/veradroid/home/BgRuleTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.BgRuleTest $H/assets/i18n/en.txt $H/assets/i18n/ja.txt || fail=1
    rm -rf $T
else
    echo "bgclean-rule: no JDK, JVM part skipped"
fi
grep -q '^import android\.' $S/BgRule.java && F "BgRule must stay plain Java (JVM test)"

# ---- 2. 入口都走 BgRule
need() { grep -qE "$2" "$1" || F "$(basename "$1"): $3"; }
need $S/Cleaner.java 'BgRule\.judge\(pkg, keepPkg' 'Cleaner.judge 用 BgRule.judge'
need $S/Cleaner.java 'int why = judge\(c, p, fg, fgSvcs\)' '清后台 / 自动清理的名单用 Cleaner.judge'
need $S/Cleaner.java 'BgRule\.mayEnd\(p\.importance, userPicked\)' 'kill 用 BgRule.mayEnd 看进程状态'
need $S/SwitcherActivity.java 'Cleaner\.judge\(this, pkg, null, fgSvcs\)' '切换器全部关闭用同一个判断'
# 以前的分叉：kill 里要 importance >= BACKGROUND，有普通后台服务就不动（#449 根因）
grep -n 'IMPORTANCE_BACKGROUND' $S/Cleaner.java $S/SwitcherActivity.java && F "不能再按 IMPORTANCE_BACKGROUND 另判（和切换器不一致）"
# 清没清掉按进程号（BgRule.ended），不按包名还在不在（粘性服务一两秒就被拉起）
need $S/Cleaner.java 'BgRule\.ended\(before\.get\(p\), alive\(before\.get\(p\)\)\)\) stopped\+\+' 'cleanSync 按进程号数'
need $S/Cleaner.java 'return BgRule\.ended\(before, alive\(before\)\);' 'closeSync 按进程号数'
need $S/SwitcherActivity.java 'pidsBefore\.put\(pkg, Cleaner\.pids\(this, pkg\)\)' '全部关闭在拿掉任务前记进程号'
need $S/SwitcherActivity.java 'Cleaner\.closeSync\(app, p, b\)' '全部关闭按拿掉任务前的进程号数'
# 回调带上“没停掉几个”，不再把“都在用”说成“没有可以清理的”
need $S/Cleaner.java 'void done\(int stopped, int left, long freedMb\)' 'Done 带 left'
need $S/Panel.java 'BgRule\.cleanMsg\(stopped, left, freedMb\)' '面板清后台的提示用 BgRule.cleanMsg'

# ---- 3. 可用内存：两种面板 + 切换器同一句
need $S/Cleaner.java 'static String memLine\(\) \{ return BgRule\.memLine' 'Cleaner.memLine'
need $S/SwitcherActivity.java 'return Cleaner\.memLine\(\)' '切换器用同一句'
for f in Panel BlocksPanel; do
    need $S/$f.java 'private void paintMem\(\) \{ String m = Cleaner\.memLine\(\);' "$f 有可用内存一行"
    sed -n '/private void open() {/,/^    }/p' $S/$f.java | grep -q 'paintMem();' || F "$f: 打开面板时要更新可用内存"
done

[ $fail = 0 ] && echo "bgclean-rule: ok"
exit $fail
