#!/bin/sh
# 安装器 / 管理脚本的屏幕译文（vp_tr）：以变量开头的句式（“{0}  ·  完成”“{0} / {1} MB · 已用 {2}”）在 BusyBox awk 上也要能翻。
# BusyBox awk 的 index(s, "") 返回 0，mawk 和 macOS 的 awk 返回 1：以前只在后两种上测，Kindle 上英文界面的步骤清单一直是中文
# （走查 12-23 截图 x2_P19：“建系统盘 · 完成”“121.0 / 125.0 MB · 已用 1:26”）。有 busybox 就用它的 awk 跑，没有就用系统的。
R=$(cd "$(dirname "$0")/.." && pwd); fail=0
ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
AWKNOTE="系统 awk"
if command -v busybox >/dev/null 2>&1 && busybox awk 'BEGIN{exit 0}' 2>/dev/null; then
    mkdir $T/bin; printf '#!/bin/sh\nexec busybox awk "$@"\n' > $T/bin/awk; chmod 755 $T/bin/awk; PATH=$T/bin:$PATH; export PATH; AWKNOTE="BusyBox awk"
fi
echo "用 $AWKNOTE（index(\"abc\",\"\") = $(awk 'BEGIN{print index("abc","")}')）"
for f in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh host/manager/veradroid-manager.sh; do
    F=$R/$f
    grep -q 'if (f\[1\] != "" && index(s, f\[1\]) != 1) continue' "$F" && ok "$f：空前缀不再交给 index" || bad "$f：还是直接 index(s, f[1])"
    case "$f" in
    host/manager/*)   # 管理脚本用的是 mgr_tr / mgr_tab，句式不同：“{0}（续）”
        awk '/^mgr_tr\(\) \{/,/^}/' "$F" > $T/m.sh; awk '/^mgr_tab\(\) \{/,/^}/' "$F" >> $T/m.sh
        grep -q '^mgr_tr' $T/m.sh && grep -q '^mgr_tab' $T/m.sh || { bad "$f：没取到 mgr_tr / mgr_tab"; continue; }
        m1=$(MGR_LANG=en VD_LANG=en sh -c "mgr_lang() { echo en; }; . $T/m.sh; mgr_tr 'XYZ（续）'" 2>/dev/null)
        [ "$m1" = "XYZ (cont.)" ] && ok "$f：$m1" || bad "$f：“{0}（续）”翻成了：$m1"
        continue ;;
    esac
    awk '/^vp_tr\(\) \{/,/^}/' "$F" > $T/f.sh; awk '/^vp_tab\(\) \{/,/^}/' "$F" >> $T/f.sh
    grep -q '^vp_tr' $T/f.sh && grep -q '^vp_tab' $T/f.sh || { bad "$f：没取到 vp_tr / vp_tab"; continue; }
    grep -q '^{0}  ·  完成	' $T/f.sh || { echo "跳过 $f 的句式检查（译文表里没有步骤清单的句式）"; continue; }
    out=$(VP_LANG=en sh -c ". $T/f.sh; vp_tr '解压安装包  ·  完成'; echo; vp_tr '安装系统  ·  正在进行'; echo; vp_tr '121.0 / 125.0 MB · 已用 1:26'; echo; vp_tr '第 6 步 / 共 7 步'; echo; vp_tr '已用 1:26'" 2>/dev/null)
    l1=$(printf '%s\n' "$out" | sed -n 1p); l2=$(printf '%s\n' "$out" | sed -n 2p); l3=$(printf '%s\n' "$out" | sed -n 3p); l4=$(printf '%s\n' "$out" | sed -n 4p); l5=$(printf '%s\n' "$out" | sed -n 5p)
    case "$l1" in *[!\ -~·]*) bad "$f：“步骤 · 完成”没翻：$l1" ;; *Done*) ok "$f：$l1" ;; *) bad "$f：“步骤 · 完成”翻成了：$l1" ;; esac
    case "$l2" in *"In progress"*) case "$l2" in *安装*|*进行*) bad "$f：“正在进行”只翻了一半：$l2" ;; *) ok "$f：$l2" ;; esac ;; *) bad "$f：“步骤 · 正在进行”没翻：$l2" ;; esac
    case "$l3" in "121.0 / 125.0 MB · 1:26 elapsed") ok "$f：$l3" ;; *) bad "$f：“x / y MB · 已用 t”翻成了：$l3" ;; esac
    [ "$l4" = "Step 6 of 7" ] && ok "$f：$l4" || bad "$f：不以变量开头的句式坏了：$l4"
    [ "$l5" = "1:26 elapsed" ] && ok "$f：$l5" || bad "$f：“已用 t”翻成了：$l5"
    zh=$(VP_LANG=zh sh -c ". $T/f.sh; vp_tr '解压安装包  ·  完成'" 2>/dev/null)
    [ "$zh" = "解压安装包  ·  完成" ] && ok "$f：中文界面原样" || bad "$f：中文界面被改了：$zh"
done
[ $fail = 0 ] && echo "vp-tr-busybox-test: ok" || echo "vp-tr-busybox-test: FAILED"
exit $fail
