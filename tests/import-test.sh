#!/bin/sh
# 批 A 导书与云盘（docs/reader-roadmap.md）：
#  1. JVM：WebDavTest（四家 multistatus 样本、Basic / Digest、中文文件名、chunked、Range、20 MB 断线续传、下载队列重启续传、链接下载）、
#     FtpTest（新式 / 老式假 FTP 服务器、MLSD / LIST 两种格式、GBK、PASV 0.0.0.0、REST、530、账号加密存 600 / 700、删除）。
#     全部用本机 127.0.0.1 上的假服务器，不连任何公网服务。
#  2. 静态：纯 Java 类不 import android；账号不进 SharedPreferences / /data/media；入口接上（书库、文件页、清单、VeraApp）；
#     ReaderActivity / Lib.isBook 不动（别的批次在改）。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
need() { grep -qE "$2" "$1" || F "$(basename "$1"): $3"; }

JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
PLAIN="MiniHttp RemoteFs WebDav Ftp DlQueue RemoteAccounts ImportSources"
if "$JAVAC" -version >/dev/null 2>&1; then
    T=$(mktemp -d)
    src=""; for c in $PLAIN; do src="$src $S/$c.java"; done
    "$JAVAC" -encoding UTF-8 -nowarn -d $T $src $H/tests-jvm/com/veradroid/home/WebDavTest.java $H/tests-jvm/com/veradroid/home/FtpTest.java 2>&1 | grep -v '^Note'
    timeout 240 "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.WebDavTest | grep -v '^ok ' || fail=1
    timeout 240 "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.FtpTest | grep -v '^ok ' || fail=1
    rm -rf $T
else
    echo "import: no JDK, JVM part skipped"
fi

for c in $PLAIN; do grep -q '^import android\.' $S/$c.java && F "$c.java must stay plain Java (tests-jvm)"; done
# 账号：私有目录、不进 prefs（设置云备份）、密码加密
need $S/Import.java 'createDeviceProtectedStorageContext' 'accounts in the private user_de dir'
need $S/Import.java 'new File\(d\.getFilesDir\(\), "remote"\)' 'remote dir'
grep -nE 'getSharedPreferences|Store\.prefs' $S/RemoteAccounts.java $S/Import.java | grep -v autoArchive && F "accounts must not go into SharedPreferences"
need $S/RemoteAccounts.java 'AES/GCM/NoPadding' 'passwords encrypted'
grep -n '"/data/media\|/sdcard' $S/RemoteAccounts.java && F "accounts must not be on shared storage"
grep -nE "Log\.[dewi]\(" $S/MiniHttp.java $S/WebDav.java $S/Ftp.java $S/RemoteAccounts.java $S/Import*.java $S/DlQueue*.java && F "never log passwords"
# HTTP：认证不跟着重定向去别的主机
need $S/MiniHttp.java 'Auth a = sameHost \? auth : null;' 'auth only for the same host'
need $S/MiniHttp.java 'getDefaultHostnameVerifier' 'https host name verification'
need $S/ImportSources.java 'h\.startsWith\("127\."\)' 'link download blocks loopback'
# 入口
need $S/LibraryPage.java 'ImportActivity\.open\(a\)' 'library page import button'
need $S/BlocksFiles.java 'link\(Icons\.Kind\.PLUS, "导入书"\)' 'files page import entry'
need $S/VeraApp.java 'Import\.init\(this\);' 'queue resume + auto archive hook'
for a in ImportActivity RemoteBrowserActivity DlQueueActivity AlistGuideActivity; do need $H/AndroidManifest.xml "android:name=\"\\.$a\"" "manifest: $a"; done
need $S/ImportActivity.java 'TransferActivity\.class' 'import page: transfer web page'
need $S/ImportActivity.java 'InboxActivity\.class' 'import page: email'
need $S/ImportActivity.java 'HomeLibraryActivity\.open' 'import page: OPDS'
need $S/ImportActivity.java 'pasteLink\(\)' 'import page: paste link'
need $S/ImportActivity.java 'ImportSources\.LOCAL' 'import page: local folder'
need $S/ImportActivity.java 'AlistGuideActivity\.class' 'import page: Alist guide'
need $S/ImportActivity.java 'Lib\.setAutoArchive' 'import page: auto archive switch'
# 读完归档：手动菜单两处 + 自动（阅读器开着时不动）
need $S/HomeActivity.java 'Lib\.archive\(HomeActivity\.this, b\)' 'classic book menu: archive'
need $S/BlocksFiles.java 'Lib\.archive\(a, b\)' 'blocks file menu: archive'
need $S/Import.java 'if \(Lib\.autoArchiveOn\(x\)\) ReaderActivity\.closeFinished\(\);' 'auto archive closes a finished book left open in the background first (#732)'
need $S/Lib.java 'if \(b\.done && canArchive\(b\) && archive\(c, b\) != null\) n\+\+;' 'auto archive only finished books'
need $S/Lib.java 'inKindleLibrary\(b\.file\)\) return false;' 'Kindle library books never moved'
# 指引页：不加载网页、不统计
grep -nE 'WebView|HttpURLConnection|openConnection' $S/AlistGuideActivity.java && F "guide page must not load anything from the network"
# 词条：en / ja 都有
for l in en ja; do for k in '导入书' '下载队列' '网盘怎么连' '读完的书移到“已读完”文件夹' '添加 {0} 账号'; do grep -qF "$k	" $H/assets/i18n/$l.txt || F "$l.txt: missing $k"; done; done

[ $fail = 0 ] && echo "import: ok"
exit $fail
