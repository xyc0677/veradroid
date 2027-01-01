#!/bin/sh
# #487: 完整版微信读书直接列出 Kindle 系统原生字体（host/{pw6,k49,legacy}）
set -eu
export WEREAD_FONTS_BIND=1     # 默认关（微信读书不读这个目录），这里打开了测

ROOT=$(cd "$(dirname "$0")/.." && pwd)
PASS=0; FAIL=0
ok()  { PASS=$((PASS + 1)); printf '  ok  %s\n' "$1"; }
bad() { FAIL=$((FAIL + 1)); printf '  FAIL %s\n' "$1" >&2; }

for h in pw6 k49 legacy; do
    sh -n "$ROOT/host/$h/boot/lib/container.sh" && ok "$h container.sh sh -n" || bad "$h container.sh sh -n"
    sh -n "$ROOT/host/$h/boot/stop.sh" && ok "$h stop.sh sh -n" || bad "$h stop.sh sh -n"
done

T=$(mktemp -d "${TMPDIR:-/tmp}/weread-fonts-test.XXXXXX")
trap 'rm -rf "$T"' EXIT

run_arch_test() {
    arch=$1
    sub="$T/$arch"
    mkdir -p "$sub/rootfs/data/media/0/WeRead/Fonts/KindleFonts" "$sub/sysfonts" "$sub/userfonts"
    R="$sub/rootfs"
    VD="$sub/vd"
    SYS="$sub/sys"
    W="$sub/w"
    VD_SYS_FONTS_DIR="$sub/sysfonts"
    VD_USER_FONTS_DIR="$sub/userfonts"
    VD_MOUNTS="$sub/mounts"
    VD_DL_FONTS_DIR="$sub/nodl"
    MOUNT_LOG="$sub/mount.log"
    : > "$VD_MOUNTS"
    : > "$MOUNT_LOG"

    # Kindle 系统原生字体样本（包含常见中英常规体、字重变体、外文/符号、隐藏、空文件、非字体）
    for f in \
        STSongMedium.ttf STSongBold.ttf STHeitiMedium.ttf STKaitiMedium.ttf \
        MYingHeiSMedium.ttf NotoSerifCJK-Regular.ttc \
        Bookerly-Regular.ttf Bookerly-Bold.ttf Bookerly-Italic.ttf BookerlyDisplay-Bold.ttf \
        Baskerville-Regular.ttf AmazonEmber_Rg.ttf AmazonEmber_Bd.ttf Caecilia_LT_65_Medium.ttf \
        Code2000.ttf NotoSansArabic-Regular.ttf .STSongHidden.ttf fonts.dir; do
        printf 'sys-%s\n' "$f" > "$VD_SYS_FONTS_DIR/$f"
    done
    : > "$VD_SYS_FONTS_DIR/STYuanMedium.ttf"   # 0 字节无效文件应跳过

    # 场景 A：无用户字体目录，仅系统字体
    rm -rf "$VD_USER_FONTS_DIR"
    # 预先放一份用户自己拷入的实体字体 + 残留 0 字节占位 + 残留软链
    printf 'user-direct-copy-bookerly\n' > "$R/data/media/0/WeRead/Fonts/Bookerly-Regular.ttf"
    : > "$R/data/media/0/WeRead/Fonts/stale_empty.ttf"
    ln -s /nonexistent "$R/data/media/0/WeRead/Fonts/stale_link.ttf"

    (
        # shellcheck disable=SC1090
        . "$ROOT/host/$arch/boot/lib/container.sh"
        mount() {
            if [ "$1" = "--bind" ]; then
                _s=$2; _d=$3
                printf 'BIND %s -> %s\n' "$_s" "$_d" >> "$MOUNT_LOG"
                cp "$_s" "$_d"
                _esc=$(printf '%s' "$_d" | sed 's/ /\\040/g')
                printf '/dev/loop0 %s ext4 rw 0 0\n' "$_esc" >> "$VD_MOUNTS"
                return 0
            elif [ "$1" = "-o" ] && [ "$2" = "remount,ro,bind" ]; then
                printf 'RO %s\n' "$3" >> "$MOUNT_LOG"
                return 0
            fi
            return 1
        }
        weread_fonts_bind
    )

    grep -q "BIND $VD_SYS_FONTS_DIR/STSongMedium.ttf -> $R/data/media/0/WeRead/Fonts/STSongMedium.ttf" "$MOUNT_LOG" \
        && ok "$arch: sys STSongMedium bound" || bad "$arch: sys STSongMedium not bound"
    grep -q "RO $R/data/media/0/WeRead/Fonts/STSongMedium.ttf" "$MOUNT_LOG" \
        && ok "$arch: sys STSongMedium remounted ro" || bad "$arch: sys STSongMedium not ro"
    grep -q "BIND $VD_SYS_FONTS_DIR/STHeitiMedium.ttf ->" "$MOUNT_LOG" \
        && ok "$arch: sys STHeitiMedium bound" || bad "$arch: sys STHeitiMedium not bound"
    grep -q "BIND $VD_SYS_FONTS_DIR/STKaitiMedium.ttf ->" "$MOUNT_LOG" \
        && ok "$arch: sys STKaitiMedium bound" || bad "$arch: sys STKaitiMedium not bound"
    grep -q "BIND $VD_SYS_FONTS_DIR/MYingHeiSMedium.ttf ->" "$MOUNT_LOG" \
        && ok "$arch: sys MYingHeiSMedium bound" || bad "$arch: sys MYingHeiSMedium not bound"
    grep -q "BIND $VD_SYS_FONTS_DIR/NotoSerifCJK-Regular.ttc ->" "$MOUNT_LOG" \
        && ok "$arch: sys NotoSerifCJK .ttc bound" || bad "$arch: sys NotoSerifCJK .ttc not bound"
    grep -q "BIND $VD_SYS_FONTS_DIR/Baskerville-Regular.ttf ->" "$MOUNT_LOG" \
        && ok "$arch: sys Baskerville-Regular bound" || bad "$arch: sys Baskerville-Regular not bound"
    grep -q "BIND $VD_SYS_FONTS_DIR/AmazonEmber_Rg.ttf ->" "$MOUNT_LOG" \
        && ok "$arch: sys AmazonEmber_Rg bound" || bad "$arch: sys AmazonEmber_Rg not bound"
    grep -q "BIND $VD_SYS_FONTS_DIR/Caecilia_LT_65_Medium.ttf ->" "$MOUNT_LOG" \
        && ok "$arch: sys Caecilia bound" || bad "$arch: sys Caecilia not bound"

    # 排除项：粗体/斜体/符号/外文/隐藏/空文件/非字体
    for excl in STSongBold.ttf Bookerly-Bold.ttf Bookerly-Italic.ttf BookerlyDisplay-Bold.ttf \
                AmazonEmber_Bd.ttf Code2000.ttf NotoSansArabic-Regular.ttf .STSongHidden.ttf \
                fonts.dir STYuanMedium.ttf; do
        if grep -q "$excl" "$MOUNT_LOG"; then
            bad "$arch: excluded file unexpectedly bound: $excl"
        else
            ok "$arch: excluded $excl"
        fi
    done

    # 用户实体字体 Bookerly-Regular.ttf 不被覆盖，内容完好
    if grep -q "Bookerly-Regular.ttf" "$MOUNT_LOG"; then
        bad "$arch: user direct font Bookerly-Regular.ttf was overwritten"
    elif [ "$(cat "$R/data/media/0/WeRead/Fonts/Bookerly-Regular.ttf")" = "user-direct-copy-bookerly" ]; then
        ok "$arch: user direct font preserved"
    else
        bad "$arch: user direct font corrupted"
    fi

    # 残留空文件与软链被清理，子目录保留
    [ ! -e "$R/data/media/0/WeRead/Fonts/stale_empty.ttf" ] && [ ! -L "$R/data/media/0/WeRead/Fonts/stale_link.ttf" ] && [ -d "$R/data/media/0/WeRead/Fonts/KindleFonts" ] \
        && ok "$arch: stale placeholders cleaned, subdirs kept" || bad "$arch: stale cleanup failed"

    # 场景 B：/mnt/base-us/fonts 与 /usr/java/lib/fonts 同时存在，同名用户优先，支持空格文件名
    rm -rf "$R/data/media/0/WeRead/Fonts"
    mkdir -p "$R/data/media/0/WeRead/Fonts" "$VD_USER_FONTS_DIR"
    : > "$VD_MOUNTS"
    : > "$MOUNT_LOG"
    printf 'user-override-stsong\n' > "$VD_USER_FONTS_DIR/STSongMedium.ttf"
    printf 'user-space-font\n' > "$VD_USER_FONTS_DIR/My Font.otf"
    printf 'user-hidden\n' > "$VD_USER_FONTS_DIR/.hidden.ttf"

    (
        # shellcheck disable=SC1090
        . "$ROOT/host/$arch/boot/lib/container.sh"
        mount() {
            if [ "$1" = "--bind" ]; then
                _s=$2; _d=$3
                printf 'BIND %s -> %s\n' "$_s" "$_d" >> "$MOUNT_LOG"
                cp "$_s" "$_d"
                _esc=$(printf '%s' "$_d" | sed 's/ /\\040/g')
                printf '/dev/loop0 %s ext4 rw 0 0\n' "$_esc" >> "$VD_MOUNTS"
                return 0
            elif [ "$1" = "-o" ] && [ "$2" = "remount,ro,bind" ]; then
                printf 'RO %s\n' "$3" >> "$MOUNT_LOG"
                return 0
            fi
            return 1
        }
        weread_fonts_bind
        # 再跑一次确认幂等（带空格文件名已被 weread_font_mounted 识别，不重复 bind）
        weread_fonts_bind
    )

    if [ "$(cat "$R/data/media/0/WeRead/Fonts/STSongMedium.ttf")" = "user-override-stsong" ] &&
       ! grep -q "BIND $VD_SYS_FONTS_DIR/STSongMedium.ttf" "$MOUNT_LOG"; then
        ok "$arch: user font takes precedence over sys font"
    else
        bad "$arch: user font precedence failed"
    fi
    if [ "$(grep -c "My Font.otf" "$MOUNT_LOG")" = "2" ]; then
        ok "$arch: spaced font bound once (BIND+RO) and idempotent"
    else
        bad "$arch: spaced font bind count unexpected: $(grep -c "My Font.otf" "$MOUNT_LOG" || true)"
    fi
    if grep -q "\.hidden\.ttf" "$MOUNT_LOG"; then
        bad "$arch: hidden user font unexpectedly bound"
    else
        ok "$arch: hidden user font excluded"
    fi

    # 场景 C（#666）：Kindle 里另外下载的字体包（/var/local/font/mnt/<语言>_font/fonts）：圆体、楷体接进来，粗体不接；
    # 系统目录里已经有同名文件时不重复接；目录是软链的不进
    rm -rf "$R/data/media/0/WeRead/Fonts"
    mkdir -p "$R/data/media/0/WeRead/Fonts" "$sub/dl/zh-Hans_font/fonts" "$sub/dl/ja_font/fonts" "$sub/dl-evil/fonts"
    rm -rf "$VD_USER_FONTS_DIR"
    : > "$VD_MOUNTS"
    : > "$MOUNT_LOG"
    for f in STYuanMedium.ttf STYuanBold.ttf STKaiMedium.ttf STKaiBold.ttf STSongMedium.ttf readme.txt; do printf 'dl-%s\n' "$f" > "$sub/dl/zh-Hans_font/fonts/$f"; done
    printf 'dl-ja\n' > "$sub/dl/ja_font/fonts/TBGothicMed.ttf"
    printf 'evil\n' > "$sub/dl-evil/fonts/STFangsongMedium.ttf"
    ln -s "$sub/dl-evil" "$sub/dl/evil_font" 2>/dev/null || true          # 挂载点那一层是软链（里面有真的 fonts 目录）
    mkdir -p "$sub/dl/link_font" "$sub/dl-evil2"; printf 'evil2\n' > "$sub/dl-evil2/STFangsongMedium.ttf"
    ln -s "$sub/dl-evil2" "$sub/dl/link_font/fonts" 2>/dev/null || true   # fonts 本身是软链
    (
        VD_DL_FONTS_DIR="$sub/dl"
        # shellcheck disable=SC1090
        . "$ROOT/host/$arch/boot/lib/container.sh"
        mount() {
            if [ "$1" = "--bind" ]; then
                _s=$2; _d=$3
                printf 'BIND %s -> %s\n' "$_s" "$_d" >> "$MOUNT_LOG"
                cp "$_s" "$_d"
                _esc=$(printf '%s' "$_d" | sed 's/ /\\040/g')
                printf '/dev/loop0 %s ext4 rw 0 0\n' "$_esc" >> "$VD_MOUNTS"
                return 0
            elif [ "$1" = "-o" ] && [ "$2" = "remount,ro,bind" ]; then
                printf 'RO %s\n' "$3" >> "$MOUNT_LOG"
                return 0
            fi
            return 1
        }
        weread_fonts_bind
        weread_fonts_bind
    )
    grep -q "BIND $sub/dl/zh-Hans_font/fonts/STYuanMedium.ttf -> $R/data/media/0/WeRead/Fonts/STYuanMedium.ttf" "$MOUNT_LOG" \
        && grep -q "BIND $sub/dl/zh-Hans_font/fonts/STKaiMedium.ttf ->" "$MOUNT_LOG" \
        && ok "$arch: downloaded font pack: STYuanMedium / STKaiMedium bound" || bad "$arch: downloaded font pack fonts not bound"
    [ "$(grep -c "BIND $sub/dl/zh-Hans_font/fonts/STYuanMedium.ttf" "$MOUNT_LOG")" = 1 ] \
        && ok "$arch: downloaded font bound once (idempotent)" || bad "$arch: downloaded font bind count unexpected"
    if grep -q "STYuanBold\|STKaiBold\|readme.txt\|TBGothicMed\|dl-evil\|evil_font\|link_font\|STFangsong" "$MOUNT_LOG"; then
        bad "$arch: downloaded font pack: bold / non-font / non-CJK-list / symlinked dir unexpectedly bound"
    else
        ok "$arch: downloaded font pack: bold, non-font, other names and symlinked dirs excluded"
    fi
    if grep -q "BIND $sub/dl/zh-Hans_font/fonts/STSongMedium.ttf" "$MOUNT_LOG"; then
        bad "$arch: a font already taken from the system directory was bound again from the pack"
    else
        ok "$arch: system font of the same name wins over the pack"
    fi
    grep -q "BIND $VD_SYS_FONTS_DIR/Baskerville-Regular.ttf ->" "$MOUNT_LOG" \
        && ok "$arch: latin system fonts still bound after the pack" || bad "$arch: latin system fonts missing after the pack"

    # stop.sh 检查：包含 WeRead/Fonts 的 umount 和 0 字节占位清理
    # 场景 D（#810 #811）：用户字体多于 16 个、名字带空格、放在子文件夹、字体商店下载的，都要接进去；超过上限写一行日志
    rm -rf "$R/data/media/0/WeRead/Fonts"; mkdir -p "$R/data/media/0/WeRead/Fonts" "$sub/uf/手写" "$sub/store"
    : > "$VD_MOUNTS"; : > "$MOUNT_LOG"
    i=1; while [ $i -le 20 ]; do printf 'u%s\n' $i > "$sub/uf/font $i.ttf"; i=$((i + 1)); done
    printf 'last\n' > "$sub/uf/琪-立夏黑8.ttf"; printf 'sub\n' > "$sub/uf/手写/手写体.otf"; printf 'x\n' > "$sub/uf/手写/说明.txt"
    printf 'store\n' > "$sub/store/LXGWWenKai.ttf"
    for max in 64 5; do
        (
            VD_USER_FONTS_DIR="$sub/uf"; VD_STORE_FONTS_DIR="$sub/store"; WEREAD_FONT_MAX=$max
            # shellcheck disable=SC1090
            . "$ROOT/host/$arch/boot/lib/container.sh"
            t() { echo "$*" >> "$sub/t.$max"; }
            mount() { [ "$1" = "--bind" ] && { printf 'BIND %s -> %s\n' "$2" "$3" >> "$MOUNT_LOG.$max"; cp "$2" "$3"; }; return 0; }
            : > "$MOUNT_LOG.$max"; : > "$sub/t.$max"
            weread_fonts_bind
        )
        rm -f "$R/data/media/0/WeRead/Fonts"/*
    done
    [ "$(grep -c "BIND $sub/uf/font " "$MOUNT_LOG.64")" = 20 ] && grep -q "uf/琪-立夏黑8.ttf -> " "$MOUNT_LOG.64" \
        && ok "$arch: more than 16 user fonts all bound" || bad "$arch: user fonts beyond 16 missing"
    grep -q "Fonts/手写体.otf" "$MOUNT_LOG.64" && ! grep -q "说明.txt" "$MOUNT_LOG.64" \
        && ok "$arch: fonts one folder down bound" || bad "$arch: fonts in a subfolder not bound"
    grep -q "BIND $sub/store/LXGWWenKai.ttf" "$MOUNT_LOG.64" && [ ! -s "$sub/t.64" ] \
        && ok "$arch: font store downloads bound, no limit note" || bad "$arch: font store downloads not bound"
    [ "$(grep -c "BIND $sub/uf/\|BIND $sub/store/" "$MOUNT_LOG.5")" = 5 ] && [ "$(grep -c 'more than 5 user fonts' "$sub/t.5")" = 1 ] \
        && ok "$arch: limit respected and logged once" || bad "$arch: limit / log wrong"

    grep -q '/data\\/media\\/0\\/WeRead\\/Fonts\\/' "$ROOT/host/$arch/boot/stop.sh" \
        && ok "$arch: stop.sh unmounts WeRead/Fonts" || bad "$arch: stop.sh missing WeRead/Fonts umount"
    grep -q 'WeRead/Fonts"\/\*' "$ROOT/host/$arch/boot/stop.sh" \
        && ok "$arch: stop.sh cleans empty placeholders" || bad "$arch: stop.sh missing placeholder cleanup"
}

for h in pw6 k49 legacy; do
    run_arch_test "$h"
done

printf '\nResults: %d passed, %d failed\n' "$PASS" "$FAIL"
[ "$FAIL" -eq 0 ]
