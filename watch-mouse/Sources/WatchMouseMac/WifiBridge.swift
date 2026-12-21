import Darwin
import Foundation
import Network
import WatchMouseCore

/// 只有已配对的手机能发起加速。Mac 主动连接同一子网的临时端口，无需监听局域网广播。
final class WifiBridge {
    private let connection: NWConnection
    private var packets: WifiPackets
    private let receive: (ClassicFrame) -> Data?
    private let log: (String) -> Void
    private let backupAck: (Data) -> Void
    private var gaps = WifiGapMonitor()
    private var previousWifi = 0.0
    private var repaired = 0
    private var stopped = false
    private var active = false
    private var count = 0
    private var lastReport = ProcessInfo.processInfo.systemUptime

    init?(offer: Data, receive: @escaping (ClassicFrame) -> Data?, backupAck: @escaping (Data) -> Void, log: @escaping (String) -> Void) {
        let data = [UInt8](offer)
        guard data.count == 38, let cipher = WifiPackets(secret: Data(offer.suffix(32))),
              let address = IPv4Address(Data(data.prefix(4))), Self.onLocalNetwork(address),
              let port = NWEndpoint.Port(rawValue: UInt16(data[4]) << 8 | UInt16(data[5])), port.rawValue >= 1024 else { return nil }
        let settings = NWParameters.udp
        settings.serviceClass = .interactiveVideo
        settings.prohibitedInterfaceTypes = [.cellular, .loopback]
        connection = NWConnection(host: .ipv4(address), port: port, using: settings)
        self.receive = receive
        self.backupAck = backupAck
        self.log = log
        packets = cipher
    }

    private static func onLocalNetwork(_ ip: IPv4Address) -> Bool {
        let remote = ip.rawValue.reduce(UInt32(0)) { ($0 << 8) | UInt32($1) }
        guard remote >> 24 == 10 || remote >> 20 == 0xac1 || remote >> 16 == 0xc0a8 else { return false }
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0, let first = head else { return false }
        defer { freeifaddrs(first) }
        var current = head
        while let item = current?.pointee {
            current = item.ifa_next
            guard let addr = item.ifa_addr, let mask = item.ifa_netmask,
                  addr.pointee.sa_family == UInt8(AF_INET), String(cString: item.ifa_name).hasPrefix("en") else { continue }
            let local = UnsafeRawPointer(addr).assumingMemoryBound(to: sockaddr_in.self).pointee.sin_addr.s_addr.bigEndian
            let subnet = UnsafeRawPointer(mask).assumingMemoryBound(to: sockaddr_in.self).pointee.sin_addr.s_addr.bigEndian
            let host = remote & ~subnet
            if subnet != 0, remote != local, remote & subnet == local & subnet, host != 0, host != ~subnet { return true }
        }
        return false
    }

    func start() {
        connection.stateUpdateHandler = { [weak self] state in
            guard let self, !self.stopped else { return }
            switch state {
            case .ready: self.read(); self.challenge(30)
            case .failed: self.close()
            default: break
            }
        }
        connection.start(queue: .main)
        DispatchQueue.main.asyncAfter(deadline: .now() + 7) { [weak self] in
            if let self, !self.active { self.close() }
        }
    }

    private func challenge(_ remaining: Int) {
        guard !stopped, !active, remaining > 0 else { return }
        send(Data([0]))
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.18) { [weak self] in self?.challenge(remaining - 1) }
    }

    private func read() {
        connection.receiveMessage { [weak self] data, _, _, error in
            guard let self, !self.stopped else { return }
            if let data { self.handle(data) }
            if error != nil { self.close() }
            else if !self.stopped { self.read() }
        }
    }

    func receiveBackup(_ data: Data) {
        guard active, !stopped else { return }
        handle(data, backup: true)
    }

    private func handle(_ data: Data, backup: Bool = false) {
        let now = ProcessInfo.processInfo.systemUptime
        if !backup && active && (29...45).contains(data.count) {
            previousWifi = now
            // 只有能合并两路序号的接收端才会发出加密邀请，邀请定期续期。
            if gaps.record(at: now) { send(Data([2])) }
        }
        // ACK 若在空中丢失，只回传上次的确认，绝不再次投递按键。
        if let response = packets.cachedAck(for: data) {
            if !backup { send(response) }
            return
        }
        guard let body = packets.open(data) else { return }
        if body == Data([0]) {
            if !active {
                active = true
                log("event=wifi-link active=true")
            }
            send(Data([1]))
            return
        }
        guard active, let frame = WifiPackets.frame(body) else { return }
        if backup { repaired += 1 } else { count += 1 }
        if now - lastReport >= 1 {
            log("event=wifi-rx frames=\(count) assisted=\(repaired) intervalMs=\(Int((now - lastReport) * 1000))")
            repaired = 0
            count = 0
            lastReport = now
        }
        // 可靠事件的原有 ACK 包带有两个字节的流长度。UDP 只需要类型和负载。
        if let reply = receive(frame) {
            let ack = Data(reply.dropFirst(2))
            packets.rememberAck(ack)
            send(ack)
            // 不让蓝牙掩盖 Wi-Fi 已经离线。最近仍有 Wi-Fi 数据才允许并行确认。
            if gaps.assisting && now - previousWifi < 0.35 { backupAck(reply) }
        }
    }

    private func send(_ body: Data) {
        guard !stopped, let data = packets.seal(body) else { return }
        connection.send(content: data, completion: .contentProcessed { [weak self] error in
            if error != nil { self?.close() }
        })
    }

    func close() {
        guard !stopped else { return }
        stopped = true
        connection.cancel()
        log("event=wifi-link active=false established=\(active)")
    }
}
