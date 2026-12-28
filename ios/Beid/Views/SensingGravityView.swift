// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI

/// Keeps the picture between frames. A reference, so a frame can move it
/// forward without invalidating the view that draws it.
@MainActor
final class SensingGravityFieldModel {
  private(set) var lastIsStill: Bool?
  private var joinedAt: Date?
  private var field = SensingGravityField()

  /// The picture at `now`. A new session starts an empty one.
  func field(
    for arrival: SensingArrival, at now: Date, recordIsStored: Bool, isStill: Bool
  ) -> SensingGravityField {
    guard let joinedAt = arrival.joinedAt else { return SensingGravityField() }
    lastIsStill = isStill
    if self.joinedAt != joinedAt {
      self.joinedAt = joinedAt
      field = SensingGravityField()
    }
    let finish = arrival.finishDate?.timeIntervalSince(joinedAt)
    field.advance(
      to: arrival.isFinished ? finish ?? field.time : now.timeIntervalSince(joinedAt), heard: arrival.devices,
      settlesAt: recordIsStored ? finish : nil, isStill: isStill
    )
    return field
  }
}

enum SensingGravityPalette {
  case sensing, record

  var ground: Color { self == .sensing ? DS.Color.actionPrimary : DS.Color.surfaceCanvas }
  var mark: Color { self == .sensing ? DS.Color.labelOnActionPrimary : DS.Color.textPrimary }
  var secondary: Color { self == .sensing ? DS.Color.textSecondaryOnInk : DS.Color.textSecondary }
}

/// Draws `SensingGravityField`: this device in the middle, a ring for every ten
/// seconds, and a line between the dots of a device that stayed.
struct SensingGravityView: View {
  @ObservedObject var sensing: SensingCoordinator
  let palette: SensingGravityPalette
  let isStill: Bool

  var body: some View {
    TimelineView(.animation(minimumInterval: isStill ? 1 : nil, paused: palette == .record)) { timeline in
      let recordIsStored = sensing.currentRecordIsStored
      let field = sensing.arrivalField.field(
        for: sensing.arrival, at: sensing.sensingPresentationNow(timeline.date),
        recordIsStored: recordIsStored, isStill: isStill
      )
      Canvas { context, size in
        Drawing(
          palette: palette, recordIsStored: recordIsStored, isStill: isStill, size: size
        ).draw(field, in: context)
      }
    }
    .accessibilityHidden(true)
  }
}

/// The same small section heading on the live, saved, Now and Record pages.
struct FirstMomentsCaption: View {
  var palette: SensingGravityPalette = .record

  var body: some View {
    Text("record.opening.title", comment: "The drawing of the first moments of sensing.")
      .beidTextStyle(DS.Font.Library.labelMono11)
      .foregroundStyle(palette.mark)
      .multilineTextAlignment(.center)
      .fixedSize(horizontal: false, vertical: true)
      .accessibilityAddTraits(.isHeader)
      .accessibilityIdentifier("firstRings.caption")
  }
}

/// The opening and every later view draw the same stored coordinates.
struct FirstRingsView: View {
  let picture: FirstRingsPicture
  var palette: SensingGravityPalette = .record
  var fitsCover = true

  var body: some View {
    Canvas { context, size in
      // Fit the drawing inside its real canvas. Scaling a larger view would
      // give VoiceOver a focus frame that extends outside the live panel.
      let outer = CGFloat(SensingGravityField.radius(ofRing: picture.rings.count - 1))
      Drawing(
        palette: palette, recordIsStored: true, isStill: true, size: size,
        coverExtent: fitsCover ? outer + 10.0 / 196 : nil
      ).draw(picture, in: context)
    }
    .accessibilityElement(children: .ignore)
    .accessibilityAddTraits(.isImage)
    .accessibilityLabel(Text("record.opening.title"))
    .accessibilityIdentifier("firstRings.picture")
  }
}

private struct Drawing {
  let palette: SensingGravityPalette
  let recordIsStored: Bool
  let isStill: Bool
  let size: CGSize

  var coverExtent: CGFloat? = nil

  private var radius: CGFloat { min(size.width, size.height) / 2 / (coverExtent ?? 1) }
  /// Marks were drawn for a field with a radius of 196 points.
  private var unit: CGFloat { coverExtent == nil ? max(0.8, radius / 196) : radius / 196 }

  func draw(_ picture: FirstRingsPicture, in context: GraphicsContext) {
    for (index, ring) in picture.rings.enumerated() {
      drawRing(index, openness: ring.openness, opacity: ring.opacity, in: context)
    }
    for dot in picture.dots {
      guard let previous = dot.previous else { continue }
      drawLine(from: picture.dots[previous].position, to: dot.position, appearance: dot.appearance, in: context)
    }
    for dot in picture.dots where dot.isHollow {
      drawHollow(dot.position, appearance: dot.appearance, in: context)
    }
    for dot in picture.dots where !dot.isHollow {
      drawFilled(dot.position, appearance: dot.appearance, in: context)
    }
    drawThisDevice(in: context)
  }

  func draw(_ field: SensingGravityField, in context: GraphicsContext) {
    func appearance(since birth: TimeInterval) -> Double {
      min(1, max(0, (field.time - birth) / 4))
    }

    for (index, ring) in field.rings.enumerated() {
      // An empty ring is faint. The one that is open stands out.
      let opacity = 0.12 + 0.23 * (ring.filledAt.map { appearance(since: $0) } ?? 0) + 0.3 * ring.openness
      let faded = opacity * min(1, max(0, field.time - ring.bornAt))
      drawRing(index, openness: ring.openness, opacity: faded, in: context)
    }
    for dot in field.dots {
      guard let previous = dot.previous else { continue }
      drawLine(from: field.dots[previous].position, to: dot.position, appearance: appearance(since: dot.bornAt), in: context)
    }
    drawWaves(at: field.waveTime, in: context)
    for dot in field.dots where dot.isHollow {
      drawHollow(dot.position, appearance: appearance(since: dot.bornAt), in: context)
    }
    for dot in field.dots where !dot.isHollow {
      for (index, position) in dot.trail.enumerated() {
        let age = Double(index) / Double(dot.trail.count)
        fill(circle(position, (0.8 + 1.4 * age) * unit), 0.03 + 0.18 * age, in: context)
      }
      drawFilled(dot.position, appearance: appearance(since: dot.bornAt), in: context)
    }
    for drifter in field.drifters {
      let position = SensingGravityField.position(drifter.angle, drifter.radius)
      stroke(circle(position, 3.5 * unit), 1.2 * unit, 0.7, in: context)
    }
    drawThisDevice(in: context)
  }

  private func drawThisDevice(in context: GraphicsContext) {
    fill(circle(.zero, 21 * unit), 0.05, in: context)
    fill(circle(.zero, 14.5 * unit), 0.08, in: context)
    fill(circle(.zero, 13 * unit), 1, in: context)
    context.fill(circle(.zero, 2 * unit), with: .color(palette.ground))
    // While waves go out, they carry the green.
    if recordIsStored, isStill || palette == .record {
      context.stroke(circle(.zero, 18 * unit), with: .color(DS.Color.statusOn), lineWidth: 1.5 * unit)
    }
  }

  /// Waves go out from this device while it senses. They turn green once the
  /// Record is stored, and slow down with everything else at the end.
  private func drawWaves(at waveTime: TimeInterval, in context: GraphicsContext) {
    guard palette == .sensing, !isStill else { return }
    let start = 13.0 / 196
    let reach = SensingGravityField.radius(ofRing: 1)
    let color = recordIsStored ? DS.Color.statusOn : palette.mark
    for offset in [0, 0.5] {
      let progress = (waveTime / 2.4 + offset).truncatingRemainder(dividingBy: 1)
      let length = CGFloat(start + (reach - start) * progress) * radius
      let opacity = 0.7 * (1 - progress) * (1 - progress)
      context.stroke(circle(.zero, length), with: .color(color.opacity(opacity)), lineWidth: 1.2 * unit)
    }
  }

  private func drawRing(_ index: Int, openness: Double, opacity: Double, in context: GraphicsContext) {
    let length = CGFloat(SensingGravityField.radius(ofRing: index)) * radius
    stroke(circle(.zero, length), 0.75 + 0.75 * openness, opacity, in: context)
  }

  private func drawLine(
    from previous: SIMD2<Double>, to position: SIMD2<Double>, appearance: Double, in context: GraphicsContext
  ) {
    var line = Path()
    line.move(to: point(previous))
    line.addLine(to: point(position))
    stroke(line, 0.75, 0.35 * appearance, in: context)
  }

  private func drawHollow(_ position: SIMD2<Double>, appearance: Double, in context: GraphicsContext) {
    stroke(circle(position, (3.5 - 0.5 * appearance) * unit), 1.2 * unit, 0.7 - 0.25 * appearance, in: context)
  }

  private func drawFilled(_ position: SIMD2<Double>, appearance: Double, in context: GraphicsContext) {
    fill(circle(position, 3.5 * unit), appearance, in: context)
    stroke(circle(position, 3.5 * unit), 1.2 * unit, 1 - appearance, in: context)
  }

  private func point(_ position: SIMD2<Double>) -> CGPoint {
    CGPoint(x: size.width / 2 + CGFloat(position.x) * radius, y: size.height / 2 + CGFloat(position.y) * radius)
  }

  private func circle(_ position: SIMD2<Double>, _ length: CGFloat) -> Path {
    let center = point(position)
    return Path(ellipseIn: CGRect(x: center.x - length, y: center.y - length, width: 2 * length, height: 2 * length))
  }

  private func fill(_ path: Path, _ opacity: Double, in context: GraphicsContext) {
    context.fill(path, with: .color(palette.mark.opacity(opacity)))
  }

  private func stroke(_ path: Path, _ width: CGFloat, _ opacity: Double, in context: GraphicsContext) {
    context.stroke(path, with: .color(palette.mark.opacity(opacity)), lineWidth: width)
  }
}
