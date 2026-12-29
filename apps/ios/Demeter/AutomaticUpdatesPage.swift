import DemeterCore
import SwiftUI

/// Three steps, once; then what the Mac last sent.
struct AutomaticUpdatesPage: View {
    @Environment(AppModel.self) private var model
    @State private var isChoosing = false
    @State private var isTurningOff = false

    var body: some View {
        GuidePage("Automatic updates") {
            if let mac = model.data.mac { status(mac) } else { steps }
            VStack(alignment: .leading, spacing: 12) {
                Text("It covers ChatGPT and Codex, Claude, and Gemini's Antigravity limit, if you use them on that Mac. Muse and Perplexity still need a screenshot.")
                Text("The file stays in your own iCloud Drive and is not encrypted. It holds percentages, reset times, your plan's name and your Mac's name. No passwords.")
            }
            .font(.subheadline).foregroundStyle(Color.quiet)
        }
        .messageBar()
        .fileImporter(isPresented: $isChoosing, allowedContentTypes: [.folder]) { result in
            guard case .success(let folder) = result else { return }
            Task { await model.chooseMacFolder(folder) }
        }
        .alert("Turn off automatic updates?", isPresented: $isTurningOff) {
            Button("Turn off") { model.forgetMac() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Your limits keep their last numbers. To turn it on again, choose the folder and compare the code.")
        }
    }

    @ViewBuilder private var steps: some View {
        Text("Your Mac can send your numbers a few times a day, while it is awake.").foregroundStyle(Color.quiet)
        Step(1, "Set up your Mac", "Follow the guide there, and choose iCloud Drive.") {
            ShareLink("Send the guide to your Mac", item: URL(string: "https://github.com/bohueilin/Demeter/blob/main/apps/bridge/README.md")!)
                .frame(minHeight: 44)
        }
        Step(2, "Choose the folder", "In iCloud Drive, open the folder named Demeter, then tap Open.") {
            if model.macPairing == nil {
                MainButton("Choose the folder") { isChoosing = true }.disabled(model.isReadingMac).padding(.top, 8)
            } else {
                Button("Choose another folder") { isChoosing = true }.frame(minHeight: 44)
            }
            readingOrProblem
        }
        Step(3, "Compare the code", model.macPairing == nil ? "It appears here. Your Mac shows one too." : nil) {
            if let pairing = model.macPairing { compare(pairing) }
        }
    }

    private func compare(_ pairing: MacPairing) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            // Two even lines, so it is easy to compare, and never cut short.
            Text("\(pairing.code.prefix(19))\n\(pairing.code.dropFirst(20))").font(.title3.monospaced().weight(.semibold))
                .speechSpellsOutCharacters().fixedSize(horizontal: false, vertical: true)
                .padding(16).frame(maxWidth: .infinity, alignment: .leading).background(Color.card, in: .rect(cornerRadius: 16))
            Text("\(pairing.name) shows a code at the end of its setup. Continue only if it is the same as this one.")
                .font(.subheadline).foregroundStyle(Color.quiet)
            MainButton("The codes are the same") { Task { await model.pairMac(pairing) } }.disabled(model.isReadingMac)
        }
        .padding(.top, 8)
    }

    @ViewBuilder private func status(_ mac: PairedMac) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("On, from \(mac.name)").font(.title2.bold()).accessibilityAddTraits(.isHeader)
            Text("A few times a day, while your Mac is awake. Demeter also looks each time you open it. In between, iOS picks the time, if Background App Refresh is on.").foregroundStyle(Color.quiet)
        }
        if let pairing = model.macPairing {
            VStack(alignment: .leading, spacing: 4) {
                Text("New code to compare").font(.headline).accessibilityAddTraits(.isHeader)
                Text("The Mac helper was set up again, or on another Mac.").font(.subheadline).foregroundStyle(Color.quiet)
                compare(pairing)
            }
        } else if let silence = mac.silence(now: model.now) {
            VStack(alignment: .leading, spacing: 4) {
                Text(silence).font(.headline)
                Text("Check that your Mac is awake and online, and uses the same iCloud account as this iPhone. If it asks to use iCloud Drive files, choose Allow.").font(.subheadline).foregroundStyle(Color.quiet)
            }
        }
        if let refusal = mac.refusal, model.macPairing == nil {
            VStack(alignment: .leading, spacing: 4) {
                Text("The last file wasn't used").font(.headline)
                Text(refusal).font(.subheadline).foregroundStyle(Color.quiet)
            }
        }
        if !mac.tools.isEmpty {
            VStack(alignment: .leading, spacing: 16) {
                ForEach(mac.tools) { tool in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(tool.name).font(.headline)
                        Text([tool.readAt.map { "Read \(TimeFormat.agoPhrase($0, now: model.now))." }, tool.detail].compactMap { $0 }.joined(separator: " "))
                            .font(.subheadline).foregroundStyle(Color.quiet)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
            .padding(16).frame(maxWidth: .infinity, alignment: .leading).background(Color.card, in: .rect(cornerRadius: 16))
        }
        VStack(alignment: .leading, spacing: 4) {
            readingOrProblem
            Button("Check now") { Task { await model.updateFromMac() } }.frame(minHeight: 44).disabled(model.isReadingMac)
            Button("Choose the folder again") { isChoosing = true }.frame(minHeight: 44)
            Button("Turn off") { isTurningOff = true }.frame(minHeight: 44)
        }
        .multilineTextAlignment(.leading)
    }

    @ViewBuilder private var readingOrProblem: some View {
        if model.isReadingMac {
            ProgressView { Text("Looking for your Mac's file…") }.padding(.top, 8)
        } else if let problem = model.macProblem, model.message == nil { // or it is said twice
            Text(problem).font(.subheadline).padding(.top, 8)
        }
    }
}
