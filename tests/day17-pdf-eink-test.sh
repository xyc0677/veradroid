#!/bin/sh
# 回归测试（第十七棒支线 17B）：
# 对标文石 NeoReader / KOReader：扫描版 PDF 与漫画阅读器内集成 E-Ink 画面增强快捷入口
# 1. JVM 单测：ImageReaderEink + EinkPresets（编码解码、预设匹配、纯 LUT 通道零全局污染、含 KFB_SMOOTH 预设快照与退出恢复、pause/resume 周期）
# 2. 静态检查：纯 Java 约束、零 PDF 重渲染、ReaderActivity 生命周期钩子、ImageReaderUi 菜单项与 i18n 词条完整
set -eu
cd "$(dirname "$0")/.."

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok   $*"; }

H=android/packages/VeraHome
S=$H/src/com/veradroid/home
T=$(mktemp -d "${TMPDIR:-/tmp}/day17-pdf-eink.XXXXXX")
trap 'rm -rf "$T"' EXIT

# 1. 静态检查
grep -q '^import android\.' "$S/ImageReaderEink.java" && fail "ImageReaderEink.java must stay plain Java"
grep -Fq 'img.eink:' "$S/ImageReader.java" || fail "ImageReader.java missing per-book img.eink pref key"
grep -Fq 'einkSession.apply(eink)' "$S/ImageReader.java" || fail "ImageReader.java missing einkSession.apply"
grep -Fq 'einkSession.restore()' "$S/ImageReader.java" || fail "ImageReader.java missing einkSession.restore"
grep -Fq '墨水屏增强：{0}' "$S/ImageReaderUi.java" || fail "ImageReaderUi.java missing 墨水屏增强 menu item"
grep -Fq 'einkMenu(a, r)' "$S/ImageReaderUi.java" || fail "ImageReaderUi.java missing einkMenu entry"
grep -Fq 'EinkPresets.ALL' "$S/ImageReaderUi.java" || fail "ImageReaderUi.java missing EinkPresets.ALL"
grep -Fq '文字加黑：{0}' "$S/ImageReaderUi.java" || fail "ImageReaderUi.java missing 文字加黑 item"
grep -Fq '背景漂白：{0}' "$S/ImageReaderUi.java" || fail "ImageReaderUi.java missing 背景漂白 item"
grep -Fq '跟随全局：{0}' "$S/ImageReaderUi.java" || fail "ImageReaderUi.java missing 跟随全局 item (always listed, marked 当前 when following)"
grep -Fq 'img.resumeEink()' "$S/ReaderActivity.java" || fail "ReaderActivity.java missing img.resumeEink()"
grep -Fq 'img.pauseEink()' "$S/ReaderActivity.java" || fail "ReaderActivity.java missing img.pauseEink()"
ok "static wiring checks"

# 2. i18n 词条完整性
for k in \
    '轻' \
    '墨水屏增强' \
    '墨水屏增强：{0}' \
    '加黑{0} · 漂白{1}' \
    '{0}（当前）' \
    '已应用：{0}' \
    '文字加黑：{0}' \
    '背景漂白：{0}' \
    '背景漂白' \
    '跟随全局：{0}' \
    '已恢复跟随全局墨水屏设置' \
    '把发淡的灰字和细笔画压深，翻页不变慢' \
    '把扫描件的灰底、泛黄纸色变白，深色字不受影响' \
    '让扫描件的字更黑、底色更白。只对这次阅读生效，退出后恢复全局设置'
do
    for lang in en ja; do
        grep -qF "${k}	" "$H/assets/i18n/${lang}.txt" || fail "i18n ${lang}.txt missing key: ${k}"
    done
done
ok "i18n en/ja keys"

# 3. JVM 单元测试
JAVAC=javac
JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do
    if [ -x "$d/javac" ]; then JAVAC="$d/javac"; JAVA="$d/java"; break; fi
done
"$JAVAC" -version >/dev/null 2>&1 || fail "JDK not found"

mkdir -p "$T/src/com/veradroid/home" "$T/out"
cat > "$T/src/com/veradroid/home/ImageReaderEinkTest.java" <<'EOF'
package com.veradroid.home;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class ImageReaderEinkTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static final class MockBridge implements ImageReaderEink.Bridge {
        final Map<String, Integer> globals = new HashMap<String, Integer>();
        final List<String> epds = new ArrayList<String>();
        final List<String> settingsCalls = new ArrayList<String>();

        MockBridge(int smooth, int darken, int bleach) {
            globals.put("KFB_SMOOTH", smooth);
            globals.put("KFB_DARKEN", darken);
            globals.put("KFB_BLEACH", bleach);
        }

        @Override public int readGlobal(String key, int def) {
            Integer v = globals.get(key);
            return v != null ? v : def;
        }

        @Override public void epd(String line) {
            epds.add(line);
        }

        String pendingNow;
        final List<String> pendingCalls = new ArrayList<String>();
        @Override public void pending(String snapshot) {
            pendingNow = snapshot;
            pendingCalls.add(String.valueOf(snapshot));
        }

        @Override public void settings(String payload) {
            settingsCalls.add(payload);
            for (String line : payload.split("\n")) {
                int eq = line.indexOf('=');
                if (eq > 0) {
                    globals.put(line.substring(0, eq).trim(), Integer.parseInt(line.substring(eq + 1).trim()));
                }
            }
        }
    }

    public static void main(String[] args) {
        // 1. Config 编解码与边界
        ImageReaderEink.Config c = new ImageReaderEink.Config();
        check(c.isFollowGlobal(), "default config follows global");
        check(c.matchedPreset(2, 0, 0) == -1, "follow global does not match preset");
        c.applyPreset(0); // 清晰文字: (3, 1, 1)
        check(!c.isFollowGlobal(), "preset config is active");
        check(c.matchedPreset(2, 0, 0) == 0, "matches 清晰文字");
        ImageReaderEink.Config dec = ImageReaderEink.Config.decode(c.encode());
        check(dec.smooth == 3 && dec.darken == 1 && dec.bleach == 1, "encode/decode roundtrip");
        ImageReaderEink.Config bad = ImageReaderEink.Config.decode("e1;99;8;-5");
        check(bad.smooth == 4 && bad.darken == 3 && bad.bleach == -1, "decode clamps bounds");

        // 2. 仅调节 darken / bleach：只走 EPD FIFO，绝不写全局 settings.conf
        MockBridge b1 = new MockBridge(2, 0, 0);
        ImageReaderEink.Session s1 = new ImageReaderEink.Session(b1);
        ImageReaderEink.Config c1 = new ImageReaderEink.Config();
        c1.setDarken(2);
        c1.setBleach(3);
        s1.apply(c1);
        check(s1.isActive(), "s1 active");
        check(!s1.isSettingsTouched(), "LUT-only tweak must not touch global settings");
        check(b1.settingsCalls.isEmpty(), "no HostLink.settings call for darken/bleach only");
        check(b1.epds.size() == 2 && "DARKEN 2".equals(b1.epds.get(0)) && "BLEACH 3".equals(b1.epds.get(1)), "live epd LUT sent");
        // 退出恢复
        s1.restore();
        check(!s1.isActive(), "s1 restored");
        check(b1.settingsCalls.isEmpty(), "restore after LUT-only tweak does not touch settings");
        check(b1.epds.size() == 4 && "DARKEN 0".equals(b1.epds.get(2)) && "BLEACH 0".equals(b1.epds.get(3)), "restored global LUT");
        // 幂等 restore
        s1.restore();
        check(b1.epds.size() == 4, "restore is idempotent");

        // 3. 预设切换（漫画深黑 smooth=2 与全局 smooth=2 相同）：仍不写全局 settings
        MockBridge b2 = new MockBridge(2, 0, 0);
        ImageReaderEink.Session s2 = new ImageReaderEink.Session(b2);
        ImageReaderEink.Config c2 = new ImageReaderEink.Config();
        c2.applyPreset(2); // 漫画深黑: (2, 2, 2)
        s2.apply(c2);
        check(!s2.isSettingsTouched(), "same smooth preset avoids settings write");
        check(b2.pendingCalls.isEmpty(), "no pending record when the global settings are not touched");
        check(b2.settingsCalls.isEmpty(), "no settings write when smooth unchanged");
        check(c2.matchedPreset(s2.baseSmooth(), s2.baseDarken(), s2.baseBleach()) == 2, "matched 漫画深黑");
        s2.restore();
        check("DARKEN 0".equals(b2.epds.get(b2.epds.size() - 2)) && "BLEACH 0".equals(b2.epds.get(b2.epds.size() - 1)), "s2 restored");

        // 4. 预设切换（清晰文字 smooth=3 != 全局 smooth=2）：快照原全局 -> 下发 -> 微调 -> 退出恢复原全局
        MockBridge b3 = new MockBridge(2, 1, 0);
        ImageReaderEink.Session s3 = new ImageReaderEink.Session(b3);
        ImageReaderEink.Config c3 = new ImageReaderEink.Config();
        c3.applyPreset(0); // 清晰文字: (3, 1, 1)
        s3.apply(c3);
        check(s3.isActive() && s3.isSettingsTouched(), "s3 touched settings for smooth=3");
        check("2;1;0".equals(b3.pendingNow) && b3.pendingCalls.size() == 1, "original globals recorded on disk before they are changed: " + b3.pendingCalls);
        check(b3.globals.get("KFB_SMOOTH") == 3 && b3.globals.get("KFB_DARKEN") == 1 && b3.globals.get("KFB_BLEACH") == 1, "preset applied to host");
        check(s3.baseSmooth() == 2 && s3.baseDarken() == 1 && s3.baseBleach() == 0, "snapshot preserved original globals");
        // 再单独微调文字加黑到 3
        c3.setDarken(3);
        check(c3.matchedPreset(s3.baseSmooth(), s3.baseDarken(), s3.baseBleach()) == -1, "custom tweak unmatches preset");
        s3.apply(c3);
        check(b3.globals.get("KFB_SMOOTH") == 3 && b3.globals.get("KFB_DARKEN") == 3 && b3.globals.get("KFB_BLEACH") == 1, "tweak applied");
        check("2;1;0".equals(b3.pendingNow) && b3.pendingCalls.size() == 1, "the record keeps the ORIGINAL values after a tweak, written once");
        // onPause 退出恢复原全局 (2, 1, 0)
        s3.restore();
        check(!s3.isActive() && !s3.isSettingsTouched(), "s3 inactive after restore");
        check(b3.pendingNow == null && b3.pendingCalls.size() == 2, "record cleared once the globals are back");
        check(b3.globals.get("KFB_SMOOTH") == 2 && b3.globals.get("KFB_DARKEN") == 1 && b3.globals.get("KFB_BLEACH") == 0, "global settings restored cleanly");
        check("DARKEN 1".equals(b3.epds.get(b3.epds.size() - 2)) && "BLEACH 0".equals(b3.epds.get(b3.epds.size() - 1)), "epd restored to (1, 0)");

        // 5. onResume 再次回到该书 -> 再次应用；点击恢复跟随全局 -> 立即恢复原全局
        s3.apply(c3);
        check(b3.globals.get("KFB_SMOOTH") == 3 && b3.globals.get("KFB_DARKEN") == 3, "re-applied on resume");
        c3.reset();
        s3.apply(c3);
        check(!s3.isActive(), "reset restores session");
        check(b3.globals.get("KFB_SMOOTH") == 2 && b3.globals.get("KFB_DARKEN") == 1 && b3.globals.get("KFB_BLEACH") == 0, "reset restored globals");

        check(b3.pendingNow == null, "no record left after reset");

        // 6. 桌面进程在阅读中被回收：记录还在，下次启动按它写回全局
        MockBridge b4 = new MockBridge(2, 1, 0);
        ImageReaderEink.Session s4 = new ImageReaderEink.Session(b4);
        ImageReaderEink.Config c4 = new ImageReaderEink.Config();
        c4.applyPreset(0);
        s4.apply(c4);                                   // 全局已经被改成 (3, 1, 1)，然后进程没了：不调 restore
        String rec = ImageReaderEink.recoverSettings(b4.pendingNow);
        check("KFB_SMOOTH=2\nKFB_DARKEN=1\nKFB_BLEACH=0\n".equals(rec), "recovery payload restores the original globals: " + rec);
        check(ImageReaderEink.recoverSettings(null) == null && ImageReaderEink.recoverSettings("x;y") == null && ImageReaderEink.recoverSettings("a;b;c") == null, "bad records are ignored");
        check("KFB_SMOOTH=4\nKFB_DARKEN=3\nKFB_BLEACH=0\n".equals(ImageReaderEink.recoverSettings("9;7;-2")), "recovered values are clamped");

        System.out.println("ImageReaderEinkTest: all ok");
    }
}
EOF

"$JAVAC" -encoding UTF-8 -nowarn -d "$T/out" \
    "$S/EinkPresets.java" \
    "$S/ImageReaderEink.java" \
    "$T/src/com/veradroid/home/ImageReaderEinkTest.java"
"$JAVA" -Dfile.encoding=UTF-8 -cp "$T/out" com.veradroid.home.ImageReaderEinkTest
ok "ImageReaderEinkTest JVM suite"
echo "day17-pdf-eink: ok"
