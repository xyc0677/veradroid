#!/bin/sh
# 回 Kindle 还没做完就又点了入口（同 Mini #418 / #417）：入口不能和还在跑的 do_exit 抢。
#  1 三条线 veradroid.sh 最前面（快速恢复、脱离、加载库之前）认 $W/exiting/pid：那个进程活着、命令行是 veradroid.sh 就等它做完（最多 180 × 0.5 秒）
#  2 等之前先脱离启动环境（exec env -i VD_EXIT_WAIT=1 ... setsid），书库 / KUAL 不被挂住；--in-ns / --in-chroot / --exit 不等
#  3 等的时候 stop.sh 在跑（完全退出：park + RETURN_MODE=off、KINDLE_UI=stop）：画一次“正在退出上一次运行”；冻结返回时不画（framework_start 正在写回书库画面）
#  4 do_exit 冻结做完以后去掉 exiting/pid（锁目录留着），入口不会因为 pid 号被别的 veradroid.sh 子 shell 重用而白等
#  5 有 /proc 的机器（Linux）上实跑等待块：系统 sh 和 busybox sh（有的话）各跑一遍
# 用法：sh tests/exit-wait-test.sh   全过返回 0
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
B0=
for m in pw6 k49 legacy; do
    V=host/$m/boot/veradroid.sh; WD=host/$m/boot/lib/watchdog.sh
    sh -n $V || fail "syntax $V"; sh -n $WD || fail "syntax $WD"
    w=$(grep -n '^_xp=\$(cat /dev/shm/veradroid/exiting/pid' $V | head -1 | cut -d: -f1)
    f=$(grep -n '^if \[ "\${1:-home}" = home \] && \[ -z "\$VERADROID_DETACHED" \] && \[ -z "\$VD_NO_FAST_THAW" \]' $V | head -1 | cut -d: -f1)
    d=$(grep -n 'exec env -i VERADROID_DETACHED=1' $V | head -1 | cut -d: -f1)
    l=$(grep -n '^\. "\$VD/boot/lib/common.sh"' $V | head -1 | cut -d: -f1)
    [ -n "$w" ] && [ -n "$f" ] && [ -n "$d" ] && [ -n "$l" ] && [ "$w" -lt "$f" ] && [ "$f" -lt "$d" ] && [ "$d" -lt "$l" ] \
        || fail "$V: exit wait ($w) must come before the fast thaw ($f), the detach ($d) and the libs ($l)"
    blk=$(awk '/^# 回 Kindle 还没做完就又点了入口/ { p = 1 } p { print } p && /^esac$/ { exit }' $V)
    [ -n "$blk" ] || fail "$V: block not found"
    if [ -z "$B0" ]; then B0=$blk; else [ "$blk" = "$B0" ] || fail "$V: block differs from pw6"; fi
    echo "$blk" | grep -q 'case "\$1" in --in-ns|--in-chroot|--exit) ;; \*)' || fail "$V: --in-ns / --in-chroot / --exit must not wait"
    echo "$blk" | grep -q 'exec env -i VD_EXIT_WAIT=1 PATH="\$PATH" setsid sh "\$0" "\$@" </dev/null' || fail "$V: does not detach before waiting"
    echo "$blk" | grep -q 'grep -q "veradroid.sh" /proc/\$_xp/cmdline' || fail "$V: does not check the waited pid is veradroid.sh (pid reuse)"
    echo "$blk" | grep -q '_xi -lt 180' || fail "$V: wait has no upper bound"
    echo "$blk" | grep -qE '(^|[;&|{] *)(t|vd_slog|settings_load|splash|vd_notice) ' && fail "$V: uses a library function before the libs are loaded"
    # do_exit：冻结成功、Kindle 界面回来以后去掉 pid（在 exit 0 之前）
    de=$(awk '/^do_exit\(\) \{/ { p = 1 } p { print } p && /^}/ { exit }' $WD)
    echo "$de" | awk '/framework_start$/ { a = NR } /t "frozen, kindle ui back"/ { b = NR } /rm -f \$W\/exiting\/pid$/ { c = NR } /exit 0$/ && c && !e { e = NR } END { exit !(a && b && c && e && a < b && b < c && c < e) }' \
        || fail "$WD: do_exit does not drop exiting/pid after the freeze is done"
    echo "$de" | grep -q 'rm -rf \$W/exiting' && fail "$WD: do_exit must keep the exiting dir (memkeep / sleep.sh look at it)"
done
echo "ok static (pw6 k49 legacy)"

if [ ! -r /proc/self/cmdline ] || [ "$(uname)" != Linux ]; then echo "skip runtime (no /proc here)"; echo "PASS exit-wait"; exit 0; fi
T=$(mktemp -d) || exit 2
trap 'kill $XP $SP 2>/dev/null; rm -rf "$T"' EXIT
mkdir -p $T/shm/exiting $T/logs $T/boot $T/bin $T/fonts
: > $T/fonts/DroidSansFallback.ttf
printf '%s\n' "$B0" | sed -e "s#/dev/shm/veradroid#$T/shm#g" -e "s#/mnt/base-us/veradroid/logs#$T/logs#g" -e "s#/tmp/veradroid-stop.pid#$T/stop.pid#g" > $T/boot/blk.sh
printf 'echo "REACHED $VD_EXIT_WAIT $(cut -d" " -f6 /proc/$$/stat) $$"\n' >> $T/boot/blk.sh
printf 'sleep 2\n' > $T/veradroid.sh                  # 假的 do_exit（命令行带 veradroid.sh）
printf 'sleep 3\n' > $T/stop.sh
printf 'sleep 3\n' > $T/other.sh                       # pid 被别的进程重用
printf '#!/bin/sh\necho "fbink $*" >> %s/drawn\n' $T > $T/bin/fbink; chmod +x $T/bin/fbink
printf '#!/bin/sh\necho "eips $*" >> %s/drawn\n' $T > $T/bin/eips; chmod +x $T/bin/eips
XP=; SP=
SHS="sh"
if command -v busybox >/dev/null 2>&1 && busybox sh -c 'exit 0' 2>/dev/null; then
    SHS="sh busybox"; mkdir -p $T/bb; ln -s "$(command -v busybox)" $T/bb/usleep
fi
run() { # run <shell> <args...>：VD_EXIT_WAIT=1（已脱离）跑等待块，输出 REACHED 行，耗时写进 $T/dt
    r_sh=$1; shift
    r0=$(date +%s)
    if [ "$r_sh" = busybox ]; then out=$(PATH=$T/bin:$T/bb:$PATH VD_EXIT_WAIT=1 busybox sh $T/boot/blk.sh "$@")
    else out=$(PATH=$T/bin:$PATH VD_EXIT_WAIT=1 sh $T/boot/blk.sh "$@"); fi
    echo $(( $(date +%s) - r0 )) > $T/dt
}
for s in $SHS; do
    rm -f $T/drawn $T/logs/start.log $T/stop.pid $T/shm/exiting/pid
    # 1 没有 exiting：不等
    run $s home; case "$out" in "REACHED 1 "*) ;; *) fail "$s no exiting: out='$out'" ;; esac
    [ "$(cat $T/dt)" -le 1 ] || fail "$s no exiting: waited $(cat $T/dt) s"
    # 2 冻结返回：do_exit 活着、没有 stop.sh：等它结束、记一行、不画
    sh $T/veradroid.sh & XP=$!; echo $XP > $T/shm/exiting/pid
    run $s home; case "$out" in "REACHED 1 "*) ;; *) fail "$s freeze path: out='$out'" ;; esac
    [ "$(cat $T/dt)" -ge 1 ] || fail "$s freeze path: did not wait"
    kill -0 $XP 2>/dev/null && fail "$s freeze path: returned before the do_exit process ended"
    grep -q "return to kindle (pid $XP) still running, waited" $T/logs/start.log || fail "$s freeze path: no start.log line"
    [ -f $T/drawn ] && fail "$s freeze path: drew over the Kindle UI being restored: $(cat $T/drawn)"
    # 3 完全退出：do_exit 和 stop.sh 都活着：等、只画一次、日志里带 stop.sh
    sh $T/veradroid.sh & XP=$!; echo $XP > $T/shm/exiting/pid
    sh $T/stop.sh & SP=$!; echo $SP > $T/stop.pid
    run $s home; case "$out" in "REACHED 1 "*) ;; *) fail "$s stop path: out='$out'" ;; esac
    kill -0 $XP 2>/dev/null && fail "$s stop path: returned before the do_exit process ended"
    [ "$(grep -c '^fbink ' $T/drawn 2>/dev/null)" = 1 ] || fail "$s stop path: notice drawn $(grep -c . $T/drawn 2>/dev/null) times"
    grep -q "regular=$T/fonts/DroidSansFallback.ttf,px=36 VeraDroid 正在退出上一次运行" $T/drawn || fail "$s stop path: wrong notice: $(cat $T/drawn)"
    grep -q "return to kindle (pid $XP, stop.sh) still running" $T/logs/start.log || fail "$s stop path: no start.log line"
    kill $SP 2>/dev/null; wait $SP 2>/dev/null
    # 3b 完全退出、没有能用的 fbink：退回 eips
    mv $T/bin/fbink $T/fbink.off
    sh $T/veradroid.sh & XP=$!; echo $XP > $T/shm/exiting/pid
    sh $T/stop.sh & SP=$!; echo $SP > $T/stop.pid; rm -f $T/drawn
    run $s home
    [ "$(grep -c '^eips ' $T/drawn 2>/dev/null)" = 1 ] || fail "$s stop path without fbink: eips not used once ($(cat $T/drawn 2>/dev/null))"
    mv $T/fbink.off $T/bin/fbink; kill $SP 2>/dev/null; wait $SP 2>/dev/null
    # 4 进程已经没了（pid 残留）：不等
    run $s home; [ "$(cat $T/dt)" -le 1 ] || fail "$s stale pid: waited $(cat $T/dt) s"
    # 5 pid 被别的进程重用（命令行不是 veradroid.sh）：不等
    sh $T/other.sh & OP=$!; echo $OP > $T/shm/exiting/pid
    run $s home; kill $OP 2>/dev/null; [ "$(cat $T/dt)" -le 1 ] || fail "$s reused pid: waited $(cat $T/dt) s"
    # 6 --exit / --in-ns 自己不等
    for a in --exit --in-ns --in-chroot; do
        sh $T/veradroid.sh & XP=$!; echo $XP > $T/shm/exiting/pid
        run $s $a; kill $XP 2>/dev/null
        [ "$(cat $T/dt)" -le 1 ] || fail "$s $a waited"
    done
    echo "ok runtime ($s)"
done
# 7 没脱离过：先 exec env -i VD_EXIT_WAIT=1 setsid sh 自己（新会话），再等
if command -v setsid >/dev/null 2>&1; then
    sh $T/veradroid.sh & XP=$!; echo $XP > $T/shm/exiting/pid
    out=$(env -u VD_EXIT_WAIT -u VERADROID_DETACHED sh $T/boot/blk.sh home)
    set -- $out
    [ "$1 $2" = "REACHED 1" ] && [ "$3" = "$4" ] || fail "detach: out='$out' (want VD_EXIT_WAIT=1 and a new session led by the shell)"
    kill -0 $XP 2>/dev/null && fail "detach: returned before the do_exit process ended"
    echo "ok detach"
fi
echo "PASS exit-wait"
