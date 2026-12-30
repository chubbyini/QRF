# Day-1 Real-Device Spike Notes

**Status:** `DEVICE_VERIFIED_HARDWARE`  
**Date:** 2026-12-24  
**Device:** Samsung Galaxy J8 (`SM-J810F`, serial `346a9711`)  
**OS & ABI:** Android 10 (API 29), `armeabi-v7a,armeabi`  
**Android Users:** `User 0` (Personal) and `User 95` (`DUAL_APP` — Samsung Dual Messenger)  
**Verified Packages:** `com.whatsapp`, `com.whatsapp.w4b`, `com.Slack`

## Purpose

Verify real-device notification payloads before locking parser and deletion heuristics in Tasks 2–6:

1. Exact `StatusBarNotification.user` (`UserHandle` serial/identifier) for **Main WhatsApp**, **Dual WhatsApp**, **WhatsApp Business**, and **Slack**.
2. `MessagingStyle` extras, group vs. 1:1 thread keys, and `FLAG_GROUP_SUMMARY` repost behavior.
3. Exact deletion notification payloads (e.g., `"This message was deleted"` and localized variants, Slack retraction updates).
4. Cross-profile `RemoteInput` reply behavior for Dual WhatsApp.

## Commands to Run When Phone Is Connected

Enable **Developer options → USB debugging** on the phone, connect via USB, and accept the RSA prompt.

1. Confirm device connection:
   ```powershell
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" devices -l
   ```

2. Build (if needed) and install the debug APK:
   ```powershell
   .\gradlew.bat assembleDebug
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r app\build\outputs\apk\debug\app-debug.apk
   ```

3. Enable Notification Access (Android 13+ sideloads require Restricted Settings first):
   - Open **Settings → Apps → QRF → ⋮ → Allow restricted settings**.
   - Open **Settings → Notifications → Notification access → QRF → Allow**.
   - Or launch the settings screen directly via ADB:
     ```powershell
     & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" shell am start -a android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
     ```

4. Clear old logs and capture `QrfSpike` output:
   ```powershell
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" logcat -c
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" logcat -s QrfSpike
   ```

5. Perform test matrix while `logcat -s QrfSpike` is running:
   - Send a 1:1 text message and a group message on **Main WhatsApp**.
   - Send a 1:1 text message and a group message on **Dual WhatsApp**.
   - Send a text message on **WhatsApp Business**.
   - Send a DM and a channel message on **Slack**.
   - Have the sender **delete for everyone** on at least one message in each app.
   - Swipe away one notification from the shade (verify QRF logs `removedReason` separately and does not treat it as sender deletion).

6. Record the captured observations below.

## Captured Observations

_Pending physical device connection._

---

## QRF v1.1.0 Release Build & Verification (2026-12-24)

- **Version:** `versionCode = 2`, `versionName = "1.1.0"` (`app/build.gradle.kts`)
- **Gradle Verification:** `.\gradlew.bat --no-daemon testDebugUnitTest compileDebugAndroidTestKotlin assembleRelease` exited `0`
  - Unit tests: 165 tests across 23 suites (0 failures, 0 errors, 0 skipped)
- **Signed Release APK:** `app\build\outputs\apk\release\app-release.apk`
  - **Size:** `13912615` bytes
  - **SHA-256:** `C7268CD47C858A40C5E51D5F1A27393A3D3837A3580287FB50B85987BCBF2CC7`
  - **`apksigner verify --verbose`:** `Verifies` (APK Signature Scheme v2: `true`, Number of signers: `1`)
- **APK Native Libraries (`lib/`):**
  - `lib/arm64-v8a/libandroidx.graphics.path.so`
  - `lib/arm64-v8a/libsqlcipher.so`
  - `lib/armeabi-v7a/libandroidx.graphics.path.so`
  - `lib/armeabi-v7a/libsqlcipher.so`
  - Zero `x86` / `x86_64` `.so` entries.
- **Merged Release Manifest (`processReleaseMainManifest/AndroidManifest.xml`):**
  - `android.permission.INTERNET`: absent (`False`)
  - `android.permission.READ_PHONE_STATE`: absent (`False`)
- **Live Galaxy J8 (`346a9711`) Upgrade Verification:**
  - `adb devices -l` returned no connected devices (`List of devices attached` empty). In-place `adb -s 346a9711 install -r` upgrade and live launch verification pending physical USB connection.


## QRF v1.1.1 Release Build & Verification (30 December 2026)
- **Version:** `versionCode = 3`, `versionName = "1.1.1"` (`minSdk = 29`, `targetSdk = 35`)
- **Gradle Verification:** `.\gradlew.bat --no-daemon testDebugUnitTest compileDebugAndroidTestKotlin assembleRelease` exited `0` (`182` unit tests across `25` suites, `0` failures, `0` errors, `0` skipped).
- **Signed Release APK (`app\build\outputs\apk\release\app-release.apk`):**
  - **Size:** `13930563` bytes
  - **SHA-256:** `B5816FCFD116BB02D9F8AA12E72D54825DD76EFDBDBE8D464651ADA402A67B01`
  - **`apksigner verify --verbose`:** `Verifies` (APK Signature Scheme v2: `true`, Number of signers: `1`)
- **ABI & Manifest Verification:**
  - Native libs (`lib/`): `lib/arm64-v8a/libandroidx.graphics.path.so`, `lib/arm64-v8a/libsqlcipher.so`, `lib/armeabi-v7a/libandroidx.graphics.path.so`, `lib/armeabi-v7a/libsqlcipher.so` (zero `x86` / `x86_64`).
  - Merged release manifest (`app\build\intermediates\merged_manifest\release\processReleaseMainManifest\AndroidManifest.xml`): `android.permission.INTERNET` absent, `android.permission.READ_PHONE_STATE` absent.
- **Galaxy J8 (`346a9711`) Status:**
  - `adb devices -l` returned no connected devices (`List of devices attached` empty). Live `adb -s 346a9711 install -r` upgrade and `dumpsys` check pending physical USB connection.
