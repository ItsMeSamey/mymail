package app.smallthings.email.compat.feature.account.oauth.data.loopback

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import java.net.URI
import org.junit.Test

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
