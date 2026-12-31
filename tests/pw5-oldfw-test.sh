#!/bin/sh
# Installer firmware floor (cloud/static/bootstrap.sh): PW5 from 5.16 (all 5.16.x, armhf and soft-float armel, owner 2026-11-19);
# below 5.17 the kernel must have binder; other models still need 5.17.
cd "$(dirname "$0")/.." || exit 2
T=${TMPDIR:-/tmp}/vd-oldfw.$$; mkdir -p $T; trap 'rm -rf $T' EXIT
awk '/fwmin=5017000; fwmin_s=5.17/ { on = 1 } on { print } on && /没有 binder，VeraDroid 不能运行/ { getline; print; exit }' cloud/static/bootstrap.sh |
    sed -e "s#/proc/misc#$T/misc#g" -e "s#/dev/binder#$T/binder#g" > $T/gate.sh
grep -q 'fwmin=5016000' $T/gate.sh || { echo "FAIL: firmware block not found"; exit 1; }
fail=0
run() { # model fw binder(1|0) want(ok|old|nobinder)
    if [ "$3" = 1 ]; then echo '123 binder' > $T/misc; else : > $T/misc; fi
    got=$(MODEL=$1 FW=$2 sh -c 'die() { echo "$*"; exit 1; }; fwn=$(printf "%s\n" "$FW" | awk -F. "{printf \"%d%03d%03d\", \$1, \$2, \$3}"); . '$T/gate.sh'; echo OK')
    case "$4:$got" in ok:OK|old:*太旧*|nobinder:*binder*) echo "ok   $1 $2 binder=$3 -> $4" ;; *) echo "FAIL $1 $2 binder=$3: $got"; fail=1 ;; esac
}
run pw5 5.16.2.1.1 1 ok
run pw5 5.16.21 1 ok
run pw5 5.16.21 0 nobinder
run pw5 5.15.1 1 old
run pw5 5.17.1 0 ok
run kt6 5.16.21 1 old
run pw6 5.19.5 1 ok
# 已经装着并且开过机（version 文件 + state/boot-ok）的机器：低于下限也继续更新（12-26 一台 Scribe 5.16.1.3 装着 2.10.168 更新被拦）；
# 只有 version 没有 boot-ok（装了但从没开机成功）照旧拒绝；带了标记的 PW5 没有 binder 仍然拒绝
mkdir -p $T/vd/state; echo 2.10.168 > $T/ver
runhad() { # model fw bootok(1|0) binder want
    if [ "$3" = 1 ]; then : > $T/vd/state/boot-ok; else rm -f $T/vd/state/boot-ok; fi
    if [ "$4" = 1 ]; then echo '123 binder' > $T/misc; else : > $T/misc; fi
    got=$(MODEL=$1 FW=$2 VERSION_FILE=$T/ver VD=$T/vd sh -c 'die() { echo "$*"; exit 1; }; fwn=$(printf "%s\n" "$FW" | awk -F. "{printf \"%d%03d%03d\", \$1, \$2, \$3}"); . '$T/gate.sh'; echo OK')
    case "$5:$got" in ok:*继续更新*OK|old:*太旧*|nobinder:*binder*) echo "ok   installed $1 $2 boot-ok=$3 binder=$4 -> $5" ;; *) echo "FAIL installed $1 $2 boot-ok=$3 binder=$4: $got"; fail=1 ;; esac
}
runhad ks 5.16.1.3 1 1 ok
runhad kt6 5.16.21 1 1 ok
runhad ks 5.16.1.3 0 1 old
runhad pw5 5.15.1 1 0 nobinder
# 系统目录是镜像挂载点、镜像没挂着（VERSION_FILE 那份看不到）：只凭 $VD/version + boot-ok 也认；两份都没有就不认
: > $T/vd/state/boot-ok; echo '123 binder' > $T/misc; echo 2.10.168 > $T/vd/version
got=$(MODEL=ks FW=5.16.1.3 VERSION_FILE=$T/nosuch/version VD=$T/vd sh -c 'die() { echo "$*"; exit 1; }; fwn=5016001; . '$T/gate.sh'; echo OK')
case "$got" in *继续更新*OK) echo "ok   installed (image not mounted, only \$VD/version) ks 5.16.1.3 -> ok" ;; *) echo "FAIL only \$VD/version must count as installed: $got"; fail=1 ;; esac
rm -f $T/vd/version
got=$(MODEL=ks FW=5.16.1.3 VERSION_FILE=$T/nosuch/version VD=$T/vd sh -c 'die() { echo "$*"; exit 1; }; fwn=5016001; . '$T/gate.sh'; echo OK')
case "$got" in *太旧*) echo "ok   boot-ok but no version file anywhere ks 5.16.1.3 -> old" ;; *) echo "FAIL boot-ok without any version file must still be refused: $got"; fail=1 ;; esac
got=$(MODEL=ks FW=5.18.1 VERSION_FILE=$T/ver VD=$T/vd sh -c 'die() { echo "$*"; exit 1; }; fwn=5018001; . '$T/gate.sh'; echo OK')
[ "$got" = OK ] && echo "ok   installed ks 5.18.1: no notice" || { echo "FAIL installed ks 5.18.1 must pass silently: $got"; fail=1; }
[ $fail = 0 ] && echo "pw5-oldfw: ok"; exit $fail
