# QRF

Offline-only Android mission control for notifications and cellular calls (`minSdk 29`, `targetSdk 35`).

- **Capture & Preserve:** Saves incoming notifications across Main WhatsApp, Dual WhatsApp, WhatsApp Business, Slack, and other apps, keeping messages even when the sender later deletes them.
- **Triage:** Organizes threads into `Urgent`, `Work`, and `Noise` lanes with user-editable rules, `Focus Mode`, `VIP Alert`s, inline reply, OTP copy, and `Daily SITREP`.
- **Screen Calls:** On-device `CallScreeningService` with `ALLOW_LIST_ONLY`, `BLOCK_LIST`, and `SILENCE_ALL` modes, 5-in-15-minute repeat-caller breakthrough, fail-open safety, and rate-limited `Auto-SMS`.
- **Private by Design:** Zero `INTERNET` permission, SQLCipher encrypted database with Android Keystore key, `App Lock`, blank-when-locked `Edge Panel`, Sojourner `waymark` widget, and offline passphrase-encrypted backup.
