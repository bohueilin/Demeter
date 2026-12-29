// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "DemeterCore",
    platforms: [.iOS(.v18), .macCatalyst(.v18), .macOS(.v15)],
    products: [.library(name: "DemeterCore", targets: ["DemeterCore"])],
    targets: [
        .target(name: "DemeterCore"),
        .testTarget(name: "DemeterCoreTests", dependencies: ["DemeterCore"]),
    ],
    swiftLanguageModes: [.v6]
)
