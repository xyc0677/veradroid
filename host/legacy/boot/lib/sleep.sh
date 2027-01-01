# SPDX-License-Identifier: GPL-3.0-or-later
# 休眠 / 屏保：电源键和闲置休眠仍归 Kindle 的 powerd（lab126_gui 没停）。powerd 进入 / 退出屏保时广播
# goingToScreenSaver / outOfScreenSaver：进入时让容器停止写屏（ctl/sleep），画屏保；退出时去掉标记并要求整屏重绘。
# 每次息屏实时从磁盘读取 KFB_SAVER_TRANS（sleep_watch 是开机时 fork 的独立子进程，绝不能依赖启动时的旧环境变量）
# 读小文件不起进程（看门狗一轮里七成的外部命令是 $(cat 小文件)，走查 12-25）。每个用到的文件自己带一份定义：有的库会被单独引用。
# fis <文件> <值>：文件第一行等于这个值（代替 [ "$(cat f 2>/dev/null)" = v ]）；rd <变量> <文件>：第一行读进变量，读不了时变量为空并返回 1。
fis() { _fi=; [ -r "$1" ] && { read -r _fi < "$1"; } 2>/dev/null; [ "$_fi" = "$2" ]; }
rd() { eval "$1="; [ -r "$2" ] || return 1; { read -r "$1" < "$2"; } 2>/dev/null; return 0; }
# 给“标准输出被丢掉的后台段”用的 t：直接写进日志文件。t 只写标准输出，在 ( … ) >/dev/null & 这样的段落里用它，一行都留不下
# （12-27 查 #691：真机日志里 53 次“待机关无线”，“醒来恢复无线”一次都没有——其实每次都做了，只是没记）。
type tl >/dev/null 2>&1 || tl() { t "$@" >> "${LOG:-/dev/null}" 2>/dev/null; return 0; }
saver_trans_on() {
    _st=
    [ -r "$X/settings" ] && _st=$(sed -n 's/^KFB_SAVER_TRANS=\([01]\)$/\1/p' "$X/settings" 2>/dev/null | tail -1)
    [ -n "$_st" ] || { [ -r "$SYS/settings.conf" ] && _st=$(sed -n 's/^KFB_SAVER_TRANS=\([01]\)$/\1/p' "$SYS/settings.conf" 2>/dev/null | tail -1); }
    [ "$_st" = 1 ]
}
# 透明息屏时把息屏前最后一帧 Android 画面重绘回 fb0，盖掉 Kindle 原生 powerd/blanket 画的不透明原生屏保
saver_restore_page() {
    [ -p "$X/epd.fifo" ] && alive "$W/epd.pid" || return 0
    rm -f "$X/ctl/sleep"
    # 整屏闪一次再停：不闪的 REDRAW 盖在 Kindle 自带屏保上会留下屏保的残影（#268）
    epd_send FULL >/dev/null 2>&1
    usleep 400000 2>/dev/null || sleep 1
    touch "$X/ctl/sleep"
}
# 可选外部屏保渲染钩子（GitHub #54，默认关闭零开销）
saver_try_hook() {
    _sh_bin="${KFB_SAVER_HOOK:-}"
    [ -n "$_sh_bin" ] || { [ -x "$VD/screensaver/hook.sh" ] && _sh_bin="$VD/screensaver/hook.sh"; }
    [ -n "$_sh_bin" ] && [ -x "$_sh_bin" ] || return 1
    _sh_out="$W/saver-hook.png"
    rm -f "$_sh_out"
    if command -v vd_timeout >/dev/null 2>&1; then
        vd_timeout 5 "$_sh_bin" "$_sh_out" "${1:-0}" >/dev/null 2>&1 || { rm -f "$_sh_out"; return 1; }
    else
        "$_sh_bin" "$_sh_out" "${1:-0}" >/dev/null 2>&1 || { rm -f "$_sh_out"; return 1; }
    fi
    [ -s "$_sh_out" ] || return 1
    _sh_sig=$(dd if="$_sh_out" bs=4 count=1 2>/dev/null | od -An -tx1 | tr -d ' \n')
    [ "$_sh_sig" = "89504e47" ] || { rm -f "$_sh_out"; return 1; }
    saver_draw "$_sh_out" "$_sh_bin" "${1:-0}" && return 0
    return 1
}
# 透明息屏又没有自己的图时，锁屏画面就是那一页，看不出是不是锁着（#758）：最底下画一条黑栏写“已锁屏 日期 星期 几点”。
# 写的是锁屏那一刻（休眠中不为改字唤醒），所以带上“已锁屏”和钟点，过了零点也不会被当成今天。醒来整屏重绘时自然盖掉。
# settings.conf 里 KFB_SAVER_BAR=0 关掉。画不成（没有 fbink / 字体）就不画，别的照旧。
saver_bar_text() { # 月 日 星期(1-7) 时:分
    sb_l=; type vd_lang >/dev/null 2>&1 && sb_l=$(vd_lang)
    sb_m=${1#0}; sb_d=${2#0}
    case "$sb_l" in
    en) set -- $3 "$4" Mon Tue Wed Thu Fri Sat Sun; sb_t=$2; shift $(($1 + 1)); echo "Locked · $1 $sb_m/$sb_d $sb_t" ;;
    ja) set -- $3 "$4" 月 火 水 木 金 土 日; sb_t=$2; shift $(($1 + 1)); echo "ロック中 · ${sb_m}月${sb_d}日（$1）$sb_t" ;;
    *) set -- $3 "$4" 一 二 三 四 五 六 日; sb_t=$2; shift $(($1 + 1)); echo "已锁屏 · ${sb_m}月${sb_d}日 星期$1 $sb_t" ;;
    esac
}
saver_bar() {
    sb_on=$(sed -n 's/^KFB_SAVER_BAR=\([01]\)$/\1/p' "$SYS/settings.conf" 2>/dev/null | tail -1)
    [ "${sb_on:-1}" = 1 ] && [ -n "$FBINK" ] && [ -x "$FBINK" ] && [ -f "$KFONT" ] || return 0
    sb_h=$("$FBINK" -e 2>/dev/null | tr ';' '\n' | sed -n 's/^viewHeight=//p' | head -1)
    [ "${sb_h:-0}" -gt 0 ] 2>/dev/null || return 0
    sb_px=$((sb_h / 52)); sb_b=$((sb_px * 7 / 4))
    "$FBINK" -q -h -m -M -t "regular=$KFONT,px=$sb_px,top=$((sb_h - sb_b)),bottom=0,padding=BOTH" \
        "$(saver_bar_text $(date '+%m %d %u %H:%M'))" >/dev/null 2>&1 || t "screensaver: could not draw the lock bar"
    return 0
}
screensaver_show() {
    if saver_trans_on; then _sh_tr=1; else _sh_tr=0; fi
    if saver_try_hook "$_sh_tr"; then return 0; fi
    # 每次休眠轮换一张。用户自己放的图优先（有就只用它们）：
    #   Kindle 上的 veradroid/screensaver/（USB 可见），或 Android 里的 Screensaver 文件夹（传书网页可传）。
    # 没有用户图时用 Kindle 自带的屏保图；固件里找不到才用封面缓存 / 包里的 default.png。
    # 开启“透明息屏”（KFB_SAVER_TRANS=1）时：先重绘息屏前画面压掉原生屏保；无自定义图时直接保留当前页；有自定义透明 PNG 时不清屏直接叠加。
    list=$W/saver.list
    : > "$list"
    suser=0
    # 桌面“屏保”页的选择（saver.sh）：kindle = 跳过用户图；one = 只用那一张；rotate / 没选过 = 下面原来的做法
    smode=; sone=; stoday=0
    type saver_choice >/dev/null 2>&1 && saver_choice
    [ "$smode" = one ] && [ -n "$sone" ] && { echo "$sone" >> "$list"; suser=1; }
    # cover = 正在读的书的封面（saver.sh saver_cover_draw）；没找到封面时 smode 当作“没选过”，有用户图就轮换，没有就 Kindle 自带
    if [ "$smode" = cover ]; then type saver_cover_draw >/dev/null 2>&1 && saver_cover_draw && return 0; smode=; fi
    if [ "$smode" = today ]; then type saver_today_draw >/dev/null 2>&1 && saver_today_draw && return 0; smode=; fi
    # 用户图：两个文件夹里的 png / jpg / webp / bmp / gif ……（saver_is_img，大小写都行）；saver.sh 太旧时只认 png / jpg / jpeg
    if [ "$smode" != kindle ] && [ ! -s "$list" ]; then
        for f in "$VD"/screensaver/* "$SYS"/data/media/0/Screensaver/*; do
            [ -f "$f" ] || continue
            case "$f" in */default.png|*/default.PNG) continue ;; esac
            if type saver_is_img >/dev/null 2>&1; then saver_is_img "$f" || continue
            else case "$f" in *.[pP][nN][gG]|*.[jJ][pP][gG]|*.[jJ][pP][eE][gG]) ;; *) continue ;; esac; fi
            echo "$f" >> "$list"
            suser=1
        done
    fi
    if saver_trans_on; then strans=1; else strans=0; fi
    if [ "$strans" = 1 ]; then
        saver_restore_page
        if [ "$suser" != 1 ]; then
            saver_bar
            t "screensaver: transparent (keeping current page)"
            return 0
        fi
    fi
    if [ ! -s "$list" ]; then
        # 用户没放图：用 Kindle 自带的屏保图（和原系统休眠时看到的一样）
        # 只要 bg_ss*（成人版的那组）：同一目录里还有儿童模式的 bg_kids_ss* 和一张纯黑的 bg_kcblackbackground.png
        # （PW6 5.19.5 实测），全收进来会轮到儿童图和整屏黑。固件没有 bg_ss* 时才退到这个目录里别的图（仍跳过 kids / 黑底）。
        for f in /usr/share/blanket/screensaver/bg_ss*.png; do
            [ -f "$f" ] && echo "$f" >> "$list"
        done
        if [ ! -s "$list" ]; then
            for f in /usr/share/blanket/screensaver/*.png; do
                case "${f##*/}" in *kids*|*black*) continue ;; esac
                [ -f "$f" ] && echo "$f" >> "$list"
            done
        fi
    fi
    if [ ! -s "$list" ]; then
        # 这个固件上没找到自带屏保图：退回最近的书封面缓存，再不行用包里的 default.png
        for f in $(ls -t /mnt/us/system/thumbnails/thumbnail_* /mnt/base-us/system/thumbnails/thumbnail_* 2>/dev/null | head -10); do
            [ -f "$f" ] && echo "$f" >> "$list"
        done
        [ -f "$VD/screensaver/default.png" ] && echo "$VD/screensaver/default.png" >> "$list"
    fi
    n=$(wc -l < "$list" 2>/dev/null | tr -d ' ')
    [ "${n:-0}" -gt 0 ] || return 0
    i=$(cat "$W/saver.index" 2>/dev/null || echo 0)
    case "$i" in ''|*[!0-9]*) i=0 ;; esac
    if [ "$strans" = 1 ] && [ "$suser" = 1 ]; then sv_trans=1; else sv_trans=0; fi
    # 轮到的这张用不了（格式不认识、坏图、fbink 画不出来）就试下一张，最多试 8 张；都不行用 Kindle 自带的
    k=0
    while [ $k -lt "$n" ] && [ $k -lt 8 ]; do
        k=$((k + 1))
        i=$(( (i % n) + 1 ))
        img=$(sed -n "${i}p" "$list")
        [ -n "$img" ] || continue
        sdraw=$img
        type saver_resolve >/dev/null 2>&1 && saver_resolve "$img"
        [ -n "$sdraw" ] || continue
        saver_draw "$sdraw" "$img" "$sv_trans" && { echo "$i" > "$W/saver.index"; return 0; }
    done
    echo "$i" > "$W/saver.index"
    [ "$strans" = 1 ] && { saver_bar; t "screensaver: transparent (keeping current page after draw skip)"; return 0; }
    for f in /usr/share/blanket/screensaver/bg_ss*.png "$VD/screensaver/default.png"; do
        [ -f "$f" ] && [ "$f" != "$img" ] || continue
        saver_draw "$f" "$f" 0 && return 0
    done
    return 0
}
# 画一张屏保：$1 = 要画的文件（可能是桌面转好的灰度 PNG），$2 = 原图（写日志用），$3 = 是否允许透明叠加（1 = 开启透明息屏且为用户图）。画上了返回 0。
saver_draw() {
    sv_note=; [ "$1" != "$2" ] && sv_note=" (converted copy)"
    sv_trans=${3:-0}
    if [ -x "$FBINK" ]; then
        # PNG 文件头第 26 个字节是颜色类型：4 / 6 带透明通道；3（调色板）含 tRNS 块也带透明
        ct=$(dd if="$1" bs=1 skip=25 count=1 2>/dev/null | od -An -tu1 2>/dev/null | tr -d ' ')
        case "$(dd if="$1" bs=1 skip=1 count=3 2>/dev/null)" in PNG) ;; *) ct= ;; esac
        sv_alpha=0
        if [ "$ct" = 4 ] || [ "$ct" = 6 ]; then
            sv_alpha=1
        elif [ "$ct" = 3 ] && dd if="$1" bs=4096 count=1 2>/dev/null | grep -q tRNS; then
            sv_alpha=1
        fi
        if [ "$sv_trans" = 1 ] && [ "$sv_alpha" = 1 ]; then
            "$FBINK" -q -i "$1" -g w=-2,h=-2,halign=CENTER,valign=CENTER >/dev/null 2>&1 && { t "screensaver: $2$sv_note (transparent, over the page)"; return 0; }
        else
            "$FBINK" -q -c -f -i "$1" -g w=-2,h=-2,halign=CENTER,valign=CENTER >/dev/null 2>&1 && { t "screensaver: $2$sv_note"; return 0; }
        fi
        t "screensaver: fbink could not draw $2$sv_note"
    fi
    # 没有带图片支持的 fbink 时退回 Kindle 自带的 eips（PW6 上只认 PNG：看文件头，不看扩展名）
    case "$(dd if="$1" bs=1 skip=1 count=3 2>/dev/null)" in
    PNG) /usr/sbin/eips -g "$1" >/dev/null 2>&1 && { t "screensaver: $2$sv_note (eips)"; return 0; } ;;
    esac
    return 1
}
# 锁屏超过 N 小时后自动退出 Android（SAVER_EXIT_H，默认 0 = 不退出）。不为此定时唤醒：只在醒来的那一刻看冻了多久
# （进屏保时记下的墙上时间），够了就不解冻，直接停掉 Android、回到 Kindle 界面。正在装应用（没冻结）时不退。
saver_exit_check() {
    [ -f "$W/saver_frozen" ] || return 0
    h=
    [ -r "$X/settings" ] && h=$(sed -n 's/^SAVER_EXIT_H=\([0-9][0-9]*\)$/\1/p' "$X/settings" 2>/dev/null | tail -1)
    [ -n "$h" ] || { [ -r "$SYS/settings.conf" ] && h=$(sed -n 's/^SAVER_EXIT_H=\([0-9][0-9]*\)$/\1/p' "$SYS/settings.conf" 2>/dev/null | tail -1); }
    [ -n "$h" ] || h=${SAVER_EXIT_H:-0}
    case "$h" in ''|*[!0-9]*) return 0 ;; esac
    [ "$h" -gt 0 ] || return 0
    # “直接进入”模式（开机直接进 Android，Kindle 框架停着）：用户就是要一直留在 Android 里。以前照样按 SAVER_EXIT_H 退出，
    # 醒来时 Android 被停掉、Kindle 框架整个重新拉起，看上去像“待机久了杀安卓、重启进 Kindle”（2026-12-07 P0，feedback #74；
    # 诊断 0000604240E8：SAVER_EXIT_H=8 冻结 523 / 579 分钟后两次退出）。直接进入模式下不退出。
    if [ "${VD_DIRECT_BOOT:-0}" = 1 ] || [ -f "$W/direct-boot.active" ]; then
        type t >/dev/null 2>&1 && t "screensaver: SAVER_EXIT_H=$h ignored in direct-boot mode (thawing normally)"
        return 0
    fi
    s0=$(cat $W/saver.t0 2>/dev/null); now=$(date +%s 2>/dev/null)
    case "$s0" in ''|*[!0-9]*) return 0 ;; esac
    case "$now" in ''|*[!0-9]*) return 0 ;; esac
    [ "$s0" -ge 1700000000 ] && [ "$now" -gt "$s0" ] && [ $((now - s0)) -lt 2592000 ] && [ $((now - s0)) -ge $((h * 3600)) ] || return 0
    t "screensaver: android was frozen for $(((now - s0) / 60)) min (SAVER_EXIT_H=$h): exiting android instead of thawing"
    rm -f $W/saver.t0
    rmdir "$W/sleep.lock" 2>/dev/null
    type log_release >/dev/null 2>&1 && log_release
    VD_STOP_REASON=saver-exit sh $VD/boot/stop.sh >/dev/null 2>&1
    exit 0
}
# 只在模拟器上验证过的机型（老机型都是）每次进 / 出屏保要写一下测试状态、醒来时重写 TEST-RESULT.txt：tset 在用户分区（vfat）上
# 加锁改写文件，test_report 要逐个检查安装前书库清单里的文件（几千本书 = 几千次 vfat 上的 stat）、数崩溃文件，最后还有一个全局 sync。
# 以前这些直接在 sleep_watch / 看门狗里同步做：醒来之后 sleep_watch 要卡几十秒（书多的机器更久），这段时间里下一次进 / 出屏保的事件没人处理
# （按电源键“假死”：指示灯亮、屏幕停在屏保；PW4 5.16.2.1 反馈，诊断里每次唤醒都比正常慢十几到三十秒）。
# 现在放到脱离的后台进程里，低优先级、同一时间只跑一个，关键路径上一点 IO 都不碰。
sleep_test_note() { # sleep.ok | wake.ok
    type tset >/dev/null 2>&1 && type test_on >/dev/null 2>&1 && test_on || return 0
    [ -f "$TDIR/selftest.done" ] && [ -n "$(tget wake.ok)" ] && return 0
    case "$1" in
    sleep.ok) [ -f $W/saver_frozen ] || return 0 ;;
    wake.ok) [ -n "$(tget sleep.ok)" ] || return 0 ;;
    esac
    stn_k=$1; stn_v=$(date +%H:%M:%S)
    (
        # 同一时间只跑一个（被杀留下的锁 10 分钟后作废）
        if ! mkdir $W/test.note.lock 2>/dev/null; then
            stn_m=$(stat -c %Y $W/test.note.lock 2>/dev/null); stn_n=$(date +%s)
            case "$stn_m" in ''|*[!0-9]*) exit 0 ;; esac
            [ $((stn_n - stn_m)) -gt 600 ] || exit 0
            rmdir $W/test.note.lock 2>/dev/null; mkdir $W/test.note.lock 2>/dev/null || exit 0
        fi
        trap 'rmdir $W/test.note.lock 2>/dev/null' EXIT
        tset "$stn_k" "$stn_v"
        # 醒来后先让桌面和网络恢复，再写报告
        [ "$stn_k" = wake.ok ] && { sleep 20; type test_report >/dev/null 2>&1 && test_report; }
        exit 0
    ) </dev/null >/dev/null 2>&1 &
    return 0
}
# 持久化休眠 / 唤醒日志（强制重启后仍保留在用户分区，单文件上限 32 KB，轮转保留 .1）
sleep_plog() {
    spl_dir=${VD:-/mnt/base-us/veradroid}/logs
    spl_f=$spl_dir/sleep.log
    mkdir -p "$spl_dir" 2>/dev/null || return 0
    if [ -f "$spl_f" ]; then
        spl_sz=$(wc -c < "$spl_f" 2>/dev/null | tr -d ' ')
        case "$spl_sz" in ''|*[!0-9]*) spl_sz=0 ;; esac
        [ "$spl_sz" -ge 32768 ] && mv -f "$spl_f" "$spl_f.1" 2>/dev/null
    fi
    read -r spl_up _ < /proc/uptime 2>/dev/null
    printf '[%s up=%s] %s\n' "$(date '+%F %T' 2>/dev/null)" "${spl_up:-?}" "$*" >> "$spl_f" 2>/dev/null
}
# 息屏省电（4.9+/5.x 默认开启；3.0/4.1 老内核 powerd 本身休眠即断 Wi-Fi，默认 0 避免 KPW3/KO3 唤醒后连不上 Wi-Fi，settings.conf 可显式覆盖）
sleep_wifi_def() { case "$(uname -r 2>/dev/null)" in 3.*|4.1.*) echo 0 ;; *) echo 1 ;; esac; }
# 生效值：settings.conf 里的（桌面 设置 → 电源 里的开关写的，屏保事件的子 shell 不一定重新读过设置）> 环境变量 > 按内核的默认
sleep_wifi_eff() {
    _swo=$(sed -n 's/^SLEEP_WIFI_OFF=\([01]\)$/\1/p' "$SYS/settings.conf" 2>/dev/null | tail -1)
    echo "${_swo:-${SLEEP_WIFI_OFF:-$(sleep_wifi_def)}}"
}
sleep_wifi_off() {
    [ "$(sleep_wifi_eff)" = 1 ] || { t "screensaver: wifi left on (SLEEP_WIFI_OFF=0)"; return 0; }
    # 用户在面板里关过 Wi-Fi：若现在其实开着（在 Kindle 那边又打开了），标记作废；还关着就不用息屏代关（2026-12-07 审计）
    if [ -f "$W/wifi.useroff" ]; then
        if type wifi_state >/dev/null 2>&1 && [ "$(wifi_state 2>/dev/null)" = 1 ]; then rm -f "$W/wifi.useroff"; else return 0; fi
    fi
    [ -f "$W/saver_frozen" ] || { t "screensaver: wifi left on (android not frozen)"; return 0; }
    [ ! -f "$W/wifi.sleepoff" ] || return 0
    if type bat_charging >/dev/null 2>&1 && bat_charging; then t "screensaver: wifi left on (charging)"; return 0; fi
    if type wifi_state >/dev/null 2>&1 && [ "$(wifi_state 2>/dev/null)" = 1 ] && type wifi_set >/dev/null 2>&1; then
        if wifi_set 0; then
            touch "$W/wifi.sleepoff"; t "screensaver: wifi turned off for standby (SLEEP_WIFI_OFF=1)"
        else
            # 关失败（#250 KT6：开着微信读书锁屏时没关成，Wi-Fi 整夜开着、待机一小时掉 10% 直到没电）：
            # 当作已关记下（醒来照样开回），20 秒后还在屏保就再关一次
            touch "$W/wifi.sleepoff"; t "screensaver: wifi off for standby failed, retrying in 20 s"
            (
                sleep 20
                [ -f "$W/saver_frozen" ] && fis "$W/sleep.cur" saver || exit 0
                if wifi_set 0 || [ "$(wifi_state 2>/dev/null)" = 0 ]; then tl "screensaver: wifi turned off for standby (retry)"
                else tl "screensaver: wifi off for standby failed again (wifid=$(vd_timeout 5 lipc-get-prop com.lab126.wifid enable 2>/dev/null))"; fi
            ) </dev/null >/dev/null 2>&1 3>&- &
        fi
        type status_write >/dev/null 2>&1 && status_write >/dev/null 2>&1 || true
    elif [ ! -f "$W/wifi.useroff" ]; then
        t "screensaver: wifi already off (state=$(wifi_state 2>/dev/null))"
    fi
    return 0
}
sleep_wifi_restore() {
    [ -f "$W/wifi.sleepoff" ] || return 0
    if type wifi_set >/dev/null 2>&1; then
        (
            for _swr_try in 0 3 6 6; do
                [ "$_swr_try" -gt 0 ] && sleep "$_swr_try"
                [ -f "$W/wifi.useroff" ] && { rm -f "$W/wifi.sleepoff"; exit 0; }
                fis "$W/sleep.cur" saver && exit 0
                wifi_set 1
                vd_timeout 5 lipc-set-prop -i com.lab126.wifid enable 1 >/dev/null 2>&1 || true
                if type wifi_state >/dev/null 2>&1 && [ "$(wifi_state 2>/dev/null)" = 1 ]; then
                    rm -f "$W/wifi.sleepoff"
                    # 开 Wi-Fi 要几秒，这中间又锁屏了（连按电源键）：锁屏那边看到“已经关过”的记号就跳过，Wi-Fi 会开着睡一整觉。再关一次
                    if fis "$W/sleep.cur" saver && [ -f "$W/saver_frozen" ]; then
                        tl "screensaver: locked again while wifi was coming back, turning it off again"
                        sleep_wifi_off; exit 0
                    fi
                    type status_write >/dev/null 2>&1 && status_write >/dev/null 2>&1 || true
                    tl "screensaver off: wifi restored"
                    # 长休眠后 wifid 延迟恢复时补踢一次 net_heal_kick，确保 Android 网络与 DNS 同步就绪（#517）
                    [ "$_swr_try" -gt 0 ] && type net_heal_kick >/dev/null 2>&1 && net_heal_kick resume 3>&-
                    exit 0
                fi
            done
            rm -f "$W/wifi.sleepoff"
            type status_write >/dev/null 2>&1 && status_write >/dev/null 2>&1 || true
            tl "screensaver off: wifi restore retries finished, wifi still not on (wifid enable=$(wifi_state 2>/dev/null) wlan0=$(cat /sys/class/net/wlan0/operstate 2>/dev/null))"
        ) </dev/null >/dev/null 2>&1 3>&- &
    else
        rm -f "$W/wifi.sleepoff"
    fi
    return 0
}
# 检查延后唤醒子任务到期时是否仍在同一次亮屏会话中（若已重新锁屏或已进入下一次唤醒则退出，防堆积）
sleep_wake_still_active() {
    fis "$W/sleep.cur" active && [ ! -f "$W/saver_frozen" ] && [ ! -f "$W/frozen" ] || return 1
    [ -z "$1" ] || [ "$(cat "$W/wake.gen" 2>/dev/null)" = "$1" ]
}
sleep_apply() { # saver | active
    if ! mkdir "$W/sleep.lock" 2>/dev/null; then
        _sl_m=$(stat -c %Y "$W/sleep.lock" 2>/dev/null)
        _sl_n=$(date +%s 2>/dev/null)
        case "$_sl_m:$_sl_n" in
            ''|*[!0-9:]*) return 0 ;;
        esac
        if [ -n "$_sl_m" ] && [ -n "$_sl_n" ] && [ $((_sl_n - _sl_m)) -gt 15 ]; then
            rmdir "$W/sleep.lock" 2>/dev/null
            mkdir "$W/sleep.lock" 2>/dev/null || return 0
        else
            return 0
        fi
    fi
    sleep_apply_body "$1"
    _sa_rc=$?
    rmdir "$W/sleep.lock" 2>/dev/null
    return $_sa_rc
}
sleep_apply_body() { # saver | active
    rd sa_cur "$W/sleep.cur"
    case "$1" in
    saver)
        echo saver > $W/sleep.cur
        [ "$sa_cur" = saver ] && return 0
        sw0=$(cut -d' ' -f1 /proc/uptime)
        touch $X/ctl/sleep
        # 设了锁屏密码：冻结前先让桌面把锁屏盖上（显示桥已被 ctl/sleep 挡住，看不到），醒来时第一帧就是锁屏
        type lock_request >/dev/null 2>&1 && lock_request
        usleep 300000
        # 先画屏保，再冻结（用户报告 PW4 0.8.8：按电源键“要等 1 分钟左右才有反应”）。以前是先冻结：android_freeze 里的 sync
        # 在真机上要把 vfat 上镜像文件的脏页写完（刚装完应用 / 在编译 / 在换页时可以是几十秒），逐个进程发 SIGSTOP 也要
        # 扫一遍 /proc，这段时间屏幕一直停在原来的画面上。显示桥已经被 ctl/sleep 挡住（上面等的 0.3 秒让在途的那一帧
        # 落完），Android 的帧盖不到屏保上。
        # 透明息屏（saver_trans_on）延后到冻结后只画一次，避免 pre/post 两次调用 screensaver_show 导致双闪和轮换跳过一张
        sv=0
        if ! saver_trans_on; then
            screensaver_show; type saver_info_draw >/dev/null 2>&1 && saver_info_draw; sv=1
            t "screensaver: drawn $(awk -v a=$sw0 -v b=$(cut -d' ' -f1 /proc/uptime) 'BEGIN{printf "%.1f", b-a}') s after powerd went to screenSaver"
        fi
        rm -f $W/idlefz
        dl_busy=0
        if [ -f $W/dl.active ]; then
            dl_age=$(( $(date +%s) - $(stat -c %Y $W/dl.active 2>/dev/null || echo 0) ))
            [ "$dl_age" -lt 35 ] && dl_busy=1
        fi
        if [ -f $W/splash.on ] || pkg_busy || [ -f $W/fwd.id ] || [ "$dl_busy" = 1 ]; then
            [ "$(freezer_state)" != THAWED ] && android_thaw 2>/dev/null
            rm -f $W/saver_frozen; touch $W/saver_nofreeze
            rm -f $W/saver.idle
            t "screensaver: boot/install/compile/transfer/download active, android left running"
        elif type compile_saver_want >/dev/null 2>&1 && compile_saver_want; then
            [ "$(freezer_state)" != THAWED ] && android_thaw 2>/dev/null
            rm -f $W/saver_frozen $W/saver.idle; touch $W/saver_nofreeze
            compile_saver_open
        else
            # KINDLE_UI=freeze：每分钟整点的 TIME_TICK 刚发出时别冻（应用在换页时处理得慢，冻在半路醒来就超时）：
            # 显示桥已经挡住，先画屏保，等到这一分钟的第 12 秒再冻；等待期间若用户立刻掀盖唤醒则中止等待，不冻结
            sa_aborted=0
            case "$(kindle_ui_mode 2>/dev/null)" in freeze|park) _sa_fz=1 ;; *) _sa_fz= ;; esac
            if [ -n "$_sa_fz" ]; then
                sec=$(date +%S); sec=${sec#0}
                while [ "${sec:-0}" -lt 12 ]; do
                    [ "$(sleep_state)" = active ] && { sa_aborted=1; break; }
                    sleep 1
                    sec=$(date +%S); sec=${sec#0}
                done
            fi
            if [ "$sa_aborted" = 1 ]; then
                echo active > $W/sleep.cur
                rm -f $W/saver_frozen $W/saver_nofreeze $X/ctl/sleep
                [ "$(freezer_state)" != THAWED ] && android_thaw 2>/dev/null
                epd_send FULL
                t "screensaver: woke before freeze delay ended, aborted saver"
                sleep_plog "saver aborted (woke before freeze)"
                return 0
            else
                # 冻不住（android_freeze 已经解冻回来）：当作没冻，醒来时不用解冻
                type lock_wait >/dev/null 2>&1 && { lock_wait || true; }   # 设了锁屏密码：等密码页盖上再冻（lock.sh，#554）
                if android_freeze; then rm -f $W/saver_nofreeze; touch $W/saver_frozen; else rm -f $W/saver_frozen; touch $W/saver_nofreeze; fi
            fi
        fi
        if alive $W/bt.pid && type bt_on >/dev/null 2>&1 && bt_on && type bt_hash >/dev/null 2>&1; then
            ( bt_hash ListConnected | cut -f1 > $W/bt.last_connected.tmp && mv -f $W/bt.last_connected.tmp $W/bt.last_connected ) </dev/null >/dev/null 2>&1 3>&- &
        fi
        type wifi_ps_restore >/dev/null 2>&1 && wifi_ps_restore
        # 记下进屏保前 Kindle 的 Wi-Fi 是不是开着（醒来后 Kindle 自己没开回去时，net_heal / wifi_wake_heal 据此开回去）
        if type wifi_state >/dev/null 2>&1 && [ "$(wifi_state 2>/dev/null)" = 1 ]; then touch $W/wifi.wason; else rm -f $W/wifi.wason; fi
        sleep_wifi_off
        type cpu_gov_tune_restore >/dev/null 2>&1 && cpu_gov_tune_restore 2>/dev/null || true
        if [ "${sv:-0}" != 1 ] && fis "$W/sleep.cur" saver && [ "$(sleep_state)" != active ]; then
            screensaver_show; type saver_info_draw >/dev/null 2>&1 && saver_info_draw; sv=1
        fi
        ( sync ) </dev/null >/dev/null 2>&1 3>&- &
        date +%s > $W/saver.t0      # 墙上时间（深度休眠 /proc/uptime 停走；saver_exit_check 做范围保护防无 RTC/NTP 跳变误杀）
        rm -f $W/tm.pend 2>/dev/null   # 跨休眠不把休眠时长算进应用打开 / 切换耗时（timing.log）
        t "screensaver on, android $([ -f $W/saver_frozen ] && echo frozen || echo 'left running') ($(awk -v a=$sw0 -v b=$(cut -d' ' -f1 /proc/uptime) 'BEGIN{printf "%.1f", b-a}') s after powerd went to screenSaver)"
        sleep_plog "saver on ($([ -f $W/saver_frozen ] && echo frozen || echo running))"
        sleep_test_note sleep.ok ;;
    active)
        tm_now; _tm_wk=$TM_NOW   # 唤醒计时起点：休眠监视收到“出屏保”（timing.log，S9；不 fork）
        [ -f "$W/touchlock" ] && { rm -f "$W/touchlock"; t "touch lock off (woke from sleep)"; }
        type cpu_gov_restore >/dev/null 2>&1 && cpu_gov_restore 2>/dev/null || true
        type cpu_gov_tune >/dev/null 2>&1 && cpu_gov_tune 2>/dev/null || true
        type cpu_boost_unwedge >/dev/null 2>&1 && cpu_boost_unwedge 2>/dev/null || true
        type ktch_boost_sync >/dev/null 2>&1 && ktch_boost_sync 2>/dev/null || true
        echo active > $W/sleep.cur
        rm -f $W/compile.saver $W/saver.idle     # 有人在用了：息屏充电时编到此为止，照旧让路
        if [ "$sa_cur" != saver ] && [ ! -f $W/saver_frozen ] && [ ! -f $W/saver_nofreeze ] && [ ! -f $X/ctl/sleep ] && [ "$(freezer_state)" = THAWED ]; then
            return 0
        fi
        type saver_exit_check >/dev/null 2>&1 && saver_exit_check
        # 唤醒护航（#521 / #483）：先记唤醒代号与黄金静默窗，再把 CPU 最低频短暂拉满后解冻，
        # 避免 ondemand 刚切回时低频解冻、同时让 watchdog 与后台任务避开唤醒前 6~10 秒黄金交互窗口
        rd _wk_gen "$W/wake.gen"
        case "$_wk_gen" in ''|*[!0-9]*) _wk_gen=0 ;; esac
        _wk_gen=$((_wk_gen + 1))
        echo "$_wk_gen" > "$W/wake.gen" 2>/dev/null || true
        if [ -r /proc/uptime ]; then read -r _sw_wu _ < /proc/uptime 2>/dev/null; echo "${_sw_wu%%.*}" > $W/sleep.wake_up; fi
        type wake_boost >/dev/null 2>&1 && wake_boost 2>/dev/null || true
        # 唤醒立即异步恢复休眠关闭的 Wi-Fi，与解冻 / 刷屏并行，缩短重连等待
        sleep_wifi_restore
        if [ -f $W/saver_frozen ] || [ "$(freezer_state)" != THAWED ]; then
            # park（框架留在 zram 里）和 freeze 一样：先放应用、system_server 晚几秒
            if case "$(kindle_ui_mode 2>/dev/null)" in freeze|park) true ;; *) false ;; esac; then android_thaw_staged ${THAW_SS_DELAY:-3} 2>/dev/null
            else android_thaw 2>/dev/null; fi
        fi
        rm -f $W/saver_frozen $W/saver_nofreeze $W/idlefz
        # 解冻后立刻护住前台阅读 App（防 512MB kswapd0 换页风暴与 LMK 误杀，零 app_process 开销）
        type mem_fg_protect >/dev/null 2>&1 && mem_fg_protect force 2>/dev/null || true
        type weread_fg_protect >/dev/null 2>&1 && weread_fg_protect 2>/dev/null || true
        type lock_reset_check >/dev/null 2>&1 && { lock_reset_check; lock_request; }
        _wk_low=0; lowmem_ram 2>/dev/null && _wk_low=1
        if [ "$_wk_low" = 1 ]; then
            _wk_d_status=${WAKE_DELAY_STATUS:-4}
            _wk_d_net=${WAKE_DELAY_NET:-6}
            _wk_d_bt=${WAKE_DELAY_BT:-6}
            _wk_d_trust=${WAKE_DELAY_TRUST:-8}
            _wk_d_woke=${WAKE_DELAY_WOKE:-8}
            _wk_d_hostsvc=${WAKE_DELAY_HOSTSVC:-12}
            _wk_d_time=${WAKE_DELAY_TIME:-16}
        else
            _wk_d_status=${WAKE_DELAY_STATUS:-2}
            _wk_d_net=${WAKE_DELAY_NET:-2}
            _wk_d_bt=${WAKE_DELAY_BT:-3}
            _wk_d_trust=${WAKE_DELAY_TRUST:-3}
            _wk_d_woke=${WAKE_DELAY_WOKE:-4}
            _wk_d_hostsvc=${WAKE_DELAY_HOSTSVC:-6}
            _wk_d_time=${WAKE_DELAY_TIME:-8}
        fi
        ( [ "$_wk_d_trust" -gt 0 ] 2>/dev/null && sleep "$_wk_d_trust"; sleep_wake_still_active "$_wk_gen" && trust_unlock ) </dev/null >/dev/null 2>&1 3>&- &
        if [ -f $W/splash.on ]; then
            t "screensaver off during boot splash: keeping ctl/sleep until splash_end"
            return 0
        fi
        rm -f $X/ctl/sleep
        # KO2/KO3/OA1 (i.MX 3.*/4.1.*): Kindle powerd/accel may flip fb0/rotate back to 2 during sleep,
        # causing 180-degree display vs touch inversion on wake. Only reset when = 2 (KPW4/Voyage use 3).
        case "$(uname -r 2>/dev/null)" in
            3.*|4.1.*)
                if type fb_rot_fix >/dev/null 2>&1; then fb_rot_fix "screensaver off"
                elif [ -w /sys/class/graphics/fb0/rotate ] && [ "$(cat /sys/class/graphics/fb0/rotate 2>/dev/null | tr -dc '0-9')" = "2" ]; then
                    echo 0 > /sys/class/graphics/fb0/rotate 2>/dev/null && t "screensaver off: reset fb0/rotate 2 -> 0"
                fi ;;
        esac
        if [ -x "$VD/bin/veradroid-epd" ] && ! alive $W/epd.pid; then
            t "screensaver off: display bridge was gone, restarting it"
            display_start 3>&-
        fi
        if ! epd_send FULL; then
            sleep_plog "wake active: epd_send FULL failed, retrying after 500ms"
            usleep 500000 2>/dev/null || sleep 1
            epd_send FULL || sleep_plog "wake active: epd_send FULL retry failed"
        fi
        # 兜底盖掉 Kindle 原生 blanket 晚到的「正在唤醒」遮罩（Colorsoft 长休眠后偶发）
        # 只在彩屏（32 位帧缓冲）上补（性能，GitHub PR #72）：黑白机醒来不再多闪一次黑、显示桥不再忙 0.5–1 秒
        [ "$(cat /sys/class/graphics/fb0/bits_per_pixel 2>/dev/null)" -ge 24 ] 2>/dev/null && \
        ( usleep 800000 2>/dev/null || sleep 1; [ ! -f "$X/ctl/sleep" ] && fis "$W/sleep.cur" active && epd_send FULL ) </dev/null >/dev/null 2>&1 3>&- &
        t "screensaver off, android thawed"
        tm_log wake "$_tm_wk" "screensaver off -> thawed + FULL sent"
        # 告诉桌面睡了几分钟（ctl/woke，FB-322）：睡得久的话桌面让前台应用走一遍“回到前台”，微信读书才会去云端取进度
        # 错峰到黄金窗口之后，避免唤醒首帧就触发应用重绘与联网风暴（#521 / #483）
        ( [ "$_wk_d_woke" -gt 0 ] 2>/dev/null && sleep "$_wk_d_woke"
          sleep_wake_still_active "$_wk_gen" || exit 0
          # 正在点按 / 翻页就等手停下来（最多约一分钟，一直没停就不碰了）：碰一下会让应用暂停再恢复，读到一半会顿（#830）
          _wk_q=0
          while ! wake_hands_off; do
              _wk_q=$((_wk_q + 1)); [ $_wk_q -ge 30 ] && exit 0
              sleep 2; sleep_wake_still_active "$_wk_gen" || exit 0
          done
          _wk_s0=$(cat $W/saver.t0 2>/dev/null); _wk_n=$(date +%s 2>/dev/null)
          case "$_wk_s0$_wk_n" in ''|*[!0-9]*) exit 0 ;; esac
          [ "$_wk_n" -gt "$_wk_s0" ] && [ $((_wk_n - _wk_s0)) -lt 2592000 ] || exit 0
          echo $(((_wk_n - _wk_s0) / 60)) > $X/ctl/woke.tmp && chmod 644 $X/ctl/woke.tmp && mv -f $X/ctl/woke.tmp $X/ctl/woke
        ) </dev/null >/dev/null 2>&1 3>&- &
        # 醒来 5 秒后自检（#229 KPW4：解冻后书架看得见却点不动、面板拉不下来，只能重启）：
        # 容器里还停在 T 状态的进程一律 SIGCONT（以前只看 system_server）；触摸前端没了就重新拉起
        ( sleep 5
          sleep_wake_still_active "$_wk_gen" || exit 0
          alive "$W/input.pid" || { t "wake check: touch frontend not running after thaw, restarting it"; type input_touch_start >/dev/null 2>&1 && input_touch_start; }
          _wk_t=; sleep_wk_prep
          for _wk_p in $(ns_pids 2>/dev/null); do
              _wk_s=; read -r _wk_s < "/proc/$_wk_p/stat" 2>/dev/null || continue
              case "${_wk_s#*) }" in T*) sleep_wk_intended "$_wk_p" || _wk_t="$_wk_t $_wk_p" ;; esac
          done
          [ -n "$_wk_t" ] && { t "wake check: processes still stopped after thaw:$_wk_t -> SIGCONT"; kill -CONT $_wk_t 2>/dev/null; }
        ) </dev/null >>${LOG:-/dev/null} 2>&1 3>&- &
        date +%s > "$W/wake.t" 2>/dev/null || true
        # 醒来后让应用按真实时间刷新时钟（群 #536）：错峰到黄金窗口之后（512MB 16s / 1GB 8s），
        # 与 HostService 的 am startservice 错开，绝不在唤醒前 10 秒启动 app_process 与前台抢内存和 IO（#521 / #483）
        if [ "${TIME_NUDGE:-1}" != 0 ] && [ ! -s $W/alarmfix/lib.so ]; then
            ( [ "$_wk_d_time" -gt 0 ] 2>/dev/null && sleep "$_wk_d_time"
              sleep_wake_still_active "$_wk_gen" &&
              adb_sh_t 10 "am broadcast -a android.intent.action.TIME_SET" >/dev/null 2>&1 && t "wake: TIME_SET sent (clocks refresh)" ) </dev/null >/dev/null 2>&1 3>&- &
        fi
        sleep_plog "wake active (thawed, display restored)"
        # 休眠期间充电/耗电后 Android（healthd）刚解冻，错峰触发电池 uevent 并更新 ctl/status
        ( [ "$_wk_d_status" -gt 0 ] 2>/dev/null && sleep "$_wk_d_status"
          sleep_wake_still_active "$_wk_gen" && { type status_write >/dev/null 2>&1 && status_write || { type status_bat_poke >/dev/null 2>&1 && status_bat_poke; }; } ) </dev/null >/dev/null 2>&1 3>&- &
        # 唤醒后确保 VeraHome HostService 存活，避免长休眠后顶部下拉面板无响应；
        # 错峰到黄金窗口之后（512MB 12s / 1GB 6s），且 512MB 短休眠（<120s）桌面仍存活时跳过，避免启动 app_process 引爆 major fault（#521 / #483）
        ( [ "$_wk_d_hostsvc" -gt 0 ] 2>/dev/null && sleep "$_wk_d_hostsvc"
          sleep_wake_still_active "$_wk_gen" || exit 0
          if [ "$_wk_low" = 1 ] && [ -n "$(pidof com.veradroid.home 2>/dev/null)" ]; then
              _hs_s0=$(cat $W/saver.t0 2>/dev/null); _hs_n=$(date +%s 2>/dev/null)
              case "$_hs_s0$_hs_n" in ''|*[!0-9]*) ;; *)
                  [ "$_hs_n" -ge "$_hs_s0" ] && [ $((_hs_n - _hs_s0)) -lt "${WAKE_HOSTSVC_MIN_S:-120}" ] && exit 0 ;;
              esac
          fi
          adb_sh_t 8 'am startservice com.veradroid.home/.HostService' >/dev/null 2>&1 || true ) </dev/null >/dev/null 2>&1 3>&- &
        # 休眠期间 Wi-Fi 断过、重连（可能换了地址 / DNS）：错峰后触发 net_heal_kick，避开解冻换页最高峰且不阻塞前台（#521 / #517）
        if type net_heal_kick >/dev/null 2>&1; then
            ( [ "$_wk_d_net" -gt 0 ] 2>/dev/null && sleep "$_wk_d_net"
              sleep_wake_still_active "$_wk_gen" && net_heal_kick resume 3>&- ) </dev/null >/dev/null 2>&1 3>&- &
        fi
        # 休眠期间 BLE 翻页器可能被 Kindle 断链：唤醒错峰后后台尝试 ensureBTconnection 重连上次已连设备
        if [ -s "$W/bt.last_connected" ] && type bt_on >/dev/null 2>&1 && bt_on; then
            (
                [ "$_wk_d_bt" -gt 0 ] 2>/dev/null && sleep "$_wk_d_bt"
                sleep_wake_still_active "$_wk_gen" || exit 0
                while IFS= read -r _bt_m; do
                    [ -n "$_bt_m" ] || continue
                    _bt_a=$(type bt_addr >/dev/null 2>&1 && bt_addr "$_bt_m" || echo "$_bt_m")
                    lipc-set-prop -s "${BTF:-com.lab126.btfd}" ensureBTconnection "$_bt_a" >/dev/null 2>&1 || true
                done < "$W/bt.last_connected"
            ) </dev/null >/dev/null 2>&1 3>&- &
        fi
        sleep_test_note wake.ok ;;
    esac
}
sleep_raw_state() { # powerd 原始状态；超时 / 调用失败时输出 __TIMEOUT__
    srs_out=$(vd_timeout 8 lipc-get-prop -s com.lab126.powerd state 2>/dev/null)
    srs_rc=$?
    if [ -n "$srs_out" ]; then
        printf '%s\n' "$srs_out"
    elif [ "$srs_rc" -ne 0 ]; then
        echo __TIMEOUT__
    fi
}
# KO3 等机型插电进入屏保时 powerd state 可能上报 charging 但 isScreenSaver=1：区分插电屏保 vs 插电亮屏，避免误唤醒
sleep_charging_state() {
    _scs=$(vd_timeout 3 lipc-get-prop com.lab126.powerd isScreenSaver 2>/dev/null | tr -d ' \r\n')
    case "$_scs" in
        1) echo saver ;;
        0) echo active ;;
        *)
            case "$1" in active|Active) echo active; return 0 ;; esac
            if fis "$W/sleep.cur" saver; then
                # TOPIC #83：老固件无 isScreenSaver，插电时 powerd state=charging 与 sleep.cur=saver 死锁；
                # 前光已亮（flIntensity > 0）或进屏保后有新触摸（lasttouch 晚于 saver.t0）时判定已唤醒
                _scs_fl=$(vd_timeout 2 lipc-get-prop com.lab126.powerd flIntensity 2>/dev/null | tr -dc '0-9')
                if [ -n "$_scs_fl" ] && [ "$_scs_fl" -gt 0 ] 2>/dev/null; then
                    echo active; return 0
                fi
                _scs_s0=$(cat "$W/saver.t0" 2>/dev/null | tr -dc '0-9')
                _scs_lt=$(stat -c %Y "$X/lasttouch" 2>/dev/null | tr -dc '0-9')
                if [ -n "$_scs_s0" ] && [ -n "$_scs_lt" ] && [ "$_scs_lt" -gt "$_scs_s0" ] 2>/dev/null; then
                    echo active; return 0
                fi
                echo saver
            else
                echo active
            fi ;;
    esac
}
sleep_state() { # powerd 现在的状态 -> saver / active（过渡态或读不到时不输出）
    # lipc 调用限时 8 秒：powerd 忙（刚唤醒、在等别的服务）时 lipc-get-prop 可以挂很久，而 sleep_watch / 看门狗都靠它，
    # 一挂住就没人处理醒来（诊断里那次一直停在屏保，直到长按重启）。限时到了什么都不输出 = 这一轮不动，下一轮再问
    case "$(sleep_raw_state)" in
    screenSaver|screenSaverOn|readyToSuspend|suspending|suspended|sleeping|t1|t2|preSuspend|readyForSuspend|deferSuspend|deferredSuspend|deepSleep|hibernating|userShutdown|*[Ss]creen*[Ss]aver*|*[Ss]uspend*|*[Ss]leep*|*[Hh]ibernat*) echo saver ;;
    active|Active) echo active ;;
    charging|Charging) sleep_charging_state ;;
    esac
}
# 屏保期间看门狗每轮调一次：
# 1) 息屏充电时编（compile.sh compile_saver_*）：冻着、插上了充电器、还有没有编译代码的应用 -> 解冻去编；编完 / 拔了电 -> 补冻结。
# 2) 进屏保时正在下载 / 安装 / 编译 / 传书所以没冻的，做完了补冻结：以前没人管，这一段屏保 Android 一直醒着（Oasis 2 真机日志：28 次
#    屏保里 17 次没冻）。连着两轮都不忙才冻。
saver_tick() {
    rd svt_c "$W/sleep.cur"
    [ "$svt_c" = saver ] || { rm -f $W/compile.saver $W/saver.idle; return 0; }
    [ ! -f $W/frozen ] && [ ! -f $W/restarting ] && [ -f $W/booted ] || return 0
    if [ -f $W/saver_frozen ]; then
        type compile_saver_want >/dev/null 2>&1 && compile_saver_want || return 0
        [ "$(sleep_state)" = saver ] || return 0
        mkdir "$W/sleep.lock" 2>/dev/null || return 0
        if fis "$W/sleep.cur" saver && [ -f $W/saver_frozen ]; then
            rm -f $W/saver_frozen; touch $W/saver_nofreeze
            android_thaw 2>/dev/null
            compile_saver_open
        fi
        rmdir "$W/sleep.lock" 2>/dev/null
        saver_tick_woke
        return 0
    fi
    [ -f $W/saver_nofreeze ] || return 0
    svt_w="nothing is running any more"
    if [ -f $W/compile.saver ]; then
        compile_saver_over || return 0
        svt_w="compiling with the screen off ended ($csv_why)"
    else
        svt_d=0
        [ -f $W/dl.active ] && [ $(($(date +%s) - $(stat -c %Y $W/dl.active 2>/dev/null || echo 0))) -lt 35 ] && svt_d=1
        if [ "$svt_d" = 1 ] || [ -f $W/splash.on ] || [ -f $W/fwd.id ] || pkg_busy; then rm -f $W/saver.idle; return 0; fi
        [ -f $W/saver.idle ] || { : > $W/saver.idle; return 0; }
    fi
    # 每分钟整点的 TIME_TICK 刚发出时别冻（同 sleep_apply：冻在半路，醒来就超时）：下一轮再冻
    svt_s=$(date +%S); [ "${svt_s#0}" -lt 12 ] && return 0
    [ "$(sleep_state)" = saver ] || return 0
    mkdir "$W/sleep.lock" 2>/dev/null || return 0
    if fis "$W/sleep.cur" saver && [ -f $W/saver_nofreeze ]; then
        rm -f $W/compile.saver $W/saver.idle
        type lock_wait >/dev/null 2>&1 && { lock_wait || true; }
        if android_freeze; then
            rm -f $W/saver_nofreeze; touch $W/saver_frozen
            t "screensaver: $svt_w, android frozen now"
            sleep_wifi_off
        fi
    fi
    rmdir "$W/sleep.lock" 2>/dev/null
    saver_tick_woke
}
# 刚才拿着锁的时候用户按亮了屏幕：那次 sleep_apply 看到有锁就返回了，这里补做
# 最近 WAKE_HANDS_S（4）秒没碰过屏幕 / 按键
wake_hands_off() {
    _wh_n=$(date +%s); _wh_l=0
    for _wh_t in $(stat -c %Y "$W/lastinput" "$X/lasttouch" 2>/dev/null); do [ "$_wh_t" -gt "$_wh_l" ] 2>/dev/null && _wh_l=$_wh_t; done
    [ "$_wh_l" -gt "$_wh_n" ] || [ $((_wh_n - _wh_l)) -ge "${WAKE_HANDS_S:-4}" ]
}
saver_tick_woke() { [ "$(sleep_state)" = active ] && fis "$W/sleep.cur" saver && sleep_apply active; return 0; }
# powerd 的状态和 VeraDroid 记下的（$W/sleep.cur）对不上：漏了一个进 / 出屏保事件。隔 2 秒再看一次（KPW4 刚出屏保时 state
# 还会短暂停在 screenSaver），两次一样才按 powerd 的状态补做。漏掉 outOfScreenSaver 的后果最重：Android 冻着、显示桥挡着，
# 按电源键屏幕一直停在屏保上，用户只能长按重启（PW4 用户 0.8.57，2026-11-26）。
sleep_reconcile() {
    sr_raw=$(sleep_raw_state)
    case "$sr_raw" in
    active|Active) rm -f $W/sleep.powerd_stuck $W/sleep.forcewake $W/sleep.forcewake.capped; sr_s=active ;;
    charging|Charging) rm -f $W/sleep.powerd_stuck $W/sleep.forcewake $W/sleep.forcewake.capped; sr_s=$(sleep_charging_state) ;;
    screenSaver|screenSaverOn|readyToSuspend|suspending|suspended|sleeping|t1|t2|preSuspend|readyForSuspend|deferSuspend|deferredSuspend|deepSleep|hibernating|userShutdown|*[Ss]creen*[Ss]aver*|*[Ss]uspend*|*[Ss]leep*|*[Hh]ibernat*)
        # 刚从 powerd 卡死态强制唤醒过：忽略滞留的 screenSaver / readyToSuspend，直到真正的 active|charging 清除标记
        [ -f $W/sleep.powerd_stuck ] && return 0
        # 刚靠出屏保事件醒来（sleep_poll_saver 的事件守候）：有的机型（KPW4 掀盖）事件发出后 state 还要停在 screenSaver 一阵子。
        # 3 分钟内 state 说“屏保”不算数，除非 isScreenSaver 明确答 1（真的又进了屏保会有 goingToScreenSaver 事件，那条路不经过这里）
        if [ -s $W/sleep.evwake.t ]; then
            sr_et=; read -r sr_et < $W/sleep.evwake.t 2>/dev/null; sw_now
            case "$sr_et" in ''|*[!0-9]*) sr_et=0 ;; esac
            if [ $((sw_n - sr_et)) -ge 0 ] && [ $((sw_n - sr_et)) -lt ${SLEEP_EV_GRACE_S:-180} ]; then
                [ "$(vd_timeout 3 lipc-get-prop com.lab126.powerd isScreenSaver 2>/dev/null | tr -d ' \r\n')" = 1 ] || return 0
            else
                rm -f $W/sleep.evwake.t
            fi
        fi
        sr_s=saver ;;
    *) return 0 ;;
    esac
    sr_c=; read -r sr_c 2>/dev/null < $W/sleep.cur   # read：不为读一个词再 fork 一个 cat
    [ -n "$sr_s" ] || return 0
    # 开机画面期间 ctl/sleep 由 splash_begin 持有，绝不能当成屏保卡死删掉并 FULL 刷全黑共享帧缓冲
    if [ "$sr_s" = active ] && [ -f $W/splash.on ]; then
        echo active > $W/sleep.cur
        return 0
    fi
    # 开机后悄悄打开常用应用（memkeep.sh appwarm）：ctl/sleep 是它挡上的（几秒到几十秒），不是屏保卡住。以前这里当成卡死，
    # 删掉 ctl/sleep、去掉触摸锁、整屏 FULL，应用的启动画面就露出来了（pw6-5186 模拟器复现）
    if [ "$sr_s" = active ] && [ -f $W/appwarm.active ] && alive $W/appwarm.pid; then
        echo active > $W/sleep.cur
        return 0
    fi
    # 正在返回 Kindle（do_exit 拿着 exiting 锁、还没冻好）：ctl/sleep 是它挡上的、冻结器正处在 FREEZING，不是屏保卡住。以前这里判成
    # “stuck”把 Android 解冻，冻结失败变成完全退出，再进来就是重新开机、回到桌面（#96；pw5-5192 模拟器复现）
    if [ -d $W/exiting ] && [ ! -f $W/frozen ]; then
        rd sr_ep "$W/exiting/pid"
        [ -n "$sr_ep" ] && kill -0 "$sr_ep" 2>/dev/null && return 0
    fi
    sr_stuck=0
    if [ "$sr_s" = active ] && [ ! -f $W/frozen ]; then
        if [ -f $W/saver_frozen ] || [ -f $W/saver_nofreeze ] || [ -f $X/ctl/sleep ] || { [ ! -f $W/idlefz ] && [ "$(freezer_state)" != THAWED ]; }; then
            sr_stuck=1
        fi
    fi
    [ "$sr_s" != "$sr_c" ] || [ "$sr_stuck" = 1 ] || return 0
    if [ "$sr_s" = active ]; then usleep 300000 2>/dev/null || sleep 1; else sleep 2; fi
    [ "$(sleep_state)" = "$sr_s" ] || return 0
    # sr_stuck 总是 0 或 1，${sr_stuck:+…} 每条都带上“stuck”（统计里核对次数被夸大）：只在 1 时写
    sr_stk=; [ "$sr_stuck" = 1 ] && sr_stk=1
    t "sleep: powerd is ${sr_s} (${sr_raw}) but VeraDroid had ${sr_c:-nothing}${sr_stk:+ (stuck saver/frozen state)}: applying ${sr_s}"
    sleep_plog "reconcile pstate=${sr_raw} cur=${sr_c:-none}${sr_stk:+ stuck} -> ${sr_s}"
    sleep_apply "$sr_s"
}
# 屏保中（Android 冻着、显示桥被 ctl/sleep 挡着）：不再订阅事件，隔一小段时间问一次 powerd 的 state，醒来了就立刻处理。
# 为什么不用事件：lipc-wait-event 单次等待收到一个事件就退出，重新订阅要一两秒（PW4 上 fork + 连 lipc），powerd 唤醒时 wakeupFromSuspend
# 和 outOfScreenSaver 几乎连着发，后一个正好落在两次订阅之间被漏掉（PW4 5.16.2.1 的诊断：一半以上的唤醒是靠核对补上的，晚几秒到几十秒）。
# 轮询不依赖事件：前 SLEEP_POLL_FAST_N（15）次每秒一次，之后每 SLEEP_POLL_SAVER_S（5）秒一次；深度休眠时内核停着，计时也停，不耗电，
# 醒来后第一次轮询就会发现。返回 0 = 已离开屏保（回主循环），1 = 监视该退出了。
# 同时兜底 powerd 彻底无响应（lipc-get-prop 连续 3 次 8s 超时，共 >=24s，且 CPU 保持清醒）：
# 正常休眠态（readyToSuspend / suspending / suspended / sleeping）一律视为正常屏保，绝不误唤醒。
# 开机以来的秒数 -> $sw_n（读 /proc/uptime，不 fork）
# /proc/stat CPU tick 合计：深度休眠时 CPU 停走无 tick 增长，跳过多余 lipc 探测（GitHub #55）
sleep_cpu_tick() {
    read -r sct_c sct_u sct_n sct_s sct_i sct_w sct_q sct_si sct_st _ < /proc/stat 2>/dev/null
    case "$sct_u$sct_n$sct_s$sct_i$sct_w$sct_q$sct_si" in ''|*[!0-9]*) sct_t=0 ;;
    *) sct_t=$((sct_u + sct_n + sct_s + sct_i + sct_w + sct_q + sct_si)) ;; esac
}
# 醒来 5 秒后的自检（sleep_apply active）只续“该跑却还停着”的进程。有意停着的不算：
#  - vdmemd 的后台冻结（还活着、VDMEMD_FREEZE 没关）：它只 SIGSTOP 后台缓存的第三方应用（uid >= 10000、oom_score_adj >= 900，
#    tools/vdmemd/vdmemd.c FREEZE_MIN_ADJ），应用回前台 / 变成受保护时自己 SIGCONT；它死了 watchdog 会把容器里所有 T 态进程续上。
#    以前这里把它们也续上，vdmemd 下一轮（250 ms）看到不是 T 就又冻回去：每次唤醒日志里一条“still stopped after thaw”，
#    同一个 pid 天天如此（用户诊断 user-device 12-16/17：同一个 pid 6128 每次唤醒都被续一次），白白把冻着的应用叫醒一下。
#  - memkeep 的后台冻结（BG_FREEZE，$W/memfg.frozen 里的包）。
# vdmemd 没有对外的冻结名单（只在自己内存里），只能按它的冻结条件认。
sleep_wk_prep() {
    swi_vm=0; [ "${VDMEMD:-1}" != 0 ] && [ "${VDMEMD_FREEZE:-1}" != 0 ] && alive "$W/vdmemd.pid" && swi_vm=1
    swi_bg=
    if [ -s "$W/memfg.frozen" ] && type bg_pkg_pids >/dev/null 2>&1; then
        while read -r swi_k; do [ -n "$swi_k" ] && swi_bg="$swi_bg $(bg_pkg_pids "$swi_k" | tr '\n' ' ')"; done < "$W/memfg.frozen"
    fi
    return 0
}
sleep_wk_intended() { # pid -> 0 = 有意停着，别续
    swi_r=${VD_PROC:-/proc}
    if [ "${swi_vm:-0}" = 1 ]; then
        swi_u=; while read -r swi_k swi_v _; do [ "$swi_k" = Uid: ] && { swi_u=$swi_v; break; }; done < "$swi_r/$1/status" 2>/dev/null
        swi_a=; read -r swi_a < "$swi_r/$1/oom_score_adj" 2>/dev/null
        case "$swi_u" in ''|*[!0-9]*) ;; *)
            case "$swi_a" in ''|*[!0-9-]*) ;; *) [ "$swi_u" -ge 10000 ] && [ "$swi_a" -ge 900 ] && return 0 ;; esac ;;
        esac
    fi
    case " ${swi_bg:-} " in *" $1 "*) return 0 ;; esac
    return 1
}
sw_now() { sw_n=; read -r sw_n _ < /proc/uptime 2>/dev/null; sw_n=${sw_n%%.*}; case "$sw_n" in ''|*[!0-9]*) sw_n=$(date +%s) ;; esac; }
# 屏保中的“出屏保”事件守候（性能：唤醒到 Android 可用）。以前屏保里只靠轮询：醒来时手里那一轮 sleep（最长 5 秒；深度休眠时
# 单调时钟停走，醒来接着睡完剩下的）睡完才去问 powerd，刚醒的 powerd 还常常答得慢（lipc 超时 8 秒）——真机诊断包里按电源键到
# “screensaver off, android thawed”要 4–5.5 秒（PW6 2.0.95、PW5 2.10.98 / 2.10.124 的系统日志 outOfScreenSaver 对照）。
# 现在进屏保后另起一个只等 outOfScreenSaver / exitingScreenSaver 的单次 lipc-wait-event（不等 wakeupFromSuspend：定时唤醒查电量时
# 也会发，不能当成醒来），事件一到就写 $W/sleep.evwake 并打断轮询手里那一轮 sleep，主循环马上按醒来处理。
# 守候没起来 / 漏了事件（重订阅间隙）都只是退回原来的轮询，行为和以前一样。SLEEP_SAVER_EV=0 关掉。
sleep_evw_alive() { sea_p=; [ -f $W/sleep.evw.pid ] && read -r sea_p < $W/sleep.evw.pid; [ -n "$sea_p" ] && kill -0 "$sea_p" 2>/dev/null; }
sleep_saver_evw_start() {
    [ "${SLEEP_SAVER_EV:-1}" = 1 ] || return 0
    sleep_evw_alive && return 0
    command -v lipc-wait-event >/dev/null 2>&1 || return 0
    rm -f $W/sleep.evwake $W/sleep.evw.out
    (
        # goingToPasswdDlg：Kindle 设了锁屏密码时，按电源键后先弹密码框，密码输对才发 outOfScreenSaver；密码框被我们挡着，那个事件
        # 等不到，只能靠最长 20 秒一次的轮询（KS3 5.20.2 模拟器实测事件顺序；这时 powerd 的 state 已经是 active）
        lipc-wait-event com.lab126.powerd outOfScreenSaver,exitingScreenSaver,goingToPasswdDlg </dev/null >$W/sleep.evw.out 2>/dev/null
        read -r sew_ev _ < $W/sleep.evw.out 2>/dev/null
        case "$sew_ev" in
        outOfScreenSaver|exitingScreenSaver|goingToPasswdDlg)
            echo "$sew_ev" > $W/sleep.evwake
            # 打断主循环正在睡的那一轮（只杀确实还是 sleep 的那个 pid，防 pid 被复用）
            sew_n=$(cat $W/sleep.nap 2>/dev/null)
            # 没有 /proc/<pid>/comm 的系统（测试机 macOS）用 ps 认进程名；这一步失败的话要等到下一轮轮询（守候活着时最长 20 秒）才醒
            if [ -n "$sew_n" ]; then
                sew_c=$(cat /proc/$sew_n/comm 2>/dev/null) || sew_c=$(ps -o comm= -p "$sew_n" 2>/dev/null)
                case "$sew_c" in sleep|*/sleep) kill "$sew_n" 2>/dev/null ;; esac
            fi ;;
        esac
        rm -f $W/sleep.evw.out
    ) </dev/null >/dev/null 2>&1 3>&- &
    echo $! > $W/sleep.evw.pid
}
sleep_saver_evw_stop() {
    rd sev_p "$W/sleep.evw.pid"; rm -f $W/sleep.evw.pid
    if [ -n "$sev_p" ] && kill -0 "$sev_p" 2>/dev/null; then
        for sev_c in $(pgrep -P "$sev_p" 2>/dev/null); do kill "$sev_c" 2>/dev/null; done
        kill "$sev_p" 2>/dev/null
    fi
    rm -f $W/sleep.evwake $W/sleep.nap
    return 0
}
# 息屏时还有没做完的安装 / 下载 / 开机（Android 没冻）：Kindle 约一分钟后照样整机休眠，这些就停在半路，要等下次按亮才接着做。
# powerd 进“准备休眠”（约 15 秒）时可以请它推迟，每次顺延 30 秒；别的状态设了不认。一次屏保最多推迟 SAVER_DEFER_S（900）秒，做完就不再推。
# 只管安装、下载、开机，和 compile.sh 认准了要在息屏时编的那一次（compile.saver）；别的编译和传书不推迟（时间长，费电）。
saver_defer_want() {
    [ "${SAVER_DEFER_S:-900}" != 0 ] && [ -f $W/saver_nofreeze ] && [ ! -f $W/saver_frozen ] || return 1
    [ -f $W/splash.on ] || [ -f $W/compile.saver ] && return 0
    alive $W/installing && return 0
    [ -f $W/dl.active ] && [ $(($(date +%s) - $(stat -c %Y $W/dl.active 2>/dev/null || echo 0))) -lt 35 ]
}
saver_defer() { # powerd 的原始状态；sdf_t0 / sdf_n 每次屏保由 sleep_poll_saver_body 清
    [ "$1" = readyToSuspend ] || return 0
    saver_defer_want || return 0
    sw_now; [ -n "$sdf_t0" ] || sdf_t0=$sw_n
    [ $((sw_n - sdf_t0)) -lt ${SAVER_DEFER_S:-900} ] || return 0
    vd_timeout 3 lipc-set-prop -i com.lab126.powerd deferSuspend 30 >/dev/null 2>&1 || return 0
    sdf_n=$((sdf_n + 1)); [ $sdf_n = 1 ] && t "screensaver: an install / download / boot / compile is still running, asked powerd to put off the suspend"
    return 0
}
# 醒来那几秒里又进了屏保（按电源键亮屏，两三秒内又按了一下）：sleep_apply active 要跑两到五秒，这段时间没人订阅 goingToScreenSaver，
# 第二次就漏掉了。结果 VeraDroid 以为亮着、屏上是书页，powerd 却在屏保里：触摸被关掉，一分钟后整机休眠，看上去就是死机，要再按
# 电源键才醒（#815：PW5 内核记录两次短按相隔 2.9 秒，之后屏上停着书页休眠了 7 分钟；核对又因为刚醒的 180 秒宽限不管它）。
# 做法：处理醒来之前先单独挂一个只等 goingToScreenSaver 的守候，主循环重新订阅 SLEEP_REGAP_S（4）秒后才撤，两边有重叠。SLEEP_REGAP=0 关掉。
sleep_regap_start() {
    [ "${SLEEP_REGAP:-1}" = 1 ] && command -v lipc-wait-event >/dev/null 2>&1 || return 0
    sleep_regap_stop
    (
        # 只订一个事件时 lipc-wait-event 只打印数值（“2”），不打印事件名（模拟器 5.16.2.1.1 实测）：有输出就是等到了
        lipc-wait-event com.lab126.powerd goingToScreenSaver </dev/null >$W/sleep.again.out 2>/dev/null && [ -s $W/sleep.again.out ] && : > $W/sleep.again
        rm -f $W/sleep.again.out
    ) </dev/null >/dev/null 2>&1 3>&- &
    echo $! > $W/sleep.again.pid
}
sleep_regap_stop() {
    if [ -f $W/sleep.again.pid ]; then
        rd srg_p "$W/sleep.again.pid"; rm -f $W/sleep.again.pid
        if [ -n "$srg_p" ] && kill -0 "$srg_p" 2>/dev/null; then
            for srg_c in $(pgrep -P "$srg_p" 2>/dev/null); do kill "$srg_c" 2>/dev/null; done
            kill "$srg_p" 2>/dev/null
        fi
    fi
    rm -f $W/sleep.again $W/sleep.again.out
    return 0
}
# 守候记下了“又进屏保”：补做。这时已经又醒了（按了第三下）就算了。返回 0 = 进了屏保
sleep_regap_check() {
    [ -f $W/sleep.again ] || return 1
    sleep_regap_stop
    [ "$(sleep_state)" = active ] && return 1
    sleep_plog "went back to the saver while waking up -> saver"
    t "sleep: the Kindle went back to the screen saver while Android was waking up, following it"
    rm -f $W/sleep.evwake.t
    sleep_apply saver
    return 0
}
sleep_wake_apply() { sleep_regap_start; sleep_apply active; }
sleep_poll_saver() {
    sleep_poll_saver_body; sps_rc=$?
    sleep_saver_evw_stop
    return $sps_rc
}
sleep_poll_saver_body() {
    sp_i=0; sp_stuck_t0=; sp_to_n=0; sp_unk_n=0; sp_to_t0=; sp_to_last=; sp_evw_n=0; sdf_t0=; sdf_n=0
    rm -f $W/sleep.evwake      # 新的一次屏保：上一次守候（被杀前）可能晚写的事件不算
    while kill -0 "$me" 2>/dev/null && [ -f $W/sleep.pid ]; do
        sp_c=; read -r sp_c 2>/dev/null < $W/sleep.cur
        [ "$sp_c" = saver ] || [ -f $W/saver_frozen ] || return 0
        # 守候自己退出了又没带回事件（这个固件的 lipc-wait-event 不认 / 起不来）：一次屏保里最多重起 3 次，免得屏保里反复 fork
        if ! sleep_evw_alive && [ ! -s $W/sleep.evwake ] && [ $sp_evw_n -lt 3 ]; then sp_evw_n=$((sp_evw_n + 1)); sleep_saver_evw_start; fi
        # 省电（perf/battery）：出屏保事件守候在等着时，醒来靠它（事件一到就打断这一轮 sleep），轮询只是兜底（漏事件、powerd 卡死），
        # 不必每 1–5 秒 fork 一次 sleep + lipc-get-prop：头 SLEEP_POLL_FAST_EVW_N（3）次每秒一次，之后每 SLEEP_POLL_SAVER_EVW_S（20）秒一次。
        # 模拟器屏保里（模拟器不休眠，相当于真机屏保里醒着的那几段）休眠监视 1.78 fork/s、1.4 次唤醒/s。守候没起来时照旧（前 15 次每秒、之后每 5 秒）。
        # SLEEP_POLL_SAVER_EVW_S=5 SLEEP_POLL_FAST_EVW_N=15 恢复原来的节奏。
        if sleep_evw_alive; then sp_fn=${SLEEP_POLL_FAST_EVW_N:-3}; sp_sn=${SLEEP_POLL_SAVER_EVW_S:-20}; else sp_fn=${SLEEP_POLL_FAST_N:-15}; sp_sn=${SLEEP_POLL_SAVER_S:-5}; fi
        if [ $sp_i -lt $sp_fn ]; then sp_nap=1; sp_i=$((sp_i + 1)); else sp_nap=$sp_sn; [ "$sp_nap" -gt 5 ] && saver_defer_want && sp_nap=5; fi
        if [ -s $W/sleep.evwake ]; then :
        elif sleep_evw_alive; then
            sleep $sp_nap & sp_np=$!; echo $sp_np > $W/sleep.nap
            [ -s $W/sleep.evwake ] && kill $sp_np 2>/dev/null     # 事件正好落在 sleep 起来和记下 pid 之间
            wait $sp_np 2>/dev/null; rm -f $W/sleep.nap
        else
            sleep $sp_nap
        fi
        [ -f $W/sleep.pid ] || return 1
        # 守候收到了出屏保事件：不再问 powerd（刚醒时它常常答得慢），直接按醒来处理（和亮屏时的事件处理一样）
        if [ -s $W/sleep.evwake ]; then
            sp_ev=; read -r sp_ev < $W/sleep.evwake 2>/dev/null; rm -f $W/sleep.evwake
            sp_c=; read -r sp_c 2>/dev/null < $W/sleep.cur
            if [ "$sp_c" = saver ] || [ -f $W/saver_frozen ]; then
                sp_stuck_t0=; sp_to_n=0; sp_unk_n=0; rm -f $W/sleep.powerd_stuck
                sleep_plog "saver: ${sp_ev:-event} while polling -> wake"
                sw_now; echo "$sw_n" > $W/sleep.evwake.t
                sleep_wake_apply
                return 0
            fi
        fi
        sleep_cpu_tick; sp_tick0=$sct_t
        sp_raw=$(sleep_raw_state)
        saver_defer "$sp_raw"
        case "$sp_raw" in
        active|Active)
            sp_stuck_t0=; sp_to_n=0; sp_unk_n=0; rm -f $W/sleep.powerd_stuck
            sleep_wake_apply
            return 0 ;;
        charging|Charging)
            sp_stuck_t0=; sp_to_n=0; sp_unk_n=0; rm -f $W/sleep.powerd_stuck
            if [ "$(sleep_charging_state)" = active ]; then
                sleep_wake_apply
                return 0
            fi ;;
        screenSaver|screenSaverOn|readyToSuspend|suspending|suspended|sleeping|t1|t2|preSuspend|readyForSuspend|deferSuspend|deferredSuspend|deepSleep|hibernating|userShutdown|*[Ss]creen*[Ss]aver*|*[Ss]uspend*|*[Ss]leep*|*[Hh]ibernat*)
            sp_stuck_t0=; sp_to_n=0; sp_unk_n=0; rm -f $W/sleep.powerd_stuck ;;
        __TIMEOUT__)
            # 屏保中 lipc-get-prop 超时：若 CPU tick 几乎未增长说明在深度休眠，直接清零不探测（GitHub #55）
            sleep_cpu_tick; sp_tick1=$sct_t
            if [ $((sp_tick1 - sp_tick0)) -lt ${SLEEP_STUCK_MIN_TICK:-50} ]; then
                sp_to_n=0; sp_unk_n=0
            else
                # 两次超时之间隔了很久 = 中间真睡过一觉（uptime 含休眠时间），醒来那一下 powerd 忙不算连续卡死，重新计（#384）
                sw_now
                if [ "$sp_to_n" -gt 0 ] && [ $((sw_n - ${sp_to_last:-$sw_n})) -gt ${SLEEP_STUCK_GAP_S:-60} ]; then sp_to_n=0; fi
                [ "$sp_to_n" -eq 0 ] && sp_to_t0=$sw_n
                sp_to_last=$sw_n
                sp_to_n=$((sp_to_n + 1)); sp_unk_n=0
                if [ "$sp_to_n" -ge 2 ]; then
                    sp_ss=$(vd_timeout 5 lipc-get-prop com.lab126.powerd isScreenSaver 2>/dev/null | tr -d ' \r\n')
                    if [ "$sp_ss" = 0 ]; then
                        t "sleep: lipc-get-prop timed out (${sp_to_n}x) but isScreenSaver=0; waking"
                        sleep_plog "lipc timeout (${sp_to_n}x) + isScreenSaver=0 -> wake"
                        sp_stuck_t0=; sp_to_n=0; rm -f $W/sleep.powerd_stuck
                        sleep_wake_apply
                        return 0
                    fi
                    # powerd 连 isScreenSaver 也答不上来（KS3 / KSC 根本没有这个属性 = 永远 err）、CPU 醒着、state 连续超时 >= SLEEP_STUCK_WAKE_N 次：
                    # powerd 卡死。恢复以前的兜底强制唤醒（12-05 改版删掉了，注释还在；PW4 0.8.57“卡在屏保只能长按重启”），并标记 powerd_stuck
                    # 让核对忽略滞留的 screenSaver。isScreenSaver 明确答 1 = powerd 还活着，不动。
                    # 强制唤醒的上限（性能数据 12-22：一台老机型的 powerd 一直不应答，强制唤醒了 534 次、屏保期间每小时掉 4.3% 的电）：
                    # 一小时内已经强制唤醒过 SLEEP_STUCK_WAKE_MAX（默认 3）次，再唤醒只是让 Android 一遍遍醒来、设备睡不下去——
                    # 不再强制唤醒，留在屏保；powerd 恢复应答（下面读到 active / charging）或过了一小时再重新计。
                    sp_fw_n=0; sp_fw_t=0; [ -s $W/sleep.forcewake ] && read -r sp_fw_n sp_fw_t < $W/sleep.forcewake 2>/dev/null
                    case "$sp_fw_n$sp_fw_t" in ''|*[!0-9]*) sp_fw_n=0; sp_fw_t=0 ;; esac
                    [ $((sw_n - sp_fw_t)) -gt 3600 ] && sp_fw_n=0
                    if [ "$sp_ss" != 1 ] && [ "$sp_to_n" -ge ${SLEEP_STUCK_WAKE_N:-4} ] && [ $((sw_n - ${sp_to_t0:-$sw_n})) -ge ${SLEEP_STUCK_MIN_S:-90} ] && [ "$sp_fw_n" -ge ${SLEEP_STUCK_WAKE_MAX:-3} ]; then
                        if [ ! -f $W/sleep.forcewake.capped ]; then
                            : > $W/sleep.forcewake.capped
                            t "sleep: powerd unresponsive again, but already forced awake ${sp_fw_n}x within the hour: staying in the screen saver so the Kindle can sleep"
                            sleep_plog "powerd stuck, forced wake capped (${sp_fw_n}x in the last hour) -> stay in saver"
                        fi
                    elif [ "$sp_ss" != 1 ] && [ "$sp_to_n" -ge ${SLEEP_STUCK_WAKE_N:-4} ] && [ $((sw_n - ${sp_to_t0:-$sw_n})) -ge ${SLEEP_STUCK_MIN_S:-90} ]; then
                        echo "$((sp_fw_n + 1)) $sw_n" > $W/sleep.forcewake 2>/dev/null
                        t "sleep: powerd unresponsive (${sp_to_n}x lipc timeouts, CPU awake, isScreenSaver=${sp_ss:-err}); forcing wake"
                        sleep_plog "powerd stuck (${sp_to_n}x timeouts, isScreenSaver=${sp_ss:-err}) -> forced wake"
                        sp_stuck_t0=; sp_to_n=0; touch $W/sleep.powerd_stuck
                        sleep_wake_apply
                        return 0
                    fi
                    if [ "$sp_to_n" -eq 2 ] || [ $((sp_to_n % 10)) -eq 0 ]; then
                        t "sleep: lipc-get-prop timed out (${sp_to_n}x) while in saver (isScreenSaver=${sp_ss:-err}); staying in saver"
                        sleep_plog "lipc timeout (${sp_to_n}x) in saver (isScreenSaver=${sp_ss:-err})"
                    fi
                fi
            fi ;;
        *)
            sp_unk_n=$((sp_unk_n + 1)); sp_to_n=0
            sp_ss=$(vd_timeout 5 lipc-get-prop com.lab126.powerd isScreenSaver 2>/dev/null | tr -d ' \r\n')
            if [ -n "$sp_raw" ] && [ "$sp_unk_n" -ge 2 ] && [ "$sp_ss" = 0 ]; then
                usleep 500000 2>/dev/null || sleep 1
                sp_ss2=$(vd_timeout 5 lipc-get-prop com.lab126.powerd isScreenSaver 2>/dev/null | tr -d ' \r\n')
                if [ "$sp_ss2" = 0 ] && [ "$(sleep_state)" != saver ]; then
                    t "sleep: unrecognized powerd state '${sp_raw}' (${sp_unk_n}x) and isScreenSaver=0; waking"
                    sleep_plog "unrecognized state '${sp_raw}' (${sp_unk_n}x) + isScreenSaver=0 -> wake"
                    sp_stuck_t0=; sp_unk_n=0; rm -f $W/sleep.powerd_stuck
                    sleep_wake_apply
                    return 0
                fi
            fi
            if [ "$sp_unk_n" -eq 1 ] || [ $((sp_unk_n % 10)) -eq 0 ]; then
                t "sleep: unrecognized powerd state '${sp_raw:-empty}' (${sp_unk_n}x, isScreenSaver=${sp_ss:-err}); staying in saver"
                sleep_plog "unrecognized state '${sp_raw:-empty}' (${sp_unk_n}x, isScreenSaver=${sp_ss:-err})"
            fi ;;
        esac
    done
    return 1
}
sleep_watch() {
    # 订阅 powerd 进 / 出屏保事件，按事件名立刻处理（KPW4 掀盖发出 outOfScreenSaver 的瞬间 state 还在 screenSaver，只看 state 会晚 60-120 秒）。
    # 单次等待模式（不加 -m）：收到首个事件后 lipc-wait-event 立即退出并 flush stdout，彻底避免管道/FIFO 全缓冲把事件卡在缓冲区里导致按电源键等 1 分钟。
    # 同时订阅 wakeupFromSuspend / exitingScreenSaver 兼容 4.1 内核；屏保中每 SLEEP_RESUB_SAVER（默认 5 秒，深度休眠时内核停走不耗电）核对一次兜底。
    rm -f $W/sleep.cur
    me=$(exec sh -c 'echo $PPID')
    s=$(sleep_state); [ -n "$s" ] && sleep_apply "$s"
    sw_fifo=$W/sleep.ev.$me     # 每个 sleep_watch 自己一条（解冻时新起的那个不会和没退干净的旧的抢同一条）
    if [ "${SLEEP_POLL:-0}" != 1 ] && command -v lipc-wait-event >/dev/null 2>&1 && { rm -f $sw_fifo; mkfifo $sw_fifo 2>/dev/null; }; then
        while kill -0 "$me" 2>/dev/null; do
            sw_cur=; read -r sw_cur 2>/dev/null < $W/sleep.cur
            if [ "$sw_cur" = saver ] || [ -f $W/saver_frozen ]; then
                sleep_poll_saver || break
                continue
            fi
            sleep_regap_check && continue
            sw_to=${SLEEP_RESUB:-60}
            sw_rg=0; [ -f $W/sleep.again.pid ] && { sw_rg=1; sw_to=${SLEEP_REGAP_S:-4}; }
            rm -f $sw_fifo; mkfifo $sw_fifo 2>/dev/null || break
            exec 3<>$sw_fifo
            sw_now; sw_t0=$sw_n
            ( lipc-wait-event com.lab126.powerd goingToScreenSaver,outOfScreenSaver,wakeupFromSuspend,exitingScreenSaver </dev/null >&3 2>/dev/null; echo __EOF__ >&3 ) </dev/null >/dev/null 2>&1 &
            sw_lw=$!
            ( sleep $sw_to; echo __TICK__ >&3 ) </dev/null >/dev/null 2>&1 &
            sw_kp=$!
            sw_got_ev=0; sw_eof=0; sw_wake=0
            while read -r ev _ <&3; do
                kill -0 "$me" 2>/dev/null || break
                case "$ev" in
                goingToScreenSaver)
                    sw_got_ev=1
                    rm -f $W/sleep.powerd_stuck
                    sleep_apply saver
                    break ;;
                outOfScreenSaver|exitingScreenSaver)
                    sw_got_ev=1
                    rm -f $W/sleep.powerd_stuck
                    sleep_apply active
                    break ;;
                wakeupFromSuspend)
                    sw_got_ev=1; sw_wake=1
                    for _wi in 1 2 3; do
                        [ "$(sleep_state)" = active ] && { sleep_apply active; sw_wake=0; break; }
                        usleep 300000 2>/dev/null || sleep 1
                    done
                    break ;;
                __TICK__)
                    if [ "$sw_rg" = 1 ]; then     # 上面的订阅早就生效了：看一眼醒来那几秒漏没漏，撤掉守候，这一轮接着等
                        sw_rg=0
                        # 守候起得慢、事件抢在它前面：直接问一次 powerd，隔半秒还在屏保就是漏了
                        if [ ! -f $W/sleep.again ] && [ "$(sleep_state)" = saver ]; then
                            usleep 500000 2>/dev/null || sleep 1
                            [ "$(sleep_state)" = saver ] && : > $W/sleep.again
                        fi
                        sleep_regap_check && { sw_got_ev=1; break; }
                        sleep_regap_stop
                        ( sleep ${SLEEP_RESUB:-60}; echo __TICK__ >&3 ) </dev/null >/dev/null 2>&1 &
                        sw_kp=$!
                        continue
                    fi
                    break ;;
                __EOF__)
                    sw_eof=1
                    break ;;
                esac
            done
            for _sw_c in $(pgrep -P $sw_kp 2>/dev/null) $(pgrep -P $sw_lw 2>/dev/null); do kill -9 $_sw_c 2>/dev/null; done
            kill -9 $sw_kp $sw_lw 2>/dev/null
            wait $sw_kp $sw_lw 2>/dev/null
            exec 3>&-
            [ -f $W/sleep.pid ] || break
            # 仅当本轮未收到有效事件且订阅立即异常退出（__EOF__ 且 <2s）时指数退避 2..60s；深度休眠 uptime 停走超时不退避
            sw_now; sw_t1=$sw_n
            if [ "$sw_got_ev" = 1 ] || [ "$sw_eof" != 1 ] || [ $(( sw_t1 - sw_t0 )) -ge 2 ]; then
                sw_back=2
            else
                sleep ${sw_back:-2}; sw_back=$(( ${sw_back:-2} * 2 )); [ $sw_back -le 60 ] || sw_back=60
            fi
            [ -f $W/sleep.pid ] || break
            # 刚处理完明确事件（goingToScreenSaver / outOfScreenSaver）时跳过即时核对，避免 KPW4 刚唤醒时 state 短暂停在 screenSaver 被误拉回屏保
            if [ "$sw_got_ev" != 1 ] || [ "$sw_wake" = 1 ]; then
                sleep_reconcile
            fi
        done
        rm -f $sw_fifo
        return 0
    fi
    while :; do
        s=$(sleep_state); [ -n "$s" ] && sleep_apply "$s"
        sleep 1
        [ -f $W/sleep.pid ] || break
    done
}
# 插电空闲自动进屏保（feedback #69）：原生 powerd 充电时禁用自动息屏，空闲超过 IDLE_CHARGE_SLEEP_S（默认 auto=screenSaverTimeout/600s）主动模拟电源键
sleep_charge_idle_tick() {
    [ -f "$W/saver_frozen" ] || [ -f "$W/frozen" ] || [ -f "$W/splash.on" ] && return 0
    fis "$W/sleep.cur" saver && return 0
    alive "$W/input.pid" || return 0   # TOPIC #83：触摸直通（无 veradroid-input）时无 lasttouch/lastinput，禁止误触发模拟电源键
    # 上一次算出“离闲置够久最早还要多少秒”，那之前不用再算（走查 12-25 按函数的表：充电时这个函数占看门狗进程的 27%，每轮都跑
    # pidof、lipc-get-prop 和六七个 stat，才发现离上次点屏只有几秒）。这期间再有人点屏只会把时间往后推，不会漏判；最多跳 300 秒，
    # 所以改短了屏保时间也最多晚 5 分钟生效。记在看门狗进程自己的变量里，不起进程。
    _ic_up=; [ -r "${ICI_UPTIME:-/proc/uptime}" ] && { read -r _ic_up _ < "${ICI_UPTIME:-/proc/uptime}"; } 2>/dev/null; _ic_up=${_ic_up%%.*}
    case "$_ic_up" in ''|*[!0-9]*) _ic_up= ;; esac
    case "${ICI_SKIP_UNTIL:-}" in ''|*[!0-9]*) ;; *)
        [ -n "$_ic_up" ] && [ "$_ic_up" -lt "$ICI_SKIP_UNTIL" ] && [ $((ICI_SKIP_UNTIL - _ic_up)) -le 300 ] && return 0 ;;
    esac
    _ics=${IDLE_CHARGE_SLEEP_S:-auto}
    [ "$_ics" = 0 ] && return 0
    type bat_charging >/dev/null 2>&1 && bat_charging || return 0
    [ -f "$W/fwd.id" ] || [ -f "$W/adbfwd.id" ] && return 0
    if [ -f "$W/dl.active" ]; then
        _icd=$(stat -c %Y "$W/dl.active" 2>/dev/null || echo 0)
        [ $(( $(date +%s) - _icd )) -lt 35 ] && return 0
    fi
    pidof dex2oat >/dev/null 2>&1 && return 0
    if [ "$_ics" = auto ]; then
        _ics=$(vd_timeout 3 lipc-get-prop com.lab126.powerd screenSaverTimeout 2>/dev/null | tr -d ' \r\n')
    fi
    case "$_ics" in ''|*[!0-9]*) _ics=600 ;; esac
    [ "$_ics" -ge 60 ] 2>/dev/null || _ics=600
    _ic_now=$(date +%s 2>/dev/null || echo 0)
    case "$_ic_now" in ''|0|*[!0-9]*) return 0 ;; esac
    _ic_last=0
    # “屏幕在换内容”（自动翻页、听书跟读这类没人碰屏的活动）：看 $W/epd.big（翻页延迟统计每分钟看一次 epd.log，有新的大面积帧
    # 才碰它），不直接看 epd.log——桌面 / 角落的时钟每分钟重画一小块也会刷新 epd.log，以前停在桌面上充电永远到不了时限（走查 12-25）。
    # 统计关着（TURNLAT=0）时照旧看 epd.log。
    _ic_scr="$W/epd.big"; [ "${TURNLAT:-1}" = 1 ] || _ic_scr="$W/epd.log"
    for _icf in "$W/lastinput" "$X/lasttouch" "$_ic_scr" "$W/wake.t" "$W/booted"; do
        [ -e "$_icf" ] || continue
        _ict=$(stat -c %Y "$_icf" 2>/dev/null || echo 0)
        case "$_ict" in ''|*[!0-9]*) continue ;; esac
        [ "$_ict" -gt "$_ic_last" ] && _ic_last=$_ict
    done
    [ "$_ic_last" -gt 0 ] || { touch "$W/wake.t" 2>/dev/null; return 0; }
    _ic_idle=$((_ic_now - _ic_last))
    # 要触发之前把翻页延迟统计补到最新（它一分钟才看一次 epd.log）：最近一分钟里要是有大面积的帧，epd.big 现在才被碰到
    if [ "$_ic_idle" -ge "$_ics" ] && [ "${TURNLAT:-1}" = 1 ] && type turnlat_tick >/dev/null 2>&1; then
        TL_T=0; turnlat_tick
        _ict=$(stat -c %Y "$W/epd.big" 2>/dev/null || echo 0)
        case "$_ict" in ''|*[!0-9]*) _ict=0 ;; esac
        [ "$_ict" -gt "$_ic_last" ] && { _ic_last=$_ict; _ic_idle=$((_ic_now - _ic_last)); }
    fi
    if [ "$_ic_idle" -lt "$_ics" ]; then
        if [ -n "$_ic_up" ]; then _ic_w=$((_ics - _ic_idle)); [ "$_ic_w" -gt 300 ] && _ic_w=300; ICI_SKIP_UNTIL=$((_ic_up + _ic_w)); fi
        return 0
    fi
    ICI_SKIP_UNTIL=
    t "screensaver: charging idle ${_ic_idle}s >= ${_ics}s, triggering powerd sleep"
    sleep_plog "charging idle ${_ic_idle}s >= ${_ics}s -> powerButton"
    touch "$W/wake.t" 2>/dev/null || true
    vd_timeout 5 lipc-set-prop -i com.lab126.powerd powerButton 1 >/dev/null 2>&1 \
        || vd_timeout 5 powerd_test -p >/dev/null 2>&1 || true
    return 0
}
# 停掉休眠监视连同它的 lipc-wait-event（只杀父进程的话，订阅和管道另一头会留下来）
sleep_watch_stop() {
    rd sp "$W/sleep.pid"; [ -n "$sp" ] || return 0
    for c in $(pgrep -P "$sp" 2>/dev/null); do
        for gc in $(pgrep -P "$c" 2>/dev/null); do kill $gc 2>/dev/null; done
        kill $c 2>/dev/null
    done
    kill "$sp" 2>/dev/null
    sleep_regap_stop
    rm -f $W/sleep.pid $W/sleep.ev.* $W/sleep.evw.pid $W/sleep.evw.out $W/sleep.evwake $W/sleep.evwake.t $W/sleep.nap
    return 0
}
