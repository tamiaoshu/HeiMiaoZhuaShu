import XCTest
@testable import WatchMouseCore

final class ConnectionMonitorTests: XCTestCase {
    private func hello(_ millis: UInt32 = 0) -> EventPacket {
        EventPacket(sequence: 0, timeMillis: millis, message: .control(.hello))
    }
    func testFirstConnectionIsSeparateFromReconnection() {
        var inputs = InputCoordinator(), monitor = ConnectionMonitor(startedAt: 10)
        _ = inputs.receiveEvent(hello(), from: "phone", now: 12)
        let changes = monitor.update(sources: inputs.sources, now: 12)
        XCTAssertEqual(changes.count, 1); XCTAssertEqual(changes[0].kind, .connected)
        XCTAssertEqual(changes[0].elapsedMillis, 2000); XCTAssertNil(monitor.lastReconnectMillis["phone"])
        XCTAssertTrue(monitor.update(sources: inputs.sources, now: 12.1).isEmpty)
    }
    func testTimeoutAndNextHelloMeasureObservedDowntime() {
        var inputs = InputCoordinator(), monitor = ConnectionMonitor(startedAt: 0)
        _ = inputs.receiveEvent(hello(), from: "phone", now: 0); _ = monitor.update(sources: inputs.sources, now: 0)
        _ = inputs.expire(now: 2)
        XCTAssertEqual(monitor.update(sources: inputs.sources, now: 2).first?.kind, .disconnected)
        _ = inputs.receiveEvent(hello(1000), from: "phone", now: 2.75)
        let event = monitor.update(sources: inputs.sources, now: 2.75).first
        XCTAssertEqual(event?.kind, .reconnected); XCTAssertEqual(event?.elapsedMillis, 750)
        XCTAssertEqual(monitor.lastReconnectMillis["phone"], 750)
    }
    func testQuickNewSessionWithoutOfflineStartHasUnknownDuration() {
        var inputs = InputCoordinator(), monitor = ConnectionMonitor(startedAt: 0)
        _ = inputs.receiveEvent(hello(), from: "phone", now: 0); _ = monitor.update(sources: inputs.sources, now: 0)
        _ = inputs.receiveEvent(hello(100), from: "phone", now: 0.5)
        let event = monitor.update(sources: inputs.sources, now: 0.5).first
        XCTAssertEqual(event?.kind, .sessionRestarted); XCTAssertNil(event?.elapsedMillis)
        XCTAssertNil(monitor.lastReconnectMillis["phone"])
    }
    func testHeartbeatsAndSourceSelectionDoNotCreateFakeConnections() {
        var inputs = InputCoordinator(), monitor = ConnectionMonitor(startedAt: 0)
        _ = inputs.receiveEvent(hello(), from: "phone", now: 0); _ = monitor.update(sources: inputs.sources, now: 0)
        _ = inputs.receiveEvent(EventPacket(sequence: 1, timeMillis: 1, message: .control(.heartbeatPaused)), from: "phone", now: 0.5)
        _ = inputs.select("phone"); XCTAssertTrue(monitor.update(sources: inputs.sources, now: 0.5).isEmpty)
    }
    func testSourcesKeepIndependentConnectionTimers() {
        var inputs = InputCoordinator(), monitor = ConnectionMonitor(startedAt: 0)
        _ = inputs.receiveEvent(hello(), from: "one", now: 0)
        _ = inputs.receiveEvent(hello(), from: "two", now: 0.2)
        XCTAssertEqual(monitor.update(sources: inputs.sources, now: 0.2).count, 2)
        _ = inputs.expire(now: 1.6)
        XCTAssertEqual(monitor.update(sources: inputs.sources, now: 1.6).map(\.source), ["one"])
        _ = inputs.receiveEvent(hello(100), from: "one", now: 1.7)
        XCTAssertEqual(monitor.update(sources: inputs.sources, now: 1.7).first?.elapsedMillis, 100)
        XCTAssertEqual(monitor.lastReconnectMillis["one"], 100); XCTAssertNil(monitor.lastReconnectMillis["two"])
    }
}
