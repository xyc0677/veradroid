#!/bin/sh
# 用户选的 KINDLE_UI=freeze / keep：低内存机型上书库程序不停；前台应用反复 ANR 自动退回自动选法；重新选一次清标记（三条线）
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
for h in pw6 k49 legacy; do
    B=host/$h/boot/lib
    T=$(mktemp -d); mkdir -p $T/sys/data/system/dropbox $T/fwd
    { echo 't() { :; }'; grep -E '^(fis|rd)\(\) \{' $B/memkeep.sh; sed -n '/^kui_park_ok() {/,/^}/p;/^kindle_ui_mode() {/,/^}/p' $B/settings.sh; sed -n '/^kui_fast_watch() {/,/^}/p' $B/memkeep.sh; } > $T/f.sh
    mode() { SYS=$T/sys KINDLE_UI=$1 LOW=$2 KUI_CG_ROOT=$T/nocg sh -c "lowmem() { return \$LOW; }; . $T/f.sh; kindle_ui_mode" 2>/dev/null; }
    [ "$(mode freeze 0)" = freeze ] && ok "$h: low memory, user picked freeze: honoured" || bad "$h: freeze not honoured: $(mode freeze 0)"
    d0=$(mode auto 0)
    : > $T/sys/kui-fast.bad
    [ "$(mode freeze 0)" = "$d0" ] && ok "$h: marked as too heavy: back to the automatic choice ($d0)" || bad "$h: bad mark ignored: $(mode freeze 0)"
    [ "$(mode keep 1)" = keep ] && ok "$h: not a low-memory device: the mark does not apply" || bad "$h: mark applied on a big device"
    rm -f $T/sys/kui-fast.bad
    watch() { SYS=$T/sys FWD=$T/fwd KINDLE_UI=$1 sh -c "lowmem() { return 0; }; . $T/f.sh; kui_fast_watch" 2>/dev/null; }
    echo freeze > $T/fwd/mode; sleep 1
    : > "$T/sys/data/system/dropbox/data_app_anr@1.txt"; watch freeze
    [ -f $T/sys/kui-fast.bad ] && bad "$h: one ANR already marks the device" || ok "$h: one ANR: nothing yet"
    : > "$T/sys/data/system/dropbox/data_app_anr@2.txt"; watch freeze
    [ -f $T/sys/kui-fast.bad ] && ok "$h: two ANRs: marked" || bad "$h: two ANRs did not mark"
    rm -f $T/sys/kui-fast.bad; watch auto
    [ -f $T/sys/kui-fast.bad ] && bad "$h: marks even when the user did not pick it" || ok "$h: automatic setting: never marks"
    rm -rf $T
    grep -q '\[ "\$_fw_fast" = 0 \]' $B/framework.sh && ok "$h: library app kept when the user picked freeze / keep" || bad "$h: library app still stopped"
    grep -q "KINDLE_UI=' \"\$sfile.upd\" 2>/dev/null && rm -f \"\$SYS/kui-fast.bad\"" $B/settings.sh && ok "$h: picking again clears the mark" || bad "$h: mark never cleared"
    grep -q 'kui_fast_watch' $B/watchdog.sh && ok "$h: watchdog calls the check" || bad "$h: watchdog does not call it"
done
[ $fail = 0 ] && echo "kui-fast-test: PASS" || { echo "kui-fast-test: FAIL"; exit 1; }
