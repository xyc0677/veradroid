#!/bin/sh
# 横屏方向锁（#310 / #542）：选了横屏，“只竖屏”的应用不能把画面转回去
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
D=android/packages/VeraHome; J=$D/src/com/veradroid/home/RotLockService.java
[ -f $J ] || { echo "FAIL no RotLockService.java"; exit 1; }
grep -q '<service android:name=".RotLockService" android:exported="false" />' $D/AndroidManifest.xml && ok "service registered" || bad "service not in the manifest"
grep -q 'SCREEN_ORIENTATION_NOSENSOR' $J && ok "asks for the screen's own orientation" || bad "no NOSENSOR"
grep -q 's.equals("90") || s.equals("270")' $J && ok "only when rotated 90 / 270" || bad "not limited to 90 / 270"
grep -q 'FLAG_NOT_TOUCHABLE' $J && grep -q 'FLAG_NOT_FOCUSABLE' $J && grep -q 'lp.x = -8' $J && ok "takes no touches, no focus, sits off screen" || bad "window flags / position"
grep -q 'RotLockService.sync(this)' $D/src/com/veradroid/home/HostService.java && ok "applied when the host service starts" || bad "not applied at start"
[ $fail = 0 ] && echo "rotlock-test: PASS" || { echo "rotlock-test: FAIL"; exit 1; }
