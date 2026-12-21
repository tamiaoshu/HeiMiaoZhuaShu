import XCTest
@testable import WatchMouseCore
final class ClassicSafetyTests:XCTestCase {
    func prepared()->InputCoordinator{
        var c=InputCoordinator();_ = c.receiveMotion(MotionPacket(sequence:0,timeMillis:0,yawDegrees:0,pitchDegrees:0),from:"watch",now:0)
        _ = c.setControlEnabled(true)
        for p in [EventPacket(sequence:0,timeMillis:1,message:.control(.hello)),EventPacket(sequence:1,timeMillis:2,message:.control(.resume)),EventPacket(sequence:2,timeMillis:3,message:.button(.left,.down))]{_ = c.receiveEvent(p,from:"phone",now:0.1)}
        return c
    }
    func testClosingSelectedSocketReleasesOnlyItsKeys(){var c=prepared();let a=c.disconnectSource("phone");XCTAssertTrue(a.contains(.button(.left,.up)));XCTAssertTrue(c.heldButtons.isEmpty);XCTAssertEqual(c.sources["watch"]?.online,true);XCTAssertEqual(c.sources["phone"]?.online,false)}
    func testClosingUnselectedOrUnknownSocketDoesNotReleaseSelectedSource(){var c=prepared();XCTAssertTrue(c.disconnectSource("watch").isEmpty);XCTAssertTrue(c.heldButtons.contains(.left));XCTAssertEqual(c.sources["phone"]?.online,true);XCTAssertTrue(c.disconnectSource("missing").isEmpty);XCTAssertTrue(c.heldButtons.contains(.left))}
}
