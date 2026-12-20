#!/usr/bin/env bash
# Second pass AFTER the normal clean lane. Disposable single attached emulator only.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_HOME:?Android SDK required}" "${RUNNER_TEMP:?temporary runner directory required}"
serial="$(adb get-serialno)"
[[ "$serial" =~ ^emulator-[0-9]+$ ]] && [[ "$(adb -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] || { echo "Refusing non-emulator/multiple-device target"; exit 1; }
ADB=(adb -s "$serial")
if "${ADB[@]}" shell pm list packages com.termux | tr -d '\r' | grep -qx 'package:com.termux'; then
  echo 'Expected a fresh emulator without Termux; refusing to modify a pre-existing installation.'; exit 1
fi
bt="$ANDROID_HOME/build-tools/35.0.0"
work="$(mktemp -d "$RUNNER_TEMP/omh-termux-fixture-XXXXXX")"
evidence="$PWD/tests/termux-installed/evidence"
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
# Assemble the additional test class after baseline connected tests finish.
# Direct instrumentation leaves the baseline Gradle XML report untouched.
gradle :app:assembleDebug :app:assembleDebugAndroidTest -PomhInstalledTermux=true
"${ADB[@]}" install -r -t app/build/outputs/apk/debug/app-debug.apk
"${ADB[@]}" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
timeout --kill-after=10s 5m "${ADB[@]}" shell am instrument -w -r -e class \
    com.openmind.harness.InstalledTermuxTest \
    com.openmind.harness.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$evidence/instrumentation.txt"
log="$evidence/instrumentation.txt"
grep -qx 'INSTRUMENTATION_STATUS: test=userOpensSignedTermuxAndUsesInteractiveShell' "$log"
grep -qx 'INSTRUMENTATION_CODE: -1' "$log"
[[ "$(grep -cx 'INSTRUMENTATION_STATUS_CODE: 0' "$log")" == 1 ]]
grep -qx 'OK (1 test)' "$log"
if grep -Eq '^INSTRUMENTATION_(FAILED|ABORTED)|^INSTRUMENTATION_STATUS_CODE: -[0-9]+|FAILURES!!!' "$log"; then
  echo 'Real Termux acceptance failed or skipped'; exit 1
fi
echo '1/1 signed Termux foreground, actual operator keyboard calculation and return to Harness.'
