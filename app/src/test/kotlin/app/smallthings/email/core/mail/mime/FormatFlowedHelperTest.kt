package app.smallthings.email.legacy.mail.internet

import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test

class FormatFlowedHelperTest {
    @Test
    fun `the Android adapter agrees with the portable flowed reader`() {
        fun lines(s: String) = s.replace("\\r\\n", "\r\n")
        checkNotNull(javaClass.getResourceAsStream("/mime/flowed.tsv")).bufferedReader().useLines { cases ->
            cases.forEach { row ->
                val (name, delSp, wire, expected) = row.split('\t')
                org.junit.Assert.assertEquals(name, lines(expected), FlowedMessageUtils.deflow(lines(wire), delSp.toBooleanStrict()))
            }
        }
    }

    @Test
    fun `plain single line returns its original string`() {
        val text = "Café 🍜 with an interior\rcharacter"
        for (delSp in listOf(false, true)) {
            org.junit.Assert.assertSame(text, FlowedMessageUtils.deflow(text, delSp))
            org.junit.Assert.assertEquals(if (delSp) text else "$text ", FlowedMessageUtils.deflow("$text ", delSp))
            org.junit.Assert.assertEquals(text, FlowedMessageUtils.deflow("$text\r", delSp))
        }
    }

    @Test
    fun `plain text and format=flowed`() {
        val contentTypeHeader = "text/plain; format=flowed"

        val result = FormatFlowedHelper.checkFormatFlowed(contentTypeHeader)

        assertThat(result.isFormatFlowed).isTrue()
        assertThat(result.isDelSp).isFalse()
    }

    @Test
    fun `plain text and format=flowed and delsp=yes`() {
        val contentTypeHeader = "text/plain; format=flowed; delsp=yes"

        val result = FormatFlowedHelper.checkFormatFlowed(contentTypeHeader)

        assertThat(result.isFormatFlowed).isTrue()
        assertThat(result.isDelSp).isTrue()
    }

    @Test
    fun `plain text without format=flowed`() {
        val contentTypeHeader = "text/plain"

        val result = FormatFlowedHelper.checkFormatFlowed(contentTypeHeader)

        assertThat(result.isFormatFlowed).isFalse()
    }

    @Test
    fun `plain text without format=flowed but delsp=yes`() {
        val contentTypeHeader = "text/plain; delsp=yes"

        val result = FormatFlowedHelper.checkFormatFlowed(contentTypeHeader)

        assertThat(result.isFormatFlowed).isFalse()
        assertThat(result.isDelSp).isFalse()
    }

    @Test
    fun `HTML and format=flowed`() {
        val contentTypeHeader = "text/html; format=flowed"

        val result = FormatFlowedHelper.checkFormatFlowed(contentTypeHeader)

        assertThat(result.isFormatFlowed).isFalse()
    }

    @Test
    fun `HTML and format=flowed and delsp=yes`() {
        val contentTypeHeader = "text/html; format=flowed; delsp=yes"

        val result = FormatFlowedHelper.checkFormatFlowed(contentTypeHeader)

        assertThat(result.isFormatFlowed).isFalse()
        assertThat(result.isDelSp).isFalse()
    }
}
