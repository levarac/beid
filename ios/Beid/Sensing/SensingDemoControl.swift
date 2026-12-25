// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

#if DEBUG && targetEnvironment(simulator)
import Foundation
import Network

/// Lets a tool on the Mac put the Sensing screen into any state.
///
/// It exists only in a Debug build on a simulator that was launched with
/// `-beid-sensing-control <port>`. `scripts/beid_sensing_mcp.py` is the other
/// end. The simulator has no radio, and what this makes up is never reported.
@MainActor
final class SensingDemoControl {
  struct Failure: Error { let message: String }

  static func port(arguments: [String] = ProcessInfo.processInfo.arguments) -> UInt16? {
    guard let index = arguments.firstIndex(of: "-beid-sensing-control"),
      arguments.indices.contains(index + 1), let port = UInt16(arguments[index + 1]), port >= 1_024
    else { return nil }
    return port
  }

  private struct Device {
    var rssi: Int
    var isNear: Bool
  }

  private let coordinator: AppCoordinator
  private var sensing: SensingCoordinator { coordinator.sensingCoordinator }
  private var devices: [String: Device] = [:]
  private var deviceCount = 0
  private var refresh: Task<Void, Never>?

  init(coordinator: AppCoordinator) {
    self.coordinator = coordinator
    coordinator.sensingCoordinator.demoControlOwnsDemo = true
    // A real radio reports a device again and again while it is near.
    refresh = Task { [weak self] in
      while !Task.isCancelled {
        try? await Task.sleep(for: .seconds(2))
        self?.hearDevicesNearby()
      }
    }
  }

  deinit { refresh?.cancel() }

  /// Runs one command and answers with the state after it.
  func run(_ command: String, _ input: [String: Any]) throws -> [String: Any] {
    switch command {
    case "state": break
    case "join": try join(name: input["event_name"] as? String)
    case "detect": try detect(count: input["count"] as? Int ?? 1, rssi: input["rssi"] as? Int ?? -65)
    case "signal": try change(input) { $0.rssi = try Self.rssi(input["rssi"]) }
    case "leave": try change(input) { $0.isNear = false }
    case "return": try change(input) { $0.isNear = true }
    case "advance": try advance(input["seconds"])
    case "closed_rings":
      guard let speed = (input["speed"] as? NSNumber)?.doubleValue, (0...1).contains(speed) else {
        throw Failure(message: "speed must be 0 to 1.")
      }
      sensing.demoControlClosedRingSpeed = speed
    case "signal_lost":
      guard case .recording = sensing.phase else { throw Failure(message: "There is no Record yet.") }
      sensing.simulateSignalLost()
    case "resume":
      guard case .signalLost = sensing.phase else { throw Failure(message: "The signal is not lost.") }
      sensing.resumeSensing()
    case "bluetooth": coordinator.demoControlBluetoothIsOff = try !Self.flag(input["on"], "on")
    case "saving": coordinator.proofStore.demoControlFailsWrites = try !Self.flag(input["works"], "works")
    case "done":
      guard sensing.arrival.isFinished else { throw Failure(message: "The opening has not finished.") }
      sensing.acknowledgeSensingFinish()
      coordinator.scanPresented = false
    case "stop":
      coordinator.requestScanClose()
      if input["confirm"] as? Bool ?? false { coordinator.confirmStopSensing() }
    case "end_event":
      guard sensing.phase != .idle else { throw Failure(message: "No session is running.") }
      sensing.onRecordingPeriodEnded?()
    case "show": try show(input["screen"] as? String)
    case "reset": reset()
    default: throw Failure(message: "Unknown command: \(command)")
    }
    return state()
  }

  private func join(name: String?) throws {
    guard sensing.phase == .idle else { throw Failure(message: "A session is running. Use reset first.") }
    devices = [:]
    deviceCount = 0
    let sample = EventSession.demoSample
    sensing.demoControlEventToJoin = EventSession(id: sample.id, name: name ?? sample.name, venue: sample.venue)
    coordinator.joinDemoEventFromHome()
  }

  private func detect(count: Int, rssi: Int) throws {
    guard (1...100).contains(count) else { throw Failure(message: "count must be 1 to 100.") }
    let rssi = try Self.rssi(rssi)
    for _ in 0..<count {
      let id = "demo-device-\(deviceCount + 1)"
      guard sensing.demoControlHear(id, rssi: rssi) else {
        throw Failure(message: "No session can hear a device now. Join first, or resume.")
      }
      deviceCount += 1
      devices[id] = Device(rssi: rssi, isNear: true)
    }
  }

  private func change(_ input: [String: Any], _ body: (inout Device) throws -> Void) throws {
    let ids = input["devices"] as? [String] ?? Array(devices.keys)
    if let unknown = ids.first(where: { devices[$0] == nil }) {
      throw Failure(message: "Unknown device: \(unknown)")
    }
    for id in ids { try body(&devices[id]!) }
    hearDevicesNearby()
  }

  private func advance(_ value: Any?) throws {
    guard let seconds = (value as? NSNumber)?.doubleValue, (0...86_400).contains(seconds) else {
      throw Failure(message: "seconds must be 0 to 86400.")
    }
    sensing.demoControlAdvanceClock(by: seconds)
    hearDevicesNearby()
  }

  private func show(_ screen: String?) throws {
    switch screen {
    case "now": coordinator.scanPresented = false; coordinator.selectedHomeTab = .now
    case "records": coordinator.scanPresented = false; coordinator.selectedHomeTab = .records
    case "sensing":
      guard sensing.phase != .idle else { throw Failure(message: "No session is running.") }
      coordinator.scanPresented = true
    default: throw Failure(message: "screen must be now, sensing or records.")
    }
  }

  /// Ends the session and removes every Record of this simulator.
  private func reset() {
    coordinator.demoControlBluetoothIsOff = false
    coordinator.proofStore.demoControlFailsWrites = false
    sensing.demoControlClosedRingSpeed = 0
    devices = [:]
    deviceCount = 0
    coordinator.resetAndDismissScan()
    coordinator.proofStore.resetForUITesting()
    sensing.resetSigilPresenceForUITesting()
    coordinator.selectedHomeTab = .now
  }

  private func hearDevicesNearby() {
    sensing.demoControlFollowClock()
    for (id, device) in devices.sorted(by: { $0.key < $1.key }) where device.isNear {
      sensing.demoControlHear(id, rssi: device.rssi)
    }
  }

  private func state() -> [String: Any] {
    let now = sensing.sensingPresentationNow(Date())
    let phase = switch sensing.phase {
    case .idle: "idle"
    case .sensing: "sensing"
    case .eventFound: "event_found"
    case .recording: "recording"
    case .signalLost: "signal_lost"
    }
    let opening = switch sensing.arrival.stage(at: now, recordIsStored: sensing.currentRecordIsStored) {
    case .looking: "looking"
    case .nobodyYet: "nobody_yet"
    case .recordCreated: "record_created"
    case .finished: "finished"
    }
    return [
      "phase": phase,
      "opening": sensing.showsArrival ? opening : NSNull(),
      "seconds_since_join": sensing.arrival.joinedAt.map { Int(now.timeIntervalSince($0)) } ?? NSNull(),
      "record_is_stored": sensing.currentRecordIsStored,
      "bluetooth_is_on": !coordinator.homeBluetoothIsOff,
      "saving_works": !coordinator.proofStore.demoControlFailsWrites,
      "sensing_screen_is_open": coordinator.scanPresented,
      "stop_is_waiting_for_confirmation": coordinator.stopConfirmSnapshot != nil,
      "records": coordinator.proofStore.proofs.count,
      "closed_ring_speed": sensing.demoControlClosedRingSpeed,
      "devices": devices.sorted { $0.key.localizedStandardCompare($1.key) == .orderedAscending }.map { id, device in
        [
          "id": id, "rssi": device.rssi, "is_near": device.isNear,
          "is_on_screen": sensing.currentlyDetectedDisplayIDs(at: now).contains(id),
          "is_dimmed": sensing.isDetectedDeviceDimmed(id, at: now),
        ] as [String: Any]
      },
    ]
  }

  private static func rssi(_ value: Any?) throws -> Int {
    guard let rssi = value as? Int, (-100 ... -30).contains(rssi) else {
      throw Failure(message: "rssi must be -100 (far) to -30 (close).")
    }
    return rssi
  }

  private static func flag(_ value: Any?, _ name: String) throws -> Bool {
    guard let flag = value as? Bool else { throw Failure(message: "\(name) must be true or false.") }
    return flag
  }
}

/// One JSON object in, one out, on the loopback address of the Mac.
@MainActor
final class SensingDemoControlServer {
  private let control: SensingDemoControl
  private let listener: NWListener?

  init(port: UInt16, control: SensingDemoControl) {
    self.control = control
    let parameters = NWParameters.tcp
    parameters.allowLocalEndpointReuse = true
    parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: port)!)
    listener = try? NWListener(using: parameters)
    listener?.newConnectionHandler = { [weak self] connection in
      connection.start(queue: .main)
      MainActor.assumeIsolated { self?.receive(connection, Data()) }
    }
    listener?.start(queue: .main)
  }

  private func receive(_ connection: NWConnection, _ buffer: Data) {
    connection.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { [weak self] data, _, isComplete, error in
      MainActor.assumeIsolated {
        guard let self, error == nil else { connection.cancel(); return }
        let bytes = buffer + (data ?? Data())
        if let answer = self.answer(to: bytes) {
          connection.send(content: answer, completion: .contentProcessed { _ in connection.cancel() })
        } else if isComplete || bytes.count > 65_536 {
          connection.cancel()
        } else {
          self.receive(connection, bytes)
        }
      }
    }
  }

  /// Nil while the request is incomplete.
  func answer(to request: Data) -> Data? {
    guard let end = request.range(of: Data("\r\n\r\n".utf8)) else { return nil }
    let head = String(decoding: request[..<end.lowerBound], as: UTF8.self).lowercased()
    let headers = head.components(separatedBy: "\r\n")
    let length = headers.first { $0.hasPrefix("content-length:") }
      .flatMap { Int($0.dropFirst("content-length:".count).trimmingCharacters(in: .whitespaces)) } ?? 0
    let body = request[end.upperBound...]
    guard body.count >= length else { return nil }
    // A web page in a browser on the Mac cannot send this type without asking
    // first, and nothing here answers that question.
    guard headers[0].hasPrefix("post "), headers.contains("content-type: application/json") else {
      return Self.response("400 Bad Request", ["error": "Send a POST with application/json."])
    }
    guard let input = try? JSONSerialization.jsonObject(with: Data(body.prefix(length))) as? [String: Any],
      let command = input["command"] as? String
    else { return Self.response("400 Bad Request", ["error": "The body needs a command."]) }
    do {
      return Self.response("200 OK", try control.run(command, input))
    } catch let failure as SensingDemoControl.Failure {
      return Self.response("409 Conflict", ["error": failure.message])
    } catch {
      return Self.response("500 Internal Server Error", ["error": "The command failed."])
    }
  }

  private static func response(_ status: String, _ object: [String: Any]) -> Data {
    let body = (try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys])) ?? Data("{}".utf8)
    return Data(
      "HTTP/1.1 \(status)\r\nContent-Type: application/json\r\nContent-Length: \(body.count)\r\nConnection: close\r\n\r\n"
        .utf8
    ) + body
  }
}
#endif
