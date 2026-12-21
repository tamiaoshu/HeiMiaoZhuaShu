import simd
import XCTest
import PhoneMouseCore
import WatchMouseCore

final class PhoneRateMapperTests: XCTestCase {
    private let degrees = 180 / Double.pi

    private func assertDirections(gravity: SIMD3<Double>, turnRight: SIMD3<Double>, raise: SIMD3<Double>, file: StaticString = #filePath, line: UInt = #line) throws {
        var mapper = PhoneRateMapper()
        let yaw = try XCTUnwrap(mapper.rates(rotation: turnRight, gravity: gravity), file: file, line: line)
        XCTAssertEqual(yaw.yaw, degrees, accuracy: 1e-9, file: file, line: line)
        XCTAssertEqual(yaw.pitch, 0, accuracy: 1e-9, file: file, line: line)
        let pitch = try XCTUnwrap(mapper.rates(rotation: raise, gravity: gravity), file: file, line: line)
        XCTAssertEqual(pitch.yaw, 0, accuracy: 1e-9, file: file, line: line)
        XCTAssertEqual(pitch.pitch, degrees, accuracy: 1e-9, file: file, line: line)
        let reverse = try XCTUnwrap(mapper.rates(rotation: -turnRight - raise, gravity: gravity), file: file, line: line)
        XCTAssertEqual(reverse.yaw, -degrees, accuracy: 1e-9, file: file, line: line)
        XCTAssertEqual(reverse.pitch, -degrees, accuracy: 1e-9, file: file, line: line)
    }

    func testPortraitScreenFacingUser() throws {
        try assertDirections(gravity: [0, -1, 0], turnRight: [0, -1, 0], raise: [1, 0, 0])
    }

    func testLandscapeBothDirections() throws {
        try assertDirections(gravity: [-1, 0, 0], turnRight: [-1, 0, 0], raise: [0, -1, 0])
        try assertDirections(gravity: [1, 0, 0], turnRight: [1, 0, 0], raise: [0, 1, 0])
    }

    func testFlatScreenUpTopTowardMac() throws {
        try assertDirections(gravity: [0, 0, -1], turnRight: [0, 0, -1], raise: [1, 0, 0])
    }

    func testRollDoesNotMoveCursor() throws {
        for (gravity, roll): (SIMD3<Double>, SIMD3<Double>) in [
            ([0, -1, 0], [0, 0, -1]), ([-1, 0, 0], [0, 0, -1]), ([0, 0, -1], [0, 1, 0])
        ] {
            var mapper = PhoneRateMapper()
            let rates = try XCTUnwrap(mapper.rates(rotation: roll, gravity: gravity))
            XCTAssertEqual(rates.yaw, 0, accuracy: 1e-9)
            XCTAssertEqual(rates.pitch, 0, accuracy: 1e-9)
        }
    }

    func testTiltedHoldsStillGiveRightAndUp() throws {
        // 从竖握向屏幕朝上倾斜；以空间中的“向上”和“向右”构造角速度。
        for tilt in stride(from: 0.0, through: Double.pi / 2, by: Double.pi / 12) {
            let up = SIMD3<Double>(0, cos(tilt), sin(tilt))
            try assertDirections(gravity: -up, turnRight: -up, raise: [1, 0, 0])
        }
    }

    func testInvalidSensorDataIsRejected() {
        var mapper = PhoneRateMapper()
        XCTAssertNil(mapper.rates(rotation: .zero, gravity: .zero))
        XCTAssertNil(mapper.rates(rotation: [.nan, 0, 0], gravity: [0, -1, 0]))
    }

    func testSmallMotionIsNotFilteredOnPhone() throws {
        var mapper = PhoneRateMapper()
        let rates = try XCTUnwrap(mapper.rates(rotation: [0, -0.0001, 0], gravity: [0, -1, 0]))
        XCTAssertEqual(rates.yaw, 0.0001 * degrees, accuracy: 1e-12)
    }
}

final class PhoneMotionStreamTests: XCTestCase {
    private let degrees = 180 / Double.pi

    private func add(_ stream: inout PhoneMotionStream, _ time: Double, rotation: SIMD3<Double> = [0, -1, 0]) {
        stream.add(timestamp: time, rotation: rotation, gravity: [0, -1, 0])
    }

    func testTwoSamplesProduceV1PacketWithIntegratedAngle() throws {
        var stream = PhoneMotionStream()
        add(&stream, 10, rotation: [0.5, -1, 0])
        XCTAssertNil(stream.takePacketIfReady(canSend: true))
        add(&stream, 10.01, rotation: [0.5, -1, 0])
        let packet = try XCTUnwrap(stream.takePacketIfReady(canSend: true))
        XCTAssertEqual(Double(packet.yawDegrees), degrees * 0.01, accuracy: 1e-6)
        XCTAssertEqual(Double(packet.pitchDegrees), degrees * 0.005, accuracy: 1e-6)
        XCTAssertEqual(packet.timeMillis, 10_010)
        XCTAssertEqual(packet.sequence, 0)
        XCTAssertEqual(packet.encoded().count, 15)
        XCTAssertEqual(packet.encoded().first, 1)
        XCTAssertEqual(MotionPacket(data: packet.encoded()), packet)
        XCTAssertNil(stream.takePacketIfReady(canSend: true))
    }

    func testCongestionAccumulatesAndReadyCallbackFlushesWithoutNewSample() throws {
        var stream = PhoneMotionStream()
        add(&stream, 20)
        for index in 1...8 {
            add(&stream, 20 + Double(index) * 0.01)
            XCTAssertNil(stream.takePacketIfReady(canSend: false))
        }
        let accumulated = try XCTUnwrap(stream.takePacketIfReady(canSend: true))
        XCTAssertEqual(Double(accumulated.yawDegrees), degrees * 0.08, accuracy: 1e-6)
        XCTAssertEqual(accumulated.sequence, 0, "拥塞不能消耗包序号")
        add(&stream, 20.09)
        XCTAssertNil(stream.takePacketIfReady(canSend: true))
        add(&stream, 20.10)
        let next = try XCTUnwrap(stream.takePacketIfReady(canSend: true))
        XCTAssertEqual(Double(next.yawDegrees), degrees * 0.02, accuracy: 1e-6)
        XCTAssertEqual(next.sequence, 1)
    }

    func testVariableSampleIntervalsUseActualTime() throws {
        var stream = PhoneMotionStream()
        add(&stream, 1)
        add(&stream, 1.007)
        add(&stream, 1.023)
        let packet = try XCTUnwrap(stream.takePacketIfReady(canSend: true))
        XCTAssertEqual(Double(packet.yawDegrees), degrees * 0.023, accuracy: 1e-6)
    }

    func testResetDiscardsUnsentMotionButKeepsSequenceContinuous() throws {
        var stream = PhoneMotionStream()
        add(&stream, 1)
        add(&stream, 1.01)
        let before = try XCTUnwrap(stream.takePacketIfReady(canSend: true))
        add(&stream, 1.02)
        add(&stream, 1.03)
        XCTAssertNil(stream.takePacketIfReady(canSend: false))
        stream.reset()
        XCTAssertNil(stream.takePacketIfReady(canSend: true))
        add(&stream, 100, rotation: .zero)
        add(&stream, 100.01, rotation: .zero)
        let after = try XCTUnwrap(stream.takePacketIfReady(canSend: true))
        XCTAssertEqual(after.yawDegrees, 0)
        XCTAssertEqual(after.pitchDegrees, 0)
        XCTAssertEqual(after.sequence, before.sequence &+ 1)
    }

    func testLongSensorGapDoesNotInventMotion() throws {
        var stream = PhoneMotionStream()
        add(&stream, 1)
        add(&stream, 1.01)
        add(&stream, 2)
        let packet = try XCTUnwrap(stream.takePacketIfReady(canSend: true))
        XCTAssertEqual(Double(packet.yawDegrees), degrees * 0.01, accuracy: 1e-6)
    }

    func testOutOfOrderAndInvalidTimestampsDoNotIntegrate() throws {
        var stream = PhoneMotionStream()
        add(&stream, 1)
        add(&stream, .nan)
        add(&stream, 0.9)
        add(&stream, 1)
        XCTAssertNil(stream.takePacketIfReady(canSend: true))
        add(&stream, 1.01)
        let packet = try XCTUnwrap(stream.takePacketIfReady(canSend: true))
        XCTAssertEqual(Double(packet.yawDegrees), degrees * 0.01, accuracy: 1e-6)
    }

    func testSimulated100HzStreamProduces50PacketsPerSecond() {
        var stream = PhoneMotionStream()
        var packets: [MotionPacket] = []
        for index in 0..<200 {
            add(&stream, Double(index) / 100, rotation: .zero)
            if let packet = stream.takePacketIfReady(canSend: true) { packets.append(packet) }
        }
        XCTAssertEqual(packets.count, 100)
        XCTAssertEqual(packets.map(\.sequence), Array(UInt16(0)..<UInt16(100)))
    }

    func testTimestampAndSequenceWrapRemainV1Compatible() throws {
        var stream = PhoneMotionStream()
        let base = Double(UInt32.max) / 1_000
        add(&stream, base)
        add(&stream, base + 0.02)
        let wrapped = try XCTUnwrap(stream.takePacketIfReady(canSend: true))
        XCTAssertLessThan(wrapped.timeMillis, 25)
        for index in 1...65_536 {
            let time = base + Double(index) * 0.02
            add(&stream, time + 0.01)
            add(&stream, time + 0.02)
            let packet = try XCTUnwrap(stream.takePacketIfReady(canSend: true))
            XCTAssertEqual(packet.sequence, UInt16(truncatingIfNeeded: index))
        }
    }
}
