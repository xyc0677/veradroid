# SPDX-License-Identifier: GPL-3.0-or-later
# 后台应用 / 内存管理。host/pw6、host/k49、host/legacy 三份完全相同（tests/memkeep-test.sh 核对）。
#
# 1. lmkd 杀进程的门槛（LMK_MINFREE）
#    Android 7.1 的 lmkd（Kindle 5.x 内核没有内核 LMK，lmkd 用 memcg 压力事件）：空闲内存和文件缓存都低于某一档就杀
#    oom_adj 不小于那一档的进程。ActivityManager 按“内存 + 屏幕尺寸”选表，Kindle 的大屏选了大屏手机那一档：
#    文件缓存 < 126 MB 就杀 adj >= 300、< 144 MB 杀缓存的应用。1 GB 的 PW6 测试机（2026-11-18）上打开豆瓣阅读 / 晋江，
#    多看、微信读书、豆瓣自己都被杀（桌面 adj 100、输入法 adj 200 也只差一档）。有了 zram，文件缓存常年在 120–150 MB，
#    这张表等于“一打开大应用就清后台”。
#    512 MB（2026-11-21 改）：前台 / 可见 / 可感知仍是 8 / 12 / 16 MB，备份 32 MB、缓存的应用 56 / 64 MB（以前 20 / 24 / 32 MB）。
#    PW5 用户诊断：番茄 + 它的编译把交换区占满、zram 分配失败，内核一直在换页（49 次 page allocation failure），
#    可文件页（应用的代码，正在被反复读回来）一直在 32 MB 以上，按旧表一个后台进程也不杀，机器卡死到只能强制重启。
#    auto：< 700 MB 用小内存表；1 GB 用 24/32/40/48/80/96 MB（前台 / 可见（桌面）/ 可感知（输入法）/
#    备份 / 缓存）。测试机实测同样三个大应用：lmkd 一次都没杀，多看回去 0.9 s（以前冷启动 2.1 s）。
#    stock = 不改（原厂表）；也可以直接写 "页数:adj ..."（最多 6 对，1 页 = 4 KB）。
# 2. 第二块 zram（zram_extra）：zram0 已经在用（Kindle 自己开的，或者上次运行留下的，只能空着时改大小）而且比 ZRAM_MB 小，
#    用 hot_add 再加一块补上差额，不用 swapoff。只在 >= 700 MB 的机型上做（512 MB 机型有 zram_grow，压缩数据也占内存）。
# 3. 桌面 / 输入法不换出（MEM_KEEP）：放进单独的 memory cgroup（vdkeep，swappiness 0），回桌面、弹键盘时不用从 zram
#    解压页面。只针对这两个（加上 MEM_KEEP_APPS），总共几十 MB。auto = >= 700 MB 的机型开。
# 4. 后台应用定时停止（BG_STOP_MIN / BG_STOP_APPS）：列出来的应用离开前台超过 N 分钟就
#    am force-stop（不停用包）。默认关（BG_STOP_MIN=0）；BG_STOP_APPS 逗号分隔的包名。
#    桌面 / 输入法 / 当前前台的应用永远不停。
#    每个应用也可以在桌面的“应用优化”页单独设（宿主在 $X/appknobs 声明选项，存进 settings.apps / 合并表 $X/appprof）：
#    KEEPALIVE=1 保持后台（也放进 vdkeep，不被定时停止）；BGSTOP=N 离开前台 N 分钟后停止（0 = 不停）。
# 5. 开机自启（BOOT_BLOCK）：第三方应用的开机广播接收器（BOOT_COMPLETED / LOCKED_BOOT_COMPLETED）
#    pm disable 掉，开机时不再自己起来、弹到桌面上面（稻壳阅读器的协议页盖住桌面，docs/TASKS.md）。闹钟 / 日历 / 待办类和
#    BOOT_ALLOW 里的包不动。关掉的记在 $SYS/bootblock.list，BOOT_BLOCK=0 时 pm enable 回来（本来就关着的不碰、不记）。默认开。
# 6. Wi-Fi 空闲关闭（WIFI_IDLE_OFF_MIN）：Android 在前台、Wi-Fi 收发低于 WIFI_IDLE_BPS 超过 N 分钟就关
#    Wi-Fi；之后前台一换应用 / 回桌面就重新打开。默认关（推送 / 同步会断）。
# 前台信号来自 appprof_fg（VeraHome 的 "fg <包名>"），这里只记时间：mem_fg。

# 读小文件不起进程（看门狗一轮里七成的外部命令是 $(cat 小文件)，走查 12-25）。每个用到的文件自己带一份定义：有的库会被单独引用。
# fis <文件> <值>：文件第一行等于这个值（代替 [ "$(cat f 2>/dev/null)" = v ]）；rd <变量> <文件>：第一行读进变量，读不了时变量为空并返回 1。
fis() { _fi=; [ -r "$1" ] && { read -r _fi < "$1"; } 2>/dev/null; [ "$_fi" = "$2" ]; }
rd() { eval "$1="; [ -r "$2" ] || return 1; { read -r "$1" < "$2"; } 2>/dev/null; return 0; }
lmk_targets() {
    case "${LMK_MINFREE:-auto}" in
        stock|off|0) return 1 ;;
        auto)
            if lowmem_ram 2>/dev/null; then echo "2048:0 3072:100 4096:200 8192:300 14336:900 16384:906"
            else echo "6144:0 8192:100 10240:200 12288:300 20480:900 24576:906"; fi ;;
        *)
            lt_n=0
            for lt_p in $LMK_MINFREE; do
                case "$lt_p" in *[!0-9:-]*|:*|*:|*:*:*|*-*-*) return 1 ;; *:*) ;; *) return 1 ;; esac
                lt_n=$((lt_n + 1))
            done
            [ $lt_n -ge 1 ] && [ $lt_n -le 6 ] || return 1
            echo "$LMK_MINFREE" ;;
    esac
}

# 把门槛发给 lmkd（afterboot 的 lmk_tune 和 watchdog 在 system_server 重启后调用）
lmk_send() {
    lt_t=$(lmk_targets) || { t "lmk: lmkd thresholds left as stock (LMK_MINFREE=${LMK_MINFREE})"; return 0; }
    [ -x "$VD/bin/vdlmk" ] || { t "lmk: vdlmk missing"; return 0; }
    lt_s=/proc/$P/root/dev/socket/lmkd
    lt_i=0; while [ ! -S "$lt_s" ] && [ $lt_i -lt 30 ]; do sleep 1; lt_i=$((lt_i + 1)); done
    if [ -S "$lt_s" ]; then
        # lmkd 正在重启 / 刚换连接时偶尔连不上：隔 2 / 4 秒再试（GitHub #28）。LMK_QUIET=1（看门狗的定时补发）只在失败时记日志
        lt_ok=
        for lt_w in 2 4 0; do
            if [ -n "${LMK_QUIET:-}" ]; then "$VD/bin/vdlmk" "$lt_s" $lt_t >/dev/null 2>&1; else "$VD/bin/vdlmk" "$lt_s" $lt_t >>$LOG 2>&1; fi && { lt_ok=1; break; }
            [ $lt_w = 0 ] || sleep $lt_w
        done
        if [ -n "$lt_ok" ]; then [ -n "${LMK_QUIET:-}" ] || t "lmk: lmkd thresholds set ($lt_t)"; else t "lmk: vdlmk failed (3 tries)"; fi
    else
        t "lmk: lmkd socket missing, kernel minfree only"
    fi
}

# 第二块 zram：补到 ZRAM_MB（见上面 2.）
zram_extra() {
    case "${ZRAM_EXTRA:-auto}" in 0|off) return 0 ;; auto) lowmem_ram 2>/dev/null && return 0 ;; esac
    [ "${ZRAM_MB:-0}" -gt 0 ] 2>/dev/null || return 0
    [ -w /sys/class/zram-control/hot_add ] || return 0
    grep -q '^/dev/zram0 ' /proc/swaps || return 0
    # 已经有别的 zram 交换区（上次运行加的，Kindle 重启前一直在）：不再加
    awk '$1 ~ /^\/dev\/zram[1-9][0-9]*$/ { f = 1 } END { exit !f }' /proc/swaps && return 0
    ze_have=$(awk '$1 == "/dev/zram0" { print int($3 / 1024) }' /proc/swaps)
    ze_need=$((ZRAM_MB - ${ze_have:-0}))
    [ "$ze_need" -ge 64 ] || return 0
    ze_n=$(cat /sys/class/zram-control/hot_add 2>/dev/null)
    case "$ze_n" in ''|*[!0-9]*) t "zram: hot_add failed"; return 0 ;; esac
    ze_b=/sys/block/zram$ze_n
    ze_d=$(cat $ze_b/dev 2>/dev/null)
    [ -e /dev/zram$ze_n ] || { [ -n "$ze_d" ] && mknod /dev/zram$ze_n b ${ze_d%%:*} ${ze_d##*:} 2>/dev/null; }
    type zram_algo_lz4 >/dev/null 2>&1 && zram_algo_lz4 "$ze_b"
    if echo ${ze_need}M > $ze_b/disksize && mkswap /dev/zram$ze_n >/dev/null 2>&1 && swapon -p 100 /dev/zram$ze_n 2>/dev/null; then
        t "zram: zram0 busy at ${ze_have}MB, added zram$ze_n ${ze_need}MB (total ${ZRAM_MB}MB)"
    else
        echo 1 > $ze_b/reset 2>/dev/null; echo $ze_n > /sys/class/zram-control/hot_remove 2>/dev/null
        t "zram: could not add zram$ze_n"
    fi
    return 0
}

MEMKEEP_CG=/sys/fs/cgroup/memory/vdkeep
mem_keep_on() {
    case "${MEM_KEEP:-auto}" in 0|off) return 1 ;; auto) lowmem_ram 2>/dev/null && return 1 ;; esac
    return 0
}
# 桌面 / 输入法放进 vdkeep（进程号变了才写；进程没了 cgroup 自己就空了）。watchdog 每 20 秒、回桌面时各一次
mem_keep_tick() {
    mem_keep_on || return 0
    mk_r=${MEMKEEP_CG%/*}
    [ -f $mk_r/memory.swappiness ] || return 0
    if [ ! -d $MEMKEEP_CG ]; then
        mkdir $MEMKEEP_CG 2>/dev/null || return 0
        echo 0 > $MEMKEEP_CG/memory.swappiness 2>/dev/null
        echo 1 > $MEMKEEP_CG/memory.move_charge_at_immigrate 2>/dev/null
        t "memkeep: cgroup vdkeep (swappiness 0) for home / ime${MEM_KEEP_APPS:+ / $MEM_KEEP_APPS}"
    fi
    _mk_up=
    if [ -r "${WIFI_UPTIME:-/proc/uptime}" ]; then
        read -r _mk_up _ < "${WIFI_UPTIME:-/proc/uptime}" 2>/dev/null; _mk_up=${_mk_up%%.*}
        case "$_mk_up" in ''|*[!0-9]*) _mk_up= ;; esac
    fi
    if [ -n "$_mk_up" ] && [ -r $W/memkeep.t ]; then
        read -r _mk_pt _ < $W/memkeep.t 2>/dev/null
        case "$_mk_pt" in ''|*[!0-9]*) _mk_pt= ;; esac
        [ -n "$_mk_pt" ] && [ "$_mk_up" -ge "$_mk_pt" ] && [ $((_mk_up - _mk_pt)) -lt 60 ] && return 0
    fi
    [ -n "$_mk_up" ] && echo "$_mk_up" > $W/memkeep.t
    for mk_p in com.veradroid.home com.veradroid.ime $(echo "$MEM_KEEP_APPS" | tr ',' ' ') $(mem_knob_pkgs KEEPALIVE 1); do
        for mk_id in $(pidof "$mk_p" 2>/dev/null); do
            grep -qx "$mk_id" $MEMKEEP_CG/cgroup.procs 2>/dev/null || echo "$mk_id" > $MEMKEEP_CG/cgroup.procs 2>/dev/null
        done
    done
    return 0
}
# 停止时：先解冻所有被冻结的后台应用，再删掉 cgroup（Android 的进程都已经退出，空的才删得掉）
mem_keep_off() { bg_thaw_all; [ -d $MEMKEEP_CG ] && rmdir $MEMKEEP_CG 2>/dev/null; [ -d "$MEMFG_CG" ] && rmdir "$MEMFG_CG" 2>/dev/null; [ -d "$MEMSQ_CG" ] && { mem_squeeze_open; rmdir "$MEMSQ_CG" "$MEMSF_CG" 2>/dev/null; }; return 0; }

MEMFG_CG=${MEMFG_CG:-/sys/fs/cgroup/memory/vdfg}
# 512MB 等内存紧张机型的前台应用防换出保护（#521 / #483）：
# 只把当前前台第三方阅读应用临时放进 vdfg（swappiness=10，降低唤醒期 kswapd0 猛烈换出热页的风险，
# 同时保留极端内存压力下的回收能力不致 OOM）；切回桌面或切换应用时把旧前台迁回根 cgroup。
mem_fg_protect() {
    [ "${MEM_FG_PROTECT:-1}" != 0 ] || return 0
    mfp_r=${MEMFG_CG%/*}
    [ -f "$mfp_r/memory.swappiness" ] && [ -w "$mfp_r/cgroup.procs" ] || return 0
    mfp_force=0
    mfp_pkg=$1
    if [ "$mfp_pkg" = force ]; then
        mfp_force=1
        mfp_pkg=$2
    fi
    [ -n "$mfp_pkg" ] || rd mfp_pkg "$W/memfg.cur"
    case "$mfp_pkg" in
        ''|home|com.veradroid.home|com.veradroid.ime)
            mem_squeeze_open   # 正在压的时候回桌面：马上撤掉上限
            # cgroup 的文件大小永远是 0，[ -s ] 恒不成立（以前就这样判断，切回桌面后旧应用一直留在组里）
            for mfp_id in $(cat "$MEMFG_CG/cgroup.procs" 2>/dev/null); do echo "$mfp_id" > "$mfp_r/cgroup.procs" 2>/dev/null; done
            rm -f "$W/memfg.prot"
            return 0 ;;
    esac
    if [ ! -d "$MEMFG_CG" ]; then
        mkdir "$MEMFG_CG" 2>/dev/null || return 0
        echo "${MEM_FG_SWAPPINESS:-10}" > "$MEMFG_CG/memory.swappiness" 2>/dev/null
        echo 1 > "$MEMFG_CG/memory.move_charge_at_immigrate" 2>/dev/null
    fi
    mfp_pids=$(bg_pkg_pids "$mfp_pkg")
    [ -n "$mfp_pids" ] || return 0
    if [ "$mfp_force" != 1 ] && [ "$(cat "$W/memfg.prot" 2>/dev/null)" = "$mfp_pkg" ]; then
        mfp_miss=0
        for mfp_id in $mfp_pids; do
            grep -qx "$mfp_id" "$MEMFG_CG/cgroup.procs" 2>/dev/null || { mfp_miss=1; break; }
        done
        [ "$mfp_miss" = 0 ] && return 0
    fi
    mfp_keep=" $(printf '%s' "$mfp_pids" | tr '\n' ' ') "
    for mfp_old in $(cat "$MEMFG_CG/cgroup.procs" 2>/dev/null); do
        case "$mfp_keep" in *" $mfp_old "*) continue ;; esac
        echo "$mfp_old" > "$mfp_r/cgroup.procs" 2>/dev/null
    done
    for mfp_id in $mfp_pids; do
        grep -qx "$mfp_id" "$MEMFG_CG/cgroup.procs" 2>/dev/null || echo "$mfp_id" > "$MEMFG_CG/cgroup.procs" 2>/dev/null
    done
    echo "$mfp_pkg" > "$W/memfg.prot" 2>/dev/null
    return 0
}

# ---- 读书时把闲着的程序压进 zram（MEM_SQUEEZE，#701）----
# 4.x 内核回收内存时，只要“不活跃的文件页”还够多，就只丢文件页、一点匿名内存都不换出去（get_scan_count 的 SCAN_FILE 分支，
# 这时 swappiness 设成多少都没有用）。512 MB 机型上读书就成了：应用自己的代码和书一遍遍丢掉又重读，桌面、输入法那几十 MB 冷内存
# 却一直占着，zram 空着。#701 的真机日志：文件页重读 760 万次（约 30 GB），zram 只用了三分之一。
# 模拟器（4.1 内核 / 492 MB，tests 之外的手工实验，三轮）：把后台 130 MB 压进 zram 以后，一次翻页从平均 1.0–1.1 秒降到 11 毫秒，
# 缺页从 2.3 万次降到 100–250 次，压一次约 1.6 秒。
# 做法：前台是第三方应用、这一轮（20 秒）文件页重读超过 MEM_SQUEEZE_REFAULT 页，就把桌面 / 输入法 / 缓存着的后台应用临时放进 vdsq 组，
# 组的上限压一下马上撤掉、进程挪回原处。只是换出去，不停、不杀；用到时自己换回来。两次之间至少隔 MEM_SQUEEZE_GAP 秒。
# 闲着的程序腾不出多少（< MEM_SQUEEZE_IDLE_OK KB）时，再把前台应用自己长期不碰的内存也压掉（最多三分之一，vdsf 组；书页位图、打开过的
# 旧页面）：同样因为 SCAN_FILE，内核自己不会去动它们。PW4 模拟器整机（4.1 内核 / 490 MB，合成负载 175 MB 匿名 + 70 MB 文件）：
# 只压闲着的程序 1314 -> 1257 毫秒 / 次（没有用），再压前台 48 MB（179 -> 131 MB）以后回到几毫秒，
# 文件页重读从 168 秒 24 万次降到 80 秒 2300 次；压一次约 1.2 秒。
# 保护：应用到前台满 60 秒才做（不在打开应用的时候添乱）；不低于 MEM_SQUEEZE_FG_MIN KB；同一个应用一次最多 MEM_SQUEEZE_FG_MAX 回。
MEMSQ_CG=${MEMSQ_CG:-/sys/fs/cgroup/memory/vdsq}
MEMSF_CG=${MEMSF_CG:-${MEMSQ_CG%/*}/vdsf}
mem_squeeze_open() { for mq_g in "$MEMSQ_CG" "$MEMSF_CG"; do [ -d "$mq_g" ] && echo -1 > "$mq_g/memory.limit_in_bytes" 2>/dev/null; done; return 0; }
mem_squeeze_release() {
    mem_squeeze_open
    for mq_g in "$MEMSQ_CG" "$MEMSF_CG"; do
        [ -d "$mq_g" ] || continue
        # cgroup 的文件大小永远是 0，不能用 [ -s ] 判断；先整个读出来再挪（边读边挪会漏）
        for mq_id in $(cat "$mq_g/cgroup.procs" 2>/dev/null); do echo "$mq_id" > "${mq_g%/*}/cgroup.procs" 2>/dev/null; done
        # 留在组里的页（根组不收挪过去的账）按普通页对待
        cat "${mq_g%/*}/memory.swappiness" > "$mq_g/memory.swappiness" 2>/dev/null
    done
    return 0
}
mem_squeeze_group() { # 组目录：建好、不设上限、只挪匿名页的账、尽量换出
    [ -d "$1" ] || mkdir "$1" 2>/dev/null || return 1
    echo -1 > "$1/memory.limit_in_bytes" 2>/dev/null
    echo 1 > "$1/memory.move_charge_at_immigrate" 2>/dev/null
    echo 100 > "$1/memory.swappiness" 2>/dev/null
    echo 1 > "$1/memory.oom_control" 2>/dev/null   # 压的那一下正好要内存：等一下，不杀
    return 0
}
# 要压的进程：桌面 / 输入法 / 媒体存储，加上缓存着的后台应用（uid >= 10000、oom_score_adj >= 900）；前台应用和它的子进程不碰
mem_squeeze_pids() { # 前台包名
    mem_keep_on 2>/dev/null || pidof com.veradroid.home com.veradroid.mini com.veradroid.ime 2>/dev/null | tr ' ' '\n'
    pidof android.process.media 2>/dev/null | tr ' ' '\n'
    mq_fg=" $(bg_pkg_pids "$1" | tr '\n' ' ') "
    for mq_p in "${MEMSQ_PROC:-/proc}"/[0-9]*; do
        mq_a=; read -r mq_a < "$mq_p/oom_score_adj" 2>/dev/null
        [ "${mq_a:-0}" -ge 900 ] 2>/dev/null || continue
        case "$mq_fg" in *" ${mq_p##*/} "*) continue ;; esac
        [ "$(stat -c %u "$mq_p" 2>/dev/null || echo 0)" -ge 10000 ] 2>/dev/null && echo "${mq_p##*/}"
    done
}
mem_squeeze_run() { # 前台包名 这一轮的重读页数 前台：0 不动 / 1 先清标记 / 2 可以压了
    mem_squeeze_group "$MEMSQ_CG" || return 0
    mq_n=0; mq_got=0
    for mq_id in $(mem_squeeze_pids "$1" | sort -un); do echo "$mq_id" > "$MEMSQ_CG/cgroup.procs" 2>/dev/null && mq_n=$((mq_n + 1)); done
    mq_u0=$(kui_kb_of "$MEMSQ_CG/memory.usage_in_bytes")
    if [ "$mq_n" -gt 0 ] && [ "$mq_u0" -ge "${MEM_SQUEEZE_MIN_KB:-12288}" ]; then
        mq_l=$((mq_u0 / 4)); [ $mq_l -lt 8192 ] && mq_l=8192
        echo $((mq_l * 1024)) > "$MEMSQ_CG/memory.limit_in_bytes" 2>/dev/null
        mem_squeeze_open
        mq_u1=$(kui_kb_of "$MEMSQ_CG/memory.usage_in_bytes"); mq_got=$((mq_u0 - mq_u1))
        t "memsq: $1 re-read $2 file pages in one round: $mq_n idle processes $mq_u0 KB -> $mq_u1 KB resident"
    fi
    mem_squeeze_release
    [ "$mq_got" -lt "${MEM_SQUEEZE_IDLE_OK:-40960}" ] && case "${3:-0}" in 1) mem_squeeze_mark "$1" ;; 2) mem_squeeze_fg "$1" "$2" ;; esac
    return 0
}
# 应用自己的内存分两步压（#682：以前直接压三分之一。内核平时不扫匿名页，“用过”的标记全亮着，分不出冷热，把翻页要用的也压了出去：
# KO3 真机压掉 38 MB 后，下一次翻页换回 53 MB、7–8 秒）：
#   1) 清掉它的“用过”标记，记下时间；2) 用户又翻了几页以后看 smaps，这期间没碰过的才是冷的，只压冷的八成，冷的不多就不压。
# 要写 1（全部页）：Java 堆是带文件名的私有映射，写 2 会跳过它。压完还看换回来多少（mem_squeeze_check），多了这个应用就不再压。
mem_squeeze_mark() { # 前台包名：清标记
    mq_n=0
    for mq_id in $(bg_pkg_pids "$1"); do echo 1 > "${MEMSQ_PROC:-/proc}/$mq_id/clear_refs" 2>/dev/null && mq_n=$((mq_n + 1)); done
    [ "$mq_n" -gt 0 ] || return 0
    echo "$1 $(date +%s)" > "$W/memsf.mark"
    return 0
}
# 标记以后用户还在操作吗（最近一次摸屏 / 按键比标记晚 MEM_SQUEEZE_MARK_S 秒以上）：停着没翻页的时候什么都像是冷的，不能算
mem_squeeze_marked() { # 前台包名：0 = 可以量冷热了；1 = 还没标记；2 = 标记了，还要等
    mq_mp=; mq_mt=; { read -r mq_mp mq_mt < "$W/memsf.mark"; } 2>/dev/null
    [ "$mq_mp" = "$1" ] && [ -n "$mq_mt" ] || return 1
    for mq_tt in $(stat -c %Y "$W/lastinput" "$X/lasttouch" 2>/dev/null); do
        [ "$mq_tt" -ge $((mq_mt + ${MEM_SQUEEZE_MARK_S:-25})) ] 2>/dev/null && return 0
    done
    return 2
}
mem_squeeze_cold() { # 进程号…：没碰过的匿名内存（KB）。一段映射里文件页和匿名页混着时按“碰过”算
    for mq_id in "$@"; do cat "${MEMSQ_PROC:-/proc}/$mq_id/smaps" 2>/dev/null; done |
        awk '$1 == "Referenced:" { r = $2 } $1 == "Anonymous:" { if ($2 > r) c += $2 - r } END { printf "%d", c }'
}
mem_squeeze_fg() { # 前台包名 这一轮的重读页数
    mq_pp=$(bg_pkg_pids "$1"); mq_cold=$(mem_squeeze_cold $mq_pp); rm -f "$W/memsf.mark"
    mq_cut=$((mq_cold * 4 / 5))
    if [ "$mq_cut" -lt "${MEM_SQUEEZE_FG_COLD:-12288}" ]; then t "memsq: $1 itself: only $mq_cold KB untouched since the mark, left alone"; return 0; fi
    mem_squeeze_group "$MEMSF_CG" || return 0
    mq_n=0
    for mq_id in $mq_pp; do echo "$mq_id" > "$MEMSF_CG/cgroup.procs" 2>/dev/null && mq_n=$((mq_n + 1)); done
    mq_u0=$(kui_kb_of "$MEMSF_CG/memory.usage_in_bytes"); mq_l=$((mq_u0 - mq_cut))
    [ $mq_l -lt $((mq_u0 * 2 / 3)) ] && mq_l=$((mq_u0 * 2 / 3))
    if [ "$mq_n" -gt 0 ] && [ "$mq_l" -ge "${MEM_SQUEEZE_FG_MIN:-65536}" ]; then
        # 压之前再看一眼：这会儿已经回桌面 / 换了应用就算了
        mq_f=; { read -r mq_f < "$W/memfg.cur"; } 2>/dev/null
        if [ "$mq_f" = "$1" ]; then
            echo $((mq_l * 1024)) > "$MEMSF_CG/memory.limit_in_bytes" 2>/dev/null
            mem_squeeze_open
            mq_u1=$(kui_kb_of "$MEMSF_CG/memory.usage_in_bytes")
            t "memsq: $1 itself $mq_u0 KB -> $mq_u1 KB resident ($mq_cold KB untouched)"
            read -r mq_t _ < "${WIFI_UPTIME:-/proc/uptime}" 2>/dev/null
            echo "$1 ${mq_t%%.*} $(mem_squeeze_in) $(((mq_u0 - mq_u1) / 4))" > "$W/memsf.out"
        fi
    fi
    mem_squeeze_release
    mq_f=; { read -r mq_f < "$W/memfg.cur"; } 2>/dev/null
    [ "$mq_f" = "$1" ] && mem_fg_protect force "$1"   # 还在前台：放回前台保护组
    return 0
}
mem_squeeze_in() { # 换回来的总页数
    while read -r mq_k mq_v; do [ "$mq_k" = pswpin ] && { echo "$mq_v"; return 0; }; done < "${MEMSQ_VMSTAT:-/proc/vmstat}" 2>/dev/null
    echo 0
}
# 压完一分钟后看账：换回来的超过压出去的一半，说明压错了，这个应用这次开机不再压。已经切走的不算（回桌面本来就要换回来）
mem_squeeze_check() { # 现在的前台 现在的时间
    mq_op=; { read -r mq_op mq_ot mq_oi mq_on < "$W/memsf.out"; } 2>/dev/null
    [ -n "$mq_op" ] || return 0
    [ "$1" = "$mq_op" ] || { rm -f "$W/memsf.out"; return 0; }
    [ $(($2 - ${mq_ot:-0})) -ge 60 ] || return 0
    rm -f "$W/memsf.out"
    mq_b=$(($(mem_squeeze_in) - ${mq_oi:-0}))
    if [ "$mq_b" -gt $((${mq_on:-0} / 2)) ]; then
        _MEMSF_BAD="${_MEMSF_BAD:-} $1 "
        t "memsq: $1: $mq_b of $mq_on pages came back within $(($2 - mq_ot)) s, not squeezing this app again"
    else t "memsq: $1: $mq_b of $mq_on pages came back within $(($2 - mq_ot)) s"; fi
    return 0
}
kui_kb_of() { kk_v=0; read -r kk_v < "$1" 2>/dev/null; echo $((${kk_v:-0} / 1024)); }
# watchdog 每轮调一次（20 秒）；平时只读一遍 /proc/vmstat，不起子进程
mem_squeeze_tick() {
    [ "${MEM_SQUEEZE:-1}" != 0 ] && lowmem_ram 2>/dev/null && [ -f "${MEMSQ_CG%/*}/memory.swappiness" ] || return 0
    # 上一次还在压：等它；中途被杀掉的：把上限撤掉、进程挪回去
    if [ -f "$W/memsq.pid" ]; then
        mq_o=; read -r mq_o < "$W/memsq.pid" 2>/dev/null
        [ -n "$mq_o" ] && kill -0 "$mq_o" 2>/dev/null && return 0
        rm -f "$W/memsq.pid"; mem_squeeze_release
    fi
    read -r mq_t _ < "${WIFI_UPTIME:-/proc/uptime}" 2>/dev/null; mq_t=${mq_t%%.*}
    mq_f=; { read -r mq_f < "$W/memfg.cur"; } 2>/dev/null
    [ "$mq_f" = "${_MEMSF_P:-}" ] || { _MEMSF_P=$mq_f; _MEMSF_T0=$mq_t; _MEMSF_N=0; rm -f "$W/memsf.mark"; }
    [ -f "$W/memsf.out" ] && mem_squeeze_check "$mq_f" "$mq_t"
    mq_c=
    while read -r mq_k mq_v; do
        case "$mq_k" in workingset_refault|workingset_refault_file) mq_c=$mq_v; break ;; esac
    done < "${MEMSQ_VMSTAT:-/proc/vmstat}" 2>/dev/null
    [ -n "$mq_c" ] || return 0
    mq_pc=${_MEMSQ_LAST:-}; _MEMSQ_LAST=$mq_c
    [ -n "$mq_pc" ] || return 0
    mq_d=$((mq_c - mq_pc))
    [ "$mq_d" -ge "${MEM_SQUEEZE_REFAULT:-1500}" ] || return 0
    case "$mq_f" in ''|home|com.veradroid.*) return 0 ;; esac
    [ -n "${_MEMSQ_T:-}" ] && [ $((mq_t - _MEMSQ_T)) -lt "${MEM_SQUEEZE_GAP:-120}" ] && return 0
    # zram 剩得不多就不压（省得压到闪存上的换页文件里去）
    mq_s=$(awk '/zram/ { s += $3 - $4 } END { print int(s / 1024) }' "${MEMSQ_SWAPS:-/proc/swaps}" 2>/dev/null)
    [ "${mq_s:-0}" -ge "${MEM_SQUEEZE_ZRAM_MB:-64}" ] || return 0
    _MEMSQ_T=$mq_t
    mq_g1=0
    # 应用自己的内存：到前台满 MEM_SQUEEZE_FG_S（600）秒才压。以前满 60 秒就压：真机日志里微信读书刚启动 5 分钟内压的 5 次，4 次一分钟内
    # 大量换回（最多一次压出去 593 页、换回 12448 页，翻页卡 2–6 秒）——书、评论还在陆续用起来，这时分不出冷热（#815 的机器）。
    if [ "${MEM_SQUEEZE_FG:-1}" != 0 ] && [ $((mq_t - _MEMSF_T0)) -ge "${MEM_SQUEEZE_FG_S:-600}" ] && [ "$_MEMSF_N" -lt "${MEM_SQUEEZE_FG_MAX:-3}" ]; then
        case "${_MEMSF_BAD:-}" in *" $mq_f "*) ;; *)
            mem_squeeze_marked "$mq_f"
            case $? in
                0) mq_g1=2; _MEMSF_N=$((_MEMSF_N + 1)) ;;
                1) mq_g1=1; _MEMSQ_T=$((mq_t + 40 - ${MEM_SQUEEZE_GAP:-120})) ;;   # 清完标记 40 秒后就可以来看，不用等满间隔
                2) _MEMSQ_T=$((mq_t + 40 - ${MEM_SQUEEZE_GAP:-120})) ;;
            esac ;;
        esac
    fi
    # 应用刚到前台、这次还轮不到压它：满 60 秒就可以再来一次，不用等满间隔
    [ $((mq_t - _MEMSF_T0)) -lt 60 ] && _MEMSQ_T=$((_MEMSF_T0 + 60 - ${MEM_SQUEEZE_GAP:-120}))
    ( mem_squeeze_run "$mq_f" "$mq_d" "$mq_g1" ) 2>/dev/null 3>&- &   # 标准输出就是运行日志：别关，memsq 那一行要写进去
    echo $! > "$W/memsq.pid"
    return 0
}

# ---- 切换应用冻结后台（BG_FREEZE，默认关；实验开关）----
# 2026-11-25 用户诊断（PW6 微信读书）实证：Android 7.1 没有内核/AMS 级应用冻结协同，切走 1 秒直接 SIGSTOP
# 会打断 onStop/SQLite 提交（Activity stop timeout），60 秒内 TIME_TICK 广播必然触发 BroadcastQueue ANR 被 system_server
# SIGKILL，导致微信读书下载卡住与缓存书籍丢失（WRBook-wal 恢复 917 帧）。因此默认关闭；手动开启时也至少等待 BG_FREEZE_DELAY（15s）。
bg_pkg_pids() {
    awk -v p="$1" 'FNR == 1 { sub(/\0.*/, ""); if ($0 == p || index($0, p ":") == 1) { f = FILENAME; sub(/^\/proc\//, "", f); sub(/\/cmdline$/, "", f); print f } }' /proc/[0-9]*/cmdline 2>/dev/null
}
# 进程保护检查：任一子进程 oom_score_adj <= 200（前台 / 可见 / 可感知如前台服务 TTS、下载）即跳过冻结/停止
bg_pids_protected() {
    for bp_id in $1; do
        [ -r "/proc/$bp_id/oom_score_adj" ] || continue
        bp_adj=$(cat "/proc/$bp_id/oom_score_adj" 2>/dev/null)
        case "$bp_adj" in ''|*[!0-9-]*) continue ;; esac
        [ "$bp_adj" -le 200 ] 2>/dev/null && return 0
    done
    return 1
}
# 音频 / 蓝牙音频 / 下载 / 传书活跃检查（与 idle.sh / wifi_idle_tick 保持一致）
bg_audio_active() {
    [ "${VD_AUDIO:-0}" != 0 ] || [ -f "$W/audio.active" ] || [ -f "$W/bt.audio" ] && return 0
    grep -qs '^state: RUNNING' /proc/asound/card*/pcm*/sub*/status 2>/dev/null
}
bg_dl_active() {
    [ -f "$W/dl.active" ] || return 1
    bd_mt=$(stat -c %Y "$W/dl.active" 2>/dev/null || stat -f %m "$W/dl.active" 2>/dev/null || echo 0)
    bd_now=$(date +%s)
    [ $((bd_now - bd_mt)) -lt 35 ] 2>/dev/null
}
# 无线传书 / 无线 ADB / USB 传输 / 安装或预编译活跃检查
bg_transfer_active() {
    [ -f "$W/fwd.id" ] || [ -s "$W/fwd.port" ] || [ -f "$W/adbfwd.id" ] || [ -f "$W/usb.active" ] && return 0
    type pkg_busy >/dev/null 2>&1 && pkg_busy && return 0
    return 1
}
bg_freeze_skip() {
    case "$1" in
        ""|home|com.veradroid.*|android|com.android.*) return 0 ;;
        *bluetooth*|*tts*|*inputmethod*|*keyboard*|*ime|*ime.*|*download*|*syncthing*|*davx5*|*calibre*) return 0 ;;
    esac
    appprof_valid_pkg "$1" 2>/dev/null || return 0
    [ "$(mem_knob "$1" KEEPALIVE)" = 1 ] && return 0
    case ",${IDLE_FREEZE_EXCLUDE:-}," in *",$1,"*) return 0 ;; esac
    return 1
}
memfg_lock() {
    ml_self=$$; [ -r /proc/self/stat ] && read -r ml_self _ < /proc/self/stat 2>/dev/null || true
    ml_i=0
    while ! mkdir "$W/memfg.lock" 2>/dev/null; do
        rd ml_lp "$W/memfg.lock/pid"
        ml_stale=0
        if [ -n "$ml_lp" ] && ! kill -0 "$ml_lp" 2>/dev/null; then
            ml_stale=1
        else
            ml_mt=$(stat -c %Y "$W/memfg.lock" 2>/dev/null || stat -f %m "$W/memfg.lock" 2>/dev/null || echo 0)
            ml_now=$(date +%s)
            [ "$ml_mt" -gt 0 ] 2>/dev/null && [ $((ml_now - ml_mt)) -ge 15 ] 2>/dev/null && ml_stale=1
        fi
        if [ "$ml_stale" = 1 ]; then
            rm -rf "$W/memfg.lock" 2>/dev/null
            continue
        fi
        ml_i=$((ml_i + 1))
        [ "$ml_i" -ge 40 ] && return 1
        usleep 50000 2>/dev/null || sleep 1
    done
    echo "$ml_self" > "$W/memfg.lock/pid" 2>/dev/null
    return 0
}
memfg_unlock() {
    rm -rf "$W/memfg.lock" 2>/dev/null || true
}
bg_thaw_locked() {
    bt_p=$1
    [ -n "$bt_p" ] || return 0
    [ -s "$W/memfg.frozen" ] && grep -qxF "$bt_p" "$W/memfg.frozen" 2>/dev/null || return 0
    bt_pids=$(bg_pkg_pids "$bt_p")
    [ -n "$bt_pids" ] && kill -CONT $bt_pids 2>/dev/null
    _bp=$$; [ -r /proc/self/stat ] && read -r _bp _ < /proc/self/stat 2>/dev/null || true
    awk -v p="$bt_p" '$0 != p' "$W/memfg.frozen" > "$W/memfg.frozen.tmp.$_bp" 2>/dev/null && mv -f "$W/memfg.frozen.tmp.$_bp" "$W/memfg.frozen"
    [ -n "$bt_pids" ] && t "bgfreeze: thawed $bt_p"
    return 0
}
bg_thaw() {
    [ -n "$1" ] || return 0
    [ -s "$W/memfg.frozen" ] || return 0
    if memfg_lock; then
        bg_thaw_locked "$1"
        memfg_unlock
    else
        bg_thaw_locked "$1"
    fi
    return 0
}
bg_thaw_all_locked() {
    [ -s "$W/memfg.frozen" ] || { rm -f "$W/memfg.frozen"; return 0; }
    while read -r bta_p; do
        [ -n "$bta_p" ] || continue
        bta_pids=$(bg_pkg_pids "$bta_p")
        [ -n "$bta_pids" ] && kill -CONT $bta_pids 2>/dev/null
    done < "$W/memfg.frozen"
    rm -f "$W/memfg.frozen"
    t "bgfreeze: thawed all background apps"
    return 0
}
bg_thaw_all() {
    [ -s "$W/memfg.frozen" ] || { rm -f "$W/memfg.frozen"; return 0; }
    if memfg_lock; then
        bg_thaw_all_locked
        memfg_unlock
    else
        bg_thaw_all_locked
    fi
    return 0
}
bg_freeze_sweep() {
    if [ "${BG_FREEZE:-0}" != 1 ]; then bg_thaw_all; return 0; fi
    wake_in_grace && return 0
    bg_audio_active && return 0
    bg_dl_active && return 0
    bg_transfer_active && return 0
    [ -s "$W/memfg.bg" ] || return 0
    memfg_lock || return 0
    _bfp=$$; [ -r /proc/self/stat ] && read -r _bfp _ < /proc/self/stat 2>/dev/null || true
    bf_now=$(date +%s); bf_delay=${BG_FREEZE_DELAY:-15}
    if [ -s "$W/memfg.bg" ]; then
        while read -r bf_p bf_t; do
            rd bf_cur "$W/memfg.cur"
            [ "$bf_p" = "$bf_cur" ] && continue
            bg_freeze_skip "$bf_p" && continue
            [ -n "$bf_t" ] && [ $((bf_now - bf_t)) -lt "$bf_delay" ] 2>/dev/null && continue
            [ -s "$W/memfg.frozen" ] && grep -qxF "$bf_p" "$W/memfg.frozen" 2>/dev/null && continue
            bf_pids=$(bg_pkg_pids "$bf_p")
            [ -n "$bf_pids" ] || continue
            bg_pids_protected "$bf_pids" && continue
            [ "$bf_p" = "$(cat "$W/memfg.cur" 2>/dev/null)" ] && continue
            # 先更新记录再 SIGSTOP，防止刚 STOP 未落盘时应用切回前台导致 bg_thaw 漏解冻
            echo "$bf_p" >> "$W/memfg.frozen"
            if ! kill -STOP $bf_pids 2>/dev/null; then
                awk -v p="$bf_p" '$0 != p' "$W/memfg.frozen" > "$W/memfg.frozen.tmp.$_bfp" 2>/dev/null && mv -f "$W/memfg.frozen.tmp.$_bfp" "$W/memfg.frozen"
                continue
            fi
            # 二次复核：若在落盘与 SIGSTOP 间隙已切回前台，立刻解冻
            if [ "$bf_p" = "$(cat "$W/memfg.cur" 2>/dev/null)" ]; then
                kill -CONT $bf_pids 2>/dev/null
                bg_thaw_locked "$bf_p"
                continue
            fi
            t "bgfreeze: froze $bf_p ($(echo "$bf_pids" | wc -w | tr -d ' ') procs)"
        done < "$W/memfg.bg"
    fi
    memfg_unlock
    return 0
}

# 前台变了：立刻解冻新前台应用；记下上一个应用离开的时间（BG_STOP / BG_FREEZE 用），回桌面时顺便核对 vdkeep
mem_fg() {
    mf_new=$1; mf_locked=0; mf_changed=0; mf_sched=0
    memfg_lock && mf_locked=1
    rd mf_old "$W/memfg.cur"
    bg_thaw_locked "$mf_new"
    if [ "$mf_new" != "$mf_old" ]; then
        mf_changed=1
        launch_boost "$mf_new"; prewarm_note "$mf_new"     # 打开应用的头 3 秒 CPU 拉满；记下最近用过的应用（开机预热用）
        echo "$mf_new" > $W/memfg.cur
        _bp=$$; [ -r /proc/self/stat ] && read -r _bp _ < /proc/self/stat 2>/dev/null || true
        if [ -n "$mf_old" ] && [ "$mf_old" != home ]; then
            { awk -v p="$mf_old" '$1 != p' $W/memfg.bg 2>/dev/null; echo "$mf_old $(date +%s)"; } > "$W/memfg.bg.tmp.$_bp" && mv -f "$W/memfg.bg.tmp.$_bp" $W/memfg.bg
        fi
        [ -f $W/memfg.bg ] && awk -v p="$mf_new" '$1 != p' $W/memfg.bg > "$W/memfg.bg.tmp.$_bp" 2>/dev/null && mv -f "$W/memfg.bg.tmp.$_bp" $W/memfg.bg
        [ "${BG_FREEZE:-0}" = 1 ] && [ -s "$W/pid" ] && [ -s "$W/memfg.bg" ] && mf_sched=1
    fi
    [ "$mf_locked" = 1 ] && memfg_unlock
    [ "$mf_changed" = 1 ] || return 0
    # 不在打开应用的关键路径上（性能）：Wi-Fi 闲置唤醒（几次 lipc，最多等数秒）和桌面驻留检查放后台
    ( wifi_idle_wake; [ "$mf_new" = home ] && { rm -f $W/memkeep.t; mem_keep_tick; }; mem_fg_protect "$mf_new" ) </dev/null >/dev/null 2>&1 3>&- &
    if [ "$mf_sched" = 1 ]; then
        ( sleep "${BG_FREEZE_DELAY:-15}"; bg_freeze_sweep ) </dev/null >/dev/null 2>&1 &
    fi
    return 0
}

# 合并表（$X/appprof："<包名> b|u|ub <spec>"）里某个键的值：mem_knob <包名> <键>（只认精确的包名行）
mem_knob() { awk -v p="$1" -v k="$2" '$1 == p { n = split($3, a, ";"); for (i = 1; i <= n; i++) if (index(a[i], k "=") == 1) { print substr(a[i], length(k) + 2); exit } }' $X/appprof 2>/dev/null; }
# 某个键等于某个值的包：mem_knob_pkgs KEEPALIVE 1
mem_knob_pkgs() { awk -v k="$1" -v v="$2" '{ n = split($3, a, ";"); for (i = 1; i <= n; i++) if (a[i] == k "=" v) print $1 }' $X/appprof 2>/dev/null | grep -v '\*$'; }

# 桌面“应用优化”页上宿主管的选项：写 $X/appknobs.d/mem，appprof_publish 拼进 $X/appknobs
# （格式见 VeraHome AppDisplayActivity.Knob："键|标题|标签=值,..."，“跟随”桌面自己加）
mem_knobs() {
    mkdir -p $X/appknobs.d 2>/dev/null || return 0
    { echo "KEEPALIVE|保持后台（不被清理、不换出内存）|关=0,开=1"
      echo "BGSTOP|离开后自动停止（省内存）|不停=0,5 分钟=5,15 分钟=15,30 分钟=30,60 分钟=60"; } > $X/appknobs.d/mem.tmp 2>/dev/null &&
        chmod 644 $X/appknobs.d/mem.tmp && mv -f $X/appknobs.d/mem.tmp $X/appknobs.d/mem
    return 0
}

# 后台定时停止（watchdog 每 20 秒；冻结 / 屏保时 watchdog 不调用）。这个应用自己的 BGSTOP（分钟，0 = 不停）优先；
# 没设的看全局 BG_STOP_MIN + BG_STOP_APPS。KEEPALIVE=1 的永远不停。
bg_stop_tick() {
    wake_in_grace && return 0
    [ -s $W/memfg.bg ] || return 0
    bg_audio_active && return 0
    bg_dl_active && return 0
    bs_now=$(date +%s); rd bs_cur "$W/memfg.cur"
    while read -r bs_p bs_t; do
        case "$bs_p" in home|com.veradroid.home|com.veradroid.ime|"$bs_cur") continue ;; esac
        appprof_valid_pkg "$bs_p" 2>/dev/null || continue
        [ "$(mem_knob "$bs_p" KEEPALIVE)" = 1 ] && continue
        bs_m=$(mem_knob "$bs_p" BGSTOP)
        if [ -z "$bs_m" ]; then
            case ",$BG_STOP_APPS," in *",$bs_p,"*) bs_m=${BG_STOP_MIN:-0} ;; *) continue ;; esac
        fi
        [ "$bs_m" -gt 0 ] 2>/dev/null || continue
        [ $((bs_now - bs_t)) -ge $((bs_m * 60)) ] 2>/dev/null || continue
        bs_pids=$(bg_pkg_pids "$bs_p")
        [ -n "$bs_pids" ] && bg_pids_protected "$bs_pids" && continue
        bg_thaw "$bs_p"
        if type adb_sh_t >/dev/null 2>&1; then adb_sh_t 15 "am force-stop $bs_p"; else adb_sh "am force-stop $bs_p"; fi >/dev/null 2>&1 && t "bgstop: $bs_p stopped ($(( (bs_now - bs_t) / 60 )) min in background)"
        echo "$bs_p" >> $W/memfg.stopped
    done < $W/memfg.bg
    if [ -s $W/memfg.stopped ]; then
        _bp=$$; [ -r /proc/self/stat ] && read -r _bp _ < /proc/self/stat 2>/dev/null || true
        if memfg_lock; then
            awk 'NR == FNR { s[$1] = 1; next } !($1 in s)' $W/memfg.stopped $W/memfg.bg > "$W/memfg.bg.tmp.$_bp" 2>/dev/null && mv -f "$W/memfg.bg.tmp.$_bp" $W/memfg.bg
            memfg_unlock
        fi
        rm -f $W/memfg.stopped
    fi
    return 0
}

# ---- 开机自启（BOOT_BLOCK）----
# 不动的包：自己的、闹钟 / 日历 / 待办 / 提醒类（按包名猜），加上 BOOT_ALLOW（逗号分隔）
boot_block_allowed() {
    case "$1" in com.veradroid.*|android|com.android.*) return 0 ;; esac
    case "$1" in *clock*|*alarm*|*calendar*|*reminder*|*todo*|*ticktick*|*tasks*|*timer*) return 0 ;; esac
    case "$1" in com.ichi2.anki|com.microsoft.todos) return 0 ;; esac     # 复习 / 待办提醒
    case ",$BOOT_ALLOW," in *",$1,"*) return 0 ;; esac
    return 1
}
# dumpsys package r receiver 里 BOOT_COMPLETED / LOCKED_BOOT_COMPLETED 下面列的组件（包名/类名，类名可能以 . 开头）
boot_receivers() {
    adb_sh 'dumpsys package r receiver' 2>/dev/null | tr -d '\r' | awk '
        /^ *[A-Za-z0-9_.]+:$/ { a = $1; sub(/:$/, "", a); on = (a == "android.intent.action.BOOT_COMPLETED" || a == "android.intent.action.LOCKED_BOOT_COMPLETED"); next }
        on && NF >= 2 && $2 ~ /^[A-Za-z0-9_.]+\/[A-Za-z0-9_.$]+$/ { print $2 }' | sort -u
}
# 这个组件现在是不是被（应用或别人）关着：dumpsys package <包> 的 disabledComponents
boot_comp_disabled() {
    adb_sh "dumpsys package $1" 2>/dev/null | tr -d '\r' | awk -v c="$2" '
        /^ *disabledComponents:$/ { on = 1; next } on && /^ *[A-Za-z]+Components:$|^ *[A-Za-z].*:/ { on = 0 }
        on { gsub(/^ +| +$/, ""); if ($0 == c) f = 1 } END { exit !f }'
}
boot_block_apply() {
    bb_l=$SYS/bootblock.list
    if [ "${BOOT_BLOCK:-1}" != 1 ]; then
        [ -s $bb_l ] || return 0
        while read -r bb_c; do adb_sh "pm enable $bb_c" >/dev/null 2>&1; done < $bb_l
        t "bootblock: re-enabled $(wc -l < $bb_l) boot receivers (BOOT_BLOCK=${BOOT_BLOCK})"; rm -f $bb_l
        return 0
    fi
    bb_3=$(adb_sh 'pm list packages -3' 2>/dev/null | tr -d '\r' | sed -n 's/^package://p')
    [ -n "$bb_3" ] || return 0
    bb_n=0; touch $bb_l
    for bb_c in $(boot_receivers); do
        bb_p=${bb_c%%/*}
        printf '%s\n' "$bb_3" | grep -qx "$bb_p" || continue
        # 用户后来放进 BOOT_ALLOW 的：之前关掉的恢复
        if boot_block_allowed "$bb_p"; then
            grep -qxF "$bb_c" $bb_l && adb_sh "pm enable $bb_c" >/dev/null 2>&1 && { grep -vxF "$bb_c" $bb_l > $bb_l.tmp; mv -f $bb_l.tmp $bb_l; t "bootblock: $bb_c allowed again"; }
            continue
        fi
        # 已经是关着的（应用自己关的，比如 WorkManager 没活时的 RescheduleReceiver）：不碰、不记，恢复时才不会把它打开
        bb_cls=${bb_c#*/}; case "$bb_cls" in .*) bb_cls=$bb_p$bb_cls ;; esac
        grep -qxF "$bb_c" $bb_l || ! boot_comp_disabled "$bb_p" "$bb_cls" || continue
        # 每次开机都重新关一遍（WorkManager 之类会在运行时自己把接收器打开）；记录不重复
        adb_sh "pm disable $bb_c" 2>/dev/null | grep -q 'new state: disabled' || continue
        grep -qxF "$bb_c" $bb_l || { echo "$bb_c" >> $bb_l; bb_n=$((bb_n + 1)); }
    done
    t "bootblock: $(wc -l < $bb_l) third-party boot receivers off ($bb_n new)"
    return 0
}

_wifi_status_sync() { type status_write >/dev/null 2>&1 && status_write >/dev/null 2>&1 || true; }
# ---- Wi-Fi 空闲关闭（WIFI_IDLE_OFF_MIN）----
wifi_ssh_busy() {
    _ws_f=
    [ -r "${WIFI_PROC_NET_TCP:-/proc/net/tcp}" ] && _ws_f="${WIFI_PROC_NET_TCP:-/proc/net/tcp}"
    [ -r "${WIFI_PROC_NET_TCP6:-/proc/net/tcp6}" ] && _ws_f="${_ws_f:+$_ws_f }${WIFI_PROC_NET_TCP6:-/proc/net/tcp6}"
    [ -n "$_ws_f" ] || return 1
    awk '
        FNR == 1 { next }
        $4 == "01" {
            n = split($2, a, ":")
            if (n == 2 && a[2] ~ /^(08[Aa][Ee]|0016)$/ && a[1] !~ /^(0100007[Ff]|0000000000000000(0000000000000001|[Ff][Ff][Ff][Ff]00000100007[Ff]))$/) {
                found = 1; exit 0
            }
        }
        END { exit !found }
    ' $_ws_f 2>/dev/null
}
_wifi_busy_guard() {
    if [ -f $W/fwd.id ] || [ -f $W/adbfwd.id ] || [ -f $W/adb.until ] || wifi_ssh_busy; then
        return 0
    fi
    if [ -f $W/dl.active ]; then
        _wi_dl=$(stat -c %Y "$W/dl.active" 2>/dev/null || stat -f %m "$W/dl.active" 2>/dev/null || echo 0)
        [ $(( $(date +%s) - _wi_dl )) -lt 35 ] && return 0
    fi
    if type pkg_busy >/dev/null 2>&1 && pkg_busy; then
        return 0
    fi
    return 1
}
wifi_idle_tick() {
    [ "${WIFI_IDLE_OFF_MIN:-0}" -gt 0 ] 2>/dev/null || { rm -f $W/wifi.idle; return 0; }
    type wifi_dev >/dev/null 2>&1 && type wifi_set >/dev/null 2>&1 || return 0
    if [ -f $W/wifi.idleoff ]; then
        # 关掉以后又有人碰屏幕：开回来。以前只在换应用时开，一直在微信读书里看书、想查百科时就上不了网（#101，PW6 2.0.72）
        wi_lt=$(stat -c %Y "$X/lasttouch" 2>/dev/null || stat -f %m "$X/lasttouch" 2>/dev/null || echo 0)
        wi_ot=$(stat -c %Y "$W/wifi.idleoff" 2>/dev/null || stat -f %m "$W/wifi.idleoff" 2>/dev/null || echo 0)
        if [ "$wi_lt" -gt "$wi_ot" ] 2>/dev/null; then
            rm -f $W/wifi.idleoff $W/wifi.idle
            wifi_set 1 && { t "wifi: back on (screen touched after idle off)"; _wifi_status_sync; }
        fi
        return 0
    fi
    if _wifi_busy_guard; then
        rm -f $W/wifi.idle; return 0
    fi
    wi_d=$(wifi_dev)
    [ -d "${WIFI_SYS_NET:-/sys/class/net}/$wi_d" ] || { rm -f $W/wifi.idle; return 0; }
    read -r wi_now _ < "${WIFI_UPTIME:-/proc/uptime}" 2>/dev/null || wi_now=0
    wi_now=${wi_now%%.*}
    case "$wi_now" in ''|*[!0-9]*) wi_now=0 ;; esac
    wi_b=$(( $(cat "${WIFI_SYS_NET:-/sys/class/net}/$wi_d/statistics/rx_bytes" 2>/dev/null || echo 0) + $(cat "${WIFI_SYS_NET:-/sys/class/net}/$wi_d/statistics/tx_bytes" 2>/dev/null || echo 0) ))
    set -- $(cat $W/wifi.idle 2>/dev/null)        # 上次采样时间 字节数 开始空闲的时间
    if [ -z "$1" ]; then echo "$wi_now $wi_b $wi_now" > $W/wifi.idle; return 0; fi
    wi_dt=$((wi_now - $1)); wi_since=$3
    if [ "$wi_now" -lt "$1" ] 2>/dev/null || [ "$wi_b" -lt "$2" ] 2>/dev/null; then
        wi_since=$wi_now
    elif [ "$wi_dt" -gt 0 ] && [ $(( (wi_b - $2) / wi_dt )) -ge ${WIFI_IDLE_BPS:-512} ]; then
        wi_since=$wi_now
    fi
    echo "$wi_now $wi_b $wi_since" > $W/wifi.idle
    # 人还在用（这段时间里碰过屏幕，比如一直在翻页看书）：网络再闲也不关，免得要联网时 Wi-Fi 已经没了
    if [ -e "$X/lasttouch" ]; then
        wi_lt=$(stat -c %Y "$X/lasttouch" 2>/dev/null || stat -f %m "$X/lasttouch" 2>/dev/null || echo 0)
        [ $(( $(date +%s) - wi_lt )) -lt $((WIFI_IDLE_OFF_MIN * 60)) ] 2>/dev/null && return 0
    fi
    if [ $((wi_now - wi_since)) -ge $((WIFI_IDLE_OFF_MIN * 60)) ]; then
        if type wifi_state >/dev/null 2>&1 && [ "$(wifi_state 2>/dev/null)" = 0 ]; then
            rm -f $W/wifi.idle
            return 0
        fi
        wifi_set 0 && { touch $W/wifi.idleoff; rm -f $W/wifi.idle; t "wifi: idle ${WIFI_IDLE_OFF_MIN} min, turned off (on again at the next app switch)"; _wifi_status_sync; }
    fi
    return 0
}
wifi_idle_wake() {
    [ -f $W/wifi.idleoff ] || return 0
    rm -f $W/wifi.idleoff $W/wifi.idle
    type wifi_set >/dev/null 2>&1 && wifi_set 1 && { t "wifi: back on (app switch after idle off)"; _wifi_status_sync; }
    return 0
}

# 微信读书后台少被系统杀（性能，打开应用提速）：框架补丁 EinkConfig.oomCap 读 persist.vd.oomcap（"包:adj,..."，新进程建立时生效），
# 给它封顶 700（上一个应用档）。离开前台后不再落到 900+ 的缓存档，只有内存很紧（lmkd 300 档）时才杀，再点开基本是热启动
# （冷启动 4–9 秒 → 不到 1 秒）。OOM_CAP=none 关掉；OOM_CAP=“包:adj,...”自定。开机前写进 /data/property（init 读）。
oomcap_prepare() {
    case "${OOM_CAP:-auto}" in
        # 装着的微信读书排前面（含改名双开的）；属性值最长 91 个字符，放不下的不写
        auto) _oc="com.veradroid.ime:200"
              for _op in $(type weread_pkgs >/dev/null 2>&1 && weread_pkgs) com.tencent.weread.eink com.tencent.weread; do
                  case ",$_oc," in *",$_op:700,"*) continue ;; esac
                  [ $((${#_oc} + ${#_op} + 5)) -le 91 ] && _oc="$_oc,$_op:700"
              done ;;
        *[!A-Za-z0-9._:,]*) _oc="com.veradroid.ime:200" ;;
        *) _oc=$OOM_CAP ;;
    esac
    mkdir -p $SYS/data/property 2>/dev/null
    [ "$(cat $SYS/data/property/persist.vd.oomcap 2>/dev/null)" = "$_oc" ] && return 0
    [ -d $SYS/data/property/persist.vd.oomcap ] && rmdir $SYS/data/property/persist.vd.oomcap 2>/dev/null
    printf '%s' "$_oc" > $SYS/data/property/persist.vd.oomcap && chmod 600 $SYS/data/property/persist.vd.oomcap
    t "oomcap: $_oc"
}

# ---- 打开应用提速（docs/perf-launch.md）----
# 1. 开机后预热常用应用（APP_PREWARM=auto|off|0..3）。真机诊断包（PW6 / KT5 / KT6 等 20 台，12-08 ~ 12-17）里微信读书 43 次冷启动，
#    33 次是 Android 刚启动后的第一次打开（其余：崩溃 5、强制停止 3、清理 2，lmkd 0 次——oomcap 已经保住了后台）。
#    冷启动中位 6.0 s（开进程到第一个界面 2.8 s 是它自己的 Application 初始化）。开机完成 APP_PREWARM_DELAY（20）秒后，
#    对最近用过的应用（$SYS/prewarm.mru，mem_fg 记）各发一次 content query 到它自己的 FileProvider：
#    进程起来、Application.onCreate 跑完就放着（缓存进程，内存紧时 lmkd 照样可以杀），用户再点开只剩建 Activity。
#    只认 androidx / support 的 FileProvider（未配置的路径只会抛 IllegalArgumentException，不会执行应用的其它逻辑）；没有就不预热。
#    按内存分档：>= 700 MB 最近 2 个，400–700 MB 1 个（可用内存 >= 250 MB 时），< 400 MB（256 MB 机型）不预热；PROC_LIMIT <= 2 的机型也不。
#    有 dex2oat 在跑、编译排着队、冻结中、内存不够：下一轮再看，开机 20 分钟后还没做成就放弃；锁屏编译结束后再做一次。
prewarm_slots() {
    case "${APP_PREWARM:-auto}" in
        off|0) echo 0; return 0 ;;
        1|2|3) echo "$APP_PREWARM"; return 0 ;;
    esac
    [ -n "${PROC_LIMIT:-}" ] && [ "${PROC_LIMIT:-0}" -le 2 ] 2>/dev/null && { echo 0; return 0; }
    pw_mt=$(awk '/^MemTotal:/{print $2}' ${MEMINFO:-/proc/meminfo} 2>/dev/null)
    case "$pw_mt" in ''|*[!0-9]*) echo 0; return 0 ;; esac
    if [ "$pw_mt" -ge 700000 ]; then echo 2; elif [ "$pw_mt" -ge 400000 ]; then echo 1; else echo 0; fi
}
# 预热时可用内存至少要这么多（MB）
prewarm_need_mb() { if lowmem_ram 2>/dev/null; then echo 250; else echo 300; fi; }
# 前台换成一个第三方应用：放到最近列表最前面（最多 3 个；顺序没变不写盘）
prewarm_note() {
    case "$1" in ''|home|android|com.veradroid.*|com.android.*) return 0 ;; esac
    appprof_valid_pkg "$1" 2>/dev/null || return 0
    [ "${APP_PREWARM:-auto}" = off ] && return 0
    pn_f=$SYS/prewarm.mru
    pn_1=; [ -f "$pn_f" ] && read -r pn_1 < "$pn_f" 2>/dev/null
    [ "$pn_1" = "$1" ] && return 0
    { echo "$1"; grep -vxF "$1" "$pn_f" 2>/dev/null | head -n 2; } > "$pn_f.tmp" 2>/dev/null && mv -f "$pn_f.tmp" "$pn_f"
    return 0
}
# 应用自己的 FileProvider 的 authority（dumpsys package 的 ContentProvider Authorities 一节）；没有就空
prewarm_auth() {
    adb_sh_t 15 "dumpsys package $1" 2>/dev/null | tr -d '\r' | awk -v p="$1" '
        /^ContentProvider Authorities:/ { on = 1; next }
        on && /^[^ ]/ { on = 0 }
        on && /^  \[.*\]:$/ { a = $1; sub(/^\[/, "", a); sub(/\]:$/, "", a); next }
        on && a != "" && index($0, p "/androidx.core.content.FileProvider}") || on && a != "" && index($0, p "/android.support.v4.content.FileProvider}") { print a; exit }'
}
prewarm_tick() {
    [ -f $W/prewarm.done ] && return 0
    wake_in_grace && return 0
    rd pw_b "$W/booted"; [ -n "$pw_b" ] || return 0
    pw_up=$(cut -d. -f1 /proc/uptime)
    [ $((pw_up - pw_b)) -ge "${APP_PREWARM_DELAY:-20}" ] 2>/dev/null || return 0
    [ $((pw_up - pw_b)) -le 1200 ] || { : > $W/prewarm.done; return 0; }
    pw_n=$(prewarm_slots)
    [ "$pw_n" -gt 0 ] 2>/dev/null && [ -s $SYS/prewarm.mru ] || { : > $W/prewarm.done; return 0; }
    [ -f $W/frozen ] || [ -f $W/saver_frozen ] || [ -f $W/idlefz ] && return 0
    alive $W/prewarm.pid && return 0
    # 后台编译排着队 / 锁屏编译中：编译会停掉应用（compile_lock_begin），编完换了 odex 也得重开进程，等编完（compile_lock_end 会再让这里做一次）
    [ -s $W/compile.queue ] || [ -f $X/ctl/compile.lockui ] || alive $W/compile.pid && return 0
    [ -n "$(pgrep dex2oat 2>/dev/null)" ] && return 0
    type mem_avail_mb >/dev/null 2>&1 && { [ "$(mem_avail_mb)" -ge "$(prewarm_need_mb)" ] || return 0; }
    : > $W/prewarm.done
    (
        for pw_p in $(head -n "$pw_n" $SYS/prewarm.mru); do
            appprof_valid_pkg "$pw_p" 2>/dev/null || continue
            type pkg_installed >/dev/null 2>&1 && ! pkg_installed "$pw_p" && continue
            [ "$pw_p" = "$(cat $W/memfg.cur 2>/dev/null)" ] && continue
            [ -n "$(bg_pkg_pids "$pw_p")" ] && continue                       # 已经在跑（用户开机就点开了）
            [ "$(mem_avail_mb)" -ge "$(prewarm_need_mb)" ] || break
            pw_a=$(prewarm_auth "$pw_p")
            [ -n "$pw_a" ] || { t "prewarm: $pw_p has no FileProvider, skipped"; continue; }
            pw_t0=$(cut -d' ' -f1 /proc/uptime)
            adb_sh_t 30 "content query --uri content://$pw_a/vd-prewarm" >/dev/null 2>&1
            pw_t1=$(cut -d' ' -f1 /proc/uptime)
            # 进程名要等 bindApplication 才改成包名（之前是 <pre-initialized>）：开机后机器忙，查询返回时可能还没改，多看几秒再下结论
            pw_i=0; while [ -z "$(bg_pkg_pids "$pw_p")" ] && [ $pw_i -lt 10 ]; do sleep 1; pw_i=$((pw_i + 1)); done
            if [ -n "$(bg_pkg_pids "$pw_p")" ]; then t "prewarm: $pw_p process started ($(awk -v a=$pw_t0 -v b=$pw_t1 'BEGIN{printf "%.1f", b-a}') s, $(mem_avail_mb) MB available)"
            else t "prewarm: $pw_p did not start"; fi
        done
    ) </dev/null >>$LOG 2>&1 &
    echo $! > $W/prewarm.pid
    return 0
}

# 2. 打开应用的头 3 秒（LAUNCH_BOOST_MS，0 = 关）：CPU 最低频率拉到最高，看门狗这一轮往后推（launch_quiet）。
#    触摸加速（veradroid-input，BOOST_MS 350）只管到手指抬起后 0.35 s，冷启动要几秒。先等触摸加速自己放手
#    （它放手时把最低频率写回它按下时读到的值），再读“平时的最低频率”拉高，到时间只在还是我们写的值时写回。
#    中途被杀（停止 / 冻结）：$W/lboost.orig 留着，看门狗下一轮写回（launch_boost_heal）。
launch_boost_dir() {
    for lb_d in ${CPUFREQ_SYS:-/sys/devices/system/cpu/cpu0/cpufreq} /sys/devices/system/cpu/cpufreq/policy0; do
        [ -w "$lb_d/scaling_min_freq" ] && [ -r "$lb_d/scaling_max_freq" ] && { echo "$lb_d"; return 0; }
    done
    return 1
}
launch_boost() {
    case "$1" in ''|home|com.veradroid.home|com.veradroid.ime) return 0 ;; esac
    lb_ms=${LAUNCH_BOOST_MS:-3000}
    case "$lb_ms" in ''|0|*[!0-9]*) return 0 ;; esac
    cut -d. -f1 /proc/uptime > $W/launch.t 2>/dev/null
    alive $W/lboost.pid && return 0
    lb_dir=$(launch_boost_dir) || return 0
    (
        usleep $(( (${BOOST_MS:-350} + 80) * 1000 )) 2>/dev/null || sleep 1
        read -r lb_max < "$lb_dir/scaling_max_freq" 2>/dev/null; read -r lb_min < "$lb_dir/scaling_min_freq" 2>/dev/null
        case "$lb_max$lb_min" in ''|*[!0-9]*) exit 0 ;; esac
        [ "$lb_min" -lt "$lb_max" ] || exit 0          # 手指还按着（触摸加速着）或调速器本来就在最高
        echo "$lb_dir $lb_min $lb_max" > $W/lboost.orig
        echo "$lb_max" > "$lb_dir/scaling_min_freq" 2>/dev/null || { rm -f $W/lboost.orig; exit 0; }
        usleep $((lb_ms * 1000)) 2>/dev/null || sleep $(( (lb_ms + 999) / 1000 ))
        launch_boost_heal force
    ) </dev/null >/dev/null 2>&1 &
    echo $! > $W/lboost.pid
}
# 写回平时的最低频率（只在现在还是我们写的最高值时）。看门狗每轮调：加速的子进程没了但记录还在
launch_boost_heal() {
    [ -s $W/lboost.orig ] || return 0
    [ "$1" = force ] || ! alive $W/lboost.pid || return 0
    read -r lh_d lh_min lh_max < $W/lboost.orig 2>/dev/null
    lh_cur=; read -r lh_cur < "$lh_d/scaling_min_freq" 2>/dev/null
    [ -n "$lh_min" ] && [ "$lh_cur" = "$lh_max" ] && echo "$lh_min" > "$lh_d/scaling_min_freq" 2>/dev/null
    rm -f $W/lboost.orig
    return 0
}
# 看门狗醒来时正赶上打开应用的头 3 秒：等过了再做这一轮（它一轮要 fork 几十次，单核机型上和应用抢 CPU）
launch_quiet() {
    [ -f $W/launch.t ] || return 0
    lq_t=; read -r lq_t < $W/launch.t 2>/dev/null
    case "$lq_t" in ''|*[!0-9]*) return 0 ;; esac
    lq_d=$(( lq_t + ${LAUNCH_QUIET_S:-3} - $(cut -d. -f1 /proc/uptime) ))
    [ "$lq_d" -gt 0 ] && [ "$lq_d" -le 5 ] && sleep "$lq_d"
    return 0
}
# 看门狗醒来时用户刚点过屏幕（多半正在翻页、等画面）：等到离最近一次点按满 TOUCH_QUIET_S（2）秒再做这一轮（翻页卡顿，12-25）。
# 它一轮要起几十个进程，单核机型上和正在出画面的应用、显示桥抢 CPU。最近一次点按看 $W/lastinput 和 $X/lasttouch 的修改时间
# （veradroid-input 的 poke 最多 20 秒写一次：正常阅读速度下每次翻页都会写，连着快翻时只认得出第一下）。最多一共等 6 秒；
# TOUCH_QUIET_S=0 关掉。平时多两次进程（date、stat）。
touch_quiet() {
    case "${TOUCH_QUIET_S:-2}" in 0|''|*[!0-9]*) return 0 ;; esac
    tq_i=0
    while [ $tq_i -lt 3 ]; do
        tq_now=$(date +%s); tq_lt=0
        for tq_t in $(stat -c %Y "$W/lastinput" "$X/lasttouch" 2>/dev/null || stat -f %m "$W/lastinput" "$X/lasttouch" 2>/dev/null); do
            case "$tq_t" in ''|*[!0-9]*) continue ;; esac
            [ "$tq_t" -gt "$tq_lt" ] && tq_lt=$tq_t
        done
        tq_d=$(( tq_lt + ${TOUCH_QUIET_S:-2} - tq_now ))
        { [ "$tq_d" -gt 0 ] && [ "$tq_d" -le "${TOUCH_QUIET_S:-2}" ]; } || return 0
        sleep "$tq_d"; tq_i=$((tq_i + 1))
    done
    return 0
}
# 锁屏唤醒黄金窗口（#521 / #483）：
# 1) wake_boost：解冻前先把 CPU 最低频拉到最高持续 WAKE_BOOST_MS（512MB 默认 4000ms，其它 2500ms），
#    避免 ondemand 刚从 powersave 切回时低频爬坡导致解冻换页和刷屏卡顿；复用 lboost.orig / launch_boost_heal 自动恢复。
# 2) wake_quiet / wake_in_grace：唤醒后前 WAKE_QUIET_S 秒（512MB 默认 10s，其它 6s）内，
#    看门狗与后台维护任务让出 CPU/内存/eMMC I/O，不启动 app_process (am/dumpsys) 与前台微信读书争抢。
_wake_up_now() {
    _wu_t=
    [ -r "${WAKE_UPTIME:-/proc/uptime}" ] && read -r _wu_t _ < "${WAKE_UPTIME:-/proc/uptime}" 2>/dev/null
    _wu_t=${_wu_t%%.*}
    case "$_wu_t" in ''|*[!0-9]*) _wu_t=$(date +%s 2>/dev/null) ;; esac
    echo "${_wu_t:-0}"
}
wake_quiet_s() {
    if [ -n "${WAKE_QUIET_S:-}" ]; then
        case "$WAKE_QUIET_S" in ''|*[!0-9]*) echo 0 ;; *) echo "$WAKE_QUIET_S" ;; esac
        return 0
    fi
    if lowmem_ram 2>/dev/null; then echo 10; else echo 6; fi
}
wake_mark() {
    _wake_up_now > "$W/wake.up" 2>/dev/null || true
}
# wake_quiet_rem_v：算出的秒数放在 WQ_REM 里，不起进程。看门狗每轮问两次（wake_quiet、wake_in_grace），以前每次都套着
# $(wake_quiet_rem)、$(wake_quiet_s)、$(_wake_up_now) 三层子 shell（走查 12-25 按函数的表：两处合计约占 6%）。
wake_quiet_rem_v() {
    WQ_REM=0
    [ -f "$W/wake.up" ] || return 0
    if [ -n "${WAKE_QUIET_S:-}" ]; then
        case "$WAKE_QUIET_S" in ''|*[!0-9]*) wq_s=0 ;; *) wq_s=$WAKE_QUIET_S ;; esac
    elif lowmem_ram 2>/dev/null; then wq_s=10; else wq_s=6; fi
    [ "$wq_s" -gt 0 ] 2>/dev/null || return 0
    wq_t=; { read -r wq_t < "$W/wake.up"; } 2>/dev/null
    case "$wq_t" in ''|*[!0-9]*) return 0 ;; esac
    wq_n=; [ -r "${WAKE_UPTIME:-/proc/uptime}" ] && { read -r wq_n _ < "${WAKE_UPTIME:-/proc/uptime}"; } 2>/dev/null
    wq_n=${wq_n%%.*}
    case "$wq_n" in ''|*[!0-9]*) wq_n=$(date +%s 2>/dev/null) ;; esac
    case "$wq_n" in ''|*[!0-9]*) return 0 ;; esac
    wq_d=$(( wq_t + wq_s - wq_n ))
    [ "$wq_d" -gt 0 ] && [ "$wq_d" -le 30 ] && WQ_REM=$wq_d
    return 0
}
wake_quiet_rem() { wake_quiet_rem_v; echo "$WQ_REM"; }
wake_in_grace() {
    wake_quiet_rem_v
    [ "$WQ_REM" -gt 0 ] 2>/dev/null
}
wake_quiet() {
    wake_quiet_rem_v
    [ "$WQ_REM" -gt 0 ] 2>/dev/null && [ "$WQ_REM" -le 15 ] && sleep "$WQ_REM"
    return 0
}
wake_boost() {
    wake_mark
    if [ -n "${WAKE_BOOST_MS:-}" ]; then
        wb_ms=$WAKE_BOOST_MS
    elif lowmem_ram 2>/dev/null; then
        wb_ms=4000
    else
        wb_ms=2500
    fi
    case "$wb_ms" in ''|0|*[!0-9]*) return 0 ;; esac
    alive "$W/lboost.pid" && return 0
    wb_dir=$(launch_boost_dir) || return 0
    read -r wb_max < "$wb_dir/scaling_max_freq" 2>/dev/null
    read -r wb_min < "$wb_dir/scaling_min_freq" 2>/dev/null
    case "$wb_max$wb_min" in ''|*[!0-9]*) return 0 ;; esac
    [ "$wb_min" -lt "$wb_max" ] || return 0
    echo "$wb_dir $wb_min $wb_max" > "$W/lboost.orig"
    echo "$wb_max" > "$wb_dir/scaling_min_freq" 2>/dev/null || { rm -f "$W/lboost.orig"; return 0; }
    (
        usleep $((wb_ms * 1000)) 2>/dev/null || sleep $(( (wb_ms + 999) / 1000 ))
        launch_boost_heal force
    ) </dev/null >/dev/null 2>&1 3>&- &
    echo $! > "$W/lboost.pid"
    return 0
}

# 3. 开机后把最常用的阅读应用真正打开一次再回桌面（APP_WARM=auto|off|包名,...；docs/perf-weread-launch.md）。
#    预热（上面 1.）只把进程和 Application 拉起来，用户点开时还要走跳板 Activity、WebView 初始化和首页（真机约 3 秒）。
#    这里在桌面空闲时（APP_WARM_IDLE 秒，默认 45，没摸屏幕）把它的主界面完整启动一次，画完后立刻回桌面：之后第一次点开就是热启动
#    （任务直接切到前台，模拟器 2 秒左右，冷启动 20–30 秒）。看不见、点不到：
#    - 显示桥：ctl/sleep 挡住这段时间 Android 的所有帧（和屏保 / 开机画面同一个开关）；去掉时不发 FULL，显示桥只拿下一帧和
#      屏幕上现有的比，桌面没变就什么都不刷（不闪）。
#    - 触摸：$W/touchlock 吞掉这段时间开始的触摸（veradroid-input 的触摸锁）；被吞的那一下让 action.sh 记 $W/appwarm.abort，
#      这里马上回桌面、放开显示和触摸（用户再点一下就行，不弹“触摸锁”提示）。用户自己开着触摸锁就不做。
#    - 屏保 / 返回 Kindle 打断：不碰 ctl/sleep（它们自己管），解冻后应用还在前台、没人摸过就回桌面。
#    auto = 最近用过的第一个应用是微信读书（只验证过它：没有开屏广告，跳板 LauncherActivity 之后是 WeReadFragmentActivity）。
#    按内存分档：auto 只在 >= 700 MB（1 GB 档）做；写了包名时 400–700 MB 也做，< 400 MB、PROC_LIMIT <= 2 永远不做；
#    可用内存要 APP_WARM_NEED_MB（1 GB 档 300 / 512 MB 档 250）。
#    每次 Android 启动最多试 3 次（被触摸打断、超时都算一次），开机 20 分钟后放弃。预热、odex 预读、编译都做完了才开始。
appwarm_pkg() {
    aw_mru=$(head -n 1 $SYS/prewarm.mru 2>/dev/null)
    case "${APP_WARM:-auto}" in
        off|0|'') return 1 ;;
        # 512 MB 档 auto 不做：pw5-51621 模拟器上悄悄打开后切到后台的微信读书还在缺页（3000 次 major fault / 10 s），
        # 跨整分钟 TIME_TICK ANR 被杀，白忙一场还把别的缓存进程挤掉了。写包名可以强制开
        auto) [ "$aw_mru" = com.tencent.weread.eink ] || return 1
              lowmem_ram 2>/dev/null && return 1 ;;
        *) case ",$APP_WARM," in *",$aw_mru,"*) ;; *) return 1 ;; esac ;;
    esac
    [ "$(prewarm_slots)" -gt 0 ] 2>/dev/null || return 1
    echo "$aw_mru"
}
# Android 里当前 resumed 的 Activity（包名/类名）；dumpsys 每个栈一行 mResumedActivity，取第一个不是 null 的
appwarm_resumed() {
    adb_sh_t 10 "dumpsys activity activities" 2>/dev/null | tr -d '\r' | awk '
        /mResumedActivity: ActivityRecord\{/ { for (i = 1; i <= NF; i++) if (index($i, "/")) { print $i; exit } }'
}
# 这个应用已经有 Activity（用户开过又切走了）：本来就是热的，不用做
appwarm_has_activity() {
    adb_sh_t 10 "dumpsys activity activities" 2>/dev/null | tr -d '\r' 2>/dev/null | grep -q "Hist #[0-9]*: ActivityRecord{[^ ]* u0 $1/"
}
appwarm_home() { adb_sh_t 10 "am start -a android.intent.action.MAIN -c android.intent.category.HOME -f 0x10000000" >/dev/null 2>&1; }
# 收尾：显示、触摸放开。屏保 / 返回 Kindle 已经接管（它们自己会管 ctl/sleep，醒来时整屏重画）就不碰 ctl/sleep
appwarm_release() {
    [ -f $W/appwarm.touchlock ] && rm -f $W/touchlock $W/appwarm.touchlock
    if [ -f $W/appwarm.sleep ]; then
        rm -f $W/appwarm.sleep
        [ -f $W/saver_frozen ] || [ -f $W/frozen ] || [ -e $W/exiting ] || rm -f $X/ctl/sleep
    fi
    rm -f $W/appwarm.active $W/appwarm.abort
}
appwarm_tick() {
    [ -f $W/appwarm.done ] && return 0
    wake_in_grace && return 0
    alive $W/appwarm.pid && return 0
    [ -f $W/appwarm.active ] && appwarm_release          # 上一次的子进程没收尾就没了（被杀）
    [ -f $W/prewarm.done ] && ! alive $W/prewarm.pid || return 0     # 先让预热做完（进程已经在了，这里只剩建界面）
    rd aw_b "$W/booted"; [ -n "$aw_b" ] || return 0
    aw_up=$(cut -d. -f1 /proc/uptime)
    [ $((aw_up - aw_b)) -ge "${APP_WARM_DELAY:-30}" ] 2>/dev/null || return 0
    aw_n=$(cat $W/appwarm.tries 2>/dev/null || echo 0)
    [ $((aw_up - aw_b)) -le 1200 ] && [ "$aw_n" -lt 3 ] 2>/dev/null || { : > $W/appwarm.done; return 0; }
    aw_p=$(appwarm_pkg) || { : > $W/appwarm.done; return 0; }
    type pkg_installed >/dev/null 2>&1 && ! pkg_installed "$aw_p" && { : > $W/appwarm.done; return 0; }
    # 只在桌面上、没人用的时候：冻结 / 屏保 / 返回 Kindle / 用户自己的触摸锁 / 编译中都不做
    [ -f $W/frozen ] || [ -f $W/saver_frozen ] || [ -f $W/idlefz ] || [ -f $X/ctl/sleep ] || [ -f $W/touchlock ] || [ -e $W/exiting ] && return 0
    fis "$W/memfg.cur" home || return 0
    [ -s $W/compile.queue ] || [ -f $X/ctl/compile.lockui ] || alive $W/compile.pid && return 0
    [ -n "$(pgrep dex2oat 2>/dev/null)" ] && return 0
    alive $W/prefault.pid && return 0                    # 开机后在预读 odex（compile_prefault，1 GB 档）：读完再做，别抢 IO
    # 最近一次摸屏：$X/lasttouch（veradroid-input 每次按下，只在 IDLE_FREEZE 开着时有）和 $W/lastinput（action.sh poke，
    # 摸着屏幕时最多 20 秒更新一次）取新的那个；所以默认要 45 秒没动静
    aw_lt=0
    for aw_f in "$X/lasttouch" "$W/lastinput"; do
        aw_m=$(stat -c %Y "$aw_f" 2>/dev/null || stat -f %m "$aw_f" 2>/dev/null || echo 0)
        [ "$aw_m" -gt "$aw_lt" ] 2>/dev/null && aw_lt=$aw_m
    done
    [ $(( $(date +%s) - aw_lt )) -ge "${APP_WARM_IDLE:-45}" ] 2>/dev/null || return 0
    aw_need=${APP_WARM_NEED_MB:-$(prewarm_need_mb)}
    type mem_avail_mb >/dev/null 2>&1 && { [ "$(mem_avail_mb)" -ge "$aw_need" ] || return 0; }
    echo $((aw_n + 1)) > $W/appwarm.tries
    (
        appwarm_has_activity "$aw_p" && { t "appwarm: $aw_p already has an activity, nothing to do"; : > $W/appwarm.done; exit 0; }
        case "$(appwarm_resumed)" in com.veradroid.home/*) ;; *) t "appwarm: home is not in front, later"; exit 0 ;; esac
        aw_comp=$(adb_sh_t 15 "cmd package resolve-activity --brief $aw_p" 2>/dev/null | tr -d '\r' | tail -n 1)
        case "$aw_comp" in "$aw_p"/*) ;; *) t "appwarm: $aw_p has no launcher activity"; : > $W/appwarm.done; exit 0 ;; esac
        aw_tramp=${aw_comp#*/}; case "$aw_tramp" in .*) aw_tramp=$aw_p$aw_tramp ;; esac
        : > $W/appwarm.active; rm -f $W/appwarm.abort
        : > $W/touchlock; : > $W/appwarm.touchlock
        : > $X/ctl/sleep; : > $W/appwarm.sleep
        aw_t0=$(cut -d' ' -f1 /proc/uptime)
        # 和桌面点图标同样的 Intent（LAUNCHER + NEW_TASK | RESET_TASK_IF_NEEDED）：之后点图标就是把这个任务拿到前台
        # 放后台：am 自己起一个 JVM 要零点几秒（模拟器 8–10 s），这期间有人摸屏幕也要马上能回桌面
        adb_sh_t 20 "am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n $aw_comp" >/dev/null 2>&1 &
        aw_am=$!
        aw_why=timeout; aw_last=; aw_same=0; aw_i=0
        while [ $aw_i -lt "${APP_WARM_MAX:-60}" ]; do
            sleep 1; aw_i=$((aw_i + 1))
            [ -f $W/appwarm.abort ] && { aw_why=touched; break; }
            [ -f $W/saver_frozen ] || [ -f $W/frozen ] || [ -e $W/exiting ] && { aw_why=interrupted; break; }
            aw_r=$(appwarm_resumed)
            if [ "$aw_r" = "$aw_last" ]; then aw_same=$((aw_same + 1)); else aw_same=0; aw_last=$aw_r; fi
            case "$aw_r" in
                "$aw_p"/*)
                    aw_c=${aw_r#*/}; case "$aw_c" in .*) aw_c=$aw_p$aw_c ;; esac
                    # 跳板之后的主界面停稳 APP_WARM_SETTLE 秒（让它把首页画完）；跳板本身就是主界面的应用停稳 8 秒
                    if [ "$aw_c" != "$aw_tramp" ] && [ $aw_same -ge "${APP_WARM_SETTLE:-3}" ]; then aw_why=ready; break; fi
                    [ "$aw_c" = "$aw_tramp" ] && [ $aw_same -ge 8 ] && { aw_why=ready; break; }
                    ;;
            esac
            [ -f $W/appwarm.abort ] && { aw_why=touched; break; }
        done
        aw_t1=$(cut -d' ' -f1 /proc/uptime)
        if [ "$aw_why" != interrupted ]; then
            appwarm_home
            # 等桌面回到前台再放开显示（最多 10 秒）；跳板还没跳完就被打断的，应用稍后自己 startActivity 会把任务拉回前台，再送一次
            aw_j=0; while [ $aw_j -lt 10 ]; do
                sleep 1; aw_j=$((aw_j + 1))
                case "$(appwarm_resumed)" in
                    com.veradroid.home/*) [ $aw_j -ge 2 ] && ! kill -0 $aw_am 2>/dev/null && break ;;   # 还在路上的 am start 落地前不放开
                    "$aw_p"/*) appwarm_home ;;
                esac
            done
        fi
        appwarm_release
        # 主界面停稳了但进程随后没了（启动太慢跨过整分钟，TIME_TICK 前台广播 10 秒没处理完 -> ANR；hide_error_dialogs 时
        # AMS 直接杀掉。模拟器上常见）：不算做成，下一轮再试
        [ "$aw_why" = ready ] && [ -z "$(bg_pkg_pids "$aw_p")" ] && aw_why=died
        [ "$aw_why" = ready ] && : > $W/appwarm.done
        t "appwarm: $aw_p $aw_why after $(awk -v a=$aw_t0 -v b=$aw_t1 'BEGIN{printf "%.1f", b-a}') s ($aw_last), $(mem_avail_mb 2>/dev/null) MB available"
        if [ "$aw_why" = interrupted ]; then
            # 屏保 / 返回 Kindle 打断了（Android 冻住，回不了桌面）：等它回来（最多 10 分钟），应用还在前台、期间没人摸过屏幕就送回桌面
            aw_k=0; while [ $aw_k -lt 600 ] && { [ -f $W/saver_frozen ] || [ -f $W/frozen ]; }; do sleep 2; aw_k=$((aw_k + 2)); done
            [ -e $W/exiting ] && exit 0
            sleep 2
            aw_t2=0; for aw_f in "$X/lasttouch" "$W/lastinput"; do
                aw_m=$(stat -c %Y "$aw_f" 2>/dev/null || stat -f %m "$aw_f" 2>/dev/null || echo 0); [ "$aw_m" -gt "$aw_t2" ] 2>/dev/null && aw_t2=$aw_m
            done
            case "$(appwarm_resumed)" in "$aw_p"/*) [ "$aw_t2" -le "$aw_lt" ] && { t "appwarm: $aw_p still in front after wake, home"; appwarm_home; } ;; esac
        elif [ "$aw_why" = timeout ]; then
            # 超时（跳板还没跳完就回了桌面）：之后它自己 startActivity 会把任务拉回前台，20 秒内看到就再送回去。
            # 期间有人摸过屏幕就不管（可能就是点开它）。被触摸打断的不做这一步：用户已经在点了，它冒出来也是他最常用的应用
            aw_rel=$(date +%s); aw_k=0
            while [ $aw_k -lt 20 ]; do
                sleep 1; aw_k=$((aw_k + 1))
                for aw_f in "$X/lasttouch" "$W/lastinput"; do
                    [ "$(stat -c %Y "$aw_f" 2>/dev/null || stat -f %m "$aw_f" 2>/dev/null || echo 0)" -ge "$aw_rel" ] && aw_k=99
                done
                [ $aw_k -ge 99 ] && break
                case "$(appwarm_resumed)" in "$aw_p"/*) t "appwarm: $aw_p came back to front by itself, home again"; appwarm_home; break ;; esac
            done
        fi
    ) </dev/null >>$LOG 2>&1 &
    echo $! > $W/appwarm.pid
    return 0
}

# park 时盯一下前台应用（#421，OA2 512 MB + 微信读书 2.1.2 真机）：框架（cvm）留在内存里照常跑，内存只有四百多兆时
# 它和微信读书抢内存、来回换页，微信读书主线程卡住超过 10 秒就被判 ANR 杀掉（一分钟一次，用户进不去）。
# 一次 park 期间出现 KUI_PARK_ANR_MAX（默认 2）个新的应用 ANR 就记下 $SYS/kui-park.bad：以后这台机器的 auto 回到以前的 stop
# （框架停掉、腾出内存）。这次进入不改（框架已经在跑），回 Kindle 再进来就生效。删掉这个文件或 KUI_PARK=1 不会自动清它。
# 放在 memkeep.sh：监视循环（watchdog.sh）的进程里没有加载 framework.sh（那个只在 boot/framework.sh 里用），$FWD 就是 $W/fw
# 用户在设置里明确选了 KINDLE_UI=freeze / keep（Kindle 的框架留着，回 Kindle 快）在低内存机型上的自动退回，和下面 park 的保护
# 同理：这个模式下 Android 少约 50 MB。进 Android 以后前台应用 ANR 满 KUI_FAST_ANR_MAX（默认 2）次，说明这台机器吃不消：
# 记下 $SYS/kui-fast.bad，下次启动起回到自动选法（settings.sh kindle_ui_mode）；用户在设置里重新选一次就清掉再试。
kui_fast_watch() {
    case "${KINDLE_UI:-auto}" in keep|freeze) ;; *) return 0 ;; esac
    lowmem 2>/dev/null || return 0
    [ ! -f "$SYS/kui-fast.bad" ] && [ -f "$FWD/mode" ] || return 0
    rd _rdc "$FWD/mode"; case "$_rdc" in keep|freeze) ;; *) return 0 ;; esac
    _kf_d=$SYS/data/system/dropbox
    [ -d "$_kf_d" ] || return 0
    _kf_n=$(find "$_kf_d" -maxdepth 1 -name 'data_app_anr@*' -newer "$FWD/mode" 2>/dev/null | wc -l)
    [ "$_kf_n" -ge "${KUI_FAST_ANR_MAX:-2}" ] 2>/dev/null || return 0
    echo "$(date '+%F %T') anr=$_kf_n mem=$(awk '/^MemTotal:/{print $2; exit}' /proc/meminfo)" > "$SYS/kui-fast.bad" 2>/dev/null
    t "fw: fast return: $_kf_n app ANRs while the Kindle framework was kept; this device goes back to the automatic choice from the next start ($SYS/kui-fast.bad)"
}
kui_park_watch() {
    [ -s $W/fw/parked ] && [ ! -f "$SYS/kui-park.bad" ] || return 0
    _kd=$SYS/data/system/dropbox
    [ -d "$_kd" ] || return 0
    _kn=$(find "$_kd" -maxdepth 1 -name 'data_app_anr@*' -newer $W/fw/parked 2>/dev/null | wc -l)
    [ "$_kn" -ge "${KUI_PARK_ANR_MAX:-2}" ] 2>/dev/null || return 0
    echo "$(date '+%F %T') anr=$_kn mem=$(awk '/^MemTotal:/{print $2; exit}' /proc/meminfo)" > "$SYS/kui-park.bad" 2>/dev/null
    t "fw: park: $_kn app ANRs while the Kindle UI was parked; this device goes back to stopping the framework from the next time on ($SYS/kui-park.bad)"
}

# ---- 画面整体停住时自己恢复（UI_STALL，#660 KS3：微信读书涂鸦用橡皮擦以后整机点什么都没反应，用户只能重启）----
# 那台的现场：微信读书、34 秒后桌面，先后因为“输入派发超时”被判 ANR；两个主线程都闲着（停在 epoll），SurfaceFlinger 半分钟只用了
# 0.2% 的 CPU——应用在等下一帧，下一帧一直不来。根因还没抓到，所以先把现场存进 $W/uistall.txt（诊断包里带上），再重启安卓的界面
# （杀 surfaceflinger，init 会连 zygote 一起重新起，十几秒回到桌面；应用数据不受影响）。
# 四个条件同时满足才算，缺一个就清零：
#   1. UI_STALL_WIN（180）秒内出过“输入派发超时”的 ANR；2. 这一轮里用户还在点屏幕（$W/lastinput）；
#   3. 这一轮 surfaceflinger 用掉的 CPU 不超过 1 个时钟滴答（正常画一帧就不止）；
#   4. 超时的那个应用主线程闲着等事件（epoll）。卡在锁上 / 正在算 / 被停住的是应用自己的问题，重启整个界面不对，归 ANR 那套管。
# 连续 2 轮（看门狗 20 秒一轮）算停住；两个不同的应用先后 ANR 的，1 轮就算。
# 内存小的机型（lowmem）忙着换页时也可能凑齐，重启只会更慢：要连续 3 轮、并且每一轮整机 CPU 至少 60% 闲着（等盘不算闲）才重启，
# 否则只存现场。10 分钟内最多一次，一次启动最多 3 次。
# 平时的开销：比一次目录和标记文件的修改时间（shell 内建，不 fork）。
ui_stall_anr() { # 有没有新的输入超时 ANR：更新 us_anr（最近一次的时间，秒）和 us_two（两个不同应用先后超时 = 1）
    _ua_d=$SYS/data/system/dropbox
    _ua_nl='
'     # 换行放变量里：老机型的 ash（BusyBox 1.28）解析不了 ${x%%换行*}，整个文件都加载不了
    [ -d "$_ua_d" ] || return 0
    [ -f $W/uistall.seen ] || { : > $W/uistall.seen; us_last=$(date +%s); return 0; }
    [ "$_ua_d" -nt $W/uistall.seen ] || return 0
    : > $W/uistall.seen
    for _ua_f in "$_ua_d"/*_anr@*; do
        _ua_t=${_ua_f##*@}; _ua_t=${_ua_t%%.*}; _ua_t=${_ua_t%???}
        case "$_ua_t" in ''|*[!0-9]*) continue ;; esac
        [ "$_ua_t" -gt "${us_last:-0}" ] || continue
        case "$_ua_f" in *.gz) _ua_h=$(gzip -dc "$_ua_f" 2>/dev/null | head -n 12) ;; *) _ua_h=$(head -n 12 "$_ua_f" 2>/dev/null) ;; esac
        case "$_ua_h" in *"Input dispatching timed out"*) ;; *) continue ;; esac
        _ua_p=${_ua_h#*Process: }; _ua_p=${_ua_p%%"$_ua_nl"*}
        us_two=0
        [ -n "$us_anr" ] && [ "$_ua_p" != "$us_app" ] && [ $(( _ua_t - us_anr )) -le 90 ] && us_two=1
        us_anr=$_ua_t; us_app=$_ua_p; us_new=1
    done
    [ -n "$us_anr" ] && [ "$us_anr" -gt "${us_last:-0}" ] && us_last=$us_anr
    return 0
}
ui_stall_waits() { # <进程名>：主线程停在 epoll 上 = 0（等事件）；进程没了、在跑、卡在别处、看不出来 = 1
    for _uw_p in $(pidof "$1" 2>/dev/null); do
        _uw_w=; { read -r _uw_w < "${US_PROC:-/proc}/$_uw_p/wchan"; } 2>/dev/null
        case "$_uw_w" in *epoll*|*ep_poll*) return 0 ;; esac
        case "$_uw_w" in ''|0) _uw_w=; { read -r _uw_w < "${US_PROC:-/proc}/$_uw_p/syscall"; } 2>/dev/null   # 内核没有 wchan：看系统调用号
            case "$_uw_w" in 252\ *|346\ *|0\ *\ *\ 0x10\ *) return 0 ;; esac ;; esac   # 0 = 被冻结 / 信号打断后重来的等待，第三个参数 16 是 Looper 的 epoll
    done
    return 1
}
ui_stall_ticks() { # <pid>：用掉的 CPU（时钟滴答）
    _ut_s=; { read -r _ut_s < "${US_PROC:-/proc}/$1/stat"; } 2>/dev/null || return 1
    set -- ${_ut_s##*) }; echo $(( ${12:-0} + ${13:-0} ))
}
ui_stall_idle() { # 上次调用以来整机 CPU 闲着的百分比 → us_idle（第一次 = 0）
    us_idle=0; _ud_s=; { read -r _ud_s < "${US_PROC:-/proc}/stat"; } 2>/dev/null || return 0
    set -- $_ud_s; [ "$1" = cpu ] || return 0; shift
    _ud_i=${4:-0}; _ud_t=0; for _ud_v in "$@"; do _ud_t=$(( _ud_t + _ud_v )); done
    [ -n "$us_st" ] && [ "$_ud_t" -gt "$us_st" ] && us_idle=$(( (_ud_i - us_si) * 100 / (_ud_t - us_st) ))
    us_st=$_ud_t; us_si=$_ud_i
}
ui_stall_save() { # <surfaceflinger pid>：现场
    {
        echo "== $(date '+%F %T') up=$(cut -d' ' -f1 /proc/uptime) last ANR: $us_app"
        for _uv_p in "$1" $(pidof system_server 2>/dev/null); do
            for _uv_t in "${US_PROC:-/proc}/$_uv_p/task"/*; do
                _uv_c=; { read -r _uv_c < $_uv_t/comm; } 2>/dev/null; _uv_s=; { read -r _uv_s < $_uv_t/stat; } 2>/dev/null; _uv_s=${_uv_s##*) }
                _uv_w=; { read -r _uv_w < $_uv_t/wchan; } 2>/dev/null; _uv_y=; { read -r _uv_y < $_uv_t/syscall; } 2>/dev/null
                echo "$_uv_p/${_uv_t##*/} $_uv_c ${_uv_s%% *} $_uv_w ${_uv_y%% *}"
            done
        done
        echo "-- stacks: surfaceflinger"; adb_sh_t 8 'debuggerd -b $(pidof surfaceflinger)' 2>&1 | head -n 200
        echo "-- input"; adb_sh_t 6 "dumpsys input" 2>&1 | tail -n 90
        echo "-- surfaceflinger"; adb_sh_t 5 "dumpsys SurfaceFlinger" 2>&1 | grep -i 'vsync\|events-delivered\|count=\|hwc_kindle\|last eglSwap\|queued-frames' | head -n 60
        echo "-- log"; adb_sh_t 5 "logcat -d -t 200" 2>&1 | tail -n 200
    } >> $W/uistall.txt 2>/dev/null
    type log_cap >/dev/null 2>&1 && log_cap $W/uistall.txt 131072
}
ui_stall_watch() { # <开机秒数>；看门狗每轮调一次（屏幕亮、没冻结、不在唤醒窗口时）
    [ "${UI_STALL:-1}" = 1 ] && [ -f $W/booted ] || return 0
    case "$1" in ''|*[!0-9]*) return 0 ;; esac
    ui_stall_anr
    [ -n "$us_anr" ] || return 0
    _us_now=$(date +%s)
    if [ $(( _us_now - us_anr )) -gt "${UI_STALL_WIN:-180}" ]; then us_anr=; us_app=; us_two=0; us_n=0; us_pid=; us_st=; return 0; fi
    ui_stall_idle
    _us_p=$(pidof surfaceflinger 2>/dev/null); _us_p=${_us_p%% *}
    [ -n "$_us_p" ] && _us_c=$(ui_stall_ticks "$_us_p") || { us_pid=; return 0; }
    if [ "$_us_p" != "$us_pid" ]; then us_pid=$_us_p; us_cpu=$_us_c; us_at=$_us_now; us_n=0; return 0; fi
    _us_d=$(( _us_c - us_cpu )); _us_since=$us_at; us_cpu=$_us_c; us_at=$_us_now
    _us_i=$(stat -c %Y $W/lastinput 2>/dev/null || stat -f %m $W/lastinput 2>/dev/null || echo 0)
    if [ "$_us_d" -gt 1 ]; then us_n=0; return 0; fi
    [ "$_us_i" -gt "$_us_since" ] && [ "$_us_i" -gt "$us_anr" ] || return 0   # 这一轮没人点屏幕：不算，也不清零
    ui_stall_waits "$us_app" || { us_n=0; return 0; }
    us_n=$(( ${us_n:-0} + 1 )); [ "$us_n" = 1 ] && us_busy=0; [ "$us_idle" -ge 60 ] || us_busy=1
    if lowmem 2>/dev/null; then [ "$us_n" -ge 3 ] || return 0
    else [ "$us_n" -ge 2 ] || [ "$us_two" = 1 ] || return 0; fi
    us_n=0
    [ -n "$us_done" ] && [ $(( $1 - us_done )) -lt 600 ] && return 0
    [ "${us_cnt:-0}" -lt 3 ] || return 0
    us_done=$1; us_cnt=$(( ${us_cnt:-0} + 1 ))
    t "ui stall: no frame while the screen is being touched, last ANR $us_app (two apps: ${us_two:-0}, cpu idle ${us_idle}%); saving the state to $W/uistall.txt"
    ui_stall_save "$_us_p"
    us_anr=; us_app=; us_two=0; us_pid=
    lowmem 2>/dev/null && [ "$us_busy" = 1 ] && { t "ui stall: low-memory device and the CPU was busy, not restarting the Android UI"; return 0; }
    _us_c2=$(ui_stall_ticks "$_us_p") || return 0
    [ $(( _us_c2 - _us_c )) -le "${UI_STALL_SAVE_TICKS:-30}" ] || { t "ui stall: surfaceflinger is drawing again, left alone"; return 0; }
    t "ui stall: restarting the Android UI (surfaceflinger $_us_p)"
    kill -9 "$_us_p" 2>/dev/null
    return 0
}

# ---- 前台应用的 Java 堆快满时提前通知它清缓存（HEAP_TRIM，反馈 #586 #620）----
# 微信读书 2.x 看漫画：Java 堆 5 分钟涨到 506 / 512 MB 然后 OutOfMemoryError（Android 7.1 位图像素在 Java 堆里，一张整屏图 8.5 MB，
# 都被应用自己的缓存引用着，GC 收不回）。整机内存并不紧，系统从来不发 onTrimMemory，应用的图片缓存（Glide 这类在
# RUNNING_CRITICAL 时丢一半）没有机会清。这里替系统发一次：堆到上限的 HEAP_TRIM_PCT（70）% 发 RUNNING_CRITICAL，之后
# HEAP_TRIM_GAP（300）秒内不再发；这期间涨过 HEAP_TRIM_PCT2（90）% 还可以再发一次。对泄漏（缓存之外还被引用）没有用。
# 同一个应用冷却完堆还高：冷却翻倍（5、10、20、30 分钟封顶），见 heap_tick 里的说明。
# 开销：看门狗每轮（20 / 45 秒）读一次 $X/fg 和 /proc/PID/status（shell 内建 read，不 fork）；VmRSS+VmSwap 没到上限的 70%
# 时堆不可能到 70%，到此为止。过了才 awk 一遍 /proc/PID/smaps（堆不到 50% 时 60 秒内不再读）。am 只在真发的时候起。
# 堆的大小 = smaps 里名字带 dalvik-main space / alloc space / large object space / non moving space 的映射的 Rss + Swap
# （5.15 / 4.9 内核是 /memfd:ashmem-dalvik-…；zygote space 是共享的几 MB，不算）。
# 3.0 内核没有 memfd，垫片用 /dev/vdshm/a<建它的 pid>-<序号>-<n> 这种没有名字的文件（kv-5136 模拟器实测）：那里按结构认——
# 私有映射（权限以 p 结尾；窗口缓冲这类是共享的）里，起始地址在 0x12c00000 到 0x40000000 之间的是主堆（ART 固定从 300 MB 起，
# 第一段的建者就是 zygote），其余不是 zygote 建的就是这个进程自己的：大对象（位图一张一段）和 ART 自己的几张表。
# 和 dumpsys meminfo 的 Dalvik Heap Alloc 对过：桌面 5156 kB 对 5187 kB；从 zygote 继承的 zygote / non moving space 不算，少 2 MB 上下。
# 比 ART 自己记的“已分配”略大（GC 后还没还给内核的空页也在 Rss 里），所以是偏早发，不会漏。
# 上限：包带 LARGE_HEAP（packages.xml 的 publicFlags 第 20 位）用 dalvik.vm.heapsize，否则 heapgrowthlimit；读不到标志按
# 没有算（上限取小的：最多是多发几次，不会该发不发）。两个值从 $R/system/build.prop 读，读不到就整个不做。
# 四个数（#623 起）：位图像素是大对象，一张一段映射。Rss+Swap 只算碰过的页；大对象那部分另按映射的 Size 算一遍
# （ART 记账记的是整段），两个数差得多就说明有没写过的大对象。判断水位用按 Size 的那个（不小于 Rss+Swap，只会更早）。
# 初筛（VmRSS+VmSwap）还是按碰过的页：#623 的 am_pss 说明那台机器上位图页都是写过的（在 zram 里）。
# 3.0 内核的映射没有名字、分不出大对象：两个数相同，大对象段数记 0。
heap_kb() { # <pid>：打印 "<堆 kB，大对象按 Size> <堆 kB，全按 Rss+Swap> <大对象段数> <大对象 Size 合计 kB>"。BusyBox awk 也能跑
    [ -r "${HT_PROC:-/proc}/$1/smaps" ] || { echo "0 0 0 0"; return 0; }   # 进程没了
    awk '$1 !~ /:$/ { on = 0; los = 0
             if (index($0, "large object space")) { on = 1; los = 1; n++ }
             else if (index($0, "dalvik-main space") || index($0, "dalvik-alloc space") || index($0, "dalvik-non moving space")) on = 1
             else { i = index($0, "/dev/vdshm/a")
                 if (i && $2 ~ /p$/) { r = substr($0, i + 11); cr = substr(r, 1, index(r, "-")); a = substr($1, 1, 8)
                     if (a >= "12c00000" && a < "40000000") { if (zp == "") zp = cr; on = 1 } else if (cr != zp) on = 1 } }
             next }
         los && $1 == "Size:" { z += $2 }
         on && ($1 == "Rss:" || $1 == "Swap:") { s += $2; if (!los) m += $2 }
         END { printf "%d %d %d %d\n", m + z, s, n, z }' "${HT_PROC:-/proc}/$1/smaps" 2>/dev/null
}
# 整机内存和 zram 一行（MB）：堆涨满那一刻交换区还剩多少、位图页在 zram 里压成多大（#623：评估“像素挪出 Java 堆”放不放得下）。
# zram 的三个数：原始大小 / 压缩后 / 实占物理内存。新内核是 /sys/block/zramN/mm_stat 一行（前三列，字节），老内核（3.0 / 4.9
# 的一部分）是 orig_data_size、compr_data_size、mem_used_total 三个节点；几个设备加在一起。全用 shell 内建 read，不 fork。
heap_mem() {
    _hm_a=-; _hm_f=0; _hm_c=0; _hm_st=0; _hm_sf=0
    while read -r _hm_k _hm_v _; do
        case "$_hm_k" in MemFree:) _hm_f=$_hm_v ;; MemAvailable:) _hm_a=$_hm_v ;; Cached:) _hm_c=$_hm_v ;;
            SwapTotal:) _hm_st=$_hm_v ;; SwapFree:) _hm_sf=$_hm_v; break ;; esac
    done 2>/dev/null < "${HT_PROC:-/proc}/meminfo"
    case "$_hm_f$_hm_c$_hm_st$_hm_sf" in ''|*[!0-9]*) _hm_f=0; _hm_c=0; _hm_st=0; _hm_sf=0 ;; esac
    case "$_hm_a" in ''|*[!0-9]*) _hm_a=- ;; *) _hm_a=$(( _hm_a / 1024 ))MB ;; esac   # 3.0 内核没有 MemAvailable
    _hm_n=0; _hm_o=0; _hm_z=0; _hm_u=0
    for _hm_d in "${HT_SYSBLK:-/sys/block}"/zram*; do
        [ -d "$_hm_d" ] || continue
        _hm_1=; _hm_2=; _hm_3=
        if [ -r "$_hm_d/mm_stat" ]; then read -r _hm_1 _hm_2 _hm_3 _ < "$_hm_d/mm_stat" 2>/dev/null || true
        else
            [ -r "$_hm_d/orig_data_size" ] && read -r _hm_1 _ < "$_hm_d/orig_data_size" 2>/dev/null
            [ -r "$_hm_d/compr_data_size" ] && read -r _hm_2 _ < "$_hm_d/compr_data_size" 2>/dev/null
            [ -r "$_hm_d/mem_used_total" ] && read -r _hm_3 _ < "$_hm_d/mem_used_total" 2>/dev/null
        fi
        case "$_hm_1$_hm_2$_hm_3" in ''|*[!0-9]*) continue ;; esac
        [ -n "$_hm_1" ] && [ -n "$_hm_2" ] && [ -n "$_hm_3" ] || continue
        _hm_n=$(( _hm_n + 1 )); _hm_o=$(( _hm_o + _hm_1 / 1024 )); _hm_z=$(( _hm_z + _hm_2 / 1024 )); _hm_u=$(( _hm_u + _hm_3 / 1024 ))
    done
    if [ "$_hm_n" = 0 ]; then _hm_zs="zram=none"
    else _hm_zs="zram-orig=$(( _hm_o / 1024 ))MB zram-compr=$(( _hm_z / 1024 ))MB zram-used=$(( _hm_u / 1024 ))MB"; fi
    echo "avail=$_hm_a free=$(( _hm_f / 1024 ))MB cached=$(( _hm_c / 1024 ))MB swapfree=$(( _hm_sf / 1024 ))MB swaptotal=$(( _hm_st / 1024 ))MB $_hm_zs"
}
# 诊断包用：一个进程的地址空间概况（32 位进程一共 3 GB 或 4 GB，堆调大 / 位图挪到堆外以后先用完的可能是地址）。
# status 里的 VmSize / VmRSS / VmSwap，再从 maps 算：全部映射、匿名映射（没有文件名，或者 [..]、memfd、ashmem、vdshm）、
# 大对象段的 Size 合计，映射之间的空洞合计和最大的一块。地址只取高 5 位十六进制（按页算），BusyBox awk 的整数不会溢出。
heap_vm() { # <pid>
    [ -r "${HT_PROC:-/proc}/$1/maps" ] || return 0
    _hv=
    while read -r _hv_k _hv_v _; do
        case "$_hv_k" in VmSize:|VmRSS:|VmSwap:) _hv="$_hv ${_hv_k%:}=${_hv_v}kB" ;; esac
    done 2>/dev/null < "${HT_PROC:-/proc}/$1/status"
    echo "status:$_hv"
    awk 'function h(s,  i, v) { v = 0; for (i = 1; i <= 5; i++) v = v * 16 + index("0123456789abcdef", substr(s, i, 1)) - 1; return v }
         { k = index($1, "-"); if (k != 9 || length($1) != 17 || $6 == "[vectors]") next
           s = h(substr($1, 1, 8)); e = h(substr($1, 10, 8)); c++; tot += e - s
           if (NF < 6 || $6 ~ /^\[/ || $6 ~ /^\/memfd:/ || $6 ~ /^\/dev\/ashmem/ || $6 ~ /^\/dev\/vdshm/) an += e - s
           if (index($0, "large object space")) { ln++; lz += e - s }
           if (c == 1) lo = substr($1, 1, 8); else if (s > pe) { g += s - pe; if (s - pe > bg) { bg = s - pe; ba = pa } }
           pe = e; pa = substr($1, 10, 8) }
         END { printf "maps: count=%d mapped=%dMB anonymous=%dMB large-objects=%d/%dMB | between %s and %s: free=%dMB largest-hole=%dMB at %s\n", c, tot / 256, an / 256, ln, lz / 256, lo, pa, g / 256, bg / 256, ba }' "${HT_PROC:-/proc}/$1/maps" 2>/dev/null
}
heap_limits() { # build.prop → ht_grow / ht_size（MB）；只读一次
    [ -n "$ht_grow" ] && return 0
    [ "$ht_grow_bad" = 1 ] && return 1
    _hl_g=; _hl_s=
    while IFS='=' read -r _hl_k _hl_v; do
        case "$_hl_k" in dalvik.vm.heapgrowthlimit) _hl_g=$_hl_v ;; dalvik.vm.heapsize) _hl_s=$_hl_v ;; esac
    done 2>/dev/null < "${HT_BUILD_PROP:-$R/system/build.prop}"
    case "$_hl_g" in *[!0-9]m|''|m) _hl_g= ;; *m) _hl_g=${_hl_g%m} ;; *) _hl_g= ;; esac
    case "$_hl_s" in *[!0-9]m|''|m) _hl_s= ;; *m) _hl_s=${_hl_s%m} ;; *) _hl_s= ;; esac
    case "$_hl_g" in ''|*[!0-9]*) _hl_g= ;; esac
    case "$_hl_s" in ''|*[!0-9]*) _hl_s= ;; esac
    [ -n "$_hl_g" ] || _hl_g=$_hl_s
    [ -n "$_hl_s" ] || _hl_s=$_hl_g
    if [ -z "$_hl_g" ] || [ "$_hl_g" -lt 16 ]; then ht_grow_bad=1; t "heap: no dalvik.vm.heapgrowthlimit / heapsize in build.prop, heap watch off"; return 1; fi
    ht_grow=$_hl_g; ht_size=$_hl_s
}
heap_large() { # <包名>：0 = 带 LARGE_HEAP（ApplicationInfo.FLAG_LARGE_HEAP = 1<<20）
    _hg_f=$(sed -n "s/^ *<package name=\"$1\" .* publicFlags=\"\(-\{0,1\}[0-9][0-9]*\)\".*/\1/p" "${HT_PKGS_XML:-$SYS/data/system/packages.xml}" 2>/dev/null | head -n 1)
    case "$_hg_f" in ''|-|*[!0-9-]*) return 1 ;; esac
    [ $(( (_hg_f >> 20) & 1 )) = 1 ]
}
heap_log() { # 一行进 $W/heap.log（诊断包里的 heap-trim.log，超过 16 KB 留后一半）和主日志
    _hlg="$(date '+%m-%d %H:%M:%S') $*"
    echo "$_hlg" >> $W/heap.log 2>/dev/null
    type log_cap >/dev/null 2>&1 && log_cap $W/heap.log 16384
    t "heap: $*"
}
# 系统拒发：ActivityManager 只肯发比它给这个进程记着的档更高的档（setProcessMemoryTrimLevel：trimMemoryLevel < level 才发）。
# 缓存进程不超过 3 个时它把“内存因子”算成 critical（按进程数算的，和真实内存无关），前台进程一启动就被它发过一次
# RUNNING_CRITICAL、记成 15——之后 am 再发同一档就是 "Failure to set the level"（#620 那台和模拟器都是这个状态；7.1 的 am
# 不认数字档位，16–19 也发不了）。碰到一次就把 pid 记进 $W/heap.refused：这个进程以后到点只记一行 trim-skip（堆涨到哪了，
# 诊断用），不再起 am。要真能发，得改框架那一处判断（见 docs / 交接笔记），宿主这边不用再动。
heap_trim_send() { # <包名> <pid> <堆 MB> <上限 MB> <百分比> <档 70|90>；行里 heap= 是大对象按 Size 的，rs= 是全按 Rss+Swap 的（$ht_rs_mb / $ht_los 由 heap_tick 备好）
    _hs_r=; [ -f $W/heap.refused ] && read -r _hs_r < $W/heap.refused 2>/dev/null
    if [ -n "$_hs_r" ] && [ "$_hs_r" = "$2" ]; then
        heap_log "trim-skip pkg=$1 pid=$2 heap=${3}MB limit=${4}MB pct=$5 rs=${ht_rs_mb:-?}MB los=${ht_los:-?} stage=$6 next>=${ht_gapn:-?}s (the system refused RUNNING_CRITICAL for this process before)"
        return 0
    fi
    heap_log "trim-send pkg=$1 pid=$2 heap=${3}MB limit=${4}MB pct=$5 rs=${ht_rs_mb:-?}MB los=${ht_los:-?} level=RUNNING_CRITICAL stage=$6 next>=${ht_gapn:-?}s"
    (
        _hs_o=$(adb_sh_t 20 "am send-trim-memory $1 RUNNING_CRITICAL" 2>&1 | tr '\r\n' '  ' | cut -c1-160)
        case "$_hs_o" in *"Failure to set the level"*) echo "$2" > $W/heap.refused; _hs_o="refused=1 am=\"$_hs_o\"" ;;
            *[!\ ]*) _hs_o="am=\"$_hs_o\"" ;; *) _hs_o="am=ok" ;; esac
        sleep "${HEAP_TRIM_AFTER:-10}"
        _hs_k=$(heap_kb "$2"); _hs_k=${_hs_k:-0 0 0 0}; _hs_r=${_hs_k#* }; _hs_r=${_hs_r%% *}; _hs_k=${_hs_k%% *}
        case "$_hs_k$_hs_r" in ''|*[!0-9]*) _hs_k=0; _hs_r=0 ;; esac
        _hs_m=$(( _hs_k / 1024 ))
        [ -d "${HT_PROC:-/proc}/$2" ] || _hs_o="$_hs_o gone=1"
        heap_log "trim-after pkg=$1 pid=$2 heap=${_hs_m}MB was=${3}MB limit=${4}MB pct=$(( _hs_m * 100 / $4 )) rs=$(( _hs_r / 1024 ))MB level=RUNNING_CRITICAL stage=$6 $_hs_o"
    ) </dev/null >>"${LOG:-/dev/null}" 2>&1 &
}
heap_tick() { # <开机秒数>；看门狗每轮调一次（屏幕亮、没冻结、不在唤醒窗口时）
    [ "${HEAP_TRIM:-1}" = 1 ] || return 0
    [ -f $W/booted ] && [ ! -f $W/saver_nofreeze ] || return 0   # 屏保但没冻结（saver_nofreeze）时也不看
    case "$1" in ''|*[!0-9]*) return 0 ;; esac
    ht_fg=; read -r ht_fg _ < $X/fg 2>/dev/null || true
    case "$ht_fg" in ''|com.veradroid.*|*[!A-Za-z0-9._]*) return 0 ;; esac
    if [ "$ht_fg" != "$ht_pkg" ]; then ht_pkg=$ht_fg; ht_pid=; ht_big=; ht_stage=0; ht_next=0; fi
    [ "$1" -ge "${ht_next:-0}" ] || return 0
    heap_limits || return 0
    if [ -z "$ht_pid" ] || [ ! -d "${HT_PROC:-/proc}/$ht_pid" ]; then
        ht_pid=$(${HT_PIDOF:-pidof} "$ht_pkg" 2>/dev/null); ht_pid=${ht_pid%% *}
        case "$ht_pid" in ''|*[!0-9]*) ht_pid=; ht_next=$(( $1 + 60 )); return 0 ;; esac
    fi
    # 初筛（不 fork）：VmRSS + VmSwap（kB）。堆是它的一部分，这个数没到上限的 PCT% 堆就不可能到
    _ht_r=0; _ht_s=0
    while read -r _ht_k _ht_v _; do
        case "$_ht_k" in VmRSS:) _ht_r=$_ht_v ;; VmSwap:) _ht_s=$_ht_v; break ;; esac
    done 2>/dev/null < "${HT_PROC:-/proc}/$ht_pid/status"
    case "$_ht_r$_ht_s" in *[!0-9]*) return 0 ;; esac
    _ht_p=${HEAP_TRIM_PCT:-70}; _ht_p2=${HEAP_TRIM_PCT2:-90}
    case "$_ht_p$_ht_p2" in ''|*[!0-9]*) _ht_p=70; _ht_p2=90 ;; esac
    _ht_lim=$ht_grow; [ "$ht_big" = 1 ] && _ht_lim=$ht_size
    [ $(( (_ht_r + _ht_s) / 1024 * 100 )) -ge $(( _ht_lim * _ht_p )) ] || return 0
    if [ -z "$ht_big" ]; then
        # 这里才查 LARGE_HEAP（sed 一遍 packages.xml）、核对 pid 还是这个包（pid 可能被别的进程重用）；一个前台应用只做一次
        _ht_c=$(tr '\0' '\n' < "${HT_PROC:-/proc}/$ht_pid/cmdline" 2>/dev/null | head -n 1)
        [ "$_ht_c" = "$ht_pkg" ] || { ht_pid=; return 0; }
        ht_big=0; heap_large "$ht_pkg" && ht_big=1
        if [ "$ht_big" = 1 ]; then
            _ht_lim=$ht_size
            [ $(( (_ht_r + _ht_s) / 1024 * 100 )) -ge $(( _ht_lim * _ht_p )) ] || return 0
        fi
    fi
    set -- "$1" $(heap_kb "$ht_pid")
    case "$2$3$4$5" in ''|*[!0-9]*) return 0 ;; esac
    [ -n "$5" ] || return 0
    _ht_kb=$2; ht_rs_mb=$(( $3 / 1024 )); ht_los="${4}x/$(( $5 / 1024 ))MB"
    _ht_mb=$(( _ht_kb / 1024 )); _ht_pct=$(( _ht_mb * 100 / _ht_lim ))
    _ht_gap=${HEAP_TRIM_GAP:-300}; case "$_ht_gap" in ''|*[!0-9]*) _ht_gap=300 ;; esac
    if [ "$_ht_pct" -lt "$_ht_p" ]; then
        # 堆还不到一半：60 秒内不再读 smaps（1.7 MB/秒的涨法从 50% 到 70% 也要 1 分钟）；过了一半每轮都看
        [ "$_ht_pct" -lt $(( _ht_p - 20 )) ] && ht_next=$(( $1 + 60 ))
        # 冷却过了、堆自己回到水位以下：这个应用的冷却回到 GAP
        [ -n "$ht_last" ] && [ $(( $1 - ht_last )) -ge "${ht_gapn:-$_ht_gap}" ] && ht_sent=
        return 0
    fi
    # 整机内存和 zram：一个进程每过一档（70% / 90%）记一行，和发不发、冷却没关系（#623 要的数据）
    _ht_st=1; [ "$_ht_pct" -ge "$_ht_p2" ] && _ht_st=2
    [ "$ht_mpid" = "$ht_pid" ] || { ht_mpid=$ht_pid; ht_mst=0; }
    if [ "$_ht_st" -gt "${ht_mst:-0}" ]; then
        ht_mst=$_ht_st; _ht_sl=$_ht_p; [ "$_ht_st" = 2 ] && _ht_sl=$_ht_p2
        heap_log "mem pkg=$ht_pkg pid=$ht_pid stage=$_ht_sl heap=${_ht_mb}MB limit=${_ht_lim}MB pct=$_ht_pct rs=${ht_rs_mb}MB los=$ht_los vmrss=$(( _ht_r / 1024 ))MB vmswap=$(( _ht_s / 1024 ))MB $(heap_mem)"
    fi
    # 冷却：上一次发过之后 GAP 秒内只有“第一次是 70% 档、现在过了 90%”才再发一次（离上一次至少 30 秒）。
    # 同一个应用冷却完了堆还在水位以上（它平时就用这么多，或者清不掉）：冷却每次翻倍，最长 6 × GAP（30 分钟），
    # 不让一个常年堆高的应用每 5 分钟被清一次缓存、起一次 am。换了应用、或者堆回到水位以下过，从 GAP 重新算。
    if [ -n "$ht_last" ] && [ $(( $1 - ht_last )) -ge 0 ] && [ $(( $1 - ht_last )) -lt "${ht_gapn:-$_ht_gap}" ]; then
        [ "${ht_stage:-0}" = 1 ] && [ "$_ht_pct" -ge "$_ht_p2" ] && [ $(( $1 - ht_last )) -ge 30 ] || return 0
        ht_stage=2; ht_last=$1
        heap_trim_send "$ht_pkg" "$ht_pid" "$_ht_mb" "$_ht_lim" "$_ht_pct" "$_ht_p2"
        return 0
    fi
    if [ "$ht_sent" = "$ht_pkg" ]; then
        ht_gapn=$(( ${ht_gapn:-$_ht_gap} * 2 )); [ "$ht_gapn" -le $(( _ht_gap * 6 )) ] || ht_gapn=$(( _ht_gap * 6 ))
    else ht_gapn=$_ht_gap; fi
    ht_sent=$ht_pkg; ht_last=$1
    if [ "$_ht_pct" -ge "$_ht_p2" ]; then ht_stage=2; heap_trim_send "$ht_pkg" "$ht_pid" "$_ht_mb" "$_ht_lim" "$_ht_pct" "$_ht_p2"
    else ht_stage=1; heap_trim_send "$ht_pkg" "$ht_pid" "$_ht_mb" "$_ht_lim" "$_ht_pct" "$_ht_p"; fi
    return 0
}
