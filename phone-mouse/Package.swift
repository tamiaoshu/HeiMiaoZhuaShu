// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "PhoneMouse",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "PhoneMouseCore", targets: ["PhoneMouseCore"])],
    dependencies: [.package(path: "../watch-mouse")],
    targets: [
        .target(name: "PhoneMouseCore", dependencies: [
            .product(name: "WatchMouseCore", package: "watch-mouse")
        ]),
        .testTarget(name: "PhoneMouseCoreTests", dependencies: [
            "PhoneMouseCore", .product(name: "WatchMouseCore", package: "watch-mouse")
        ])
    ]
)
