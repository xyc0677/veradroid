#!/bin/sh
# D1 文字类新格式（docs/reader-roadmap.md 批 D1）：DOCX、ODT、FB2 / FB2.ZIP、ZIP 里的书、UMD、RTF、MHT，以及 HTML / Markdown / FB2 改走 XHTML 章节管线。
#  1. tests-jvm/DocFormatsTest：每种格式自造最小样本（正常、中文 GBK / UTF-8、缺字段、损坏 / 截断、超大段落），断言章节数、目录、正文片段、图片条目；
#     VD_PERF=1 时再造 10 MB 的 DOCX / UMD 量打开时间和内存（再用 -Xmx32m 只量打开）。
#  2. 静态检查：新文件都是纯 Java；阅读页只在 MOBI 那一支加了格式分派；书库认新扩展名；BookMeta 能读这些格式的书名作者；插图走 Epub.extraRes。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
J=$H/src/com/veradroid/home
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    mkdir -p $T/out $T/run
    "$JAVAC" -encoding UTF-8 -nowarn -d $T/out $J/Epub.java $J/Mobi.java $J/Docs.java $J/XmlScan.java $J/OfficeDoc.java $J/Umd.java $J/Rtf.java $J/ZipBook.java $J/BookMeta.java \
        $H/tests-jvm/com/veradroid/home/DocFormatsTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.DocFormatsTest $T/run > $T/log 2>&1 || F "DocFormatsTest"
    grep -v '^ok \|^     ' $T/log
    if [ -n "$VD_PERF" ]; then
        "$JAVA" -Xmx256m -cp $T/out com.veradroid.home.DocFormatsTest $T/run perf 2>&1 | grep 'PERF\|FAIL' || F "perf"
        for f in perf10m.docx perf10m.umd; do "$JAVA" -Xmx32m -cp $T/out com.veradroid.home.DocFormatsTest $T/run open $f 2>&1 | sed 's/^/Xmx32m /' | grep 'PERF\|Error'; done
    fi
else echo "reader-formats: no JDK, JVM part skipped"; fi
for f in Docs XmlScan OfficeDoc Umd Rtf ZipBook BookMeta; do grep -q '^import android\.' $J/$f.java && F "$f must stay plain Java"; done
# 不引第三方库、不用 native
grep -q 'System.loadLibrary\|org\.apache\|javax\.xml' $J/Docs.java $J/XmlScan.java $J/OfficeDoc.java $J/Umd.java $J/Rtf.java $J/ZipBook.java && F "no third-party / native / javax.xml"
# Android 的正则是 ICU：\w 包括汉字（JVM 只有 ASCII），JVM 测试测不出来，用 \w 判断“词边界”的写法别再出现
grep -n 'P_MD_STAR = ' $J/Docs.java | grep -q 'A-Za-z0-9_' || F "markdown *italic*: ASCII class, not \\w (ICU treats CJK as \\w)"
# 阅读页：只在 MOBI 那一支分派（r32 合并时只动这几行）
R=$J/ReaderActivity.java
grep -q 'Mobi.isMobi(f.getName()) || Docs.isRich(f.getName())' $R || F "reader: rich formats go through the MOBI branch"
grep -q 'Docs.isRich(f.getName()) ? Docs.load(f) : Mobi.load(f)' $R || F "reader: Docs.load"
grep -q '!Docs.isRich(path == null ? "" : path)' $R || F "reader: rich formats are not plain text (no TXT chapter breaks)"
[ "$(grep -c 'Docs\.' $R)" -le 5 ] || F "reader: Docs used in more places than the dispatch"
# 插图：Epub.readBytes 先问 extraRes（Docs 注册），没有依赖 Docs（老测试只编 Epub + Mobi）
grep -q 'static volatile ResSource extraRes' $J/Epub.java && grep -q 'Epub.extraRes = new Epub.ResSource()' $J/Docs.java || F "image hook"
grep -q 'Docs\.' $J/Epub.java && F "Epub must not depend on Docs"
# 书库 / 文件
grep -q 's.endsWith(".docx") || s.endsWith(".odt") || s.endsWith(".rtf") || s.endsWith(".umd")' $J/Lib.java || F "Lib.isBook: new extensions"
grep -q 's.endsWith(".fb2.zip") || s.endsWith(".txt.zip")' $J/Lib.java || F "Lib.isBook: fb2.zip / txt.zip"
grep -q 'BookMeta.supported(n) && !"epub".equals(ext)' $J/Books.java || F "Books.info: new formats through BookMeta"
grep -q 'Docs.hasCover(n)' $J/Books.java || F "Books.cover: FB2 / UMD covers"
grep -q 'n.endsWith(".umd") || n.endsWith(".rtf") || n.endsWith(".mht")' $J/BookMeta.java || F "BookMeta.supported: new formats"
# 大文件：DOCX / ODT 一边解压一边扫，UMD 正文块只记位置
grep -q 'new XmlScan(reader(z, e))\|d.pass(reader(z, doc))' $J/OfficeDoc.java || F "DOCX streamed"
grep -q 'info.blocks.add(new long\[\] { cs.pos, len })' $J/Umd.java || F "UMD blocks read lazily"
[ $fail = 0 ] && echo "reader-formats: ok"
exit $fail
