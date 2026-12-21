#if os(macOS)
import AppKit

/// 发送内容区域原生捏合，绝不降级为应用菜单或键盘缩放。
/// 字段定义可对照 WebKit Tools/TestRunnerShared/spi/CoreGraphicsTestSPI.h。
public enum NativeMagnification {
    public static let step = ReceiverTuning.magnificationStep
    public static func events(for action: DesktopAction, at location: CGPoint) -> [CGEvent]? {
        guard action == .zoomIn || action == .zoomOut,
              location.x.isFinite, location.y.isFinite else { return nil }
        let delta = action == .zoomIn ? step : -step
        // HID 相位 1/2/4 对应 Cocoa began/changed/ended；变化量只放 changed，兼容 Chromium。
        let phases: [(Int64, NSEvent.Phase, Double)] = [(1, .began, 0), (2, .changed, delta), (4, .ended, 0)]
        var result: [CGEvent] = []
        for (hidPhase, phase, amount) in phases {
            guard let event = CGEvent(source: nil), let type = CGEventType(rawValue: 29),
                  let subtype = CGEventField(rawValue: 110), let value = CGEventField(rawValue: 113),
                  let phaseField = CGEventField(rawValue: 132) else { return nil }
            event.type = type; event.location = location; event.flags = []
            event.setIntegerValueField(subtype, value: 8)
            event.setIntegerValueField(phaseField, value: hidPhase)
            event.setDoubleValueField(value, value: amount)
            // 未公开字段存在兼容性风险：发出前回读验证，不能识别时整组不发送。
            guard let decoded = NSEvent(cgEvent: event), decoded.type == .magnify,
                  decoded.phase == phase, abs(decoded.magnification - amount) < 0.000001 else { return nil }
            result.append(event)
        }
        return result
    }
}
#endif
