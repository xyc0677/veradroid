#!/bin/sh
# #572：自动更新下完以后等用户离开 Android，这段时间桌面的更新卡片要写明在等什么；
# 增量更新那一句不再带整包大小；估时不再按 135 MB。
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok: $1"; }; bad() { echo "FAIL: $1"; fail=1; }
for f in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    sh -n "$f" || bad "$f 语法"
    grep -q '^install_wait_note() {' "$f" && ok "$f 有 install_wait_note" || bad "$f 缺 install_wait_note"
    # 两种语言的表里都要有这一句，否则英文 / 日文用户看到的是中文
    grep -q '^新版本已下好：回到 Kindle 或息屏后自动安装	[A-Z].*	.' "$f" && ok "$f 表里有等待提示的英文和日文" || bad "$f 等待提示没有译文"
    grep -q '^增量更新：只需下载 {0} MB，已经下完	' "$f" && ok "$f 表里有新的增量更新句" || bad "$f 缺新的增量更新句"
    grep -q 'show "增量更新：[^"]*整包' "$f" && bad "$f 增量更新一句还带整包大小" || ok "$f 增量更新一句不带整包大小"
    grep -q '141557760' "$f" && bad "$f 估时还按 135 MB" || ok "$f 估时不再按 135 MB"
    # 这一段里用到的翻译函数必须是这个安装器自己有的（新机型的安装器没有 vd_zh：调了就是空白一行）
    if sed -n '/^install_wait_note() {/,/^}/p' "$f" | grep -v '#.*vd_zh' | grep -q 'vd_zh'; then
        grep -q '^vd_zh() {' "$f" && ok "$f 用了 vd_zh，文件里有" || bad "$f 用了 vd_zh 但文件里没有这个函数"
    else ok "$f 不用 vd_zh"; fi
    # 行为：抽出两个函数，用假的 vp_progress / android_in_use 跑一遍
    T=$(mktemp -d); sed -n '/^install_wait_note() {/,/^}/p;/^install_wait_idle() {/,/^}/p' "$f" > "$T/f.sh"
    out=$(cd "$T" && sh -c '
        vd_zh() { printf "%s" "$1"; }; vlog() { :; }; vd_phase() { echo "phase=$1" >> ph; }
        vp_progress() { echo "st=$VP_LASTST pct=$1 l1=$2" >> st; VP_LASTST=99; }
        sleep() { :; }
        android_in_use() { c=$(cat cnt 2>/dev/null || echo 0); c=$((c + 1)); echo $c > cnt; [ $c -le 45 ]; }
        VD_AUTOUPDATE=1; VP_PCT=37; VP_LASTST=99
        . ./f.sh; install_wait_idle; cat st; cat ph | tr "\n" " "')
    n=$(printf '%s\n' "$out" | grep -c 'st=0 pct=37 l1=新版本已下好')
    [ "$n" = 3 ] && ok "$f 等 22 分钟：开头写一次，之后每 10 分钟重写（共 $n 次），每次都强制写进状态文件" || bad "$f 重写次数 $n（应为 3）: $out"
    printf '%s\n' "$out" | grep -q 'phase=wait phase=replace phase=replace' && ok "$f 阶段顺序没变" || bad "$f 阶段顺序变了: $out"
    out=$(cd "$T" && rm -f st ph cnt && sh -c '
        vd_zh() { printf "%s" "$1"; }; vlog() { :; }; vd_phase() { echo "phase=$1" >> ph; }
        vp_progress() { echo x >> st; }; android_in_use() { return 0; }
        VD_AUTOUPDATE=0; . ./f.sh; install_wait_idle; [ -f st ] && echo wrote; cat ph')
    [ "$out" = "phase=replace" ] && ok "$f 手动更新不等、不写提示" || bad "$f 手动更新: $out"
    rm -rf "$T"
done
# 断网时不耗重试次数：vd_net_down / vd_net_wait
for f in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    T=$(mktemp -d); sed -n '/^vd_net_down() {/,/^}/p;/^vd_net_wait() {/,/^}/p' "$f" > "$T/f.sh"
    printf 'Iface\tDestination\tGateway\tFlags\tRefCnt\tUse\tMetric\tMask\nwlan0\t00000000\t0103A8C0\t0003\t0\t0\t0\t00000000\nwlan0\t0003A8C0\t00000000\t0001\t0\t0\t0\t00FFFFFF\n' > "$T/up"
    printf 'Iface\tDestination\tGateway\tFlags\tRefCnt\tUse\tMetric\tMask\nlo\t0000007F\t00000000\t0001\t0\t0\t0\t000000FF\n' > "$T/down"
    sed -i.bak "s#/proc/net/route#$T/route#g" "$T/f.sh"
    r=$(cd "$T" && sh -c '
        vlog() { :; }; show() { echo "show:$*" >> msg; }; sleep() { n=$(cat sl 2>/dev/null || echo 0); n=$((n + 1)); echo $n > sl; [ $n = 3 ] && cp up route; :; }
        . ./f.sh
        cp up route;   DL_RC=6;  vd_net_wait && echo "A=wait" || echo "A=normal"
        cp down route; DL_RC=28; vd_net_wait && echo "B=wait" || echo "B=normal"
        cp down route; DL_RC=6;  vd_net_wait && echo "C=wait sleeps=$(cat sl)" || echo "C=normal"
        rm -f route;   DL_RC=6;  vd_net_wait && echo "D=wait" || echo "D=normal"
        cp down route; sleep() { :; }; i=0; w=0; while [ $i -lt 9 ]; do DL_RC=7; vd_net_wait && w=$((w + 1)); i=$((i + 1)); done; echo "E=$w"
        grep -c "^show:" msg' | tr '\n' ' ')
    [ "$r" = "A=normal B=normal C=wait sleeps=3 D=normal E=5 6 " ] && ok "$f 断网判断：有网照常、超时类错误照常、断网等到路由回来（3 轮）、读不到路由表照常、一次下载最多等 6 次" || bad "$f 断网判断: $r"
    rm -rf "$T"
    n=$(sed -n '/^vd_download() {/,/^}/p' "$f" | grep -c 'vd_net_wait && continue')
    [ "$n" = 1 ] && ok "$f 下载循环里接上了" || bad "$f 下载循环没接上（$n）"
    # 接的位置必须在计数和标坏之前
    sed -n '/^vd_download() {/,/^}/p' "$f" | awk '/vd_net_wait && continue/ { w = NR } /_tot \+ 1\)\)/ && !c { c = NR } /vd_bad "/ && !b { b = NR } END { exit (w && c && b && w < c && w < b) ? 0 : 1 }' && ok "$f 在计数和标坏之前" || bad "$f 接的位置不对"
    grep -q '^网络断了，等它恢复后接着下，下好的部分不会丢…	[A-Z].*	.' "$f" && ok "$f 断网提示有译文" || bad "$f 断网提示没有译文"
done
for l in pw6 k49 legacy; do grep -q '141557760' host/$l/boot/lib/progress.sh && bad "$l progress.sh 估时还按 135 MB" || ok "$l 估时"; done
[ $fail = 0 ] && echo "ALL OK" || exit 1
