#!/bin/bash
# “文件”页的列表一页刚好铺满：差一点能多放一行就压矮多放，否则把余量摊进每行（ListFit）
cd "$(dirname "$0")/.." || exit 1
S=android/packages/VeraHome/src/com/veradroid/home; fail=0
need() { grep -qE "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
need $S/BlocksFiles.java 'ListFit\.fit\(boxH - dp\(12\) - Blocks\.shade\(a\), rowH\(\), 3\)' 'files list uses ListFit'
need $S/BlocksFiles.java 'MATCH_PARENT, rowPx - 1\)' 'rows use the fitted height'
JC=$(command -v javac); [ -x /opt/homebrew/opt/openjdk/bin/javac ] && JC=/opt/homebrew/opt/openjdk/bin/javac
if [ -n "$JC" ] && "$JC" -version >/dev/null 2>&1; then
  T=$(mktemp -d); mkdir -p $T/s
  cat > $T/s/T.java <<'J'
package com.veradroid.home;
public class T { static int bad; static void eq(int a, int b, String m) { if (a != b) { bad++; System.out.println("FAIL " + m + ": " + a + " != " + b); } }
  public static void main(String[] x) {
    int[] r = ListFit.fit(993, 146, 3); eq(r[0], 7, "PW6 封面列表多放一行"); eq(r[1], 141, "压矮后的行高");
    r = ListFit.fit(700, 146, 3); eq(r[0], 4, "不够多放一行"); eq(r[1], 172, "余量摊进每行（上限 118%）");
    r = ListFit.fit(300, 146, 3); eq(r[0], 3, "至少 3 行"); eq(r[1], 146, "放不下时按设计行高");
    r = ListFit.fit(1168, 146, 3); eq(r[0], 8, "整除"); eq(r[1], 146, "整除时行高不变");
    for (int a = 200; a < 2400; a += 7) for (int h : new int[] { 109, 146 }) { r = ListFit.fit(a, h, 3);
      if (r[0] > 3 && r[0] * r[1] > a) { bad++; System.out.println("FAIL overflow " + a + "/" + h); }
      if (r[1] * 100 < h * 95 || r[1] * 100 > h * 118) { bad++; System.out.println("FAIL range " + a + "/" + h + " -> " + r[1]); } }
    System.exit(bad == 0 ? 0 : 1); } }
J
  "$JC" -d $T/c $S/ListFit.java $T/s/T.java 2>&1 | grep -v "^Note" ; "$(dirname "$JC")/java" -cp $T/c com.veradroid.home.T || fail=1; rm -rf "$T"
else echo "list-fit: no JDK here, JVM part skipped"; fi
[ $fail = 0 ] && echo "list-fit: ok"; exit $fail
