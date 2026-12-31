#!/bin/sh
# 手机管理网页：只读挂进来的 Kindle 字体文件夹（fonts/Kindle、KindleUserFonts……）要显示成只读并说明原因（反馈 #588：
# 以前照常给删除按钮，删不掉只说“有些没有删掉”）。
#  1. 纯 Java 的 FsBinds 在 JVM 上测；2. 静态检查：WebAdmin 用它；container.sh 里每个只读字体挂载点 FsBinds 都认得。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
J=$H/src/com/veradroid/home
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    mkdir -p $T/out
    "$JAVAC" -encoding UTF-8 -nowarn -d $T/out $J/FsBinds.java $H/tests-jvm/com/veradroid/home/FsBindsTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.FsBindsTest | grep -v '^ok ' || true
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.FsBindsTest >/dev/null || F "FsBindsTest"
else echo "webadmin-font-bind: no JDK, JVM part skipped"; fi
grep -q 'import android\.' $J/FsBinds.java && F "FsBinds must stay plain Java"
grep -q 'FsBinds.why(rel)' $J/WebAdmin.java || F "WebAdmin.readOnlyWhy must ask FsBinds"
grep -q '只读，这里删不了' $J/WebAdmin.java || F "fsDelete must say when a file is read-only"
# container.sh 里凡是 remount,ro 的字体挂载点（存储根目录下的相对路径），FsBinds 里都要有
for h in pw6 k49 legacy; do
    f=host/$h/boot/lib/container.sh; [ -f $f ] || continue
    for p in $(grep -o 'remount,ro,bind \$R/data/media/0/[A-Za-z/]*' $f | sed 's#.*/data/media/0/##' | sort -u); do
        case "$p" in KindleLibrary*|koreader*) continue ;; esac   # koreader/plugins 下的只读插件不是字体，删不掉时走“只读，这里删不了”
        case "$p" in KindleFonts) grep -q '"KindleFonts"' $J/FsBinds.java || F "$h: $p not in FsBinds" ;;
            *) grep -q "\"$p\"" $J/FsBinds.java || F "$h: read-only mount $p is not known to FsBinds" ;; esac
    done
done
[ $fail = 0 ] && echo "webadmin-font-bind-test: ok"
exit $fail
