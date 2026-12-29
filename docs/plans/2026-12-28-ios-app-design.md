# Demeter for iPhone

Same story as Android 2.3 (`2026-12-24-simple-redesign-design.md`): one red card says which tool to use
next, the other tools follow in order, and three steps bring in a number. Native iPhone look: SwiftUI,
system navigation, Dynamic Type, VoiceOver, light and dark. iOS 18 or later. No packages from others, no
network code, no account.

## What an iPhone does differently

| Android | iPhone | Why |
|---|---|---|
| Reads new screenshots in a folder by itself | Share a screenshot to Demeter; or a Shortcut (Back Tap, Action button) that takes the screenshot and hands it over | iOS lets no app watch for screenshots in the background |
| Choose screenshots | System photo picker | No photo permission needed |
| ML Kit reads the picture | Apple Vision, on the phone | Built in |
| Mac helper over USB | iCloud Drive instead | See `2026-12-28-automatic-updates-design.md` |
| Inexact alarms | Local notifications | iOS delivers on time, at most 64 waiting |
| Quick Settings tile | None | No equivalent that is worth a control |
| Real provider logos | Lettered badges | App Review guideline 5.2 on other companies' marks; the owner can switch later |

## Parts (`apps/ios`)

- `DemeterCore/`: Swift package, Foundation only. Models, reading usage text, ranking, reminders, words, the store.
  Ported from the Kotlin code with its tests, so both apps read a page the same way.
- `Demeter/`: the app. Vision reader, notifications, screens, App Intent.
- `DemeterWidget/`: home screen (small, medium) and lock screen widget.
- `DemeterShare/`: share extension. Reads the picture, saves, and says what it saved.
- `Demeter.xcodeproj`: written by hand with synchronized folders, so new files need no project edits.

The app, widget and share extension use one JSON file in the App Group `group.com.demeter.app`, written
atomically under a file lock. Pictures are never stored.

## Rules carried over

Bright red only for "use next". Most left against the soonest reset first. Perplexity last, never suggested.
Only upcoming resets. Every number shows its age, and none is invented. Unsure means ask. Undo for each import.
"Usually doesn't carry over", never "you will lose it". Demeter never reads its own pages as a usage page.
