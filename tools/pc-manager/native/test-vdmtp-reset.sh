#!/bin/sh
# 用假 libusb（fake-libusb.c）跑真的 libmtp + vdmtp.c：各种情况下都不能重置 Kindle 的 USB（反馈 #548）。
# 用法：sh native/test-vdmtp-reset.sh <build-vdmtp-mac.sh 的工作目录> [vdmtp.c]。build-vdmtp-mac.sh 编完会自动跑；只在 macOS 上能跑。
set -u
HERE=$(cd "$(dirname "$0")/.." && pwd); WORK=$1; SRC=${2:-$HERE/native/vdmtp.c}
A=$(uname -m); P=$WORK/prefix-$A; M=$(ls -d "$WORK/src-$A"/libmtp-*/ | head -1)
T=$(mktemp -d) || exit 2; trap 'rm -rf "$T"' EXIT
clang -O1 -Wall -I"$P/include" -I"$P/include/libusb-1.0" -I"$M" -I"$M/src" -o "$T/v" "$SRC" "$HERE/native/fake-libusb.c" "$P/lib/libmtp.a" -liconv || exit 2
bad=0
run() { # 说明 期望输出 期望重置次数 环境变量... -- 参数
    d=$1; want=$2; n=$3; shift 3; ev=
    while [ "$1" != -- ]; do ev="$ev $1"; shift; done; shift
    env $ev "$T/v" "$@" >"$T/out" 2>"$T/err"
    got=$(grep -c FAKE_RESET "$T/err")
    if grep -q "$want" "$T/out" && [ "$got" = "$n" ] && grep -q FAKE_CLOSE_SESSION "$T/err"; then echo "  ok   $d（重置 $got 次）"
    else bad=1; echo "  FAIL $d：重置 $got 次，应为 $n 次"; tail -1 "$T/out"; tail -5 "$T/err"; fi
}
run 'PW6 读信息' '"serial":"FAKE0SERIAL"' 0 FAKE_ANDROID=0 -- info
run 'PW6 自报 android.com' '"serial":"FAKE0SERIAL"' 0 FAKE_ANDROID=1 -- info
run '另一个亚马逊型号' '"pid":7' 0 FAKE_ANDROID=1 FAKE_PID=7 -- info
run '对照：别家安卓设备照旧重置' '"vid":6353' 1 FAKE_ANDROID=1 FAKE_VID=6353 FAKE_PID=20193 -- info
run '锁屏，没有存储' '"error":"nostorage"' 0 FAKE_ANDROID=1 FAKE_NOSTORAGE=1 -- info
run '参数不对' '"error":"usage"' 0 FAKE_ANDROID=1 -- ls
[ $bad = 0 ] && echo 'PASS vdmtp 不重置 Kindle'
exit $bad
