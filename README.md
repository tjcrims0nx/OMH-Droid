# OpenMind Harness Android

The primary chat is native Android, not a WebView. It opens its local workspace without requiring an external dashboard. Phone and tablet use the same APK, with a compact menu or sidebar, purple surfaces, a silver composer orb and real waiting/streaming states. A read-only native renderer supports a subset of OpenUI documents; unsupported replies remain selectable text. Android animation preferences are respected.

**Models:** configure a personal OpenAI-compatible or Anthropic HTTPS endpoint in Settings. Or choose **Settings → Pair native chat runtime**, enter your trusted companion’s root HTTPS URL and separate access token, then select a configured Harness provider. The app sends real network deltas to the UI. Providers that reply as one JSON message are shown all at once. Stop cancels the current connection. Incomplete text is marked as such and is not replayed as a successful answer.

**Files and permissions:** while using a paired runtime, stage up to eight files (8 MiB combined; UTF-8 text 256 KiB each), then explicitly confirm their names and destination. Supported images/PDFs also require a compatible runtime provider. Personal endpoints are text-only. Attachment contents are not saved in history or automatically replayed. Local transcript history is not encrypted; saved provider keys and the runtime token are protected with Android Keystore. MCP tool calls remain separately approved; a chat reply cannot execute a tool.

Build: JDK 17, Gradle 8.11.1, Android SDK 35: `gradle :app:assembleDebug :app:lintDebug`. APK verification requires fresh phone and tablet device runs. Optional full desktop dashboard remains a separate, explicitly opened WebView under Settings, not the primary chat.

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

## Older published release: verified test results

- **CI run:** 46107549676 — **3/3 green** (build, phone, tablet) on commit `ee44ac3`
- **Phone emulator (Pixel 6, API 34):** 5/5 smoke tests pass, 0 failures
- **Tablet emulator (Pixel Tablet, API 34):** 5/5 smoke tests pass, 0 failures
- Tests: dashboard + composer, OpenAI mock reply, Anthropic mock reply, credential persistence + conversation recovery, screen rotation
- The mock provider server received real app traffic on both devices (OpenAI and Anthropic endpoints)

## Building from source

Build using Node 22, JDK 17, Gradle 8.11.1 and Android SDK 35: `gradle :app:assembleDebug :app:lintDebug`. The Android APK workflow (`.github/workflows/android.yml`) runs compile + lint, then phone and tablet emulator smoke tests against a local mock provider server. Download the APK artifact after CI passes. Debug-signed only; not a production release.

## Kotlin Android candidate

The native app is Kotlin on the Android SDK. Its phone and tablet chat, provider and approval surfaces use platform Views; it does not swap in a WebView for chat. The optional explicitly opened remote desktop workspace remains separate. Kotlin 2.2.21, Android Gradle Plugin 8.10.1 and Gradle 8.11.1 keep the existing application ID, minimum Android version and JVM bytecode target. Java instrumented tests remain the independent regression harness, not production source.

### Violet Field and workspace chrome

Empty chat uses the native **Violet Field** in the transcript only: two violet lights over a near-black 20 dp dot grid, a four-second entrance, and a brief cyan glow where you touch. The normal touch still reaches the control. Starting a reply removes the field, so long conversations sit on a quiet surface. The composer has a separate focus outline; its silver orb and the violet reply orb still follow the real chat state.

Reduced motion disables both the entrance and touch glint. On Android 14+, choosing higher system contrast removes the decorative field. The Kotlin rendering is original to Harness; it includes no third-party 23rd registry source, remote assets, or new runtime dependency.

### Operator terminal on Android phones and tablets

**Settings → Open Termux → Open** switches to the installed Termux app in the same Android profile. Return to OpenMind from Recents. Only Termux packages signed with a pinned F-Droid or Google Play certificate can be opened this way. If your install has a different signer, open it manually; do not uninstall it just for this feature. The [upstream certificate list](https://github.com/termux/termux-app/blob/v0.118.3/termux-shared/src/main/java/com/termux/shared/termux/TermuxConstants.java) identifies the signers. No commands, files, chat history, credentials or permission grants are forwarded, and OpenMind does not read the terminal output. This is a user-operated **external terminal**, not a shell tool for chat or MCP. Runtime pairing remains a separate explicit action below.

### Read-only harness discovery

Open **Settings → Runtime discovery**, enter the HTTPS base address of your OMH gateway and its dedicated discovery token, then tap **Check**. The client reads the v1 readiness and capabilities endpoints. The token is used for that check and is not saved. Discovery grants no access to tasks, files or chat providers.

**Settings → Open paired workspace** opens a running harness's OpenUI dashboard inside the app.
For a harness running on the device (for example in Termux), enter its exact
loopback address and port, such as `http://127.0.0.1:4177`. For a remote
OpenUI dashboard, use HTTPS and connect with its dashboard token when prompted.
The harness supplies the models and streams the components. Native provider
credentials stay in Android Keystore. Debug builds also accept adb-reversed localhost HTTP.

### MCP evidence

On this integration branch, use **Settings → MCP evidence** to discover read-only evidence tools at a trusted HTTPS endpoint. Every tool call requires a fresh native operator approval of the endpoint, tool name and arguments. Canceling does not execute the call. Leaving the panel disconnects the session. Authenticated production evidence endpoints and credential storage are not yet implemented.

The obsolete device MCP screen and remote-tool forwarding are retired. Device-local status and provider-configuration tools remain covered by transport-level regression tests; the app does not currently expose a control for starting that server. The authenticated Harness transport contract is tested separately, and is not a substitute for the native evidence approval gate.

If native workspace setup fails, the app offers **Retry OpenUI**, not a second chat workspace. Saved chats and provider credentials are retained.

This integration branch is not a published release.
