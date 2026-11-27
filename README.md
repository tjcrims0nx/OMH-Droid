# OpenMind Harness Android — native client prototype
Native Android Java Views, no WebView. Android 8+; HTTPS OpenAI-compatible and Anthropic chat, optional provider setup, independent encrypted API keys via Android Keystore, persistent local chat history. History itself is not encrypted. Requests end on activity destruction. This is a client prototype, not the complete local OMH runtime: no local agent execution, terminal, MCP, sandbox or OAuth yet. Build and device tests have not been run.

Build using JDK 17, Gradle 8.9 and Android SDK 35: `gradle :app:assembleDebug :app:lintDebug`. Alternatively put this project in a new GitHub repository and run the Android APK workflow. Download the APK artifact after CI passes. Debug-signed only; not a production release.
