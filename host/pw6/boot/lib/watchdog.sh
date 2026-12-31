# SPDX-License-Identifier: GPL-3.0-or-later
# 看门狗：每 10 秒看一次容器还在不在。桌面的命令走 lib/cmd.sh 的 FIFO（即时），这里只留旧的“命令文件”作后备：
#   $X/ctl/exit 返回 Kindle   $X/ctl/stop 关机   $X/ctl/restart 只重启系统   $X/ctl/diag 存诊断日志
# vmstat_realign <vmstat 文件>：4.9 lab126 内核的 /proc/vmstat 名字错位（见 diag_save 里的说明），对齐后输出到 stdout。
# pgmajfault 之后第一个值是 pgfmfault，之后每个值配上一行的名字；最后一个计数（zmc_lru_migration_nomem）内核没输出，不写。
# 读小文件不起进程（看门狗一轮里七成的外部命令是 $(cat 小文件)，走查 12-25）。每个用到的文件自己带一份定义：有的库会被单独引用。
# fis <文件> <值>：文件第一行等于这个值（代替 [ "$(cat f 2>/dev/null)" = v ]）；rd <变量> <文件>：第一行读进变量，读不了时变量为空并返回 1。
fis() { _fi=; [ -r "$1" ] && { read -r _fi < "$1"; } 2>/dev/null; [ "$_fi" = "$2" ]; }
rd() { eval "$1="; [ -r "$2" ] || return 1; { read -r "$1" < "$2"; } 2>/dev/null; return 0; }
vmstat_realign() {
    awk 's == 0 { print; if ($1 == "pgmajfault") s = 1; next }
         s == 1 { print "pgfmfault", $2; p = $1; s = 2; next }
         { print p, $2; p = $1 }' "$1"
}
# 诊断日志：存进 Android 存储的 Diagnostics/<时间>/，不含书的文件
diag_save() {
    d=$SYS/data/media/0/Diagnostics/$(date +%Y%m%d-%H%M%S)
    DIAG_LAST_DIR=$d
    mkdir -p $d && chmod 777 $SYS/data/media/0/Diagnostics $d 2>/dev/null
    {
        echo "VeraDroid diagnostics"
        date
        echo "model=$(cat $SYS/model 2>/dev/null)"
        echo "version=$(cat $SYS/version 2>/dev/null)"
        echo "firmware=$(head -1 /etc/prettyversion.txt 2>/dev/null)"
        echo "mode=$(cat $W/mode 2>/dev/null || echo namespace)"
        echo "kernel=$(uname -a 2>/dev/null)"
        echo "cmdline=$(cat /proc/cmdline 2>/dev/null)"
        echo "soc=$(cat /proc/device-tree/compatible 2>/dev/null | tr '\0' ' ')"
        echo "fb=$(cat /sys/class/graphics/fb0/virtual_size 2>/dev/null)"
        _dbat=; _dhst=
        for _bp in /sys/class/power_supply/*; do fis "$_bp/type" Battery && [ -r "$_bp/status" ] && { _dhst=1; break; }; done
        for _bp in /sys/class/power_supply/*; do
            fis "$_bp/type" Battery || continue
            [ -n "$_dhst" ] && [ ! -r "$_bp/status" ] && continue
            _dc=$(cat "$_bp/capacity" 2>/dev/null)
            case "$_dc" in ''|*[!0-9]*) ;; *) [ "$_dc" -le 100 ] 2>/dev/null && { _dbat=$_dc; break; } ;; esac
        done
        [ -n "$_dbat" ] || [ -r /sys/class/backlight/fp9967-bl0/brightness ] || _dbat=$(lipc-get-prop com.lab126.powerd battLevel 2>/dev/null)
        echo "battery=$_dbat"
    } > $d/README.txt 2>/dev/null
    # 主日志进诊断包时把蓝牙 / 网络设备的地址后三段盖掉（bt.sh bt_redact；日志里有 “bt: bond <地址>” 这类行）
    if type bt_redact >/dev/null 2>&1; then bt_redact < $LOG > $d/veradroid.log 2>/dev/null || cp $LOG $d/veradroid.log 2>/dev/null
    else cp $LOG $d/veradroid.log 2>/dev/null; fi
    cp $W/epd.log $d/epd.log 2>/dev/null
    # 翻页延迟统计（turnlat_tick）：这次启动以来各档的次数和最近的慢操作
    type turnlat_report >/dev/null 2>&1 && turnlat_report > $d/turn-latency.txt 2>/dev/null; [ -s $d/turn-latency.txt ] || rm -f $d/turn-latency.txt
    cp $W/input.log $d/input.log 2>/dev/null
    cp $W/input-taps.txt $d/input-taps.txt 2>/dev/null   # 最近 64 次点按 / 轻滑的轨迹和判定（veradroid-input，S19 #440）
    # 关键耗时（S9，不靠 logd）：宿主记的打开 / 切换应用、回 Kindle、再进入、唤醒、冷启动；桌面记的书库 / 阅读器打开
    tm_save; cp $W/timing.log $d/timing.log 2>/dev/null
    cp $W/heap.log $d/heap-trim.log 2>/dev/null                  # 堆快满时发的 trim 通知（memkeep.sh heap_tick）：发之前 / 之后各一行
    cp $W/uistall.txt $d/ui-stall.txt 2>/dev/null                 # 画面整体停住时的现场（memkeep.sh ui_stall_watch）
    cp $W/compile-restart.txt $d/compile-restart.txt 2>/dev/null   # 锁屏编译时应用又起来的来由（compile.sh compile_restart_why）
    cp $VD/logs/timing.log $d/timing-saved.log 2>/dev/null       # 用户存储里存的那份（第一行 boot_id；这一轮还没记过时是重启前的）
    cp $VD/logs/timing.prev.log $d/timing-prev-boot.log 2>/dev/null   # 上一次开机（闪退 / 重启前）存下的
    cp $SYS/data/data/com.veradroid.home/files/timing.log $d/verahome-timing.log 2>/dev/null
    # 停止 / 安装的记录不在 veradroid.log 里：用户诊断 里更新后有一次“启动后 10 秒被停掉、再点启动 20 分钟没反应”，
    # 当时 stop.sh 和安装器写了什么没有带上来
    tail -c 65536 /tmp/veradroid-stop.log > $d/stop.log 2>/dev/null || cp $VD/logs/stop-run.log $d/stop.log 2>/dev/null   # 重启过：stop.sh 存下的那份（S22）
    # 诊断包里的文件名照旧（veradroid-install.log 等）：新位置 veradroid/logs/ 没有就取根目录老版本写的那份   (root-legacy: 只是诊断包里的名字)
    for f in install install-detail uninstall autoupdate fsck localupdate resize; do
        dsl=/mnt/base-us/veradroid/logs/$f.log; [ -f "$dsl" ] || dsl=/mnt/base-us/veradroid-$f.log   # root-legacy
        [ -f "$dsl" ] && tail -c 65536 "$dsl" | tr '\r' '\n' | grep -av '下载中' > "$d/veradroid-$f.log" 2>/dev/null
    done
    tail -c 1024 /mnt/base-us/veradroid/state/resize.last > $d/resize-last.txt 2>/dev/null   # 上次调整系统盘大小的结果（#711：文件后来变短，要对得上时间）
    # 启动失败的原因（书库 / KUAL 每点一次记一行，vd_notice 的原因）和停止时的自检：社区报告“点启动进不去”时诊断包里一直没有这两份
    tail -c 65536 /mnt/base-us/veradroid/logs/start.log > $d/start.log 2>/dev/null
    tail -c 32768 $VD/last-stop.log > $d/last-stop.log 2>/dev/null
    # 回到 Kindle 10 秒后那批事（书库入口、书库活封面、重扫、回 Kindle 检查）的日志只写在 $W/fw-after.log，以前没进诊断包：
    # 用户说“书库里不显示正在读的书”时看不到活封面那一步是找不到封面还是根本没跑（#619）
    tail -c 16384 $W/fw-after.log > $d/fw-after.log 2>/dev/null
    # 蓝牙探测（bt.sh bt_diag，只读、每条命令限时）：固件蓝牙服务有哪些发现属性、有没有自带命令行、桥接上没有（#604 #327）
    type bt_diag >/dev/null 2>&1 && bt_diag > $d/bt-probe.txt 2>&1
    # 电量记录（energy.sh：最多每 10 分钟一行 时间 / 电量 / 充电 / 状态）：“待机掉电快”的诊断包里一直没有它。只取最后 64 KB
    tail -c 65536 $SYS/battery.log > $d/battery.log 2>/dev/null
    ls -la $VD/apps $VD/update 2>/dev/null > $d/kindle-apps-folder.txt
    # Full host-side picture, not a 300-line tail.
    if type bt_redact >/dev/null 2>&1; then dmesg 2>/dev/null | bt_redact > $d/kindle-dmesg.txt; else dmesg > $d/kindle-dmesg.txt 2>/dev/null; fi   # 内核日志里也有蓝牙 / 无线的地址
    cat /proc/last_kmsg > $d/kindle-last_kmsg.txt 2>/dev/null
    # 重启前的系统日志：/var/log/messages 在内存盘里，重启就没了；Kindle 自己轮转存下的几份还在。只取最近八份里和崩溃有关的行
    # （Mini #654 / #659：程序接连出错、机器重启，重启后提交的诊断里看不到出事那一刻；完整版 #651、#614 这类“卡住 / 重启”也用得上）。
    # 开头带一段目录列表：以后的诊断里能看到这台机器上轮转日志叫什么名字。目录不在就不生成文件。DG_KLOG 只给测试用。
    _dg_kl=${DG_KLOG:-/var/local/log}
    if [ -d "$_dg_kl" ]; then
        {
            echo "=== ls $_dg_kl"
            ls -la "$_dg_kl" 2>/dev/null | tail -n 15
            # 只取带编号的轮转日志（messages_00000017_20261225171504.gz）：messages_oldest / messages_youngest 是 8 字节的编号文件，
            # 以前也占名额。每份只有 9–27 分钟，取最近 8 份（走查：3 份里只剩 2 份真日志，重启后过半小时再传就看不到重启前了）
            # 12-26（#683 / #676 / #687：老机型“死机”“自己重启”，重启后才提交的诊断）：
            # 1. 这几份按时间从旧到新连着读，内核时间回到 0 的地方就是重启过：把重启前最后 20 条内核日志原样带上
            #    （只带内核行，和诊断里本来就有的 dmesg 是同一类内容；别的行可能有书名之类，不带）。以前只留匹配关键字的行，
            #    机器死机重启那一刻前后内核说了什么正好看不到。
            # 2. Kindle 自己的 Java 进程成片的 segfault（同一个线程池、同一个地址，是它正常的空指针检查）以前能占满名额：
            #    同名（不看数字）同地址的只留前 2 条，其余只报个数。
            # 每份仍然最多 150 行匹配的。
            # 最后接上还没轮转的那一份（/var/log/messages）：刚重启完马上提交时，重启前那几行已经在轮转文件里，
            # 内核时间回到 0 的那一下还只在这一份里，不读它就标不出“这里重启过”（走查 12-27：重启后 31 秒生成，0 处标记）。DG_KCUR 只给测试用。
            for _dg_pm in $(ls -tr "$_dg_kl"/messages_[0-9]* 2>/dev/null | tail -n 8) "${DG_KCUR:-/var/log/messages}"; do
                [ -f "$_dg_pm" ] || continue
                echo "=== $_dg_pm"
                case "$_dg_pm" in *.gz) zcat "$_dg_pm" 2>/dev/null || gunzip -c "$_dg_pm" 2>/dev/null ;; *) cat "$_dg_pm" 2>/dev/null ;; esac
            done | awk '
                /^=== / { if (dup > 0) { print "（上面这一份里另有 " dup " 行重复的 segfault 没有列出）"; dup = 0 } print; nf = 0; next }
                {
                    isk = ($0 ~ /^[0-9]+:[0-9]+ \[ *[0-9]+\.[0-9]+\] /)
                    if (isk) {
                        t = $0; sub(/^[^[]*\[ */, "", t); sub(/\].*$/, "", t); t += 0
                        if (t < 1 && lastk > 30) {
                            print "--- 这里重启过：重启前最后的内核日志 ---"
                            for (i = (kn > 20 ? kn - 20 : 0); i < kn; i++) if (!ks[i % 20]) print kb[i % 20]
                            print "--- 重启后 ---"
                            kn = 0
                        }
                        lastk = t
                    }
                    out = 0
                    if (nf < 150 && tolower($0) ~ /segfault|out of memory|oom[-_ ]|killed process|panic|oops|bug:|i\/o error|ext[34]-fs|fat-fs|vdloop|lowmem|restarts=|rebooting|shutdown:|restarting system|watchdog/) {
                        keep = 1
                        if ($0 ~ /segfault/) {
                            k = $0; sub(/^[0-9]+:[0-9]+ \[[^]]*\] */, "", k); sub(/ addr:.*$/, "", k)
                            pc = k; sub(/^.* pc: */, "", pc); nm = k; sub(/ \(.*$/, "", nm); gsub(/[0-9]+/, "", nm)
                            if (++seg[nm "@" pc] > 2) { dup++; keep = 0 }
                        }
                        if (keep) { print; nf++; out = 1 }
                    }
                    if (isk) { kb[kn % 20] = $0; ks[kn % 20] = out; kn++ }
                }
                END { if (dup > 0) print "（上面这一份里另有 " dup " 行重复的 segfault 没有列出）" }' 2>/dev/null |
                { if type bt_redact >/dev/null 2>&1; then bt_redact; else cat; fi; }
        } > "$d/kindle-prev-messages.txt" 2>/dev/null || true
        [ -s "$d/kindle-prev-messages.txt" ] || rm -f "$d/kindle-prev-messages.txt"
    fi
    cat /proc/meminfo > $d/kindle-meminfo.txt 2>/dev/null
    cat /proc/loadavg > $d/kindle-loadavg.txt 2>/dev/null
    cat /proc/interrupts > $d/kindle-interrupts.txt 2>/dev/null
    # 电源探测（energy.sh power_probe，只读）：电池节点、处理器空闲档、挂起统计、5 秒里的中断增量（调研第 58 轮，#624 #626）
    type power_probe >/dev/null 2>&1 && power_probe > $d/kindle-power-probe.txt 2>&1
    cat /proc/diskstats > $d/kindle-diskstats.txt 2>/dev/null
    cat /proc/mounts > $d/kindle-mounts.txt 2>/dev/null
    ps > $d/kindle-ps.txt 2>/dev/null
    # 每个宿主进程的常驻内存（kindle-ps.txt 的 ps 不带 RSS，没法统计 Kindle 界面那批进程占多少）：KB、名字、upstart 任务名看 comm
    { echo "# rss_kb swap_kb pid comm (host processes, VmRSS / VmSwap from /proc/PID/status)"
      for ps_p in /proc/[0-9]*; do
          awk -v p="${ps_p##*/}" '/^Name:/ { n = $2 } /^VmRSS:/ { r = $2 } /^VmSwap:/ { s = $2 } END { if (r != "") print r, (s == "" ? 0 : s), p, n }' "$ps_p/status" 2>/dev/null
      done | sort -rn; } > $d/kindle-ps-mem.txt 2>/dev/null
    # 档位自动选择（tier.sh）：测速结果和这次用上的默认值
    { cat $VD/state/tier.bench 2>/dev/null; echo "-- applied"; cat $W/tier.applied 2>/dev/null; } > $d/veradroid-tier.txt 2>/dev/null
    df -h > $d/kindle-df.txt 2>/dev/null
    free > $d/kindle-free.txt 2>/dev/null
    # 前光：powerd 的亮度 / 自动亮度 / 传感器读数、sysfs 实际值、桌面看到的状态（“调亮度没反应”时要看）
    { if [ ! -r /sys/class/backlight/fp9967-bl0/brightness ]; then
          for fl_k in flIntensity flMaxIntensity flRawIntensity flAuto alsLux currentAmberLevel; do echo "$fl_k=$(lipc-get-prop com.lab126.powerd $fl_k 2>&1)"; done
      else
          echo "fp9967-skip-powerd-lipc=1"
          # KS3 / KSC：进 Android 前 Kindle 的四通道原值、认出的灯光表、Android 的逻辑档位（framework.sh fpl_kindle_save）
          echo "kindle-saved=$(cat $W/fl.kindle 2>/dev/null) lut=$(cat $W/fl.lut 2>/dev/null) logical=$(cat $W/fp9967.logical 2>/dev/null)"
      fi
      for fl_d in /sys/class/backlight/*; do [ -d "$fl_d" ] && echo "${fl_d##*/}: brightness=$(cat $fl_d/brightness 2>/dev/null) actual=$(cat $fl_d/actual_brightness 2>/dev/null) max=$(cat $fl_d/max_brightness 2>/dev/null)"; done
      echo "-- ctl/status"; cat $X/ctl/status 2>/dev/null; } > $d/kindle-frontlight.txt 2>&1
    { command -v powerd_test >/dev/null 2>&1 && vd_timeout 5 powerd_test -s 2>&1
      echo "-- wakeup_sources"; cat /sys/kernel/debug/wakeup_sources 2>/dev/null || cat /proc/wakelocks 2>/dev/null; } > $d/kindle-powerd.txt 2>&1
    { ls -la /var/local/platform-metrics/ /var/local/upstart/; df -k /var/local; initctl status platformmetricsd; initctl status minerva_service; } > $d/kindle-varlocal.txt 2>&1   # 开机卡树的排查（framework.sh pm_pending_guard）
    for f in version cmdline cpuinfo partitions filesystems modules devices buddyinfo vmstat zoneinfo slabinfo pagetypeinfo softirqs locks keys stat swaps; do
        cat /proc/$f > $d/kindle-proc-$f.txt 2>/dev/null
    done
    # 4.9 lab126 内核（MediaTek：PW5、Kindle 2022 等）在事件枚举里加了 PGFMFAULT 却没在 vmstat 名字表里加名字，
    # /proc/vmstat 里 pgmajfault 之后的每个名字显示的都是前一个计数（drop_pagecache 实际是 pgrotated，pgscan_direct 实际是
    # pgscan_kswapd……）。另存一份对齐后的，排查看 kindle-proc-vmstat-aligned.txt（fix/dropcache 2026-12-17）
    case "$(uname -r 2>/dev/null)" in 4.9.*-lab126*) grep -q "^pgfmfault " $d/kindle-proc-vmstat.txt 2>/dev/null || vmstat_realign $d/kindle-proc-vmstat.txt > $d/kindle-proc-vmstat-aligned.txt 2>/dev/null ;; esac
    # 性能排查（perf/sys 2026-12-17）：内存 / 调速器 / IO 的实际参数，KSM 合并了多少（老机型 ksmd 18–49 s CPU/小时，收益没有数据），
    # zram 压缩率。/proc/stat 的 processes 是开机以来 fork 次数，btime 配 uptime 算每小时多少。
    { for f in swappiness watermark_scale_factor min_free_kbytes extra_free_kbytes vfs_cache_pressure page-cluster compaction_proactiveness dirty_ratio dirty_background_ratio overcommit_memory; do
          [ -r /proc/sys/vm/$f ] && echo "vm.$f=$(cat /proc/sys/vm/$f 2>/dev/null)"; done
      for f in /sys/kernel/mm/ksm/*; do [ -f "$f" ] && echo "ksm.${f##*/}=$(cat $f 2>/dev/null)"; done
      for f in /sys/block/zram*/mm_stat /sys/block/zram*/disksize /sys/block/zram*/comp_algorithm; do [ -f "$f" ] && echo "$f=$(cat $f 2>/dev/null)"; done
      for c in /sys/devices/system/cpu/cpu[0-9]*/cpufreq; do [ -d "$c" ] || continue
          for f in scaling_governor scaling_cur_freq scaling_min_freq scaling_max_freq; do echo "$c/$f=$(cat $c/$f 2>/dev/null)"; done
          [ -f $c/stats/time_in_state ] && { echo "$c/stats/time_in_state:"; cat $c/stats/time_in_state 2>/dev/null; }; done
      for q in /sys/block/mmcblk[0-9]/queue /sys/block/loop[0-9]*/queue; do [ -d "$q" ] && echo "$q: sched=$(cat $q/scheduler 2>/dev/null) ra=$(cat $q/read_ahead_kb 2>/dev/null)"; done
      cat /proc/uptime; } > $d/kindle-vmtune.txt 2>&1
    cp -a /sys/fs/pstore "$d/kindle-pstore" 2>/dev/null || true
    for f in /var/log/messages /var/log/syslog; do
        [ -f "$f" ] || continue
        if type bt_redact >/dev/null 2>&1; then bt_redact < "$f" > "$d/host-$(basename $f).txt" 2>/dev/null || true
        else cp "$f" "$d/host-$(basename $f).txt" 2>/dev/null || true; fi
    done
    # Android crash/ANR state is more useful than another summary dump.
    for x in anr tombstones system/dropbox log; do
        if [ -e "$SYS/data/$x" ]; then
            cp -a "$SYS/data/$x" "$d/android-$(echo $x | tr / -)" 2>/dev/null || true
        fi
    done
    if kill -0 "$P" 2>/dev/null && [ ! -f $W/frozen ]; then
        # Full Android state: all logcat buffers (main/system/crash/events/
        # kernel/radio), every dumpsys service, props, settings, network.
        adb_sh 'export PATH=/system/bin:/system/xbin; logcat -G 8M' >/dev/null 2>&1 || true
        adb_sh 'export PATH=/system/bin:/system/xbin; logcat -b all -d -v threadtime' > $d/android-logcat-all.txt 2>&1
        adb_sh 'export PATH=/system/bin:/system/xbin; logcat -b events -d -v threadtime' > $d/android-logcat-events.txt 2>&1
        adb_sh 'export PATH=/system/bin:/system/xbin; logcat -b crash -d -v threadtime' > $d/android-logcat-crash.txt 2>&1
        adb_sh 'export PATH=/system/bin:/system/xbin; getprop' > $d/android-getprop.txt 2>&1
        grep -q '^\[init.svc.logd\]: \[running\]' $d/android-getprop.txt 2>/dev/null || echo "logd=stopped (android logcat empty: low-RAM energy saving; see timing.log)" >> $d/README.txt
        # 没开机完成（system_server 起不来、binder 不通）时 dumpsys / settings / pm 每条都只会留下一行
        # "Aborted"（用户诊断：几十个 23 字节的文件）。日志和属性上面已经有了，这里只记一句。
        if ! grep -q '^\[sys.boot_completed\]: \[1\]' $d/android-getprop.txt 2>/dev/null; then
            echo "android has not finished booting: dumpsys skipped (see android-logcat-all.txt and android-tombstones)" > $d/android-NOT-BOOTED.txt
        else
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys' > $d/android-dumpsys-all.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys meminfo' > $d/android-meminfo.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys activity activities' > $d/android-activities.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys activity processes' > $d/android-processes.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys window' > $d/android-window.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys input' > $d/android-input.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys battery' > $d/android-battery.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys power' > $d/android-power.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys connectivity' > $d/android-connectivity.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys wifi' > $d/android-wifi.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys display' > $d/android-display.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys SurfaceFlinger' > $d/android-surfaceflinger.txt 2>&1
            # 微信读书按装着的包名收（.eink / 手机版 / .einl 这类改名版都要），每个前面一行 "### 包名"
            dg_wr=$(weread_pkgs)
            for dg_p in $dg_wr; do echo "### $dg_p"; adb_sh "export PATH=/system/bin:/system/xbin; dumpsys package $dg_p"; done > $d/android-weread-package.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; settings list global' > $d/android-settings-global.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; settings list secure' > $d/android-settings-secure.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; ip addr' > $d/android-ip.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; netstat -tunlp' > $d/android-netstat.txt 2>&1
            # AOSP 7.1 toolbox top -n 1 compares two back-to-back /proc/stat reads without sleeping first,
            # dividing by total_delta_time==0 (SIGFPE) and dropping bogus tombstones. Use host BusyBox top + Android ps -t.
            top -b -n 1 > $d/android-top.txt 2>&1 || true
            adb_sh 'export PATH=/system/bin:/system/xbin; ps -t' > $d/android-top-threads.txt 2>&1
            # 7.1 的 toolbox ps 不认 Android 8 以后的 -A / -o（30 个诊断包这里全是 "bad pid '-A'"）：不带参数就是全部进程（含 RSS），
            # -P 加调度组（fg / bg），-p 加优先级 / nice
            adb_sh 'export PATH=/system/bin:/system/xbin; ps -P -p' > $d/android-ps-all.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys -l' > $d/android-dumpsys-list.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys cpuinfo' > $d/android-cpuinfo.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys meminfo -a' > $d/android-meminfo-all.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys procstats --hours 6' > $d/android-procstats.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys batterystats --charged' > $d/android-batterystats.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys alarm' > $d/android-alarm.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys jobscheduler' > $d/android-jobscheduler.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys package' > $d/android-package-all.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys activity top' > $d/android-activity-top.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys gfxinfo com.veradroid.home' > $d/android-gfx-home.txt 2>&1
            for dg_p in $dg_wr; do echo "### $dg_p"; adb_sh "export PATH=/system/bin:/system/xbin; dumpsys gfxinfo $dg_p"; done > $d/android-gfx-weread.txt 2>&1
            # 微信读书（和当时在前台的应用）各自的详细内存：Dalvik Heap、Views、Activities 的数量（全局的 android-meminfo.txt 里没有）。
            # 这个系统的 ART 堆是 memfd 映射，dumpsys 把它算进 Other mmap（Dalvik Heap 的 Pss 是 0）：每个包前面加一行宿主从 smaps 算的堆
            dg_fg=; read -r dg_fg _ < $X/fg 2>/dev/null || true
            case "$dg_fg" in ''|com.veradroid.*|*[!A-Za-z0-9._]*) dg_fg= ;; esac
            case " $dg_wr " in *" $dg_fg "*) dg_fg= ;; esac
            for dg_p in $dg_wr $dg_fg; do
                dg_pp=$(pidof "$dg_p" 2>/dev/null); dg_pp=${dg_pp%% *}
                dg_hk=; [ -n "$dg_pp" ] && type heap_kb >/dev/null 2>&1 && dg_hk=$(heap_kb "$dg_pp")
                echo "### $dg_p pid=${dg_pp:-none (not running)}${dg_hk:+ java-heap-smaps(kB: large objects by Size / all by Rss+Swap / large-object mappings / their Size)=${dg_hk}}"
                # 地址空间：VmSize、匿名映射合计、最大空洞（#623：堆调大或位图挪到堆外以后，先用完的可能是 3 GB 地址）
                [ -n "$dg_pp" ] && type heap_vm >/dev/null 2>&1 && heap_vm "$dg_pp"
                [ -n "$dg_pp" ] && adb_sh "export PATH=/system/bin:/system/xbin; dumpsys meminfo -a $dg_p"
            done > $d/android-app-meminfo.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys media.audio_flinger' > $d/android-audio.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys sensorservice' > $d/android-sensors.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys deviceidle' > $d/android-deviceidle.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys usagestats' > $d/android-usagestats.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys diskstats' > $d/android-diskstats.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; df -h' > $d/android-df.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; mount' > $d/android-mounts.txt 2>&1
            for _dm in df mounts; do [ -s $d/android-$_dm.txt ] || echo "(empty inside the container: chroot mode hides mounts outside its root; see kindle-df.txt / kindle-mounts.txt)" > $d/android-$_dm.txt; done
        fi
    fi
    # cp -a 拷来的 pstore / anr / tombstones 等子目录保留了原来的属主和权限（root 0700 之类）：桌面和手机管理页（system 身份）
    # 删不掉里面的文件，整个诊断文件夹也就删不掉（反馈 #154）。全部放开读写
    chmod -R a+rwX "$d" 2>/dev/null || true
    t "diagnostics saved: $d"
}

# 返回 Kindle：RETURN_MODE=freeze 时冻结留在内存（再打开几秒），否则关掉。在哪个辅助进程里调都行，调完结束该进程。
# 停 / 冻 Android 之前让桌面把攒着的阅读时长同步写盘（桌面 378 起：Stats.flushForegroundSync，写完往 $X/home/act.ack 里写 act.flush）。
# 阅读统计攒 5 分钟写一次以后，读着书返回 Kindle / 关闭 / 重启时不通知就会丢最多 5 分钟：完全退出那条路（内存小的机器、3.0 内核默认）
# 连 ctl/sleep 都不发（走查 2.0.209 候选：读 125 秒直接返回，磁盘上 +0 秒）。只在第三方应用在前台时做；等应答最多 STATS_FLUSH_TRIES
# （15）× 0.1 秒，桌面没应答（旧版桌面、卡住）就照常往下走。冻着 / 屏保时桌面收不到，不做。
stats_flush_wait() {
    [ -f $W/booted ] && [ -d $X/ctl ] || return 0
    [ -f $W/frozen ] || [ -f $W/saver_frozen ] || [ -f $W/idlefz ] && return 0
    _sf_fg=; [ -r $X/fg ] && { read -r _sf_fg < $X/fg; } 2>/dev/null
    case "$_sf_fg" in ''|home|com.veradroid.home|com.veradroid.ime) return 0 ;; esac
    rm -f $X/home/act.ack 2>/dev/null      # 上一次留下的应答（可能正好也是 act.flush）不能算数
    : > $X/ctl/.act.flush.$$ 2>/dev/null && mv -f $X/ctl/.act.flush.$$ $X/ctl/act.flush 2>/dev/null || return 0
    _sf_i=0; _sf_n=${STATS_FLUSH_TRIES:-15}; case "$_sf_n" in ''|*[!0-9]*) _sf_n=15 ;; esac
    while [ $_sf_i -lt $_sf_n ]; do
        _sf_a=; [ -f $X/home/act.ack ] && [ ! -L $X/home/act.ack ] && { read -r _sf_a < $X/home/act.ack; } 2>/dev/null
        [ "$_sf_a" = act.flush ] && break
        usleep 100000 2>/dev/null || sleep 1
        _sf_i=$((_sf_i + 1))
    done
    [ "$_sf_a" = act.flush ] && t "stats: desktop wrote the pending reading time (${_sf_i}00 ms)" || t "stats: no answer from the desktop to the flush request after ${_sf_i}00 ms, going on"
    rm -f $X/ctl/act.flush 2>/dev/null
    return 0
}
do_exit() {
    touch $W/exit.ack 2>/dev/null       # action.sh exit_send：命令监听接到了
    # 同一时间只做一次（命令监听晚到的 exit 和 action.sh 的后备 --exit 可能都来）：锁里记着 pid，那个进程还在就不做
    de_me=
    [ -r /proc/self/stat ] && read -r de_me _ < /proc/self/stat
    [ -n "$de_me" ] || de_me=$(sh -c 'echo $PPID' 2>/dev/null)
    [ -n "$de_me" ] || de_me=$$
    if ! mkdir $W/exiting 2>/dev/null; then
        rd de_p "$W/exiting/pid"
        if [ -n "$de_p" ] && [ "$de_p" != "$de_me" ] && grep -q "veradroid.sh" /proc/$de_p/cmdline 2>/dev/null; then t "return to kindle already in progress (pid $de_p)"; exit 0; fi
    fi
    echo "$de_me" > $W/exiting/pid
    settings_load
    t "return to kindle requested"
    stats_flush_wait     # 桌面先把攒着的阅读时长写盘（冻结和完全退出两条路都要：后面可能直接停容器）
    tm_now; _tm_ex=$TM_NOW; _tm_exp=$(cat $W/appprof.pkg 2>/dev/null)   # 回 Kindle 计时起点（timing.log，S9）
    # 开机还没完成（卡在“扫描系统应用”之类）时用户要回 Kindle：不能把一个半截的 Android 冻结留着（下次点“启动”只会解冻出同一个卡住的 Android，
    # 而且 android_unusable 在开机中不判断）。存一份现场、记一次失败，然后完整停掉：下次启动是干净的冷启动。
    if [ ! -f $X/ctl/booted ] && [ ! -f $W/booted ] && alive $W/boot.pid; then
        t "return to kindle during boot: stopping Android completely (not freezing a half-booted system)"
        if type bw_diag >/dev/null 2>&1; then
            BW_DIAG_FAST=1 bw_diag "${last:-?}" "user left during boot" "" "" "" >/dev/null 2>&1
            bw_fail "${last:-?}" "0" "user-exit" >/dev/null 2>&1
        fi
        log_release; sh $VD/boot/stop.sh >/dev/null 2>&1
        exit 0
    fi
    # 插着电脑回 Kindle、固件是 USB 大容量存储（S24 / #456，usb.sh）：volumd 一唤醒就处理攒着的插线事件、约 1 秒后卸下整个 /mnt/base-us，
    # 冻着的系统盘会被卡在摘下来的挂载树上。这种时候不冻结，完全退出；volumd 按住到系统盘卸完（stop.sh 结尾放开）
    if [ "$RETURN_MODE" = freeze ] && [ -d $FZ ] && type usb_freeze_unsafe >/dev/null 2>&1 && usb_freeze_unsafe; then
        t "return to kindle: a computer is attached and this firmware exports the whole user store (USB mass storage): stopping Android completely instead of freezing"
        usb_hold_volumd "$de_me"
        log_release; sh $VD/boot/stop.sh >/dev/null 2>&1
        tm_log exit "$_tm_ex" "stop-usb app=$_tm_exp"; tm_save
        exit 0
    fi
    if [ "$RETURN_MODE" = freeze ] && [ -d $FZ ]; then
        touch $X/ctl/sleep
        # 多看在前台时换过的显示密度：冻结前换回默认（显示桥已经挡住，看不到重排；解冻时再按前台应用换回去，appprof.sh）
        type appprof_density_reset >/dev/null 2>&1 && appprof_density_reset
        if android_freeze; then
            touch $W/frozen
            cpu_gov_restore 2>/dev/null || true   # android_freeze 切到 powersave 是给屏保用的；回到 Kindle 界面要恢复原来的调速器
            type ktch_boost_restore >/dev/null 2>&1 && ktch_boost_restore 2>/dev/null || true
            input_release
            wifi_ps_restore 2>/dev/null || true   # 回到 Kindle：Wi-Fi 省电交还 Kindle（WIFI_PS=off / auto 临时关掉的）
            wifi_restore_iface 2>/dev/null || true   # 回到 Kindle：清除 disableInterfaces.wifi=(1)，避免原生 Kindle Wi-Fi 失效
            if fis "$W/mode" chroot || { type hostns >/dev/null 2>&1 && hostns; }; then
                type hostnet_fix_rules >/dev/null 2>&1 && hostnet_fix_rules 2>/dev/null || true
            fi
            # 收集自身及祖先 PID：通过备用通道由 watchdog 自身调 do_exit() 时不能误杀自己（否则跳过 framework_start 导致 Kindle UI 卡死）
            de_anc=" $de_me "
            _ap=$de_me; _ai=0
            while [ $_ai -lt 16 ]; do
                _ap=$(awk '$1=="PPid:"{print $2; exit}' /proc/$_ap/status 2>/dev/null)
                case "$_ap" in ''|0|1|*[!0-9]*) break ;; esac
                de_anc="$de_anc$_ap "
                _ai=$((_ai + 1))
            done
            _de_skip=; rd de_k "$W/sleep.pid"
            [ -n "$de_k" ] && case "$de_anc" in *" $de_k "*) _de_skip=1 ;; esac
            [ -n "$_de_skip" ] || { type sleep_watch_stop >/dev/null 2>&1 && sleep_watch_stop; }
            _de_skip=; rd de_k "$W/usb.pid"
            [ -n "$de_k" ] && case "$de_anc" in *" $de_k "*) _de_skip=1 ;; esac
            [ -n "$_de_skip" ] || { type usb_watch_stop >/dev/null 2>&1 && usb_watch_stop; }   # 回到 Kindle：插线由 Kindle 自己处理
            for f in sleep lipc guard watchdog; do
                de_k=$(cat $W/$f.pid 2>/dev/null)
                case "$de_k" in ''|*[!0-9]*) continue ;; esac
                case "$de_anc" in *" $de_k "*) continue ;; esac
                kill "$de_k" 2>/dev/null
            done
            # 大容量存储固件：冻结期间插电脑时先完全停掉 Android、卸下系统盘再让 Kindle 导出（usb.sh usb_fz_start）。要在唤醒 volumd 之前起好
            type usb_fz_start >/dev/null 2>&1 && usb_fz_start
            framework_start
            userstore_check freeze
            t "frozen, kindle ui back"
            # 做完了：入口（veradroid.sh 开头）不用再等这个 pid。锁目录留着（memkeep 等认它），只去掉 pid：进程退出后号码可能分给
            # 别的 veradroid.sh 子 shell，入口会白等到上限
            rm -f $W/exiting/pid
            tm_log exit "$_tm_ex" "freeze app=$_tm_exp"; tm_save
            exit 0
        fi
        t "freeze failed, stopping"
    fi
    log_release; sh $VD/boot/stop.sh >/dev/null 2>&1
    tm_log exit "$_tm_ex" "stop app=$_tm_exp"; tm_save
    exit 0
}
# 调 stop.sh 之前先把自己的输出从系统盘上的 veradroid.log 挪开：stop.sh 不杀调用自己的进程，
# 这个打开的文件会让 loop 系统盘卸不掉（legacy PW3 模拟器实测；k49 同样的代码路径）。
log_release() { t "releasing the log on the system image (stop follows)"; cd / 2>/dev/null || true; exec >>/tmp/veradroid-stop.log 2>&1; }
do_stop() { t "stop requested"; stats_flush_wait; log_release; sh $VD/boot/stop.sh >/dev/null 2>&1; exit 0; }
do_restart() {
    t "restart requested"; stats_flush_wait; touch $W/restarting
    log_release; sh $VD/boot/stop.sh >/dev/null 2>&1
    # VD_RESTART=1：新一轮 veradroid.sh 开头的 stop.sh --stale 也按“重启”处理，不把 Kindle 界面放出来。上面那次 stop.sh 结束时
    # 已经删了 $W/restarting，重启又不写 stop.clean，新一轮必走 --stale；以前它没有重启标记，照常恢复 Kindle 界面、随后又暂停：
    # 重启 / 横竖互换途中 Kindle 主页露出 30–40 秒，还画面错位（走查 12-23，4 次里 4 次）。
    VD_RESTART=1 sh $VD/boot/veradroid.sh </dev/null >/dev/null 2>&1 &
    exit 0
}
# #476：安全重启 Kindle——先释放系统盘日志句柄，把 stop.sh 拷到 tmpfs 后切到 / 执行停容器与卸系统盘，sync 后再重启 Kindle；
# 模拟器 / 单元测试可通过 VD_REBOOT_CMD 注入记录桩，避免真的重启宿主机。
do_reboot_kindle() {
    t "reboot_kindle requested"
    log_release
    cp "$VD/boot/stop.sh" "$W/stop-reboot.sh" 2>/dev/null || true
    cd / 2>/dev/null || true
    if [ -f "$W/stop-reboot.sh" ]; then
        sh "$W/stop-reboot.sh" >/dev/null 2>&1
        rm -f "$W/stop-reboot.sh" 2>/dev/null || true
    else
        sh "$VD/boot/stop.sh" >/dev/null 2>&1
    fi
    sync 2>/dev/null || true
    if [ -n "${VD_REBOOT_CMD:-}" ]; then
        sh -c "$VD_REBOOT_CMD"
    else
        lipc-set-prop com.lab126.powerd reboot 1 2>/dev/null || /sbin/reboot 2>/dev/null || reboot 2>/dev/null || true
    fi
    exit 0
}

# /var 是 Kindle 的 64 MB tmpfs（/tmp 也指向 /var/tmp）。Kindle 的 fastmetrics 每 10 分钟把一批指标存成 /var/tmp/fm-out-<毫秒>
# （约 150 KB），由 tmd 上传后删掉。Android 在前台时 tmd 被我们停着（framework.sh 的 FW_BASE），批次只进不出；没注册 / 离线的
# Kindle 上 tmd 在也发不出去。一台 PW6 测试机（5.20.2）用了 5 天堆了 336 个、52 MB，/var 到了 87-93%。满了以后 Kindle 和我们往
# /tmp、/var/run、/var/log 写的东西全失败（停止日志、整包更新的下载、ssh、upstart 的状态文件），界面和返回都可能卡住。
# /var 用到 70% 以上时从最旧的批次删起，降到 60% 以下为止，最新的 20 个不动。只删这一种文件（Kindle 自己的遥测缓存，不是用户数据）。
var_used() { df -k /var 2>/dev/null | awk 'NR == 2 { sub("%", "", $5); print $5 + 0 }'; }
var_guard() {
    vu0=$(var_used); [ "${vu0:-0}" -ge 70 ] 2>/dev/null || return 0
    vl=$(ls /var/tmp 2>/dev/null | grep '^fm-out-[0-9]*$' | sort)
    vc=$(printf '%s\n' "$vl" | grep -c .); [ "$vc" -gt 20 ] || return 0
    vn=0
    for f in $(printf '%s\n' "$vl" | head -n $((vc - 20))); do
        [ -f "/var/tmp/$f" ] && [ ! -L "/var/tmp/$f" ] || continue
        rm -f "/var/tmp/$f"; vn=$((vn + 1))
        [ $((vn % 10)) = 0 ] && [ "$(var_used)" -lt 60 ] && break
    done
    t "var: /var was ${vu0}% full: removed $vn old Kindle metrics batches (/var/tmp/fm-out-*), now $(var_used)%"
}

# 内存盘（/dev/shm，占的是内存）里的日志：显示桥每刷一次写一行，开着几天能长到几 MB。超过上限就留后一半
log_cap() {   # log_cap <文件> <字节>
    [ -f "$1" ] || return 0
    sz=$(stat -Lc %s "$1" 2>/dev/null || wc -c < "$1" 2>/dev/null || echo 0)
    [ "$sz" -gt "$2" ] 2>/dev/null || return 0
    tail -c $(($2 / 2)) "$1" > "$1.tmp" 2>/dev/null && cat "$1.tmp" > "$1"; rm -f "$1.tmp"
}
# 滑动时间窗口重启配额（默认 10 分钟窗口内最多 3 次）：避免 512MB 长时间运行偶发 3 次 OOM 后永久放弃拉起显示桥/触摸前端导致假死，
# 同时在持续崩溃时限制风暴。通过 WD_RST_CNT 返回当前窗口内次数（含本次）。
wd_restart_allow() { # <record_file> [max_count] [window_s]
    _wra_f=$1; _wra_max=${2:-3}; _wra_win=${3:-600}
    _wra_now=
    [ -r "${WD_UPTIME:-/proc/uptime}" ] && read -r _wra_now _ < "${WD_UPTIME:-/proc/uptime}" 2>/dev/null
    _wra_now=${_wra_now%%.*}
    case "$_wra_now" in ''|*[!0-9]*) _wra_now=$(date +%s 2>/dev/null || echo 0) ;; esac
    _wra_cnt=0
    : > "$_wra_f.tmp" 2>/dev/null || return 1
    if [ -f "$_wra_f" ]; then
        while read -r _wra_t; do
            case "$_wra_t" in ''|*[!0-9]*) continue ;; esac
            if [ $((_wra_now - _wra_t)) -ge 0 ] && [ $((_wra_now - _wra_t)) -lt "$_wra_win" ] 2>/dev/null; then
                echo "$_wra_t" >> "$_wra_f.tmp"
                _wra_cnt=$((_wra_cnt + 1))
            fi
        done < "$_wra_f"
    fi
    if [ "$_wra_cnt" -ge "$_wra_max" ]; then
        mv -f "$_wra_f.tmp" "$_wra_f" 2>/dev/null || rm -f "$_wra_f.tmp"
        WD_RST_CNT=$_wra_cnt
        return 1
    fi
    echo "$_wra_now" >> "$_wra_f.tmp"
    mv -f "$_wra_f.tmp" "$_wra_f" 2>/dev/null || true
    WD_RST_CNT=$((_wra_cnt + 1))
    return 0
}
helpers_supervise() {
    if [ -x "$VD/bin/veradroid-epd" ] && [ -f $W/epd.pid ] && ! alive $W/epd.pid; then
        if wd_restart_allow "$W/epd.restarts.ts" 3 600; then
            echo "$WD_RST_CNT" > $W/epd.restarts
            t "display bridge (pid $(cat $W/epd.pid)) gone, restarting it ($WD_RST_CNT/3 in 10m); last log: $(tail -n 2 $W/epd.log 2>/dev/null | tr '\n' ' ')"
            cp $W/epd.log $W/epd.log.crashed 2>/dev/null
            display_start; epd_send REDRAW
        fi
    fi
    if [ -f $W/input.pid ] && ! alive $W/input.pid && [ ! -f $W/frozen ]; then
        if wd_restart_allow "$W/input.restarts.ts" 3 600; then
            echo "$WD_RST_CNT" > $W/input.restarts
            t "touch front end (pid $(cat $W/input.pid)) gone, restarting it ($WD_RST_CNT/3 in 10m); last log: $(tail -n 2 $W/input.log 2>/dev/null | tr '\n' ' ')"
            cp $W/input.log $W/input.log.crashed 2>/dev/null
            if input_touch_start; then
                # 容器里的 /dev/input/event0、event1 是开机时绑进去的；Android 的 EventHub 在旧设备挂断时把它们删了，
                # 只有目录里出现新文件（inotify）才会再打开。按新设备的设备号在容器的 /dev/input 里建两个新节点
                ci=/proc/$(cat $W/pid 2>/dev/null)/root/dev/input   # 容器自己的 /dev（挂载命名空间里的 tmpfs），宿主的 $R/dev 看不到
                # 只删上次重启时我们自己建的那几个（记在 $W/input.nodes）：event10–15 也是蓝牙键盘 / 翻页器的节点（bt.sh），
                # 以前 rm event1[0-9] 会把它们一起删掉，触摸前端一重启蓝牙翻页器就失灵。新节点从 event20 起找没人用的名字。
                for e in $(cat $W/input.nodes 2>/dev/null); do case "$e" in event2[0-9]|event3[0-9]) rm -f "$ci/$e" 2>/dev/null ;; esac; done
                : > $W/input.nodes
                j=20; for d in $KFB_TOUCH $KFB_KEYS_VIRT; do
                    dn=$(cat /sys/class/input/${d##*/}/dev 2>/dev/null)
                    while [ -e $ci/event$j ] && [ $j -lt 39 ]; do j=$((j + 1)); done
                    # 建出来就要是 666：EventHub 收到 inotify 立刻打开，晚一步 chmod 就是 Permission denied
                    [ -n "$dn" ] && mknod -m 666 $ci/event$j c ${dn%%:*} ${dn##*:} 2>/dev/null && echo event$j >> $W/input.nodes
                    j=$((j + 1))
                done
                t "touch front end restarted: $KFB_TOUCH / $KFB_KEYS_VIRT handed to android as $(tr '\n' ' ' < $W/input.nodes)"
            else t "touch front end: restart failed"; fi
        fi
    fi
    # 蓝牙翻页桥（vdbtkeys）：以前没人看守，也不在 host_oom_protect 里——内存紧时被 OOM / lmk 杀掉，bt.pid 留着、进程没了，
    # 蓝牙键盘 / 翻页器静默失灵，只能重启 Kindle。有意关掉时 bt_stop 会删 bt.pid，不会被拉起来。每次开机最多 3 次。
    if [ -f $W/bt.pid ] && ! alive $W/bt.pid && [ ! -f $W/frozen ] && [ ! -f $W/restarting ] && type bt_late_start >/dev/null 2>&1; then
        n=$(cat $W/bt.restarts 2>/dev/null || echo 0)
        if [ "$n" -lt 3 ]; then
            echo $((n + 1)) > $W/bt.restarts
            t "bluetooth key bridge (pid $(cat $W/bt.pid)) gone, restarting it ($((n + 1))/3); last log: $(tail -n 2 $W/bt.log 2>/dev/null | tr '\n' ' ')"
            ( bt_late_start ) </dev/null >>${LOG:-/dev/null} 2>&1 &
        fi
    fi
    # BT_BRIDGE=auto：为晚连上的蓝牙输入设备（含原生蓝牙、BTManager、kindle-hid-passthrough）自动拉起 vdbtkeys，
    # 供 Android 侧（含 Button Mapper 等）接收蓝牙翻页键
    if [ ! -f $W/bt.pid ] && [ ! -f $W/bt.auto ] && [ ! -f $W/frozen ] && [ ! -f $W/restarting ] && [ ! -f $W/saver_frozen ] && [ ! -f $W/idlefz ] \
       && type bt_late_start >/dev/null 2>&1 \
       && type bt_input_present >/dev/null 2>&1 && bt_input_present \
       && type bt_mode >/dev/null 2>&1 && [ "$(bt_mode)" = auto ]; then   # 只读 sysfs，不起进程
        t "bt: late bluetooth input device detected, starting key bridge"
        ( bt_late_start ) </dev/null >>${LOG:-/dev/null} 2>&1 &
    fi
    # KINDLE_UI=stop 期间 vdkaf 顶替 com.lab126.kaf：异常退出后电源键会永久失灵，立即拉起
    if fis "$FWD/mode" stop && [ -f $W/vdkaf.pid ] && ! alive $W/vdkaf.pid && [ ! -f $W/frozen ] && [ ! -f $W/restarting ] && [ ! -f $W/saver_frozen ] && [ ! -f $W/idlefz ] && type vdkaf_start >/dev/null 2>&1; then
        n=$(cat $W/vdkaf.restarts 2>/dev/null || echo 0)
        if [ "$n" -lt 5 ]; then
            echo $((n + 1)) > $W/vdkaf.restarts
            t "fw: vdkaf (pid $(cat $W/vdkaf.pid)) gone, restarting it ($((n + 1))/5)"
            vdkaf_start
            host_oom_protect
        fi
    fi
    # vdmemd 异常退出（如被 OOM 杀掉）：兜底向所有残留 T 态容器进程发 SIGCONT 防止永久卡死，并拉起 vdmemd
    if [ "${VDMEMD:-1}" != 0 ] && [ -x "$VD/bin/vdmemd" ] && [ -f $W/vdmemd.pid ] && ! alive $W/vdmemd.pid && [ ! -f $W/frozen ] && [ ! -f $W/restarting ]; then
        if [ ! -f $W/saver_frozen ] && [ ! -f $W/idlefz ]; then
            for _vp in $(ns_pids 2>/dev/null); do
                case "$(sed 's/.*) //' /proc/$_vp/stat 2>/dev/null)" in T*) kill -CONT "$_vp" 2>/dev/null ;; esac
            done
        fi
        n=$(cat $W/vdmemd.restarts 2>/dev/null || echo 0)
        if [ "$n" -lt 5 ]; then
            echo $((n + 1)) > $W/vdmemd.restarts
            t "vdmemd (pid $(cat $W/vdmemd.pid)) gone, thawed stopped apps and restarting ($((n + 1))/5)"
            ( cd / && exec env VDMEMD_FREEZE="${VDMEMD_FREEZE:-1}" VDMEMD_PARASITE="${VDMEMD_PARASITE:-1}" VDMEMD_EXCLUDE="${VDMEMD_EXCLUDE:-}" IDLE_FREEZE_EXCLUDE="${IDLE_FREEZE_EXCLUDE:-}" "$VD/bin/vdmemd" -w "$W" -x "$X" ${VDMEMD_MS:+-i "$VDMEMD_MS"} ) </dev/null >>$W/vdmemd.log 2>&1 &
            echo $! > "$W/vdmemd.pid"
            host_oom_protect
        fi
    fi
}

# 看门狗自己的看守（社区报告：watchdog.pid 只写不读）。看门狗没了（OOM、崩溃、被误杀），命令监听、显示桥 / 触摸前端的重启、
# Android 退出后的收尾就都没人管了，只能重启 Kindle。start_helpers 起这个循环：每 30 秒看一眼，Android 还活着、没冻结、
# 没有 stop.sh 在跑时把看门狗拉起来（每次运行最多 5 次）。冻结（do_exit 有意停掉看门狗）、Android 没了、正在停止 / 重启时自己退出；
# stop.sh 和 do_exit 按 guard.pid 停它，解冻时 start_helpers 重起。
wd_guard() {
    wg_n=0
    while :; do
        if [ -z "$WD_GUARD_S" ] && [ -f $W/saver_frozen ]; then sleep 120; else sleep ${WD_GUARD_S:-30}; fi
        kill -0 "$P" 2>/dev/null || break
        [ -f $W/frozen ] || [ -f $W/restarting ] && break
        rd wg_s /tmp/veradroid-stop.pid; [ -n "$wg_s" ] && kill -0 "$wg_s" 2>/dev/null && break
        alive $W/watchdog.pid && continue
        [ $wg_n -ge 5 ] && { t "guard: watchdog gone again after $wg_n restarts, giving up"; break; }
        wg_n=$((wg_n + 1))
        t "guard: watchdog (pid $(cat $W/watchdog.pid 2>/dev/null)) is gone, restarting it ($wg_n/5)"
        watchdog &
        echo $! > $W/watchdog.pid
    done
}
# 翻页延迟统计（真机上“翻页卡”的证据，反馈 #651 #614 #624 等）。显示桥在 epd.log 里给每个大面积的帧（至少三分之一屏、10 秒内
# 有过输入）记了 “in=毫秒”= 从最后一次触摸 / 按键到这一帧发出去的时间，但 epd.log 只留最后一段，诊断里样本很少（12-26 统计
# 30 份真机诊断，只有 3 份够 15 个样本：KPW4 中位 446 ms、一成超过 2.2 秒）。这里每 TURNLAT_S（60）秒、有新的帧时起一个 awk：
#  - $W/turnlat.st（一行 16 个数）：看到哪一帧了、总数、各档的个数（<300 / <600 / <1000 / <2000 / <4000 / 更慢）、停了 60 秒以上再操作的
#    个数和其中超过 1 秒的个数、上一轮的换入页数 / 主缺页数（算增量用）
#  - $W/epd.big：这一轮看到新的大面积帧（不管有没有输入）就碰一下。充电闲置进屏保（sleep.sh sleep_charge_idle_tick）用它的修改时间
#    当“屏幕在换内容”，不再看 epd.log 本身：角落时钟每分钟重画一小块也会刷新 epd.log，停在一页上充电永远进不了屏保
#  - $W/turnlat.slow：超过 TURNLAT_SLOW_MS（1500）的最近 60 次：几点、多少毫秒、之前停了几秒、当时可用内存、这一分钟里换入了
#    多少页 / 多了多少次主缺页、最前面是哪个应用。用来判断“慢的那几下是不是在把换出去的页读回来”
# 都在内存盘上，只进诊断包，不上传别处；没有新的帧时不起进程。TURNLAT=0 关掉。
turnlat_tick() {
    [ "${TURNLAT:-1}" = 1 ] || return 0
    _tl_log=${TL_EPDLOG:-$W/epd.log}
    [ -r "$_tl_log" ] || return 0
    _tl_up=; { read -r _tl_up _ < "${TL_UPTIME:-/proc/uptime}"; } 2>/dev/null; _tl_up=${_tl_up%%.*}
    case "$_tl_up" in ''|*[!0-9]*) return 0 ;; esac
    [ $((_tl_up - ${TL_T:-0})) -ge "${TURNLAT_S:-60}" ] 2>/dev/null || return 0
    TL_T=$_tl_up
    if [ -f "$W/turnlat.st" ]; then
        [ "$_tl_log" -nt "$W/turnlat.st" ] || return 0      # 上次统计以后没有新的帧
    else
        true 2>/dev/null > "$W/turnlat.st" || return 0
    fi
    [ -f "$W/turnlat.slow" ] || true 2>/dev/null > "$W/turnlat.slow" || return 0
    _tl_fg=; [ -r "$X/fg" ] && { read -r _tl_fg < "$X/fg"; } 2>/dev/null
    awk -v st="$W/turnlat.st" -v slowf="$W/turnlat.slow" -v fg="${_tl_fg:--}" -v now="$(date +%m-%d_%H:%M 2>/dev/null)" \
        -v lim="${TURNLAT_SLOW_MS:-1500}" -v bigf="$W/epd.big" -v vmf="${TL_VMSTAT:-/proc/vmstat}" -v mif="${TL_MEMINFO:-/proc/meminfo}" '
        FILENAME == st { if (NF >= 12) { last = $1 + 0; n = $2 + 0; b1 = $3 + 0; b2 = $4 + 0; b3 = $5 + 0; b4 = $6 + 0; b5 = $7 + 0; b6 = $8 + 0
                                         idn = $9 + 0; ids = $10 + 0; psi = $11 + 0; pmf = $12 + 0; had = 1
                                         maxa = $13 + 0; big = $14 + 0; lastin = (NF >= 15) ? $15 + 0 : last; ltt = (NF >= 16) ? $16 + 0 : 0; fsl = (NF >= 17) ? $17 + 0 : 0 } next }
        FILENAME == slowf { ns++; sl[ns] = $0; next }
        FILENAME == vmf { if ($1 == "pswpin") csi = $2 + 0; else if ($1 == "pgmajfault") cmf = $2 + 0; next }
        FILENAME == mif { if ($1 == "MemAvailable:") av = int($2 / 1024); else if ($1 == "MemFree:") fr = int($2 / 1024); else if ($1 == "Cached:") ca = int($2 / 1024); next }
        # 显示桥自己补发的帧不是应用对触摸的反应：碰撞补发 / 关窗补刷 / 暗块闪刷说明行的下一帧，清理、画质补刷（mode=5/6/7）
        $2 == "epd:" && ($3 == "collision" || $3 == "close" || $3 == "dark") && ($4 == "fix:" || $4 == "flash:") { selfn = 1; next }
        $2 == "epd:" && $3 ~ /^[0-9]+x[0-9]+\+/ {
            ts = $1; gsub(/[^0-9]/, "", ts); ts += 0
            self = selfn || $4 == "mode=5" || $4 == "mode=6" || $4 == "mode=7"; selfn = 0
            # 最近 24 个“不带 in= 的帧”的时刻（上一轮算过的也留着，见下面 fv）。带 in= 的大面积帧本身就是某次操作的那一帧，不放进来
            if (!self && $NF !~ /^in=[0-9]/) { fk++; ft[fk % 24] = ts }
            if (ts <= last) next
            newest = ts
            # 大面积的帧（至少是见过的最大一帧的三分之一）：不管有没有输入都算“屏幕在换内容”，角落时钟、电量这种小更新不算
            split($3, g, /[x+]/); ar = g[1] * g[2]
            if (ar > maxa) maxa = ar
            if (ar * 3 >= maxa) { big++; nbig++ }
            if (self || $NF !~ /^in=[0-9]/) next
            v = $NF; sub(/^in=/, "", v); v += 0
            # 同一次触摸后面的补刷也带 in=（走查：kv 上点 6 下记成 11 次）。按触摸时刻（时间戳减 in=）去重：和上一条记过的
            # 相差不到 30 毫秒就是同一次触摸，只记第一帧（最先出来的那一帧才是用户等的时间）
            tt = ts - v
            if (ltt > 0 && tt - ltt < 30 && ltt - tt < 30) next
            ltt = tt
            # fv：这次触摸以后最先出来的一帧（多小都算，比如按钮按下的小块、加载框）离触摸多久 = 屏幕什么时候开始有反应。
            # 12-26 两台真机的诊断：5 秒左右的“慢操作”全是点了以后 0.2 秒先出加载框、内容 5 秒后才到（应用在联网），
            # 只看大面积帧会把它们算成系统卡。fv 也超过 1 秒才是点了以后屏幕完全没动
            fv = v
            for (j = 0; j < 24; j++) if (ft[j] != "" && ft[j] + 15 >= tt && ft[j] < ts && ft[j] - tt < fv) fv = ft[j] - tt
            if (fv < 0) fv = 0
            if (fv >= 1000) fsl++
            gap = (prev > 0) ? int((ts - prev) / 1000) : (lastin > 0 ? int((ts - lastin) / 1000) : -1)
            prev = ts; lastin = ts
            n++
            if (v < 300) b1++; else if (v < 600) b2++; else if (v < 1000) b3++; else if (v < 2000) b4++; else if (v < 4000) b5++; else b6++
            if (gap >= 60) { idn++; if (v >= 1000) ids++ }
            if (v >= lim) { nw++; nwv[nw] = v; nwg[nw] = gap; nwf[nw] = fv }
        }
        END {
            if (av == "") av = fr + ca
            dsi = had ? csi - psi : 0; dmf = had ? cmf - pmf : 0
            if (dsi < 0) dsi = 0; if (dmf < 0) dmf = 0
            for (i = 1; i <= nw; i++) { ns++; sl[ns] = now " in=" nwv[i] " first=" nwf[i] " gap=" nwg[i] "s avail=" av "M swpin+=" dsi " majf+=" dmf " fg=" fg }
            if (nw > 0) { s0 = ns > 60 ? ns - 59 : 1; printf "" > slowf; for (i = s0; i <= ns; i++) print sl[i] >> slowf; close(slowf) }
            if (newest > 0) last = newest
            if (nbig > 0 && bigf != "") { printf "" > bigf; close(bigf) }     # 有新的大面积帧：碰一下记号（充电闲置判断看它的修改时间）
            # %.0f：busybox awk 的 %d 写不下超过 2147483647 的数。时间戳是开机以来的毫秒数，开机 24.8 天后 last 就停在 2147483647，
            # 之后每一轮都把整份 epd.log 重新加一遍（走查 0.4.125 候选两台模拟器都复现）
            printf "%.0f %.0f %.0f %.0f %.0f %.0f %.0f %.0f %.0f %.0f %.0f %.0f %.0f %.0f %.0f %.0f %.0f\n", last, n, b1, b2, b3, b4, b5, b6, idn, ids, csi, cmf, maxa, big, lastin, ltt, fsl > st
        }' "$W/turnlat.st" "$W/turnlat.slow" "${TL_VMSTAT:-/proc/vmstat}" "${TL_MEMINFO:-/proc/meminfo}" "$_tl_log" 2>/dev/null || true
    return 0
}
# 诊断包用：把上面两份整理成能直接读的几行
turnlat_report() {
    [ -s "$W/turnlat.st" ] || return 0
    read -r _tr_l _tr_n _tr_1 _tr_2 _tr_3 _tr_4 _tr_5 _tr_6 _tr_in _tr_is _tr_a _tr_b _tr_c _tr_d _tr_e _tr_f _tr_fs _ < "$W/turnlat.st" 2>/dev/null
    echo "# 触摸 / 按键到大面积刷新发出的时间（毫秒），这次启动以来共 ${_tr_n:-0} 次"
    echo "<300: ${_tr_1:-0}   300-600: ${_tr_2:-0}   600-1000: ${_tr_3:-0}   1000-2000: ${_tr_4:-0}   2000-4000: ${_tr_5:-0}   >=4000: ${_tr_6:-0}"
    echo "停了 60 秒以上再操作: ${_tr_in:-0} 次，其中超过 1 秒的 ${_tr_is:-0} 次"
    echo "点了以后 1 秒内屏幕完全没反应: ${_tr_fs:-0} 次（其余的慢操作是屏幕先有反应、内容后到，多半是应用在加载）"
    if [ -s "$W/turnlat.slow" ]; then
        echo "# 最近的慢操作（时间 内容出来的延迟 屏幕最先有反应的延迟 之前停了多久 可用内存 这一分钟换入页数 主缺页数 前台应用）"
        cat "$W/turnlat.slow"
    fi
}
# 电量同步（fix/battery-sync）：nocap_mount 去掉 healthd 的 CAP_WAKE_ALARM 以后它建不起周期定时器（timerfd CLOCK_BOOTTIME_ALARM，
# 没有 CAP_WAKE_ALARM 就 EPERM），Android 的电量只在驱动偶尔发的电池 uevent 时更新：应用里的状态栏、桌面停在充满时的 100 %
# （PW6 1.03 用户“电量显示不同步”；测试机上 healthd 没有 timerfd，dmesg 里的 healthd 电量行只跟着驱动的 uevent 走）。
# 没冻结时每 BAT_POKE_S 秒（默认 60，和 healthd 原来插着电时的周期一样）、刚解冻马上，给电池写一条 change uevent，healthd 照常重读
# 并广播；不用定时器、不挂唤醒源，冻结时不发（休眠不受影响）。
bat_poke_tick() {
    bp_now=; { read -r bp_now _ < ${BAT_UPTIME:-/proc/uptime}; } 2>/dev/null; bp_now=${bp_now%%.*}; case "$bp_now" in ''|*[!0-9]*) return 0 ;; esac   # 内建读，不起 cut
    _bp_int=${BAT_POKE_S:-180}
    [ "${BAT_POKE_LAST_CHG:-0}" = 1 ] && _bp_int=${BAT_POKE_CHG_S:-60}
    [ $((bp_now - ${BAT_POKE_T:-0})) -ge "$_bp_int" ] || return 0
    BAT_POKE_T=$bp_now
    # 同步 Kindle 原生 powerd battLevel 到 $X/ctl/batt，对齐 Kindle 桌面电量（KS3/KSC 走 sysfs 避开 powerd LIPC SIGSEGV）
    rd _rdc "$SYS/model"; case "$_rdc" in
        ks3|ksc) ;;
        *)
            bp_l=$(lipc-get-prop com.lab126.powerd battLevel 2>/dev/null)
            bp_cg=$(lipc-get-prop com.lab126.powerd isCharging 2>/dev/null)
            BAT_POKE_LAST_CHG="${bp_cg:-0}"
            type status_batt_write >/dev/null 2>&1 && status_batt_write "$bp_l" "$bp_cg"
            type batmirror_update >/dev/null 2>&1 && batmirror_update "$bp_l" "$bp_cg"
            ;;
    esac
    # 只有 KS3 / KSC 跳过：PW6 / PW7 也有 fp9967-bl0，以前按背光节点判断，把它们的电池 uevent 也停了，Android 里电量不动（2026-12-07 审计）
    rd _rdc "$SYS/model"; case "$_rdc" in ks3|ksc) return 0 ;; esac
    if type bat_uevent_poke >/dev/null 2>&1; then
        bat_uevent_poke
        return 0
    fi
    bp_st=; bp_poked=
    for bp_d in ${BAT_PS_DIR:-/sys/class/power_supply}/*; do
        fis "$bp_d/type" Battery && [ -r $bp_d/status ] && { bp_st=1; break; }
    done
    for bp_d in ${BAT_PS_DIR:-/sys/class/power_supply}/*; do
        fis "$bp_d/type" Battery && [ -w $bp_d/uevent ] || continue
        # Oasis 2/3 & KPW4 max77796-battery/uevent 有 31 行属性（加内核头尾 35 对），原生 powerd parse_uevent 固定 32 槽无边界检查，写 change 会堆越界 SIGABRT
        [ "$(wc -l < $bp_d/uevent 2>/dev/null || echo 0)" -ge 28 ] && continue
        bp_c=$(cat $bp_d/capacity 2>/dev/null)
        case "$bp_c" in ''|*[!0-9]*) bp_c= ;; esac
        [ -n "$bp_c" ] && [ "$bp_c" -gt 100 ] 2>/dev/null && continue
        [ -n "$bp_st" ] && [ ! -r $bp_d/status ] && continue
        echo change > $bp_d/uevent 2>/dev/null && bp_poked=1
    done
    if [ -z "$bp_poked" ]; then
        for bp_d in ${BAT_PS_DIR:-/sys/class/power_supply}/*; do
            rd _rdc "$bp_d/type"; case "$_rdc" in Mains|USB|USB_DCP|USB_CDP|USB_ACA|Wireless) ;; *) continue ;; esac
            [ -w "$bp_d/uevent" ] || continue
            [ "$(wc -l < "$bp_d/uevent" 2>/dev/null | tr -d " ")" -lt 24 ] 2>/dev/null || continue
            echo change > "$bp_d/uevent" 2>/dev/null && break
        done
    fi
    return 0
}
# 宿主自己的进程不让内核的 lowmemorykiller 挑中。它们是从 veradroid.sh 继承的 oom_score_adj 0，和 Android 前台应用同一档：
# 512 MB 机型换页卡死时（2026-11-21 PW5 诊断：交换区满、zram 分配失败、49 次 page allocation failure）内核按“同一档里最大的”
# 挑，命令监听 / 触摸前端 / 显示桥 / 看门狗被杀，就只剩强制重启。都很小（合计几 MB），给 -800（和 Android 常驻进程一档）。
# 启动 / 解冻时（start_helpers）和看门狗每一轮各做一次：它们会被看门狗重启、换 pid。HOST_OOM_ADJ= 空 关掉。
host_oom_protect() {
    [ -n "${HOST_OOM_ADJ--800}" ] || return 0
    for ho_n in cmd watchdog guard sleep input epd slirp vdkaf shutw bt usb vdmemd; do
        [ -r $W/$ho_n.pid ] || continue
        ho_p=; read -r ho_p < $W/$ho_n.pid 2>/dev/null || true
        case "$ho_p" in ''|*[!0-9]*) continue ;; esac
        [ -r /proc/$ho_p/oom_score_adj ] || continue
        ho_cur=; read -r ho_cur < /proc/$ho_p/oom_score_adj 2>/dev/null || true
        [ "$ho_cur" = "${HOST_OOM_ADJ--800}" ] || echo "${HOST_OOM_ADJ--800}" > /proc/$ho_p/oom_score_adj 2>/dev/null
    done
    return 0
}
# system_server 重启以后 ActivityManager 到 systemReady 才把它挑的原厂大屏档写给 lmkd（PW4 实测重启后 +72 s，另一台 4 分钟内），
# 上面 +20 s 那一次早于它、会被盖掉（GitHub #28/#42）。在重启后 +90 / +180 / +260 s 再补三次；Android 换了 / 又重启了就不补，
# 冻着（屏保）时跳过（AM 也冻着，解冻后下面的定时补发会补）。只是后台 sleep，不设闹钟、不拿唤醒锁，不会把 Kindle 从休眠里叫醒。
lmk_restart_steps() { # 重启后的 system_server pid
    read -r lrs_0 _ < /proc/uptime; lrs_0=${lrs_0%%.*}; lrs_0=$((lrs_0 - 20))   # 发现重启后先 sleep 20 了
    for lrs_t in 90 180 260; do
        read -r lrs_n _ < /proc/uptime; lrs_n=${lrs_n%%.*}
        [ $((lrs_0 + lrs_t - lrs_n)) -le 0 ] || sleep $((lrs_0 + lrs_t - lrs_n))
        [ "$(cat $W/ss.pid 2>/dev/null)" = "$1" ] && kill -0 "$P" 2>/dev/null || return 0
        [ -f $W/frozen ] || [ -f $W/saver_frozen ] || lmk_tune
    done
}
# cmd_listen 在独立进程中写盘 $SYS/settings.conf，watchdog 按 mtime 检测变化并仅在变更时重载，
# 避免 wifi_ps_tick / net_watch_tick 等继续沿用开机时的旧环境变量。
wd_settings_sync() {
    [ -n "$SYS" ] || return 0
    _wm=
    if [ -f "$SYS/settings.conf" ]; then
        _wm=$(stat -c %Y "$SYS/settings.conf" 2>/dev/null || stat -f %m "$SYS/settings.conf" 2>/dev/null)
    fi
    if [ "$_wm" != "$wd_conf_mt" ]; then
        wd_conf_mt=$_wm
        type settings_load >/dev/null 2>&1 && settings_load
    fi
}
# 打开 / 切换应用用了多久（S9，不靠 logd）：命令监听在 "fg 包名" 时往 $W/tm.pend 记了起点（common.sh tm_fg_mark），这里（看门狗
# 现有的一轮里，最近一次打开满 8 秒后）跑一次 dumpsys activity activities：ActivityManager 给每个 ActivityRecord 记着
# lastVisibleTime（窗口第一次画好、不算启动窗口的时刻，显示成“离现在多久”）。dumpsys 前后各读一次容器里的 /proc/uptime，
# 取中点当“现在”，误差 = 一半时长，写在行尾（±）。墨水屏真正刷出来还要加上显示桥的时间（epd.log）。
# 一次打开只跑一次 dumpsys（约 10 KB 输出），没有待算的就什么都不做。60 秒还没画出来的 open 记成 open-slow；其余放弃。
tm_app_check() {
    [ -s $W/tm.pend ] && [ -f $W/booted ] || return 0
    tm_now; [ -n "$TM_NOW" ] || return 0
    _tal=$(tail -n 1 $W/tm.pend 2>/dev/null); _tal=${_tal%% *}
    case "$_tal" in ''|*[!0-9]*) rm -f $W/tm.pend; return 0 ;; esac
    [ $((TM_NOW - _tal)) -ge 8000 ] || return 0   # 应用多半还在加载：这一轮不去抢 CPU
    sort -n $W/tm.pend 2>/dev/null | tail -n 8 > $W/tm.work; rm -f $W/tm.pend
    adb_sh_t 10 'cat /proc/uptime; dumpsys activity activities; cat /proc/uptime' 2>/dev/null | awk '
        function dur(s,   t, n, u, v) {
            t = 0; sub(/^[-+]/, "", s)
            while (match(s, /^[0-9]+[a-z]+/)) {
                n = substr(s, 1, RLENGTH); s = substr(s, RLENGTH + 1)
                match(n, /[a-z]+$/); u = substr(n, RSTART); v = substr(n, 1, RSTART - 1) + 0
                t += v * (u == "d" ? 86400000 : u == "h" ? 3600000 : u == "m" ? 60000 : u == "s" ? 1000 : 1)
            }
            return t
        }
        # /proc/uptime 那两行。3.0.35 内核的这一行有 4 个数（“436.71 6.60 0 0”）：以前只认正好 2 个数，老机型上永远读不到时间、
        # 永远算不出来（走查 12-25，kv-5136）。后面再跟几个数也认。
        /^[0-9]+\.[0-9]+ [0-9]+\.[0-9]+( [0-9.]+)*$/ { if (u0 == "") u0 = $1; else u1 = $1; next }
        /Hist #[0-9]+: ActivityRecord\{/ { pkg = ""; for (i = 1; i <= NF; i++) if (index($i, "/")) { pkg = $i; sub(/\/.*/, "", pkg); break }; next }
        /lastVisibleTime=/ && pkg != "" {
            v = $0; sub(/.*lastVisibleTime=/, "", v); sub(/[ \t].*/, "", v)
            if (v == "0" || v == "") next
            a = dur(v); nv = ($0 ~ /nowVisible=true/) ? 1 : 0
            if (!(pkg in ago) || a < ago[pkg]) { ago[pkg] = a; vis[pkg] = nv }
        }
        END {
            if (u0 == "" || u1 == "") exit
            printf "@ %d %d\n", (u0 + u1) * 500, (u1 - u0) * 500 + 0.5
            for (p in ago) print p, ago[p], vis[p]
        }' > $W/tm.vis 2>/dev/null
    if ! grep -q '^@ ' $W/tm.vis 2>/dev/null; then   # dumpsys 没出来（系统忙）：下一轮再算
        # 最多再试 TM_RETRY（2）次就放弃这几条：以前没有上限，dumpsys 在时限内出不来的机器上每一轮（20–45 秒）都重跑一次、一直跑下去。
        # 走查 12-25：kv-5136 模拟器停在微信读书不动，10 分钟跑了 29 次 dumpsys；老机型真机的诊断（#624）里 timing.log 一条 open 都没有，
        # 说明那里每次都算不出来。每次是一个最长 10 秒的 dumpsys activity，单核机型上既占 CPU 又耗电。这只是统计打开耗时用的。
        TM_FAILS=$(( ${TM_FAILS:-0} + 1 ))
        if [ "$TM_FAILS" -gt "${TM_RETRY:-2}" ] 2>/dev/null; then
            t "tm: dumpsys did not answer $TM_FAILS times in a row, dropping the pending open timings (no more retries for them)"
            rm -f $W/tm.work $W/tm.vis; TM_FAILS=0; return 0      # 这期间新记进 tm.pend 的留着，下次从头数
        fi
        cat $W/tm.work $W/tm.pend 2>/dev/null > $W/tm.pend.t; mv -f $W/tm.pend.t $W/tm.pend; rm -f $W/tm.work $W/tm.vis; return 0
    fi
    TM_FAILS=0
    tm_now
    awk -v now="$TM_NOW" '
        NR == FNR { if ($1 == "@") { mid = $2; err = $3 } else { ago[$1] = $2; nv[$1] = $3 }; next }
        { n++; T[n] = $1; P[n] = $2; K[n] = $3 }
        END {
            for (i = 1; i <= n; i++) {
                nx = 0; for (j = i + 1; j <= n; j++) if (P[j] == P[i]) { nx = T[j]; break }
                if (P[i] in ago) {
                    v = mid - ago[P[i]]
                    if (v >= T[i] - err && (nx == 0 || v < nx)) { d = v - T[i]; if (d < 0) d = 0; if (d <= 120000) print "LOG", K[i], P[i], d, err, T[i]; continue }
                    if (nx) continue                           # 后面又打开过一次：这一次已经看不出来
                    if (nv[P[i]] == 1 && v < T[i]) continue    # 起点之前就已经画好在前台（任务栈通知晚到的 fg）：不算
                } else if (nx) continue
                if (now - T[i] > 60000) { if (K[i] == "open" && now - T[i] <= 300000) print "LOG", "open-slow", P[i], now - T[i], 0, T[i]; continue }
                print "KEEP", T[i], P[i], K[i]
            }
        }' $W/tm.vis $W/tm.work 2>/dev/null | while read -r _tk _ta _tb _tc _td _te; do
        if [ "$_tk" = KEEP ]; then echo "$_ta $_tb $_tc" >> $W/tm.pend; continue; fi
        # 冷 / 热：这个包的主进程是不是起点之后才起来的（/proc/PID/stat 第 22 项，开机以来的 1/100 秒）
        _tcw='?'; _tp=$(pidof "$_tb" 2>/dev/null); _tp=${_tp%% *}
        if [ -n "$_tp" ] && read -r _tst 2>/dev/null < /proc/$_tp/stat; then
            set -- ${_tst#*) }; shift 19
            case "$1" in ''|*[!0-9]*) ;; *) if [ $(($1 * 10)) -ge $((_te - 1000)) ]; then _tcw=cold; else _tcw=warm; fi ;; esac
        fi
        # 进程已经不在了：是闪退或被关掉，不是慢（12-29 PW6 诊断：示典古籍一开就崩，十几次都记成“慢 68 秒”）
        if [ "$_ta" = open-slow ] && [ "$_tcw" = '?' ]; then tm_put open-gone "$_tc" "$_tb (窗口没画出来，应用已经退出：闪退或被关掉)"
        elif [ "$_ta" = open-slow ]; then tm_put open-slow "$_tc" "$_tb $_tcw (60 s 内没看到窗口画好)"
        else tm_put "$_ta" "$_tc" "$_tb $_tcw ±${_td}ms"; fi
    done
    rm -f $W/tm.work $W/tm.vis
    return 0
}
wd_sleep_for() {
    if [ -f $W/saver_frozen ]; then echo 120; return 0; fi
    if [ -f $W/frozen ]; then echo 60; return 0; fi
    if [ -f $W/booted ] && [ ! -f $W/fwd.id ] && [ ! -f $W/adbfwd.id ] &&
       [ ! -f $X/home/settings.new ] && [ ! -f $X/ctl/settings.new ] && alive $W/cmd.pid; then   # 命令监听没了时桌面走备用文件（下面的 for hr_f），不退避
        _ws_busy=0
        if [ -f $W/dl.active ]; then
            _ws_dl=$(stat -c %Y "$W/dl.active" 2>/dev/null || stat -f %m "$W/dl.active" 2>/dev/null || echo 0)
            [ $(( $(date +%s) - _ws_dl )) -lt 35 ] && _ws_busy=1
        fi
        [ "$_ws_busy" = 0 ] && [ "$(sed -n 's/^state=//p' $X/ctl/compile.status 2>/dev/null)" = running ] && _ws_busy=1
        if [ "$_ws_busy" = 0 ] && [ -e $X/lasttouch ]; then
            _ws_lt=$(stat -c %Y "$X/lasttouch" 2>/dev/null || stat -f %m "$X/lasttouch" 2>/dev/null || echo 0)
            [ $(( $(date +%s) - _ws_lt )) -ge 60 ] && { echo ${WD_IDLE_S:-45}; return 0; }
        fi
    fi
    echo 20
}
watchdog() {
    # PERF: poll every 120s while saver_frozen (60s while frozen) to cut host wakeups. FIFO cmd.sh still handles UI.
    # MEM: re-apply kernel LMK each tick on low-RAM (<700MB) devices (lab126 can reset minfree); cache MemTotal once.
    wd_mt=
    if [ -r "${LMK_MEMINFO:-/proc/meminfo}" ]; then
        while read -r wd_k wd_v _; do
            [ "$wd_k" = "MemTotal:" ] && { wd_mt=$wd_v; break; }
        done < "${LMK_MEMINFO:-/proc/meminfo}"
    fi
    # 定时补发 lmkd 门槛（下面）只在：小内存、没有内核 LMK（只有 lmkd）、门槛不是原厂（LMK_MINFREE）
    wd_lmkd=; [ ! -f "${LMK_SYS:-/sys/module/lowmemorykiller/parameters}/minfree" ] && lowmem_ram 2>/dev/null && type lmk_send >/dev/null 2>&1 && lmk_targets >/dev/null 2>&1 && wd_lmkd=1
    read -r wd_lmk_t _ < /proc/uptime; wd_lmk_t=${wd_lmk_t%%.*}
    wd_conf_mt=
    [ -n "$SYS" ] && [ -f "$SYS/settings.conf" ] && wd_conf_mt=$(stat -c %Y "$SYS/settings.conf" 2>/dev/null || stat -f %m "$SYS/settings.conf" 2>/dev/null)
    wd_tick=0
    wd_low_t=0
    while :; do
        sleep_for=$(wd_sleep_for)
        sleep $sleep_for
        type launch_quiet >/dev/null 2>&1 && launch_quiet   # 正赶上打开应用的头 3 秒：这一轮往后推（memkeep.sh）
        type wake_quiet >/dev/null 2>&1 && wake_quiet       # 正赶上锁屏唤醒黄金窗口：这一轮往后推，不与前台抢内存/IO（memkeep.sh）
        type touch_quiet >/dev/null 2>&1 && touch_quiet     # 用户刚点过屏幕（正在翻页）：等 2 秒再做这一轮（memkeep.sh）
        kill -0 $P 2>/dev/null || { t "system exited"; log_release; sh $VD/boot/stop.sh >/dev/null 2>&1; break; }
        wd_tick=$((wd_tick + 1))
        # 安装器结束时没把防休眠改回去（它带着锁启动了我们，开机那一次 keepawake_heal 因为锁还在就跳过了）：装完以后在这里补
        # （群 #433 / 诊断 #987：老机型 0.9.87 更新后电源键进不了屏保）。平时只是一次文件判断
        [ -f /mnt/base-us/veradroid/state/keepawake.orig ] && type keepawake_heal >/dev/null 2>&1 && keepawake_heal 2>/dev/null
        # 插着线时每 3 轮看一次 powerd 是不是还卡在 USB 传输（#394：电源键不理）；平时 usb_online 只读几个 sysfs 文件
        type autoturn_tick >/dev/null 2>&1 && autoturn_tick      # 自动翻页的防屏保：到点没续期 / 冻结 / 屏保了就改回去（每轮都看，冻结时也看）
        [ $((wd_tick % 3)) -eq 2 ] && [ ! -f $W/frozen ] && [ ! -f $W/saver_frozen ] && type usb_drive_heal >/dev/null 2>&1 && usb_online && usb_drive_heal watchdog
        wd_low=0
        wd_up_s=
        [ -r "${WD_UPTIME:-/proc/uptime}" ] && read -r wd_up_s _ < "${WD_UPTIME:-/proc/uptime}" 2>/dev/null
        wd_up_s=${wd_up_s%%.*}
        case "$wd_up_s" in
            ''|*[!0-9]*) [ $((wd_tick % 3)) -eq 1 ] && wd_low=1 ;;
            *) if [ "$wd_up_s" -lt "$wd_low_t" ] || [ $((wd_up_s - wd_low_t)) -ge 60 ]; then wd_low=1; wd_low_t=$wd_up_s; fi ;;
        esac
        wd_settings_sync
        [ -n "$wd_mt" ] && [ "$wd_mt" -lt 700000 ] 2>/dev/null && { lmk_kernel_tune 2>/dev/null || true; }
        # 低频维护（每 >=60 秒；冻结时每轮已经 ≥60 秒）：减少前台阅读时的后台 fork
        if [ "$wd_low" = 1 ] || [ $sleep_for -ge 60 ]; then
            host_oom_protect
            log_cap $W/epd.log 262144; log_cap $W/input.log 131072; log_cap $W/input.err 65536
            var_guard; pm_pending_guard
        fi
        if [ ! -f $W/frozen ] && [ ! -f $W/restarting ]; then
            if [ -f $W/sleep.pid ] && ! alive $W/sleep.pid && type sleep_watch >/dev/null 2>&1; then
                t "sleep watch (pid $(cat $W/sleep.pid 2>/dev/null)) gone, restarting it"
                sleep_watch &
                echo $! > $W/sleep.pid
                host_oom_protect
            fi
            if [ ! -f $W/splash.on ] && { [ -f $W/saver_frozen ] || [ -f $W/saver_nofreeze ] || [ -f $X/ctl/sleep ]; } && type sleep_state >/dev/null 2>&1 && [ "$(sleep_state)" = active ]; then
                sleep_reconcile
            fi
        fi
        _wd_wk=0; type wake_in_grace >/dev/null 2>&1 && wake_in_grace && _wd_wk=1
        # 空闲冻结（idle.sh，IDLE_FREEZE）：冻 / 定时唤醒 / 放回 watchdog 线程。屏保冻结、返回 Kindle、唤醒黄金窗口时不管
        [ -f $W/saver_frozen ] || [ -f $W/frozen ] || [ "$_wd_wk" = 1 ] || { type idle_tick >/dev/null 2>&1 && idle_tick; }
        [ -f $W/saver_frozen ] || [ -f $W/frozen ] || [ "$_wd_wk" = 1 ] || { type sleep_charge_idle_tick >/dev/null 2>&1 && sleep_charge_idle_tick; }
        if [ ! -f $W/saver_frozen ] && [ ! -f $W/frozen ] && [ ! -f $W/idlefz ]; then
            # 命令监听没了（FIFO 建不起来、被杀）：桌面的“返回 Kindle”、设置、手势全都没反应，只能重启 Kindle。重新起一个。
            alive $W/cmd.pid || { t "cmd listener gone, restarting it"; cmd_listen & echo $! > $W/cmd.pid; }
            # 显示桥 / 触摸前端没了（崩溃、被 OOM 杀掉）：以前没人管，屏幕永远停在最后一帧，或者 Android 再也收不到触摸，
            # 只能重启 Kindle。重新起一个（每次开机各最多 3 次，再多就是程序本身起不来，留给诊断）。
            helpers_supervise
            type weread_fg_protect >/dev/null 2>&1 && weread_fg_protect
            if [ "$_wd_wk" = 0 ]; then
                # 桌面 / 输入法不换出、后台应用定时停止（memkeep.sh）
                type mem_keep_tick >/dev/null 2>&1 && { mem_keep_tick; bg_stop_tick; wifi_idle_tick; }
                type mem_squeeze_tick >/dev/null 2>&1 && ! { type wake_in_grace >/dev/null 2>&1 && wake_in_grace; } && mem_squeeze_tick   # 读书时反复重读文件页：把闲着的程序压进 zram（#701）
                type heap_tick >/dev/null 2>&1 && heap_tick "$wd_up_s"   # 前台应用的 Java 堆快满时通知它清缓存（memkeep.sh，HEAP_TRIM）
                type prewarm_tick >/dev/null 2>&1 && { prewarm_tick; launch_boost_heal; }   # 开机预热常用应用、打开应用加速的收尾（memkeep.sh）
                type appwarm_tick >/dev/null 2>&1 && appwarm_tick   # 预热之后在桌面空闲时把微信读书主界面悄悄打开一次（memkeep.sh）
                type kui_park_watch >/dev/null 2>&1 && kui_park_watch   # park 时前台应用反复 ANR 就以后不再 park（memkeep.sh，#421）
                type kui_fast_watch >/dev/null 2>&1 && kui_fast_watch   # 用户选的 freeze / keep 让前台应用反复 ANR 就退回自动选法（memkeep.sh）
                type ui_stall_watch >/dev/null 2>&1 && ui_stall_watch "$wd_up_s"   # 画面整体停住：存现场、重启安卓界面（memkeep.sh，#660）
                type tm_app_check >/dev/null 2>&1 && tm_app_check   # 打开 / 切换应用的耗时（有待算的才跑一次 dumpsys，S9）
                # 清单里的应用装了 / 更新了（应用自己更新也算）：按新版本的清单再做一遍瘦身（appslim.sh）
                [ "$wd_low" = 1 ] && type appslim_tick >/dev/null 2>&1 && appslim_tick   # >=60 秒一次
                [ "$wd_low" = 1 ] && type cpu_boost_unwedge >/dev/null 2>&1 && cpu_boost_unwedge
                [ "$wd_low" = 1 ] && type ktch_boost_sync >/dev/null 2>&1 && ktch_boost_sync
            else
                type launch_boost_heal >/dev/null 2>&1 && launch_boost_heal
            fi
            # system_server 重启（Watchdog 杀掉后软重启）以后 ActivityManager 会把 lmkd 的门槛写回原厂的大屏手机档，
            # 512 MB 机型上前台的微信读书又会被反复杀掉（用户诊断）。pid 变了就重新设一次。
            ss=; _wss=; [ -r $W/ss.pid ] && read -r _wss < $W/ss.pid 2>/dev/null   # 先用 $W/ss.pid + /proc/<pid>/comm 零 fork 校验，变了再查 pidof
            if [ -n "$_wss" ] && [ -r "/proc/$_wss/comm" ]; then
                read -r _wcm < "/proc/$_wss/comm" 2>/dev/null
                [ "$_wcm" = system_server ] && ss=$_wss
            fi
            [ -n "$ss" ] || { ss=$(pidof system_server 2>/dev/null); ss=${ss%% *}; }
            if [ -n "$ss" ]; then
                _ss_st=; [ -r "/proc/$ss/stat" ] && read -r _ss_st < "/proc/$ss/stat" || true
                case "${_ss_st#*) }" in T*) ss_unstick "$ss" ;; esac     # freeze.sh：先确认不是正在冻结
            fi
            _ss_old=; [ -r "$W/ss.pid" ] && read -r _ss_old < "$W/ss.pid" || true
            if [ -n "$ss" ] && [ "$ss" != "$_ss_old" ]; then
                [ -f $W/ss.pid ] && [ -f $W/booted ] && { t "system_server restarted ($_ss_old -> $ss): re-tuning lmkd"; ( sleep 20; lmk_tune; i=0; while [ $i -lt 30 ] && [ "$(adb_sh 'getprop sys.boot_completed' 2>/dev/null | tr -d '\r\n')" != 1 ]; do sleep 5; i=$((i+1)); done; trust_unlock; lmk_restart_steps "$ss" ) </dev/null >>$LOG 2>&1 & }
                { [ -f $W/booted ] || [ ! -f $W/ss.pid ]; } && echo "$ss" > $W/ss.pid   # a restart seen before booted is retried on the next tick (GitHub #42)
            fi
            # 兜底：只有 lmkd、没有内核 LMK 的 512 MB 机型（PW4 等 4.1 内核；有内核 LMK 的机型上面每轮的 lmk_kernel_tune 已经在纠正）
            # 每 5 分钟把门槛再发一次给 lmkd：AM 在配置变化 / 上面几次都没赶上时写回的原厂档最多活 5 分钟（GitHub #28/#31/#42）。
            # 只在这里（Android 在用、没冻结、开机完成）做：屏保 / 冻结 / 休眠时看门狗本身就不跑这段，不加任何唤醒。
            # 解冻后第一轮离上次多半已经超过 5 分钟，这里马上就补一次。
            if [ "$_wd_wk" = 0 ] && [ -n "$wd_lmkd" ] && [ -f $W/booted ]; then
                read -r wd_up _ < /proc/uptime; wd_up=${wd_up%%.*}
                [ $((wd_up - wd_lmk_t)) -ge 300 ] && { wd_lmk_t=$wd_up; ( LMK_QUIET=1 lmk_send ) </dev/null >>$LOG 2>&1 & }
            fi
        fi
        [ -f $W/saver_frozen ] || [ -f $W/frozen ] || [ -f $W/idlefz ] || { { [ -f $X/home/settings.new ] || [ -f $X/ctl/settings.new ]; } && settings_apply; }
        [ -f $W/frozen ] || { type saver_tick >/dev/null 2>&1 && saver_tick; }     # 屏保期间：插着充电就去编没编过的应用；忙完了补冻结（sleep.sh）
        # Wi-Fi 省电（network.sh）、新装 / 更新的应用排队预编译（compile.sh）、电量记录（energy.sh）
        if [ ! -f $W/saver_frozen ] && [ ! -f $W/frozen ] && [ ! -f $W/idlefz ] && [ "$_wd_wk" = 0 ]; then
            type wifi_ps_tick >/dev/null 2>&1 && wifi_ps_tick
            type net_watch_tick >/dev/null 2>&1 && net_watch_tick    # Kindle 的网络变了 / 定时：从 Android 里查一次网络（network.sh）
            [ "$wd_low" = 1 ] && [ -f $W/booted ] && type compile_watch >/dev/null 2>&1 && compile_watch
        fi
        [ -f $W/saver_frozen ] || [ "$_wd_wk" = 1 ] || { type bat_log >/dev/null 2>&1 && bat_log; }
        if [ -f $W/saver_frozen ] || [ -f $W/frozen ]; then BAT_POKE_T=0
        elif [ ! -f $W/idlefz ] && [ "$_wd_wk" = 0 ]; then bat_poke_tick; fi
        [ -f $W/saver_frozen ] || [ -f $W/frozen ] || [ "$_wd_wk" = 1 ] || { type turnlat_tick >/dev/null 2>&1 && turnlat_tick; }     # 翻页延迟统计：有新的帧时每分钟一个 awk
        # 无线调试到时间自动关（webadmin.sh）。冻结时跳过，解冻后每 >=60s 触发
        [ -f $W/saver_frozen ] || [ -f $W/frozen ] || [ -f $W/idlefz ] || [ "$_wd_wk" = 1 ] || { [ "$wd_low" = 1 ] && type wa_adb_tick >/dev/null 2>&1 && wa_adb_tick; }
        # 系统盘快满了就自动扩（storage.sh）。冻结时不做。
        [ -f $W/saver_frozen ] || [ -f $W/frozen ] || [ -f $W/idlefz ] || [ "$_wd_wk" = 1 ] || { [ "$wd_low" = 1 ] && type st_auto_tick >/dev/null 2>&1 && st_auto_tick; }
        # 书 / 媒体目录放在 Kindle 空间时，vfat 掉线要把目录盖成只读空目录（media.sh）
        [ -f $W/saver_frozen ] || [ -f $W/frozen ] || [ -f $W/idlefz ] || { type media_guard >/dev/null 2>&1 && media_guard; }
        # 桌面的备用通道（fix/input-display-1126）：ctl/cmd 没人读时，桌面把用户点的 回 Kindle / 重启 / 关机 / 诊断 写成它自己目录里的
        # 空文件（$X/home 只有桌面能写，ctl/ 它写不了），这里换成 ctl 里的同名请求，下面照常处理
        for hr_f in diag stop restart exit; do
            [ -f $X/home/$hr_f ] && [ ! -L $X/home/$hr_f ] || continue
            rm -f $X/home/$hr_f; : > $X/ctl/$hr_f; t "desktop request '$hr_f' via the fallback file (command listener did not take it)"
        done
        if [ -f $X/home/fullupdate ] && [ ! -L $X/home/fullupdate ]; then
            rm -f $X/home/fullupdate; : > $X/ctl/fullupdate; t "desktop request 'fullupdate' via the fallback file (command listener did not take it)"
        fi
        if [ -f $X/ctl/diag ]; then rm -f $X/ctl/diag; ( diag_save; touch $X/ctl/diag.done && chmod 644 $X/ctl/diag.done 2>/dev/null ) </dev/null >>$LOG 2>&1 & fi
        [ -f $X/ctl/fullupdate ] && { rm -f $X/ctl/fullupdate; type do_fullupdate >/dev/null 2>&1 && do_fullupdate; }
        [ -f $X/ctl/stop ] && { rm -f $X/ctl/stop; do_stop; }
        [ -f $X/ctl/restart ] && { rm -f $X/ctl/restart; do_restart; }
        [ -f $X/ctl/exit ] && { rm -f $X/ctl/exit; do_exit; }
    done
}
