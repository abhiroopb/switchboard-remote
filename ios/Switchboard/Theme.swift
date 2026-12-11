import SwiftUI
import SwitchboardKit
import UIKit

/// The Android app's Material colours (teal and gold, light and dark), as dynamic iOS colours.
enum Palette {
    static func dynamic(_ light: UInt32, _ dark: UInt32) -> Color {
        Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? rgb(dark) : rgb(light) })
    }

    static func rgb(_ v: UInt32) -> UIColor {
        UIColor(red: CGFloat((v >> 16) & 0xFF) / 255, green: CGFloat((v >> 8) & 0xFF) / 255, blue: CGFloat(v & 0xFF) / 255, alpha: 1)
    }

    static let primary = dynamic(0x1B6B6B, 0x80D5D4)
    static let onPrimary = dynamic(0xFFFFFF, 0x003737)
    static let primaryContainer = dynamic(0xBCEBEA, 0x004F4F)
    static let onPrimaryContainer = dynamic(0x002020, 0x9CF1F0)
    static let secondaryContainer = dynamic(0xFFDEA3, 0x5C4300)
    static let onSecondaryContainer = dynamic(0x261900, 0xFFDEA3)
    static let background = dynamic(0xF5FAF9, 0x0E1515)
    static let card = dynamic(0xE9EFEE, 0x1B2121)
    static let cardLow = dynamic(0xEFF5F4, 0x171D1D)
    static let muted = dynamic(0x3F4948, 0xBEC9C8)
    static let outline = dynamic(0xBEC9C8, 0x3F4948)
    static let running = dynamic(0x2E7D32, 0x81C784)
    static let waiting = dynamic(0x7A5900, 0xF2C14E)
}

/// Text with the light Markdown the laptop sends: paragraphs, lists and quotes, with bold, italics, code and links
/// inside them.
struct RichText: View {
    let text: String
    var font: Font = .body

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            ForEach(Array(Block.parse(text).enumerated()), id: \.offset) { _, block in
                switch block {
                case .paragraph(let t):
                    inline(t)
                case .bullet(let t):
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text("•")
                        inline(t)
                    }
                case .numbered(let n, let t):
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text("\(n).").monospacedDigit()
                        inline(t)
                    }
                case .quote(let t):
                    inline(t)
                        .foregroundStyle(Palette.muted)
                        .padding(.leading, 10)
                        .overlay(alignment: .leading) { Rectangle().fill(Palette.primary).frame(width: 3) }
                }
            }
        }
        .font(font)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    func inline(_ t: String) -> Text {
        let options = AttributedString.MarkdownParsingOptions(interpretedSyntax: .inlineOnlyPreservingWhitespace)
        return Text((try? AttributedString(markdown: t, options: options)) ?? AttributedString(t))
    }
}

/// The app's header: the logo, the name and the connection line.
struct Header: View {
    @Environment(AppModel.self) private var model
    let title: String

    var body: some View {
        HStack(spacing: 12) {
            HStack(spacing: 12) {
                Image("Logo")
                    .resizable()
                    .frame(width: 38, height: 38)
                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 1) {
                    Text(title).font(.title3.bold())
                    Text(model.status).font(.caption).foregroundStyle(Palette.muted)
                }
            }
            .accessibilityElement(children: .combine)
            Spacer()
            Button("Settings", systemImage: "gearshape") { model.showSettings = true }
                .labelStyle(.iconOnly)
                .font(.title3)
                .buttonStyle(.borderless)
                .tint(Palette.primary)
        }
    }
}

/// The invented picture an attached image shows in the demo: a sky, a hill and a sun.
struct SamplePicture: View {
    var body: some View {
        Canvas { ctx, size in
            let w = size.width, h = size.height
            ctx.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.62, green: 0.83, blue: 0.94)))
            ctx.fill(Path(ellipseIn: CGRect(x: w * 0.75 - h * 0.12, y: h * 0.3 - h * 0.12, width: h * 0.24, height: h * 0.24)),
                     with: .color(Color(red: 0.96, green: 0.77, blue: 0.26)))
            ctx.fill(Path(ellipseIn: CGRect(x: -w * 0.2, y: h * 0.55, width: w * 1.1, height: h * 0.95)),
                     with: .color(Color(red: 0.31, green: 0.54, blue: 0.36)))
            ctx.fill(Path(ellipseIn: CGRect(x: w * 0.4, y: h * 0.65, width: w * 0.9, height: h * 0.95)),
                     with: .color(Color(red: 0.18, green: 0.42, blue: 0.31)))
        }
        .aspectRatio(4 / 3, contentMode: .fit)
        .frame(maxWidth: 220)
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        .accessibilityLabel("Attached photo: a hill under a sunny sky")
    }
}

/// The 4-second Undo bar for a send, a dismiss or a later.
struct UndoBar: View {
    let text: String
    let onUndo: () -> Void

    var body: some View {
        HStack {
            Text(text).font(.callout).lineLimit(2)
            Spacer()
            Button("Undo", action: onUndo).bold().foregroundStyle(Palette.primary)
        }
        .padding(.horizontal, 16).padding(.vertical, 12)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .padding(.horizontal)
        .padding(.bottom, 8)
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }
}
