#!/bin/sh
# 点屏翻页区（r33，反馈 #414–416；R55 #442 加了 TAPZONE=100 全屏）宿主侧：三条线的“应用优化”认 TAPZONE / TAPZONE_SWAP / TAPZONE_KEY（appprof.sh 白名单 + 页面选项），
# 存进 settings.apps 后 gestures_write 把开了的应用写成 veradroid-input 的 G_TZ25_APPS / G_TZ33_APPS / G_TZ_SWAP_APPS / G_TZ_VOL_APPS；
# 没有应用开时四行都是 none（veradroid-input 什么都不做）；这些键不进 settings.app（不让显示桥重画）。
# 触摸本身的行为在 tests/vinput/run.py tapzone_cases（Linux）；VeraHome 侧的标记文件见下面的静态检查。
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
for k in G_TZ25_APPS G_TZ33_APPS G_TZFULL_APPS G_TZ_SWAP_APPS G_TZ_VOL_APPS G_TZ_MS; do grep -q "\"$k\"" input/vinput.c || fail "vinput.c does not read $k"; done
for h in pw6 k49 legacy; do
    A=host/$h/boot/lib/appprof.sh S=host/$h/boot/lib/settings.sh
    sh -n $A && sh -n $S || fail "syntax $h"
    # Kindle 的 BusyBox 1.28 awk 把“变量 空格 (”当成函数调用（整段 awk 报错、什么都不输出）：名单拼接不能写成 a = a (...)
    sed -n '/^gestures_write() {/,/^}/p' $S | grep -E 'TAPZONE' | grep -qE '[a-z] = [a-z] [(]' && fail "$h: gestures_write awk uses 'x = x (' (BusyBox awk: Call to undefined function)"
    rm -rf $T/a; mkdir -p $T/a/vd/boot $T/a/sys $T/a/w/kfb
    : > $T/a/vd/boot/appprofiles.conf
    printf '%s\n' 'com.plain KFB_FLASH=3' > $T/a/sys/settings.apps
    fn=$(sed -n '/^gestures_write() {/,/^}/p' $S)
    out=$(VD=$T/a/vd SYS=$T/a/sys W=$T/a/w X=$T/a/w/kfb R=$T/a/r sh -c '
        t() { :; }; settings_load() { :; }; alive() { return 1; }; rot_deg() { echo 0; }; _gw_boost_khz() { echo 0; }
        . '$A'
        eval "$1"
        appprof_publish; appprof_oec_publish 2>/dev/null; appprof_topgap_publish; appknobs_join
        echo "KNOBS $(cut -d"|" -f1 $X/appknobs | tr "\n" ",")"
        grep "^TAPZONE|" $X/appknobs
        gestures_write; echo "OFF $(grep "^G_TZ" $W/gestures | tr "\n" " ")"
        appprof_set "com.a.reader|TAPZONE=33;TAPZONE_KEY=1"
        appprof_set "com.b.reader|TAPZONE=25;TAPZONE_SWAP=1;KFB_FLASH=6"
        appprof_set "com.c.reader|TAPZONE=33;TAPZONE_SWAP=1;TAPZONE_KEY=0"
        appprof_set "com.d.reader|TAPZONE=100;TAPZONE_SWAP=1"
        appprof_set "com.veradroid.home|TAPZONE=100;PKTAP=1"
        appprof_set "com.veradroid.home.reader|TAPZONE=33"
        appprof_set "com.bad|TAPZONE=50;TAPZONE_SWAP=7"
        echo "APPS $(tr "\n" "|" < $SYS/settings.apps)"
        gestures_write; echo "ON $(grep "^G_TZ" $W/gestures | tr "\n" " ")"
        appprof_fg com.b.reader >/dev/null 2>&1; echo "APP $(tr "\n" ";" < $SYS/settings.app 2>/dev/null)"' sh "$fn")
    case "$out" in *"KNOBS "*PKTAP,TAPZONE,TAPZONE_SWAP,TAPZONE_KEY,*) ;; *) fail "$h: knobs: $out" ;; esac
    printf '%s\n' "$out" | grep -qxF 'TAPZONE|点屏幕两侧翻页（短按左 / 右侧 = 上 / 下一页，中间照常）|关=0,左右各 25%=25,左右各 33%=33,全屏下一页（左边 15% 上一页）=100' || fail "$h: TAPZONE knob line: $out"
    printf '%s\n' "$out" | grep -qxF 'OFF G_TZ25_APPS=none G_TZ33_APPS=none G_TZFULL_APPS=none G_TZ_SWAP_APPS=none G_TZ_VOL_APPS=none ' || fail "$h: default not all none: $out"
    printf '%s\n' "$out" | grep -qxF 'ON G_TZ25_APPS=com.b.reader G_TZ33_APPS=com.a.reader,com.c.reader G_TZFULL_APPS=com.d.reader G_TZ_SWAP_APPS=com.b.reader,com.c.reader,com.d.reader G_TZ_VOL_APPS=com.a.reader ' || fail "$h: lists: $out"
    case "$out" in *"com.bad TAPZONE"*|*"com.bad -|"*"TAPZONE_SWAP=7"*) fail "$h: bad values stored: $out" ;; esac
    case "$out" in *"APP "*TAPZONE*) fail "$h: TAPZONE went into settings.app: $out" ;; esac
    printf '%s\n' "$out" | grep -q '^APP .*KFB_FLASH=6' || fail "$h: appprof_fg did not write the display keys: $out"
    # S19（#440）：诊断包带上 veradroid-input 的点按记录
    grep -q 'cp $W/input-taps.txt $d/input-taps.txt' host/$h/boot/lib/watchdog.sh || fail "$h: diag_save does not copy input-taps.txt"
    grep -q '^STALE_KEEP=.* input-taps.txt ' host/$h/boot/lib/container.sh || fail "$h: STALE_KEEP: input-taps.txt (left after a clean stop)"
done
grep -q 'input-taps.txt' input/vinput.c || fail "vinput: tap log file name"
# VeraHome：页面把这三个放进“常用 / 排版与交互”；下拉面板和锁屏密码盖在应用上时放标记（veradroid-input 认 <fg 所在目录>/home/tzoff）
H=android/packages/VeraHome/src/com/veradroid/home
grep -q '"TAPZONE".equals(k.key)' $H/AppDisplayActivity.java && grep -q 'k.key.startsWith("TAPZONE")' $H/AppDisplayActivity.java || fail "AppDisplayActivity: TAPZONE knobs not placed"
grep -q 'home/tzoff' $H/TapZones.java || fail "TapZones: marker path"
grep -q 'home/tzoff' input/vinput.c || fail "vinput: marker path"
grep -q 'TapZones.cover("panel", true)' $H/Panel.java && grep -q 'TapZones.cover("panel", false)' $H/Panel.java || fail "Panel does not set / clear the marker"
grep -q 'TapZones.cover("lock", true)' $H/LockScreen.java && grep -q 'TapZones.cover("lock", false)' $H/LockScreen.java || fail "LockScreen does not set / clear the marker"
for l in en ja; do
    for s in '点屏幕两侧翻页（短按左 / 右侧 = 上 / 下一页，中间照常）' '全屏下一页（左边 15% 上一页）' '全屏点按下一页（左边 15% 上一页）' '点屏翻页左右对调' '点屏翻页发的键（不翻页时换成音量键）' '左右各 25%' '左右各 33%' '音量键' '翻页动画方向' '跟随点击' '一律向下' '一律向上'; do
        grep -q "^$s	" android/packages/VeraHome/assets/i18n/$l.txt || fail "$l.txt: no $s"
    done
done
# R67 / #470：TapZoneRules 必须是纯 Java，并跑通 JVM 单元测试
grep -q '^import android\.' $H/TapZoneRules.java && fail "TapZoneRules must stay plain Java"
grep -q 'TapZoneRules.nonReaderActivity' $H/HostService.java || fail "HostService must pause tapzone on non-reader activities"
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    mkdir -p $T/jvm
    "$JAVAC" -encoding UTF-8 -nowarn -d $T/jvm $H/TapZoneRules.java android/packages/VeraHome/tests-jvm/com/veradroid/home/TapZoneRulesTest.java || fail "javac TapZoneRulesTest"
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/jvm com.veradroid.home.TapZoneRulesTest >/dev/null || fail "TapZoneRulesTest"
fi
echo "tapzone-host: ok"
