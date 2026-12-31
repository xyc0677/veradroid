#!/bin/sh
# 微信读书（R28，反馈 #400）：VeraHome 用官方开放接口在首页显示“微信读书”卡片、阅读小票上加一行。
#  1. JVM 测 WeReadApi（有 JDK 和 org.json 源码时）：按文档字段拼的回包解析、5 个接口的白名单、错误码 -2010 / -2012、
#     刷新流程（请求平铺、skill_version、Bearer、Key 不进请求体和缓存）、Key 文件 600 / 目录 700、断开后删干净。
#     org.json：Android 自带，JVM 上用 AOSP 的源码（libcore/json），路径用 ORGJSON_SRC 指定，或者自动找 $AOSP_WORK 下的。
#  2. 隐私（静态检查）：Key 只在 VeraHome 私有目录（user_de），不进 /data/media（卸载时 media-keep 会搬到 Kindle 存储）、
#     不进 home / reader 偏好（设置云备份）、不进诊断包（宿主 diag_save）、不进屏保“今日卡片”的图；日志不打印 Key / 请求头。
#  3. 网络请求不在主线程；首页卡片、管理网页、小票都接上了。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
need() { grep -qE "$2" "$1" || F "$(basename "$1"): $3"; }
# 不算注释行（行首 * 或 //）
nothave() { if grep -nE "$2" "$1" | grep -vE '^[0-9]+:[[:space:]]*(\*|//|/\*\*)'; then F "$(basename "$1"): $3"; fi; }

# ---- 1. JVM
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
OJ=${ORGJSON_SRC:-}
for d in /aosp/src/libcore/json/src/main/java $AOSP_WORK/src/libcore/json/src/main/java; do [ -z "$OJ" ] && [ -f $d/org/json/JSONObject.java ] && OJ=$d; done
if "$JAVAC" -version >/dev/null 2>&1 && [ -n "$OJ" ] && [ -f "$OJ/org/json/JSONObject.java" ]; then
    T=$(mktemp -d)
    "$JAVAC" -encoding UTF-8 -nowarn -d $T $OJ/org/json/*.java $S/WeReadApi.java $H/tests-jvm/com/veradroid/home/WeReadApiTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.WeReadApiTest || fail=1
    # R58（#457）：卡片数据层——按天柱子、今日、本月、封面白名单、缺数据降级、底部一行各宽度 / 中英日不截断
    "$JAVAC" -encoding UTF-8 -nowarn -d $T $H/src/com/veradroid/home/I18nTable.java $H/tests-jvm/com/veradroid/home/WeReadCardTest.java -cp $T 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.WeReadCardTest $H/assets/i18n || fail=1
    # #717：近 12 个月历史（按月取、只补缺的、断网接着补、服务器没认月份不当成没读）
    "$JAVAC" -encoding UTF-8 -nowarn -d $T $S/ReadStats.java $S/WeReadHist.java $H/tests-jvm/com/veradroid/home/WeReadHistTest.java -cp $T 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.WeReadHistTest || fail=1
    rm -rf $T
else
    echo "weread: no JDK or org.json source (ORGJSON_SRC): JVM part skipped"
fi
grep -q '^import android\.' $S/WeReadApi.java && F "WeReadApi must stay plain Java (JVM test)"

# ---- 2. 隐私
need $S/WeRead.java 'createDeviceProtectedStorageContext\(\)' 'key dir must be the app-private user_de dir'
need $S/WeRead.java 'new File\(d\.getFilesDir\(\), "weread"\)' 'key dir = files/weread'
for f in $S/WeRead.java $S/WeReadApi.java $S/WeReadHist.java; do
    nothave $f 'Store\.prefs|getSharedPreferences|/data/media|/sdcard|/mnt/|getExternal|Environment\.|Store\.(file|DIR|cache)' 'weread data must stay in the private dir, not prefs (cloud backup) / shared storage'
    # 日志：只写结果和错误码
    nothave $f 'Log\.[a-z]\(.*(\+ *(key|k|raw|h|headers|body|b|o|r|next|cache|d)\b|Authorization|hint\()' 'logs must not contain the key, headers or responses'
    nothave $f 'printStackTrace' 'no stack traces (may carry request details)'
done
need $S/WeReadApi.java 'setReadable\(false, false\)' 'files owner-only'
# 设置云备份只备份 home / reader 两份偏好
need $S/SettingsSync.java 'FILES = \{ "home", "reader" \}' 'cloud backup file list changed: re-check that no weread data is in it'
# 诊断包（三条线的 diag_save）不收应用数据目录
for v in pw6 k49 legacy; do
    w=host/$v/boot/lib/watchdog.sh
    [ -f $w ] || continue
    sed -n '/^diag_save() {/,/^}/p' $w > /tmp/vd-wr-diag.$$
    grep -q . /tmp/vd-wr-diag.$$ || F "$w: no diag_save"
    # VeraHome 自己的启动耗时记录 files/timing.log 不是阅读数据，可以收
    if grep -v 'com.veradroid.home/files/timing.log' /tmp/vd-wr-diag.$$ | grep -nE 'data/(data|user_de|user)|\.vdhome|files/weread|media/0["/ ]*\*|cp -a "?\$SYS/data"? '; then F "$w: diagnostics would collect app data"; fi
    rm -f /tmp/vd-wr-diag.$$
    # 卸载时留给用户的 media-keep 只搬 data/media（Key 不在那里）
    u=host/$v/boot/uninstall.sh
    [ -f $u ] && grep -E 'KEEP' $u | grep -qE 'data/(data|user_de|user/)' && F "$u: media-keep must not take app data"
done
# 屏保“今日卡片”画到 /sdcard 上：不放微信读书卡片（划线只在本机屏幕上显示）
sed -n '/void renderToday()/,/^    }/p' $S/BlocksHome.java | grep -q 'weread\|WeRead' && F "renderToday must not draw the weread card"
# 管理网页只给 Key 的前后几位
sed -n '/static JSONObject status(/,/^    }/p' $S/WeRead.java | grep -qE 'put\("key"|put\("hint", key\)' && F "status must not return the key"
need $S/WeRead.java 'o\.put\("hint", WeReadApi\.hint\(key\)\)' 'status returns only the hint'
# 网页文件管理 / FileProvider 照旧挡隐藏和私有目录
need $S/WebAdmin.java 'seg\.startsWith\("\."\)' 'file manager still blocks hidden segments'

# ---- 3. 接线
need $S/WeReadApi.java '"https://i\.weread\.qq\.com/api/agent/gateway"' 'gateway url'
need $S/WeReadApi.java 'SKILL_VERSION = "1\.0\.7"' 'skill_version'
need $S/WeReadApi.java 'ec == -2010 \|\| ec == -2012' 'auth error codes'
need $S/WeRead.java 'Looper\.myLooper\(\) == Looper\.getMainLooper\(\)' 'refuse network on the main thread'
need $S/WeRead.java 'new Thread\(' 'background refresh thread'
need $S/BlocksHome.java 'WeRead\.maybeRefresh\(a\)' 'home triggers refresh'
need $S/BlocksHome.java 'if \(!WeRead\.configured\(a\)\) return null;' 'no card without a key'
need $S/BlocksHome.java 'WeRead\.CARD_ID\.equals\(id\)\) return wereadCard\(\)' 'card wired'
need $S/BlocksCards.java '"weread" \}' 'card id listed'
need $S/WebAdmin.java 'p\.equals\("/api/weread"\)' 'admin status endpoint'
need $S/WebAdmin.java 'p\.startsWith\("/api/weread/"\)' 'admin post endpoints'
need $H/assets/web.html 'id="s-weread"' 'admin page section'
need $H/assets/web.html "\\['weread','微信读书','book'\\]" 'admin nav entry'
need $H/assets/web.html 'weread\.qq\.com/r/weread-skills' 'how to get the key'
need $S/ReceiptActivity.java 'WeRead\.weekHours\(this\)' 'receipt line'
need $S/TicketArt.java 'w\.weread = WeRead\.weekHours\(c\)' 'week ticket line'
need $S/ReceiptActivity.java '小时（来自微信读书）' 'receipt wording'
# 小票：微信读书单独一行，不加进本机统计
grep -n 'weekHours' $S/Stats.java $S/Journal.java 2>/dev/null && F "weread time must not be added to local stats"
for l in en ja; do grep -q '^微信读书本周	' $H/assets/i18n/$l.txt || F "$l.txt: weread strings missing"; grep -q '^保存并测试	' $H/assets/i18n/web.$l.txt || F "web.$l.txt: weread strings missing"; done

# ---- 4. R58（#457）首页卡片重画
B=$S/BlocksHome.java
grep -q '"本周 · 比上周日均 "' $B && F "BlocksHome: the old single-line \"本周 · 比上周日均 +N%\" tile label is back (it got cut to \"+4°\")"
need $B 'WeReadApi\.statsVariants\(' 'card bottom line must use the width-picked variants'
need $B 'new WeReadViews\.FitText\(' 'card bottom line uses FitText'
need $B 'new WeReadViews\.WeekBars\(' 'card shows the 7-day bars'
need $B 'WeRead\.cover\(a\)' 'card shows the cover thumbnail'
nothave $S/WeReadViews.java 'setEllipsize|TruncateAt' 'FitText must never ellipsize'
nothave $S/WeReadViews.java 'postInvalidateDelayed|ValueAnimator|ObjectAnimator|Handler' 'no animation / timed redraw on e-ink'
need $S/WeRead.java 'MemClass\.lowRam\(c\) \? COVER_W_LOW : COVER_W' 'low-RAM devices store a smaller cover'
need $S/WeReadApi.java 'REFRESH_MS = 6 \* 3600 \* 1000L' 'refresh interval must stay 6 h'
# 封面下载不带 Key / 请求头
sed -n '/private static byte\[\] fetchCover/,/^    }/p' $S/WeRead.java > /tmp/vd-wr-cv.$$
grep -qE 'setRequestProperty|Authorization|key' /tmp/vd-wr-cv.$$ && F "cover download must not send the key or headers"
grep -q 'coverUrlOk' /tmp/vd-wr-cv.$$ || F "cover download must check coverUrlOk"
rm -f /tmp/vd-wr-cv.$$

# 方块首页：卡片上的长按都归首页卡片的通用菜单（attachLong 会盖掉卡片自己接的长按，走查 12-27：选择框打不开），
# 所以“卡片上的那句话…”要在 cardMenu 里，卡片本身不再另接长按
need $S/BlocksHome.java 'if \(WeRead\.CARD_ID\.equals\(id\) && WeRead\.configured\(a\)\) \{ labels\.add\(0, "卡片上的那句话…"\); acts\.add\(0, 7\); \}' 'the card menu needs the quote entry for the WeRead card'
need $S/BlocksHome.java 'if \(act == 7\) \{ WeReadViews\.quoteDialog\(a\); return; \}' 'the quote entry must open the quote dialog'
nothave $S/BlocksHome.java 'box\.setOnLongClickListener' 'the WeRead card must not attach its own long click (it gets replaced by the card menu)'
need $S/WeReadViews.java 'card\.setOnLongClickListener' 'the classic card opens the quote dialog on long press'
[ $fail = 0 ] && echo "weread: ok"
exit $fail
