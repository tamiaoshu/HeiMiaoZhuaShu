import Foundation

public struct AimFrame: Equatable {
    public enum Step: UInt8 {
        case point, center, topLeft, topRight, bottomRight, bottomLeft, verify, hide, displays, quickCenter, preview, selectScreen
        public var streamsPosition: Bool { self == .point || self == .preview }
    }
    public static let type: UInt8 = 8
    public static let unavailable: UInt8 = 0x4a
    public static let previewSupported: UInt8 = 0x4b
    // 只向主动订阅的客户端通告变化。屏幕列表仍经原有可靠请求完整返回。
    public static let displaysChanged = ClassicFrame(kind: 3, payload: Data([0, 0, 0x4c])).encoded()
    public var watchesDisplays: Bool { step == .displays && flag >= 1 }
    public var watchesCursor: Bool { step == .displays && flag == 2 }
    public enum Edge: UInt8 { case left=2, right, top, bottom }
    public var edge: Edge? { step == .point ? Edge(rawValue: flag) : nil }
    public let step: Step
    public let display: UInt16
    public let natural: Bool
    public let x: UInt16
    public let y: UInt16
    private let flag: UInt8
    public var previewTarget: Step? { step == .preview ? Step(rawValue: (flag >> 5) + 1) : nil }
    public var progress: UInt8 { step == .preview ? flag & 31 : 0 }

    public init?(payload: Data) {
        let b = Array(payload)
        guard b.count == 8, let step = Step(rawValue: b[0]) else { return nil }
        if step == .preview {
            guard (1...5).contains(b[1] >> 5), b[1] & 31 <= 20 else { return nil }
        } else if step == .displays {
            guard b[1] <= 2 else { return nil }
        } else if step == .point {
            guard b[1] <= 5 else { return nil }
        } else if b[1] > 1 { return nil }
        func word(_ i: Int) -> UInt16 { UInt16(b[i]) | (UInt16(b[i+1]) << 8) }
        self.step = step
        flag = b[1]
        natural = step != .displays && b[1] == 1
        display = word(2)
        x = word(4)
        y = word(6)
        switch edge {
        case .left: guard x == 0 else { return nil }
        case .right: guard x == .max else { return nil }
        case .top: guard y == 0 else { return nil }
        case .bottom: guard y == .max else { return nil }
        case nil: break
        }
        guard step == .displays ? display == 0 : display >= 0x8000,
              step.streamsPosition || (x == 0 && y == 0) else { return nil }
    }

    public var payload: Data {
        var result = Data([step.rawValue, flag])
        for word in [display, x, y] {
            result.append(UInt8(truncatingIfNeeded: word))
            result.append(UInt8(word >> 8))
        }
        return result
    }

    /// 只用所选屏的全局坐标矩形。最大值落在屏内，避免共享边缘的相邻屏误接管。
    public func position(in bounds: CGRect) -> CGPoint? {
        guard step == .point, bounds.width >= 1, bounds.height >= 1 else { return nil }
        func offset(_ unit: UInt16, _ span: CGFloat) -> CGFloat {
            min(span - 1, span * CGFloat(unit) / 65535)
        }
        return CGPoint(x: bounds.minX + offset(x, bounds.width), y: bounds.minY + offset(y, bounds.height))
    }

    /// 预览只能在匹配的校准面板内绘制，绝不返回系统鼠标坐标。
    public func previewPosition(for guide: Step, on screen: UInt16, in rect: CGRect) -> CGPoint? {
        guard previewTarget == guide, display == screen, !rect.isEmpty else { return nil }
        return CGPoint(x: rect.minX + rect.width * CGFloat(x) / 65535,
                       y: rect.minY + rect.height * CGFloat(y) / 65535)
    }
}

public struct AimDisplay: Equatable {
    public let id: UInt16
    public let builtIn: Bool
    public init(uuid: String, builtIn: Bool) {
        // 蓝牙会话只暴露本机的短标识，不向手机传原始屏幕 UUID。
        let hash = uuid.utf8.reduce(UInt32(2166136261)) { ($0 ^ UInt32($1)) &* 16777619 }
        self.id = UInt16(truncatingIfNeeded: hash ^ (hash >> 16)) | 0x8000
        self.builtIn = builtIn
    }
    public var notice: Data {
        ClassicFrame(kind: 3, payload: Data([UInt8(truncatingIfNeeded: id), UInt8(id >> 8), builtIn ? 0x48 : 0x49])).encoded()
    }
}

/// 以 Quartz 的全局坐标判断归属，右边和下边属于相邻屏，屏间空白不参与跳转。
public struct AimSurface: Equatable {
    public let id: UInt16
    public let bounds: CGRect
    public init(id: UInt16, bounds: CGRect) { self.id=id; self.bounds=bounds }

    public func crossing(_ frame: AimFrame, among screens: [AimSurface]) -> CGPoint? {
        guard frame.display == id, let point=frame.position(in:bounds), let edge=frame.edge else { return nil }
        let probe:CGPoint
        switch edge {
        case .left: probe=CGPoint(x:bounds.minX-1,y:point.y)
        case .right: probe=CGPoint(x:bounds.maxX,y:point.y)
        case .top: probe=CGPoint(x:point.x,y:bounds.minY-1)
        case .bottom: probe=CGPoint(x:point.x,y:bounds.maxY)
        }
        guard let next=screens.first(where: { $0.id != id && $0.bounds.contains(probe) }) else { return nil }
        // 落在新屏内侧，留出反向操作的余量。
        let b=next.bounds
        switch edge {
        case .left: return CGPoint(x:max(b.midX,b.maxX-18),y:probe.y)
        case .right: return CGPoint(x:min(b.midX,b.minX+18),y:probe.y)
        case .top: return CGPoint(x:probe.x,y:max(b.midY,b.maxY-18))
        case .bottom: return CGPoint(x:probe.x,y:min(b.midY,b.minY+18))
        }
    }
}

public struct AimCursor: Equatable {
    public let display: UInt16
    public let x, y: UInt16
    public let deadzone: UInt8
    public let size: CGSize
    public let response: UInt8
    public init?(at p:CGPoint, screens:[AimSurface], deadzone:Double,
                 sensitivity:Double = ReceiverTuning.defaultSensitivity,
                 acceleration:Double = ReceiverTuning.defaultAccelerationStrength) {
        guard let screen=screens.first(where:{ $0.bounds.contains(p) }),
              ReceiverTuning.deadzoneChoices.contains(deadzone),
              let gain=ReceiverTuning.sensitivityChoices.firstIndex(of:sensitivity),
              let boost=([0.0] + ReceiverTuning.accelerationStrengthChoices).firstIndex(of:acceleration) else { return nil }
        display=screen.id
        let b=screen.bounds
        size=b.size
        response=0xa0 | UInt8(gain << 2 | boost)
        x=UInt16(clamping:Int(((p.x-b.minX)/b.width*65535).rounded()))
        y=UInt16(clamping:Int(((p.y-b.minY)/b.height*65535).rounded()))
        self.deadzone=UInt8((deadzone*10).rounded())
    }
    public var capability:Data {
        ClassicFrame(kind:3,payload:Data([UInt8(truncatingIfNeeded:display),UInt8(display>>8),0x4d])).encoded()
    }
    public var notice:Data {
        var bytes=Data()
        for word in [display,x,y] {
            bytes.append(UInt8(truncatingIfNeeded:word))
            bytes.append(UInt8(word >> 8))
        }
        bytes.append(deadzone)
        return ClassicFrame(kind:ClassicWire.cursor,payload:bytes).encoded()
    }
    // 同一条可靠连接上先发尺寸，再发落点。最高位清零的屏幕编号不会被旧手机当作光标。
    public var noticeWithMetrics:Data {
        var bytes=Data()
        for word in [display & 0x7fff, UInt16(clamping:Int(size.width)), UInt16(clamping:Int(size.height))] {
            bytes.append(UInt8(truncatingIfNeeded:word))
            bytes.append(UInt8(word >> 8))
        }
        bytes.append(response)
        return ClassicFrame(kind:ClassicWire.cursor,payload:bytes).encoded() + notice
    }
}
