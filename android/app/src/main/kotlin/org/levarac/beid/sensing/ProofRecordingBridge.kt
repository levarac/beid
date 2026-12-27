package org.levarac.beid.sensing

import java.io.IOException
import java.time.Instant
import java.util.UUID
import org.levarac.beid.persistence.ProofRecord
import org.levarac.beid.persistence.ProofRecordStore

/**
 * Adapts native proof-recording events into [ProofRecordStore] writes.
 * Intended to be wired to three callback properties `#235` is adding to
 * [EventJoinCoordinator] (`onProofCollected`/`onPeersVerifiedChanged`/
 * `onProofSignatureStateChanged`) — not yet landed in this worktree, so
 * built and unit-tested standalone here (beid#121) rather than wired at the
 * call site.
 *
 * **Threading**: the exact dispatcher/thread these methods will be invoked
 * on is still being confirmed with `#235` (unresolved as of this writing).
 * These methods MUST be, and are, safe to call from any thread, without
 * assuming a specific one: [ProofRecordStore] holds two locks for this —
 * [org.levarac.beid.persistence.JsonRecordFileStore]'s internal
 * `synchronized(lock)` protects the durable file, and [ProofRecordStore]'s
 * own outer lock makes each of its methods' "durable write, then
 * `recordsFlow` assignment" sequence atomic as a whole, so a
 * [ProofRecordStore.recordsFlow] read can never observe a state older than
 * the durable file for a write that already completed. (An outer-lock-only
 * fix would not be enough on its own either: it's the *pair*, one per
 * layer, that closes the gap — see [ProofRecordStore]'s own kdoc for the
 * two-step-interleaving failure mode this closes.) A real Android callback
 * data race landed in this repo two days before this class was written
 * (commit `1c7db20`), from exactly this kind of unstated threading
 * assumption — do not remove either of [ProofRecordStore]'s locks even
 * once a confirmed single-thread guarantee would make them look redundant;
 * keep this reasoning attached to the call sites it protects.
 *
 * **Failed writes** (beid#1114): these methods run inside the Bluetooth event
 * handler, so an [IOException] stops here. What could not be saved is kept in
 * memory and tried again at the next change of the number of people and once
 * more in [onProofSessionEnding]. This instance's own monitor guards that
 * state; production callers already hold the session file lock when they
 * enter, so the two are always taken in that order.
 */
class ProofRecordingBridge(
    internal val proofRecordStore: ProofRecordStore,
    private val now: () -> Instant = Instant::now,
) {
    private var writeWarnings = RecordWriteWarnings()

    /** The session's record while its first save has not succeeded. */
    private var unsavedRecord: ProofRecord? = null

    /** The newest number of people while the store does not have it. */
    private var unsavedPeersVerified: Int? = null

    internal fun shared(owner: SessionCheckpointRuntimeOwner) =
        ProofRecordingBridge(owner.proofRecordStore(proofRecordStore.file, proofRecordStore), now)

    @Synchronized
    fun onProofCollected(proofId: UUID, session: ScanEventSession, peersVerified: Int) {
        writeWarnings.beginSession()
        unsavedRecord = ProofRecord(
            id = proofId,
            eventCode = session.eventCode,
            eventName = session.eventName,
            eventIdHex = session.eventIdHex,
            createdAt = now(),
            peersVerified = peersVerified,
        )
        savePeersVerified(proofId, peersVerified)
    }

    @Synchronized
    fun onPeersVerifiedChanged(proofId: UUID, peersVerified: Int) {
        savePeersVerified(proofId, peersVerified)
    }

    /** Move any retry and its warning budget out of the next recording's way. */
    @Synchronized
    internal fun detachEndingSession(): ProofRecordingBridge {
        val ending = ProofRecordingBridge(proofRecordStore, now)
        ending.unsavedRecord = unsavedRecord
        ending.unsavedPeersVerified = unsavedPeersVerified
        ending.writeWarnings = writeWarnings
        unsavedRecord = null
        unsavedPeersVerified = null
        writeWarnings = RecordWriteWarnings()
        return ending
    }

    /** Tries once more to save what an earlier write could not, then forgets it either way. */
    @Synchronized
    internal fun onProofSessionEnding(proofId: UUID) {
        unsavedPeersVerified?.let { savePeersVerified(proofId, it) }
        unsavedRecord = null
        unsavedPeersVerified = null
    }

    private fun savePeersVerified(proofId: UUID, peersVerified: Int) {
        unsavedPeersVerified = peersVerified
        val firstSave = unsavedRecord?.takeIf { it.id == proofId }
        try {
            // The store already has the record when only its folder could not be written.
            if (firstSave != null && proofRecordStore.recordForId(proofId) == null) {
                proofRecordStore.add(firstSave.copy(peersVerified = peersVerified))
            } else {
                proofRecordStore.updatePeersVerified(proofId, peersVerified)
            }
        } catch (error: IOException) {
            writeWarnings.warn(RecordWriteKind.EVENT_RECORD, error)
            return
        }
        unsavedRecord = null
        unsavedPeersVerified = null
    }

    /** The coordinator writes the signed record itself at the session end; its failure belongs to the same warnings. */
    @Synchronized
    internal fun onSignedRecordWriteFailed(error: IOException) = writeWarnings.warn(RecordWriteKind.EVENT_RECORD, error)

    /** The coordinator has committed signature state; this path only notifies readers. */
    internal fun onProofSignatureStatePersisted() = proofRecordStore.notifyRecordsChanged()

    /** Needs no retry of its own: the session end writes both flags again from the stored evidence. */
    @Synchronized
    fun onProofSignatureStateChanged(proofId: UUID, hasSelfProof: Boolean, hasBinding: Boolean) {
        try {
            proofRecordStore.updateSignatureState(proofId, hasSelfProof, hasBinding)
        } catch (error: IOException) {
            writeWarnings.warn(RecordWriteKind.EVENT_RECORD, error)
        }
    }
}
