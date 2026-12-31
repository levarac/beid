package org.levarac.beid.sensing

import android.util.Log
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.levarac.beid.persistence.DurableFiles
import org.levarac.beid.persistence.FolderNotSyncedException
import org.levarac.beid.shared.report.SendingChoice
import org.levarac.beid.shared.report.sendingChoiceAfterAnswer
import org.levarac.beid.shared.report.sendingChoiceAfterJoinAnswer
import org.levarac.beid.shared.report.sendingChoiceAfterSession
import org.levarac.beid.shared.report.sendingChoiceAfterWithdrawal
import org.levarac.beid.shared.report.sendingChoiceAtStart
import org.levarac.beid.shared.report.sendingChoiceWhenReportWaits

/**
 * The permission to send stored observations to the operators of events, for
 * this installation and all events (beid#951).
 *
 * [WindowObservationSubmissionDrain] needs both an enabled build and permission
 * to submit or look up a receipt. A build that cannot send ignores the grant in [file]
 * and neither requests nor accepts a new one.
 *
 * Observations of earlier builds were recorded under the promise that they
 * stay on the phone (beid#1229). They need a second yes of their own, stored in
 * [earlierFile], which counts only together with the permission.
 */
class ReportSending internal constructor(
    private val file: File,
    private val enabled: Boolean,
    private val earlierFile: File = file.resolveSibling("earlier-observations-allowed-v1"),
) {
    private val _choice = MutableStateFlow(sendingChoiceAtStart(isAllowed = enabled && file.exists()))
    val choice: StateFlow<SendingChoice> = _choice.asStateFlow()

    /** Whether observations of earlier builds may be sent too. */
    @Volatile
    internal var isEarlierAllowed: Boolean = isAllowed && earlierFile.exists()
        private set

    private var hasEarlierObservations = false
    private val _holdsEarlierObservations = MutableStateFlow(false)

    /** Observations of earlier builds stay on this phone until [allowEarlierObservations]. */
    val holdsEarlierObservations: StateFlow<Boolean> = _holdsEarlierObservations.asStateFlow()

    /** The state of the session in this process. Without one, no session is open. */
    @Volatile
    private var session: StateFlow<EventJoinUiState>? = null

    /** Runs after each yes. */
    @Volatile
    internal var onAllowed: () -> Unit = {}

    internal val isAllowed: Boolean get() = enabled && _choice.value.isAllowed
    internal val isEnabled: Boolean get() = enabled

    /** The answer given before a join. The join goes on with either answer. */
    fun answerAtJoin(allows: Boolean) = answer(allows) { sendingChoiceAfterJoinAnswer(it, allows) }

    /**
     * The answer to the question that a waiting report has raised, and the yes
     * given in Account. Closing the question without an answer is a no.
     */
    fun answer(allows: Boolean) = answer(allows) { sendingChoiceAfterAnswer(it, allows, isInSession()) }

    /**
     * The separate yes to sending the observations of earlier builds. Without
     * the permission to send it does nothing.
     */
    fun allowEarlierObservations() {
        synchronized(this) {
            // As for the permission, a yes counts only once it is stored.
            if (!isAllowed || isEarlierAllowed || !store(earlierFile)) return
            isEarlierAllowed = true
            updateHeldObservations()
        }
        onAllowed()
    }

    /**
     * Ends the permission, and with it the one for the observations of earlier
     * builds. A transfer that has begun may still arrive.
     *
     * `false` means that the phone could not store this. Sending is then off
     * only until the app is closed, and the person has to know it.
     */
    @Synchronized
    fun withdraw(): Boolean {
        _choice.value = sendingChoiceAfterWithdrawal(isInSession())
        isEarlierAllowed = false
        updateHeldObservations()
        // In this order, so that an interruption never leaves the second yes
        // alone. The permission has to go also when the first deletion fails.
        val earlierEnded = delete(earlierFile)
        return delete(file) && earlierEnded
    }

    /**
     * Runs [startRequest] only with the permission; `false` without it. For an
     * observation of an earlier build ([isEarlier]) that includes the second yes.
     * [withdraw] waits for it, so no request begins after a withdrawal.
     */
    @Synchronized
    internal fun whileAllowed(isEarlier: Boolean = false, startRequest: () -> Unit): Boolean {
        if (!isAllowed || (isEarlier && !isEarlierAllowed)) return false
        startRequest()
        return true
    }

    /** A stored report is due, and the permission is missing. */
    @Synchronized
    internal fun reportWaits() {
        if (!enabled) return
        _choice.value = sendingChoiceWhenReportWaits(_choice.value)
    }

    /** Whether the queue has unfinished observations of earlier builds. */
    @Synchronized
    internal fun earlierObservationsExist(exist: Boolean) {
        hasEarlierObservations = exist
        updateHeldObservations()
    }

    private fun updateHeldObservations() {
        _holdsEarlierObservations.value = enabled && hasEarlierObservations && !isEarlierAllowed
    }

    /** Follows a new session holder. A "no" given to an earlier one has ended with it. */
    internal fun follow(state: StateFlow<EventJoinUiState>) {
        session = state
        sessionEnded()
    }

    /**
     * A session has ended, or a join has failed. The state must say so before
     * this call, because an answer reads it.
     */
    @Synchronized
    internal fun sessionEnded() {
        _choice.value = sendingChoiceAfterSession(_choice.value)
    }

    private fun answer(allows: Boolean, next: (SendingChoice) -> SendingChoice) {
        if (!enabled) return
        synchronized(this) {
            // A yes counts only once it is stored. Otherwise the app asks again.
            // A second yes that is left over from an earlier permission must not count again.
            if (allows && !isAllowed && !(removeLeftover(earlierFile) && store(file))) return
            _choice.value = next(_choice.value)
        }
        if (allows) onAllowed()
    }

    private fun removeLeftover(file: File): Boolean = !file.exists() || delete(file)

    private fun delete(file: File): Boolean = try {
        if (!file.delete() && file.exists()) throw IOException("The file is still there")
        DurableFiles.syncDirectory(requireNotNull(file.absoluteFile.parentFile))
        true
    } catch (error: IOException) {
        warn("a permission that has ended could not be deleted", error)
        false
    }

    private fun store(file: File): Boolean = try {
        DurableFiles.replace(file, ByteArray(0))
        true
    } catch (_: FolderNotSyncedException) {
        // At worst a power loss undoes the yes, and the app asks again.
        true
    } catch (error: IOException) {
        warn("the permission to send could not be stored", error)
        false
    }

    private fun isInSession(): Boolean = when (session?.value) {
        EventJoinUiState.RequestingPermission,
        EventJoinUiState.VerifyingRegistry,
        is EventJoinUiState.Sensing,
        -> true

        else -> false
    }

    private fun warn(message: String, error: IOException) {
        try {
            Log.w("BeidReportSending", message, error)
        } catch (_: RuntimeException) {
            // No logger in a plain JVM test.
        }
    }

    internal companion object {
        fun defaultFile(filesDir: File): File = File(filesDir, "report-sending-allowed-v2")
    }
}
