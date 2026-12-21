import Foundation

/// 微信有时只暴露主窗口，且远程点击没有工字光标。此路径只接受成对的手机左键。
public struct WeChatComposeClick {
    public let source: String
    public let number: Int
    public let point: CGPoint
    public let time: TimeInterval

    public init(source: String, number: Int, point: CGPoint, time: TimeInterval) {
        self.source = source
        self.number = number
        self.point = point
        self.time = time
    }

    public func matches(release: Self, in frame: CGRect) -> Bool {
        guard !source.isEmpty, source == release.source, number > 0, number == release.number,
              (0...1.0).contains(release.time - time),
              hypot(point.x - release.point.x, point.y - release.point.y) <= 8,
              frame.width >= 620, frame.height >= 460 else { return false }
        // 使用窗口内的逻辑点，排除左侧会话列表、上方消息区、右下角发送键和缩放边缘。
        let left = max(350, min(470, frame.width * 0.4))
        let depth = min(160, frame.height * 0.22)
        let composer = CGRect(x: frame.minX + left, y: frame.maxY - depth,
                              width: frame.width - left - 24, height: depth - 44)
        return composer.contains(point) && composer.contains(release.point)
    }
}
