#!/bin/sh
# R47 双指缩放改字号（捏的时候只提示、松手重排一次、上下限、存进设置）、R48 左边缘上下划调亮度 / 右边缘调色温（没有色温不响应、不误翻页、可关）。
cd "$(dirname "$0")/.." || exit 2
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
R=$S/ReaderActivity.java
fail=0
need()   { grep -qE "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
forbid() { grep -qE "$2" "$1" && { echo "FAIL $(basename "$1"): $3"; fail=1; } || true; }
forbid "$S/ReaderGesture.java" '^import android\.' 'ReaderGesture.java must stay plain Java (tests-jvm)'
need "$R" 'if \(gestureTouch\(e, ex, ey, slop\)\) return true;' 'gestures are checked before page swipes / taps'
need "$R" 'ReaderGesture\.pinchSize\(pinchBase, pinchSpan0, span\(e\), ReaderGesture\.SIZE_MIN, ReaderGesture\.SIZE_MAX\)' 'pinch only computes the target size while moving'
need "$R" 'if \(am == android\.view\.MotionEvent\.ACTION_UP && pinchTarget != textSize\) setTextSize\(pinchTarget\);' 'one reflow on lift (setTextSize saves the size)'
need "$R" 'int n = Math\.max\(ReaderGesture\.SIZE_MIN, Math\.min\(ReaderGesture\.SIZE_MAX, v\)\);' 'setTextSize uses the shared limits'
need "$R" 'sizes = new String\[\(ReaderGesture\.SIZE_MAX - ReaderGesture\.SIZE_MIN\) / 2 \+ 1\]' 'the size stepper goes up to SIZE_MAX (#713)'
need "$R" 'HostLink\.num\(st, "haswarmth", 0\) == 1' 'no warmth on this model: the right edge does nothing'
need "$R" 'HostLink\.cmd\(\(edgeKind < 0 \? "light " : "warmth "\) \+ edgeVal\)' 'uses the host light / warmth commands (same as the panel)'
need "$R" 'if \(edgeSide != 0\) return false;' 'a long press in the edge band is not a text selection'
need "$R" 'if \(selDragging && e\.getActionMasked\(\) == android\.view\.MotionEvent\.ACTION_POINTER_DOWN' 'a second finger during a long-press selection turns into a pinch'
need "$R" 'if \(!edgeLight \|\| chromeVisible\)' 'edge swipes can be switched off'
need "$R" 'putBoolean\("edgelight", edgeLight\)' 'the switch is saved'
need "$R" 'ReaderGesture\.anchorLost\(keepChapter, keepOffset, chapter, cur\.start, cur\.end\)' 'layout steps keep the same text on screen'
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    o=${TMPDIR:-/tmp}/vd-rdgest-jvm.$$; rm -rf $o; mkdir -p $o
    "$JAVAC" -encoding UTF-8 -nowarn -d $o $S/ReaderGesture.java $H/tests-jvm/com/veradroid/home/ReaderGestureTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -cp $o com.veradroid.home.ReaderGestureTest || fail=1
    rm -rf $o
else
    echo "no JDK here: JVM test skipped"
fi
[ $fail = 0 ] && echo "reader-gesture: ok"
exit $fail
