import DemeterCore
import SwiftUI

/// Pictures Demeter read but wasn't sure about: what it read, why it asks, and Save or Don't save.
/// The page closes by itself once every picture has an answer.
struct ReviewPage: View {
    @Environment(AppModel.self) private var model
    @State private var discarding: PendingImport?

    var body: some View {
        List {
            if model.waiting.isEmpty {
                Text("Nothing is waiting. Pictures Demeter isn't sure about show up here.").listRowBackground(Color.card)
            }
            ForEach(model.waiting) { item in
                PendingSection(item: item) { discarding = item }.listRowBackground(Color.card)
            }
        }
        .pageLook()
        .navigationTitle("Is this right?")
        .navigationBarTitleDisplayMode(.inline)
        .messageBar()
        .onChange(of: model.waiting.isEmpty) { _, isDone in
            if isDone, model.path.last == .review { model.path.removeLast() }
        }
        // Discarding deletes the reading for good, and sits next to Save.
        .alert("Don't save these numbers?", isPresented: Binding { discarding != nil } set: { if !$0 { discarding = nil } }, presenting: discarding) { item in
            Button("Don't save") { model.change { $0.discardPending(item.id) } }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("What Demeter read is deleted. The picture itself stays in Photos.")
        }
    }
}

private struct PendingSection: View {
    let item: PendingImport
    let discard: () -> Void
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(AppModel.self) private var model
    /// A tool's id, or "" for a new one of the recognised kind; nil until chosen.
    @State private var chosen: String?
    @State private var showsAll = false

    var body: some View {
        let guess = item.provider
        // Only the recognised tool's accounts at first: saving one tool's page to another is never right.
        let choices = model.data.accounts.filter { showsAll || guess == nil || $0.provider == guess }
        let canAdd = guess.map(model.data.canAddAccount) ?? false
        // Chosen for the person only when there is one answer.
        let matching = choices.filter { $0.provider == guess }
        let target = chosen ?? (matching.count == 1 ? matching[0].id : choices.isEmpty && canAdd ? "" : nil)

        Section {
            HStack(spacing: 12) {
                if let guess, !textSize.isAccessibilitySize { ToolBadge(provider: guess) }
                VStack(alignment: .leading, spacing: 2) {
                    Text(guess?.displayLabel ?? "Which tool is this?").font(.title3.weight(.semibold))
                    let ago = TimeFormat.agoPhrase(item.readAt, now: model.now)
                    Text(item.isDateKnown ? "Screenshot \(ago)" : "Date unknown, added \(ago)").font(.subheadline).foregroundStyle(Color.quiet)
                }
            }
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)
            Text(item.reason)
            ForEach(Array(item.windows.enumerated()), id: \.offset) { _, limit in
                VStack(alignment: .leading, spacing: 2) {
                    Text(limit.label).font(.headline)
                    Text(Words.asRead(limit, now: model.now)).font(.subheadline).foregroundStyle(Color.quiet)
                }
                .accessibilityElement(children: .combine)
            }
            if !item.windows.isEmpty {
                // One obvious place to save it needs no question.
                if !choices.isEmpty {
                    Picker("Save to", selection: Binding { target } set: { chosen = $0 }) {
                        if target == nil { Text("Choose").tag(String?.none) }
                        ForEach(choices) { Text($0.nickname).tag(Optional($0.id)) }
                        if canAdd, let guess { Text("New \(guess.displayLabel) account").tag(Optional("")) }
                    }
                }
                if !showsAll, let guess, model.data.accounts.contains(where: { $0.provider != guess }) {
                    Button("Not \(guess.displayLabel)?") { showsAll = true }
                }
                MainButton(target == "" && choices.isEmpty ? "Add \(guess?.displayLabel ?? "")" : "Save") { save(to: target, guess) }
                    .disabled(target == nil)
                    .listRowSeparator(.hidden)
            }
            Button("Don't save", action: discard).frame(maxWidth: .infinity)
        }
    }

    private func save(to target: String?, _ guess: Provider?) {
        let place: DemeterData.ReviewTarget
        switch target {
        case nil: return
        case "": place = .newAccount(guess!) // "" is only offered with a guess
        case let id?: place = .account(id: id)
        }
        switch model.change({ $0.applyPending(item.id, to: place) }) {
        case .applied(let record):
            let name = model.data.account(record.accountId)?.nickname ?? ""
            model.message = .init(text: "\(name) updated.", undo: [.init(importId: record.id, accountId: record.accountId, name: name, isNew: target == "")])
        case .nothingNewer: model.message = .init(text: "Demeter already had these numbers.")
        case .accountLimit: model.message = .init(text: "Demeter keeps up to \(DemeterData.maxAccountsPerProvider) accounts of one tool.")
        case .gone, nil: break
        }
    }
}
