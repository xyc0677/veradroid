#!/bin/sh
# S26（#471 / #474）：完整版 pw6 / k49 / legacy 同步补齐彻底退出后休眠自检与兜底修复：
#  1. stop.sh：即使 compile.pss 不在，非 SSH 调试保活时也会兜底将 preventScreenSaver 写回 0；
#  2. common.sh userstore_check stop：检查并记录 preventScreenSaver、/sys/power/wake_lock、volumd、cpufreq 进 last-stop.log，
#     异常时自动恢复（preventScreenSaver->0、volumd CONT、cpufreq performance->默认）。
# 用法：sh tests/s26-exit-power-test.sh   全过返回 0
set -eu
REPO_DIR=$(cd "$(dirname "$0")/.." && pwd)
PASS=0; FAIL=0
ok()  { PASS=$((PASS + 1)); echo "  [PASS] $1"; }
bad() { FAIL=$((FAIL + 1)); echo "  [FAIL] $1" >&2; }

for h in pw6 k49 legacy; do
    S=$REPO_DIR/host/$h/boot/stop.sh
    C=$REPO_DIR/host/$h/boot/lib/common.sh
    sh -n "$S" && sh -n "$C" && ok "$h: sh -n stop.sh & common.sh" || bad "$h: sh -n failed"
    grep -q 'cleared stale powerd preventScreenSaver=' "$S" \
        && grep -q 'lipc-get-prop com.lab126.powerd preventScreenSaver' "$S" \
        && ok "$h: stop.sh fallback clears preventScreenSaver without compile.pss" \
        || bad "$h: stop.sh missing fallback"
    grep -q 'wake_lock=' "$C" && grep -q 'cpufreq(' "$C" && grep -q 'preventScreenSaver=' "$C" \
        && ok "$h: common.sh userstore_check includes S26 power/cpufreq/wakelock checks" \
        || bad "$h: common.sh missing S26 checks"
done

T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT

for h in pw6 k49 legacy; do
    C=$REPO_DIR/host/$h/boot/lib/common.sh
    rm -rf "$T/run"
    mkdir -p "$T/run/bin" "$T/run/vd" "$T/run/sys" "$T/run/proc/4242" "$T/run/cpu/cpu0/cpufreq"
    echo "99.0 10.0" > "$T/run/proc/uptime"
    : > "$T/run/proc/mounts"
    echo "1" > "$T/run/pss"
    printf 'Name:\tvolumd\nState:\tT (stopped)\n' > "$T/run/proc/4242/status"
    echo "kindle_wl" > "$T/run/wake_lock"
    echo "performance" > "$T/run/cpu/cpu0/cpufreq/scaling_governor"
    echo "ondemand performance" > "$T/run/cpu/cpu0/cpufreq/scaling_available_governors"

    cat > "$T/run/bin/lipc-get-prop" <<'EOF'
#!/bin/sh
cat "$RT/pss" 2>/dev/null
EOF
    cat > "$T/run/bin/lipc-set-prop" <<'EOF'
#!/bin/sh
val=
for a; do val=$a; done
echo "$val" > "$RT/pss"
EOF
    cat > "$T/run/bin/pidof" <<'EOF'
#!/bin/sh
[ "$1" = volumd ] && echo 4242
exit 0
EOF
    cat > "$T/run/bin/kill" <<'EOF'
#!/bin/sh
[ "$1" = -CONT ] && [ "$2" = 4242 ] && printf 'Name:\tvolumd\nState:\tS (sleeping)\n' > "$RT/proc/4242/status"
exit 0
EOF
    chmod +x "$T/run/bin/lipc-get-prop" "$T/run/bin/lipc-set-prop" "$T/run/bin/pidof" "$T/run/bin/kill"

    RT=$T/run VD=$T/run/vd SYS=$T/run/sys \
    UC_PROC=$T/run/proc UC_WAKE_LOCK=$T/run/wake_lock \
    UC_CPUFREQ_DIR=$T/run/cpu UC_SSH_KEEPAWAKE=$T/run/no.ssh \
    PATH="$T/run/bin:$PATH" sh -c '
        t() { echo "$*" >> "$VD/t.log"; }
        vd_timeout() { shift; "$@"; }
        img_loops() { :; }
        _vd_uniq() { eval "$1=u1"; }
        kill() {
            if [ "$1" = -CONT ] && [ "$2" = 4242 ]; then
                printf "Name:\tvolumd\nState:\tS (sleeping)\n" > "$RT/proc/4242/status"
                return 0
            fi
            command kill "$@"
        }
        eval "$(awk "/^userstore_check\\(\\)/{p=1} p{print} p && /^}$/{exit}" "'"$C"'")"
        userstore_check stop
    ' 2>/dev/null && rc=0 || rc=$?
    log=$(cat "$T/run/vd/last-stop.log" 2>/dev/null)
    if [ "$rc" = 0 ] && [ "$(cat "$T/run/pss")" = 0 ] \
       && [ "$(cat "$T/run/cpu/cpu0/cpufreq/scaling_governor")" = ondemand ]; then
        case "$log" in
            *"volumd(4242)=was-stopped"*"preventScreenSaver=1->0"*"cpufreq(cpu0)=performance->ondemand"*"wake_lock=kindle_wl"*)
                ok "$h: userstore_check stop auto-repaired pss/volumd/cpufreq and logged wake_lock" ;;
            *) bad "$h: log mismatch: $log" ;;
        esac
    else
        bad "$h: repair failed rc=$rc log=$log"
    fi
done

echo "=== s26-exit-power-test: $PASS passed, $FAIL failed ==="
[ "$FAIL" -eq 0 ]
