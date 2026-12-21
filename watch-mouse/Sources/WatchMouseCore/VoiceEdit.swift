import Foundation

public struct VoiceFrame: Equatable {
    public static let type: UInt8 = 7
    public static let characteristicUUID = "6E0F6A13-5B1C-4C7E-9B57-3A6C2D8F1A01"
    public static let maximumTextBytes = 4096
    public static let maximumRepeat = 12
    public enum Operation: UInt8 {
        case start = 0, seal = 1, end = 2, backspace = 3, left = 4, right = 5, checkFocus = 6
        case selectAll = 7, send = 8
        case middle = 0x10, first = 0x14, last = 0x18, single = 0x1c
    }
    public let operation: Operation
    public let deletes: Int
    public let repeatCount: Int
    public let bytes: Data

    public init?(payload: Data) {
        let wire = [UInt8](payload)
        guard let code = wire.first, let operation = Operation(rawValue: code) else { return nil }
        self.operation = operation
        if [.backspace, .left, .right].contains(operation), wire.count == 2 {
            guard (2...Self.maximumRepeat).contains(Int(wire[1])) else { return nil }
            repeatCount = Int(wire[1])
        } else { repeatCount = 1 }
        switch operation {
        case .start, .seal, .end, .backspace, .left, .right, .checkFocus, .selectAll, .send:
            guard wire.count == (repeatCount == 1 ? 1 : 2) else { return nil }
            deletes = 0
            bytes = Data()
        default:
            guard (3...(ClassicWire.maximumLength - 9)).contains(wire.count) else { return nil }
            let deletes = Int(wire[1]) | Int(wire[2]) << 8
            guard deletes <= Self.maximumTextBytes,
                  (operation == .first || operation == .single || deletes == 0),
                  (wire.count > 3 || (operation == .single && deletes > 0)) else { return nil }
            self.deletes = deletes
            bytes = Data(wire.dropFirst(3))
        }
    }

    public var payload: Data {
        switch operation {
        case .start, .seal, .end, .backspace, .left, .right, .checkFocus, .selectAll, .send:
            return repeatCount == 1 ? Data([operation.rawValue]) : Data([operation.rawValue, UInt8(repeatCount)])
        default: return Data([operation.rawValue, UInt8(truncatingIfNeeded: deletes), UInt8(deletes >> 8)]) + bytes
        }
    }
}

public struct VoiceEdit: Equatable {
    public let deletes: Int
    public let insertion: String
}

public struct VoiceEditBuffer {
    public enum Invalid: Error { case order, content }
    private var pending: (Int, Data)?
    public var hasPartialEdit: Bool { pending != nil }
    public init() {}

    public mutating func accept(_ frame: VoiceFrame) throws -> VoiceEdit? {
        switch frame.operation {
        case .start, .seal, .end, .backspace, .left, .right, .checkFocus, .selectAll, .send: throw Invalid.order
        case .single:
            guard pending == nil else { throw Invalid.order }
            return try decoded(frame.deletes, frame.bytes)
        case .first:
            guard pending == nil else { throw Invalid.order }
            pending = (frame.deletes, frame.bytes)
            return nil
        case .middle, .last:
            guard var partial = pending else { throw Invalid.order }
            guard partial.1.count + frame.bytes.count <= VoiceFrame.maximumTextBytes else {
                pending = nil; throw Invalid.content
            }
            partial.1.append(frame.bytes)
            if frame.operation == .last {
                pending = nil
                return try decoded(partial.0, partial.1)
            }
            pending = partial
            return nil
        }
    }

    private func decoded(_ deletes: Int, _ bytes: Data) throws -> VoiceEdit {
        guard let text = String(data: bytes, encoding: .utf8),
              !text.unicodeScalars.contains(where: { $0.properties.generalCategory == .control || $0.value == 0x2028 || $0.value == 0x2029 }) else {
            throw Invalid.content
        }
        return VoiceEdit(deletes: deletes, insertion: text)
    }
}

/// 自绘聊天框无法读回插入点。预览修订只修改内存中的本段，在明确的边界投递一次。
public struct VoiceChatDraft {
    private var buffer = VoiceEditBuffer()
    private var text = ""
    public init() {}

    /// nil 表示预览或未完分片，非 nil 表示先写入该段，再执行此次显式操作。
    public mutating func accept(_ frame: VoiceFrame) throws -> String? {
        switch frame.operation {
        case .start, .checkFocus:
            throw VoiceEditBuffer.Invalid.order
        case .single, .first, .middle, .last:
            guard let edit = try buffer.accept(frame) else { return nil }
            guard edit.deletes <= text.count else { throw VoiceEditBuffer.Invalid.content }
            let next = text.dropLast(edit.deletes) + edit.insertion
            guard next.utf8.count <= VoiceFrame.maximumTextBytes else { throw VoiceEditBuffer.Invalid.content }
            text = String(next)
            return nil
        case .seal, .end, .send, .selectAll, .backspace, .left, .right:
            guard !buffer.hasPartialEdit else { throw VoiceEditBuffer.Invalid.order }
            defer { text = "" }
            return text
        }
    }
}

public struct VoiceLengthBudget {
    private var widths: [Int] = []
    public init() {}
    public var count: Int { widths.count }
    public mutating func seal() { widths.removeAll(keepingCapacity: true) }

    public mutating func apply(_ edit: VoiceEdit) -> (deletedUTF16: Int, insertedUTF16: Int)? {
        guard edit.deletes >= 0, edit.deletes <= widths.count else { return nil }
        let addition = edit.insertion.map { $0.utf16.count }
        guard widths.count - edit.deletes + addition.count <= VoiceFrame.maximumTextBytes else { return nil }
        let removed = widths.suffix(edit.deletes).reduce(0, +)
        widths.removeLast(edit.deletes)
        widths.append(contentsOf: addition)
        return (removed, addition.reduce(0, +))
    }
}

// 自动纠错仍使用 VoiceLengthBudget。只有独立的手动按键能越过已确认的片段。
public enum VoiceManualKey: Equatable {
    case backspace, left, right, atStart
    case deleteSelection, collapseLeft, collapseRight

    public init?(operation: VoiceFrame.Operation, expected: Int?, selectedLength: Int = 0, location: Int, length: Int) {
        guard location >= 0, expected == location, length >= 0, selectedLength == length else { return nil }
        if length > 0 {
            switch operation {
            case .backspace: self = .deleteSelection
            case .left: self = .collapseLeft
            case .right: self = .collapseRight
            default: return nil
            }
            return
        }
        switch operation {
        case .backspace: self = location == 0 ? .atStart : .backspace
        case .left: self = location == 0 ? .atStart : .left
        case .right: self = .right
        default: return nil
        }
    }

    public var keyCode: UInt16? {
        switch self {
        case .backspace, .deleteSelection: return 51
        case .left, .collapseLeft: return 123
        case .right, .collapseRight: return 124
        case .atStart: return nil
        }
    }

    public func acceptsMovement(from old: Int, to new: Int, selectedLength: Int = 0) -> Bool {
        switch self {
        case .backspace, .left: return new >= 0 && new < old
        case .right: return new > old
        case .deleteSelection, .collapseLeft: return selectedLength > 0 && new == old
        case .collapseRight: return selectedLength > 0 && new > old && new - old == selectedLength
        case .atStart: return false
        }
    }
}
