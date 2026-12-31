#!/bin/sh
# 经典小票（反馈 #431 KPW5）：首页“今日小票”可以在设置里切回第九轮（b7515f48）以前的锯齿票据样式。
# 静态检查，不连设备：
#  1. 开关 prefs home / today_classic，默认关（= 现在的素净样式）；两种画法都在
#  2. 经典桌面、方块桌面的设置里都有开关；改了开关首页 / 卡片 / 设置页签名都会变（马上重画）
#  3. 经典画法：锯齿 + 撕口 + 条形码；跟卡片大小走（dd）；窄屏不放“在读”；书名截短一定结束；中文以外不叠中英两行
#  4. en / ja 词条齐
set -u
HERE=$(cd "$(dirname "$0")" && pwd); REPO=$(dirname "$HERE")
H=$REPO/android/packages/VeraHome
S=$H/src/com/veradroid/home
fail=0
need()   { grep -qE "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
forbid() { grep -qE "$2" "$1" && { echo "FAIL $(basename "$1"): $3"; fail=1; } || true; }

D=$S/Deco.java
# 1. 开关和两种画法
need $D 'static final String CLASSIC_KEY = "today_classic";' 'classic receipt pref key'
need $D 'getBoolean\(CLASSIC_KEY, false\)' 'classic receipt is off by default'
need $D 'if \(classic\) \{ drawClassic\(cv, w, h, d\); return; \}' 'onDraw dispatches to the classic drawing'
need $D 'dd\(\) \* \(classic \? 118 : 96\)' 'classic is 118 high, plain stays 96 (both follow card size)'
need $D 'cv\.drawText\(L\.t\("本周"\), rx' 'plain style (this week + 7 squares) still there'
# 2. 设置和签名
need $S/HomeActivity.java 'localSwitch\(list, "经典小票", .*Deco\.TodayStub\.CLASSIC_KEY, false\)' 'classic home settings switch'
need $S/HomeActivity.java '\+ "\|" \+ prefs\.getBoolean\(Deco\.TodayStub\.CLASSIC_KEY, false\);' 'classic home rebuilds when the switch changes (homeSig)'
need $S/BlocksSettings.java 'Blocks\.row\(a, "经典小票", ' 'blocks settings switch'
need $S/BlocksSettings.java 'putBoolean\(Deco\.TodayStub\.CLASSIC_KEY, on\)' 'blocks switch writes the pref'
need $S/BlocksSettings.java 'S_CARDS: return .*"\|tc" \+ prefs\.getBoolean\(Deco\.TodayStub\.CLASSIC_KEY' 'cards settings page sig has the switch'
need $S/BlocksHome.java 'case HOME: \{' 'blocks home sig'
need $S/BlocksHome.java '"\|tc" \+ prefs\.getBoolean\(Deco\.TodayStub\.CLASSIC_KEY, false\) \+ "\|" \+ Stats\.weekMs' 'blocks home page sig has the switch'
need $S/BlocksHome.java 'if \("today"\.equals\(id\)\) return .*"\|tc" \+ prefs\.getBoolean\(Deco\.TodayStub\.CLASSIC_KEY' 'today card sig has the switch (card redrawn, not reused)'
# 3. 经典画法
C=$(mktemp); trap 'rm -f "$C"' EXIT
sed -n '/private void drawClassic(/,/^        private void fitText(/p' $D > "$C"
[ -s "$C" ] || { echo "FAIL Deco.java: drawClassic not found"; fail=1; }
need "$C" 'cut\.addCircle\(d \* 2, y, bite' 'zigzag (scalloped) edges'
need "$C" 'body\.op\(cut, Path\.Op\.DIFFERENCE\)' 'ticket outline cut by the bites'
need "$C" 'DashPathEffect' 'dashed tear line'
need "$C" 'rnd\.nextInt\(3\)' 'barcode'
need "$C" '"TODAY"' 'TODAY headline'
need "$C" 'boolean wide = w > d \* 440;' 'narrow screens / large cards: no right column'
need "$C" 'if \(wide\) \{' 'right column only when wide'
need "$C" 'cx1 = wide \? w \* 0\.66f : w - d \* 16' 'narrow: three cells spread to the right edge'
need "$C" 'while \(n > 1 && tp\.measureText\(open \+ day\.title\.substring\(0, n\)' 'title truncation shrinks the source title (no endless loop, 2.0.89 white screen)'
forbid "$C" 't = t\.substring\(0, t\.length\(\) - 2\) \+ "…》"' 'old endless-loop truncation is back'
need "$C" 'boolean zh = L\.zh\(\);' 'language aware'
need "$C" 'L\.t\(cells\[i\]\[1\]\)' 'non-Chinese UI: one translated label per cell'
need "$C" 'L\.t\("点开看完整日票"\)' 'footer translated'
need "$C" 'p\.setColor\(Color\.WHITE\); cv\.drawPath\(body, p\)' 'white ticket face (readable on wallpapers)'
need $D 'private void fitText\(' 'fitText helper'
F=$(mktemp); sed -n '/private void fitText(/,/^        }/p' $D > "$F"
need "$F" 'while \(sz > min && tp\.measureText\(s\) > room\)' 'fitText shrinks first'
need "$F" 'while \(n > 1 && tp\.measureText\(s\.substring\(0, n\) \+ "…"\) > room\) n--;' 'fitText truncation always ends'
rm -f "$F"
# 长按卡片改大小后马上重搭（以前卡片大小不在签名里，要等下次重搭才变）
need $S/BlocksHome.java 'invalidate\(HOME\);' 'card size change invalidates the home page'
need $S/BlocksHome.java 'private String cardSig\(String id\) \{ return cardData\(id\) \+ "\|cs" \+ cardSize\(id\); \}' 'card sig includes the card size (only that card is rebuilt)'
# 经典风格：从下拉面板“全部设置”（单独的 Activity）改了开关回来，主页按签名重搭
need $S/HomeActivity.java 'if \(!standalone && !inSettings && !Blocks\.on\(this\) && mainTab == TAB_HOME && homeRoot != null && !homeSig\(\)\.equals\(homeSigBuilt\)\) showMain\(TAB_HOME\);' 'classic home rebuilds on resume when its settings changed'
# 安全模式仍不画小票
need $S/BlocksHome.java '\("masthead"\.equals\(id\) \|\| "today"\.equals\(id\)\) && LaunchGuard\.safe\) return null' 'safe mode skips the receipt'
# 4. 词条
for l in en ja; do
    for k in '经典小票' '今日时长' '今日翻页' '点开看完整日票' '今日小票用以前的锯齿样式' \
             '今日阅读小票用以前的锯齿票据样式：条形码、撕口、在读的书和进度。关掉是现在的素净样式。' '状态' '在读' '开卷' '待读' '还没开始' '页' '连续天数'; do
        grep -qF "$k	" $H/assets/i18n/$l.txt || { echo "FAIL i18n/$l.txt: no entry for $k"; fail=1; }
    done
done
[ $fail = 0 ] && echo "receipt-classic: ok"
exit $fail
