#!/bin/bash
# #577 面板快捷按钮“前光开关”：点一下关到 0，再点恢复到关之前的亮度；两种面板都有，亮度条跟着变，没有前光的机型不显示
cd "$(dirname "$0")/.." || exit 1
S=android/packages/VeraHome/src/com/veradroid/home; A=android/packages/VeraHome/assets/i18n; fail=0
need() { grep -qE "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
need $S/Panel.java '"sleep", "lightoff" \};' 'QUICK_ID has the button'
need $S/Panel.java '"息屏", "前光开关" \};' 'QUICK_NAME has the button'
need $S/Panel.java 'QUICK_DEFAULT = "wifi,bt,invert,clear,settings,clean"' 'default six unchanged'
ids=$(grep -m1 'static final String\[\] QUICK_ID' $S/Panel.java | tr ',' '\n' | wc -l); names=$(grep -m1 'static final String\[\] QUICK_NAME' $S/Panel.java | tr ',' '\n' | wc -l)
[ "$ids" = "$names" ] || { echo "FAIL QUICK_ID ($ids) and QUICK_NAME ($names) differ in length"; fail=1; }
for f in Panel BlocksPanel; do
  need $S/$f.java 'LightOff\.ID\.equals\(id\) && !LightOff\.supported\(\)\) continue;' "$f: hidden without a frontlight"
  need $S/$f.java 'int\[\] r = LightOff\.toggle\(ctx, ' "$f: toggles"
  need $S/$f.java 'lastLightSetAt = lastWarmSetAt = android\.os\.SystemClock\.uptimeMillis\(\);' "$f: host status cannot undo the bars for 1.5 s"
  need $S/$f.java 'light\.setValue\(r\[0\]\);' "$f: brightness bar follows"
  need $S/$f.java 'if \(hw\) warm\.setValue\(r\[1\]\);' "$f: warm bar follows"
  need $S/$f.java 'lit \? "前光 开" : "前光 关"' "$f: caption shows the state"
done
need $S/HomeActivity.java '!lightOk && LightOff\.ID\.equals\(id\)\) continue;' 'chooser hides it without a frontlight'
for k in 前光开关 "前光 开" "前光 关"; do for l in en ja; do grep -qF "$k	" $A/$l.txt || { echo "FAIL $l: $k"; fail=1; }; done; done
JC=$(command -v javac); [ -x /opt/homebrew/opt/openjdk/bin/javac ] && JC=/opt/homebrew/opt/openjdk/bin/javac
if [ -n "$JC" ] && "$JC" -version >/dev/null 2>&1; then
  T=$(mktemp -d); mkdir -p $T/s $T/c
  # LightOff 里只有 next / on / fallback 是纯逻辑：抽出来单独编（去掉用到 Android 类的两个方法）
  awk '/static int\[\] toggle\(/{skip=1} /static boolean supported\(\)/{skip=1} skip&&/^    }/{skip=0;next} !skip' $S/LightOff.java | grep -v '^import android' > $T/s/LightOff.java
  cat > $T/s/T.java <<'J'
package com.veradroid.home;
public class T { static int bad; static void eq(int[] r, int l, int w, String m) { if (r[0] != l || r[1] != w) { bad++; System.out.println("FAIL " + m + ": " + r[0] + "," + r[1]); } }
  public static void main(String[] x) {
    eq(LightOff.next(18, 0, false, 0, 0, 24), 0, 0, "亮着 → 关");
    eq(LightOff.next(0, 0, false, 18, 0, 24), 18, 0, "关着 → 恢复到 18");
    eq(LightOff.next(10, 6, true, 0, 0, 24), 0, 0, "有暖光：两个一起关");
    eq(LightOff.next(0, 0, true, 10, 6, 24), 10, 6, "有暖光：两个一起恢复");
    eq(LightOff.next(0, 7, true, 0, 0, 24), 0, 0, "只开着暖光也算亮着");
    eq(LightOff.next(0, 0, true, 0, 7, 24), 0, 7, "只恢复暖光");
    eq(LightOff.next(0, 0, false, 0, 0, 24), 10, 0, "没有记录：恢复到默认 10");
    eq(LightOff.next(0, 0, false, 0, 0, 1), 1, 0, "只有 1 档的机器至少 1");
    eq(LightOff.next(0, 9, false, 0, 9, 24), 10, 0, "没有暖光的机器不理会暖光值");
    eq(LightOff.next(0, 0, false, 99, 0, 24), 24, 0, "记录超过上限时夹到上限");
    if (!LightOff.on(1, 0, false) || LightOff.on(0, 5, false) || !LightOff.on(0, 5, true) || LightOff.on(0, 0, true)) { bad++; System.out.println("FAIL on()"); }
    System.exit(bad == 0 ? 0 : 1); } }
J
  "$JC" -d $T/c $T/s/LightOff.java $T/s/T.java 2>&1 | grep -v "^Note"; "$(dirname "$JC")/java" -cp $T/c com.veradroid.home.T || fail=1; rm -rf "$T"
else echo "panel-lightoff: no JDK here, JVM part skipped"; fi
[ $fail = 0 ] && echo "panel-lightoff: ok"; exit $fail
