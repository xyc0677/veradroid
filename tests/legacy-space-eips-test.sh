#!/bin/sh
# 老机型安装器：空间预检算上必做的备份、停下时如实说留下了什么；所有 eips 出口不把行首的 - 当参数；
# 会段错误的 FBInk 候选安静跳过；全新安装不报“已有安装但不完整”。（2026-12-22 PW3 / PW4 模拟器实测出来的四处）
cd "$(dirname "$0")/.." || exit 2
SH=${SH:-sh}; L=cloud/static/bootstrap-legacy.sh
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail=0; F() { echo "FAIL $*"; fail=1; }
eq() { [ "$2" = "$3" ] || F "$1: got [$3], want [$2]"; }
fn() { sed -n "/^$2() {/,/^}/p" "$1"; }
sed -n '/^# BEGIN vd_room$/,/^# END vd_room$/p' $L > $T/room.sh; grep -q '^vd_img_drop()' $T/room.sh || F "no vd_room block"

# ---- 1. 预检算多少 ----
cat > $T/room-t.sh <<'S'
set -eu
vlog() { :; }; fsize() { [ ! -f "$1" ] || wc -c < "$1" | tr -d " "; }; BKL=$T/bkl; BKC=$T/bkc; echo x > $BKL; TESTED=emulator-only; BK_MODE=full; BK_BUDGETK=307200; BK_NEEDK=204800; BK_MINK=
bk_select() { BK_NEEDK=$LIGHT; }
. $T/room.sh
B=170336305
LIGHT=4096; vd_bk_room; echo "room=$BK_ROOM need=$(vd_unpack_need_mb $B) keep=$BK_NEEDK"
BK_MINK=; LIGHT=307200; vd_bk_room; echo "big=$BK_ROOM need=$(vd_unpack_need_mb $B)"
BK_MINK=; BK_MODE=light; BK_BUDGETK=0; BK_NEEDK=1; vd_bk_room; echo "light=$BK_ROOM"
BK_MINK=; BK_MODE=off; vd_bk_room; echo "off=$BK_ROOM"
BK_MODE=full; TESTED=device; vd_bk_room; echo "device=$BK_ROOM"
VD_BUNDLE=$T/none; echo "nofile=$(vd_bundle_bytes)"
S
eq "预检" "room=104 need=404 keep=204800
big=400 need=578
light=101
off=0
device=0
nofile=178257920" "$(T=$T $SH $T/room-t.sh 2>&1)"

# 增量更新的预检也算上备份，不够就在下载前停下（整包只会更大）
sed -n '/^    pp_mb=/,/^    \[ "${pp_free:-0}" -ge/p' $L > $T/pp.sh
cat > $T/pp-t.sh <<'S'
set -eu
size=170336305; pp_tot=10485760; vlog() { :; }; die() { echo "die $DIE_CODE: $*"; exit 0; }; vd_bk_room() { BK_ROOM=$R; }; df() { printf 'h\nd 1 1 %s 1%% /m\n' $FREE; }
f() { . $T/pp.sh; echo "ok $pp_mb"; }
f || echo fallback
S
pp() { R=$1 FREE=$2 T=$T $SH $T/pp-t.sh 2>&1; }
eq "增量：够" "ok 154" "$(pp 104 154)"
eq "增量：不够备份" "die 21: 空间不够：安装需要约 154 MB，现在只有 150 MB，还差 4 MB。还没有下载，请清理一些书或文件后重试" "$(pp 104 150)"
eq "增量：不用备份时照旧" "ok 148" "$(pp 0 150)"

# ---- 2. 停下时：空间不够删掉新盘，别的原因留着并说清楚 ----
{ echo 'set -eu'; fn $L die; cat <<'S'
SYSTEM_IMG=$T/veradroid-sys.img; SYS=$T/sys; STABLE=$SYS/device-id; stamp=1; TMP=$T/tmp; mkdir -p $SYS      # $TMP 故意不建：在建临时目录以前就停下时也要说得出原因
vlog() { echo "log: $*"; }; show() { echo "show: $*"; }; vd_result() { :; }; sleep() { :; }; img_free() { return 0; }; vd_img_mb() { echo 768; }
vp_error() { printf 'screen: %s\n' "$3"; }
. $T/room.sh
vd_img_detach() { echo detached; }
: > $SYSTEM_IMG; VD_IMG_NEW=$NEW; [ -z "$CH" ] || VD_CHANGED=1; [ -z "$DATA" ] || mkdir -p $SYS/data
die "$MSG"
S
} > $T/die-t.sh
run() { rm -rf $T/sys; NEW=$1; CH=$2; DATA=$3; MSG=$4; export NEW CH DATA MSG T; $SH $T/die-t.sh 2>&1; }
o=$(run 1 "" "" "Kindle 空间不够：至少需要约 1200 MB")
[ ! -e $T/veradroid-sys.img ] || F "空间不够：新建的空盘应当删掉"
echo "$o" | grep -q "nothing changed / 安装失败（代码 21）" || F "空间不够、已清掉：应当说 nothing changed: $o"
o=$(run 1 "" "" "系统镜像下载失败（curl 28）。什么都没有改动")
[ -e $T/veradroid-sys.img ] || F "下载失败：新盘应当留着"
echo "$o" | grep -q "^detached" || F "留着的新盘要先卸下来，不然“清理残留空间”删不掉它: $o"
echo "$o" | grep "^s" | grep -q "什么都没有改动\|nothing changed" && F "留下了系统盘还说没改动: $o"
echo "$o" | grep -q "screen: 系统镜像下载失败（curl 28）$" || F "去掉没改动以后的原因不对: $o"
echo "$o" | grep -q "show: .*veradroid-sys.img（768 MB）留在 Kindle 上.*清理残留空间" || F "没说留下了什么: $o"
o=$(run 1 "" 1 "空间不够")
[ -e $T/veradroid-sys.img ] || F "盘里已经有数据：不能删"
echo "$o" | grep -q "留在 Kindle 上" || F "没删成也要说: $o"
o=$(run 0 "" "" "系统镜像下载失败（curl 28）。什么都没有改动")
[ -e $T/veradroid-sys.img ] || F "以前就有的系统盘绝不能删"
echo "$o" | grep -q "show: Update/install failed, nothing changed / .*什么都没有改动" || F "更新时下载失败：说法不变: $o"
run 0 1 "" "解压系统镜像失败" | grep -q "nothing changed" && F "已经动过机器上的东西还说 nothing changed"
rm -f $T/veradroid-sys.img
grep -q '^VD_IMG_NEW=0; VD_CHANGED=1' $L || F "开始写系统以前要清掉 VD_IMG_NEW"

# ---- 3. 译文都在 ----
fn $L vp_tr > $T/tr.sh; fn $L vp_tab >> $T/tr.sh
for m in "Kindle 空间不够：至少需要约 1188 MB，现在只有 1100 MB，还差 88 MB。请清理一些书或文件后重试" "空间不够：安装需要约 404 MB，现在只有 300 MB，还差 104 MB。还没有下载，请清理一些书或文件后重试" \
    "空间不够做书库备份：需要约 104 MB，还差 5 MB。请先把一些书拷到电脑上再装" "系统镜像下载失败（curl 28）" "没有装过 VeraDroid，开始全新安装…" \
    "Update/install failed / 安装失败（代码 14）：系统镜像下载失败（curl 28）" \
    "已经建好的系统盘文件 veradroid-sys.img（768 MB）留在 Kindle 上，下次安装直接接着用。不装了可以删掉：KUAL → VeraDroid → 清理残留空间，或用 USB 连电脑删掉根目录的这个文件"; do
    o=$(VP_LANG=en; . $T/tr.sh; vp_tr "$m"); [ "$(printf '%s' "$o" | tr -d '→' | LC_ALL=C tr -d ' -~' | wc -c | tr -d ' ')" -le 6 ] || F "没有英文: $o"
done

# ---- 4. eips：假的 eips 按真机的规矩看参数 ----
mkdir -p $T/bin; cat > $T/bin/eips <<'S'
#!/bin/sh
[ "$1" = -c ] && exit 0
case "$3" in -*) echo "BAD option: $3" ;; *!*) echo "BAD glyph: $3" ;; *) echo "$2:$3" ;; esac >> $EO
S
printf '#!/bin/sh\nexit 1\n' > $T/bin/fbink; chmod 755 $T/bin/*
export EO=$T/eips.out; PATH=$T/bin:$PATH
for f in $(git ls-files 'cloud/static/*.sh' 'host/*.sh' 'kual/*.sh'); do
    grep -q 'eips 1 \$r "\$l"' $f || continue
    : > $EO; fn $f screen > $T/s.sh; [ -s $T/s.sh ] || { F "$f: 没有 screen()"; continue; }
    if grep -q '{EN:-' $T/s.sh; then ( EN="Title|-----|end"; . $T/s.sh; screen x ) >/dev/null 2>&1
    elif grep -q 'sec=en' $T/s.sh; then ( . $T/s.sh; screen x -- "Title" "-----" "end" ) >/dev/null 2>&1
    else ( . $T/s.sh; screen "Title" "-----" "end" ) >/dev/null 2>&1; fi
    if grep -q BAD $EO || ! grep -q ': -----' $EO || ! grep -q ':end$' $EO; then F "$f: $(tr '\n' ' ' < $EO)"; fi
done
for f in cloud/static/bootstrap.sh $L host/pw6/boot/lib/progress.sh; do
    : > $EO; ( VP_LANG=zh; eval "$(grep '^vp_eg() ' $f)"; eval "$(grep '^vp_eline() ' $f)"; eval "$(fn $f vp_eips)"; vp_eips 7 "- 5 left" ); grep -q '^7: - 5 left' $EO || F "$f vp_eips: $(cat $EO)"
done
cmp -s host/pw6/boot/lib/progress.sh host/legacy/boot/lib/progress.sh && cmp -s host/pw6/boot/lib/progress.sh host/k49/boot/lib/progress.sh || F "三份 progress.sh 不一样"

# ---- 5. 段错误的候选 ----
printf '#!/bin/sh\nkill -SEGV $$\n' > $T/crash; printf '#!/bin/sh\necho "viewWidth=1072;viewHeight=1448;"\n' > $T/good; chmod 755 $T/crash $T/good
for f in cloud/static/bootstrap.sh $L host/pw6/boot/lib/progress.sh; do
    { echo 'set -eu'; echo 'vp_log() { echo "log: $*"; }'; fn $f vp_fb_find; echo 'vp_fb_find $T/crash $T/good; echo "fb=$VP_FB $VP_W"'; } > $T/fb.sh
    eq "$f 段错误的候选" "log: progress: $T/crash crashed (rc 139), skipped
fb=$T/good 1072" "$(T=$T $SH $T/fb.sh 2>&1)"
done
for f in cloud/static/bootstrap.sh $L; do grep -q 'else show "没有装过 VeraDroid，开始全新安装…"; fi' $f || F "$f: 全新安装仍报不完整"; done
# ---- 6. 离线入口：确认以后先清屏写“已经开始”，第 3 行留给安装器；大文件量大小不用 wc -c 读整个文件 ----
O=cloud/static/VeraDroid-Offline.sh
: > $EO; { fn $O screen; echo 'EMU=x'; sed -n '/^if \[ -n "\$EMU" \] && \[ ! -f \/tmp\/vd-progress.on \]/,/^fi/p' $O; } > $T/o.sh
grep -q 'offline install: RUNNING' $T/o.sh || F "$O: 确认以后没有“已经开始”的画面"
rm -f /tmp/vd-progress.on 2>/dev/null; $SH $T/o.sh >/dev/null 2>&1
grep -q '^2:VeraDroid offline install: RUNNING' $EO && ! grep -q '^3:' $EO && ! grep -q BAD $EO || F "$O 开始画面: $(tr '\n' ' ' < $EO)"
[ "$(grep -n 'offline install: RUNNING' $O | tail -1 | cut -d: -f1)" -lt "$(grep -n '^VD_BUNDLE="\$B" ' $O | cut -d: -f1)" ] || F "$O: 开始画面要在启动安装器之前"
# 安装进行中再点：不回到“请再点一次”的确认画面
[ "$(grep -n 'installer already running' $O | cut -d: -f1)" -lt "$(grep -n 'warning shown, waiting for the second tap' $O | cut -d: -f1)" ] 2>/dev/null || F "$O: 安装进行中再点一次没有拦住"
for f in cloud/static/VeraDroid-Legacy.sh cloud/static/VeraDroid-Experimental.sh kual/VeraDroid/install.sh host/legacy/kual/install.sh host/pw6/kual/install.sh host/k49/kual/install.sh; do
    [ "$(grep -n 'installer already running' $f | cut -d: -f1)" -lt "$(grep -n 'warning shown, waiting for the second tap' $f | cut -d: -f1)" ] 2>/dev/null || F "$f: 安装进行中再点一次没有拦住"
done
grep -q '"VeraDroid install: RUNNING" "Do not tap again' cloud/static/VeraDroid-Experimental.sh || F "实验机型入口：老机型确认以后没有清屏"
for f in cloud/static/bootstrap.sh $L; do
    grep -q '^fsize() { stat -L -c %s' $f || F "$f: fsize 没有先用 stat"
    grep -n 'wc -c < "\$\(VD_BUNDLE\|TMP/bundle\|TMP/veradroid-pw6/rootfs\|USER_SAFE\)' $f | grep -v '^[0-9]*:#' | grep -q . && F "$f: 还有地方用 wc -c 读整个大文件"
done
# ---- 7. eips 没有字形的字符（! # $ % ' ; \ ^ ` { }，五种机型模拟器实测）：进度行不能带着它们交给 eips ----
cat > $T/bin/eips <<'S'
#!/bin/sh
[ "$1" = -c ] && exit 0
case "$3" in *[\#\$%\'\;\\^\`{}!]*) echo "BAD glyph: $3" ;; *) echo "$2:$3" ;; esac >> $EO
S
chmod 755 $T/bin/eips
for f in cloud/static/bootstrap.sh $L; do
    eq "$f vd_eg" "Download 45/100 [>>>>-----] its, a. x y" "$(eval "$(grep '^vd_eg() ' $f)"; printf '%s' "Download 45% [####-----] it's; a! \$x {y}" | vd_eg)"
    grep -q "eips 1 3 \"\$(printf '%-60s' \"\$se\")\"" $f && F "$f: show / progress_line 还有没过滤就交给 eips 的"
done
for f in cloud/static/bootstrap.sh $L host/pw6/boot/lib/progress.sh; do
    : > $EO; ( VP_LANG=zh; eval "$(grep '^vp_eg() ' $f)"; eval "$(grep '^vp_eline() ' $f)"; eval "$(fn $f vp_eips)"; eval "$(grep '^vp_ebar() ' $f)"; vp_eips 5 "$(vp_ebar 45)" )
    grep -q '^5:\[>>>>>>>>>-----------\] 45/100 *$' $EO || F "$f vp_eips 进度条: $(cat $EO)"
done
[ $fail = 0 ] && echo "legacy-space-eips: PASS"; exit $fail
