package app.smallthings.email.core.featureflag.serialization

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import app.smallthings.email.core.featureflag.model.AppVariantOverrides
import app.smallthings.email.core.featureflag.model.AppVariantOverridesRawType
import app.smallthings.email.core.featureflag.model.FlagRegistryOverride

class FlagRegistryOverrideSerializer(
    private val k9Factory: AppVariantOverrides.Factory,
    private val emailFactory: AppVariantOverrides.Factory,
) : KSerializer<FlagRegistryOverride> {
    private val delegate = FlagRegistryOverrideSurrogate.serializer()
    override val descriptor: SerialDescriptor = SerialDescriptor(
        serialName = requireNotNull(FlagRegistryOverride::class.qualifiedName),
        original = delegate.descriptor,
    )

    override fun serialize(encoder: Encoder, value: FlagRegistryOverride) {
        encoder.encodeSerializableValue(
            serializer = delegate,
            value = FlagRegistryOverrideSurrogate(k9 = value.k9, email = value.email),
        )
    }

    override fun deserialize(decoder: Decoder): FlagRegistryOverride {
        val surrogate = decoder.decodeSerializableValue(deserializer = delegate)
        return FlagRegistryOverride(
            k9 = k9Factory.create(surrogate.k9),
            email = emailFactory.create(surrogate.email),
        )
    }
}

@Serializable
private data class FlagRegistryOverrideSurrogate(
    @SerialName("k9") val k9: AppVariantOverridesRawType,
    @SerialName("thunderbird") val email: AppVariantOverridesRawType,
)
