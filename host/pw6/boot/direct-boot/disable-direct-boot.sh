#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Disable VeraDroid Direct-Boot and cleanly remove /etc/upstart/veradroid-boot.conf.
# Safe to call repeatedly and from uninstall.sh.
set -eu

PATH=/usr/bin:/bin:/usr/sbin:/sbin:$PATH
export PATH

VD=${VD:-/mnt/base-us/veradroid}
STATE="$VD/state"
W=/dev/shm/veradroid
DST=/etc/upstart/veradroid-boot.conf
NDST=/etc/upstart/veradroid-nogui.conf
FDST=/etc/upstart/veradroid-nofw.conf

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

rm -f "$STATE/direct-boot.on" "$STATE/direct-boot.nogui" "$STATE/boot-fail-count" "$STATE/boot-kindle-once" "$W/direct-boot.active" 2>/dev/null || true

if [ -f "$DST" ] || [ -f "$NDST" ] || [ -f "$FDST" ]; then
    trap 'remount_ro' EXIT
    remount_rw
    rm -f "$DST" "$NDST" "$FDST"
    remount_ro
    trap - EXIT
fi

sync 2>/dev/null || true
echo "VeraDroid Direct-Boot disabled."
