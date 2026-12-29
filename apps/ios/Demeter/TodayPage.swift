import DemeterCore
import SwiftUI

/// The one question Demeter answers: which AI tool to use next. The red card says it; the rest of
/// the list is what comes after.
struct TodayPage: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let (now, limits) = (model.now, model.limits)
        let order = Ranking.byUrgency(model.data.accounts, limits, now: now)
        let next = Ranking.nextToUse(order, limits, now: now)
        let others = order.filter { $0.id != next?.id }
        let ranked = others.filter(Ranking.isRanked)
        let unranked = others.filter { !Ranking.isRanked($0) }

        List {
            if let reading = model.reading { Section { ReadingProgress(reading: reading) }.listRowBackground(Color.card) }
            Section {
                if let next, let limit = Ranking.currentLead(limits[next.id] ?? [], now: now) {
                    UseNextCard(tool: next, limit: limit, line: Words.leadLine(limit, of: limits[next.id] ?? [], now: now))
                } else if order.isEmpty {
                    CalmCard(title: "Which AI tools do you use?", line: "Add them, and Demeter tells you which one to use next.")
                } else {
                    let calm = Words.nothingToRush(order, limits, now: now)
                    CalmCard(title: calm.title, line: calm.line)
                }
            }
            TodayNotice()
            if !ranked.isEmpty {
                Section { rows(ranked, limits) } header: { SectionTitle(next == nil ? "Your tools" : "After that") }
            }
            if !unranked.isEmpty {
                Section { rows(unranked, limits) } header: { SectionTitle("Tracked, never suggested") }
            }
        }
        .listSectionSpacing(16)
        .pageLook()
        .navigationTitle("Demeter")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button("Add a tool", systemImage: "plus") { model.path.append(.chooseTools) }
                Button("Settings", systemImage: "gearshape") { model.path.append(.settings) }
            }
        }
        .bottomBar {
            if order.isEmpty {
                MainButton("Choose my tools") { model.path.append(.chooseTools) }
            } else {
                MainButton(limits.isEmpty ? "Add my numbers" : "Update my numbers") { model.path.append(.update(toolId: nil)) }
            }
        }
    }

    private func rows(_ tools: [MonitoredAccount], _ limits: [String: [UsageWindow]]) -> some View {
        ForEach(tools) { ToolRow(tool: $0, limits: limits[$0.id] ?? []) }.listRowBackground(Color.card)
    }
}

/// The one thing to act on. Nothing else in Demeter is red.
private struct UseNextCard: View {
    let tool: MonitoredAccount
    let limit: UsageWindow
    let line: String
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @Environment(\.dynamicTypeSize) private var textSize
    private var isCurrent: Bool { FreshnessPolicy.isCurrent(limit, now: model.now) }
    /// The Mac reads Antigravity's limit, which Gemini's usage page doesn't show.
    private var onlyMacKnows: Bool { !isCurrent && limit.source == .mac && tool.provider == .google }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Button { model.path.append(.tool(tool.id)) } label: { summary.contentShape(.rect) }
                .buttonStyle(.plain)
                .accessibilityAddTraits(.isHeader)
            Button {
                if onlyMacKnows { model.path.append(.automaticUpdates) } else { openURL(isCurrent ? tool.provider.homeURL : tool.provider.usageURL) }
            } label: {
                Text(onlyMacKnows ? "Check automatic updates" : "Open \(tool.provider.displayLabel)").font(.headline).foregroundStyle(Color.useNext)
                    .padding(.vertical, 8).frame(maxWidth: .infinity, minHeight: 50).background(.white, in: .capsule)
            }
            .buttonStyle(.plain)
        }
        .foregroundStyle(.white)
        .overlay(alignment: .topTrailing) { Bell(limit: limit, name: tool.nickname).tint(.white).offset(x: 10) }
        .listRowInsets(EdgeInsets(top: 18, leading: 20, bottom: 20, trailing: 20))
        .listRowBackground(Color.useNext)
    }

    private var amount: some View { AmountText(limit.percentLeft ?? 0, size: 46, relativeTo: .largeTitle).font(.title3) }
    private var age: some View { Text(checked(limit, now: model.now)).font(.subheadline) }

    private var summary: some View {
        VStack(alignment: .leading, spacing: 10) {
            let isLarge = textSize.isAccessibilitySize
            let heading = isLarge ? AnyLayout(VStackLayout(alignment: .leading, spacing: 10)) : AnyLayout(HStackLayout(spacing: 12))
            heading {
                ToolBadge(provider: tool.provider, size: 44, onRed: true)
                Text(Words.nextTitle(tool.nickname, limit, now: model.now)).font(.title2.bold())
                    .padding(.trailing, isLarge ? 0 : 40) // the bell stands there
            }
            .frame(minHeight: 44)
            // Side by side when both fit on one line.
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    amount
                    Spacer(minLength: 0)
                    age
                }
                VStack(alignment: .leading, spacing: 0) {
                    amount
                    age
                }
            }
            AmountBar(percent: limit.percentLeft ?? 0, color: .white, track: .white.opacity(0.3), height: 8)
            VStack(alignment: .leading, spacing: 2) {
                Text(line).font(.headline)
                // An old number overstates what is left, so no pace is worked out from it.
                if let pace = isCurrent ? Words.paceLine(limit, now: model.now) : "You may have less by now." {
                    Text(pace).font(.subheadline)
                }
            }
        }
    }
}

/// "Screenshot 25 min ago"
func checked(_ limit: UsageWindow, now: Date) -> String {
    "\(limit.source.displayLabel) \(TimeFormat.agoPhrase(limit.observedAt, now: now))"
}

/// Stands where the red card would, when there is nothing to hurry about.
private struct CalmCard: View {
    let title: String
    let line: String

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(.title2.bold())
            Text(line).foregroundStyle(Color.quiet)
        }
        .padding(.vertical, 10)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
        .listRowBackground(Color.card)
    }
}

private struct ToolRow: View {
    let tool: MonitoredAccount
    let limits: [UsageWindow]
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @Environment(\.dynamicTypeSize) private var textSize

    /// Wraps as "Resets Mon, / in 4 days", not "Resets Mon, in 4 / days".
    private var line: String {
        let line = Words.toolLine(limits, now: model.now)
        guard let time = line.range(of: " in ", options: .backwards) else { return line }
        return line[..<time.lowerBound] + " in\u{00A0}" + line[time.upperBound...].replacingOccurrences(of: " ", with: "\u{00A0}")
    }

    var body: some View {
        let isLarge = textSize.isAccessibilitySize
        let limit = Ranking.currentLead(limits, now: model.now)
        let percent = limit?.percentLeft
        let isWaiting = Ranking.blockedBy(limits, now: model.now) != nil // some left, but not to use now
        let layout = isLarge ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 4))
        layout {
            Button { model.path.append(.tool(tool.id)) } label: {
                VStack(alignment: .leading, spacing: 8) {
                    let columns = isLarge ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 12))
                    columns {
                        ToolBadge(provider: tool.provider)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(tool.nickname).font(.headline)
                            Text(line).font(.subheadline).foregroundStyle(Color.quiet)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        if let limit, let percent {
                            VStack(alignment: isLarge ? .leading : .trailing, spacing: 0) {
                                AmountText(percent, size: 22, relativeTo: .title2).font(.subheadline)
                                Text(TimeFormat.agoPhrase(limit.observedAt, now: model.now)).font(.footnote).foregroundStyle(Color.quiet)
                            }
                            .layoutPriority(1)
                        }
                    }
                    if let limit, let percent {
                        AmountBar(percent: percent, color: isWaiting || Words.isOld(limit, now: model.now) ? .quiet : .harvest)
                    }
                }
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            // Never read, already reset, or rolled forward: nothing to show, only a number to ask for.
            if let limit, limit.projection == nil {
                Bell(limit: limit, name: tool.nickname).foregroundStyle(Color.quiet)
            } else {
                Button(limits.isEmpty ? "Add" : "Update") { model.path.append(.update(toolId: tool.id)) }
                    .buttonStyle(.borderless).fontWeight(.semibold).frame(minWidth: 44, minHeight: 44).padding(.trailing, isLarge ? 0 : 8)
                    .accessibilityLabel(limits.isEmpty ? "Add numbers for \(tool.nickname)" : "Update \(tool.nickname)")
            }
        }
        .listRowInsets(EdgeInsets(top: 12, leading: 16, bottom: 12, trailing: isLarge ? 16 : 8))
        .alignmentGuide(.listRowSeparatorLeading) { _ in 0 }
        .contextMenu {
            Button("Open \(tool.provider.displayLabel)", systemImage: "arrow.up.right") { openURL(tool.provider.homeURL) }
            Button("Update", systemImage: "camera.viewfinder") { model.path.append(.update(toolId: tool.id)) }
            Button("Type it in", systemImage: "keyboard") {
                model.sheet = .typeIn(toolId: tool.id, limitId: Ranking.lead(limits, now: model.now)?.id)
            }
        }
    }
}

/// The one thing Today may ask of the person, most important first. Never two at once: a page full
/// of requests hides the answer they came for.
private struct TodayNotice: View {
    @Environment(AppModel.self) private var model
    @SceneStorage("declinedReminders") private var declined = false
    @SceneStorage("declinedSilence") private var declinedSilence = 0.0 // when the Mac went quiet

    var body: some View {
        let waiting = model.waiting.count
        let own = model.data.accounts.filter { !$0.isSample }
        if waiting > 0 {
            notice(waiting == 1 ? "1 picture needs a look." : "\(waiting) pictures need a look.", "Look") { model.path.append(.review) }
        } else if own.count < model.data.accounts.count {
            if own.isEmpty {
                notice("These are examples.", "Use my own") { model.path.append(.chooseTools) }
            } else {
                notice("Some of these tools are examples.", "Remove them") { model.change { $0.removeSamples() } }
            }
        } else if let mac = model.data.mac, let silence = mac.silence(now: model.now), mac.lastHeardAt.timeIntervalSince1970 != declinedSilence {
            notice(silence, "Check", decline: { declinedSilence = mac.lastHeardAt.timeIntervalSince1970 }) { model.path.append(.automaticUpdates) }
        } else if model.permission == .notDetermined, !declined, model.data.rules.contains(where: \.enabled) {
            notice("Get a reminder before a limit resets?", "Turn on", decline: { declined = true }) {
                Task { await model.askToNotify() }
            }
        }
    }

    private func notice(_ text: String, _ action: String, decline: (() -> Void)? = nil, run: @escaping () -> Void) -> some View {
        Section {
            // Side by side when it fits, or else the buttons go under the text.
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    Text(text).fixedSize()
                    Spacer(minLength: 0)
                    buttons(action, decline, run)
                }
                VStack(alignment: .leading, spacing: 0) {
                    Text(text)
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 24) { buttons(action, decline, run) }
                        VStack(alignment: .leading, spacing: 0) { buttons(action, decline, run) }
                    }
                }
            }
            .buttonStyle(.borderless)
            .listRowBackground(Color.barTrack)
        }
    }

    @ViewBuilder private func buttons(_ action: String, _ decline: (() -> Void)?, _ run: @escaping () -> Void) -> some View {
        Button(action, action: run).fontWeight(.semibold).frame(minHeight: 44)
        if let decline { Button("Not now", action: decline).frame(minHeight: 44) }
    }
}
