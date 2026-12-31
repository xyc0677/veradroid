#!/bin/sh
# R56：“低内存机型”只在 MemClass 里判断（按总内存 < 700 MB）。VeraDroid 所有机型都设了 ro.config.low_ram=true，
# 别处直接调 isLowRamDevice() 就会把 1 GB / Scribe 当成 512 MB（阅读器预解码、#444 漫画缓存、桌面清缓存都踩过）。
cd "$(dirname "$0")/.." || exit 1
S=android/packages/VeraHome/src/com/veradroid/home
fail=0
bad=$(grep -ln 'isLowRamDevice()' $S/*.java | grep -v '/MemClass.java$')
[ -z "$bad" ] || { echo "FAIL 直接调 isLowRamDevice()：$bad"; fail=1; }
grep -q 'LOW_BYTES = 700L \* 1024 \* 1024' $S/MemPolicy.java || { echo "FAIL MemPolicy 阈值不是 700 MB"; fail=1; }
for f in ReaderPrerenderPolicy ImagePager; do grep -q 'return MemPolicy.lowRam(isLowRamDevice, totalMemBytes);' $S/$f.java || { echo "FAIL $f.lowRam 没走 MemClass"; fail=1; }; done
[ $fail = 0 ] && echo "lowram: ok"
exit $fail
