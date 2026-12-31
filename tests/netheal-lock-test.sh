#!/bin/sh
# Network self-repair (net_heal_kick in host/*/boot/lib/network.sh, stop.sh):
#   GitHub #6: callers in different processes (watchdog, screensaver wake, thaw) could start two checks at once
#              (check netheal.pid, fork, write pid last). Now a mkdir lock; only the holder starts one.
#   GitHub #5: stop.sh stops the check's subshell AND its timeout / chroot / toybox / nc children, which otherwise keep
#              the system disk busy for tens of seconds so storage_umount leaves it mounted.
cd "$(dirname "$0")/.."
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail=0; F() { echo "FAIL: $*"; fail=1; }
for l in pw6 k49 legacy; do
    n=host/$l/boot/lib/network.sh; s=host/$l/boot/stop.sh
    sh -n $n && sh -n $s || { F "$l syntax"; continue; }
    { grep -E '^(fis|rd)\(\) \{' $n; awk '/^net_heal_kick\(\)/,/^}/' $n; } > $T/kick.sh   # 带上库文件开头读小文件的两个辅助函数
    grep -q 'mkdir $W/netheal.lock' $T/kick.sh || F "$l: net_heal_kick has no mkdir lock (#6)"
    grep -q 'kill -STOP "$p"' $s && grep -q 'p=$(cat $W/netheal.lock/pid 2>/dev/null)' $s || F "$l: stop.sh does not stop the net check tree (#5)"
    grep -q 'for c3 in $(pgrep -P "$cc"' $s || F "$l: stop.sh does not reach the net check's grandchildren (#5)"
    grep -q 'rm -rf $W/netheal.lock' $s || F "$l: stop.sh leaves the net check lock"
    (
        W=$T/w.$l; mkdir -p $W; LOG=$T/log.$l; NET_CHECK=1
        alive() { [ -f "$1" ] || return 1; _ap=$(cat "$1" 2>/dev/null); [ -n "$_ap" ] && kill -0 "$_ap" 2>/dev/null; }
        net_heal() { echo x >> $T/runs.$l; sleep 2; }
        . $T/kick.sh
        # five callers at once (separate processes) -> one check
        for i in 1 2 3 4 5; do ( net_heal_kick change ) & done; wait
        sleep 3
        r=$(wc -l < $T/runs.$l | tr -d ' ')
        [ "$r" = 1 ] || { echo "FAIL: $l: $r checks for 5 simultaneous kicks"; exit 1; }
        [ -d $W/netheal.lock ] && { echo "FAIL: $l: lock left after the check"; exit 1; }
        # a lock left by a killed check (pid dead, older than 10 s) is taken over
        mkdir $W/netheal.lock; echo 999999 > $W/netheal.lock/pid; : > $T/runs.$l
        net_heal_kick periodic; sleep 3
        [ "$(wc -l < $T/runs.$l | tr -d ' ')" = 1 ] || { echo "FAIL: $l: stale lock not taken over"; exit 1; }
        # a fresh lock without a pid yet (holder between mkdir and writing it) is respected
        mkdir $W/netheal.lock; : > $T/runs.$l
        net_heal_kick periodic; sleep 1
        [ -s $T/runs.$l ] && { echo "FAIL: $l: started a second check next to a fresh lock"; exit 1; }
        exit 0
    ) || fail=1
done
[ $fail = 0 ] && echo "netheal-lock-test OK"
exit $fail
