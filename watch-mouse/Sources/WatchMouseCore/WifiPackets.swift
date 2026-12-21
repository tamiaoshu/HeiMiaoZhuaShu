import CryptoKit
import Foundation

/// 蓝牙协商的每条 Wi-Fi 通道拥有独立密钥。双向前缀隔离 AES-GCM 的计数器。
public struct WifiPackets {
    private let key: SymmetricKey
    private var sent: UInt64 = 0
    private var received: UInt64 = 0
    private var lastRequest: Data?
    private var lastResponse: Data?

    public init?(secret: Data) {
        guard secret.count == 32 else { return nil }
        key = SymmetricKey(data: secret)
    }

    public mutating func seal(_ body: Data) -> Data? {
        guard (1...17).contains(body.count), sent < UInt64.max else { return nil }
        sent += 1
        var iv = Data([0, 0, 0, 2])
        withUnsafeBytes(of: sent.bigEndian) { iv.append(contentsOf: $0) }
        guard let nonce = try? AES.GCM.Nonce(data: iv) else { return nil }
        return try? AES.GCM.seal(body, using: key, nonce: nonce).combined
    }

    public mutating func open(_ data: Data) -> Data? {
        guard (29...45).contains(data.count), data.prefix(4) == Data([0, 0, 0, 1]) else { return nil }
        let counter = data.dropFirst(4).prefix(8).reduce(UInt64(0)) { ($0 << 8) | UInt64($1) }
        guard counter > received, let box = try? AES.GCM.SealedBox(combined: data),
              let body = try? AES.GCM.open(box, using: key) else { return nil }
        received = counter
        lastRequest = data
        lastResponse = nil
        return body
    }

    public mutating func rememberAck(_ reply: Data) { lastResponse = reply }
    public func cachedAck(for data: Data) -> Data? { data == lastRequest ? lastResponse : nil }

    public static func frame(_ body: Data) -> ClassicFrame? {
        guard let kind = body.first else { return nil }
        let frame = ClassicFrame(kind: kind, payload: Data(body.dropFirst()))
        switch kind {
        case 1: guard let delta = MotionPacket(data: frame.payload), delta.yawDegrees.isFinite, delta.pitchDegrees.isFinite else { return nil }
        case 2:
            guard let packet = EventPacket(data: frame.payload) else { return nil }
            switch packet.message {
            case .voice, .control(.hello), .control(.disconnect): return nil
            case .aim(let aim) where !aim.step.streamsPosition: return nil
            default: break
            }
        default: return nil
        }
        return frame
    }
}

/// 测实际的到包空隙。忽略暂停、稀疏心跳和偶发尖峰，恢复平稳后停止复制。
public struct WifiGapMonitor {
    private var last: TimeInterval?
    private var lastSpike: TimeInterval?
    private var lastOffer: TimeInterval?
    public private(set) var assisting = false
    public init() {}

    public mutating func record(at now: TimeInterval) -> Bool {
        defer { last = now }
        if let last, (0.045...0.23).contains(now - last) {
            if let lastSpike, now - lastSpike < 2 { assisting = true }
            lastSpike = now
        }
        if let lastSpike, now - lastSpike > 6 { assisting = false }
        guard assisting, lastOffer.map({ now - $0 > 1 }) ?? true else { return false }
        lastOffer = now
        return true
    }
}
