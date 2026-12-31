#!/bin/sh
# 问题反馈附一张截图（反馈 #678 里提的建议）。读者在“问题反馈”里点了那一行才附；
#  桌面：只挑半小时内、我们自己截的（screen-年月日-时分秒.png）最新一张；记号只写桌面自己的目录；
#  宿主：记号只认 $X/home 里的普通文件，名字再查一遍；截图和它的目录不能是链接、要是 PNG、不超过 3 MB，才拷成 screenshot.png。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
S=$H/src/com/veradroid/home

# ---- 1. JVM
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    T=$(mktemp -d)
    "$JAVAC" -encoding UTF-8 -nowarn -d $T $S/FeedbackShot.java $H/tests-jvm/com/veradroid/home/FeedbackShotTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.FeedbackShotTest || fail=1
    rm -rf $T
else
    echo "feedback-shot: no JDK, JVM part skipped"
fi
grep -q '^import android\.' $S/FeedbackShot.java && F "FeedbackShot must stay plain Java (JVM test)"

# ---- 2. 桌面：默认不附；记号只写 home；先写记号再写文字
need() { grep -qE "$2" "$1" || F "$(basename "$1"): $3"; }
need $S/HomeActivity.java 'final boolean\[\] attach = \{ false \};' 'the screenshot is not attached unless the reader ticks it'
need $S/HomeActivity.java 'writeShotMarker\(attach\[0\] \? shot : null\);' 'submit writes (or clears) the marker from the tick box'
# 勾没勾要看得出来：不用字体里没有的 ☐ / ☑（走查 12-27：两个都显示成同一个缺字方块），两种状态是两句不同的话
for jf in $S/HomeActivity.java $S/KidsActivity.java; do
    if grep -nF -e '☐' -e '☑' $jf | grep -v '^[0-9]*:[[:space:]]*//' >/dev/null; then F "$(basename $jf): do not use the ballot box characters (not in the desktop font)"; fi
done
need $S/HomeActivity.java 'shotRow\.setText\(attach\[0\] \? on : off\);' 'the row must show a different sentence for attached / not attached'
need $S/HomeActivity.java 'final String off = L\.f\("不附截图。点这里附上最近一张（\{0\} 分钟前截的）", mins\);' 'the not-attached sentence'
need $S/HomeActivity.java 'final String on = "✓  " \+ L\.f\("会附上最近一张截图（\{0\} 分钟前截的）。点这里取消", mins\);' 'the attached sentence'
for lang in en ja; do
    for z in '不附截图。点这里附上最近一张（{0} 分钟前截的）' '会附上最近一张截图（{0} 分钟前截的）。点这里取消' '想附截图：先在下拉面板点“截图”，半小时内回来提交'; do
        grep -qF "$z	" $H/assets/i18n/$lang.txt || F "$lang.txt: no translation for [$z]"
    done
done
[ "$(grep -n 'writeShotMarker(attach\[0\]' $S/HomeActivity.java | head -1 | cut -d: -f1)" -lt "$(grep -n 'if (!writeFeedback(t))' $S/HomeActivity.java | head -1 | cut -d: -f1)" ] 2>/dev/null || F "HomeActivity: the marker must be written before the feedback text"
sed -n '/^    private static void writeShotMarker(String name) {/,/^    }/p' $S/HomeActivity.java > /tmp/fbshot.$$
grep -q 'new File(HostLink.KFB + "home")' /tmp/fbshot.$$ || F "HomeActivity: the marker goes into the desktop's own directory"
grep -q 'HostLink.CTL' /tmp/fbshot.$$ && F "HomeActivity: the marker must never be written to ctl (every app can write there)"
grep -q '!FeedbackShot.ours(name)' /tmp/fbshot.$$ || F "HomeActivity: the marker name is checked"
rm -f /tmp/fbshot.$$

# ---- 3. 宿主
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
png() { printf '\211PNG\r\n\032\n' > "$1"; printf '%s' "${2:-data}" >> "$1"; }
for l in pw6 k49 legacy; do
    f=host/$l/boot/lib/cmd.sh
    { echo "t() { echo \"\$*\" >> $T/log; }"; sed -n '/^feedback_shot_take() {/,/^}/p;/^feedback_shot_attach() {/,/^}/p' "$f"; } > $T/f.sh
    grep -q '^feedback_shot_attach() {' $T/f.sh || { F "$l: cannot extract the functions"; continue; }
    grep -q '_fb_shot=$(feedback_shot_take)' "$f" && grep -q '\[ -n "$note" \] && \[ -n "${_fb_shot:-}" \] && feedback_shot_attach "$_fb_shot" "$d"' "$f" || F "$l: diag_upload must take the marker and attach only together with a feedback text"
    take() { ( X=$T/x; . $T/f.sh; feedback_shot_take ); }
    rst() { rm -rf $T/x $T/shots $T/d; mkdir -p $T/x/home $T/x/ctl $T/shots $T/d; : > $T/log; }
    rst; echo screen-20261227-031502.png > $T/x/home/feedback.shot
    [ "$(take)" = screen-20261227-031502.png ] || F "$l: a good marker gives the name"
    [ ! -e $T/x/home/feedback.shot ] || F "$l: the marker is taken away"
    rst; [ -z "$(take)" ] || F "$l: no marker: nothing"
    for bad in '../../etc/passwd' 'screen-20261227-031502.png.tmp' 'screen-2026122-0315021.png' 'x screen-20261227-031502.png' '/data/system/packages.xml' 'screen-20261227-031502.png;rm'; do
        rst; printf '%s\n' "$bad" > $T/x/home/feedback.shot; [ -z "$(take)" ] || F "$l: bad name accepted: $bad"
    done
    rst; echo screen-20261227-031502.png > $T/x/ctl/feedback.shot
    [ -z "$(take)" ] || F "$l: a marker in ctl (writable by every app) must be ignored"
    [ ! -e $T/x/ctl/feedback.shot ] || F "$l: the marker in ctl is removed"
    rst; echo screen-20261227-031502.png > $T/real; ln -s $T/real $T/x/home/feedback.shot
    [ -z "$(take)" ] || F "$l: a symlinked marker must be ignored"
    att() { ( SYS=$T/nosys VD_SHOT_DIR=$T/shots; . $T/f.sh; feedback_shot_attach "$1" $T/d ); }
    rst; png $T/shots/screen-20261227-031502.png; att screen-20261227-031502.png
    cmp -s $T/shots/screen-20261227-031502.png $T/d/screenshot.png && grep -q 'feedback: screenshot attached (12 bytes)' $T/log || F "$l: a PNG is copied as screenshot.png: [$(cat $T/log)]"
    rst; echo "not a png at all" > $T/shots/screen-20261227-031502.png; att screen-20261227-031502.png
    [ ! -e $T/d/screenshot.png ] && grep -q 'not a PNG' $T/log || F "$l: a file that is not a PNG is not attached: [$(cat $T/log)]"
    rst; png $T/real.png; ln -s $T/real.png $T/shots/screen-20261227-031502.png; att screen-20261227-031502.png
    [ ! -e $T/d/screenshot.png ] && grep -q 'gone or is a link' $T/log || F "$l: a symlinked screenshot is not attached: [$(cat $T/log)]"
    rst; att screen-20261227-031502.png
    [ ! -e $T/d/screenshot.png ] && grep -q 'gone or is a link' $T/log || F "$l: a missing screenshot is not attached"
    rst; png $T/shots/screen-20261227-031502.png; dd if=/dev/zero bs=1024 count=3100 >> $T/shots/screen-20261227-031502.png 2>/dev/null; att screen-20261227-031502.png
    [ ! -e $T/d/screenshot.png ] && grep -q 'not attached (3[0-9]* bytes)' $T/log || F "$l: over 3 MB is not attached: [$(cat $T/log)]"
    rst; rmdir $T/shots; mkdir $T/realdir; png $T/realdir/screen-20261227-031502.png; ln -s $T/realdir $T/shots; att screen-20261227-031502.png
    [ ! -e $T/d/screenshot.png ] || F "$l: a symlinked Screenshots directory is not followed"
    rm -rf $T/realdir $T/shots
done
[ $fail = 0 ] && echo "feedback-shot: ok" || { echo "feedback-shot: FAIL"; exit 1; }
