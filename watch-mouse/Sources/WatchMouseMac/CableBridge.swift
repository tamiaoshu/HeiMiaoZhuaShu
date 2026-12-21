import CryptoKit
import Foundation
import Network
import WatchMouseCore

/// 同一已配对手机的临时 USB 通路。只向本机 ADB 请求物理设备的端口转发。
final class CableBridge {
    private let key: SymmetricKey
    private let endpoint: String
    private var connection: NWConnection?
    private var decoder = ClassicDecoder()
    private var stopped = false
    private var active = false
    private var port: UInt16?
    private let receive: (ClassicFrame) -> Data?
    private let status: (Bool, Bool) -> Void
    private static let commands = DispatchQueue(label: "WatchMouse.USB.forward")
    private static let adb = [
        "/opt/homebrew/share/android-commandlinetools/platform-tools/adb",
        "/opt/homebrew/bin/adb", "/usr/local/bin/adb",
        NSHomeDirectory() + "/Library/Android/sdk/platform-tools/adb"
    ].first { FileManager.default.isExecutableFile(atPath: $0) }

    init(token: Data, receive: @escaping (ClassicFrame) -> Data?, status: @escaping (Bool, Bool) -> Void) {
        key = SymmetricKey(data: token)
        endpoint = "localabstract:wearshifter." + SHA256.hash(data: token).map { String(format: "%02x", $0) }.joined()
        self.receive = receive
        self.status = status
    }

    private static func forward(_ arguments: [String]) -> String? {
        guard let adb else { return nil }
        let process = Process()
        let output = Pipe()
        process.executableURL = URL(fileURLWithPath: adb)
        process.arguments = ["-d", "forward"] + arguments
        process.standardOutput = output
        process.standardError = FileHandle.nullDevice
        do { try process.run() } catch { return nil }
        let limit = ProcessInfo.processInfo.systemUptime + 3
        while process.isRunning && ProcessInfo.processInfo.systemUptime < limit { Thread.sleep(forTimeInterval: 0.02) }
        if process.isRunning { process.terminate(); return nil }
        guard process.terminationStatus == 0 else { return nil }
        return String(data: output.fileHandleForReading.readDataToEndOfFile(), encoding: .utf8)?
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    func start() {
        Self.commands.async { [weak self, endpoint] in
            let number = Self.forward(["tcp:0", endpoint]).flatMap(UInt16.init)
            DispatchQueue.main.async {
                guard let self, !self.stopped else { Self.remove(number); return }
                guard let number, number > 0, let port = NWEndpoint.Port(rawValue: number) else { self.fail(); return }
                self.port = number
                let tcp = NWProtocolTCP.Options()
                tcp.noDelay = true
                let socket = NWConnection(host: "127.0.0.1", port: port, using: NWParameters(tls: nil, tcp: tcp))
                self.connection = socket
                socket.stateUpdateHandler = { [weak self] state in
                    guard let self, !self.stopped else { return }
                    switch state {
                    case .ready:
                        Self.remove(self.port)
                        self.port = nil
                        self.authenticate()
                    case .failed, .cancelled: self.fail()
                    default: break
                    }
                }
                socket.start(queue: .main)
            }
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 6) { [weak self] in
            if let self, !self.active { self.fail() }
        }
    }

    private func authenticate() {
        connection?.receive(minimumIncompleteLength: 32, maximumLength: 32) { [weak self] bytes, _, done, error in
            guard let self, !self.stopped else { return }
            guard error == nil, !done, let bytes, bytes.count == 32,
                  HMAC<SHA256>.isValidAuthenticationCode(bytes, authenticating: Data("phone".utf8), using: self.key)
            else { self.fail(); return }
            self.active = true
            self.write(Data(HMAC<SHA256>.authenticationCode(for: Data("mac".utf8), using: self.key)))
            self.status(true, true)
            self.readFrames()
        }
    }

    private func readFrames() {
        connection?.receive(minimumIncompleteLength: 1, maximumLength: 4096) { [weak self] bytes, _, done, error in
            guard let self, !self.stopped else { return }
            do {
                if let bytes {
                    for frame in try self.decoder.feed(bytes) {
                        guard frame.kind == 1 || frame.kind == 2 else { self.fail(); return }
                        if let reply = self.receive(frame) { self.write(reply) }
                    }
                }
            } catch { self.fail(); return }
            if done || error != nil { self.fail() } else { self.readFrames() }
        }
    }

    private func write(_ bytes: Data) {
        connection?.send(content: bytes, completion: .contentProcessed { [weak self] error in
            if error != nil { self?.fail() }
        })
    }

    private static func remove(_ number: UInt16?) {
        guard let number else { return }
        commands.async { _ = forward(["--remove", "tcp:\(number)"]) }
    }

    private func fail() {
        guard !stopped else { return }
        close()
        status(false, active)
    }

    func close() {
        stopped = true
        Self.remove(port)
        port = nil
        connection?.cancel()
        connection = nil
    }
}
