#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Regression test for sliding-window helper supervision (_sup_budget_ok) and
# vdmemd frozen-guard + crash-cap cleanup across pw6, k49, and legacy.
set -eu
cd "$(dirname "$0")/.."
fail() { echo "FAIL: $*" >&2; exit 1; }

T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT

for h in pw6 k49 legacy; do
    sh -n "host/$h/boot/lib/watchdog.sh" || fail "syntax $h watchdog.sh"
    sh -n "host/$h/boot/veradroid.sh" || fail "syntax $h veradroid.sh"
    sh -n "host/$h/boot/stop.sh" || fail "syntax $h stop.sh"
    [ "$(grep -c 'epd\.last_t \$W/input\.last_t' "host/$h/boot/veradroid.sh")" -ge 2 ] || fail "$h veradroid.sh missing last_t cleanup"
    [ "$(grep -c 'epd\.last_t \$W/input\.last_t \$W/vdmemd\.restarts' "host/$h/boot/stop.sh")" -ge 2 ] || fail "$h stop.sh missing last_t/vdmemd.restarts cleanup"

    D="$T/$h"
    mkdir -p "$D/w" "$D/x" "$D/vd/bin"
    printf '#!/bin/sh\nexit 0\n' > "$D/vd/bin/veradroid-epd"
    printf '#!/bin/sh\nexit 0\n' > "$D/vd/bin/vdmemd"
    chmod +x "$D/vd/bin/veradroid-epd" "$D/vd/bin/vdmemd"

    awk '/^_sup_budget_ok\(\)/,/^}/' "host/$h/boot/lib/watchdog.sh" > "$D/snip.sh"
    awk '/^helpers_supervise\(\)/,/^}/' "host/$h/boot/lib/watchdog.sh" >> "$D/snip.sh"

    # Case 1-4: Sliding-window restart budget for epd (deterministic SUP_UPTIME)
    : > "$D/epd.starts"; : > "$D/log"
    echo 999999 > "$D/w/epd.pid"
    W="$D/w" X="$D/x" VD="$D/vd" SUP_UPTIME="$D/uptime" LOG="$D/log" ES="$D/epd.starts" sh -c '
        t() { echo "$*" >> "$LOG"; }
        alive() { return 1; }
        display_start() { echo start >> "$ES"; }
        epd_send() { :; }
        . "'"$D"'/snip.sh"
        # Burst of 3 crashes at t=100, 105, 110 -> all 3 restart
        echo "100.0 0.0" > "$SUP_UPTIME"; helpers_supervise
        echo "105.0 0.0" > "$SUP_UPTIME"; helpers_supervise
        echo "110.0 0.0" > "$SUP_UPTIME"; helpers_supervise
        [ "$(wc -l < "$ES" | tr -d " ")" = 3 ] || { echo "BURST:$ES"; exit 11; }
        # 4th crash inside cooldown (dt=10 < 60) -> skipped
        echo "120.0 0.0" > "$SUP_UPTIME"; helpers_supervise
        [ "$(wc -l < "$ES" | tr -d " ")" = 3 ] || exit 12
        # After cooldown (t=175, dt=65 >= 60) -> single probe allowed (3/3)
        echo "175.0 0.0" > "$SUP_UPTIME"; helpers_supervise
        [ "$(wc -l < "$ES" | tr -d " ")" = 4 ] || exit 13
        # Immediate crash after probe (t=185, dt=10 < 60) -> back in cooldown
        echo "185.0 0.0" > "$SUP_UPTIME"; helpers_supervise
        [ "$(wc -l < "$ES" | tr -d " ")" = 4 ] || exit 14
        # After healthy window (t=310, dt=125 >= 120) -> reset to 1/3 and allow fresh burst
        echo "310.0 0.0" > "$SUP_UPTIME"; helpers_supervise
        [ "$(cat "$W/epd.restarts")" = 1 ] || exit 15
        echo "315.0 0.0" > "$SUP_UPTIME"; helpers_supervise
        echo "320.0 0.0" > "$SUP_UPTIME"; helpers_supervise
        [ "$(wc -l < "$ES" | tr -d " ")" = 7 ] || exit 16
        # Clock rollback (last_t > now) resets safely
        echo 999999 > "$W/epd.last_t"; echo 3 > "$W/epd.restarts"
        echo "325.0 0.0" > "$SUP_UPTIME"; helpers_supervise
        [ "$(cat "$W/epd.restarts")" = 1 ] || exit 17
        # Corrupt state files reset safely
        echo abc > "$W/epd.restarts"; echo xyz > "$W/epd.last_t"
        echo "330.0 0.0" > "$SUP_UPTIME"; helpers_supervise
        [ "$(cat "$W/epd.restarts")" = 1 ] || exit 18
    ' || fail "$h sliding-window budget check failed ($?)"

    # Case 5: Dead vdmemd skipped while saver_frozen or idlefz is set
    for flag in saver_frozen idlefz; do
        rm -rf "$D/w"/*; : > "$D/ns_calls"
        echo 999999 > "$D/w/vdmemd.pid"; : > "$D/w/$flag"
        W="$D/w" X="$D/x" VD="$D/vd" NSC="$D/ns_calls" sh -c '
            t() { :; }; alive() { return 1; }; host_oom_protect() { :; }
            ns_pids() { echo hit >> "$NSC"; }
            . "'"$D"'/snip.sh"
            helpers_supervise
        '
        [ ! -s "$D/ns_calls" ] || fail "$h vdmemd: ns_pids called while $flag set"
        [ -f "$D/w/vdmemd.pid" ] || fail "$h vdmemd: pid removed while $flag set"
    done

    # Case 6: Dead vdmemd at cap=5 runs final thaw once, removes vdmemd.pid, skips ns_pids thereafter
    rm -rf "$D/w"/*; : > "$D/ns_calls"; : > "$D/log"
    echo 999999 > "$D/w/vdmemd.pid"; echo 5 > "$D/w/vdmemd.restarts"
    W="$D/w" X="$D/x" VD="$D/vd" NSC="$D/ns_calls" LOG="$D/log" sh -c '
        t() { echo "$*" >> "$LOG"; }; alive() { return 1; }; host_oom_protect() { :; }
        ns_pids() { echo hit >> "$NSC"; }
        . "'"$D"'/snip.sh"
        helpers_supervise
        helpers_supervise
    '
    [ "$(wc -l < "$D/ns_calls" | tr -d ' ')" = 1 ] || fail "$h vdmemd: expected 1 final ns_pids call, got $(wc -l < "$D/ns_calls")"
    [ ! -e "$D/w/vdmemd.pid" ] || fail "$h vdmemd: vdmemd.pid not removed after giving up"
    grep -q 'gave up after 5 restarts' "$D/log" || fail "$h vdmemd: give-up message not logged"
done

echo "helper-supervise-test: OK"
