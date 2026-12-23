package org.levarac.beid.sensing

import java.net.URI
import org.levarac.beid.persistence.SubmissionRecord
import org.levarac.beid.shared.report.UnsentWindowOperatorInput
import org.levarac.beid.shared.report.addUnsentWindowOperator
import org.levarac.beid.shared.report.createUnsentWindowOperatorInput

/**
 * Names the operator of every window that is not yet accepted or stopped, for
 * the shared ledger's selection (beid#1118). This is the only place where
 * Android builds the key.
 *
 * The key is the origin of the submission endpoint, as on iOS
 * (`submissionOperatorOrigin` in `ReportSubmissionRuntime.swift`). The operator
 * ID is a hash of the receipt key. Two events can use different receipt keys
 * on one server, and they fail together when that server is unavailable.
 *
 * A window that opened without a verified Event Definition has no endpoint
 * until the drain asks the registry. A definition names one operator, so such a
 * window takes the endpoint that another window of the same event and
 * definition has, also one that is accepted or stopped. Another definition of
 * the event can name another operator (beid#1150). Without such a window, the
 * event and the definition are the key, and a failing registry read holds back
 * the windows of that definition only.
 * Once the registry answers, the drain puts the report back if an older one
 * waits for the same operator. This leaves one limit: while the address for a
 * definition was never learned, a later report of another one can be sent
 * first, although both have the same operator.
 *
 * A window without a record gets no key. The ledger lets such windows wait
 * for each other.
 */
internal fun submissionOperatorInput(records: List<SubmissionRecord>): UnsentWindowOperatorInput {
    val unfinished = records.filter { it.acceptanceReceiptHex == null && it.terminalErrorCode == null }
    val definitionsToLookUp = unfinished.filter { it.submissionEndpoint == null }.map { it.definition }.toSet()
    val endpointsByDefinition = mutableMapOf<Pair<String, String?>, String>()
    records.forEach { record ->
        val endpoint = record.submissionEndpoint
        if (endpoint != null && record.definition in definitionsToLookUp) endpointsByDefinition[record.definition] = endpoint
    }
    val originsByEndpoint = (unfinished.mapNotNull { it.submissionEndpoint } + endpointsByDefinition.values)
        .distinct()
        .associateWith(::submissionOperatorOrigin)
    val input = createUnsentWindowOperatorInput()
    unfinished.forEach { record ->
        val key = originsByEndpoint[record.submissionEndpoint ?: endpointsByDefinition[record.definition]]
            ?: "definition:${record.eventIdHex}:${record.eventDefinitionDigestHex}"
        addUnsentWindowOperator(input, record.windowId, key)
    }
    return input
}

private val SubmissionRecord.definition: Pair<String, String?>
    get() = eventIdHex to eventDefinitionDigestHex

/** Scheme, host and port. The path does not matter: one server answers for all of them. */
internal fun submissionOperatorOrigin(endpoint: String): String? {
    val uri = runCatching { URI(endpoint) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val port = when {
        uri.port != -1 -> uri.port
        scheme == "https" -> 443
        scheme == "http" -> 80
        else -> return null
    }
    return "$scheme://$host:$port"
}
