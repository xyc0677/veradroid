#!/bin/sh
# 自带阅读器页眉页脚（批 C）：ReaderBars 纯 Java（tests-jvm/ReaderBarsTest）+ ReaderActivity 接线的静态检查。
# 墨水屏：时间、电量只在翻页时更新——页眉页脚不许有定时器 / TIME_TICK。
cd "$(dirname "$0")/.." || exit 2
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
fail=0
need()   { grep -qE "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
forbid() { grep -qE "$2" "$1" && { echo "FAIL $(basename "$1"): $3"; fail=1; } || true; }
forbid "$S/ReaderBars.java" 'import android\.' 'ReaderBars.java must stay plain Java (tests-jvm)'
for f in ReaderBars.java ReaderBarsView.java ReaderBarsSheet.java; do
    forbid "$S/$f" 'TIME_TICK|postDelayed|Timer|scheduleAtFixedRate|ACTION_BATTERY_CHANGED' "$f: no timers / receivers (time and battery change only on page turns)"
done
forbid "$S/ReaderActivity.java" 'TIME_TICK' 'reader clock: no per-minute refresh (e-ink); update only on page turns and when a menu / dialog closes'
need   "$S/ReaderActivity.java" 'if \(hasFocus\) tickBarsClock\(\)' 'clock in the bars catches up when a dialog closes (12-22 QA: PDF foot clock stuck)'
need   "$S/ReaderActivity.java" 'bars = ReaderBars\.parse\(p\.getString\("bars", null\)\)' 'scheme loaded with the other reader settings (missing = classic)'
need   "$S/ReaderActivity.java" 'int\[\] pads = barsPads\(bars\);' 'geometry() and applyStyle() take the bars into account'
[ "$(grep -c 'int\[\] pads = barsPads(bars);' "$S/ReaderActivity.java")" = 2 ] || { echo "FAIL ReaderActivity.java: geometry() and applyStyle() must use the same pads"; fail=1; }
forbid "$S/ReaderActivity.java" 'dp\(vmarginDp \+ 2\), m \+ slack' 'applyStyle still uses the old fixed padding'
need   "$S/ReaderActivity.java" 'rebuildKeepPosition\(\); return; \}' 'changing the scheme re-paginates by character offset'
need   "$S/ReaderActivity.java" 'private void setMinimal\(boolean on\)' 'minimal mode still hides the bars'
forbid "$S/ReaderActivity.java" 'footLeft|pageOverlay|footView' 'old footer views are gone'
need   "$S/ReaderActivity.java" 'openBarsSheet\(\)' 'settings entry'
need   "$S/ReaderActivity.java" 'ReaderBars\.shouldClearMinimal\(minimal, s\)' 'FB #492: applying visible bars clears minimal mode'
need   "$S/ReaderBarsSheet.java" 'ReaderBars\.ensureDefaultCells\(' 'FB #492: toggling empty header/footer on populates default cells'
need   "$S/ReaderActivity.java" 'ReaderBars\.footMode\(bars, minimal\)' 'KOReader bottom bar quick mode wired in display sheet'
need   "$S/ReaderActivity.java" 'ReaderBars\.setFootProg\(bars,' 'KOReader bottom bar independent toggles wired in display sheet'
need   "$S/ReaderBarsView.java" 'scheme\.gray == ReaderBars\.GRAY_BLACK \? Color\.BLACK' 'pure B&W high-contrast progress bar track'
# 计时（批 B 的 Tracker）只记一次：阅读页不再自己调 Stats.addReading / Journal.addBook，ReadStore.record 只在 recordReading 里
forbid "$S/ReaderActivity.java" 'Stats\.addReading|Journal\.addBook\(' 'reading time written by ReadStore.record only'
[ "$(grep -c 'ReadStore\.record(' "$S/ReaderActivity.java")" = 1 ] || { echo "FAIL ReaderActivity.java: ReadStore.record called from recordReading only"; fail=1; }
need   "$S/ReaderActivity.java" 'tracker\(\)\.resume\(' 'onResume starts the clock'
need   "$S/ReaderActivity.java" 'tracker\(\)\.pause\(' 'onPause stops the clock'
need   "$S/ReaderActivity.java" 'ReadStore\.estimate\(' 'bars use the B estimate'
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x "$d/javac" ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if command -v "$JAVAC" >/dev/null 2>&1 && "$JAVAC" -version >/dev/null 2>&1; then
    o=${TMPDIR:-/tmp}/vd-bars-jvm.$$; rm -rf $o; mkdir -p $o
    "$JAVAC" -encoding UTF-8 -nowarn -d $o $S/ReaderBars.java $S/ReadStats.java $H/tests-jvm/com/veradroid/home/ReaderBarsTest.java $H/tests-jvm/com/veradroid/home/ReaderTimingTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $o com.veradroid.home.ReaderBarsTest || fail=1
    "$JAVA" -Dfile.encoding=UTF-8 -cp $o com.veradroid.home.ReaderTimingTest || fail=1
    rm -rf $o
else
    echo "no JDK here: JVM test skipped (install a JDK and run sh tests/reader-bars-test.sh)"
fi
[ $fail = 0 ] && echo "reader-bars: ok"
exit $fail
