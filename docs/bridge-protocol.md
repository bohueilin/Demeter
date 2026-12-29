# Demeter Bridge protocol v1

The contract between `demeter-bridge` (a read-only collector on the owner's Mac) and the
Demeter apps for Android and iPhone. Demeter has no network permission, so the app and the bridge never talk to
each other: the bridge writes two small files, and a **carrier** puts them in a folder the phone
can read. The carrier is `adb push`, over USB or, if the owner turns on Wireless debugging, their
own Wi-Fi; or a folder the owner chooses, normally one in their own iCloud Drive or Google Drive.
Both can be used at once. The files are signed, not encrypted: whoever can open the folder can read
the percentages, reset times, plan name and the Mac's name.

Design rationale: [`docs/plans/2026-11-28-automatic-capture-design.md`](plans/2026-11-28-automatic-capture-design.md) §6.

## Folder

With adb, the phone folder is `Documents/DemeterBridge/` in shared storage
(`/sdcard/Documents/DemeterBridge/` over adb). The user grants Demeter read access to it once
through the system folder picker. In a cloud drive the folder is `Demeter`; the person picks the
folder (iPhone) or `demeter-bridge.json` itself (Android) once. Either folder holds two files:

| File | Written when | Purpose |
|---|---|---|
| `demeter-bridge-pairing.json` | `demeter-bridge setup` / `pair` | Announces the bridge's public key, for apps that do not read `pairing` below |
| `demeter-bridge.json` | every successful `demeter-bridge run` | The latest signed snapshot. Enough on its own to pair and to update |

The adb carrier replaces files atomically: write `<name>.tmp`, then rename over `<name>`. The folder
carrier overwrites the same file **in place** and never renames, because a cloud app can treat a
rename as a new file, and the phone would lose the one it was given. A phone can therefore see a
half-written file: it fails to parse or to verify, changes nothing, and is read again later. A file's
modified time means nothing; only the signed content dates a number.

## Keys and fingerprint

- Algorithm: ECDSA on NIST P-256 with SHA-256 (`SHA256withECDSA` on Android).
- The private key lives only on the Mac, mode 0600; it is never copied anywhere.
- `public_key` is the SubjectPublicKeyInfo DER encoding, base64 (standard alphabet, padded).
  For P-256 it is 91 bytes.
- `key_id` = the first 16 bytes of SHA-256(SPKI DER), as 32 lowercase hex characters.
- **Fingerprint** ("code" in texts for people) = `key_id` upper-cased in groups of four separated by
  spaces, e.g. `7F3A 91C2 0B4D 88E1 5A2C 9D03 E6F7 1B28`. The Mac prints it; the phone shows
  it; the user confirms they match. That confirmation is the trust anchor.

## Pairing file

```json
{
  "format": "demeter.bridge.pairing/1",
  "bridge_id": "b5c0d7a2-3f1e-4c9a-9e7b-1d2c3b4a5f60",
  "name": "Mac mini",
  "public_key": "<base64 SPKI DER>",
  "key_id": "7f3a91c20b4d88e15a2c9d03e6f71b28",
  "created_at": 1795900000
}
```

The phone recomputes `key_id` from `public_key` and rejects the file if they differ. A
pairing file is only ever a *proposal*: nothing is trusted until the user confirms the
fingerprint in Demeter. Once paired, a different key for the same `bridge_id` requires the
user to re-pair; envelopes signed by an unpaired key are ignored. One key maps to exactly one
pairing: a pairing file whose key is already pinned (for example a copy with a new
`bridge_id`) is never offered, so a Mac set up again with its key kept but a new `bridge_id`
must be unpaired and paired again.

## Snapshot envelope

```json
{
  "format": "demeter.bridge/1",
  "key_id": "7f3a91c20b4d88e15a2c9d03e6f71b28",
  "payload": "<base64 of the exact UTF-8 bytes of the payload JSON>",
  "sig": "<base64 DER-encoded ECDSA signature over those same bytes>",
  "pairing": { "format": "demeter.bridge.pairing/1", "…": "exactly the pairing file's object" }
}
```

`pairing` is **not signed** and is absent in files from older bridges; older apps ignore it. It is the
same *proposal* as the pairing file, checked by the same rules, and earns no trust until the person has
confirmed the fingerprint. For a phone already paired it changes nothing.

The signature covers the **decoded payload bytes**, so no JSON canonicalisation is needed.
The signature is ASN.1 DER (X9.62), at most 72 bytes (shorter when r or s has a leading zero byte) — not raw r‖s. Verifiers must not enforce a length.

### Payload

```json
{
  "v": 1,
  "bridge_id": "b5c0d7a2-3f1e-4c9a-9e7b-1d2c3b4a5f60",
  "seq": 412,
  "issued_at": 1795901100,
  "windows": [
    {
      "provider": "OPENAI",
      "collector": "codex",
      "limit_id": "codex",
      "window_minutes": 10080,
      "used_percent": 17.0,
      "resets_at": 1795925248,
      "observed_at": 1795901073,
      "plan": "prolite",
      "feed": "codex-app-server",
      "feed_basis": "documented"
    }
  ],
  "collectors": [
    { "id": "codex", "status": "ok", "detail": null },
    { "id": "claude", "status": "unavailable", "detail": "No usage report for this login." }
  ]
}
```

| Field | Type | Rules |
|---|---|---|
| `v` | int | Must be `1`. |
| `bridge_id` | string | Must equal the paired bridge's id. |
| `seq` | int | Strictly increasing per bridge, persisted on the Mac. The phone rejects `seq` ≤ the last accepted. |
| `issued_at` | int, epoch seconds | The phone rejects envelopes more than 24 h in the future. |
| `windows[]` | array | May be empty (every collector failed). |
| `provider` | string | A Demeter `Provider` enum name: `OPENAI`, `ANTHROPIC`, `GOOGLE`, `PERPLEXITY`, `MUSE`. |
| `collector` | string | `codex`, `codex-rollout`, `claude`, `antigravity` (Gemini models in Google's Antigravity CLI — a separate quota from the Gemini app). |
| `limit_id` | string | The vendor's bucket id (`codex`, `codex_other`, …); `"default"` when the vendor has none. |
| `window_minutes` | int or null | Window length. Classify by this, never by slot position. |
| `used_percent` | number or null | Percent **used**, 0–100. Vendors can report > 100; the bridge clamps to 0–100. Null when unknown. |
| `resets_at` | int or null | Epoch **seconds** of the next reset. Null when the vendor gave none. |
| `observed_at` | int, epoch seconds | When the vendor value was read. A reading can be sent again in later snapshots, always with this original time. Becomes the evidence's observation time on the phone. |
| `plan` | string or null | Vendor plan label, informational only. |
| `feed` | string | `codex-app-server`, `codex-rollout`, `claude-usage-report`, `antigravity-usage`. |
| `feed_basis` | string | `documented` or `observed` (first-party but undocumented). |
| `collectors[]` | array | Health of every enabled collector: `status` ∈ `ok`, `unavailable`, `error`; `detail` is one plain-language sentence or null. |

**Window key** (stable identity used for linking on the phone):
`<provider>/<collector-family>/<limit_id>/<window_minutes or "none">`, where the collector
family is `codex` for both `codex` and `codex-rollout`, so a fallback read updates the same
window.

### Units and normalisation (the bridge does this, not the phone)

| Vendor feed | Vendor unit | Normalised |
|---|---|---|
| Codex app-server | `usedPercent` integer, `windowDurationMins`, `resetsAt` epoch s | as-is |
| Codex rollout | `used_percent` float (may exceed 100), `window_minutes`, `resets_at` epoch s | clamp |
| Claude usage report | `percent` used, ISO 8601 `resets_at`; `scope.model.display_name` names a scoped limit | ISO → epoch s; length from `kind`, else `group` |
| Antigravity `/usage` | `remaining_fraction` 0–1, ISO 8601 `reset_time` | used = 100 × (1 − fraction); an unused window's reset is always "one window from now", so it is sent as null |

### How often each tool is asked

Every tool at 5:00, 11:00, 17:00 and 23:00 by the Mac's clock, or at the first run after that. The job runs
every 15 minutes, so a missed hour is caught up, and a failed ask is tried again after an hour. In between, and when an ask
fails, the last windows are sent again unchanged. A report that says it is a last-known or cached one
is not used, because its real time is unknown. So `issued_at` is not when a number was read.

## Phone acceptance rules (in order)

1. `format` is `demeter.bridge/1`; `key_id` belongs to a paired bridge.
2. The signature verifies against that bridge's pinned public key.
3. The payload parses; `v == 1`; `bridge_id` matches the pairing.
4. `seq` > last accepted `seq`; `issued_at` ≤ now + 24 h.
5. Each window: unknown `provider` values and malformed numbers are skipped individually,
   never failing the whole envelope.

Rejected envelopes change no evidence, no trust and no `seq`. Each is recorded once in the audit
log in plain language, and the phone shows the latest refusal on the pairing ("Last file
ignored: …") so a broken bridge never looks healthy.

## What a bridge must never do

- Read, store, or forward a provider credential, token, cookie, or `auth.json`.
- Call a private or undocumented provider endpoint, or send a prompt.
- Put anything in the payload beyond the fields above (no email, no hostname beyond the
  user-visible `name` in the pairing object, no prompts, no file paths).
