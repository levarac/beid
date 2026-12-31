// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

#if DEBUG && targetEnvironment(simulator)
import XCTest
@testable import Beid

@MainActor
final class SensingDemoControlTests: XCTestCase {
  func testAPortOpensOnlyWhenTheLaunchAsksForOne() {
    XCTAssertNil(SensingDemoControl.port(arguments: ["beid"]))
    XCTAssertNil(SensingDemoControl.port(arguments: ["beid", "-beid-sensing-control"]))
    XCTAssertNil(SensingDemoControl.port(arguments: ["beid", "-beid-sensing-control", "80"]))
    XCTAssertEqual(SensingDemoControl.port(arguments: ["beid", "-beid-sensing-control", "8765"]), 8_765)
  }

  func testNothingIsDetectedUntilTheToolSaysSo() async throws {
    let control = try makeControl()
    let joined = try control.run("join", ["event_name": "A long name"])
    await coordinator.sensingCoordinator.waitForDemoSequenceToFinish()
    XCTAssertEqual(joined["phase"] as? String, "sensing")
    XCTAssertEqual(joined["opening"] as? String, "looking")
    XCTAssertEqual(try control.run("advance", ["seconds": 61])["opening"] as? String, "nobody_yet")

    let detected = try control.run("detect", ["count": 3, "rssi": -50])
    XCTAssertEqual(detected["phase"] as? String, "recording")
    XCTAssertEqual(detected["opening"] as? String, "record_created")
    XCTAssertEqual((detected["devices"] as? [Any])?.count, 3)
    guard case .recording(let event, let devices) = coordinator.sensingCoordinator.phase else {
      return XCTFail("no Record")
    }
    XCTAssertEqual(event.name, "A long name")
    XCTAssertEqual(devices, 3)
    XCTAssertEqual(try control.run("advance", ["seconds": 8])["opening"] as? String, "finished")
  }

  func testADeviceThatLeftDimsAndComesBack() async throws {
    let control = try makeControl()
    _ = try control.run("join", [:])
    _ = try control.run("detect", ["count": 2])
    _ = try control.run("leave", ["devices": ["demo-device-1"]])
    let later = try control.run("advance", ["seconds": 31])
    XCTAssertEqual(try device("demo-device-1", later)["is_dimmed"] as? Bool, true)
    XCTAssertEqual(try device("demo-device-2", later)["is_dimmed"] as? Bool, false)
    let gone = try control.run("advance", ["seconds": 300])
    XCTAssertEqual(try device("demo-device-1", gone)["is_on_screen"] as? Bool, false)
    let back = try control.run("return", ["devices": ["demo-device-1"]])
    XCTAssertEqual(try device("demo-device-1", back)["is_on_screen"] as? Bool, true)
  }

  func testAFailedSaveNeverFinishesTheOpening() async throws {
    let control = try makeControl()
    _ = try control.run("saving", ["works": false])
    _ = try control.run("join", [:])
    _ = try control.run("detect", [:])
    let state = try control.run("advance", ["seconds": 40])
    XCTAssertEqual(state["record_is_stored"] as? Bool, false)
    XCTAssertEqual(state["opening"] as? String, "looking")
  }

  func testALostSignalResumesWithoutNewDevices() async throws {
    let control = try makeControl()
    XCTAssertThrowsError(try control.run("signal_lost", [:]))
    _ = try control.run("join", [:])
    _ = try control.run("detect", [:])
    XCTAssertEqual(try control.run("signal_lost", [:])["phase"] as? String, "signal_lost")
    XCTAssertThrowsError(try control.run("detect", [:]))
    XCTAssertEqual(try control.run("resume", [:])["phase"] as? String, "recording")
    await coordinator.sensingCoordinator.waitForDemoSequenceToFinish()
    guard case .recording(_, 1) = coordinator.sensingCoordinator.phase else {
      return XCTFail("resuming added devices: \(coordinator.sensingCoordinator.phase)")
    }
  }

  func testOnlyAJSONPostReachesACommand() throws {
    let server = SensingDemoControlServer(port: 8_799, control: try makeControl())
    func request(_ type: String) -> Data {
      Data("POST / HTTP/1.1\r\nContent-Type: \(type)\r\nContent-Length: 19\r\n\r\n{\"command\":\"state\"}".utf8)
    }
    XCTAssertNil(server.answer(to: request("application/json").dropLast()))
    XCTAssertTrue(try text(server.answer(to: request("application/json"))).hasPrefix("HTTP/1.1 200"))
    XCTAssertTrue(try text(server.answer(to: request("text/plain"))).hasPrefix("HTTP/1.1 400"))
  }

  private var coordinator: AppCoordinator!

  private func text(_ data: Data?) throws -> String { String(decoding: try XCTUnwrap(data), as: UTF8.self) }

  private func device(_ id: String, _ state: [String: Any]) throws -> [String: Any] {
    let devices = try XCTUnwrap(state["devices"] as? [[String: Any]])
    return try XCTUnwrap(devices.first { $0["id"] as? String == id })
  }

  private func makeControl() throws -> SensingDemoControl {
    let directory = FileManager.default.temporaryDirectory
      .appendingPathComponent("sensing-control-\(UUID().uuidString)", isDirectory: true)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    let suite = "SensingDemoControlTests.\(UUID().uuidString)"
    addTeardownBlock {
      try? FileManager.default.removeItem(at: directory)
      UserDefaults.standard.removePersistentDomain(forName: suite)
    }
    func file(_ name: String) -> URL { directory.appendingPathComponent(name) }
    let store = ProofStore(fileURL: file("proofs.json"))
    let sensing = SensingCoordinator(
      windowReportStore: WindowReportStore(fileURL: file("windows.json")),
      selfProofStore: SelfProofStore(fileURL: file("signatures.json")),
      selfProofCheckpointStore: SelfProofCheckpointStore(fileURL: file("checkpoint.json")),
      bindingRecordStore: BindingRecordStore(fileURL: file("bindings.json")),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(fileURL: file("aggregates.json")),
      unsentWindowLedgerFileURL: file("ledger.snapshot"),
      sensingCryptography: DeterministicSensingCryptography(),
      proofStore: store
    )
    sensing.useDemoEventMode = true
    coordinator = AppCoordinator(
      proofStore: store,
      sensingCoordinator: sensing,
      reportSubmissionStore: ReportSubmissionStore(fileURL: file("reports.json")),
      reportProofLinkStore: ReportProofLinkStore(fileURL: file("links.json")),
      registryClient: nil,
      userDefaults: try XCTUnwrap(UserDefaults(suiteName: suite)),
      bluetoothMonitor: BluetoothMonitor(makeCentralManager: { _ in nil })
    )
    coordinator.screen = .home
    return SensingDemoControl(coordinator: coordinator)
  }
}
#endif
