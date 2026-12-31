#!/bin/sh
# 连点几下启动：同一时间只有一个流程检查 / 修 / 扩 / 挂系统盘，后来的等它做完直接用（KO3 诊断：3 分钟点了 5 次，系统盘被几个流程同时修坏）
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok: $1"; }; bad() { echo "FAIL: $1"; fail=1; }
for v in pw6 k49 legacy; do
    D=$(mktemp -d); C=host/$v/boot/lib/common.sh
    sed -n '/^SM_LOCK=/,/^storage_mount_run() {/p' $C | sed '$d' > $D/lock.sh
    grep -q '^sm_lock()' $D/lock.sh || { bad "$v 没有锁"; continue; }
    : > $D/img
    cat > $D/one.sh <<'X'
D=$1; SM_LOCK=$D/m.lock; SYSTEM_IMG=$D/img; SYS=$D/sys; ST_START=1; t() { echo "$*" >> $D/log; }
grep() { case "$*" in *" $SYS "*) [ -f $D/mounted ]; return ;; esac; command grep "$@"; }
. $D/lock.sh
storage_mount_run() {
    [ -f $D/mounted ] && { echo reuse >> $D/seq; return 0; }
    mkdir $D/busy 2>/dev/null || echo OVERLAP >> $D/seq
    echo work >> $D/seq; sleep 2; : > $D/mounted; rmdir $D/busy; return 0
}
storage_mount; echo "rc=$?" >> $D/rc
X
    for i in 1 2 3 4 5; do sh $D/one.sh $D & done; wait
    grep -q OVERLAP $D/seq && bad "$v 有两个流程同时在动系统盘" || ok "$v 5 个一起启动，没有重叠"
    [ "$(grep -c work $D/seq)" = 1 ] && ok "$v 只检查 / 挂了一次" || bad "$v 做了 $(grep -c work $D/seq) 次"
    [ "$(grep -c 'rc=0' $D/rc)" = 5 ] && ok "$v 5 个都能接着用" || bad "$v 返回值不对"
    [ -e $D/m.lock ] && bad "$v 锁没放开" || ok "$v 锁放开了"
    # 拿锁的进程被杀：接管
    rm -f $D/mounted $D/seq $D/rc; mkdir $D/m.lock; echo 999999 > $D/m.lock/pid
    sh $D/one.sh $D; [ "$(cat $D/rc)" = "rc=0" ] && grep -q work $D/seq && ok "$v 拿锁的进程没了，接管" || bad "$v 残留的锁没接管"
    # 一直占着：到时间就不挂（提示稍后再试），不硬来
    rm -f $D/mounted $D/seq $D/rc; mkdir $D/m.lock; sleep 30 & sp=$!; echo $sp > $D/m.lock/pid
    SM_WAIT_S=2 sh $D/one.sh $D; [ "$(cat $D/rc)" = "rc=1" ] && [ ! -e $D/seq ] && ok "$v 等不到就不动系统盘" || bad "$v 没等到还是动了"
    kill $sp 2>/dev/null; wait $sp 2>/dev/null
    grep -q 'conv=notrunc,fsync' host/$v/boot/lib/storage.sh && ok "$v 加长后单独落盘" || bad "$v 加长后没单独落盘"
    grep -q 'for f in .*resize.*; do' host/$v/boot/lib/watchdog.sh && ok "$v 扩容日志进诊断包" || bad "$v 扩容日志没进诊断包"
    rm -rf "${D:?}"
done
exit $fail
