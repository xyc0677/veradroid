#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Cross-repo regression guard for VeraDroid Mainline (wt-audit-106).
# Exits 0 only when every syntax, ARMv7 IDIV_COUNT=0, and fix-invariant check passes.
set -eu

REPO_DIR=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
PASS=0
FAIL=0

ok()   { PASS=$((PASS + 1)); printf '  [PASS] %s\n' "$1"; }
fail() { FAIL=$((FAIL + 1)); printf '  [FAIL] %s\n' "$1" >&2; }

echo "=== VeraDroid Mainline Regression Guard ($REPO_DIR) ==="

# 1. POSIX / BusyBox sh -n syntax check on every .sh under host/
echo "--- 1. Shell syntax (sh -n) ---"
SH_TOTAL=0
SH_BAD=0
for f in $(find "$REPO_DIR/host" -type f -name '*.sh' | sort); do
    SH_TOTAL=$((SH_TOTAL + 1))
    if ! sh -n "$f" 2>/dev/null; then
        fail "sh -n failed: ${f#$REPO_DIR/}"
        SH_BAD=$((SH_BAD + 1))
    fi
done
if [ "$SH_TOTAL" -gt 0 ] && [ "$SH_BAD" -eq 0 ]; then
    ok "sh -n passed on all $SH_TOTAL shell scripts under host/"
elif [ "$SH_TOTAL" -eq 0 ]; then
    fail "no .sh files found under host/"
fi

# 2. ARMv7 IDIV_COUNT=0 check on all native binaries
echo "--- 2. ARMv7 no-IDIV (sdiv/udiv == 0) ---"
OBJDUMP=""
for cand in arm-linux-gnueabihf-objdump llvm-objdump /opt/homebrew/opt/llvm/bin/llvm-objdump objdump; do
    if command -v "$cand" >/dev/null 2>&1; then
        OBJDUMP=$cand
        break
    fi
done
if [ -z "$OBJDUMP" ]; then
    fail "no objdump tool found (need arm-linux-gnueabihf-objdump, llvm-objdump, or objdump)"
else
    BIN_TOTAL=0
    for b in $(find "$REPO_DIR/host" -type f \( \
        -name 'veradroid-epd' -o -name 'veradroid-input' -o -name 'vdd' \
        -o -name 'vdminipanel' -o -name 'libvdshim.so' -o -name 'hwcomposer.kindle.so' \
    \) | sort); do
        BIN_TOTAL=$((BIN_TOTAL + 1))
        rel=${b#$REPO_DIR/}
        # 去掉符号的 Thumb-2 程序，GNU objdump 会按 ARM 硬解码，常量偶尔像除法指令（误报）：入口是奇数地址就按 Thumb 解码
        thumb=; case "$OBJDUMP" in *llvm*) ;; *) [ "$(od -An -tu1 -j24 -N1 "$b" | awk '{print $1 % 2}')" = 1 ] && thumb="-M force-thumb" ;; esac
        idiv=$("$OBJDUMP" -d $thumb "$b" 2>/dev/null | grep -cE '[[:space:]](sdiv|udiv)[[:space:]]' || true)
        if [ "${idiv:-0}" = "0" ]; then
            ok "IDIV_COUNT=0: $rel"
        else
            fail "IDIV_COUNT=$idiv (must be 0): $rel"
        fi
    done
    [ "$BIN_TOTAL" -gt 0 ] || fail "no ARMv7 native binaries found under host/"
fi

# 3. Config & Fix Invariants
echo "--- 3. Config & Fix Invariants ---"

for fam in pw6 k49 legacy; do
    c="$REPO_DIR/host/$fam/boot/lib/container.sh"
    if grep -q -- '--anim-mode \${KFB_ANIM_MODE:-0}' "$c" && ! grep -q -- '--anim-mode \${KFB_ANIM_MODE:-1}' "$c"; then
        ok "$fam container.sh uses --anim-mode \${KFB_ANIM_MODE:-0}"
    else
        fail "$fam container.sh missing --anim-mode \${KFB_ANIM_MODE:-0} or regressed to :-1"
    fi

    cmdf="$REPO_DIR/host/$fam/boot/lib/cmd.sh"
    if grep -q 'app_files_dir_fix' "$cmdf"; then
        ok "$fam cmd.sh contains app_files_dir_fix"
    else
        fail "$fam cmd.sh missing app_files_dir_fix"
    fi

    slp="$REPO_DIR/host/$fam/boot/lib/sleep.sh"
    if grep -q 'wifi\.useroff' "$slp" && grep -q 'sleep_wifi_restore' "$slp" && grep -qE 'for [A-Za-z0-9_]+ in 0 3 6|sleep 3' "$slp"; then
        ok "$fam sleep.sh has hardened sleep_wifi_restore (retry + wifi.useroff guard)"
    else
        fail "$fam sleep.sh missing hardened sleep_wifi_restore (0/3/6s retry or wifi.useroff guard)"
    fi

    slm="$REPO_DIR/host/$fam/boot/lib/slim.sh"
    if grep -q '^aot_fetch_pkg()' "$slm"; then
        ok "$fam slim.sh contains aot_fetch_pkg()"
    else
        fail "$fam slim.sh missing aot_fetch_pkg()"
    fi

    stf="$REPO_DIR/host/$fam/boot/lib/settings.sh"
    if grep -q "grep -v '\^KFB_ANIM_MODE=' \"\$SYS/settings.app\"" "$stf"; then
        ok "$fam settings.sh clears stale KFB_ANIM_MODE from settings.app on KFB_ANIM_MODE=0"
    else
        fail "$fam settings.sh missing settings.app KFB_ANIM_MODE=0 cleanup"
    fi
done

# slim.sh byte-identical across pw6/k49/legacy
if cmp -s "$REPO_DIR/host/pw6/boot/lib/slim.sh" "$REPO_DIR/host/k49/boot/lib/slim.sh" \
    && cmp -s "$REPO_DIR/host/pw6/boot/lib/slim.sh" "$REPO_DIR/host/legacy/boot/lib/slim.sh"; then
    ok "slim.sh is byte-identical across pw6, k49, legacy"
else
    fail "slim.sh drifted between pw6, k49, and legacy"
fi

# epd.c dark-mode swipe bypass + ANIM 0 state clearing
EPDC="$REPO_DIR/display/epd.c"
if grep -q 'if (g_invert || g_dark_frame) return 0;' "$EPDC" \
    && grep -q 'if (anim_mode == 0) { anim_next = 0; once_dir = -1; }' "$EPDC"; then
    ok "display/epd.c has dark-mode MTK swipe bypass and ANIM 0 state clearing"
else
    fail "display/epd.c missing dark-mode swipe bypass or ANIM 0 state clearing"
fi

# legacy oa2/ko3 KFB_HZ=30
for m in oa2 ko3; do
    mf="$REPO_DIR/host/legacy/models/$m.conf"
    if grep -q '^KFB_HZ=30' "$mf"; then
        ok "legacy models/$m.conf sets KFB_HZ=30"
    else
        fail "legacy models/$m.conf missing KFB_HZ=30"
    fi
done

# 2026-12-08 #824/#78: the bridge's picture quality pass re-drew WeRead covers / avatars / IME keys with GL16 FULL (flashing)
for f in pw6 k49 legacy; do
    if grep -q -- '--qpass ${KFB_QPASS:-0}' "$REPO_DIR/host/$f/boot/lib/container.sh" && grep -q '^    KFB_QPASS=0$' "$REPO_DIR/host/$f/boot/lib/settings.sh" \
       && grep -q 'epd_send QPASS ${KFB_QPASS:-0}' "$REPO_DIR/host/$f/boot/lib/settings.sh"; then
        ok "$f: picture quality pass off by default"
    else
        fail "$f: bridge picture quality pass may flash covers again"
    fi
done

# legacy kmod: the offline package's own sets come before OTA boot/kmod (keeps the kmod.id gate for working devices)
if grep -q 'for kr in \$VD/kmod \$VD/boot/kmod; do' "$REPO_DIR/host/legacy/boot/lib/kmod.sh" \
   && ! grep -q 'for kr in \$VD/boot/kmod \$VD/kmod' "$REPO_DIR/host/legacy/boot/lib/kmod.sh"; then
    ok "legacy kmod_dir prefers \$VD/kmod sets over OTA boot/kmod"
else
    fail "legacy kmod_dir must look in \$VD/kmod before \$VD/boot/kmod"
fi

# 4. Unified Manager + KUAL Extension + Standby-Power Hardening
echo "--- 4. Manager, KUAL & Standby-Power Invariants ---"
MGR="$REPO_DIR/host/manager/veradroid-manager.sh"
KBIN="$REPO_DIR/host/manager/kual/veradroid-manager/bin/veradroid-manager.sh"
KMENU="$REPO_DIR/host/manager/kual/veradroid-manager/menu.json"
KXML="$REPO_DIR/host/manager/kual/veradroid-manager/config.xml"

if [ -f "$MGR" ] && [ -f "$KBIN" ] && sh -n "$MGR" && sh -n "$KBIN" \
    && grep -q 'https://veradroid\.wenjin\.jp/api/diag/upload' "$MGR" \
    && ! grep -q '/api/diagnostics' "$MGR"; then
    ok "manager + KUAL wrapper pass sh -n and use /api/diag/upload"
else
    fail "manager or KUAL wrapper failed sh -n or diag endpoint check"
fi

if [ -f "$KMENU" ] && python3 -c 'import json,sys; json.load(open(sys.argv[1]))' "$KMENU" 2>/dev/null; then
    ok "KUAL menu.json is valid JSON"
else
    fail "KUAL menu.json missing or invalid JSON"
fi

if [ -f "$KXML" ] && python3 -c 'import xml.etree.ElementTree as ET,sys; ET.parse(sys.argv[1])' "$KXML" 2>/dev/null; then
    ok "KUAL config.xml is valid XML"
else
    fail "KUAL config.xml missing or invalid XML"
fi

for fam in pw6 k49 legacy; do
    slp="$REPO_DIR/host/$fam/boot/lib/sleep.sh"
    eng="$REPO_DIR/host/$fam/boot/lib/energy.sh"
    wdg="$REPO_DIR/host/$fam/boot/lib/watchdog.sh"
    if grep -q 'sleep_poll_saver' "$slp" && grep -q 'sleep 5' "$slp" \
        && grep -q 'vd_timeout 5 lipc-get-prop com\.lab126\.powerd battLevel' "$eng" \
        && grep -q 'vd_timeout 5 lipc-get-prop com\.lab126\.powerd isCharging' "$eng" \
        && grep -q 'powerd_test -s' "$wdg"; then
        ok "$fam standby-power hardening + powerd_test -s diag present"
    else
        fail "$fam missing standby-power hardening (sleep_poll_saver backoff, vd_timeout bat, or powerd_test -s)"
    fi
done

# 2026-12-07 P0: wifid handed back to Kindle at start (#72), SAVER_EXIT_H ignored in direct-boot mode (#74)
for fam in pw6 k49 legacy; do
    if grep -q '^wifi_wifid_heal()' "$REPO_DIR/host/$fam/boot/lib/common.sh" && grep -q 'wifi_stale_heal' "$REPO_DIR/host/$fam/boot/veradroid.sh" && sed -n '/^wifi_stale_heal()/,/^}/p' "$REPO_DIR/host/$fam/boot/lib/common.sh" | grep -q 'wifi_wifid_heal' \
        && grep -q 'ignored in direct-boot mode' "$REPO_DIR/host/$fam/boot/lib/sleep.sh"; then
        ok "$fam wifid heal + direct-boot saver-exit guard present"
    else
        fail "$fam missing wifid heal or direct-boot SAVER_EXIT_H guard"
    fi
done

# 2026-12-07 audit batch
for fam in pw6 k49 legacy; do
    if { [ "$fam" = legacy ] || ! grep -v '^[[:space:]]*#' "$REPO_DIR/host/$fam/boot/lib/common.sh" | grep -q 'barrier=0'; } && grep -qF 'vd_diag_anon_id "$id"' "$REPO_DIR/host/$fam/boot/lib/cmd.sh" \
        && grep -q 'SLEEP_STUCK_WAKE_N' "$REPO_DIR/host/$fam/boot/lib/sleep.sh"; then
        ok "$fam audit batch invariants (barrier, anon diag id, stuck wake)"
    else
        fail "$fam audit batch invariant regressed"
    fi
done
if grep -qF 'boot/uninstall.sh" /tmp/vd-uninstall' "$REPO_DIR/host/manager/veradroid-manager.sh" && grep -q '^mini_purge()' "$REPO_DIR/host/manager/veradroid-manager.sh"; then
    ok "manager uninstall keeps books and never purges a running Mini"
else
    fail "manager uninstall/clean-mini regressed to raw rm -rf"
fi

# 2026-12-08: no compile while system_server is younger than COMPILE_SS_SETTLE_S (watchdog loop on soft restart, pw5-5192)
for fam in k49 pw6 legacy; do
    if grep -q '^compile_ss_settling()' "$REPO_DIR/host/$fam/boot/lib/compile.sh" && grep -q 'if compile_ss_settling; then' "$REPO_DIR/host/$fam/boot/lib/compile.sh"; then
        ok "$fam compile waits for a freshly started system_server"
    else
        fail "$fam compile may hold installd while system_server is still booting"
    fi
done

echo "=== Summary: PASS=$PASS FAIL=$FAIL ==="
[ "$FAIL" -eq 0 ]
