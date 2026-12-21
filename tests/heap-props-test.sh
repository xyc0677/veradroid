#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Exercise heap_fix against a synthetic system tree. Never edit host properties.
cd "$(dirname "$0")/.." || exit 2
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' 0
W=$T/run
R=$T/root
SYS=$T/sys
mkdir -p "$W" "$R/system" "$SYS" || exit 2
prop=$R/system/build.prop
fail() { echo "FAIL $host: $*" >&2; exit 1; }
t() { :; }
# Supply only the memory size. Pass the real property merge through to awk.
awk() {
    if [ "$2" = /proc/meminfo ]; then echo "$ram"
    else command awk "$@"; fi
}
CPU_CORES=2
for host in k49 pw6 legacy; do
    file=host/$host/boot/lib/memory.sh
    sh -n "$file" || fail syntax
    . "$file"
    ram=485604
    COMPILE_BIG_LOW=on
    cat > "$prop" <<'PROP'
# comment
ro.keep=one=two

dalvik.vm.heapstartsize=3m
dalvikXvmYheapstartsize=untouched
dalvik.vm.heapstartsize=5m
ro.hwui.texture_cache_size=7
PROP
    chmod 644 "$prop"
    heap_fix
    [ "$(grep -c '^dalvik[.]vm[.]heapstartsize=8m$' "$prop")" = 2 ] || fail duplicates
    grep -qx 'dalvikXvmYheapstartsize=untouched' "$prop" || fail 'key matched as regex'
    grep -qx 'ro.keep=one=two' "$prop" || fail unrelated
    grep -qx 'pm.dexopt.first-boot=verify-at-runtime' "$prop" || fail dexopt
    grep -qx 'dalvik.vm.jitthreshold=3000' "$prop" || fail jit
    grep -qx 'ro.hwui.texture_cache_size=12' "$prop" || fail hwui
    [ "$(grep -c '^persist.sys.strictmode.disable=' "$prop")" = 1 ] || fail 'repeated request'
    [ "$(sed -n '8p' "$prop")" = dalvik.vm.heapgrowthlimit=128m ] || fail 'append order'
    [ "$(ls -l "$prop" | cut -c1-10)" = -rw-r--r-- ] || fail 'mode changed'
    cp "$prop" "$T/expected"
    ln "$prop" "$T/original" || fail link
    heap_fix
    cmp -s "$prop" "$T/expected" || fail 'second run changed contents'
    [ "$prop" -ef "$T/original" ] || fail 'unchanged file replaced'
    rm "$T/original"
    ram=957000
    echo 'ro.keep=1' > "$prop"
    heap_fix
    grep -qx 'dalvik.vm.jitthreshold=800' "$prop" || fail 'large heap profile'
    grep -q 'ro.config.low_ram=' "$prop" && fail 'unexpected low RAM'
    if [ "$host" = legacy ]; then
        ram=240000
        echo 'ro.keep=1' > "$prop"
        ( HEAP_START=6m; MAX_STARTING_BG=1; heap_fix )
        grep -qx 'dalvik.vm.heapstartsize=6m' "$prop" || fail 'legacy heap override'
        grep -qx 'dalvik.vm.heapgrowthlimit=96m' "$prop" || fail 'legacy heap limit'
        grep -qx 'ro.config.max_starting_bg=1' "$prop" || fail 'legacy background limit'
    fi
    # Loss of the scratch directory must not lose the low RAM settings.
    ram=485604
    COMPILE_BIG_LOW=off
    echo 'ro.keep=1' > "$prop"
    ( W=$T/missing; heap_fix ) 2>/dev/null
    grep -qx 'ro.config.low_ram=true' "$prop" || fail fallback
    grep -q 'pm.dexopt.first-boot=' "$prop" && fail 'dexopt opt-out'
    # A failed publication must leave the original file and no temporary files.
    cp "$prop" "$T/expected"
    ( mv() { return 1; }; heap_props_apply "$prop" 'ro.keep=2' ) && fail 'rename succeeded'
    cmp -s "$T/expected" "$prop" || fail 'damaged original'
    [ -z "$(find "$R/system" "$W" -type f ! -name build.prop -print)" ] || fail 'scratch file left behind'
done
echo 'heap-props-test OK'
