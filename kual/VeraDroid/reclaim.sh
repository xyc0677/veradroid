#!/bin/sh
# Name: VeraDroid 清理残留空间
# Author: ajie / wenjin.jp
# 卸载或重装以后分区空间没放出来、重装又多占了 2 GB 时用：放进 Kindle 的 documents 点一下（也在 KUAL → VeraDroid 里）。
# 不联网。只清 VeraDroid 自己留下的没用的东西：被删掉但还被 loop 抓着的系统盘镜像、旧的 pre-ext4 目录、半截安装的残留、
# 没装 VeraDroid 时留下的系统部分；没装 VeraDroid、只剩一个系统盘镜像时：里面没有书就删掉，有书就缩到刚好放得下。
# 不动：Kindle 的书和 documents、veradroid/backup 里的备份（media-keep、user-backup、KEEP 等）、Android 里的书和应用数据。
# 屏幕上显示清理前后的可用空间，详细过程写在 veradroid/logs/reclaim.log。
{
trap '' PIPE
PATH=/usr/bin:/bin:/usr/sbin:/sbin:$PATH; export PATH
screen() { # 多行文字整屏显示：fbink + Kindle 自带中文字体，没有就逐行 eips（只显示 ASCII）
    eips -c >/dev/null 2>&1 || true
    ft=; for c in /usr/java/lib/fonts/STHeitiMedium.ttf /usr/java/lib/fonts/STSongMedium.ttf /usr/java/lib/fonts/MYingHeiSMedium.ttf; do [ -f "$c" ] && ft=$c && break; done
    txt=$(printf '%s\n' "$@")
    w=$(cut -d, -f1 /sys/class/graphics/fb0/virtual_size 2>/dev/null); px=$((${w:-0} / 40)); [ "$px" -ge 24 ] 2>/dev/null || px=24
    if [ -n "$ft" ]; then
        for fb in "$(command -v fbink 2>/dev/null)" /mnt/base-us/veradroid/bin/fbink /var/local/kmc/bin/fbink /mnt/us/libkh/bin/fbink /mnt/us/koreader/fbink; do
            [ -n "$fb" ] && [ -x "$fb" ] && "$fb" -e >/dev/null 2>&1 || continue
            if fe=$("$fb" -q -c -t regular="$ft",px=$px,top=40,left=30,right=30 "$txt" 2>&1 >/dev/null); then
                case "$fe" in *Unidentified*|*SEND_UPDATE*|*rror*|*ailed*) eips -c >/dev/null 2>&1 || true ;; *) return 0 ;; esac
            fi
        done
    fi
    r=1; printf '%s\n' "${EN:-$txt}" | tr '|!' '\n.' | while IFS= read -r l; do case "$l" in -*) l=" $l" ;; esac; eips 1 $r "$l" >/dev/null 2>&1 || true; r=$((r + 2)); done   # 行首的 - 会被 eips 当成参数（行号印到左上角），! 没有字形、后面的字也不画
}
[ "$(id -u 2>/dev/null)" = 0 ] || { EN="VeraDroid reclaim: root needed."; screen "VeraDroid 清理残留空间" "需要 root 权限，请确认越狱已生效。"; sleep 8; exit 1; }
mkdir -p /mnt/base-us/veradroid/logs 2>/dev/null || true
RL=/tmp/vd-reclaim.lock
if ! mkdir "$RL" 2>/dev/null; then
    if kill -0 "$(cat "$RL/pid" 2>/dev/null)" 2>/dev/null; then echo "reclaim already running"; exit 0; fi
    rm -rf "$RL"; mkdir "$RL" 2>/dev/null || exit 1
fi
echo $$ > "$RL/pid"; trap 'rm -rf "$RL"' EXIT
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
EN="VeraDroid reclaim: working..."; screen "VeraDroid 清理残留空间" "-------------------------------" "正在检查并清理残留空间，请稍候…"
vd_reclaim full > /tmp/vd-reclaim.out 2>&1
FB=$(vdr_free_kb)
LAST=$(tail -n 6 /tmp/vd-reclaim.out | sed 's/^reclaim: //')
echo "$LAST"
if [ "${VDR_FREED_MB:-0}" -gt 0 ] 2>/dev/null; then
    EN="VeraDroid reclaim: freed ${VDR_FREED_MB} MB.|Free space now: $((FB / 1024)) MB."
    screen "VeraDroid 清理残留空间" "-------------------------------" "已清理，释放了 ${VDR_FREED_MB} MB。" "Kindle 现在可用空间：$((FB / 1024)) MB。" "" "备份和书都没有动。详情：veradroid/logs/reclaim.log"
else
    EN="VeraDroid reclaim: nothing to free.|Free space: $((FB / 1024)) MB."
    screen "VeraDroid 清理残留空间" "-------------------------------" "没有发现可以清理的残留。" "Kindle 现在可用空间：$((FB / 1024)) MB。" "" "如果空间还是不对：重启 Kindle 一次再点本脚本，" "仍然不对请把 veradroid/logs/reclaim.log 发给我们。"
fi
rm -f /tmp/vd-reclaim.out
sleep 10
lipc-set-prop com.lab126.scanner doFullScan 1 >/dev/null 2>&1 || true
exit 0
}
