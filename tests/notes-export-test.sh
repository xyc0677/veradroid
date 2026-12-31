#!/bin/sh
# 批 F 笔记导入导出（docs/reader-roadmap.md）：静态检查 + JVM 测试（有 JDK 时；build host 和装了 Homebrew openjdk 的 Mac 都有）：
#   NotesExportTest   每种导出格式和 tests-jvm/.../notes-snap/ 快照逐字比对、文件名转义、zip、Clippings 往返
#   ClippingsImportTest  Kindle My Clippings 多语言（英/老英文/简繁中/日/德/法/西/意/葡）页码、位置、日期、去重、笔记挂划线
#   KoLuaTest         KOReader metadata.*.lua：转义、长字符串、注释、嵌套、坏文件；新旧两种划线格式
#   NotesImportTest   书名对书、在书里找原文、合并去重
#   VocabExportTest   生词本 Anki TSV / CSV、KOReader 例句
#   NotesPushTest     Memos / Joplin / 纸间书摘 / flomo / Readwise 对着本机假服务器（不连公网）
# 改了导出格式：sh tests/notes-export-test.sh update 重写快照，看 git diff 再提交。
cd "$(dirname "$0")/.." || exit 2
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
J=$H/tests-jvm/com/veradroid/home
fail=0
need()   { grep -qE "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
forbid() { grep -qE "$2" "$1" && { echo "FAIL $(basename "$1"): $3"; fail=1; } || true; }
for f in NotesExport ClippingsImport KoLua NotesImport NotesPush VocabExport; do
    forbid "$S/$f.java" '^import android\.' "$f stays plain Java (JVM-tested)"
    # Android 的 ICU 正则不认 Java 专有的 \p{IsLatin} / \p{javaXxx}（JVM 测试能过、真机抛 U_ILLEGAL_ARGUMENT_ERROR）
    forbid "$S/$f.java" '"[^"]*\\\\p\{(Is|java)' "$f: no \\p{Is..}/\\p{java..} in regex (Android ICU rejects)"
done
# 阅读器不改（批 C 在改）：自动导出 / 推送从 BookNotes.save 记下的路径接过去
need   "$S/BookNotes.java" 'NotesHub\.autoMarkdown\(ctxOf\(list\), pathOf\(list\)' 'exportMarkdown goes through the export framework'
need   "$S/BookNotes.java" 'lastList = list;' 'save remembers which book the list belongs to'
need   "$S/NotesSync.java" 'NotesHub\.autoPush\(ctx, BookNotes\.pathOf\(entries\)' 'NotesSync.push goes through NotesHub'
need   "$S/ReaderActivity.java" 'BookNotes\.exportMarkdown\(' 'reader still calls exportMarkdown (unchanged)'
need   "$S/ReaderActivity.java" 'NotesSync\.push\(this' 'reader still calls NotesSync.push (unchanged)'
# 隐私：新目标的地址令牌不进设置备份；不跟随重定向（带着令牌）；没有内置的默认地址 / 令牌
need   "$S/NotesHub.java" 'PREFS = "notes_targets"' 'targets in their own prefs file'
forbid "$S/SettingsSync.java" 'notes_targets' 'targets never backed up'
need   "$S/NotesPush.java" 'setInstanceFollowRedirects\(false\)' 'no redirects with a token'
forbid "$S/NotesPush.java" 'DEFAULT_(URL|SERVER|TOKEN|HOST)' 'no built-in server or token'
forbid "$S/NotesHub.java" 'getString\(K_(MEMOS|JOPLIN)_(URL|TOKEN), "[^"]' 'no default address / token'
# 失败只提示一次
need   "$S/NotesHub.java" 'if \(auto && !err\.equals\(prev\)\)' 'same error toasts once'
# 入口
need   "$H/AndroidManifest.xml" 'android:name="\.NotesActivity"' 'NotesActivity declared'
need   "$S/HomeActivity.java" 'NotesActivity\.open\(HomeActivity\.this\)' 'settings entry'
need   "$S/VocabActivity.java" 'VocabExport\.ankiTsv' 'vocab: Anki export'
need   "$S/VocabActivity.java" 'Vocab\.importKoreader' 'vocab: KOReader import'
need   "$S/Vocab.java" 'OPEN_READONLY' 'KOReader vocab db read-only'
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    o=$(mktemp -d); trap 'rm -rf "$o"' EXIT
    "$JAVAC" -encoding UTF-8 -nowarn -d $o $S/NotesExport.java $S/ClippingsImport.java $S/KoLua.java $S/NotesImport.java $S/NotesPush.java $S/VocabExport.java \
        $J/NotesExportTest.java $J/ClippingsImportTest.java $J/KoLuaTest.java $J/NotesImportTest.java $J/VocabExportTest.java $J/NotesPushTest.java 2>&1 | grep -v '^Note' && fail=1
    "$JAVA" -Dfile.encoding=UTF-8 -cp $o com.veradroid.home.NotesExportTest $J/notes-snap ${1:-} || fail=1
    for t in ClippingsImportTest KoLuaTest NotesImportTest VocabExportTest NotesPushTest; do
        "$JAVA" -Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true -cp $o com.veradroid.home.$t || fail=1
    done
else
    echo "no JDK here: JVM tests skipped (run on the build host: sh tests/notes-export-test.sh)"
fi
[ $fail = 0 ] && echo "notes-export: ok"
exit $fail
