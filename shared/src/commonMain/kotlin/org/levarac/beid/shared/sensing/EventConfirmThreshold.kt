package org.levarac.beid.shared.sensing

/**
 * A local recording starts with the first other device in the same event.
 * A mutual observation still requires evidence from both directions.
 *
 * Both apps read this default. Tests may exercise higher thresholds.
 */
public const val defaultEventConfirmThreshold: Int = 1
