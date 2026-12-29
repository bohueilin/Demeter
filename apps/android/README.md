# Demeter — Android app

Local-first Android app that shows which AI tool to use next, before what's left in it resets.
It covers ChatGPT, Claude, Gemini, Muse and Perplexity. Built per `Demeter_PRD_Android_Pixel_10_Pro_XL_v2.1.md` +
`Demeter_PRD_v2.2_Design_Revision_Addendum.md` (external design review incorporated).

## What it covers

- Onboarding with zero permission prompts; local-first (no account, no cloud).
- Five tools, up to 3 accounts each.
- Numbers come from screenshots (on-device OCR), typing, pasted text, or the person's Mac. If Demeter
  isn't sure, it asks before saving; everything can be corrected.
- Append-only evidence history in Room; corrections never rewrite history.
- Today: one red card with the tool to use next, the others as rows in the same order, each number
  with its age. Perplexity is always last and never suggested.
- Unknown limits show the reset countdown — never an invented percentage.
- Reminder rules per window: lead times {48,24,12,8,4,2,1}h, two-control model
  (evidence policy: current-only vs last-known + separate unknown-remaining opt-in),
  thresholds, quiet hours (22:00–07:00) with a 15-min-before-reset floor.
- Two reminder intents: allowance reminders (current data) vs check-usage reminders
  (stale/unknown data) — with a live preview in the editor.
- Real scheduling: one-shot inexact `AlarmManager` + delivery-time re-evaluation from
  Room (staleness can only suppress, never wrongly fire), contextual two-beat
  `POST_NOTIFICATIONS` ask, boot/update/time-change reconciliation, notification
  tag-reuse (retries update instead of duplicating).
- Plain-language audit trail: delivered (on time / delayed by Android), suppressed
  (with reason), blocked, repaired.
- Example tools for an instant look.
- A home screen widget and a Quick Settings tile.

## Deliberately not built

Anything that needs the internet: cloud sync, automatic email, signing in.

## Deviations from the v1 plan

- Two Gradle modules (`:app`, `:domain` pure JVM) instead of the slim 8-module graph.
- Manual DI (AppContainer) instead of Hilt; SharedPreferences instead of Proto DataStore.
- compileSdk/targetSdk 36 (not 37); strings not yet externalized; simplified fit
  heuristics (adaptive grid) instead of the full candidate/measurement engine.

## Build & run

```bash
export JAVA_HOME=$(/opt/homebrew/bin/brew --prefix openjdk@21)/libexec/openjdk.jdk/Contents/Home
./gradlew :domain:test          # pure reminder-policy + dashboard-policy tests
./gradlew :app:assembleDebug    # APK at app/build/outputs/apk/debug/
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

To look around: *See the full example* → tap a bell and pick a day → allow notifications →
Settings → *Send a test reminder* → Settings → *History*.
