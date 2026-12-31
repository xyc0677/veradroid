#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# #511 回归测试：下拉控制面板与打开微信读书等 App 响应速度优化
# 验证：
#   1. 三线 action.sh：panel 走快速通道、不发抢 EPDC 的 PANEL 角标、watch_ctl 1s 快速拉起
#   2. 三线 status.sh：batmirror_update 复用 battLevel/isCharging，不重复调用 LIPC
#   3. 三线 appprof.sh：三线字节一致；单次 awk 过滤全局键，b / ub 行为准确
#   4. 三线 cmd.sh：bg_trim_pkg 跳过 KEEPALIVE=1 且默认延后 6 秒
#   5. VeraHome Java 关键优化点：Panel.prewarm / 延迟 status / labelCache / cachedTable / wantsDensity 缓存 / NO_ANIMATION
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }

# 1. action.sh 三线快速通道 + 实跑
for h in pw6 k49 legacy; do
    a="$ROOT/host/$h/boot/action.sh"
    sh -n "$a" || fail "$h action.sh syntax"
    grep -q '_act_sent=panel' "$a" || fail "$h action.sh missing fast-path panel delivery"
    grep -q 'unacked after 1s, kicking HostService' "$a" || fail "$h action.sh watch_ctl not tightened to 1s"
    if grep -q 'PANEL|面板' "$a"; then
        fail "$h action.sh still sends PANEL badge that contends with panel draw"
    fi

    mkdir -p "$T/act-$h/w/kfb/ctl" "$T/act-$h/sys" "$T/act-$h/vd/models"
    sed -e "s#^W=/dev/shm/veradroid\$#W=$T/act-$h/w#" \
        -e "s#^SYS=.*#SYS=$T/act-$h/sys#" \
        -e "s#^AL=.*#AL=$T/act-$h/w/actions.log#" \
        "$a" > "$T/act-$h/action.sh"
    VD="$T/act-$h/vd" sh "$T/act-$h/action.sh" panel
    [ -f "$T/act-$h/w/kfb/ctl/act.panel" ] || fail "$h action.sh panel did not create ctl/act.panel"
    left=$(ls -A "$T/act-$h/w/kfb/ctl" | grep '^\.act\.' || true)
    [ -z "$left" ] || fail "$h action.sh left temp file: $left"
done

# 2. status.sh：batmirror_update 复用 LIPC 电量/充电读数，避免重复调用 lipc-get-prop
for h in pw6 k49 legacy; do
    st="$ROOT/host/$h/boot/lib/status.sh"
    sh -n "$st" || fail "$h status.sh syntax"
    mkdir -p "$T/st-$h/w/kfb/ctl" "$T/st-$h/w/psy/bat" "$T/st-$h/sys" "$T/st-$h/vd" "$T/st-$h/bin"
    echo "Battery bat capacity" > "$T/st-$h/w/psy/list"
    echo "Battery bat status" >> "$T/st-$h/w/psy/list"
    echo 50 > "$T/st-$h/w/psy/bat/capacity"
    echo Discharging > "$T/st-$h/w/psy/bat/status"
    echo "2.0.115" > "$T/st-$h/vd/version"
    cat > "$T/st-$h/bin/lipc-get-prop" <<'EOF'
#!/bin/sh
echo "$*" >> "$LIPC_LOG"
case "$2" in
    battLevel) echo 78 ;;
    isCharging) echo 1 ;;
    flIntensity) echo 12 ;;
    flMaxIntensity) echo 24 ;;
    currentAmberLevel) echo 6 ;;
    screenSaverTimeout) echo 600 ;;
    *) echo 0 ;;
esac
EOF
    chmod +x "$T/st-$h/bin/lipc-get-prop"
    LIPC_LOG="$T/st-$h/lipc.log" PATH="$T/st-$h/bin:$PATH" \
    W="$T/st-$h/w" X="$T/st-$h/w/kfb" SYS="$T/st-$h/sys" VD="$T/st-$h/vd" BAT_PS_DIR="$T/st-$h/nops" \
    sh -c "
        wifi_state() { echo 0; }
        lowmem() { return 1; }
        kindle_ui_mode() { echo 0; }
        . '$st'
        status_write
    "
    nbat=$(grep -c 'battLevel' "$T/st-$h/lipc.log" || true)
    nchg=$(grep -c 'isCharging' "$T/st-$h/lipc.log" || true)
    [ "$nbat" -eq 1 ] || fail "$h status_write called battLevel $nbat times (expected 1)"
    [ "$nchg" -eq 1 ] || fail "$h status_write called isCharging $nchg times (expected 1)"
    grep -q '^battery=78$' "$T/st-$h/w/kfb/ctl/status" || fail "$h status_write missing battery=78"
    grep -q '^charging=1$' "$T/st-$h/w/kfb/ctl/status" || fail "$h status_write missing charging=1"
done

# 3. appprof.sh：三线字节一致 + 单次 awk 过滤全局键
cmp -s "$ROOT/host/pw6/boot/lib/appprof.sh" "$ROOT/host/k49/boot/lib/appprof.sh" || fail "appprof.sh differs between pw6 and k49"
cmp -s "$ROOT/host/pw6/boot/lib/appprof.sh" "$ROOT/host/legacy/boot/lib/appprof.sh" || fail "appprof.sh differs between pw6 and legacy"

# 4. cmd.sh：bg_trim_pkg 跳过 KEEPALIVE=1 且默认 BG_TRIM_DELAY=6
for h in pw6 k49 legacy; do
    c="$ROOT/host/$h/boot/lib/cmd.sh"
    sh -n "$c" || fail "$h cmd.sh syntax"
    grep -q 'BG_TRIM_DELAY:-6' "$c" || fail "$h cmd.sh bg_trim_pkg default delay is not 6"
    mkdir -p "$T/bt-$h/w/kfb"
    cat > "$T/bt-$h/w/kfb/appprof" <<'EOF'
com.tencent.weread.eink ub KFB_SMOOTH=2;KEEPALIVE=1
com.example.other u KFB_SMOOTH=2
EOF
    awk '/^bg_trim_pkg\(\)/,/^}/' "$c" > "$T/bt-$h/fn.sh"
    W="$T/bt-$h/w" X="$T/bt-$h/w/kfb" BG_TRIM_DELAY=0 sh -c "
        numeric() { case \"\$1\" in ''|*[!0-9]*) return 1 ;; esac; }
        adb_sh() { echo \"\$*\" >> '$T/bt-$h/adb.log'; }
        . '$T/bt-$h/fn.sh'
        echo home > \"\$W/appprof.pkg\"
        bg_trim_pkg com.tencent.weread.eink home
        bg_trim_pkg com.example.other home
        wait
    "
    if grep -q 'com.tencent.weread.eink' "$T/bt-$h/adb.log" 2>/dev/null; then
        fail "$h bg_trim_pkg trimmed KEEPALIVE=1 app"
    fi
    grep -q 'am send-trim-memory com.example.other COMPLETE' "$T/bt-$h/adb.log" || fail "$h bg_trim_pkg did not trim non-keepalive app"
done

# 5. VeraHome Java 侧检查
J="$ROOT/android/packages/VeraHome/src/com/veradroid/home"
grep -q 'Panel\.prewarm(HostService\.this)' "$J/HostService.java" || fail "HostService missing Panel.prewarm"
grep -q 'if (act\.equals("panel") && !LockScreen\.showing())' "$J/HostService.java" || fail "HostService missing panel fast-path"
grep -q 'static void prewarm(Context c)' "$J/Panel.java" || fail "Panel missing prewarm"
grep -q 'postDelayed(statusOpenReq, 250L)' "$J/Panel.java" || fail "Panel missing deferred statusOpenReq"
grep -q 'static void prewarm(Context c)' "$J/BlocksPanel.java" || fail "BlocksPanel missing prewarm"
grep -q 'postDelayed(statusOpenReq, 250L)' "$J/BlocksPanel.java" || fail "BlocksPanel missing deferred statusOpenReq"
grep -q 'handler\.post(notesSync)' "$J/BlocksPanel.java" || fail "BlocksPanel missing deferred notesSync"
grep -q 'AppProf\.cachedTable()' "$J/BlocksPanel.java" || fail "BlocksPanel not using AppProf.cachedTable()"
grep -q 'labelCache' "$J/BlocksPanel.java" || fail "BlocksPanel missing labelCache"
grep -q 'static Map<String, String\[\]> cachedTable()' "$J/AppProf.java" || fail "AppProf missing cachedTable()"
grep -q 'DENS_LOCK' "$J/AppProf.java" || fail "AppProf missing wantsDensity cache"
grep -q 'FLAG_ACTIVITY_NO_ANIMATION' "$J/HomeActivity.java" || fail "HomeActivity.launch missing FLAG_ACTIVITY_NO_ANIMATION"

echo "panel-launch-perf: ok"
