#if os(macOS)
import Foundation
import IOBluetooth
import XCTest
@testable import WatchMouseCore

final class ClassicServiceChannelTests: XCTestCase {
    private func record(channel: Int, protocolID: UInt16 = 3) -> IOBluetoothSDPServiceRecord {
        let parameter: [String: Any] = ["DataElementType": 1, "DataElementSize": 1, "DataElementValue": channel]
        let protocols: NSArray = [[IOBluetoothSDPUUID(uuid16: 0x100)!], [IOBluetoothSDPUUID(uuid16: protocolID)!, parameter]]
        let element = IOBluetoothSDPDataElement(elementValue: protocols)!
        return IOBluetoothSDPServiceRecord(serviceDictionary: [NSNumber(value: 4): element], device: nil)!
    }
    func testEveryChannelIncludingThreeMatchesPublishedDescriptor() {
        for channel in 1...30 {
            XCTAssertEqual(ClassicWire.serverChannel(in: record(channel: channel)), UInt8(channel), "channel=\(channel)")
        }
    }
    func testInvalidChannelOrMissingRfcommFailsClosed() {
        for channel in [0, 31, 255] { XCTAssertNil(ClassicWire.serverChannel(in: record(channel: channel))) }
        XCTAssertNil(ClassicWire.serverChannel(in: record(channel: 1, protocolID: 0x100)))
        XCTAssertNil(ClassicWire.serverChannel(in: IOBluetoothSDPServiceRecord(serviceDictionary: [:], device: nil)!))
    }
}
#endif
