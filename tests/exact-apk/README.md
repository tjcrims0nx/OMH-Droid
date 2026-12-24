# Exact Android APK byte gate (isolated preview branch)

The exact workflow runs on the approved test/android-native-chat branch only
when its own YAML, tests/exact-apk, or the one shared installed-Termux
instrumentation class changes. Those proof-only changes do not also start
the ordinary workflow. App, Gradle and all other legacy test and fixture
changes still trigger the ordinary gate, including when bundled with proof changes.
The ordinary workflow file itself is ignored by its push trigger to avoid a
duplicate for the bootstrap filter edit; validate legacy-YAML-only edits by
manual dispatch. A new workflow cannot be manually dispatched before it exists on
default: [GitHub workflow event documentation](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#workflow_dispatch).
No default branch, repository signing configuration, durable key, signing
secret, or release action is needed.

The build job uses the existing debug build and assembles the app and one
instrumentation package under the same ordinary CI debug certificate. It
verifies matching APK signatures, package identities, and exact source head
before upload. No keystore is shared. Both standard GitHub-hosted emulator jobs
download that same workflow run’s signed APK pair rather than rebuilding or
using connectedDebugAndroidTest. Disposable emulators start clean, install each
package once, and pull and independently hash the package manager’s reported
installed base APKs before and after ordinary acceptance, then again after the
genuine F-Droid Termux interaction. The final job requires all six on-device
phase manifests to match the original manifests.

The existing exact 35 ordinary tests run via [AndroidJUnitRunner's documented class exclusion](https://developer.android.com/reference/androidx/test/runner/AndroidJUnitRunner).
The genuine, signed Termux interaction runs as one additional explicit test.
Both runs use the same application and instrumentation bytes. The strict parser
rejects missing, failed, skipped, duplicated, or truncated test events; actual
raw Android runner output remains available. Existing native-wire, OpenUI, full
debug lint, HTTPS real MCP and unchanged database gates stay enabled.

This verifies the exact downloadable debug preview APK only. It does not
imply physical-device performance, exhaustive picker or TalkBack acceptance,
a production signing identity, installation of a separately signed release
APK, or an upgrade from the published alpha. Do not introduce a test CA trust
exception or permit a debug-only HTTP transport in production. A final public
beta requires a deliberately versioned artifact and authorized, stable signing;
prove any upgrade against the actual prior package with data preserved. If its
signing identity is unavailable, document a clean-install migration instead.
