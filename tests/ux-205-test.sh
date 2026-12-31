#!/bin/bash
# #621 #622 商店图标外面套了个圆；方块 / 经典弹窗按钮字重不一样；搜索高亮框实际只显示 2 秒左右
cd "$(dirname "$0")/.." || exit 1
S=android/packages/VeraHome/src/com/veradroid/home; fail=0
need() { grep -qF "$2" $S/$1 || { echo "FAIL $1: $3"; fail=1; }; }
# 1 商店列表的图标格子不再用按钮的胶囊框（56dp 的方框会被画成整圆）
[ -f $S/IconShape.java ] || { echo "FAIL: IconShape.java missing"; fail=1; }
row=$(awk '/iconBoxes.clear\(\);/,/iconBoxes.put\(a.id, ib\);/' $S/StoreActivity.java)
echo "$row" | grep -q 'ib.setBackground(Blocks.plain' && { echo "FAIL: store icon box must not use the pill frame (it turns a square box into a circle)"; fail=1; }
echo "$row" | grep -qF 'IconShape.letterBox(' || { echo "FAIL: letter placeholder must use the rounded-rect box"; fail=1; }
n=$(grep -c 'a.icon = IconShape.tile(' $S/StoreActivity.java)
[ "$n" -ge 2 ] || { echo "FAIL: both icon sources (installed app, downloaded image) must go through IconShape.tile"; fail=1; }
need StoreActivity.java 'ib.setBackground(null);' 'placeholder frame removed once the icon arrives'
# 字体商店的预览框也不用胶囊框
awk '/private void detailShow\(/,/^    }/' $S/FontStoreActivity.java | grep -q 'setBackground(Ui.frame(' && { echo "FAIL: font preview must not sit in the pill frame"; fail=1; }
# 圆角和桌面图标一样：边长的 20%
need IconShape.java 'static final float CORNER = 0.2f;' 'corner radius = 20% of the side, same as desktop icons'
# 2 按钮字重：实心粗体、描边常规，两种样式一样
btn=$(awk '/static Button button\(Context c, String label, float sp, boolean filled/,/^    }/' $S/Ui.java)
echo "$btn" | grep -qF 'Fonts.apply(b, filled);' || { echo "FAIL: Ui.button weight must follow filled in both styles"; fail=1; }
echo "$btn" | grep -qF 'Fonts.apply(b, true)' && { echo "FAIL: blocks style must not force bold on outline buttons"; fail=1; }
# 3 高亮框的 3 秒从画出来那一帧起算
loc=$(awk '/private void locateRow\(/,/^    }/' $S/HomeActivity.java)
echo "$loc" | grep -qF 'ps.setMark(frame, new Runnable()' || { echo "FAIL: highlight timer must start when the frame is first drawn"; fail=1; }
echo "$loc" | grep -qF '}, MARK_MS);' || { echo "FAIL: highlight removal must use MARK_MS"; fail=1; }
ms=$(sed -n 's/.*private static final int MARK_MS = \([0-9]*\);.*/\1/p' $S/HomeActivity.java)
[ "$ms" = 3000 ] || { echo "FAIL: MARK_MS must be 3000"; fail=1; }
need PageScrollView.java 'if (markShown != null) { Runnable r = markShown; markShown = null; post(r); }' 'paged container reports the first draw of the mark once'
# 图标自带外形（四角透明）不套框；方图（角上有颜色）才裁圆角描边
if [ -f $S/IconShape.java ] && command -v javac >/dev/null 2>&1 && javac -version >/dev/null 2>&1; then
    T=$(mktemp -d)
    { echo 'public class IS {'
      grep -F 'static final float CORNER' $S/IconShape.java
      grep -F 'static final int OPAQUE' $S/IconShape.java
      grep -F 'static int radius(int size)' $S/IconShape.java
      awk '/static boolean fullBleed\(/,/^    }/' $S/IconShape.java
      awk '/static boolean ownEdge\(/,/^    }/' $S/IconShape.java
      awk '/private static boolean dark\(/,/^    }/' $S/IconShape.java
      cat <<'J'
      public static void main(String[] x) {
        boolean round = fullBleed(new int[] { 0, 0, 0, 0 });          // 圆图标：四角透明
        boolean soft = fullBleed(new int[] { 40, 30, 0, 12 });        // 圆角图标抗锯齿留下的一点边
        boolean square = fullBleed(new int[] { 255, 255, 255, 255 }); // 方图铺满
        boolean one = fullBleed(new int[] { 0, 0, 0, 255 });
        if (round || soft || !square || !one || fullBleed(null)) { System.out.println("FAIL fullBleed " + round + soft + square + one); System.exit(1); }
        int n = 40; int[] white = new int[n * n], framed = new int[n * n], black = new int[n * n], half = new int[n * n];
        for (int i = 0; i < n * n; i++) {
            int xx = i % n, yy = i / n;
            white[i] = 0xFFFFFFFF; black[i] = 0xFF000000;
            boolean ring = xx == 2 || yy == 2 || xx == n - 3 || yy == n - 3;       // 往里 2 像素有一圈黑线
            framed[i] = ring ? 0xFF000000 : 0xFFFFFFFF;
            half[i] = xx < n / 2 ? 0xFF000000 : 0xFFFFFFFF;                        // 只有左半边深色
        }
        if (ownEdge(white, n) || !ownEdge(framed, n) || !ownEdge(black, n) || ownEdge(half, n) || ownEdge(null, n)) { System.out.println("FAIL ownEdge"); System.exit(1); }
        int r = radius(100);
        if (r != 20 || radius(56) * 2 >= 56) { System.out.println("FAIL radius " + r); System.exit(1); }   // 半径到边长一半就又成圆了
      }
    }
J
    } > "$T/IS.java"
    ( cd "$T" && javac -nowarn IS.java 2>&1 && java -cp . IS ) || { echo "FAIL: IconShape logic"; fail=1; }
    rm -rf "$T"
fi
[ $fail = 0 ] && echo "ux-205 ok"
exit $fail
