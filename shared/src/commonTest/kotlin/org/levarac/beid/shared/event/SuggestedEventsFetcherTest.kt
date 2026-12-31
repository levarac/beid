package org.levarac.beid.shared.event

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.levarac.parallax.registry.RegistryHttpRequest
import org.levarac.parallax.registry.RegistryHttpResponse
import org.levarac.parallax.registry.RegistryHttpTransport
import org.levarac.parallax.registry.RegistryTransportTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val LIST = """{"version": 1, "events": [{"code": "SAMPLE-ONE", "startsAt": 1000, "endsAt": 2000}]}"""

/** Every test uses this in place of the network. */
private class FakeTransport(
    private val respond: suspend (RegistryHttpRequest) -> RegistryHttpResponse,
) : RegistryHttpTransport {
    val requests = mutableListOf<RegistryHttpRequest>()

    override suspend fun execute(request: RegistryHttpRequest): RegistryHttpResponse {
        requests += request
        return respond(request)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SuggestedEventsFetcherTest {
    /** One entry for each answer: the code that is suggested at second 1500. */
    private val answers = mutableListOf<String?>()

    private fun TestScope.fetch(transport: RegistryHttpTransport): SuggestedEventsRequest =
        SuggestedEventsFetcher(transport, backgroundScope).fetch { answers += it.eventCodeAt(1500) }

    private fun TestScope.assertSuggestsNothing(
        respond: suspend (RegistryHttpRequest) -> RegistryHttpResponse,
    ) {
        answers.clear()
        fetch(FakeTransport(respond))
        advanceTimeBy(10_000)
        assertEquals(listOf<String?>(null), answers)
    }

    @Test
    fun theRequestIsOneGetWithNothingButThreeFixedHeaders() = runTest {
        val transport = FakeTransport { RegistryHttpResponse(statusCode = 200, body = LIST) }
        fetch(transport)
        advanceTimeBy(10_000)

        assertEquals(
            listOf(
                RegistryHttpRequest(
                    method = "GET",
                    url = "https://levarac.pages.dev/beid-test-events.json",
                    headers = mapOf(
                        "Accept" to "application/json",
                        "User-Agent" to "beid",
                        "Accept-Language" to "*",
                    ),
                    body = null,
                    timeoutMillis = 4_000,
                ),
            ),
            transport.requests,
        )
        assertEquals(listOf<String?>("sample-one"), answers)
    }

    @Test
    fun onlyStatus200IsUsed() = runTest {
        for (status in listOf(201, 204, 206, 301, 302, 304, 404, 500, 503)) {
            assertSuggestsNothing { RegistryHttpResponse(statusCode = status, body = LIST) }
        }
    }

    @Test
    fun anHtmlPageWithStatus200SuggestsNothing() = runTest {
        assertSuggestsNothing {
            RegistryHttpResponse(
                statusCode = 200,
                body = "<!DOCTYPE html>\n<html lang=\"en\"><head><title>Levarac</title></head></html>",
            )
        }
    }

    @Test
    fun aFailedRequestSuggestsNothing() = runTest {
        assertSuggestsNothing { throw IllegalStateException("offline") }
        assertSuggestsNothing { throw RegistryTransportTimeoutException() }
    }

    @Test
    fun aResponseOf16384BytesIsUsedAndOneMoreByteIsNot() = runTest {
        fetch(FakeTransport { RegistryHttpResponse(statusCode = 200, body = LIST.padEnd(16_384)) })
        advanceTimeBy(10_000)
        assertEquals(listOf<String?>("sample-one"), answers)

        assertSuggestsNothing { RegistryHttpResponse(statusCode = 200, body = LIST.padEnd(16_385)) }
    }

    @Test
    fun theSizeLimitCountsBytesAndNotCharacters() = runTest {
        // "é" is one character and two bytes in UTF-8.
        val body = LIST.dropLast(1) + ""","note": "${"é".repeat(8_192)}"}"""
        assertTrue(body.length < 16_384)
        assertSuggestsNothing { RegistryHttpResponse(statusCode = 200, body = body) }
    }

    @Test
    fun theWholeRequestHasFourSeconds() = runTest {
        fetch(FakeTransport {
            delay(3_999)
            RegistryHttpResponse(statusCode = 200, body = LIST)
        })
        advanceTimeBy(10_000)
        assertEquals(listOf<String?>("sample-one"), answers)

        assertSuggestsNothing {
            delay(4_001)
            RegistryHttpResponse(statusCode = 200, body = LIST)
        }
    }

    @Test
    fun aTransportThatIgnoresCancellationDoesNotExtendTheFourSeconds() = runTest {
        fetch(FakeTransport {
            withContext(NonCancellable) { delay(60_000) }
            RegistryHttpResponse(statusCode = 200, body = LIST)
        })
        advanceTimeBy(3_999)
        assertTrue(answers.isEmpty())
        advanceTimeBy(2)
        assertEquals(listOf<String?>(null), answers)
        advanceTimeBy(60_000)
        assertEquals(listOf<String?>(null), answers)
    }

    @Test
    fun aCancelledRequestStopsTheTransportAndDeliversNoAnswer() = runTest {
        val stopped = CompletableDeferred<Unit>()
        val request = fetch(FakeTransport {
            try {
                delay(1_000)
            } catch (error: CancellationException) {
                stopped.complete(Unit)
                throw error
            }
            RegistryHttpResponse(statusCode = 200, body = LIST)
        })
        advanceTimeBy(500)
        request.cancel()
        runCurrent()
        assertTrue(stopped.isCompleted)
        advanceTimeBy(10_000)
        advanceUntilIdle()
        assertTrue(answers.isEmpty())
    }
}
