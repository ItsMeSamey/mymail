package app.smallthings.email.compat.feature.account.oauth.data.loopback

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.CodeVerifierUtil
import net.openid.appauth.ResponseTypeValues
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

class LoopbackCallbackValidatorTest {
    private val testSubject = LoopbackCallbackValidator("http://127.0.0.1:45000/fastmail", "expected-state")

    @Test
    fun `accepts code for exact callback and state`() {
        val result = testSubject.validate(
            "GET /fastmail?code=authorization-code&state=expected-state HTTP/1.1", "127.0.0.1:45000",
        )
        assertThat(result.toString()).isEqualTo(
            "http://127.0.0.1:45000/fastmail?code=authorization-code&state=expected-state",
        )
    }

    @Test
    fun `accepts provider error only with matching state`() {
        assertThat(validate("error=access_denied&state=expected-state")).isNotNull()
        assertThat(validate("error=access_denied&state=wrong")).isNull()
        assertThat(validate("error=access_denied")).isNull()
    }

    @Test
    fun `rejects missing mismatched duplicate or encoded duplicate state`() {
        listOf(
            "code=one", "code=one&state=wrong", "code=one&state=expected-state&state=expected-state",
            "code=one&state=expected-state&%73tate=expected-state",
        ).forEach { assertThat(validate(it)).isNull() }
    }

    @Test
    fun `rejects duplicate code or simultaneous code and error`() {
        listOf(
            "code=one&code=two&state=expected-state",
            "code=one&error=access_denied&state=expected-state",
            "code=&state=expected-state", "state=expected-state",
        ).forEach { assertThat(validate(it)).isNull() }
    }

    @Test
    fun `rejects wrong method path authority port and fragment`() {
        listOf(
            "POST /fastmail?code=one&state=expected-state HTTP/1.1",
            "GET /?code=one&state=expected-state HTTP/1.1",
            "GET //evil.test/fastmail?code=one&state=expected-state HTTP/1.1",
            "GET http://127.0.0.1:45000/fastmail?code=one&state=expected-state HTTP/1.1",
            "GET /fastmail?code=one&state=expected-state#fragment HTTP/1.1",
        ).forEach { assertThat(testSubject.validate(it, "127.0.0.1:45000")).isNull() }
        listOf(null, "127.0.0.1", "127.0.0.1:45001", "localhost:45000", "evil.test:45000")
            .forEach { host ->
                assertThat(testSubject.validate("GET /fastmail?code=one&state=expected-state HTTP/1.1", host)).isNull()
            }
    }

    @Test
    fun `rejects oversized malformed and control bearing query`() {
        listOf(
            "code=%zz&state=expected-state",
            "code=one%0d%0a&state=expected-state",
            "code=" + "a".repeat(8192) + "&state=expected-state",
        ).forEach { assertThat(validate(it)).isNull() }
    }

    @Test
    fun `preserves empty registered path as root callback`() {
        val testSubject = LoopbackCallbackValidator("http://localhost:45001", "state")
        assertThat(testSubject.validate("GET /?code=one&state=state HTTP/1.1", "localhost:45001")).isNotNull()
        assertThat(testSubject.validate("GET /fastmail?code=one&state=state HTTP/1.1", "localhost:45001")).isNull()
    }

    @Test
    fun `port replacement retains escaped registered path exactly`() {
        val redirect = URI("http://localhost/a%2Fb/%25value").withLoopbackPort(45000)
        assertThat(redirect.toASCIIString()).isEqualTo("http://localhost:45000/a%2Fb/%25value")
        val testSubject = LoopbackCallbackValidator(redirect.toASCIIString(), "state")
        assertThat(testSubject.validate(
            "GET /a%2Fb/%25value?code=one&state=state HTTP/1.1", "localhost:45000",
        )?.rawPath).isEqualTo("/a%2Fb/%25value")
        assertThat(testSubject.validate(
            "GET /a/b/%25value?code=one&state=state HTTP/1.1", "localhost:45000",
        )).isNull()
    }

    private fun validate(query: String) =
        testSubject.validate("GET /fastmail?$query HTTP/1.1", "127.0.0.1:45000")
}

@RunWith(RobolectricTestRunner::class)
class LoopbackOAuthSessionTest {
    @Test
    fun `callback retains original request and result can only be consumed once`() = runBlocking {
        val request = request()
        val completions = AtomicInteger()
        val testSubject = LoopbackOAuthSession("capability", "app.smallthings.email", request) { completions.incrementAndGet() }
        try {
            testSubject.start()
            val ready = testSubject.awaitReady()
            assertThat(ready.request.clientId).isEqualTo(request.clientId)
            assertThat(ready.request.codeVerifier).isEqualTo(request.codeVerifier)
            assertThat(ready.request.state).isEqualTo(request.state)
            assertThat(ready.request.redirectUri.path).isEqualTo("/fastmail")
            assertThat(ready.request.redirectUri.port > 0).isTrue()
            assertThat(send(ready.request, "wrong-state")).isEqualTo("HTTP/1.1 400 Bad Request")
            assertThat(testSubject.hasResult()).isEqualTo(false)
            assertThat(send(ready.request, request.state!!)).isEqualTo("HTTP/1.1 302 Found")
            val result = withTimeout(5000) { testSubject.state.filterIsInstance<LoopbackOAuthSession.State.Complete>().first() }
            val response = AuthorizationResponse.fromIntent(result.result)
            assertThat(response).isNotNull()
            assertThat(response!!.request.codeVerifier).isEqualTo(request.codeVerifier)
            assertThat(response.request.redirectUri).isEqualTo(ready.request.redirectUri)
            assertThat(testSubject.takeResult()).isNotNull()
            assertThat(testSubject.takeResult()).isNull()
            testSubject.cancel()
            assertThat(completions.get()).isEqualTo(1)
        } finally {
            testSubject.close()
        }
    }

    @Test
    fun `finishing visible activity during completion does not close response socket`() = runBlocking {
        lateinit var testSubject: LoopbackOAuthSession
        testSubject = LoopbackOAuthSession("capability", "app.smallthings.email", request()) { testSubject.close() }
        try {
            testSubject.start()
            val ready = testSubject.awaitReady()
            assertThat(send(ready.request, ready.request.state!!)).isEqualTo("HTTP/1.1 302 Found")
            assertThat(testSubject.hasResult()).isTrue()
        } finally {
            testSubject.close()
        }
    }

    @Test
    fun `stalled local connection does not block valid callback`() = runBlocking {
        val testSubject = LoopbackOAuthSession("capability", "app.smallthings.email", request()) {}
        try {
            testSubject.start()
            val ready = testSubject.awaitReady()
            Socket("127.0.0.1", ready.request.redirectUri.port).use { stalled ->
                stalled.soTimeout = 3000
                assertThat(send(ready.request, ready.request.state!!)).isEqualTo("HTTP/1.1 302 Found")
                assertThat(stalled.getInputStream().read()).isEqualTo(-1)
            }
        } finally {
            testSubject.close()
        }
    }

    @Test
    fun `cancel before listener startup cannot launch browser or revive session`() = runBlocking {
        val testSubject = LoopbackOAuthSession("capability", "app.smallthings.email", request()) {}
        try {
            testSubject.cancel()
            testSubject.start()
            assertThat(testSubject.state.value is LoopbackOAuthSession.State.Complete).isTrue()
            assertThat(testSubject.takeBrowserRequest()).isNull()
        } finally {
            testSubject.close()
        }
    }

    @Test
    fun `concurrent requests have separate ports and verifiers`() = runBlocking {
        val first = LoopbackOAuthSession("first", "app.smallthings.email", request("one")) {}
        val second = LoopbackOAuthSession("second", "app.smallthings.email", request("two")) {}
        try {
            first.start()
            second.start()
            val firstRequest = first.awaitReady().request
            val secondRequest = second.awaitReady().request
            assertThat(firstRequest.redirectUri.port).isNotEqualTo(secondRequest.redirectUri.port)
            assertThat(firstRequest.codeVerifier).isNotEqualTo(secondRequest.codeVerifier)
            first.cancel()
            assertThat(second.state.value is LoopbackOAuthSession.State.Ready).isTrue()
            assertThat(send(secondRequest, "one")).isEqualTo("HTTP/1.1 400 Bad Request")
            assertThat(send(secondRequest, "two")).isEqualTo("HTTP/1.1 302 Found")
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun `occupied registered port fails instead of silently changing redirect`() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { occupied ->
            val testSubject = LoopbackOAuthSession("capability", "app.smallthings.email",
                request(redirect = "http://127.0.0.1:${occupied.localPort}/fastmail")) {}
            try {
                testSubject.start()
                withTimeout(5000) { testSubject.state.filterIsInstance<LoopbackOAuthSession.State.Complete>().first() }
                assertThat(testSubject.takeBrowserRequest()).isNull()
            } finally {
                testSubject.close()
            }
        }
    }

    @Test
    fun `process death cancels restored activity without reconstructing request`() {
        val savedState = Bundle().apply { putString("email.oauth.loopback.session", "missing-session") }
        val controller = Robolectric.buildActivity(LoopbackOAuthActivity::class.java, Intent()).create(savedState)
        try {
            assertThat(controller.get().isFinishing).isTrue()
            assertThat(shadowOf(controller.get()).resultCode).isEqualTo(Activity.RESULT_CANCELED)
        } finally {
            controller.destroy()
        }
    }

    private suspend fun LoopbackOAuthSession.awaitReady() =
        withTimeout(5000) { state.filterIsInstance<LoopbackOAuthSession.State.Ready>().first() }

    private fun send(request: AuthorizationRequest, state: String): String =
        Socket("127.0.0.1", request.redirectUri.port).use { socket ->
            socket.soTimeout = 3000
            socket.getOutputStream().write(
                ("GET ${request.redirectUri.path}?code=code&state=$state HTTP/1.1\r\n" +
                    "Host: ${request.redirectUri.host}:${request.redirectUri.port}\r\n\r\n").toByteArray(),
            )
            socket.getInputStream().bufferedReader().readLine()
        }

    private fun request(state: String = "state", redirect: String = "http://127.0.0.1/fastmail") =
        AuthorizationRequest.Builder(
            AuthorizationServiceConfiguration(Uri.parse("https://provider.test/authorize"), Uri.parse("https://provider.test/token")),
            "client", ResponseTypeValues.CODE, Uri.parse(redirect),
        ).setState(state).setCodeVerifier(CodeVerifierUtil.generateRandomCodeVerifier()).build()
}
