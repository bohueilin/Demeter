import DemeterCore
import SwiftUI

/// One limit, typed in as the usage page shows it. Nothing is filled in for the person except a
/// reset Demeter already knows, and Save waits until every question has an answer: a number nobody
/// read must never be stored.
struct TypeInSheet: View {
    let toolId: String
    /// The limit to correct, or nil to add one.
    let limitId: String?
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    @State private var kind = WindowKind.weekly
    @State private var name = ""
    @State private var number = ""
    @State private var amount: Amount?
    @State private var resetText = ""
    @State private var noReset = false
    /// A reset Demeter filled in. Left as it is, it is kept to the second.
    @State private var filledIn: (text: String, at: Date, timeShown: Bool)?
    @State private var source = SourceType.manual
    @State private var pasteNote = ""
    @State private var pasted: [ParsedWindow] = []
    @State private var isAskingPasted = false
    @State private var isRemoving = false
    @FocusState private var isTyping: Bool

    /// What the page says about the number; the last two need no number.
    private enum Amount: String, CaseIterable {
        case left = "Left", used = "Used", usedUp = "Used up", notShown = "It doesn't say"
    }

    private var limits: [UsageWindow] { model.limits[toolId] ?? [] }
    private var known: UsageWindow? { limits.first { $0.id == limitId } }
    private var typed: Int? { Int(number).flatMap { (0...100).contains($0) ? $0 : nil } }

    private var left: Int? {
        switch amount {
        case .left: typed
        case .used: typed.map { 100 - $0 }
        case .usedUp: 0
        case .notShown, nil: nil
        }
    }

    private var reset: (at: Date, timeShown: Bool)? {
        if let filledIn, filledIn.text == resetText { return (filledIn.at, filledIn.timeShown) }
        guard let read = UsageScreenParser.typedReset(resetText, now: model.now) else { return nil }
        // A date without a time may mean any moment of that day.
        return read.at.addingTimeInterval(read.timeShown ? 0 : 86_400) > model.now ? (read.at, read.timeShown) : nil
    }

    private var needsName: Bool {
        limitId == nil && (kind == .custom || limits.contains { $0.label.lowercased() == kind.usualName.lowercased() })
    }

    private var isReady: Bool {
        (left != nil || amount == .notShown) && (noReset || reset != nil) && !(needsName && name.allSatisfy(\.isWhitespace))
    }

    var body: some View {
        NavigationStack {
            Form {
                Text("Copy what \(model.data.account(toolId)?.provider.displayLabel ?? "the tool")'s usage page says.")
                    .listRowBackground(Color.clear).listRowInsets(EdgeInsets(top: 0, leading: 20, bottom: 0, trailing: 20))
                Group {
                    if limitId == nil { whichLimit }
                    howMuch
                    whenReset
                    if limitId != nil { whichLimit } // seldom changed, so last
                    paste
                    if limitId != nil { Section { Button("Remove this limit") { isRemoving = true } } }
                }
                .listRowBackground(Color.card)
            }
            .pageLook()
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle(known?.label ?? "Type in the numbers")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                // Not a confirmation action: newer iOS fills that with gold, under white text.
                ToolbarItem(placement: .topBarTrailing) { Button("Save", action: save).fontWeight(.semibold).disabled(!isReady) }
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button("Done") { isTyping = false } // a number pad has no return key
                }
            }
        }
        .onAppear(perform: fillInKnown)
        .alert("Is this right?", isPresented: $isAskingPasted) {
            Button("Save", action: savePasted)
            Button("Don't save", role: .cancel) {}
        } message: {
            Text(pasted.map { "\($0.label): \(Words.asRead($0, now: model.now))" }.joined(separator: "\n"))
        }
        .alert("Remove \(known?.label ?? "")?", isPresented: $isRemoving) {
            Button("Remove") {
                if let limitId { model.change { $0.deleteWindow(limitId) } }
                dismiss()
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Its reminders stop too. A new screenshot that shows this limit adds it again.")
        }
    }

    // MARK: The questions

    /// The system's own hint is too pale to read, most of all in the dark.
    private func field(_ hint: String, _ text: Binding<String>) -> some View {
        TextField(hint, text: text, prompt: Text(hint).foregroundStyle(Color.quiet))
    }

    private var whichLimit: some View {
        Section {
            Picker("Limit", selection: $kind) {
                ForEach(WindowKind.allCases, id: \.self) { Text($0.displayLabel) }
            }
            if needsName || limitId != nil { field("Its name on the page", $name).focused($isTyping) }
        } header: {
            SectionTitle("Which limit?")
        }
    }

    private var howMuch: some View {
        Section {
            HStack {
                field("Number", $number).keyboardType(.numberPad).focused($isTyping)
                Text("%").foregroundStyle(Color.quiet).accessibilityHidden(true)
            }
            .alignmentGuide(.listRowSeparatorLeading) { _ in 0 }
            .onChange(of: number) {
                number = String(number.compactMap(\.wholeNumberValue).map(String.init).joined().prefix(3)) // any keyboard's digits
                if !number.isEmpty, amount == .usedUp || amount == .notShown { amount = nil }
            }
            Picker("The page says", selection: $amount) {
                ForEach(Amount.allCases, id: \.self) { Text($0.rawValue).tag(Optional($0)) }
            }
            .pickerStyle(.inline)
            .labelsHidden()
            .onChange(of: amount) { if amount == .usedUp || amount == .notShown { number = "" } }
        } header: {
            SectionTitle("How much, and is it used or left?")
        } footer: {
            if !number.isEmpty && typed == nil {
                SectionText("A percentage goes from 0 to 100.")
            } else if typed != nil && amount == nil {
                SectionText("Is that used or left?")
            } else if let left, amount == .used {
                SectionText("So \(left)% is left.")
            }
        }
    }

    private var whenReset: some View {
        Section {
            field("Date or time", $resetText)
                .focused($isTyping)
                .autocorrectionDisabled()
                .onChange(of: resetText) { if !resetText.isEmpty { noReset = false } }
            Toggle("The page doesn't say", isOn: $noReset)
                .onChange(of: noReset) { if noReset { resetText = "" } }
        } header: {
            SectionTitle("When does it reset?")
        } footer: {
            if noReset || resetText.isEmpty {
                SectionText("Write it as the page does, like \"3 hr 5 min\", \"Thu 1:30 PM\" or \"Dec 31\".")
            } else if let reset {
                SectionText("Resets \(TimeFormat.untilReset(reset.at, timeShown: reset.timeShown, now: model.now))")
            } else {
                SectionText("Demeter can't read that yet. Try \"3 hr 5 min\" or \"Dec 31, 1:30 PM\".")
            }
        }
    }

    private var paste: some View {
        Section {
            // The system's button, so iOS doesn't ask whether Demeter may read what was copied.
            PasteButton(payloadType: String.self) { texts in
                Task { @MainActor in fillIn(texts.joined(separator: "\n")) }
            }
            .buttonBorderShape(.capsule)
        } footer: {
            SectionText(pasteNote.isEmpty ? "Or copy the text of the usage page, and paste it here." : pasteNote)
        }
    }

    // MARK: Filling in

    private func fillInKnown() {
        guard let known, name.isEmpty else { return }
        kind = known.kind
        name = known.label
        if let at = known.resetAt, !known.resetHasPassed(now: model.now) { fillInReset(at, timeShown: known.resetTimeShown) }
    }

    private func fillInReset(_ at: Date, timeShown: Bool) {
        resetText = TimeFormat.resetLabel(at)
        filledIn = (resetText, at, timeShown)
        noReset = false
    }

    private func fillIn(_ text: String) {
        pasted = UsageScreenParser.parseText(text, now: model.now)
        if pasted.count > 1 {
            isAskingPasted = true
            return
        }
        let one = PasteParser.parse(text, now: model.now)
        if let percent = one.percent {
            number = "\(percent)"
            amount = one.isLeft.map { $0 ? .left : .used }
        }
        if let reset = one.reset { fillInReset(reset.at, timeShown: reset.timeShown) }
        if limitId == nil, let kind = one.kind { self.kind = kind }
        let found = one.percent != nil || one.reset != nil
        if found { source = .paste }
        pasteNote = found ? "Filled in from the text you copied. Check it, then save." : "The text you copied doesn't look like a usage page."
        AccessibilityNotification.Announcement(pasteNote).post()
    }

    // MARK: Saving

    private func save() {
        let name = name.trimmingCharacters(in: .whitespaces)
        let capacity: CapacityState = switch left {
        case nil: .unknown
        case 0: .exhausted
        case let percent?: .known(remainingPercent: percent)
        }
        let limit = UsageWindow(
            id: limitId ?? UUID().uuidString, accountId: toolId, label: name.isEmpty ? kind.usualName : name, kind: kind,
            capacity: capacity, resetAt: noReset ? nil : reset?.at, resetTimeShown: noReset || reset?.timeShown != false,
            windowDuration: known?.kind == kind ? known?.windowDuration : nil, observedAt: Date(), source: source
        )
        if model.change({ $0.record(limit) }) != nil { finish("Saved.") }
    }

    private func savePasted() {
        guard let record = model.change({ $0.savePasted(pasted, to: toolId) }) else { return }
        guard let record, let tool = model.data.account(toolId) else {
            finish("Demeter already had these numbers.")
            return
        }
        finish("\(tool.nickname) updated.", undo: [.init(importId: record.id, accountId: toolId, name: tool.nickname, isNew: false)])
    }

    /// Back to where the number shows: the page that asked for it is done.
    private func finish(_ text: String, undo: [PicturesOutcome.Saved] = []) {
        model.message = .init(text: text, undo: undo)
        if case .update = model.path.last { model.path.removeLast() }
        dismiss()
    }
}
