// swift-tools-version: 5.10
import PackageDescription

let package = Package(
    name: "BoxingClockCore",
    products: [
        .library(name: "BoxingClockCore", targets: ["BoxingClockCore"])
    ],
    targets: [
        .target(
            name: "BoxingClockCore",
            path: "BoxingClock",
            sources: ["Models.swift", "TimerEngine.swift"]
        ),
        .testTarget(
            name: "BoxingClockCoreTests",
            dependencies: ["BoxingClockCore"],
            path: "BoxingClockTests"
        )
    ]
)
