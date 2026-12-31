#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# 设置项“改了不起作用”审查（fix/setaudit1）：
#   1. 锁屏时关 Wi-Fi（SLEEP_WIFI_OFF）：桌面写 settings.new，三条线的 settings_apply 键表都没有它，被丢掉；
#      sleep.sh 的 sleep_wifi_eff 只读 settings.conf，所以开关永远停在默认值。现在收 0 / 1 / default，并马上改 ctl/status 的 sleepwifioff。
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT

for h in pw6 k49 legacy; do
    s=host/$h/boot/lib/settings.sh
    sh -n $s || fail "syntax: $s"
    sed -n '/^settings_apply()/,/^}/p' $s | grep -qE '^ *for k in .* SLEEP_WIFI_OFF( |;)' || fail "$h: settings_apply does not accept SLEEP_WIFI_OFF"
    grep -q 'SLEEP_WIFI_OFF=0|SLEEP_WIFI_OFF=1|SLEEP_WIFI_OFF=default) ;; SLEEP_WIFI_OFF=\*) continue ;;' $s || fail "$h: SLEEP_WIFI_OFF values not validated"

    rm -rf "$T/s"; mkdir -p "$T/s/w" "$T/s/x/ctl" "$T/s/x/home" "$T/s/sys"
    echo "$h" > "$T/s/sys/model"; [ "$h" = legacy ] && echo pw4 > "$T/s/sys/model"
    printf 'KFB_INVERT=0\n' > "$T/s/sys/settings.conf"
    printf 'wifi=1\nsleepwifioff=1\n' > "$T/s/x/ctl/status"
    W="$T/s/w" X="$T/s/x" SYS="$T/s/sys" VD="$T/s" sh -c '
        t() { :; }; lowmem_ram() { return 1; }; lowmem() { return 1; }; kindle_ui_mode() { echo keep; }; rot_deg() { echo 0; }
        epd_send() { :; }; rotate_apply() { :; }; alive() { return 1; }
        . host/'"$h"'/boot/lib/settings.sh 2>/dev/null
        . host/'"$h"'/boot/lib/sleep.sh 2>/dev/null
        status_patch() { sed "s/^$1=.*/$1=$2/" "$X/ctl/status" > "$X/ctl/status.t" && mv -f "$X/ctl/status.t" "$X/ctl/status"; }
        type sleep_wifi_eff >/dev/null 2>&1 || exit 10
        printf "SLEEP_WIFI_OFF=0\n" > "$X/ctl/settings.new"
        settings_apply >/dev/null 2>&1
        grep -qx "SLEEP_WIFI_OFF=0" "$SYS/settings.conf" || exit 11
        grep -qx "KFB_INVERT=0" "$SYS/settings.conf" || exit 12
        [ "$(sleep_wifi_eff)" = 0 ] || exit 13
        grep -qx "sleepwifioff=0" "$X/ctl/status" || exit 14
        printf "SLEEP_WIFI_OFF=yes\n" > "$X/ctl/settings.new"
        settings_apply >/dev/null 2>&1
        grep -qx "SLEEP_WIFI_OFF=0" "$SYS/settings.conf" || exit 15
        printf "SLEEP_WIFI_OFF=1\n" > "$X/home/settings.new"
        settings_apply >/dev/null 2>&1
        grep -qx "SLEEP_WIFI_OFF=1" "$SYS/settings.conf" || exit 16
        [ "$(sleep_wifi_eff)" = 1 ] || exit 17
        grep -qx "sleepwifioff=1" "$X/ctl/status" || exit 18
        printf "SLEEP_WIFI_OFF=default\n" > "$X/ctl/settings.new"
        settings_apply >/dev/null 2>&1
        ! grep -q "^SLEEP_WIFI_OFF=" "$SYS/settings.conf" || exit 19
    ' || fail "$h: SLEEP_WIFI_OFF functional test exited $?"
done

# 2. 手写笔极速墨迹（KFB_STYLUS_INK）只有 pw6 线实现：k49 的 Scribe 报 STYLUS_HW=1，但 k49 不收也不发布这个键。
#    桌面只在宿主发布了 KFB_STYLUS_INK 时显示这个开关（以前 k49 上照样显示，点了没用）。
B=android/packages/VeraHome/src/com/veradroid/home/BlocksSettings.java
grep -q "if (cfg.containsKey(\"KFB_STYLUS_INK\"))" $B || fail "BlocksSettings: stylus ink toggle not gated on the host publishing KFB_STYLUS_INK"
sed -n '/^settings_publish()/,/^}/p' host/pw6/boot/lib/settings.sh | grep -q ' KFB_STYLUS_INK ' || fail "pw6 no longer publishes KFB_STYLUS_INK (the toggle would vanish)"
for h in k49 legacy; do
    if sed -n '/^settings_publish()/,/^}/p' host/$h/boot/lib/settings.sh | grep -q KFB_STYLUS_INK; then
        grep -q -- '--stylus-ink' host/$h/boot/lib/container.sh || fail "$h publishes KFB_STYLUS_INK but the display bridge has no stylus ink"
    fi
done

# 3. 自动休眠（cmd sleeptime）：设完马上改 ctl/status 的 sleep=（面板 / 设置页按它显示档位，以前要等看门狗下一轮）
for h in pw6 k49 legacy; do
    c=host/$h/boot/lib/cmd.sh
    sh -n $c || fail "syntax: $c"
    grep -q 'screenSaverTimeout "\$a" && status_patch sleep "\$a" ;;' $c || fail "$h: sleeptime does not update status sleep="
done

echo "settings-audit-test: ok"
