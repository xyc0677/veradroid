#!/bin/sh
# 看门狗一轮少起进程（走查 12-25：一轮 51–92 个进程，外部命令七成是 $(cat 小文件)）：读小文件改用不起进程的 fis / rd。
# 这里测两个辅助函数、alive()、freezer_state() 的行为和以前的 cat 写法一致，并守住每轮会走到的库文件里不再用 cat 读那几个状态文件。
cd "$(dirname "$0")/.." || exit 1
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail=0
bad() { echo "FAIL($l) $*"; fail=1; }
HOT="common.sh freeze.sh media.sh network.sh bt.sh sleep.sh memkeep.sh watchdog.sh usb.sh energy.sh framework.sh"
for l in pw6 k49 legacy; do
    B=host/$l/boot/lib
    # 1 用到 fis / rd 的库文件各自带一份定义（有的库会被别的脚本单独引用）
    for f in $HOT; do
        [ "$(grep -c '^fis() {' $B/$f)" = 1 ] && [ "$(grep -c '^rd() {' $B/$f)" = 1 ] || bad "$f 里 fis / rd 的定义不是各一份"
        grep -q '\$(cat "\{0,1\}\$W/mode"\{0,1\} 2>/dev/null)\|\$(cat "\{0,1\}\$W/sleep\.cur"\{0,1\} 2>/dev/null)" =\|\$(cat "\{0,1\}\$W/fzmode"\{0,1\} 2>/dev/null)' $B/$f && bad "$f 里还在用 cat 读 mode / sleep.cur / fzmode"
    done
    grep -q '^alive() {.*\$(cat' $B/common.sh && bad "alive() 还在起 cat"
    # 判断可读之后文件刚好消失：read 的重定向报错要整组屏蔽（走查 2.0.206：日志里漏出过 can't open sleep.cur）
    for f in $HOT; do grep -q '^fis() {.*{ read -r _fi < "\$1"; } 2>/dev/null' $B/$f && grep -q '^rd() {.*{ read -r "\$1" < "\$2"; } 2>/dev/null' $B/$f || bad "$f 的 fis / rd 没有把 read 的报错整组屏蔽"; done
    grep -q '^alive() {.*{ read -r _ap < "\$1"; } 2>/dev/null' $B/common.sh || bad "alive() 没有把 read 的报错整组屏蔽"
    awk '/^freezer_state\(\)/,/^}/' $B/freeze.sh | grep -q '[^(]cat \$FZ' && bad "freezer_state() 还在起 cat"
    # 2 行为
    { grep -E '^(fis|rd)\(\) \{' $B/common.sh; grep '^alive() {' $B/common.sh; } > $T/h.sh
    { grep -E '^(fis|rd)\(\) \{' $B/freeze.sh; grep '^fz_signal() {' $B/freeze.sh; awk '/^freezer_state\(\)/,/^}/' $B/freeze.sh; } > $T/fz.sh
    rm -rf $T/d; mkdir -p $T/d/fz
    echo chroot > $T/d/mode; printf 'saver' > $T/d/nonl; : > $T/d/empty; printf 'a b\nsecond\n' > $T/d/two; echo $$ > $T/d/me.pid; echo 999999 > $T/d/dead.pid
    out=$(sh -c ". $T/h.sh
        fis $T/d/mode chroot && echo 1y; fis $T/d/mode ns || echo 2n; fis $T/d/missing chroot || echo 3n; fis $T/d/empty '' && echo 4y
        fis $T/d/nonl saver && echo 5y; fis $T/d/missing '' && echo 6y
        v=old; rd v $T/d/mode; echo \"7:\$?:\$v\"; v=old; rd v $T/d/missing; echo \"8:\$?:\$v\"; v=old; rd v $T/d/empty; echo \"9:\$?:\$v\"
        rd v $T/d/nonl; echo \"10:\$v\"; rd v $T/d/two; echo \"11:\$v\"
        alive $T/d/me.pid && echo 12y; alive $T/d/dead.pid || echo 13n; alive $T/d/empty || echo 14n; alive $T/d/missing || echo 15n" 2>$T/err)
    want='1y
2n
3n
4y
5y
6y
7:0:chroot
8:1:
9:0:
10:saver
11:a b
12y
13n
14n
15n'
    [ "$out" = "$want" ] || bad "fis / rd / alive 的结果不对：$(echo "$out" | tr '\n' ' ')"
    [ -s $T/err ] && bad "读不存在的文件时有报错输出：$(head -2 $T/err | tr '\n' ' ')"
    # freezer_state：信号模式没有状态文件 = THAWED；有就照读；cgroup 模式读 freezer.state，读不了返回 1 不输出
    out=$(W=$T/d FZ=$T/d/fz sh -c ". $T/fz.sh
        echo signal > \$W/fzmode; echo \"a:\$(freezer_state)\"; echo FROZEN > \$FZ/state; echo \"b:\$(freezer_state)\"
        rm -f \$W/fzmode; freezer_state; echo \"c:\$?\"; echo THAWED > \$FZ/freezer.state; echo \"d:\$(freezer_state)\"" 2>&1)
    [ "$out" = 'a:THAWED
b:FROZEN
c:1
d:THAWED' ] || bad "freezer_state 的结果不对：$(echo "$out" | tr '\n' ' ')"
done
[ $fail = 0 ] && echo "fork-cut-test: PASS" || exit 1
