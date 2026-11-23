package app.smallthings.email.feature.mcp.protocol

import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class McpJsonTest {
    @Test fun duplicateMembersFailEvenWhenFirstValueIsNull() {
        assertThrows(Exception::class.java) { McpJson.parseObject("""{"token":null,"token":"replacement"}""") }
        assertThrows(Exception::class.java) { McpJson.parseObject("""{"a":{"role":"read","role":"send"}}""") }
        assertThrows(Exception::class.java) { McpJson.parseObject("""{"a":1,"\u0061":2}""") }
    }

    @Test fun escapedLoneSurrogatesInKeysAndValuesFail() {
        listOf("""{"x":"\ud800"}""", """{"x":"\udc00"}""", """{"\ud800":"x"}""").forEach { input ->
            assertThrows(Exception::class.java) { McpJson.parseObject(input) }
        }
    }

    @Test fun rawLoneSurrogatesCannotNormalizeDuringUtf8Conversion() {
        val invalid = charArrayOf(0xd800.toChar(), 0xdc00.toChar())
        invalid.forEach { character ->
            assertThrows(Exception::class.java) { McpJson.parseObject("{\"x\":\"$character\"}") }
            assertThrows(Exception::class.java) { McpJson.parseObject("{\"$character\":\"x\"}") }
        }
    }

    @Test fun encodingRejectsLoneSurrogatesInKeysAndValues() {
        val invalid = 0xd800.toChar().toString()
        assertThrows(Exception::class.java) { McpJson.encode(mapOf("x" to invalid)) }
        assertThrows(Exception::class.java) { McpJson.encode(mapOf(invalid to "x")) }
    }

    @Test fun supplementaryTextAndExactDecimalSurviveRoundtrip() {
        val input = """{"text":"\ud83d\udce7","number":9007199254740993.01}"""
        val parsed = McpJson.parseObject(input)
        assertEquals("\uD83D\uDCE7", parsed["text"])
        assertEquals(BigDecimal("9007199254740993.01"), parsed["number"])
        assertEquals(parsed, McpJson.parseObject(McpJson.encode(parsed)))
    }

    @Test fun inputBudgetCountsUtf8BytesNotUtf16Characters() {
        val input = """{"text":"ééé"}"""
        val bytes = input.toByteArray(Charsets.UTF_8).size
        assertEquals("ééé", McpJson.parseObject(input, maxBytes = bytes)["text"])
        assertThrows(Exception::class.java) { McpJson.parseObject(input, maxBytes = bytes - 1) }
    }

    @Test fun responseBudgetMeasuresEscapedJsonBytes() {
        val plain = mapOf("x" to "a".repeat(3000))
        val escaped = mapOf("x" to "\u0000".repeat(3000))
        assertTrue(McpJson.boundedResponse(plain).toByteArray().size < McpJson.RESPONSE_BYTES)
        assertThrows(Exception::class.java) { McpJson.boundedResponse(escaped) }
    }

    @Test fun nestedInputAndNodeFloodsFail() {
        val nested = """{"x":""".repeat(34) + "null" + "}".repeat(34)
        assertThrows(Exception::class.java) { McpJson.parseObject(nested) }
        val nodes = """{"x":[""" + List(2047) { "0" }.joinToString(",") + "]}"
        assertThrows(Exception::class.java) { McpJson.parseObject(nodes) }
        // Trusted local journals intentionally use a distinct node budget.
        assertEquals(2047, (McpJson.parseObject(nodes, maxNodes = 4096)["x"] as List<*>).size)
    }

    @Test fun trailingDataNonobjectRootsAndExtremeNumericScalesFail() {
        listOf("""{} {}""", """[]""", """{"n":1e10000}""", """{"n":NaN}""").forEach { input ->
            assertThrows(Exception::class.java) { McpJson.parseObject(input) }
        }
    }

    @Test fun canonicalEncodingSortsNestedKeysWithoutChangingArrays() {
        val encoded = McpJson.encode(linkedMapOf("z" to listOf(2, 1), "a" to linkedMapOf("b" to 2, "a" to 1)), canonical = true)
        assertEquals("""{"a":{"a":1,"b":2},"z":[2,1]}""", encoded)
    }
}
