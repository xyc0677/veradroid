#!/bin/sh
# 安装器 / 管理脚本的译文表：每一条都真的翻一遍（整句的原样查，句式把 {0} {1} … 换成 V0x V1y … 再查），英文、日文各一遍。
# 有 busybox 就用它的 awk（Kindle 上就是 BusyBox：index(s, "") 等细节和 mawk、macOS 的 awk 不一样），没有就用系统的。
# 查的是：某一条在这个 awk 上匹配不上；被表里更靠前的句式抢走；两个变量连着写（中间没有字，哪种 awk 都分不开）；译文用了原文没有的变量。
R=$(cd "$(dirname "$0")/.." && pwd); fail=0
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
AWKNOTE="系统 awk"
if command -v busybox >/dev/null 2>&1 && busybox awk 'BEGIN{exit 0}' 2>/dev/null; then
    mkdir $T/bin; printf '#!/bin/sh\nexec busybox awk "$@"\n' > $T/bin/awk; chmod 755 $T/bin/awk; PATH=$T/bin:$PATH; export PATH; AWKNOTE="BusyBox awk"
fi
echo "用 $AWKNOTE"
for f in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh host/manager/veradroid-manager.sh; do
    p=vp; case "$f" in host/manager/*) p=mgr ;; esac
    { sed -n "/^${p}_tr() {/,/^}/p" "$R/$f"; sed -n "/^${p}_tab() {/,/^}/p" "$R/$f"; } > $T/f.sh
    sh -c ". $T/f.sh; ${p}_tab" > $T/tab 2>/dev/null
    [ -s $T/tab ] && grep -q "^${p}_tr" $T/f.sh || { echo "FAIL $f：没取到 ${p}_tr / ${p}_tab"; fail=1; continue; }
    if grep -v '^#' $T/tab | cut -f1 | grep -n '{[0-9]}{[0-9]}'; then echo "FAIL $f：上面这些句式两个变量连着写，匹配不上"; fail=1; fi
    for l in en ja; do
        # 输入和期望各一份，行号对应；同一个原文出现两次时后面的算数（和 vp_tr 的 X[] 一样），句式是前面的算数
        awk -v L=$l -v IN=$T/in -v WANT=$T/want 'BEGIN { FS = "\t" }
            function fill(s,   i) { for (i = 0; i <= 9; i++) gsub("[{]" i "[}]", "V" i "x", s); return s }
            /^#/ || NF < 2 { next }
            { v = (L == "ja" && NF >= 3 && $3 != "") ? $3 : $2; if (!($1 in S)) { n++; K[n] = $1 } else if ($1 ~ /[{][0-9][}]/) next; S[$1] = v }
            END { for (i = 1; i <= n; i++) { print fill(K[i]) > IN; print fill(S[K[i]]) > WANT } }' $T/tab
        VP_LANG=$l MGR_LANG=$l sh -c ". $T/f.sh; ${p}_tr \"\$(cat $T/in)\"" > $T/got 2>$T/err; echo >> $T/got
        [ -s $T/err ] && { echo "FAIL $f $l：$(head -n 2 $T/err)"; fail=1; }
        bad=$(paste $T/in $T/got $T/want | awk 'BEGIN { FS = "\t" } $2 != $3 { print "  " $1 " => " $2 "（应为 " $3 "）" }')
        left=$(grep -n '{[0-9]}' $T/want)
        nn=$(grep -c . $T/in)
        if [ -n "$bad$left" ]; then echo "FAIL $f $l："; printf '%s\n' "$bad" "$left" | grep . ; fail=1; else echo "ok   $f $l：$nn 条全部翻对"; fi
    done
done
[ $fail = 0 ] && echo "tr-patterns-test: ok" || echo "tr-patterns-test: FAILED"
exit $fail
