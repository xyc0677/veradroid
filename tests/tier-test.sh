#!/bin/sh
# 首次开机实测自动分档（host/*/boot/lib/tier.sh，分支 mech/lowmem）：
#  1. tier_pick：256 MB → T4；512 MB 3.0 / 4.1 单核 → T3；512 MB 4.9+ 或多核 → T2；1 GB → T1；测速明显慢时降一档
#  2. tier_apply：只补机型文件和用户 settings.conf 都没写的键；TIER=off 不补；TIER=T2 强制；有效的测速结果优先于只看内存
#  3. 测速结果失效（换了内核 / 内存 / 测速版本）就重测；tier_bench 写出全部字段，档位和 tier_pick 一致（有 /proc/uptime 时才真跑）
#  4. 接线：settings.sh 读 tier.sh、在 settings.conf 之前 tier_apply；veradroid.sh 第二次 settings_load 前 tier_bench_maybe；
#     vdmemd 用 VDMEMD_MS；诊断包有 veradroid-tier.txt / kindle-ps-mem.txt；状态有 tier=；三条线的 tier.sh 一模一样
cd "$(dirname "$0")/.." || exit 2
fail=0
bad() { echo "FAIL $*"; fail=1; }
SH=${SH:-sh}
T=${TMPDIR:-/tmp}/vd-tier.$$; rm -rf "$T"; mkdir -p "$T"
trap 'rm -rf "$T"' EXIT

for H in host/pw6 host/k49 host/legacy; do
    L=$H/boot/lib/tier.sh
    [ -f "$L" ] || { bad "$H: no lib/tier.sh"; continue; }
    cmp -s host/legacy/boot/lib/tier.sh "$L" || bad "$H: tier.sh differs from host/legacy (keep the three copies identical)"

    # ---- 1. tier_pick ----
    pick() { # memkB cores kernel cpu io
        $SH -c ". $L; TIER_UNAME=$3; tier_pick '$1' $2 '$4' '$5'" 2>>"$T/err" | cut -d' ' -f1
    }
    [ "$(pick 254828 1 3.0.35-lab126)" = T4 ] || bad "$H: PW2 256 MB not T4"
    [ "$(pick 514724 1 3.0.35-lab126)" = T3 ] || bad "$H: KV / PW3 512 MB 3.0 single core not T3"
    [ "$(pick 506000 1 4.1.15-lab126)" = T3 ] || bad "$H: PW4 512 MB 4.1 single core not T3"
    [ "$(pick 506000 2 4.1.15-lab126)" = T2 ] || bad "$H: Oasis 2 dual core not T2"
    [ "$(pick 474000 1 4.9.77-lab126)" = T2 ] || bad "$H: PW5 4.9 not T2"
    [ "$(pick 980000 4 5.15.41-lab126)" = T1 ] || bad "$H: PW6 1 GB not T1"
    [ "$(pick 474000 2 4.9.77-lab126 3000)" = T3 ] || bad "$H: very slow CPU on a T2 machine not demoted"
    [ "$(pick 474000 2 4.9.77-lab126 30000 25)" = T3 ] || bad "$H: very slow storage on a T2 machine not demoted"
    [ "$(pick 474000 2 4.9.77-lab126 30000 1)" = T2 ] || bad "$H: normal bench demoted a T2 machine"
    [ "$(pick 980000 4 5.15.41-lab126 1000)" = T2 ] || bad "$H: absurdly slow 1 GB machine not demoted to T2"
    [ "$(pick 514724 1 3.0.35-lab126 100000 0)" = T3 ] || bad "$H: a fast bench promoted a T3 machine (bench only demotes)"
    [ "$(pick '' 1 3.0.35)" = T3 ] || bad "$H: unreadable MemTotal not the safe T3"

    # ---- 2. tier_apply ----
    VD=$T/vd; SYS=$T/sys; W=$T/w
    rm -rf "$VD" "$SYS" "$W"; mkdir -p "$VD/models" "$VD/state" "$SYS" "$W"
    printf 'MemTotal:         254828 kB\n' > "$T/mem256"
    printf 'MemTotal:         474000 kB\n' > "$T/mem512"
    printf 'processor\t: 0\n' > "$T/cpu1"
    printf 'MODEL_ID=x\nZRAM_MB=200\nPROC_LIMIT=3\n' > "$VD/models/x.conf"
    app() { # meminfo [extra shell] -> prints "TIER|WHY|ZRAM_MB|PROC_LIMIT|VDMEMD_MS|APP_COMPILE|KFB_HZ|APPLIED"
        $SH -c "VD=$VD; SYS=$SYS; W=$W; TIER_MEMINFO=$1; TIER_CPUINFO=$T/cpu1; TIER_UNAME=3.0.35-lab126
            ZRAM_MB=512; PROC_LIMIT=; VDMEMD_MS=; APP_COMPILE=auto; KFB_HZ=60
            . $L; $2
            tier_apply $VD/models/x.conf
            echo \"\$TIER_ACTIVE|\$TIER_WHY|\$ZRAM_MB|\$PROC_LIMIT|\$VDMEMD_MS|\$APP_COMPILE|\$KFB_HZ|\$TIER_APPLIED\"" 2>>"$T/err"
    }
    r=$(app "$T/mem256")
    case "$r" in T4\|ram:*) ;; *) bad "$H: 256 MB without bench: not T4 from RAM ($r)" ;; esac
    [ "$(echo "$r" | cut -d'|' -f3)" = 512 ] || bad "$H: tier overwrote ZRAM_MB that the model file sets ($r)"
    [ "$(echo "$r" | cut -d'|' -f4)" = "" ] || bad "$H: tier overwrote PROC_LIMIT that the model file sets ($r)"
    [ "$(echo "$r" | cut -d'|' -f5)" = 500 ] || bad "$H: T4 VDMEMD_MS not filled in ($r)"
    [ "$(echo "$r" | cut -d'|' -f6)" = off ] || bad "$H: T4 APP_COMPILE not filled in ($r)"
    [ "$(echo "$r" | cut -d'|' -f7)" = 20 ] || bad "$H: T4 KFB_HZ not filled in ($r)"
    grep -q '^TIER=T4 ' "$W/tier.applied" 2>/dev/null || bad "$H: \$W/tier.applied not written"
    # 用户设过的键：档位不碰（settings.conf 最后读，本来也会赢；这里连“档位给的”都不记）
    printf 'KFB_HZ=60\n' > "$SYS/settings.conf"
    r=$(app "$T/mem256"); [ "$(echo "$r" | cut -d'|' -f7)" = 60 ] || bad "$H: tier set KFB_HZ although the user set it ($r)"
    case "$r" in *KFB_HZ=*) bad "$H: user's KFB_HZ listed as applied by the tier ($r)" ;; esac
    printf 'TIER=off\n' > "$SYS/settings.conf"
    r=$(app "$T/mem256"); case "$r" in off\|setting\|512\|\|\|auto\|60\|) ;; *) bad "$H: TIER=off still filled defaults ($r)" ;; esac
    printf 'TIER=T2\n' > "$SYS/settings.conf"
    r=$(app "$T/mem256"); case "$r" in T2\|setting\|512\|\|250\|auto\|60\|*) ;; *) bad "$H: TIER=T2 not forced ($r)" ;; esac
    rm -f "$SYS/settings.conf"
    # ---- 3. 测速结果：有效时用它（这里测速说 T3，虽然内存是 512 MB 4.9 的 T2）；内核变了就不算 ----
    printf 'BENCH_VER=1\nKERNEL=4.9.77-lab126\nMEMTOTAL_KB=474000\nTIER=T3\nTIER_WHY=io=30ms>20\n' > "$VD/state/tier.bench"
    r=$($SH -c "VD=$VD; SYS=$SYS; W=$W; TIER_MEMINFO=$T/mem512; TIER_CPUINFO=$T/cpu1; TIER_UNAME=4.9.77-lab126; . $L; tier_apply; echo \"\$TIER_ACTIVE|\$TIER_WHY|\$VDMEMD_MS\"" 2>>"$T/err")
    case "$r" in "T3|bench:io=30ms>20|400") ;; *) bad "$H: valid bench result not used ($r)" ;; esac
    r=$($SH -c "VD=$VD; SYS=$SYS; W=$W; TIER_MEMINFO=$T/mem512; TIER_CPUINFO=$T/cpu1; TIER_UNAME=5.15.41-lab126; . $L; tier_apply; tier_bench_needed && echo NEED; echo \"\$TIER_ACTIVE|\$TIER_WHY\"" 2>>"$T/err")
    case "$r" in "NEED"*"T2|ram:"*) ;; *) bad "$H: stale bench (other kernel) not ignored / not re-measured ($r)" ;; esac
    # 真跑一次测速（Linux 上才有 /proc/uptime；Mac 上跳过）
    if [ -r /proc/uptime ]; then
        rm -f "$VD/state/tier.bench"
        r=$($SH -c "VD=$VD; SYS=$SYS; W=$W; FBINK=; TIER_MEMINFO=$T/mem512; TIER_CPUINFO=$T/cpu1; TIER_UNAME=4.9.77-lab126; . $L; tier_bench_maybe; tier_bench_needed && echo NEED" 2>>"$T/err")
        [ -z "$r" ] || bad "$H: bench ran but is still 'needed' ($r)"
        for k in BENCH_VER KERNEL MEMTOTAL_KB CORES CPU_MD5_KBPS MEM_MBPS IO_SEQ_MBPS IO_RAND_MS EPD_DU_MS EPD_GC16_MS BENCH_MS TIER TIER_WHY; do
            grep -q "^$k=" "$VD/state/tier.bench" 2>/dev/null || bad "$H: tier.bench has no $k"
        done
        c=$(sed -n 's/^CPU_MD5_KBPS=//p' "$VD/state/tier.bench"); case "$c" in ''|*[!0-9]*) bad "$H: CPU_MD5_KBPS not a number ($c)" ;; esac
        ms=$(sed -n 's/^BENCH_MS=//p' "$VD/state/tier.bench"); [ "${ms:-99999}" -lt 20000 ] || bad "$H: bench took ${ms} ms (> 20 s budget)"
        printf 'TIER=off\n' > "$SYS/settings.conf"; rm -f "$VD/state/tier.bench"
        $SH -c "VD=$VD; SYS=$SYS; W=$W; . $L; tier_bench_maybe" 2>>"$T/err"
        [ -f "$VD/state/tier.bench" ] && bad "$H: TIER=off still ran the bench"
        rm -f "$SYS/settings.conf"
    fi

    # ---- 4. 接线 ----
    S=$H/boot/lib/settings.sh
    grep -q 'boot/lib/tier.sh" ] && \. "\$VD/boot/lib/tier.sh"' "$S" || bad "$H: settings.sh does not load tier.sh"
    awk '/^settings_load\(\)/,/^}/' "$S" > "$T/sl"
    ta=$(grep -n 'tier_apply \$_tier_files' "$T/sl" | head -1 | cut -d: -f1)
    sc=$(grep -n '\[ -f "\$SYS/settings.conf" \] && \. "\$SYS/settings.conf"' "$T/sl" | head -1 | cut -d: -f1)
    mc=$(grep -n '\. "\$VD/models/\$m.conf"' "$T/sl" | head -1 | cut -d: -f1)
    [ -n "$ta" ] && [ -n "$sc" ] && [ -n "$mc" ] && [ "$mc" -lt "$ta" ] && [ "$ta" -lt "$sc" ] || bad "$H: tier_apply not between the model files and settings.conf in settings_load ($mc/$ta/$sc)"
    grep -q '^    TIER=auto' "$S" || bad "$H: TIER missing from settings_defaults"
    grep -q '^    VDMEMD_MS=' "$S" || bad "$H: VDMEMD_MS missing from settings_defaults"
    V=$H/boot/veradroid.sh
    grep -A3 'tier_bench_maybe' "$V" | grep -q 'settings_load$' || bad "$H: veradroid.sh does not bench right before settings_load"
    grep -q 'vdmemd" -w "\$W" -x "\$X" \${VDMEMD_MS:+-i "\$VDMEMD_MS"}' "$V" || bad "$H: veradroid.sh does not pass VDMEMD_MS to vdmemd"
    grep -q 'vdmemd" -w "\$W" -x "\$X" \${VDMEMD_MS:+-i "\$VDMEMD_MS"}' $H/boot/lib/watchdog.sh || bad "$H: watchdog restart of vdmemd ignores VDMEMD_MS"
    grep -q 'veradroid-tier.txt' $H/boot/lib/watchdog.sh || bad "$H: diagnostics package has no veradroid-tier.txt"
    grep -q 'kindle-ps-mem.txt' $H/boot/lib/watchdog.sh || bad "$H: diagnostics package has no kindle-ps-mem.txt"
    grep -q 'echo "tier=' $H/boot/lib/status.sh || bad "$H: status has no tier="
    for f in "$L" "$S" "$V" $H/boot/lib/watchdog.sh $H/boot/lib/status.sh; do $SH -n "$f" || bad "$H: syntax $f"; done
done
[ -s "$T/err" ] && { echo "-- stderr:"; head -20 "$T/err"; }
[ $fail = 0 ] && echo "tier-test: PASS"
exit $fail
