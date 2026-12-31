#!/bin/sh
# 回 Kindle 主页前后的几处（framework.sh，走查 12-23 两轮）：
#   fw_home_mark0 / fw_home_mark：解冻前记日志行数，发 start 前记时间和方式；
#   fw_home_check：书库被杀 / 卡死（两种 GO 超时写法、FREEZE DETECTED、received Aborted）→ 重启、等、再发 start、关框，
#                  “更快”方式计数，满 2 次自动退回；只是弹了框 → 关框；没事 → 不动；查两遍（25 秒、130 秒）；
#   fw_home_settle：刚回 Kindle 又进 Android，先让书库处理完；
#   fw_lib_boost：解冻后给书库让路；_fw_tmo：没有 vd_timeout 时自己用 timeout 兜底。
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
for h in pw6 k49 legacy; do
    F=host/$h/boot/lib/framework.sh; S=host/$h/boot/lib/settings.sh
    T=$(mktemp -d); mkdir -p $T/w/fw $T/sys
    {
      echo 't() { echo "$*" >> '$T'/log; }'
      echo '_fw_now_s() { cat '$T'/now; }'
      # sleep 桩：往前拨时间；到了 $T/late 里写的时刻就往日志里补一行（模拟“过了很久才弹框”）
      echo 'sleep() { echo $(( $(cat '$T'/now) + ${1:-1} )) > '$T'/now; if [ -f '$T'/late ]; then set -- $(cat '$T'/late); if [ "$(cat '$T'/now)" -ge "$1" ]; then shift; echo "Dec 22 18:09:00 kindle $*" >> '$T'/messages; rm -f '$T'/late; fi; fi; }'
      # 外部命令桩：记下调用；lipc-probe 答不答 go 由 $T/probe 决定（默认答）
      echo '_fw_tmo() { shift; echo "$*" >> '$T'/calls; case "$*" in *lipc-probe*) [ -f '$T'/noprobe ] || { echo "w Str go"; echo "w Str load"; } ;; esac; return 0; }'
      echo 'pidof() { case "$1" in KPPMainApp) cat '$T'/pid.lib 2>/dev/null ;; gdb) cat '$T'/pid.gdb 2>/dev/null ;; esac; [ -s '$T'/pid.$( [ "$1" = gdb ] && echo gdb || echo lib ) ]; }'
      sed -n '/^fw_kpp_load_wait() {/,/^}/p;/^fw_home_mark0() {/,/^}/p;/^fw_home_mark() {/,/^}/p;/^fw_home_settle() {/,/^}/p;/^fw_alert_hide() {/,/^}/p;/^fw_alert_hide_both() {/,/^}/p;/^fw_lib_stuck() {/,/^}/p;/^fw_home_check() {/,/^}/p' $F
    } > $T/f.sh
    run() { : > $T/calls; : > $T/log; W=$T/w FWD=$T/w/fw SYS=$T/sys VD_MESSAGES=$T/messages sh -c ". $T/f.sh; $1"; }
    msg() { echo "Dec 22 18:04:0$1 kindle $2" >> $T/messages; }
    gone() { rm -rf $T/w/fw; mkdir -p $T/w/fw; }      # framework_start 结尾 rm -rf $FWD：检查跑的时候方式文件已经没了
    echo 4321 > $T/pid.lib
    : > $T/messages; msg 1 "old line before the return"; msg 2 "KPPMainApp: FREEZE DETECTED ON NATIVE THREAD !!!! (an old one, before the mark)"
    echo 100 > $T/now
    # 1) 记号：行数、时间、方式
    echo stop > $T/w/fw/mode; run "fw_home_mark"; [ "$(cat $T/w/home.mark)" = "100 2 stop 1" ] && ok "$h: mark records time, log length, the mode and which return this is" || bad "$h: mark: $(cat $T/w/home.mark 2>/dev/null)"
    # 没事：两遍都看过（25 秒、130 秒），什么都不做，旧行不算
    msg 3 "appmgrd: I lipc_id=com.lab126.KPPMainApp,state=STARTED"; gone
    run "fw_home_check"; [ ! -s $T/log ] && ! grep -q "initctl\|pillowAlert" $T/calls && [ "$(cat $T/now)" -ge 250 ] && ok "$h: nothing wrong: looks at 25 s and again at 150 s, does nothing (old lines ignored)" || bad "$h: acted without a reason: now=$(cat $T/now) $(cat $T/log $T/calls | tr '\n' '|')"
    # 无关的日志（tmd 的 request_download 没注册）不算数：两遍都看、什么都不做
    : > $T/messages; echo 260 > $T/now; echo stop > $T/w/fw/mode; run "fw_home_mark"; msg 3 "tmd: E prop=request_download:Property not registered"; gone
    run "fw_home_check"; ! grep -q "initctl\|pillowAlert" $T/calls && [ ! -s $T/log ] && ok "$h: an unrelated 'request_download:Property not registered' line does not trigger anything" || bad "$h: unrelated download line triggered the check: $(cat $T/log)"
    # 2) load 没注册：只关框（两种框都关）
    echo 300 > $T/now; echo stop > $T/w/fw/mode; run "fw_home_mark"; msg 4 "appmgrd: E prop=load:Property not registered"; msg 5 "pillow: alert appmgrAppFailedFatal"; gone
    run "fw_home_check"; grep -q 'pillowAlert.*appmgrAppFailedFatal.*hide' $T/calls && grep -q 'pillowAlert.*collectingDebugInfoAlert' $T/calls && ! grep -q "initctl restart" $T/calls && grep -q "closing the box" $T/log && [ "$(cat $T/now)" -lt 340 ] && ok "$h: load not registered: both boxes closed, no restart, found on the first look" || bad "$h: load case: $(cat $T/calls | tr '\n' '|')"
    [ "$(grep -c 'pillowAlert.*appmgrAppFailedFatal.*hide' $T/calls)" = 2 ] && ok "$h: the box is closed twice, a few seconds apart (it may not be drawn yet the first time)" || bad "$h: box closed only $(grep -c 'pillowAlert.*appmgrAppFailedFatal' $T/calls) time(s)"
    # 3) 书库被卡死检测杀掉，“更快”方式：重启、等、再发 start、关框；方式从记号里读（$FWD 已经删了），计数 1
    echo 500 > $T/now; echo freeze > $T/w/fw/mode; run "fw_home_mark"; gone; msg 6 "KPPMainApp: FREEZE DETECTED ON NATIVE THREAD !!!! KILLING PROCESS."; msg 7 "appmgrd: E Timed out waiting for app to finish GO"
    run "fw_home_check"
    n1=$(grep -n "initctl restart kppmainapp" $T/calls | head -1 | cut -d: -f1); n2=$(grep -n "appmgrd start app://com.lab126.KPPMainApp" $T/calls | head -1 | cut -d: -f1); n3=$(grep -n "pillowAlert.*appmgrAppFailedFatal" $T/calls | head -1 | cut -d: -f1)
    [ -n "$n1" ] && [ -n "$n2" ] && [ -n "$n3" ] && [ "$n1" -lt "$n2" ] && [ "$n2" -lt "$n3" ] && grep -q collectingDebugInfoAlert $T/calls && ok "$h: library killed: restart, wait, start again, close the boxes (in that order)" || bad "$h: freeze rescue order: $(cat $T/calls | tr '\n' '|')"
    [ "$(cat $T/sys/kui-fast.freeze 2>/dev/null)" = 1 ] && [ ! -f $T/sys/kui-fast.bad ] && ok "$h: fast mode: strike counted although \$FWD is already gone" || bad "$h: strike 1 (the mode must come from the mark): $(ls $T/sys)"
    # 第二次，这回是 GO 超时的另一种写法（书库整个没应答）+ 书库确实不行了（探测不答）：照样重启，写 kui-fast.bad
    echo 700 > $T/now; echo freeze > $T/w/fw/mode; run "fw_home_mark"; gone; msg 8 "appmgrd: E appmgr:lipc_set_prop_fail:lipc_status=15,app=com.lab126.KPPMainApp,property=go"; : > $T/noprobe
    run "fw_home_check"; rm -f $T/noprobe; grep -q "initctl restart kppmainapp" $T/calls && grep -q "libfreeze=2" $T/sys/kui-fast.bad 2>/dev/null && ok "$h: second GO-timeout wording with a dead library: restarted; second strike switches fast return off" || bad "$h: strike 2 / second wording: $(cat $T/calls | tr '\n' '|') bad=$(cat $T/sys/kui-fast.bad 2>/dev/null)"
    # 同一种写法，但书库只是慢（进程在、没被调试器停住、探测答 go）：不重启，只关框，不计数
    rm -f $T/sys/kui-fast.freeze $T/sys/kui-fast.bad; echo 900 > $T/now; echo freeze > $T/w/fw/mode; run "fw_home_mark"; gone; msg 9 "lipcd: property=go, publisher=com.lab126.KPPMainApp:Timed out waiting for sync prop access to complete"
    run "fw_home_check"; ! grep -q "initctl restart" $T/calls && grep -q "pillowAlert" $T/calls && [ ! -f $T/sys/kui-fast.freeze ] && ok "$h: same wording but the library is only slow: no restart, box closed, no strike" || bad "$h: slow library was restarted: $(cat $T/calls | tr '\n' '|')"
    # 调试器在跑（gdb）：算真的不行了
    echo 1100 > $T/now; echo freeze > $T/w/fw/mode; run "fw_home_mark"; gone; msg 1 "appmgrd: E app=com.lab126.KPPMainApp,property=go"; echo 99 > $T/pid.gdb
    run "fw_home_check"; rm -f $T/pid.gdb; grep -q "initctl restart kppmainapp" $T/calls && ok "$h: debugger attached (gdb running): treated as dead, restarted" || bad "$h: gdb case"
    # 默认方式（stop）下书库被杀：照样救，但不计数
    rm -f $T/sys/kui-fast.freeze $T/sys/kui-fast.bad; echo 1300 > $T/now; echo stop > $T/w/fw/mode; run "fw_home_mark"; gone; msg 2 "stackdumpd: Process PID: 4321 received Aborted"
    run "fw_home_check"; grep -q "initctl restart kppmainapp" $T/calls && [ ! -f $T/sys/kui-fast.freeze ] && ok "$h: default mode, 'received Aborted': rescued, no strike" || bad "$h: stop mode"
    # 别的程序崩了（进程号不是书库的）、书库好好的：什么都不做
    echo 1400 > $T/now; echo stop > $T/w/fw/mode; run "fw_home_mark"; gone; msg 3 "stackdumpd: Process PID: 999 received Aborted"
    run "fw_home_check"; [ ! -s $T/calls ] || ! grep -q "initctl\|pillowAlert" $T/calls && [ ! -s $T/log ] && ok "$h: another program aborted (not the library's pid): nothing done" || bad "$h: unrelated abort acted on: $(cat $T/calls | tr '\n' '|')"
    # 很晚才出事（第一遍没看到）：第二遍看到并处理
    echo 1500 > $T/now; echo stop > $T/w/fw/mode; run "fw_home_mark"; gone; echo "1590 pillow: show-system-alert:id=appmgrAppFailedFatal" > $T/late
    run "fw_home_check"; grep -q "pillowAlert.*appmgrAppFailedFatal" $T/calls && [ "$(cat $T/now)" -ge 1650 ] && ok "$h: error box that appears a minute later is caught by the second look" || bad "$h: late box missed: now=$(cat $T/now) $(cat $T/calls | tr '\n' '|')"
    # 上一次返回的检查还没跑完，用户已经又回了一次 Kindle（编号变了）：旧的那个不动手
    echo 1700 > $T/now; echo freeze > $T/w/fw/mode; run "fw_home_mark"; cp $T/w/home.mark $T/old.mark; gone; msg 1 "KPPMainApp: FREEZE DETECTED ON NATIVE THREAD"
    echo freeze > $T/w/fw/mode; run "fw_home_mark"; gone; cp $T/old.mark $T/w/home.mark
    run "fw_home_check"; ! grep -q "initctl\|pillowAlert" $T/calls && [ ! -f $T/sys/kui-fast.freeze ] && ok "$h: a newer return has happened: the older check steps aside (no second restart, no second strike)" || bad "$h: stale check acted: $(cat $T/calls | tr '\n' '|')"
    # 这期间又进了 Android：不动
    echo 1800 > $T/now; echo freeze > $T/w/fw/mode; run "fw_home_mark"; gone; msg 1 "KPPMainApp: FREEZE DETECTED ON NATIVE THREAD"; : > $T/w/fw/paused
    run "fw_home_check"; ! grep -q "initctl" $T/calls && ok "$h: android was started again meanwhile: hands off" || bad "$h: acted while android runs"; rm -f $T/w/fw/paused
    # 日志轮转（变短了）：整份算新的
    echo 2000 > $T/now; echo stop > $T/w/fw/mode; run "fw_home_mark"; gone; echo "Dec 22 18:09:00 kindle KPPMainApp: FREEZE DETECTED ON NATIVE THREAD" > $T/messages
    run "fw_home_check"; grep -q "initctl restart kppmainapp" $T/calls && ok "$h: log rotated: the whole new file is read" || bad "$h: rotation"
    # GO 超时，但书库活着也答话（“暂停”方式待久了回来，慢了一拍）：只关框，不重启
    : > $T/messages; echo 2050 > $T/now; echo park > $T/w/fw/mode; run "fw_home_mark"; gone; msg 1 "appmgrd: E Timed out waiting for app to finish GO"; msg 2 "pillow: alert appmgrAppFailedFatal"
    run "fw_home_check"; ! grep -q "initctl" $T/calls && grep -q 'pillowAlert.*appmgrAppFailedFatal.*hide' $T/calls && grep -q "closing the box" $T/log && ok "$h: GO timed out but the library app is alive and answers: only the box is closed" || bad "$h: GO timeout with a healthy library: $(cat $T/log) / $(grep -c initctl $T/calls)"
    # 同样的日志，书库不答话：重启
    : > $T/messages; echo 2100 > $T/now; echo park > $T/w/fw/mode; run "fw_home_mark"; gone; msg 1 "appmgrd: E Timed out waiting for app to finish GO"; : > $T/noprobe
    run "HOME_RESCUE_MAX=4 fw_home_check"; grep -q "initctl restart kppmainapp" $T/calls && ok "$h: GO timed out and the library app does not answer: restarted" || bad "$h: GO timeout with a silent library not restarted"; rm -f $T/noprobe
    # 同样的日志，书库进程没了：重启
    : > $T/messages; echo 2150 > $T/now; echo park > $T/w/fw/mode; run "fw_home_mark"; gone; msg 1 "appmgrd: E Timed out waiting for app to finish GO"; mv $T/pid.lib $T/pid.lib.off
    run "HOME_RESCUE_MAX=4 fw_home_check"; grep -q "initctl restart kppmainapp" $T/calls && ok "$h: GO timed out and the library app is gone: restarted" || bad "$h: GO timeout with no library not restarted"; mv $T/pid.lib.off $T/pid.lib
    # 没有记号：不做事；HOME_CHECK=0：不做事
    run "fw_home_check"; [ ! -s $T/calls ] && ok "$h: no mark: nothing" || bad "$h: ran without a mark"
    echo 2200 > $T/now; run "fw_home_mark"; echo "x FREEZE DETECTED ON NATIVE THREAD" >> $T/messages; run "HOME_CHECK=0 fw_home_check"; [ ! -s $T/calls ] && ok "$h: HOME_CHECK=0 turns it off" || bad "$h: cannot be turned off"
    # 解冻前先记行数：发 start 之前弹的框也算在这次检查里
    : > $T/messages; msg 1 "a"; msg 2 "b"; echo 2400 > $T/now; run "fw_home_mark0"; msg 3 "pillow: show-system-alert:id=appmgrAppFailedFatal (before start)"; echo stop > $T/w/fw/mode; run "fw_home_mark"
    case "$(cat $T/w/home.mark)" in "2400 2 stop "[0-9]*) true ;; *) false ;; esac && [ ! -f $T/w/home.n0 ] && ok "$h: the line count taken before the thaw is the one that counts" || bad "$h: mark0: $(cat $T/w/home.mark)"
    gone; run "fw_home_check"; grep -q "pillowAlert.*appmgrAppFailedFatal" $T/calls && ok "$h: a box that popped up before start was sent is closed too" || bad "$h: pre-start box left"
    # 刚回 Kindle 又进 Android：发 start 才 4 秒 → 再等 8 秒；过了 12 秒 → 不等；没有记录 → 不等
    echo 2900 > $T/now; run "fw_home_mark"; echo 2904 > $T/now; run "fw_home_settle"; [ "$(cat $T/now)" = 2912 ] && grep -q "giving the library app up to 8s" $T/log && [ ! -f $T/w/home.sent ] && ok "$h: re-entering 4 s after the home request: waits the remaining 8 s" || bad "$h: settle: now=$(cat $T/now) $(cat $T/log)"
    # 书库已经做完（日志里有 STARTED）：一秒都不等；等的过程中做完了：马上往下走；只有 GO_SENT 不算做完
    echo 2950 > $T/now; run "fw_home_mark"; msg 4 "appmgrd: I lipc_id=com.lab126.KPPMainApp,state=STARTED"; echo 2952 > $T/now; run "fw_home_settle"; [ "$(cat $T/now)" = 2952 ] && [ ! -s $T/log ] && ok "$h: the library app already finished (STARTED in the log): no wait at all" || bad "$h: waited although STARTED was logged: now=$(cat $T/now)"
    echo 2960 > $T/now; run "fw_home_mark"; msg 5 "appmgrd: I lipc_id=com.lab126.KPPMainApp,state=GO_SENT"; echo "2965 appmgrd: I lipc_id=com.lab126.KPPMainApp,state=STARTED" > $T/late; echo 2962 > $T/now; run "fw_home_settle"; [ "$(cat $T/now)" -le 2966 ] && [ "$(cat $T/now)" -ge 2965 ] && grep -q "finished, going on" $T/log && ok "$h: GO_SENT alone is not enough; goes on as soon as STARTED appears" || bad "$h: early exit: now=$(cat $T/now) $(cat $T/log | tr '\n' '|')"
    echo 3000 > $T/now; run "fw_home_mark"; echo 3030 > $T/now; run "fw_home_settle"; [ "$(cat $T/now)" = 3030 ] && [ ! -s $T/log ] && ok "$h: re-entering later: no wait" || bad "$h: settle waited needlessly"
    echo 3100 > $T/now; run "fw_home_settle"; [ "$(cat $T/now)" = 3100 ] && ok "$h: no home request on record: no wait" || bad "$h: settle without a record"
    rm -rf $T
    # _fw_tmo：没有 vd_timeout 时用 timeout 命令（新老两种写法），都没有才直接执行
    T=$(mktemp -d); mkdir -p $T/bin
    printf '#!/bin/sh\n[ "$1" = "-t" ] && exit 1\necho "timeout $*" >> %s/calls\nshift; exec "$@"\n' $T > $T/bin/timeout; chmod +x $T/bin/timeout
    { sed -n '/^_fw_tmo() {/,/^}/p' $F; } > $T/f.sh
    o=$(PATH=$T/bin:$PATH sh -c ". $T/f.sh; _fw_tmo 7 echo hello"); [ "$o" = hello ] && grep -q "^timeout 7 echo hello" $T/calls && ok "$h: _fw_tmo falls back to the timeout command when vd_timeout is not loaded" || bad "$h: _fw_tmo fallback: [$o] $(cat $T/calls 2>/dev/null)"
    o=$(sh -c "vd_timeout() { shift; echo via-vd; }; . $T/f.sh; _fw_tmo 7 echo hello"); [ "$o" = via-vd ] && ok "$h: _fw_tmo still prefers vd_timeout when it exists" || bad "$h: _fw_tmo: [$o]"
    rm -rf $T
    # 接线
    n1=$(grep -n '^        fw_home_mark$' $F | head -1 | cut -d: -f1)
    [ -n "$n1" ] && grep -q "type fw_home_check >/dev/null 2>&1 && { fw_home_check & };" $F && ok "$h: kindle_home marks before start; the after-return job runs the check" || bad "$h: wiring"
    grep -q 'kh_max_s=${KH_GO_MAX:-60}' $F && grep -q 'initctl status kppmainapp 2>/dev/null | grep -q "start/"; then' $F && ok "$h: kindle_home waits longer (up to 60 s) while the library app is still starting" || bad "$h: no extended wait"
    grep -q 'grep -q libfreeze "$SYS/kui-fast.bad"' $S && grep -q 'rm -f "$SYS/kui-fast.bad" "$SYS/kui-fast.freeze"' $S && ok "$h: settings: libfreeze disables fast return on any memory size; choosing it again clears both marks" || bad "$h: settings"
    n1=$(grep -n '^framework_stop() {' $F | cut -d: -f1); n2=$(grep -n 'type fw_home_settle >/dev/null 2>&1 && fw_home_settle' $F | cut -d: -f1); n3=$(awk -v n="$n1" 'NR > n && /^    fb_geom$/ { print NR; exit }' $F)
    [ -n "$n1" ] && [ -n "$n2" ] && [ -n "$n3" ] && [ "$n1" -lt "$n2" ] && [ "$n2" -lt "$n3" ] && ok "$h: framework_stop lets the home request settle before touching the Kindle UI" || bad "$h: settle not wired ($n1 $n2 $n3)"
    n0=$(grep -n 'fw_home_mark0     # 解冻书库之前' $F | cut -d: -f1); n2=$(grep -n '^    fw_unfreeze$' $F | cut -d: -f1)
    [ -n "$n0" ] && [ -n "$n2" ] && [ "$n0" -lt "$n2" ] && ok "$h: framework_start counts the log lines before the thaw" || bad "$h: mark0 wiring ($n0 $n2)"
    # 预防：书库程序解冻后先给它让路（优先级；renice 用绝对值写法，BusyBox 的 -n 是增量）。和 Mini 0.4.115 一样
    T=$(mktemp -d); mkdir -p $T/bin
    printf '#!/bin/sh\necho "renice $*" >> %s/calls\n' $T > $T/bin/renice; printf '#!/bin/sh\necho 4321\n' > $T/bin/pidof; chmod +x $T/bin/*
    { echo 't() { echo "$*" >> '$T'/log; }'; sed -n '/^fw_lib_boost() {/,/^}/p' $F; } > $T/f.sh
    PATH=$T/bin:$PATH FW_LIB_BOOST_S=1 sh -c ". $T/f.sh; fw_lib_boost; wait"
    grep -q "^renice -10 -p 4321$" $T/calls && grep -q "^renice 0 -p 4321$" $T/calls && ! grep -q "renice -n" $T/calls && grep -q "gets priority" $T/log && ok "$h: thawed library app is boosted to -10, then set back to 0 (absolute values, no -n)" || bad "$h: boost: $(cat $T/calls 2>/dev/null | tr '\n' ';')"
    # 书库程序不在时什么都不做
    printf '#!/bin/sh\nexit 1\n' > $T/bin/pidof; rm -f $T/calls
    PATH=$T/bin:$PATH sh -c ". $T/f.sh; fw_lib_boost; wait"; [ ! -f $T/calls ] && ok "$h: no library app, nothing reniced" || bad "$h: reniced without a pid"
    rm -rf $T
    n3=$(grep -n '\[ -n "$_fw_lib_frozen" \] && fw_lib_boost' $F | cut -d: -f1); n4=$(grep -n "_fw_lib_frozen=; grep -q '^KPPMainApp ' \$FWD/frozen" $F | cut -d: -f1)
    [ -n "$n3" ] && [ -n "$n4" ] && [ "$n4" -lt "$n2" ] && [ "$n2" -lt "$n3" ] && ok "$h: framework_start: notes whether the library was frozen, thaws, boosts" || bad "$h: boost wiring ($n4 $n2 $n3)"
    if [ $h = legacy ]; then
        grep -q '_fw_bgd=0; \[ -n "$_fw_lib_frozen" \] && _fw_bgd=${FW_BG_DELAY:-8}' $F && grep -q '{ \[ "$_fw_bgd" = 0 \] || sleep $_fw_bgd; }; for s in $fw_bg' $F && ok "$h: other services start a few seconds later after a thaw" || bad "$h: delayed start"
    fi
    # “暂停 / keep / freeze”方式回来走的后台那一支也要记回主页记号，而且在删 $FWD 之前（legacy 没有这一支，都走 kindle_home）
    if [ $h != legacy ]; then
        m1=$(grep -n '\[ -f /etc/upstart/kppmainapp.conf \] && type fw_home_mark >/dev/null 2>&1 && fw_home_mark' $F | cut -d: -f1)
        m2=$(grep -n "setsid sh -c 'sleep 1; i=0; until lipc-probe com.lab126.KPPMainApp" $F | cut -d: -f1)
        m3=$(awk -v n="$m2" 'NR > n && /rm -rf \$FWD/ { print NR; exit }' $F)
        [ -n "$m1" ] && [ -n "$m2" ] && [ -n "$m3" ] && [ $((m1 + 1)) = "$m2" ] && [ "$m2" -lt "$m3" ] && ok "$h: the detached home request (park / keep / freeze) leaves a mark too, before \$FWD is removed" || bad "$h: detached branch mark wiring ($m1 $m2 $m3)"
    else
        ! grep -q "setsid sh -c 'sleep 1; i=0; until lipc-probe com.lab126.KPPMainApp" $F && ok "$h: no detached home request here (always kindle_home)" || bad "$h: has a detached home request without a mark"
    fi
    sh -n $F && sh -n $S || bad "$h: syntax"
done
[ $fail = 0 ] && echo "home-check-test: PASS" || { echo "home-check-test: FAIL"; exit 1; }
