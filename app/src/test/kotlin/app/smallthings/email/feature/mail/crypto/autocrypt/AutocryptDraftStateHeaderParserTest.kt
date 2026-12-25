package app.smallthings.email.legacy.autocrypt

import android.content.Intent
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.filter.Base64
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.testing.crlf
import app.smallthings.email.legacy.mailstore.MimePartStreamParser
import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.extracting
import assertk.assertions.index
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import java.util.Date
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.openintents.openpgp.AutocryptPeerUpdate
import org.openintents.openpgp.util.OpenPgpApi

class AutocryptDraftStateHeaderParserTest : RobolectricTest() {
    internal var autocryptHeaderParser = AutocryptDraftStateHeaderParser()

    @Test
    fun testEncryptReplyByChoice() {
        val draftStateHeader = AutocryptDraftStateHeader(true, false, true, true, false)

        val parsedHeader = autocryptHeaderParser.parseAutocryptDraftStateHeader(draftStateHeader.toHeaderValue())

        assertThat(parsedHeader).isEqualTo(draftStateHeader)
    }

    @Test
    fun testSignOnly() {
        val parsedHeader =
            autocryptHeaderParser.parseAutocryptDraftStateHeader("encrypt=no; _by-choice=yes; _sign-only=yes")

        with(parsedHeader!!) {
            assertThat(isEncrypt).isFalse()
            assertThat(isByChoice).isTrue()
            assertThat(isSignOnly).isTrue()
            assertThat(isPgpInline).isFalse()
            assertThat(isReply).isFalse()
        }
    }

    @Test
    fun unicodeAndLegacyParameterSemanticsSurviveTheWireBoundary() {
        val parsed = autocryptHeaderParser.parseAutocryptDraftStateHeader(
            "ENC\r\nRYPT=no; encrypt=yes; _SIGN-ONLY=yes; _sign-only=no; _PGP-INLINE=YES; _TITLE= \t\u00a0a=b\u00a0 \t;",
        )
        assertThat(parsed).isEqualTo(AutocryptDraftStateHeader(
            isEncrypt = true, isSignOnly = false, isReply = false, isByChoice = false, isPgpInline = false,
            parameters = mapOf("_title" to "\u00a0a=b\u00a0"),
        ))
    }

    @Test
    fun badCritical() {
        val parsedHeader = autocryptHeaderParser.parseAutocryptDraftStateHeader("encrypt=no; badcritical=value")

        assertThat(parsedHeader).isNull()
    }

    @Test
    fun missingEncrypt() {
        val parsedHeader =
            autocryptHeaderParser.parseAutocryptDraftStateHeader("encrpt-with-typo=no; _non_critical=value")

        assertThat(parsedHeader).isNull()
    }

    @Test
    fun unknownNonCritical() {
        val parsedHeader = autocryptHeaderParser.parseAutocryptDraftStateHeader("encrypt=no; _non-critical=value")

        assertThat(parsedHeader).isNotNull()
    }

    @Test
    fun liveDraftEditorReceiptMatchesTheFrozenMapParser() {
        for (mask in 0..31) {
            val flag = { shift: Int -> mask and (1 shl shift) != 0 }
            val generated = AutocryptDraftStateHeader(flag(0), flag(1), flag(2), flag(3), flag(4)).toHeaderValue()
            assertEditorParity(generated)
        }
        for (header in listOf(
            "ENC\r\nRYPT=no; encrypt=y\nes; _SIGN-ONLY=yes; _sign-only=no; _pgp-inline=YES; _title=\u00a0a=b\u00a0",
            "_bY-cHoIcE=ye\rs; encrypt=\u0000yes\u001f; _IS-REPLY-TO-ENCRYPTED=yes",
            "encrypt=yes; _unknown=extension; _unknown=last",
            "encrypt=yes; _K=extension; _İ=extension; _\uD800=extension",
            "encrypt=yes; K=critical; _by-choice=yes",
            "encrypt=no; =; _pgp-inline=yes", "_pgp-inline=yes", "",
        )) {
            assertEditorParity(header)
        }
    }

    private fun assertEditorParity(raw: String) {
        val legacy = autocryptHeaderParser.parseAutocryptDraftStateHeader(raw)
        val expected = if (legacy == null) -1 else {
            val choice = when {
                !legacy.isByChoice -> 1
                legacy.isSignOnly -> 0
                legacy.isEncrypt -> 3
                else -> 2
            }
            (if (legacy.isPgpInline) 1 else 0) or (if (legacy.isReply) 2 else 0) or (choice shl 2)
        }
        assertThat(AutocryptGrammar.draftEditorV1(raw)).isEqualTo(expected)
    }
}

class AutocryptGossipHeaderParserTest {

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @Test
    fun parseFromPart() {
        val gossipPart = MimePartStreamParser.parse(null, GOSSIP_PART.byteInputStream())
        val allAutocryptGossipHeaders = AutocryptGossipHeaderParser.getAllAutocryptGossipHeaders(gossipPart)

        assertThat(gossipPart.mimeType).isEqualTo("text/plain")
        assertThat(allAutocryptGossipHeaders).all {
            extracting { it.addr }.containsExactly(
                "bob@autocrypt.example",
                "carol@autocrypt.example",
            )
            index(0).transform { it.keyData }.isEqualTo(GOSSIP_DATA_BOB)
        }
    }

    @Test
    fun parseString() {
        val gossipHeader = AutocryptGossipHeaderParser.parseAutocryptGossipHeader(GOSSIP_HEADER_BOB)

        assertThat(gossipHeader).isNotNull().all {
            transform { it.keyData }.isEqualTo(GOSSIP_DATA_BOB)
            transform { it.toRawHeaderString() }.isEqualTo(GOSSIP_RAW_HEADER_BOB)
        }
    }

    @Test
    fun parseHeader_missingKeydata() {
        val gossipHeader = AutocryptGossipHeaderParser.parseAutocryptGossipHeader(
            "addr=CDEF",
        )

        assertThat(gossipHeader).isNull()
    }

    @Test
    fun parseHeader_unknownCritical() {
        val gossipHeader = AutocryptGossipHeaderParser.parseAutocryptGossipHeader(
            "addr=bawb; somecritical=value; keydata=aGk",
        )

        assertThat(gossipHeader).isNull()
    }

    @Test
    fun parseHeader_unknownNonCritical() {
        val gossipHeader = AutocryptGossipHeaderParser.parseAutocryptGossipHeader(
            "addr=bawb; _somenoncritical=value; keydata=aGk",
        )

        assertThat(gossipHeader).isNotNull()
    }

    @Test
    fun parseHeader_brokenBase64() {
        val gossipHeader = AutocryptGossipHeaderParser.parseAutocryptGossipHeader(
            "addr=bawb; _somenoncritical=value; keydata=X",
        )

        assertThat(gossipHeader).isNull()
    }

    private companion object {
        val GOSSIP_DATA_BOB: ByteArray = Base64.decodeBase64(
            """
        mQGNBFoBt74BDAC8AMsjPY17kxodbfmHah38ZQipY0yfuo97WUBs2jeiFYlQdunPANi5VMgbAX+H
        Mq1XoBRs6qW+WpX8Uj11mu22c57BTUXJRbRr4TnTuuOQmT0egwFDe3x8vHSFmcf9OzG8iKR9ftUE
        +F2ewrzzmm3XY8hy7QeUgBfClZVA6A3rsX4gGawjDo6ZRBbYwckINgGX/vQk6rGs
            """.trimIndent().toByteArray(),
        )

        val GOSSIP_HEADER_BOB =
            """
        |addr=bob@autocrypt.example; keydata=
        | mQGNBFoBt74BDAC8AMsjPY17kxodbfmHah38ZQipY0yfuo97WUBs2jeiFYlQdunPANi5VMgbAX+H
        | Mq1XoBRs6qW+WpX8Uj11mu22c57BTUXJRbRr4TnTuuOQmT0egwFDe3x8vHSFmcf9OzG8iKR9ftUE
        | +F2ewrzzmm3XY8hy7QeUgBfClZVA6A3rsX4gGawjDo6ZRBbYwckINgGX/vQk6rGs
            """.trimMargin()

        val GOSSIP_RAW_HEADER_BOB = "Autocrypt-Gossip: $GOSSIP_HEADER_BOB".crlf()

        // Example from Autocrypt 1.0 appendix
        val GOSSIP_PART =
            """
        |Autocrypt-Gossip: $GOSSIP_HEADER_BOB
        |Autocrypt-Gossip: addr=carol@autocrypt.example; keydata=
        | mQGNBFoBt8oBDADGqfZ6PqW05hUEO1dkKm+ixJXnbVriPz2tRkAqT7lTF4KBGitxo4IPv9RPIjJR
        | UMUo89ddyqQfiwKxdFCMDqFDnVRWlDaM+r8sauNJoIFwtTFuvUpkFeCI5gYvneEIIbf1r3Xx1pf5
        | Iy9qsd5eg/4Vvc2AezUv+A6p2DUNHgFMX2FfDus+EPO0wgeWbNaV601aE7UhyugB
        |Content-Type: text/plain
        |
        |Hi Bob and Carol,
        |
        |I wanted to introduce the two of you to each other.
        |
        |I hope you are both doing well!  You can now both "reply all" here,
        |and the thread will remain encrypted.
        |
        |Regards,
        |Alice
            """.trimMargin().crlf()
    }
}

@Suppress("DEPRECATION")
class AutocryptOperationsTest : RobolectricTest() {
    private val operations = AutocryptOperations.getInstance()
    private val received = Date(1720000000000)
    private val peer = "sender@example.invalid"

    @Test
    fun missingFromLeavesPeerMetadataOutOfCryptoIntent() {
        val message = messageWithAutocryptHeader().apply {
            internalDate = received
            setHeader("Sender", peer)
        }
        val intent = Intent(OpenPgpApi.ACTION_DECRYPT_VERIFY)

        assertFalse(operations.addAutocryptPeerUpdateToIntentIfPresent(message, intent))
        assertFalse(intent.hasExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_UPDATE))
    }

    @Test
    fun ambiguousFromLeavesPeerMetadataOutOfCryptoIntent() {
        val message = messageWithAutocryptHeader().apply {
            internalDate = received
            setHeader("From", "$peer, other@example.invalid")
        }
        val intent = Intent()

        assertFalse(operations.addAutocryptPeerUpdateToIntentIfPresent(message, intent))
        assertFalse(intent.hasExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_UPDATE))
    }

    @Test
    fun missingSentDateUsesKnownReceivedDateAndMissingBothSkipsUpdate() {
        val message = messageWithAutocryptHeader().apply { setFrom(Address(peer)) }
        val noDates = Intent()
        assertFalse(operations.addAutocryptPeerUpdateToIntentIfPresent(message, noDates))
        assertFalse(noDates.hasExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_UPDATE))

        message.internalDate = received
        val intent = Intent()
        assertTrue(operations.addAutocryptPeerUpdateToIntentIfPresent(message, intent))
        val update = requireNotNull(intent.getParcelableExtra<AutocryptPeerUpdate>(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_UPDATE))
        assertEquals(received, update.effectiveDate)
        assertEquals(peer, intent.getStringExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_ID))
    }

    @Test
    fun gossipWithMissingSentDateStillExcludesEveryCaseVariantOfDeliveredAddress() {
        val message = MimeMessage.create().apply {
            internalDate = received
            setHeader("To", "self@example.invalid, other@example.invalid")
            setHeader("Cc", "SELF@example.invalid")
            setHeader("Delivered-To", "Self@example.invalid")
        }
        val decrypted = MimeBodyPart().apply {
            addHeader("Autocrypt-Gossip", "addr=self@example.invalid; keydata=AQID")
            addHeader("Autocrypt-Gossip", "addr=other@example.invalid; keydata=BAUG")
        }
        val intent = Intent()
        assertTrue(operations.addAutocryptGossipUpdateToIntentIfPresent(message, decrypted, intent))
        val updates = requireNotNull(intent.getBundleExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_GOSSIP_UPDATES))
        assertEquals(setOf("other@example.invalid"), updates.keySet())
        assertEquals(received, updates.getParcelable<AutocryptPeerUpdate>("other@example.invalid")?.effectiveDate)
    }

    private fun messageWithAutocryptHeader() = MimeMessage.create().apply {
        setHeader("Autocrypt", "addr=$peer; keydata=AQID")
    }
}
