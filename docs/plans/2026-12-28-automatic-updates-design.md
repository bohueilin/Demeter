# Automatic updates, without a cable

Goal: once set up, the numbers refresh by themselves a few times a day on Android and iPhone.

## Why this way
No provider offers a phone app a permitted way to read a subscriber's remaining allowance. Signing in
inside Demeter, a hidden web page, or reused cookies and tokens are barred or risky for the person's
account, and would end Demeter's promise of no passwords and no internet access. The providers' own
command line tools do report it (Codex, Claude Code, Antigravity), on the person's own computer.

So: **the Mac helper asks those tools, signs one small file, and writes it into the person's own cloud
folder. The phone reads that file.** The cloud app does the transfer; Demeter gets no network code, no
INTERNET permission, no server, no provider sign-in. Muse and Perplexity stay with screenshots.

## One file
`demeter-bridge.json`, as in `docs/bridge-protocol.md`, plus one new top-level member that is NOT signed:
`"pairing": { …exactly the pairing file's object… }`. Old apps ignore it. With it, one file is enough
to pair and to update. It earns no trust by itself: the person still compares the code shown on the Mac.
Only the signed content dates a number. Never trust the file's own modified time to mean "new", and
never let an unreadable, older or unchanged file replace a number. Files stay unencrypted: percentages,
reset times, plan name and the Mac's name, in the person's own cloud. Say so in the privacy texts.

## Mac helper (`apps/bridge`)
- `setup --icloud` = folder `~/Library/Mobile Documents/com~apple~CloudDocs/Demeter`;
  `setup --google-drive` = `Demeter` in the one `~/Library/CloudStorage/GoogleDrive-*/My Drive` (localised
  names: take the only non-hidden, non-"Shared drives" writable root; if unsure, ask for `--folder`).
  `--folder PATH` stays. A folder can be used together with `--carrier adb`: both are served, and one
  failing does not stop the other. Existing configs keep working unchanged.
- Folder delivery overwrites the same file IN PLACE (open, write, truncate, fsync), never temp + rename:
  a cloud app may treat a rename as a new file, and the phone would lose it.
- (Later: Claude every hour, as hiding its history made an ask take seconds.) Claude and Antigravity are asked at most every 8 hours, and again soon after a known reset has passed
  (never twice within an hour). In between, the last reading is sent with its ORIGINAL read time.
  Output that says it is a last-known/cached reading must not be dated as new. Codex stays as it is.
- Prefer `agy usage --json` when the installed version supports it; else keep today's way.
- Never read token files, cookies or the Keychain. Never send a prompt.

## Android
- "Mac helper" becomes **"Automatic updates"**, in three plain steps: set up your Mac; choose the file
  (`ACTION_OPEN_DOCUMENT`, persisted read grant, works with Google Drive); compare the code. The existing
  DemeterBridge folder (USB) keeps working for people who have it, with no action from them.
- Read on app open, on pull-to-refresh on Today (only when set up), and in the existing maintenance job.
  NO network constraint on any job: without ACCESS_NETWORK_STATE it throws. `ContentResolver.refresh` is a
  hint only. Reading may block: never on the main thread, and bounded in time.
- No database migration. Pairings already stored stay valid.

## iPhone
- New in DemeterCore: read and verify the file (CryptoKit P-256, DER signature, same rules and messages as
  `BridgeProtocol.kt`), pairing and links kept in the existing data file as optional fields (an old file
  must still open). Same placement rules as `BridgeInbox.autoTarget`; where Android would ask, make a new
  limit under that tool, named as the Mac names it. A limit the person removed is not brought back.
- The person picks the iCloud Drive **folder** once (`fileImporter`, folder). Bookmark kept in the app's own
  defaults. Each read: start access, `startDownloadingUbiquitousItem` even if a copy exists, wait a few
  seconds at most for "current", coordinated read off the main actor.
- Read on open, on pull-to-refresh on Today (only when set up), and in a `BGAppRefreshTask` asked for
  about every 6 hours; then reload widgets and reminders. Also an App Intent "Update usage".
- No iCloud entitlement, no network code.

## Words
Page title "Automatic updates". Never promise "every 8 hours" on the phone: "a few times a day, while your
Mac is awake". Always show when a number was READ, not when it arrived. One missed update is not an
alert. After 24 hours without a new file: "No new numbers from your Mac since <day>." plus what to check.
Say which tools it covers (ChatGPT's Codex limit, Claude, Gemini's Antigravity limit) and that Muse and Perplexity still need a
screenshot. "Code", not "fingerprint", in the phones' texts. No jargon: no adb, JSON, CLI, bridge.

## Must be proven on devices before the store texts mention it
Android: three updates in a row through Google Drive in the background, after a restart and overnight.
iPhone: a background read of the iCloud folder on a locked phone.
