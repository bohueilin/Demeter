<p align="center">
  <img src="docs/demeter-hero.png" alt="Demeter — intelligent stewardship of your AI resources" width="100%">
</p>

<h1 align="center">Demeter</h1>

<p align="center"><strong>Use it before it resets.</strong></p>

<p align="center">
  You pay for a few AI tools. Each one gives you an amount to use, and it resets on a schedule.<br>
  Demeter is a small Android helper that shows <b>which one to use next</b>.
</p>

<p align="center">
  <img alt="platform" src="https://img.shields.io/badge/platform-Android-3DDC84?logo=android&logoColor=white">
  <img alt="minSdk" src="https://img.shields.io/badge/minSdk-29-3DDC84">
  <img alt="language" src="https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white">
  <img alt="ui" src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4">
  <img alt="network" src="https://img.shields.io/badge/network-none-brightgreen">
  <img alt="tests" src="https://img.shields.io/badge/tests-310%20passing-brightgreen">
</p>

---

## How to use it

1. **Open a tool's usage page.** Demeter has the link for ChatGPT, Claude, Gemini, Muse and Perplexity.
2. **Take a screenshot and choose it in Demeter.** It reads what's left and when it resets, on your phone.
3. **Use the one in red.** It has the most left for how soon it resets.

<p align="center">
  <img src="docs/screenshots/today.png" alt="Today: the tool to use next in red, the others below" width="270">
  &nbsp;
  <img src="docs/screenshots/update.png" alt="Update my numbers: three steps" width="270">
  &nbsp;
  <img src="docs/screenshots/reminder.png" alt="Reminders: 3, 2 or 1 day before, or at the reset" width="270">
</p>
<p align="center"><i>Example numbers.</i></p>

### iPhone

An iPhone version is in [`apps/ios`](apps/ios): the same card, list and reminders, written in SwiftUI, with a
widget, a share extension and a Shortcuts action. It is not on the App Store yet. The steps to publish it are in
[`docs/app-store`](docs/app-store/PUBLISHING_GUIDE.md), and the design is in
[the plan](docs/plans/2026-12-28-ios-app-design.md). Everything below is about the Android app.

---

## The idea

In Greek myth, **Demeter** is the goddess of the harvest — she who knows the seasons, tends what
grows, and gathers the yield *before it is lost*. Your AI subscription behaves the same way:
each allowance **resets on a cycle**, and what you don't use before then usually doesn't carry
over.

Demeter (the app) helps you harvest what you're already paying for:

| The myth | In the app |
|---|---|
| **Harvest** | Use your allowance before a reset takes it back |
| **Seasons** | Session · weekly · monthly reset cycles |
| **Stewardship** | Calm, truthful reminders — never nagging, never guessing |
| **Abundance & scarcity** | See exactly what remains, per account |
| **Wisdom** | The app shows *how old* its data is, and never invents a number |

> The defining constraint: **there is no public API for consumer-plan usage.** OpenAI and Anthropic
> don't expose your ChatGPT Plus / Claude Pro-Max allowance to third parties, and scraping their apps
> is against their terms. So Demeter is built around a different promise — *truth over false
> precision.* You supply the numbers; the app is honest about what it knows and how fresh it is.

---

## What it does

- **One answer on top.** The red card is the tool to use next, with what's left, when it resets and
  about how much you can use a day. The others follow in order, one line each. Perplexity is listed
  last and never ranked.
- **Update by screenshot.** Choose one or several pictures, or share them to Demeter. It works out which
  tool each one shows, reads it with **on-device OCR**, and dates the numbers by the picture. If it isn't
  sure, it asks *"Is this right?"*. You can also type the numbers in.
- **Even fewer steps (optional).** Turn on *Read new screenshots* and choose your screenshots folder once.
  From then on, taking the screenshot is enough. Every update can be undone.
- **Honest numbers.** Each one shows its age. After a reset Demeter says *"Needs a new number"* instead of
  guessing. Claude's weekly reset time is fixed, so its reminders keep going from week to week.
- **Reminders.** 3, 2 or 1 day before a reset, or at the reset, from the bell beside each tool. Android may
  deliver them a little late. A reminder can also open a ready-made draft in your mail app.
- **Widget and Quick Settings tile.** What's left on your home screen, and one tap to a usage page.
- **Automatic updates (optional).** A small read-only helper on your Mac sends your Codex, Claude and Antigravity
  limits to your phone a few times a day, through your own cloud folder. See [`apps/bridge`](apps/bridge/README.md).

---

## Privacy is the architecture, not a setting

Demeter's privacy isn't a toggle you trust — it's enforced by what the app **structurally cannot do**:

- **No `INTERNET` permission.** Verified in the merged manifest. Data *cannot* leave the device over
  the network — not by the app, not by any bundled SDK.
- **No accounts, no sign-in, no provider credentials — ever.** The app never asks for your ChatGPT
  or Claude password or an API key. That's a hard product rule, not a default.
- **On-device OCR.** Screenshot recognition uses a **bundled** ML Kit model that ships inside the
  APK — no cloud call, no model download. The image is read once and never stored.
- **Locked down by default.** Backups/device-transfer excluded, notifications show only a general
  line on the lock screen if your phone hides sensitive ones there, and an optional **Hide Demeter in recent apps** setting applies `FLAG_SECURE` (blocks screenshots and
  redacts the app in the recents switcher).
- **Your data, your call.** Everything lives in a local database you can **export** (JSON) or
  **delete** (Settings → Delete all data wipes every tool, number and reminder).
- **Email is a hand-off, not a send.** The optional email reminder builds a `mailto:` draft and lets
  *your* mail app do the sending. Demeter opens no sockets and holds no mail credentials. The honest
  trade-off: **you tap Send** — it can never fire unattended. Truly automatic email would need a
  server or Gmail API access, i.e. network + credentials, which is exactly what this app refuses.
- **Reading new screenshots adds no permission.** Demeter reads only the one folder you pick in Android's own
  folder picker, and each picture once, on your phone.
- **Automatic updates are signed** by your own Mac with a key you pair by comparing a code. The file carries
  which tools you use, percentages, reset times, your plan's name and your Mac's name, and is not encrypted.

The only two permissions the app requests: `POST_NOTIFICATIONS` (asked when you set a reminder
or turn on *Read new screenshots*, whose updates come with an Undo) and `RECEIVE_BOOT_COMPLETED` (to reschedule reminders after a reboot).

---

## How it works

```
Screenshot / paste / manual  ──▶  on-device OCR + parser  ──▶  append-only evidence (Room)
                                                                       │
      use next · what is left · checked when  ◀── Today ◀──────────────┤
                                                                       │
      inexact AlarmManager  ◀── reconciler ◀── reminder policy (pure) ◀─┘
                    │
                    └─▶ receiver re-checks state ─▶ posts (or suppresses) the notification
```

Reminders use **inexact** alarms (no exact-alarm permission, no persistent foreground service), so
Android may deliver them a little late to save battery — the app is upfront that these are *planning
reminders, not alarms*. When an alarm fires, the receiver re-evaluates the latest evidence before
posting, so stale data can only *suppress* a reminder, never fire a wrong one. All of it is derived
from a single source of truth in Room and is idempotently repaired after boot, app update, or a
clock/timezone change.

---

## Architecture & stack

- **Kotlin · Jetpack Compose · Material 3** with a pinned brand palette (status colors stay correct
  regardless of dynamic theming).
- **Pure-JVM `:domain` module** — reminder policy, dashboard policy, and models compile *without*
  Android, so the logic is unit-testable against a fake clock.
- **`:app` module** — Room (append-only evidence, derived reminder state), on-device OCR
  (`OcrReader` + `UsageScreenParser`), platform integration (AlarmManager, notifications, boot
  repair), and the Compose UI. The tests replay real usage screens from the
  supported tools.

```
apps/android/
├── domain/   # pure-JVM: reminder & dashboard policy, models  (no Android deps)
└── app/      # Room, OCR, platform (alarms/notifications), Compose UI
docs/          # privacy policy, security, Google Play data-safety mapping, release checklist
```

---

## Build & run

Requires JDK 17 or newer and the Android SDK (compileSdk 36).

```bash
cd apps/android

# Debug build + install on a connected device/emulator
./gradlew :app:installDebug

# Run the full test suite
./gradlew :domain:test :app:testDebugUnitTest

# Signed release (needs your own keystore + keystore.properties — see below)
./gradlew :app:assembleRelease :app:bundleRelease
```

**Signing:** the release keystore is intentionally **not** in this repository. To build a signed
release, create `apps/android/keystore.properties` (and a keystore it points to) with
`storeFile`, `storePassword`, `keyAlias`, `keyPassword`. Debug builds need none of this.

---

## Where this is heading — the Demeter mythos

> *This section is vision and identity, not a description of shipped features.*

Demeter is meant to feel like it belongs to a **mythology-inspired family of tools** — each named for
a Greek figure whose domain mirrors its role, sharing one cinematic aesthetic (olive / bronze / gold,
Greek geometry over modern system diagrams) so the visual language tells the same story as the
software: *intelligent stewardship, elegant orchestration, and systems that cultivate resources
rather than merely consume them.*

Aspirational directions for the identity and the roadmap:

- **Seasonal releases** — each release themed around a season (Spring → Harvest → Winter),
  symbolizing maturity rather than raw feature count.
- **Consistent visual language** — hero art, a minimalist wheat + network-node emblem, the premium
  app icon, and architecture graphics that render resource pipelines as irrigation canals.
- **A wider pantheon** (ideas, not commitments): Athena (planning & reasoning), Hermes (messaging &
  routing), Hephaestus (build & execution), Hestia (runtime stability), Themis (policy & governance).

Concrete near-term product roadmap for *this* app lives in [`plans/`](plans/) and the
[design addendum](Demeter_PRD_v2.2_Design_Revision_Addendum.md): screenshot-OCR polish, optional
email reminders (which would require opt-in cloud + network, deliberately deferred), and a
user-hosted helper for the org-tier usage APIs that *do* exist.

---

## Disclaimer

Demeter is an **independent** app and is **not affiliated with, endorsed by, or sponsored by OpenAI,
Anthropic, Google, Perplexity, or Meta.** Provider names and logos are used only to identify which service an account
belongs to. Every number in the app **comes from you**: from your screenshots, from what you type in, or
from your own Mac. None is an official balance, and reminders are planning aids, not guarantees.

---

<p align="center"><i>Cultivate what you're paying for. Harvest it before it resets.</i></p>
