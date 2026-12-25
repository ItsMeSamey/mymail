package app.smallthings.email.compat.feature.account.server.certificate.ui

import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.Test
import okio.ByteString.Companion.decodeHex

class FingerprintFormatterTest {
    @Test
    fun `fingerprint preserves bytes and only breaks at separators`() {
        assertThat(DefaultFingerprintFormatter().format("0088FF".decodeHex()))
            .isEqualTo("00:\u200B88:\u200BFF")
    }
}

class ServerNameFormatterTest {
    private val formatter = DefaultServerNameFormatter()

    @Test
    fun hostname() {
        assertThat(formatter.format("domain.example")).isEqualTo("domain.\u200Bexample")
    }

    @Test
    fun `IPv4 address`() {
        assertThat(formatter.format("127.0.0.1")).isEqualTo("127.\u200B0.\u200B0.\u200B1")
    }

    @Test
    fun `IPv6 address`() {
        assertThat(formatter.format("2001:db8::1"))
            .isEqualTo("2001:\u200B0db8:\u200B0000:\u200B0000:\u200B0000:\u200B0000:\u200B0000:\u200B0001")
    }
}
