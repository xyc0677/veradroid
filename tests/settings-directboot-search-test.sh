#!/bin/bash
# #583：设置搜索能搜到“开机直启”和“锁屏时关 Wi-Fi”；经典样式的电源页里有这两行（搜索索引按经典页建）
cd "$(dirname "$0")/.." || exit 1
S=android/packages/VeraHome/src/com/veradroid/home; A=android/packages/VeraHome/assets/i18n; fail=0
need() { grep -qE "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
need $S/HomeActivity.java 'LinearLayout dbRow = row\(list, "开机直启 VeraDroid", ' 'power page has the row as a real switch (and so does the search index)'
need $S/HomeActivity.java 'new Blocks\.Switch\(this, dbOn, dbL\)' 'a switch widget shows the state'
need $S/HomeActivity.java 'dbList\.getChildAt\(k\)\.setVisibility\(dbNow\[0\] \? View\.VISIBLE : View\.GONE\)' 'the kindle-once row follows the switch'
need $S/HomeActivity.java 'row\(list, "开机直启 VeraDroid", "暂不可用："' 'row is shown with the reason when unsupported'
need $S/HomeActivity.java 'HostLink.cmd\("directboot on"\);' 'turning it on from this page'
need $S/HomeActivity.java 'hostChoice\(list, host, "锁屏时关 Wi-Fi", ' 'classic power page: Wi-Fi off when locked'
need $S/HomeActivity.java '\{ "开机直启", "直启", "开机启动", "开机自启"' 'search aliases'
# 方块样式里同名的那一行必须一直在（搜索结果按名字定位到它）
[ "$(grep -c 'Blocks.row(a, "开机直启 VeraDroid", ' $S/BlocksSettings.java)" = 2 ] || { echo "FAIL BlocksSettings: the row must exist both when supported and when not"; fail=1; }
# 这两行要在“回到 Kindle 与电源”这一节里、“重启系统”之前
awk '/section\(list, "回到 Kindle 与电源"\)/{p=1} p&&/row\(list, "开机直启 VeraDroid"/{a=NR} p&&/action\(list, "重启系统"/{b=NR; exit} END{exit !(a>0 && b>a)}' $S/HomeActivity.java || { echo "FAIL: row is not inside the power section"; fail=1; }
for l in en ja; do for k in "重启 Kindle 后跳过亚马逊书库直接进入 VeraDroid（三层防变砖保护）。" "更省电；关掉这项后醒来马上就有网，但待机耗电会多。"; do grep -qF "$k	" $A/$l.txt || { echo "FAIL $l: $k"; fail=1; }; done; done
# 12-23 晚上机：方块样式的行在分组框里，“设一次”那行的显示 / 隐藏要按分组框数，不能按 list 数
grep -qF 'final LinearLayout dbList = bs && bGroup != null ? bGroup : list;' $S/HomeActivity.java || { echo "FAIL: once-row range must be counted in the block group"; fail=1; }
! grep -qF 'final int onceFrom = list.getChildCount();' $S/HomeActivity.java || { echo "FAIL: once-row range still counted in list"; fail=1; }
[ $fail = 0 ] && echo "settings-directboot-search: ok"; exit $fail
