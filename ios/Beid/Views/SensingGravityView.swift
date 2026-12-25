// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI

/// Keeps the picture between frames. A reference, so a frame can move it
/// forward without invalidating the view that draws it.
@MainActor
final class SensingGravityFieldModel {
  private var joinedAt: Date?
  private var field = SensingGravityField()

  /// The picture at `now`. A new session starts an empty one.
  func field(for arrival: SensingArrival, at now: Date, recordIsStored: Bool, isStill: Bool) -> SensingGravityField {
    guard let joinedAt = arrival.joinedAt else { return SensingGravityField() }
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
/// seconds in which a device was heard, and a line between the dots of the
/// same device.
struct SensingGravityView: View {
  @ObservedObject var sensing: SensingCoordinator
  let field: SensingGravityFieldModel
  let palette: SensingGravityPalette
  let isStill: Bool

  var body: some View {
    TimelineView(.animation(minimumInterval: isStill ? 1 : nil, paused: palette == .record)) { timeline in
      let recordIsStored = sensing.currentRecordIsStored
      let picture = field.field(
        for: sensing.arrival, at: sensing.sensingPresentationNow(timeline.date),
        recordIsStored: recordIsStored, isStill: isStill
      )
      Canvas { context, size in
        Drawing(field: picture, palette: palette, recordIsStored: recordIsStored, size: size).draw(in: context)
      }
    }
    .accessibilityHidden(true)
  }
}

private struct Drawing {
  let field: SensingGravityField
  let palette: SensingGravityPalette
  let recordIsStored: Bool
  let size: CGSize

  private var radius: CGFloat { min(size.width, size.height) / 2 }
  /// Marks were drawn for a field with a radius of 196 points.
  private var unit: CGFloat { max(0.8, radius / 196) }

  func draw(in context: GraphicsContext) {
    for (index, ring) in field.rings.enumerated() {
      let length = CGFloat(SensingGravityField.radius(ofRing: index)) * radius
      stroke(circle(.zero, length), 0.75, 0.35 * appearance(since: ring.bornAt), in: context)
    }
    for dot in field.dots {
      guard let previous = dot.previous else { continue }
      var line = Path()
      line.move(to: point(field.dots[previous].position))
      line.addLine(to: point(dot.position))
      stroke(line, 0.75, 0.5 * appearance(since: dot.bornAt), in: context)
    }
    for dot in field.dots {
      for (index, position) in dot.trail.enumerated() {
        let age = Double(index) / Double(dot.trail.count)
        fill(circle(position, (1.5 + 2 * age) * unit), 0.08 + 0.4 * age, in: context)
      }
      let filled = appearance(since: dot.bornAt)
      fill(circle(dot.position, 5 * unit), filled, in: context)
      stroke(circle(dot.position, 5 * unit), 1.5 * unit, 1 - filled, in: context)
    }
    for drifter in field.drifters {
      let position = SensingGravityField.position(drifter.angle, drifter.radius)
      stroke(circle(position, 4.5 * unit), 1.2 * unit, 0.7, in: context)
    }
    drawThisDevice(in: context)
  }

  private func drawThisDevice(in context: GraphicsContext) {
    fill(circle(.zero, 21 * unit), 0.05, in: context)
    fill(circle(.zero, 14.5 * unit), 0.08, in: context)
    fill(circle(.zero, 13 * unit), 1, in: context)
    context.fill(circle(.zero, 2 * unit), with: .color(palette.ground))
    if recordIsStored {
      context.stroke(circle(.zero, 18 * unit), with: .color(DS.Color.statusOn), lineWidth: 1.5 * unit)
    }
  }

  /// A ring, a line and the filling of a dot take four seconds to appear.
  private func appearance(since birth: TimeInterval) -> Double {
    min(1, max(0, (field.time - birth) / 4))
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
