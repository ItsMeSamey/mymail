package app.smallthings.email.cli.weblate.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class WeblateLoggingTest {
    @Test
    fun `verbose diagnostics redact authorization without changing the request`() = runBlocking {
        val syntheticToken = "Token redaction-fixture"
        for (level in listOf(LogLevel.HEADERS, LogLevel.ALL)) {
            val logs = ConcurrentLinkedQueue<String>()
            val engine = MockEngine { request ->
                assertEquals(syntheticToken, request.headers[HttpHeaders.Authorization])
                respondOk("Synthetic response")
            }
            val client = HttpClient(engine) {
                configureWeblateLogging(level, object : Logger {
                    override fun log(message: String) {
                        logs.add(message)
                    }
                })
            }
            try {
                assertEquals("Synthetic response", client.get("https://example.test/") {
                    header("aUtHoRiZaTiOn", syntheticToken)
                    header("X-Sample-Header", "visible fixture")
                }.bodyAsText())
            } finally {
                client.close()
                engine.close()
            }

            val output = logs.joinToString()
            assertTrue(output.contains("visible fixture"))
            assertFalse(output.contains(syntheticToken))
        }
    }
}
