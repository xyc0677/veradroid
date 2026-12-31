#!/bin/sh
# #662 / #663：设置页开着、从它打开的子页面（KOReader 进度同步等）回来，这一页的签名变了要重搭。
# 走查 2.0.210 候选发现第一版只修好一半：判断写在 standalone 的 else 分支里（从下拉面板开的“全部设置”是独立窗口，走不到），
# 下标用的是 tab（签名存在 settingsSigs[分类 + 1]，取到的是前一个分类）。这里钉住这两点。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL: $*"; fail=1; }
H=android/packages/VeraHome/src/com/veradroid/home/HomeActivity.java
T=$(mktemp) || exit 2
trap 'rm -f "$T"' EXIT
sed -n '/^    @Override protected void onResume() {/,/^    }/p' $H > "$T"
[ -s "$T" ] || F "cannot extract onResume"
grep -q '^        if (inSettings && tab >= 0 && tab + 1 < settingsSigs.length && settingsSigs\[tab + 1\] != null && !settingsSig().equals(settingsSigs\[tab + 1\])) {$' "$T" \
    || F "onResume must rebuild the open settings page when its signature changed, as its own if (not an else of standalone), index tab + 1"
# 重搭出来的新树从第 1 页开始（走查 2.0.210：在第 3 页点进子页面，回来跳到第 1 页）：记下原来的页码，新树排好版以后翻回去并通知页码
grep -q 'final int keepPage = oldPager != null ? oldPager.currentPage() : 1;' "$T" || F "onResume must remember the page of the old settings tree before rebuilding"
grep -q 'np.goPage(keepPage);' "$T" && grep -q 'np.firePage();' "$T" || F "onResume must go back to the remembered page (and fire the page label) once the new tree is laid out"
grep -q 'removeOnGlobalLayoutListener(this);' "$T" || F "the layout listener must remove itself after restoring the page"
[ "$(grep -n 'oldPager.currentPage()' "$T" | head -1 | cut -d: -f1)" -lt "$(grep -n '^            showSettings();' "$T" | head -1 | cut -d: -f1)" ] 2>/dev/null || F "the old page must be read before showSettings() replaces the tree"
grep -q '^    static PageScrollView findPager(View v) {' $H || F "findPager missing"
grep -q 'settingsSigs\[tab\]' "$T" && F "onResume still reads settingsSigs[tab] (the previous category)"
grep -q '^        else if (!standalone && !inSettings) {' "$T" || F "the main-page branch must stay limited to the launcher window (!standalone && !inSettings)"
# 存的地方确实是 [t + 1]
sed -n '/^    private View settingsView(int t) {/,/^    }/p' $H | grep -q 'settingsSigs\[t + 1\] = sig;' || F "settingsView no longer stores the signature at [t + 1]: update onResume and this test together"
# 签名里有 KOReader 进度同步的开关
sed -n '/^    String settingsSig() {/,/^    }/p' $H | grep -q 'append("|ko").append(KoSync.enabled(this))' || F "settingsSig no longer includes the KOReader sync switch"
[ $fail = 0 ] && echo "settings-resume-sig: ok" || { echo "settings-resume-sig: FAIL"; exit 1; }
