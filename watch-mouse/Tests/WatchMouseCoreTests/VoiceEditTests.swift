import Foundation
import XCTest
@testable import WatchMouseCore

final class VoiceEditTests: XCTestCase {
    private func hex(_ value: Substring) -> Data {
        let bytes = Array(value)
        return Data(stride(from: 0, to: bytes.count, by: 2).map { UInt8(String(bytes[$0..<$0 + 2]), radix: 16)! })
    }

    private func vectors() throws -> [String: (Data, Data)] {
        let url = try XCTUnwrap(Bundle.module.url(forResource: "voice-vectors", withExtension: "tsv", subdirectory: "Fixtures"))
        return Dictionary(uniqueKeysWithValues: try String(contentsOf: url, encoding: .utf8).split(separator: "\n")
            .filter { !$0.hasPrefix("#") }.map {
                let fields = $0.split(separator: "\t")
                return (String(fields[0]), (hex(fields[1]), hex(fields[2])))
            })
    }

    func testSharedReliableEventAndClassicVectors() throws {
        for (label, pair) in try vectors() {
            let frame = try XCTUnwrap(VoiceFrame(payload: pair.0))
            let packet = EventPacket(sequence: 4660, timeMillis: 305419896, message: .voice(frame))
            XCTAssertEqual(packet.encoded(), pair.1, label)
            XCTAssertEqual(EventPacket(data: pair.1), packet, label)
            XCTAssertTrue(packet.requiresResponse)
            let classic = ClassicFrame(kind: 2, payload: pair.1)
            var decoder = ClassicDecoder()
            XCTAssertEqual(try decoder.feed(classic.encoded()), [classic])
        }
    }

    func testFocusCheckHasNoEditPayload() throws {
        let frame = try XCTUnwrap(VoiceFrame(payload: Data([6])))
        XCTAssertEqual(frame.operation, .checkFocus)
        XCTAssertEqual(frame.payload, Data([6]))
        XCTAssertNil(VoiceFrame(payload: Data([6, 0])))
        var buffer = VoiceEditBuffer()
        XCTAssertThrowsError(try buffer.accept(frame))
        XCTAssertFalse(buffer.hasPartialEdit)
    }

    func testSplitUTF8IsAppliedOnlyAfterLastFragment() throws {
        let data = try vectors()
        let first = try XCTUnwrap(VoiceFrame(payload: data["split-first"]!.0))
        let last = try XCTUnwrap(VoiceFrame(payload: data["split-last"]!.0))
        XCTAssertEqual(data["split-first"]!.1.count, 20)
        var buffer = VoiceEditBuffer()
        XCTAssertThrowsError(try buffer.accept(last))
        XCTAssertNil(try buffer.accept(first))
        XCTAssertTrue(buffer.hasPartialEdit)
        XCTAssertEqual(try buffer.accept(last), VoiceEdit(deletes: 1, insertion: "abcdefgh🚀"))
        XCTAssertFalse(buffer.hasPartialEdit)
    }

    func testMalformedFragmentsAndControlCharactersAreRejected() throws {
        for invalid: [UInt8] in [[], [0, 0], [0x11, 0, 0, 1], [0x18, 1, 0, 1], [0x1c, 1, 16], [0x1c, 0, 0]] {
            XCTAssertNil(VoiceFrame(payload: Data(invalid)))
        }
        for bytes: [UInt8] in [[0xff], [10], [27], [0xe2, 0x80, 0xa8]] {
            var buffer = VoiceEditBuffer()
            XCTAssertThrowsError(try buffer.accept(XCTUnwrap(VoiceFrame(payload: Data([0x1c, 0, 0] + bytes)))))
        }
        let first = try XCTUnwrap(VoiceFrame(payload: Data([0x14, 0, 0, 65])))
        let middle = try XCTUnwrap(VoiceFrame(payload: Data([0x10, 0, 0] + Array(repeating: 65, count: 52))))
        var buffer = VoiceEditBuffer()
        XCTAssertNil(try buffer.accept(first))
        for _ in 0..<78 { XCTAssertNil(try buffer.accept(middle)) }
        XCTAssertThrowsError(try buffer.accept(middle))
        XCTAssertFalse(buffer.hasPartialEdit)
    }

    private func chatFrame(_ bytes: [UInt8], _ text: String = "") throws -> VoiceFrame {
        try XCTUnwrap(VoiceFrame(payload: Data(bytes + text.utf8)))
    }

    func testChatDraftCommitsOnlyFinalTextAndCannotErasePriorSegments() throws {
        var draft = VoiceChatDraft()
        XCTAssertNil(try draft.accept(chatFrame([0x1c, 0, 0], "口述草稿👩‍💻")))
        XCTAssertNil(try draft.accept(chatFrame([0x1c, 3, 0], "定稿")))
        XCTAssertEqual(try draft.accept(chatFrame([1])), "口述定稿")
        XCTAssertEqual(try draft.accept(chatFrame([1])), "")
        XCTAssertThrowsError(try draft.accept(chatFrame([0x1c, 1, 0])))
    }

    func testChatCancelKeysAndIncompleteSend() throws {
        var draft = VoiceChatDraft()
        XCTAssertNil(try draft.accept(chatFrame([0x1c, 0, 0], "撤销")))
        XCTAssertNil(try draft.accept(chatFrame([0x1c, 2, 0])))
        XCTAssertEqual(try draft.accept(chatFrame([2])), "")
        for op: UInt8 in [3, 4, 5, 7, 8, 2] {
            XCTAssertNil(try draft.accept(chatFrame([0x1c, 0, 0], "确认")))
            XCTAssertEqual(try draft.accept(chatFrame([op])), "确认")
        }
        XCTAssertNil(try draft.accept(chatFrame([0x14, 0, 0, 0xe4])))
        XCTAssertThrowsError(try draft.accept(chatFrame([8])))
        XCTAssertThrowsError(try draft.accept(chatFrame([1])))
        XCTAssertNil(try draft.accept(chatFrame([0x18, 0, 0, 0xb8, 0xad])))
        XCTAssertEqual(try draft.accept(chatFrame([2])), "中")
    }

    func testBudgetProtectsExistingAndConfirmedTextAndCountsEmojiAsOne() {
        var budget = VoiceLengthBudget()
        XCTAssertNil(budget.apply(VoiceEdit(deletes: 1, insertion: "no")))
        XCTAssertEqual(budget.apply(VoiceEdit(deletes: 0, insertion: "中👩‍💻"))?.insertedUTF16, 6)
        XCTAssertEqual(budget.count, 2)
        XCTAssertNil(budget.apply(VoiceEdit(deletes: 3, insertion: "")))
        XCTAssertEqual(budget.apply(VoiceEdit(deletes: 1, insertion: "！"))?.deletedUTF16, 5)
        budget.seal()
        XCTAssertEqual(budget.count, 0)
        XCTAssertNil(budget.apply(VoiceEdit(deletes: 1, insertion: "")))
    }

    func testManualEditingAfterSealAndAtStart() throws {
        var budget = VoiceLengthBudget()
        _ = budget.apply(VoiceEdit(deletes: 0, insertion: "之前👩‍💻"))
        budget.seal()
        XCTAssertNil(budget.apply(VoiceEdit(deletes: 1, insertion: "自动纠错")))
        let key = try XCTUnwrap(VoiceManualKey(operation: .backspace, expected: 7, location: 7, length: 0))
        XCTAssertEqual(key.keyCode, 51)
        XCTAssertTrue(key.acceptsMovement(from: 7, to: 2))
        XCTAssertFalse(key.acceptsMovement(from: 7, to: 8))
        XCTAssertEqual(VoiceManualKey(operation: .backspace, expected: 0, location: 0, length: 0), .atStart)
        XCTAssertNil(VoiceManualKey.atStart.keyCode)
        XCTAssertEqual(VoiceManualKey(operation: .right, expected: 0, location: 0, length: 0), .right)
        XCTAssertEqual(VoiceManualKey(operation: .left, expected: 2, location: 2, length: 0), .left)
    }

    func testSelectionAtStartAndValidatedRepeatCounts() throws {
        for (op, key) in [(VoiceFrame.Operation.backspace, VoiceManualKey.deleteSelection), (.left, .collapseLeft), (.right, .collapseRight)] {
            XCTAssertEqual(VoiceManualKey(operation: op, expected: 0, selectedLength: 7, location: 0, length: 7), key)
            XCTAssertTrue(key.acceptsMovement(from: 0, to: op == .right ? 7 : 0, selectedLength: 7))
            XCTAssertNil(VoiceManualKey(operation: op, expected: 0, selectedLength: 7, location: 0, length: 8))
            XCTAssertEqual(VoiceFrame(payload: Data([op.rawValue, 12]))?.repeatCount, 12)
            XCTAssertNil(VoiceFrame(payload: Data([op.rawValue, 13])))
        }
        XCTAssertNil(VoiceFrame(payload: Data([7, 2])))
        XCTAssertNil(VoiceFrame(payload: Data([8, 2])))
    }
    func testManualKeyRejectsChangedCaretSelectionAndInvalidPayloads() throws {
        for op in [VoiceFrame.Operation.backspace, .left, .right] {
            XCTAssertNil(VoiceManualKey(operation: op, expected: nil, location: 4, length: 0))
            XCTAssertNil(VoiceManualKey(operation: op, expected: 5, location: 4, length: 0))
            XCTAssertNil(VoiceManualKey(operation: op, expected: 4, location: 4, length: 2))
            XCTAssertNil(VoiceFrame(payload: Data([op.rawValue, 1])))
            var buffer = VoiceEditBuffer()
            XCTAssertThrowsError(try buffer.accept(XCTUnwrap(VoiceFrame(payload: Data([op.rawValue])))))
        }
        XCTAssertNil(VoiceManualKey(operation: .single, expected: 4, location: 4, length: 0))
    }

    func testOnlySelectedHandshakenSourceCanEditOnceWhileMotionPaused() throws {
        let voice = EventMessage.voice(try XCTUnwrap(VoiceFrame(payload: Data([0]))))
        var inputs = InputCoordinator()
        let hello = EventPacket(sequence: 0, timeMillis: 0, message: .control(.hello))
        let start = EventPacket(sequence: 1, timeMillis: 1, message: voice)
        XCTAssertFalse(inputs.acceptsVoiceEvent(start, from: "phone", now: 0))
        _ = inputs.receiveEvent(hello, from: "phone", now: 0)
        XCTAssertFalse(inputs.selected?.remoteActive ?? true)
        XCTAssertTrue(inputs.acceptsVoiceEvent(start, from: "phone", now: 0.1))
        XCTAssertTrue(inputs.receiveEvent(start, from: "phone", now: 0.1).isEmpty)
        XCTAssertFalse(inputs.acceptsVoiceEvent(start, from: "phone", now: 0.2))
        _ = inputs.receiveEvent(hello, from: "other", now: 0.2)
        let edit = EventPacket(sequence: 2, timeMillis: 2, message: voice)
        XCTAssertFalse(inputs.acceptsVoiceEvent(edit, from: "phone", now: 0.3))
    }
}
