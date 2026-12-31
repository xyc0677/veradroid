#!/bin/sh
# Static check (#410): the pull-down panel has a "息屏" (screen off / sleep now) quick button that users can add in
# "面板快捷按钮"; both panels (classic Panel and BlocksPanel) send the host "sleepnow" command, which presses powerd's
# power button like the "更多" page's 息屏 entry. Not in the default set.
set -u
R=$(cd "$(dirname "$0")/.." && pwd)
J=$R/android/packages/VeraHome/src/com/veradroid/home
P=$J/Panel.java; B=$J/BlocksPanel.java; I=$J/Icons.java
fail=0
F() { echo "FAIL: $*"; fail=1; }
ids=$(sed -n 's/.*static final String\[\] QUICK_ID = {\(.*\)};.*/\1/p' "$P")
names=$(sed -n 's/.*static final String\[\] QUICK_NAME = {\(.*\)};.*/\1/p' "$P")
ni=$(echo "$ids" | tr ',' '\n' | grep -c '"'); nn=$(echo "$names" | tr ',' '\n' | grep -c '"')
[ "$ni" = "$nn" ] && [ "$ni" -gt 0 ] || F "QUICK_ID ($ni) and QUICK_NAME ($nn) differ in length"
# "sleep" sits at the same index as "息屏"
pi=$(echo "$ids" | tr ',' '\n' | grep -n '"sleep"' | cut -d: -f1)
pn=$(echo "$names" | tr ',' '\n' | grep -n '"息屏"' | cut -d: -f1)
[ -n "$pi" ] && [ "$pi" = "$pn" ] || F "QUICK_ID has no \"sleep\" paired with QUICK_NAME \"息屏\" ($pi/$pn)"
grep 'static final String QUICK_DEFAULT' "$P" | grep -q 'sleep' && F "sleep must not be in QUICK_DEFAULT"
# action + icon in both panels
grep -q 'else if ("sleep".equals(id)) { finish(); sleepNow(handler); }' "$P" || F "classic panel: sleep quick button does not sleep"
grep -q 'if ("sleep".equals(id)) { finish(); Panel.sleepNow(handler); return; }' "$B" || F "blocks panel: sleep tile does not sleep"
for f in "$P" "$B"; do
    grep -q 'if ("sleep".equals(id)) return Icons.Kind.SLEEP;' "$f" || F "$(basename "$f"): no SLEEP icon for the sleep button"
done
body=$(awk '/static void sleepNow\(Handler h\)/{p=1} p{print} p&&/^    }$/{exit}' "$P")
echo "$body" | grep -q 'HostLink.cmd("sleepnow")' || F "Panel.sleepNow does not send host sleepnow"
echo "$body" | grep -q 'postDelayed(.*150)' || F "Panel.sleepNow must wait for the panel to go away first"
grep -q 'CLEAN, LOCK, UNLOCK, CHECK, SLEEP' "$I" && grep -q 'case SLEEP:' "$I" || F "Icons: SLEEP kind not drawn"
# the "更多" page entries still sleep through the same helper
[ "$(grep -c 'HostLink.cmd("sleepnow")' "$P" "$B" | awk -F: '{s+=$2} END {print s}')" = 1 ] || F "sleepnow should only be sent from Panel.sleepNow"
# label translated
for l in en ja; do grep -q '^息屏	' "$R/android/packages/VeraHome/assets/i18n/$l.txt" || F "i18n $l: no 息屏"; done
# the host takes the command on all three lines
for h in pw6 k49 legacy; do
    grep -q 'sleepnow) vd_timeout 5 lipc-set-prop -i com.lab126.powerd powerButton 1' "$R/host/$h/boot/lib/cmd.sh" || F "host/$h cmd.sh has no sleepnow"
done
[ $fail = 0 ] && echo "panel-sleep-quick-test: ok"
exit $fail
