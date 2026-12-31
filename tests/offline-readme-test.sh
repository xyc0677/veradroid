#!/bin/sh
# 离线包里的说明（cloud/offline-readme/*.txt，重打离线包时放进 zip）要和入口脚本的实际行为一致（走查 12-24：说明写 2 分钟，脚本是 5 分钟；
# 说明写书库里会有“VeraDroid 卸载”，实际卸载脚本不进书库）。
R=$(cd "$(dirname "$0")/.." && pwd); fail=0
ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
E=$R/cloud/static/VeraDroid-Offline.sh; D=$R/cloud/offline-readme
for f in pw6 k49 legacy; do [ -s "$D/$f.txt" ] && ok "有 $f.txt" || bad "缺 $D/$f.txt"; done
# 二次确认的时限：脚本里是 10 秒到 300 秒
grep -q '"$age" -ge 10 \] && \[ "$age" -le 300 \]' "$E" && ok "入口脚本：10 秒到 300 秒" || bad "入口脚本的确认时限变了，说明要跟着改"
grep -q '10 秒后、5 分钟内再点一次' "$D/legacy.txt" && ok "老机型说明写的是 5 分钟" || bad "老机型说明的确认时限和脚本不一致"
grep -q '2 分钟内' "$D/legacy.txt" && bad "老机型说明里还有“2 分钟内”" || ok "没有旧的“2 分钟内”"
# 卸载脚本不进书库（bootstrap-legacy.sh 跳过它），说明里不能说书库会多出“VeraDroid 卸载”
grep -q 'VeraDroid-Uninstall.sh \] && continue' "$R/cloud/static/bootstrap-legacy.sh" && ok "安装器：卸载脚本不进书库" || bad "安装器放卸载入口的做法变了，说明要跟着改"
grep -q '会多出.*“VeraDroid 卸载”' "$D/legacy.txt" && bad "老机型说明还说书库会多出“VeraDroid 卸载”" || ok "说明没有说书库里有卸载入口"
grep -q 'veradroid 文件夹里的 VeraDroid-Uninstall.sh' "$D/legacy.txt" && ok "说明写了卸载脚本在哪" || bad "说明没写卸载脚本的位置"
for f in pw6 k49 legacy; do grep -q 'bootstrap.sh.*不要点' "$D/$f.txt" && ok "$f：提醒别点 bootstrap.sh" || bad "$f：没提醒别点 bootstrap.sh"; done
[ $fail = 0 ] && echo "offline-readme-test: ok" || echo "offline-readme-test: FAILED"
exit $fail
