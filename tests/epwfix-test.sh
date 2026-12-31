#!/bin/sh
# EventHub 输入设备不挂唤醒源（host/*/boot/lib/container.sh epwfix_*，perf/battery #427）：libinputflinger.so 的副本只在
# 已知偏移上 20 字节上下文完全对上时把 movt r1,#0x2000 换成 nop.w；镜像里的原文件不动；EPW_FIX=0 / 对不上 / 没有库时什么都不做。
# 两种镜像（kindle / kindle32）各一个偏移都要认；三条线的实现一致；源码修复在 small-patches.py。
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
for h in pw6 k49 legacy; do
    c=host/$h/boot/lib/container.sh
    grep -q '^    epwfix_prepare ' $c || fail "$c: container_start does not call epwfix_prepare"
    grep -q '^        epwfix_mount ' $c || fail "$c: run_in_ns does not call epwfix_mount"
    # 必须在 alarmfix_prepare 之后（用它的 alarmfix_hex / alarmfix_put），绑定在 alarmfix_mount 之后
    awk '/^    alarmfix_prepare /{a=NR} /^    epwfix_prepare /{e=NR} END{exit !(a && e > a)}' $c || fail "$c: epwfix_prepare not after alarmfix_prepare"
    sed -n '/^EPWFIX_LIB=/,/^# 待机耗电/p' $c > /tmp/vd-ew.$$.$h
done
cmp -s /tmp/vd-ew.$$.pw6 /tmp/vd-ew.$$.k49 && cmp -s /tmp/vd-ew.$$.pw6 /tmp/vd-ew.$$.legacy || { rm -f /tmp/vd-ew.$$.*; fail "epwfix differs between hosts"; }
rm -f /tmp/vd-ew.$$.*
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
hexput() { printf "$(awk -v s="$2" 'BEGIN{h="0123456789abcdef";s=tolower(s);for(i=1;i<=length(s);i+=2){v=(index(h,substr(s,i,1))-1)*16+index(h,substr(s,i+1,1))-1;printf "\\%03o",v}}')" | dd of="$1" bs=1 seek="$3" conv=notrunc 2>/dev/null; }
mk() {   # mk <file> <20 字节 hex> <offset>：267876 字节的文件，在 offset 放这 20 字节
    mkdir -p "${1%/*}"; dd if=/dev/zero of="$1" bs=267876 count=1 2>/dev/null; hexput "$1" "$2" "$3"
}
run() { R=$T/r W=$T/w sh -c 't() { echo "LOG $*"; }; eval "$(sed -n "/^ALARMFIX_LIB=/,/^alarmfix_mount()/p;/^EPWFIX_LIB=/,/^epwfix_mount()/p" host/pw6/boot/lib/container.sh | grep -v "^alarmfix_mount()\|^epwfix_mount()")"; '"$1"; }
OLD=01214246c2f2000143f9cf0a96f86101002808bf
NEW=01214246aff3008043f9cf0a96f86101002808bf
L=$T/r/system/lib/libinputflinger.so
mkdir -p $T/w
for off in 125594 125738; do    # kindle（pw6 / k49 / Mini a7、k49）、kindle32（legacy / Mini a9）
    rm -rf $T/w/epwfix
    mk $L $OLD $off
    before=$(cksum < $L)
    out=$(run epwfix_prepare)
    case "$out" in *"LOG epwfix: input devices without EPOLLWAKEUP"*) ;; *) fail "$off: prepare did not patch: $out" ;; esac
    [ "$(cksum < $L)" = "$before" ] || fail "$off: the image's own library was changed"
    [ "$(wc -c < $T/w/epwfix/lib.so | tr -d ' ')" = 267876 ] || fail "$off: copy has another size"
    [ "$(run "alarmfix_hex \$W/epwfix/lib.so $off 20")" = $NEW ] || fail "$off: movt not replaced by nop.w"
    [ "$(cat $T/w/epwfix/off)" = $off ] || fail "$off: offset not recorded for epwfix_mount"
    cmp -l $L $T/w/epwfix/lib.so | wc -l | tr -d ' ' | grep -qx 3 || fail "$off: more than the 3 differing bytes of the movt changed"
done
# EPW_FIX=0、已修好的库（nop.w 已在）、偏移不对、没有库：都不做副本
mk $L $OLD 125594
out=$(EPW_FIX=0 run epwfix_prepare); [ -e $T/w/epwfix ] && fail "EPW_FIX=0 still made a copy"
mk $L $NEW 125594
out=$(run epwfix_prepare); [ -e $T/w/epwfix ] && fail "patched an already fixed library"
mk $L $OLD 125600
out=$(run epwfix_prepare); [ -e $T/w/epwfix ] && fail "patched a library at an unknown offset"
rm -f $L
out=$(run epwfix_prepare); [ -e $T/w/epwfix ] && fail "made a copy without a library"
# 源码修复（以后的镜像）
grep -q 'inputflinger/EventHub.cpp' android/small-patches.py || fail "small-patches.py has no EventHub EPOLLWAKEUP fix"
echo "epwfix: ok"
