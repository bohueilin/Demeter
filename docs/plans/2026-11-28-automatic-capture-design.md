# Automatic capture — design (2026-11-28)

**Goal.** Stop hand-feeding Demeter. Reset timers — and remaining capacity where a legitimate
source exists — should arrive on their own, across five subscriptions: Claude (Max), ChatGPT/Codex,
Gemini (Google AI Pro), Meta Muse, and Perplexity Pro.

**Status.** Proposal. Facts below were researched on 2026-11-28 in five lanes, each re-checked by an
independent fact-checker against primary sources (109 findings: 86 confirmed, 20 corrected in
detail, 1 unverifiable, 2 not re-checked). Items still needing an on-device or in-terminal test
are marked **[spike]**.

**Decisions and results recorded the same day** (owner answers; see §10):

- **Muse is the free tier** of muse.ai, not a paid plan and not Muse Code → Inbox-only, lowest priority.
- **Personal use first, Google Play later if it earns it.** Everything is built from documented,
  permissionless Android mechanisms so nothing must be removed for Play; the two personal-only
  pieces are named in §10.
- **Update 2026-12-23: S1 is now positive, and Gemini models have a feed.** The Mac's Claude Code
  login is now `claude.ai` / `max`, and `claude -p "/usage"` returns the all-models and Fable weeks.
  Google's Antigravity CLI reports its Gemini-model limits with `agy --print /usage
  --output-format json`; that quota is Antigravity's, reported by third parties to be separate from
  the Gemini app's, which still has no feed. In the first three weeks 47 of 2,115 snapshots reached
  the phone over USB, so the helper now also delivers over Wireless debugging. What follows on S1 is
  the original finding.
- **Spike S1 is negative as the Mac is configured today.** In the owner's own Terminal,
  `claude auth status` reports `authMethod: oauth_token` with no subscription type, and
  `claude -p "/usage"` returned only session-cost text — no `usage_report`. Anthropic documents
  that credentials without the `user:profile` scope get no report. Claude's remaining percentage
  therefore comes from the Screenshot Inbox unless a terminal re-login changes this (§10).
  Claude's *weekly reset timer* is unaffected: it comes from Part A.

---

## 1. The honest answer

No provider offers a consumer-plan usage API, widget, or reset notification. So "automatic" cannot
mean one mechanism for five subscriptions. It means three mechanisms, each doing what is actually
possible:

| | Mechanism | Makes automatic | New permissions |
|---|---|---|---|
| **A** | **Reset Schedule Engine** — reset times become a recurring schedule, not a one-shot fact | Weekly reset timers that renew themselves every cycle | none |
| **B** | **Demeter Bridge** — a small read-only collector on the Mac | Exact reset times *and* remaining % for Codex and Claude | none on the phone |
| **C** | **Inbox** — Demeter watches folders you grant it | "Take a screenshot" is the entire workflow for app-only providers; also how Bridge data arrives | none (folder grant) |

Demeter keeps **no INTERNET permission**, holds **no provider credential**, and calls **no private
endpoint**. Every technique below was chosen because it survives those three rules.

### Outcome per subscription

| Subscription | Reset timer | Remaining % | Source |
|---|---|---|---|
| **ChatGPT / Codex** | Automatic, exact | Automatic | Bridge — OpenAI's documented `codex app-server` RPC |
| **Claude (Max)** | Weekly: automatic forever after one anchor (Part A). 5-hour: one screenshot | One screenshot (S1 negative today; Bridge only if a terminal re-login unlocks the report) | Part A + Inbox |
| **Gemini app** | One screenshot per cycle; weekly projection once the cadence is learned | One screenshot | Inbox — no sanctioned feed exists |
| **Meta Muse (free)** | One screenshot per cycle; weekly projection once learned (date only) | One screenshot | Inbox |
| **Perplexity Pro** | Mostly nothing to capture — its quotas are rolling with no reset time | "Computer" weekly bar only | Inbox |

---

## 2. What the research established

### 2.1 Sanctioned machine-readable sources (the whole list)

- **Codex — documented, pollable.** `codex app-server` exposes JSON-RPC `account/rateLimits/read`
  (and an `account/rateLimits/updated` notification): `usedPercent`, `windowDurationMins`,
  `resetsAt` (Unix seconds), per limit bucket. Verified live on this Mac (0.44 s round trip).
  Codex also writes the same snapshot into every `token_count` event of
  `~/.codex/sessions/**/rollout-*.jsonl(.zst)` — first-party but undocumented, useful as fallback.
- **Claude Code — documented, two feeds.**
  1. The statusline command's stdin JSON carries `rate_limits.five_hour` / `seven_day` with
     `used_percentage` and `resets_at` (epoch seconds), since v2.1.80. It only fires in the
     **terminal** CLI — not in the Desktop app's Code tab, where the last 21 days of sessions on
     this Mac actually ran (128 desktop sessions vs 6 terminal).
  2. `claude -p "/usage" --output-format stream-json` can return a structured `usage_report`
     (experimental): session, weekly, and model-scoped weekly rows with ISO reset times. It needs
     a claude.ai login carrying the `user:profile` scope. **S1 result: not available** on this
     Mac as configured — confirmed in the owner's own Terminal, not only in the research harness.
- **Muse Code (CLI) — documented** (`muse serve` → `usage/read`), but not applicable: the owner
  uses the muse.ai free tier, not Muse Code.
- **Nothing else.** Gemini CLI stopped serving Google AI Pro accounts on 2026-06-18. The consumer
  Gemini app, muse.ai, and Perplexity expose usage only in their own UI.

### 2.2 What is off the table, and why

| Technique | Why not |
|---|---|
| Calling `api.anthropic.com/api/oauth/usage` with the CLI's token | Undocumented; Anthropic's legal page bars third parties from collecting or intermediating subscription credentials |
| Calling ChatGPT / Gemini / Perplexity / Meta private web endpoints with cookies | All four terms prohibit automated extraction; account suspensions over third-party tool logins were reported for Google in 2026 |
| In-app provider sign-in or WebView | Needs INTERNET and a credential on the phone — the two things Demeter refuses |
| AccessibilityService reading other apps | Play reserves the accessibility-tool category for disability aids; Android 17 Advanced Protection, when on, limits the API to those tools; already rejected in addendum §8.2 |
| `READ_MEDIA_IMAGES` to watch screenshots | Play's Photo and Video Permissions policy limits it to gallery-type apps |
| Default-assistant role, MediaProjection, notification listener | Displaces Gemini / needs consent every session / providers post no usable notifications |
| Computing Codex resets | OpenAI: read the next refresh time, do not calculate it — resets are server-mutable |

### 2.3 Reset cadence — the fact the Schedule Engine stands on

| Window | Cadence | Basis |
|---|---|---|
| Claude weekly (all-models and Fable) | **Fixed per-account weekday and time**; next = anchor + n × 7 d. Manual "Reset for free" refills usage without moving the anchor | Vendor-documented |
| Claude 5-hour | Starts at first message; no window while idle | Vendor-documented |
| Codex 5-hour / weekly | Starts on use; global resets and reset credits replace the schedule | Vendor-documented |
| Gemini 5-hour / weekly | Anchors undocumented; app shows an absolute reset date and time | One community observation |
| Muse weekly | Appears to be anchor + 7 d per account; date only, no time | Community reports |
| Perplexity Deep Research | Rolling recovery, **no reset date exists** | Vendor-documented |
| Perplexity Computer weekly | Starts at first use after the previous window | Vendor-documented |

Rules changed repeatedly in 2026 (OpenAI removed and restored the Plus 5-hour window; weekly
anchors were re-issued). A stored anchor therefore needs provenance and must correct itself.

### 2.4 The gap in today's code

`DashboardPolicy.usageAxis` returns `RESET_PASSED` once `resetAt` is in the past, and
`ReminderPolicy.desiredTriggers` returns nothing. Even a perfectly regular weekly reset dies each
cycle until new evidence is entered. `SourceType.BRIDGE` already exists; `Provider` has no entry
for Perplexity or Meta.

---

## 3. Architecture

```
 Mac                                                  Pixel (Demeter: no INTERNET)
 ┌──────────────────────────────┐                     ┌─────────────────────────────────────┐
 │ demeter-bridge (LaunchAgent) │                     │  INBOX  (folders you granted)       │
 │                              │   signed file       │  ┌───────────────┐ ┌──────────────┐ │
 │  codex app-server RPC ──┐    │  ───────────────▶   │  │ Bridge folder │ │ Screenshots  │ │
 │  claude -p "/usage"  ───┼─▶ normalize ─▶ sign      │  └───────┬───────┘ └──────┬───────┘ │
 │  (statusline tee)    ───┘    │   carrier:          │   verify signature   on-device OCR   │
 │                              │   adb push /        │   + replay check     + classify      │
 │  read-only · no tokens held  │   synced folder     │          └────────┬────────┘         │
 └──────────────────────────────┘                     │        append-only evidence (Room)   │
                                                      │                   │                  │
                                                      │   RESET SCHEDULE ENGINE (pure domain)│
                                                      │   observed ─▶ projected cycles       │
                                                      │                   │                  │
                                                      │   dashboard · reminders · audit log  │
                                                      └─────────────────────────────────────┘
```

Evidence stays append-only. Projection is computed at read time and never written back as evidence.

---

## 4. Part A — Reset Schedule Engine

Pure `:domain` code, testable against a fake clock like the existing policies.

**Cadence, per window**

```kotlin
sealed interface ResetCadence {
    data class FixedAnchor(val period: Duration) : ResetCadence   // next = anchor + n·period
    data class StartsOnUse(val period: Duration) : ResetCadence   // unknowable until used
    data object RollingNoReset : ResetCadence                     // no reset time exists
    data object Unknown : ResetCadence                            // today's behaviour
}
enum class CadenceBasis { VENDOR_DOCUMENTED, LEARNED, ASSUMED }
```

Defaults come from a provider registry (§2.3); `LEARNED` is assigned only after two observed
resets agree.

**Projection.** `CyclePolicy.current(window, cadence, now)` returns the cycle the user is in:

- Reset still ahead → unchanged; basis `OBSERVED`.
- Reset passed, `FixedAnchor` → next reset = anchor + n × period; basis `PROJECTED(n)`;
  capacity becomes **"not observed this cycle"** — the old percentage is never carried over.
- Reset passed, `StartsOnUse` → "Window ended — a new one starts when you next use it"; no countdown.
- `RollingNoReset` → no timer at all; the card says so.

**Presentation.** A projected cycle reuses the accepted unknown-limit card: countdown is the
primary metric, the ring is track-only, and the reset line reads
`Resets Tue 11:00 AM · projected from Nov 24`. No number is invented.

**Reminders.** `ReminderPolicy` plans triggers against the projected reset, so rules renew every
cycle. A projected cycle may only produce the existing `CHECK_USAGE` intent ("Weekly window resets
in 1 day — open Demeter to update what remains"), never `ALLOWANCE`.

**Self-correction.** When new evidence arrives, compare its reset time with the projection. A
difference beyond 10 minutes re-anchors and writes a plain-language audit event ("Claude weekly
reset moved to Wed 9:00 AM"). Two consecutive misses downgrade the cadence to `Unknown` and
projection stops.

---

## 5. Part C — Inbox (on the phone)

One mechanism, two uses: the user grants a folder with `ACTION_OPEN_DOCUMENT_TREE`; Demeter keeps
the persisted grant and scans it. A Storage Access Framework client needs no system permission —
including INTERNET — so the merged manifest is unchanged.

**Scanning.** On app open; a `ContentObserver` while the process is alive; and a plain
`JobScheduler` periodic job (15-minute floor). Not WorkManager: its manifest merges
`ACCESS_NETWORK_STATE` and `FOREGROUND_SERVICE`, which this app deliberately lacks.

**Screenshot Inbox** — grant `Pictures/Screenshots` **[spike S2]**

1. New image → on-device OCR (`OcrReader`) → `UsageScreenParser`.
2. Not a recognised usage screen → ignored; nothing is stored except a "seen" ledger entry
   (document id + modified time).
3. Recognised, and provider + window identity match unambiguously, and every field parsed →
   evidence is recorded automatically with `SourceType.SCREENSHOT`, `ConfirmationState.UNREVIEWED`,
   and **`observedAt` = when the screenshot was taken**, not when it was scanned. A notification
   offers Undo: `Gemini updated from your screenshot · Weekly 91% left · resets Thu 10:18 AM`.
4. Anything ambiguous → a review queue, never a silent guess.

Opt-in, off by default, with one sentence of disclosure: *Demeter looks at each new screenshot on
this device to see whether it is a usage screen. It cannot send anything anywhere, and keeps
nothing from other screenshots.*

Entry points that shorten the loop: an "Open usage page" action per account
(`claude.ai/settings/usage`, `chatgpt.com/codex/settings/usage`, `gemini.google.com/usage`) and a
Quick Settings tile that opens the stalest one **[spike S4]**. The workflow becomes: tile →
screenshot → done.

**Bridge Inbox** — grant a folder a carrier writes into (e.g. `Documents/Demeter`)

Verify signature → reject replays → map windows to accounts → record `SourceType.BRIDGE` evidence
with `observedAt` taken from the snapshot. The first time a bridge window appears, the user links
it to an account once (ambiguous matches prompt, per Decision 7).

**Background limits to design around.** Standby buckets can stretch the 15-minute job to hours for
a rarely opened app, and app hibernation stops jobs entirely after months unused. Enabling Inbox
therefore asks the user to turn off "Pause app activity if unused", and the dashboard always shows
evidence age — a late pickup is visible, never silent.

---

## 6. Part B — Demeter Bridge (on the Mac)

A small CLI in `apps/bridge/`, run by a LaunchAgent on `StartCalendarInterval` (missed runs fire
on wake; `StartInterval` and `WatchPaths` do not behave reliably on a sleeping laptop).

**Collectors — strictly read-only**

| Collector | Feed | Notes |
|---|---|---|
| `codex` | `codex -s read-only -a never app-server` → `initialize` → `account/rateLimits/read` | Send **no params** (the installed CLI rejects any); never set `supportsLunaReserve`; classify windows by `windowDurationMins`, never by slot; tolerate nulls and values above 100 |
| `codex` fallback | newest rollout file's last `token_count.rate_limits` | Marked first-party-observed, not documented |
| `claude` (optional) | `claude -p "/usage" --output-format stream-json` → `usage_report` | **Not available today** (S1 negative). If a re-login enables it: at most hourly, run with `--settings '{"disableAllHooks":true}' --no-session-persistence` — a bare invocation fires all three of the owner's SessionStart hooks, one of which starts a background sync |
| `claude` passive | statusline tee, or the snapshot file claude-hud ≥ 0.1.0 can write | Only fires in terminal sessions, which this owner rarely uses |

No collector exists for the Gemini app, muse.ai, or Perplexity: no sanctioned feed, so none is
built. The bridge never reads a Keychain token, cookie, or `auth.json`, and never sends a prompt.

Codex is therefore the Bridge's one proven feed. That is still worth building: it is the only
subscription whose reset time cannot be projected, and the only one fully automatic end to end.

**Envelope v1** — a few hundred bytes, sanitized (no tokens, emails, or prompts)

```json
{ "v": 1, "bridge_id": "mbp-7f3a", "seq": 412, "issued_at": 1795901100,
  "windows": [
    { "key": "openai.codex/codex/10080", "used_percent": 17.0, "window_minutes": 10080,
      "resets_at": 1795925248, "observed_at": 1795901073,
      "feed": "codex-app-server", "feed_basis": "documented", "plan": "prolite" } ],
  "sig": "<ECDSA P-256 / SHA-256, DER, base64>" }
```

Vendors disagree on units and polarity (percent used vs fraction remaining; epoch seconds vs
milliseconds vs ISO strings). The bridge normalizes to *percent used, epoch seconds, minutes*; the
phone converts to "remaining" for display.

**Trust.** ECDSA P-256 as the addendum's Decision 8 already requires. `demeter-bridge pair` writes
a pairing file and prints a fingerprint; the phone shows the same fingerprint and the user
confirms the match once. Replay protection is a monotonic `seq`. Verification of a Mac-made
signature was confirmed on the JVM; Android's Conscrypt needs an instrumented test **[spike S3]**.

**Carriers — every one delivers a file into the Bridge folder**

1. **`adb push`** — works today on this setup (platform-tools installed, Pixel already paired);
   USB or Wi-Fi debugging. Personal, developer-grade.
2. **Synced folder** — Syncthing-Fork (robust, but changed maintainers in 2025) or a Google Drive
   single-file grant (behaviour of background reads unverified **[spike S5]**).
3. **UnifiedPush through ntfy** — real push into an INTERNET-less app; payload end-to-end
   encrypted; costs an exported receiver and `WAKE_LOCK`. Only if polling latency proves annoying.

Rejected: Bluetooth LE (heavy on both ends), Calendar as a channel (off-label on Play, latency
unknown), a companion app with INTERNET (narrows the promise to "the main app has none"), LAN
sockets (need INTERNET, plus `ACCESS_LOCAL_NETWORK` on Android 17).

---

## 7. Code changes by module

- **`:domain`** — `Provider` gains `PERPLEXITY` and `META`; `ResetCadence`, `CadenceBasis`,
  `CyclePolicy`; `ReminderPolicy` plans against projected resets; tests for rollover, re-anchoring,
  downgrade, and out-of-band resets.
- **`:app` data** — Room migration: `window_cadence`, `inbox_grant`, `inbox_ledger`,
  `bridge_pairing`, `bridge_window_link`.
- **`:app` platform** — `InboxScanner` (JobService), `EnvelopeVerifier`, parser fixtures for real
  Gemini / Muse / Perplexity usage screens (percent *used* vs *left*; date-only and weekday-only
  reset formats).
- **`:app` UI** — Settings → "Automatic capture"; "projected" and "Bridge" labels on cards; review
  queue; bridge health on the existing connection-health axis.
- **`apps/bridge/`** — collectors, envelope, signer, carriers, LaunchAgent plist.
- **Docs** — README, PRIVACY, SECURITY, Play data-safety mapping (still no network); an addendum
  entry recording these decisions; the CI merged-manifest permission check carried over from §8.1.

---

## 8. Delivery order

| Phase | Content | Done when |
|---|---|---|
| **0 — Spikes** (about a day) | ~~S1 `claude -p "/usage"`~~ done: negative · S2 tree grant on Screenshots + background listing on the Pixel · S3 Conscrypt verifies a Mac signature · S4 usage deep links open the native screens · S5 Drive provider freshness · real usage screenshots from Claude, Gemini, Muse, Perplexity | Each spike has a yes/no answer written down |
| **1 — Schedule Engine** | Part A, plus the two new providers | A Claude weekly window renews itself across a simulated month with correct labels and reminders |
| **2 — Inbox** | Part C, Screenshot Inbox first | A screenshot of a Gemini usage screen updates the card with no further taps |
| **3 — Bridge** | Part B with the `adb push` carrier | Codex reset time and percentage appear on the phone with nobody touching either device |
| **4 — Hardening** | Second carrier, bridge health, schema-drift reporting, docs | A week of unattended running with an explained audit log |

Phase 1 is worth shipping alone: it removes the weekly re-entry for every provider with a fixed cadence.

---

## 9. Never

- Present a projected value as observed, or carry a percentage across a reset.
- Hold, read, or forward a provider credential, token, or cookie — on either device.
- Call a private or undocumented provider endpoint, or scrape a provider page.
- Add INTERNET (or a library that merges it) to the main app.
- Send a message, start a session, or redeem a reset on the user's behalf.
- Assume every provider has a 5-hour and a weekly window with a knowable reset.

---

## 10. Decisions and remaining questions

**Decided (2026-11-28)**

1. **Muse** is the muse.ai free tier. Meta publishes no limit size and no reset rule for it; it is
   supported through the Inbox only and built last.
2. **Distribution: personal first, Play later.** Two pieces are personal-only and must be replaced
   or reviewed before a Play release:
   - the `adb push` carrier (needs Developer options) → a consumer carrier from §6;
   - the Screenshot Inbox → a Play policy read, since a folder grant used this way has no precedent.
   Both sit behind feature flags so a Play build can ship without them. A Play release also needs
   developer registration under Android's 2026–27 verification rules.
3. **Claude usage report (S1): negative.** Observed in the owner's Terminal on Claude Code 2.1.325:
   `authMethod: oauth_token`, no `subscriptionType`, and no `usage_report` in the stream. No
   environment override exists in the shell profiles or Claude settings; the stored credential
   itself lacks subscription details even though the account is Max.

**Still open**

4. **Would a terminal re-login unlock the Claude report?** Optional, two minutes: run
   `claude /login`, choose the subscription account, then repeat the two S1 commands. Expected if
   it works: `authMethod: claude.ai` plus a `subscriptionType`. Untested, including whether it
   interacts with the Desktop app's sign-in — the design does not depend on it.
5. **Gemini and Muse weekly anchors** are undocumented; projection for them stays `LEARNED` at best.
6. **Codex contract stability.** The RPC is documented but carries no versioning promise; three
   Codex versions coexist on this Mac. The bridge must parse leniently and report drift.
