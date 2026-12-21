import AppKit
import ApplicationServices
import WatchMouseCore

/// 导航与原生捏合相互独立；只点击当前应用实际存在且启用的导航控件，不猜测网站快捷键。
final class ContentNavigation {
    private var generation = 0
    func cancel() { generation += 1 }
    private let log: (String) -> Void
    init(log: @escaping (String) -> Void) { self.log = log }
    var handlesFrontmostApplication: Bool {
        guard let app = NSWorkspace.shared.frontmostApplication else { return false }
        return NavigationContext.classify(bundle: app.bundleIdentifier ?? "", name: app.localizedName ?? "", url: nil) != .other
    }
    private func attribute(_ element: AXUIElement, _ name: String) -> CFTypeRef? {
        var result: CFTypeRef?
        return AXUIElementCopyAttributeValue(element, name as CFString, &result) == .success ? result : nil
    }
    func execute(_ action: DesktopAction) {
        guard action.isNavigation, handlesFrontmostApplication, let app = NSWorkspace.shared.frontmostApplication else { return }
        let ticket = generation
        let pid = app.processIdentifier, bundle = app.bundleIdentifier ?? "", name = app.localizedName ?? "unknown"
        let previous = action == .navigatePrevious
        // AX 查询放后台，避免等待网页可访问树时阻塞 BLE 收包和安全释放计时。
        DispatchQueue.global(qos: .userInitiated).async { [self] in
            let root = AXUIElementCreateApplication(pid)
            AXUIElementSetMessagingTimeout(root, Float(ReceiverTuning.navigationAXTimeout))
            let windowValue = attribute(root, kAXFocusedWindowAttribute)
            let window = windowValue.flatMap { CFGetTypeID($0) == AXUIElementGetTypeID() ? ($0 as! AXUIElement) : nil }
            var document = window.flatMap { attribute($0, kAXDocumentAttribute) as? String }
            let context = NavigationContext.classify(bundle: bundle, name: name, url: document)
            // 文档 URL 通常在 focused window；部分浏览器放在 WebArea，有限遍历时再读取。
            var candidates: [(AXUIElement, String)] = [], menuCandidates: [(AXUIElement, String)] = []
            let deadline = ProcessInfo.processInfo.systemUptime + ReceiverTuning.navigationSearchBudget
            var visited = 0
            func walk(_ element: AXUIElement, menu: Bool, depth: Int = 0) {
                guard depth < ReceiverTuning.navigationMaxDepth, visited < ReceiverTuning.navigationMaxNodes, ProcessInfo.processInfo.systemUptime < deadline else { return }; visited += 1
                let role = attribute(element, kAXRoleAttribute) as? String ?? ""
                if document == nil, role == "AXWebArea" { document = (attribute(element, "AXURL") as? URL)?.absoluteString ?? attribute(element, kAXDocumentAttribute) as? String }
                if (role == kAXButtonRole || role == kAXMenuItemRole), attribute(element, kAXEnabledAttribute) as? Bool == true {
                    let labels = [kAXTitleAttribute, kAXDescriptionAttribute, kAXHelpAttribute].compactMap { attribute(element, $0) as? String }
                    for label in labels { if menu { menuCandidates.append((element, label)) } else { candidates.append((element, label)) } }
                    // 浏览器历史菜单的标准快捷键优先，不把视频播放“快进/后退”当页面导航。
                    if menu, attribute(element, kAXMenuItemCmdCharAttribute) as? String == (previous ? "[" : "]"),
                       (attribute(element, kAXMenuItemCmdModifiersAttribute) as? NSNumber)?.intValue == 0 {
                        menuCandidates.insert((element, previous ? "back" : "forward"), at: 0)
                    }
                }
                for child in attribute(element, kAXChildrenAttribute) as? [AXUIElement] ?? [] { walk(child, menu: menu, depth: depth + 1) }
            }
            // 历史菜单先读，避免大网页耗完预算；视频按钮从内容区读取。
            if context != .video, let value = attribute(root, kAXMenuBarAttribute), CFGetTypeID(value) == AXUIElementGetTypeID() { walk(value as! AXUIElement, menu: true) }
            if let window { walk(window, menu: false) }
            let actual = NavigationContext.classify(bundle: bundle, name: name, url: document)
            let video = actual == .video || context == .video || candidates.contains { NavigationLabels.matches($0.1, previous: previous, video: true) }
            let selected = (video ? candidates : menuCandidates + candidates).first { NavigationLabels.matches($0.1, previous: previous, video: video) }
            DispatchQueue.main.async { [self] in
                guard generation == ticket else { log("event=navigation-unavailable app=\(String(reflecting: name)) reason=input-reset"); return }
                guard NSWorkspace.shared.frontmostApplication?.processIdentifier == pid else {
                    log("event=navigation-unavailable app=\(String(reflecting: name)) reason=frontmost-app-changed"); return
                }
                guard let selected else {
                    log("event=navigation-unavailable app=\(String(reflecting: name)) context=\(video ? "video" : "browser") reason=no-enabled-navigation-control"); return
                }
                let result = AXUIElementPerformAction(selected.0, kAXPressAction as CFString)
                log("event=navigation app=\(String(reflecting: name)) context=\(video ? "video" : "browser") direction=\(previous ? "previous" : "next") control=\(String(reflecting: selected.1)) error=\(result.rawValue)")
            }
        }
    }
}
