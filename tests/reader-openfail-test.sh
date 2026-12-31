#!/bin/bash
# 打不开的书：直接显示带返回键的菜单；不进“继续阅读”、不记阅读时长、不写进度（走查 12-23 下午）
cd "$(dirname "$0")/.." || exit 1
S=android/packages/VeraHome/src/com/veradroid/home; fail=0
need() { grep -qE "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
need $S/ReaderActivity.java 'openFailed = true;' 'failure is remembered'
need $S/ReaderActivity.java 'Lib\.openFailed\(ReaderActivity\.this, path\)' 'recent mark is withdrawn'
need $S/ReaderActivity.java 'if \(!chromeVisible\) toggleChrome\(\);' 'menu (back button) shown on failure'
need $S/ReaderActivity.java 'tracker == null \|\| path == null \|\| openFailed\) return;' 'no reading time for a failed open'
need $S/ReaderActivity.java 'if \(openFailed\) return;   // 没打开成：没有进度可存' 'no progress save for a failed open'
need $S/ReaderActivity.java 'if \(openFailed\) return L\.t\("打不开这本书"\);' 'seek label is not 分页中'
need $S/Lib.java 'static void openFailed\(Context c, String path\)' 'Lib.openFailed'
for l in en ja; do grep -qF "点左上角 ‹ 回到书库。	" android/packages/VeraHome/assets/i18n/$l.txt || { echo "FAIL $l: hint"; fail=1; }; done
[ $fail = 0 ] && echo "reader-openfail: ok"; exit $fail
