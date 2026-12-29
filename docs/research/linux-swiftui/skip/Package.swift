// swift-tools-version: 5.9
import PackageDescription

// The join screen as a Skip Lite package. prepare.py fills Sources/BeidJoin/Production
// from the checkout; nothing in that folder is written by hand.
let skipstone: [Target.PluginUsage] = [.plugin(name: "skipstone", package: "skip")]

let package = Package(
  name: "beid-join",
  defaultLocalization: "en",
  platforms: [.iOS(.v17), .macOS(.v14)],
  products: [.library(name: "BeidJoin", targets: ["BeidJoin"])],
  dependencies: [
    .package(url: "https://github.com/skiptools/skip.git", exact: "1.9.29"),
    .package(url: "https://github.com/skiptools/skip-ui.git", exact: "1.69.10"),
  ],
  targets: [
    .target(name: "BeidSharedKit", dependencies: [.product(name: "SkipUI", package: "skip-ui")], plugins: skipstone),
    .target(
      name: "BeidJoin", dependencies: ["BeidSharedKit", .product(name: "SkipUI", package: "skip-ui")],
      resources: [.process("Resources")], plugins: skipstone),
    .testTarget(name: "BeidJoinTests", dependencies: ["BeidJoin", .product(name: "SkipTest", package: "skip")], plugins: skipstone),
  ]
)
