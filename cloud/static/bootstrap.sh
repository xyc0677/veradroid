#!/bin/sh
# VeraDroid PW6 one-click bootstrap for an already jailbroken Kindle with SSH.
#   curl -fsSL https://veradroid.wenjin.jp/bootstrap.sh | sh
PATH=/usr/bin:/bin:/usr/sbin:/sbin:$PATH; export PATH   # 系统自带的 curl/tar 优先：越狱工具或插件装的 curl 可能没有根证书（HTTPS 全部失败）
set -eu
BASE="${VD_BASE:-https://veradroid.wenjin.jp}"
MIRROR="${VD_MIRROR:-}"
# Optional network overrides for restricted networks:
#   /mnt/base-us/veradroid/network.conf
#   VD_PROXY=socks5h://192.0.2.2:1080
#   VD_IP=203.0.113.10
#   VD_DNS=223.5.5.5
load_network_conf() {
    [ -f "$1" ] || return 0
    while IFS='=' read -r _k _v || [ -n "$_k" ]; do
        _k=$(printf '%s' "$_k" | tr -d '\r')
        _v=$(printf '%s' "$_v" | tr -d '\r')
        while :; do case "$_k" in ' '*|'	'*) _k=${_k#?} ;; *) break ;; esac; done
        case "$_k" in ''|'#'*) continue ;; esac
        _k=${_k#export }
        while :; do case "$_k" in ' '*|'	'*) _k=${_k#?} ;; *) break ;; esac; done
        while :; do case "$_k" in *' '|*'	') _k=${_k%?} ;; *) break ;; esac; done
        case "$_k" in VD_PROXY|VD_IP|VD_DNS|VD_DIRECT|VD_MIRROR|VD_SEGS|VD_PARTS|VD_BASE|BASE) ;; *) continue ;; esac
        while :; do case "$_v" in ' '*|'	'*) _v=${_v#?} ;; *) break ;; esac; done
        while :; do case "$_v" in *' '|*'	') _v=${_v%?} ;; *) break ;; esac; done
        case "$_v" in \"*\") _v=${_v#\"}; _v=${_v%\"} ;; \'*\') _v=${_v#\'}; _v=${_v%\'} ;; esac
        case "$_v" in *[\;\|\&\$\`\(\)\<\>\\\"\'\ \	]*) continue ;; esac
        case "$_k" in
            VD_PROXY)     VD_PROXY=$_v ;;
            VD_IP)        VD_IP=$_v ;;
            VD_DNS)       VD_DNS=$_v ;;
            VD_DIRECT)    VD_DIRECT=$_v ;;
            VD_MIRROR)    VD_MIRROR=$_v; MIRROR=$_v ;;
            VD_SEGS)      case "$_v" in [1-6]) VD_SEGS=$_v ;; esac ;;
            VD_PARTS)     case "$_v" in 0|1) VD_PARTS=$_v ;; esac ;;
            VD_BASE|BASE) case "$_v" in http://*|https://*) BASE=$_v ;; esac ;;
        esac
    done < "$1"
}
load_network_conf /mnt/base-us/veradroid/network.conf
CURL_OPTS="-4 --http1.1"
[ -n "${VD_PROXY:-}" ] && CURL_OPTS="$CURL_OPTS -x $VD_PROXY"
[ -n "${VD_IP:-}" ] && CURL_OPTS="$CURL_OPTS --resolve veradroid.wenjin.jp:443:$VD_IP --resolve veradroid.wenjin.jp:80:$VD_IP"
[ -n "${VD_DNS:-}" ] && CURL_OPTS="$CURL_OPTS --dns-servers $VD_DNS"
curl_do() { curl $CURL_OPTS "$@"; }
# --retry-all-errors 是 curl 7.71 才有的：老固件（Voyage 5.13.6 自带 curl 7.61）遇到不认识的选项直接退出，
# 安装包一个字节都不下载就报“下载失败”（kv-5136 模拟器实测）。不支持时只用 --retry（只重试临时性错误，断点续传照旧）。
RETRY_ALL=; curl --help all 2>/dev/null | grep -q -- --retry-all-errors && RETRY_ALL=--retry-all-errors
SYS=/mnt/base-us/system/veradroid
VD=/mnt/base-us/veradroid
STABLE=$SYS/device-id
MODEL_FILE=$SYS/model
VERSION_FILE=$SYS/version
FULL_LOG=$SYS/fullupdate.log
W=/dev/shm/veradroid
SYSTEM_IMG=/mnt/base-us/veradroid-sys.img
# BEGIN vd_root_tidy
# 2026-11-18 起 VeraDroid 自己的日志、标记和备份都放在程序目录 veradroid/ 下面三个文件夹里，不再散在根目录：
#   veradroid/logs    install.log、install-detail.log、uninstall.log、autoupdate.log、fsck.log、localupdate.log、boot.log、resize.log
#   veradroid/state   install.lock、install.incomplete、install.<pid>（安装器临时目录）、autoupdate.lock、update.stage、
#                     docs-manifest、confirm、launchers-restored、resize.*
#   veradroid/backup  user-backup-<时间>.tgz（安装前备份）、cc.db.<时间>、documents-backup*.tgz、media-keep/（卸载时留下的书）
# 这三个文件夹不是程序：安装器把程序目录挪成 host.bak、回退时挪回来、卸载删程序，都不带上它们（vd_prog_move / vd_is_data）。
# 留在根目录的只有系统盘镜像 veradroid-sys.img 和老机型的交换文件 veradroid-swap：以前的安装器（用户手里的旧离线包）
# 会把整个 veradroid/ 挪进系统盘镜像里，镜像和交换文件要是在 veradroid/ 里就是把镜像往它自己里面拷。
# 读的地方都先看新位置、再看根目录（老版本的安装器 / 自动更新 / 离线更新还会往根目录写），vd_root_tidy 再把根目录的搬进来。
VD_TOP=${VD_TOP:-/mnt/base-us}
VD_LOGS=$VD_TOP/veradroid/logs
VD_STATE=$VD_TOP/veradroid/state
VD_BACKUP=$VD_TOP/veradroid/backup
vd_is_data() { case "$1" in logs|state|backup) return 0 ;; esac; return 1; }
# vd_prog_move 源 目标：把源目录里除 logs / state / backup 以外的东西逐个挪进目标（需要时才建目标）
vd_prog_move() {
    [ -d "$1" ] || return 0
    for vpm_e in "$1"/* "$1"/.[!.]* "$1"/..?*; do
        [ -e "$vpm_e" ] || [ -L "$vpm_e" ] || continue
        vd_is_data "${vpm_e##*/}" && continue
        mkdir -p "$2" && mv "$vpm_e" "$2/" || return 1
    done
    return 0
}
# vd_prog_rm 目录：删掉程序（logs / state / backup 留着）
vd_prog_rm() {
    [ -d "$1" ] || return 0
    for vpr_e in "$1"/* "$1"/.[!.]* "$1"/..?*; do
        [ -e "$vpr_e" ] || [ -L "$vpr_e" ] || continue
        vd_is_data "${vpr_e##*/}" && continue
        rm -rf "$vpr_e" || true
    done
    return 0
}
# vd_data_rescue 目录：旧安装器把整个程序目录（连同 logs / backup）挪成了 host.bak / host.failed，删它之前把这两个搬回来（同名的不覆盖）
vd_data_rescue() {
    for vdr_s in logs backup; do
        [ -d "$1/$vdr_s" ] || continue
        mkdir -p "$VD_TOP/veradroid/$vdr_s" 2>/dev/null || continue
        for vdr_e in "$1/$vdr_s"/* "$1/$vdr_s"/.[!.]*; do
            [ -e "$vdr_e" ] || continue
            [ -e "$VD_TOP/veradroid/$vdr_s/${vdr_e##*/}" ] || mv "$vdr_e" "$VD_TOP/veradroid/$vdr_s/" 2>/dev/null || true
        done
    done
    return 0
}
vd_pid_live() { [ -n "$1" ] && kill -0 "$1" 2>/dev/null; }
# vd_old_installer：老版本的安装器正在跑（根目录的安装锁，持有者还活着）
vd_old_installer() { vd_pid_live "$(cat "$VD_TOP/veradroid-install.lock/pid" 2>/dev/null)"; }
# vd_root_tidy：把根目录里以前的文件搬进 veradroid/。安装器每次运行、veradroid.sh 每次启动都跑，重复跑没有副作用。
# 只认我们自己按固定名字建的文件；用户改过名的（带 KEEP 的备份等）、别的文件夹（vd18-keep/ 等）一律不动。
# 老版本的进程还在用的不动：老安装器在跑时整个跳过；老自动更新拿着锁时不动它的锁和下载的安装器；老的离线更新在跑时不动暂存目录。
vd_root_tidy() {
    vrt=$VD_TOP
    [ -d "$vrt" ] || return 0
    vd_old_installer && return 0
    mkdir -p "$VD_LOGS" "$VD_STATE" "$VD_BACKUP" 2>/dev/null || return 0
    # 日志：logs/ 里已经有同名的就先并进 .old（最多留 1 MB），再把根目录的改名过来（还开着它的老进程接着写进同一个文件）
    for vrt_n in install install-detail fsck uninstall boot localupdate autoupdate resize; do
        vrt_f=$vrt/veradroid-$vrt_n.log; [ -f "$vrt_f" ] || continue
        vrt_d=$VD_LOGS/$vrt_n.log
        if [ -f "$vrt_d" ]; then
            { cat "$vrt_d.old" 2>/dev/null; cat "$vrt_d"; } | tail -c 1048576 > "$vrt_d.old.tmp" 2>/dev/null && mv -f "$vrt_d.old.tmp" "$vrt_d.old" && rm -f "$vrt_d" || true
        fi
        mv -f "$vrt_f" "$vrt_d" 2>/dev/null || true
    done
    # 标记：两边都有时留较新的那份
    for vrt_n in install.incomplete docs-manifest docs-manifest.checked launchers-restored confirm resize.state resize.pending resize.notify resize.last; do
        vrt_f=$vrt/veradroid-$vrt_n; [ -f "$vrt_f" ] || continue
        if [ -e "$VD_STATE/$vrt_n" ] && [ "$(ls -t "$vrt_f" "$VD_STATE/$vrt_n" 2>/dev/null | head -1)" != "$vrt_f" ]; then rm -f "$vrt_f"
        else mv -f "$vrt_f" "$VD_STATE/$vrt_n" 2>/dev/null || true; fi
    done
    # 锁和临时文件：持有者已经不在的删掉（安装锁的持有者上面已经确认不在了）
    rm -f "$vrt/veradroid-install.lock/pid" "$vrt/veradroid-install.lock/boot" "$vrt/veradroid-install.lock/phase" 2>/dev/null || true
    rmdir "$vrt/veradroid-install.lock" 2>/dev/null || true
    # 老版本的自动更新（更新前起的，锁在根目录）在睡觉：没有安装在进行时（两个安装锁都没人拿）把它停掉，
    # 新版的 veradroid.sh 接着起新的（否则它一直占着根目录的锁，新的那个起不来，直到 Kindle 重启）。
    # 安装器里跑到这里时自己拿着新的安装锁，不会停它的父进程。
    # set -eu 下（安装器）赋值的退出码就是 $(...) 的：锁不在时 cat 失败会让整个安装器静默退出，所以每个 $(...) 和 rm 都要 || true
    vrt_p=$(cat "$vrt/veradroid-autoupdate.lock/pid" 2>/dev/null || true)
    if vd_pid_live "$vrt_p" && ! vd_pid_live "$(cat "$VD_STATE/install.lock/pid" 2>/dev/null)"; then
        case "$( { tr '\000' ' ' < /proc/$vrt_p/cmdline; } 2>/dev/null || true)" in "sh "*"/auto-update.sh"*) kill -9 "$vrt_p" 2>/dev/null && sleep 1 ;; esac
    fi
    if ! vd_pid_live "$(cat "$vrt/veradroid-autoupdate.lock/pid" 2>/dev/null)"; then
        rm -rf "$vrt/veradroid-autoupdate.lock" "$vrt/veradroid-autoupdate-bootstrap.sh" "$vrt/veradroid-autoupdate-bootstrap.sh.part" 2>/dev/null || true
    fi
    for vrt_f in "$vrt"/veradroid-install.[0-9]*; do
        [ -d "$vrt_f" ] || continue
        case "${vrt_f##*.}" in *[!0-9]*) continue ;; esac
        vd_pid_live "${vrt_f##*.}" && [ -n "$(find "$vrt_f" -mmin -2 2>/dev/null | head -1)" ] && continue   # 不拿锁的老安装器还在往里写
        rm -rf "$vrt_f" 2>/dev/null || true
    done
    rm -f "$vrt/veradroid-user-backup.partial" 2>/dev/null || true
    if [ -d "$vrt/veradroid-update.stage" ] && [ ! -e "$VD_STATE/update.stage" ] && ! vd_pid_live "$(cat /dev/shm/veradroid/localupdate.lock/pid 2>/dev/null)"; then
        mv "$vrt/veradroid-update.stage" "$VD_STATE/update.stage" 2>/dev/null || true
    fi
    # 备份：只搬安装器按时间起名的那几种；同名的已经在 backup/ 里就不动
    for vrt_f in "$vrt"/veradroid-user-backup-*.tgz "$vrt"/veradroid-documents-backup.tgz "$vrt"/veradroid-documents-backup.restored-*.tgz "$vrt"/veradroid-cc.db.*; do
        [ -f "$vrt_f" ] || continue
        vrt_n=${vrt_f##*/}; vrt_n=${vrt_n#veradroid-}
        case "$vrt_n" in
            user-backup-[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]-[0-9][0-9][0-9][0-9][0-9][0-9].tgz) ;;
            documents-backup.tgz|documents-backup.restored-[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]-[0-9][0-9][0-9][0-9][0-9][0-9].tgz) ;;
            cc.db.[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]-[0-9][0-9][0-9][0-9][0-9][0-9]) ;;
            *) continue ;;
        esac
        [ -e "$VD_BACKUP/$vrt_n" ] || mv "$vrt_f" "$VD_BACKUP/$vrt_n" 2>/dev/null || true
    done
    if [ -d "$vrt/veradroid-media-keep" ] && [ ! -e "$VD_BACKUP/media-keep" ]; then
        mv "$vrt/veradroid-media-keep" "$VD_BACKUP/media-keep" 2>/dev/null || true
    fi
    return 0
}
# END vd_root_tidy
# BEGIN vd_reclaim
VDR_TOP=${VD_TOP:-/mnt/base-us}
VDR_SYSBLOCK=${VDR_SYSBLOCK:-/sys/block}
VDR_PROC=${VDR_PROC:-/proc}
VDR_SHM=${VDR_SHM:-/dev/shm/veradroid}
VDR_FREED_KB=0
VDR_FREED_MB=0
vdr_log() {
    printf '%s\n' "reclaim: $*"
    mkdir -p "$VDR_TOP/veradroid/logs" 2>/dev/null || true
    echo "[$(date '+%F %T')] $*" >> "$VDR_TOP/veradroid/logs/reclaim.log" 2>/dev/null || true
    return 0
}
# 分区剩余空间（KB）。df 的设备名太长会折行，所以取最后一行从右数第三列
vdr_free_kb() { df -k "$VDR_TOP" 2>/dev/null | awk 'NR > 1 { l = $0 } END { n = split(l, a, " "); if (n >= 3) print a[n - 2] + 0; else print 0 }'; }
vdr_installed() { [ -f "$VDR_TOP/veradroid/boot/veradroid.sh" ]; }
vdr_android_up() { vdr_p=$(cat "$VDR_SHM/pid" 2>/dev/null) || vdr_p=; [ -n "$vdr_p" ] && kill -0 "$vdr_p" 2>/dev/null; }
# 安装 / 更新正在进行（或半截）：什么都不碰
vdr_busy() {
    [ -f "$VDR_TOP/veradroid/state/install.incomplete" ] && return 0
    for vdr_l in "$VDR_TOP/veradroid/state/install.lock" "$VDR_TOP/veradroid/state/autoupdate.lock" "$VDR_TOP/veradroid-install.lock" "$VDR_TOP/veradroid-autoupdate.lock"; do   # 后两个 root-legacy
        vdr_p=$(cat "$vdr_l/pid" 2>/dev/null) || vdr_p=
        [ -n "$vdr_p" ] && [ "$vdr_p" != "$$" ] && kill -0 "$vdr_p" 2>/dev/null && return 0
    done
    return 1
}
# 路径本身或下面有挂载（宿主或别的命名空间里）：不能删。有宿主的 mounts_under 就用它（它还查容器命名空间）
vdr_mounted() {
    if type mounts_under >/dev/null 2>&1; then mounts_under "$1" 1 && return 0; return 1; fi
    awk -v d="${1%/}" '$2 == d || index($2, d "/") == 1 { f = 1 } END { exit !f }' "$VDR_PROC/mounts" 2>/dev/null && return 0
    for vdr_m in "$VDR_PROC"/[0-9]*/mounts; do
        [ -r "$vdr_m" ] || continue
        awk -v d="${1%/}" '$2 == d || index($2, d "/") == 1 { f = 1 } END { exit !f }' "$vdr_m" 2>/dev/null && return 0
    done
    return 1
}
# 删一棵树，下面有挂载就不删；删掉的 KB 累加到 VDR_FREED_KB（只是个估计，最后还是以 df 为准）
vdr_rm_tree() {
    [ -e "$1" ] || [ -L "$1" ] || return 0
    if vdr_mounted "$1"; then vdr_log "skip $1: something is mounted under it"; return 1; fi
    vdr_k=$(du -sk "$1" 2>/dev/null | awk '{ print $1 + 0 }')
    rm -rf "$1" 2>/dev/null || true
    if [ -e "$1" ] || [ -L "$1" ]; then vdr_log "could not remove all of $1"; return 1; fi
    VDR_FREED_KB=$((VDR_FREED_KB + ${vdr_k:-0}))
    vdr_log "removed $1 (${vdr_k:-0} KB)"
    return 0
}
# ---- 1. 删了但 loop 还抓着的系统盘镜像 ----
vdr_stale_loops() {
    for vdr_b in "$VDR_SYSBLOCK"/loop*/loop/backing_file; do
        [ -e "$vdr_b" ] || continue
        case "$(cat "$vdr_b" 2>/dev/null)" in *veradroid-sys.img\ \(deleted\)) vdr_d=${vdr_b%/loop/backing_file}; echo "${vdr_d##*/}" ;; esac
    done
    return 0
}
vdr_loopdev() { vdr_n=${1#loop}; if [ -b "/dev/loop$vdr_n" ]; then echo "/dev/loop$vdr_n"; else echo "/dev/loop/$vdr_n"; fi; }
# 还开着这些 loop 上文件系统的进程（打开的文件 / 工作目录 / 根目录 / 映射的库），不含自己和祖先
vdr_holders() {
    vdr_maps=; vdr_devs=
    for vdr_l in "$@"; do
        vdr_d=$(cat "$VDR_SYSBLOCK/$vdr_l/dev" 2>/dev/null) || continue
        vdr_ma=${vdr_d%%:*}; vdr_mi=${vdr_d##*:}
        vdr_maps="$vdr_maps $(printf '%02x:%02x' "$vdr_ma" "$vdr_mi")"
        vdr_devs="$vdr_devs $(printf '%x' $(( (vdr_ma << 8) | (vdr_mi & 255) | ((vdr_mi & ~255) << 12) )))"
    done
    [ -n "$vdr_maps" ] || return 0
    vdr_anc=" $$ "; vdr_a=$$
    while [ -n "$vdr_a" ] && [ "$vdr_a" -gt 1 ] 2>/dev/null; do vdr_a=$(awk '/^PPid:/ {print $2}' "$VDR_PROC/$vdr_a/status" 2>/dev/null); vdr_anc="$vdr_anc$vdr_a "; done
    for vdr_d in "$VDR_PROC"/[0-9]*; do
        vdr_n=${vdr_d##*/}
        case "$vdr_anc" in *" $vdr_n "*) continue ;; esac
        vdr_h=
        for vdr_x in $vdr_maps; do grep -q " $vdr_x " "$vdr_d/maps" 2>/dev/null && { vdr_h=1; break; }; done
        if [ -z "$vdr_h" ]; then
            for vdr_f in "$vdr_d/cwd" "$vdr_d/root" "$vdr_d"/fd/*; do
                vdr_fd=$(stat -L -c %D "$vdr_f" 2>/dev/null) || continue
                case " $vdr_devs " in *" $vdr_fd "*) vdr_h=1; break ;; esac
            done
        fi
        [ -z "$vdr_h" ] || echo "$vdr_n"
    done
    return 0
}
# 摘掉这些 loop：先卸掉上面的挂载（最深的先卸），结束还占着的进程，再 losetup -d。Android 在跑时不动。
vdr_detach_stale() {
    vdr_sl=$(vdr_stale_loops)
    [ -n "$vdr_sl" ] || return 0
    if vdr_android_up; then vdr_log "image already deleted but still attached to $(echo $vdr_sl) while Android runs: not touching it"; return 0; fi
    for vdr_l in $vdr_sl; do
        vdr_dev=$(vdr_loopdev "$vdr_l")
        awk -v a="$vdr_dev" -v b="/dev/$vdr_l" '$1 == a || $1 == b { print length($2), $2 }' "$VDR_PROC/mounts" 2>/dev/null | sort -rn | while read -r _ vdr_mp; do
            umount "$vdr_mp" 2>/dev/null || umount -l "$vdr_mp" 2>/dev/null || true
            vdr_log "unmounted the deleted system image from $vdr_mp"
        done
        vdr_hl=$(vdr_holders "$vdr_l")
        for vdr_p in $vdr_hl; do
            vdr_log "pid $vdr_p still holds the deleted system image: $(tr '\000' ' ' < "$VDR_PROC/$vdr_p/cmdline" 2>/dev/null | cut -c1-100), ending it"
            kill -CONT "$vdr_p" 2>/dev/null || true; kill "$vdr_p" 2>/dev/null || true
        done
        if [ -n "$vdr_hl" ]; then
            vdr_k=0
            while [ "$vdr_k" -lt 20 ]; do
                vdr_a=; for vdr_p in $vdr_hl; do kill -0 "$vdr_p" 2>/dev/null && vdr_a=1; done
                [ -n "$vdr_a" ] || break
                usleep 100000 2>/dev/null || sleep 1
                vdr_k=$((vdr_k + 1))
            done
            for vdr_p in $vdr_hl; do kill -9 "$vdr_p" 2>/dev/null || true; done
        fi
        vdr_k=0
        while [ "$vdr_k" -lt 5 ]; do
            losetup -d "$vdr_dev" 2>/dev/null || true
            case " $(vdr_stale_loops | tr '\n' ' ')" in *" $vdr_l "*) ;; *) break ;; esac
            vdr_k=$((vdr_k + 1)); sleep 1
        done
        case " $(vdr_stale_loops | tr '\n' ' ')" in
            *" $vdr_l "*) vdr_log "$vdr_l still holds the deleted system image (the space comes back after a Kindle restart)" ;;
            *) vdr_log "released the deleted system image held by $vdr_l" ;;
        esac
    done
    return 0
}
# ---- 2/3. 系统目录里的系统部分（不碰 data/media、data/data、data/app）----
vdr_sys_parts() { # 目录
    for vdr_e in "$1"/rootfs "$1"/rootfs.* "$1"/host.* "$1"/vdswap.img "$1"/data/dalvik-cache; do
        [ -e "$vdr_e" ] || [ -L "$vdr_e" ] || continue
        vdr_rm_tree "$vdr_e" || true
    done
    return 0
}
vdr_pre_ext4() {
    for vdr_d in "$VDR_TOP"/system/veradroid.pre-ext4.*; do
        [ -d "$vdr_d" ] || continue
        vdr_sys_parts "$vdr_d"
    done
    return 0
}
# 装 VeraDroid 的目录（没有 loop 镜像的机型上它就是 Kindle 的分区）里：半截安装 / 回退留下的 *.failed.*；没装 VeraDroid 时整套系统部分
# 更新以后新版本已经正常开机（boot-ok 比 version 新）并且那次开机是 VDR_BAK_MIN 分钟（默认一天）以前的事
vdr_boot_proven() { # 系统目录
    vdr_bo=$VDR_TOP/veradroid/state/boot-ok
    [ -f "$vdr_bo" ] && [ -f "$1/version" ] && [ "$vdr_bo" -nt "$1/version" ] && [ -n "$(find "$vdr_bo" -mmin +${VDR_BAK_MIN:-1440} 2>/dev/null)" ]
}
vdr_sys_leftover() { # [full]
    vdr_s=$VDR_TOP/system/veradroid
    [ -d "$vdr_s" ] || return 0
    # 它自己是个挂载点（loop 系统盘）：里面的东西不占 Kindle 的分区
    if awk -v d="$vdr_s" '$2 == d { f = 1 } END { exit !f }' "$VDR_PROC/mounts" 2>/dev/null; then return 0; fi
    vdr_busy && return 0
    for vdr_e in "$vdr_s"/rootfs.failed.* "$vdr_s"/host.failed.*; do
        [ -e "$vdr_e" ] || continue
        vdr_rm_tree "$vdr_e" || true
    done
    vdr_hb=$(ls -d "$vdr_s"/host.bak.* 2>/dev/null | head -1)
    if ! vdr_installed; then
        # 没装：整套系统部分都没用了。有 host.bak.*（更新做到一半、可能要回退）的不动
        if [ -z "$vdr_hb" ] && ! vdr_android_up; then vdr_sys_parts "$vdr_s"; fi
    elif [ "${1:-}" = full ] && [ -f "$vdr_s/version" ] && ! vdr_android_up; then
        # 更新以后留着的上一版（回退用的）：装完以后没人再自动回退，只占地方（PW6 上每次更新留下约 2 GB）。
        # 但它是新版本起不来时唯一的回退路径（安装器结束时就是这么告诉用户的）：新版本要先正常开机、又跑过一天（boot-ok，afterboot 写）才清
        if vdr_boot_proven "$vdr_s"; then
            for vdr_e in "$vdr_s"/rootfs.bak.* "$vdr_s"/host.bak.*; do
                [ -e "$vdr_e" ] || continue
                vdr_log "the update booted fine more than a day ago: removing its fallback copy $vdr_e"
                vdr_rm_tree "$vdr_e" || true
            done
        elif [ -n "$(ls -d "$vdr_s"/rootfs.bak.* "$vdr_s"/host.bak.* 2>/dev/null)" ]; then
            vdr_log "keeping the previous version (rootfs.bak / host.bak): the updated system has not booted successfully for a day yet"
        fi
    fi
    return 0
}
# ---- 4. 零碎 ----
vdr_pid_ours() { # pid：还活着、而且是安装器 / 自动更新 / VeraDroid 的进程
    # 进程还活着就一律当它是安装器：在线一行命令（curl | sh）的进程命令行只有 "sh"，认关键字会把正在装的临时目录当成没人要的删掉
    [ -n "$1" ] && kill -0 "$1" 2>/dev/null
}
vdr_attached() { grep -qs "veradroid-sys.img" "$VDR_SYSBLOCK"/loop*/loop/backing_file; }
vdr_stray() {
    for vdr_t in "$VDR_TOP"/veradroid/state/install.[0-9]* "$VDR_TOP"/veradroid-install.[0-9]*; do   # 后一个 root-legacy
        [ -d "$vdr_t" ] || continue
        vdr_pid_ours "${vdr_t##*.}" && continue
        vdr_rm_tree "$vdr_t" || true
    done
    for vdr_t in "$VDR_TOP"/veradroid.bak.*; do   # root-legacy: 很早的版本留下的程序目录备份
        [ -d "$vdr_t" ] || continue
        vdr_rm_tree "$vdr_t" || true
    done
    # 半截的镜像副本：没有 loop 抓着就删
    for vdr_t in "$VDR_TOP"/veradroid-sys.img.*; do
        [ -f "$vdr_t" ] || continue
        if grep -qsF "$vdr_t" "$VDR_SYSBLOCK"/loop*/loop/backing_file; then continue; fi
        vdr_rm_tree "$vdr_t" || true
    done
    # 没有 ext 超级块、没挂着、没有 loop 抓着的系统盘镜像（建盘被打断）：里面不可能有数据
    if [ -f "$VDR_TOP/veradroid-sys.img" ] && ! vdr_busy && ! vdr_attached \
       && ! awk -v d="$VDR_TOP/system/veradroid" '$2 == d { f = 1 } END { exit !f }' "$VDR_PROC/mounts" 2>/dev/null; then
        vdr_mg=$(dd if="$VDR_TOP/veradroid-sys.img" bs=1 skip=1080 count=2 2>/dev/null | od -An -tx1 | tr -d ' \n')
        if [ -n "$vdr_mg" ] && [ "$vdr_mg" != 53ef ]; then
            vdr_log "the system image has no filesystem (magic $vdr_mg): an interrupted install"
            vdr_rm_tree "$VDR_TOP/veradroid-sys.img" || true
        fi
    fi
    for vdr_t in "$VDR_TOP/veradroid-swap" "$VDR_TOP/veradroid-swap.img" "$VDR_TOP/vdswap.img"; do
        [ -f "$vdr_t" ] || continue
        if grep -qF "$vdr_t" "$VDR_PROC/swaps" 2>/dev/null; then continue; fi
        vdr_rm_tree "$vdr_t" || true
    done
    # 离线更新的暂存（装完 / 失败都会自己删；留下来的是被打断的）
    if [ -d "$VDR_TOP/veradroid/state/update.stage" ] && [ ! -d "$VDR_SHM/localupdate.lock" ] && ! vdr_busy; then
        vdr_rm_tree "$VDR_TOP/veradroid/state/update.stage" || true
    fi
    return 0
}
# ---- 5. 只剩一个系统盘镜像（没装 VeraDroid）----
vdr_sb() { dd if="$VDR_TOP/veradroid-sys.img" bs=1 skip=$((1024 + $1)) count=4 2>/dev/null | od -An -tu4 2>/dev/null | tr -d ' \n'; }
vdr_fs_kb() { # 超级块里文件系统的大小（KB）
    [ "$(dd if="$VDR_TOP/veradroid-sys.img" bs=1 skip=1080 count=2 2>/dev/null | od -An -tu2 2>/dev/null | tr -d ' \n')" = 61267 ] || return 1
    vdr_bc=$(vdr_sb 4); vdr_ls=$(vdr_sb 24)
    case "$vdr_bc" in ''|*[!0-9]*) return 1 ;; esac
    [ "${#vdr_bc}" -le 10 ] || return 1
    case "$vdr_ls" in 0|1|2|3|4|5|6) ;; *) return 1 ;; esac
    awk -v b="$vdr_bc" -v l="$vdr_ls" 'BEGIN { printf "%d", b * (2 ^ l) }'
}
vdr_tool() {
    command -v "$1" 2>/dev/null && return 0
    if [ -x "$VDR_TOP/veradroid/bin/$1" ]; then echo "$VDR_TOP/veradroid/bin/$1"; return 0; fi
    return 1
}
# 把没挂着的镜像缩到刚好放得下里面的东西（超级块说文件系统不超过目标才截短：和 storage.sh 的 st_cut 同一道闸）
vdr_shrink_img() {
    vdr_img=$VDR_TOP/veradroid-sys.img
    vdr_e2=$(vdr_tool e2fsck) && vdr_rs=$(vdr_tool resize2fs) || { vdr_log "no e2fsck / resize2fs: cannot shrink the system image"; return 1; }
    vdr_rc=0; "$vdr_e2" -f -y "$vdr_img" >/dev/null 2>&1 || vdr_rc=$?
    if [ "$vdr_rc" -ge 4 ]; then vdr_log "e2fsck rc=$vdr_rc: leaving the system image alone"; return 1; fi
    vdr_t=$(vdr_fs_kb) || { vdr_log "not an ext filesystem: leaving the system image alone"; return 1; }
    vdr_ls=$(vdr_sb 24); vdr_fb=$(vdr_sb 12)
    vdr_used=$(awk -v t="$vdr_t" -v f="${vdr_fb:-0}" -v l="${vdr_ls:-2}" 'BEGIN { printf "%d", t - f * (2 ^ l) }')
    # 已用 + 3% 元数据 + 日志最多 128 MB + 64 MB 余量，向上取到 64 MB 的整数倍，不低于 384 MB
    vdr_want=$(awk -v u="$vdr_used" 'BEGIN { m = int((u * 1.03 / 1024 + 128 + 64 + 63) / 64) * 64; if (m < 384) m = 384; print m }')
    vdr_cur=$(stat -c %s "$vdr_img" 2>/dev/null | awk '{ printf "%d", $1 / 1048576 }')
    if [ "${vdr_cur:-0}" -le $((vdr_want + 64)) ]; then vdr_log "the system image (${vdr_cur} MB) is already close to what it holds (${vdr_want} MB)"; return 0; fi
    vdr_log "shrinking the system image ${vdr_cur} MB -> ${vdr_want} MB (books and accounts inside are kept)"
    "$vdr_rs" "$vdr_img" "${vdr_want}M" >/dev/null 2>&1 || { vdr_log "resize2fs failed: the system image is left as it is"; return 1; }
    vdr_t=$(vdr_fs_kb) || return 1
    if [ "$vdr_t" -gt $((vdr_want * 1024)) ]; then vdr_log "the filesystem is still larger than ${vdr_want} MB: not cutting the file"; return 1; fi
    truncate -s "${vdr_want}M" "$vdr_img" 2>/dev/null || dd if=/dev/null of="$vdr_img" bs=1M seek="$vdr_want" 2>/dev/null || true
    if [ "$(stat -c %s "$vdr_img" 2>/dev/null | awk '{ printf "%d", $1 / 1048576 }')" != "$vdr_want" ]; then vdr_log "could not cut the file to ${vdr_want} MB"; return 1; fi
    "$vdr_e2" -f -y "$vdr_img" >/dev/null 2>&1 || true
    VDR_FREED_KB=$((VDR_FREED_KB + (vdr_cur - vdr_want) * 1024))
    vdr_log "the system image is now ${vdr_want} MB"
    return 0
}
# 现在还抓着镜像（没删的）的 loop。busybox 的 umount 不会放掉 mount -o loop 占的 loop 设备（/etc/mtab 是 /proc/mounts 的链接），要自己 losetup -d
vdr_live_loops() {
    for vdr_b in "$VDR_SYSBLOCK"/loop*/loop/backing_file; do
        [ -e "$vdr_b" ] || continue
        case "$(cat "$vdr_b" 2>/dev/null)" in *veradroid-sys.img) vdr_d=${vdr_b%/loop/backing_file}; echo "${vdr_d##*/}" ;; esac
    done
    return 0
}
vdr_img_leftover() {
    [ -f "$VDR_TOP/veradroid-sys.img" ] || return 0
    vdr_installed && return 0
    vdr_busy && return 0
    if awk -v d="$VDR_TOP/system/veradroid" '$2 == d { f = 1 } END { exit !f }' "$VDR_PROC/mounts" 2>/dev/null; then return 0; fi
    if vdr_attached; then vdr_log "the system image is attached to a loop device: not touching it"; return 0; fi
    # 只读挂上去数里面有没有书（data/media 里的文件）。/tmp 在有的机型上是指向 /var/tmp 的链接，/proc/mounts 里写的是真实路径
    vdr_mnt=/tmp/vd-reclaim-mnt.$$; mkdir -p "$vdr_mnt" 2>/dev/null || return 0
    vdr_mnt=$(cd "$vdr_mnt" && pwd -P) || return 0
    vdr_books=-1
    for vdr_fs in ext4 ext3; do
        if mount -t "$vdr_fs" -o loop,ro,noload "$VDR_TOP/veradroid-sys.img" "$vdr_mnt" 2>/dev/null || mount -t "$vdr_fs" -o loop,ro "$VDR_TOP/veradroid-sys.img" "$vdr_mnt" 2>/dev/null; then
            vdr_books=$(find "$vdr_mnt/data/media" -type f 2>/dev/null | wc -l | tr -d ' ')
            # 没有书不等于没有用户的东西：用户装的应用（data/app）和应用的登录态（data/data 里不是系统自带的包）也算
            if [ "$vdr_books" = 0 ]; then
                vdr_ua=$(ls -A "$vdr_mnt/data/app" 2>/dev/null | wc -l | tr -d ' ')
                vdr_ud=$(ls -A "$vdr_mnt/data/data" 2>/dev/null | grep -v -e '^android$' -e '^com\.android\.' -e '^com\.google\.' -e '^com\.veradroid\.' -e '^com\.qualcomm' -e '^com\.svox' | wc -l | tr -d ' ')
                if [ "${vdr_ua:-0}" != 0 ] || [ "${vdr_ud:-0}" != 0 ]; then vdr_books=U; vdr_uapps="${vdr_ua:-0} apps, ${vdr_ud:-0} app data dirs"; fi
            fi
            umount "$vdr_mnt" 2>/dev/null || umount -l "$vdr_mnt" 2>/dev/null || true
            break
        fi
    done
    # 上面查之前没有 loop 抓着镜像，现在还有的就是刚才挂载留下的：摘掉（不摘的话镜像就被 loop 抓住，缩小 / 删除都做不了）
    for vdr_l in $(vdr_live_loops); do losetup -d "$(vdr_loopdev "$vdr_l")" 2>/dev/null || true; done
    rmdir "$vdr_mnt" 2>/dev/null || true
    if vdr_attached; then vdr_log "the system image is still attached after looking inside: leaving it"; return 0; fi
    case "$vdr_books" in
        -1) vdr_log "could not open the system image to look inside: leaving it" ;;
        0)  vdr_log "VeraDroid is not installed and the system image holds no books: deleting it"; vdr_rm_tree "$VDR_TOP/veradroid-sys.img" || true ;;
        U)  vdr_log "VeraDroid is not installed; the system image has no books but keeps your apps / logins (${vdr_uapps}): not deleted"; vdr_shrink_img || true ;;
        *)  vdr_log "VeraDroid is not installed; the system image keeps $vdr_books book files (not deleted)"; vdr_shrink_img || true ;;
    esac
    return 0
}
# 留着没动的用户备份有多大（只记日志，方便看空间去哪了；这些是用户的东西，删不删由用户决定）
vdr_kept_report() {
    for vdr_t in "$VDR_TOP"/veradroid/backup/* "$VDR_TOP"/veradroid-user-backup-*; do   # 后一个 root-legacy
        [ -e "$vdr_t" ] || continue
        vdr_k=$(du -sk "$vdr_t" 2>/dev/null | awk '{ print $1 + 0 }')
        if [ "${vdr_k:-0}" -ge 51200 ]; then vdr_log "kept (your data, not touched): ${vdr_t##*/} $((vdr_k / 1024)) MB"; fi
    done
    return 0
}
# 整个流程。模式：auto = 安装器 / 卸载收尾自动做（不动没装时留着的镜像：安装器会接着用它）；full = 用户点了“清理残留空间”。
# 结果：VDR_FREED_MB（以 df 为准）；日志写进 veradroid/logs/reclaim.log
vd_reclaim() {
    vdr_mode=${1:-auto}
    vdr_before=$(vdr_free_kb)
    vdr_log "start ($vdr_mode): ${vdr_before:-0} KB free on the Kindle partition"
    vdr_detach_stale
    vdr_pre_ext4
    vdr_sys_leftover "$vdr_mode"
    vdr_stray
    if [ "$vdr_mode" = full ]; then vdr_img_leftover; fi
    vdr_kept_report
    sync 2>/dev/null || true
    vdr_after=$(vdr_free_kb)
    VDR_FREED_MB=$(( (${vdr_after:-0} - ${vdr_before:-0}) / 1024 ))
    if [ "$VDR_FREED_MB" -lt 0 ]; then VDR_FREED_MB=0; fi
    vdr_log "done: free ${vdr_before:-0} KB -> ${vdr_after:-0} KB (+${VDR_FREED_MB} MB)"
    return 0
}
# END vd_reclaim
# BEGIN vd_backup_mode
# 更新前备份的方式：环境变量 VD_UPDATE_BACKUP（离线更新 / 自动更新传进来）> settings.conf 的 UPDATE_BACKUP >
# veradroid/state/update-backup（宿主每次发布设置时写的副本：系统盘是镜像的机型，安装时镜像可能没挂上，读不到 settings.conf）。
# settings.conf 在却没写这一项 = 默认 full。认不出的值一律按 full（宁可多备份）。
vd_backup_mode() {
    vbm=${VD_UPDATE_BACKUP:-}
    vbc=${SYS:-/mnt/base-us/system/veradroid}/settings.conf
    if [ -z "$vbm" ] && [ -f "$vbc" ]; then
        vbm=$(sed -n 's/^UPDATE_BACKUP=//p' "$vbc" 2>/dev/null | tail -1 || true)
        vbm=$(printf '%s' "$vbm" | tr -d ' \t\r\n')
        vbm=${vbm:-full}
    fi
    [ -n "$vbm" ] || vbm=$(head -c 16 "${VD_TOP:-/mnt/base-us}/veradroid/state/update-backup" 2>/dev/null || true)
    vbm=$(printf '%s' "$vbm" | tr -d ' \t\r\n')
    case "$vbm" in full|light|off) echo "$vbm" ;; *) echo full ;; esac
}
# 完整备份的时间上限（秒）：环境变量 VD_BACKUP_CAP > settings.conf 的 UPDATE_BACKUP_CAP > 60；0 = 不限；写得不对按 60。只管 full。
vd_backup_cap() {
    vbk=${VD_BACKUP_CAP:-}
    vbc=${SYS:-/mnt/base-us/system/veradroid}/settings.conf
    if [ -z "$vbk" ] && [ -f "$vbc" ]; then
        vbk=$(sed -n 's/^UPDATE_BACKUP_CAP=//p' "$vbc" 2>/dev/null | tail -1 || true)
    fi
    vbk=$(printf '%s' "$vbk" | tr -d ' \t\r\n')
    case "$vbk" in ''|*[!0-9]*|??????*) vbk=60 ;; esac
    echo "$vbk" | sed 's/^0*\(.\)/\1/'
}
# END vd_backup_mode
# BEGIN vd_where_notes
# 用户用 USB 打开 Kindle 盘时看到的说明（2026-11-19，“东西放在哪”）：veradroid/说明.txt 写清每个子文件夹是什么，
# veradroid/screensaver/把屏保图片放这里.txt 说屏保图片放这里。安装器每次运行、veradroid.sh 每次启动都写（内容一样就不动）。
# 这一段在 bootstrap*.sh 和各机型 boot/lib/tidy.sh 里是同一份（tests/where-notes-test.sh 核对）。set -eu 下也不能失败。
vd_note_put() { # 文件 内容：内容不同才写（文件名是中文：用户存储是 ext4 / vfat 都能存 UTF-8 名字）
    [ "$(cat "$1" 2>/dev/null || true)" = "$2" ] && return 0
    printf '%s\n' "$2" > "$1.tmp" 2>/dev/null && mv -f "$1.tmp" "$1" 2>/dev/null || rm -f "$1.tmp" 2>/dev/null || true
    return 0
}
vd_where_notes() {
    vwn=${VD_TOP:-/mnt/base-us}/veradroid
    [ -d "$vwn" ] || return 0
    vd_note_put "$vwn/说明.txt" "VeraDroid 程序文件夹（不要删、不要改名；书和 Android 的数据不在这里）

你可能会用到的：
  screensaver/            屏保图片：把 jpg / png / webp / bmp / gif 放进来，在 Android 的 设置 → 屏保 里选
  fonts/                  字体：就是 Android 里的 内部存储/Fonts，把 ttf / otf 放进来（字体商店装的也在这里）；
                          升级、重装、卸载都会留着
  update/                 离线更新：把离线包原样放进来，下次点“VeraDroid 启动”时自动安装
  VeraDroid-Launch.sh     备用入口：书库里找不到“VeraDroid 启动”时，把它拷进 documents，在书库里点它；
                          启动一次以后，书库里的“VeraDroid 启动”会自动放回去
  VeraDroid-Uninstall.sh  卸载：Android 起不来时才用，拷进 documents 再点，按屏幕上的说明做
  logs/                   日志：反馈问题时附上 install.log 和 boot.log
  backup/                 安装前自动做的备份，留着
  kindle-crash/           Kindle 自己的崩溃记录（从书库里挪出来的），可以删

其余的（boot、bin、apps、state 等）是程序本身。
找不到书库入口，也可以用 KUAL 菜单：VeraDroid → 恢复书库入口。"
    mkdir -p "$vwn/screensaver" 2>/dev/null || return 0
    vd_note_put "$vwn/screensaver/把屏保图片放这里.txt" "把屏保图片（jpg / png / webp / bmp / gif，扩展名大小写都行）放在这个文件夹里。
Kindle 休眠时，VeraDroid 显示这里的图片。在 Android 的 设置 → 屏保 里可以选“轮换全部图片”或只用其中一张。
竖图、和屏幕差不多大最好；单张不要超过 32 MB。default.png 是自带的图，不算。
打开一次 设置 → 屏保，桌面会把图转成适合这块屏的灰度图（webp 要转过才能用）；页面上会写哪张用不了、为什么。
手机拍的 HEIC 照片用不了，请先转成 JPG。不要放进 Kindle 盘根目录的 screensaver 或 linkss 文件夹：VeraDroid 不读那里。

图片也可以放在 Android 的 内部存储/Screensaver 文件夹（传书网页的“文件”里能上传，屏保页的“从内部存储导入…”也会放到那里）。"
    return 0
}
# END vd_where_notes
# BEGIN vd_user_carry
# 用户自己放进 veradroid/ 的文件（2026-11-19，KPW5 用户：“放到 veradroid/fonts 的字体，升级以后就没了”）：
#   fonts/        Android 里的 内部存储/Fonts（容器里绑在 /data/media/0/Fonts 上），用户拷进来的字体、字体商店装的字体都在这里
#   screensaver/  屏保图片      apps/  还没装的 APK（afterboot 装好才删）      kindle-crash/  从书库挪出来的 Kindle 崩溃转储
# 整包安装把程序目录挪成 host.bak、卸载删程序：这几个文件夹里用户的文件要带到新程序目录 / 留到 backup/user-files。
# 包里自带的文件名记在 state/bundled.<文件夹>（整包安装时写）：带过去时跳过旧包自带的（新包有自己的那份；新包去掉的也不复活）。
# 目标里已有同名文件的不动（包里有的以包为准）。这一段在 bootstrap*.sh 和各机型 boot/lib/tidy.sh 里是同一份
# （tests/user-files-test.sh 核对）。set -eu 下不能失败。
VD_USER_DIRS="fonts screensaver apps kindle-crash webview-alt covers plugins"   # covers：书库入口的自定义封面（#166；漏了它，2.0.87 / 2.10.83 升级把用户的封面丢了，#203 #204）
#   plugins：用户的宿主钩子 plugins/hooks/{on-boot,on-afterboot,on-stop}.sh 和 KOReader 插件 plugins/koreader/（common.sh vd_run_user_hook、
#   container.sh）。以前不带，整包更新以后用户放的脚本悄悄没了（#437）
#   # webview-alt：用户打开“新网页内核”时下载的包（container.sh webview_dl），升级时带过去不用重下
# vd_user_carry 从 到 "文件夹…" [mv]：$1/<d>/ 下（含子文件夹）用户的文件拷进 $2/<d>/；mv=mv 时挪过去（同一个盘，卸载留下的那份）。
# 同一个文件系统上先试硬链接（不多占地方，host.bak 里的那份照样能回退），不行再拷。输出带过去的文件数。
vd_user_carry() {
    vuc_n=0
    for vuc_d in $3; do
        [ -d "$1/$vuc_d" ] || continue
        vuc_c=$( ( cd "$1/$vuc_d" 2>/dev/null && find . 2>/dev/null ) | vd_user_carry1 "$1/$vuc_d" "$2/$vuc_d" \
            "${VD_TOP:-/mnt/base-us}/veradroid/state/bundled.$vuc_d" "${4:-}" ) || vuc_c=0
        vuc_n=$(( vuc_n + ${vuc_c:-0} ))
    done
    echo "$vuc_n"
    return 0
}
# vd_user_carry1 从 到 包清单 [mv]：标准输入是 find 列出的相对路径；输出带过去的文件数
vd_user_carry1() {
    vuc_c=0
    while IFS= read -r vuc_f; do
        vuc_f=${vuc_f#./}
        [ "$vuc_f" != . ] && [ -n "$vuc_f" ] || continue
        if [ -d "$1/$vuc_f" ] && [ ! -L "$1/$vuc_f" ]; then continue; fi
        if [ -e "$2/$vuc_f" ] || [ -L "$2/$vuc_f" ]; then continue; fi
        if [ -f "$3" ] && grep -Fxq -- "$vuc_f" "$3" 2>/dev/null; then continue; fi
        vuc_p=$2/$vuc_f; mkdir -p "${vuc_p%/*}" 2>/dev/null || continue
        if [ "$4" = mv ]; then mv -f "$1/$vuc_f" "$vuc_p" 2>/dev/null || continue
        elif ln "$1/$vuc_f" "$vuc_p" 2>/dev/null; then :
        elif [ -d "$1/$vuc_f" ]; then cp -r "$1/$vuc_f" "$vuc_p" 2>/dev/null || { rm -rf "$vuc_p" 2>/dev/null; continue; }
        else cp "$1/$vuc_f" "$vuc_p" 2>/dev/null || { rm -f "$vuc_p" 2>/dev/null; continue; }; fi
        vuc_c=$((vuc_c + 1))
    done
    echo "$vuc_c"
    return 0
}
# vd_bundled_save 包目录：记下包里自带的文件名（fonts/、screensaver/、apks/ → apps）。装完新程序、带完用户文件以后调。
vd_bundled_save() {
    vbs_s=${VD_TOP:-/mnt/base-us}/veradroid/state
    mkdir -p "$vbs_s" 2>/dev/null || return 0
    for vbs_d in fonts screensaver apps; do
        vbs_p=$vbs_d; [ "$vbs_d" = apps ] && vbs_p=apks
        if [ -d "$1/$vbs_p" ]; then
            ( cd "$1/$vbs_p" 2>/dev/null && find . -type f 2>/dev/null | sed 's#^\./##' ) > "$vbs_s/bundled.$vbs_d.tmp" 2>/dev/null \
                && mv -f "$vbs_s/bundled.$vbs_d.tmp" "$vbs_s/bundled.$vbs_d" 2>/dev/null || rm -f "$vbs_s/bundled.$vbs_d.tmp" 2>/dev/null || true
        else rm -f "$vbs_s/bundled.$vbs_d" 2>/dev/null || true; fi
    done
    return 0
}
# vd_user_keep 程序目录：卸载前把用户的字体 / 屏保挪进 backup/user-files（重新安装时 vd_user_restore 放回去）
vd_user_keep() {
    vuk_b=${VD_TOP:-/mnt/base-us}/veradroid/backup/user-files
    vuk_n=$(vd_user_carry "$1" "$vuk_b" "fonts screensaver" mv)
    rmdir "$vuk_b"/* "$vuk_b" 2>/dev/null || true
    echo "$vuk_n"
    return 0
}
# vd_user_restore 程序目录：卸载时留下的 backup/user-files 放回去（同名的不覆盖），放完的空文件夹删掉，没放回去的留着
vd_user_restore() {
    vur_b=${VD_TOP:-/mnt/base-us}/veradroid/backup/user-files
    [ -d "$vur_b" ] || { echo 0; return 0; }
    vur_n=$(vd_user_carry "$vur_b" "$1" "fonts screensaver" mv)
    find "$vur_b" -depth -type d -exec rmdir {} \; 2>/dev/null || true
    echo "$vur_n"
    return 0
}
# END vd_user_carry
# 程序目录里的备用启动入口 veradroid/VeraDroid-Launch.sh：标题改成备用的（整包安装和增量更新都调）
vd_launch_backup() {
    [ -f "$VD/VeraDroid-Launch.sh" ] || return 0
    sed 's/^# Name: .*/# Name: VeraDroid 启动（备用，可拷进 documents）/' "$VD/VeraDroid-Launch.sh" > "$VD/.vd-launch.tmp" 2>/dev/null \
        && mv "$VD/.vd-launch.tmp" "$VD/VeraDroid-Launch.sh" && chmod 755 "$VD/VeraDroid-Launch.sh" || true
    rm -f "$VD/.vd-launch.tmp" 2>/dev/null || true
    return 0
}
mkdir -p "$VD_LOGS" "$VD_STATE" "$VD_BACKUP" 2>/dev/null || true
TMP=/mnt/base-us/veradroid/state/install.$$
trap 'rm -rf "$TMP"' EXIT
# BH081-3：同一时间只允许一个安装器（书库脚本连点两次 / KUAL + 自动更新同时跑，会互相 mv 程序目录）。
# 被 kill / 断电的上一次安装留下的 veradroid-install.<pid>（整包 + 解压，约 300 MB）和还在往里写的 curl/tar 子进程，在这里清掉。
INSTALL_LOCK=/mnt/base-us/veradroid/state/install.lock
BOOT_ID=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null || echo noboot)
# 结束所有命令行里引用目录 $1 的进程（curl -o $1/bundle.tar.gz、tar -C $1 …），不碰自己
vd_kill_users() {
    for pp in /proc/[0-9]*; do
        pn=${pp#/proc/}; [ "$pn" = "$$" ] && continue
        cl=$( { tr '\0' ' ' < "$pp/cmdline"; } 2>/dev/null ) || continue   # 进程可能刚退出：不要往安装输出里刷 can't open
        case "$cl" in *"$1/"*|*"$1 "*) kill -9 "$pn" 2>/dev/null || true ;; esac
    done
}
vd_unlock() { [ "$(cat "$INSTALL_LOCK/pid" 2>/dev/null)" = "$$" ] || return 0; rm -f "$INSTALL_LOCK/pid" "$INSTALL_LOCK/boot" "$INSTALL_LOCK/phase"; rmdir "$INSTALL_LOCK" 2>/dev/null || true; }
vd_cleanup() { _vrc=$?; set +eu; [ "${VD_IMG_FRESH:-0}" = 1 ] && [ -f "$SYSTEM_IMG" ] && rm -f "$SYSTEM_IMG"; type ui_on_exit >/dev/null 2>&1 && ui_on_exit "$_vrc"; type syncer_off >/dev/null 2>&1 && syncer_off; vd_kill_users "$TMP"; rm -rf "$TMP"; type vd_kindle_back >/dev/null 2>&1 && vd_kindle_back; type vd_awake_restore >/dev/null 2>&1 && vd_awake_restore; type vd_ssh_back >/dev/null 2>&1 && vd_ssh_back; vd_unlock; }
vd_lock_alive() {
    _vlp=$1; _vlb=$2; _vld=$3
    case "$_vlp" in ''|*[!0-9]*) return 1 ;; esac
    [ "$_vlp" != "$$" ] || return 1
    if [ -n "$_vlb" ] && [ "$_vlb" != "$BOOT_ID" ]; then return 1; fi
    kill -0 "$_vlp" 2>/dev/null || return 1
    _vlproc=${VD_PROC_ROOT:-/proc}/$_vlp/cmdline
    if [ -r "$_vlproc" ]; then
        _vl_a0=; _vl_a1=; _vl_n=0; _vl_exact=0; _vl_hit=0
        while IFS= read -r _vl_arg || [ -n "$_vl_arg" ]; do
            [ -n "$_vl_arg" ] || continue
            _vl_n=$((_vl_n + 1))
            [ "$_vl_n" -eq 1 ] && _vl_a0=$_vl_arg
            [ "$_vl_n" -eq 2 ] && _vl_a1=$_vl_arg
            case "$_vl_arg" in
                *bootstrap*|*localupdate*|*auto-update*|*/install.sh|install.sh) _vl_exact=1; _vl_hit=1 ;;
            esac
        done <<EOF
$(tr '\0' '\n' < "$_vlproc" 2>/dev/null || true)
EOF
        if [ "$_vl_hit" -eq 0 ]; then
            case "${_vl_a0##*/}" in
                sh|ash|dash|bash)
                    case "$_vl_n:$_vl_a1" in
                        1:|2:-s|2:--|2:-e|2:-eu) _vl_hit=1 ;;
                    esac ;;
                busybox)
                    [ "$_vl_a1" = sh ] && [ "$_vl_n" -eq 2 ] && _vl_hit=1 ;;
            esac
        fi
        [ "$_vl_hit" -eq 1 ] || return 1
        if [ -n "$(find "$_vld" -maxdepth 0 -mmin +60 2>/dev/null)" ]; then
            [ "$_vl_exact" -eq 1 ] || return 1
        fi
    fi
    return 0
}
if ! mkdir "$INSTALL_LOCK" 2>/dev/null; then
    _lk_try=0
    lp=; lb=
    while [ "$_lk_try" -lt 3 ]; do
        lp=$(cat "$INSTALL_LOCK/pid" 2>/dev/null || true)
        lb=$(cat "$INSTALL_LOCK/boot" 2>/dev/null || true)
        [ -n "$lp" ] && { [ "$BOOT_ID" = "noboot" ] || [ -n "$lb" ]; } && break
        [ -d "$INSTALL_LOCK" ] || break
        _lk_try=$((_lk_try + 1))
        sleep 1
    done
    # 锁在 /mnt/base-us 上，断电后还在：只认本次开机（boot_id 相同）里还活着且确为安装器的持有者；PID 死亡/复用或超龄陈旧锁自动清理
    if [ -n "$lp" ] && { { [ "$BOOT_ID" != "noboot" ] && [ "$lb" = "$BOOT_ID" ] && vd_lock_alive "$lp" "$lb" "$INSTALL_LOCK"; } || { [ "$BOOT_ID" = "noboot" ] && vd_lock_alive "$lp" "" "$INSTALL_LOCK"; }; }; then
        printf '%s\n' "另一个 VeraDroid 安装/更新正在进行（pid $lp），这次不重复安装，请等它完成"; exit 0
    fi
    printf '%s\n' "清理上次中断残留的安装锁（pid ${lp:-unknown}）"
    rm -rf "$INSTALL_LOCK" 2>/dev/null || true
    mkdir "$INSTALL_LOCK" 2>/dev/null || { printf '%s\n' "无法获取安装锁 $INSTALL_LOCK（另一个安装器刚启动？）"; exit 1; }
fi
echo $$ > "$INSTALL_LOCK/pid"; echo "$BOOT_ID" > "$INSTALL_LOCK/boot"
# 安装进行到哪一步（veradroid.sh 看它决定能不能启动）：check / download = 还没动任何东西，可以照常启动；
# wait = 自动更新在等用户离开 Android；replace = 正在停 Android、替换程序和系统，这时不能启动
vd_phase() { echo "$1" > "$INSTALL_LOCK/phase" 2>/dev/null || true; }
vd_phase check
trap 'vd_cleanup' EXIT
trap 'exit 129' HUP; trap 'exit 130' INT; trap 'exit 143' TERM
# 老版本的安装器（用户手里的旧离线包）锁在根目录：它在跑时不同时装，也不搬它正在用的文件
if vd_old_installer && vd_lock_alive "$(cat /mnt/base-us/veradroid-install.lock/pid 2>/dev/null || true)" "" /mnt/base-us/veradroid-install.lock; then printf '%s\n' "另一个 VeraDroid 安装/更新正在进行（pid $(cat /mnt/base-us/veradroid-install.lock/pid 2>/dev/null)），这次不重复安装，请等它完成"; exit 0; fi   # root-legacy
# 根目录里老版本留下的日志 / 标记 / 备份搬进 veradroid/（tidy 块的说明）
vd_root_tidy
# 安装 / 更新期间不让 Kindle 睡、Wi-Fi 不省电（2026-11-14 真机：桌面里点的更新解压到一半设备失联，原因没查明，先把能想到的都堵上）。
# 记下原值，所有退出路径（vd_cleanup，包括 die）都恢复；值读不到就不动。
# lipc 调用最多等 10 秒：Kindle 框架刚起来 / 没起来时 powerd、scanner 可能一直不回，lipc-set-prop 就一直挂着，安装停在
# “正在安装 Android 系统”不动（2026-12-10 PW6 模拟器门禁两次卡 40 分钟，杀掉那个 lipc 进程就接着装完了）。
# 正常返回时不多等（只等 lipc 本身）；计时的子 shell 10 秒后看一眼还在不在，在才杀（不去杀计时的，免得日志里冒出 "Terminated"）。
# 计时的输出必须丢掉，否则 $(vd_lipc lipc-get-prop ...) 会等它 10 秒。
vd_lipc() {
    "$@" & _vl_p=$!
    ( sleep 10; kill -0 "$_vl_p" 2>/dev/null && kill "$_vl_p" 2>/dev/null ) >/dev/null 2>&1 &
    wait "$_vl_p"
}
VD_PSS0=$(vd_lipc lipc-get-prop com.lab126.powerd preventScreenSaver 2>/dev/null || true)
if [ "$VD_PSS0" = 1 ]; then
    ka_o=$(cat /mnt/base-us/veradroid/state/keepawake.orig 2>/dev/null || true)
    case "$ka_o" in 0) VD_PSS0=0 ;; esac
fi
# 被硬杀（SIGKILL）时 EXIT 陷阱不跑，1 会一直留着、电源键进不了屏保（社区报告）：改之前把原值记在 state/keepawake.orig，下次启动时 veradroid.sh 放回
[ "$VD_PSS0" = 0 ] && { mkdir -p /mnt/base-us/veradroid/state && echo 0 > /mnt/base-us/veradroid/state/keepawake.orig; } 2>/dev/null || true
case "$VD_PSS0" in 0) vd_lipc lipc-set-prop -i com.lab126.powerd preventScreenSaver 1 2>/dev/null || true ;; *) VD_PSS0= ;; esac
VD_WPS0=
vd_wifi_awake() { # Wi-Fi 省电关掉（stop.sh 的 wifi_ps_restore 会把它打开，停完 Android 再调一次）
    [ "$(iwconfig wlan0 2>/dev/null | sed -n 's/.*Power Management:\(o[nf]*\).*/\1/p')" = on ] || return 0
    iwconfig wlan0 power off 2>/dev/null && VD_WPS0=on; return 0
}
vd_wifi_awake
# 诊断用的 SSH（documents/VeraDroid-SSH 诊断包的 dropbear，可选、用户自己开的）：安装前在跑，装完不在了就照原样再开一次（实测：
# 桌面里点的更新装完以后 SSH 连不上了，只能到设备上重开）。安装前没开的不碰。
vd_ssh_pids() { ls -l /proc/[0-9]*/exe 2>/dev/null | grep -c -e '-> /var/tmp/veradroid-dropbear' -e '-> /var/tmp/veradroid-ssh/dropbear' || true; }
VD_SSHWAS=$(vd_ssh_pids)
vd_ssh_back() {
    [ "${VD_SSHWAS:-0}" -gt 0 ] 2>/dev/null || return 0
    VD_SSHWAS=0
    [ "$(vd_ssh_pids)" -gt 0 ] 2>/dev/null && return 0
    # 诊断包（docs/ssh-diagnostics.md）或旧的书库脚本 VeraDroidSSH-On.sh（KOReader 的 dropbear，-D 在 $VD/ssh 里）
    for f in /mnt/us/documents/VeraDroid-SSH/VeraDroid-SSH.sh /mnt/us/documents/VeraDroidSSH-On.sh; do
        { [ -f "$f" ] && [ ! -L "$f" ]; } || continue
        vlog "diagnostic ssh was running before the install and is gone: starting it again ($f)"
        ( cd / && VD_SSH_HOLD=0 setsid sh "$f" ) </dev/null >/dev/null 2>&1 &
        break
    done
    return 0
}
vd_awake_restore() {
    # 退出时改回防休眠：直接、同步地调（0.9.87 换成了后台的 vd_lipc，退出 / 被信号打断时没生效，更新后一直不能息屏，群 #433）。
    [ "$VD_PSS0" = 0 ] && lipc-set-prop -i com.lab126.powerd preventScreenSaver 0 2>/dev/null && rm -f /mnt/base-us/veradroid/state/keepawake.orig
    [ "$VD_WPS0" = on ] && iwconfig wlan0 power on 2>/dev/null
    VD_PSS0=; VD_WPS0=; return 0
}
# 拿到锁以后，别的 veradroid-install.<pid> 都是残留：持有锁的只有我们。
# 唯一例外：旧版（无锁）安装器还活着——它的 pid 在本次开机里存在且目录 2 分钟内还在变。
for old_tmp in /mnt/base-us/veradroid/state/install.[0-9]*; do
    [ -d "$old_tmp" ] || continue
    [ "$old_tmp" = "$TMP" ] && continue
    op=${old_tmp##*.}
    case "$op" in *[!0-9]*) continue ;; esac
    if kill -0 "$op" 2>/dev/null && [ -n "$(find "$old_tmp" -mmin -2 2>/dev/null | head -1)" ]; then
        cl=$( { tr '\0' ' ' < /proc/$op/cmdline; } 2>/dev/null || true)
        case "$cl" in *sh*) printf '%s\n' "旧版安装器 pid $op 还在运行，跳过清理 $old_tmp"; continue ;; esac
    fi
    vd_kill_users "$old_tmp"
    show_mb=$(du -sm "$old_tmp" 2>/dev/null | cut -f1)
    printf '%s\n' "清理上次中断留下的临时目录 $old_tmp（${show_mb:-?} MB）"
    rm -rf "/mnt/base-us/veradroid/state/install.$op" 2>/dev/null || true
done

# eips 画不出的字符换掉（老固件没有 ! # $ % ' ; \ ^ ` { } 的字形，碰到就停）：和进度画面的 vp_eg 同一条
# 新固件（5.15 内核：PW6 / Colorsoft / 入门款 2026，pw6-5202 / pw6-517104 / cs-5192 / kt7 模拟器实测）的 eips 只是转接 eips_v2 的外壳，
# 转接时不加引号：行尾的空格丢掉、中间连续的空格压成一个，所以“补空格盖掉上一行更长的尾巴”在这些机器上没用
# （“(last: curl 28)8)”、“VERADROID SETUPoading the installer...”）。有 eips_v2 就直接调它（带引号的整串，空格照画；18x24 的格子和外壳
# 换算的一样：第 3 行 = -x 18 -y 72），调不成或没有就照旧用 eips。vd_eline 行 文字 [补到多少列，默认 46]
vd_eline() { if command -v eips_v2 >/dev/null 2>&1 && eips_v2 text -x 18 -y $(($1 * 24)) "$(printf "%-${3:-46}s" "$2")" >/dev/null 2>&1; then :; elif command -v eips >/dev/null 2>&1; then eips 1 "$1" "$(printf "%-${3:-46}s" "$2")" >/dev/null 2>&1 || true; fi; return 0; }
vd_eg() { sed 's/%/\/100/g; s/#/>/g; s/!/./g; s/;/,/g' | tr -d "\$'\\\\^\`{}"; }
show() {
    printf '%s\n' "$*"
    if [ -n "${VP_ON:-}" ]; then ui_note "$*"; return 0; fi   # 整屏进度画面在：写进画面的说明行，不用 eips 盖上去
    [ -n "${UI_AUTO:-}" ] && return 0                           # 自动更新：用户在看书，不往屏幕上写字（状态文件里有）
    if command -v eips >/dev/null 2>&1; then
        # eips 没有中文字形：中文字节画出来是乱码，叠在上一行没擦掉的尾巴上（legacy 的 Oasis 3 用户照片）。只画英文：
        # “English / 中文”取斜杠前一半，否则去掉非 ASCII；剩下不到 4 个字母、也没有百分比的（纯中文的提示）不画。补空格到 60 列。
        sa_=$*; [ "${VP_LANG:-$(vp_lang)}" = en ] && sa_=$(vp_tr "$*")   # 英文界面：先翻成英文，eips 就能整句画出来
        case "$sa_" in *" / "*) se=${sa_%% / *} ;; *) se=$sa_ ;; esac
        se=$(printf '%s' "$se" | tr -cd ' -~' | cut -c1-60); case "$se" in -*) se=" $se" ;; esac   # 行首的 - 会被 eips 当成参数
        if [ "$(printf '%s' "$se" | tr -cd 'A-Za-z' | wc -c)" -ge 4 ] || case "$se" in *%*) true ;; *) false ;; esac; then
            vd_eline 3 "$(printf '%s' "$se" | vd_eg)" 60
        fi
    fi
}
progress_line() { # pct label
    if [ -n "${VP_ON:-}" ] || [ -n "${UI_AUTO:-}" ]; then vp_progress "$1" "$2 · 已用 $(vp_elapsed)" "${VP_L2:-}"; return 0; fi
    pct=$1
    [ "$pct" -lt 0 ] 2>/dev/null && pct=0
    [ "$pct" -gt 100 ] 2>/dev/null && pct=100
    fill=$((pct / 5))
    empty=$((20 - fill))
    bar=$(printf '%*s' "$fill" '' | tr ' ' '#')
    pad=$(printf '%*s' "$empty" '' | tr ' ' '-')
    show "$2 ${pct}% [${bar}${pad}]"
}
# SPDX-License-Identifier: GPL-3.0-or-later
# BEGIN vd_progress
# “方块”风格的进度画面（安装器、开机画面、回到 Kindle 共用；docs/progress-ui.md）。同一份代码在 cloud/static/bootstrap.sh 里
# 也有一份（# BEGIN vd_progress … # END vd_progress 之间，两份必须一样：tools/sync-progress.sh 从这里拷过去）。
# 白底；双线黑框 + 右下实心投影的标题框；黑底白字标题条；英文小字在中文粗体标题上面；方块进度条（一排方格，完成的涂黑）；粗体数字。
# 用 FBInk 命令行画（-k 画矩形、-t 用 Kindle 自带的 TTF 写字、-s 局部刷新）；没有能用的 FBInk（或它的刷新被驱动拒绝，
# Scribe 上 FBInk 不认识的机型）就退回 eips 一行行写字。墨水屏每刷一次都看得见：只在有变化时刷，
# 方格只补新涂黑的那几格，文字至少 5 秒才刷一次（vp_progress 的节流），整屏闪刷只在画面第一次出现时一次。
# 写给 VeraHome 看的状态文件（VP_STATUS，KEY=value，一行一个，先写 .tmp 再 mv）最多一秒一次。
# 本文件要在 set -eu 下也能用：变量都带默认值，失败的命令都不让它返回非 0。
VP_FB=; VP_MODE=none; VP_W=0; VP_H=0; VP_REF=0; VP_ON=; VP_STATUS=${VP_STATUS:-}
VP_TITLE="VeraDroid"; VP_CAPS="VERADROID"; VP_SUB=""; VP_FOOT=""; VP_STEPS=""; VP_CUR=""; VP_CUR_LABEL=""
VP_T0=$(date +%s); VP_ST0=$VP_T0; VP_LASTDRAW=0; VP_LASTST=0; VP_CELLS=-1; VP_PCT=-1; VP_L1=""; VP_L2=""; VP_DL1=""; VP_DL2=""; VP_KV=""
VP_N=20     # 方格数
vp_log() { :; }
vp_label() {
    case "$1" in
        net) echo "检查网络" ;; dl) echo "下载安装包" ;; copy) echo "读取离线包" ;; verify) echo "校验安装包" ;;
        backup) echo "备份书库" ;; disk) echo "建系统盘" ;; unpack) echo "解压安装包" ;; install) echo "安装系统" ;; boot) echo "首次开机" ;;
        kindle) echo "恢复 Kindle 界面" ;; android) echo "启动 Android" ;; apps) echo "优化应用" ;; *) echo "$1" ;;
    esac
}
vp_caps() {
    case "$1" in
        net) echo "NETWORK CHECK" ;; dl) echo "DOWNLOAD" ;; copy) echo "OFFLINE PACKAGE" ;; verify) echo "VERIFY" ;;
        backup) echo "BACKUP" ;; disk) echo "SYSTEM DISK" ;; unpack) echo "UNPACK" ;; install) echo "INSTALL" ;; boot) echo "FIRST BOOT" ;;
        kindle) echo "BACK TO KINDLE" ;; android) echo "STARTING ANDROID" ;; apps) echo "OPTIMIZING APPS" ;; *) echo "" ;;
    esac
}
# 状态文件里的 state（VeraHome 按它显示步骤）
vp_state() {
    case "$1" in net) echo checking ;; dl|copy) echo downloading ;; verify) echo verifying ;; unpack) echo unpacking ;;
        backup|disk|install) echo installing ;; boot) echo booting ;; *) echo "$1" ;; esac
}
vp_now() { date +%s; }
vp_mmss() { s=${1:-0}; [ "$s" -ge 0 ] 2>/dev/null || s=0; if [ "$s" -ge 3600 ]; then printf '%d:%02d:%02d' $((s / 3600)) $((s % 3600 / 60)) $((s % 60)); else printf '%d:%02d' $((s / 60)) $((s % 60)); fi; }
vp_mb() { b=${1:-0}; printf '%d.%d' $((b / 1048576)) $(( (b % 1048576) * 10 / 1048576 )); }
vp_rate() { b=${1:-0}; if [ "$b" -ge 1048576 ]; then echo "$(vp_mb "$b") MB/s"; else echo "$((b / 1024)) KB/s"; fi; }

# ---- 字体 / FBInk ----
vp_font() { for f in "$@"; do [ -f "$f" ] && { echo "$f"; return 0; }; done; echo ""; }
VPF=/usr/java/lib/fonts
VP_FZB=$(vp_font $VPF/STHeitiBold.ttf $VPF/STHeitiMedium.ttf "${VD:-/mnt/base-us/veradroid}/fonts/DroidSansFallback.ttf")
VP_FZR=$(vp_font $VPF/STHeitiMedium.ttf $VPF/STHeitiBold.ttf "${VD:-/mnt/base-us/veradroid}/fonts/DroidSansFallback.ttf")
VP_FEN=$(vp_font $VPF/Amazon-Ember-Bold.ttf $VPF/AmazonEmberBold-Bold.ttf $VPF/Amazon-Ember-Medium.ttf)
[ -n "$VP_FEN" ] || VP_FEN=$VP_FZB
VP_FTITLE=$(vp_font $VPF/STSongMedium.ttf $VPF/STSong.ttf $VPF/Bookerly-Regular.ttf "$VP_FZB")
# 找一个能跑的 FBInk：每个候选真的跑一次 -e（KT6 上越狱自带的那个会段错误）。$@ = 额外的候选（放在前面）
vp_fb_find() {
    for f in "$@" "${VD:-/mnt/base-us/veradroid}/bin/fbink" /mnt/us/libkh/bin/fbink /mnt/us/koreader/fbink /usr/bin/fbink /usr/local/bin/fbink; do
        [ -n "$f" ] && [ -x "$f" ] || continue
        # 花括号外面再丢一次 stderr：候选段错误时 “Segmentation fault” 是 sh 自己打的，会混进安装日志
        vf_rc=0; { e=$("$f" -e); } 2>/dev/null || vf_rc=$?
        [ $vf_rc -lt 128 ] || vp_log "progress: $f crashed (rc $vf_rc), skipped"
        [ $vf_rc = 0 ] || continue
        w=$(printf '%s' "$e" | tr ';' '\n' | sed -n 's/^viewWidth=//p' | head -1)
        h=$(printf '%s' "$e" | tr ';' '\n' | sed -n 's/^viewHeight=//p' | head -1)
        [ "${w:-0}" -gt 300 ] 2>/dev/null && [ "${h:-0}" -gt 300 ] 2>/dev/null || continue
        VP_FB=$f; VP_W=$w; VP_H=$h
        return 0
    done
    return 1
}
vp_sc() { echo $(( $1 * VP_W / 1272 )); }
# vp_pick 中文 英文 日文：宿主有 vd_lang（settings.conf 的 VD_LANG）时按语言挑；没设语言（auto）或安装器里（没有 vd_lang）= 中文，
# 安装器的 vp_t 再按 vp_tab 翻（docs/i18n.md 2.6）
vp_pick() { case "$(vd_lang 2>/dev/null)" in en) printf '%s' "$2" ;; ja) printf '%s' "$3" ;; *) printf '%s' "$1" ;; esac; }
vp_r() { "$VP_FB" -q -b -B "$5" -k "top=$2,left=$1,width=$3,height=$4" >/dev/null 2>&1 || true; }   # x y w h BLACK|WHITE
# x y w h px font fg bg center(0/1) text：先用背景色清掉这块，再写字（可以多行）
vp_t() {
    vp_r "$1" "$2" "$3" "$4" "$8"
    [ -n "${10:-}" ] && [ -n "$6" ] || return 0
    m=; [ "$9" = 1 ] && m=-m
    "$VP_FB" -q -b $m -C "$7" -B "$8" -O -t "regular=$6,px=$5,top=$2,bottom=$((VP_H - $2 - $4)),left=$1,right=$((VP_W - $1 - $3))" "$(vp_tr "${10}")" >/dev/null 2>&1 || true
}
# ---- 屏幕文字的语言（docs/i18n.md 2.6）：画字（vp_t / vp_eips）时按中文原文查 vp_tab，换成英文 / 日文；日志照旧中文 ----
# 语言：环境变量 VD_LANG > settings.conf 的 VD_LANG > 宿主写的副本 veradroid/state/lang；
# 都没有或是 auto（新装、没选过语言）= 跟 Kindle 自己的语言（/var/local/system/locale 的 LANG=xx_YY）：日文 → 日文，中文 → 中文，其它 → 英文；读不到 = 中文，和原来一样
vp_lang() {
    vl_=${VD_LANG:-}
    [ -n "$vl_" ] || vl_=$(sed -n 's/^VD_LANG=//p' "${SYS:-/mnt/base-us/system/veradroid}/settings.conf" 2>/dev/null | tail -1)
    [ -n "$vl_" ] || vl_=$(head -c 8 "${VD_TOP:-/mnt/base-us}/veradroid/state/lang" 2>/dev/null)
    vl_=$(printf '%s' "$vl_" | tr -d ' \t\r\n')
    case "$vl_" in en|ja|zh) echo "$vl_"; return 0 ;; esac
    vk_=$(sed -n 's/^[A-Z_]*LANG=//p;s/^LC_ALL=//p' "${VP_KLOCALE:-/var/local/system/locale}" 2>/dev/null | head -1 | tr -d ' "\r')
    case "$vk_" in ja*) echo ja ;; zh*|'') echo zh ;; [a-z][a-z]*) echo en ;; *) echo zh ;; esac
}
# vp_tr 文字：逐行查表（整行相同，或者按 {0} {1} 句式），查不到原样。日文缺的用英文。
vp_tr() {
    [ -n "${VP_LANG:-}" ] || VP_LANG=$(vp_lang)
    if [ "$VP_LANG" = zh ]; then printf '%s' "$1"; return 0; fi
    case "$1" in *[!\ -~]*) ;; *) printf '%s' "$1"; return 0 ;; esac
    { vp_tab; printf '\001\n%s' "$1"; } | awk -v L="$VP_LANG" '
        function tr1(s,    i, k, v, n, f, p, pos, ok, vals, j, out, rest, q, a, b) {
            if (s in X) return X[s]
            for (i = 1; i <= np; i++) {
                k = PK[i]; n = split(k, f, /\{[0-9]\}/)
                # 句式以变量开头时 f[1] 是空串：BusyBox awk 的 index(s, "") 返回 0（mawk、macOS 的 awk 返回 1），不加这个判断
                # Kindle 上所有 “{0} …” 句式都匹配不上，英文 / 日文界面里 “解压安装包 · 完成”“x / y MB · 已用 1:26” 一直是中文
                if (f[1] != "" && index(s, f[1]) != 1) continue
                pos = length(f[1]) + 1; ok = 1
                for (j = 2; j <= n; j++) {
                    rest = substr(s, pos)
                    if (j == n) { if (f[j] == "") { vals[j - 1] = rest; pos = length(s) + 1; break }
                                  if (length(rest) <= length(f[j]) || substr(rest, length(rest) - length(f[j]) + 1) != f[j]) { ok = 0; break }
                                  vals[j - 1] = substr(rest, 1, length(rest) - length(f[j])); pos = length(s) + 1; break }
                    q = index(rest, f[j]); if (q <= 1) { ok = 0; break }
                    vals[j - 1] = substr(rest, 1, q - 1); pos += q - 1 + length(f[j])
                }
                if (!ok) continue
                out = PV[i]; j = 0
                while (match(out, /\{[0-9]\}/)) { v = substr(out, RSTART + 1, 1) + 1; a = substr(out, 1, RSTART - 1); b = substr(out, RSTART + RLENGTH); out = a tr1(vals[v]) b }
                return out
            }
            return s
        }
        BEGIN { FS = "\t" }
        !body && $0 == "\001" { body = 1; next }
        !body { if ($0 ~ /^#/ || NF < 2) next; v = (L == "ja" && NF >= 3 && $3 != "") ? $3 : $2
                if ($1 ~ /\{[0-9]\}/) { np++; PK[np] = $1; PV[np] = v } else X[$1] = v; next }
        { lines[++nl] = $0 }
        END { for (i = 1; i <= nl; i++) { printf "%s", tr1(lines[i]); if (i < nl) printf "\n" } }'
}
# 屏幕文字的译文表：中文原文<TAB>English<TAB>日本語（{0} {1} 是变量，具体的句式放在笼统的前面）。由 tools/i18n 维护，docs/i18n.md
vp_tab() {
    cat <<'VP_TAB_END'
# BEGIN vp_tab
# == 进度画面：标题、副标题、页脚、框里的固定字 ==
正在安装 VeraDroid	Installing VeraDroid	VeraDroid をインストール中
正在更新 VeraDroid	Updating VeraDroid	VeraDroid を更新中
VeraDroid 更新	VeraDroid update	VeraDroid の更新
Kindle {0} · 固件 {1} · 安装期间别关机、别拔电	Kindle {0} · Firmware {1} · Don't power off or unplug during install	Kindle {0} · ファームウェア {1} · インストール中は電源を切らないでください
Kindle {0} · 更新期间别关机、别拔电	Kindle {0} · Don't power off or unplug during the update	Kindle {0} · 更新中は電源を切らないでください
Kindle  · 更新期间别关机、别拔电	Kindle · Don't power off or unplug during the update	Kindle · 更新中は電源を切らないでください
日志：veradroid/logs/install.log ｜ 一步卡住超过 15 分钟：长按电源键重启 Kindle，再点一次安装（书和设置不会丢）	Log: veradroid/logs/install.log | Stuck on one step for 15+ min: hold the power button to restart the Kindle, then tap install again (books and settings are kept)	ログ：veradroid/logs/install.log ｜ 1 つの手順で 15 分以上止まったら、電源ボタン長押しで Kindle を再起動し、もう一度インストールしてください（本と設定は消えません）
装完会自动回到 Android；书、应用和账号都保留	Android reopens when done; books, apps and accounts are kept	完了後は自動で Android に戻ります。本・アプリ・アカウントはそのままです
步骤	Steps	手順
请稍候	Please wait	お待ちください
第 {0} 步 / 共 {1} 步	Step {0} of {1}	手順 {0} / {1}
没有完成 · 代码 {0}	Not completed · Code {0}	未完了 · コード {0}
# == 步骤名（vp_label） ==
检查网络	Check network	ネットワーク確認
下载安装包	Download package	パッケージのダウンロード
读取离线包	Read offline package	オフラインパッケージの読み込み
校验安装包	Verify package	パッケージの検証
备份书库	Back up library	ライブラリのバックアップ
建系统盘	Create system disk	システムディスク作成
解压安装包	Unpack package	パッケージの展開
安装系统	Install system	システムのインストール
首次开机	First boot	初回起動
恢复 Kindle 界面	Restore Kindle UI	Kindle 画面の復帰
启动 Android	Start Android	Android の起動
优化应用	Optimize apps	アプリの最適化
# == 网络检查 ==
正在检查网络…	Checking the network…	ネットワークを確認しています…
Wi-Fi → 域名解析 → 服务器	Wi-Fi → DNS → Server	Wi-Fi → DNS → サーバー
网络正常，开始下载	Network OK, starting download	ネットワーク正常、ダウンロードを開始します
网络有问题	Network problem	ネットワークに問題があります
■ Wi-Fi　■ 域名解析　■ 服务器	■ Wi-Fi　■ DNS　■ Server	■ Wi-Fi　■ DNS　■ サーバー
■ Wi-Fi　■ 域名解析　■ 服务器　■ 速度 {0}（正常）	■ Wi-Fi　■ DNS　■ Server　■ Speed {0} (OK)	■ Wi-Fi　■ DNS　■ サーバー　■ 速度 {0}（正常）
■ Wi-Fi　■ 域名解析　■ 服务器　□ 速度 {0}（很慢）	■ Wi-Fi　■ DNS　■ Server　□ Speed {0} (very slow)	■ Wi-Fi　■ DNS　■ サーバー　□ 速度 {0}（とても遅い）
■ Wi-Fi 已连接（{0}）	■ Wi-Fi connected ({0})	■ Wi-Fi 接続済み（{0}）
□ Wi-Fi 没有连上	□ Wi-Fi not connected	□ Wi-Fi 未接続
□ Wi-Fi 没有连上（{0}）	□ Wi-Fi not connected ({0})	□ Wi-Fi 未接続（{0}）
□ 域名解析失败：{0}	□ DNS lookup failed: {0}	□ DNS 解決に失敗：{0}
■ 域名解析：不需要（直接用 IP）	■ DNS: not needed (using IP)	■ DNS：不要（IP を直接使用）
■ 域名解析 {0}（{1} 秒）	■ DNS {0} ({1} s)	■ DNS {0}（{1} 秒）
■ 服务器能连上（{0} 秒）	■ Server reachable ({0} s)	■ サーバー接続 OK（{0} 秒）
□ 连上了服务器（{0} 秒），但安全连接（TLS）握手 20 秒没完成	□ Connected to server ({0} s), but the TLS handshake didn't finish in 20 s	□ サーバーに接続（{0} 秒）、TLS ハンドシェイクが 20 秒で完了しません
□ 服务器 10 秒连不上（连接超时）	□ Server unreachable for 10 s (connect timeout)	□ 10 秒間サーバーに接続できません（タイムアウト）
□ 服务器 20 秒没有回应（网络太慢）	□ No server response in 20 s (network too slow)	□ 20 秒間サーバーの応答なし（ネットワークが遅すぎます）
□ 连接被拒绝 / 被拦截（curl 7）	□ Connection refused / blocked (curl 7)	□ 接続拒否 / ブロック（curl 7）
□ 安全连接（TLS）失败：Kindle 的时间不对（{0}）	□ TLS failed: the Kindle's clock is wrong ({0})	□ TLS 失敗：Kindle の時刻が正しくありません（{0}）
□ 安全连接（TLS）失败（curl {0}）	□ TLS failed (curl {0})	□ TLS 失敗（curl {0}）
□ 服务器在维护（HTTP {0}）	□ Server under maintenance (HTTP {0})	□ サーバーメンテナンス中（HTTP {0}）
□ 连不上服务器（curl {0}）	□ Cannot reach server (curl {0})	□ サーバーに接続できません（curl {0}）
没连 Wi-Fi：请在 Kindle 的设置里连上 Wi-Fi 再试	No Wi-Fi: connect to Wi-Fi in Kindle settings and try again	Wi-Fi 未接続：Kindle の設定で Wi-Fi に接続してから再試行してください
Wi-Fi 连上了，但上不了网（域名解析失败）：换个 Wi-Fi，或在 network.conf 里设 VD_DNS / VD_IP	Wi-Fi is connected but there's no internet (DNS failed): try another Wi-Fi, or set VD_DNS / VD_IP in network.conf	Wi-Fi は接続済みですがインターネットにつながりません（DNS 失敗）：別の Wi-Fi を使うか、network.conf で VD_DNS / VD_IP を設定してください
换个网络，或改用离线整包 {0}（官网下载，电脑拷进 documents）	try another network, or use the offline package {0} (download from the website, copy into documents from a computer)	別のネットワークを使うか、オフラインパッケージ {0} を使ってください（公式サイトからダウンロードし、パソコンから documents にコピー）
HTTPS 握手卡住（常见于网络干扰 HTTPS）。不是机器的问题：换个网络，或改用离线整包 {0}（官网下载，电脑拷进 documents）	HTTPS handshake stalled (the network often interferes with HTTPS). Not a device problem: try another network, or use the offline package {0} (download from the website, copy into documents from a computer)	HTTPS ハンドシェイクが止まりました（ネットワークが HTTPS を妨害している場合によく起きます）。端末の問題ではありません：別のネットワークを使うか、オフラインパッケージ {0} を使ってください（公式サイトからダウンロードし、パソコンから documents にコピー）
连不上 VeraDroid 服务器（连接超时：被拦了或网络太差）。不是机器的问题：换个网络，或改用离线整包 {0}（官网下载，电脑拷进 documents）	Cannot reach the VeraDroid server (timed out: blocked or poor network). Not a device problem: try another network, or use the offline package {0} (download from the website, copy into documents from a computer)	VeraDroid サーバーに接続できません（タイムアウト：ブロックされたかネットワーク不良）。端末の問題ではありません：別のネットワークを使うか、オフラインパッケージ {0} を使ってください（公式サイトからダウンロードし、パソコンから documents にコピー）
网络太慢，服务器 20 秒没有回应。不是机器的问题：换个网络，或改用离线整包 {0}（官网下载，电脑拷进 documents）	Network too slow, no server response in 20 s. Not a device problem: try another network, or use the offline package {0} (download from the website, copy into documents from a computer)	ネットワークが遅すぎ、サーバーが 20 秒応答しません。端末の問題ではありません：別のネットワークを使うか、オフラインパッケージ {0} を使ってください（公式サイトからダウンロードし、パソコンから documents にコピー）
连不上 VeraDroid 服务器（连接被拒绝或被拦截）。不是机器的问题：换个网络，或改用离线整包 {0}（官网下载，电脑拷进 documents）	Cannot reach the VeraDroid server (refused or blocked). Not a device problem: try another network, or use the offline package {0} (download from the website, copy into documents from a computer)	VeraDroid サーバーに接続できません（拒否またはブロック）。端末の問題ではありません：別のネットワークを使うか、オフラインパッケージ {0} を使ってください（公式サイトからダウンロードし、パソコンから documents にコピー）
Kindle 的日期时间不对，HTTPS 证书全部校验失败：在 Kindle 设置里改对日期时间，再点一次	The Kindle's date and time are wrong, so all HTTPS certificates fail: fix the date and time in Kindle settings, then tap again	Kindle の日付と時刻が正しくないため、HTTPS 証明書の検証がすべて失敗します：Kindle の設定で日時を直してから、もう一度タップしてください
HTTPS 连接失败（网络在拦截或篡改 HTTPS）。不是机器的问题：换个网络，或改用离线整包 {0}（官网下载，电脑拷进 documents）	HTTPS connection failed (the network is blocking or altering HTTPS). Not a device problem: try another network, or use the offline package {0} (download from the website, copy into documents from a computer)	HTTPS 接続に失敗しました（ネットワークが HTTPS をブロックまたは改ざんしています）。端末の問題ではありません：別のネットワークを使うか、オフラインパッケージ {0} を使ってください（公式サイトからダウンロードし、パソコンから documents にコピー）
VeraDroid 服务器暂时不可用（HTTP {0}）：过一会儿再试，或改用离线整包 {1}	The VeraDroid server is temporarily unavailable (HTTP {0}): try again later, or use the offline package {1}	VeraDroid サーバーは一時的に利用できません（HTTP {0}）：しばらくしてから再試行するか、オフラインパッケージ {1} を使ってください
连不上 VeraDroid 服务器（可能被墙或服务器维护）。不是机器的问题：换个网络，或改用离线整包 {0}（官网下载，电脑拷进 documents）	Cannot reach the VeraDroid server (possibly blocked, or under maintenance). Not a device problem: try another network, or use the offline package {0} (download from the website, copy into documents from a computer)	VeraDroid サーバーに接続できません（ブロックまたはメンテナンス中の可能性）。端末の問題ではありません：別のネットワークを使うか、オフラインパッケージ {0} を使ってください（公式サイトからダウンロードし、パソコンから documents にコピー）
# 网络诊断（写给桌面的状态文件）
正在检查 Wi-Fi、域名解析、服务器…	Checking Wi-Fi, DNS and server…	Wi-Fi・DNS・サーバーを確認しています…
没连 Wi-Fi	No Wi-Fi	Wi-Fi 未接続
上不了网（域名解析失败）	No internet (DNS failed)	インターネット接続なし（DNS 失敗）
服务器连不上	Server unreachable	サーバーに接続できません
正在测下载速度（用真实的安装包下 6 秒）…	Testing download speed (6 s with the real package)…	ダウンロード速度を測定しています（実際のパッケージで 6 秒）…
服务器连得上，但查不到安装包	Server reachable, but no package info found	サーバーには接続できますが、パッケージ情報が見つかりません
□ 查不到安装包信息	□ No package info found	□ パッケージ情報が見つかりません
网络正常	Network OK	ネットワーク正常
网络慢	Network slow	ネットワークが遅い
网络很慢	Network very slow	ネットワークがとても遅い
■ 速度 {0}（整包约 {1} 分钟）	■ Speed {0} (full package about {1} min)	■ 速度 {0}（パッケージ全体で約 {1} 分）
□ 速度 {0}（整包约 {1} 分钟）	□ Speed {0} (full package about {1} min)	□ 速度 {0}（パッケージ全体で約 {1} 分）
□ 速度 {0}（太慢：建议换网络或用离线整包）	□ Speed {0} (too slow: try another network or the offline package)	□ 速度 {0}（遅すぎます：別のネットワークかオフラインパッケージをおすすめします）
不是机器的问题：可以换个网络，或改用离线整包（官网下载，电脑拷进 Kindle）	Not a device problem: try another network, or use the offline package (download from the website, copy to the Kindle from a computer)	端末の問題ではありません：別のネットワークを使うか、オフラインパッケージを使ってください（公式サイトからダウンロードし、パソコンから Kindle にコピー）
# == 下载 ==
连接服务器…	Connecting to server…	サーバーに接続しています…
正在连接更新服务器…	Connecting to the update server…	アップデートサーバーに接続しています…
查询最新 VeraDroid 安装包…	Looking up the latest VeraDroid package…	最新の VeraDroid パッケージを確認しています…
正在下载 VeraDroid {0}（约 {1} MB）…	Downloading VeraDroid {0} (about {1} MB)…	VeraDroid {0} をダウンロードしています（約 {1} MB）…
网络卡住了：{0} 秒没有收到数据，会自动重试（下好的部分不会丢）。	Network stalled: no data for {0} s, will retry automatically (downloaded parts are kept).	ネットワークが止まっています：{0} 秒間データが届きません。自動で再試行します（ダウンロード済みの部分は消えません）。
这是网络的问题，不是机器的问题。	This is a network problem, not a device problem.	ネットワークの問題で、端末の問題ではありません。
预计还要 {0} 分钟	about {0} min left	残り約 {0} 分
剩余时间要等网速恢复才算得出	time left unknown until the speed recovers	残り時間は速度が戻るまで計算できません
网络很慢：预计还要 {0} 分钟。不是机器的问题；	Network very slow: about {0} min left. Not a device problem;	ネットワークがとても遅い：残り約 {0} 分。端末の問題ではありません。
网络很慢：剩余时间要等网速恢复才算得出。不是机器的问题；	Network very slow: time left unknown until the speed recovers. Not a device problem;	ネットワークがとても遅い：残り時間は速度が戻るまで計算できません。端末の問題ではありません。
可以换个网络，或改用离线整包（官网下载，电脑拷进 Kindle）。	try another network, or use the offline package (download from the website, copy to the Kindle from a computer).	別のネットワークを使うか、オフラインパッケージを使ってください（公式サイトからダウンロードし、パソコンから Kindle にコピー）。
网络断了 / 卡住了，正在重试（{0}）…	Network dropped or stalled, retrying ({0})…	ネットワークが切れたか止まりました。再試行しています（{0}）…
网络断了 / 卡住了，正在重试（{0}），下好的部分不会丢…	Network dropped or stalled, retrying ({0}); downloaded parts are kept…	ネットワークが切れたか止まりました。再試行しています（{0}）。ダウンロード済みの部分は消えません…
Downloading / 下载中 {0} MB {1} KB/s	Downloading {0} MB {1} KB/s	ダウンロード中 {0} MB {1} KB/s
下载中 {0} MB {1} KB/s	Downloading {0} MB {1} KB/s	ダウンロード中 {0} MB {1} KB/s
下载中	Downloading	ダウンロード中
下载完成	Download complete	ダウンロード完了
离线包	Offline package	オフラインパッケージ
安装包就绪	Package ready	パッケージ準備完了
解压	Unpacking	展開
启动	Starting	起動
# 增量更新
增量更新：读取更新清单	Incremental update: reading the update list	差分アップデート：更新リストを読み込み中
增量更新：核对本机已有的文件	Incremental update: checking files already on this device	差分アップデート：端末内の既存ファイルを確認中
只下载有变化的部分；系统镜像较大，要一两分钟	Only changed parts are downloaded; the system image is large and takes a minute or two	変更部分だけをダウンロードします。システムイメージは大きいので 1〜2 分かかります
增量更新：组装新版本	Incremental update: assembling the new version	差分アップデート：新しいバージョンを組み立て中
只用核对过的文件	Using verified files only	確認済みのファイルだけを使います
增量更新：组装新的系统镜像	Incremental update: assembling the new system image	差分アップデート：新しいシステムイメージを組み立て中
用本机已有的文件；不对就下载整个镜像	Using files already on this device; downloads the whole image if they don't match	端末内の既存ファイルを使います。合わなければイメージ全体をダウンロードします
增量更新 {0}：{1}（{2} MB）	Incremental update {0}: {1} ({2} MB)	差分アップデート {0}：{1}（{2} MB）
系统镜像的变化	System image changes	システムイメージの変更分
系统镜像	System image	システムイメージ
系统文件	System files	システムファイル
系统镜像（{0} MB）	System image ({0} MB)	システムイメージ（{0} MB）
增量补丁 {0} → {1}	Incremental patch {0} → {1}	差分パッチ {0} → {1}
发现增量补丁 {0} -> {1}（约 {2} bytes）	Found incremental patch {0} -> {1} (about {2} bytes)	差分パッチ {0} -> {1} が見つかりました（約 {2} bytes）
增量更新完成：{0}	Incremental update complete: {0}	差分アップデート完了：{0}
增量补丁不可用/失败，回退整包	Incremental patch unavailable or failed, using the full package	差分パッチが使えないか失敗したため、パッケージ全体に切り替えます
补丁包没装上，改用下面的方式更新	Patch not applied, updating another way	パッチを適用できなかったため、別の方法で更新します
增量更新：只下载了 {0} MB（整包 {1} MB）	Incremental update: downloaded only {0} MB (full package {1} MB)	差分アップデート：ダウンロードは {0} MB のみ（パッケージ全体は {1} MB）
增量更新：只需下载 {0} MB，已经下完	Incremental update: only {0} MB needed, download finished	差分アップデート：必要なのは {0} MB のみ、ダウンロード完了
新版本已下好：回到 Kindle 或息屏后自动安装	Update downloaded: it installs once you go back to Kindle or the screen turns off	アップデートはダウンロード済み：Kindle に戻るか画面が消えると自動でインストールします
网络断了，等它恢复后接着下，下好的部分不会丢…	Network is down: the download continues when it is back, nothing downloaded is lost…	ネットワークが切れました。復帰したら続きをダウンロードします（ダウンロード済みの分は残ります）…
# 系统盘扩容
系统盘空间不够，先扩大到 {0} MB	System disk is too small, expanding to {0} MB first	システムディスクの容量不足のため、先に {0} MB へ拡張します
在线扩大，不用停 Android，几秒钟	Expands online without stopping Android, takes a few seconds	Android を止めずに拡張します（数秒）
# == 离线包、校验、解压 ==
VeraDroid {0} 离线整包	VeraDroid {0} offline package	VeraDroid {0} オフラインパッケージ
使用离线整包 VeraDroid {0}…	Using the offline package VeraDroid {0}…	オフラインパッケージ VeraDroid {0} を使います…
从 documents 里的离线包读出来，不用联网	Reading the offline package from documents, no network needed	documents のオフラインパッケージから読み込みます（ネットワーク不要）
注意：这个离线包是 {0}，官网已经有 {1}。装完以后可以在面板里“检查更新”升到 {2}	Note: this offline package is {0}; the website already has {1}. After installing, use "Check for updates" in the panel to upgrade to {2}	注意：このオフラインパッケージは {0} で、公式サイトにはすでに {1} があります。インストール後、パネルの「アップデートを確認」で {2} に更新できます
这个离线安装包（{0}）比已装的版本（{1}）旧，没有安装，直接启动已装的版本	This offline package ({0}) is older than the installed version ({1}); not installed, starting the installed version	このオフラインパッケージ（{0}）はインストール済みのバージョン（{1}）より古いため、インストールせずにインストール済みのバージョンを起動します
要更新请到官网下载最新的离线包，删掉 documents 里旧的 veradroid-legacy-{0}.tar.gz	To update, download the latest offline package from the website and delete the old veradroid-legacy-{0}.tar.gz in documents	更新するには公式サイトから最新のオフラインパッケージをダウンロードし、documents 内の古い veradroid-legacy-{0}.tar.gz を削除してください
核对下载的文件和服务器上的一模一样	Checking that the download matches the server exactly	ダウンロードしたファイルがサーバー上のものと一致するか確認しています
核对下载的文件	Checking the download	ダウンロードしたファイルを確認しています
正在校验 SHA-256…	Verifying SHA-256…	SHA-256 を検証しています…
SHA-256（第二次）	SHA-256 (second try)	SHA-256（2 回目）
文件校验没通过：下载的文件损坏，正在重新下载…	Verification failed: the download is corrupted, downloading again…	検証に失敗：ダウンロードしたファイルが壊れています。再ダウンロードしています…
这是网络传输出错，不是机器的问题	This is a network transfer error, not a device problem	ネットワーク転送のエラーで、端末の問題ではありません
文件校验没通过，正在从主站重新下载…	Verification failed, downloading again from the main server…	検証に失敗したため、メインサーバーから再ダウンロードしています…
把安装包解开（不动书和应用）	Unpacking the package (books and apps untouched)	パッケージを展開しています（本とアプリはそのまま）
正在解压安装包…	Unpacking the package…	パッケージを展開しています…
# == 系统盘 ==
创建 {0} 系统盘（{1} MB）	Creating {0} system disk ({1} MB)	{0} システムディスクを作成（{1} MB）
创建 {0} 系统盘（{1} MB）…	Creating {0} system disk ({1} MB)…	{0} システムディスクを作成しています（{1} MB）…
只在第一次安装时做；存储慢的机器要几分钟	Only on the first install; takes a few minutes on slow storage	初回インストール時のみ。ストレージが遅い機種では数分かかります
正在创建 {0} MB 系统镜像（老机型写入较慢，约需 3–6 分钟，请勿断电或重启）…	Creating a {0} MB system image (older models write slowly, about 3–6 min; don't power off or restart)…	{0} MB のシステムイメージを作成しています（旧機種は書き込みが遅く約 3〜6 分。電源を切ったり再起動したりしないでください）…
把以前的书和账号搬回系统盘…	Moving previous books and accounts back to the system disk…	以前の本とアカウントをシステムディスクに戻しています…
已清理上次留下的残留空间 {0} MB	Freed {0} MB left over from last time	前回の残りを整理し {0} MB 空けました
# == 备份 ==
备份设置和书（约 {0} MB）	Backing up settings and books (about {0} MB)	設定と本をバックアップ（約 {0} MB）
备份设置和阅读进度（约 {0} MB）	Backing up settings and reading progress (about {0} MB)	設定と読書の進み具合をバックアップ（約 {0} MB）
书和设置打一个备份包（约 {0} MB）	Packing books and settings into a backup (about {0} MB)	本と設定を 1 つのバックアップにまとめています（約 {0} MB）
设置、阅读进度和 {0} MB 以内的书；只在本机，装完核对书库	Settings, reading progress and books up to {0} MB; kept on this device, library checked after install	設定・読書の進み具合・{0} MB までの本。この端末内だけに保存し、インストール後にライブラリを確認します
设置、阅读进度和一部分书（另 {0} 个大文件不动、不备份）；装完核对书库	Settings, reading progress and some books ({0} large files left as is, not backed up); library checked after install	設定・読書の進み具合・一部の本（大きなファイル {0} 個はそのままでバックアップしません）。インストール後にライブラリを確認します
书不备份（设置里选的“只备份设置和阅读进度”）；装完核对书库	Books not backed up ("Settings and reading progress only" chosen in Settings); library checked after install	本はバックアップしません（設定で「設定と読書の進み具合のみ」を選択）。インストール後にライブラリを確認します
空间不够做完整备份，这次书不备份；装完核对书库	Not enough space for a full backup, books skipped this time; library checked after install	完全バックアップの容量が足りないため、今回は本をバックアップしません。インストール後にライブラリを確認します
书不备份；装完核对书库；请勿重启 Kindle	Books not backed up; library checked after install; don't restart the Kindle	本はバックアップしません。インストール後にライブラリを確認します。Kindle を再起動しないでください
只在本机；装完核对书库；请勿重启 Kindle	Kept on this device; library checked after install; don't restart the Kindle	この端末内だけに保存。インストール後にライブラリを確認します。Kindle を再起動しないでください
书不备份；装完核对书库	Books not backed up; library checked after install	本はバックアップしません。インストール後にライブラリを確認します
放得下的书照常备份，其余的书不备份；装完核对书库	Books that fit are backed up, the rest are not; library checked after install	入る分の本はバックアップし、残りはしません。インストール後にライブラリを確認します
备份超时，已改为轻量备份（约 {0} MB）	Backup timed out, switched to a light backup (about {0} MB)	バックアップがタイムアウトしたため、簡易バックアップに切り替えました（約 {0} MB）
{0} / {1} MB · 还要约 {2} 分钟 · 已用 {3}	{0} / {1} MB · about {2} min left · {3} elapsed	{0} / {1} MB · 残り約 {2} 分 · 経過 {3}
备份 {0} MB，还要约 {1} 分钟	Backup {0} MB, about {1} min left	バックアップ {0} MB、残り約 {1} 分
备份 {0} MB	Backup {0} MB	バックアップ {0} MB
Backup {0} / 备份	Backup {0}	バックアップ {0}
Backup timed out, changed to a light backup (books already backed up are kept) / 备份超时，已改为轻量备份（放得下的书照常备份，其余的书不备份）	Backup timed out, changed to a light backup (books that fit are backed up, the rest are not)	バックアップがタイムアウトしたため簡易バックアップに切り替えました（入る分の本はバックアップし、残りはしません）
备份超时，已改为轻量备份（放得下的书照常备份，其余的书不备份）	Backup timed out, changed to a light backup (books that fit are backed up, the rest are not)	バックアップがタイムアウトしたため簡易バックアップに切り替えました（入る分の本はバックアップし、残りはしません）
Backup timed out, changed to a light backup / 备份超时，已改为轻量备份（只备份设置和阅读进度，书不备份）	Backup timed out, changed to a light backup (settings and reading progress only, no books)	バックアップがタイムアウトしたため簡易バックアップに切り替えました（設定と読書の進み具合のみ。本はバックアップしません）
备份超时，已改为轻量备份（只备份设置和阅读进度，书不备份）	Backup timed out, changed to a light backup (settings and reading progress only, no books)	バックアップがタイムアウトしたため簡易バックアップに切り替えました（設定と読書の進み具合のみ。本はバックアップしません）
Pre-install backup is off (Settings) / 更新前备份已关闭（设置 → 设备与更新 → 更新前备份）：这次不备份。装完照样核对书库，但出了问题无法恢复	Pre-install backup is off (Settings → Device & updates → Pre-update backup): no backup this time. The library is still checked after install, but nothing can be restored if something goes wrong	更新前バックアップはオフです（設定 → 端末とアップデート → 更新前バックアップ）：今回はバックアップしません。インストール後のライブラリ確認は行いますが、問題が起きても復元できません
更新前备份已关闭（设置 → 设备与更新 → 更新前备份）：这次不备份。装完照样核对书库，但出了问题无法恢复	Pre-install backup is off (Settings → Device & updates → Pre-update backup): no backup this time. The library is still checked after install, but nothing can be restored if something goes wrong	更新前バックアップはオフです（設定 → 端末とアップデート → 更新前バックアップ）：今回はバックアップしません。インストール後のライブラリ確認は行いますが、問題が起きても復元できません
Not enough space for the pre-install backup ({0} MB), skipped / 空间不够做安装前备份（需要约 {1} MB），跳过备份；安装不会删除任何书或设置	Not enough space for the pre-install backup ({0} MB), skipped; installing won't delete any books or settings	インストール前バックアップの容量が足りないため（約 {0} MB 必要）スキップします。インストールで本や設定が削除されることはありません
空间不够做安装前备份（需要约 {0} MB），跳过备份；安装不会删除任何书或设置	Not enough space for the pre-install backup (needs about {0} MB), skipped; installing won't delete any books or settings	インストール前バックアップの容量が足りないため（約 {0} MB 必要）スキップします。インストールで本や設定が削除されることはありません
Not enough space for a full backup, settings and reading progress only / 空间不够做完整备份，这次只备份设置和阅读进度（约 {0} MB），书不备份	Not enough space for a full backup: settings and reading progress only (about {0} MB), no books	完全バックアップの容量が足りないため、今回は設定と読書の進み具合のみ（約 {0} MB）。本はバックアップしません
空间不够做完整备份，这次只备份设置和阅读进度（约 {0} MB），书不备份	Not enough space for a full backup: settings and reading progress only (about {0} MB), no books	完全バックアップの容量が足りないため、今回は設定と読書の進み具合のみ（約 {0} MB）。本はバックアップしません
Not enough space for a full backup, settings and reading progress only ({0} MB), do NOT restart / 空间不够做完整备份，只备份设置和阅读进度（约 {1} MB），书不备份，请勿重启 Kindle	Not enough space for a full backup: settings and reading progress only ({0} MB), no books. Don't restart the Kindle	完全バックアップの容量が足りないため、設定と読書の進み具合のみ（約 {0} MB）。本はバックアップしません。Kindle を再起動しないでください
空间不够做完整备份，只备份设置和阅读进度（约 {0} MB），书不备份，请勿重启 Kindle	Not enough space for a full backup: settings and reading progress only (about {0} MB), no books. Don't restart the Kindle	完全バックアップの容量が足りないため、設定と読書の進み具合のみ（約 {0} MB）。本はバックアップしません。Kindle を再起動しないでください
Backing up settings and reading progress ({0} MB), do NOT restart / 正在备份设置和阅读进度（约 {1} MB，书不备份），请勿重启 Kindle	Backing up settings and reading progress ({0} MB, no books). Don't restart the Kindle	設定と読書の進み具合をバックアップしています（約 {0} MB、本は対象外）。Kindle を再起動しないでください
正在备份设置和阅读进度（约 {0} MB，书不备份），请勿重启 Kindle	Backing up settings and reading progress (about {0} MB, no books). Don't restart the Kindle	設定と読書の進み具合をバックアップしています（約 {0} MB、本は対象外）。Kindle を再起動しないでください
Backing up settings and books ({0} MB), do NOT restart / 正在备份设置和书（约 {1} MB），请勿重启 Kindle	Backing up settings and books ({0} MB). Don't restart the Kindle	設定と本をバックアップしています（約 {0} MB）。Kindle を再起動しないでください
正在备份设置和书（约 {0} MB），请勿重启 Kindle	Backing up settings and books (about {0} MB). Don't restart the Kindle	設定と本をバックアップしています（約 {0} MB）。Kindle を再起動しないでください
Some files changed during the backup, backing up again / 备份时有文件正被 Kindle 改动，重新挑选文件再备份一次…	Some files changed during the backup, backing up again…	バックアップ中に Kindle がファイルを変更したため、選び直してもう一度バックアップします…
备份时有文件正被 Kindle 改动，重新挑选文件再备份一次…	Some files were changed by the Kindle during the backup, backing up again…	バックアップ中に Kindle がファイルを変更したため、選び直してもう一度バックアップします…
Pre-install backup failed, installing anyway / 安装前备份失败（见 veradroid/logs/install-detail.log），继续安装；安装不会删除任何书或设置	Pre-install backup failed (see veradroid/logs/install-detail.log), installing anyway; installing won't delete any books or settings	インストール前バックアップに失敗しました（veradroid/logs/install-detail.log 参照）。インストールを続けます。本や設定が削除されることはありません
安装前备份失败（见 veradroid/logs/install-detail.log），继续安装；安装不会删除任何书或设置	Pre-install backup failed (see veradroid/logs/install-detail.log), installing anyway; installing won't delete any books or settings	インストール前バックアップに失敗しました（veradroid/logs/install-detail.log 参照）。インストールを続けます。本や設定が削除されることはありません
从安装前的备份恢复 {0} 个缺失文件…	Restoring {0} missing files from the pre-install backup…	インストール前のバックアップから不足ファイル {0} 個を復元しています…
# == 安装 / 启动 / 完成 ==
先退出正在运行的 VeraDroid（正在安装更新）…	Closing the running VeraDroid first (installing an update)…	実行中の VeraDroid を先に終了します（アップデートをインストール中）…
Android 系统（约 1–3 分钟）	Android system (about 1–3 min)	Android システム（約 1〜3 分）
Android 系统（约 1–5 分钟）	Android system (about 1–5 min)	Android システム（約 1〜5 分）
书、应用和账号都保留	Books, apps and accounts are kept	本・アプリ・アカウントはそのままです
书、应用和账号都保留；请勿重启 Kindle	Books, apps and accounts are kept; don't restart the Kindle	本・アプリ・アカウントはそのままです。Kindle を再起動しないでください
正在安装 Android 系统（约 1–3 分钟）…	Installing the Android system (about 1–3 min)…	Android システムをインストールしています（約 1〜3 分）…
Installing Android, do NOT restart the Kindle (1-5 min) / 正在安装 Android 系统，请勿重启 Kindle（约 1–5 分钟）	Installing Android, don't restart the Kindle (about 1–5 min)	Android システムをインストールしています。Kindle を再起動しないでください（約 1〜5 分）
正在安装 Android 系统，请勿重启 Kindle（约 1–5 分钟）	Installing Android, don't restart the Kindle (about 1–5 min)	Android システムをインストールしています。Kindle を再起動しないでください（約 1〜5 分）
Android system / 安装系统	Android system	Android システム
完成：VeraDroid {0}	Done: VeraDroid {0}	完了：VeraDroid {0}
下次点“VeraDroid 启动”时生效	Takes effect next time you tap "VeraDroid 启动" (Launch)	次に「VeraDroid 启动」（起動）をタップしたときに反映されます
更新完成：下次点“VeraDroid 启动”时生效	Update complete: takes effect next time you tap "VeraDroid 启动" (Launch)	更新完了：次に「VeraDroid 启动」（起動）をタップしたときに反映されます
第一次开机要优化应用，可能要几分钟；接下来是开机画面	The first boot optimizes apps and may take a few minutes; the boot screen comes next	初回起動ではアプリを最適化するため数分かかることがあります。次は起動画面です
正在启动新版本，第一次开机要优化应用，可能要几分钟	Starting the new version; the first boot optimizes apps and may take a few minutes	新しいバージョンを起動しています。初回起動ではアプリを最適化するため数分かかることがあります
正在启动 VeraDroid…	Starting VeraDroid…	VeraDroid を起動しています…
直接启动…	Starting directly…	そのまま起動します…
# == 版本判断、检查 ==
已安装 VeraDroid {0}，完整性检查通过，无需重装	VeraDroid {0} is installed and passed the integrity check, no reinstall needed	VeraDroid {0} はインストール済みで整合性チェックに合格しました。再インストールは不要です
本机 {0} 不低于服务器 {1}，跳过重装	This device's {0} is not older than the server's {1}, skipping reinstall	この端末の {0} はサーバーの {1} より古くないため、再インストールをスキップします
检测到 VeraDroid {0}，服务器最新 {1}，开始升级…	Found VeraDroid {0}, latest on the server is {1}, upgrading…	VeraDroid {0} を検出、サーバーの最新は {1}。アップグレードを開始します…
已有完整安装 VeraDroid {0}，但暂时无法查询服务器；保留现有安装	VeraDroid {0} is fully installed, but the server can't be reached right now; keeping the current install	VeraDroid {0} は完全にインストール済みですが、今はサーバーを確認できません。現在のインストールをそのまま使います
已有安装但版本未知，执行完整重装以确认版本	Existing install with unknown version, doing a full reinstall to confirm it	既存のインストールのバージョンが不明なため、完全に再インストールして確認します
检测到已有安装但不完整，开始修复安装…	Existing install is incomplete, repairing…	既存のインストールが不完全なため、修復インストールを開始します…
没有装过 VeraDroid，开始全新安装…	VeraDroid is not installed yet, starting a fresh install…	VeraDroid は未インストールです。新規インストールを開始します…
VD_FACTORY=1：强制完整安装	VD_FACTORY=1: forcing a full install	VD_FACTORY=1：完全インストールを強制します
自检通过：model={0} firmware={1} framebuffer={2}	Self-check passed: model={0} firmware={1} framebuffer={2}	セルフチェック合格：model={0} firmware={1} framebuffer={2}
未下载、未安装（VD_DRY_RUN=1）	Nothing downloaded or installed (VD_DRY_RUN=1)	ダウンロードもインストールもしていません（VD_DRY_RUN=1）
等待 Kindle 界面启动完成…	Waiting for the Kindle UI to finish starting…	Kindle の画面が起動し終わるのを待っています…
老机型：请改用官网“老机型安装”脚本，本机未改动	Older model: use the "Legacy install" script from the website instead; nothing on this device was changed	旧機種：公式サイトの「旧機種インストール」スクリプトを使ってください。この端末は変更していません
这台 Kindle 是 {0}（实验机型）：请改用“VeraDroid 安装（在线，实验机型）”（VeraDroid-Experimental.sh）（离线：VeraDroid-Offline-Experimental.zip）	This Kindle is a {0} (experimental model): use "VeraDroid 安装（在线，实验机型）" (Install, online, experimental) (VeraDroid-Experimental.sh) instead (offline: VeraDroid-Offline-Experimental.zip)	この Kindle は {0}（実験機種）です：「VeraDroid 安装（在线，实验机型）」（インストール・オンライン・実験機種）（VeraDroid-Experimental.sh）を使ってください（オフライン：VeraDroid-Offline-Experimental.zip）
这台 Kindle 是 {0}（实验机型）：请改用“VeraDroid 安装（实验机型）”脚本	This Kindle is a {0} (experimental model): use the "VeraDroid 安装（实验机型）" (Install, experimental) script instead	この Kindle は {0}（実験機種）です：「VeraDroid 安装（实验机型）」（インストール・実験機種）スクリプトを使ってください
这台 Kindle 的机型只在模拟器上验证过：请用“VeraDroid 安装（实验机型）”，看完屏幕上的说明后再点一次确认	This Kindle model has only been tested in an emulator: use "VeraDroid 安装（实验机型）" (Install, experimental), read the on-screen notes, then tap again to confirm	この Kindle の機種はエミュレーターでしか確認していません：「VeraDroid 安装（实验机型）」（インストール・実験機種）を使い、画面の説明を読んでからもう一度タップして確定してください
这台 Kindle（{0}）还在模拟器里测试，暂时不能安装。什么都没有改动	This Kindle ({0}) is still being tested in an emulator and can't be installed yet. Nothing was changed	この Kindle（{0}）はまだエミュレーターでテスト中のため、今はインストールできません。何も変更していません
没认出的机型	unrecognized model	認識できない機種
VD_CLASS={0} 和这台 Kindle 的类别（{1}）不一致，不装	VD_CLASS={0} doesn't match this Kindle's class ({1}), not installing	VD_CLASS={0} がこの Kindle の分類（{1}）と一致しないため、インストールしません
未知	unknown	不明
# == 状态（给桌面的卡片） ==
等你离开 Android 再装	Will install after you leave Android	Android を離れてからインストールします
Android 正在用，半小时后再来	Android is in use, will try again in 30 minutes	Android を使用中のため、30 分後に再試行します
安装被中断（代码 {0}）	Install interrupted (code {0})	インストールが中断されました（コード {0}）
什么都没有改动的步骤可以直接再点一次更新；日志在 veradroid/logs/install.log	If nothing was changed yet, just tap update again; log: veradroid/logs/install.log	まだ何も変更していない段階なら、もう一度更新をタップしてください。ログ：veradroid/logs/install.log
已更新到 {0}	Updated to {0}	{0} に更新しました
已是最新版本 {0}	Already up to date ({0})	最新バージョンです（{0}）
暂时查不到服务器上的版本	Can't check the server version right now	今はサーバーのバージョンを確認できません
现有的 {0} 保持不变	The current {0} is unchanged	現在の {0} はそのままです
数据、书架、绑定账号都保留	Data, shelves and linked accounts are kept	データ・本棚・連携アカウントはそのままです
书和 Kindle 的设置都没有动	Books and Kindle settings were not touched	本と Kindle の設定は変更していません
更新没有装上	Update not installed	アップデートをインストールできませんでした
安装器意外退出（被结束或出错），旧版本没有改动；日志在 veradroid/logs/install-detail.log	The installer quit unexpectedly (stopped or failed); the old version is unchanged. Log: veradroid/logs/install-detail.log	インストーラーが予期せず終了しました（強制終了またはエラー）。旧バージョンは変更していません。ログ：veradroid/logs/install-detail.log
# == 失败画面：标题 ==
连不上 VeraDroid 服务器	Cannot reach the VeraDroid server	VeraDroid サーバーに接続できません
网络太慢，下载超时	Network too slow, download timed out	ネットワークが遅すぎてダウンロードがタイムアウト
下载的文件损坏	Downloaded file is corrupted	ダウンロードしたファイルが破損
存储空间不够	Not enough storage	ストレージ不足
安装出错（机器这边）	Install error (on the device)	インストールエラー（端末側）
# == 失败画面：说明（每行一个键） ==
没连 Wi-Fi。	No Wi-Fi.	Wi-Fi に接続されていません。
在 Kindle 的 设置 → Wi-Fi 里连上网络，再点一次安装。	Connect in Kindle Settings → Wi-Fi, then tap install again.	Kindle の 設定 → Wi-Fi でネットワークに接続し、もう一度インストールをタップしてください。
Wi-Fi 连上了，但上不了网（域名解析失败）。不是机器的问题。	Wi-Fi is connected but there's no internet (DNS failed). Not a device problem.	Wi-Fi は接続済みですが、インターネットにつながりません（DNS 失敗）。端末の問題ではありません。
换个 Wi-Fi 或手机热点再试；还不行在 veradroid/network.conf 里写 VD_DNS=223.5.5.5。	Try another Wi-Fi or a phone hotspot; if that fails, add VD_DNS=223.5.5.5 to veradroid/network.conf.	別の Wi-Fi かスマートフォンのテザリングで再試行してください。だめなら veradroid/network.conf に VD_DNS=223.5.5.5 と書いてください。
连不上 VeraDroid 服务器（可能被墙，或服务器在维护）。不是机器的问题。	Cannot reach the VeraDroid server (possibly blocked, or under maintenance). Not a device problem.	VeraDroid サーバーに接続できません（ブロックまたはメンテナンス中の可能性）。端末の問題ではありません。
过一会儿再试、换个网络，或改用离线整包（官网下载，电脑拷进 Kindle 的 documents）。	Try again later or on another network, or use the offline package (download from the website, copy into the Kindle's documents from a computer).	しばらくしてから再試行するか、別のネットワークを使うか、オフラインパッケージを使ってください（公式サイトからダウンロードし、パソコンから Kindle の documents にコピー）。
网络太慢，下载超时了。不是机器的问题。	Network too slow, the download timed out. Not a device problem.	ネットワークが遅すぎてダウンロードがタイムアウトしました。端末の問題ではありません。
换个网络再点一次安装（下了一半的不会保留，要重新下）；或改用离线整包。	Switch networks and tap install again (the partial download is not kept and starts over); or use the offline package.	別のネットワークでもう一度インストールをタップしてください（途中までのダウンロードは残らず、最初からやり直します）。またはオフラインパッケージを使ってください。
下载的文件损坏（重下过一次还是不对），多半是网络传输出错。	The downloaded file is corrupted (still wrong after one retry), most likely a network transfer error.	ダウンロードしたファイルが破損しています（1 回再ダウンロードしても不一致）。ネットワーク転送のエラーと思われます。
换个网络再试，或改用离线整包。	Try another network, or use the offline package.	別のネットワークで再試行するか、オフラインパッケージを使ってください。
离线安装包拷坏了（校验没通过），不是网络的问题。	The offline package was damaged when copied (verification failed). Not a network problem.	オフラインパッケージがコピー時に壊れています（検証に失敗）。ネットワークの問題ではありません。
重新下载离线包，把里面的文件全部拷进 documents，拷完先安全弹出 USB 再点安装。	Download the offline package again, copy all its files into documents, safely eject USB, then tap install.	オフラインパッケージを再ダウンロードし、中のファイルをすべて documents にコピーしてください。コピー後に USB を安全に取り外してからインストールをタップしてください。
Kindle 存储空间不够。	Not enough storage on the Kindle.	Kindle のストレージが足りません。
删掉一些书或文件，留出空间后再点一次安装。什么都没有删除。	Delete some books or files to free space, then tap install again. Nothing was deleted.	本やファイルを削除して空きを作ってから、もう一度インストールをタップしてください。何も削除していません。
机器这边出了问题（详细原因在日志里）。	Something went wrong on the device (details in the log).	端末側で問題が起きました（詳しい原因はログにあります）。
这台 Kindle 的固件太旧，VeraDroid 装不了。不是机器坏了，重启也没有用。	The firmware on this Kindle is too old for VeraDroid. Nothing is broken, and restarting will not help.	この Kindle のファームウェアは古すぎて VeraDroid をインストールできません。故障ではなく、再起動しても変わりません。
先把 Kindle 固件升级到上面写的版本或更新，再点一次安装。这台 Kindle 没有改动。	Update the Kindle firmware to the version shown above or later, then tap install again. Nothing on this Kindle was changed.	先に Kindle のファームウェアを上に表示されたバージョン以降に更新してから、もう一度インストールをタップしてください。この Kindle は何も変更されていません。
长按电源键重启 Kindle 后再点一次安装；还不行请把两个日志发给我们。	Hold the power button to restart the Kindle, then tap install again; if it still fails, send us both logs.	電源ボタン長押しで Kindle を再起動してから、もう一度インストールをタップしてください。それでもだめなら 2 つのログを送ってください。
详细办法：veradroid.wenjin.jp/err/{0}	Details: veradroid.wenjin.jp/err/{0}	詳しい対処法：veradroid.wenjin.jp/err/{0}
已自动上传日志，编号 {0}：反馈时写上这个编号就行	Logs uploaded automatically, ID {0}: just include this ID in your feedback	ログを自動でアップロードしました。番号 {0}：フィードバックにこの番号を書いてください
日志：veradroid/logs/install.log、install-detail.log	Logs: veradroid/logs/install.log, install-detail.log	ログ：veradroid/logs/install.log、install-detail.log
原因：空间不够，无法下载安装包：需要约 {0} MB（安装包+余量），下载目录只剩 {1} MB；用户存储(/mnt/base-us)只剩 {2} MB。没有改动任何文件，请清理空间后重试	Reason: Not enough space to download the package: needs about {0} MB (package + margin), only {1} MB left in the download folder; only {2} MB left in user storage (/mnt/base-us). No files were changed; free some space and try again	原因：容量不足でパッケージをダウンロードできません：約 {0} MB 必要（パッケージ＋余裕分）、ダウンロード先の残りは {1} MB、ユーザーストレージ（/mnt/base-us）の残りは {2} MB。ファイルは何も変更していません。空きを作ってから再試行してください
原因：空间不够，无法下载安装包：需要约 {0} MB（安装包+余量），下载目录只剩 {1} MB。没有改动任何文件，请清理空间后重试	Reason: Not enough space to download the package: needs about {0} MB (package + margin), only {1} MB left in the download folder. No files were changed; free some space and try again	原因：容量不足でパッケージをダウンロードできません：約 {0} MB 必要（パッケージ＋余裕分）、ダウンロード先の残りは {1} MB。ファイルは何も変更していません。空きを作ってから再試行してください
原因：空间不够，无法下载安装包：需要约 {0} MB（安装包+余量），用户存储(/mnt/base-us)只剩 {1} MB。没有改动任何文件，请清理空间后重试	Reason: Not enough space to download the package: needs about {0} MB (package + margin), only {1} MB left in user storage (/mnt/base-us). No files were changed; free some space and try again	原因：容量不足でパッケージをダウンロードできません：約 {0} MB 必要（パッケージ＋余裕分）、ユーザーストレージ（/mnt/base-us）の残りは {1} MB。ファイルは何も変更していません。空きを作ってから再試行してください
原因：下载目录只剩 {0} MB；用户存储(/mnt/base-us)只剩 {1} MB	Reason: only {0} MB left in the download folder; only {1} MB left in user storage (/mnt/base-us)	原因：ダウンロード先の残りは {0} MB、ユーザーストレージ（/mnt/base-us）の残りは {1} MB
原因：下载目录只剩 {0} MB	Reason: only {0} MB left in the download folder	原因：ダウンロード先の残りは {0} MB
原因：用户存储(/mnt/base-us)只剩 {0} MB	Reason: only {0} MB left in user storage (/mnt/base-us)	原因：ユーザーストレージ（/mnt/base-us）の残りは {0} MB
原因：系统盘空间不够：这次更新需要约 {0} MB，系统盘里只有 {1} MB（Kindle 剩余空间只有 {2} MB）。还没有下载和备份，什么都没改。可以在 设置 → 存储空间 里把系统盘扩大，或删掉不用的应用后再更新	Reason: System disk too small: this update needs about {0} MB, the system disk has only {1} MB (only {2} MB free on the Kindle). Nothing downloaded or backed up yet, nothing changed. Expand the system disk in Settings → Storage, or remove unused apps, then update	原因：システムディスクの容量不足：今回の更新には約 {0} MB 必要ですが、空きは {1} MB だけです（Kindle の空きは {2} MB だけ）。まだダウンロードもバックアップもしておらず、何も変更していません。設定 → ストレージ でシステムディスクを拡張するか、使わないアプリを削除してから更新してください
原因：系统盘空间不够：这次更新需要约 {0} MB，系统盘里只有 {1} MB（{2}）。还没有下载和备份，什么都没改。可以在 设置 → 存储空间 里把系统盘扩大，或删掉不用的应用后再更新	Reason: System disk too small: this update needs about {0} MB, the system disk has only {1} MB ({2}). Nothing downloaded or backed up yet, nothing changed. Expand the system disk in Settings → Storage, or remove unused apps, then update	原因：システムディスクの容量不足：今回の更新には約 {0} MB 必要ですが、空きは {1} MB だけです（{2}）。まだダウンロードもバックアップもしておらず、何も変更していません。設定 → ストレージ でシステムディスクを拡張するか、使わないアプリを削除してから更新してください
原因：Kindle 剩余空间只有 {0} MB	Reason: only {0} MB free on the Kindle	原因：Kindle の空きは {0} MB だけ
原因：{0} 下面还有挂载（上次的 VeraDroid 没有停干净）。为了不误删 Kindle 的书，安装已停止：请重启 Kindle 后再装	Reason: {0} still has mounts under it (VeraDroid didn't stop cleanly last time). Install stopped to avoid deleting Kindle books by mistake: restart the Kindle, then install	原因：{0} の下にまだマウントがあります（前回 VeraDroid が正しく停止していません）。Kindle の本を誤って削除しないようインストールを中止しました：Kindle を再起動してからインストールしてください
原因：固件 {0} 太旧；VeraDroid 需要 {1} 或更新	Reason: Firmware {0} is too old; VeraDroid needs {1} or later	原因：ファームウェア {0} は古すぎます。VeraDroid には {1} 以降が必要です
原因：这台 Kindle 的内核（{0}）没有 binder，VeraDroid 不能运行；本机未改动	Reason: This Kindle's kernel ({0}) has no binder, so VeraDroid can't run; nothing on this device was changed	原因：この Kindle のカーネル（{0}）には binder がないため VeraDroid は動きません。この端末は変更していません
原因：这台 Kindle 的固件（{0}）内核还没有适配，暂时不能安装（不是 Wi-Fi 或空间问题，什么都没有改动）。请把这条信息发给我们：{1}	Reason: This Kindle's firmware ({0}) kernel isn't supported yet and can't be installed for now (not a Wi-Fi or storage problem; nothing was changed). Please send us this info: {1}	原因：この Kindle のファームウェア（{0}）のカーネルはまだ未対応のため、今はインストールできません（Wi-Fi や容量の問題ではなく、何も変更していません）。次の情報を送ってください：{1}
原因：缺少命令 {0}	Reason: Missing command {0}	原因：コマンド {0} がありません
原因：/mnt/base-us 是 {0}，不能保存 Android 的符号链接	Reason: /mnt/base-us is {0} and can't store Android's symlinks	原因：/mnt/base-us は {0} のため、Android のシンボリックリンクを保存できません
原因：Kindle 空间不够：至少需要约 {0} MB，现在只有 {1} MB	Reason: Not enough space on the Kindle: needs at least about {0} MB, only {1} MB free	原因：Kindle の容量不足：少なくとも約 {0} MB 必要ですが、空きは {1} MB だけです
原因：mkfs.{0} 失败	Reason: mkfs.{0} failed	原因：mkfs.{0} に失敗しました
原因：系统镜像下载失败（curl {0}）。什么都没有改动	Reason: System image download failed (curl {0}). Nothing was changed	原因：システムイメージのダウンロードに失敗しました（curl {0}）。何も変更していません
原因：系统镜像下载失败（curl {0}）	Reason: System image download failed (curl {0})	原因：システムイメージのダウンロードに失敗しました（curl {0}）
原因：安装包下载失败（curl {0}）	Reason: Package download failed (curl {0})	原因：パッケージのダウンロードに失敗しました（curl {0}）
原因：下载不完整（{0} bytes）	Reason: Download incomplete ({0} bytes)	原因：ダウンロードが不完全です（{0} bytes）
原因：这个安装包不是老机型用的。这台 Kindle（内核 {0}）请用 VeraDroid-Offline-Legacy.zip / This package is not for older Kindles: use VeraDroid-Offline-Legacy.zip on this Kindle	Reason: This package is not for older Kindles: use VeraDroid-Offline-Legacy.zip on this Kindle (kernel {0})	原因：このパッケージは旧機種用ではありません。この Kindle（カーネル {0}）では VeraDroid-Offline-Legacy.zip を使ってください
原因：这个离线包是老机型（PW2 / PW3 / Voyage / PW4 / Oasis）用的，这台 Kindle（内核 {0}）不能装，本机未改动。PW6 / Colorsoft 请用 VeraDroid-Offline.zip，PW5 / KT5 / KT6 / Scribe 请用 VeraDroid-Offline-Experimental.zip / This package is for older Kindles (Legacy) and cannot be installed here; nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	Reason: This package is for older Kindles (Legacy) and can't be installed on this Kindle (kernel {0}); nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	原因：このパッケージは旧機種（PW2 / PW3 / Voyage / PW4 / Oasis）用で、この Kindle（カーネル {0}）にはインストールできません。何も変更していません。PW6 / Colorsoft は VeraDroid-Offline.zip、PW5 / KT5 / KT6 / Scribe は VeraDroid-Offline-Experimental.zip を使ってください
原因：这个安装包是老机型（PW2 / PW3 / Voyage / PW4 / Oasis）用的，这台 Kindle（内核 {0}）不能装，本机未改动。PW6 / Colorsoft 请用 VeraDroid-Offline.zip，PW5 / KT5 / KT6 / Scribe 请用 VeraDroid-Offline-Experimental.zip / This package is for older Kindles (Legacy) and cannot be installed here; nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	Reason: This package is for older Kindles (Legacy) and can't be installed on this Kindle (kernel {0}); nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	原因：このパッケージは旧機種（PW2 / PW3 / Voyage / PW4 / Oasis）用で、この Kindle（カーネル {0}）にはインストールできません。何も変更していません。PW6 / Colorsoft は VeraDroid-Offline.zip、PW5 / KT5 / KT6 / Scribe は VeraDroid-Offline-Experimental.zip を使ってください
原因：这个安装包的系统是给“{0}”类机型编的，这台 Kindle 是“{1}”类，不能装	Reason: This package's system is built for "{0}" class models; this Kindle is "{1}" class, can't install	原因：このパッケージのシステムは「{0}」系の機種向けです。この Kindle は「{1}」系のため、インストールできません
原因：空间不够：安装需要约 {0} MB，现在只有 {1} MB。什么都没有删除	Reason: Not enough space: install needs about {0} MB, only {1} MB free. Nothing was deleted	原因：容量不足：インストールには約 {0} MB 必要ですが、空きは {1} MB だけです。何も削除していません
原因：空间不够做书库备份（需要约 {0} MB）。什么都没有改动；请先把一些书拷到电脑上再装	Reason: Not enough space to back up the library (needs about {0} MB). Nothing was changed; copy some books to a computer first, then install	原因：ライブラリのバックアップに必要な容量がありません（約 {0} MB 必要）。何も変更していません。先に本の一部をパソコンにコピーしてからインストールしてください
原因：安装前的书库备份没做成（{0}），为了安全没有继续。什么都没有改动，旧版本照常用；可以过一会儿再点一次更新，或用离线包安装	Reason: The pre-install library backup failed ({0}), so the install stopped for safety. Nothing was changed and the old version still works; tap update again later, or install with the offline package	原因：インストール前のライブラリのバックアップに失敗したため（{0}）、安全のため中止しました。何も変更しておらず、旧バージョンはそのまま使えます。しばらくしてからもう一度更新をタップするか、オフラインパッケージでインストールしてください
原因：{0}	Reason: {0}	原因：{0}
# 老机型失败提示（一行）
没连 Wi-Fi：请在 Kindle 的 设置 → Wi-Fi 里连上网络后重试	No Wi-Fi: connect in Kindle Settings → Wi-Fi and try again	Wi-Fi 未接続：Kindle の 設定 → Wi-Fi でネットワークに接続してから再試行してください
Wi-Fi 上不了网（域名解析失败）：换个 Wi-Fi 或手机热点再试	No internet on this Wi-Fi (DNS failed): try another Wi-Fi or a phone hotspot	Wi-Fi でインターネットにつながりません（DNS 失敗）：別の Wi-Fi かスマートフォンのテザリングで再試行してください
连不上 VeraDroid 服务器：过一会儿再试、换个网络，或改用离线整包	Cannot reach the VeraDroid server: try again later or on another network, or use the offline package	VeraDroid サーバーに接続できません：しばらくしてから再試行するか、別のネットワークかオフラインパッケージを使ってください
网络太慢或下载失败：换个网络再试，或改用离线整包	Network too slow or download failed: try another network, or use the offline package	ネットワークが遅いかダウンロードに失敗しました：別のネットワークで再試行するか、オフラインパッケージを使ってください
下载的文件损坏：换个网络再试，或改用离线整包	Downloaded file is corrupted: try another network, or use the offline package	ダウンロードしたファイルが破損しています：別のネットワークで再試行するか、オフラインパッケージを使ってください
离线安装包拷坏了：重新下载并拷进 documents，拷完先安全弹出 USB	Offline package damaged when copied: download it again, copy into documents, then safely eject USB	オフラインパッケージがコピー時に壊れています：再ダウンロードして documents にコピーし、USB を安全に取り外してください
Kindle 存储空间不够：清理一些书或文件后重试	Not enough storage on the Kindle: delete some books or files and try again	Kindle のストレージ不足：本やファイルを整理してから再試行してください
这个固件的内核还没适配（不是 Wi-Fi / 空间）：请把屏幕上的内核信息发给我们	This firmware's kernel isn't supported yet (not Wi-Fi or storage): send us the kernel info shown on screen	このファームウェアのカーネルはまだ未対応です（Wi-Fi や容量の問題ではありません）：画面のカーネル情報を送ってください
这台机器这边出了问题（原因在上一行和 veradroid/logs/install.log）；按电源键回到原生后重试，还不行把日志发给我们	Something went wrong on this device (reason on the line above and in veradroid/logs/install.log); press the power button to return to the Kindle UI and retry, and send us the log if it still fails	この端末側で問題が起きました（原因は 1 行上と veradroid/logs/install.log）。電源ボタンで Kindle 本来の画面に戻ってから再試行し、それでもだめならログを送ってください
Update/install failed, nothing changed / 安装失败（代码 {0}）：空间不够，无法下载安装包：需要约 {1} MB（安装包+余量），下载目录只剩 {2} MB；用户存储(/mnt/base-us)只剩 {3} MB。没有改动任何文件，请清理空间后重试	Install failed (code {0}), nothing changed: Not enough space to download the package: needs about {1} MB (package + margin), only {2} MB left in the download folder; only {3} MB left in user storage (/mnt/base-us). No files were changed; free some space and try again	インストール失敗（コード {0}）、何も変更していません：容量不足でパッケージをダウンロードできません：約 {1} MB 必要（パッケージ＋余裕分）、ダウンロード先の残りは {2} MB、ユーザーストレージ（/mnt/base-us）の残りは {3} MB。ファイルは何も変更していません。空きを作ってから再試行してください
Update/install failed, nothing changed / 安装失败（代码 {0}）：空间不够，无法下载安装包：需要约 {1} MB（安装包+余量），下载目录只剩 {2} MB。没有改动任何文件，请清理空间后重试	Install failed (code {0}), nothing changed: Not enough space to download the package: needs about {1} MB (package + margin), only {2} MB left in the download folder. No files were changed; free some space and try again	インストール失敗（コード {0}）、何も変更していません：容量不足でパッケージをダウンロードできません：約 {1} MB 必要（パッケージ＋余裕分）、ダウンロード先の残りは {2} MB。ファイルは何も変更していません。空きを作ってから再試行してください
Update/install failed, nothing changed / 安装失败（代码 {0}）：空间不够，无法下载安装包：需要约 {1} MB（安装包+余量），用户存储(/mnt/base-us)只剩 {2} MB。没有改动任何文件，请清理空间后重试	Install failed (code {0}), nothing changed: Not enough space to download the package: needs about {1} MB (package + margin), only {2} MB left in user storage (/mnt/base-us). No files were changed; free some space and try again	インストール失敗（コード {0}）、何も変更していません：容量不足でパッケージをダウンロードできません：約 {1} MB 必要（パッケージ＋余裕分）、ユーザーストレージ（/mnt/base-us）の残りは {2} MB。ファイルは何も変更していません。空きを作ってから再試行してください
Update/install failed, nothing changed / 安装失败（代码 {0}）：下载目录只剩 {1} MB；用户存储(/mnt/base-us)只剩 {2} MB	Install failed (code {0}), nothing changed: only {1} MB left in the download folder; only {2} MB left in user storage (/mnt/base-us)	インストール失敗（コード {0}）、何も変更していません：ダウンロード先の残りは {1} MB、ユーザーストレージ（/mnt/base-us）の残りは {2} MB
Update/install failed, nothing changed / 安装失败（代码 {0}）：下载目录只剩 {1} MB	Install failed (code {0}), nothing changed: only {1} MB left in the download folder	インストール失敗（コード {0}）、何も変更していません：ダウンロード先の残りは {1} MB
Update/install failed, nothing changed / 安装失败（代码 {0}）：用户存储(/mnt/base-us)只剩 {1} MB	Install failed (code {0}), nothing changed: only {1} MB left in user storage (/mnt/base-us)	インストール失敗（コード {0}）、何も変更していません：ユーザーストレージ（/mnt/base-us）の残りは {1} MB
Update/install failed, nothing changed / 安装失败（代码 {0}）：系统盘空间不够：这次更新需要约 {1} MB，系统盘里只有 {2} MB（Kindle 剩余空间只有 {3} MB）。还没有下载和备份，什么都没改。可以在 设置 → 存储空间 里把系统盘扩大，或删掉不用的应用后再更新	Install failed (code {0}), nothing changed: System disk too small: this update needs about {1} MB, the system disk has only {2} MB (only {3} MB free on the Kindle). Nothing downloaded or backed up yet, nothing changed. Expand the system disk in Settings → Storage, or remove unused apps, then update	インストール失敗（コード {0}）、何も変更していません：システムディスクの容量不足：今回の更新には約 {1} MB 必要ですが、空きは {2} MB だけです（Kindle の空きは {3} MB だけ）。まだダウンロードもバックアップもしておらず、何も変更していません。設定 → ストレージ でシステムディスクを拡張するか、使わないアプリを削除してから更新してください
Update/install failed, nothing changed / 安装失败（代码 {0}）：系统盘空间不够：这次更新需要约 {1} MB，系统盘里只有 {2} MB（{3}）。还没有下载和备份，什么都没改。可以在 设置 → 存储空间 里把系统盘扩大，或删掉不用的应用后再更新	Install failed (code {0}), nothing changed: System disk too small: this update needs about {1} MB, the system disk has only {2} MB ({3}). Nothing downloaded or backed up yet, nothing changed. Expand the system disk in Settings → Storage, or remove unused apps, then update	インストール失敗（コード {0}）、何も変更していません：システムディスクの容量不足：今回の更新には約 {1} MB 必要ですが、空きは {2} MB だけです（{3}）。まだダウンロードもバックアップもしておらず、何も変更していません。設定 → ストレージ でシステムディスクを拡張するか、使わないアプリを削除してから更新してください
Update/install failed, nothing changed / 安装失败（代码 {0}）：Kindle 剩余空间只有 {1} MB	Install failed (code {0}), nothing changed: only {1} MB free on the Kindle	インストール失敗（コード {0}）、何も変更していません：Kindle の空きは {1} MB だけ
Update/install failed, nothing changed / 安装失败（代码 {0}）：{1} 下面还有挂载（上次的 VeraDroid 没有停干净）。为了不误删 Kindle 的书，安装已停止：请重启 Kindle 后再装	Install failed (code {0}), nothing changed: {1} still has mounts under it (VeraDroid didn't stop cleanly last time). Install stopped to avoid deleting Kindle books by mistake: restart the Kindle, then install	インストール失敗（コード {0}）、何も変更していません：{1} の下にまだマウントがあります（前回 VeraDroid が正しく停止していません）。Kindle の本を誤って削除しないようインストールを中止しました：Kindle を再起動してからインストールしてください
Update/install failed, nothing changed / 安装失败（代码 {0}）：固件 {1} 太旧；VeraDroid 需要 {2} 或更新	Install failed (code {0}), nothing changed: Firmware {1} is too old; VeraDroid needs {2} or later	インストール失敗（コード {0}）、何も変更していません：ファームウェア {1} は古すぎます。VeraDroid には {2} 以降が必要です
Update/install failed, nothing changed / 安装失败（代码 {0}）：这台 Kindle 的内核（{1}）没有 binder，VeraDroid 不能运行；本机未改动	Install failed (code {0}), nothing changed: This Kindle's kernel ({1}) has no binder, so VeraDroid can't run; nothing on this device was changed	インストール失敗（コード {0}）、何も変更していません：この Kindle のカーネル（{1}）には binder がないため VeraDroid は動きません。この端末は変更していません
Update/install failed, nothing changed / 安装失败（代码 {0}）：这台 Kindle 的固件（{1}）内核还没有适配，暂时不能安装（不是 Wi-Fi 或空间问题，什么都没有改动）。请把这条信息发给我们：{2}	Install failed (code {0}), nothing changed: This Kindle's firmware ({1}) kernel isn't supported yet and can't be installed for now (not a Wi-Fi or storage problem; nothing was changed). Please send us this info: {2}	インストール失敗（コード {0}）、何も変更していません：この Kindle のファームウェア（{1}）のカーネルはまだ未対応のため、今はインストールできません（Wi-Fi や容量の問題ではなく、何も変更していません）。次の情報を送ってください：{2}
Update/install failed, nothing changed / 安装失败（代码 {0}）：缺少命令 {1}	Install failed (code {0}), nothing changed: Missing command {1}	インストール失敗（コード {0}）、何も変更していません：コマンド {1} がありません
Update/install failed, nothing changed / 安装失败（代码 {0}）：/mnt/base-us 是 {1}，不能保存 Android 的符号链接	Install failed (code {0}), nothing changed: /mnt/base-us is {1} and can't store Android's symlinks	インストール失敗（コード {0}）、何も変更していません：/mnt/base-us は {1} のため、Android のシンボリックリンクを保存できません
Update/install failed, nothing changed / 安装失败（代码 {0}）：Kindle 空间不够：至少需要约 {1} MB，现在只有 {2} MB	Install failed (code {0}), nothing changed: Not enough space on the Kindle: needs at least about {1} MB, only {2} MB free	インストール失敗（コード {0}）、何も変更していません：Kindle の容量不足：少なくとも約 {1} MB 必要ですが、空きは {2} MB だけです
Update/install failed, nothing changed / 安装失败（代码 {0}）：mkfs.{1} 失败	Install failed (code {0}), nothing changed: mkfs.{1} failed	インストール失敗（コード {0}）、何も変更していません：mkfs.{1} に失敗しました
Update/install failed, nothing changed / 安装失败（代码 {0}）：系统镜像下载失败（curl {1}）。什么都没有改动	Install failed (code {0}), nothing changed: System image download failed (curl {1}). Nothing was changed	インストール失敗（コード {0}）、何も変更していません：システムイメージのダウンロードに失敗しました（curl {1}）。何も変更していません
Update/install failed, nothing changed / 安装失败（代码 {0}）：系统镜像下载失败（curl {1}）	Install failed (code {0}), nothing changed: System image download failed (curl {1})	インストール失敗（コード {0}）、何も変更していません：システムイメージのダウンロードに失敗しました（curl {1}）
Update/install failed, nothing changed / 安装失败（代码 {0}）：安装包下载失败（curl {1}）	Install failed (code {0}), nothing changed: Package download failed (curl {1})	インストール失敗（コード {0}）、何も変更していません：パッケージのダウンロードに失敗しました（curl {1}）
Update/install failed, nothing changed / 安装失败（代码 {0}）：下载不完整（{1} bytes）	Install failed (code {0}), nothing changed: Download incomplete ({1} bytes)	インストール失敗（コード {0}）、何も変更していません：ダウンロードが不完全です（{1} bytes）
Update/install failed, nothing changed / 安装失败（代码 {0}）：这个安装包不是老机型用的。这台 Kindle（内核 {1}）请用 VeraDroid-Offline-Legacy.zip / This package is not for older Kindles: use VeraDroid-Offline-Legacy.zip on this Kindle	Install failed (code {0}), nothing changed: This package is not for older Kindles: use VeraDroid-Offline-Legacy.zip on this Kindle (kernel {1})	インストール失敗（コード {0}）、何も変更していません：このパッケージは旧機種用ではありません。この Kindle（カーネル {1}）では VeraDroid-Offline-Legacy.zip を使ってください
Update/install failed, nothing changed / 安装失败（代码 {0}）：这个离线包是老机型（PW2 / PW3 / Voyage / PW4 / Oasis）用的，这台 Kindle（内核 {1}）不能装，本机未改动。PW6 / Colorsoft 请用 VeraDroid-Offline.zip，PW5 / KT5 / KT6 / Scribe 请用 VeraDroid-Offline-Experimental.zip / This package is for older Kindles (Legacy) and cannot be installed here; nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	Install failed (code {0}), nothing changed: This package is for older Kindles (Legacy) and can't be installed on this Kindle (kernel {1}); nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	インストール失敗（コード {0}）、何も変更していません：このパッケージは旧機種（PW2 / PW3 / Voyage / PW4 / Oasis）用で、この Kindle（カーネル {1}）にはインストールできません。何も変更していません。PW6 / Colorsoft は VeraDroid-Offline.zip、PW5 / KT5 / KT6 / Scribe は VeraDroid-Offline-Experimental.zip を使ってください
Update/install failed, nothing changed / 安装失败（代码 {0}）：这个安装包是老机型（PW2 / PW3 / Voyage / PW4 / Oasis）用的，这台 Kindle（内核 {1}）不能装，本机未改动。PW6 / Colorsoft 请用 VeraDroid-Offline.zip，PW5 / KT5 / KT6 / Scribe 请用 VeraDroid-Offline-Experimental.zip / This package is for older Kindles (Legacy) and cannot be installed here; nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	Install failed (code {0}), nothing changed: This package is for older Kindles (Legacy) and can't be installed on this Kindle (kernel {1}); nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	インストール失敗（コード {0}）、何も変更していません：このパッケージは旧機種（PW2 / PW3 / Voyage / PW4 / Oasis）用で、この Kindle（カーネル {1}）にはインストールできません。何も変更していません。PW6 / Colorsoft は VeraDroid-Offline.zip、PW5 / KT5 / KT6 / Scribe は VeraDroid-Offline-Experimental.zip を使ってください
Update/install failed, nothing changed / 安装失败（代码 {0}）：这个安装包的系统是给“{1}”类机型编的，这台 Kindle 是“{2}”类，不能装	Install failed (code {0}), nothing changed: This package's system is built for "{1}" class models; this Kindle is "{2}" class, can't install	インストール失敗（コード {0}）、何も変更していません：このパッケージのシステムは「{1}」系の機種向けです。この Kindle は「{2}」系のため、インストールできません
Update/install failed, nothing changed / 安装失败（代码 {0}）：空间不够：安装需要约 {1} MB，现在只有 {2} MB。什么都没有删除	Install failed (code {0}), nothing changed: Not enough space: install needs about {1} MB, only {2} MB free. Nothing was deleted	インストール失敗（コード {0}）、何も変更していません：容量不足：インストールには約 {1} MB 必要ですが、空きは {2} MB だけです。何も削除していません
Update/install failed, nothing changed / 安装失败（代码 {0}）：空间不够做书库备份（需要约 {1} MB）。什么都没有改动；请先把一些书拷到电脑上再装	Install failed (code {0}), nothing changed: Not enough space to back up the library (needs about {1} MB). Nothing was changed; copy some books to a computer first, then install	インストール失敗（コード {0}）、何も変更していません：ライブラリのバックアップに必要な容量がありません（約 {1} MB 必要）。何も変更していません。先に本の一部をパソコンにコピーしてからインストールしてください
Update/install failed, nothing changed / 安装失败（代码 {0}）：安装前的书库备份没做成（{1}），为了安全没有继续。什么都没有改动，旧版本照常用；可以过一会儿再点一次更新，或用离线包安装	Install failed (code {0}), nothing changed: The pre-install library backup failed ({1}), so the install stopped for safety. Nothing was changed and the old version still works; tap update again later, or install with the offline package	インストール失敗（コード {0}）、何も変更していません：インストール前のライブラリのバックアップに失敗したため（{1}）、安全のため中止しました。何も変更しておらず、旧バージョンはそのまま使えます。しばらくしてからもう一度更新をタップするか、オフラインパッケージでインストールしてください
Update/install failed, nothing changed / 安装失败（代码 {0}）：{1}	Install failed (code {0}), nothing changed: {1}	インストール失敗（コード {0}）、何も変更していません：{1}
Update/install failed / 安装失败（代码 {0}）：{1}	Install failed (code {0}): {1}	インストール失敗（コード {0}）：{1}
安装失败（代码 {0}）：空间不够，无法下载安装包：需要约 {1} MB（安装包+余量），下载目录只剩 {2} MB；用户存储(/mnt/base-us)只剩 {3} MB。没有改动任何文件，请清理空间后重试	Install failed (code {0}): Not enough space to download the package: needs about {1} MB (package + margin), only {2} MB left in the download folder; only {3} MB left in user storage (/mnt/base-us). No files were changed; free some space and try again	インストール失敗（コード {0}）：容量不足でパッケージをダウンロードできません：約 {1} MB 必要（パッケージ＋余裕分）、ダウンロード先の残りは {2} MB、ユーザーストレージ（/mnt/base-us）の残りは {3} MB。ファイルは何も変更していません。空きを作ってから再試行してください
安装失败（代码 {0}）：空间不够，无法下载安装包：需要约 {1} MB（安装包+余量），下载目录只剩 {2} MB。没有改动任何文件，请清理空间后重试	Install failed (code {0}): Not enough space to download the package: needs about {1} MB (package + margin), only {2} MB left in the download folder. No files were changed; free some space and try again	インストール失敗（コード {0}）：容量不足でパッケージをダウンロードできません：約 {1} MB 必要（パッケージ＋余裕分）、ダウンロード先の残りは {2} MB。ファイルは何も変更していません。空きを作ってから再試行してください
安装失败（代码 {0}）：空间不够，无法下载安装包：需要约 {1} MB（安装包+余量），用户存储(/mnt/base-us)只剩 {2} MB。没有改动任何文件，请清理空间后重试	Install failed (code {0}): Not enough space to download the package: needs about {1} MB (package + margin), only {2} MB left in user storage (/mnt/base-us). No files were changed; free some space and try again	インストール失敗（コード {0}）：容量不足でパッケージをダウンロードできません：約 {1} MB 必要（パッケージ＋余裕分）、ユーザーストレージ（/mnt/base-us）の残りは {2} MB。ファイルは何も変更していません。空きを作ってから再試行してください
安装失败（代码 {0}）：下载目录只剩 {1} MB；用户存储(/mnt/base-us)只剩 {2} MB	Install failed (code {0}): only {1} MB left in the download folder; only {2} MB left in user storage (/mnt/base-us)	インストール失敗（コード {0}）：ダウンロード先の残りは {1} MB、ユーザーストレージ（/mnt/base-us）の残りは {2} MB
安装失败（代码 {0}）：下载目录只剩 {1} MB	Install failed (code {0}): only {1} MB left in the download folder	インストール失敗（コード {0}）：ダウンロード先の残りは {1} MB
安装失败（代码 {0}）：用户存储(/mnt/base-us)只剩 {1} MB	Install failed (code {0}): only {1} MB left in user storage (/mnt/base-us)	インストール失敗（コード {0}）：ユーザーストレージ（/mnt/base-us）の残りは {1} MB
安装失败（代码 {0}）：系统盘空间不够：这次更新需要约 {1} MB，系统盘里只有 {2} MB（Kindle 剩余空间只有 {3} MB）。还没有下载和备份，什么都没改。可以在 设置 → 存储空间 里把系统盘扩大，或删掉不用的应用后再更新	Install failed (code {0}): System disk too small: this update needs about {1} MB, the system disk has only {2} MB (only {3} MB free on the Kindle). Nothing downloaded or backed up yet, nothing changed. Expand the system disk in Settings → Storage, or remove unused apps, then update	インストール失敗（コード {0}）：システムディスクの容量不足：今回の更新には約 {1} MB 必要ですが、空きは {2} MB だけです（Kindle の空きは {3} MB だけ）。まだダウンロードもバックアップもしておらず、何も変更していません。設定 → ストレージ でシステムディスクを拡張するか、使わないアプリを削除してから更新してください
安装失败（代码 {0}）：系统盘空间不够：这次更新需要约 {1} MB，系统盘里只有 {2} MB（{3}）。还没有下载和备份，什么都没改。可以在 设置 → 存储空间 里把系统盘扩大，或删掉不用的应用后再更新	Install failed (code {0}): System disk too small: this update needs about {1} MB, the system disk has only {2} MB ({3}). Nothing downloaded or backed up yet, nothing changed. Expand the system disk in Settings → Storage, or remove unused apps, then update	インストール失敗（コード {0}）：システムディスクの容量不足：今回の更新には約 {1} MB 必要ですが、空きは {2} MB だけです（{3}）。まだダウンロードもバックアップもしておらず、何も変更していません。設定 → ストレージ でシステムディスクを拡張するか、使わないアプリを削除してから更新してください
安装失败（代码 {0}）：Kindle 剩余空间只有 {1} MB	Install failed (code {0}): only {1} MB free on the Kindle	インストール失敗（コード {0}）：Kindle の空きは {1} MB だけ
安装失败（代码 {0}）：{1} 下面还有挂载（上次的 VeraDroid 没有停干净）。为了不误删 Kindle 的书，安装已停止：请重启 Kindle 后再装	Install failed (code {0}): {1} still has mounts under it (VeraDroid didn't stop cleanly last time). Install stopped to avoid deleting Kindle books by mistake: restart the Kindle, then install	インストール失敗（コード {0}）：{1} の下にまだマウントがあります（前回 VeraDroid が正しく停止していません）。Kindle の本を誤って削除しないようインストールを中止しました：Kindle を再起動してからインストールしてください
安装失败（代码 {0}）：固件 {1} 太旧；VeraDroid 需要 {2} 或更新	Install failed (code {0}): Firmware {1} is too old; VeraDroid needs {2} or later	インストール失敗（コード {0}）：ファームウェア {1} は古すぎます。VeraDroid には {2} 以降が必要です
安装失败（代码 {0}）：这台 Kindle 的内核（{1}）没有 binder，VeraDroid 不能运行；本机未改动	Install failed (code {0}): This Kindle's kernel ({1}) has no binder, so VeraDroid can't run; nothing on this device was changed	インストール失敗（コード {0}）：この Kindle のカーネル（{1}）には binder がないため VeraDroid は動きません。この端末は変更していません
安装失败（代码 {0}）：这台 Kindle 的固件（{1}）内核还没有适配，暂时不能安装（不是 Wi-Fi 或空间问题，什么都没有改动）。请把这条信息发给我们：{2}	Install failed (code {0}): This Kindle's firmware ({1}) kernel isn't supported yet and can't be installed for now (not a Wi-Fi or storage problem; nothing was changed). Please send us this info: {2}	インストール失敗（コード {0}）：この Kindle のファームウェア（{1}）のカーネルはまだ未対応のため、今はインストールできません（Wi-Fi や容量の問題ではなく、何も変更していません）。次の情報を送ってください：{2}
安装失败（代码 {0}）：缺少命令 {1}	Install failed (code {0}): Missing command {1}	インストール失敗（コード {0}）：コマンド {1} がありません
安装失败（代码 {0}）：/mnt/base-us 是 {1}，不能保存 Android 的符号链接	Install failed (code {0}): /mnt/base-us is {1} and can't store Android's symlinks	インストール失敗（コード {0}）：/mnt/base-us は {1} のため、Android のシンボリックリンクを保存できません
安装失败（代码 {0}）：Kindle 空间不够：至少需要约 {1} MB，现在只有 {2} MB	Install failed (code {0}): Not enough space on the Kindle: needs at least about {1} MB, only {2} MB free	インストール失敗（コード {0}）：Kindle の容量不足：少なくとも約 {1} MB 必要ですが、空きは {2} MB だけです
安装失败（代码 {0}）：mkfs.{1} 失败	Install failed (code {0}): mkfs.{1} failed	インストール失敗（コード {0}）：mkfs.{1} に失敗しました
安装失败（代码 {0}）：系统镜像下载失败（curl {1}）。什么都没有改动	Install failed (code {0}): System image download failed (curl {1}). Nothing was changed	インストール失敗（コード {0}）：システムイメージのダウンロードに失敗しました（curl {1}）。何も変更していません
安装失败（代码 {0}）：系统镜像下载失败（curl {1}）	Install failed (code {0}): System image download failed (curl {1})	インストール失敗（コード {0}）：システムイメージのダウンロードに失敗しました（curl {1}）
安装失败（代码 {0}）：安装包下载失败（curl {1}）	Install failed (code {0}): Package download failed (curl {1})	インストール失敗（コード {0}）：パッケージのダウンロードに失敗しました（curl {1}）
安装失败（代码 {0}）：下载不完整（{1} bytes）	Install failed (code {0}): Download incomplete ({1} bytes)	インストール失敗（コード {0}）：ダウンロードが不完全です（{1} bytes）
安装失败（代码 {0}）：这个安装包不是老机型用的。这台 Kindle（内核 {1}）请用 VeraDroid-Offline-Legacy.zip / This package is not for older Kindles: use VeraDroid-Offline-Legacy.zip on this Kindle	Install failed (code {0}): This package is not for older Kindles: use VeraDroid-Offline-Legacy.zip on this Kindle (kernel {1})	インストール失敗（コード {0}）：このパッケージは旧機種用ではありません。この Kindle（カーネル {1}）では VeraDroid-Offline-Legacy.zip を使ってください
安装失败（代码 {0}）：这个离线包是老机型（PW2 / PW3 / Voyage / PW4 / Oasis）用的，这台 Kindle（内核 {1}）不能装，本机未改动。PW6 / Colorsoft 请用 VeraDroid-Offline.zip，PW5 / KT5 / KT6 / Scribe 请用 VeraDroid-Offline-Experimental.zip / This package is for older Kindles (Legacy) and cannot be installed here; nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	Install failed (code {0}): This package is for older Kindles (Legacy) and can't be installed on this Kindle (kernel {1}); nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	インストール失敗（コード {0}）：このパッケージは旧機種（PW2 / PW3 / Voyage / PW4 / Oasis）用で、この Kindle（カーネル {1}）にはインストールできません。何も変更していません。PW6 / Colorsoft は VeraDroid-Offline.zip、PW5 / KT5 / KT6 / Scribe は VeraDroid-Offline-Experimental.zip を使ってください
安装失败（代码 {0}）：这个安装包是老机型（PW2 / PW3 / Voyage / PW4 / Oasis）用的，这台 Kindle（内核 {1}）不能装，本机未改动。PW6 / Colorsoft 请用 VeraDroid-Offline.zip，PW5 / KT5 / KT6 / Scribe 请用 VeraDroid-Offline-Experimental.zip / This package is for older Kindles (Legacy) and cannot be installed here; nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	Install failed (code {0}): This package is for older Kindles (Legacy) and can't be installed on this Kindle (kernel {1}); nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	インストール失敗（コード {0}）：このパッケージは旧機種（PW2 / PW3 / Voyage / PW4 / Oasis）用で、この Kindle（カーネル {1}）にはインストールできません。何も変更していません。PW6 / Colorsoft は VeraDroid-Offline.zip、PW5 / KT5 / KT6 / Scribe は VeraDroid-Offline-Experimental.zip を使ってください
安装失败（代码 {0}）：这个安装包的系统是给“{1}”类机型编的，这台 Kindle 是“{2}”类，不能装	Install failed (code {0}): This package's system is built for "{1}" class models; this Kindle is "{2}" class, can't install	インストール失敗（コード {0}）：このパッケージのシステムは「{1}」系の機種向けです。この Kindle は「{2}」系のため、インストールできません
安装失败（代码 {0}）：空间不够：安装需要约 {1} MB，现在只有 {2} MB。什么都没有删除	Install failed (code {0}): Not enough space: install needs about {1} MB, only {2} MB free. Nothing was deleted	インストール失敗（コード {0}）：容量不足：インストールには約 {1} MB 必要ですが、空きは {2} MB だけです。何も削除していません
安装失败（代码 {0}）：空间不够做书库备份（需要约 {1} MB）。什么都没有改动；请先把一些书拷到电脑上再装	Install failed (code {0}): Not enough space to back up the library (needs about {1} MB). Nothing was changed; copy some books to a computer first, then install	インストール失敗（コード {0}）：ライブラリのバックアップに必要な容量がありません（約 {1} MB 必要）。何も変更していません。先に本の一部をパソコンにコピーしてからインストールしてください
安装失败（代码 {0}）：安装前的书库备份没做成（{1}），为了安全没有继续。什么都没有改动，旧版本照常用；可以过一会儿再点一次更新，或用离线包安装	Install failed (code {0}): The pre-install library backup failed ({1}), so the install stopped for safety. Nothing was changed and the old version still works; tap update again later, or install with the offline package	インストール失敗（コード {0}）：インストール前のライブラリのバックアップに失敗したため（{1}）、安全のため中止しました。何も変更しておらず、旧バージョンはそのまま使えます。しばらくしてからもう一度更新をタップするか、オフラインパッケージでインストールしてください
安装失败（代码 {0}）：{1}	Install failed (code {0}): {1}	インストール失敗（コード {0}）：{1}
# == 失败原因（die 的参数，出现在“原因：…”和老机型的说明里） ==
系统盘还在被上次的进程占用：请重启 Kindle 后再安装	The system disk is still in use by a previous process: restart the Kindle, then install	システムディスクが前回のプロセスに使われたままです：Kindle を再起動してからインストールしてください
空间不够，无法下载安装包：需要约 {0} MB（安装包+余量），下载目录只剩 {1} MB；用户存储(/mnt/base-us)只剩 {2} MB。没有改动任何文件，请清理空间后重试	Not enough space to download the package: needs about {0} MB (package + margin), only {1} MB left in the download folder; only {2} MB left in user storage (/mnt/base-us). No files were changed; free some space and try again	容量不足でパッケージをダウンロードできません：約 {0} MB 必要（パッケージ＋余裕分）、ダウンロード先の残りは {1} MB、ユーザーストレージ（/mnt/base-us）の残りは {2} MB。ファイルは何も変更していません。空きを作ってから再試行してください
空间不够，无法下载安装包：需要约 {0} MB（安装包+余量），下载目录只剩 {1} MB。没有改动任何文件，请清理空间后重试	Not enough space to download the package: needs about {0} MB (package + margin), only {1} MB left in the download folder. No files were changed; free some space and try again	容量不足でパッケージをダウンロードできません：約 {0} MB 必要（パッケージ＋余裕分）、ダウンロード先の残りは {1} MB。ファイルは何も変更していません。空きを作ってから再試行してください
空间不够，无法下载安装包：需要约 {0} MB（安装包+余量），用户存储(/mnt/base-us)只剩 {1} MB。没有改动任何文件，请清理空间后重试	Not enough space to download the package: needs about {0} MB (package + margin), only {1} MB left in user storage (/mnt/base-us). No files were changed; free some space and try again	容量不足でパッケージをダウンロードできません：約 {0} MB 必要（パッケージ＋余裕分）、ユーザーストレージ（/mnt/base-us）の残りは {1} MB。ファイルは何も変更していません。空きを作ってから再試行してください
下载目录只剩 {0} MB；用户存储(/mnt/base-us)只剩 {1} MB	only {0} MB left in the download folder; only {1} MB left in user storage (/mnt/base-us)	ダウンロード先の残りは {0} MB、ユーザーストレージ（/mnt/base-us）の残りは {1} MB
下载目录只剩 {0} MB	only {0} MB left in the download folder	ダウンロード先の残りは {0} MB
用户存储(/mnt/base-us)只剩 {0} MB	only {0} MB left in user storage (/mnt/base-us)	ユーザーストレージ（/mnt/base-us）の残りは {0} MB
系统盘空间不够：这次更新需要约 {0} MB，系统盘里只有 {1} MB（Kindle 剩余空间只有 {2} MB）。还没有下载和备份，什么都没改。可以在 设置 → 存储空间 里把系统盘扩大，或删掉不用的应用后再更新	System disk too small: this update needs about {0} MB, the system disk has only {1} MB (only {2} MB free on the Kindle). Nothing downloaded or backed up yet, nothing changed. Expand the system disk in Settings → Storage, or remove unused apps, then update	システムディスクの容量不足：今回の更新には約 {0} MB 必要ですが、空きは {1} MB だけです（Kindle の空きは {2} MB だけ）。まだダウンロードもバックアップもしておらず、何も変更していません。設定 → ストレージ でシステムディスクを拡張するか、使わないアプリを削除してから更新してください
系统盘空间不够：这次更新需要约 {0} MB，系统盘里只有 {1} MB（{2}）。还没有下载和备份，什么都没改。可以在 设置 → 存储空间 里把系统盘扩大，或删掉不用的应用后再更新	System disk too small: this update needs about {0} MB, the system disk has only {1} MB ({2}). Nothing downloaded or backed up yet, nothing changed. Expand the system disk in Settings → Storage, or remove unused apps, then update	システムディスクの容量不足：今回の更新には約 {0} MB 必要ですが、空きは {1} MB だけです（{2}）。まだダウンロードもバックアップもしておらず、何も変更していません。設定 → ストレージ でシステムディスクを拡張するか、使わないアプリを削除してから更新してください
FAT 上系统盘最大 4 GB	system disk is limited to 4 GB on FAT	FAT ではシステムディスクは最大 4 GB
Kindle 剩余空间只有 {0} MB	only {0} MB free on the Kindle	Kindle の空きは {0} MB だけ
自动扩容已关闭	auto-expand is off	自動拡張はオフ
老机型不能在 Android 运行时扩大系统盘	older models can't expand the system disk while Android runs	旧機種は Android の動作中にシステムディスクを拡張できません
扩大后还是不够	still not enough after expanding	拡張しても足りません
{0} 下面还有挂载（上次的 VeraDroid 没有停干净）。为了不误删 Kindle 的书，安装已停止：请重启 Kindle 后再装	{0} still has mounts under it (VeraDroid didn't stop cleanly last time). Install stopped to avoid deleting Kindle books by mistake: restart the Kindle, then install	{0} の下にまだマウントがあります（前回 VeraDroid が正しく停止していません）。Kindle の本を誤って削除しないようインストールを中止しました：Kindle を再起動してからインストールしてください
固件 {0} 太旧；VeraDroid 需要 {1} 或更新	Firmware {0} is too old; VeraDroid needs {1} or later	ファームウェア {0} は古すぎます。VeraDroid には {1} 以降が必要です
固件 {0} 低于新装要求的 {1}，但这台机器已经装着并且开过机：继续更新	Firmware {0} is below the {1} needed for a new install, but VeraDroid is already installed and has booted on this Kindle: continuing with the update	ファームウェア {0} は新規インストールに必要な {1} より古いですが、この Kindle にはインストール済みで起動した実績があるため、更新を続けます
这台 Kindle 的内核（{0}）没有 binder，VeraDroid 不能运行；本机未改动	This Kindle's kernel ({0}) has no binder, so VeraDroid can't run; nothing on this device was changed	この Kindle のカーネル（{0}）には binder がないため VeraDroid は動きません。この端末は変更していません
这台 Kindle 的固件（{0}）内核还没有适配，暂时不能安装（不是 Wi-Fi 或空间问题，什么都没有改动）。请把这条信息发给我们：{1}	This Kindle's firmware ({0}) kernel isn't supported yet and can't be installed for now (not a Wi-Fi or storage problem; nothing was changed). Please send us this info: {1}	この Kindle のファームウェア（{0}）のカーネルはまだ未対応のため、今はインストールできません（Wi-Fi や容量の問題ではなく、何も変更していません）。次の情報を送ってください：{1}
需要 root/越狱环境	Needs root / a jailbroken Kindle	root / 脱獄（ジェイルブレイク）環境が必要です
缺少命令 {0}	Missing command {0}	コマンド {0} がありません
/mnt/base-us 不可写；这个越狱方式可能不兼容	/mnt/base-us is not writable; this jailbreak may not be compatible	/mnt/base-us に書き込めません。この脱獄方法は対応していない可能性があります
/mnt/base-us 是 {0}，不能保存 Android 的符号链接	/mnt/base-us is {0} and can't store Android's symlinks	/mnt/base-us は {0} のため、Android のシンボリックリンクを保存できません
缺少 /dev/shm	Missing /dev/shm	/dev/shm がありません
Kindle 空间不够：至少需要约 {0} MB，现在只有 {1} MB	Not enough space on the Kindle: needs at least about {0} MB, only {1} MB free	Kindle の容量不足：少なくとも約 {0} MB 必要ですが、空きは {1} MB だけです
Kindle 空间不够：至少需要约 {0} MB，现在只有 {1} MB，还差 {2} MB。请清理一些书或文件后重试	Not enough space on the Kindle: needs at least about {0} MB, only {1} MB free, {2} MB short. Remove some books or files, then try again	Kindle の容量不足：少なくとも約 {0} MB 必要ですが、空きは {1} MB で、あと {2} MB 足りません。本やファイルを整理してからもう一度お試しください
空间不够：安装需要约 {0} MB，现在只有 {1} MB，还差 {2} MB。还没有下载，请清理一些书或文件后重试	Not enough space: the install needs about {0} MB, only {1} MB free, {2} MB short. Nothing was downloaded; remove some books or files, then try again	容量不足：インストールには約 {0} MB 必要ですが、空きは {1} MB で、あと {2} MB 足りません。まだダウンロードしていません。本やファイルを整理してからもう一度お試しください
空间不够做书库备份：需要约 {0} MB，还差 {1} MB。请先把一些书拷到电脑上再装	Not enough space to back up the library: needs about {0} MB, {1} MB short. Copy some books to a computer first, then install	ライブラリのバックアップに必要な容量がありません：約 {0} MB 必要で、あと {1} MB 足りません。先に本をパソコンへ移してからインストールしてください
已经建好的系统盘文件 veradroid-sys.img（{0} MB）留在 Kindle 上，下次安装直接接着用。不装了可以删掉：KUAL → VeraDroid → 清理残留空间，或用 USB 连电脑删掉根目录的这个文件	The system disk file veradroid-sys.img ({0} MB) stays on the Kindle and is reused by the next install. To remove it: KUAL → VeraDroid → reclaim space, or delete the file from the top folder over USB	作成済みのシステムディスク veradroid-sys.img（{0} MB）は Kindle に残り、次回のインストールで使われます。不要なら KUAL → VeraDroid →「清理残留空间」、または USB 接続でルートのこのファイルを削除してください
安装前备份的文件清单做不出来	Couldn't build the file list for the pre-install backup	インストール前バックアップのファイル一覧を作成できませんでした
无法创建系统盘	Can't create the system disk	システムディスクを作成できません
mkfs.{0} 失败	mkfs.{0} failed	mkfs.{0} に失敗しました
正在修复系统盘…	Repairing the system disk…	システムディスクを修復しています…
无法挂载 ext4 系统盘	Can't mount the ext4 system disk	ext4 システムディスクをマウントできません
无法重新挂载 ext4 系统盘	Can't remount the ext4 system disk	ext4 システムディスクを再マウントできません
系统镜像下载失败（curl {0}）。什么都没有改动	System image download failed (curl {0}). Nothing was changed	システムイメージのダウンロードに失敗しました（curl {0}）。何も変更していません
系统镜像下载失败（curl {0}）	System image download failed (curl {0})	システムイメージのダウンロードに失敗しました（curl {0}）
安装系统镜像失败（rootfs）	Installing the system image failed (rootfs)	システムイメージのインストールに失敗しました（rootfs）
解压 Android rootfs 失败（空间不足？）	Unpacking the Android rootfs failed (out of space?)	Android rootfs の展開に失敗しました（容量不足？）
Android rootfs 不完整（缺少 /system/bin/sh）	Android rootfs is incomplete (missing /system/bin/sh)	Android rootfs が不完全です（/system/bin/sh がありません）
写入 libandroid_runtime 失败	Writing libandroid_runtime failed	libandroid_runtime の書き込みに失敗しました
写入 VeraIME 失败	Writing VeraIME failed	VeraIME の書き込みに失敗しました
写入 VeraHome 失败	Writing VeraHome failed	VeraHome の書き込みに失敗しました
无法读取离线安装包	Can't read the offline package	オフラインパッケージを読み込めません
无法连接更新服务器（查询版本失败）	Can't connect to the update server (version check failed)	アップデートサーバーに接続できません（バージョン確認に失敗）
无法连接更新服务器	Can't connect to the update server	アップデートサーバーに接続できません
服务器没有可用的安装包	The server has no package available	サーバーに利用できるパッケージがありません
存储空间不够，安装包下载失败：下载目录的剩余空间放不下安装包，半截文件已清理，没有改动任何文件。请删掉一些书或文件后再试	Not enough storage, package download failed: the download folder can't hold the package. The partial file was removed and no files were changed. Delete some books or files and try again	ストレージ不足でパッケージのダウンロードに失敗しました：ダウンロード先にパッケージが入りません。途中のファイルは削除済みで、ほかのファイルは何も変更していません。本やファイルを削除してから再試行してください
安装包下载失败（curl {0}）	Package download failed (curl {0})	パッケージのダウンロードに失敗しました（curl {0}）
下载不完整（{0} bytes）	Download incomplete ({0} bytes)	ダウンロードが不完全です（{0} bytes）
离线安装包已损坏（SHA-256 校验失败）：请重新下载、完整拷进 documents（拷完先安全弹出）后再试	Offline package is damaged (SHA-256 check failed): download it again, copy it fully into documents (safely eject afterwards), then try again	オフラインパッケージが壊れています（SHA-256 検証に失敗）：再ダウンロードして documents に完全にコピーし（コピー後は安全に取り外し）、再試行してください
离线安装包已损坏（gzip 校验失败）：请重新下载、完整拷进 documents（拷完先安全弹出）后再试	Offline package is damaged (gzip check failed): download it again, copy it fully into documents (safely eject afterwards), then try again	オフラインパッケージが壊れています（gzip 検証に失敗）：再ダウンロードして documents に完全にコピーし（コピー後は安全に取り外し）、再試行してください
SHA-256 校验失败	SHA-256 check failed	SHA-256 検証に失敗しました
解压安装包失败	Unpacking the package failed	パッケージの展開に失敗しました
安装包结构不对	Package layout is wrong	パッケージの構成が正しくありません
这个安装包不是老机型用的。这台 Kindle（内核 {0}）请用 VeraDroid-Offline-Legacy.zip / This package is not for older Kindles: use VeraDroid-Offline-Legacy.zip on this Kindle	This package is not for older Kindles: use VeraDroid-Offline-Legacy.zip on this Kindle (kernel {0})	このパッケージは旧機種用ではありません。この Kindle（カーネル {0}）では VeraDroid-Offline-Legacy.zip を使ってください
这个离线包是老机型（PW2 / PW3 / Voyage / PW4 / Oasis）用的，这台 Kindle（内核 {0}）不能装，本机未改动。PW6 / Colorsoft 请用 VeraDroid-Offline.zip，PW5 / KT5 / KT6 / Scribe 请用 VeraDroid-Offline-Experimental.zip / This package is for older Kindles (Legacy) and cannot be installed here; nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	This package is for older Kindles (Legacy) and can't be installed on this Kindle (kernel {0}); nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	このパッケージは旧機種（PW2 / PW3 / Voyage / PW4 / Oasis）用で、この Kindle（カーネル {0}）にはインストールできません。何も変更していません。PW6 / Colorsoft は VeraDroid-Offline.zip、PW5 / KT5 / KT6 / Scribe は VeraDroid-Offline-Experimental.zip を使ってください
这个安装包是老机型（PW2 / PW3 / Voyage / PW4 / Oasis）用的，这台 Kindle（内核 {0}）不能装，本机未改动。PW6 / Colorsoft 请用 VeraDroid-Offline.zip，PW5 / KT5 / KT6 / Scribe 请用 VeraDroid-Offline-Experimental.zip / This package is for older Kindles (Legacy) and cannot be installed here; nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	This package is for older Kindles (Legacy) and can't be installed on this Kindle (kernel {0}); nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)	このパッケージは旧機種（PW2 / PW3 / Voyage / PW4 / Oasis）用で、この Kindle（カーネル {0}）にはインストールできません。何も変更していません。PW6 / Colorsoft は VeraDroid-Offline.zip、PW5 / KT5 / KT6 / Scribe は VeraDroid-Offline-Experimental.zip を使ってください
这个离线包是 PW6 用的。这台 Kindle 请用“其他机型（Experimental）”安装包	This offline package is for the PW6. Use the "Other models (Experimental)" package on this Kindle	このオフラインパッケージは PW6 用です。この Kindle では「その他の機種（Experimental）」パッケージを使ってください
这个离线包是给 PW5 / KT5 / KT6 用的。这台 Kindle 请用 VeraDroid 安装包	This offline package is for the PW5 / KT5 / KT6. Use the VeraDroid package on this Kindle	このオフラインパッケージは PW5 / KT5 / KT6 用です。この Kindle では VeraDroid パッケージを使ってください
这个安装包的系统是给“{0}”类机型编的，这台 Kindle 是“{1}”类，不能装	This package's system is built for "{0}" class models; this Kindle is "{1}" class, can't install	このパッケージのシステムは「{0}」系の機種向けです。この Kindle は「{1}」系のため、インストールできません
空间不够：安装需要约 {0} MB，现在只有 {1} MB。什么都没有删除	Not enough space: install needs about {0} MB, only {1} MB free. Nothing was deleted	容量不足：インストールには約 {0} MB 必要ですが、空きは {1} MB だけです。何も削除していません
安装前备份的文件清单做不出来。什么都没有改动	Couldn't build the file list for the pre-install backup. Nothing was changed	インストール前バックアップのファイル一覧を作成できませんでした。何も変更していません
空间不够做书库备份（需要约 {0} MB）。什么都没有改动；请先把一些书拷到电脑上再装	Not enough space to back up the library (needs about {0} MB). Nothing was changed; copy some books to a computer first, then install	ライブラリのバックアップに必要な容量がありません（約 {0} MB 必要）。何も変更していません。先に本の一部をパソコンにコピーしてからインストールしてください
安装前的书库备份没做成（{0}），为了安全没有继续。什么都没有改动，旧版本照常用；可以过一会儿再点一次更新，或用离线包安装	The pre-install library backup failed ({0}), so the install stopped for safety. Nothing was changed and the old version still works; tap update again later, or install with the offline package	インストール前のライブラリのバックアップに失敗したため（{0}）、安全のため中止しました。何も変更しておらず、旧バージョンはそのまま使えます。しばらくしてからもう一度更新をタップするか、オフラインパッケージでインストールしてください
原因见 veradroid/logs/install-detail.log	see veradroid/logs/install-detail.log	原因は veradroid/logs/install-detail.log を参照
# == 笼统句式（开头是变量的放最后） ==
{0}（详细办法：veradroid.wenjin.jp/err/{1}）	{0} (details: veradroid.wenjin.jp/err/{1})	{0}（詳しい対処法：veradroid.wenjin.jp/err/{1}）
{0} / {1} MB · 已用 {2}	{0} / {1} MB · {2} elapsed	{0} / {1} MB · 経過 {2}
{0} · 剩余时间：等网络恢复	{0} · Time left: waiting for the network	{0} · 残り時間：ネットワーク回復待ち
{0} · 剩余 {1}	{0} · {1} left	{0} · 残り {1}
{0} MB 已下好	{0} MB downloaded	{0} MB ダウンロード済み
已用 {0} · 一般要 {1} 左右	{0} elapsed · usually about {1}	経過 {0} · 通常は約 {1}
已用 {0}	{0} elapsed	経過 {0}
{0}  ·  正在进行	{0}  ·  In progress	{0}  ·  実行中
{0}  ·  完成	{0}  ·  Done	{0}  ·  完了
已安装 VeraDroid {0}	VeraDroid {0} installed	VeraDroid {0} をインストールしました
Backup {0} / 备份 · 已用 {1}	Backup {0} · {1} elapsed	バックアップ {0} · 経過 {1}
{0} · 已用 {1}	{0} · {1} elapsed	{0} · 経過 {1}
# END vp_tab
VP_TAB_END
}
vp_ref() { # x y w h [waveform]：局部刷新（不闪）
    VP_REF=$((VP_REF + 1))
    "$VP_FB" -q -W "${5:-GL16}" -s "top=$2,left=$1,width=$3,height=$4" >/dev/null 2>&1 || true
}
# 极简细黑线框（对齐现代简约方格桌面风格，无投影、无双线内框）：x y w h
vp_frame() {
    st_=$(vp_sc 2); [ $st_ -ge 2 ] || st_=2
    vp_r "$1" "$2" "$3" "$4" BLACK
    vp_r $(($1 + st_)) $(($2 + st_)) $(($3 - 2 * st_)) $(($4 - 2 * st_)) WHITE
}
# 版面（按 1272 宽的 PW6 定，其余按宽度等比；四种屏幕的宽高比都在 0.73–0.75，竖向同样按宽度缩）
vp_geom() {
    G_M=$(vp_sc 64); G_BW=$((VP_W - 2 * G_M)); G_SH=0; G_ST=$(vp_sc 2); [ $G_ST -ge 2 ] || G_ST=2
    G_HY=$(vp_sc 100); G_HH=$(vp_sc 220)
    G_SY=$(vp_sc 360); G_SHH=$(vp_sc 600)
    G_LY=$(vp_sc 1000); G_RH=$(vp_sc 60)
    G_PAD=$(vp_sc 36)
    G_BARY=$((G_SY + $(vp_sc 224))); G_BARH=$(vp_sc 36)
    G_BX=$((G_M + G_PAD)); G_BARW=$((G_BW - G_SH - 2 * G_PAD))
    G_GAP=$(vp_sc 6); G_CW=$(( (G_BARW - G_GAP * (VP_N - 1)) / VP_N ))
    G_PCTX=$((G_M + G_BW - G_SH - G_PAD - $(vp_sc 240))); G_PCTY=$((G_SY + $(vp_sc 96))); G_PCTW=$(vp_sc 240); G_PCTH=$(vp_sc 108)
    G_I1Y=$((G_SY + $(vp_sc 296))); G_I1H=$(vp_sc 58)
    G_I2Y=$((G_SY + $(vp_sc 368))); G_I2H=$(vp_sc 196)
    G_IX=$G_BX; G_IW=$G_BARW
}
vp_cell() { # i filled(0/1)
    x=$((G_BX + $1 * (G_CW + G_GAP))); b=$(vp_sc 2); [ $b -ge 1 ] || b=1
    vp_r $x $G_BARY $G_CW $G_BARH BLACK
    [ "$2" = 1 ] || vp_r $((x + b)) $((G_BARY + b)) $((G_CW - 2 * b)) $((G_BARH - 2 * b)) WHITE
}
vp_bar_all() { i=0; while [ $i -lt $VP_N ]; do f=0; [ $i -lt "${1:-0}" ] && f=1; vp_cell $i $f; i=$((i + 1)); done; }
vp_idx() { i=1; for s in $VP_STEPS; do [ "$s" = "$1" ] && { echo $i; return; }; i=$((i + 1)); done; echo 0; }
vp_nsteps() { set -- $VP_STEPS; echo $#; }
# 步骤列表的一行：id 状态（done / cur / todo）
vp_row() {
    i=$(vp_idx "$1"); y=$((G_LY + $(vp_sc 66) + (i - 1) * G_RH)); x=$((G_M + G_ST + $(vp_sc 6))); w=$((G_BW - G_SH - 2 * G_ST - $(vp_sc 12)))
    sq=$(vp_sc 30); sx=$((G_M + $(vp_sc 40))); sy=$((y + (G_RH - sq) / 2)); tx=$((G_M + $(vp_sc 96)))
    if [ "$2" = cur ]; then
        vp_r $x $((y + 2)) $w $((G_RH - 4)) BLACK
        vp_r $((sx + $(vp_sc 6))) $((sy + $(vp_sc 6))) $((sq - $(vp_sc 12))) $((sq - $(vp_sc 12))) WHITE
        vp_t $tx $((y + $(vp_sc 8))) $((w - tx + x - $(vp_sc 10))) $((G_RH - $(vp_sc 16))) $(vp_sc 34) "$VP_FZB" WHITE BLACK 0 "$(vp_label "$1")  ·  正在进行"
    else
        vp_r $x $((y + 2)) $w $((G_RH - 4)) WHITE
        vp_r $sx $sy $sq $sq BLACK
        b=$(vp_sc 4); [ $b -ge 2 ] || b=2
        [ "$2" = done ] || vp_r $((sx + b)) $((sy + b)) $((sq - 2 * b)) $((sq - 2 * b)) WHITE
        t="$(vp_label "$1")"; [ "$2" = done ] && t="$t  ·  完成"
        f=$VP_FZR; [ "$2" = done ] && f=$VP_FZB
        vp_t $tx $((y + $(vp_sc 8))) $((w - tx + x - $(vp_sc 10))) $((G_RH - $(vp_sc 16))) $(vp_sc 32) "$f" BLACK WHITE 0 "$t"
    fi
}
vp_rows() { past=1; [ "$(vp_idx "$VP_CUR")" -gt 0 ] || past=; for s in $VP_STEPS; do if [ "$s" = "$VP_CUR" ]; then vp_row $s cur; past=; elif [ -n "$past" ]; then vp_row $s done; else vp_row $s todo; fi; done; }
# 步骤框（极简细线标题条 + 步骤名 + 百分比 + 纤细方格进度条 + 两块说明文字）
vp_stepbox() {
    bx=$G_M; by=$G_SY; bw=$G_BW
    vp_r $((bx + G_ST)) $((by + G_ST)) $((bw - G_SH - 2 * G_ST)) $((G_SHH - G_SH - 2 * G_ST)) WHITE
    n=$(vp_nsteps); i=$(vp_idx "$VP_CUR")
    hd="第 $i 步 / 共 $n 步"; [ "$i" = 0 ] && hd="${VP_HEAD:-请稍候}"
    vp_t $G_BX $((by + $(vp_sc 22))) $G_BARW $(vp_sc 44) $(vp_sc 28) "$VP_FZB" BLACK WHITE 0 "$hd"
    vp_r $G_BX $((by + $(vp_sc 72))) $G_BARW $G_ST BLACK
    vp_t $G_BX $((by + $(vp_sc 108))) $((G_PCTX - G_BX)) $(vp_sc 90) $(vp_sc 60) "$VP_FTITLE" BLACK WHITE 0 "$VP_CUR_LABEL"
    VP_CELLS=-1; VP_PCT=-1; VP_DL1=; VP_DL2=
}
# 整屏画一次（第一次出现 / 步骤变了而画面可能被别人盖掉时）：闪刷一次
vp_screen() {
    [ "$VP_MODE" = fb ] || return 0
    vp_geom
    vp_r 0 0 "$VP_W" "$VP_H" WHITE
    vp_frame $G_M $G_HY $G_BW $G_HH 0
    in_=$(vp_sc 36)
    vp_t $((G_M + in_)) $((G_HY + $(vp_sc 42))) $((G_BW - 2 * in_ - G_SH)) $(vp_sc 84) $(vp_sc 62) "$VP_FTITLE" BLACK WHITE 0 "$VP_TITLE"
    vp_t $((G_M + in_)) $((G_HY + $(vp_sc 138))) $((G_BW - 2 * in_ - G_SH)) $(vp_sc 46) $(vp_sc 28) "$VP_FZR" BLACK WHITE 0 "$VP_SUB"
    vp_frame $G_M $G_SY $G_BW $G_SHH 0
    vp_stepbox
    if [ -n "$VP_STEPS" ]; then
        n=$(vp_nsteps); lh=$(( $(vp_sc 66) + n * G_RH + $(vp_sc 26) ))
        vp_frame $G_M $G_LY $G_BW $lh 0
        vp_t $G_BX $((G_LY + $(vp_sc 14))) $G_BARW $(vp_sc 40) $(vp_sc 26) "$VP_FZB" BLACK WHITE 0 "$(vp_pick 步骤 Steps 手順)"
        vp_r $G_BX $((G_LY + $(vp_sc 58))) $G_BARW $G_ST BLACK
        vp_rows
        fy=$((G_LY + lh + $(vp_sc 22)))
    else
        fy=$((G_SY + G_SHH + $(vp_sc 30)))
    fi
    [ -n "$VP_FOOT" ] && vp_t $G_M $fy $G_BW $(vp_sc 90) $(vp_sc 26) "$VP_FZR" BLACK WHITE 1 "$VP_FOOT"
    VP_REF=$((VP_REF + 1))
    if ! "$VP_FB" -q -f -s >/dev/null 2>&1; then
        # 刷新被驱动拒绝（Scribe：FBInk 不认识这台机器，MTK 驱动不收它的刷新）：退回 eips
        VP_MODE=eips; vp_log "progress: fbink refresh rejected, eips fallback"; vp_eips_all; return 0
    fi
    VP_ON=1; VP_LASTDRAW=$(vp_now)
}
# ---- eips 退路：几行字（每行先补空格盖掉上一次的字） ----
# 老固件（3.0 / 4.1 内核，kv-5136 / pw3-5162 / pw4-5181 模拟器逐个字符实测）的 eips 没有 ! # $ % ' ; \ ^ ` { } 的字形，碰到就停，
# 后面的字和补的空格都不画（进度条 “45% [####----]” 只剩 “45”，盖不掉上一行的尾巴）：% 写成 /100，# 写成 >，其余换掉或去掉
vp_eg() { sed 's/%/\/100/g; s/#/>/g; s/!/./g; s/;/,/g' | tr -d "\$'\\\\^\`{}"; }
# 新固件（5.15 内核：PW6 / Colorsoft / 入门款 2026，pw6-5202 / pw6-517104 / cs-5192 / kt7 模拟器实测）的 eips 只是转接 eips_v2 的外壳，
# 转接时不加引号：行尾的空格丢掉、中间连续的空格压成一个，所以“补空格盖掉上一行更长的尾巴”在这些机器上没用
# （“(last: curl 28)8)”、“VERADROID SETUPoading the installer...”）。有 eips_v2 就直接调它（带引号的整串，空格照画；18x24 的格子和外壳
# 换算的一样：第 3 行 = -x 18 -y 72），调不成或没有就照旧用 eips。vp_eline 行 文字 [补到多少列，默认 46]
vp_eline() { if command -v eips_v2 >/dev/null 2>&1 && eips_v2 text -x 18 -y $(($1 * 24)) "$(printf "%-${3:-46}s" "$2")" >/dev/null 2>&1; then :; elif command -v eips >/dev/null 2>&1; then eips 1 "$1" "$(printf "%-${3:-46}s" "$2")" >/dev/null 2>&1 || true; fi; return 0; }
vp_eips() { # eips 只能画 ASCII：英文界面先翻译，日文 / 中文照旧（画不出的字由调用方挑掉）
    ve_=$2; [ "${VP_LANG:-$(vp_lang)}" = en ] && ve_=$(vp_tr "$2")
    case "$ve_" in -*) ve_=" $ve_" ;; esac   # 行首的 - 会被 eips 当成参数（行号印到左上角）
    vp_eline "$1" "$(printf '%s' "$ve_" | vp_eg)" 46; return 0; }
vp_ebar() { n=$(( ${1:-0} * 20 / 100 )); b=$(printf '%*s' $n '' | tr ' ' '#'); p=$(printf '%*s' $((20 - n)) '' | tr ' ' '-'); echo "[$b$p] ${1:-0}%"; }
vp_eips_all() {
    # eips 只有 ASCII 字形（中文字符它画不出来：“paint_char> character not available”），这里全用英文
    i=$(vp_idx "$VP_CUR"); n=$(vp_nsteps)
    vp_eips 2 "$VP_CAPS"
    vp_eips 4 "[$i/$n] $(vp_caps "$VP_CUR")"
    [ "$VP_PCT" -ge 0 ] 2>/dev/null && vp_eips 5 "$(vp_ebar $VP_PCT)" || vp_eips 5 ""
    vp_eips 6 "$(vp_ascii "$VP_L1")"
    if [ -n "${VP_EN2:-}" ]; then vp_eips 7 "$VP_EN2"; else vp_eips 7 "$(vp_ascii "$VP_L2" | head -c 46)"; fi
    VP_LASTDRAW=$(vp_now)
}
# 全角标点先换成半角：否则去掉中文后两段英文粘在一起（“0 KB/sslow”）
vp_ascii() { printf '%s' "$1" | head -1 | sed 's/剩余/left/g; s/已用/elapsed/g; s/·/|/g; s/速度/speed/g; s/正常/ok/g; s/很慢/slow/g; s/一般要/usually/g; s/左右//g; s/，/, /g; s/、/, /g; s/：/: /g; s/（/ (/g; s/）/)/g' | tr -cd ' -~' | sed 's/  */ /g; s/^[ :,|]*//; s/[ :,|]*$//'; }
vp_en_err() {
    [ -z "${VP_ERR_EN:-}" ] || { echo "$VP_ERR_EN"; return 0; }      # 出错的地方说得更具体（还差多少空间）
    case "$1" in 11|12|13) [ -n "${NC_EN:-}" ] && { echo "$NC_EN"; return 0; } ;; esac   # vp_netcheck 说得更具体
    case "$1" in
        11) echo "No Wi-Fi. Connect in Kindle settings, then tap install again." ;;
        12) echo "Wi-Fi is on but no internet (DNS failed). Network problem." ;;
        13) echo "Cannot reach the VeraDroid server (blocked/maintenance). Network problem; try another network or the offline package." ;;
        14) echo "Network too slow, download timed out. Tap install again to resume, or use the offline package." ;;
        15) echo "Download corrupted twice (checksum). Try another network." ;;
        16) echo "Offline package is damaged (checksum). Download it again, copy all its files to documents, eject USB safely." ;;
        21) echo "Not enough storage. Free some space and tap install again." ;;
        *) echo "Device-side error. Restart the Kindle and try again; log: veradroid/logs/install.log" ;;
    esac
}
# ---- 对外 ----
# vp_begin 标题 英文小字 副标题 页脚 步骤表 [fbink 候选…]：选好画法（不画）
vp_begin() {
    VP_TITLE=$1; VP_CAPS=$2; VP_SUB=$3; VP_FOOT=$4; VP_STEPS=$5; shift 5
    VP_T0=$(vp_now)
    if vp_fb_find "$@" && [ -n "$VP_FZB" ]; then VP_MODE=fb
    elif command -v eips >/dev/null 2>&1; then VP_MODE=eips
    else VP_MODE=none; fi
    [ "${VP_FORCE_EIPS:-0}" = 1 ] && VP_MODE=eips
    return 0
}
# vp_show：让画面出现（安装器在 Android 还在前台时先不画，停掉 Android 后再调）
vp_show() {
    VP_ON=1
    case "$VP_MODE" in fb) vp_screen ;; eips) vp_eips_all ;; esac
    return 0
}
# 换了一个可用的 FBInk（安装包里解出来的）：从 eips 升级到整屏方块画面
vp_upgrade() {
    [ "$VP_MODE" = fb ] && return 0
    [ "${VP_FORCE_EIPS:-0}" = 1 ] && return 0
    vp_fb_find "$@" && [ -n "$VP_FZB" ] || return 0
    VP_MODE=fb; vp_log "progress: upgraded to fbink $VP_FB"
    [ -n "$VP_ON" ] && vp_screen
    return 0
}
# KEY=value 文件（一行一个；值里的换行写成 \n 两个字符，VeraHome 读的时候换回来），先写 .tmp 再 mv
vp_kvw() {
    kf=$1; shift
    [ -n "$kf" ] && [ -d "$(dirname "$kf")" ] || return 0
    { for a in "$@"; do printf '%s\n' "$a" | awk 'NR > 1 { printf "\\n" } { printf "%s", $0 } END { print "" }'; done
      echo "time=$(date +%s)"; } > "$kf.tmp" 2>/dev/null && chmod 644 "$kf.tmp" 2>/dev/null && mv -f "$kf.tmp" "$kf" 2>/dev/null   # 桌面（普通应用 uid）要能读：安装器的 umask 可能是 077
    return 0
}
vp_status() { # 写状态文件（KEY=value…）；VP_KV 里是这一步固定带上的键
    [ -n "$VP_STATUS" ] || return 0
    vp_kvw "$VP_STATUS" "$@" $VP_KV "elapsed=$(( $(vp_now) - VP_T0 ))"
    VP_LASTST=$(vp_now); return 0
}
# vp_step id [第一行说明]：进入新的一步。整屏画面在：只重画步骤框和列表里变了的两行
vp_step() {
    type vlog >/dev/null 2>&1 && vlog "step $1: up=$(cut -d' ' -f1 /proc/uptime 2>/dev/null) memavail=$(awk '/^MemAvailable:/{print int($2/1024)}' /proc/meminfo 2>/dev/null)MB boot=$(cut -c1-8 /proc/sys/kernel/random/boot_id 2>/dev/null)"
    prev=$VP_CUR; VP_CUR=$1; VP_CUR_LABEL=$(vp_label "$1"); VP_ST0=$(vp_now); VP_L1=${2:-}; VP_L2=${3:-}; VP_PCT=-1; VP_CELLS=-1
    vp_status "state=$(vp_state "$1")" "step=$1" "label=$VP_CUR_LABEL" "index=$(vp_idx "$1")" "steps=$(echo $VP_STEPS | tr ' ' ',')"
    [ -n "$VP_ON" ] || return 0
    case "$VP_MODE" in
        fb)
            vp_stepbox
            [ -n "$VP_L1" ] && vp_t $G_IX $G_I1Y $G_IW $G_I1H $(vp_sc 36) "$VP_FZB" BLACK WHITE 0 "$VP_L1"
            [ -n "$VP_L2" ] && vp_t $G_IX $G_I2Y $G_IW $G_I2H $(vp_sc 30) "$VP_FZR" BLACK WHITE 0 "$VP_L2"
            VP_DL1=$VP_L1; VP_DL2=$VP_L2
            vp_ref $G_M $G_SY $G_BW $G_SHH GC16
            if [ -n "$VP_STEPS" ]; then
                # 只重画变了的几行：上一步（变成“完成”）到这一步之间
                pi=$(vp_idx "$prev"); ci=$(vp_idx "$VP_CUR"); [ "$pi" -gt 0 ] || pi=1
                for s in $VP_STEPS; do
                    si=$(vp_idx "$s")
                    if [ "$si" -eq "$ci" ]; then vp_row $s cur
                    elif [ "$si" -ge "$pi" ] && [ "$si" -lt "$ci" ]; then vp_row $s done
                    elif [ "$si" -gt "$ci" ] && [ "$si" -le "$pi" ]; then vp_row $s todo
                    fi
                done
                n=$(vp_nsteps); vp_ref $G_M $G_LY $G_BW $(( $(vp_sc 66) + n * G_RH + $(vp_sc 26) )) GC16
            fi
            VP_LASTDRAW=$(vp_now) ;;
        eips) vp_eips_all ;;
    esac
    return 0
}
# vp_progress 百分比(-1 = 不知道) 第一行 第二行 [force]：方格变了就画；字变了且离上次画已有 5 秒（VP_MIN）才画
vp_progress() {
    pct=${1:--1}; [ "$pct" -gt 100 ] 2>/dev/null && pct=100
    VP_L1=${2:-}; VP_L2=${3:-}; now=$(vp_now)
    [ $((now - VP_LASTST)) -ge 1 ] && vp_status "state=$(vp_state "$VP_CUR")" "step=$VP_CUR" "label=$VP_CUR_LABEL" "index=$(vp_idx "$VP_CUR")" \
        "steps=$(echo $VP_STEPS | tr ' ' ',')" "pct=$pct" "line1=$VP_L1" "line2=$VP_L2"
    [ -n "$VP_ON" ] || return 0
    cells=-1; [ "$pct" -ge 0 ] 2>/dev/null && cells=$((pct * VP_N / 100))
    textdue=; { [ "$VP_L1" != "$VP_DL1" ] || [ "$VP_L2" != "$VP_DL2" ] || [ "$pct" != "$VP_PCT" ]; } && [ $((now - VP_LASTDRAW)) -ge ${VP_MIN:-5} ] && textdue=1
    [ "${4:-}" = force ] && textdue=1
    [ "$cells" != "$VP_CELLS" ] || [ -n "$textdue" ] || return 0
    # 解压 / 安装时（VP_CMIN）：方格也至少隔这么多秒才画，少刷屏、少抢 CPU
    [ -z "$textdue" ] && [ "${4:-}" != force ] && [ $((now - VP_LASTDRAW)) -lt ${VP_CMIN:-0} ] && return 0
    case "$VP_MODE" in
        fb)
            if [ "$cells" != "$VP_CELLS" ]; then
                if [ "$VP_CELLS" -lt 0 ] 2>/dev/null || [ "$cells" -lt "$VP_CELLS" ] 2>/dev/null; then vp_bar_all $((cells < 0 ? 0 : cells))
                else i=$VP_CELLS; while [ $i -lt $cells ]; do vp_cell $i 1; i=$((i + 1)); done; fi
            fi
            ptxt=; [ "$pct" -ge 0 ] 2>/dev/null && ptxt="$pct%"
            vp_t $G_PCTX $G_PCTY $G_PCTW $G_PCTH $(vp_sc 76) "$VP_FEN" BLACK WHITE 1 "$ptxt"
            vp_t $G_IX $G_I1Y $G_IW $G_I1H $(vp_sc 36) "$VP_FZB" BLACK WHITE 0 "$VP_L1"
            vp_t $G_IX $G_I2Y $G_IW $G_I2H $(vp_sc 30) "$VP_FZR" BLACK WHITE 0 "$VP_L2"
            vp_ref $G_M $G_PCTY $((G_BW - G_SH)) $((G_I2Y + G_I2H - G_PCTY)) GL16 ;;
        eips) vp_eips_all ;;
    esac
    VP_CELLS=$cells; VP_PCT=$pct; VP_DL1=$VP_L1; VP_DL2=$VP_L2; VP_LASTDRAW=$now
    return 0
}
vp_elapsed() { vp_mmss $(( $(vp_now) - ${1:-$VP_ST0} )); }
# vp_watch pid 文件 总字节 第二行 [out]：后台命令跑着时每秒看一次它读到（out = 写到）文件的哪里，换成进度；
# 读不到位置时只走已用时间。命令结束就返回（返回值由调用方 wait 取）
vp_watch() {
    wp=$1; wf=$2; wt=${3:-0}; wl2=${4:-}; wo=${5:-}; rp=; rfd=; tries=0
    while kill -0 "$wp" 2>/dev/null; do
        pos=
        if [ -n "$wo" ]; then pos=$( { wc -c < "$wf"; } 2>/dev/null | tr -d " ")
        else
            [ -n "$rp" ] && [ ! -e /proc/$rp/fdinfo/$rfd ] && rp=     # 读文件的进程换了（tar 的 gzip 子进程之类）：重新找
            if [ -z "$rp" ] && [ $tries -lt 60 ]; then
                tries=$((tries + 1))
                for d in /proc/[0-9]*; do
                    n_=${d#/proc/}; [ "$n_" -ge "$wp" ] 2>/dev/null || continue
                    for l in $d/fd/*; do [ "$(readlink "$l" 2>/dev/null)" = "$wf" ] && { rp=$n_; rfd=${l##*/}; break 2; }; done
                done
            fi
            [ -n "$rp" ] && pos=$(sed -n 's/^pos:[[:space:]]*//p' /proc/$rp/fdinfo/$rfd 2>/dev/null || true)
        fi
        pct=-1; l1="已用 $(vp_elapsed)"
        if [ -n "$pos" ] && [ "$wt" -gt 0 ] 2>/dev/null; then
            pct=$((pos / 1024 * 100 / (wt / 1024 + 1))); [ $pct -gt 99 ] && pct=99
            l1="$(vp_mb "$pos") / $(vp_mb "$wt") MB · 已用 $(vp_elapsed)"
        fi
        vp_progress $pct "$l1" "$wl2"
        sleep 1
    done
    return 0
}
# 后台“秒表”：一段不知道进度的等待（框架冷启动、首次开机）——每 5 秒刷一次已用时间，方格按预计时间估（最多到 95%）
# vp_ticker_start 预计秒数 第二行 [超过多少秒后换成的第二行]；vp_ticker_stop
VP_TICK=
vp_ticker_start() {
    vp_ticker_stop
    # $$ 在子 shell 里仍是起它的那个脚本的 pid：脚本被硬杀（超时、SSH 断开）时 vp_ticker_stop 跑不到，
    # 以前这个子 shell 就成了孤儿，每 5 秒 fork 一次直到 Kindle 重启（社区报告：PW4 模拟器一轮回归攒了 24 个）。父进程没了就退
    ( exp=${1:-60}; [ "$exp" -gt 0 ] 2>/dev/null || exp=60
      while [ -d /proc/$$ ]; do
          e=$(( $(vp_now) - VP_ST0 )); p=$((e * 100 / exp)); [ $p -gt 95 ] && p=95
          l2=$2; [ -n "${3:-}" ] && [ $e -gt $((exp * 2)) ] && l2=$3
          vp_progress $p "已用 $(vp_mmss $e) · 一般要 $(vp_mmss $exp) 左右" "$l2"
          sleep 5
      done ) </dev/null >/dev/null 2>&1 &
    VP_TICK=$!
}
vp_ticker_stop() { [ -n "$VP_TICK" ] && kill "$VP_TICK" 2>/dev/null; VP_TICK=; return 0; }
# 出错画面：代码 + 谁的问题 + 怎么办
vp_error() { # code 标题 说明（可多行）
    VP_CUR_LABEL=$2
    vp_status "state=error" "step=$VP_CUR" "code=$1" "label=$2" "line2=$3"
    [ -n "$VP_ON" ] || [ "${VP_ERR_SHOW:-0}" = 1 ] || return 0
    VP_ON=1
    case "$VP_MODE" in
        fb)
            [ -n "${G_M:-}" ] || vp_geom
            VP_HEAD="没有完成 · 代码 $1"; c=$VP_CUR; VP_CUR=error
            vp_stepbox; VP_CUR=$c
            vp_t $G_IX $((G_SY + $(vp_sc 232))) $G_IW $((G_SHH - $(vp_sc 260))) $(vp_sc 32) "$VP_FZR" BLACK WHITE 0 "$3"
            vp_ref $G_M $G_SY $G_BW $G_SHH GC16 ;;
        # eips 一行 46 列（vp_eips 按 46 补空格）：原因按 46 列切成 4 行，最多 184 个字符（以前第 3 行切了 48 列、140 以后整段丢掉；GitHub #16）
        eips) ve_e=$(vp_en_err "$1"); vp_eips 4 "FAILED, code $1"; vp_eips 5 ""
              vp_eips 6 "$(printf '%s' "$ve_e" | cut -c1-46)"; vp_eips 7 "$(printf '%s' "$ve_e" | cut -c47-92)"
              vp_eips 8 "$(printf '%s' "$ve_e" | cut -c93-138)"; vp_eips 9 "$(printf '%s' "$ve_e" | cut -c139-184)" ;;
    esac
    return 0
}
# ---- 网络检查（安装器下载前、桌面的“网络诊断”）：只连 $1（我们自己的服务器），不找第三方测速站 ----
# vp_netcheck <服务器根地址>：设 NC_WIFI NC_DNS NC_SRV（ok|fail|skip）、NC_CODE（失败时的代码）、NC_LINES（给人看的几行）
vp_netcheck() {
    u=$1; host=${u#*://}; host=${host%%/*}; host=${host%%:*}
    NC_WIFI=fail; NC_DNS=skip; NC_SRV=fail; NC_CODE=0; NC_LINES=; NC_MSG=; NC_EN=
    rt=$(awk '$2 == "00000000" && $1 != "lo" {print $1; exit}' /proc/net/route 2>/dev/null)
    ip_=
    [ -n "$rt" ] && ip_=$(ip -4 addr show "$rt" 2>/dev/null | sed -n 's/.*inet \([0-9.]*\).*/\1/p' | head -1)
    cm=$(vd_lipc lipc-get-prop com.lab126.wifid cmState 2>/dev/null || true)
    if [ -n "$rt" ]; then NC_WIFI=ok; NC_LINES="■ Wi-Fi 已连接（${rt}${ip_:+ $ip_}）"
    else NC_LINES="□ Wi-Fi 没有连上${cm:+（$cm）}"; NC_CODE=11; NC_MSG="没连 Wi-Fi：请在 Kindle 的设置里连上 Wi-Fi 再试"; NC_EN="No Wi-Fi. Connect Wi-Fi, tap again."; return 1; fi
    w=$(curl_do -sS -o /dev/null -I --connect-timeout 10 --max-time 20 -w '%{time_namelookup} %{time_connect} %{time_appconnect} %{http_code}' "$u/" 2>/dev/null) && rc=0 || rc=$?
    set -- $w; hc=${4:-000}
    tn=$(awk -v t="${1:-0}" 'BEGIN { printf "%.2f", t }'); tc=$(awk -v t="${2:-0}" 'BEGIN { printf "%.2f", t }'); ta=$(awk -v t="${3:-0}" 'BEGIN { printf "%.2f", t }')
    case "$host" in *[!0-9.]*) dnsok=1 ;; *) dnsok=ip ;; esac
    if [ "$rc" = 6 ]; then
        NC_DNS=fail; NC_LINES="$NC_LINES
□ 域名解析失败：$host"; NC_CODE=12; NC_MSG="Wi-Fi 连上了，但上不了网（域名解析失败）：换个 Wi-Fi，或在 network.conf 里设 VD_DNS / VD_IP"; NC_EN="DNS failed for $host. Try another Wi-Fi."; return 1
    fi
    if [ "$dnsok" = ip ]; then NC_DNS=skip; NC_LINES="$NC_LINES
■ 域名解析：不需要（直接用 IP）"
    else NC_DNS=ok; NC_LINES="$NC_LINES
■ 域名解析 $host（${tn} 秒）"; fi
    if [ "$rc" = 0 ] && [ "$hc" -lt 500 ] 2>/dev/null; then
        NC_SRV=ok; t_=$ta; [ "$t_" = 0.00 ] && t_=$tc
        NC_LINES="$NC_LINES
■ 服务器能连上（${t_} 秒）"; return 0
    fi
    NC_SRV=fail; NC_CODE=13
    # 说清楚卡在哪一步（Scribe 用户只看到“网络不行”）：连接被拒 / 连接超时 / TLS 握手卡住或失败（Kindle 时间不对时证书全部无效）/ 太慢。
    # NC_OZ = 这台机器该用的离线整包（按内核，和 VeraDroid-Offline.sh 的规则一样），NC_EN = 给 eips 的英文一句
    case "$(uname -r)" in 3.*|4.1.*) NC_OZ=VeraDroid-Offline-Legacy.zip ;; 4.*) NC_OZ=VeraDroid-Offline-Experimental.zip ;; *) NC_OZ=VeraDroid-Offline.zip ;; esac
    off="换个网络，或改用离线整包 $NC_OZ（官网下载，电脑拷进 documents）"
    case "$rc" in
        28) if [ "$tc" != 0.00 ] && [ "$ta" = 0.00 ] && [ "$dnsok" = 1 ]; then
                NC_LINES="$NC_LINES
□ 连上了服务器（${tc} 秒），但安全连接（TLS）握手 20 秒没完成"; NC_MSG="HTTPS 握手卡住（常见于网络干扰 HTTPS）。不是机器的问题：$off"; NC_EN="TLS handshake stalled (HTTPS blocked?). Use $NC_OZ"
            elif [ "$tc" = 0.00 ]; then
                NC_LINES="$NC_LINES
□ 服务器 10 秒连不上（连接超时）"; NC_MSG="连不上 VeraDroid 服务器（连接超时：被拦了或网络太差）。不是机器的问题：$off"; NC_EN="Connect timed out (blocked?). Use $NC_OZ"
            else
                NC_LINES="$NC_LINES
□ 服务器 20 秒没有回应（网络太慢）"; NC_MSG="网络太慢，服务器 20 秒没有回应。不是机器的问题：$off"; NC_EN="Network too slow. Use $NC_OZ"
            fi ;;
        7) NC_LINES="$NC_LINES
□ 连接被拒绝 / 被拦截（curl 7）"; NC_MSG="连不上 VeraDroid 服务器（连接被拒绝或被拦截）。不是机器的问题：$off"; NC_EN="Connection refused/blocked. Use $NC_OZ" ;;
        35|51|53|54|58|59|60|64|66|77|80|83|90|91)
            yr=$(date +%Y 2>/dev/null)
            if [ "${yr:-2026}" -lt 2025 ] 2>/dev/null; then
                NC_LINES="$NC_LINES
□ 安全连接（TLS）失败：Kindle 的时间不对（$(date '+%Y-%m-%d')）"; NC_MSG="Kindle 的日期时间不对，HTTPS 证书全部校验失败：在 Kindle 设置里改对日期时间，再点一次"; NC_EN="Kindle clock wrong ($(date +%F)): fix date/time"
            else
                NC_LINES="$NC_LINES
□ 安全连接（TLS）失败（curl $rc）"; NC_MSG="HTTPS 连接失败（网络在拦截或篡改 HTTPS）。不是机器的问题：$off"; NC_EN="TLS/HTTPS failed (curl $rc). Use $NC_OZ"
            fi ;;
        0) NC_LINES="$NC_LINES
□ 服务器在维护（HTTP $hc）"; NC_MSG="VeraDroid 服务器暂时不可用（HTTP $hc）：过一会儿再试，或改用离线整包 $NC_OZ"; NC_EN="Server unavailable (HTTP $hc). Retry later" ;;
        *) NC_LINES="$NC_LINES
□ 连不上服务器（curl $rc）"; NC_MSG="连不上 VeraDroid 服务器（可能被墙或服务器维护）。不是机器的问题：$off"; NC_EN="Cannot reach server (curl $rc). Use $NC_OZ" ;;
    esac
    return 1
}
# 桌面“网络诊断”（宿主命令 netdiag，结果写 $X/ctl/netdiag.status）：和安装器同样的三项检查，再用真实的安装包测几秒下载速度
# （只连我们自己的服务器，不找第三方测速站）。在子 shell 里跑：会读 network.conf（代理 / DNS / IP）。
vp_netdiag() { # 输出文件 [服务器根地址]
    nf=$1; nb=${2:-https://veradroid.wenjin.jp}
    VD=${VD:-/mnt/base-us/veradroid}
    load_network_conf "$VD/network.conf"
    CURL_OPTS=
    [ -n "${VD_PROXY:-}" ] && CURL_OPTS="$CURL_OPTS -x $VD_PROXY"
    [ -n "${VD_IP:-}" ] && CURL_OPTS="$CURL_OPTS --resolve veradroid.wenjin.jp:443:$VD_IP --resolve veradroid.wenjin.jp:80:$VD_IP"
    [ -n "${VD_DNS:-}" ] && CURL_OPTS="$CURL_OPTS --dns-servers $VD_DNS"
    type curl_do >/dev/null 2>&1 || curl_do() { curl $CURL_OPTS "$@"; }
    t0=$(date +%s)
    vp_kvw "$nf" state=running step=check "line1=正在检查 Wi-Fi、域名解析、服务器…" "start=$t0"
    if ! vp_netcheck "$nb"; then
        case "$NC_CODE" in 11) v=offline; c="没连 Wi-Fi" ;; 12) v=nodns; c="上不了网（域名解析失败）" ;; *) v=noserver; c="服务器连不上" ;; esac
        vp_kvw "$nf" state=done "verdict=$v" "code=$NC_CODE" "conclusion=$c" "lines=$NC_LINES" "line2=$NC_MSG" "start=$t0"
        return 0
    fi
    vp_kvw "$nf" state=running step=speed "line1=正在测下载速度（用真实的安装包下 6 秒）…" "lines=$NC_LINES" "start=$t0"
    case "$(uname -r)" in 3.*|4.1.*) m="$nb/static/bootstrap-legacy.json?t=$t0" ;; 4.*) m="$nb/static/bootstrap-k49.json?t=$t0" ;; *) m="$nb/static/bootstrap-pw6.json?t=$t0" ;; esac
    u=$(curl_do -fsSL --max-time 15 "$m" 2>/dev/null | sed -n 's/.*"url": *"\([^"]*\)".*/\1/p')
    [ -z "$u" ] && case "$m" in */bootstrap-pw6.json*) u=$(curl_do -fsSL --max-time 15 "$nb/api/bootstrap" 2>/dev/null | sed -n 's/.*"url": *"\([^"]*\)".*/\1/p') ;; esac
    sp=0
    [ -n "$u" ] && sp=$(curl_do -s -o /dev/null --connect-timeout 10 --max-time 6 -w '%{speed_download}' "$u" 2>/dev/null | cut -d. -f1)
    case "$sp" in ''|*[!0-9]*) sp=0 ;; esac
    min=$(( ${VD_PKG_BYTES:-170000000} / (sp + 1) / 60 ))   # 整包现在约 162 MB（以前写死 135 MB）
    if [ -z "$u" ]; then v=noserver; c="服务器连得上，但查不到安装包"; l="□ 查不到安装包信息"
    elif [ "$sp" -ge 204800 ]; then v=ok; c="网络正常"; l="■ 速度 $(vp_rate $sp)（整包约 $((min + 1)) 分钟）"
    elif [ "$sp" -ge 51200 ]; then v=slow; c="网络慢"; l="□ 速度 $(vp_rate $sp)（整包约 $((min + 1)) 分钟）"
    else v=slow; c="网络很慢"; l="□ 速度 $(vp_rate $sp)（太慢：建议换网络或用离线整包）"; fi
    w=""; [ "$v" = slow ] && w="不是机器的问题：可以换个网络，或改用离线整包（官网下载，电脑拷进 Kindle）"
    vp_kvw "$nf" state=done "verdict=$v" "conclusion=$c" "speed=$sp" "lines=$NC_LINES
$l" "line2=$w" "start=$t0"
    return 0
}
# END vd_progress
# ---- 安装器怎么用上面的进度画面（docs/progress-ui.md）----
# 画面：书库里点安装 / 桌面里点“检查并更新”（Android 停掉以后）/ 离线安装时整屏方块画面；自动更新（VD_AUTOUPDATE=1，用户在看书）
# 不画，只写状态文件。状态文件 $W/kfb/ctl/update.status 给 VeraHome 的进度卡片看（Android 在跑时才有这个目录）。
VP_STATUS=$W/kfb/ctl/update.status
vp_log() { vlog "$*"; }
UI_AUTO=; [ "${VD_AUTOUPDATE:-0}" = 1 ] && UI_AUTO=1
NET_SUM=
ui_start() {
    if [ -f "$VD/boot/veradroid.sh" ]; then ut="正在更新 VeraDroid"; uc="VERADROID · UPDATE"; else ut="正在安装 VeraDroid"; uc="VERADROID · SETUP"; fi
    us="net dl verify unpack backup install boot"; [ -n "${VD_BUNDLE:-}" ] && us="copy verify unpack backup install boot"
    [ "$LOOP" = 1 ] && [ ! -f "$SYSTEM_IMG" ] && us="disk $us"
    [ "${VD_NO_START:-0}" = 1 ] && us=${us% boot}
    um=manual; [ -n "$UI_AUTO" ] && um=auto; [ -n "${VD_BUNDLE:-}" ] && um=local
    VP_KV="mode=$um model=$MODEL"
    # 离线整包：新包的 bin/fbink 在 tar 的最前面，读头 4 MB 就能解出来，一开始就画整屏方块画面
    uf=
    if [ -n "${VD_BUNDLE:-}" ] && [ -f "$VD_BUNDLE" ]; then
        mkdir -p "$TMP/early" 2>/dev/null && { head -c 4194304 "$VD_BUNDLE" | tar -xzf - -C "$TMP/early" veradroid-pw6/bin/fbink; } >/dev/null 2>&1 || true
        [ -x "$TMP/early/veradroid-pw6/bin/fbink" ] && uf="$TMP/early/veradroid-pw6/bin/fbink"
    fi
    vp_begin "$ut" "$uc" "Kindle ${MODEL} · 固件 ${FW:-?} · 安装期间别关机、别拔电" \
        "日志：veradroid/logs/install.log ｜ 一步卡住超过 15 分钟：长按电源键重启 Kindle，再点一次安装（书和设置不会丢）" "$us" $uf
    vlog "progress: mode=$VP_MODE fbink=${VP_FB:-none} ${VP_W}x${VP_H} steps=$us auto=${UI_AUTO:-0}"
    if android_in_use; then return 0; fi    # 桌面里点的更新：Android 停掉以后再画
    ui_show
}
ui_show() {
    [ -z "$UI_AUTO" ] || return 0
    vp_show
    [ "$VP_MODE" = fb ] && : > /tmp/vd-progress.on 2>/dev/null
    return 0
}
# 退出时：没走到“完成”或出错画面就退出了（被杀、断电前的 TERM、自动更新等用户离开）——告诉桌面的卡片，别让它停在“下载中”
ui_on_exit() {
    [ "${1:-0}" = 0 ] && return 0
    grep -q '^state=error' "$VP_STATUS" 2>/dev/null && return 0
    if [ "$1" = 75 ]; then vp_status "state=paused" "label=等你离开 Android 再装" "line2=Android 正在用，半小时后再来"
    else vp_status "state=error" "code=$1" "label=安装被中断（代码 $1）" "line2=什么都没有改动的步骤可以直接再点一次更新；日志在 veradroid/logs/install.log"; fi
    return 0
}
ui_note() { vp_progress "${VP_PCT:--1}" "${VP_L1:-}" "$*"; }
# 后台跑一个命令，跑着的时候按它读到（in）/ 写出（out）文件的位置画进度：ui_run in|out 文件 总字节 第二行 命令…
ui_run() {
    ur_m=$1; ur_f=$2; ur_t=$3; ur_l=$4; shift 4
    "$@" &
    ur_p=$!
    if [ "$ur_m" = out ]; then vp_watch $ur_p "$ur_f" "$ur_t" "$ur_l" out; else vp_watch $ur_p "$ur_f" "$ur_t" "$ur_l"; fi
    ur_rc=0; wait $ur_p || ur_rc=$?
    return $ur_rc
}
ui_netcheck() {
    vp_step net "正在检查网络…" "Wi-Fi → 域名解析 → 服务器"
    if vp_netcheck "$BASE"; then
        vlog "netcheck ok: $(printf '%s' "$NC_LINES" | tr '\n' ' ')"
        NET_SUM="■ Wi-Fi　■ 域名解析　■ 服务器"
        vp_progress -1 "网络正常，开始下载" "$NC_LINES" force
        return 0
    fi
    vlog "netcheck FAILED code $NC_CODE: $NC_MSG / $(printf '%s' "$NC_LINES" | tr '\n' ' ')"
    vp_progress -1 "网络有问题" "$NC_LINES" force
    sleep 2
    DIE_CODE=$NC_CODE die "$NC_MSG"
}
fsize() { stat -L -c %s "$1" 2>/dev/null || { { wc -c < "$1"; } 2>/dev/null | tr -d ' ' || true; }; }   # 先 stat：wc -c 要把整个文件读一遍，几百 MB 的包在慢卡上要几十秒
# curl 退出码 → 给人看的错误代码（die 用）
dl_code() {
    case "$1" in 6) echo 12 ;; 7|35|51|60|22|52|56) echo 13 ;; 23) echo 21 ;; *) echo 14 ;; esac
}
# 下载失败时 die 的原因（23 = 存储空间不够放下剩下的部分，vd_download 已经把半截文件删了）
dl_fail_msg() {
    case "$1" in
        23) echo "存储空间不够，安装包下载失败：下载目录的剩余空间放不下安装包，半截文件已清理，没有改动任何文件。请删掉一些书或文件后再试" ;;
        *) echo "安装包下载失败（curl $1）" ;;
    esac
}
# BEGIN vd_dl
# ---- 分段并行下载 + 镜像（docs/download-speed.md）----
# 这一块在 bootstrap.sh 和 bootstrap-legacy.sh 里一字不差（tests/dl-block-test.sh）。要用到：curl_do、vlog、fsize、vp_now、$TMP、$BASE。
# 国内到 Cloudflare 免费版的单条连接很慢，但几条连接一起下时总速度差不多按条数涨：大文件（≥ 8 MB）分成 VD_SEGS 段
# （默认 4，network.conf 里可设 1–6，1 = 不分段；dl.wenjin.jp 总共 64 条连接，所以不超过 6），每段一条 Range 连接同时下；每段下好的部分留在 <输出>.seg/ 里，
# 断了 / 重试时各段从自己的断点接着下；全部下完按顺序拼起来（拼一段删一段，不多占一份空间），之后照旧整体校验 SHA-256。
# 镜像：元数据里可以有 "mirrors": ["https://…", …]（基地址，有顺序；写 [] 就是不用镜像）；元数据里没有这一项时
# 用默认的 VD_DEF_MIRRORS（dl.wenjin.jp：同一台服务器，不经过 Cloudflare 直连）。network.conf 里的 VD_MIRROR 排在最前。
# 文件在镜像上的地址 = 基地址/<key>，key = 主站地址去掉域名和 ? 后面的部分（如 bundles/veradroid-pw6-0.95.tar.gz）；
# 基地址里有 {name} 时换成文件名（GitHub Releases 那种没有目录的）。镜像只认 https（主站本身是 http 的测试服务器时也认 http）。
# 选源（2026-11-19 起“直链优先”，站长的决定）：按顺序先测镜像（前 256 KB 计时），第一个回 206 且不慢于 VD_MIN_BPS
# （默认 50 KB/s；整个文件不到 256 KB 时只要回 206）的镜像直接用，不再拿主站比——以前取最快的，国内 Cloudflare 常常短测赢了、
# 整个下载却很慢。镜像都测不通 / 都太慢时才用主站（主站也不通时用测到的最快的那个）。镜像下坏了（SHA-256 不对）就只用主站重下。
# 镜像上的内容和主站不一样也没关系：最后都要过 SHA-256。
VD_SEGS=${VD_SEGS:-4}; case "$VD_SEGS" in [1-6]) ;; *) VD_SEGS=4 ;; esac
VD_SEG_MIN=8388608
VD_MIN_BPS=${VD_MIN_BPS:-51200}; case "$VD_MIN_BPS" in ''|*[!0-9]*) VD_MIN_BPS=51200 ;; esac
VD_DEF_MIRRORS='"https://dl.wenjin.jp"'
# 元数据（版本、地址、sha256）也先走直链：主站是默认的 veradroid.wenjin.jp 时默认 https://dl.wenjin.jp，network.conf 里
# VD_DIRECT= 关掉；主站改了（VD_BASE，测试服务器）时默认不用，测试时显式给 VD_DIRECT
case "$BASE" in https://veradroid.wenjin.jp|https://veradroid.wenjin.jp/) VD_DIRECT=${VD_DIRECT-https://dl.wenjin.jp} ;; *) VD_DIRECT=${VD_DIRECT-} ;; esac
VD_MIRRORS=
# 中途卡住（低速超时）才换镜像：还有没试过的候选时，连续 VD_STALL_SEC 秒低于 VD_STALL_BPS 就断开换下一个；已经没有可换的了就按老的 1 KB/s 门槛
VD_STALL_BPS=${VD_STALL_BPS:-8192}; case "$VD_STALL_BPS" in ''|*[!0-9]*) VD_STALL_BPS=8192 ;; esac
VD_STALL_SEC=${VD_STALL_SEC:-20}; case "$VD_STALL_SEC" in ''|*[!0-9]*) VD_STALL_SEC=20 ;; esac
# 日志里只写镜像的域名（不写路径 / 查询 / IP，没有任何用户信息）；失败的镜像记在 $TMP/dl.bad（一行一个域名），本次安装里不再选它
vd_host() { v_h=${1#*://}; v_h=${v_h%%/*}; v_h=${v_h##*@}; printf '%s' "${v_h%%:*}"; }
vd_bad() { vd_isbad "$1" || echo "$1" >> "$TMP/dl.bad" 2>/dev/null; rm -f "$TMP/dl.pick"; return 0; }
vd_isbad() { grep -Fxq "$1" "$TMP/dl.bad" 2>/dev/null; }
vd_freekb() { df -k "$1" 2>/dev/null | awk 'NR > 1 { l = $0 } END { n = split(l, a, " "); if (n >= 3) print a[n - 2] + 0; else print -1 }'; }
# 向服务器要镜像列表（/api/mirrors，5 秒超时）：要到了就用它（服务器随时能改），要不到用元数据里的 "mirrors"，都没有用内置默认
vd_mirrors_load() { # 元数据 json
    l_j=$(curl_do -fsSL --connect-timeout 3 --max-time 5 "${BASE%/}/api/mirrors?t=$(vp_now)" 2>/dev/null) || l_j=
    if printf '%s' "$l_j" | grep -q '"mirrors"'; then vlog "mirrors: list from the server"; vd_mirrors_from "$l_j"
    else vlog "mirrors: no list from the server, using the metadata / built-in default"; vd_mirrors_from "$1"; fi
}
vd_mirrors_from() { # 元数据 json → VD_MIRRORS（空格分开）
    m_pat='https'; case "$BASE" in http://*) m_pat='https\{0,1\}' ;; esac
    VD_MIRRORS=$( { [ -z "${VD_MIRROR:-}" ] || printf '"%s",' "$VD_MIRROR"
        if printf '%s' "$1" | grep -q '"mirrors"'; then printf '%s' "$1" | tr -d '\n' | sed -n 's/.*"mirrors": *\[\([^]]*\)\].*/\1/p'
        else printf '%s' "$VD_DEF_MIRRORS"; fi; } | tr ',' '\n' \
        | sed -n "s/^[ ]*\"\\($m_pat:\\/\\/[^\" ]*\\)\"[ ]*\$/\\1/p" | head -n 6 | tr '\n' ' ')
    [ -z "$VD_MIRRORS" ] || vlog "mirrors: $VD_MIRRORS"
    return 0
}
vd_cands() { # 主站地址 → 候选地址（每行一个：镜像按顺序在前，主站最后）
    c_k=${1#*://}; c_k=${c_k#*/}; c_k=${c_k%%\?*}; c_n=${c_k##*/}
    for c_m in $VD_MIRRORS; do
        case "$c_m" in *'{name}'*) printf '%s\n' "$c_m" | sed "s|{name}|$c_n|" ;; *) printf '%s\n' "${c_m%/}/$c_k" ;; esac
    done
    printf '%s\n' "$1"
}
# vd_pick 主站地址 → 输出“地址 分段”：分段 = VD_SEGS（支持 Range）、1（不支持）、0（都测不通）
vd_pick() {
    p_o=$1; p_best=; p_bs=-1; p_seg=1; p_why=
    for p_u in $(vd_cands "$p_o"); do
        vd_isbad "$(vd_host "$p_u")" && { vlog "probe: $(vd_host "$p_u") skipped (failed earlier in this install)"; continue; }
        p_rc=0; p_w=$(curl_do -sL -o /dev/null -r 0-262143 --connect-timeout 8 --max-time 12 -w '%{http_code} %{size_download} %{time_total}' "$p_u" 2>/dev/null) || { p_rc=$?; p_w="000 0 0"; }
        set -- $p_w
        # 206 = 支持 Range；镜像必须支持（不然多半是错误页 / 跳转页），主站 200 也行（不分段）
        case "$1" in 206) ;; 200) [ "$p_u" = "$p_o" ] || { vlog "probe: $(vd_host "$p_u") -> HTTP 200 (no Range) curl=$p_rc"; continue; } ;; *) vlog "probe: $p_u -> HTTP $1 curl=$p_rc"; continue ;; esac
        p_sp=$(awk -v b="$2" -v t="$3" 'BEGIN { if (t > 0) printf "%d", b / t; else print 0 }')
        vlog "probe: $p_u -> HTTP $1, $2 bytes, $p_sp B/s"
        # 直链优先：镜像够快（或整个小文件都拿到了）就用它，后面的（主站）不测
        if [ "$p_u" != "$p_o" ] && [ "$1" = 206 ] && { [ "$p_sp" -ge "$VD_MIN_BPS" ] || [ "$2" -lt 262144 ]; } 2>/dev/null; then
            p_best=$p_u; p_bs=$p_sp; p_seg=$VD_SEGS; p_why="mirror first"; break
        fi
        if [ "$p_sp" -gt "$p_bs" ] 2>/dev/null; then p_best=$p_u; p_bs=$p_sp; p_seg=1; [ "$1" = 206 ] && p_seg=$VD_SEGS; p_why=fastest; fi
    done
    [ -n "$p_best" ] || { p_best=$p_o; p_seg=0; p_why="nothing answered"; rm -f "$TMP/dl.bad"; }   # 候选都试过了：清掉失败记录，下一轮重新来过   # 都测不通：分段数未知（0），交给真正的下载去报错
    vlog "source: $p_best ($p_why, $p_bs B/s, $p_seg segments)"
    # 记下选了哪个源（第几个候选），小文件（增量更新的部件）在 10 分钟内直接用它，不再一个个测
    p_i=0; for p_u in $(vd_cands "$p_o"); do p_i=$((p_i + 1)); [ "$p_u" = "$p_best" ] && break; done
    echo "$(vp_now) $p_i" > "$TMP/dl.pick" 2>/dev/null || true
    echo "$p_best $p_seg"
}
# 已经下好的字节数（整个文件 + 各段；按 plan 对每段封顶，忽略超段长的异常 .part，防止源忽略 Range 返回 200 整文件把进度虚推到 98% 后删除 .part 暴跌回 8%）
vd_have() {
    h_o=$(fsize "$1"); h_o=${h_o:-0}
    h_d="$1.seg"
    if [ ! -d "$h_d" ]; then echo $h_o; return 0; fi
    if [ -f "$h_d/plan" ]; then
        h_t=; h_n=; read -r h_t h_n < "$h_d/plan" 2>/dev/null || true
        case "$h_t" in ''|*[!0-9]*|0) h_t=0 ;; esac
        case "$h_n" in ''|*[!0-9]*|0) h_n=0 ;; esac
        if [ "$h_t" -gt 0 ] && [ "$h_n" -gt 0 ]; then
            if [ -f "$h_d/merging" ]; then echo $h_t; return 0; fi
            h_len=$(( (h_t + h_n - 1) / h_n ))
            h_s=0; h_i=0
            while [ $h_i -lt $h_n ]; do
                h_a=$((h_i * h_len)); h_b=$((h_a + h_len - 1)); [ $h_b -lt $h_t ] || h_b=$((h_t - 1))
                h_cap=$((h_b - h_a + 1))
                h_c=$(fsize "$h_d/$h_i"); h_c=${h_c:-0}
                [ "$h_c" -le "$h_cap" ] 2>/dev/null || h_c=$h_cap
                h_p=$(fsize "$h_d/$h_i.part"); h_p=${h_p:-0}
                if [ "$h_p" -gt 0 ] && [ $((h_c + h_p)) -le "$h_cap" ] 2>/dev/null; then
                    h_s=$((h_s + h_c + h_p))
                else
                    h_s=$((h_s + h_c))
                fi
                h_i=$((h_i + 1))
            done
            [ "$h_o" -gt "$h_s" ] 2>/dev/null && h_s=$h_o
            [ "$h_s" -gt "$h_t" ] 2>/dev/null && h_s=$h_t
            echo $h_s; return 0
        fi
    fi
    h_s=$h_o
    for h_f in "$h_d"/[0-9]*; do [ -f "$h_f" ] && h_s=$((h_s + $(fsize "$h_f"))); done
    echo $h_s
}
# vd_fetch 主站地址 输出 总字节：下一次（选源 + 单连接续传或分段并行）；返回 curl 的退出码。在后台跑（vd_download 看进度）。
vd_fetch() {
    f_u=$1; f_o=$2; f_t=${3:-0}; f_d=$2.seg
    if [ -f "$f_d/plan" ]; then
        set -- $(vd_pick "$f_u"); f_src=$1; f_n=$(cut -d' ' -f2 "$f_d/plan")
        [ "$2" != 1 ] || { vlog "download: $f_src has no Range now, dropping the segments"; rm -rf "$f_d"; echo "no_range" > "$TMP/dl.reset" 2>/dev/null || true; f_n=1; }
    elif [ "$VD_SEGS" -gt 1 ] && [ "$f_t" -ge $VD_SEG_MIN ] 2>/dev/null && [ ! -s "$f_o" ]; then set -- $(vd_pick "$f_u"); f_src=$1; f_n=$2
        [ "$f_n" -gt 0 ] || f_n=1
    elif [ -n "$VD_MIRRORS" ]; then
        f_src=; set -- $(cat "$TMP/dl.pick" 2>/dev/null) 0 0
        [ $(( $(vp_now) - $1 )) -lt 600 ] 2>/dev/null && f_src=$(vd_cands "$f_u" | sed -n "${2}p")
        [ -n "$f_src" ] || { set -- $(vd_pick "$f_u"); f_src=$1; }
        f_n=1
    else f_src=$f_u; f_n=1; fi
    [ "$f_src" = "$f_u" ] || vlog "download from mirror: $f_src"
    echo "$f_src" > "$TMP/dl.src" 2>/dev/null || true
    # 还有别的候选可换：低速就断开换（VD_STALL_BPS / VD_STALL_SEC）；没有了就不要太苛刻（2 KB/s, 20s）
    f_sl=2048; f_st=20
    for f_a2 in $(vd_cands "$f_u"); do
        [ "$f_a2" = "$f_src" ] || vd_isbad "$(vd_host "$f_a2")" || { f_sl=$VD_STALL_BPS; f_st=$VD_STALL_SEC; break; }
    done
    if [ "$f_n" -le 1 ] 2>/dev/null; then
        curl_do -fsSL --retry 2 --retry-delay 3 --connect-timeout 20 --max-time 1800 --speed-limit $f_sl --speed-time $f_st -C - -o "$f_o" "$f_src" 2>"$TMP/curl.err"
        return $?
    fi
    mkdir -p "$f_d" || return 23
    [ "$(cat "$f_d/plan" 2>/dev/null)" = "$f_t $f_n" ] || { rm -f "$f_d"/*; echo "$f_t $f_n" > "$f_d/plan"; }
    f_len=$(( (f_t + f_n - 1) / f_n )); f_i=0; f_pids=
    while [ $f_i -lt $f_n ]; do
        f_a=$((f_i * f_len)); f_b=$((f_a + f_len - 1)); [ $f_b -lt $f_t ] || f_b=$((f_t - 1))
        f_h=$(fsize "$f_d/$f_i"); f_h=${f_h:-0}
        [ $((f_a + f_h)) -le $((f_b + 1)) ] || { rm -f "$f_d/$f_i"; f_h=0; }   # 比这一段还长：坏了，重下这段
        if [ $((f_a + f_h)) -le $f_b ]; then
            # 先写到临时增量文件 .part，校验 HTTP 206 且不超段长再并入段文件；非 206（如源忽略 Range 返回 200 整文件）直接丢弃 .part，不污染/不删已下好的进度
            (
                rm -f "$f_d/$f_i.part"
                f_c=0
                f_hc=$(curl_do -fsSL --connect-timeout 20 --max-time 1800 --speed-limit $f_sl --speed-time $f_st --stderr "$f_d/err.$f_i" \
                    -w '%{http_code}' -r $((f_a + f_h))-$f_b -o "$f_d/$f_i.part" "$f_src") || f_c=$?
                f_ps=$(fsize "$f_d/$f_i.part"); f_ps=${f_ps:-0}
                if [ "$f_hc" = 206 ] && [ "$f_ps" -gt 0 ] 2>/dev/null; then
                    if [ $((f_h + f_ps)) -le $((f_b - f_a + 1)) ]; then
                        if [ "$f_h" = 0 ]; then mv -f "$f_d/$f_i.part" "$f_d/$f_i" || f_c=23
                        else cat "$f_d/$f_i.part" >> "$f_d/$f_i" && rm -f "$f_d/$f_i.part" || f_c=23; fi
                    else
                        rm -f "$f_d/$f_i.part"; [ $f_c != 0 ] || f_c=18
                    fi
                else
                    rm -f "$f_d/$f_i.part"
                    [ "$f_hc" = 200 ] && f_c=33
                    [ $f_c != 0 ] || f_c=18
                fi
                exit $f_c
            ) &
            f_pids="$f_pids $!"
        fi
        f_i=$((f_i + 1))
    done
    f_rc=0; for f_p in $f_pids; do wait $f_p || f_rc=$?; done
    cat "$f_d"/err.* > "$TMP/curl.err" 2>/dev/null || true
    # 各段长度都对才拼：拼进第 0 段，拼一段删一段
    f_i=0
    while [ $f_i -lt $f_n ]; do
        f_a=$((f_i * f_len)); f_b=$((f_a + f_len - 1)); [ $f_b -lt $f_t ] || f_b=$((f_t - 1))
        f_h=$(fsize "$f_d/$f_i"); f_h=${f_h:-0}
        if [ "$f_h" != $((f_b - f_a + 1)) ]; then
            [ "$f_h" -le $((f_b - f_a + 1)) ] || rm -f "$f_d/$f_i"
            [ $f_rc != 0 ] || f_rc=18   # curl 说成功了但长度不对：当成“传输不完整”，外面会重试
            return $f_rc
        fi
        f_i=$((f_i + 1))
    done
    : > "$f_d/merging" 2>/dev/null || true
    f_i=1
    while [ $f_i -lt $f_n ]; do cat "$f_d/$f_i" >> "$f_d/0" && rm -f "$f_d/$f_i" || return 23; f_i=$((f_i + 1)); done
    mv -f "$f_d/0" "$f_o" && rm -rf "$f_d" || return 23
    return 0
}
# vd_meta 主站地址 [curl 选项…]：元数据先从直链（VD_DIRECT + 同一路径，带 ?t= 绕缓存）拿，拿不到 / 不像元数据（没有 "version" 和
# "url"）时从主站拿。直链和主站是同一台服务器、各自的证书，可信程度一样；元数据里的镜像（可能是第三方的桶）不用来拿元数据。
# 直链现在只放行下载路径，元数据请求回 404，这里就退回主站：多一次很快的请求，站长放行后自动生效。
vd_meta() {
    m_u=$1; shift
    if [ -n "${VD_DIRECT:-}" ]; then
        m_k=${m_u#*://}; m_k=${m_k#*/}
        if m_j=$(curl_do -fsSL --connect-timeout 6 --max-time 15 "${VD_DIRECT%/}/$m_k" 2>/dev/null) \
            && printf '%s' "$m_j" | grep -q '"version"' && printf '%s' "$m_j" | grep -q '"url"'; then
            vlog "meta: from the direct link ${VD_DIRECT%/}/${m_k%%\?*}"; printf '%s' "$m_j"; return 0
        fi
        vlog "meta: direct link has no ${m_k%%\?*}, using the main site"
    fi
    curl_do -fsSL "$@" "$m_u"
}
# END vd_dl
# vd_download 地址 输出文件 总字节（0 = 不知道）：断点续传；卡住 / 断了自动重试（连续 5 次没进展才放弃，DL_RC = curl 的退出码）。
# 画面：已下 / 总共 MB、速度、剩余时间；慢（< 50 KB/s 超过 20 秒，或预计超过 20 分钟）、卡住（15 秒没数据）时说清楚是网络的问题。
DL_RC=0; DL_EARLY=
# #572：断网（没有默认路由）时 curl 报 6 / 7 不是镜像的错。以前照样记一次失败、把镜像标坏，5 秒一轮，半分钟就把重试次数用掉大半
#（后台自动更新时 Wi-Fi 在休眠前断开的那台：几秒内到 4/8）。现在：不计数、不标坏，等默认路由回来再接着下，
# 每次最多等 2 分钟，一次下载里最多等 6 次（12 分钟），超过了回到原来的计数逻辑。有默认路由、或者读不到路由表：和以前完全一样。
vd_net_down() {
    [ -r /proc/net/route ] || return 1
    awk 'NR > 1 && $2 == "00000000" && ($4 + 0) % 2 == 1 { f = 1 } END { exit f ? 1 : 0 }' /proc/net/route 2>/dev/null
}
vd_net_wait() {   # 0 = 刚才是断网，已经等过，调用方直接重试；1 = 照常处理
    case "${DL_RC:-0}" in 6|7) ;; *) return 1 ;; esac
    vd_net_down || return 1
    VD_NETW=$((${VD_NETW:-0} + 1)); [ $VD_NETW -le 6 ] || return 1
    vlog "download: no default route (curl $DL_RC), waiting for the network ($VD_NETW/6), not counted as a retry"
    show "网络断了，等它恢复后接着下，下好的部分不会丢…"
    nw_i=0; while [ $nw_i -lt 24 ] && vd_net_down; do sleep 5; nw_i=$((nw_i + 1)); done
    return 0
}
vd_download() {
    du_u=$1; du_o=$2; du_t=${3:-0}; [ "$du_t" -gt 0 ] 2>/dev/null || du_t=0
    du_try=0; du_tot=0; du_max=${VD_MAX_TRIES:-20}; du_rst=0
    du_peak=$(vd_have "$du_o")
    du_max_sz=$du_peak; du_max_pct=0; du_rst_msg=; rm -f "$TMP/dl.reset"
    if [ $du_t -gt 0 ] && [ "$du_max_sz" -gt 0 ] 2>/dev/null; then
        du_max_pct=$((du_max_sz / 1024 * 100 / (du_t / 1024 + 1)))
        [ $du_max_pct -gt 100 ] && du_max_pct=100; [ $du_max_pct -lt 0 ] && du_max_pct=0
    fi
    du_spd=0; du_slow=0; du_stall=0; du_t0=$(vp_now); DL_RC=0
    while :; do
        [ $du_t -gt 0 ] && [ -f "$du_o" ] && [ "$(fsize "$du_o")" -gt "$du_t" ] 2>/dev/null && { vlog "download: partial file larger than expected ($du_t B), restarting clean"; rm -f "$du_o"; }
        du_a=$(vd_have "$du_o"); du_last=$du_a; du_lt=$(vp_now); du_at=$du_lt; du_killed=
        # 剩余空间不够放下剩下的部分（+ 4 MB 余量）：不再下，清掉半截文件，明确报“空间不足”（curl 23 = 写入失败）
        if [ $du_t -gt 0 ]; then
            du_fk=$(vd_freekb "$(dirname "$du_o")"); du_nk=$(( (du_t - du_a) / 1024 + 4096 ))
            if [ "${du_fk:--1}" -ge 0 ] && [ "$du_fk" -lt "$du_nk" ]; then
                vlog "dlfail: no space: need ${du_nk} KB more, only ${du_fk} KB free in $(dirname "$du_o"), removing the partial download"
                rm -rf "$du_o" "$du_o.seg" "$du_o.rc"; DL_RC=23; return 1
            fi
        fi
        # 结束标记文件 + kill -0 一起看（同 bootstrap-legacy.sh：只看 kill -0 时 busybox 测试里偶尔一直转圈，进程早就结束了）
        rm -f "$du_o.rc"
        { vd_fetch "$du_u" "$du_o" "$du_t" && echo 0 > "$du_o.rc" || echo $? > "$du_o.rc"; } &
        du_p=$!
        while [ ! -s "$du_o.rc" ] && kill -0 $du_p 2>/dev/null; do
            sleep 1
            if [ -f "$TMP/dl.reset" ]; then
                rm -f "$TMP/dl.reset"
                du_max_pct=0; du_max_sz=0; du_rst_msg="当前源不支持分段续传，已切换来源重新下载…"
                vp_progress 0 "切换来源重新下载…" "$du_rst_msg" force
            fi
            du_sz=$(vd_have "$du_o"); du_now=$(vp_now); du_dt=$((du_now - du_lt)); [ $du_dt -ge 1 ] || du_dt=1
            du_in=$(( (du_sz - du_last) / du_dt )); [ $du_in -ge 0 ] || du_in=0
            du_spd=$(( (du_spd * 3 + du_in) / 4 )); du_last=$du_sz; du_lt=$du_now
            if [ $du_in = 0 ]; then [ $du_stall = 0 ] && du_stall=$du_now; else du_stall=0; fi
            du_el=$((du_now - du_t0))
            if [ $du_el -ge 6 ] && [ $du_spd -lt 51200 ]; then [ $du_slow = 0 ] && du_slow=$du_now; else du_slow=0; fi
            du_dsz=$du_sz
            if [ "$du_dsz" -lt "$du_max_sz" ] 2>/dev/null; then du_dsz=$du_max_sz; else du_max_sz=$du_dsz; fi
            du_pct=-1; du_eta=
            if [ $du_t -gt 0 ]; then
                du_pct=$((du_dsz / 1024 * 100 / (du_t / 1024 + 1)))
                [ $du_pct -gt 100 ] && du_pct=100; [ $du_pct -lt 0 ] && du_pct=0
                [ -f "$du_o.seg/merging" ] && du_pct=99
                if [ "$du_pct" -lt "$du_max_pct" ] 2>/dev/null; then du_pct=$du_max_pct; else du_max_pct=$du_pct; fi
                [ $du_spd -gt 0 ] && du_eta=$(( (du_t - du_dsz) / du_spd ))
                [ "${du_eta:-0}" -ge 0 ] 2>/dev/null || du_eta=0
            fi
            # 没速度 / 卡住 / 超过 24 小时：不显示一个离谱的剩余时间（2026-11-14 断网测试显示过 17852:35:30）
            du_etxt=; [ -n "$du_eta" ] && du_etxt=" · 剩余 $(vp_mmss $du_eta)"
            if [ $du_t -gt 0 ] && { [ $du_in = 0 ] || [ $du_spd -lt 1024 ] || [ "${du_eta:-0}" -gt 86400 ]; }; then du_etxt=" · 剩余时间：等网络恢复"; du_eta=; fi
            du_l1="$(vp_mb $du_dsz)${du_t:+ / $(vp_mb $du_t)} MB · $(vp_rate $du_spd)$du_etxt"
            [ $du_t -gt 0 ] || du_l1="$(vp_mb $du_dsz) MB · $(vp_rate $du_spd)"
            du_l2=$NET_SUM
            if [ -n "$du_rst_msg" ]; then
                if [ "$du_pct" -ge 15 ] 2>/dev/null; then du_rst_msg=; else du_l2="$du_rst_msg"; fi
            fi
            if [ $du_el -ge 5 ]; then
                if [ $du_spd -ge 51200 ]; then du_l2="${du_l2}　■ 速度 $(vp_rate $du_spd)（正常）"; else du_l2="${du_l2}　□ 速度 $(vp_rate $du_spd)（很慢）"; fi
            fi
            VP_EN2=
            [ -f "$du_o.seg/merging" ] && du_stall=0
            if [ $du_stall != 0 ] && [ $((du_now - du_stall)) -ge 60 ]; then
                vlog "download: stalled at $du_sz bytes for $((du_now - du_stall))s, restarting fetch"
                for _kp in /proc/[0-9]*; do
                    _kp=${_kp##*/}; [ "$_kp" = "$$" ] && continue
                    tr '\0' ' ' < "/proc/$_kp/cmdline" 2>/dev/null | grep -Fq "$du_o" && kill "$_kp" 2>/dev/null || true
                done
                kill $du_p 2>/dev/null || true
                du_killed=stall
                break
            fi
            if [ $du_stall != 0 ] && [ $((du_now - du_stall)) -ge 15 ]; then
                VP_EN2="Stalled $((du_now - du_stall))s, will retry. Network problem."
                du_l2="网络卡住了：$((du_now - du_stall)) 秒没有收到数据，会自动重试（下好的部分不会丢）。
这是网络的问题，不是机器的问题。"
            elif { [ $du_slow != 0 ] && [ $((du_now - du_slow)) -ge 20 ]; } || { [ -n "$du_eta" ] && [ "$du_eta" -gt 1200 ]; }; then
                if [ -n "$du_eta" ]; then du_et2="预计还要 $((du_eta / 60)) 分钟"; VP_EN2="Network slow: ~$((du_eta / 60)) min left. Not the device."
                else du_et2="剩余时间要等网速恢复才算得出"; VP_EN2="Network very slow. Not the device."; fi
                du_l2="网络很慢：${du_et2}。不是机器的问题；
可以换个网络，或改用离线整包（官网下载，电脑拷进 Kindle）。"
            fi
            vp_progress $du_pct "$du_l1" "$du_l2"
            # 新的整包把 bin/fbink 放在最前面（打包脚本）：下了几 MB 就能把它先解出来，换上整屏方块画面
            if [ -z "$DL_EARLY" ] && [ "$VP_MODE" != fb ] && [ $du_sz -gt 3145728 ]; then
                DL_EARLY=1; mkdir -p "$TMP/early"
                du_f=$du_o; [ -f "$du_o.seg/0" ] && du_f=$du_o.seg/0   # 分段下载时文件开头在第 0 段
                tar -xzf "$du_f" -C "$TMP/early" veradroid-pw6/bin/fbink >/dev/null 2>&1 || true
                [ -x "$TMP/early/veradroid-pw6/bin/fbink" ] && vp_upgrade "$TMP/early/veradroid-pw6/bin/fbink"
            fi
        done
        DL_RC=0; wait $du_p 2>/dev/null || true; VP_EN2=
        DL_RC=$(cat "$du_o.rc" 2>/dev/null || echo 1); rm -f "$du_o.rc"; [ -n "$DL_RC" ] || DL_RC=1
        du_sz=$(vd_have "$du_o")
        # 日志：哪个镜像（只写域名）、curl 退出码、这一轮用了多久、下了多少（没有 IP / 路径 / 查询 / 用户信息）
        du_h=$(vd_host "$(cat "$TMP/dl.src" 2>/dev/null)"); du_dtt=$(( $(vp_now) - du_at ))
        du_osz=$(fsize "$du_o"); du_osz=${du_osz:-0}
        if [ $DL_RC = 0 ] && { [ $du_t -le 0 ] || [ "$du_osz" -eq "$du_t" ] 2>/dev/null; }; then vlog "dlok: mirror=$du_h elapsed=${du_dtt}s got=$((du_sz - du_a))B total=${du_sz}B"; rm -f "$TMP"/dl.fc.* 2>/dev/null; return 0; fi
        [ $DL_RC != 0 ] || DL_RC=18
        [ $du_t -gt 0 ] && [ -f "$du_o" ] && [ "$du_osz" -eq "$du_t" ] 2>/dev/null && { vlog "dlok: mirror=$du_h elapsed=${du_dtt}s total=${du_sz}B (already complete)"; return 0; }
        vd_net_wait && continue   # 断网：等网络回来再试，不算一次失败（#572）
        # 服务器不支持断点续传（33 / 36）或单流 416（curl -f 返回 22）：
        # 分段模式下遇到 33（某源忽略 Range 返回 200）不删已下好的分段，标坏当前源换下一个；单流才从头来（最多重置 1 次，防止 98%->0% 死循环）
        du_was_rst=0
        case "$DL_RC" in
            33|36)
                if [ ! -d "$du_o.seg" ]; then
                    if [ $du_rst -lt 1 ]; then rm -rf "$du_o" "$du_o.seg"; du_sz=0; du_rst=$((du_rst + 1)); du_was_rst=1; fi
                fi ;;
            22)
                if [ ! -d "$du_o.seg" ] && [ -s "$du_o" ] && [ $du_rst -lt 1 ]; then
                    rm -f "$du_o"; du_sz=0; du_rst=$((du_rst + 1)); du_was_rst=1
                fi ;;
        esac
        if [ "$du_was_rst" = 1 ]; then du_max_pct=0; du_max_sz=0; du_rst_msg="当前源不支持续传，已切换来源重新下载…"; fi
        # 只有真正突破历史最高水位 + 512 KB 才重置连续失败计数（防止 75%~90% 反复删段重下导致无限循环）；同时受总轮次上限 du_max 保护
        if [ $((du_sz - du_peak)) -gt 524288 ]; then du_try=0; du_peak=$du_sz; fi
        du_try=$((du_try + 1)); du_tot=$((du_tot + 1))
        vlog "download: curl rc=$DL_RC at $du_sz bytes ($(head -c 200 "$TMP/curl.err" 2>/dev/null | tr '\n' ' ')), attempt $du_try/5 (total $du_tot/$du_max)"
        vlog "dlfail: mirror=$du_h curl=$DL_RC${du_killed:+ ($du_killed)} elapsed=${du_dtt}s got=$((du_sz - du_a))B total=${du_sz}B attempt=$du_try/5"
        # 这一轮几乎没下到东西 / 超时 / 卡住（curl 28；新固件的 curl 把低速中止报成 100 / 102，文字都是 "Operation too slow"）：这个镜像本次不再用，下一轮换下一个（下好的部分和各段保留，续传）
        # 同一个镜像连续失败两轮也不再用（掉线型的镜像每轮正好下到 512 KB 以上，上面的条件永远不触发，试满 5 轮才放弃，别的镜像和主站一次都没试）
        du_fc="$TMP/dl.fc.$(printf '%s' "$du_h" | tr -c 'A-Za-z0-9' _)"; du_nf=$(( $(cat "$du_fc" 2>/dev/null || echo 0) + 1 )); echo $du_nf > "$du_fc" 2>/dev/null
        du_switched=0
        if [ $((du_sz - du_a)) -lt 524288 ] || [ $du_nf -ge 2 ] || [ "$DL_RC" = 28 ] || [ "$DL_RC" = 33 ] || [ "$DL_RC" = 100 ] || [ "$DL_RC" = 102 ] || grep -qi 'too slow' "$TMP/curl.err" 2>/dev/null || [ -n "$du_killed" ]; then
            [ -z "$du_h" ] || { vd_bad "$du_h"; du_switched=1; vlog "download: $du_h marked bad, switching to the next source"; }
        fi
        if [ $du_try -ge 5 ] || [ $du_tot -ge $du_max ]; then
            rm -rf "$du_o" "$du_o.seg" "$du_o.rc"   # 放弃了：不留半截文件占空间
            return 1
        fi
        if [ "$du_was_rst" = 1 ]; then
            VP_EN2="Source does not support resume, restarting ($du_try/5). Not the device."
            vp_progress 0 "正在切换来源重新下载…" "当前源不支持续传，正在从头重试（$du_try/5）…
这是网络的问题，不是机器的问题。" force
        elif [ "$du_switched" = 1 ]; then
            VP_EN2="Mirror failed, switching mirror ($du_try/5). Not the device."
            vp_progress "${du_max_pct:-${du_pct:--1}}" "$(vp_mb ${du_max_sz:-$du_sz}) MB 已下好" "当前镜像连接异常，正在切换镜像重试（$du_try/5）…
这是网络的问题，不是机器的问题。" force
        else
            VP_EN2="Network dropped, retrying ($du_try/5). Not the device."
            vp_progress "${du_max_pct:-${du_pct:--1}}" "$(vp_mb ${du_max_sz:-$du_sz}) MB 已下好" "网络断了 / 卡住了，正在重试（$du_try/5）…
这是网络的问题，不是机器的问题。" force
        fi
        sleep 5
    done
}
# BEGIN vd_sys_reclaim（bootstrap.sh / bootstrap-legacy.sh / Mini 的 bootstrap-mini.sh 三份一样，tests/install-holder-test.sh 比对）
# #447（KT6 2.10.151 -> 2.10.152 在线更新卡在“解压安装包”，代码 32）：旧版（2.10.149-2.10.151 / 2.0.153-2.0.155 / 0.9.157-0.9.159、
# Mini 0.4.89-0.4.90）退出或停 Android 时系统盘卸不干净（#437：命令监听占着系统盘上的 veradroid.log，盘只能延迟卸载，loop 一直摘不掉）。
# 以前安装器只会重试摘 loop，必然失败，只能让用户重启 Kindle。安装器是独立运行的，不能用旧版的 common.sh，这里自己做：
#  1. 找出还占着系统盘的进程：打开着盘上的文件、当前目录 / 根目录 / 程序在盘上、映射了盘上的文件、挂载命名空间里还挂着它；
#  2. 是 VeraDroid 的（命令行带 veradroid、程序 / 根目录在盘上、在 Android 容器的挂载命名空间里）就结束掉（先 TERM，1 秒后 KILL），
#     Kindle 自己的只记进日志不动；安装器自己和它派出的子进程不算；
#  3. 关掉盘上的交换文件（盘已延迟卸载时把同一个 loop 再挂一次、从那里关）；
#  4. 卸掉残留挂载（不行就延迟卸载）、摘 loop（盘上的 system.sqsh 这类先摘，镜像最后）。
# 之后由调用方再看一次镜像还在不在 loop 上。占用者和处理结果都写进安装日志。
# 用法：vd_sys_reclaim <镜像文件名> <系统盘挂载点> <写日志的命令> [scan]（scan：只把占用者写进日志，什么都不动）
# 要在 Kindle 自带的老 BusyBox 1.28 上能跑（门禁用 oldbb_check.sh 查；它的 awk 把 x = x (…) 当函数调用、运行时才报错，拼接要写成 x = x "" (…)）；不用 pgrep / pkill / fuser / lsof（老固件没有）。
vr_loops() { # 镜像文件名 挂载点 -> 每行 “loopN 主:次”：抓着镜像的 loop，和文件在这块盘上的 loop（system.sqsh 等）
    for vr_b in /sys/block/loop*/loop/backing_file; do
        [ -r "$vr_b" ] || continue
        vr_f=$(cat "$vr_b" 2>/dev/null) || vr_f=
        case "$vr_f" in
            */"$1"|*/"$1"" (deleted)"|"$2"/*) ;;
            # 系统盘延迟卸载以后，盘上文件的路径不再从 / 算起（只剩盘里的相对路径），按这个路径找不到；Kindle 自己的 sqsh 都找得到
            /*.sqsh|/*.img) [ -e "$vr_f" ] && continue ;;
            *) continue ;;
        esac
        vr_d=${vr_b%/loop/backing_file}
        echo "${vr_d##*/} $(cat "$vr_d/dev" 2>/dev/null)"
    done
    return 0
}
vr_mine() { # pid：是安装器自己或它派出的子进程
    vr_q=$1; vr_n=0
    while [ -n "$vr_q" ] && [ "$vr_q" != 0 ] && [ "$vr_q" != 1 ] && [ $vr_n -lt 64 ]; do
        [ "$vr_q" = "$$" ] && return 0
        vr_q=$(sed -n 's/^PPid:[[:space:]]*//p' /proc/$vr_q/status 2>/dev/null) || vr_q=
        vr_n=$((vr_n + 1))
    done
    return 1
}
vr_anc() { # pid：是安装器的祖先（桌面里点的更新：命令监听就是安装器的祖先，也是 #437 的占用者）
    vr_q=$(sed -n 's/^PPid:[[:space:]]*//p' /proc/$$/status 2>/dev/null) || vr_q=; vr_n=0
    while [ -n "$vr_q" ] && [ "$vr_q" != 0 ] && [ $vr_n -lt 64 ]; do
        [ "$vr_q" = "$1" ] && return 0
        vr_q=$(sed -n 's/^PPid:[[:space:]]*//p' /proc/$vr_q/status 2>/dev/null) || vr_q=
        vr_n=$((vr_n + 1))
    done
    return 1
}
vr_holders() { # 设好 VR_DEVS（“主:次” 列表）后：每行 “pid 怎么占着的”
    vr_dec=; vr_hex=
    for vr_m in $VR_DEVS; do
        vr_ma=${vr_m%%:*}; vr_mi=${vr_m##*:}
        case "$vr_ma$vr_mi" in ''|*[!0-9]*) continue ;; esac
        vr_dec="$vr_dec $((vr_ma * 256 + vr_mi))"
        vr_hex="$vr_hex $(printf '%02x:%02x' "$vr_ma" "$vr_mi")"
    done
    [ -n "$vr_dec" ] || return 0
    # 别的挂载命名空间里还挂着这块盘（Android 容器那边的进程；3.0 内核没有 /proc/<pid>/ns/mnt，直接看各进程的 mountinfo）：
    # 只在安装器自己这边已经没挂着它的时候才这样认（挂着的话人人的 mountinfo 里都有）
    vr_mymi=$(awk -v s=" $VR_DEVS " 'index(s, " " $3 " ") { print "y"; exit }' /proc/$$/mountinfo 2>/dev/null) || vr_mymi=
    for vr_p in /proc/[0-9]*; do
        vr_p=${vr_p#/proc/}
        [ "$vr_p" = "$$" ] && continue
        vr_why=$(stat -L -c '%d %n' /proc/$vr_p/cwd /proc/$vr_p/root /proc/$vr_p/exe /proc/$vr_p/fd/* 2>/dev/null |
            awk -v s=" $vr_dec " 'index(s, " " $1 " ") { n = $2; sub(/^\/proc\/[0-9]+\//, "", n); w = w "" (w == "" ? "" : ",") n } END { print w }') || vr_why=
        if [ -z "$vr_why" ]; then
            vr_why=$(awk -v s=" $vr_hex " 'index(s, " " $4 " ") && $5 != 0 { print "maps"; exit }' /proc/$vr_p/maps 2>/dev/null) || vr_why=
        fi
        if [ -z "$vr_why" ] && [ -z "$vr_mymi" ]; then
            vr_why=$(awk -v s=" $VR_DEVS " 'index(s, " " $3 " ") { print "mountns"; exit }' /proc/$vr_p/mountinfo 2>/dev/null) || vr_why=
        fi
        [ -n "$vr_why" ] || continue
        vr_mine "$vr_p" && vr_why="$vr_why,self"
        echo "$vr_p $vr_why"
    done
    return 0
}
vr_isvd() { # pid 怎么占着的 -> 0 = VeraDroid 的进程
    case "$(tr '\000' ' ' 2>/dev/null < /proc/$1/cmdline)" in *veradroid*|*VeraDroid*) return 0 ;; esac
    case ",$2," in *,root,*|*,exe,*|*,mountns,*) return 0 ;; esac
    vr_n1=$(readlink /proc/1/ns/mnt 2>/dev/null) || vr_n1=
    vr_np=$(readlink /proc/$1/ns/mnt 2>/dev/null) || vr_np=
    [ -n "$vr_n1" ] && [ -n "$vr_np" ] && [ "$vr_n1" != "$vr_np" ] && return 0
    return 1
}
vr_desc() { # pid -> “名字: 命令行”（日志用，截短）
    vr_c=$(cat /proc/$1/comm 2>/dev/null) || vr_c=?
    vr_a=$(tr '\000' ' ' 2>/dev/null < /proc/$1/cmdline | cut -c1-100) || vr_a=
    echo "$vr_c: $vr_a"
}
vd_sys_reclaim() { # 镜像文件名 挂载点 写日志的命令 [scan]
    vr_img=$1; vr_sys=$2; vr_lg=$3; vr_scan=${4:-}
    vr_l=$(vr_loops "$vr_img" "$vr_sys")
    VR_DEVS=$(printf '%s\n' "$vr_l" | awk 'NF == 2 { printf "%s ", $2 }')
    $vr_lg "sys reclaim${vr_scan:+ (scan)}: loops still holding the system disk: $(printf '%s\n' "$vr_l" | awk 'NF { printf "%s ", $1 }')"
    vr_h=$(vr_holders)
    vr_kill=
    if [ -z "$vr_h" ]; then
        $vr_lg "sys reclaim: no process holds it (a lazily unmounted tree or a swap file may still be releasing)"
    fi
    vr_old_ifs=$IFS
    IFS='
'
    for vr_e in $vr_h; do
        IFS=$vr_old_ifs
        vr_p=${vr_e%% *}; vr_w=${vr_e#* }
        vr_t="kindle process, not touched"
        vr_ds=$(vr_desc "$vr_p")
        if [ "${vr_w%,self}" != "$vr_w" ]; then
            vr_t="the installer itself, not touched"
        elif vr_isvd "$vr_p" "$vr_w"; then
            vr_t="veradroid process"
            if [ -z "$vr_scan" ]; then
                vr_t="veradroid process, stopped"
                vr_anc "$vr_p" && vr_t="veradroid process (installer's ancestor), stopped"
                kill -CONT "$vr_p" 2>/dev/null || true
                kill -TERM "$vr_p" 2>/dev/null || true
                vr_kill="$vr_kill $vr_p"
            fi
        fi
        $vr_lg "sys reclaim: pid $vr_p ($vr_ds) holds it via $vr_w: $vr_t"
    done
    IFS=$vr_old_ifs
    if [ -n "$vr_scan" ]; then
        vr_sw=$(awk 'NR > 1 && $2 == "file" { printf "%s ", $1 }' /proc/swaps 2>/dev/null) || vr_sw=
        [ -z "$vr_sw" ] || $vr_lg "sys reclaim: swap files on: $vr_sw"
        return 0
    fi
    if [ -n "$vr_kill" ]; then
        sleep 1
        for vr_p in $vr_kill; do
            [ -d /proc/$vr_p ] || continue
            kill -KILL "$vr_p" 2>/dev/null || true
            $vr_lg "sys reclaim: pid $vr_p did not exit on TERM, killed"
        done
        sleep 1
    fi
    # 盘上的交换文件（不在任何进程里，只在内核里抓着盘）：路径还在就直接 swapoff；盘已经延迟卸载了，/proc/swaps 里只剩盘内的
    # 相对路径（按它找不到文件，模拟器 kv-5136 0.9.159 实测 “/vdswap.img”）：把同一个 loop 再挂一次（内核给的是同一个文件系统），从那里 swapoff
    vr_sw=$(awk 'NR > 1 && $2 == "file" { print $1 }' /proc/swaps 2>/dev/null) || vr_sw=
    vr_gone=
    for vr_s in $vr_sw; do
        case "$vr_s" in
            "$vr_sys"/*) if swapoff "$vr_s" 2>/dev/null; then $vr_lg "sys reclaim: swap file $vr_s off"; else $vr_lg "sys reclaim: swapoff $vr_s failed"; fi ;;
            /*) [ -e "$vr_s" ] || vr_gone="$vr_gone $vr_s" ;;
        esac
    done
    if [ -n "$vr_gone" ]; then
        vr_tm=/tmp/vd-reclaim-swap.$$
        for vr_x in $(printf '%s\n' "$vr_l" | awk 'NF { print $1 }'); do
            [ -n "$vr_gone" ] || break
            vr_dv=/dev/$vr_x; [ -b "$vr_dv" ] || vr_dv=/dev/loop/${vr_x#loop}
            mkdir -p "$vr_tm" 2>/dev/null || break
            mount "$vr_dv" "$vr_tm" 2>/dev/null || { rmdir "$vr_tm" 2>/dev/null; continue; }
            vr_left=
            for vr_s in $vr_gone; do
                if [ -e "$vr_tm$vr_s" ] && swapoff "$vr_tm$vr_s" 2>/dev/null; then $vr_lg "sys reclaim: swap file $vr_s (on the detached system disk) off"
                else vr_left="$vr_left $vr_s"; fi
            done
            vr_gone=$vr_left
            umount "$vr_tm" 2>/dev/null || umount -l "$vr_tm" 2>/dev/null || true
            rmdir "$vr_tm" 2>/dev/null || true
        done
        [ -z "$vr_gone" ] || $vr_lg "sys reclaim: swap files still on:$vr_gone"
    fi
    # 残留挂载：系统盘挂载点和它下面的（最深的先），以及挂着这些 loop 的任何地方
    vr_mt=$(awk -v d="$vr_sys" -v s=" $(printf '%s\n' "$vr_l" | awk 'NF { printf "%s ", $1 }')" '
        { m = $2; dv = $1; sub(/^\/dev\/(block\/)?/, "", dv); sub(/^loop\//, "loop", dv)
          if (m == d || index(m, d "/") == 1 || index(s, " " dv " ")) print length(m), m }' /proc/mounts 2>/dev/null | sort -rn | awk '{ print $2 }') || vr_mt=
    for vr_m in $vr_mt; do
        if umount "$vr_m" 2>/dev/null; then $vr_lg "sys reclaim: unmounted $vr_m"
        elif umount -l "$vr_m" 2>/dev/null; then $vr_lg "sys reclaim: lazily unmounted $vr_m"
        else $vr_lg "sys reclaim: could not unmount $vr_m"; fi
    done
    # 盘上的 loop（system.sqsh 等）先摘，镜像自己的最后
    for vr_pass in 1 2; do
        for vr_x in $(printf '%s\n' "$vr_l" | awk 'NF { print $1 }'); do
            vr_bf=$(cat /sys/block/$vr_x/loop/backing_file 2>/dev/null) || continue
            case "$vr_bf" in */"$vr_img"|*/"$vr_img"" (deleted)") [ $vr_pass = 1 ] && continue ;; *) [ $vr_pass = 2 ] && continue ;; esac
            vr_dv=/dev/$vr_x; [ -b "$vr_dv" ] || vr_dv=/dev/loop/${vr_x#loop}
            losetup -d "$vr_dv" 2>/dev/null || true
        done
        sleep 1
    done
    vr_n=0
    while [ $vr_n -lt 5 ] && [ -n "$(vr_loops "$vr_img" "$vr_sys")" ]; do
        sleep 1; vr_n=$((vr_n + 1))
    done
    vr_left=$(vr_loops "$vr_img" "$vr_sys" | awk 'NF { printf "%s ", $1 }')
    $vr_lg "sys reclaim: done, loops left: ${vr_left:-none}"
    return 0
}
# END vd_sys_reclaim
# 与 boot/lib/common.sh 的 loop_mount 相同：有的机型（KT6）只有 /dev/loop/N 节点，mount -o loop 会失败
# 和 boot/lib/common.sh 的 storage_mount 一样：镜像如果还挂在某个 loop 设备上（上次延迟卸载的挂载树没放手），
# 再挂一次就是两个文件系统实例同时写同一个镜像，数据必坏。先摘掉残留的 loop，摘不掉就不装。
img_loops() {
    for b in /sys/block/loop*/loop/backing_file; do
        case "$(cat "$b" 2>/dev/null)" in *veradroid-sys.img) d=${b%/loop/backing_file}; echo "${d##*/}" ;; esac
    done
}
img_free() { # [最多等几秒，默认 25]
    i=0
    while [ -n "$(img_loops)" ]; do
        for l in $(img_loops); do n=${l#loop}; losetup -d /dev/loop$n 2>/dev/null || losetup -d /dev/loop/$n 2>/dev/null; done
        [ -z "$(img_loops)" ] && return 0
        i=$((i + 1)); [ $i -ge ${1:-25} ] && return 1
        sleep 1
    done
    return 0
}
loop_mount() { # img dir
    # #447：摘不掉就先自己清理旧一轮的占用者（vd_sys_reclaim），清理后还不行才报代码 32，占用者写进 install-detail.log
    if ! img_free 3; then
        vlog "the system image is still on a loop device: cleaning up what the previous VeraDroid left behind"
        vd_sys_reclaim "${1##*/}" "$2" vlog
        img_free 10 || {
            vd_sys_reclaim "${1##*/}" "$2" vlog scan
            die "系统盘还在被上次的进程占用：请重启 Kindle 后再安装"; }
    fi
    # 3.0 内核的 ext3 要带 user_xattr（见 boot/lib/common.sh 的 LOOPOPT：没有它 Android 每次开机删光应用数据）
    lo=rw,noatime; case "$(uname -r)" in 3.*) lo=rw,noatime,user_xattr ;; esac
    mount -o loop,$lo "$1" "$2" 2>/dev/null && return 0
    for d in /dev/loop/[0-9]* /dev/loop[0-9]*; do
        [ -b "$d" ] || continue
        losetup "$d" >/dev/null 2>&1 && continue
        losetup "$d" "$1" 2>/dev/null || continue
        { mount -t ext4 -o $lo "$d" "$2" 2>/dev/null || mount -t ext3 -o $lo "$d" "$2" 2>/dev/null; } && return 0   # 3.0 内核只有 ext3
        losetup -d "$d" 2>/dev/null
    done
    return 1
}
# 安装失败自动上传日志（功能清单第 4 条）：不是网络（11–16）、不是空间不够（21）的失败，把两个安装日志的末尾和一份失败摘要
# 打包传到官网的诊断接口（/api/diag/upload，和 Kindle 里“问题反馈”同一个），屏幕上写出编号，用户反馈时报编号就行，不用去找日志文件。
# 只发匿名 ID（序列号前 6 位 = 机型代码 + 加盐哈希，和宿主的 vd_diag_anon_id 一样）；VD_NO_DIAG_UPLOAD=1 关掉。
# set -eu 下不能失败：每一步都 || 兜住，最多等 25 秒，传不上就什么都不显示。成功时输出编号。
vd_fail_upload() { # 代码 原因
    [ "${VD_NO_DIAG_UPLOAD:-0}" = 1 ] && return 1
    command -v curl >/dev/null 2>&1 || return 1
    fu_d=/tmp/vd-fail.$$; fu_t=/tmp/vd-fail.$$.tgz
    rm -rf "$fu_d" "$fu_t" 2>/dev/null || true
    mkdir -p "$fu_d" 2>/dev/null || return 1
    for fu_f in install.log install-detail.log; do
        [ -f "/mnt/base-us/veradroid/logs/$fu_f" ] && { tail -c 300000 "/mnt/base-us/veradroid/logs/$fu_f" > "$fu_d/$fu_f" 2>/dev/null || true; }
    done
    { echo "code=$1"; echo "reason=$2"; echo "model=${MODEL:-?}"; echo "target=${VD_VERSION:-}"
      echo "installed=$(cat /mnt/base-us/veradroid/version 2>/dev/null || true)"
      echo "kindle=$(head -1 /etc/prettyversion.txt 2>/dev/null || true)"; echo "kernel=$(uname -r 2>/dev/null || true)"
      df -k /mnt/base-us 2>/dev/null | tail -1 || true; } > "$fu_d/install-fail.txt" 2>/dev/null || true
    ( cd "$fu_d" && tar -czf "$fu_t" . ) 2>/dev/null || { rm -rf "$fu_d" 2>/dev/null || true; return 1; }
    fu_sn=$(cat "$STABLE" 2>/dev/null || true)
    [ -n "$fu_sn" ] || fu_sn=$(idme -g serial 2>/dev/null || true)
    fu_sn=$(printf '%s' "$fu_sn" | tr -cd '0-9A-Za-z' | cut -c1-32)
    if [ "${#fu_sn}" -gt 8 ]; then
        fu_h=$(printf 'veradroid-diag:%s' "$fu_sn" | sha256sum 2>/dev/null | cut -c1-10 || true)
        [ -n "$fu_h" ] || fu_h=$(printf 'veradroid-diag:%s' "$fu_sn" | md5sum 2>/dev/null | cut -c1-10 || true)
        fu_id="$(printf '%s' "$fu_sn" | cut -c1-6)${fu_h:-x}"
    else
        fu_id=
    fi
    fu_m=$(printf '%s' "${MODEL:-}" | tr -cd 'A-Za-z0-9_.-' | cut -c1-24)
    [ -n "$fu_id" ] || fu_id=install-${fu_m:-unknown}   # 读不到序列号：编号前面写机型
    fu_r=$(curl_do -fsS --connect-timeout 8 --max-time 25 -F "device_id=$fu_id" -F "model=$fu_m" -F "version=install-fail-$1" \
        -F "file=@$fu_t;type=application/gzip" "${BASE%/}/api/diag/upload" 2>/dev/null || true)
    rm -rf "$fu_d" "$fu_t" 2>/dev/null || true
    fu_n=$(printf '%s' "$fu_r" | sed -n 's/.*"file": *"\([^"]*\)\.tgz".*/\1/p' | head -1)
    [ -n "$fu_n" ] || return 1
    # 编号 = 机型代码 + 时间（官网后台按它找得到），比整个文件名短，墨水屏上好抄
    fu_s=$(printf '%s' "$fu_n" | sed -n 's/.*-\([0-9]\{8\}-[0-9]\{6\}\)$/\1/p')
    case "$fu_id" in install-*) fu_p=${fu_id#install-} ;; *) fu_p=$(printf '%s' "$fu_id" | cut -c1-6) ;; esac
    printf '%s-%s\n' "$fu_p" "${fu_s:-$fu_n}"
}
die() {
    # 错误代码（给客服 / 日志）：调用方可以设 DIE_CODE，没设就按原因归类。11–15 网络，21 空间，3x 机器这边
    dc=${DIE_CODE:-}
    if [ -z "$dc" ]; then
        case "$*" in
            *空间*) dc=21 ;; *SHA-256*|*校验*) dc=15 ;; *下载*) dc=14 ;; *服务器*) dc=13 ;;
            *系统盘*|*mkfs*) dc=32 ;; *解压*|*rootfs*|*写入*|*安装包结构*) dc=31 ;; *) dc=30 ;;
        esac
    fi
    case "$dc" in
        11) dw="没连 Wi-Fi。
在 Kindle 的 设置 → Wi-Fi 里连上网络，再点一次安装。" ;;
        12) dw="Wi-Fi 连上了，但上不了网（域名解析失败）。不是机器的问题。
换个 Wi-Fi 或手机热点再试；还不行在 veradroid/network.conf 里写 VD_DNS=223.5.5.5。" ;;
        13) dw="连不上 VeraDroid 服务器（可能被墙，或服务器在维护）。不是机器的问题。
过一会儿再试、换个网络，或改用离线整包（官网下载，电脑拷进 Kindle 的 documents）。" ;;
        14) dw="网络太慢，下载超时了。不是机器的问题。
换个网络再点一次安装（下了一半的不会保留，要重新下）；或改用离线整包。" ;;
        15) dw="下载的文件损坏（重下过一次还是不对），多半是网络传输出错。
换个网络再试，或改用离线整包。" ;;
        16) dw="离线安装包拷坏了（校验没通过），不是网络的问题。
重新下载离线包，把里面的文件全部拷进 documents，拷完先安全弹出 USB 再点安装。" ;;
        21) dw="Kindle 存储空间不够。
删掉一些书或文件，留出空间后再点一次安装。什么都没有删除。" ;;
        *) case "$*" in
               # 固件太旧被拒：重启没有用（走查 2.0.210 候选指出：以前也照样提示“长按电源键重启后再点一次安装”）
               *太旧*) dw="这台 Kindle 的固件太旧，VeraDroid 装不了。不是机器坏了，重启也没有用。
先把 Kindle 固件升级到上面写的版本或更新，再点一次安装。这台 Kindle 没有改动。" ;;
               *) dw="机器这边出了问题（详细原因在日志里）。
长按电源键重启 Kindle 后再点一次安装；还不行请把两个日志发给我们。" ;;
           esac ;;
    esac
    # 每个代码在官网有一页说明（原因、办法、离线包），屏幕写不下的都在那里
    dw="$dw
详细办法：veradroid.wenjin.jp/err/$dc"
    case "$dc" in
        1[1-6]|21) ;;
        *) vlog "FAILED code $dc: $* (uploading the install logs)"
           dn=$(vd_fail_upload "$dc" "$*" || true)
           [ -n "$dn" ] && { vlog "install logs uploaded: $dn"; dw="$dw
已自动上传日志，编号 $dn：反馈时写上这个编号就行"; } ;;
    esac
    vlog "FAILED code $dc: $*"
    printf '%s\n' "安装失败（代码 $dc）：$*" "$dw"
    VP_ERR_SHOW=; [ -z "${UI_AUTO:-}" ] && ! android_up && VP_ERR_SHOW=1
    if [ -n "${VP_MODE:-}" ] && [ "${VP_MODE:-none}" != none ] && { [ -n "${VP_ON:-}" ] || [ -n "$VP_ERR_SHOW" ]; }; then
        case "$dc" in
            11) dt="没连 Wi-Fi" ;; 12) dt="上不了网（域名解析失败）" ;; 13) dt="连不上 VeraDroid 服务器" ;; 14) dt="网络太慢，下载超时" ;;
            15) dt="下载的文件损坏" ;; 21) dt="存储空间不够" ;; *) dt="安装出错（机器这边）" ;;
        esac
        # 网络问题：把具体原因（vp_netcheck：DNS / 连接 / TLS / 太慢，该用哪个离线整包）也写上，不只是笼统的一句
        dd_=; case "$dc" in 11|12|13) dd_="
$*"; [ -n "${NC_LINES:-}" ] && dd_="$dd_
$NC_LINES" ;; 2*|3*) dd_="
原因：$*" ;; esac
        vp_error "$dc" "$dt" "$dw$dd_
日志：veradroid/logs/install.log、install-detail.log"
    else
        type vp_status >/dev/null 2>&1 && vp_status "state=error" "code=$dc" "label=$*" "line2=$dw"
        if [ -z "${UI_AUTO:-}" ] && command -v eips >/dev/null 2>&1; then
            vd_eline 3 "VeraDroid install FAILED, code $dc" 60
            vd_eline 4 "$(vp_en_err "$dc" | cut -c1-46)" 60
        fi
    fi
    sleep 8
    exit "$dc"
}

verify_sha() { # file expected
    if command -v sha256sum >/dev/null 2>&1; then
        echo "$2  $1" | ${LOWPRI:-} sha256sum -c - >/dev/null 2>&1
    elif command -v openssl >/dev/null 2>&1; then
        got=$(openssl dgst -sha256 "$1" 2>/dev/null | awk '{print $NF}')
        [ "$got" = "$2" ]
    else
        return 1
    fi
}

# Restore only files that are missing from DEST. busybox tar -k aborts at the
# first file that already exists ("File exists"), so list the archive first and
# extract just the missing names (-T); existing/newer user files are never touched.

# 下载前空间预检：下载目录（$TMP 所在分区）和 /mnt/base-us 都要够放下安装包+余量。
# 不够就明确报需要/剩余 MB，安全退出，不改任何已有安装。
space_check_before_download() { # size_bytes
    need_b=${1:-0}
    [ "$need_b" -gt 0 ] 2>/dev/null || return 0
    # 安装包先下载到 $TMP，再在同一个分区里解压（解压出来和安装包差不多大），两份同时存在。
    # 以前只按“安装包 + 64 MB”检查：空间刚好够下载的设备会白下 270 MB，然后在解压时报“No space left”。
    # 按 MB 算，避免 32 位 shell 里字节数相乘溢出。
    need_mb=$(( need_b / 1048576 * 21 / 10 + 64 ))
    parent=$(dirname "$TMP")
    mkdir -p "$parent" 2>/dev/null || true
    dl_mb=$(df -mP "$parent" 2>/dev/null | awk 'NR==2{print $4}')
    us_mb=$(df -mP /mnt/base-us 2>/dev/null | awk 'NR==2{print $4}')
    vlog "pre-download space: need ${need_mb}M (bundle + unpacked + 64M) dl=${dl_mb:-?}M base-us=${us_mb:-?}M"
    short=
    [ -n "$dl_mb" ] && [ "$dl_mb" -lt "$need_mb" ] 2>/dev/null && short="下载目录只剩 ${dl_mb} MB"
    [ -n "$us_mb" ] && [ "$us_mb" -lt "$need_mb" ] 2>/dev/null && short="${short:+$short；}用户存储(/mnt/base-us)只剩 ${us_mb} MB"
    if [ -n "$short" ]; then
        die "空间不够，无法下载安装包：需要约 ${need_mb} MB（安装包+余量），${short}。没有改动任何文件，请清理空间后重试"
    fi
}

# BEGIN vd_img_unshort
# 系统盘镜像文件比里面的文件系统短（#711：扩容做完之后死机，重启后文件变回扩容前的大小）：内核怎么都不肯挂，以前重装也只会报
# “无法挂载系统盘”。没挂着时把文件补回文件系统的大小（每 8 MB 落盘一次），再完整检查。0 = 不用补 / 补好了；1 = 没补成（VSU_NEED = 还差多少 MB）
vd_img_unshort() {
    VSU_NEED=0
    [ -f "$SYSTEM_IMG" ] || return 0
    [ "$(dd if="$SYSTEM_IMG" bs=1 skip=1080 count=2 2>/dev/null | od -An -tx1 | tr -d ' \n')" = 53ef ] || return 0
    vsu_b=$(dd if="$SYSTEM_IMG" bs=1 skip=1028 count=4 2>/dev/null | od -An -tu4 | tr -d ' \n'); vsu_l=$(dd if="$SYSTEM_IMG" bs=1 skip=1048 count=4 2>/dev/null | od -An -tu4 | tr -d ' \n')
    case "$vsu_b$vsu_l" in ''|*[!0-9]*) return 0 ;; esac
    [ "$vsu_l" -le 6 ] 2>/dev/null || return 0
    set -- $(stat -c %s "$SYSTEM_IMG" 2>/dev/null | awk -v b="$vsu_b" -v l="$vsu_l" '{ f = b * (2 ^ l); printf "%d %d %d", (int($1 / 1024) < f), int($1 / 1048576), int((f + 1023) / 1024) }')
    [ "${1:-0}" = 1 ] || return 0
    vsu_o=$2; vsu_to=$3; vsu_f=$(df -kP /mnt/base-us 2>/dev/null | awk 'NR == 2 { printf "%d", $4 / 1024 }')
    vlog "system image file is $vsu_o MB but its filesystem is $vsu_to MB (free ${vsu_f:-?} MB): extending the file back"
    [ "${vsu_f:-0}" -ge $((vsu_to - vsu_o + 16)) ] || { VSU_NEED=$((vsu_to - vsu_o + 16 - ${vsu_f:-0})); return 1; }
    show "正在修复系统盘…"
    # 文件长度不是整 MB：最后那不满 1 MB 里可能就是文件系统的块，从整 MB 处写零会盖掉它。先在末尾补齐到整 MB
    vsu_r=$(stat -c %s "$SYSTEM_IMG" 2>/dev/null | awk '{ r = $1 % 1048576; printf "%d", (r ? 1048576 - r : 0) }')
    if [ "${vsu_r:-0}" -gt 0 ]; then
        [ $((vsu_r / 4096)) = 0 ] || dd if=/dev/zero bs=4096 count=$((vsu_r / 4096)) >> "$SYSTEM_IMG" 2>/dev/null || return 1
        [ $((vsu_r % 4096)) = 0 ] || dd if=/dev/zero bs=1 count=$((vsu_r % 4096)) >> "$SYSTEM_IMG" 2>/dev/null || return 1
        vsu_o=$((vsu_o + 1))
    fi
    while [ "$vsu_o" -lt "$vsu_to" ]; do
        vsu_n=$((vsu_to - vsu_o)); [ "$vsu_n" -le 8 ] || vsu_n=8
        ${LOWPRI:-} dd if=/dev/zero of="$SYSTEM_IMG" bs=1048576 count=$vsu_n seek=$vsu_o conv=notrunc 2>/dev/null || return 1
        sync; vsu_o=$((vsu_o + vsu_n)); [ -z "${LOWPRI:-}" ] || sleep 1
    done
    vsu_e=$(command -v e2fsck 2>/dev/null) || { [ -x "$VD/bin/e2fsck" ] && vsu_e=$VD/bin/e2fsck; }
    if [ -n "$vsu_e" ]; then "$vsu_e" -f -y "$SYSTEM_IMG" >/dev/null 2>&1; vlog "system image repaired: e2fsck rc=$?"; fi
    return 0
}
# END vd_img_unshort

# BEGIN vd_sys_room_early
# 镜像机型（LOOP=1：系统盘是 /mnt/base-us 上的一个 ext4 镜像）的系统盘空间，在下载之前就查（和后面“空间预检”同一个算法）。
# 以前只在下载 + 备份之后才查：用户诊断（KT6）1.07 -> 1.10 下了 101 MB（20 分钟）、备份 248 MB（5 分钟）以后才报
# “空间不够：需要约 600 MB，只有 575 MB”（代码 21），退回 Kindle，用户看到的就是“点了更新一直没反应”。
# 现在：不够就先在线扩大镜像（和 storage.sh 的自动扩容一样：ext4、一个 loop、resize2fs、losetup -c；中断了有
# veradroid/state/resize.state，下次挂载时 st_recover 收尾），扩不了才停下，什么都还没下载、没备份。
vd_sys_room_need() { # 和下面空间预检一样的估算（MB）
    vr_gz=${PARTS_ROOTFS_GZ:-}; [ -n "$PARTS" ] || vr_gz=$(( ${size:-150000000} / 2 ))
    echo $(( ${vr_gz:-150000000} * 3 / 1048576 + 200 ))
}
# 旧镜像本身占多少 MB（装新的时会删掉，算作可用）。Android 在跑时 rootfs 下面挂着 proc、sys、data（同一个系统盘）、
# storage（又绑回 data/media，里面还绑着 Kindle 的 documents）：直接 du 会把用户数据和书都算成“删掉旧镜像能腾出来的”，
# 还要走一遍 /proc（模拟器 KT6 5.17.1 chroot 模式：两分钟没走完）。非递归地再绑一次，只看镜像自己的文件。
vd_rootfs_mb() {
    [ -d "$SYS/rootfs" ] || { echo 0; return 0; }
    vm_d=/dev/shm/vd-rootfs-du.$$
    if mkdir -p "$vm_d" 2>/dev/null && mount --bind "$SYS/rootfs" "$vm_d" 2>/dev/null; then
        du -sxm "$vm_d" 2>/dev/null | awk '{print $1}'
        umount "$vm_d" 2>/dev/null || umount -l "$vm_d" 2>/dev/null
    else
        du -sxm "$SYS/rootfs" 2>/dev/null | awk '{print $1}'
    fi
    rmdir "$vm_d" 2>/dev/null
    return 0
}
vd_sys_room_free() {
    vr_f=$(df -mP "$SYS" 2>/dev/null | awk 'NR==2{print $4}')
    vr_o=$(vd_rootfs_mb)
    echo $(( ${vr_f:-0} + ${vr_o:-0} ))
}
vd_sys_grow_online() { # 目标 MB；0 = 文件系统已经扩到目标
    # 老内核不在线扩（和 bootstrap-legacy.sh / storage.sh 的 st_online_ok 一样）：4.1.15 上在线 resize2fs 会让机器卡死，3.0 只有 ext3（GitHub #2）
    case "$(uname -r)" in 3.*|4.1.*) return 1 ;; esac
    vg_l=$(img_loops); [ "$(echo "$vg_l" | grep -c .)" = 1 ] || return 1
    [ "$(awk -v m="$SYS" '$2 == m { print $3 }' /proc/mounts | tail -1)" = ext4 ] || return 1
    vg_r=$(command -v resize2fs 2>/dev/null) || { [ -x "$VD/bin/resize2fs" ] && vg_r=$VD/bin/resize2fs; } || return 1
    losetup --help 2>&1 | grep -q -e '-c' || return 1
    vg_dev=/dev/$vg_l; [ -b "$vg_dev" ] || vg_dev=/dev/loop/${vg_l#loop}
    vg_from_b=$(stat -c %s "$SYSTEM_IMG" 2>/dev/null)
    vg_from=$(printf '%s' "$vg_from_b" | awk '{ printf "%d", $1 / 1048576 }')
    [ -n "$vg_from_b" ] && [ -n "$vg_from" ] && [ "$1" -gt "$vg_from" ] || return 1
    vg_st=/mnt/base-us/veradroid/state/resize.state
    [ -e "$vg_st" ] && return 1                      # 别的调整没做完：不插手
    # 和 storage.sh 同一把锁（看门狗的自动扩容 / 设置里的调整正在做就不插手）
    vg_lk=$W/resize.lock; mkdir -p "$W" 2>/dev/null
    if ! mkdir "$vg_lk" 2>/dev/null; then
        vg_o=$(cat "$vg_lk/pid" 2>/dev/null); [ -n "$vg_o" ] && kill -0 "$vg_o" 2>/dev/null && return 1
    fi
    echo $$ > "$vg_lk/pid"
    vd_sys_grow_locked "$1" "$vg_r" "$vg_dev" "$vg_from" "$vg_st" "$vg_from_b"; vg_rc=$?
    rm -f "$vg_lk/pid"; rmdir "$vg_lk" 2>/dev/null
    return $vg_rc
}
vd_img_mb() { stat -c %s "$SYSTEM_IMG" 2>/dev/null | awk '{ printf "%d", $1 / 1048576 }'; }
# 镜像文件加长到 MB。不是 FAT：truncate 稀疏加长，一步。FAT 没有稀疏文件（ftruncate 加长时内核要一口气写满零，
# 一次几百 MB 会把 512 MB 内存的机器卡死）：每次 dd 8 MB 零（conv=notrunc、seek 到文件尾）、落盘一次（老机型再歇 1 秒），
# 和 storage.sh 的 st_extend 一样（GitHub #3/#4：PW4 上 32 MB 一块 + sync 实测会整机复位，8 MB 一块不会），
# 每块之前看 Kindle 还剩多少（至少留 VD_EXT_KEEP MB）。被打断：文件只是长了一截、文件系统没动，
# resize.state（phase=extend）留着，下次挂载时 storage.sh 的 st_recover 接着加完（可续）。0 = 文件正好是目标大小。
vd_img_extend() { # 目标 MB
    ve_cur=$(vd_img_mb); case "$ve_cur" in ''|*[!0-9]*) return 1 ;; esac
    [ "$1" -gt "$ve_cur" ] || return 0
    case "$(stat -f -c %T /mnt/base-us 2>/dev/null)" in
        vfat|msdos|fat) ;;
        *) truncate -s "${1}M" "$SYSTEM_IMG" 2>/dev/null && [ "$(vd_img_mb)" = "$1" ] && return 0 ;;
    esac
    # 长度不是整 MB：最后不满 1 MB 里可能就是文件系统的块，dd 从整 MB 处写零会盖掉它。先补齐到整 MB（只补零头）
    ve_b=$(stat -c %s "$SYSTEM_IMG" 2>/dev/null); case "$ve_b" in ''|*[!0-9]*) return 1 ;; esac
    ve_r=$(awk -v b="$ve_b" 'BEGIN { r = b % 1048576; printf "%.0f", (r ? 1048576 - r : 0) }')
    if [ "$ve_r" -gt 0 ]; then
        ve_cur=$((ve_cur + 1))
        ve_want=$(awk -v c="$ve_cur" 'BEGIN { printf "%.0f", c * 1048576 }')
        [ $((ve_r / 4096)) -gt 0 ] && { dd if=/dev/zero bs=4096 count=$((ve_r / 4096)) >> "$SYSTEM_IMG" 2>/dev/null || return 1; }
        [ $((ve_r % 4096)) -gt 0 ] && { dd if=/dev/zero bs=1 count=$((ve_r % 4096)) >> "$SYSTEM_IMG" 2>/dev/null || return 1; }
        [ "$(stat -c %s "$SYSTEM_IMG" 2>/dev/null)" = "$ve_want" ] || return 1
    fi
    ve_pri=; command -v nice >/dev/null 2>&1 && nice -n 10 true 2>/dev/null && ve_pri="nice -n 10"
    while [ "$ve_cur" -lt "$1" ]; do
        ve_n=$(($1 - ve_cur)); [ "$ve_n" -le 8 ] || ve_n=8
        ve_k=$(df -mP /mnt/base-us 2>/dev/null | awk 'NR==2{print $4}')
        case "$ve_k" in ''|*[!0-9]*) ;; *)
            [ "$ve_k" -ge $((ve_n + ${VD_EXT_KEEP:-128})) ] || { vlog "space: kindle has only ${ve_k}M free, image extend stops at ${ve_cur}M"; return 1; } ;;
        esac
        $ve_pri dd if=/dev/zero of="$SYSTEM_IMG" bs=1048576 seek="$ve_cur" count="$ve_n" conv=notrunc 2>/dev/null || return 1
        sync; [ -z "${LOWPRI:-}" ] || sleep 1
        ve_nw=$(vd_img_mb); [ "$ve_nw" -gt "$ve_cur" ] || return 1
        ve_cur=$ve_nw
    done
    [ "$(vd_img_mb)" = "$1" ]
}
vd_sys_grow_locked() { # to resize2fs dev from statefile [from_bytes]
    vg_r=$2; vg_dev=$3; vg_from=$4; vg_st=$5
    vg_from_b=${6:-$(awk -v m="$vg_from" 'BEGIN { printf "%.0f", m * 1048576 }')}
    mkdir -p /mnt/base-us/veradroid/state 2>/dev/null
    printf 'op=grow\nfrom=%s\nto=%s\nphase=extend\n' "$vg_from" "$1" > "$vg_st" && sync
    if ! vd_img_extend "$1"; then
        vlog "space: extending the image to $1 MB stopped at $(vd_img_mb) MB: back to $vg_from MB ($vg_from_b bytes)"
        truncate -s "$vg_from_b" "$SYSTEM_IMG" 2>/dev/null; rm -f "$vg_st"; return 1   # 文件系统还没动，按精确字节截回去
    fi
    sync; printf 'op=grow\nfrom=%s\nto=%s\nphase=resize\n' "$vg_from" "$1" > "$vg_st"
    if losetup -c "$vg_dev" 2>/dev/null && "$vg_r" "$vg_dev" >> /mnt/base-us/veradroid/logs/install-detail.log 2>&1; then
        sync; rm -f "$vg_st"; return 0
    fi
    return 1    # 文件加长了、文件系统没扩：标记留着，下次挂载时 st_recover 补上（没有坏处）
}
vd_sys_room_early() {
    [ "$LOOP" = 1 ] && [ -f "$SYSTEM_IMG" ] && grep -q " $SYS " /proc/mounts || return 0
    vr_need=$(vd_sys_room_need); vr_free=$(vd_sys_room_free)
    vlog "space (early): system disk need ${vr_need}M free ${vr_free}M"
    [ "$vr_free" -lt "$vr_need" ] || return 0
    # 扩多少：缺的 + 256 MB 余量，按 64 MB 取整；Kindle 那边要留 256 MB + 下载和备份的地方；FAT 上单个文件最多 4095 MB
    vr_img=$(stat -c %s "$SYSTEM_IMG" 2>/dev/null | awk '{ printf "%d", $1 / 1048576 }')
    vr_to=$(( (vr_img + vr_need - vr_free + 256 + 63) / 64 * 64 ))
    vr_k=$(df -mP /mnt/base-us 2>/dev/null | awk 'NR==2{print $4}')
    if [ -n "$PARTS" ]; then vr_dl=${pp_tot:-0}; else vr_dl=${size:-0}; fi
    vr_dl=$(( vr_dl / 1048576 * 2 + 128 ))
    vr_why=
    case "$(stat -f -c %T /mnt/base-us 2>/dev/null)" in vfat|msdos|fat) [ "$vr_to" -le 4095 ] || vr_why="FAT 上系统盘最大 4 GB" ;; esac
    [ -z "$vr_why" ] && [ $(( vr_to - vr_img + 256 + vr_dl )) -gt "${vr_k:-0}" ] && vr_why="Kindle 剩余空间只有 ${vr_k:-?} MB"
    grep -q '^STORAGE_AUTO=0' "$SYS/settings.conf" 2>/dev/null && [ -z "$vr_why" ] && vr_why="自动扩容已关闭"
    # 3.0 / 4.1 内核不在线扩（vd_sys_grow_online 直接返回）：说清楚原因，别显示“在线扩大，几秒钟”再报“没有成功”（GitHub #2）
    case "$(uname -r)" in 3.*|4.1.*) [ -n "$vr_why" ] || vr_why="老机型不能在 Android 运行时扩大系统盘" ;; esac
    if [ -z "$vr_why" ]; then
        vp_step dl "系统盘空间不够，先扩大到 $vr_to MB" "在线扩大，不用停 Android，几秒钟"
        if vd_sys_grow_online "$vr_to"; then
            vlog "space (early): system disk grown online $vr_img -> $vr_to MB, free now $(vd_sys_room_free)M"
            [ "$(vd_sys_room_free)" -ge "$vr_need" ] && return 0
        else vr_why="在线扩大没有成功"; vlog "space (early): online grow $vr_img -> $vr_to MB failed"; fi
    else
        vlog "space (early): no online grow $vr_img -> $vr_to MB ($vr_why)"
    fi
    DIE_CODE=21 die "系统盘空间不够：这次更新需要约 ${vr_need} MB，系统盘里只有 ${vr_free} MB（${vr_why:-扩大后还是不够}）。还没有下载和备份，什么都没改。可以在 设置 → 存储空间 里把系统盘扩大，或删掉不用的应用后再更新"
}
# END vd_sys_room_early

restore_missing() { # backup.tgz destdir
    [ -f "$1" ] && [ -d "$2" ] || return 0
    mkdir -p "$TMP" 2>/dev/null || true
    rl="$TMP/restore.list"
    : > "$rl" || return 0
    tar -tzf "$1" 2>/dev/null | while IFS= read -r f; do
        case "$f" in */) continue ;; esac
        p=${f#./}
        [ -n "$p" ] || continue
        is_installer_path "$f" && continue
        [ -e "$2/$p" ] || [ -L "$2/$p" ] || printf '%s\n' "$f" >> "$rl"
    done
    [ -s "$rl" ] || return 0
    show "从安装前的备份恢复 $(wc -l < "$rl" | tr -d ' ') 个缺失文件…"
    tar -xzkf "$1" -C "$2" -T "$rl" 2>/dev/null || true
}
# 2026-11-10 数据安全（在 eink-emulator 里复现 / 排除过）
vlog() { echo "[$(date '+%F %T')] $*" >> /mnt/base-us/veradroid/logs/install-detail.log 2>/dev/null || true; }
android_up() { [ -f "$W/pid" ] && kill -0 "$(cat "$W/pid" 2>/dev/null)" 2>/dev/null; }
# 用户在用：Android 在前台，或者正在启动 / 解冻（veradroid.sh 的 starting / thawing 锁，持有者还活着）
android_in_use() {
    for d in starting thawing; do [ -d "$W/$d" ] && kill -0 "$(cat "$W/$d/pid" 2>/dev/null)" 2>/dev/null && return 0; done
    android_up && [ ! -f "$W/frozen" ]
}
# 替换文件之前调：从这里起 veradroid.sh 不再启动（它会等安装完）。
# 自动更新（VD_AUTOUPDATE=1）决定更新时用户在 Kindle 里（Android 冻结或没开），可下载要好几分钟，这期间用户可能又点了“启动”。
# 以前这里直接 stop.sh：用户刚打开的 Android 十秒后被关掉，屏幕上没有任何解释（用户报告：0.96 更新后“启动后 10 秒被停、再点 20 分钟没反应”）。
# 现在等它回到冻结或退出（最多 2 小时，之后放弃这一次，auto-update 过一会儿再来）。用户自己点的安装 / 更新照旧立刻停。
install_wait_note() {
    type vp_progress >/dev/null 2>&1 || return 0
    VP_LASTST=0   # vp_progress 一秒内只写一次状态文件：这一条必须写进去
    vp_progress "${VP_PCT:--1}" "新版本已下好：回到 Kindle 或息屏后自动安装" "${VP_L2:-}"   # 译文由 vp_progress 里查表（这个安装器没有 vd_zh）
}
install_wait_idle() {
    if [ "${VD_AUTOUPDATE:-0}" = 1 ] && android_in_use; then
        vd_phase wait
        vlog "auto update: android is in use, waiting until it is frozen or stopped"
        # #572：下完以后在这里等用户离开 Android（最多 2 小时），以前只写日志，桌面的更新卡片还停在“只下载了 N MB”，
        # 用户以为下载卡住了。写明在等什么（和 show 一样走 vp_progress，状态文件给桌面的更新卡片看）。
        install_wait_note
        n=0
        while :; do
            while android_in_use; do
                n=$((n + 1)); [ $n -gt 240 ] && { vlog "auto update: android still in use after 2 h, deferring"; exit 75; }
                # 桌面的卡片只认一小时内有进展的状态文件：每 10 分钟重写一次，等久了卡片也还在
                [ $((n % 20)) = 0 ] && install_wait_note
                sleep 30
            done
            vd_phase replace
            # 置 replace 之前那一刻用户可能刚又点了“启动”（那时 veradroid.sh 还允许启动）：再看一次，又在前台了就接着等
            sleep 2
            android_in_use && { vd_phase wait; continue; }
            break
        done
        vlog "auto update: android no longer in front, installing"
    fi
    vd_phase replace
}
# 安装器停 Android：stop.sh 把原因写进 veradroid.log（以前只记一个已经退出的父进程，看不出是谁停的）
# 桌面里点的更新（Android 在前台）：停 Android 时不把 Kindle 界面冷启动起来（和“重启 Android”一样用 $W/restarting），
# 解压 / 安装时不和 Kindle 框架抢内存和 CPU；装完安装器自己把 Android 开起来。没开起来就退出（出错 / 被杀）时，
# vd_kindle_back 把 Kindle 界面还回去。Android 冻着或没开（用户在 Kindle 里）照旧。
VD_KEEPFW=; VD_STARTED=
install_stop_android() {
    show "先退出正在运行的 VeraDroid（正在安装更新）…"
    if android_in_use && [ "${VD_NO_START:-0}" != 1 ]; then : > "$W/restarting" 2>/dev/null && VD_KEEPFW=1 && vlog "stop android: keeping the Kindle UI stopped during the install"; fi
    VD_STOP_REASON="installer pid $$ (${VD_AUTOUPDATE:+auto }update ${cur_ver:-?} -> ${LATEST_VER:-${ver:-?}})" sh "$VD/boot/stop.sh" ${1:-} || true
    vd_wifi_awake
}
# VD_SCREEN_INSTALLER=1：屏上现在是安装进度那一页（不是后台自动更新）。宿主存 Kindle 画面时看到它就做记号，
# 第一次回 Kindle 时不把这一页写回屏幕（framework.sh）。
vd_start_android() {
    VD_STARTED=1; _vsa_s=0; [ -n "${VP_ON:-}" ] && [ -z "${UI_AUTO:-}" ] && _vsa_s=1
    VD_SCREEN_INSTALLER=$_vsa_s setsid sh "$VD/boot/veradroid.sh" home </dev/null >/dev/null 2>&1 || true
}
vd_kindle_back() {
    [ -n "$VD_KEEPFW" ] || return 0
    VD_KEEPFW=
    [ -n "$VD_STARTED" ] && return 0
    android_up && return 0
    rm -f "$W/restarting" 2>/dev/null
    for s in "$VD/boot/stop.sh" "${BAK:-/nonexistent}/boot/stop.sh"; do
        [ -f "$s" ] || continue
        vlog "exit without starting android: giving the Kindle UI back ($s)"
        VD_STOP_REASON="installer exit: Kindle UI back" sh "$s" >/dev/null 2>&1 || true
        break
    done
    return 0
}
# rm -rf 之前：$1 下面（self=1 包括 $1 本身）有挂载就返回 0（绝不能穿过 bind 挂载删到 Kindle 的书）
# 2026-11-13：容器自己的挂载命名空间里的挂载（Kindle 的 documents 绑在那里）宿主 /proc/mounts 看不到，也要查（同 boot/lib/common.sh）
mounts_under() { # dir [self]
    awk -v d="${1%/}" -v self="${2:-0}" '($2 == d && self == 1) || index($2, d "/") == 1 { f = 1 } END { exit !f }' /proc/mounts && return 0
    [ "$(cat $W/mode 2>/dev/null)" = chroot ] && return 1
    for mu_p in $(cat $W/pid 2>/dev/null); do
        [ -r /proc/$mu_p/mounts ] || continue
        [ "$(readlink /proc/$mu_p/ns/mnt 2>/dev/null)" = "$(readlink /proc/self/ns/mnt 2>/dev/null)" ] && continue
        awk -v d="${1%/}" -v self="${2:-0}" -v r="$SYS/rootfs" -v sd="$SYS/data" '
            function hit(h) { return (h == d && self == 1) || index(h, d "/") == 1 }
            { m = $2; if (m == "/") m = ""
              if (hit(r m)) f = 1
              if (m == "/data" || index(m, "/data/") == 1) { if (hit(sd substr(m, 6))) f = 1 } }
            END { exit !f }' /proc/$mu_p/mounts && return 0
    done
    return 1
}
guard_rm() { # dir...: 删除系统目录前的防护；下面有挂载就停下，什么都不删
    for g in "$@"; do
        [ -e "$g" ] || continue
        if mounts_under "$g" 1; then
            vlog "refuse rm -rf $g: $(awk -v d="${g%/}" '$2 == d || index($2, d "/") == 1 {print $2}' /proc/mounts | tr '\n' ' ')"
            die "$g 下面还有挂载（上次的 VeraDroid 没有停干净）。为了不误删 Kindle 的书，安装已停止：请重启 Kindle 后再装"
        fi
    done
}
# 书库脚本（安装器）本身不是用户数据：不要从备份里恢复，也不要因为它们“不见了”就留着旧备份
is_installer_path() {
    case "$1" in
        documents/VeraDroid.sh*|documents/VeraDroid-Experimental.sh*|documents/VeraDroid-Offline.sh*|documents/bootstrap.sh*|\
        ./VeraDroid.sh*|./VeraDroid-Experimental.sh*|./VeraDroid-Offline.sh*|./bootstrap.sh*) return 0 ;;
        # 离线包带来的整包和书库给安装器建的 .sdr：装完会被删掉，同样不是用户数据
        documents/veradroid-pw6-*.tar.gz|documents/veradroid-k49-*.tar.gz|\
        documents/VeraDroid.sdr|documents/VeraDroid.sdr/*|documents/VeraDroid-Experimental.sdr|documents/VeraDroid-Experimental.sdr/*|\
        documents/VeraDroid-Offline.sdr|documents/VeraDroid-Offline.sdr/*|documents/bootstrap.sdr|documents/bootstrap.sdr/*) return 0 ;;
        # 用户为了卸载自己拷进 documents 的卸载入口（安装器 / 卸载会拿掉它）：不算用户的书
        documents/VeraDroid-Uninstall.sh*|documents/VeraDroid-Uninstall.sdr|documents/VeraDroid-Uninstall.sdr/*) return 0 ;;
    esac
    return 1
}
# BEGIN vd_write_launch_entry
# 书库启动入口 documents/VeraDroid.sh（#148：文件名只用 ASCII；以前的“VeraDroid 启动.sh”在 KPW6 5.18.6 上点了白屏、脚本根本没跑，
# 另一台 PW6 5.20.2 上文件名显示成“VeraDroid ??.sh”）。书库里显示的标题来自脚本头的 "# Name: VeraDroid 启动"。
# VeraDroid.sh 也是在线安装器的文件名，所以先看那里现在是什么：
#  - 已经是我们的启动入口：内容一样就不动（避免 Kindle sh_integration 的“删条目 + 重建”bug），不一样才换；
#  - 是我们的安装器（标题“VeraDroid 安装…”，多半就是正在跑的这一个）：换成启动入口，书库给安装器建的 .sdr（安装器的封面）一起删；
#  - 别的文件（用户自己的）：不覆盖，旧名字的入口也留着（不然书库里一个入口都没有）。
# 一律写临时文件再 mv（换新 inode），不原地改写：安装器的 sh 还开着这个文件，原地改写会让它接着读到启动入口的后半截。
# 写好以后，旧名字“VeraDroid 启动.sh”的入口是我们的就删掉，书库里只留一个。
# 用法：vd_write_launch_entry <准备好的入口内容> <documents 目录>；成功返回 0。改了文件设 _we_scan=1，删了旧入口设 _we_retired=1
vd_launch_is_ours() {
    [ -f "$1" ] && [ ! -L "$1" ] || return 1
    head -5 "$1" 2>/dev/null | grep -q -e '^# Name: VeraDroid$' -e '^# Name: VeraDroid 启动$' || return 1
    grep -q '/mnt/base-us/veradroid/boot/veradroid.sh' "$1" 2>/dev/null
}
vd_write_launch_entry() {
    _we_src=$1; _we_dst=$2/VeraDroid.sh; _we_old="$2/VeraDroid 启动.sh"; _we_tmp=$2/.VeraDroid.sh.new
    [ -s "$_we_src" ] && [ -d "$2" ] || return 1
    _we_kind=new
    if [ -e "$_we_dst" ] || [ -L "$_we_dst" ]; then
        if vd_launch_is_ours "$_we_dst"; then
            _we_kind=launcher; cmp -s "$_we_src" "$_we_dst" 2>/dev/null && _we_kind=same
        elif [ -f "$_we_dst" ] && [ ! -L "$_we_dst" ] && head -5 "$_we_dst" 2>/dev/null | grep -q '^# Name: VeraDroid 安装'; then
            _we_kind=installer
        else
            vlog "library: $_we_dst is neither our launcher nor our installer: left alone (old entry kept)"
            return 1
        fi
    fi
    if [ $_we_kind != same ]; then
        if ! { cp "$_we_src" "$_we_tmp" 2>/dev/null && chmod 755 "$_we_tmp" 2>/dev/null && mv -f "$_we_tmp" "$_we_dst" 2>/dev/null; }; then
            rm -f "$_we_tmp" 2>/dev/null; vlog "library: could not write $_we_dst"; return 1
        fi
        if [ $_we_kind = installer ]; then
            for _we_s in "$_we_dst.sdr" "$2/VeraDroid.sdr"; do [ -d "$_we_s" ] && [ ! -L "$_we_s" ] && rm -rf "$_we_s" 2>/dev/null; done
            vlog "library: installer $_we_dst replaced by the launch entry"
        fi
        touch "$_we_dst" 2>/dev/null || true
        _we_scan=1
    fi
    if vd_launch_is_ours "$_we_old"; then
        rm -f "$_we_old" 2>/dev/null && { _we_retired=1; vlog "library: removed the old entry with the non-ASCII name $_we_old"; }
        for _we_s in "$_we_old.sdr" "${_we_old%.sh}.sdr"; do [ -d "$_we_s" ] && [ ! -L "$_we_s" ] && rm -rf "$_we_s" 2>/dev/null; done
    fi
    return 0
}
# END vd_write_launch_entry
# 不走完整安装的那几条路（已是最新版、本机更新、补丁包、查不到服务器版本）以前不碰书库入口：旧名字的入口会一直留着，
# 在线安装器 VeraDroid.sh 还会被 remove_installer_later 删掉、一个能用的入口都没有。从程序目录的备用入口准备同样的内容
# （和完整安装那段一样：标题、trap '' PIPE），再交给 vd_write_launch_entry。内容一样时什么都不做。
vd_launch_entry_sync() {
    [ -f "$VD/VeraDroid-Launch.sh" ] || return 0
    _ls_out=/tmp/vd-launch-sync.$$.sh
    sed 's/^# Name: .*/# Name: VeraDroid 启动/' "$VD/VeraDroid-Launch.sh" > "$_ls_out" 2>/dev/null || { rm -f "$_ls_out"; return 0; }
    if ! grep -q "trap '' PIPE" "$_ls_out" 2>/dev/null; then
        awk 'f==0 && !/^#/ {print "trap '\'''\'' PIPE"; f=1} {print}' "$_ls_out" > "$_ls_out.2" 2>/dev/null && mv "$_ls_out.2" "$_ls_out" || true
    fi
    _ls_d=/mnt/us/documents; [ -d "$_ls_d" ] || _ls_d=/mnt/base-us/documents
    _we_scan=; _we_retired=
    vd_write_launch_entry "$_ls_out" "$_ls_d" || true
    rm -f "$_ls_out" "$_ls_out.2" 2>/dev/null
    [ -n "$_we_scan" ] && { sync 2>/dev/null; vd_lipc lipc-set-prop com.lab126.scanner reScanFile /mnt/us/documents/VeraDroid.sh 2>/dev/null; } || true   # set -eu
    [ -n "$_we_retired" ] && vd_lipc lipc-set-prop com.lab126.scanner reScanFile "$_we_old" 2>/dev/null || true
    return 0
}
# 启动入口现在也叫 documents/VeraDroid.sh（#148）：安装器 VeraDroid.sh 装完就被换成了启动入口（vd_write_launch_entry），
# 到时候那个文件里是启动我们 veradroid.sh 的内容，就不删。
# 安装器运行时把自己（书库里的 VeraDroid*.sh）交给我们删：父进程 sh 还在读这个文件，立刻删掉会让它读到半截
# （KT6 模拟器：“line 27: syntax error: unterminated quoted string”）。等它退出后再删。
# 书库给每个被索引的文件建一个附属文件夹（脚本是 <文件名>.sh.sdr，放图标；txt 是 <去掉扩展名>.sdr）；
# 安装器删掉后它就是垃圾，一起删。只认这几个固定名字，只删紧挨着安装器的那两个目录名。
remove_installer_later() {
    vd_launch_entry_sync   # 先把启动入口写好、旧名字的换掉（#148）：在线安装器 VeraDroid.sh 就在这一步变成入口，下面不会再删它
    if [ -n "${VD_INSTALLER:-}" ] && [ -f "$VD_INSTALLER" ]; then
        case "$(basename "$VD_INSTALLER")" in
            VeraDroid.sh|VeraDroid-Experimental.sh|VeraDroid-Offline.sh|VeraDroid-Legacy.sh|VeraDroid-Update.sh)
                ( cd / && setsid sh -c 'sleep 30; grep -q /mnt/base-us/veradroid/boot/veradroid.sh "$1" 2>/dev/null && exit 0; rm -f "$1"; for d in "$1.sdr" "${1%.sh}.sdr"; do [ -d "$d" ] && [ ! -L "$d" ] && rm -rf "$d"; done; sync' sh "$VD_INSTALLER" ) </dev/null >/dev/null 2>&1 & ;;
        esac
    fi
}
# 离线包里的 README.txt：只有内容确实是我们那份说明（很小，第一行以“VeraDroid ”开头并写着“离线”，
# 或者是 2026-11-19 起的“把下面 3 个文件放进 documents（VeraDroid 离线安装包…”）才算。用户自己的 README.txt 不动。
is_offline_readme() { # file
    [ -f "$1" ] && [ ! -L "$1" ] || return 1
    [ "$(wc -c < "$1" 2>/dev/null | tr -d ' ')" -lt 4096 ] 2>/dev/null || return 1
    head -n 1 "$1" 2>/dev/null | grep -q -e '^VeraDroid .*离线' -e '^把下面 3 个文件放进 documents（VeraDroid 离线安装包' || return 1
    return 0
}
# 离线安装成功后：把离线包带来的文件全部清掉（整包、bootstrap.sh、README.txt 和它们的 .sdr）。
# 只在离线包所在的目录里、只按固定名字删；安装器本身由 remove_installer_later 等它退出后再删。
remove_offline_package() {
    [ -n "${VD_OFFLINE_BUNDLE:-}" ] || return 0
    od=$(dirname "$VD_OFFLINE_BUNDLE")
    [ -d "$od" ] || return 0
    case "$(basename "$VD_OFFLINE_BUNDLE")" in
        veradroid-pw6-*.tar.gz|veradroid-k49-*.tar.gz) [ -f "$VD_OFFLINE_BUNDLE" ] && rm -f "$VD_OFFLINE_BUNDLE" "$VD_OFFLINE_BUNDLE.sha256" 2>/dev/null || true ;;
    esac
    if [ -n "${VD_HELPER:-}" ] && [ -f "$VD_HELPER" ] && [ "$(basename "$VD_HELPER")" = bootstrap.sh ]; then
        # 这个文件就是正在执行的脚本：在 fuse.fsp（KT6 / Scribe 5.17+ 加密用户盘）上立刻删掉，sh 读剩下的部分会读到半截
        # （用户诊断包 KT6 5.17.1：“bootstrap.sh: line 1138: syntax error: unterminated quoted string”，装好了却报“安装失败（代码 2）”）。
        # 和 remove_installer_later 一样，等这个进程退出后再删。
        ( cd / && setsid sh -c 'sleep 30; rm -f "$1"; for d in "$1.sdr" "${1%.sh}.sdr"; do [ -d "$d" ] && [ ! -L "$d" ] && rm -rf "$d"; done; sync' sh "$VD_HELPER" ) </dev/null >/dev/null 2>&1 &
    fi
    if is_offline_readme "$od/README.txt"; then
        rm -f "$od/README.txt" 2>/dev/null || true
        if [ -d "$od/README.sdr" ] && [ ! -L "$od/README.sdr" ]; then rm -rf "$od/README.sdr" 2>/dev/null || true; fi
        vlog "offline package: removed README.txt"
    fi
    sync 2>/dev/null || true
}

res=$(cat /sys/class/graphics/fb0/virtual_size 2>/dev/null || true)
model_tree=$(cat /proc/device-tree/compatible 2>/dev/null | tr '\0' ' ')
case "$model_tree" in
    *sangria*) detected=pw6 ;;
    *seabreeze*) detected=cs ;;
    *pw7*) detected=pw7 ;;
    *po8*|*prosecco*|*platpo8*|*kt7*|*kc2026*|*basic6*) detected=kt7 ;;
    *paloma*|*pa6*) detected=ks3 ;;
    *calvados*|*cs8*) detected=ksc ;;
    *malbec*) detected=pw5 ;;
    *rossini*) detected=kt6 ;;
    *cava*) detected=kt5 ;;
    *barolo*) detected=ks ;;
    *pisco*) detected=ks2 ;;
    *) detected= ;;
esac
# KindleTool 序列号前缀（/proc/usid 或 idme 第 4-6 位）：识别 5.15 内核新机型（PW7 / KT7 / KS3 / KSC），
# 也覆盖共享 Bellatrix4 设备树或通用设备树的情况。
_sn3=$(cut -c4-6 /proc/usid 2>/dev/null || true)
[ -n "$_sn3" ] || _sn3=$(idme -g serial 2>/dev/null | cut -c4-6 || true)
case "$_sn3" in
    6HQ|6HR|6HN|6HP|5W6|5W5|56T|56S|56U|56V) detected=kt7 ;;
    5R0|5R1|5R2|5R3|5R4|5R5|65N|65P|65Q) detected=pw7 ;;
    4PG|4PE|4PL|4F8|4FA|454) detected=ks3 ;;
    4VX|4PF|4PH|4F9|4FB|46P) detected=ksc ;;
esac
# PW5/KT5/KT6（eink-emulator 实测）的设备树只有通用的 "mediatek,mt8110 mediatek,mt8512"，没有板名。
# 这时按屏宽猜：1236/1248 -> pw5；1072 -> KT（vfat 用户分区 -> kt5，否则 kt6）。
# 只在没有 VD_MODEL 时使用；kt5/kt6 的安装行为相同（文件系统和内存都在后面按实测处理）。
guessed=
# 老机型按内核代际归类（eink-emulator 实测）：
#   3.0.x：PW2 / PW3 / Oasis 1/2 / Voyage / 入门款 2014、2016——没有命名空间，走 chroot 模式 + 自带 binder 模块（legacy）
#   4.1.x：PW4 / Oasis 3——需要亚马逊内核源码才能编模块，适配中（imx41）
case "$(uname -r)" in
    3.*) [ -z "$detected" ] && guessed=legacy ;;
    4.1.*) [ -z "$detected" ] && guessed=imx41 ;;
esac
if [ -z "$detected" ] && [ -z "$guessed" ]; then
    case "$model_tree" in
        *mt8110*)
            case "${res%%,*}" in
                1236|1248) guessed=pw5 ;;
                # Scribe：模拟器设备树没有板名（pisco/barolo）。帧缓冲行宽（virtual_size）分不清 1 代和 2 代，
                # 先看序列号里的机型代码（/proc/usid 第 4-6 位），再看可见宽度（fb0/modes）。
                1860|1872|2480)
                    case "$(cut -c4-6 /proc/usid 2>/dev/null)" in
                        27J|2BL|263|227|2BM|23L|23M|270) guessed=ks ;;
                        3V0|3V1|3X5|3UV|3X4|3X3|41E|410|3XE) guessed=ks2 ;;
                        *) case "$(sed -n '1s/^[^:]*:\([0-9]*\)x.*/\1/p' /sys/class/graphics/fb0/modes 2>/dev/null)" in
                               1860) guessed=ks ;;
                               1872) guessed=ks2 ;;
                               *) [ "${res%%,*}" = 1872 ] && guessed=ks2 || guessed=ks ;;
                           esac ;;
                    esac ;;
                1072) case "$(stat -f -c %T /mnt/base-us 2>/dev/null)" in
                          vfat|msdos) guessed=kt5 ;;
                          *) guessed=kt6 ;;
                      esac ;;
            esac ;;
    esac
fi
# Colorsoft：模拟器设备树没有 seabreeze。和 PW6 同宽 1272，但帧缓冲是 32 位色（或加载了 cfa 彩色滤镜模块）。
if [ -z "$detected" ] && [ -z "$guessed" ] && [ "${res%%,*}" = 1272 ]; then
    if [ "$(cat /sys/class/graphics/fb0/bits_per_pixel 2>/dev/null)" = 32 ] || grep -q '^cfa ' /proc/modules 2>/dev/null; then guessed=cs; fi
fi
# 兜底放行所有 5.x / 6.x 新内核机型（含 KPW6 区域批次、KPW7 与 2026 青春版 KT7）：1272x1696 归入 pw6，1072/1088 归入 kt7，其余归入 pw7，均走 pw6 家族并接受实际分辨率。
if [ -z "$detected" ] && [ -z "$guessed" ]; then
    case "$(uname -r)" in
        5.*|6.*)
            case "$res" in
                1272,*) guessed=pw6 ;;
                1072,*|1088,*) guessed=kt7 ;;
                *) guessed=pw7 ;;
            esac ;;
    esac
fi
MODEL=${VD_MODEL:-${detected:-$guessed}}
MODEL=$(printf '%s' "$MODEL" | tr 'A-Z' 'a-z')
if [ -n "$detected" ] && [ -n "${VD_MODEL:-}" ] && [ "$MODEL" != "$detected" ]; then
    echo "机型不匹配：设备是 $detected，安装包是 $MODEL。"
    exit 1
fi
[ -n "$MODEL" ] || MODEL=pw6
case "$MODEL" in
    pw6|cs|pw7|kt7|ks3|ksc) _pw6_fam=1 ;;
    *) _pw6_fam=0 ;;
esac
# 自动更新从已有的实验机型安装过来时（auto-update.sh 读 $SYS/model 来设 VD_EXPERIMENTAL）：loop 机型（KT5/KT6/PW5）
# Android 没在跑时系统盘没挂上，读不到 model，更新就被下面拒绝，设备永远卡在旧版本（KT5 0.78 -> 0.79 模拟器复现）。
# 已经装过（程序目录 + 系统盘都在）就说明用户当初选了实验机型：沿用，并把机型也记在系统盘外面。
if [ "$_pw6_fam" != 1 ] && [ "${VD_EXPERIMENTAL:-0}" != "1" ]; then
    prevm=$(cat /mnt/base-us/veradroid/model 2>/dev/null || true)   # set -e：文件不存在不能让脚本退出
    if [ "$prevm" = "$MODEL" ] || { [ -z "$prevm" ] && [ -d /mnt/base-us/veradroid/boot ] && [ -f /mnt/base-us/veradroid-sys.img ]; }; then
        echo "已安装的实验机型 $MODEL：继续更新"
        VD_EXPERIMENTAL=1
    fi
fi
# 还不能装的机型先说清楚：以前 PW4 / 入门款 2019 用正式脚本时被告知“请改用实验机型脚本”，换了脚本才看到“暂时不能安装”，
# 而且这些原因只写进日志，屏幕上只有“安装失败（代码 1）”。现在直接在屏幕上显示原因（show = 日志 + eips）。
case "$MODEL" in
    imx41) show "老机型：请改用官网“老机型安装”脚本，本机未改动"; exit 1 ;;
    legacy) [ "${VD_LEGACY_TEST:-0}" = 1 ] || { show "老机型：请改用官网“老机型安装”脚本，本机未改动"; exit 1; } ;;
esac
if [ "$_pw6_fam" != 1 ] && [ "${VD_EXPERIMENTAL:-0}" != "1" ]; then
    show "这台 Kindle 是 $MODEL（实验机型）：请改用“VeraDroid 安装（在线，实验机型）”（VeraDroid-Experimental.sh）（离线：VeraDroid-Offline-Experimental.zip）"
    echo "EN: This Kindle ($MODEL) needs VeraDroid-Experimental.sh or VeraDroid-Offline-Experimental.zip"   # 书库脚本拿去在屏幕上写英文（eips 没有中文字形）
    exit 1
fi
case "$MODEL" in
    pw6|cs) ok='1272,1696 1272,3392' ;;
    pw7|kt7|ks3|ksc) ok="$res" ;;   # 5.15 内核新机型：接受帧缓冲实际分辨率，走 pw6 家族
    pw5) ok='1236,1648 1236,3296 1248,1648 1248,3296' ;;
    kt5|kt6) ok='1072,1448 1072,2896' ;;
    ks) ok='1860,2480 2480,1860 1860,4960 2480,3720 2480,4960 1872,2480 1872,4960' ;;
    ks2) ok='1872,4960 1872,2480 1860,2480 1860,4960' ;;
    imx41) echo "这台是老机型：请用官网的老机型安装脚本（veradroid.wenjin.jp/install/legacy），不会改动这台 Kindle。"; exit 1 ;;
    legacy) # 3.0 内核老机型（PW2 / PW3 等）：模拟器里还没开机到桌面，先不让普通用户装；测试时带 VD_LEGACY_TEST=1
        [ "${VD_LEGACY_TEST:-0}" = 1 ] || { echo "这台是老机型：请用官网的老机型安装脚本（veradroid.wenjin.jp/install/legacy），不会改动这台 Kindle。"; exit 1; }
        ok="$res" ;;   # 机型多、分辨率各不相同：显示尺寸开机时从帧缓冲读
    *) ok='' ;;
esac
valid=0
for r in $ok; do [ "$res" = "$r" ] && valid=1; done
if [ "$valid" != "1" ]; then
    echo "机型 $MODEL 的分辨率不匹配（检测到 $res）。"
    echo "EN: Screen size $res does not match model $MODEL. Nothing was changed."
    echo "这是实验性适配，未验证前不要安装。"
    exit 1
fi
if [ "$_pw6_fam" != 1 ]; then
    echo "!! 实验机型 $MODEL：尚未实机验证，可能黑屏/触摸失效。继续。"
fi
# Package survey: the Android userspace needs firmware 5.18+.
FW=$(sed -n 's/.*Kindle[[:space:]]*\([0-9][0-9.]*\).*/\1/p' /etc/prettyversion.txt 2>/dev/null | head -1)
if [ -n "$FW" ]; then
    fwn=$(printf '%s\n' "$FW" | awk -F. '{printf "%d%03d%03d", $1, $2, $3}')
    # PW5 停在 5.16.x 的用户（WinterBreak2 / SpiderCat / Nosebleed 越狱，升级就没了）：5.16 的内核和 5.17.1 是同一组
    # （binder / uinput / tun 都编进内核，config 完全相同；没有 PID 命名空间 -> chroot 模式，和 5.17.1 一样），不需要外挂模块。
    # 内核里真没有 binder 的话照样拒绝。
    fwmin=5017000; fwmin_s=5.17
    case "$MODEL" in pw5) fwmin=5016000; fwmin_s="5.16（PW5）" ;; esac
    # 已经装着、并且在这台机器上成功开过机的（state/boot-ok 是开机成功以后写的）：更新不再按固件下限拦——它本来就在这个固件上跑着。
    # 12-26：一台 Scribe（5.16.1.3，装着 2.10.168，之前在线更新成功过两次）连着三次停在“固件太旧”。没装过的照旧拒绝。
    # 版本号两处都写（系统目录和 $VD/version）：系统目录在一部分机型上是镜像的挂载点，安装器跑到这里时镜像多半没挂着，
    # 只看系统目录那一份就认不出“已经装着”（走查 2.0.210 候选指出）。$VD 在 Kindle 的用户存储上，一直看得到。
    _fw_had=0
    if [ -n "${VD:-}" ] && [ -f "$VD/state/boot-ok" ]; then
        { [ -n "${VERSION_FILE:-}" ] && [ -s "$VERSION_FILE" ]; } || [ -s "$VD/version" ] && _fw_had=1
    fi
    if [ "$MODEL" != legacy ] && [ "$fwn" -lt "$fwmin" ] 2>/dev/null && [ "${VD_ALLOW_OLD_FW:-0}" != 1 ]; then
        if [ "$_fw_had" = 1 ]; then
            echo "固件 $FW 低于新装要求的 $fwmin_s，但这台机器已经装着并且开过机：继续更新"
        else
            # 这一步在整屏进度画面出来之前：屏幕上只有 eips 写的英文（没有中文字形）。不给这两句的话，屏幕上是通用的
            # “Device-side error. Restart the Kindle and try again”，叫人重启——重启没有用（走查 12-27，三种语言都一样）。
            # VP_ERR_EN：安装器自己那一屏（只画得下前 46 列）；EN: 那一行：书库入口脚本画在“NOT installed”那一屏上。
            VP_ERR_EN="Firmware too old. Update the Kindle first."
            # 这一行不能有分号（有的机型 eips 的字库里没有 ";"，画到那里就停），也不能长：pw6 上一行画到约 69 个字符就到边
            # （走查 12-27 第六轮：第二屏只剩 “Firmware 5.15.1 is too old”）。
            echo "EN: Firmware $FW is too old. Update the Kindle to ${fwmin_s%%（*} or later."
            die "固件 $FW 太旧；VeraDroid 需要 $fwmin_s 或更新"
        fi
    fi
    if [ "$fwn" -lt 5017000 ] 2>/dev/null && [ "$MODEL" = pw5 ] && ! grep -qw binder /proc/misc 2>/dev/null && [ ! -e /dev/binder ]; then
        die "这台 Kindle 的内核（$(uname -r)）没有 binder，VeraDroid 不能运行；本机未改动"
    fi
fi
if [ "${VD_DRY_RUN:-0}" = "1" ]; then
    fw=$(sed -n 's/.*Kindle[[:space:]]*\([0-9][0-9.]*\).*/\1/p' /etc/prettyversion.txt 2>/dev/null | head -1)
    show "自检通过：model=$MODEL firmware=${fw:-unknown} framebuffer=$res"
    show "未下载、未安装（VD_DRY_RUN=1）"
    exit 0
fi
[ "$(id -u)" = "0" ] || die "需要 root/越狱环境"
# 固件太旧：5.10.1.x 及以前带的是 BusyBox 1.17，shell 连 command 都没有，下面会报成“缺少命令 tar”（KO1 反馈 #825，工具其实都在），
# 就算放过去，建系统盘那步也会失败。5.10.2 起是 1.28.3。这里直接说清楚，什么都不改（和 Mini 安装器同一个判断，只用 1.17 也有的写法）
case "$(busybox 2>&1 | head -n 1)" in
    *"BusyBox v1."[0-9]" "*|*"BusyBox v1."[0-9]"."*|*"BusyBox v1.1"[0-9]"."*|*"BusyBox v1.2"[0-7]"."*)
        eips 1 4 "VeraDroid: Kindle firmware too old." >/dev/null 2>&1 || true
        eips 1 5 "Please update Kindle to 5.10.2 or newer." >/dev/null 2>&1 || true
        eips 1 6 "Nothing was changed." >/dev/null 2>&1 || true
        die "Kindle 固件太旧，需要 5.10.2 或更新的固件，请先更新 Kindle 固件再安装（没有改动你的 Kindle）" ;;
esac
for c in tar id; do
    command -v "$c" >/dev/null 2>&1 || die "缺少命令 $c"
done
# 有的老固件（KT4 5.11.0，#720）没有 curl：离线整包不联网，照装；在线安装才需要它
if ! command -v curl >/dev/null 2>&1; then
    if [ -n "${VD_BUNDLE:-}" ] && [ -f "$VD_BUNDLE" ]; then vlog "no curl on this firmware: installing the offline bundle without any network check"
    else die "缺少命令 curl"; fi
fi
[ -d /mnt/base-us ] && [ -w /mnt/base-us ] || die "/mnt/base-us 不可写；这个越狱方式可能不兼容"
# ---- 老机型（3.0 内核：PW2 / PW3 / Voyage …）安装期间的保护 ----
# PW2 / Voyage 模拟器上两次装到一半整机重启：Kindle 自己的 Java 框架（cvm）和安装器（建 1.5 GB 系统盘、解压）抢 CPU 和闪存，
# 105 秒内没起来就算一次失败，连续 3 次 lab126_gui_monitor 就重启整机（/etc/upstart/monitor_functions 的计数文件）。所以：
#  1. 开机后马上装的话，先等框架起来（最多 3 分钟），别在它最需要 CPU 的时候抢；
#  2. 重活（建盘、校验、解压）用低优先级（nice 10、ionice 尽力而为级最低档），Kindle 的界面和看门狗先跑；
#  3. 安装期间每 5 秒清一次 lab126_gui / framework 的重启计数，框架真起不来时也不会在安装途中重启整机（安装结束就不再管）。
# 大量写盘期间（解压）每 2 秒 sync 一次：小内存的老机型上脏页攒多了一次刷盘会把整机卡住（见下面建系统盘的说明）。
# 安装器被硬杀（SSH 断开、超时）时它跟着退出（[ -d /proc/$$ ]，和 vp_ticker_start 一样；GitHub #10）
SYNCER=
syncer_on() { [ -n "$LOWPRI" ] || return 0; ( while [ -d /proc/$$ ]; do sleep 2; sync; done ) </dev/null >/dev/null 2>&1 & SYNCER=$!; }
syncer_off() { [ -n "$SYNCER" ] && kill "$SYNCER" 2>/dev/null; SYNCER=; return 0; }
LOWPRI=
# 解压 / 写系统时低优先级（所有机型）：Kindle 自己的进程（界面、Wi-Fi、电源）先跑
UNPACK_PRI="nice -n 10"; command -v ionice >/dev/null 2>&1 && UNPACK_PRI="$UNPACK_PRI ionice -c 2 -n 7"
if [ "$MODEL" = legacy ]; then
    LOWPRI="nice -n 10"; command -v ionice >/dev/null 2>&1 && LOWPRI="$LOWPRI ionice -c 2 -n 7"
    if [ "$(vd_lipc lipc-get-prop com.lab126.kaf frameworkStarted 2>/dev/null)" != 1 ] && initctl status framework 2>/dev/null | grep -q 'start/'; then
        show "等待 Kindle 界面启动完成…"
        i=0; while [ $i -lt 60 ] && [ "$(vd_lipc lipc-get-prop com.lab126.kaf frameworkStarted 2>/dev/null)" != 1 ]; do sleep 3; i=$((i + 1)); done
        vlog "legacy: waited $((i * 3))s for the Kindle framework (frameworkStarted=$(vd_lipc lipc-get-prop com.lab126.kaf frameworkStarted 2>/dev/null))"
    fi
    ( while kill -0 $$ 2>/dev/null; do
          for j in lab126_gui framework framework_setup; do rm -f "/var/run/upstart/$j.restarts" "/var/local/upstart/$j.restarts"; done
          sleep 5
      done ) </dev/null >/dev/null 2>&1 &
fi
FS=$(stat -f -c %T /mnt/base-us 2>/dev/null || true)
LOOP=0
case "$FS" in
    ext2/ext3|ext4|xfs|btrfs|f2fs) ;;
    vfat|msdos|exfat) LOOP=1; mount -o remount,exec /mnt/base-us 2>/dev/null || true ;;
    *) die "/mnt/base-us 是 ${FS:-未知}，不能保存 Android 的符号链接" ;;
esac
# KT6 等 4.9 内核机型（eink-emulator 实测）：/mnt/base-us/system 和 documents 用 fscrypt v1 加密，
# 密钥挂在 uid 0 的默认会话 keyring 里。system_server（uid 1000）拿不到密钥，新建文件报
# "Required key not available"，开机循环崩溃。改用 ext4 loop 系统盘，镜像内部不加密。
# 只限 4.x 内核：PW6（5.15）不走这里，已有安装不会被挪动。
if [ "$LOOP" = 0 ]; then
    case "$(uname -r)" in
        4.*) grep -q ' logon .*fscrypt:' /proc/keys 2>/dev/null && LOOP=1 ;;
    esac
fi
[ -d /dev/shm ] || die "缺少 /dev/shm"
ui_start      # 进度画面（方块风格）：从这里起每一步都画在上面

stamp=$(date +%Y%m%d-%H%M%S)
# 上次卸载 / 失败安装留下的残留空间（删了但还被 loop 抓着的镜像、pre-ext4 旧目录、半截的临时文件……）先清掉，再算空间、建系统盘：
# 不然这里会在还被占着的分区上再分一份 2 GB（用户报告：卸载后空间没放出来，重装又占 2 GB）。已有的系统盘镜像照旧接着用，不会再建第二个。
vd_reclaim auto || true
vlog "reclaim: freed ${VDR_FREED_MB:-0} MB of leftovers before allocating (free now $(( $(vdr_free_kb) / 1024 )) MB)"
if [ "${VDR_FREED_MB:-0}" -gt 0 ] 2>/dev/null; then show "已清理上次留下的残留空间 ${VDR_FREED_MB} MB"; fi
if [ "$LOOP" = 1 ]; then
    # 上次建系统盘被打断（断电 / 被杀：在 vfat 上 dd 3 GB 要好几分钟）会留下一个没有文件系统的半截镜像，
    # 以后每次安装都“无法挂载 ext4 系统盘”。没挂着、也没有 ext2/3/4 超级块（偏移 1080 处 53 ef）的镜像里不可能有数据：删掉重建。
    if [ -f "$SYSTEM_IMG" ] && ! grep -q " $SYS " /proc/mounts; then
        mg=$(dd if="$SYSTEM_IMG" bs=1 skip=1080 count=2 2>/dev/null | od -An -tx1 | tr -d ' \n')
        if [ -n "$mg" ] && [ "$mg" != "53ef" ]; then   # od / dd 不可用时 mg 为空：什么都不删
            vlog "system image $SYSTEM_IMG has no ext superblock (magic '$mg', size $(stat -c %s "$SYSTEM_IMG" 2>/dev/null)): interrupted creation, recreating"
            rm -f "$SYSTEM_IMG"
        fi
    fi
    if [ ! -f "$SYSTEM_IMG" ]; then
        # 3.0 内核没有 ext4 驱动，只能用 ext3；这些机型存储也小（PW2 2 GB），系统盘 1.5 GB 够用
        # 起始大小按剩余空间挑（装好以后可以在 设置 → 设备与更新 → 存储空间 里调，快满时还会自动扩大，见 boot/lib/storage.sh）：
        # 默认 2 GB；Kindle 快满时依次退到 1536 / 1280 / 1024 MB。条件：系统盘 + 安装要用的地方（IMGSLACK）+ 留给 Kindle 的 256 MB
        # 都放得下 —— 以前固定 3072 MB，8 GB 的机器上书一多就装不了，装上了也把 Kindle 挤满。
        IMGFS=ext4; IMGSIZES="2048 1536 1280 1024"
        IMGSLACK=300; IMGKEEP=256
        # legacy：建完系统盘还要下载并解开约 140 MB 的安装包（下载前的检查要 ~350 MB）。余量只留 300 MB 时，
        # 3 GB 存储的 PW3 上先花十几分钟建好 1.5 GB 的盘，然后才报“空间不够，无法下载”（模拟器实测）。先把账算够。
        # 这些机型存储小（PW2 2 GB），没有 ext4 驱动只能用 ext3：1536 起，放不下退到 1024 / 768，不另留 256 MB。
        case "$(uname -r)" in 3.*) IMGFS=ext3; IMGSIZES="1536 1024 768"; IMGSLACK=400; IMGKEEP=0 ;; esac
        free_mb=$(df -mP /mnt/base-us 2>/dev/null | awk 'NR==2{print $4}')
        IMGMB=
        for c in $IMGSIZES; do
            IMGMIN=$c
            case "$free_mb" in ''|*[!0-9]*) IMGMB=$c; break ;; esac        # 读不到剩余空间：按默认值试
            [ "$free_mb" -ge $((c + IMGSLACK + IMGKEEP)) ] && { IMGMB=$c; break; }
        done
        [ -n "$IMGMB" ] || die "Kindle 空间不够：至少需要约 $((IMGMIN + IMGSLACK + IMGKEEP)) MB，现在只有 ${free_mb} MB"
        vp_step disk "创建 $IMGFS 系统盘（$IMGMB MB）" "只在第一次安装时做；存储慢的机器要几分钟"
        show "创建 $IMGFS 系统盘（$IMGMB MB）…"
        VD_IMG_FRESH=1      # 到 mkfs 成功为止：中途被打断 / 失败（vd_cleanup）就把这个半截镜像删掉，不然它白占 1.5–2 GB 直到下次安装
        if [ -n "$LOWPRI" ]; then
            # 老机型（vfat 用户分区不支持稀疏文件，整盘全要真写）：一次写完会在 256 / 512 MB 内存里攒满脏页，
            # 整机卡死几十秒（PW2 / Voyage 模拟器在这一步被硬件看门狗复位过好几次；PW4 上 32 MB 一块 + sync 也会被 eMMC 超时拖到复位，
            # GitHub #4）。每 8 MB 落盘一次、歇一下。
            rm -f "$SYSTEM_IMG"; o=0
            while [ $o -lt $IMGMB ]; do
                c8=$((IMGMB - o)); [ $c8 -le 8 ] || c8=8
                $LOWPRI dd if=/dev/zero of="$SYSTEM_IMG" bs=1M count=$c8 seek=$o conv=notrunc 2>/dev/null || die "无法创建系统盘"
                sync; o=$((o + c8)); progress_line $((o * 100 / IMGMB)) "建系统盘"; sleep 1
            done
            [ "$(vd_img_mb)" -ge "$IMGMB" ] 2>/dev/null || die "无法创建系统盘"
        else
            ( truncate -s ${IMGMB}M "$SYSTEM_IMG" 2>/dev/null || dd if=/dev/zero of="$SYSTEM_IMG" bs=1M count=$IMGMB 2>/dev/null ) || die "无法创建系统盘"
        fi
        $LOWPRI mkfs.$IMGFS -F -q -L VeraDroid "$SYSTEM_IMG" || die "mkfs.$IMGFS 失败"
        VD_IMG_FRESH=0
    fi
    if ! grep -q " $SYS " /proc/mounts; then
        if [ -d "$SYS" ] && [ -n "$(ls -A "$SYS" 2>/dev/null)" ]; then
            mv "$SYS" "$SYS.pre-ext4.$stamp" 2>/dev/null || true
        fi
        mkdir -p "$SYS"
        if ! vd_img_unshort; then
            if [ "$VSU_NEED" -gt 0 ]; then VP_ERR_EN="The system disk file is incomplete. Free $VSU_NEED MB more storage, then install again."; die "系统盘文件缺了一截，修复还差 $VSU_NEED MB 空间。请先在 Kindle 上删掉一些文件，再重新安装"; fi
            vlog "system image could not be extended back"
        fi
        loop_mount "$SYSTEM_IMG" "$SYS" || {
            # 审计 r108 #14：旧目录已经改名成 pre-ext4，挂载失败就把它放回原位（下一次安装 / 回收会把 pre-ext4 里的 rootfs 当残留清掉）
            if [ -d "$SYS.pre-ext4.$stamp" ] && [ -z "$(ls -A "$SYS" 2>/dev/null)" ] && ! grep -q " $SYS " /proc/mounts; then
                rmdir "$SYS" 2>/dev/null && mv "$SYS.pre-ext4.$stamp" "$SYS" 2>/dev/null && vlog "ext4 mount failed: the old system folder was put back in place"
            fi
            die "无法挂载 ext4 系统盘"; }
    fi
    # 卸载（或更早的非 loop 安装）留下的书 / 微信读书下载 / token 在 $SYS.pre-ext4.*/data/media：搬进系统盘（不覆盖、原目录保留）
    if [ ! -d "$SYS/data/media/0" ]; then
        pre=
        [ -d /mnt/base-us/veradroid/backup/media-keep/0 ] && pre=/mnt/base-us/veradroid/backup/media-keep   # 卸载时留下的
        [ -n "$pre" ] || pre=$(ls -dt "$SYS".pre-ext4.*/data/media 2>/dev/null | head -1)
        if [ -n "$pre" ]; then
            need=$(du -sk "$pre" 2>/dev/null | awk '{print $1}')
            freei=$(df -kP "$SYS" 2>/dev/null | awk 'NR==2{print $4}')
            if [ $(( ${need:-0} + 102400 )) -lt "${freei:-0}" ]; then
                show "把以前的书和账号搬回系统盘…"
                if mkdir -p "$SYS/data" && cp -a "$pre" "$SYS/data/media"; then
                    vlog "restored data/media from $pre"
                    # 卸载留下的那份：核对数量一致后删掉（已经在系统盘里了）；pre-ext4 的旧目录不动
                    if [ "$pre" = /mnt/base-us/veradroid/backup/media-keep ] && [ "$(find "$pre" | wc -l)" = "$(find "$SYS/data/media" | wc -l)" ]; then
                        rm -rf "$pre" && vlog "removed $pre after verified copy"
                    fi
                else
                    vlog "copy from $pre failed"
                fi
            else
                vlog "not enough space in system image to restore $pre (${need}K)"
            fi
        fi
    fi
fi

# BEGIN vd_parts
# 这一块在 bootstrap.sh 和 bootstrap-legacy.sh 里一字不差（tests/dl-block-test.sh）。
# ---- 增量更新（parts；docs/incremental-updates.md）----
# 元数据里有 "parts"（索引地址）时，只下载和本机不一样的部分，不下整包：
#  - 程序目录按目录分成几个部件（boot / bin / fonts / apks …），本机已有同样内容的文件（按 sha256 认，不信版本号）就从本机拷；
#  - 系统镜像：本机镜像里已有的文件（同样按 sha256 认，包括 slim 挪出去的）直接硬链接，缺的从“差量”部件（相对旧镜像新增 / 变化的文件）
#    或 vol 部件（安装器 / 宿主会改的几个文件）补；都不够才下整个镜像（xz，比 gz 小约 25%）。
#  - 重建出来的程序目录和系统镜像都逐个文件和完整目标（索引里的清单）核对 sha256 / 权限 / 链接，任何一步不对就回到整包（或整个镜像）。
# 整包、老安装器、离线包完全不受影响：新字段只是加在元数据后面。VD_PARTS=0 关掉。
PARTS=; PARTS_VER=; PARTS_ROOTFS=; PARTS_TREE=; PARTS_ROOTFS_GZ=; PARTS_BASE=; PARTS_DL=0; PARTS_FULL=; PD=
vd_parts_url() { echo "$PARTS_BASE/$1?v=$(printf '%s' "$2" | cut -c1-8)"; }
# vd_parts_get 文件 sha 字节 说明：下载一个部件到 $PD 并校验（坏了重下一次）
vd_parts_get() {
    pg_f=$PD/$1; pg_n=0
    while [ $pg_n -lt 2 ]; do
        pg_n=$((pg_n + 1))
        [ -f "$pg_f" ] && verify_sha "$pg_f" "$2" && return 0
        [ -f "$pg_f" ] && [ "$(fsize "$pg_f")" -ge "$3" ] 2>/dev/null && rm -f "$pg_f"   # 下全了却不对：从头来
        if [ "$pg_n" -gt 1 ]; then vp_step dl "校验未通过，改从主站重下：$4" "$NET_SUM"; else vp_step dl "$4" "$NET_SUM"; fi
        vd_download "$(vd_parts_url "$1" "$2")" "$pg_f" "$3" || { vlog "parts: $1: download failed (curl $DL_RC)"; return 1; }
        PARTS_DL=$((PARTS_DL + $3))
        verify_sha "$pg_f" "$2" && return 0
        vlog "parts: $1: sha256 mismatch (dlfail: mirror=$(vd_host "$(cat "$TMP/dl.src" 2>/dev/null)"))"; rm -rf "$pg_f" "$pg_f.seg"
        VD_MIRRORS=; rm -f "$TMP/dl.pick"   # 重下只用主站
    done
    return 1
}
# 目录下所有普通文件（不跨挂载点）："sha256 路径"（跳过含单引号的路径，与组装阶段保持一致）
vd_parts_hash() {
    for ph_d in "$@"; do [ -d "$ph_d" ] && $UNPACK_PRI find "$ph_d" -xdev -type f -exec sha256sum {} + 2>/dev/null; done | awk 'index(substr($0, 67), "\047") == 0 { print substr($0, 1, 64) " " substr($0, 67) }'
    return 0
}
# 树的清单（在树里运行，路径 ./…）："hexmode perm uid gid dev ino size mtime 路径"
vd_parts_stat() { ( cd "$1" && $UNPACK_PRI find . -xdev ! -path . ! -path './data/*' -exec stat -c '%f %a %u %g %d %i %s %Y %n' {} + ) 2>/dev/null; }
vd_parts_links() { ( cd "$1" && find . -xdev ! -path './data/*' -type l -exec stat -c '%N' {} + ) 2>/dev/null; }
# 树 $1 的规范清单（和 mkparts.py 的 rootfs.sums 同一格式，已排序）写到 $2。文件的 sha256：按 dev/ino/size/mtime 在 $PD/hashdb 里找，
# 找不到的现算并记进 hashdb（同一个 inode 只算一次：硬链接出来的新树不用再算）
vd_parts_canon() {
    vd_parts_stat "$1" > "$PD/c.stat"; vd_parts_links "$1" > "$PD/c.links"
    touch "$PD/hashdb"
    awk 'FILENAME == ARGV[1] { h[$1 " " $2 " " $3 " " $4] = 1; next }
         { t = substr($1, 1, length($1) - 3); if (t != "8") next
           if (!(($5 " " $6 " " $7 " " $8) in h)) { p = $0; for (i = 1; i <= 8; i++) sub(/^[^ ]* /, "", p); print p } }' "$PD/hashdb" "$PD/c.stat" > "$PD/c.todo"
    if [ -s "$PD/c.todo" ]; then
        ( cd "$1" && tr '\n' '\0' < "$PD/c.todo" | $UNPACK_PRI xargs -0 sha256sum ) > "$PD/c.sha" 2>/dev/null || true
        awk 'FILENAME == ARGV[1] { s[substr($0, 67)] = substr($0, 1, 64); next }
             { p = $0; for (i = 1; i <= 8; i++) sub(/^[^ ]* /, "", p); if ((p in s) && substr($1, 1, length($1) - 3) == "8") print $5, $6, $7, $8, s[p] }' "$PD/c.sha" "$PD/c.stat" >> "$PD/hashdb"
    fi
    awk 'FILENAME == ARGV[1] { h[$1 " " $2 " " $3 " " $4] = $5; next }
         FILENAME == ARGV[2] { if (match($0, /^'"'"'[^'"'"']*'"'"' -> '"'"'/)) { p = substr($0, 2, RLENGTH - 7); x = substr($0, RLENGTH + 1); sub(/'"'"'$/, "", x); l[p] = x }; next }
         { p = $0; for (i = 1; i <= 8; i++) sub(/^[^ ]* /, "", p); t = substr($1, 1, length($1) - 3)
           if (t == "4") print "d", $2, $3, $4, p
           else if (t == "a") print "l", ((p in l) ? l[p] : "?"), p
           else if (t == "8") print "f", ((($5 " " $6 " " $7 " " $8) in h) ? h[$5 " " $6 " " $7 " " $8] : "?"), $2, $3, $4, p
           else print "x", t, p }' "$PD/hashdb" "$PD/c.links" "$PD/c.stat" | LC_ALL=C sort > "$2"
}
# BEGIN vd_parts_under
# chroot 模式（4.9 内核的 KT6 / PW5 5.17 等，宿主和 Android 同一个挂载命名空间）Android 在跑时，宿主把几个文件直接绑在
# $SYS/rootfs 上面（dex2oat / cmd 的包装、闹钟修复的 libandroid_servers.so）：上面这一段哈希到的是绑上去的那份，
# 镜像里的原版“本机没有”，又不在 vol 部件里 -> 每次更新都下整个系统镜像（约 97 MB；用户诊断 KT6 5.17.1：
# 1.04 -> 1.07、1.07 -> 1.10 都是 image: full，慢网下光这一项 20 分钟）。这里把被盖住的原文件也算上：
# 非递归地把 $SYS/rootfs 再绑一次（只看得到镜像本身，看不到上面的挂载），读原文件的 sha256。输出 "sha 路径"（路径是
# 正常的 $SYS/rootfs/...：第二段在 Android 停了、挂载都卸掉以后才从那里拷，那时就是原文件）。
# 临时目录在 tmpfs 上，只 rmdir 不 rm -rf：万一卸不掉，也不会顺着它删到镜像里。
vd_parts_under_list() { # $SYS/rootfs 里被挂载盖住的路径（相对 rootfs；data/ 不管；带转义或单引号的怪名字跳过）
    awk -v r="$SYS/rootfs/" 'index($2, r) == 1 && $2 != r "data" && index($2, r "data/") != 1 && index($2, "\\") == 0 && index($2, "\047") == 0 { print substr($2, length(r) + 1) }' "${VD_PROC_MOUNTS:-/proc/mounts}" 2>/dev/null
}
vd_parts_under() {
    [ -d "$SYS/rootfs" ] || return 0
    pu_l=$(vd_parts_under_list)
    [ -n "$pu_l" ] || return 0
    pu_d=/dev/shm/vd-parts-under.$$; mkdir -p "$pu_d" 2>/dev/null || return 0
    if mount --bind "$SYS/rootfs" "$pu_d" 2>/dev/null; then
        pu_n=0
        for pu_p in $pu_l; do
            [ -f "$pu_d/$pu_p" ] && [ ! -L "$pu_d/$pu_p" ] || continue
            pu_s=$(sha256sum "$pu_d/$pu_p" 2>/dev/null | cut -c1-64)
            [ -n "$pu_s" ] && { echo "$pu_s $SYS/rootfs/$pu_p"; pu_n=$((pu_n + 1)); }
        done
        umount "$pu_d" 2>/dev/null || umount -l "$pu_d" 2>/dev/null
        vlog "parts: $pu_n image files hidden under host bind mounts hashed from the image itself"
    fi
    rmdir "$pu_d" 2>/dev/null
    return 0
}
# END vd_parts_under
# ---- 第一段（下载阶段，Android 可能还在跑：只读本机文件）----
vd_parts_prepare() { # 元数据 json；成功：$TMP/veradroid-pw6 就绪（没有 rootfs.tar.gz），PARTS_ROOTFS=tree|full
    [ "${VD_PARTS:-1}" != 0 ] || return 1
    pp_u=$(printf '%s' "$1" | sed -n 's/.*"parts": *"\([^"]*\)".*/\1/p')
    pp_s=$(printf '%s' "$1" | sed -n 's/.*"parts_sha256": *"\([^"]*\)".*/\1/p')
    pp_z=$(printf '%s' "$1" | sed -n 's/.*"parts_size": *\([0-9]*\).*/\1/p')
    pp_v=$(printf '%s' "$1" | sed -n 's/.*"version": *"\([^"]*\)".*/\1/p')
    [ -n "$pp_u" ] && [ -n "$pp_s" ] || return 1
    for c in sha256sum xzcat stat find xargs; do command -v $c >/dev/null 2>&1 || { vlog "parts: no $c, whole bundle"; return 1; }; done
    PD=$TMP/parts; rm -rf "$PD" "$TMP/veradroid-pw6"; mkdir -p "$PD/idx" || return 1
    PARTS_BASE=${pp_u%%\?*}; PARTS_BASE=${PARTS_BASE%/*}
    vp_step dl "增量更新：读取更新清单" "$NET_SUM"
    # 索引也和部件一样：sha256 不对（镜像上是旧的 / 坏的）就只从主站再下一次
    pp_i=0
    until vd_download "$pp_u" "$PD/index.tar.gz" "${pp_z:-0}" && verify_sha "$PD/index.tar.gz" "$pp_s"; do
        rm -rf "$PD/index.tar.gz" "$PD/index.tar.gz.seg"; pp_i=$((pp_i + 1))
        [ $pp_i -lt 2 ] && [ -n "$VD_MIRRORS" ] || { vlog "parts: index unavailable"; return 1; }
        vlog "parts: index download failed or sha256 mismatch: again from the main site only"
        VD_MIRRORS=; rm -f "$TMP/dl.pick"
        vp_step dl "增量更新：清单校验未通过，改从主站重下" "$NET_SUM"
    done
    tar -xzf "$PD/index.tar.gz" -C "$PD/idx" 2>/dev/null || { vlog "parts: index unreadable"; return 1; }
    I=$PD/idx/index
    [ "$(head -n 1 "$I")" = "VDPARTS 1" ] && [ -s "$PD/idx/rootfs.sums" ] || { vlog "parts: unknown index format"; return 1; }
    PARTS_VER=$(awk '$1 == "version" { print $2 }' "$I")
    [ -n "$PARTS_VER" ] && [ "$PARTS_VER" = "$pp_v" ] || { vlog "parts: index version '$PARTS_VER' != '$pp_v'"; return 1; }
    # 旧的半成品（上次被打断）
    if [ -e "$SYS/rootfs.vdnew" ]; then mounts_under "$SYS/rootfs.vdnew" 1 && return 1; rm -rf "$SYS/rootfs.vdnew"; fi
    vp_step verify "增量更新：核对本机已有的文件" "只下载有变化的部分；系统镜像较大，要一两分钟"
    pp_t0=$(vp_now)
    # 程序目录的来源：已装的程序目录、系统里的 VeraHome / VeraIME / libandroid_runtime、KUAL 扩展、上次装时留的原版文件
    { vd_parts_hash "$VD/boot" "$VD/bin" "$VD/fonts" "$VD/kmod" "$VD/models" "$VD/screensaver" "$VD/apps" "$SYS/vd-pristine" /mnt/us/extensions/VeraDroid
      for f in "$SYS/rootfs/system/priv-app/VeraHome/VeraHome.apk" "$SYS/rootfs/system/app/VeraIME/VeraIME.apk" "$SYS/rootfs/system/lib/libandroid_runtime.so"; do
          [ -f "$f" ] && sha256sum "$f" 2>/dev/null | awk '{ print substr($0, 1, 64) " " substr($0, 67) }'; done; } > "$PD/src.host"
    # 系统镜像的来源：已装的镜像（不跨挂载点，跳过 data/）和 slim 挪出去的系统应用；记 dev/ino/size/mtime，第二段不用再算
    : > "$PD/hashdb"; : > "$PD/src.rootfs"
    for pp_d in "$SYS/rootfs" "$SYS/slim-removed"; do
        [ -d "$pp_d" ] || continue
        vd_parts_canon "$pp_d" "$PD/c.out"
        awk -v d="$pp_d" 'FILENAME == ARGV[1] { if ($1 == "f" && $2 != "?") { p = $0; for (i = 1; i <= 5; i++) sub(/^[^ ]* /, "", p); if (index(p, "\047") == 0) print $2, d "/" substr(p, 3) }; next }' "$PD/c.out" >> "$PD/src.rootfs"
    done
    vd_parts_under >> "$PD/src.rootfs"
    vlog "parts: hashed local files in $(( $(vp_now) - pp_t0 ))s ($(wc -l < "$PD/src.host" | tr -d ' ') program files, $(wc -l < "$PD/src.rootfs" | tr -d ' ') image files)"
    # 程序目录：每个部件，所有文件本机都有 -> 从本机拷；否则下载
    pp_need=$(awk 'FILENAME == ARGV[1] { h[$1] = 1; next } $1 == "file" && !($2 in h) { n[$4] = 1 } END { for (p in n) print p }' "$PD/src.host" "$I" | LC_ALL=C sort | tr '\n' ' ')
    # 系统镜像：缺的内容（sha256）
    awk 'FILENAME == ARGV[1] { h[$1] = 1; next } $1 == "f" && !($2 in h) { print $2 }' "$PD/src.rootfs" "$PD/idx/rootfs.sums" | LC_ALL=C sort -u > "$PD/missing"
    awk 'FILENAME == ARGV[1] { h[$1] = 1; next } ($1 in h) { print }' "$PD/src.host" "$PD/missing" > "$PD/missing.h"   # vd-pristine 里有的
    awk 'FILENAME == ARGV[1] { h[$1] = 1; next } !($1 in h) { print }' "$PD/missing.h" "$PD/missing" > "$PD/missing.r"
    # 选最省的组合：不用下 / vol / 差量(+vol) / 整个镜像
    pp_best=; pp_bz=; pp_full=$(awk '$1 == "rpart" && $2 == "full" { print $3, $4, $5, $6; exit }' "$I")
    [ -n "$pp_full" ] || return 1
    set -- $pp_full; pp_bz=$2; pp_best="full"
    pp_vol=$(awk '$1 == "rpart" && $2 == "vol" { print $3, $4, $5, $6, $7; exit }' "$I")
    covers() { awk 'FILENAME != ARGV[ARGC - 1] { h[$1] = 1; next } !($1 in h) { bad = 1; exit } END { exit bad }' "$@"; }
    if [ ! -s "$PD/missing.r" ]; then pp_best=none; pp_bz=0
    else
        vz=; [ -n "$pp_vol" ] && { set -- $pp_vol; vz=$2; }
        if [ -n "$vz" ] && covers "$PD/idx/$5" "$PD/missing.r" && [ "$vz" -lt "$pp_bz" ]; then pp_best=vol; pp_bz=$vz; fi
        while read -r k kind dsh sz fn us lst from; do
            [ "$k" = rpart ] && [ "$kind" = delta ] || continue
            if covers "$PD/idx/$lst" "$PD/missing.r"; then t=$sz
            elif [ -n "$vz" ] && covers "$PD/idx/$lst" "$PD/idx/$(echo $pp_vol | cut -d' ' -f5)" "$PD/missing.r"; then t=$((sz + vz))
            else continue; fi
            [ "$t" -lt "$pp_bz" ] && { pp_best="delta $dsh"; pp_bz=$t; }
        done < "$I"
    fi
    pp_hz=$(awk -v n=" $pp_need" '$1 == "part" && index(n, " " $2 " ") { s += $4 } END { print s + 0 }' "$I")
    pp_tot=$((pp_hz + pp_bz))
    vlog "parts: $cur_ver -> $PARTS_VER: program parts to download: ${pp_need:-none} ($pp_hz bytes); image: $pp_best ($pp_bz bytes, $(wc -l < "$PD/missing" | tr -d ' ') files missing locally)"
    [ "$pp_tot" -lt "${size:-999999999999}" ] 2>/dev/null || { vlog "parts: not smaller than the whole bundle"; return 1; }
    # 空间：下载的部件 + 解开后的程序目录（约 30 MB）+ 余量
    pp_mb=$(( pp_tot / 1048576 * 2 + 128 ))
    pp_free=$(df -mP /mnt/base-us 2>/dev/null | awk 'NR==2{print $4}')
    # 必做的备份也要放得下（只有老机型安装器有 vd_bk_room；BK_ROOM 已含要留的 100 MB，代替上面 128 里的余量）。这里都不够，整包更不够：直接停下，说准还差多少
    BK_ROOM=0; if type vd_bk_room >/dev/null 2>&1; then vd_bk_room; fi
    if [ "$BK_ROOM" -gt 0 ]; then
        pp_mb=$(( pp_tot / 1048576 * 2 + 30 + BK_ROOM ))
        case "$pp_free" in ''|*[!0-9]*) ;; *) if [ "$pp_free" -lt "$pp_mb" ]; then
            VP_ERR_EN="Free $((pp_mb - pp_free)) MB more storage, then install again."
            DIE_CODE=21 die "空间不够：安装需要约 ${pp_mb} MB，现在只有 ${pp_free} MB，还差 $((pp_mb - pp_free)) MB。还没有下载，请清理一些书或文件后重试"
        fi ;; esac
    fi
    [ "${pp_free:-0}" -ge "$pp_mb" ] 2>/dev/null || { vlog "parts: need ${pp_mb} MB, free ${pp_free:-?} MB"; return 1; }
    # 要下载的部件（先下 bin：里面的 FBInk 能马上换成整屏方块画面）："文件 sha 字节 说明"
    : > "$PD/dl.list"
    pp_order=$(echo " $pp_need " | sed 's/ bin / /'); case " $pp_need " in *" bin "*) pp_order="bin $pp_order" ;; esac
    for p in $pp_order; do
        awk -v p="$p" '$1 == "part" && $2 == p { print $5, $3, $4, p; exit }' "$I" >> "$PD/dl.list"
    done
    pp_rl=; PARTS_ROOTFS=tree; PARTS_FULL=$pp_full
    case "$pp_best" in
        full) set -- $pp_full; echo "$3 $1 $2 系统镜像" >> "$PD/dl.list"; PARTS_ROOTFS=full; PARTS_ROOTFS_GZ=$(( $4 / 2 )) ;;
        none) PARTS_ROOTFS_GZ=1048576 ;;
        *)  PARTS_ROOTFS_GZ=0
            if [ "$pp_best" != vol ]; then
                set -- $(awk -v s="${pp_best#delta }" '$1 == "rpart" && $3 == s { print $3, $4, $5, $6, $7; exit }' "$I")
                echo "$3 $1 $2 系统镜像的变化" >> "$PD/dl.list"; pp_rl=$3; PARTS_ROOTFS_GZ=$4
                covers "$PD/idx/$5" "$PD/missing.r" && pp_vol=
            fi
            if [ -n "$pp_vol" ]; then
                set -- $pp_vol; echo "$3 $1 $2 系统文件" >> "$PD/dl.list"; pp_rl="$pp_rl $3"; PARTS_ROOTFS_GZ=$((PARTS_ROOTFS_GZ + $4))
            fi ;;
    esac
    # 系统盘（镜像机型）够不够装：在下载任何部件之前查，不够先在线扩大，扩不了就停在这里（vd_sys_room_early）
    PARTS=1; vd_sys_room_early; PARTS=
    pp_cnt=$(wc -l < "$PD/dl.list" | tr -d ' '); pp_n=0
    while read -r f s z l; do
        pp_n=$((pp_n + 1))
        vd_parts_get "$f" "$s" "$z" "增量更新 $pp_n/$pp_cnt：$l（$(vp_mb "$z") MB）" < /dev/null || return 1
    done < "$PD/dl.list"
    # 程序目录：下载的部件解开，其余文件从本机拷，然后整个目录和清单核对
    vp_step unpack "增量更新：组装新版本" "只用核对过的文件"
    mkdir -p "$TMP/veradroid-pw6" || return 1
    for p in $pp_need; do
        f=$(awk -v p="$p" '$1 == "part" && $2 == p { print $5; exit }' "$I")
        xzcat "$PD/$f" | tar -xf - -C "$TMP" || { vlog "parts: unpack $p failed"; return 1; }
    done
    awk -v n=" $pp_need " -v t="$TMP/veradroid-pw6" -v q="'" '
        FILENAME == ARGV[1] { if (!($1 in s) && index(substr($0, 66), q) == 0) s[$1] = substr($0, 66); next }
        $1 == "file" && !index(n, " " $4 " ") { d = $5; sub(/\/[^\/]*$/, "", d)
            if (d != $5) print "mkdir -p " q t "/" d q
            print "cp " q s[$2] q " " q t "/" $5 q " && chmod " $3 " " q t "/" $5 q }' "$PD/src.host" "$I" > "$PD/copy.sh"
    sh -e "$PD/copy.sh" || { vlog "parts: copying local files failed"; return 1; }
    vp_upgrade "$TMP/veradroid-pw6/bin/fbink"
    ( cd "$TMP/veradroid-pw6" && find . -type f -exec sha256sum {} + ) 2>/dev/null | awk '{ print substr($0, 1, 64), substr($0, 69) }' | LC_ALL=C sort -k2 > "$PD/got.files"
    ( cd "$TMP/veradroid-pw6" && find . -type f -exec stat -c '%a %n' {} + ) 2>/dev/null | awk '{ print $1, substr($0, length($1) + 4) }' | LC_ALL=C sort -k2 > "$PD/got.perm"
    awk '$1 == "file" { print $2, $5 }' "$I" | LC_ALL=C sort -k2 > "$PD/want.files"
    awk '$1 == "file" { print $3, $5 }' "$I" | LC_ALL=C sort -k2 > "$PD/want.perm"
    # 权限只在这个目录真能存权限时才核对：KT5 / KT6 / Scribe 等的用户盘（fuse fsp）上每个文件读回来都是 777，
    # 整包安装也一样（装好的程序目录同在这块盘上），以前这里每次都失败、增量更新全部退回整包（r093 闸门 KT5 / PW5 实测）
    pp_pm=1; : > "$PD/.permtest" && chmod 640 "$PD/.permtest" 2>/dev/null && [ "$(stat -c %a "$PD/.permtest" 2>/dev/null)" = 640 ] || pp_pm=
    rm -f "$PD/.permtest"
    [ -n "$pp_pm" ] || vlog "parts: this file system keeps no permission bits (read back $(stat -c %a "$TMP/veradroid-pw6/version" 2>/dev/null)): checking contents only"
    # FAT32 / fuse fsp（KPW4 / KO2 / KO3 / KPW5 / KT5 / KT6 / Scribe 等）不区分文件名大小写：若包内存在仅大小写不同的文件，按小写去重比对
    pp_ci=; : > "$PD/.CiTest" 2>/dev/null && [ -f "$PD/.citest" ] && pp_ci=1
    rm -f "$PD/.CiTest" "$PD/.citest"
    if [ -n "$pp_ci" ]; then
        awk '{ k = tolower($2); p[k] = $1 } END { for (k in p) print p[k], k }' "$PD/got.files" | LC_ALL=C sort -k2 > "$PD/got.files.ci"
        awk '{ k = tolower($2); p[k] = $1 } END { for (k in p) print p[k], k }' "$PD/want.files" | LC_ALL=C sort -k2 > "$PD/want.files.ci"
        mv -f "$PD/got.files.ci" "$PD/got.files"; mv -f "$PD/want.files.ci" "$PD/want.files"
    fi
    if ! cmp -s "$PD/got.files" "$PD/want.files" || { [ -n "$pp_pm" ] && ! cmp -s "$PD/got.perm" "$PD/want.perm"; }; then
        vlog "parts: program files do not match the index: $(diff "$PD/want.files" "$PD/got.files" 2>/dev/null | head -5 | tr '\n' ' ') $(diff "$PD/want.perm" "$PD/got.perm" 2>/dev/null | grep '^[-+][0-9]' | head -20 | tr '\n' ' ')"
        return 1
    fi
    # 系统镜像的差量 / vol 部件解开备用（第二段在 Android 停下后组装）
    mkdir -p "$PD/rsrc" || return 1
    for f in $pp_rl; do xzcat "$PD/$f" | tar -xf - -C "$PD/rsrc" || { vlog "parts: unpack $f failed"; return 1; }; done
    vlog "parts: ready, downloaded $PARTS_DL bytes, image $PARTS_ROOTFS ($pp_best)"
    ver=$PARTS_VER
    return 0
}
# ---- 第二段（Android 已停、还没动任何东西）：组装新的系统镜像 $SYS/rootfs.vdnew ----
vd_parts_tree() {
    T=$SYS/rootfs.vdnew
    [ -d "$SYS/rootfs" ] || return 1
    mounts_under "$SYS/rootfs" 1 && { vlog "parts: mounts under $SYS/rootfs"; return 1; }
    if [ -e "$T" ]; then mounts_under "$T" 1 && return 1; rm -rf "$T"; fi
    # 新镜像先整棵硬链接旧镜像（不占空间），再按目标清单修：多的删掉，不对的换掉，缺的从本机其他地方 / 下载的部件补
    $UNPACK_PRI cp -al "$SYS/rootfs" "$T" || { vlog "parts: cp -al failed"; rm -rf "$T"; return 1; }
    rm -rf "$T/data"; mkdir -p "$T/data"   # data/ 是安装器 / 运行时建的骨架，全包安装时也是新的
    vd_parts_canon "$PD/rsrc" "$PD/r.out" 2>/dev/null
    awk -v d="$PD/rsrc" '$1 == "f" && $2 != "?" { p = $0; for (i = 1; i <= 5; i++) sub(/^[^ ]* /, "", p); print $2, d "/" substr(p, 3) }' "$PD/r.out" > "$PD/src.dl"
    vd_parts_canon "$T" "$PD/t.now"
    # 路径里有空格 / 引号的（运行时建的怪名字）：不处理，走整个镜像
    awk '($1 == "d" && NF != 5) || ($1 == "f" && NF != 6) || ($1 == "l" && NF != 3) || ($1 == "x" && NF != 3) || index($0, "\047") { bad = 1 } END { exit bad }' "$PD/t.now" \
        || { vlog "parts: odd names in the installed image"; return 1; }
    tdev=$(stat -c %d "$T")
    # 来源：sha -> 路径（先用和新镜像同一文件系统的，能硬链接；再用其他的，拷贝）
    { cat "$PD/src.rootfs"; cat "$PD/src.dl"; awk '{ print }' "$PD/src.host"; } > "$PD/src.all"
    awk -v T="$T" -v q="'" -v tdev="$tdev" '
        FILENAME == ARGV[1] { if (index($0, q)) next; s = $1; p = substr($0, 66); if (!(s in src)) src[s] = p; next }
        FILENAME == ARGV[2] { p = $NF; now[p] = $0; next }
        { p = $NF; want[p] = $0; order[++n] = p }
        END {
            for (p in now) if (!(p in want) || substr(now[p], 1, 1) != substr(want[p], 1, 1) || (substr(now[p], 1, 1) != "d" && now[p] != want[p])) {
                print "rm -rf " q T "/" substr(p, 3) q; gone[p] = 1 }
            for (i = 1; i <= n; i++) { p = order[i]; w = want[p]; split(w, a, " "); x = q T "/" substr(p, 3) q
                if ((p in now) && !(p in gone)) {
                    if (a[1] == "d" && now[p] != w) print "chmod " a[2] " " x " && chown " a[3] ":" a[4] " " x
                    continue }
                if (a[1] == "d") print "mkdir -p " x " && chmod " a[2] " " x " && chown " a[3] ":" a[4] " " x
                else if (a[1] == "l") print "ln -s " q a[2] q " " x
                else if (a[1] == "f") { if (!(a[2] in src)) { print "echo missing " p " >&2; exit 1"; continue }
                    # 硬链接共享 inode（和权限）：权限一样才链，否则拷贝；链不上（不同挂载点：PW6 的 $SYS 和下载目录同一个分区也会 EXDEV）就拷贝。
                    # 安装器会原地改写的三个文件一律拷贝，旧镜像（回退用）不跟着变
                    print "vd_put " q src[a[2]] q " " x " " a[3] " " a[4] " " a[5] }
            } }' "$PD/src.all" "$PD/t.now" "$PD/idx/rootfs.sums" > "$PD/fix.body"
    { echo 'set -e'
      echo 'vd_put() { case "$2" in */system/priv-app/VeraHome/VeraHome.apk|*/system/app/VeraIME/VeraIME.apk|*/system/lib/libandroid_runtime.so|*/system/build.prop|*/init.kindle.rc) cp -p "$1" "$2" ;;'
      echo '  *) if [ "$(stat -c "%d %a %u %g" "$1")" = "'"$tdev"' $3 $4 $5" ]; then ln "$1" "$2" 2>/dev/null || cp -p "$1" "$2"; else cp -p "$1" "$2"; fi ;; esac'
      echo '  chmod "$3" "$2"; chown "$4:$5" "$2"; }'
      cat "$PD/fix.body"; } > "$PD/fix.sh"
    vlog "parts: image fix-up: $(grep -c '^rm ' "$PD/fix.body") removed, $(grep -c '^vd_put ' "$PD/fix.body") files added, $(grep -c -e '^mkdir ' -e '^ln -s ' "$PD/fix.body") dirs/links added"
    sh "$PD/fix.sh" 2>>/mnt/base-us/veradroid/logs/install-detail.log || { vlog "parts: image fix-up failed"; return 1; }
    # 和完整目标逐项核对（文件 sha256、权限、属主、链接、目录）
    vd_parts_canon "$T" "$PD/t.final"
    if ! cmp -s "$PD/t.final" "$PD/idx/rootfs.sums"; then
        vlog "parts: rebuilt image differs from the target: $(diff "$PD/idx/rootfs.sums" "$PD/t.final" 2>/dev/null | grep '^[-+][^-+]' | head -6 | tr '\n' ' ')"
        return 1
    fi
    vlog "parts: rebuilt image matches the target ($(wc -l < "$PD/t.final" | tr -d ' ') entries)"
    return 0
}
# 安装器主流程在 Android 停下之后、备份 / 删除任何东西之前调
vd_parts_rootfs() {
    [ "$PARTS_ROOTFS" = tree ] || return 0
    vp_step unpack "增量更新：组装新的系统镜像" "用本机已有的文件；不对就下载整个镜像"
    if vd_parts_tree; then PARTS_TREE=$SYS/rootfs.vdnew; return 0; fi
    if [ -e "$SYS/rootfs.vdnew" ] && ! mounts_under "$SYS/rootfs.vdnew" 1; then rm -rf "$SYS/rootfs.vdnew"; fi
    set -- $PARTS_FULL
    vlog "parts: falling back to the whole image ($2 bytes)"
    vd_parts_get "$3" "$1" "$2" "系统镜像（$(vp_mb "$2") MB）" || DIE_CODE=$(dl_code "$DL_RC") die "系统镜像下载失败（curl $DL_RC）。什么都没有改动"
    PARTS_ROOTFS=full; PARTS_ROOTFS_GZ=$(( $4 / 2 ))
}
# 安装器主流程解开 rootfs 的地方：增量更新时由这里装（返回 0），否则返回 1 走原来的 tar -xzf
vd_parts_rootfs_install() {
    # 组装好的新镜像在备份 / 清理以后不见了（KPW4 12-15：mv: can't rename rootfs.vdnew，代码 31，原因待查）：
    # 记下现场，改下载整个镜像接着装，不在这一步失败（这时旧镜像可能已经删了，失败就开不了机）
    if [ -n "$PARTS_TREE" ] && [ ! -d "$PARTS_TREE" ]; then
        vlog "parts: $PARTS_TREE is gone before install (now: $(ls -d "$SYS"/rootfs* 2>/dev/null | tr '\n' ' '); mounts: $(awk -v d="$SYS" 'index($2, d) == 1 { print $2 }' /proc/mounts 2>/dev/null | tr '\n' ' ')), using the whole image"
        PARTS_TREE=
        set -- $PARTS_FULL
        vd_parts_get "$3" "$1" "$2" "系统镜像（$(vp_mb "$2") MB）" || DIE_CODE=$(dl_code "$DL_RC") die "系统镜像下载失败（curl $DL_RC）"
        PARTS_ROOTFS=full; PARTS_ROOTFS_GZ=$(( $4 / 2 ))
    fi
    if [ -n "$PARTS_TREE" ]; then
        rmdir "$SYS/rootfs" 2>/dev/null || true
        [ ! -e "$SYS/rootfs" ] && mv "$PARTS_TREE" "$SYS/rootfs" || die "安装系统镜像失败（rootfs）"
        # 安装器下面会原地改写这三个文件：先和旧镜像（回退用的 rootfs.bak）分开 inode
        # build.prop / init.kindle.rc：宿主每次开机原地改（memory.sh 的 heap_fix 往后面追加、slim / props）
        for f in system/priv-app/VeraHome/VeraHome.apk system/app/VeraIME/VeraIME.apk system/lib/libandroid_runtime.so system/build.prop init.kindle.rc; do
            [ -f "$SYS/rootfs/$f" ] && cp -p "$SYS/rootfs/$f" "$SYS/rootfs/$f.vdu" && mv -f "$SYS/rootfs/$f.vdu" "$SYS/rootfs/$f"
        done
        return 0
    fi
    [ "$PARTS_ROOTFS" = full ] || return 1
    set -- $PARTS_FULL
    ui_run in "$PD/$3" "$2" "书、应用和账号都保留" ${LOWPRI:-$UNPACK_PRI} sh -c 'xzcat "$1" | tar -xf - -C "$2"' sh "$PD/$3" "$SYS/rootfs" || { syncer_off; die "解压 Android rootfs 失败（空间不足？）"; }
    return 0
}
# 新镜像就位后、安装器改它之前（全包和增量都调）：安装器 / 宿主会改的几个原版文件留一份（$SYS/vd-pristine/<sha256>，约 4 MB），
# 下次增量更新时本机就有原版，不用再下 vol 部件
vd_parts_keep_pristine() {
    if [ -e "$SYS/rootfs.vdnew" ] && ! mounts_under "$SYS/rootfs.vdnew" 1; then rm -rf "$SYS/rootfs.vdnew" || true; fi
    command -v sha256sum >/dev/null 2>&1 || return 0
    rm -rf "$SYS/vd-pristine.new"; mkdir -p "$SYS/vd-pristine.new" || return 0
    for f in "$SYS"/rootfs/system/priv-app/VeraHome/VeraHome.apk "$SYS"/rootfs/system/priv-app/VeraHome/oat/*/* \
             "$SYS"/rootfs/system/app/VeraIME/VeraIME.apk "$SYS"/rootfs/system/app/VeraIME/oat/*/* \
             "$SYS/rootfs/system/lib/libandroid_runtime.so" "$SYS/rootfs/system/bin/netd" "$SYS/rootfs/system/lib/hw/hwcomposer.kindle.so" \
             "$SYS/rootfs/system/lib/libvdshim.so" \
             "$SYS/rootfs/system/build.prop" "$SYS/rootfs/init.kindle.rc"; do
        [ -f "$f" ] || continue
        s=$(sha256sum "$f" 2>/dev/null | cut -c1-64); [ -n "$s" ] || continue
        cp -p "$f" "$SYS/vd-pristine.new/$s" 2>/dev/null || { rm -rf "$SYS/vd-pristine.new"; return 0; }
    done
    rm -rf "$SYS/vd-pristine"; mv "$SYS/vd-pristine.new" "$SYS/vd-pristine" 2>/dev/null || true
    return 0
}
# END vd_parts

# ---- dalvik-cache 只在系统镜像真的变了时才清（以前每次安装都清：重定位的 boot image 换了校验和，所有应用的 odex 作废，
# 只改了宿主脚本的更新之后也要把所有应用重新编译一遍）。指纹 = system/framework、system/app、system/priv-app 下每个文件的
# 大小 + 修改时间（镜像 tar 里的时间，解压 / 增量组装都保留），slim 挪出去而新镜像里有的应用按原路径算回来；VeraHome / VeraIME 不算
# （安装器自己换，下面单独清它们的缓存）。新旧指纹一样 = boot image 和所有系统 APK / jar 都没变，缓存还能用；
# 不一样（或算不出来）照旧整个清掉——旧缓存里可能有另一个 Settings.apk 的 dex（见下面清缓存处的说明）。
# 宿主开机时自己换掉的镜像文件（container.sh 的 anrfix_prepare：services.jar 换成 ANR 补丁版，原文件硬链接留作 services.jar.vdorig）
# 按原文件算：有 X.vdorig 时 X 那一行用 .vdorig 的大小 / 时间，.vdorig 本身不列。否则旧镜像里永远是“补丁版 + .vdorig”、
# 新镜像里是原版，每次更新都判成“系统镜像变了”整个清缓存（#469：2.0.153 起每次更新微信读书都整包重编 164 s、锁屏近 3 分钟）。
# 换掉的文件不进启动镜像（services.jar 不在 BOOTCLASSPATH），它自己在 dalvik-cache 里的编译结果 ART 按 dex 校验和自己认新旧。
vd_image_list() { # rootfs -> "size mtime path" of system/framework, app, priv-app (VeraHome / VeraIME left out)
    ( cd "$1/system" 2>/dev/null && find framework app priv-app -xdev -type f -exec stat -c '%s %Y %n' {} + 2>/dev/null ) \
        | grep -v -e ' app/VeraIME/' -e ' priv-app/VeraHome/' \
        | awk '{ n++; l[n] = $0; p = $0; sub(/^[^ ]* [^ ]* /, "", p); f[n] = p
                 if (p ~ /\.vdorig$/) { b = p; sub(/\.vdorig$/, "", b); o[b] = $1 " " $2 } }
           END { for (i = 1; i <= n; i++) { if (f[i] ~ /\.vdorig$/) continue
                     if (f[i] in o) print o[f[i]] " " f[i]; else print l[i] } }'
}
# 启动镜像本身（framework/<isa>/boot*.art / boot*.oat）的那几行。dalvik-cache 里重定位过的启动镜像（system@framework@boot*）
# 只依赖它们：它们没变，别的系统文件变了也只清其余的缓存、留下启动镜像，应用 odex 里记的镜像校验和 / 偏移都还对，不用重编。
# 留下的那份 ART 开机时还会和系统里的启动镜像比校验和（不一致就自己重新生成），所以留错了也只是多做一次重定位。
vd_image_boot() { grep -E ' framework/[^/]+/boot[^/]*\.(art|oat)$' "$1"; }
VD_OLD_IMG=; VD_KEEP_DALVIK=
vd_dalvik_old() { # 换镜像之前（Android 已停）调
    VD_OLD_IMG=
    # 镜像机型（LOOP=1，PW5 / KT5 / KT6 等）：Android 没在跑时系统盘没挂上，以前这里看不到旧系统就一律清编译缓存，
    # 每次在线更新（哪怕只改了启动脚本）都把所有应用重编一遍，更新后十几分钟很卡（12-08 #99 KPW5 诊断：
    # “dalvik-cache: wipe (no old image listing)”）。挂载点是空的就先把系统盘挂上来看；后面的安装步骤看到已挂载会直接用。
    if [ "${LOOP:-0}" = 1 ] && [ -f "$SYSTEM_IMG" ] && ! grep -q " $SYS " /proc/mounts && [ -z "$(ls -A "$SYS" 2>/dev/null)" ]; then
        mkdir -p "$SYS" && loop_mount "$SYSTEM_IMG" "$SYS" && vlog "dalvik-cache: mounted the system image to list the old system"
    fi
    [ -d "$SYS/rootfs/system/framework" ] || return 0
    mkdir -p "$TMP" && vd_image_list "$SYS/rootfs" > "$TMP/img.old" && [ -s "$TMP/img.old" ] && VD_OLD_IMG=$TMP/img.old
    return 0
}
vd_dalvik_decide() { # 新镜像就位后、安装器改它之前调
    VD_KEEP_DALVIK=
    [ "${VD_FACTORY:-0}" != 1 ] && [ -n "$VD_OLD_IMG" ] && [ -d "$SYS/data/dalvik-cache" ] || { vlog "dalvik-cache: wipe (no old image listing)"; return 0; }
    vd_image_list "$SYS/rootfs" | LC_ALL=C sort > "$TMP/img.new"
    # slim 在旧镜像里挪走、新镜像里有的应用：按挪出去的那份算回旧镜像（开机后 slim 还会再挪走它）
    for a in "$SYS"/slim-removed/app/* "$SYS"/slim-removed/priv-app/*; do
        [ -d "$a" ] || continue; r=${a#$SYS/slim-removed/}
        [ -d "$SYS/rootfs/system/$r" ] && ! grep -q " $r/" "$VD_OLD_IMG" || continue
        ( cd "$SYS/slim-removed" && find "$r" -xdev -type f -exec stat -c '%s %Y %n' {} + 2>/dev/null ) >> "$VD_OLD_IMG" || true
    done
    LC_ALL=C sort "$VD_OLD_IMG" > "$TMP/img.old.s"
    if cmp -s "$TMP/img.old.s" "$TMP/img.new"; then VD_KEEP_DALVIK=1; vlog "dalvik-cache: kept (framework and system apps unchanged, $(wc -l < "$TMP/img.new" | tr -d ' ') files)"
    elif vd_image_boot "$TMP/img.old.s" > "$TMP/img.boot.old" && [ -s "$TMP/img.boot.old" ] && vd_image_boot "$TMP/img.new" > "$TMP/img.boot.new" &&
         cmp -s "$TMP/img.boot.old" "$TMP/img.boot.new"; then
        VD_KEEP_DALVIK=boot
        vlog "dalvik-cache: wipe all but the boot image (system files changed: $(diff "$TMP/img.old.s" "$TMP/img.new" 2>/dev/null | grep -c '^[-+][0-9]') lines differ, e.g. $(diff "$TMP/img.old.s" "$TMP/img.new" 2>/dev/null | grep '^[-+][0-9]' | head -2 | tr '\n' ' '); boot image unchanged ($(wc -l < "$TMP/img.boot.new" | tr -d ' ') files), app odex stay valid)"
    else vlog "dalvik-cache: wipe (boot image changed: $(diff "$TMP/img.old.s" "$TMP/img.new" 2>/dev/null | grep -c '^[-+][0-9]') lines differ, e.g. $(diff "$TMP/img.old.s" "$TMP/img.new" 2>/dev/null | grep '^[-+][0-9]' | grep -E ' framework/[^/]+/boot' | head -2 | tr '\n' ' '))"; fi
    return 0
}
vd_dalvik_clean() { # 清缓存处调：保留时只删 VeraHome / VeraIME 的（安装器可能换了这两个 APK）；boot = 只留启动镜像
    if [ "$VD_KEEP_DALVIK" = boot ]; then
        for f in "$SYS"/data/dalvik-cache/* "$SYS"/data/dalvik-cache/*/*; do
            [ -f "$f" ] || [ -L "$f" ] || continue      # 启动镜像的 .oat 是指向 /system 的符号链接（宿主上看是断的）
            case "${f##*/}" in system@framework@boot*.art|system@framework@boot*.oat) ;; *) rm -f "$f" 2>/dev/null || true ;; esac
        done
    elif [ -n "$VD_KEEP_DALVIK" ]; then
        rm -f "$SYS"/data/dalvik-cache/*/*@VeraHome@* "$SYS"/data/dalvik-cache/*/*@VeraIME@* 2>/dev/null || true
    else
        rm -rf "$SYS/data/dalvik-cache" 2>/dev/null || true
    fi
}

# Existing-install check: do not blindly reinstall a complete, current install.
# Repair if important files are missing; update only when the server has a
# newer bundle.  VD_FACTORY=1 or --force still forces a full install.
apply_patch() {
    [ -n "$LATEST_PATCH_URL" ] && [ -n "$LATEST_PATCH_SHA" ] || return 1
    [ "$LATEST_PATCH_FROM" = "$cur_ver" ] || return 1
    [ "$LATEST_VER" != "$cur_ver" ] || return 1
    show "发现增量补丁 ${cur_ver} -> ${LATEST_VER}（约 ${LATEST_PATCH_SIZE:-?} bytes）"
    vd_phase download
    rm -rf "$TMP/patch" "$TMP/patch.tar.gz"
    mkdir -p "$TMP/patch"
    vp_step dl "增量补丁 ${cur_ver} → ${LATEST_VER}" "$NET_SUM"
    vd_download "$LATEST_PATCH_URL" "$TMP/patch.tar.gz" "${LATEST_PATCH_SIZE:-0}" || return 1
    verify_sha "$TMP/patch.tar.gz" "$LATEST_PATCH_SHA" || return 1
    tar -xzf "$TMP/patch.tar.gz" -C "$TMP/patch" || return 1
    [ -d "$TMP/patch/veradroid-pw6" ] || return 1
    install_wait_idle
    if android_up; then
        install_stop_android >/dev/null 2>&1
        sleep 1
        if [ "$LOOP" = 1 ]; then
            mkdir -p "$SYS"
            grep -q " $SYS " /proc/mounts || loop_mount "$SYSTEM_IMG" "$SYS" || return 1
        fi
    fi
    for d in boot bin apks screensaver fonts kmod; do
        [ -d "$TMP/patch/veradroid-pw6/$d" ] || continue
        mkdir -p "$VD/$d"
        cp -a "$TMP/patch/veradroid-pw6/$d/." "$VD/$d/" 2>/dev/null || true
    done
    if [ -d "$TMP/patch/veradroid-pw6/rootfs" ]; then
        cp -a "$TMP/patch/veradroid-pw6/rootfs/." "$SYS/rootfs/" 2>/dev/null || true
    fi
    for f in VeraDroid-Launch.sh libandroid_runtime.so; do
        [ -f "$TMP/patch/veradroid-pw6/$f" ] || continue
        if [ "$f" = libandroid_runtime.so ]; then
            cp -a "$TMP/patch/veradroid-pw6/$f" "$SYS/rootfs/system/lib/$f" 2>/dev/null || return 1
        else
            cp -a "$TMP/patch/veradroid-pw6/$f" "$VD/$f" 2>/dev/null || true
        fi
    done
    vd_launch_backup
    vd_where_notes
    vd_launch_entry_sync   # 书库入口（#148：ASCII 文件名）在启动 Android（停掉 scanner）之前写好
    echo "$LATEST_VER" > "$VERSION_FILE"
    echo "$LATEST_VER" > "$VD/version"
    vd_phase done
    vp_status "state=done" "result=ok" "ver=$LATEST_VER" "label=已更新到 $LATEST_VER"
    show "增量更新完成：$LATEST_VER"
    [ "${VD_NO_START:-0}" = 1 ] || vd_start_android
    return 0
}

install_complete() {
    for f in \
        "$SYS/rootfs/init" \
        "$SYS/rootfs/system/bin/sh" \
        "$SYS/rootfs/system/framework/framework.jar" \
        "$SYS/rootfs/system/priv-app/VeraHome/VeraHome.apk" \
        "$SYS/rootfs/system/lib/libandroid_runtime.so" \
        "$VD/boot/veradroid.sh" \
        "$VD/boot/stop.sh" \
        "$VD/bin/veradroid-epd" \
        "$VD/bin/veradroid-input" \
        "$VD/VeraDroid-Launch.sh"; do
        [ -e "$f" ] || return 1
    done
    # vdlmk is only shipped in the k49 (4.9 kernel) bundle; the PW6 bundle has none and
    # afterboot.sh treats it as optional. Requiring it on PW6 made every run reinstall.
    case "$(uname -r)" in
        4.*) [ -e "$VD/bin/vdlmk" ] || return 1 ;;
    esac
    return 0
}
vercmp() { # $1 $2 -> -1/0/1
    awk -v a="$1" -v b="$2" 'BEGIN{
        n=split(a,x,"."); m=split(b,y,".");
        k=(n>m?n:m);
        for(i=1;i<=k;i++){ if((x[i]+0)>(y[i]+0)){print 1; exit} if((x[i]+0)<(y[i]+0)){print -1; exit} }
        print 0
    }'
}
# ---- 按硬件类别选系统镜像（docs/per-model-images.md）----
# 类别 = 系统镜像真正不同的地方：binder 协议（内核 5.x = 64 位；4.9 / 4.1 / 3.0 = 32 位）、CPU 有没有硬件除法
# （Cortex-A53 / A7 有，A9 没有：按 A53 / A7 编的镜像在 A9 上 SIGILL）、内存档（MemTotal < 400 MB / < 700 MB / 其余，
# 和宿主 memory.sh / props.sh 的分档一样）。只看内核、/proc/cpuinfo 和 /proc/meminfo，不看机型表：机型表认错了也选不错镜像。
# 不认识的组合输出空：用以前的通用镜像（family：pw6 / k49 / legacy）。这一段和 boot/lib/props.sh 的 vd_device_class 保持一致。
vd_device_class() {
    _pr=${VD_TEST_PROC:-/proc}   # tests/device-class-test.sh points this at saved /proc files
    _mt=$(awk '/^MemTotal:/{print $2}' $_pr/meminfo 2>/dev/null); _mt=${_mt:-0}
    _div=0; grep '^Features' $_pr/cpuinfo 2>/dev/null | grep -qw idiva && _div=1
    case "${VD_TEST_UNAME:-$(uname -r)}" in
        5.*|6.*) [ $_div = 1 ] && [ "$_mt" -ge 700000 ] && echo pw6 ;;
        4.9.*) [ $_div = 1 ] || return 0
               if [ "$_mt" -lt 700000 ]; then echo k49-512; else echo k49-1g; fi ;;
        3.*|4.1.*)
            if [ $_div = 1 ]; then [ "$_mt" -ge 400000 ] && [ "$_mt" -lt 700000 ] && echo a7-512
            elif [ "$_mt" -lt 400000 ]; then echo a9-256
            elif [ "$_mt" -lt 700000 ]; then echo a9-512; fi ;;
    esac
    return 0
}
# VD_CLASS=family：强制用通用镜像（回退用）。其他值必须和检测结果一样，否则不认（装错类别的镜像轻则慢、重则开不了机）。
DEV_CLASS=$(vd_device_class)
case "${VD_CLASS:-}" in
    ""|"$DEV_CLASS") ;;
    family) DEV_CLASS= ;;
    *) show "VD_CLASS=$VD_CLASS 和这台 Kindle 的类别（${DEV_CLASS:-未知}）不一致，不装"; exit 1 ;;
esac
# 更新通道：环境变量 VD_CHANNEL > $VD/channel > settings.conf 的 UPDATE_CHANNEL，仅 beta 时走测试版清单
vd_channel() {
    _vc=${VD_CHANNEL:-}
    [ -n "$_vc" ] || _vc=$(cat "$VD/channel" 2>/dev/null | tr -d '\r\n' || true)
    if [ -z "$_vc" ] && [ -f "$SYS/settings.conf" ]; then
        _vc=$(sed -n 's/^UPDATE_CHANNEL=//p' "$SYS/settings.conf" 2>/dev/null | tail -1 | tr -d '\r\n' || true)
    fi
    case "$_vc" in beta) echo beta ;; *) echo stable ;; esac
}
# 按类别的元数据（static/bootstrap-<类别>.json）；服务器上还没有（404）时用通用的那份
family_meta() {
    if [ "$(vd_channel)" = beta ]; then
        case "$(uname -r)" in
            3.*|4.1.*) echo "$BASE/static/bootstrap-legacy-beta.json?t=$(date +%s)" ;;
            4.*) echo "$BASE/static/bootstrap-k49-beta.json?t=$(date +%s)" ;;
            *) echo "$BASE/static/bootstrap-pw6-beta.json?t=$(date +%s)" ;;
        esac
    else
        case "$(uname -r)" in
            3.*|4.1.*) echo "$BASE/static/bootstrap-legacy.json?t=$(date +%s)" ;;
            4.*) echo "$BASE/static/bootstrap-k49.json?t=$(date +%s)" ;;
            *) echo "$BASE/api/bootstrap" ;;
        esac
    fi
}
fetch_meta() { # curl-options...   （vd_meta：直链先，主站后）
    if [ -n "$DEV_CLASS" ]; then
        if [ "$(vd_channel)" = beta ]; then fm_cu="$BASE/static/bootstrap-$DEV_CLASS-beta.json?t=$(date +%s)"
        else fm_cu="$BASE/static/bootstrap-$DEV_CLASS.json?t=$(date +%s)"; fi
        fm_c=$(vd_meta "$fm_cu" "$@" 2>/dev/null) || fm_c=
        if [ -n "$fm_c" ]; then
            fm_f=$(vd_meta "$(family_meta)" "$@" 2>/dev/null) || fm_f=
            if [ -n "$fm_f" ]; then
                fm_cv=$(printf '%s' "$fm_c" | sed -n 's/.*"version": *"\([^"]*\)".*/\1/p')
                fm_fv=$(printf '%s' "$fm_f" | sed -n 's/.*"version": *"\([^"]*\)".*/\1/p')
                if [ -n "$fm_cv" ] && [ -n "$fm_fv" ] && [ "$(vercmp "$fm_fv" "$fm_cv")" = "1" ]; then
                    vlog "meta: class $DEV_CLASS ($fm_cv) lags family ($fm_fv), using family meta"
                    printf '%s' "$fm_f"; return 0
                fi
            fi
            printf '%s' "$fm_c"; return 0
        fi
    fi
    vd_meta "$(family_meta)" "$@"
}
LATEST_VER=
LATEST_PATCH_URL=
LATEST_PATCH_SHA=
LATEST_PATCH_SIZE=
LATEST_PATCH_FROM=
latest_version() {
    if [ -n "${VD_BUNDLE:-}" ]; then
        LATEST_VER=${VD_VERSION:-}
        printf '%s' "$LATEST_VER"
        return 0
    fi
    j=$(fetch_meta --max-time 12 2>/dev/null) || return 1
    LATEST_VER=$(printf '%s' "$j" | sed -n 's/.*"version": *"\([^"]*\)".*/\1/p')
    LATEST_PATCH_URL=$(printf '%s' "$j" | sed -n 's/.*"patch_url": *"\([^"]*\)".*/\1/p')
    LATEST_PATCH_SHA=$(printf '%s' "$j" | sed -n 's/.*"patch_sha256": *"\([^"]*\)".*/\1/p')
    LATEST_PATCH_SIZE=$(printf '%s' "$j" | sed -n 's/.*"patch_size": *\([0-9]*\).*/\1/p')
    LATEST_PATCH_FROM=$(printf '%s' "$j" | sed -n 's/.*"patch_from": *"\([^"]*\)".*/\1/p')
    printf '%s' "$LATEST_VER"
}
# 上一次安装在“替换文件”阶段被打断（断电、死机、被杀）时，/mnt/base-us/veradroid/state/install.incomplete 还在：
# 程序目录是半新的，rootfs 可能只解压了一半。以前这种状态没人管，点“启动”就是起不来。
# 能回退就回退到安装前的那一版（host.bak / rootfs.bak 还在）；回退不了（loop 机型旧系统已删）就把版本号清掉，让接下来走完整重装。
INCOMPLETE=/mnt/base-us/veradroid/state/install.incomplete
install_recover() {
    [ -f "$INCOMPLETE" ] || return 0
    st=$(cat "$INCOMPLETE" 2>/dev/null); [ -n "$st" ] || { rm -f "$INCOMPLETE"; return 0; }
    if [ -d "$SYS/host.bak.$st" ]; then
        # 程序目录里的 logs / state / backup 不跟着挪；host.bak 若是老安装器整个挪过去的，里面的日志和备份搬回来
        vd_prog_move "$VD" "$SYS/host.failed.$st"
        vd_prog_move "$SYS/host.bak.$st" "$VD"
        vd_data_rescue "$SYS/host.bak.$st"; rm -rf "$SYS/host.bak.$st"
        # 半截安装那段时间里用户放进新程序目录的字体 / 屏保也带回来（host.failed 下次安装会删）
        vd_user_carry "$SYS/host.failed.$st" "$VD" "$VD_USER_DIRS" >/dev/null
        if [ -d "$SYS/rootfs.bak.$st" ]; then
            [ -e "$SYS/rootfs" ] && mv "$SYS/rootfs" "$SYS/rootfs.failed.$st"
            mv "$SYS/rootfs.bak.$st" "$SYS/rootfs"
            # 版本号也回到旧的那一版（$SYS/version 可能已经写成了新版本：以前回退后安装器认为“已是最新”，再也不升级）
            [ -s "$VD/version" ] && cp "$VD/version" "$SYS/version" 2>/dev/null
            echo "[$(date '+%F %T')] interrupted install $st: rolled back to the previous version ($(cat "$VD/version" 2>/dev/null))" >> /mnt/base-us/veradroid/logs/install-detail.log
        else
            rm -f "$VD/version" "$SYS/version"
            echo "[$(date '+%F %T')] interrupted install $st: program dir restored, system image incomplete -> needs reinstall" >> /mnt/base-us/veradroid/logs/install-detail.log
        fi
    else
        rm -f "$VD/version" "$SYS/version" 2>/dev/null
        echo "[$(date '+%F %T')] interrupted install $st: nothing to roll back to -> needs reinstall" >> /mnt/base-us/veradroid/logs/install-detail.log
    fi
    rm -f "$INCOMPLETE"
}
install_recover
[ -n "${VD_BUNDLE:-}" ] || ui_netcheck
cur_ver=
[ -f "$VERSION_FILE" ] && cur_ver=$(cat "$VERSION_FILE" 2>/dev/null || true)
[ -n "$cur_ver" ] || { [ -f "$VD/version" ] && cur_ver=$(cat "$VD/version" 2>/dev/null || true); }
if [ "${VD_FACTORY:-0}" != "1" ]; then
    if install_complete; then
        # Do NOT run latest_version in $(...): command substitution is a
        # subshell, so LATEST_PATCH_* would be lost and apply_patch() would
        # always see an empty patch URL.
        latest_version >/dev/null 2>&1 || true
        latest_ver=$LATEST_VER
        if [ -n "$cur_ver" ] && [ -n "$latest_ver" ]; then
            c=$(vercmp "$cur_ver" "$latest_ver")
            if [ "$c" = "0" ]; then
                vp_status "state=done" "result=latest" "ver=$cur_ver" "label=已是最新版本 $cur_ver"
                show "已安装 VeraDroid $cur_ver，完整性检查通过，无需重装"
                show "直接启动…"
                # 离线包和已装的是同一版：留在 documents 里没用（约 140 MB），和装完一样清掉（只在离线安装时，只删我们的固定文件名）
                remove_offline_package
                remove_installer_later
                [ "${VD_NO_START:-0}" = 1 ] || vd_start_android
                exit 0
            elif [ "$c" -gt 0 ] 2>/dev/null; then
                vp_status "state=done" "result=latest" "ver=$cur_ver" "label=已是最新版本 $cur_ver"
                show "本机 $cur_ver 不低于服务器 $latest_ver，跳过重装"
                remove_installer_later
                [ "${VD_NO_START:-0}" = 1 ] || vd_start_android
                exit 0
            else
                show "检测到 VeraDroid $cur_ver，服务器最新 $latest_ver，开始升级…"
                if apply_patch; then remove_installer_later; exit 0; fi
                # apply_patch 是旧的“补丁包”方式，服务器现在不发（没有 patch_url）：那时什么也不说——后面的增量更新（parts）
                # 才是现在的方式，以前这里总报“增量补丁不可用/失败，回退整包”，紧接着增量更新却成功了，看着像失败
                [ -n "$LATEST_PATCH_URL" ] && show "补丁包没装上，改用下面的方式更新"
            fi
        elif [ -z "$latest_ver" ]; then
            vp_status "state=error" "code=13" "label=暂时查不到服务器上的版本" "line2=现有的 ${cur_ver:-?} 保持不变"
            show "已有完整安装 VeraDroid ${cur_ver:-unknown}，但暂时无法查询服务器；保留现有安装"
            remove_installer_later
            [ "${VD_NO_START:-0}" = 1 ] || vd_start_android
            exit 0
        else
            show "已有安装但版本未知，执行完整重装以确认版本"
        fi
    else
        # 全新安装（没有程序、没有系统、没有版本号；系统盘是刚建的空盘）不是“不完整”
        if [ -e "$VD/boot" ] || [ -e "$SYS/rootfs" ] || [ -n "$cur_ver" ]; then show "检测到已有安装但不完整，开始修复安装…"
        else show "没有装过 VeraDroid，开始全新安装…"; fi
    fi
else
    show "VD_FACTORY=1：强制完整安装"
fi
# Consolidate old install metadata and backups under system/veradroid.
mkdir -p "$SYS/tmp" 2>/dev/null || true
for f in veradroid-device-id veradroid-model veradroid-version veradroid-fullupdate.log veradroid-fullupdate.rc; do   # root-legacy
    if [ -e "/mnt/base-us/$f" ]; then
        mv "/mnt/base-us/$f" "$SYS/${f#veradroid-}" 2>/dev/null || true
    fi
done
for d in /mnt/base-us/veradroid.bak.*; do   # root-legacy
    [ -d "$d" ] || continue
    mv "$d" "$SYS/$(basename "$d")" 2>/dev/null || true
done
# 离线整包从 documents 拷进 $TMP（GitHub #21）。老机型（LOWPRI）不一次 cp 150 MB：512 MB 内存里攒满脏页再一次刷盘，
# 和建系统盘一样会把整机拖到复位；改成 8 MB 一块 dd + sync，拷完核对大小。别的机型照旧 cp。
vd_copy_bundle() { # 源 目标 字节数
    [ -n "$LOWPRI" ] || { cp "$1" "$2"; return; }
    rm -f "$2"; : > "$2" || return 1
    cb_o=0; cb_mb=$(( (${3:-0} + 1048575) / 1048576 ))
    while [ $cb_o -lt $cb_mb ]; do
        $LOWPRI dd if="$1" of="$2" bs=1048576 skip=$cb_o seek=$cb_o count=8 conv=notrunc 2>/dev/null || return 1
        sync; cb_o=$((cb_o + 8))
    done
    [ "$(fsize "$2")" = "${3:-0}" ] || { vlog "offline copy: got $(fsize "$2") of ${3:-0} bytes"; return 1; }
}
# 离线包旁边的 <包名>.sha256（放在 zip 里；sha256sum 格式）：有就和在线下载一样校验，没有就为空
vd_offline_sha() { [ -f "$1.sha256" ] && awk '{ s = tolower($1); if (s ~ /^[0-9a-f]+$/ && length(s) == 64) { print s; exit } }' "$1.sha256" 2>/dev/null; return 0; }
offline=0
vd_phase download
if [ -n "${VD_BUNDLE:-}" ] && [ -f "$VD_BUNDLE" ]; then
    offline=1
    ver=${VD_VERSION:-0.21}
    mkdir -p "$TMP"
    size=$(fsize "$VD_BUNDLE")
    space_check_before_download "${size:-0}"
    vp_step copy "VeraDroid $ver 离线整包"
    show "使用离线整包 VeraDroid $ver…"
    ui_run out "$TMP/bundle.tar.gz" "${size:-0}" "从 documents 里的离线包读出来，不用联网" vd_copy_bundle "$VD_BUNDLE" "$TMP/bundle.tar.gz" "${size:-0}" || die "无法读取离线安装包"
    sha=$(vd_offline_sha "$VD_BUNDLE"); [ -n "$sha" ] && vlog "offline bundle: checking it against $(basename "$VD_BUNDLE").sha256"
else
    show "查询最新 VeraDroid 安装包…"
    # 先要这台 Kindle 类别的包（bootstrap-<类别>.json），没有就要通用包：4.9 内核机型（PW5/KT5/KT6）要用 32 位 binder 的
    # rootfs，不能用 PW6（5.15）的包；3.0 / 4.1 内核用 legacy 包（32 位系统 + binder 模块）。
    vlog "device class: ${DEV_CLASS:-unknown (family image)}"
    json=$(fetch_meta --connect-timeout 20 --max-time 30) || DIE_CODE=13 die "无法连接更新服务器（查询版本失败）"
    url=$(printf '%s' "$json" | sed -n 's/.*"url": *"\([^"]*\)".*/\1/p')
    sha=$(printf '%s' "$json" | sed -n 's/.*"sha256": *"\([^"]*\)".*/\1/p')
    ver=$(printf '%s' "$json" | sed -n 's/.*"version": *"\([^"]*\)".*/\1/p')
    size=$(printf '%s' "$json" | sed -n 's/.*"size": *\([0-9]*\).*/\1/p')
    [ -n "$url" ] && [ -n "$sha" ] || DIE_CODE=13 die "服务器没有可用的安装包"
    vd_mirrors_load "$json"
    # 增量更新（vd_parts_prepare）：成功就跳过下面的整包下载 / 校验 / 解压；不成功什么都不影响，照常下整包
    # 失败时 PARTS_ROOTFS 等也要清掉：vd_parts_prepare 中途（部件解压失败）已经把它设成了 full / tree，后面解 rootfs 的
    # vd_parts_rootfs_install 只看 PARTS_ROOTFS，会去解已经删掉的 $PD 里的部件，整包下好了却报“解压 Android rootfs 失败（空间不足？）”
    # （模拟器 PW6 0.92 -> 0.94：parts 解压 apks 失败、退回整包后安装失败，代码 21）
    vd_parts_prepare "$json" && PARTS=1 && sha= || { PARTS=; PARTS_ROOTFS=; PARTS_TREE=; PARTS_FULL=; [ -z "$PD" ] || rm -rf "$PD" "$TMP/veradroid-pw6"; }

    [ -n "$PARTS" ] || space_check_before_download "${size:-0}"
    [ -n "$PARTS" ] || vd_sys_room_early
    mkdir -p "$TMP"
    [ -n "$PARTS" ] || vp_step dl "连接服务器…" "$NET_SUM"
    [ -n "$PARTS" ] || show "正在下载 VeraDroid ${ver:-?}（约 $(( ${size:-136314880} / 1048576 )) MB）…"
    # 断点续传；卡住 / 断了自动从断点重试（vd_download）。下完核对大小，再校验 SHA-256
    [ -n "$PARTS" ] || vd_download "$url" "$TMP/bundle.tar.gz" "${size:-0}" || DIE_CODE=$(dl_code "$DL_RC") die "$(dl_fail_msg "$DL_RC")"
    if [ -z "$PARTS" ] && [ -n "$size" ] && [ "$size" -gt 0 ] 2>/dev/null; then
        got=$(fsize "$TMP/bundle.tar.gz")
        [ "$got" = "$size" ] || DIE_CODE=14 die "下载不完整（${got}/${size} bytes）"
    fi
fi
if [ -n "$sha" ]; then
    vp_step verify "SHA-256" "核对下载的文件和服务器上的一模一样"
    if ! ui_run in "$TMP/bundle.tar.gz" "${size:-0}" "核对下载的文件和服务器上的一模一样" verify_sha "$TMP/bundle.tar.gz" "$sha"; then
        # 离线包坏了：没有可重下的地址（GitHub #21）
        [ "$offline" = 1 ] && DIE_CODE=16 die "离线安装包已损坏（SHA-256 校验失败）：请重新下载、完整拷进 documents（拷完先安全弹出）后再试"
        # 下载损坏（网络传输出错）：自动重下一次
        vlog "sha256 mismatch: downloading again (dlfail: mirror=$(vd_host "$(cat "$TMP/dl.src" 2>/dev/null)") sha256 mismatch)"
        rm -rf "$TMP/bundle.tar.gz" "$TMP/bundle.tar.gz.seg"
        VD_MIRRORS=; rm -f "$TMP/dl.pick"   # 第二次只从主站下（镜像上的文件可能是旧的）
        vp_step dl "文件校验没通过：下载的文件损坏，正在重新下载…" "这是网络传输出错，不是机器的问题"
        vd_download "$url" "$TMP/bundle.tar.gz" "${size:-0}" || DIE_CODE=$(dl_code "$DL_RC") die "$(dl_fail_msg "$DL_RC")"
        vp_step verify "SHA-256（第二次）"
        ui_run in "$TMP/bundle.tar.gz" "${size:-0}" "核对下载的文件" verify_sha "$TMP/bundle.tar.gz" "$sha" || DIE_CODE=15 die "SHA-256 校验失败"
    fi
fi
vp_step unpack "把安装包解开（不动书和应用）"
show "正在解压安装包…"
VP_CMIN=3; VP_MIN=8
syncer_on
# 没有 SHA-256 可对的离线包：先 gzip -t（busybox tar 读到归档结尾就停，可能不看 gzip 的 CRC；GitHub #21）
if [ "$offline" = 1 ] && [ -z "$sha" ] && ! ${LOWPRI:-$UNPACK_PRI} gzip -t "$TMP/bundle.tar.gz" 2>/dev/null; then
    syncer_off; DIE_CODE=16 die "离线安装包已损坏（gzip 校验失败）：请重新下载、完整拷进 documents（拷完先安全弹出）后再试"
fi
[ -n "$PARTS" ] || ui_run in "$TMP/bundle.tar.gz" "$(fsize "$TMP/bundle.tar.gz")" "把安装包解开（不动书和应用）" ${LOWPRI:-$UNPACK_PRI} tar -xzf "$TMP/bundle.tar.gz" -C "$TMP" || { syncer_off; die "解压安装包失败"; }
vp_upgrade "$TMP/veradroid-pw6/bin/fbink"     # 整包里的 FBInk：没有能用的 FBInk 时，从这里起换成整屏方块画面
syncer_off
[ -d "$TMP/veradroid-pw6" ] || die "安装包结构不对"
# 包和内核要对得上：4.9 内核（PW5 / KT5 / KT6）的 binder 是 32 位协议，用 PW6 的系统所有原生服务开机即崩
# （用户诊断 / 001122：Binder driver protocol does not match，Android 永远起不来）。在线安装按内核选包；
# 离线包是用户自己挑的，这里拦一下（看包的 manifest.json，见 vd_bundle_k49）。
# 老机型（legacy）包也带 bin/vdlmk，在 4.9 / 5.x 机器（Scribe、PW5、PW6……）上会过下面那条检查，装上 32 位 A9 的老机型系统。
# 只有 legacy 包带 kmod/（我们给 3.0 / 4.1 内核编的 binder 模块）：按内核拦，两个方向都拦。
case "$(uname -r)" in
    3.*|4.1.*) [ -d "$TMP/veradroid-pw6/kmod" ] || die "这个安装包不是老机型用的。这台 Kindle（内核 $(uname -r | cut -d. -f1-2)）请用 VeraDroid-Offline-Legacy.zip / This package is not for older Kindles: use VeraDroid-Offline-Legacy.zip on this Kindle" ;;
    *) [ -d "$TMP/veradroid-pw6/kmod" ] && die "这个离线包是老机型（PW2 / PW3 / Voyage / PW4 / Oasis）用的，这台 Kindle（内核 $(uname -r | cut -d. -f1-2)）不能装，本机未改动。PW6 / Colorsoft 请用 VeraDroid-Offline.zip，PW5 / KT5 / KT6 / Scribe 请用 VeraDroid-Offline-Experimental.zip / This package is for older Kindles (Legacy) and cannot be installed here; nothing was changed. Use VeraDroid-Offline.zip (PW6 / Colorsoft) or VeraDroid-Offline-Experimental.zip (PW5 / KT5 / KT6 / Scribe)" ;;
esac
# 1.00 起 PW6 包也带 bin/vdlmk（memkeep 的 lmkd 门槛），所以先看包自己的 manifest.json（pack.sh 写的 product：veradroid-pw6 /
# veradroid-k49 / veradroid-k49-512 …）；没有 manifest 的很老的包才按 vdlmk 认（那时只有 k49 包带它）。
# BEGIN vd_bundle_k49
vd_bundle_k49() { # <包目录>：0 = k49（4.9 内核）系列的包
    vbp=$(sed -n 's/.*"product": *"\([^"]*\)".*/\1/p' "$1/manifest.json" 2>/dev/null | head -1)
    case "$vbp" in veradroid-k49*) return 0 ;; veradroid-pw6*) return 1 ;; esac
    [ -e "$1/bin/vdlmk" ]
}
# END vd_bundle_k49
case "$(uname -r)" in
    4.*) vd_bundle_k49 "$TMP/veradroid-pw6" || die "这个离线包是 PW6 用的。这台 Kindle 请用“其他机型（Experimental）”安装包" ;;
    5.*|6.*) vd_bundle_k49 "$TMP/veradroid-pw6" && die "这个离线包是给 PW5 / KT5 / KT6 用的。这台 Kindle 请用 VeraDroid 安装包" ;;
esac
# 按类别编的包（包里有 image-class）只能装到同一类别的机器上：在线安装已经按类别要包，这里拦离线包、
# 服务器配错和检测不一致。通用包（没有 image-class）照旧按上面的内核规则。
if [ -f "$TMP/veradroid-pw6/image-class" ]; then
    ic=$(cat "$TMP/veradroid-pw6/image-class")
    [ "$ic" = "$DEV_CLASS" ] || die "这个安装包的系统是给“${ic:-未知}”类机型编的，这台 Kindle 是“${DEV_CLASS:-未知}”类，不能装"
    vlog "image class $ic matches the device"
fi

# 更新防护（S20，同 Mini 0.4.91：common.sh 在老 BusyBox 的 sh 上语法错误，装上以后启动、桌面里的更新都跑不了）：
# 停 Android、动程序目录以前，用这台机器自己的 sh 把新包里所有 .sh 解析一遍（sh -n，只解析不执行）；有没通过的就不装，本机不改动
vd_shbad=$(find "$TMP/veradroid-pw6" -type f -name '*.sh' 2>/dev/null | while IFS= read -r f; do e=$(sh -n "$f" 2>&1) || printf '%s: %s\n' "${f#$TMP/veradroid-pw6/}" "$(printf '%s' "$e" | head -n 1)"; done)
if [ -n "$vd_shbad" ]; then
    vlog "scripts in the new package do not parse on this device's sh ($(busybox 2>&1 | head -n 1)), not installed:"
    printf '%s\n' "$vd_shbad" | while IFS= read -r l; do vlog "  $l"; done
    DIE_CODE=33 die "新版本的启动脚本在这台 Kindle 上校验没通过（$(printf '%s' "$vd_shbad" | head -n 1 | cut -d: -f1)），没有安装，本机未改动。请把 veradroid/logs/install-detail.log 发给我们"
fi
# Stop the running Android first, so rootfs/host files are not in use.
install_wait_idle
if android_up; then
    install_stop_android
    sleep 1
    ui_show       # 桌面里点的更新：Android 停了，Kindle 界面回来以后把整屏进度画上去
    if [ "$LOOP" = 1 ]; then
        mkdir -p "$SYS"
        # stop.sh 会卸载系统盘；挂不回去就停下，否则会把文件写进（可能加密的）裸目录
        grep -q " $SYS " /proc/mounts || loop_mount "$SYSTEM_IMG" "$SYS" || die "无法重新挂载 ext4 系统盘"
    fi
fi

vd_dalvik_old      # 换镜像之前的系统文件清单（vd_dalvik_decide 比较）
[ -n "$PARTS" ] && vd_parts_rootfs      # 增量更新：Android 停了，在动任何东西之前组装新系统镜像（不行就下整个镜像）
mkdir -p "$SYS"
# Migrate a pre-existing device id before moving $VD. Older installers stored
# it under $VD or under data/media; do not discard it on upgrade.
if [ ! -s "$STABLE" ]; then
    for f in "$VD/device-id" "$SYS/data/media/0/.veradroid/device-id"; do
        if [ -s "$f" ]; then cp "$f" "$STABLE"; break; fi
    done
fi
BAK="$SYS/host.bak.$stamp"
# ---- 安装前备份（2026-11-10 改；2026-11-16 有上限，同 bootstrap-legacy.sh 6aa5c04）----
#  - 先估空间，不够就跳过备份（安装本身不删除任何用户文件），写进 veradroid/logs/install-detail.log；
#  - 写到 .partial，成功了才改名；最新一份 + 最多一份“含设备上已经没有的文件”的旧备份；
#  - veradroid-documents-backup.tgz 不再写入，已有的那份原样保留。
# 挑哪些文件（bk_select）：以前把 documents + koreader + extensions + system/thumbnails 整个 tar -czf，几 GB 的书（本来就是压缩
# 格式）在一个核上 gzip 一遍要很久（legacy：Oasis 3 用户 3 GB 卡在备份），备份又占掉同样大的空间。安装本身不删书，装完第一次开机
# boot_data_check 按 veradroid-docs-manifest 逐个核对、少了从这份备份补。现在：
#  - 一定备份：书以外的文件（阅读进度 / 笔记 .sdr、KOReader 和插件的设置、txt 等），每个 20 MB 以下；
#  - 书（azw3 / epub / pdf / mobi / kfx / cbz …，以及图片 / 音频这些已经压缩过的）20 MB 以下的按从小到大放进去，合计不超过
#    BK_BUDGETK（默认 300 MB，VD_BACKUP_MB 可改）；放不下的书和 20 MB 以上的文件不备份，只记在清单里（少了照样报 DOCUMENTS LOSS）；
#  - system/thumbnails 是缓存，不备份。tar -cvf | gzip -1；进度按 tar -v 已处理的文件对累计大小算（已备份 / 总共 MB、还要几分钟）。
# 备份的路径和以前一样（相对 /mnt/us），宿主的恢复（tar -xzkf … -T 缺的文件）不变。
BKL=$TMP/bk.list; BKC=$TMP/bk.cum
BK_BUDGETK=$(( ${VD_BACKUP_MB:-300} * 1024 )); BK_NEEDK=0; BK_SKIPN=0; BK_SKIPK=0
bk_is_book() { case "$1" in
    *.[Aa][Zz][Ww]|*.[Aa][Zz][Ww]3|*.[Aa][Zz][Ww]4|*.[Kk][Ff][Xx]|*.[Kk][Ff][Xx]-[Zz][Ii][Pp]|*.[Mm][Oo][Bb][Ii]|*.[Pp][Rr][Cc]|*.[Pp][Dd][Ff]|\
    *.[Ee][Pp][Uu][Bb]|*.[Cc][Bb][Zz]|*.[Cc][Bb][Rr]|*.[Zz][Ii][Pp]|*.[Rr][Aa][Rr]|*.7[Zz]|*.[Dd][Jj][Vv][Uu]|*.[Kk][Pp][Ff]|*.[Ff][Bb]2.[Zz][Ii][Pp]|\
    *.[Mm][Pp]3|*.[Mm]4[Aa]|*.[Mm]4[Bb]|*.[Aa][Aa][Xx]|*.[Aa][Aa][Cc]|*.[Oo][Gg][Gg]|*.[Jj][Pp][Gg]|*.[Jj][Pp][Ee][Gg]|*.[Pp][Nn][Gg]|*.[Gg][Ii][Ff]|*.[Ww][Ee][Bb][Pp]) return 0 ;;
    esac; return 1; }
# 轻量备份留哪些非书文件：KOReader 只留设置 / 阅读记录 / 进度，插件只留配置；别的单个 2 MB 以上不要（进度、笔记都很小）
bk_light_keep() { # 相对 /mnt/us 的路径 字节
    case "$1" in
        koreader/settings/*|koreader/history/*|koreader/docsettings/*|koreader/hashdocsettings/*|koreader/settings.reader.lua*|koreader/history.lua|koreader/defaults.custom.lua|koreader/*.sdr/*) ;;
        koreader/*) return 1 ;;
        extensions/*.json|extensions/*.conf|extensions/*.cfg|extensions/*.ini) ;;
        extensions/*) return 1 ;;
    esac
    case "$2" in ''|*[!0-9]*) return 0 ;; esac
    [ ${#2} -lt 7 ] || [ "$2" -le 2097152 ] 2>/dev/null
}
bk_select() {
    : > $BKL; : > $BKC; BK_NEEDK=0; BK_SKIPN=0; BK_SKIPK=0
    [ -d /mnt/us ] || return 0
    # 大小(字节) 类别(0 = 非书，1 = 书) 路径；非书在前，书从小到大。一次 stat 一批文件（-exec … +）
    ( cd /mnt/us && for d in documents koreader extensions; do [ -d "$d" ] && find "$d" -type f -exec stat -c '%s %n' {} + 2>/dev/null; done ) | while read -r sz f; do
        case "$f" in ''|*.partial|*.tmp|documents/veradroid-*.tar.gz) continue ;; esac
        is_installer_path "$f" && continue
        c=0; bk_is_book "$f" && c=1
        # 轻量备份（书的预算是 0）：只要设置和阅读进度。以前书以外的文件照样全备份——KOReader 程序本身、插件——
        # 一台机器“轻量”也有 1697 个文件 221 MB、116 秒（群里：选了轻量还是在做完整备份）
        if [ "$BK_BUDGETK" = 0 ] && [ $c = 0 ] && ! bk_light_keep "$f" "$sz"; then continue; fi
        printf '%s %s %s\n' "$c" "$sz" "$f"      # KB 在 awk 里算（shell 算术遇到怪名字在 set -e 下会让整个安装器退出）
    done | awk '{ k = int(($2 + 1023) / 1024); f = $0; sub(/^[^ ]* [^ ]* /, "", f); print $1, k, f }' | sort -k1,1n -k2,2n > $BKL.all
    set -- $(awk -v budget=$BK_BUDGETK -v cap=20480 -v L=$BKL -v C=$BKC '
        { c = $1; k = $2; f = $0; sub(/^[^ ]* [^ ]* /, "", f)
          if (k >= cap || (c == 1 && tot + k > budget)) { sn++; sk += k; next }
          tot += k; print f > L; print tot > C }
        END { printf "%d %d %d\n", tot, sn, sk }' $BKL.all)
    BK_NEEDK=${1:-0}; BK_SKIPN=${2:-0}; BK_SKIPK=${3:-0}
    rm -f $BKL.all
    vlog "backup selection: $(wc -l < $BKL | tr -d ' ') files ${BK_NEEDK}K (budget ${BK_BUDGETK}K for books); not backed up: $BK_SKIPN files ${BK_SKIPK}K (books over the budget / files >= 20 MB; listed in the documents manifest)"
}
# bk_watch pid verbose-log total-K：tar 跑着时每秒画一次“已备份 / 总共 MB、还要约几分钟”（按已用时间外推；方格 = 百分比）
bk_watch() {
    bw_t0=$(vp_now)
    while kill -0 "$1" 2>/dev/null; do
        n=$(wc -l < "$2" 2>/dev/null | tr -d ' '); dk=0
        [ "${n:-0}" -gt 0 ] 2>/dev/null && dk=$(sed -n "${n}p" $BKC 2>/dev/null)
        bw_tot=$(tail -n 1 $BKC 2>/dev/null); bw_tot=${bw_tot:-$3}   # 清单被截短 / 改成轻量之后总数跟着变
        dk=${dk:-0}; el=$(( $(vp_now) - bw_t0 )); bp=$(( dk * 100 / (bw_tot + 1) )); [ "$bp" -gt 99 ] && bp=99
        eta=; [ "$dk" -gt 0 ] && [ "$el" -ge 5 ] && eta=$(( el * (bw_tot - dk) / dk / 60 + 1 ))
        if [ -n "${VP_ON:-}" ] || [ -n "${UI_AUTO:-}" ]; then
            vp_progress "$bp" "$((dk / 1024)) / $((bw_tot / 1024)) MB${eta:+ · 还要约 $eta 分钟} · 已用 $(vp_elapsed)" "${VP_L2:-}"
        else
            progress_line "$bp" "Backup $((dk / 1024))/$((bw_tot / 1024)) MB${eta:+, about $eta min left} / 备份"
        fi
        sleep 1
    done
    return 0
}
# BEGIN bk_pack
# 完整备份有时间上限（vd_backup_cap，默认 60 秒；只管 full，light / off 不受影响）。一遍 tar|gzip 写到 $part；有上限时旁边跑一个
# 看门人 bk_guard，每秒看一次：
#  - 开跑 cap/6 秒后按已备份的速度估一下：照这个速度在上限内备份不完，就马上停下，把清单截到上限内做得完的那一段
#    （设置、阅读进度等非书文件一定留着，书从小到大补到做得完为止），从头再做一遍。已经放进去的书整本完好，其余的书不备份，
#    只记在书库清单里（少了照样核对、报 DOCUMENTS LOSS）；
#  - 到了上限还没做完（速度中途变慢）：只差一点的多等一次（上限的三分之一），否则停下，删掉半截文件，改做轻量备份（只备份设置和阅读进度）。
# 停下的是 tar（杀掉），.partial 在每遍之前先删，成功了才由调用方改名：不留半截备份。BK_CAPPED = partial | light 记下发生过什么。
# 返回 0 = $part 是完好的 gzip。
bk_guard() { # 上限秒数 总开始时间 本遍开始时间 能不能重排(1/0) 日志
    bg_cap=$1; bg_t0=$2; bg_s0=$3; bg_plan=$4; bg_v=$5; bg_ext=0; bg_cal=$(( bg_cap / 6 )); [ $bg_cal -ge 1 ] || bg_cal=1
    bk_floor   # 清单开头的非书文件备份完之前不估（它们小而零碎，按大小算速度会偏得很离谱）
    while sleep 1; do
        bg_tp=$(cat "$bg_v.tp" 2>/dev/null) || continue
        kill -0 "$bg_tp" 2>/dev/null || break
        bg_now=$(date +%s)
        if [ $(( bg_now - bg_t0 )) -ge "$bg_cap" ] && [ "$bg_ext" = 0 ]; then
            # 就差一点：照现在的速度再有上限的三分之一以内能做完，就多等这一次（KPW3：91 MB 做到 83 MB 整份丢掉，书一本没备份）
            bg_ext=1; bg_n=$(wc -l < "$bg_v" 2>/dev/null | tr -d ' '); bg_dk=0
            [ "${bg_n:-0}" -gt 1 ] 2>/dev/null && bg_dk=$(sed -n "$((bg_n - 1))p" $BKC 2>/dev/null)
            bg_tot=$(tail -n 1 $BKC 2>/dev/null)
            if [ "${bg_dk:-0}" -gt "$BK_FLOORK" ] 2>/dev/null && [ $(( (bg_tot - bg_dk) * (bg_now - bg_s0) / bg_dk )) -le $(( bg_cap / 3 )) ]; then
                bg_cap=$(( bg_cap + bg_cap / 3 )); continue
            fi
        fi
        if [ $(( bg_now - bg_t0 )) -ge "$bg_cap" ]; then echo late > "$bg_v.cut"; kill "$bg_tp" 2>/dev/null; break; fi
        [ "$bg_plan" = 1 ] && [ $(( bg_now - bg_s0 )) -ge $bg_cal ] || continue
        bg_n=$(wc -l < "$bg_v" 2>/dev/null | tr -d ' '); bg_dk=0
        [ "${bg_n:-0}" -gt 1 ] 2>/dev/null && bg_dk=$(sed -n "$((bg_n - 1))p" $BKC 2>/dev/null)
        [ "${bg_dk:-0}" -gt "$BK_FLOORK" ] 2>/dev/null || continue
        bg_el=$(( bg_now - bg_s0 )); bg_tot=$(tail -n 1 $BKC 2>/dev/null); bg_left=$(( bg_cap - (bg_now - bg_t0) ))
        bg_plan=0
        if [ $(( bg_tot * bg_el / bg_dk )) -gt $(( bg_cap - (bg_s0 - bg_t0) )) ]; then
            [ $bg_left -gt 0 ] || bg_left=0
            echo "plan $(( bg_dk * bg_left * 9 / 10 / bg_el ))" > "$bg_v.cut"; kill "$bg_tp" 2>/dev/null; break
        fi
    done
    return 0
}
# 清单开头的非书文件（一定要备份的）累计多少 KB -> BK_FLOORK
bk_floor() {
    bt_nb=0; while IFS= read -r bt_f; do bk_is_book "$bt_f" && break; bt_nb=$((bt_nb + 1)); done < $BKL
    BK_FLOORK=0; [ $bt_nb -gt 0 ] && BK_FLOORK=$(sed -n "${bt_nb}p" $BKC)
    BK_FLOORK=${BK_FLOORK:-0}
}
# 清单截到累计 KB 不超过预算（非书文件一定留着）；真的变短了返回 0，BK_NEEDK 跟着变
bk_trunc() { # 预算 KB
    bk_floor; bt_lim=$1; bt_fl=$BK_FLOORK
    [ "$bt_lim" -ge "$bt_fl" ] 2>/dev/null || bt_lim=$bt_fl
    awk -v lim=$bt_lim 'NR==FNR { c[NR] = $1; next } c[FNR] <= lim' $BKC $BKL > $BKL.t || { rm -f $BKL.t; return 1; }
    awk -v lim=$bt_lim '$1 <= lim' $BKC > $BKC.t || { rm -f $BKL.t $BKC.t; return 1; }
    if [ -s $BKL.t ] && [ "$(wc -l < $BKL.t | tr -d ' ')" -lt "$(wc -l < $BKL | tr -d ' ')" ]; then
        mv -f $BKL.t $BKL; mv -f $BKC.t $BKC; BK_NEEDK=$(tail -n 1 $BKC); return 0
    fi
    rm -f $BKL.t $BKC.t; return 1
}
bk_pack() {
    bp_cap=0; BK_CAPPED=
    if [ "${BK_MODE:-}" = full ] && [ "${BK_BUDGETK:-0}" != 0 ]; then bp_cap=$(vd_backup_cap); fi
    if [ "$bp_cap" -gt 0 ]; then bk_floor; [ "$BK_FLOORK" -lt "$(tail -n 1 $BKC 2>/dev/null || echo 0)" ] 2>/dev/null || bp_cap=0; fi   # 清单里一本书都没有：没什么可限时的
    bp_t0=$(date +%s); bp_s0=$bp_t0; bp_plan=1
    while :; do
        rm -f "$part" $bv.rc $bv.tp $bv.cut; : > $bv
        # 管道的退出码只看 gzip：tar 的失败另外记下来；tar 的 pid 记在 $bv.tp，看门人要停它
        ( { sh -c 'echo $$ > "$1"; exec tar -cvf - -C /mnt/us -T "$2"' sh $bv.tp $BKL 2>$bv || echo fail > $bv.rc; } | gzip -1 > "$part" ) &
        bp_pid=$!; bp_g=
        if [ "$bp_cap" -gt 0 ]; then bk_guard "$bp_cap" "$bp_t0" "$bp_s0" "$bp_plan" $bv </dev/null & bp_g=$!; fi
        bk_watch $bp_pid $bv "$BK_NEEDK"
        bp_rc=0; wait $bp_pid || bp_rc=$?
        if [ -n "$bp_g" ]; then kill "$bp_g" 2>/dev/null || true; wait "$bp_g" 2>/dev/null || true; fi
        if [ -f $bv.cut ]; then
            bp_c=$(cat $bv.cut); rm -f $bv.cut $bv.rc $bv.tp "$part"
            case "$bp_c" in
                plan\ *) if bk_trunc "${bp_c#plan }"; then
                    BK_CAPPED=partial; bp_plan=0; bp_s0=$(date +%s); need=$BK_NEEDK
                    vlog "user backup: too slow for the ${bp_cap}s limit, cut to ${BK_NEEDK}K ($(wc -l < $BKL | tr -d ' ') files): the books that fit stay, the rest are not backed up"
                    show "Backup timed out, changed to a light backup (books already backed up are kept) / 备份超时，已改为轻量备份（放得下的书照常备份，其余的书不备份）"
                    vp_step backup "备份超时，已改为轻量备份（约 $((need / 1024)) MB）" "放得下的书照常备份，其余的书不备份；装完核对书库"
                    continue
                fi ;;
            esac
            BK_CAPPED=light; BK_BUDGETK=0; bp_lim=$bp_cap; bp_cap=0
            bk_select || true
            if type bk_prune >/dev/null 2>&1; then bk_prune; fi
            need=$BK_NEEDK
            vlog "user backup: not finished within ${bp_lim}s limit (${bp_c%% *}), changed to a light backup (${BK_NEEDK}K)"
            show "Backup timed out, changed to a light backup / 备份超时，已改为轻量备份（只备份设置和阅读进度，书不备份）"
            vp_step backup "备份超时，已改为轻量备份（约 $((need / 1024)) MB）" "书不备份；装完核对书库"
            [ -s $BKL ] || return 1
            bp_s0=$(date +%s)
            continue
        fi
        if [ $bp_rc = 0 ] && [ ! -f $bv.rc ] && gzip -t "$part" 2>/dev/null; then return 0; fi
        return 1
    done
}
# END bk_pack
USER_SAFE=; BK_RESULT=empty; BK_FELL=; BK_CAPPED=
BK_MODE=$(vd_backup_mode)
# 放得下吗（bk_room 要备份的KB 带不带安装的估算）：剩余空间要够备份 + 100 MB；完整备份另外还要给接下来的安装留出下面“空间预检”
# 估的那么多（不用镜像的机型：系统装在同一个分区上）。以前完整备份放不下就整个跳过，放得下又可能把安装要的空间吃掉、到预检才失败。
# 现在完整备份放不下先退到只备份设置和阅读进度，再放不下才跳过。
bk_room() {
    br_free=$(df -kP /mnt/base-us | awk 'NR==2{print $4}'); br_inst=0
    if [ "$2" = 1 ] && [ "$LOOP" != 1 ]; then
        br_gz=; [ -f "$TMP/veradroid-pw6/rootfs.tar.gz" ] && br_gz=$(fsize "$TMP/veradroid-pw6/rootfs.tar.gz")
        [ -n "$PARTS" ] && br_gz=$PARTS_ROOTFS_GZ
        br_inst=$(( ${br_gz:-150000000} * 3 / 1024 + 204800 ))
    fi
    [ $(( $1 + 102400 + br_inst )) -le "${br_free:-0}" ]
}
if [ "$BK_MODE" = off ]; then
    BK_RESULT=off; : > $BKL
    show "Pre-install backup is off (Settings) / 更新前备份已关闭（设置 → 设备与更新 → 更新前备份）：这次不备份。装完照样核对书库，但出了问题无法恢复"
    vlog "user backup: off (UPDATE_BACKUP=off); the documents manifest is still taken and checked after the first boot, nothing to restore from"
else
    [ "$BK_MODE" = light ] && BK_BUDGETK=0
    bk_select || true
    if [ -s $BKL ] && [ "$BK_MODE" = full ] && ! bk_room "$BK_NEEDK" 1; then
        bk_fullk=$BK_NEEDK; BK_BUDGETK=0; bk_select || true; BK_FELL=1
        vlog "user backup: a full backup (${bk_fullk}K) does not fit next to the install, falling back to settings and reading progress only (${BK_NEEDK}K)"
    fi
fi
if [ -s $BKL ]; then
    need=$BK_NEEDK
    freek=$(df -kP /mnt/base-us | awk 'NR==2{print $4}')
    if ! bk_room "$need" 0; then
        BK_RESULT=nospace
        show "Not enough space for the pre-install backup ($((need / 1024)) MB), skipped / 空间不够做安装前备份（需要约 $((need / 1024)) MB），跳过备份；安装不会删除任何书或设置"
        vlog "user backup skipped: need ${need}K + 100M, free ${freek}K"
    else
        part=/mnt/base-us/veradroid/backup/user-backup.partial; bv=$TMP/bk.v
        rm -f "$part" $bv.rc; : > $bv
        bk_l2="设置、阅读进度和 $((${VD_BACKUP_MB:-300})) MB 以内的书；只在本机，装完核对书库"
        [ "$BK_SKIPN" -gt 0 ] && bk_l2="设置、阅读进度和一部分书（另 $BK_SKIPN 个大文件不动、不备份）；装完核对书库"
        bk_l1="备份设置和书（约 $((need / 1024)) MB）"
        if [ "$BK_BUDGETK" = 0 ]; then
            bk_l1="备份设置和阅读进度（约 $((need / 1024)) MB）"; bk_l2="书不备份（设置里选的“只备份设置和阅读进度”）；装完核对书库"
            [ -n "$BK_FELL" ] && bk_l2="空间不够做完整备份，这次书不备份；装完核对书库"
        fi
        [ -n "$BK_FELL" ] && show "Not enough space for a full backup, settings and reading progress only / 空间不够做完整备份，这次只备份设置和阅读进度（约 $((need / 1024)) MB），书不备份"
        vp_step backup "$bk_l1" "$bk_l2"
        vlog "user backup: ${need}K to back up ($(wc -l < $BKL | tr -d ' ') files)"
        t0=$(date +%s)
        # 做备份（bk_pack：full 有时间上限，超时自动改成轻量；见上面）
        if bk_pack; then
            USER_SAFE=/mnt/base-us/veradroid/backup/user-backup-$stamp.tgz
            mv "$part" "$USER_SAFE"; BK_RESULT=ok
            [ -f "$SYS/settings.conf" ] && cp -f "$SYS/settings.conf" "$VD_BACKUP/settings.conf.bak" 2>/dev/null || true
            vlog "user backup ok: $USER_SAFE ($(fsize "$USER_SAFE") bytes, $(( $(date +%s) - t0 )) s)"
            # 至少保留最新的 2 份时间戳备份，不立即删掉上一次备份，防止更新异常丢失用户设置/数据
            kept_n=1
            for old in $(ls -t /mnt/base-us/veradroid/backup/user-backup-*.tgz 2>/dev/null); do
                [ "$old" = "$USER_SAFE" ] && continue
                # 只管安装器自己按时间戳起名的备份；用户自己改过名、拷过来的（如 …-KEEP-….tgz）一律不动
                case "${old##*/}" in user-backup-[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]-[0-9][0-9][0-9][0-9][0-9][0-9].tgz) ;; *) continue ;; esac
                if [ "$kept_n" -lt 2 ]; then
                    kept_n=$((kept_n + 1))
                    vlog "keep $old (retaining newest 2 backups)"
                    continue
                fi
                rm -f "$old"; vlog "pruned $old (already keeping newest 2 backups)"
            done
        else
            rm -f "$part"
            BK_RESULT=failed
            show "Pre-install backup failed, installing anyway / 安装前备份失败（见 veradroid/logs/install-detail.log），继续安装；安装不会删除任何书或设置"
            vlog "user backup FAILED ($(tail -c 300 $bv 2>/dev/null | tr '\n' ' '))"
        fi
        rm -f $bv $bv.rc $bv.old
    fi
fi
rm -f $BKL $BKC
# 这次的备份结果（veradroid/state/backup.last；设置里“已备份的数据”看它：核对书库之前这次的备份不能删）和每份备份是哪种（backup-kinds）
bk_kind=$BK_MODE; [ "$BK_BUDGETK" = 0 ] && [ "$BK_MODE" != off ] && bk_kind=light
[ "$BK_CAPPED" = partial ] && bk_kind=partial
{ echo "stamp=$stamp"; echo "mode=$BK_MODE"; echo "kind=$bk_kind"; echo "result=$BK_RESULT"
  if [ -n "$USER_SAFE" ]; then echo "file=${USER_SAFE##*/}"; fi
  if [ -n "$BK_FELL" ]; then echo "fallback=light"; fi
  if [ -n "$BK_CAPPED" ]; then echo "timeout=$BK_CAPPED"; fi; } > "$VD_STATE/backup.last.tmp" 2>/dev/null && mv -f "$VD_STATE/backup.last.tmp" "$VD_STATE/backup.last" || true
if [ -n "$USER_SAFE" ]; then
    { tail -n 19 "$VD_STATE/backup-kinds" 2>/dev/null || true; echo "${USER_SAFE##*/} $bk_kind"; } > "$VD_STATE/backup-kinds.tmp" 2>/dev/null && mv -f "$VD_STATE/backup-kinds.tmp" "$VD_STATE/backup-kinds" || true
fi
vlog "user backup: mode=$BK_MODE kind=$bk_kind result=$BK_RESULT${USER_SAFE:+ file=${USER_SAFE##*/}}${BK_CAPPED:+ timeout=$BK_CAPPED}"
# 安装前的 Kindle 书库清单（2026-11-13 事故后加）：新系统第一次开机完成后 after_boot（boot/lib/afterboot.sh 的 boot_data_check）
# 逐个核对，少了就大声记日志并从上面那份安装前备份补回；核对完改名 .checked。安装器自己启动 Android 时也在这里等它核对。
DOCS_MANIFEST=/mnt/base-us/veradroid/state/docs-manifest
# 离线包自带的 README.txt（和书库给它建的 README.sdr）装完由 remove_offline_package 删掉，也不是用户数据：不进清单，
# 否则新系统第一次开机报 “DOCUMENTS LOSS” 并把它从备份恢复回书库（KT5 模拟器 r093 闸门实测）。只认我们那份（is_offline_readme）。
DOCS_SKIP_README=
if [ -n "${VD_OFFLINE_BUNDLE:-}" ]; then
    dsr_d=$(dirname "$VD_OFFLINE_BUNDLE")
    if is_offline_readme "$dsr_d/README.txt"; then dsr_d=${dsr_d#/mnt/base-us/}; DOCS_SKIP_README=${dsr_d#/mnt/us/}; fi
fi
if [ -d /mnt/base-us/documents ]; then
    ( cd /mnt/base-us && find documents -type f 2>/dev/null ) | while IFS= read -r f; do
        is_installer_path "$f" && continue
        if [ -n "$DOCS_SKIP_README" ]; then case "$f" in "$DOCS_SKIP_README/README.txt"|"$DOCS_SKIP_README/README.sdr/"*) continue ;; esac; fi
        printf '%s\n' "$f"; done \
        | grep -v -e '\.partial$' -e '\.tmp$' -e '^documents/veradroid-.*\.tar\.gz' | sort > "$DOCS_MANIFEST.tmp" 2>/dev/null \
        && mv -f "$DOCS_MANIFEST.tmp" "$DOCS_MANIFEST" && vlog "documents manifest: $(wc -l < "$DOCS_MANIFEST" | tr -d ' ') files"
fi
if [ -f /var/local/cc.db ] && cp /var/local/cc.db /mnt/base-us/veradroid/backup/cc.db.$stamp 2>/dev/null; then
    for old in $(ls -t /mnt/base-us/veradroid/backup/cc.db.* 2>/dev/null | tail -n +2); do rm -f "$old"; done
fi
# ---- 空间预检：在动任何东西之前（旧系统要留作回退）----
# 增量更新（parts）时没有 rootfs.tar.gz：不能直接 `wc -c < 文件`——打不开时 sh 自己在屏幕上报 "can't open …rootfs.tar.gz"
# （2>/dev/null 只管 wc，管不到 sh 的重定向），看着像出错了，其实下一行就用 PARTS_ROOTFS_GZ
rootfs_gz=; [ -f "$TMP/veradroid-pw6/rootfs.tar.gz" ] && rootfs_gz=$(fsize "$TMP/veradroid-pw6/rootfs.tar.gz")
[ -n "$PARTS" ] && rootfs_gz=$PARTS_ROOTFS_GZ
need_mb=$(( ${rootfs_gz:-150000000} * 3 / 1048576 + 200 ))
if [ "$LOOP" = 1 ]; then free_mb=$(df -mP "$SYS" | awk 'NR==2{print $4}')
    old_mb=$(vd_rootfs_mb); free_mb=$(( free_mb + ${old_mb:-0} ))
else free_mb=$(df -mP /mnt/base-us | awk 'NR==2{print $4}'); fi
vlog "space: need ${need_mb}M free ${free_mb}M (loop=$LOOP)"
[ "${free_mb:-0}" -ge "$need_mb" ] || die "空间不够：安装需要约 ${need_mb} MB，现在只有 ${free_mb:-?} MB。什么都没有删除"
# 动任何东西（包括把程序目录挪成 host.bak）之前先查挂载：拒绝时设备要保持原样，“VeraDroid 启动”还能用
guard_rm "$SYS/rootfs"
# 1.00 / 0.8.11 及以前的整包安装不带 fonts/ 回来：用户的字体还在最近一份 host.bak 里（loop 机型开机后就删了，那就找不回来）。
# 删旧备份之前，一次性（state/user-carry.v1）把那里的字体 / 屏保放回程序目录，下面整包安装再带进新程序目录。
if [ ! -f "$VD_STATE/user-carry.v1" ]; then
    uc_old=$(ls -dt "$SYS"/host.bak.* 2>/dev/null | head -n 1) || uc_old=
    if [ -n "$uc_old" ] && [ -d "$uc_old" ] && [ -d "$VD" ]; then vlog "user files rescued from $uc_old: $(vd_user_carry "$uc_old" "$VD" "fonts screensaver")"; fi
    mkdir -p "$VD_STATE" 2>/dev/null && : > "$VD_STATE/user-carry.v1" 2>/dev/null || true
fi
# #203 #204：2.0.87 / 2.10.83 / 0.9.91 及以前升级时不带 covers/（书库入口自定义封面），用户的图片留在最近一份 host.bak 里。
# 删旧备份之前一次性（state/user-carry.covers）把那里的 covers/ 放回程序目录，下面整包安装再带进新程序目录。
if [ ! -f "$VD_STATE/user-carry.covers" ]; then
    uc_old=$(ls -dt "$SYS"/host.bak.* 2>/dev/null | head -n 1) || uc_old=
    if [ -n "$uc_old" ] && [ -d "$uc_old/covers" ] && [ -d "$VD" ]; then vlog "covers rescued from $uc_old: $(vd_user_carry "$uc_old" "$VD" "covers")"; fi
    mkdir -p "$VD_STATE" 2>/dev/null && : > "$VD_STATE/user-carry.covers" 2>/dev/null || true
fi
# 只保留最近一份旧系统 / 程序目录备份（不是用户数据）。删之前查挂载。
for pat in rootfs.bak host.bak rootfs.failed host.failed; do
    for old in $(ls -dt "$SYS"/$pat.* 2>/dev/null); do
        guard_rm "$old"
        vd_data_rescue "$old"     # 老安装器整个挪过去的程序目录：里面的日志和安装前备份先搬回 veradroid/
        rm -rf "$old" 2>/dev/null || true
    done
done
echo "$stamp" > "$INCOMPLETE"; sync      # 从这里到写完版本号之间被打断，下次安装 / 启动会按这个标记回退
vd_prog_move "$VD" "$BAK"      # 程序挪成备份；veradroid/logs、state（安装锁、本次的临时目录、标记）、backup 留在原处
if [ "$LOOP" = 1 ]; then
    # loop 镜像只有 3 GB，放不下新旧两份 rootfs：旧的不是用户数据，先删
    guard_rm "$SYS/rootfs"
    rm -rf "$SYS/rootfs" 2>/dev/null || true
elif [ -d "$SYS/rootfs" ]; then
    guard_rm "$SYS/rootfs"
    if [ "${free_mb:-0}" -ge $(( need_mb + 400 )) ]; then mv "$SYS/rootfs" "$SYS/rootfs.bak.$stamp"
    else rm -rf "$SYS/rootfs" 2>/dev/null || true; vlog "old rootfs removed instead of kept (space)"; fi
fi
mkdir -p "$VD" "$SYS/rootfs"
echo "$MODEL" > "$MODEL_FILE"
echo "$MODEL" > "$VD/model" 2>/dev/null || true   # 系统盘外的一份（loop 机型停着时 auto-update 也能读到）
# 装的是按类别编的系统时记下类别（系统盘外，auto-update 用它要同一类别的包）；通用包就删掉，回到通用元数据
if [ -f "$TMP/veradroid-pw6/image-class" ]; then cp "$TMP/veradroid-pw6/image-class" "$VD/image-class" 2>/dev/null || true
else rm -f "$VD/image-class" 2>/dev/null || true; fi
cp -a "$TMP/veradroid-pw6/boot" "$TMP/veradroid-pw6/bin" "$VD/"
[ -f "$TMP/veradroid-pw6/VeraDroid-Launch.sh" ] && cp "$TMP/veradroid-pw6/VeraDroid-Launch.sh" "$VD/VeraDroid-Launch.sh" && chmod 755 "$VD/VeraDroid-Launch.sh"
# 程序目录里这一份只是备份（书库入口被删时 framework.sh 的 launcher_restore 用它补回去）。标题和书库里的正式入口分开：
# 有用户把整个 veradroid 文件夹拷进了 documents，书库里于是出现两个一模一样的“VeraDroid”（用户报告：KT6 5.17）。
# 标题直接说它是什么、怎么用（2026-11-19：KO3 用户书库入口没了，不知道 veradroid/ 里这个就是备用的）。
vd_launch_backup
# 卸载入口不放进书库（和启动入口挨着，容易点错）：放在程序目录 veradroid/VeraDroid-Uninstall.sh（USB 能看到）。
# 平时在 Android 的 设置 → 设备与更新 → 卸载 VeraDroid 卸载；Android 起不来时用户用 USB 把它拷进 documents 再点（点两次）。
if [ -f "$TMP/veradroid-pw6/entries/VeraDroid-Uninstall.sh" ]; then
    cp "$TMP/veradroid-pw6/entries/VeraDroid-Uninstall.sh" "$VD/VeraDroid-Uninstall.sh" 2>/dev/null && chmod 755 "$VD/VeraDroid-Uninstall.sh" 2>/dev/null || true
fi
[ -d "$TMP/veradroid-pw6/fonts" ] && cp -a "$TMP/veradroid-pw6/fonts" "$VD/fonts"
[ -d "$TMP/veradroid-pw6/models" ] && { rm -rf "$VD/models"; cp -a "$TMP/veradroid-pw6/models" "$VD/models"; }
# 老内核用的外挂模块（kmod/<uname -r>/*.ko，boot/lib/kmod.sh 开机时加载）
[ -d "$TMP/veradroid-pw6/kmod" ] && cp -a "$TMP/veradroid-pw6/kmod" "$VD/kmod"
[ -d "$TMP/veradroid-pw6/screensaver" ] && cp -a "$TMP/veradroid-pw6/screensaver" "$VD/screensaver"
# Invoked via "sh" everywhere, but the launcher and KUAL also probe it.
chmod 755 "$VD/boot/veradroid.sh" 2>/dev/null || true
# Keep the debug SSH keys/authorized_keys across the upgrade.  The old host dir is
# moved to $BAK above; dropbear's -D path points into it.
# Never fatal: on the rc089 matrix (pw6-5201) the test saw the directory and cp then could not stat it, and under
# set -e that one optional copy failed the whole upgrade (rc=1, half-installed until the next start rolled it back).
if [ -d "$BAK/ssh" ]; then cp -r "$BAK/ssh" "$VD/ssh" 2>/dev/null || vlog "ssh keys not carried over from $BAK/ssh"; fi
# BH081-2：程序目录里还有用户自己放的设置 / 文件，整包安装把 $VD 挪成 $BAK 后要带回来，否则每次升级都丢：
#   autoupdate（=0 关闭自动更新）、network.conf（代理 / DNS，受限网络下没有它就更新不了）、debugboot、
#   screensaver/ 里的自定义屏保、apps/ 里还没装的 APK（afterboot 装好才删）、kindle-crash/ 里从书库挪出来的 Kindle 崩溃转储
#   （framework.sh 的 fw_tidy_crash；以前升级后留在 host.bak 里，书库核对报“少了文件”，legacy 同样修过）。包里有的同名文件以包为准。
for f in autoupdate channel network.conf debugboot; do
    [ -f "$BAK/$f" ] && [ ! -e "$VD/$f" ] && cp "$BAK/$f" "$VD/$f" 2>/dev/null || true
done
mkdir -p "$VD/apps"
cp "$TMP/veradroid-pw6/apks/"*.apk "$VD/apps/"
# fonts/ screensaver/ apps/ kindle-crash/ 里用户的文件（含子文件夹）带进新程序目录：以前只带屏保 / apps / kindle-crash 顶层的文件，
# fonts/ 整个留在 host.bak 里，下次安装就删了（vd_user_carry）。卸载时留下的 backup/user-files 也放回来。然后记下这个包自带哪些文件。
vlog "user files carried from $BAK: $(vd_user_carry "$BAK" "$VD" "$VD_USER_DIRS")"
vlog "user files restored from backup/user-files: $(vd_user_restore "$VD")"
vd_bundled_save "$TMP/veradroid-pw6"
# USB 打开 Kindle 盘时看到的说明：veradroid/说明.txt、veradroid/screensaver/把屏保图片放这里.txt（vd_where_notes）
vd_where_notes
# Stable identity lives outside $VD because $VD is moved to .bak on every
# install. It also survives a factory reset of /data.
if [ ! -s "$STABLE" ]; then
    # Keep full alphanumeric base-32 Kindle serial (0-9A-Za-z) and reject factory-zeroed placeholders (*000000)
    usid=$(tr -cd '0-9A-Za-z' </proc/usid 2>/dev/null | cut -c1-16)
    case "$usid" in
        ''|*000000) usid= ;;
    esac
    [ "${#usid}" -ge 12 ] || usid=
    if [ -z "$usid" ]; then
        usid=$(tr -d '-' </proc/sys/kernel/random/uuid 2>/dev/null | cut -c1-16)
    fi
    [ -n "$usid" ] && echo "$usid" > "$STABLE"
fi
if [ -s "$STABLE" ]; then
    cp "$STABLE" "$VD/device-id"
    # Android cannot see /mnt/base-us; expose the same id through /data/media,
    # which factory mode deliberately preserves.
    mkdir -p "$SYS/data/media/0/.veradroid" 2>/dev/null || true
    cp "$STABLE" "$SYS/data/media/0/.veradroid/device-id" 2>/dev/null || true
    chmod 644 "$STABLE" "$VD/device-id" "$SYS/data/media/0/.veradroid/device-id" 2>/dev/null || true
fi
vp_step install "Android 系统（约 1–3 分钟）" "书、应用和账号都保留"
show "正在安装 Android 系统（约 1–3 分钟）…"
syncer_on
vd_lipc lipc-set-prop -i com.lab126.powerd preventScreenSaver 1 2>/dev/null || true
vd_parts_rootfs_install || ui_run in "$TMP/veradroid-pw6/rootfs.tar.gz" "${rootfs_gz:-0}" "书、应用和账号都保留" ${LOWPRI:-$UNPACK_PRI} tar -xzf "$TMP/veradroid-pw6/rootfs.tar.gz" -C "$SYS/rootfs" || { syncer_off; die "解压 Android rootfs 失败（空间不足？）"; }
syncer_off
[ -x "$SYS/rootfs/system/bin/sh" ] || die "Android rootfs 不完整（缺少 /system/bin/sh）"
vd_parts_keep_pristine
vd_dalvik_decide
# Patched Android runtime for 5.17-era kernels: skip unknown zygote fds
# (ashmem/binder) in FileDescriptorTable instead of aborting.
if [ -f "$TMP/veradroid-pw6/libandroid_runtime.so" ]; then
    cp "$TMP/veradroid-pw6/libandroid_runtime.so" "$SYS/rootfs/system/lib/libandroid_runtime.so" || die "写入 libandroid_runtime 失败"
    chmod 755 "$SYS/rootfs/system/lib/libandroid_runtime.so" 2>/dev/null || true
fi
# The bundle's VeraHome must replace the copy inside the rootfs. after_boot
# only skips "already a system app", so without this the UI stays on the old
# version even after a new bundle is installed.
# First boot may happen before after_boot; create the reader download dirs here
# so WeRead does not sit on "downloading" with an unwritable Android/data.
for d in Android Android/data Android/obb WeRead Download; do
    mkdir -p "$SYS/rootfs/data/media/0/$d" 2>/dev/null || true
    chmod 777 "$SYS/rootfs/data/media/0/$d" 2>/dev/null || true
done
# 0.46–0.70 的 VeraHome 是 OTA 装进 /data/app 的更新版（versionCode 47–54），会盖住包里的系统版。
# 往前发（roll-forward）要换回包里的 VeraHome：删掉更新版的 apk 目录（它的设置在 /data/media/0/.vdhome，不受影响）。
# 只删比包里旧的：2.0.x 的 VeraHome 也在线单独更新（商店 / 自动更新装进 /data/app），往往比系统包里带的新。以前不管新旧一律删，
# 每次更新系统包桌面就被退回包里的旧版，新手引导重新弹出、设置被当成小白模式（2026-12-09 反馈 #112 PW6 2.0.76 桌面变 2.0.37、
# #113 KT6、#114）。版本号：数据区那份从 packages.xml 读，包里的从 apks/VeraHome.vc 读（发布脚本写的）；包里没有 .vc
# （旧包）时只删 versionCode < 100 的（上面说的 0.46–0.70 那批）。
# 两个文件都可能没有（全新安装没有 packages.xml、旧包没有 .vc）：先判断再读，读失败也不能让 set -e 把安装器停掉
vh_vc_data=; vh_vc_bundle=
if [ -f "$SYS/data/system/packages.xml" ]; then
    vh_vc_data=$(sed -n '/<package name="com.veradroid.home" codePath="\/data\/app\//{s/.* version="\([0-9]*\)".*/\1/p;q}' "$SYS/data/system/packages.xml" 2>/dev/null || true)
fi
if [ -f "$TMP/veradroid-pw6/apks/VeraHome.vc" ]; then
    vh_vc_bundle=$(tr -dc '0-9' < "$TMP/veradroid-pw6/apks/VeraHome.vc" 2>/dev/null || true)
fi
vh_keep=0
# 不用 “[ … ] && vh_keep=1”：条件不成立时那一行返回 1，set -e 会把整个安装器停掉（模拟器实测：版本相同时安装直接退出）
case "$vh_vc_data" in ''|*[!0-9]*) ;; *)
    if [ -n "$vh_vc_bundle" ]; then
        if [ "$vh_vc_data" -gt "$vh_vc_bundle" ]; then vh_keep=1; fi
    else
        if [ "$vh_vc_data" -ge 100 ]; then vh_keep=1; fi
    fi ;;
esac
if [ "$vh_keep" = 1 ]; then
    vlog "VeraHome: keeping the updated copy in /data/app (versionCode $vh_vc_data, bundle ${vh_vc_bundle:-unknown})"
else
for vh in "$SYS"/data/app/com.veradroid.home-*; do
    [ -d "$vh" ] || continue
    guard_rm "$vh"; rm -rf "$vh" 2>/dev/null && vlog "removed updated VeraHome $vh (versionCode ${vh_vc_data:-?}, bundle ${vh_vc_bundle:-unknown})"
done
fi
# 输入法同理：系统镜像里带的是很早的 VeraIME 0.2（没有“长按 123 出符号键盘”），after_boot 看到“已安装”就跳过，
# 包里新的输入法永远装不上（更新日志写了有、用户长按 123 还是数字键盘）。安装时直接换掉系统里的那份。
if [ -f "$TMP/veradroid-pw6/apks/VeraIME.apk" ]; then
    for vi in "$SYS"/data/app/com.veradroid.ime-*; do
        [ -d "$vi" ] || continue
        guard_rm "$vi"; rm -rf "$vi" 2>/dev/null && vlog "removed updated VeraIME $vi"
    done
    VI="$SYS/rootfs/system/app/VeraIME"
    mkdir -p "$VI"
    # 包里的就是系统镜像里那一份（同一次编译，镜像里带预编译的 odex）：不用换，odex 留着，第一次开机就不用再编译它
    if cmp -s "$TMP/veradroid-pw6/apks/VeraIME.apk" "$VI/VeraIME.apk" && [ -d "$VI/oat" ]; then vlog "VeraIME: image copy is the bundle's, odex kept"
    else
        cp "$TMP/veradroid-pw6/apks/VeraIME.apk" "$VI/VeraIME.apk" || die "写入 VeraIME 失败"
        chmod 644 "$VI/VeraIME.apk" 2>/dev/null || true
        rm -rf "$VI/oat" 2>/dev/null || true
    fi
fi
if [ -f "$TMP/veradroid-pw6/apks/VeraHome.apk" ]; then
    VH="$SYS/rootfs/system/priv-app/VeraHome"
    mkdir -p "$VH"
    if cmp -s "$TMP/veradroid-pw6/apks/VeraHome.apk" "$VH/VeraHome.apk" && [ -d "$VH/oat" ]; then vlog "VeraHome: image copy is the bundle's, odex kept"
    else
        cp "$TMP/veradroid-pw6/apks/VeraHome.apk" "$VH/VeraHome.apk" || die "写入 VeraHome 失败"
        chmod 644 "$VH/VeraHome.apk" 2>/dev/null || true
        rm -rf "$VH/oat" 2>/dev/null || true
    fi
fi
# Keep existing data; a fresh machine gets the directories init needs.
# Factory reset mode: keep /data/media (Books, fonts, token), discard all Android
# app/system state. This is the reliable path for a machine that has been through
# several failed installs.
if [ "${VD_FACTORY:-0}" = "1" ]; then
    echo "全新安装：清理 Android 数据，保留 media..."
    for p in data/data data/system data/app data/dalvik-cache data/resource-cache              data/misc data/property data/user data/user_de data/local/tmp; do
        guard_rm "$SYS/$p"
        rm -rf "$SYS/$p" 2>/dev/null || true
    done
fi
mkdir -p "$SYS/data/data" "$SYS/data/system" "$SYS/data/local/tmp" "$SYS/data/media/0"
# Android's system_server must own /data, /data/system and /data/data.
# Fresh installs previously left them root:root, so Settings could not write its user state.
chown 1000:1000 "$SYS/data" "$SYS/data/system" "$SYS/data/data" 2>/dev/null || true
chmod 0771 "$SYS/data" "$SYS/data/data" 2>/dev/null || true
chmod 0770 "$SYS/data/system" 2>/dev/null || true
chown 2000:2000 "$SYS/data/local/tmp" 2>/dev/null || true
chmod 0771 "$SYS/data/local/tmp" 2>/dev/null || true
chown 1023:1023 "$SYS/data/media" 2>/dev/null || true
chmod 0770 "$SYS/data/media" 2>/dev/null || true
chmod 0777 "$SYS/data/media/0" 2>/dev/null || true
# A stale MediaProvider database from a previous Android image can crash on first boot.
# This only clears the media index; books and personal files are untouched.
rm -rf "$SYS/data/data/com.android.providers.media/databases" 2>/dev/null || true
rm -rf "$SYS/data/data/com.android.providers.media/files" 2>/dev/null || true
# System apps can also have stale settings databases after switching Android images.
# These are settings only; books, apps and account data are not touched.
for pkg in com.android.settings com.android.systemui com.android.providers.media; do
    rm -rf "$SYS/data/data/$pkg" 2>/dev/null || true
done
# SettingsProvider owns hide_error_dialogs and other global switches. Keep it
# across normal upgrades; deleting it makes the media crash dialog return.

# Settings is intentionally excluded from the product (packages/apps/Android.mk).
# An old Settings.apk left in the rootfs provides FallbackHome/CryptKeeper and steals
# the HOME intent on a fresh user. Remove it completely; SettingsProvider stays.
rm -rf "$SYS/rootfs/system/priv-app/Settings" 2>/dev/null || true
rm -rf "$SYS/rootfs/system/app/Settings" 2>/dev/null || true
# A stale dalvik-cache can contain a dex for a different Settings.apk. ART then
# ignores the matching system odex and ClassNotFound for CryptKeeper. Clearing it
# only forces recompilation; apps and books are untouched.
# Only when the image changed (vd_dalvik_decide): otherwise every update recompiled every app.
vd_dalvik_clean
rm -rf "$SYS/data/resource-cache" 2>/dev/null || true
# Stale user/settings state from a previous Android image can crash Settings even
# after app data is cleared. Books, /data/media, and the device token are preserved.
# Never delete a valid user 0: that makes FallbackHome launch Settings.CryptKeeper,
# whose class is not present in this stripped Settings APK. If the user directory is
# absent, let system_server recreate it from scratch instead of keeping half state.
if [ ! -d "$SYS/data/system/users/0" ]; then
    rm -rf "$SYS/data/system/users" 2>/dev/null || true
fi
# android_id (Settings.Secure.ANDROID_ID) of a seeded user 0. The seed in the bundle (user0/settings_secure.xml) carries
# one fixed value, so every install had the same id: a privacy leak, and apps that bind accounts / licences to it
# treated all VeraDroid Kindles as one device. A user 0 seeded here gets a fresh random 64-bit id, once: this only runs
# when users/0.xml does not exist yet (new install, uninstall + install, factory reset), so an upgrade keeps the id the
# installed system already has (changing it would sign users out of apps). If no random source works the line is
# dropped and SettingsProvider generates one itself on first boot (Android 7.1 does that for a missing android_id).
# BEGIN vd_seed_android_id
vd_seed_android_id() {   # $1 = settings_secure.xml of the freshly seeded user 0
    [ -f "$1" ] || return 0
    _aid=$(od -An -tx1 -N8 /dev/urandom 2>/dev/null | tr -d ' \n')
    [ ${#_aid} = 16 ] || _aid=$(hexdump -n 8 -e '8/1 "%02x"' /dev/urandom 2>/dev/null)
    case "$_aid" in ????????????????) ;; *) _aid= ;; esac
    case "$_aid" in *[!0-9a-f]*|0000000000000000) _aid= ;; esac
    if [ -n "$_aid" ]; then
        sed "s/\(name=\"android_id\" value=\"\)[0-9a-fA-F]*\"/\1$_aid\"/" "$1" > "$1.aid"
    else
        sed '/name="android_id"/d' "$1" > "$1.aid"
    fi
    [ -s "$1.aid" ] && cat "$1.aid" > "$1"   # cat, not mv: keeps the seed file's mode
    rm -f "$1.aid"
}
# END vd_seed_android_id
if [ "${VD_FACTORY:-0}" != "1" ] && [ ! -f "$SYS/data/system/users/0.xml" ]; then
    mkdir -p "$SYS/data/system/users"
    cp -a "$TMP/veradroid-pw6/user0.xml" "$SYS/data/system/users/0.xml" 2>/dev/null || true
    cp -a "$TMP/veradroid-pw6/user0/." "$SYS/data/system/users/0/" 2>/dev/null || true
    vd_seed_android_id "$SYS/data/system/users/0/settings_secure.xml"
    # 界面语言（docs/i18n.md）：全新安装时 Android 跟 Kindle 的语言（vp_lang：没选过就看 Kindle 的 locale），桌面“跟随系统”就是这个；中文不动种子里的 zh-CN
    case "$(vp_lang)" in en) _vl=en-US ;; ja) _vl=ja-JP ;; *) _vl= ;; esac
    if [ -n "$_vl" ]; then
        sed "s/\(name=\"system_locales\" value=\"\)[^\"]*\"/\1$_vl\"/" "$SYS/data/system/users/0/settings_system.xml" > "$SYS/data/system/users/0/settings_system.xml.vl" 2>/dev/null &&
            [ -s "$SYS/data/system/users/0/settings_system.xml.vl" ] && cat "$SYS/data/system/users/0/settings_system.xml.vl" > "$SYS/data/system/users/0/settings_system.xml"
        rm -f "$SYS/data/system/users/0/settings_system.xml.vl"
        mkdir -p "$SYS/data/property" && [ ! -e "$SYS/data/property/persist.sys.locale" ] && printf '%s' "$_vl" > "$SYS/data/property/persist.sys.locale" && chmod 600 "$SYS/data/property/persist.sys.locale"
        vlog "language: Kindle locale -> Android $_vl" 2>/dev/null || true
    fi
    chown -R 1000:1000 "$SYS/data/system/users" 2>/dev/null || true
fi
# Only a factory install may discard PackageManager state. A normal KPM/OTA
# upgrade must keep installed apps and their package records.
if [ "${VD_FACTORY:-0}" = "1" ]; then
    rm -f "$SYS/data/system/packages.xml" "$SYS/data/system/packages.list" 2>/dev/null || true
fi

[ -n "$ver" ] && echo "$ver" > "$VERSION_FILE"
[ -n "$ver" ] && echo "$ver" > "$VD/version"
sync; rm -f "$INCOMPLETE"
vd_phase done      # 文件都换好了：从这里起 veradroid.sh（包括下面自己启动的那次）不用再等
# Native Kindle library entry: a .sh with # Name/# Icon is indexed as a book.
DOCS=/mnt/base-us/documents
[ -d "$DOCS" ] || DOCS=/mnt/us/documents
# Restore only missing documents from the pre-install backup.
# BH081-4：旧版留下的 veradroid-documents-backup.tgz 只恢复一次。以前每次安装 / 自动更新都从这份旧备份
# “补回缺失的书”，用户后来自己删掉的书每次更新都会复活。恢复过一次就改名保留（不删除，用户还能手动找回）。
if [ -f /mnt/base-us/veradroid/backup/documents-backup.tgz ]; then
    restore_missing /mnt/base-us/veradroid/backup/documents-backup.tgz "$DOCS"
    mv /mnt/base-us/veradroid/backup/documents-backup.tgz /mnt/base-us/veradroid/backup/documents-backup.restored-$stamp.tgz 2>/dev/null || true
    vlog "legacy documents backup restored once, renamed to documents-backup.restored-$stamp.tgz"
fi
restore_missing "$USER_SAFE" /mnt/us
# 0.96 及以前的数据清空事故（PackageManager 删用户 0 时穿过 KindleLibrary 的 bind 清空 documents）会把别人的书库入口一起删掉：
# KUAL 的 *.kual、KOReader 等的 *.sh 都放在 documents 里，程序本体（/mnt/us/koreader、/mnt/us/extensions）不在那里，没事。
# 这次的备份是事故之后才做的，里面也没有这些入口；事故前那次安装的备份被“有已删除文件的旧备份”规则留着。
# 每台设备只做一次：从所有安装前备份里，只把 documents 顶层、现在不在的第三方入口（*.kual / *.sh，不含我们自己的）放回去。
LR_MARK=/mnt/base-us/veradroid/state/launchers-restored
if [ ! -f "$LR_MARK" ]; then
    for b in $(ls -t /mnt/base-us/veradroid/backup/user-backup-*.tgz /mnt/base-us/veradroid/backup/documents-backup*.tgz 2>/dev/null) $(ls -t /mnt/base-us/veradroid-user-backup-*.tgz /mnt/base-us/veradroid-documents-backup*.tgz 2>/dev/null); do   # root-legacy: 用户改过名留在根目录的备份
        [ "$b" = "$USER_SAFE" ] && continue
        lr="$TMP/launchers.list"; : > "$lr" 2>/dev/null || break
        tar -tzf "$b" 2>/dev/null | grep -E '^(\./)?documents/[^/]+\.(kual|sh)$' | while IFS= read -r f; do
            p=${f#./}
            is_installer_path "$p" && continue
            case "${p#documents/}" in VeraDroid*) continue ;; esac
            [ -e "/mnt/us/$p" ] || [ -L "/mnt/us/$p" ] || printf '%s\n' "$f" >> "$lr"
        done
        if [ -s "$lr" ]; then
            tar -xzkf "$b" -C /mnt/us -T "$lr" 2>/dev/null || true
            vlog "launchers restored from $b: $(tr '\n' ' ' < "$lr")"
            while IFS= read -r f; do vd_lipc lipc-set-prop com.lab126.scanner reScanFile "/mnt/us/${f#./}" 2>/dev/null || true; done < "$lr"
        fi
    done
    date > "$LR_MARK" 2>/dev/null || true
fi
if [ -f /mnt/base-us/veradroid/backup/cc.db.$stamp ] && [ ! -f /var/local/cc.db ]; then
    cp -a /mnt/base-us/veradroid/backup/cc.db.$stamp /var/local/cc.db 2>/dev/null || true
fi
# 卸载入口只在用户为了卸载自己拷进 documents 时才会在书库里：重新安装 / 更新以后它没用了（还会排在启动入口前面），拿掉。
# BEGIN vd_retire_uninstall_entry
# 只认我们自己放的那一个：固定文件名 documents/VeraDroid-Uninstall.sh（历来只用过这一个名字），普通文件（不是链接），
# 头里是我们的标题，内容指向我们的程序目录。用户别的文件、同名但内容不是我们的文件一律不动。
vd_retire_uninstall_entry() {
    for d in /mnt/us/documents /mnt/base-us/documents; do
        f=$d/VeraDroid-Uninstall.sh
        [ -f "$f" ] && [ ! -L "$f" ] || continue
        grep -q '^# Name: VeraDroid 卸载$' "$f" 2>/dev/null && grep -q '^VD=/mnt/base-us/veradroid$' "$f" 2>/dev/null || continue
        rm -f "$f" 2>/dev/null || continue
        for s in "$d/VeraDroid-Uninstall.sh.sdr" "$d/VeraDroid-Uninstall.sdr"; do [ -d "$s" ] && [ ! -L "$s" ] && rm -rf "$s" 2>/dev/null; done
        command -v vlog >/dev/null 2>&1 && vlog "library: removed the old uninstall entry $f"
        RETIRED=1
    done
    return 0
}
# END vd_retire_uninstall_entry
RETIRED=
vd_retire_uninstall_entry
[ -n "$RETIRED" ] && vd_lipc lipc-set-prop com.lab126.scanner reScanFile /mnt/us/documents/VeraDroid-Uninstall.sh 2>/dev/null || true
if [ -f "$TMP/veradroid-pw6/VeraDroid-Launch.sh" ]; then
    # Kindle's home library may use either mount; put the launcher in both so
    # returning to Kindle always finds a "VeraDroid 启动" entry.
    # 先在临时文件准备好最终带 trap '' PIPE 的启动入口；内容一致时不重复覆写，避免 Kindle sh_integration 重启后丢条目
    _vl_out="$TMP/vd-launch-ready.sh"
    sed 's/^# Name: .*/# Name: VeraDroid 启动/' "$TMP/veradroid-pw6/VeraDroid-Launch.sh" > "$_vl_out" 2>/dev/null || true
    if [ -s "$_vl_out" ] && ! grep -q "trap '' PIPE" "$_vl_out" 2>/dev/null; then
        awk 'f==0 && !/^#/ {print "trap '\'''\'' PIPE"; f=1} {print}' "$_vl_out" > "$_vl_out.2" 2>/dev/null && mv "$_vl_out.2" "$_vl_out"
    fi
    # 入口文件 documents/VeraDroid.sh（ASCII 文件名，#148），旧名字“VeraDroid 启动.sh”的换掉：见 vd_write_launch_entry
    _vl_d=$DOCS; [ -d /mnt/us/documents ] && _vl_d=/mnt/us/documents
    _we_scan=; _we_retired=
    vd_write_launch_entry "$_vl_out" "$_vl_d" || { [ "$_vl_d" != "$DOCS" ] && vd_write_launch_entry "$_vl_out" "$DOCS"; } || true
    if [ -n "$_we_scan" ]; then
        sync 2>/dev/null || true
        vd_lipc lipc-set-prop com.lab126.scanner reScanFile /mnt/us/documents/VeraDroid.sh 2>/dev/null || true
        sleep 2
    fi
    # 旧入口删掉后让书库把它的条目拿掉（同上面的卸载入口）
    [ -n "$_we_retired" ] && vd_lipc lipc-set-prop com.lab126.scanner reScanFile "$_we_old" 2>/dev/null || true
    rm -f "$_vl_out" "$_vl_out.2" 2>/dev/null || true
fi
# KUAL is an alternative for jailbreaks that do not index .sh books (e.g. 5.18/5.19.5 without scriptlet hotfix).
_kual_src=
if [ -d "$TMP/veradroid-pw6/kual" ]; then _kual_src="$TMP/veradroid-pw6/kual"
elif [ -d "$VD/kual" ]; then _kual_src="$VD/kual"; fi
if [ -n "$_kual_src" ]; then
    for _kd in /mnt/us/extensions/VeraDroid /mnt/base-us/extensions/VeraDroid; do
        [ -d "${_kd%/VeraDroid}" ] || [ "$_kd" = /mnt/us/extensions/VeraDroid ] || continue
        mkdir -p "$_kd" 2>/dev/null || continue
        cp -a "$_kual_src/." "$_kd/" 2>/dev/null || true
        chmod 755 "$_kd/start.sh" "$_kd/install.sh" "$_kd/restore-entry.sh" "$_kd/reclaim.sh" "$_kd/stop.sh" "$_kd/uninstall.sh" 2>/dev/null || true
        break
    done
fi
# BH081-1：自动更新（VD_NO_START=1）时用户正在用 Kindle（Android 冻结或没开）：装完不要把 Android 弹到前台。
vlog "progress: $VP_REF screen refreshes during the install (mode $VP_MODE)"
vp_status "state=done" "result=ok" "ver=${ver:-}" "label=已更新到 ${ver:-}"
if [ "${VD_NO_START:-0}" = 1 ]; then
    vp_progress 100 "完成：VeraDroid ${ver:-}" "下次点“VeraDroid 启动”时生效" force
    show "更新完成：下次点“VeraDroid 启动”时生效"
else
    vp_step boot "VeraDroid ${ver:-}" "第一次开机要优化应用，可能要几分钟；接下来是开机画面"
    show "正在启动 VeraDroid…"
    rm -f /tmp/vd-progress.on
    vd_start_android
fi
# A 3G loop image cannot hold every historical backup. Keep only the newest
# host/rootfs backup on loop-backed installs; clean up after the new boot starts.
if [ "$LOOP" = 1 ]; then
    for pat in rootfs.bak.* host.bak.*; do
        for old in $(ls -dt "$SYS"/$pat 2>/dev/null | tail -n +2); do
            # Android 已经启动：下面有挂载就跳过（不 die，安装已经完成），绝不穿过挂载删
            if mounts_under "$old" 1; then vlog "skip rm -rf $old: mounts under it"; continue; fi
            vd_data_rescue "$old"
            rm -rf "$old" 2>/dev/null || true
        done
    done
fi
# The native library should show one VeraDroid launcher, not installer + launcher.
# Delete only the known installer names, never the launch entry (documents/VeraDroid.sh once it holds the launcher, see vd_write_launch_entry).
remove_installer_later
remove_offline_package
echo
# 只列真的存在的备份：全新安装（或空间不够、旧系统被删掉）时没有备份，以前也照样打印两个不存在的路径
bak_list=; for b in "$BAK" "$SYS/rootfs.bak.$stamp"; do [ -e "$b" ] && bak_list="$bak_list $b"; done
if [ -n "$bak_list" ]; then
    echo "完成。旧版本已备份到："
    for b in $bak_list; do echo "  $b"; done
    echo "如果启动失败，可以用 SSH 执行 stop.sh，再把备份移回来。"
else
    echo "完成。"
fi
echo "提示：如果 Kindle 书库不显示“VeraDroid 启动”（常见于 5.18/5.19.5 未启用 scriptlet），"
echo "可直接打开 KUAL → VeraDroid → 启动 VeraDroid 一键进入，无需再通过 SSH 启动。"
