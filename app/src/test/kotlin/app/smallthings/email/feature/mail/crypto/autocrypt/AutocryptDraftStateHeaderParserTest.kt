package app.smallthings.email.legacy.autocrypt

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import app.smallthings.email.core.android.testing.RobolectricTest
import org.junit.Test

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
