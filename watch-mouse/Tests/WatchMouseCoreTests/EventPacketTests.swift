import Foundation
import XCTest
@testable import WatchMouseCore

final class EventPacketTests: XCTestCase {
    func testSharedSwiftKotlinGoldenVectors() throws {
        let url = try XCTUnwrap(Bundle.module.url(forResource: "event-vectors", withExtension: "tsv", subdirectory: "Fixtures"))
        let lines = try String(contentsOf: url, encoding: .utf8).split(separator: "\n").filter { !$0.hasPrefix("#") }
        XCTAssertEqual(lines.count, 32)
        for line in lines {
            let c = line.split(separator: "\t").map(String.init)
            let bytes = Array(c[1].utf8)
            let data = Data(stride(from: 0, to: bytes.count, by: 2).map { UInt8(String(bytes: bytes[$0..<$0+2], encoding: .utf8)!, radix: 16)! })
            let message: EventMessage
            switch c[2] {
            case "1": message = .button(PointerButton(rawValue: UInt8(c[5])!)!, ButtonPhase(rawValue: UInt8(c[6])!)!)
            case "2", "6": message = .scroll(Int32(c[5])!, horizontal: Int32(c[6])!, twoFinger: c[2] == "6")
            case "4": message = .pointer(Float(c[5])!, Float(c[6])!)
            case "5": message = .action(DesktopAction(rawValue: UInt8(c[5])!)!)
            default: message = .control(ControlCommand(rawValue: UInt8(c[5])!)!)
            }
            let expected = EventPacket(sequence: UInt16(c[3])!, timeMillis: UInt32(c[4])!, message: message)
            XCTAssertEqual(expected.encoded(), data, c[0])
            XCTAssertEqual(EventPacket(data: data), expected, c[0])
            XCTAssertEqual(expected.requiresResponse, c[2] != "2" && c[2] != "4" && c[2] != "6")
            XCTAssertLessThanOrEqual(data.count, 20)
        }
    }
    func testLegacyVerticalPacketAndInvalidScrollLengths() {
        let data = EventPacket(sequence: 2, timeMillis: 1000, message: .scroll(-120, horizontal: 240)).encoded()
        XCTAssertEqual(EventPacket(data: data.prefix(12))?.message, .scroll(-120))
        for size in [8, 11, 13, 14, 15] { XCTAssertNil(EventPacket(data: data.prefix(size))) }
        XCTAssertNil(EventPacket(data: data + Data([0])))
    }
    func testRejectsMalformedFrames() {
        let valid = EventPacket(sequence: 1, timeMillis: 2, message: .button(.left, .down)).encoded()
        XCTAssertNil(EventPacket(data: valid.dropLast()))
        XCTAssertNil(EventPacket(data: valid + Data([0])))
        for (index, value): (Int, UInt8) in [(0, 2), (1, 99), (8, 0), (9, 2)] {
            var data = valid; data[index] = value; XCTAssertNil(EventPacket(data: data))
        }
        var unknown = EventPacket(sequence: 0, timeMillis: 0, message: .control(.hello)).encoded()
        unknown[8] = 99; XCTAssertNil(EventPacket(data: unknown))
    }
}

final class InputSafetyTests: XCTestCase {
    private func packet(_ seq: UInt16, _ message: EventMessage, time: UInt32? = nil) -> EventPacket {
        EventPacket(sequence: seq, timeMillis: time ?? UInt32(seq), message: message)
    }
    private func active(_ id: String = "phone", in c: inout InputCoordinator, now: Double = 0) {
        _ = c.receiveEvent(packet(0, .control(.hello)), from: id, now: now)
        _ = c.receiveEvent(packet(1, .control(.resume)), from: id, now: now + 0.01)
    }
    private func down(_ c: inout InputCoordinator, button: PointerButton = .left, sequence: UInt16 = 2) -> [InputAction] {
        c.receiveEvent(packet(sequence, .button(button, .down)), from: "phone", now: 0.02 + Double(sequence) * 0.001)
    }
    func testVolumeStepsAreReliableAndPreserveDraggingButStopAtPause() throws {
        var c = InputCoordinator()
        _ = c.setControlEnabled(true)
        active(in:&c)
        _ = down(&c)
        let up = packet(3,.control(.volumeUp))
        let lower = packet(4,.control(.volumeDown))
        XCTAssertEqual(up.encoded(),Data([1,3,3,0,3,0,0,0,8]))
        XCTAssertEqual(EventPacket(data:Data([1,3,4,0,4,0,0,0,9])),lower)
        XCTAssertTrue(up.requiresResponse && lower.requiresResponse)
        XCTAssertEqual(c.receiveEvent(up,from:"phone",now:0.03),[.volume(up:true)])
        XCTAssertEqual(c.receiveEvent(up,from:"phone",now:0.04),[])
        XCTAssertEqual(c.receiveEvent(lower,from:"phone",now:0.05),[.volume(up:false)])
        XCTAssertEqual(c.heldButtons,[.left])
        _ = c.receiveEvent(packet(5,.control(.pause)),from:"phone",now:0.06)
        XCTAssertEqual(c.receiveEvent(packet(6,.control(.volumeUp)),from:"phone",now:0.07),[])
        _ = c.receiveEvent(packet(7,.control(.resume)),from:"phone",now:0.08)
        _ = c.setControlEnabled(false)
        XCTAssertEqual(c.receiveEvent(packet(8,.control(.volumeDown)),from:"phone",now:0.09),[])
        var decoder=ClassicDecoder()
        XCTAssertEqual(try decoder.feed(ClassicWire.volumeCapability),[ClassicFrame(kind:3,payload:Data([0x56,0x57,0x4e]))])
    }
    func testNormalDownUpAndDuplicateSuppression() {
        var c = InputCoordinator(); _ = c.setControlEnabled(true); active(in: &c)
        XCTAssertTrue(down(&c).contains(.button(.left, .down)))
        XCTAssertTrue(c.receiveEvent(packet(2, .button(.left, .down)), from: "phone", now: 0.03).isEmpty)
        XCTAssertTrue(c.receiveEvent(packet(1, .button(.left, .up)), from: "phone", now: 0.04).isEmpty)
        XCTAssertEqual(c.heldButtons, [.left])
        XCTAssertTrue(c.receiveEvent(packet(3, .button(.left, .up)), from: "phone", now: 0.05).contains(.button(.left, .up)))
        XCTAssertTrue(c.heldButtons.isEmpty)
    }
    func testPauseBackgroundAndReleaseAllReleaseBothButtons() {
        for command in [ControlCommand.pause, .disconnect, .releaseAll, .heartbeatPaused] {
            var c = InputCoordinator(); _ = c.setControlEnabled(true); active(in: &c)
            _ = down(&c); _ = down(&c, button: .right, sequence: 3)
            let actions = c.receiveEvent(packet(4, .control(command)), from: "phone", now: 0.1)
            XCTAssertTrue(actions.contains(.button(.left, .up)))
            XCTAssertTrue(actions.contains(.button(.right, .up)))
            XCTAssertTrue(c.heldButtons.isEmpty)
        }
    }
    func testHeartbeatKeepsPauseOnline() {
        var c = InputCoordinator(); _ = c.setControlEnabled(true); active(in: &c)
        _ = c.receiveEvent(packet(2, .control(.pause)), from: "phone", now: 0.1)
        _ = c.receiveEvent(packet(3, .control(.heartbeatPaused)), from: "phone", now: 1)
        _ = c.expire(now: 2)
        XCTAssertTrue(c.selected?.online == true)
        XCTAssertFalse(c.selected?.remoteActive == true)
    }
    func testTimeoutReleasesAndStaleHeartbeatCannotRearm() {
        var c = InputCoordinator(); _ = c.setControlEnabled(true); active(in: &c); _ = down(&c)
        XCTAssertTrue(c.expire(now: 2).contains(.button(.left, .up)))
        XCTAssertFalse(c.eventSessionReady(packet(3, .control(.heartbeatActive)), from: "phone", now: 2))
        XCTAssertTrue(c.receiveEvent(packet(3, .control(.heartbeatActive)), from: "phone", now: 2).isEmpty)
        XCTAssertTrue(c.heldButtons.isEmpty)
    }
    func testMacDisableAndExitReleaseWithoutReplay() {
        var c = InputCoordinator(); _ = c.setControlEnabled(true); active(in: &c); _ = down(&c)
        XCTAssertTrue(c.setControlEnabled(false).contains(.button(.left, .up)))
        _ = c.setControlEnabled(true)
        XCTAssertTrue(c.heldButtons.isEmpty)
        XCTAssertTrue(c.receiveEvent(packet(2, .button(.left, .down)), from: "phone", now: 0.1).isEmpty)
        _ = c.receiveEvent(packet(3, .button(.left, .down)), from: "phone", now: 0.2)
        XCTAssertTrue(c.disconnectAll().contains(.button(.left, .up)))
    }
    func testNewConnectionAndInputSwitchReleaseOldOwner() {
        var c = InputCoordinator(); _ = c.setControlEnabled(true); active(in: &c); _ = down(&c)
        let actions = c.receiveEvent(packet(0, .control(.hello)), from: "second", now: 0.3)
        XCTAssertTrue(actions.contains(.button(.left, .up)))
        XCTAssertEqual(c.selectedID, "second")
        _ = c.select("phone")
        _ = c.receiveEvent(packet(0, .control(.hello)), from: "third", now: 0.4)
        XCTAssertEqual(c.selectedID, "phone")
        _ = c.select(nil); XCTAssertEqual(c.selectedID, "third")
    }
    func testReconnectHelloStartsPausedAndDoesNotReplayHeldButton() {
        var c = InputCoordinator(); _ = c.setControlEnabled(true); active(in: &c); _ = down(&c)
        let actions = c.receiveEvent(packet(0, .control(.hello), time: 100), from: "phone", now: 0.3)
        XCTAssertTrue(actions.contains(.button(.left, .up)))
        XCTAssertFalse(c.selected?.remoteActive == true)
        XCTAssertFalse(c.receiveEvent(packet(1, .button(.left, .down)), from: "phone", now: 0.4).contains(.button(.left, .down)))
        XCTAssertTrue(c.heldButtons.isEmpty)
    }
    func testScrollAndRecenterRequireSelectedOwner() {
        var c = InputCoordinator(); _ = c.setControlEnabled(true); active(in: &c)
        XCTAssertTrue(c.receiveEvent(packet(2, .scroll(-120)), from: "phone", now: 0.1).contains(.scroll(-120)))
        _ = c.receiveEvent(packet(3, .button(.left, .down)), from: "phone", now: 0.2)
        let actions = c.receiveEvent(packet(4, .control(.recenter)), from: "phone", now: 0.3)
        XCTAssertTrue(actions.contains(.button(.left, .up))); XCTAssertEqual(actions.last, .recenter)
    }
    func testHorizontalScrollObeysPauseControlAndSourceOwnership() {
        var c = InputCoordinator(); _ = c.setControlEnabled(true); active(in: &c)
        XCTAssertTrue(c.receiveEvent(packet(2, .scroll(0, horizontal: -120)), from: "phone", now: 0.1).contains(.scroll(0, horizontal: -120)))
        XCTAssertTrue(c.receiveEvent(packet(3, .scroll(-80, horizontal: 160)), from: "phone", now: 0.2).contains(.scroll(-80, horizontal: 160)))
        _ = c.receiveEvent(packet(4, .control(.pause)), from: "phone", now: 0.3)
        XCTAssertFalse(c.receiveEvent(packet(5, .scroll(0, horizontal: 120)), from: "phone", now: 0.4).contains(.scroll(0, horizontal: 120)))
        _ = c.receiveEvent(packet(6, .control(.resume)), from: "phone", now: 0.5)
        _ = c.setControlEnabled(false)
        XCTAssertFalse(c.receiveEvent(packet(7, .scroll(0, horizontal: 120)), from: "phone", now: 0.6).contains(.scroll(0, horizontal: 120)))
        _ = c.setControlEnabled(true); active("second", in: &c, now: 0.7)
        XCTAssertFalse(c.receiveEvent(packet(8, .scroll(0, horizontal: 120)), from: "phone", now: 0.8).contains(.scroll(0, horizontal: 120)))
    }
    func testMotionAndEventCountersAreIndependentAndLegacyWatchStillWorks() {
        var c = InputCoordinator(); _ = c.setControlEnabled(true); active(in: &c)
        let motion = MotionPacket(sequence: 0, timeMillis: 0, yawDegrees: 1, pitchDegrees: 1)
        XCTAssertTrue(c.receiveMotion(motion, from: "phone", now: 0.1).allowed)
        _ = c.receiveEvent(packet(2, .control(.heartbeatActive)), from: "phone", now: 0.2)
        XCTAssertEqual(c.selected?.motionLoss.received, 1); XCTAssertEqual(c.selected?.motionLoss.lost, 0)
        XCTAssertEqual(c.selected?.eventLoss.received, 3); XCTAssertEqual(c.selected?.eventLoss.lost, 0)
        XCTAssertTrue(c.receiveMotion(motion, from: "watch", now: 0.3).allowed)
        XCTAssertEqual(c.selectedID, "watch"); XCTAssertFalse(c.selected?.eventCapable == true)
    }
    func testDuplicateEventsDoNotExtendLeaseAndSequenceWrapIsAccepted() {
        var c = InputCoordinator(); _ = c.setControlEnabled(true); active(in: &c)
        _ = down(&c)
        _ = c.receiveEvent(packet(2, .button(.left, .down)), from: "phone", now: 1.4)
        XCTAssertTrue(c.expire(now: 1.6).contains(.button(.left, .up)))
        var wrap = InputCoordinator(); _ = wrap.setControlEnabled(true)
        _ = wrap.receiveEvent(packet(65_535, .control(.hello)), from: "phone", now: 0)
        _ = wrap.receiveEvent(packet(0, .control(.resume)), from: "phone", now: 0.1)
        XCTAssertTrue(wrap.receiveEvent(packet(1, .button(.left, .down)), from: "phone", now: 0.2).contains(.button(.left, .down)))
    }
    func testReceiverSettingsRoundTripAndInvalidSensitivityFallback() {
        let name = "WatchMouseTests.\(UUID())"
        let defaults = UserDefaults(suiteName: name)!
        defer { defaults.removePersistentDomain(forName: name) }
        let settings = ReceiverSettings(controlEnabled: true, sensitivity: 0.5)
        settings.save(to: defaults); XCTAssertEqual(ReceiverSettings.load(from: defaults), settings)
        defaults.set(-1, forKey: "sensitivity")
        XCTAssertEqual(ReceiverSettings.load(from: defaults).sensitivity, 1)
    }
}
