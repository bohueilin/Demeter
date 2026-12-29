# Demeter for Mac: one-page design

**Status:** proposal, waiting for the owner's approval. Nothing here is built yet, except the first step below.

## Why
Today, automatic updates need Terminal: download a ZIP, paste a command, read a code. Most testers will stop
there. It also hides problems: on the night of December 28 the Mac could not save to Google Drive for eight
hours, and nothing on the screen said so.

Part of the cause was that macOS refuses a cloud folder to a nameless background program without asking.
An app with a name gets a proper question. The helper now runs inside a tiny `Demeter.app` for that reason.
The Mac app finishes that step.

## What the person does
1. Download Demeter, drag it to Applications, open it.
2. Tick the tools to read. Only tools found on this Mac are listed.
3. Choose **iPhone (iCloud Drive)** or **Android (Google Drive)**. macOS asks once; choose Allow.
4. Compare the code with the one on the phone. Done. It opens by itself when the Mac starts.

## What it looks like
A menu bar icon and one small menu. No main window, no charts.

```
 ChatGPT & Codex      64% left    read 5 min ago
 Claude               20% left    read 40 min ago
 Antigravity          Signed out             [Fix]
 ------------------------------------------------
 Phone file saved to Google Drive, 5 min ago
 Check now
 Settings…     Quit
```

- The icon changes only when the phone has stopped getting numbers.
- Each problem is one plain line with one button.
- Settings: which tools, which cloud folder, the code, open at login.

## Rules
1. Never ask for a password, the Keychain or browser cookies. Say so on the first screen.
2. Never ask for Full Disk Access. Only the one cloud folder.
3. No server, no account, no tracking. The phone file keeps its format, so both phone apps work unchanged.
4. Antigravity is off until the person turns it on, with one sentence about Google's rules.
5. Existing users keep their key, so no phone has to pair again.

## How to build it
| Option | Good | Bad |
|---|---|---|
| **A. New app in Swift (recommended)** | Small, nothing else to install. Can share the file-checking code with the iPhone app. | The helper's 1,300 lines of Python must be rewritten. Its 73 tests say what must stay the same. |
| B. Swift menu around today's Python | Fastest | Every user must first install Apple's developer tools. |
| C. No Mac app; suggest an existing free one | No work | [CodexBar](https://github.com/steipete/CodexBar) already shows these limits on a Mac, but does not write Demeter's phone file. |

The Python helper stays for people who use the USB cable. The Mac App Store is not an option: its rules
don't let an app start other tools such as Codex and Claude Code.

## Order of work
1. Read the tools and write the signed file. Check that both phone apps accept it.
2. Menu, first-use steps, problem lines, open at login.
3. Run it on the owner's Mac for three days beside the overnight phone test.
4. Sign it, have Apple check it (notarize), and test it on a Mac that never had Demeter.

Steps 1 to 3 need no paid account. Step 4 needs the $99 a year Apple Developer Program. Without it, macOS
warns people and makes them approve the app in System Settings.

## Done when
- Someone who has never used Terminal gets numbers on their phone in under five minutes.
- Three nights without the cable, with a restart, and every morning the phone's numbers are recent.
- With Google Drive closed or a tool signed out, the menu says so within 30 minutes.

## Decisions for the owner
1. Build option A?
2. Pay the $99 before testers get the Mac app, or let testers approve it by hand? Recommended: pay first; the
   iPhone app needs the same account.
