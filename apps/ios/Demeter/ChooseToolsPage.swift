import DemeterCore
import SwiftUI

/// Pick the tools you use, several at once. Only a second account of the same tool needs a name.
struct ChooseToolsPage: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var textSize
    @State private var chosen: Set<Provider> = []
    @State private var naming: Provider?
    @State private var name = ""

    var body: some View {
        List {
            Section {
                ForEach(Provider.allCases, id: \.self, content: row)
                    .listRowBackground(Color.card)
            } footer: {
                SectionText(independence)
            }
        }
        .pageLook()
        .navigationTitle("Choose your AI tools")
        .navigationBarTitleDisplayMode(.inline)
        .bottomBar {
            MainButton("Continue") {
                // In the order of the list, whatever order they were tapped in.
                let added = model.change { $0.addTools(Provider.allCases.filter(chosen.contains)) }
                if let added { model.path = [.update(toolId: added.count == 1 ? added[0] : nil)] }
            }
            .disabled(chosen.isEmpty)
        }
        .alert("Another \(naming?.displayLabel ?? "") account", isPresented: Binding { naming != nil } set: { if !$0 { naming = nil } }, presenting: naming) { tool in
            TextField("Its name, like Work", text: $name)
            Button("Add") {
                // The tools already ticked are added with it. Adding them first also removes any examples.
                let added = model.change { data in
                    data.addTools(Provider.allCases.filter(chosen.contains)) + [data.addAccount(tool, name: name)].compactMap { $0 }
                }
                if let added { model.path = [.update(toolId: added.count == 1 ? added[0] : nil)] }
            }
            .disabled(name.allSatisfy(\.isWhitespace))
            Button("Cancel", role: .cancel) {}
        }
    }

    private func row(_ tool: Provider) -> some View {
        // Examples don't count: real tools replace them.
        let isAdded = model.data.accounts.contains { $0.provider == tool && !$0.isSample }
        let isFull = isAdded && !model.data.canAddAccount(tool)
        let isLarge = textSize.isAccessibilitySize
        let layout = isLarge ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 14))
        return Button {
            if isAdded {
                name = ""
                naming = tool
            } else {
                chosen.formSymmetricDifference([tool])
            }
        } label: {
            layout {
                if !isLarge { ToolBadge(provider: tool) }
                VStack(alignment: .leading, spacing: 2) {
                    Text(tool.displayLabel).font(.headline).lineLimit(1).minimumScaleFactor(0.7)
                    if isAdded {
                        Text(isFull ? "Added" : "Added. Tap to add another account.").font(.subheadline).foregroundStyle(Color.quiet)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if !isAdded {
                    Image(systemName: chosen.contains(tool) ? "checkmark.circle.fill" : "circle")
                        .font(.title2).foregroundStyle(chosen.contains(tool) ? Color.harvest : .quiet)
                        .accessibilityHidden(true)
                }
            }
            .padding(.vertical, 6)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .disabled(isFull)
        .accessibilityAddTraits(chosen.contains(tool) ? .isSelected : [])
    }
}

let independence = "Demeter is an independent app. It is not affiliated with OpenAI, Anthropic, Google, Perplexity or Meta, and it never signs in to your accounts."
