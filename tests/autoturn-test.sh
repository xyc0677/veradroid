#!/bin/sh
# 自动翻页（对标清单）：阅读器接线、宿主防屏保命令到点 / 冻结自动恢复、三线一致
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
J=android/packages/VeraHome/src/com/veradroid/home/ReaderActivity.java
grep -q 'HostLink.cmd("autoturn 1")' $J && grep -q 'HostLink.cmd("autoturn 0")' $J && ok "reader tells the host on / off" || bad "reader does not send autoturn"
grep -q 'autoTurnSec > 0 && e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) stopAutoTurn' $J && ok "a touch stops it" || bad "touch does not stop it"
sed -n '/protected void onPause() {/,/^    }/p' $J | grep -q 'stopAutoTurn(null)' && ok "leaving the reader stops it" || bad "onPause does not stop it"
grep -q 'AUTO_TURN_MAX_MS = 2 \* 60 \* 60 \* 1000L' $J && ok "2 hour limit" || bad "no upper limit"
for l in pw6 k49 legacy; do
    C=host/$l/boot/lib/cmd.sh; Wd=host/$l/boot/lib/watchdog.sh
    grep -q '^        autoturn) numeric "\$a" && autoturn_set "\$a" ;;' $C || bad "$l: no autoturn command"
    grep -q 'autoturn_tick' $Wd || bad "$l: watchdog does not call autoturn_tick"
    T=$(mktemp -d); mkdir -p $T/w; : > $T/calls
    { echo 't() { :; }'; echo "vd_timeout() { shift; echo \"\$*\" >> $T/calls; }"; sed -n '/^autoturn_set() {/,/^}/p;/^autoturn_tick() {/,/^}/p' $C; } > $T/f.sh
    run() { W=$T/w AUTOTURN_MAX_S=$2 sh -c ". $T/f.sh; $1"; }
    run "autoturn_set 1" 900; [ -f $T/w/autoturn ] && grep -q 'preventScreenSaver 1' $T/calls && ok "$l: on holds the screen saver off" || bad "$l: on"
    : > $T/calls; run "autoturn_set 1" 900; grep -q preventScreenSaver $T/calls && bad "$l: renewing sets the property again"
    run "autoturn_tick" 900; [ -f $T/w/autoturn ] && ok "$l: within the limit it stays on" || bad "$l: tick turned it off too early"
    : > $T/calls; echo 1000 > $T/w/autoturn; run "autoturn_tick" 900
    [ ! -f $T/w/autoturn ] && grep -q 'preventScreenSaver 0' $T/calls && ok "$l: not renewed in time: screen saver allowed again" || bad "$l: timeout does not restore"
    run "autoturn_set 1" 900; : > $T/w/frozen; : > $T/calls; run "autoturn_tick" 900
    [ ! -f $T/w/autoturn ] && grep -q 'preventScreenSaver 0' $T/calls && ok "$l: frozen: restored" || bad "$l: frozen does not restore"
    : > $T/calls; run "autoturn_set 0" 900; grep -q preventScreenSaver $T/calls && bad "$l: off when not on touches the property"
    # 开之前“不息屏”已经是 1（别处设的）：关的时候不清掉；开之前是 0：关的时候写回 0
    rm -rf $T/w; mkdir -p $T/w; : > $T/calls
    { echo 't() { :; }'; echo "vd_timeout() { shift; echo \"\$*\" >> $T/calls; case \"\$*\" in *lipc-get-prop*) echo \$PREV ;; esac; }"; sed -n '/^autoturn_set() {/,/^}/p;/^autoturn_tick() {/,/^}/p' $C; } > $T/f.sh
    PREV=1 W=$T/w sh -c ". $T/f.sh; autoturn_set 1"; [ -f $T/w/autoturn.prev ] || bad "$l: prior value 1 not remembered"
    : > $T/calls; PREV=1 W=$T/w sh -c ". $T/f.sh; autoturn_set 0"
    [ ! -f $T/w/autoturn ] && [ ! -f $T/w/autoturn.prev ] && ! grep -q 'preventScreenSaver 0' $T/calls && ok "$l: screen saver was already held off before: left as it was" || bad "$l: off clears someone else's hold"
    PREV=0 W=$T/w sh -c ". $T/f.sh; autoturn_set 1"; [ ! -f $T/w/autoturn.prev ] || bad "$l: prior value 0 remembered as 1"
    : > $T/calls; PREV=0 W=$T/w sh -c ". $T/f.sh; autoturn_set 0"; grep -q 'preventScreenSaver 0' $T/calls && ok "$l: was 0 before: set back to 0" || bad "$l: not restored to 0"
    rm -rf $T
done
grep -q 'if (chromeVisible) toggleChrome();' $J && ok "reader hides its menu when auto turn starts" || bad "menu stays over the page"
[ $fail = 0 ] && echo "autoturn-test: PASS" || { echo "autoturn-test: FAIL"; exit 1; }
