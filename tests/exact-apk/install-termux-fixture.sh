#!/usr/bin/env bash
# Install the same pinned F-Droid fixture used by tests/termux-installed/run.sh.
# Keep its version, artifact digest and signer pin in sync; do not call that
# legacy wrapper here because it would rebuild and reinstall both APKs.
set -euo pipefail
: "${ANDROID_HOME:?Android SDK required}" "${RUNNER_TEMP:?temporary runner directory required}"
bt="$ANDROID_HOME/build-tools/35.0.0"
work="$(mktemp -d "$RUNNER_TEMP/omh-termux-fixture-XXXXXX")"
trap 'rm -rf -- "$work"' EXIT

download_fixture() {
  # Official F-Droid origin only; no redirect/mirror fallback and no insecure TLS.
  # Bound both attempts together; a healthy but slow transfer may complete.
  timeout --kill-after=5s 600s curl --fail --show-error --silent --proto '=https' \
      --connect-timeout 20 --max-time 420 --speed-limit 32768 --speed-time 45 \
      --retry 1 --retry-max-time 600 \
      https://f-droid.org/repo/com.termux_1002.apk -o "$1"
}

verify_fixture() {
  local file="$1" signature="$2"
  printf '%s  %s\n' 'e6265a57eb5ca363808488e3b01955958bed93bc0c8a0d281849b363b11027ec' "$file" | sha256sum -c -
  "$bt/apksigner" verify --verbose --print-certs "$file" > "$signature"
  grep -Eq '^Verified using v2 scheme .*: true$' "$signature"
  grep -Eq '^Verified using v3 scheme .*: true$' "$signature"
  [[ "$(grep -cE '^Signer #[0-9]+ certificate SHA-256 digest:' "$signature")" == 1 ]]
  grep -qx 'Signer #1 certificate SHA-256 digest: 228fb2cfe90831c1499ec3ccaf61e96e8e1ce70766b9474672ce427334d41c42' "$signature"
  "$bt/aapt" dump badging "$file" > "$work/badging"
  grep -Eq "^package: name='com.termux' versionCode='1002' versionName='0.118.3'" "$work/badging"
}

if [[ "${1:-}" == --prefetch ]]; then
  [[ "$#" == 2 && ! -e "$2" && ! -L "$2" ]]
  file="$work/com.termux_1002.apk"
  download_fixture "$file"
  verify_fixture "$file" "$work/apk-signature.txt"
  # Only complete, pinned bytes become available to the emulator step.
  mv -- "$file" "$2"
  exit 0
fi

[[ "$#" == 1 || "$#" == 2 ]]
serial="$(adb get-serialno)"
[[ "$serial" =~ ^emulator-[0-9]+$ ]] && [[ "$(adb -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] || { echo "Refusing non-emulator/multiple-device target"; exit 1; }
ADB=(adb -s "$serial")
if "${ADB[@]}" shell pm list packages com.termux | tr -d '\r' | grep -qx 'package:com.termux'; then
  echo 'Expected a fresh emulator without Termux; refusing to modify a pre-existing installation.'; exit 1
fi
evidence="$1"
mkdir -p "$evidence"
if [[ "$#" == 2 ]]; then
  file="$2"
  [[ -f "$file" && ! -L "$file" ]]
else
  # Preserve older exact-proof callers which do not prefetch.
  file="$work/com.termux_1002.apk"
  download_fixture "$file"
fi
# Reverify at install, even if a preceding runner step verified the file.
verify_fixture "$file" "$evidence/apk-signature.txt"
"${ADB[@]}" install "$file"
