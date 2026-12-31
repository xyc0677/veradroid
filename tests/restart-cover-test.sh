#!/bin/bash
# 重启 Android / 横竖屏互换：先盖整屏提示页再发命令，所有“重启”入口都走它（走查 12-23 问题 11）
cd "$(dirname "$0")/.." || exit 1
J=android/packages/VeraHome/src/com/veradroid/home; A=android/packages/VeraHome/assets/i18n; P=0; F=0
ok() { if eval "$2"; then P=$((P+1)); else F=$((F+1)); echo "FAIL $1"; fi; }
ok "没有绕过提示页的 restart" '! grep -rn "HostLink.cmd(\"restart\")" $J'
ok "横竖互换走提示页" 'grep -q "deg % 180 != cur % 180) RestartCover.run(c, \"正在切换横竖屏…\"" $J/BlocksSettings.java'
ok "同向翻转直接发" 'grep -q "else HostLink.cmd(\"rotate \" + deg)" $J/BlocksSettings.java'
ok "盖不上时照旧重启" 'grep -q "if (!add(wm, v)) { HostLink.cmd(cmd); return; }" $J/RestartCover.java'
ok "有自己撤掉的上限" 'grep -q "}, GIVE_UP_MS);" $J/RestartCover.java'
ok "不再写约 20 秒 / 15 秒重启" '! grep -rnE "重启[^\"]*约 (15|20) 秒" $J --include=*.java | grep -v "^\S*:[0-9]*: *\*"'
for k in "正在重启 Android…" "正在切换横竖屏…" "大约 1 分钟，较慢的机器要久一些。不用操作，请稍候" "重启没有开始，请再试一次" "切换横竖屏需要重启安卓（约 1 分钟），确定切换吗？"; do
  for l in en ja; do ok "$l: $k" 'grep -qF "$k	" $A/$l.txt'; done; done
echo "PASS=$P FAIL=$F"; [ $F = 0 ]
