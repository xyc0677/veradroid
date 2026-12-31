#!/bin/sh
# 息屏充电时编译还没有编译代码的应用（COMPILE_SAVER，compile.sh compile_saver_* + sleep.sh saver_tick）；进屏保时忙着没冻的，忙完补冻结
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok: $1"; }; bad() { echo "FAIL: $1"; fail=1; }
is() { if eval "$2"; then ok "$1"; else bad "$1"; fi; }
for v in pw6 k49 legacy; do
    C=host/$v/boot/lib/compile.sh; L=host/$v/boot/lib/sleep.sh; D=$(mktemp -d); W=$D/w; X=$D/x; CQ=$W/q; mkdir -p $W $X/ctl; CSV_UPTIME=$D/up; echo "1000.0 1" > $CSV_UPTIME
    eval "$(sed -n '/^compile_saver_on()/,/^compile_worker()/p' $C | sed '$d')"
    eval "$(sed -n '/^compile_idle_s()/,/^}/p;/^compile_fg()/,/^}/p;/^compile_fg_raw()/,/^}/p' $C)"
    eval "$(sed -n '/^saver_tick()/,/^}/p;/^saver_tick_woke()/p' $L)"
    grep -q '^rd()' $L && eval "$(grep '^rd()' $L)" && eval "$(grep '^fis()' $L)"
    t() { echo "$*" >> $D/log; }; odex_filter() { cat $D/f.$1 2>/dev/null; }; compile_needed() { [ ! -f $D/no.$1 ]; }; compile_mode() { echo speed; }; SYS=$D/none; SEC=30; date() { if [ "$1" = +%S ]; then echo $SEC; else command date "$@"; fi; }
    bat_charging() { [ -f $D/chg ]; }; compile_kick() { echo kick >> $D/log; }; pkg_busy() { [ -f $D/busy ]; }; pgrep() { return 1; }
    sleep_state() { cat $D/state; }; android_thaw() { echo thaw >> $D/log; }; android_freeze() { echo freeze >> $D/log; }; sleep_wifi_off() { echo wifioff >> $D/log; }
    lock_wait() { :; }; sleep_apply() { echo "apply $1" >> $D/log; }; CLK=
    n() { grep -c "$1" $D/log 2>/dev/null || true; }
    reset() { rm -rf $W $D/log $D/f.* $D/no.* $D/busy; mkdir -p $W; : > $W/booted; : > $D/chg; echo saver > $D/state; echo saver > $W/sleep.cur; echo "com.read" > $CQ; echo verify-profile > $D/f.com.read; echo state=waiting > $X/ctl/compile.status; : > $D/log; }

    reset; is "$v 充电 + 有没编过的应用：要" compile_saver_want
    rm -f $D/chg; is "$v 没充电：不要" "! compile_saver_want"
    reset; echo speed > $D/f.com.read; is "$v 已经编好的：不要" "! compile_saver_want"
    : > $W/compile.nocode.com.read; is "$v 代码失效的：要" compile_saver_want
    reset; : > $D/no.com.read; is "$v 编不了的（崩过 / 超时过）：不要" "! compile_saver_want"
    reset; COMPILE_SAVER=0; is "$v 设置关掉：不要" "! compile_saver_want"; COMPILE_SAVER=1
    # 刚装完就锁屏：队列还空着，先扫一次（同一份列表只扫一次）
    mkdir -p $D/sys/data/system; SYS=$D/sys; stat() { echo "$STAMP"; }; data_pkgs() { echo scan >> $D/log; echo com.new; }; compile_enqueue() { echo "$1" >> $CQ; }
    reset; : > $CQ; echo verify-profile > $D/f.com.new; STAMP="5 10"; echo "4 9" > $W/pkglist.stamp
    is "$v 刚装完还没排队：先扫再判断" 'compile_saver_want && [ "$csv_pk" = com.new ]'
    : > $CQ; compile_saver_want; is "$v 同一份列表只扫一次" '[ "$(n scan)" = 1 ]'
    reset; : > $CQ; echo verify-profile > $D/f.com.new; STAMP="4 9"; echo "4 9" > $W/pkglist.stamp; is "$v 看门狗扫过的也扫一次（大应用这时才真的编）" 'compile_saver_want && [ "$(n scan)" = 1 ] && [ -z "$CSV_DEEP" ]'
    unset -f stat; STAMP=
    reset; : > $W/frozen; is "$v 在 Kindle 那边：不要" "! compile_saver_want"
    reset; echo 4 > $W/compile.saver.n; is "$v 一次启动最多 4 段" "! compile_saver_want"

    # 冻着的时候插上充电器：解冻、开编
    reset; : > $W/saver_frozen; saver_tick
    is "$v 冻着 -> 解冻去编" '[ "$(n thaw)" = 1 ] && [ "$(n kick)" = 1 ] && [ -f $W/saver_nofreeze ] && [ ! -f $W/saver_frozen ] && [ -f $W/compile.saver ]'
    is "$v 这时当成没人在用、没有前台应用" '[ "$(compile_idle_s)" = 999999 ] && [ -z "$(echo com.read > $X/fg; compile_fg)" ] && [ "$(compile_fg_raw)" = com.read ]'
    is "$v 用完锁放开" '[ ! -d $W/sleep.lock ]'
    echo state=running > $X/ctl/compile.status; saver_tick; is "$v 在编：不冻" '[ "$(n freeze)" = 0 ]'
    : > $CQ; saver_tick; is "$v 最后一个还在编：不冻" '[ "$(n freeze)" = 0 ]'
    echo state=idle > $X/ctl/compile.status; saver_tick
    is "$v 编完补冻结、关 Wi-Fi、撤标记" '[ "$(n "^freeze")" = 1 ] && [ "$(n wifioff)" = 1 ] && [ -f $W/saver_frozen ] && [ ! -f $W/saver_nofreeze ] && [ ! -f $W/compile.saver ]'
    saver_tick; saver_tick; is "$v 没有要编的了：不再解冻" '[ "$(n thaw)" = 1 ]'
    # 拔电 / 到时间 / 一直编不了
    reset; : > $W/saver_frozen; saver_tick; echo state=running > $X/ctl/compile.status; rm -f $D/chg; saver_tick
    is "$v 拔了充电器：补冻结" '[ "$(n "^freeze")" = 1 ] && [ "$(n "charger unplugged")" = 1 ]'
    reset; : > $W/saver_frozen; saver_tick; echo state=running > $X/ctl/compile.status; COMPILE_SAVER_S=0; saver_tick; COMPILE_SAVER_S=3000
    is "$v 到时间：补冻结" '[ "$(n "^freeze")" = 1 ] && [ "$(n "time is up")" = 1 ]'
    reset; : > $W/saver_frozen; saver_tick; saver_tick; is "$v 刚开始还在等：不冻" '[ "$(n "^freeze")" = 0 ]'
    COMPILE_SAVER_WAIT_S=0; saver_tick; COMPILE_SAVER_WAIT_S=300; is "$v 等太久编不了：补冻结" '[ "$(n "^freeze")" = 1 ]'
    # 没插电：电量够、刚息屏、从没编过的应用编一次（同一个安装包最多 3 次）
    mkdir -p $D/sb; SYS=$D/sb; BL=80; bat_level() { echo $BL; }; saver_defer() { :; }; compile_saver_batt_id() { echo "$AID"; }; AID=1_9
    reset; rm -f $D/chg $SYS/compile.batt; is "$v 电池 80%：要" compile_saver_want
    compile_saver_open; is "$v 记下这是用电池编的、记一次" '[ "$(cut -d" " -f3 $W/compile.saver)" = 1 ] && [ "$(cat $SYS/compile.batt)" = "com.read 1_9 1" ] && [ "$(n "battery at 80 %")" = 1 ]'
    echo state=running > $X/ctl/compile.status; is "$v 没插电也不当成拔了充电器" '! compile_saver_over && [ "$(cut -d" " -f3 $W/compile.saver)" = 1 ]'
    echo state=idle > $X/ctl/compile.status; compile_saver_batt_note com.read; compile_saver_batt_note com.read; is "$v 正在编的这一段不受次数影响" '! compile_saver_over'
    echo "1840.0 1" > $CSV_UPTIME; is "$v 电池上最多 840 秒" 'compile_saver_over && [ "$csv_why" = "time is up" -o "$csv_why" = "nothing could be compiled for 840 s" ]'; echo "1000.0 1" > $CSV_UPTIME
    rm -f $W/compile.saver; is "$v 试满 3 次：不要" "! compile_saver_want"
    AID=2_9; is "$v 安装包更新了：重新数" compile_saver_want
    AID=; is "$v 不是装在用户区的：不要" "! compile_saver_want"; AID=3_9
    BL=49; is "$v 电量不够：不要" "! compile_saver_want"; BL=80
    : > $W/saver_frozen; is "$v 已经冻着：不解冻" "! compile_saver_want"; rm -f $W/saver_frozen
    COMPILE_SAVER_BATT=0; is "$v 可以关掉" "! compile_saver_want"; unset COMPILE_SAVER_BATT
    : > $D/chg; AID=1_9; echo "com.read 1_9 3" > $SYS/compile.batt; is "$v 插着电不受次数限制" '[ -f $D/chg ] && compile_saver_want'
    unset -f bat_level saver_defer; SYS=$D/none
    # 用户按亮
    reset; : > $W/saver_frozen; saver_tick; echo active > $W/sleep.cur; saver_tick
    is "$v 按亮以后标记作废" '[ ! -f $W/compile.saver ] && [ "$(n "^freeze")" = 0 ]'
    reset; : > $W/saver_frozen; mkdir $W/sleep.lock; saver_tick; is "$v 进出屏保正在处理：这一轮不动" '[ "$(n thaw)" = 0 ] && [ -f $W/saver_frozen ]'
    android_thaw() { echo thaw >> $D/log; echo active > $D/state; }
    reset; : > $W/saver_frozen; saver_tick; is "$v 解冻时正好按亮：补做醒来" '[ "$(n "apply active")" = 1 ]'
    # 进屏保时忙着没冻的
    reset; : > $CQ; : > $W/saver_nofreeze; : > $D/busy; saver_tick; saver_tick; is "$v 还在忙：不冻" '[ "$(n "^freeze")" = 0 ]'
    rm -f $D/busy; saver_tick; is "$v 第一轮不忙：先等" '[ "$(n "^freeze")" = 0 ]'
    saver_tick; is "$v 连着两轮不忙：补冻结" '[ "$(n "^freeze")" = 1 ] && [ -f $W/saver_frozen ]'
    reset; : > $CQ; : > $W/saver_nofreeze; saver_tick; SEC=05; saver_tick; is "$v 每分钟头 12 秒不冻" '[ "$(n "^freeze")" = 0 ]'; SEC=30; saver_tick; is "$v 过了再冻" '[ "$(n "^freeze")" = 1 ]'
    reset; : > $CQ; : > $W/saver_nofreeze; : > $W/fwd.id; saver_tick; saver_tick; saver_tick; is "$v 传书开着：不冻" '[ "$(n "^freeze")" = 0 ]'
    # 512 MB 机型的大应用：平时只抽 dex，息屏充电时真的编
    ( eval "$(sed -n '/^compile_saver_deep()/,/^}/p;/^compile_pkg_mode()/,/^}/p;/^compile_low_big()/,/^}/p;/^compile_big()/,/^}/p' $C)"
      lowmem_ram() { return 0; }; compile_dex_mb() { echo $MB; }; compile_apk_mb() { echo 50; }; compile_timed_out() { [ "$2" = "$TO" ]; }; compile_is_weread() { return 1; }; compile_has_profile() { [ -n "$PROF" ]; }
      reset; MB=75; TO=; PROF=; a=$(compile_pkg_mode com.read speed); : > $W/compile.saver; b=$(compile_pkg_mode com.read speed); PROF=1; c=$(compile_pkg_mode com.read speed); TO=speed-profile; d=$(compile_pkg_mode com.read speed); MB=243; e=$(compile_pkg_mode com.read speed)
      [ "$a $b $c $d $e" = "verify-at-runtime space speed-profile space verify-at-runtime" ] ) && ok "$v 大应用：平时抽 dex / 息屏充电 space、speed-profile / 特别大的不编" || bad "$v 大应用的过滤器"
    # 没人在用时的线程数
    ( eval "$(sed -n '/^compile_threads_free()/,/^}/p' $C)"; lowmem_ram() { [ "$_mt" -lt 700000 ]; }
      r=; for m in "1000000 4" "493000 2" "493000 1" "493000 4" "250000 2"; do set -- $m; _mt=$1; CPU_CORES=$2; r="$r[$(compile_threads_free)]"; done; [ "$r" = "[][2][1][2][1]" ] ) && ok "$v 线程数：1 GB 全用 / 512 MB 两个 / 单核、256 MB 一个" || bad "$v 线程数"
    is "$v 锁屏、息屏时用它" "grep -q 'compile_saver_on; then thr=\$(compile_threads_free)' $C"
    # 接线
    is "$v 看门狗每轮调" "grep -q 'saver_tick >/dev/null 2>&1 && saver_tick' host/$v/boot/lib/watchdog.sh"
    is "$v 进屏保时就判断" "grep -q 'elif type compile_saver_want' $L"
    is "$v 息屏时开着的应用也编、按亮了就停" "[ \$(grep -c '! -f \$W/compile.saver \].*compile_app_running' $C) = 2 ]"
    is "$v 停止时清掉" "grep -q 'compile.saver.n' host/$v/boot/stop.sh"
    is "$v 锁屏编译记住真正的前台" "grep -q 'CLK_FG=\$(compile_fg_raw)' $C"
    rm -rf "$D"
done
exit $fail
