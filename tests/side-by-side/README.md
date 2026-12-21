# Android side-by-side beta acceptance

The opt-in `preview` build type exists only with `-PomhSideBySidePreview=true`. It uses the same Kotlin source, namespace, permissions, app links and release network settings. Its Android app ID is `com.openmind.harness.preview`; its launcher label is **OpenMind Harness Beta**. Stable Debug and Release stay `com.openmind.harness`, labeled **OpenMind Harness**. Android assigns separate UIDs, private storage and Keystore scopes. There is no migration, data copy, account transfer, or uninstall. Provider credentials must be entered independently in the preview. This does not make old incompatible debug signers upgradeable.

There are no manifest content-provider authorities, shared-UID declarations or deep links to rename. The internal workspace and MCP Activity routes use Android context and explicit Kotlin classes. The local MCP service still binds an app instance to an OS-selected loopback port. The system document picker is still user-operated. Termux remains the existing certificate-pinned, explicit handoff to the separate `com.termux` package; no intent extras or credentials are forwarded. The preview does not inherit the Debug-only upstream HTTP exception or automatically inherit the Release signing config. The existing CI workflows still build the stable Debug APK.

## Build and owner-held signing

Use JDK 17, Gradle 8.11.1, Android SDK/platform 35 and Build Tools 35.0.0. From a clean approved checkout:

```sh
gradle --no-daemon :app:assembleDebug :app:assembleRelease
gradle --no-daemon -PomhSideBySidePreview=true :app:assemblePreview :app:lintPreview
python3 -B tests/side-by-side/test_verify.py
```

The preview file is `app/build/outputs/apk/preview/app-preview-unsigned.apk`. It must be signed before Android can install it. Use an existing, owner-approved stable preview signer in an offline owner-held environment or a reviewed branch-restricted signing environment. No keystore belongs in this repo, a GitHub artifact, or chat. Align before signing and check the expected public fingerprint from independent owner records (not from the newly signed output alone). Example in a protected owner environment:

```sh
bt="${ANDROID_HOME:?}/build-tools/35.0.0"
work="$(mktemp -d)"
chmod 700 "$work"
"$bt/zipalign" -P 16 -f 4 app/build/outputs/apk/preview/app-preview-unsigned.apk "$work/preview-aligned.apk"
"$bt/apksigner" sign --ks "${OMH_ANDROID_PREVIEW_KEYSTORE_FILE:?}" \
  --ks-key-alias "${OMH_ANDROID_PREVIEW_KEY_ALIAS:?}" \
  --ks-pass env:OMH_ANDROID_PREVIEW_STORE_PASSWORD --key-pass env:OMH_ANDROID_PREVIEW_KEY_PASSWORD \
  --out "$work/OpenMind-Harness-Beta.apk" "$work/preview-aligned.apk"
"$bt/apksigner" verify --verbose --print-certs "$work/OpenMind-Harness-Beta.apk"
sha256sum "$work/OpenMind-Harness-Beta.apk"
```

Here `work` is local scratch, not an upload directory. A disposable signing identity is suitable for an emulator-only fixture and is not a tester-distributed update channel. Simply choosing a side-by-side preview does not authorize generating a durable key or publishing anything. Keep the first distributed preview signer for future preview updates.

## Exact-byte coexistence

Use the existing, unmodified stable APK and the exact signed preview bytes. Record both APK digests and the owner-approved preview signer digest before installation. On each clean API 34 emulator, one connected emulator at a time:

```sh
python3 -B tests/side-by-side/verify.py \
  --stable "$STABLE_APK" --preview "$PREVIEW_APK" \
  --stable-sha256 "$STABLE_SHA256" --preview-sha256 "$PREVIEW_SHA256" \
  --stable-cert-sha256 "$STABLE_CERT_SHA256" \
  --preview-cert-sha256 "$OMH_ANDROID_PREVIEW_CERT_SHA256" --profile phone > phone-receipt.json
```

Repeat with `--profile tablet` on a separate clean tablet emulator. Add `--check-apks-only` to check just the binary signatures/identity/labels without accessing a device. The coexistence path rejects physical devices and any emulator with preexisting user apps. It installs the stable app, seeds purely synthetic settings through its native UI, installs the preview beside it, and matches the package manager's actual installed APK hashes and original installation identity before and after the smoke sequence. It also requires distinct UIDs and private directories, independent model settings across restarts, evidence that the preview kept its own saved key marker, new chat/composer controls, and the user-cancelled Termux confirmation. It never sends a prompt, contacts a provider, reads app-private files, captures user screenshots, uninstalls an app, or exports credentials.

Those checks are not an exhaustive beta release gate. A signed preview APK, exact phone and tablet results, live HTTPS streaming with a controlled authorized fixture, signed Termux integration, every applicable native accessibility/UI feature check, and physical Android-device evidence are still needed before public distribution. Do not mark a test as passed merely because this harness exists.

## Isolated hosted proof lane

The dedicated side-by-side workflow runs only on `test/android-side-by-side-preview-20261221` in this public repository. A single standard Ubuntu runner pins and installs the actual public Alpha APK (not a rebuild), privately signs the preview app and its instrumentation with one five-day disposable identity, then tests the exact same APK bytes on two independently fresh emulators. On each, it runs the coexistence checks and then the existing arithmetic-and-return test in genuine certificate-pinned F-Droid Termux. It rechecks installed Alpha/preview/test APK hashes after Termux. The preview and test APKs never leave the runner: the only artifact is two JSON receipts with public package IDs, checksums and pass evidence. This workflow does not generate a durable signing key, publish a release, contact a provider, or change the ordinary stable build workflow. The preview still needs owner-approved stable signing and final signed physical-device and full UI/network checks before beta distribution.
