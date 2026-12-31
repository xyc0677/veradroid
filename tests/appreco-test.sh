#!/bin/sh
# 推荐设置一键套用（R34）：VeraHome assets/appreco.conf 的格式与内容（JVM：AppRecoTest，表格式 / 按包名找 / 不在表里不显示 / 套用 / 撤销），
# 每条数据行上面都有写依据的注释；“当前应用的优化”页接上了、套用不走社区分享；点屏翻页的风险提示（R33）和 en / ja 词条。
# Mini 的 android/MiniStub/assets/appreco.conf 必须和这份一字不差：MINI_REPO=<Mini 仓库> 时一起比。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
C=$H/assets/appreco.conf
[ -f $C ] || { echo "FAIL no $C"; exit 1; }

# ---- 1. JVM
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    T=$(mktemp -d)
    "$JAVAC" -encoding UTF-8 -nowarn -d $T $S/AppReco.java $H/tests-jvm/com/veradroid/home/AppRecoTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.AppRecoTest $C || fail=1
    rm -rf $T
else
    echo "appreco: no JDK, JVM part skipped"
fi
grep -q '^import android\.' $S/AppReco.java && F "AppReco must stay plain Java (JVM test)"

# ---- 2. 每条数据行上面一行是注释（写依据）
awk '/^[ \t]*$/ { prev = ""; next } /^#/ { prev = "#"; next } { if (prev != "#") { print "FAIL " FILENAME ":" NR ": no reason comment above: " $0; bad = 1 } prev = "d" } END { exit bad }' $C || fail=1

# ---- 3. 页面接线
need() { grep -qE "$2" "$1" || F "$(basename "$1"): $3"; }
need $S/AppDisplayActivity.java 'AppReco\.find\(AppReco\.parse\(assetLines\(AppReco\.ASSET\)\), pkg\)' 'page reads the table'
need $S/AppDisplayActivity.java 'AppReco\.only\(e\.spec, have\)' 'only keys this host declares'
need $S/AppDisplayActivity.java 'if \(newHost && !reader\)' 'not for old hosts / the built-in reader'
need $S/AppDisplayActivity.java '"一键套用"' 'apply button'
need $S/AppDisplayActivity.java '"撤销"' 'undo button'
need $S/AppDisplayActivity.java 'Store\.prefs\(this, "appreco"\)' 'snapshot in its own prefs'
need $S/AppDisplayActivity.java 'renderReco\(\);' 'row rendered'
# 推荐设置不上传：套用 / 撤销里不调社区分享，快照不在设置云备份的 home / reader 偏好里
sed -n '/private void applyReco()/,/^    }/p;/private void undoReco()/,/^    }/p;/private void storeSpec(/,/^    }/p' $S/AppDisplayActivity.java > /tmp/vd-reco.$$
grep -q 'AppProf.save' /tmp/vd-reco.$$ || F "apply / undo must save"
grep -nE 'CommunityProf|HostLink\.cmd\("diag|upload|http' /tmp/vd-reco.$$ && F "apply / undo must not share or upload"
rm -f /tmp/vd-reco.$$
need $S/SettingsSync.java 'FILES = \{ "home", "reader" \}' 'cloud backup list changed: keep appreco out of it'

# ---- 4. 点屏翻页的风险提示（R33）
need $S/AppDisplayActivity.java 'TAPZONE_TIP = "应用弹窗的按钮点不动时，先在这里关掉点屏翻页"' 'tap zone tip'
need $S/AppDisplayActivity.java '"TAPZONE"\.equals\(k\.key\)\) \{' 'tip under the TAPZONE option'
need $S/UiMode.java '中间、长按和滑动照常\\n" \+ AppDisplayActivity\.TAPZONE_TIP' 'tip in the option effect'

# ---- 5. en / ja 词条（新的追加在末尾）
for l in en ja; do
    for s in '应用弹窗的按钮点不动时，先在这里关掉点屏翻页' '推荐设置' '已套用推荐设置' '已是推荐设置' '一键套用' '撤销' \
             '已套用推荐设置，切入该应用立即生效' '已撤销推荐设置，恢复成套用前的样子' \
             '点屏翻页左右各 {0}%' '点屏翻页发音量键' '点屏翻页发翻页键' '翻页键当音量键' '要先在微信读书的阅读设置里打开“音量键翻页”，没开的话，点两侧不会翻页'; do
        grep -qF "$s	" $H/assets/i18n/$l.txt || F "$l.txt: no $s"
    done
done

# 微信读书那条提示带后半句（没开音量键翻页时点两侧不翻页）
[ "$(grep -c '音量键翻页”，没开的话，点两侧不会翻页$' $C)" = 3 ] || F "weread note must say tapping the sides won't turn pages"

# ---- 6. Mini 的那一份
if [ -n "${MINI_REPO:-}" ]; then
    cmp -s $C "$MINI_REPO/android/MiniStub/assets/appreco.conf" || F "Mini appreco.conf differs from VeraHome's"
fi
[ $fail = 0 ] && echo "appreco: ok"
exit $fail
