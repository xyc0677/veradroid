#!/bin/bash
# 2.0.199–2.0.201 走查的界面小问题
cd "$(dirname "$0")/.." || exit 1
S=android/packages/VeraHome/src/com/veradroid/home; A=android/packages/VeraHome/assets/i18n; fail=0
need() { grep -qF "$2" $S/$1 || { echo "FAIL $1: $3"; fail=1; }; }
# 1 首页 ⋮ 和设置页 ⋮ 里的“回到 Kindle”也看“回到 Kindle 前确认”开关
need HomeActivity.java 'case 5: exitToKindle();' 'home menu asks before leaving'
need HomeActivity.java 'case 3: exitToKindle();' 'settings menu asks before leaving'
! grep -qE 'case [0-9]+: HostLink\.cmd\("exit"\)' $S/HomeActivity.java || { echo "FAIL: a menu item still exits without the confirm switch"; fail=1; }
# 2 设置搜索框打开后主动要键盘
awk '/b\.positive\("搜索"/,/^    }/' $S/HomeActivity.java | grep -q 'imm.showSoftInput(et, 0);' || { echo "FAIL: settings search does not ask for the keyboard"; fail=1; }
# 4 “灰度抖动”的说明不再带“封面”（搜“封面 / 启动图标”时被它带出来排第二）
! grep -qF '封面和插图的过渡更自然' $S/HomeActivity.java || { echo "FAIL: dither description still mentions covers"; fail=1; }
for l in en ja; do grep -qF '图片和插图的过渡更自然。	' $A/$l.txt || { echo "FAIL $l: dither description"; fail=1; }; done
# 6 栏目标题不单独留在页底
[ "$(grep -A14 'static TextView sectionTitle' $S/Blocks.java | grep -c 'h.setTag("grouphead");')" = 2 ] || { echo "FAIL: sectionTitle must be tagged grouphead in both styles"; fail=1; }
# 7 英文面板刷新模式的“漫画/均衡”放得进胶囊
grep -qF '漫画/均衡	Balanced' $A/en.txt || { echo "FAIL en: 漫画/均衡"; fail=1; }
# 3 经典统计页最下面的说明和底部按钮之间留够空
need StatsActivity.java 'tip.setPadding(0, dp(2), dp(6), dp(20));' 'room under the note on the classic stats page'
[ $fail = 0 ] && echo "ux-1224: ok"; exit $fail
