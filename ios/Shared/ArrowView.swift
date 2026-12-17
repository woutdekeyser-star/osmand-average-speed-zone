import SwiftUI

/// The one arrow used everywhere (app screen, Live Activity, picture-in-picture), drawn like
/// ArrowArt in the Android app. Colour and direction come from the same comparison:
/// over = true: red arrow pointing DOWN; over = false: green arrow pointing UP.
struct ArrowShape: Shape {
    var over: Bool

    func path(in r: CGRect) -> Path {
        let w = r.width, h = r.height
        let inset = w * 0.03, headH = h * 0.42, shaftL = w * 0.2, shaftR = w * 0.8
        var p = Path()
        if over {
            p.move(to: CGPoint(x: shaftL, y: inset))
            p.addLine(to: CGPoint(x: shaftR, y: inset))
            p.addLine(to: CGPoint(x: shaftR, y: h - headH))
            p.addLine(to: CGPoint(x: w - inset, y: h - headH))
            p.addLine(to: CGPoint(x: w / 2, y: h - inset))
            p.addLine(to: CGPoint(x: inset, y: h - headH))
            p.addLine(to: CGPoint(x: shaftL, y: h - headH))
        } else {
            p.move(to: CGPoint(x: w / 2, y: inset))
            p.addLine(to: CGPoint(x: w - inset, y: headH))
            p.addLine(to: CGPoint(x: shaftR, y: headH))
            p.addLine(to: CGPoint(x: shaftR, y: h - inset))
            p.addLine(to: CGPoint(x: shaftL, y: h - inset))
            p.addLine(to: CGPoint(x: shaftL, y: headH))
            p.addLine(to: CGPoint(x: inset, y: headH))
        }
        p.closeSubpath()
        return p.offsetBy(dx: r.minX, dy: r.minY)
    }
}

enum ArrowColors {
    static let red = Color(red: 211 / 255, green: 47 / 255, blue: 47 / 255)
    static let green = Color(red: 46 / 255, green: 125 / 255, blue: 50 / 255)
}

/// Arrow with the number inside, as in the Android app's widget icon and pop-up.
struct ArrowView: View {
    var over: Bool
    var label: String
    var showUnit = false

    var body: some View {
        GeometryReader { g in
            let w = g.size.width, h = g.size.height
            let size: CGFloat = label.count <= 1 ? w * 0.46 : (label.count == 2 ? w * 0.40 : w * 0.31)
            ZStack {
                ArrowShape(over: over).fill(over ? ArrowColors.red : ArrowColors.green)
                ArrowShape(over: over).stroke(Color.white, style: StrokeStyle(lineWidth: w * 0.04, lineJoin: .round))
                VStack(spacing: 0) {
                    if showUnit && over { Text("km/h").font(.system(size: w * 0.12)) }
                    Text(label).font(.system(size: size, weight: .bold)).minimumScaleFactor(0.5).lineLimit(1)
                    if showUnit && !over { Text("km/h").font(.system(size: w * 0.12)) }
                }
                .foregroundStyle(.white)
                .shadow(color: .black.opacity(0.6), radius: w * 0.02)
                .position(x: w / 2, y: (over ? h * 0.45 : h * 0.57))
            }
        }
        .aspectRatio(0.8, contentMode: .fit)
    }
}
