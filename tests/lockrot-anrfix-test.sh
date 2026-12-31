#!/bin/sh
# 横屏锁自然方向（PhoneWindowManager 补丁 + lockrot_prepare）与 anrfix_prepare 平滑原地升级回归测试
set -eu
cd "$(dirname "$0")/.." || exit 2

fail() { echo "FAIL: $*" >&2; exit 1; }

# 1. 静态语法与三线一致性校验
python3 -m py_compile android/small-patches.py || fail "small-patches.py py_compile failed"
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT

for h in pw6 k49 legacy; do
    c=host/$h/boot/lib/container.sh
    sh -n "$c" || fail "sh -n failed on $c"
    grep -q '^    lockrot_prepare ' "$c" || fail "$c: container_start does not call lockrot_prepare"
    grep -q '^ANRFIX_PREV_MD5S=' "$c" || fail "$c: missing ANRFIX_PREV_MD5S"
    sed -n '/^anrfix_prepare()/,/^}/p' "$c" > "$T/af.$h"
    sed -n '/^lockrot_prepare()/,/^}/p' "$c" > "$T/lr.$h"
done
cmp -s "$T/af.pw6" "$T/af.k49" && cmp -s "$T/af.pw6" "$T/af.legacy" || fail "anrfix_prepare differs between hosts"
cmp -s "$T/lr.pw6" "$T/lr.k49" && cmp -s "$T/lr.pw6" "$T/lr.legacy" || fail "lockrot_prepare differs between hosts"

# 2. PhoneWindowManager.java 补丁命中与幂等性验证
mkdir -p "$T/src/frameworks/base/services/core/java/com/android/server/policy"
PWM="$T/src/frameworks/base/services/core/java/com/android/server/policy/PhoneWindowManager.java"
cat > "$PWM" <<'EOF'
package com.android.server.policy;
import android.provider.Settings;
import android.view.Surface;
public class PhoneWindowManager {
    @Override
    public int rotationForOrientationLw(int orientation, int lastRotation) {
        if (mForceDefaultOrientation) {
            return Surface.ROTATION_0;
        }
        return lastRotation;
    }
}
EOF

python3 - "$T/src" <<'PY'
import ast, os, sys

src = sys.argv[1]
code = open("android/small-patches.py", encoding="utf-8").read()
tree = ast.parse(code)
patches = None
for node in tree.body:
    if isinstance(node, ast.Assign) and any(getattr(t, "id", None) == "PATCHES" for t in node.targets):
        patches = ast.literal_eval(node.value)
        break
assert patches is not None, "PATCHES not found"
pwm_patches = [p for p in patches if p[0].endswith("PhoneWindowManager.java")]
assert len(pwm_patches) >= 1, f"expected >=1 PhoneWindowManager patch, got {len(pwm_patches)}"
rel, old, new = pwm_patches[-1][:3]
assert "persist.veradroid.lockrot" in new
assert "/dev/kfb/lockrot" in new
assert "vd_lock_rot" in new
assert "Surface.ROTATION_0" in new

p = os.path.join(src, rel)
for run in (1, 2):
    for patch in pwm_patches:
        _, p_old, p_new = patch[:3]
        s = open(p, encoding="utf-8").read()
        if p_new in s:
            continue
        if p_old not in s and len(patch) > 3:
            continue
        assert p_old in s, f"old text not found on run {run}"
        open(p, "w", encoding="utf-8").write(s.replace(p_old, p_new, 1))

final = open(p, encoding="utf-8").read()
assert final.count("persist.veradroid.lockrot") == 1, "patch duplicated on second run"
assert final.count("/dev/kfb/lockrot") == 1, "lockrot file fallback duplicated on second run"
assert final.count("return Surface.ROTATION_0;") == 2  # 1 injected + 1 original mForceDefaultOrientation
PY

# 3. 兼容 macOS / Linux 的 md5sum 垫片（仅测试沙箱使用）
mkdir -p "$T/bin"
if command -v md5sum >/dev/null 2>&1; then
    MD5_CMD=md5sum
else
    cat > "$T/bin/md5sum" <<'EOF'
#!/bin/sh
if [ $# -eq 0 ]; then
    md5 -q
else
    for f in "$@"; do
        printf '%s  %s\n' "$(md5 -q "$f")" "$f"
    done
fi
EOF
    chmod +x "$T/bin/md5sum"
    PATH="$T/bin:$PATH"
    export PATH
    MD5_CMD="$T/bin/md5sum"
fi

# 提取 pw6 的 rot_deg / lockrot_prepare / anrfix_prepare 到独立库文件以便测试
{
    echo 't() { echo "LOG $*"; }'
    sed -n '/^rot_deg()/p' host/pw6/boot/lib/container.sh
    sed -n '/^lockrot_prepare()/,/^}/p' host/pw6/boot/lib/container.sh
    sed -n '/^anrfix_prepare()/,/^}/p' host/pw6/boot/lib/container.sh
} > "$T/lib.sh"

# 4. lockrot_prepare 全矩阵测试
SYS="$T/sys"
mkdir -p "$SYS/data"
check_lr() {
    rot=$1; lock=$2; want=$3
    KFB_ROTATE="$rot" KFB_LOCK_ROT="$lock" SYS="$SYS" sh -c '. "'"$T"'/lib.sh"; lockrot_prepare' >/dev/null
    got=$(cat "$SYS/data/property/persist.veradroid.lockrot")
    [ "$got" = "$want" ] || fail "lockrot(rot=$rot, KFB_LOCK_ROT=$lock): got '$got', want '$want'"
    # 确保没有尾随换行
    [ "$(wc -c < "$SYS/data/property/persist.veradroid.lockrot" | tr -d ' ')" = 1 ] || fail "persist.veradroid.lockrot has unexpected length"
}
check_lr 0   "" 0
check_lr 180 "" 0
check_lr 90  "" 1
check_lr 270 "" 1
check_lr 90  0  0
check_lr 270 0  0
check_lr 0   1  1
check_lr 0   "" 0

# 5. anrfix_prepare 原版升级 -> 旧补丁平滑升级（保留 .vdorig）-> 幂等 -> ANR_FIX=0 回退 -> 未知版本跳过
R="$T/r"; VD="$T/vd"
mkdir -p "$R/system/framework" "$VD/bin"
printf 'ORIGINAL_SERVICES_JAR_CONTENT\n' > "$T/orig.jar"
printf 'PATCHED_V1_SERVICES_JAR_CONTENT\n' > "$T/v1.jar"
printf 'PATCHED_V2_SERVICES_JAR_CONTENT\n' > "$T/v2.jar"
printf 'UNKNOWN_SERVICES_JAR_CONTENT\n' > "$T/unknown.jar"

ORIG_MD5=$("$MD5_CMD" < "$T/orig.jar" | cut -c1-32)
V1_MD5=$("$MD5_CMD" < "$T/v1.jar" | cut -c1-32)
V2_MD5=$("$MD5_CMD" < "$T/v2.jar" | cut -c1-32)

run_af() {
    R="$R" VD="$VD" \
    ANRFIX_FILE="$1" ANRFIX_DST="$2" \
    ANRFIX_ORIG_MD5="$ORIG_MD5" ANRFIX_NEW_MD5="$3" ANRFIX_PREV_MD5S="$4" \
    ANR_FIX="$5" \
    sh -c '. "'"$T"'/lib.sh"; anrfix_prepare'
}

# 5a. 原版 -> v1
cp "$T/orig.jar" "$R/system/framework/services.jar"
cp "$T/v1.jar" "$VD/bin/services.jar"
rm -f "$R/system/framework/services.jar.vdorig"
out=$(run_af services.jar system/framework/services.jar "$V1_MD5" "" 1)
case "$out" in *"installed"*) ;; *) fail "5a orig->v1 failed: $out" ;; esac
cmp -s "$R/system/framework/services.jar" "$T/v1.jar" || fail "5a dst is not v1"
cmp -s "$R/system/framework/services.jar.vdorig" "$T/orig.jar" || fail "5a .vdorig is not orig"

# 5b. v1 -> v2 平滑原地升级（绝不覆盖已有 .vdorig 原版备份）
cp "$T/v2.jar" "$VD/bin/services.jar"
out=$(run_af services.jar system/framework/services.jar "$V2_MD5" "$V1_MD5" 1)
case "$out" in *"installed"*) ;; *) fail "5b v1->v2 upgrade failed: $out" ;; esac
cmp -s "$R/system/framework/services.jar" "$T/v2.jar" || fail "5b dst is not v2"
cmp -s "$R/system/framework/services.jar.vdorig" "$T/orig.jar" || fail "5b .vdorig was overwritten!"

# 5c. 已是 v2 时再次运行幂等跳过
out=$(run_af services.jar system/framework/services.jar "$V2_MD5" "$V1_MD5" 1)
[ -z "$out" ] || fail "5c expected no-op when already v2, got: $out"
cmp -s "$R/system/framework/services.jar.vdorig" "$T/orig.jar" || fail "5c .vdorig changed"

# 5d. ANR_FIX=0 从 v2 回退回原版
out=$(run_af services.jar system/framework/services.jar "$V2_MD5" "$V1_MD5" 0)
case "$out" in *"restored"*) ;; *) fail "5d ANR_FIX=0 restore failed: $out" ;; esac
cmp -s "$R/system/framework/services.jar" "$T/orig.jar" || fail "5d dst not restored to orig"
[ ! -e "$R/system/framework/services.jar.vdorig" ] || fail "5d .vdorig still exists after restore"

# 5e. 未知版本镜像：不改文件、不建 .vdorig
cp "$T/unknown.jar" "$R/system/framework/services.jar"
out=$(run_af services.jar system/framework/services.jar "$V2_MD5" "$V1_MD5" 1)
case "$out" in *"not the expected image version"*) ;; *) fail "5e expected skip log, got: $out" ;; esac
cmp -s "$R/system/framework/services.jar" "$T/unknown.jar" || fail "5e unknown jar was modified"
[ ! -e "$R/system/framework/services.jar.vdorig" ] || fail "5e .vdorig created for unknown jar"

# 5f. legacy 的 .gz 格式（services.odex.gz）从 v1 平滑升级到 v2
mkdir -p "$R/system/framework/oat/arm"
cp "$T/orig.jar" "$R/system/framework/oat/arm/services.odex"
gzip -c "$T/v1.jar" > "$VD/bin/services.odex.gz"
out=$(run_af services.odex.gz system/framework/oat/arm/services.odex "$V1_MD5" "" 1)
case "$out" in *"installed"*) ;; *) fail "5f gz orig->v1 failed: $out" ;; esac
gzip -c "$T/v2.jar" > "$VD/bin/services.odex.gz"
out=$(run_af services.odex.gz system/framework/oat/arm/services.odex "$V2_MD5" "$V1_MD5" 1)
case "$out" in *"installed"*) ;; *) fail "5f gz v1->v2 failed: $out" ;; esac
cmp -s "$R/system/framework/oat/arm/services.odex" "$T/v2.jar" || fail "5f gz dst is not v2"
cmp -s "$R/system/framework/oat/arm/services.odex.vdorig" "$T/orig.jar" || fail "5f gz .vdorig was overwritten"

echo "lockrot-anrfix: ok"
