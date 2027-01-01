#!/bin/sh
# 系统盘还挂着、但它自己记了“有错误”（#819 PW5）：启动时卸下来检查修好再挂；在用 / 没错误 / 不是启动时都不动
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok: $1"; }; bad() { echo "FAIL: $1"; fail=1; }
MK=$(command -v mke2fs || echo /sbin/mke2fs); [ -x "$MK" ] || { echo "SKIP: 没有 mke2fs"; exit 0; }
FS=$(command -v e2fsck || echo /sbin/e2fsck)
DIRS="host/pw6/boot/lib host/k49/boot/lib host/legacy/boot/lib"; [ -d host/boot/lib ] && DIRS=host/boot/lib
D=$(mktemp -d); trap 'rm -rf "$D"' EXIT
dd if=/dev/zero of=$D/clean bs=1M count=8 2>/dev/null; "$MK" -q -F -t ext4 -O ^metadata_csum $D/clean
cp $D/clean $D/err; printf '\003' | dd of=$D/err bs=1 seek=1082 conv=notrunc 2>/dev/null   # EXT2_VALID_FS | EXT2_ERROR_FS
cat > $D/one.sh <<'X'
D=$1; SYSTEM_IMG=$2; SYS=$D/sys; W=$D/w; ST_START=$3; t() { echo "$*" >> $D/log; }
grep() { case "$*" in *" $SYS "*) [ -f $D/mounted ]; return ;; esac; command grep "$@"; }
awk() { case "$*" in *index*) cat $D/nested 2>/dev/null ;; *'$2 == m'*) echo /dev/none ;; *) command awk "$@" ;; esac; }
umount() { [ -f $D/busy ] && return 1; echo umount >> $D/seq; rm -f $D/mounted; }
losetup() { :; }; img_loops() { :; }; sync() { :; }
. $D/fn.sh
sm_err_remount
X
for L in $DIRS; do
    sed -n '/^sm_err_flag() {/,/^storage_mount() {/p' $L/common.sh | sed '$d' > $D/fn.sh
    grep -q '^sm_err_remount()' $D/fn.sh || { bad "$L 没有这段"; continue; }
    go() { rm -rf $D/w $D/seq $D/log; mkdir -p $D/w; : > $D/mounted; [ -n "$3" ] && eval "$3"; sh $D/one.sh $D $1 "$2"; rm -f $D/busy $D/nested; [ -f $D/seq ]; }
    go $D/err 1 && ok "$L 有错误：先卸下来" || bad "$L 有错误却没卸"
    go $D/clean 1 && bad "$L 没错误也卸了" || ok "$L 没错误：不动"
    go $D/err "" && bad "$L 不是启动也卸了" || ok "$L 不是启动 Android 的脚本：不动"
    go $D/err 1 "echo $$ > $D/w/pid" && bad "$L Android 在跑也卸了" || ok "$L Android 在跑：不动"
    go $D/err 1 "mkdir $D/w/starting" && bad "$L 正在启动也卸了" || ok "$L 正在启动：不动"
    go $D/err 1 "echo x > $D/nested" && bad "$L 里面还挂着东西也卸了" || ok "$L 里面还挂着东西：不动"
    go $D/err 1 ": > $D/busy"; [ -f $D/mounted ] && grep -q busy $D/log && ok "$L 卸不掉：照旧用，记一行" || bad "$L 卸不掉的处理不对"
    awk '/^storage_mount\(\)|^storage_mount_run\(\)/{f=1} f&&/sm_err_remount/{r=NR} f&&/e2fsck -p/{if(r&&r<NR)k=1} END{exit !k}' $L/common.sh && ok "$L 在检查修复之前调用" || bad "$L 没接进挂载流程"
done
# 运行中：看到标记说一次，不反复说
for v in pw6 k49 legacy; do
    L=host/$v/boot/lib; [ -f $L/storage.sh ] || continue
    { sed -n '/^sm_err_flag() {/,/^}/p' $L/common.sh; sed -n '/^st_err_tick() {/,/^}/p' $L/storage.sh | sed 's/\[ -b "\$_ste_d" \]/[ -f "$_ste_d" ]/'; } > $D/tk.sh
    r=$(W=$D; rm -f $D/st.fserr; t() { :; }; st_notify() { printf 'N:%s ' "$1"; }; awk() { echo $DV; }; . $D/tk.sh
        DV=$D/clean; st_err_tick; DV=$D/err; for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20 21 22 23 24 25; do st_err_tick; done)
    [ "$r" = "N:fserr " ] && ok "$v 运行中出错：说一次" || bad "$v 运行中的提示不对：$r"
done
# e2fsck -p 看到这个标记会做完整检查（不加 -f），修完标记就没了
cp $D/err $D/e2; "$FS" -p $D/e2 > $D/f.log 2>&1; grep -q 'clean, ' $D/f.log && ! grep -qi 'error' $D/f.log && bad "e2fsck -p 跳过了有错误标记的盘" || ok "e2fsck -p 会完整检查有错误标记的盘"
[ "$(($(dd if=$D/e2 bs=1 skip=1082 count=1 2>/dev/null | od -An -tu1) & 2))" = 0 ] && ok "修完标记清掉" || bad "标记还在"
exit $fail
