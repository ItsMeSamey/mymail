package app.smallthingz.bettermail.mcp

import android.content.Context
import org.json.JSONObject

internal data class McpRequest(val id: String, val method: String, val params: Map<String, Any?>)
internal class McpProtocolException(val code: Int, val publicMessage: String, val requestId: String? = null) : Exception(publicMessage)

internal object McpWire {
    const val DISCOVERY_ACTION = "app.smallthingz.mcp.android.BIND_PROVIDER_V1"
    const val VERSION = "2026-07-28"
    const val OK = 0
    const val CONSENT_REQUIRED = 1
    const val DENIED = 2
    const val UNAVAILABLE = 3

    fun handle(context: Context, grant: Grant, message: String): String {
        val request = try { parse(message) } catch (failure: McpProtocolException) {
            return error(failure.requestId, failure.code, failure.publicMessage)
        }
        return try {
            if (request.method == "server/discover") return response(request.id, discover("0.1.0"))
            val envelope = JSONObject().put("jsonrpc", "2.0").put("id", request.id).put("method", request.method)
                .put("params", JSONObject(request.params))
            val result = McpTools.rpc(context, grant, envelope).put("resultType", "complete")
            val reply = JSONObject().put("jsonrpc", "2.0").put("id", request.id).put("result", result).toString()
            if (reply.toByteArray().size <= 12 * 1024) reply else error(request.id, -32000, "Result too large")
        } catch (_: Exception) {
            error(request.id, -32000, "Request outcome unknown")
        }
    }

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
        "_meta" to mapOf("io.modelcontextprotocol/serverInfo" to mapOf("name" to "BetterMail", "version" to versionName)),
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

private object McpJson {
    fun boundedResponse(value: Map<String, Any?>): String =
        JSONObject(value).toString().also { require(it.toByteArray().size <= 12 * 1024) }

    // Android's JSONObject(String) would silently accept duplicate keys.
    fun parseObject(text: String): Map<String, Any?> {
        require(text.length <= 16384 && text.toByteArray().size <= 16384)
        return android.util.JsonReader(java.io.StringReader(text)).use { reader ->
            var nodes = 0
            fun value(depth: Int): Any? {
                require(depth <= 32 && ++nodes <= 2048)
                return when (reader.peek()) {
                    android.util.JsonToken.BEGIN_OBJECT -> mutableMapOf<String, Any?>().apply {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val key = reader.nextName()
                            require(!containsKey(key))
                            put(key, value(depth + 1))
                        }
                        reader.endObject()
                    }
                    android.util.JsonToken.BEGIN_ARRAY -> mutableListOf<Any?>().apply {
                        reader.beginArray()
                        while (reader.hasNext()) add(value(depth + 1))
                        reader.endArray()
                    }
                    android.util.JsonToken.STRING -> reader.nextString()
                    android.util.JsonToken.NUMBER -> reader.nextString().let { it.toLongOrNull() ?: it.toDouble().also { n -> require(n.isFinite()) } }
                    android.util.JsonToken.BOOLEAN -> reader.nextBoolean()
                    android.util.JsonToken.NULL -> { reader.nextNull(); null }
                    else -> error("Invalid JSON")
                }
            }
            McpWire.objectValue(value(0)).also { require(reader.peek() == android.util.JsonToken.END_DOCUMENT) }
        }
    }
}
