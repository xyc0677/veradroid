#!/bin/sh
# Kindle 端完整版管理器（host/manager/veradroid-manager.sh）和它的 KUAL 外壳，在电脑上用假 curl / 假安装器跑一遍（2026-12-17）：
#  1. 清单和安装器地址：以前用 /bootstrap.json、/bootstrap-k49.json、/bootstrap-legacy.json、/bootstrap-k49.sh、/bootstrap-legacy.sh，
#     主站和镜像上全是 404，“检查更新 / 在线更新”永远连不上，k49 和老机型的“安装”下载失败。
#     现在按内核选 /static/bootstrap-<pw6|k49|legacy>[-beta].json；安装器 PW6 / k49 用 /bootstrap.sh，老机型用 /static/bootstrap-legacy.sh。
#  2. 在线更新：以前调 boot/lib/auto-update.sh apply（那是常驻循环，永远不返回）；现在跑安装器，VD_NO_START=1，k49 带 VD_EXPERIMENTAL=1，
#     不降级、没装时不更新。
#  3. 老机型第一次安装不绕过 VeraDroid-Legacy.sh 的风险确认。
#  4. 卸载 / 彻底卸载 / 完整重装 / 回到上一版：KUAL 里要点两次（10 秒到 2 分钟内），第一次什么都不删。
#  5. KUAL 外壳：装在 Kindle 上的管理器不认识这次的参数时，用插件自带的。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
MGR=$PWD/host/manager/veradroid-manager.sh
KBIN=$PWD/host/manager/kual/veradroid-manager/bin/veradroid-manager.sh

sh -n "$MGR" || F "sh -n manager"
sh -n "$KBIN" || F "sh -n KUAL wrapper"
python3 -m json.tool host/manager/kual/veradroid-manager/menu.json >/dev/null 2>&1 || F "menu.json is not valid JSON"

# ---- 404 地址不能再出现 ----
for bad in '"/bootstrap.json"' '"/bootstrap-k49.json"' '"/bootstrap-legacy.json"' '"/bootstrap-k49.sh"' '"/bootstrap-legacy.sh"' 'auto-update.sh" apply' 'find "$VD_DIR" -mindepth 1 -maxdepth 1 ! -name backup -exec'; do
    grep -qF -- "$bad" "$MGR" && F "manager still uses $bad"
done

# ---- 假服务器 ----
SITE=$T/site; mkdir -p "$SITE/static"
manifest() { printf '{\n  "version": "%s",\n  "url": "https://veradroid.wenjin.jp/bundles/x-%s.tar.gz",\n  "sha256": "00"\n}\n' "$2" "$2" > "$SITE/static/bootstrap-$1.json"; }
cat > "$T/fake-bootstrap.sh" <<'EOF'
#!/bin/sh
echo "VD_EXPERIMENTAL=${VD_EXPERIMENTAL:-} VD_NO_START=${VD_NO_START:-}" > "$FAKE_OUT/installer-env"
echo ran >> "$FAKE_OUT/installer-runs"
[ -n "${FAKE_NEWVER:-}" ] && printf '%s\n' "$FAKE_NEWVER" > "$VD_DIR/version"
exit "${FAKE_RC:-0}"
EOF
cp "$T/fake-bootstrap.sh" "$SITE/bootstrap.sh"; cp "$T/fake-bootstrap.sh" "$SITE/static/bootstrap-legacy.sh"
cat > "$T/curl" <<'EOF'
#!/bin/sh
out=-; url=
while [ $# -gt 0 ]; do
    case "$1" in
        -o) shift; out=$1 ;;
        -x|--resolve|--dns-servers|-w|-C|--connect-timeout|--max-time|-H|-F) shift ;;
        http://*|https://*) url=$1 ;;
    esac
    shift
done
echo "$url" >> "$FAKE_OUT/urls"
p=${url#*://}; p=/${p#*/}; p=${p%%\?*}
[ -f "$FAKE_SITE$p" ] || exit 22
if [ "$out" = - ]; then cat "$FAKE_SITE$p"; else cat "$FAKE_SITE$p" > "$out"; fi
EOF
chmod +x "$T/curl"

# 一台假 Kindle：$1=内核 $2=已装版本（空=没装）
kindle() {
    K=$T/k-$(echo "$1$2" | tr -c 'a-zA-Z0-9' _); rm -rf "$K"; mkdir -p "$K/top" "$K/us" "$K/out"
    if [ -n "$2" ]; then mkdir -p "$K/top/veradroid/boot"; echo "$2" > "$K/top/veradroid/version"; fi
    KERNEL=$1
}
run() { # 参数... → 输出在 $K/out/log
    VD_TOP=$K/top VD_US=$K/us VD_WORK=$K/work VD_KERNEL=$KERNEL VD_CURL=$T/curl VD_NO_EIPS=1 \
    VD_MIRROR=https://dl.wenjin.jp VD_CONFIRM_FILE=$K/confirm FAKE_SITE=$SITE FAKE_OUT=$K/out VD_DIR=$K/top/veradroid \
        sh "$MGR" "$@" < /dev/null > "$K/out/log" 2>&1
}
urls() { cat "$K/out/urls" 2>/dev/null; }

manifest pw6 2.0.141; manifest k49 2.10.137; manifest legacy 0.9.145

# ---- 检查更新：按内核选清单 ----
for c in "5.15.41-lab126 pw6" "6.1.0 pw6" "4.9.77-lab126 k49" "4.14.0 k49" "4.1.15-lab126 legacy" "3.0.35-lab126 legacy"; do
    set -- $c
    kindle "$1" 0.1; run --check-update
    urls | grep -q "/static/bootstrap-$2.json" || F "check-update on $1 should read bootstrap-$2.json (got: $(urls | tr '\n' ' '))"
    grep -q '有新版本' "$K/out/log" || F "check-update on $1 should report a newer version: $(tail -3 "$K/out/log")"
done
kindle 4.9.77-lab126 2.10.137; run --check-update
grep -q '已是最新' "$K/out/log" || F "same version should say up to date"
kindle 4.9.77-lab126 2.10.200; run --check-update
grep -q '比在线的' "$K/out/log" || F "newer local version should not be offered a downgrade"
grep -q '有新版本' "$K/out/log" && F "newer local version reported as outdated"
kindle 5.15.41-lab126 ""; run --check-update
grep -q '未安装' "$K/out/log" || F "check-update without install should say not installed"
# beta 通道
kindle 5.15.41-lab126 2.0.1; echo beta > "$K/top/veradroid/channel"; manifest pw6-beta 2.0.150; run --check-update
urls | grep -q '/static/bootstrap-pw6-beta.json' || F "beta channel should read bootstrap-pw6-beta.json"
# 镜像类别清单更新的话用它
kindle 5.15.41-lab126 2.0.1; echo ksc > "$K/top/veradroid/image-class"; manifest ksc 2.0.160; run --check-update
grep -q '2.0.160' "$K/out/log" || F "newer image-class manifest should win: $(grep 在线 "$K/out/log")"

# ---- 在线更新 ----
kindle 5.15.41-lab126 2.0.100; FAKE_NEWVER=2.0.141 run --update
urls | grep -q '/bootstrap.sh' || F "pw6 update should download /bootstrap.sh"
grep -q 'VD_EXPERIMENTAL=0 VD_NO_START=1' "$K/out/installer-env" 2>/dev/null || F "pw6 update env: $(cat "$K/out/installer-env" 2>/dev/null)"
grep -q '更新完成' "$K/out/log" || F "pw6 update should report success: $(tail -3 "$K/out/log")"
kindle 4.9.77-lab126 2.10.100; FAKE_NEWVER=2.10.137 run --update
grep -q 'VD_EXPERIMENTAL=1 VD_NO_START=1' "$K/out/installer-env" 2>/dev/null || F "k49 update env: $(cat "$K/out/installer-env" 2>/dev/null)"
urls | grep -q '/bootstrap.sh' || F "k49 update should download /bootstrap.sh"
kindle 4.1.15-lab126 0.9.100; FAKE_NEWVER=0.9.145 run --update
urls | grep -q '/static/bootstrap-legacy.sh' || F "legacy update should download static/bootstrap-legacy.sh"
grep -q 'VD_NO_START=1' "$K/out/installer-env" 2>/dev/null || F "legacy update should not start Android"
kindle 5.15.41-lab126 2.0.141; run --update
[ -f "$K/out/installer-runs" ] && F "same version must not run the installer"
kindle 5.15.41-lab126 2.0.200; run --update
[ -f "$K/out/installer-runs" ] && F "update must never downgrade"
kindle 5.15.41-lab126 ""; run --update
[ -f "$K/out/installer-runs" ] && F "update without install must not run the installer"
kindle 5.15.41-lab126 2.0.100; FAKE_NEWVER=2.0.100 run --update
grep -q '版本还是' "$K/out/log" || F "installer that did not change the version should be reported"
kindle 5.15.41-lab126 2.0.100; FAKE_RC=3 run --update; rc=$?
[ "$rc" = 3 ] || F "failed installer should propagate its exit code (got $rc)"
grep -q '退出码 3' "$K/out/log" || F "failed installer should be explained"

# ---- 安装 ----
kindle 4.1.15-lab126 ""; run --install
[ -f "$K/out/installer-runs" ] && F "legacy first install must go through VeraDroid-Legacy.sh confirmation"
grep -q 'VeraDroid-Legacy.sh' "$K/out/log" || F "legacy first install should point to VeraDroid-Legacy.sh"
kindle 4.9.77-lab126 ""; run --install
grep -q 'VD_EXPERIMENTAL=1 VD_NO_START=0' "$K/out/installer-env" 2>/dev/null || F "k49 install env: $(cat "$K/out/installer-env" 2>/dev/null)"

# ---- 点两次 ----
kindle 5.15.41-lab126 2.0.100; mkdir -p "$K/top/veradroid/backup"; echo b > "$K/top/veradroid/backup/book"
run --uninstall-all
[ -f "$K/top/veradroid/backup/book" ] || F "first tap of uninstall-all must not delete anything"
grep -q '需要确认' "$K/out/log" || F "first tap should ask for confirmation"
run --uninstall-all
[ -f "$K/top/veradroid/backup/book" ] || F "second tap within 10 s must not delete either"
echo "uninstall-all $(( $(date +%s) - 15 ))" > "$K/confirm"
run --uninstall-all
[ -d "$K/top/veradroid" ] && F "confirmed uninstall-all should remove veradroid: $(tail -3 "$K/out/log")"
kindle 5.15.41-lab126 2.0.100; echo "uninstall $(( $(date +%s) - 15 ))" > "$K/confirm"; run --uninstall-all
[ -d "$K/top/veradroid/boot" ] || F "confirmation of another action must not count"
kindle 5.15.41-lab126 2.0.100; echo "uninstall-all $(( $(date +%s) - 300 ))" > "$K/confirm"; run --uninstall-all
[ -d "$K/top/veradroid/boot" ] || F "confirmation older than 2 min must not count"
kindle 5.15.41-lab126 2.0.100; mkdir -p "$K/top/veradroid/backup"; echo b > "$K/top/veradroid/backup/book"; run --uninstall --yes
[ -d "$K/top/veradroid/boot" ] && F "uninstall --yes should uninstall"
[ -f "$K/top/veradroid/backup/book" ] || F "plain uninstall must keep backup/"
# ---- 卸载器故意留下装着书的系统盘镜像（空间不够 / 被占用，退出码 0）：不能报“没做完、再点一次”，再点也不能删镜像 ----
lowspace_kindle() {
    kindle 5.15.41-lab126 2.0.100; echo books > "$K/top/veradroid-sys.img"
    printf '#!/bin/sh\nrm -rf "%s/top/veradroid/boot"\nexit %s\n' "$K" "${1:-0}" > "$K/top/veradroid/boot/uninstall.sh"
}
lowspace_kindle; run --uninstall --yes; rc=$?
[ "$rc" = 0 ] || F "uninstaller rc 0 with the image kept must not be an error (rc $rc): $(tail -2 "$K/out/log")"
grep -q '再点一次' "$K/out/log" && F "kept image must not ask to tap uninstall again"
[ -f "$K/top/veradroid-sys.img" ] || F "kept image must stay after uninstall"
run --uninstall --yes
[ -f "$K/top/veradroid-sys.img" ] || F "second uninstall (old path, no boot/) must not delete the image with the books"
lowspace_kindle 1; run --uninstall --yes; rc=$?
[ "$rc" = 1 ] || F "uninstaller that stopped (rc 1) should be reported (rc $rc)"
lowspace_kindle; echo "uninstall-all $(( $(date +%s) - 15 ))" > "$K/confirm"; run --uninstall-all
[ -f "$K/top/veradroid-sys.img" ] && F "uninstall-all should also delete the kept image: $(tail -3 "$K/out/log")"
lowspace_kindle; mkdir -p "$K/sb/loop0/loop"; echo "/mnt/base-us/veradroid-sys.img" > "$K/sb/loop0/loop/backing_file"
( VD_SYSBLOCK=$K/sb; export VD_SYSBLOCK; run --uninstall-all --yes ); rc=$?
[ -f "$K/top/veradroid-sys.img" ] || F "uninstall-all must not delete an image still held by a loop device"
{ [ "$rc" = 1 ] && grep -q '重启' "$K/out/log"; } || F "uninstall-all with a busy image should ask for a reboot (rc $rc)"
kindle 5.15.41-lab126 2.0.100; run --clean-install
[ -f "$K/out/installer-runs" ] && F "clean-install first tap must not reinstall"
# 回到上一版
kindle 5.15.41-lab126 2.0.141; run --rollback
grep -q '没有可以回去的上一版' "$K/out/log" || F "rollback without host.bak should explain"
S=$K/top/system/veradroid; mkdir -p "$S/host.bak.20261216" "$S/rootfs.bak.20261216"; echo 2.0.139 > "$S/host.bak.20261216/version"
VD_SYS=$S run --rollback
[ -f "$K/top/veradroid/state/rollback.request" ] && F "rollback first tap must not write the request"
grep -q '2.0.139' "$K/out/log" || F "rollback should name the previous version"

# ---- 参数 ----
kindle 5.15.41-lab126 2.0.1; run --resize-mb; [ $? = 2 ] || F "--resize-mb without a value should exit 2"
kindle 5.15.41-lab126 2.0.1; run --bogus; [ $? = 2 ] || F "unknown option should exit 2"
kindle 5.15.41-lab126 2.0.1; run --status; grep -q '版本 Version：2.0.1' "$K/out/log" || F "status should show the version"

# ---- KUAL 外壳选管理器 ----
W=$T/w/extensions/veradroid-manager; mkdir -p "$W/bin"; cp "$KBIN" "$W/bin/"
printf '#!/bin/sh\necho bundled "$@"\n# --status|  --rollback|\n' > "$W/veradroid-manager.sh"
OLD=$T/old.sh; printf '#!/bin/sh\necho old "$@"\n# --status|  --wipe|\n' > "$OLD"
# 电脑上不是 root：去掉外壳开头的 su 重跑
sed -e "s#/mnt/base-us/veradroid/manager/veradroid-manager.sh#$OLD#g" -e '/^if \[ "$(id -u/,/^fi$/d' "$W/bin/veradroid-manager.sh" > "$W/bin/w.sh"
grep -q 'id -u 2>/dev/null)" != 0' "$W/bin/w.sh" && F "test could not strip the root check from the wrapper"
# 插件自带的优先（Kindle 上 veradroid/manager/ 里的只可能是旧副本）；自带的不认识才用装着的
o=$(sh "$W/bin/w.sh" --status 2>&1); case "$o" in "bundled --status") ;; *) F "wrapper should prefer the bundled manager (got $o)" ;; esac
o=$(sh "$W/bin/w.sh" --wipe 2>&1); case "$o" in "old --wipe") ;; *) F "wrapper should fall back to the installed manager for an option only it knows (got $o)" ;; esac
# su：先试哪个 su 能用，只 exec 一次，退出码原样带回（以前管理器失败会换下一个 su 再跑一遍）
if [ "$(id -u)" != 0 ]; then
    for n in 1 2; do printf '#!/bin/sh\necho su%s >> %s/su.log\n[ "$2" = "id -u" ] && { echo 0; exit 0; }\nFAKE_UID=0 exec sh -c "$2"\n' "$n" "$T" > "$T/su$n"; chmod +x "$T/su$n"; done
    printf '#!/bin/sh\necho subad >> %s/su.log\n[ "$2" = "id -u" ] && { echo 1000; exit 0; }\nexit 1\n' "$T" > "$T/subad"; chmod +x "$T/subad"
    sed -e "s#/var/local/mkk/su /var/local/kmc/bin/su /var/local/kmc/kindlehf/bin/su /usr/bin/su /bin/su#$T/subad $T/su1 $T/su2#" -e 's/sleep 6; exit 1/exit 1/' -e 's/"$(id -u 2>\/dev\/null)" != 0/"${FAKE_UID:-$(id -u)}" != 0/' "$W/bin/veradroid-manager.sh" > "$W/bin/s.sh"
    export FAKE_UID
    printf '#!/bin/sh\necho "bundled [$1] [$2]"\nexit 3\n# --status|\n' > "$W/veradroid-manager.sh"
    rm -f "$T/su.log"; o=$(sh "$W/bin/s.sh" --status "a b'c" 2>&1); rc=$?
    [ "$rc" = 3 ] || F "wrapper should pass the manager's exit code through su (got $rc)"
    [ "$(tr '\n' ' ' < "$T/su.log")" = "subad su1 su1 " ] || F "wrapper should probe su then run once (got $(tr '\n' ' ' < "$T/su.log"))"
    case "$o" in "bundled [--status] [a b'c]") ;; *) F "arguments must survive su (got $o)" ;; esac
fi

# ---- #420：没装上的 Oasis 2（4.1 内核，序列号不在表里）诊断报告 ----
# 以前报“机型 unknown”和“未检测到 /dev/binder 且缺少 kmod/4.1.15-lab126”，用户以为内核没适配；安装停在哪一步也看不到。
kindle 4.1.15-lab126 ""
mkdir -p "$K/us/veradroid/logs"
printf '%s\n' "==== KUAL install.sh online: uid=0 kernel 4.1.15-lab126 fw=Kindle 5.16.2.1.1" \
    "emulator-only model (4.1 内核（PW4 / 入门款 2019 / Oasis 2 / Oasis 3）, fw 5.16.2.1.1): warning shown, waiting for the second tap" > "$K/us/veradroid/logs/install.log"
VD_DT_COMPAT="fsl,imx7d-zelda fsl,imx7d " VD_REPORT=$K/us/report.txt run --diagnose
grep -q '机型/家族 : oa2 / legacy' "$K/us/report.txt" || F "4.1 zelda without pid ns should be oa2: $(grep '机型/家族' "$K/us/report.txt")"
grep -q '缺少 kmod' "$K/us/report.txt" && F "not installed must not say 缺少 kmod"
grep -q '尚未安装：这台 Kindle 的内核（4.1.15-lab126）没有自带 binder' "$K/us/report.txt" || F "not installed should explain modules come with the package"
grep -q '\[10. 安装日志' "$K/us/report.txt" || F "report should include the install log section"
grep -q 'waiting for the second tap' "$K/us/report.txt" || F "report should carry the install log tail"
grep -q '安装只点了一次' "$K/us/report.txt" || F "a single tap without confirmation should be called out"
kindle 4.1.15-lab126 ""
VD_DT_COMPAT="fsl,imx6sll-rex fsl,imx6sll " VD_REPORT=$K/us/report.txt run --diagnose
grep -q '机型/家族 : pw4 / legacy' "$K/us/report.txt" || F "4.1 imx6sll wide screen should be pw4: $(grep '机型/家族' "$K/us/report.txt")"
grep -q '(没有安装日志)' "$K/us/report.txt" || F "no install log should be said plainly"

# ---- KUAL 菜单每项都是管理器认识的参数 ----
for a in $(sed -n 's/.*veradroid-manager.sh \(--[a-z-]*\)".*/\1/p' host/manager/kual/veradroid-manager/menu.json); do
    grep -q -e "$a|" "$MGR" || F "menu item $a is not handled by the manager"
done

# 停止：和 KUAL 停止一样 cd /、带停止原因；stop.sh 卡住时最多等 VD_STOP_WAIT 秒（#529 退出超时保护以后，KUAL 界面不能一直挂着）
kindle 5.15.41-lab126 2.0.170; mkdir -p "$K/work"; sleep 60 >/dev/null 2>&1 & _andr=$!; echo $_andr > "$K/work/pid"
printf '#!/bin/sh
pwd > "%s/out/stop-cwd"; echo "$VD_STOP_REASON" > "%s/out/stop-reason"; kill %s
' "$K" "$K" "$_andr" > "$K/top/veradroid/boot/stop.sh"
run --stop; rc=$?
{ [ "$rc" = 0 ] && grep -q '已停止' "$K/out/log"; } || F "stop should succeed: $(tail -2 "$K/out/log")"
[ "$(cat "$K/out/stop-cwd" 2>/dev/null)" = / ] || F "stop.sh should run from / (got $(cat "$K/out/stop-cwd" 2>/dev/null))"
[ "$(cat "$K/out/stop-reason" 2>/dev/null)" = "manager stop" ] || F "stop.sh should get VD_STOP_REASON"
sleep 60 >/dev/null 2>&1 & _andr=$!; echo $_andr > "$K/work/pid"
printf '#!/bin/sh
sleep 20
' > "$K/top/veradroid/boot/stop.sh"
_t0=$(date +%s); ( VD_STOP_WAIT=2; export VD_STOP_WAIT; run --stop ); rc=$?; _t1=$(date +%s)
{ [ "$rc" = 1 ] && [ $((_t1 - _t0)) -lt 10 ] && grep -q '还没做完' "$K/out/log"; } || F "a hung stop.sh must not hang the manager (rc $rc, $((_t1 - _t0)) s)"
kill $_andr 2>/dev/null; wait $_andr 2>/dev/null

[ "$fail" = 0 ] && echo "PASS manager-kindle-test"
exit "$fail"
