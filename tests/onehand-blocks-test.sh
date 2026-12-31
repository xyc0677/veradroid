#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# #412 “没有找到单手模式”：设置 › 桌面与外观 › 单手模式 只有经典风格主页认，默认的方块首页（BlocksHome）完全不读这个开关。
# 现在方块首页最上面也插 OneHand.topSpacer（大的“下拉面板”按钮），问候语和卡片挪到下半屏；开关进了首页的两个签名
# （sig(HOME) 决定要不要重搭，homeLayoutSig 决定能不能只换卡片——不进后者的话只会换卡片、上面那块永远不出来）。
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
S=android/packages/VeraHome/src/com/veradroid/home
B=$S/BlocksHome.java H=$S/HomeActivity.java
sed -n '/private View buildHome() {/,/^    }/p' $B > /tmp/oh.$$; trap 'rm -f /tmp/oh.$$' EXIT
grep -q 'View oneHand = OneHand.topSpacer(a);' /tmp/oh.$$ || fail "BlocksHome.buildHome does not add OneHand.topSpacer"
grep -q 'if (oneHand != null) pg.addView(oneHand);' /tmp/oh.$$ || fail "BlocksHome.buildHome: spacer not added on top of the page"
# 加在问候语（head）前面
[ "$(grep -n 'pg.addView(oneHand)' /tmp/oh.$$ | cut -d: -f1)" -lt "$(grep -n 'pg.addView(head)' /tmp/oh.$$ | cut -d: -f1)" ] || fail "spacer must come before the greeting head"
sed -n '/private String sig(int key) {/,/case FILES/p' $B | grep -q '"|oh" + OneHand.on(a)' || fail "sig(HOME) does not include the one-hand switch"
sed -n '/private String homeLayoutSig() {/,/^    }/p' $B | grep -q '"|oh" + OneHand.on(a)' || fail "homeLayoutSig does not include the one-hand switch (patchHome would keep the old page)"
grep -q 'localSwitch(list, "单手模式", Blocks.on(this) ? "首页的标题和卡片挪到下半屏' $H || fail "settings text does not describe the blocks style"
for l in en ja; do
    grep -q '^首页的标题和卡片挪到下半屏' android/packages/VeraHome/assets/i18n/$l.txt || fail "$l: blocks one-hand description not translated"
done
echo "onehand-blocks-test: ok"
