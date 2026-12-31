#!/bin/sh
# 走查 12-23 报的几处界面问题（都在 VeraHome）：
#  划词查词 / 加生词本的提示被 finish() 一起撤掉；在其他页签按主页回不到首页；子设置页返回名漏翻；Mac 的 ._xxx.ifo 被当成词典
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
D=android/packages/VeraHome/src/com/veradroid/home
! grep -q 'VeraToast.show(ProcessTextActivity.this' $D/ProcessTextActivity.java && [ "$(grep -c 'VeraToast.show(getApplicationContext(), ' $D/ProcessTextActivity.java)" = 2 ] && ok "look-up toasts no longer die with the activity" || bad "toast still tied to the finishing activity"
grep -q 'private boolean started;' $D/HomeActivity.java && grep -q '        started = true;' $D/HomeActivity.java && grep -q '        started = false;' $D/HomeActivity.java && ok "home tracks whether it is on screen" || bad "no started flag"
[ "$(sed -n '/protected void onNewIntent(Intent i) {/,/^    }/p' $D/HomeActivity.java | grep -c '(resumed || started) &&')" = 2 ] && ok "home key on another tab goes back to the first tab" || bad "onNewIntent still needs resumed"
grep -q 'String n = L.t(backName());' $D/BlocksHome.java && ok "back label translated" || bad "back label not translated"
grep -q '!f.getName().startsWith(".") && f.getName().toLowerCase(Locale.US).endsWith(".ifo")' $D/Dict.java && ok "dot files are not dictionaries" || bad "._x.ifo still counted"
grep -q 'if (!f.isFile() || n.startsWith("."))' $D/Dict.java && ok "dot files ignored in the missing-file hint" || bad "hint still lists dot files"
# 阅读器“显示”页的刷新档位和下拉面板一致：阅读器有单独档位时显示 / 修改它自己的
grep -q 'AppProf.smoothOf(AppProf.cachedTable(), AppProf.READER)' $D/ReaderActivity.java && grep -q 'own ? "刷新档位（本阅读器）" : "刷新档位（全局）"' $D/ReaderActivity.java && ok "reader shows its own refresh level when it has one" || bad "reader still shows the global level only"
grep -q 'AppProf.save(AppProf.READER, AppProf.withSmooth(' $D/ReaderActivity.java && grep -q 'if (!own) { HostLink.settings("KFB_SMOOTH="' $D/ReaderActivity.java && ok "and changes that one (global only when it has none)" || bad "reader writes the wrong setting"
T=$(mktemp -d)
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    { echo 'import java.util.*; public class AP {'
      sed -n '/^    static Map<String, String> parse(String spec) {/,/^    }/p;/^    static String withSmooth(String spec, int val) {/,/^    }/p' $D/AppProf.java
      cat <<'J'
    static void eq(String n, String got, String want) { if (!got.equals(want)) { System.out.println("FAIL " + n + ": got [" + got + "] want [" + want + "]"); System.exit(1); } }
    public static void main(String[] a) {
        eq("replace", withSmooth("KFB_SMOOTH=3;KFB_FLASH=8", 1), "KFB_SMOOTH=1;KFB_FLASH=8");
        eq("add", withSmooth("KFB_FLASH=8", 2), "KFB_FLASH=8;KFB_SMOOTH=2");
        eq("drops what the level decides", withSmooth("KFB_SMOOTH=3;KFB_MODE=2;KFB_CLEAN=240;KFB_PACE=1;KFB_SCROLLDU=0;KFB_SCROLLWFM=0;KFB_DARKEN=1", 0), "KFB_SMOOTH=0;KFB_DARKEN=1");
        eq("empty", withSmooth("", 4), "KFB_SMOOTH=4");
        System.out.println("ok   withSmooth(): replaces the level, keeps the rest, drops level-derived keys");
    }
}
J
    } > $T/AP.java
    "$JAVAC" -encoding UTF-8 -nowarn -d $T $T/AP.java 2>&1 | grep -v '^Note'
    "$JAVA" -cp $T AP || fail=1
else echo "skip: no javac"; fi
rm -rf $T
# 发布前验证（12-23 早上）提的三处
grep -q 'addOnPreDrawListener' $D/VeraToast.java && grep -q 'H.postDelayed(cleanup\[0\], 3200);' $D/VeraToast.java && grep -q 'H.postDelayed(cleanup\[0\], 8000);' $D/VeraToast.java && ok "overlay toast: the 2.5 s start when the first frame is drawn (8 s hard limit)" || bad "toast timer still starts at addView"
grep -q 'void show(int i) {' $D/Blocks.java && grep -q 'navBallShow(true);   // 同一页上' $D/HomeActivity.java && grep -q 'navBallShow(true);   // 没关成' $D/HomeActivity.java && ok "nav ball row follows the real state (auto-enabled / refusal)" || bad "nav ball row not refreshed"
grep -q '忘了密码：用 USB 连电脑，在 veradroid 文件夹里新建 reset-pin.txt，再唤醒一次' $D/LockScreen.java && ! grep -q '设置 - 设备与更新 - 锁屏密码' $D/LockScreen.java && ok "lock page tells how to reset the PIN directly" || bad "lock page hint"
# 英文 / 日文界面“我的”页顶上三处（走查 2.0.193）：刷新时不能把译好的字写回中文；版本那一行分段查表
grep -q 'String s = L.t(devLine(st));' $D/BlocksHome.java && grep -q 'String w = L.t(on ? "开" : "关");' $D/BlocksHome.java && grep -q 'L.t(" · 系统 ") + sysV + L.t(" · 桌面 ")' $D/BlocksHome.java && ok "me page: battery / wifi / version lines go through the table on refresh" || bad "me page lines bypass the table"
for t in en ja; do f=android/packages/VeraHome/assets/i18n/$t.txt; grep -q '^电量 {0}%  ·  存储已用 {1}%	' $f && grep -q '^ · 系统 	' $f && grep -q '^ · 桌面 	' $f && grep -q '^开	' $f && grep -q '^关	' $f && ok "$t: entries for the me page lines exist" || bad "$t: me page entries missing"; done
[ $fail = 0 ] && echo "ux-1223-test: PASS" || { echo "ux-1223-test: FAIL"; exit 1; }
