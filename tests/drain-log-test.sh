#!/bin/sh
# 休眠 / 冻结期间掉了多少电的那一行（energy.sh drain_check 的 "energy: frozen for …"）要进主日志。
# t() 写到标准输出；android_thaw 里以前把这个子进程的输出丢进 /dev/null，这一行从来没进过日志（#626 的诊断包里一行都没有，
# 只能靠 10 分钟一行的电量记录倒推）。三条线都查，并实际跑一遍：冻结时记一笔、解冻后日志里要有这一行。
cd "$(dirname "$0")/.." || exit 1
fail=0
for l in pw6 k49 legacy; do
    f=host/$l/boot/lib/freeze.sh
    grep -q 'drain_check ) </dev/null >>"\${LOG:-/dev/null}" 2>&1' "$f" || { echo "FAIL: $f 的 drain_check 输出没有写进 \$LOG"; fail=1; }
    grep -q 'drain_check ) </dev/null >/dev/null' "$f" && { echo "FAIL: $f 还在把 drain_check 的输出丢掉"; fail=1; }
    sh -n "$f" || fail=1
    T=$(mktemp -d)
    W=$T LOG=$T/veradroid.log SYS=$T X=$T sh -c '
        t() { echo "[t] $*"; }
        vd_timeout() { shift; "$@"; }
        . "$1"
        bat_level() { cat "$W/lvl"; }; bat_charging() { return 1; }
        echo 80 > "$W/lvl"; drain_mark
        set -- $(cat "$W/drain.mark"); echo "$(( $1 - 7200 )) $2 $3" > "$W/drain.mark"    # 两小时前记的
        echo 70 > "$W/lvl"
        ( drain_check ) </dev/null >>"${LOG:-/dev/null}" 2>&1
    ' sh "host/$l/boot/lib/energy.sh"
    grep -q 'energy: frozen for 72[0-9][0-9]s, battery 80 -> 70 (5\.0 %/h' "$T/veradroid.log" || { echo "FAIL($l): 日志里没有休眠掉电那一行"; cat "$T/veradroid.log" 2>/dev/null; fail=1; }
    rm -rf "$T"
done
[ "$fail" = 0 ] && echo "drain-log-test: PASS"
exit $fail
