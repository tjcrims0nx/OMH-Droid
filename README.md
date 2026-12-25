# OpenMind Harness for Android

**Native Kotlin Android client · Android 8.0+ · OpenMind ecosystem**

OMH-Droid is the Android client for OpenMind Harness. The active development candidate is written in Kotlin and uses native Android views, with no authored Java production sources. It provides a chat-first interface adapted for phones and tablets.

## Kotlin development

| Component | Development candidate |
| --- | --- |
| Language | Kotlin 2.2.21 |
| Android Gradle Plugin | 8.10.1 |
| Gradle | 8.11.1 |
| Java toolchain | JDK 17 |
| Compile and target SDK | 35 |
| Minimum Android version | Android 8.0 (API 26) |

The Kotlin candidate is available for review in the development branch `test/mobile-ui-polish-20261221`. It has **not** replaced the public Alpha release or been published as a release-signed Beta.

## Verified development tests

[CI run 50877438599](https://github.com/tjcrims0nx/OMH-Droid/actions/runs/50877438599) verified commit `87707ef7f3f32feabcc32d76967c0620af71fe76`.

- Build and lint passed.
- Phone emulator: 35/35 app checks and 1/1 additional integration check passed.
- Tablet emulator: 35/35 app checks and 1/1 additional integration check passed.
- Total: **72/72**, with no skipped applicable checks.

These results apply to the tested debug development build, not a new release-signed APK.

## Downloads

**Development:** The Kotlin debug candidate is not the release-signed Beta.

**Legacy Alpha:** [v0.1.0-alpha.1](https://github.com/tjcrims0nx/OMH-Droid/releases/tag/v0.1.0-alpha.1) remains the existing published pre-release.

- `OMH-Droid-v0.1.0-alpha.1.apk` (17,330 bytes)
- SHA-256: `ef21868aca92429c4e7e7ddf9e58704cd56f3702b9d7f8155feb0a0531e9f5ef`
- Historical CI run 46107549676: build, phone and tablet jobs passed; 5/5 smoke tests passed on each emulator profile.
- The legacy Alpha is debug-signed and is not a production Google Play release.

## Beta release readiness

Release status: **not published**.

Before replacing the public release, verify the intended signing certificate, the exact candidate's installation and phone/tablet acceptance, and the corresponding screenshots and build provenance. The legacy Alpha and the Kotlin development candidate must remain distinct. A debug-signed build is not equivalent to a registered-certificate-signed Beta.
