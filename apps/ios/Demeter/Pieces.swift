import DemeterCore
import SwiftUI

extension CGFloat {
    /// Wide enough to read, narrow enough that lines don't stretch across a large screen.
    static let pageWidth: CGFloat = 640
}

extension View {
    /// The background and width every page shares.
    func pageLook() -> some View {
        scrollContentBackground(.hidden)
            .contentMargins(.top, 8, for: .scrollContent)
            .frame(maxWidth: .pageWidth)
            .frame(maxWidth: .infinity)
            .background(Color.page)
            .toolbarBackground(Color.page, for: .navigationBar)
    }

    /// The latest message, over a page with no main button. The page itself runs to the edge.
    func messageBar() -> some View {
        safeAreaInset(edge: .bottom, spacing: 0) { MessageBar().padding(.horizontal, 20).frame(maxWidth: .pageWidth) }
    }

    /// Under a page, always in reach: the latest message and one main button.
    func bottomBar(@ViewBuilder button: () -> some View) -> some View {
        safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 8) {
                MessageBar()
                button()
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 8)
            .frame(maxWidth: .pageWidth)
            .frame(maxWidth: .infinity)
            .background(Color.page)
        }
    }
}

struct SectionTitle: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View {
        Text(text).font(.subheadline.weight(.semibold)).foregroundStyle(Color.quiet).textCase(nil)
    }
}

/// The explanation under a list section. The system's own grey is too pale on this background.
struct SectionText: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View { Text(text).foregroundStyle(Color.quiet).textCase(nil) }
}

/// Text pinned under a page stops growing here, or it would cover the page itself.
private let barTextSize = DynamicTypeSize.accessibility1

/// The one main thing to do on a page.
struct MainButton: View {
    let title: String
    let action: () -> Void

    init(_ title: String, action: @escaping () -> Void) {
        self.title = title
        self.action = action
    }

    var body: some View {
        Button(action: action) { MainButtonLabel(title) }.mainButtonStyle()
    }
}

struct MainButtonLabel: View {
    let title: String
    @Environment(\.isEnabled) private var isEnabled

    init(_ title: String) { self.title = title }

    var body: some View {
        Text(title).font(.headline).frame(maxWidth: .infinity, minHeight: 36)
            .dynamicTypeSize(...barTextSize)
            .foregroundStyle(isEnabled ? Color.onHarvest : .quiet)
    }
}

extension View {
    func mainButtonStyle() -> some View {
        buttonStyle(.borderedProminent).buttonBorderShape(.capsule).controlSize(.large).tint(.harvest)
    }
}

/// What just happened, with Undo when it can be taken back.
struct MessageBar: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack {
            if let message = model.message {
                HStack(spacing: 8) {
                    let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0)) : AnyLayout(HStackLayout(spacing: 8))
                    layout {
                        Text(message.text).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        if !message.undo.isEmpty {
                            Button("Undo") { model.undo(message) }.font(.headline).frame(minWidth: 44, minHeight: 44)
                        }
                    }
                    .padding(.vertical, 4)
                    Button { model.message = nil } label: {
                        Image(systemName: "xmark").frame(width: 44, height: 44).contentShape(.rect)
                    }
                    .accessibilityLabel("Dismiss")
                }
                .dynamicTypeSize(...barTextSize)
                .padding(.leading, 16)
                .padding(.vertical, 2)
                .background(Color.card, in: .rect(cornerRadius: 16))
                .overlay { RoundedRectangle(cornerRadius: 16).strokeBorder(Color.barTrack) }
                .transition(.opacity)
                .task(id: message.id) {
                    AccessibilityNotification.Announcement(message.text).post()
                    // With VoiceOver it can take longer than this to reach Undo, so it stays.
                    if voiceOver { return }
                    try? await Task.sleep(for: .seconds(10))
                    if !Task.isCancelled { model.message = nil }
                }
            }
        }
        .animation(reduceMotion ? nil : .default, value: model.message?.id)
    }
}

/// "72% left" in one piece, the number large.
struct AmountText: View {
    let percent: Int
    @ScaledMetric private var size: CGFloat

    init(_ percent: Int, size: CGFloat, relativeTo style: Font.TextStyle) {
        self.percent = percent
        _size = ScaledMetric(wrappedValue: size, relativeTo: style)
    }

    var body: some View {
        Text("\(Text(verbatim: "\(percent)%").font(.system(size: size, weight: .bold, design: .rounded)))\u{00A0}left")
    }
}

/// Opens a limit's reminders. Filled only when one is on and iOS will show it.
struct Bell: View {
    let limit: UsageWindow
    let name: String
    @Environment(AppModel.self) private var model

    var body: some View {
        let isSet = model.data.rule(forWindow: limit.id)?.enabled ?? false
        let isOn = isSet && model.canNotify
        let isBlocked = isSet && model.permission == .denied
        Button { model.sheet = .reminders(limitId: limit.id) } label: {
            Image(systemName: isOn ? "bell.fill" : isBlocked ? "bell.slash" : "bell").font(.body).frame(width: 44, height: 44).contentShape(.rect)
        }
        .buttonStyle(.borderless)
        .accessibilityLabel("Reminders for \(name)")
        .accessibilityValue(isOn ? "On" : isBlocked ? "Off, because notifications are off" : "Off")
    }
}

/// Says so when notifications were refused or iOS couldn't ask, and how to change that. Otherwise empty.
struct PermissionNotice: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL

    var body: some View {
        let couldNotAsk = model.permission == .notDetermined && model.couldNotAsk
        if model.permission == .denied || couldNotAsk {
            VStack(alignment: .leading, spacing: 4) {
                Text(couldNotAsk ? "iOS couldn't ask you about notifications. Try again in a moment."
                     : "Notifications are off for Demeter, so no reminder can appear.")
                Button("Turn them on in Settings") { openURL(URL(string: UIApplication.openNotificationSettingsURLString)!) }
                    .buttonStyle(.borderless).frame(minHeight: 44)
            }
        }
    }
}

/// One numbered step, with what it needs under its text.
struct Step<Content: View>: View {
    let number: Int
    let title: String
    let detail: String?
    let content: Content
    @ScaledMetric private var circle = 30
    @Environment(\.dynamicTypeSize) private var textSize

    init(_ number: Int, _ title: String, _ detail: String? = nil, @ViewBuilder content: () -> Content = { EmptyView() }) {
        self.number = number
        self.title = title
        self.detail = detail
        self.content = content()
    }

    var body: some View {
        let layout = textSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(alignment: .top, spacing: 14))
        layout {
            Text("\(number)").font(.subheadline.bold()).foregroundStyle(Color.harvest)
                .frame(width: circle, height: circle).background(Color.barTrack, in: .circle)
                .accessibilityLabel("Step \(number)")
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.headline).accessibilityAddTraits(.isHeader)
                if let detail { Text(detail).font(.subheadline).foregroundStyle(Color.quiet) }
                content
            }
            .padding(.top, 4)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
