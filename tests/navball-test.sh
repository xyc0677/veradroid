#!/bin/sh
# 悬浮导航球（走查 12-23）：菜单展开后点外面收起；转屏后球按贴边关系换算位置，不再停在屏幕中部
cd "$(dirname "$0")/.." || exit 2
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
S=android/packages/VeraHome/src/com/veradroid/home/NavBallService.java
grep -q 'if (open) lp.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;' $S && grep -q 'else lp.flags &= ~WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;' $S && grep -q 'e.getActionMasked() == MotionEvent.ACTION_OUTSIDE && open) toggle(false);' $S && ok "tap outside closes the menu" || bad "outside tap not handled"
grep -q 'public void onConfigurationChanged' $S && grep -q 'lp.x = rotated(lp.x, ballPx' $S && grep -q 'lp.y = rotated(lp.y, ballPx' $S && ok "position recomputed on rotation" || bad "rotation not handled"
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    { echo 'public class NB {'; sed -n '/^    static int clamp(int v, int size, int screen) {/,/^    }/p;/^    static int rotated(int v, int size, int oldScreen, int newScreen) {/,/^    }/p' $S
      cat <<'J'
    static void eq(String n, int got, int want) { if (got != want) { System.out.println("FAIL " + n + ": got " + got + " want " + want); System.exit(1); } }
    public static void main(String[] a) {
        // 竖屏 1236x1648，球 96：贴右边留 12 → 横屏 1648 宽仍贴右边留 12
        eq("right edge stays right", rotated(1236 - 96 - 12, 96, 1236, 1648), 1648 - 96 - 12);
        // 贴左边的不动
        eq("left stays left", rotated(12, 96, 1236, 1648), 12);
        // 纵向：在屏幕 60% 处（下半边），到底边的距离保持；新屏幕矮，放不下时夹到 0 以上
        eq("lower half keeps distance to bottom", rotated(1648 * 6 / 10, 96, 1648, 1236), 1236 - 96 - (1648 - (1648 * 6 / 10 + 96)));
        eq("upper half keeps distance to top", rotated(100, 96, 1648, 1236), 100);
        eq("never off screen", rotated(1500, 96, 1648, 300) >= 0 && rotated(1500, 96, 1648, 300) <= 300 - 96 ? 1 : 0, 1);
        eq("same size: unchanged", rotated(500, 96, 1236, 1236), 500);
        eq("unknown old size: clamp only", rotated(5000, 96, 0, 1236), 1236 - 96);
        // 转过去再转回来，回到原位
        int x = 1236 - 96 - 12; eq("round trip", rotated(rotated(x, 96, 1236, 1648), 96, 1648, 1236), x);
        System.out.println("ok   rotated(): edges kept, clamped, round trip");
    }
}
J
    } > $T/NB.java
    "$JAVAC" -encoding UTF-8 -nowarn -d $T $T/NB.java 2>&1 | grep -v '^Note'
    "$JAVA" -cp $T NB || fail=1
else echo "skip: no javac"; fi
[ $fail = 0 ] && echo "navball-test: PASS" || { echo "navball-test: FAIL"; exit 1; }
