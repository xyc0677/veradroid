#!/bin/sh
# Name: VeraDroid 安装（在线，老机型）
# Author: ajie / wenjin.jp
# Icon: data:image/png;base64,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
# After Vera jailbreak: put this file in the Kindle documents folder and tap it once.
# OLD models (PW2 / PW3 / PW4 / Voyage / Oasis 2 / Oasis 3): only verified in emulators. Installs or updates.
# Same flow as VeraDroid-Experimental.sh on these kernels; on any other Kindle it stops and changes nothing.
# 整个脚本包在 { } 里：sh 先读完再执行。安装过程中这个文件会被删掉 / 改写，
# 不包起来的话 sh 读到半截会在最后报一条“syntax error”（安装其实已经成功）。
{
trap '' PIPE   # 书库启动器把输出管道给 fbink；fbink 缺失/崩溃时管道断开，不能让 SIGPIPE 杀掉脚本
PATH=/usr/bin:/bin:/usr/sbin:/sbin:$PATH; export PATH   # 系统自带的 curl/tar 优先：越狱工具或插件装的 curl 可能没有根证书（HTTPS 全部失败）
BASE=${VD_BASE:-https://veradroid.wenjin.jp}
export VD_EXPERIMENTAL=1   # 实验机型：bootstrap 自动识别 PW5/KT5/KT6，选对应的安装包
# 安装和更新是同一个脚本：已经装过时再点一次，就是更新到最新版（书、应用和账号保留）。
LOG=/mnt/us/veradroid/logs/install.log
mkdir -p /mnt/us/veradroid/logs 2>/dev/null
if : >>"$LOG" 2>/dev/null; then exec >>"$LOG" 2>&1; fi   # 写不了日志也继续
echo "==== $(date) online install: uid=$(id -u 2>/dev/null) fw=$(head -1 /etc/prettyversion.txt 2>/dev/null) exp=${VD_EXPERIMENTAL:-0}"
rm -f /tmp/vd-progress.on
EN=   # eips 后备时显示的英文（eips 没有中文字形）
screen() { # 多行文字，整屏显示。优先 fbink + Kindle 自带中文字体（eips 没有中文字形）；都不行就用 eips 写 $EN 里的英文（| 分行）
    eips -c >/dev/null 2>&1 || true
    ft=; for c in /usr/java/lib/fonts/STHeitiMedium.ttf /usr/java/lib/fonts/STSongMedium.ttf /usr/java/lib/fonts/MYingHeiSMedium.ttf; do [ -f "$c" ] && ft=$c && break; done
    txt=$(printf '%s\n' "$@")
    w=$(cut -d, -f1 /sys/class/graphics/fb0/virtual_size 2>/dev/null); px=$((${w:-0} / 40)); [ "$px" -ge 24 ] 2>/dev/null || px=24   # 一行约 40 个半角字
    # 每个候选都试：/mnt/base-us 是 noexec 的老机型上 veradroid/bin/fbink 有 x 位却执行不了（rl-pw4 实测：整屏几乎是空的），
    # 动态链接的 fbink 在老固件（armel）上也起不来：失败就接着试下一个，最后用 eips 写英文
    if [ -n "$ft" ]; then
        for fb in "$(command -v fbink 2>/dev/null)" /mnt/base-us/veradroid/bin/fbink /var/local/kmc/bin/fbink /mnt/us/libkh/bin/fbink /mnt/us/koreader/fbink; do
            [ -n "$fb" ] && [ -x "$fb" ] && "$fb" -e >/dev/null 2>&1 || continue
            if fe=$("$fb" -q -c -t regular="$ft",px=$px,top=40,left=30,right=30 "$txt" 2>&1 >/dev/null); then
                case "$fe" in
                    *Unidentified*|*SEND_UPDATE*|*rror*|*ailed*)
                        echo "screen: fbink cannot refresh here ($(printf '%s' "$fe" | head -2 | tr '\n' ' ')), eips"
                        eips -c >/dev/null 2>&1 || true ;;
                    *) return 0 ;;
                esac
            fi
        done
    fi
    r=1; printf '%s\n' "${EN:-$txt}" | tr '|!' '\n.' | while IFS= read -r l; do case "$l" in -*) l=" $l" ;; esac; eips 1 $r "$l" >/dev/null 2>&1 || true; r=$((r + 2)); done   # 行首的 - 会被 eips 当成参数（行号印到左上角），! 没有字形、后面的字也不画
}
# say / fail：整屏写（中文写不出来时 eips 写第二个参数里的英文）。安装器画了整屏进度画面
# （/tmp/vd-progress.on）时不再往上写：出错原因和代码已经在画面上
say() { echo "$1"; [ -f /tmp/vd-progress.on ] && return 0; if type screen >/dev/null 2>&1; then EN=${2:-VeraDroid}; screen "$1"; EN=; else eips 1 2 "${2:-VeraDroid}" >/dev/null 2>&1 || true; fi; }
fail() {
    echo "$1"
    if [ ! -f /tmp/vd-progress.on ]; then
        if type screen >/dev/null 2>&1; then
            EN="${2:-VeraDroid: install failed}|Log: veradroid/logs/install.log"
            screen "$1" "日志：veradroid/logs/install.log"
            EN=
        else
            eips 1 2 "${2:-VeraDroid: install failed}" >/dev/null 2>&1 || true
            eips 1 4 "Log: veradroid/logs/install.log" >/dev/null 2>&1 || true
        fi
    fi
    sleep 10; exit 1
}
[ "$(id -u 2>/dev/null)" = 0 ] || fail "VeraDroid：需要 root 权限，请确认越狱已生效" "VeraDroid: needs root (is the jailbreak active?)"
command -v curl >/dev/null 2>&1 || fail "VeraDroid：找不到 curl，无法联网安装；请改用离线整包" "VeraDroid: no curl; use the offline package"
# ---- 只在模拟器上验证过的机型（3.0 内核 PW2 / PW3 / Voyage，4.1 内核 PW4 / 入门款 2019 / Oasis 2 / Oasis 3）----
# 先在屏幕上把风险说清楚，要用户在 10 秒到 5 分钟之内再点一次本脚本才继续（Kindle 上没有键盘，这是最简单的“确认”）。
# 真机验证过的实验机型（PW5 / KT5 / KT6 / Scribe，4.9 / 5.x 内核）不经过这里，流程和以前一样。
EMU=
case "$(uname -r)" in 3.*) EMU="3.0 内核（PW2 / PW3 / Voyage 一代）"; EMU_EN="kernel 3.0 (PW2/PW3/Voyage)" ;; 4.1.*) EMU="4.1 内核（PW4 / 入门款 2019 / Oasis 2 / Oasis 3）"; EMU_EN="kernel 4.1 (PW4/KT4/Oasis 2/Oasis 3)" ;; esac
if [ -z "$EMU" ]; then
    EN="VeraDroid OLD-model installer|This Kindle is not an old model (kernel $(uname -r)).|Nothing was changed.|PW6: use the PW6 script from the website;|PW5 / Kindle 2022 / 2024: the Experimental one."
    screen "VeraDroid 老机型安装" "-------------------------------" "这台 Kindle 不是老机型（内核 $(uname -r)）。" \
        "什么都没有改动。" "PaperWhite 6 请用官网的 PW6 安装脚本；" "PW5、入门款 2022 / 2024 请用“实验机型”安装脚本。"
    echo "legacy scriptlet on a non-legacy kernel $(uname -r): stopped"
    sleep 15; exit 0
fi
if [ -n "$EMU" ]; then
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
        EN="VeraDroid: OLD Kindle confirmation (NOT FROZEN)|${note_en:+$note_en|}$EMU_EN, firmware ${fwv:-?}|Safe check before installing on legacy Kindle.|Kindle system partition is NOT modified.|Failed start returns to Kindle automatically.|Copy important books to a PC (USB) first!|Uninstall: Settings -> Device & Update -> Uninstall.|-----------------------------------------|TO INSTALL: tap this script AGAIN in|10 s .. 5 min. To cancel: do nothing."
        while [ $i -lt 4 ]; do   # 书库界面可能会盖住：40 秒里重画几次
            [ "$(cat "$CF" 2>/dev/null)" = "$me" ] || break
            screen "VeraDroid 老机型适配确认" ${note:+"$note"} "这台：$EMU，固件 ${fwv:-?}" "-------------------------------" \
                "【并非卡死】此为老机型安全确认画面！" \
                "不会改动 Kindle 系统分区，只在用户存储里放文件；" "若启动失败会自动回到原生 Kindle（最多约 15 分钟）。" \
                "建议先用 USB 把重要电子书备份到电脑。" "卸载：Android 设置→设备与更新→卸载 VeraDroid。" "-------------------------------" \
                "现在还没有开始安装。请在 10 秒～5 分钟内【再次点击本脚本】开始安装；" "不操作则自动取消。"
            [ "$(cat "$CF" 2>/dev/null)" = "$me" ] || break
            sleep 10
            [ "$(cat "$CF" 2>/dev/null)" = "$me" ] || break
            i=$((i + 1))
        done
        [ $i -lt 4 ] || echo "explanation closed, no second tap yet: nothing installed"
        exit 0
    fi
fi
# 只在模拟器上验证过的机型用老机型自己的安装器（static/bootstrap-legacy.sh，publish-legacy.sh 发布）：
# 和 PW6 / PW5 / KT5 / KT6 共用的 bootstrap.sh 分开，发布老机型时不动它们的安装器
BS_URL="$BASE/bootstrap.sh"; [ -n "$EMU" ] && BS_URL="$BASE/static/bootstrap-legacy.sh"
BS_ALT="https://dl.wenjin.jp/bootstrap.sh"; [ -n "$EMU" ] && BS_ALT="https://dl.wenjin.jp/static/bootstrap-legacy.sh"
BSF="/tmp/vd-bootstrap.$$.sh"
trap 'rm -f "$BSF"' EXIT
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
    rc=$?; vd_dl_why $rc
    fail "VeraDroid：下载安装器失败：$DW_ZH（curl $rc，试了 $VD_DL_TRIES 次，共 $VD_DL_SECS 秒）。请检查 Wi-Fi；国内网络可改用离线整包" "Installer download failed: $DW_EN|(curl $rc, $VD_DL_TRIES tries, $VD_DL_SECS s). Check Wi-Fi or use the offline package."
}
VD_INSTALLER="$0" sh "$BSF"
rc=$?
rm -f "$BSF"
echo "bootstrap rc=$rc"
# 安装器在进度画面出现之前就停下（空间不够等）时，原因只在日志里：写到屏幕上（同 VeraDroid-Offline.sh）
why=; whyen=; left=
if [ -f "$LOG" ]; then
    why=$(tail -n 60 "$LOG" 2>/dev/null | sed -n -e 's/^.*安装失败（代码 [0-9]*）：//p' -e 's/^.*安装失败：//p' | tail -1 | cut -c1-300)
    whyen=$(tail -n 20 "$LOG" 2>/dev/null | sed -n 's/^EN: //p' | tail -1 | cut -c1-120)
    left=$(tail -n 20 "$LOG" 2>/dev/null | grep '^已经建好的系统盘文件 veradroid-sys.img' | tail -1)
fi
[ "$rc" = 0 ] || fail "VeraDroid：安装失败（代码 $rc）${why:+：$why}${left:+
$left}" "VeraDroid: install failed (code $rc)${whyen:+|$whyen}${left:+|veradroid-sys.img stays, the next install reuses it.}"
# 安装器不认这个文件名、不会删它；整个脚本已经在 { } 里读完了，自己删掉是安全的（卸载也不会留下这个入口）
case "$0" in */VeraDroid-Legacy.sh) rm -f "$0"; [ -d "$0.sdr" ] && [ ! -L "$0.sdr" ] && rm -rf "$0.sdr" ;; esac
say "VeraDroid：完成，正在启动" "VeraDroid: done, starting"
exit 0
}
