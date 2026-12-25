#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Regression test for:
#  1. hostnet_write() atomic write via temp file + mv (preserves existing file on failure, no stray tmp).
#  2. status_batt_write() zero-fork change-elision (same level+charging keeps inode; change/garbage/symlink replaces).
#  3. afterboot.sh AB_ONCE batched into a single adb_sh call (plus legacy no-seccomp mediacodec poll).
set -eu
cd "$(dirname "$0")/.."
fail() { echo "FAIL: $*" >&2; exit 1; }

T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT

inode() { stat -c %i "$1" 2>/dev/null || stat -f %i "$1"; }

# 1. hostnet_write() atomic write across pw6, k49, legacy
for h in pw6 k49 legacy; do
    sh -n "host/$h/boot/lib/network.sh" || fail "syntax $h network.sh"
    D="$T/hn-$h"
    mkdir -p "$D/x"
    awk '/^hostnet_write\(\)/,/^}/' "host/$h/boot/lib/network.sh" > "$D/hn.sh"

    X="$D/x" sh -c '
        t() { :; }
        ip() {
            case "$1" in
                route) echo "default via 192.168.1.1 dev wlan0" ;;
                -4) echo "    inet 192.168.1.42/24 brd 192.168.1.255 scope global wlan0" ;;
            esac
        }
        wifi_dev() { echo wlan0; }
        dns_upstream() { echo 192.168.1.1; echo 223.5.5.5; }
        . "'"$D"'/hn.sh"
        hostnet_write
    '
    grep -qx 'iface=wlan0' "$D/x/hostnet" || fail "$h hostnet missing iface"
    grep -qx 'addr=192.168.1.42/24' "$D/x/hostnet" || fail "$h hostnet missing addr"
    grep -qx 'gw=192.168.1.1' "$D/x/hostnet" || fail "$h hostnet missing gw"
    grep -qx 'dns=223.5.5.5' "$D/x/hostnet" || fail "$h hostnet missing dns"
    ls -A "$D/x" | grep -q '^\.hostnet\.tmp\.' && fail "$h hostnet left stray tmp file"

    # Failure safety: read-only directory (only test if running non-root)
    if [ "$(id -u)" -ne 0 ]; then
        echo "keep=1" > "$D/x/hostnet"
        chmod 555 "$D/x"
        if X="$D/x" sh -c '
            t() { :; }; ip() { :; }; wifi_dev() { echo wlan0; }; dns_upstream() { echo 1.1.1.1; }
            . "'"$D"'/hn.sh"; hostnet_write
        ' 2>/dev/null; then
            chmod 755 "$D/x"
            fail "$h hostnet_write succeeded on read-only dir"
        fi
        chmod 755 "$D/x"
        [ "$(cat "$D/x/hostnet")" = "keep=1" ] || fail "$h hostnet_write clobbered existing file on failure"
    fi
done

# 2. status_batt_write() change-elision across pw6, k49, legacy
for h in pw6 k49 legacy; do
    sh -n "host/$h/boot/lib/status.sh" || fail "syntax $h status.sh"
    D="$T/sb-$h"
    mkdir -p "$D/x/ctl"
    awk '/^status_batt_write\(\)/,/^}/' "host/$h/boot/lib/status.sh" > "$D/sb.sh"

    X="$D/x" sh -c '. "'"$D"'/sb.sh"; status_batt_write 80 0'
    [ "$(tr '\n' ' ' < "$D/x/ctl/batt")" = "battery=80 charging=0 " ] || fail "$h batt initial write wrong"
    i1=$(inode "$D/x/ctl/batt")

    # Identical call must preserve inode (skip mv)
    X="$D/x" sh -c '. "'"$D"'/sb.sh"; status_batt_write 80 0'
    i2=$(inode "$D/x/ctl/batt")
    [ "$i1" = "$i2" ] || fail "$h batt redundant write occurred (inode $i1 -> $i2)"

    # Changed level must update content & inode
    X="$D/x" sh -c '. "'"$D"'/sb.sh"; status_batt_write 79 0'
    i3=$(inode "$D/x/ctl/batt")
    [ "$i2" != "$i3" ] && [ "$(tr '\n' ' ' < "$D/x/ctl/batt")" = "battery=79 charging=0 " ] || fail "$h batt level change not written"

    # Changed charging must update content & inode
    X="$D/x" sh -c '. "'"$D"'/sb.sh"; status_batt_write 79 1'
    [ "$(tr '\n' ' ' < "$D/x/ctl/batt")" = "battery=79 charging=1 " ] || fail "$h batt charging change not written"

    # Trailing garbage line triggers rewrite
    echo "extra=junk" >> "$D/x/ctl/batt"
    X="$D/x" sh -c '. "'"$D"'/sb.sh"; status_batt_write 79 1'
    [ "$(tr '\n' ' ' < "$D/x/ctl/batt")" = "battery=79 charging=1 " ] || fail "$h batt trailing garbage not cleaned"

    # Symlink replaced cleanly with regular file
    rm -f "$D/x/ctl/batt"
    printf 'battery=79\ncharging=1\n' > "$D/target"
    ln -s "$D/target" "$D/x/ctl/batt"
    X="$D/x" sh -c '. "'"$D"'/sb.sh"; status_batt_write 79 1'
    [ ! -L "$D/x/ctl/batt" ] && [ -f "$D/x/ctl/batt" ] || fail "$h batt symlink not replaced"
done

# 3. afterboot.sh AB_ONCE batched into 1 adb_sh call across pw6, k49, legacy
for h in pw6 k49 legacy; do
    sh -n "host/$h/boot/lib/afterboot.sh" || fail "syntax $h afterboot.sh"
    D="$T/ab-$h"
    mkdir -p "$D"
    awk '/^    if \[ -n "\$AB_ONCE" \]; then$/,/^    fi$/' "host/$h/boot/lib/afterboot.sh" > "$D/ab.sh"
    [ -s "$D/ab.sh" ] || fail "$h could not extract AB_ONCE block"
    : > "$D/calls"
    CALLS="$D/calls" sh -c '
        AB_ONCE=1
        t() { :; }
        lowmem() { return 0; }
        heap_values() { echo "128m 192m"; }
        adb_sh() { printf "%s\n" "$*" >> "$CALLS"; }
        . "'"$D"'/ab.sh"
    '
    n=$(wc -l < "$D/calls" | tr -d ' ')
    [ "$n" = 1 ] || fail "$h AB_ONCE expected 1 adb_sh call, got $n"
    for k in hide_error_dialogs show_first_crash_dialog show_restart_in_crash_dialog charging_sounds_enabled device_provisioned user_setup_complete android.ext.services backup_enabled wifi_scan_always_enabled dalvik.vm.heapgrowthlimit dalvik.vm.heapsize; do
        grep -q "$k" "$D/calls" || fail "$h AB_ONCE missing $k"
    done
    if [ "$h" = pw6 ] || [ "$h" = k49 ]; then
        grep -q 'install_non_market_apps 1' "$D/calls" || fail "$h AB_ONCE missing install_non_market_apps 1"
    fi
done

# legacy no-seccomp boot poll batches mediacodec stop into 1 adb_sh
grep -q '_ab_out=\$(adb_sh' host/legacy/boot/lib/afterboot.sh || fail "legacy afterboot.sh missing batched no-seccomp poll"

echo "host-atomic-dedupe-test: OK"
