#!/bin/sh
# #837–#840（完整版 PW6）：系统镜像里的以太网服务报“以太网”。ethwifi_prepare 换成报 Wi-Fi 的一份、留 .vdorig；不认得的镜像不动；
# 包坏了照原样；ETH_WIFI=0 换回；5.17（没有 odex、用随包 jar）的旧 jar 换新并清编译缓存。
cd "$(dirname "$0")/.." || exit 2
fail=0; F() { echo "FAIL: $*"; fail=1; }
C=host/pw6/boot/lib/container.sh; B=host/pw6/bin; Z=$B/ethernet-service-wifi.odex.gz; J=$B/ethernet-service-hostnet.jar
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
grep '^ETHWIFI_' $C > $T/var.sh; awk '/^ethwifi_md5\(\)/{print; next} /^ethwifi_prepare\(\) \{/{f=1} f{print} f&&/^}/{exit}' $C > $T/fn.sh
. $T/var.sh; . $T/fn.sh
[ "$(gunzip -c $Z | md5sum | cut -c1-32)" = "$ETHWIFI_NEW" ] || F "odex 的 md5 和脚本里写的不一致"
[ "$(md5sum < $J | cut -c1-32)" = "$ETHWIFI_HNNEW" ] || F "jar 的 md5 和脚本里写的不一致"
unzip -p $J classes.dex > $T/j.dex 2>/dev/null && grep -q WIFI $T/j.dex && grep -q /dev/kfb/hostnet $T/j.dex || F "jar 里缺 WIFI 或 hostnet"
a=$(grep -n '^    anrfix_prepare' $C | cut -d: -f1); e=$(grep -n '^    ethwifi_prepare' $C | cut -d: -f1); [ "$e" = $((a + 1)) ] || F "display_prepare 里没有调用"
VD=$T/vd; SYS=$T/sys; R=$T/r; mkdir -p $VD/bin $SYS/data/dalvik-cache/arm $R/system/framework/oat/arm; cp $Z $J $VD/bin/
O=$R/$ETHWIFI_O; JJ=$R/$ETHWIFI_J; echo image > $O; echo stub > $JJ; t() { echo "$*" >> $T/log; }
r() { : > $T/log; ethwifi_prepare; }
r; [ "$(cat $O)" = image ] && [ ! -s $T/log ] || F "不认得的镜像也动了"
ETHWIFI_ORIG=$(ethwifi_md5 $O)
echo junk > $VD/bin/ethernet-service-wifi.odex.gz; r; [ "$(cat $O)" = image ] && [ ! -e $O.new ] && grep -q "image copy kept" $T/log || F "包坏了没有照原样"
cp $Z $VD/bin/; r; [ "$(ethwifi_md5 $O)" = $ETHWIFI_NEW ] && [ "$(cat $O.vdorig)" = image ] || F "没有换上 / 没留原件"
r; [ ! -s $T/log ] || F "已经换好又动了一次"
ETH_WIFI=0; r; [ "$(cat $O)" = image ] && [ ! -e $O.vdorig ] || F "ETH_WIFI=0 没有换回"
ETH_WIFI=1; rm -f $O; echo old > $JJ; ETHWIFI_HNOLD=$(ethwifi_md5 $JJ); K=$SYS/data/dalvik-cache/arm/system@framework@ethernet-service.jar@classes.dex; : > $K
r; [ "$(ethwifi_md5 $JJ)" = $ETHWIFI_HNNEW ] && [ ! -e $K ] || F "5.17 的旧 jar 没有换新"
[ $fail = 0 ] && echo "=== eth-wifi-test: PASS ===" || { echo "=== eth-wifi-test: FAIL ==="; exit 1; }
