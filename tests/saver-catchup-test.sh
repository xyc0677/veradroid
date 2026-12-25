#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Tests for:
#  1. Unfrozen wake (saver_nofreeze, freezer THAWED) calls vinput_reset thaw and clears saver_fz_fail.
#  2. Frozen wake (saver_frozen) calls android_thaw without duplicate direct vinput_reset.
#  3. sleep_saver_catchup() respects busy guards (pkg_busy / fwd.id / splash.on / fresh dl.active).
#  4. sleep_saver_catchup() freezes + calls sleep_wifi_off once busy clears.
#  5. sleep_saver_catchup() caps consecutive freeze failures at 3 ($W/saver_fz_fail).
#  6. Mid-freeze wake race skips sleep_wifi_off, releases sleep.lock, and calls sleep_apply active.
#  7. watchdog.sh hooks sleep_saver_catchup across pw6, k49, legacy.
set -eu
cd "$(dirname "$0")/.."
fail() { echo "FAIL: $*" >&2; exit 1; }

T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT

for h in pw6 k49 legacy; do
    sh -n "host/$h/boot/lib/sleep.sh" || fail "syntax $h sleep.sh"
    sh -n "host/$h/boot/lib/watchdog.sh" || fail "syntax $h watchdog.sh"
    grep -q 'sleep_saver_catchup' "host/$h/boot/lib/watchdog.sh" || fail "$h watchdog.sh missing sleep_saver_catchup hook"

    D="$T/$h"
    mkdir -p "$D/w" "$D/x/ctl" "$D/vd"

    # Extract sleep_apply, sleep_apply_body, sleep_saver_catchup
    awk '/^sleep_apply\(\)/,/^sleep_raw_state\(\)/' "host/$h/boot/lib/sleep.sh" | sed '$d' > "$D/snip.sh"

    # Case 1: Unfrozen wake calls vinput_reset thaw, skips android_thaw, removes saver_nofreeze + saver_fz_fail
    rm -rf "$D/w"/* "$D/x/ctl"/*; : > "$D/events"
    echo saver > "$D/w/sleep.cur"; : > "$D/w/saver_nofreeze"; echo 2 > "$D/w/saver_fz_fail"; : > "$D/x/ctl/sleep"
    W="$D/w" X="$D/x" VD="$D/vd" EV="$D/events" sh -c '
        t() { :; }; sleep_plog() { :; }; sleep_test_note() { :; }
        freezer_state() { echo THAWED; }
        android_thaw() { echo "android_thaw" >> "$EV"; }
        android_thaw_staged() { echo "android_thaw" >> "$EV"; }
        vinput_reset() { echo "vinput_reset:$1" >> "$EV"; }
        saver_exit_check() { :; }; epd_send() { :; }; alive() { return 0; }
        sleep_wifi_restore() { :; }; kindle_ui_mode() { echo keep; }
        . "'"$D"'/snip.sh"
        sleep_apply active
    '
    sleep 0.2
    grep -qx 'vinput_reset:thaw' "$D/events" || fail "$h case1: vinput_reset thaw not called: $(cat "$D/events")"
    grep -q 'android_thaw' "$D/events" && fail "$h case1: android_thaw should not be called on unfrozen wake"
    [ ! -e "$D/w/saver_nofreeze" ] && [ ! -e "$D/w/saver_fz_fail" ] || fail "$h case1: stale saver flags left"

    # Case 2: Frozen wake calls android_thaw, does not call direct vinput_reset
    rm -rf "$D/w"/* "$D/x/ctl"/*; : > "$D/events"
    echo saver > "$D/w/sleep.cur"; : > "$D/w/saver_frozen"; : > "$D/x/ctl/sleep"
    W="$D/w" X="$D/x" VD="$D/vd" EV="$D/events" sh -c '
        t() { :; }; sleep_plog() { :; }; sleep_test_note() { :; }
        freezer_state() { echo FROZEN; }
        android_thaw() { echo "android_thaw" >> "$EV"; }
        android_thaw_staged() { echo "android_thaw" >> "$EV"; }
        vinput_reset() { echo "vinput_reset:$1" >> "$EV"; }
        saver_exit_check() { :; }; epd_send() { :; }; alive() { return 0; }
        sleep_wifi_restore() { :; }; kindle_ui_mode() { echo keep; }
        . "'"$D"'/snip.sh"
        sleep_apply active
    '
    sleep 0.2
    grep -qx 'android_thaw' "$D/events" || fail "$h case2: android_thaw not called"
    grep -q 'vinput_reset' "$D/events" && fail "$h case2: duplicate direct vinput_reset on frozen wake"

    # Case 3: Busy guards prevent deferred freeze
    for guard in pkg_busy fwd.id splash.on dl.active; do
        rm -rf "$D/w"/* "$D/x/ctl"/*; : > "$D/events"
        echo saver > "$D/w/sleep.cur"; : > "$D/w/saver_nofreeze"
        PB=1
        case "$guard" in
            pkg_busy) PB=0 ;;
            fwd.id) echo 1 > "$D/w/fwd.id" ;;
            splash.on) : > "$D/w/splash.on" ;;
            dl.active) : > "$D/w/dl.active" ;;
        esac
        W="$D/w" X="$D/x" VD="$D/vd" EV="$D/events" PB="$PB" sh -c '
            t() { :; }; sleep_plog() { :; }; sleep_state() { echo saver; }
            pkg_busy() { return "$PB"; }
            android_freeze() { echo "freeze" >> "$EV"; return 0; }
            sleep_wifi_off() { echo "wifi_off" >> "$EV"; }
            kindle_ui_mode() { echo keep; }
            . "'"$D"'/snip.sh"
            sleep_saver_catchup
        '
        [ ! -s "$D/events" ] || fail "$h case3 ($guard): should not freeze while busy: $(cat "$D/events")"
        [ -f "$D/w/saver_nofreeze" ] && [ ! -f "$D/w/saver_frozen" ] || fail "$h case3 ($guard): flags corrupted"
    done

    # Case 4: Deferred catchup succeeds once idle and calls sleep_wifi_off
    rm -rf "$D/w"/* "$D/x/ctl"/*; : > "$D/events"
    echo saver > "$D/w/sleep.cur"; : > "$D/w/saver_nofreeze"; echo 1 > "$D/w/saver_fz_fail"
    W="$D/w" X="$D/x" VD="$D/vd" EV="$D/events" sh -c '
        t() { :; }; sleep_plog() { :; }; sleep_state() { echo saver; }
        pkg_busy() { return 1; }
        android_freeze() { echo "freeze" >> "$EV"; return 0; }
        sleep_wifi_off() { echo "wifi_off" >> "$EV"; }
        kindle_ui_mode() { echo keep; }
        . "'"$D"'/snip.sh"
        sleep_saver_catchup
    '
    grep -qx 'freeze' "$D/events" && grep -qx 'wifi_off' "$D/events" || fail "$h case4: expected freeze+wifi_off, got $(cat "$D/events")"
    [ -f "$D/w/saver_frozen" ] && [ ! -e "$D/w/saver_nofreeze" ] && [ ! -e "$D/w/saver_fz_fail" ] || fail "$h case4: wrong post-freeze flags"
    [ ! -d "$D/w/sleep.lock" ] || fail "$h case4: sleep.lock leaked"

    # Case 5: Failure cap at 3
    rm -rf "$D/w"/* "$D/x/ctl"/*; : > "$D/events"
    echo saver > "$D/w/sleep.cur"; : > "$D/w/saver_nofreeze"
    W="$D/w" X="$D/x" VD="$D/vd" EV="$D/events" sh -c '
        t() { :; }; sleep_plog() { :; }; sleep_state() { echo saver; }
        pkg_busy() { return 1; }
        android_freeze() { echo "freeze_fail" >> "$EV"; return 1; }
        sleep_wifi_off() { echo "wifi_off" >> "$EV"; }
        kindle_ui_mode() { echo keep; }
        . "'"$D"'/snip.sh"
        sleep_saver_catchup; sleep_saver_catchup; sleep_saver_catchup; sleep_saver_catchup
    '
    [ "$(grep -c '^freeze_fail$' "$D/events")" = 3 ] || fail "$h case5: expected 3 attempts, got $(wc -l < "$D/events")"
    [ "$(cat "$D/w/saver_fz_fail")" = 3 ] || fail "$h case5: expected saver_fz_fail=3"

    # Case 6: Mid-freeze wake race skips sleep_wifi_off, releases lock, triggers sleep_apply active
    rm -rf "$D/w"/* "$D/x/ctl"/*; : > "$D/events"
    echo saver > "$D/w/sleep.cur"; : > "$D/w/saver_nofreeze"; echo saver > "$D/w/ss_mock"
    W="$D/w" X="$D/x" VD="$D/vd" EV="$D/events" sh -c '
        t() { :; }; sleep_plog() { :; }; sleep_test_note() { :; }
        sleep_state() { cat "$W/ss_mock"; }
        pkg_busy() { return 1; }
        freezer_state() { echo FROZEN; }
        android_freeze() { echo "freeze" >> "$EV"; echo active > "$W/ss_mock"; return 0; }
        android_thaw() { echo "thaw_race" >> "$EV"; }
        android_thaw_staged() { echo "thaw_race" >> "$EV"; }
        sleep_wifi_off() { echo "wifi_off" >> "$EV"; }
        sleep_wifi_restore() { :; }; saver_exit_check() { :; }; epd_send() { :; }; alive() { return 0; }
        kindle_ui_mode() { echo keep; }
        . "'"$D"'/snip.sh"
        sleep_saver_catchup
    '
    sleep 0.2
    grep -q 'wifi_off' "$D/events" && fail "$h case6: wifi_off called after wake race"
    grep -qx 'thaw_race' "$D/events" || fail "$h case6: sleep_apply active did not run after wake race: $(cat "$D/events")"
    [ ! -d "$D/w/sleep.lock" ] || fail "$h case6: sleep.lock leaked after wake race"
done

echo "saver-catchup-test: OK"
