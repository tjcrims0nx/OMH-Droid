#!/usr/bin/env bash
# Same-run proof. Only the explicit JSON reports are allowed to leave this runner.
set -Eeuo pipefail
umask 077
: "${ANDROID_HOME:?}" "${RUNNER_TEMP:?}" "${GITHUB_SHA:?}"
bt="$ANDROID_HOME/build-tools/35.0.0"
root="$RUNNER_TEMP/omh-side-by-side-ci"
BASE_SHA=ef21868aca92429c4e7e7ddf9e58704cd56f3702b9d7f8155feb0a0531e9f5ef
BASE_CERT=293c6762154257d384f12ff5cdc37337a52803a9297da8805b84dc7ac2754679
TERMUX_SHA=e6265a57eb5ca363808488e3b01955958bed93bc0c8a0d281849b363b11027ec
TERMUX_CERT=228fb2cfe90831c1499ec3ccaf61e96e8e1ce70766b9474672ce427334d41c42
apk_sha() { sha256sum -- "$1" | cut -d ' ' -f1; }
apk_signer() {
  local report cert
  report="$("$bt/apksigner" verify --verbose --print-certs "$1")"
  grep -Eq '^Verified using v[23] scheme .*: true$' <<<"$report"
  cert="$(sed -nE 's/^Signer #[0-9]+ certificate SHA-256 digest: ([a-f0-9]{64})$/\1/p' <<<"$report")"
  [[ "$cert" =~ ^[a-f0-9]{64}$ ]]
  printf '%s\n' "$cert"
}

prepare() (
  mkdir -m 700 -- "$root"
  curl --proto '=https' --proto-redir '=https' -fsSL --retry 3 --max-time 90 \
    https://github.com/tjcrims0nx/OMH-Droid/releases/download/v0.1.0-alpha.1/OMH-Droid-v0.1.0-alpha.1.apk \
    -o "$root/PublicAlpha.apk"
  [[ "$(apk_sha "$root/PublicAlpha.apk")" == "$BASE_SHA" ]]
  [[ "$(apk_signer "$root/PublicAlpha.apk")" == "$BASE_CERT" ]]

  gradle --no-daemon -PomhSideBySidePreview=true -PomhSideBySidePreviewInstrumentation=true \
    -PomhInstalledTermux=true :app:assemblePreview :app:lintPreview :app:assemblePreviewAndroidTest

  local raw raw_instrument keydir cert
  raw=app/build/outputs/apk/preview/app-preview-unsigned.apk
  [[ -s "$raw" ]]
  local -a tests=()
  mapfile -t tests < <(find app/build/outputs/apk/androidTest/preview -maxdepth 1 -type f -name '*.apk')
  [[ "${#tests[@]}" == 1 && -s "${tests[0]}" ]]
  raw_instrument="${tests[0]}"
  keydir="$(mktemp -d "$RUNNER_TEMP/omh-preview-ci-key.XXXXXX")"
  # Delete only this disposable identity and private alignment scratch even if signing fails.
  trap 'rm -f -- "$keydir/fixture.p12" "$keydir/preview-aligned.apk" "$keydir/test-aligned.apk"; rmdir -- "$keydir"' EXIT
  OMH_CI_PREVIEW_PASS="$(openssl rand -hex 32)"
  export OMH_CI_PREVIEW_PASS
  keytool -genkeypair -noprompt -alias omh-preview-ci -keyalg RSA -keysize 3072 -validity 5 \
    -dname 'CN=OMH disposable emulator preview' -storetype PKCS12 -keystore "$keydir/fixture.p12" \
    -storepass:env OMH_CI_PREVIEW_PASS -keypass:env OMH_CI_PREVIEW_PASS >/dev/null 2>&1
  "$bt/zipalign" -P 16 -f 4 "$raw" "$keydir/preview-aligned.apk"
  "$bt/zipalign" -P 16 -f 4 "$raw_instrument" "$keydir/test-aligned.apk"
  "$bt/apksigner" sign --ks "$keydir/fixture.p12" --ks-key-alias omh-preview-ci \
    --ks-pass env:OMH_CI_PREVIEW_PASS --key-pass env:OMH_CI_PREVIEW_PASS --v4-signing-enabled false \
    --out "$root/Preview.apk" "$keydir/preview-aligned.apk"
  "$bt/apksigner" sign --ks "$keydir/fixture.p12" --ks-key-alias omh-preview-ci \
    --ks-pass env:OMH_CI_PREVIEW_PASS --key-pass env:OMH_CI_PREVIEW_PASS --v4-signing-enabled false \
    --out "$root/PreviewTest.apk" "$keydir/test-aligned.apk"
  unset OMH_CI_PREVIEW_PASS

  cert="$(apk_signer "$root/Preview.apk")"
  [[ "$cert" != "$BASE_CERT" && "$(apk_signer "$root/PreviewTest.apk")" == "$cert" ]]
  "$bt/aapt" dump xmltree "$root/PreviewTest.apk" AndroidManifest.xml > "$root/test-manifest.txt"
  grep -Eq 'android:targetPackage.*="com\.openmind\.harness\.preview"' "$root/test-manifest.txt"
  grep -Eq 'package.*="com\.openmind\.harness\.preview\.test"' "$root/test-manifest.txt"

  printf '%s\n' "$cert" > "$root/preview-cert.sha256"
  (cd "$root" && sha256sum PublicAlpha.apk Preview.apk PreviewTest.apk > inputs.SHA256SUMS)
  printf '%s\n' "$GITHUB_SHA" > "$root/git-head.txt"
  python3 -B tests/side-by-side/verify.py --check-apks-only --profile phone \
    --stable "$root/PublicAlpha.apk" --preview "$root/Preview.apk" \
    --stable-sha256 "$BASE_SHA" --preview-sha256 "$(apk_sha "$root/Preview.apk")" \
    --stable-cert-sha256 "$BASE_CERT" --preview-cert-sha256 "$cert" >/dev/null
)

installed_sha() {
  local pkg="$1" receipt="$2" path
  path="$("${ADB[@]}" shell pm path --user 0 "$pkg" | tr -d '\r')"
  [[ "$path" =~ ^package:/data/app/[[:alnum:]_./~+=-]+/base\.apk$ && "$path" != *'/../'* ]]
  "${ADB[@]}" pull "${path#package:}" "$receipt" >&2
  apk_sha "$receipt"
}

exercise() {
  local profile="$1" serial p_sha test_sha actual_sha cert post dir
  [[ "$profile" == phone || "$profile" == tablet ]]
  (cd "$root" && sha256sum --strict -c inputs.SHA256SUMS)
  [[ "$(cat "$root/git-head.txt")" == "$GITHUB_SHA" ]]
  p_sha="$(apk_sha "$root/Preview.apk")"
  test_sha="$(apk_sha "$root/PreviewTest.apk")"
  cert="$(cat "$root/preview-cert.sha256")"
  serial="$(adb get-serialno)"
  [[ "$serial" =~ ^emulator-[0-9]+$ ]]
  local -a ADB=(adb -s "$serial")
  [[ "$("${ADB[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
  dir="$(mktemp -d "$root/$profile-local.XXXXXX")"
  python3 -B tests/side-by-side/verify.py --profile "$profile" \
    --stable "$root/PublicAlpha.apk" --preview "$root/Preview.apk" \
    --stable-sha256 "$BASE_SHA" --preview-sha256 "$p_sha" --stable-cert-sha256 "$BASE_CERT" \
    --preview-cert-sha256 "$cert" > "$dir/coexistence.json"
  bash tests/exact-apk/install-termux-fixture.sh "$dir/termux"
  grep -qx "Signer #1 certificate SHA-256 digest: $TERMUX_CERT" "$dir/termux/apk-signature.txt"

  "${ADB[@]}" install --no-streaming -t "$root/PreviewTest.apk"
  "${ADB[@]}" shell pm list instrumentation | tr -d '\r' | grep -Fx \
    'instrumentation:com.openmind.harness.preview.test/androidx.test.runner.AndroidJUnitRunner (target=com.openmind.harness.preview)'
  [[ "$(installed_sha com.termux "$dir/termux-before.apk")" == "$TERMUX_SHA" ]]
  [[ "$(installed_sha com.openmind.harness.preview.test "$dir/test-before.apk")" == "$test_sha" ]]
  timeout --kill-after=10s 6m "${ADB[@]}" shell am instrument -w -r \
    -e class com.openmind.harness.InstalledTermuxTest \
    com.openmind.harness.preview.test/androidx.test.runner.AndroidJUnitRunner \
    | tr -d '\r' > "$dir/termux-instrumentation.txt"
  python3 -B tests/exact-apk/verify-instrumentation.py termux "$dir/termux-instrumentation.txt" "$dir/termux.xml"
  [[ "$(installed_sha com.openmind.harness "$dir/stable-after.apk")" == "$BASE_SHA" ]]
  [[ "$(installed_sha com.openmind.harness.preview "$dir/preview-after.apk")" == "$p_sha" ]]
  [[ "$(installed_sha com.openmind.harness.preview.test "$dir/test-after.apk")" == "$test_sha" ]]
  [[ "$(installed_sha com.termux "$dir/termux-after.apk")" == "$TERMUX_SHA" ]]

  # Never upload raw output, APKs, instrumentation dumps, or key material.
  python3 -B - "$dir/coexistence.json" "$root/report-$profile.json" "$GITHUB_SHA" "$test_sha" "$cert" "$TERMUX_SHA" "$TERMUX_CERT" <<'PY'
import json,sys
from pathlib import Path
source,out,head,test_sha,preview_cert,termux_sha,termux_cert=sys.argv[1:]
p=json.loads(Path(source).read_text())
assert p["result"]=="pass" and p["network_provider_calls"]==0
p["git_sha"]=head
p["preview_cert_sha256"]=preview_cert
p["preview_instrumentation_sha256"]=test_sha
p["termux"]={"tests":1,"failures":0,"skipped":0,"apk_sha256":termux_sha,
             "certificate_sha256":termux_cert,"arithmetic_and_return":True}
p["all_installed_bytes_verified_after_termux"]=True
Path(out).write_text(json.dumps(p,indent=2)+"\n")
PY
}

verify() {
  (cd "$root" && sha256sum --strict -c inputs.SHA256SUMS)
  python3 -B - "$root" "$GITHUB_SHA" "$BASE_SHA" "$(apk_sha "$root/Preview.apk")" \
             "$(apk_sha "$root/PreviewTest.apk")" "$(cat "$root/preview-cert.sha256")" <<'PY'
import json,sys
from pathlib import Path
root,head,stable,preview,test,cert=sys.argv[1:]
for profile in ("phone","tablet"):
    report=json.loads((Path(root)/f"report-{profile}.json").read_text())
    assert report["result"]=="pass" and report["profile"]==profile and report["git_sha"]==head
    assert report["stable"]["sha256"]==stable and report["preview"]["sha256"]==preview
    assert report["stable"]["uid"]!=report["preview"]["uid"]
    assert report["stable"]["dataDir"]!=report["preview"]["dataDir"]
    assert report["preview_instrumentation_sha256"]==test and report["preview_cert_sha256"]==cert
    assert report["termux"]["tests"]==1 and report["termux"]["failures"]==0 and report["termux"]["skipped"]==0
    assert report["termux"]["arithmetic_and_return"] is True
    assert report["all_installed_bytes_verified_after_termux"] is True and report["network_provider_calls"]==0
print("Phone and tablet: same exact APKs, separate app data, and genuine Termux handoff passed.")
PY
}

case "${1:-}" in
  prepare) [[ "$#" == 1 ]]; prepare ;;
  exercise) [[ "$#" == 2 ]]; exercise "$2" ;;
  verify) [[ "$#" == 1 ]]; verify ;;
  cleanup)
    [[ "$#" == 1 ]]
    # Uploaded path is two receipts only; delete our private runner-local workspace.
    if [[ -d "$root" ]]; then
      find "$root" -xdev -type f ! -name 'report-phone.json' ! -name 'report-tablet.json' -delete
      find "$root" -mindepth 1 -xdev -depth -type d -empty -delete
    fi
    ;;
  *) exit 2 ;;
esac
