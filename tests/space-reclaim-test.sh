#!/bin/sh
# 2026-11-29 用户报告：卸载以后分区空间没放出来，重新安装又占了 2 GB（只剩 2 GB 可用）。
# 这里把能在 Mac / 电脑上验证的部分都验证了（假的文件树 + 假的 losetup / umount / df，不碰任何真机、不起模拟器）：
#   1. 残留空间回收块 vd_reclaim 在 host/*/boot/lib/reclaim.sh、两个安装器、VeraDroid-Reclaim.sh、KUAL 的 reclaim.sh 里一字不差；
#   2. 删了但还被 loop 抓着的镜像（backing_file 以 " (deleted)" 结尾）会被摘掉，活的镜像、别的文件、Android 在跑时不动；
#   3. $SYS.pre-ext4.* 的系统部分、半截安装 / 没装时留下的系统部分被清掉，书 / data/data / 备份 / KEEP / documents 一个字节都不动；
#   4. 下面有挂载的目录不删；5. 安装器在建系统盘（分配）之前调用 vd_reclaim；建盘被打断时 vd_cleanup 删半截镜像；
#   6. 卸载：镜像还被 loop 抓着时不删（空间放不出来），摘得掉才删；结尾写出 Kindle 可用空间前后；低空间留镜像时缩小镜像；
#   7. 菜单 / 入口：KUAL 有“清理残留空间”，卸载删 KUAL 菜单时带上 reclaim.sh，cmd.sh 有 reclaim 命令。
cd "$(dirname "$0")/.." || exit 2
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail=0
bad() { echo "FAIL $*"; fail=1; }

# ---- 1. 同一块 ----
blk() { sed -n '/^# BEGIN vd_reclaim$/,/^# END vd_reclaim$/p' "$1"; }
ref=host/pw6/boot/lib/reclaim.sh
[ -n "$(blk $ref)" ] || bad "$ref has no vd_reclaim block"
for f in host/k49/boot/lib/reclaim.sh host/legacy/boot/lib/reclaim.sh cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh cloud/static/VeraDroid-Reclaim.sh \
         host/pw6/kual/reclaim.sh host/k49/kual/reclaim.sh host/legacy/kual/reclaim.sh kual/VeraDroid/reclaim.sh; do
    [ -f "$f" ] || { bad "$f missing"; continue; }
    [ "$(blk "$f")" = "$(blk $ref)" ] || bad "$f: vd_reclaim block differs from $ref"
    sh -n "$f" || bad "$f: syntax"
done
for f in host/pw6/kual/reclaim.sh host/k49/kual/reclaim.sh host/legacy/kual/reclaim.sh kual/VeraDroid/reclaim.sh; do
    cmp -s "$f" cloud/static/VeraDroid-Reclaim.sh || bad "$f differs from cloud/static/VeraDroid-Reclaim.sh"
done
for k in host/pw6/kual host/k49/kual host/legacy/kual kual/VeraDroid; do
    python3 -I -c 'import json,sys; m=json.load(open(sys.argv[1], encoding="utf-8")); its=m["items"][0]["items"]; assert any("reclaim.sh" in i["params"] for i in its)' "$k/menu.json" 2>/dev/null || bad "$k/menu.json has no reclaim entry"
done

# ---- 7. 卸载删 KUAL 菜单带上 reclaim.sh，安装器给它 x 位，cmd.sh 有 reclaim 命令 ----
for l in pw6 k49 legacy; do
    grep -q '"\$uK/reclaim.sh"' host/$l/boot/uninstall.sh || bad "$l uninstall.sh does not remove the KUAL reclaim.sh (the menu dir would stay behind)"
    grep -q '^        reclaim) ' host/$l/boot/lib/cmd.sh || bad "$l cmd.sh has no reclaim command"
done
for b in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    grep -q '"\$_kd/reclaim.sh"' $b || bad "$b does not chmod the KUAL reclaim.sh"
done

# ---- 5. 安装器：回收在建系统盘之前；建盘被打断就删半截镜像 ----
for b in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    r=$(grep -n '^vd_reclaim auto' $b | head -1 | cut -d: -f1)
    c=$(grep -nF 'truncate -s ${IMGMB}M "$SYSTEM_IMG"' $b | head -1 | cut -d: -f1)
    [ -n "$r" ] && [ -n "$c" ] && [ "$r" -lt "$c" ] || bad "$b: vd_reclaim auto must run before the system image is allocated (reclaim line '$r', create line '$c')"
    grep -q 'VD_IMG_FRESH=1' $b && grep -q 'VD_IMG_FRESH=0' $b || bad "$b: no VD_IMG_FRESH guard around image creation"
    grep -q 'vd_cleanup().*VD_IMG_FRESH' $b || bad "$b: vd_cleanup does not drop a half-created image"
done

# ---- 2/3/4. 假环境里跑 vd_reclaim ----
mkenv() { # 名字：每个场景一套新的假根目录
    E=$T/$1; rm -rf "$E"; mkdir -p "$E/top/veradroid/state" "$E/top/veradroid/logs" "$E/top/veradroid/backup" "$E/top/system" "$E/sysblock" "$E/proc" "$E/shm" "$E/bin"
    : > "$E/proc/mounts"; : > "$E/proc/swaps"; echo 800000 > "$E/free"
    cat > "$E/bin/df" <<EOF
#!/bin/sh
echo "Filesystem 1K-blocks Used Available Use% Mounted on"
echo "/dev/mapper/a-very-long-device-name-that-wraps"
echo "   4000000 1000000 \$(cat "$E/free") 40% /mnt/base-us"
EOF
    cat > "$E/bin/losetup" <<EOF
#!/bin/sh
echo "losetup \$*" >> "$E/calls"
[ "\$1" = -d ] || exit 0
n=\${2##*/}; case \$n in [0-9]*) n=loop\$n ;; esac
[ -e "$E/pinned/\$n" ] && exit 1
rm -f "$E/sysblock/\$n/loop/backing_file"
exit 0
EOF
    cat > "$E/bin/umount" <<EOF
#!/bin/sh
echo "umount \$*" >> "$E/calls"
case "\$1" in */vd-reclaim-mnt.*) rm -rf "\$1"/* ;; esac     # the fake mount copied a tree in there
exit 0
EOF
    # Mac 的 stat 没有 -c：只翻译这个脚本用到的 -c %s（文件大小）
    cat > "$E/bin/stat" <<'EOF2'
#!/bin/sh
if [ "$1" = -c ] && [ "$2" = %s ]; then wc -c < "$3" | tr -d ' '; exit 0; fi
[ "$(uname -s)" = Linux ] && exec /usr/bin/stat "$@"
exit 1
EOF2
    chmod +x "$E/bin/df" "$E/bin/losetup" "$E/bin/umount" "$E/bin/stat"; : > "$E/calls"
}
loopfile() { mkdir -p "$E/sysblock/$1/loop"; printf '%s\n' "$2" > "$E/sysblock/$1/loop/backing_file"; }
run() { # 模式 [额外设置]：在子 shell 里 source 块再跑
    ( PATH="$E/bin:$PATH"; VD_TOP="$E/top"; VDR_SYSBLOCK="$E/sysblock"; VDR_PROC="$E/proc"; VDR_SHM="$E/shm"; export PATH VD_TOP VDR_SYSBLOCK VDR_PROC VDR_SHM
      . "$T/block.sh"
      vdr_loopdev() { echo /dev/loop/${1#loop}; }   # the Kindle has /dev/loop/N only; a Linux box with /dev/loopN would pick that node and the expected call lines would differ
      vd_reclaim "${1:-auto}"; echo "FREED_MB=$VDR_FREED_MB" ) > "$E/out" 2>&1
}
blk $ref > "$T/block.sh"

# 2. loop
mkenv loop
loopfile loop3 "/mnt/base-us/veradroid-sys.img (deleted)"
loopfile loop4 "/mnt/base-us/veradroid-sys.img"
loopfile loop5 "/mnt/us/other.img (deleted)"
echo "/dev/loop/3 /mnt/base-us/system/veradroid ext4 rw 0 0" > "$E/proc/mounts"
run auto
grep -q 'losetup -d /dev/loop/3' "$E/calls" || bad "loop: the deleted image's loop3 was not detached ($(cat "$E/calls" | tr '\n' ';'))"
grep -q 'umount /mnt/base-us/system/veradroid' "$E/calls" || bad "loop: the mount on the deleted image was not unmounted"
grep -q 'loop4\|/dev/loop/4\|loop5\|/dev/loop/5' "$E/calls" && bad "loop: touched a live image or somebody else's loop"
[ -s "$E/sysblock/loop4/loop/backing_file" ] || bad "loop: the live image's loop4 was detached"
mkenv loop-up
loopfile loop3 "/mnt/base-us/veradroid-sys.img (deleted)"; echo $$ > "$E/shm/pid"
run auto
grep -q 'losetup -d' "$E/calls" && bad "loop: detached while Android is running"
mkenv loop-pinned
loopfile loop3 "/mnt/base-us/veradroid-sys.img (deleted)"; mkdir -p "$E/pinned"; : > "$E/pinned/loop3"
run auto
grep -q 'still holds the deleted system image' "$E/out" || bad "loop-pinned: no message that loop3 stays attached"

# 3. pre-ext4：系统部分删，书和应用数据留
mkenv pre
P=$E/top/system/veradroid.pre-ext4.20261101-000000
mkdir -p "$P/rootfs/system" "$P/data/media/0" "$P/data/data/com.app" "$P/data/dalvik-cache" "$P/host.bak.1"
echo book > "$P/data/media/0/book.epub"; echo acct > "$P/data/data/com.app/acct.db"; : > "$P/rootfs/system/big"; : > "$P/vdswap.img"; : > "$P/data/dalvik-cache/x.dex"
P2=$E/top/system/veradroid.pre-ext4.20261102-000000
mkdir -p "$P2/rootfs/system" "$P2/data/media/0"; echo b2 > "$P2/data/media/0/b2.epub"; : > "$P2/rootfs/system/big"
echo "x $P2/rootfs/proc proc rw 0 0" > "$E/proc/mounts"
run auto
[ -e "$P/rootfs" ] && bad "pre-ext4: rootfs left behind"
[ -e "$P/vdswap.img" ] && bad "pre-ext4: vdswap.img left behind"
[ -e "$P/data/dalvik-cache" ] && bad "pre-ext4: dalvik-cache left behind"
[ -e "$P/host.bak.1" ] && bad "pre-ext4: host.bak left behind"
[ "$(cat "$P/data/media/0/book.epub" 2>/dev/null)" = book ] || bad "pre-ext4: the books were touched"
[ "$(cat "$P/data/data/com.app/acct.db" 2>/dev/null)" = acct ] || bad "pre-ext4: app data was touched"
[ -e "$P2/rootfs/system/big" ] || bad "pre-ext4: deleted a rootfs that has a mount under it"
grep -q 'skip .*something is mounted' "$E/out" || bad "pre-ext4: no log line for the skipped mount"
[ "$(cat "$P2/data/media/0/b2.epub" 2>/dev/null)" = b2 ] || bad "pre-ext4: books of the second dir touched"

# 4. 系统目录里的残留：没装 / 装了 / 半截
sysleft() { S=$E/top/system/veradroid; mkdir -p "$S/rootfs/system" "$S/rootfs.failed.1" "$S/host.failed.1" "$S/rootfs.bak.1/system" "$S/data/media/0" "$S/data/data/x" "$S/data/dalvik-cache"; : > "$S/vdswap.img"; echo m > "$S/data/media/0/m.epub"; echo d > "$S/data/data/x/d"; }
mkenv notinst; sysleft
run auto
[ -e "$S/rootfs" ] || [ -e "$S/rootfs.bak.1" ] || [ -e "$S/vdswap.img" ] || [ -e "$S/data/dalvik-cache" ] && bad "not installed: system parts left in \$SYS"
[ -e "$S/rootfs.failed.1" ] || [ -e "$S/host.failed.1" ] && bad "not installed: *.failed.* left"
[ "$(cat "$S/data/media/0/m.epub" 2>/dev/null)" = m ] || bad "not installed: books touched"
[ "$(cat "$S/data/data/x/d" 2>/dev/null)" = d ] || bad "not installed: app data touched"
mkenv notinst-hb; sysleft; mkdir -p "$S/host.bak.7"
run auto
[ -e "$S/rootfs/system" ] || bad "not installed but an update to roll back (host.bak): rootfs was deleted"
[ -e "$S/rootfs.failed.1" ] && bad "host.bak case: rootfs.failed not removed"
mkenv inst; sysleft; mkdir -p "$E/top/veradroid/boot"; : > "$E/top/veradroid/boot/veradroid.sh"; echo 1.0 > "$S/version"
run auto
[ -e "$S/rootfs/system" ] && [ -e "$S/rootfs.bak.1/system" ] || bad "installed (auto): rootfs / rootfs.bak must stay"
[ -e "$S/rootfs.failed.1" ] && bad "installed (auto): rootfs.failed not removed"
# audit r108 #12: the fallback copy of the previous version is the only way back when the new one does not boot. It goes only after the updated
# system booted (state/boot-ok newer than the version file) and that was more than a day ago.
run full
[ -e "$S/rootfs/system" ] || bad "installed (full): the running system was deleted!"
[ -e "$S/rootfs.bak.1" ] || bad "installed (full): rootfs.bak removed although the updated system never booted successfully (no boot-ok)"
grep -q 'keeping the previous version' "$E/out" || bad "installed (full): no log line about keeping the fallback copy"
touch -t 202001010000 "$S/version"; touch "$E/top/veradroid/state/boot-ok"
run full
[ -e "$S/rootfs.bak.1" ] || bad "installed (full): rootfs.bak removed on the day of the first successful boot"
touch -t 202001100000 "$E/top/veradroid/state/boot-ok"
run full
[ -e "$S/rootfs/system" ] || bad "installed (full): the running system was deleted!"
[ -e "$S/rootfs.bak.1" ] && bad "installed (full): the old rootfs.bak (leaked ~2 GB per update) was kept after a proven boot"
touch -t 202001200000 "$S/version"; mkdir -p "$S/rootfs.bak.2"
run full
[ -e "$S/rootfs.bak.2" ] || bad "installed (full): a boot-ok older than the version file (new update, not booted yet) must not release the fallback copy"
mkenv inst-up; sysleft; mkdir -p "$E/top/veradroid/boot"; : > "$E/top/veradroid/boot/veradroid.sh"; echo 1.0 > "$S/version"; echo $$ > "$E/shm/pid"
touch -t 202001010000 "$S/version"; touch -t 202001100000 "$E/top/veradroid/state/boot-ok"
run full
[ -e "$S/rootfs.bak.1" ] || bad "Android running: rootfs.bak removed"
mkenv inc; sysleft; touch "$E/top/veradroid/state/install.incomplete"
run full
[ -e "$S/rootfs.failed.1" ] && [ -e "$S/rootfs/system" ] || bad "install.incomplete: must not touch anything"
mkenv sysmnt; sysleft; echo "/dev/loop0 $E/top/system/veradroid ext4 rw 0 0" > "$E/proc/mounts"
run full
[ -e "$S/rootfs.failed.1" ] || bad "SYS is a loop mount: its content does not take Kindle space, must be left alone"

# 备份、书、KEEP、documents：所有模式、所有场景下都不动
mkenv keep; sysleft
B=$E/top/veradroid/backup
mkdir -p "$B/media-keep/0" "$B/media-keep.prev-20261101-000000/0" "$B/user-files" "$E/top/veradroid-user-backup-KEEP-1" "$E/top/vd18-keep" "$E/top/documents" "$E/top/veradroid-media-keep"
echo k > "$B/media-keep/0/k.epub"; echo p > "$B/media-keep.prev-20261101-000000/0/p.epub"; echo u > "$B/user-backup-20261101-000000.tgz"; echo a > "$B/appdata-before-factory-20261101-000000.tgz"
echo K > "$E/top/veradroid-user-backup-KEEP-1/f"; echo v > "$E/top/vd18-keep/f"; echo doc > "$E/top/documents/book.azw3"; echo r > "$E/top/veradroid-media-keep/r.epub"
mkdir -p "$E/top/veradroid/state/install.424242/x"; : > "$E/top/veradroid-sys.img.tmp"
run full
for f in "$B/media-keep/0/k.epub" "$B/media-keep.prev-20261101-000000/0/p.epub" "$B/user-backup-20261101-000000.tgz" "$B/appdata-before-factory-20261101-000000.tgz" \
         "$E/top/veradroid-user-backup-KEEP-1/f" "$E/top/vd18-keep/f" "$E/top/documents/book.azw3" "$E/top/veradroid-media-keep/r.epub"; do
    [ -f "$f" ] || bad "keep: user data / backup gone: ${f#$E/top/}"
done
[ -e "$E/top/veradroid/state/install.424242" ] && bad "stray: the dead installer's temp dir was kept"
[ -e "$E/top/veradroid-sys.img.tmp" ] && bad "stray: the half-written image copy was kept"

# 5. 零碎：活着的安装器的临时目录不删，半截镜像（没有 ext 魔数）删，有 ext 魔数的留，交换文件在用的留
mkenv stray
mkdir -p "$E/top/veradroid/state/install.$$/x" "$E/proc/$$"; printf 'sh\0' > "$E/proc/$$/cmdline"     # curl ... | sh: the command line says nothing (audit r108 #13)
dd if=/dev/zero of="$E/top/veradroid-sys.img" bs=1024 count=4 2>/dev/null
: > "$E/top/veradroid-swap"; : > "$E/top/vdswap.img"; echo "$E/top/vdswap.img file 1 0 -1" > "$E/proc/swaps"
run auto
[ -d "$E/top/veradroid/state/install.$$" ] && : || bad "stray: a running installer's temp dir was removed"
[ -e "$E/top/veradroid-sys.img" ] && bad "stray: an image without a filesystem (interrupted creation) was kept"
[ -e "$E/top/veradroid-swap" ] && bad "stray: unused swap file kept"
[ -e "$E/top/vdswap.img" ] || bad "stray: swap file in use was deleted"
mkenv good-img
dd if=/dev/zero of="$E/top/veradroid-sys.img" bs=1024 count=4 2>/dev/null; printf '\123\357' | dd of="$E/top/veradroid-sys.img" bs=1 seek=1080 conv=notrunc 2>/dev/null
run auto
[ -f "$E/top/veradroid-sys.img" ] || bad "stray: a valid ext image was deleted by the auto pass"

# 6. df 折行
mkenv df; echo 123456 > "$E/free"
fk=$( PATH="$E/bin:$PATH"; VD_TOP="$E/top"; . "$T/block.sh"; vdr_free_kb )
[ "$fk" = 123456 ] || bad "vdr_free_kb parsed '$fk' from a wrapped df line (want 123456)"

# 7. 没装 + 只剩镜像：打不开就不动；缩小的数学和闸（用假的 e2fsck / resize2fs 改超级块）
le32() { printf "$(printf '\\%03o\\%03o\\%03o\\%03o' $(($1 & 255)) $((($1 >> 8) & 255)) $((($1 >> 16) & 255)) $((($1 >> 24) & 255)))"; }
mkimg() { # 文件 总块数 空闲块数（块 4096）
    truncate -s 2048M "$1"
    printf '\123\357' | dd of="$1" bs=1 seek=1080 conv=notrunc 2>/dev/null
    le32 "$2" | dd of="$1" bs=1 seek=$((1024 + 4)) conv=notrunc 2>/dev/null
    le32 "$3" | dd of="$1" bs=1 seek=$((1024 + 12)) conv=notrunc 2>/dev/null
    le32 2 | dd of="$1" bs=1 seek=$((1024 + 24)) conv=notrunc 2>/dev/null
}
mkenv shrink
mkimg "$E/top/veradroid-sys.img" 524288 480000
cat > "$E/bin/e2fsck" <<EOF
#!/bin/sh
echo "e2fsck \$*" >> "$E/calls"; exit 0
EOF
cat > "$E/bin/resize2fs" <<EOF
#!/bin/sh
echo "resize2fs \$*" >> "$E/calls"
mb=\${2%M}; blocks=\$((mb * 256))
printf "\$(printf '\\\\%03o\\\\%03o\\\\%03o\\\\%03o' \$((blocks & 255)) \$(((blocks >> 8) & 255)) \$(((blocks >> 16) & 255)) \$(((blocks >> 24) & 255)))" | dd of="\$1" bs=1 seek=1028 conv=notrunc 2>/dev/null
exit 0
EOF
chmod +x "$E/bin/e2fsck" "$E/bin/resize2fs"
( PATH="$E/bin:$PATH"; VD_TOP="$E/top"; VDR_SYSBLOCK="$E/sysblock"; VDR_PROC="$E/proc"; VDR_SHM="$E/shm"; export PATH VD_TOP VDR_SYSBLOCK VDR_PROC VDR_SHM
  . "$T/block.sh"; vdr_shrink_img ) > "$E/out" 2>&1
sz=$(( $(wc -c < "$E/top/veradroid-sys.img") / 1048576 ))
[ "$sz" -lt 2048 ] && [ "$sz" -ge 384 ] || bad "shrink: image is $sz MB after vdr_shrink_img (want 384..2047, books+metadata fit): $(cat "$E/out")"
grep -q 'resize2fs .*veradroid-sys.img [0-9]*M' "$E/calls" || bad "shrink: resize2fs not called with a size"
# 闸：resize2fs 没真的缩小文件系统（超级块没变）→ 不截文件
mkenv shrink-gate
mkimg "$E/top/veradroid-sys.img" 524288 480000
printf '#!/bin/sh\nexit 0\n' > "$E/bin/e2fsck"; printf '#!/bin/sh\nexit 0\n' > "$E/bin/resize2fs"; chmod +x "$E/bin/e2fsck" "$E/bin/resize2fs"
( PATH="$E/bin:$PATH"; VD_TOP="$E/top"; VDR_SYSBLOCK="$E/sysblock"; VDR_PROC="$E/proc"; VDR_SHM="$E/shm"; export PATH VD_TOP VDR_SYSBLOCK VDR_PROC VDR_SHM
  . "$T/block.sh"; vdr_shrink_img ) > "$E/out" 2>&1
[ "$(( $(wc -c < "$E/top/veradroid-sys.img") / 1048576 ))" = 2048 ] || bad "shrink gate: the file was cut although the filesystem was not shrunk"
# full 模式、没装、镜像打不开：不删
mkenv leftover
mkimg "$E/top/veradroid-sys.img" 524288 480000
run full
[ -f "$E/top/veradroid-sys.img" ] || bad "leftover: an image that could not be opened was deleted"

# full 模式、没装、能只读挂上去看：里面有书 → 缩小不删；没有书 → 删；两种都要把看的时候留下的 loop 摘掉
# （busybox 的 umount 不放 mount -o loop 占的 loop；3.0 内核没有 ext4、也没有 ext3 的 noload，所以 ext4 要失败、noload 那次也不能让整个检查失败）
peek() { # 名字 书的个数 [installed]
    mkenv "$1"
    [ -n "${3:-}" ] && { mkdir -p "$E/top/veradroid/boot"; : > "$E/top/veradroid/boot/veradroid.sh"; }
    mkimg "$E/top/veradroid-sys.img" 524288 480000
    rm -rf "$E/imgtree"; mkdir -p "$E/imgtree/data/media/0"; n=0; while [ "$n" -lt "$2" ]; do echo b$n > "$E/imgtree/data/media/0/b$n.epub"; n=$((n + 1)); done
    [ -n "${PEEK_APPS:-}" ] && mkdir -p "$E/imgtree/data/app/com.jd.app.reader-1" "$E/imgtree/data/data/com.tencent.weread.eink" "$E/imgtree/data/data/com.android.settings"
    [ -n "${PEEK_SYSONLY:-}" ] && mkdir -p "$E/imgtree/data/data/com.android.settings" "$E/imgtree/data/data/com.veradroid.home" "$E/imgtree/data/data/android"
    cat > "$E/bin/mount" <<EOF2
#!/bin/sh
case " \$* " in *" ext4 "*) exit 32 ;; esac
case " \$* " in *noload*) exit 32 ;; esac
for a in "\$@"; do img=\$dir; dir=\$a; done
cp -R "$E/imgtree/." "\$dir/" 2>/dev/null
mkdir -p "$E/sysblock/loop7/loop"; echo "\$img" > "$E/sysblock/loop7/loop/backing_file"
echo "/dev/loop/7 \$dir ext3 ro 0 0" >> "$E/proc/mounts"
exit 0
EOF2
    cat > "$E/bin/e2fsck" <<EOF2
#!/bin/sh
exit 0
EOF2
    cat > "$E/bin/resize2fs" <<EOF2
#!/bin/sh
echo "resize2fs \$*" >> "$E/calls"
mb=\${2%M}; blocks=\$((mb * 256))
printf "\$(printf '\\\\%03o\\\\%03o\\\\%03o\\\\%03o' \$((blocks & 255)) \$(((blocks >> 8) & 255)) \$(((blocks >> 16) & 255)) \$(((blocks >> 24) & 255)))" | dd of="\$1" bs=1 seek=1028 conv=notrunc 2>/dev/null
exit 0
EOF2
    chmod +x "$E/bin/mount" "$E/bin/e2fsck" "$E/bin/resize2fs"
    run full
}
peek peek-books 3
[ -f "$E/top/veradroid-sys.img" ] || bad "leftover: an image that holds books was deleted"
grep -q 'losetup -d /dev/loop/7' "$E/calls" || bad "leftover: the loop device left behind by looking inside was not detached ($(tr '\n' ';' < "$E/calls"))"
[ -s "$E/sysblock/loop7/loop/backing_file" ] && bad "leftover: loop7 still holds the image after the check"
[ "$(( $(wc -c < "$E/top/veradroid-sys.img") / 1048576 ))" -lt 2048 ] || bad "leftover: the image with books was not shrunk: $(cat "$E/out")"
grep -q 'keeps 3 book files' "$E/out" || bad "leftover: no log line about the books"
PEEK_SYSONLY=1 peek peek-empty 0
[ -e "$E/top/veradroid-sys.img" ] && bad "leftover: an image without any book or user app was kept (2 GB for nothing)"
grep -q 'losetup -d /dev/loop/7' "$E/calls" || bad "leftover (empty): loop device not detached"
# audit r108 #2: no books, but the user's apps and their logins (data/app, data/data of a third-party package) are inside: shrink, never delete
PEEK_APPS=1 peek peek-apps 0
[ -f "$E/top/veradroid-sys.img" ] || bad "leftover: an image with the user's apps / logins but no books was deleted"
grep -q 'no books but keeps your apps' "$E/out" || bad "leftover (apps): no log line explaining why the image was kept: $(cat "$E/out")"
grep -q 'losetup -d /dev/loop/7' "$E/calls" || bad "leftover (apps): loop device not detached"
peek peek-installed 2 installed
[ -f "$E/top/veradroid-sys.img" ] && ! grep -q 'losetup' "$E/calls" || bad "leftover: touched the image of an installed VeraDroid"

# ---- 6. 卸载本身（把 uninstall.sh 的后半段放进假环境）----
for l in pw6 k49 legacy; do
    u=host/$l/boot/uninstall.sh
    awk '/^un_attached\(\)/ { p = 1 } /^# 卸载停止时/ { p = 0 } p { print }' "$u" > "$T/un-helpers.sh"
    awk '/^LOWSPACE_KEEP_IMG=0$/ { p = 1 } p { print }' "$u" | sed '$s/^}$//' > "$T/un-body.sh"
    for scen in pinned free lowspace; do
        U=$T/un-$l-$scen; rm -rf "$U"; mkdir -p "$U/base-us/veradroid/backup" "$U/base-us/documents" "$U/us/documents" "$U/us/extensions/VeraDroid" "$U/sys" "$U/bin"
        echo 5 > "$U/free"; : > "$U/base-us/veradroid-sys.img"; : > "$U/us/extensions/VeraDroid/reclaim.sh"; : > "$U/us/extensions/VeraDroid/menu.json"; echo 'veradroid' > "$U/us/extensions/VeraDroid/start.sh"
        sed -e 's/^LOWSPACE_KEEP_IMG=0$/LOWSPACE_KEEP_IMG=${FORCE_LOWSPACE:-0}/' -e "s|/mnt/base-us|$U/base-us|g" -e "s|/mnt/us|$U/us|g" "$T/un-body.sh" > "$U/run.sh"
        out=$(
            VD=$U/base-us/veradroid; SYS=$U/sys; SYSTEM_IMG=$U/base-us/veradroid-sys.img; KEEP=$VD/backup/media-keep; ROOTKEEP=$U/base-us/veradroid-media-keep
            PURGE=0; LOOPIMG=1; MADEKEEP=0; KEEPPREV=; LOWSPACE_KEEP_IMG=0; SAYLOG=$U/say.log
            FORCE_LOWSPACE=0; [ $scen = lowspace ] && FORCE_LOWSPACE=1
            t() { echo "t: $*" >> "$U/t.log"; }
            say() { printf '%s | %s\n' "$1" "$2" >> "$SAYLOG"; }
            fail() { echo "UNEXPECTED_FAIL: $1"; exit 1; }
            storage_umount() { :; }; mounts_under() { return 1; }; un_clean() { :; }; swapoff() { return 0; }; vd_swap_orphan_off() { :; }; sys_swap_off_sure() { :; }
            loop_dev() { echo /dev/$1; }
            # 假的 loop：pinned 场景里 losetup -d 永远失败，loop0 一直在；其余场景 losetup -d 成功
            if [ $scen = pinned ]; then img_loops() { echo loop0; }; losetup() { return 1; }
            else img_loops() { [ -e "$U/detached" ] || echo loop0; }; losetup() { [ "$1" = -d ] && : > "$U/detached"; return 0; }; fi
            vdr_free_kb() { cat "$U/free"; }
            vdr_shrink_img() { echo shrink >> "$U/calls"; return 0; }
            vd_reclaim() { echo "reclaim $1" >> "$U/calls"; echo 20480 > "$U/free"; }
            UN_F0=5120
            sleep() { :; }
            . "$T/un-helpers.sh"
            . "$U/run.sh"
        ) 2>&1; rc=$?
        [ $rc = 0 ] || { bad "$l/$scen: uninstall body rc=$rc: $out"; continue; }
        case $scen in
        pinned)
            [ -f "$U/base-us/veradroid-sys.img" ] || bad "$l: uninstall deleted the system image although a loop device still holds it (the space cannot come back)"
            grep -q '还被 loop 抓着' "$U/t.log" || bad "$l: no log line about the pinned image"
            grep -q '请重启 Kindle' "$U/say.log" || bad "$l: the screen message does not tell the user to restart and reclaim" ;;
        free)
            [ -e "$U/base-us/veradroid-sys.img" ] && bad "$l: image kept although no loop holds it"
            grep -q 'reclaim auto' "$U/calls" || bad "$l: uninstall does not run vd_reclaim auto"
            grep -q '5 → 20 MB' "$U/say.log" || bad "$l: the final message does not show the free space before/after: $(cat "$U/say.log")" ;;
        lowspace)
            [ -f "$U/base-us/veradroid-sys.img" ] || bad "$l: low-space path deleted the image"
            grep -q shrink "$U/calls" || bad "$l: low-space path does not shrink the image that is kept" ;;
        esac
    done
done

[ $fail = 0 ] && echo "space-reclaim-test OK"
exit $fail
