#!/bin/sh
# 回归测试：
# 1. #534-3 完整版下载进度条防倒退（分段溢出 .part 不虚报 98%->8%、换镜像重试单调不倒退且明确提示、切源无 Range 重下明确提示、progress.sh vp_step 重置 VP_CELLS）
# 2. 对标文石 E-Ink 中心：BlocksPanel「画面增强」一行（文字加黑/背景漂白 4 档热切换 + 三语词条 + cmd.sh BLEACH 放行）
set -eu
cd "$(dirname "$0")/.."

fail() { echo "FAIL: $*" >&2; exit 1; }

T=$(mktemp -d "${TMPDIR:-/tmp}/day14-dl-eink.XXXXXX")
trap 'rm -rf "$T"' EXIT

# ---- 1. 抽取 vd_dl 块并在本机实测 vd_have / vd_fetch / vd_download ----
extract_dl() {
    awk '/^# BEGIN vd_dl$/{f=1} f{print} /^# END vd_dl$/{exit}' "$1"
}

for B in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    sh -n "$B" || fail "$B syntax error"
    DL_LIB="$T/dl.sh"
    extract_dl "$B" > "$DL_LIB"
    [ -s "$DL_LIB" ] || fail "$B missing vd_dl block"

    # 用例 1.1 & 1.2：vd_have 对溢出 .part 截断忽略 + merging 稳态
    sh -eu -c '
        BASE="https://veradroid.wenjin.jp"
        . "'"$DL_LIB"'"
        fsize() { [ -f "$1" ] && wc -c < "$1" | tr -d " " || echo 0; }
        O="'"$T"'/bundle.tar.gz"
        rm -rf "$O" "$O.seg"
        mkdir -p "$O.seg"
        # 总大小 10485760 (10MB)，分 4 段，每段 2621440 (2.5MB)
        echo "10485760 4" > "$O.seg/plan"
        for i in 0 1 2 3; do
            dd if=/dev/zero of="$O.seg/$i" bs=1024 count=200 2>/dev/null
            # 模拟源忽略 Range 返回整文件：每段 .part 飙到 3000 KB (> 段长 2560 KB)
            dd if=/dev/zero of="$O.seg/$i.part" bs=1024 count=3000 2>/dev/null
        done
        got=$(vd_have "$O")
        # 必须只计已提交的 4 * 200KB = 819200 字节 (8%)，绝不能虚报成 98%
        [ "$got" = 819200 ] || { echo "overflow .part leaked into vd_have: got=$got expected=819200" >&2; exit 1; }

        # 正常段内 .part（每段 300KB，200+300=500 <= 2560）：应正常累加到 2048000 (20%)
        for i in 0 1 2 3; do
            dd if=/dev/zero of="$O.seg/$i.part" bs=1024 count=300 2>/dev/null
        done
        got2=$(vd_have "$O")
        [ "$got2" = 2048000 ] || { echo "valid .part miscounted: got=$got2 expected=2048000" >&2; exit 1; }

        # merging 阶段稳定返回总字节
        : > "$O.seg/merging"
        got3=$(vd_have "$O")
        [ "$got3" = 10485760 ] || { echo "merging size wrong: got=$got3 expected=10485760" >&2; exit 1; }
    ' || fail "$B vd_have overflow/merging test failed"

    # 用例 1.3：vd_fetch 在新源不支持 Range 时写 dl.reset 标记
    sh -eu -c '
        TMP="'"$T"'/treset"; mkdir -p "$TMP"
        BASE="https://veradroid.wenjin.jp"
        VD_MIRRORS=""
        . "'"$DL_LIB"'"
        fsize() { [ -f "$1" ] && wc -c < "$1" | tr -d " " || echo 0; }
        vlog() { :; }
        vp_now() { date +%s; }
        vd_pick() { echo "https://veradroid.wenjin.jp/bundle.tar.gz 1"; }
        curl_do() {
            out=""
            while [ $# -gt 0 ]; do
                if [ "$1" = "-o" ]; then out=$2; shift 2; continue; fi
                shift
            done
            [ -n "$out" ] && printf "ok" > "$out"
            return 0
        }
        O="$TMP/bundle.tar.gz"
        mkdir -p "$O.seg"
        echo "10485760 4" > "$O.seg/plan"
        rm -f "$TMP/dl.reset"
        vd_fetch "https://veradroid.wenjin.jp/bundle.tar.gz" "$O" 10485760
        [ -f "$TMP/dl.reset" ] || { echo "dl.reset not created when dropping segments" >&2; exit 1; }
    ' || fail "$B vd_fetch no-range reset marker test failed"
done

# 用例 1.4：bootstrap.sh vd_download 换镜像重试单调性 + 清晰提示
grep -Fq 'du_max_pct' cloud/static/bootstrap.sh || fail "bootstrap.sh missing du_max_pct monotonic guard"
grep -Fq '当前镜像连接异常，正在切换镜像重试' cloud/static/bootstrap.sh || fail "bootstrap.sh missing mirror switch prompt"
grep -Fq '当前源不支持分段续传，已切换来源重新下载' cloud/static/bootstrap.sh || fail "bootstrap.sh missing no-range reset prompt"
grep -Fq '校验未通过，改从主站重下' cloud/static/bootstrap.sh || fail "bootstrap.sh missing parts sha256 retry prompt"

grep -Fq 'dw_max_pct' cloud/static/bootstrap-legacy.sh || fail "bootstrap-legacy.sh missing dw_max_pct monotonic guard"
grep -Fq '当前镜像连接异常，正在切换镜像重试' cloud/static/bootstrap-legacy.sh || fail "bootstrap-legacy.sh missing mirror switch prompt"
grep -Fq '当前源不支持分段续传，已切换来源重新下载' cloud/static/bootstrap-legacy.sh || fail "bootstrap-legacy.sh missing no-range reset prompt"
grep -Fq '校验未通过，改从主站重下' cloud/static/bootstrap-legacy.sh || fail "bootstrap-legacy.sh missing parts sha256 retry prompt"

# 用例 1.5：三份 progress.sh 一致且 vp_step 重置 VP_CELLS=-1
for p in host/pw6/boot/lib/progress.sh host/k49/boot/lib/progress.sh host/legacy/boot/lib/progress.sh; do
    sh -n "$p" || fail "$p syntax error"
    grep -Fq 'VP_PCT=-1; VP_CELLS=-1' "$p" || fail "$p missing VP_CELLS=-1 reset in vp_step"
done
cmp -s host/pw6/boot/lib/progress.sh host/k49/boot/lib/progress.sh || fail "progress.sh pw6 != k49"
cmp -s host/pw6/boot/lib/progress.sh host/legacy/boot/lib/progress.sh || fail "progress.sh pw6 != legacy"

# ---- 2. BlocksPanel「画面增强」一行与三语词条 + cmd.sh 放行校验 ----
BP=android/packages/VeraHome/src/com/veradroid/home/BlocksPanel.java
grep -Fq 'enhanceBox = group("画面增强")' "$BP" || fail "BlocksPanel missing enhanceBox group"
grep -Fq 'DARKEN_LABELS = { "文字加黑：关", "文字加黑：轻", "文字加黑：中", "文字加黑：强" }' "$BP" || fail "BlocksPanel missing DARKEN_LABELS"
grep -Fq 'BLEACH_LABELS = { "背景漂白：关", "背景漂白：轻", "背景漂白：中", "背景漂白：强" }' "$BP" || fail "BlocksPanel missing BLEACH_LABELS"
grep -Fq 'cycleEnhance(true)' "$BP" || fail "BlocksPanel missing darken click handler"
grep -Fq 'cycleEnhance(false)' "$BP" || fail "BlocksPanel missing bleach click handler"
grep -Fq '"KFB_DARKEN"' "$BP" || fail "BlocksPanel missing KFB_DARKEN binding"
grep -Fq '"KFB_BLEACH"' "$BP" || fail "BlocksPanel missing KFB_BLEACH binding"
grep -Fq 'lastEnhanceSetAt' "$BP" || fail "BlocksPanel missing lastEnhanceSetAt bounce guard"

# 确认 enhanceBox 位于 refreshBox 之后、rotBox 之前
l_ref=$(grep -n 'body.addView(refreshBox' "$BP" | head -n1 | cut -d: -f1)
l_enh=$(grep -n 'body.addView(enhanceBox' "$BP" | head -n1 | cut -d: -f1)
l_rot=$(grep -n 'body.addView(rotBox' "$BP" | head -n1 | cut -d: -f1)
[ -n "$l_ref" ] && [ -n "$l_enh" ] && [ -n "$l_rot" ] || fail "BlocksPanel missing section addView lines"
[ "$l_ref" -lt "$l_enh" ] && [ "$l_enh" -lt "$l_rot" ] || fail "enhanceBox order wrong: ref=$l_ref enh=$l_enh rot=$l_rot"

# 验证三份 cmd.sh 均放行 BLEACH 并下发 epd_send BLEACH
for c in host/pw6/boot/lib/cmd.sh host/k49/boot/lib/cmd.sh host/legacy/boot/lib/cmd.sh; do
    sh -n "$c" || fail "$c syntax error"
    grep -Fq 'DARKEN|BLEACH' "$c" || fail "$c missing BLEACH in app display whitelist"
    grep -Fq 'epd_send BLEACH ${KFB_BLEACH:-0}' "$c" || fail "$c missing epd_send BLEACH"
done

# 验证 en.txt 与 ja.txt 三语词条齐全
for k in "画面增强" "文字加黑：关" "文字加黑：轻" "文字加黑：中" "文字加黑：强" "背景漂白：关" "背景漂白：轻" "背景漂白：中" "背景漂白：强"; do
    grep -Fq "${k}	" android/packages/VeraHome/assets/i18n/en.txt || fail "en.txt missing key: $k"
    grep -Fq "${k}	" android/packages/VeraHome/assets/i18n/ja.txt || fail "ja.txt missing key: $k"
done

echo "day14-dl-eink-test OK"
