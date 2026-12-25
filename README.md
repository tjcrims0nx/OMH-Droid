# OpenMind Harness for Android

Native Android chat client · Android 8.0+ · OpenMind ecosystem

Native Android client for the OpenMind Harness. Kotlin + Jetpack Compose interface is in progress on `feature/native-openui-compose`; the current release build uses Java Views. No WebView. Android 8+; HTTPS OpenAI-compatible and Anthropic chat, optional provider setup, independent encrypted API keys via Android Keystore, persistent local chat history. History itself is not encrypted.

**This is a client prototype, not the complete local OMH runtime:** no local agent execution, terminal, MCP, sandbox or OAuth yet.

## Development status

The current public Alpha release and the Kotlin development candidate are separate builds. The Kotlin candidate is being reviewed, and is not a registered-certificate-signed or publishable Beta release.

| Build | Status | Evidence |
| --- | --- | --- |
| Public Alpha 1 | Existing debug-signed pre-release | Published release below |
| Kotlin development candidate | Debug build, build/lint and phone/tablet emulator acceptance verified | [CI run 50877438599](https://github.com/tjcrims0nx/OMH-Droid/actions/runs/50877438599), commit `87707ef` |
| Release Beta | Not published | Release signing and acceptance of the exact release candidate remain outstanding |

The development CI run reported 35/35 app checks on each emulator profile and 1/1 additional integration check on each, for 72/72 total with no skipped applicable checks. This evidence covers the tested development build, not a new release-signed APK. The Kotlin candidate targets Android SDK 35 and maintains Android 8/API 26 as its minimum.

## Downloads

**Latest pre-release: [v0.1.0-alpha.1](https://github.com/tjcrims0nx/OMH-Droid/releases/tag/v0.1.0-alpha.1)** — the first CI-verified build.

- `OMH-Droid-v0.1.0-alpha.1.apk` (17,330 bytes)
- SHA-256: `ef21868aca92429c4e7e7ddf9e58704cd56f3702b9d7f8155feb0a0531e9f5ef`
- Genuine phone and tablet emulator screenshots from the verified CI run are attached to the release.

## Installation

1. Download `OMH-Droid-v0.1.0-alpha.1.apk` to your Android phone or tablet (Android 8.0 / API 26 or later).
2. On your device, allow installing apps from unknown sources for the app you download with (e.g. your browser or file manager): **Settings → Apps → [your browser/file manager] → Install unknown apps → Allow**.
3. Open the downloaded APK and tap **Install**.
4. Open **OpenMind Harness**. Tap **Settings** to enter your provider's HTTPS base URL, model ID, and API key. The key is stored encrypted in the Android Keystore.
5. Type a message in the composer and send it.

This build is **debug-signed only** — it is not a production release and is not on Google Play. Sideload only.

## Verified test results

- **CI run:** 46107549676 — **3/3 green** (build, phone, tablet) on commit `ee44ac3`
- **Phone emulator (Pixel 6, API 34):** 5/5 smoke tests pass, 0 failures
- **Tablet emulator (Pixel Tablet, API 34):** 5/5 smoke tests pass, 0 failures
- Tests: dashboard + composer, OpenAI mock reply, Anthropic mock reply, credential persistence + conversation recovery, screen rotation
- The mock provider server received real app traffic on both devices (OpenAI and Anthropic endpoints)

## Building from source

Build using JDK 17, Gradle 8.9 and Android SDK 35: `gradle :app:assembleDebug :app:lintDebug`. The Android APK workflow (`.github/workflows/android.yml`) runs compile + lint, then phone and tablet emulator smoke tests against a local mock provider server. Download the APK artifact after CI passes. Debug-signed only; not a production release.

## Beta acceptance criteria

Before updating the public release, finish release-certificate verification, installation and acceptance of the exact candidate on both Android phone and tablet emulator profiles, and review its screenshots and build provenance. A debug build and a release-signed build must not be represented as interchangeable. The existing Alpha remains available while the development candidate is evaluated.
