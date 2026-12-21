import Foundation

public enum NavigationContext: Equatable {
    case browser, video, other
    public static func classify(bundle: String, name: String = "", url: String?) -> Self {
        let browsers = ["com.apple.Safari", "com.google.Chrome", "com.microsoft.edgemac", "org.mozilla.firefox", "com.brave.Browser", "com.vivaldi.Vivaldi", "company.thebrowser.Browser", "com.operasoftware.Opera", "org.chromium.Chromium"]
        if ["抖音", "TikTok", "哔哩哔哩", "Bilibili"].contains(name) { return .video }
        if let url = url.flatMap(URL.init(string:)), let host = url.host?.lowercased() {
            func domain(_ value: String) -> Bool { host == value || host.hasSuffix("." + value) }
            if domain("douyin.com") || domain("tiktok.com") || (domain("youtube.com") && url.path.hasPrefix("/shorts/")) ||
                (domain("bilibili.com") && (url.path.hasPrefix("/video/") || url.path.hasPrefix("/bangumi/play/"))) { return .video }
        }
        return browsers.contains { bundle == $0 || bundle.hasPrefix($0 + ".") } ? .browser : .other
    }
}
public enum NavigationLabels {
    public static func matches(_ text: String, previous: Bool, video: Bool) -> Bool {
        let label = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let videoLabels = previous ? ["上一条", "上一个视频", "上一条视频", "上条视频", "上一集", "previous video", "go to previous video", "scroll to previous video"] : ["下一条", "下一个视频", "下一条视频", "下条视频", "下一集", "next video", "go to next video", "scroll to next video"]
        let browserLabels = previous ? ["后退", "返回", "上一页", "back", "go back"] : ["前进", "下一页", "forward", "go forward"]
        return (video ? videoLabels : browserLabels).contains { label == $0 || label.hasPrefix($0 + " (") || label.hasPrefix($0 + "（") }
    }
}
