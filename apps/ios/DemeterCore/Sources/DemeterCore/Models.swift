import Foundation

/// The tools Demeter tracks. The case name is saved, so cases are only ever added.
/// Labels name the product people actually open, not the company.
public enum Provider: String, Codable, CaseIterable, Sendable {
    case openai, anthropic, google, muse, perplexity

    public var displayLabel: String {
        switch self {
        case .openai: "ChatGPT"
        case .anthropic: "Claude"
        case .google: "Gemini"
        case .muse: "Muse"
        case .perplexity: "Perplexity"
        }
    }

    public var homeURL: URL {
        switch self {
        case .openai: URL(string: "https://chatgpt.com")!
        case .anthropic: URL(string: "https://claude.ai")!
        case .google: URL(string: "https://gemini.google.com/app")!
        case .perplexity: URL(string: "https://www.perplexity.ai")!
        case .muse: URL(string: "https://muse.ai")!
        }
    }

    /// The page that shows what is left and the next reset. Muse has none with an address of its
    /// own (it is a section of its Settings), so its home opens instead.
    public var usageURL: URL {
        switch self {
        case .openai: URL(string: "https://chatgpt.com/codex/settings/usage")!
        case .anthropic: URL(string: "https://claude.ai/settings/usage")!
        case .google: URL(string: "https://gemini.google.com/usage")!
        case .perplexity: URL(string: "https://www.perplexity.ai/account/usage")!
        case .muse: homeURL
        }
    }
}

/// Where a number came from, worded to go before its age: "Screenshot 14 min ago".
public enum SourceType: String, Codable, Sendable {
    case manual, paste, screenshot, mac

    public var displayLabel: String {
        switch self {
        case .manual: "Typed in"
        case .paste: "Pasted"
        case .screenshot: "Screenshot"
        case .mac: "From your Mac"
        }
    }
}

/// How the person reviewed a number.
public enum ConfirmationState: String, Codable, Sendable {
    case unreviewed, bulkConfirmed, individuallyConfirmed, userEdited
}

public enum WindowKind: String, Codable, CaseIterable, Sendable {
    case session, weekly, monthly, credits, custom

    public var displayLabel: String {
        switch self {
        case .session: "5-hour"
        case .weekly: "Weekly"
        case .monthly: "Monthly"
        case .credits: "Credits"
        case .custom: "Other"
        }
    }

    /// What a limit of this kind is called unless the person names it.
    public var usualName: String { self == .credits ? displayLabel : "\(displayLabel) limit" }

    public var defaultDuration: TimeInterval? {
        switch self {
        case .session: 5 * .hour
        case .weekly: 7 * .day
        case .monthly: 30 * .day
        case .credits, .custom: nil
        }
    }
}

/// What is left. "Not known" is its own case, so it can never be confused with 0%.
public enum CapacityState: Codable, Equatable, Sendable {
    case known(remainingPercent: Int)
    case exhausted
    case unknown
}

/// One tool on the person's list. The same tool may be on it more than once.
public struct MonitoredAccount: Codable, Equatable, Identifiable, Sendable {
    public let id: String
    public let provider: Provider
    public internal(set) var nickname: String
    public let createdAt: Date

    public init(id: String = UUID().uuidString, provider: Provider, nickname: String, createdAt: Date) {
        self.id = id
        self.provider = provider
        self.nickname = nickname
        self.createdAt = createdAt
    }

    public var isSample: Bool { nickname.hasSuffix(SampleData.suffix) }
}

/// One limit, as last read. A tool may have several; they are never added up into one number.
public struct UsageWindow: Codable, Equatable, Identifiable, Sendable {
    /// The same for every reading of one limit.
    public var id: String
    public var accountId: String
    public var label: String
    public var kind: WindowKind
    public var capacity: CapacityState
    public var resetAt: Date?
    /// False when the page gave the reset's date but not its time ("resets on October 31").
    /// `resetAt` is then that day's local midnight, the earliest it can be.
    public var resetTimeShown: Bool
    public var windowDuration: TimeInterval?
    /// When the number was true: a screenshot's capture time, not when Demeter read it.
    public var observedAt: Date
    public var source: SourceType
    public var confirmation: ConfirmationState
    /// Set only when a passed reset was rolled forward to the next cycle; `capacity` is then unknown.
    public internal(set) var projection: Projection?

    /// Keep the `id` of an existing limit to correct it; leave it out for a new limit.
    public init(
        id: String = UUID().uuidString, accountId: String, label: String, kind: WindowKind,
        capacity: CapacityState, resetAt: Date?, resetTimeShown: Bool = true,
        windowDuration: TimeInterval? = nil, observedAt: Date,
        source: SourceType, confirmation: ConfirmationState = .userEdited
    ) {
        self.id = id
        self.accountId = accountId
        self.label = label
        self.kind = kind
        self.capacity = capacity
        self.resetAt = resetAt
        self.resetTimeShown = resetTimeShown
        self.windowDuration = windowDuration
        self.observedAt = observedAt
        self.source = source
        self.confirmation = confirmation
    }

    public var effectiveDuration: TimeInterval? { windowDuration ?? kind.defaultDuration }

    /// Percent left; nil when the page doesn't say, or nothing was read since the reset.
    public var percentLeft: Int? {
        switch capacity {
        case .known(let percent): max(0, percent)
        case .exhausted: 0
        case .unknown: nil
        }
    }

    public var isUsedUp: Bool { percentLeft == 0 }

    /// When the reset has surely happened: the reset itself, or the end of its day when only the
    /// date is known. Warnings count down to `resetAt`; only "it has reset" waits for this.
    public func resetCertainBy(zone: TimeZone = .current) -> Date? {
        resetAt.map { resetTimeShown ? $0 : zone.startOfDay($0, plusDays: 1) }
    }

    /// True once the number surely belongs to a cycle that has ended.
    public func resetHasPassed(now: Date, zone: TimeZone = .current) -> Bool {
        resetCertainBy(zone: zone).map { $0 <= now } ?? false
    }
}

/// A limit's latest reading and how its reset repeats. Screens show `at(now)`.
public struct WindowState: Equatable, Sendable {
    public let window: UsageWindow
    public let cadence: ResetCadence

    public func at(_ now: Date, zone: TimeZone = .current) -> UsageWindow {
        CyclePolicy.current(window, cadence, now: now, zone: zone)
    }
}
