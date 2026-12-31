#!/bin/sh
# Day13 专项回归测试：
#   1. #523/#524/#534-1：BlocksPanel TapZones 屏蔽、confirm 弹窗降级、±热区、VeraDialog show 前配置 Window
#   2. #512/#513：三线 framework.sh pillow 状态栏恢复时序（fw_pillow_enable 早于 fw_unfreeze，KPP_HOME 前后确保 enable + xrefresh）
#   3. #535：三线 status.sh / watchdog.sh 对 KO3 max77796 (>=28 行 uevent) 安全 fallback 唤醒 healthd + ctl/batt 即时同步 + 充电 60s 周期
#   4. #536：三线 saver.sh 微信读书手机导入书（CB_* 裸 ID、无扩展名 JPEG、混合 WebP 过滤）锁屏封面兜底
set -u
cd "$(dirname "$0")/.." || exit 2

fail=0
pass=0
ok()  { pass=$((pass + 1)); echo "PASS: $1"; }
bad() { fail=$((fail + 1)); echo "FAIL: $1${2:+ ($2)}"; }

need() {
    if grep -qE "$2" "$1"; then ok "$3"; else bad "$3" "$1 missing $2"; fi
}

S=android/packages/VeraHome/src/com/veradroid/home

# ---- 1. #523 / #524 / #534-1：VeraHome 面板与三点菜单静态检查 ----
need "$S/BlocksPanel.java" 'TapZones\.cover\("panel", true\)' "BlocksPanel.open masks TapZones"
need "$S/BlocksPanel.java" 'TapZones\.cover\("panel", false\)' "BlocksPanel.finish/destroy unmasks TapZones"
need "$S/BlocksPanel.java" 'Blocks\.fast\(c, true\)' "BlocksPanel navBtn disallows parent intercept"
need "$S/BlocksPanel.java" 'Blocks\.lp\(dp\(56\), dp\(52\)\)' "BlocksPanel +/- stepBox enlarged to 56x52dp"
need "$S/Panel.java" 'TYPE_SYSTEM_ALERT' "Panel.showSystemConfirm has TYPE_SYSTEM_ALERT fallback"
need "$S/Panel.java" 'TapZones\.cover\("dialog", true\)' "Panel.showSystemConfirm masks TapZones"
need "$S/Panel.java" 'w\.setWindowAnimations\(0\)' "Panel.showSystemConfirm disables animations"
need "$S/Panel.java" 'setMinimumWidth\(dp\(52\)\)' "Panel classic +/- button enlarged"

# VeraDialog: Window 属性（setWindowAnimations / setGravity / FLAG_DIM_BEHIND）必须在 d.show() 之前
vd_anim=$(grep -n 'w\.setWindowAnimations(0)' "$S/VeraDialog.java" | head -1 | cut -d: -f1)
vd_grav=$(grep -n 'w\.setGravity(Gravity\.TOP | Gravity\.END)' "$S/VeraDialog.java" | head -1 | cut -d: -f1)
vd_show=$(grep -n 'd\.show();' "$S/VeraDialog.java" | head -1 | cut -d: -f1)
if [ -n "$vd_anim" ] && [ -n "$vd_grav" ] && [ -n "$vd_show" ] && [ "$vd_anim" -lt "$vd_show" ] && [ "$vd_grav" -lt "$vd_show" ]; then
    ok "VeraDialog configures Window gravity/animations before d.show() (anim=$vd_anim grav=$vd_grav < show=$vd_show)"
else
    bad "VeraDialog Window config must precede d.show()" "anim=$vd_anim grav=$vd_grav show=$vd_show"
fi
need "$S/VeraDialog.java" 'HostLink\.epdHint\(600, 15\)' "VeraDialog dropdown sends epdHint on open/dismiss"

# ---- 2. 三线 POSIX sh 语法检查 ----
for L in pw6 k49 legacy; do
    for f in framework.sh status.sh watchdog.sh saver.sh; do
        if sh -n "host/$L/boot/lib/$f" 2>/dev/null; then
            ok "$L/$f sh -n"
        else
            bad "$L/$f sh -n"
        fi
    done
done

# ---- 3. #512 / #513：三线 framework.sh pillow 状态栏恢复时序 ----
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

for L in pw6 k49 legacy; do
    fw="host/$L/boot/lib/framework.sh"
    l_pil=$(grep -n '^    fw_pillow_enable$' "$fw" | head -1 | cut -d: -f1)
    l_unf=$(grep -n '^    fw_unfreeze$' "$fw" | head -1 | cut -d: -f1)
    if [ -n "$l_pil" ] && [ -n "$l_unf" ] && [ "$l_pil" -lt "$l_unf" ]; then
        ok "$L framework_start runs fw_pillow_enable ($l_pil) before fw_unfreeze ($l_unf)"
    else
        bad "$L framework_start order" "fw_pillow_enable=$l_pil fw_unfreeze=$l_unf"
    fi

    # 运行时行为验证：pillow 前两次 probe 未就绪、第一次 enable 失败重试成功 + kindle_home 前后 enable + xrefresh
    log="$TMP/fw-$L.log"
    mbin="$TMP/bin-$L"
    mkdir -p "$mbin"
    : > "$log"
    echo 0 > "$TMP/p-$L.cnt"
    echo 0 > "$TMP/e-$L.cnt"
    cat > "$mbin/lipc-probe" <<EOF
#!/bin/sh
if [ "\$1" = com.lab126.pillow ]; then
    c=\$(cat "$TMP/p-$L.cnt"); c=\$((c + 1)); echo "\$c" > "$TMP/p-$L.cnt"
    echo "probe:\$1:\$c" >> "$log"
    [ "\$c" -ge 3 ] && { echo go; exit 0; }
    exit 1
fi
echo "probe:\$1" >> "$log"
echo go; exit 0
EOF
    cat > "$mbin/lipc-set-prop" <<EOF
#!/bin/sh
if [ "\$1" = com.lab126.pillow ] && [ "\$2" = disableEnablePillow ]; then
    c=\$(cat "$TMP/e-$L.cnt"); c=\$((c + 1)); echo "\$c" > "$TMP/e-$L.cnt"
    echo "set:\$1:\$2:\$3:\$c" >> "$log"
    [ "\$c" -eq 1 ] && exit 1
    exit 0
fi
echo "set:\$1:\$2:\$3" >> "$log"
exit 0
EOF
    cat > "$mbin/lipc-get-prop" <<EOF
#!/bin/sh
echo 1
EOF
    cat > "$mbin/xrefresh" <<EOF
#!/bin/sh
echo "xrefresh" >> "$log"
EOF
    cat > "$mbin/usleep" <<'EOF'
#!/bin/sh
exit 0
EOF
    cat > "$mbin/sleep" <<'EOF'
#!/bin/sh
exit 0
EOF
    chmod +x "$mbin"/*

    PATH="$mbin:$PATH" sh -c '
        W="$1"; SYS="$1"; FWD="$1/fw"; LOG="$2"
        mkdir -p "$FWD"
        t() { echo "$*" >> "$LOG"; }
        perf_mark() { :; }
        . "$3"
        FW_PILLOW_PROBES=5
        fw_pillow_enable
        NOFW=
        kindle_home
    ' _ "$TMP" "$log" "$fw"

    if grep -q 'probe:com\.lab126\.pillow:3' "$log" \
        && grep -q 'set:com\.lab126\.pillow:disableEnablePillow:enable:2' "$log" \
        && grep -q 'set:com\.lab126\.pillow:disableEnablePillow:enable:3' "$log" \
        && grep -q 'set:com\.lab126\.pillow:disableEnablePillow:enable:4' "$log" \
        && grep -q '^xrefresh$' "$log"; then
        ok "$L fw_pillow_enable retry + kindle_home enable/xrefresh"
    else
        bad "$L fw_pillow_enable/kindle_home behavior" "$(tr '\n' ';' < "$log")"
    fi
done

# ---- 4. #535：三线 status.sh / watchdog.sh 对 KO3 max77796 安全 fallback + ctl/batt 即时同步 + 充电 60s 周期 ----
for L in pw6 k49 legacy; do
    td="$TMP/bat-$L"
    mkdir -p "$td/psy/max77796-battery" "$td/psy/max77796-charger" "$td/x/ctl" "$td/w/psy/max77796-battery" "$td/sys"
    echo "Battery" > "$td/psy/max77796-battery/type"
    echo "35" > "$td/psy/max77796-battery/capacity"
    echo "Charging" > "$td/psy/max77796-battery/status"
    # 生成 31 行 uevent 模拟 KO3 max77796-battery
    awk 'BEGIN { for (i=1; i<=31; i++) print "POWER_SUPPLY_PROP_" i "=1" }' > "$td/psy/max77796-battery/uevent"

    echo "USB" > "$td/psy/max77796-charger/type"
    echo "1" > "$td/psy/max77796-charger/online"
    awk 'BEGIN { for (i=1; i<=6; i++) print "POWER_SUPPLY_USB_" i "=1" }' > "$td/psy/max77796-charger/uevent"

    echo "Battery max77796-battery capacity" > "$td/w/psy/list"
    echo "35" > "$td/w/psy/max77796-battery/capacity"
    echo "oa3" > "$td/sys/model"
    echo "200.00 0.00" > "$td/uptime"

    mbin="$td/bin"
    mkdir -p "$mbin"
    cat > "$mbin/lipc-get-prop" <<'EOF'
#!/bin/sh
case "$2" in
    battLevel) echo 95 ;;
    isCharging) echo 1 ;;
esac
EOF
    chmod +x "$mbin/lipc-get-prop"

    PATH="$mbin:$PATH" sh -c '
        W="$1/w"; X="$1/x"; SYS="$1/sys"
        BAT_PS_DIR="$1/psy"; BAT_UPTIME="$1/uptime"
        . "$2"
        . "$3"
        status_bat_poke
        # 模拟看门狗：首次 200s 记录充电=1，之后 270s (+70s >= 60s 充电周期但 < 180s 默认周期) 应触发第二次
        BAT_POKE_T=0
        bat_poke_tick
        echo "270.00 0.00" > "$BAT_UPTIME"
        bat_poke_tick
        echo "T=$BAT_POKE_T CHG=$BAT_POKE_LAST_CHG" > "$1/wd.out"
    ' _ "$td" "host/$L/boot/lib/status.sh" "host/$L/boot/lib/watchdog.sh"

    bat_uev=$(cat "$td/psy/max77796-battery/uevent")
    chg_uev=$(cat "$td/psy/max77796-charger/uevent")
    ctl_bat=$(cat "$td/x/ctl/batt" 2>/dev/null)
    mir_cap=$(cat "$td/w/psy/max77796-battery/capacity" 2>/dev/null)
    wd_out=$(cat "$td/wd.out" 2>/dev/null)

    if [ "$(printf '%s\n' "$bat_uev" | wc -l | tr -d ' ')" = 31 ] \
        && [ "$chg_uev" = "change" ] \
        && printf '%s\n' "$ctl_bat" | grep -qx 'battery=95' \
        && printf '%s\n' "$ctl_bat" | grep -qx 'charging=1' \
        && [ "$mir_cap" = "95" ] \
        && [ "$wd_out" = "T=270 CHG=1" ]; then
        ok "$L max77796 safe USB fallback + ctl/batt=95 + mirror=95 + 60s charging tick"
    else
        bad "$L battery sync" "chg_uev=$chg_uev ctl=$(printf '%s' "$ctl_bat" | tr '\n' ',') mir=$mir_cap wd=$wd_out"
    fi
done

# ---- 5. #536：三线 saver.sh 微信读书手机导入书（CB_* 裸 ID、无扩展名 JPEG、混合 WebP）锁屏封面兜底 ----
for L in pw6 k49 legacy; do
    cd_dir="$TMP/cov-$L"
    mkdir -p "$cd_dir/root/data/data/com.tencent.weread.eink/shared_prefs" \
             "$cd_dir/root/data/data/com.tencent.weread.eink/cache/book_cover"
    cat > "$cd_dir/root/data/data/com.tencent.weread.eink/shared_prefs/weread.xml" <<'EOF'
<map>
  <string name="Reading_book_id">CB_987654321</string>
</map>
EOF
    # 造一个 WebP 干扰文件（相同 bookid）
    printf 'RIFF\020\000\000\000WEBPVP8 ' > "$cd_dir/root/data/data/com.tencent.weread.eink/cache/book_cover/CB_987654321_thumb"
    dd if=/dev/zero bs=1 count=4096 >> "$cd_dir/root/data/data/com.tencent.weread.eink/cache/book_cover/CB_987654321_thumb" 2>/dev/null
    # 造一个无扩展名、用裸 ID (去掉 CB_) 命名的合法 JPEG 文件（FFD8FF ... FFD9，>= 2048B）
    jpg="$cd_dir/root/data/data/com.tencent.weread.eink/cache/book_cover/cover_987654321"
    printf '\377\330\377\340\000\020JFIF\000\001\001\000\000\001\000\001\000\000' > "$jpg"
    dd if=/dev/zero bs=1 count=3000 >> "$jpg" 2>/dev/null
    printf '\377\331' >> "$jpg"

    out="$cd_dir/drawn.txt"
    : > "$out"
    sh -c '
        SYS="$1/root"; VD="$1"; W="$1"; OUT="$2"
        t() { :; }
        saver_draw() { echo "$1" > "$OUT"; return 0; }
        . "$3"
        saver_cover_fallback "$1/root" "$1/root" "no cover for current bookid=CB_987654321 (root=$1/root webp_hit=1)"
    ' _ "$cd_dir" "$out" "host/$L/boot/lib/saver.sh"
    rc=$?
    drawn=$(cat "$out" 2>/dev/null)
    if [ "$rc" = 0 ] && [ "$drawn" = "$jpg" ]; then
        ok "$L saver_cover_fallback matched bare CB_ id extensionless JPEG & skipped WebP"
    else
        bad "$L saver_cover_fallback" "rc=$rc drawn=$drawn want=$jpg"
    fi
done

echo "--- day13-panel-fw-test: pass=$pass fail=$fail ---"
exit "$fail"
