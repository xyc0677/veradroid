#!/bin/sh
# S22（同 Mini tests/swap_orphan_test.sh；#448/#450）：系统盘被延迟卸载后，盘上的交换文件只剩相对路径（/vdswap.img），stop / 清理要认得出、关得掉。
#  静态（k49 / pw6 / legacy 三套）：vd_swap_orphan 块三套一字不差（给了 VD_MINI 再和 Mini 比对）；storage_umount（legacy 是 img_release_nested）调它；
#        stop.sh 最后的延迟卸载前先 sys_swap_off_sure，交换文件还开着就不延迟卸载；swapfile_off 失败时调 sys_swap_off_sure；
#        stop.sh 退出时（含 --stale）存 stop-run.log，诊断包在 /tmp 那份没有时取它；卸载前同样处理；sh -n
#  实跑（Linux root，有 losetup / mke2fs / mkswap，SO_SWAP=1 才跑：会临时加两块 1 MB 交换区；Kindle 模拟器上跑过）：
#   1 盘延迟卸载、交换文件只剩 /vdswap.img：vd_swap_orphan_off 重挂 loop 关掉它，loop 摘得掉
#   2 盘还挂着、swapoff 第一次失败（假 swapoff）：sys_swap_off_sure 确认没有 Android 以后重试关掉；一直失败时返回 1
# 实跑的镜像叫 sotest-sys.img（按镜像名找 loop，不碰机器上真的系统盘）。用法：sh tests/swap-orphan-test.sh [要测的 sh]
cd "$(dirname "$0")/.." || exit 2
SH=${1:-sh}
fails=0
ok() { echo "  ok   $*"; }
bad() { echo "  FAIL $*"; fails=$((fails + 1)); }
blk() { sed -n '/^# BEGIN vd_swap_orphan/,/^# END vd_swap_orphan/p' "$1"; }
fn() { sed -n "/^$2() {/,/^}/p" "$1"; }

echo "== static"
C=host/legacy/boot/lib/common.sh
[ -n "$(blk $C)" ] || bad "no vd_swap_orphan block in $C"
if [ -n "${VD_MINI:-}" ]; then
    [ "$(blk $C)" = "$(blk "$VD_MINI/host/boot/lib/common.sh")" ] && ok "same block as Mini" || bad "block differs from $VD_MINI"
fi
fn $C img_release_nested | grep -q 'vd_swap_orphan_off "${SYSTEM_IMG##\*/}" t' && ok "legacy img_release_nested turns off orphan swap" || bad "legacy img_release_nested"
for F in k49 pw6 legacy; do
    B=host/$F/boot
    [ "$(blk $B/lib/common.sh)" = "$(blk $C)" ] && ok "$F: same block" || bad "$F: block differs"
    [ $F = legacy ] || { fn $B/lib/common.sh storage_umount | grep -q 'vd_swap_orphan_off "${SYSTEM_IMG##\*/}" t' && ok "$F: storage_umount turns off orphan swap" || bad "$F: storage_umount"; }
    fn $B/lib/memory.sh swapfile_off | grep -q 'sys_swap_off_sure' && ok "$F: swapfile_off retries" || bad "$F: swapfile_off"
    S=$B/stop.sh
    g=$(grep -n 'if sys_swap_active && ! sys_swap_off_sure; then' $S | cut -d: -f1)
    l=$(grep -n '^            umount -l "$SYS"' $S | cut -d: -f1)
    [ -n "$g" ] && [ -n "$l" ] && [ "$g" -lt "$l" ] && ok "$F: lazy unmount only after the swap file is off" || bad "$F: stop.sh lazy guard ($g $l)"
    [ "$(grep -c 'umount -l "$SYS"' $S)" = 1 ] && ok "$F: one lazy unmount of \$SYS" || bad "$F: other lazy unmounts of \$SYS"
    grep -q "trap 'rm -f /tmp/veradroid-stop.pid; stoplog_keep' EXIT" $S && ok "$F: stop log kept on exit" || bad "$F: stop.sh trap"
    grep -q 'storage_umount; stoplog_keep; exit 0; }' $S && ok "$F: --stale keeps the stop log" || bad "$F: stale stoplog"
    grep -q 'logs/stop-run.log' $B/lib/watchdog.sh && ok "$F: diag falls back to logs/stop-run.log" || bad "$F: watchdog stop-run.log"
    grep -q 'vd_swap_orphan_off "${SYSTEM_IMG##\*/}" t || true' $B/uninstall.sh && ok "$F: uninstall turns off orphan swap" || bad "$F: uninstall"
    for f in $B/lib/common.sh $B/lib/memory.sh $S $B/uninstall.sh $B/lib/watchdog.sh; do $SH -n $f || bad "$f: $SH -n"; done
done
ok "$SH -n"

echo "== live"
if [ "${SO_SWAP:-0}" != 1 ] || [ "$(id -u)" != 0 ] || [ "$(uname -s)" != Linux ] || ! command -v mke2fs >/dev/null 2>&1 || ! command -v mkswap >/dev/null 2>&1; then
    echo "  skip (SO_SWAP=1, Linux root with mke2fs / mkswap)"
else
    T=$(mktemp -d /tmp/sot.XXXXXX) || exit 2
    T=$(cd "$T" && pwd -P)   # Kindle 上 /tmp 是指向 /var/tmp 的链接，loop 的 backing_file 写的是真实路径
    loops() { for b in /sys/block/loop*/loop/backing_file; do case "$(cat "$b" 2>/dev/null)" in "$T"/*) echo "$b" ;; esac; done; }
    cleanup() {
        for s in $(awk -v t="$T" 'NR > 1 && index($1, t) == 1 { print $1 }' /proc/swaps); do swapoff "$s" 2>/dev/null; done
        for m in $(awk -v d="$T" 'index($2, d) == 1 { print $2 }' /proc/mounts); do umount -l "$m" 2>/dev/null; done
        for b in $(loops); do d=${b%/loop/backing_file}; losetup -d "/dev/${d##*/}" 2>/dev/null || losetup -d "/dev/loop/${d##*/loop}" 2>/dev/null; done
        rm -rf "$T"
    }
    trap cleanup EXIT
    mk() {
        rm -f "$T/sotest-sys.img"; mkdir -p "$T/sys"
        dd if=/dev/zero of="$T/sotest-sys.img" bs=1024 count=8192 2>/dev/null
        mke2fs -q -F "$T/sotest-sys.img" >/dev/null 2>&1
        mount -o loop "$T/sotest-sys.img" "$T/sys" || { bad "mount failed"; return 1; }
        dd if=/dev/zero of="$T/sys/vdswap.img" bs=1024 count=1024 2>/dev/null; chmod 600 "$T/sys/vdswap.img"
        mkswap "$T/sys/vdswap.img" >/dev/null 2>&1; swapon "$T/sys/vdswap.img" 2>/dev/null || { bad "swapon"; return 1; }
    }
    echo "-- 1 disk lazily unmounted, swap file left as /vdswap.img"
    if mk; then
        umount -l "$T/sys"
        grep -q '^/vdswap.img ' /proc/swaps && ok "precondition: swap shows as /vdswap.img" || ok "precondition: swap path $(awk '/vdswap/ { print $1 }' /proc/swaps | tr '\n' ' ')"
        blk $C > "$T/blk.sh"
        $SH -c 'T=$1; . "$T/blk.sh"; lg() { echo "$*" >> "$T/log1"; }; vd_swap_orphan_off sotest-sys.img lg' _ "$T" && ok "returns 0" || bad "returned non-zero"
        grep -q "swap orphan: /vdswap.img on loop.* off" "$T/log1" && ok "logged: turned off" || { bad "log"; cat "$T/log1"; }
        awk -v t="$T" '$1 == "/vdswap.img" || index($1, t) == 1 { f = 1 } END { exit !f }' /proc/swaps && bad "swap still on" || ok "no swap left"
        for b in $(loops); do d=${b%/loop/backing_file}; losetup -d "/dev/${d##*/}" 2>/dev/null || losetup -d "/dev/loop/${d##*/loop}" 2>/dev/null; done
        [ -z "$(loops)" ] && ok "loop released" || bad "loop still attached"
        [ -z "$(awk -v t="$T" 'index($2, t) == 1' /proc/mounts)" ] && ok "temporary mount gone" || bad "temporary mount left"
    fi
    echo "-- 2 swapoff fails once at stop: sys_swap_off_sure confirms android is gone and retries"
    if mk; then
        mkdir -p "$T/w" "$T/fake"
        # 第一次失败、之后用真的 swapoff
        printf '#!/bin/sh\nif [ ! -f %s/fake/n ]; then : > %s/fake/n; exit 1; fi\nPATH=%s exec swapoff "$@"\n' "$T" "$T" "$PATH" > "$T/fake/swapoff"; chmod 755 "$T/fake/swapoff"
        cat > "$T/run2.sh" <<EOT
VD=$T/vd; W=$T/w
. "$(pwd)/host/legacy/boot/lib/common.sh" >/dev/null 2>&1
SYS=$T/sys; W=$T/w; VD=$T/vd
vx_log() { echo "\$*" >> $T/log2; }
PATH=$T/fake:\$PATH
swapoff "\$SYS/vdswap.img" 2>/dev/null && { echo "fake did not fail" >> $T/log2; exit 3; }
sys_swap_off_sure
EOT
        $SH "$T/run2.sh" && ok "sys_swap_off_sure returned 0" || { bad "sys_swap_off_sure"; cat "$T/log2"; }
        grep -q "swapfile: .*/vdswap.img off (try 1, android stopped)" "$T/log2" && ok "logged the retry" || { bad "log2"; cat "$T/log2"; }
        awk -v t="$T" 'index($1, t) == 1 { f = 1 } END { exit !f }' /proc/swaps && bad "swap still on" || ok "swap off"
        echo "-- 2b swapoff always fails: returns 1 (stop.sh then leaves the disk mounted)"
        swapon "$T/sys/vdswap.img" 2>/dev/null
        printf '#!/bin/sh\nexit 1\n' > "$T/fake/swapoff"
        $SH "$T/run2.sh" && bad "returned 0 with swap on" || ok "returned 1"
        grep -q "swapfile: still on after 3 tries" "$T/log2" && ok "logged still on" || bad "no still-on log"
        swapoff "$T/sys/vdswap.img" 2>/dev/null
        umount "$T/sys" 2>/dev/null
    fi
fi

[ $fails = 0 ] && { echo "swap-orphan: ALL PASS"; exit 0; }
echo "swap-orphan: $fails FAILED"; exit 1
