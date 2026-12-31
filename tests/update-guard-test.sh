#!/bin/sh
# S20 更新防护（Mini 0.4.91：common.sh 在老 BusyBox 的 sh 上语法错误，启动和在线更新都跑不了，错误也看不到）：
#  1 veradroid.sh（pw6 / k49 / legacy）加载库失败：错误写进 logs/start.log 和 Kindle 根目录的 veradroid-start-error.log，
#    普通启动在后台立刻拉起 auto-update.sh（VD_AU_RESCUE=1，不等 2 分钟）；--in-ns 之类的内部调用只记日志不拉更新
#  2 库都正常：照常往下走，不写错误日志、不拉更新、临时文件删掉
#  3 auto-update.sh：VD_AU_RESCUE=1 时不睡 120 秒
#  4 bootstrap.sh / bootstrap-legacy.sh：停 Android、动程序目录以前用本机 sh 把新包里所有 .sh 解析一遍，不过就不装
# 用法：sh tests/update-guard-test.sh [要测的 sh]   全过返回 0
# 默认用 busybox sh（Kindle 上就是它）：bash / dash 在 . 进来的文件语法错误时不执行 EXIT 陷阱，第 1 部分测不了（Kindle 上不会是它们）
cd "$(dirname "$0")/.." || exit 2
SH=${1:-}; [ -n "$SH" ] || { busybox sh -c : 2>/dev/null && SH="busybox sh" || SH=sh; }
R=$(pwd)
T=${UGT_DIR:-$(mktemp -d)} || exit 2
[ -n "${UGT_DIR:-}" ] || trap 'rm -rf "$T"' EXIT
fails=0
ok() { echo "  ok   $*"; }
bad() { echo "  FAIL $*"; fails=$((fails + 1)); }

mkvd() { # <线> <目录> <common 内容> [坏掉的模块]
    v=$2; rm -rf "$v"; mkdir -p "$v/boot/lib" "$v/logs" "$v/w"
    cp "$R/host/$1/boot/veradroid.sh" "$v/boot/veradroid.sh"
    printf '%s\n' "$3" > "$v/boot/lib/common.sh"
    mods=$(sed -n 's/^for m in \(.*\); do _vd_lname=\$m; \. "\$VD\/boot\/lib\/\$m\.sh".*/\1/p' "$v/boot/veradroid.sh")
    [ -n "$mods" ] || { bad "$1: module loop not found in veradroid.sh"; return 1; }
    for m in $mods; do echo "$(echo "$m" | tr - _)_ok() { :; }" > "$v/boot/lib/$m.sh"; done
    # settings.sh：库都加载完以后第一个调用的是 settings_load，到这里就算“加载成功”，记一笔退出
    printf 'settings_load() { echo loaded > "$VD/loaded"; exit 0; }\nsettings_sig() { :; }\nperf_mark() { :; }\n' > "$v/boot/lib/settings.sh"
    [ -n "${4:-}" ] && printf 'f() {\n  if then\n}\n' > "$v/boot/lib/$4.sh"
    printf '#!/bin/sh\necho "rescue=${VD_AU_RESCUE:-} $0" > "$VD/rescued"\n' > "$v/boot/lib/auto-update.sh"
    echo 2.0.999 > "$v/version"
    return 0
}
run() { # <目录> [参数]
    v=$1; shift
    ( cd / && env -i PATH="$PATH" VERADROID_DETACHED=1 VD="$v" VD_START_ERRLOG="$v/err.log" VD_RESCUE_W="$v/w" $SH "$v/boot/veradroid.sh" "$@" ) </dev/null >"$v/out" 2>&1
    i=0; while [ $i -lt 30 ] && [ ! -f "$v/rescued" ]; do sleep 0.1 2>/dev/null || sleep 1; i=$((i + 1)); done
}
GOOD='SYS=$VD/sys; W=$VD/w2; LOG=$VD/log; t() { :; }'
for l in pw6 k49 legacy; do
    echo "== $l veradroid.sh"
    v=$T/$l
    # (1) common.sh 语法错误
    mkvd $l "$v" 'x() {
  case $1 in a) ;;
}' || continue
    run "$v" home
    grep -q 'start failed (home.*boot/lib/common.sh did not load' "$v/logs/start.log" 2>/dev/null && ok "$l: common.sh broken: start.log says so" || bad "$l: common.sh broken: start.log ($(cat "$v/logs/start.log" 2>/dev/null))"
    grep -q 'common.sh 在这台 Kindle 的 sh 上加载出错（版本 2.0.999）' "$v/err.log" 2>/dev/null && grep -qi 'syntax\|unexpected\|expected' "$v/err.log" \
        && ok "$l: veradroid-start-error.log has the shell's own error" || bad "$l: error log ($(cat "$v/err.log" 2>/dev/null))"
    grep -q "rescue=1 $v/w/auto-update.sh" "$v/rescued" 2>/dev/null && ok "$l: auto-update started from \$W/auto-update.sh with VD_AU_RESCUE=1" || bad "$l: rescue ($(cat "$v/rescued" 2>/dev/null))"
    [ ! -f "$v/loaded" ] && ok "$l: nothing ran after the failed load" || bad "$l: went on after the failed load"
    # (2) 中间一个模块坏了：日志里写的是那个模块
    mkvd $l "$v" "$GOOD" cmd
    run "$v" home
    grep -q 'boot/lib/cmd.sh did not load' "$v/logs/start.log" 2>/dev/null && ok "$l: cmd.sh broken: the log names cmd.sh" || bad "$l: cmd.sh broken ($(cat "$v/logs/start.log" 2>/dev/null))"
    # (3) 内部调用（--in-ns）：只记日志，不拉更新
    mkvd $l "$v" 'x() {'
    run "$v" --in-ns a b c
    grep -q 'start failed (--in-ns' "$v/logs/start.log" 2>/dev/null && [ ! -f "$v/rescued" ] && ok "$l: --in-ns: logged, no update started" || bad "$l: --in-ns ($(cat "$v/rescued" 2>/dev/null))"
    # (4) 都正常：照常往下走，不写错误、不拉更新、不留临时文件
    mkvd $l "$v" "$GOOD"
    n0=$(ls /dev/shm 2>/dev/null | grep -c '^veradroid-liberr\.')
    run "$v" home
    n1=$(ls /dev/shm 2>/dev/null | grep -c '^veradroid-liberr\.')
    [ -f "$v/loaded" ] && [ ! -s "$v/logs/start.log" ] && [ ! -f "$v/err.log" ] && [ ! -f "$v/rescued" ] && [ "$n0" = "$n1" ] \
        && ok "$l: libraries fine: goes on, no error log, no rescue, temp file removed" || bad "$l: libraries fine ($(cat "$v/out"; ls "$v"))"
    # (5) auto-update.sh 救援不等 120 秒
    au=$R/host/$l/boot/lib/auto-update.sh
    $SH -n "$au" || bad "$l: auto-update.sh syntax"
    grep -q 'if \[ "${VD_AU_RESCUE:-}" = 1 \]; then vlog "rescue: [^"]*"; sleep 5; else sleep 120; fi' "$au" && ok "$l: auto-update.sh: no 120 s wait for the rescue" || bad "$l: auto-update.sh rescue wait"
done

echo "== bootstrap: scripts of the new package parsed with this sh before anything changes"
for b in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    $SH -n $b || bad "$b syntax"
    blk=$(awk '/^# 更新防护（S20/ { p = 1 } p { print } p && /^fi$/ { exit }' $b)
    [ -n "$blk" ] || { bad "$b: S20 block not found"; continue; }
    gl=$(grep -n '^# 更新防护（S20' $b | cut -d: -f1)
    sl=$(grep -n '^install_wait_idle$' $b | head -1 | cut -d: -f1)
    ml=$(grep -n '^vd_prog_move "\$VD" "\$BAK"' $b | head -1 | cut -d: -f1)
    [ -n "$gl" ] && [ -n "$sl" ] && [ -n "$ml" ] && [ "$gl" -lt "$sl" ] && [ "$sl" -lt "$ml" ] && ok "$b: check ($gl) before stopping Android ($sl) and moving the program ($ml)" || bad "$b: order $gl $sl $ml"
    for case in good bad; do
        TMP=$T/bs-$case; rm -rf "$TMP"; mkdir -p "$TMP/veradroid-pw6/boot/lib"
        echo 'echo hi' > "$TMP/veradroid-pw6/boot/veradroid.sh"; echo 'a() { :; }' > "$TMP/veradroid-pw6/boot/lib/common.sh"
        [ $case = bad ] && printf 'a() {\n  if then\n}\n' > "$TMP/veradroid-pw6/boot/lib/common.sh"
        out=$(TMP=$TMP $SH -c 'vlog() { echo "LOG $*"; }; die() { echo "DIE ${DIE_CODE:-} $*"; exit 1; }
'"$blk"'
echo PASSED' 2>&1)
        if [ $case = good ]; then echo "$out" | grep -q '^PASSED$' && ok "$b: good package passes" || bad "$b: good package: $out"
        else echo "$out" | grep -q '^DIE 33 .*boot/lib/common.sh.*没有安装，本机未改动' && echo "$out" | grep -q '^LOG   boot/lib/common.sh: ' && ! echo "$out" | grep -q PASSED \
                && ok "$b: broken common.sh: not installed, logged" || bad "$b: broken package: $out"; fi
    done
done
[ $fails = 0 ] && echo "all passed" || echo "FAILED: $fails"
exit $fails
