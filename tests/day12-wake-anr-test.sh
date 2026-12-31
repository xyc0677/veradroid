#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Regression test for #521 / #483 (imx41 512MB post-wake ANR & major fault storm)
# and #517 (long-sleep Wi-Fi / net_heal recovery coordination).
set -u
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT

# 1. Static & cross-platform consistency checks
for h in k49 legacy; do
    cmp -s host/pw6/boot/lib/memkeep.sh host/$h/boot/lib/memkeep.sh || fail "host/$h/boot/lib/memkeep.sh differs from pw6"
done
for h in pw6 k49 legacy; do
    for f in sleep.sh memkeep.sh watchdog.sh; do
        sh -n "host/$h/boot/lib/$f" || fail "syntax error: host/$h/boot/lib/$f"
    done
    grep -q 'wake_boost' "host/$h/boot/lib/sleep.sh" || fail "$h sleep.sh missing wake_boost"
    grep -q 'mem_fg_protect' "host/$h/boot/lib/sleep.sh" || fail "$h sleep.sh missing mem_fg_protect"
    grep -q 'sleep_wake_still_active' "host/$h/boot/lib/sleep.sh" || fail "$h sleep.sh missing sleep_wake_still_active"
    grep -q 'wake_quiet' "host/$h/boot/lib/watchdog.sh" || fail "$h watchdog.sh missing wake_quiet"
    grep -q 'wake_in_grace' "host/$h/boot/lib/watchdog.sh" || fail "$h watchdog.sh missing wake_in_grace"
done

# 2. Functional test: wake_boost raises scaling_min_freq synchronously and restores after WAKE_BOOST_MS
B="$T/boost"
mkdir -p "$B/w" "$B/cpu"
echo 396000 > "$B/cpu/scaling_min_freq"
echo 1008000 > "$B/cpu/scaling_max_freq"
echo "100.00 50.00" > "$B/uptime"
W="$B/w" CPUFREQ_SYS="$B/cpu" WAKE_UPTIME="$B/uptime" WAKE_BOOST_MS=200 sh -c '
    alive() { [ -f "$1" ] && kill -0 "$(cat "$1" 2>/dev/null)" 2>/dev/null; }
    lowmem_ram() { return 0; }
    . host/legacy/boot/lib/memkeep.sh
    wake_boost
    cur=$(cat "$CPUFREQ_SYS/scaling_min_freq")
    [ "$cur" = 1008000 ] || { echo "expected immediate boost 1008000, got $cur"; exit 1; }
    [ -s "$W/lboost.orig" ] || { echo "lboost.orig not written"; exit 1; }
    [ "$(cat "$W/wake.up")" = 100 ] || { echo "wake.up mismatch"; exit 1; }
    sleep 1
    cur2=$(cat "$CPUFREQ_SYS/scaling_min_freq")
    [ "$cur2" = 396000 ] || { echo "expected restored 396000, got $cur2"; exit 1; }
    [ ! -f "$W/lboost.orig" ] || { echo "lboost.orig not cleaned"; exit 1; }
' || fail "wake_boost test failed"

# 3. Functional test: wake_in_grace & wake_quiet_rem block bg_stop_tick / bg_freeze_sweep during golden window
G="$T/grace"
mkdir -p "$G/w" "$G/x"
echo "200.00 10.00" > "$G/uptime"
W="$G/w" X="$G/x" WAKE_UPTIME="$G/uptime" sh -c '
    . host/legacy/boot/lib/memkeep.sh
    t() { :; }
    adb_sh() { echo "$*" >> "$W/adb.log"; }
    appprof_valid_pkg() { return 0; }
    bg_pkg_pids() { echo 777; }
    bg_pids_protected() { return 1; }
    kill() { echo "KILL $*" >> "$W/kill.log"; }
    # 512MB default quiet window = 10s
    lowmem_ram() { return 0; }
    wake_mark
    [ "$(wake_quiet_rem)" = 10 ] || { echo "lowmem rem expected 10, got $(wake_quiet_rem)"; exit 1; }
    wake_in_grace || { echo "expected wake_in_grace true at t=200"; exit 1; }
    echo "com.bg.app 10" > "$W/memfg.bg"
    echo "com.tencent.weread.eink" > "$W/memfg.cur"
    BG_STOP_MIN=1; BG_STOP_APPS=com.bg.app; BG_FREEZE=1; BG_FREEZE_DELAY=5
    date() { echo 1000; }
    bg_stop_tick
    bg_freeze_sweep
    [ ! -s "$W/adb.log" ] || { echo "bg_stop_tick ran during wake grace"; exit 1; }
    [ ! -s "$W/kill.log" ] || { echo "bg_freeze_sweep ran during wake grace"; exit 1; }
    # Advance to t=206: lowmem still in grace (rem=4), 1GB (default 6s) expired (rem=0)
    echo "206.00 10.00" > "$WAKE_UPTIME"
    [ "$(wake_quiet_rem)" = 4 ] || { echo "lowmem rem expected 4, got $(wake_quiet_rem)"; exit 1; }
    lowmem_ram() { return 1; }
    [ "$(wake_quiet_rem)" = 0 ] || { echo "1GB rem expected 0, got $(wake_quiet_rem)"; exit 1; }
    wake_in_grace && { echo "1GB should be out of grace at +6s"; exit 1; }
    # Now bg_stop_tick is allowed
    bg_stop_tick
    grep -q "am force-stop com.bg.app" "$W/adb.log" || { echo "bg_stop_tick did not run after grace"; exit 1; }
' || fail "wake_in_grace test failed"

# 4. Functional test: mem_fg_protect moves fg reader into vdfg (swappiness=10) and migrates old fg back to root
FG="$T/fg"
mkdir -p "$FG/w" "$FG/cg"
echo 60 > "$FG/cg/memory.swappiness"
: > "$FG/cg/cgroup.procs"
FG="$FG" W="$FG/w" MEMFG_CG="$FG/cg/vdfg" sh -c '
    . host/legacy/boot/lib/memkeep.sh
    bg_pkg_pids() {
        case "$1" in
            com.tencent.weread.eink) echo 111 ;;
            com.other.reader) echo 222 ;;
        esac
    }
    mem_fg_protect com.tencent.weread.eink
    [ -d "$MEMFG_CG" ] || { echo "vdfg not created"; exit 1; }
    [ "$(cat "$MEMFG_CG/memory.swappiness")" = 10 ] || { echo "vdfg swappiness != 10"; exit 1; }
    grep -qx 111 "$MEMFG_CG/cgroup.procs" || { echo "weread pid missing in vdfg"; exit 1; }
    # Switch to another app: old pid moves back to root cgroup.procs, new pid enters vdfg
    : > "$FG/cg/cgroup.procs"
    mem_fg_protect com.other.reader
    grep -qx 111 "$FG/cg/cgroup.procs" || { echo "old fg pid not migrated back to root"; exit 1; }
    grep -qx 222 "$MEMFG_CG/cgroup.procs" || { echo "new fg pid missing in vdfg"; exit 1; }
    # Switch back to home: all pids migrated back to root, memfg.prot removed
    : > "$FG/cg/cgroup.procs"
    mem_fg_protect home
    grep -qx 222 "$FG/cg/cgroup.procs" || { echo "fg pid not returned to root on home"; exit 1; }
    [ ! -f "$W/memfg.prot" ] || { echo "memfg.prot not removed on home"; exit 1; }
' || fail "mem_fg_protect test failed"

# 5. Functional test: sleep_apply active ordering, zero app_process in golden window, and generation cancellation (all 3 platforms)
for h in pw6 k49 legacy; do
    S="$T/slp-$h"
    mkdir -p "$S/w" "$S/x/ctl"
    echo saver > "$S/w/sleep.cur"
    touch "$S/w/saver_frozen" "$S/x/ctl/sleep"
    echo 1000 > "$S/w/saver.t0"
    W="$S/w" X="$S/x" VD="$S/vd" LOG="$S/host.log" \
    WAKE_DELAY_STATUS=3 WAKE_DELAY_NET=3 WAKE_DELAY_BT=3 WAKE_DELAY_TRUST=3 \
    WAKE_DELAY_WOKE=3 WAKE_DELAY_HOSTSVC=3 WAKE_DELAY_TIME=3 \
    sh -c '
        t() { echo "LOG $*" >> "$W/ev.log"; }
        tm_now() { TM_NOW=100; }
        tm_log() { :; }
        sleep_plog() { :; }
        lowmem_ram() { return 0; }
        freezer_state() { [ -f "$W/saver_frozen" ] && echo FROZEN || echo THAWED; }
        kindle_ui_mode() { echo stop; }
        cpu_gov_restore() { echo "cpu_gov_restore" >> "$W/order.log"; }
        cpu_gov_tune() { echo "cpu_gov_tune" >> "$W/order.log"; }
        wake_boost() { echo "wake_boost" >> "$W/order.log"; }
        android_thaw() { echo "android_thaw" >> "$W/order.log"; }
        mem_fg_protect() { echo "mem_fg_protect:$*" >> "$W/order.log"; }
        weread_fg_protect() { echo "weread_fg_protect" >> "$W/order.log"; }
        epd_send() { echo "epd_send:$*" >> "$W/order.log"; return 0; }
        adb_sh_t() { echo "ADB $*" >> "$W/adb.log"; }
        net_heal_kick() { echo "NET $*" >> "$W/net.log"; }
        trust_unlock() { echo "TRUST" >> "$W/trust.log"; }
        status_write() { echo "STATUS" >> "$W/status.log"; }
        . "host/'"$h"'/boot/lib/sleep.sh"
        sleep_plog() { :; }
        sleep_apply active
        # Immediately after wake: verify ordering (wake_boost BEFORE android_thaw, protect AFTER thaw)
        order=$(tr "\n" "," < "$W/order.log")
        case "$order" in
            *cpu_gov_restore,cpu_gov_tune,wake_boost,android_thaw,mem_fg_protect:force,weread_fg_protect,epd_send:FULL,*) ;;
            *) echo "unexpected wake order for '"$h"': $order"; exit 1 ;;
        esac
        # Immediately after wake: ZERO deferred app_process / net / trust / status calls
        [ ! -s "$W/adb.log" ] || { echo "'"$h"': adb_sh_t ran immediately on wake!"; exit 1; }
        [ ! -s "$W/net.log" ] || { echo "'"$h"': net_heal_kick ran immediately on wake!"; exit 1; }
        [ ! -s "$W/trust.log" ] || { echo "'"$h"': trust_unlock ran immediately on wake!"; exit 1; }
        # Simulate user re-locking screen before deferred tasks fire: they must all cancel cleanly
        echo saver > "$W/sleep.cur"
        touch "$W/saver_frozen"
        sleep 4
        [ ! -s "$W/adb.log" ] || { echo "'"$h"': deferred adb_sh_t fired after re-sleep!"; exit 1; }
        [ ! -s "$W/net.log" ] || { echo "'"$h"': deferred net_heal_kick fired after re-sleep!"; exit 1; }
        [ ! -s "$W/trust.log" ] || { echo "'"$h"': deferred trust_unlock fired after re-sleep!"; exit 1; }
    ' || fail "$h sleep_apply wake guard test failed"
done

# 6. Functional test: 512MB short sleep skips HostService am startservice when home alive; long sleep runs it after delay
HS="$T/hostsvc"
mkdir -p "$HS/w" "$HS/x/ctl"
W="$HS/w" X="$HS/x" VD="$HS/vd" LOG="$HS/host.log" \
WAKE_DELAY_STATUS=10 WAKE_DELAY_NET=10 WAKE_DELAY_BT=10 WAKE_DELAY_TRUST=10 \
WAKE_DELAY_WOKE=10 WAKE_DELAY_HOSTSVC=1 WAKE_DELAY_TIME=10 WAKE_HOSTSVC_MIN_S=120 \
sh -c '
    t() { :; }; tm_now() { TM_NOW=1; }; tm_log() { :; }; sleep_plog() { :; }
    lowmem_ram() { return 0; }; freezer_state() { echo THAWED; }; kindle_ui_mode() { echo stop; }
    epd_send() { return 0; }; pidof() { echo 555; }
    adb_sh_t() { echo "$*" >> "$W/adb.log"; }
    . host/legacy/boot/lib/sleep.sh
    sleep_plog() { :; }
    # Short sleep (30s) with home alive -> skip am startservice
    now=$(date +%s)
    echo $((now - 30)) > "$W/saver.t0"
    echo saver > "$W/sleep.cur"; touch "$W/saver_frozen"
    sleep_apply active
    sleep 2
    [ ! -s "$W/adb.log" ] || { echo "short sleep should skip HostService am startservice"; exit 1; }
    # Long sleep (300s) -> run am startservice after delay
    echo $((now - 300)) > "$W/saver.t0"
    echo saver > "$W/sleep.cur"; touch "$W/saver_frozen"
    sleep_apply active
    sleep 2
    grep -q "am startservice com.veradroid.home/.HostService" "$W/adb.log" || { echo "long sleep did not start HostService"; exit 1; }
' || fail "HostService short/long sleep test failed"

# 7. Functional test: sleep_wifi_restore delayed retry kicks net_heal_kick resume (#517 coordination)
WR="$T/wifir"
mkdir -p "$WR/w" "$WR/x/ctl" "$WR/bin"
printf '#!/bin/sh\nexit 0\n' > "$WR/bin/lipc-set-prop"
chmod +x "$WR/bin/lipc-set-prop"
touch "$WR/w/wifi.sleepoff"
echo active > "$WR/w/sleep.cur"
echo 0 > "$WR/w/try"
PATH="$WR/bin:$PATH" W="$WR/w" X="$WR/x" sh -c '
    t() { echo "$*" >> "$W/log"; }
    vd_timeout() { shift; "$@"; }
    sleep() { echo "SLEEP $1" >> "$W/sleep.log"; }
    wifi_set() {
        n=$(cat "$W/try")
        n=$((n + 1))
        echo "$n" > "$W/try"
    }
    wifi_state() {
        # Fail first attempt (_swr_try=0), succeed on second (_swr_try=3)
        [ "$(cat "$W/try")" -ge 2 ] && echo 1 || echo 0
    }
    status_write() { echo "status_write" >> "$W/events"; }
    net_heal_kick() { echo "net_heal_kick:$1" >> "$W/events"; }
    . host/pw6/boot/lib/sleep.sh
    sleep_wifi_restore
    # Wait for background subshell (sleep is mocked so it finishes almost instantly)
    /bin/sleep 1
    [ ! -f "$W/wifi.sleepoff" ] || { echo "wifi.sleepoff not cleared"; exit 1; }
    grep -q "status_write" "$W/events" || { echo "status_write not called"; exit 1; }
    grep -q "net_heal_kick:resume" "$W/events" || { echo "delayed wifi restore did not kick net_heal_kick resume"; exit 1; }
' || fail "sleep_wifi_restore #517 coordination test failed"

echo "day12-wake-anr-test: ok"
