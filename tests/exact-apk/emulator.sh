#!/usr/bin/env bash
# Stage and test the exact APK bytes produced by the build job; no Gradle or reinstall.
set -euo pipefail
[[ "$#" == 3 || "$#" == 4 ]]
: "${ANDROID_HOME:?}" "${RUNNER_TEMP:?}" "${GITHUB_SHA:?}" "${GITHUB_ACTIONS:?}"
[[ "$GITHUB_ACTIONS" == true ]]
bundle="$(realpath "$1")"
evidence="$(realpath -m "$2")"
mode="$3"
case "$mode" in
  phone) width=540; height=960; density=240 ;;
  tablet) width=1280; height=800; density=160 ;;
  *) exit 2 ;;
esac
mkdir -p "$evidence"/{ordinary,termux,screenshots}
bash tests/exact-apk/package.sh check "$bundle" "$GITHUB_SHA"
cp "$bundle/git-head.txt" "$bundle/SHA256SUMS" "$bundle/signer-sha256.txt" "$evidence/"
transport="$(adb get-serialno)"
[[ "$transport" =~ ^emulator-[0-9]+$ ]]
ADB=(adb -s "$transport")
[[ "$("${ADB[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ "$("${ADB[@]}" shell am get-current-user | tr -d '\r')" == 0 ]]
printf '%s\n' "$mode" > "$evidence/profile.txt"
tmp="$(mktemp -d "$RUNNER_TEMP/omh-exact-install.XXXXXX")"
fixture="$tmp/mcp-fixture"
app_id=com.openmind.harness
runner="$app_id.test/androidx.test.runner.AndroidJUnitRunner"
termux_class="$app_id.InstalledTermuxTest"

cleanup() {
  local result=$?
  if [[ -n "${logcat_pid:-}" ]]; then
    kill "$logcat_pid" 2>/dev/null || true
    sed 's/omh-test-mock-key/[REDACTED]/g' "$tmp/logcat-raw.txt" > "$evidence/logcat.txt"
  fi
  if [[ -f "$fixture/server.pid" ]]; then
    kill "$(cat "$fixture/server.pid")" 2>/dev/null || true
  fi
  if [[ -f "$fixture/server.log" ]]; then
    cp "$fixture/server.log" "$evidence/mcp-server.log"
  fi
  if [[ -n "${provider_pid:-}" ]]; then
    kill "$provider_pid" 2>/dev/null || true
  fi
  timeout 15s "${ADB[@]}" pull "/sdcard/Android/data/$app_id/files/" "$evidence/screenshots/" >/dev/null 2>&1 || true
  if [[ -f dashboard-fixture.log ]]; then
    cp dashboard-fixture.log "$evidence/"
  fi
  if [[ -f "$evidence/logcat.txt" ]] && grep -q 'FATAL EXCEPTION' "$evidence/logcat.txt"; then
    echo 'Android runtime crash in exact candidate verification'
    result=1
  fi
  exit "$result"
}
trap cleanup EXIT

for package in "$app_id" "$app_id.test" com.termux; do
  packages="$("${ADB[@]}" shell pm list packages "$package" | tr -d '\r')"
  if grep -Fxq "package:$package" <<<"$packages"; then
    echo "Expected a clean emulator, refusing to replace existing $package"
    exit 1
  fi
done
"${ADB[@]}" shell wm size "${width}x${height}"
"${ADB[@]}" shell wm density "$density"
"${ADB[@]}" logcat -c
"${ADB[@]}" logcat -v threadtime > "$tmp/logcat-raw.txt" & logcat_pid=$!
"${ADB[@]}" shell input keyevent KEYCODE_WAKEUP
"${ADB[@]}" shell wm dismiss-keyguard
"${ADB[@]}" shell input keyevent 82
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
  "${ADB[@]}" shell settings put global "$scale" 0
done
"${ADB[@]}" install --no-streaming "$bundle/Harness.apk"
"${ADB[@]}" install --no-streaming -t "$bundle/HarnessTest.apk"
instrumentation="$("${ADB[@]}" shell pm list instrumentation | tr -d '\r')"
grep -Fxq "instrumentation:$runner (target=$app_id)" <<<"$instrumentation"

verify_installed() {
  local phase="$1" package name path copy actual
  for name in Harness.apk HarnessTest.apk; do
    package="$app_id"
    if [[ "$name" == HarnessTest.apk ]]; then package="$app_id.test"; fi
    path="$("${ADB[@]}" shell pm path --user 0 "$package" | tr -d '\r')"
    [[ "$path" =~ ^package:/data/app/[[:alnum:]_./~+=-]+/base\.apk$ && "$path" != *'/../'* ]]
    copy="$tmp/$phase-$name"
    "${ADB[@]}" pull "${path#package:}" "$copy" >&2
    actual="$(sha256sum "$copy" | cut -d ' ' -f1)"
    [[ "$actual" =~ ^[a-f0-9]{64}$ ]]
    printf '%s  %s\n' "$actual" "$name"
    rm -- "$copy"
  done > "$evidence/$phase.SHA256SUMS"
  cmp "$bundle/SHA256SUMS" "$evidence/$phase.SHA256SUMS"
  echo "On-device base APKs match the build job ($phase)"
}
verify_installed before-ordinary

python3 tests/mock-provider-server.py > "$evidence/provider-fixture.log" 2>&1 & provider_pid=$!
up=false
for _ in $(seq 1 30); do
  if curl --max-time 2 --fail --silent http://127.0.0.1:18080/v1/models >/dev/null; then up=true; break; fi
  sleep 1
done
[[ "$up" == true ]]
"${ADB[@]}" reverse tcp:18080 tcp:18080
bash tests/start-live-dashboard.sh
mkdir -p tests/mcp-fixture/evidence-bridge/evidence
curl -fsSL --retry 3 https://raw.githubusercontent.com/tjcrims0nx/omh-mcp-bridge/39b0f9a8d9872077524c5c99e5721aba1deff367/evidence/server.mjs -o tests/mcp-fixture/evidence-bridge/evidence/server.mjs
curl -fsSL --retry 3 https://raw.githubusercontent.com/tjcrims0nx/omh-mcp-bridge/39b0f9a8d9872077524c5c99e5721aba1deff367/evidence/query.py -o tests/mcp-fixture/evidence-bridge/evidence/query.py
printf '%s\n' 'ff1c623181f01c11f67aa1316e430a2e69558ddd8a33430967b8eff80ed118df  tests/mcp-fixture/evidence-bridge/evidence/server.mjs' \
  '25888118e19e3acd955aea546fd570bae15a92e9329eb26c4407ab5c5406140c  tests/mcp-fixture/evidence-bridge/evidence/query.py' | sha256sum -c
npm ci --prefix tests/mcp-fixture --ignore-scripts --no-audit --no-fund
bash tests/mcp-fixture/start.sh "$fixture"
"${ADB[@]}" reverse tcp:18443 tcp:18443
ca="$(cat "$fixture/ca.b64")"
[[ "$ca" =~ ^[A-Za-z0-9+/]+=*$ ]]
timeout --kill-after=30s 20m "${ADB[@]}" shell am instrument -w -r \
  -e notClass "$termux_class" -e mcpFixtureRequired true -e mcpFixtureCa "$ca" "$runner" \
  | tr -d '\r' | tee "$evidence/ordinary/instrumentation.txt"
python3 tests/exact-apk/verify-instrumentation.py ordinary "$evidence/ordinary/instrumentation.txt" "$evidence/ordinary/TEST-ordinary.xml"
python3 tests/assert-native-android-results.py "$evidence/ordinary"
sha256sum -c "$fixture/evidence.sha256"
bash tests/mcp-fixture/check-evidence-calls.sh "$fixture/server.log"
verify_installed after-ordinary

if [[ "$#" == 4 ]]; then
  bash tests/exact-apk/install-termux-fixture.sh "$evidence/termux" "$4"
else
  bash tests/exact-apk/install-termux-fixture.sh "$evidence/termux"
fi
timeout --kill-after=10s 5m "${ADB[@]}" shell am instrument -w -r -e class "$termux_class" "$runner" \
  | tr -d '\r' | tee "$evidence/termux/instrumentation.txt"
python3 tests/exact-apk/verify-instrumentation.py termux "$evidence/termux/instrumentation.txt" "$evidence/termux/TEST-termux.xml"
verify_installed after-termux
printf '%s\n' 'exact-apk: 39 ordinary + 1 installed Termux test; same build-job APK bytes' > "$evidence/status.txt"
