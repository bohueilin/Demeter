import DemeterCore
import SwiftUI

struct SettingsPage: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @State private var isDeleting = false
    private static let address = "bohueilin@gmail.com"

    var body: some View {
        List {
            Group {
                reminders
                Section {
                    NavigationLink("Automatic updates", value: Page.automaticUpdates)
                    NavigationLink("Faster ways to update", value: Page.fasterWays)
                    NavigationLink("Add the widget", value: Page.addWidget)
                } header: {
                    SectionTitle("Quick access")
                }
                Section {
                    NavigationLink("Recent imports", value: Page.recentImports)
                    NavigationLink("History", value: Page.history(toolId: nil))
                    ShareLink("Export", item: Export(data: model.data), preview: SharePreview("Demeter numbers"))
                    Button("Delete everything", systemImage: "trash") { isDeleting = true }
                } header: {
                    SectionTitle("Your data")
                }
                Section {
                    Link("Privacy policy", destination: URL(string: "https://github.com/bohueilin/Demeter/blob/main/docs/app-store/PRIVACY_POLICY.md")!)
                    Button("Report a problem") {
                        openURL(report) { opened in
                            if !opened { model.message = .init(text: "No mail app opened. Write to \(Self.address)") }
                        }
                    }
                    LabeledContent("Version") {
                        Text(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "").foregroundStyle(Color.quiet)
                    }
                } header: {
                    SectionTitle("About")
                } footer: {
                    SectionText("Named after the goddess of the harvest: gather it before it's gone.\n\n\(independence)")
                }
            }
            .listRowBackground(Color.card)
        }
        .pageLook()
        .navigationTitle("Settings")
        .navigationBarTitleDisplayMode(.inline)
        .messageBar()
        .alert("Delete everything?", isPresented: $isDeleting) {
            Button("Delete everything") {
                model.path = []
                model.forgetMac()
                model.change { $0.deleteAll() }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Your tools, numbers, reminders and history are deleted from this iPhone. This can't be undone.")
        }
    }

    /// What a report needs to be useful, and nothing about the person's tools or numbers.
    private var report: URL {
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        let device = UIDevice.current
        let mac = model.data.mac.map { mac in
            let problems = [mac.refusal] + mac.tools.map(\.detail)
            return "\nAutomatic updates: on. " + problems.compactMap { $0 }.joined(separator: " ")
        } ?? ""
        var mail = URLComponents()
        mail.scheme = "mailto"
        mail.path = Self.address
        mail.queryItems = [
            URLQueryItem(name: "subject", value: "Demeter for iPhone: a problem"),
            URLQueryItem(name: "body", value: "What went wrong?\n\n\n\nDemeter \(version), \(device.systemName) \(device.systemVersion)\(mac)"),
        ]
        return mail.url!
    }

    private var reminders: some View {
        Section {
            PermissionNotice()
            // Shows off without permission, as no reminder would come.
            Toggle("Set reminders for me", isOn: Binding { model.data.autoReminders && model.canNotify } set: { on in
                model.change { $0.autoReminders = on }
                if on { Task { await model.askToNotify() } }
            })
            .disabled(model.permission == .denied)
            Button("Send a test reminder") { Task { await model.sendTestReminder() } }
                .disabled(model.permission == .denied)
        } header: {
            SectionTitle("Reminders")
        } footer: {
            SectionText("For each new weekly or monthly limit: one day before it resets, and when it has. The bell next to a tool changes them.")
        }
    }
}

/// Everything Demeter keeps, as one readable file.
private struct Export: Transferable {
    let data: DemeterData

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .json) { export in
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
            encoder.dateEncodingStrategy = .iso8601
            return try encoder.encode(export.data)
        }
        .suggestedFileName("Demeter.json")
    }
}

/// The two ways to skip choosing pictures in Demeter.
struct FasterWaysPage: View {
    @Environment(\.openURL) private var openURL

    var body: some View {
        GuidePage("Faster ways to update") {
            Guide("Share a screenshot") {
                Step(1, "Take a screenshot of a usage page")
                Step(2, "Tap its small preview, then Share", "Or share it later from Photos.")
                Step(3, "Choose Demeter", "If it isn't in the row of apps, tap More at the end.")
            }
            Guide("One gesture", "The Shortcuts app can take the screenshot and hand it to Demeter.") {
                Step(1, "Make a new shortcut") {
                    Button("Open Shortcuts") { openURL(URL(string: "shortcuts://create-shortcut")!) }.frame(minHeight: 44)
                }
                Step(2, "Add the action \"Take Screenshot\"")
                Step(3, "Under it, add \"Read usage screenshot\"", "That one is Demeter's. It uses the screenshot from the step above.")
                Step(4, "Give it a gesture", "Back Tap: in the Settings app, go to Accessibility, Touch, Back Tap, and choose your shortcut.\n\nAction button, on iPhones that have one: in the Settings app, go to Action Button, Shortcut.")
            }
            Text("Then open a usage page and use the gesture. Demeter says what it saved.").foregroundStyle(Color.quiet)
        }
    }
}

struct AddWidgetPage: View {
    var body: some View {
        GuidePage("Add the widget") {
            Text("The widget shows which tool to use next, without opening Demeter.").foregroundStyle(Color.quiet)
            Guide("Home Screen") {
                Step(1, "Touch and hold an empty spot")
                Step(2, "Tap Edit, then Add Widget")
                Step(3, "Search for Demeter and add it")
            }
            Guide("Lock Screen") {
                Step(1, "Touch and hold the Lock Screen")
                Step(2, "Tap Customize, then Lock Screen")
                Step(3, "Tap the widgets and choose Demeter")
            }
        }
    }
}

struct GuidePage<Content: View>: View {
    let title: String
    let content: Content

    init(_ title: String, @ViewBuilder content: () -> Content) {
        self.title = title
        self.content = content()
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 28) { content }.padding(20).frame(maxWidth: .infinity, alignment: .leading)
        }
        .pageLook()
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct Guide<Content: View>: View {
    let title: String
    let detail: String?
    let steps: Content

    init(_ title: String, _ detail: String? = nil, @ViewBuilder steps: () -> Content) {
        self.title = title
        self.detail = detail
        self.steps = steps()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.title2.bold()).accessibilityAddTraits(.isHeader)
                if let detail { Text(detail).foregroundStyle(Color.quiet) }
            }
            steps
        }
    }
}

/// What the last week's pictures and pasted texts saved, each with Undo.
struct RecentImportsPage: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let imports = model.data.recentImports(since: model.now.addingTimeInterval(-7 * 86_400))
        List {
            Section {
                if imports.isEmpty { Text("Nothing to undo from the last 7 days.") }
                ForEach(imports) { one in
                    VStack(alignment: .leading, spacing: 4) {
                        Text(one.nickname).font(.headline)
                        Text(one.describe(now: model.now)).font(.subheadline).foregroundStyle(Color.quiet)
                        Button("Undo") { model.change { $0.undoImport(one.id) } }
                            .buttonStyle(.borderless).fontWeight(.semibold).frame(minWidth: 44, minHeight: 44, alignment: .leading)
                            .accessibilityLabel("Undo \(one.nickname)")
                    }
                }
            } footer: {
                if !imports.isEmpty { SectionText("Undo brings back the numbers from before.") }
            }
            .listRowBackground(Color.card)
        }
        .pageLook()
        .navigationTitle("Recent imports")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// What Demeter did and why, newest first: for one tool, or for everything.
struct HistoryPage: View {
    let toolId: String?
    @Environment(AppModel.self) private var model

    var body: some View {
        let events = model.data.history.reversed().filter { toolId == nil || $0.accountId == toolId }.prefix(50)
        List {
            Group {
                if events.isEmpty { Text("Nothing yet.") }
                ForEach(events) { event in
                    let name = toolId == nil ? event.accountId.flatMap { model.data.account($0)?.nickname } : nil
                    VStack(alignment: .leading, spacing: 2) {
                        Text(event.message).font(.subheadline)
                        Text([name, TimeFormat.agoPhrase(event.at, now: model.now)].compactMap { $0 }.joined(separator: " · "))
                            .font(.footnote).foregroundStyle(Color.quiet)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
            .listRowBackground(Color.card)
        }
        .pageLook()
        .navigationTitle("History")
        .navigationBarTitleDisplayMode(.inline)
    }
}
