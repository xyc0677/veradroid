#!/bin/sh
# fix/boot-stuck-1129 (user report: boot screen sat at 60% "扫描系统应用" for 7-8 min, then the screen went dark; after a Kindle reboot the same;
# uninstall / offline install unreachable). Checks without a device, for host/pw6, host/k49 and host/legacy:
#  1 the stall check is no longer limited to < 60 % (the old `last -lt 60` gate): a boot that stays at 60 % with no progress is detected,
#    a boot that keeps burning CPU is not, the hard cap works; first stall = retry + heal flag, second stall = stop + notice (harness runs the real boot_watch)
#  2 boot_heal_pre removes only dalvik-cache files and package_cache, never apps / app data / books / backups / packages.xml
#  3 return-to-Kindle during boot stops Android completely instead of freezing a half-booted system (do_exit)
#  4 the slow-boot hint no longer tells the user to hold the power key; it names the real escape
#  5 KUAL menu has "stop" and "uninstall" in all three trees, executable, in the kual zip, chmod'ed by both installers
cd "$(dirname "$0")/.." || exit 2
T=$(mktemp -d) || exit 2
trap '[ -n "$KEEPT" ] || rm -rf "$T"' EXIT
fail() { echo "FAIL: $*"; exit 1; }
fn() { awk -v n="$2" '$0 ~ "^" n "\\(\\) \\{" { p = 1 } p { print } p && /^}/ { exit }' "$1"; }

cmp -s host/pw6/boot/lib/bootwatch.sh host/k49/boot/lib/bootwatch.sh || fail "pw6 and k49 bootwatch.sh differ"

for m in pw6 k49 legacy; do
B=host/$m/boot
BWF=$B/lib/bootwatch.sh
for f in $B/lib/bootwatch.sh $B/lib/splash.sh $B/lib/watchdog.sh $B/veradroid.sh; do sh -n $f || fail "syntax $f"; done

# ---- static: the stall decision is not gated on the stage ----
awk '/^boot_watch\(\)/,/^}/' $BWF > $T/bw-$m.txt
grep -q 'last -lt 60' $T/bw-$m.txt && fail "$m: boot_watch still gates the stall check on last -lt 60"
grep -q 'bw_progress "\$ev"' $T/bw-$m.txt && grep -q 'bw_diag "\$last"' $T/bw-$m.txt && grep -q 'bw_fail "\$last" "\$n" "\$ev"' $T/bw-$m.txt || fail "$m: boot_watch does not progress-check / save a record / record the failure"
grep -q 'boot-heal' $T/bw-$m.txt || fail "$m: first stall does not leave the heal flag"
grep -q 'bw_notice "\$last"' $T/bw-$m.txt || fail "$m: second stall does not call bw_notice"
grep -q 'type boot_heal_pre' $B/veradroid.sh || fail "$m: veradroid.sh does not call boot_heal_pre"
awk '/boot_heal_pre/ { h = NR } /^container_start \|\|/ { c = NR } END { exit !(h && c && h < c) }' $B/veradroid.sh || fail "$m: boot_heal_pre is not before container_start"

# ---- 1 harness: the real boot_watch against fakes ----
# fake container: logcat prints EVT (a file), getprop prints 0; ns_pids = one fake process whose CPU ticks come from $T/cpu
cat > $T/h-$m.sh <<EOF
T=$T; W=\$T/w-$m; X=\$W/kfb; VD=\$T/vd-$m; SYS=\$T/sys-$m; LOG=\$T/host.log; SYSTEM_IMG=\$T/img; BW_STATE=\$T/state-$m
FBINK=; KFONT=
mkdir -p \$W \$X/ctl \$VD/boot \$BW_STATE \$SYS/data/dalvik-cache; echo 9.99 > \$VD/version; echo $m > \$VD/model
sleep 600 </dev/null >/dev/null 2>&1 & P=\$!; echo \$P > \$W/pid
usleep() { sleep 0.1; }
t() { echo "\$*" >> \$T/trace-$m.txt; }
alive() { [ -f "\$1" ] && kill -0 "\$(cat "\$1" 2>/dev/null)" 2>/dev/null; }
vd_timeout() { shift; "\$@"; }
vd_in() { echo \$T/fakein; }
vd_slog() { :; }; vd_notice() { echo "\$1" >> \$T/notice-$m.txt; }
log_release() { :; }; bw_draw() { "\$@"; }; bw_release() { :; }; splash_update() { :; }; splash_tick() { :; }; splash_end() { :; }
ns_pids() { echo \$P; }
bw_cpu() { cat \$T/cpu-$m 2>/dev/null || echo 0; }     # fake CPU ticks (a file the test moves)
bw_dc_kb() { echo 1000; }
setsid() { "\$@"; }
. \$VD/../bw-funcs-$m.sh
EOF
# the real functions (everything from the stall comment block on, plus boot_stage / boot_tick from the head)
{ awk '/^boot_stage\(\)/,/^}/' $BWF; awk '/^boot_tick\(\)/,/^}/' $BWF; awk '/^# ---- 开机卡住的判断和自救/,0' $BWF | grep -v '^bw_cpu() {' > /dev/null; sed -n '/^# ---- 开机卡住的判断和自救/,$p' $BWF; } > $T/bw-funcs-$m.sh
# drop the real bw_cpu / bw_dc_kb (the harness defines fakes after sourcing: redefine them last)
printf '%s\n' 'bw_cpu() { cat $T/cpu-'$m' 2>/dev/null || echo 0; }' 'bw_dc_kb() { echo 1000; }' 'bw_now() { cut -d. -f1 /proc/uptime 2>/dev/null || date +%s; }' >> $T/bw-funcs-$m.sh
# fake "in the container" shell: logcat output comes from $T/evt-$m, BC=0 (never booted)
cat > $T/fakein <<'EOF'
#!/bin/sh
cat "$FAKE_EVT" 2>/dev/null; echo "BC=0"
EOF
chmod +x $T/fakein
mkdir -p $T/vd-$m/boot
# fake stop.sh / veradroid.sh: record the call (VD_KEEP_RETRY shows it is the retry path)
printf '#!/bin/sh\necho "stop keep=${VD_KEEP_RETRY:-0}" >> %s/calls-%s.txt\n' $T $m > $T/vd-$m/boot/stop.sh
printf '#!/bin/sh\necho "start $*" >> %s/calls-%s.txt\n' $T $m > $T/vd-$m/boot/veradroid.sh

run_watch() { # $1 = tag, env: QUIET MAX ; runs boot_watch to its end; prints elapsed seconds
    rm -f $T/calls-$m.txt $T/notice-$m.txt $T/trace-$m.txt $T/w-$m/boot.retry $T/state-$m/boot-heal $T/state-$m/boot-fail.count
    s0=$(date +%s)
    FAKE_EVT=$T/evt-$m KFB_BOOT_QUIET=$1 KFB_BOOT_MAX=$2 KFB_BOOT_CPU_MIN=100 KFB_BOOT_SAMPLE=2 timeout 120 sh -c ". $T/h-$m.sh; PCT=0; boot_watch" >/dev/null 2>&1
    e0=$(( $(date +%s) - s0 ))
    j=0; while [ ! -s $T/calls-$m.txt ] && [ $j -lt 50 ]; do sleep 0.1; j=$((j + 1)); done; sleep 0.5
    echo $e0
}
# boot_tick would call logcat in the container; keep the harness quiet
echo 'boot_tick() { :; }' >> $T/bw-funcs-$m.sh
echo 'BW_STATE='$T/state-$m >> $T/bw-funcs-$m.sh
echo '2026-11-29 I boot_progress_pms_system_scan_start: 1' > $T/evt-$m
printf '%s' 100 > $T/cpu-$m

# 1a no progress at 60 %: stall within ~QUIET s, retry path, heal flag, one recorded failure, a record file
el=$(run_watch 6 600)
# 6 秒是按开机秒数取整算的，墙钟取整后可能量成 5
[ "$el" -ge 5 ] && [ "$el" -le 40 ] || fail "$m: 60% / no progress: boot_watch ended after ${el}s (want ~6-40)"
grep -q 'stop keep=1' $T/calls-$m.txt && grep -q '^start home' $T/calls-$m.txt || fail "$m: first stall: no stop(keep)+start: $(cat $T/calls-$m.txt 2>/dev/null)"
[ -f $T/state-$m/boot-heal ] || fail "$m: first stall did not write the heal flag"
[ "$(cat $T/state-$m/boot-fail.count)" = 1 ] || fail "$m: boot-fail.count != 1"
ls $T/state-$m/boot-stall-*.txt >/dev/null 2>&1 || fail "$m: no boot-stall record file"
grep -q 'last=60% why=no progress' $T/state-$m/boot-stall-*.txt || fail "$m: record does not say 60% / no progress: $(head -1 $T/state-$m/boot-stall-*.txt)"
grep -q 'stalled at 60%' $T/trace-$m.txt || fail "$m: trace has no 'stalled at 60%'"

# 1b second stall (boot.retry already there): stop (no keep) and the notice, no restart
rm -f $T/calls-$m.txt $T/notice-$m.txt $T/state-$m/boot-stall-*.txt; touch $T/w-$m/boot.retry
FAKE_EVT=$T/evt-$m KFB_BOOT_QUIET=6 KFB_BOOT_MAX=600 KFB_BOOT_SAMPLE=2 timeout 120 sh -c ". $T/h-$m.sh; PCT=0; boot_watch" >/dev/null 2>&1; sleep 1
grep -q 'stop keep=0' $T/calls-$m.txt && ! grep -q '^start' $T/calls-$m.txt || fail "$m: second stall: want stop only: $(cat $T/calls-$m.txt 2>/dev/null)"
if [ $m = legacy ]; then   # legacy draws the notice with fbink / eips itself
    fn $BWF bw_notice | grep -q 'boot-stall-' && fn $BWF bw_notice | grep -q '卡在 \$1%' || fail "$m: bw_notice text"
else
    i=0; while [ ! -s $T/notice-$m.txt ] && [ $i -lt 100 ]; do sleep 0.1; i=$((i + 1)); done
    grep -q '卡在 60%' $T/notice-$m.txt || fail "$m: second stall: no on-screen notice: $(cat $T/notice-$m.txt 2>/dev/null)"
    grep -q 'boot-stall' $T/notice-$m.txt || fail "$m: notice does not name the record file"
fi

# 1c busy boot (CPU keeps moving) is not a stall, until the hard cap
( i=0; while [ $i -lt 200 ]; do echo $((1000 + i * 400)) > $T/cpu-$m; i=$((i + 1)); sleep 0.5; done ) &
CP=$!
rm -f $T/calls-$m.txt $T/state-$m/boot-stall-*.txt $T/w-$m/boot.retry
s0=$(date +%s)
FAKE_EVT=$T/evt-$m KFB_BOOT_QUIET=6 KFB_BOOT_MAX=600 KFB_BOOT_SAMPLE=2 timeout 25 sh -c ". $T/h-$m.sh; PCT=0; boot_watch" >/dev/null 2>&1
[ -f $T/calls-$m.txt ] && fail "$m: busy boot (CPU moving) was treated as a stall: $(cat $T/calls-$m.txt)"
ls $T/state-$m/boot-stall-*.txt >/dev/null 2>&1 && fail "$m: busy boot saved a stall record"
# hard cap: same busy CPU, but MAX=12 s
rm -f $T/calls-$m.txt $T/state-$m/boot-stall-*.txt $T/w-$m/boot.retry
FAKE_EVT=$T/evt-$m KFB_BOOT_QUIET=600 KFB_BOOT_MAX=12 KFB_BOOT_SAMPLE=2 timeout 60 sh -c ". $T/h-$m.sh; PCT=0; boot_watch" >/dev/null 2>&1
j=0; while ! grep -q 'stop keep=1' $T/calls-$m.txt 2>/dev/null && [ $j -lt 100 ]; do sleep 0.1; j=$((j + 1)); done; sleep 0.5   # 停机在后台做，机器忙时 1.5 秒不够
grep -q 'stop keep=1' $T/calls-$m.txt || fail "$m: hard cap (MAX=12) did not end a boot that never completes"
grep -q 'still not booted' $T/state-$m/boot-stall-*.txt || fail "$m: hard-cap record does not say why"
kill $CP 2>/dev/null

# ---- 2 boot_heal_pre: only caches ----
eval "$(fn $BWF boot_heal_pre)"
mk() { rm -rf $T/h; SYS=$T/h/sys; BW_STATE=$T/h/state; mkdir -p $SYS/data/dalvik-cache/arm $SYS/data/dalvik-cache/profiles $SYS/data/system/package_cache $SYS/data/data/com.x $SYS/data/app/com.x-1 $SYS/data/media/0/Books $T/h/state $T/h/backup
    echo a > $SYS/data/dalvik-cache/arm/system@fwcore-core-oat; echo a > $SYS/data/dalvik-cache/arm/data@app@com.x-1@base-apk-classes-dex; echo a > $SYS/data/system/package_cache/c1
    echo p > $SYS/data/system/packages.xml; echo l > $SYS/data/system/packages.list; echo d > $SYS/data/data/com.x/pref; echo b > $SYS/data/app/com.x-1/base.apk; echo book > $SYS/data/media/0/Books/a.epub; echo k > $T/h/backup/KEEP; }
t() { :; }; vd_slog() { :; }
mk; boot_heal_pre
[ -f $SYS/data/dalvik-cache/arm/system@fwcore-core-oat ] || fail "$m: boot_heal_pre ran without a heal flag / failure count"
mk; : > $BW_STATE/boot-heal; boot_heal_pre
ls $SYS/data/dalvik-cache/arm/* >/dev/null 2>&1 && fail "$m: dalvik-cache files not removed"
[ -e $SYS/data/system/package_cache ] && fail "$m: package_cache not removed"
[ -d $SYS/data/dalvik-cache/arm ] || fail "$m: dalvik-cache/arm directory was removed (only files may go)"
[ -d $SYS/data/dalvik-cache/profiles ] || fail "$m: dalvik-cache/profiles directory removed"
for k in system/packages.xml system/packages.list data/com.x/pref app/com.x-1/base.apk media/0/Books/a.epub; do :; done
[ -f $SYS/data/system/packages.xml ] && [ -f $SYS/data/system/packages.list ] || fail "$m: boot_heal_pre touched packages.xml / packages.list"
[ -f $SYS/data/data/com.x/pref ] && [ -f $SYS/data/app/com.x-1/base.apk ] || fail "$m: boot_heal_pre touched app data / apps"
[ -f $SYS/data/media/0/Books/a.epub ] && [ -f $T/h/backup/KEEP ] || fail "$m: boot_heal_pre touched books / backups"
[ -f $BW_STATE/boot-heal ] && fail "$m: heal flag not consumed"
mk; echo 2 > $BW_STATE/boot-fail.count; boot_heal_pre
ls $SYS/data/dalvik-cache/arm/* >/dev/null 2>&1 && fail "$m: two failures in a row did not trigger the heal"
[ -f $SYS/data/media/0/Books/a.epub ] || fail "$m: heal (count) touched books"
mk; echo 1 > $BW_STATE/boot-fail.count; boot_heal_pre
[ -f $SYS/data/dalvik-cache/arm/system@fwcore-core-oat ] || fail "$m: one failure alone must not clear caches"
# the function never names user data
fn $BWF boot_heal_pre | grep -E 'data/data|data/app|data/media|packages\.(xml|list)|backup|KEEP' | grep -v '^ *#' | grep -E 'rm |find ' && fail "$m: boot_heal_pre mentions user data in a delete"

# ---- 3 do_exit during boot ----
WD=$B/lib/watchdog.sh
awk '/^do_exit\(\)/,/^}/' $WD > $T/de-$m.txt
awk '/half-booted|半截的 Android/ { a = NR } /if \[ "\$RETURN_MODE" = freeze \]/ { f = NR } END { exit !(a && f && a < f) }' $T/de-$m.txt || fail "$m: do_exit: the during-boot branch is not before the freeze branch"
grep -q 'alive \$W/boot.pid' $T/de-$m.txt && grep -q 'stop.sh' $T/de-$m.txt || fail "$m: do_exit: no boot.pid check / stop.sh"
sed -n '/^do_exit()/,/^}/p' $WD | awk '/during boot/ { p = 1 } p && /exit 0/ { ok = 1; exit } END { exit !ok }' || fail "$m: do_exit during boot does not exit after stop.sh"

# ---- 4 splash hint ----
grep -q '长按电源键重启 Kindle' $B/lib/splash.sh && fail "$m: splash still tells the user to hold the power key"
grep -q 'sp_escape_hint' $B/lib/splash.sh || fail "$m: splash has no escape hint"
eval "$(fn $B/lib/splash.sh sp_escape_hint)"
G_BL=kindle; [ "$(sp_escape_hint)" = "想退出：长按屏幕左下角 2 秒回 Kindle。" ] || fail "$m: escape hint (default corner): $(sp_escape_hint)"
G_BL=none; G_TR=return; [ "$(sp_escape_hint)" = "想退出：长按屏幕右上角 2 秒回 Kindle。" ] || fail "$m: escape hint (TR): $(sp_escape_hint)"
G_TR=none; [ -z "$(sp_escape_hint)" ] || fail "$m: escape hint with no corner bound: $(sp_escape_hint)"
unset G_BL G_TR

# ---- 5 KUAL ----
K=host/$m/kual
for f in stop.sh uninstall.sh; do [ -x $K/$f ] || fail "$m: $K/$f missing or not executable"; sh -n $K/$f || fail "syntax $K/$f"; done
python3 - "$K/menu.json" <<'PY' || fail "$m: menu.json"
import json, sys
m = json.load(open(sys.argv[1]))
its = m["items"][0]["items"]
par = [i["params"] for i in its]
assert any(p.endswith("/stop.sh") for p in par), par
assert any(p.endswith("/uninstall.sh") for p in par), par
assert len(set(i["priority"] for i in its)) == len(its), "priorities"
PY
grep -q 'boot/stop.sh' $K/stop.sh && ! grep -E '\brm\b|\breboot\b' $K/stop.sh | grep -v '^#' | grep -q . || fail "$m: kual/stop.sh must only call stop.sh (no rm / reboot)"
grep -q 'VeraDroid-Uninstall.sh' $K/uninstall.sh || fail "$m: kual/uninstall.sh does not use the two-tap entry"
done

for t in k49 legacy; do diff -rq host/pw6/kual host/$t/kual >/dev/null || fail "kual dirs differ: pw6 vs $t"; done
for b in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do grep -q '"$_kd/stop.sh" "$_kd/uninstall.sh"' $b || fail "$b: does not chmod stop.sh / uninstall.sh"; done
if command -v unzip >/dev/null 2>&1; then
    unzip -l cloud/static/veradroid-kual.zip | grep -q 'extensions/VeraDroid/stop.sh' && unzip -l cloud/static/veradroid-kual.zip | grep -q 'extensions/VeraDroid/uninstall.sh' || fail "veradroid-kual.zip has no stop.sh / uninstall.sh"
    mkdir -p $T/kz && unzip -q -o cloud/static/veradroid-kual.zip -d $T/kz && diff -rq $T/kz/extensions/VeraDroid host/k49/kual >/dev/null || fail "veradroid-kual.zip differs from host/k49/kual"
fi
echo "boot-stall-1129: ok"
