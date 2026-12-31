#!/bin/sh
# 书架封面与换图标（feat/cover）：静态检查 + tests-jvm/CoverPickTest（有 JDK 时；build host 上有）。
# 可选参数：放着 calibre 转好的 imgtest*.mobi / *.azw3 的目录（tests/reader/gen_img_books.py 生成），顺便测 MOBI 的 EXTH 201 封面。
cd "$(dirname "$0")/.." || exit 2
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
fail=0
need()   { grep -qE "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
forbid() { grep -qE "$2" "$1" && { echo "FAIL $(basename "$1"): $3"; fail=1; } || true; }
forbid "$S/CoverPick.java" 'import android\.' 'CoverPick.java must stay plain Java (tests-jvm)'
forbid "$S/CoverLru.java" 'import android\.' 'CoverLru.java must stay plain Java (tests-jvm)'
need   "$S/Books.java" 'CoverPick\.embedded\(f\)' 'thumbnails take the embedded cover from CoverPick'
need   "$S/Lib.java" 'new CoverLru<Bitmap>' 'memory cover cache is limited by bytes'
need   "$S/Lib.java" 'CoverPick\.memBudget\(' 'cache budget follows the screen / low-RAM'
need   "$S/Lib.java" 'Covers\.file\(c, b\.path\)' 'user covers win over the generated thumbnail'
need   "$S/Lib.java" 'Covers\.forget\(c, b\.path\)' 'deleting a book deletes its own cover'
need   "$S/BlocksFiles.java" 'Covers\.move\(c, oldPath, newPath\)' 'renamed / moved books keep their own cover'
need   "$S/BlocksFiles.java" 'Covers\.moveDir\(c, oldPrefix, newPrefix\)' 'moved folders keep their books'"'"' covers'
need   "$S/Covers.java" 'Store\.data\("covers-own"\)' 'own covers live in .vdhome/state, not in the cache'
need   "$S/HomeActivity.java" '"更换封面…"' 'book menu: change cover'
need   "$S/HomeActivity.java" '"用书里第一张插图"' 'cover from the first illustration'
need   "$S/WebAdmin.java" '"/api/fs/cover"' 'web: upload a cover'
need   "$H/assets/web.html" "'上传封面'" 'web file menu: upload cover'
need   "$S/LibraryPage.java" 'ShelfRows\.pick\(a, "lib"' 'classic library: grid / cover list / text list'
need   "$S/BlocksHome.java" 'ShelfRows\.pick\(a, "blocks_lib"' 'blocks all books: grid / cover list / text list'
need   "$S/BlocksFiles.java" 'ShelfRows\.pick\(a, "blocks_recent"' 'blocks recent: cover list / text list'
need   "$S/HomeActivity.java" 'IconPick\.menu\(HomeActivity\.this, pkg' 'app icons: built-in set / picture / default'
need   "$S/HomeActivity.java" 'tileMenu\(IconPick\.TILE_STORE' 'store tile icon can be changed (classic)'
need   "$S/HomeActivity.java" 'tileMenu\(IconPick\.TILE_STATS' 'stats tile icon can be changed'
need   "$S/BlocksHome.java" 'a\.tileMenu\(IconPick\.TILE_STORE' 'store tile icon can be changed (blocks)'
n=$(sed -n '/static final Icons.Kind\[\] KINDS/,/};/p' $S/IconPick.java | grep -o 'Icons\.Kind\.[A-Z_]*' | grep -v 'Icons.Kind\[\]' | wc -l | tr -d ' ')
[ "$n" -ge 24 ] || { echo "FAIL IconPick.java: only $n built-in icons (want 24)"; fail=1; }
for l in en ja; do
    for k in '更换封面…' '从图片选…' '用书里第一张插图' '恢复默认封面' '封面已更换' '书架显示' '封面网格' '封面列表' '纯文字列表' '内置图标…' '恢复默认图标' '更换图标：{0}'; do
        cut -f1 $H/assets/i18n/$l.txt | grep -qxF -- "$k" || { echo "FAIL $l.txt: no entry for $k"; fail=1; }
    done
done
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    o=$(mktemp -d); trap 'rm -rf "$o"' EXIT
    "$JAVAC" -encoding UTF-8 -nowarn -d $o $S/Epub.java $S/Mobi.java $S/CoverPick.java $S/CoverLru.java $H/tests-jvm/com/veradroid/home/CoverPickTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $o com.veradroid.home.CoverPickTest "$@" || fail=1
else
    echo "no JDK here: JVM part skipped"
fi
[ $fail = 0 ] && echo "cover: ok"
exit $fail
