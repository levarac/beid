package org.levarac.beid.venue

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import java.io.File
import java.util.TimeZone
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.levarac.beid.ui.theme.BeidAppTheme

internal const val VENUE_LINK = "https://venue.example/#test"
internal const val NEXT_LINK = "https://venue.example/#next"
internal const val SAVED_LINK = "https://venue.example/#saved"

/** [venueTestPack] is valid from 1_790_294_400, Fri 09/25 00:00 UTC, for 300 seconds. This is the next one. */
internal fun nextVenuePack() = venueTestPack().copy(
    displayName = "Next Event", eventIdHex = "04".repeat(32), container = byteArrayOf(4),
)

/** The real Venue screen and controller. The network, the radio and the clock are the test's. */
internal class VenueScreenHarness(private val compose: ComposeContentTestRule) {
    private val zone = TimeZone.getDefault()
    val folder: File = createTempDirectory("venue-screen").toFile()
    private val file = File(folder, "saved.json")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val importer = ScreenImporter()
    val radio = VenueTestRadio()
    val expiry = VenueTestExpiry(now = 1_790_294_400)
    var fontScale by mutableFloatStateOf(1f)
    lateinit var controller: VenueController
        private set
    val state get() = controller.state.value

    init { TimeZone.setDefault(TimeZone.getTimeZone("UTC")) }

    fun close() {
        scope.cancel()
        TimeZone.setDefault(zone)
        folder.setWritable(true)
        folder.deleteRecursively()
    }

    fun saveEarlier(link: String = SAVED_LINK) = VenuePublicArtifactStore(file).store(
        VenuePublicArtifactRecord(byteArrayOf(7), link, "saved.example", 1_790_000_000_000),
    )

    fun damageTheFile() = file.writeText("not json")

    fun create(fileWork: CoroutineDispatcher = Dispatchers.Unconfined, importer: VenuePackImporter = this.importer) {
        controller = VenueController(
            importer, radio, scope, clock = expiry.clock, expiry = expiry,
            openStore = { VenuePublicArtifactStore(file) }, fileWork = fileWork,
        )
    }

    fun show(
        saved: Boolean = false,
        importer: VenuePackImporter = this.importer,
        scanner: VenueQrLinkScanner = UnavailableVenueQrLinkScanner,
        fileWork: CoroutineDispatcher = Dispatchers.Unconfined,
    ) = apply {
        if (saved) saveEarlier()
        create(fileWork, importer)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                BeidAppTheme { VenueScreen(controller, scanner) }
            }
        }
    }

    /** As the operator or the system does it, outside of the screen. */
    fun on(act: VenueController.() -> Unit) = apply {
        compose.runOnIdle { controller.act() }
        compose.waitForIdle()
    }

    fun load(link: String = VENUE_LINK, answer: VenueImportOutcome = VenueImportOutcome.Ready(venueTestPack())) = apply {
        importer.answer = answer
        on { useLink(link) }
    }

    fun broadcast() = load().on { start() }

    fun broadcastWithPending() = broadcast().load(NEXT_LINK, VenueImportOutcome.Ready(nextVenuePack()))

    /** Ends the permit of [venueTestPack], and the check that follows gives [answer]. */
    fun interrupt(answer: VenueImportOutcome = unreachable) = apply {
        importer.answer = answer
        passTo(1_790_294_700)
    }

    fun passTo(time: Long) = apply {
        compose.runOnIdle { expiry.advanceTo(time) }
        compose.waitForIdle()
    }

    fun click(tag: String) = apply {
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    fun exists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** The main action and what stands with it below the content. */
    fun footer() = listOf(
        "venue-check-saved", "venue-check-again", "venue-use-new-pack", "venue-start", "venue-progress", "venue-stop",
    ).filter(::exists)

    /** What TalkBack reads. Some versions separate the hour from AM or PM with a narrow no-break space. */
    fun said(tag: String): String? = if (!exists(tag)) null else {
        compose.onNodeWithTag(tag).fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.ContentDescription)?.single()?.replace('\u202f', ' ')
    }

    companion object {
        val unreachable = VenueImportOutcome.VerificationFailed(VenueImportFailure.REGISTRY_UNAVAILABLE)
    }
}

/** Gives [answer] to every request. [hold] stops it at a stage until [release]. */
internal class ScreenImporter : VenuePackImporter {
    var answer: VenueImportOutcome = VenueImportOutcome.Ready(venueTestPack())
    var hold: VenueImportStage? = null
    private var held = CompletableDeferred<Unit>()
    val log = mutableListOf<String>()

    /** Lets the request that is held go on. The next one stops at [next]. */
    fun release(next: VenueImportStage? = null) {
        hold = next
        val released = held
        held = CompletableDeferred()
        released.complete(Unit)
    }

    private suspend fun waitAt(stage: VenueImportStage) { if (hold == stage) held.await() }

    override suspend fun import(link: String) = import(link) {}

    override suspend fun import(link: String, onProgress: (VenueImportProgress) -> Unit): VenueImportOutcome {
        log += "download $link"
        if (answer == VenueImportOutcome.LinkUnreadable) return answer
        val eventId = if (link == NEXT_LINK) "04".repeat(32) else "03".repeat(32)
        onProgress(VenueImportProgress(eventId, VenueImportStage.GETTING))
        waitAt(VenueImportStage.GETTING)
        val fetchesNothing = setOf(
            VenueImportOutcome.BundleAddressMissing, VenueImportOutcome.BundleAddressUnsupported, VenueImportOutcome.FetchFailed,
        )
        if (answer in fetchesNothing) return answer
        onProgress(VenueImportProgress(eventId, VenueImportStage.CHECKING, VenueFetchedBundle(byteArrayOf(0, 1), "packs.example")))
        waitAt(VenueImportStage.CHECKING)
        return answer
    }

    override suspend fun importSaved(
        link: String, bundle: ByteArray, onProgress: (VenueImportProgress) -> Unit,
    ): VenueImportOutcome {
        log += "check saved $link"
        onProgress(VenueImportProgress("03".repeat(32), VenueImportStage.CHECKING))
        waitAt(VenueImportStage.CHECKING)
        return answer
    }

    override suspend fun recheck(link: String, pack: VenuePack): VenueImportOutcome {
        log += "recheck $link"
        waitAt(VenueImportStage.CHECKING)
        return answer
    }
}
