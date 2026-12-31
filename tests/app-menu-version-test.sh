#!/bin/sh
# #665：桌面长按应用的菜单标题带上现在装着的版本号（先后装过不同版本时看得出是哪一版）。经典桌面和方块桌面都用
# HomeActivity.menuTitle()；取不到版本号、空的、过长的（> 24 个字符）只显示名字。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL: $*"; fail=1; }
H=android/packages/VeraHome/src/com/veradroid/home/HomeActivity.java
B=android/packages/VeraHome/src/com/veradroid/home/BlocksHome.java
grep -q '^    String menuTitle(ResolveInfo ri) {' $H || F "HomeActivity.menuTitle missing"
T=$(mktemp) || exit 2
trap 'rm -f "$T"' EXIT
sed -n '/^    String menuTitle(ResolveInfo ri) {/,/^    }/p' $H > "$T"
grep -q 'getPackageInfo(ri.activityInfo.packageName, 0).versionName' "$T" || F "menuTitle does not read the installed versionName"
grep -q 'v.length() > 0 && v.length() <= 24' "$T" || F "menuTitle must skip empty / overlong version names"
grep -q 'catch (Throwable ignored) { }' "$T" || F "menuTitle must fall back to the plain name when the package is gone"
grep -q 'return name;' "$T" || F "menuTitle must fall back to the plain name"
sed -n '/^    void appMenu(final ResolveInfo ri) {/,/^    }/p' $H | grep -q 'new VeraDialog.Builder(this).title(menuTitle(ri))' || F "classic home long-press menu does not use menuTitle"
sed -n '/^    private void appMenu(final ResolveInfo ri) {/,/^    }/p' $B | grep -q 'new VeraDialog.Builder(a).title(a.menuTitle(ri))' || F "blocks home long-press menu does not use menuTitle"
[ $fail = 0 ] && echo "app-menu-version: ok" || { echo "app-menu-version: FAIL"; exit 1; }
