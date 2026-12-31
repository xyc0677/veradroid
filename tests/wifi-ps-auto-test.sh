#!/bin/sh
# Wi-Fi 智能省电（WIFI_PS=auto，host/*/boot/lib/network.sh wifi_ps_tick + action.sh poke）。用假的 iw（状态放文件里）跑：
#   - 没人碰、没下载：省电保持开着（不动 Kindle 的设置）
#   - 摸过屏（$W/lastinput 或 $X/lasttouch 在 WIFI_ACTIVE_S 秒内）：关省电，标记 $W/wifi.ps；超过 WIFI_ACTIVE_S 秒没碰就恢复
#   - 静读：摸着屏但 WIFI_QUIET_S 秒没走网络 -> 开回省电（wifi.quiet），翻页不再关；看到流量再关
#   - 迟滞：刚下载过（wifi.busy 180 秒内）不因为“没人碰”就马上恢复
#   - WIFI_ACTIVE_S=0：回到只看传书 / 下载；on / off 两档照旧
#   - 驱动切不了（iw set 失败）：记 $W/wifi.psna，以后不再反复调 iw；没有 iw / iwconfig 也一样跳过
#   - 墙上时钟往回拨（lastinput 在“未来”很远）：不算有人在用
#   - action.sh poke：摸屏那一下直接关省电；冻结 / 已关 / psna 时不调 iw
# 用法：sh tests/wifi-ps-auto-test.sh   全过输出 ok
cd "$(dirname "$0")/.." || exit 2
REPO=$(pwd)
fail() { echo "FAIL: $*"; exit 1; }
cmp -s host/pw6/boot/lib/network.sh host/k49/boot/lib/network.sh || fail "host/k49/boot/lib/network.sh differs from host/pw6"
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
# 假 iw：iw dev <d> get power_save / iw dev <d> set power_save on|off；IW_FAIL_SET=1 模拟驱动不支持；每次调用记一行
mkdir -p $T/bin
cat > $T/bin/iw <<'EOF'
#!/bin/sh
echo "$*" >> "$IW_LOG"
[ "$1" = dev ] || exit 1
case "$3 $4" in
    "get power_save") echo "Power save: $(cat "$IW_STATE")" ;;
    "set power_save") [ "${IW_FAIL_SET:-0}" = 1 ] && { echo "command failed: Operation not supported (-95)" >&2; exit 161; }
                      echo "$5" > "$IW_STATE" ;;
    *) exit 1 ;;
esac
EOF
chmod +x $T/bin/iw
# 时间戳：GNU stat 才有 -c；macOS 上包一层
if stat -c %Y / >/dev/null 2>&1; then STATW=; else STATW=1; fi
mtime() { perl -e '$t=time+$ARGV[0]; utime $t,$t,$ARGV[1] or exit 1' -- "$1" "$2"; }   # mtime <相对现在的秒> <文件>

run() { # run <线> <脚本>：在干净的 W / X / 假 sys 里 source network.sh 后执行脚本，输出脚本的 echo
    h=$1; shift
    rm -rf $T/w $T/x $T/sys $T/iw.*; mkdir -p $T/w $T/x/ctl $T/sys/wlan0/statistics
    echo up > $T/sys/wlan0/operstate; echo 1000 > $T/sys/wlan0/statistics/rx_bytes
    printf 'Iface\tDestination\tGateway\nwlan0\t00000000\t0101A8C0\n' > $T/route
    echo "5000.00 1.00" > $T/uptime
    echo on > $T/iw.state; : > $T/iw.log
    PATH=$T/bin:$PATH W=$T/w X=$T/x NET_SYS=$T/sys NET_ROUTE_PROC=$T/route NET_UPTIME=$T/uptime \
        IW_STATE=$T/iw.state IW_LOG=$T/iw.log STATW=$STATW T=$T sh -c '
        t() { echo "LOG $*" >> $T/log; }
        [ -n "$STATW" ] && stat() { shift 2; for f; do [ -e "$f" ] && /usr/bin/stat -f %m "$f"; done; }
        mtime() { perl -e "\$t=time+\$ARGV[0]; utime \$t,\$t,\$ARGV[1] or exit 1" -- "$1" "$2"; }
        up() { echo "$1.00 1.00" > $T/uptime; }
        ps() { echo "$(cat $T/iw.state)$( [ -f $W/wifi.ps ] && echo +m)$( [ -f $W/wifi.psna ] && echo +na)"; }
        . '"$REPO"'/host/'$h'/boot/lib/network.sh
        '"$*" 2>&1
}

for h in pw6 k49 legacy; do
    f=host/$h/boot/lib/network.sh
    sh -n $f || fail "syntax $f"
    sh -n host/$h/boot/action.sh || fail "syntax host/$h/boot/action.sh"

    # 1 没人碰：不动
    got=$(run $h 'wifi_ps_tick; ps')
    [ "$got" = on ] || fail "$h idle: got [$got], want on"

    # 2 刚摸过（poke 的 lastinput）：关省电 + 标记；30 秒后还在窗口里：保持；70 秒没碰：恢复
    got=$(run $h 'touch $W/lastinput; wifi_ps_tick; a=$(ps)
        mtime -30 $W/lastinput; up 5020; wifi_ps_tick; b=$(ps)
        mtime -70 $W/lastinput; up 5040; wifi_ps_tick; c=$(ps)
        echo "$a $b $c"')
    [ "$got" = "off+m off+m on" ] || fail "$h touch window: got [$got], want [off+m off+m on]"

    # 2b 静读：一直在翻页（lastinput 一直新）但 45 秒没走网络 -> 开回省电并记 wifi.quiet；之后来一次 6 KB 的进度同步 -> 不关；
    #    走网络（16 KB 以上、远不到“下载”）-> 关；
    #    再静 45 秒 -> 开；WIFI_QUIET_S=0 时摸着屏就一直关
    got=$(run $h 'touch $W/lastinput; wifi_ps_tick; a=$(ps)
        up 5020; touch $W/lastinput; wifi_ps_tick; b=$(ps)
        up 5050; touch $W/lastinput; wifi_ps_tick; c=$(ps)$([ -f $W/wifi.quiet ] && echo +q)
        up 5070; echo 7000 > $NET_SYS/wlan0/statistics/rx_bytes; touch $W/lastinput; wifi_ps_tick; x4=$(ps)
        up 5090; echo 41000 > $NET_SYS/wlan0/statistics/rx_bytes; touch $W/lastinput; wifi_ps_tick; e=$(ps)$([ -f $W/wifi.quiet ] && echo +q)
        up 5110; touch $W/lastinput; wifi_ps_tick; f=$(ps)
        up 5140; touch $W/lastinput; wifi_ps_tick; g=$(ps)
        echo "$a $b $c $x4 $e $f $g"')
    [ "$got" = "off+m off+m on+q on off+m off+m on" ] || fail "$h quiet reading: got [$got], want [off+m off+m on+q on off+m off+m on]"
    got=$(run $h 'touch $W/lastinput; WIFI_QUIET_S=0 wifi_ps_tick; up 5100; touch $W/lastinput; WIFI_QUIET_S=0 wifi_ps_tick; ps')
    [ "$got" = off+m ] || fail "$h WIFI_QUIET_S=0: got [$got], want off+m"
    # 2c FB #427：静读单页超过 60 秒（如 100 秒）保留 wifi.quiet、翻页不抖动；超过 WIFI_QUIET_CLEAR_S（300 秒）或出现真实网络流量才清掉
    got=$(run $h 'echo 4000 > $W/wifi.quiet; touch $W/lastinput; mtime -100 $W/lastinput; wifi_ps_tick; a=$([ -f $W/wifi.quiet ] && echo q || echo noq)
        up 5020; touch $W/lastinput; wifi_ps_tick; b=$(ps)
        mtime -360 $W/lastinput; up 5040; wifi_ps_tick; c=$([ -f $W/wifi.quiet ] && echo q || echo noq)
        up 5060; touch $W/lastinput; wifi_ps_tick; d=$(ps)
        echo "$a $b $c $d"')
    [ "$got" = "q on noq off+m" ] || fail "$h quiet hold/clear: got [$got], want [q on noq off+m]"
    got=$(run $h 'echo 4000 > $W/wifi.quiet; touch $W/lastinput; mtime -100 $W/lastinput; wifi_ps_tick; up 5020; echo 41000 > $NET_SYS/wlan0/statistics/rx_bytes; wifi_ps_tick; [ -f $W/wifi.quiet ] && echo q || echo noq')
    [ "$got" = "noq" ] || fail "$h quiet cleared on traffic: got [$got], want [noq]"

    # 3 veradroid-input 的 $X/lasttouch 也算
    got=$(run $h 'touch $X/lasttouch; wifi_ps_tick; ps')
    [ "$got" = off+m ] || fail "$h lasttouch: got [$got], want off+m"

    # 4 迟滞：刚下载过（rx ≥ 64 KB/s），之后不碰屏：180 秒内不恢复，之后恢复
    got=$(run $h 'wifi_ps_tick; echo 5000000 > $NET_SYS/wlan0/statistics/rx_bytes; up 5020; wifi_ps_tick; a=$(ps)
        up 5100; wifi_ps_tick; b=$(ps); up 5250; wifi_ps_tick; c=$(ps); echo "$a $b $c"')
    [ "$got" = "off+m off+m on" ] || fail "$h busy hold: got [$got], want [off+m off+m on]"

    # 5 WIFI_ACTIVE_S=0：只看下载，摸屏不关
    got=$(run $h 'touch $W/lastinput; WIFI_ACTIVE_S=0 wifi_ps_tick; ps')
    [ "$got" = on ] || fail "$h WIFI_ACTIVE_S=0: got [$got], want on"

    # 6 WIFI_PS=on 摸屏也不关；WIFI_PS=off 没人碰也关；从 off 切回 on 会恢复
    got=$(run $h 'touch $W/lastinput; WIFI_PS=on wifi_ps_tick; a=$(ps); WIFI_PS=off wifi_ps_tick; b=$(ps); WIFI_PS=on wifi_ps_tick; c=$(ps); echo "$a $b $c"')
    [ "$got" = "on off+m on" ] || fail "$h on/off: got [$got], want [on off+m on]"

    # 7 Kindle / 用户本来就关着省电：不加标记，没人碰也不去开
    got=$(run $h 'echo off > $IW_STATE; touch $W/lastinput; wifi_ps_tick; mtime -300 $W/lastinput; up 5300; wifi_ps_tick; ps')
    [ "$got" = off ] || fail "$h kindle-off: got [$got], want off"

    # 8 驱动切不了：记 psna，下一轮不再调 iw set
    got=$(run $h 'touch $W/lastinput; IW_FAIL_SET=1 wifi_ps_tick; a=$(ps); n1=$(wc -l < $IW_LOG)
        up 5020; IW_FAIL_SET=1 wifi_ps_tick; n2=$(wc -l < $IW_LOG); echo "$a $((n2 - n1))"; grep -c "can not be switched" $T/log')
    [ "$(echo $got)" = "on+na 0 1" ] || fail "$h unsupported driver: got [$(echo $got)], want [on+na 0 1]"

    # 9 没有 iw 也没有 iwconfig：跳过（psna），不报错
    if ! PATH=/bin:/usr/bin command -v iw >/dev/null 2>&1 && ! PATH=/bin:/usr/bin command -v iwconfig >/dev/null 2>&1; then
        got=$(run $h 'PATH=/bin:/usr/bin; touch $W/lastinput; wifi_ps_tick; [ -f $W/wifi.psna ] && echo na')
        [ "$got" = na ] || fail "$h no tools: got [$got], want na"
    fi

    # 10 lastinput 在“未来” 10 分钟（墙上时钟往回拨过）：不算有人在用
    got=$(run $h 'touch $W/lastinput; mtime 600 $W/lastinput; wifi_ps_tick; ps')
    [ "$got" = on ] || fail "$h future stamp: got [$got], want on"

    # 11 action.sh poke：把写死的路径换成临时目录后直接跑
    for c in plain frozen marked quiet; do
        rm -rf $T/w $T/x $T/vd $T/sys $T/log; mkdir -p $T/w $T/x/ctl $T/vd/boot/lib $T/sys/wlan0 $T/s
        cp $f $T/vd/boot/lib/network.sh
        printf 'Iface\tDestination\tGateway\nwlan0\t00000000\t0101A8C0\n' > $T/route
        echo on > $T/iw.state; : > $T/iw.log
        case $c in frozen) touch $T/w/frozen ;; marked) touch $T/w/wifi.ps ;; quiet) touch $T/w/wifi.quiet ;; esac
        sed -e "s#^VD=.*#VD=$T/vd#" -e "s#^W=.*#W=$T/w#" -e "s#^SYS=.*#SYS=$T/s#" host/$h/boot/action.sh > $T/action.sh
        PATH=$T/bin:$PATH NET_SYS=$T/sys NET_ROUTE_PROC=$T/route IW_STATE=$T/iw.state IW_LOG=$T/iw.log POKE_DELAY_MS=0 sh $T/action.sh poke >/dev/null 2>&1
        [ -f $T/w/lastinput ] || fail "$h poke $c: lastinput not touched"
        st=$(cat $T/iw.state)$( [ -f $T/w/wifi.ps ] && echo +m); n=$(wc -l < $T/iw.log | tr -d ' ')
        case $c in
            plain)  [ "$st" = off+m ] || fail "$h poke: state [$st], want off+m"
                    grep -q "wifi: power saving off (touch)" $T/s/veradroid.log || fail "$h poke: no log line" ;;
            frozen) [ "$st $n" = "on 0" ] || fail "$h poke while frozen: [$st $n], want [on 0]" ;;
            marked) [ "$n" = 0 ] || fail "$h poke when already off: called iw $n times" ;;
            quiet)  [ "$st $n" = "on 0" ] || fail "$h poke while quiet reading: [$st $n], want [on 0]" ;;
        esac
    done
done
# Mini 的单应用积极省电不许和智能省电打架（另一个仓库，这里只查三条线的看门狗里没有这种强开）
for h in pw6 k49 legacy; do
    grep -q 'set power_save on' host/$h/boot/lib/watchdog.sh && fail "$h watchdog forces power_save on outside network.sh"
done
echo "wifi-ps-auto-test: ok"
