import DemeterCore
import OSLog
import PhotosUI
import SwiftUI
import UserNotifications
import WidgetKit

/// What the screens show, and the only way they change it.
@MainActor @Observable
final class AppModel {
    static let shared = AppModel()

    private(set) var data = DemeterData()
    /// The moment every countdown and age on screen is counted from.
    private(set) var now = Date()
    /// Set when Demeter's file can't be read or saved; it takes the place of every page.
    private(set) var problem: Problem?
    /// The pictures being read; nil when none are.
    private(set) var reading: Reading?
    private(set) var isReadingMac = false
    /// A Mac whose code the person has still to compare.
    var macPairing: MacPairing?
    /// Why the Mac's file couldn't be read, or wasn't used before a Mac was paired.
    var macProblem: String?
    var permission = UNAuthorizationStatus.notDetermined
    /// iOS was told to ask for permission, but the person saw no question.
    private(set) var couldNotAsk = false
    var message: Message?
    var path: [Page] = []
    var sheet: Sheet?

    private var rescheduling: Task<Void, Never>?

    enum Problem { case unreadable, newerVersion, notSaved }

    struct Reading: Equatable {
        var done = 0
        let total: Int
    }

    /// Something to say once; `undo` is what its Undo button takes back.
    struct Message: Identifiable {
        let id = UUID()
        let text: String
        var undo: [PicturesOutcome.Saved] = []
    }

    init() {
        #if DEBUG
        startTestDataIfAsked()
        #endif
        load()
    }

    var limits: [String: [UsageWindow]] { data.limits(now: now) }
    /// Pictures that need a look.
    var waiting: [PendingImport] { data.waiting(now: now) }

    /// Whether iOS shows Demeter's reminders. Without it, no screen may say that a reminder is on.
    var canNotify: Bool { permission == .authorized || permission == .provisional }

    // MARK: The file

    /// Reads the file again: the widget, the share extension or a Shortcut may have written to it.
    func load() {
        do {
            show(try SharedStore.store.read())
        } catch {
            sheet = nil
            problem = error as? DemeterStoreError == .newerVersion ? .newerVersion : .unreadable
        }
    }

    /// Also updates the widgets, and returns once iOS has the new reminders.
    func loadAndSetReminders() async {
        load()
        await rescheduling?.value
    }

    /// Saves a change to the data. Nil when it couldn't be saved.
    @discardableResult
    func change<Result>(_ work: (inout DemeterData) -> Result) -> Result? {
        do {
            var changed = data
            let result = try SharedStore.store.update { stored in
                let result = work(&stored)
                changed = stored
                return result
            }
            show(changed)
            return result
        } catch {
            sheet = nil
            problem = switch error as? DemeterStoreError {
            case .newerVersion: .newerVersion
            case .unreadable: .unreadable
            case nil: .notSaved
            }
            return nil
        }
    }

    /// Shows the data, and brings the waiting reminders and the widgets in line with it.
    private func show(_ latest: DemeterData) {
        data = latest
        now = Date()
        problem = nil
        // A page about a tool that is gone has nothing to show.
        if let gone = path.firstIndex(where: { $0.toolId.map { data.account($0) == nil } ?? false }) { path.removeSubrange(gone...) }

        let wanted = data.pendingNotifications(now: now)
        let earlier = rescheduling
        earlier?.cancel()
        // One at a time and in order, so an older list can never be the last one written.
        rescheduling = Task {
            await earlier?.value
            if !Task.isCancelled { await Reminders.replaceWaiting(with: wanted) }
        }
        WidgetCenter.shared.reloadAllTimelines()
    }

    /// Removes a file that can't be read, to begin again.
    func startOver() {
        MacFolder.forget()
        try? FileManager.default.removeItem(at: SharedStore.store.url)
        path = []
        load()
    }

    // MARK: Time

    func becameActive() async {
        load()
        UNUserNotificationCenter.current().removeAllDeliveredNotifications() // the app says it better
        permission = await Reminders.permission()
        Task { await readMac() } // iCloud can take a few seconds
    }

    /// Runs while Demeter is on screen.
    func keepTime() async {
        while !Task.isCancelled {
            now = Date()
            try? await Task.sleep(for: .seconds(60 - now.timeIntervalSince1970.truncatingRemainder(dividingBy: 60)))
        }
    }

    // MARK: Reminders

    /// Turns one reminder time of a limit on or off, asking for permission if iOS was never asked.
    func setLead(_ lead: Int, on: Bool, for limit: UsageWindow) async {
        change { data in
            if canNotify {
                data.toggleLead(lead, for: limit)
            } else {
                // Every time showed as off, so the one just chosen is the only one wanted.
                var rule = data.rule(forWindow: limit.id) ?? ReminderRule(accountId: limit.accountId, windowId: limit.id, leadMinutes: [])
                rule.leadMinutes = [lead]
                rule.enabled = true
                data.saveRule(rule)
            }
        }
        if on { await askToNotify() }
    }

    func askToNotify() async {
        guard permission == .notDetermined else { return }
        do {
            _ = try await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])
        } catch {
            Logger().error("authorization request failed: \(error, privacy: .public)")
        }
        permission = await Reminders.permission()
        couldNotAsk = permission == .notDetermined // also happens without an error
        load() // iOS refused every reminder until now
    }

    func sendTestReminder() async {
        await askToNotify()
        if canNotify { await Reminders.sendTest() }
    }

    func openTool(_ id: String) {
        guard data.account(id) != nil else { return }
        sheet = nil
        path = [.tool(id)]
    }

    // MARK: Automatic updates

    /// Reads the file the Mac left in iCloud Drive. Returns once the widgets and reminders follow it.
    /// Nil when automatic updates aren't set up, or the reading failed.
    @discardableResult
    func readMac() async -> MacReading? {
        guard data.mac != nil || MacFolder.isChosen, !isReadingMac else { return nil }
        MacFolder.askForNextRead()
        isReadingMac = true
        defer { isReadingMac = false }
        do {
            let file = try await MacFolder.read()
            guard MacFolder.isChosen else { return nil } // turned off meanwhile
            let outcome = change { $0.readMacFile(file) }
            macPairing = if case .newMac(let pairing) = outcome { pairing } else { nil }
            macProblem = if case .refused(let why) = outcome, data.mac == nil { why } else { nil }
            await rescheduling?.value
            return outcome
        } catch {
            macProblem = error.message
            return nil
        }
    }

    /// For a person who asked for it: also says what came of it.
    func updateFromMac() async {
        let outcome = await readMac()
        message = (outcome?.message ?? macProblem).map { Message(text: $0) }
    }

    func chooseMacFolder(_ folder: URL) async {
        do {
            try MacFolder.choose(folder)
            await readMac()
        } catch {
            macProblem = MacFolder.Problem.cannotOpen.message
        }
    }

    func pairMac(_ pairing: MacPairing) async {
        change { $0.pairMac(pairing) }
        macPairing = nil
        await updateFromMac()
    }

    func forgetMac() {
        MacFolder.forget()
        macPairing = nil
        macProblem = nil
        change { $0.forgetMac() }
    }

    // MARK: Pictures

    func readPictures(_ picked: [PhotosPickerItem], for toolId: String?) async {
        guard reading == nil, !picked.isEmpty else { return }
        reading = Reading(total: picked.count)
        var pictures: [DemeterCore.Picture] = []
        for item in picked {
            let file = try? await item.loadTransferable(type: Data.self)
            let picture = if let file { await PictureReader.read(file) } else { DemeterCore.Picture.unreadable }
            pictures.append(picture)
            reading?.done += 1
        }
        reading = nil
        save(pictures, for: toolId)
    }

    func save(_ pictures: [DemeterCore.Picture], for toolId: String?) {
        guard let outcome = change({ $0.savePictures(pictures, accountId: toolId) }) else { return }
        message = outcome.message.map { Message(text: $0, undo: outcome.saved) }
        // The person may have gone elsewhere while the pictures were read.
        guard case .update = path.last, outcome.needReview > 0 || !outcome.saved.isEmpty else { return }
        path.removeLast()
        if outcome.needReview > 0 { path.append(.review) }
    }

    func undo(_ message: Message) {
        change { $0.undo(message.undo) }
        self.message = nil
    }
}

#if DEBUG
/// UI tests start from a new, empty folder, with or without the example in it.
@MainActor private func startTestDataIfAsked() {
    let arguments = ProcessInfo.processInfo.arguments
    let samples = arguments.contains("-uitest-samples")
    guard samples || arguments.contains("-uitest-empty") else { return }
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    setenv("DEMETER_DATA_DIR", folder.path, 1) // read by SharedStore
    if samples { try? SharedStore.store.update { $0.addSamples() } }
}
#endif
