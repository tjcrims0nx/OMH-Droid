# OpenMind Harness Android

The primary chat is native Android, not a WebView. It opens its local workspace without requiring an external dashboard. Phone and tablet use the same APK, with a compact menu or sidebar, purple surfaces, a silver composer orb and real waiting/streaming states. A read-only native renderer supports a subset of OpenUI documents; unsupported replies remain selectable text. Android animation preferences are respected.

**Models:** configure a personal OpenAI-compatible or Anthropic HTTPS endpoint in Settings. Or choose **Settings → Pair native chat runtime**, enter your trusted companion’s root HTTPS URL and separate access token, then select a configured Harness provider. The app sends real network deltas to the UI. Providers that reply as one JSON message are shown all at once. Stop cancels the current connection. Incomplete text is marked as such and is not replayed as a successful answer.

**Gemini (personal key):** Select **Gemini**, then **Settings → Provider settings**. Enter your Gemini API key; the model defaults to `gemini-3.5-flash-lite`. You can use another model ID available to your account. The named preset sends text directly to Google’s native Gemini API. If upgrading from the compatibility route, re-enter your existing key to approve the new destination; your saved model is preserved. A 503 means the endpoint is temporarily unavailable, not that your key was rejected. Automatic resend is off by default. You can opt into one short retry before streaming; Stop cancels it. No provider or key fallback.

**Files and permissions:** while using a paired runtime, stage up to eight files (8 MiB combined; UTF-8 text 256 KiB each), then explicitly confirm their names and destination. Supported images/PDFs also require a compatible runtime provider. Personal endpoints are text-only. Attachment contents are not saved in history or automatically replayed. Local transcript history is not encrypted; saved provider keys and the runtime token are protected with Android Keystore. MCP tool calls remain separately approved; a chat reply cannot execute a tool.

Build: JDK 17, Gradle 8.11.1, Android SDK 35: `gradle :app:assembleDebug :app:lintDebug`. APK verification requires fresh phone and tablet device runs. Optional full desktop dashboard remains a separate, explicitly opened WebView under Settings, not the primary chat.

### Find a model for a personal API key

Open **Settings → Provider settings → Models**. Each personal provider and both custom protocols have their own model field. The app loads models after you pause typing a key, or when opening the form with a matching saved key. **Discover models** refreshes the list. Catalog requests send the key directly to the selected service and contain no chat text. Tap **Choose a discovered model** and **Save** to use one. A catalog entry does not guarantee chat capability, access, or free use. If your provider does not list models, enter its exact ID instead. Gemini keeps its existing default if you leave the ID blank.

Supported catalog routes match the app’s existing exact HTTPS origins: [Gemini](https://ai.google.dev/api/models), [OpenAI](https://platform.openai.com/docs/api-reference/models/list), [Anthropic](https://platform.claude.com/docs/en/api/models/list), [DeepSeek](https://api-docs.deepseek.com/api/list-models/), [Groq](https://console.groq.com/docs/models), [Together](https://docs.together.ai/docs/inference/openai-compatibility.md), [OpenRouter’s user-filtered catalog](https://openrouter.ai/docs/api_reference/models), and [Kimi](https://platform.kimi.ai/docs/api/list-models.md). GLM and Qwen query the catalog on their configured origins. For a custom OpenAI or Anthropic service, enter its HTTPS base or complete operation URL before its key. Lookup preserves the API prefix and uses that service’s own key. Catalogs are bounded (up to four metadata pages, 512 IDs, 2 MiB, 15 seconds), marked when partial, and held in memory. Editing the URI or key invalidates the catalog. Editing the URI also clears the draft key and model.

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

### Finding chats and models

Settings → Saved profiles switches between the configured provider slots, including the two custom protocol slots. Hold a row in the chat model picker to favorite it. The star and clock mark favorites and recent choices, limited to IDs returned in the current catalog. Replacing a key or removing a profile clears that slot’s ordering. Search chats looks through message text. Hold a result to pin it in that list. Edit as draft copies earlier text into an empty composer without sending.

### MCP evidence

On this integration branch, use **Settings → MCP evidence** to discover read-only evidence tools at a trusted HTTPS endpoint. Every tool call requires a fresh native operator approval of the endpoint, tool name and arguments. Canceling does not execute the call. Leaving the panel disconnects the session. For authenticated HTTPS endpoints enter a bearer token after typing the address. The token is session-only. A 30-entry activity list shows the time, action and allowlisted tool title without arguments or results.

The obsolete device MCP screen and remote-tool forwarding are retired. Device-local status and provider-configuration tools remain covered by transport-level regression tests; the app does not currently expose a control for starting that server. The authenticated Harness transport contract is tested separately, and is not a substitute for the native evidence approval gate.

If native workspace setup fails, the app offers **Retry OpenUI**, not a second chat workspace. Saved chats and provider credentials are retained.

This integration branch is not a published release.
