import Foundation

public struct ConnectionChange: Equatable {
    public enum Kind: String { case connected, disconnected, reconnected, sessionRestarted = "session-restarted" }
    public let source: String
    public let kind: Kind
    public let elapsedMillis: Int?
    public var logValues: String {
        let timing = kind == .connected ? "connectMs" : "reconnectMs"
        return "event=\(kind.rawValue) source=\(source) \(timing)=\(elapsedMillis.map(String.init) ?? "unknown")"
    }
}
/// 只观察输入源状态；重连从接收器观察到离线开始计时，首次连接另记 connectMs。
public struct ConnectionMonitor {
    private struct State { var online: Bool; var session: TimeInterval; var offlineSince: TimeInterval? }
    private let startedAt: TimeInterval
    private var states: [String: State] = [:]
    public private(set) var lastReconnectMillis: [String: Int] = [:]
    public init(startedAt: TimeInterval) { self.startedAt = startedAt }
    public mutating func update(sources: [String: InputSource], now: TimeInterval) -> [ConnectionChange] {
        var changes: [ConnectionChange] = []
        func millis(since start: TimeInterval) -> Int { Int((max(0, now - start) * 1000).rounded()) }
        for (id, source) in sources.sorted(by: { $0.key < $1.key }) {
            guard var previous = states[id] else {
                states[id] = State(online: source.online, session: source.connectedAt, offlineSince: source.online ? nil : now)
                if source.online { changes.append(ConnectionChange(source: id, kind: .connected, elapsedMillis: millis(since: startedAt))) }
                continue
            }
            if previous.online && !source.online {
                previous.offlineSince = now
                changes.append(ConnectionChange(source: id, kind: .disconnected, elapsedMillis: nil))
            } else if !previous.online && source.online {
                let elapsed = previous.offlineSince.map { millis(since: $0) }
                lastReconnectMillis[id] = elapsed; previous.offlineSince = nil
                changes.append(ConnectionChange(source: id, kind: .reconnected, elapsedMillis: elapsed))
            } else if source.online && previous.session != source.connectedAt {
                // 新 HELLO 先于超时到达，没有离线起点，不能伪造耗时。
                lastReconnectMillis[id] = nil
                changes.append(ConnectionChange(source: id, kind: .sessionRestarted, elapsedMillis: nil))
            }
            previous.online = source.online; previous.session = source.connectedAt; states[id] = previous
        }
        return changes
    }
}
