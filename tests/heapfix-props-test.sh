#!/bin/sh
# memory.sh heap_fix 和 props.sh props_apply 谁说了算（fix/resume-misc）：
# 以前 512 MB 机型 heap_fix 每次开机写 ro.hwui.path_cache_size=4 / r_buffer_cache_size=2（还有 gradient / drop_shadow / text_small），
# models/ram-512.conf 要 2 / 1，props_apply 接着又改回去：build.prop 每次开机被两边来回改。现在：
#  1 models/*.conf（内存档 + 机型）列了的键归 props_apply，结果就是 conf 的值，每个键只有一行
#  2 第二次开机 build.prop 一个字节都不动（inode 不变：heap_fix 值一样就不 sed -i）
#  3 conf 不再列某个键：heap_fix 的默认值留下，props_apply 不拿 props.orig 的旧值还原，之后也稳定
#  4 宿主设置的键（dalvik.vm.heap*）照旧归 heap_fix，conf 写了也不算
# 三条线，256 / 512 / 1024 三档内存。
cd "$(dirname "$0")/.." || exit 2
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
fail() { echo "FAIL: $*"; exit 1; }
# GNU sed -i 语法；macOS 的 BSD sed 包一层
if ! sed --version >/dev/null 2>&1; then sed() { if [ "$1" = -i ]; then shift; command sed -i '' "$@"; else command sed "$@"; fi; }; fi
ino() { ls -i "$1" | awk '{print $1}'; }
val() { grep "^$1=" "$PF" | cut -d= -f2-; }
cnt() { grep -c "^$1=" "$PF"; }

for l in pw6 k49 legacy; do
    B=host/$l/boot
    sh -n $B/lib/memory.sh && sh -n $B/lib/props.sh || fail "$l: syntax"
    for mem in 300000 500000 1000000; do
        c=1024; [ $mem -lt 700000 ] && c=512; [ $mem -lt 400000 ] && c=256
        ( D=$T/$l-$mem; R=$D/root; SYS=$D/sys; VD=$D/vd; W=$D/w
          mkdir -p $R/system $SYS $VD $W; cp -R host/$l/models $VD/models
          printf 'MemTotal:       %s kB\n' $mem > $D/meminfo
          printf 'ro.vd.image=test1\nro.product.model=VeraDroid\nro.hwui.path_cache_size=32\ndalvik.vm.heapgrowthlimit=128m\ndalvik.vm.heapsize=256m\n' > $R/system/build.prop
          PF=$R/system/build.prop
          t() { :; }; CPU_CORES=1; COMPILE_BIG_LOW=on
          eval "$(command sed "s|/proc/meminfo|$D/meminfo|g" $B/lib/memory.sh)"
          eval "$(command sed "s|/proc/meminfo|$D/meminfo|g" $B/lib/props.sh)"
          heap_va_fix() { :; }
          boot() { heap_fix; props_apply; }
          want=$(props_want)
          [ -n "$want" ] || fail "$l/$c: models/ram-$c.conf gives no props"
          # 1
          boot
          for kv in $want; do
              k=${kv%%=*}
              case "$k" in dalvik.vm.heap*|ro.sf.lcd_density|ro.config.max_starting_bg) continue ;; esac
              [ "$(val $k)" = "${kv#*=}" ] || fail "$l/$c: $k=$(val $k) after boot, models conf wants ${kv#*=}"
              [ "$(cnt $k)" = 1 ] || fail "$l/$c: $k has $(cnt $k) lines"
          done
          if [ $c != 1024 ]; then
              [ "$(val ro.hwui.path_cache_size)" = 2 ] && [ "$(val ro.hwui.r_buffer_cache_size)" = 1 ] || fail "$l/$c: path/r_buffer cache $(val ro.hwui.path_cache_size)/$(val ro.hwui.r_buffer_cache_size) (want 2/1)"
          fi
          # 4 宿主键
          [ "$(val dalvik.vm.heapgrowthlimit)" != "" ] || fail "$l/$c: heapgrowthlimit lost"
          # 5 GC 余量（perf/gc）：1 GB 档 heapminfree 8m / heapmaxfree 16m，512 / 256 MB 档 2m / 6m；minfree 不能大于 maxfree
          hmin=$(val dalvik.vm.heapminfree); hmax=$(val dalvik.vm.heapmaxfree)
          if [ $c = 1024 ]; then wmin=8m; wmax=16m; else wmin=2m; wmax=6m; fi
          [ "$hmin/$hmax" = "$wmin/$wmax" ] || fail "$l/$c: heapminfree/heapmaxfree $hmin/$hmax (want $wmin/$wmax)"
          [ "$(cnt dalvik.vm.heapminfree)" = 1 ] && [ "$(cnt dalvik.vm.heapmaxfree)" = 1 ] || fail "$l/$c: heap free keys duplicated"
          kb() { case $1 in *m) echo $((${1%m} * 1024)) ;; *k) echo ${1%k} ;; *) echo $(($1 / 1024)) ;; esac; }
          [ "$(kb $hmin)" -le "$(kb $hmax)" ] || fail "$l/$c: heapminfree $hmin > heapmaxfree $hmax"
          # 2 第二、三次开机不动文件
          i1=$(ino $PF); s1=$(cksum < $PF)
          boot; boot
          [ "$(cksum < $PF)" = "$s1" ] || fail "$l/$c: build.prop changed on a later boot"
          [ "$(ino $PF)" = "$i1" ] || fail "$l/$c: build.prop rewritten (sed -i) on a later boot although nothing changed"
          # 3 conf 不再列 path_cache_size：heap_fix 的默认值留下、稳定
          hfv=$(awk '/^heap_fix\(\)/,/^}/' $B/lib/memory.sh | command sed -n 's/^ *_prop ro\.hwui\.path_cache_size //p' | tr '\n' ' ')
          for f in $VD/models/*.conf; do command sed -i.bak '/^#@prop ro\.hwui\.path_cache_size=/d' $f; done
          boot; v1=$(val ro.hwui.path_cache_size); boot; v2=$(val ro.hwui.path_cache_size)
          [ -n "$v1" ] && [ "$v1" = "$v2" ] || fail "$l/$c: path_cache_size flips after the conf dropped it ($v1 -> $v2)"
          case " $hfv " in *" $v1 "*) ;; *) fail "$l/$c: path_cache_size=$v1 after the conf dropped it, not a heap_fix default ($hfv)" ;; esac
          grep -q '^ro\.hwui\.path_cache_size|' $SYS/props.orig && fail "$l/$c: props.orig still owns path_cache_size"
          i1=$(ino $PF); boot; [ "$(ino $PF)" = "$i1" ] || fail "$l/$c: build.prop rewritten after the conf change settled"
          # 4 conf 写宿主键不算
          printf '# >>> android props\n#@prop dalvik.vm.heapgrowthlimit=999m\n# <<< android props\n' > $VD/models/ram-$c.conf
          boot; [ "$(val dalvik.vm.heapgrowthlimit)" != 999m ] || fail "$l/$c: a models conf overrode the host heap setting"
          exit 0
        ) || exit 1
    done
done
echo "heapfix-props: ok"
