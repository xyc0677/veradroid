#!/bin/sh
# Static check (#569 / walk-through 12-23).
# #569: the blocks panel shows a page strip ("1 / 2 · More below", tap = next page) when it spans pages, and moves the
#       small blocks (optimize / this app / reboot) up into the blank at the bottom of page 1.
# Walk-through: a disabled arrow in the dialog pager hides its frame too (no empty oval); the reader's selection bar
#       uses the rounded frame; switching language shows a "Switching language…" page from a separate process
#       instead of killing the home process with nothing on screen.
set -u
R=$(cd "$(dirname "$0")/.." && pwd)
H=$R/android/packages/VeraHome
J=$H/src/com/veradroid/home
fail=0
F() { echo "FAIL: $*"; fail=1; }
B=$J/BlocksPanel.java
grep -q 'root.addView(pageStrip' "$B" || F "panel has no page strip"
grep -q 'scroll.setOnPage(syncStrip)' "$B" || F "page strip not synced on page turns"
grep -q 'private boolean fillFirstPage()' "$B" || F "no first-page fill"
grep -q 'View\[\] small = { optBox, appBar, rebootBar }' "$B" || F "fill does not move the small blocks"
grep -q 'bodyOrder.add(body.getChildAt(i))' "$B" || F "original block order not kept"
grep -q 'int pageTop(int i)' "$J/PageScrollView.java" || F "PageScrollView.pageTop missing"
sed -n '/static View pageButton(/,/^    }/p' "$J/VeraDialog.java" | grep -q 'setBackground(want)' || F "disabled pager arrow keeps its frame"
sed -n '/private TextView hlBtn(/,/^    }/p' "$J/ReaderActivity.java" | grep -q 'Ui.frame(this, primary)' || F "selection bar buttons not rounded"
grep -q 'bg.setCornerRadius(Blocks.radius(this))' "$J/ReaderActivity.java" || F "selection bar frame not rounded"
grep -q 'LangSwitchActivity.start(a)' "$J/BlocksHome.java" || F "language switch does not use LangSwitchActivity"
sed -n '/final String code = L.CODES\[i\]/,/selected(langSel)/p' "$J/BlocksHome.java" | grep -q 'killProcess' && F "language switch still kills the process itself"
grep -q 'android:name=".LangSwitchActivity"' "$H/AndroidManifest.xml" || F "LangSwitchActivity not in manifest"
grep -A3 'android:name=".LangSwitchActivity"' "$H/AndroidManifest.xml" | grep -q 'android:process=":lang"' || F "LangSwitchActivity not in its own process"
grep -q 'endsWith(":lang")' "$J/VeraApp.java" || F "VeraApp initialises everything in the :lang process"
for f in en ja; do
  for k in '下面还有' '回到第一页' '桌面正在重新启动，请稍候'; do
    grep -q "^$k	" "$H/assets/i18n/$f.txt" || F "$f.txt missing $k"
  done
done
# 12-23 下午：主进程先盖一层白底提示，再启动提示页；提示页画出第一帧以后才结束主进程（不再固定 900 毫秒）
grep -q 'if (!RestartCover.showLang(a, L.langOf(a, code), go)) {' "$H/src/com/veradroid/home/BlocksHome.java" || F "main process covers the screen before starting the :lang page"
grep -q 'static boolean showLang(Context c, String l, Runnable then)' "$H/src/com/veradroid/home/RestartCover.java" || F "RestartCover.show"
grep -q 'h.removeCallbacks(killOld); h.postDelayed(killOld, 700);' "$H/src/com/veradroid/home/LangSwitchActivity.java" || F "kill the old process only after the first frame"
! grep -q 'h.postDelayed(killOld, 900)' "$H/src/com/veradroid/home/LangSwitchActivity.java" || F "fixed 900 ms kill is gone"
# 黑屏的真正来源：改系统语言时桌面被系统整页重建（冻结画面的截图是黑的）。桌面声明自己处理 locale 就不重建
grep -A8 'android:name=".HomeActivity"' "$H/AndroidManifest.xml" | grep -q 'configChanges="[^"]*|locale|layoutDirection"' || F "HomeActivity handles locale changes itself (no relaunch, no black freeze frame)"
# 12-23 晚（2.0.194 走查）：提示页之后、桌面出来之前 3 秒以上纯白（系统给桌面放的启动窗）。打开桌面前在最上层再盖一层同样的字，桌面画好后才撤
awk '/private final Runnable openHome/,/^    };/' "$H/src/com/veradroid/home/LangSwitchActivity.java" | grep -B3 'startActivity(i)' | grep -q . || F "openHome block"
awk '/private final Runnable openHome/,/startActivity\(i\)/' "$H/src/com/veradroid/home/LangSwitchActivity.java" | grep -q 'RestartCover.showLang(LangSwitchActivity.this, ' || F "cover goes up before the home activity is started"
grep -q 'if (homeSent) h.postDelayed(new Runnable() { @Override public void run() { finish(); } }, COVER_HOLD_MS);' "$H/src/com/veradroid/home/LangSwitchActivity.java" || F "cover stays a moment after home has drawn"
[ $fail = 0 ] && echo "panel-pages-lang: OK"
exit $fail
