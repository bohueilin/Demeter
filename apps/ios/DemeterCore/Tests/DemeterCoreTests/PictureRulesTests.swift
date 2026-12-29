import Foundation
import Testing
@testable import DemeterCore

private let now = at("2026-11-30T17:00:00Z")

/// What is kept while a picture waits, how a picture is dated, and that no picture can crash Demeter.
struct PictureRulesTests {

    // MARK: Only parsed values are kept, never someone's words

    @Test("a sentence beside a reset word is never stored for review")
    func sentencesAreNotStored() throws {
        // A chat that happens to read like a usage screen: "% used" plus the word "resets".
        let chat = [
            line("I'm at 85% used on the card already", 400, 600),
            line("My lawyer says the settlement resets the deadline to Friday", 500, 660),
        ]
        let c = try #require(ScreenImporter.analyze(chat, capturedAt: now, zone: .gmt))
        let stored = "\(ScreenImporter.forReview(c.windows)) \(c.needsReviewBecause ?? "")"
        #expect(!stored.has("lawyer"))
        #expect(!stored.has("settlement"))
    }

    @Test("a row label that is a sentence is dropped and never quoted in the reason")
    func sentenceLabels() throws {
        let c = try #require(ScreenImporter.analyze(Screens.claudeChat, capturedAt: now, zone: .gmt))
        #expect(c.needsReviewBecause == "Some of the text didn't read like a limit.")
        #expect(ScreenImporter.forReview(c.windows).isEmpty)
    }

    @Test("a card or account number beside a percentage is never stored for review")
    func cardNumbers() throws {
        // A short label passes the word count, but a run of digits is someone's number, not a row name.
        let card = [line("Card 4111 1111 1111 1111 85% used", 400, 600), line("Limit resets on the 15th", 500, 660)]
        let c = try #require(ScreenImporter.analyze(card, capturedAt: now, zone: .gmt))
        #expect(!"\(ScreenImporter.forReview(c.windows)) \(c.needsReviewBecause ?? "")".has("4111"))
        let account = UsageScreenParser.parse([line("Acct 1234 567", 190, 320), line("40% used", 800, 320)], now: now, zone: .gmt)
        #expect(ScreenImporter.forReview(account).isEmpty)
    }

    @Test("labels naming a model version or a date are still usage rows")
    func modelVersions() {
        let opus = UsageScreenParser.parse(
            [line("Claude Opus 4.5", 190, 320), line("40% used", 800, 320), line("Resets Fri 9:00 AM", 260, 400)], now: now, zone: .gmt
        )
        #expect(ScreenImporter.forReview(opus).map(\.label) == ["Claude Opus 4.5"])
        // ChatGPT's "Full reset · Aug 11" rows and every real screen's labels survive too.
        for screen in [Screens.chatgpt, Screens.claude, Screens.gemini, Screens.geminiUk, Screens.perplexity] {
            let windows = UsageScreenParser.parse(screen, now: now, zone: .gmt)
            #expect(!windows.isEmpty)
            #expect(ScreenImporter.forReview(windows).map(\.label) == windows.map(\.label))
        }
    }

    @Test("real reset lines and labels are kept for review")
    func resetLines() {
        let kept = ScreenImporter.forReview(UsageScreenParser.parse(Screens.claude, now: now, zone: .gmt))
        #expect(kept.map(\.label) == ["Current session", "All models", "Fable only"])
        #expect(kept.map(\.resetText) == ["Resets in 58 min", "Resets Tue 10:59 AM", "You haven't used Fable yet"])
        let misread = UsageScreenParser.parse(
            [line("Weekly limit", 190, 320), line("40% used", 800, 320), line("Resets Thursday at 3:0O PM", 260, 400)],
            now: now, zone: .gmt
        )
        #expect(ScreenImporter.forReview(misread).single.resetText == "Resets Thursday at 3:0O PM")
    }

    // MARK: When a screenshot was taken

    private let tenAm = at("2026-11-30T18:00:00Z") // 10:00 in Los Angeles

    private func capture(_ name: String, _ modified: Date) -> ScreenImporter.Capture {
        ScreenImporter.capture(name: name, modified: modified, zone: timeZone("America/Los_Angeles"))
    }

    @Test("the time in a screenshot's name dates it, not a later edit")
    func nameDatesIt() {
        #expect(capture("Screenshot_20261130-100000_Claude.png", tenAm + hours(3.5)) == .init(at: tenAm, changedLater: true))
    }

    @Test("a screenshot saved as it was taken is not treated as edited")
    func savedAsTaken() {
        #expect(capture("Screenshot_20261130-100000.png", tenAm + 1.4) == .init(at: tenAm))
        // Other makers' names: "Screenshot_2026-11-30-10-00-00-123_com.android.chrome.jpg".
        #expect(capture("Screenshot_2026-11-30-10-00-00-123_com.x.jpg", tenAm).at == tenAm)
        // Pixel cameras name photos in UTC.
        #expect(capture("PXL_20261130_180000123.jpg", tenAm).at == tenAm)
    }

    @Test("without a possible time in its name a screenshot is dated by its modified time")
    func modifiedTime() {
        #expect(capture("usage.png", tenAm) == .init(at: tenAm))
        #expect(capture("Screenshot_20261340-256199.png", tenAm) == .init(at: tenAm))
    }

    // MARK: No picture can crash Demeter

    @Test("an absurd screen age goes to review instead of crashing")
    func absurdAge() {
        let ancient = Screens.gemini.replacing("Updated just now", with: line("Updated 999999999999 days ago", 180, 520))
        #expect(ScreenImporter.analyze(ancient, capturedAt: now, zone: .gmt)?.needsReviewBecause != nil)
    }

    @Test("an absurd relative reset reads as no reset instead of crashing")
    func absurdReset() {
        let absurd = Screens.claude.replacing("Resets in 58 min", with: line("Resets in 999999999999 days", 160, 434))
        #expect(UsageScreenParser.parse(absurd, now: now, zone: .gmt)[0].reset == nil)
        #expect(ScreenImporter.analyze(absurd, capturedAt: now, zone: .gmt)?.needsReviewBecause != nil)
    }
}

/// Whatever became of the chosen pictures, the person is told in one sentence.
struct PicturesOutcomeTests {
    private func saved(_ name: String, isNew: Bool = false) -> PicturesOutcome.Saved {
        .init(importId: "import-\(name)", accountId: name, name: name, isNew: isNew)
    }

    @Test("saved pictures name their tools")
    func names() {
        #expect(PicturesOutcome(saved: [saved("Claude")]).message == "Claude updated.")
        #expect(PicturesOutcome(saved: [saved("Claude", isNew: true)]).message == "Claude added.")
        #expect(PicturesOutcome(saved: [saved("Claude"), saved("ChatGPT"), saved("Gemini", isNew: true)]).message
            == "Claude, ChatGPT and Gemini updated.")
        // Two pictures of the same tool are still one tool.
        #expect(PicturesOutcome(saved: [saved("Claude"), saved("Claude")]).message == "Claude updated.")
    }

    @Test("pictures that could not be used are never dropped silently")
    func unused() {
        #expect(PicturesOutcome(saved: [saved("Claude")], notUsage: 1).message == "Claude updated. 1 other picture couldn't be used.")
        #expect(PicturesOutcome(saved: [saved("Claude")], tooOld: 1, notUsage: 1).message
            == "Claude updated. 2 other pictures couldn't be used.")
        #expect(PicturesOutcome(alreadyKnown: 2).message == "Demeter already had these numbers.")
        #expect(PicturesOutcome(alreadyKnown: 1, tooOld: 1).message
            == "Demeter already had these numbers. 1 other picture couldn't be used.")
        #expect(PicturesOutcome(tooOld: 1).message == "This picture is too old. Its limits have reset since, so take a new one.")
        #expect(PicturesOutcome(tooOld: 1, notUsage: 2).message
            == "These pictures couldn't be used. Each should show a percentage and a reset date that is still to come.")
        #expect(PicturesOutcome(notUsage: 1).message
            == "This doesn't look like a usage page. It should show a percentage and a reset date.")
        // The page about pictures that need a look says the rest.
        #expect(PicturesOutcome(needReview: 1).message == nil)
        #expect(PicturesOutcome(needReview: 1, notUsage: 1).message == "1 other picture couldn't be used.")
        let retry = "1 picture couldn't be read. Try again. A picture in iCloud has to be opened in Photos first."
        #expect(PicturesOutcome(unreadable: 1).message == retry)
        #expect(PicturesOutcome(saved: [saved("Claude")], unreadable: 1).message == "Claude updated. " + retry)
    }

    @Test("a picture is too old once every reset it shows has passed")
    func tooOld() {
        let now = at("2026-12-24T17:00:00Z")
        func limit(_ used: Int, _ resetAt: String?) -> ParsedWindow {
            ParsedWindow(
                label: "All models", kind: .weekly, usedPercent: used, remainingPercent: 100 - used,
                reset: resetAt.map { ParsedReset(at: at($0), timeShown: true) }
            )
        }
        let passed = limit(24, "2026-12-03T18:59:00Z")
        #expect(DemeterData.allReset([passed], now: now, zone: .gmt))
        // "You haven't used Fable yet" has no reset, and says nothing about now either.
        var unused = limit(0, nil)
        unused.resetText = "You haven't used Fable yet"
        #expect(DemeterData.allReset([passed, unused], now: now, zone: .gmt))
        // 0% used without that line may still be true.
        #expect(!DemeterData.allReset([passed, limit(0, nil)], now: now, zone: .gmt))

        #expect(!DemeterData.allReset([passed, limit(24, "2026-12-26T18:59:00Z")], now: now, zone: .gmt))
        // A figure whose reset isn't shown may still hold, so a person is asked instead.
        #expect(!DemeterData.allReset([passed, limit(40, nil)], now: now, zone: .gmt))
        #expect(!DemeterData.allReset([limit(0, nil)], now: now, zone: .gmt))
    }
}
