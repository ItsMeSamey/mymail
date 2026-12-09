package app.smallthings.email.legacy.mail.internet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class FormatFlowedHelperTest {
    private fun header(delSp: Boolean) = if (delSp) "text/plain; format=flowed; delsp=yes" else "text/plain; format=flowed"

    @Test
    fun `the Android adapter agrees with the portable flowed reader`() {
        fun lines(s: String) = s.replace("\\r\\n", "\r\n")
        checkNotNull(javaClass.getResourceAsStream("/mime/flowed.tsv")).bufferedReader().useLines { cases ->
            cases.forEach { row ->
                val (name, delSp, wire, expected) = row.split('\t')
                assertEquals(name, lines(expected), FlowedMessageUtils.deflow(lines(wire), header(delSp.toBooleanStrict())))
            }
        }
    }

    @Test
    fun `plain single line returns its original string`() {
        val text = "Café 🍜 with an interior\rcharacter"
        for (delSp in listOf(false, true)) {
            assertSame(text, FlowedMessageUtils.deflow(text, header(delSp)))
            assertEquals(if (delSp) text else "$text ", FlowedMessageUtils.deflow("$text ", header(delSp)))
            assertEquals(text, FlowedMessageUtils.deflow("$text\r", header(delSp)))
        }
    }

    @Test
    fun `only a plain flowed part reconstructs lines`() {
        val text = "A \r\nB"
        for (header in listOf(null, "text/plain", "text/plain; delsp=yes", "text/html; format=flowed",
            "text/html; format=flowed; delsp=yes", "text/plain; format=fixed")) {
            assertSame(text, FlowedMessageUtils.deflow(text, header))
        }
        assertEquals("A B", FlowedMessageUtils.deflow(text, "text/plain; format=flowed"))
        assertEquals("AB", FlowedMessageUtils.deflow(text, "TEXT/PLAIN; FORMAT=\"Flowed\"; DelSp=YES"))
    }
}
