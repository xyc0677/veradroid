#!/bin/bash
# 翻页容器：排版收尾后页码变了要再通知一次页码标签（经典“电源与休眠”第 2 页开关开机直启后页码停在“1 / 2”，2.0.196 走查）
cd "$(dirname "$0")/.." || exit 1
F=android/packages/VeraHome/src/com/veradroid/home/PageScrollView.java; fail=0
need() { grep -qF "$1" $F || { echo "FAIL PageScrollView: $2"; fail=1; }; }
need 'try { layoutPage(); } finally { pageCheck(); }' 'page check runs after every layout, whichever way it returns'
need 'int key = currentPage() * 1000 + pages();' 'compares current page and page count'
need 'if (!first) post(new Runnable() { @Override public void run() { firePage(); } });' 'notifies on the next loop turn, not during layout'
# 通知必须在恢复滚动位置之后：pageCheck 在 layoutPage 之后调
awk '/try \{ layoutPage\(\); \} finally \{ pageCheck\(\); \}/{a=NR} /private void layoutPage\(\) \{/{b=NR} /super\.scrollTo\(0, y\);/{c=NR} END{exit !(a>0 && b>a && c>b)}' $F || { echo "FAIL: scroll restore must live inside layoutPage"; fail=1; }
[ $fail = 0 ] && echo "page-label-refresh: ok"; exit $fail
