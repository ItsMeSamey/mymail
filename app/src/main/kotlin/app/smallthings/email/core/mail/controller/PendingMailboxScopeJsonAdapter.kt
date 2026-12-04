package app.smallthings.email.legacy.controller

import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import com.squareup.moshi.Moshi
import java.lang.reflect.Type
import okio.Buffer

internal class PendingMailboxScopeJsonAdapter(
    private val delegate: JsonAdapter<IncomingMailboxScope>,
) : JsonAdapter<IncomingMailboxScope>() {
    override fun fromJson(reader: JsonReader): IncomingMailboxScope {
        val fields = reader.peekJson().use(::readFields)
        if (fields != null) {
            reader.skipValue()
            return checkNotNull(delegate.fromJsonValue(fields))
        }

        // A future or incomplete record cannot identify today's mailbox. Retain its JSON for review.
        val unmatched = checkNotNull(delegate.fromJsonValue(mapOf("version" to 0)))
        unmatched.unrecognizedJson = reader.nextSource().use { it.readUtf8() }
        return unmatched
    }

    override fun toJson(writer: JsonWriter, value: IncomingMailboxScope?) {
        val original = value?.unrecognizedJson
        if (original == null) {
            delegate.toJson(writer, value)
        } else {
            writer.value(Buffer().writeUtf8(original))
        }
    }

    private fun readFields(reader: JsonReader): Map<String, Any?>? {
        if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) return null
        reader.beginObject()
        val fields = mutableMapOf<String, Any?>()
        var dialect: Map<String, String>? = null
        while (reader.hasNext()) {
            val key = reader.nextName()
            val names = dialect ?: dialects.firstOrNull { key in it } ?: return null
            dialect = names
            val name = names[key] ?: return null
            if (fields.containsKey(name)) return null
            val token = reader.peek()
            fields[name] = when (name) {
                "port", "version" -> {
                    if (token != JsonReader.Token.NUMBER) return null
                    reader.nextString().toIntOrNull() ?: return null
                }
                "autoDetectNamespace" -> {
                    if (token != JsonReader.Token.BOOLEAN) return null
                    reader.nextBoolean()
                }
                else -> when {
                    token == JsonReader.Token.STRING -> reader.nextString()
                    token == JsonReader.Token.NULL && name in optional -> reader.nextNull<Any>()
                    else -> return null
                }
            }
        }
        reader.endObject()
        if (!fields.keys.containsAll(required)) return null
        // Both verified optimized writers omitted the compiler-folded v1 constant.
        if (dialect !== canonical) fields["version"] = 1
        return fields.takeIf { it["version"] == 1 }
    }

    companion object {
        // In declaration order. These two disjoint sets come from historical release mappings.
        private val fields = listOf(
            "protocol", "host", "port", "security", "authentication", "username",
            "certificateAlias", "autoDetectNamespace", "pathPrefix", "folderDelimiter",
        )
        private val optional = setOf("certificateAlias", "pathPrefix")
        private val required = fields.toSet() - optional
        private val canonical = (fields + "version").associateWith { it }
        private val dialects = listOf(
            canonical,
            listOf("V", "W", "X", "Y", "Z", "a0", "b0", "c0", "d0", "e0").zip(fields).toMap(),
            listOf("f", "g", "h", "i", "j", "k", "l", "m", "n", "o").zip(fields).toMap(),
        )

        @JvmField
        val FACTORY: JsonAdapter.Factory = object : JsonAdapter.Factory {
            override fun create(type: Type, annotations: Set<Annotation>, moshi: Moshi): JsonAdapter<*>? {
                if (type != IncomingMailboxScope::class.java || annotations.isNotEmpty()) return null
                val delegate = moshi.nextAdapter<IncomingMailboxScope>(this, type, annotations)
                return PendingMailboxScopeJsonAdapter(delegate).nullSafe()
            }
        }
    }
}
