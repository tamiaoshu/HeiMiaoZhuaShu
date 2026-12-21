import AppKit
import ApplicationServices
import Carbon
import WatchMouseCore

final class VoiceReceiver {
    private struct Session {
        let source: String
        let pid: pid_t
        let element: AXUIElement
        var caret: Int?
        var selectedLength: Int
        let originalInput: TISInputSource?
        let voiceLayout: TISInputSource?
        var buffer = VoiceEditBuffer()
        var budget = VoiceLengthBudget()
        var pendingUntil: TimeInterval?
        var chat: VoiceChatDraft?
    }

    // 与 Android VoiceWire 对齐。等待只发生在建立会话时，绝不重试编辑指令。
    enum Reply: UInt8 {
        case rejected = 2, noFocus, selection, password, disabled, permission, moved, unconfirmed, waiting
    }
    private(set) var reply = Reply.rejected
    private struct PendingFocus {
        let source: String
        let pid: pid_t
        let window: AXUIElement
        let deadline: TimeInterval
    }
    // 本机选字会打断远程编辑。只保留原控件身份，不保留可回删的文字额度。
    private struct InterruptedTarget {
        let source: String
        let pid: pid_t
        let element: AXUIElement
        let canStartText: Bool
    }
    private var interrupted: InterruptedTarget?
    // 自绘输入框常常没有 AXFocusedUIElement。只对实际点过文字光标或已核对的微信打字区保留凭据。
    private struct ChatClick {
        let pid: pid_t
        let window: AXUIElement
        let time: TimeInterval
        let frame: CGRect
        let phone: String?
    }
    private var phonePress: (click: WeChatComposeClick, pid: pid_t, textCursor: Bool)?
    private struct PhoneTap {
        let press: WeChatComposeClick
        let release: WeChatComposeClick
        let pid: pid_t
        let textCursor: Bool
    }
    private var phoneTap: PhoneTap?
    private var chatClick: ChatClick?
    private struct ChatPress {
        let number: Int
        let point: CGPoint
        let textCursor: Bool
    }
    private var pressed: ChatPress?
    private var cursorCheck: DispatchWorkItem?
    private var pendingFocus: PendingFocus?
    private var session: Session?
    private let log: (String) -> Void
    private static let eventMarker: Int64 = 0x574D_564F_4943_45
    var source: String? { session?.source ?? pendingFocus?.source ?? interrupted?.source }
    func isChatInput(from source: String) -> Bool { session?.source == source && session?.chat != nil }

    init(log: @escaping (String) -> Void) { self.log = log }

    func disconnectPhone(_ source: String) {
        if phoneTap?.release.source == source { phoneTap = nil }
        if phonePress?.click.source == source { phonePress = nil }
        if chatClick?.phone == source { chatClick = nil }
        invalidate(reason: "disconnected", from: source)
    }

    func invalidate(reason: String, from source: String? = nil) {
        if source == nil || source == interrupted?.source { interrupted = nil }
        if let pendingFocus, source == nil || pendingFocus.source == source {
            self.pendingFocus = nil
            log("event=voice-focus-cancelled reason=\(reason)")
        }
        guard let session, source == nil || source == session.source else { return }
        self.session = nil
        if let original = session.originalInput, let layout = session.voiceLayout,
           let active = TISCopyCurrentKeyboardInputSource()?.takeRetainedValue(), CFEqual(active, layout) {
            _ = TISSelectInputSource(original)
        }
        log("event=voice-end reason=\(reason) editableCharacters=\(session.budget.count)")
    }

    // 直接接收已配对手机实际投递的左键，不依赖系统是否回送合成鼠标事件。
    // 只接管微信，其他应用仍走原有的全局观察和原生控件检查。
    func observePhoneButton(_ event: CGEvent, from source: String) {
        let point = event.location
        let screenPoint = CGPoint(x: point.x, y: CGDisplayBounds(CGMainDisplayID()).height - point.y)
        let number = NSWindow.windowNumber(at: screenPoint, belowWindowWithWindowNumber: 0)
        let sample = WeChatComposeClick(source: source, number: number, point: point,
                                        time: ProcessInfo.processInfo.systemUptime)
        if event.type == .leftMouseDown {
            phonePress = nil
            guard !IsSecureEventInputEnabled(), let info = Self.windowInfo(number),
                  let pid = info[kCGWindowOwnerPID as String] as? pid_t,
                  Self.isWeChat(NSRunningApplication(processIdentifier: pid)) else { return }
            event.setIntegerValueField(.eventSourceUserData, value: Self.eventMarker)
            interruptForInput()
            phonePress = (sample, pid, Self.textCursor(at: point))
            return
        }
        guard event.type == .leftMouseUp, let down = phonePress else { return }
        phonePress = nil
        event.setIntegerValueField(.eventSourceUserData, value: Self.eventMarker)
        guard down.click.source == source, number == down.click.number else { return }

        let beam = (down.textCursor && Self.near(down.click.point, point)) || Self.textCursor(at: point)
        phoneTap = PhoneTap(press: down.click, release: sample, pid: down.pid, textCursor: beam)
        log("event=voice-phone-click")
    }

    // 点入后台微信后，前台切换可能晚于抬键。等手机真正请求输入时，再核对点击原件。
    private func resolvePhoneTap(for front: NSRunningApplication, source: String, now: TimeInterval) {
        guard let tap = phoneTap, tap.pid == front.processIdentifier, tap.release.source == source,
              (0...90).contains(now - tap.release.time), Self.isWeChat(front),
              let click = chatWindow(tap.release.number, at: tap.release.point,
                                     time: tap.release.time, phone: source) else { return }
        let beam = tap.textCursor || Self.textCursor(at: tap.release.point)
        if !beam {
            guard tap.press.matches(release: tap.release, in: click.frame),
                  attribute(click.window, kAXMainAttribute) as? Bool == true,
                  let title = attribute(click.window, kAXTitleAttribute) as? String,
                  ["微信", "微信2", "WeChat", "WeChat2", "Weixin"].contains(title) else { return }
        }
        phoneTap = nil
        confirmChatClick(click)
        log("event=voice-phone-target mode=\(beam ? "cursor" : "composer")")
    }

    func observedLocalInput(_ event: NSEvent) {
        guard event.cgEvent?.getIntegerValueField(.eventSourceUserData) != Self.eventMarker else { return }
        phonePress = nil
        if event.type == .leftMouseUp {
            defer { pressed = nil }
            chatClick = nil
            guard let pressed, pressed.number == event.windowNumber,
                  let point = event.cgEvent?.location, let click = chatWindow(event.windowNumber, at: point, time: event.timestamp) else { return }
            // 松手后陀螺仪可能已把鼠标移走。仅同一窗口、同一点的按下可证明这次点击命中文字。
            if (pressed.textCursor && Self.near(pressed.point, point)) || Self.textCursor(at: point) {
                confirmChatClick(click)
            } else {
                // 微信刚激活时可能晚一帧才换成工字光标。只补查原点击，不移动鼠标、不重放输入。
                let check = DispatchWorkItem { [weak self] in
                    guard let self, NSWorkspace.shared.frontmostApplication?.processIdentifier == click.pid,
                          !IsSecureEventInputEnabled(), Self.textCursor(at: point),
                          NSWindow.windowNumber(at: NSEvent.mouseLocation, belowWindowWithWindowNumber: 0) == pressed.number,
                          let window = self.focusedWindow(click.pid), CFEqual(window, click.window) else { return }
                    self.confirmChatClick(click)
                }
                cursorCheck = check
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.09, execute: check)
            }
            return
        }
        interruptForInput()
        if event.type == .leftMouseDown, let point = event.cgEvent?.location {
            pressed = ChatPress(number: event.windowNumber, point: point,
                                textCursor: Self.isChatApp(NSWorkspace.shared.frontmostApplication) &&
                                    !IsSecureEventInputEnabled() && Self.textCursor(at: point))
        }
    }

    private func interruptForInput() {
        phoneTap = nil
        cursorCheck?.cancel()
        cursorCheck = nil
        pressed = nil
        if chatClick != nil { log("event=voice-chat-focus-cleared reason=local-input") }
        chatClick = nil
        if let current = session {
            invalidate(reason: "local-input")
            guard current.chat == nil, !current.buffer.hasPartialEdit else { return }
            interrupted = InterruptedTarget(source: current.source, pid: current.pid, element: current.element,
                                            canStartText: current.budget.count == 0 && current.pendingUntil == nil)
        } else if pendingFocus != nil || interrupted?.pid != NSWorkspace.shared.frontmostApplication?.processIdentifier {
            invalidate(reason: "local-input")
        }
    }

    func clearChatFocus(for pid: pid_t? = nil) {
        cursorCheck?.cancel()
        cursorCheck = nil
        if pid == nil { pressed = nil }
        if pid == nil || phonePress?.pid == pid { phonePress = nil }
        if pid == nil || phoneTap?.pid == pid { phoneTap = nil }
        if let chatClick, pid == nil || chatClick.pid == pid {
            self.chatClick = nil
            log("event=voice-chat-focus-cleared reason=deactivated")
        }
        if let current = session, current.chat != nil, pid == nil || current.pid == pid {
            invalidate(reason: "chat-deactivated")
        }
    }

    private func confirmChatClick(_ click: ChatClick) {
        chatClick = click
        log("event=voice-chat-focus-ready")
    }

    private static func near(_ lhs: CGPoint, _ rhs: CGPoint) -> Bool {
        hypot(lhs.x - rhs.x, lhs.y - rhs.y) <= 4
    }

    private static func textCursor(at point: CGPoint) -> Bool {
        guard let location = CGEvent(source: nil)?.location, near(location, point),
              let cursor = NSCursor.currentSystem, cursor.hotSpot == NSCursor.iBeam.hotSpot,
              cursor.image.size == NSCursor.iBeam.image.size,
              let image = cursor.image.tiffRepresentation else { return false }
        return image == NSCursor.iBeam.image.tiffRepresentation
    }

    private static func isChatApp(_ app: NSRunningApplication?) -> Bool {
        guard let id = app?.bundleIdentifier else { return false }
        return ["com.tencent.xinWeChat", "com.tencent.xinWeChat2", "com.tencent.qq", "com.electron.lark"].contains(id)
    }

    private static func isWeChat(_ app: NSRunningApplication?) -> Bool {
        guard let id = app?.bundleIdentifier else { return false }
        return id == "com.tencent.xinWeChat" || id == "com.tencent.xinWeChat2"
    }

    private static func windowInfo(_ windowNumber: Int) -> [String: Any]? {
        guard let number = CGWindowID(exactly: windowNumber), number != 0 else { return nil }
        return (CGWindowListCopyWindowInfo(.optionIncludingWindow, number) as? [[String: Any]])?.first
    }

    private func chatWindow(_ number: Int, at point: CGPoint, time: TimeInterval, phone: String? = nil) -> ChatClick? {
        // 不把普通应用的任意窗口当作输入框。微信双开版使用独立的应用标识。
        guard let front = NSWorkspace.shared.frontmostApplication, Self.isChatApp(front), !IsSecureEventInputEnabled(),
              let info = Self.windowInfo(number),
              info[kCGWindowOwnerPID as String] as? pid_t == front.processIdentifier,
              let bounds = info[kCGWindowBounds as String] as? NSDictionary,
              let hitFrame = CGRect(dictionaryRepresentation: bounds),
              let window = focusedWindow(front.processIdentifier),
              attribute(window, kAXSubroleAttribute) as? String == kAXStandardWindowSubrole,
              attribute(window, kAXModalAttribute) as? Bool != true,
              let position = attribute(window, kAXPositionAttribute), CFGetTypeID(position) == AXValueGetTypeID(),
              let size = attribute(window, kAXSizeAttribute), CFGetTypeID(size) == AXValueGetTypeID() else { return nil }
        var origin = CGPoint.zero, dimensions = CGSize.zero
        guard AXValueGetValue(position as! AXValue, .cgPoint, &origin),
              AXValueGetValue(size as! AXValue, .cgSize, &dimensions),
              CGRect(origin: origin, size: dimensions).integral == hitFrame.integral,
              hitFrame.contains(point) else { return nil }
        return ChatClick(pid: front.processIdentifier, window: window, time: time, frame: hitFrame, phone: phone)
    }

    private func clickedChatWindow(_ pid: pid_t, source: String, focus: AXUIElement?, startingAt now: TimeInterval? = nil) -> AXUIElement? {
        guard let click = chatClick, click.pid == pid, click.phone == nil || click.phone == source,
              now.map({ (0...90).contains($0 - click.time) }) ?? true,
              focus.map({ CFEqual($0, click.window) }) ?? true,
              !IsSecureEventInputEnabled(), let window = focusedWindow(pid), CFEqual(window, click.window),
              !isPassword(window), attribute(window, kAXModalAttribute) as? Bool != true,
              attribute(window, kAXEnabledAttribute) as? Bool != false,
              NSWorkspace.shared.frontmostApplication?.processIdentifier == pid else { return nil }
        return window
    }

    func receive(_ frame: VoiceFrame, from source: String, enabled: Bool, canWait: Bool = true) -> Bool {
        guard enabled else { return reject("disabled", from: source, .disabled) }
        guard AXIsProcessTrusted() else { return reject("no-accessibility", from: source, .permission) }
        // 先打开手机键盘、再在 Mac 上选字也应能编辑。旧纠错、批量操作和发送都不能重新绑定。
        let target: InterruptedTarget?
        if let prior = interrupted, prior.source == source, frame.repeatCount == 1,
           [.backspace, .left, .right, .selectAll].contains(frame.operation) ||
           (prior.canStartText && frame.deletes == 0 && [.single, .first].contains(frame.operation)) {
            target = prior
        } else { target = nil }
        if frame.operation == .start || frame.operation == .checkFocus || target != nil {
            if frame.operation == .start || target != nil { invalidate(reason: "new-session") }
            guard let front = NSWorkspace.shared.frontmostApplication else { return reject("no-app", from: source, .noFocus) }
            let pid = front.processIdentifier
            let now = ProcessInfo.processInfo.systemUptime
            if frame.operation == .checkFocus {
                guard let pending = pendingFocus, pending.source == source, pending.pid == pid,
                      let window = focusedWindow(pid), CFEqual(pending.window, window) else {
                    return reject("focus-context-changed", from: source, .moved)
                }
                guard now < pending.deadline else { return reject("focus-timeout", from: source, .noFocus) }
            }
            let native = focusedElement(pid)
            if target == nil, native == nil || native.map({ attribute($0, kAXRoleAttribute) as? String == kAXWindowRole }) == true {
                resolvePhoneTap(for: front, source: source, now: now)
            }
            // 自绘应用可能只返回窗口本身。任何具体控件都必须走原校验，不得降级。
            let chat = target == nil ? clickedChatWindow(pid, source: source, focus: native, startingAt: now) : nil
            guard let element = chat ?? native else {
                if frame.operation == .start, let window = focusedWindow(pid) {
                    if Self.isChatApp(front) {
                        let reason = chatClick.map { now - $0.time > 90 ? "expired" : "unverified" }
                            ?? (phoneTap == nil ? "no-click" : "unverified-phone-tap")
                        log("event=voice-chat-focus-missing reason=\(reason)")
                    }
                    let web = prepare(front)
                    if canWait {
                        pendingFocus = PendingFocus(source: source, pid: pid, window: window,
                                                    deadline: now + (web ? 3.2 : 0.55))
                        log("event=voice-focus-wait web=\(web)")
                    }
                }
                guard pendingFocus != nil else { return reject("no-text-focus", from: source, .noFocus) }
                reply = .waiting
                return false
            }
            guard !isPassword(element) else { return reject("secure-field", from: source, .password) }
            let range = selection(element)
            if let target {
                guard target.pid == pid, CFEqual(element, target.element), let range, range.length > 0 else {
                    return reject("selection-target-changed", from: source, .moved)
                }
            }
            guard chat != nil || isTextTarget(element, hasRange: range != nil) else {
                return reject("not-editable", from: source, .noFocus)
            }
            guard NSWorkspace.shared.frontmostApplication?.processIdentifier == pid else {
                return reject("app-changed", from: source, .moved)
            }
            pendingFocus = nil
            let original = TISCopyCurrentKeyboardInputSource()?.takeRetainedValue()
            let layout = TISCopyCurrentASCIICapableKeyboardLayoutInputSource()?.takeRetainedValue()
            let changeLayout = original.flatMap { current in layout.map { !CFEqual(current, $0) } } ?? false
            if changeLayout, let layout, TISSelectInputSource(layout) != noErr {
                return reject("keyboard-layout-unavailable", from: source)
            }
            session = Session(source: source, pid: pid, element: element, caret: range?.location, selectedLength: range?.length ?? 0,
                              originalInput: changeLayout ? original : nil, voiceLayout: layout,
                              chat: chat == nil ? nil : VoiceChatDraft())
            log("event=voice-start target=\(chat == nil ? "field" : "chat")")
            if target == nil { return true }
        }
        // 只点「完成」时无需再次取得焦点，也不写入任何文字。
        if frame.operation == .end, session == nil, pendingFocus == nil {
            invalidate(reason: "completed", from: source)
            return true
        }
        guard var current = session, current.source == source else { return reject("no-session", from: source, .moved) }
        if current.chat != nil { return receiveChat(frame, in: current) }
        // CGEvent 的投递早于目标控件更新选区。只给我们自己刚发出的文字等待时间，
        // 不把暂时落后的插入点当成永久失效，也绝不重投上一批事件。
        if let deadline = current.pendingUntil, let expected = current.caret {
            guard let focus = verifiedFocus(current) else { return reject("pending-focus-changed", from: source, .moved) }
            let confirmed = waitForInsertionPoint(expected, focus: focus, deadline: deadline)
            guard verifiedFocus(current) != nil else { return reject("pending-focus-changed", from: source, .moved) }
            guard confirmed else { return reject("pending-edit-unconfirmed", from: source) }
            current.pendingUntil = nil
        }
        switch frame.operation {
        case .end:
            guard !current.buffer.hasPartialEdit else { return reject("incomplete-edit", from: source) }
            invalidate(reason: "completed", from: source)
            return true
        case .seal:
            guard !current.buffer.hasPartialEdit else { return reject("incomplete-edit", from: source) }
            log("event=voice-seal characters=\(current.budget.count)")
            current.budget.seal()
        case .send:
            // 发送是独立的终止帧，不归入普通文字或封存。失焦、残片或重复帧都不能回车。
            guard !current.buffer.hasPartialEdit, let focus = verifiedFocus(current),
                  let range = selection(focus), range.location == current.caret,
                  range.length == current.selectedLength, isTextTarget(focus, hasRange: true),
                  let events = pair(key: 36) else { return reject("send-target-changed", from: source, .moved) }
            for event in events { event.postToPid(current.pid) }
            invalidate(reason: "return-key", from: source)
            return true
        case .selectAll:
            guard !current.buffer.hasPartialEdit, let focus = verifiedFocus(current),
                  let range = selection(focus), range.location == current.caret,
                  range.length == current.selectedLength, isTextTarget(focus, hasRange: true) else {
                return reject("select-all-target-changed", from: source, .moved)
            }
            guard let selected = selectAll(focus, pid: current.pid), verifiedFocus(current) != nil else {
                return reject("select-all-unconfirmed", from: source)
            }
            current.budget.seal()
            current.caret = selected.location
            current.selectedLength = selected.length
            log("event=voice-select-all")
        case .backspace, .left, .right:
            guard !current.buffer.hasPartialEdit else { return reject("incomplete-edit", from: source) }
            current.budget.seal()
            // 每次蓝牙确认可执行多步，但每一步都核对同一控件和光标位置。
            // 有选区时一次按键即处理整个选区，绝不把本批剩余步数用到选区外。
            var executed = 0
            for _ in 0..<frame.repeatCount {
                guard let focus = verifiedFocus(current), let actual = selection(focus),
                      let key = VoiceManualKey(operation: frame.operation, expected: current.caret,
                                               selectedLength: current.selectedLength,
                                               location: actual.location, length: actual.length) else {
                    return reject("unverified-edit-target", from: source, .moved)
                }
                guard let code = key.keyCode else { break }
                guard let events = pair(key: code) else { return reject("event-construction-failed", from: source) }
                for event in events { event.postToPid(current.pid) }
                guard let next = caretAfterKey(key, focus: focus, from: actual) else {
                    return reject("manual-key-unconfirmed", from: source)
                }
                executed += 1
                current.caret = next
                current.selectedLength = 0
                if actual.length > 0 || next == actual.location { break }
            }
            guard verifiedFocus(current) != nil else { return reject("key-focus-changed", from: source, .moved) }
            log("event=voice-key op=\(frame.operation) count=\(executed)")
        case .start, .checkFocus: return false
        default:
            let decoded: VoiceEdit?
            do { decoded = try current.buffer.accept(frame) }
            catch { return reject("invalid-edit", from: source) }
            if let edit = decoded {
                guard let focus = verifiedFocus(current) else { return reject("focus-or-layout-changed", from: source, .moved) }
                let actual = selection(focus)
                // 只允许首次插入替换已经确认的选区。后续听写纠错仍只能改写本轮文字。
                guard actual?.length ?? 0 == current.selectedLength,
                      current.selectedLength == 0 || (edit.deletes == 0 && !edit.insertion.isEmpty && current.budget.count == 0) else {
                    return reject("selection-changed", from: source, .selection)
                }
                if edit.deletes > 0 {
                    guard let caret = current.caret, actual?.location == caret else { return reject("caret-unverified", from: source, .moved) }
                }
                guard let change = current.budget.apply(edit) else { return reject("delete-outside-session", from: source) }
                if let expected = current.caret, actual?.location != expected {
                    return reject("caret-changed", from: source, .moved)
                }
                let events: [CGEvent]
                if let caret = current.caret, caret < change.deletedUTF16 {
                    return reject("caret-outside-session", from: source)
                }
                if edit.deletes > 8, edit.insertion.isEmpty, let caret = current.caret,
                   canSelectRange(focus) {
                    // 长句取消只选中本轮已经核对的 UTF-16 范围，再发一次退格。
                    // 设置后必须读回完全相同的选区，失败时不重试、也不继续按键。
                    var range = CFRange(location: caret - change.deletedUTF16, length: change.deletedUTF16)
                    guard let key = pair(key: 51),
                          let value = AXValueCreate(.cfRange, &range),
                          AXUIElementSetAttributeValue(focus, kAXSelectedTextRangeAttribute as CFString, value) == .success,
                          let selected = selection(focus), selected.location == range.location, selected.length == range.length,
                          verifiedFocus(current) != nil else { return reject("cancel-range-unconfirmed", from: source) }
                    events = key
                } else {
                    guard let keys = keyboardEvents(deleting: edit.deletes, inserting: edit.insertion) else { return reject("event-construction-failed", from: source) }
                    events = keys
                }
                if let caret = current.caret { current.caret = caret - change.deletedUTF16 + change.insertedUTF16 }
                current.selectedLength = 0
                for event in events { event.postToPid(current.pid) }
                if current.caret != nil {
                    current.pendingUntil = ProcessInfo.processInfo.systemUptime + min(0.45, 0.080 + Double(events.count) * 0.003)
                }
                log("event=voice-edit delete=\(edit.deletes) insert=\(edit.insertion.count)")
            }
        }
        session = current
        return true
    }

    private func receiveChat(_ frame: VoiceFrame, in original: Session) -> Bool {
        var current = original
        let source = current.source
        guard verifiedFocus(current) != nil else { return reject("chat-focus-changed", from: source, .moved) }
        let text: String
        do {
            guard let segment = try current.chat?.accept(frame) else {
                session = current
                return true
            }
            text = segment
        } catch { return reject("invalid-chat-edit", from: source) }

        // 修订过程不向微信发送退格。仅手动按键才允许改动已有草稿，只有独立的发送帧可回车。
        guard let events = keyboardEvents(inserting: text) else { return reject("event-construction-failed", from: source) }
        let key: CGKeyCode?
        switch frame.operation {
        case .seal, .end: key = nil
        case .send: key = 36
        case .backspace: key = 51
        case .left: key = 123
        case .right: key = 124
        case .selectAll: key = 0
        default: return reject("invalid-chat-boundary", from: source)
        }
        guard verifiedFocus(current) != nil else { return reject("chat-focus-changed", from: source, .moved) }
        for event in events { event.postToPid(current.pid) }
        if let key {
            for _ in 0..<frame.repeatCount {
                guard let keys = pair(key: key), verifiedFocus(current) != nil else {
                    return reject("chat-key-target-changed", from: source, .moved)
                }
                for event in keys {
                    if frame.operation == .selectAll { event.flags = .maskCommand }
                    event.postToPid(current.pid)
                }
            }
        }
        log("event=voice-chat-commit characters=\(text.count) op=\(frame.operation)")
        if frame.operation == .end || frame.operation == .send {
            invalidate(reason: "completed", from: source)
        } else { session = current }
        return true
    }

    private func verifiedFocus(_ current: Session) -> AXUIElement? {
        guard NSWorkspace.shared.frontmostApplication?.processIdentifier == current.pid else { return nil }
        if let layout = current.voiceLayout {
            guard let active = TISCopyCurrentKeyboardInputSource()?.takeRetainedValue(),
                  CFEqual(active, layout) else { return nil }
        }
        if current.chat != nil {
            guard let window = clickedChatWindow(current.pid, source: current.source, focus: focusedElement(current.pid)),
                  CFEqual(window, current.element) else { return nil }
            return window
        }
        guard let focus = focusedElement(current.pid), CFEqual(focus, current.element), !isPassword(focus) else { return nil }
        return focus
    }

    private func canSelectRange(_ focus: AXUIElement) -> Bool {
        var writable = DarwinBoolean(false)
        return AXUIElementIsAttributeSettable(focus, kAXSelectedTextRangeAttribute as CFString, &writable) == .success && writable.boolValue
    }

    private func selectAll(_ focus: AXUIElement, pid: pid_t) -> CFRange? {
        // 只用长度，不读取或回传聊天内容。自定义编辑器按原生全选快捷键处理。
        let count = attribute(focus, kAXNumberOfCharactersAttribute) as? Int
        if let count, count >= 0, canSelectRange(focus) {
            var range = CFRange(location: 0, length: count)
            guard let value = AXValueCreate(.cfRange, &range),
                  AXUIElementSetAttributeValue(focus, kAXSelectedTextRangeAttribute as CFString, value) == .success else { return nil }
        } else {
            guard let events = pair(key: 0) else { return nil }
            for event in events { event.flags = .maskCommand; event.postToPid(pid) }
        }
        let deadline = ProcessInfo.processInfo.systemUptime + 0.15
        repeat {
            if let range = selection(focus), range.location == 0,
               count.map({ range.length == $0 }) ?? (range.length > 0) { return range }
            Thread.sleep(forTimeInterval: 0.003)
        } while ProcessInfo.processInfo.systemUptime < deadline
        return nil
    }

    private func waitForInsertionPoint(_ expected: Int, focus: AXUIElement, deadline: TimeInterval) -> Bool {
        repeat {
            guard let actual = selection(focus) else { return false }
            if actual.length == 0 && actual.location == expected { return true }
            guard ProcessInfo.processInfo.systemUptime < deadline else { return false }
            Thread.sleep(forTimeInterval: 0.002)
        } while true
    }

    private func caretAfterKey(_ key: VoiceManualKey, focus: AXUIElement, from previous: CFRange) -> Int? {
        // CGEvent 异步到达。只读回插入点，不假设中文、组合表情都占一个 UTF-16 单元。
        let deadline = ProcessInfo.processInfo.systemUptime + (previous.length > 0 ? 0.18 : 0.085)
        repeat {
            guard let actual = selection(focus) else { return nil }
            if actual.location != previous.location || actual.length != previous.length {
                guard actual.length == 0,
                      key.acceptsMovement(from: previous.location, to: actual.location, selectedLength: previous.length) else { return nil }
                return actual.location
            }
            if ProcessInfo.processInfo.systemUptime >= deadline { break }
            Thread.sleep(forTimeInterval: 0.002)
        } while true
        // 已在末尾时右移可以原地不动，未确认的删除绝不重发。
        return key == .right ? previous.location : nil
    }

    private func reject(_ reason: String, from source: String, _ status: Reply = .unconfirmed) -> Bool {
        reply = status
        invalidate(reason: reason, from: source)
        log("event=voice-rejected reason=\(reason)")
        return false
    }

    private func attribute(_ element: AXUIElement, _ key: String) -> CFTypeRef? {
        var value: CFTypeRef?
        return AXUIElementCopyAttributeValue(element, key as CFString, &value) == .success ? value : nil
    }

    // Electron / Chromium 收到重复启用请求时会重置约两秒的延迟。
    // 只在已连接手机握手、点按或本次首次找不到焦点时按进程预热。
    private var prepared: [pid_t: TimeInterval] = [:]

    func prepareFrontApplication() {
        guard let front = NSWorkspace.shared.frontmostApplication, AXIsProcessTrusted() else { return }
        _ = prepare(front)
    }

    private func prepare(_ front: NSRunningApplication) -> Bool {
        let pid = front.processIdentifier
        let now = ProcessInfo.processInfo.systemUptime
        if let last = prepared[pid], now - last < 30 { return true }
        let app = application(pid)
        let key: String
        if attribute(app, "AXManualAccessibility") != nil {
            key = "AXManualAccessibility"
        } else if let id = front.bundleIdentifier,
                  ["com.google.Chrome", "org.chromium.Chromium", "com.microsoft.edgemac",
                   "com.brave.Browser", "company.thebrowser.Browser"].contains(id) {
            key = "AXEnhancedUserInterface"
        } else { return false }
        prepared = prepared.filter { now - $0.value < 30 }
        prepared[pid] = now
        if attribute(app, key) as? Bool != true {
            _ = AXUIElementSetAttributeValue(app, key as CFString, kCFBooleanTrue)
        }
        return true
    }

    private func application(_ pid: pid_t) -> AXUIElement {
        let app = AXUIElementCreateApplication(pid)
        AXUIElementSetMessagingTimeout(app, 0.12)
        return app
    }

    private func element(_ root: AXUIElement, _ key: String, owner: pid_t) -> AXUIElement? {
        guard let value = attribute(root, key), CFGetTypeID(value) == AXUIElementGetTypeID() else { return nil }
        let item = value as! AXUIElement
        var actual: pid_t = 0
        guard AXUIElementGetPid(item, &actual) == .success, actual == owner else { return nil }
        AXUIElementSetMessagingTimeout(item, 0.12)
        return item
    }

    private func focusedWindow(_ pid: pid_t) -> AXUIElement? {
        element(application(pid), kAXFocusedWindowAttribute, owner: pid)
    }

    private func focusedElement(_ pid: pid_t) -> AXUIElement? {
        if let focus = element(application(pid), kAXFocusedUIElementAttribute, owner: pid) { return focus }
        let system = AXUIElementCreateSystemWide()
        AXUIElementSetMessagingTimeout(system, 0.12)
        return element(system, kAXFocusedUIElementAttribute, owner: pid)
    }

    private func isPassword(_ field: AXUIElement) -> Bool {
        attribute(field, kAXSubroleAttribute) as? String == kAXSecureTextFieldSubrole ||
            attribute(field, "AXProtectedContent") as? Bool == true
    }

    private func isTextTarget(_ field: AXUIElement, hasRange: Bool) -> Bool {
        guard attribute(field, kAXEnabledAttribute) as? Bool != false else { return false }
        switch attribute(field, kAXRoleAttribute) as? String {
        case kAXTextAreaRole, kAXTextFieldRole, kAXComboBoxRole, "AXSearchField": return true
        default:
            // 网页容器也可能暴露选区，只有能编辑的自定义控件才可作为文本目标。
            var writable = DarwinBoolean(false)
            return hasRange && (attribute(field, "AXEditable") as? Bool == true ||
                (AXUIElementIsAttributeSettable(field, kAXValueAttribute as CFString, &writable) == .success && writable.boolValue))
        }
    }

    private func selection(_ element: AXUIElement) -> CFRange? {
        guard let value = attribute(element, kAXSelectedTextRangeAttribute), CFGetTypeID(value) == AXValueGetTypeID() else { return nil }
        var range = CFRange()
        guard AXValueGetValue(value as! AXValue, .cfRange, &range), range.location >= 0, range.length >= 0 else { return nil }
        return range
    }

    private func pair(key: CGKeyCode = 49, text: [UniChar] = []) -> [CGEvent]? {
        guard let down = CGEvent(keyboardEventSource: nil, virtualKey: key, keyDown: true),
              let up = CGEvent(keyboardEventSource: nil, virtualKey: key, keyDown: false) else { return nil }
        for event in [down, up] {
            event.setIntegerValueField(.eventSourceUserData, value: Self.eventMarker)
            event.flags = []
            if !text.isEmpty {
                text.withUnsafeBufferPointer { event.keyboardSetUnicodeString(stringLength: $0.count, unicodeString: $0.baseAddress) }
            }
        }
        return [down, up]
    }

    private func keyboardEvents(deleting count: Int = 0, inserting text: String) -> [CGEvent]? {
        var events: [CGEvent] = []
        for _ in 0..<count {
            guard let backspace = pair(key: 51) else { return nil }
            events += backspace
        }
        for character in text {
            let units = Array(character.utf16)
            guard units.count <= 20, let insertion = pair(text: units) else { return nil }
            events += insertion
        }
        return events
    }
}
