#!/bin/sh
# perf/boot-path-x10: cold boot to the desktop, host side (pw6 / k49 / legacy). Checks without a device.
#  1 stale_clean lives in lib/container.sh; veradroid.sh checks it in place (no stop.sh run) and only falls back to stop.sh --stale
#  2 build.prop cache: heap_fix + props_apply are skipped when build.prop and every input are the same as after the last full pass;
#    any change (an input variable, a models conf, build.prop itself, a missing props.sig) runs both in full again
#  3 every perf_mark used in veradroid.sh is defined (common.sh); the boot splash is drawn in the background (splash_bg) on all
#    three lines and waited for (splash_wait) before the next progress update
#  4 the boot-completed marker (boot_mark_setup: init writes ctl/booted) is set up on all three lines before the container
#    starts, and boot_watch / after_boot look at it; a generated init.kindle.rc gets the block once
cd "$(dirname "$0")/.." || exit 2
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
fail() { echo "FAIL: $*"; exit 1; }
fn() { awk -v n="$2" '$0 ~ "^" n "\\(\\) \\{" { p = 1 } p { print } p && /^}/ { exit }' "$1"; }
for m in pw6 k49 legacy; do
B=host/$m/boot
for f in $B/veradroid.sh $B/stop.sh $B/lib/*.sh; do sh -n $f || fail "syntax $f"; done

# 1 stale check in place
eval "$(fn $B/lib/container.sh stale_clean)"; eval "$(grep "^STALE_KEEP=" $B/lib/container.sh)"
[ -n "$STALE_KEEP" ] || fail "$m: no STALE_KEEP in container.sh"
grep -q '^stale_clean() {' $B/stop.sh && fail "$m: stop.sh still has its own stale_clean"
SYS=/mnt/base-us/system/veradroid; W=$T/w; R=$SYS/rootfs; FZ=$W/freezer/vd; VD_MOUNTS=$T/mounts; VD_ADBKEYS=$T/adb_keys; VD_STOP_PIDF=$T/none
pgrep() { return 0; }; chroot_pids() { echo "${FAKE_CP:-}"; }; hostns() { [ -n "${FAKE_HOSTNS:-}" ]; }
rm -rf $W; mkdir -p $W/starting; for k in $STALE_KEEP; do : > "$W/$k"; done
printf '/dev/loop0 %s ext4 rw 0 0\n' "$SYS" > $VD_MOUNTS
stale_clean || fail "$m: clean state not recognised"
: > $W/pid; stale_clean && fail "$m: \$W/pid called clean"; rm -f $W/pid
printf 'cmd.tok\n' > $W/stop.clean; : > $W/cmd.tok; stale_clean || fail "$m: stop.clean list not honoured"
# veradroid.sh: in place first, stop.sh --stale only when not clean; the mark after it stays
awk '/^if type stale_clean >\/dev\/null 2>&1 && stale_clean; then rm -f \$W\/stop.clean; t "stop --stale: nothing left/ { a = NR }
     a && NR == a + 1 && /^else sh \$VD\/boot\/stop.sh --stale >\/dev\/null 2>&1; fi$/ { b = 1 }
     END { exit !(a && b) }' $B/veradroid.sh || fail "$m: veradroid.sh does not check stale_clean in place"
[ "$(grep -c '^[^#]*sh \$VD/boot/stop.sh --stale' $B/veradroid.sh)" = 1 ] || fail "$m: more than one stop.sh --stale call left"
unset -f pgrep chroot_pids hostns

# 2 build.prop cache
( D=$T/p-$m; R=$D/root; SYS=$D/sys; VD=$D/vd; W=$D/w
  mkdir -p $R/system $SYS $VD/boot/lib $W; cp -R host/$m/models $VD/models; cp $B/lib/memory.sh $B/lib/props.sh $VD/boot/lib/
  printf 'MemTotal:       500000 kB\n' > $D/meminfo
  printf 'ro.vd.image=test1\nro.product.model=VeraDroid\nro.hwui.path_cache_size=32\n' > $R/system/build.prop
  PF=$R/system/build.prop; LOGF=$D/log
  t() { echo "$*" >> $LOGF; }; CPU_CORES=1; COMPILE_BIG_LOW=on
  if ! sed --version >/dev/null 2>&1; then sed() { if [ "$1" = -i ]; then shift; command sed -i '' "$@"; else command sed "$@"; fi; }; fi
  eval "$(command sed "s|/proc/meminfo|$D/meminfo|g" $B/lib/memory.sh)"
  eval "$(command sed "s|/proc/meminfo|$D/meminfo|g" $B/lib/props.sh)"
  heap_va_fix() { :; }
  boot() { : > $LOGF; heap_fix; props_apply; }
  boot; [ -s $SYS/props.sig ] || fail "$m: no props.sig after a full pass"
  grep -q 'unchanged since the last boot' $LOGF && fail "$m: first boot was skipped"
  full=$(cksum < $PF)
  boot; grep -q 'unchanged since the last boot' $LOGF || fail "$m: second boot did not use the cache"
  [ "$(cksum < $PF)" = "$full" ] || fail "$m: cached boot changed build.prop"
  [ -z "${PROPS_UNCHANGED:-}" ] || fail "$m: PROPS_UNCHANGED left set after props_apply"
  # an input variable heap_fix uses
  HEAP_START=12m; boot; grep -q 'unchanged since the last boot' $LOGF && fail "$m: HEAP_START change still cached"
  boot; grep -q 'unchanged since the last boot' $LOGF || fail "$m: not cached again after the HEAP_START pass"
  # build.prop changed behind our back (new image): full pass puts the values back
  command sed -i.bak 's/^ro.hwui.path_cache_size=.*/ro.hwui.path_cache_size=99/' $PF
  boot; grep -q 'unchanged since the last boot' $LOGF && fail "$m: changed build.prop still cached"
  grep -q '^ro.hwui.path_cache_size=99$' $PF && fail "$m: full pass after a build.prop change did not fix the value"
  # a models conf change
  echo "#@prop" >> $VD/models/ram-512.conf; boot; grep -q 'unchanged since the last boot' $LOGF && fail "$m: models conf change still cached"
  # no props.sig (interrupted last time): full
  rm -f $SYS/props.sig; boot; grep -q 'unchanged since the last boot' $LOGF && fail "$m: cached without props.sig"
  exit 0 ) || exit 1

# 3 perf_mark defined; splash in the background
grep -q '^perf_mark() {' $B/lib/common.sh || fail "$m: no perf_mark in common.sh (veradroid.sh uses it)"
grep -q "^FRAMEWORK_AFTER_SAVE='splash_bg " $B/veradroid.sh || fail "$m: boot splash not drawn in the background"
grep -q '^splash_bg() {' $B/lib/splash.sh && grep -q '^splash_wait() {' $B/lib/splash.sh || fail "$m: splash_bg / splash_wait missing"
awk '/^splash_wait/ { w = NR } /^splash_update 20$/ { u = NR } END { exit !(w && u == w + 1) }' $B/veradroid.sh || fail "$m: splash_update 20 not right after splash_wait"
# 后台开机画面在画时不再画第二遍；Kindle 界面本来就停着（重启 Android）时没有后台画面：整屏画一遍（以前只补一格进度，旧画面露在后面）
grep -q '^\[ -f \$W/splash.pid \] || splash_bg 正在准备 3$' $B/veradroid.sh || fail "$m: no full splash when the kindle ui was already paused (restart), or it is drawn twice"
if grep -q '^splash_after_stop() {' $B/lib/splash.sh; then
    awk '/^splash_after_stop\(\) \{/,/^}/' $B/lib/splash.sh | grep -q 'splash.pid' || fail "$m: splash_after_stop does not wait for the background splash"
fi

# 4 boot-completed marker
grep -q '^boot_mark_setup() {' $B/lib/bootwatch.sh || fail "$m: no boot_mark_setup"
awk '/^boot_mark_setup/ { b = NR } /^container_start/ { c = NR } END { exit !(b && c && b < c) }' $B/veradroid.sh || fail "$m: boot_mark_setup not called before container_start"
awk '/^boot_watch\(\) \{/,/^}/' $B/lib/bootwatch.sh | grep -q 'ctl/booted' || fail "$m: boot_watch ignores the marker"
awk '/^after_boot\(\) \{/,/^}/' $B/lib/afterboot.sh | grep -q 'ctl/booted' || fail "$m: after_boot ignores the marker"
( T=$(mktemp -d); X=$T/x; R=$T/r; mkdir -p $X/ctl $R; echo "on boot" > $R/init.kindle.rc; touch $X/ctl/booted
  t() { :; }; eval "$(sed -n '/^BM_B=/p; /^BM_E=/p; /^boot_mark_setup() {/,/^}/p' $B/lib/bootwatch.sh)"
  boot_mark_setup; boot_mark_setup
  [ ! -f $X/ctl/booted ] || { echo "stale marker kept"; exit 1; }
  [ "$(grep -c 'write /dev/kfb/ctl/booted 1' $R/init.kindle.rc)" = 1 ] || { echo "block not added once"; exit 1; }
  grep -q '^on boot$' $R/init.kindle.rc || exit 1; rm -rf $T ) || fail "$m: boot_mark_setup"
done
echo "boot-x10: ok"
