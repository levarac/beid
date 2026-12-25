package org.levarac.beid.navigation

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Opens screen 15 About sensing from inside Home's Now tab (iOS
 * `CollectionHomeView`'s "HOW SENSING WORKS →"). Provided by `AppNavHost`
 * around every destination, the way `LocalHomeBluetoothStatus` is, so the
 * action reaches Now without threading a callback through `HomeScreen`.
 * `null` outside `AppNavHost` (a screen composed directly by a test or
 * preview), where Now shows no About sensing control.
 */
val LocalOpenAboutSensing = staticCompositionLocalOf<(() -> Unit)?> { null }
