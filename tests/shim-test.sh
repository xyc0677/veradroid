#!/bin/sh
# Test of android/device/veradroid/kindle/shim/vdshim.c (libvdshim.so, preloaded into EVERY Android process): the shim is built
# for 32-bit ARM (armhf glibc stands in for bionic; the 32-bit off_t, the 64-bit argument pairs of fallocate64 and the register
# varargs of fcntl / ioctl are the same) and preloaded into tests/shim/shim_test.c under qemu-arm. A mock library after it makes
# fallocate fail with EOPNOTSUPP like ext3 on the 3.0 kernels. Covers the ashmem ioctls and their fd tracking (dup / dup2 / dup3 /
# F_DUPFD / fork / foreign regions / threads), the fcntl / access / faccessat / open wrappers (errno, varargs, mode) and the
# fallocate fallbacks (also offsets beyond 4 GiB, KEEP_SIZE not faked, errors kept).
# Needs: docker (a gcc5 / glibc 2.19 cross-compiler image) and qemu-arm on the host.
set -eu
R=$(cd "$(dirname "$0")/.." && pwd)
IMG=${CROSS_IMG:-vdcross-legacy:gcc5-glibc219}
command -v docker >/dev/null 2>&1 && command -v qemu-arm >/dev/null 2>&1 || { echo "shim-test: needs docker + qemu-arm; skipped"; exit 0; }
T=$(mktemp -d /tmp/vdshim-test.XXXXXX)
trap 'rm -rf "$T"' EXIT
mkdir -p "$T/src" "$T/out" "$T/sysroot/lib"
cp "$R/android/device/veradroid/kindle/shim/vdshim.c" "$R/tests/shim/shim_test.c" "$R/tests/shim/shim_mock.c" "$T/src/"
# glibc declares ioctl(int, unsigned long, ...): same ABI on 32-bit ARM as bionic's ioctl(int, int, ...)
sed 's/^int ioctl(int fd, int req, \.\.\.)/int ioctl(int fd, unsigned long req, ...)/; s/^#define _GNU_SOURCE//; s/^int setpriority(int which, int who, /int setpriority(__priority_which_t which, id_t who, /' "$T/src/vdshim.c" > "$T/src/vdshim_glibc.c"
cid=$(docker create "$IMG"); docker cp "$cid:/usr/arm-linux-gnueabihf/lib/." "$T/sysroot/lib/" >/dev/null; docker rm "$cid" >/dev/null
docker run --rm -v "$T":/w "$IMG" sh -c '
set -e; cd /w; CC=arm-linux-gnueabihf-gcc
$CC -O2 -std=gnu99 -fPIC -shared -static-libgcc -Wall -Werror -D_GNU_SOURCE src/vdshim_glibc.c -o out/libvdshim.so -ldl
$CC -O2 -fPIC -shared -static-libgcc src/shim_mock.c -o out/shim_mock.so
$CC -O2 -pthread -static-libgcc -w src/shim_test.c -o out/shim_test'
cd "$T/out"
BENCH_FILE="$T/bench.io"
[ -w /var/tmp ] && BENCH_FILE="/var/tmp/vdshim-bench.$$.io"
trap 'rm -rf "$T" "$BENCH_FILE"' EXIT
qemu-arm -L "$T/sysroot" -E VDSHIM_FASTIO_FLAG="$T/fastio.flag" -E VDSHIM_BENCH_FILE="$BENCH_FILE" -E LD_PRELOAD="$T/out/libvdshim.so:$T/out/shim_mock.so" ./shim_test | tee "$T/log"
grep -q '^PASSED' "$T/log"
