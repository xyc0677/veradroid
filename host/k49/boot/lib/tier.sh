# SPDX-License-Identifier: GPL-3.0-or-later
# 首次开机实测自动分档（三条线同一份文件：host/{pw6,k49,legacy}/boot/lib/tier.sh）。
#
# 为什么：同一个包要跑在 256 MB 单核 A9（PW2 / KT2）到 1 GB 多核（PW6 / KS）上。机型文件（models/*.conf）只覆盖认得出来的机型，
# 认不出的机型、同型号不同批次的存储 / 降频，都只能用一套内置默认值。这里在第一次启动时用不到 20 秒量一下这台机器，
# 再和内存一起定一个档位，档位只给“没人写过的键”填默认值。
#
# 档位（tier_pick）：
#   T4  内存 < 400 MB（256 MB 档：PW2、KT2）
#   T3  512 MB 档，老内核（< 4.9）且单核（PW3 / KV / PW4 / KT4 / Oasis 1 …），或 T2 的测速明显慢（见 TIER_CPU_SLOW_KBPS / TIER_IO_SLOW_MS）
#   T2  512 MB 档，4.9+ 内核或多核（PW5 / KT5 / KT6 / Oasis 2/3）
#   T1  内存 >= 700 MB（1 GB：PW6、Scribe、Colorsoft…）
# 优先级（从高到低）：用户在设置里设过的（$SYS/settings.conf，settings_load 最后读）> 机型文件里写了的（硬件事实 / 实测调过的，
# tier_apply 看到就跳过）> 档位默认值（本文件 tier_table）> 内置默认值（settings_defaults）。所以档位不会和 models/*.conf 打架。
# 开关：TIER=auto（默认）| off（不用档位）| T1..T4（强制某一档，排障 / 对比用），写在 settings.conf。
#
# 测速（tier_bench，只在第一次、或内核 / 内存 / 测速版本变了时跑一次，结果在 $VD/state/tier.bench，诊断包里是 veradroid-tier.txt）：
#   CPU_MD5_KBPS  单核：md5sum 8 MB（快的机器 32 MB），KB/s
#   MEM_MBPS      内存写带宽：dd /dev/zero → /dev/null 128 MB，MB/s（内核 clear_user，粗略）
#   IO_SEQ_MBPS   /mnt/base-us 上最大的文件随机位置顺序读 8 MB，MB/s（文件可能部分在页缓存里，偏乐观）
#   IO_RAND_MS    同一个文件 16 次随机 4 KB 读，扣掉 dd 自己的启动时间后平均每次 ms
#   EPD_DU_MS / EPD_GC16_MS  FBInk 整屏 DU / GC16 刷新一次（等刷完）的耗时，取不到就空
# 时间用 /proc/uptime（10 ms 精度）；每一项开始前看总耗时，超过 TIER_BUDGET_CS（默认 1500 = 15 s）就跳过后面的项。
# 阈值（TIER_CPU_SLOW_KBPS 等）是保守的占位值：只在明显异常（降频、坏存储）时降档；用诊断包里的 veradroid-tier.txt 积累真机数据后再校准。

TIER_BENCH_VER=1
TIER_CPU_SLOW_KBPS=${TIER_CPU_SLOW_KBPS:-6000}     # T2 → T3：md5 低于 6 MB/s（1 GHz A7/A53 大约是它的 3–6 倍，估计值，待真机数据校准）
TIER_IO_SLOW_MS=${TIER_IO_SLOW_MS:-20}             # T2 → T3：随机 4 KB 读平均超过 20 ms（正常 eMMC 1 ms 内）
TIER_T1_CPU_MIN_KBPS=${TIER_T1_CPU_MIN_KBPS:-4000} # T1 → T2：1 GB 机器 CPU 慢得离谱时
TIER_BUDGET_CS=${TIER_BUDGET_CS:-1500}

# 每一档补哪些默认值（只补 settings_load 里机型文件和用户都没写的键）。
#   VDMEMD_MS        vdmemd 活动时扫描间隔（-i，默认 250 ms）：单核上 /proc 全量扫描本身就吃 CPU（docs/perf-sys.md 第 3 项）
#   PROC_LIMIT       ActivityManager 后台进程上限（常驻应用数；这些老内核没有 lowmemorykiller）
#   MAX_STARTING_BG  同时在后台启动的进程数
#   ZRAM_MB          只给 256 MB 档（和 pw2.conf / kt2.conf 的实测值一致），其它档用各线原来的规则
#   APP_COMPILE      256 MB 不预编译（dex2oat 编大应用要 150–250 MB）
#   KFB_ANIM_MODE    翻页动画关
#   KFB_HZ           界面帧率（单核 30、256 MB 20，和 settings_load 的单核上限 / pw2.conf 一致）
#   刷新档（KFB_SMOOTH）三条线都不按档位改：没有真机数据说明哪一档在慢机器上更好；EPD_* 先记下来。
tier_table() {
    case "$1" in
        T1) echo "VDMEMD_MS=250" ;;
        T2) echo "VDMEMD_MS=250" ;;
        T3) printf '%s\n' VDMEMD_MS=400 PROC_LIMIT=4 MAX_STARTING_BG=2 KFB_ANIM_MODE=0 KFB_HZ=30 ;;
        T4) printf '%s\n' VDMEMD_MS=500 PROC_LIMIT=2 MAX_STARTING_BG=1 ZRAM_MB=160 APP_COMPILE=off KFB_ANIM_MODE=0 KFB_HZ=20 ;;
    esac
}

tier_memtotal_kb() { awk '/^MemTotal:/ { print $2; exit }' "${TIER_MEMINFO:-/proc/meminfo}" 2>/dev/null; }
tier_cores() {
    _tc=$(grep -c '^processor' "${TIER_CPUINFO:-/proc/cpuinfo}" 2>/dev/null)
    case "$_tc" in ''|0|*[!0-9]*) _tc=1 ;; esac
    echo "$_tc"
}
tier_kernel() { echo "${TIER_UNAME:-$(uname -r 2>/dev/null)}"; }
# 内核版本 >= 4.9 ？（"4.9.77-lab126" / "5.15.41-lab126" / "3.0.35-lab126"）
tier_kernel_new() {
    _tk=$(tier_kernel); _tma=${_tk%%.*}; _tr=${_tk#*.}; _tmi=${_tr%%[!0-9]*}
    case "$_tma" in ''|*[!0-9]*) return 1 ;; esac
    case "$_tmi" in ''|*[!0-9]*) _tmi=0 ;; esac
    [ "$_tma" -gt 4 ] || { [ "$_tma" = 4 ] && [ "$_tmi" -ge 9 ]; }
}

# tier_pick <MemTotal kB> <核数> <cpu md5 KB/s 或空> <随机读 ms 或空>：打印 "档位 原因"
tier_pick() {
    _mk=$1; _co=${2:-1}; _cpu=$3; _io=$4
    case "$_mk" in ''|*[!0-9]*) echo "T3 nomem"; return 0 ;; esac
    _mm=$((_mk / 1024))
    if [ "$_mm" -lt 400 ]; then echo "T4 ram=${_mm}MB"; return 0; fi
    if [ "$_mm" -ge 700 ]; then
        case "$_cpu" in ''|*[!0-9]*) ;; *) [ "$_cpu" -lt "$TIER_T1_CPU_MIN_KBPS" ] && { echo "T2 ram=${_mm}MB,cpu=${_cpu}KB/s<${TIER_T1_CPU_MIN_KBPS}"; return 0; } ;; esac
        echo "T1 ram=${_mm}MB"; return 0
    fi
    if [ "$_co" -ge 2 ] || tier_kernel_new; then
        case "$_cpu" in ''|*[!0-9]*) ;; *) [ "$_cpu" -lt "$TIER_CPU_SLOW_KBPS" ] && { echo "T3 ram=${_mm}MB,cpu=${_cpu}KB/s<${TIER_CPU_SLOW_KBPS}"; return 0; } ;; esac
        case "$_io" in ''|*[!0-9]*) ;; *) [ "$_io" -gt "$TIER_IO_SLOW_MS" ] && { echo "T3 ram=${_mm}MB,io=${_io}ms>${TIER_IO_SLOW_MS}"; return 0; } ;; esac
        echo "T2 ram=${_mm}MB,cores=$_co,kernel=$(tier_kernel)"; return 0
    fi
    echo "T3 ram=${_mm}MB,cores=$_co,kernel=$(tier_kernel)"
}

tier_now_cs() { awk '{ printf "%d\n", $1 * 100 }' "${TIER_UPTIME:-/proc/uptime}" 2>/dev/null; }
tier_val() { sed -n "s/^$1=//p" "$2" 2>/dev/null | tail -1; }
# 要不要测：没测过、测速版本变了、换了内核或内存（刷了固件 / 包装到另一台机器上）
tier_bench_needed() {
    _tf=${1:-$VD/state/tier.bench}
    [ -f "$_tf" ] || return 0
    [ "$(tier_val BENCH_VER "$_tf")" = "$TIER_BENCH_VER" ] || return 0
    [ "$(tier_val KERNEL "$_tf")" = "$(tier_kernel)" ] || return 0
    [ "$(tier_val MEMTOTAL_KB "$_tf")" = "$(tier_memtotal_kb)" ] || return 0
    return 1
}
# /mnt/base-us 上用来测读速度的文件：最大的 *.img / 系统盘镜像，至少 64 MB
tier_io_file() {
    _best=; _bs=0
    for _f in /mnt/base-us/*.img /mnt/base-us/system/*.img /mnt/base-us/veradroid/*.img "$SYS"/*.sqsh; do
        [ -f "$_f" ] || continue
        _s=$(stat -c %s "$_f" 2>/dev/null); case "$_s" in ''|*[!0-9]*) continue ;; esac
        [ "$_s" -gt "$_bs" ] && { _best=$_f; _bs=$_s; }
    done
    [ "$_bs" -ge 67108864 ] && echo "$_best"
}
tier_bench() {
    _out=${1:-$VD/state/tier.bench}
    _t0=$(tier_now_cs)
    _cpu=; _mem=; _seq=; _rand=; _du=; _gc=
    # CPU：md5 8 MB；不到 0.3 秒就换 32 MB 再量一次（快的机器 10 ms 精度不够）
    _a=$(tier_now_cs); dd if=/dev/zero bs=65536 count=128 2>/dev/null | md5sum >/dev/null 2>&1; _b=$(tier_now_cs)
    _d=$((_b - _a)); [ "$_d" -gt 0 ] || _d=1; _cpu=$((8192 * 100 / _d))
    if [ "$_d" -lt 30 ]; then
        _a=$(tier_now_cs); dd if=/dev/zero bs=65536 count=512 2>/dev/null | md5sum >/dev/null 2>&1; _b=$(tier_now_cs)
        _d=$((_b - _a)); [ "$_d" -gt 0 ] || _d=1; _cpu=$((32768 * 100 / _d))
    fi
    if [ $(( $(tier_now_cs) - _t0 )) -lt "$TIER_BUDGET_CS" ]; then
        _a=$(tier_now_cs); dd if=/dev/zero of=/dev/null bs=1048576 count=128 2>/dev/null; _b=$(tier_now_cs)
        _d=$((_b - _a)); [ "$_d" -gt 0 ] || _d=1; _mem=$((128 * 100 / _d))
    fi
    _iof=$(tier_io_file)
    if [ -n "$_iof" ] && [ $(( $(tier_now_cs) - _t0 )) -lt "$TIER_BUDGET_CS" ]; then
        _sz=$(( $(stat -c %s "$_iof") / 1048576 ))
        # 随机数：awk 按时间和 pid 播种（busybox 没有 $RANDOM 也行）
        set -- $(awk -v s="$$$(tier_now_cs)" -v n="$_sz" 'BEGIN { srand(s); printf "%d", rand() * (n - 16); for (i = 0; i < 16; i++) printf " %d", rand() * (n * 256 - 1); print "" }')
        _off=$1; shift
        _a=$(tier_now_cs); dd if="$_iof" of=/dev/null bs=1048576 skip="$_off" count=8 2>/dev/null; _b=$(tier_now_cs)
        _d=$((_b - _a)); [ "$_d" -gt 0 ] || _d=1; _seq=$((8 * 100 / _d))
        # 随机 4 KB：先量 16 次 dd 自己的开销，再量 16 次真读
        _a=$(tier_now_cs); for _r in "$@"; do dd if=/dev/zero of=/dev/null bs=4096 count=1 2>/dev/null; done; _b=$(tier_now_cs)
        _base=$((_b - _a))
        _a=$(tier_now_cs); for _r in "$@"; do dd if="$_iof" of=/dev/null bs=4096 skip="$_r" count=1 2>/dev/null; done; _b=$(tier_now_cs)
        _d=$((_b - _a - _base)); [ "$_d" -ge 0 ] || _d=0; _rand=$((_d * 10 / 16))
    fi
    # 屏幕：FBInk 整屏刷新（内容不变，DU 看不出来，GC16 闪一下），-w 等驱动刷完再返回；跑不起来就留空
    if [ -n "$FBINK" ] && [ -x "$FBINK" ] && [ "${TIER_EPD:-1}" = 1 ] && [ $(( $(tier_now_cs) - _t0 )) -lt "$TIER_BUDGET_CS" ]; then
        _a=$(tier_now_cs); if "$FBINK" -q -s -W DU -w >/dev/null 2>&1; then _b=$(tier_now_cs); _du=$(((_b - _a) * 10)); fi
        _a=$(tier_now_cs); if "$FBINK" -q -s -W GC16 -w >/dev/null 2>&1; then _b=$(tier_now_cs); _gc=$(((_b - _a) * 10)); fi
    fi
    _total=$(( ($(tier_now_cs) - _t0) * 10 ))
    _mk=$(tier_memtotal_kb); _co=$(tier_cores)
    set -- $(tier_pick "$_mk" "$_co" "$_cpu" "$_rand")
    mkdir -p "${_out%/*}" 2>/dev/null
    { echo "BENCH_VER=$TIER_BENCH_VER"
      echo "DATE=$(date '+%F %T' 2>/dev/null)"
      echo "MODEL=$(cat "$SYS/model" 2>/dev/null)${MODEL_SUB:+/$MODEL_SUB}"
      echo "KERNEL=$(tier_kernel)"
      echo "MEMTOTAL_KB=$_mk"
      echo "CORES=$_co"
      echo "CPU_MD5_KBPS=$_cpu"
      echo "MEM_MBPS=$_mem"
      echo "IO_FILE=$_iof"
      echo "IO_SEQ_MBPS=$_seq"
      echo "IO_RAND_MS=$_rand"
      echo "EPD_DU_MS=$_du"
      echo "EPD_GC16_MS=$_gc"
      echo "BENCH_MS=$_total"
      echo "TIER=$1"
      echo "TIER_WHY=$2"; } > "$_out.tmp" 2>/dev/null && mv -f "$_out.tmp" "$_out"
    type t >/dev/null 2>&1 && t "tier: bench ${_total} ms: cpu ${_cpu} KB/s, mem ${_mem} MB/s, io ${_seq} MB/s / ${_rand} ms, epd du ${_du} gc16 ${_gc} ms -> $1 ($2)"
    return 0
}
# veradroid.sh 在启动最前面调：需要时测一次（不到 20 秒；只第一次）。TIER=off 不测
tier_bench_maybe() {
    _tm=$(sed -n 's/^TIER=//p' "$SYS/settings.conf" 2>/dev/null | tail -1); [ -n "$_tm" ] || _tm=${TIER:-auto}
    [ "$_tm" = off ] && return 0
    tier_bench_needed || return 0
    tier_bench
}
# settings_load 在机型文件之后、settings.conf 之前调：tier_apply <这次读过的机型文件…>
# 设 TIER_ACTIVE / TIER_WHY / TIER_APPLIED，写 $W/tier.applied（诊断包、状态页看）
tier_apply() {
    TIER_ACTIVE=; TIER_WHY=; TIER_APPLIED=
    _tfiles=; for _f in "$@"; do [ -f "$_f" ] && _tfiles="$_tfiles $_f"; done   # 机型文件路径里没有空格（models/*.conf）
    _tm=$(sed -n 's/^TIER=//p' "$SYS/settings.conf" 2>/dev/null | tail -1); [ -n "$_tm" ] || _tm=${TIER:-auto}
    case "$_tm" in
        off|0) TIER_ACTIVE=off; TIER_WHY=setting ;;
        T1|T2|T3|T4) TIER_ACTIVE=$_tm; TIER_WHY=setting ;;
    esac
    if [ -z "$TIER_ACTIVE" ]; then
        _tf=$VD/state/tier.bench
        if ! tier_bench_needed "$_tf"; then
            TIER_ACTIVE=$(tier_val TIER "$_tf"); TIER_WHY="bench:$(tier_val TIER_WHY "$_tf")"
        fi
        case "$TIER_ACTIVE" in T1|T2|T3|T4) ;; *) set -- $(tier_pick "$(tier_memtotal_kb)" "$(tier_cores)" "" ""); TIER_ACTIVE=$1; TIER_WHY="ram:$2" ;; esac
    fi
    if [ "$TIER_ACTIVE" != off ]; then
        for _kv in $(tier_table "$TIER_ACTIVE"); do
            _k=${_kv%%=*}
            # 机型文件写了这个键（硬件事实 / 实测调过）：不碰
            [ -n "$_tfiles" ] && grep -qs "^$_k=" $_tfiles && continue
            # 用户设过：反正 settings.conf 最后读、会覆盖；这里也不记成“档位给的”
            grep -qs "^$_k=" "$SYS/settings.conf" && continue
            eval "$_k=\${_kv#*=}"
            TIER_APPLIED="$TIER_APPLIED $_kv"
        done
    fi
    [ -n "$W" ] && [ -d "$W" ] && echo "TIER=$TIER_ACTIVE WHY=$TIER_WHY APPLIED=${TIER_APPLIED# }" > "$W/tier.applied" 2>/dev/null
    return 0
}
