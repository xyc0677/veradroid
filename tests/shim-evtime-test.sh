#!/bin/sh
# 输入事件时间戳比现在晚时压回现在（vdshim.c 的 read()，#809 KS3 手写一两笔就卡死）。把那一段从源码里抠出来，本机编译跑。
set -eu
R=$(cd "$(dirname "$0")/.." && pwd); SRC=$R/android/device/veradroid/kindle/shim/vdshim.c
command -v gcc >/dev/null 2>&1 || { echo "shim-evtime-test: no gcc, skipped"; exit 0; }
T=$(mktemp -d "${TMPDIR:-/tmp}/evtime.XXXXXX"); trap 'rm -rf "$T"' EXIT
{
cat <<'C'
#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdio.h>
#include <string.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>
#define MAXFD 8192
C
sed -n '/^struct vd_input_event {/,/^int close(int fd)/p' "$SRC" | sed '$d'
cat <<'C'
static int fails;
#define CK(c, m) do { int k = (c); printf("  %s %s\n", k ? "ok  " : "FAIL", m); fails += !k; } while (0)
int main(void)
{
    int p[2]; if (pipe(p)) return 2;
    struct timespec n; clock_gettime(CLOCK_MONOTONIC, &n);
    struct vd_input_event in[4] = { { n.tv_sec + 3, 5, 3, 0, 11 }, { n.tv_sec + 3, 5, 0, 0, 0 }, { n.tv_sec - 20, 7, 3, 1, 22 }, { n.tv_sec - 20, 7, 0, 0, 0 } }, o[4];
    if (write(p[1], in, sizeof in) < 0) return 2;
    CK(read(p[0], o, sizeof o) == (ssize_t)sizeof o && !memcmp(in, o, sizeof o), "not an input device: untouched");
    evdevfd[p[0]] = 1; have_evdev = 1;
    if (write(p[1], in, sizeof in) < 0) return 2;
    CK(read(p[0], o, sizeof o) == (ssize_t)sizeof o, "length kept");
    clock_gettime(CLOCK_MONOTONIC, &n);
    CK(o[0].sec < n.tv_sec || (o[0].sec == n.tv_sec && o[0].usec * 1000 <= n.tv_nsec), "future stamp pulled back to now");
    CK(o[0].sec >= n.tv_sec - 1 && o[0].type == 3 && o[0].value == 11 && o[0].sec == o[1].sec && o[0].usec == o[1].usec, "the rest of the event kept, one time per read");
    CK(o[2].sec == in[2].sec && o[2].usec == 7 && o[2].value == 22, "old stamp untouched");
    CK(ev_future_n == 1, "counted once per report");
    close(p[1]); CK(read(p[0], o, sizeof o) == 0, "EOF passes");
    CK(read(-1, o, sizeof o) == -1, "error passes");
    return fails != 0;
}
C
} > "$T/t.c"
gcc -O1 -Wall -Wno-unused-function -o "$T/t" "$T/t.c" -ldl && "$T/t"
grep -q 'evdevfd\[fd\] = 0' "$SRC" && echo "  ok   close clears the mark" || { echo "  FAIL close keeps the mark"; exit 1; }
for h in pw6 k49 legacy; do grep -q 'v7 input events never from the future' "$R/host/$h/bin/libvdshim.so" && echo "  ok   $h ships v7" || { echo "  FAIL $h: old libvdshim.so"; exit 1; }; done
echo "shim-evtime-test OK"
