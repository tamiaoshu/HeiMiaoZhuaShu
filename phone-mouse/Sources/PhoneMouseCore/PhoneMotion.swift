import Foundation
import simd
import WatchMouseCore

/// 只转换坐标系，重力投影和弧度转角度仍由共享的 WristRateMapper 完成。
/// 竖握、横握时屏幕朝自己，以屏幕背面为前；屏幕朝上平放时，以手机顶部为前。
public struct PhoneRateMapper {
    private var wrist = WristRateMapper()
    private var isFlat = false

    public init() {}

    public mutating func rates(rotation: SIMD3<Double>, gravity: SIMD3<Double>) -> (yaw: Double, pitch: Double)? {
        guard rotation.x.isFinite, rotation.y.isFinite, rotation.z.isFinite,
              gravity.x.isFinite, gravity.y.isFinite, gravity.z.isFinite,
              simd_length(gravity) > 0.1 else { return nil }

        // 接近平放时屏幕法线与重力平行，改用顶部；迟滞防止临界角来回换轴。
        let verticalNormal = abs(simd_normalize(gravity).z)
        let flat = isFlat ? verticalNormal > 0.70 : verticalNormal > 0.85
        if flat != isFlat {
            isFlat = flat
            wrist = WristRateMapper()
        }
        return wrist.rates(rotation: transformed(rotation), gravity: transformed(gravity))
    }

    private func transformed(_ vector: SIMD3<Double>) -> SIMD3<Double> {
        // 两组都是右手正交基，将手机的指向轴转换为共享映射器的 +x。
        isFlat ? SIMD3(vector.y, -vector.x, vector.z) : SIMD3(-vector.z, vector.x, -vector.y)
    }
}

/// 100 Hz 样本积分，每两个样本尝试发一个原样的 v1 包。
/// 不做死区、灵敏度、加速或低通滤波，这些处理留给 Mac。
public struct PhoneMotionStream {
    private var mapper = PhoneRateMapper()
    private var accumulator = MotionAccumulator()
    private var lastTimestamp: TimeInterval?
    private var samplesSinceSend = 0
    private var nextSequence: UInt16 = 0

    public init() {}

    public mutating func add(timestamp: TimeInterval, rotation: SIMD3<Double>, gravity: SIMD3<Double>) {
        guard timestamp.isFinite, timestamp >= 0 else { return }
        if let lastTimestamp, timestamp <= lastTimestamp { return }
        let rates = mapper.rates(rotation: rotation, gravity: gravity)
        if let previous = lastTimestamp {
            let dt = timestamp - previous
            // 传感器中断不应被当成这一瞬间持续转动；已累积的有效位移仍保留。
            if dt < 0.1, let rates {
                accumulator.add(yawDegrees: rates.yaw * dt, pitchDegrees: rates.pitch * dt)
            }
        }
        lastTimestamp = timestamp
        samplesSinceSend += 1
    }

    public mutating func takePacketIfReady(canSend: Bool) -> MotionPacket? {
        guard canSend, samplesSinceSend >= 2, let timestamp = lastTimestamp else { return nil }
        let millis = UInt32(truncatingIfNeeded: UInt64(timestamp * 1_000))
        var packet = accumulator.drain(timeMillis: millis)
        // 暂停、断开会重置积分器，但不能制造假的序号缺口。
        packet.sequence = nextSequence
        nextSequence &+= 1
        samplesSinceSend = 0
        return packet
    }

    /// 暂停、断开和退后台时丢弃待发位移，恢复后从新样本建立时间基准。
    public mutating func reset() {
        mapper = PhoneRateMapper()
        accumulator = MotionAccumulator()
        lastTimestamp = nil
        samplesSinceSend = 0
    }
}
