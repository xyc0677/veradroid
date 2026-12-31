#!/bin/sh
# 开机后的设置合成一次 Java（ab_batch）、第一次开机的交换文件推迟到桌面出来以后（2026-12-27）。三条发行线各跑一遍。
cd "$(dirname "$0")/.." || exit 1
if [ -z "$1" ]; then
    f=0; for e in pw6 k49 legacy; do sh "$0" $e || f=1; done
    [ $f = 0 ] && echo "first-boot-batch-test: PASS"; exit $f
fi
E=$1; T=$(mktemp -d); trap 'rm -rf "$T"' EXIT; f=0
bad() { echo "FAIL [$E] $*"; f=1; }
A=host/$E/boot/lib/afterboot.sh; M=host/$E/boot/lib/memory.sh
sed -n '/^ab_batch() {/,/^}/p' $A > $T/b.sh; sed -n '/^swapfile_on() {/,/^}/p; /^swapfile_fill() {/,/^}/p; /^swapfile_late() {/,/^}/p' $M > $T/s.sh
[ -s $T/b.sh ] && [ -s $T/s.sh ] || bad "functions not found"
VD=$T/vd; SYS=$T/sys; W=$T/w; LOG=$T/log; mkdir -p $VD/bin $SYS $W; : > $LOG
t() { echo "$*"; }   # 真的 t 就是写标准输出：混进 get 的结果里要能查出来
exec 2>>$LOG
. $T/b.sh
# ---- 批处理：做完了不再逐条做；get 的结果原样给出，结束行不给
echo jar > $VD/bin/vdbatch.jar
adb_sh() { case "$1" in *VdBatch) cat > $T/in; printf 'a.b/.C\r\nnull\r\nvdbatch: done 3 1 50\r\n' ;; *) echo "$1" >> $T/old ;; esac; }
: > $T/old
o=$(printf 'settings get secure x\nsettings get secure y\npm disable-user --user 0 p.q\n' | ab_batch)
[ "$o" = "$(printf 'a.b/.C\nnull')" ] || bad "get output: $o"
[ ! -s $T/old ] || bad "commands repeated after a finished batch"
grep -q 'pm disable-user --user 0 p.q' $T/in || bad "stdin not passed"
grep -q 'batch: 3 done, 1 not applicable, 50 ms' $LOG || bad "log line: $(cat $LOG)"
cmp -s $VD/bin/vdbatch.jar $SYS/data/local/tmp/vdbatch.jar || bad "jar not copied"
# ---- 没跑完：逐条做一遍，条件写法也对
settings() { [ "$1" = get ] && { eval "echo \${v_$3:-null}"; return; }; echo "$*" >> $T/did; }
pm() { echo "pm $*" >> $T/did; }
adb_sh() { case "$1" in *VdBatch) cat >/dev/null; echo boom ;; *) eval "$1" ;; esac; }
v_a=1; v_b=0.5; v_c=; v_d=1.0; : > $T/did
printf 'settings put global k v\ndefault global a 0 1,1.0\ndefault global b 0 1,1.0\ndefault global c 0 1,1.0\ndefault global d 0 1,1.0\npm disable-user --user 0 p.q\n' | ab_batch
[ "$(cat $T/did)" = "$(printf 'put global k v\nput global a 0\nput global c 0\nput global d 0\npm disable-user --user 0 p.q')" ] || bad "fallback: $(cat $T/did)"
rm -f $VD/bin/vdbatch.jar; : > $T/did; echo 'pm enable x' | ab_batch; [ "$(cat $T/did)" = "pm enable x" ] || bad "no jar: fallback"
# ---- 交换文件：zram 开着就推迟；没有 zram 马上建；推迟的后来真的建出来
. $T/s.sh
swapfile_mb() { echo 8; }
swapon() { :; }; mkswap() { :; }; swapon_prio() { echo "on $2" >> $T/sw; }; sleep() { :; }; touch() { command touch "$@"; }
df() { printf 'x\nx 9 9 9999 1%% /\n'; }
ab_stopping() { [ -f $T/stopping ]; }
stat() { [ -f "$3" ] || return 1; wc -c < "$3" | tr -d ' '; }
grep() { case "$*" in *"^/dev/zram"*) [ -f $T/zram ] ;; *"/proc/swaps"*) return 1 ;; *) command grep "$@" ;; esac; }
cat() { case "$1" in /proc/*) echo 60 ;; *) command cat "$@" ;; esac; }
: > $W/zram.state
: > $T/zram; swapfile_on >/dev/null
[ -f $W/swapfile.defer ] && [ ! -e $SYS/vdswap.img ] || bad "zram on: the file must wait"
swapfile_late >/dev/null
[ ! -f $W/swapfile.defer ] && [ "$(wc -c < $SYS/vdswap.img | tr -d ' ')" = 8388608 ] && command grep -q vdswap $T/sw || bad "late file not created / not switched on"
rm -f $W/swapfile.defer; swapfile_on >/dev/null; [ ! -f $W/swapfile.defer ] || bad "an existing file must be used right away"
rm -f $SYS/vdswap.img $T/zram; swapfile_on >/dev/null; [ -f $SYS/vdswap.img ] && [ ! -f $W/swapfile.defer ] || bad "no zram: create at once"
rm -f $SYS/vdswap.img; : > $T/stopping; swapfile_late >/dev/null; [ ! -e $SYS/vdswap.img ] || bad "stopping: half a file left"
unset -f grep cat stat df sleep touch
# ---- 开机那一段不再一条一条起 Java
sed -n '/^    if \[ -n "$AB_ONCE" \]; then$/,/^    fi$/p' $A | grep "adb_sh ['\"]\(settings\|pm\|for\)" && bad "still one JVM per setting"
grep -q 'swapfile.defer" \] && ( sleep 180 </dev/null >/dev/null 2>&1;' $A || bad "late swap file is not started, or its wait holds the log"
if [ -f host/$E/bin/vdbatch.jar ]; then [ "$(dd if=host/$E/bin/vdbatch.jar bs=2 count=1 2>/dev/null)" = PK ] || bad "vdbatch.jar is not a jar"; else bad "host/$E/bin/vdbatch.jar missing"; fi
# ---- 第三方蓝牙程序连的翻页器也要接（#604：以前检测到 kindle-hid-passthrough 就不起桥，得手动写 BT_BRIDGE=1）
grep -v '^ *#' host/$E/boot/lib/bt.sh host/$E/boot/lib/watchdog.sh | grep -q "pgrep.*hid-passthrough" && bad "the key bridge is skipped when kindle-hid-passthrough runs"
[ $f = 0 ]
