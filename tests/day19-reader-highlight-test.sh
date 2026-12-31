#!/bin/sh
# Day 19B：自带阅读器导入书籍高亮划线与批注笔记体验打磨 + 一键 Markdown 导出。
# 1. ReaderHighlight 纯 Java 单元测试（tests-jvm/ReaderHighlightTest）
# 2. ReaderActivity / BookNotes 抗抖动长按、2px 纯黑白方格大热区工具条、底部高亮笔记入口与导出接线检查
# 3. en.txt / ja.txt 新增词条完整性检查
cd "$(dirname "$0")/.." || exit 2
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
R=$S/ReaderActivity.java
fail=0
need()   { grep -qF -- "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
forbid() { grep -qE -- "$2" "$1" && { echo "FAIL $(basename "$1"): $3"; fail=1; } || true; }

# 纯 Java 约束：ReaderHighlight 不依赖 Android API
forbid "$S/ReaderHighlight.java" '^import android\.' 'ReaderHighlight.java must stay plain Java (tests-jvm)'

# BookNotes 委托 ReaderHighlight
need "$S/BookNotes.java" 'ReaderHighlight.sentenceBounds(text, offset)' 'BookNotes.sentenceBounds delegates to ReaderHighlight'
need "$S/BookNotes.java" 'ReaderHighlight.paragraphBounds(text, offset)' 'BookNotes.paragraphBounds delegates to ReaderHighlight'

# 抗抖动长按与智能选词/选句
need "$R" 'ReaderHighlight.LONG_PRESS_MS' 'tolerant long-press timer uses ReaderHighlight.LONG_PRESS_MS'
need "$R" 'ReaderHighlight.withinLongPressSlop(' 'tolerant long-press checks jitter radius'
need "$R" 'ReaderHighlight.snapOffset(' 'selectTextAt snaps blank/punctuation offsets'
need "$R" 'ReaderHighlight.initialBounds(' 'selectTextAt uses ReaderHighlight.initialBounds'
need "$R" 'ReaderHighlight.canExpandToSentence(' 'highlight toolbar offers expand-to-sentence when applicable'
need "$R" 'hlBtn("选整句"' 'highlight toolbar has Select sentence button'
need "$R" 'hlBtn("批注"' 'highlight toolbar has Annotate button'
need "$R" 'g.setStroke(dp(2), Color.BLACK);' 'highlight buttons use 2dp black border'
need "$R" 't.setMinimumHeight(dp(44));' 'highlight buttons have >= 44dp touch target'

# 底部快捷栏高亮笔记入口与一键导出 Markdown
need "$R" 'openNotesPanel()' 'quick bar wires prominent Highlights & Notes entry'
need "$R" 'exportNotesMarkdown()' 'one-click Markdown export wired'
need "$R" 'maybeShowHighlightHint()' 'one-time first-use highlight hint wired'
need "$R" 'hl_hint_shown' 'first-use hint persisted in prefs'

# 国际化词条检查
for l in en ja; do
    for k in '高亮笔记' '高亮笔记（{0}）' '批注' '写批注' '改批注' '选整句' '已是整句' '还没有高亮或笔记可导出' '已导出 Markdown：{0}' '长按正文即可高亮划线与批注，也可点底部「高亮笔记」查看和导出'; do
        cut -f1 "$H/assets/i18n/$l.txt" | grep -qxF -- "$k" || { echo "FAIL $l.txt: missing i18n entry '$k'"; fail=1; }
    done
done

# JVM 单元测试
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do
    [ -x "$d/javac" ] && { JAVAC=$d/javac; JAVA=$d/java; }
done
if "$JAVAC" -version >/dev/null 2>&1; then
    o=${TMPDIR:-/tmp}/vd-hl-jvm.$$; rm -rf "$o"; mkdir -p "$o"
    "$JAVAC" -encoding UTF-8 -nowarn -d "$o" \
        "$S/ReaderHighlight.java" \
        "$S/NotesExport.java" \
        "$H/tests-jvm/com/veradroid/home/ReaderHighlightTest.java" || fail=1
    "$JAVA" -Dfile.encoding=UTF-8 -cp "$o" com.veradroid.home.ReaderHighlightTest || fail=1
    rm -rf "$o"
else
    echo "no JDK here: JVM test skipped"
fi

[ $fail = 0 ] && echo "day19-reader-highlight: ok"
exit $fail
