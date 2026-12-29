import DemeterCore
import SwiftUI

/// What Demeter is for, what it looks like, and the three steps to use it. Asks for nothing.
struct WelcomePage: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                HStack(spacing: 12) {
                    Image("Portrait").resizable().interpolation(.high).frame(width: 48, height: 48).clipShape(.circle).accessibilityHidden(true)
                    Text("Demeter").font(.title3.weight(.semibold))
                }
                VStack(alignment: .leading, spacing: 8) {
                    Text("Use what you have left before it resets").font(.largeTitle.bold()).accessibilityAddTraits(.isHeader)
                    Text("Your AI plans reset on a schedule, and what you don't use usually doesn't carry over. Demeter shows which one to use next.")
                        .foregroundStyle(Color.quiet)
                }
                VStack(alignment: .trailing, spacing: 4) {
                    example
                    Button("See the full example") { model.change { $0.addSamples() } }.frame(minHeight: 44)
                }
                VStack(alignment: .leading, spacing: 16) {
                    Step(1, "Open a tool's usage page")
                    Step(2, "Take a screenshot and choose it in Demeter", "It reads what's left and when it resets.")
                    Step(3, "Use the one in red")
                }
                Text("No sign-in. Pictures are read on your iPhone, and Demeter sends your numbers nowhere.")
                    .font(.subheadline).foregroundStyle(Color.quiet)
            }
            .padding(20)
        }
        .pageLook()
        .toolbarVisibility(.hidden, for: .navigationBar)
        .bottomBar {
            MainButton("Get started") { model.path = [.chooseTools] }
        }
    }

    /// The red card from Today with made-up numbers, so the first screen already shows the point.
    private var example: some View {
        let layout = textSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12)) : AnyLayout(HStackLayout(spacing: 14))
        return layout {
            ToolBadge(provider: .anthropic, size: 48, onRed: true)
            VStack(alignment: .leading, spacing: 2) {
                Text("Example").font(.subheadline.weight(.semibold))
                Text("Use Claude next").font(.title2.bold())
                Text("72% left. Resets in 2 days.")
            }
        }
        .foregroundStyle(.white)
        .padding(20)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.useNext, in: .rect(cornerRadius: 24))
        .accessibilityElement(children: .combine)
    }
}
