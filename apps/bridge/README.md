# Mac helper for Demeter

A small, read-only helper for your Mac (its files are named *Demeter Bridge*). It is optional: Demeter works
without it. Every 15 minutes it reads your Codex usage limits
(and, if you ask, Claude Code's), signs a small snapshot with a key that never leaves the Mac,
and puts it in a folder on your phone. Demeter checks the signature and updates your numbers. The
phone app still has no internet permission. The bridge never talks to it over a network.

Contract: [`docs/bridge-protocol.md`](../../docs/bridge-protocol.md). Design:
[`docs/plans/2026-11-28-automatic-capture-design.md`](../../docs/plans/2026-11-28-automatic-capture-design.md) §6.

## What it reads

| Collector | Source | Basis |
|---|---|---|
| `codex` | `codex app-server`, JSON-RPC `account/rateLimits/read` (sandbox read-only, no approvals) | documented |
| `codex-rollout` | Only if that read fails: the last rate-limit line in Codex's newest session log (`~/.codex/sessions/**/rollout-*.jsonl`) | first-party, undocumented |
| `antigravity` | Only with `--enable-antigravity`, at most hourly: `agy --print /usage --output-format json` (uses no tokens) | documented |
| `claude` | Only with `--enable-claude`, at most hourly: `claude -p /usage --output-format stream-json` with hooks off and no session saved | documented, experimental |

For each window it sends percent used (0–100), the reset time, the window length, when the
value was read, and the plan name. If Claude Code returns no usage report (it needs
a claude.ai subscription login), the snapshot says so ("Claude Code returned no usage report
for this login.") and does not guess a number.

## What it never does

- Read `auth.json`, tokens, cookies or the Keychain, or keep any provider credential.
- Send a prompt, start a model turn, or call a private or undocumented provider endpoint.
- Put anything in the snapshot beyond the protocol fields: no email, no file paths, no
  prompts, and no machine name apart from the one you choose with `--name` (that one goes
  only in the pairing file).
- Send anything over the network. The adb carrier is a USB or Wi-Fi debugging connection
  that you set up yourself.

## Requirements

macOS with `/usr/bin/python3` (3.9) and `/usr/bin/openssl`, both built in. It uses no other
packages. The Codex CLI is needed for Codex numbers. For the default carrier you need Android
platform-tools (`adb`) and the phone connected with USB debugging allowed.

## Install

```sh
/usr/bin/python3 apps/bridge/demeter_bridge.py setup
```

This creates the signing key (`key.pem`, mode 0600) and a bridge id, writes the config, and
installs the LaunchAgent `com.demeter.bridge`, which runs at minutes 0, 15, 30 and 45 and
catches up after sleep. It then delivers the pairing file and prints the fingerprint:

```
    Fingerprint  7F3A 91C2 0B4D 88E1 5A2C 9D03 E6F7 1B28
```

On the phone, open Demeter → **Settings → Mac helper**, choose the
`DemeterBridge` folder, and check that it shows exactly this fingerprint. Matching
fingerprints are what make the phone trust the Mac. If the phone wasn't connected during
setup, the pairing file goes out on the next run that reaches it.

Options:

| Option | Meaning |
|---|---|
| `--name "Studio Mac"` | Name shown on the phone (default: this Mac's name) |
| `--device SERIAL` | Which phone to use (`adb devices`). Once set, snapshots go only to that phone; while it is unplugged nothing is sent, even if another phone is connected |
| `--carrier folder --folder PATH` | Write into a folder (for example one a sync app mirrors to the phone) instead of using adb |
| `--enable-claude` | Also read Claude Code's usage report, at most hourly. Needs a claude.ai subscription login |
| `--enable-antigravity` | Also read the Gemini models' limits from the Antigravity CLI (`agy`), at most hourly. This is Antigravity's quota, not the Gemini app's. Sign in with `agy` first; if it is ever signed out the bridge stops asking until you run setup again. Needs Demeter 2.1.0 on the phone |
| `--no-launchagent` | Don't schedule runs; you run `run` yourself |
| `--rekey` | Replace the signing key (the phone must pair again) |

Running `setup` again replaces the config with the options you give. It keeps the key, the
sequence number and the name (unless you pass `--name`), and it refreshes the copy of the
script that the LaunchAgent runs. That copy
lives in `~/Library/Application Support/DemeterBridge/` because macOS stops background jobs
from reading scripts under `~/Documents`. After you update the repo, run `setup` again.

With adb, the files land in `/sdcard/Documents/DemeterBridge/` as
`demeter-bridge-pairing.json` and `demeter-bridge.json`. Each is written to a `.tmp` name first
and then renamed. With `--device`, the same phone is also reached over Wi-Fi when its *Wireless debugging* is on
(Developer options) and it shares a network with the Mac; the bridge checks the serial number
before sending. Android turns Wireless debugging off after a restart. When no phone is reachable, the run is logged and exits 0. Nothing is
queued, because the next run sends a fresh snapshot anyway. When picking a phone on its own,
the bridge skips emulators.

## Verify

```sh
/usr/bin/python3 apps/bridge/demeter_bridge.py status
```

`status` shows the paired name, the fingerprint, the schedule, the last run and delivery,
each collector's health, and the windows in the last snapshot, each with when it was read (a
window whose reset has passed says so rather than showing a reset time). The log is
`~/Library/Logs/DemeterBridge/bridge.log` and stays under 1 MB. To send a snapshot right
away, use `run`. To re-send the pairing file and print the fingerprint again, use `pair`.

## Uninstall

```sh
/usr/bin/python3 apps/bridge/demeter_bridge.py uninstall          # keeps the key: re-installing needs no re-pair
/usr/bin/python3 apps/bridge/demeter_bridge.py uninstall --purge  # also deletes key, state and log
```

## Files

| Path | Holds |
|---|---|
| `~/Library/Application Support/DemeterBridge/key.pem` | Private signing key (0600); never copied anywhere |
| `…/config.json` | Name, carrier, device or folder, tool paths, Claude on/off |
| `…/state.json` | Bridge id, the last sequence number, the last run and delivery |
| `…/outbox/` | The last pairing file and snapshot, as delivered |
| `~/Library/LaunchAgents/com.demeter.bridge.plist` | The schedule |
| `~/Library/Logs/DemeterBridge/bridge.log` | One line per run |

`--home DIR` keeps all of these, except the LaunchAgent, in `DIR`. The tests use it.

## Tests

```sh
/usr/bin/python3 -m unittest discover -s apps/bridge/tests -v
DEMETER_BRIDGE_LIVE=1 /usr/bin/python3 -m unittest discover -s apps/bridge/tests  # also reads this Mac's real Codex limits
```

The tests run against stand-ins for `codex`, `claude` and `adb` in `tests/fakes/`. They never
touch the real LaunchAgent. `tests/fixtures/test-only-*.pem` are **test-only keys** and are never
used at runtime. `tests/make_vectors.py` signs `tests/fixtures/bridge-vectors.json` with them.
The Android `BridgeProtocolTest` reads that same file, so both ends of the protocol are checked
against the same signed bytes.
