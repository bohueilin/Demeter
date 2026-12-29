# Demeter — Privacy Engineering Data Inventory (v0.1)

Engineering-facing companion to [PRIVACY_POLICY.md](./PRIVACY_POLICY.md). This is the source of truth for what data exists, where it lives, and what the app's privacy posture is. Any change to the facts below requires updating both documents and the Play Data safety form before release.

**Ground rules (v1, local-only):**

- No `INTERNET` permission. Zero network calls. No accounts, no analytics, no crash reporting, no ads.
- No provider credentials are ever collected, parsed, or stored — no passwords, API keys, or tokens. Paste-import flows must reject/ignore anything that looks like a secret; nicknames are free-text labels, never used for authentication.
- All persistence is on-device.

## 1. Data classes stored

| Data class | Contents | Source | Sensitivity notes |
|---|---|---|---|
| Monitored accounts | Provider type (ChatGPT/OpenAI, Claude/Anthropic), user-chosen nickname, display preferences | User-entered | Nickname is user-chosen free text; user may type PII into it (e.g. an email). Treat as potentially sensitive; never surface on lock screen at the generic detail level. |
| Usage evidence / snapshots | Usage percentage or remaining amount, reset/window times, entry timestamp, raw pasted text (if paste-import used), normalized values, source-confidence/freshness metadata | User-entered or user-pasted | Pasted text is arbitrary user content; store only what the parser needs, discard transient parse buffers. |
| Reminder rules | Thresholds, lead times, quiet hours, snooze state, per-account enable flags, notification detail level | User-configured | Low sensitivity. |
| Reminder schedules | Pending and past logical trigger times, requested alarm times | Derived | Low sensitivity. Deleted with the owning account and by delete-all. |
| Audit events | Why a reminder was scheduled/suppressed/replaced/fired; timestamps (logical trigger, requested alarm, observed receiver, notification post, user open) | App-generated | May reference account nickname and usage values. Deleted with the owning account and by delete-all. |
| App settings | Onboarding-complete flag, the *Hide Demeter in recent apps* switch, the *Set reminders for me* switch, the email address typed for *Email a summary* (if any), the *Read new screenshots* and *Automatic updates* switches and the granted folder or file URIs | User-configured / app-generated | Low sensitivity. |
| Screenshot Inbox ledger | For each image file the inbox looked at: a keyed HMAC-SHA256 of its file id (the key lives in the Android Keystore, cannot be exported, and is deleted when the inbox is turned off or data is deleted), its modified time, and the outcome (imported / needs review / not a usage screen / unreadable) | App-generated | No image, no recognised text, and no file name (screenshot names include the app on screen). Lets Demeter skip files it has already seen. |
| Review queue | For a usage screenshot Demeter would not apply on its own: the parsed windows (label, percentage, reset time), the capture time, a guessed provider, and the reason | Derived on-device from a user's screenshot | Parsed values only — never the image or its full text. Deleted on Save or Don't save. |
| Import records | Which evidence rows an automatic import wrote, so Undo can restore the prior state | App-generated | Low sensitivity. |
| Mac bridge pairing | The bridge's user-visible name, its public key (SPKI), key fingerprint, last accepted sequence number and snapshot time, collector health text | From the Mac's file, after the user compared its code | A public key is not a secret. No credential of any kind. |
| Bridge window links | Which bridge-reported window updates which Demeter window | User-confirmed or auto-linked | Low sensitivity. |

**Not stored, ever:** credentials of any kind, provider emails/org IDs, screenshots or images (the Screenshot Inbox reads each image once in memory and keeps only parsed values), recognised screenshot text, contacts, location, device identifiers used for tracking, network logs.

### Reading new screenshots, and automatic updates (inbox and bridge in the code)

- **Screenshot Inbox** is opt-in, with a disclosure before the system folder picker. Access is a
  Storage Access Framework grant to the single folder the user picks (read-only, persisted). No
  storage, media, or photo permission is requested. Only images modified after the moment the
  inbox was enabled are considered. OCR runs on-device with the bundled ML Kit model.
- **Automatic updates (Mac bridge)**: a helper on the user's Mac writes one signed JSON file into the
  user's own cloud folder, or into a phone folder over USB. The user grants read access to that file or
  folder in the system picker. The phone verifies an ECDSA P-256 signature against a key the user pinned
  by comparing a code; unsigned, unpaired, replayed, or future-dated snapshots are rejected. The file
  carries the tools' names, percentages, window lengths, reset and read times, plan labels, each tool's
  status, and the Mac's name and public key. It is not encrypted, and it stays in the user's cloud until
  they delete it.
- **Background work** uses plain JobScheduler (a persisted periodic job and a content-trigger job
  on new images). WorkManager is deliberately not used because it merges network-state and
  foreground-service permissions into the manifest.

## 2. Storage locations

| Store | Name | Contents |
|---|---|---|
| Room database | `demeter.db` | Accounts, usage snapshots, reminder rules, reminder schedules, audit events |
| SharedPreferences | `"demeter"` | Lightweight settings/flags (onboarding, hide in recent apps, email address, reading new screenshots, automatic updates) |

- Both live in the app's private internal storage (`/data/data/com.demeter.app/`). No external/shared storage is used.
- No data in `BuildConfig`, resources, or native code. The Android Keystore holds one key, the one that scrambles file ids in the inbox ledger.
- Logging: no data-class contents (nicknames, usage values, pasted text, notification content) in logcat or any persisted log. Audit events live only in Room.

## 3. Notifications and lock screen

- Local notifications only (no FCM — no network).
- A reminder names the tool, what was left and when it resets. With *Read new screenshots* on, an update notification names the tool and its new numbers, with Undo, and another says when a picture needs a look.
- Notifications are `VISIBILITY_PRIVATE` with a general public version. Android shows that version ("Demeter reminder. Unlock to view details.") only when the phone is set to hide sensitive notifications on the lock screen; otherwise the full text shows there.
- Never include anything credential-like or cost detail in notification content (nothing of the sort is stored, but this is a contract for future fields).
- Respect user-modified channel sound/vibration/visibility settings. The two channels are named for what they do: *Reminders* and *Updates from screenshots*.
- Notification content is composed at post time from Room data and is not persisted anywhere except the audit event's reason/timing fields.

## 4. Backup / extraction posture

- `android:allowBackup="false"` in the manifest.
- `android:dataExtractionRules` (API 31+) and `android:fullBackupContent` (legacy) both exclude everything — belt and suspenders, covers cloud backup and device-to-device transfer.
- Consequence to document in-app and in support docs: uninstall or device loss = data loss. This is intentional; there is no recovery path in v1.
- Test: backup extraction rules verified per release (adb backup/restore and D2D simulation).

## 5. Permission inventory

| Permission | Why | When requested |
|---|---|---|
| `POST_NOTIFICATIONS` | Show reminders, and the Undo that comes with each automatic screenshot update | Contextually, when the user sets a reminder or turns on *Read new screenshots* — never at first launch |
| `RECEIVE_BOOT_COMPLETED` | Re-register inexact alarms/reminders after reboot, and keep the persisted capture job | Install-time (normal permission, no prompt) |

- **Removed/absent:** `INTERNET` (removed for v1 — verify absence in merged-manifest diff each release), `ACCESS_NETWORK_STATE`, exact-alarm permissions (`SCHEDULE_EXACT_ALARM`/`USE_EXACT_ALARM` — reminders are inexact by design), all storage/media/location/contacts permissions.
- Release gate: merged-manifest permission audit must show exactly the two permissions above.
- Exported components: the launcher activity (with the image share target) and the Quick Settings
  tile service, which is bound only by the system through `BIND_QUICK_SETTINGS_TILE`. AndroidX adds
  one more, its profile installer, which needs `DUMP` (the system and adb). The job service
  (`BIND_JOB_SERVICE`), widget provider, and Demeter's own receivers are not exported.

## 6. What would change if cloud ever ships

None of this applies to v1. If a cloud/sync/email feature is ever built, it is a separate, explicitly opt-in mode, and at minimum:

- **Manifest:** `INTERNET` returns; the "no network" claims in PRIVACY_POLICY.md, the Play listing, and the Data safety form must all be rewritten *before* release.
- **Consent:** cloud sync and any email delivery are separately consented flows; local-only mode keeps working without login (PRD 21.7).
- **Data minimization:** collect the minimum account metadata required; publish a retention schedule; provide in-app export, in-app cloud-account deletion, and a web deletion route (Play requirement).
- **Deletion semantics:** account deletion must revoke device tokens, cancel pending email jobs, delete cloud snapshots and email destinations, and record only a non-identifying deletion audit event.
- **Notifications:** any remote (FCM) payloads must be data-minimal; render sensitive content in-app after authorization, not in the push payload.
- **Still prohibited regardless:** collecting provider credentials (passwords/API keys) in any store — Room, DataStore, SharedPreferences, Keystore, native code, resources, or build config. This rule survives any architecture change.
- **Backups:** re-evaluate the backup posture (some cloud designs make backup exclusion unnecessary; others make it more important).
- **New review gates:** Data safety form remap, retention schedule publication, deletion-flow tests, and a fresh security review of every new network surface.

## 7. Play Data safety mapping (v1)

- Data collected: **none** (user-entered data is stored on-device only and never transmitted; per Play's definitions, on-device-only data that never leaves the device is not "collected").
- Data shared: **none**. The Mac's file is written by the user's own Mac and carried by their cloud app; Demeter only reads it.
- Security practices: data is not encrypted in transit (no transit exists); users can request deletion via in-app delete-all and uninstall.
- Keep the release evidence package per PRD section 22: manifest diff, permission list, Data safety mapping, SDK inventory (should list zero third-party data SDKs), target API, 16 KB page-size report.
