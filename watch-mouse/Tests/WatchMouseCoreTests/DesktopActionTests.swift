import XCTest
import AppKit
@testable import WatchMouseCore

final class DesktopActionTests: XCTestCase {
    func testDockFailureFallsBackOnceAndFutureCallsUseShortcut() {
        var routing = DockActionRouting(resolved: true), dockCalls = 0, shortcuts = 0, logs = 0
        for _ in 0..<2 {
            XCTAssertTrue(routing.execute(.missionControl, dock: { dockCalls += 1; return false }, shortcut: { shortcuts += 1; return true }, fallback: { logs += 1 }))
        }
        XCTAssertEqual(dockCalls, 1); XCTAssertEqual(shortcuts, 2); XCTAssertEqual(logs, 1)
        XCTAssertFalse(routing.usesDock(.missionControl)); XCTAssertTrue(routing.usesDock(.appWindows))
    }
    func testDockSuccessDoesNotInjectShortcut() {
        var routing = DockActionRouting(resolved: true)
        XCTAssertTrue(routing.execute(.appWindows, dock: { true }, shortcut: { XCTFail("不应注入快捷键"); return false }, fallback: { XCTFail("不应回退") }))
        XCTAssertTrue(routing.usesDock(.appWindows))
    }
    func testMissingDockSymbolUsesFallbackAndReportsFailureIfUnavailable() {
        var routing = DockActionRouting(resolved: false)
        XCTAssertFalse(routing.usesDock(.missionControl))
        XCTAssertFalse(routing.execute(.missionControl, dock: { XCTFail("不能调用不存在的符号"); return true }, shortcut: { false }, fallback: {}))
    }
    func testShortcutUsesActualKeyCodeAndModifiersAndFailsClosed() {
        let changed = ShortcutAvailability(enabled: true, keyCode: 42, flags: 1_179_648)
        XCTAssertEqual(changed.binding, SystemShortcut(keyCode: 42, flags: 1_179_648))
        XCTAssertNil(ShortcutAvailability(enabled: false, keyCode: 123, flags: 262_144).binding)
        XCTAssertNil(ShortcutAvailability(enabled: nil, keyCode: nil, flags: nil).binding)
        XCTAssertNil(ShortcutAvailability(enabled: true, keyCode: UInt16.max, flags: 0).binding)
    }
    func testNativePinchHasCompleteLifecycleAtCursorWithNoKeyboardModifiers() {
        for action in [DesktopAction.zoomIn, .zoomOut] {
            let point = CGPoint(x: 400, y: 250)
            let events = NativeMagnification.events(for: action, at: point)!
            XCTAssertEqual(events.count, 3)
            let decoded = events.map { NSEvent(cgEvent: $0)! }
            XCTAssertEqual(decoded.map(\.type), [.magnify, .magnify, .magnify])
            XCTAssertEqual(decoded.map(\.phase), [.began, .changed, .ended])
            XCTAssertEqual(decoded[0].magnification, 0)
            XCTAssertEqual(decoded[1].magnification, action == .zoomIn ? 0.1 : -0.1, accuracy: 0.000001)
            XCTAssertEqual(decoded[2].magnification, 0)
            for event in events { XCTAssertEqual(event.location, point); XCTAssertTrue(event.flags.isEmpty) }
        }
    }
    func testNativePinchRejectsOtherActionsAndInvalidLocation() {
        XCTAssertNil(NativeMagnification.events(for: .missionControl, at: .zero))
        XCTAssertNil(NativeMagnification.events(for: .zoomIn, at: CGPoint(x: Double.nan, y: 1)))
    }
    func testUnavailableNativePinchHasMenuReasonAndRuntimeFailureDisablesIt() {
        let unavailable = NativeMagnificationStatus(available: false)
        XCTAssertFalse(unavailable.available); XCTAssertTrue(unavailable.title.contains("不可用"))
        XCTAssertNotNil(unavailable.reason)
        var supported = NativeMagnificationStatus(available: true)
        XCTAssertTrue(supported.available); XCTAssertNil(supported.reason)
        supported.failed()
        XCTAssertFalse(supported.available); XCTAssertTrue(supported.title.contains("回读失败"))
    }
    func testNavigationContextSeparatesVideoPagesBrowserAndOtherApps() {
        XCTAssertEqual(NavigationContext.classify(bundle: "com.google.Chrome", url: "https://www.youtube.com/shorts/abc"), .video)
        XCTAssertEqual(NavigationContext.classify(bundle: "com.google.Chrome", url: "https://www.youtube.com/watch?v=abc"), .browser)
        for url in ["https://www.douyin.com/", "https://www.tiktok.com/@a/video/1", "https://www.bilibili.com/video/BV123"] {
            XCTAssertEqual(NavigationContext.classify(bundle: "com.apple.Safari", url: url), .video)
        }
        XCTAssertEqual(NavigationContext.classify(bundle: "com.apple.Safari", url: "https://notdouyin.com/"), .browser)
        XCTAssertEqual(NavigationContext.classify(bundle: "custom", name: "抖音", url: nil), .video)
        XCTAssertEqual(NavigationContext.classify(bundle: "com.apple.Preview", url: nil), .other)
    }
    func testVideoNavigationOnlyMatchesExplicitNextPreviousControls() {
        XCTAssertTrue(NavigationLabels.matches("Go to next video", previous: false, video: true))
        XCTAssertTrue(NavigationLabels.matches("上一集（快捷键）", previous: true, video: true))
        XCTAssertFalse(NavigationLabels.matches("快进", previous: false, video: true))
        XCTAssertFalse(NavigationLabels.matches("Next page", previous: false, video: true))
        XCTAssertTrue(NavigationLabels.matches("Back", previous: true, video: false))
    }
    func testTwoFingerScrollMetadataSurvivesCodecAndInputSafety() {
        var c = InputCoordinator(); _ = c.setControlEnabled(true)
        _ = c.receiveEvent(EventPacket(sequence: 0, timeMillis: 0, message: .control(.hello)), from: "phone", now: 0)
        _ = c.receiveEvent(EventPacket(sequence: 1, timeMillis: 1, message: .control(.resume)), from: "phone", now: 0.1)
        let packet = EventPacket(sequence: 2, timeMillis: 2, message: .scroll(0, horizontal: 100, twoFinger: true))
        XCTAssertEqual(EventPacket(data: packet.encoded()), packet); XCTAssertFalse(packet.requiresResponse)
        XCTAssertNil(EventPacket(data: packet.encoded().prefix(12)))
        XCTAssertTrue(c.receiveEvent(packet, from: "phone", now: 0.2).contains(.scroll(0, horizontal: 100, twoFinger: true)))
    }
    func testEachGestureSwitchPersistsAndDefaultsToEnabled() {
        let name = "WatchMouseGestureTests.\(UUID())"
        let isolated = UserDefaults(suiteName: name)!
        defer { isolated.removePersistentDomain(forName: name) }
        XCTAssertEqual(ReceiverSettings.load(from: isolated).enabledActions, Set(DesktopAction.allCases))
        var settings = ReceiverSettings(); settings.enabledActions = [.missionControl, .zoomOut]; settings.save(to: isolated)
        XCTAssertEqual(ReceiverSettings.load(from: isolated).enabledActions, settings.enabledActions)
    }
    func testPointerBypassesAngleDeadzoneAndAccelerationButUsesSensitivityAndInversion() {
        var settings = ReceiverSettings(sensitivity: 0.5)
        settings.deadzone = 5; settings.accelerationEnabled = true; settings.accelerationStrength = 1.5
        XCTAssertEqual(settings.mapPointer(x: 10, y: -4), PointerDelta(dx: 5, dy: -2))
        settings.invertX = true; settings.invertY = true
        XCTAssertEqual(settings.mapPointer(x: 10, y: -4), PointerDelta(dx: -5, dy: 2))
        XCTAssertEqual(settings.adjustForDrag(settings.mapPointer(x: 10, y: -4), held: [.left]), PointerDelta(dx: -2.5, dy: 1))
    }
}

final class ExtendedProtocolTests: XCTestCase {
    func testPointerRejectsNonFiniteAndWrongLengthsAndActionRejectsUnknownID() {
        let data = EventPacket(sequence: 0, timeMillis: 0, message: .pointer(1, -1)).encoded()
        for count in [8, 12, 15] { XCTAssertNil(EventPacket(data: data.prefix(count))) }
        XCTAssertNil(EventPacket(data: data + Data([0])))
        var invalid = data; invalid.replaceSubrange(8..<12, with: [0, 0, 192, 127]); XCTAssertNil(EventPacket(data: invalid))
        var action = EventPacket(sequence: 0, timeMillis: 0, message: .action(.zoomIn)).encoded()
        action[8] = 99; XCTAssertNil(EventPacket(data: action))
    }
    func testPointerAndActionsRespectControlPauseAndSourceAndActionReleasesHeldButtons() {
        var c = InputCoordinator(); _ = c.setControlEnabled(true)
        func packet(_ seq: UInt16, _ message: EventMessage) -> EventPacket { EventPacket(sequence: seq, timeMillis: UInt32(seq), message: message) }
        _ = c.receiveEvent(packet(0, .control(.hello)), from: "phone", now: 0)
        XCTAssertFalse(c.receiveEvent(packet(1, .pointer(1, 2)), from: "phone", now: 0.1).contains(.pointer(1, 2)))
        _ = c.receiveEvent(packet(2, .control(.resume)), from: "phone", now: 0.2)
        XCTAssertTrue(c.receiveEvent(packet(3, .pointer(1, 2)), from: "phone", now: 0.3).contains(.pointer(1, 2)))
        _ = c.receiveEvent(packet(4, .button(.left, .down)), from: "phone", now: 0.4)
        let actions = c.receiveEvent(packet(5, .action(.missionControl)), from: "phone", now: 0.5)
        XCTAssertTrue(actions.contains(.button(.left, .up))); XCTAssertEqual(actions.last, .action(.missionControl)); XCTAssertTrue(c.heldButtons.isEmpty)
        _ = c.setControlEnabled(false)
        XCTAssertFalse(c.receiveEvent(packet(6, .action(.zoomIn)), from: "phone", now: 0.6).contains(.action(.zoomIn)))
        _ = c.setControlEnabled(true)
        _ = c.receiveEvent(packet(0, .control(.hello)), from: "other", now: 0.7)
        XCTAssertFalse(c.receiveEvent(packet(7, .pointer(1, 2)), from: "phone", now: 0.8).contains(.pointer(1, 2)))
    }
}
