#!/bin/sh
# 完整版带的 vdminipanel（屏保“正在读的书封面”、书库活封面用它）：
#  - 必须链接认识 2026 款 KT7 / PW7 的屏幕库（12-14 那份链接的是旧库 v1.25.0-git：新机型上按 i.MX 发刷新，封面画不到屏上）；
#  - 找不到封面时输出原因字段（#579），saver.sh 取编号的写法不受影响；
#  - 三条线是同一份。编译步骤见 Mini 仓库 tools/minipanel/README.md。
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
ref=
for h in pw6 k49 legacy; do
    B=host/$h/bin/vdminipanel
    [ -x $B ] || { bad "$h: no vdminipanel"; continue; }
    LC_ALL=C grep -aq 'v1.25.0-543-g886f25f-vd-kt7pw7' $B && LC_ALL=C grep -aq 'PaperWhite 7' $B && ok "$h: links the FBInk build that knows KT7 / PW7" || bad "$h: links an FBInk without KT7 / PW7"
    LC_ALL=C grep -aq 'occ=%d url=%d nourl=%d other=%d miss=%d last=%s' $B && ok "$h: prints why no cover was found" || bad "$h: older binary (no reason fields)"
    LC_ALL=C grep -aq '_parsecover' $B && ok "$h: cuts imported-book cover URLs after _parsecover (#579 / #595)" || bad "$h: binary without the _parsecover trim"
    for sub in cover icon statusbar; do LC_ALL=C grep -aq "$sub" $B || bad "$h: subcommand $sub missing"; done
    s=$(cksum < $B); [ -z "$ref" ] && ref=$s; [ "$s" = "$ref" ] && ok "$h: same binary as the other lines" || bad "$h: differs from the other lines"
    # saver.sh 从输出里取编号：带上新字段以后仍然取对
    line='no cover for current bookid=CB_TESTbk0xJ54878879WDlAFWX (root=/proc/1/root webp_hit=0 occ=2 url=1 nourl=1 other=0 miss=1 last=https://res.weread.qq.com/wrepub/CB_TESTbk0xJ54878879WDlAFWX_parsecover)'
    id=$(sh -c '. /dev/stdin; saver_cover_extract_bookid "$1" "" ""' x "$line" <<EOS
$(sed -n '/^saver_cover_extract_bookid() {/,/^}/p' host/$h/boot/lib/saver.sh)
EOS
)
    [ "$id" = CB_TESTbk0xJ54878879WDlAFWX ] && ok "$h: saver.sh still extracts the bookId" || bad "$h: saver.sh extraction: '$id'"
done
[ $fail = 0 ] && echo "minipanel-fbink-test: PASS" || { echo "minipanel-fbink-test: FAIL"; exit 1; }
