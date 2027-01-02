#!/bin/sh
# #148：书库启动入口改成 ASCII 文件名 documents/VeraDroid.sh（KPW6 5.18.6 上“VeraDroid 启动.sh”点了白屏、脚本不跑）。
# 书库里显示的标题仍来自 "# Name: VeraDroid 启动"。查：
#  1. 写入口的地方（framework.sh、KUAL restore-entry.sh、bootstrap*.sh）只写 ASCII 名字；旧名字只出现在迁移 / 卸载的清单里。
#  2. 旧入口迁移：新入口写好（或已经是我们的）以后，旧名字的入口是我们的才删；不是我们的、或者新名字被安装器 / 用户文件占着时不删。
#  3. VeraDroid.sh 也是在线安装器的名字：bootstrap 把正在跑的安装器换成入口时换新 inode（不原地改写），
#     装完的延迟删除不删已经变成入口的文件；用户自己的同名文件不覆盖。
#  4. 别的入口（VeraDroid-Update.sh、VeraDroidSSH-*.sh 等）一律不动。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
title() { sed -n '2s/^# Name: //p' "$1"; }
OLDN="VeraDroid 启动.sh"
ino() { ls -i "$1" 2>/dev/null | awk '{print $1}'; }
mk_ours() { printf '#!/bin/sh\n# Name: %s\ntrap "" PIPE\nsetsid sh /mnt/base-us/veradroid/boot/veradroid.sh home\n' "${2:-VeraDroid 启动}" > "$1"; chmod 755 "$1"; }
mk_others() { # docs
    printf '#!/bin/sh\n# Name: VeraDroid 更新\necho upd\n' > "$1/VeraDroid-Update.sh"
    printf '#!/bin/sh\n# Name: VeraDroid SSH\necho ssh\n' > "$1/VeraDroidSSH-On.sh"
    echo book > "$1/mybook.txt"
}
check_others() { # docs label
    grep -q 'echo upd' "$1/VeraDroid-Update.sh" 2>/dev/null || F "$2: VeraDroid-Update.sh touched"
    grep -q 'echo ssh' "$1/VeraDroidSSH-On.sh" 2>/dev/null || F "$2: VeraDroidSSH-On.sh touched"
    [ "$(cat "$1/mybook.txt" 2>/dev/null)" = book ] || F "$2: user book touched"
}

# ---- 1. static: the old name only in the migration / uninstall lists ----
for f in host/pw6/boot/lib/framework.sh host/k49/boot/lib/framework.sh host/legacy/boot/lib/framework.sh \
         host/pw6/kual/restore-entry.sh host/k49/kual/restore-entry.sh host/legacy/kual/restore-entry.sh kual/VeraDroid/restore-entry.sh \
         host/pw6/boot/uninstall.sh host/k49/boot/uninstall.sh host/legacy/boot/uninstall.sh cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    bad=$(grep -n "$OLDN" "$f" | grep -v '^[0-9]*:[[:space:]]*#' \
        | grep -v -e 'LAUNCH_ENTRY_OLD="/mnt/us/documents/VeraDroid 启动.sh"' -e '^[0-9]*:OLD="/mnt/us/documents/VeraDroid 启动.sh"$' \
                  -e '_we_old="$2/VeraDroid 启动.sh"' -e '^[0-9]*:for uL in /mnt/us/documents/VeraDroid.sh ' \
                  -e '"documents/VeraDroid 启动.sh"|"documents/VeraDroid 启动.sh.sdr/"' -e 'for d in "/mnt/us/documents/VeraDroid 启动.sdr"')
    [ -z "$bad" ] || F "$f still uses the old entry name: $bad"
done
grep -q '^LAUNCH_ENTRY="/mnt/us/documents/VeraDroid.sh"$' host/pw6/boot/lib/framework.sh || F "pw6 LAUNCH_ENTRY"
for v in pw6 k49 legacy; do
    [ "$(title host/$v/VeraDroid-Launch.sh | cut -c1-9)" = VeraDroid ] || F "$v VeraDroid-Launch.sh title"
done
for f in host/pw6/kual/restore-entry.sh host/k49/kual/restore-entry.sh host/legacy/kual/restore-entry.sh; do
    cmp -s "$f" kual/VeraDroid/restore-entry.sh || F "$f differs from kual/VeraDroid/restore-entry.sh"
done

# ---- 2. framework.sh: launcher_restore (pw6 / k49) and launcher_migrate (legacy), launcher_ensure ----
for v in pw6 k49 legacy; do
    fw=host/$v/boot/lib/framework.sh
    D=$T/fw-$v; mkdir -p "$D/docs" "$D/vd" "$D/bin"
    sed 's/^# Name: .*/# Name: VeraDroid 启动（备用，可拷进 documents）/' host/$v/VeraDroid-Launch.sh > "$D/vd/VeraDroid-Launch.sh"
    printf '#!/bin/sh\necho "$*" >> %s/lipc.log\n' "$D" > "$D/bin/lipc-set-prop"
    # cc.db：旧入口还在库里（$D/oldrows 行）；新入口在库里、没被挤下去
    cat > "$D/bin/sqlite3" <<EOF
#!/bin/sh
case "\$2" in
    *"p_location='$D/docs/VeraDroid 启动.sh'"*) cat $D/oldrows ;;
    *"count(*) from Entries where p_location"*) echo 1 ;;
    *"VeraDroid-%"*) echo 50 ;;
    *"max(p_lastAccess)"*) echo 100 ;;
    *) echo 0 ;;
esac
EOF
    chmod 755 "$D/bin/"*; : > "$D/cc.db"; echo 0 > "$D/oldrows"
    fns=$(sed -n '/^LAUNCH_ENTRY=/p; /^LAUNCH_ENTRY_OLD=/p; /^launcher_[a-z_]*() {/,/^}/p; /^fw_rescan_one() {/,/^}/p' "$fw" | sed -e "s#/mnt/us/documents#$D/docs#g" -e "s#/var/local/cc.db#$D/cc.db#g")
    echo "$fns" | grep -q '^launcher_retire_old() {' || { F "$v: no launcher_retire_old"; continue; }
    R=launcher_restore; [ $v = legacy ] && R=launcher_migrate
    run() { PATH=$D/bin:$PATH VD=$D/vd SYS=$D sh -c "t() { echo \"\$*\" >> $D/t.log; }; $fns
$1"; }
    N="$D/docs/VeraDroid.sh"; O="$D/docs/$OLDN"
    reset() { rm -rf "$D/docs" "$D/lipc.log" "$D/launcher-old.rescanned"; mkdir -p "$D/docs"; mk_others "$D/docs"; echo 0 > "$D/oldrows"; }

    # a. old Chinese entry of ours, no new one: new written, old (and its .sdr) gone
    reset; mk_ours "$O"; mkdir -p "$O.sdr"
    run "$R" || F "$v: $R did not write the new entry"
    [ -f "$N" ] && [ "$(title "$N")" = "VeraDroid 启动" ] || F "$v: new entry missing / title $(title "$N" 2>/dev/null)"
    [ -x "$N" ] || F "$v: new entry not executable"
    [ -e "$O" ] && F "$v: old entry kept after migration"
    [ -e "$O.sdr" ] && F "$v: old entry .sdr kept"
    [ "$(ls "$D/docs" | grep -c -e '^VeraDroid\.sh$' -e '^VeraDroid 启动\.sh$')" = 1 ] || F "$v: entries after migration: $(ls "$D/docs" | tr '\n' ' ')"
    check_others "$D/docs" "$v/a"
    # b. both are ours (older bootstrap wrote the old one again): nothing written, old removed, no duplicate
    reset; mk_ours "$N"; mk_ours "$O" VeraDroid; cp "$N" "$D/n.bak"
    run "$R" && F "$v: $R rewrote an existing entry"
    cmp -s "$N" "$D/n.bak" || F "$v: existing new entry changed"
    [ -e "$O" ] && F "$v: old entry kept although the new one is ours"
    # c. VeraDroid.sh is the online installer: left alone, old entry kept (otherwise no launcher at all)
    reset; cp cloud/static/VeraDroid.sh "$N"; mk_ours "$O"
    run "$R"; run launcher_ensure
    cmp -s "$N" cloud/static/VeraDroid.sh || F "$v: installer VeraDroid.sh overwritten"
    [ -f "$O" ] || F "$v: old entry removed while VeraDroid.sh is the installer"
    grep -q "reScanFile $N" "$D/lipc.log" 2>/dev/null && F "$v: installer re-indexed as the launcher"
    # d. a user's own file with the old name: never deleted
    reset; mk_ours "$N"; echo 'my notes' > "$O"
    run "$R"; run launcher_ensure
    [ "$(cat "$O" 2>/dev/null)" = 'my notes' ] || F "$v: user's file with the old name deleted"
    # e. ensure: restores when missing; old entry still in the library DB → that one file is rescanned, only once
    reset; mk_ours "$O"
    run launcher_ensure
    [ -f "$N" ] && [ ! -e "$O" ] || F "$v: launcher_ensure did not migrate"
    grep -q "reScanFile $N" "$D/lipc.log" || F "$v: new entry not indexed by launcher_ensure"
    echo 1 > "$D/oldrows"; : > "$D/lipc.log"; mkdir -p "$N.sdr"; : > "$N.sdr/icon.png"
    run launcher_ensure; grep -q "reScanFile $O" "$D/lipc.log" || F "$v: stale old entry in the DB not rescanned"
    : > "$D/lipc.log"; run launcher_ensure; grep -q "reScanFile $O\|doFullScan" "$D/lipc.log" && F "$v: rescan repeated"
    check_others "$D/docs" "$v/e"
done
# start path calls the migration on every start
grep -q '^type launcher_restore >/dev/null 2>&1 && launcher_restore$' host/pw6/boot/veradroid.sh || F "pw6 veradroid.sh: no launcher_restore on start"
grep -q '^type launcher_restore >/dev/null 2>&1 && launcher_restore$' host/k49/boot/veradroid.sh || F "k49 veradroid.sh: no launcher_restore on start"
grep -q '^type launcher_migrate >/dev/null 2>&1 && launcher_migrate' host/legacy/boot/veradroid.sh || F "legacy veradroid.sh: no launcher_migrate on start"

# ---- 3. bootstrap*.sh: vd_write_launch_entry and remove_installer_later ----
for B in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    fn=$(awk '/^# BEGIN vd_write_launch_entry$/ { p = 1 } p { print } /^# END vd_write_launch_entry$/ { exit }' "$B")
    [ -n "$fn" ] || { F "$B: no vd_write_launch_entry"; continue; }
    a=$(grep -n '^vd_write_launch_entry() {' "$B" | cut -d: -f1); b=$(grep -n '^    vd_write_launch_entry "$_vl_out" "$_vl_d"' "$B" | cut -d: -f1)
    [ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ] || F "$B: vd_write_launch_entry not defined before use"
    # the early exits (already latest / patch / no server version) also sync the entry before the installer is deleted
    sed -n '/^remove_installer_later() {/,/^}/p' "$B" | sed -n 2p | grep -q '^    vd_launch_entry_sync ' || F "$B: remove_installer_later does not write the launch entry first"
    a=$(grep -n '^vd_launch_entry_sync() {' "$B" | cut -d: -f1); b=$(grep -n '^remove_installer_later$\|remove_installer_later;' "$B" | head -1 | cut -d: -f1)
    [ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ] || F "$B: vd_launch_entry_sync not defined before the first early exit"
    # full install and vd_launch_entry_sync must prepare the same content (same title), or they rewrite the entry back and forth
    sed -n '/^vd_launch_entry_sync() {/,/^}/p' "$B" | grep -q "sed 's/^# Name: .\*/# Name: VeraDroid 启动/'" || F "$B: sync does not set the 启动 title"
    sed -n '/^if \[ -f "\$TMP\/veradroid-pw6\/VeraDroid-Launch.sh" \]; then$/,/^fi$/p' "$B" | grep -q "sed 's/^# Name: .\*/# Name: VeraDroid 启动/'" || F "$B: full install does not set the 启动 title"
    D=$T/bs-${B##*/}; mkdir -p "$D"
    SRC=$D/ready.sh; mk_ours "$SRC"; echo '# ready' >> "$SRC"
    wr() { ( set -eu; vlog() { echo "$*" >> "$D/vlog"; }; eval "$fn"; _we_scan=; _we_retired=; rc=0; vd_write_launch_entry "$SRC" "$D/docs" || rc=$?; echo "rc=$rc scan=$_we_scan retired=$_we_retired" ) 2>&1; }
    N="$D/docs/VeraDroid.sh"; O="$D/docs/$OLDN"
    reset() { rm -rf "$D/docs"; mkdir -p "$D/docs"; mk_others "$D/docs"; }
    # fresh install
    reset; out=$(wr)
    [ "$out" = "rc=0 scan=1 retired=" ] || F "$B fresh: $out"
    cmp -s "$N" "$SRC" && [ -x "$N" ] || F "$B fresh: entry not written"
    ls -a "$D/docs" | grep -q '\.new$' && F "$B: temp file left in documents"
    # update over an old Chinese entry: replaced, only one left
    reset; mk_ours "$O" VeraDroid; mkdir -p "$O.sdr"; out=$(wr)
    [ "$out" = "rc=0 scan=1 retired=1" ] || F "$B migrate: $out"
    [ -e "$O" ] || [ -e "$O.sdr" ] && F "$B migrate: old entry left"
    [ "$(ls "$D/docs" | grep -c -e '^VeraDroid\.sh$' -e '^VeraDroid 启动\.sh$')" = 1 ] || F "$B migrate: $(ls "$D/docs" | tr '\n' ' ')"
    check_others "$D/docs" "$B migrate"
    # same content again: not rewritten (sh_integration delete + recreate bug), not re-indexed
    i0=$(ino "$N"); out=$(wr)
    [ "$out" = "rc=0 scan= retired=" ] || F "$B same: $out"
    [ "$(ino "$N")" = "$i0" ] || F "$B same: entry rewritten"
    # the running online installer has the same name: replaced through a new inode, its .sdr dropped; an open reader still sees the installer
    reset; cp cloud/static/VeraDroid.sh "$N"; mkdir -p "$N.sdr"; mk_ours "$O"
    exec 3< "$N"; i0=$(ino "$N"); out=$(wr)
    [ "$out" = "rc=0 scan=1 retired=1" ] || F "$B installer: $out"
    cmp -s "$N" "$SRC" || F "$B installer: not replaced by the launcher"
    [ "$(ino "$N")" != "$i0" ] || F "$B installer: rewritten in place (same inode)"
    [ -e "$N.sdr" ] && F "$B installer: installer .sdr kept"
    head -2 <&3 | grep -q 'VeraDroid 安装（在线）' || F "$B installer: the running installer's open file changed under it"
    exec 3<&-
    # the delayed delete after install spares the file once it holds the launcher; still deletes a real installer
    body=$(sed -n '/^remove_installer_later() {/,/^}/p' "$B" | sed -n "s/.*setsid sh -c '\\(.*\\)' sh \"\$VD_INSTALLER\".*/\\1/p" | sed 's/sleep 30; //')
    [ -n "$body" ] || F "$B: remove_installer_later body not found"
    sh -c "$body" sh "$N"; [ -f "$N" ] || F "$B: delayed installer delete removed the launch entry"
    cp cloud/static/VeraDroid.sh "$D/docs/VeraDroid-Experimental.sh"; sh -c "$body" sh "$D/docs/VeraDroid-Experimental.sh"
    [ -e "$D/docs/VeraDroid-Experimental.sh" ] && F "$B: delayed installer delete no longer deletes installers"
    # vd_launch_entry_sync (early exits): installer replaced from the program dir's backup entry, old entry gone, second run a no-op
    sy=$(sed -n '/^vd_launch_entry_sync() {/,/^}/p' "$B" | sed -e "s#/mnt/us/documents#$D/docs#g" -e "s#/mnt/base-us/documents#$D/docs#g")
    mkdir -p "$D/vd" "$D/bin"; printf '#!/bin/sh\necho "$*" >> %s/lipc.log\n' "$D" > "$D/bin/lipc-set-prop"; chmod 755 "$D/bin/lipc-set-prop"
    sed 's/^# Name: .*/# Name: VeraDroid 启动（备用，可拷进 documents）/' host/pw6/VeraDroid-Launch.sh > "$D/vd/VeraDroid-Launch.sh"
    syn() { ( set -eu; PATH=$D/bin:$PATH; VD=$D/vd; vlog() { :; }; vd_lipc() { "$@"; }; eval "$fn"; eval "$sy"; vd_launch_entry_sync; echo ok ) 2>&1; }
    reset; cp cloud/static/VeraDroid.sh "$N"; mk_ours "$O"; : > "$D/lipc.log"
    [ "$(syn)" = ok ] || F "$B sync: failed"
    vd_launch_is_ours_t() { head -5 "$1" | grep -q '^# Name: VeraDroid' && grep -q /mnt/base-us/veradroid/boot/veradroid.sh "$1"; }
    vd_launch_is_ours_t "$N" || F "$B sync: installer not replaced by the launcher"
    [ -e "$O" ] && F "$B sync: old entry kept"
    grep -q "trap '' PIPE" "$N" || F "$B sync: no trap PIPE"
    grep -q reScanFile "$D/lipc.log" || F "$B sync: not indexed"
    i0=$(ino "$N"); : > "$D/lipc.log"; syn >/dev/null; [ "$(ino "$N")" = "$i0" ] && ! grep -q reScanFile "$D/lipc.log" || F "$B sync: second run rewrote the entry"
    # someone else's VeraDroid.sh: not overwritten, old entry kept
    reset; echo 'user script' > "$N"; mk_ours "$O"; out=$(wr)
    case "$out" in rc=1*) ;; *) F "$B user file: $out" ;; esac
    [ "$(cat "$N")" = 'user script' ] || F "$B: user's VeraDroid.sh overwritten"
    [ -f "$O" ] || F "$B: old entry removed although no launcher was written"
    # a user's file with the old name is not ours: kept
    reset; echo 'my notes' > "$O"; wr >/dev/null
    [ "$(cat "$O")" = 'my notes' ] || F "$B: user's file with the old name deleted"
done

# ---- 4. KUAL restore-entry.sh ----
D=$T/kual; mkdir -p "$D/vd" "$D/bin"
printf '#!/bin/sh\necho "$*" >> %s/lipc.log\n' "$D" > "$D/bin/lipc-set-prop"; printf '#!/bin/sh\n' > "$D/bin/eips"; printf '#!/bin/sh\n' > "$D/bin/sleep"; chmod 755 "$D/bin/"*
sed -e "s#^VD=/mnt/base-us/veradroid\$#VD=$D/vd#" -e "s#/mnt/us/documents#$D/docs#g" -e "s#^PATH=.*#PATH=$D/bin:\$PATH#" kual/VeraDroid/restore-entry.sh > "$D/r.sh"
sed 's/^# Name: .*/# Name: VeraDroid 启动（备用，可拷进 documents）/' host/pw6/VeraDroid-Launch.sh > "$D/vd/VeraDroid-Launch.sh"
N="$D/docs/VeraDroid.sh"; O="$D/docs/$OLDN"
rm -rf "$D/docs"; mkdir -p "$D/docs"; mk_others "$D/docs"; mk_ours "$O"
sh "$D/r.sh" >/dev/null 2>&1 || F "restore-entry: failed"
[ "$(title "$N")" = "VeraDroid 启动" ] || F "restore-entry: title"
[ -e "$O" ] && F "restore-entry: old entry kept"
check_others "$D/docs" restore-entry
sh "$D/r.sh" >/dev/null 2>&1 || F "restore-entry: second run failed"
[ "$(ls "$D/docs" | grep -c -e '^VeraDroid\.sh$' -e '^VeraDroid 启动\.sh$')" = 1 ] || F "restore-entry: duplicates: $(ls "$D/docs" | tr '\n' ' ')"
rm -rf "$D/docs"; mkdir -p "$D/docs"; cp cloud/static/VeraDroid.sh "$N"; mk_ours "$O"
sh "$D/r.sh" >/dev/null 2>&1 && F "restore-entry: succeeded over the installer"
cmp -s "$N" cloud/static/VeraDroid.sh || F "restore-entry: installer overwritten"
[ -f "$O" ] || F "restore-entry: old entry removed while there is no launcher"

[ $fail = 0 ] && echo "launch-entry-ascii-test OK"
exit $fail
