#!/bin/sh
# R60 / #460 #461（Kindle Scribe Colorsoft：进 Android 后屏幕很暗、调不动）：KS3 / KSC 四通道前光按 Kindle 自己的灯光表换算。
# 用户诊断包（user-device）：light=16 warmth=11 时 bl0/bl3=853、bl1/bl2=626；同一台在 Kindle 里
# （12-14 的诊断包）是 bl0=1317 / bl1=1320 = LUT_PoX.ini 第 16 档色温 7。旧换算最大档冷光只有 1279、暖光 938。
# 夹具 tests/fixtures/ksc-lut/ 是 KSC 5.20.3 rootfs 里 /usr/share/lut/ 的三份表（PoX 和两份别的 LED 批次）。
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
F=host/pw6/boot/lib/framework.sh
C=host/pw6/boot/lib/cmd.sh
awk '/^# ---- KS3 \/ KSC 四通道前光/{p=1} /^framework_stop\(\)/{p=0} p' $F > $T/fpl.sh
awk '/^fl_fp9967_apply\(\)/,/^}/' $C > $T/apply.sh
grep -q '^fpl_kindle_save()' $T/fpl.sh || fail "fpl functions not found in framework.sh"
grep -q '^fl_fp9967_apply()' $T/apply.sh || fail "fl_fp9967_apply not found in cmd.sh"
# framework_stop 记、framework_start 写回
awk '/^framework_stop\(\)/,/^}/' $F | grep -q '^    fpl_kindle_save' || fail "framework_stop does not save the kindle frontlight"
awk '/^framework_start\(\)/,/^}/' $F | grep -q '^    fpl_kindle_restore' || fail "framework_start does not restore the kindle frontlight"
grep -q 'fpl_mix ' $C || fail "cmd.sh fl_fp9967_apply does not use fpl_mix"
grep -q 'fl.kindle' host/pw6/boot/lib/watchdog.sh || fail "diag does not record the saved kindle frontlight"

mkbl() { # 假的 sysfs：四个通道，值 $1 $2 $3 $4
    rm -rf $T/bl; i=0
    for v in "$@"; do mkdir -p $T/bl/fp9967-bl$i; echo 2047 > $T/bl/fp9967-bl$i/max_brightness; echo $v > $T/bl/fp9967-bl$i/brightness; i=$((i + 1)); done
}
bl() { echo "$(cat $T/bl/fp9967-bl0/brightness) $(cat $T/bl/fp9967-bl1/brightness) $(cat $T/bl/fp9967-bl2/brightness) $(cat $T/bl/fp9967-bl3/brightness)"; }
run() { # 在干净的 sh 里载入两段函数后执行 $1（LUT 目录 $LUTD，型号 $MOD）
    rm -rf $T/w; mkdir -p $T/w $T/sys; [ -n "$KEEPSYS" ] || rm -f $T/sys/fl.lut
    W=$T/w SYS=$T/sys MODEL_ID=${MOD:-ksc} FPL_BL_DIR=$T/bl FPL_LUT_DIR=$LUTD sh -c 't() { echo "LOG $*" >> "$W/log"; }; . '$T'/fpl.sh; . '$T'/apply.sh; '"$1"
}
runkeep() { W=$T/w SYS=$T/sys MODEL_ID=${MOD:-ksc} FPL_BL_DIR=$T/bl FPL_LUT_DIR=$LUTD sh -c 't() { echo "LOG $*" >> "$W/log"; }; . '$T'/fpl.sh; . '$T'/apply.sh; '"$1"; }
old() { # 旧换算（修之前的 fl_fp9967_apply）：档位 $1 色温 $2 → "冷 暖"
    tot=$(( ($1 * 2047 + 12) / 24 )); cw=$(( 24 - ($2 * 20 / 24) ))
    echo "$(( (tot * cw + 12) / 24 )) $(( (tot * $2 + 12) / 24 ))"
}
set -- $(old 16 11); [ "$1 $2" = "853 626" ] || fail "old formula model does not reproduce the user's diag (853 626): $1 $2"
set -- $(old 24 11); [ "$1" = 1279 ] || fail "old formula model: max level cool should be 1279, got $1"

# ---- 1. 有灯光表（KSC）----
LUTD=$PWD/tests/fixtures/ksc-lut
# Kindle 里第 16 档色温 7（用户 12-14 诊断包 / 另一台 KSC 056304008B 的 powerd 读数 flIntensity=16 currentAmberLevel=7）
mkbl 1317 1320 1320 1317
out=$(run 'fpl_lut_match 1317 1320; echo; fpl_kindle_save; wait; cat $W/fl.kindle $W/fl.lut $W/fp9967.logical $SYS/fl.lut')
echo "$out" | head -1 | grep -q 'LUT_PoX.ini 16 7$' || fail "kindle 1317/1320 should match LUT_PoX level 16 warmth 7: $out"
echo "$out" | grep -qx '1317 1320 1320 1317' || fail "fl.kindle not recorded: $out"
echo "$out" | grep -qx '16 7' || fail "android should start at the kindle level 16 warmth 7: $out"
[ "$(echo "$out" | grep -c 'LUT_PoX.ini$')" -ge 2 ] || fail "fl.lut / \$SYS/fl.lut not written: $out"
[ "$(bl)" = "1317 1320 1320 1317" ] || fail "save must not touch the hardware: $(bl)"
# 用户的色温 11：最大档 = Kindle 自己第 24 档（冷 1676 / 暖 1779），≥ Kindle 第 16 档的 1317，比旧换算（1279 / 938）亮
out=$(runkeep 'fl_fp9967_apply 24 24 11; bl() { :; }; echo "$_fw_c $_fw_a"')
set -- $(bl)
[ "$1 $2 $3 $4" = "1676 1779 1779 1676" ] || fail "level 24 warmth 11 should be the kindle table value 1676/1779, got $*"
[ "$1" -ge 1317 ] || fail "max level cool $1 is below kindle level 16 (1317)"
[ "$1" -gt 1279 ] && [ "$2" -gt 938 ] || fail "max level not brighter than the old formula: $*"
[ "$(cat $T/w/fp9967.logical)" = "24 11" ] || fail "logical not recorded: $(cat $T/w/fp9967.logical)"
# 用户实际停在的第 16 档：1258 / 1361（旧 853 / 626）
runkeep 'fl_fp9967_apply 16 24 11'; set -- $(bl)
[ "$1 $2" = "1258 1361" ] || fail "level 16 warmth 11 should be 1258/1361, got $*"
# 最大档冷光不低于 Kindle 最大档（任意色温都等于表值）；每个色温下档位越高两组都不变暗；任一格总亮度不低于旧换算
w=0
while [ $w -le 24 ]; do
    pc=0; pa=0; l=1
    out=$(runkeep 'l=1; while [ $l -le 24 ]; do fl_fp9967_apply $l 24 '$w'; echo "$l $(cat $FPL_BL_DIR/fp9967-bl0/brightness) $(cat $FPL_BL_DIR/fp9967-bl1/brightness)"; l=$((l + 1)); done')
    echo "$out" | while read -r l c a; do
        [ "$c" -ge "$pc" ] && [ "$a" -ge "$pa" ] || { echo "warmth $w level $l: $c/$a darker than level $((l - 1)) $pc/$pa"; exit 1; }
        set -- $(old $l $w)
        [ $((c + a)) -ge $(($1 + $2)) ] || { echo "warmth $w level $l: $c+$a below old $1+$2"; exit 1; }
        pc=$c; pa=$a
    done || fail "LUT curve check failed"
    w=$((w + 1))
done
# 0 档：四通道全灭
runkeep 'fl_fp9967_apply 0 24 11'; [ "$(bl)" = "0 0 0 0" ] || fail "level 0 must switch all channels off: $(bl)"
# 回 Kindle：写回原值，记录清掉
runkeep 'fpl_kindle_restore'
[ "$(bl)" = "1317 1320 1320 1317" ] || fail "kindle values not restored: $(bl)"
[ -f $T/w/fl.kindle ] || [ -f $T/w/fp9967.logical ] && fail "fl.kindle / logical left after restore"
# 认出过表（$SYS/fl.lut）以后：同步只查那一份，不起后台
mkbl 1317 1320 1320 1317
out=$(KEEPSYS=1 run 'echo '$PWD'/tests/fixtures/ksc-lut/LUT_PoX.ini > $SYS/fl.lut; fpl_kindle_save; cat $W/fp9967.logical $W/fl.lut')
echo "$out" | grep -qx '16 7' && echo "$out" | grep -q 'LUT_PoX.ini$' || fail "cached table: not identified synchronously: $out"
# 认出过的表对不上（夜间模式等）：不全扫，留估计值
out=$(KEEPSYS=1 run 'echo '$PWD'/tests/fixtures/ksc-lut/LUT_OgX.ini > $SYS/fl.lut; fpl_kindle_save; cat $W/fp9967.logical; cat $W/log')
echo "$out" | grep -qx '17 12' && echo "$out" | grep -q 'only checked LUT_OgX.ini' || fail "cached table mismatch: $out"
# 第一次后台扫表期间桌面已经调过亮度：扫完不覆盖用户的档位
out=$(run 'fpl_kindle_save; echo "20 5" > $W/fp9967.logical; wait; cat $W/fp9967.logical $W/fl.lut')
echo "$out" | grep -qx '20 5' && echo "$out" | grep -q 'LUT_PoX.ini$' || fail "background identify overwrote the user's level: $out"
# 上次认出的表优先、别的批次的表不抢（OgX / AhX 第 16 档色温 7 不是 1317/1320）
mkbl 1258 1361 1361 1258
out=$(run 'fpl_kindle_save; wait; cat $W/fl.lut $W/fp9967.logical')
echo "$out" | grep -q 'LUT_PoX.ini' && echo "$out" | grep -qx '16 11' || fail "1258/1361 should be PoX level 16 warmth 11: $out"
# Kindle 前光关着（全 0）：认不出，但 Android 仍用表（上次的 / PoX）
mkbl 0 0 0 0
out=$(run 'fpl_kindle_save; wait; cat $W/fp9967.logical; fpl_lut_file')
echo "$out" | grep -qx '0 12' || fail "light off: logical should be level 0: $out"
echo "$out" | grep -q 'LUT_PoX.ini$' || fail "light off: should still use a table: $out"
# Windows 换行的表也能读
mkdir -p $T/crlf; sed 's/$/\r/' tests/fixtures/ksc-lut/LUT_PoX.ini > $T/crlf/LUT_PoX.ini
LUTD=$T/crlf; mkbl 1317 1320 1320 1317
out=$(run 'fpl_kindle_save; wait; cat $W/fp9967.logical; fl_fp9967_apply 24 24 11')
echo "$out" | grep -qx '16 7' && [ "$(bl)" = "1676 1779 1779 1676" ] || fail "CRLF table not read: $out / $(bl)"

# ---- 2. 没有灯光表（KS3 5.20.3 镜像里没有 /usr/share/lut/LUT_*.ini）：总亮度按档位，色温只分配冷暖 ----
LUTD=$T/none
mkbl 1317 1320 1320 1317
out=$(run 'fpl_kindle_save; wait; cat $W/fp9967.logical; fl_fp9967_apply 24 24 11')
grep -q "match no table" $T/w/log || fail "no table: estimate not logged: $out $(cat $T/w/log)"
set -- $(bl)
[ "$1" -ge 1676 ] || fail "no table: max level cool $1 below kindle max (1676 at warmth 11)"
[ $(($1 + $2)) = 3448 ] || fail "no table: total at max level should be 3448: $*"
w=0
while [ $w -le 24 ]; do
    out=$(runkeep 'l=1; while [ $l -le 24 ]; do fl_fp9967_apply $l 24 '$w'; echo "$l $(cat $FPL_BL_DIR/fp9967-bl0/brightness) $(cat $FPL_BL_DIR/fp9967-bl1/brightness)"; l=$((l + 1)); done')
    pt=0
    echo "$out" | while read -r l c a; do
        [ "$c" -le 2047 ] && [ "$a" -le 2047 ] || { echo "warmth $w level $l: over max $c/$a"; exit 1; }
        [ $((c + a)) -ge "$pt" ] || { echo "warmth $w level $l: total went down"; exit 1; }
        set -- $(old $l $w)
        [ $((c + a)) -ge $(($1 + $2)) ] || { echo "warmth $w level $l: $c+$a below old $1+$2"; exit 1; }
        pt=$((c + a))
    done || fail "fallback curve check failed"
    w=$((w + 1))
done
# 到上限时另一组补：色温 0 冷光满 2047、多出来的给暖光；色温 24 反过来；色温 12 两组各一半
runkeep 'fl_fp9967_apply 24 24 0'; [ "$(bl)" = "2047 1401 1401 2047" ] || fail "fallback warmth 0: $(bl)"
runkeep 'fl_fp9967_apply 24 24 24'; [ "$(bl)" = "1401 2047 2047 1401" ] || fail "fallback warmth 24: $(bl)"
runkeep 'fl_fp9967_apply 24 24 12'; [ "$(bl)" = "1724 1724 1724 1724" ] || fail "fallback warmth 12: $(bl)"
# 色温只改比例：同一档不同色温总亮度不变（不到上限时）
runkeep 'fl_fp9967_apply 12 24 3'; set -- $(bl); s1=$(($1 + $2))
runkeep 'fl_fp9967_apply 12 24 20'; set -- $(bl); [ $(($1 + $2)) = $s1 ] || fail "fallback: warmth changed the total ($s1 vs $(($1 + $2)))"

# ---- 3. 单灯 / 走 powerd 的机型：不记、不写回 ----
LUTD=$PWD/tests/fixtures/ksc-lut; mkbl 1317 1320 1320 1317
MOD=pw6 run 'fpl_kindle_save; wait; fpl_kindle_restore'
[ -f $T/w/fl.kindle ] || [ -f $T/w/fp9967.logical ] && fail "pw6 must not record the frontlight"
[ "$(bl)" = "1317 1320 1320 1317" ] || fail "pw6: hardware touched"
echo "fp-light-lut-test: OK"
