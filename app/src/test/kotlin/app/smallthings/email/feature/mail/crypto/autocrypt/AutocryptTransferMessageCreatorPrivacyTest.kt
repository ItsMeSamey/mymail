package app.smallthings.email.legacy.autocrypt

import app.smallthings.email.legacy.mail.Address
import assertk.assertThat
import assertk.assertions.endsWith
import java.util.TimeZone
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class AutocryptTransferMessageCreatorPrivacyTest {
    private val strings = mock<AutocryptStringProvider>().apply {
        whenever(transferMessageSubject()).thenReturn("Setup")
        whenever(transferMessageBody()).thenReturn("Synthetic setup data")
    }
    private val creator = AutocryptTransferMessageCreator(strings)

    @Test
    fun `hidden account timezone uses UTC Date header`() = withLocalTimeZone {
        val message = creator.createAutocryptTransferMessage(
            byteArrayOf(1, 2, 3), Address("synthetic@example.invalid"), hideTimeZone = true,
        )

        assertThat(message.getHeader("Date").single()).endsWith("+0000")
    }

    @Test
    fun `visible account timezone uses local Date header`() = withLocalTimeZone {
        val message = creator.createAutocryptTransferMessage(
            byteArrayOf(1, 2, 3), Address("synthetic@example.invalid"), hideTimeZone = false,
        )

        assertThat(message.getHeader("Date").single()).endsWith("+0530")
    }

    private fun withLocalTimeZone(block: () -> Unit) {
        val previous = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("GMT+05:30"))
            block()
        } finally {
            TimeZone.setDefault(previous)
        }
    }
}
