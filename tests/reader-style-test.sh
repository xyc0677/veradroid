#!/bin/sh
# R41 书里的粗体 / 斜体 / 标题字号层级、R51 章节首页美化（标题放大、上方留白、可选首字下沉）。
#  1. tests-jvm/ReaderStyleTest：Epub.parseChapter 记下样式范围、文字和 stripHtml 一模一样；Docs（FB2 / Markdown）不占位置的样式标签；
#     ReaderStyle.plan 一页上的样式、签名、TXT 目录行、首字下沉。
#  2. 静态检查：分页（pageEnd）和显示（styled）用同一个 plan + ReaderRich.apply；开关进排版签名和预渲染页签名；两端对齐路径认字的样式。
cd "$(dirname "$0")/.." || exit 2
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
R=$S/ReaderActivity.java
fail=0
need()   { grep -qE "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
forbid() { grep -qE "$2" "$1" && { echo "FAIL $(basename "$1"): $3"; fail=1; } || true; }
forbid "$S/ReaderStyle.java" '^import android\.' 'ReaderStyle.java must stay plain Java (tests-jvm)'
forbid "$S/Epub.java" 'ReaderStyle|ReaderRich' 'Epub must not depend on the reader classes (old tests compile Epub alone)'
need "$R" 'ReaderStyle\.plan\(s, Epub\.stylesOf\(s\), i, stop, g\.rich, g\.chap, g\.drop, g\.chapSize, g\.chapAlign, g\.chapLine\)' 'pagination (pageEnd) plans the styles'
need "$R" 'if \(ops != null\) ReaderRich\.apply\(\(android\.text\.Spannable\) src, ops, g\.tp, ls\)' 'pageEnd applies them with the layout paint'
need "$R" 'ReaderStyle\.plan\(chapter, Epub\.stylesOf\(chapter\), start, start \+ t\.length\(\), richOn, chapHead, chapHead && dropCap, chapSize, chapAlign, chapLine\)' 'styled() plans the same styles'
need "$R" 'ReaderRich\.apply\(\(android\.text\.Spannable\) cs, ops, g\.tp, g\.lineSpacing\)' 'styled() applies them with the same paint / line spacing'
need "$R" 'g\.sig \+= ReaderStyle\.sig\(g\.rich, g\.chap, g\.drop, g\.chapSize, g\.chapAlign, g\.chapLine\)' 'the switches and chapter title style are part of the layout signature (page cache)'
need "$R" 'align \+ styleKey\(\);' 'and of the prerendered page key'
need "$R" 'setTxtHeads\(c, bookToc\)' 'TXT chapter lines become chapter heads before the first page'
need "$R" 'putBoolean\("rich", richOn\)\.putBoolean\("chaphead", chapHead\)\.putBoolean\("dropcap", dropCap\)' 'switches are saved'
need "$R" 'putInt\("chapsize", chapSize\)\.putInt\("chapalign", chapAlign\)\.putInt\("chapline", chapLine\)' 'chapter title style is saved'
need "$S/JustifiedText.java" 'getSpans\(s, e, android\.text\.style\.CharacterStyle\.class\)' 'justified drawing honours character styles'
need "$S/JustifiedText.java" 'interface Decor' 'justified drawing draws the drop cap'
need "$S/JustifiedText.java" 'getParagraphAlignment\(line\) == Layout\.Alignment\.ALIGN_CENTER' 'justified drawing keeps centered headings centered'
need "$S/JustifiedText.java" 'ReaderRich\.Gap\.class' 'justified drawing does not stretch left-aligned chapter headings'
need "$S/ReaderRich.java" 'removeIndent\(sp, a, b\)' 'centered/left chapter headings exempt from first-line indent (#504)'
need "$S/ReaderRich.java" 'case ReaderStyle\.OP_LEFT:' 'ReaderRich handles left-aligned chapter headings'
need "$S/ReaderRich.java" 'ReaderStyle\.headDescentDelta\(' 'multiline chapter headings tighten line spacing (#504)'
need "$R" 'return vertical \|\| align == 1 \? 0 : indent;' 'global centered alignment exempt from first-line indent (#504)'
need "$S/Docs.java" 'static final boolean STYLE_TAGS = true;' 'FB2 / Markdown / RTF write bold / italic'
need "$S/Epub.java" 'if \(zero\) \{ last = end; continue; \}' 'the zero-width style tags take no room in the text'
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    o=${TMPDIR:-/tmp}/vd-rdstyle-jvm.$$; rm -rf $o; mkdir -p $o
    "$JAVAC" -encoding UTF-8 -nowarn -d $o $S/Epub.java $S/Mobi.java $S/Docs.java $S/XmlScan.java $S/OfficeDoc.java $S/Umd.java $S/Rtf.java $S/ZipBook.java $S/BookMeta.java \
        $S/ReaderStyle.java $H/tests-jvm/com/veradroid/home/ReaderStyleTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $o com.veradroid.home.ReaderStyleTest || fail=1
    rm -rf $o
else
    echo "no JDK here: JVM test skipped"
fi
[ $fail = 0 ] && echo "reader-style: ok"
exit $fail
