#!/bin/sh
# Unit tests for TOPIC #83 across pw6/k49/legacy
set -e
cd "$(dirname "$0")/.." || exit 2

T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT

if stat -c %Y / >/dev/null 2>&1; then STATW=; else STATW=1; fi

mkdir -p "$T/bin"
cat > "$T/bin/lipc-get-prop" <<'EOF'
#!/bin/sh
case "$2" in
    isScreenSaver) cat "$TT/is_ss" 2>/dev/null || exit 1 ;;
    flIntensity)   cat "$TT/fl" 2>/dev/null || exit 1 ;;
    screenSaverTimeout) echo 60 ;;
esac
EOF
cat > "$T/bin/lipc-set-prop" <<'EOF'
#!/bin/sh
echo "$*" >> "$TT/lipc.set"
EOF
chmod +x "$T/bin/lipc-get-prop" "$T/bin/lipc-set-prop"

for L in host/pw6/boot host/k49/boot host/legacy/boot; do
    sh -n "$L/lib/sleep.sh"
    run() {
        rm -rf "$T/w" "$T/x" "$T/lipc.set" "$T/is_ss" "$T/fl"
        mkdir -p "$T/w" "$T/x"
        TT="$T" PATH="$T/bin:$PATH" W="$T/w" X="$T/x" STATW="$STATW" L="$L" sh -c '
            [ -n "$STATW" ] && stat() { shift 2; /usr/bin/stat -f %m "$1"; }
            t() { :; }; sleep_plog() { :; }; vd_timeout() { shift; "$@"; }
            bat_charging() { return 0; }
            alive() { [ -f "$1" ] && [ "$(cat "$1" 2>/dev/null)" = "ALIVE" ]; }
            pidof() { return 1; }
            . "$L/lib/sleep.sh"
            '"$*"
    }
    [ "$(run 'touch $W/wake.t; perl -e "utime time-900,time-900,\$ARGV[0]" $W/wake.t; sleep_charge_idle_tick; [ -s "$TT/lipc.set" ] && echo FIRED || echo SKIP')" = SKIP ] || { echo "FAIL ($L): case 1"; exit 1; }
    # 2：最近有大面积的帧（$W/epd.big，翻页延迟统计碰的）→ 不触发
    [ "$(run 'echo ALIVE > $W/input.pid; touch $W/wake.t $W/epd.big; perl -e "utime time-900,time-900,\$ARGV[0]" $W/wake.t; sleep_charge_idle_tick; [ -s "$TT/lipc.set" ] && echo FIRED || echo SKIP')" = SKIP ] || { echo "FAIL ($L): case 2"; exit 1; }
    # 2b：只有 epd.log 是新的（桌面 / 角落时钟每分钟重画一小块）→ 不算有人在用，触发（走查 12-25：停在桌面上充电永远进不了屏保）
    [ "$(run 'echo ALIVE > $W/input.pid; touch $W/wake.t $W/epd.log; perl -e "utime time-900,time-900,\$ARGV[0]" $W/wake.t; sleep_charge_idle_tick; grep -q powerButton "$TT/lipc.set" && echo FIRED || echo SKIP')" = FIRED ] || { echo "FAIL ($L): case 2b"; exit 1; }
    # 2c：统计关着（TURNLAT=0）→ 照旧看 epd.log
    [ "$(run 'TURNLAT=0; echo ALIVE > $W/input.pid; touch $W/wake.t $W/epd.log; perl -e "utime time-900,time-900,\$ARGV[0]" $W/wake.t; sleep_charge_idle_tick; [ -s "$TT/lipc.set" ] && echo FIRED || echo SKIP')" = SKIP ] || { echo "FAIL ($L): case 2c"; exit 1; }
    # 2d：要触发了，但统计还没看最近这一分钟：先跑一次 turnlat_tick，发现有大面积的帧 → 不触发
    [ "$(run 'turnlat_tick() { touch $W/epd.big; }; echo ALIVE > $W/input.pid; touch $W/wake.t; perl -e "utime time-900,time-900,\$ARGV[0]" $W/wake.t; sleep_charge_idle_tick; [ -s "$TT/lipc.set" ] && echo FIRED || echo SKIP')" = SKIP ] || { echo "FAIL ($L): case 2d"; exit 1; }
    [ "$(run 'echo saver > $W/sleep.cur; echo 8 > $TT/fl; sleep_charging_state')" = active ] || { echo "FAIL ($L): case 4"; exit 1; }
    [ "$(run 'echo saver > $W/sleep.cur; echo 0 > $TT/fl; echo $(( $(date +%s) - 60 )) > $W/saver.t0; touch $X/lasttouch; sleep_charging_state')" = active ] || { echo "FAIL ($L): case 5"; exit 1; }
    [ "$(run 'echo saver > $W/sleep.cur; echo 0 > $TT/fl; echo $(( $(date +%s) + 10 )) > $W/saver.t0; touch $X/lasttouch; sleep_charging_state')" = saver ] || { echo "FAIL ($L): case 6"; exit 1; }
    [ "$(run 'echo saver > $W/sleep.cur; echo 0 > $TT/fl; sleep_charging_state active')" = active ] || { echo "FAIL ($L): case 7"; exit 1; }
    echo "ok $L"
done
echo "PASS sleep-charge-wake"
