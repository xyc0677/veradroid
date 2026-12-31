#!/bin/sh
# tools/kual/check-live-downloads.py：一致 / 旧脚本 / 包里缺文件 / 取不到，结论和退出码都要对（全在本地临时目录，不联网）
cd "$(dirname "$0")/.." || exit 2
T=$(mktemp -d) || exit 2; trap 'rm -rf "$T"' EXIT
fail=0; S=$T/static; mkdir -p "$S"
run() { python3 tools/kual/check-live-downloads.py --base "$S" >"$T/out" 2>&1; rc=$?; }
want() { [ "$rc" = "$1" ] && grep -q -- "$2" "$T/out" || { echo "FAIL $3 (rc=$rc)"; cat "$T/out"; fail=1; }; }
cp cloud/static/VeraDroid*.sh cloud/static/bootstrap*.sh cloud/static/VeraDroid*.zip cloud/static/veradroid*.zip host/manager/veradroid-manager.sh "$S/"
run; want 0 '落后 0，取不到 0' '全部一致'
echo '# old' >>"$S/veradroid-manager.sh"; run; want 1 '^落后 *veradroid-manager.sh' '旧脚本'
cp host/manager/veradroid-manager.sh "$S/"
python3 - "$S/veradroid-kual.zip" <<'PY'
import sys, zipfile
p = sys.argv[1]
with zipfile.ZipFile(p) as z: keep = [(i, z.read(i)) for i in z.infolist() if not i.filename.endswith('/rollback.sh')]
with zipfile.ZipFile(p, 'w') as z:
    for i, d in keep: z.writestr(i, d)
PY
run; want 1 '缺 extensions/VeraDroid/rollback.sh' '包里缺文件'
echo broken >"$S/veradroid-kual.zip"; run; want 1 '不是完整的 zip' '坏 zip'
cp cloud/static/veradroid-kual.zip "$S/"; rm "$S/VeraDroid.zip"; run; want 2 '^取不到 *VeraDroid.zip' '取不到'
[ "$fail" = 0 ] && echo "PASS check-live-downloads-test"
exit "$fail"
