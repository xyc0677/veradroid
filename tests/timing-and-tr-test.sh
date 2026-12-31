#!/bin/sh
# Unit tests for timing.log cross-sleep switch outlier filtering & tr Broken pipe suppression
set -e
cd "$(dirname "$0")/.." || exit 2

T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT

for L in host/pw6/boot host/k49/boot host/legacy/boot; do
    sh -n "$L/lib/watchdog.sh" "$L/lib/sleep.sh" "$L/lib/memkeep.sh" "$L/lib/appslim.sh" "$L/lib/saver.sh" "$L/lib/webadmin.sh"
    grep -q 'rm -f \$W/tm\.pend' "$L/lib/sleep.sh" || { echo "FAIL ($L): sleep.sh saver does not clear tm.pend"; exit 1; }
    grep -q "tr -d '\\\\r' 2>/dev/null | grep -q" "$L/lib/memkeep.sh" || { echo "FAIL ($L): memkeep.sh tr not silenced"; exit 1; }
    grep -q "tr -d '\\\\r' 2>/dev/null | sed -n" "$L/lib/appslim.sh" || { echo "FAIL ($L): appslim.sh tr not silenced"; exit 1; }

    # Runtime test of tm_app_check: 935599ms cross-sleep switch dropped, 1200ms normal switch logged
    (
        W="$T/w-$L"; X="$W/kfb"; SYS="$T/sys-$L"
        mkdir -p "$W" "$X" "$SYS"
        touch "$W/booted"
        : > "$T/tm.out"
        . "$L/lib/watchdog.sh"
        TM_NOW=1050000
        tm_now() { TM_NOW=1050000; }
        tm_put() { echo "$1 $2 $3" >> "$T/tm.out"; }
        pidof() { return 0; }
        adb_sh_t() {
            cat <<'EOF'
1050.00 0.00
  Hist #0: ActivityRecord{aaa u0 com.tencent.weread.eink/.MainActivity t1}
    lastVisibleTime=-14s401ms nowVisible=true
  Hist #1: ActivityRecord{bbb u0 com.example.fast/.MainActivity t2}
    lastVisibleTime=-18s800ms nowVisible=true
1050.00 0.00
EOF
        }
        # 1050000 - 14401 = 1035599; T=100000 -> d=935599ms (>120000ms, must be filtered)
        # 1050000 - 18800 = 1031200; T=1030000 -> d=1200ms (must be logged)
        printf '100000 com.tencent.weread.eink switch\n1030000 com.example.fast switch\n' > "$W/tm.pend"
        tm_app_check
        grep -q 'com.tencent.weread.eink' "$T/tm.out" && { echo "FAIL ($L): cross-sleep 935599ms switch was not filtered"; exit 1; }
        grep -q '^switch 1200 com.example.fast ' "$T/tm.out" || { echo "FAIL ($L): normal 1200ms switch missing: $(cat "$T/tm.out")"; exit 1; }
    )
    echo "ok $L"
done
echo "PASS timing-and-tr"
