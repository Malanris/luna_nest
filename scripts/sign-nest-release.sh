#!/usr/bin/env bash
# Sign two unsigned, same-version APKs, then stage a single verified checksum list.
set -euo pipefail
umask 077
cd -- "$(dirname -- "$0")/.."
: "${ANDROID_HOME:?set ANDROID_HOME}"
: "${NEST_KEYSTORE:?set the absolute path to the dedicated private keystore}"
: "${NEST_PASSFILE:?set the absolute path to the private password file}"
: "${NEST_CERT_SHA256:?set the expected public certificate SHA-256 digest}"
: "${1:?provide a fresh output directory, outside the build directories}"
tools="${ANDROID_HOME}/build-tools/37.0.0"
expected="${NEST_CERT_SHA256,,}"
[[ "$expected" =~ ^[0-9a-f]{64}$ ]]
phone=app/build/outputs/apk/foss/release/app-foss-release-unsigned.apk
wear=wear/build/outputs/apk/release/wear-release-unsigned.apk
kinds=(Phone)
if [[ "${NEST_INCLUDE_WEAR:-0}" == 1 ]]; then kinds+=(Wear); fi
[[ -s "$phone" ]]
out="$(realpath -m -- "$1")"
mkdir -- "$out"
tmp="$(mktemp -d)"
trap 'rm -f -- "$tmp/aligned.apk"; rmdir -- "$tmp"' EXIT
for kind in "${kinds[@]}"; do
    src="$phone"; suffix=""; ver=0.2.0-e1; code=13
    if [[ "$kind" == Wear ]]; then src="$wear"; suffix="-Wear"; ver=0.1.1; code=2; fi
    [[ -s "$src" ]]
    dst="$out/Luna-Nest-${ver}${suffix}.apk"
    "$tools/zipalign" -P 16 -f 4 "$src" "$tmp/aligned.apk"
    "$tools/apksigner" sign --ks "$NEST_KEYSTORE" --ks-type PKCS12 \
        --ks-key-alias luna-nest-release --ks-pass "file:$NEST_PASSFILE" \
        --v4-signing-enabled false --out "$dst" "$tmp/aligned.apk"
    signer="$("$tools/apksigner" verify --print-certs "$dst" | sed -nE 's/^.*Signer[^:]*:?[[:space:]]+certificate SHA-256 digest: ([[:xdigit:]]{64})$/\1/p' | sort -u)"
    [[ "$signer" == "$expected" ]]
    "$tools/zipalign" -c -P 16 4 "$dst"
    "$tools/aapt" dump badging "$dst" | grep "^package: name='dev.luna.nest' versionCode='$code' versionName='$ver'" >/dev/null
    permissions="$("$tools/aapt" dump permissions "$dst")"
    if [[ "$kind" == Phone ]]; then
        grep -q 'android.permission.INTERNET' <<< "$permissions"
    elif grep -q 'android.permission.INTERNET' <<< "$permissions"; then
        echo "Unexpected INTERNET permission: $kind" >&2; exit 1
    fi
done
(cd "$out" && sha256sum Luna-Nest-*.apk > SHA256SUMS)
