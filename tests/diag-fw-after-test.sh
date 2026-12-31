#!/bin/sh
# 诊断包要带上回 Kindle 后那批事的日志 fw-after.log（#619：书库活封面那一步的结果以前在诊断包里看不到）。
# 三条线的 watchdog.sh 都要采集，且只取末尾一段（文件在内存盘里一直追加）。
cd "$(dirname "$0")/.." || exit 1
fail=0
for l in pw6 k49 legacy; do
    f=host/$l/boot/lib/watchdog.sh
    n=$(grep -c 'tail -c 16384 \$W/fw-after.log > \$d/fw-after.log' "$f")
    [ "$n" = 1 ] || { echo "FAIL: $f 没有采集 fw-after.log（$n 处）"; fail=1; }
    # 写这份日志的地方还在（framework.sh 回 Kindle 后的子进程里重定义的 t）
    grep -q '>> "\$W/fw-after.log"' host/$l/boot/lib/framework.sh || { echo "FAIL: host/$l/boot/lib/framework.sh 不再写 fw-after.log，采集处要跟着改"; fail=1; }
    sh -n "$f" || { echo "FAIL: $f 语法错误"; fail=1; }
done
[ "$fail" = 0 ] && echo "diag-fw-after-test: PASS"
exit $fail
