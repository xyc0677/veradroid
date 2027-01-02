#!/bin/sh
# #851 收藏夹 / 阅读记录被清空：回到 Kindle 时逐个文件重扫，不整库重扫（100 个以内）；三条线都测
ROOT=$(cd "$(dirname "$0")/.." && pwd); TMP=$(mktemp -d) || exit 1; trap 'rm -rf "$TMP"' EXIT
for v in k49 pw6 legacy; do
# 3. fw_docs_mark / fw_docs_rescan (#538): future-mtime library (vfat TZ skew), special chars, small add/mod/del, bulk >30
T3="$TMP/$v"
mkdir -p "$T3/base/documents/sub" "$T3/base/documents/book1.sdr" "$T3/w" "$T3/bin" "$T3/vd" "$T3/sys"
: > "$T3/lipc.log"
cat > "$T3/bin/lipc-set-prop" <<EOF
#!/bin/sh
printf '%s\n' "\$*" >> "$T3/lipc.log"
EOF
chmod +x "$T3/bin/lipc-set-prop"

# Create 40 books with future mtime (year 2035, simulating vfat UTC+8 vs Kindle UTC skew)
i=1
while [ "$i" -le 40 ]; do
    f="$T3/base/documents/future_book_${i}.azw3"
    printf 'book %s\n' "$i" > "$f"
    touch -t 203501010000 "$f"
    i=$((i + 1))
done
printf 'special\n' > "$T3/base/documents/Harry Potter's Book | Vol 1.azw3"
touch -t 203501010000 "$T3/base/documents/Harry Potter's Book | Vol 1.azw3"
printf 'lock\n' > "$T3/base/documents/transient.lck"

(
    PATH="$T3/bin:$PATH"
    W="$T3/w"; VD="$T3/vd"; SYS="$T3/sys"; FW_DOCS_BASE="$T3/base"
    . "$ROOT/host/$v/boot/lib/framework.sh"
    t() { :; }

    # 3a: Snapshot mode with 41 future-mtime books + transient .lck removed + .sdr touched -> 0 lipc calls
    fw_docs_mark
    # Wait for background snapshot to finish
    _w=0
    while [ ! -f "$W/docs.snap" ] && [ "$_w" -lt 50 ]; do sleep 0.1 2>/dev/null || sleep 1; _w=$((_w + 1)); done
    [ -s "$W/docs.snap" ] || exit 31
    rm -f "$T3/base/documents/transient.lck"
    printf 'sdr-touch\n' > "$T3/base/documents/book1.sdr/state.apnx"
    : > "$T3/lipc.log"
    fw_docs_rescan "$W" "1000" "1050"
    [ ! -s "$T3/lipc.log" ] || exit 32

    # 3b: Fallback mode (no docs.snap, only docs.mark) with 41 future-mtime books -> 0 lipc calls
    : > "$W/docs.mark"
    rm -f "$W/docs.snap" "$W/docs.list"
    : > "$T3/lipc.log"
    fw_docs_rescan "$W" "1000" "1050"
    [ ! -s "$T3/lipc.log" ] || exit 33

    # 3c: Snapshot mode: add 1 book with spaces/quotes + modify 1 book size (same mtime) + delete 2 books -> 4 reScanFile, NO doFullScan
    fw_docs_snap "$FW_DOCS_BASE" "$W/docs.snap"
    : > "$W/docs.mark"
    printf 'new content\n' > "$T3/base/documents/sub/New Book's Title.epub"
    printf 'book 1 modified longer\n' > "$T3/base/documents/future_book_1.azw3"
    touch -t 203501010000 "$T3/base/documents/future_book_1.azw3"
    rm -f "$T3/base/documents/future_book_2.azw3" "$T3/base/documents/future_book_3.azw3"
    : > "$T3/lipc.log"
    fw_docs_rescan "$W" "1000" "1050"
    ! grep -q 'doFullScan' "$T3/lipc.log" || exit 34
    grep -q "reScanFile /mnt/us/documents/sub/New Book's Title.epub" "$T3/lipc.log" || exit 35
    grep -q 'reScanFile /mnt/us/documents/future_book_1.azw3' "$T3/lipc.log" || exit 36
    grep -q 'reScanFile /mnt/us/documents/future_book_2.azw3' "$T3/lipc.log" || exit 37
    grep -q 'reScanFile /mnt/us/documents/future_book_3.azw3' "$T3/lipc.log" || exit 38

    # 已经扫过的入口（fw_rescan_one 记下的）不再扫
    fw_docs_snap "$FW_DOCS_BASE" "$W/docs.snap"; : > "$W/docs.mark"; echo changed > "$T3/base/documents/VeraDroid.sh"
    echo documents/VeraDroid.sh > "$W/docs.rescanned"; : > "$T3/lipc.log"; fw_docs_rescan "$W" 1000 1050
    [ ! -s "$T3/lipc.log" ] || exit 40

    # 3d: Bulk > 100 genuine additions -> triggers doFullScan 1
    fw_docs_snap "$FW_DOCS_BASE" "$W/docs.snap"
    : > "$W/docs.mark"
    j=1
    while [ "$j" -le 102 ]; do
        printf 'bulk %s\n' "$j" > "$T3/base/documents/bulk_${j}.epub"
        j=$((j + 1))
    done
    : > "$T3/lipc.log"
    fw_docs_rescan "$W" "1000" "1050"
    grep -q 'doFullScan 1' "$T3/lipc.log" || exit 39
)
rc=$?; [ $rc = 0 ] || { echo "FAIL: $v ($rc)"; exit 1; }
done
# 脚本里除了“一次变了 100 个以上”之外不许再有整库重扫
n=$(grep -rhE 'lipc-set-prop com.lab126.scanner doFullScan' "$ROOT/host" "$ROOT/kual" "$ROOT"/cloud/static/*.sh | grep -cv '_fw_tmo 4\|elif')
[ "$n" -le 3 ] || { echo "FAIL: $n other full scans"; exit 1; }
echo PASS
