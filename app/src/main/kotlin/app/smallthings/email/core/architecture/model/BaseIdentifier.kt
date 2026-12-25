package app.smallthings.email.core.architecture.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * Represents a unique identifier for an entity.
 *
 * @param T The type of the underlying value (e.g., [kotlin.uuid.Uuid]).
 *
 * @property value The underlying value.
 */
abstract class BaseIdentifier<T : Comparable<T>>(val value: T) : Comparable<BaseIdentifier<T>> {

    override fun compareTo(other: BaseIdentifier<T>): Int {
        return value.compareTo(other.value)
    }

    override fun toString(): String {
        return value.toString()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BaseIdentifier<T>) return false
        return value == other.value
    }

    override fun hashCode(): Int {
        return value.hashCode()
    }
}

/**
 * A generic interface for entities that can be identified by a unique identifier.
 *
 * @param T The type of the unique identifier, must be a subtype of [BaseIdentifier].
 */
interface Identifiable<T : BaseIdentifier<*>> {
    val id: T
}

/**
 * A generic factory for creating instances of a specific [BaseIdentifier] type.
 *
 * @param T The concrete [BaseIdentifier] type (e.g., AccountId).
 */
interface IdentifierFactory<T : BaseIdentifier<*>> {

    /**
     * Creates a [T] from its raw string representation.
     *
     * This method expects a valid string representation and is designed to "fail-fast". It will throw
     * an [IllegalArgumentException] if the raw string cannot be parsed into a valid ID.
     * This indicates a programming error or data corruption, which should be surfaced
     * immediately rather than handled as an expected nullable path.
     *
     * @param raw The raw string representation of the ID, which must be valid.
     * @return A non-null instance of [T] representing the ID.
     * @throws IllegalArgumentException if the raw string is malformed.
     */
    fun of(raw: String): T

    /**
     * Creates a new [T].
     *
     * @return A new instance of [T] representing the created ID.
     */
    fun create(): T
}

class UuidIdentifierSerializer<T : BaseUuidIdentifier>(
    private val factory: (String) -> T,
) : KSerializer<T> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("UuidIdentifier", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: T) {
        encoder.encodeString(value.toString())
    }

    override fun deserialize(decoder: Decoder): T {
        return factory(decoder.decodeString())
    }
}
