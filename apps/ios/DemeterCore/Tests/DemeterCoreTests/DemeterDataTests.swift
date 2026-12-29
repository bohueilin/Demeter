import Foundation
import Testing
@testable import DemeterCore

private let now = at("2026-07-13T18:00:00Z") // a Monday

struct DemeterDataTests {
    private var data = DemeterData()

    private func windows(_ accountId: String) -> [UsageWindow] {
        data.windowStates(zone: .gmt).map(\.window).filter { $0.accountId == accountId }
    }

    private mutating func save(_ lines: [OcrLine], capturedAt: Date? = now, for id: String? = nil) -> PicturesOutcome {
        data.savePictures(
            [Picture(lines: lines, capture: capturedAt.map { .init(at: $0) })], accountId: id, now: now, zone: .gmt
        )
    }

    private func weekly(_ accountId: String, id: String = "w", _ left: Int, resetAt: Date, read: Date = now) -> UsageWindow {
        UsageWindow(
            id: id, accountId: accountId, label: "Weekly limit", kind: .weekly, capacity: .known(remainingPercent: left),
            resetAt: resetAt, observedAt: read, source: .manual
        )
    }

    // MARK: Tools

    @Test("at most three accounts of one tool, and names are trimmed")
    mutating func accounts() {
        let first = data.addAccount(.anthropic, name: " Work ", now: now)!
        #expect(data.account(first)?.nickname == "Work")
        data.renameAccount(first, to: " Personal\n")
        #expect(data.account(first)?.nickname == "Personal")
        let added = data.addTools([.anthropic, .anthropic, .anthropic, .google], now: now)
        #expect(added.count == 3)
        #expect(!data.canAddAccount(.anthropic))
        #expect(data.canAddAccount(.google))
    }

    @Test("removing a tool takes its numbers, reminders and history, and nobody else's")
    mutating func deleteAccount() {
        let kept = data.addAccount(.google, name: "Gemini", now: now)!
        let gone = data.addAccount(.anthropic, name: "Claude", now: now)!
        data.record(weekly(kept, id: "k", 50, resetAt: now + days(2)), now: now, zone: .gmt)
        data.record(weekly(gone, id: "g", 50, resetAt: now + days(2)), now: now, zone: .gmt)
        data.deleteAccount(gone, now: now)
        #expect(data.accounts.map(\.id) == [kept])
        #expect(data.readings.map(\.window.id) == ["k"])
        #expect(data.rules.map(\.windowId) == ["k"])
        #expect(!data.history.contains { $0.accountId == gone })
        #expect(data.history.last?.message == "You removed a tool and its history.")
    }

    // MARK: Limits

    @Test("a new weekly limit gets reminders by itself, a short one or with the setting off does not")
    mutating func automaticReminders() throws {
        let id = data.addAccount(.anthropic, name: "Claude", now: now)!
        data.record(weekly(id, 72, resetAt: now + days(2)), now: now, zone: .gmt)
        let rule = try #require(data.rule(forWindow: "w"))
        #expect(rule.leadMinutes == [24 * 60, 0])
        #expect(rule.enabled && rule.remindWhenUnknown && rule.quietStartMinuteOfDay == nil)
        for kind in [WindowKind.session, .credits, .custom] {
            #expect(ReminderRule.automatic(accountId: id, windowId: "x", kind: kind) == nil)
        }
        #expect(ReminderRule.automatic(accountId: id, windowId: "x", kind: .monthly)?.leadMinutes == [24 * 60, 0])
        data.autoReminders = false
        data.record(weekly(id, id: "other", 72, resetAt: now + days(2)), now: now, zone: .gmt)
        #expect(data.rule(forWindow: "other") == nil)
    }

    @Test("a second reading keeps the person's own reminders, and a removed limit stays removed")
    mutating func rerecord() {
        let id = data.addAccount(.anthropic, name: "Claude", now: now)!
        let first = weekly(id, 72, resetAt: now + days(2))
        data.record(first, now: now, zone: .gmt)
        data.toggleLead(24 * 60, for: first, now: now)
        #expect(data.rule(forWindow: "w")?.leadMinutes == [0])
        data.toggleLead(0, for: first, now: now)
        #expect(data.rule(forWindow: "w")?.enabled == false)
        data.record(weekly(id, 40, resetAt: now + days(2)), now: now, zone: .gmt)
        #expect(data.rule(forWindow: "w")?.enabled == false)
        #expect(windows(id).map(\.percentLeft) == [40])
        data.deleteWindow("w", now: now)
        #expect(windows(id).isEmpty)
        #expect(data.history.last?.message == "Weekly limit removed.")
    }

    @Test("a bell set on a limit without a percentage still warns")
    mutating func bellWithoutPercentage() {
        let id = data.addAccount(.openai, name: "ChatGPT", now: now)!
        let seen = at("2026-12-28T12:00:00Z")
        let fullReset = UsageWindow(
            id: "full", accountId: id, label: "Full reset · Jan 6", kind: .custom, capacity: .unknown,
            resetAt: at("2027-01-06T00:00:00Z"), resetTimeShown: false, observedAt: seen, source: .screenshot
        )
        data.toggleLead(24 * 60, for: fullReset, now: seen)
        let decision = ReminderPolicy.evaluate(
            data.rule(forWindow: "full")!, fullReset, .unknown, expectedResetAt: fullReset.resetAt!, leadMinutes: 24 * 60,
            now: at("2027-01-05T09:00:00Z"), zone: .gmt
        )
        #expect(decision == .deliver(.init(intent: .checkUsage(left: nil), asOf: seen)))
    }

    @Test("a fixed weekly reset that moved is noted")
    mutating func movedReset() {
        let id = data.addAccount(.anthropic, name: "Claude", now: now)!
        data.record(weekly(id, 72, resetAt: now + days(2)), now: now, zone: .gmt)
        data.record(weekly(id, 72, resetAt: now + days(2) - hours(3)), now: now, zone: .gmt)
        #expect(data.history.last?.message == "Weekly limit now resets 3h earlier than before.")
    }

    @Test("an unknown amount stays unknown, apart from 0%")
    mutating func unknownIsNotZero() {
        let id = data.addAccount(.anthropic, name: "Claude", now: now)!
        data.record(weekly(id, 0, resetAt: now + days(2)).with { $0.capacity = .unknown }, now: now, zone: .gmt)
        #expect(windows(id).single.percentLeft == nil)
        #expect(!windows(id).single.isUsedUp)
    }

    // MARK: Pictures

    @Test("a clear picture adds its tool, a repeat changes nothing, an older one never replaces it")
    mutating func clearPicture() {
        let outcome = save(Screens.claude)
        #expect(outcome.message == "Claude added.")
        let id = outcome.saved.single.accountId
        #expect(windows(id).count == 3)
        #expect(data.history.last?.message
            == "Updated from your screenshot: Current session 16% left · All models 76% left · Fable only 100% left.")
        let again = save(Screens.claude)
        #expect(again.message == "Demeter already had these numbers.")
        let older = save(Screens.claude, capturedAt: now - minutes(10))
        #expect(older.message == "Demeter already had these numbers.")
        #expect(data.readings.count == 3)
        // Undo takes back the tool it added too.
        data.undo(outcome.saved, now: now)
        #expect(data.accounts.isEmpty)
    }

    @Test("a limit already tracked keeps the kind the person gave it")
    mutating func keepsKind() throws {
        let id = data.addAccount(.anthropic, name: "Claude", now: now)!
        data.record(
            weekly(id, 10, resetAt: now + hours(1), read: now - hours(1)).with { $0.label = "ALL MODELS"; $0.kind = .monthly },
            now: now, zone: .gmt
        )
        _ = save(Screens.claude)
        let updated = try #require(windows(id).first { $0.id == "w" })
        #expect(updated.kind == .monthly)
        #expect(updated.label == "All models")
        #expect(updated.percentLeft == 76)
        #expect(windows(id).count == 3)
    }

    @Test("two accounts of one tool are never guessed between, unless the person started from one")
    mutating func ambiguous() {
        data.addTools([.anthropic, .anthropic], now: now)
        let unsure = save(Screens.claude)
        #expect(unsure.needReview == 1)
        #expect(data.pending.single.reason == "You have more than one Claude account. Which one is this?")
        let second = data.accounts[1].id
        let chosen = save(Screens.claude, for: second)
        #expect(chosen.saved.single.accountId == second)
    }

    @Test("a picture with no date waits, once, until the person saves or discards it")
    mutating func waits() {
        let undated = save(Screens.claude, capturedAt: nil)
        #expect(undated.message == nil)
        _ = save(Screens.claude, capturedAt: nil)
        let waiting = data.pending.single
        #expect(waiting.reason == "Couldn't tell when this picture was taken. Save it only if it was new when you added it, as Demeter counts its age from then.")
        #expect(!waiting.isDateKnown)
        guard case .applied(let record) = data.applyPending(waiting.id, to: .newAccount(.anthropic), now: now, zone: .gmt) else {
            Issue.record("not applied")
            return
        }
        #expect(data.pending.isEmpty)
        #expect(windows(record.accountId).allSatisfy { $0.confirmation == .individuallyConfirmed })
        let twice = data.applyPending(waiting.id, to: .account(id: record.accountId), now: now, zone: .gmt)
        #expect(twice == .gone)

        _ = data.savePictures([Picture(lines: Screens.claude, capture: .init(at: now, changedLater: true))], now: now, zone: .gmt)
        let edited = data.pending.single
        #expect(edited.reason == "This picture was changed after it was taken, so its numbers may be old.")
        let same = data.applyPending(edited.id, to: .account(id: record.accountId), now: now, zone: .gmt)
        #expect(same == .nothingNewer)
    }

    @Test("a date still to come is not believed, and a clock a little ahead never makes a number newer than now")
    mutating func futureDate() {
        let ahead = save(Screens.claude, capturedAt: now + hours(8))
        #expect(ahead.saved.isEmpty)
        #expect(data.pending.single.readAt == now)
        #expect(!data.pending.single.isDateKnown)
        let close = save(Screens.claude, capturedAt: now + minutes(2))
        #expect(windows(close.saved.single.accountId).allSatisfy { $0.observedAt == now })
    }

    @Test("a waiting picture shows only limits still ahead, and goes once all have reset")
    mutating func waitingExpires() {
        _ = save(Screens.claude, capturedAt: nil)
        let all = data.waiting(now: now, zone: .gmt).single.windows
        let session = all.first { $0.label == "Current session" }!
        let later = data.waiting(now: session.resetAt! + 1, zone: .gmt).single
        #expect(later.windows.count == all.count - 1)
        #expect(data.waiting(now: now + days(9), zone: .gmt).isEmpty)
        let expired = data.applyPending(later.id, to: .newAccount(.anthropic), now: now + days(9), zone: .gmt)
        #expect(expired == .gone)
        _ = data.savePictures([], now: now + days(9), zone: .gmt)
        #expect(data.pending.isEmpty)
    }

    @Test("a screenshot updates the limit the person typed in without a name")
    mutating func typedThenScreenshot() {
        let chatgpt = data.addAccount(.openai, name: "ChatGPT", now: now)!
        data.record(weekly(chatgpt, 80, resetAt: now + days(3), read: now - days(1)), now: now, zone: .gmt)
        let update = save([Screens.codex[1]] + Screens.chatgptWithWeeklyReset.prefix(5)) // "Codex", without the full resets
        #expect(update.saved.count == 1)
        let weeklies = windows(chatgpt).filter { $0.kind == .weekly }
        #expect(weeklies.single.id == "w")
        #expect(weeklies.single.label == "Weekly usage limit")
        #expect(weeklies.single.source == .screenshot)

        // Claude's page has several weekly limits: "All models" is the one people type.
        let claude = data.addAccount(.anthropic, name: "Claude", now: now)!
        data.record(weekly(claude, id: "c", 80, resetAt: now + days(3), read: now - days(1)), now: now, zone: .gmt)
        _ = save(Screens.claude)
        #expect(windows(claude).first { $0.id == "c" }?.label == "All models")
        #expect(windows(claude).count == 3)
    }

    @Test("one model's limit, alone on a cropped page, leaves the main limit as it was")
    mutating func croppedPage() {
        let claude = data.addAccount(.anthropic, name: "Claude", now: now)!
        data.record(weekly(claude, 80, resetAt: now + days(3), read: now - days(1)), now: now, zone: .gmt)
        data.savePasted(UsageScreenParser.parseText("Fable only\n62% used\nResets Jul 16", now: now, zone: .gmt), to: claude, now: now, zone: .gmt)
        #expect(windows(claude).first { $0.id == "w" }?.percentLeft == 80)
        #expect(windows(claude).first { $0.label == "Fable only" }?.percentLeft == 38)
    }

    /// iOS puts "◀ Demeter" at the top of the page Demeter opened. Vision reads the arrow in several ways.
    @Test("a usage page opened from Demeter is read", arguments: ["\u{25C0} Demeter", "Demeter", "\u{2022} Demeter", "4 Demeter"])
    mutating func backLink(_ text: String) {
        let update = save(Screens.claude + [OcrLine(text, left: 60, top: 90, right: 260, bottom: 120)])
        #expect(update.saved.count == 1)
    }

    @Test("the battery percentage beside the clock is not a limit")
    func battery() {
        let bar = [
            OcrLine("Demeter", left: 60, top: 10, right: 200, bottom: 40), OcrLine("9:41 AM", left: 330, top: 10, right: 430, bottom: 40),
            OcrLine("85%", left: 620, top: 10, right: 680, bottom: 40),
        ]
        let page = UsageScreenParser.parse(Screens.claude, now: now, zone: .gmt)
        #expect(UsageScreenParser.parse(bar + Screens.claude, now: now, zone: .gmt).map(\.label) == page.map(\.label))
    }

    @Test("a waiting limit without a reset outlives the one that has reset")
    mutating func noResetStaysWaiting() {
        let page = UsageScreenParser.parseText("5 hour usage limit\n60% used\nResets in 2 hr\nWeekly usage limit\n0% used", now: now, zone: .gmt)
        #expect(page.count == 2)
        #expect(!DemeterData.allReset(page, now: now + days(1), zone: .gmt))
    }

    @Test("the main limit leads, however new another one is")
    func mainLeads() {
        let main = weekly("a", id: "main", 5, resetAt: now + days(3), read: now - days(1))
        for label in ["Fable only", "Weekly limit (Opus)"] {
            #expect(Ranking.headline([weekly("a", id: "side", 90, resetAt: now + days(3)).with { $0.label = label }, main])?.id == "main")
        }
    }

    @Test("between two limits of one kind the newest number leads")
    func newestLeads() {
        let old = weekly("a", id: "old", 80, resetAt: now + days(3), read: now - days(1))
        let new = weekly("a", id: "new", 12, resetAt: now + days(3)).with { $0.label = "Weekly usage limit" }
        #expect(Ranking.headline([old, new])?.id == "new")
    }

    @Test("a reset known only by its day stays that day after travelling")
    mutating func travelWest() {
        let (newYork, losAngeles) = (timeZone("America/New_York"), timeZone("America/Los_Angeles"))
        let id = data.addAccount(.google, name: "Gemini", now: now)!
        let read = UsageScreenParser.parseText("Weekly limit\nResets Jul 16\n28% used", now: now, zone: newYork)
        data.savePasted(read, to: id, now: now, zone: newYork)
        let limit = data.limits(now: now, zone: losAngeles)[id]!.single
        #expect(Words.resetLine(limit, now: now, zone: losAngeles) == "Resets Thu, in 3 days")
        #expect(limit.resetCertainBy(zone: losAngeles) == at("2026-07-17T07:00:00Z"))
        // And back east, where the day starts sooner.
        let london = data.limits(now: now, zone: .gmt)[id]!.single
        #expect(london.resetAt == at("2026-07-16T00:00:00Z"))
    }

    @Test("a clock time on a page is that of the place where the picture was taken")
    mutating func takenElsewhere() {
        let losAngeles = timeZone("America/Los_Angeles")
        func page(_ reset: String) -> [OcrLine] {
            Screens.claude.replacing("Resets", with: OcrLine(reset, left: 100, top: 480, right: 400, bottom: 500))
        }
        for (reset, expected) in [("Resets Thu 10:59 AM", "2026-07-16T01:59:00Z"), ("Resets Jul 16", "2026-07-16T07:00:00Z")] {
            data = DemeterData()
            _ = data.savePictures(
                [Picture(lines: page(reset), capture: .init(at: now, offset: 9 * 3600))], now: now, zone: losAngeles
            )
            let resets = data.readings.map(\.window.resetAt) + data.pending.flatMap(\.windows).map(\.resetAt)
            #expect(resets.contains(at(expected)), "\(reset): \(resets)")
        }
    }

    @Test("a fourth account is refused and its picture still waits")
    mutating func accountLimit() {
        data.addTools([.anthropic, .anthropic, .anthropic], now: now)
        _ = save(Screens.claude)
        let id = data.pending.single.id
        let fourth = data.applyPending(id, to: .newAccount(.anthropic), now: now, zone: .gmt)
        #expect(fourth == .accountLimit)
        #expect(data.pending.count == 1)
        data.discardPending(id, now: now)
        #expect(data.pending.isEmpty)
    }

    @Test("a picture that is no usage page, or too old, leaves nothing behind")
    mutating func unusable() {
        let battery = save(Screens.battery)
        #expect(battery.notUsage == 1)
        // Claude, but no limit to read: there would be nothing to check in Review.
        let noLimits = save([
            OcrLine("Claude", left: 200, top: 100, right: 400, bottom: 130),
            OcrLine("Plan usage limits", left: 220, top: 200, right: 600, bottom: 230),
            OcrLine("84% used", left: 780, top: 1000, right: 900, bottom: 1030)
        ])
        #expect(noLimits.notUsage == 1)
        #expect(data.pending.isEmpty)
        let old = save(Screens.codex, capturedAt: now - days(200))
        #expect(old.saved.isEmpty)
        #expect(data.accounts.isEmpty)
    }

    @Test("pasted limits are saved to the tool they were pasted for")
    mutating func pasted() {
        let id = data.addAccount(.anthropic, name: "Claude", now: now)!
        let read = UsageScreenParser.parseText("All models\nResets Thu 4:59 PM\n51% used", now: now, zone: .gmt)
        let record = data.savePasted(read, to: id, now: now, zone: .gmt)
        #expect(record?.summary == "All models 49% left")
        #expect(windows(id).single.source == .paste)
    }

    // MARK: Examples

    @Test("the example has its five tools, no reminders, and gives way to real tools")
    mutating func samples() {
        data.addSamples(now: now)
        #expect(data.accounts.map(\.nickname)
            == ["Claude (sample)", "ChatGPT (sample)", "Gemini (sample)", "Muse (sample)", "Perplexity (sample)"])
        #expect(data.rules.isEmpty)
        let next = Ranking.nextToUse(data.accounts, data.limits(now: now, zone: .gmt), now: now, zone: .gmt)
        #expect(next?.provider == .anthropic)
        data.addTools([.google], now: now)
        #expect(data.accounts.map(\.nickname) == ["Gemini"])
    }

    @Test("a real number makes an example the person's own")
    mutating func adoptsSample() {
        data.addSamples(now: now)
        // Taken before the example's made-up numbers were "checked": they never count as newer.
        let outcome = save(Screens.claude, capturedAt: now - minutes(50))
        #expect(outcome.message == "Claude updated.")
        let id = outcome.saved.single.accountId
        #expect(data.account(id)?.nickname == "Claude")
        #expect(Set(windows(id).map(\.label)) == ["Current session", "All models", "Fable only"])
    }
}
