package org.levarac.beid.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 4dp base spacing scale, equal to iOS `DS.Space` (DESIGN.md §7). */
object BeidSpacing {
    val xs: Dp = 4.dp
    val s: Dp = 8.dp
    val m: Dp = 16.dp
    val l: Dp = 24.dp
    val xl: Dp = 32.dp
    val xxl: Dp = 48.dp

    /** Default horizontal page margin for full-width content and CTAs (Flat 2b). */
    val pageMargin: Dp = 24.dp

    /** Vertical padding of the empty block (`Block/Empty`, DESIGN.md §8). */
    val emptyBlockVertical: Dp = 40.dp
}

/**
 * Corner radii, equal to iOS `DS.Radius` (DESIGN.md §8). `Button/Primary`
 * is a capsule, expressed with [pill].
 */
object BeidRadius {
    /** Small controls and inline chips. */
    val control: Dp = 12.dp

    /** Standard cards. */
    val card: Dp = 16.dp

    /** Proof seal artwork and ceremony surfaces. */
    val seal: Dp = 28.dp

    /** Fully rounded pills and capsule buttons. */
    val pill: Dp = 999.dp

    /** Frame of the empty block (`Block/Empty`). */
    val emptyBlock: Dp = 16.dp

    /** Now's state cards and the live-session panel (DESIGN.md §8 and "Now guidance exception"). */
    val nowCard: Dp = 20.dp

    /**
     * Icon-roundel corner radius (`BeidGlyph`). Android-only: no iOS `DS.Radius`
     * counterpart (ported from the pre-#628 iOS `BeidDesign.Radius.glyph`).
     */
    val glyph: Dp = 24.dp
}

/**
 * Fixed component sizes. Every entry equals the iOS `DS.Size` token of the
 * same name, except [glyph] and [bulletIcon] (Android-only), [minHitTarget]
 * (Android's 48dp minimum; iOS uses 44pt) and the `nowCard*` entries, whose
 * iOS values are literals in `NowStateCardStyle.swift`.
 */
object BeidSize {
    /** `BeidGlyph`'s default icon-roundel diameter. Android-only. */
    val glyph: Dp = 72.dp

    /** `BeidStatusPill`'s indicator dot diameter (iOS `DS.Size.statusDot`). */
    val statusDot: Dp = 8.dp

    /** `BeidBulletRow`'s icon-roundel diameter. Android-only. */
    val bulletIcon: Dp = 32.dp

    /** `BeidNumberedStepList`'s filled index-badge diameter (iOS `DS.Size.stepBadge`). */
    val stepBadge: Dp = 28.dp

    /**
     * Minimum touch target for controls whose content is smaller, such as
     * `BeidTextControl`. iOS `DS.Size.minHitTarget` is 44pt (Apple's
     * minimum); Android uses its own 48dp accessibility minimum.
     */
    val minHitTarget: Dp = 48.dp

    /** The 1 pt rule: hairlines, the neutral Sigil ring, and the radar's rings and edges (iOS `DS.Size.hairline`). */
    val hairline: Dp = 1.dp

    /** Proof row minimum height (iOS `DS.Size.proofRowMinHeight`). */
    val proofRowMinHeight: Dp = 72.dp

    /** Flat 2b 06 Sensing — Sealed Sigil slot, node 184:65 (iOS `DS.Size.sensingSealedSigil`). */
    val sensingSealedSigil: Dp = 300.dp

    /** Flat 2b 09 Proof Detail artwork slot, node 204:36 (iOS `DS.Size.proofDetailSigil`). */
    val proofDetailSigil: Dp = 200.dp

    /**
     * Saved-record artwork in the two-column Records grid (iOS
     * `DS.Size.recordsGridSigil`, drafts feat/ios-v2-now-records and
     * integration/ios-1.1.1; not on iOS main yet).
     */
    val recordsGridSigil: Dp = 104.dp

    /** Flat 2b 05 Sensing radar field (iOS `DS.Size.radarField`). */
    val radarField: Dp = 362.dp

    /** Compact radar field inside the live Sensing panel (iOS `DS.Size.liveSessionRadarField`). */
    val liveSessionRadarField: Dp = 240.dp

    /** The radar's three ring-path diameters at [radarField] (iOS `DS.Size.radarRing*`). */
    val radarRingInner: Dp = 133.22.dp
    val radarRingMiddle: Dp = 233.12.dp
    val radarRingOuter: Dp = 333.04.dp

    /** White centre disc of the radar's "me" core (iOS `DS.Size.radarCore`). */
    val radarCore: Dp = 38.dp

    /** Ink ring separating the core from the field (iOS `DS.Size.radarCoreSeparation`). */
    val radarCoreSeparation: Dp = 48.dp

    /** Ink dot at the core's centre (iOS `DS.Size.radarCenterDot`). */
    val radarCenterDot: Dp = 8.dp

    /** Detected-only peer node diameter and its outline width (iOS `DS.Size.radarDetectedNode*`). */
    val radarDetectedNode: Dp = 8.dp
    val radarDetectedNodeStroke: Dp = 1.5.dp

    /** Gap between the window bars (iOS `DS.Size.observationChartBarGap`). */
    val observationChartBarGap: Dp = 6.dp

    /** Outline width of an unfilled Now state card (iOS `nowStateCard`, `lineWidth: 2`). */
    val nowCardStroke: Dp = 2.dp

    /** Dash and gap lengths of the listening card's outline (iOS `nowStateCard`, `dash: [5, 4]`). */
    val nowCardDash: Dp = 5.dp
    val nowCardDashGap: Dp = 4.dp
}

/**
 * Flat 2b onboarding anchors, equal to iOS `DS.Onboarding`
 * (ios/Beid/DesignSystem/Tokens.swift), measured against the 402 × 874
 * onboarding exports (Figma nodes 183:398, 183:572, 183:595). The page
 * scrolls when the font scale needs more room; these are default-size
 * anchors, not fixed text heights. Used by `BeidOnboardingPage`. The
 * step-row and body tokens stay so the set keeps equalling iOS's, though
 * Android's Bluetooth screens follow #864's centred layout and Welcome has
 * no body line (DESIGN.md §15).
 */
object BeidOnboarding {
    /** Distance from the physical screen top to the first line (the eyebrow). */
    val eyebrowY: Dp = 72.dp
    val titleGap: Dp = 16.dp
    val titleToBodyGap: Dp = 22.dp
    val welcomeHeroGap: Dp = 54.dp
    val welcomeHeroSize: Dp = 250.dp
    val welcomeTitleGap: Dp = 46.dp
    val welcomeBodyGap: Dp = 20.dp
    val welcomeBodyWidth: Dp = 308.dp
    val permissionStepsGap: Dp = 39.dp
    val recoveryStepsGap: Dp = 60.dp
    val benefitRowHeight: Dp = 104.dp
    val recoveryRowHeight: Dp = 64.dp
    val benefitRowTop: Dp = 16.dp
    val recoveryRowTop: Dp = 18.dp
    val rowNumberWidth: Dp = 48.dp

    /** Figma 02's numbered-row copy occupies about 233–238dp. */
    val benefitDetailWidth: Dp = 238.dp
    val noteToButtonGap: Dp = 16.dp
    val recoveryActionGap: Dp = 8.dp
    val footerBottom: Dp = 6.dp
    val statusDot: Dp = 7.dp
    val statusLabelGap: Dp = 7.dp
}

/** Opacity tokens, equal to iOS `DS.Opacity`. */
object BeidOpacity {
    /** Retained radar nodes that have not been heard recently (iOS `DS.Opacity.radarSilentNode`, #855). */
    const val radarSilentNode: Float = 0.45f
}
