package app.smallthings.email.feature.mcp.protocol

internal data class McpRequest(val id: String, val method: String, val params: Map<String, Any?>)
internal class McpProtocolException(val code: Int, val publicMessage: String, val requestId: String? = null) : Exception(publicMessage)

internal object McpWire {
    const val DISCOVERY_ACTION = "app.smallthingz.mcp.android.BIND_PROVIDER_V1"
    const val VERSION = "2026-07-28"
    const val OK = 0
    const val CONSENT_REQUIRED = 1
    const val DENIED = 2
    const val UNAVAILABLE = 3

    fun parse(text: String): McpRequest {
        val root = try { McpJson.parseObject(text) } catch (_: Exception) {
            throw McpProtocolException(-32700, "Invalid JSON")
        }
        val validId = (root["id"] as? String)?.takeIf { it.isNotEmpty() && it.toByteArray(Charsets.UTF_8).size <= 128 }
        return try { parseEnvelope(root) } catch (failure: McpProtocolException) {
            throw McpProtocolException(failure.code, failure.publicMessage, validId)
        }
    }

    private fun parseEnvelope(root: Map<String, Any?>): McpRequest {
        requireKeys(root, setOf("jsonrpc", "id", "method", "params"))
        if (root["jsonrpc"] != "2.0") invalid()
        val id = root["id"] as? String ?: invalid()
        if (id.isEmpty() || id.toByteArray(Charsets.UTF_8).size > 128) invalid()
        val method = root["method"] as? String ?: invalid()
        val params = objectValue(root["params"])
        val meta = objectValue(params["_meta"])
        if (meta["io.modelcontextprotocol/protocolVersion"] != VERSION ||
            meta["io.modelcontextprotocol/clientCapabilities"] !is Map<*, *>
        ) invalid()
        when (method) {
            "server/discover" -> requireKeys(params, setOf("_meta"))
            "tools/list" -> {
                requireKeys(params, setOf("_meta", "cursor"))
                val cursor = params["cursor"]
                if (cursor != null && (cursor !is String || cursor.toByteArray(Charsets.UTF_8).size > 4096)) invalid()
            }
            "tools/call" -> {
                requireKeys(params, setOf("_meta", "name", "arguments"))
                val name = params["name"] as? String ?: invalid()
                if (!Regex("[A-Za-z0-9_.-]{1,128}").matches(name)) invalid()
                if (params["arguments"] != null) objectValue(params["arguments"])
            }
            else -> throw McpProtocolException(-32601, "Method not found")
        }
        return McpRequest(id, method, params)
    }

    fun discover(versionName: String): Map<String, Any?> = mapOf(
        "supportedVersions" to listOf(VERSION),
        "capabilities" to mapOf("tools" to emptyMap<String, Any?>()),
        "_meta" to mapOf("io.modelcontextprotocol/serverInfo" to mapOf("name" to "email", "version" to versionName)),
        "ttlMs" to 0,
        "cacheScope" to "private",
    )

    fun response(id: String, result: Map<String, Any?>): String =
        McpJson.boundedResponse(mapOf("jsonrpc" to "2.0", "id" to id, "result" to (result + ("resultType" to "complete"))))

    fun error(id: String?, code: Int, message: String): String =
        McpJson.boundedResponse(mapOf(
            "jsonrpc" to "2.0", "id" to id,
            "error" to mapOf("code" to code, "message" to message),
        ))

    fun toolResult(summary: String, value: Map<String, Any?>, isError: Boolean = false): Map<String, Any?> = mapOf(
        "content" to listOf(mapOf("type" to "text", "text" to summary)),
        "structuredContent" to value,
        "isError" to isError,
    )

    @Suppress("UNCHECKED_CAST")
    fun objectValue(value: Any?): Map<String, Any?> =
        (value as? Map<*, *>)?.takeIf { it.keys.all { key -> key is String } } as? Map<String, Any?> ?: invalid()

    fun requireKeys(value: Map<String, Any?>, allowed: Set<String>) {
        if (!allowed.containsAll(value.keys)) invalid()
    }

    private fun invalid(): Nothing = throw McpProtocolException(-32600, "Invalid request")
}
