#!/bin/sh
# 开机直进的两个新 upstart 任务（分支 mech/lowmem）：
#   veradroid-nogui.conf  实验开关（state/direct-boot.nogui）：开机直进时 lab126_gui（Kindle 界面整棵树）不启动
#   veradroid-nofw.conf   开机直进期间框架（cvm）一直不起（老的 20 秒看守在慢开机时漏掉，框架和 vdkaf 抢 com.lab126.kaf，
#                         KV 5.13 模拟器上 lab126_gui_monitor 三次后重启 Kindle）
#  1. 把任务的 script 段抽出来，路径换到临时目录，用假的 initctl / lipc-* 跑：
#     没开 / 没决定 / 不是这次直进 → 不动；开了 → stop -n lab126_gui、消耗 nogui.arm、给 powerd 清开机画面；
#     第二次（回 Kindle 时 start lab126_gui）放行；后备看守：VeraDroid 没在跑 → start lab126_gui；开机完成 → 不管
#  2. nofw：direct-boot.active + vdkaf 在 → stop -n framework 并清开机画面；vdkaf 不在（keep / stopfail）→ 放行
#  3. veradroid-boot.conf：每条退出路径写 direct-boot.decided；只在有 direct-boot.nogui 时写 nogui.arm；先把 vfat remount exec 再起 vdkaf
#  4. enable / disable 装 / 删三个任务；framework.sh 回 Kindle 时 nogui 起 lab126_gui 不单起框架；cmd / status；三条线一致
cd "$(dirname "$0")/.." || exit 2
fail=0
bad() { echo "FAIL $*"; fail=1; }
SH=${SH:-sh}
T=${TMPDIR:-/tmp}/vd-nogui.$$; rm -rf "$T"; mkdir -p "$T/bin"
trap 'rm -rf "$T"' EXIT

# 假工具：都把调用记到 $T/calls
for c in initctl lipc-set-prop lipc-send-event killall; do
    printf '%s\n' '#!/bin/sh' "echo \"$c \$*\" >> '$T/calls'" > "$T/bin/$c"
done
printf '%s\n' '#!/bin/sh' "echo \"lipc-get-prop \$*\" >> '$T/calls'" \
    'case "$*" in *kaf*frameworkStarted*) echo 1 ;; *blanket*load*) echo "splash screensaver langpicker" ;; esac' > "$T/bin/lipc-get-prop"
printf '%s\n' '#!/bin/sh' 'exit 0' > "$T/bin/usleep"
printf '%s\n' '#!/bin/sh' 'exit 0' > "$T/bin/sleep"          # 看守的 sleep 5 不真等
printf '%s\n' '#!/bin/sh' "[ -f '$T/vdkaf.running' ]" > "$T/bin/pidof"
chmod 755 "$T/bin/"*

# script 段 → 可执行脚本（路径换成临时目录）
extract() { # conf out
    awk '/^script/ { on = 1; next } /^end script/ { on = 0 } on' "$1" \
        | sed -e "s#/mnt/base-us/system/veradroid#$T/sys#g" -e "s#/mnt/base-us/veradroid#$T/vd#g" -e "s#/dev/shm/veradroid#$T/w#g" \
              -e "s#/var/run/upstart#$T/run#g" -e "s#/var/local/upstart#$T/run#g" -e "s#^\( *\)PATH=/usr/bin.*#\1PATH=$T/bin:/usr/bin:/bin#" > "$2"
}
reset() { rm -rf "$T/vd" "$T/w" "$T/sys" "$T/calls" "$T/vdkaf.running"; mkdir -p "$T/vd/state" "$T/vd/logs" "$T/w" "$T/sys" "$T/run"; }
waitbg() { i=0; while [ $i -lt 50 ] && ! grep -q "$1" "$T/calls" 2>/dev/null; do $SH -c 'command sleep 0.1' 2>/dev/null || command sleep 1; i=$((i + 1)); done; }

for H in host/pw6 host/k49 host/legacy; do
    D=$H/boot/direct-boot
    for f in veradroid-nogui.conf veradroid-nofw.conf; do
        [ -f "$D/$f" ] || { bad "$H: no $f"; continue; }
        cmp -s "host/legacy/boot/direct-boot/$f" "$D/$f" || bad "$H: $f differs from host/legacy"
    done
    [ -f "$D/veradroid-nogui.conf" ] && [ -f "$D/veradroid-nofw.conf" ] || continue
    grep -q '^start on starting lab126_gui$' "$D/veradroid-nogui.conf" || bad "$H: nogui not hooked on 'starting lab126_gui'"
    grep -q '^start on starting framework$' "$D/veradroid-nofw.conf" || bad "$H: nofw not hooked on 'starting framework'"
    grep -q '^task$' "$D/veradroid-nogui.conf" && grep -q '^task$' "$D/veradroid-nofw.conf" || bad "$H: gate jobs must be tasks (upstart waits for them)"
    # stop 不带 -n 会在 starting 里自己等自己（死锁）
    grep -E 'initctl stop [a-z]' "$D/veradroid-nogui.conf" "$D/veradroid-nofw.conf" | grep -v 'stop -n' && bad "$H: initctl stop without -n inside a starting hook (deadlock)"
    extract "$D/veradroid-nogui.conf" "$T/nogui.sh"; extract "$D/veradroid-nofw.conf" "$T/nofw.sh"
    $SH -n "$T/nogui.sh" || bad "$H: nogui script syntax"; $SH -n "$T/nofw.sh" || bad "$H: nofw script syntax"

    # ---- nogui：没开 ----
    reset; : > "$T/vd/state/direct-boot.on"; : > "$T/w/direct-boot.decided"; : > "$T/w/nogui.arm"; : > "$T/w/direct-boot.active"
    $SH "$T/nogui.sh" 2>>"$T/err"
    grep -q 'initctl stop' "$T/calls" 2>/dev/null && bad "$H: nogui kept lab126_gui down without the opt-in flag"
    # ---- nogui：开了，但这次直进没起 Android（kindle-once / 失败计数）：没有 nogui.arm ----
    reset; : > "$T/vd/state/direct-boot.on"; : > "$T/vd/state/direct-boot.nogui"; : > "$T/w/direct-boot.decided"
    $SH "$T/nogui.sh" 2>>"$T/err"
    grep -q 'initctl stop' "$T/calls" 2>/dev/null && bad "$H: nogui kept lab126_gui down although direct boot did not launch Android"
    # ---- nogui：开了、这次直进 → 挡住，清开机画面 ----
    reset; : > "$T/vd/state/direct-boot.on"; : > "$T/vd/state/direct-boot.nogui"; : > "$T/w/direct-boot.decided"; : > "$T/w/nogui.arm"; : > "$T/w/direct-boot.active"
    echo 1 > "$T/vd/state/boot-fail-count"; echo "$$" > "$T/w/pid"     # “容器”活着：看守不动
    $SH "$T/nogui.sh" 2>>"$T/err"
    grep -q '^initctl stop -n lab126_gui' "$T/calls" || bad "$H: nogui did not stop -n lab126_gui"
    [ -f "$T/w/nogui.arm" ] && bad "$H: nogui.arm not consumed (one shot per boot)"
    [ -f "$T/w/nogui.active" ] || bad "$H: nogui.active not written"
    waitbg bootSplashCleanup
    grep -q 'lipc-set-prop com.lab126.blanket unload -s splash' "$T/calls" || bad "$H: nogui did not unload blanket's boot splash (powerd ignores the power key)"
    grep -q 'lipc-send-event -r 5 com.lab126.hal bootSplashCleanup' "$T/calls" || bad "$H: nogui did not send bootSplashCleanup"
    grep -q 'initctl start lab126_gui' "$T/calls" && bad "$H: watcher started the Kindle UI although VeraDroid runs"
    # 回 Kindle：arm 已经消耗，第二次 starting lab126_gui 放行
    : > "$T/calls"; $SH "$T/nogui.sh" 2>>"$T/err"
    grep -q 'initctl stop' "$T/calls" && bad "$H: the second start of lab126_gui (Back to Kindle) was blocked too"
    # ---- 后备看守：VeraDroid 不在了、Android 没开完 → 起 Kindle 界面 ----
    reset; : > "$T/vd/state/direct-boot.on"; : > "$T/vd/state/direct-boot.nogui"; : > "$T/w/direct-boot.decided"; : > "$T/w/nogui.arm"; : > "$T/w/direct-boot.active"
    echo 1 > "$T/vd/state/boot-fail-count"
    $SH "$T/nogui.sh" 2>>"$T/err"; waitbg 'initctl start lab126_gui'
    grep -q 'initctl start lab126_gui' "$T/calls" || bad "$H: fallback did not start the Kindle UI when VeraDroid was gone"
    [ -f "$T/w/nogui.active" ] && bad "$H: fallback left nogui.active behind"
    # ---- 后备看守：开机已经完成（失败计数清零）→ 不管 ----
    reset; : > "$T/vd/state/direct-boot.on"; : > "$T/vd/state/direct-boot.nogui"; : > "$T/w/direct-boot.decided"; : > "$T/w/nogui.arm"; : > "$T/w/direct-boot.active"
    echo 0 > "$T/vd/state/boot-fail-count"
    $SH "$T/nogui.sh" 2>>"$T/err"; waitbg bootSplashCleanup; command sleep 1
    grep -q 'initctl start lab126_gui' "$T/calls" && bad "$H: fallback started the Kindle UI after Android had booted"

    # ---- nofw ----
    reset; $SH "$T/nofw.sh" 2>>"$T/err"
    [ -s "$T/calls" ] && grep -q 'initctl stop' "$T/calls" && bad "$H: nofw blocked the framework on a normal (not direct) boot"
    reset; : > "$T/w/direct-boot.active"; $SH "$T/nofw.sh" 2>>"$T/err"
    grep -q 'initctl stop' "$T/calls" 2>/dev/null && bad "$H: nofw blocked the framework without vdkaf (power key would die)"
    reset; : > "$T/w/direct-boot.active"; : > "$T/vdkaf.running"; echo 1 > "$T/run/framework.restarts"
    $SH "$T/nofw.sh" 2>>"$T/err"; waitbg bootSplashCleanup
    grep -q '^initctl stop -n framework' "$T/calls" || bad "$H: nofw did not keep the framework down during a direct boot"
    [ -f "$T/run/framework.restarts" ] && bad "$H: nofw left the framework restart counter"
    grep -q 'bootSplashCleanup' "$T/calls" || bad "$H: nofw did not clean up the boot splash for powerd"

    # ---- veradroid-boot.conf ----
    B=$D/veradroid-boot.conf
    awk '/^script/ { on = 1; next } /^end script/ { on = 0 } on' "$B" > "$T/boot.sh"; $SH -n "$T/boot.sh" || bad "$H: veradroid-boot script syntax"
    grep -q "trap ': > \"\$W/direct-boot.decided\"" "$B" || bad "$H: veradroid-boot.conf does not mark direct-boot.decided on exit"
    tl=$(grep -n 'trap ' "$B" | head -1 | cut -d: -f1); fe=$(grep -n 'exit 0' "$B" | head -1 | cut -d: -f1)
    [ -n "$tl" ] && [ "$tl" -lt "$fe" ] || bad "$H: decided trap set after the first exit path"
    grep -B1 ': > "$W/nogui.arm"' "$B" | grep -q 'direct-boot.nogui' || bad "$H: nogui.arm not gated on state/direct-boot.nogui"
    rx=$(grep -n 'remount,exec /mnt/base-us' "$B" | cut -d: -f1); vk=$(grep -n 'exec "$VDKAF"' "$B" | cut -d: -f1)
    [ -n "$rx" ] && [ -n "$vk" ] && [ "$rx" -lt "$vk" ] || bad "$H: vfat not remounted exec before vdkaf starts (Permission denied on noexec)"
    grep -q 'bootSplashCleanup' "$B" || bad "$H: classic guard does not clean up the boot splash when the framework stays down"
    # ---- enable / disable ----
    E=$D/enable-direct-boot.sh; X=$D/disable-direct-boot.sh
    grep -q 'cp -f "$NSRC" "$NDST"' "$E" && grep -q 'cp -f "$FSRC" "$FDST"' "$E" || bad "$H: enable does not install nogui / nofw"
    grep -q 'lab126_gui.conf' "$E" || bad "$H: enable installs nogui on firmware without lab126_gui"
    grep -q 'rm -f "$DST" "$NDST" "$FDST"' "$X" || bad "$H: disable does not remove all three jobs"
    grep -q 'direct-boot.nogui' "$X" || bad "$H: disable leaves the nogui flag"
    # ---- framework.sh：回 Kindle ----
    F=$H/boot/lib/framework.sh
    awk '/^fw_framework_up\(\)/,/^}/' "$F" > "$T/fwu.sh"
    [ -s "$T/fwu.sh" ] || bad "$H: no fw_framework_up"
    grep -q 'fw_framework_up' "$F" && ! grep -q 'grep -qx framework $FWD/stopped 2>/dev/null && start framework' "$F" || bad "$H: framework_start still starts the framework directly"
    for st in nogui plain none; do
        rm -rf "$T/fw"; mkdir -p "$T/fw" "$T/w"; : > "$T/calls"; rm -f "$T/w/nogui.active"
        [ $st = nogui ] && : > "$T/w/nogui.active"; [ $st != none ] && echo framework > "$T/fw/stopped"
        $SH -c "W=$T/w; FWD=$T/fw; t() { :; }; start() { echo \"start \$*\" >> $T/calls; }; . $T/fwu.sh; fw_framework_up" 2>>"$T/err"
        case $st in
            nogui) grep -qx 'start lab126_gui' "$T/calls" && ! grep -q 'start framework' "$T/calls" && [ ! -f "$T/w/nogui.active" ] || bad "$H: nogui return did not start lab126_gui alone ($(cat $T/calls))" ;;
            plain) grep -qx 'start framework' "$T/calls" || bad "$H: normal return no longer starts the framework" ;;
            none) [ -s "$T/calls" ] && bad "$H: started something although nothing was stopped ($(cat $T/calls))" ;;
        esac
    done
    # ---- cmd / status / afterboot ----
    grep -q 'nogui-on)' $H/boot/lib/cmd.sh && grep -q 'nogui-off)' $H/boot/lib/cmd.sh || bad "$H: cmd directboot nogui-on / nogui-off missing"
    grep -q 'directbootnogui=' $H/boot/lib/status.sh && grep -q 'hasnogui=' $H/boot/lib/status.sh || bad "$H: status has no nogui fields"
    grep -q 'veradroid-nofw.conf' $H/boot/lib/afterboot.sh || bad "$H: afterboot does not refresh the installed upstart jobs"
    for f in $E $X $F $H/boot/lib/cmd.sh $H/boot/lib/status.sh $H/boot/lib/afterboot.sh; do $SH -n "$f" || bad "$H: syntax $f"; done
done
grep -v -e /dev/kmsg -e /proc/uptime "$T/err" > "$T/err2" 2>/dev/null; [ -s "$T/err2" ] && { echo "-- stderr:"; head -20 "$T/err2"; }
[ $fail = 0 ] && echo "direct-boot-nogui-test: PASS"
exit $fail
