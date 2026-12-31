#!/bin/sh
# #730：选“后台挂起”挂不起来时，宿主一直发布原因（RETURN_FREEZE_NO），桌面当场问要不要一起改；本次启动已停掉框架的，改了设置也不冻结
cd "$(dirname "$0")/.." || exit 1
fail=0; is() { if [ "$2" = "$3" ]; then echo "ok: $1"; else echo "FAIL: $1: [$2] != [$3]"; fail=1; fi; }
for A in pw6 k49 legacy; do
T=$(mktemp -d) || exit 1; W=$T/w; VD=$T/vd; mkdir -p "$W/fw" "$VD"
{ echo 'ld() {'; sed -n '/^    RETURN_MODE_WHY=; RETURN_FREEZE_NO=$/,/^}/p' host/$A/boot/lib/settings.sh | sed 's#\[ ! -e /proc/self/ns/pid \] || \[ ! -e /proc/self/ns/net \] || \[ ! -c /dev/net/tun \]#false#'; } > "$T/f.sh"
. "$T/f.sh"; fis() { [ "$(cat "$1" 2>/dev/null)" = "$2" ]; }; kindle_ui_mode() { echo "$KU"; }; hostns() { [ "$HN" = 1 ]; }
r() { KU=$1; HN=$2; RETURN_MODE=$3; [ -n "$4" ] && echo "$4" > "$W/fw/mode" || rm -f "$W/fw/mode"; ld; echo "$RETURN_MODE/$RETURN_FREEZE_NO/$RETURN_MODE_WHY"; }
is "$A 停掉界面、选着完全退出：原因照样发布" "$(r stop 0 off stop)" "off/kindleui/"
is "$A 停掉界面、选了挂起：强制退出" "$(r stop 0 freeze stop)" "off/kindleui/kindleui"
is "$A 改成冻结但这次是停着启动的：下次才算" "$(r freeze 0 freeze stop)" "off/restart/restart"
is "$A 冻结方式：能挂起" "$(r freeze 0 freeze freeze)" "freeze//"
is "$A 还没停框架（刚启动）：能挂起" "$(r freeze 0 freeze '')" "freeze//"
is "$A 内核不支持" "$(r freeze 1 freeze freeze)" "off/hostns/hostns"
is "$A 内核不支持、选着退出" "$(r stop 1 off stop)" "off/hostns/"
is "$A 发布给桌面" "$(grep -c 'echo "RETURN_FREEZE_NO=' host/$A/boot/lib/settings.sh)" 1
unset -f ld fis kindle_ui_mode hostns; rm -rf "$T"
done
H=android/packages/VeraHome/src/com/veradroid/home
is "两种设置页都接上" "$(grep -c 'returnBlocked(' $H/BlocksSettings.java)/$(grep -c '&& returnBlocked(new Runnable' $H/HomeActivity.java)" 2/2
is "被挡下来：两种样式都退回“完全退出”（走查第 12 轮）" "$(grep -c 'sp\[0\].show(offAt(values))' $H/HomeActivity.java)/$(grep -c 'at\[0\] = offAt(values); b.setText' $H/HomeActivity.java)" 1/1
is "原因单独一行，不拼进会被截断的说明" "$(grep -c 'noteText(returnNote, rwhy)' $H/HomeActivity.java)/$(grep -c 'rwhy : ""' $H/HomeActivity.java)" 1/0
is "不支持的机型：两种设置页都直接写明，不等选了才说" "$(grep -c 'returnWhyShown(cfg)' $H/BlocksSettings.java)/$(grep -c 'returnWhyShown(host)' $H/HomeActivity.java)" 1/1
exit $fail
