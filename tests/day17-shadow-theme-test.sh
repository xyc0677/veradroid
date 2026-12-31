#!/bin/sh
# 回归测试（第十七棒支线 17A / #362）：
# 恢复 2.0.88 经典「直角 + 大黑色块硬阴影」外观风格选项，与现有圆角「线框方格」并存
set -eu
cd "$(dirname "$0")/.."

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok   $*"; }

T=$(mktemp -d "${TMPDIR:-/tmp}/day17-shadow-theme.XXXXXX")
trap 'rm -rf "$T"' EXIT

BT=android/packages/VeraHome/src/com/veradroid/home/BlockTheme.java
BL=android/packages/VeraHome/src/com/veradroid/home/Blocks.java
HA=android/packages/VeraHome/src/com/veradroid/home/HomeActivity.java
BTT=android/packages/VeraHome/tests-jvm/com/veradroid/home/BlockThemeTest.java
EN=android/packages/VeraHome/assets/i18n/en.txt
JA=android/packages/VeraHome/assets/i18n/ja.txt

[ -f "$BT" ] || fail "missing $BT"
[ -f "$BTT" ] || fail "missing $BTT"

# 1. BlockTheme 常量与纯逻辑断言
grep -Fq 'static final String KEY = "home_block_style";' "$BT" || fail "BlockTheme missing home_block_style key"
grep -Fq 'static final String WIREFRAME = "wireframe";' "$BT" || fail "BlockTheme missing wireframe"
grep -Fq 'static final String SHADOW = "shadow";' "$BT" || fail "BlockTheme missing shadow"
grep -Fq '{ "线框方格", "硬块阴影" }' "$BT" || fail "BlockTheme missing Chinese labels"
ok "BlockTheme constants"

# 2. Blocks.java 接入硬块阴影且保持默认线框方格不变
grep -Fq 'static final String BLOCK_STYLE_KEY = BlockTheme.KEY;' "$BL" || fail "Blocks missing BLOCK_STYLE_KEY"
grep -Fq 'static boolean hardShadow(Context c)' "$BL" || fail "Blocks missing hardShadow()"
grep -Fq 'static void setBlockStyle(Context c, String style)' "$BL" || fail "Blocks missing setBlockStyle()"
grep -Fq 'static String refreshBlockStyle(Context c)' "$BL" || fail "Blocks missing refreshBlockStyle()"
grep -Fq 'BlockTheme.shadePx(blockStyle(c), dp(c, 3))' "$BL" || fail "Blocks.shade not wired to BlockTheme"
grep -Fq 'BlockTheme.radiusPx(blockStyle(c), dp(c, 8))' "$BL" || fail "Blocks.radius not wired to BlockTheme"
grep -Fq 'BlockTheme.strokePx(blockStyle(c), c.getResources().getDisplayMetrics().density)' "$BL" || fail "Blocks.stroke not wired to BlockTheme"
grep -Fq 'if (hardShadow(ctx))' "$BL" || fail "Blocks.Frame/widgets missing hardShadow branch"
grep -Fq 'p.setAntiAlias(false);' "$BL" || fail "Blocks hard shadow missing antiAlias=false"
grep -Fq 'c.drawRect(l + sh, bt, b.right, b.bottom, p);' "$BL" || fail "Blocks.Frame missing bottom hard shadow rect"
grep -Fq 'c.drawRect(r, t + sh, b.right, bt, p);' "$BL" || fail "Blocks.Frame missing right hard shadow rect"
ok "Blocks.java hard-shadow rendering & default wireframe preservation"

# 3. HomeActivity.java 外观设置项、持久化与即时重绘（桌面 + 面板）
grep -Fq 'blockStyleChoice(list);' "$HA" || fail "HomeActivity missing blockStyleChoice in CAT_DESK"
grep -Fq 'void setBlockStyle(String style)' "$HA" || fail "HomeActivity missing setBlockStyle()"
grep -Fq 'Blocks.setBlockStyle(this, next);' "$HA" || fail "HomeActivity setBlockStyle missing Blocks.setBlockStyle"
grep -Fq 'BlocksPanel.close();' "$HA" || fail "HomeActivity setBlockStyle missing BlocksPanel.close()"
grep -Fq 'reloadBlocks(blocks.current());' "$HA" || fail "HomeActivity setBlockStyle missing reloadBlocks"
grep -Fq 'Blocks.refreshBlockStyle(this);' "$HA" || fail "HomeActivity onResume missing refreshBlockStyle"
grep -Fq 'shownBlockStyle' "$HA" || fail "HomeActivity missing shownBlockStyle sync"
ok "HomeActivity.java settings & live reload"

# 4. i18n 英日词条齐全
for k in "方块外观" "线框方格" "硬块阴影" "已切换为硬块阴影风格" "已切换为线框方格风格"; do
    grep -Fq "${k}	" "$EN" || fail "en.txt missing key: $k"
    grep -Fq "${k}	" "$JA" || fail "ja.txt missing key: $k"
done
ok "i18n en.txt / ja.txt entries"

# 5. JVM 单测（优先使用 /opt/homebrew/opt/openjdk/bin）
JAVAC=""
JAVA=""
if [ -x /opt/homebrew/opt/openjdk/bin/javac ]; then
    JAVAC=/opt/homebrew/opt/openjdk/bin/javac
    JAVA=/opt/homebrew/opt/openjdk/bin/java
elif command -v javac >/dev/null 2>&1; then
    JAVAC=javac
    JAVA=java
fi

[ -n "$JAVAC" ] || fail "no javac found"
mkdir -p "$T/cls"
"$JAVAC" -encoding UTF-8 -d "$T/cls" "$BT" "$BTT" || fail "javac BlockThemeTest failed"
"$JAVA" -cp "$T/cls" com.veradroid.home.BlockThemeTest || fail "BlockThemeTest failed"
ok "JVM BlockThemeTest passed"

echo "day17-shadow-theme-test OK"
