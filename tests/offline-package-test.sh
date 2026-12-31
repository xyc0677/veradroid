#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Offline installer must not require the bootstrap API/bundle download.
set -u
B=cloud/static/bootstrap.sh
O=cloud/static/VeraDroid-Offline.sh
fail=0
[ -f "$O" ] || { echo 'FAIL offline launcher'; fail=1; }
grep -q 'VD_BUNDLE' "$O" || { echo 'FAIL launcher bundle env'; fail=1; }
grep -q 'VD_BUNDLE' "$B" || { echo 'FAIL bootstrap bundle env'; fail=1; }
grep -q '使用离线整包' "$B" || { echo 'FAIL offline label'; fail=1; }
grep -q 'offline=1' "$B" || { echo 'FAIL offline branch'; fail=1; }
# 没有 curl 的老固件（KT4 5.11.0，#720）：离线整包照装，在线安装才报“缺少命令 curl”
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT; : > "$T/b.tgz"; mkdir "$T/bin"; for c in tar id; do printf '#!/bin/sh\n' > "$T/bin/$c"; chmod 755 "$T/bin/$c"; done
for b in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    sed -n '/^for c in tar id; do$/,/^\[ -d \/mnt\/base-us \]/p' $b | sed '$d' > "$T/chk.sh"
    grep -q curl "$T/chk.sh" || { echo "FAIL $b: command check not found"; fail=1; }
    r() { ( PATH=$T/bin; die() { echo "DIE $*"; exit 1; }; vlog() { :; }; VD_BUNDLE=$1; . "$T/chk.sh"; echo GO ); }
    [ "$(r "$T/b.tgz")" = GO ] || { echo "FAIL $b: offline install needs curl: $(r "$T/b.tgz")"; fail=1; }
    [ "$(r "")" = "DIE 缺少命令 curl" ] || { echo "FAIL $b: online install without curl: $(r "")"; fail=1; }
    rm -f "$T/bin/tar"; [ "$(r "$T/b.tgz")" = "DIE 缺少命令 tar" ] || { echo "FAIL $b: tar check gone"; fail=1; }; printf '#!/bin/sh\n' > "$T/bin/tar"; chmod 755 "$T/bin/tar"
done
[ "$fail" = 0 ] && echo 'OFFLINE PACKAGE OK' || echo 'OFFLINE PACKAGE FAILURES'
exit "$fail"
