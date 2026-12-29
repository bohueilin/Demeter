import DemeterCore
import SwiftUI

/// One tool: the limit Today shows, large, then its other limits. Tap any of them to correct it.
struct ToolPage: View {
    let id: String
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @Environment(\.dynamicTypeSize) private var textSize
    @State private var isRenaming = false
    @State private var isRemoving = false
    @State private var name = ""

    var body: some View {
        // Nil only while the page closes, after the tool was removed.
        if let tool = model.data.account(id) { page(tool) }
    }

    private func page(_ tool: MonitoredAccount) -> some View {
        let recorded = model.limits[id] ?? []
        let limits = Ranking.upcoming(recorded, now: model.now) + Ranking.awaitingReading(recorded, now: model.now)
        let main = Ranking.lead(limits, now: model.now)
        let others = limits.filter { $0.id != main?.id }.sorted { ($0.resetAt ?? .distantFuture) < ($1.resetAt ?? .distantFuture) }

        return List {
            Section {
                Group {
                    if let main {
                        MainLimit(tool: tool, limit: main)
                    } else {
                        Text("No numbers yet. Add them from a screenshot of its usage page.").padding(.vertical, 8)
                    }
                    Button("Open \(tool.provider.displayLabel)", systemImage: "arrow.up.right") { openURL(tool.provider.homeURL) }
                        .frame(minHeight: 32)
                }
                .listRowBackground(Color.card)
            } footer: {
                if !Ranking.isRanked(tool) { SectionText("Demeter keeps \(tool.provider.displayLabel) last and never suggests it.") }
            }
            if !others.isEmpty {
                Section {
                    ForEach(others, content: otherRow).listRowBackground(Color.card)
                } header: {
                    SectionTitle("Other limits")
                }
            }
        }
        .pageLook()
        .navigationTitle(tool.nickname)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            Menu("More", systemImage: "ellipsis.circle") {
                // An example gets its own name once it holds real numbers.
                if !tool.isSample {
                    Button("Rename", systemImage: "pencil") {
                        name = tool.nickname
                        isRenaming = true
                    }
                }
                Button("Add another limit", systemImage: "plus") { model.sheet = .typeIn(toolId: id, limitId: nil) }
                Button("History", systemImage: "clock") { model.path.append(.history(toolId: id)) }
                Button("Remove from Demeter", systemImage: "trash") { isRemoving = true }
            }
        }
        .bottomBar {
            MainButton(main == nil ? "Add my numbers" : "Update my numbers") { model.path.append(.update(toolId: id)) }
        }
        .alert("Rename", isPresented: $isRenaming) {
            TextField("Name", text: $name)
            Button("Save") { model.change { $0.renameAccount(id, to: name) } }.disabled(name.allSatisfy(\.isWhitespace))
            Button("Cancel", role: .cancel) {}
        }
        .alert("Remove \(tool.nickname)?", isPresented: $isRemoving) {
            Button("Remove") { model.change { $0.deleteAccount(id) } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Its numbers, reminders and history are deleted from this iPhone. Your \(tool.provider.displayLabel) account itself is not touched.")
        }
    }

    private func otherRow(_ limit: UsageWindow) -> some View {
        let isLarge = textSize.isAccessibilitySize
        let hasReset = limit.resetHasPassed(now: model.now)
        let layout = isLarge ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
        return layout {
            Button { model.sheet = .typeIn(toolId: id, limitId: limit.id) } label: {
                layout {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(limit.label)
                        Text(hasReset ? Words.needsNumber : Words.resetLine(limit, now: model.now)).font(.subheadline).foregroundStyle(Color.quiet)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    if !hasReset, let percent = limit.percentLeft {
                        VStack(alignment: isLarge ? .leading : .trailing, spacing: 0) {
                            Text("\(percent)% left").fontWeight(.semibold)
                            Text(TimeFormat.agoPhrase(limit.observedAt, now: model.now)).font(.footnote).foregroundStyle(Color.quiet)
                        }
                        .layoutPriority(1)
                    }
                }
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .accessibilityHint("Opens it to correct the number")
            Bell(limit: limit, name: limit.label).foregroundStyle(Color.quiet)
        }
        .listRowInsets(EdgeInsets(top: 8, leading: 20, bottom: 8, trailing: isLarge ? 16 : 8))
    }
}

private struct MainLimit: View {
    let tool: MonitoredAccount
    let limit: UsageWindow
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(AppModel.self) private var model

    var body: some View {
        Button { model.sheet = .typeIn(toolId: tool.id, limitId: limit.id) } label: {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 12) {
                    if !textSize.isAccessibilitySize { ToolBadge(provider: tool.provider) }
                    Text(limit.label).font(.headline)
                }
                .frame(minHeight: 44)
                .padding(.trailing, 40) // the bell stands there
                if limit.resetHasPassed(now: model.now) {
                    Text(Words.needsNumber).font(.headline)
                } else {
                    numbers
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityHint("Opens it to correct the number")
        .overlay(alignment: .topTrailing) { Bell(limit: limit, name: tool.nickname).foregroundStyle(Color.quiet).offset(x: 10) }
        .padding(.vertical, 8)
    }

    @ViewBuilder private var numbers: some View {
        if let percent = limit.percentLeft {
            AmountText(percent, size: 46, relativeTo: .largeTitle).font(.title3)
            AmountBar(percent: percent, height: 8)
        }
        VStack(alignment: .leading, spacing: 2) {
            Text(Words.resetLine(limit, now: model.now)).font(.headline)
            Group {
                if let resetAt = limit.resetAt {
                    let date = TimeFormat.parsedResetLabel(resetAt, timeShown: limit.resetTimeShown)
                    Text(limit.projection == nil ? date : "Should reset again \(date)")
                }
                // An old number overstates what is left, so no pace is worked out from it.
                if Words.isOld(limit, now: model.now) {
                    if (limit.percentLeft ?? 0) > 0 { Text("You may have less by now.") }
                } else if let pace = Words.paceLine(limit, now: model.now) {
                    Text(pace)
                }
                if limit.projection == nil { Text("\(checked(limit, now: model.now)). Tap to correct it.").padding(.top, 6) }
            }
            .font(.subheadline).foregroundStyle(Color.quiet)
        }
    }
}
