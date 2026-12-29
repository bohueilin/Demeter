import AppIntents
import DemeterCore
import Foundation

/// "Read usage screenshot" in Shortcuts. After "Take Screenshot", one gesture (Back Tap or the Action
/// button) brings a number in without opening Demeter.
struct ReadScreenshotIntent: AppIntent {
    static let title: LocalizedStringResource = "Read usage screenshot"
    static let description = IntentDescription(
        "Reads what is left and when it resets from a screenshot of an AI tool's usage page, and saves it in Demeter.",
        searchKeywords: ["AI", "usage", "limit", "reset"]
    )
    static let openAppWhenRun = false

    @Parameter(title: "Screenshots", supportedContentTypes: [.image], inputConnectionBehavior: .connectToPreviousIntentResult)
    var screenshots: [IntentFile]

    @Parameter(
        title: "Just taken",
        description: "Turn this off for older pictures. Demeter then asks you when a picture doesn't say when it was taken.",
        default: true
    )
    var justTaken: Bool

    static var parameterSummary: some ParameterSummary {
        Summary("Read usage from \(\.$screenshots)") { \.$justTaken }
    }

    func perform() async throws -> some IntentResult & ReturnsValue<String> & ProvidesDialog {
        let startedAt = Date.now
        var pictures: [DemeterCore.Picture] = []
        for file in screenshots {
            pictures.append(await PictureReader.read(file.data, known: justTaken ? .init(at: startedAt) : nil))
        }
        let said = try? SharedStore.store.update { data in
            let now = Date.now
            return Self.say(data.savePictures(pictures, now: now), in: data, now: now)
        }
        guard let said else { throw FileProblem() }
        // Waited for here, because iOS may suspend Demeter as soon as this returns.
        await AppModel.shared.loadAndSetReminders()
        return .result(value: said, dialog: "\(said)")
    }

    /// "Claude updated. Checked just now: Weekly limit 72% left."
    private static func say(_ outcome: PicturesOutcome, in data: DemeterData, now: Date) -> String {
        let ids = outcome.saved.map(\.importId)
        // An import's time is saved in whole seconds, so it may lie just before `now`.
        let saved = data.recentImports(since: now - 1).filter { ids.contains($0.id) }
        let numbers = saved.map { (saved.count > 1 ? $0.nickname + ": " : "") + $0.describe(now: now) + "." }
        let review = switch outcome.needReview {
        case 0: ""
        case 1: "Demeter needs you to check \(outcome.saved.isEmpty ? "this one" : "one of these"). Open Demeter."
        default: "Demeter needs you to check \(outcome.needReview) of these. Open Demeter."
        }
        return ([outcome.message ?? ""] + numbers + [review]).filter { !$0.isEmpty }.joined(separator: " ")
    }
}

struct FileProblem: Error, CustomLocalizedStringResourceConvertible {
    let localizedStringResource: LocalizedStringResource = "Demeter couldn't open its numbers. Nothing was changed. Open Demeter to see more."
}

/// "Which AI next?" for Siri, Spotlight and Shortcuts.
struct NextToolIntent: AppIntent {
    static let title: LocalizedStringResource = "Which AI next?"
    static let description = IntentDescription("Says which of your AI tools to use next, what is left in it and when it resets.")
    static let openAppWhenRun = false

    func perform() async throws -> some IntentResult & ReturnsValue<String> & ProvidesDialog {
        guard let data = try? SharedStore.store.read() else { throw FileProblem() }
        let answer = Self.answer(data, now: .now)
        return .result(value: answer, dialog: "\(answer)")
    }

    static func answer(_ data: DemeterData, now: Date) -> String {
        if data.accounts.isEmpty { return "Open Demeter and add the AI tools you use first." }
        let limits = data.limits(now: now)
        let order = Ranking.byUrgency(data.accounts, limits, now: now)
        guard let next = Ranking.nextToUse(order, limits, now: now),
              let limit = Ranking.currentLead(limits[next.id] ?? [], now: now), let left = limit.percentLeft else {
            let calm = Words.nothingToRush(order, limits, now: now)
            return "\(calm.title). \(calm.line)"
        }
        let checked = TimeFormat.agoPhrase(limit.observedAt, now: now)
        let line = Words.leadLine(limit, of: limits[next.id] ?? [], now: now)
        return "\(Words.nextTitle(next.nickname, limit, now: now)). \(left)% left, checked \(checked). \(line)."
    }
}

/// "Update usage": reads the Mac's file now, for a Shortcut that runs at a time of the person's choosing.
struct UpdateUsageIntent: AppIntent {
    static let title: LocalizedStringResource = "Update usage"
    static let description = IntentDescription("Brings in the newest numbers your Mac sent. Needs automatic updates, set up in Demeter.")
    static let openAppWhenRun = false

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<String> & ProvidesDialog {
        let model = AppModel.shared
        model.load()
        if model.problem != nil { throw FileProblem() }
        let said = model.data.mac == nil
            ? "Set up automatic updates first: in Demeter, open Settings." : await model.readMac()?.message ?? model.macProblem ?? MacReading.nothingNew.message
        return .result(value: said, dialog: "\(said)")
    }
}

/// Reading a screenshot is left out: by voice it could only ask for a file. It is an action in Shortcuts.
struct DemeterShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: NextToolIntent(),
            phrases: [
                "What should I use next in \(.applicationName)",
                "Ask \(.applicationName) what to use next",
                "Ask \(.applicationName) which AI is next",
            ],
            shortTitle: "Which AI next?",
            systemImageName: "arrow.right.circle"
        )
        AppShortcut(
            intent: UpdateUsageIntent(),
            phrases: ["Update usage in \(.applicationName)", "Update my numbers in \(.applicationName)"],
            shortTitle: "Update usage",
            systemImageName: "arrow.clockwise"
        )
    }
}
