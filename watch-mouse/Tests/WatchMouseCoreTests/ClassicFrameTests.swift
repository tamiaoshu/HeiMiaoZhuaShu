import Foundation
import XCTest
@testable import WatchMouseCore
final class ClassicFrameTests:XCTestCase {
    func hex(_ s:String)->Data{let chars=Array(s);return Data(stride(from:0,to:chars.count,by:2).map{UInt8(String(chars[$0..<$0+2]),radix:16)!})}
    func vectors()throws->[[String]]{let u=try XCTUnwrap(Bundle.module.url(forResource:"classic-vectors",withExtension:"tsv",subdirectory:"Fixtures"));return try String(contentsOf:u).split(separator:"\n").filter{!$0.hasPrefix("#")}.map{$0.split(separator:"\t").map(String.init)}}
    func testHelloNegotiatesWithoutChangingLegacyAcks() {
        var hello = EventPacket(sequence: 0, timeMillis: 1, message: .control(.hello))
        XCTAssertEqual(ClassicWire.reply(to: hello, result: 0), 0)
        hello.sequence = 0x5753
        XCTAssertEqual(ClassicWire.reply(to: hello, result: 0), 0x40)
        XCTAssertEqual(ClassicWire.reply(to: hello, result: 1), 1)
        var inputs = InputCoordinator()
        _ = inputs.receiveEvent(hello, from: "phone", now: 0)
        let start = EventPacket(sequence: 0x5754, timeMillis: 2, message: .voice(VoiceFrame(payload: Data([0]))!))
        XCTAssertTrue(inputs.acceptsVoiceEvent(start, from: "phone", now: 0.1))
        hello.message = .control(.pause)
        XCTAssertEqual(ClassicWire.reply(to: hello, result: 0), 0)
        XCTAssertTrue(ClassicFrame(kind: 4, payload: Data(count: 32)).valid)
        XCTAssertFalse(ClassicFrame(kind: 4, payload: Data(count: 31)).valid)
    }
    func testChatHintPrecedesUnchangedAckOnlyForSuccessfulVoiceStart() throws {
        for op: UInt8 in [0, 6, 1, 8] {
            let voice = try XCTUnwrap(VoiceFrame(payload: Data([op])))
            let packet = EventPacket(sequence: 0xf321, timeMillis: 0, message: .voice(voice))
            for status: UInt8 in [0, 3, 10] {
                for chat in [true, false] {
                    var decoder = ClassicDecoder()
                    let frames = try decoder.feed(ClassicWire.acknowledgment(for: packet, status: status, chat: chat))
                    let ack = ClassicFrame(kind: 3, payload: Data([0x21, 0xf3, status]))
                    let hint = ClassicFrame(kind: 3, payload: Data([0x21, 0x73, 0x44]))
                    let announce = chat && status == 0 && (op == 0 || op == 6)
                    XCTAssertEqual(frames, announce ? [hint, ack] : [ack])
                }
            }
        }
    }
    func testHidTakeoverRequiresCurrentPermissionAndLeavesOldRepliesAlone() {
        var packet = EventPacket(sequence: 0x5751, timeMillis: 1, message: .control(.hello))
        XCTAssertEqual(ClassicWire.reply(to: packet, result: 0, canPoint: true), 0x42)
        XCTAssertEqual(ClassicWire.reply(to: packet, result: 0, canPoint: false), 0x43)
        XCTAssertEqual(ClassicWire.reply(to: packet, result: 1, canPoint: true), 1)
        for command in [ControlCommand.resume, .heartbeatActive, .heartbeatPaused] {
            packet.message = .control(command)
            XCTAssertEqual(ClassicWire.reply(to: packet, result: 0, hid: true, canPoint: false), 0x43)
            XCTAssertEqual(ClassicWire.reply(to: packet, result: 0, hid: true, canPoint: true), 0x42)
            XCTAssertEqual(ClassicWire.reply(to: packet, result: 0, canPoint: true), 0)
        }
        packet.message = .button(.left, .up)
        XCTAssertEqual(ClassicWire.reply(to: packet, result: 0, hid: true, canPoint: true), 0)
        packet.message = .control(.hello)
        packet.sequence = 0x5752
        XCTAssertEqual(ClassicWire.reply(to: packet, result: 0), 0x41)
    }
    func testServerChannelsRotateWithinVerifiedPoolAndSkipLastUsed() {
        for previous in 4...7 {
            let channels = ClassicWire.serverChannels(after: previous)
            XCTAssertEqual(Set(channels), Set(4...7).subtracting([previous]))
            XCTAssertEqual(channels.first, previous == 7 ? 4 : previous + 1)
        }
        for previous in [0, 3, 8, 30, -1, 999] {
            XCTAssertEqual(ClassicWire.serverChannels(after: previous), [4, 5, 6, 7])
        }
    }
    func testSharedByteVectors()throws{for c in try vectors(){let f=ClassicFrame(kind:UInt8(c[1])!,payload:hex(c[2]));XCTAssertEqual(f.encoded(),hex(c[3]));var d=ClassicDecoder();XCTAssertEqual(try d.feed(hex(c[3])),[f])}}
    func testEveryByteAndCoalescedFrames()throws{let data=try vectors().reduce(into:Data()){$0.append(hex($1[3]))};var decoder=ClassicDecoder();var frames=[ClassicFrame]();for b in data{frames+=try decoder.feed(Data([b]))};XCTAssertEqual(frames.map(\.kind),[1,2,3,3]);var coalesced=ClassicDecoder();XCTAssertEqual(try coalesced.feed(data).count,4)}
    func testResetDropsOldPartialFrame()throws{var d=ClassicDecoder();XCTAssertTrue(try d.feed(hex("0a00020103")).isEmpty);d.reset();XCTAssertEqual(try d.feed(hex("0400030a0000")).first?.kind,3)}
    func testInvalidFramesFailClosed(){for s in ["0000","4100","0200ff00","0300030000"]{var d=ClassicDecoder();XCTAssertThrowsError(try d.feed(hex(s)))}}
}
