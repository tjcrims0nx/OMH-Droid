#!/usr/bin/env bash
# Install the same pinned F-Droid fixture used by tests/termux-installed/run.sh.
# Keep its version, artifact digest and signer pin in sync; do not call that
# legacy wrapper here because it would rebuild and reinstall both APKs.
set -euo pipefail
: "${ANDROID_HOME:?Android SDK required}" "${RUNNER_TEMP:?temporary runner directory required}"
serial="$(adb get-serialno)"
[[ "$serial" =~ ^emulator-[0-9]+$ ]] && [[ "$(adb -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] || { echo "Refusing non-emulator/multiple-device target"; exit 1; }
ADB=(adb -s "$serial")
if "${ADB[@]}" shell pm list packages com.termux | tr -d '\r' | grep -qx 'package:com.termux'; then
  echo 'Expected a fresh emulator without Termux; refusing to modify a pre-existing installation.'; exit 1
fi
bt="$ANDROID_HOME/build-tools/35.0.0"
work="$(mktemp -d "$RUNNER_TEMP/omh-termux-fixture-XXXXXX")"
evidence="$1"
mkdir -p "$evidence"
file="$work/com.termux_1002.apk"
# Official F-Droid origin only; no redirect/mirror fallback and no insecure TLS.
curl --fail --show-error --silent --proto '=https' --max-time 180 --retry 1 \
    https://f-droid.org/repo/com.termux_1002.apk -o "$file"
printf '%s  %s\n' 'e6265a57eb5ca363808488e3b01955958bed93bc0c8a0d281849b363b11027ec' "$file" | sha256sum -c -
"$bt/apksigner" verify --verbose --print-certs "$file" > "$evidence/apk-signature.txt"
grep -Eq '^Verified using v2 scheme .*: true$' "$evidence/apk-signature.txt"
grep -Eq '^Verified using v3 scheme .*: true$' "$evidence/apk-signature.txt"
[[ "$(grep -cE '^Signer #[0-9]+ certificate SHA-256 digest:' "$evidence/apk-signature.txt")" == 1 ]]
grep -qx 'Signer #1 certificate SHA-256 digest: 228fb2cfe90831c1499ec3ccaf61e96e8e1ce70766b9474672ce427334d41c42' "$evidence/apk-signature.txt"
"$bt/aapt" dump badging "$file" > "$work/badging"
grep -Eq "^package: name='com.termux' versionCode='1002' versionName='0.118.3'" "$work/badging"
"${ADB[@]}" install "$file"
