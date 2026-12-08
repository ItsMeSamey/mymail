package app.smallthings.email.legacy.mail.store.imap

import assertk.assertThat
import assertk.assertions.isEqualTo
import com.beetstra.jutf7.CharsetProvider
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import org.junit.Test

class FolderNameCodecTest {
    @Test
    fun `encode() with ASCII argument should return input`() {
        assertThat(FolderNameCodec.encode("ASCII", false)).isEqualTo("ASCII")
    }

    @Test
    fun `encode() with non-ASCII argument should return encoded string`() {
        assertThat(FolderNameCodec.encode("über", false)).isEqualTo("&APw-ber")
    }

    @Test
    fun `decode() with encoded argument should return decoded string`() {
        assertThat(FolderNameCodec.decode("&ANw-bergr&APYA3w-entr&AOQ-ger", false)).isEqualTo("Übergrößenträger")
    }

    @Test(expected = CharacterCodingException::class)
    fun `decode() with invalid encoded argument should throw`() {
        FolderNameCodec.decode("&12-foo", false)
    }

    @Test
    fun `mailbox names preserve encoded spellings and opaque UTF-16 code units`() {
        val reference = CharsetProvider().charsetForName("X-RFC-3501")
        val names = listOf("INBOX", "Drafts & Sent", "受信/旅行", "台北&東京/💌", "\uD800&\uDC00", "nul\u0000box")
        for (name in names) {
            val expected = Charsets.US_ASCII.decode(reference.encode(name)).toString()
            assertThat(FolderNameCodec.encode(name, false)).isEqualTo(expected)
            assertThat(FolderNameCodec.decode(expected, false)).isEqualTo(name)
        }
    }

    @Test
    fun `noncanonical wire names retain decoder result or exact malformed-input length`() {
        val reference = CharsetProvider().charsetForName("X-RFC-3501")
        val names = listOf("&", "&AA-", "&AEE-", "&AAA-&AAA-", "&-&-", "&////-", "raw💌name", "&AAE-raw")
        for (name in names) {
            val bytes = ByteBuffer.wrap(name.toByteArray(Charsets.US_ASCII))
            val expected = runCatching {
                reference.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(bytes).toString()
            }
            val actual = runCatching { FolderNameCodec.decode(name, false) }
            assertThat(actual.getOrNull()).isEqualTo(expected.getOrNull())
            assertThat(actual.exceptionOrNull()?.javaClass).isEqualTo(expected.exceptionOrNull()?.javaClass)
            assertThat(actual.exceptionOrNull()?.message).isEqualTo(expected.exceptionOrNull()?.message)
        }
    }

    @Test
    fun `UTF8 negotiation bypasses conversion in both directions`() {
        for (name in listOf("&", "&AAA-", "旅行/💌")) {
            assertThat(FolderNameCodec.encode(name, true)).isEqualTo(name)
            assertThat(FolderNameCodec.decode(name, true)).isEqualTo(name)
        }
    }
}
