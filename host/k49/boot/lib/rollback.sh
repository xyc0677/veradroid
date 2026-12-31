# 一键回到上一版（功能清单第 1 条）。
# 更新时安装器把上一版的程序目录和系统留在 $SYS/host.bak.<stamp>、rootfs.bak.<stamp>，新版正常开机满一天后才删（reclaim.sh）。
# 这一天里用户可以在 设置 › 系统更新 / KUAL 菜单里回到上一版：这里只记下请求，真正换回去在下一次启动、Android 停着的时候
# （veradroid.sh 的 vd_rollback_run，用的是新版的启动脚本），换完用旧版的脚本接着启动。书、应用数据（/data）不动。
# 系统盘是镜像的机型（KT5 / KT6 / PW5）安装时放不下两份系统，不留 rootfs.bak：这些机型没有“回到上一版”。
VD_RB_REQ=/mnt/base-us/veradroid/state/rollback.request

# 有成对备份（程序 + 系统）的最新一份的时间戳；没有就返回 1
vd_rollback_stamp() {
    for vrb_h in $(ls -dt "$SYS"/host.bak.* 2>/dev/null); do
        vrb_s=${vrb_h##*/host.bak.}
        case "$vrb_s" in ''|*[!0-9A-Za-z._-]*) continue ;; esac
        [ -d "$SYS/rootfs.bak.$vrb_s" ] && [ -s "$vrb_h/version" ] && { echo "$vrb_s"; return 0; }
    done
    return 1
}

# 告诉桌面能不能回退：ctl/rollback.avail（from= 现在的版本，to= 上一版）；不能就删掉
vd_rollback_publish() {
    vrb_s=$(vd_rollback_stamp) || { rm -f $X/ctl/rollback.avail 2>/dev/null; return 0; }
    vrb_to=$(head -c 40 "$SYS/host.bak.$vrb_s/version" 2>/dev/null | tr -cd '0-9A-Za-z._-')
    vrb_from=$(head -c 40 "$VD/version" 2>/dev/null | tr -cd '0-9A-Za-z._-')
    [ -n "$vrb_to" ] && [ "$vrb_to" != "$vrb_from" ] || { rm -f $X/ctl/rollback.avail 2>/dev/null; return 0; }
    printf 'from=%s\nto=%s\n' "$vrb_from" "$vrb_to" > $X/ctl/rollback.avail.tmp 2>/dev/null && chmod 644 $X/ctl/rollback.avail.tmp && mv -f $X/ctl/rollback.avail.tmp $X/ctl/rollback.avail
}

# 命令 rollback（要宿主密钥）：记下请求并重启 VeraDroid
vd_rollback_request() {
    vrb_s=$(vd_rollback_stamp) || { t "rollback: no previous version kept"; return 1; }
    # 只看安装器的锁：自动更新的后台进程平时（睡着时）也拿着 autoupdate.lock，真正装的时候安装器会拿 install.lock
    for vrb_l in /mnt/base-us/veradroid/state/install.lock; do
        [ -d "$vrb_l" ] || [ -f "$vrb_l" ] || continue
        vrb_p=$(cat "$vrb_l/pid" "$vrb_l" 2>/dev/null | tr -cd '0-9' | head -c 8)
        [ -n "$vrb_p" ] && kill -0 "$vrb_p" 2>/dev/null && { t "rollback: an install / update is running (pid $vrb_p), refused"; return 1; }
    done
    mkdir -p /mnt/base-us/veradroid/state 2>/dev/null
    echo "$vrb_s" > "$VD_RB_REQ" && sync
    t "rollback requested: back to $(cat "$SYS/host.bak.$vrb_s/version" 2>/dev/null) ($vrb_s), restarting"
    return 0
}

# 开机两次都卡住（bootwatch 的第二次放弃）时调：这一版装好以后一次都没开机成功（state/boot-ok 不比 $SYS/version 新）、
# 留着上一版、空间也够（空间不够换回去也没用），就自动记下回退请求，返回 0（调用方停掉 Android 后重新启动，veradroid.sh 换回上一版）。
# 只在“刚更新、从没成功过”时做：用过一阵又起不来多半不是版本的问题，回退反而丢掉修复，那种情况照旧只在屏幕上说明。
vd_rollback_auto() {
    [ "${KFB_AUTO_ROLLBACK:-1}" = 1 ] || return 1
    [ -f "$VD/state/boot-ok" ] && [ "$VD/state/boot-ok" -nt "$SYS/version" ] && return 1
    vra_free=$(df -k /mnt/base-us 2>/dev/null | awk 'NR > 1 { l = $0 } END { n = split(l, a, " "); if (n >= 3) print int(a[n - 2] / 1024) }')
    case "$vra_free" in ''|*[!0-9]*) ;; *) [ "$vra_free" -lt 200 ] && { t "auto rollback: only ${vra_free} MB free, not rolling back"; return 1; } ;; esac
    vd_rollback_request || return 1
    : > /mnt/base-us/veradroid/state/rollback.auto 2>/dev/null
    t "auto rollback: this version never booted (two stalls in a row), going back to the previous version"
    return 0
}

# veradroid.sh 里、Android 还没起来时调：有请求就换回去。成功返回 0（调用方用旧版的脚本重新启动）
vd_rollback_run() {
    [ -f "$VD_RB_REQ" ] || return 1
    vrb_s=$(head -c 64 "$VD_RB_REQ" 2>/dev/null | tr -cd '0-9A-Za-z._-'); rm -f "$VD_RB_REQ"; sync
    vrb_log=/mnt/base-us/veradroid/logs/install-detail.log
    if [ -z "$vrb_s" ] || [ ! -d "$SYS/host.bak.$vrb_s" ] || [ ! -d "$SYS/rootfs.bak.$vrb_s" ]; then
        t "rollback: previous version $vrb_s is gone, nothing done"; return 1
    fi
    if grep -q " $SYS/rootfs" /proc/mounts; then t "rollback: the system is still mounted, nothing done"; return 1; fi
    vrb_from=$(cat "$VD/version" 2>/dev/null); vrb_to=$(cat "$SYS/host.bak.$vrb_s/version" 2>/dev/null)
    vrb_au=$(cat "$VD/autoupdate" 2>/dev/null)
    t "rollback: $vrb_from -> $vrb_to ($vrb_s)"
    # splash 的第二个参数是字号（像素），不是秒数：以前这里写 5，“正在回到上一版”的字只有 5 像素，屏幕看着是全白（走查 12-24）
    if [ -f /mnt/base-us/veradroid/state/rollback.auto ]; then
        rm -f /mnt/base-us/veradroid/state/rollback.auto
        echo "[$(date '+%F %T')] auto rollback: $vrb_from did not boot twice in a row" >> /mnt/base-us/veradroid/logs/install-detail.log 2>/dev/null
        type splash >/dev/null 2>&1 && splash "$(vp_pick "新版 $vrb_from 两次都没能开机，正在自动回到上一版 $vrb_to …" "Version $vrb_from failed to start twice. Going back to $vrb_to …" "$vrb_from が 2 回続けて起動できなかったため、前のバージョン $vrb_to に戻しています…")" 36
    else
    type splash >/dev/null 2>&1 && splash "$(vp_pick "正在回到上一版 $vrb_to …" "Going back to version $vrb_to …" "前のバージョン $vrb_to に戻しています…")" 36
    fi
    # 程序目录：新版挪成 host.failed（reclaim 会清），上一版挪回来；中途失败就把新版放回去
    if ! vd_prog_move "$VD" "$SYS/host.failed.$vrb_s"; then
        vd_prog_move "$SYS/host.failed.$vrb_s" "$VD"; t "rollback: moving the current version aside failed, nothing changed"; return 1
    fi
    if ! vd_prog_move "$SYS/host.bak.$vrb_s" "$VD"; then
        vd_prog_rm "$VD"; vd_prog_move "$SYS/host.failed.$vrb_s" "$VD"; t "rollback: restoring the previous programs failed, kept the current version"; return 1
    fi
    vd_data_rescue "$SYS/host.bak.$vrb_s"; rm -rf "$SYS/host.bak.$vrb_s"
    { [ ! -e "$SYS/rootfs" ] || mv "$SYS/rootfs" "$SYS/rootfs.failed.$vrb_s"; } && mv "$SYS/rootfs.bak.$vrb_s" "$SYS/rootfs" || {
        t "rollback: swapping the system failed"; [ -d "$SYS/rootfs" ] || mv "$SYS/rootfs.failed.$vrb_s" "$SYS/rootfs" 2>/dev/null; }
    cp "$VD/version" "$SYS/version" 2>/dev/null
    rm -rf "$SYS/data/dalvik-cache" 2>/dev/null     # 框架换了：编译缓存作废（下次开机重编，会慢几分钟）
    # 回去以后别马上又被自动更新装回刚退掉的版本：自动安装改成只提醒（关闭的保持关闭）
    case "$vrb_au" in 0|notify) echo "$vrb_au" > "$VD/autoupdate" ;; *) echo notify > "$VD/autoupdate" ;; esac
    rm -f "$VD/update.available" "$VD/update.wait" 2>/dev/null
    echo "$vrb_from" > /mnt/base-us/veradroid/state/rolled-back-from 2>/dev/null
    mkdir -p "${vrb_log%/*}" 2>/dev/null
    echo "[$(date '+%F %T')] rollback: $vrb_from -> $vrb_to ($vrb_s), auto update set to notify" >> "$vrb_log" 2>/dev/null
    sync
    return 0
}
