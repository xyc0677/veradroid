#!/bin/sh
# #792：首页标题留空、又不显示日期时，不再留一整行只放菜单按钮
set -u
cd "$(dirname "$0")/.." || exit 1
f=android/packages/VeraHome/src/com/veradroid/home/BlocksHome.java
bad=0
ck() { if grep -qF -- "$2" "$3"; then echo "ok $1"; else echo "FAIL $1"; bad=1; fi; }
ck "标题和日期都没有时换成一条窄边距" 'if (headTitle.length() == 0 && !showHomeDate()) pg.addView(new View(a)' $f
ck "其余情况照旧放页头" 'else pg.addView(head);' $f
ck "页头里写不写日期用同一个判断" 'boolean showDate = showHomeDate();' $f
# 去掉按钮的前提：菜单里的入口在“我的”页也有
for s in 手机管理 软件商店 使用统计 全部设置 关机; do
    n=$(cat android/packages/VeraHome/src/com/veradroid/home/Blocks*.java | grep -c "$s")
    [ "$n" -gt 0 ] && echo "ok 别处也有入口：$s" || { echo "FAIL 别处没有入口：$s"; bad=1; }
done
[ $bad = 0 ] && echo "home-empty-head-test: PASS" || { echo "home-empty-head-test: FAIL"; exit 1; }
