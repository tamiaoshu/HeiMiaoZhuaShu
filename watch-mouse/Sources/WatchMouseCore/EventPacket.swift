import Foundation

public enum PointerButton: UInt8, CaseIterable, Hashable { case left = 1, right = 2 }
public enum ButtonPhase: UInt8 { case up = 0, down = 1 }
public enum ControlCommand: UInt8 {
    case heartbeatPaused = 0, heartbeatActive = 1, resume = 2, pause = 3
    case releaseAll = 4, recenter = 5, hello = 6, disconnect = 7
    case volumeUp = 8, volumeDown = 9
    public var isVolume: Bool { self == .volumeUp || self == .volumeDown }
}
public enum DesktopAction: UInt8, CaseIterable, Hashable {
    case missionControl = 1, appWindows = 2, previousSpace = 3, nextSpace = 4, zoomIn = 5, zoomOut = 6, navigatePrevious = 7, navigateNext = 8
    public var isNavigation: Bool { self == .navigatePrevious || self == .navigateNext }
    public var title: String {
        switch self {
        case .missionControl: return "三指上滑：调度中心"
        case .appWindows: return "三指下滑：应用窗口一览"
        case .previousSpace: return "三指右滑：上一个空间"
        case .nextSpace: return "三指左滑：下一个空间"
        case .zoomIn: return "双指张开：放大"
        case .zoomOut: return "双指捏合：缩小"
        case .navigatePrevious: return "双指右滑：后退/上条视频"
        case .navigateNext: return "双指左滑：前进/下条视频"
        }
    }
}
public enum EventMessage: Equatable {
    case button(PointerButton, ButtonPhase)
    case scroll(Int32, horizontal: Int32 = 0, twoFinger: Bool = false)
    case control(ControlCommand)
    case pointer(Float, Float)
    case aim(AimFrame)
    case action(DesktopAction)
    case voice(VoiceFrame)
}

/// 事件 v1：版本/类型/序号/毫秒时钟共 8 字节，所有多字节字段使用小端。
public struct EventPacket: Equatable {
    public static let version: UInt8 = 1
    public var sequence: UInt16
    public var timeMillis: UInt32
    public var message: EventMessage
    public init(sequence: UInt16, timeMillis: UInt32, message: EventMessage) {
        self.sequence = sequence; self.timeMillis = timeMillis; self.message = message
    }
    public var requiresResponse: Bool {
        switch message { case .scroll, .pointer: return false; case .aim(let frame): return !frame.step.streamsPosition; default: return true }
    }
    public func encoded() -> Data {
        var type: UInt8
        var payload = Data()
        switch message {
        case let .button(button, phase): type = 1; payload.append(contentsOf: [button.rawValue, phase.rawValue])
        case let .scroll(delta, horizontal, twoFinger):
            type = twoFinger ? 6 : 2
            withUnsafeBytes(of: delta.littleEndian) { payload.append(contentsOf: $0) }
            withUnsafeBytes(of: horizontal.littleEndian) { payload.append(contentsOf: $0) }
        case let .control(command): type = 3; payload.append(command.rawValue)
        case let .pointer(x, y):
            precondition(x.isFinite && y.isFinite)
            type = 4
            withUnsafeBytes(of: x.bitPattern.littleEndian) { payload.append(contentsOf: $0) }
            withUnsafeBytes(of: y.bitPattern.littleEndian) { payload.append(contentsOf: $0) }
        case let .action(action): type = 5; payload.append(action.rawValue)
        case let .voice(frame): type = VoiceFrame.type; payload = frame.payload
        case let .aim(frame): type = AimFrame.type; payload = frame.payload
        }
        var data = Data([Self.version, type])
        withUnsafeBytes(of: sequence.littleEndian) { data.append(contentsOf: $0) }
        withUnsafeBytes(of: timeMillis.littleEndian) { data.append(contentsOf: $0) }
        data.append(payload)
        return data
    }
    public init?(data: Data) {
        let b = [UInt8](data)
        guard b.count >= 8, b[0] == Self.version else { return nil }
        sequence = UInt16(b[2]) | UInt16(b[3]) << 8
        timeMillis = (0..<4).reduce(UInt32(0)) { $0 | UInt32(b[4 + $1]) << UInt32($1 * 8) }
        switch b[1] {
        case 1:
            guard b.count == 10, let button = PointerButton(rawValue: b[8]), let phase = ButtonPhase(rawValue: b[9]) else { return nil }
            message = .button(button, phase)
        case 2, 6:
            guard b.count == 16 || (b[1] == 2 && b.count == 12) else { return nil }
            let bits = (0..<4).reduce(UInt32(0)) { $0 | UInt32(b[8 + $1]) << UInt32($1 * 8) }
            let horizontal = b.count == 16 ? (0..<4).reduce(UInt32(0)) { $0 | UInt32(b[12 + $1]) << UInt32($1 * 8) } : 0
            message = .scroll(Int32(bitPattern: bits), horizontal: Int32(bitPattern: horizontal), twoFinger: b[1] == 6)
        case 3:
            guard b.count == 9, let command = ControlCommand(rawValue: b[8]) else { return nil }
            message = .control(command)
        case 4:
            guard b.count == 16 else { return nil }
            func float(_ offset: Int) -> Float {
                Float(bitPattern: (0..<4).reduce(UInt32(0)) { $0 | UInt32(b[offset + $1]) << UInt32($1 * 8) })
            }
            let x = float(8), y = float(12)
            guard x.isFinite, y.isFinite else { return nil }
            message = .pointer(x, y)
        case 5:
            guard b.count == 9, let action = DesktopAction(rawValue: b[8]) else { return nil }
            message = .action(action)
        case VoiceFrame.type:
            guard let frame = VoiceFrame(payload: Data(b.dropFirst(8))) else { return nil }
            message = .voice(frame)
        case AimFrame.type:
            guard let frame = AimFrame(payload: Data(b.dropFirst(8))) else { return nil }
            message = .aim(frame)
        default: return nil
        }
    }
}
