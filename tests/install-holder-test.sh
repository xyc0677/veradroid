#!/bin/sh
# S21 / #447：安装器在报代码 32（“系统盘还在被上次的进程占用”）之前先自己清理旧一轮的占用者（vd_sys_reclaim）。
#  静态：bootstrap.sh 和 bootstrap-legacy.sh 的 vd_sys_reclaim 块一字不差；块里不用 pgrep / pkill / fuser / lsof；
#        loop_mount 摘不掉 loop 时先 vd_sys_reclaim，清理后还不行才 die（之前再 scan 一遍把占用者写进日志）；两个安装器 sh -n 通过
#  实跑（Linux root，有 losetup / mke2fs 才跑）：小镜像挂到 loop 上，起几个占着它的进程，再延迟卸载（= 旧版退出留下的样子），然后：
#   1 只有 VeraDroid 的占用者（命令行带 veradroid）：被结束，loop 摘掉
#   2 占用者是调用者的祖先（桌面里点的更新：命令监听是安装器的祖先）：祖先被结束，调用者自己活着，loop 摘掉
#   4 只剩别的挂载命名空间里还挂着（Android 容器那边，什么文件都没开着）：那边的进程被结束，loop 摘掉
#   5 盘上的交换文件、盘已延迟卸载（哪个进程里都没有，IHT_SWAP=1 才跑）：再挂一次 loop 关掉它，loop 摘掉
#   3 还有 Kindle 的占用者：VeraDroid 的被结束，Kindle 的不动（日志写 “kindle process, not touched”），loop 摘不掉；scan 只记不动
# 实跑用的镜像叫 ihtest-sys.img：清理按镜像文件名找 loop，用真名字会连机器上真的系统盘一起清（在装着 VeraDroid 的模拟器上跑过、把它停了）。
# 用法：sh tests/install-holder-test.sh [要测的 sh]   全过返回 0（没有 root / loop 时实跑部分跳过）
cd "$(dirname "$0")/.." || exit 2
SH=${1:-sh}
R=$(pwd)
fails=0
ok() { echo "  ok   $*"; }
bad() { echo "  FAIL $*"; fails=$((fails + 1)); }
B=cloud/static/bootstrap.sh; BL=cloud/static/bootstrap-legacy.sh
blk() { sed -n '/^# BEGIN vd_sys_reclaim/,/^# END vd_sys_reclaim/p' "$1"; }

echo "== static"
[ -n "$(blk $B)" ] || bad "no vd_sys_reclaim block in $B"
if [ "$(blk $B)" = "$(blk $BL)" ]; then ok "vd_sys_reclaim identical in bootstrap.sh and bootstrap-legacy.sh"; else bad "vd_sys_reclaim differs between $B and $BL"; fi
if blk $B | grep -v '^[[:space:]]*#' | grep -qE '\b(pgrep|pkill|fuser|lsof)\b'; then bad "block uses pgrep/pkill/fuser/lsof"; else ok "no pgrep/pkill/fuser/lsof"; fi
for f in $B $BL; do
    lm=$(sed -n '/^loop_mount() {/,/^}/p' "$f")
    r=$(printf '%s\n' "$lm" | grep -n 'vd_sys_reclaim "${1##\*/}" "$2" vlog$' | head -n 1 | cut -d: -f1)
    s=$(printf '%s\n' "$lm" | grep -n 'vd_sys_reclaim "${1##\*/}" "$2" vlog scan' | head -n 1 | cut -d: -f1)
    d=$(printf '%s\n' "$lm" | grep -n 'die "系统盘还在被上次的进程占用' | head -n 1 | cut -d: -f1)
    if [ -n "$r" ] && [ -n "$s" ] && [ -n "$d" ] && [ "$r" -lt "$s" ] && [ "$s" -lt "$d" ]; then ok "$f: loop_mount reclaims, then scans, then dies (code 32)"
    else bad "$f: loop_mount order reclaim=$r scan=$s die=$d"; fi
    $SH -n "$f" && ok "$f: $SH -n" || bad "$f: $SH -n"
done

echo "== live"
if [ "$(id -u)" != 0 ] || ! command -v losetup >/dev/null 2>&1 || ! command -v mke2fs >/dev/null 2>&1 || [ "$(uname -s)" != Linux ]; then
    echo "  skip (needs Linux root with losetup / mke2fs)"
else
    T=$(mktemp -d /tmp/iht.XXXXXX) || exit 2
    T=$(cd "$T" && pwd -P)   # Kindle 上 /tmp 是指向 /var/tmp 的链接，loop 的 backing_file 写的是真实路径
    KIDS=
    cleanup() {
        for k in $KIDS; do kill -KILL "$k" 2>/dev/null; done
        for m in $(awk -v d="$T" 'index($2, d) == 1 { print $2 }' /proc/mounts); do umount -l "$m" 2>/dev/null; done
        for b in /sys/block/loop*/loop/backing_file; do
            case "$(cat "$b" 2>/dev/null)" in "$T"/*) d=${b%/loop/backing_file}; losetup -d "/dev/${d##*/}" 2>/dev/null ;; esac
        done
        rm -rf "$T"
    }
    trap cleanup EXIT
    blk $B > "$T/blk.sh"
    printf '#!/bin/sh\nset -eu\nvlog() { echo "$*" >> "%s/log"; }\n. "%s/blk.sh"\nvd_sys_reclaim ihtest-sys.img "%s/sys" vlog ${1:-}\necho "runner $$ alive" >> "%s/log"\n' "$T" "$T" "$T" "$T" > "$T/runner.sh"
    mk() { # 建镜像、挂上
        rm -f "$T/ihtest-sys.img" "$T/log"; mkdir -p "$T/sys"
        dd if=/dev/zero of="$T/ihtest-sys.img" bs=1M count=8 2>/dev/null
        mke2fs -q -F "$T/ihtest-sys.img" >/dev/null 2>&1
        mount -o loop "$T/ihtest-sys.img" "$T/sys" || { bad "mount failed"; return 1; }
        : > "$T/sys/veradroid.log"; : > "$T/sys/kindle.dat"
    }
    loops() { for b in /sys/block/loop*/loop/backing_file; do case "$(cat "$b" 2>/dev/null)" in "$T"/ihtest-sys.img*) echo x ;; esac; done; }
    # VeraDroid 的占用者：命令行带 veradroid，fd 3 开着盘上的 veradroid.log；sleep 不继承 fd 3
    vdhold() { sh -c "exec 3>>$T/sys/veradroid.log; while :; do sleep 1 3>&-; done" & KIDS="$KIDS $!"; VP=$!; }
    kdhold() { sh -c "exec 3<$T/sys/kindle.dat; while :; do sleep 1 3>&-; done" & KIDS="$KIDS $!"; KP=$!; }

    echo "-- 1 veradroid holder only"
    if mk; then
        vdhold; sleep 1; umount -l "$T/sys"
        [ -n "$(loops)" ] && ok "precondition: loop still attached after lazy umount" || bad "precondition: loop already gone"
        $SH "$T/runner.sh"
        sleep 1
        [ -d /proc/$VP ] && bad "veradroid holder still alive" || ok "veradroid holder stopped"
        [ -z "$(loops)" ] && ok "loop released" || { bad "loop still attached"; cat "$T/log"; }
        grep -q "pid $VP (sh: sh -c exec 3>>.*) holds it via fd/[0-9]*: veradroid process, stopped" "$T/log" && ok "log names the holder" || { bad "log"; cat "$T/log"; }
    fi

    echo "-- 2 holder is the caller's ancestor"
    if mk; then
        sh -c "exec 3>>$T/sys/veradroid.log; $SH $T/runner.sh 3>&-; while :; do sleep 1 3>&-; done" & AP=$!; KIDS="$KIDS $AP"
        sleep 1; umount -l "$T/sys"
        for i in 1 2 3 4 5 6 7 8 9 10; do grep -q "runner .* alive" "$T/log" 2>/dev/null && break; sleep 1; done
        grep -q "runner .* alive" "$T/log" && ok "caller itself not killed" || { bad "caller did not finish"; cat "$T/log"; }
        grep -q "(installer's ancestor), stopped" "$T/log" && ok "ancestor holder stopped" || { bad "ancestor not reported"; cat "$T/log"; }
        sleep 1
        [ -d /proc/$AP ] && bad "ancestor still alive" || ok "ancestor gone"
        [ -z "$(loops)" ] && ok "loop released" || bad "loop still attached"
    fi

    echo "-- 3 kindle holder is left alone"
    if mk; then
        vdhold; kdhold; sleep 1; umount -l "$T/sys"
        $SH "$T/runner.sh"
        sleep 1
        [ -d /proc/$VP ] && bad "veradroid holder still alive" || ok "veradroid holder stopped"
        [ -d /proc/$KP ] && ok "kindle holder untouched" || bad "kindle holder killed"
        grep -q "pid $KP .*kindle process, not touched" "$T/log" && ok "kindle holder logged" || { bad "kindle holder not logged"; cat "$T/log"; }
        [ -n "$(loops)" ] && ok "loop stays (kindle still holds it)" || bad "loop released while held"
        : > "$T/log"; $SH "$T/runner.sh" scan
        [ -d /proc/$KP ] && grep -q "pid $KP .*kindle process, not touched" "$T/log" && ok "scan only logs" || bad "scan"
        grep -q "unmounted\|done, loops left" "$T/log" && bad "scan changed something" || ok "scan did not unmount / detach"
        kill -KILL "$KP" 2>/dev/null; sleep 1
        $SH "$T/runner.sh"
        [ -z "$(loops)" ] && ok "loop released once the kindle holder is gone" || bad "loop still attached"
    fi

    echo "-- 4 only another mount namespace still has it mounted (Android side, nothing open)"
    if ! command -v unshare >/dev/null 2>&1; then echo "  skip (no unshare)"
    elif mk; then
        unshare -m sh -c "while :; do sleep 1; done" & NP=$!; KIDS="$KIDS $NP"
        sleep 1; umount -l "$T/sys"
        [ -n "$(loops)" ] && ok "precondition: loop held by the other namespace" || bad "precondition"
        $SH "$T/runner.sh"
        sleep 1
        grep -q "pid $NP .*holds it via mountns: veradroid process, stopped" "$T/log" && ok "namespace holder found and stopped" || { bad "namespace holder"; cat "$T/log"; }
        [ -z "$(loops)" ] && ok "loop released" || bad "loop still attached"
    fi

    # 会在这台机器上临时加一块 1 MB 交换区：只在 IHT_SWAP=1 时跑（Kindle 模拟器上跑过）
    echo "-- 5 a swap file on the disk, disk already lazily unmounted (nothing in any process)"
    if [ "${IHT_SWAP:-0}" != 1 ] || ! command -v mkswap >/dev/null 2>&1; then echo "  skip (IHT_SWAP=1 to run)"
    elif mk; then
        dd if=/dev/zero of="$T/sys/vdswap.img" bs=1024 count=1024 2>/dev/null; chmod 600 "$T/sys/vdswap.img"
        mkswap "$T/sys/vdswap.img" >/dev/null 2>&1; swapon "$T/sys/vdswap.img" 2>/dev/null || bad "swapon"
        umount -l "$T/sys"
        grep -q '^/vdswap.img ' /proc/swaps && ok "precondition: swap shows as /vdswap.img" || ok "precondition: swap path $(awk '/vdswap/ { print $1 }' /proc/swaps)"
        $SH "$T/runner.sh"
        grep -q "swap file .* off" "$T/log" && ok "swap file turned off" || { bad "swap file"; cat "$T/log"; }
        awk -v t="$T" '$1 == "/vdswap.img" || index($1, t) == 1 { f = 1 } END { exit !f }' /proc/swaps && bad "swap still on" || ok "no swap left"
        [ -z "$(loops)" ] && ok "loop released" || bad "loop still attached"
    fi
fi

[ $fails = 0 ] && { echo "install-holder: ALL PASS"; exit 0; }
echo "install-holder: $fails FAILED"; exit 1
