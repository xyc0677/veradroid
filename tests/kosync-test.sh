#!/bin/sh
# KOReader 进度同步（R32）：自带阅读器和 KOReader 用 kosync 协议互通阅读进度。
#  1. JVM 测 KoSyncApi（有 JDK 和 org.json 源码时）：部分 MD5 和 KOReader util.partialMD5 逐字节一致（照 Lua 写的参考实现比对，
#     空 / <1KB / 1KB 边界 / >1MB / >16MB）、文件名 MD5、JSON 编解码（推送只有协议里的 5 个字段）、节流、冲突提示判断、
#     EPUB 书脊 → DocFragment、协议交互（本机 127.0.0.1 起的假 kosync 服务器：注册 / 登录 / 推 / 拉 / 401 / 402 / 5 秒超时 / 连不上）。
#     不连公网、不建真账号。org.json：ORGJSON_SRC，或自动找 $AOSP_WORK 下的 AOSP 源码。
#  2. 静态检查：默认关、密码不存明文、设置不进云备份 / 共享存储、日志不带账号、网络不在主线程、接线。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
need() { grep -qE "$2" "$1" || F "$(basename "$1"): $3"; }
nothave() { if grep -nE "$2" "$1" | grep -vE '^[0-9]+:[[:space:]]*(\*|//|/\*\*)'; then F "$(basename "$1"): $3"; fi; }

# ---- 1. JVM
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
OJ=${ORGJSON_SRC:-}
for d in /aosp/src/libcore/json/src/main/java $AOSP_WORK/src/libcore/json/src/main/java; do [ -z "$OJ" ] && [ -f $d/org/json/JSONObject.java ] && OJ=$d; done
if "$JAVAC" -version >/dev/null 2>&1 && [ -n "$OJ" ] && [ -f "$OJ/org/json/JSONObject.java" ]; then
    T=$(mktemp -d)
    "$JAVAC" -encoding UTF-8 -nowarn -d $T $OJ/org/json/*.java $S/KoSyncApi.java $S/Epub.java $S/Mobi.java $S/BookRename.java $H/tests-jvm/com/veradroid/home/KoSyncApiTest.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T com.veradroid.home.KoSyncApiTest || fail=1
    rm -rf $T
else
    echo "kosync: no JDK or org.json source (ORGJSON_SRC): JVM part skipped"
fi
grep -q '^import android\.' $S/KoSyncApi.java && F "KoSyncApi must stay plain Java (JVM test)"

# ---- 2. 隐私 / 默认
need $S/KoSync.java 'getBoolean\(K_ON, false\)' 'sync is off by default'
need $S/KoSync.java 'createDeviceProtectedStorageContext\(\)' 'settings in the app-private dir'
need $S/KoSync.java 'getSharedPreferences\("kosync"' 'own prefs file (not home / reader)'
need $S/SettingsSync.java 'FILES = \{ "home", "reader" \}' 'cloud backup list changed: re-check kosync is not in it'
for f in $S/KoSync.java $S/KoSyncApi.java $S/KoSyncActivity.java; do
    # 唯一例外：每本书的 document（哈希）存阅读器偏好，按路径做键，改名时跟着迁
    grep -nE 'Store\.prefs|/data/media|/sdcard|getExternal|Environment\.' $f | grep -vE '^[0-9]+:[[:space:]]*(\*|//)' | grep -v 'Store\.prefs(c, "reader")' && F "$(basename $f): kosync data must stay private"
    nothave $f 'Log\.[a-z]\(.*(\+ *(a|acc|account|user|u|key|pw|password|pass|s|doc|document|p|body|r)\b|getText)' 'logs must not carry account, key, document or bodies'
    nothave $f 'printStackTrace' 'no stack traces'
done
# 密码：只存 md5，不存明文
need $S/KoSync.java 'KoSyncApi\.md5Hex\(password\)' 'password hashed'
nothave $S/KoSync.java 'put[A-Za-z]*\([^)]*(password|pw)\b' 'plain password must not be stored'
nothave $S/KoSyncActivity.java 'putString' 'settings page must not store anything itself'
# 网络不在主线程
need $S/KoSync.java 'Looper\.myLooper\(\) == Looper\.getMainLooper\(\)' 'login refuses the main thread'
need $S/KoSync.java 'NET\.execute' 'pull / push on the background executor'
need $S/KoSyncApi.java 'TIMEOUT_MS = 5000' '5 s timeout'
need $S/KoSyncApi.java 'MIN_GAP_MS = 30000L' '30 s throttle'
need $S/KoSyncApi.java '"application/vnd\.koreader\.v1\+json"' 'koreader Accept header'
need $S/KoSyncApi.java 'DEFAULT_SERVER = "https://sync\.koreader\.rocks"' 'default server'
# 没网时不弹错：拉 / 推的失败只进日志
for m in pull send; do
    sed -n "/static void $m(/,/^    }/p" $S/KoSync.java | grep -q 'VeraToast\|VeraDialog' && F "KoSync.$m must fail silently"
done

# ---- 3. 接线
need $S/ReaderActivity.java 'koStart\(p\.getLong\(KO_MOVED \+ path, 0\)\);' 'reader pulls on open (compares with the last real move, not r:)'
need $S/ReaderActivity.java 'ui\.post\(koCheck\);   // 这一页定下来' 'offer after pages are ready (text)'
need $S/ReaderActivity.java 'koPush\(\);    // KOReader 进度同步' 'push after the page settles'
need $S/ReaderActivity.java 'Intent\.ACTION_SCREEN_OFF' 'push on screen off'
need $S/ReaderActivity.java 'if \(!koReady \|\| koAsking\) return;' 'no push before the pulled progress was handled'
need $S/ReaderActivity.java 'KOReader 上读到了 \{0\}%（\{1\}），跳过去？' 'ask, never jump silently'
need $S/ReaderActivity.java 'KoSyncActivity\.open\(ReaderActivity\.this\)' 'reader settings entry'
need $S/KoSync.java 'rp\.getString\(KoSyncApi\.docKey\(m, path\)' 'stored document reused'
need $S/HomeActivity.java 'KoSync\.byFilename\(this\) \? "\\n\\n" \+ L\.t\("KOReader 那边按文件名认书，改名后它会当成另一本"\)' 'rename dialog warns about filename matching'
need $S/BlocksSettings.java 'KoSyncActivity\.open\(a\)' 'home settings entry'
need $H/AndroidManifest.xml 'android:name="\.KoSyncActivity"' 'manifest'
for l in en ja; do
    grep -q '^KOReader 进度同步	' $H/assets/i18n/$l.txt || F "$l.txt: kosync strings missing"
    grep -q '^KOReader 上读到了 {0}%（{1}），跳过去？	' $H/assets/i18n/$l.txt || F "$l.txt: offer prompt missing"
done

# ---- #677：落后的进度不盖掉对方靠前的进度
# 1. 没问到服务器（没网 / 超时 / 出错）不当成“服务器上没有记录”：不置 koReady、不推，下次要推时再拉（一分钟最多一次）
need $S/KoSync.java 'interface Pulled \{ void done\(String document, KoSyncApi\.Progress remote, boolean failed\); \}' 'Pulled must tell a failed pull from "no record"'
need $S/KoSync.java 'r = KoSyncApi\.pull\(KoSyncApi\.HTTP, account\(app\), doc\); failed = false;' 'failed must only be cleared after the server answered'
T2=$(mktemp); sed -n '/^    private void koPull() {/,/^    }/p' $S/ReaderActivity.java > "$T2"
grep -q 'if (failed) { koPullFailed = true; return; }' "$T2" || F "ReaderActivity: a failed pull must not fall through to koReady / koPush"
[ "$(grep -n 'if (failed)' "$T2" | head -1 | cut -d: -f1)" -lt "$(grep -n 'koReady = true' "$T2" | head -1 | cut -d: -f1)" ] 2>/dev/null || F "ReaderActivity: the failed check must come before koReady = true"
sed -n '/^    private void koPush() {/,/^    }/p' $S/ReaderActivity.java > "$T2"
grep -q 'koPullFailed && !koAsking && android.os.SystemClock.elapsedRealtime() - koPullAt >= 60000L) { koPull(); return; }' "$T2" || F "ReaderActivity: koPush must retry a failed pull (at most once a minute) instead of pushing"
# 2. 对方（别的设备）更靠前：追上以前不自动上传；选“跳过去”以后清掉
grep -q 'if (!KoSyncApi.mayPush(koHold, (Double) h\[1\])) return;' "$T2" || F "ReaderActivity: koPush must not push while behind the other device"
# 2b. 等待要每次按拉到的记录重算（跳过去以后按返回退回落后的位置，照样不传），不能在推之前清成 0
grep -q 'koHold = KoSyncApi.holdUntil(koRemote, KoSync.deviceId(this), (Double) h\[1\]);' "$T2" || F "ReaderActivity: koPush must recompute the hold from the pulled record every time"
[ "$(grep -n 'koHold = KoSyncApi.holdUntil(koRemote' "$T2" | head -1 | cut -d: -f1)" -lt "$(grep -n 'KoSyncApi.mayPush(koHold' "$T2" | head -1 | cut -d: -f1)" ] 2>/dev/null || F "ReaderActivity: the hold is recomputed before it is checked"
grep -q 'koHold = 0;' "$T2" && F "ReaderActivity: koPush must not clear the hold (going back after a jump would upload the old position)"
need $S/ReaderActivity.java 'koHold = KoSyncApi\.holdUntil\(r, KoSync\.deviceId\(this\), local\);' 'koMaybeOffer must set the hold from the pulled record'
need $S/ReaderActivity.java 'koJump\(r\); koHold = 0; koDone\(\);' 'jumping to the remote position must clear the hold'
# 2c. 同步“跳过去”不绑返回键：按返回是退出这本书，不是退回跳之前的位置（走查 12-27：再打开时把落后的位置传了上去）
sed -n '/^    private void koJump(KoSyncApi.Progress r) {/,/^    }/p' $S/ReaderActivity.java > "$T2"
grep -q '        jump(to, true);' "$T2" || F "ReaderActivity: koJump must use the sync jump (not bound to the back key)"
need $S/ReaderActivity.java 'if \(sync\) jumpHistory\.recordSyncJump\(from, page,' 'jump(to, true) must record a sync jump'
need $S/ReaderActivity.java 'if \(jumpHistory\.backKey\(\) && !chromeVisible\) \{ goBack\(\); return; \}' 'the back key must ask backKey(), not hasChip()'
nothave $S/ReaderActivity.java 'if \(jumpHistory\.hasChip\(\) && !chromeVisible\) \{ goBack\(\)' 'the back key must not go back just because a chip is showing'
# 3. 两个手动按钮（#677 / #696）：开着同步时菜单里有；手动上传不看“对方更靠前”和节流，传完清掉等待并说结果；
#    手动拉取没连上只提示、不改状态，位置不一样要问、不静默跳
need $S/ReaderActivity.java 'Blocks\.button\(this, "上传本书进度", false' 'the reader menu needs the manual upload button'
need $S/ReaderActivity.java 'Blocks\.button\(this, "拉取最新进度", false' 'the reader menu needs the manual pull button'
need $S/ReaderActivity.java 'items\.add\("上传本书进度"\); acts\.add\(new Runnable\(\) \{ @Override public void run\(\) \{ koManualPush\(\); \} \}\);' 'the classic menu needs the manual upload entry too'
need $S/ReaderActivity.java 'items\.add\("拉取最新进度"\); acts\.add\(new Runnable\(\) \{ @Override public void run\(\) \{ koManualPull\(\); \} \}\);' 'the classic menu needs the manual pull entry too'
sed -n '/^    private void koManualPush() {/,/^    }/p' $S/ReaderActivity.java > "$T2"
grep -q 'KoSync.pushNow(this, path, (String) h\[0\], (Double) h\[1\]' "$T2" || F "ReaderActivity: koManualPush must push through KoSync.pushNow"
grep -q 'mayPush' "$T2" && F "ReaderActivity: a manual upload must not be held back by the other device being ahead"
grep -q 'if (why != null) { VeraToast.show' "$T2" || F "ReaderActivity: a failed manual upload must tell the reader"
grep -q 'koRemote = null; koHold = 0; koPullFailed = false; koReady = true;' "$T2" || F "ReaderActivity: after a manual upload the server record is ours: no more hold"
sed -n '/^    private void koManualPull() {/,/^    }/p' $S/ReaderActivity.java > "$T2"
[ "$(grep -n 'if (failed)' "$T2" | head -1 | cut -d: -f1)" -lt "$(grep -n 'koDoc = doc' "$T2" | head -1 | cut -d: -f1)" ] 2>/dev/null || F "ReaderActivity: a failed manual pull must return before touching the sync state"
grep -q 'positive("跳过去", new Runnable() { @Override public void run() { koJump(r); koHold = 0;' "$T2" || F "ReaderActivity: manual pull jumps only after the reader says so"
grep -q 'if (KoSyncApi.samePlace(r.percentage, local))' "$T2" || F "ReaderActivity: manual pull must not ask when both are at the same place"
sed -n '/^    static void pushNow(/,/^    }/p' $S/KoSync.java > "$T2"
grep -q 'THROTTLE.delay' "$T2" && F "KoSync.pushNow must not be throttled"
grep -q 'synchronized (KoSync.class) { pending = null; pendingCtx = null; }' "$T2" || F "KoSync.pushNow must drop the queued (older) push"
grep -q 'KoSyncApi.push(KoSyncApi.HTTP, account(app), p);' "$T2" && grep -q 'THROTTLE.pushed(KoSyncApi.sig(p));' "$T2" || F "KoSync.pushNow must push and remember what was pushed"
grep -q 'else if (wifiOff()) why = ' "$T2" || F "KoSync.pushNow must say so when Wi-Fi is off"
rm -f "$T2"

[ $fail = 0 ] && echo "kosync: ok"
exit $fail
