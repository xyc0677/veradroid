#!/bin/bash
# 翻页容器：内容高度变了以后，停的位置对齐到最近的页顶（往下翻 / 往回翻的页顶一致）
cd "$(dirname "$0")/.." || exit 1
F=android/packages/VeraHome/src/com/veradroid/home/PageScrollView.java; fail=0
need() { grep -qE "$1" $F || { echo "FAIL PageScrollView: $2"; fail=1; }; }
need 'if \(realH != lastRealH\) \{' 'only when the content height changed'
need 'if \(!first && pageY > 0\) \{' 'not on the first layout, not on page 1'
need 'for \(int st : stops0\(\)\) if \(best < 0 \|\| Math\.abs\(st - pageY\)' 'nearest real page top'
need 'if \(Math\.abs\(best - pageY\) > 2\) pageY = best;' 'realign'
need 'int need = pageY - realMax - tailPad;' 'pad the tail when the page top is out of reach (content got shorter)'
# 12-23 晚上机：对齐要在“夹到能滚到的范围”之前，否则内容变短时整页跳回第 1 页
awk '/if \(realH != lastRealH\) \{/{a=NR} /if \(pageY > max\) pageY = max;/{b=NR} END{exit !(a>0 && b>a)}' $F || { echo "FAIL: realign must come before the clamp"; fail=1; }
# 对齐必须在按 pageY 滚动之前
awk '/if \(realH != lastRealH\) \{/{a=NR} /if \(pageY >= 0 && getScrollY\(\) != pageY\) \{/{b=NR} END{exit !(a>0 && b>a)}' $F || { echo "FAIL: realign must come before the scroll"; fail=1; }
[ $fail = 0 ] && echo "page-realign: ok"; exit $fail
