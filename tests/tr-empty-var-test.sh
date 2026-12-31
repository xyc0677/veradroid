#!/bin/sh
# 安装器的屏幕译文：句子中间的变量取不到时也要能翻。
# vp_tr 的句式要求句子开头和中间的 {0} 至少有一个字（结尾的可以空），变量是空的就整句匹配不上，英文 / 日文界面里显示中文原文。
# 所以可能取不到的变量在代码里写了代替的字（${free_mb:-?}、${FS:-未知}）。这里从安装器里取出真正的那几句，变量清空后翻一遍。
R=$(cd "$(dirname "$0")/.." && pwd); fail=0
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
if command -v busybox >/dev/null 2>&1 && busybox awk 'BEGIN{exit 0}' 2>/dev/null; then
    mkdir $T/bin; printf '#!/bin/sh\nexec busybox awk "$@"\n' > $T/bin/awk; chmod 755 $T/bin/awk; PATH=$T/bin:$PATH; export PATH
fi
one() { # 文件 命令(die|show) 句子里固定的一段
    grep -v '^ *#' "$R/$1" | sed -n "s/.*$2 \(\"[^\"]*$3[^\"]*\"\).*/\1/p" | head -n 1 > $T/q
    [ -s $T/q ] || { echo "FAIL $1：没找到“$3”那一句"; fail=1; return; }
    m=$( FS=; free_mb=; ver=; ic=; DEV_CLASS=; size=; need_mb=581; eval "printf '%s' $(cat $T/q)" )
    if [ "$2" = die ]; then set -- "$1" "$m" "安装失败（代码 21）：$m" "原因：$m" "Update/install failed, nothing changed / 安装失败（代码 21）：$m"
    else set -- "$1" "$m"; fi
    f=$1; shift
    for s in "$@"; do
        for l in en ja; do
            o=$(VP_LANG=$l sh -c ". $T/f.sh; vp_tr \"\$1\"" sh "$s")
            # 中文独有的几个词：译文里还有就是没翻
            case "$o" in "$s"|*什么都没*|*现在只有*|*不能保存*|*正在下载*|*这个安装包*|*未知*) echo "FAIL $f $l：$s => $o"; fail=1 ;; esac
        done
    done
}
for f in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    { sed -n '/^vp_tr() {/,/^}/p' "$R/$f"; sed -n '/^vp_tab() {/,/^}/p' "$R/$f"; } > $T/f.sh
    one $f die '不能保存 Android 的符号链接'
    one $f die '什么都没有删除'
    one $f show '正在下载 VeraDroid'
    case "$f" in */bootstrap.sh) one $f die '类机型编的' ;; esac
done
[ $fail = 0 ] && echo "tr-empty-var-test: ok" || echo "tr-empty-var-test: FAILED"
exit $fail
