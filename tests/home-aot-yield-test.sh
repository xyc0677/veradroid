#!/bin/sh
# 开机后给桌面编译的那一次给安装让路：compile_preempt 停掉它并留记号，home_aot 等安装完重编
cd "$(dirname "$0")/.." || exit 1
fail=0; is() { if [ "$2" = "$3" ]; then echo "ok: $1"; else echo "FAIL: $1: [$2] != [$3]"; fail=1; fi; }
for A in pw6 k49 legacy; do
B=host/$A/boot/lib; T=$(mktemp -d) || exit 1; W=$T/w; X=$W/kfb; SYS=$T/sys; mkdir -p "$X/ctl" "$SYS/data/dalvik-cache/arm" "$T/proc/70/fd" "$T/proc/71/fd"
sed -n '/^compile_preempt() {/,/^}/p' $B/compile.sh | sed "s#/proc/#$T/proc/#g" > "$T/f.sh"; . "$T/f.sh"
pgrep() { [ "$1" = dex2oat ] && echo "$PIDS"; }; kill() { echo "kill $*" >> "$T/log"; }
printf 'dex2oat\0--zip-location=/system/priv-app/VeraHome/VeraHome.apk\0' > "$T/proc/70/cmdline"
printf 'dex2oat\0--zip-location=/data/app/com.x.y-1/base.apk\0' > "$T/proc/71/cmdline"
PIDS=70; : > "$T/log"; r=$(compile_preempt); is "$A 不是开机后那次（没有 aot.pid）：系统应用不碰" "$r$(cat "$T/log")" ""
echo 5 > "$W/aot.pid"; r=$(compile_preempt); is "$A 桌面那次：停掉，不当成已安装应用上报" "$r|$(cat "$T/log")|$([ -f "$W/aot.abort" ] && echo mark)" "|kill -9 70|mark"
PIDS=71; : > "$T/log"; rm -f "$W/aot.abort"; r=$(compile_preempt); is "$A 普通应用照旧" "$r|$(cat "$T/log")|$([ -f "$W/aot.abort" ] && echo mark)" "com.x.y|kill -9 71|"
unset -f pgrep kill; rm -f "$W/aot.pid"
# home_aot：第一次被停，安装还在（compile_held 两轮），之后重编成功
sed -n '/^home_aot() {/,/^}/p' $B/afterboot.sh | sed "s#/proc/#$T/none/#g; s#cut -d' ' -f1 $T/none/uptime#echo 1#g; s#read -r ah _ < $T/none/self/stat#ah=1#" > "$T/h.sh"; . "$T/h.sh"
home_aot_busy() { return 1; }; pidof() { return 1; }; sleep() { echo "sleep $1" >> "$T/log"; }; t() { echo "$*" >> "$T/tl"; }; compile_babysit() { :; }
compile_held() { [ -s "$T/held" ] || return 1; sed -i.bak 1d "$T/held"; return 0; }
adb_sh() { echo "$*" >> "$T/cmds"; case "$*" in *veradroid.home) if [ ! -f "$T/one" ]; then : > "$T/one"; : > "$W/aot.abort"; printf 'a\nb\n' > "$T/held"; echo Failure; else echo Success; fi ;; *) echo Success ;; esac; }
for n in VeraHome VeraIME; do printf 'x\0compiler-filter\0verify-profile\0' > "$SYS/data/dalvik-cache/arm/system@priv-app@$n@$n.apk@classes.dex"; done
: > "$T/log"; : > "$T/tl"; home_aot 2>/dev/null
is "$A 桌面编了两次、输入法一次" "$(grep -c 'veradroid.home' "$T/cmds")/$(grep -c 'veradroid.ime' "$T/cmds")" 2/1
is "$A 等安装放手再编" "$(grep -c 'sleep 10' "$T/log")" 2
is "$A 日志" "$(grep -c 'stopped so an install can run (1)' "$T/tl")/$(grep -c 'com.veradroid.home .*Success' "$T/tl")" 1/1
unset -f home_aot_busy pidof sleep t compile_babysit compile_held adb_sh; rm -rf "$T"
done
exit $fail
