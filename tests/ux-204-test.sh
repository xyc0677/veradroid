#!/bin/bash
# 2.0.204 走查的界面小问题：搜索高亮框盖住首字母、经典统计页单页时翻页按钮还在、经典设置页码有时是空的、经典设置栏目标题留在页底
cd "$(dirname "$0")/.." || exit 1
S=android/packages/VeraHome/src/com/veradroid/home; fail=0
need() { grep -qF "$2" $S/$1 || { echo "FAIL $1: $3"; fail=1; }; }
loc() { awk '/private void locateRow\(/,/^    }/' $S/HomeActivity.java; }
# 1 高亮框画在行外面一圈（浮层），不当行的背景
loc | grep -qF 'ps.setMark(frame' || { echo "FAIL: highlight frame must be drawn by the paged container, outside the row"; fail=1; }
loc | grep -q 'getOverlay()' && { echo "FAIL: no ViewOverlay (software rendering does not draw it here)"; fail=1; }
need PageScrollView.java 'mark.draw(c);' 'paged container draws the mark over its content'
loc | grep -qF 'x - out' || { echo "FAIL: highlight frame must extend left of the row"; fail=1; }
loc | grep -qF 'ps.setMark(null);' || { echo "FAIL: highlight frame must be removed"; fail=1; }
out=$(sed -n 's/.*private static final int FRAME_OUT = \([0-9]*\);.*/\1/p' $S/HomeActivity.java)
[ -n "$out" ] && [ "$out" -ge 6 ] || { echo "FAIL: frame must stand at least 6dp off the text (line is 3dp wide)"; fail=1; }
# 2 经典统计页：只有一页时翻页按钮不显示，而且不能用 GONE（排版当中改不了占位）
need StatsActivity.java 'int vis = many ? View.VISIBLE : View.INVISIBLE;' 'pager buttons hidden on a single page'
need StatsActivity.java 'prev.setVisibility(View.INVISIBLE);' 'pager buttons start hidden'
# 3 经典设置页码固定宽度（不靠排版当中的重排）
need HomeActivity.java 'pg.addView(pl, new LinearLayout.LayoutParams(dp(PAGE_LABEL_W), ViewGroup.LayoutParams.WRAP_CONTENT));' 'page label has a fixed width'
# 4 经典设置的栏目标题带 grouphead；翻页时跳过标题下面的细线找标题
awk '/private void section\(LinearLayout list, String title\)/,/^    }/' $S/HomeActivity.java | grep -qF 'h.setTag("grouphead");' || { echo "FAIL: classic section header must be tagged grouphead"; fail=1; }
if command -v javac >/dev/null 2>&1 && javac -version >/dev/null 2>&1; then
    T=$(mktemp -d)
    { echo 'public class NT {'
      grep -F 'private static final int THIN' $S/PageScrollView.java
      awk '/private static int nextTop\(/,/^    }/' $S/PageScrollView.java
      cat <<'J'
      static int[] it(int a, int b, int h) { return new int[] { a, b, h, -1, -1 }; }
      public static void main(String[] x) {
        java.util.List<int[]> l = new java.util.ArrayList<int[]>();
        l.add(it(0, 800, 0)); l.add(it(800, 880, 1)); l.add(it(880, 881, 0)); l.add(it(881, 1100, 0)); l.add(it(1100, 1101, 0)); l.add(it(1101, 1300, 0));
        int a = nextTop(l, 0, 1000);      // 标题 + 细线放得下、第一行放不下：下一页从标题开始
        int b = nextTop(l, 0, 880);       // 细线刚好放不下：也从标题开始
        int c = nextTop(l, 0, 1200);      // 切在第二行：从第二行开始，不回到标题
        int d = nextTop(l, 0, 2000);      // 全放得下
        if (a != 800 || b != 800 || c != 1101 || d != -1) { System.out.println("FAIL nextTop " + a + " " + b + " " + c + " " + d); System.exit(1); }
      }
    }
J
    } > "$T/NT.java"
    (cd "$T" && javac -nowarn NT.java 2>&1 && java -cp . NT) || { echo "FAIL: header must travel with its first row across the rule"; fail=1; }
    rm -rf "$T"
else
    need PageScrollView.java 'while (j > 0 && items.get(j)[2] != 1 && items.get(j)[1] - items.get(j)[0] <= THIN) j--;' 'skip the thin rule when looking for the header'
fi
[ $fail = 0 ] && echo "ux-204: ok"; exit $fail
