#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Installed by an administrator with the independently trusted release key under /var/local/veradroid.

vdo_mktemp_dir() {
    _vdo_t=
    if command -v mktemp >/dev/null 2>&1; then
        _vdo_t=$(umask 077 && mktemp -d "$1.XXXXXX" 2>/dev/null) || _vdo_t=
    fi
    if [ -z "$_vdo_t" ]; then
        _vdo_i=0
        while [ "$_vdo_i" -lt 32 ]; do
            _vdo_c="$1.$$.$_vdo_i"
            if ( umask 077 && mkdir "$_vdo_c" ) 2>/dev/null; then
                _vdo_t=$_vdo_c
                break
            fi
            _vdo_i=$((_vdo_i + 1))
        done
    fi
    [ -n "$_vdo_t" ] && [ -d "$_vdo_t" ] || return 1
    printf '%s\n' "$_vdo_t"
}

vdo_sha256() {
    _vdo_d=
    if command -v sha256sum >/dev/null 2>&1; then
        _vdo_d=$(sha256sum "$1" 2>/dev/null | awk '{ print tolower($1); exit }') || _vdo_d=
    else
        _vdo_d=$(openssl dgst -sha256 "$1" 2>/dev/null) || return 1
        _vdo_d=$(printf '%s' "${_vdo_d##* }" | tr 'A-F' 'a-f')
    fi
    case "$_vdo_d" in ''|*[!0-9a-f]*) return 1 ;; esac
    [ "${#_vdo_d}" -eq 64 ] || return 1
    printf '%s\n' "$_vdo_d"
}

vdo_matches() {
    _vdo_m=$(vdo_sha256 "$1") || return 1
    [ "$_vdo_m" = "$2" ]
}

vdo_read_bounded() { # max bytes, destination; input on stdin
    head -c "$(($1 + 1))" > "$2" || return 1
    [ "$(wc -c < "$2")" -le "$1" ]
}

vdo_read_exact() { # signed byte count, destination; input on stdin
    vdo_read_bounded "$1" "$2" && [ "$(wc -c < "$2")" -eq "$1" ]
}

vdo_copy_exact() { # source, destination, signed byte count, optional paced writes
    [ -f "$1" ] && [ ! -L "$1" ] || return 1
    if [ "${4:-}" != paced ]; then
        vdo_read_exact "$3" "$2" < "$1"
        return
    fi
    # Keep writes small on old Kindles. Reopening the source between chunks is
    # safe: the completed private copy still has to match the signed digest.
    [ "$(stat -c %s "$1")" -eq "$3" ] || return 1
    (
        left=$3; offset=0
        while [ "$left" -gt 0 ]; do
            chunk=$left
            [ "$chunk" -le 8388608 ] || chunk=8388608
            dd if="$1" bs=1048576 skip="$offset" count=8 2>/dev/null | head -c "$chunk" || exit 1
            sync
            offset=$((offset + 8))
            left=$((left - chunk))
        done
    ) > "$2" && [ "$(wc -c < "$2")" -eq "$3" ] && [ "$(stat -c %s "$1")" -eq "$3" ]
}

vdo_root_dir() {
    [ -d "$1" ] && [ ! -L "$1" ] || return 1
    case "$(stat -c %u:%a "$1" 2>/dev/null)" in
        0:[0-7][0145][0145]) return 0 ;;
    esac
    return 1
}

vdo_free_kb() {
    df -Pk "$1" 2>/dev/null | awk 'NR == 2 && $4 ~ /^[0-9]+$/ { print $4 }'
}

vdo_stage_kb() { # compressed tar, extracted installation tree and working space
    echo "$(( ($1 / 1024 + 1) * 21 / 10 + 65536 ))"
}

vdo_tmp_root() {
    ( cd /tmp 2>/dev/null && pwd -P ) || printf '/tmp\n'
}

vdo_stage_open() { # mounted Android system disk, minimum free KiB
    VDO_STAGE=
    _vdo_tmp=$(vdo_tmp_root)
    VDO_STAGE_ROOT=$(vdo_mktemp_dir "$_vdo_tmp/vd-offline") || return 1
    _vdo_mount=$VDO_STAGE_ROOT/disk
    _vdo_work=$_vdo_mount/.${VDO_STAGE_ROOT##*/}
    mkdir "$_vdo_mount" || { rmdir "$VDO_STAGE_ROOT" 2>/dev/null || true; VDO_STAGE_ROOT=; return 1; }
    for _vdo_base in "$1" "$VDO_TRUST/stage"; do
        vdo_root_dir "$_vdo_base" || continue
        # Keep this view attached when stop.sh unmounts the Android system disk.
        mount --bind "$_vdo_base" "$_vdo_mount" || continue
        case "$(stat -f -c %T "$_vdo_mount" 2>/dev/null)" in
            ext2|ext3|ext2/ext3|ext2/ext3/ext4|ext4|xfs|btrfs|f2fs)
                if vdo_root_dir "$_vdo_mount" &&
                    [ "$(vdo_free_kb "$_vdo_mount")" -ge "$2" ] 2>/dev/null &&
                    ( umask 077 && mkdir "$_vdo_work" ); then
                    VDO_STAGE=$_vdo_work
                    return 0
                fi ;;
        esac
        umount "$_vdo_mount" || return 1
    done
    rmdir "$_vdo_mount" "$VDO_STAGE_ROOT"
    VDO_STAGE_ROOT=
    return 1
}

vdo_stage_valid() { # working directory returned by vdo_stage_open
    _vdo_r=${1%/disk/*}
    _vdo_tmp=$(vdo_tmp_root)
    { [ "${_vdo_r%/*}" = "$_vdo_tmp" ] || [ "${_vdo_r%/*}" = /tmp ]; } &&
        [ "$1" = "$_vdo_r/disk/.${_vdo_r##*/}" ] || return 1
    case "${_vdo_r##*/}" in vd-offline.*) ;; *) return 1 ;; esac
    [ ! -L "$_vdo_r" ] && [ "$(stat -c %u:%a "$_vdo_r")" = 0:700 ] &&
        vdo_root_dir "$_vdo_r/disk" &&
        [ -d "$1" ] && [ ! -L "$1" ] && [ "$(stat -c %u:%a "$1")" = 0:700 ]
}

vdo_stage_close() {
    [ -n "${VDO_STAGE_ROOT:-}" ] || return 0
    if [ -n "${VDO_STAGE:-}" ] && vdo_stage_valid "$VDO_STAGE"; then
        rm -rf "$VDO_STAGE"
    fi
    _vdo_mp=$(cd "$VDO_STAGE_ROOT/disk" 2>/dev/null && pwd -P)
    [ -n "$_vdo_mp" ] || _vdo_mp=$VDO_STAGE_ROOT/disk
    if awk -v p="$_vdo_mp" -v q="$VDO_STAGE_ROOT/disk" '$2 == p || $2 == q { found = 1 } END { exit !found }' /proc/mounts; then
        umount "$VDO_STAGE_ROOT/disk" || umount "$_vdo_mp" || return 1
    fi
    rmdir "$VDO_STAGE_ROOT/disk" "$VDO_STAGE_ROOT"
    VDO_STAGE_ROOT=
    VDO_STAGE=
}

vdo_family() {
    case "$(uname -r)" in
        3.*|4.1.*) printf '%s\n' legacy ;;
        4.9.*) printf '%s\n' k49 ;;
        5.*) printf '%s\n' pw6 ;;
        *) return 1 ;;
    esac
}

# Print the authenticated family, version, digests and sizes.
# The same private manifest copy is used for both verification and parsing.
vdo_release() (
    set -f
    [ -f "$1" ] && [ ! -L "$1" ] && [ -f "$2" ] && [ ! -L "$2" ] || exit 1
    command -v openssl >/dev/null 2>&1 || exit 1
    dir=$(vdo_mktemp_dir /tmp/vd-release) || exit 1
    trap 'rm -f "$dir/manifest"; rm -f "$dir/signature"; rmdir "$dir" 2>/dev/null' EXIT
    vdo_read_bounded 4096 "$dir/manifest" < "$1" && vdo_read_bounded 4096 "$dir/signature" < "$2" || exit 1
    openssl dgst -sha256 -verify "$3" -signature "$dir/signature" "$dir/manifest" >/dev/null 2>&1 || exit 1
    LC_ALL=C awk '
        NR == 1 && $0 == "veradroid-offline-v2" { format = 1 }
        NR == 2 && $0 ~ /^family=(pw6|k49|legacy)$/ { family = substr($0, 8) }
        NR == 3 && $0 ~ /^version=[0-9]+(\.[0-9]+)*$/ { version = substr($0, 9) }
        NR == 4 && $0 ~ /^bundle_sha256=[0-9a-f]+$/ && length($0) == 78 { bundle = substr($0, 15) }
        NR == 5 && $0 ~ /^bootstrap_sha256=[0-9a-f]+$/ && length($0) == 81 { bootstrap = substr($0, 18) }
        NR == 6 && $0 ~ /^bundle_bytes=[1-9][0-9]*$/ { bundle_bytes = substr($0, 14) }
        NR == 7 && $0 ~ /^bootstrap_bytes=[1-9][0-9]*$/ { bootstrap_bytes = substr($0, 17) }
        END {
            if (NR != 7 || !format || !family || !version || !bundle || !bootstrap ||
                !bundle_bytes || bundle_bytes + 0 > 2147483646 ||
                !bootstrap_bytes || bootstrap_bytes + 0 > 1048576) exit 1
            print family, version, bundle, bootstrap, bundle_bytes, bootstrap_bytes
        }
    ' "$dir/manifest"
)

vdo_load() {
    [ -f "$VDO_TRUST/release.pem" ] && [ ! -L "$VDO_TRUST/release.pem" ] || return 1
    case "$(stat -c %u:%a "$VDO_TRUST/release.pem" 2>/dev/null)" in 0:600|0:644) ;; *) return 1 ;; esac
    _vdo_rel=$(vdo_release "$1.release" "$1.release.sig" "$VDO_TRUST/release.pem") || return 1
    read -r VDO_FAMILY VDO_VERSION VDO_BUNDLE_SHA VDO_BOOTSTRAP_SHA VDO_BUNDLE_BYTES VDO_BOOTSTRAP_BYTES <<RELEASE
$_vdo_rel
RELEASE
    _vdo_fam=$(vdo_family) && [ "$VDO_FAMILY" = "$_vdo_fam" ]
}
