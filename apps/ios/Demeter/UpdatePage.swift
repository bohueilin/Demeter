import DemeterCore
import PhotosUI
import SwiftUI

/// The three steps that give Demeter its numbers, each doable from here.
struct UpdatePage: View {
    /// The tool to update, or nil for any of them.
    let toolId: String?
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @Environment(\.dynamicTypeSize) private var textSize
    @State private var picked: [PhotosPickerItem] = []

    var body: some View {
        let tools = model.data.accounts.filter { toolId == nil || $0.id == toolId }
        let isFirstTime = !tools.contains { model.limits[$0.id] != nil }
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                Step(1, "Open the usage page", isFirstTime ? (tools.count > 1 ? "One is enough to start. " : "") + "You may need to sign in there." : nil) {
                    ForEach(Provider.allCases.filter { tool in tools.contains { $0.provider == tool } }, id: \.self, content: openRow)
                }
                Step(
                    2, "Take a screenshot there",
                    "Press the side button and volume up together, or the side and Home buttons. It should show a percentage and a reset date, and be saved to Photos."
                )
                Step(3, "Come back here and choose it", tools.count > 1 ? "You can choose several at once." : nil) { choose(tools) }
                VStack(alignment: .leading, spacing: 4) {
                    Text("Faster next time").font(.headline).accessibilityAddTraits(.isHeader)
                    Text("Share a screenshot straight to Demeter, or take and read it with one gesture.")
                        .font(.subheadline).foregroundStyle(Color.quiet)
                    Button("Show me how") { model.path.append(.fasterWays) }.frame(minHeight: 44)
                    if model.data.mac == nil {
                        Text("Have a Mac? It can send some of these numbers by itself.").font(.subheadline).foregroundStyle(Color.quiet)
                        Button("Set up automatic updates") { model.path.append(.automaticUpdates) }.frame(minHeight: 44)
                    }
                }
                .padding(.top, 4)
            }
            .padding(20)
        }
        .pageLook()
        .navigationTitle(title(tools, isFirstTime))
        .navigationBarTitleDisplayMode(.inline)
        .messageBar()
        .onChange(of: picked) {
            guard !picked.isEmpty else { return }
            let pictures = picked
            picked = []
            Task { await model.readPictures(pictures, for: toolId) }
        }
    }

    private func title(_ tools: [MonitoredAccount], _ isFirstTime: Bool) -> String {
        if isFirstTime { return "Add my numbers" }
        return toolId == nil ? "Update my numbers" : "Update \(tools.first?.nickname ?? "")"
    }

    private func openRow(_ tool: Provider) -> some View {
        let isLarge = textSize.isAccessibilitySize
        let layout = isLarge ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 12))
        return layout {
            if !isLarge { ToolBadge(provider: tool, size: 36) }
            VStack(alignment: .leading, spacing: 2) {
                Text(tool.displayLabel).lineLimit(1).minimumScaleFactor(isLarge ? 0.7 : 1)
                if let hint = hint(tool) { Text(hint).font(.footnote).foregroundStyle(Color.quiet).fixedSize(horizontal: false, vertical: true) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Button { openURL(tool.usageURL) } label: { Text("Open").fontWeight(.semibold).frame(minHeight: 30) }
                .buttonStyle(.bordered).buttonBorderShape(.capsule)
                .accessibilityLabel("Open \(tool.displayLabel)'s usage page")
        }
        .padding(.top, 8)
    }

    /// Where to look, for the tools whose page isn't obvious once opened.
    private func hint(_ tool: Provider) -> String? {
        switch tool {
        case .openai: "The page may say Codex. The limit is the same for ChatGPT."
        case .muse: "Then tap Settings"
        default: nil
        }
    }

    private func choose(_ tools: [MonitoredAccount]) -> some View {
        let label = MainButtonLabel("Choose screenshots")
        return VStack(alignment: .leading, spacing: 8) {
            if let reading = model.reading {
                ReadingProgress(reading: reading)
            } else {
                // The original file, as a converted copy can lose the date it was taken.
                PhotosPicker(selection: $picked, maxSelectionCount: 10, matching: .images, preferredItemEncoding: .current) { label }
                .mainButtonStyle()
            }
            if tools.count == 1 {
                Button("Type it in instead") { typeIn(tools[0]) }.frame(minHeight: 44)
            } else {
                Menu("Type it in instead") {
                    ForEach(tools) { tool in Button(tool.nickname) { typeIn(tool) } }
                }
                .frame(minHeight: 44)
            }
        }
        .padding(.top, 10)
    }

    private func typeIn(_ tool: MonitoredAccount) {
        model.sheet = .typeIn(toolId: tool.id, limitId: Ranking.lead(model.limits[tool.id] ?? [], now: model.now)?.id)
    }
}

struct ReadingProgress: View {
    let reading: AppModel.Reading

    var body: some View {
        ProgressView(value: Double(reading.done), total: Double(reading.total)) {
            Text(reading.total == 1 ? "Reading your picture…" : "Reading picture \(min(reading.done + 1, reading.total)) of \(reading.total)…")
        }
        .padding(.vertical, 8)
    }
}
