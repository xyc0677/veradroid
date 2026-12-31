#!/bin/sh
# perf/resume（冷启动 / 唤醒提速）的静态检查，不需要设备：
#  1 settings_sig：settings_load 读的文件变了（内容 / 有无 / 系统盘挂载）签名就变；没变就一样
#  2 veradroid.sh：第二次 settings_load 只在签名变了时做；wifi_stale_heal 在后台；安装锁 / Mini 检查先看文件在不在
#  3 lowmem_ram：一个进程里只读一次 meminfo，$_mt 照旧赋值
cd "$(dirname "$0")/.." || exit 2
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
fail() { echo "FAIL: $*"; exit 1; }
fn() { awk -v n="$2" '$0 ~ "^" n "\\(\\) \\{" { p = 1 } p { print } p && /^}/ { exit }' "$1"; }
for m in pw6 k49 legacy; do
    B=host/$m/boot
    sh -n $B/veradroid.sh && sh -n $B/lib/settings.sh || fail "$m: syntax"
    # 1
    ( SYS=$T/$m/sys; VD=$T/$m/vd; mkdir -p "$SYS" "$VD/models"
      eval "$(grep '^settings_sig()' $B/lib/settings.sh)"
      command -v stat >/dev/null 2>&1 && stat -c %s "$B/veradroid.sh" >/dev/null 2>&1 || { echo "($m: no GNU/busybox stat -c here, sig checks skipped)"; exit 0; }
      a=$(settings_sig); b=$(settings_sig); [ "$a" = "$b" ] || fail "$m: settings_sig not stable"
      echo KFB_FLASH=6 > $SYS/settings.conf; c=$(settings_sig); [ "$c" != "$b" ] || fail "$m: new settings.conf not seen"
      echo KFB_MODE=1 > $SYS/settings.app; d=$(settings_sig); [ "$d" != "$c" ] || fail "$m: settings.app not seen"
      rm -f $SYS/settings.app; e=$(settings_sig); [ "$e" = "$c" ] || fail "$m: removing settings.app not back to the old signature"
      echo KFB_FLASH=10 > $SYS/settings.conf; f=$(settings_sig); [ "$f" != "$e" ] || fail "$m: changed settings.conf size not seen"
      echo pw5 > $SYS/model; : > $VD/models/pw5.conf; g=$(settings_sig); [ "$g" != "$f" ] || fail "$m: model / model overlay not seen"
    ) || exit 1
    # 2
    grep -q '^settings_load; _vd_slsig=$(settings_sig)$' $B/veradroid.sh || fail "$m: first settings_load does not record the signature"
    grep -q '^\[ -n "$_vd_slsig" \] && \[ "$(settings_sig)" = "$_vd_slsig" \] || settings_load$' $B/veradroid.sh || fail "$m: second settings_load not guarded"
    [ "$(grep -c '^settings_load$' $B/veradroid.sh)" = 0 ] || fail "$m: an unguarded top-level settings_load is left"
    awk '/^storage_mount \|\| \{/ { b = 1 } b && /\}$/ { s = NR; b = 0 } /settings_sig\)" = "\$_vd_slsig" \] \|\| settings_load$/ { if (s && NR > s && NR <= s + 6) ok = 1 } END { exit !ok }' $B/veradroid.sh || fail "$m: guarded settings_load is not right after storage_mount"
    grep -q '^( wifi_stale_heal 2>/dev/null ) </dev/null 3>&- &$' $B/veradroid.sh || fail "$m: wifi_stale_heal still on the start path"
    fn $B/veradroid.sh installer_busy | grep -q '\[ -f $IL/pid \] || continue' || fail "$m: installer_busy forks cat for a missing lock"
    # 3
    ( eval "$(grep '^lowmem_ram()' $B/lib/settings.sh)"
      [ -r /proc/meminfo ] || { echo "($m: no /proc/meminfo, memo check skipped)"; exit 0; }
      awk() { echo x >> $T/awk.calls; command awk "$@"; }
      lowmem_ram; r1=$?; lowmem_ram; r2=$?; lowmem_ram; r3=$?
      [ "$r1" = "$r2" ] && [ "$r2" = "$r3" ] || fail "$m: lowmem_ram not stable"
      [ "$(wc -l < $T/awk.calls | tr -d ' ')" = 1 ] || fail "$m: lowmem_ram read meminfo more than once"
      [ -n "$_mt" ] || fail "$m: lowmem_ram no longer sets \$_mt"
      rm -f $T/awk.calls ) || exit 1
done
echo "perf-resume: ok"
