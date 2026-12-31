#!/bin/sh
# Low-space loop uninstall (host/*/boot/uninstall.sh): when LOOPIMG=1 and free space < data/media + 50MB,
# uninstall keeps veradroid-sys.img intact (never deletes it), deletes only rootfs/dalvik-cache inside it,
# and STILL finishes cleanup: restores KEEPPREV -> media-keep, removes library launch/uninstall entries
# and the KUAL menu, and prints the low-space message.
cd "$(dirname "$0")/.." || exit 2
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail=0
for l in pw6 k49 legacy; do
    u=host/$l/boot/uninstall.sh
    sh -n "$u" || { echo "FAIL $l: syntax"; fail=1; continue; }
    # Extract vd_keep_aside and the post-mount uninstall body (from LOWSPACE_KEEP_IMG=0 to end, without outer '}')
    awk '/^# BEGIN vd_keep_aside$/ { p = 1 } p { print } /^# END vd_keep_aside$/ { exit }' "$u" > "$T/keep.sh"
    awk '/^un_attached\(\)/ { p = 1 } /^# 卸载停止时/ { p = 0 } p { print }' "$u" > "$T/helpers.sh"
    awk '/^LOWSPACE_KEEP_IMG=0$/ { p = 1 } p { print }' "$u" | sed '$s/^}$//' > "$T/body.sh"
    grep -q 'LOWSPACE_KEEP_IMG=1' "$T/body.sh" || { echo "FAIL $l: missing LOWSPACE_KEEP_IMG=1"; fail=1; continue; }

    B=$T/$l
    mkdir -p "$B/base-us/veradroid/backup/media-keep/0" \
             "$B/base-us/documents/VeraDroid 启动.sh.sdr" \
             "$B/base-us/documents/VeraDroid.sh.sdr" \
             "$B/base-us/documents/VeraDroid-Uninstall.sh.sdr" \
             "$B/us/documents/VeraDroid 启动.sh.sdr" \
             "$B/us/documents/VeraDroid.sh.sdr" \
             "$B/us/documents/VeraDroid-Uninstall.sh.sdr" \
             "$B/us/extensions/VeraDroid" \
             "$B/us/extensions/OtherExt" \
             "$B/sys/rootfs/bin" \
             "$B/sys/data/dalvik-cache" \
             "$B/sys/data/media/0"
    : > "$B/base-us/veradroid-sys.img"
    echo prevBook > "$B/base-us/veradroid/backup/media-keep/0/prev.epub"
    echo imgBook > "$B/sys/data/media/0/img.epub"
    : > "$B/sys/rootfs/bin/sh"
    : > "$B/sys/data/dalvik-cache/a.dex"
    echo 'user-book' > "$B/us/documents/mybook.txt"
    echo 'other-ext' > "$B/us/extensions/OtherExt/start.sh"
    for d in "$B/us/documents" "$B/base-us/documents"; do
        printf '#!/bin/sh\nsh /mnt/base-us/veradroid/boot/veradroid.sh\n' > "$d/VeraDroid 启动.sh"
        printf '#!/bin/sh\n# Name: VeraDroid 启动\nsh /mnt/base-us/veradroid/boot/veradroid.sh\n' > "$d/VeraDroid.sh"
        printf '#!/bin/sh\n# Name: VeraDroid 卸载\nVD=/mnt/base-us/veradroid\n' > "$d/VeraDroid-Uninstall.sh"
    done
    printf '#!/bin/sh\n# veradroid kual\n' > "$B/us/extensions/VeraDroid/start.sh"
    : > "$B/us/extensions/VeraDroid/menu.json"

    # Rewrite hardcoded /mnt/base-us and /mnt/us paths in the body to sandbox paths (preserve grep patterns)
    sed -e 's|/mnt/base-us/veradroid/boot/veradroid.sh|__PAT_LAUNCH__|g' \
        -e 's|\^VD=/mnt/base-us/veradroid\$|__PAT_VD__|g' \
        -e "s|/mnt/base-us|$B/base-us|g" \
        -e "s|/mnt/us|$B/us|g" \
        -e 's|__PAT_LAUNCH__|/mnt/base-us/veradroid/boot/veradroid.sh|g' \
        -e 's|__PAT_VD__|^VD=/mnt/base-us/veradroid$|g' \
        "$T/body.sh" > "$T/run-$l.sh"

    out=$(
        VD=$B/base-us/veradroid
        SYS=$B/sys
        SYSTEM_IMG=$B/base-us/veradroid-sys.img
        KEEP=$B/base-us/veradroid/backup/media-keep
        ROOTKEEP=$B/base-us/veradroid-media-keep
        PURGE=0
        LOOPIMG=1
        MADEKEEP=0
        SAYLOG=$B/say.log
        t() { :; }
        say() { printf '%s | %s\n' "$1" "$2" >> "$SAYLOG"; }
        fail() { echo "UNEXPECTED_FAIL: $1"; exit 1; }
        df() { printf 'Filesystem 1K-blocks Used Available Use%% Mounted\n/dev/mock 100000 99000 1000 99%% /mnt/base-us\n'; }
        storage_umount() { echo 1 > "$B/umounted"; }; vd_swap_orphan_off() { :; }; sys_swap_off_sure() { :; }
        mounts_under() { return 1; }
        un_clean() { echo 1 > "$B/cleaned"; }
        swapoff() { return 0; }
        . "$T/keep.sh"
        . "$T/helpers.sh"
        vd_keep_aside
        . "$T/run-$l.sh"
    )
    rc=$?
    [ $rc = 0 ] || { echo "FAIL $l: rc=$rc out=$out"; fail=1; continue; }
    [ -f "$B/base-us/veradroid-sys.img" ] || { echo "FAIL $l: veradroid-sys.img was deleted!"; fail=1; }
    [ -f "$B/umounted" ] || { echo "FAIL $l: storage_umount not called"; fail=1; }
    [ -f "$B/cleaned" ] || { echo "FAIL $l: un_clean not called"; fail=1; }
    [ "$(cat "$B/base-us/veradroid/backup/media-keep/0/prev.epub" 2>/dev/null)" = prevBook ] || { echo "FAIL $l: KEEPPREV not restored to media-keep"; fail=1; }
    for d in "$B/us/documents" "$B/base-us/documents"; do
        [ ! -e "$d/VeraDroid 启动.sh" ] || { echo "FAIL $l: launch entry left in $d"; fail=1; }
        [ ! -e "$d/VeraDroid 启动.sh.sdr" ] || { echo "FAIL $l: launch .sdr left in $d"; fail=1; }
        [ ! -e "$d/VeraDroid.sh" ] || { echo "FAIL $l: ASCII launch entry left in $d"; fail=1; }
        [ ! -e "$d/VeraDroid.sh.sdr" ] || { echo "FAIL $l: ASCII launch .sdr left in $d"; fail=1; }
        [ ! -e "$d/VeraDroid-Uninstall.sh" ] || { echo "FAIL $l: uninstall entry left in $d"; fail=1; }
        [ ! -e "$d/VeraDroid-Uninstall.sh.sdr" ] || { echo "FAIL $l: uninstall .sdr left in $d"; fail=1; }
    done
    [ ! -e "$B/us/extensions/VeraDroid" ] || { echo "FAIL $l: KUAL menu left behind"; fail=1; }
    [ "$(cat "$B/us/documents/mybook.txt" 2>/dev/null)" = user-book ] || { echo "FAIL $l: user book touched"; fail=1; }
    [ -f "$B/us/extensions/OtherExt/start.sh" ] || { echo "FAIL $l: other KUAL extension touched"; fail=1; }
    grep -q 'low space: books kept in veradroid-sys.img' "$B/say.log" || { echo "FAIL $l: missing low-space message"; fail=1; }
done
[ $fail = 0 ] && echo "uninstall-lowspace-test OK"
exit $fail
