#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# HEAP_TRIM（memkeep.sh heap_tick，#586 #620）：假的 /proc/PID/{status,smaps,cmdline}、build.prop、packages.xml 喂进去，
# 验证堆合计（新 / 老内核的 smaps 写法）、初筛不 fork awk、LARGE_HEAP 取哪个上限、70% / 90% 两档、冷却、两行日志、开关。
# 有 busybox 时整个再用 busybox ash + busybox awk / sed 跑一遍（HT_BB=1）。
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL${HT_BB:+ (busybox)}: $*"; exit 1; }
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT

for h in pw6 k49 legacy; do
    sh -n "host/$h/boot/lib/memkeep.sh" || fail "syntax: $h memkeep.sh"
    cmp -s host/pw6/boot/lib/memkeep.sh "host/$h/boot/lib/memkeep.sh" || fail "$h memkeep.sh differs from pw6"
    grep -q 'type heap_tick >/dev/null 2>&1 && heap_tick "\$wd_up_s"' "host/$h/boot/lib/watchdog.sh" || fail "$h watchdog.sh does not call heap_tick"
    grep -q 'cp \$W/heap.log \$d/heap-trim.log' "host/$h/boot/lib/watchdog.sh" || fail "$h diag_save does not copy heap.log"
    grep -q 'dumpsys meminfo -a \$dg_p' "host/$h/boot/lib/watchdog.sh" || fail "$h diag_save has no per-app meminfo"
    grep -q '^    HEAP_TRIM=1 ' "host/$h/boot/lib/settings.sh" || fail "$h settings.sh: HEAP_TRIM default is not 1"
    [ "$(grep -c ' BG_FREEZE HEAP_TRIM SAVER_EXIT_H ' "host/$h/boot/lib/settings.sh")" = 2 ] || fail "$h settings.sh: HEAP_TRIM missing from the key lists"
    grep -q 'HEAP_TRIM=0|HEAP_TRIM=1) ;; HEAP_TRIM=\*) continue ;;' "host/$h/boot/lib/settings.sh" || fail "$h settings.sh: HEAP_TRIM values not checked"
done

if [ -n "$HT_BB" ]; then
    awk() { echo x >> "$T/awk.calls"; busybox awk "$@"; }
    sed() { busybox sed "$@"; }
else
    awk() { echo x >> "$T/awk.calls"; command awk "$@"; }
fi
sed -n '/^# ---- 前台应用的 Java 堆快满时/,$p' host/pw6/boot/lib/memkeep.sh > "$T/heap.sh"
grep -q '^heap_tick()' "$T/heap.sh" || fail "heap block not found in memkeep.sh"

W=$T/w; X=$T/x; R=$T/r; SYS=$T/sys; LOG=$T/log
HT_PROC=$T/proc; HT_BUILD_PROP=$T/build.prop; HT_PKGS_XML=$T/packages.xml; HT_PIDOF=fake_pidof; HEAP_TRIM_AFTER=0
mkdir -p "$W" "$X" "$HT_PROC"
t() { echo "T $*" >> "$T/tlog"; }
log_cap() { :; }
fake_pidof() { cat "$T/pidof.$1" 2>/dev/null; }
adb_sh_t() { echo "$*" >> "$T/adb.calls"; cat "$T/adb.out" 2>/dev/null; return 0; }
. "$T/heap.sh"

# 一段映射：map <名字> <Rss kB> <Swap kB> [地址范围] [权限]；new = 5.15 内核的写法（多 SwapPss / VmFlags 等行），old = 3.0 内核
map() {
    _mz=524288; case "$1" in *"large object space"*) _mz=$(( $2 + $3 + ${LOS_EXTRA:-0} )) ;; esac
    if [ "$SMAPS_KIND" = old ]; then
        printf '%s\nSize: %8d kB\nRss: %8d kB\nPss: %8d kB\nShared_Clean: 0 kB\nShared_Dirty: 0 kB\nPrivate_Clean: 0 kB\nPrivate_Dirty: %8d kB\nReferenced: 0 kB\nAnonymous: 0 kB\nAnonHugePages: 0 kB\nSwap: %8d kB\nKernelPageSize: 4 kB\nMMUPageSize: 4 kB\nLocked: 0 kB\n' \
            "${4:-a2c00000-a3c00000} ${5:-rw-p} 00000000 00:12 3041       $1" "$_mz" "$2" "$2" "$2" "$3"
    else
        printf '%s\nSize: %8d kB\nKernelPageSize: 4 kB\nMMUPageSize: 4 kB\nRss: %8d kB\nPss: %8d kB\nShared_Clean: 0 kB\nShared_Dirty: 0 kB\nPrivate_Clean: 0 kB\nPrivate_Dirty: %8d kB\nReferenced: 0 kB\nAnonymous: 0 kB\nLazyFree: 0 kB\nAnonHugePages: 0 kB\nShmemPmdMapped: 0 kB\nFilePmdMapped: 0 kB\nShared_Hugetlb: 0 kB\nPrivate_Hugetlb: 0 kB\nSwap: %8d kB\nSwapPss: %8d kB\nLocked: 0 kB\nTHPeligible: 0\nVmFlags: rd wr sh mr mw me ms sd\n' \
            "${4:-a2c00000-a3c00000} ${5:-rw-p} 00000000 00:01 3041       $1" "$_mz" "$2" "$2" "$2" "$3" "$3"
    fi
}
# proc <pid> <包名> <堆 MB（分在 main / LOS 两段）> [别的内存 MB]
proc() {
    mkdir -p "$HT_PROC/$1"
    _pm=$(( $3 * 1024 )); _po=$(( ${4:-60} * 1024 ))
    if [ "$SMAPS_KIND" = old ]; then
        # 3.0 内核（kv-5136 实测的样子）：/dev/vdshm/a<建者 pid>-<序号>-0，没有名字。777 是 zygote
        {
            map "/dev/vdshm/a777-1-0 (deleted)" $(( _pm / 2 - 1024 - 2048 )) 2048 12c00000-12d5b000
            map "/dev/vdshm/a777-1-0 (deleted)" 0 0 12d5b000-1ac00000 ---p
            map "/dev/vdshm/a777-2-0 (deleted)" 0 0 1ec00000-26c00000 ---p
            map "/system/lib/libart.so" 5000 100 40006000-40009000 r-xp
            map "" 9000 0 4000c000-4000e000
            map "/dev/vdshm/a777-229-0 (deleted)" 4000 0 a1000000-a1400000
            map "/dev/vdshm/a777-230-0 (deleted)" 9000 0 a1400000-a1d00000 rw-s
            map "/dev/vdshm/a$1-271-0 (deleted)" 1024 0 a2000000-a2100000
            map "/dev/vdshm/a$1-272-0 (deleted)" $(( _pm / 4 )) 0 a3000000-a3840000
            map "/dev/vdshm/a$1-273-0 (deleted)" $(( _pm / 4 - 512 )) 512 a4000000-a4840000
            map "/dev/vdshm/a$1-300-0 (deleted)" 8600 0 a5000000-a5840000 rw-s
            map "[heap]" "$_po" 0 b0000000-b4000000
        } > "$HT_PROC/$1/smaps"
    else
        _pn=/memfd:ashmem-dalvik
        {
            map "$_pn-main space (deleted)" $(( _pm / 2 - 1024 - 2048 )) 2048 12c00000-32c00000
            map "$_pn-main space 1 (deleted)" 0 0 32c00000-52c00000
            map "/system/lib/libart.so" 5000 100
            map "$_pn-zygote space (deleted)" 4000 0
            map "$_pn-non moving space (deleted)" 1024 0
            map "$_pn-large object space allocation (deleted)" $(( _pm / 4 )) 0
            map "$_pn-large object space allocation (deleted)" $(( _pm / 4 - 512 )) 512
            map "$_pn-LinearAlloc (deleted)" 3000 0
            map "$_pn-jit-code-cache (deleted)" 2000 0
            map "$_pn-card table (deleted)" 700 0
            map "$_pn-allocspace zygote / non moving space live-bitmap 0 (deleted)" 300 0
            map "$_pn-large live objects (deleted)" 200 0
            map "[anon:libc_malloc]" "$_po" 0
            map "" 9000 0
        } > "$HT_PROC/$1/smaps"
    fi
    printf 'Name:\t%s\nState:\tS (sleeping)\nVmPeak:\t 1900000 kB\nVmSize:\t 1900000 kB\nVmHWM:\t 1 kB\nVmRSS:\t %d kB\nVmData:\t 1 kB\nVmStk:\t 1 kB\nVmSwap:\t %d kB\nThreads:\t80\n' \
        "x" $(( _pm + _po + 20000 )) 3000 > "$HT_PROC/$1/status"
    printf '%s\0' "$2" > "$HT_PROC/$1/cmdline"
    echo "$1" > "$T/pidof.$2"
}
reset() {
    rm -f "$T/adb.calls" "$T/awk.calls" "$T/tlog" "$W/heap.log" "$W/saver_nofreeze" "$W/heap.refused"
    ht_pkg=; ht_pid=; ht_big=; ht_stage=0; ht_next=0; ht_last=; ht_grow=; ht_size=; ht_grow_bad=; ht_sent=; ht_gapn=; ht_mpid=; ht_mst=; ht_rs_mb=; ht_los=
    HEAP_TRIM=1; HEAP_TRIM_PCT=70; HEAP_TRIM_PCT2=90; HEAP_TRIM_GAP=300
    : > "$W/booted"
}
tl() { grep -v ' mem pkg=' "$W/heap.log" 2>/dev/null; }   # 不算整机内存那几行
n() { if [ -f "$1" ]; then grep -c "${2:-}" "$1"; else echo 0; fi; }
props() { printf 'ro.build.id=x\ndalvik.vm.heapstartsize=8m\ndalvik.vm.heapgrowthlimit=%sm\ndalvik.vm.heapsize=%sm\nro.x=1\n' "$1" "$2" > "$HT_BUILD_PROP"; }
# publicFlags：953695812 是 #620 那台机器上微信读书 2.1.2 的值（带 LARGE_HEAP）；另一个去掉了第 20 位；第三个是负数（最高位）且带
cat > "$HT_PKGS_XML" <<'EOF'
<packages>
    <package name="com.big.heap" codePath="/data/app/com.big.heap-1" nativeLibraryPath="/data/app/com.big.heap-1/lib" publicFlags="953695812" privateFlags="0" ft="18c" it="18c" ut="18c" version="1" userId="10050">
    <package name="com.small.heap" codePath="/data/app/com.small.heap-1" publicFlags="952647236" privateFlags="0" ft="18c" userId="10051">
    <package name="com.neg.flags" codePath="/data/app/com.neg.flags-1" publicFlags="-1193787836" privateFlags="0" userId="10052">
    <package name="com.big.heap.other" codePath="/data/app/x" publicFlags="0" privateFlags="0" userId="10053">
</packages>
EOF

for SMAPS_KIND in new old; do
    # 1. 合计：只算 main / non moving / large object，Rss + Swap
    proc 100 com.big.heap 400
    _w="$(( 400 * 1024 )) $(( 400 * 1024 )) 2 $(( 200 * 1024 ))"; [ "$SMAPS_KIND" = old ] && _w="$(( 400 * 1024 )) $(( 400 * 1024 )) 0 0"
    [ "$(heap_kb 100)" = "$_w" ] || fail "$SMAPS_KIND: heap_kb = $(heap_kb 100), want $_w"
    [ "$(heap_kb 999)" = "0 0 0 0" ] || fail "$SMAPS_KIND: heap_kb of a vanished pid should be 0 0 0 0"
done
# 3.0 内核的写法整条流程也走一遍（70% 发、日志）
SMAPS_KIND=old; props 128 192; reset; proc 100 com.big.heap 140; echo com.big.heap > "$X/fg"
heap_tick 1000; wait
grep -q ' trim-send pkg=com.big.heap pid=100 heap=140MB limit=192MB pct=72 ' "$W/heap.log" 2>/dev/null || fail "3.0-kernel smaps: no trim at 140 MB of 192: $(cat "$W/heap.log" 2>/dev/null)"
SMAPS_KIND=new

# 2. LARGE_HEAP
heap_large com.big.heap || fail "com.big.heap should be LARGE_HEAP"
heap_large com.small.heap && fail "com.small.heap should not be LARGE_HEAP"
heap_large com.neg.flags || fail "negative publicFlags with bit 20 set should be LARGE_HEAP"
heap_large com.big.heap.other && fail "com.big.heap.other must not match com.big.heap's line"
heap_large com.not.installed && fail "unknown package should not be LARGE_HEAP"

# 3. 1 GB 机型（256 / 512）：LARGE_HEAP 包 300 MB = 58%，不发；初筛过了才读 smaps，过一半后每轮都读
props 256 512; reset; proc 100 com.big.heap 300; echo com.big.heap > "$X/fg"
heap_tick 1000; wait
[ "$(n "$T/adb.calls")" = 0 ] || fail "58% of a large heap sent a trim"
[ "$(n "$T/awk.calls")" = 1 ] || fail "expected one smaps pass at 58%, got $(n "$T/awk.calls")"
heap_tick 1020; wait
[ "$(n "$T/awk.calls")" = 2 ] || fail "above 50% the heap should be read every tick"

# 4. 平时：进程不大，一次 awk 都不起；堆小但进程大（原生内存多）时读一次 smaps，之后 60 秒不再读
reset; proc 100 com.big.heap 100 60; echo com.big.heap > "$X/fg"
heap_tick 1000; heap_tick 1020; heap_tick 1040; wait
[ "$(n "$T/awk.calls")" = 0 ] || fail "small process: awk ran $(n "$T/awk.calls") times, want 0"
reset; proc 100 com.big.heap 100 400
heap_tick 1000; heap_tick 1020; heap_tick 1045; wait
[ "$(n "$T/awk.calls")" = 1 ] || fail "big process with a small heap: awk ran $(n "$T/awk.calls") times in 45 s, want 1"
heap_tick 1060; wait
[ "$(n "$T/awk.calls")" = 2 ] || fail "smaps should be read again after 60 s"
[ "$(n "$T/adb.calls")" = 0 ] || fail "trim sent at 19%"

# 5. 70% 档 → 冷却 → 90% 档 → 冷却到期再发
reset; proc 100 com.big.heap 370; echo com.big.heap > "$X/fg"
heap_tick 1000; wait
[ "$(cat "$T/adb.calls")" = "20 am send-trim-memory com.big.heap RUNNING_CRITICAL" ] || fail "70%: wrong am call: $(cat "$T/adb.calls" 2>/dev/null)"
[ "$(tl | grep -c .)" = 2 ] || fail "70%: want 2 log lines, got $(n "$W/heap.log")"
tl | sed -n 1p | grep -q '^[0-9][0-9]-[0-9][0-9] [0-9:]* trim-send pkg=com.big.heap pid=100 heap=370MB limit=512MB pct=72 rs=370MB los=2x/185MB level=RUNNING_CRITICAL stage=70 next>=300s$' || fail "70%: send line: $(tl | sed -n 1p)"
tl | sed -n 2p | grep -q ' trim-after pkg=com.big.heap pid=100 heap=370MB was=370MB limit=512MB pct=72 rs=370MB level=RUNNING_CRITICAL stage=70 am=ok$' || fail "70%: after line: $(tl | sed -n 2p)"
[ "$(n "$T/tlog" 'heap: trim-')" = 2 ] && [ "$(n "$T/tlog" 'heap: mem ')" = 1 ] || fail "70%: the main log should get both lines"
proc 100 com.big.heap 400
heap_tick 1020; heap_tick 1040; heap_tick 1280; wait
[ "$(n "$T/adb.calls")" = 1 ] || fail "cooldown: resent at 78% within 300 s"
proc 100 com.big.heap 470
heap_tick 1010; wait
[ "$(n "$T/adb.calls")" = 1 ] || fail "90% within 30 s of the first trim should wait"
heap_tick 1040; wait
[ "$(n "$T/adb.calls")" = 2 ] || fail "90% during the cooldown should send once more"
tl | sed -n 3p | grep -q ' trim-send .* heap=470MB limit=512MB pct=91 .* stage=90 next>=300s$' || fail "90%: send line: $(tl | sed -n 3p)"
proc 100 com.big.heap 500
heap_tick 1100; heap_tick 1200; heap_tick 1339; wait
[ "$(n "$T/adb.calls")" = 2 ] || fail "after the 90% trim nothing more until the cooldown ends"
heap_tick 1340; wait
[ "$(n "$T/adb.calls")" = 3 ] || fail "cooldown over (300 s after the last one): should send again"
[ "$(tl | grep -c .)" = 6 ] || fail "3 trims should leave 6 log lines, got $(n "$W/heap.log")"

# 5b. 同一个应用冷却完堆还高：冷却翻倍 300 → 600 → 1200 → 1800 封顶；堆回到水位以下过一次、或换了应用，回到 300
reset; proc 100 com.big.heap 380; echo com.big.heap > "$X/fg"
for ts in 1000 1299 1300 1899 1900 3099 3100 4899 4900 6699; do heap_tick $ts; wait; done
[ "$(grep -c trim-send "$W/heap.log")" = 5 ] || fail "backoff: want sends at 1000/1300/1900/3100/4900 only... got $(grep -c trim-send "$W/heap.log")"
[ "$(grep trim-send "$W/heap.log" | sed 's/.*next>=//' | tr '\n' ' ')" = "300s 600s 1200s 1800s 1800s " ] || fail "backoff gaps: $(grep trim-send "$W/heap.log" | sed 's/.*next>=//' | tr '\n' ' ')"
heap_tick 6700; wait
[ "$(grep -c trim-send "$W/heap.log")" = 6 ] || fail "backoff: capped gap (1800 s) over, should send"
proc 100 com.big.heap 300; heap_tick 8600; wait      # 回到 58%，而且冷却过了
proc 100 com.big.heap 380; heap_tick 8620; wait
[ "$(grep trim-send "$W/heap.log" | tail -n 1 | sed 's/.*next>=//')" = 300s ] || fail "backoff should reset after the heap went back under the mark: $(tail -n 2 "$W/heap.log")"

# 6. 堆降下来以后日志里看得到；am 报错原样记下
reset; proc 100 com.big.heap 380; echo com.big.heap > "$X/fg"
echo 'Error: Unable to set a higher trim level than current level' > "$T/adb.out"
HEAP_TRIM_AFTER=1; heap_tick 1000; proc 100 com.big.heap 200; wait; HEAP_TRIM_AFTER=0
tl | sed -n 2p | grep -q ' trim-after .* heap=200MB was=380MB limit=512MB pct=39 .* am="Error: Unable to set a higher trim level than current level' || fail "after line: $(tl | sed -n 2p)"
[ ! -f "$W/heap.refused" ] || fail "another am error must not count as refused"

# 6b. 系统拒发（7.1 的 am：同一档已经记着）：记下 pid，这个进程以后只记 trim-skip、不再起 am；换了 pid 再试
reset; proc 100 com.big.heap 380; echo com.big.heap > "$X/fg"
echo 'Error: Failure to set the level - probably Unknown Process: com.big.heap' > "$T/adb.out"
heap_tick 1000; wait
tl | sed -n 2p | grep -q ' trim-after .* refused=1 am="Error: Failure to set the level' || fail "refused: after line: $(tl | sed -n 2p)"
[ "$(cat "$W/heap.refused" 2>/dev/null)" = 100 ] || fail "refused pid not recorded"
proc 100 com.big.heap 470; heap_tick 1040; wait
[ "$(n "$T/adb.calls")" = 1 ] || fail "refused process: am started again"
tl | sed -n 3p | grep -q ' trim-skip pkg=com.big.heap pid=100 heap=470MB limit=512MB pct=91 rs=470MB los=2x/235MB stage=90 ' || fail "refused: skip line: $(tl | sed -n 3p)"
[ "$(tl | grep -c .)" = 3 ] || fail "a skip is one line, got $(n "$W/heap.log") lines in all"
rm -rf "$HT_PROC/100"; proc 200 com.big.heap 480; heap_tick 1400; wait
[ "$(n "$T/adb.calls")" = 2 ] || fail "a new process of the app should be tried again"
rm -f "$T/adb.out"

# 7. 没有 LARGE_HEAP 的包按 heapgrowthlimit：200 MB = 78% of 256
reset; proc 101 com.small.heap 200; echo com.small.heap > "$X/fg"
heap_tick 1000; wait
tl | sed -n 1p 2>/dev/null | grep -q ' trim-send pkg=com.small.heap pid=101 heap=200MB limit=256MB pct=78 .* stage=70 next>=300s$' || fail "growthlimit: $(tl | sed -n 1p 2>/dev/null)"
# 换前台应用：冷却照旧（全局），不马上给另一个发
proc 100 com.big.heap 480; echo com.big.heap > "$X/fg"
heap_tick 1050; wait
[ "$(n "$T/adb.calls")" = 1 ] || fail "switching apps must not bypass the cooldown"
heap_tick 1300; wait
[ "$(n "$T/adb.calls")" = 2 ] || fail "the new foreground app should get its trim after the cooldown"
grep -q ' trim-send pkg=com.big.heap pid=100 heap=480MB limit=512MB pct=93 .* stage=90 next>=300s$' "$W/heap.log" || fail "first trim already above 90% should be logged as stage 90"

# 8. 512 MB 机型（128 / 192）和 256 MB 机型（比如 64 / 96）：阈值按比例
props 128 192; reset; proc 100 com.big.heap 130; echo com.big.heap > "$X/fg"
heap_tick 1000; wait
[ "$(n "$T/adb.calls")" = 0 ] || fail "128/192: 130 MB of 192 (67%) sent a trim"
proc 100 com.big.heap 140; heap_tick 1020; wait
grep -q ' trim-send .* heap=140MB limit=192MB pct=72 ' "$W/heap.log" || fail "128/192: 140 MB of 192 should trim"
props 64 96; reset; proc 101 com.small.heap 46; echo com.small.heap > "$X/fg"
heap_tick 1000; wait
grep -q ' trim-send .* heap=46MB limit=64MB pct=71 ' "$W/heap.log" || fail "64/96: 46 MB of 64 should trim"

# 9. 不做的情况：开关关、桌面在前台、屏保没冻结、没开机完成、没有前台、pid 已经是别的进程、build.prop 里没有上限
props 256 512
reset; proc 100 com.big.heap 480; echo com.big.heap > "$X/fg"
HEAP_TRIM=0; heap_tick 1000; wait; [ "$(n "$T/adb.calls")" = 0 ] || fail "HEAP_TRIM=0 still sent"
reset; echo com.veradroid.home > "$X/fg"; proc 102 com.veradroid.home 480; heap_tick 1000; wait; [ "$(n "$T/adb.calls")$(n "$T/awk.calls")" = 00 ] || fail "desktop in front"
reset; echo com.big.heap > "$X/fg"; : > "$W/saver_nofreeze"; heap_tick 1000; wait; [ "$(n "$T/adb.calls")" = 0 ] || fail "screensaver (not frozen)"
reset; rm -f "$W/booted"; heap_tick 1000; wait; [ "$(n "$T/adb.calls")" = 0 ] || fail "not booted"
reset; : > "$X/fg"; heap_tick 1000; wait; [ "$(n "$T/adb.calls")" = 0 ] || fail "empty fg"
reset; echo 'com.big.heap;rm' > "$X/fg"; heap_tick 1000; wait; [ "$(n "$T/adb.calls")" = 0 ] || fail "odd characters in fg"
reset; echo com.big.heap > "$X/fg"; heap_tick ""; wait; [ "$(n "$T/adb.calls")" = 0 ] || fail "no uptime"
reset; echo com.big.heap > "$X/fg"; printf 'some.other.proc\0' > "$HT_PROC/100/cmdline"; heap_tick 1000; wait; [ "$(n "$T/adb.calls")" = 0 ] || fail "pid belongs to another process"
proc 100 com.big.heap 480
reset; echo com.big.heap > "$X/fg"; rm -f "$T/pidof.com.big.heap"; heap_tick 1000; wait; [ "$(n "$T/adb.calls")" = 0 ] || fail "app not running"
echo 100 > "$T/pidof.com.big.heap"
reset; echo 'ro.x=1' > "$HT_BUILD_PROP"; heap_tick 1000; heap_tick 1020; wait
[ "$(n "$T/adb.calls")" = 0 ] || fail "no heap limit in build.prop: should do nothing"
[ "$(n "$T/tlog" 'heap watch off')" = 1 ] || fail "missing limit should be logged once"
# 读不到 packages.xml：按没有 LARGE_HEAP 算（上限取小的）
props 256 512; reset; HT_PKGS_XML=$T/none; proc 100 com.big.heap 200; heap_tick 1000; wait
grep -q ' trim-send .* heap=200MB limit=256MB ' "$W/heap.log" || fail "unreadable packages.xml should fall back to heapgrowthlimit"
HT_PKGS_XML=$T/packages.xml
# 两个 pid（pidof 输出多个）取第一个；应用重启换了 pid 也跟得上
reset; proc 100 com.big.heap 380; echo "100 77" > "$T/pidof.com.big.heap"; heap_tick 1000; wait
grep -q ' trim-send pkg=com.big.heap pid=100 ' "$W/heap.log" || fail "first pid of several"
rm -rf "$HT_PROC/100"; proc 200 com.big.heap 480; heap_tick 1040; wait
grep -q ' trim-send pkg=com.big.heap pid=200 .* stage=90 next>=300s$' "$W/heap.log" || fail "restarted app (new pid) not followed"

# 10. 大对象按 Size：两段大对象各有 60 MB 没碰过的页 → heap= 比 rs= 多 120 MB，按 heap= 判断
# （初筛还是按 VmRSS+VmSwap：进程碰过的页总共不到上限的 70% 时不读 smaps，所以这里给它 200 MB 别的内存）
props 256 512; reset; LOS_EXTRA=$(( 60 * 1024 )); proc 100 com.big.heap 260 200; LOS_EXTRA=; echo com.big.heap > "$X/fg"
[ "$(heap_kb 100)" = "$(( 380 * 1024 )) $(( 260 * 1024 )) 2 $(( 250 * 1024 ))" ] || fail "Size-based heap: $(heap_kb 100)"
heap_tick 1000; wait
tl | sed -n 1p | grep -q ' trim-send pkg=com.big.heap pid=100 heap=380MB limit=512MB pct=74 rs=260MB los=2x/250MB level=' || fail "Size-based: $(cat "$W/heap.log")"

# 11. 整机内存和 zram 一行：一个进程每档只记一次（和冷却无关）；mm_stat 和三个分开的节点两种写法；没有 zram、没有 MemAvailable
HT_SYSBLK=$T/sysblk
meminfo() { { printf 'MemTotal: 1000000 kB\nMemFree: 51200 kB\n'; [ "$1" = noavail ] || printf 'MemAvailable: 204800 kB\n'; printf 'Buffers: 1 kB\nCached: 102400 kB\nSwapCached: 5 kB\nActive: 1 kB\nSwapTotal: 805888 kB\nSwapFree: 307200 kB\nDirty: 0 kB\n'; } > "$HT_PROC/meminfo"; }
rm -rf "$HT_SYSBLK"; mkdir -p "$HT_SYSBLK/zram0" "$HT_SYSBLK/sda"; meminfo
echo "524288000 104857600 115343360        0 120000000     1000        0        0" > "$HT_SYSBLK/zram0/mm_stat"
[ "$(heap_mem)" = "avail=200MB free=50MB cached=100MB swapfree=300MB swaptotal=787MB zram-orig=500MB zram-compr=100MB zram-used=110MB" ] || fail "heap_mem (mm_stat): $(heap_mem)"
props 256 512; reset; proc 100 com.big.heap 370; echo com.big.heap > "$X/fg"
heap_tick 1000; heap_tick 1020; heap_tick 1040; wait
[ "$(n "$W/heap.log" ' mem pkg=')" = 1 ] || fail "mem line should be written once per stage, got $(n "$W/heap.log" ' mem pkg=')"
sed -n 1p "$W/heap.log" | grep -q ' mem pkg=com.big.heap pid=100 stage=70 heap=370MB limit=512MB pct=72 rs=370MB los=2x/185MB vmrss=[0-9]*MB vmswap=2MB avail=200MB free=50MB cached=100MB swapfree=300MB swaptotal=787MB zram-orig=500MB zram-compr=100MB zram-used=110MB$' || fail "mem line: $(sed -n 1p "$W/heap.log")"
proc 100 com.big.heap 470; heap_tick 1005; heap_tick 1006; wait      # 冷却里（离上次不到 30 秒，不发）也照记 90% 那一行
[ "$(n "$W/heap.log" ' mem pkg=.* stage=90 ')" = 1 ] && [ "$(n "$W/heap.log" ' mem pkg=')" = 2 ] || fail "mem line at 90%: $(grep -c ' mem pkg=' "$W/heap.log")"
[ "$(n "$T/adb.calls")" = 1 ] || fail "mem line must not change when trims are sent"
proc 100 com.big.heap 300; heap_tick 2000; proc 100 com.big.heap 480; heap_tick 2020; wait
[ "$(n "$W/heap.log" ' mem pkg=')" = 2 ] || fail "same process crossing the mark again must not log mem again"
rm -rf "$HT_PROC/100"; proc 200 com.big.heap 480; heap_tick 2400; wait
[ "$(n "$W/heap.log" ' mem pkg=com.big.heap pid=200 stage=90 ')" = 1 ] || fail "a new process should get its own mem line"
# 老内核：三个分开的节点、两个设备相加、没有 MemAvailable
rm -rf "$HT_SYSBLK"; mkdir -p "$HT_SYSBLK/zram0" "$HT_SYSBLK/zram1"; meminfo noavail
for z in 0 1; do echo 104857600 > "$HT_SYSBLK/zram$z/orig_data_size"; echo 31457280 > "$HT_SYSBLK/zram$z/compr_data_size"; echo 36700160 > "$HT_SYSBLK/zram$z/mem_used_total"; done
[ "$(heap_mem)" = "avail=- free=50MB cached=100MB swapfree=300MB swaptotal=787MB zram-orig=200MB zram-compr=60MB zram-used=70MB" ] || fail "heap_mem (separate nodes): $(heap_mem)"
rm -f "$HT_SYSBLK/zram1/mem_used_total"; echo garbage > "$HT_SYSBLK/zram0/orig_data_size"
[ "$(heap_mem)" = "avail=- free=50MB cached=100MB swapfree=300MB swaptotal=787MB zram=none" ] || fail "heap_mem (broken nodes): $(heap_mem)"
rm -rf "$HT_SYSBLK" "$HT_PROC/meminfo"
[ "$(heap_mem)" = "avail=- free=0MB cached=0MB swapfree=0MB swaptotal=0MB zram=none" ] || fail "heap_mem (nothing readable): $(heap_mem)"

# 12. 诊断包的地址空间一段
printf '%s\n' '12c00000-32c00000 rw-p 00000000 00:01 3041       /memfd:ashmem-dalvik-main space (deleted)' \
    '40000000-40100000 r-xp 00000000 b3:01 77         /system/lib/libart.so' \
    '40100000-40900000 rw-p 00000000 00:01 3099       /memfd:ashmem-dalvik-large object space allocation (deleted)' \
    '50900000-51100000 rw-p 00000000 00:01 3100       /memfd:ashmem-dalvik-large object space allocation (deleted)' \
    '51100000-51200000 rw-p 00000000 00:00 0 ' \
    'be000000-be100000 rw-p 00000000 00:00 0          [stack]' \
    'ffff0000-ffff1000 r-xp 00000000 00:00 0          [vectors]' > "$HT_PROC/200/maps"
_v=$(heap_vm 200)
echo "$_v" | sed -n 1p | grep -q '^status: VmSize=1900000kB VmRSS=[0-9]*kB VmSwap=3000kB$' || fail "heap_vm status line: $_v"
echo "$_v" | sed -n 2p | grep -q '^maps: count=6 mapped=531MB anonymous=530MB large-objects=2/16MB | between 12c00000 and be100000: free=2210MB largest-hole=1742MB at 51200000$' || fail "heap_vm maps line: $_v"
[ -z "$(heap_vm 999)" ] || fail "heap_vm of a vanished pid should print nothing"
for h in pw6 k49 legacy; do grep -q 'type heap_vm >/dev/null 2>&1 && heap_vm "\$dg_pp"' "host/$h/boot/lib/watchdog.sh" || fail "$h diag_save does not call heap_vm"; done

if [ -z "$HT_BB" ] && command -v busybox >/dev/null 2>&1 && busybox ash -c 'exit 0' 2>/dev/null && busybox awk 'BEGIN { exit 0 }' 2>/dev/null; then
    HT_BB=1 busybox ash "$0" || exit 1
    echo "heap-trim: ok (sh + busybox ash/awk)"
elif [ -z "$HT_BB" ]; then
    echo "heap-trim: ok (no busybox here: BusyBox pass skipped)"
fi
exit 0
