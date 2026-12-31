#!/bin/sh
# 安装标记（$W/installing）从检查、拷贝安装包之前就写（点了安装马上息屏时不再被冻在中间）；
# 完整的安装包偶发“读不出签名”时不当成坏包，留到下次开机再试，三次都不行才停
cd "$(dirname "$0")/.." || exit 1
fail=0; is() { if [ "$2" = "$3" ]; then echo "ok: $1"; else echo "FAIL: $1: [$2] != [$3]"; fail=1; fi; }
T=$(mktemp -d) || exit 1; trap 'rm -rf "$T"' EXIT
for d in host/pw6 host/k49 host/legacy; do
    is "$d 点安装就写标记" "$(awk '/alive \$W\/installing \|\| echo/{a=NR} /upload_dir_fix 2>\/dev\/null; chmod/{c=NR} /bad=\$\(apk_precheck "\$_hpath"\)/{b=NR} END{print (a&&b&&c&&a<c&&c<b)?1:0}' $d/boot/lib/cmd.sh)" 1
    is "$d 开机安装先写标记再检查" "$(awk '/echo "\$mypid" > \$W\/installing/{a=NR} /bad=\$\(apk_precheck "\$f"\)/{b=NR} END{print (a&&b&&a<b)?1:0}' $d/boot/lib/afterboot.sh)" 1
    # 三条“不装了”的路都要清标记：检查没过、拷贝失败、装完
    is "$d 每条路都清标记" "$(sed -n '/echo "\$mypid" > \$W\/installing/,/^        printf .*tail -n 3/p' $d/boot/lib/afterboot.sh | grep -c 'rm -f \$W/installing')" 3
    sed -n '/^apk_flaky()/,/^}/p' $d/boot/lib/afterboot.sh > "$T/f.sh"; . "$T/f.sh"
    { printf 'PK\003\004'; printf 'PK\005\006xxxxxxxxxxxxxxxxxx'; } > "$T/ok.apk"; printf 'PK\003\004zz' > "$T/cut.apk"
    r() { if apk_flaky "$1" "$2"; then echo y; else echo n; fi; }
    is "$d 判断" "$(r 'Failure [INSTALL_PARSE_FAILED_NO_CERTIFICATES]' "$T/ok.apk")$(r 'Failure [INSTALL_PARSE_FAILED_NO_CERTIFICATES]' "$T/cut.apk")$(r 'Failure [INSTALL_FAILED_OLDER_SDK]' "$T/ok.apk")$(r Success "$T/ok.apk")" ynnn
done
exit $fail
