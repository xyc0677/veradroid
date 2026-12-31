#!/bin/sh
# 首页“电量”卡片（R65 / #468，Oasis 1 皮套电量）：
#  1. BatteryEstimate（纯 Java）的 JVM 测试：battery.log 估续航、数据不够不给数、重画节流（≥1% / 皮套 / 充电 / 10 分钟）；
#  2. 宿主三条线 status_cover_lines：有 soda_fg 写 cover=，没有 / present=0 / 读数不对不写；status_batt_write 把它写进 ctl/batt；
#  3. 静态检查：卡片登记了但不在默认首页、走分钟 tick 原地改字、i18n 中英日都有。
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
    "$JAVAC" -encoding UTF-8 -nowarn -d $T/out $J/BatteryEstimate.java $H/tests-jvm/com/veradroid/home/BatteryEstimateTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.BatteryEstimateTest | grep -v '^ok ' || true
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.BatteryEstimateTest >/dev/null || F "BatteryEstimateTest"
else echo "battery-card: no JDK, JVM part skipped"; fi
grep -q 'import android\.' $J/BatteryEstimate.java && F "BatteryEstimate must stay plain Java"

for h in pw6 k49 legacy; do
    s=host/$h/boot/lib/status.sh
    sh -n $s || F "syntax $s"
    sed -n '/^status_cover_lines() {/,/^}/p;/^status_batt_write() {/,/^}/p' $s > $T/fn.sh
    [ -s $T/fn.sh ] || { F "$h: status_cover_lines / status_batt_write missing"; continue; }
    rm -rf $T/ps $T/x; mkdir -p $T/ps/soda_fg $T/ps/max $T/x/ctl
    run() { ( BAT_PS_DIR=$T/ps X=$T/x; . $T/fn.sh; status_batt_write 94 0 ); cat $T/x/ctl/batt 2>/dev/null | tr '\n' ' '; }
    echo 51 > $T/ps/soda_fg/capacity
    [ "$(run)" = "battery=94 charging=0 cover=51 " ] || F "$h: cover not written: $(run)"
    echo 0 > $T/ps/soda_fg/present
    [ "$(run)" = "battery=94 charging=0 " ] || F "$h: present=0 must not write cover: $(run)"
    rm -f $T/ps/soda_fg/present; echo 250 > $T/ps/soda_fg/capacity
    [ "$(run)" = "battery=94 charging=0 " ] || F "$h: bogus capacity must not write cover: $(run)"
    rm -rf $T/ps/soda_fg
    [ "$(run)" = "battery=94 charging=0 " ] || F "$h: no soda_fg must not write cover: $(run)"
done

grep -q '"vocab", "battery", "weread" };' $J/BlocksCards.java && grep -q '"Words", "Battery", "WeRead" };' $J/BlocksCards.java || F "BlocksCards.IDS: no battery card"
grep -q 'static final String DEFAULT = "masthead,continue,recent,today";' $J/BlocksCards.java || F "battery card must not be on the default home"
grep -q 'if (BatteryCard.ID.equals(id)) return batteryCard();' $J/BlocksHome.java || F "BlocksHome.card0: no battery card"
grep -q 'for (BatteryCard b : batts) if (b.isAttachedToWindow()) b.refresh(false);' $J/BlocksHome.java || F "tickClock must refresh battery cards in place"
grep -q 'if (BatteryCard.ID.equals(id)) return "bat";' $J/BlocksHome.java || F "battery card data sig must be constant (no whole-card rebuild)"
grep -q 'BatteryEstimate.due(lastAt' $J/BatteryCard.java || F "BatteryCard must throttle redraws"
grep -q 'HostLink.CTL + "batt"' $J/BatteryCard.java && grep -q '"cover"' $J/BatteryCard.java || F "BatteryCard must read cover= from ctl/batt"
for s in '电量（Oasis 1 带皮套时也显示皮套电量）' '主机' '皮套' '电量' '耗电统计' '正在充电' '预计还能用不到 1 小时' '预计还能用约 {0} 小时' '预计还能用约 {0} 天'; do
    for l in en ja; do grep -qF "$s	" $H/assets/i18n/$l.txt || F "$l.txt: no entry for $s"; done
done
[ $fail = 0 ] && echo "battery-card-test: all passed"
exit $fail
