#!/bin/sh
# 更新后保住启动镜像和应用的编译代码（#469，R63），不用机器：
#  i1. 安装器的系统指纹（cloud/static/bootstrap.sh 的 vd_image_list）：宿主开机换掉的文件（anrfix 的 services.jar，原文件留作
#      services.jar.vdorig）按原文件算。旧镜像“补丁版 + .vdorig”、新镜像原版时判成没变，dalvik-cache 整个保留
#      （以前每次更新都判成“系统镜像变了”，清掉缓存、启动镜像换了随机地址，微信读书整包重编 164 s）。
#  i2. 别的系统文件变了、启动镜像（framework/arm/boot*.art / boot*.oat）没变：只留 dalvik-cache 里的启动镜像，其余清掉。
#  i3. 启动镜像变了 / 没有旧清单：照旧整个清掉。
#  c1. compile_flags：编译期间加 --no-watch-dog 和 --compile-pic（位置无关，启动镜像换地址以后不用重编），不重复、没有前导空格；
#      COMPILE_PIC=0 不加 --compile-pic。
#  c2. odex_key 从 OAT 头读 has-patch-info / pic；compile_scan 对 NeedsRelocation：带重定位信息的记“relocating”并且不锁屏，
#      不带的记明原因（整个重编）照旧排 stale。
#  c3. 三条线：k49 和 pw6 的 compile.sh 一样；legacy 也用 compile_flags。
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
B=cloud/static/bootstrap.sh
C=host/pw6/boot/lib/compile.sh
sh -n $B || fail "syntax $B"
for f in host/pw6/boot/lib/compile.sh host/k49/boot/lib/compile.sh host/legacy/boot/lib/compile.sh; do sh -n $f || fail "syntax $f"; done
cmp -s host/pw6/boot/lib/compile.sh host/k49/boot/lib/compile.sh || fail "c3: host/k49 compile.sh differs from host/pw6"
grep -q '^compile_flags()' host/legacy/boot/lib/compile.sh || fail "c3: legacy compile.sh has no compile_flags"
grep -q 'nflags=$(compile_flags "$oflags")' host/legacy/boot/lib/compile.sh || fail "c3: legacy compile_one does not use compile_flags"
grep -q 'nflags=$(compile_flags "$oflags")' $C || fail "c3: pw6 compile_one does not use compile_flags"

T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
mkdir -p $T/bin
if [ "$(uname -s)" != Linux ]; then # BSD stat
    cat > $T/bin/stat <<'EOF'
#!/bin/sh
[ "$1" = -c ] && [ "$2" = '%s %Y %n' ] && { shift 2; exec /usr/bin/stat -f '%z %m %N' "$@"; }
exec /usr/bin/stat "$@"
EOF
    chmod +x $T/bin/stat
fi
PATH=$T/bin:$PATH; export PATH

# ---- 安装器
F=$T/bootfn.sh
{ sed -n '/^vd_image_list()/,/^}/p' $B; grep '^vd_image_boot()' $B
  sed -n '/^vd_dalvik_decide()/,/^}/p' $B; sed -n '/^vd_dalvik_clean()/,/^}/p' $B; } > $F
grep -q 'vdorig' $F || fail "i1: vd_image_list does not know .vdorig"
mkimg() { # dir：一份 7.1 系统的样子
    rm -rf "$1"; mkdir -p "$1/system/framework/arm" "$1/system/framework/oat/arm" "$1/system/app/Foo" "$1/system/priv-app/VeraHome"
    echo bootart > "$1/system/framework/arm/boot.art"; echo bootoat > "$1/system/framework/arm/boot.oat"
    echo core > "$1/system/framework/arm/boot-core-libart.art"
    echo fw > "$1/system/framework/framework.jar"; echo services-orig > "$1/system/framework/services.jar"
    echo foo > "$1/system/app/Foo/Foo.apk"; echo home > "$1/system/priv-app/VeraHome/VeraHome.apk"
    touch -t 202612010000 $(find "$1/system" -type f)
}
anrfix() { # dir：宿主开机时做的事（container.sh 的 anrfix_prepare）
    ln "$1/system/framework/services.jar" "$1/system/framework/services.jar.vdorig"
    echo services-patched-longer > "$1/system/framework/services.jar.new"; mv -f "$1/system/framework/services.jar.new" "$1/system/framework/services.jar"
}
mkcache() {
    rm -rf $T/sys/data/dalvik-cache; mkdir -p $T/sys/data/dalvik-cache/arm
    for n in system@framework@boot.art system@framework@boot.oat system@framework@boot-core-libart.art \
             system@framework@services.jar@classes.dex system@app@Foo@Foo.apk@classes.dex system@priv-app@VeraHome@VeraHome.apk@classes.dex; do
        echo x > $T/sys/data/dalvik-cache/arm/$n
    done
    # 7.1 镜像里启动镜像的 .oat 在 dalvik-cache 里是指向 /system 的符号链接（宿主上看是断的）
    ln -s /system/framework/arm/boot-x.oat $T/sys/data/dalvik-cache/arm/system@framework@boot-x.oat
    ln -s /system/app/Bar/oat/arm/Bar.odex $T/sys/data/dalvik-cache/arm/system@app@Bar@Bar.apk@classes.dex
}
decide() { # 旧 rootfs 已在 $T/old，新的在 $T/sys/rootfs
    rm -rf $T/tmp; mkdir -p $T/tmp
    SYS=$T/sys TMP=$T/tmp OLD=$T/old sh -c '
        . "$0"; vlog() { echo "$*" >> $TMP/vlog; }
        VD_OLD_IMG=$TMP/img.old; vd_image_list "$OLD" > $VD_OLD_IMG
        [ "$NOOLD" = 1 ] && VD_OLD_IMG=
        vd_dalvik_decide; echo "$VD_KEEP_DALVIK" > $TMP/keep; vd_dalvik_clean' $F
    KEEP=$(cat $T/tmp/keep); LEFT=$(ls $T/sys/data/dalvik-cache/arm 2>/dev/null | LC_ALL=C sort | tr '\n' ' ')
}

# i1
mkimg $T/old; anrfix $T/old; mkimg $T/sys/rootfs; mkcache
a=$(sh -c '. "$0"; vd_image_list "$1"' $F $T/old | grep services)
case "$a" in *vdorig*) fail "i1: .vdorig listed: $a" ;; esac
case "$a" in *"$(wc -c < $T/sys/rootfs/system/framework/services.jar | tr -d ' ') "*) ;; *) fail "i1: services.jar not listed with the original size: $a" ;; esac
decide
[ "$KEEP" = 1 ] || fail "i1: anrfix'd old image vs original new image: keep='$KEEP' ($(cat $T/tmp/vlog))"
case "$LEFT" in *Foo.apk@classes.dex*) ;; *) fail "i1: dalvik-cache not kept: $LEFT" ;; esac
case "$LEFT" in *VeraHome*) fail "i1: VeraHome cache left: $LEFT" ;; esac
grep -q 'dalvik-cache: kept' $T/tmp/vlog || fail "i1: log: $(cat $T/tmp/vlog)"
echo "i1 ok: host-replaced services.jar (.vdorig) no longer counts as a system change, cache kept"

# i2: a system app and framework.jar... no: a system app changed, boot image the same
mkimg $T/old; anrfix $T/old; mkimg $T/sys/rootfs; echo foo2-longer > $T/sys/rootfs/system/app/Foo/Foo.apk; mkcache
decide
[ "$KEEP" = boot ] || fail "i2: keep='$KEEP' ($(cat $T/tmp/vlog))"
[ "$LEFT" = "system@framework@boot-core-libart.art system@framework@boot-x.oat system@framework@boot.art system@framework@boot.oat " ] || fail "i2: left '$LEFT'"
grep -q 'wipe all but the boot image' $T/tmp/vlog || fail "i2: log: $(cat $T/tmp/vlog)"
echo "i2 ok: other system files changed, boot image unchanged -> only the boot image kept"

# i3: boot image changed / no old listing
mkimg $T/old; mkimg $T/sys/rootfs; echo bootoat-new-build > $T/sys/rootfs/system/framework/arm/boot.oat; mkcache
decide
[ -z "$KEEP" ] && [ -z "$LEFT" ] || fail "i3: boot.oat changed: keep='$KEEP' left='$LEFT'"
grep -q 'wipe (boot image changed' $T/tmp/vlog || fail "i3: log: $(cat $T/tmp/vlog)"
mkimg $T/old; mkimg $T/sys/rootfs; mkcache
NOOLD=1; export NOOLD; decide; unset NOOLD
[ -z "$KEEP" ] && [ -z "$LEFT" ] || fail "i3: no old listing: keep='$KEEP' left='$LEFT'"
echo "i3 ok: boot image changed / no old listing -> whole cache wiped as before"

# ---- 宿主
# c1
cf() { COMPILE_PIC=$2 sh -c '. "$0" 2>/dev/null; compile_flags "$1"' $(pwd)/$C "$1"; }
[ "$(cf '')" = "--no-watch-dog --compile-pic" ] || fail "c1: empty -> '$(cf '')'"
[ "$(cf '--foo')" = "--foo --no-watch-dog --compile-pic" ] || fail "c1: --foo -> '$(cf --foo)'"
[ "$(cf '--compile-pic --no-watch-dog')" = "--compile-pic --no-watch-dog" ] || fail "c1: duplicated flags"
[ "$(cf '' 0)" = "--no-watch-dog" ] || fail "c1: COMPILE_PIC=0 -> '$(cf '' 0)'"
echo "c1 ok: compile flags add --no-watch-dog / --compile-pic once, no leading space, COMPILE_PIC=0 honoured"

# c2
P=com.tencent.weread.eink
mkodex() { # pkg has-patch-info pic
    mkdir -p $T/sys/data/app/$1-1/oat/arm
    { printf '\177ELF'; head -c 4092 /dev/zero; printf 'oat\n079\0'; printf 'compiler-filter\0speed\0has-patch-info\0%s\0pic\0%s\0' "$2" "$3"; } \
        > $T/sys/data/app/$1-1/oat/arm/base.odex
}
scan() { # stale 状态 -> $T/q（排队）、$T/log
    rm -rf $T/w $T/q $T/log; mkdir -p $T/w
    W=$T/w SYS=$T/sys T=$T ST="$1" sh -c '
        . "$0" 2>/dev/null
        t() { echo "$*" >> $T/log; }
        compile_stale_pkgs() { echo "$ST"; }; compile_stale_skip() { return 1; }; compile_needed() { return 0; }
        compile_enqueue() { echo "$1 $2" >> $T/q; }; compile_mode() { echo speed; }; compile_kick() { :; }; data_pkgs() { :; }
        compile_lock_failed_before() { return 1; }; compile_pkg_mode() { echo speed; }
        compile_scan
        if compile_lock_worth '"$P"' stale; then echo lock > $T/lock; else echo nolock > $T/lock; fi' $(pwd)/$C
}
rm -rf $T/sys; mkodex $P false false
[ "$(W=$T/w SYS=$T/sys sh -c '. "$0" 2>/dev/null; odex_key "$1" has-patch-info; odex_key "$1" compiler-filter' $(pwd)/$C $P | tr '\n' ' ')" = "false speed " ] || fail "c2: odex_key"
scan "$P NeedsRelocation"
grep -qx "$P stale" $T/q || fail "c2: no-patch-info odex not queued stale: $(cat $T/q 2>/dev/null)"
grep -q 'has no patch information' $T/log || fail "c2: reason not logged: $(cat $T/log)"
[ ! -f $T/w/compile.reloc.$P ] || fail "c2: reloc marker for an odex without patch info"
[ "$(cat $T/lock)" = lock ] || fail "c2: a real recompile of WeRead does not lock the screen"
mkodex $P true false
scan "$P NeedsRelocation"
grep -qx "$P stale" $T/q || fail "c2: relocatable odex not queued stale"
grep -q 'relocating (patchoat' $T/log || fail "c2: relocation not logged: $(cat $T/log)"
[ "$(cat $T/lock)" = nolock ] || fail "c2: a patchoat-only relocation locks the screen"
scan "$P BootImageOutOfDate"
grep -q 'not usable (BootImageOutOfDate), recompiling' $T/log || fail "c2: other status log: $(cat $T/log)"
[ "$(cat $T/lock)" = lock ] || fail "c2: boot image out of date (real recompile) does not lock"
echo "c2 ok: NeedsRelocation -> patchoat without screen lock only when the odex has patch info; otherwise reason logged"

echo "aot-keep-test: all ok"
