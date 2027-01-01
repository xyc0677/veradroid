#!/bin/sh
# 固件太旧（BusyBox 1.17，没有 command）：说固件旧，不说“缺少命令 tar”；够新的照常往下走
cd "$(dirname "$0")/.." || exit 1
D=$(mktemp -d); trap 'rm -rf "$D"' EXIT; fail=0
for f in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    sed -n '/^case "\$(busybox 2>&1 | head -n 1)" in$/,/^done$/p' $f > $D/b.sh
    grep -q '^for c in tar id' $D/b.sh || { echo "FAIL: $f 判断不在命令检查前面"; fail=1; continue; }
    go() { ( busybox() { echo "$1" >&2; }; bv=$1; busybox() { echo "$bv" >&2; }; eips() { :; }; die() { echo "DIE $1"; exit 1; }
             [ "$2" = old ] && command() { return 127; }; . $D/b.sh; echo GO ) 2>/dev/null; }
    for v in "BusyBox v1.17.1 (2015-08-11 UTC) multi-call binary." "BusyBox v1.7.2 (2012) multi" "BusyBox v1.27.2 (2017) multi"; do
        case "$(go "$v" old)" in *固件太旧*) echo "ok: $f 旧 ${v%% (*}" ;; *) echo "FAIL: $f $v -> $(go "$v" old)"; fail=1 ;; esac; done
    for v in "BusyBox v1.28.3 (2018) multi" "BusyBox v1.34.1 (2021) multi" "sh: busybox: not found"; do
        [ "$(go "$v" new)" = GO ] && echo "ok: $f 放行 ${v%% (*}" || { echo "FAIL: $f 不该拦 $v"; fail=1; }; done
done
exit $fail
