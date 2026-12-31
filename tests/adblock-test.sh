#!/bin/sh
# 广告域名屏蔽（AD_BLOCK，对标清单第 1 项）：hosts_prepare 把 boot/adhosts.txt 写进容器 hosts；开关、重入、三线一致
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
for l in pw6 k49 legacy; do
    C=host/$l/boot/lib/container.sh; S=host/$l/boot/lib/settings.sh; A=host/$l/boot/adhosts.txt
    [ -f $A ] || { bad "$l: no adhosts.txt"; continue; }
    cmp -s $A host/pw6/boot/adhosts.txt || bad "$l: adhosts.txt differs from pw6"
    # 清单里只能是域名或注释，不能有通用域名
    grep -vE '^(#.*|[A-Za-z0-9][A-Za-z0-9._-]*\.[a-z]+)$' $A | grep -q . && bad "$l: adhosts.txt has a line that is not a domain"
    for d in weread.qq.com i.weread.qq.com qq.com baidu.com snssdk.com gtimg.cn weixin.qq.com; do
        grep -qx "$d" $A && bad "$l: adhosts.txt blocks a general domain $d"
    done
    grep -q '^    AD_BLOCK=1 ' $S || bad "$l: AD_BLOCK default is not 1"
    [ "$(grep -c ' DNS_MODE AD_BLOCK G_TL' $S)" = 2 ] || bad "$l: AD_BLOCK not in both setting key lists"
    grep -q 'hosts_prepare fresh' $C || bad "$l: container start does not refresh hosts"
    T=$(mktemp -d); mkdir -p $T/r/system/etc $T/w $T/vd/boot; cp $A $T/vd/boot/
    printf '127.0.0.1 localhost\n' > $T/r/system/etc/hosts
    sed -n '/^hosts_prepare() {/,/^}/p' $C > $T/f.sh
    run() { R=$T/r W=$T/w VD=$T/vd AD_BLOCK=$1 sh -c ". $T/f.sh; hosts_prepare $2"; }
    run 1 fresh
    grep -q '^0.0.0.0 mi.gdt.qq.com$' $T/w/hosts && grep -q '^0.0.0.0 rdelivery.qq.com$' $T/w/hosts && grep -q '^127.0.0.1 localhost$' $T/w/hosts \
        && ok "$l: AD_BLOCK=1 writes ad domains, keeps the stock lines" || bad "$l: AD_BLOCK=1 hosts wrong"
    grep -q '#' $T/w/hosts && bad "$l: a comment line went into hosts"
    i1=$(ls -i $T/w/hosts | awk '{print $1}'); n1=$(wc -l < $T/w/hosts)
    run 1 ""; n2=$(wc -l < $T/w/hosts); i2=$(ls -i $T/w/hosts | awk '{print $1}')
    [ "$n1" = "$n2" ] && [ "$i1" = "$i2" ] && ok "$l: rewriting does not duplicate lines or replace the file" || bad "$l: rewrite changed lines $n1 -> $n2 or inode"
    run 0 ""
    grep -q 'gdt.qq.com' $T/w/hosts && bad "$l: AD_BLOCK=0 still blocks ad domains"
    grep -q '^0.0.0.0 rdelivery.qq.com$' $T/w/hosts && ok "$l: AD_BLOCK=0 keeps only the WeRead hot-update block" || bad "$l: AD_BLOCK=0 lost the WeRead block"
    rm -rf $T
done
# 开关要放在用户到得了的页面：经典设置的“网络”分类（DNS 下面），键也要在读取名单里
H=android/packages/VeraHome/src/com/veradroid/home/HomeActivity.java
grep -q '"AD_BLOCK", ONOFF_L, ONOFF_V, "1"' $H && grep -q '"DNS_MODE", "AD_BLOCK",' $H && ok "switch in the network settings, key is read from the host" || bad "no reachable switch"
grep -q 'AD_BLOCK' android/packages/VeraHome/src/com/veradroid/home/BlocksSettings.java && bad "a second switch is still on the page nobody can reach"
[ $fail = 0 ] && echo "adblock-test: PASS" || { echo "adblock-test: FAIL"; exit 1; }
