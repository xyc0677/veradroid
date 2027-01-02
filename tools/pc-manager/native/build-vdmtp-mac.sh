#!/bin/sh
# 编出 macOS 用的 MTP 小工具 vdmtp（arm64 + x86_64 通用二进制，静态链接 libusb 和 libmtp，最低 macOS 11）。
# 用法：sh native/build-vdmtp-mac.sh [工作目录]   产物：vendor/mac/vdmtp
# 需要：Xcode 命令行工具（clang、lipo）、curl。libusb / libmtp 源码从各自的 GitHub Release 下载。
set -eu
HERE=$(cd "$(dirname "$0")/.." && pwd)
WORK=${1:-${TMPDIR:-/tmp}/vdmtp-build}
USBV=1.0.27
MTPV=1.1.23
MINOS=11.0
mkdir -p "$WORK" "$HERE/vendor/mac"
cd "$WORK"
[ -f libusb-$USBV.tar.bz2 ] || curl -fsSL -o libusb-$USBV.tar.bz2 https://github.com/libusb/libusb/releases/download/v$USBV/libusb-$USBV.tar.bz2
[ -f libmtp-$MTPV.tar.gz ] || curl -fsSL -o libmtp-$MTPV.tar.gz https://github.com/libmtp/libmtp/releases/download/v$MTPV/libmtp-$MTPV.tar.gz
for ARCH in arm64 x86_64; do
    P=$WORK/prefix-$ARCH
    M=$WORK/src-$ARCH/libmtp-$MTPV      # vdmtp.c 要用 libmtp 源码里的内部头文件
    if [ ! -f "$P/lib/libmtp.a" ] || [ ! -f "$M/config.h" ]; then
        rm -rf src-$ARCH && mkdir src-$ARCH && cd src-$ARCH
        tar xjf ../libusb-$USBV.tar.bz2 && tar xzf ../libmtp-$MTPV.tar.gz
        HOSTT=$( [ $ARCH = arm64 ] && echo aarch64-apple-darwin || echo x86_64-apple-darwin )
        export CC="clang -arch $ARCH -mmacosx-version-min=$MINOS"
        export CFLAGS="-O2"
        ( cd libusb-$USBV && ac_cv_func_pipe2=no ./configure --host=$HOSTT --prefix="$P" --disable-shared --enable-static >/dev/null && make -j8 >/dev/null && make install >/dev/null )
        ( cd libmtp-$MTPV && PKG_CONFIG_PATH="$P/lib/pkgconfig" LIBUSB_CFLAGS="-I$P/include/libusb-1.0" LIBUSB_LIBS="-L$P/lib -lusb-1.0" \
            ./configure --host=$HOSTT --prefix="$P" --disable-shared --enable-static --disable-mtpz --with-udev=no >/dev/null \
            && make -C src -j8 >/dev/null && make -C src install >/dev/null && make install-data-am >/dev/null 2>&1 || true )
        [ -f "$P/lib/libmtp.a" ] || { cp libmtp-$MTPV/src/.libs/libmtp.a "$P/lib/" && cp libmtp-$MTPV/src/libmtp.h "$P/include/"; }
        cd "$WORK"
    fi
    clang -arch $ARCH -mmacosx-version-min=$MINOS -O2 -Wall -I"$P/include" -I"$P/include/libusb-1.0" -I"$M" -I"$M/src" -o vdmtp-$ARCH "$HERE/native/vdmtp.c" \
        "$P/lib/libmtp.a" "$P/lib/libusb-1.0.a" -liconv -framework IOKit -framework CoreFoundation -framework Security
done
sh "$HERE/native/test-vdmtp-reset.sh" "$WORK"
lipo -create -output "$HERE/vendor/mac/vdmtp" vdmtp-arm64 vdmtp-x86_64
codesign -s - -f "$HERE/vendor/mac/vdmtp" 2>/dev/null || true
lipo -info "$HERE/vendor/mac/vdmtp"
