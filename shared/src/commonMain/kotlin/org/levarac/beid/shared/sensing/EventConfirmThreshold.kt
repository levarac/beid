package org.levarac.beid.shared.sensing

/**
 * A local recording starts with the first other device in the same event.
 * A mutual observation still requires evidence from both directions.
 *
 * Android reads this default. The iOS host currently uses the same value
 * in its native configuration. Tests may exercise higher thresholds.
 */
public const val defaultEventConfirmThreshold: Int = 1
