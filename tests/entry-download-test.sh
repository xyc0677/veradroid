#!/bin/sh
# 联网入口下载安装器（vd_dlbs，tools/entry/dlbs.sh）：自己控制重试（主站、镜像交替最多 4 次、总时长有上限）、每次尝试前在屏幕上
# 说第几次 / 哪条线路 / 等了多久、失败时给出 curl 退出码和一句人话、下回来的半截脚本或登录页不执行（反馈 #597 / #598）。
# 用假的 curl（按次返回退出码 / 内容 / 耗时）和假的时钟。有 busybox 就用 busybox ash 跑那一段（Kindle 上就是它），没有就用 $SH / sh。
cd "$(dirname "$0")/.." || exit 1
fail=0; F() { echo "FAIL $*"; fail=1; }
eq() { [ "$2" = "$3" ] || F "$1: 期望 [$2] 得到 [$3]"; }
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
RUN=${SH:-sh}; if command -v busybox >/dev/null 2>&1 && busybox ash -c 'exit 0' 2>/dev/null; then RUN="busybox ash"; fi
echo "用 $RUN 跑"
SRC=tools/entry/dlbs.sh
sh -n $SRC || F "$SRC 语法"

# ---- 假的 curl：$T/plan 每行一次调用 “退出码 耗时秒 内容(ok|half|portal|none)”；参数记到 $T/calls；时钟 $T/now 往前拨 ----
mkdir -p $T/bin
cat > $T/bin/curl <<'S'
#!/bin/sh
n=$(cat "$FT/n" 2>/dev/null || echo 0); n=$((n + 1)); echo $n > "$FT/n"
echo "$*" >> "$FT/calls"
set -- $(sed -n "${n}p" "$FT/plan"); rc=${1:-7}; dur=${2:-1}; what=${3:-none}
out=; prev=; for a in $(tail -1 "$FT/calls"); do [ "$prev" = -o ] && out=$a; prev=$a; done
echo $(( $(cat "$FT/now") + dur )) > "$FT/now"
case "$what" in
    ok) printf '#!/bin/sh\necho installer\n' > "$out" ;;
    half) printf '#!/bin/sh\nif true; then\n  echo cut' > "$out" ;;
    portal) printf '<html><body>Please log in</body></html>\n' > "$out" ;;
    empty) : > "$out" ;;
esac
exit $rc
S
chmod 755 $T/bin/curl
cat > $T/h.sh <<'S'
date() { cat "$FT/now"; }
sleep() { :; }
vd_dl_note() { echo "ZH $1" >> "$FT/notes"; echo "EN $2" >> "$FT/notes"; }
. "$SRCF"
vd_dl_bs https://main.example/bootstrap.sh https://mirror.example/bootstrap.sh "$FT/out.sh" > "$FT/log" 2>&1; rc=$?
[ $rc = 0 ] || vd_dl_why $rc
[ $rc = 0 ] && { DW_ZH=; DW_EN=; }
echo "rc=$rc tries=$VD_DL_TRIES secs=$VD_DL_SECS file=$([ -s "$FT/out.sh" ] && echo yes || echo no) why=${DW_ZH:-}/${DW_EN:-}"
S
run() { # plan 行… -> 结果行
    rm -f $T/n $T/calls $T/notes $T/out.sh $T/log; echo 1000 > $T/now; printf '%s\n' "$@" > $T/plan
    FT=$T SRCF=$PWD/$SRC PATH=$T/bin:$PATH $RUN $T/h.sh
}
urls() { sed 's/.*\(https:[^ ?]*\).*/\1/' $T/calls | sed 's#https://\([a-z]*\).*#\1#' | tr '\n' ' '; }
mts() { sed 's/.*--max-time \([0-9]*\).*/\1/' $T/calls | tr '\n' ' '; }

# 1. 第一次就成功
eq "第一次成功" "rc=0 tries=1 secs=3 file=yes why=/" "$(run '0 3 ok')"
eq "第一次成功：只写一次提示" "ZH VeraDroid：正在下载安装器…
EN VeraDroid: downloading the installer..." "$(cat $T/notes)"
c=$(cat $T/calls)
case "$c" in *--retry*) F "还在用 curl --retry: $c" ;; esac
for w in "--connect-timeout 15" "--max-time 80" "--speed-limit 1000" "--speed-time 30" "-fsSL" "https://main.example/bootstrap.sh?t="; do case "$c" in *"$w"*) ;; *) F "curl 参数里没有 $w: $c" ;; esac; done

# 2. 主站失败、镜像成功
eq "主站失败镜像成功" "rc=0 tries=2 secs=17 file=yes why=/" "$(run '6 15 none' '0 2 ok')"
eq "主站失败镜像成功：线路" "main mirror " "$(urls)"
grep -q '^ZH VeraDroid：正在下载安装器…（第 2 次，镜像线路，已等 15 秒。上次：解析不了域名（DNS））$' $T/notes || F "第 2 次的中文提示: $(cat $T/notes)"
grep -q '^EN Downloading installer: try 2/4, mirror, 15 s (last: curl 6) *$' $T/notes || F "第 2 次的英文提示: $(cat $T/notes)"

# 3. 四次都失败：主站、镜像交替；退出码是最后一次的；总时长不超过上限
eq "四次都超时" "rc=28 tries=4 secs=320 file=no why=超时（网络太慢或没有响应）/timed out, network too slow or silent" "$(run '28 80' '28 80' '28 80' '28 80')"
eq "四次都超时：线路" "main mirror main mirror " "$(urls)"
eq "四次都超时：单次上限" "80 80 80 80 " "$(mts)"
eq "四次都超时：提示 4 次" 4 "$(grep -c '^ZH' $T/notes)"
grep -q '^EN Downloading installer: try 4/4, mirror, 240 s (last: curl 28) *$' $T/notes || F "第 4 次的英文提示: $(cat $T/notes)"
# curl 自己超了时（每次 110 秒）：第 4 次只给剩下的时间；再慢就不试第 4 次。上限 330 秒 + 最后一次自己的超时
eq "curl 超时不准：收紧最后一次" "rc=28 tries=4 secs=420 file=no why=超时（网络太慢或没有响应）/timed out, network too slow or silent" "$(run '28 100' '28 100' '28 100' '28 120')"
eq "收紧最后一次：单次上限" "80 80 80 30 " "$(mts)"
eq "预算用完就不再试" "rc=7 tries=3 secs=345 file=no why=连不上服务器/cannot connect to the server" "$(run '7 115' '7 115' '7 115' '0 1 ok')"
r=$(VD_DL_BUDGET=100 run '7 60' '7 60' '0 1 ok'); eq "VD_DL_BUDGET 可调" "rc=7 tries=2 secs=120 file=no why=连不上服务器/cannot connect to the server" "$r"
eq "VD_DL_BUDGET：第 2 次只给 40 秒" "80 40 " "$(mts)"

# 4. 下回来的不是完整脚本：半截、登录页、空文件都不留、不执行；后面拿到完整的就成功
eq "半截脚本四次" "rc=97 tries=4 secs=8 file=no why=下载回来的不是完整的安装脚本（半截文件或上网登录页）/got a truncated file or a login page" "$(run '0 2 half' '0 2 half' '0 2 half' '0 2 half')"
eq "登录页四次" "rc=97 tries=4 secs=4 file=no why=下载回来的不是完整的安装脚本（半截文件或上网登录页）/got a truncated file or a login page" "$(run '0 1 portal' '0 1 portal' '0 1 portal' '0 1 portal')"
eq "空文件后成功" "rc=0 tries=3 secs=3 file=yes why=/" "$(run '0 1 empty' '0 1 half' '0 1 ok')"
grep -q '（第 2 次，镜像线路，已等 1 秒。上次：下载回来的不是完整的安装脚本' $T/notes || F "脚本不完整的提示: $(cat $T/notes)"

# 5. 各种退出码的人话
for p in "6:DNS" "7:cannot connect" "28:timed out" "35:TLS" "60:TLS" "22:server returned" "56:dropped" "23:/tmp" "99:download failed"; do
    r=$($RUN -c ". $PWD/$SRC; vd_dl_why ${p%%:*}; echo \"\$DW_EN|\$DW_ZH\""); case "$r" in *"${p#*:}"*) ;; *) F "vd_dl_why ${p%%:*}: $r" ;; esac
    [ -n "${r#*|}" ] || F "vd_dl_why ${p%%:*}: 没有中文"
done
# 英文提示交给 eips：不能有老固件画不出的字符（! # $ % ' ; \ ^ ` { }）
run '6 1' '7 1' '28 1' '0 1 portal' >/dev/null; grep '^EN' $T/notes | grep -q "[#\$%';^\`{}!\\\\]" && F "英文提示里有 eips 画不出的字符: $(grep '^EN' $T/notes)"

# 6. 五个入口（和三份 KUAL 副本）都用这一段，内容一字不差；不再有自己的 curl --retry 下载
python3 tools/entry/sync-dlbs.py --check >/dev/null 2>&1 || F "入口里的 vd_dlbs 和 $SRC 不一致（跑 python3 tools/entry/sync-dlbs.py）"
for f in cloud/static/VeraDroid.sh cloud/static/VeraDroid-Experimental.sh cloud/static/VeraDroid-Legacy.sh cloud/static/VeraDroid-Factory.sh kual/VeraDroid/install.sh; do
    sed -n '/^# BEGIN vd_dlbs/,/^# END vd_dlbs/p' $f | cmp -s - $SRC || F "$f: vd_dlbs 不一致"
    grep -v '^#' $f | grep -q 'curl.*--retry' && F "$f: 还有 curl --retry"
    grep -q '^vd_dl_bs "\$B' $f || F "$f: 没有调用 vd_dl_bs"
    grep -q '^vd_dl_note() ' $f || F "$f: 没有定义 vd_dl_note"
    grep -q 'curl \$rc' $f || F "$f: 失败画面上没有 curl 退出码"
    grep -q 'VD_DL_TRIES' $f && grep -q 'VD_DL_SECS' $f || F "$f: 失败画面上没有次数 / 时长"
    grep -q 'installer already running' $f || [ $f = cloud/static/VeraDroid.sh ] || [ $f = cloud/static/VeraDroid-Factory.sh ] || F "$f: 安装中再点的拦截没了"
done
for f in host/pw6/kual/install.sh host/k49/kual/install.sh host/legacy/kual/install.sh; do cmp -s kual/VeraDroid/install.sh $f || F "$f 和 kual/VeraDroid/install.sh 不一样"; done
[ $fail = 0 ] && echo "entry-download: PASS"; exit $fail
