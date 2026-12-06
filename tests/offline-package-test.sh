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
# Use a disposable signing key to verify the published format and its trust boundary.
if command -v openssl >/dev/null 2>&1; then
    (
        set -e
        umask 077
        stage=$(mktemp -d)
        bundle=$stage/veradroid-pw6-2.0.25.tar.gz
        trap 'rm -f "$stage/private.pem" "$stage/public.pem" "$stage/other.pem" "$stage/other-public.pem"; rm -f "$stage/bootstrap.sh" "$stage/bounded" "$bundle" "$bundle.release" "$bundle.release.sig"; rmdir "$stage"' EXIT
        printf '%s\n' 'fixture content' > "$bundle"
        printf '%s\n' '#!/bin/sh' 'exit 0' > "$stage/bootstrap.sh"
        openssl genrsa -out "$stage/private.pem" 2048 2>/dev/null
        openssl rsa -in "$stage/private.pem" -pubout -out "$stage/public.pem" 2>/dev/null
        openssl genrsa -out "$stage/other.pem" 2048 2>/dev/null
        openssl rsa -in "$stage/other.pem" -pubout -out "$stage/other-public.pem" 2>/dev/null
        sh tools/build/sign-offline-release.sh "$stage/private.pem" "$bundle" "$stage/bootstrap.sh"
        . ./cloud/static/offline-release.sh
        manifest=$(vdo_release "$bundle.release" "$bundle.release.sig" "$stage/public.pem")
        read -r family version bundle_sha bootstrap_sha bundle_bytes bootstrap_bytes <<RELEASE
$manifest
RELEASE
        [ "$family" = pw6 ] && [ "$version" = 2.0.25 ] || exit 1
        vdo_matches "$bundle" "$bundle_sha"
        vdo_matches "$stage/bootstrap.sh" "$bootstrap_sha"
        vdo_read_exact "$bootstrap_bytes" "$stage/bounded" < "$stage/bootstrap.sh"
        cmp -s "$stage/bootstrap.sh" "$stage/bounded"
        vdo_read_exact "$bundle_bytes" "$stage/bounded" < "$bundle"
        cmp -s "$bundle" "$stage/bounded"
        if vdo_read_exact "$((bundle_bytes + 1))" "$stage/bounded" < "$bundle"; then exit 1; fi
        if head -c 8192 /dev/zero | vdo_read_bounded 4096 "$stage/bounded"; then exit 1; fi
        [ "$(wc -c < "$stage/bounded")" -eq 4097 ]
        if vdo_release "$bundle.release" "$bundle.release.sig" "$stage/other-public.pem" >/dev/null; then exit 1; fi
        if vdo_release "$bundle.release" "$stage/missing.sig" "$stage/public.pem" >/dev/null; then exit 1; fi
        printf '%s\n' changed >> "$bundle"
        printf '%s\n' changed >> "$stage/bootstrap.sh"
        printf '%s\n' changed >> "$bundle.release"
        if vdo_read_exact "$bundle_bytes" "$stage/bounded" < "$bundle"; then exit 1; fi
        [ "$(wc -c < "$stage/bounded")" -eq "$((bundle_bytes + 1))" ]
        if vdo_matches "$bundle" "$bundle_sha"; then exit 1; fi
        if vdo_matches "$stage/bootstrap.sh" "$bootstrap_sha"; then exit 1; fi
        if vdo_release "$bundle.release" "$bundle.release.sig" "$stage/public.pem" >/dev/null; then exit 1; fi
    ) || { echo 'FAIL release signature round trip or tamper rejection'; fail=1; }
fi
[ "$fail" = 0 ] && echo 'OFFLINE PACKAGE OK' || echo 'OFFLINE PACKAGE FAILURES'
exit "$fail"
