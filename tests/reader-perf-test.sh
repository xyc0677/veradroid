#!/bin/sh
# 自带阅读器提速（perf/reader）：计时日志默认关、只打 logcat；分页磁盘缓存（ReaderPageCache）、下一页预渲染的 JVM 测试和接入点。
cd "$(dirname "$0")/.." || exit 2
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
fail=0
need()   { grep -qE "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
forbid() { grep -qE "$2" "$1" && { echo "FAIL $(basename "$1"): $3"; fail=1; } || true; }
need   "$S/ReaderPerf.java" '"debug\.vd\.readerperf", 0\)' 'timing log is off unless debug.vd.readerperf is set'
forbid "$S/ReaderPerf.java" 'FileOutputStream|FileWriter' 'timing log never writes files'
need   "$S/ReaderActivity.java" 'if \(!ReaderPerf\.on \|\| perfRx != null\) return;' 'debug broadcast only registered with the timing log on'
forbid "$S/ReaderPageCache.java" 'import android\.' 'ReaderPageCache.java must stay plain Java (tests-jvm)'
need   "$S/ReaderActivity.java" 'boolean cached = paginateCached\(f, chs, g, pg, starts, loadGen\);' 'opening a book uses the page cache'
need   "$S/ReaderActivity.java" 'paginateCached\(new File\(path\), chs, g, pg, starts, gen\);' 'repaginating (font / size change) uses the page cache'
need   "$S/ReaderActivity.java" 'ReaderPageCache\.write\(cf, sig, fp, toTable\(out, starts\)\)' 'a finished pagination is written to the cache'
need   "$S/JustifiedText.java" 'preSig\.equals\(stateSig\(\)\)' 'a prerendered page is only used when everything that affects drawing is the same'
need   "$S/ReaderActivity.java" 'if \(!vertical\) content\.afterDraw = prerenderNext;' 'the next page is prerendered after the current one is drawn'
need   "$S/ReaderActivity.java" 'releasePrerender\("stop"\)' 'prerendered page / predecoded image are released when the reader leaves the foreground'
need   "$S/ReaderActivity.java" 'if \(ReaderPrerenderPolicy\.releaseOnTrim\(level\)\) releasePrerender' 'and on onTrimMemory(RUNNING_LOW and above / UI_HIDDEN)'
need   "$S/ReaderActivity.java" 'if \(!ReaderPrerenderPolicy\.prefetchImages\(lowRamPre\(\)\)\) return;' '512 MB devices do not predecode illustrations'
forbid "$S/ReaderPrerenderPolicy.java" 'import android\.' 'ReaderPrerenderPolicy.java must stay plain Java (tests-jvm)'
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    o=${TMPDIR:-/tmp}/vd-rdperf-jvm.$$; rm -rf $o; mkdir -p $o
    "$JAVAC" -encoding UTF-8 -nowarn -d $o $S/ReaderPageCache.java $H/tests-jvm/com/veradroid/home/ReaderPageCacheTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $o com.veradroid.home.ReaderPageCacheTest || fail=1
    rm -rf $o; mkdir -p $o
    "$JAVAC" -encoding UTF-8 -nowarn -d $o $S/ReaderPrerenderPolicy.java $S/MemPolicy.java $H/tests-jvm/com/veradroid/home/ReaderPrerenderPolicyTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -cp $o com.veradroid.home.ReaderPrerenderPolicyTest || fail=1
    rm -rf $o
else
    echo "no JDK here: JVM test skipped"
fi
[ $fail = 0 ] && echo "reader-perf: ok"
exit $fail
