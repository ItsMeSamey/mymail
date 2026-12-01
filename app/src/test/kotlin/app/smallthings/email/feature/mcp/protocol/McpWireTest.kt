package app.smallthings.email.feature.mcp.protocol

import org.junit.Assert.*
import org.junit.Test

class McpWireTest {
    private fun request(method: String, fields: Map<String, Any?> = emptyMap(), id: Any = "call-42"): String =
        McpJson.encode(mapOf(
            "jsonrpc" to "2.0", "id" to id, "method" to method,
            "params" to (mapOf("_meta" to mapOf(
                "io.modelcontextprotocol/protocolVersion" to McpWire.VERSION,
                "io.modelcontextprotocol/clientCapabilities" to emptyMap<String, Any?>(),
            )) + fields),
        ))

    @Test fun unknownMethodRetainsRequestIdInErrorResponse() {
        val failure = assertThrows(McpProtocolException::class.java) { McpWire.parse(request("not/a/method")) }
        assertEquals(-32601, failure.code)
        assertEquals("call-42", failure.requestId)
        assertEquals("call-42", McpJson.parseObject(McpWire.error(failure.requestId, failure.code, failure.publicMessage))["id"])
    }

    @Test fun invalidParamsPreserveIdWhileMalformedJsonCannotInventOne() {
        val failure = assertThrows(McpProtocolException::class.java) {
            McpWire.parse(request("tools/call", mapOf("name" to "drafts.send", "arguments" to listOf("invalid"))))
        }
        assertEquals("call-42", failure.requestId)
        val malformed = assertThrows(McpProtocolException::class.java) { McpWire.parse("""{"id":"call-42",""") }
        assertNull(malformed.requestId)
        assertEquals(-32700, malformed.code)
    }

    @Test fun numericAndOversizedIdsCannotBecomeResponseCorrelationIds() {
        val number = assertThrows(McpProtocolException::class.java) { McpWire.parse(request("server/discover", id = 42)) }
        assertNull(number.requestId)
        val large = assertThrows(McpProtocolException::class.java) { McpWire.parse(request("server/discover", id = "é".repeat(65))) }
        assertNull(large.requestId)
    }

    @Test fun metadataVersionIsMandatoryAndCannotBeToolAuthorization() {
        val valid = request("tools/call", mapOf("name" to "drafts.send", "arguments" to emptyMap<String, Any?>()))
        assertEquals("drafts.send", McpWire.parse(valid).params["name"])
        val stale = valid.replace(McpWire.VERSION, "1999-01-01")
        val failure = assertThrows(McpProtocolException::class.java) { McpWire.parse(stale) }
        assertEquals("call-42", failure.requestId)
        assertThrows(McpProtocolException::class.java) {
            McpWire.parse(request("tools/call", mapOf("name" to "drafts.send", "authorized" to true)))
        }
    }

    @Test fun toolResultHasOnlySupportedTopLevelFields() {
        val encoded = McpWire.response("call-42", McpWire.toolResult("Email", mapOf("status" to "queued")))
        val result = McpJson.parseObject(encoded)["result"] as Map<*, *>
        assertEquals(setOf("resultType", "content", "structuredContent", "isError"), result.keys)
        assertEquals("complete", result["resultType"])
        assertEquals(false, result["isError"])
        assertTrue(encoded.toByteArray(Charsets.UTF_8).size <= McpJson.RESPONSE_BYTES)
    }

    @Test fun discoveryDoesNotCacheCapabilitiesAcrossPolicyChanges() {
        val discovery = McpWire.discover("0.1.0")
        assertEquals(0, discovery["ttlMs"])
        assertEquals("private", discovery["cacheScope"])
        assertEquals(listOf(McpWire.VERSION), discovery["supportedVersions"])
    }
}
