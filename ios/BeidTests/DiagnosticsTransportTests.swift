// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation
import XCTest
@testable import Beid

final class DiagnosticsTransportTests: XCTestCase {
  func testEnrollmentPostsAnEmptyBodyAndParsesTheSharedRun() async throws {
    let transport = try makeTransport("current")
    let enrollment = try await transport.enroll()
    let result = try XCTUnwrap(enrollment)
    let runID = "abcde111-1111-4111-8111-111111111111"
    let key = String(repeating: "ab", count: 32)
    let expected = try XCTUnwrap(DiagnosticsTrial(code: runID + "." + key))
    let identity = "01" + String(repeating: "ef", count: 16)

    XCTAssertEqual(result.date, "Mon, 14 Dec 2026 08:00:00 GMT")
    XCTAssertEqual(result.window.started, 1_797_235_200_000)
    XCTAssertEqual(result.window.ended, 1_797_238_800_000)
    XCTAssertEqual(result.window.uploadUntil, 1_797_325_200_000)
    XCTAssertEqual(result.window.trial.runID, expected.runID)
    XCTAssertEqual(result.window.trial.alias(forRpid: identity), expected.alias(forRpid: identity))
  }

  func testNoContentReturnsIdleWithoutADateOrBody() async throws {
    let result = try await makeTransport("204").enroll()
    XCTAssertNil(result)
  }

  func testInvalidEnrollmentResponsesCannotActivateARun() async throws {
    for variant in ["no-date", "upper-id", "wrong-key", "upper-key", "302", "404", "429", "500", "503"] {
      let transport = try makeTransport(variant)
      do {
        _ = try await transport.enroll()
        XCTFail("Accepted invalid enrollment response: \(variant)")
      } catch {
        XCTAssertEqual((error as? URLError)?.code, .badServerResponse, "\(variant)")
      }
    }
  }

  func testTerminalEnrollmentResponsesPreserveTheirReason() async throws {
    let responses: [(Int, DiagnosticsTransport.EnrollmentRejection)] = [
      (401, .authorization), (410, .expired), (422, .limit)
    ]
    for (status, reason) in responses {
      let transport = try makeTransport(String(status))
      do {
        _ = try await transport.enroll()
        XCTFail("Accepted HTTP \(status)")
      } catch {
        XCTAssertEqual(error as? DiagnosticsTransport.EnrollmentRejection, reason)
      }
    }
  }

  private func makeTransport(_ response: String) throws -> DiagnosticsTransport {
    try XCTUnwrap(DiagnosticsTransport(
      origin: "https://\(response).diagnostics.invalid", writeToken: "fixture-write-token",
      protocolClasses: [DiagnosticsEnrollmentURLProtocol.self]
    ))
  }
}

private final class DiagnosticsEnrollmentURLProtocol: URLProtocol {
  override class func canInit(with request: URLRequest) -> Bool { true }

  override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

  override func startLoading() {
    guard let url = request.url, let variant = url.host?.split(separator: ".").first,
      url.path == "/v1/diagnostics/enrollment", url.query == nil,
      request.httpMethod == "POST",
      request.value(forHTTPHeaderField: "Authorization") == "Bearer fixture-write-token",
      request.httpBody?.isEmpty != false, hasEmptyBodyStream()
    else {
      client?.urlProtocol(self, didFailWithError: URLError(.unsupportedURL))
      return
    }

    let status = Int(variant) ?? 200
    var headers: [String: String] = [:]
    if status == 200, variant != "no-date" {
      headers["Date"] = "Mon, 14 Dec 2026 08:00:00 GMT"
    }
    let response = HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: headers)!
    client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
    if status == 200 {
      let runID = variant == "upper-id" ? "ABCDE111-1111-4111-8111-111111111111" : "abcde111-1111-4111-8111-111111111111"
      let key = variant == "wrong-key" ? "abcd" : String(repeating: variant == "upper-key" ? "AB" : "ab", count: 32)
      let body = """
        {"run_id":"\(runID)","key":"\(key)","started_ms":1797235200000,
         "ended_ms":1797238800000,"upload_until_ms":1797325200000}
        """
      client?.urlProtocol(self, didLoad: Data(body.utf8))
    }
    client?.urlProtocolDidFinishLoading(self)
  }

  override func stopLoading() {}

  private func hasEmptyBodyStream() -> Bool {
    guard let stream = request.httpBodyStream else { return true }
    stream.open()
    defer { stream.close() }
    var byte: UInt8 = 0
    return stream.read(&byte, maxLength: 1) == 0
  }
}
