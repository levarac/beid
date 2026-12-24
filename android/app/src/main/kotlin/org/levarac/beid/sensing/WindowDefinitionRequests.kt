package org.levarac.beid.sensing

import java.util.concurrent.Executor
import java.util.concurrent.Executors
import org.levarac.beid.shared.report.isRegistryUnreachable
import org.levarac.parallax.submission.SubmissionOperatorConfiguration

/** Which definition of an event is in force at a time? Asked for one closed window. */
internal data class WindowDefinitionQuestion(
    val windowId: String,
    val eventIdHex: String,
    val observedAtEpochSeconds: Long,
)

/**
 * Asks the registry for the definitions that closed windows wait for, and has
 * those windows signed (beid#1150).
 *
 * There is no timer here. [WindowObservationSubmissionDrain.start] calls [ask]
 * when a window has closed, when the app comes to the foreground and when it
 * starts, and its `drain` does when a report is sent again.
 *
 * One pass runs at a time, on [executor] and never on the calling thread. It
 * asks for one window after the other and at most once for each. A definition
 * signs every window its period contains, so most windows need no question of
 * their own. A window for which the registry has no definition is not asked
 * for again at every occasion. [accumulator] leaves it out until it is due.
 *
 * [lock] guards only the state of the pass. It is never held during a call to
 * [accumulator] or [source], because [ask] is called under the monitor of the
 * accumulator.
 */
internal class WindowDefinitionRequests(
    private val accumulator: WindowObservationAccumulator,
    private val source: DefinitionSource,
    private val executor: Executor = backgroundExecutor(),
    /** At least one window has a signature now and can be sent. */
    private val onSigned: () -> Unit,
) {
    fun interface DefinitionSource {
        /**
         * Answers with the definition in force at [observedAtEpochSeconds],
         * or with the wire name of the registry's error.
         *
         * Expressed as a [SubmissionOperatorConfiguration], which holds the
         * digest, the period, the address and the receipt key of one
         * definition, for the reason given at the drain's resolver.
         */
        fun definitionAt(
            eventIdHex: String,
            observedAtEpochSeconds: Long,
            completion: (configuration: SubmissionOperatorConfiguration?, errorCode: String?) -> Unit,
        )
    }

    private val lock = Any()
    private var running = false
    private var lookAgain = false
    private val asked = mutableSetOf<String>()

    /**
     * Starts a pass. During a pass it only makes that pass look for new
     * windows before it ends, or start over if the registry was out of reach.
     */
    fun ask() {
        synchronized(lock) {
            if (running) {
                lookAgain = true
                return
            }
            running = true
            lookAgain = false
            asked.clear()
        }
        executor.execute(::step)
    }

    private fun step(): Unit = endingPassOnFailure {
        val steps = accumulator.closedUnsignedWindowIds().map(accumulator::signClosedWindow)
        if (steps.any { it is ClosedWindowStep.Signed }) onSigned()
        val questions = steps.filterIsInstance<ClosedWindowStep.NeedsDefinition>().map { it.question }
        var stepAgain = false
        val next = synchronized(lock) {
            questions.firstOrNull { asked.add(it.windowId) }.also {
                if (it == null) {
                    stepAgain = lookAgain
                    running = lookAgain
                    lookAgain = false
                }
            }
        }
        if (next != null) {
            source.definitionAt(next.eventIdHex, next.observedAtEpochSeconds) { configuration, errorCode ->
                val answeredAt = accumulator.answerTime()
                executor.execute { onAnswer(next, configuration, errorCode, answeredAt) }
            }
        } else if (stepAgain) {
            executor.execute(::step)
        }
    }

    private fun onAnswer(
        question: WindowDefinitionQuestion,
        configuration: SubmissionOperatorConfiguration?,
        errorCode: String?,
        answeredAt: Long,
    ): Unit = endingPassOnFailure {
        accumulator.receiveDefinitionAnswer(question, configuration, errorCode, answeredAt)
        if (isRegistryUnreachable(errorCode)) endUnreachablePass() else step()
    }

    /** An occasion that came during this pass gets one pass of its own, which asks again. */
    private fun endUnreachablePass() {
        val startsOver = synchronized(lock) {
            running = lookAgain
            lookAgain = false
            asked.clear()
            running
        }
        if (startsOver) executor.execute(::step)
    }

    private fun endPass() = synchronized(lock) { running = false }

    /**
     * The windows stay as they are and the next occasion tries again. This
     * runs at every start of the app, so nothing here may end the process.
     */
    private inline fun endingPassOnFailure(action: () -> Unit) {
        try {
            action()
        } catch (error: Exception) {
            endPass()
            logRuntimeDiagnostic("window_definition outcome=pass_ended type=${error.javaClass.simpleName}")
        }
    }

    private companion object {
        fun backgroundExecutor(): Executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "beid-window-definition").apply { isDaemon = true }
        }
    }
}
