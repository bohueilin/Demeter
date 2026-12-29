import DemeterCore
import SwiftUI

extension Color {
    /// The bright red of "use next". Nothing else is red.
    static let useNext = Color(red: 0xD3 / 255, green: 0x2F / 255, blue: 0x2F / 255)
    /// Buttons, links and amount bars: dark gold on light, gold on dark. Readable as text on every background here.
    static let harvest = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? .rgb(0xD9A441) : .rgb(0x765A14) })
    /// The text on a button filled with `harvest`.
    static let onHarvest = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? .rgb(0x241A05) : .white })
    static let page = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? .rgb(0x15140F) : .rgb(0xFAF6EE) })
    static let card = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? .rgb(0x26251D) : .white })
    static let quiet = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? .rgb(0xBDB8AA) : .rgb(0x5B5850) })
    static let barTrack = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? .rgb(0x423F33) : .rgb(0xEFE8D8) })
}

private extension UIColor {
    static func rgb(_ hex: Int) -> UIColor {
        UIColor(red: CGFloat(hex >> 16) / 255, green: CGFloat(hex >> 8 & 0xFF) / 255, blue: CGFloat(hex & 0xFF) / 255, alpha: 1)
    }
}

/// A plain letter for each tool. Not the companies' logos, which are theirs.
struct ToolBadge: View {
    let provider: Provider
    var size: CGFloat = 40
    var onRed = false

    var body: some View {
        Text(letters)
            .font(.system(size: size * 0.42, weight: .bold, design: .rounded))
            .foregroundStyle(onRed ? Color.useNext : .harvest)
            .frame(width: size, height: size)
            .background(onRed ? Color.white : .barTrack, in: .circle)
            .accessibilityHidden(true) // the name always stands next to it
    }

    /// Two letters, because ChatGPT and Claude share the first one.
    private var letters: String {
        switch provider {
        case .openai: "Ch"
        case .anthropic: "Cl"
        case .google: "Ge"
        case .muse: "Mu"
        case .perplexity: "Pe"
        }
    }
}

/// How much is left, as a bar. The number always stands beside it.
struct AmountBar: View {
    let percent: Int
    var color = Color.harvest
    var track = Color.barTrack
    var height: CGFloat = 4

    var body: some View {
        Capsule().fill(track)
            .overlay(alignment: .leading) {
                GeometryReader { bar in Capsule().fill(color).frame(width: bar.size.width * CGFloat(percent) / 100) }
            }
            .frame(height: height)
            .accessibilityHidden(true)
    }
}
