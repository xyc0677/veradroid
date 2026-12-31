#!/bin/sh
# Name: 修复 Kindle Wi-Fi
# Author: ajie / wenjin.jp
# DontUseFBInk
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Kindle 设置里 Wi-Fi 显示开着，却搜不到网络、重启也不好：锁屏省电关掉 Wi-Fi 接口的时候死机或被强制重启，关闭状态留在了 Kindle 里（#736）。
# 不需要装着 VeraDroid（卸载以后也能用）。只改 Kindle 自己的三个 Wi-Fi 开关，不删任何东西；结果写到 documents 里的 veradroid-wifi.txt。
# 用法：放进 Kindle 的 documents 文件夹，在书库里点开。
{
PATH=/usr/bin:/bin:/usr/sbin:/sbin:$PATH; export PATH
trap '' PIPE
US=${US:-/mnt/us}; [ -d "$US/documents" ] || US=/mnt/base-us
R=$US/documents/veradroid-wifi.txt
to() { _n=$1; shift; if command -v timeout >/dev/null 2>&1; then timeout "$_n" "$@" 2>/dev/null || timeout -t "$_n" "$@" 2>/dev/null; else "$@" 2>/dev/null; fi; }
dis() { lipc-hash-prop com.lab126.cmd disableInterfaces </dev/null 2>/dev/null | sed -n "s/^[[:space:]]*$1 = (\([0-9]*\)).*/\1/p" | head -1; }
wlan() { for _d in wlan0 mlan0; do [ -d /sys/class/net/$_d ] && { echo $_d; return; }; done; echo none; }
st() { echo "interface_disabled=$(dis wifi) wireless=$(lipc-get-prop com.lab126.cmd wirelessEnable 2>/dev/null) wifid=$(lipc-get-prop com.lab126.wifid enable 2>/dev/null) device=$(wlan) state=$(lipc-get-prop -s com.lab126.wifid cmState 2>/dev/null)"; }
FB=; for c in /mnt/us/libkh/bin/fbink /var/local/kmc/bin/fbink /mnt/us/koreader/fbink "$(command -v fbink 2>/dev/null)"; do [ -n "$c" ] && [ -x "$c" ] && "$c" -e >/dev/null 2>&1 && { FB=$c; break; }; done
FT=; for f in /usr/java/lib/fonts/STHeitiMedium.ttf /usr/java/lib/fonts/STSongMedium.ttf; do [ -f "$f" ] && { FT=$f; break; }; done
say() { # 中文 英文 行号
    echo "$1" >> "$R" 2>/dev/null
    if [ -n "$FB" ] && [ -n "$FT" ] && "$FB" -q -t regular="$FT",px=40,top=$((120 + $3 * 90)),left=40,right=40 "$1" >/dev/null 2>&1; then return 0; fi
    eips 1 $((4 + $3 * 2)) "$2" >/dev/null 2>&1 || true
}
{ echo "== $(date) $(uname -r)"; cat /etc/prettyversion.txt 2>/dev/null | head -1; } > "$R" 2>/dev/null
B=$(st); echo "before: $B" >> "$R"
eips -c >/dev/null 2>&1 || true
say "正在检查 Kindle 的 Wi-Fi…" "Checking Kindle Wi-Fi..." 0
[ -n "$(dis wifi)" ] && { _w=$(dis wan); echo "{ wan = (${_w:-0}), wifi = (0) }" | lipc-hash-prop com.lab126.cmd disableInterfaces >/dev/null 2>&1; }
[ "$(lipc-get-prop com.lab126.cmd wirelessEnable 2>/dev/null)" = 0 ] && lipc-set-prop -i com.lab126.cmd wirelessEnable 1 >/dev/null 2>&1
sleep 2
[ "$(lipc-get-prop com.lab126.wifid enable 2>/dev/null)" = 1 ] || lipc-set-prop -i com.lab126.wifid enable 1 >/dev/null 2>&1
i=0; while [ $i -lt 20 ]; do [ "$(wlan)" != none ] && break; sleep 1; i=$((i + 1)); done
lipc-set-prop com.lab126.cmd ensureConnection wifi >/dev/null 2>&1 || true
sleep 6; A=$(st); echo "after: $A" >> "$R"
{ echo "-- modules"; lsmod 2>/dev/null | grep -iE "wlan|wmt|ath|brcm|bcmdhd|mlan|moal|8821|8723" ; echo "-- net"; ls /sys/class/net | tr '\n' ' '; echo; echo "-- bluetooth"; lipc-get-prop com.lab126.btfd BTstate 2>/dev/null
  echo "-- kernel"; dmesg 2>/dev/null | grep -iE "wlan|wmt|wifi" | sed 's/\([0-9a-fA-F][0-9a-fA-F]:\)\{5\}[0-9a-fA-F][0-9a-fA-F]/xx:xx/g; s/[Ss][Ss][Ii][Dd][^,]*/ssid=x/g' | tail -30; } >> "$R" 2>/dev/null
case "$B" in
    interface_disabled=1*|*wireless=0*|*wifid=0*) _d=1 ;;
    *) _d=0 ;;
esac
if [ "$(wlan)" != none ] && [ $_d = 1 ]; then say "已修好：Wi-Fi 开关之前卡在关闭状态。请到 Kindle 设置里选网络。" "FIXED. Choose a network in Kindle Settings." 1
elif [ "$(wlan)" != none ]; then say "Wi-Fi 开关是正常的，没有需要改的。" "Wi-Fi switches are normal. Nothing changed." 1
else say "开关已经打开，但没找到 Wi-Fi 网卡。请长按电源键 40 秒重启，再点一次这个脚本。" "No Wi-Fi device. Hold power 40s, then run again." 1; fi
say "还不行的话，把 documents 里的 veradroid-wifi.txt 发给我们。" "If not solved, send documents/veradroid-wifi.txt" 3
sync
exit 0
}
