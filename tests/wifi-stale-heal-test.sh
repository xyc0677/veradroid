#!/bin/sh
# #736：锁屏关着 Wi-Fi 时强制重启，disableInterfaces.wifi=1 和 wifid enable=0 留在 Kindle 里、标记没了：启动和卸载时要还给 Kindle
cd "$(dirname "$0")/.." || exit 1
fail=0; is() { if [ "$2" = "$3" ]; then echo "ok: $1"; else echo "FAIL: $1: [$2] != [$3]"; fail=1; fi; }
for A in pw6 k49 legacy; do
T=$(mktemp -d) || exit 1; W=$T/w; mkdir -p "$W" "$T/bin"
cat > "$T/bin/lipc-hash-prop" <<Y
#!/bin/sh
i=\$(cat); [ -n "\$i" ] && { echo "\$i" | sed -n 's/.*wifi = (\([01]\)).*/\1/p' > $T/dis; exit 0; }
printf 'Hash Index: 0\n\twan = (0)\n\twifi = (%s)\n' "\$(cat $T/dis)"
Y
cat > "$T/bin/lipc-get-prop" <<Y
#!/bin/sh
case "\$*" in *wirelessEnable*) cat $T/air ;; *wifid*enable*) cat $T/wifid ;; esac
Y
cat > "$T/bin/lipc-set-prop" <<Y
#!/bin/sh
for v; do :; done
case "\$*" in *wirelessEnable*) echo \$v > $T/air ;; *wifid*enable*) echo \$v > $T/wifid ;; esac
Y
chmod +x "$T"/bin/*
{ echo 'vd_timeout() { shift; "$@"; }'; for f in wifi_dis; do grep "^$f() {" host/$A/boot/lib/common.sh; done
  for f in wifi_state wifi_set wifi_wifid_heal wifi_stale_heal wifi_restore_iface; do sed -n "/^$f() {/,/^}/p" host/$A/boot/lib/common.sh; done; } > "$T/f.sh"
r() { echo $1 > $T/dis; echo $2 > $T/air; echo $3 > $T/wifid; ( PATH=$T/bin:$PATH; t() { echo "$*" >> $T/log; }; . "$T/f.sh"; wifi_stale_heal </dev/null ); echo "$(cat $T/dis)/$(cat $T/air)/$(cat $T/wifid)"; }
is "$A 强制重启留下的：接口放开、wifid 打开" "$(r 1 1 0)" 0/1/1
is "$A 只剩 wifid 停着" "$(r 0 1 0)" 0/1/1
is "$A 正常：不动" "$(r 0 1 1)" 0/1/1
is "$A 用户开着飞行模式：不打开" "$(r 0 0 0)" 0/0/0
is "$A 飞行模式 + 接口残留：接口放开，飞行模式不动" "$(r 1 0 0)" 0/0/0
touch "$W/wifi.useroff"; is "$A 用户刚在 VeraDroid 里关的：不动" "$(r 1 1 0)" 1/1/0
is "$A 启动、卸载都接上" "$(grep -c '^( wifi_stale_heal' host/$A/boot/veradroid.sh)/$(grep -c '^wifi_stale_heal' host/$A/boot/uninstall.sh)" 1/1
rm -rf "$T"
done
F=$(find . -name VeraDroid-WiFi-Fix.sh -not -path './.git/*' | head -1)
is "单独的修复脚本：不依赖 VeraDroid" "$(grep -cE '/veradroid/|boot/lib' "$F")" 0
exit $fail
