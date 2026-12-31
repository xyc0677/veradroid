#!/bin/sh
# Unit tests for TOPIC #90: LIVE_COVER=0 removes livecover.png and covers_apply restores icon from VeraDroid-Launch.sh when .orig is missing
set -e
cd "$(dirname "$0")/.." || exit 2

T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT

ORIG_ICON="# Icon: data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
LIVE_ICON="# Icon: data:image/png;base64,LIVECOVERDATA1234567890123456789012345678901234567890"

for L in host/pw6/boot host/k49/boot host/legacy/boot; do
    sh -n "$L/lib/framework.sh" "$L/lib/settings.sh"
    grep -q '\[ "\${LIVE_COVER:-1}" = 0 \] && rm -f "\$SYS/livecover\.png"' "$L/lib/settings.sh" \
        || { echo "FAIL ($L): settings.sh missing LIVE_COVER=0 livecover.png cleanup"; exit 1; }

    # Rewrite hardcoded /mnt/us/documents and /mnt/base-us/veradroid/covers in covers_apply to temp dir and run
    D="$T/d-$L"; VD="$T/vd-$L"; SYS="$T/sys-$L"; W="$T/w-$L"
    mkdir -p "$D/documents" "$VD/covers" "$SYS" "$W"
    LAUNCH_ENTRY="$D/documents/VeraDroid-Launch.sh"
    cat > "$VD/VeraDroid-Launch.sh" <<EOF
#!/bin/sh
# Name: VeraDroid
$ORIG_ICON
echo launch
EOF
    cat > "$LAUNCH_ENTRY" <<EOF
#!/bin/sh
# Name: VeraDroid
$LIVE_ICON
echo launch
EOF
    sed -n '/^covers_apply() {/,/^}/p' "$L/lib/framework.sh" \
        | sed -e "s#/mnt/us/documents#$D/documents#g" -e "s#/mnt/base-us/veradroid/covers#$VD/covers#g" > "$T/ca.sh"

    # Case 1: .orig missing, livecover.png gone -> restores original icon from $VD/VeraDroid-Launch.sh
    (
        VD="$VD"; SYS="$SYS"; W="$W"; LAUNCH_ENTRY="$LAUNCH_ENTRY"
        : > "$T/rescan"
        t() { :; }
        fw_rescan_one() { echo "$1" >> "$T/rescan"; }
        . "$T/ca.sh"
        covers_apply
    )
    grep -qxF "$ORIG_ICON" "$LAUNCH_ENTRY" || { echo "FAIL ($L): covers_apply did not restore icon from template"; exit 1; }
    grep -qxF "$LAUNCH_ENTRY" "$T/rescan" || { echo "FAIL ($L): covers_apply did not call fw_rescan_one"; exit 1; }

    # Case 2: already restored -> idempotent, no second rescan
    : > "$T/rescan"
    (
        VD="$VD"; SYS="$SYS"; W="$W"; LAUNCH_ENTRY="$LAUNCH_ENTRY"
        t() { :; }
        fw_rescan_one() { echo "$1" >> "$T/rescan"; }
        . "$T/ca.sh"
        covers_apply
    )
    [ ! -s "$T/rescan" ] || { echo "FAIL ($L): covers_apply rewrote already-restored entry"; exit 1; }

    echo "ok $L"
done
echo "PASS livecover-restore"
