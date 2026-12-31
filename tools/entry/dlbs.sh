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
