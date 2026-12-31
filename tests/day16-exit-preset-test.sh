#!/bin/sh
# 回归测试（第十六棒支线 B）：
# 1. #529 KO3 等机型退出返回 Kindle 防卡慢/防会话异常加固（三线 framework.sh + stop.sh）
# 2. 对标文石 BOOX E-Ink 中心：BlocksPanel 一键 E-Ink 场景预设（EinkPresets.java + BlocksPanel.java + AppProf.java + i18n）
set -eu
cd "$(dirname "$0")/.."

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok   $*"; }

T=$(mktemp -d "${TMPDIR:-/tmp}/day16-exit-preset.XXXXXX")
trap 'rm -rf "$T"' EXIT

mkstub() {
    mkdir -p "$1"
    cat > "$1/$2"
    chmod +x "$1/$2"
}

# ---- 1. 三线 framework.sh & stop.sh 语法与运行时超时/兜底行为 ----
for L in legacy k49 pw6; do
    FW="host/$L/boot/lib/framework.sh"
    ST="host/$L/boot/stop.sh"
    sh -n "$FW" || fail "$FW syntax error"
    sh -n "$ST" || fail "$ST syntax error"
    grep -Fq '_ri=0; while [ $_ri -lt 10 ] && grep -q " $R " /proc/mounts' "$ST" || fail "$ST missing bounded $R umount loop"
    grep -Fq 'vd_timeout 5 sync' "$ST" || fail "$ST missing vd_timeout 5 sync"
    ok "$L syntax & stop.sh bounds"

    # 1.1 fw_wait_ready：按真实耗时封顶 + 单次超时保护，不因 lipc 慢而拉长成数分钟
    B1="$T/b1_$L"
    mkstub "$B1" lipc-get-prop <<'EOF'
#!/bin/sh
sleep 1
exit 1
EOF
    mkstub "$B1" initctl <<'EOF'
#!/bin/sh
echo "framework_setup stop/waiting"
EOF
    t0=$(date +%s)
    rc=0
    PATH="$B1:$PATH" sh -c '
        W="'"$T"'/w_'"$L"'"
        FWD="$W/fw"
        mkdir -p "$FWD"
        t() { echo "$*" >> "$W/log"; }
        vd_timeout() { shift; "$@"; }
        . "'"$FW"'"
        FW_READY_MAX=2 FW_READY_FALLBACK_S=99 fw_wait_ready
        rc=$?
        [ "${FW_READY_OK:-9}" = 0 ] || { echo "expected FW_READY_OK=0, got ${FW_READY_OK:-unset}" >&2; exit 2; }
        exit $rc
    ' || rc=$?
    el=$(( $(date +%s) - t0 ))
    [ "$rc" = 1 ] || fail "$L fw_wait_ready timeout should return 1, got $rc"
    [ "$el" -le 5 ] || fail "$L fw_wait_ready timeout took ${el}s (> 5s)"
    ok "$L fw_wait_ready bounded wall-clock timeout (${el}s)"

    # 1.2 fw_wait_ready：未注册/老固件 amazonRegistrationService 无应答时，frameworkStarted=1 触发降级提前放行
    B2="$T/b2_$L"
    mkstub "$B2" lipc-get-prop <<'EOF'
#!/bin/sh
if [ "$1" = "com.lab126.amazonRegistrationService" ]; then exit 1; fi
if [ "$1" = "com.lab126.kaf" ] && [ "$2" = "frameworkStarted" ]; then echo 1; exit 0; fi
exit 1
EOF
    mkstub "$B2" lipc-probe <<'EOF'
#!/bin/sh
echo "go"
EOF
    mkstub "$B2" initctl <<'EOF'
#!/bin/sh
echo "framework_setup stop/waiting"
EOF
    t0=$(date +%s)
    PATH="$B2:$PATH" sh -c '
        W="'"$T"'/fb_'"$L"'"
        FWD="$W/fw"
        mkdir -p "$FWD"
        t() { echo "$*" >> "$W/log"; }
        vd_timeout() { shift; "$@"; }
        . "'"$FW"'"
        FW_READY_MAX=20 FW_READY_FALLBACK_S=1 fw_wait_ready || exit 1
        [ "${FW_READY_OK:-0}" = 1 ] || exit 2
        grep -q "fallback: frameworkStarted=1" "$W/log" || exit 3
    ' || fail "$L fw_wait_ready fallback failed"
    el=$(( $(date +%s) - t0 ))
    [ "$el" -le 4 ] || fail "$L fw_wait_ready fallback took ${el}s (> 4s)"
    ok "$L fw_wait_ready unregistered fallback (${el}s)"

    # 1.3 kindle_home：NOFW=1 且 FW_READY_OK=0 时使用短上限 KH_FAIL_MAX，不再白等 3 分钟
    B3="$T/b3_$L"
    mkstub "$B3" lipc-probe <<'EOF'
#!/bin/sh
exit 1
EOF
    mkstub "$B3" lipc-get-prop <<'EOF'
#!/bin/sh
exit 1
EOF
    mkstub "$B3" lipc-set-prop <<'EOF'
#!/bin/sh
echo "set $*" >> "$TEST_CALLS"
exit 0
EOF
    mkstub "$B3" xrefresh <<'EOF'
#!/bin/sh
echo "xrefresh" >> "$TEST_CALLS"
exit 0
EOF
    mkstub "$B3" usleep <<'EOF'
#!/bin/sh
sleep 0.1 2>/dev/null || true
EOF
    t0=$(date +%s)
    TEST_CALLS="$T/kh_${L}_calls" PATH="$B3:$PATH" sh -c '
        W="'"$T"'/kh_'"$L"'"
        FWD="$W/fw"
        mkdir -p "$FWD"
        t() { echo "$*" >> "$W/log"; }
        perf_mark() { :; }
        vd_timeout() { shift; "$@"; }
        . "'"$FW"'"
        NOFW=1 FW_READY_OK=0 KH_FAIL_MAX=1 kindle_home
        grep -q "com.lab126.appmgrd start" "$TEST_CALLS" || exit 1
        grep -q "disableEnablePillow enable" "$TEST_CALLS" || exit 2
    ' || fail "$L kindle_home short-cap test failed"
    el=$(( $(date +%s) - t0 ))
    [ "$el" -le 4 ] || fail "$L kindle_home short-cap took ${el}s (> 4s)"
    ok "$L kindle_home short-cap after timeout (${el}s)"

    # 1.4 vdkaf_stop：忽略 SIGTERM 的残留进程必须被 kill -9 回收，防止占着 com.lab126.kaf
    B4="$T/b4_$L"
    mkstub "$B4" usleep <<'EOF'
#!/bin/sh
sleep 0.05 2>/dev/null || true
EOF
    PATH="$B4:$PATH" sh -c '
        W="'"$T"'/vk_'"$L"'"
        mkdir -p "$W"
        t() { :; }
        . "'"$FW"'"
        sh -c "trap \"\" TERM; sleep 30" &
        vp=$!
        echo "$vp" > "$W/vdkaf.pid"
        sleep 0.1 2>/dev/null || sleep 1
        vdkaf_stop
        sleep 0.1 2>/dev/null || sleep 1
        if kill -0 "$vp" 2>/dev/null; then
            kill -9 "$vp" 2>/dev/null || true
            exit 1
        fi
    ' || fail "$L vdkaf_stop did not SIGKILL stubborn vdkaf"
    ok "$L vdkaf_stop SIGKILL fallback"

    # 1.5 fw_restore_running：总预算到达后剩余服务转后台，不阻塞退出链路
    B5="$T/b5_$L"
    mkstub "$B5" start <<'EOF'
#!/bin/sh
sleep 1
echo "$1" >> "$TEST_STARTED"
exit 0
EOF
    TEST_STARTED="$T/rr_${L}_started" PATH="$B5:$PATH" sh -c '
        W="'"$T"'/rr_'"$L"'"
        FWD="$W/fw"
        mkdir -p "$FWD"
        printf "svc1\nsvc2\nsvc3\n" > "$FWD/running0"
        t() { echo "$*" >> "$W/log"; }
        vd_timeout() { shift; "$@"; }
        fw_running() { :; }
        . "'"$FW"'"
        FW_RESTORE_MAX=1 fw_restore_running
        grep -q "restore budget (1s) reached" "$W/log" || exit 1
    ' || fail "$L fw_restore_running budget guard failed"
    ok "$L fw_restore_running budget guard"
done

# ---- 2. 一键 E-Ink 场景预设（EinkPresets / BlocksPanel / AppProf / i18n）----
EP=android/packages/VeraHome/src/com/veradroid/home/EinkPresets.java
BP=android/packages/VeraHome/src/com/veradroid/home/BlocksPanel.java
AP=android/packages/VeraHome/src/com/veradroid/home/AppProf.java
ET=android/packages/VeraHome/tests-jvm/com/veradroid/home/EinkPresetsTest.java

[ -f "$EP" ] || fail "missing $EP"
[ -f "$ET" ] || fail "missing $ET"

grep -Fq 'new Preset("清晰文字", 3, 1, 1)' "$EP" || fail "EinkPresets missing 清晰文字"
grep -Fq 'new Preset("均衡图文", 2, 0, 0)' "$EP" || fail "EinkPresets missing 均衡图文"
grep -Fq 'new Preset("漫画深黑", 2, 2, 2)' "$EP" || fail "EinkPresets missing 漫画深黑"
grep -Fq 'new Preset("极速滑动", 1, 0, 0)' "$EP" || fail "EinkPresets missing 极速滑动"
grep -Fq 'static int match(int smooth, int darken, int bleach)' "$EP" || fail "EinkPresets missing match()"
grep -Fq 'static String applyToSpec(String currentSpec, int presetIndex)' "$EP" || fail "EinkPresets missing applyToSpec()"
grep -Fq 'static String globalSettingsPayload(int presetIndex)' "$EP" || fail "EinkPresets missing globalSettingsPayload()"

grep -Fq 'presetBtns = new TextView[EinkPresets.ALL.length]' "$BP" || fail "BlocksPanel missing presetBtns"
grep -Fq 'pickPreset(idx)' "$BP" || fail "BlocksPanel missing pickPreset click handler"
grep -Fq 'EinkPresets.match(smoothMode, darkenLevel, bleachLevel)' "$BP" || fail "BlocksPanel missing EinkPresets.match sync"
grep -Fq 'EinkPresets.applyToSpec(curSpec, idx)' "$BP" || fail "BlocksPanel missing per-app applyToSpec"
grep -Fq 'EinkPresets.globalSettingsPayload(idx)' "$BP" || fail "BlocksPanel missing globalSettingsPayload"
grep -Fq 'TapZones.cover("panel", false)' "$BP" || fail "BlocksPanel missing TapZones.cover protection"

# paintRefresh 与 paintEnhance 均联动 paintPresets()
awk '/private void paintRefresh\(\)/,/^\    \}/' "$BP" | grep -Fq 'paintPresets();' || fail "paintRefresh does not call paintPresets()"
awk '/private void paintEnhance\(\)/,/^\    \}/' "$BP" | grep -Fq 'paintPresets();' || fail "paintEnhance does not call paintPresets()"

# AppProf.summary 含背景漂白摘要
grep -Fq 'KFB_BLEACH' "$AP" || fail "AppProf.summary missing KFB_BLEACH"

# i18n 三语词条齐全
for k in "清晰文字" "均衡图文" "漫画深黑" "极速滑动"; do
    grep -Fq "${k}	" android/packages/VeraHome/assets/i18n/en.txt || fail "en.txt missing key: $k"
    grep -Fq "${k}	" android/packages/VeraHome/assets/i18n/ja.txt || fail "ja.txt missing key: $k"
done
ok "EinkPresets + BlocksPanel + AppProf + i18n checks"

# 若本机具备可用 JDK，则顺带编译并运行 EinkPresetsTest
if javac -version >/dev/null 2>&1; then
    mkdir -p "$T/cls"
    javac -encoding UTF-8 -d "$T/cls" "$EP" "$ET" || fail "javac EinkPresetsTest failed"
    java -cp "$T/cls" com.veradroid.home.EinkPresetsTest || fail "EinkPresetsTest failed"
    ok "JVM EinkPresetsTest passed"
else
    ok "JVM EinkPresetsTest skipped (no JDK installed on host)"
fi

echo "day16-exit-preset-test OK"
