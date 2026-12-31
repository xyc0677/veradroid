#!/bin/sh
# hunt 11-26: uninstall must only kill a pid-file pid that is still an installer / auto-updater (pid files survive reboots);
# KUAL install.sh downloads into a private file and validates it; KUAL start.sh cannot re-exec itself through su forever;
# legacy uninstall keeps an active swap file; the four KUAL copies stay identical.
cd "$(dirname "$0")/.." || exit 2
fail=0; bad() { echo "FAIL $1"; fail=1; }
for v in pw6 k49 legacy; do
    sh -n host/$v/boot/uninstall.sh || bad "$v uninstall syntax"
    grep -q '^vd_pid()' host/$v/boot/uninstall.sh || bad "$v uninstall lacks vd_pid"
    grep -q 'kill -0 "\$ap"' host/$v/boot/uninstall.sh && bad "$v uninstall still kills a bare pid"
    cmp -s kual/VeraDroid/install.sh host/$v/kual/install.sh || bad "host/$v/kual/install.sh differs from kual/VeraDroid"
done
grep -q 'grep -qF "\$_sw" /proc/swaps 2>/dev/null || rm -f "\$_sw"' host/legacy/boot/uninstall.sh || bad "legacy uninstall deletes swap file after a failed swapoff"
grep -q 'vd-bootstrap\.\$\$' kual/VeraDroid/install.sh && grep -q 'sh -n "\$3"' kual/VeraDroid/install.sh && grep -q 'vd_dl_bs "\$BS_URL" "\$BS_ALT" "\$BSF"' kual/VeraDroid/install.sh && grep -q -- '--max-time' kual/VeraDroid/install.sh || bad "KUAL install.sh download not private/validated"
# behaviour of vd_pid
T=${TMPDIR:-/tmp}/vd-pid.$$; mkdir -p $T
sed -n '/^vd_pid()/p' host/pw6/boot/uninstall.sh > $T/f.sh
[ -r /proc/self/cmdline ] || { echo "no /proc: behavioural part skipped"; rm -rf $T; [ $fail = 0 ] && echo "installer-pid-kual: ok"; exit $fail; }
sleep 30 & other=$!
cp /bin/sleep $T/vd-bootstrap-sim 2>/dev/null || cp "$(command -v sleep)" $T/vd-bootstrap-sim
$T/vd-bootstrap-sim 30 & inst=$!
. $T/f.sh
vd_pid $other && bad "vd_pid accepts an unrelated process"
vd_pid $inst || bad "vd_pid rejects a bootstrap process"
vd_pid 999999 && bad "vd_pid accepts a dead pid"
vd_pid "" && bad "vd_pid accepts empty"
kill $other $inst 2>/dev/null
rm -rf $T
[ $fail = 0 ] && echo "installer-pid-kual: ok"; exit $fail
