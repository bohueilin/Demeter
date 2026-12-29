import Foundation

/// "See an example": five tools with made-up numbers, one worth using soon and one used up.
public enum SampleData {
    /// Ends every example's name, until real numbers are saved to it.
    public static let suffix = " (sample)"
}

extension DemeterData {

    /// Starts the example over, next to any real tools.
    public mutating func addSamples(now: Date = Date()) {
        removeSamples(now: now)
        addSample(.anthropic, checkedAgo: 25 * .minute, now: now, [
            ("Weekly limit", .weekly, 72, 2 * .day + .hour), ("5-hour limit", .session, 64, 3 * .hour),
        ])
        addSample(.openai, checkedAgo: 25 * .minute, now: now, [
            ("Weekly limit", .weekly, 55, 4 * .day), ("5-hour limit", .session, 88, 4 * .hour),
        ])
        addSample(.google, checkedAgo: 3 * .hour, now: now, [("Weekly limit", .weekly, 68, 6 * .day)])
        addSample(.muse, checkedAgo: 3 * .hour, now: now, [("Weekly limit", .weekly, 0, 3 * .day)])
        addSample(.perplexity, checkedAgo: 3 * .hour, now: now, [("Monthly limit", .monthly, 90, 12 * .day)])
    }

    private mutating func addSample(
        _ provider: Provider, checkedAgo: TimeInterval, now: Date,
        _ limits: [(label: String, kind: WindowKind, left: Int, resetsIn: TimeInterval)]
    ) {
        let account = MonitoredAccount(
            provider: provider, nickname: provider.displayLabel + SampleData.suffix, createdAt: now.wholeSeconds
        )
        accounts.append(account)
        for limit in limits {
            let window = UsageWindow(
                accountId: account.id, label: limit.label, kind: limit.kind,
                capacity: limit.left == 0 ? .exhausted : .known(remainingPercent: limit.left),
                resetAt: (now + limit.resetsIn).wholeSeconds, windowDuration: limit.kind.defaultDuration,
                observedAt: (now - checkedAgo).wholeSeconds, source: .screenshot
            )
            _ = append(Reading(window: window, isSample: true))
        }
    }

    public mutating func removeSamples(now: Date = Date()) {
        for account in accounts where account.isSample { deleteAccount(account.id, now: now) }
    }

    /// Saving a real number to an example makes it the person's own: "Claude (sample)" becomes
    /// "Claude", and its other limits go, as their made-up numbers would read as the person's.
    mutating func adoptSample(_ window: UsageWindow, now: Date) {
        guard let account = account(window.accountId), account.isSample else { return }
        let name = String(account.nickname.dropLast(SampleData.suffix.count))
        renameAccount(account.id, to: name)
        for reading in latestReadings where reading.isSample && reading.window.accountId == account.id && reading.window.id != window.id {
            remove(reading, now: now)
        }
        log("\(name) now holds your own numbers. Its examples were removed.", accountId: account.id, now: now)
    }
}
