#!/bin/sh
# 走查 12-23：装好后第一次回 Kindle，先露出旧的安装进度画面约 3 秒，和 Kindle 主页叠在一起。
# 安装器用整屏进度装完直接启动我们时，framework_stop 存下来的是安装进度页：做记号，回 Kindle 时不写回。
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
for h in pw6 k49 legacy; do
    F=host/$h/boot/lib/framework.sh
    T=$(mktemp -d); mkdir -p $T/sys $T/lock
    # 记号那一段：从 rm -f …stale 到它后面的 fi
    awk '/^    rm -f \$SYS\/kindle-screen.stale$/ { on = 1 } on { print } on && /will not be written back/ { seen = 1 } on && seen && /^    fi$/ { exit }' $F > $T/mark.sh
    [ -s $T/mark.sh ] || bad "$h: mark block not found"
    run() { SYS=$T/sys VD_INSTALL_LOG=$T/install-detail.log VD_AUTOUPDATE=$1 VD_SCREEN_INSTALLER=$2 sh -c 't() { :; }; stat() { command stat -c %Y "$3" 2>/dev/null || command stat -f %m "$3" 2>/dev/null; }; . '$T'/mark.sh'; }   # stat 垫一层：Mac 上的 stat 不认 -c（设备上是 BusyBox，认）
    old() { touch -t 202601010000 $T/install-detail.log; }
    # 新安装器带了标记：做记号（不管日志新旧）
    old; rm -f $T/sys/kindle-screen.stale; run 0 1; [ -f $T/sys/kindle-screen.stale ] && ok "$h: the installer says its page is on screen: marked stale" || bad "$h: not marked with VD_SCREEN_INSTALLER=1"
    # 老安装器没有标记，但安装日志两分钟内刚写过（安装器启动我们后十来秒就退出了：不能靠“进程还活着”）：做记号
    : > $T/install-detail.log; rm -f $T/sys/kindle-screen.stale; run 0 ""; [ -f $T/sys/kindle-screen.stale ] && ok "$h: old installer, install log written just now (installer already gone): marked stale" || bad "$h: not marked after a fresh install log"
    # 后台自动更新：屏上是 Kindle 界面，不做记号，旧记号清掉
    : > $T/install-detail.log; : > $T/sys/kindle-screen.stale; run 1 ""; [ ! -f $T/sys/kindle-screen.stale ] && ok "$h: background auto update: not marked, old mark cleared" || bad "$h: marked on auto update"
    # 平时从书库启动：安装日志是很久以前的，不做记号
    old; : > $T/sys/kindle-screen.stale; run 0 ""; [ ! -f $T/sys/kindle-screen.stale ] && ok "$h: normal start (old install log): old mark cleared" || bad "$h: stale mark kept on a normal start"
    rm -f $T/install-detail.log; run 0 ""; [ ! -f $T/sys/kindle-screen.stale ] && ok "$h: no install log at all: not marked" || bad "$h: marked without an install log"
    # 启动途中画过我们自己的提示页（扩大存储空间、检查离线更新包）：做记号；splash / vd_notice 都要记下来
    old; export OWN_PAGE=1; run 0 ""; unset OWN_PAGE; [ -f $T/sys/kindle-screen.stale ] && ok "$h: our own notice was on screen: marked stale" || bad "$h: own notice not marked"
    [ "$(grep -c '^splash() { OWN_PAGE=1;\|^    t "notice: $2"; OWN_PAGE=1$' host/$h/boot/lib/common.sh)" = 2 ] && ok "$h: splash and vd_notice record it" || bad "$h: splash / vd_notice do not record the notice"
    rm -rf $T
    # 顺序：先存画面，再做记号；回去时有记号就不 dd 写回、清屏，awesome 放开以后让 X 重画并删记号
    a=$(grep -n 'dd if=/dev/fb0 of=$SYS/kindle-screen.raw' $F | cut -d: -f1); b=$(grep -n '^    rm -f $SYS/kindle-screen.stale$' $F | cut -d: -f1)
    [ -n "$a" ] && [ -n "$b" ] && [ $((a + 6)) = "$b" ] && ok "$h: marked right after the screen is saved" || bad "$h: mark position ($a $b)"
    c=$(grep -n '_fw_stale=; \[ -f $SYS/kindle-screen.stale \] && _fw_stale=1' $F | cut -d: -f1)
    d=$(awk -v n="$c" 'NR > n && /elif \[ -f \$SYS\/kindle-screen.raw \] && \[ -n "\$1" \]; then/ { print NR; exit }' $F)
    e=$(awk -v n="$c" 'NR > n && /^    killall -CONT awesome 2>\/dev\/null$/ { print NR; exit }' $F)
    g=$(awk -v n="$c" 'NR > n && /DISPLAY=:0 xrefresh/ { print NR; exit }' $F)
    [ -n "$c" ] && [ -n "$d" ] && [ -n "$e" ] && [ -n "$g" ] && [ "$c" -lt "$d" ] && [ "$d" -lt "$e" ] && [ "$e" -lt "$g" ] && [ $((g - e)) -le 4 ] && ok "$h: return: no write-back when stale; X redraws after awesome is resumed" || bad "$h: return wiring ($c $d $e $g)"
    sh -n $F || bad "$h: syntax"
done
# 两个安装器启动 VeraDroid 时都带上标记；启动脚本用完就 unset
grep -q 'VD_SCREEN_INSTALLER=$_vsa_s setsid sh "$VD/boot/veradroid.sh" home' cloud/static/bootstrap.sh && ok "bootstrap.sh passes VD_SCREEN_INSTALLER" || bad "bootstrap.sh does not pass the mark"
[ "$(grep -c 'VD_SCREEN_INSTALLER=$(vd_scr) setsid sh "$VD/boot/veradroid.sh" home' cloud/static/bootstrap-legacy.sh)" = "$(grep -c 'setsid sh "$VD/boot/veradroid.sh" home' cloud/static/bootstrap-legacy.sh)" ] && grep -q '^vd_scr() {' cloud/static/bootstrap-legacy.sh && ok "bootstrap-legacy.sh passes it on every start" || bad "bootstrap-legacy.sh: some start without the mark"
for v in "1::1" ":1:0" "1:1:0" "::0"; do on=${v%%:*}; r=${v#*:}; au=${r%%:*}; want=${r#*:}
    got=$(VP_ON=$on VD_AUTOUPDATE=$au sh -c "$(sed -n '/^vd_scr() {/p' cloud/static/bootstrap-legacy.sh); vd_scr")
    [ "$got" = "$want" ] && ok "vd_scr: progress page ${on:-off}, auto ${au:-0} -> $want" || bad "vd_scr VP_ON=$on auto=$au: $got"
done
for h in pw6 k49 legacy; do grep -q '^unset VD_SCREEN_INSTALLER' host/$h/boot/veradroid.sh && ok "$h: veradroid.sh drops the mark after saving the screen" || bad "$h: mark not dropped"; done
[ $fail = 0 ] && echo "installer-screen-stale-test: PASS" || { echo "installer-screen-stale-test: FAIL"; exit 1; }
