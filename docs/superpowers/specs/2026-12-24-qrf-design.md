# QRF: Product and Technical Design Document

**Date:** 2026-12-24  
**Status:** Approved  
**Target Platform:** Android (API 29+ / Android 10 through API 35 / Android 15)  
**Distribution:** Private sideloaded APK (`arm64-v8a`) for the author and a small circle of friends  

---

## 1. Intent & Why

QRF is an offline-only Android mission control for notifications and cellular calls. It solves three everyday problems without sending a single byte off the phone:

1. **See what matters without app-hopping:** Consolidates incoming messages—especially across multiple WhatsApp accounts and Slack—into a single prioritized inbox (`Urgent`, `Work`, `Noise`).
2. **Never lose retracted messages:** Saves every message that reaches an Android notification, deduplicates reposts, and flags messages when the sender later deletes them while keeping the original text readable.
3. **Control who makes the phone ring:** Screens incoming cellular calls on-device using explicit allow/block/silence modes, repeat-caller breakthrough, and optional auto-SMS, failing open if anything goes wrong.

Because this is the author's first mobile project and will be shared privately with friends, the design prioritizes **plain-language clarity**, **zero hardcoded personal rules**, and a **genuinely lightweight footprint** (compact APK, zero polling loops, minimal RAM/battery overhead).

---

## 2. Goals, Non-Goals, and Anti-Goals

### Goals
- Consolidated, encrypted on-device inbox grouped by `Source Account` + `Conversation`, with full-text search and a dedicated `Deleted` tab.
- First-class capture, deletion detection, and inline reply across **Main WhatsApp**, **Dual WhatsApp**, **WhatsApp Business**, and **Slack**, plus a generic fallback for any other non-excluded app.
- Deterministic on-device call screening (`ALLOW_LIST_ONLY`, `BLOCK_LIST`, `SILENCE_ALL`) with silence-by-default or reject options, **Repeat-Caller Breakthrough** (5 calls within 15 minutes, configurable), and rate-limited **Auto-SMS**.
- Full v1 daily-driver toolkit: `App Lock` (biometric/PIN), blank-when-locked `Edge Panel`, Sojourner `waymark` home-screen widget, Quick Settings tile, `Focus Mode` + `VIP Alert`, snooze, OTP copy, `Daily SITREP`, dismiss-originals toggle, and offline passphrase-encrypted backup.

### Non-Goals
- **No cloud sync, accounts, or AI summaries** in v1.
- **No Play Store distribution** (private sideloaded APK only; Play Store policy restrictions on `SMS`/overlays/battery exemptions do not apply).
- **No VoIP/internet call screening** (WhatsApp/Slack/Telegram calls cannot be intercepted by Android's `CallScreeningService`).
- **No bypassing Android OS visibility boundaries:** QRF cannot read messages when an app's notifications are disabled at the OS level, when a chat is open on screen and suppresses notifications, or when the phone is completely powered off.

### Anti-Goals
- **Never fail closed on an incoming call:** Any timeout, missing permission, or database error during call screening must allow the call to ring normally.
- **Never leak private content when locked:** When `App Lock` is enabled, the `Edge Panel` must swipe out completely blank (unlock action only) and the home-screen widget must show *only* the Sojourner Builds `waymark` icon—no message text, sender names, or unread counts.
- **Never hardcode personal rules:** Terms like `"picckr"` or specific VIP names/numbers must be configured as user-editable `Triage Rule`s, never baked into source code.
- **Never run polling loops or heavy always-alive WebViews/Compose overlays:** Background work must be event-driven (`NotificationListenerService`, `CallScreeningService`) or OS-scheduled (`WorkManager`).

---

## 3. Platform Constraints & Android Mechanics

Because this is a first mobile project, here is how Android's security and lifecycle rules shape what QRF can and cannot do:

- **Minimum & Target SDK:** `minSdk = 29` (Android 10, the minimum version supporting `CallScreeningService`), `targetSdk = 35` (Android 15).
- **Sideloading & Restricted Settings (Android 13+):** On Android 13+, sideloaded APKs have "Notification access" blocked by default until the user opens *App info → ⋮ → Allow restricted settings* once. QRF's onboarding/Health Check screen must guide friends through this clearly.
- **Zero `INTERNET` Permission:** `AndroidManifest.xml` must not declare `android.permission.INTERNET` (and we verify no third-party dependency merges it into the final manifest). Everything stays strictly on-device.
- **Notification Visibility Boundary:**
  - *What QRF sees:* Any notification posted to Android's notification shade—even if the user silenced the app's sound/vibration, enabled Do Not Disturb, or lets QRF auto-dismiss the original immediately after saving.
  - *What QRF cannot see:* Apps with notifications turned off in Android settings, muted chats that suppress notifications, chats currently open on screen, view-once media, and (on Android 15+) system-redacted sensitive notifications such as OTPs if the OS strips their text before third-party listeners receive them. When Android 15 redacts an OTP notification, QRF saves a non-crashing placeholder note rather than failing.
- **Screen-Off vs. Power-Off / Reboot:**
  - *Screen off / locked / Doze:* `NotificationListenerService` and `CallScreeningService` are system-bound services; Android wakes QRF immediately to capture messages, fire `VIP Alert`s, or screen calls.
  - *Phone powered off:* Nothing runs while powered off. After reboot, Android keeps Credential-Encrypted (CE) storage locked until the user enters their lockscreen PIN/pattern once (**After First Unlock — AFU**). Once unlocked, messaging apps start, Android automatically rebinds QRF's listener and screening services, and queued WhatsApp/Slack messages are captured as they arrive.
- **Database Encryption vs. App Lock Boundary:**
  - The SQLCipher database key is wrapped in Android Keystore **without** `setUserAuthenticationRequired(true)`. This is deliberate: background capture services must write to the database immediately while the phone is locked, without waiting for a fingerprint prompt.
  - SQLCipher encrypts all data at rest on disk; `App Lock` (`BiometricPrompt` + PIN fallback) guards all UI surfaces (main app, `Edge Panel`, and unlocked widget details).

---

## 4. Approaches Considered & Chosen

| Approach | Summary | Trade-offs | Decision |
| :--- | :--- | :--- | :--- |
| **1. Lean Kotlin + Jetpack Compose + Room/SQLCipher** | `arm64-v8a` sideloaded build; on-demand OS services + `WorkManager`; lazy `WindowManager` Compose overlay; native `VectorDrawable` widget; pure-Kotlin `domain` core. | Slightly larger APK and overlay cold-start than XML Views due to Compose + SQLCipher `.so`. | **Chosen** |
| **2. Classic Android Views (XML/RecyclerView) + Room/SQLCipher** | Same encrypted DB and pure-Kotlin core, but traditional XML Views instead of Compose. | Lowest RAM/APK size, but slower UI iteration across 5 tabs, rule editors, and custom dark cards. | Rejected |
| **3. Compose + Plain Room with Column AES-GCM** | Drops SQLCipher native library; encrypts text/sender columns in Kotlin via Keystore AES-GCM. | Breaks native SQLite full-text search across 30-day history and leaves metadata/timestamps unencrypted. | Rejected |

**Why Option 1:** Targeting `arm64-v8a` keeps the SQLCipher native library compact for modern phones, while event-driven OS services and lazy overlay inflation keep battery and RAM light without sacrificing Compose's UI speed and maintainability.

---

## 5. Functional & Behavioral Design

*(Items marked **(Design call)** are sensible defaults settled for the builder and open for review.)*

### 5.1 Capture & Multi-Account Sources
- **Unique Source Account Identity:** Every captured thread is keyed by `(packageName, profileId)` where `profileId` is derived from Android's `StatusBarNotification.user` (`UserHandle` serial/identifier), plus a user-editable short badge:
  - Main WhatsApp (`com.whatsapp`, personal profile) → default badge `WA`
  - Dual WhatsApp (`com.whatsapp`, dual/secondary profile) → default badge `WA Dual`
  - WhatsApp Business (`com.whatsapp.w4b`) → default badge `WA Biz`
  - Slack (`com.Slack`) → default badge `Slack`
  - Generic fallback parser for any other non-excluded app.
- **Day-1 Real-Device Spike (Mandatory Gate):** Before locking parser heuristics, run a minimal listener spike on the author's real phone with Main WhatsApp, Dual WhatsApp, WhatsApp Business, and Slack to verify:
  1. Exact `StatusBarNotification.user` values across Main and Dual WhatsApp.
  2. `MessagingStyle` extras, group vs. 1:1 thread keys, and summary notification flags.
  3. Exact deletion notification payloads and cross-profile `RemoteInput` reply behavior.

### 5.2 Deduplication, Deletion Detection, Dismissing Originals & Retention
- **Deduplication:** Every parsed message computes a deterministic SHA-256 `fingerprint` from `(sourceAccountId, threadKey, sender, normalizedText, sentAtBucket)` **(Design call: 1-second or exact notification timestamp bucket verified in Day-1 spike)**. `message.fingerprint` has a `UNIQUE` database index (`OnConflictStrategy.IGNORE`), guaranteeing reposted/summary notifications are saved once.
- **Deletion Detection:**
  - *Swiping away a notification* in Android's shade (`REASON_CANCEL`, `REASON_CANCEL_ALL`, etc.) **never** removes or flags a message in QRF.
  - *Sender deletion:* App-specific detectors inspect:
    1. Replacement/update notifications carrying deletion placeholders (e.g., WhatsApp's `"This message was deleted"` / localized equivalents verified in spike, Slack message-deletion updates).
    2. Non-user-dismissed retraction where a reposted `MessagingStyle` bundle drops a previously captured message while the conversation remains active.
  - Detected deletions set `message.deletedAt = now`, keep the original `text` intact, and surface the message in the `Deleted` tab and with a `Deleted` flag inside its thread.
- **Dismiss Originals:** Optional global or per-`Source Account` toggle. When enabled, `NotificationListenerService.cancelNotification(sbn.key)` is called **only after** the message is durably committed to Room.
- **Retention & Exclusion:**
  - Default **30-day retention** (configurable in `Rules`), pruned daily via `WorkManager`.
  - Users can exclude any app from capture (with an option to keep or wipe its past history) and can trigger **Erase all history** after confirmation.

### 5.3 Triage Lanes, Unified Rules, VIP Alerts, Focus Modes, Snooze, Reply, OTP & Daily SITREP
- **Lanes:** Every `Conversation` resolves to `Urgent`, `Work`, `Noise`, or `Default` (unassigned/general inbox).
- **Unified User-Editable `Triage Rule`s:** Every lane shares the same three rule types—**nothing personal is hardcoded**:
  - `APP_SOURCE`: matches a `Source Account` (e.g., Slack & WhatsApp Business → `Work`; promo/social apps → `Noise`).
  - `SENDER_OR_TITLE`: case-insensitive substring match on sender name or conversation title (e.g., author adds `"picckr"` → `Work`; friends add their own team/client names).
  - `KEYWORD`: case-insensitive word/phrase match on message text (e.g., `call`, `failed`, `OTP` → `Urgent`; work terms → `Work`).
- **Rule Precedence & Group-Chat Behavior:**
  - Precedence: `Urgent` > `Work` > `Noise` > `Default`.
  - Users can manually pin a conversation or override its `Lane`.
  - **(Design call)** If a `KEYWORD` rule for `Urgent` matches a message inside a `Work` or `Default` group conversation, QRF marks that *message* as `Urgent`, fires a `VIP Alert`, and surfaces an `Urgent` badge on the thread without permanently re-filing the entire group conversation out of `Work`.
- **Focus Modes & VIP Alerts:**
  - `Focus Mode`s: `ALL`, `WORK_ONLY`, `URGENT_ONLY`, `SILENT`.
  - Background capture runs identically in all modes.
  - **Stay quiet by default:** QRF does **not** post duplicate notifications for normal allowed-lane messages when *Dismiss Originals* is off (WhatsApp/Slack notify as usual). QRF only posts its own local notifications for `VIP Alert`s (on a dedicated high-priority channel), `Snooze` reminders, and `Daily SITREP`.
  - Under restrictive `Focus Mode`s (`WORK_ONLY`, `URGENT_ONLY`, `SILENT`), QRF still captures disallowed-lane messages silently and cancels their OS notifications (`cancelNotification`) so the phone stays quiet.
  - **Lockscreen redaction:** When `App Lock` is ON, all QRF-posted notifications (`VIP Alert`, `Snooze`, `Daily SITREP`) use `NotificationCompat.VISIBILITY_PRIVATE` with generic public text (e.g., `"New QRF alert"`) so zero message previews, senders, or counts leak on the lockscreen.
- **Snooze:** Users can snooze a `Conversation` (`snoozedUntil` timestamp). `WorkManager` / `AlarmManager` resurfaces the thread with a local reminder when the snooze expires.
- **Inline Reply:** QRF caches the latest `Notification.Action` + `RemoteInput` per `(sourceAccountId, threadKey)` **in memory** so users can reply directly from a saved thread or the unlocked `Edge Panel` while the source notification's reply token is valid.
- **OTP Copy:** Pure-Kotlin regex detector identifies likely verification codes in incoming messages and exposes a one-tap **Copy OTP** button on the thread card and unlocked `Edge Panel`, marking clipboard data as sensitive (`ClipDescription.EXTRA_IS_SENSITIVE` on API 33+).
- **Daily SITREP:** Scheduled once per day at a user-chosen time via `WorkManager`, posting a local summary notification (and in-app card) with unread counts by `Lane`, `Deleted Message`s caught, and `Screened Call`s.

### 5.4 Call Screening, Modes, Repeat-Caller Breakthrough & Auto-SMS
- **Three `Call Mode`s:**
  - `ALLOW_LIST_ONLY` (default): Only numbers on the allow list (and optionally all saved Contacts if the user enables "Allow saved contacts") ring normally. Everyone else is screened.
  - `BLOCK_LIST`: Everyone rings except numbers on the block list.
  - `SILENCE_ALL`: All callers are screened (useful during deep focus).
- **Silence vs. Reject:** Screened calls are **silenced** (`setSilenceCall(true)`) by default so callers are not tipped off. Users can optionally enable **Reject** (`setDisallowCall(true).setRejectCall(true)`) per mode or per blocked entry.
- **Repeat-Caller Breakthrough:** If the **same normalized phone number** calls **5 times within 15 minutes** (configurable count and window) and is **not** on the block list, the 5th call breaks through and rings (`ALLOWED_REPEAT`).
- **Auto-SMS:** Optional feature with a user-editable message template, sent via `SmsManager` **immediately** when `CallScreeningService` silences or rejects an eligible call (dispatched asynchronously off the screening call path so `respondToCall` stays `< 200 ms` and fail-open, requiring no `READ_PHONE_STATE` permission or call-end observer):
  - Rate-limited to **1 SMS per normalized number per 30 minutes** (configurable cooldown) **(Design call)**.
  - **Strictly skipped** for blocked numbers, private/withheld/unknown numbers, and shortcodes/non-standard numbers.
- **Fail-Open & Latency Invariant:** `CallScreeningService.onScreenCall` reads an in-memory/fast indexed lookup of normalized numbers and recent call timestamps (target `< 200 ms`). Any exception or timeout immediately calls `respondToCall` with `setDisallowCall(false)` and `setSilenceCall(false)` so the call rings.
- **Call Log:** Every evaluated call is recorded in `call_log` with normalized number, matched contact display name snapshot (if Contacts permission granted), timestamp, active `Call Mode`, decision (`ALLOWED_ALLOWLIST`, `ALLOWED_REPEAT`, `SILENCED`, `REJECTED`, `FAIL_OPEN`), and `autoSmsSent` flag.

### 5.5 UI, Visual System, Access Surfaces, App Lock & Offline Backup
- **Visual System (from Rules Mockup):**
  - Background: `#0B1020` | Card surface: `#161D33` (`14dp` corner radius)
  - Primary text: `#EEF2FF` | Secondary text: `#A5B4CF`
  - Primary accent: `#60A5FA` | Healthy status accent: `#86EFAC`
- **5-Tab Bottom Navigation:** `Inbox` | `Calls` | `Deleted` | `Search` | `Rules`.
  - `Inbox`: Lane filter chips (`All`, `Urgent`, `Work`, `Noise`), pinned threads first, unread/OTP/deleted badges, tap to open saved thread with inline reply.
  - `Calls`: Active `Call Mode` pill, Allow/Block list manager (with Contacts picker), Repeat-Caller & Auto-SMS settings, and chronological `Screened Call` log.
  - `Deleted`: Dedicated feed of all `Deleted Message`s with original text, sender, `Source Account` badge, and deletion timestamp.
  - `Search`: Full-text search (SQLite FTS5 over encrypted SQLCipher DB) with optional filters by `Source Account`, `Lane`, or deleted-only.
  - `Rules`: Plain-English cards matching the mockup (`Capture`, `Urgent lane`, `Work lane`, `Noise lane`, `Keep history`, `Lock`, `Backup`, and live green/amber `Health check` showing Listener status, Call Screening role, and Battery Optimization exemption).
- **App Lock:** Guards all app screens via `BiometricPrompt` (fingerprint/device credential PIN fallback), using `FLAG_SECURE` on sensitive screens **(Design call: toggleable, default ON)** to prevent recents-thumbnail leakage. Background capture and call screening never wait for unlock.
- **Edge Panel:**
  - Lightweight `WindowManager` (`SYSTEM_ALERT_WINDOW`) edge handle (user-configurable left/right side, vertical position, and on/off toggle so it never fights Android's edge back gesture).
  - **Lazy inflation:** Only the tiny handle exists while idle; Compose panel UI inflates on swipe-out and tears down on close.
  - **Blank when locked:** When `App Lock` is ON, swiping out the `Edge Panel` renders a completely **blank `#0B1020` panel** with only an Unlock button—zero messages, senders, or counts. When unlocked (or `App Lock` is OFF), it shows top `Urgent` and `Work` threads, Focus Mode switcher, OTP copy, and inline reply.
- **Home-Screen Widget (`Sojourner` Mark):**
  - Native `AppWidgetProvider` using `RemoteViews` (zero WebView, zero React runtime overhead).
  - **Locked / Default Privacy State:** Displays **only** the Sojourner Builds `waymark` icon ported from `@sojournerbuilds/mark`'s dark palette (`#e8e6e1` bone ink/ship/wake, `#8a8f98` dim ring, `#38bdf8` cyan ensign pennant) on `#0B1020` as a crisp native Android `VectorDrawable`. Tapping opens QRF (triggering `App Lock` if enabled).
  - **Unlocked State (optional when `App Lock` is OFF):** Displays the `waymark` icon alongside compact unread counts per `Lane`.
- **Quick Settings Tile:** Android `TileService` allowing one-tap cycling of `Focus Mode` / `Call Mode` from the system shade.
- **Offline Encrypted Backup:**
  - Export/Import via Android Storage Access Framework (`ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`) to any local folder/USB/drive chosen by the user.
  - File format: PBKDF2/Argon2-derived key from user passphrase + AES-256-GCM encrypted SQLite snapshot + preferences JSON, requiring zero `INTERNET` permission.
  - **Restore semantics:** Importing an encrypted backup performs a **full replace** of the local SQLite database and preferences after explicit user confirmation (swapping the snapshot cleanly rather than merging).

---

## 6. Architecture & Data Model

Single Gradle module (`app/`) organized into four strict package boundaries:

```text
app/src/main/java/com/qrf/app/
├── domain/    # Pure Kotlin (NO android.* imports) — 100% JVM unit-testable
│              # Models, SourceAccount, Parser contracts + WhatsApp/Slack/Generic parsers,
│              # Deduplicator, DeletionDetector, TriageRuleEngine, CallScreener, OtpExtractor
├── capture/   # Android system integration
│              # QrfNotificationListenerService, QrfCallScreeningService,
│              # InMemoryReplyCache, SmsReplyGateway, NotificationHealthMonitor
├── data/      # Persistence & background jobs
│              # Room + SQLCipher AppDatabase, KeystoreKeyManager, DAOs, FTS5 queries,
│              # WorkManager (RetentionPruneWorker, SnoozeWorker, SitrepWorker),
│              # EncryptedBackupCodec, PreferencesRepository
└── ui/        # Jetpack Compose & OS entrypoints
               # Theme (#0B1020/#161D33/#60A5FA/#86EFAC), 5-tab Nav, Screens,
               # AppLockGate (BiometricPrompt), LazyEdgePanelService,
               # SojournerWidgetProvider, FocusQuickSettingsTile
```

### Database Schema (Room + SQLCipher)

| Table | Key Columns | Constraints & Indexes |
| :--- | :--- | :--- |
| `source_account` | `id`, `packageName`, `profileId`, `label`, `badge`, `captureEnabled`, `dismissOriginal` | `UNIQUE(packageName, profileId)` |
| `conversation` | `id`, `sourceAccountId` (FK), `threadKey`, `title`, `lane`, `laneOverridden`, `pinned`, `unreadCount`, `snoozedUntil`, `lastMessageAt` | `UNIQUE(sourceAccountId, threadKey)`; index on `(lane, pinned, lastMessageAt)` |
| `message` | `id`, `conversationId` (FK), `sender`, `text`, `sentAt`, `capturedAt`, `fingerprint`, `deletedAt`, `detectedOtp`, `messageLane` | `UNIQUE(fingerprint)`; index on `(conversationId, sentAt)` and `(deletedAt)` |
| `message_fts` | `text`, `sender` | Room `@Fts4`/`@Fts5` virtual table synced to `message` |
| `triage_rule` | `id`, `lane`, `matchType` (`APP_SOURCE`, `SENDER_OR_TITLE`, `KEYWORD`), `pattern`, `isVip`, `enabled`, `priority` | Index on `(enabled, lane)` |
| `call_entry` | `id`, `normalizedNumber`, `displayName`, `listType` (`ALLOW`, `BLOCK`), `rejectInsteadOfSilence`, `createdAt` | `UNIQUE(normalizedNumber, listType)` |
| `call_log` | `id`, `normalizedNumber`, `rawNumber`, `contactName`, `calledAt`, `callMode`, `decision`, `autoSmsSent` | Index on `(calledAt)` and `(normalizedNumber, calledAt)` |

### Permissions Manifest

| Permission / Role | Purpose | Notes |
| :--- | :--- | :--- |
| `BIND_NOTIFICATION_LISTENER_SERVICE` | Capture incoming notifications & detect deletions | System service; requires "Allow restricted settings" on Android 13+ sideloads |
| `ROLE_CALL_SCREENING` (`CallScreeningService`) | Screen cellular calls & silence/reject | Requires Android 10+ (API 29+) |
| `READ_CONTACTS` | Match saved contacts & pick allow/block entries | Runtime permission; optional if user enters numbers manually |
| `SEND_SMS` | Send rate-limited Auto-SMS on screened calls | Runtime permission; requested only if user enables Auto-SMS |
| `SYSTEM_ALERT_WINDOW` | Draw movable `Edge Panel` handle & lazy drawer | Special app access; optional if user disables `Edge Panel` |
| `POST_NOTIFICATIONS` | Post QRF `VIP Alert`s, `Snooze` reminders & `Daily SITREP` | Runtime permission on Android 13+ |
| `RECEIVE_BOOT_COMPLETED` | Re-register `WorkManager` / snooze / SITREP schedules after reboot | Standard manifest permission |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Prevent aggressive OEMs from killing listener service | Requested only via Health Check when needed |
| **`INTERNET`** | **EXPLICITLY OMITTED** | **Hard invariant: QRF has zero network capability** |

---

## 7. What's Left to the Builder

- **Dependency Injection:** Use a lightweight manual `AppContainer` in `Application` rather than Hilt/Dagger to keep APK size, method count, and build times small.
- **Phone Number Normalization:** Use `android.telephony.PhoneNumberUtils` or lightweight E.164 normalization with default country fallback for consistent allow/block and repeat-caller matching.
- **FTS5 Query Escaping:** Sanitize user search strings before passing to SQLite FTS5 `MATCH` so punctuation (`@`, `-`, `"`, `*`) never throws syntax errors.
- **Sojourner `waymark` Vector Port:** Convert the `@sojournerbuilds/mark` `waymark` SVG geometry and dark palette (`#e8e6e1`, `#8a8f98`, `#5b6068`, `#0b0f1a`, `#38bdf8`) into a static Android `VectorDrawable` for the home-screen widget.

---

## 8. Build Order & "v1 is Done When"

### Milestone Build Order
1. **Milestone 0 — Day-1 Real-Device Spike:** Minimal `NotificationListenerService` installed on the author's phone logging `packageName`, `UserHandle`, `MessagingStyle` extras, and `RemoteInput` across Main WhatsApp, Dual WhatsApp, WhatsApp Business, and Slack.
2. **Milestone 1 — Domain Core & Encrypted Storage:** Pure-Kotlin parsers, deduplicator, `TriageRule` engine, and OTP extractor (all TDD on JVM) + Room/SQLCipher + Keystore key manager + Health Check card.
3. **Milestone 2 — Inbox, Deleted & Search:** 5-tab Compose UI (`#0B1020`/`#161D33`), `Source Account` badges, thread view with inline reply + OTP copy, FTS5 search, and 30-day pruning worker.
4. **Milestone 3 — Deletion Detection:** WhatsApp & Slack deletion detection verified on real devices, flagging `deletedAt` while preserving text and populating the `Deleted` tab.
5. **Milestone 4 — Call Screening & Auto-SMS:** `CallScreeningService` (`ALLOW_LIST_ONLY`, `BLOCK_LIST`, `SILENCE_ALL`), 5-calls-in-15-min repeat-caller breakthrough (configurable), fail-open guard, rate-limited `Auto-SMS`, and `Calls` tab UI.
6. **Milestone 5 — Lock, Access Surfaces & Backup:** `BiometricPrompt` `App Lock`, blank-when-locked `Edge Panel`, Sojourner `waymark` widget, `Focus Mode` / `VIP Alert` + Quick Settings tile, `Daily SITREP`, and offline passphrase-encrypted backup/restore.

### v1 is Done When
- **Zero-Internet & Lean Check:** Merged `AndroidManifest.xml` contains **no** `android.permission.INTERNET`, and the release `arm64-v8a` APK builds cleanly and runs smoothly without background polling.
- **Multi-Account WhatsApp & Slack:** Main WhatsApp, Dual WhatsApp, WhatsApp Business, and Slack messages appear in separate `Source Account` threads with zero collisions and zero duplicates over a week of real use.
- **Deletion Preservation:** A test message deleted by its sender in WhatsApp or Slack remains readable in QRF and appears flagged in `Deleted`.
- **Swiping Safety:** Swiping away an OS notification never deletes or flags the message in QRF; enabling "Dismiss originals" clears the shade only after saving.
- **Call Screening & Fail-Open:** Off-list callers are silenced (or rejected if configured), allow-list callers ring, a 5th call within 15 minutes from a non-blocked number breaks through, and every evaluation is logged.
- **Privacy Under Lock:** With `App Lock` on, opening the app prompts for biometric/PIN, swiping the `Edge Panel` opens a completely blank panel, and the home-screen widget shows *only* the Sojourner `waymark` icon.
- **Reboot Survival:** After restarting the phone and unlocking once, QRF automatically resumes capturing notifications and screening calls without manual intervention.
