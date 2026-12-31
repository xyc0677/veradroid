#!/bin/sh
# 停止时要清掉的记号：老机型以前漏了 ss.pid，下一次开机把上一次的进程号当成“system_server 重启了”，多做四遍内存门槛、编译多等两分钟
cd "$(dirname "$0")/.." || exit 1
fail=0
for a in pw6 k49 legacy; do for k in ss.pid idlefz compile.manual aot.out booted saver_nofreeze compile.saver; do
    if grep -E '^ *rm -r?f ' host/$a/boot/stop.sh | grep -qE "\\\$W/$k( |\$)"; then echo "ok: $a 清 $k"; else echo "FAIL: $a 停止时没清 $k"; fail=1; fi
done; done
exit $fail
