#!/bin/bash
# 语言“跟随系统”（docs/i18n.md 2.6，走查 12-23 问题 C）：宿主没有 VD_LANG 时按桌面实际用的语言（Android 的 system_locales）；
# 桌面是中文 / 看不出来 = auto，中文用户看到的和以前一样。副本、设置读取、回 Kindle 那一屏、桌面这边的还原规则一起查。三条线。
# 有 busybox 就用它的 sh 和小工具跑（Kindle 上是 BusyBox ash）。
cd "$(dirname "$0")/.." || exit 1
SHB=sh; BBP=; T=$(mktemp -d); trap 'rm -rf "$T"' EXIT; fail=0
if command -v busybox >/dev/null 2>&1 && busybox sh -c : 2>/dev/null; then SHB="busybox sh"; mkdir $T/bb; for c in sed head tail cat tr awk grep mkdir mv; do ln -s "$(command -v busybox)" $T/bb/$c; done; BBP=$T/bb:; fi
echo "用 $SHB"
F() { echo "FAIL $*"; fail=1; }
eq() { [ "$2" = "$3" ] || F "$1：要 [$3]，得到 [$2]"; }
for v in pw6 k49 legacy; do
    D=$T/$v; X=$D/sys/data/system/users/0; mkdir -p $X $D/sys/data/property $D/state $D/vd/boot; L=host/$v/boot/lib
    for f in vd_lang vd_desk_lang vd_lang_save vd_kindle_lang vd_tr; do sed -n "/^$f() {/,/^}/p" $L/common.sh; done > $D/fn.sh
    grep '^vp_pick() ' $L/progress.sh >> $D/fn.sh
    r() { PATH=$BBP$PATH SYS=$D/sys VD=$D/vd VD_LANG= VD_LANG_COPY=$D/state/lang VD_KLOCALE=$D/loc $SHB -c "set -u; . $D/fn.sh; $1" 2>&1; }
    loc() { printf '<?xml version="1.0"?>\n<settings version="1">\n  <setting id="1" name="font_scale" value="1.0" package="android" />\n  <setting id="36" name="system_locales" value="%s" package="android" />\n</settings>\n' "$1" > $X/settings_system.xml; }
    # 没设语言、桌面中文：和以前一模一样
    : > $D/sys/settings.conf
    for t in zh-CN zh-Hans-CN zh-TW zh-CN,en-US; do loc $t; eq "$v 桌面 $t" "$(r vd_lang)" auto; done
    eq "$v 中文：原因提示仍是中英两段" "$(r 'vd_tr 中 En 日')" "$(printf '中\n\nEn')"; eq "$v 中文：画面" "$(r 'vp_pick 中 En 日')" 中
    # 桌面不是中文：宿主跟着
    for c in "en-US en" "en-US,zh-CN en" "de-DE en" "ja-JP ja"; do loc "${c% *}"; eq "$v 桌面 ${c% *}" "$(r vd_lang)" "${c#* }"; done
    eq "$v 日文画面" "$(r 'vp_pick 中 En 日')" 日; eq "$v 日文提示只有日文" "$(r 'vd_tr 中 En 日')" 日
    # 整个文件一行也认得；.bak 在（Android 正写到一半）时读 .bak
    printf '<settings><setting id="3" name="a" value="x" /><setting id="4" name="system_locales" value="en-US" /><setting id="5" name="b" value="ja" /></settings>' > $X/settings_system.xml; eq "$v 单行" "$(r vd_lang)" en
    loc ja-JP; mv $X/settings_system.xml $X/settings_system.xml.bak; printf '<settings>' > $X/settings_system.xml; eq "$v .bak" "$(r vd_lang)" ja; rm $X/settings_system.xml.bak
    # 设置里没有这一项：看系统属性；都没有：看副本；副本也没有 = auto
    printf en-US > $D/sys/data/property/persist.sys.locale; eq "$v 属性" "$(r vd_lang)" en; rm $D/sys/data/property/persist.sys.locale
    eq "$v 什么都没有" "$(r vd_lang)" auto
    echo ja > $D/state/lang; rm $X/settings_system.xml; eq "$v 系统盘没挂上：副本" "$(r vd_lang)" ja; r vd_lang_save; eq "$v 看不出来时留着副本" "$(cat $D/state/lang)" ja
    for c in zh auto; do echo $c > $D/state/lang; eq "$v 副本 $c" "$(r vd_lang)" auto; done
    # 明确选过的优先；乱写的当没设
    loc en-US; echo VD_LANG=zh > $D/sys/settings.conf; eq "$v 明确中文" "$(r vd_lang)" zh; eq "$v 明确中文只显示中文" "$(r 'vd_tr 中 En 日')" 中
    r vd_lang_save; eq "$v 副本 = 明确选的" "$(cat $D/state/lang)" zh
    loc zh-CN; echo VD_LANG=ja > $D/sys/settings.conf; eq "$v 明确日文" "$(r vd_lang)" ja
    echo VD_LANG=xx > $D/sys/settings.conf; eq "$v 乱写" "$(r vd_lang)" auto; r vd_lang_save; eq "$v 副本 = 桌面中文" "$(cat $D/state/lang)" zh
    # Kindle 自己的语言（给桌面还原用）
    for c in "LANG=ja_JP.UTF-8 ja" "LANG=en_GB en" "LANG=zh_CN zh"; do echo "${c% *}" > $D/loc; eq "$v Kindle ${c% *}" "$(r vd_kindle_lang)" "${c#* }"; done
    rm $D/loc; eq "$v Kindle 读不到" "$(r vd_kindle_lang)" zh
    # 常驻进程：读设置前先清掉旧的 VD_LANG（选回“跟随系统”是删掉那一行）
    awk '/^settings_load\(\) \{/{p=1} p && /^ *VD_LANG=( |$)/{a=NR} p && /&& \. "\$SYS\/settings.conf"/{b=NR; exit} END{exit !(a>0 && b>a)}' $L/settings.sh || F "$v settings_load 没先清 VD_LANG"
    grep -q 'echo "KINDLE_LANG=' $L/settings.sh || F "$v 没发布 KINDLE_LANG"
    awk '/vd_lang_save/{a=NR} /^storage_umount/{b=NR} END{exit !(a>0 && b>a)}' host/$v/boot/stop.sh || F "$v stop.sh 要在卸系统盘之前存语言副本"
    grep -q 'vd_lang_save' $L/backup.sh || F "$v 设置发布时没存语言副本"
    # 回 Kindle 的等待画面：中文和以前逐字相同；英文 / 日文里没有中文
    { sed -n '/^fw_wait_screen() {/,/^}/p' $L/framework.sh; sed -n '/^vp_label() {/,/^}/p;/^vp_mmss() /p' $L/progress.sh; grep '^vp_pick() ' $L/progress.sh
      cat <<'X'
vd_lang() { echo "$LG"; }; t() { :; }; vp_begin() { printf '%s\n' "$1" "$3" "$4"; VP_MODE=fb; }; vp_show() { echo "$VP_HEAD"; }; vp_step() { vp_label "$1"; echo; echo "$2"; }; vp_ticker_start() { printf '%s\n' "$2" "$3"; }
FBINK=x; VD=; VP_CACHE_HIT=; fw_wait_screen
X
    } > $D/ws.sh
    grep 'vp_progress $p "' $L/progress.sh | sed 's/^ *vp_progress $p /echo /; s/ "$l2"$//' > $D/tick; { cat $D/ws.sh; echo 'e=65; exp=60'; cat $D/tick; } > $D/ws2.sh
    for l in zh auto en ja; do LG=$l $SHB $D/ws2.sh > $D/ws.$l 2>&1; done
    cat > $D/want <<'X'
正在恢复 Kindle 界面
Kindle 自己的界面要重新启动（大约一分钟）
超过 3 分钟还没回来：长按电源键约 15 秒重启 Kindle（书和设置不会丢）
请稍候
恢复 Kindle 界面
等 Kindle 的书库程序起来
Android 已经停了，正在等 Kindle 自己的界面
比平常慢：再等一会儿；超过 3 分钟就长按电源键重启 Kindle
已用 1:05 · 一般要 1:00 左右
X
    cmp -s $D/want $D/ws.zh && cmp -s $D/want $D/ws.auto || { F "$v 中文等待画面变了"; diff $D/want $D/ws.auto; }
    [ "$(wc -l < $D/ws.en)" -eq 9 ] && ! LC_ALL=C grep -q "$(printf '[\344-\351]')" $D/ws.en || { F "$v 英文等待画面夹中文"; cat $D/ws.en; }
    python3 - $D/ws.ja $D/ws.en <<'P' || fail=1
import sys,unicodedata
bad=0
ja=open(sys.argv[1],encoding='utf-8').read().splitlines(); en=open(sys.argv[2],encoding='utf-8').read().splitlines()
if len(ja)!=9: print("FAIL 日文等待画面行数",len(ja),ja); bad=1
for l in ja:
    if not any('\u3040'<=c<='\u30ff' for c in l): print("FAIL 没有假名（没翻？）:",l); bad=1
# 估宽：汉字假名 1em，拉丁 0.56em；大字标题 62px / 步骤名 60px 只有一行，页脚 26px 两行，第一行说明 36px 一行，第二行 30px 四行
w=lambda s:sum(1 if unicodedata.east_asian_width(c) in'WF' else .56 for c in s)
for t in (ja,en):
    for i,px,room in ((0,62,1072),(1,28,1072),(2,26,1144*2*.95),(4,60,832),(5,36,1072),(6,30,1072*3),(7,30,1072*3),(8,36,1072)):
        if i<len(t) and w(t[i])*px>room: print("FAIL 太长",round(w(t[i])*px),">",room,t[i]); bad=1
sys.exit(bad)
P
done
# 整屏一行字（正在安装更新 / 检查、扩大、调整存储空间 / 回到上一版 / 整理文件……）：三种语言都有，中文不变，变量放对
for v in pw6 k49 legacy; do
    D=$T/$v; { cat <<'X'
vd_lang() { echo "$LG"; }; splash() { printf '%s\n' "$1"; }; st_img_mb() { echo 2048; }; st_log() { :; }
WAS=1; TO=3072; from=1024; to=2048; vrb_from=2.0.202; vrb_to=2.0.201; vm_en=copying; vm_ja=コピー中; VM_CUR=Books; set -- 拷贝 20 100
X
      grep '^vp_pick() ' host/$v/boot/lib/progress.sh; grep '^show() ' host/$v/boot/resize.sh
      grep -hoE '(splash|show) "\$\(vp_pick .*"\)"|SG_SPLASH=\$\(vp_pick .*"\)$|show "[^"]*" "[^"]*" "[^"]*"' host/$v/boot/*.sh host/$v/boot/lib/*.sh | grep -v 'vp_pick "$1"' | sed 's/^SG_SPLASH=\$(\(.*\))$/\1; echo/' | awk '{ n = split($0, p, / ;; \*\) /); for (i = 1; i <= n; i++) print p[i] }'; } > $D/sp.sh
    for l in zh auto en ja; do LG=$l $SHB $D/sp.sh > $D/sp.$l 2>&1; done
    cmp -s $D/sp.zh $D/sp.auto || F "$v 整屏提示：没设语言时和中文不一样"
    raw=$(grep -nE 'splash "[^$]' host/$v/boot/*.sh host/$v/boot/lib/*.sh | LC_ALL=C grep "$(printf '[\344-\351]')" | grep -v '\$(vp_pick'); [ -z "$raw" ] || F "$v 整屏提示只有中文：$raw"
    python3 - $v $D/sp.zh $D/sp.en $D/sp.ja <<'P' || fail=1
import sys,re
v=sys.argv[1]; zh,en,ja=[open(p,encoding='utf-8').read().splitlines() for p in sys.argv[2:]]; bad=0
def f(m):
    global bad
    bad=1; print("FAIL",v,m)
need={'pw6':19,'k49':19,'legacy':23}[v]
if not len(zh)==len(en)==len(ja)>=need: f("行数 %d %d %d（至少 %d）"%(len(zh),len(en),len(ja),need))
for z,e,j in zip(zh,en,ja):
    if re.search('[\u3000-\u9fff\uff00-\uffef]',e): f("英文夹中文："+e)
    if not re.search('[ぁ-んァ-ン]',j) or re.search('正在|请|没有|关机|启动',j): f("日文没翻："+j)
    n=lambda s:sorted(re.findall(r'\d+(?:\.\d+)+|\d{3,}|\d/\d',s))
    if not n(z)==n(e)==n(j): f("数字对不上：%s | %s | %s"%(z,e,j))
    if '$' in z+e+j or 'not found' in z+e+j: f("变量没展开："+e)
for w in ('正在安装更新','检查存储空间','扩大存储空间','回到上一版 2.0.201','整理 Books'):
    if not any(w in z for z in zh): f("没抽到："+w)
sys.exit(bad)
P
    [ -z "$SHOW" ] || paste -d '\n' $D/sp.zh $D/sp.en $D/sp.ja
done
# 桌面这边：还原规则（JVM）、接线
J=android/packages/VeraHome/src/com/veradroid/home
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && PATH=$d:$PATH; done
if javac -version >/dev/null 2>&1; then
    mkdir $T/out; javac -encoding UTF-8 -nowarn -d $T/out $J/LangRule.java $J/I18nTable.java android/packages/VeraHome/tests-jvm/com/veradroid/home/LangRuleTest.java && java -Dfile.encoding=UTF-8 -cp $T/out com.veradroid.home.LangRuleTest android/packages/VeraHome/assets/i18n || fail=1
else echo "没有 JDK，跳过 JVM 部分"; fi
tr '\n' ' ' < $J/L.java | grep -q 'LangRule.restoreTag(Store.prefs(c, "i18n").getString("sys_before", null), *HostLink.kv(HostLink.KFB + "settings").get("KINDLE_LANG"))' || F "L.set 选回 auto 没还原系统语言"
grep -q 'Locale loc = target(c, code);' $J/L.java || F "L.set 没用 target() 算系统语言"
# 设置搜索：语言那一行进索引，结果直接打开选择框
grep -q 'if (!bs) action(list, BlocksHome.LANG_TITLE' $J/HomeActivity.java && grep -q '{ "语言", "language"' $J/HomeActivity.java && grep -q 'BlocksHome.langDialog(HomeActivity.this); return;' $J/HomeActivity.java || F "设置搜索收不到语言那一行"
# 搜索结果：名字、分类、栏目各自翻；跳转按界面上的字找（走查 2.0.202）
grep -q 'locateRow(L.t(title), 0)' $J/HomeActivity.java || F "搜索结果跳转要用译文找那一行"
grep -q 'labels\[i\] = L.t(e\[2\]) + "  ·  " + L.t(catName(Integer.parseInt(e\[0\])))' $J/HomeActivity.java || F "搜索结果列表没翻译"
grep -q 'if (!L.zh()) d = BlocksCards.dateLine();' $J/HomeActivity.java || F "经典首页日期没按语言写"
[ $fail = 0 ] && echo "lang-auto: ok"; exit $fail
