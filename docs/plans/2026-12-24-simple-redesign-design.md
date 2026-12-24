# Demeter 2.3: one answer, five tools, three steps

**Owner's brief:** not Play Store quality yet. Keep it simple, tell the story, and make people
understand how to use it. "I have those AI tools. I have usage coming up. I should be using it soon."

Three designers read the app independently (a first-time user, a simplifier, a storyteller). They
agreed on nearly everything; this is the merged design.

## The story

*You pay for several AI tools. Demeter shows which one to use next, before what you have left resets.*

| Beat | The user thinks | The app shows |
|---|---|---|
| 1 | I have those AI tools | A list: what is left in each |
| 2 | I have usage coming up | When each one resets |
| 3 | I should use it soon | One red card: **Use next** |

One screen answers one question. Plain words. Red fill means "use next" and nothing else.

![How someone new uses it](2026-12-24-flow.png)

![Before and after](2026-12-24-before-after.png)

## What was actually broken

Found by following the app's own instructions on a fresh install:

1. "Open the usage page and take a screenshot" did nothing: reading screenshots is off by default,
   and screenshots taken before turning it on are never looked at.
2. The entry form opened with 50% and 5 hours filled in and Save enabled: one tap stored numbers
   nobody measured. A "3d" chip was stored as an exact clock time.
3. The countdown and the daily pace disagreed: "in 4d" beside "16% a day uses it all" with 81% left.
4. The red card said "use Claude next" while Claude's 5-hour limit was used up for three more hours.
5. Sharing or picking a screenshot used a weaker reader than the screenshots folder: no check of which
   tool the picture shows, and the numbers were dated "now", however old the picture.
6. About one and a half tools fitted on the first screen, and the suggestion appeared three times.

## Screens

**Welcome.** "Use what you have left before it resets", a small example of the red card, one sentence
of why, three steps (open a tool's usage page; take a screenshot; use the one in red). *Get started* ·
*See the full example*. No sign-in, no internet.

**Pick tools.** "Choose your AI tools". Five rows, pick several. No nickname; a name is asked
only for a second account of the same tool. The same screen adds a tool later.

**Update.** The three steps, live: *Open* each tool's page, take a screenshot, *Choose screenshots*
(several at once, no permission needed). Demeter works out which tool each picture shows, then says
what it read, with Undo. If it isn't sure it asks "Is this right?". Shared pictures land here too.
Only after the first success does it offer to read new screenshots by itself.

**Today.** The red card is the first tool, drawn large, never repeated below. The rest are one-line
rows in order: what is left with its age under it, when it resets, a thin bar, the bell. Perplexity
last, under "Tracked, never suggested". The five tools share this one list, so the separate Compare
screen is gone. A tool whose 5-hour limit is used up is skipped, and its row says when it is back.

**Tool.** The limit shown on Today, large; *Update*; the other limits as lines; reminders. Rename,
add a limit, history and delete are in the menu.

**Type it in.** Nothing pre-filled. "How much?" with *used / left*, "When does it reset?" as the page
writes it, "Which limit?". A day without a time is stored as a day. Text copied from the page can be
pasted instead.

**Read new screenshots.** One switch, what it does, what was read this week with Undo. The Mac helper
has its own page, so nobody meets a terminal command by accident.

**Settings.** Short rows, no essays.

## Words

tool (not provider, account) · limit (not window) · number (not evidence, reading) · used up (not
exhausted) · checked 2 days ago (not stale) · needs a new number (not projected) · read new screenshots
(not capture, inbox) · Mac helper (not bridge). Never "healthy": plenty left is what may be lost.

Demeter must never read its own screens as a usage page, so every phrase it shows beside a number is
also a marker in `ScreenClassifier`, with a test.

## Kept as decided before

Bright red suggestion on top; order by most left against the soonest reset; Perplexity last and never
suggested; only upcoming resets; the 3/2/1-day and at-reset bell on every tool; the five logos; the age
of every number; no network, no sign-in.
