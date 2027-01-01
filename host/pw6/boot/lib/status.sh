# SPDX-License-Identifier: GPL-3.0-or-later
# 状态：桌面和面板要显示的东西（电量、前光、色温、Wi-Fi、反色），写进 $X/ctl/status。只在被问时写，不定时轮询（省电）。
# 电量：桌面 / 面板显示的是 Android 的电量（HostLink.status 用 ACTION_BATTERY_CHANGED，盖掉这里的 battery=），而 Android 的电量
# 只在电池 uevent 时更新，平时靠看门狗每 3 分钟写一次 change（bat_poke_tick）。看门狗不在时（Scribe 诊断 2026-11-25：SAVER_EXIT_H
# 的自杀 bug 把看门狗杀了，Android 留着，电量停在 83 %，Kindle 已经 62 %）就一直不动。桌面 / 面板每次要状态时这里也写一次
# change：healthd 马上重读，面板 700 ms / 2.5 s 的复查就拿到新值。冻结时不写；uevent 属性太多的驱动（max77796，见 watchdog.sh）不写。
bat_uevent_poke() {
    # KS3 / KSC (bd718xx-power / Linux 6.6): writing 'change' to power_supply/*/uevent crashes powerd with SIGSEGV (2ms later),
    # causing Upstart respawn -> FL_Open(0) -> brightness ramp loop on every panel pull-down! healthd updates natively on KS3.
    # 只有 KS3 / KSC 跳过：PW6 / PW7 也有 fp9967-bl0，以前按背光节点判断，把它们的电池 uevent 也停了，Android 里电量不动（2026-12-07 审计）
    _sbp_m=; [ -n "${SYS:-}" ] && [ -r "$SYS/model" ] && read -r _sbp_m < "$SYS/model" 2>/dev/null
    case "$_sbp_m" in ks3|ksc) return 0 ;; esac
    _sbp_st=; _sbp_poked=
    for sbp_d in ${BAT_PS_DIR:-/sys/class/power_supply}/*; do
        _sbp_tp=; [ -r "$sbp_d/type" ] && read -r _sbp_tp < "$sbp_d/type" 2>/dev/null
        [ "$_sbp_tp" = Battery ] && [ -r "$sbp_d/status" ] && { _sbp_st=1; break; }
    done
    for sbp_d in ${BAT_PS_DIR:-/sys/class/power_supply}/*; do
        _sbp_tp=; [ -r "$sbp_d/type" ] && read -r _sbp_tp < "$sbp_d/type" 2>/dev/null
        [ "$_sbp_tp" = Battery ] && [ -w "$sbp_d/uevent" ] || continue
        [ "$(wc -l < "$sbp_d/uevent" 2>/dev/null | tr -d " ")" -ge 28 ] 2>/dev/null && continue
        _sbp_c=; [ -r "$sbp_d/capacity" ] && read -r _sbp_c < "$sbp_d/capacity" 2>/dev/null
        case "$_sbp_c" in ''|*[!0-9]*) _sbp_c= ;; esac
        [ -n "$_sbp_c" ] && [ "$_sbp_c" -gt 100 ] 2>/dev/null && continue
        [ -n "$_sbp_st" ] && [ ! -r "$sbp_d/status" ] && continue
        echo change > "$sbp_d/uevent" 2>/dev/null && _sbp_poked=1
    done
    # #535：KO2/KO3/KPW4 的 max77796-battery/uevent 有 31 行属性（>=28），为避开 Kindle powerd parse_uevent 32 槽越界被跳过；
    # 若所有 Battery 节点均被跳过，则改向安全的非 Battery power_supply 节点（如 USB/Mains/max77796-charger，uevent < 24 行）写 change，
    # 既不触发 powerd 越界，又能经 SUBSYSTEM=power_supply 唤醒容器内 healthd 重读 batmirror 镜像电量！
    if [ -z "$_sbp_poked" ]; then
        for sbp_d in ${BAT_PS_DIR:-/sys/class/power_supply}/*; do
            _sbp_tp=; [ -r "$sbp_d/type" ] && read -r _sbp_tp < "$sbp_d/type" 2>/dev/null
            case "$_sbp_tp" in Mains|USB|USB_DCP|USB_CDP|USB_ACA|Wireless) ;; *) continue ;; esac
            [ -w "$sbp_d/uevent" ] || continue
            [ "$(wc -l < "$sbp_d/uevent" 2>/dev/null | tr -d " ")" -lt 24 ] 2>/dev/null || continue
            echo change > "$sbp_d/uevent" 2>/dev/null && { _sbp_poked=1; break; }
        done
    fi
    return 0
}
status_bat_poke() {
    { [ -f "$W/saver_frozen" ] || [ -f "$W/frozen" ]; } && return 0
    type batmirror_update >/dev/null 2>&1 && batmirror_update
    [ -n "${_BM_LAST_BAT:-}" ] && status_batt_write "$_BM_LAST_BAT" "${_BM_LAST_CHG:-0}"
    bat_uevent_poke
    return 0
}
# 电量镜像（#263 KV：微信读书等应用里的电量和面板差几格；#246 KV：没在充电，安卓却一直当作在充电，使用统计停在“正在充电”）。
# 面板 / 桌面显示的是 Kindle 自己的电量（powerd battLevel / isCharging，和 Kindle 桌面一样），安卓的 healthd 读的是驱动原始的
# capacity、status 和充电口的 online，两边对不上。容器起来时把电池的 capacity / status 和各充电口的 online 换成 $W/psy 里的
# 普通文件（bind mount 到只读 sysfs 的单个文件上），之后每次同步电量（看门狗 bat_poke_tick、拉面板时 status_bat_poke）先按 powerd
# 改写这些文件，再照常发 change uevent，healthd 重读到的就是 Kindle 的值。powerd 读不到时不改（文件里是开机时拷的原始值）。
# 文件只能原地改写（bind 的是那个 inode），不能换新文件。BAT_MIRROR=0 关掉（重启 Android 生效）。
batmirror_setup() {   # $1 = 容器根
    [ "${BAT_MIRROR:-1}" = 1 ] || return 0
    command -v lipc-get-prop >/dev/null 2>&1 || return 0
    _bm_l=$(lipc-get-prop com.lab126.powerd battLevel 2>/dev/null)
    case "$_bm_l" in ''|*[!0-9]*) return 0 ;; esac
    _bm_d=$W/psy; rm -rf "$_bm_d"; mkdir -p "$_bm_d" || return 0
    for _bm_p in "$1"/sys/class/power_supply/*; do
        _bm_n=${_bm_p##*/}; _bm_t=; [ -r "$_bm_p/type" ] && read -r _bm_t < "$_bm_p/type" 2>/dev/null
        case "$_bm_t" in
            Battery) _bm_fs="capacity status" ;;
            Mains|USB|USB_DCP|USB_CDP|USB_ACA|Wireless) _bm_fs=online ;;
            *) continue ;;
        esac
        for _bm_f in $_bm_fs; do
            [ -r "$_bm_p/$_bm_f" ] || continue
            mkdir -p "$_bm_d/$_bm_n" && cat "$_bm_p/$_bm_f" > "$_bm_d/$_bm_n/$_bm_f" 2>/dev/null || continue
            if mount --bind "$_bm_d/$_bm_n/$_bm_f" "$_bm_p/$_bm_f" 2>/dev/null; then echo "$_bm_t $_bm_n $_bm_f" >> "$_bm_d/list"
            else rm -f "$_bm_d/$_bm_n/$_bm_f"; fi
        done
    done
    [ -s "$_bm_d/list" ] || return 0
    t "battery: android reads the Kindle's own level / charging ($(tr '\n' ',' < "$_bm_d/list"))"
    batmirror_update "$_bm_l" "$(lipc-get-prop com.lab126.powerd isCharging 2>/dev/null)"
}
batmirror_update() {  # [$1 电量 $2 是否在充电]，不给就问 powerd
    _BM_LAST_BAT=; _BM_LAST_CHG=
    [ -s "$W/psy/list" ] || return 0
    _bu_l=$1; _bu_c=$2
    [ -n "$_bu_l" ] || { _bu_l=$(lipc-get-prop com.lab126.powerd battLevel 2>/dev/null); _bu_c=$(lipc-get-prop com.lab126.powerd isCharging 2>/dev/null); }
    _BM_LAST_BAT=$_bu_l; _BM_LAST_CHG=$_bu_c
    case "$_bu_l" in ''|*[!0-9]*) return 0 ;; esac
    [ "$_bu_l" -le 100 ] 2>/dev/null || return 0
    _bu_st=Discharging; [ "$_bu_c" = 1 ] && { _bu_st=Charging; [ "$_bu_l" -ge 100 ] && _bu_st=Full; }
    _bu_on=0
    while read -r _bu_t _bu_n _bu_f; do
        case "$_bu_f" in
            capacity) _bu_v=$_bu_l ;;
            status) _bu_v=$_bu_st ;;
            online) if [ "$_bu_c" = 1 ] && [ "$_bu_on" = 0 ]; then _bu_v=1; _bu_on=1; else _bu_v=0; fi ;;
            *) continue ;;
        esac
        _bu_x=$W/psy/$_bu_n/$_bu_f; _bu_o=; read -r _bu_o < "$_bu_x" 2>/dev/null
        [ "$_bu_o" = "$_bu_v" ] || echo "$_bu_v" > "$_bu_x" 2>/dev/null
    done < "$W/psy/list"
    return 0
}
_st_ip_valid() {
    case "$1" in
        ''|0.*|127.*|169.254.*) return 1 ;;
        *.*.*.*) return 0 ;;
        *) return 1 ;;
    esac
}
_st_iface_ok() { # 校验无线网卡确实已连接且有默认路由，避免待机唤醒后残留旧 IP 报假在线（#367）
    _sio_d=$1
    if [ -r "${NET_SYS:-/sys/class/net}/$_sio_d/operstate" ]; then
        _sio_op=; read -r _sio_op < "${NET_SYS:-/sys/class/net}/$_sio_d/operstate" 2>/dev/null
        case "$_sio_op" in down|dormant|notpresent) return 1 ;; esac
    fi
    if [ -r "${NET_ROUTE:-/proc/net/route}" ]; then
        _sio_rt=0
        while read -r _sio_i _sio_dst _sio_gw _sio_fl _; do
            [ "$_sio_i" = "$_sio_d" ] && [ "$_sio_dst" = 00000000 ] && [ "$_sio_gw" != 00000000 ] && { _sio_rt=1; break; }
        done < "${NET_ROUTE:-/proc/net/route}" 2>/dev/null
        [ "$_sio_rt" = 1 ] || return 1
    fi
    return 0
}
_st_ip() {
    _si_out=$(ifconfig "$1" 2>/dev/null) || return 1
    case "$_si_out" in
        *"inet addr:"*) _si_t=${_si_out#*inet addr:}; _si_t=${_si_t%%[!0-9.]*} ;;
        *"inet "*) _si_t=${_si_out#*inet }; _si_t=${_si_t%%[!0-9.]*} ;;
        *) return 1 ;;
    esac
    _st_ip_valid "$_si_t" && printf '%s\n' "$_si_t"
}
# R65 / #468：Oasis 1 的充电皮套有自己的电池（sysfs soda_fg，docs/prior-art.md）。桌面“电量”卡片要画主机 / 皮套两根条；
# 容器里那份 soda_fg/capacity 被电量镜像（batmirror_setup）盖成了主机电量，所以在宿主这边读原始值，写进 ctl/batt 的 cover=。
# 没有 soda_fg、读不到、不是 0–100 的数（或驱动报 present=0：皮套没装上）就不写，卡片只画一根条。
status_cover_lines() {
    _sc_d=${BAT_PS_DIR:-/sys/class/power_supply}/soda_fg
    [ -r "$_sc_d/capacity" ] || return 0
    _sc_p=; [ -r "$_sc_d/present" ] && read -r _sc_p < "$_sc_d/present" 2>/dev/null
    [ "$_sc_p" = 0 ] && return 0
    _sc_c=; read -r _sc_c < "$_sc_d/capacity" 2>/dev/null
    case "$_sc_c" in ''|*[!0-9]*) return 0 ;; esac
    # 拔下皮套后 soda_fg 可能不给 present、只报 0：当成没接皮套，不显示“皮套 0%”
    [ "$_sc_c" -ge 1 ] && [ "$_sc_c" -le 100 ] 2>/dev/null || return 0
    echo "cover=$_sc_c"
}
status_batt_write() {
    case "$1" in ''|*[!0-9]*) return 0 ;; esac
    [ "$1" -ge 0 ] && [ "$1" -le 100 ] 2>/dev/null || return 0
    _sb_chg=0; [ "$2" = 1 ] && _sb_chg=1
    _sb_p=$$; [ -r /proc/self/stat ] && read -r _sb_p _ < /proc/self/stat 2>/dev/null || true
    { echo "battery=$1"; echo "charging=$_sb_chg"; status_cover_lines; } > "$X/ctl/batt.tmp.$_sb_p" 2>/dev/null \
        && chmod 0644 "$X/ctl/batt.tmp.$_sb_p" 2>/dev/null \
        && mv -f "$X/ctl/batt.tmp.$_sb_p" "$X/ctl/batt" 2>/dev/null \
        || rm -f "$X/ctl/batt.tmp.$_sb_p" 2>/dev/null
}
status_write() {
    status_bat_poke
    p=com.lab126.powerd
    _vt=; type vd_timeout >/dev/null 2>&1 && _vt="vd_timeout 5"
    _st_mod=; [ -n "${SYS:-}" ] && [ -r "$SYS/model" ] && read -r _st_mod < "$SYS/model" 2>/dev/null
    _is_fp9967=0
    # Only KS3 / KSC bypass powerd LIPC (KPW6 also has fp9967-bl0 but relies on powerd LIPC for accurate cool/warm mixing)
    case "$_st_mod" in ks3|ksc) _is_fp9967=1 ;; esac
    if [ "$_is_fp9967" = 1 ]; then
        # KS3 / KSC (5.18+ / Linux 6.6): ANY legacy lipc-get-prop to com.lab126.powerd (battLevel/isCharging/flIntensity/screenSaverTimeout)
        # can trigger powerd SIGSEGV & Upstart respawn (which resets fp9967 to 0 and ramps brightness up in a loop!).
        # Read battery, charging, and 4-channel frontlight 100% from sysfs with ZERO powerd LIPC calls.
        bat=; chg=0
        for _ps in ${BAT_PS_DIR:-/sys/class/power_supply}/*; do
            _ptp=; [ -r "$_ps/type" ] && read -r _ptp < "$_ps/type" 2>/dev/null
            [ "$_ptp" = Battery ] || continue
            _bc=; [ -r "$_ps/capacity" ] && read -r _bc < "$_ps/capacity" 2>/dev/null
            case "$_bc" in [0-9]*) [ "$_bc" -le 100 ] && bat="$_bc" ;; esac
            _pst=; [ -r "$_ps/status" ] && read -r _pst < "$_ps/status" 2>/dev/null
            case "$_pst" in Charging|Full) chg=1 ;; esac
            [ -n "$bat" ] && break
        done
        fl=; flmax=24; warm=
        # cmd.sh fl_fp9967_apply 记下的逻辑亮度 / 暖光优先（通道值是混合过的，不能直接当 light / warmth）；
        # 硬件已经全灭而记录还亮着 = 别处改过（Kindle 那边），不用记录
        if [ -r "$W/fp9967.logical" ]; then
            read -r _lg_l _lg_w < "$W/fp9967.logical" 2>/dev/null
            _lg_b=; [ -r /sys/class/backlight/fp9967-bl0/brightness ] && read -r _lg_b < /sys/class/backlight/fp9967-bl0/brightness 2>/dev/null
            case "$_lg_l:$_lg_w" in [0-9]*:[0-9]*)
                if [ "$_lg_l" = 0 ] || [ "${_lg_b:-0}" != 0 ]; then fl=$_lg_l; warm=$_lg_w; fi ;;
            esac
        fi
    else
        bat=${_BM_LAST_BAT:-$(lipc-get-prop $p battLevel 2>/dev/null)}
        chg=${_BM_LAST_CHG:-$(lipc-get-prop $p isCharging 2>/dev/null)}
        [ -n "$bat" ] && status_batt_write "$bat" "${chg:-0}"
        fl=$($_vt lipc-get-prop $p flIntensity 2>/dev/null)
        flmax=
        if [ -n "${W:-}" ] && [ -r "$W/fl.max" ]; then
            read -r flmax < "$W/fl.max" 2>/dev/null
            case "$flmax" in ''|*[!0-9]*|0) flmax= ;; esac
        fi
        if [ -z "$flmax" ]; then
            flmax=$($_vt lipc-get-prop $p flMaxIntensity 2>/dev/null)
            case "${W:-}:$flmax" in *:[1-9]*) [ -d "$W" ] && echo "$flmax" > "$W/fl.max" 2>/dev/null || true ;; esac
        fi
        if [ "${HAS_WARMTH:-1}" = 0 ]; then
            warm=
        else
            warm=$($_vt lipc-get-prop $p currentAmberLevel 2>/dev/null)
        fi
    fi
    _has_fl=0
    if [ -n "$fl" ]; then
        _has_fl=1
    elif [ -r /sys/class/backlight/fp9967-bl0/brightness ]; then
        _has_fl=1
        read -r _fb < /sys/class/backlight/fp9967-bl0/brightness 2>/dev/null
        read -r _fm < /sys/class/backlight/fp9967-bl0/max_brightness 2>/dev/null
        case "$_fb:$_fm" in [0-9]*:[1-9]*) fl=$(( (_fb * ${flmax:-24} + _fm / 2) / _fm )) ;; esac
    else
        case "$_st_mod" in
        ks3) ;;
        *)
            for _bld in /sys/class/backlight/*; do
                [ -r "$_bld/brightness" ] || continue
                read -r _fb < "$_bld/brightness" 2>/dev/null
                case "$_fb" in [0-9]*)
                    _has_fl=1
                    _fm=; [ -r "$_bld/max_brightness" ] && read -r _fm < "$_bld/max_brightness" 2>/dev/null
                    case "$_fm" in [1-9]*) fl=$(( (_fb * ${flmax:-24} + _fm / 2) / _fm )) ;; esac
                    break ;;
                esac
            done ;;
        esac
    fi
    _has_warm=0
    if [ "${HAS_WARMTH:-1}" = 0 ]; then
        warm=
    elif [ -n "$warm" ]; then
        _has_warm=1
    elif [ -r /sys/class/backlight/fp9967-bl1/brightness ]; then
        _has_warm=1
        read -r _wb < /sys/class/backlight/fp9967-bl1/brightness 2>/dev/null
        read -r _wm < /sys/class/backlight/fp9967-bl1/max_brightness 2>/dev/null
        case "$_wb:$_wm" in [0-9]*:[1-9]*) warm=$(( (_wb * 24 + _wm / 2) / _wm )) ;; esac
    fi
    wifi=$(wifi_state)
    if [ "$_is_fp9967" = 1 ]; then
        slp=
    else
        slp=$(lipc-get-prop $p screenSaverTimeout 2>/dev/null)
    fi
    lan=
    if [ "$wifi" != 0 ]; then
        _st_iface_ok wlan0 && lan=$(_st_ip wlan0)
        [ -n "$lan" ] || { _st_iface_ok mlan0 && lan=$(_st_ip mlan0); }
    fi
    # QEMU/USB-net and some jailbreaks expose eth0 instead of wlan0.
    [ -n "$lan" ] || lan=$(_st_ip eth0)
    ssid=
    _st_wconn=0
    if [ "$wifi" = 1 ] && [ -n "$lan" ]; then
        _st_wconn=1
        ssid=$(iwgetid -r 2>/dev/null | tr -d '\r\n')
        if [ -z "$ssid" ] && command -v lipc-hash-prop >/dev/null 2>&1; then
            _st_ce=$(vd_timeout 2 lipc-hash-prop -n com.lab126.wifid currentEssid 2>/dev/null)
            # 不看 connected 字段：KPW5 的 wifid 连着时它也会写 no（cmd.sh wifi_essid_any 同样不看），面板就只剩“已连接”、没有网络名（#841）。
            # 走到这里已经核对过网卡在线、有地址和默认路由
            ssid=$(printf '%s\n' "$_st_ce" | sed -n 's/^[[:space:]]*essid = "\(.*\)"[[:space:]]*$/\1/p' | head -1 | tr -d '\r\n')
        fi
        case "$ssid" in ''|none|null) ssid= ;; esac
    fi
    inv=
    if [ -r "$X/settings" ]; then
        while IFS='=' read -r _sk _sv || [ -n "$_sk" ]; do
            [ "$_sk" = KFB_INVERT ] && inv=$_sv
        done < "$X/settings" 2>/dev/null
    fi
    _sw_v=; [ -r "$VD/version" ] && read -r _sw_v < "$VD/version" 2>/dev/null
    case "$_sw_v" in ''|*[!0-9.]*) [ -r "$VD/version" ] && _sw_v=$(head -1 "$VD/version" 2>/dev/null | tr -cd '0-9.') || _sw_v= ;; esac
    _sw_ic=; [ -r "$VD/image-class" ] && read -r _sw_ic < "$VD/image-class" 2>/dev/null
    case "$_sw_ic" in ''|*[!A-Za-z0-9_-]*) [ -r "$VD/image-class" ] && _sw_ic=$(head -1 "$VD/image-class" 2>/dev/null | tr -cd 'A-Za-z0-9_-') || _sw_ic= ;; esac
    _sw_au=; [ -r "$VD/autoupdate" ] && read -r _sw_au < "$VD/autoupdate" 2>/dev/null
    _sw_ua=; [ -r "$VD/update.available" ] && _sw_ua=$(sed -n 's/^version=//p' "$VD/update.available" 2>/dev/null | head -1 | tr -cd '0-9.')
    _sm_t=0; _sm_a=0; _sm_f=0; _sm_c=0
    if [ -r /proc/meminfo ]; then
        while read -r _mk _mv _; do
            case "$_mk" in
                MemTotal:) _sm_t=${_mv:-0} ;;
                MemAvailable:) _sm_a=${_mv:-0} ;;
                MemFree:) _sm_f=${_mv:-0} ;;
                Cached:) _sm_c=${_mv:-0} ;;
            esac
            [ "$_sm_t" -gt 0 ] && [ "$_sm_a" -gt 0 ] 2>/dev/null && break
        done < /proc/meminfo 2>/dev/null
    fi
    [ "$_sm_a" -gt 0 ] 2>/dev/null && _sm_av=$_sm_a || _sm_av=$((_sm_f + _sm_c))
    _fb_bpp=; [ -r /sys/class/graphics/fb0/bits_per_pixel ] && read -r _fb_bpp < /sys/class/graphics/fb0/bits_per_pixel 2>/dev/null
    _sp=$$; [ -r /proc/self/stat ] && read -r _sp _ < /proc/self/stat 2>/dev/null || true
    {
        echo "battery=${bat:-0}"; echo "charging=${chg:-0}"
        echo "light=${fl:-0}"; echo "lightmax=${flmax:-24}"; echo "warmth=${warm:-0}"
        echo "wifi=${wifi:-1}"; echo "wificonn=${_st_wconn:-0}"; echo "ssid=$ssid"; echo "invert=${inv:-0}"; echo "sleep=${slp:-600}"; echo "lanip=$lan"
        # 机型 / 固件能力（vd-fwcheck 实测）：只有 PW6 有暖光（currentAmberLevel）；5.16 及更老的固件没有
        # screenSaverTimeout，自动休眠时间改不了。桌面据此隐藏色温、自动休眠设置。
        # 低内存模式（lib/settings.sh）：lowmem = 现在是否生效，lowmem_setting = 用户的选择（auto / on / off），
        # kindleui = Android 在前台时 Kindle 界面的处置（keep 只暂停 / freeze 后台进程冻住 / stop 框架停掉：返回 Kindle 要约一分钟）
        lowmem && echo "lowmem=1" || echo "lowmem=0"
        echo "lowmem_setting=${LOWMEM:-auto}"; echo "kindleui=$(kindle_ui_mode)"
        # 系统更新（桌面的“检查系统更新”和“自动更新”设置用；容器里看不到 $VD）：装的版本、按类别编的系统、
        # 自动更新方式（1 自动安装 / notify 只提醒 / 0 关闭）、只提醒时宿主发现的新版本
        echo "sysversion=$_sw_v"; echo "imageclass=$_sw_ic"
        # 问题反馈的二维码（桌面）：机型代号和 Kindle 固件号，手机扫码打开官网反馈页时预填
        _st_hm=; [ -r "$SYS/model" ] && read -r _st_hm < "$SYS/model" 2>/dev/null
        echo "hwmodel=$(printf %s "$_st_hm" | tr -cd '0-9A-Za-z_.-' | cut -c1-24)"
        echo "kfw=$(head -1 /etc/prettyversion.txt 2>/dev/null | sed -n 's/.*Kindle[^0-9]*\([0-9][0-9.]*\).*/\1/p' | cut -c1-20)"
        case "$_sw_au" in 0) echo "autoupdate=0" ;; notify) echo "autoupdate=notify" ;; *) echo "autoupdate=1" ;; esac
        echo "update_available=$_sw_ua"
        echo "memtotal_mb=$((_sm_t / 1024))"; echo "memavail_mb=$((_sm_av / 1024))"
        echo "haswarmth=$_has_warm"
        [ -n "$slp" ] && echo "hassleeptime=1" || echo "hassleeptime=0"
        type sleep_wifi_eff >/dev/null 2>&1 && echo "sleepwifioff=$(sleep_wifi_eff)"
        echo "haslight=$_has_fl"
        # #413：i.MX EPDC 屏（/proc/fb 里是 mxc_epdc_fb：PW2–PW4 / Voyage / Oasis / KT4…）桌面才显示“老机型刷新兼容模式”（EPD_IMX_WAITLOCK）
        _st_fb=$(sed -n '1s/^[0-9]* *//p' /proc/fb 2>/dev/null)
        case "$_st_fb" in mxc*|*epdc*) echo "imxepd=1" ;; *) echo "imxepd=0" ;; esac
        if [ "$_st_mod" = cs ] || [ "$_st_mod" = ksc ] || [ "$_fb_bpp" = 32 ]; then echo "hascolor=1"; else echo "hascolor=0"; fi
        # 自动亮度：powerd 有 flAuto，而且机器上真有光线传感器才显示这个开关。
        # 传感器的判断：iio 设备里有 in_illuminance*，或者输入设备 / sensors 类里有名字带 als / lux / light 的。
        # （PW6 普通版实测没有传感器：flAuto 属性在，但没有任何这类设备。签名版 / Scribe 没有真机验证过。）
        if [ "$_is_fp9967" = 1 ] || { [ -n "${W:-}" ] && [ -f "$W/status.noals" ]; }; then
            echo "haslightauto=0"
        else
            fla=$(lipc-get-prop $p flAuto 2>/dev/null); als=
            [ "$fla" = 1 ] && [ -n "${W:-}" ] && rm -f "$W/fl.auto_off"
            for _al_p in /sys/bus/iio/devices/*/in_illuminance*; do [ -e "$_al_p" ] && { als=1; break; }; done
            # powerd 自己的读数：alsLux >= 0 = 有传感器（没有传感器时是 -1，PW5 5.16.2 模拟器实测）
            [ -z "$als" ] && ls_l=$(lipc-get-prop $p alsLux 2>/dev/null) && [ "$ls_l" -ge 0 ] 2>/dev/null && als=1
            [ -z "$als" ] && cat /sys/class/input/*/device/name /sys/class/sensors/*/name /sys/bus/iio/devices/*/name 2>/dev/null | grep -qiE "(^|[^a-z])(als|lux|light)" && als=1
            if [ -n "$fla" ] && [ -n "$als" ]; then
                echo "haslightauto=1"; echo "lightauto=$fla"
            else
                echo "haslightauto=0"
                # 只在 powerd 答了 flAuto 和 alsLux 时记“没有传感器”：开机时 powerd 忙 / lipc 超时不能把自动亮度开关整个会话藏掉
                [ -z "$als" ] && [ -n "$fla" ] && [ -n "$ls_l" ] && [ -n "${W:-}" ] && [ -d "$W" ] && : > "$W/status.noals" 2>/dev/null || true
            fi
        fi
        # 蓝牙翻页器桥（bt.sh）：bt=1 桥在跑，btdev=当前接管的设备
        type bt_status_lines >/dev/null 2>&1 && bt_status_lines
        # 电量统计（energy.sh）：batstart=Android 启动时 / 上次充电后的电量，batmins=过了几分钟，batdrain=每小时掉几 %
        type bat_status_lines >/dev/null 2>&1 && bat_status_lines
        # Wi-Fi 省电现在的状态（on / off，读不到就不写）和设置
        ps=$(type wifi_ps_state >/dev/null 2>&1 && wifi_ps_state); [ -n "$ps" ] && echo "wifips=$ps"
        echo "wifipsmode=${WIFI_PS:-auto}"
        if [ -e /lib/ld-linux-armhf.so.3 ]; then _vdk="$VD/bin/vdkaf"; else _vdk="$VD/bin/vdkaf-sf"; fi
        [ -f "$_vdk" ] && [ ! -x "$_vdk" ] && chmod 755 "$_vdk" 2>/dev/null   # 社区 #78：更新后丢了执行位，开机直启一直“没有执行权限”
        if [ -f /etc/upstart/framework.conf ] && [ -f "$VD/boot/direct-boot/enable-direct-boot.sh" ] && [ -x "$_vdk" ]; then echo "hasdirectboot=1"; else echo "hasdirectboot=0"
            # 不支持的原因给桌面看（以前开关直接不显示，用户以为找错了地方：#105 PW5 2.10.68）
            if [ ! -f /etc/upstart/framework.conf ]; then echo "directbootwhy=noframework"
            elif [ ! -f "$VD/boot/direct-boot/enable-direct-boot.sh" ]; then echo "directbootwhy=noscript"
            # 软浮点固件（PW5 5.16.2 及更早）上框架不能停（framework.sh 会退回 keep），不是“没有执行权限”（#299）
            elif [ ! -e /lib/ld-linux-armhf.so.3 ]; then echo "directbootwhy=oldfw"
            else echo "directbootwhy=nokaf"; fi
        fi
        if [ -f "$VD/state/direct-boot.on" ] && [ -f /etc/upstart/veradroid-boot.conf ]; then echo "directboot=1"; else echo "directboot=0"; fi
        # 开机直进不起 Kindle 界面（实验，cmd directboot nogui-on/off）：hasnogui = 固件有 lab126_gui 任务；directbootnogui = 开着且装的是认它的任务
        echo "tier=${TIER_ACTIVE:-}"     # 自动分档（lib/tier.sh）：T1..T4 / off
        if [ -f /etc/upstart/lab126_gui.conf ] && [ -f "$VD/boot/direct-boot/veradroid-nogui.conf" ]; then echo "hasnogui=1"; else echo "hasnogui=0"; fi
        if [ -f "$VD/state/direct-boot.nogui" ] && [ -f /etc/upstart/veradroid-nogui.conf ] && grep -q nogui.arm /etc/upstart/veradroid-boot.conf 2>/dev/null; then echo "directbootnogui=1"; else echo "directbootnogui=0"; fi
    } > "$X/ctl/status.tmp.$_sp" && mv -f "$X/ctl/status.tmp.$_sp" $X/ctl/status
    status_batt_write "$bat" "$chg"
}
