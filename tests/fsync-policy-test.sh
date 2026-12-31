#!/bin/sh
# Host test of the selective fsync policy in android/device/veradroid/kindle/shim/vdshim.c: (1) the pure classifier extracted
# from the source between the VDSHIM-POLICY markers, (2) the real libvdshim.so built for the host and preloaded, with fake
# paths below a temp data root; a counting mock behind it shows which fsync / fdatasync / syncfs calls still reach the
# kernel (databases and critical files must, caches / temp / logs must not, mode 2 = all no-op, mode 0 = all real).
# Needs only gcc (no docker, no qemu).
set -eu
R=$(cd "$(dirname "$0")/.." && pwd)
S="$R/android/device/veradroid/kindle/shim/vdshim.c"
T=$(mktemp -d /tmp/vd-fsyncpol.XXXXXX)
trap 'rm -rf "$T"' EXIT
{ printf '#include <string.h>\n#include <stddef.h>\n'; sed -n '/VDSHIM-POLICY-BEGIN/,/VDSHIM-POLICY-END/p' "$S"; } > "$T/policy.inc"
grep -q vd_fsync_lowvalue "$T/policy.inc" || { echo "FAIL: policy block missing"; exit 1; }
cp "$R/tests/fsync/fsync_policy.c" "$R/tests/fsync/fsync_mock.c" "$T/"
gcc -O1 -Wall -Werror -DPOLICY -I"$T" "$T/fsync_policy.c" -o "$T/pol"
"$T/pol" | tee "$T/log1"; grep -q '^PASSED' "$T/log1"
sed 's/^int ioctl(int fd, int req, \.\.\.)$/int ioctl(int fd, unsigned long req, ...)/; s/^int setpriority(int which, int who, /int setpriority(__priority_which_t which, id_t who, /' "$S" > "$T/vdshim.c"
grep -q 'unsigned long req' "$T/vdshim.c" || { echo "FAIL: ioctl prototype not found"; exit 1; }
gcc -O2 -std=gnu99 -fPIC -shared -Wall -Wno-format-truncation -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=0 "$T/vdshim.c" -o "$T/libvdshim.so" -ldl
gcc -O2 -fPIC -shared "$T/fsync_mock.c" -o "$T/fsync_mock.so"
gcc -O1 -w "$T/fsync_policy.c" -o "$T/run" -ldl
mkdir -p "$T/data"
VDSHIM_DATA_ROOT="$T/data" VDSHIM_FASTIO_FLAG="$T/flag" LD_PRELOAD="$T/libvdshim.so:$T/fsync_mock.so" "$T/run" | tee "$T/log2"
grep -q '^PASSED' "$T/log2"
echo "fsync-policy-test: OK"
