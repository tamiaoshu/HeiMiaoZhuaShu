import XCTest
@testable import WatchMouseCore

final class ClickCounterTests: XCTestCase {
    private func click(_ c: inout ClickCounter, at time: Double, x: Double = 0, interval: Double = 0.5) -> Int64 {
        let down = c.state(button: .left, phase: .down, now: time, x: x, y: 0, doubleClickInterval: interval)
        XCTAssertEqual(c.state(button: .left, phase: .up, now: time + 0.02, x: x, y: 0, doubleClickInterval: interval), down)
        return down
    }
    func testSingleDoubleAndTripleClicks() {
        var c = ClickCounter()
        XCTAssertEqual(click(&c, at: 0), 1); XCTAssertEqual(click(&c, at: 0.15), 2); XCTAssertEqual(click(&c, at: 0.30), 3)
    }
    func testUsesSuppliedSystemIntervalInsteadOfFixedTimeout() {
        var fast = ClickCounter(); _ = click(&fast, at: 0, interval: 0.1)
        XCTAssertEqual(click(&fast, at: 0.2, interval: 0.1), 1)
        var slow = ClickCounter(); _ = click(&slow, at: 0, interval: 0.8)
        XCTAssertEqual(click(&slow, at: 0.6, interval: 0.8), 2)
    }
    func testPointerDisplacementBreaksClickSequence() {
        var c = ClickCounter(); _ = click(&c, at: 0)
        XCTAssertEqual(click(&c, at: 0.1, x: 10), 1)
        c.moved(x: 100, y: 0); c.moved(x: 10, y: 0)
        XCTAssertEqual(click(&c, at: 0.2, x: 10), 1)
    }
    func testDragAndLongHoldDoNotSeedNextMultiClick() {
        var c = ClickCounter()
        XCTAssertEqual(c.state(button: .left, phase: .down, now: 0, x: 0, y: 0, doubleClickInterval: 0.5), 1)
        c.moved(x: 20, y: 0)
        XCTAssertEqual(c.state(button: .left, phase: .up, now: 0.1, x: 20, y: 0, doubleClickInterval: 0.5), 1)
        XCTAssertEqual(click(&c, at: 0.2, x: 20), 1)
        c.reset()
        _ = c.state(button: .left, phase: .down, now: 1, x: 0, y: 0, doubleClickInterval: 0.5)
        _ = c.state(button: .left, phase: .up, now: 2, x: 0, y: 0, doubleClickInterval: 0.5)
        XCTAssertEqual(click(&c, at: 2.1), 1)
    }
    func testRightButtonAlwaysStaysSingleAndDoesNotReleaseHeldLeft() {
        var c = ClickCounter()
        _ = c.state(button: .left, phase: .down, now: 0, x: 0, y: 0, doubleClickInterval: 0.5)
        for time in [0.01, 0.03] {
            XCTAssertEqual(c.state(button: .right, phase: .down, now: time, x: 0, y: 0, doubleClickInterval: 0.5), 1)
            XCTAssertEqual(c.state(button: .right, phase: .up, now: time + 0.01, x: 0, y: 0, doubleClickInterval: 0.5), 1)
        }
        XCTAssertEqual(c.state(button: .left, phase: .up, now: 0.1, x: 0, y: 0, doubleClickInterval: 0.5), 1)
        XCTAssertEqual(click(&c, at: 0.2), 2)
    }
    func testSafetyResetAndBackwardsClockStartNewSequence() {
        var c = ClickCounter(); _ = click(&c, at: 1)
        XCTAssertEqual(click(&c, at: 0), 1)
        c.reset(); XCTAssertEqual(click(&c, at: 0.1), 1)
    }
}
