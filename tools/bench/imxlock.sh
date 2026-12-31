#!/bin/sh
# imxlock.sh <binary> <label> : A/B of the bridge's i.MX waiter (perf/touch). Runs ON the device (legacy / i.MX host) as root,
# fed through ssh stdin with the binary already at /dev/shm/epdswap/<binary>. Restarts ONLY the bridge with that binary
# and its current command line, turns the timing log on, injects the same touch workload (VeraHome settings: list page jumps
# up / down and taps on the category tabs), then prints how many refreshes blocked the main loop in SEND_UPDATE.
# The original binary is never replaced: the bridge is started from /dev/shm; run "imxlock.sh orig" to go back.
W=/dev/shm/veradroid; X=$W/kfb; VD=/mnt/base-us/veradroid
B=$1; L=${2:-$1}
old=$(cat $W/epd.pid); cmd=$(tr '\0' ' ' < /proc/$old/cmdline)
case "$cmd" in *\ run\ */kfb/fb\ *) ;; *) echo "no bridge: $cmd"; exit 1 ;; esac
[ -f $W/epd.cmdline0 ] || echo "$cmd" > $W/epd.cmdline0
cmd=$(cat $W/epd.cmdline0)
if [ "$B" != orig ]; then cmd=$(echo "$cmd" | sed "s#^[^ ]*veradroid-epd#/dev/shm/epdswap/$B#"); fi
kill $old; i=0; while kill -0 $old 2>/dev/null && [ $i -lt 30 ]; do usleep 100000; i=$((i+1)); done
setsid sh -c "$cmd > $W/epd.log.$L 2>&1 & echo \$! > $W/epd.pid" </dev/null >/dev/null 2>&1
sleep 2; touch $X/ctl/timing
( . $VD/boot/lib/common.sh >/dev/null 2>&1; . $VD/boot/lib/settings.sh >/dev/null 2>&1; settings_load >/dev/null 2>&1
  epd_send SET $KFB_CONTRAST $KFB_DITHER $KFB_FLASH $KFB_INVERT $KFB_MODE $KFB_SETTLE ${KFB_LIGHTF:-0} ${KFB_DARKEN:-0}
  epd_send HOLD ${KFB_HOLD:-70} ) 2>/dev/null
echo REDRAW > $X/epd.fifo; sleep 3
[ "$B" = orig ] && { rm -f $X/ctl/timing; echo "back to the original bridge"; exit 0; }
wd=$(cat /sys/class/graphics/fb0/virtual_size 2>/dev/null | cut -d, -f1); wd=${wd:-1072}; ht=1448
sh $VD/boot/ashell.sh am start -n com.veradroid.home/.SettingsActivity >/dev/null 2>&1; sleep 4
# a page jump in the settings list (PageScrollView), the next one 0.5 s later, then back up; a tap on a category tab between
for k in 1 2 3 4; do
    echo "swipe $((wd / 2)) $((ht * 7 / 10)) $((wd / 2)) $((ht * 3 / 10)) 200 25" > $W/inject; sleep 0.5
    echo "swipe $((wd / 2)) $((ht * 3 / 10)) $((wd / 2)) $((ht * 7 / 10)) 200 25" > $W/inject; sleep 0.8
    echo "tap $((wd * (2 * k - 1) / 10)) $((ht * 12 / 100))" > $W/inject; sleep 1.0
done
sh $VD/boot/ashell.sh input keyevent 4 >/dev/null 2>&1; sleep 2
echo STATS > $X/epd.fifo; sleep 1
rm -f $X/ctl/timing
awk -v L=$L '/ epd: [0-9]+x[0-9]+\+[0-9]+\+[0-9]+ mode=.*\([0-9]+ ms\)/ { d = $0; sub(/.*\(/, "", d); sub(/ ms\).*/, "", d); n++; if (d + 0 >= 50) { b++; s += d } }
     / epd: got (P|Y)/ { g++ }
     END { printf "%s: frames %d, refreshes %d, blocked >=50ms %d (%.0f%%), blocked total %d ms\n", L, g, n, b, n ? 100 * b / n : 0, s }' $W/epd.log.$L
grep -a "imx wait" $W/epd.log.$L | tail -1
