#!/bin/sh
# 停 / 冻 Android 之前请桌面把攒着的阅读时长同步写盘并等应答（三条线 watchdog.sh 的 stats_flush_wait）。
# 走查 2.0.209 候选：阅读统计攒 5 分钟写一次以后，读 125 秒直接返回 Kindle，磁盘上 +0 秒——内存小的机器和 3.0 内核返回 Kindle 是
# 完全退出，不发 ctl/sleep，桌面没有机会写。返回 Kindle、关闭、重启三条路都先调它。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $L: $*"; fail=1; }
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
for L in pw6 k49 legacy; do
    Wd=host/$L/boot/lib/watchdog.sh
    sed -n '/^stats_flush_wait() {/,/^}/p' $Wd > $T/fn.sh
    grep -q '^stats_flush_wait() {' $T/fn.sh || { F "no stats_flush_wait"; continue; }
    cat > $T/env.sh <<'EOF2'
W=$T/w; X=$T/x; rm -rf $W $X; mkdir -p $W $X/ctl $X/home
: > $T/log; : > $T/us
t() { echo "$*" >> $T/log; }
usleep() { echo u >> $T/us; [ -f $T/ack.at ] && [ "$(wc -l < $T/us | tr -d ' ')" -ge "$(cat $T/ack.at)" ] && echo act.flush > $X/home/act.ack; return 0; }
. $T/fn.sh
EOF2
    run() { rm -f $T/ack.at; T=$T sh -c ". $T/env.sh; $1" 2>&1; }
    # 没开机完成 / 冻着 / 桌面在前台：什么都不做
    o=$(run 'echo com.tencent.weread.eink > $X/fg; stats_flush_wait; ls $X/ctl | wc -l | tr -d " "; wc -l < $T/us | tr -d " "')
    [ "$(echo $o)" = "0 0" ] || F "not booted: must do nothing: [$o]"
    o=$(run ': > $W/booted; : > $W/frozen; echo com.tencent.weread.eink > $X/fg; stats_flush_wait; ls $X/ctl | wc -l | tr -d " "')
    [ "$o" = 0 ] || F "frozen: must do nothing: [$o]"
    o=$(run ': > $W/booted; echo com.veradroid.home > $X/fg; stats_flush_wait; ls $X/ctl | wc -l | tr -d " "; wc -l < $T/us | tr -d " "')
    [ "$(echo $o)" = "0 0" ] || F "desktop in front: nothing pending, must not ask: [$o]"
    # 第三方应用在前台，桌面第 3 次等待时应答：等到就走，请求文件收掉
    o=$(run ': > $W/booted; echo com.tencent.weread.eink > $X/fg; echo 3 > $T/ack.at; stats_flush_wait; echo "waits=$(wc -l < $T/us | tr -d " ") left=$(ls $X/ctl | wc -l | tr -d " ")"; cat $T/log')
    echo "$o" | grep -q '^waits=3 left=0$' || F "answered at the 3rd wait: [$o]"
    echo "$o" | grep -q 'desktop wrote the pending reading time' || F "log line for an answered flush: [$o]"
    # 上一次留下的 act.flush 应答不算数：还是要等这一次的
    o=$(run ': > $W/booted; echo com.tencent.weread.eink > $X/fg; echo act.flush > $X/home/act.ack; echo 2 > $T/ack.at; stats_flush_wait; echo "waits=$(wc -l < $T/us | tr -d " ")"')
    [ "$o" = "waits=2" ] || F "a stale act.flush answer must be discarded first: [$o]"
    # 桌面不应答（旧版 / 卡住）：等满次数就往下走，不卡死
    o=$(run ': > $W/booted; echo com.tencent.weread.eink > $X/fg; STATS_FLUSH_TRIES=4; stats_flush_wait; echo "rc=$? waits=$(wc -l < $T/us | tr -d " ") left=$(ls $X/ctl | wc -l | tr -d " ")"; cat $T/log')
    echo "$o" | grep -q '^rc=0 waits=4 left=0$' || F "no answer: give up after STATS_FLUSH_TRIES: [$o]"
    echo "$o" | grep -q 'no answer from the desktop' || F "log line for an unanswered flush: [$o]"
    # 接线：返回 Kindle、关闭、重启
    sed -n '/^do_exit() {/,/^}/p' $Wd | grep -q '^    stats_flush_wait ' || F "do_exit does not call stats_flush_wait"
    grep -q '^do_stop() { t "stop requested"; stats_flush_wait;' $Wd || F "do_stop does not call stats_flush_wait"
    grep -q 't "restart requested"; stats_flush_wait;' $Wd || F "do_restart does not call stats_flush_wait"
done
J=android/packages/VeraHome/src/com/veradroid/home
grep -q 'if (act.equals("flush")) { Stats.flushForegroundSync(this); writeActAck(name); return; }' $J/HostService.java || { echo "FAIL HostService does not answer act.flush after a synchronous write"; fail=1; }
grep -q 'static void flushForegroundSync(Context c)' $J/Stats.java || { echo "FAIL Stats.flushForegroundSync missing"; fail=1; }
[ $fail = 0 ] && echo "stats-flush: ok" || { echo "stats-flush: FAIL"; exit 1; }
