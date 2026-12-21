import Foundation
public enum ClassicWire {
    public static let serviceUUID = "6E0F6A20-5B1C-4C7E-9B57-3A6C2D8F1A01"
    public static let maximumLength = 64
    public static let wifi: UInt8 = 5
    public static let wifiClose: UInt8 = 6
    public static let wifiCopy: UInt8 = 7
    public static let cursor: UInt8 = 8
    public static let hidHello: UInt16 = 0x5751
    // 新手机只在收到此标记后发音量命令。序号与 HELLO 错开，旧手机保持原有握手。
    public static let volumeCapability = ClassicFrame(kind: 3, payload: Data([0x56, 0x57, 0x4e])).encoded()
    /// 只在自绘框会话建立成功时附加提示。反转序号最高位，旧手机会忽略它，仍收到原确认。
    public static func acknowledgment(for packet: EventPacket, status: UInt8, chat: Bool,
                                      displays: [AimDisplay] = []) -> Data {
        func frame(_ sequence: UInt16, _ code: UInt8) -> Data {
            ClassicFrame(kind: 3, payload: Data([UInt8(truncatingIfNeeded: sequence), UInt8(sequence >> 8), code])).encoded()
        }
        let ack = frame(packet.sequence, status)
        // 旧手机忽略额外序号，旧接收器不会通告此能力。预览只在双方支持时发送。
        if status == 0, case .aim(let guide) = packet.message, guide.step == .center || guide.step == .topLeft {
            return frame(packet.sequence ^ 0x8000, AimFrame.previewSupported) + ack
        }
        if !displays.isEmpty {
            // HELLO 和刷新都在串流上。先通告屏幕，再发原确认，旧手机照常忽略额外序号。
            return displays.reduce(into: Data()) { $0.append($1.notice) } + ack
        }
        guard chat, status == 0, case .voice(let voice) = packet.message,
              voice.operation == .start || voice.operation == .checkFocus else { return ack }
        return frame(packet.sequence ^ 0x8000, 0x44) + ack
    }
    // 通用模式需要明确的接管许可。只有协商过的会话在心跳里更新许可。
    public static func reply(to packet: EventPacket, result: UInt8, hid: Bool = false, canPoint: Bool = false) -> UInt8 {
        guard result == 0 else { return result }
        if hid {
            switch packet.message {
            case .control(.heartbeatActive), .control(.heartbeatPaused), .control(.resume):
                return canPoint ? 0x42 : 0x43
            default: break
            }
        }
        guard packet.message == .control(.hello) else { return result }
        switch packet.sequence {
        case hidHello: return canPoint ? 0x42 : 0x43
        case 0x5752: return 0x41 // Wi-Fi、USB 和扩展编辑
        case 0x5753: return 0x40
        default: return 0
        }
    }
    public static func serverChannels(after previous: Int) -> [Int] {
        let pool = [4, 5, 6, 7]
        guard let index = pool.firstIndex(of: previous) else { return pool }
        return Array(pool.dropFirst(index + 1)) + Array(pool.prefix(index))
    }
}
public struct ClassicFrame:Equatable {
    public var kind:UInt8;public var payload:Data
    public init(kind:UInt8,payload:Data){self.kind=kind;self.payload=payload}
    public var valid:Bool {switch kind{case 1:return payload.count==15;case 2:return payload.dropFirst().first == VoiceFrame.type ? EventPacket(data:payload) != nil : [9,10,12,16].contains(payload.count);case 3:return payload.count==3;case 4:return payload.count==32;case ClassicWire.wifi:return payload.count==38;case ClassicWire.wifiClose:return payload.isEmpty;case ClassicWire.wifiCopy:return (29...45).contains(payload.count);case ClassicWire.cursor:return payload.count==7;default:return false}}
    public func encoded()->Data {precondition(valid);let n=payload.count+1;return Data([UInt8(n),UInt8(n>>8),kind])+payload}
}
public enum ClassicFrameError:Error {case malformed}
public struct ClassicDecoder {
    private var buffer=[UInt8]()
    public init(){}
    public mutating func reset(){buffer.removeAll(keepingCapacity:true)}
    public mutating func feed(_ data:Data)throws->[ClassicFrame]{
        buffer.append(contentsOf:data);var frames=[ClassicFrame]()
        do {while buffer.count>=2 {let n=Int(buffer[0])|Int(buffer[1])<<8
            guard n>0,n<=ClassicWire.maximumLength else{throw ClassicFrameError.malformed}
            if buffer.count<n+2{break}
            let frame=ClassicFrame(kind:buffer[2],payload:Data(buffer[3..<(n+2)]))
            guard frame.valid else{throw ClassicFrameError.malformed}
            buffer.removeFirst(n+2);frames.append(frame)
        }}catch{reset();throw error};return frames
    }
}
