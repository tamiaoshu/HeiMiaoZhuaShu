import Foundation

/// 只计算左键连击次数；间隔由调用方传入系统 doubleClickInterval，不识别手机手势。
public struct ClickCounter {
    public var maxDistance: Double = ReceiverTuning.doubleClickDistance
    private struct Click {
        var downAt: TimeInterval
        var x: Double
        var y: Double
        var count: Int64
        var dragged = false
    }
    private var active: Click?
    private var completed: Click?
    public init() {}
    public mutating func state(button: PointerButton, phase: ButtonPhase, now: TimeInterval,
                               x: Double, y: Double, doubleClickInterval: TimeInterval) -> Int64 {
        // 右键保持原来的单击语义，也不抢走左键的按住状态。
        guard button == .left else { return 1 }
        switch phase {
        case .down:
            var count: Int64 = 1
            if let previous = completed, now >= previous.downAt,
               now - previous.downAt <= doubleClickInterval,
               hypot(x - previous.x, y - previous.y) <= maxDistance {
                count = previous.count + 1
            }
            active = Click(downAt: now, x: x, y: y, count: count)
            completed = nil
            return count
        case .up:
            guard let click = active else { return 1 }
            active = nil
            if !click.dragged, now >= click.downAt, now - click.downAt <= doubleClickInterval,
               hypot(x - click.x, y - click.y) <= maxDistance {
                completed = click
            } else { completed = nil }
            return click.count
        }
    }
    public mutating func moved(x: Double, y: Double) {
        if let click = active, hypot(x - click.x, y - click.y) > maxDistance { active?.dragged = true }
        if let click = completed, hypot(x - click.x, y - click.y) > maxDistance { completed = nil }
    }
    public mutating func reset() { active = nil; completed = nil }
}
