#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# #413 老机型刷新兼容模式：设置键 EPD_IMX_WAITLOCK=0/1（默认 0）。开着时显示桥带 VD_EPD_IMX_WAITLOCK=1 启动（等待线程回到旧做法），
# 关着时环境里一定没有这个变量（epd.c 只看 getenv 有没有，值是 0 也算开）。桌面改了以后宿主当场重启显示桥。
# 桌面只在 i.MX 屏（ctl/status 的 imxepd=1，按 /proc/fb 的 mxc_epdc）显示这个开关。display/epd.c 不改。
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT

grep -q 'getenv("VD_EPD_IMX_WAITLOCK")' display/epd.c || fail "epd.c no longer reads VD_EPD_IMX_WAITLOCK (the setting would do nothing)"
for h in pw6 k49 legacy; do
    s=host/$h/boot/lib/settings.sh c=host/$h/boot/lib/container.sh st=host/$h/boot/lib/status.sh
    for f in $s $c $st; do sh -n $f || fail "syntax: $f"; done
    sed -n '/^settings_defaults()/,/^}/p' $s | grep -q '^ *EPD_IMX_WAITLOCK=0 ' || fail "$h: no EPD_IMX_WAITLOCK=0 default"
    sed -n '/^settings_publish()/,/^}/p' $s | grep -q ' EPD_IMX_WAITLOCK ' || fail "$h: EPD_IMX_WAITLOCK not published (the toggle could not show its state)"
    sed -n '/^settings_apply()/,/^}/p' $s | grep -qE '^ *for k in .* EPD_IMX_WAITLOCK ' || fail "$h: settings_apply does not accept EPD_IMX_WAITLOCK"
    grep -q 'EPD_IMX_WAITLOCK=0|EPD_IMX_WAITLOCK=1|EPD_IMX_WAITLOCK=default) ;; EPD_IMX_WAITLOCK=\*) continue ;;' $s || fail "$h: EPD_IMX_WAITLOCK values not validated"
    grep -q 'mxc\*|\*epdc\*) echo "imxepd=1"' $st || fail "$h: status does not publish imxepd"

    # display_start: 变量只在 1 时出现在显示桥的环境里
    sed -n '/^display_start() {/,/^}/p' $c > "$T/ds.sh"
    mkdir -p "$T/vd/bin" "$T/w" "$T/x"
    printf '#!/bin/sh\nenv | grep "^VD_EPD_IMX_WAITLOCK=" > "%s/env.out"\n' "$T" > "$T/vd/bin/veradroid-epd"; chmod +x "$T/vd/bin/veradroid-epd"
    for v in 1 0 ""; do
        rm -f "$T/env.out"
        VD_EPD_IMX_WAITLOCK=stale VD="$T/vd" W="$T/w" X="$T/x" EPD_IMX_WAITLOCK=$v sh -c '
            t() { :; }; rot_deg() { echo 0; }; rot_args() { :; }; y8_enabled() { return 1; }; usleep() { :; }; renice() { :; }
            . "$1"; display_start; wait' sh "$T/ds.sh" >/dev/null 2>&1
        sleep 0.2 2>/dev/null || sleep 1
        [ -f "$T/env.out" ] || fail "$h: fake bridge did not run (EPD_IMX_WAITLOCK=$v)"
        if [ "$v" = 1 ]; then grep -qx 'VD_EPD_IMX_WAITLOCK=1' "$T/env.out" || fail "$h: EPD_IMX_WAITLOCK=1 but bridge env: $(cat "$T/env.out")"
        else [ -s "$T/env.out" ] && fail "$h: EPD_IMX_WAITLOCK='$v' but bridge still sees $(cat "$T/env.out")"; fi
    done

    # settings_apply：存进 settings.conf、改了值才重启显示桥（REDRAW），值不对不收
    rm -rf "$T/s"; mkdir -p "$T/s/w" "$T/s/x/ctl" "$T/s/x/home" "$T/s/sys"
    echo "$h" > "$T/s/sys/model"; [ "$h" = legacy ] && echo pw4 > "$T/s/sys/model"
    printf 'KFB_INVERT=0\n' > "$T/s/sys/settings.conf"
    W="$T/s/w" X="$T/s/x" SYS="$T/s/sys" VD="$T/s" sh -c '
        t() { :; }; lowmem_ram() { return 1; }; lowmem() { return 1; }; kindle_ui_mode() { echo keep; }; rot_deg() { echo 0; }
        rotate_apply() { :; }; alive() { case "$1" in */epd.pid) return 0 ;; esac; return 1; }
        epd_send() { echo "send $*" >> "$W/calls"; }
        display_stop() { echo stop >> "$W/calls"; }; display_start() { echo "start wl=$EPD_IMX_WAITLOCK" >> "$W/calls"; }
        . host/'"$h"'/boot/lib/settings.sh 2>/dev/null
        printf "EPD_IMX_WAITLOCK=1\n" > "$X/ctl/settings.new"; settings_apply >/dev/null 2>&1
        grep -qx "EPD_IMX_WAITLOCK=1" "$SYS/settings.conf" || exit 11
        grep -qx "EPD_IMX_WAITLOCK=1" "$X/settings" || exit 12
        grep -qx "stop" "$W/calls" && grep -qx "start wl=1" "$W/calls" && grep -qx "send REDRAW" "$W/calls" || exit 13
        [ "$(grep -n "^start" "$W/calls" | head -1 | cut -d: -f1)" -lt "$(grep -n "^send SET " "$W/calls" | head -1 | cut -d: -f1)" ] || exit 14
        rm -f "$W/calls"
        printf "EPD_IMX_WAITLOCK=1\n" > "$X/ctl/settings.new"; settings_apply >/dev/null 2>&1
        grep -q "^st" "$W/calls" && exit 15
        printf "EPD_IMX_WAITLOCK=yes\n" > "$X/ctl/settings.new"; settings_apply >/dev/null 2>&1
        grep -qx "EPD_IMX_WAITLOCK=1" "$SYS/settings.conf" || exit 16
        rm -f "$W/calls"
        printf "EPD_IMX_WAITLOCK=default\n" > "$X/ctl/settings.new"; settings_apply >/dev/null 2>&1
        grep -q "^EPD_IMX_WAITLOCK=" "$SYS/settings.conf" && exit 17
        grep -qx "start wl=0" "$W/calls" || exit 18
        grep -qx "KFB_INVERT=0" "$SYS/settings.conf" || exit 19
        exit 0
    ' || fail "$h: settings_apply functional test exited $?"
done

H=android/packages/VeraHome/src/com/veradroid/home/HomeActivity.java
grep -q 'if ("1".equals(HostLink.status(this).get("imxepd"))) {' $H || fail "HomeActivity: compat toggle not gated on imxepd=1"
grep -q '"EPD_IMX_WAITLOCK", ONOFF_L, ONOFF_V, "0");' $H || fail "HomeActivity: no EPD_IMX_WAITLOCK toggle (default off)"
echo "epd-imx-waitlock-test: ok"
