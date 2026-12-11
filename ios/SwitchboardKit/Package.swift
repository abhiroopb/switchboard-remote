// swift-tools-version:5.9
import PackageDescription

// Switchboard's data and logic, kept free of UIKit and SwiftUI so `swift test` runs on Linux as well as macOS.
let package = Package(
    name: "SwitchboardKit",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "SwitchboardKit", targets: ["SwitchboardKit"])],
    targets: [
        .target(name: "SwitchboardKit"),
        .testTarget(name: "SwitchboardKitTests", dependencies: ["SwitchboardKit"]),
    ]
)
