#!/bin/sh
# 走查 12-23 的两个小问题：
#  1) 全新安装后第一次开机误报 “DOCUMENTS LOSS: 1 of 1”：少的是安装器自己换掉的旧入口“VeraDroid 启动.sh”；
#  2) 开机画面每次都写“第一次开机（刚装好 / 刚更新）要优化应用”。
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
for h in pw6 k49 legacy; do
    T=$(mktemp -d); mkdir -p "$T/us/documents" "$T/w" "$T/vd"
    : > "$T/us/documents/book1.azw3"
    printf '%s\n' "documents/book1.azw3" "documents/VeraDroid 启动.sh" "documents/VeraDroid 启动.sdr/x.azw3f" "documents/VeraDroid 启动.sh.sdr/icon.png" > $T/list.a
    printf '%s\n' "documents/book1.azw3" "documents/gone.epub" "documents/VeraDroid 启动.sh" > $T/list.b
    { echo 't() { echo "$*" >> '$T'/log; }'; sed -n '/^docs_verify() {/,/^}/p' host/$h/boot/lib/common.sh; } > $T/f.sh
    run() { : > $T/log; DOCS_DIR=$T/us/documents W=$T/w VD=$T/vd sh -c ". $T/f.sh; docs_verify $1 test" >/dev/null 2>&1; }
    run $T/list.a; ! grep -q "DOCUMENTS LOSS" $T/log && [ ! -s $T/vd/DOCUMENTS-LOSS.log ] && ok "$h: the old launcher entry replaced by the installer is not reported as a lost book" || bad "$h: old launcher entry reported: $(cat $T/log)"
    run $T/list.b; grep -q "DOCUMENTS LOSS: 1 of 3" $T/log && grep -q "gone.epub" $T/vd/DOCUMENTS-LOSS.log && ! grep -q "启动" $T/vd/DOCUMENTS-LOSS.log && ok "$h: a really missing book is still reported (and only that one)" || bad "$h: real loss: $(cat $T/log)"
    # 开机画面第二行
    { echo 'vp_mmss() { echo "$1s"; }; sp_escape_hint() { :; }'; sed -n '/^sp_info() {/,/^}/p' host/$h/boot/lib/splash.sh; } > $T/s.sh
    mkdir -p $T/vdd $T/sysd; echo 9.9.9 > $T/vdd/version; echo 9.9.9 > $T/sysd/booted.version      # 这个版本已经开过机
    info() { mkdir -p $T/x/ctl; rm -f $T/x/ctl/compile.status $T/w/splash.dexopt; [ -n "$2" ] && echo "$2" > $T/w/splash.dexopt; echo $(( $(date +%s) - $1 )) > $T/w/splash.t0; W=$T/w X=$T/x VD=$T/vdd SYS=$T/sysd sh -c ". $T/s.sh; sp_info; echo \"\$i2\""; }
    [ -z "$(info 5 "")" ] && ok "$h: normal boot, 5 s in: no 'first boot' line" || bad "$h: line shown on a normal boot: $(info 5 "")"
    case "$(info 5 "正在优化应用 第 3 个 · com.x")" in *第一次开机*|*首次启动正在检查应用*) ok "$h: while apps are being optimised: line shown" ;; *) bad "$h: no line while optimising" ;; esac
    case "$(info 60 "")" in *第一次开机*) bad "$h: a slow normal boot still says 'first boot'" ;; *比平常慢一些*) ok "$h: boot already slow (60 s), nothing being optimised: says it is slower, not 'first boot'" ;; *) bad "$h: no line on a slow boot" ;; esac
    case "$(info 200 "")" in *比平常慢*) ok "$h: after 3 minutes the 'slower than usual' hint still takes over" ;; *) bad "$h: 3-minute hint lost" ;; esac
    # 这个版本还没开过机（刚装好 / 刚更新）：从一开始就写“第一次开机”，不用等到开始优化应用
    echo 9.9.8 > $T/sysd/booted.version
    case "$(info 5 "")" in *第一次开机*|*首次启动*) ok "$h: first boot of this version: says so from the start" ;; *) bad "$h: first boot not announced: $(info 5 "")" ;; esac
    rm -f $T/sysd/booted.version
    case "$(info 60 "")" in *第一次开机*|*首次启动*) ok "$h: never booted before: 'first boot', not 'slower than usual'" ;; *) bad "$h: fresh install shows: $(info 60 "")" ;; esac
    # 开机成功时记下版本
    sed -n '/^bw_ok() {/,/^}/p' host/$h/boot/lib/bootwatch.sh > $T/b.sh
    BW_STATE=$T/st VD=$T/vdd SYS=$T/sysd sh -c ". $T/b.sh; bw_ok"; [ "$(cat $T/sysd/booted.version 2>/dev/null)" = 9.9.9 ] && ok "$h: a successful boot records the version" || bad "$h: version not recorded"
    case "$(info 5 "")" in "") ok "$h: after that, a normal boot shows nothing in the first seconds" ;; *) bad "$h: still announced after a successful boot: $(info 5 "")" ;; esac
    rm -rf $T
done
[ $fail = 0 ] && echo "first-boot-notes-test: PASS" || { echo "first-boot-notes-test: FAIL"; exit 1; }
