#!/bin/sh
# 经典刊头（反馈 #760 KPW5）：首页刊头可以在设置里切回第九轮（b7515f48）以前的大日期样式。静态检查，不连设备。
set -u
HERE=$(cd "$(dirname "$0")" && pwd); H=$(dirname "$HERE")/android/packages/VeraHome; S=$H/src/com/veradroid/home; fail=0
need() { grep -qE "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
D=$S/Deco.java
need $D 'static final String CLASSIC_KEY = "mast_classic";' 'pref key'
need $D 'getBoolean\(CLASSIC_KEY, false\)' 'off by default'
need $D 'if \(classic\) \{' 'onDraw dispatches to the classic drawing'
need $D 'private void drawBig\(Canvas cv, float w, float d\)' 'classic drawing'
need $D "if \(inside\(w, d\) != null\) return;" "no room: quote below the date, never cut"
need $D 'while \(n > 1 && tp\.measureText\(by\.substring\(0, n\) \+ "…"\) > q1 - q0\) n--;' 'author truncation always ends'
need $S/HomeActivity.java 'localSwitch\(list, "经典刊头", .*Deco\.MastheadView\.CLASSIC_KEY, false\)' 'classic home switch'
need $S/HomeActivity.java '\+ "\|" \+ prefs\.getBoolean\(Deco\.MastheadView\.CLASSIC_KEY, false\)' 'classic home rebuilds on change'
need $S/BlocksSettings.java 'Blocks\.row\(a, "经典刊头", ' 'blocks switch'
need $S/BlocksSettings.java 'S_CARDS: return .*"\|mc" \+' 'cards settings page sig'
[ "$(grep -c '"|mc" + prefs.getBoolean(Deco.MastheadView.CLASSIC_KEY, false)' $S/BlocksHome.java)" = 3 ] || { echo "FAIL BlocksHome.java: page / layout / card sig must all follow the switch"; fail=1; }
for l in en ja; do for k in "经典刊头" "刊头用以前的大日期样式" "刊头用以前的大日期样式：大号日期、星期、农历和连续阅读天数。关掉是现在的每日一句。" "连续天数"; do
    awk -F'\t' -v k="$k" '$1 == k && $2 != "" { f = 1 } END { exit !f }' $H/assets/i18n/$l.txt || { echo "FAIL $l.txt: $k"; fail=1; }
done; done
[ $fail = 0 ] && echo "masthead-classic-test: PASS"; exit $fail
