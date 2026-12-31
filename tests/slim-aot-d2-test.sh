#!/bin/sh
# Unit tests for slim_seed_aot -2 install dir handling across pw6/k49/legacy
set -e
cd "$(dirname "$0")/.." || exit 2

T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT

BIN="$T/bin"
mkdir -p "$BIN"
if ! command -v sha256sum >/dev/null 2>&1; then
    cat > "$BIN/sha256sum" <<'EOF'
#!/bin/sh
shasum -a 256 "$@"
EOF
    chmod +x "$BIN/sha256sum"
    PATH="$BIN:$PATH"; export PATH
fi

for L in host/pw6/boot host/k49/boot host/legacy/boot; do
    sh -n "$L/lib/slim.sh" || { echo "FAIL: sh -n $L/lib/slim.sh"; exit 1; }
    (
        R="$T/rootfs-$L"
        SYS="$T/sys-$L"
        W="$T/w-$L"
        mkdir -p "$R/system/framework/arm" "$R/system/etc/veradroid/aot/com.tencent.weread.eink" "$SYS/data/app" "$W"
        printf 'boot-art-content' > "$R/system/framework/arm/boot.art"
        BOOT_SHA=$(sha256sum "$R/system/framework/arm/boot.art" | awk '{print tolower($1)}')
        LOGF="$T/log.txt"
        t() { echo "$*" >> "$LOGF"; }
        . "$L/lib/slim.sh"

        mkdir -p "$SYS/data/app/com.tencent.weread.eink-2"
        printf 'apk-v2-content' > "$SYS/data/app/com.tencent.weread.eink-2/base.apk"
        APK_SHA=$(sha256sum "$SYS/data/app/com.tencent.weread.eink-2/base.apk" | awk '{print tolower($1)}')

        mkdir -p "$R/system/etc/veradroid/aot/com.tencent.weread.eink/d2"
        printf 'd1-odex' > "$R/system/etc/veradroid/aot/com.tencent.weread.eink/base.odex"
        printf 'd1-art'  > "$R/system/etc/veradroid/aot/com.tencent.weread.eink/base.art"
        printf 'apk_sha256=%s\nboot_art_sha256=%s\n' "$APK_SHA" "$BOOT_SHA" > "$R/system/etc/veradroid/aot/com.tencent.weread.eink/meta.txt"
        printf 'd2-odex-payload' > "$R/system/etc/veradroid/aot/com.tencent.weread.eink/d2/base.odex"
        printf 'd2-art-payload'  > "$R/system/etc/veradroid/aot/com.tencent.weread.eink/d2/base.art"
        printf 'apk_sha256=%s\nboot_art_sha256=%s\n' "$APK_SHA" "$BOOT_SHA" > "$R/system/etc/veradroid/aot/com.tencent.weread.eink/d2/meta.txt"

        : > "$LOGF"
        slim_seed_aot
        [ "$(cat "$SYS/data/app/com.tencent.weread.eink-2/oat/arm/base.odex")" = "d2-odex-payload" ] || { echo "FAIL ($L): case 1"; exit 1; }

        rm -rf "$R/system/etc/veradroid/aot/com.tencent.weread.eink/d2"
        printf 'header\0compiler-filter\0speed-profile\0tail' > "$SYS/data/app/com.tencent.weread.eink-2/oat/arm/base.odex"
        printf 'art-ok' > "$SYS/data/app/com.tencent.weread.eink-2/oat/arm/base.art"
        : > "$LOGF"
        slim_seed_aot
        [ ! -s "$LOGF" ] || { echo "FAIL ($L): case 2 got $(cat "$LOGF")"; exit 1; }

        rm -rf "$SYS/data/app/com.tencent.weread.eink-2/oat"
        : > "$LOGF"
        slim_seed_aot
        [ ! -e "$SYS/data/app/com.tencent.weread.eink-2/oat/arm/base.odex" ] || { echo "FAIL ($L): case 3"; exit 1; }
        grep -q "no offline -2 seed; cloud AOT will handle -2" "$LOGF" || { echo "FAIL ($L): case 3 log"; exit 1; }
    )
    echo "ok $L"
done
echo "PASS slim-aot-d2"
