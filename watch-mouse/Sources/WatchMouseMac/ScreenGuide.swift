import AppKit
import WatchMouseCore

/// 不抢前台、不吃鼠标事件。坐标投递用 Quartz 左上原点，覆盖层用 AppKit 屏幕坐标。
final class ScreenGuide {
    private struct Target {
        let info: AimDisplay
        let screen: NSScreen
        let bounds: CGRect
    }
    private var targets = [Target]()
    private var surfaces = [AimSurface]()
    var guiding:Bool { panel != nil }
    private var panel: NSPanel?
    private var timeout: DispatchWorkItem?
    private var display: UInt16?
    var screens: [AimDisplay] { targets.map(\.info) }

    @discardableResult func reload() -> Bool {
        let current = NSScreen.screens.compactMap { screen -> Target? in
            guard let number = screen.deviceDescription[NSDeviceDescriptionKey("NSScreenNumber")] as? NSNumber,
                  let uuid = CGDisplayCreateUUIDFromDisplayID(number.uint32Value)?.takeRetainedValue() else { return nil }
            let id = number.uint32Value
            let info = AimDisplay(uuid: CFUUIDCreateString(nil, uuid) as String, builtIn: CGDisplayIsBuiltin(id) != 0)
            return Target(info: info, screen: screen, bounds: CGDisplayBounds(id))
        }
        // 极少见的标识碰撞不能将控制投给另一台显示器。
        let updated = current.filter { target in current.filter { $0.info.id == target.info.id }.count == 1 }
        let changed = !targets.elementsEqual(updated) { $0.info == $1.info && $0.bounds == $1.bounds }
        if changed { hide() }
        targets = updated
        surfaces = updated.map { AimSurface(id:$0.info.id,bounds:$0.bounds) }
        return changed
    }
    func cursor(at point:CGPoint,settings:ReceiverSettings) -> AimCursor? {
        AimCursor(at:point,screens:surfaces,deadzone:settings.deadzone,sensitivity:settings.sensitivity,
                  acceleration:settings.accelerationEnabled ? settings.accelerationStrength : 0)
    }
    func crossing(_ frame:AimFrame) -> CGPoint? {
        surfaces.first { $0.id==frame.display }?.crossing(frame,among:surfaces)
    }
    func contains(_ id: UInt16) -> Bool { targets.contains { $0.info.id == id } }
    func center(of id: UInt16) -> CGPoint? {
        guard let b=surfaces.first(where:{ $0.id==id })?.bounds else { return nil }
        return CGPoint(x:b.midX,y:b.midY)
    }
    func position(_ frame: AimFrame) -> CGPoint? {
        guard let target = targets.first(where: { $0.info.id == frame.display }) else { return nil }
        return frame.position(in: target.bounds)
    }
    func show(_ frame: AimFrame) {
        guard let target = targets.first(where: { $0.info.id == frame.display }) else { hide(); return }
        if display != frame.display { hide() }
        if panel == nil {
            let window = NSPanel(contentRect: target.screen.frame, styleMask: [.borderless, .nonactivatingPanel],
                                 backing: .buffered, defer: false)
            window.isOpaque = false
            window.backgroundColor = .clear
            window.ignoresMouseEvents = true
            window.hidesOnDeactivate = false
            window.hasShadow = false
            window.level = .screenSaver
            window.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .stationary, .ignoresCycle]
            window.setFrame(target.screen.frame, display: true)
            panel = window
            display = frame.display
        }
        let guide: GuideView
        if let existing = panel?.contentView as? GuideView {
            guide = existing
        } else {
            guide = GuideView(frame: NSRect(origin: .zero, size: target.screen.frame.size))
            panel?.contentView = guide
        }
        guide.configure(frame)
        panel?.orderFrontRegardless()
        timeout?.cancel()
        let expiry = DispatchWorkItem { [weak self] in self?.hide() }
        timeout = expiry
        DispatchQueue.main.asyncAfter(deadline: .now() + 46, execute: expiry)
    }
    /// 只更新已存在的引导。迟到的预览帧不能打开、切换或延长面板。
    func preview(_ frame: AimFrame) -> Bool {
        guard let display, let guide = panel?.contentView as? GuideView else { return false }
        return guide.updatePointer(frame, display: display)
    }
    func hide() {
        guard let panel else { return }
        timeout?.cancel()
        timeout = nil
        panel.orderOut(nil)
        self.panel = nil
        display = nil
    }
}

private final class GuideView: NSView {
    var step = AimFrame.Step.center
    var natural = false
    private let pointer = GuidePointer(frame: NSRect(x: 0, y: 0, width: 48, height: 48))
    private var received = false
    private var field: CGRect { bounds.insetBy(dx: 30, dy: 30) }
    override var isFlipped: Bool { true }
    func configure(_ frame: AimFrame) {
        if pointer.superview == nil {
            wantsLayer = true
            pointer.wantsLayer = true
            pointer.isHidden = true
            addSubview(pointer)
        }
        step = frame.step
        natural = frame.natural
        received = false
        pointer.progress = 0
        if step == .center || step == .quickCenter { pointer.isHidden = true }
        needsDisplay = true
    }
    func updatePointer(_ frame: AimFrame, display: UInt16) -> Bool {
        guard let p = frame.previewPosition(for: step, on: display, in: field) else { return false }
        // 仅移动小图层，固定的引导背景和文案不逐帧重绘。
        pointer.setFrameOrigin(NSPoint(x: p.x-pointer.bounds.midX, y: p.y-pointer.bounds.midY))
        pointer.progress = frame.progress
        pointer.isHidden = false
        let first = !received
        received = true
        if first { needsDisplay = true }
        return first
    }
    override func draw(_ dirtyRect: NSRect) {
        let accent = NSColor(srgbRed: 0.51, green: 1, blue: 0.85, alpha: 1)
        NSColor(srgbRed: 0.025, green: 0.063, blue: 0.085, alpha: 0.75).setFill()
        bounds.fill()
        let center = NSPoint(x: bounds.midX, y: bounds.midY)
        let points = [center, field.origin, NSPoint(x: field.maxX, y: field.minY),
                      NSPoint(x: field.maxX, y: field.maxY), NSPoint(x: field.minX, y: field.maxY)]
        let current = (2...5).contains(step.rawValue) ? Int(step.rawValue)-1 : 0
        for (i,p) in points.enumerated() {
            let selected = i == current
            let color = selected ? accent : .white.withAlphaComponent(0.34)
            color.setStroke()
            for radius: CGFloat in selected ? [14, 26, 46] : [19] {
                let ring = NSBezierPath(ovalIn: NSRect(x:p.x-radius, y:p.y-radius, width:radius*2, height:radius*2))
                ring.lineWidth = selected ? 3 : 2
                ring.stroke()
            }
            color.setFill()
            let r: CGFloat = i == 0 ? 5 : 6
            NSBezierPath(ovalIn: NSRect(x:p.x-r, y:p.y-r, width:2*r, height:2*r)).fill()
        }
        func label(_ text: String, y: CGFloat, size: CGFloat, color: NSColor) {
            let attrs: [NSAttributedString.Key: Any] = [.font: NSFont.systemFont(ofSize: size, weight: .medium), .foregroundColor: color]
            let line = text as NSString
            line.draw(at: NSPoint(x: center.x-line.size(withAttributes: attrs).width/2, y: y), withAttributes: attrs)
        }
        let names = ["正中", "左上角", "右上角", "右下角", "左下角"]
        let prompt = step == .verify ? "再指向正中，确认范围" : "请指向" + names[current]
        let mode = natural ? "自然指向" : "省力指向"
        let stage = step == .quickCenter ? "中心校准" : step == .verify ? "中心复核" : "第 \(current+1) / 5 点"
        label("黑喵抓鼠   ·   \(mode)   ·   \(stage)", y: center.y-142, size: 17, color: accent)
        label(prompt, y: center.y+89, size: 29, color: .white)
        let hint: String
        if received && current != 0 {
            hint = "把金色指针移到亮圈，停稳半秒"
            label("想缩小转幅，可在手机上点「记录此角」", y: center.y+168, size: 15, color: .white.withAlphaComponent(0.75))
        } else if received && step == .verify {
            hint = "把金色指针移回中心，停稳半秒"
        } else {
            hint = !natural && current != 0 ? "转到手腕舒服的幅度，停稳半秒" : "保持握姿，停稳半秒后自动确认"
        }
        label(hint, y: center.y+138, size: 17, color: .white.withAlphaComponent(0.9))
    }
}

/// 明暗双描边在浅色和深色桌面均可辨认。整个圆环在角落也留在屏内。
private final class GuidePointer: NSView {
    var progress: UInt8 = 0 { didSet { if oldValue != progress { needsDisplay = true } } }
    override func draw(_ dirtyRect: NSRect) {
        let center = NSPoint(x: bounds.midX, y: bounds.midY)
        func disk(_ radius: CGFloat, _ color: NSColor) {
            color.setFill()
            NSBezierPath(ovalIn: NSRect(x:center.x-radius, y:center.y-radius, width:2*radius, height:2*radius)).fill()
        }
        let gold = NSColor(srgbRed: 1, green: 0.71, blue: 0.13, alpha: 1)
        disk(21, .black.withAlphaComponent(0.58))
        disk(12, .white)
        disk(9.5, gold)
        if progress > 0 {
            let ring = NSBezierPath()
            ring.appendArc(withCenter: center, radius: 17.5, startAngle: 90,
                           endAngle: 90 - 18 * CGFloat(progress), clockwise: true)
            ring.lineWidth = 3.5
            ring.lineCapStyle = .round
            gold.setStroke()
            ring.stroke()
        }
    }
}
