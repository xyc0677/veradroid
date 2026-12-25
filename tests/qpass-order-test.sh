#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Regression test for QPASS-after-IMG ordering and batched settings_apply FIFO writes:
#   display/epd.c resets qpass_ms = 300 whenever IMG <v> (v > 0) arrives while qpass_ms == 0.
#   - settings_apply() / appdisp must emit QPASS after IMG (inside epd_send_smooth) and send
#     the entire settings block in a single FIFO write (epd_send_batch).
#   - appprof_send() must emit QPASS after IMG (and send QPASS on legacy epd_scroll_lines).
set -eu
cd "$(dirname "$0")/.."
fail() { echo "FAIL: $*" >&2; exit 1; }

for f in host/pw6/boot/lib/settings.sh host/k49/boot/lib/settings.sh \
         host/pw6/boot/lib/appprof.sh host/k49/boot/lib/appprof.sh host/legacy/boot/lib/appprof.sh; do
    sh -n "$f" || fail "syntax $f"
done
cmp -s host/pw6/boot/lib/appprof.sh host/k49/boot/lib/appprof.sh || fail "k49 appprof.sh differs from pw6"
cmp -s host/pw6/boot/lib/appprof.sh host/legacy/boot/lib/appprof.sh || fail "legacy appprof.sh differs from pw6"

T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT

# 1. settings_apply() on pw6 and k49 with KFB_SMOOTH=3 (KFB_IMG=25, KFB_QPASS=0)
for h in pw6 k49; do
    D="$T/sa-$h"
    mkdir -p "$D/sys" "$D/w" "$D/x/ctl"
    echo "$h" > "$D/sys/model"
    printf 'KFB_SMOOTH=3\nKFB_QPASS=0\n' > "$D/x/ctl/settings.new"
    mkfifo "$D/x/epd.fifo"
    : > "$D/out"
    : > "$D/count"
    ( cat "$D/x/epd.fifo" > "$D/out" ) &
    rp=$!
    exec 3>"$D/x/epd.fifo"
    SYS="$D/sys" W="$D/w" X="$D/x" VD="$D" D="$D" sh -c '
        t() { :; }
        alive() { return 0; }
        lowmem_ram() { return 1; }
        lowmem() { return 1; }
        kindle_ui_mode() { echo keep; }
        rot_deg() { echo 0; }
        rotate_apply() { :; }
        dns_apply() { :; }
        . host/'"$h"'/boot/lib/settings.sh
        _orig_batch() {
            echo x >> "$D/count"
            [ -p "$X/epd.fifo" ] && alive "$W/epd.pid" || return 1
            printf "%s\n" "$1" > "$X/epd.fifo"
        }
        epd_send_batch() { _orig_batch "$1"; }
        settings_apply
    '
    exec 3>&-
    wait "$rp" || true

    batches=$(wc -l < "$D/count" | tr -d ' ')
    [ "$batches" = 1 ] || fail "$h settings_apply: expected 1 epd_send_batch call, got $batches"

    l_img=$(grep -n '^IMG 25$' "$D/out" | head -n 1 | cut -d: -f1 || true)
    l_qp=$(grep -n '^QPASS 0$' "$D/out" | head -n 1 | cut -d: -f1 || true)
    [ -n "$l_img" ] || fail "$h settings_apply: missing IMG 25 in: $(cat "$D/out")"
    [ -n "$l_qp" ] || fail "$h settings_apply: missing QPASS 0 in: $(cat "$D/out")"
    [ "$l_qp" -gt "$l_img" ] || fail "$h settings_apply: QPASS ($l_qp) before IMG ($l_img)"
    [ "$(grep -c '^QPASS ' "$D/out")" = 1 ] || fail "$h settings_apply: expected exactly 1 QPASS line"
    for cmd in SWIPEOK ANIM SET HOLD PACE IMG QPASS SCROLLWFM; do
        grep -q "^$cmd " "$D/out" || fail "$h settings_apply: missing $cmd"
    done
done

# 2. appprof_send() smooth branch (QPASS=0 and explicit QPASS=300)
for qp in 0 300; do
    D="$T/ap-$qp"
    mkdir -p "$D/sys" "$D/w" "$D/x"
    mkfifo "$D/x/epd.fifo"
    : > "$D/out"
    ( cat "$D/x/epd.fifo" > "$D/out" ) &
    rp=$!
    exec 3>"$D/x/epd.fifo"
    SYS="$D/sys" W="$D/w" X="$D/x" VD="$D" QP="$qp" sh -c '
        t() { :; }
        alive() { return 0; }
        settings_load() { KFB_SMOOTH=3; KFB_IMG=25; KFB_QPASS=$QP; KFB_CONTRAST=1.3; KFB_DITHER=3; KFB_FLASH=8; KFB_INVERT=0; KFB_MODE=1; KFB_SETTLE=50; KFB_ANIM_MODE=0; KFB_ANIM_DIR=2; KFB_ANIM_STEPS=12; KFB_ANIM_MIN=45; }
        epd_send_smooth() { :; }
        . host/pw6/boot/lib/appprof.sh
        appprof_send
    '
    exec 3>&-
    wait "$rp" || true

    l_img=$(grep -n '^IMG 25$' "$D/out" | head -n 1 | cut -d: -f1 || true)
    l_qp=$(grep -n "^QPASS $qp$" "$D/out" | head -n 1 | cut -d: -f1 || true)
    [ -n "$l_img" ] && [ -n "$l_qp" ] && [ "$l_qp" -gt "$l_img" ] || fail "appprof_send (QPASS=$qp): bad order in $(cat "$D/out")"
done

# 3. appprof_send() legacy branch (epd_scroll_lines defined, no epd_send_smooth)
D="$T/ap-legacy"
mkdir -p "$D/sys" "$D/w" "$D/x"
mkfifo "$D/x/epd.fifo"
: > "$D/out"
( cat "$D/x/epd.fifo" > "$D/out" ) &
rp=$!
exec 3>"$D/x/epd.fifo"
SYS="$D/sys" W="$D/w" X="$D/x" VD="$D" sh -c '
    t() { :; }
    alive() { return 0; }
    settings_load() { KFB_QPASS=0; KFB_CONTRAST=1.3; KFB_DITHER=3; KFB_FLASH=8; KFB_INVERT=0; KFB_MODE=0; KFB_SETTLE=40; KFB_ANIM_MODE=0; KFB_ANIM_DIR=2; KFB_ANIM_STEPS=12; KFB_ANIM_MIN=45; }
    epd_scroll_lines() { echo "SCROLLDELAY 500"; }
    . host/legacy/boot/lib/appprof.sh
    appprof_send
'
exec 3>&-
wait "$rp" || true
grep -qx 'QPASS 0' "$D/out" || fail "appprof_send legacy: missing QPASS 0 in $(cat "$D/out")"

echo "qpass-order-test: OK"
