package dev.welles.notes.core.sync

import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PostEventsTest {
    private val error = RuntimeException("sse")

    @Test
    fun a_stream_that_breaks_off_is_the_connection_not_the_access() {
        assertIs<ApiException.Network>(eventsFailure(200, error, java.io.IOException("reset")))
        assertIs<ApiException.Network>(eventsFailure(null, error, null))
        val timeout = eventsFailure(200, error, HttpRequestTimeoutException("u", 1))
        assertTrue(timeout is ApiException.Network && timeout.timedOut)
    }

    @Test
    fun answers_before_the_stream_keep_their_meaning() {
        assertIs<ApiException.Unauthorized>(eventsFailure(200, error, null)) // a login page, no event stream
        assertIs<ApiException.Unauthorized>(eventsFailure(403, error, null))
        assertIs<ApiException.Unauthorized>(eventsFailure(302, error, null))
        assertIs<ApiException.ProtocolUnsupported>(eventsFailure(426, error, null))
        assertEquals(503, (eventsFailure(503, error, null) as ApiException.Http).status)
    }
}
