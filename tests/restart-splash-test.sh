#!/bin/sh
# 重启 Android / 横竖互换时屏幕上不能露出旧画面（Kindle 主页）：
#  1) stop.sh 在显示桥停掉之后、卸容器之前，$W/restarting 在时整屏写一行；正常退出不写；
#  2) 新一轮 veradroid.sh：Kindle 界面已经暂停着（没有后台开机画面）时画完整的开机画面，而不是只补一格进度。
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok: $1"; }; bad() { echo "FAIL: $1"; fail=1; }
for m in pw6 k49 legacy; do
    B=host/$m/boot
    blk=$(awk '/^display_stop$/ { on = 1; next } on && /^fi$/ { print; exit } on { print }' $B/stop.sh)
    printf '%s\n' "$blk" | grep -q 'splash "\$_rs_t"' || bad "$m: stop.sh 显示桥停掉后没有写“正在重启”"
    # 在卸容器 / 提前放回 Kindle 界面之前
    awk '/^display_stop$/ { d = NR } /splash "\$_rs_t"/ { s = NR } /^FW_EARLY=$/ { f = NR } END { exit (d && s && f && d < s && s < f) ? 0 : 1 }' $B/stop.sh && ok "$m: 写在显示桥停掉之后、其余收尾之前" || bad "$m: 位置不对"
    T=$(mktemp -d)
    for lang in zh en ja; do for rs in 1 ""; do
        out=$(RS=$rs STALE= L=$lang sh -c 'splash() { echo "splash[$1][$2]"; return 1; }; vd_lang() { echo $L; }; set -e; eval "$1"; echo end' x "$blk" 2>&1 | tr '\n' ' ')
        case "$rs:$lang" in
            1:zh) want="splash[正在重启 Android…][40] end " ;;
            1:en) want="splash[Restarting Android…][40] end " ;;
            1:ja) want="splash[Android を再起動しています…][40] end " ;;
            *) want="end " ;;
        esac
        [ "$out" = "$want" ] && ok "$m: RS=${rs:-空} 语言 $lang" || bad "$m: RS=${rs:-空} 语言 $lang: $out"
    done; done
    # --stale 那一遍（重启途中新一轮启动做的）不再写一次
    out=$(RS=1 STALE=1 sh -c 'splash() { echo "splash[$1]"; }; vd_lang() { echo zh; }; eval "$1"; echo end' x "$blk" 2>&1 | tr '\n' ' ')
    [ "$out" = "end " ] && ok "$m: --stale 那一遍不重复写" || bad "$m: --stale 重复写: $out"
    # 没有 splash 函数（极简环境）也不能报错中断
    out=$(RS=1 sh -c 'set -e; eval "$1"; echo end' x "$blk" 2>&1); [ "$out" = end ] && ok "$m: 没有 splash 函数时跳过" || bad "$m: 没有 splash 函数: $out"
    rm -rf "$T"
    grep -q '^\[ -f \$W/splash.pid \] || splash_bg 正在准备 3$' $B/veradroid.sh && ok "$m: 已暂停时画完整开机画面" || bad "$m: veradroid.sh 没有画完整开机画面"
    # 这一行必须在 framework_stop 之后、display_prepare 之前
    awk '/^framework_stop \|\|/ { a = NR } /splash_bg 正在准备 3$/ { b = NR } /^display_prepare$/ { c = NR } END { exit (a && b && c && a < b && b < c) ? 0 : 1 }' $B/veradroid.sh && ok "$m: 顺序对" || bad "$m: 顺序不对"
done
# 3) 真正的原因：重启时新一轮 veradroid.sh 开头的 stop.sh --stale 以前没有重启标记，照常把 Kindle 界面恢复出来（走查 12-23：
#    重启 / 横竖互换 4 次里 4 次露出 Kindle 主页 30–40 秒）。do_restart 带 VD_RESTART=1，stop.sh --stale 看到就按重启处理。
for m in pw6 k49 legacy; do
    B=host/$m/boot
    awk '/^do_restart\(\) \{/,/^}/' $B/lib/watchdog.sh | grep -q '^    VD_RESTART=1 sh \$VD/boot/veradroid.sh </dev/null >/dev/null 2>&1 &$' && ok "$m: do_restart 给新一轮带上 VD_RESTART=1" || bad "$m: do_restart 没带 VD_RESTART"
    # stop.sh 里判断重启的两行，抽出来跑四种组合
    two=$(grep -A2 '^RS=; \[ -f \$W/restarting \] && RS=1$' $B/stop.sh | grep -v '^#')
    for c in "1:1:n:RS" "1::n:" "0:1:n:" ":1:y:RS" "::y:RS" ":1:n:"; do
        vr=${c%%:*}; r=${c#*:}; st=${r%%:*}; r=${r#*:}; fl=${r%%:*}; want=${r#*:}
        T=$(mktemp -d); [ $fl = y ] && : > $T/restarting
        got=$(W=$T VD_RESTART=$vr STALE=$st sh -c 'eval "$1"; [ -n "$RS" ] && echo RS' x "$two")
        [ "$got" = "$want" ] && ok "$m: VD_RESTART=${vr:-空} --stale=${st:-否} 标记文件=$fl → ${want:-照常恢复}" || bad "$m: VD_RESTART=$vr STALE=$st file=$fl: got '$got' want '$want'"
        rm -rf $T
    done
    # veradroid.sh：--stale 之后马上 unset（后来起的看门狗 / 命令监听不能带着它）
    n1=$(grep -n 'stop.sh --stale >/dev/null 2>&1; fi$' $B/veradroid.sh | cut -d: -f1); n2=$(grep -n '^unset VD_RESTART' $B/veradroid.sh | cut -d: -f1)
    [ -n "$n1" ] && [ -n "$n2" ] && [ $((n1 + 1)) = "$n2" ] && ok "$m: --stale 之后立刻 unset VD_RESTART" || bad "$m: unset 位置不对 ($n1 $n2)"
    grep -n 'VD_RESTART' $B/lib/*.sh $B/*.sh | grep -v 'watchdog.sh\|stop.sh\|veradroid.sh' | grep -q . && bad "$m: 别的脚本也用了 VD_RESTART" || ok "$m: VD_RESTART 只在三处出现"
    # 保险：重启途中新一轮启动在重新接管 Kindle 界面之前失败退出 → 放回 Kindle 界面
    grep -q "^trap 'rm -f \$W/starting/pid; rmdir \$W/starting 2>/dev/null; vd_rs_bail' EXIT$" $B/veradroid.sh && ok "$m: 退出钩子里有 vd_rs_bail" || bad "$m: 退出钩子没接 vd_rs_bail"
    T=$(mktemp -d); sed -n '/^vd_rs_bail() {/,/^}/p' $B/veradroid.sh > $T/f.sh; printf '#!/bin/sh\necho stop-called >> %s/calls\n' $T > $T/stop.sh; mkdir -p $T/boot; mv $T/stop.sh $T/boot/
    for v in 1 ""; do
        rm -f $T/calls $T/log
        VD=$T _vd_rs=$v sh -c 't() { echo "$*" >> '$T'/log; }; setsid() { "$@"; }; . '$T'/f.sh; vd_rs_bail; vd_rs_bail; sleep 1'
        n=$(grep -c stop-called $T/calls 2>/dev/null); n=${n:-0}
        if [ -n "$v" ]; then [ "$n" = 1 ] && grep -q "restoring the kindle ui" $T/log && ok "$m: 重启途中失败退出：恢复 Kindle 界面一次（重复调用不再做）" || bad "$m: bail 调了 $n 次"
        else [ "$n" = 0 ] && ok "$m: 普通启动失败退出：不动" || bad "$m: 普通启动也调了 stop.sh"; fi
    done
    rm -rf $T
    a=$(grep -n '^framework_stop ||' $B/veradroid.sh | cut -d: -f1); b=$(awk -v n="$a" 'NR > n && /^_vd_rs= / { print NR; exit }' $B/veradroid.sh)
    [ -n "$a" ] && [ -n "$b" ] && [ $((b - a)) -le 4 ] && ok "$m: 重新接管 Kindle 界面后撤掉保险" || bad "$m: 保险没有在 framework_stop 之后撤掉 ($a $b)"
done
[ $fail = 0 ] && echo "ALL OK" || exit 1
