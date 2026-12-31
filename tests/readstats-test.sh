#!/bin/sh
# 阅读统计（批 B，docs/reader-roadmap.md）：按书按日记录、速度 / 预计时间、跨日 / 时区、发呆过滤、老数据迁移、导出、导入 KOReader statistics.sqlite3。
#  1. 纯 Java 的 ReadStats / KoStatsImport 在 JVM 上测（tests-jvm/ReadStatsTest、KoStatsImportTest）；
#  2. 有 sqlite3 命令行时自造一个 KOReader 结构的小库（book + page_stat_data），导出成行喂给解析层；
#  3. 静态检查：纯 Java 两个类不碰 Android、Journal.addBook 接到 ReadStore、旧数据只读迁移、新页面注册了、无动画、新文字有 en / ja。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
J=$H/src/com/veradroid/home
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    mkdir -p $T/out
    "$JAVAC" -encoding UTF-8 -nowarn -d $T/out $J/ReadStats.java $J/KoStatsImport.java \
        $H/tests-jvm/com/veradroid/home/ReadStatsTest.java $H/tests-jvm/com/veradroid/home/KoStatsImportTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.ReadStatsTest | grep -v '^ok ' || true
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.ReadStatsTest >/dev/null || F "ReadStatsTest"
    DUMP=
    if command -v sqlite3 >/dev/null 2>&1; then
        # KOReader statistics.koplugin 的表结构（数据库版本 20221111），两本书三行逐页记录；时间是上海 2026-12-18 10:00 起
        t0=1797559200
        sqlite3 $T/statistics.sqlite3 <<SQL || F "sqlite3 fixture"
CREATE TABLE book (id integer PRIMARY KEY autoincrement, title text, authors text, notes integer, last_open integer, highlights integer,
  pages integer, series text, language text, md5 text, total_read_time integer, total_read_pages integer);
CREATE TABLE page_stat_data (id_book integer, page integer NOT NULL DEFAULT 0, start_time integer NOT NULL DEFAULT 0,
  duration integer NOT NULL DEFAULT 0, total_pages integer NOT NULL DEFAULT 0, UNIQUE (id_book, page, start_time), FOREIGN KEY(id_book) REFERENCES book(id));
INSERT INTO book VALUES (1, 'Dune', 'Frank Herbert', 0, $t0, 0, 400, '', 'en', '0123456789abcdef0123456789abcdef', 150, 2);
INSERT INTO book VALUES (2, '三体', '刘慈欣', 0, $t0, 0, 300, '', 'zh', 'fedcba9876543210fedcba9876543210', 20, 1);
INSERT INTO page_stat_data VALUES (1, 1, $t0, 100, 400);
INSERT INTO page_stat_data VALUES (1, 2, $((t0 + 100)), 50, 400);
INSERT INTO page_stat_data VALUES (2, 1, $((t0 + 200)), 20, 300);
SQL
        # 和 ReadStore.importKoreader 里的两条查询一样
        sqlite3 -separator '|' $T/statistics.sqlite3 "SELECT 'BOOK', id, title, authors, md5, total_read_time, total_read_pages FROM book" > $T/dump.txt
        sqlite3 -separator '|' $T/statistics.sqlite3 "SELECT 'PAGE', id_book, page, start_time, duration FROM page_stat_data ORDER BY id_book, start_time" >> $T/dump.txt
        DUMP=$T/dump.txt
    else echo "readstats: no sqlite3, fixture part skipped"; fi
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.KoStatsImportTest $DUMP | grep -v '^ok ' || true
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.KoStatsImportTest $DUMP >/dev/null || F "KoStatsImportTest"
else echo "readstats: no JDK, JVM part skipped"; fi

for c in ReadStats KoStatsImport; do grep -q 'import android\.' $J/$c.java && F "$c must stay plain Java"; done
grep -q 'SELECT \* FROM book' $J/ReadStore.java && grep -q 'SELECT id_book, page, start_time, duration FROM page_stat_data ORDER BY id_book, start_time' $J/ReadStore.java || F "ReadStore must query KOReader's two tables like the test fixture"
grep -q 'OPEN_READWRITE' $J/ReadStore.java && grep -q 'copy(src, db)' $J/ReadStore.java || F "KOReader db is copied to cache before opening (never written in place)"
# 记录：Journal.addBook 先写 ReadStore（迁移在第一次写之前做，不会重复算），旧的 Journal / Stats 键不改
ab=$(sed -n '/static void addBook(Context c, String path/,/^    }/p' $J/Journal.java)
echo "$ab" | grep -q 'ReadStore.add(' || F "Journal.addBook must feed ReadStore"
echo "$ab" | grep -n 'ReadStore.add(\|addBookTotals(' | head -1 | grep -q 'ReadStore.add' || F "ReadStore.add must run before the journal totals change (migration order)"
mo=$(sed -n '/private static void migrateOnce/,/^    }/p' $J/ReadStore.java)
echo "$mo" | grep -q 'rs.mig' || F "migration must be done once"
echo "$mo" | grep -q '\.remove(\|\.clear()' && F "migration must not delete old data"
grep -q 'ReadStore.koMinutes(c, d)' $J/Journal.java || F "imported KOReader minutes must count in the calendar / streak"
grep -q 'ReadStore.forget(c, keys)' $J/Journal.java || F "forgetting a book must drop its per-day records too"
grep -q '"hy." + now0.get(Calendar.YEAR)' $J/Journal.java || F "per-year hour distribution for the yearly report"
grep -q 'ReadStore.checkDayGoal' $J/Journal.java && grep -q 'ReadStore.checkYearGoal' $J/Journal.java || F "goal notices"
# 给 C 批（页眉页脚）的查询入口
grep -q 'static ReadStats.Estimate estimate(Context c, String path, String title, int page, int total, int chapterPagesLeft' $J/ReadStore.java || F "ReadStore.estimate for the reader bars"
grep -q 'static ReadStats.Tracker tracker(Context c' $J/ReadStore.java && grep -q 'static void record(Context c, String path, String title, ReadStats.Tracker t)' $J/ReadStore.java || F "tracker / record entry for the reader"
# 页面
grep -q 'android:name=".ReadStatsActivity"' $H/AndroidManifest.xml || F "ReadStatsActivity not in manifest"
grep -q 'ReadStatsActivity.open(this, e.key)' $J/JournalActivity.java || F "按书: tap opens the per-book statistics"
grep -q 'ReadStatsActivity.open(StatsActivity.this, null)' $J/StatsActivity.java || F "使用统计 links to 阅读统计"
grep -q 'new [A-Za-z]*Animation\|animate()\|ValueAnimator' $J/ReadStatsActivity.java && F "no animations on e-ink"
grep -q 'Color.GRAY\|Color.LTGRAY\|Color.DKGRAY\|0xFF[0-9A-Fa-f]\{6\}' $J/ReadStatsActivity.java && F "charts must be pure black / white"
# 新文字的 en / ja（追加在文件末尾）
for s in '图表' '年报' '合计 {0} · 日均 {1} · 读了 {2} 天' '导入 KOReader 统计' '今天读满 {0} 分钟，每日阅读目标达成' '{0} 年度阅读报告' '预计还要' '字/分钟'; do
    for l in en ja; do grep -qF "$s	" $H/assets/i18n/$l.txt || F "$l.txt: no entry for $s"; done
done
[ $fail = 0 ] && echo "readstats: ok"
exit $fail
