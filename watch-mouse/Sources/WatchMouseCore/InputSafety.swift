import Foundation

public enum InputAction: Equatable {
    case button(PointerButton, ButtonPhase), scroll(Int32, horizontal: Int32 = 0, twoFinger: Bool = false), recenter, resetMotion
    case pointer(Float, Float), action(DesktopAction)
    case aim(AimFrame)
    case volume(up: Bool)
}
public struct InputSource {
    public let id: String
    public var eventCapable = false
    public var online = true
    public var remoteActive = true
    public var lastSeen: TimeInterval
    public var connectedAt: TimeInterval
    public var motionLoss = LossCounter()
    public var eventLoss = LossCounter()
    fileprivate var hasHello = false
    fileprivate var lastEventSequence: UInt16?
    fileprivate var lastHelloMillis: UInt32?
    public var label: String { "\(eventCapable ? "安卓" : "Watch/运动设备") · \(id.prefix(8))" }
}

/// 只管理输入所有权、序号和按键租约，不注入系统事件，可在单元测试中验证释放行为。
public struct InputCoordinator {
    public var timeout: TimeInterval = ReceiverTuning.inputTimeout
    public private(set) var sources: [String: InputSource] = [:]
    public private(set) var selectedID: String?
    public private(set) var automatic = true
    public private(set) var controlEnabled = false
    public private(set) var heldButtons = Set<PointerButton>()
    public var selected: InputSource? { selectedID.flatMap { sources[$0] } }
    public init() {}

    public func eventSessionReady(_ packet: EventPacket, from id: String, now: TimeInterval) -> Bool {
        if packet.message == .control(.hello) { return true }
        guard let source = sources[id] else { return false }
        return source.hasHello && source.online && now - source.lastSeen < timeout
    }

    public func acceptsVoiceEvent(_ packet: EventPacket, from id: String, now: TimeInterval) -> Bool {
        guard selectedID == id, eventSessionReady(packet, from: id, now: now),
              let previous = sources[id]?.lastEventSequence else { return false }
        let gap = packet.sequence &- previous
        return gap > 0 && gap < 32_768
    }

    private mutating func release() -> [InputAction] {
        let actions = PointerButton.allCases.filter { heldButtons.contains($0) }.map { InputAction.button($0, .up) }
        heldButtons.removeAll()
        return actions + [.resetMotion]
    }
    public mutating func setControlEnabled(_ value: Bool) -> [InputAction] {
        controlEnabled = value
        return release()
    }
    public mutating func select(_ id: String?) -> [InputAction] {
        automatic = id == nil
        let target = id ?? sources.values.filter(\.online).max { $0.connectedAt < $1.connectedAt }?.id
        guard target != selectedID else { return [] }
        let actions = release(); selectedID = target
        return actions
    }
    private mutating func register(_ id: String, now: TimeInterval, events: Bool, hello: Bool = false) -> [InputAction] {
        var source = sources[id] ?? InputSource(id: id, lastSeen: now, connectedAt: now)
        let isNew = sources[id] == nil || !source.online || now - source.lastSeen >= timeout || hello
        source.eventCapable = source.eventCapable || events
        source.lastSeen = now; source.online = true
        if isNew {
            source.connectedAt = now
            source.remoteActive = !source.eventCapable
            source.hasHello = false
        }
        sources[id] = source
        if automatic && isNew && selectedID != id {
            let actions = release(); selectedID = id; return actions
        }
        if isNew && selectedID == id { return release() }
        return []
    }
    public mutating func receiveMotion(_ packet: MotionPacket, from id: String, now: TimeInterval) -> (actions: [InputAction], allowed: Bool) {
        let actions = register(id, now: now, events: false)
        sources[id]?.motionLoss.record(packet.sequence)
        let active = sources[id]?.remoteActive == true
        return (actions, controlEnabled && selectedID == id && active)
    }
    public mutating func receiveEvent(_ packet: EventPacket, from id: String, now: TimeInterval) -> [InputAction] {
        let hello = packet.message == .control(.hello)
        if hello, let previous = sources[id], previous.hasHello, previous.lastHelloMillis == packet.timeMillis { return [] }
        if !hello {
            guard let source = sources[id], source.hasHello, source.online, now - source.lastSeen < timeout else { return [] }
            if let previous = source.lastEventSequence {
                let gap = packet.sequence &- previous
                guard gap > 0, gap < 32_768 else { return [] }
            }
        }
        var actions = register(id, now: now, events: true, hello: hello)
        if hello {
            sources[id]?.hasHello = true
            sources[id]?.lastHelloMillis = packet.timeMillis
            sources[id]?.lastEventSequence = nil
            sources[id]?.eventLoss = LossCounter()
        }
        sources[id]?.lastEventSequence = packet.sequence
        sources[id]?.eventLoss.record(packet.sequence)
        let selected = selectedID == id
        switch packet.message {
        case let .control(command):
            switch command {
            case .resume: sources[id]?.remoteActive = true; if selected { actions += release() }
            case .pause, .heartbeatPaused, .releaseAll, .hello:
                if command != .releaseAll { sources[id]?.remoteActive = false }
                if selected { actions += release() }
            case .disconnect:
                sources[id]?.remoteActive = false; sources[id]?.online = false; sources[id]?.hasHello = false
                if selected { actions += release() }
            case .heartbeatActive: break // 心跳不能擅自重放按键或恢复过期会话。
            case .recenter:
                if selected && controlEnabled { actions += release() + [.recenter] }
            case .volumeUp, .volumeDown:
                // 音量是一次性按键，既不松开拖拽，也不重设指针和校准状态。
                if selected && controlEnabled && sources[id]?.remoteActive == true {
                    actions.append(.volume(up: command == .volumeUp))
                }
            }
        case let .button(button, phase):
            guard selected else { return actions }
            if phase == .up {
                if heldButtons.remove(button) != nil { actions.append(.button(button, .up)) }
            } else if controlEnabled && sources[id]?.remoteActive == true && heldButtons.insert(button).inserted {
                actions += [.resetMotion, .button(button, .down)]
            }
        case let .pointer(x, y):
            if selected && controlEnabled && sources[id]?.remoteActive == true && x.isFinite && y.isFinite { actions.append(.pointer(x, y)) }
        case let .aim(frame):
            if selected && controlEnabled && sources[id]?.remoteActive == true && frame.step != .displays {
                actions.append(.aim(frame))
            }
        case let .action(action):
            if selected && controlEnabled && sources[id]?.remoteActive == true { actions += (action.isNavigation ? [] : release()) + [.action(action)] }
        case let .scroll(delta, horizontal, twoFinger):
            if selected && controlEnabled && sources[id]?.remoteActive == true && (delta != 0 || horizontal != 0) { actions.append(.scroll(delta, horizontal: horizontal, twoFinger: twoFinger)) }
        case .voice: break
        }
        return actions
    }
    public mutating func expire(now: TimeInterval) -> [InputAction] {
        var actions: [InputAction] = []
        for id in Array(sources.keys) where sources[id]!.online && now - sources[id]!.lastSeen >= timeout {
            sources[id]?.online = false; sources[id]?.remoteActive = false; sources[id]?.hasHello = false
            if selectedID == id { actions += release() }
        }
        if automatic, selected?.online != true,
           let replacement = sources.values.filter(\.online).max(by: { $0.connectedAt < $1.connectedAt })?.id, replacement != selectedID {
            actions += release(); selectedID = replacement
        }
        return actions
    }
    /// 物理通道关闭只释放该来源，不能误停另一个仍在线的Watch/手机。
    public mutating func disconnectSource(_ id:String) -> [InputAction] {
        guard sources[id] != nil else{return []}
        sources[id]?.online=false;sources[id]?.remoteActive=false;sources[id]?.hasHello=false
        return selectedID==id ? release() : []
    }
    public mutating func disconnectAll() -> [InputAction] {
        for id in Array(sources.keys) {
            sources[id]?.online = false; sources[id]?.remoteActive = false; sources[id]?.hasHello = false
        }
        return release()
    }
}
