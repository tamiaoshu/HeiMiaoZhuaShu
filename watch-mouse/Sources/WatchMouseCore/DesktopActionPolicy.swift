import Foundation

public struct SystemShortcut: Equatable {
    public let keyCode: UInt16
    public let flags: UInt64
    public init(keyCode: UInt16, flags: UInt64) { self.keyCode = keyCode; self.flags = flags }
}
public struct ShortcutAvailability: Equatable {
    public let binding: SystemShortcut?
    public let reason: String?
    public init(enabled: Bool?, keyCode: UInt16?, flags: UInt64?) {
        if enabled == false { binding = nil; reason = "系统快捷键已停用" }
        else if enabled == true, let code = keyCode, code != UInt16.max, let flags {
            binding = SystemShortcut(keyCode: code, flags: flags); reason = nil
        } else { binding = nil; reason = "无法读取系统当前键位" }
    }
}
/// Dock 的失败按动作分别锁定为快捷键后端，避免每次手势重复尝试失败接口。
public struct DockActionRouting {
    private var dockActions: Set<DesktopAction>
    public init(resolved: Bool) { dockActions = resolved ? [.missionControl, .appWindows] : [] }
    public func usesDock(_ action: DesktopAction) -> Bool { dockActions.contains(action) }
    public mutating func execute(_ action: DesktopAction, dock: () -> Bool, shortcut: () -> Bool, fallback: () -> Void) -> Bool {
        if dockActions.contains(action) {
            if dock() { return true }
            dockActions.remove(action); fallback()
        }
        return shortcut()
    }
}

/// 构造检查与运行期失败共用状态；失败后菜单、日志与执行行为保持一致。
public struct NativeMagnificationStatus {
    public private(set) var reason: String?
    public var available: Bool { reason == nil }
    public var title: String { reason.map { "不可用：\($0)" } ?? "光标处原生捏合" }
    public init(available: Bool) { reason = available ? nil : "系统未通过原生捏合事件回读检查" }
    public mutating func failed() { reason = "原生捏合事件构造或回读失败" }
}
