#!/usr/bin/env bash
# Accept only the build job's two APKs and their actual matching CI debug signing identity.
set -euo pipefail
: "${ANDROID_HOME:?Use Android SDK Build Tools 35.0.0}"
bt="$ANDROID_HOME/build-tools/35.0.0"
mode="$1"
bundle="$2"
expected_head="$3"
[[ "$expected_head" =~ ^[a-f0-9]{40}$ ]]
app_id=com.openmind.harness
case "$mode" in
  create)
    mkdir -p "$bundle"
    cp app/build/outputs/apk/debug/app-debug.apk "$bundle/Harness.apk"
    cp app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk "$bundle/HarnessTest.apk"
    printf '%s\n' "$expected_head" > "$bundle/git-head.txt"
    ;;
  check) ;;
  *) exit 2 ;;
esac
cd "$bundle"
[[ "$(cat git-head.txt)" == "$expected_head" ]]
signer() {
  local out
  out="$("$bt/apksigner" verify --print-certs "$1")"
  [[ "$(grep -c 'certificate SHA-256 digest:' <<<"$out")" == 1 ]]
  sed -nE 's/^Signer #1 certificate SHA-256 digest: ([a-f0-9]{64})$/\1/p' <<<"$out"
}
app_cert="$(signer Harness.apk)"
test_cert="$(signer HarnessTest.apk)"
[[ "$app_cert" =~ ^[a-f0-9]{64}$ && "$app_cert" == "$test_cert" ]]
app_badging="$("$bt/aapt" dump badging Harness.apk)"
test_badging="$("$bt/aapt" dump badging HarnessTest.apk)"
grep -Fq "package: name='$app_id' " <<<"$app_badging"
grep -qx "application-debuggable" <<<"$app_badging"
grep -Fq "package: name='$app_id.test' " <<<"$test_badging"
test_manifest="$("$bt/aapt" dump xmltree HarnessTest.apk AndroidManifest.xml)"
[[ "$(grep -cE '^ +E: instrumentation ' <<<"$test_manifest")" == 1 ]]
instrumentation="$(awk '/^ +E: instrumentation / { found=1; next } found && /^ +E: / { exit } found' <<<"$test_manifest")"
grep -Fq 'android:name(0x01010003)="androidx.test.runner.AndroidJUnitRunner"' <<<"$instrumentation"
printf -v target_attribute 'android:targetPackage(0x01010021)="%s"' "$app_id"
grep -Fq "$target_attribute" <<<"$instrumentation"
if [[ "$mode" == create ]]; then
  printf '%s\n' "$app_cert" > signer-sha256.txt
  sha256sum Harness.apk HarnessTest.apk > SHA256SUMS
else
  [[ "$(cat signer-sha256.txt)" == "$app_cert" ]]
  cmp -s SHA256SUMS <(sha256sum Harness.apk HarnessTest.apk)
fi
cat SHA256SUMS
