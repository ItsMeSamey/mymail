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
