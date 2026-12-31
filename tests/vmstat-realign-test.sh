#!/bin/sh
# 4.9 lab126 内核 /proc/vmstat 名字错位（fix/dropcache）：MediaTek 在 vm_event_item 里加了 PGFMFAULT 没加名字，
# pgmajfault 之后每个名字显示前一个计数。PW5 诊断包的“drop_pagecache 148054”其实是 pgrotated，真正的 drop_pagecache 是 0。
# 用三条线 watchdog.sh 里真正的 vmstat_realign，对 user-device（12-16 14:05）的数据片段检查对齐结果。
set -u
HERE=$(cd "$(dirname "$0")" && pwd); REPO=$(dirname "$HERE")
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail=0
cat > $T/vmstat <<'V'
nr_free_pages 3000
pgpgin 63422144
pgfault 76756424
pgmajfault 953356
pglazyfreed 411308
pgrefill 0
pgsteal_kswapd 11702472
pgsteal_direct 8627058
pgscan_kswapd 1475466
pgscan_direct 12020325
pgscan_direct_throttle 2190569
pginodesteal 0
slabs_scanned 39873
kswapd_inodesteal 3840032
kswapd_low_wmark_hit_quickly 169243
kswapd_high_wmark_hit_quickly 23010
pageoutrun 2277
pgrotated 32768
drop_pagecache 148054
drop_slab 0
pgmigrate_success 0
pgmigrate_fail 992412
compact_migrate_scanned 5012
compact_free_scanned 7285451
compact_isolated 131240686
compact_stall 2058917
compact_fail 2687
compact_success 1447
compact_daemon_wake 1240
zmc_lru_migrated 263
zmc_lru_migration_nomem 0
V
want() { v=$(awk -v k="$2" '$1 == k { print $2 }' $T/out); [ "$v" = "$3" ] || { echo "FAIL $1: $2=$v, want $3"; fail=1; }; }
for tree in pw6 k49 legacy; do
    W=$REPO/host/$tree/boot/lib/watchdog.sh
    sh -n $W || { echo "FAIL $tree watchdog.sh syntax"; fail=1; }
    grep -q 'case "$(uname -r 2>/dev/null)" in 4.9.\*-lab126\*) grep -q "^pgfmfault " $d/kindle-proc-vmstat.txt' $W \
        || { echo "FAIL $tree: diag_save 只在 4.9 lab126 且没有 pgfmfault 时另存对齐版"; fail=1; }
    eval "$(sed -n '/^vmstat_realign() {/,/^}/p' $W)"
    vmstat_realign $T/vmstat > $T/out
    want $tree nr_free_pages 3000            # 错位之前的不动
    want $tree pgmajfault 953356
    want $tree pgfmfault 411308
    want $tree pglazyfreed 0
    want $tree pgrefill 11702472
    want $tree pgscan_kswapd 12020325
    want $tree pgscan_direct 2190569
    want $tree pgscan_direct_throttle 0
    want $tree pgrotated 148054
    want $tree drop_pagecache 0
    want $tree drop_slab 0
    want $tree pgmigrate_success 992412
    want $tree compact_stall 2687
    want $tree compact_success 1240
    want $tree zmc_lru_migrated 0
    [ "$(grep -c '^zmc_lru_migration_nomem ' $T/out)" = 0 ] || { echo "FAIL $tree: 最后一个计数内核没输出，不该编一个值"; fail=1; }
    [ "$(wc -l < $T/out)" = "$(wc -l < $T/vmstat)" ] || { echo "FAIL $tree: 行数应不变（多 pgfmfault、少最后一个）"; fail=1; }
    unset -f vmstat_realign
done
[ $fail = 0 ] && echo "vmstat-realign-test: ok"
exit $fail
