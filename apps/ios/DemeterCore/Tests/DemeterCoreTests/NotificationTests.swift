import Foundation
import Testing
@testable import DemeterCore

private let now = at("2026-12-01T12:00:00Z")
private let la = timeZone("America/Los_Angeles")

struct ReminderWordsTests {
    private let reset = now + hours(30) // tomorrow 10:00 AM in Los Angeles

    private func text(
        _ intent: ReminderIntent, cadence: ResetCadence = .unknown, resetAt: Date? = nil, newer: UsageWindow? = nil
    ) -> [String] {
        let window = newer ?? weekly
        let text = Words.reminder(
            "Claude", window, .init(intent: intent, asOf: window.observedAt), resetAt: resetAt ?? reset, cadence, now: now, zone: la
        )
        return [text.title, text.body]
    }

    private var weekly: UsageWindow {
        UsageWindow(
            id: "w", accountId: "a", label: "Weekly limit", kind: .weekly, capacity: .known(remainingPercent: 64),
            resetAt: reset, observedAt: now - hours(3), source: .screenshot, confirmation: .unreviewed
        )
    }

    @Test("an update always says how old its numbers are")
    func imported() {
        #expect(Words.imported("Weekly 40% left", readAt: now - hours(2), now: now, zone: la) == "Checked 2h ago: Weekly 40% left")
        #expect(Words.imported("Weekly 40% left", readAt: now - 20, now: now, zone: la) == "Checked just now: Weekly 40% left")
    }

    @Test("a reminder says how old its number is and never makes one up")
    func reminders() {
        #expect(text(.allowance(left: 64))
            == ["Claude: 64% left · resets tomorrow, 10:00 AM", "Weekly limit, checked 3h ago. Use it before it resets."])
        #expect(text(.checkUsage(left: 64)) == [
            "Claude (Weekly limit) resets tomorrow, 10:00 AM",
            "You had 64% left 3h ago. Take a new screenshot to see what is left now.",
        ])
        // No screenshot shows the limit only the Mac reads.
        let fromMac = weekly.with { $0.label = "Antigravity weekly"; $0.source = .mac }
        #expect(text(.checkUsage(left: 64), newer: fromMac)[1] == "You had 64% left 3h ago. Open Demeter to check for a newer number.")
        #expect(text(.resetHappened, newer: fromMac)[1] == "Open Demeter to check for a newer number.")
        // Nothing seen since an earlier reset: the old number is left out.
        let noNumber = "Take a screenshot of its usage page to see what is left."
        #expect(text(.checkUsage(left: nil)) == ["Claude (Weekly limit) resets tomorrow, 10:00 AM", noNumber])
        #expect(text(.checkUsage(left: 64), resetAt: reset + days(7)) == ["Claude (Weekly limit) resets Dec 9, in 8 days", noNumber])
        #expect(text(.resetHappened)
            == ["Claude (Weekly limit) has reset", "Take a screenshot of its usage page to see what you have now."])
        let startsOnUse = ResetCadence(kind: .startsOnUse, period: nil, basis: .none)
        #expect(text(.resetHappened, cadence: startsOnUse)
            == ["Claude (Weekly limit) has reset", "A new period starts when you next use it."])
        // The new number arrived before the notice did: no one is asked for it again.
        let readSince = weekly.with { $0.resetAt = reset + days(7); $0.capacity = .known(remainingPercent: 96) }
        #expect(text(.resetHappened, newer: readSince) == ["Claude (Weekly limit) has reset", "96% left, checked 3h ago."])
    }

    @Test("a notice held by quiet hours leaves out a number from a session that has ended too")
    func heldNotice() {
        let session = UsageWindow(
            id: "w", accountId: "a", label: "Current session", kind: .session, capacity: .known(remainingPercent: 90),
            resetAt: at("2026-12-02T04:10:00Z"), observedAt: at("2026-12-01T23:15:00Z"), source: .screenshot
        )
        func body(_ moment: String) -> String {
            Words.reminder(
                "Claude", session, .init(intent: .resetHappened, asOf: session.observedAt), resetAt: at("2026-12-01T23:00:00Z"),
                ResetCadence(kind: .startsOnUse, period: nil, basis: .none), now: at(moment), zone: .gmt
            ).body
        }
        #expect(body("2026-12-02T04:00:00Z") == "90% left, checked 4h 45m ago.")
        #expect(body("2026-12-02T07:00:00Z") == "A new period starts when you next use it.")
    }

    @Test("a full reset expires, it does not reset")
    func fullReset() {
        let jan6 = at("2027-01-06T00:00:00Z")
        let extra = UsageWindow(
            id: "w", accountId: "a", label: "Full reset · Jan 6", kind: .custom, capacity: .unknown,
            resetAt: jan6, resetTimeShown: false, observedAt: now, source: .screenshot
        )
        func text(_ intent: ReminderIntent, _ moment: String) -> [String] {
            let text = Words.reminder("ChatGPT", extra, .init(intent: intent, asOf: now), resetAt: jan6, .unknown, now: at(moment), zone: .gmt)
            return [text.title, text.body]
        }
        #expect(text(.checkUsage(left: nil), "2027-01-05T09:00:00Z")
            == ["ChatGPT (Full reset · Jan 6) expires tomorrow", "Take a screenshot of its usage page to see what is left."])
        #expect(text(.resetHappened, "2027-01-07T09:00:00Z")
            == ["ChatGPT (Full reset · Jan 6) has expired", "Take a screenshot of its usage page to see what you have now."])
        // Someone may have typed an amount for it.
        #expect(text(.allowance(left: 40), "2027-01-05T09:00:00Z")
            == ["ChatGPT: 40% left · expires tomorrow", "Full reset · Jan 6, checked 35 days ago. Use it before it expires."])
    }

    @Test("Demeter's own notifications are never read as a provider's page")
    func ownWords() {
        let shown = [text(.allowance(left: 64)), text(.checkUsage(left: 64)), [Words.needsNumber, "42% left"]]
        for lines in shown {
            let page = lines.enumerated().map { line($1, 500, 900 + 50 * Double($0)) } + Screens.claude
            #expect(!ScreenClassifier.classify(page).isUsageScreen, "\(lines)")
        }
    }

    @Test("a newer reminder retires only its own limit's older notices")
    func reminderIds() {
        let reset = at("2026-12-05T09:00:00Z")
        func id(_ account: String, _ window: String, _ resetAt: Date, _ lead: Int) -> String {
            ReminderPolicy.logicalId(accountId: account, windowId: window, resetAt: resetAt, leadMinutes: lead)
        }
        let keep = id("acc-1", "win-1", reset, 24 * 60)
        let older = id("acc-1", "win-1", reset, 3 * 24 * 60)
        let lastCycle = id("acc-1", "win-1", reset - days(7), 0)
        let otherWindow = id("acc-1", "win-2", reset, 24 * 60)
        let active = [keep, older, lastCycle, otherWindow, id("acc-10", "win-1", reset, 24 * 60), "demeter:test"]

        #expect(DemeterData.reminderIds(among: active, accountId: "acc-1", windowId: "win-1", keep: keep) == [older, lastCycle])
        // A late notice for last cycle (held by quiet hours) leaves this cycle's warning alone.
        #expect(DemeterData.reminderIds(among: active, accountId: "acc-1", windowId: "win-1", keep: lastCycle).isEmpty)
        // A deleted account takes every one of its limits' reminders, and nobody else's.
        #expect(DemeterData.reminderIds(among: active, accountId: "acc-1") == [keep, older, lastCycle, otherWindow])
    }
}

struct PendingNotificationsTests {
    private var data = DemeterData()
    private let day = 24 * 60

    /// Adds a tool with one limit; Muse's weekly limit repeats only once learned, Claude's always does.
    @discardableResult
    private mutating func add(
        _ provider: Provider, left: Int = 60, resetAt: Date, timeShown: Bool = true, leads: [Int],
        kind: WindowKind = .weekly, quiet: (Int, Int)? = nil, read: Date = now
    ) throws -> UsageWindow {
        let id = data.addAccount(provider, name: provider.displayLabel, now: now)!
        let window = UsageWindow(
            id: "w-\(id)", accountId: id, label: "Weekly limit", kind: kind,
            capacity: left == 0 ? .exhausted : .known(remainingPercent: left), resetAt: resetAt, resetTimeShown: timeShown,
            observedAt: read, source: .screenshot
        )
        data.record(window, now: now, zone: la)
        data.saveRule(ReminderRule(
            accountId: id, windowId: window.id, leadMinutes: leads, quietStartMinuteOfDay: quiet?.0, quietEndMinuteOfDay: quiet?.1
        ), now: now)
        return window
    }

    private func pending(at moment: Date = now, zone: TimeZone = la) -> [PendingNotification] {
        data.pendingNotifications(now: moment, zone: zone)
    }

    @Test("each time chosen gives one notification, worded for the moment it appears, soonest first")
    mutating func chosenTimes() throws {
        let reset = at("2026-12-05T18:00:00Z") // Sat 10:00 AM
        let window = try add(.openai, resetAt: reset, leads: [3 * day, 2 * day, day, 0])
        let found = pending()
        #expect(found.map(\.fireDate) == [reset - days(3), reset - days(2), reset - days(1), reset])
        #expect(found[0].id == "demeter:\(window.accountId):\(window.id):\(reset.epochSecond):\(3 * day)")
        #expect(found.allSatisfy { $0.accountId == window.accountId })
        #expect(found[0].title == "ChatGPT (Weekly limit) resets Sat, in 3 days")
        #expect(found[0].body == "You had 60% left yesterday. Take a new screenshot to see what is left now.")
        #expect(found[3].title == "ChatGPT (Weekly limit) has reset")
        #expect(found[3].body == "A new period starts when you next use it.")
        #expect(pending() == found) // the same data gives the same list
    }

    @Test("a fresh number leads the title")
    mutating func freshNumber() throws {
        try add(.openai, resetAt: now + hours(3), leads: [60, 120])
        #expect(pending().first?.title == "ChatGPT: 60% left · resets in 2h")
        #expect(pending().first?.body == "Weekly limit, checked 1h ago. Use it before it resets.")
    }

    @Test("a limit that repeats is planned eight cycles ahead, without last cycle's number")
    mutating func projectedCycles() throws {
        let reset = now + days(2)
        try add(.anthropic, resetAt: reset, leads: [day, 0], kind: .weekly)
        let found = pending()
        #expect(found.count == 18) // the reset seen and eight after it
        #expect(found[2].fireDate == reset + days(6))
        #expect(found[2].body == "Take a screenshot of its usage page to see what is left.")
        #expect(found.last?.fireDate == reset + days(56))
        #expect(Set(found.map(\.id)).count == found.count)
    }

    @Test("used up, turned off or without a reset: no warning")
    mutating func nothingToSay() throws {
        try add(.openai, left: 0, resetAt: now + days(2), leads: [day])
        #expect(pending().isEmpty)
        let off = try add(.google, resetAt: now + days(2), leads: [day])
        #expect(pending().count == 1)
        data.toggleLead(day, for: off, now: now)
        #expect(pending().isEmpty)
        #expect(DemeterData().pendingNotifications(now: now, zone: la).isEmpty)
    }

    @Test("never more than 60, and the soonest ones are kept")
    mutating func cap() throws {
        for _ in 0..<3 { try add(.anthropic, resetAt: now + days(3), leads: [2 * day, day, 60, 0]) }
        let found = pending()
        #expect(found.count == 60)
        #expect(found == found.sorted { ($0.fireDate, $0.id) < ($1.fireDate, $1.id) })
        let all = data.pendingNotifications(now: now, zone: la, limit: 1000)
        #expect(all.count == 108)
        #expect(Array(all.prefix(60)) == found)
    }

    @Test("a reset known only by its date reminds in the morning, not at midnight")
    mutating func dateOnly() throws {
        // "Resets on December 5"
        try add(.muse, resetAt: at("2026-12-05T08:00:00Z"), timeShown: false, leads: [day, 0])
        let found = pending()
        // 9 AM the day before, and 9 AM once that day is over.
        #expect(found.map(\.fireDate) == [at("2026-12-04T17:00:00Z"), at("2026-12-06T17:00:00Z")])
        #expect(found[0].title == "Muse (Weekly limit) resets tomorrow")
    }

    @Test("a weekly reset keeps its moment, and a date its day, when the clocks change")
    mutating func daylightSaving() throws {
        // US clocks go back on Sun Nov 1, 2026.
        let october = at("2026-10-28T19:00:00Z")
        try add(.anthropic, resetAt: at("2026-10-31T07:00:00Z"), timeShown: false, leads: [day, 0], read: october)
        let dateOnly = pending(at: october)
        #expect(dateOnly.prefix(4).map(\.fireDate) == [
            at("2026-10-30T16:00:00Z"), // Fri 9 AM, before the change
            at("2026-11-01T17:00:00Z"), // Sun 9 AM, hours after the change
            at("2026-11-06T17:00:00Z"), // Fri 9 AM again
            at("2026-11-08T17:00:00Z"),
        ])

        data = DemeterData()
        let reset = at("2026-10-31T17:00:00Z")
        try add(.anthropic, resetAt: reset, leads: [0], read: october)
        #expect(pending(at: october).prefix(2).map(\.fireDate) == [reset, reset + days(7)])
    }

    @Test("quiet hours give one warning, the closest, and the reset notice after them")
    mutating func quietHours() throws {
        // Resets at 6 AM; quiet from 10 PM to 5 AM.
        let reset = at("2026-12-02T14:00:00Z")
        try add(.openai, resetAt: reset, leads: [4 * 60, 2 * 60, 0], quiet: (22 * 60, 5 * 60))
        let found = pending()
        #expect(found.map(\.fireDate) == [at("2026-12-02T13:00:00Z"), reset])
        #expect(found[0].id.hasSuffix(":120"))
    }

    @Test("the preview shows the words the reminder will use")
    mutating func preview() throws {
        let window = try add(.openai, resetAt: now + days(2), leads: [day])
        let state = data.windowStates(zone: la)[0]
        var rule = try #require(data.rule(forWindow: window.id))
        #expect(Words.reminderPreview("ChatGPT", state, rule, now: now, zone: la).title == "ChatGPT: 60% left · resets Thu, in 2 days")
        rule.minRemainingPercent = 75
        #expect(Words.reminderPreview("ChatGPT", state, rule, now: now, zone: la)
            == ReminderText(title: "No reminder", body: "Only 60% is left, less than the 75% you chose."))
        rule.leadMinutes = []
        #expect(Words.reminderPreview("ChatGPT", state, rule, now: now, zone: la).body == "Choose when, above.")
    }
}
