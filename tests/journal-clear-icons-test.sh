#!/bin/bash
# #587 清空阅读档案；#592 重启 / 旋转不再和“清残影”共用一个图标；书库封面开关能被“封面 / 图标”搜到
cd "$(dirname "$0")/.." || exit 1
S=android/packages/VeraHome/src/com/veradroid/home; A=android/packages/VeraHome/assets/i18n; fail=0
need() { grep -qF "$2" $S/$1 || { echo "FAIL $1: $3"; fail=1; }; }
need Journal.java 'static int clearAll(Context c) {' 'Journal.clearAll'
need Journal.java 'k.startsWith("tk.") || k.startsWith("ko.") || k.equals("books") || k.equals("total.ms")' 'record keys'
# 当天的毫秒累计 x.<日期> 和最长连续天数 best.streak 也要清（走查 12-24：清完再读 1 分钟，当天 39 分钟整个回来；最长连续不归零）。
# x.last 只是清理记号，留着
need Journal.java '|| (k.startsWith("x.") && !k.equals("x.last")) || k.equals("best.streak")' 'day millisecond counters and the best streak are cleared too'
need Journal.java '|| k.startsWith("pg.") || k.startsWith("dl.") || k.startsWith("dp.");' 'the day page counts and day book lists are cleared too'
grep -q 'long dayMs = sp.getLong("x." + d, 0) + ms;' $S/Journal.java || { echo "FAIL: addTime no longer uses x.<day>; re-check which keys clearAll must remove"; fail=1; }
# 设置和别的设备同步来的数据不能当成记录清掉
! grep -A10 'static boolean isRecordKey' $S/Journal.java | grep -qE '"goal\.|"o\.|"rs\.' || { echo "FAIL: goals / other devices / migration marks must be kept"; fail=1; }
# “回到 Kindle 前确认”这个开关在“电源与休眠”里，确认框里的指路要写对（走查 12-24：写成了“应用与桌面”）
need HomeActivity.java '可以在“设置”的“电源与休眠”里关掉这个确认。' 'the confirm dialog points to the right settings page'
for l in en ja; do grep -q '^VeraDroid 会按“回到 Kindle 的方式”挂起或关闭。可以在“设置”的“电源与休眠”里关掉这个确认。	' $A/$l.txt || { echo "FAIL $l.txt: translation key for the confirm dialog not updated"; fail=1; }; done
need ReadStore.java 'static synchronized void clearAll() {' 'ReadStore.clearAll'
need StatsActivity.java 'Blocks.navRow(this, "清空阅读档案", ' 'block style entry'
need StatsActivity.java 'Ui.button(this, "清空阅读档案", 15, false' 'classic entry'
need StatsActivity.java '.negative("清空档案", new Runnable() {' 'destructive button is the hollow one on the left'
need StatsActivity.java 'if (Stats.syncEnabled(this)) msg +=' 'tells what happens with multi-device sync on'
need StatsActivity.java '不动：书本身、阅读位置和书签、划线笔记、阅读目标' 'says what is kept'
for f in Panel.java BlocksPanel.java; do
  need $f 'if ("restart".equals(id)) return Icons.Kind.RESTART;' 'restart has its own icon'
  need $f 'if ("rotate".equals(id)) return Icons.Kind.ROTATE;' 'rotate has its own icon'
  need $f 'if ("clear".equals(id)) return Icons.Kind.REFRESH;' 'clear ghosting keeps the refresh icon'
done
need Icons.java 'case RESTART: {' 'RESTART drawn'
need Icons.java 'case ROTATE: {' 'ROTATE drawn'
need HomeActivity.java '{ "书库显示正在读的书", "封面", "入口图标", "启动图标", "原图标"' 'search aliases for the live cover switch'
need HomeActivity.java 'hostChoice(list, host, "Kindle 书库显示正在读的书", ' 'live cover switch is on the power page'
for l in en ja; do for k in "清空阅读档案" "清空阅读档案？" "清空档案" "阅读档案已清空" "阅读日历、连续天数、成就、读书票、按书记录"; do grep -qF "$k	" $A/$l.txt || { echo "FAIL $l: $k"; fail=1; }; done; done
[ $fail = 0 ] && echo "journal-clear-icons: ok"; exit $fail
