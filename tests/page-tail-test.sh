#!/bin/bash
# 翻页容器：最后一条下面只剩留白和收尾的细线、超出屏底几个像素时，不为它们多出一页几乎空白的（日文“系统”设置第 4 页，2.0.206 走查）
cd "$(dirname "$0")/.." || exit 1
J=android/packages/VeraHome/src/com/veradroid/home; F=$J/PageScrollView.java; fail=0
bad() { echo "FAIL $*"; fail=1; }
grep -q 'return stopsOf(leaves(), ' $F || bad "stops0 must use stopsOf"
grep -q 'y + h >= lastBottom(leaves(), content - tailPad)) return false' $F || bad "page() must stop where stopsOf stops"
grep -q 'b - f.shadePx() > bottom) f.drawCut' $F || bad "a frame cut by a few pixels still needs its bottom edge"
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do [ -x $d/javac ] && { JAVAC=$d/javac; JAVA=$d/java; }; done
if "$JAVAC" -version >/dev/null 2>&1; then
    T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
    # 把三个纯计算的函数原样抠出来跑
    { echo 'import java.util.*; class T {'
      grep -E '^    private static final int THIN' $F
      for f in 'static java.util.List<Integer> stopsOf(' 'private static int lastBottom(' 'private static int nextTop('; do
          awk -v f="$f" 'index($0, f) { on = 1 } on { print } on && /^    }$/ { exit }' $F; done
      cat <<'J'
    static int fails;
    static List<int[]> rows(int n, int rh) { List<int[]> l = new ArrayList<int[]>(); for (int i = 0; i < n; i++) l.add(new int[] { i * rh, i * rh + rh, 0, -1, -1 }); return l; }
    static void eq(List<Integer> got, String want, String what) { if (!got.toString().equals(want)) { fails++; System.out.println("FAIL " + what + ": " + got + " want " + want); } }
    public static void main(String[] a) {
        eq(stopsOf(rows(10, 100), 1000, 1000), "[0]", "fits exactly");
        eq(stopsOf(rows(10, 100), 1008, 1000), "[0]", "only the tail padding hangs over: still one page");
        eq(stopsOf(rows(20, 100), 2008, 1000), "[0, 1000]", "last page: tail padding hangs over, no blank page");
        List<int[]> hair = rows(20, 100); hair.add(new int[] { 2000, 2002, 0, -1, -1 });
        eq(stopsOf(hair, 2010, 1000), "[0, 1000]", "closing hairline is not worth a page");
        eq(stopsOf(rows(21, 100), 2108, 1000), "[0, 1000, 2000]", "a real row below still gets its page");
        eq(stopsOf(rows(20, 100), 2000, 995), "[0, 900, 1800]", "last row cut by a few pixels goes to the next page");
        eq(stopsOf(rows(1, 2500), 2510, 1000), "[0, 900, 1800]", "one item taller than the screen scrolls through");
        eq(stopsOf(new ArrayList<int[]>(), 1500, 1000), "[0, 900]", "no items: by content height");
        if (fails > 0) System.exit(1);
    }
}
J
    } > $T/T.java
    "$JAVAC" -encoding UTF-8 -nowarn -d $T $T/T.java && "$JAVA" -cp $T T || fail=1
fi
[ $fail = 0 ] && echo "page-tail: ok"; exit $fail
