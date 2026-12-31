#!/bin/sh
# S2/S3：512 MB 的 chroot 机型（PW5 5.16 / KT6 5.17 / 老机型，没有 PID 命名空间，返回 Kindle 一律完全退出）每次再进入都是冷启动。
# PW5 模拟器上冷启动的宿主准备段里两处白等：
#  1. stale_clean → chroot_pids 每个进程起一个 readlink（229 个进程 2.0 秒）：改成一个 ls -l 列出全部 /proc/*/root；
#     Android 在跑时容器进程只认得出路径（stat 的设备号 inode 对不上），这一条不能省，只能换成一次性的。
#  2. 触摸前端建虚拟设备要等 1–3 秒：冷启动时先起着（INPUT_DEFER_WAIT=1），等它放到容器启动前（input_touch_wait）。
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
for h in pw6 k49; do
    f=host/$h/boot/lib/container.sh; sh -n $f || fail "syntax $f"
    sed -n '/^chroot_pids()/,/^}/p' $f | grep -q 'readlink \$d/root' && sed -n '/^chroot_pids()/,/^}/p' $f | grep -q 'for d in /proc' && fail "$h: chroot_pids still runs one readlink per process"
    # 功能：ls -l 的输出里根是 $R 的认出来，别的（宿主进程、根是 $R 的子目录、名字前缀相同的目录）不认
    ( R=/mnt/base-us/system/veradroid/rootfs
      . $f
      img_loops() { :; }
      ls() { cat <<L
lrwxrwxrwx    1 root     root             0 Dec 18 11:50 /proc/1/root -> /
lrwxrwxrwx    1 root     root             0 Dec 18 11:50 /proc/27846/root -> /mnt/base-us/system/veradroid/rootfs
lrwxrwxrwx    1 root     root             0 Dec 18 11:50 /proc/27900/root -> /mnt/base-us/system/veradroid/rootfs
lrwxrwxrwx    1 root     root             0 Dec 18 11:50 /proc/28000/root -> /mnt/base-us/system/veradroid/rootfs2
lrwxrwxrwx    1 root     root             0 Dec 18 11:50 /proc/28001/root -> /mnt/base-us/system/veradroid/rootfs/system
L
      }
      stat() { case "$*" in *'/proc/'*) : ;; *) echo 1:1 ;; esac; }
      chroot_pids | tr '\n' ' ' ) > $T/cp
    [ "$(cat $T/cp)" = "27846 27900 " ] || fail "$h: chroot_pids found '$(cat $T/cp)', want '27846 27900 '"
done
for h in pw6 k49 legacy; do
    v=host/$h/boot/veradroid.sh; i=host/$h/boot/lib/input.sh
    sh -n $v && sh -n $i || fail "syntax $h"
    grep -q '^input_touch_wait()' $i || fail "$h: input_touch_wait missing"
    awk '/^INPUT_DEFER_WAIT=1/ { d = 1 } d && /^input_start \|\|/ { s = 1 } s && /^INPUT_DEFER_WAIT=$/ { print "ok"; exit }' $v | grep -qx ok || fail "$h: cold start does not defer the touch frontend wait around input_start"
    awk '/input_touch_wait/ && /INPUT_WAIT_PENDING/ { w = NR } /^container_start \|\|/ { print (w && w < NR) ? "ok" : "late"; exit }' $v | grep -qx ok || fail "$h: input_touch_wait not done before container_start"
    # 功能：延后时 input_touch_start 起了前端就返回（不等、KFB_TOUCH 还没设），input_touch_wait 等到虚拟设备后设好
    ( W=$T/w; X=$W/kfb; VD=$T/vd; mkdir -p $W $X $VD/bin; LOG=$T/log
      printf '#!/bin/sh\nexit 0\n' > $VD/bin/veradroid-input; chmod +x $VD/bin/veradroid-input
      t() { echo "$*" >> $LOG; }
      . $i
      input_find() { echo /dev/input/event1; }; input_find_stylus() { :; }; input_find_accel() { :; }; gestures_write() { :; }
      rot_deg() { echo 0; }; rot_args() { :; }; input_cpufreq_arg() { :; }; chmod() { :; }; ln() { :; }; mknod() { :; }; usleep() { :; }
      alive() { return 1; }
      echo 0 > $T/n; input_sysname() { n=$(($(cat $T/n) + 1)); echo $n > $T/n; [ $n -gt 4 ] && { case "$1" in veradroid-touch) echo event7 ;; *) echo event8 ;; esac; }; }   # $(...) 里调：次数记文件
      INPUT_DEFER_WAIT=1; input_touch_start || exit 3
      [ "$INPUT_WAIT_PENDING" = 1 ] && [ -z "$KFB_TOUCH" ] || exit 4
      [ "$(cat $T/n)" = 0 ] || exit 5            # 没有等
      INPUT_DEFER_WAIT=; input_touch_wait
      [ "$KFB_TOUCH" = /dev/input/event7 ] && [ "$KFB_KEYS_VIRT" = /dev/input/event8 ] && [ -z "$INPUT_WAIT_PENDING" ] || exit 6
      # 不延后（看门狗重启触摸前端等）：照旧当场等完
      unset KFB_TOUCH; echo 0 > $T/n; input_touch_start && [ "$KFB_TOUCH" = /dev/input/event7 ] || exit 7
    ) || fail "$h: deferred touch frontend wait broken (step $?)"
done
echo "PASS reenter-cold-fast"
