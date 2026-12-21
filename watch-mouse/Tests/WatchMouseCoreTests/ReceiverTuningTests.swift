import Foundation
import XCTest
@testable import WatchMouseCore

final class ReceiverTuningTests: XCTestCase {
    private func withDefaults(_ body: (UserDefaults) -> Void) {
        let name = "WatchMouseTuningTests.\(UUID())"
        // 每项测试使用独立域，避免读写用户设置。
        let isolated = UserDefaults(suiteName: name)!
        defer { isolated.removePersistentDomain(forName: name) }
        body(isolated)
    }
    private func packet(_ time: UInt32, angle: Float = 1) -> MotionPacket {
        MotionPacket(sequence: 0, timeMillis: time, yawDegrees: angle, pitchDegrees: angle)
    }
    func testOldSettingsMigrateWithLegacyCurveAndEnabledDragPrecision() {
        withDefaults { defaults in
            defaults.set(true, forKey: "controlEnabled"); defaults.set(0.5, forKey: "sensitivity")
            let s = ReceiverSettings.load(from: defaults)
            XCTAssertTrue(s.controlEnabled); XCTAssertEqual(s.sensitivity, 0.5)
            XCTAssertEqual(s.deadzone, 2); XCTAssertTrue(s.accelerationEnabled)
            XCTAssertEqual(s.accelerationStrength, 1); XCTAssertTrue(s.dragPrecisionEnabled)
            XCTAssertFalse(s.invertX); XCTAssertFalse(s.invertY); XCTAssertFalse(s.invertScroll)
            XCTAssertEqual(s.scrollSpeed, 1)
        }
    }
    func testAllSettingsRoundTripIncludingExplicitFalse() {
        withDefaults { defaults in
            var s = ReceiverSettings(controlEnabled: true, sensitivity: 0.75)
            s.invertX = true; s.invertY = true; s.deadzone = 0.5; s.scrollSpeed = 0.25; s.invertScroll = true
            s.accelerationEnabled = false; s.accelerationStrength = 1.5; s.dragPrecisionEnabled = false
            s.save(to: defaults); XCTAssertEqual(ReceiverSettings.load(from: defaults), s)
        }
    }
    func testInvalidChoicesFallBackAndZeroDeadzoneIsValid() {
        withDefaults { defaults in
            defaults.set(-1, forKey: "sensitivity"); defaults.set(-2, forKey: "deadzone")
            defaults.set(0, forKey: "scrollSpeed"); defaults.set(99, forKey: "accelerationStrength")
            let s = ReceiverSettings.load(from: defaults)
            XCTAssertEqual(s.sensitivity, 1); XCTAssertEqual(s.deadzone, 2)
            XCTAssertEqual(s.scrollSpeed, 1); XCTAssertEqual(s.accelerationStrength, 1)
            defaults.set(0, forKey: "deadzone"); XCTAssertEqual(ReceiverSettings.load(from: defaults).deadzone, 0)
        }
    }
    func testChangesApplyOnNextPacketWithoutResettingClock() {
        var s = ReceiverSettings(sensitivity: 0.5), mapper = PointerMapper()
        s.accelerationEnabled = false; s.deadzone = 0; s.configure(&mapper)
        _ = mapper.update(packet(0)); XCTAssertEqual(mapper.update(packet(20)), PointerDelta(dx: 7, dy: -7))
        s.invertX = true; s.invertY = true; s.sensitivity = 1; s.configure(&mapper)
        XCTAssertEqual(mapper.update(packet(40)), PointerDelta(dx: -14, dy: 14))
        s.deadzone = 60; s.configure(&mapper); XCTAssertEqual(mapper.update(packet(60)), .zero)
    }
    func testStandardAccelerationExactlyPreservesOriginalFormula() {
        var mapper = PointerMapper(); _ = mapper.update(packet(0))
        let speed: Double = 50
        let gain: Double = 14 + 28 * (speed / 120)
        let expected: Double = (speed - 2) * 0.02 * gain
        XCTAssertEqual(mapper.update(packet(20)).dx, expected, accuracy: 1e-10)
    }
    func testAccelerationOffKeepsSameGainAtDifferentSpeeds() {
        var slow = PointerMapper(), fast = PointerMapper()
        slow.deadzone = 0; fast.deadzone = 0; slow.accelerationEnabled = false; fast.accelerationEnabled = false
        _ = slow.update(packet(0)); _ = fast.update(packet(0))
        XCTAssertEqual(slow.update(packet(100)).dx, 14, accuracy: 1e-10)
        XCTAssertEqual(fast.update(packet(10)).dx, 14, accuracy: 1e-10)
    }
    func testStrengthScalesExistingBlendAndClampsAtFastSpeed() {
        var values: [Double] = []
        for strength in ReceiverSettings.accelerationStrengths {
            var mapper = PointerMapper(); mapper.deadzone = 0; mapper.accelerationStrength = strength
            _ = mapper.update(packet(0)); values.append(mapper.update(packet(20, angle: 4)).dx)
        }
        XCTAssertEqual(values, [112, 168, 224]) // 4 度 × [28, 42, 56]。
    }
    func testDragPrecisionOnlyScalesLeftHeldAndRestoresAfterRelease() {
        var s = ReceiverSettings(sensitivity: 0.5)
        let delta = PointerDelta(dx: 10, dy: -6), half = PointerDelta(dx: 5, dy: -3)
        XCTAssertEqual(s.adjustForDrag(delta, held: [.left]), half)
        XCTAssertEqual(s.adjustForDrag(delta, held: [.left, .right]), half)
        XCTAssertEqual(s.adjustForDrag(delta, held: [.right]), delta)
        XCTAssertEqual(s.adjustForDrag(delta, held: []), delta); XCTAssertEqual(s.sensitivity, 0.5)
        s.dragPrecisionEnabled = false; XCTAssertEqual(s.adjustForDrag(delta, held: [.left]), delta)
    }
}

final class ScrollMapperTests: XCTestCase {
    func testSpeedAndInversionApplyToBothAxes() {
        var mapper = ScrollMapper()
        XCTAssertEqual(mapper.update(vertical: -120, horizontal: 90, speed: 2, inverted: false), ScrollDelta(vertical: -240, horizontal: 180))
        XCTAssertEqual(mapper.update(vertical: -120, horizontal: 90, speed: 2, inverted: true), ScrollDelta(vertical: 240, horizontal: -180))
    }
    func testFractionalScrollIsConservedIndependentlyForBothAxes() {
        var mapper = ScrollMapper(); var vertical: Int32 = 0, horizontal: Int32 = 0
        for _ in 0..<100 {
            let delta = mapper.update(vertical: 1, horizontal: -3, speed: 0.25, inverted: false)
            vertical += delta.vertical; horizontal += delta.horizontal
        }
        XCTAssertEqual(vertical, 25); XCTAssertEqual(horizontal, -75)
    }
    func testResetPreventsOldRemainderLeakingToNewDirectionOrSession() {
        var mapper = ScrollMapper()
        _ = mapper.update(vertical: 1, horizontal: 1, speed: 0.75, inverted: false); mapper.reset()
        XCTAssertEqual(mapper.update(vertical: 1, horizontal: 1, speed: 0.25, inverted: true), ScrollDelta(vertical: 0, horizontal: 0))
    }
    func testExtremeValuesSaturateAndDoNotPoisonNextScroll() {
        var mapper = ScrollMapper()
        XCTAssertEqual(mapper.update(vertical: .min, horizontal: .max, speed: 3, inverted: true), ScrollDelta(vertical: .max, horizontal: .min))
        XCTAssertEqual(mapper.update(vertical: 1, horizontal: -1, speed: 1, inverted: false), ScrollDelta(vertical: 1, horizontal: -1))
    }
    func testInvalidSpeedProducesNoEvents() {
        var mapper = ScrollMapper()
        for speed in [0.0, -1, .infinity, .nan] {
            XCTAssertEqual(mapper.update(vertical: 1, horizontal: 1, speed: speed, inverted: false), ScrollDelta(vertical: 0, horizontal: 0))
        }
    }
}
