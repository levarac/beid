package org.levarac.beid.sensing

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The permission of this build and the separate yes for the observations of earlier builds (beid#951). */
class ReportSendingTest {
    private val directory: File = Files.createTempDirectory("report-sending").toFile()
    private val oldPermission = directory.resolve("report-sending-allowed-v1")
    private val permission = directory.resolve("report-sending-allowed-v2")
    private val agreement = directory.resolve("earlier-observations-allowed-v1")
    private var drainStarts = 0

    private fun launch(enabled: Boolean = true) =
        ReportSending(ReportSending.defaultFile(directory), enabled).also { it.onAllowed = { drainStarts++ } }

    @Test
    fun aPermissionOfAnEarlierBuildDoesNotCountAndStaysAsItIs() {
        oldPermission.writeText("old")

        val sending = launch()
        assertFalse(sending.isAllowed)
        sending.answer(allows = true)
        assertTrue(permission.exists())
        assertTrue(sending.withdraw())

        assertFalse(permission.exists())
        assertEquals("old", oldPermission.readText())
    }

    @Test
    fun theSeparateYesIsStoredAndStartsTheQueue() {
        val sending = launch()
        sending.answer(allows = true)
        assertFalse(sending.isEarlierAllowed, "the ordinary yes does not include it")
        assertFalse(agreement.exists())
        assertEquals(1, drainStarts)

        sending.allowEarlierObservations()

        assertTrue(sending.isEarlierAllowed)
        assertTrue(agreement.exists())
        assertEquals(2, drainStarts)
        assertTrue(launch().isEarlierAllowed, "it stays after a restart")
    }

    @Test
    fun theSeparateYesNeedsThePermission() {
        val sending = launch()
        sending.allowEarlierObservations()
        assertFalse(sending.isEarlierAllowed)
        assertFalse(agreement.exists())

        permission.createNewFile()
        val local = launch(enabled = false)
        local.allowEarlierObservations()
        assertFalse(local.isEarlierAllowed)
        assertFalse(agreement.exists())
        assertEquals(0, drainStarts)
    }

    @Test
    fun aSeparateYesThatCannotBeStoredDoesNotCount() {
        val sending = ReportSending(permission, enabled = true, earlierFile = directory.resolve("missing/folder/agreement"))
        sending.answer(allows = true)

        sending.allowEarlierObservations()

        assertTrue(sending.isAllowed)
        assertFalse(sending.isEarlierAllowed)
    }

    @Test
    fun turningSendingOffEndsBoth() {
        val sending = launch()
        sending.answer(allows = true)
        sending.allowEarlierObservations()

        assertTrue(sending.withdraw())

        assertFalse(sending.isAllowed)
        assertFalse(sending.isEarlierAllowed)
        assertFalse(permission.exists())
        assertFalse(agreement.exists())
        sending.answer(allows = true)
        assertTrue(sending.isAllowed)
        assertFalse(sending.isEarlierAllowed, "a new yes does not bring the other one back")
        assertFalse(launch().isEarlierAllowed)
    }

    /** The agreement goes first. If it cannot go, the permission ends all the same. */
    @Test
    fun aFailedDeletionOfTheAgreementIsReportedAndEndsThePermission() {
        val sending = launch()
        sending.answer(allows = true)
        makeUndeletable(agreement)

        assertFalse(sending.withdraw())

        assertFalse(sending.isAllowed)
        assertFalse(sending.isEarlierAllowed)
        assertFalse(permission.exists())
        val relaunched = launch()
        assertFalse(relaunched.isAllowed)
        assertFalse(relaunched.isEarlierAllowed, "it does not count without the permission")
    }

    @Test
    fun aFailedDeletionOfThePermissionIsReportedAndLeavesNoAgreement() {
        val undeletable = object : File(permission.path) {
            override fun delete(): Boolean = false
        }
        val sending = ReportSending(undeletable, enabled = true)
        sending.answer(allows = true)
        sending.allowEarlierObservations()
        assertTrue(sending.isEarlierAllowed)
        assertTrue(agreement.isFile)

        assertFalse(sending.withdraw())

        assertFalse(sending.isAllowed)
        assertFalse(sending.isEarlierAllowed)
        assertTrue(permission.isFile)
        assertFalse(agreement.exists())
        val relaunched = launch()
        assertTrue(relaunched.isAllowed)
        assertFalse(relaunched.isEarlierAllowed)
    }

    @Test
    fun aLeftoverAgreementIsRemovedByTheNextYes() {
        agreement.createNewFile()
        val sending = launch()
        assertFalse(sending.isEarlierAllowed)

        sending.answer(allows = true)

        assertTrue(sending.isAllowed)
        assertFalse(sending.isEarlierAllowed)
        assertFalse(agreement.exists())
        assertFalse(launch().isEarlierAllowed)
    }

    @Test
    fun aYesDoesNotCountWhileALeftoverAgreementCannotBeRemoved() {
        makeUndeletable(agreement)
        val sending = launch()

        sending.answer(allows = true)

        assertFalse(sending.isAllowed)
        assertFalse(permission.exists())
        assertEquals(0, drainStarts)
    }

    @Test
    fun aRepeatedYesKeepsTheAgreement() {
        val sending = launch()
        sending.answer(allows = true)
        sending.allowEarlierObservations()

        sending.answerAtJoin(allows = true)

        assertTrue(sending.isEarlierAllowed)
        assertTrue(agreement.exists())
    }

    @Test
    fun aScreenSeesHeldObservationsUntilTheSeparateYes() {
        val sending = launch()
        assertFalse(sending.holdsEarlierObservations.value)
        sending.earlierObservationsExist(true)
        assertTrue(sending.holdsEarlierObservations.value)
        sending.answer(allows = true)
        assertTrue(sending.holdsEarlierObservations.value)

        sending.allowEarlierObservations()
        assertFalse(sending.holdsEarlierObservations.value)

        sending.withdraw()
        assertTrue(sending.holdsEarlierObservations.value, "they are held again")
        sending.earlierObservationsExist(false)
        assertFalse(sending.holdsEarlierObservations.value)

        val local = launch(enabled = false)
        local.earlierObservationsExist(true)
        assertFalse(local.holdsEarlierObservations.value, "a build that cannot send offers nothing")
    }

    /** A folder with an entry exists like a file and cannot be deleted. */
    private fun makeUndeletable(file: File) = check(file.mkdir() && file.resolve("entry").createNewFile())
}
