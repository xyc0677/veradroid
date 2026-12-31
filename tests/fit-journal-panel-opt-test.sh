#!/bin/sh
# Static check (#565 / #558).
# #565: the reading journal overview sits in a FitColumn that scales all its text down (to 0.6x at most) when a large
#       desktop size plus a tall / wide system font no longer fits one page; the big numbers are single-line so the
#       width check sees them.
# #558: in the blocks panel the "optimize" button and its result card are one block (they change pages together)
#       and the panel turns to that block when the result appears; the button shows background compile progress.
set -u
R=$(cd "$(dirname "$0")/.." && pwd)
J=$R/android/packages/VeraHome/src/com/veradroid/home
fail=0
F() { echo "FAIL: $*"; fail=1; }
grep -q 'class FitColumn extends LinearLayout' "$J/FitColumn.java" || F "FitColumn missing"
grep -q 'MIN = 0.6f' "$J/FitColumn.java" || F "FitColumn min scale not 0.6"
grep -q 'TypedValue.COMPLEX_UNIT_PX' "$J/FitColumn.java" || F "FitColumn does not scale text in px"
ov=$(sed -n '/private void overview()/,/private View stat(/p' "$J/JournalActivity.java")
echo "$ov" | grep -q 'FitColumn col = new FitColumn(this)' || F "overview not in FitColumn"
echo "$ov" | grep -q 'body.addView(col' || F "FitColumn not added to body"
[ "$(echo "$ov" | grep -c 'body.addView(')" = 1 ] || F "overview still adds rows straight to body"
echo "$ov" | grep -q 'col.addFlex(new WeekBars' || F "week chart height does not scale"
sed -n '/private View stat(/,/^    }/p' "$J/JournalActivity.java" | grep -q 'v.setSingleLine(true)' || F "stat value not single-line"
B=$J/BlocksPanel.java
grep -q 'optBox.addView(optBar' "$B" || F "optimize button not in optBox"
grep -q 'optBox.addView(optCard' "$B" || F "result card not in optBox"
grep -q 'body.addView(optCard' "$B" && F "result card still a separate body child"
sed -n '/private void showResult(/,/^    }/p' "$B" | grep -q 'revealOpt()' || F "showResult does not reveal the card"
grep -q 'paintCompile();' "$B" || F "panel open does not paint compile progress"
for f in en ja; do grep -q '^正在后台优化应用 {0}/{1}	' "$R/android/packages/VeraHome/assets/i18n/$f.txt" || F "$f.txt missing compile hint"; done
[ $fail = 0 ] && echo "fit-journal-panel-opt: OK"
exit $fail
