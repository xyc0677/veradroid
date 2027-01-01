#!/bin/sh
# 测试报告里的书库计数：首次开机核对过以后，用户自己删书不算失败
cd "$(dirname "$0")/.." || exit 1
D=$(mktemp -d); trap 'rm -rf "$D"' EXIT; fail=0; ok() { echo "ok: $1"; }; bad() { echo "FAIL: $1 -> $r"; fail=1; }
sed -n '/^            if \[ "\$dm" = 0 \]; then echo "\[PASS\] 书库文件/,/^            else echo "\[FAIL\] 书库文件/p' host/legacy/boot/lib/tester.sh > $D/b.sh
grep -q '; fi$' $D/b.sh || echo fi >> $D/b.sh; [ "$(wc -l < $D/b.sh)" -ge 3 ] || { echo "FAIL: 找不到这段"; exit 1; }
VD=$D; dn=9; run() { man=$1; dm=$2; . $D/b.sh; }
r=$(run /x/docs-manifest 0); case "$r" in "[PASS]"*) ok "都在" ;; *) bad "都在" ;; esac
r=$(run /x/docs-manifest.checked 1); case "$r" in "[INFO]"*) ok "核对过以后少的：不算失败" ;; *) bad "核对过以后少的" ;; esac
r=$(run /x/docs-manifest 1); case "$r" in "[FAIL]"*) ok "还没核对就少了：失败" ;; *) bad "还没核对就少了" ;; esac
: > $D/DOCUMENTS-LOSS.log; r=$(run /x/docs-manifest.checked 1); case "$r" in "[FAIL]"*) ok "有丢失记录：失败" ;; *) bad "有丢失记录" ;; esac
exit $fail
