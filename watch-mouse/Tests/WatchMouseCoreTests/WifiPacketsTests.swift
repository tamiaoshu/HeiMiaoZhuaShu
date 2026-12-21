import Foundation
import XCTest
@testable import WatchMouseCore

final class WifiPacketsTests: XCTestCase {
    private let secret = Data((0..<32).map(UInt8.init))
    private func hex(_ s: String) -> Data {
        let bytes = Array(s)
        return Data(stride(from: 0, to: bytes.count, by: 2).map { UInt8(String(bytes[$0...$0+1]), radix: 16)! })
    }
    func testAuthenticatedButtonAndDuplicateAck() throws {
        var session = try XCTUnwrap(WifiPackets(secret: secret))
        let data = hex("000000010000000000000001a916c5cbcedde3dbea361ec38ac3f3dd6aed8693d65a99af7660ed")
        var changed = data
        changed[11] = 99
        XCTAssertNil(session.open(changed))
        let body = try XCTUnwrap(session.open(data))
        XCTAssertEqual(body, hex("0201010500030000000101"))
        XCTAssertEqual(EventPacket(data: try XCTUnwrap(WifiPackets.frame(body)).payload)?.message, .button(.left, .down))
        let ack = hex("03050000")
        session.rememberAck(ack)
        XCTAssertEqual(session.seal(ack), hex("000000020000000000000001bdfd3fed6975d1d5bd0ac1a65cfd6a688301ca97"))
        XCTAssertNil(session.open(data))
        XCTAssertNil(session.cachedAck(for: changed))
        XCTAssertEqual(session.cachedAck(for: data), ack)
        XCTAssertEqual(session.open(hex("000000010000000000000002d06c25e3697a55ec661678726e87eff655")), Data([0]))
        XCTAssertNil(session.cachedAck(for: data))
        XCTAssertNil(session.open(data))
        var different = try XCTUnwrap(WifiPackets(secret: Data(count: 32)))
        XCTAssertNil(different.open(data))
    }

    func testOnlyMouseFramesOnLan() {
        XCTAssertNil(WifiPackets.frame(hex("02010705000300000008")))
        XCTAssertNil(WifiPackets.frame(hex("0201030a00f203000006")))
        XCTAssertNil(WifiPackets.frame(hex("0201030a00f203000007")))
        XCTAssertNil(WifiPackets.frame(hex("01013412785634120000c07f000000c0")))
        XCTAssertNotNil(WifiPackets.frame(hex("01013412785634120000803f000000c0")))
        XCTAssertNotNil(WifiPackets.frame(hex("0201040500030000000000803f000000c0")))
    }

    func testAssistOnlyForRepeatedStallsAndStopsWhenStable() {
        var monitor = WifiGapMonitor()
        XCTAssertFalse(monitor.record(at: 0))
        XCTAssertFalse(monitor.record(at: 0.5))
        XCTAssertFalse(monitor.record(at: 0.6))
        XCTAssertFalse(monitor.record(at: 0.61))
        XCTAssertTrue(monitor.record(at: 0.71))
        XCTAssertFalse(monitor.record(at: 0.72))
        XCTAssertTrue(monitor.assisting)
        XCTAssertFalse(monitor.record(at: 8))
        XCTAssertFalse(monitor.assisting)
        XCTAssertFalse(ClassicFrame(kind: ClassicWire.wifiCopy, payload: Data(count: 46)).valid)
        XCTAssertTrue(ClassicFrame(kind: ClassicWire.wifiCopy, payload: Data(count: 44)).valid)
    }

    func testWiFiOfferRequiresNewHandshake() throws {
        let request = EventPacket(sequence: 0x5752, timeMillis: 123, message: .control(.hello))
        XCTAssertEqual(ClassicWire.reply(to: request, result: 0), 0x41)
        XCTAssertEqual(ClassicWire.reply(to: request, result: 1), 1)
        let offer = ClassicFrame(kind: ClassicWire.wifi, payload: Data(count: 38))
        var decoder = ClassicDecoder()
        XCTAssertEqual(try decoder.feed(offer.encoded()), [offer])
        XCTAssertFalse(ClassicFrame(kind: ClassicWire.wifi, payload: Data(count: 37)).valid)
        XCTAssertTrue(ClassicFrame(kind: ClassicWire.wifiClose, payload: Data()).valid)
    }
}
