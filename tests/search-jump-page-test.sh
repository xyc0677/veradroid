#!/bin/bash
# 设置搜索点结果以后：翻到那一行所在的页并通知页码，不直接滚到两页中间（2.0.202–203 走查）；经典统计页整页翻
cd "$(dirname "$0")/.." || exit 1
S=android/packages/VeraHome/src/com/veradroid/home; fail=0
need() { grep -qF "$2" $S/$1 || { echo "FAIL $1: $3"; fail=1; }; }
need PageScrollView.java 'int pageOfY(int y) {' 'page of a content y'
need PageScrollView.java 'goPage(pageOfY(Math.max(0, y)));' 'showY turns pages the normal way'
awk '/void showY\(int y\) \{/,/^    }/' $S/PageScrollView.java | grep -q 'firePage();' || { echo "FAIL: showY must update the page label"; fail=1; }
need HomeActivity.java 'if (sv instanceof PageScrollView) ((PageScrollView) sv).showY(y);' 'locateRow pages instead of scrolling'
# 分页容器里不能再直接 scrollTo
awk '/private void locateRow\(/,/^    }/' $S/HomeActivity.java | grep -q 'else sv.scrollTo(0, Math.max(0, y - dp(24)));' || { echo "FAIL: plain scroll only for non-paged containers"; fail=1; }
need StatsActivity.java 'final ScrollView scroll = classic ? new PageScrollView(this) : new ScrollView(this);' 'classic stats page turns whole pages'
need StatsActivity.java 'if (ps.page(1)) ps.firePage();' 'classic stats: next page button'
[ $fail = 0 ] && echo "search-jump-page: ok"; exit $fail
