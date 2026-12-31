#!/bin/sh
# Day 18B：自带阅读器底部菜单进度拖动章节/页码预览、一键夜间反色切换与「返回跳前页」。
# 1. ReaderJump 纯 Java 单元测试（tests-jvm/ReaderJumpTest）
# 2. ReaderSeek / ReaderActivity 接线与低刷规范静态检查
# 3. en.txt / ja.txt 词条完整性检查
cd "$(dirname "$0")/.." || exit 2
H=android/packages/VeraHome
S=$H/src/com/veradroid/home
R=$S/ReaderActivity.java
fail=0
need()   { grep -qF -- "$2" "$1" || { echo "FAIL $(basename "$1"): $3"; fail=1; }; }
forbid() { grep -qE -- "$2" "$1" && { echo "FAIL $(basename "$1"): $3"; fail=1; } || true; }

# 纯 Java 约束：ReaderJump 不依赖 Android API
forbid "$S/ReaderJump.java" '^import android\.' 'ReaderJump.java must stay plain Java (tests-jvm)'

# ReaderSeek：支持拖动取消回调，避免中断拖动残留预览卡片
need "$S/ReaderSeek.java" 'void onCancel();' 'ReaderSeek.Listener exposes onCancel()'
need "$S/ReaderSeek.java" 'l.onCancel();' 'ReaderSeek notifies onCancel on ACTION_CANCEL'

# ReaderActivity：拖动预览卡片（松手前仅更新预览不重排）
need "$R" 'buildSeekPreviewCard(true)' 'Blocks bottom bar builds seek preview card'
need "$R" 'buildSeekPreviewCard(false)' 'Classic bottom bar builds seek preview card'
need "$R" 'ReaderJump.preview(' 'seekPreview uses ReaderJump.preview'
need "$R" 'hideSeekPreview();' 'drop / cancel / chrome close hides preview card'
need "$R" 'public void onCancel() { seekCancel(); }' 'seek cancel wired'

# ReaderActivity：底部主菜单一键日/夜切换与返回跳前页
need "$R" 'buildQuickBar(true)' 'Blocks bottom main menu includes quick bar'
need "$R" 'buildQuickBar(false)' 'Classic bottom bar includes quick bar'
need "$R" 'toggleNightInvert()' 'one-tap night invert toggle wired'
need "$R" 'HostLink.settings("KFB_INVERT=" + (on ? 1 : 0) + "\n")' 'night toggle writes KFB_INVERT'
need "$R" 'goBackFromMenu()' 'one-tap return to pre-jump page wired'
need "$R" 'jumpHistory.recordJump(' 'jump records pre-jump page in ReaderJump.History'
need "$R" 'jumpHistory.popMenu(' 'menu return pops from ReaderJump.History'
need "$R" 'paintQuickBar(on);' 'sheetMode invert switch stays in sync with quick bar'

# 国际化词条检查
for l in en ja; do
    for k in '夜间模式' '日间模式' '‹ 返回跳前页' '‹ 返回跳前页（{0}）' '暂无跳前位置' '已开启夜间反色' '已关闭夜间反色'; do
        cut -f1 "$H/assets/i18n/$l.txt" | grep -qxF -- "$k" || { echo "FAIL $l.txt: missing i18n entry '$k'"; fail=1; }
    done
done

# JVM 单元测试
JAVAC=javac; JAVA=java
for d in /opt/homebrew/opt/openjdk/bin /usr/local/opt/openjdk/bin; do
    [ -x "$d/javac" ] && { JAVAC=$d/javac; JAVA=$d/java; }
done
if "$JAVAC" -version >/dev/null 2>&1; then
    o=${TMPDIR:-/tmp}/vd-jump-jvm.$$; rm -rf "$o"; mkdir -p "$o"
    "$JAVAC" -encoding UTF-8 -nowarn -d "$o" \
        "$S/ReaderChapters.java" \
        "$S/ReaderJump.java" \
        "$H/tests-jvm/com/veradroid/home/ReaderJumpTest.java" || fail=1
    "$JAVA" -Dfile.encoding=UTF-8 -cp "$o" com.veradroid.home.ReaderJumpTest || fail=1
    rm -rf "$o"
else
    echo "no JDK here: JVM test skipped"
fi

[ $fail = 0 ] && echo "day18-reader-jump: ok"
exit $fail
