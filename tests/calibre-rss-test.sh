#!/bin/sh
# 批 A2 Calibre 无线连接 + RSS 转 EPUB（docs/reader-roadmap.md）：
#  1. JVM：CalibreLinkTest（假 calibre 端：UDP 发现回复、握手含密码挑战、发书、ERROR 拒绝不安全路径、书单带已读、取回文件、删书同意 / 不同意、错密码）；
#     RssEpubTest（本机假 RSS 服务器：RSS 2.0 / RDF / Atom、GBK、CDATA、相对链接、图片、追踪像素、全文提取、超时 / 404、留 N 期、OPML；
#     EpubWriter 产物用现有 Epub.load / BookMeta 读回）。只用 127.0.0.1，不连公网。
#  2. 静态：纯 Java 类不 import android；入口、清单、定时任务条件；ReaderActivity 不动。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
need() { grep -qE "$2" "$1" || F "$(basename "$1"): $3"; }

JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
PLAIN="MiniJson CalibreLink EpubWriter Rss"
if "$JAVAC" -version >/dev/null 2>&1; then
    T=$(mktemp -d)
    "$JAVAC" -encoding UTF-8 -nowarn -d $T $S/MiniJson.java $S/CalibreLink.java $S/EpubWriter.java $S/Rss.java $S/MiniHttp.java \
        $S/Epub.java $S/Mobi.java $S/BookMeta.java $S/BookRename.java \
        $H/tests-jvm/com/veradroid/home/CalibreLinkTest.java $H/tests-jvm/com/veradroid/home/RssEpubTest.java 2>&1 | grep -v '^Note'
    timeout 120 "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.CalibreLinkTest $T | grep -v '^ok ' || fail=1
    timeout 180 "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.RssEpubTest $T | grep -v '^ok ' || fail=1
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.CalibreLinkTest $T >/dev/null 2>&1 || F "CalibreLinkTest"
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.RssEpubTest $T >/dev/null 2>&1 || F "RssEpubTest"
    rm -rf $T
else
    echo "calibre-rss: no JDK, JVM part skipped"
fi

for c in $PLAIN; do grep -q '^import android\.' $S/$c.java && F "$c.java must stay plain Java (tests-jvm)"; done
# 协议要点（driver.py）
need $S/CalibreLink.java '54982, 48123, 39001, 44044, 59678' 'calibre broadcast ports'
need $S/CalibreLink.java 'sha1Hex\(opt\.password \+ challenge\)' 'password hash = sha1(password + challenge)'
need $S/CalibreLink.java 'op == SEND_BOOKLISTS \|\| op == SEND_BOOK_METADATA' 'no replies to fire-and-forget commands'
need $S/CalibreLink.java 'safeLpath\(clean, true\)' 'lpath checked before writing'
need $S/CalibreLink.java 'env\.confirmDelete\(bs\)' 'ask before deleting'
# 密码不记日志、不进 SharedPreferences 明文
grep -nE "Log\.[dewi]\(" $S/CalibreLink*.java $S/Rss*.java && F "no logging in calibre / rss"
need $S/CalibreLinkActivity.java 'RemoteAccounts' 'calibre password stored encrypted (RemoteAccounts crypto)'
# 目录不能用 RemoteAccounts.priv（600，没 x 位就建不了文件；模拟器上密码存不进去）
grep -n 'RemoteAccounts\.priv(' $S/CalibreLink*.java $S/Rss*.java && F "directories must use privDir (700), not RemoteAccounts.priv"
# RSS：网络安全、定时默认关、条件
need $S/Rss.java '!allowLocal && local\(src\)' 'images never fetched from loopback'
need $S/Rss.java 'int keep = 7, schedule = 0;' 'schedule off by default'
need $S/RssJob.java 'setRequiredNetworkType\(JobInfo\.NETWORK_TYPE_ANY\)' 'scheduled fetch needs network'
need $S/RssJob.java 'return mode == 1 \|\| charging\(c\);' 'charging mode checks the Kindle charger'
need $S/RssJob.java 'GAP_MS = 20 \* 3600' 'at most about once a day'
# 入口、清单
need $S/ImportActivity.java 'CalibreLinkActivity\.class' 'import page: calibre wireless row'
need $S/ImportActivity.java 'RssActivity\.class' 'import page: RSS row'
for a in CalibreLinkActivity RssActivity; do need $H/AndroidManifest.xml "android:name=\"\\.$a\"" "manifest: $a"; done
need $H/AndroidManifest.xml 'android:name="\.RssJob"' 'manifest: RssJob'
need $H/AndroidManifest.xml 'android.permission.BIND_JOB_SERVICE' 'job service permission'

[ $fail = 0 ] && echo "calibre-rss: ok"
exit $fail
need $S/RssJob.java 'if (fresh) UI.post' 'library rescan only when a new issue was made (no needless e-ink redraw)'
