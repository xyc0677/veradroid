#!/bin/sh
# 改名双开的微信读书（com.tencent.weread.einl……）和墨水屏版同样对待：锁屏编译、后台保活、停掉分词子进程（12-28，KO3 上打开老卡退）
cd "$(dirname "$0")/.." || exit 1
fail=0; is() { if [ "$2" = "$3" ]; then echo "ok: $1"; else echo "FAIL: $1 -> [$2]，应为 [$3]"; fail=1; fi; }
for v in pw6 k49 legacy; do
    D=$(mktemp -d); W=$D/w; SYS=$D/s; VD=$D/v; X=$D/x; mkdir -p $W $SYS/data/system $SYS/data/property $VD/boot $X; L=host/$v/boot/lib
    cp host/$v/boot/appslim.conf $VD/boot/
    t() { :; }; lowmem_ram() { return 0; }
    eval "$(sed -n '/^weread_pkgs()/,/^}/p' $L/common.sh)"
    eval "$(grep '^compile_is_weread()' $L/compile.sh; sed -n '/^compile_lock_pkg()/,/^}/p;/^compile_ss_settling()/,/^}/p' $L/compile.sh)"
    eval "$(sed -n '/^oomcap_prepare()/,/^}/p' $L/memkeep.sh)"
    eval "$(grep -E '^APPSLIM_(CONF|DIR)=' $L/appslim.sh; sed -n '/^appslim_pkgs()/,/^}/p;/^appslim_rows()/,/^}/p;/^appslim_default()/,/^}/p' $L/appslim.sh)"
    y() { "$@" && echo 1 || echo 0; }
    is "$v 认得" "$(y compile_is_weread com.tencent.weread.einl)$(y compile_is_weread com.tencent.weread.eink)$(y compile_is_weread com.tencent.weread)$(y compile_is_weread com.tencent.wereadx)$(y compile_is_weread com.tencent.weread.)" 11100
    is "$v 锁屏编译" "$(y compile_lock_pkg com.tencent.weread.einl)$(y compile_lock_pkg com.duokan.reader)$(COMPILE_LOCK=0 y compile_lock_pkg com.tencent.weread.einl)" 100
    # 保活
    o() { oomcap_prepare; cat $SYS/data/property/persist.vd.oomcap; }
    is "$v 没装：和以前一样" "$(o)" "com.veradroid.ime:200,com.tencent.weread.eink:700,com.tencent.weread:700"
    echo "com.tencent.weread.einl 10050 0 /data/user/0/x default none" > $SYS/data/system/packages.list
    is "$v 装的是改名版" "$(o)" "com.veradroid.ime:200,com.tencent.weread.einl:700,com.tencent.weread.eink:700"
    echo "com.tencent.weread.abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyz 10051 0 /d default none" > $SYS/data/system/packages.list
    r=$(o); is "$v 太长的不写" "$([ ${#r} -le 91 ] && echo 短) $r" "短 com.veradroid.ime:200,com.tencent.weread.eink:700,com.tencent.weread:700"
    # 精简
    echo "com.tencent.weread.einl 10050 0 /data/user/0/x default none" > $SYS/data/system/packages.list
    is "$v 清单里有它" "$(appslim_pkgs | grep -c '^com.tencent.weread.einl$')" 1
    is "$v 用墨水屏版的清单" "$(appslim_rows com.tencent.weread.einl 10144075)" "$(appslim_rows com.tencent.weread.eink 10144075)"
    is "$v 分词子进程" "$(appslim_rows com.tencent.weread.einl 10144075 | grep -c SegmentService) $(appslim_default com.tencent.weread.einl 10144075)" "1 on"
    is "$v 手机版不套用" "$(appslim_rows com.tencent.weread 10144075)" ""
    # 上滑不返回、显示参数
    eval "$(sed -n '/^back_exclude_all()/,/^}/p' $L/settings.sh; sed -n '/^appprof_builtin_spec()/,/^}/p' $L/appprof.sh)"; cp host/$v/boot/appprofiles.conf $VD/boot/
    G_BACK_EXCLUDE=com.tencent.weread.eink,com.tencent.weread; is "$v 上滑名单带上它" "$(back_exclude_all)" "com.tencent.weread.eink,com.tencent.weread,com.tencent.weread.einl"
    G_BACK_EXCLUDE=none; is "$v 用户关掉的不加" "$(back_exclude_all)" none; G_BACK_EXCLUDE=com.a.b; is "$v 用户自己的名单不动" "$(back_exclude_all)" com.a.b
    is "$v 显示参数一样" "$(appprof_builtin_spec com.tencent.weread.einl)" "$(appprof_builtin_spec com.tencent.weread.eink)"
    # 息屏时编：不用等“系统刚启动”
    pidof() { :; }; is "$v 平时等" "$(y compile_ss_settling)" 1; : > $W/compile.saver; is "$v 息屏时编不等" "$(y compile_ss_settling)" 0; unset -f pidof
    rm -rf "$D"
done
exit $fail
