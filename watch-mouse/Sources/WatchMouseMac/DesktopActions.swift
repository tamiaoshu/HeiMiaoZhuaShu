import AppKit
import ApplicationServices
import Darwin
import WatchMouseCore

/// 系统接口只读解析；不存在或读取失败时明确不可用，绝不写入系统快捷键设置。
final class SystemShortcutReader {
    typealias ReadValue = @convention(c) (Int32, UnsafeMutablePointer<UInt16>, UnsafeMutablePointer<UInt16>, UnsafeMutablePointer<UInt32>) -> Int32
    typealias ReadEnabled = @convention(c) (Int32) -> Bool
    private let library = dlopen("/System/Library/Frameworks/ApplicationServices.framework/ApplicationServices", RTLD_LAZY)
    private let readValue: ReadValue?
    private let readEnabled: ReadEnabled?
    init() {
        readValue = library.flatMap { dlsym($0, "CGSGetSymbolicHotKeyValue") }.map { unsafeBitCast($0, to: ReadValue.self) }
        readEnabled = library.flatMap { dlsym($0, "CGSIsSymbolicHotKeyEnabled") }.map { unsafeBitCast($0, to: ReadEnabled.self) }
    }
    func current(_ action: DesktopAction) -> ShortcutAvailability {
        let id: Int32
        switch action { case .missionControl: id = 32; case .appWindows: id = 33; case .previousSpace: id = 79; case .nextSpace: id = 81; default: return ShortcutAvailability(enabled: nil, keyCode: nil, flags: nil) }
        if let readValue, let readEnabled {
            guard readEnabled(id) else { return ShortcutAvailability(enabled: false, keyCode: nil, flags: nil) }
            var character: UInt16 = 0, code = UInt16.max, flags: UInt32 = 0
            guard readValue(id, &character, &code, &flags) == 0 else { return ShortcutAvailability(enabled: nil, keyCode: nil, flags: nil) }
            return ShortcutAvailability(enabled: true, keyCode: code, flags: UInt64(flags))
        }
        // 查询接口不可用时，只接受偏好中明确保存的完整键位；不猜测未写入的系统默认值。
        let prefs = CFPreferencesCopyAppValue("AppleSymbolicHotKeys" as CFString, "com.apple.symbolichotkeys" as CFString) as? [String: Any]
        let entry = prefs?[String(id)] as? [String: Any]
        let enabled = entry?["enabled"] as? Bool
        let value = entry?["value"] as? [String: Any]
        let parameters = value?["parameters"] as? [NSNumber]
        guard enabled == true, value?["type"] as? String == "standard", let parameters, parameters.count == 3,
              parameters[1].intValue >= 0, parameters[1].intValue < 65535, parameters[2].int64Value >= 0 else {
            return ShortcutAvailability(enabled: enabled == false ? false : nil, keyCode: nil, flags: nil)
        }
        return ShortcutAvailability(enabled: true, keyCode: parameters[1].uint16Value, flags: parameters[2].uint64Value)
    }
}

final class DesktopActions {
    typealias DockCall = @convention(c) (CFString, Int32) -> Int32
    private let library = dlopen("/System/Library/Frameworks/ApplicationServices.framework/ApplicationServices", RTLD_LAZY)
    private let dockCall: DockCall?
    private var routing: DockActionRouting
    private let shortcuts = SystemShortcutReader()
    private lazy var navigation = ContentNavigation(log: log)
    var consumesHorizontalScroll: Bool { navigation.handlesFrontmostApplication }
    func cancelPendingNavigation() { navigation.cancel() }
    private let log: (String) -> Void
    private var magnification = NativeMagnificationStatus(available: NativeMagnification.events(for: .zoomIn, at: .zero) != nil && NativeMagnification.events(for: .zoomOut, at: .zero) != nil)
    init(log: @escaping (String) -> Void) {
        self.log = log
        dockCall = library.flatMap { dlsym($0, "CoreDockSendNotification") }.map { unsafeBitCast($0, to: DockCall.self) }
        routing = DockActionRouting(resolved: dockCall != nil)
        for action in [DesktopAction.missionControl, .appWindows] {
            log("event=action-backend action=\(action.rawValue) backend=\(dockCall == nil ? "shortcut" : "dock") reason=\(dockCall == nil ? "dock-symbol-unavailable" : "resolved")")
        }
        log("event=zoom-backend backend=native-magnify available=\(magnification.available) reason=\(String(reflecting: magnification.reason ?? "none")) fallback=none")
        for action in [DesktopAction.previousSpace, .nextSpace] {
            let state = shortcuts.current(action)
            log("event=space-shortcut-status action=\(action.rawValue) available=\(state.binding != nil) keyCode=\(state.binding.map { String($0.keyCode) } ?? "unknown") flags=\(state.binding.map { String($0.flags) } ?? "unknown") reason=\(String(reflecting: state.reason ?? "none"))")
        }
    }
    func status(_ action: DesktopAction) -> (available: Bool, title: String) {
        if action.isNavigation { return (true, "浏览器历史/视频按钮") }
        if action == .zoomIn || action == .zoomOut { return (magnification.available, magnification.title) }
        if routing.usesDock(action) { return (true, "Dock 通知") }
        let shortcut = shortcuts.current(action)
        return (shortcut.binding != nil, shortcut.reason.map { "不可用：\($0)" } ?? "系统快捷键")
    }
    func execute(_ action: DesktopAction) {
        let success: Bool
        if action.isNavigation { navigation.execute(action); return }
        if action == .zoomIn || action == .zoomOut { success = zoom(action) }
        else {
            success = routing.execute(action, dock: { [self] in
                guard let dockCall else { return false }
                let message = action == .missionControl ? "com.apple.expose.awake" : "com.apple.expose.front.awake"
                let error = dockCall(message as CFString, 0)
                if error != 0 { log("event=dock-action-failed action=\(action.rawValue) error=\(error)") }
                return error == 0
            }, shortcut: { [self] in injectShortcut(action) }, fallback: { [self] in
                log("event=action-backend action=\(action.rawValue) backend=shortcut reason=dock-call-failed")
            })
        }
        log("event=desktop-action action=\(action.rawValue) success=\(success)")
    }
    private func injectShortcut(_ action: DesktopAction) -> Bool {
        let availability = shortcuts.current(action)
        guard let binding = availability.binding else {
            log("event=action-unavailable action=\(action.rawValue) reason=\(String(reflecting: availability.reason ?? "unknown"))")
            return false
        }
        guard let down = CGEvent(keyboardEventSource: nil, virtualKey: binding.keyCode, keyDown: true),
              let up = CGEvent(keyboardEventSource: nil, virtualKey: binding.keyCode, keyDown: false) else { return false }
        down.flags = CGEventFlags(rawValue: binding.flags); up.flags = []
        down.post(tap: .cghidEventTap); up.post(tap: .cghidEventTap)
        log("event=action-shortcut action=\(action.rawValue) keyCode=\(binding.keyCode) flags=\(binding.flags)")
        return true
    }
    private func zoom(_ action: DesktopAction) -> Bool {
        let app = NSWorkspace.shared.frontmostApplication
        let name = String(reflecting: app?.localizedName ?? app?.bundleIdentifier ?? "unknown")
        guard magnification.available else {
            log("event=zoom-unavailable app=\(name) reason=\(String(reflecting: magnification.reason ?? "unknown")) fallback=none")
            return false
        }
        guard let location = CGEvent(source: nil)?.location else {
            log("event=zoom-unavailable app=\(name) reason=cursor-location-unreadable fallback=none")
            return false
        }
        guard let events = NativeMagnification.events(for: action, at: location) else {
            magnification.failed()
            log("event=zoom-backend backend=native-magnify available=false reason=\(String(reflecting: magnification.reason!)) fallback=none")
            return false
        }
        // 使用实际光标位置命中内容视图；不激活窗口，不修改网页/应用菜单缩放比例。
        // 一次分级动作包含完整生命周期，不让断链或暂停留下未结束的手势。
        for event in events { event.post(tap: .cghidEventTap) }
        log("event=zoom-native app=\(name) action=\(action.rawValue) x=\(location.x) y=\(location.y) delta=\(action == .zoomIn ? NativeMagnification.step : -NativeMagnification.step) result=posted fallback=none")
        return true
    }
}
