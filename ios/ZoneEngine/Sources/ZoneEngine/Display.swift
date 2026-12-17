import Foundation

/// A big value and a small line under it.
public struct WidgetText: Equatable, Sendable {
    public let value: String
    public let caption: String
    public init(_ value: String, _ caption: String) {
        self.value = value
        self.caption = caption
    }
}

public enum AdviceIcon: Sendable { case none, up, hold, down }

/// The texts for every view of the zone, plus the arrow. Same as `DisplayState` in the Kotlin engine.
public struct DisplayState: Equatable, Sendable {
    public let limit: WidgetText
    public let current: WidgetText
    public let average: WidgetText
    public let advice: WidgetText
    public let deviation: WidgetText
    public let summary: WidgetText
    public let adviceIcon: AdviceIcon
    /// The arrow. True when the zone average is above the limit (red arrow pointing down), false
    /// when at or below it (green arrow pointing up), nil outside a zone.
    public let overLimit: Bool?
    /// How far the zone average is from the limit, without sign: "0,4" below 1 km/h, else "6".
    public let deviationLabel: String
    /// The deviation, with "km/h over" or "km/h under" under it.
    public let arrow: WidgetText
}

/// Turns engine output into texts. Same rules as `Display` in the Kotlin engine.
public enum Display {
    private static let dash = "—"
    public static let arrowUp = "▲"
    public static let arrowDown = "▼"
    public static let holdMark = "●"
    private static let hidden = WidgetText("", "")

    /// Shown when not inside a zone: everything empty.
    public static func idle() -> DisplayState {
        DisplayState(
            limit: hidden, current: hidden, average: hidden, advice: hidden, deviation: hidden,
            summary: hidden, adviceIcon: .none, overLimit: nil, deviationLabel: "", arrow: hidden
        )
    }

    public static func placeholder() -> WidgetText { WidgetText(dash, "") }

    public static func of(_ s: ZoneStatus) -> DisplayState {
        let arrow: String
        let icon: AdviceIcon
        switch s.advice {
        case .speedUp: (arrow, icon) = (arrowUp, .up)
        case .hold: (arrow, icon) = (holdMark, .hold)
        case .slowDown: (arrow, icon) = (arrowDown, .down)
        }
        let target = s.targetSpeedKmh
        let adviceValue: String
        if target.isInfinite {
            adviceValue = arrow
        } else if target <= 0.5 {
            adviceValue = "\(arrow) 0"
        } else {
            adviceValue = "\(arrow) \(kRound(target))"
        }
        let adviceCaption: String
        switch s.advice {
        case .speedUp: adviceCaption = "max km/h, can go faster"
        case .hold: adviceCaption = "max km/h, hold speed"
        case .slowDown: adviceCaption = "max km/h, slow down"
        }
        let limitText = String(kRound(s.zone.maxSpeedKmh))
        return DisplayState(
            limit: WidgetText(
                limitText,
                s.distanceRemainingMeters.isNaN ? "limit" : "limit, \(km(s.distanceRemainingMeters)) left"
            ),
            current: WidgetText(String(kRound(s.currentSpeedKmh)), "km/h"),
            average: WidgetText(String(kRound(s.averageSpeedKmh)), "avg km/h"),
            advice: WidgetText(adviceValue, adviceCaption),
            deviation: WidgetText(signed(s.deviationKmh), "km/h vs limit (\(signed(s.deviationPercent))%)"),
            summary: WidgetText(
                "\(kRound(s.averageSpeedKmh)) / \(limitText)",
                "avg / limit, \(adviceValue) max, \(signed(s.deviationKmh)) km/h"
            ),
            adviceIcon: icon,
            overLimit: s.deviationKmh > 0.0,
            deviationLabel: deviationLabel(s.deviationKmh),
            arrow: WidgetText(deviationLabel(s.deviationKmh), s.deviationKmh > 0.0 ? "km/h over" : "km/h under")
        )
    }

    /// The number in the arrow: one decimal (decimal comma) below 1 km/h, whole numbers from 1 up.
    public static func deviationLabel(_ deviationKmh: Double) -> String {
        let a = abs(deviationKmh)
        let oneDecimal = String(format: "%.1f", a)
        // Below 1 by the shown decimal: 0.96 would print as "1,0", so it gets the whole number "1".
        if let shown = Double(oneDecimal), shown < 1.0 {
            return oneDecimal.replacingOccurrences(of: ".", with: ",")
        }
        return String(kRound(a))
    }

    /// Summary after leaving a zone.
    public static func finished(_ exit: ZoneExit) -> String {
        let avg = kRound(exit.averageSpeedKmh)
        let limit = kRound(exit.zone.maxSpeedKmh)
        switch exit.reason {
        case .completed: return "\(exit.zone.name): average \(avg) km/h (limit \(limit))"
        default: return "\(exit.zone.name): left the zone"
        }
    }

    private static func signed(_ v: Double) -> String {
        let r = kRound(v)
        if r > 0 { return "+\(r)" }
        if r < 0 { return "−\(abs(r))" }
        return "0"
    }

    private static func km(_ m: Double) -> String {
        m >= 1000 ? String(format: "%.1f km", m / 1000) : "\(kRound(m)) m"
    }
}
