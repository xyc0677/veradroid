#!/bin/sh
# #680 方块面板：可以关掉的分组（画面增强 / 优化机器状态 / 重启）和紧凑排列
cd "$(dirname "$0")/.."
P=android/packages/VeraHome/src/com/veradroid/home/BlocksPanel.java; S=android/packages/VeraHome/src/com/veradroid/home/BlocksSettings.java
fail=0; ck() { eval "$2" || { echo "FAIL: $1"; fail=1; }; }
for k in panel_rotate panel_enhance panel_opt panel_reboot; do
    ck "$k: panel follows the setting" "sed -n '/private void syncSections/,/^    }/p' $P | grep -q 'showSection(ctx, \"$k\")'"
    ck "$k: switch in settings writes the same key" "grep -q 'putBoolean(\"$k\", on)' $S && grep -q 'showSection(a, \"$k\")' $S"
done
ck "sections default to shown" "grep -q 'getBoolean(key, true)' $P"
ck "compact defaults to off" "grep -q 'getBoolean(COMPACT_KEY, false)' $P"
ck "changing compact rebuilds the kept panel" "sed -n '/QUICK_DEFAULT) + \"|\"/p' $P | grep -q COMPACT_KEY"
ck "sections are synced on build and on every open" "[ \$(grep -c '^        syncSections();' $P) -ge 2 ]"
ck "rows stay tappable (>= 44dp)" "grep -q 'compact ? 44 : minDp' $P"
ck "no fixed gap left between the groups" "! grep -q 'body.addView([a-zA-Z]*, Blocks.gap(' $P"
for l in en ja; do for t in '面板里显示“画面增强”' '面板里显示“优化机器状态”' '面板里显示“重启 Kindle”' '面板紧凑排列'; do
    ck "$l: $t" "grep -qF '$t' android/packages/VeraHome/assets/i18n/$l.txt"; done; done
[ $fail = 0 ] && echo "panel-compact-test: OK"; exit $fail
