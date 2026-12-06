#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Install the trusted offline launcher, verifier library, and independently obtained
# release public key into /var/local/veradroid (0755 root:root, files 0644 root:root).
# Run as root over a trusted admin channel (SSH/serial); never import keys from documents/.
set -eu

if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
    echo "Usage: sh $0 RELEASE_PUBLIC_KEY [TARGET_DIR]" >&2
    exit 2
fi

pub=$1
dest=${2:-/var/local/veradroid}
root=$(cd "$(dirname "$0")/../.." && pwd)
off=$root/cloud/static/VeraDroid-Offline.sh
lib=$root/cloud/static/offline-release.sh

[ -f "$pub" ] && [ ! -L "$pub" ] || { echo "Invalid public key file: $pub" >&2; exit 1; }
[ -f "$off" ] && [ ! -L "$off" ] || { echo "Missing $off" >&2; exit 1; }
[ -f "$lib" ] && [ ! -L "$lib" ] || { echo "Missing $lib" >&2; exit 1; }
command -v openssl >/dev/null 2>&1 || { echo "openssl is required on the host" >&2; exit 1; }
openssl pkey -pubin -in "$pub" -noout >/dev/null 2>&1 ||
    openssl rsa -pubin -in "$pub" -noout >/dev/null 2>&1 ||
    { echo "Not a valid PEM public key: $pub" >&2; exit 1; }
sh -n "$off" && sh -n "$lib" || { echo "Script syntax check failed" >&2; exit 1; }

if [ -L "$dest" ] || { [ -e "$dest" ] && [ ! -d "$dest" ]; }; then
    echo "Refused unsafe target directory: $dest" >&2
    exit 1
fi
[ -d "$dest" ] || ( umask 022 && mkdir "$dest" )
[ "$(id -u)" -eq 0 ] && chown 0:0 "$dest"
chmod 0755 "$dest"

install_one() {
    src=$1
    name=$2
    tmp="$dest/.$name.tmp.$$"
    rm -f "$tmp"
    cp "$src" "$tmp"
    [ "$(id -u)" -eq 0 ] && chown 0:0 "$tmp"
    chmod 0644 "$tmp"
    mv -f "$tmp" "$dest/$name"
}

install_one "$off" "VeraDroid-Offline.sh"
install_one "$lib" "offline-release.sh"
install_one "$pub" "release.pem"
echo "Installed trusted offline verifier to $dest"
