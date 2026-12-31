#!/bin/sh
# #765 手势“开关前光”：三条线，关时记下亮度和暖光、再触发恢复原值；关灯要经宿主命令（KPW3 这类 0 档还亮的机型靠它写背光）；设置里能选到。
cd "$(dirname "$0")/.." || exit 2
T=$(mktemp -d) || exit 2; trap 'rm -rf "$T"' EXIT
F() { echo "FAIL: $*"; exit 1; }
H=android/packages/VeraHome/src/com/veradroid/home/HomeActivity.java
grep -q '"screenshot", "frontlight" };' $H && grep -q '"截图", "开关前光" };' $H || F "not in the chooser"
n1=$(sed -n 's/.*String\[\] ACT_L = {\(.*\)};.*/\1/p' $H | tr ',' '\n' | wc -l); n2=$(sed -n 's/.*String\[\] ACT_V = {\(.*\)};.*/\1/p' $H | tr ',' '\n' | wc -l)
[ "$n1" = "$n2" ] || F "labels $n1, values $n2"
for g in en ja; do grep -q "^开关前光	." android/packages/VeraHome/assets/i18n/$g.txt || F "$g translation"; done
for l in pw6 k49 legacy; do
    A=host/$l/boot/action.sh; sh -n $A || F "$l syntax"
    W=$T/$l; mkdir -p $W/p; echo 24 > $W/p/flMaxIntensity; echo 0 > $W/p/flAuto
    ( fp_model() { return 1; }; send() { echo "$1" >> $W/sent; }
      lipc_get() { cat $W/p/$2 2>/dev/null; }
      lipc_set() { echo "$4" > $W/p/$3; }
      eval "$(sed -n '/^frontlight() {/,/^}/p' $A | sed 's/lipc-get-prop/lipc_get/g; s/lipc-set-prop/lipc_set/g')"
      st() { echo "$(cat $W/p/flIntensity)/$(cat $W/p/currentAmberLevel 2>/dev/null)"; }
      echo 9 > $W/p/flIntensity; echo 5 > $W/p/currentAmberLevel; echo 1 > $W/p/flAuto
      frontlight frontlight; [ "$(st)" = 0/0 ] && [ "$want" = off ] || F "$l off: $(st) $want"
      [ "$(tail -1 $W/sent)" = "light 0" ] || F "$l: off not sent to the host"; [ "$(cat $W/p/flAuto)" = 0 ] || F "$l auto still on"
      frontlight frontlight; [ "$(st)" = 9/5 ] && [ "$want" = on ] || F "$l back on: $(st)"
      frontlight lighton; [ "$(st)" = 9/5 ] || F "$l lighton changed a lit screen"
      echo 0 > $W/p/currentAmberLevel; frontlight lightoff; frontlight lightoff; frontlight frontlight; [ "$(st)" = 9/0 ] || F "$l no warmth: $(st)"
      rm -f $W/fl.saved $W/fl.saved_w; echo 0 > $W/p/flIntensity; frontlight frontlight; [ "$(st)" = 12/0 ] || F "$l default: $(st)"
      HAS_WARMTH=0; rm $W/p/currentAmberLevel; frontlight frontlight; frontlight frontlight; [ "$(st)" = 12/ ] || F "$l without warmth: $(st)"
    ) || exit 1
done
echo "gesture-light: ok"
