package org.levarac.beid.shared.event

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.levarac.parallax.registry.RegistryHttpRequest
import org.levarac.parallax.registry.RegistryHttpTransport
import org.levarac.parallax.registry.createPlatformRegistryHttpTransport

/**
 * The Cloudflare Pages address of the levarac.org site. The analytics of the
 * levarac.org domain, which can show IP addresses, do not cover it.
 */
private const val SUGGESTED_EVENTS_URL: String = "https://levarac.pages.dev/beid-test-events.json"

private const val SUGGESTED_EVENTS_TIMEOUT_MILLIS: Int = 4_000

private const val MAX_SUGGESTED_EVENTS_BYTES: Int = 16 * 1_024

/** Cancellation handle for one read. After [cancel] no answer is delivered. */
public class SuggestedEventsRequest internal constructor(private val job: Job) {
    public fun cancel() {
        job.cancel()
    }
}

/**
 * Reads the published list once. Call it when the code entry screen opens
 * after onboarding, not at launch. [completion] runs on a background thread.
 */
public fun fetchSuggestedEvents(completion: (SuggestedEvents) -> Unit): SuggestedEventsRequest =
    SuggestedEventsFetcher(
        transport = createPlatformRegistryHttpTransport(),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    ).fetch(completion)

internal class SuggestedEventsFetcher(
    private val transport: RegistryHttpTransport,
    private val scope: CoroutineScope,
) {
    fun fetch(completion: (SuggestedEvents) -> Unit): SuggestedEventsRequest {
        val job = scope.launch {
            val events = readOrNull() ?: SuggestedEvents(emptyList())
            ensureActive()
            completion(events)
        }
        return SuggestedEventsRequest(job)
    }

    /**
     * The transport's own timeout restarts whenever data arrives, so the limit
     * for the whole request is set here. The transport runs beside this
     * coroutine and not inside it: on Android a blocking read ignores
     * cancellation, and waiting for it would exceed the limit.
     */
    private suspend fun readOrNull(): SuggestedEvents? {
        val pending = scope.async {
            try {
                transport.execute(suggestedEventsRequest())
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            }
        }
        val response = try {
            withTimeoutOrNull(SUGGESTED_EVENTS_TIMEOUT_MILLIS.toLong()) { pending.await() }
        } finally {
            pending.cancel()
        }
        if (response == null || response.statusCode != 200) return null
        if (response.bodyBytes.size > MAX_SUGGESTED_EVENTS_BYTES) return null
        return suggestedEventsFromJson(response.body)
    }
}

/**
 * The fixed User-Agent and Accept-Language replace the values that the
 * platform would send, which name the app version, the OS and the language.
 */
private fun suggestedEventsRequest(): RegistryHttpRequest = RegistryHttpRequest(
    method = "GET",
    url = SUGGESTED_EVENTS_URL,
    headers = mapOf(
        "Accept" to "application/json",
        "User-Agent" to "beid",
        "Accept-Language" to "*",
    ),
    timeoutMillis = SUGGESTED_EVENTS_TIMEOUT_MILLIS,
)
