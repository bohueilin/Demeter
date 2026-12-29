import DemeterCore
import SwiftUI
import WidgetKit

/// Reads the shared pictures, saves what is sure, and says exactly what was saved.
struct ShareSheet: View {
    let pictures: [NSItemProvider]
    let close: () -> Void
    @State private var step = Step.reading

    enum Step {
        case reading
        case finished(ShareResult)
        case undone
        case failed
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                Group {
                    switch step {
                    case .reading: ProgressView(pictures.count == 1 ? "Reading your picture…" : "Reading your pictures…").padding(.top, 60)
                    case .finished(let result): ResultView(result: result, undo: undo)
                    case .undone: Message(symbol: "arrow.uturn.backward", title: "Undone", text: "Your numbers are as they were before.")
                    case .failed: Message(symbol: "exclamationmark.triangle", title: "Couldn't save", text: "Nothing was changed. Open Demeter to see more.")
                    }
                }
                .padding(20)
                .frame(maxWidth: 640)
                .frame(maxWidth: .infinity)
            }
            .background(Color.page)
            .navigationTitle("Demeter")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if case .reading = step {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel", action: close) }
                } else {
                    ToolbarItem(placement: .topBarTrailing) { Button("Done", action: close).fontWeight(.semibold) }
                }
            }
        }
        .tint(.harvest)
        .task { await read() }
    }

    private func read() async {
        do {
            let result = try await ShareResult.save(pictures)
            step = .finished(result)
            if !result.outcome.saved.isEmpty { WidgetCenter.shared.reloadAllTimelines() }
        } catch is CancellationError {
            // Closed while reading: nothing was saved.
        } catch {
            step = .failed
        }
    }

    private func undo(_ outcome: PicturesOutcome) {
        do {
            try SharedStore.store.update { $0.undo(outcome.saved) }
            step = .undone
            WidgetCenter.shared.reloadAllTimelines()
        } catch {
            step = .failed
        }
    }
}

struct ShareResult {
    let outcome: PicturesOutcome
    /// The saved pictures whose numbers now show.
    let saved: [RecentImport]
    let savedAt: Date

    @MainActor static func save(_ items: [NSItemProvider]) async throws -> ShareResult {
        // One after another, so only one picture is ever in memory.
        var pictures: [DemeterCore.Picture] = []
        for item in items {
            pictures.append(await SharedPicture.read(item))
            try Task.checkCancellation()
        }
        return try SharedStore.store.update { data in
            let now = Date.now
            let outcome = data.savePictures(pictures, now: now)
            let ids = outcome.saved.map(\.importId)
            // An import's time is saved in whole seconds, so it may lie just before `now`.
            let saved = data.recentImports(since: now - 1).filter { ids.contains($0.id) }
            return ShareResult(outcome: outcome, saved: saved, savedAt: now)
        }
    }
}

struct ResultView: View {
    let result: ShareResult
    let undo: (PicturesOutcome) -> Void

    var body: some View {
        VStack(spacing: 16) {
            if let message = result.outcome.message {
                Message(symbol: result.saved.isEmpty ? "photo" : "checkmark.circle", title: message)
            }
            ForEach(result.saved) { saved in
                VStack(alignment: .leading, spacing: 4) {
                    Text(saved.nickname).font(.headline)
                    Text(saved.describe(now: result.savedAt)).foregroundStyle(Color.quiet)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(16)
                .background(Color.card, in: .rect(cornerRadius: 16))
                .accessibilityElement(children: .combine)
            }
            if result.outcome.needReview > 0 {
                Message(symbol: "eye", title: result.outcome.needReview == 1
                    ? "Demeter needs you to check this one. Open Demeter."
                    : "Demeter needs you to check \(result.outcome.needReview) of these. Open Demeter.")
            }
            if !result.outcome.saved.isEmpty {
                Button("Undo") { undo(result.outcome) }
                    .buttonStyle(.bordered)
                    .controlSize(.large)
                // An extension can't be relied on to schedule the app's notifications, so the app does it.
                Text("Reminders follow the new numbers the next time you open Demeter.")
                    .font(.footnote)
                    .foregroundStyle(Color.quiet)
                    .multilineTextAlignment(.center)
            }
        }
    }
}

struct Message: View {
    let symbol: String
    let title: String
    var text: String?

    var body: some View {
        VStack(spacing: 8) {
            Image(systemName: symbol).font(.largeTitle).foregroundStyle(Color.harvest).accessibilityHidden(true)
            Text(title).font(.title3.weight(.semibold)).accessibilityAddTraits(.isHeader)
            if let text { Text(text).foregroundStyle(Color.quiet) }
        }
        .multilineTextAlignment(.center)
        .padding(.vertical, 8)
    }
}
