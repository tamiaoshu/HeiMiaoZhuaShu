// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "WatchMouse",
    platforms: [.macOS(.v14), .watchOS(.v10)],
    products: [.library(name: "WatchMouseCore", targets: ["WatchMouseCore"])],
    targets: [
        .target(name: "WatchMouseCore", linkerSettings: [.linkedFramework("IOBluetooth", .when(platforms: [.macOS]))]),
        .executableTarget(name: "WatchMouseMac", dependencies: ["WatchMouseCore"], linkerSettings: [.linkedFramework("IOBluetooth")]),
        .testTarget(name: "WatchMouseCoreTests", dependencies: ["WatchMouseCore"], resources: [.copy("Fixtures")])
    ]
)
