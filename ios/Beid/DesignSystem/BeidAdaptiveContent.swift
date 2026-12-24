// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI

/// Constrains content to a readable width in regular horizontal size classes.
/// Content is centered by default; callers may choose another alignment.
struct BeidAdaptiveContent<Content: View>: View {
  @Environment(\.horizontalSizeClass) private var horizontalSizeClass

  private let regularMaxWidth: CGFloat
  private let alignment: Alignment
  private let content: Content

  init(
    regularMaxWidth: CGFloat = DS.Layout.stateContentMaxWidth,
    alignment: Alignment = .center,
    @ViewBuilder content: () -> Content
  ) {
    self.regularMaxWidth = regularMaxWidth
    self.alignment = alignment
    self.content = content()
  }

  var body: some View {
    content
      .frame(maxWidth: horizontalSizeClass == .regular ? regularMaxWidth : .infinity)
      .frame(maxWidth: .infinity, alignment: alignment)
  }
}

extension View {
  /// Form sizing for Account, its nested task sheets and other form sheets in
  /// regular-width windows (DESIGN.md §7, beid#894). Compact windows keep the
  /// full-width sheet.
  func beidFormSheetSizing() -> some View {
    presentationSizing(.form)
  }
}

private struct WindowHasRegularWidthKey: EnvironmentKey {
  static let defaultValue = false
}

extension EnvironmentValues {
  /// Whether the app's window has the regular horizontal size class. A form
  /// sheet reports a compact width to its own content, so the view that
  /// presents the sheet passes the window's class on.
  var windowHasRegularWidth: Bool {
    get { self[WindowHasRegularWidthKey.self] }
    set { self[WindowHasRegularWidthKey.self] = newValue }
  }
}

/// Uses size-class-aware horizontal padding for large-title scroll screens,
/// with a readable maximum width on iPad. Content is leading by default;
/// callers may choose another alignment.
/// Inline-title screens can use their own content alignment instead.
struct BeidLargeTitleContent<Content: View>: View {
  @Environment(\.horizontalSizeClass) private var horizontalSizeClass

  private let regularMaxWidth: CGFloat
  private let alignment: Alignment
  private let content: Content

  init(
    regularMaxWidth: CGFloat = DS.Layout.stateContentMaxWidth,
    alignment: Alignment = .leading,
    @ViewBuilder content: () -> Content
  ) {
    self.regularMaxWidth = regularMaxWidth
    self.alignment = alignment
    self.content = content()
  }

  var body: some View {
    BeidAdaptiveContent(regularMaxWidth: regularMaxWidth, alignment: alignment) {
      content
    }
    .padding(.horizontal, horizontalSizeClass == .regular ? DS.Space.m + DS.Space.xs : DS.Space.m)
  }
}

/// The same bounded ink treatment for a live session on Now and Sensing.
/// Its surrounding page and system bars keep their light appearance. Only
/// Now passes another state: signal loss fills the same panel with amber.
struct BeidLiveSessionPanel<Content: View>: View {
  private let state: NowStateCard
  private let content: Content

  init(state: NowStateCard = .sensing, @ViewBuilder content: () -> Content) {
    self.state = state
    self.content = content()
  }

  var body: some View {
    content
      .padding(DS.Space.m)
      .frame(maxWidth: .infinity, alignment: .leading)
      .nowStateCard(state)
      .accessibilityElement(children: .contain)
  }
}
