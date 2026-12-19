# OpenMind Harness Android

The Android home screen on this branch uses OpenUI components on React 19. It is built into the APK and opens without a connection to a Harness dashboard. Narrow screens use a compact menu; wide screens get a collapsible sidebar. Chat data remains local, and provider keys remain protected by Android Keystore. History itself is not encrypted.

The bundled chat opens automatically after its local Android message channel is ready. A small terminal panel shows real startup state; it is not a shell or a Linux boot screen. Desktop purple backgrounds, the dark-silver composer orb, and purple thinking/reply orbs are bundled from the [pinned desktop source](mobile-openui/desktop/UPSTREAM.md). Reduced motion renders a still scene. There is one primary workspace. Model configuration, MCP evidence, and an optional remote workspace are in Settings. Android does not run the full desktop Harness locally.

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

**Settings → Open paired workspace** opens a running harness's OpenUI dashboard inside the app.
For a harness running on the device (for example in Termux), enter its exact
loopback address and port, such as `http://127.0.0.1:4177`. For a remote
OpenUI dashboard, use HTTPS and connect with its dashboard token when prompted.
The harness supplies the models and streams the components. Native provider
credentials stay in Android Keystore. Debug builds also accept adb-reversed localhost HTTP.

### MCP evidence

On this integration branch, use **Settings → MCP evidence** to discover read-only evidence tools at a trusted HTTPS endpoint. Every tool call requires a fresh native operator approval of the endpoint, tool name and arguments. Canceling does not execute the call. Leaving the panel disconnects the session. Authenticated production evidence endpoints and credential storage are not yet implemented.

The obsolete device MCP screen and remote-tool forwarding are retired. Device-local status and provider-configuration tools remain covered by transport-level regression tests; the app does not currently expose a control for starting that server. The authenticated Harness transport contract is tested separately, and is not a substitute for the native evidence approval gate.

If the bundled OpenUI renderer fails, the app offers **Retry OpenUI**, not a second chat workspace. Saved chats and provider credentials are retained.

This integration branch is not a published release.
