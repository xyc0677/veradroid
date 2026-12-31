#!/bin/sh
# #562 关掉手势后在全屏应用里退不出去：关手势时没有别的出路就自动开导航球；手势关着时不让关导航球。
# #556 弹层关闭后的闪刷可以关：设置页有开关，宿主接受、发布并立即下发 KFB_DARKFLASH
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
H=android/packages/VeraHome/src/com/veradroid/home/HomeActivity.java
grep -q 'else if ("KFB_GESTURES".equals(key) && !on) exitGuard();' $H && ok "turning gestures off calls the exit guard" || bad "exit guard not called"
sed -n '/private void exitGuard() {/,/^    }/p' $H | grep -q 'prefs.getInt("navmode", 0) != 0 || NavBallService.on(this)' && ok "guard skips when bottom keys or the ball already exist" || bad "guard condition"
sed -n '/private void exitGuard() {/,/^    }/p' $H | grep -q 'putBoolean(NavBallService.KEY_ON, true)' && ok "guard turns the floating ball on" || bad "guard does not enable the ball"
[ "$(grep -c 'prefs.getInt("navmode", 0) == 0 && gesturesOff()' $H)" = 2 ] && ok "ball cannot be turned off while gestures are off and there are no keys (both UI styles)" || bad "ball can still be turned off"
n1=$(grep -n 'if (prefs.getInt("navmode", 0) == 0 && !NavBallService.on(this) && gesturesOff()) {' $H | head -1 | cut -d: -f1); n2=$(grep -n '^        NavBallService.apply(this);' $H | tail -1 | cut -d: -f1)
[ -n "$n1" ] && [ -n "$n2" ] && [ "$n1" -lt "$n2" ] && ok "users who turned gestures off before the update get the ball at desktop start" || bad "no start-up guard"
grep -q 'HostLink.kv(HostLink.KFB + "settings").get("KFB_GESTURES")' $H && ok "gesture state read from the host settings" || bad "gesturesOff source"
grep -q '"KFB_DARKFLASH", ONOFF_L, ONOFF_V, "1"' $H && ok "settings page: flash-after-popup switch, default on" || bad "no KFB_DARKFLASH switch"
for h in pw6 k49 legacy; do
    S=host/$h/boot/lib/settings.sh
    grep -q '^    KFB_DARKFLASH=1 ' $S && ok "$h: default on" || bad "$h: default"
    [ "$(grep -c 'for k in KFB_CONTRAST .* KFB_CLEAN KFB_DARKFLASH ' $S)" -ge 2 ] && ok "$h: published and accepted" || bad "$h: key lists"
    grep -q 'KFB_DARKFLASH=0|KFB_DARKFLASH=1|KFB_DARKFLASH=default) ;; KFB_DARKFLASH=\*) continue ;;' $S && ok "$h: only 0 / 1 / default accepted" || bad "$h: whitelist"
    n1=$(grep -n '^    epd_send SET \$KFB_CONTRAST' $S | head -1 | cut -d: -f1); n2=$(grep -n 'epd_send DARKFLASH ${KFB_DARKFLASH:-1}   #' $S | head -1 | cut -d: -f1)
    [ -n "$n1" ] && [ -n "$n2" ] && [ "$n2" = $((n1 + 1)) ] && ok "$h: sent to the display bridge right after the settings change" || bad "$h: not sent on change"
    strings host/$h/bin/veradroid-epd 2>/dev/null | grep -q DARKFLASH && ok "$h: display bridge knows DARKFLASH" || bad "$h: binary lacks DARKFLASH"
done
for f in en ja; do grep -q '^弹层关闭后闪刷	' android/packages/VeraHome/assets/i18n/$f.txt && ok "$f: new strings translated" || bad "$f: missing translation"; done
[ $fail = 0 ] && echo "exit-guard-test: PASS" || { echo "exit-guard-test: FAIL"; exit 1; }
