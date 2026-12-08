package org.levarac.beid.shared.sensing

/**
 * The default number of other same-event devices needed to start recording.
 *
 * Both native apps read this value (beid#231). For v1.1, beid#1052 sets
 * the default to one other device. The first qualifying detection can start
 * a local record. Mutual evidence still requires observations in both directions.
 *
 * Explicit higher thresholds continue to use the same scan reducer.
 * iOS can override this default in DEBUG builds, and Android reads it directly.
 */
public const val defaultEventConfirmThreshold: Int = 1
