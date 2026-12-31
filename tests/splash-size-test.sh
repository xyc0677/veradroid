#!/bin/sh
# splash 的第二个参数是字号（像素）。走查 12-24：rollback.sh 写成 5（当成秒数），“正在回到上一版”的字只有 5 像素、屏幕看着全白；
# media.sh 把进度换算成 20–80 传进去，整理文件时字越变越大。三条线都查：写死的字号不小于 20，整理文件的提示用固定字号。
R=$(cd "$(dirname "$0")/.." && pwd); fail=0
for l in pw6 k49 legacy; do
    d=$R/host/$l/boot
    bad=$(grep -n 'splash "' $d/*.sh $d/lib/*.sh 2>/dev/null | grep -v '/splash.sh:' | grep -E '"\)?" ([0-9]|1[0-9])( |$|;)' | head -3)
    [ -z "$bad" ] && echo "ok   $l: no splash call with a font size under 20" || { echo "FAIL $l: splash with a tiny font size:"; echo "$bad" | cut -c1-170; fail=1; }
    grep -q 'vm_pc=\$((20 + 60' $d/lib/media.sh && { echo "FAIL $l: media.sh still turns the progress into a font size"; fail=1; } || echo "ok   $l: media.sh uses a fixed font size"
    n=$(grep -c 'に戻しています…")" 36$\|…")" 36$' $d/lib/rollback.sh)
    [ "$n" -ge 2 ] && echo "ok   $l: both rollback notices use size 36" || { echo "FAIL $l: rollback notices ($n with size 36)"; fail=1; }
done
[ $fail = 0 ] && echo "splash-size-test: ok" || echo "splash-size-test: FAILED"
exit $fail
