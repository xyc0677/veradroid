#!/bin/sh
# 两个 KUAL 插件包和四个入口包要和源文件一致（tools/kual/build-kual-zips.py 打包）：veradroid-kual.zip 曾经停在 11-29，
# 缺“回到上一版”，publish-static.sh 的逐文件核对会拦住发版；管理器插件以前是手工打包的。
cd "$(dirname "$0")/.." || exit 2
fail=0
python3 tools/kual/build-kual-zips.py --check || fail=1
for d in host/pw6/kual host/legacy/kual; do
    diff -rq host/k49/kual "$d" >/dev/null || { echo "FAIL $d differs from host/k49/kual (the zip is built from k49)"; fail=1; }
done
for f in host/k49/kual/*.sh host/manager/kual/veradroid-manager/bin/*.sh host/manager/veradroid-manager.sh; do sh -n "$f" || { echo "FAIL sh -n $f"; fail=1; }; done
# 后台起进程都要有“没有 setsid”的退路（老固件的 busybox）
for f in host/k49/kual/*.sh; do
    grep -q 'setsid' "$f" || continue
    grep -q 'command -v setsid' "$f" || { echo "FAIL $f uses setsid without checking it exists"; fail=1; }
done
[ "$fail" = 0 ] && echo "PASS kual-zip-test"
exit "$fail"
