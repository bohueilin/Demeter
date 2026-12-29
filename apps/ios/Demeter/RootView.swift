import DemeterCore
import SwiftUI

/// Everywhere the navigation can go from the first page.
enum Page: Hashable {
    case chooseTools
    case update(toolId: String?)
    case tool(String)
    case review
    case settings
    case automaticUpdates
    case fasterWays
    case addWidget
    case recentImports
    case history(toolId: String?)

    var toolId: String? {
        switch self {
        case .tool(let id): id
        case .update(let id), .history(let id): id
        default: nil
        }
    }
}

enum Sheet: Identifiable, Hashable {
    /// No `limitId` means a new limit.
    case typeIn(toolId: String, limitId: String?)
    case reminders(limitId: String)

    var id: Self { self }
}

struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var phase

    var body: some View {
        @Bindable var model = model
        Group {
            if let problem = model.problem {
                ProblemPage(problem: problem)
            } else {
                NavigationStack(path: $model.path) {
                    Group {
                        // A picture can arrive through the share sheet before any tool was chosen.
                        if model.data.accounts.isEmpty && model.waiting.isEmpty {
                            WelcomePage()
                        } else if model.data.mac == nil {
                            TodayPage()
                        } else {
                            TodayPage().refreshable { await model.updateFromMac() }
                        }
                    }
                    .navigationDestination(for: Page.self, destination: page)
                }
                .sheet(item: $model.sheet, content: sheet)
            }
        }
        .tint(.harvest)
        .task(id: phase) {
            guard phase == .active else { return }
            await model.becameActive()
            await model.keepTime()
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.significantTimeChangeNotification)) { _ in model.load() }
        .onReceive(NotificationCenter.default.publisher(for: .NSSystemTimeZoneDidChange)) { _ in model.load() }
    }

    @ViewBuilder private func page(_ page: Page) -> some View {
        switch page {
        case .chooseTools: ChooseToolsPage()
        case .update(let id): UpdatePage(toolId: id)
        case .tool(let id): ToolPage(id: id)
        case .review: ReviewPage()
        case .settings: SettingsPage()
        case .automaticUpdates: AutomaticUpdatesPage()
        case .fasterWays: FasterWaysPage()
        case .addWidget: AddWidgetPage()
        case .recentImports: RecentImportsPage()
        case .history(let id): HistoryPage(toolId: id)
        }
    }

    @ViewBuilder private func sheet(_ sheet: Sheet) -> some View {
        Group {
            switch sheet {
            case .typeIn(let toolId, let limitId): TypeInSheet(toolId: toolId, limitId: limitId)
            case .reminders(let limitId): ReminderSheet(limitId: limitId)
            }
        }
        .tint(.harvest)
    }
}

/// Demeter's file can't be read or saved. Nothing is shown in its place, as it might be wrong.
struct ProblemPage: View {
    let problem: AppModel.Problem
    @Environment(AppModel.self) private var model
    @State private var startingOver = false

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                Image(systemName: "exclamationmark.triangle").font(.largeTitle).foregroundStyle(Color.harvest).accessibilityHidden(true)
                Text(title).font(.title2.bold()).accessibilityAddTraits(.isHeader)
                Text(detail).foregroundStyle(Color.quiet)
                MainButton("Try again") { model.load() }.padding(.top, 8)
                if problem == .unreadable {
                    Button("Start over") { startingOver = true }.frame(minHeight: 44)
                }
            }
            .multilineTextAlignment(.center)
            .padding(24)
            .frame(maxWidth: .pageWidth)
            .frame(maxWidth: .infinity)
        }
        .defaultScrollAnchor(.center, for: .alignment)
        .background(Color.page)
        .alert("Start over?", isPresented: $startingOver) {
            Button("Delete and start over") { model.startOver() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Your tools, numbers and reminders are deleted from this iPhone. This can't be undone.")
        }
    }

    private var title: String {
        switch problem {
        case .unreadable: "Demeter can't read your numbers"
        case .newerVersion: "Update Demeter"
        case .notSaved: "That wasn't saved"
        }
    }

    private var detail: String {
        switch problem {
        case .unreadable: "Its file can't be opened. Nothing was changed. Try again, or restart your iPhone."
        case .newerVersion: "Your numbers were saved by a newer version. Update Demeter in the App Store to see them."
        case .notSaved: "Your last change couldn't be saved. Check that your iPhone has free space, then try again."
        }
    }
}
