// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI
import UIKit

enum BeidDesign {
  // Design values live in `DS` (DesignSystem/Tokens.swift); this keeps only UIKit feedback behavior.
  static func haptic(_ style: UIImpactFeedbackGenerator.FeedbackStyle = .light) {
    UIImpactFeedbackGenerator(style: style).impactOccurred()
  }
}

/// The rule of `BeidFootedScroll`, free of any view so a test can pin it. All
/// heights are in points and measured on the content and the footer
/// themselves, never on the placement this rule returns, so the answer depends
/// on one direction only: content and footer in, placement out.
enum BeidFootedScrollRule {
  /// Offsets from the top of the available area.
  struct Placement: Equatable {
    /// Top of the scrolling content, margin included; it may lie above the area
    /// by no more than the margin it leaves out, never above the area itself.
    let contentY: CGFloat
    /// Top of the footer.
    let footerY: CGFloat
  }

  /// The placement that stands the last text and the button `gap` apart as one
  /// group centered in `availableHeight`, or nil when they do not fit. The
  /// content's own bottom margin is replaced by `gap`; its top margin and the
  /// footer's bottom margin stay as real space. The group needs
  /// `contentHeight - contentBottomMargin + gap + footerHeight`. A group that
  /// cannot be centered keeps both margins and sits as near the middle as that
  /// allows.
  static func groupPlacement(
    contentHeight: CGFloat, footerHeight: CGFloat, availableHeight: CGFloat,
    contentTopMargin: CGFloat, contentBottomMargin: CGFloat, footerBottomMargin: CGFloat, gap: CGFloat
  ) -> Placement? {
    let visibleContent = contentHeight - contentTopMargin - contentBottomMargin
    let group = visibleContent + gap + footerHeight - footerBottomMargin
    guard group + contentTopMargin + footerBottomMargin <= availableHeight else { return nil }
    let free = availableHeight - group
    let top = min(max(free / 2, contentTopMargin), free - footerBottomMargin)
    return Placement(contentY: top - contentTopMargin, footerY: top + visibleContent + gap)
  }
}

/// Scrolling content above one footer action, with one rule for where the
/// footer stands (DESIGN.md §7, beid#1161). In a regular-width window, when the
/// content and the footer fit without scrolling, they stand together as one
/// group centered from top to bottom. Otherwise (compact width, large text or a
/// short window) the footer is fixed at the bottom edge and the content scrolls
/// above it exactly as before. Welcome (`FlatOnboardingPage`) and Bluetooth
/// denied (`BeidScreen`) are the screens that use it.
///
/// The scroll view and the footer are the same two views in both states, so a
/// resize across the threshold keeps the button's identity, focus and action,
/// and the text stays before the button in the accessibility order. The
/// content's height is measured on a hidden copy of the content, which depends
/// on the width only, not on the scroll view or on where anything is placed:
/// that is why the choice cannot flip back and forth. The content is therefore
/// built twice and must not hold state or run effects.
struct BeidFootedScroll<Content: View, Footer: View>: View {
  @Environment(\.horizontalSizeClass) private var horizontalSizeClass

  private let centersShortContent: Bool
  private let hidesScrollIndicators: Bool
  private let spacing: CGFloat
  private let gap: CGFloat
  private let contentTopMargin: CGFloat
  private let contentBottomMargin: CGFloat
  private let footerBottomMargin: CGFloat
  private let content: Content
  private let footer: Footer

  /// The margins are blank space inside `content` and `footer` that the
  /// pinned layout needs and a group leaves out or replaces.
  /// - Parameters:
  ///   - centersShortContent: Pinned content shorter than its area sits
  ///     centered in it instead of at the top.
  ///   - spacing: Pinned gap between the scrolling area and the footer.
  ///   - gap: Gap between the last text and the button in a group.
  ///   - contentTopMargin: Blank space at the top of `content`.
  ///   - contentBottomMargin: Blank space at the bottom of `content`.
  ///   - footerBottomMargin: Blank space below the button inside `footer`.
  init(
    centersShortContent: Bool = false,
    hidesScrollIndicators: Bool = false,
    spacing: CGFloat = 0,
    gap: CGFloat,
    contentTopMargin: CGFloat = 0,
    contentBottomMargin: CGFloat = 0,
    footerBottomMargin: CGFloat = 0,
    @ViewBuilder content: () -> Content,
    @ViewBuilder footer: () -> Footer
  ) {
    self.centersShortContent = centersShortContent
    self.hidesScrollIndicators = hidesScrollIndicators
    self.spacing = spacing
    self.gap = gap
    self.contentTopMargin = contentTopMargin
    self.contentBottomMargin = contentBottomMargin
    self.footerBottomMargin = footerBottomMargin
    self.content = content()
    self.footer = footer()
  }

  var body: some View {
    BeidFootedScrollLayout(
      groupsWhenFitting: horizontalSizeClass == .regular,
      centersShortContent: centersShortContent,
      spacing: spacing,
      gap: gap,
      contentTopMargin: contentTopMargin,
      contentBottomMargin: contentBottomMargin,
      footerBottomMargin: footerBottomMargin
    ) {
      ScrollView { content }
        .scrollIndicators(hidesScrollIndicators ? .hidden : .automatic)
      // One child even when the footer is empty, so the layout always holds
      // exactly three views.
      VStack(spacing: 0) { footer }
      content
        .hidden()
        .accessibilityHidden(true)
        .allowsHitTesting(false)
    }
  }
}

private struct BeidFootedScrollLayout: Layout {
  let groupsWhenFitting: Bool
  let centersShortContent: Bool
  let spacing: CGFloat
  let gap: CGFloat
  let contentTopMargin: CGFloat
  let contentBottomMargin: CGFloat
  let footerBottomMargin: CGFloat

  func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
    guard subviews.count == 3 else { return proposal.replacingUnspecifiedDimensions() }
    let natural = ProposedViewSize(width: proposal.width, height: nil)
    let content = subviews[2].sizeThatFits(natural)
    let footer = subviews[1].sizeThatFits(natural)
    return CGSize(
      width: proposal.width ?? max(content.width, footer.width),
      height: proposal.height ?? content.height + spacing + footer.height
    )
  }

  func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
    guard subviews.count == 3 else {
      subviews.forEach { $0.place(at: bounds.origin, anchor: .topLeading, proposal: ProposedViewSize(bounds.size)) }
      return
    }
    let width = bounds.width
    let natural = ProposedViewSize(width: width, height: nil)
    let contentHeight = subviews[2].sizeThatFits(natural).height
    let footerHeight = subviews[1].sizeThatFits(natural).height
    // The copy used for measuring takes no part in the picture.
    subviews[2].place(at: bounds.origin, anchor: .topLeading, proposal: ProposedViewSize(width: width, height: contentHeight))

    if groupsWhenFitting, let group = BeidFootedScrollRule.groupPlacement(
      contentHeight: contentHeight, footerHeight: footerHeight, availableHeight: bounds.height,
      contentTopMargin: contentTopMargin, contentBottomMargin: contentBottomMargin,
      footerBottomMargin: footerBottomMargin, gap: gap
    ) {
      // The scroll view is as tall as its content, so nothing scrolls. Its
      // blank margins may reach past the group, and into the footer's place.
      subviews[0].place(
        at: CGPoint(x: bounds.minX, y: bounds.minY + group.contentY), anchor: .topLeading,
        proposal: ProposedViewSize(width: width, height: contentHeight)
      )
      subviews[1].place(
        at: CGPoint(x: bounds.minX, y: bounds.minY + group.footerY), anchor: .topLeading,
        proposal: ProposedViewSize(width: width, height: footerHeight)
      )
      return
    }

    let footerTop = bounds.maxY - footerHeight
    let areaHeight = max(0, footerTop - spacing - bounds.minY)
    let centersContent = centersShortContent && contentHeight < areaHeight
    subviews[0].place(
      at: CGPoint(x: bounds.minX, y: centersContent ? bounds.minY + (areaHeight - contentHeight) / 2 : bounds.minY),
      anchor: .topLeading,
      proposal: ProposedViewSize(width: width, height: centersContent ? contentHeight : areaHeight)
    )
    subviews[1].place(
      at: CGPoint(x: bounds.minX, y: footerTop), anchor: .topLeading,
      proposal: ProposedViewSize(width: width, height: footerHeight)
    )
  }
}

struct BeidScreen<Content: View, Footer: View>: View {
  /// Blank space above and below the content, where it scrolls to its ends.
  private static var contentMargin: CGFloat { DS.Space.xxl }
  /// Blank space below the footer.
  private static var footerBottom: CGFloat { DS.Space.l + DS.Space.xs }

  let content: Content
  let footer: Footer

  init(
    @ViewBuilder content: () -> Content,
    @ViewBuilder footer: () -> Footer = { EmptyView() }
  ) {
    self.content = content()
    self.footer = footer()
  }

  var body: some View {
    ZStack {
      DS.Color.surfaceCanvas
        .ignoresSafeArea()

      // The content scrolls above the footer, so large text or a short window
      // never pushes the recovery action out of the window. In a regular-width
      // window that has room for both, they stand together (BeidFootedScroll).
      BeidAdaptiveContent {
        BeidFootedScroll(
          centersShortContent: true, spacing: DS.Space.l, gap: DS.Space.l,
          contentTopMargin: Self.contentMargin, contentBottomMargin: Self.contentMargin,
          footerBottomMargin: Self.footerBottom
        ) {
          content
            .padding(.vertical, Self.contentMargin)
            .frame(maxWidth: .infinity)
            .padding(.horizontal, DS.Space.pageMargin)
        } footer: {
          footer
            .padding(.horizontal, DS.Space.pageMargin)
            .padding(.bottom, Self.footerBottom)
        }
      }
    }
  }
}

struct BeidHeroHeader: View {
  let title: LocalizedStringKey
  let subtitle: LocalizedStringKey?

  init(
    title: LocalizedStringKey,
    subtitle: LocalizedStringKey? = nil
  ) {
    self.title = title
    self.subtitle = subtitle
  }

  var body: some View {
    VStack(spacing: DS.Space.s) {
      Text(title)
        .font(DS.Font.screenTitle)
        .multilineTextAlignment(.center)
        // Up to three lines, then scale down rather than break inside a word
        // ("Bluetoot/h") or truncate at accessibility sizes; the screen scrolls.
        .lineLimit(3)
        .minimumScaleFactor(0.5)
        .allowsTightening(true)
        .fixedSize(horizontal: false, vertical: true)

      if let subtitle {
        Text(subtitle)
          .font(DS.Font.body)
          .foregroundStyle(DS.Color.textSecondary)
          .multilineTextAlignment(.center)
          .lineSpacing(2)
          .fixedSize(horizontal: false, vertical: true)
      }
    }
    .frame(maxWidth: .infinity)
  }
}

struct BeidPrimaryButton: View {
  /// Fill and label pairing. `.inverse` is for ink grounds (DESIGN.md §5).
  enum Tone {
    case primary
    case inverse
  }

  let title: LocalizedStringResource
  let labelColor: Color
  let tone: Tone
  let hapticStyle: UIImpactFeedbackGenerator.FeedbackStyle
  let role: ButtonRole?
  let action: () -> Void

  init(
    _ title: LocalizedStringResource,
    tone: Tone = .primary,
    labelColor: Color? = nil,
    haptic: UIImpactFeedbackGenerator.FeedbackStyle = .light,
    role: ButtonRole? = nil,
    action: @escaping () -> Void
  ) {
    self.title = title
    self.tone = tone
    self.labelColor = labelColor ?? (tone == .inverse ? DS.Color.labelOnActionInverse : DS.Color.labelOnActionPrimary)
    self.hapticStyle = haptic
    self.role = role
    self.action = action
  }

  var body: some View {
    Button(role: role, action: performAction, label: label)
      .buttonStyle(.plain)
  }

  private func label() -> some View {
    Text(title)
      .font(DS.Font.cta)
      // DESIGN.md §5 pairs the actionPrimary fill with its on-fill label.
      // Keep the existing labelColor override for callers that supply one.
      .foregroundStyle(labelColor)
      .frame(maxWidth: .infinity)
      .frame(minHeight: DS.Size.primaryButtonMinHeight)
      .background(tone == .inverse ? DS.Color.actionInverse : DS.Color.actionPrimary, in: Capsule())
      .contentShape(Capsule())
  }

  private func performAction() {
    BeidDesign.haptic(hapticStyle)
    action()
  }
}

struct BeidSecondaryButton: View {
  let title: LocalizedStringKey
  let action: () -> Void

  var body: some View {
    Button(action: performAction, label: label)
      .buttonStyle(.bordered)
      .buttonBorderShape(.roundedRectangle(radius: DS.Radius.control))
  }

  private func label() -> some View {
    Text(title)
      .font(DS.Font.cardTitle)
      .frame(maxWidth: .infinity, minHeight: DS.Size.minHitTarget)
  }

  private func performAction() {
    BeidDesign.haptic(.soft)
    action()
  }
}

struct BeidStatusPill: View {
  enum State {
    case sensingPaused

    fileprivate var label: LocalizedStringKey {
      switch self {
      case .sensingPaused: "Sensing paused"
      }
    }

    fileprivate var dotColor: Color {
      switch self {
      case .sensingPaused: DS.Color.statusPending
      }
    }
  }

  let state: State

  var body: some View {
    HStack(spacing: DS.Space.s) {
      Circle()
        .fill(state.dotColor)
        .frame(width: DS.Size.statusDot, height: DS.Size.statusDot)
        .accessibilityHidden(true)

      Text(state.label)
        .font(DS.Font.supporting)
        .foregroundStyle(DS.Color.textSecondary)
    }
    .padding(.horizontal, DS.Space.m)
    .padding(.vertical, DS.Space.s)
    .beidSurface(cornerRadius: DS.Radius.pill)
  }
}

struct BeidPanel<Content: View>: View {
  let content: Content

  init(@ViewBuilder content: () -> Content) {
    self.content = content()
  }

  var body: some View {
    content
      .padding(18)
      .frame(maxWidth: .infinity, alignment: .leading)
      .beidSurface(cornerRadius: DS.Radius.card)
  }
}

struct BeidStatusLayout<Accessory: View, Footer: View>: View {
  let title: LocalizedStringKey
  let message: LocalizedStringKey
  let accessory: Accessory
  let footer: Footer

  init(
    title: LocalizedStringKey,
    message: LocalizedStringKey,
    @ViewBuilder accessory: () -> Accessory = { EmptyView() },
    @ViewBuilder footer: () -> Footer = { EmptyView() }
  ) {
    self.title = title
    self.message = message
    self.accessory = accessory()
    self.footer = footer()
  }

  var body: some View {
    BeidScreen {
      VStack(spacing: DS.Space.l) {
        BeidHeroHeader(title: title, subtitle: message)
        accessory
      }
    } footer: {
      footer
    }
  }
}

struct BeidMetricRow: View {
  let label: LocalizedStringKey
  let value: Text
  let valueStyle: AnyShapeStyle

  init(
    label: LocalizedStringKey,
    value: LocalizedStringKey,
    valueStyle: AnyShapeStyle = AnyShapeStyle(.primary)
  ) {
    self.label = label
    self.value = Text(value)
    self.valueStyle = valueStyle
  }

  init(
    label: LocalizedStringKey,
    verbatimValue: String,
    valueStyle: AnyShapeStyle = AnyShapeStyle(.primary)
  ) {
    self.label = label
    self.value = Text(verbatim: verbatimValue)
    self.valueStyle = valueStyle
  }

  var body: some View {
    HStack(alignment: .firstTextBaseline) {
      Text(label)
        .font(DS.Font.supporting)
        .foregroundStyle(DS.Color.textSecondary)
      Spacer(minLength: DS.Space.m)
      value
        .font(DS.Font.cardTitle)
        .foregroundStyle(valueStyle)
        .multilineTextAlignment(.trailing)
    }
  }
}

/// The empty state's dashed 1 pt frame — the repository home of the Figma
/// Library component `Block/Empty` (file xf2uFHceIYg0h0gJndUkmI, node
/// 190:53; DESIGN.md §8): a `line-dashed` inside stroke with a 4/4 dash,
/// radius 16, 24 pt horizontal and 40 pt vertical padding, no fill, content
/// centered. Screen-level empty states use BeidEmptyState below.
struct BeidEmptyBlock<Content: View>: View {
  let content: Content

  init(@ViewBuilder content: () -> Content) {
    self.content = content()
  }

  var body: some View {
    content
      .padding(.horizontal, DS.Space.l)
      .padding(.vertical, DS.Space.emptyBlockVertical)
      .frame(maxWidth: .infinity)
      .overlay {
        RoundedRectangle(cornerRadius: DS.Radius.emptyBlock, style: .continuous)
          .strokeBorder(
            DS.Color.strokeEmptyState,
            style: StrokeStyle(lineWidth: DS.Size.hairline, dash: [DS.Size.emptyBlockDash, DS.Size.emptyBlockDash])
          )
      }
  }
}

/// Shared empty-content layout. Copy is passed as `LocalizedStringKey`; call
/// sites that hold prebuilt `Text` (runtime values, translator comments) use the
/// `text:` initializers. Identifiers stay on the individual accessible text elements.
struct BeidEmptyState<Actions: View>: View {
  let title: Text
  let description: Text?
  let symbol: String?
  let titleIdentifier: String
  let descriptionIdentifier: String
  let actions: Actions

  init(
    text title: Text, description: Text? = nil, symbol: String? = nil,
    titleIdentifier: String = "", descriptionIdentifier: String = "",
    @ViewBuilder actions: () -> Actions
  ) {
    self.title = title
    self.description = description
    self.symbol = symbol
    self.titleIdentifier = titleIdentifier
    self.descriptionIdentifier = descriptionIdentifier
    self.actions = actions()
  }

  init(
    _ title: LocalizedStringKey, description: LocalizedStringKey? = nil, symbol: String? = nil,
    titleIdentifier: String = "", descriptionIdentifier: String = "",
    @ViewBuilder actions: () -> Actions
  ) {
    self.init(
      text: Text(title), description: description.map { Text($0) }, symbol: symbol,
      titleIdentifier: titleIdentifier, descriptionIdentifier: descriptionIdentifier,
      actions: actions
    )
  }

  var body: some View {
    BeidEmptyBlock {
      VStack(spacing: DS.Space.m) {
        if let symbol {
          Image(systemName: symbol)
            .font(DS.Font.cardTitle)
            .dynamicTypeSize(.large)
            .foregroundStyle(DS.Color.textSecondary)
            .accessibilityHidden(true)
        }
        title
          .beidTextStyle(DS.Font.Library.title17)
          .foregroundStyle(DS.Color.textPrimary)
          .accessibilityIdentifier(titleIdentifier)
        if let description {
          description
            .beidTextStyle(DS.Font.Library.body13)
            .foregroundStyle(DS.Color.textSecondary)
            .accessibilityIdentifier(descriptionIdentifier)
        }
        actions
      }
      .multilineTextAlignment(.center)
      .fixedSize(horizontal: false, vertical: true)
    }
  }
}

extension BeidEmptyState where Actions == EmptyView {
  init(
    text title: Text, description: Text? = nil, symbol: String? = nil,
    titleIdentifier: String = "", descriptionIdentifier: String = ""
  ) {
    self.init(
      text: title, description: description, symbol: symbol,
      titleIdentifier: titleIdentifier, descriptionIdentifier: descriptionIdentifier
    ) { EmptyView() }
  }

  init(
    _ title: LocalizedStringKey, description: LocalizedStringKey? = nil, symbol: String? = nil,
    titleIdentifier: String = "", descriptionIdentifier: String = ""
  ) {
    self.init(
      text: Text(title), description: description.map { Text($0) }, symbol: symbol,
      titleIdentifier: titleIdentifier, descriptionIdentifier: descriptionIdentifier
    )
  }
}

extension View {
  /// A screen's state color also owns the backing exposed by native transitions.
  /// This does not change the app's single Light appearance (DESIGN.md §14).
  func beidScreenBackground(_ color: Color, updatesBacking: Bool = true) -> some View {
    modifier(BeidScreenBackground(color: color, updatesBacking: updatesBacking))
  }

  /// The one sanctioned way to give a view a surface under Flat 2b: the
  /// `bg` fill plus a 1 pt `line` hairline border (DESIGN.md §8 — no glass,
  /// no materials, no blur). This modifier owns the entire surface fill —
  /// MUST NOT be paired with a separate `.background(...)` call, which would
  /// stack a second fill directly underneath it.
  func beidSurface(cornerRadius: CGFloat) -> some View {
    self
      .background(DS.Color.surfaceCanvas, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
      .overlay {
        RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
          .strokeBorder(DS.Color.strokeHairline, lineWidth: DS.Size.hairline)
      }
  }

  /// The opaque bar behind a bottom `safeAreaInset` under Flat 2b: the `bg`
  /// fill, reaching under the home indicator like the system bar style did,
  /// with a 1 pt `line` rule on its top edge (DESIGN.md §8: hairlines sit on
  /// the top edge).
  func beidBottomBar() -> some View {
    self
      .background(DS.Color.surfaceCanvas)
      .overlay(alignment: .top) {
        Rectangle()
          .fill(DS.Color.strokeHairline)
          .frame(height: DS.Size.hairline)
      }
  }
}

private struct BeidScreenBackground: ViewModifier {
  let color: Color
  let updatesBacking: Bool

  func body(content: Content) -> some View {
    content
      .containerBackground(color, for: .navigation)
      .background(color.ignoresSafeArea())
      .background {
        if updatesBacking {
          BeidBackingView(color: UIColor(color)).frame(width: 0, height: 0)
        }
      }
  }
}

private struct BeidBackingView: UIViewControllerRepresentable {
  let color: UIColor

  func makeUIViewController(context: Context) -> BeidBackingController {
    BeidBackingController(color: color)
  }

  func updateUIViewController(_ controller: BeidBackingController, context: Context) {
    controller.setBackground(color)
  }
}

/// UIKit owns the window, hosting roots and tab container beneath SwiftUI.
/// Use public controller containment, never private UIKit class names or a
/// global UIView appearance proxy. Each appearing screen restores its ground
/// on pop/dismiss as well as push, without changing navigation or sheet behavior.
final class BeidBackingController: UIViewController {
  private static let visibleSurfaces = NSHashTable<BeidBackingController>.weakObjects()
  private var ground: UIColor
  private var isVisible = false
  private weak var backingWindow: UIWindow?

  init(color: UIColor) {
    ground = color
    super.init(nibName: nil, bundle: nil)
  }

  required init?(coder: NSCoder) { return nil }

  override func loadView() {
    view = UIView()
    view.isUserInteractionEnabled = false
  }

  override func viewWillAppear(_ animated: Bool) {
    super.viewWillAppear(animated)
    isVisible = true
    Self.visibleSurfaces.add(self)
    applyBackground()
  }

  override func viewDidAppear(_ animated: Bool) {
    super.viewDidAppear(animated)
    applyBackground()
  }

  override func viewWillDisappear(_ animated: Bool) {
    isVisible = false
    super.viewWillDisappear(animated)
  }

  override func viewDidDisappear(_ animated: Bool) {
    super.viewDidDisappear(animated)
    Self.visibleSurfaces.remove(self)
    // A page sheet leaves its presenter visible, so dismissal does not always
    // send that presenter another viewWillAppear. Restore its backing here.
    guard let backingWindow else { return }
    for surface in Self.visibleSurfaces.allObjects
      .filter({ $0.viewIfLoaded?.window === backingWindow })
      .sorted(by: { $0.containmentDepth < $1.containmentDepth }) {
      surface.applyBackground()
    }
  }

  private var containmentDepth: Int {
    var depth = 0
    var owner = parent
    while let current = owner { depth += 1; owner = current.parent }
    return depth
  }

  func setBackground(_ color: UIColor) {
    guard !ground.resolvedColor(with: traitCollection).isEqual(color.resolvedColor(with: traitCollection)) else { return }
    ground = color
    if isVisible { applyBackground() }
  }

  private func applyBackground() {
    guard isVisible else { return }
    var chain: [UIViewController] = []
    var child: UIViewController = self
    while let owner = child.parent {
      if let navigation = owner as? UINavigationController, navigation.topViewController !== child { return }
      if let tabs = owner as? UITabBarController, tabs.selectedViewController !== child { return }
      if let presented = owner.presentedViewController, !presented.isBeingDismissed { return }
      chain.append(owner)
      child = owner
    }
    let window = chain.compactMap { $0.viewIfLoaded?.window }.first ?? viewIfLoaded?.window
    backingWindow = window
    for controller in chain { controller.viewIfLoaded?.backgroundColor = ground }
    window?.backgroundColor = ground
  }
}
