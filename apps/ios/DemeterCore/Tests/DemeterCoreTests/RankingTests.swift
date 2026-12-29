import Foundation
import Testing
@testable import DemeterCore

private let now = at("2026-12-01T12:00:00Z") // a Tuesday
private let claude = tool("Claude", .anthropic)
private let gemini = tool("Gemini", .google)
private let perplexity = tool("Perplexity", .perplexity)

private func tool(_ name: String, _ provider: Provider = .anthropic) -> MonitoredAccount {
    MonitoredAccount(id: name, provider: provider, nickname: name, createdAt: epoch(0))
}

private func limit(
    _ tool: MonitoredAccount, _ left: Int, _ resetsIn: TimeInterval?, _ kind: WindowKind = .weekly, id: String? = nil
) -> UsageWindow {
    UsageWindow(
        id: id ?? "\(tool.id)-\(kind)", accountId: tool.id, label: "\(kind.displayLabel) limit", kind: kind,
        capacity: left == 0 ? .exhausted : .known(remainingPercent: left),
        resetAt: resetsIn.map { now + $0 }, observedAt: now - minutes(10), source: .screenshot, confirmation: .unreviewed
    )
}

private func byTool(_ limits: [UsageWindow]) -> [String: [UsageWindow]] { Dictionary(grouping: limits, by: \.accountId) }

/// What Today's top card says: the tool to use next, or why none stands out.
struct TodayTests {
    private func next(_ limits: UsageWindow...) -> String? {
        Ranking.nextToUse([claude, gemini, perplexity], byTool(limits), now: now, zone: .gmt)?.nickname
    }

    private func calm(_ limits: UsageWindow...) -> [String] {
        let words = Words.nothingToRush([claude, gemini, perplexity], byTool(limits), now: now, zone: .gmt)
        return [words.title, words.line]
    }

    @Test("a tool whose five-hour limit is used up is not the one to use now")
    func blockedTool() {
        let weekly = limit(claude, 80, days(1))
        let other = limit(gemini, 40, days(3))
        #expect(next(weekly, other) == "Claude")
        #expect(next(weekly, limit(claude, 0, hours(2), .session), other) == "Gemini")
        // Once that limit has reset, the tool is free again.
        #expect(next(weekly, limit(claude, 0, hours(-1), .session), other) == "Claude")
    }

    @Test func anOldNumberAsksForALookFirst() {
        func title(_ age: TimeInterval) -> String {
            Words.nextTitle("Claude", limit(tool("Claude"), 80, days(1)).with { $0.observedAt = now - age }, now: now)
        }
        #expect(title(hours(6)) == "Use Claude next")
        #expect(title(hours(7)) == "Check Claude first")
    }

    @Test func theMacsNumbersStayCurrentBetweenItsReadings() {
        func title(_ age: TimeInterval, _ kind: WindowKind) -> String {
            Words.nextTitle("Gemini", limit(tool("Gemini"), 80, days(1), kind).with { $0.observedAt = now - age; $0.source = .mac }, now: now)
        }
        #expect(title(hours(9), .weekly) == "Use Gemini next")
        #expect(title(hours(10), .weekly) == "Check Gemini first")
        #expect(title(hours(2), .session) == "Check Gemini first")
    }

    @Test("Perplexity is never the one to use next")
    func perplexityIsNeverNext() {
        #expect(next(limit(perplexity, 95, hours(5))) == nil)
    }

    @Test("with nothing to use up the card says why")
    func nothingToUseUp() {
        #expect(calm() == ["Add your numbers", "Then Demeter can tell you which tool to use next."])
        #expect(calm(limit(claude, 0, days(3)), limit(gemini, 0, days(1)))
            == ["Everything is used up", "Gemini is back first: tomorrow, 12:00 PM."])
        // A used-up 5-hour limit blocks Claude sooner than its weekly limit resets.
        #expect(calm(limit(claude, 60, days(3)), limit(claude, 0, hours(2), .session), limit(gemini, 0, days(1)))
            == ["Nothing to suggest", "Claude is back first: in 2h."])
        #expect(calm(limit(claude, 4, days(6)), limit(gemini, 3, days(5)))
            == ["Nothing to rush", "Next reset: Gemini, Sun, in 5 days."])
        #expect(calm(limit(claude, 50, nil)) == ["Add a reset time", "Then Demeter can tell you which tool to use next."])
        // Perplexity still has some, but is never suggested.
        #expect(calm(limit(claude, 0, days(3)), limit(gemini, 0, days(1)), limit(perplexity, 91, days(1)))
            == ["Nothing to suggest", "Gemini is back first: tomorrow, 12:00 PM."])
        let alone = Words.nothingToRush([perplexity], byTool([limit(perplexity, 91, hours(18))]), now: now, zone: .gmt)
        #expect([alone.title, alone.line] == ["Next reset: Perplexity", "It resets in 18h."])
        #expect(Words.nothingToRush([perplexity], [:], now: now, zone: .gmt).line == "Then Demeter can show what's left and when it resets.")
    }

    @Test("not everything is used up while a tool has no current number")
    func missingNumber() {
        let tryGemini = ["Try Gemini", "Every tool with a number is used up. Add Gemini's number to see what's left."]
        let claudeUsedUp = limit(claude, 0, days(3))
        #expect(calm(claudeUsedUp) == tryGemini)
        #expect(calm(claudeUsedUp, limit(gemini, 40, hours(-1))) == tryGemini)
    }

    @Test("not everything is used up while Perplexity has something left")
    func perplexityHasSomeLeft() {
        let claudeUsedUp = limit(claude, 0, days(3))
        let geminiUsedUp = limit(gemini, 0, days(4))
        let perplexityLeft = limit(perplexity, 95, days(9), .monthly)
        let nothing = ["Nothing to suggest", "Claude is back first: Fri, in 3 days."]
        #expect(calm(claudeUsedUp, geminiUsedUp, perplexityLeft) == nothing)
        #expect(calm(claudeUsedUp, perplexityLeft)
            == ["Try Gemini", "There is nothing else to suggest. Add Gemini's number to see what's left."])
        #expect(calm(claudeUsedUp.with { $0.resetAt = nil }, geminiUsedUp.with { $0.resetAt = nil }, perplexityLeft)
            == ["Nothing to suggest", "Demeter doesn't know yet when the next tool comes back."])
        // Used up, or reset since: nothing is left there either.
        let everything = ["Everything is used up", "Claude is back first: Fri, in 3 days."]
        #expect(calm(claudeUsedUp, geminiUsedUp, limit(perplexity, 0, days(9), .monthly)) == everything)
        #expect(calm(claudeUsedUp, geminiUsedUp, limit(perplexity, 95, days(-1), .monthly)) == everything)
        // Waiting for its short limit it still shows 95% left, so "used up" would be untrue.
        #expect(calm(claudeUsedUp, geminiUsedUp, perplexityLeft, limit(perplexity, 0, hours(2), .session)) == nothing)
    }

    @Test("a tool waiting for its five-hour limit is never the one to try")
    func waitingToolIsNotTheOneToTry() {
        // Its weekly limit has reset and was rolled forward, so only the 5-hour one is known.
        let rolledForward = limit(claude, 0, days(6)).with {
            $0.capacity = .unknown
            $0.projection = Projection(lastObservedReset: now - minutes(20), cyclesAhead: 1, basis: .vendorDocumented)
        }
        #expect(calm(rolledForward, limit(claude, 0, hours(2), .session), limit(gemini, 0, days(3)))
            == ["Everything is used up", "Claude is back first: in 2h."])
    }

    @Test("a limit that stands in for the main one is named")
    func standIn() {
        let weekly = limit(gemini, 40, days(2))
        let hasReset = limit(gemini, 40, days(-2))
        let session = limit(gemini, 70, hours(3), .session)
        #expect(Words.leadLine(weekly, of: [weekly, session], now: now, zone: .gmt) == "Resets Thu, in 2 days")
        #expect(Words.leadLine(session, of: [hasReset, session], now: now, zone: .gmt) == "5-hour limit · Resets in 3h")
        // A side quota is never the Gemini app's own number.
        let antigravity = weekly.with { $0.label = "Antigravity weekly" }
        #expect(Words.leadLine(antigravity, of: [antigravity], now: now, zone: .gmt) == "Antigravity weekly · Resets Thu, in 2 days")
    }

    @Test("a one-time checkpoint never hides that the main limit needs a number")
    func oneTimeCheckpoint() {
        let hasReset = limit(gemini, 40, days(-2))
        let once = limit(gemini, 100, days(9), .custom)
        #expect(Ranking.lead([hasReset, once], now: now, zone: .gmt) == hasReset)
        #expect(Ranking.lead([once], now: now, zone: .gmt) == once)
    }

    @Test("reminder times fit the length of the limit")
    func quickLeads() {
        let day = 24 * 60
        #expect(ReminderRule.quickLeads(for: limit(claude, 50, days(3))) == [3 * day, 2 * day, day, 0])
        #expect(ReminderRule.quickLeads(for: limit(claude, 50, hours(3), .session)) == [120, 60, 0])
    }

    @Test("the line about a reset says what kind of reset it is")
    func toolLine() {
        func line(_ limits: UsageWindow...) -> String { Words.toolLine(limits, now: now, zone: .gmt) }
        #expect(line() == "No numbers yet")
        #expect(line(limit(claude, 80, -hours(1))) == Words.needsNumber)
        #expect(line(limit(claude, 80, days(2)), limit(claude, 0, hours(3), .session)) == "5-hour limit · Used up. Back in 3h")
        #expect(line(limit(claude, 0, days(2)), limit(claude, 0, hours(3), .session)) == "Used up. Back Thu, in 2 days")
        #expect(line(limit(claude, 80, days(2)), limit(claude, 60, hours(3), .session)) == "Resets Thu, in 2 days")
    }

    @Test
    func asRead() {
        func words(_ text: String) -> [String] {
            UsageScreenParser.parseText(text, now: now, zone: .gmt).map { Words.asRead($0, now: now, zone: .gmt) }
        }
        #expect(words("Weekly limit\nResets in 3 hours\n28% used") == ["72% left, resets in 3h"])
        #expect(words("Weekly limit\n100% used") == ["used up, no reset time"])
    }

    @Test
    func resetLine() {
        func line(_ limit: UsageWindow) -> String { Words.resetLine(limit, now: now, zone: .gmt) }
        #expect(line(limit(claude, 0, hours(2))) == "Used up. Back in 2h")
        #expect(line(limit(claude, 100, days(2), .custom).with { $0.label = "Full reset · Dec 3" }) == "Expires Thu, in 2 days")
        #expect(line(limit(claude, 40, nil)) == "No reset time yet")
        #expect(line(limit(gemini, 100, nil).with { $0.label = "Antigravity weekly" }) == "Starts when you first use it")
        #expect(Words.paceLine(limit(claude, 72, days(2)), now: now, zone: .gmt) == "That's about 36% a day until then.")
    }
}

struct OrderTests {
    private func order(_ tools: [MonitoredAccount], _ limits: [UsageWindow]) -> [String] {
        Ranking.byUrgency(tools, byTool(limits), now: now, zone: .gmt).map(\.id)
    }

    @Test func anExpiredLimitNeverHidesOneThatIsStillAhead() {
        let expired = limit(gemini, 42, days(-70), id: "app")
        let live = limit(gemini, 42, nil, id: "anti").with { $0.label = "Antigravity weekly" }
        #expect(Ranking.lead([expired, live], now: now, zone: .gmt)?.id == "anti")
        #expect(Ranking.lead([expired], now: now, zone: .gmt)?.id == "app")
    }

    @Test func onlyLimitsThatComeRoundAgainWaitForAReading() {
        let weekly = limit(claude, 42, days(-1), id: "weekly")
        let oneTime = limit(claude, 42, days(-1), .custom, id: "once").with { $0.label = "Full reset · Nov 6" }
        let all = [weekly, oneTime, limit(claude, 42, days(3), id: "ahead")]
        #expect(Ranking.upcoming(all, now: now, zone: .gmt).map(\.id) == ["ahead"])
        #expect(Ranking.awaitingReading(all, now: now, zone: .gmt).map(\.id) == ["weekly"])
    }

    @Test func perplexityAlwaysComesLast() {
        let used = tool("used")
        #expect(order([perplexity, used, tool("empty")], [limit(perplexity, 99, hours(2)), limit(used, 0, days(3))])
            == ["used", "empty", "Perplexity"])
    }

    @Test func cardsAreOrderedByWhatToUseNext() {
        let tools = ["empty", "expired", "usedUp", "later", "soon", "most"].map { tool($0) }
        let limits = [
            limit(tool("expired"), 42, days(-1)), limit(tool("later"), 42, days(6)), limit(tool("soon"), 42, days(3)),
            // Same reset as "soon" with more left: more to lose.
            limit(tool("most"), 90, days(3)), limit(tool("usedUp"), 0, days(1)),
        ]
        #expect(order(tools, limits) == ["most", "soon", "later", "usedUp", "expired", "empty"])
    }

    @Test func liveFiguresComeBeforeAccountsThatNeedACheck() {
        let tools = ["healthy", "usedUp", "nothing", "urgent", "passed", "soon"].map { tool($0) }
        let limits = [
            limit(tool("healthy"), 80, days(5)), limit(tool("usedUp"), 0, days(3)), limit(tool("urgent"), 50, hours(3)),
            limit(tool("passed"), 42, hours(-1)), limit(tool("soon"), 30, hours(20)),
        ]
        // At risk first, then live figures, then accounts Demeter can't vouch for right now.
        #expect(order(tools, limits) == ["urgent", "soon", "healthy", "usedUp", "passed", "nothing"])
    }
}
