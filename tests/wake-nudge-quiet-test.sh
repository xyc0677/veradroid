#!/bin/sh
# 解锁后“碰一下”前台应用（ctl/woke，#322）：等手停下来再碰，透明页不算换了前台（#830）
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok: $1"; }; bad() { echo "FAIL: $1"; fail=1; }
D=$(mktemp -d); trap 'rm -rf "$D"' EXIT; mkdir -p $D/w $D/x/ctl
for v in pw6 k49 legacy; do
    S=host/$v/boot/lib/sleep.sh
    sed -n '/^wake_hands_off() {/,/^}/p' $S > $D/fn.sh
    W=$D/w; X=$D/x; . $D/fn.sh
    rm -f $W/lastinput $X/lasttouch; wake_hands_off && ok "$v 没碰过：可以" || bad "$v 没碰过却在等"
    : > $X/lasttouch; wake_hands_off && bad "$v 刚点过还去碰" || ok "$v 刚点过：等"
    touch -d "@$(($(date +%s) - 6))" $X/lasttouch; wake_hands_off && ok "$v 停了 6 秒：可以" || bad "$v 停了 6 秒还在等"
    touch -d "@$(($(date +%s) + 9999))" $X/lasttouch; wake_hands_off && ok "$v 时间往回调过：不死等" || bad "$v 时间往回调后一直等"
    # 整段跑一遍：一直在点就放弃，停下来才写 woke
    sed -n '/^        ( \[ "\$_wk_d_woke" -gt 0 \]/,/^        ) <\/dev\/null/p' $S > $D/blk.sh
    grep -q wake_hands_off $D/blk.sh || { bad "$v 没接上"; continue; }
    cat > $D/run.sh <<X
W=$D/w; X=$D/x; _wk_d_woke=0; _wk_gen=1; sleep() { n=\$((\${n:-0} + 1)); [ \$n -ge \$STOP ] && touch -d @1000 $D/x/lasttouch; return 0; }
sleep_wake_still_active() { return 0; }
. $D/fn.sh
. $D/blk.sh
wait
X
    echo $(($(date +%s) - 600)) > $D/w/saver.t0
    rm -f $D/x/ctl/woke; : > $D/x/lasttouch; STOP=5 bash $D/run.sh; [ "$(cat $D/x/ctl/woke 2>/dev/null)" = 10 ] && ok "$v 手停了就告诉桌面" || bad "$v 手停了没告诉"
    rm -f $D/x/ctl/woke; touch -d "@$(($(date +%s) + 0))" $D/x/lasttouch; sed -i 's/^\. .*fn.sh$/&\nwake_hands_off() { return 1; }/' $D/run.sh; STOP=999 bash $D/run.sh; [ -e $D/x/ctl/woke ] && bad "$v 一直在点还是碰了" || ok "$v 一直在点：这次不碰"
done
J=android/packages/VeraHome/src/com/veradroid/home/HostService.java
awk '/private void writeForeground\(\)/{f=1} f&&/endsWith\("\.ResumeNudgeActivity"\)\) return;/{n=NR} f&&/lastFgAct = pkg/{l=NR; exit} END{exit !(n&&l&&n<l)}' $J && ok "透明页不算换了前台" || bad "透明页还会当成回到桌面"
exit $fail
