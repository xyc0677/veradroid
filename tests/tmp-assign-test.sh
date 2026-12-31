#!/bin/sh
# 函数名前面的临时赋值（“变量=值 函数 …”）在老 BusyBox（kv 的 1.28.3）上会留下来。network.sh 里
# “WIFI_ACTIVE_S=300 wifi_ps_active” 让“有人在用”从 60 秒变成 300 秒，省电晚开约 4 分钟（走查 Mini 0.4.125 候选在 kv 上实测）。
# 三条线：不许再这么写；改成存旧值、调用后还原，原来没设的还是没设。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $L: $*"; fail=1; }
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
for L in pw6 k49 legacy; do
    N=host/$L/boot/lib/network.sh
    grep -v '^ *#' $N | grep -q 'WIFI_ACTIVE_S=[^;]* wifi_ps_active' && F "temporary assignment in front of wifi_ps_active (persists on BusyBox 1.28)"
    awk '/_wqs=\$\{WIFI_ACTIVE_S-\}/ { on = 1 } on { print } on && /unset WIFI_ACTIVE_S; fi/ { exit }' $N > $T/wq.sh
    [ -s $T/wq.sh ] || { F "cannot extract the save / restore lines around wifi_ps_active"; continue; }
    for c in unset set; do
        got=$( ( wifi_ps_active() { echo "in=$WIFI_ACTIVE_S"; return 1; }; unset WIFI_ACTIVE_S WIFI_QUIET_CLEAR_S; [ $c = set ] && WIFI_ACTIVE_S=45
                 . $T/wq.sh; echo "rc=$_wqr after=${WIFI_ACTIVE_S-none}" ) | tr '\n' ' ')
        case "$c:$got" in "unset:in=300 rc=1 after=none "|"set:in=300 rc=1 after=45 ") ;; *) F "WIFI_ACTIVE_S save / restore ($c): [$got]" ;; esac
    done
done
[ $fail = 0 ] && echo "tmp-assign: ok" || { echo "tmp-assign: FAIL"; exit 1; }
