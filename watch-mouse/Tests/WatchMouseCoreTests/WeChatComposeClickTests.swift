import XCTest
@testable import WatchMouseCore

final class WeChatComposeClickTests: XCTestCase {
    private let frame = CGRect(x: 1862, y: 133, width: 1116, height: 835)
    private func click(_ x: CGFloat, _ y: CGFloat, window: Int = 21, source: String = "phone", time: Double = 1) -> WeChatComposeClick {
        WeChatComposeClick(source: source, number: window, point: CGPoint(x: x, y: y), time: time)
    }
    func testPhoneTapWithoutCursorOnSecondScreen() {
        let press = click(2557.75, 832.93)
        XCTAssertTrue(press.matches(release: click(2559, 834, time: 1.08), in: frame))
        let left = CGRect(x: -1116, y: -140, width: 1116, height: 835)
        XCTAssertTrue(click(-416, 570).matches(release: click(-416, 570), in: left))
    }
    func testNoRetargetingOrDrag() {
        let press = click(2558, 833)
        for up in [click(2558, 833, window: 22), click(2558, 833, source: "other"),
                   click(2558, 833, time: 3), click(2558, 833, time: 0.9), click(2600, 850)] {
            XCTAssertFalse(press.matches(release: up, in: frame))
        }
    }
    func testConversationListMessageHistoryAndSendButtonAreExcluded() {
        for tap in [click(2020, 833), click(2558, 624), click(2910, 945), click(2976, 850)] {
            XCTAssertFalse(tap.matches(release: tap, in: frame))
        }
    }
}
