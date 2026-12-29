import DemeterCore
import SwiftUI
import WidgetKit

@main
struct UseNextWidget: Widget {
    var body: some WidgetConfiguration {
        // The app, the share extension and the shortcut reload every widget, so nothing else needs this name.
        StaticConfiguration(kind: "UseNext", provider: UsageTimeline()) { UseNextView(content: $0.content) }
            .configurationDisplayName("Use next")
            .description("Which AI tool to use next, what's left and when it resets.")
            .supportedFamilies([.systemSmall, .systemMedium, .accessoryRectangular, .accessoryCircular, .accessoryInline])
    }
}

/// A tap anywhere opens Demeter, which is what a widget does by itself.
struct UseNextView: View {
    @Environment(\.widgetFamily) private var family
    let content: UsageEntry.Content

    var body: some View {
        Group {
            switch family {
            case .systemMedium: MediumView(content: content)
            case .accessoryRectangular: RectangularView(content: content)
            case .accessoryCircular: CircularView(content: content)
            case .accessoryInline: InlineView(content: content)
            default: SmallView(content: content)
            }
        }
        // A widget can't grow. Past this size the words no longer fit; VoiceOver still reads them all.
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
    }
}

struct SmallView: View {
    let content: UsageEntry.Content

    var body: some View {
        MainTool(content: content)
            .containerBackground(content.isSuggestion ? Color.useNext : .card, for: .widget)
    }
}

struct MediumView: View {
    // Tinted and clear Home Screens draw every colour alike, so a filled card would hide its text.
    @Environment(\.widgetRenderingMode) private var mode
    let content: UsageEntry.Content

    private var cardColor: Color {
        if mode != .fullColor { return .white.opacity(0.15) }
        return content.isSuggestion ? .useNext : .page
    }

    var body: some View {
        HStack(spacing: 14) {
            MainTool(content: content)
                .padding(12)
                .background(cardColor, in: .rect(cornerRadius: 16))
            if !content.others.isEmpty {
                ViewThatFits(in: .vertical) {
                    rows(3)
                    rows(2)
                    rows(1)
                }
                .frame(maxWidth: .infinity)
            }
        }
        // The card brings its own margin.
        .padding(-6)
        .containerBackground(Color.card, for: .widget)
    }

    private func rows(_ count: Int) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(content.others.prefix(count)) { ToolRow(tool: $0) }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    }
}

/// The tool to use next, or why there is none.
struct MainTool: View {
    @Environment(\.widgetRenderingMode) private var mode
    let content: UsageEntry.Content

    private var isRed: Bool { content.isSuggestion && mode == .fullColor }
    private var quiet: Color { isRed || mode != .fullColor ? .white : .quiet }

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(content.title)
                .font(.headline)
                .lineLimit(content.main == nil ? 3 : 2)
                .layoutPriority(content.isSuggestion ? 0 : 1)
                .widgetAccentable()
            Spacer(minLength: 2)
            if let tool = content.main {
                if content.isSuggestion, let amount = tool.amount, let percent = tool.percent {
                    Text(amount).font(.title2.bold()).lineLimit(1)
                    Text(tool.age.prefix(1).uppercased() + tool.age.dropFirst()).font(.caption).foregroundStyle(quiet).lineLimit(1)
                    AmountBar(percent: percent, color: .white, track: .white.opacity(0.3), height: 5).padding(.vertical, 3)
                } else {
                    if !content.titleSaysAll {
                        Text([tool.name, tool.amount].compactMap { $0 }.joined(separator: ": "))
                            .font(.subheadline.weight(.semibold)).lineLimit(2)
                    }
                    if !tool.age.isEmpty {
                        Text(tool.age.prefix(1).uppercased() + tool.age.dropFirst()).font(.caption).foregroundStyle(quiet).lineLimit(1)
                    }
                }
                Text(tool.reset).font(.caption.weight(.semibold)).lineLimit(2)
            } else {
                Text(content.line).font(.footnote).foregroundStyle(quiet)
            }
        }
        .minimumScaleFactor(0.5) // rather small than cut off
        .foregroundStyle(isRed || mode != .fullColor ? Color.white : .primary)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .privacySensitive(content.main != nil)
        .spoken(content)
    }
}

struct ToolRow: View {
    @Environment(\.widgetRenderingMode) private var mode
    let tool: ToolLine

    private var quiet: Color { mode == .fullColor ? .quiet : .white }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(tool.name).font(.subheadline.weight(.semibold)).widgetAccentable()
            Group {
                // A number and its age share a line, so neither shows without the other.
                if let amount = tool.amount { Text("\(Text(amount).fontWeight(.semibold)), \(tool.age)") }
                Text(tool.reset).lineLimit(2)
            }
            .font(.caption)
            .foregroundStyle(quiet)
        }
        .lineLimit(1)
        .minimumScaleFactor(0.6)
        .privacySensitive()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(tool.spoken)
    }
}

struct RectangularView: View {
    let content: UsageEntry.Content

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(content.title).font(.headline).truncationMode(.middle).widgetAccentable()
            if let tool = content.main {
                if let amount = tool.amount { Text(amount + ", " + tool.age) }
                Text(content.isSuggestion || content.titleSaysAll ? tool.reset : tool.name + " · " + tool.reset)
            } else {
                Text(content.line).lineLimit(2)
            }
        }
        .font(.footnote)
        .lineLimit(1)
        .minimumScaleFactor(0.5)
        .frame(maxWidth: .infinity, alignment: .leading)
        .privacySensitive(content.main != nil)
        .spoken(content)
        .containerBackground(.clear, for: .widget)
    }
}

/// Too small for a number with its age, so it shows only which tool and a ring for what is left.
struct CircularView: View {
    let content: UsageEntry.Content

    var body: some View {
        Group {
            if content.isSuggestion, let tool = content.main, let percent = tool.percent {
                Gauge(value: Double(percent), in: 0...100) { Text("Next") } currentValueLabel: {
                    Text(tool.provider.displayLabel.prefix(2)) // the same letters as its badge in the app
                }
                .gaugeStyle(.accessoryCircularCapacity)
                .privacySensitive()
            } else {
                ZStack {
                    AccessoryWidgetBackground()
                    Image(systemName: "hourglass").font(.title2)
                }
            }
        }
        .widgetAccentable()
        .spoken(content)
        .containerBackground(.clear, for: .widget)
    }
}

struct InlineView: View {
    let content: UsageEntry.Content

    var body: some View {
        Group {
            if content.isSuggestion, let tool = content.main {
                ViewThatFits {
                    Text(content.title + " · " + tool.reset)
                    Text(content.title).truncationMode(.middle)
                }
                .privacySensitive()
            } else {
                Text(content.title)
            }
        }
        .spoken(content)
        .containerBackground(.clear, for: .widget)
    }
}

private extension UsageEntry.Content {
    /// "Try Gemini" already names the tool, and there is no number to put beside it.
    var titleSaysAll: Bool { main.map { $0.amount == nil && title.contains($0.name) } ?? false }
}

private extension View {
    /// One sentence for VoiceOver, with the age that a small widget may have no room for.
    func spoken(_ content: UsageEntry.Content) -> some View {
        accessibilityElement(children: .ignore)
            .accessibilityLabel([content.title, content.main?.spoken ?? content.line].joined(separator: ". "))
    }
}
