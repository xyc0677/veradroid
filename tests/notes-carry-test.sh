#!/bin/sh
# 阅读器笔记（book_notes）和生词本（vocab.json）跟着 Android 内部存储走（Store 的 files/，Carry）：卸载重装（只留 data/media →
# backup/media-keep）、全新安装（清 Android 数据，只留 data/media）以后和读书统计、进度一样还在。静态检查 + 有 JDK 时跑 JVM 测试（build host 上有）。
cd "$(dirname "$0")/.." || exit 2
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
fail=0
need()   { grep -qE "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
forbid() { grep -qE "$2" "$1" && { echo "FAIL $(basename "$1"): $3"; fail=1; } || true; }
forbid "$S/BookNotes.java" 'getFilesDir\(\)' 'notes not in the app data dir (wiped by uninstall / factory reset)'
forbid "$S/Vocab.java"     'getFilesDir\(\)' 'vocab not in the app data dir'
need   "$S/BookNotes.java" 'Store\.carried\(ctx, rel\(bookPath\)\)' 'notes through Store.carried'
need   "$S/BookNotes.java" 'Store\.carriedDelete\(ctx, rel\(bookPath\)\)' 'purge deletes both copies'
need   "$S/BookNotes.java" 'Store\.carriedMove\(ctx, rel\(from\), rel\(to\)\)' 'rename moves both copies'
need   "$S/Vocab.java"     'Store\.carried\(c, "vocab\.json"\)' 'vocab through Store.carried'
need   "$S/Store.java"     'return Carry\.file\(d, c\.getFilesDir\(\), rel\)' 'Store.carried uses Carry'
forbid "$S/Carry.java"     '^import android\.' 'Carry stays plain Java (JVM test)'
# 卸载留下的是 data/media（.vdhome 在里面）；装回去以后 afterboot 把 .vdhome 交给新的 VeraHome uid
for l in pw6 k49 legacy; do
    need host/$l/boot/uninstall.sh 'mv "\$SYS/data/media" "\$KEEP"' "$l: uninstall keeps data/media"
    need host/$l/boot/lib/afterboot.sh 'for hd in \.vdhome VeraDroid' "$l: afterboot hands .vdhome to the new VeraHome uid"
done
if command -v javac >/dev/null 2>&1 && javac -version >/dev/null 2>&1; then
    o=${TMPDIR:-/tmp}/vd-carry-jvm.$$; rm -rf $o; mkdir -p $o/cls $o/run
    javac -encoding UTF-8 -nowarn -d $o/cls $S/Carry.java $H/tests-jvm/com/veradroid/home/CarryTest.java 2>&1 | grep -v '^Note'
    java -cp $o/cls com.veradroid.home.CarryTest $o/run || fail=1
    rm -rf $o
else
    echo "no JDK here: JVM test skipped (install a JDK and run sh tests/notes-carry-test.sh)"
fi
[ $fail = 0 ] && echo "notes-carry: ok"
exit $fail
