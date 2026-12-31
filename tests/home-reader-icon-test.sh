#!/bin/sh
# #738 应用列表里的“Vera 阅读”；#739 下拉面板的“手机管理”页和面板高度
cd "$(dirname "$0")/.." || exit 1
S=android/packages/VeraHome/src/com/veradroid/home; I=android/packages/VeraHome/assets/i18n; n=0
ck() { if eval "$2"; then echo "ok   $1"; else echo "FAIL $1"; n=$((n+1)); fi; }
ck "开机没解锁时不加图标（不然会误判应用已读完）" "grep -q 'kidsAllow == null && userUnlocked() && prefs.getBoolean(READER_ICON_KEY, true)' $S/HomeActivity.java"
ck "判断应用读完没有时不算它（否则清掉存好的快捷应用）" "grep -q 'boolean loaded = !a.otherApps().isEmpty()' $S/BlocksSettings.java"
ck "空状态、按应用调显示效果也不算它" "grep -q 'noApps = a.otherApps().isEmpty()' $S/BlocksHome.java && grep -q 'List<ResolveInfo> apps = a.otherApps();' $S/BlocksSettings.java"
ck "长按菜单没有停止 / 清数据 / 卸载桌面自己" "awk '/不在应用列表里显示/{a=NR} /items.add\\(\"强制停止\"\\)/{b=NR} /return;/{if(a&&!b)r=1} END{exit !(a&&b&&a<b&&r)}' $S/HomeActivity.java"
ck "关掉书库时图标一起消失" "grep -q 'READER_ICON_KEY.equals(key) || \"library\".equals(key)) reload()' $S/HomeActivity.java"
ck "面板有“手机管理”页" "grep -q 'case P_XFER: buildXfer' $S/Panel.java && grep -q 'show(P_XFER)' $S/Panel.java"
ck "页数和标题数一致" "[ \$(grep -c 'new LinearLayout\\[5\\]\\|new View\\[5\\]\\|new ScrollView\\[5\\]\\|new boolean\\[5\\]' $S/Panel.java) = 4 ]"
ck "面板高度按第一屏内容，最多铺满" "grep -q 'Math.min(contentHeight(dm.widthPixels), dm.heightPixels)' $S/Panel.java"
for l in en ja; do for k in 'Vera 阅读' '应用列表里显示“Vera 阅读”' '不在应用列表里显示' '手机扫码传书、装应用' '完整页面' '休眠、切换应用、关闭安卓' '（先连上 Wi-Fi）'; do
    ck "$l 有译文：$k" "grep -qF \"$k	\" $I/$l.txt"; done; done
[ $n = 0 ] && echo "ALL OK" || { echo "$n failed"; exit 1; }
