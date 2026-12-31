#!/bin/sh
# Name: VeraDroid 安装（在线，实验机型）
# Author: ajie / wenjin.jp
# Icon: data:image/png;base64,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
# After Vera jailbreak: put this file in the Kindle documents folder and tap it once.
# EXPERIMENTAL models (PW5 / KT5 / KT6 ...): only verified in eink-emulator. Installs or updates.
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
# ---- 屏幕上的说明 ----
# eips 只有 ASCII 字形（中文它画不出来）：以前 say / fail 用 eips 写中文，出错时屏幕上什么都没有（Scribe 用户：“网络不行”“闪退”）。
# 现在 fbink + Kindle 自带的中文字体能刷出来就写中文，刷不出来（没有能用的 fbink、Scribe 上旧 FBInk 不认识机型）就用 eips 写英文。
# screen 中文行… [-- 英文行…]：整屏显示
screen() {
    zh=; en=; sec=zh
    for l in "$@"; do
        if [ "$l" = -- ]; then sec=en; continue; fi
        if [ $sec = zh ]; then zh="$zh$l
"; else en="$en$l
"; fi
    done
    eips -c >/dev/null 2>&1 || true
    fb=; for c in "$(command -v fbink 2>/dev/null)" /var/local/kmc/bin/fbink /mnt/us/libkh/bin/fbink /mnt/us/koreader/fbink /mnt/base-us/veradroid/bin/fbink; do
        [ -n "$c" ] && [ -x "$c" ] && "$c" -e >/dev/null 2>&1 && fb=$c && break   # 每个候选真的跑一次（KT6 上越狱自带的那个会段错误）
    done
    ft=; for c in /usr/java/lib/fonts/STHeitiMedium.ttf /usr/java/lib/fonts/STSongMedium.ttf /usr/java/lib/fonts/MYingHeiSMedium.ttf; do [ -f "$c" ] && ft=$c && break; done
    if [ -n "$fb" ] && [ -n "$ft" ]; then
        sw=$("$fb" -e 2>/dev/null | tr ';' '\n' | sed -n 's/^viewWidth=//p' | head -1)
        case "$sw" in ''|*[!0-9]*) sw=1272 ;; esac
        px=$((26 * sw / 1272)); [ $px -ge 20 ] || px=20   # 字号随屏宽（Scribe 1860 宽）
        # FBInk 不认识这台机器（Scribe 上越狱带的旧 FBInk、模拟器）时它用 i.MX 的刷新命令，驱动拒绝（"MXCFB_SEND_UPDATE: ..."），
        # 返回值却是 0，屏幕上什么都没有（scr-ks 模拟器实测）：看它的报错，有就当画不出来，改用 eips
        if fe=$("$fb" -q -c -t regular="$ft",px=$px,top=$((40 * sw / 1272)),left=30,right=30 "$zh" 2>&1 >/dev/null); then
            case "$fe" in
                *Unidentified*|*SEND_UPDATE*|*rror*|*ailed*)
                    echo "screen: fbink cannot refresh here ($(printf '%s' "$fe" | head -2 | tr '\n' ' ')), eips"
                    eips -c >/dev/null 2>&1 || true ;;   # fbink 写进了帧缓冲但没刷出来：先清掉，免得 eips 刷新时带出半截中文
                *) return 0 ;;
            esac
        fi
    fi
    [ -n "$en" ] || en=$(printf '%s' "$zh" | tr -cd '\n -~')
    r=2; printf '%s' "$en" | tr '!' '.' | while IFS= read -r l; do case "$l" in -*) l=" $l" ;; esac; eips 1 $r "$l" >/dev/null 2>&1 || true; r=$((r + 2)); done   # 行首的 - 会被 eips 当成参数（行号印到左上角），! 没有字形、后面的字也不画
}
# say 中文 [英文]：一行进度（只写日志 + eips 英文；整屏进度画面出来以后就不写了）
# 新固件（5.15 内核：PW6 / Colorsoft / 入门款 2026，pw6-5202 / pw6-517104 / cs-5192 / kt7 模拟器实测）的 eips 只是转接 eips_v2 的外壳，
# 转接时不加引号：行尾的空格丢掉、中间连续的空格压成一个，所以“补空格盖掉上一行更长的尾巴”在这些机器上没用
# （“(last: curl 28)8)”、“VERADROID SETUPoading the installer...”）。有 eips_v2 就直接调它（带引号的整串，空格照画；18x24 的格子和外壳
# 换算的一样：第 3 行 = -x 18 -y 72），调不成或没有就照旧用 eips。vd_eline 行 文字 [补到多少列，默认 46]
vd_eline() { if command -v eips_v2 >/dev/null 2>&1 && eips_v2 text -x 18 -y $(($1 * 24)) "$(printf "%-${3:-46}s" "$2")" >/dev/null 2>&1; then :; elif command -v eips >/dev/null 2>&1; then eips 1 "$1" "$(printf "%-${3:-46}s" "$2")" >/dev/null 2>&1 || true; fi; return 0; }
say() { echo "$1"; [ -f /tmp/vd-progress.on ] || [ -z "${2:-}" ] || vd_eline 2 "$2" 64; }
# fail 中文原因 [英文原因]：整屏说明，书库界面会盖住，30 秒里重画几次
fail() {
    echo "$1"
    if [ ! -f /tmp/vd-progress.on ]; then
        i=0; while [ $i -lt 3 ]; do
            screen "VeraDroid：没有安装" "" "$1" "" "日志：veradroid/logs/install.log" -- "VeraDroid: NOT installed" "" "${2:-Error, see veradroid/logs/install.log}"
            sleep 10; i=$((i + 1))
        done
    fi
    exit 1
}
# 这台机器的离线整包（按内核，和 bootstrap.sh / VeraDroid-Offline.sh 的规则一样）
case "$(uname -r)" in 3.*|4.1.*) OZ=VeraDroid-Offline-Legacy.zip ;; 4.*) OZ=VeraDroid-Offline-Experimental.zip ;; *) OZ=VeraDroid-Offline.zip ;; esac
# 下载安装器失败：再探一次服务器，说清楚卡在哪一步（Wi-Fi / 域名解析 / 连接 / TLS / 太慢），国内网络建议用离线整包。
# 只连我们自己的服务器，不找第三方。设 NZ（中文原因）NE（英文原因）
net_why() { # 第一次下载时 curl 的退出码
    r1=$1
    host=${BASE#*://}; host=${host%%/*}; host=${host%%:*}
    sug="国内网络常见：可以换个网络，或改用离线整包 $OZ（官网下载，电脑拷进 documents）"
    rt=$(awk '$2 == "00000000" && $1 != "lo" {print $1; exit}' /proc/net/route 2>/dev/null)
    if [ -z "$rt" ]; then NZ="没连上 Wi-Fi：请在 Kindle 的设置里连上 Wi-Fi，再点一次"; NE="No Wi-Fi. Connect Wi-Fi in Kindle settings, tap again."; return; fi
    w=$(curl -sS -o /dev/null -I --connect-timeout 10 --max-time 20 -w '%{time_namelookup} %{time_connect} %{time_appconnect} %{http_code}' "$BASE/" 2>/dev/null) && r2=0 || r2=$?
    set -- $w; tc=${2:-0}; ta=${3:-0}
    echo "net_why: first curl rc=$r1 probe rc=$r2 times=$w route=$rt"
    yr=$(date +%Y 2>/dev/null)
    case "$r2" in
        6) NZ="域名解析失败（DNS）：Wi-Fi 连上了，但解析不了 $host。$sug"; NE="DNS failed for $host. Use $OZ (offline)." ;;
        7) NZ="连不上服务器（连接被拒绝 / 被拦截）。$sug"; NE="Cannot connect to $host (refused/blocked). Use $OZ." ;;
        35|51|53|54|58|59|60|64|66|77|80|83|90|91)
            if [ "${yr:-2026}" -lt 2025 ] 2>/dev/null; then NZ="安全连接（TLS）失败：Kindle 的时间不对（现在显示 $(date '+%Y-%m-%d')）。请在 Kindle 设置里改对日期时间再点一次"; NE="TLS failed: Kindle clock is wrong ($(date +%F)). Fix date/time, tap again."
            else NZ="安全连接（TLS）失败（curl $r2）：网络在拦截 / 篡改 HTTPS。$sug"; NE="TLS/HTTPS failed (curl $r2). Use $OZ (offline)."; fi ;;
        28) if [ "$(awk -v t="$tc" 'BEGIN{print (t > 0)}')" = 1 ] && [ "$(awk -v t="$ta" 'BEGIN{print (t == 0)}')" = 1 ]; then
                NZ="连上了服务器，但安全连接（TLS）握手卡住（常见于 HTTPS 被干扰）。$sug"; NE="TLS handshake stalled (HTTPS blocked?). Use $OZ."
            else NZ="服务器 10 秒连不上（超时：被拦截或网络太差）。$sug"; NE="Connect to $host timed out. Use $OZ (offline)."; fi ;;
        0) NZ="网络太慢或中断了（服务器能连上，但下载没完成，curl $r1）。再点一次重试；$sug"; NE="Network too slow / dropped (curl $r1). Tap again, or use $OZ." ;;
        *) NZ="连不上服务器（curl $r2）。$sug"; NE="Cannot reach $host (curl $r2). Use $OZ (offline)." ;;
    esac
}
[ "$(id -u 2>/dev/null)" = 0 ] || fail "VeraDroid：需要 root 权限，请确认越狱已生效" "Needs root. Is the jailbreak active?"
command -v curl >/dev/null 2>&1 || fail "VeraDroid：找不到 curl，无法联网安装；请改用离线整包 $OZ" "No curl on this Kindle. Use $OZ (offline)."
# ---- 只在模拟器上验证过的机型（3.0 内核 PW2 / PW3 / Voyage，4.1 内核 PW4 / 入门款 2019 / Oasis 2 / Oasis 3）----
# 先在屏幕上把风险说清楚，要用户在 10 秒到 5 分钟之内再点一次本脚本才继续（Kindle 上没有键盘，这是最简单的“确认”）。
# 真机验证过的实验机型（PW5 / KT5 / KT6 / Scribe，4.9 / 5.x 内核）不经过这里，流程和以前一样。
EMU=
case "$(uname -r)" in 3.*) EMU="3.0 内核（PW2 / PW3 / Voyage 一代）"; EMU_EN="kernel 3.0 (PW2/PW3/Voyage)" ;; 4.1.*) EMU="4.1 内核（PW4 / 入门款 2019 / Oasis 2 / Oasis 3）"; EMU_EN="kernel 4.1 (PW4/KT4/Oasis 2/Oasis 3)" ;; esac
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
        [ -f /tmp/vd-progress.on ] || screen "VeraDroid 安装：正在安装中" "" "" "" "已经在安装了，这次点击不算，不用再点。" "装完会自动启动 VeraDroid。" \
            -- "VeraDroid install: RUNNING" "Already installing: this tap was ignored." "Do not tap again. VeraDroid starts by itself when done."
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
        while [ $i -lt 4 ]; do   # 书库界面可能会盖住：40 秒里重画几次
            [ "$(cat "$CF" 2>/dev/null)" = "$me" ] || break
            screen "VeraDroid 实验机型 · 测试版" ${note:+"$note"} "这台：$EMU，固件 ${fwv:-?}" "-------------------------------" \
                "【并非卡死】这是老机型的安装确认画面。" "同类机型已有真机在用，但不是每个固件都验证过；" "启动失败会自动回到 Kindle（最多约 15 分钟）。" \
                "不会改动 Kindle 系统分区，只在用户存储里放文件。" "安装前会记下书库清单并备份小文件。" \
                "请先用 USB 把重要的书拷到电脑！" "卸载：Android 设置→设备与更新→卸载 VeraDroid。" "-------------------------------" \
                "现在还没有开始安装。" "确认安装：10 秒后、5 分钟内再点一次本脚本。" "不想装：什么都不用做。" \
                -- "VeraDroid: OLD Kindle model, TEST build" ${note_en:+"$note_en"} "$EMU_EN, firmware ${fwv:-?}" "Works on real devices of this family, but" \
                "not every firmware is tested. A failed start" "returns to the Kindle by itself (~15 min)." "The Kindle system partition is not changed." \
                "Copy important books to a PC (USB) first!" "-----------------------------------------" \
                "NOT installed yet. To INSTALL: tap this" "script again in 10 s .. 5 min. To cancel: do nothing."
            [ "$(cat "$CF" 2>/dev/null)" = "$me" ] || break
            sleep 10
            [ "$(cat "$CF" 2>/dev/null)" = "$me" ] || break
            i=$((i + 1))
        done
        [ $i -lt 4 ] || echo "explanation closed, no second tap yet: nothing installed"
        exit 0
    fi
fi
# 老机型（3.0 / 4.1 内核）的安装器全新安装时不画整屏进度：这里的 say 不清屏，上面“还没有开始安装，请再点一次”的确认说明
# 会一直留到装完（和 VeraDroid-Offline.sh 同一个问题）。换成整屏的“已经开始”，第 3 行留给安装器的进度。
if [ -n "$EMU" ] && [ ! -f /tmp/vd-progress.on ]; then
    screen "VeraDroid 安装：已经开始" "" "" "" "正在下载安装器并安装，不用再点。" "要几分钟到十几分钟，装完会自动启动 VeraDroid。" "上面那一行英文是当前进度。" \
        -- "VeraDroid install: RUNNING" "Do not tap again. The line above is the progress." "Takes several minutes, then VeraDroid starts by itself."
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
# 老机型已经画了整屏的“已经开始”：等待提示写在留给进度的第 3 行（英文，eips）；其它机型照旧用 say
vd_dl_note() {
    if [ -n "$EMU" ] && [ ! -f /tmp/vd-progress.on ]; then echo "$1"; vd_eline 3 "$2" 64
    else
        # say 只在第 2 行写一句、不清屏：上一次失败的说明还留在下面时（用户失败后马上再点），先清掉再写
        [ -f /tmp/vd-progress.on ] || [ -n "${dl_cls:-}" ] || { eips -c >/dev/null 2>&1 || true; dl_cls=1; }
        say "$1" "$2"
    fi
}
vd_dl_bs "$BS_URL" "$BS_ALT" "$BSF" || {
    rc=$?; vd_dl_why $rc; dl_sum="试了 $VD_DL_TRIES 次，共 $VD_DL_SECS 秒"; dl_sume="$VD_DL_TRIES tries, $VD_DL_SECS s"
    [ $rc = 97 ] && fail "VeraDroid：下载安装器失败：$DW_ZH（$dl_sum）。换个网络再试，或改用离线整包 $OZ" "Download failed: $DW_EN
($dl_sume). Use $OZ (offline)."
    vd_dl_note "VeraDroid：下载安装器失败：$DW_ZH（curl $rc，$dl_sum），正在检查网络…" "Download failed: curl $rc, $dl_sume. Checking network..."
    net_why $rc
    # 英文一行太长会超出屏宽（kt6-5202 实测 “… timed out. Use VeraDroid-Offline-Ex” 被截掉）：在 “Use …” 前面换行
    case "$NE" in *". Use "*) NE="${NE%%. Use *}.
Use ${NE#*. Use }" ;; esac
    fail "VeraDroid：$NZ（下载：curl $rc，$dl_sum）" "$NE
(download: curl $rc, $dl_sume)"
}
# 重试过：屏幕上还留着那行长的“第 N 次…”，安装器开头只重写前 46 列，盖不全：换成一句短的
[ "${VD_DL_TRIES:-1}" -gt 1 ] && vd_dl_note "VeraDroid：安装器已下载（第 $VD_DL_TRIES 次成功），正在启动…" "VeraDroid: installer downloaded, starting..."
VD_INSTALLER="$0" sh "$BSF"
rc=$?
rm -f "$BSF"
echo "bootstrap rc=$rc"
# 安装器在进度画面出现之前就停下（机型 / 分辨率 / 固件检查）时，原因只在日志里：把它的最后一句话也写到屏幕上
# 屏幕上写“为什么没装上”：优先取安装器 die() 写进日志的原因行（“安装失败（代码 N）：原因”）。以前只取日志最后一行有内容的话，
# 而 die() 的最后一行是给人看的提示（老机型离线包装不上时一律是“请检查 Wi-Fi / 空间”，真正的原因——内核没有对应的 binder 模块——
# 被它盖住，用户以为是网络或空间的问题，PW4 5.18.1 反馈）。找不到原因行才退回最后一行。
why=; whyen=
if [ -f "$LOG" ]; then
    why=$(tail -n 60 "$LOG" 2>/dev/null | sed -n -e 's/^.*安装失败（代码 [0-9]*）：//p' -e 's/^.*安装失败：//p' | tail -1 | cut -c1-300)
    [ -n "$why" ] || why=$(tail -n 20 "$LOG" 2>/dev/null | grep -v -e '^bootstrap rc=' -e '^EN: ' -e '^[[:space:]]*$' | tail -1 | cut -c1-120)
fi
[ -f "$LOG" ] && whyen=$(tail -n 20 "$LOG" 2>/dev/null | sed -n 's/^EN: //p' | tail -1 | cut -c1-120)   # 安装器给 eips 留的英文原因
[ "$rc" = 0 ] || fail "VeraDroid：安装失败（代码 $rc）${why:+：$why}" "${whyen:-Install failed (code $rc). See veradroid/logs/install.log}"
say "VeraDroid：完成，正在启动" "VeraDroid: done, starting"
exit 0
}
