<div align="center">

<img src="./docs/openmind-android-hero.svg" alt="OpenMind Harness for Android — native Kotlin development candidate" width="100%" />

<br />

**A native Android experience for the OpenMind ecosystem.**

[Development](#-kotlin-native-development) · [Verified testing](#-verification) · [Downloads](#-downloads) · [Beta status](#-beta-release-status)

</div>

---

## ✨ Kotlin-native development

OpenMind Harness for Android (OMH-Droid) is a native, chat-first Android client designed for phones and tablets.

The active development candidate is written in **Kotlin**, uses native Android views, and contains no authored Java production sources. It adapts its layout to compact phones and larger tablet displays.

<table>
<tr><th>Platform</th><th>Runtime stack</th><th>Device targets</th></tr>
<tr>
<td>Native Android<br><strong>Kotlin 2.2.21</strong></td>
<td>AGP 8.10.1<br>Gradle 8.11.1<br>JDK 17</td>
<td>Phone + tablet<br>Android 8.0+ (API 26)<br>Target SDK 35</td>
</tr>
</table>

> **Development candidate:** the Kotlin rewrite is in the [development branch](https://github.com/tjcrims0nx/OMH-Droid/tree/test/mobile-ui-polish-20261221). The published legacy Alpha is a separate build.

## 🧪 Verification

<div align="center">

| Test lane | Result |
| :--- | :---: |
| Build & lint | ✅ Passed |
| Phone emulator · app checks | **35 / 35** |
| Phone emulator · additional integration | **1 / 1** |
| Tablet emulator · app checks | **35 / 35** |
| Tablet emulator · additional integration | **1 / 1** |
| **Total verified test executions** | **72 / 72** |

</div>

[View the verified CI run and screenshot artifacts →](https://github.com/tjcrims0nx/OMH-Droid/actions/runs/50877438599)

- Verified development commit: `87707ef7f3f32feabcc32d76967c0620af71fe76`
- No skipped applicable checks in the recorded emulator suite.
- These results cover the tested debug development candidate, not a new release-signed APK.

## 📦 Downloads

| Distribution | Availability |
| :--- | :--- |
| **Kotlin development candidate** | Debug build verified in CI; not a release-signed Beta |
| **Legacy Alpha** | [v0.1.0-alpha.1](https://github.com/tjcrims0nx/OMH-Droid/releases/tag/v0.1.0-alpha.1) |
| **Release Beta** | Not published |

<details>
<summary>Legacy Alpha build details</summary>

The existing public Alpha is preserved while the Kotlin candidate is evaluated.

- Asset: `OMH-Droid-v0.1.0-alpha.1.apk` (17,330 bytes)
- SHA-256: `ef21868aca92429c4e7e7ddf9e58704cd56f3702b9d7f8155feb0a0531e9f5ef`
- [Historical CI run](https://github.com/tjcrims0nx/OMH-Droid/actions/runs/46107549676): build, phone and tablet jobs passed; 5/5 smoke tests passed on each emulator profile.
- Debug-signed pre-release; not a production Google Play release.

</details>

## 🛡️ Beta release status

> **HOLD — not yet published.**

- [x] Kotlin development build and lint
- [x] Development phone and tablet emulator acceptance
- [ ] Verify intended release signing certificate
- [ ] Install and test the exact signed release candidate on both emulator profiles
- [ ] Review final screenshots and release provenance

A debug-signed build and a registered-certificate-signed release are distinct artifacts. The public release remains unchanged until the exact Beta candidate is verified.

---

<div align="center">

**OpenMind ecosystem** · [Project showcase](https://openmind-ecosystem.vercel.app) · [GitHub profile](https://github.com/tjcrims0nx)

</div>
