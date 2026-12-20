# Retained Android install, not just a clean launch

The baseline is the Android application source for the public alpha, pinned at
`ee44ac3db7c7be991c05bf6e7bff2bb8b3728bfa`. CI **rebuilds** it under a new
disposable identity, signs this run's debug APKs with that same identity, and
tests on fresh API 34 phone and tablet emulators. The app package, private
storage and Keystore are retained by Android. No uninstall, clearing, backup
restore, manual preferences injection or Keystore export. The user-facing
old Settings and chat screens configure a random synthetic bearer/model, send
a real loopback request, then create a conversation. After ordinary
`adb install -r`, the new UI must show that answer. Its next request must use
the old URL, model, same credential, and exact prior conversation. Relaunch
must retain its second answer. Screenshots use only generated test data.
The build job's one candidate is used by both the daily functional suites
and the retained-install jobs. No step uploads a signing key or publishes a beta.

**This test does not prove an upgrade from the published binary.** The actual
published APK has SHA-256
`ef21868aca92429c4e7e7ddf9e58704cd56f3702b9d7f8155feb0a0531e9f5ef`,
versionCode 1 and a v2 Android Debug certificate SHA-256
`293c6762154257d384f12ff5cdc37337a52803a9297da8805b84dc7ac2754679`.
The old Kotlin CI build used a different debug certificate. A higher
versionCode fixes version ordering, not signature incompatibility. Do not
uninstall an existing installation to resolve a signing mismatch; private
data and key material can be lost. This gate deliberately rejects key rotation
rather than assuming an unverified lineage.

A separate fresh phone and tablet install the exact unmodified signed alpha APK,
seed the same synthetic history through its UI, and attempt to update in place
with the different test signer. The test demands the package manager's explicit
`INSTALL_FAILED_UPDATE_INCOMPATIBLE`, unchanged APK bytes, UID and original
installation time, and another successful chat using the still-functional
original app and credential. A refusal by itself is not enough. No real
provider is charged; the probe listens only on the runner's loopback.

Before considering a public update, check the *actual final artifact*, without
using a private key:
```sh
python3 tests/retained-upgrade/identity.py release published-alpha.apk candidate-release.apk
```
A nonzero exit means stop. Zero means the original package, exact baseline,
unchanged verified signer, non-debuggable candidate and higher versionCode
match. It is not an authorization to publish, verification of the owner's key
custody, or proof of physical-device data retention. A stable authorized
signing and upgrade path is required separately. No automatic new package ID.

Quick checks (Python 3.11+):
```sh
python3 tests/retained-upgrade/test_identity.py && python3 tests/retained-upgrade/test_provider.py
```
