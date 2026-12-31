#!/bin/sh
# 编 libvdshim.so（在 build host 上，root）：sh shim-build.sh <vdshim.c> <输出.so> [额外 -D...]
# 用 AOSP 自带的 gcc 4.9、对着镜像里的 bionic 链接，参数和已发布的 v6 一致（ARMv7、无硬件除法、BIND_NOW、只依赖 libc / libdl）。
set -eu
SRC=$(readlink -f "$1"); OUT=$2; shift 2
A=${AOSP_DIR:-$AOSP_WORK}
W=$(mktemp -d /tmp/shimb.XXXXXX); trap 'rm -rf "$W"' EXIT
cp "$SRC" "$W/vdshim.c"
docker run --rm -u 0 --cpus=2 -e X="$*" -v "$A:/aosp:ro" -v "$W:/work" vdaosp:7.1 bash -ec '
S=/aosp/src; N=$S/prebuilts/ndk/current/platforms/android-24/arch-arm/usr/lib
G=$S/prebuilts/gcc/linux-x86/arm/arm-linux-androideabi-4.9; B=$S/bionic/libc
L=/aosp/out/target/product/kindle/system/lib
$G/bin/arm-linux-androideabi-gcc -march=armv7-a -mtune=cortex-a9 -mfloat-abi=softfp -mfpu=neon -mthumb -O2 -std=gnu99 -fPIC -shared -nostdlib -Wall -Werror -Wno-unused-function $X \
  -isystem $B/include -isystem $B/kernel/uapi -isystem $B/kernel/uapi/asm-arm -isystem $B/kernel/common -isystem $B/arch-arm/include -isystem $S/bionic/libdl/include \
  $N/crtbegin_so.o /work/vdshim.c -L$L -lc -ldl $(ls $G/lib/gcc/arm-linux-androideabi/4.9*/libgcc.a | head -1) $N/crtend_so.o \
  -Wl,-soname,libvdshim.so -Wl,-Bsymbolic -Wl,-z,now -Wl,-z,relro -Wl,--no-undefined -o /work/o.so
$G/bin/arm-linux-androideabi-strip --strip-unneeded /work/o.so'
cat "$W/o.so" > "$OUT"; ls -l "$OUT"
