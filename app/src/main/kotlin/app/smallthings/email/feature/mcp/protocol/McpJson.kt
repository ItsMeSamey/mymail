package app.smallthings.email.feature.mcp.protocol

import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import java.math.BigDecimal
import okio.Buffer

/** Strict, bounded JSON. Mail text is data; it is never interpreted as a tool or permission. */
internal object McpJson {
    const val INPUT_BYTES = 16 * 1024
    const val RESPONSE_BYTES = 12 * 1024
    private const val MAX_NODES = 2048
    private const val MAX_DEPTH = 32

    fun parseObject(text: String, maxBytes: Int = INPUT_BYTES, maxNodes: Int = MAX_NODES): Map<String, Any?> {
        require(maxBytes in 1..(32 * 1024 * 1024) && maxNodes in 1..1_000_000)
        require(text.length <= maxBytes && text.toByteArray(Charsets.UTF_8).size <= maxBytes)
        validUnicode(text)
        val reader = JsonReader.of(Buffer().writeUtf8(text)).apply { isLenient = false }
        reader.use {
            var nodes = 0
            fun read(depth: Int): Any? {
                require(depth <= MAX_DEPTH && ++nodes <= maxNodes)
                return when (reader.peek()) {
                    JsonReader.Token.BEGIN_OBJECT -> {
                        val value = linkedMapOf<String, Any?>()
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val name = validUnicode(reader.nextName())
                            require(!value.containsKey(name)) { "Duplicate JSON member" }
                            value[name] = read(depth + 1)
                        }
                        reader.endObject()
                        value
                    }
                    JsonReader.Token.BEGIN_ARRAY -> {
                        val value = mutableListOf<Any?>()
                        reader.beginArray()
                        while (reader.hasNext()) value += read(depth + 1)
                        reader.endArray()
                        value
                    }
                    JsonReader.Token.STRING -> validUnicode(reader.nextString())
                    JsonReader.Token.NUMBER -> {
                        val literal = reader.nextString()
                        require(literal.length <= 128)
                        BigDecimal(literal).also { require(kotlin.math.abs(it.scale().toLong()) <= 1024) }
                    }
                    JsonReader.Token.BOOLEAN -> reader.nextBoolean()
                    JsonReader.Token.NULL -> reader.nextNull<Any>()
                    else -> error("Invalid JSON value")
                }
            }
            val result = read(0)
            require(reader.peek() == JsonReader.Token.END_DOCUMENT)
            @Suppress("UNCHECKED_CAST")
            return result as? Map<String, Any?> ?: error("Expected JSON object")
        }
    }

    internal fun validUnicode(value: String): String {
        var index = 0
        while (index < value.length) {
            val current = value[index++]
            if (current.isHighSurrogate()) {
                require(index < value.length && value[index++].isLowSurrogate())
            } else {
                require(!current.isLowSurrogate())
            }
        }
        return value
    }

    fun encode(value: Any?, canonical: Boolean = false): String {
        val buffer = Buffer()
        val writer = JsonWriter.of(buffer).apply { isLenient = false; serializeNulls = true }
        fun write(item: Any?, depth: Int) {
            require(depth <= MAX_DEPTH)
            when (item) {
                null -> writer.nullValue()
                is String -> writer.value(validUnicode(item))
                is Boolean -> writer.value(item)
                is Number -> writer.value(item)
                is Map<*, *> -> {
                    require(item.keys.all { it is String })
                    writer.beginObject()
                    val keys = item.keys.map { it as String }.let { if (canonical) it.sorted() else it }
                    for (key in keys) {
                        writer.name(validUnicode(key))
                        write(item[key], depth + 1)
                    }
                    writer.endObject()
                }
                is Iterable<*> -> {
                    writer.beginArray()
                    item.forEach { write(it, depth + 1) }
                    writer.endArray()
                }
                else -> error("Unsupported JSON value")
            }
        }
        write(value, 0)
        writer.close()
        return buffer.readUtf8()
    }

    fun boundedResponse(value: Map<String, Any?>): String = encode(value).also {
        require(it.toByteArray(Charsets.UTF_8).size <= RESPONSE_BYTES) { "Response exceeds wire budget" }
    }
}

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
