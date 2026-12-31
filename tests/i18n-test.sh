#!/bin/sh
# 多语言（docs/i18n.md）：桌面查表 I18nTable 的 JVM 测试 + 词条文件格式检查 + 上屏出口都接了 L.t + 宿主 vd_notice 按 VD_LANG 选语言。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
H=android/packages/VeraHome
J=$H/src/com/veradroid/home
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    mkdir -p $T/src/com/veradroid/home $T/out
    cp $J/I18nTable.java $H/tests-jvm/com/veradroid/home/I18nTableTest.java $T/src/com/veradroid/home/
    "$JAVAC" -encoding UTF-8 -nowarn -d $T/out $T/src/com/veradroid/home/*.java 2>&1 | grep -v '^Note'
    "$JAVA" -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.I18nTableTest $H/assets/i18n/en.txt $H/assets/i18n/ja.txt || fail=1
else echo "i18n: no JDK, JVM part skipped"; fi
# 日文启动只读一份词条（以前多读一份英文兜底，kv 上多 1 秒多）
[ "$(grep -v '^ *//' $J/L.java | grep -c 'read(')" = 2 ] || F "L.load must read one table only"
grep -q 'import android\.' $J/I18nTable.java && F "I18nTable must stay plain Java"
# 词条文件：一行一条 原文<TAB>译文，原文有中文，变量编号两边一致
for f in $H/assets/i18n/*.txt; do
    [ -f "$f" ] || continue
    python3 - "$f" <<'PY' || fail=1
import re,sys
bad=0
for n,l in enumerate(open(sys.argv[1],encoding='utf-8'),1):
    l=l.rstrip('\n')
    if not l or l.startswith('#'): continue
    p=l.split('\t')
    if len(p)!=2 or not p[0] or not p[1]: print(f"FAIL {sys.argv[1]}:{n}: need exactly one TAB"); bad=1; continue
    if sorted(set(re.findall(r'\{\d\}',p[0])))!=sorted(set(re.findall(r'\{\d\}',p[1]))): print(f"FAIL {sys.argv[1]}:{n}: placeholders differ: {l[:80]}"); bad=1
sys.exit(bad)
PY
done
# 上屏出口
grep -q 't.setText(L.t(s))' $J/Ui.java || F "Ui.text must translate"
grep -q 'b.setText(L.t(label, "按钮"))' $J/Ui.java || F "Ui.button must translate (button context)"
# “关闭”：状态值默认 Off，按钮走“按钮”语境（Close），关掉某功能的按钮走“开关”语境（Turn off）；中文不变（走查 12-23）
grep -q 'table.exactOnly(s + "#" + ctx)' $J/L.java || F "L.t(s, ctx) must look up 原文#语境"
grep -q 'negative = L.t(label, "按钮")' $J/VeraDialog.java || F "VeraDialog negative must use button context"
grep -q 'Ui.text(c, L.t(s, "按钮")' $J/Blocks.java || F "Blocks.button must use button context"
for l in en ja; do for k in '关闭' '关闭#按钮' '关闭#开关'; do grep -q "^$k	" android/packages/VeraHome/assets/i18n/$l.txt || F "$l.txt: no entry $k"; done; done
grep -q '^关闭	Off$' android/packages/VeraHome/assets/i18n/en.txt || F "en.txt: 关闭 (state) must be Off"
grep -q '^关闭#按钮	Close$' android/packages/VeraHome/assets/i18n/en.txt || F "en.txt: 关闭#按钮 must be Close"
# 英文里单字“月”“年”是拼日期用的“/”；阅读统计页的“周 / 月 / 年”按钮走“按钮”语境（走查 12-27）
grep -q '^月#按钮	Month$' android/packages/VeraHome/assets/i18n/en.txt || F "en.txt: 月#按钮 must be Month"
grep -q '^年#按钮	Year$' android/packages/VeraHome/assets/i18n/en.txt || F "en.txt: 年#按钮 must be Year"
grep -q 'L.t(msg0)' $J/VeraToast.java || F "VeraToast must translate"
grep -q 'title = L.t(s)' $J/VeraDialog.java || F "VeraDialog title must translate"
grep -q 'L.init(this)' $J/VeraApp.java || F "VeraApp must init L"
# 走查 2.0.203：这些页面自己有 set() / 直接 setText，要过词条表；带变量的先翻名字再拼
grep -q 'set(TextView v, String zh) { String t = L.t(zh)' $J/TransferActivity.java || F "TransferActivity.set must translate"
grep -q 'set(TextView t, String zh) { String s = L.t(zh)' $J/BluetoothActivity.java || F "BluetoothActivity.set must translate"
grep -q '+ L.t(Panel.QUICK_NAME\[i\])' $J/HomeActivity.java || F "quick button list: translate the name before joining"
[ "$(grep -c 'L.t(CAT_L\[i\]) + (counts' $J/StoreActivity.java)" = 2 ] || F "store tabs: translate the name before joining the count"
grep -nE 'setText\((jobMsg|hint|say|msg)\)' $J/StoreActivity.java $J/FontStoreActivity.java $J/StorageActivity.java && F "status text set without L.t"
grep -q '↔' $H/assets/i18n/en.txt $H/assets/i18n/ja.txt && F "↔ is not in the factory fonts (shows as a box)"
# 走查 2.0.204：两个商店的详情正文夹着服务器给的介绍，整段查不到 → 每句自己过 L.t / L.f，而且词条要在两份表里原样都有
LC_ALL=C.UTF-8 grep -nE 'append\(([a-z][^")]*\? )?"[^"]*[^ -~“”·…][^"]*"' $J/StoreActivity.java $J/FontStoreActivity.java && F "store detail: Chinese text appended without L.t / L.f"
grep -hoE 'L\.[tf]\((it\.cjk \? )?"[^"]*"( : "[^"]*")?' $J/StoreActivity.java $J/FontStoreActivity.java | grep -oE '"[^"]*"' | sed 's/^"//;s/"$//' | sort -u > $T/storekeys
[ "$(wc -l < $T/storekeys)" -ge 25 ] || F "store keys: extraction found too few"
for l in en ja; do
    cut -f1 $H/assets/i18n/$l.txt | sed 's/#.*//' > $T/keys.$l
    grep -vxFf $T/keys.$l $T/storekeys | sed "s/^/FAIL $l.txt misses store text: /" | grep . && fail=1
done
grep -q 'btnW = Ui.btnCol(' $J/StoreActivity.java && grep -q 'btnW = Ui.btnCol(' $J/FontStoreActivity.java || F "store list buttons: width must fit the translated label"
grep -q '^（第 {0} / {1} 批）	 (page' $H/assets/i18n/en.txt || F "en: space before (page"
grep -q 'CHANGE_CONFIGURATION' $H/AndroidManifest.xml || F "manifest: CHANGE_CONFIGURATION needed to switch Android locale"
# 宿主：vd_notice 按 VD_LANG
for v in pw6 k49 legacy; do
    c=host/$v/boot/lib/common.sh
    [ -f $c ] || continue
    grep -q '^vd_lang() {' $c || F "$c: no vd_lang"
    grep -q '^vd_tr() {' $c || F "$c: no vd_tr"
done
# vd_tr 行为（拿 pw6 的函数，假的 settings.conf / notice-ja.txt）
for v in pw6 k49 legacy; do
    c=host/$v/boot/lib/common.sh
    [ -f host/$v/boot/notice-ja.txt ] || F "host/$v/boot/notice-ja.txt missing"
    grep -q 'VD_LANG=zh|VD_LANG=en|VD_LANG=ja|VD_LANG=default' host/$v/boot/lib/settings.sh || F "host/$v settings.sh: VD_LANG not accepted from the home screen"
    grep -qE '^ *for k in .* VD_LANG( [A-Z0-9_ ]*)?; do' host/$v/boot/lib/settings.sh || F "host/$v settings.sh: VD_LANG not in the key list"
    # 每条 vd_notice 的英文都要有日文（变量拼出来的那条用第 4 个参数直接给）
    grep -h 'vd_notice "' host/$v/boot/*.sh host/$v/boot/lib/*.sh | grep -v '^ *#' | grep -o 'vd_notice "[^"]*" "[^"$]*"' | sed 's/^vd_notice "[^"]*" "//; s/"$//' | sort -u | while IFS= read -r e; do
        grep -qF "$e	" host/$v/boot/notice-ja.txt || echo "FAIL host/$v notice-ja.txt: no Japanese for: $e"
    done | grep FAIL && fail=1
done
mkdir -p $T/sys $T/vd/boot; cp host/pw6/boot/notice-ja.txt $T/vd/boot/
sed -n '/^vd_lang() {/,/^}/p;/^vd_tr() {/,/^}/p' host/pw6/boot/lib/common.sh > $T/fn.sh
tr_() { ( SYS=$T/sys; VD=$T/vd; VD_LANG=; . $T/fn.sh; vd_tr "$@" ); }
: > $T/sys/settings.conf
[ "$(tr_ 中 En)" = "中

En" ] || F "vd_tr auto should show both"
echo VD_LANG=en > $T/sys/settings.conf; [ "$(tr_ 中 En)" = "En" ] || F "vd_tr en"
echo VD_LANG=zh > $T/sys/settings.conf; [ "$(tr_ 中 En)" = "中" ] || F "vd_tr zh"
echo VD_LANG=ja > $T/sys/settings.conf; [ "$(tr_ 中 En 日)" = "日" ] || F "vd_tr ja explicit"
[ "$(tr_ 中 "VeraDroid is starting, please wait")" = "VeraDroid を起動しています。しばらくお待ちください" ] || F "vd_tr ja from notice-ja.txt"
[ "$(tr_ 中 "Something new")" = "Something new" ] || F "vd_tr ja falls back to English"
echo VD_LANG=xx > $T/sys/settings.conf; [ "$(tr_ 中 En)" = "中

En" ] || F "vd_tr bad value = auto"
# 传书网页：两份词条表格式对、键一致；Transfer 非中文时插表和 web-i18n.js
A=android/packages/VeraHome/assets
for l in en ja; do
    [ -s $A/i18n/web.$l.txt ] || F "$A/i18n/web.$l.txt missing"
    awk -F'\t' '!/^#/ && NF && NF != 2 { print "FAIL web.'$l'.txt line " NR ": " $0; bad = 1 } END { exit bad }' $A/i18n/web.$l.txt || fail=1
done
[ "$(grep -v '^#' $A/i18n/web.en.txt | cut -f1 | sort)" = "$(grep -v '^#' $A/i18n/web.ja.txt | cut -f1 | sort)" ] || F "web.en.txt / web.ja.txt key sets differ"
grep -q 'i18n/web-i18n.js' android/packages/VeraHome/src/com/veradroid/home/Transfer.java || F "Transfer.java does not inject web-i18n.js"
grep -q '<html lang="zh-CN">' $A/web.html || F "web.html lost <html lang=\"zh-CN\"> (Transfer replaces it)"
grep -q '<head>' $A/web.html || F "web.html has no <head> (Transfer inserts after it)"
# 安装器屏幕：两份 vp_tab 一致；中文原样；英文 / 日文能翻、句式套句式不卡死
B=cloud/static
[ "$(sed -n '/^# BEGIN vp_tab/,/^# END vp_tab/p' $B/bootstrap.sh)" = "$(sed -n '/^# BEGIN vp_tab/,/^# END vp_tab/p' $B/bootstrap-legacy.sh)" ] || F "vp_tab differs between bootstrap.sh and bootstrap-legacy.sh"
awk '/^# BEGIN vp_tab/{on=1;next} /^# END vp_tab/{on=0} on && !/^#/ && NF && split($0,a,"\t") != 3 { print "FAIL vp_tab line: " $0; bad=1 } END { exit bad }' $B/bootstrap.sh || fail=1
vpt=$(mktemp)
sed -n '/^vp_lang() {/,/^}/p;/^vp_tr() {/,/^}/p;/^vp_tab() {/,/^}/p' $B/bootstrap.sh > "$vpt"
r=$(VP_LANG=zh sh -c ". $vpt; vp_tr '第 3 步 / 共 7 步'")
[ "$r" = "第 3 步 / 共 7 步" ] || F "vp_tr zh changed text: $r"
r=$(VP_LANG=en sh -c ". $vpt; vp_tr '第 3 步 / 共 7 步'")
[ "$r" = "Step 3 of 7" ] || F "vp_tr en: $r"
r=$(VP_LANG=en timeout 10 sh -c ". $vpt; vp_tr '安装失败（代码 21）：空间不够做书库备份（需要约 120 MB）。什么都没有改动；请先把一些书拷到电脑上再装'" 2>&1); case "$r" in "Install failed (code 21): Not enough space"*) ;; *) F "vp_tr nested pattern: $r" ;; esac
vkd=$(mktemp -d)
for c in "ja_JP.UTF-8 ja" "en_US.UTF-8 en" "de_DE.UTF-8 en" "zh_CN.UTF-8 zh"; do
    echo "LANG=${c% *}" > "$vkd/loc"
    r=$(SYS=$vkd VD_TOP=$vkd VP_KLOCALE=$vkd/loc sh -c ". $vpt; vp_lang")
    [ "$r" = "${c#* }" ] || F "vp_lang Kindle locale ${c% *}: $r"
done
r=$(SYS=$vkd VD_TOP=$vkd VP_KLOCALE=$vkd/none sh -c ". $vpt; vp_lang"); [ "$r" = zh ] || F "vp_lang without Kindle locale: $r"
rm -rf "$vkd"
rm -f "$vpt"
# 管理工具（KUAL）：mgr_tab 格式；中文原样；英文能翻
M=host/manager/veradroid-manager.sh
awk '/^# BEGIN mgr_tab/{on=1;next} /^# END mgr_tab/{on=0} on && !/^#/ && NF && split($0,a,"\t") != 3 { print "FAIL mgr_tab line: " $0; bad=1 } END { exit bad }' $M || fail=1
mgt=$(mktemp)
sed -n '/^mgr_lang() {/,/^}/p;/^mgr_tr() {/,/^}/p;/^mgr_tab() {/,/^}/p' $M > "$mgt"
r=$(MGR_LANG=zh sh -c ". $mgt; mgr_tr 'VeraDroid 完整版管理工具'"); [ "$r" = "VeraDroid 完整版管理工具" ] || F "mgr_tr zh changed text: $r"
r=$(MGR_LANG=en sh -c ". $mgt; mgr_tr 'VeraDroid 完整版管理工具'"); case "$r" in *[!\ -~]*|'') F "mgr_tr en: $r" ;; esac
rm -f "$mgt"
# 电脑助手（tools/pc-manager）：词条表格式、两份键一致、查表能用；界面加载了 i18n.js，preload 给了词条
PC=tools/pc-manager
for l in en ja; do awk -F'\t' '!/^#/ && NF && NF != 2 { print "FAIL pc-manager '$l'.txt line " NR; bad = 1 } END { exit bad }' $PC/src/i18n/$l.txt || fail=1; done
[ "$(grep -v '^#' $PC/src/i18n/en.txt | cut -f1 | sort)" = "$(grep -v '^#' $PC/src/i18n/ja.txt | cut -f1 | sort)" ] || F "pc-manager en.txt / ja.txt key sets differ"
grep -q '<script src="i18n.js"></script>' $PC/src/ui/index.html || F "pc-manager index.html does not load i18n.js"
grep -q "sendSync('i18n:get')" $PC/src/preload.js || F "pc-manager preload does not pass the table"
if command -v node >/dev/null 2>&1; then
    node -e "const i=require('./$PC/src/i18n');const t=i.makeT(i.load('en'));if(t('我的 Kindle')!=='My Kindle'||i.makeT(i.load('zh'))('我的 Kindle')!=='我的 Kindle')process.exit(1)" || F "pc-manager makeT"
fi
# 开机诗句按语言挑（splash_pick）：zh 只出中文、en 只出英文、ja 出 poems-ja.txt、auto 全部
for v in pw6 k49 legacy; do
    [ -s host/$v/boot/poems-ja.txt ] || F "host/$v/boot/poems-ja.txt missing"
    grep -q 'poems-ja.txt' host/$v/boot/lib/splash.sh || F "host/$v splash.sh does not use poems-ja.txt"
done
mkdir -p $T/w; cp host/pw6/boot/poems.txt host/pw6/boot/poems-ja.txt $T/vd/boot/
sed -n '/^splash_pick() {/,/^}/p' host/pw6/boot/lib/splash.sh > $T/sp.sh
pick_() { ( SYS=$T/sys; VD=$T/vd; VD_LANG=; W=$T/w; POEMS=$T/vd/boot/poems.txt; . $T/fn.sh; . $T/sp.sh; i=0
    while [ $i -lt 30 ]; do splash_pick; cat $W/poem; i=$((i + 1)); done ); }
echo VD_LANG=zh > $T/sys/settings.conf; pick_ | LC_ALL=C grep -qv '[^ -~]' && F "splash zh picked an English poem"
echo VD_LANG=en > $T/sys/settings.conf; pick_ | LC_ALL=C grep -q '[^ -~]' && F "splash en picked a Chinese poem"
echo VD_LANG=ja > $T/sys/settings.conf; pick_ | grep -qvF -f $T/vd/boot/poems-ja.txt && F "splash ja picked a non-Japanese poem"
: > $T/sys/settings.conf; [ "$(pick_ | sort -u | wc -l)" -gt 10 ] || F "splash auto should pick from everything"
# 换界面语言（12-24）：先用新语言盖上提示、画出来以后才存设置改系统语言（以前改完才盖，选完约 4 秒没反应）；中间不留写死的长等待
J_=android/packages/VeraHome/src/com/veradroid/home
ld=$(sed -n '/static void langDialog(/,/^    }/p' $J_/BlocksHome.java)
printf '%s\n' "$ld" | awk '/final Runnable go = /{g=1} g&&/L\.set\(a, code\)/{s=1} s&&/LangSwitchActivity\.start\(a\)/{st=1} st&&/^                };/{e=1} e&&/RestartCover\.showLang\(a, L\.langOf\(a, code\), go\)/{ok=1} END{exit !ok}' || F "language switch: cover (new language) must be on screen before L.set"
printf '%s\n' "$ld" | grep -q '1200)' && F "language switch: fixed 1200 ms wait is back"
# 12-25：提示盖上之前、换语言途中都不读词条（kv-5136 上英文 1.2 秒、日文近 3 秒，以前读完才出提示，之后本进程和 :lang 进程又各读一遍）
sed -n '/static void set(Context c, String code)/,/^    }/p' $J_/L.java | grep -qE '(^|[^a-zA-Z.])load\(' && F "L.set loads the word table (the process is about to restart)"
for m in langOf stored; do grep "static String $m(" $J_/L.java | grep -q 'return resolve(' || F "L.$m missing"; grep "static String $m(" $J_/L.java | grep -qE 'load\(|init\(' && F "L.$m must not load the word table"; done
grep -q 'if (procName().endsWith(":lang")) return;' $J_/VeraApp.java || F ":lang process must not load the word table"
sed -n '/void run() {/,/^    }/p' $J_/LangSwitchActivity.java | grep -q 'L\.init' && F ":lang page loads the word table"
# 写在代码里的那两句要和词条里的译文一致
lw=$(sed -n '/static String\[\] langWords(/,/^    }/p' $J_/RestartCover.java)
for l in en ja; do for k in '正在切换语言…' '桌面正在重新启动，请稍候'; do
    v=$(sed -n "s/^$k	//p" android/packages/VeraHome/assets/i18n/$l.txt); [ -n "$v" ] && printf '%s\n' "$lw" | grep "\"$l\".equals" | grep -qF "\"$v\"" || F "RestartCover.langWords $l differs from $l.txt: $k"
done; done
# 等待从这一帧画完开始算，机器慢就多等
sed -n '/void afterFirstFrame(/,/^    }/p' $J_/RestartCover.java | tr -d '\n' | grep -q 'H.post(new Runnable() {.*H.postDelayed(r, Math.max(ms, Math.min(2000, ' || F "cover: wait must start after the frame is drawn and scale with how slow it was"
grep -q 'up ? 600' $J_/LangSwitchActivity.java && F "language switch: fixed 600 ms wait before home is back"
for l in en ja; do for k in '正在切换语言…' '桌面正在重新启动，请稍候'; do grep -q "^$k	" android/packages/VeraHome/assets/i18n/$l.txt || F "$l.txt missing $k"; done; done
[ $fail = 0 ] && echo "i18n: ok"
exit $fail
