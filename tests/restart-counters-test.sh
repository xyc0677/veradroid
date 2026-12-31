#!/bin/sh
# 看门狗“最多重启 N 次”的计数存在内存盘 $W 里，Kindle 不重启就一直在。每次启动 / 解冻都要清零，
# 否则累计用完上限以后那个辅助进程再也不会被拉起（#568：vdkaf 用完 5 次后电源键没反应）。
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
for h in pw6 k49 legacy; do
    V=host/$h/boot/veradroid.sh; Wd=host/$h/boot/lib/watchdog.sh
    # 看门狗里用到的每一个 *.restarts 计数，都必须出现在 veradroid.sh 的两处清零里（启动、解冻）
    for c in $(grep -o '\$W/[a-z]*\.restarts' $Wd | sort -u | sed 's/^\$W\///'); do
        n=$(grep -c "rm -f .*\\\$W/$c" $V)
        [ "$n" -ge 2 ] && ok "$h: $c reset on start and on thaw" || bad "$h: $c is never reset ($n places)"
    done
    sh -n $V || bad "$h: syntax"
    # 显示桥 / 触摸前端：10 分钟内最多 3 次，过了窗口又能重启（以前每次开机一共 3 次，用完以后屏幕永远不能点）
    T=$(mktemp -d); { sed -n '/^wd_restart_allow() {/,/^}/p' $Wd; cat <<'EOS'
o=; for up in 100 200 300 310 650 701 705 5000; do echo "$up.5 1" > $T/up; wd_restart_allow $T/x 3 600 && o="$o 1" || o="$o 0"; done; echo "$o"
EOS
    } > $T/t.sh
    r=$(T=$T WD_UPTIME=$T/up sh $T/t.sh); rm -rf "$T"
    [ "$r" = " 1 1 1 0 0 1 0 1" ] && ok "$h: restart budget is per 10 minutes" || bad "$h: restart budget:$r"
    for k in epd input; do grep -q "wd_restart_allow \"\$W/$k.restarts.ts\" 3 600" $Wd && ok "$h: $k uses it" || bad "$h: $k does not use it"; done
done
[ $fail = 0 ] && echo "restart-counters-test: PASS" || { echo "restart-counters-test: FAIL"; exit 1; }
