#!/bin/sh
# #554：进屏保时等桌面把密码页盖上再冻结 Android（lock.sh lock_wait + VeraHome LockScreen.report）
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
for h in pw6 k49 legacy; do
    L=host/$h/boot/lib/lock.sh; S=host/$h/boot/lib/sleep.sh
    T=$(mktemp -d); mkdir -p $T/x/home $T/x/ctl
    # usleep 桩：每调一次记一笔；第 N 次调用时让“桌面”写出状态（$T/after 里是 "次数 状态"）
    { echo 't() { echo "$*" >> '$T'/log; }'
      echo 'usleep() { n=$(( $(cat '$T'/n 2>/dev/null || echo 0) + 1 )); echo $n > '$T'/n; if [ -f '$T'/after ]; then set -- $(cat '$T'/after); [ "$n" -ge "$1" ] && echo "$2" > '$T'/x/home/lock.state; fi; return 0; }'
      sed -n '/^lock_request() {/p;/^lock_wait() {/,/^}/p' $L; } > $T/f.sh
    run() { rm -f $T/n $T/log; X=$T/x sh -c ". $T/f.sh; $1; echo rc=\$?"; }
    # 老桌面（没有 lock.v1）：不等
    r=$(run "lock_wait"); [ "$r" = "rc=0" ] && [ ! -f $T/n ] && ok "$h: old desktop (no lock.v1): no waiting" || bad "$h: waited for an old desktop"
    echo nopin > $T/x/home/lock.v1; r=$(run "lock_wait"); [ "$r" = "rc=0" ] && [ ! -f $T/n ] && ok "$h: no PIN set: no waiting at all" || bad "$h: waited without a PIN"
    echo pin > $T/x/home/lock.v1
    # lock_request 删掉旧状态
    echo shown > $T/x/home/lock.state; run "lock_request" >/dev/null; [ ! -f $T/x/home/lock.state ] && [ -f $T/x/ctl/act.lock ] && ok "$h: the request clears the old state" || bad "$h: stale state kept"
    # 没设密码：桌面马上报 off，不多等
    echo "1 off" > $T/after; r=$(run "lock_wait"); [ "$r" = "rc=0" ] && [ "$(cat $T/n)" = 1 ] && ok "$h: no PIN (off): goes on at once" || bad "$h: off handling ($r, $(cat $T/n))"
    # 设了密码：第 3 个 100 毫秒报 shown → 再等 0.2 秒合成（多一次 usleep），不记日志
    rm -f $T/x/home/lock.state; echo "3 shown" > $T/after; r=$(run "lock_wait"); [ "$r" = "rc=0" ] && [ "$(cat $T/n)" = 4 ] && [ ! -s $T/log ] && ok "$h: PIN page up after 300 ms: waits for it plus one frame" || bad "$h: shown handling ($r, n=$(cat $T/n))"
    # 很慢（1.2 秒）：照样等到，并记一行
    rm -f $T/x/home/lock.state; echo "12 shown" > $T/after; r=$(run "lock_wait"); [ "$r" = "rc=0" ] && grep -q "slow desktop" $T/log && ok "$h: slow desktop is waited for and logged" || bad "$h: slow case"
    # 桌面不答：到上限放弃，记一行，照样冻
    rm -f $T/x/home/lock.state $T/after; r=$(run "lock_wait 500"); [ "$r" = "rc=1" ] && [ "$(cat $T/n)" = 5 ] && grep -q "did not answer" $T/log && ok "$h: no answer: gives up at the limit" || bad "$h: timeout ($r, n=$(cat $T/n))"
    r=$(run "LOCK_WAIT_MS=0 lock_wait"); [ ! -f $T/n ] && ok "$h: LOCK_WAIT_MS=0 turns the wait off" || bad "$h: cannot be turned off"
    rm -rf $T
    n1=$(grep -n 'type lock_request >/dev/null 2>&1 && lock_request$' $S | head -1 | cut -d: -f1)
    n2=$(grep -n 'type lock_wait >/dev/null 2>&1 && { lock_wait || true; }' $S | head -1 | cut -d: -f1)
    n3=$(grep -n 'if android_freeze; then rm -f $W/saver_nofreeze' $S | head -1 | cut -d: -f1)
    [ -n "$n1" ] && [ -n "$n2" ] && [ -n "$n3" ] && [ "$n1" -lt "$n2" ] && [ "$n2" = $((n3 - 1)) ] && ok "$h: request, …, wait, then freeze" || bad "$h: order in sleep.sh ($n1 $n2 $n3)"
    sh -n $L && sh -n $S || bad "$h: syntax"
done
J=android/packages/VeraHome/src/com/veradroid/home
grep -q 'if (!enabled(c)) { report("off"); return; }' $J/LockScreen.java && grep -q 'if (view != null) { report("shown"); return; }' $J/LockScreen.java && grep -q 'if (view == shownRoot) report("shown");' $J/LockScreen.java && ok "desktop reports off / shown" || bad "desktop does not report"
grep -q 'handler.post(announceLock);' $J/HostService.java && grep -q 'if (LockScreen.announce(HostService.this) || ++announceTries >= 8) return;' $J/HostService.java && grep -q '(enabled(c) ? "pin" : "nopin")' $J/LockScreen.java && [ "$(grep -c '        announce(c);' $J/LockScreen.java)" = 2 ] && ok "desktop announces the capability" || bad "no capability file"
[ $fail = 0 ] && echo "lock-wait-test: PASS" || { echo "lock-wait-test: FAIL"; exit 1; }
