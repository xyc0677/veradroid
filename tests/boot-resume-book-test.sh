#!/bin/sh
# 启动后直接翻开自带阅读器里最后看的那本书（#714，BootResume），不需要设备：看几处接线还在
cd "$(dirname "$0")/.." || exit 2
D=android/packages/VeraHome/src/com/veradroid/home; f=0
need() { grep -qE "$2" "$D/$1" && echo "ok   $3" || { echo "FAIL $3"; f=1; }; }
need ReaderActivity.java 'BootResume\.noteReader\(this, path\);' 'the reader records its book when it comes to the front'
need BootResume.java 'if \(pkg\.equals\(c\.getPackageName\(\)\)\) \{ openBook' 'boot: our own package means the built-in reader'
need BootResume.java 'path == null \|\| !new java\.io\.File\(path\)\.isFile\(\)' 'a deleted book leaves you on the home screen'
need BootResume.java 'putString\(KEY_PKG, own\)\.putString\(KEY_BOOK, path\)' 'package and book are written together'
awk '/static void noteForeground/{p=1} p&&/pkg.equals\(c.getPackageName\(\)\)\) return/{ok=1} p&&/^    }/{exit} END{exit !ok}' $D/BootResume.java && echo "ok   the home screen coming to the front does not overwrite the record" || { echo "FAIL noteForeground must ignore our own package"; f=1; }
for l in en ja; do n=$(grep -c '自带阅读器里最后看的那本书\|最后看的是自带阅读器里的书，就直接翻开那本' android/packages/VeraHome/assets/i18n/$l.txt); [ "$n" = 2 ] && echo "ok   $l strings" || { echo "FAIL $l strings ($n)"; f=1; }; done
[ $f = 0 ] && echo "PASS boot-resume-book"; exit $f
