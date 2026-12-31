#!/bin/sh
# 安装器取剩余空间：“df 的第 2 行第 4 列”这种写法必须带 -P。busybox df 遇到长设备名会把一行折成两行，第 2 行就只有
# 设备名，取到的是空：剩余空间按 0 算，误报“空间不够”拒绝安装（多语言支线 12-24 读代码发现；管理脚本早就用 -kP）。
# 三代固件的 BusyBox（1.28.3 / 1.34.1）上核对过：df -mP 和 df -m 的数值相同（表头是 1048576-blocks）。
R=$(cd "$(dirname "$0")/.." && pwd); fail=0
for f in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    bad=$(grep -n "df -[mk] .*awk 'NR *== *2" "$R/$f" | head -3)
    if [ -n "$bad" ]; then echo "FAIL $f: df without -P read by row 2:"; echo "$bad" | cut -c1-160; fail=1; else echo "ok   $f: every row-2 read of df uses -P"; fi
    n=$(grep -c "df -[mk]P .*awk 'NR==2{print \$4}'" "$R/$f")
    [ "$n" -ge 10 ] && echo "ok   $f: $n reads with -P" || { echo "FAIL $f: only $n reads with -P (the pattern changed?)"; fail=1; }
done
# 折行的样子：第 2 行只有设备名。带 -P 的输出不折行；这里用假的 df 确认 awk 取法在不折行时拿得到数
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
printf '%s\n' 'Filesystem           1048576-blocks Used Available Capacity Mounted on' '/dev/mapper/a-very-long-device-name-0p4      4283       757      3160  19% /mnt/base-us' > $T/p.txt
printf '%s\n' 'Filesystem           1M-blocks      Used Available Use%% Mounted on' '/dev/mapper/a-very-long-device-name-0p4' '                          4283       757      3160  19% /mnt/base-us' > $T/w.txt
[ "$(awk 'NR==2{print $4}' $T/p.txt)" = 3160 ] && echo "ok   -P style line: 3160" || { echo "FAIL -P style line not parsed"; fail=1; }
[ "$(awk 'NR==2{print $4}' $T/w.txt)" = "" ] && echo "ok   (a wrapped line would have given nothing: that is the bug this guards against)" || true
[ $fail = 0 ] && echo "df-posix-test: ok" || echo "df-posix-test: FAILED"
exit $fail
