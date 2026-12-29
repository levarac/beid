import SwiftUI

/// Spoken announcements stay on iOS.
enum UIAccessibility {
  enum Notification { case announcement }
  static func post(notification: Notification, argument: Any?) {}
}

/// The question itself is another screen. Only its two answers matter here.
struct FirstUploadNoticeView: View {
  let joining: Bool
  let decide: (Bool) -> Void

  var body: some View {
    VStack {
      Text(verbatim: "Send observations?").accessibilityIdentifier("firstUpload.notice")
      Button("Allow sending") { decide(true) }.accessibilityIdentifier("firstUpload.continue")
      Button("Not now") { decide(false) }.accessibilityIdentifier("firstUpload.close")
    }
  }
}
