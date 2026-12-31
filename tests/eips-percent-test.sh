#!/bin/sh
# Kindle 自带的 eips 把 % 当格式符，画到 % 就停：进度“ 41% [####]”只画出“ 41”，补的空格也没了，盖在上一句开头
# （kv-5136 离线安装截图：“ 41ating a 1536 MB system image”）。给 eips 的字里不能有 %。
R=$(cd "$(dirname "$0")/.." && pwd); fail=0
ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
B=$R/cloud/static/bootstrap-legacy.sh
# 取出 show 和 progress_line，用假的 eips 记下收到的字
awk '/^show\(\) \{/,/^}/' "$B" > $T/f.sh; awk '/^progress_line\(\) \{/,/^}/' "$B" >> $T/f.sh
awk '/^vp_eips\(\) \{/,/return 0; }$/' "$B" >> $T/f.sh
grep '^vd_eg() \|^vp_eg() \|^vd_eline() \|^vp_eline() ' "$B" >> $T/f.sh   # 写一行用的 vd_eline / vp_eline（tests/eips-v2-line-test.sh）
[ -s $T/f.sh ] && grep -q '^progress_line' $T/f.sh && grep -q '^vp_eips' $T/f.sh && grep -q '^show' $T/f.sh || { bad "没取到 show / progress_line / vp_eips"; echo "eips-percent-test: FAILED"; exit 1; }
mkdir $T/bin; printf '#!/bin/sh\nprintf "%%s\\n" "$3" >> %s/eips.log\n' "$T" > $T/bin/eips; chmod 755 $T/bin/eips
cat > $T/run.sh <<EOS
PATH=$T/bin:\$PATH
vd_zh() { printf '%s' "\$*"; }; vd_android_front() { return 1; }; vp_progress() { :; }; vp_lang() { echo zh; }; vp_tr() { printf '%s' "\$1"; }
log() { :; }; LOG=/dev/null; VP_STATUS=1; VP_ON=
. $T/f.sh
progress_line 41 "建系统镜像" >/dev/null 2>&1
progress_line 100 "Checking the package / 校验安装包" >/dev/null 2>&1
show "下载 45% [#########-----------]" >/dev/null 2>&1
vp_eips 6 "Battery 30% left"
EOS
sh $T/run.sh 2>/dev/null
[ -s $T/eips.log ] || { bad "假 eips 什么都没收到"; echo "eips-percent-test: FAILED"; exit 1; }
grep -q '[%#!;$^`{}]' $T/eips.log && bad "给 eips 的字里还有老固件画不出的字符：$(grep '[%#!;$^`{}]' $T/eips.log | head -1)" || ok "给 eips 的字里没有 % # ! ; 等老固件画不出的字符"
grep -q '^ 41/100 \[>>>>>>>>------------\]' $T/eips.log && ok "纯中文标签的进度：41/100 加进度条（# 写成 >）" || bad "进度行不对：$(sed -n 1p $T/eips.log)"
grep -q '^Checking the package 100/100 \[>>>>>>>>>>>>>>>>>>>>\]' $T/eips.log && ok "英文标签的进度" || bad "英文标签的进度行不对：$(sed -n 2p $T/eips.log)"
grep -q '45/100 \[>>>>>>>>>' $T/eips.log && ok "show 的进度行" || bad "show 的进度行没画：$(sed -n 3p $T/eips.log)"
grep -q '^Battery 30/100 left' $T/eips.log && ok "vp_eips" || bad "vp_eips 不对：$(tail -1 $T/eips.log)"
# 每行都补够宽度，能盖住上一句
awk 'NR<=3 && length($0) < 60 { bad=1 } END { exit bad }' $T/eips.log && ok "进度行补到 60 列" || bad "进度行没补到 60 列"
grep -q "tr '!' '.' | sed 's|%|/100|g; s|#|>|g'" "$R/cloud/static/VeraDroid-Offline.sh" && ok "离线入口的英文行也去掉了 %" || bad "离线入口没处理 %"
for l in pw6 k49 legacy; do f=$R/host/$l/boot/lib/bootwatch.sh; grep 'eips ' "$f" | grep -q '[0-9a-z}]% ' && bad "$l bootwatch 里给 eips 的字有 %" || ok "$l bootwatch"; done
[ $fail = 0 ] && echo "eips-percent-test: ok" || echo "eips-percent-test: FAILED"
exit $fail
