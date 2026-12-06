#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
set -eu
[ "$#" -eq 3 ] || { echo "Usage: sh $0 RELEASE_PRIVATE_KEY veradroid-FAMILY-VERSION.tar.gz bootstrap.sh" >&2; exit 2; }
key=$1; bundle=$2; bootstrap=$3
name=${bundle##*/}
case "$name" in
    veradroid-pw6-*.tar.gz) family=pw6 ;;
    veradroid-k49-*.tar.gz) family=k49 ;;
    veradroid-legacy-*.tar.gz) family=legacy ;;
    *) echo "Invalid release bundle name: $name" >&2; exit 2 ;;
esac
version=${name#veradroid-$family-}; version=${version%.tar.gz}
printf '%s\n' "$version" | LC_ALL=C grep -Eq '^[0-9]+(\.[0-9]+)*$' ||
    { echo "Invalid release version: $version" >&2; exit 2; }
. "$(dirname "$0")/../../cloud/static/offline-release.sh"
bundle_sha=$(vdo_sha256 "$bundle")
bootstrap_sha=$(vdo_sha256 "$bootstrap")
bundle_bytes=$(wc -c < "$bundle" | tr -d ' ')
bootstrap_bytes=$(wc -c < "$bootstrap" | tr -d ' ')
if [ "$bundle_bytes" -le 0 ] || [ "$bundle_bytes" -gt 2147483646 ] ||
    [ "$bootstrap_bytes" -le 0 ] || [ "$bootstrap_bytes" -gt 1048576 ]; then
    echo "Release bundle or bootstrap size is outside the supported range" >&2
    exit 1
fi
stage=$(umask 077 && mktemp -d "${TMPDIR:-/tmp}/vd-sign.XXXXXX")
trap 'rm -f "$stage/manifest"; rm -f "$stage/signature"; rmdir "$stage"' EXIT
printf '%s\n' veradroid-offline-v2 "family=$family" "version=$version" \
    "bundle_sha256=$bundle_sha" "bootstrap_sha256=$bootstrap_sha" \
    "bundle_bytes=$bundle_bytes" "bootstrap_bytes=$bootstrap_bytes" > "$stage/manifest"
openssl dgst -sha256 -sign "$key" -out "$stage/signature" "$stage/manifest"
mv "$stage/manifest" "$bundle.release"
mv "$stage/signature" "$bundle.release.sig"
