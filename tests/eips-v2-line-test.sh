#!/bin/sh
# 写一行并盖掉这一行原来的字（vp_eline / vd_eline）：新固件（5.15 内核）的 eips 是转接 eips_v2 的外壳，转接时不加引号，
# 行尾空格丢掉、连续空格压成一个，补空格盖不住上一行（走查 12-24：PW6 上 “(last: curl 28)8)”、“VERADROID SETUPoading the installer...”）。
# 有 eips_v2 就直接调它（带引号的整串、18x24 的格子），没有或调不成照旧用 eips。假的 eips / eips_v2 记下收到的参数。
cd "$(dirname "$0")/.." || exit 1
fail=0; F() { echo "FAIL $*"; fail=1; }
eq() { [ "$2" = "$3" ] || F "$1: 期望 [$2] 得到 [$3]"; }
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
RUN=${SH:-sh}; if command -v busybox >/dev/null 2>&1 && busybox ash -c 'exit 0' 2>/dev/null; then RUN="busybox ash"; fi
mkdir -p $T/old $T/new $T/bad
# 老 eips：记 “行|文字”（保留空格）。外壳式的 eips：像真机那样不加引号转给 eips_v2（空格丢掉）
printf '#!/bin/sh\necho "eips|$2|$3|" >> "$EO"\n' > $T/old/eips
printf '#!/bin/sh\nexec eips_v2 text -x $((18 * $1)) -y $((24 * $2)) $3\n' > $T/new/eips
printf '#!/bin/sh\n[ "$1" = text ] || exit 2\nshift; x=; y=; while [ $# -gt 1 ]; do case "$1" in -x) x=$2; shift ;; -y) y=$2; shift ;; esac; shift; done\necho "v2|$x|$y|$1|" >> "$EO"\n' > $T/new/eips_v2
cp $T/new/eips $T/bad/eips; printf '#!/bin/sh\nexit 1\n' > $T/bad/eips_v2; printf '#!/bin/sh\necho "eips|$2|$3|" >> "$EO"\n' > $T/bad/eips
chmod 755 $T/old/* $T/new/* $T/bad/*
SYS=/usr/bin:/bin
for spec in "host/pw6/boot/lib/progress.sh vp_eline" "cloud/static/bootstrap.sh vp_eline" "cloud/static/bootstrap.sh vd_eline" "cloud/static/bootstrap-legacy.sh vp_eline" "cloud/static/bootstrap-legacy.sh vd_eline" "cloud/static/VeraDroid.sh vd_eline" "cloud/static/VeraDroid-Experimental.sh vd_eline"; do
    f=${spec% *}; n=${spec#* }
    grep "^$n() " $f > $T/fn.sh; [ -s $T/fn.sh ] || { F "$f: 没有 $n"; continue; }
    r() { : > $T/eo; EO=$T/eo PATH=$1:$SYS $RUN -c ". $T/fn.sh; $2"; cat $T/eo; }
    eq "$f $n 有 eips_v2：直接调、整串带空格" "v2|18|72|BBB       |" "$(r $T/new "$n 3 BBB 10")"
    eq "$f $n 有 eips_v2：中间的空格不压" "v2|18|48|a  b    c   |" "$(r $T/new "$n 2 'a  b    c' 12")"
    eq "$f $n 默认补到 46 列" 46 "$(r $T/new "$n 5 x" | cut -d'|' -f4 | awk '{ print length($0) }')"
    eq "$f $n 老 eips：照旧补空格" "eips|3|BBB       |" "$(r $T/old "$n 3 BBB 10")"
    eq "$f $n eips_v2 调不成：退回 eips" "eips|3|BBB       |" "$(r $T/bad "$n 3 BBB 10")"
    eq "$f $n 什么都没有：不报错" "rc=0" "$(: > $T/eo; PATH=$T:$SYS $RUN -c ". $T/fn.sh; $n 3 BBB 10; echo rc=\$?" 2>&1)"
done
# 用到的地方：不再直接 “eips 1 行 补空格的字”
for f in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh host/pw6/boot/lib/progress.sh cloud/static/VeraDroid.sh cloud/static/VeraDroid-Experimental.sh; do
    grep -v "^v[pd]_eline() " $f | grep -q "eips 1 [0-9\$\"]*[0-9\"] \"\$(printf '%-[0-9]*s'" && F "$f: 还有直接用 eips 补空格写一行的地方"
done
grep -q 'vp_eline "\$1"' host/pw6/boot/lib/progress.sh || F "progress.sh 的 vp_eips 没用 vp_eline"
grep -q '^say() .*vd_eline 2 "\$2" 64' cloud/static/VeraDroid.sh && grep -q '^say() .*vd_eline 2 "\$2" 64' cloud/static/VeraDroid-Experimental.sh || F "入口的 say 没用 vd_eline"
cmp -s host/pw6/boot/lib/progress.sh host/legacy/boot/lib/progress.sh && cmp -s host/pw6/boot/lib/progress.sh host/k49/boot/lib/progress.sh || F "三份 progress.sh 不一样"
# 真机外壳的毛病（对照）：不加引号转接，尾巴盖不住——说明假的外壳和真机一个样
eq "对照：外壳丢空格" "v2|18|72|BBB|" "$(: > $T/eo; EO=$T/eo PATH=$T/new:$SYS sh -c 'eips 1 3 "BBB       "'; cat $T/eo)"
[ $fail = 0 ] && echo "eips-v2-line: PASS"; exit $fail
