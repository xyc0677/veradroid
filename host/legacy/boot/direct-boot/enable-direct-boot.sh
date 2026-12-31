#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Enable VeraDroid Direct-Boot (reversible /etc/upstart/veradroid-boot.conf).
# Mounts rootfs rw briefly, installs the upstart job, always remounts ro on exit.
set -eu

PATH=/usr/bin:/bin:/usr/sbin:/sbin:$PATH
export PATH

VD=${VD:-/mnt/base-us/veradroid}
STATE="$VD/state"
SRC="$VD/boot/direct-boot/veradroid-boot.conf"
DST=/etc/upstart/veradroid-boot.conf
# Optional second job (Kindle UI kept down while Android boots directly, opt-in via $STATE/direct-boot.nogui).
# Always installed with the main job (only where the firmware has lab126_gui): switching the option on / off
# then only touches a file on the user partition, no rootfs remount.
NSRC="$VD/boot/direct-boot/veradroid-nogui.conf"
NDST=/etc/upstart/veradroid-nogui.conf
# Keeps the Java framework down for as long as Android runs after a direct boot (the 20 s guard in veradroid-boot.conf
# was too short on slow boots: framework_setup failed next to vdkaf and lab126_gui_monitor rebooted the Kindle).
FSRC="$VD/boot/direct-boot/veradroid-nofw.conf"
FDST=/etc/upstart/veradroid-nofw.conf

[ -f "$SRC" ] || { echo "ERROR: missing $SRC" >&2; exit 1; }
[ -f "$VD/boot/veradroid.sh" ] || { echo "ERROR: missing $VD/boot/veradroid.sh" >&2; exit 1; }
[ -f /etc/upstart/framework.conf ] || { echo "ERROR: missing /etc/upstart/framework.conf" >&2; exit 1; }

if [ -e /lib/ld-linux-armhf.so.3 ]; then
    VDKAF="$VD/bin/vdkaf"
else
    VDKAF="$VD/bin/vdkaf-sf"
fi
[ -x "$VDKAF" ] || { echo "ERROR: missing $VDKAF (refusing direct-boot without vdkaf)" >&2; exit 1; }

remount_ro() {
    if command -v mntroot >/dev/null 2>&1; then
        mntroot ro >/dev/null 2>&1 || true
    else
        mount -o remount,ro / >/dev/null 2>&1 || true
    fi
}

remount_rw() {
    if command -v mntroot >/dev/null 2>&1; then
        mntroot rw
    else
        mount -o remount,rw /
    fi
}

trap 'remount_ro' EXIT

remount_rw
cp -f "$SRC" "$DST"
chmod 0644 "$DST"
if [ -f "$FSRC" ]; then
    cp -f "$FSRC" "$FDST"
    chmod 0644 "$FDST"
fi
if [ -f "$NSRC" ] && [ -f /etc/upstart/lab126_gui.conf ]; then
    cp -f "$NSRC" "$NDST"
    chmod 0644 "$NDST"
else
    rm -f "$NDST"
fi
remount_ro
trap - EXIT

mkdir -p "$STATE"
: > "$STATE/direct-boot.on"
printf '0\n' > "$STATE/boot-fail-count"
rm -f "$STATE/boot-kindle-once"
sync 2>/dev/null || true

echo "VeraDroid Direct-Boot enabled ($DST + $STATE/direct-boot.on)."
