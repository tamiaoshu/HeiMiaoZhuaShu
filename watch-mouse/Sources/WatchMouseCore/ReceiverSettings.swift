import Foundation

public struct ReceiverSettings: Equatable {
    public static let sensitivities = ReceiverTuning.sensitivityChoices
    public static let deadzones = ReceiverTuning.deadzoneChoices
    public static let scrollSpeeds = ReceiverTuning.scrollSpeedChoices
    public static let accelerationStrengths = ReceiverTuning.accelerationStrengthChoices
    public var controlEnabled: Bool
    public var sensitivity: Double
    public var invertX = false
    public var invertY = false
    public var deadzone = ReceiverTuning.defaultDeadzone
    public var scrollSpeed = ReceiverTuning.defaultScrollSpeed
    public var invertScroll = false
    public var accelerationEnabled = ReceiverTuning.defaultAccelerationEnabled
    public var accelerationStrength = ReceiverTuning.defaultAccelerationStrength
    public var dragPrecisionEnabled = ReceiverTuning.defaultDragPrecisionEnabled
    public var enabledActions = Set(DesktopAction.allCases)
    public init(controlEnabled: Bool = false, sensitivity: Double = ReceiverTuning.defaultSensitivity) {
        self.controlEnabled = controlEnabled; self.sensitivity = sensitivity
    }
    public static func load(from defaults: UserDefaults = .standard) -> ReceiverSettings {
        func choice(_ key: String, _ values: [Double], _ fallback: Double) -> Double {
            let value = defaults.double(forKey: key)
            return defaults.object(forKey: key) != nil && values.contains(value) ? value : fallback
        }
        func flag(_ key: String, _ fallback: Bool = false) -> Bool {
            defaults.object(forKey: key) == nil ? fallback : defaults.bool(forKey: key)
        }
        var settings = ReceiverSettings(controlEnabled: flag("controlEnabled"), sensitivity: choice("sensitivity", sensitivities, ReceiverTuning.defaultSensitivity))
        settings.invertX = flag("invertX"); settings.invertY = flag("invertY")
        settings.deadzone = choice("deadzone", deadzones, ReceiverTuning.defaultDeadzone)
        settings.scrollSpeed = choice("scrollSpeed", scrollSpeeds, ReceiverTuning.defaultScrollSpeed)
        settings.invertScroll = flag("invertScroll")
        settings.accelerationEnabled = flag("accelerationEnabled", ReceiverTuning.defaultAccelerationEnabled)
        settings.accelerationStrength = choice("accelerationStrength", accelerationStrengths, ReceiverTuning.defaultAccelerationStrength)
        settings.dragPrecisionEnabled = flag("dragPrecisionEnabled", ReceiverTuning.defaultDragPrecisionEnabled)
        for action in DesktopAction.allCases {
            let key = "gesture.\(action.rawValue)"
            if defaults.object(forKey: key) != nil && !defaults.bool(forKey: key) { settings.enabledActions.remove(action) }
        }
        return settings
    }
    public func save(to defaults: UserDefaults = .standard) {
        let values: [String: Any] = ["controlEnabled": controlEnabled, "sensitivity": sensitivity,
            "invertX": invertX, "invertY": invertY, "deadzone": deadzone,
            "scrollSpeed": scrollSpeed, "invertScroll": invertScroll, "accelerationEnabled": accelerationEnabled,
            "accelerationStrength": accelerationStrength, "dragPrecisionEnabled": dragPrecisionEnabled]
        for (key, value) in values { defaults.set(value, forKey: key) }
        for action in DesktopAction.allCases { defaults.set(enabledActions.contains(action), forKey: "gesture.\(action.rawValue)") }
    }
    public func configure(_ mapper: inout PointerMapper) {
        mapper.sensitivity = sensitivity; mapper.invertX = invertX; mapper.invertY = invertY
        mapper.deadzone = deadzone; mapper.accelerationEnabled = accelerationEnabled
        mapper.accelerationStrength = accelerationStrength
    }
    public func adjustForDrag(_ delta: PointerDelta, held: Set<PointerButton>) -> PointerDelta {
        let ratio = dragPrecisionEnabled && held.contains(.left) ? ReceiverTuning.dragSensitivityRatio : 1
        return PointerDelta(dx: delta.dx * ratio, dy: delta.dy * ratio)
    }
    /// 像素位移不走角度、死区或 Mac 的第二次加速。
    public func mapPointer(x: Float, y: Float) -> PointerDelta {
        guard x.isFinite, y.isFinite else { return .zero }
        return PointerDelta(dx: Double(x) * sensitivity * (invertX ? -1 : 1), dy: Double(y) * sensitivity * (invertY ? -1 : 1))
    }
    public var logValues: String {
        "sensitivity=\(sensitivity) invertX=\(invertX) invertY=\(invertY) deadzone=\(deadzone) " +
        "scrollSpeed=\(scrollSpeed) invertScroll=\(invertScroll) acceleration=\(accelerationEnabled) " +
        "accelerationStrength=\(accelerationStrength) dragPrecision=\(dragPrecisionEnabled) dragRatio=\(ReceiverTuning.dragSensitivityRatio)"
    }
}
