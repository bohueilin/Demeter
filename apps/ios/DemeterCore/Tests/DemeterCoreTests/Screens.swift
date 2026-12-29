@testable import DemeterCore

func line(_ text: String, _ cx: Double, _ cy: Double) -> OcrLine {
    OcrLine(text, left: cx - 60, top: cy - 20, right: cx + 60, bottom: cy + 20)
}

/// OCR layouts shared by the parser, classifier and importer tests. Claude, ChatGPT and Gemini
/// replay real screens; Perplexity, Muse and the UK-locale Gemini screen are built from each
/// app's own wording; the look-alikes at the end must never import.
enum Screens {
    // Claude "Usage": two columns, each row's label (left) pairs with a "% used" (right), a reset
    // line beneath, and a status bar / section header that must be ignored.
    static let claude = [
        line("6:01 W X", 200, 65),               // status bar — ignored
        line("Usage", 450, 197),                 // title — ignored
        line("Current session", 220, 345),
        line("84% used", 780, 345),
        line("Resets in 58 min", 160, 434),
        line("Weekly limits", 150, 531),         // section header — ignored
        line("All models", 180, 628),
        line("24% used", 780, 628),
        line("Resets Tue 10:59 AM", 200, 717),
        line("Fable only", 150, 830),
        line("0% used", 780, 830),
        line("You haven't used Fable yet", 240, 920)
    ]

    // ChatGPT screen where the weekly limit shows its OWN reset ("Resets Jul 21, 2026 3:50 PM").
    static let chatgptWithWeeklyReset = [
        line("11:01", 200, 65),
        line("Usage Limits", 200, 810),
        line("Weekly usage limit", 250, 1140),
        line("99% remaining", 760, 1140),
        line("Resets Jul 21, 2026 3:50 PM", 260, 1226),
        line("Usage limit resets", 220, 1350),
        line("Full reset", 130, 1450),
        line("Expires 8/11", 150, 1491),
        line("Full reset", 130, 1567),
        line("Expires 8/12", 150, 1628)
    ]

    // ChatGPT usage screen: one "Weekly usage limit % remaining" + a resets list.
    static let chatgpt = [
        line("7:23 X", 200, 65),                  // status bar — ignored
        line("Usage Limits", 200, 810),           // section title
        line("Track usage within plan limits", 250, 855),
        line("Usage", 120, 990),                  // title — ignored
        line("Weekly usage limit", 250, 1165),
        line("100% remaining", 760, 1165),        // "% remaining", not "used"
        line("Usage limit resets", 220, 1335),
        line("Full reset", 130, 1435),
        line("Expires 8/11", 150, 1476),
        line("Full reset", 130, 1552),
        line("Expires 8/12", 150, 1613)
    ]

    // Real OCR often merges the label and value into ONE line for a wide row.
    static let chatgptCombined = [
        line("7:23 X", 200, 65),
        line("Usage Limits", 200, 810),
        line("Weekly usage limit 100% remaining", 450, 1165),   // label + value on one line
        line("Usage limit resets", 220, 1335),
        line("Full reset", 130, 1435),
        line("Expires 8/11", 150, 1476),
        line("Full reset", 130, 1552),
        line("Expires 8/12", 150, 1613)
    ]

    // Gemini "Usage limits" screen: "Current usage 11% used / Resets at 11:24 PM" and
    // "Weekly limit 9% used / Resets July 26 at 5:24 PM". Note the singular "Weekly limit" label.
    static let gemini = [
        line("10:03", 150, 65),
        line("Usage limits", 200, 300),      // header (ends in "limits") — dropped
        line("PRO", 430, 300),
        line("Updated just now", 180, 520),
        line("Current usage", 200, 620),
        line("11% used", 780, 620),
        line("Resets at 11:24 PM", 190, 700),
        line("Weekly limit", 150, 810),
        line("9% used", 780, 825),
        line("Resets July 26 at 5:24 PM", 215, 875),
        line("Get 5x more usage with AI Ultra", 280, 990),
        line("$99.99/month", 145, 1035)
    ]

    // Gemini in a UK locale, from the app's strings "%d%% used", "Resets at %s",
    // "Resets %s at %s" and "Updated %d min ago": 24-hour clock, day-first dates.
    static let geminiUk = [
        line("19:02", 150, 65),
        line("Usage limits", 200, 300),
        line("Updated 3 min ago", 190, 420),
        line("Current usage", 200, 520),
        line("40% used", 780, 520),
        line("Resets at 23:30", 190, 600),
        line("Weekly limit", 150, 710),
        line("12% used", 780, 710),
        line("Resets 27 Aug at 10:18", 215, 790)
    ]

    // Perplexity's Usage page: the Computer weekly bar, reported as percent LEFT.
    static let perplexity = [
        line("9:41", 150, 65),
        line("Usage", 200, 200),
        line("Included in Pro", 220, 320),
        line("Computer", 170, 430),
        line("Weekly limit", 190, 520),
        line("63% left", 800, 520),
        line("Resets Thursday at 3:00 PM", 260, 600)
    ]

    // Muse's usage rows as described: nothing on them names the app, and the reset has no time.
    static let museUnbranded = [
        line("9:41", 150, 65),
        line("Usage", 200, 200),
        line("Weekly limit", 190, 320),
        line("37% used", 800, 320),
        line("Weekly limit resets on October 31", 330, 400)
    ]

    // The same rows inside Muse, which names itself and offers extra tokens.
    static let muse = museUnbranded + [
        line("Muse", 120, 140),
        line("Additional tokens", 220, 520)
    ]

    // A usage screen with nothing that says whose it is.
    static let unbrandedWeekly = [
        line("Weekly limit", 190, 320),
        line("40% used", 800, 320),
        line("Resets Fri 9:00 AM", 230, 400)
    ]

    static let battery = [
        line("10:03", 150, 65),
        line("84%", 980, 65),
        line("Battery", 200, 250),
        line("84%", 200, 400),
        line("About 1 day left", 260, 470),
        line("Battery usage", 220, 650),
        line("Charging optimization", 260, 950),
        line("Limit to 80%", 220, 1010)
    ]

    static let storage = [
        line("10:03", 150, 65),
        line("Storage", 200, 250),
        line("62% used", 200, 400),
        line("159 GB of 256 GB", 260, 470),
        line("Apps", 150, 620),
        line("48 GB", 900, 620),
        line("Free up space", 230, 900)
    ]

    static let chatBubble = [
        line("10:03", 150, 65),
        line("Alex", 300, 180),
        line("50% off sale resets Monday", 400, 600),
        line("Want to go?", 300, 680),
        line("Message", 300, 1900)
    ]

    static let shopping = [
        line("10:03", 150, 65),
        line("Wireless Earbuds Pro", 300, 400),
        line("$49.99", 150, 480),
        line("Save 40%", 300, 480),
        line("Limited time deal", 220, 540),
        line("Only 3 left in stock", 240, 600),
        line("Add to cart", 300, 800)
    ]

    static let statusBarOnly = [
        line("10:03", 150, 65),
        line("5G", 850, 65),
        line("84%", 980, 65)
    ]

    // Demeter's own pages, as the page lays them out.
    private static let demeterToday = [
        line("Demeter", 150, 220),
        line("Use Claude next", 400, 420),
        line("72% left", 250, 600),
        line("Screenshot 27 min ago", 820, 620),
        line("Resets Sat, in 2 days", 300, 770),
        line("That's about 35% a day until then.", 330, 825),
        line("Open Claude", 540, 957),
        line("After that", 130, 1325),
        line("ChatGPT", 320, 1440),
        line("55% left", 815, 1447),
        line("Resets Mon, in 4 days", 390, 1500),
        line("27 min ago", 820, 1505),
        line("Update my numbers", 540, 2247)
    ]

    private static let demeterTool = [
        line("Claude", 300, 220),
        line("Weekly limit", 380, 455),
        line("72% left", 250, 600),
        line("Resets Sat, in 2 days", 300, 770),
        line("Dec 26, 2026 9:11 AM", 290, 820),
        line("From your Mac 25 min ago. Tap to correct it.", 420, 940),
        line("Other limits", 180, 1260),
        line("5-hour limit", 200, 1365),
        line("64% left", 830, 1390),
        line("Resets in 2h 59m", 220, 1420)
    ]

    // Review lists the very numbers Demeter wasn't sure about.
    private static let demeterReview = [
        line("Is this right?", 300, 220),
        line("Claude", 340, 400),
        line("This looks like Claude, but Demeter isn't sure.", 500, 520),
        line("Current session", 230, 620),
        line("16% left, resets in 58 min", 300, 665),
        line("All models", 200, 730),
        line("76% left, resets tomorrow, 10:59 AM", 380, 775),
        line("Don't save", 700, 900),
        line("Save", 920, 900)
    ]

    private static let demeterTypeIn = [
        line("All models", 300, 220),
        line("Copy what Claude's usage page says.", 400, 370),
        line("24 %", 200, 630),
        line("used", 480, 620),
        line("left", 640, 620),
        line("Used up", 190, 760),
        line("It doesn't say", 480, 760),
        line("So 76% left.", 200, 840),
        line("Resets tomorrow, 10:59 AM", 330, 1150)
    ]

    // The notification shade, and the page that previews the same words.
    private static let demeterReminder = [
        line("Claude: 72% left · resets Sat, in 2 days", 500, 900),
        line("Weekly limit, checked 25 min ago. Use it before it resets.", 520, 950)
    ]

    // A reminder with an old number names the limit as its page does.
    private static let demeterOldReminder = [
        line("Claude (All models) resets Sat, in 2 days", 500, 900),
        line("You had 72% left 2 days ago. Take a new screenshot", 520, 950),
        line("to see what is left now.", 300, 990)
    ]

    // The reminder's own page, its last lines half hidden by a small preview of another picture.
    private static let demeterReminderPage = [
        line("Reminders", 200, 260),
        line("When it resets", 550, 500),
        line("Only if at least this much is left", 400, 860),
        line("Any amount", 230, 970),
        line("1%", 440, 970),
        line("50%", 940, 970),
        line("Remind me anyway", 380, 1520),
        line("l models) resets tomorrow, 9:44 AM", 560, 1820),
        line("4% left 8h 2m ago. Take a new screenshot to", 620, 1870)
    ]

    // In large text a notification is cut before it says when the number was checked.
    private static let demeterReminderCut = [
        line("ChatGPT: 55% left · resets in 23h 59m", 500, 900),
        line("Weekly usage limit, c…", 520, 950)
    ]

    private static let demeterHistory = [
        line("History", 200, 260),
        line("Updated from your screenshot: Current session 64%", 500, 400),
        line("left · All models 72% left · Fable only 100% left.", 500, 450),
        line("3 min ago", 200, 500),
        line("Reminder sent on time, 1 day before the reset.", 480, 600)
    ]

    private static let demeterHistoryPasted = [
        line("Updated from text you pasted: Weekly limit 72% left.", 500, 400),
        line("3 min ago", 200, 450)
    ]

    private static let demeterHistoryUndone = [
        line("Update undone: Weekly limit 72% left.", 500, 400),
        line("3 min ago", 200, 450)
    ]

    // Today without a red card, and a picture waiting for a look, each cropped to a number.
    private static let demeterCalmCards = [
        "Nothing to suggest", "Everything is used up", "Every tool with a number is used up. Add Gemini's",
        "Add a reset time", "Next reset: Perplexity", "Date unknown, added 3 min ago",
    ].map { [line($0, 300, 300), line("Weekly limit", 200, 400), line("60% left", 800, 400), line("Resets Thu, in 2 days", 250, 450)] }

    // Today cropped to its top card, with Perplexity's row under it.
    private static let demeterNothing = [
        line("Nothing to suggest", 300, 300),
        line("Claude is back first: Thu, in 3 days.", 400, 360),
        line("Perplexity", 340, 500),
        line("95% left", 940, 500),
        line("Resets Jan 6, in 9 days", 370, 545)
    ]

    private static let demeterTryAnother = [
        line("Try Gemini", 300, 300),
        line("There is nothing else to suggest. Add Gemini's", 400, 360),
        line("number to see what's left.", 400, 400)
    ] + demeterNothing.dropFirst(2)

    private static let demeterFullReset = [
        line("ChatGPT: 40% left · expires in 23h 59m", 500, 900),
        line("Full reset · Jan 6, che…", 520, 950),
        line("Weekly usage limit", 520, 1000)
    ]

    private static let demeterUpdated = [
        line("Claude updated", 300, 900),
        line("Checked just now: Weekly limit 72% left", 500, 950)
    ]

    // A home screen with the widget on it.
    private static let demeterWidget = [
        line("9:41", 150, 65),
        line("Use Work next", 170, 300),
        line("+2 more", 800, 300),
        line("Work", 200, 350),
        line("42% left", 800, 350),
        line("Resets Tue 11:00 AM", 290, 390),
        line("checked 9:14 AM", 780, 390),
        line("Personal", 220, 450),
        line("Needs a new number", 300, 490)
    ]

    // A narrow widget: the title is cut short and the nickname is the app's name.
    private static let demeterWidgetTitleCut = [
        line("Use Cla…", 120, 300),
        line("Claude", 200, 350),
        line("42% left", 800, 350),
        line("Resets Tue 11:00 AM", 290, 390),
        line("checked 9:14 AM", 780, 390)
    ]

    // The widget's one-line row, age before the figure, with no title in the picture at all.
    private static let demeterWidgetCompact = [
        line("ChatGPT", 150, 350),
        line("checked Nov 24 · 42% left", 700, 350)
    ]

    /// Everything of Demeter's that shows usage numbers, whole or cropped.
    static let demeterOwn = [
        demeterToday, Array(demeterToday[1..<7]), demeterTool, demeterReview, demeterTypeIn,
        demeterReminder, demeterOldReminder, demeterReminderPage, demeterReminderCut, demeterHistory,
        demeterHistoryPasted, demeterHistoryUndone, demeterUpdated,
        demeterWidget, demeterWidgetTitleCut, demeterWidgetCompact,
        demeterNothing, demeterTryAnother, demeterFullReset
    ] + demeterCalmCards

    // Codex's usage page (chatgpt.com/codex/settings/usage): a 5-hour window above the weekly one.
    static let codex = [
        line("2:00", 150, 65),
        line("Codex", 200, 200),
        line("Usage", 200, 260),
        line("5 hour usage limit", 230, 400),
        line("62% remaining", 780, 400),
        line("Resets 3:50 PM", 190, 470),
        line("Weekly usage limit", 230, 600),
        line("88% remaining", 780, 600),
        line("Resets Dec 3, 2026 9:00 AM", 270, 670)
    ]

    // Another app's usage page listing Claude models: model names don't say whose page it is.
    static let resellerUsage = [
        line("Premium requests", 220, 300),
        line("40% used", 800, 300),
        line("Resets Dec 1 at 12:00 AM", 260, 380),
        line("Models", 150, 500),
        line("Claude Sonnet 4.5", 220, 560),
        line("Claude Opus 4.5", 220, 620)
    ]

    // A Claude chat where the user quotes their limits: a sentence, not a usage row.
    static let claudeChat = [
        line("Claude", 300, 120),
        line("Opus 4.5", 300, 170),
        line("My Max plan shows Current session 84% used,", 500, 600),
        line("resets in 58 min. Should I switch?", 480, 650),
        line("Reply to Claude...", 300, 1900)
    ]
}

