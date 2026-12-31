#!/bin/sh
# 横屏锁定自然方向（PhoneWindowManager 补丁 + 三线 container.sh LOCK_ROT / anrfix_prepare）静态与单元测试
set -eu
cd "$(dirname "$0")/.." || exit 2

fail() { echo "FAIL: $*" >&2; exit 1; }

# 1. Python 字节码编译检查与三线 POSIX sh 语法检查
python3 -m py_compile android/small-patches.py || fail "py_compile android/small-patches.py failed"

T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT

for h in pw6 k49 legacy; do
    c=host/$h/boot/lib/container.sh
    sh -n "$c" || fail "sh -n failed: $c"
    grep -q '^    lockrot_prepare ' "$c" || fail "$c: container_start missing lockrot_prepare"
    grep -q '^ANRFIX_PREV_MD5S=' "$c" || fail "$c: missing ANRFIX_PREV_MD5S"
    sed -n '/^anrfix_prepare()/,/^}/p' "$c" > "$T/af.$h"
    sed -n '/^lockrot_prepare()/,/^}/p' "$c" > "$T/lr.$h"
done
cmp -s "$T/af.pw6" "$T/af.k49" && cmp -s "$T/af.pw6" "$T/af.legacy" || fail "anrfix_prepare mismatch across hosts"
cmp -s "$T/lr.pw6" "$T/lr.k49" && cmp -s "$T/lr.pw6" "$T/lr.legacy" || fail "lockrot_prepare mismatch across hosts"

# 2. 验证 small-patches.py 对模拟 PhoneWindowManager.java 的打补丁、旧版升级与幂等性
PWM_REL="frameworks/base/services/core/java/com/android/server/policy/PhoneWindowManager.java"
mkdir -p "$T/src_fresh/$(dirname "$PWM_REL")" "$T/src_old/$(dirname "$PWM_REL")"

cat > "$T/src_fresh/$PWM_REL" <<'EOF'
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

cat > "$T/src_old/$PWM_REL" <<'EOF'
package com.android.server.policy;
import android.provider.Settings;
import android.view.Surface;
public class PhoneWindowManager {
    @Override
    public int rotationForOrientationLw(int orientation, int lastRotation) {
        final int vdLockRot = (mContext != null)
                ? Settings.Global.getInt(mContext.getContentResolver(), "vd_lock_rot", 0) : 0;
        if (vdLockRot == 1 || (vdLockRot != -1
                && android.os.SystemProperties.getInt("persist.veradroid.lockrot", 0) == 1)) { // VeraDroid
            return Surface.ROTATION_0;
        }
        if (mForceDefaultOrientation) {
            return Surface.ROTATION_0;
        }
        return lastRotation;
    }
}
EOF

python3 - "$T/src_fresh" "$T/src_old" "$PWM_REL" <<'PY'
import importlib.util, os, sys

spec = importlib.util.spec_from_file_location("small_patches", "android/small-patches.py")
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)

fresh_dir, old_dir, rel = sys.argv[1], sys.argv[2], sys.argv[3]

# 干净源码首次打补丁 + 二次运行幂等
mod.apply_patches(fresh_dir, only=rel)
first = open(os.path.join(fresh_dir, rel), encoding="utf-8").read()
assert 'SystemProperties.getInt("persist.veradroid.lockrot", 0) == 1' in first
assert 'new java.io.File("/dev/kfb/lockrot").exists()' in first
assert first.count("return Surface.ROTATION_0;") == 2

mod.apply_patches(fresh_dir, only=rel)
second = open(os.path.join(fresh_dir, rel), encoding="utf-8").read()
assert first == second, "fresh patch not idempotent"

# 旧版补丁平滑升级 + 二次运行幂等
mod.apply_patches(old_dir, only=rel)
upgraded = open(os.path.join(old_dir, rel), encoding="utf-8").read()
assert upgraded == first, "upgraded patch differs from fresh patch"

mod.apply_patches(old_dir, only=rel)
upgraded2 = open(os.path.join(old_dir, rel), encoding="utf-8").read()
assert upgraded2 == upgraded, "upgraded patch not idempotent"
PY

# 3. 兼容 macOS / Linux 的 md5sum 垫片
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

# 提取三线公共函数
{
    echo 't() { echo "LOG $*"; }'
    sed -n '/^rot_deg()/p' host/pw6/boot/lib/container.sh
    sed -n '/^lockrot_prepare()/,/^}/p' host/pw6/boot/lib/container.sh
    sed -n '/^anrfix_prepare()/,/^}/p' host/pw6/boot/lib/container.sh
} > "$T/lib.sh"

# 4. 验证 LOCK_ROT 与 /dev/kfb/lockrot + persist.veradroid.lockrot 联动
X="$T/kfb"; SYS="$T/sys"
mkdir -p "$X" "$SYS/data"

check_lockrot() {
    rot=$1; lr=$2; want_file=$3; want_prop=$4
    KFB_ROTATE="$rot" LOCK_ROT="$lr" KFB_LOCK_ROT="" X="$X" SYS="$SYS" \
        sh -c '. "'"$T"'/lib.sh"; lockrot_prepare' >/dev/null
    if [ "$want_file" = 1 ]; then
        [ -f "$X/lockrot" ] || fail "rot=$rot LOCK_ROT=$lr: expected $X/lockrot to exist"
    else
        [ ! -e "$X/lockrot" ] || fail "rot=$rot LOCK_ROT=$lr: expected $X/lockrot to be removed"
    fi
    got_prop=$(cat "$SYS/data/property/persist.veradroid.lockrot")
    [ "$got_prop" = "$want_prop" ] || fail "rot=$rot LOCK_ROT=$lr: prop='$got_prop', want '$want_prop'"
}

check_lockrot 90  "" 1 1
check_lockrot 270 "" 1 1
check_lockrot 90  0  0 0
check_lockrot 270 0  0 0
check_lockrot 90  "" 1 1
check_lockrot 0   "" 0 0
check_lockrot 270 "" 1 1
check_lockrot 180 "" 0 0
check_lockrot 0   1  1 1
check_lockrot 0   "" 0 0

# 5. 验证 anrfix_prepare 兼容旧版 ANR 补丁升级且绝不覆盖已有 .vdorig
R="$T/r"; VD="$T/vd"
mkdir -p "$R/system/framework" "$VD/bin"
printf 'ORIG_SERVICES_IMAGE\n' > "$T/orig.jar"
printf 'OLD_ANRFIX_1C93\n' > "$T/old.jar"
printf 'NEW_LOCKROT_JAR\n' > "$T/new.jar"
ORIG_MD5=$("$MD5_CMD" < "$T/orig.jar" | cut -c1-32)
OLD_MD5=$("$MD5_CMD" < "$T/old.jar" | cut -c1-32)
NEW_MD5=$("$MD5_CMD" < "$T/new.jar" | cut -c1-32)

cp "$T/orig.jar" "$R/system/framework/services.jar.vdorig"
cp "$T/old.jar" "$R/system/framework/services.jar"
cp "$T/new.jar" "$VD/bin/services.jar"

out=$(R="$R" VD="$VD" \
    ANRFIX_FILE=services.jar ANRFIX_DST=system/framework/services.jar \
    ANRFIX_ORIG_MD5="$ORIG_MD5" ANRFIX_NEW_MD5="$NEW_MD5" ANRFIX_PREV_MD5S="$OLD_MD5" \
    ANR_FIX=1 sh -c '. "'"$T"'/lib.sh"; anrfix_prepare')
case "$out" in *"installed"*) ;; *) fail "upgrade from old anrfix failed: $out" ;; esac
cmp -s "$R/system/framework/services.jar" "$T/new.jar" || fail "services.jar not upgraded to new"
cmp -s "$R/system/framework/services.jar.vdorig" "$T/orig.jar" || fail ".vdorig backup was overwritten"

echo "lockrot-test: ALL PASSED"
