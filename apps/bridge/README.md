# Mac helper for Demeter

Set this up once and your numbers in Demeter refresh by themselves a few times a day, while your Mac is
awake. It is optional: Demeter works without it. It covers ChatGPT's Codex limit, Claude, and Gemini's
Antigravity limit. Muse and Perplexity still need a screenshot.

The helper asks the tools you already use on this Mac (Codex, Claude Code, Antigravity) how much you
have left, signs one small file, and saves it in **your own** iCloud Drive or Google Drive. Demeter
on your phone only reads that file. Demeter has no server, and never asks for a password.

## Set it up

You need a Mac, and at least one of Codex, Claude Code or Antigravity (`agy`) installed on it and signed in.

**1. Get the helper.** On your Mac, [download it](https://github.com/bohueilin/Demeter/archive/refs/heads/main.zip) and open the ZIP.
Open Terminal, type `cd ` with a space after it, drag the downloaded folder into the window, and press Return.

**2. Run one line.**

For an iPhone, with iCloud Drive on and the same Apple Account on both:

```sh
/usr/bin/python3 apps/bridge/demeter_bridge.py setup --icloud --enable-claude --enable-antigravity
```

For an Android phone, with [Google Drive for desktop](https://www.google.com/drive/download/) on the Mac
and the same Google account on both:

```sh
/usr/bin/python3 apps/bridge/demeter_bridge.py setup --google-drive --enable-claude --enable-antigravity
```

Leave out `--enable-claude` or `--enable-antigravity` if you don't use that tool. If macOS offers to
install the command line developer tools, accept, then run the line again. If it asks whether Terminal
or Demeter may use files in iCloud Drive or Google Drive, choose **Allow**. If you chose
Don't Allow by mistake, turn it on in System Settings → Privacy & Security → Files & Folders.

It ends by showing a code like this:

```
    Code  7F3A 91C2 0B4D 88E1 5A2C 9D03 E6F7 1B28
```

**3. On the phone,** open Demeter → **Settings → Automatic updates**.

- iPhone: choose the **Demeter** folder in iCloud Drive.
- Android: choose the file **demeter-bridge.json** in the **Demeter** folder of Google Drive (not
  `demeter-bridge-pairing.json`, which is only for older versions of the app).

Check that the phone shows exactly the code on your Mac, and confirm. That is all.

If the Mac can't reach your cloud folder twice in a row, it shows a notice.

### With a USB cable instead (Android)

No cloud folder needed. Install Android platform-tools (`adb`) on the Mac, allow USB debugging on the
phone, connect it, and run:

```sh
/usr/bin/python3 apps/bridge/demeter_bridge.py setup --enable-claude --enable-antigravity
```

On the phone, choose the **DemeterBridge** folder in **Documents**, then compare the code. The numbers
refresh while the phone is connected.

To use both the cable and a cloud folder, add `--carrier adb` to a line from step 2. If one can't be
reached, the other still gets the file.

### If no numbers arrive

These lines work in any Terminal window. The first says what is wrong. The second tries again, with the
choices you made before.

```sh
/usr/bin/python3 ~/Library/Application\ Support/DemeterBridge/demeter_bridge.py status
```

```sh
/usr/bin/python3 ~/Library/Application\ Support/DemeterBridge/demeter_bridge.py setup
```

| `status` says | Do this |
|---|---|
| `macOS blocks it` or `macOS may be asking` | Choose Allow if macOS asks. Otherwise: System Settings → Privacy & Security → Files & Folders, turn it on for Demeter |
| `The folder … is not available` | Open Google Drive on the Mac, or turn iCloud Drive on, then run setup again |
| Antigravity is signed out | Run `agy` in Terminal, sign in, then run setup again |
| Claude Code returned no usage report | Sign in to Claude Code with your Claude subscription, not an API key, then run setup again |
| Delivered, but the phone has nothing new | Check that the cloud app on the Mac is not paused, and open Demeter |

## Who can see the file

The file holds percentages, reset times, the plan name and your Mac's name. It is signed, so nobody can
change a number unnoticed, but it is **not encrypted**: anyone who can open that folder can read it. Don't
share the folder. To send another name instead of your Mac's, add `--name "My Mac"`.

Contract: [`docs/bridge-protocol.md`](../../docs/bridge-protocol.md). Design:
[`docs/plans/2026-11-28-automatic-capture-design.md`](../../docs/plans/2026-11-28-automatic-capture-design.md) §6.

## What it reads

| Collector | Source | Basis |
|---|---|---|
| `codex` | `codex app-server`, JSON-RPC `account/rateLimits/read` (sandbox read-only, no approvals) | documented |
| `codex-rollout` | Only if that read fails: the last rate-limit line in Codex's newest session log (`~/.codex/sessions/**/rollout-*.jsonl`) | first-party, undocumented |
| `antigravity` | Only with `--enable-antigravity`: `agy usage --json`, or `agy --print /usage --output-format json` before version 1.5.22 (uses no tokens) | documented |
| `claude` | Only with `--enable-claude`: `claude -p /usage --output-format stream-json` with hooks off and no session saved | documented, experimental |

Codex is read every 15 minutes. Claude Code is asked every hour, without letting it read your
conversations (its report doesn't need them). Antigravity is asked at most every 8 hours, and again
soon after a reset the helper knows of has passed (never twice within an hour, unless you run setup
again). An ask that fails is tried again after an hour. In between, and when a tool can't answer, the last reading is sent again with the time it was
really read. If a tool says its numbers are only the last known ones, they are not used.

For each window it sends percent used (0–100), the reset time, the window length, when the
value was read, and the plan name. If Claude Code returns no usage report (it needs
a claude.ai subscription login), the snapshot says so ("Claude Code returned no usage report
for this login.") and does not guess a number.

## What it never does

- Read `auth.json`, tokens, cookies or the Keychain, or keep any provider credential.
- Send a prompt, start a model turn, or call a private or undocumented provider endpoint.
- Put anything in the snapshot beyond the protocol fields: no email, no file paths, no
  prompts, and no machine name except the one you see on the phone (this Mac's name, unless you
  give another with `--name`).
- Send its files anywhere but to your phone, or to the folder you chose.

## Details

It runs on macOS's own `/usr/bin/python3` (3.9) and `/usr/bin/openssl`, with no other packages. `setup`
also builds `Demeter.app`, a tiny app that only starts the helper: macOS gives a cloud folder to an app
with a name, not to a nameless background program.

`setup` creates the signing key (`key.pem`, mode 0600) and a bridge id, writes the config, and
installs the LaunchAgent `com.demeter.bridge`, which runs at minutes 0, 15, 30 and 45 and
catches up after sleep. The matching code is what makes the phone trust the Mac.

Options:

| Option | Meaning |
|---|---|
| `--name "Studio Mac"` | Name shown on the phone (default: this Mac's name) |
| `--icloud` | Write into `Demeter` in iCloud Drive |
| `--google-drive` | Write into `Demeter` in Google Drive's My Drive. If there are several accounts, use `--folder` |
| `--folder PATH` | Write into any other folder, for example one a sync app mirrors to the phone |
| `--carrier adb` | Send over USB. This is the default when no folder is given; with a folder, both are used |
| `--device SERIAL` | Which phone to use (`adb devices`). Once set, no other phone is ever sent anything over adb, even while this one is unplugged |
| `--enable-claude` | Also read Claude Code's usage report. Needs a claude.ai subscription login |
| `--enable-antigravity` | Also read the Gemini models' limits from the Antigravity CLI (`agy`). This is Antigravity's quota, not the Gemini app's. Sign in with `agy` first; if it is ever signed out the bridge stops asking until you run setup again. Needs Demeter 2.1.0 on the phone |
| `--no-launchagent` | Don't schedule runs; you run `run` yourself |
| `--rekey` | Replace the signing key (the phone must pair again) |

Running `setup` again without options keeps your choices. With options, those you give replace the
earlier ones, so give them all. Either way it keeps the key, the sequence number and the name
(unless you pass `--name`), and it refreshes the copy of the
script that the LaunchAgent runs. That copy
lives in `~/Library/Application Support/DemeterBridge/` because macOS stops background jobs
from reading scripts under `~/Documents`. After you download a newer helper, run its `setup`.

In a folder, the helper overwrites the same file in place, because a cloud app can treat a renamed
file as a new one, which the phone would not follow.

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

`status` shows the paired name, the code, where the files go, the schedule, the last run and delivery,
each collector's health, and the windows in the last snapshot, each with when it was read (a
window whose reset has passed says so rather than showing a reset time). The log is
`~/Library/Logs/DemeterBridge/bridge.log` and stays under 1 MB. To send a snapshot right
away, use `run`. To re-send the pairing file and print the code again, use `pair`.

## Uninstall

```sh
/usr/bin/python3 apps/bridge/demeter_bridge.py uninstall          # keeps the key: re-installing needs no re-pair
/usr/bin/python3 apps/bridge/demeter_bridge.py uninstall --purge  # also deletes key, state and log
```

Neither removes the `Demeter` folder from your cloud drive; delete it there yourself.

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
