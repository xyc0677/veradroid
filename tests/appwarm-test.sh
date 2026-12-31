#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# 开机后悄悄打开微信读书主界面再回桌面（memkeep.sh appwarm_*，docs/perf-weread-launch.md）：
# 什么时候做 / 不做、显示桥（ctl/sleep）和触摸锁怎么挡、被触摸打断怎么收尾；三条线 watchdog / stop.sh / action.sh / compile.sh 都接上。
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
for h in pw6 k49 legacy; do
    b=host/$h/boot
    cmp -s host/pw6/boot/lib/memkeep.sh $b/lib/memkeep.sh || fail "$h memkeep.sh differs"
    for f in lib/memkeep.sh lib/watchdog.sh lib/settings.sh lib/compile.sh stop.sh action.sh; do sh -n $b/$f || fail "syntax $b/$f"; done
    grep -q 'type appwarm_tick >/dev/null 2>&1 && appwarm_tick' $b/lib/watchdog.sh || fail "$h watchdog does not tick appwarm"
    grep -q 'appwarm.done.*appwarm.touchlock' $b/stop.sh || fail "$h stop.sh does not reset appwarm"
    grep -q '^    APP_WARM=auto ' $b/lib/settings.sh || fail "$h APP_WARM default"
    awk '/^compile_lock_end\(\)/,/^}/' $b/lib/compile.sh | grep -q 'appwarm.done' || fail "$h compile_lock_end does not re-arm appwarm"
    grep -q '\[ "\$sr_s" = active \] && \[ -f \$W/appwarm.active \] && alive \$W/appwarm.pid' $b/lib/sleep.sh || fail "$h sleep reconcile would undo appwarm's ctl/sleep"
    sh -n $b/lib/sleep.sh || fail "syntax $b/lib/sleep.sh"
    grep -q 'touchlock) \[ -f \$W/appwarm.active \] && { : > \$W/appwarm.abort; exit 0; }' $b/action.sh || fail "$h action.sh touchlock does not abort appwarm"
done
M=host/pw6/boot/lib/memkeep.sh
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
# 假 Android：am start 记下来；dumpsys 按 $T/resumed（每次读一行往后走，读完停在最后一行）回答
run() { W=$T/w SYS=$T/sys X=$T/x LOG=$T/log MEMINFO=$T/meminfo T=$T sh -c '
    t() { echo "LOG $*" >> $T/tlog; }
    appprof_valid_pkg() { case "$1" in ""|*[!A-Za-z0-9._]*) return 1 ;; esac; }
    alive() { [ -f "$1" ] && kill -0 "$(cat "$1")" 2>/dev/null; }
    lowmem_ram() { [ "$(awk "/^MemTotal:/{print \$2}" $MEMINFO)" -lt 700000 ]; }
    mem_avail_mb() { cat $T/avail 2>/dev/null || echo 500; }
    pkg_installed() { :; }
    pgrep() { :; }
    sleep() { [ -f $T/abort_at_sleep ] && [ "$(wc -l < $T/sleeps 2>/dev/null || echo 0)" -ge "$(cat $T/abort_at_sleep)" ] && : > $W/appwarm.abort; echo s >> $T/sleeps; [ -f $X/ctl/sleep ] && echo S >> $T/sleepseen; [ -f $W/touchlock ] && echo L >> $T/lockseen; }
    adb_sh_t() { shift; case "$*" in
        *"dumpsys activity activities"*)
            n=$(cat $T/rpos 2>/dev/null || echo 1); l=$(sed -n "${n}p" $T/resumed); [ -n "$l" ] || l=$(tail -n 1 $T/resumed)
            echo $((n + 1)) > $T/rpos
            [ -f $T/hist ] && cat $T/hist
            echo "  mResumedActivity: ActivityRecord{1 u0 $l t5}" ;;
        *"resolve-activity"*) echo "priority=0 preferredOrder=0"; echo com.tencent.weread.eink/com.tencent.weread.LauncherActivity ;;
        *"am start"*) echo "$*" >> $T/am ;;
    esac; }
    . '"$M"'
    bg_pkg_pids() { cat $T/pids 2>/dev/null; }
    '"$1"'; wait'; }
reset() { echo 4242 > $T/pids; rm -rf $T/avail $T/once $T/w $T/x $T/am $T/rpos $T/sleeps $T/sleepseen $T/lockseen $T/tlog $T/hist $T/abort_at_sleep; mkdir -p $T/w $T/x/ctl $T/sys
    echo "MemTotal: 1000000 kB" > $T/meminfo; echo com.tencent.weread.eink > $T/sys/prewarm.mru; : > $T/w/prewarm.done
    echo 100 > $T/w/booted; echo home > $T/w/memfg.cur; touch -d '2020-01-01' $T/x/lasttouch 2>/dev/null || touch -t 202001010000 $T/x/lasttouch; }
# 1. 正常：跳板 -> 主界面停稳 3 秒 -> 回桌面；期间 ctl/sleep 和触摸锁都在，之后都放开；记 done
reset
printf '%s\n' com.veradroid.home/.HomeActivity com.veradroid.home/.HomeActivity com.tencent.weread.eink/com.tencent.weread.LauncherActivity com.tencent.weread.eink/com.tencent.weread.LauncherActivity \
    com.tencent.weread.eink/com.tencent.weread.WeReadFragmentActivity com.tencent.weread.eink/com.tencent.weread.WeReadFragmentActivity \
    com.tencent.weread.eink/com.tencent.weread.WeReadFragmentActivity com.tencent.weread.eink/com.tencent.weread.WeReadFragmentActivity \
    com.veradroid.home/.HomeActivity > $T/resumed
run 'cut() { echo 200; }; appwarm_tick'
grep -q 'LAUNCHER -f 0x10200000 -n com.tencent.weread.eink/com.tencent.weread.LauncherActivity' $T/am || fail "did not start the launcher activity: $(cat $T/am)"
grep -q 'category.HOME' $T/am || fail "did not go home"
[ -s $T/sleepseen ] || fail "ctl/sleep was not held while the app was in front"
[ -s $T/lockseen ] || fail "touch lock was not held while the app was in front"
[ -f $T/x/ctl/sleep ] && fail "ctl/sleep left behind"
[ -f $T/w/touchlock ] && fail "touch lock left behind"
[ -f $T/w/appwarm.active ] && fail "appwarm.active left behind"
[ -f $T/w/appwarm.done ] || fail "not marked done: $(cat $T/tlog)"
grep -q 'appwarm: com.tencent.weread.eink ready' $T/tlog || fail "log: $(cat $T/tlog)"
# 1b. 主界面停稳后进程没了（ANR 被杀）：不算做成
reset; rm -f $T/pids
printf '%s\n' com.veradroid.home/.HomeActivity com.veradroid.home/.HomeActivity com.tencent.weread.eink/com.tencent.weread.WeReadFragmentActivity \
    com.tencent.weread.eink/com.tencent.weread.WeReadFragmentActivity com.tencent.weread.eink/com.tencent.weread.WeReadFragmentActivity \
    com.tencent.weread.eink/com.tencent.weread.WeReadFragmentActivity com.veradroid.home/.HomeActivity > $T/resumed
run 'cut() { echo 200; }; appwarm_tick'
[ -f $T/w/appwarm.done ] && fail "a warm-up whose process died was marked done"
grep -q 'appwarm: com.tencent.weread.eink died' $T/tlog || fail "died log: $(cat $T/tlog)"
# 2. 不做：不在桌面 / 刚摸过屏幕 / 用户自己的触摸锁 / 屏保 / 开机不到 30 秒 / 最近用的不是微信读书 / APP_WARM=off / 256 MB / 预热还没做完
reset; echo com.other > $T/w/memfg.cur; run 'cut() { echo 200; }; appwarm_tick'; [ -s $T/am ] && fail "warmed while another app is in front"
reset; touch $T/x/lasttouch; run 'cut() { echo 200; }; appwarm_tick'; [ -s $T/am ] && fail "warmed right after a touch"
reset; touch $T/w/lastinput; run 'cut() { echo 200; }; appwarm_tick'; [ -s $T/am ] && fail "warmed right after a poke (lastinput)"
reset; : > $T/w/touchlock; run 'cut() { echo 200; }; appwarm_tick'; [ -s $T/am ] && fail "warmed under the user's touch lock"
[ -f $T/w/touchlock ] || fail "removed the user's touch lock"
reset; : > $T/x/ctl/sleep; run 'cut() { echo 200; }; appwarm_tick'; [ -s $T/am ] && fail "warmed during the screensaver"
reset; run 'cut() { echo 120; }; appwarm_tick'; [ -s $T/am ] && fail "warmed before APP_WARM_DELAY"
reset; echo com.other > $T/sys/prewarm.mru; run 'cut() { echo 200; }; appwarm_tick'; [ -s $T/am ] && fail "auto warmed a non-weread app"
[ -f $T/w/appwarm.done ] || fail "auto with another app first should give up"
reset; (export APP_WARM=off; run 'cut() { echo 200; }; appwarm_tick'); [ -s $T/am ] && fail "APP_WARM=off"
reset; echo "MemTotal: 250000 kB" > $T/meminfo; run 'cut() { echo 200; }; appwarm_tick'; [ -s $T/am ] && fail "warmed on a 256 MB model"
reset; echo "MemTotal: 480000 kB" > $T/meminfo; run 'cut() { echo 200; }; appwarm_tick'; [ -s $T/am ] && fail "auto warmed on a 512 MB model"
reset; echo "MemTotal: 480000 kB" > $T/meminfo; (export APP_WARM=com.tencent.weread.eink; run 'cut() { echo 200; }; appwarm_tick'); [ -f $T/w/appwarm.tries ] || fail "APP_WARM=<pkg> should warm on 512 MB"
reset; echo $$ > $T/w/prefault.pid; run 'cut() { echo 200; }; appwarm_tick'; [ -s $T/am ] && fail "warmed while prefault runs"
reset; rm -f $T/w/prewarm.done; run 'cut() { echo 200; }; appwarm_tick'; [ -s $T/am ] && fail "warmed before prewarm finished"
reset; echo 100 > $T/avail; run 'cut() { echo 200; }; appwarm_tick'; [ -s $T/am ] && fail "warmed with too little memory"
reset; echo com.other > $T/sys/prewarm.mru; (export APP_WARM=com.other,com.x; run 'cut() { echo 200; }; appwarm_tick'); [ -f $T/w/appwarm.tries ] || fail "APP_WARM list did not try com.other"
# 3. 已经有 Activity（用户开过）：不做，记 done
reset; echo "    * Hist #0: ActivityRecord{2 u0 com.tencent.weread.eink/com.tencent.weread.WeReadFragmentActivity t3}" > $T/hist
echo com.veradroid.home/.HomeActivity > $T/resumed
run 'cut() { echo 200; }; appwarm_tick'; [ -s $T/am ] && fail "warmed an app that already has an activity"; [ -f $T/w/appwarm.done ] || fail "has activity: not done"
# 4. 被触摸打断：马上回桌面、放开，不记 done（下一轮再试，最多 3 次）
reset
printf '%s\n' com.veradroid.home/.HomeActivity com.veradroid.home/.HomeActivity com.tencent.weread.eink/com.tencent.weread.LauncherActivity com.tencent.weread.eink/com.tencent.weread.LauncherActivity com.veradroid.home/.HomeActivity > $T/resumed
echo 2 > $T/abort_at_sleep
run 'cut() { echo 200; }; appwarm_tick'
grep -q 'category.HOME' $T/am || fail "abort did not go home"
[ -f $T/x/ctl/sleep ] && fail "abort left ctl/sleep"; [ -f $T/w/touchlock ] && fail "abort left the touch lock"
[ -f $T/w/appwarm.done ] && fail "abort marked done"
grep -q 'touched' $T/tlog || fail "abort log: $(cat $T/tlog)"
[ "$(cat $T/w/appwarm.tries)" = 1 ] || fail "tries"
echo 3 > $T/w/appwarm.tries; rm -f $T/am; run 'cut() { echo 200; }; appwarm_tick'; [ -s $T/am ] && fail "more than 3 tries"; [ -f $T/w/appwarm.done ] || fail "3 tries: not done"
# 5. 屏保打断：不碰 ctl/sleep（屏保自己的）
reset
printf '%s\n' com.veradroid.home/.HomeActivity com.veradroid.home/.HomeActivity com.tencent.weread.eink/com.tencent.weread.LauncherActivity > $T/resumed
run 'cut() { echo 200; }; sleep() { : > $W/saver_frozen; [ -f $T/once ] && rm -f $W/saver_frozen; : > $T/once; }; appwarm_tick'
[ -f $T/x/ctl/sleep ] || fail "screensaver's ctl/sleep was removed"
rm -f $T/once
echo "appwarm-test: ok"
