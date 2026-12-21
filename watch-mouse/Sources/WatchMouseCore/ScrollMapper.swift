import Foundation

public struct ScrollDelta: Equatable {
    public var vertical: Int32
    public var horizontal: Int32
}
/// 两轴共用速度和方向；保留不足一像素的小数，避免低速滚动被逐包取整吞掉。
public struct ScrollMapper {
    private var verticalRemainder = 0.0
    private var horizontalRemainder = 0.0
    public init() {}
    public mutating func reset() { verticalRemainder = 0; horizontalRemainder = 0 }
    public mutating func update(vertical: Int32, horizontal: Int32, speed: Double, inverted: Bool) -> ScrollDelta {
        guard speed.isFinite, speed > 0 else { reset(); return ScrollDelta(vertical: 0, horizontal: 0) }
        let factor = speed * (inverted ? -1 : 1)
        func axis(_ delta: Int32, remainder: inout Double) -> Int32 {
            let value = Double(delta) * factor + remainder
            // 极端输入饱和，反转 Int32.min 或高倍率时不溢出。
            let result = Int32(min(Double(Int32.max), max(Double(Int32.min), value)))
            remainder = value >= Double(Int32.min) && value <= Double(Int32.max) ? value - Double(result) : 0
            return result
        }
        return ScrollDelta(vertical: axis(vertical, remainder: &verticalRemainder), horizontal: axis(horizontal, remainder: &horizontalRemainder))
    }
}
