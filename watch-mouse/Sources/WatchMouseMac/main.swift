import AppKit
import ApplicationServices
import CoreBluetooth
import Darwin
import WatchMouseCore

/// 日常只保留连接事件和低频摘要。需要分析轨迹时才启用逐帧采集。
final class SessionLog {
    static let detailed = ProcessInfo.processInfo.environment["WATCHMOUSE_DIAGNOSTICS"] == "1"
    private var remaining = 2 * 1024 * 1024
    let directory: URL
    private let packets: FileHandle?
    private let status: FileHandle?
    private var buffer = "arrivalUptime,sequence,watchMillis,yawDegrees,pitchDegrees,source\n"

    init() {
        directory = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Library/Logs/WatchMouse")
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let formatter = DateFormatter()
        formatter.dateFormat = "yyyyMMdd-HHmmss"
        let stamp = formatter.string(from: Date())
        packets = Self.detailed ? SessionLog.open(directory.appendingPathComponent("packets-\(stamp).csv")) : nil
        status = SessionLog.open(directory.appendingPathComponent("status-\(stamp).log"))
    }

    private static func open(_ url: URL) -> FileHandle? {
        FileManager.default.createFile(atPath: url.path, contents: nil)
        return try? FileHandle(forWritingTo: url)
    }

    func record(_ packet: MotionPacket, arrival: TimeInterval, source: String) {
        guard packets != nil else { return }
        buffer += "\(arrival),\(packet.sequence),\(packet.timeMillis),\(packet.yawDegrees),\(packet.pitchDegrees),\(source)\n"
    }

    func status(_ line: String) {
        if !Self.detailed && (remaining <= 0 || line.hasPrefix("event=wifi-rx ")) { return }
        let time = ISO8601DateFormatter().string(from: Date())
        let row = Data("\(time) \(line)\n".utf8)
        if !Self.detailed {
            guard row.count <= remaining else { remaining = 0; return }
            remaining -= row.count
        }
        try? status?.write(contentsOf: row)
        guard packets != nil else { return }
        try? packets?.write(contentsOf: Data(buffer.utf8))
        buffer = ""
    }
}

/// 只负责向系统注入光标事件，需要辅助功能权限。
enum Cursor {
    private static var clicks = ClickCounter()
    static func resetClicks() { clicks.reset() }
    static var location: CGPoint { CGEvent(source: nil)?.location ?? .zero }

    static func move(to point: CGPoint, held: Set<PointerButton> = []) {
        clicks.moved(x: point.x, y: point.y)
        let type: CGEventType = held.contains(.left) ? .leftMouseDragged : held.contains(.right) ? .rightMouseDragged : .mouseMoved
        CGEvent(mouseEventSource: nil, mouseType: type, mouseCursorPosition: point, mouseButton: held.contains(.right) && !held.contains(.left) ? .right : .left)?
            .post(tap: .cghidEventTap)
    }

    static func button(_ button: PointerButton, phase: ButtonPhase, observe: (CGEvent) -> Void) {
        let type: CGEventType = button == .left ? (phase == .down ? .leftMouseDown : .leftMouseUp) : (phase == .down ? .rightMouseDown : .rightMouseUp)
        let point = location
        let count = clicks.state(button: button, phase: phase, now: ProcessInfo.processInfo.systemUptime,
                                 x: point.x, y: point.y, doubleClickInterval: NSEvent.doubleClickInterval)
        let event = CGEvent(mouseEventSource: nil, mouseType: type, mouseCursorPosition: point, mouseButton: button == .left ? .left : .right)
        guard let event else { return }
        event.setIntegerValueField(.mouseEventClickState, value: count)
        observe(event)
        event.post(tap: .cghidEventTap)
    }
    static func scroll(_ delta: Int32, horizontal: Int32) {
        CGEvent(scrollWheelEvent2Source: nil, units: .pixel, wheelCount: 2, wheel1: delta, wheel2: horizontal, wheel3: 0)?.post(tap: .cghidEventTap)
    }
    static func recenter() {
        let bounds = CGDisplayBounds(CGMainDisplayID())
        move(to: CGPoint(x: bounds.midX, y: bounds.midY))
    }

    static func clamped(_ point: CGPoint) -> CGPoint {
        var count: UInt32 = 0
        var displays = [CGDirectDisplayID](repeating: 0, count: 16)
        CGGetActiveDisplayList(16, &displays, &count)
        let bounds = displays.prefix(Int(count)).map(CGDisplayBounds).reduce(CGRect.null) { $0.union($1) }
        guard !bounds.isNull else { return point }
        return CGPoint(
            x: min(max(point.x, bounds.minX), bounds.maxX - 1),
            y: min(max(point.y, bounds.minY), bounds.maxY - 1)
        )
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate, NSMenuDelegate, CBPeripheralManagerDelegate {
    private let log = SessionLog()
    private lazy var desktopActions = DesktopActions(log: { [weak self] line in self?.log.status(line) })
    private lazy var voice = VoiceReceiver(log: { [weak self] line in self?.log.status(line) })
    private let screenGuide = ScreenGuide()
    private var crossingTo: (display:UInt16,until:TimeInterval)?
    private var lastAbsolute: AimFrame?
    private var voiceEnabled = UserDefaults.standard.bool(forKey: "receiveVoice")
    private let appName = Bundle.main.object(forInfoDictionaryKey: "CFBundleDisplayName") as? String ?? "黑喵抓鼠"
    private let statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
    private let menu = NSMenu()
    private var peripheral: CBPeripheralManager!
    private var activity: NSObjectProtocol?
    private var terminationSignal: DispatchSourceSignal?

    private var mapper = PointerMapper()
    private var tracker = CursorTracker()
    private var smoother = DeltaSmoother()
    private var inputs = InputCoordinator()
    private var classic:ClassicServer?
    private var settings = ReceiverSettings()
    private var scrollMapper = ScrollMapper()
    private var connectionMonitor = ConnectionMonitor(startedAt: ProcessInfo.processInfo.systemUptime)
    private var loss: LossCounter { inputs.selected?.motionLoss ?? LossCounter() }

    /// 默认关闭：先确认数据流正常，再让手腕接管光标。
    private var controlEnabled = false
    private var bluetoothText = "蓝牙启动中"
    private var lastError: String?
    private var motionCounts: [String: Int] = [:]
    private var eventCounts: [String: Int] = [:]
    private var pointerCounts: [String: Int] = [:]
    private var pointerReceived: [String: Int] = [:]
    private var lastMotionAt: [String: TimeInterval] = [:]
    private var maxMotionGaps: [String: TimeInterval] = [:]
    private var currentHz = 0
    private var currentMaxGap = 0.0
    private var latencyRequested = Set<UUID>()
    private var lastFrameTime = ProcessInfo.processInfo.systemUptime

    private var connected: Bool {
        inputs.selected?.online == true
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        settings = ReceiverSettings.load()
        settings.configure(&mapper)
        controlEnabled = settings.controlEnabled && AXIsProcessTrusted()
        if settings.controlEnabled && !controlEnabled { lastError = "已保存开启状态；请重新授予本次构建辅助功能权限" }
        log.status("event=run-start reconnectBasis=observed-offline \(settings.logValues)")
        _ = desktopActions
        apply(inputs.setControlEnabled(controlEnabled))
        // 菜单栏应用长期不在前台，要关掉 App Nap，否则光标会卡顿。
        activity = ProcessInfo.processInfo.beginActivity(
            options: [.userInitiated, .latencyCritical],
            reason: "接收手表运动数据并控制光标"
        )
        menu.delegate = self
        statusItem.menu = menu
        // 模板由系统按菜单栏背景着色，刷新频率时只更新文字。
        if let button = statusItem.button {
            let icon = Bundle.main.url(forResource: "MenuBarTemplate", withExtension: "svg")
                .flatMap { NSImage(contentsOf: $0) }
                ?? NSImage(systemSymbolName: "cat.fill", accessibilityDescription: appName)
            icon?.size = NSSize(width: 26, height: 18)
            icon?.isTemplate = true
            button.image = icon
            button.imagePosition = .imageLeading
            button.setAccessibilityLabel(appName)
        }
        rebuildMenu()
        updateTitle()

        classic=ClassicServer(log:{[weak self] in self?.log.status($0)})
        screenGuide.reload()
        classic?.displays = { [weak self] in self?.screenGuide.screens ?? [] }
        classic?.cursor = { [weak self] source in
            guard let self, self.controlEnabled, self.inputs.selectedID == source else { return nil }
            return self.screenGuide.cursor(at:Cursor.location,settings:self.settings)
        }
        NotificationCenter.default.addObserver(forName: NSApplication.didChangeScreenParametersNotification,
                                                object: nil, queue: .main) { [weak self] _ in
            if self?.screenGuide.reload() == true { self?.classic?.displaysChanged() }
        }
        classic?.isChatInput = { [weak self] source in self?.voice.isChatInput(from: source) == true }
        classic?.canPoint = { [weak self] source in
            guard let self else { return false }
            return self.controlEnabled && self.inputs.selectedID == source && AXIsProcessTrusted()
        }
        classic?.receive={[weak self] frame,source,hid in
            guard let self else{return 1}
            if frame.kind==1,let packet=MotionPacket(data:frame.payload){self.receive(packet,from:source);return 0}
            if frame.kind==2,let packet=EventPacket(data:frame.payload){return self.receiveEvent(packet,from:source,securedInput:true, mapped:hid)}
            return 1
        }
        classic?.closed={[weak self] source in guard let self else{return};self.voice.disconnectPhone(source);self.apply(self.inputs.disconnectSource(source))}
        classic?.start()
        peripheral = CBPeripheralManager(delegate: self, queue: .main)

        // 全局快捷键是离合：手转到极限时先暂停、回正，再继续；光标失控时也靠它停下。
        NSEvent.addGlobalMonitorForEvents(matching: .keyDown) { [weak self] event in
            let flags = event.modifierFlags.intersection(.deviceIndependentFlagsMask)
            guard flags == [.control, .option, .command], event.charactersIgnoringModifiers == "p" else { return }
            self?.toggleControl()
        }
        NSEvent.addGlobalMonitorForEvents(matching: [.keyDown, .leftMouseDown, .leftMouseUp, .rightMouseDown, .otherMouseDown]) { [weak self] event in
            guard let self, self.voiceEnabled else { return }
            self.voice.observedLocalInput(event)
        }
        NSWorkspace.shared.notificationCenter.addObserver(forName: NSWorkspace.didDeactivateApplicationNotification,
                                                          object: nil, queue: .main) { [weak self] note in
            if let app = note.userInfo?[NSWorkspace.applicationUserInfoKey] as? NSRunningApplication {
                self?.voice.clearChatFocus(for: app.processIdentifier)
            }
        }

        let frameTimer = Timer(timeInterval: ReceiverTuning.renderInterval, repeats: true) { [weak self] _ in self?.renderFrame() }
        RunLoop.main.add(frameTimer, forMode: .common)
        let statusTimer = Timer(timeInterval: ReceiverTuning.statusInterval, repeats: true) { [weak self] _ in self?.tick() }
        RunLoop.main.add(statusTimer, forMode: .common)
        let safetyTimer = Timer(timeInterval: ReceiverTuning.safetyInterval, repeats: true) { [weak self] _ in
            guard let self else { return }
            self.apply(self.inputs.expire(now: ProcessInfo.processInfo.systemUptime))
            if let source=self.inputs.selectedID, self.inputs.selected?.online == true, !self.screenGuide.guiding {
                _ = self.syncCursor(source:source)
            }
            if let source = self.voice.source, self.inputs.selectedID != source || self.inputs.sources[source]?.online != true {
                self.voice.invalidate(reason: "source-expired")
            }
        }
        RunLoop.main.add(safetyTimer, forMode: .common)
        // 安装脚本或终端发 SIGTERM 时也走正常退出，先注入所有 mouse-up。
        signal(SIGTERM, SIG_IGN)
        let termination = DispatchSource.makeSignalSource(signal: SIGTERM, queue: .main)
        // AppKit 等待异步退出时会嵌套 RunLoop；避免占住主 Dispatch 队列。
        termination.setEventHandler { RunLoop.main.perform { NSApplication.shared.terminate(nil) } }
        termination.resume(); terminationSignal = termination
    }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        voice.invalidate(reason:"application-termination")
        guard let classic else{return .terminateNow}
        apply(inputs.disconnectAll())
        peripheral?.stopAdvertising()
        classic.shutdown {sender.reply(toApplicationShouldTerminate:true)}
        return .terminateLater
    }

    func applicationWillTerminate(_ notification: Notification) {
        apply(inputs.disconnectAll())
        classic?.stop()
        peripheral?.stopAdvertising()
    }

    // MARK: 蓝牙

    func peripheralManagerDidUpdateState(_ manager: CBPeripheralManager) {
        log.status("event=bluetooth-state value=\(manager.state.rawValue)")
        if manager.state != .poweredOn { voice.invalidate(reason:"bluetooth-unavailable"); apply(inputs.disconnectAll()) }
        switch manager.state {
        case .poweredOn:
            classic?.start()
            let characteristic = CBMutableCharacteristic(
                type: CBUUID(string: WatchMouseBLE.motionCharacteristicUUID),
                properties: [.writeWithoutResponse],
                value: nil,
                permissions: [.writeable]
            )
            let service = CBMutableService(type: CBUUID(string: WatchMouseBLE.serviceUUID), primary: true)
            let events = CBMutableCharacteristic(type: CBUUID(string: WatchMouseBLE.eventCharacteristicUUID), properties: [.write, .writeWithoutResponse], value: nil, permissions: [.writeable])
            let text = CBMutableCharacteristic(type: CBUUID(string: VoiceFrame.characteristicUUID),
                properties: [.write], value: nil, permissions: [.writeable, .writeEncryptionRequired])
            let volume = CBMutableCharacteristic(type: CBUUID(string: WatchMouseBLE.volumeCharacteristicUUID),
                properties: [.write], value: nil, permissions: [.writeable, .writeEncryptionRequired])
            service.characteristics = [characteristic, events, text, volume]
            manager.removeAllServices()
            manager.add(service)
        case .unauthorized:
            bluetoothText = "需要在“隐私与安全性 > 蓝牙”里允许本应用"
        case .poweredOff:
            bluetoothText = "蓝牙已关闭"
        default:
            bluetoothText = "蓝牙不可用"
        }
        updateTitle()
    }

    func peripheralManager(_ manager: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        if let error {
            bluetoothText = "添加服务失败：\(error.localizedDescription)"
            return
        }
        manager.startAdvertising([
            CBAdvertisementDataServiceUUIDsKey: [CBUUID(string: WatchMouseBLE.serviceUUID)],
            CBAdvertisementDataLocalNameKey: "WatchMouse"
        ])
    }

    func peripheralManagerDidStartAdvertising(_ manager: CBPeripheralManager, error: Error?) {
        bluetoothText = error.map { "广播失败：\($0.localizedDescription)" } ?? "等待手机或手表连接"
        log.status("event=advertising error=\(error?.localizedDescription ?? "none")")
    }

    func peripheralManager(_ manager: CBPeripheralManager, didReceiveWrite requests: [CBATTRequest]) {
        for request in requests {
            if latencyRequested.insert(request.central.identifier).inserted {
                manager.setDesiredConnectionLatency(.low, for: request.central)
                log.status("event=central central=\(request.central.identifier) mtu=\(request.central.maximumUpdateValueLength)")
            }
            let source = request.central.identifier.uuidString
            if request.characteristic.uuid == CBUUID(string: WatchMouseBLE.motionCharacteristicUUID), let data = request.value, let packet = MotionPacket(data: data), request.offset == 0 {
                receive(packet, from: source)
            } else if request.characteristic.uuid == CBUUID(string: VoiceFrame.characteristicUUID) {
                guard request.offset == 0, let data = request.value, data.count <= 20,
                      let packet = EventPacket(data: data), case .voice = packet.message else {
                    manager.respond(to: request, withResult: .invalidAttributeValueLength)
                    continue
                }
                let status = receiveEvent(packet, from: source, securedInput: true)
                manager.respond(to: request, withResult: status == 0 ? .success : status >= 2 ? .writeNotPermitted : .unlikelyError)
            } else if request.characteristic.uuid == CBUUID(string: WatchMouseBLE.volumeCharacteristicUUID) {
                guard request.offset == 0, let data=request.value, let packet=EventPacket(data:data),
                      case .control(let command)=packet.message, command.isVolume else {
                    manager.respond(to:request,withResult:.invalidAttributeValueLength)
                    continue
                }
                let status=receiveEvent(packet,from:source,securedInput:true)
                manager.respond(to:request,withResult:status == 0 ? .success : .unlikelyError)
            } else if request.characteristic.uuid == CBUUID(string: WatchMouseBLE.eventCharacteristicUUID) {
                guard let data = request.value, let packet = EventPacket(data: data), request.offset == 0 else {
                    let type = request.value?.dropFirst().first
                    if type != 2 && type != 4 && type != 6 { manager.respond(to: request, withResult: .invalidAttributeValueLength) }
                    continue
                }
                let status=receiveEvent(packet,from:source)
                // 过期会话要求重新握手，不返回认证错误以免触发系统蓝牙配对。
                if packet.requiresResponse { manager.respond(to: request, withResult: status == 0 ? .success : .unlikelyError) }
            }
        }
    }

    private func receiveEvent(_ packet:EventPacket,from source:String,securedInput:Bool=false, mapped:Bool=false)->UInt8 {
        let now=ProcessInfo.processInfo.systemUptime
        guard inputs.eventSessionReady(packet,from:source,now:now) else{return 1}
        if case .control(let command)=packet.message, command.isVolume && !securedInput { return 1 }
        if case .aim(let aim) = packet.message {
            guard securedInput, source.hasSuffix("/RFCOMM") else { return AimFrame.unavailable }
            if aim.step != .displays && aim.step != .hide {
                guard controlEnabled, inputs.selectedID == source, inputs.selected?.remoteActive == true,
                      screenGuide.contains(aim.display) else { return AimFrame.unavailable }
            }
        }
        if case let .voice(frame) = packet.message {
            guard securedInput, inputs.acceptsVoiceEvent(packet, from:source, now:now) else { return 2 }
            apply(inputs.receiveEvent(packet,from:source,now:now))
            return voice.receive(frame, from: source, enabled: voiceEnabled, canWait: source.hasSuffix("/RFCOMM")) ? 0 : voice.reply.rawValue
        }
        eventCounts[source,default:0]+=1
        let directButton: String?
        if securedInput, case .button(.left, _) = packet.message, inputs.selectedID == source {
            directButton = source
        } else { directButton = nil }
        apply(inputs.receiveEvent(packet,from:source,now:now), mapped: mapped, directButton: directButton)
        switch packet.message {
        case .control(.hello), .control(.disconnect), .control(.resume), .control(.pause), .button, .action:
            voice.invalidate(reason:"input-context-changed",from:source)
        default: break
        }
        if voiceEnabled, inputs.selectedID == source, packet.message == .control(.hello) || packet.message == .button(.left, .up) {
            voice.prepareFrontApplication()
        }
        if let voiceSource = voice.source, voiceSource != inputs.selectedID { voice.invalidate(reason:"source-changed") }
        if case .aim(let aim) = packet.message {
            if aim.step == .point {
                pointerCounts[source,default:0]+=1;pointerReceived[source,default:0]+=1
            } else if aim.step != .preview { log.status("event=screen-aim step=\(aim.step)") }
        }
        else if case .pointer=packet.message {pointerCounts[source,default:0]+=1;pointerReceived[source,default:0]+=1}
        else if SessionLog.detailed { log.status("event=input source=\(source) sequence=\(packet.sequence) message=\(packet.message) held=\(inputs.heldButtons.count)")}
        return 0
    }

    private func receive(_ packet: MotionPacket, from source: String) {
        let now = ProcessInfo.processInfo.systemUptime
        let receipt = inputs.receiveMotion(packet, from: source, now: now)
        apply(receipt.actions)
        log.record(packet, arrival: now, source: source)
        motionCounts[source, default: 0] += 1
        if let previous = lastMotionAt[source] { maxMotionGaps[source] = max(maxMotionGaps[source] ?? 0, now - previous) }
        lastMotionAt[source] = now
        guard inputs.selectedID == source else { return }
        let delta = mapper.update(packet)
        if receipt.allowed {
            smoother.interval = source.hasSuffix("/RFCOMM") ? ReceiverTuning.fastSmoothingInterval : ReceiverTuning.smoothingInterval
            smoother.add(delta)
        }
    }

    /// 只对已协商的手机同步屏幕。跨屏事件进入系统队列时，短暂忽略旧的光标回读。
    private func syncCursor(source:String) -> UInt16? {
        guard controlEnabled, classic?.followsCursor(source)==true,
              let actual=screenGuide.cursor(at:Cursor.location,settings:settings) else { return nil }
        if let pending=crossingTo, actual.display != pending.display,
           ProcessInfo.processInfo.systemUptime<pending.until { return pending.display }
        crossingTo=nil
        classic?.cursorChanged(actual,source:source)
        return actual.display
    }

    private func apply(_ actions: [InputAction], mapped: Bool = false, directButton: String? = nil) {
        for change in connectionMonitor.update(sources: inputs.sources, now: ProcessInfo.processInfo.systemUptime) {
            log.status(change.logValues)
            lastMotionAt[change.source] = nil
        }
        for action in actions {
            switch action {
            case let .aim(frame):
                switch frame.step {
                case .point:
                    guard !screenGuide.guiding, var point = screenGuide.position(frame) else { continue }
                    if let source=inputs.selectedID, let current=syncCursor(source:source) {
                        // 旧屏的在途坐标不能把刚跨过去的实体鼠标拉回来。
                        guard frame.display==current else { continue }
                        // 无线补包只用于恢复丢包。停手后别用同一坐标反复拖回实体鼠标。
                        guard frame != lastAbsolute else { continue }
                        lastAbsolute=frame
                        if frame.edge != nil, let landing=screenGuide.crossing(frame),
                           let next=screenGuide.cursor(at:landing,settings:settings) {
                            crossingTo=(next.display,ProcessInfo.processInfo.systemUptime+0.10)
                            point=landing
                            classic?.cursorChanged(next,source:source)
                        }
                    }
                    smoother.clear()
                    Cursor.move(to: point, held: inputs.heldButtons)
                case .selectScreen:
                    guard !screenGuide.guiding, let source=inputs.selectedID,
                          let current=syncCursor(source:source), current != frame.display,
                          let center=screenGuide.center(of:frame.display),
                          let next=screenGuide.cursor(at:center,settings:settings) else { continue }
                    lastAbsolute=nil
                    crossingTo=(next.display,ProcessInfo.processInfo.systemUptime+0.10)
                    smoother.clear()
                    Cursor.move(to:center,held:inputs.heldButtons)
                    classic?.cursorChanged(next,source:source)
                case .preview:
                    if screenGuide.preview(frame) { log.status("event=screen-aim preview=visible") }
                case .hide:
                    lastAbsolute=nil
                    screenGuide.hide()
                case .displays: break
                default:
                    smoother.clear()
                    screenGuide.show(frame)
                }
            case let .button(button, phase):
                Cursor.button(button, phase: phase) { event in
                    if voiceEnabled, button == .left, let directButton {
                        voice.observePhoneButton(event, from: directButton)
                    }
                }
            case let .scroll(delta, horizontal, twoFinger):
                let navigationOn = settings.enabledActions.contains(.navigatePrevious) || settings.enabledActions.contains(.navigateNext)
                let horizontal = twoFinger && navigationOn && desktopActions.consumesHorizontalScroll ? 0 : horizontal
                if mapped { Cursor.scroll(delta, horizontal: horizontal); continue }
                let scaled = scrollMapper.update(vertical: delta, horizontal: horizontal, speed: settings.scrollSpeed, inverted: settings.invertScroll)
                if scaled.vertical != 0 || scaled.horizontal != 0 { Cursor.scroll(scaled.vertical, horizontal: scaled.horizontal) }
            case let .pointer(x, y):
                // 通用鼠标的方向、灵敏度和拖拽精度已在手机端完成，避免重复放大。
                let delta = mapped ? PointerDelta(dx: Double(x), dy: Double(y))
                                   : settings.adjustForDrag(settings.mapPointer(x: x, y: y), held: inputs.heldButtons)
                if controlEnabled && delta != .zero {
                    smoother.clear()
                    Cursor.move(to: tracker.advance(actual: Cursor.location, delta: delta, clamp: Cursor.clamped), held: inputs.heldButtons)
                }
            case let .action(action):
                if settings.enabledActions.contains(action) {
                    if action.isNavigation && desktopActions.consumesHorizontalScroll { apply(inputs.setControlEnabled(controlEnabled)) }
                    desktopActions.execute(action)
                }
                else { log.status("event=desktop-action action=\(action.rawValue) success=false reason=disabled-in-menu") }
            case .recenter: Cursor.recenter()
            case let .volume(up):
                let level = SystemVolume.step(up:up)
                volumeHint = (level.map { "音量 \($0)%" } ?? "音量不可调", ProcessInfo.processInfo.systemUptime + 1.3)
                updateTitle()
                log.status("event=volume-step up=\(up) level=\(level ?? -1)")
            case .resetMotion:
                crossingTo=nil
                lastAbsolute=nil
                screenGuide.hide()
                desktopActions.cancelPendingNavigation()
                if inputs.heldButtons.isEmpty { Cursor.resetClicks() }
                smoother.clear(); mapper.reset(); tracker = CursorTracker(); scrollMapper.reset()
            }
        }
    }

    // MARK: 光标

    /// 按显示输出节奏分配位移，避免把低频输入的平滑延迟带到高速通道。
    private func renderFrame() {
        let now = ProcessInfo.processInfo.systemUptime
        let elapsed = now - lastFrameTime
        lastFrameTime = now
        let delta = settings.adjustForDrag(smoother.emit(elapsed: elapsed), held: inputs.heldButtons)
        guard controlEnabled, delta != .zero else { return }
        Cursor.move(to: tracker.advance(actual: Cursor.location, delta: delta, clamp: Cursor.clamped), held: inputs.heldButtons)
    }

    private var lastSummarySource: String?
    private var nextSummary: TimeInterval = 0
    private func tick() {
        currentHz = inputs.selectedID.map { (motionCounts[$0] ?? 0) + (pointerCounts[$0] ?? 0) } ?? 0
        currentMaxGap = inputs.selectedID.flatMap { maxMotionGaps[$0] } ?? 0
        if !connected {
            smoother.clear()
            mapper.reset()
        }
        updateTitle()
        let now = ProcessInfo.processInfo.systemUptime
        let onlineSource = connected ? inputs.selectedID : nil
        if SessionLog.detailed || now >= nextSummary || onlineSource != lastSummarySource {
            nextSummary = now + 60
            lastSummarySource = onlineSource
            log.status(
                "hz=\(currentHz) received=\(loss.received) lost=\(loss.lost) maxGapMs=\(Int(currentMaxGap * 1000)) " +
                "control=\(controlEnabled) \(settings.logValues) pointerHz=\(inputs.selectedID.flatMap { pointerCounts[$0] } ?? 0) eventHz=\(inputs.selectedID.flatMap { eventCounts[$0] } ?? 0) " +
                "eventReceived=\(inputs.selected?.eventLoss.received ?? 0) eventLost=\(inputs.selected?.eventLoss.lost ?? 0) held=\(inputs.heldButtons.count) source=\(inputs.selectedID ?? "none")"
            )
            for source in inputs.sources.values.sorted(by: { $0.id < $1.id }) {
                let reconnect = connectionMonitor.lastReconnectMillis[source.id].map(String.init) ?? "unknown"
                log.status("event=source-status source=\(source.id) selected=\(inputs.selectedID == source.id) online=\(source.online) " +
                    "hz=\(motionCounts[source.id] ?? 0) received=\(source.motionLoss.received) lost=\(source.motionLoss.lost) " +
                    "pointerHz=\(pointerCounts[source.id] ?? 0) pointerReceived=\(pointerReceived[source.id] ?? 0) eventHz=\(eventCounts[source.id] ?? 0) eventReceived=\(source.eventLoss.received) eventLost=\(source.eventLoss.lost) " +
                    "maxGapMs=\(Int((maxMotionGaps[source.id] ?? 0) * 1000)) reconnectMs=\(reconnect)")
            }
        }
        motionCounts.removeAll(); pointerCounts.removeAll(); eventCounts.removeAll(); maxMotionGaps.removeAll()

    }

    // MARK: 菜单

    private var volumeHint: (text: String, until: TimeInterval)?
    private func updateTitle() {
        guard let button = statusItem.button else { return }
        if !connected || ProcessInfo.processInfo.systemUptime >= (volumeHint?.until ?? 0) { volumeHint=nil }
        button.title = volumeHint?.text ?? (connected ? "\(currentHz)Hz\(controlEnabled ? " ●" : "")" : "")
        let state = connected ? "已连接 \(currentHz) Hz，光标控制\(controlEnabled ? "已开启" : "已关闭")" : bluetoothText
        button.toolTip = "\(appName) · \(state)"
        button.setAccessibilityValue(state)
    }

    func menuWillOpen(_ menu: NSMenu) {
        rebuildMenu()
    }

    private func rebuildMenu() {
        menu.removeAllItems()
        addInfo(connected ? "已连接 \(currentHz) Hz，最大间隔 \(Int(currentMaxGap * 1000)) ms" : bluetoothText)
        addInfo("累计收到 \(loss.received) 包，丢失 \(loss.lost) 包")
        addInfo("事件收到 \(inputs.selected?.eventLoss.received ?? 0)，丢失 \(inputs.selected?.eventLoss.lost ?? 0)，按住 \(inputs.heldButtons.count) 键")
        if let selected = inputs.selected { addInfo("\(selected.label) · \(selected.remoteActive ? "运行" : "暂停")") }
        if let lastError { addInfo(lastError) }
        menu.addItem(.separator())
        addToggle("控制光标（⌃⌥⌘P）", isOn: controlEnabled, action: #selector(toggleControl))
        addToggle("接收语音输入", isOn: voiceEnabled, action: #selector(toggleVoice))
        addToggle("反转左右（X）", isOn: settings.invertX, action: #selector(toggleInvertX))
        addToggle("反转上下（Y）", isOn: settings.invertY, action: #selector(toggleInvertY))
        addChoices("灵敏度", values: ReceiverSettings.sensitivities, selected: settings.sensitivity, action: #selector(setSensitivity(_:)))
        addChoices("死区（度/秒）", values: ReceiverSettings.deadzones, selected: settings.deadzone, action: #selector(setDeadzone(_:)))
        addChoices("滚动速度", values: ReceiverSettings.scrollSpeeds, selected: settings.scrollSpeed, action: #selector(setScrollSpeed(_:)))
        addToggle("反转滚动方向", isOn: settings.invertScroll, action: #selector(toggleScrollDirection))
        addToggle("指针加速", isOn: settings.accelerationEnabled, action: #selector(toggleAcceleration))
        addChoices("加速强度", values: ReceiverSettings.accelerationStrengths, selected: settings.accelerationStrength,
                   action: #selector(setAccelerationStrength(_:)), labels: ["弱", "标准", "强"])
        addToggle("拖拽精细模式", isOn: settings.dragPrecisionEnabled, action: #selector(toggleDragPrecision))
        let gestureMenu = NSMenu(); gestureMenu.autoenablesItems = false
        for action in DesktopAction.allCases {
            let status = desktopActions.status(action)
            let item = NSMenuItem(title: "\(action.title)（\(status.title)）", action: #selector(toggleGesture(_:)), keyEquivalent: "")
            item.target = self; item.representedObject = action.rawValue
            item.state = settings.enabledActions.contains(action) ? .on : .off
            item.isEnabled = status.available
            gestureMenu.addItem(item)
        }
        let gestures = NSMenuItem(title: "多指手势", action: nil, keyEquivalent: "")
        gestures.submenu = gestureMenu; menu.addItem(gestures)
        let sourceMenu = NSMenu()
        let automatic = NSMenuItem(title: "自动选择最近连接", action: #selector(selectSource(_:)), keyEquivalent: "")
        automatic.target = self; automatic.state = inputs.automatic ? .on : .off
        sourceMenu.addItem(automatic)
        for source in inputs.sources.values.sorted(by: { $0.connectedAt > $1.connectedAt }) {
            let item = NSMenuItem(title: source.label + (source.online ? "" : "（离线）"), action: #selector(selectSource(_:)), keyEquivalent: "")
            item.target = self; item.representedObject = source.id
            item.state = !inputs.automatic && inputs.selectedID == source.id ? .on : .off
            sourceMenu.addItem(item)
        }
        let sourcesItem = NSMenuItem(title: "输入源", action: nil, keyEquivalent: "")
        sourcesItem.submenu = sourceMenu; menu.addItem(sourcesItem)
        menu.addItem(.separator())
        addToggle("打开日志目录", isOn: false, action: #selector(openLogDirectory))
        menu.addItem(NSMenuItem(title: "退出\(appName)", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q"))
    }

    private func addChoices(_ title: String, values: [Double], selected: Double, action: Selector, labels: [String]? = nil) {
        let submenu = NSMenu()
        for (index, value) in values.enumerated() {
            let item = NSMenuItem(title: labels?[index] ?? "\(value)", action: action, keyEquivalent: "")
            item.target = self; item.representedObject = value; item.state = selected == value ? .on : .off
            submenu.addItem(item)
        }
        let item = NSMenuItem(title: title, action: nil, keyEquivalent: "")
        item.submenu = submenu; menu.addItem(item)
    }

    private func addInfo(_ title: String) {
        let item = NSMenuItem(title: title, action: nil, keyEquivalent: "")
        item.isEnabled = false
        menu.addItem(item)
    }

    private func addToggle(_ title: String, isOn: Bool, action: Selector) {
        let item = NSMenuItem(title: title, action: action, keyEquivalent: "")
        item.target = self
        item.state = isOn ? .on : .off
        menu.addItem(item)
    }

    @objc private func toggleControl() {
        if !controlEnabled {
            let options = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
            guard AXIsProcessTrustedWithOptions(options) else {
                lastError = "需要在“隐私与安全性 > 辅助功能”里允许本应用"
                return
            }
        }
        lastError = nil
        controlEnabled.toggle()
        settings.controlEnabled = controlEnabled; settings.save()
        apply(inputs.setControlEnabled(controlEnabled))
        updateTitle()
        log.status("event=control-\(controlEnabled ? "on" : "off")")
    }

    @objc private func toggleVoice() {
        if !voiceEnabled {
            let options = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
            guard AXIsProcessTrustedWithOptions(options) else { return }
        }
        voiceEnabled.toggle()
        UserDefaults.standard.set(voiceEnabled, forKey: "receiveVoice")
        if !voiceEnabled {
            voice.clearChatFocus()
            voice.invalidate(reason:"disabled-in-menu")
        }
        log.status("event=voice-setting enabled=\(voiceEnabled)")
    }

    private func applySettings() {
        settings.configure(&mapper)
        // 清掉旧参数残留，下一包使用新设置；不释放正在拖拽的按键。
        smoother.clear(); tracker = CursorTracker(); scrollMapper.reset()
        settings.save()
        log.status("event=settings \(settings.logValues)")
    }
    @objc private func toggleInvertX() { settings.invertX.toggle(); applySettings() }
    @objc private func toggleInvertY() { settings.invertY.toggle(); applySettings() }
    @objc private func toggleScrollDirection() { settings.invertScroll.toggle(); applySettings() }
    @objc private func toggleAcceleration() { settings.accelerationEnabled.toggle(); applySettings() }
    @objc private func toggleDragPrecision() { settings.dragPrecisionEnabled.toggle(); applySettings() }
    @objc private func setSensitivity(_ sender: NSMenuItem) {
        if let value = sender.representedObject as? Double { settings.sensitivity = value; applySettings() }
    }
    @objc private func setDeadzone(_ sender: NSMenuItem) {
        if let value = sender.representedObject as? Double { settings.deadzone = value; applySettings() }
    }
    @objc private func setScrollSpeed(_ sender: NSMenuItem) {
        if let value = sender.representedObject as? Double { settings.scrollSpeed = value; applySettings() }
    }
    @objc private func setAccelerationStrength(_ sender: NSMenuItem) {
        if let value = sender.representedObject as? Double { settings.accelerationStrength = value; applySettings() }
    }

    @objc private func toggleGesture(_ sender: NSMenuItem) {
        guard let raw = sender.representedObject as? UInt8, let action = DesktopAction(rawValue: raw) else { return }
        if !settings.enabledActions.insert(action).inserted { settings.enabledActions.remove(action) }
        settings.save()
        log.status("event=gesture-setting action=\(action.rawValue) enabled=\(settings.enabledActions.contains(action))")
    }

    @objc private func selectSource(_ sender: NSMenuItem) {
        apply(inputs.select(sender.representedObject as? String))
        if let source = voice.source, inputs.selectedID != source { voice.invalidate(reason:"source-changed") }
        updateTitle()
    }

    @objc private func openLogDirectory() {
        NSWorkspace.shared.open(log.directory)
    }
}

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.accessory)
app.run()
