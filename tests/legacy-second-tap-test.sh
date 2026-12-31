#!/bin/sh
# 老机型安装的“点两次才装”（2026-12-22，#420）：四个入口（KUAL、VeraDroid-Legacy / Offline / Experimental）里的同一段逻辑。
#  - 10 秒到 5 分钟内的第二次点才放行；点早了保留第一次的时间并在画面上说明；过期、换了开机要重新确认
#  - 已经装着的机器更新不用点两次
#  - 又点了一次时，前一次的画面不再重画
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
n=0
for S in kual/VeraDroid/install.sh cloud/static/VeraDroid-Legacy.sh cloud/static/VeraDroid-Offline.sh cloud/static/VeraDroid-Experimental.sh; do
    n=$((n + 1)); D=$T/$n; mkdir -p "$D/bu" "$D/proc/sys/kernel/random" "$D/etc"
    echo "Kindle 5.16.2.1.1 (1)" > "$D/etc/prettyversion.txt"
    { cat <<'STUB'
screen() { printf '%s\n' "$@" ${EN:+"EN=$EN"} >> "$D/screen"; echo "--draw--" >> "$D/screen"; }
sync() { :; }
sleep() { [ -z "${ON_SLEEP:-}" ] || eval "$ON_SLEEP"; }
EMU="4.1 test"; EMU_EN="kernel 4.1"
STUB
      awk '/^    CF=\/mnt\/base-us\/veradroid\/state\/confirm/ { p = 1 } p && /^fi$/ { exit } p' "$S"
      echo 'echo "PROCEED ok=${VD_EMUONLY_OK:-}"'
    } | sed -e "s#/mnt/base-us#$D/bu#g" -e "s#/proc/#$D/proc/#g" -e "s#/etc/pretty#$D/etc/pretty#g" > "$D/s.sh"
    grep -q 'waiting for the second tap' "$D/s.sh" || { F "$S: confirm block not found"; continue; }
    tap() { # uptime boot_id 期望 yes|no [画面上要有的字]
        echo "$1.00 1.00" > "$D/proc/uptime"; echo "$2" > "$D/proc/sys/kernel/random/boot_id"; : > "$D/screen"
        o=$(D=$D VD_EMUONLY_OK='' sh "$D/s.sh" 2>&1)
        case "$o" in *"PROCEED ok=1"*) g=yes ;; *PROCEED*) g=bad ;; *) g=no ;; esac
        [ "$g" = "$3" ] || F "$S: tap at $1 ($2): got $g, want $3: $o"
        [ -z "${4:-}" ] || grep -q "$4" "$D/screen" || F "$S: tap at $1: screen lacks '$4'"
        [ -n "${4:-}" ] || ! grep -q -e '点得太快' -e '已过期' "$D/screen" || F "$S: tap at $1: unexpected note"
    }
    tap 1000 b1 no                      # 第一次
    grep -q '现在还没有开始安装' "$D/screen" || F "$S: first screen does not say that nothing is installed yet"
    [ "$(grep -c -e '--draw--' "$D/screen")" = 4 ] || F "$S: explanation not redrawn 4 times"
    case "$o" in *"no second tap yet: nothing installed"*) ;; *) F "$S: log does not say that nothing was installed" ;; esac
    tap 1004 b1 no '请等 6 秒'           # 点早了
    grep -q 'TOO SOON: wait 6 s' "$D/screen" || F "$S: no English note for eips"
    tap 1010 b1 yes                     # 从第一次算起满 10 秒
    tap 1012 b1 no                      # 用掉了，重新开始
    tap 1312 b1 yes                     # 300 秒整
    tap 2000 b1 no; tap 2301 b1 no '上次点击是 5 分钟前'
    tap 2320 b2 no                      # 重启过
    tap 2310 b2 no                      # uptime 倒退也不放行
    echo 'install b2 junk' > "$D/bu/veradroid/state/confirm"; tap 2400 b2 no
    echo 'factory b2 2380' > "$D/bu/veradroid/state/confirm"; tap 2400 b2 no   # 别的操作的确认不算
    # 第一次的画面还在时又点了一次：前一次只画了一遍就停
    rm -f "$D/bu/veradroid/state/confirm"
    ON_SLEEP="echo 'install b2 2500 other' > $D/bu/veradroid/state/confirm"; export ON_SLEEP; tap 2500 b2 no; unset ON_SLEEP
    [ "$(grep -c -e '--draw--' "$D/screen")" = 1 ] || F "$S: old run keeps drawing over the newer one"
    [ "$(cat "$D/bu/veradroid/state/confirm")" = 'install b2 2500 other' ] || F "$S: old run touched the newer record"
    # 只有目录、没有系统镜像 = 没装好，还要确认；都在 = 更新，直接放行
    rm -f "$D/bu/veradroid/state/confirm"; mkdir -p "$D/bu/veradroid/boot"; tap 3000 b2 no
    rm -f "$D/bu/veradroid/state/confirm"; : > "$D/bu/veradroid-sys.img"; tap 3100 b2 yes
done
[ "$fail" = 0 ] && echo "PASS legacy-second-tap-test"
exit "$fail"
