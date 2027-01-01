#!/bin/sh
# Unit tests for FB #325: singular /mnt/base-us/font compatibility across pw6/k49/legacy
set -e
cd "$(dirname "$0")/.." || exit 2
export WEREAD_FONTS_BIND=1     # 默认关（微信读书不读这个目录），这里打开了测

T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT

for L in host/pw6/boot host/k49/boot host/legacy/boot; do
    sh -n "$L/lib/container.sh"
    (
        R="$T/rootfs-$L"
        VD="$T/vd-$L"
        FONTS="$T/fonts-$L"
        FONT="$T/font-$L"
        SYSF="$T/sysf-$L"
        mkdir -p "$R/data/media/0/WeRead/Fonts" "$VD/fonts" "$FONTS" "$FONT" "$SYSF"
        printf 'from-fonts' > "$FONTS/Same.ttf"
        printf 'from-font-same' > "$FONT/Same.ttf"
        printf 'from-font-only' > "$FONT/OnlySingular.otf"
        printf 'user-real-file' > "$R/data/media/0/WeRead/Fonts/UserOwned.ttf"
        printf 'from-font-owned' > "$FONT/UserOwned.ttf"

        : > "$T/mounts"
        mount() {
            if [ "$1" = "--bind" ]; then
                echo "$2 -> $3" >> "$T/mounts"
                cp -f "$2" "$3"
                return 0
            fi
            return 0
        }
        weread_font_mounted() { grep -qF " -> $1" "$T/mounts" 2>/dev/null; }

        . "$L/lib/container.sh"
        VD_USER_FONTS_DIR="$FONTS" VD_USER_FONT_ALT_DIR="$FONT" VD_SYS_FONTS_DIR="$SYSF" weread_fonts_bind

        [ "$(cat "$R/data/media/0/WeRead/Fonts/Same.ttf")" = "from-fonts" ] || { echo "FAIL ($L): /fonts did not win"; exit 1; }
        [ "$(cat "$R/data/media/0/WeRead/Fonts/OnlySingular.otf")" = "from-font-only" ] || { echo "FAIL ($L): OnlySingular.otf not bound"; exit 1; }
        [ "$(cat "$R/data/media/0/WeRead/Fonts/UserOwned.ttf")" = "user-real-file" ] || { echo "FAIL ($L): UserOwned.ttf overwritten"; exit 1; }

        rm -rf "$R/data/media/0/WeRead/Fonts"/* "$T/mounts" "$T/font-link"; : > "$T/mounts"
        ln -s "$FONT" "$T/font-link"
        VD_USER_FONTS_DIR="$T/no1" VD_USER_FONT_ALT_DIR="$T/font-link" VD_SYS_FONTS_DIR="$T/no2" weread_fonts_bind
        [ ! -s "$T/mounts" ] || { echo "FAIL ($L): symlink /font not ignored"; exit 1; }

        [ "$(sysfont_host /data/media/0/KindleUserFont/MyFont.ttf)" = "/mnt/base-us/font/MyFont.ttf" ] || { echo "FAIL ($L): sysfont_host"; exit 1; }
    )
    grep -q 'elif \[ -d /mnt/base-us/font \]' "$L/lib/container.sh" || { echo "FAIL ($L): run_in_ns missing /mnt/base-us/font"; exit 1; }
    echo "ok $L"
done
echo "PASS font-singular"
