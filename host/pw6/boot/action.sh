#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# 手势动作：由 veradroid-input 调用。 用法：sh action.sh <名字> [参数]
# 名字：touchlock（触摸锁着时碰了屏幕：桌面提示怎么解开）clear（整屏刷新）invert（反色）light + / -（前光）warmth + / -（色温）panel（下拉面板）tl tr bl br（四角长按）poke（有人在用，别让 Kindle 睡）
#       eb <动作>（底边分三段 G_EDGE_THIRDS：veradroid-input 已经按 G_EB_L / G_EB_M / G_EB_R / G_EB_HOLD 选好动作，"back" 它自己发键，不经过这里）
#       hint back（veradroid-input 自己发了返回键，这里只画提示）
# 四角长按（G_TL/G_TR/G_BL/G_BR；左下角默认 kindle，其余 none）、双指轻点（G_TWO_TAP_ACT，默认 clear）、双指长按（G_TWO_LONG_ACT，默认 invert）能绑的动作
# （白名单，见 run_action；docs/host-settings.md 有完整列表）：
#   none back home panel switch kindle clear invert stop                       （原有，名字不变）
#   frontlight lighton lightoff  前光开关 / 开 / 关      sleep  立即休眠（屏保）     restart  重启 Android
#   screenshot  截图（存到 Android 的 Screenshots）      wifi  Wi-Fi 开关            refresh = clear，return = kindle（别名）
#   app.<包名>  打开指定应用（例如 app.com.tencent.weread.eink）
#   appopt  前台应用的显示设置（桌面的“应用优化”页；前台是桌面时打开下拉面板）。底边左段上划的默认动作
VD=${VD:-/mnt/base-us/veradroid}
W=/dev/shm/veradroid
X=$W/kfb
SYS=/mnt/base-us/system/veradroid
# poke 推后再做（翻页卡顿 #614，12-25）：触摸程序在“离上次续期满 20 秒后的第一次点按”抬手时起这个脚本——正常阅读（几十秒
# 翻一页）时就是每次翻页的那一下，连着快翻时 20 秒内不会再起。以前脚本当场读配置、touch、lipc-set-prop，没关 Wi-Fi 省电时还要
# 读一遍 network.sh：四五个进程正好和应用出下一页、显示桥刷屏抢 CPU（单核机型最明显：“停一会儿再翻页会卡、连着翻不卡”）。
# 现在只当场记下“刚摸过”（改 $W/lastinput 的时间，不起进程；看门狗的 touch_quiet 靠它让路），其余等 POKE_DELAY_MS（默认 1500）
# 毫秒、这一页出完再做：给 powerd 续期、关 Wi-Fi 省电都不差这一秒半。POKE_DELAY_MS=0 = 和以前一样当场做；最多 5000。
if [ "$1" = poke ]; then
    [ -f "$X/ctl/sleep" ] || [ -f "$W/saver_frozen" ] && exit 0
    true 2>/dev/null > "$W/lastinput" || :   # 最近一次触摸（后台预编译、Wi-Fi 省电、看门狗让路都只看它的修改时间）。不用 “:”：它重定向失败会让整个脚本退出
    [ -f "$SYS/settings.conf" ] && . "$SYS/settings.conf"
    case "${POKE_DELAY_MS:-1500}" in
        0|*[!0-9]*) ;;
        *) _pd=${POKE_DELAY_MS:-1500}; [ "$_pd" -gt 5000 ] && _pd=5000
           usleep "${_pd}000" 2>/dev/null || sleep $(( (_pd + 999) / 1000 )) ;;
    esac
fi
# #511 快速通道：顶部下拉面板等高频交互手势先于日志/配置读取立刻原子写入 ctl/act.*，让 HostService inotify 立刻唤醒
_act_sent=
case "$1" in
    panel)
        if [ -d "$X/ctl" ] && : > "$X/ctl/.act.panel.$$" 2>/dev/null && mv -f "$X/ctl/.act.panel.$$" "$X/ctl/act.panel" 2>/dev/null; then
            _act_sent=panel
        fi ;;
    eb)
        case "$2" in
            panel|home|switch|appopt|stats|clean)
                if [ -d "$X/ctl" ] && : > "$X/ctl/.act.$2.$$" 2>/dev/null && mv -f "$X/ctl/.act.$2.$$" "$X/ctl/act.$2" 2>/dev/null; then
                    _act_sent=$2
                fi ;;
        esac ;;
esac
# 日志在内存盘里：不记 poke（每次触摸一条），超过 64 KB 就截掉前一半
AL=/dev/shm/veradroid-actions.log
if [ "$1" != poke ]; then
    [ -f "$AL" ] && [ "$(wc -c < $AL 2>/dev/null || echo 0)" -gt 65536 ] && { tail -c 32768 $AL > $AL.tmp 2>/dev/null && mv -f $AL.tmp $AL; }
    echo "[$(date +%T)] action $1 $2" >> $AL
fi
_m=
if [ -r "$SYS/model" ]; then read -r _m < "$SYS/model" 2>/dev/null || true
elif [ -r "$X/model" ]; then read -r _m < "$X/model" 2>/dev/null || true; fi
[ -n "$_m" ] && [ -f "$VD/models/$_m.conf" ] && . "$VD/models/$_m.conf"
[ -f $SYS/settings.conf ] && . $SYS/settings.conf
# 给宿主的命令（FIFO，宿主没在听也不会卡住这个脚本）
send() { _p=$(cat $W/cmd.pid 2>/dev/null); [ -n "$_p" ] && kill -0 "$_p" 2>/dev/null || return 0; _k=$(cat $W/cmd.tok 2>/dev/null); ( [ -n "$_k" ] && printf '\n%s %s\n' "$_k" "$1" || echo "$1" ) > $X/ctl/cmd & }   # 没人监听就不发，否则每个手势留下一个永远阻塞的进程。stop / restart 要带宿主的密钥（cmd.sh 的门，审计 r108 #3）；开头的换行把应用留在 FIFO 里的半行截断
# ---- 手势提示（docs/gesture-hint.md）：宿主自己让显示桥画一个“方块”小牌子（图标 + 粗体中文 + 英文小字），Android 卡住也看得到 ----
# GESTURE_HINT=all（默认：每个手势都提示）| stuck（只在 Android 没有响应时提示）| off
# POS = 牌子贴着哪条边 / 哪个角（t b l r tl tr bl br，逻辑画面的方向，旋转由显示桥处理），由下面的分派设置
POS=t
# 写显示桥的 FIFO：它恰好在检查之后退出的话，打开 FIFO 会一直等读者。放到后台、3 秒后还没写完就放弃
fifo_put() { ( echo "$1" > $X/epd.fifo ) & fp=$!; ( sleep 3; kill $fp 2>/dev/null ) </dev/null >/dev/null 2>&1 & }
badge() {   # badge <毫秒> <位置> <图标> <英文小字>|<中文>[|<第二行>]
    _p=$(cat $W/epd.pid 2>/dev/null); [ -p $X/epd.fifo ] && [ -n "$_p" ] && kill -0 "$_p" 2>/dev/null || return 0
    fifo_put "BADGE $1 $2 $3 $4"
}
hint() { [ "${GESTURE_HINT:-all}" = all ] && badge 800 "$POS" "$1" "$2"; return 0; }   # hint <图标> <文字>
# 卡住时告诉用户怎么回 Kindle：说真的绑了“回 Kindle”的宿主手势（默认是左下角长按）
escape_text() {
    for c in TL:左上 TR:右上 BL:左下 BR:右下; do
        eval "a=\${G_${c%%:*}:-none}"; [ "$c" = BL:左下 ] && a=${G_BL:-kindle}   # 左下角默认回到 Kindle（settings.sh）
        case "$a" in kindle|return) echo "长按${c#*:}角回到 Kindle"; return ;; esac
    done
    case "${G_TWO_LONG:-1}:${G_TWO_LONG_ACT:-invert}" in 1:kindle|1:return) echo "两指长按回到 Kindle"; return ;; esac
    case "${G_TWO_TAP:-1}:${G_TWO_TAP_ACT:-clear}" in 1:kindle|1:return) echo "两指轻点回到 Kindle"; return ;; esac
    echo "Android 可能卡住了，请稍候"
}
# 交给桌面（VeraHome 的 HostService）处理的手势：它收到就写 $X/home/act.ack 并把文件删掉。3 秒后文件还在且无 ack = Android 没接，换成“没有响应”，留 3 秒
watch_ctl() {   # watch_ctl <ctl 里的文件名>
    ( sleep 1
      [ -e "$X/ctl/$1" ] || exit 0
      if [ -f "$X/home/act.ack" ] && [ ! -L "$X/home/act.ack" ] && [ ! "$X/ctl/$1" -nt "$X/home/act.ack" ]; then
          _ack=$(head -n 1 "$X/home/act.ack" 2>/dev/null)
          [ "$_ack" = "$1" ] && exit 0
      fi
      # 休眠/LMK 杀掉 VeraHome HostService 时自动拉起并重投递一次，避免锁屏醒来后下拉面板无响应
      case "$1" in
          act.panel|act.home|act.switch|act.appopt|act.back|act.stats|act.clean)
              if [ ! -f "$W/saver_frozen" ] && [ ! -f "$W/frozen" ]; then
                  echo "[$(date +%T)] watch_ctl: $1 unacked after 1s, kicking HostService" >> $AL
                  send "hostsvc_kick $1"
                  sleep 2
                  [ -e "$X/ctl/$1" ] || exit 0
                  if [ -f "$X/home/act.ack" ] && [ ! -L "$X/home/act.ack" ] && [ ! "$X/ctl/$1" -nt "$X/home/act.ack" ]; then
                      _ack=$(head -n 1 "$X/home/act.ack" 2>/dev/null)
                      [ "$_ack" = "$1" ] && exit 0
                  fi
              fi ;;
      esac
      echo "[$(date +%T)] no response: $1" >> $AL
      [ "${GESTURE_HINT:-all}" = off ] || badge 3000 "$POS" stuck "NO RESPONSE|没有响应|$(escape_text)" ) </dev/null >/dev/null 2>&1 &
}
# 还在开机时（开机画面），手势回 Kindle 要 20 秒内做两次：第一次只在开机画面上写“再做一次”。手压着、保护壳压着、屏上有水时
# 左下角长按会误触发，安卓刚起来几秒就被停掉，看着像“怎么都启动不了”（PW2 用户日志：启动后 4 秒收到回 Kindle）
boot_exit_ok() {
    [ -f $W/booted ] || [ -f $X/ctl/booted ] || [ ! -f $W/splash.on ] && return 0
    _bn=; read -r _bn _ < /proc/uptime 2>/dev/null; _bn=${_bn%%.*}; _bl=; [ -f $W/exit.ask ] && read -r _bl < $W/exit.ask 2>/dev/null
    [ -n "$_bn" ] || return 0      # 读不到时间：不拦，一定要能退出
    case "$_bn$_bl" in *[!0-9]*) return 0 ;; esac
    if [ -n "$_bl" ] && [ $((_bn - _bl)) -ge 0 ] && [ $((_bn - _bl)) -le 20 ]; then rm -f $W/exit.ask; echo "[$(date +%T)] back to Kindle confirmed during boot" >> $AL; return 0; fi
    echo "$_bn" > $W/exit.ask; echo "[$(date +%T)] back-to-Kindle gesture during boot: waiting for a second one" >> $AL
    return 1
}
# 回到 Kindle 必须总能做到。命令监听一次只做一条：Android 换页卡死时它可能还卡在上一条命令里，exit 排在后面一直轮不到
# （2026-11-21 用户：番茄卡住后“回到 Kindle”没反应，只能强制重启；同一天 PW5 512 MB 的诊断里番茄编译把交换区占满）。
# 发出去 8 秒内没被接走（do_exit 一开始就写 $W/exit.ack）、Android 还开着又没冻结：自己起一个进程直接做（veradroid.sh --exit），
# 不经过命令监听。两边都做到了也没关系：do_exit 有锁，后到的那个什么都不做。
exit_send() {
    rm -f $W/exit.ack
    [ -f "$SYS/veradroid.log" ] && echo "[$(date +%T)] exit: asked by a gesture (${GEST:-?})" 2>/dev/null >> "$SYS/veradroid.log"
    send exit
    ( i=0
      while [ $i -lt 16 ]; do usleep 500000; [ -e $W/exit.ack ] || [ -f $W/frozen ] && exit 0; i=$((i + 1)); done
      _p=$(cat $W/pid 2>/dev/null); [ -n "$_p" ] && kill -0 "$_p" 2>/dev/null || exit 0
      echo "[$(date +%T)] exit not taken by the command listener in 8 s: veradroid.sh --exit" >> $AL
      cd / && exec setsid sh $VD/boot/veradroid.sh --exit ) </dev/null >/dev/null 2>&1 &
}
# 动作名 -> 做什么
run_action() {
    case "$1" in
        ''|none) ;;
        back|home|panel|switch|appopt|stats|clean)   # clean = 清理后台（#638）：桌面收到后和面板的“清后台”走同一条路，结果它自己提示
            # appopt / panel：桌面马上打开页面或面板，本身就是反馈（#511 避免顶部角标与面板抢 EPDC 刷新）；只在没有响应时提示
            case "$1" in back) hint back "BACK|返回" ;; home) hint home "HOME|桌面" ;; switch) hint switch "SWITCH APPS|切换" ;; esac
            # 每次都写一个新文件再改名（inotify 的 MOVED_TO，桌面每次都收得到）。以前是 touch：文件已经在的话（开机时桌面还没开始听、
            # 桌面进程被杀重启的那几秒里做了手势）touch 只改时间、桌面收不到事件，文件就一直留着，之后每次下划都是“没有响应”，
            # 直到重启 VeraDroid（用户诊断-20261120：开机时下划了一次，之后一整天应用里拉不出面板）。
            # 临时文件名以点开头：HostService 只认 act.*，不会把临时文件当手势吃掉；带 $$：连着两次手势不抢同一个临时文件
            [ "$_act_sent" = "$1" ] || { : > $X/ctl/.act.$1.$$ && mv -f $X/ctl/.act.$1.$$ $X/ctl/act.$1; }
            watch_ctl act.$1 ;;
        kindle|return) boot_exit_ok || return 0; hint kindle "KINDLE|回 Kindle"; exit_send ;;
        clear|refresh) hint clear "REFRESH|清残影"; _p=$(cat $W/epd.pid 2>/dev/null); [ -p $X/epd.fifo ] && [ -n "$_p" ] && kill -0 "$_p" 2>/dev/null && fifo_put "FULL ${UF:-U}" ;;   # T = 双指轻点，U = 别的手势：显示桥先把之前 3 秒的现场写进日志（S23）
        invert) hint invert "INVERT|反色"; send invert ;;
        stop) hint power "STOP|关闭 Android"; send stop ;;
        restart) hint restart "RESTART|重启 Android"; send restart ;;
        screenshot) send screenshot ;;       # 不先弹提示：会被拍进图里；存好后有“已截图”
        jank) hint clear "LAG NOTED|已记下卡顿"; send jankdump ;;   # 卡顿记录（JANKREC=1 时有内容，docs/jank.md）
        frontlight|lighton|lightoff)
            want=; frontlight "$1"
            case "$want" in off) hint light "LIGHT|前光 关" ;; on) hint light "LIGHT|前光 开" ;; esac ;;
        sleep|lock)
            # 立即休眠：和按一下电源键一样交给 powerd（它进屏保时 sleep_watch 冻结 Android、画屏保）。
            # powerButton 是 powerd 自己的“模拟电源键”属性；没有它的老固件退回 powerd_test -p
            lipc-set-prop -i com.lab126.powerd powerButton 1 2>/dev/null || powerd_test -p >/dev/null 2>&1 ;;
        wifi)
            # Wi-Fi 本身的状态（cmd disableInterfaces 的 wifi），不是飞行模式；飞行模式开着时算关（同 lib/common.sh wifi_state）
            v=$(lipc-hash-prop com.lab126.cmd disableInterfaces </dev/null 2>/dev/null | sed -n "s/^[[:space:]]*wifi = (\([0-9]*\)).*/\1/p" | head -1)
            case "$v" in 0) v=1 ;; 1) v=0 ;; *) v=$(lipc-get-prop com.lab126.cmd wirelessEnable 2>/dev/null) ;; esac
            [ "$(lipc-get-prop com.lab126.cmd wirelessEnable 2>/dev/null)" = 0 ] && v=0
            if [ "$v" = 1 ]; then hint wifi "WI-FI|Wi-Fi 关"; send "wifi 0"; else hint wifi "WI-FI|Wi-Fi 开"; send "wifi 1"; fi ;;
        app.*)
            # 打开指定应用：和 veradroid.sh 打开应用同一个通道（桌面的 HostService 监听 ctl/app）。包名只许普通字符
            pkg=${1#app.}
            case "$pkg" in ''|*[!A-Za-z0-9._]*) ;; *) hint app "OPEN APP|打开应用"; echo "$pkg" > $X/ctl/app.tmp && mv -f $X/ctl/app.tmp $X/ctl/app; watch_ctl app ;; esac ;;
    esac
}
# KS3 / KSC：powerd 的 fl* LIPC 会让 powerd SIGSEGV、Upstart 重启后亮度循环（cmd.sh / status.sh 早就改走 fp9967 sysfs）。
# 手势调光以前还直接 lipc-set-prop flIntensity / currentAmberLevel（2026-12-07 审计）：这两款改成读 ctl/status 里的逻辑值，
# 交给 cmd.sh 的 light / warmth（light_set / warmth_set，四通道 sysfs）。
fp_model() { case "$(cat $SYS/model 2>/dev/null)" in ks3|ksc) return 0 ;; esac; return 1; }
fp_get() { sed -n "s/^$1=//p" $X/ctl/status 2>/dev/null | head -1; }
# 前光：frontlight = 开关（关之前记下亮度，开时恢复；记不到就开到一半），lighton / lightoff
frontlight() {
    if fp_model; then
        cur=$(fp_get light); case "$cur" in ''|*[!0-9]*) return 0 ;; esac
        case "$1" in lightoff) want=off ;; lighton) want=on ;; *) [ "$cur" -gt 0 ] && want=off || want=on ;; esac
        if [ $want = off ]; then [ "$cur" -gt 0 ] && echo "$cur" > $W/fl.saved; send "light 0"
        else
            [ "$cur" -gt 0 ] && return 0
            n=$(cat $W/fl.saved 2>/dev/null); case "$n" in ''|*[!0-9]*|0) max=$(fp_get lightmax); n=$(( ${max:-24} / 2 )) ;; esac
            send "light $n"
        fi
        return 0
    fi
    p=com.lab126.powerd; want=
    cur=$(lipc-get-prop $p flIntensity 2>/dev/null); case "$cur" in ''|*[!0-9]*) return 0 ;; esac
    wrm=0; [ "${HAS_WARMTH:-1}" = 0 ] || wrm=$(lipc-get-prop $p currentAmberLevel 2>/dev/null); case "$wrm" in ''|*[!0-9]*) wrm=0 ;; esac
    case "$1" in
        lightoff) want=off ;;
        lighton) want=on ;;
        *) [ "$((cur + wrm))" -gt 0 ] && want=off || want=on ;;
    esac
    [ $want = on ] && [ "$cur" -gt 0 ] && return 0
    [ "$(lipc-get-prop $p flAuto 2>/dev/null)" = 1 ] && lipc-set-prop -i $p flAuto 0 2>/dev/null
    if [ $want = off ]; then
        [ "$cur" -gt 0 ] && echo "$cur" > $W/fl.saved
        [ "$((cur + wrm))" -gt 0 ] && echo "$wrm" > $W/fl.saved_w
        [ "$wrm" -gt 0 ] && lipc-set-prop -i $p currentAmberLevel 0
        lipc-set-prop -i $p flIntensity 0
        send "light 0"      # KPW2 / KPW3 / Voyage 的 0 档还亮着：宿主命令那边会把背光也写 0（cmd.sh fl_off_sysfs），面板的亮度条也跟着变
    else
        n=$(cat $W/fl.saved 2>/dev/null)
        case "$n" in ''|*[!0-9]*|0) max=$(lipc-get-prop $p flMaxIntensity 2>/dev/null); n=$(( ${max:-24} / 2 )) ;; esac
        lipc-set-prop -i $p flIntensity "$n"
        w=$(cat $W/fl.saved_w 2>/dev/null); case "$w" in ''|*[!0-9]*|0) ;; *) [ "$wrm" -gt 0 ] || lipc-set-prop -i $p currentAmberLevel "$w" ;; esac
        send "light $n"
    fi
}
step() {   # $1 = 属性 $2 = + / -  按 1 档调，范围 0..最大
    if fp_model; then
        k=light; [ $1 = flIntensity ] || k=warmth
        cur=$(fp_get $k); max=$(fp_get lightmax); case "$cur" in ''|*[!0-9]*) return 0 ;; esac
        [ "$2" = "+" ] && n=$((cur + 1)) || n=$((cur - 1))
        [ $n -lt 0 ] && n=0; [ $n -gt ${max:-24} ] && n=${max:-24}
        send "$k $n"
        if [ $k = light ]; then hint light "LIGHT|亮度 $n/${max:-24}"; else hint warm "WARMTH|暖光 $n/${max:-24}"; fi
        return 0
    fi
    p=com.lab126.powerd
    cur=$(lipc-get-prop $p $1 2>/dev/null); max=$(lipc-get-prop $p flMaxIntensity 2>/dev/null)
    [ -n "$cur" ] && [ -n "$max" ] || return
    [ "$2" = "+" ] && n=$((cur + 1)) || n=$((cur - 1))
    # 手动调亮度：自动亮度开着时 powerd 会按传感器改回去，先关掉（cmd.sh light_set 同理）
    [ $1 = flIntensity ] && [ "$(lipc-get-prop $p flAuto 2>/dev/null)" = 1 ] && lipc-set-prop -i $p flAuto 0 2>/dev/null
    [ $n -lt 0 ] && n=0; [ $n -gt $max ] && n=$max
    lipc-set-prop -i $p $1 $n
    [ "$max" -gt 0 ] 2>/dev/null || return 0
    if [ $1 = flIntensity ]; then hint light "LIGHT|亮度 $n/$max"; else hint warm "WARMTH|暖光 $n/$max"; fi
}
GEST="$1${2:+ $2}"      # 记进日志：是哪个手势
case "$1" in
    clear)  POS=t; UF=T; run_action "${G_TWO_TAP_ACT:-clear}" ;;      # 双指轻点（veradroid-input 固定发 clear）
    shot)   POS=t; run_action screenshot ;;                     # 两根手指同时点两个对角，和 Kindle 自己的截图一样（#753）
    invert) POS=t; run_action "${G_TWO_LONG_ACT:-invert}" ;;    # 双指长按 2 秒（固定发 invert）
    light)  POS=l; step flIntensity "$2" ;;                     # 左半屏上下滑
    warmth) if [ "${HAS_WARMTH:-1}" = 0 ]; then [ "${G_TWO_SLIDE:-1}" = 1 ] && { POS=l; step flIntensity "$2"; }; exit 0; fi; POS=r; step currentAmberLevel "$2" ;;   # 右半屏上下滑（单冷光机型左亮右暖模式下自动回落调亮度）
    panel)  POS=t; run_action panel ;;
    tl) POS=tl; run_action "${G_TL:-none}" ;;
    tr) POS=tr; run_action "${G_TR:-none}" ;;
    bl) POS=bl; run_action "${G_BL:-kindle}" ;;                 # 默认回到 Kindle（settings.sh）
    br) POS=br; run_action "${G_BR:-none}" ;;
    eb) POS=b; run_action "$2" ;;                               # 底边分三段（veradroid-input 传来的是动作名，run_action 只认白名单）
    hint)   case "$2" in back) POS=b; hint back "BACK|返回" ;; esac ;;   # 底边上滑 / 双指左右滑：返回键已经由 veradroid-input 发出
    auto-rotate-0|auto-rotate-90|auto-rotate-180|auto-rotate-270)
            send "rotate ${1#auto-rotate-}" ;;
    # 触摸锁着时碰了屏幕（veradroid-input 最多 8 秒发一次）：让桌面弹一行字说怎么解开（牌子的字库里没有“锁”这些字）
    # 开机后正在悄悄打开常用应用（memkeep.sh appwarm，触摸锁是它临时加的）：不弹提示，让它马上回桌面、放开触摸
    touchlock) [ -f $W/appwarm.active ] && { : > $W/appwarm.abort; exit 0; }
               : > $X/ctl/.act.touchlock.$$ && mv -f $X/ctl/.act.touchlock.$$ $X/ctl/act.touchlock ;;
    poke)   [ -f "$X/ctl/sleep" ] || [ -f "$W/saver_frozen" ] && exit 0
            # 最近一次触摸（$W/lastinput）已经在脚本开头记过了
            # Wi-Fi 智能省电（WIFI_PS=auto，network.sh）：摸屏这一下就关省电，不等看门狗下一轮（最多 20 秒）；
            # 已经关着（wifi.ps）、驱动切不了（wifi.psna）、正在静读（wifi.quiet：翻页不联网，看门狗见到流量再关）、冻结 / 回到 Kindle 时什么都不做
            case "${WIFI_PS:-auto}" in on|off) ;; *)
                [ "${WIFI_ACTIVE_S:-60}" = 0 ] || [ -f $W/wifi.ps ] || [ -f $W/wifi.psna ] || [ -f $W/wifi.quiet ] || [ -f $W/frozen ] || [ -f $W/idlefz ] || [ ! -f $VD/boot/lib/network.sh ] || (
                    t() { echo "[$(date +%H:%M:%S) up=$(cut -d' ' -f1 /proc/uptime)] $*" >> $SYS/veradroid.log; }
                    . $VD/boot/lib/network.sh && wifi_ps_off touch
                ) </dev/null >/dev/null 2>&1 ;;
            esac
            lipc-set-prop -i com.lab126.powerd touchScreenSaverTimeout 1 2>/dev/null ;;
esac
