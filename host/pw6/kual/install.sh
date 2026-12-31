#!/bin/sh
# KUAL menu: install or update VeraDroid, for jailbreaks whose library does not run .sh "books"
# (KUAL / MRPI only, older Universal jailbreaks). Same steps as the library scripts:
#   install.sh online    联网安装 / 更新，按内核自动选安装器（和书库脚本一样）：
#                          3.0 / 4.1 内核（老机型 PW2 / PW3 / PW4 / Voyage / Oasis 2 / 3 / 入门款 2019）
#                            = VeraDroid-Legacy.sh：先整屏说明，10 秒后、5 分钟内再点一次才装（已装过的更新不用），用 static/bootstrap-legacy.sh
#                          其他内核 = VeraDroid-Experimental.sh：bootstrap.sh + VD_EXPERIMENTAL=1
#                            （bootstrap 自己认 PW6 / Colorsoft / PW5 / KT5 / KT6 / Scribe，PW6 上这个变量不起作用）
#   install.sh offline   documents 里的离线包（VeraDroid-Offline.sh；老机型同样要点两次）
#   install.sh experimental  旧菜单项的名字（升级前装的 menu.json 还在用），和 online 一样
# 同一个文件在 host/pw6、host/k49、host/legacy 的 kual/ 里，也是官网 static/veradroid-kual.zip 里的那份（两条线共用）。
PATH=/usr/bin:/bin:/usr/sbin:/sbin:$PATH; export PATH
trap '' PIPE HUP
BASE=${VD_BASE:-https://veradroid.wenjin.jp}
LOG=/mnt/us/veradroid/logs/install.log
mkdir -p /mnt/us/veradroid/logs 2>/dev/null
if : >>"$LOG" 2>/dev/null; then exec >>"$LOG" 2>&1; fi
KR=${VD_TEST_UNAME:-$(uname -r)}
mode=${1:-online}
echo "==== $(date) KUAL install.sh $mode: uid=$(id -u 2>/dev/null) kernel $KR fw=$(head -1 /etc/prettyversion.txt 2>/dev/null)"
rm -f /tmp/vd-progress.on
EN=   # eips 后备时显示的英文（eips 没有中文字形），| 分行
screen() { # 多行文字整屏显示：fbink + Kindle 自带中文字体；都不行就用 eips 写 $EN
    eips -c >/dev/null 2>&1 || true
    ft=; for c in /usr/java/lib/fonts/STHeitiMedium.ttf /usr/java/lib/fonts/STSongMedium.ttf /usr/java/lib/fonts/MYingHeiSMedium.ttf; do [ -f "$c" ] && ft=$c && break; done
    txt=$(printf '%s\n' "$@")
    w=$(cut -d, -f1 /sys/class/graphics/fb0/virtual_size 2>/dev/null); px=$((${w:-0} / 40)); [ "$px" -ge 24 ] 2>/dev/null || px=24
    if [ -n "$ft" ]; then   # 每个候选都试：noexec 的 /mnt/base-us、老固件上起不来的动态 fbink
        for fb in "$(command -v fbink 2>/dev/null)" /mnt/base-us/veradroid/bin/fbink /var/local/kmc/bin/fbink /mnt/us/libkh/bin/fbink /mnt/us/koreader/fbink; do
            [ -n "$fb" ] && [ -x "$fb" ] || continue
            "$fb" -q -c -t regular="$ft",px=$px,top=40,left=30,right=30 "$txt" >/dev/null 2>&1 && return 0
        done
    fi
    r=1; printf '%s\n' "${EN:-$txt}" | tr '|!' '\n.' | while IFS= read -r l; do case "$l" in -*) l=" $l" ;; esac; eips 1 $r "$l" >/dev/null 2>&1 || true; r=$((r + 2)); done   # 行首的 - 会被 eips 当成参数（行号印到左上角），! 没有字形、后面的字也不画
}
# 安装器画了整屏进度画面（/tmp/vd-progress.on）以后不再往上写：原因和代码已经在画面上
say() { echo "$1"; [ -f /tmp/vd-progress.on ] && return 0; EN=${2:-VeraDroid}; screen "$1"; EN=; }
fail() {
    echo "$1"
    if [ ! -f /tmp/vd-progress.on ]; then
        EN="${2:-VeraDroid: install failed}|Log: veradroid/logs/install.log"; screen "$1" "日志：veradroid/logs/install.log"; EN=
    fi
    sleep 10; exit 1
}
if [ "$(id -u 2>/dev/null)" != 0 ] && [ -z "${VD_SU_TRIED:-}" ]; then
    case "$mode" in online|offline|experimental) ;; *) fail "未知的菜单项：$mode" "Unknown menu item: $mode" ;; esac
    SELF=$0
    case "$SELF" in /*) ;; *) SELF="$(pwd)/$SELF" ;; esac
    # 先找真能给 root 的 su（su -c 'id -u' 得 0），再 exec 过去只跑一次：以前 `su -c ... && exit 0`，安装失败（非 0）也会换下一个 su 再装一遍
    for su in /var/local/mkk/su /var/local/kmc/bin/su /var/local/kmc/kindlehf/bin/su /usr/bin/su /bin/su; do
        [ -x "$su" ] || continue
        [ "$("$su" -c 'id -u' </dev/null 2>/dev/null)" = 0 ] || { echo "KUAL install.sh: $su does not work here"; continue; }
        echo "KUAL install.sh: not root (uid=$(id -u 2>/dev/null)), retrying through $su"
        exec "$su" -c "VD_SU_TRIED=1 VD_INSTALL_BG=${VD_INSTALL_BG:-} sh '$SELF' '$mode'" </dev/null
    done
fi
[ "$(id -u 2>/dev/null)" = 0 ] || fail "VeraDroid：需要越狱后的 root 权限" "VeraDroid: needs root (is the jailbreak active?)"
if [ -z "${VD_TEST_UNAME:-}" ] && [ -z "${VD_INSTALL_BG:-}" ] && command -v setsid >/dev/null 2>&1; then
    SELF=$0
    case "$SELF" in /*) ;; *) SELF="$(pwd)/$SELF" ;; esac
    cd /
    VD_INSTALL_BG=1 setsid sh "$SELF" "$mode" </dev/null >/dev/null 2>&1 &
    exit 0
fi
case "$mode" in
    offline)
        for d in /mnt/us/documents /mnt/base-us/documents; do
            [ -f "$d/VeraDroid-Offline.sh" ] && exec sh "$d/VeraDroid-Offline.sh"
        done
        fail "documents 里没有离线包（VeraDroid-Offline.sh）：请把官网离线整包里的文件全部放进 documents" "No offline package (VeraDroid-Offline.sh) in documents"
        ;;
    online|experimental) ;;
    *) fail "未知的菜单项：$mode" "Unknown menu item: $mode" ;;
esac
command -v curl >/dev/null 2>&1 || fail "VeraDroid：找不到 curl，无法联网安装；请改用离线整包" "VeraDroid: no curl; use the offline package"
export VD_EXPERIMENTAL=1
BS_URL="$BASE/bootstrap.sh"
EMU=
case "$KR" in
    3.*) EMU="3.0 内核（PW2 / PW3 / Voyage 一代）"; EMU_EN="kernel 3.0 (PW2/PW3/Voyage)" ;;
    4.1.*) EMU="4.1 内核（PW4 / 入门款 2019 / Oasis 2 / Oasis 3）"; EMU_EN="kernel 4.1 (PW4/KT4/Oasis 2/Oasis 3)" ;;
esac
if [ -n "$EMU" ]; then
    # 老机型：和 VeraDroid-Legacy.sh 一样，只在模拟器上验证过，先说明风险，10 秒到 5 分钟内再点一次才继续
    BS_URL="$BASE/static/bootstrap-legacy.sh"
    CF=/mnt/base-us/veradroid/state/confirm
    mkdir -p /mnt/base-us/veradroid/state 2>/dev/null
    bid=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null); now=$(cut -d. -f1 /proc/uptime)
    set -- $(cat "$CF" 2>/dev/null); cw=${1:-}; cb=${2:-}; cu=${3:-0}
    case "$cu" in ''|*[!0-9]*) cu=0; cw= ;; esac
    age=-1; [ "$cw" = install ] && [ "$cb" = "$bid" ] && age=$((now - cu))   # -1：这次开机没点过
    rm -f "$CF"
    # 安装器正在跑的时候又点了一次：这次点击不算，不回到“还没有开始安装，请再点一次”的确认画面（和 VeraDroid-Offline.sh 同一规则）。
    # 锁是安装器自己的（state/install.lock），只认还活着的安装器进程
    lp=$(cat /mnt/base-us/veradroid/state/install.lock/pid 2>/dev/null)
    if [ -n "$lp" ] && kill -0 "$lp" 2>/dev/null && grep -qa bootstrap "/proc/$lp/cmdline" 2>/dev/null; then
        echo "installer already running (pid $lp): this tap is ignored"
        say "VeraDroid：已经在安装了，这次点击不算，不用再点；装完会自动启动" "VeraDroid: already installing, this tap was ignored."
        exit 0
    fi
    if [ -d /mnt/base-us/veradroid/boot ] && [ -f /mnt/base-us/veradroid-sys.img ]; then
        # 已经装着：第一次安装时确认过了，更新不用再点两次（和 bootstrap-legacy.sh、VeraDroid-Update.sh 同一规则）
        echo "emulator-only model ($EMU): already installed, updating without a second tap"
        export VD_EMUONLY_OK=1
    elif [ "$age" -ge 10 ] && [ "$age" -le 300 ]; then   # 说明画面自己就占 40 秒，2 分钟太紧（线上有 119 秒才点上的）
        echo "emulator-only model ($EMU): confirmed by the second tap after ${age}s"
        export VD_EMUONLY_OK=1
    else
        t0=$now; note=; note_en=
        if [ "$age" -ge 0 ] && [ "$age" -lt 10 ]; then   # 点早了：保留第一次的时间，不重新计时
            t0=$cu; note="【点得太快】还没有开始安装，请等 $((10 - age)) 秒以后再点一次。"; note_en="TOO SOON: wait $((10 - age)) s, then tap again."
            echo "emulator-only model: tapped again after only ${age}s, first tap kept"
        elif [ "$age" -gt 300 ]; then
            note="【已过期】上次点击是 $((age / 60)) 分钟前，需要重新确认。"; note_en="EXPIRED: last tap was $((age / 60)) min ago, confirm again."
            echo "emulator-only model: last tap was ${age}s ago, expired"
        fi
        fwv=$(sed -n 's/.*Kindle[[:space:]]*\([0-9][0-9.]*\).*/\1/p' /etc/prettyversion.txt 2>/dev/null | head -1)
        echo "emulator-only model ($EMU, fw $fwv): warning shown, waiting for the second tap"
        me="install $bid $t0 $$"   # 第 4 段区分是哪一次点击：又点了一次，前一次就不再重画
        echo "$me" > "$CF"; sync
        i=0
        EN="VeraDroid: OLD Kindle model, TEST build|${note_en:+$note_en|}$EMU_EN, firmware ${fwv:-?}|Works on real devices of this family, but|not every firmware is tested. A failed start|returns to the Kindle by itself (~15 min).|The Kindle system partition is not changed.|Back up your books first.||Nothing is installed yet.|To install: open KUAL again and tap|this menu item again after 10 s (within 5 min).|To cancel: do nothing."
        while [ $i -lt 4 ]; do   # 书库界面可能会盖住：40 秒里重画几次
            [ "$(cat "$CF" 2>/dev/null)" = "$me" ] || break
            screen "VeraDroid 实验机型 · 测试版" ${note:+"$note"} "这台：$EMU，固件 ${fwv:-?}" "-------------------------------" \
                "【并非卡死】这是老机型的安装确认画面。" "同类机型已有真机在用，但不是每个固件都验证过；" "启动失败会自动回到 Kindle（最多约 15 分钟）。" \
                "不会改动 Kindle 系统分区，只在用户存储里放文件。" "安装前会记下书库清单并备份小文件。" \
                "请先用 USB 把重要的书拷到电脑！" "卸载：Android 设置→设备与更新→卸载 VeraDroid。" "-------------------------------" \
                "现在还没有开始安装。" "确认安装：10 秒后、5 分钟内在 KUAL 里再点一次这一项。" "不想装：什么都不用做。"
            [ "$(cat "$CF" 2>/dev/null)" = "$me" ] || break
            sleep 10
            [ "$(cat "$CF" 2>/dev/null)" = "$me" ] || break
            i=$((i + 1))
        done
        [ $i -lt 4 ] || echo "explanation closed, no second tap yet: nothing installed"
        exit 0
    fi
fi
echo "installer: $BS_URL (VD_EXPERIMENTAL=1${VD_EMUONLY_OK:+ VD_EMUONLY_OK=1})"
# A private file per run: a second tap (or a library installer) used to truncate the very file the first run was still reading;
# a stalled connection hung forever, and a captive-portal page was executed as shell.
BSF=/tmp/vd-bootstrap.$$.sh; rm -f "$BSF"
# 主站下不来再试国内镜像 dl.wenjin.jp（同书库脚本 VeraDroid-Experimental.sh / VeraDroid-Legacy.sh 的 BS_ALT；以前 KUAL 只试主站）
BS_ALT="https://dl.wenjin.jp${BS_URL#"$BASE"}"
# BEGIN vd_dlbs（联网入口下载安装器：5 个入口脚本里一字不差，唯一来源 tools/entry/dlbs.sh，tools/entry/sync-dlbs.py 同步，tests/entry-download-test.sh 比对）
# 以前用 curl --retry 2、单次最长 120–180 秒、主站镜像各一轮：最坏十几分钟屏幕上只有一句“正在下载安装器…”，用户分不清卡死还是在等
# （反馈 #597 / #598）。现在自己控制重试：主站、镜像交替最多 4 次，单次连接 15 秒、总共 80 秒，连上了却 30 秒都不到 1 KB/s 也算失败；
# 整段不超过 VD_DL_BUDGET 秒（默认 330）。每次尝试前调入口自己的 vd_dl_note 中文 英文，把“第几次、哪条线路、已等多久、上次为什么失败”写到屏幕上。
# 安装器约 420 KB：80 秒下完要 5 KB/s 以上，再慢的网请用离线整包。
vd_dl_why() { # curl 退出码（97 = 下回来的不是完整脚本） -> DW_ZH / DW_EN，一句人话
    case "$1" in
        6) DW_ZH="解析不了域名（DNS）"; DW_EN="DNS lookup failed" ;;
        7) DW_ZH="连不上服务器"; DW_EN="cannot connect to the server" ;;
        28) DW_ZH="超时（网络太慢或没有响应）"; DW_EN="timed out, network too slow or silent" ;;
        35|51|53|54|58|59|60|64|66|77|80|82|83|90|91) DW_ZH="安全连接（TLS）握手失败"; DW_EN="TLS handshake failed" ;;
        22) DW_ZH="服务器返回了错误"; DW_EN="the server returned an error" ;;
        18|52|55|56|92) DW_ZH="下载中途断了"; DW_EN="connection dropped" ;;
        23) DW_ZH="写不进 /tmp（空间满了）"; DW_EN="cannot write to /tmp" ;;
        97) DW_ZH="下载回来的不是完整的安装脚本（半截文件或上网登录页）"; DW_EN="got a truncated file or a login page" ;;
        *) DW_ZH="下载失败"; DW_EN="download failed" ;;
    esac
}
vd_dl_bs() { # 主站地址 镜像地址 输出文件：成功返回 0；失败返回最后一次的 curl 退出码（97 = 脚本不完整）。VD_DL_TRIES / VD_DL_SECS = 试了几次、共多少秒
    dl_t0=$(date +%s); dl_n=0; dl_rc=1; VD_DL_TRIES=0; VD_DL_SECS=0
    while [ $dl_n -lt 4 ]; do
        dl_el=$(( $(date +%s) - dl_t0 )); dl_left=$(( ${VD_DL_BUDGET:-330} - dl_el ))
        [ $dl_left -ge 20 ] || break
        dl_n=$((dl_n + 1)); dl_mt=80; [ $dl_left -lt 80 ] && dl_mt=$dl_left
        case $dl_n in 1|3) dl_u=$1; dl_lz=主线路; dl_le=main ;; *) dl_u=$2; dl_lz=镜像线路; dl_le=mirror ;; esac
        if [ $dl_n = 1 ]; then vd_dl_note "VeraDroid：正在下载安装器…" "VeraDroid: downloading the installer..."
        else vd_dl_note "VeraDroid：正在下载安装器…（第 $dl_n 次，$dl_lz，已等 $dl_el 秒。上次：$DW_ZH）" "$(printf '%-64s' "Downloading installer: try $dl_n/4, $dl_le, $dl_el s (last: curl $dl_rc)")"; fi   # 补空格：有的入口只重写这一行，要盖住上一次更长的尾巴
        rm -f "$3"
        ${VD_DL_CURL:-curl} -fsSL --connect-timeout 15 --max-time $dl_mt --speed-limit 1000 --speed-time 30 "$dl_u?t=$(date +%s)" -o "$3" && dl_rc=0 || dl_rc=$?
        if [ $dl_rc = 0 ]; then
            if [ -s "$3" ] && sh -n "$3" 2>/dev/null; then
                VD_DL_TRIES=$dl_n; VD_DL_SECS=$(( $(date +%s) - dl_t0 ))
                echo "vd_dl_bs: ok from $dl_u (try $dl_n, $VD_DL_SECS s)"; return 0
            fi
            dl_rc=97
        fi
        vd_dl_why $dl_rc
        echo "vd_dl_bs: try $dl_n failed from $dl_u (rc=$dl_rc: $DW_EN, $(( $(date +%s) - dl_t0 )) s so far)"
        rm -f "$3"
        [ $dl_n -lt 4 ] && sleep 2
    done
    VD_DL_TRIES=$dl_n; VD_DL_SECS=$(( $(date +%s) - dl_t0 )); return $dl_rc
}
# END vd_dlbs
vd_dl_note() { say "$1" "$2"; }
vd_dl_bs "$BS_URL" "$BS_ALT" "$BSF" || {
    rc=$?; vd_dl_why $rc; rm -f "$BSF"
    fail "VeraDroid：下载安装器失败：$DW_ZH（curl $rc，试了 $VD_DL_TRIES 次，共 $VD_DL_SECS 秒）。请检查 Wi-Fi；国内网络可改用离线整包" "Installer download failed: $DW_EN|(curl $rc, $VD_DL_TRIES tries, $VD_DL_SECS s). Check Wi-Fi or use the offline package."
}
sh "$BSF"
rc=$?
rm -f "$BSF"
echo "bootstrap rc=$rc"
# 安装器在进度画面出现之前就停下（机型 / 分辨率 / 固件检查）时，原因只在日志里：把它的最后一句话也写到屏幕上
why=; whyen=; [ -f "$LOG" ] && why=$(tail -n 20 "$LOG" 2>/dev/null | grep -v -e '^bootstrap rc=' -e '^EN: ' -e '^[[:space:]]*$' | tail -1 | cut -c1-120)
[ -f "$LOG" ] && whyen=$(tail -n 20 "$LOG" 2>/dev/null | sed -n 's/^EN: //p' | tail -1 | cut -c1-120)
[ "$rc" = 0 ] || fail "VeraDroid：安装失败（代码 $rc）${why:+：$why}" "${whyen:-VeraDroid: install failed (code $rc)}"
exit 0
