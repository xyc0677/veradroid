#!/bin/sh
# #732：自带阅读器回桌面后书还开着，再点“继续阅读”不重新加载；切换应用里看得到、关得掉
cd "$(dirname "$0")/.." || exit 1
H=android/packages/VeraHome; S=$H/src/com/veradroid/home; fail=0
F() { echo "FAIL: $*"; fail=1; }
need() { grep -qF -- "$2" "$1" || F "$3"; }
m=$(sed -n '/android:name="\.ReaderActivity"/,/\/>/p' $H/AndroidManifest.xml)
echo "$m" | grep -q 'launchMode="singleTask"' || F "manifest: reader must be singleTask (one live book, reused)"
echo "$m" | grep -q 'taskAffinity="com.veradroid.home.reader"' || F "manifest: reader needs its own task (Home clears the desktop task)"
echo "$m" | grep -q 'excludeFromRecents' && F "manifest: reader hidden from the app switcher"
R=$S/ReaderActivity.java
need $R 'if (!p.equals(path)) { reopen("another book"); return; }' "another book reopens, the same book does not"
# #762：开着 KOReader 进度同步也不重新加载，原地再问一次服务器；问到之前不推（不然旧位置会盖掉对方的）
n=$(sed -n '/@Override protected void onNewIntent(Intent i)/,/^    }/p' $R)
echo "$n" | grep -q 'KoSync.enabled' && F "onNewIntent: KOReader sync must not force a reload of the same book"
echo "$n" | grep -q 'koAgain = true;' || F "onNewIntent: same book must ask the sync server again"
need $R 'if (koAgain) { koAgain = false; koRecheck(); }' "onResume runs the sync check in place"
k=$(sed -n '/private void koRecheck() {/,/^    }/p' $R)
for x in 'koStop();' 'koStarted = false; koReady = false;' 'koStart(moved);'; do echo "$k" | grep -qF "$x" || F "koRecheck: $x"; done
need $R '&& !sigSkip(e.getKey())' "measured text height / hints must not count as a settings change"
need $R 'if (!openFailed && !was.equals(bookSig())) { reopen("settings, progress or file changed while away"); return; }' "settings / progress / notes changed while away: reopen"
need $R 'if (!savePending || stale) return;' "a stale instance must not write its old position"
need $R 'case 4: startActivity(HomeActivity.homeIntent(ReaderActivity.this));' "sheet: go home keeps the book open"
# 先写完进度，再记离开时的样子（反过来的话每次回来都会以为变了、重新打开）
p=$(sed -n '/@Override protected void onPause()/,/^    }/p' $R)
a=$(echo "$p" | grep -n 'flushSave();' | cut -d: -f1); b=$(echo "$p" | grep -n 'leftSig = bookSig();' | cut -d: -f1)
[ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ] || F "onPause: signature must be taken after the save"
W=$S/SwitcherActivity.java
need $W 'cn.getClassName().equals(ReaderActivity.class.getName()) && reader(am, t)) n++;' "switcher lists the reader"
echo "$m" | grep -q 'autoRemoveFromRecents="true"' || F "manifest: a closed book must not stay in the switcher"
need $W 'if (own && overReader()) underGone = true;' "closing the book under the switcher must lead to the desktop"
need $W 'if (underGone) { underGone = false; startActivity(HomeActivity.homeIntent(this)); }' "dismissing the switcher after that goes home"
need $W 'if (!own) Cleaner.closeSync(SwitcherActivity.this, pkg);' "closing the reader must not kill the desktop process"
need $W "ReaderActivity.titleOf(this, p)" "switcher shows the book title, not the file name"
need $S/ReaderActivity.java 'if (chromeVisible && !isFinishing()) toggleChrome();' "leaving the reader closes its menu"
for l in en ja; do for k in '本地阅读器' '这本书已经移走或删除了'; do grep -q "^$k	" $H/assets/i18n/$l.txt || F "$l: $k"; done; done
[ $fail = 0 ] && echo "reader-keep-open: ok"; exit $fail
