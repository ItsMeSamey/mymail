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
