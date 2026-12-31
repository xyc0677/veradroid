#!/bin/sh
# #733：下拉面板快捷按钮最多 12 个，超过 6 个分两排；两种面板、设置页的上限和文字一致
cd "$(dirname "$0")/.." || exit 1
S=android/packages/VeraHome/src/com/veradroid/home; I=android/packages/VeraHome/assets/i18n; n=0
ck() { if eval "$2"; then echo "ok   $1"; else echo "FAIL $1"; n=$((n+1)); fi; }
ck "上限 12、一排 6" "grep -q 'QUICK_MAX = 12, QUICK_ROW = 6' $S/Panel.java"
ck "两种面板同一个上限" "grep -q 'MAX_TILES = Panel.QUICK_MAX' $S/BlocksPanel.java && grep -q 'n >= QUICK_MAX' $S/Panel.java"
ck "两种面板用同一个分排函数" "grep -q 'quickRows(ctx, r, quick.values()' $S/Panel.java && grep -q 'Panel.quickRows(ctx, row, tiles.values()' $S/BlocksPanel.java"
ck "选择框用同一个上限" "grep -q 'chosen.size() < Panel.QUICK_MAX' $S/HomeActivity.java"
ck "没有留下旧的上限文字" "! grep -nE '最多 5 个：\"|最多 6 个：先点掉|放 3 到 6 个' $S/BlocksSettings.java $S/HomeActivity.java"
# 分排规则：n → 每排几个（和 quickPerRow 同式），每排不超过 6，最多两排
ck "两排时面板加高" "grep -q 'quick.size() > QUICK_ROW) ratio = 0.67f' $S/Panel.java"
ck "3–12 个都不超过两排、每排不超过 6" "awk 'BEGIN{for(n=3;n<=12;n++){p=n<=6?n:int((n+1)/2); r=int((n+p-1)/p); if(p>6||r>2)exit 1}}'"
for l in en ja; do for k in '最多 12 个：先点掉一个' '点一下加入（数字是顺序），再点一下拿掉。放 3 到 12 个，超过 6 个分成两排。' '最多 12 个：'; do
    ck "$l 有译文：$k" "grep -qF \"$k	\" $I/$l.txt"; done; done
[ $n = 0 ] && echo "ALL OK" || { echo "$n failed"; exit 1; }
