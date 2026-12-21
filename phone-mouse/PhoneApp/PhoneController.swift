import Combine
import CoreBluetooth
import CoreMotion
import Foundation
import PhoneMouseCore
import UIKit
import WatchMouseCore

/// 蓝牙、运动回调、定时器和 UI 都在主线程，避免暂停与发送之间的竞态。
final class PhoneController: NSObject, ObservableObject {
    @Published private(set) var isConnected = false
    @Published private(set) var isRunning = false
    @Published private(set) var linkText = "正在启动蓝牙"
    @Published private(set) var packetRate = 0
    @Published private(set) var errorText: String?

    private let motion = CMMotionManager()
    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var characteristic: CBCharacteristic?
    private var candidate: CBPeripheral?
    private var stream = PhoneMotionStream()
    private var foreground = false
    private var retryTimer: Timer?
    private var statsTimer: Timer?
    private var searchStartedAt: TimeInterval?
    private var statsStartedAt = ProcessInfo.processInfo.systemUptime
    private var sentCount = 0
    private static let rememberedKey = "phoneMouse.lastMacID"
    private static let retryInterval: TimeInterval = 1.5

    override init() {
        super.init()
        central = CBCentralManager(delegate: self, queue: .main)
        let timer = Timer(timeInterval: 1, repeats: true) { [weak self] _ in self?.publishRate() }
        RunLoop.main.add(timer, forMode: .common)
        statsTimer = timer
    }

    deinit {
        statsTimer?.invalidate()
        retryTimer?.invalidate()
        motion.stopDeviceMotionUpdates()
    }

    func setForeground(_ active: Bool) {
        guard foreground != active else { return }
        foreground = active
        if active {
            beginSearch()
        } else {
            stop()
            retryTimer?.invalidate()
            retryTimer = nil
            central.stopScan()
            let previous = peripheral
            peripheral = nil
            candidate = nil
            characteristic = nil
            isConnected = false
            searchStartedAt = nil
            if let previous { central.cancelPeripheralConnection(previous) }
            linkText = "已暂停，返回前台后重新连接"
        }
    }

    func toggle() {
        if isRunning {
            stop()
            return
        }
        guard foreground, isConnected else { return }
        guard motion.isDeviceMotionAvailable else {
            errorText = "此设备无法提供运动数据，请使用真实 iPhone。"
            return
        }
        errorText = nil
        stream.reset()
        resetRate()
        isRunning = true
        UIApplication.shared.isIdleTimerDisabled = true
        motion.deviceMotionUpdateInterval = 1.0 / 100.0
        motion.startDeviceMotionUpdates(using: .xArbitraryZVertical, to: .main) { [weak self] sample, error in
            guard let self, self.isRunning, self.foreground else { return }
            if let error {
                self.stop()
                self.errorText = "运动数据错误：\(error.localizedDescription)"
                return
            }
            guard let sample, self.isConnected, self.peripheral?.state == .connected else {
                self.stream.reset()
                return
            }
            let r = sample.rotationRate, g = sample.gravity
            self.stream.add(timestamp: sample.timestamp, rotation: [r.x, r.y, r.z], gravity: [g.x, g.y, g.z])
            self.sendIfReady()
        }
    }

    private func stop() {
        isRunning = false
        motion.stopDeviceMotionUpdates()
        stream.reset()
        resetRate()
        UIApplication.shared.isIdleTimerDisabled = false
    }

    private func sendIfReady() {
        guard foreground, isRunning, let peripheral, let characteristic, peripheral.state == .connected,
              let packet = stream.takePacketIfReady(canSend: peripheral.canSendWriteWithoutResponse) else { return }
        peripheral.writeValue(packet.encoded(), for: characteristic, type: .withoutResponse)
        sentCount += 1
    }

    private func resetRate() {
        sentCount = 0
        packetRate = 0
        statsStartedAt = ProcessInfo.processInfo.systemUptime
    }

    private func publishRate() {
        let now = ProcessInfo.processInfo.systemUptime
        let elapsed = now - statsStartedAt
        guard elapsed >= 0.5 else { return }
        packetRate = Int((Double(sentCount) / elapsed).rounded())
        sentCount = 0
        statsStartedAt = now
    }

    private func rememberedMac() -> CBPeripheral? {
        guard let text = UserDefaults.standard.string(forKey: Self.rememberedKey), let id = UUID(uuidString: text) else { return nil }
        return central.retrievePeripherals(withIdentifiers: [id]).first
    }

    private func beginSearch() {
        guard foreground, central.state == .poweredOn, characteristic == nil else { return }
        if searchStartedAt == nil { searchStartedAt = ProcessInfo.processInfo.systemUptime }
        linkText = "正在连接 Mac"
        // 先直连上次设备，不等待广播；扫描同时兜底应对 Mac 蓝牙地址轮换。
        if peripheral == nil, let target = candidate ?? rememberedMac() {
            candidate = nil
            attach(target)
        }
        central.scanForPeripherals(withServices: [CBUUID(string: WatchMouseBLE.serviceUUID)])
        if retryTimer == nil {
            let timer = Timer(timeInterval: Self.retryInterval, repeats: true) { [weak self] _ in self?.retrySearch() }
            RunLoop.main.add(timer, forMode: .common)
            retryTimer = timer
        }
    }

    private func attach(_ target: CBPeripheral) {
        peripheral = target
        target.delegate = self
        central.connect(target)
    }

    private func retrySearch() {
        guard foreground, central.state == .poweredOn, characteristic == nil else { return }
        guard let target = peripheral else {
            beginSearch()
            return
        }
        switch target.state {
        case .disconnected:
            linkLost(target)
        case .connecting, .connected:
            // 等取消的回调再重连，避免旧断开回调误伤同一设备的新连接。
            central.cancelPeripheralConnection(target)
        case .disconnecting:
            break
        @unknown default:
            central.cancelPeripheralConnection(target)
        }
    }

    private func linkLost(_ target: CBPeripheral) {
        guard peripheral === target else { return }
        peripheral = nil
        characteristic = nil
        isConnected = false
        stream.reset()
        resetRate()
        beginSearch()
    }

    private func reject(_ target: CBPeripheral, message: String) {
        characteristic = nil
        isConnected = false
        stream.reset()
        errorText = message
        beginSearch()
        central.cancelPeripheralConnection(target)
    }
}

extension PhoneController: CBCentralManagerDelegate, CBPeripheralDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        if central.state == .poweredOn {
            beginSearch()
            return
        }
        characteristic = nil
        peripheral = nil
        candidate = nil
        isConnected = false
        stream.reset()
        resetRate()
        retryTimer?.invalidate()
        retryTimer = nil
        switch central.state {
        case .unauthorized: linkText = "请在系统设置中允许蓝牙访问"
        case .poweredOff: linkText = "蓝牙已关闭"
        default: linkText = "蓝牙暂不可用"
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover found: CBPeripheral, advertisementData: [String: Any], rssi: NSNumber) {
        guard foreground, characteristic == nil else { return }
        if let current = peripheral {
            guard current.identifier != found.identifier else { return }
            candidate = found
            central.cancelPeripheralConnection(current)
        } else {
            attach(found)
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect connected: CBPeripheral) {
        guard foreground, peripheral === connected else {
            central.cancelPeripheralConnection(connected)
            return
        }
        connected.discoverServices([CBUUID(string: WatchMouseBLE.serviceUUID)])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect failed: CBPeripheral, error: Error?) {
        linkLost(failed)
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral lost: CBPeripheral, error: Error?) {
        linkLost(lost)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard foreground, self.peripheral === peripheral else { return }
        guard error == nil, let service = peripheral.services?.first(where: { $0.uuid == CBUUID(string: WatchMouseBLE.serviceUUID) }) else {
            reject(peripheral, message: "未发现 WatchMouse 服务，正在重试")
            return
        }
        peripheral.discoverCharacteristics([CBUUID(string: WatchMouseBLE.motionCharacteristicUUID)], for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard foreground, self.peripheral === peripheral else { return }
        guard error == nil,
              let characteristic = service.characteristics?.first(where: { $0.uuid == CBUUID(string: WatchMouseBLE.motionCharacteristicUUID) }),
              characteristic.properties.contains(.writeWithoutResponse),
              peripheral.maximumWriteValueLength(for: .withoutResponse) >= MotionPacket.byteCount else {
            reject(peripheral, message: "运动特征不可用，正在重试")
            return
        }
        self.characteristic = characteristic
        central.stopScan()
        retryTimer?.invalidate()
        retryTimer = nil
        UserDefaults.standard.set(peripheral.identifier.uuidString, forKey: Self.rememberedKey)
        let elapsed = ProcessInfo.processInfo.systemUptime - (searchStartedAt ?? ProcessInfo.processInfo.systemUptime)
        searchStartedAt = nil
        stream.reset()
        resetRate()
        isConnected = true
        errorText = nil
        linkText = String(format: "已连接 Mac · 连接耗时 %.1f 秒", elapsed)
    }

    func peripheral(_ peripheral: CBPeripheral, didModifyServices invalidatedServices: [CBService]) {
        guard self.peripheral === peripheral else { return }
        reject(peripheral, message: "Mac 服务已变化，正在重新连接")
    }

    func peripheralIsReady(toSendWriteWithoutResponse peripheral: CBPeripheral) {
        guard self.peripheral === peripheral else { return }
        sendIfReady()
    }
}
