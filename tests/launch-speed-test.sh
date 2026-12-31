#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# 打开应用提速（docs/perf-launch.md）：开机预热最近用过的应用（prewarm_*）、打开应用头 3 秒 CPU 加速（launch_boost*）、
# 看门狗避开打开应用的头 3 秒（launch_quiet）。memkeep.sh 三条线同一份；watchdog / stop.sh 三条线都接上。
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
for h in pw6 k49 legacy; do
    b=host/$h/boot
    cmp -s host/pw6/boot/lib/memkeep.sh $b/lib/memkeep.sh || fail "$h memkeep.sh differs"
    for f in lib/memkeep.sh lib/watchdog.sh lib/settings.sh stop.sh; do sh -n $b/$f || fail "syntax $b/$f"; done
    grep -q 'launch_quiet >/dev/null 2>&1 && launch_quiet' $b/lib/watchdog.sh || fail "$h watchdog does not call launch_quiet"
    grep -q 'prewarm_tick; launch_boost_heal; }' $b/lib/watchdog.sh || fail "$h watchdog does not tick prewarm / boost heal"
    grep -q '^launch_boost_heal force' $b/stop.sh || fail "$h stop.sh does not undo the launch boost"
    grep -q 'prewarm.done' $b/stop.sh || fail "$h stop.sh does not reset prewarm.done (next Android start must prewarm again)"
    awk '/^compile_lock_end\(\)/,/^}/' $b/lib/compile.sh | grep -q 'rm -f \$W/prewarm.done' || fail "$h compile_lock_end does not re-arm prewarm"
    grep -q '^    APP_PREWARM=auto ' $b/lib/settings.sh || fail "$h APP_PREWARM default"
    grep -q '^    LAUNCH_BOOST_MS=3000 ' $b/lib/settings.sh || fail "$h LAUNCH_BOOST_MS default"
done
M=host/pw6/boot/lib/memkeep.sh
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
run() { W=$T/w SYS=$T/sys X=$T/x LOG=$T/log MEMINFO=$T/meminfo sh -c '
    t() { echo "LOG $*"; }
    appprof_valid_pkg() { case "$1" in ""|*[!A-Za-z0-9._]*) return 1 ;; esac; }
    alive() { [ -f "$1" ] && kill -0 "$(cat "$1")" 2>/dev/null; }
    lowmem_ram() { [ "$(awk "/^MemTotal:/{print \$2}" $MEMINFO)" -lt 700000 ]; }
    usleep() { :; }
    . '"$M"'
    '"$1"; }
mkdir -p $T/w $T/sys $T/x
# 1. 内存分档
for kb in "1000000 2" "980000 2" "500000 1" "470000 1" "250000 0"; do
    set -- $kb; echo "MemTotal: $1 kB" > $T/meminfo
    [ "$(run prewarm_slots)" = "$2" ] || fail "prewarm_slots for $1 kB should be $2, got $(run prewarm_slots)"
done
echo "MemTotal: 1000000 kB" > $T/meminfo
[ "$( (export PROC_LIMIT=2; run prewarm_slots) )" = 0 ] || fail "PROC_LIMIT=2 models must not prewarm"
[ "$( (export APP_PREWARM=off; run prewarm_slots) )" = 0 ] || fail "APP_PREWARM=off"
[ "$( (export APP_PREWARM=3; run prewarm_slots) )" = 3 ] || fail "APP_PREWARM=3"
echo "MemTotal: 500000 kB" > $T/meminfo; [ "$(run prewarm_need_mb)" = 250 ] || fail "512 MB need"
echo "MemTotal: 1000000 kB" > $T/meminfo; [ "$(run prewarm_need_mb)" = 300 ] || fail "1 GB need"
# 2. 最近用过的应用：最前面是最新的，最多 3 个，桌面 / 系统 / 自己的不记
run 'prewarm_note com.a; prewarm_note com.b; prewarm_note home; prewarm_note com.veradroid.home; prewarm_note com.android.settings; prewarm_note com.c; prewarm_note com.d; prewarm_note com.b'
[ "$(tr '\n' ' ' < $T/sys/prewarm.mru)" = "com.b com.d com.c " ] || fail "mru order: $(tr '\n' ' ' < $T/sys/prewarm.mru)"
(export APP_PREWARM=off; run 'prewarm_note com.z'); grep -q com.z $T/sys/prewarm.mru && fail "APP_PREWARM=off still records"
# 3. 只认 FileProvider 的 authority（dumpsys package 的样子取自微信读书 212）
cat > $T/dump <<'D'
Providers:
  com.tencent.weread.eink/androidx.startup.InitializationProvider:
    Provider{185b2d6 com.tencent.weread.eink/androidx.startup.InitializationProvider}

ContentProvider Authorities:
  [com.tencent.weread.eink.rmonitor-installer]:
    Provider{8b32c44 com.tencent.weread.eink/com.tencent.rmonitor.launch.AppLaunchMonitorInstaller}
      applicationInfo=ApplicationInfo{9022662 com.tencent.weread.eink}
  [com.tencent.weread.eink.fileprovider]:
    Provider{9ee8957 com.tencent.weread.eink/androidx.core.content.FileProvider}
      applicationInfo=ApplicationInfo{9022662 com.tencent.weread.eink}
  [com.tencent.weread.eink.androidx-startup]:
    Provider{185b2d6 com.tencent.weread.eink/androidx.startup.InitializationProvider}

Key Set Manager:
D
a=$(run 'adb_sh_t() { cat '"$T"'/dump; }; prewarm_auth com.tencent.weread.eink')
[ "$a" = com.tencent.weread.eink.fileprovider ] || fail "prewarm_auth: '$a'"
a=$(run 'adb_sh_t() { grep -v FileProvider '"$T"'/dump; }; prewarm_auth com.tencent.weread.eink')
[ -z "$a" ] || fail "prewarm_auth must not pick other providers: '$a'"
# 4. 预热：开机不到 20 秒不做；做完记 done；没有最近列表直接记 done
rm -f $T/w/prewarm.done; echo 100 > $T/w/booted
run 'cut() { echo 110; }; prewarm_tick'; [ -f $T/w/prewarm.done ] && fail "prewarm before APP_PREWARM_DELAY"
rm -f $T/sys/prewarm.mru
run 'cut() { echo 130; }; prewarm_tick'; [ -f $T/w/prewarm.done ] || fail "no mru: should mark done"
rm -f $T/w/prewarm.done; echo com.tencent.weread.eink > $T/sys/prewarm.mru
echo com.tencent.weread.eink > $T/w/compile.queue
run 'cut() { echo 130; }; prewarm_tick'; [ -f $T/w/prewarm.done ] && fail "prewarm while the compile queue is not empty"
rm -f $T/w/compile.queue
run 'cut() { echo 130; }; prewarm_tick'
[ -f $T/w/prewarm.done ] || fail "prewarm with mru: should mark done"
# 5. 加速收尾：只在还是我们写的值时写回；子进程不在了才由看门狗写回
mkdir -p $T/cpu; echo 1500000 > $T/cpu/scaling_min_freq
echo "$T/cpu 500000 1500000" > $T/w/lboost.orig
run launch_boost_heal; [ "$(cat $T/cpu/scaling_min_freq)" = 500000 ] || fail "heal did not restore min freq"
[ -f $T/w/lboost.orig ] && fail "heal left lboost.orig"
echo 800000 > $T/cpu/scaling_min_freq; echo "$T/cpu 500000 1500000" > $T/w/lboost.orig
run launch_boost_heal; [ "$(cat $T/cpu/scaling_min_freq)" = 800000 ] || fail "heal overwrote someone else's min freq"
# 加速：触摸加速已放手（min < max）-> 拉到 max，到时间写回
echo 500000 > $T/cpu/scaling_min_freq; echo 1500000 > $T/cpu/scaling_max_freq; rm -f $T/w/lboost.pid
(export CPUFREQ_SYS=$T/cpu LAUNCH_BOOST_MS=1; run 'usleep() { cat '"$T"'/cpu/scaling_min_freq >> '"$T"'/seen; }; launch_boost com.tencent.weread.eink; wait')
[ "$(tr '\n' ' ' < $T/seen)" = "500000 1500000 " ] || fail "boost did not raise min to max: $(tr '\n' ' ' < $T/seen)"
[ "$(cat $T/cpu/scaling_min_freq)" = 500000 ] || fail "boost did not end at the original min"
[ -f $T/w/launch.t ] || fail "launch_boost did not mark launch.t"
(export CPUFREQ_SYS=$T/cpu; run 'launch_boost home')
(export CPUFREQ_SYS=$T/cpu LAUNCH_BOOST_MS=0; run 'rm -f $W/launch.t; launch_boost com.x'); [ -f $T/w/launch.t ] && fail "LAUNCH_BOOST_MS=0 still marks launch"
# 6. launch_quiet：3 秒以内等，过了不等
echo 100 > $T/w/launch.t
s=$(run 'cut() { echo 101; }; sleep() { echo "SLEEP $1"; }; launch_quiet'); [ "$s" = "SLEEP 2" ] || fail "launch_quiet in window: '$s'"
s=$(run 'cut() { echo 110; }; sleep() { echo "SLEEP $1"; }; launch_quiet'); [ -z "$s" ] || fail "launch_quiet after window: '$s'"
echo "launch-speed-test: ok"
# 7. 云端预编译已经装好的不再排队（不锁屏、不 force-stop 微信读书）
for h in pw6 k49 legacy; do
    mkdir -p $T/c/data/app/com.tencent.weread.eink-1/oat/arm
    r=$(W=$T/w SYS=$T/c X=$T/x sh -c '
        t() { :; }
        . host/'"$h"'/boot/lib/compile.sh
        app_dir() { echo com.tencent.weread.eink-1; }
        compile_pkg_mode() { echo speed; }
        compile_rec() { echo 0; }
        FLT=space; odex_filter() { echo "$FLT"; }
        : > $SYS/data/app/com.tencent.weread.eink-1/oat/arm/base.art
        compile_needed com.tencent.weread.eink && echo A1 || echo A0
        echo x > $SYS/data/app/com.tencent.weread.eink-1/oat/arm/base.art
        compile_needed com.tencent.weread.eink && echo B1 || echo B0
        compile_needed com.tencent.weread.eink stale && echo C1 || echo C0
        compile_needed com.tencent.weread.eink force && echo D1 || echo D0
        APP_AOT_CLOUD=0; compile_needed com.tencent.weread.eink && echo E1 || echo E0
        APP_AOT_CLOUD=1; FLT=interpret-only; compile_needed com.tencent.weread.eink && echo F1 || echo F0
    ' 2>/dev/null | tr '\n' ' ')
    [ "$r" = "A1 B0 C1 D1 E1 F1 " ] || fail "$h compile_needed with cloud AOT: $r"
done
echo "launch-speed-test: aot ok"
