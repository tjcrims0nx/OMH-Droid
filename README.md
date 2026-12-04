# OpenMind Harness Android

The Android home screen on this branch uses OpenUI components on React 19. It is built into the APK and opens without a connection to a Harness dashboard. Narrow screens use a compact menu; wide screens get a collapsible sidebar. Chat data remains local, and provider keys remain protected by Android Keystore. History itself is not encrypted.

Settings, runtime discovery and Live Dashboard remain available from the home screen. Live Dashboard is a separate view of a connected Harness. The Android client does not run the full desktop Harness locally.

Build with Node 22, JDK 17, Gradle 8.9 and Android SDK 35: `gradle :app:assembleDebug`. Gradle installs the pinned frontend dependencies and bundles the assets.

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

Build using Node 22, JDK 17, Gradle 8.9 and Android SDK 35: `gradle :app:assembleDebug :app:lintDebug`. The Android APK workflow (`.github/workflows/android.yml`) runs compile + lint, then phone and tablet emulator smoke tests against a local mock provider server. Download the APK artifact after CI passes. Debug-signed only; not a production release.

## What's next

The native OpenUI interface (Kotlin + Jetpack Compose, Material 3, black/neon-purple OMH theme, animated purple wave, floating composer, collapsible sidebar, provider/model selector, settings for providers, connectors and plugins) is being built in a separate branch (`feature/native-openui-compose`) from the verified `ee44ac3` commit. That branch will not be merged or released until its own phone and tablet emulator tests pass and its screenshots are approved. The verified v0.1.0-alpha.1 APK stays available throughout that work.

### Read-only harness discovery

Tap **Check runtime**, enter the HTTPS base address of your OMH gateway and its dedicated discovery token, then tap **Check**. The client reads the v1 readiness and capabilities endpoints. The token is used for that check and is not saved. Discovery grants no access to tasks, files or chat providers.

**Live dashboard** opens a running harness's OpenUI dashboard inside the app.
For a harness running on the device (for example in Termux), enter its exact
loopback address and port, such as `http://127.0.0.1:4177`. For a remote
OpenUI dashboard, use HTTPS and connect with its dashboard token when prompted.
The harness supplies the models and streams the components. Native provider
credentials stay in Android Keystore. Debug builds also accept adb-reversed localhost HTTP.

### MCP access

Tap **Settings → MCP access** to start the device MCP server. Its loopback endpoint serves Android version and provider configuration status; authentication uses the temporary bearer token shown on request. Closing the screen stops the server. Use **Connect Harness endpoint** to discover and run the tools of a separate OMH runtime over HTTPS or loopback using its MCP bearer token. While paired, clients holding the device token can also call the paired Harness tools through the device endpoint. Select **Use device tools** to disconnect. Provider API keys are separate.
