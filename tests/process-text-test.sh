#!/bin/sh
# 在任何应用里划词查词（ACTION_PROCESS_TEXT，对标清单第 4 项）：清单文件登记、用同一套词典和生词本
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
M=android/packages/VeraHome/AndroidManifest.xml; J=android/packages/VeraHome/src/com/veradroid/home/ProcessTextActivity.java
[ -f $J ] || { echo "FAIL no ProcessTextActivity.java"; exit 1; }
sed -n '/android:name=".ProcessTextActivity"/,/<\/activity>/p' $M > /tmp/vd-pt.$$
grep -q 'android.intent.action.PROCESS_TEXT' /tmp/vd-pt.$$ && grep -q 'android:mimeType="text/plain"' /tmp/vd-pt.$$ && grep -q 'android.intent.category.DEFAULT' /tmp/vd-pt.$$ \
    && ok "manifest: PROCESS_TEXT filter for text/plain" || bad "manifest: PROCESS_TEXT filter missing or incomplete"
grep -q 'android:exported="true"' /tmp/vd-pt.$$ && grep -q 'excludeFromRecents="true"' /tmp/vd-pt.$$ && ok "manifest: exported, not in recents" || bad "manifest: exported / excludeFromRecents"
grep -q 'Translucent' /tmp/vd-pt.$$ && ok "manifest: translucent (the calling app stays visible)" || bad "manifest: not translucent"
rm -f /tmp/vd-pt.$$
grep -q 'EXTRA_PROCESS_TEXT' $J && grep -q 'Dict.lookup(books, text, 0)' $J && grep -q 'Vocab.add(' $J && ok "looks up with the reader's dictionaries, can add to the word list" || bad "lookup / word list not wired"
grep -q 'MAX_TEXT = 200' $J && grep -q 's.length() > MAX_TEXT' $J && ok "long selections are cut" || bad "no length limit"
# 每条出口都要 finish()：透明页留在前台会挡住原来的应用
n=$(grep -c 'finish()' $J); [ "$n" -ge 5 ] && ok "every way out finishes the page ($n)" || bad "only $n finish() calls"
grep -q 'setOnCancelListener' $J && ok "back / tapping outside closes the page" || bad "cancel not handled"
[ $fail = 0 ] && echo "process-text-test: PASS" || { echo "process-text-test: FAIL"; exit 1; }
