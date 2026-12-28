package org.levarac.beid.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.util.TimeZone
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.sensing.ScanSessionMetrics
import org.levarac.beid.sensing.ScanStopResult
import org.levarac.beid.sensing.SealedSession
import org.levarac.beid.shared.aggregation.addAggregationObservation
import org.levarac.beid.shared.aggregation.aggregateObservationsForSession
import org.levarac.beid.shared.aggregation.createAggregationObservationInput
import org.levarac.beid.shared.sigil.SigilInput
import org.levarac.beid.shared.sigil.addSigilPresence
import org.levarac.beid.shared.sigil.createSigilInput
import org.levarac.beid.ui.designsystem.SensingWindowBars
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "Record saved": what it says of the session that ended, and what it leaves out when it does not know. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w1000dp-h1000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecordSavedScreenTest {
    @get:Rule val compose = createComposeRule()

    private val zone = TimeZone.getDefault()
    private var evaluations = 0

    @Before fun useUtc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After fun restoreZone() = TimeZone.setDefault(zone)

    /** Four devices from 9:40 on, none from 9:45 on, one from 9:50 on. */
    private fun evaluate(): ScanSessionMetrics {
        evaluations++
        val input = createAggregationObservationInput()
        for ((start, count) in listOf("2026-12-23T09:40:00Z" to 4, "2026-12-23T09:50:00Z" to 1)) {
            val window = Instant.parse(start).epochSecond / 300
            repeat(count) { assertTrue(addAggregationObservation(input, window, "peer-$it", null, false)) }
        }
        return ScanSessionMetrics(aggregate = aggregateObservationsForSession(input, windowsPerBand = 1))
    }

    private fun show(
        first: String? = "2026-12-23T09:41:10Z",
        last: String? = "2026-12-23T09:53:44Z",
        eventName: String? = "Community meetup",
        devices: Int = 12,
        sigil: SigilInput? = null,
        width: Int = 411,
        fontScale: Float = 1f,
        dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ) {
        val session = SealedSession("ABC123", devices, first?.let(Instant::parse), last?.let(Instant::parse), ::evaluate)
        val result = ScanStopResult.Sealed(UUID(0, 1), eventName, session)
        compose.setContent {
            CompositionLocalProvider(
                LocalSessionMetricsDispatcher provides dispatcher,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                BeidAppTheme {
                    Box(Modifier.requiredWidth(width.dp).requiredHeight(900.dp)) { RecordSavedScreen(result, sigil) }
                }
            }
        }
    }

    /** JDK 21 puts a narrow no-break space before AM and PM, JDK 17 an ordinary one. */
    private fun plainSpaces(text: String) = text.replace('\u202F', ' ')

    private fun allTexts(): List<String> = compose
        .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
        .flatMap { it.config[SemanticsProperties.Text] }.map { plainSpaces(it.text) }

    private fun spokenBars(): String? = compose.onNodeWithTag(SensingWindowBars.TEST_TAG).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.ContentDescription)?.single()?.let(::plainSpaces)

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private val doneBox = listOf(
        "DONE · YOU CAN CLOSE THE APP",
        "Your record is saved on this device. You'll find it in Records.",
        "A Record lets you revisit what this device observed during a sensing session at an event.",
    )

    @Test fun itSaysWhatWasSavedInReadingOrder() {
        show()
        assertEquals(
            listOf("Community meetup", "Record saved · 9:41 AM – 9:53 AM", "12", "DEVICES HEARD", "12:34", "ELAPSED") + doneBox,
            allTexts(),
        )
        assertEquals(
            "Community meetup",
            compose.onNode(isHeading()).fetchSemanticsNode().config[SemanticsProperties.Text].single().text,
        )
        assertEquals(
            "Devices heard in each five-minute interval, oldest first: 4, 0, 1. " +
                "The last number is the last interval of the session. " +
                "The chart starts at 9:25 AM. The chart ends at 9:53 AM.",
            spokenBars(),
        )
        compose.onNodeWithTag("scan.sealed.explainer").performScrollTo().assertIsDisplayed()
    }

    @Test fun anEventWithoutANameShowsItsWholeCode() {
        show(eventName = null)
        assertEquals("ABC123", allTexts().first())
    }

    @Test fun aSessionOverMidnightShowsBothDates() {
        show(first = "2026-12-23T23:50:00Z", last = "2026-12-24T01:05:09Z")
        assertEquals("Record saved · Dec 23, 2026, 11:50 PM – Dec 24, 2026, 1:05 AM", allTexts()[1])
        assertTrue("1:15:09" in allTexts())
    }

    @Test fun aSingleDetectionLastsNoTime() {
        show(first = "2026-12-23T09:41:10Z", last = "2026-12-23T09:41:10Z", devices = 1)
        assertEquals("Record saved · 9:41 AM – 9:41 AM", allTexts()[1])
        assertEquals(listOf("1", "DEVICE HEARD", "0:00", "ELAPSED"), allTexts().subList(2, 6))
    }

    @Test fun unknownTimesAreLeftOut() {
        show(first = null, last = null)
        assertEquals(listOf("Community meetup", "Record saved", "12", "DEVICES HEARD") + doneBox, allTexts())
        assertEquals(
            "Devices heard in each five-minute interval, oldest first: 4, 0, 1. " +
                "The last number is the last interval of the session. The chart starts at 9:25 AM.",
            spokenBars(),
        )
        assertEquals(listOf("9:25 AM", "END"), barLabels())
    }

    @Test fun aSingleDeviceAloneIsCountedInTheSingular() {
        show(first = null, last = null, devices = 1)
        assertEquals(listOf("1", "DEVICE HEARD"), allTexts().subList(2, 4))
    }

    @Test fun theNewestBarIsLabelledWithTheLastDetection() {
        show()
        assertEquals(listOf("9:25 AM", "9:53 AM"), barLabels())
    }

    private fun barLabels(): List<String> = compose
        .onNodeWithTag(SensingWindowBars.TEST_TAG, useUnmergedTree = true).fetchSemanticsNode().children
        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { plainSpaces(it.text) }

    @Test fun theSessionIsReplayedOnceAndNotOnTheMainThread() {
        val worker = StandardTestDispatcher()
        show(dispatcher = worker)
        compose.waitForIdle()
        assertEquals(0, evaluations, "the page must not wait for the replay")
        assertNull(spokenBars())
        worker.scheduler.runCurrent()
        compose.waitForIdle()
        assertEquals(1, evaluations)
        assertTrue(spokenBars()!!.startsWith("Devices heard in each five-minute interval, oldest first: 4, 0, 1."))
    }

    private fun sigil() = createSigilInput(2).also {
        assertTrue(addSigilPresence(it, "peer-a", 0, 1))
        assertTrue(addSigilPresence(it, "peer-b", 1, 1))
        assertTrue(addSigilPresence(it, "peer-c", 1, 1))
    }

    @Test fun theStoredSigilIsDrawnAndSpoken() {
        show(sigil = sigil())
        compose.onNode(hasContentDescription("Devices heard: 3. Window 2. Mutual check not available yet.")).assertExists()
    }

    @Test fun withoutASigilTheRingSaysNothing() {
        show(sigil = null)
        compose.onNode(hasContentDescription("Devices heard:", substring = true)).assertDoesNotExist()
    }

    /** The Sigil is 300dp wide and the panel of a 360dp phone offers 280dp. */
    @Test fun onANarrowPhoneTheSigilStaysInsideThePanel() {
        show(sigil = sigil(), width = 360)
        val artwork = compose.onNode(hasContentDescription("Devices heard: 3.", substring = true)).fetchSemanticsNode()
        val bars = bounds(SensingWindowBars.TEST_TAG)
        assertEquals(280f, artwork.boundsInRoot.width)
        assertEquals(280f, artwork.boundsInRoot.height)
        assertEquals(bars.left, artwork.boundsInRoot.left)
    }

    @Test fun onAWideWindowTheColumnIsNoWiderThan600() {
        show(sigil = sigil(), width = 1000)
        val panel = bounds("scan.sealed")
        // 600dp less the page margin of 24dp on both sides, in the middle of the window.
        assertEquals(552f, panel.width)
        assertEquals(500f, panel.center.x)
        val artwork = compose.onNode(hasContentDescription("Devices heard: 3.", substring = true)).fetchSemanticsNode()
        assertEquals(300f, artwork.boundsInRoot.width)
        assertEquals(500f, artwork.boundsInRoot.center.x)
        assertTrue(bounds(SensingWindowBars.TEST_TAG).top >= artwork.boundsInRoot.bottom, "one column")
    }

    @Test fun atTwiceTheTextSizeTheNumbersStackAndEverythingCanBeReached() {
        show(width = 360, fontScale = 2f)
        assertTrue(bounds("scan.elapsed").top >= bounds(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).bottom)
        compose.onNodeWithTag("scan.sealed.explainer").performScrollTo().assertIsDisplayed()
    }
}
